package com.cinemesh.app.data

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import com.cinemesh.core.crypto.PinnedTls
import com.cinemesh.core.crypto.TlsIdentity
import com.cinemesh.core.library.AvailabilityRow
import com.cinemesh.core.library.CineMeshDatabase
import com.cinemesh.core.library.OwnedMediaRow
import com.cinemesh.core.library.RemoteEntryRow
import com.cinemesh.core.mediaserver.MediaContent
import com.cinemesh.core.mediaserver.MediaServer
import com.cinemesh.core.mediaserver.TokenTable
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.StreamPurpose
import com.cinemesh.core.model.StreamToken
import com.cinemesh.core.model.ThermalState
import com.cinemesh.core.player.PinnedMediaDataSource
import com.cinemesh.core.proto.CatalogEntry
import com.cinemesh.core.proto.EnvelopeBody
import com.cinemesh.core.proto.asWire
import com.cinemesh.core.transport.ControlPeer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocketFactory

/**
 * One of this phone's own files, opened for a range response.
 *
 * The descriptor is opened once per response and closed by the server when the response ends, which
 * is the difference between one `openFileDescriptor` per film and one per 64 KiB chunk: a documents
 * provider round trip per chunk is how a range server turns into a slideshow.
 */
class SafMediaContent(
    private val resolver: ContentResolver,
    private val row: OwnedMediaRow,
) : MediaContent {

    override val mediaId: MediaId = MediaId.parse(row.mediaId)
    override val size: Long = row.sizeBytes
    override val contentType: String = row.mimeType.ifBlank { DEFAULT_MIME }

    private var descriptor: ParcelFileDescriptor? = null
    private var channel: FileChannel? = null

    override fun read(offset: Long, length: Int): ByteArray {
        if (length <= 0 || offset >= size) return ByteArray(0)
        val open = channel ?: openChannel()
        val buffer = ByteBuffer.allocate(length)
        val read = open.read(buffer, offset)
        if (read <= 0) return ByteArray(0)
        val bytes = buffer.array()
        return if (read == bytes.size) bytes else bytes.copyOf(read)
    }

    private fun openChannel(): FileChannel {
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(row.treeUri), row.documentId)
        val open = resolver.openFileDescriptor(uri, "r")
            ?: throw IOException("no descriptor for $uri")
        descriptor = open
        // The stream is a view on the descriptor's file description; closing the descriptor closes
        // it, so the stream itself is never closed here.
        return FileInputStream(open.fileDescriptor).channel.also { channel = it }
    }

    override fun close() {
        channel = null
        runCatching { descriptor?.close() }
        descriptor = null
    }

    private companion object {
        const val DEFAULT_MIME = "video/mp4"
    }
}

/** What a viewer needs to start playing a peer's title. */
data class StreamTicket(
    val mediaId: MediaId,
    val title: String,
    val url: String,
    val token: String,
    val pin: ByteArray,
    val resumeAtMs: Long,
)

/**
 * The pinned client's view of one stream: a token for one URI, and a way to get another.
 *
 * One ticket, one token, so `tokenFor` ignores the URI — the data source only ever reaches the one
 * URL the ticket names. A renewal is another `StreamOpen` on the control channel, which is exactly
 * what the owner's token table expects.
 */
class SessionTokenProvider(
    initialToken: String,
    private val renewer: () -> String?,
) : PinnedMediaDataSource.TokenProvider {

    @Volatile
    private var token: String = initialToken

    override fun tokenFor(uri: Uri): String = token

    override fun renew(uri: Uri): Boolean {
        val fresh = renewer() ?: return false
        token = fresh
        return true
    }

    override fun sslsSocketFactoryFor(pin: ByteArray): SSLSocketFactory =
        PinnedTls.clientContext(pin).socketFactory as SSLSocketFactory
}

/**
 * Both halves of peer playback: this phone serving what it shares, and this phone watching what a
 * peer shares.
 *
 * **Serving.** The catalogue is built from `grantedOwnedRows`, a join against the grant table, so a
 * title the owner has hidden cannot be described to a peer even by accident. A `StreamOpen` is
 * answered only after trust (the channel exists) and the grant itself are checked, and the token it
 * issues is re-checked on every range request by [MediaServer] — the three enforcement points of
 * docs/08 section 4, all of them on the path a byte actually takes.
 *
 * **Watching.** The viewer asks for one title, waits for the owner's token, and hands the pinned
 * data source a URL and a token. It never learns a path or a file name (contract R1): a `mediaId`,
 * a title, a size and a duration is everything a catalogue page carries.
 *
 * Everything here is synchronous and off the main thread by construction: the control loop calls in,
 * and so does a `DataSource` loader thread.
 */
class PeerStreaming(
    private val database: CineMeshDatabase,
    private val resolver: ContentResolver,
    private val tls: TlsIdentity,
    private val selfDeviceId: DeviceId,
    private val batteryPct: () -> Int?,
    private val onLibraryChanged: () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : Closeable {

    private val tokens = TokenTable(nowMs)

    @Volatile
    private var server: MediaServer? = null

    /** One pending "give me a token" per title, answered by `StreamOpened`. */
    private val pending = ConcurrentHashMap<String, CompletableDeferred<EnvelopeBody.StreamOpened>>()

    /**
     * Poster asks in flight, by media id.
     *
     * Separate from [pending] because the two answers are different messages and a title can be both
     * playing and having its frame drawn; one map with two body types would need a cast per lookup.
     */
    private val posterPending = ConcurrentHashMap<String, CompletableDeferred<EnvelopeBody.PosterReply>>()

    /** The tokens this phone holds as a viewer, so it can revoke them when it stops watching. */
    private val viewerTokens = ConcurrentHashMap<String, StreamToken>()

    /** The catalogue version this phone advertises; bumped whenever the pages it sends change. */
    @Volatile
    private var catalogVersion: Long = 1L

    // ---- serving ----------------------------------------------------------------------

    /**
     * Answers a `CatalogRequest` with everything this phone currently grants.
     *
     * A full page, not a delta: `CATALOG_PAGE_SIZE` bounds one page and a phone's library is 71
     * titles on the bench and 500 on a big card, so the delta machinery would save a round trip and
     * cost a reconciliation bug. The page carries `catalogVersion`, so a delta can be added later
     * without changing what a receiver stores.
     */
    fun onCatalogRequest(peer: ControlPeer, request: EnvelopeBody.CatalogRequest) = advertise(peer)

    /**
     * Sends the current catalogue to one peer.
     *
     * Called on link-up, on every `CatalogRequest`, and again whenever the owner changes what they
     * share — a friend's grid has to lose a title the moment it is withdrawn, not at the next launch.
     */
    fun advertise(peer: ControlPeer) {
        // Every granted title, in pages: a big card holds more than one frame's worth, and a
        // library that stopped at the first page silently hid everything after title 200.
        val rows = database.grantedOwnedRows(limit = MAX_ADVERTISED)
        val version = catalogVersion
        val pages = rows.chunked(PAGE_SIZE).ifEmpty { listOf(emptyList()) }
        runCatching {
            pages.forEachIndexed { index, chunk ->
                peer.send(
                    EnvelopeBody.CatalogPage(
                        entries = chunk.map { entryOf(it, version) },
                        catalogVersion = version,
                        more = index < pages.lastIndex,
                        page = index,
                    ),
                )
            }
        }
        Log.i(TAG, "catalog: sent ${rows.size} titles in ${pages.size} page(s) to ${peer.peer.displayName}")
    }

    /** Pages of a catalogue still arriving, by owner: replaced as a whole once the last one lands. */
    private val partialCatalogs = ConcurrentHashMap<String, MutableList<CatalogEntry>>()

    /** A viewer that just linked up gets the catalogue without asking twice. */
    fun onLinked(peer: ControlPeer) {
        runCatching { peer.send(EnvelopeBody.CatalogRequest(sinceVersion = 0, pageSize = PAGE_SIZE)) }
    }

    /**
     * A viewer wants a byte stream. Trust has already been checked: the caller only reaches here
     * over an authenticated channel from a peer in the trust set. The grant is checked here, and so
     * is the file itself, because a row that lost its file must not produce a token.
     */
    fun onStreamOpen(peer: ControlPeer, request: EnvelopeBody.StreamOpen) {
        val mediaId = runCatching { MediaId.parse(request.mediaId) }.getOrNull()
        val granted = mediaId != null && database.grantAllows(request.mediaId, peer.peer.deviceId.value)
        val row = mediaId?.let { database.ownedMediaById(it.value) }?.takeIf { !it.deleted }
        if (mediaId == null || !granted || row == null) {
            Log.i(TAG, "stream: refused ${request.mediaId.take(8)} for ${peer.peer.displayName}")
            peer.send(
                EnvelopeBody.StreamOpened(
                    mediaId = request.mediaId,
                    reason = ReasonCode.PERMISSION_REVOKED.asWire(),
                ),
            )
            return
        }
        startServerIfNeeded()
        val grant = tokens.issue(mediaId, peer.peer.deviceId, StreamPurpose.IN_APP)
        peer.send(
            EnvelopeBody.StreamOpened(
                mediaId = mediaId.value,
                streamToken = grant.token.value,
                expiresAtEpochMs = grant.expiresAtMs,
                reason = ReasonCode.OK.asWire(),
                maxConcurrent = Cinemesh.MAX_STREAMS_PER_SOURCE,
            ),
        )
        Log.i(TAG, "stream: opened '${row.title}' for ${peer.peer.displayName}")
    }

    private fun startServerIfNeeded() {
        if (server != null) return
        val started = MediaServer(
            identity = tls,
            tokens = tokens,
            content = { mediaId ->
                // The serve-time check: the grant is re-read for every response, so a title
                // withdrawn a second ago cannot keep streaming because it was opened a minute ago.
                val row = database.ownedMediaById(mediaId.value)
                if (row == null || row.deleted || database.grantFor(row.mediaId) == null) {
                    null
                } else {
                    runCatching { SafMediaContent(resolver, row) }.getOrNull()
                }
            },
            onRequest = { outcome -> Log.d(TAG, "serve: ${outcome.what} ${outcome.status}") },
        )
        server = started
        runCatching { started.start() }
            .onSuccess { Log.i(TAG, "media server listening on $it") }
            .onFailure {
                Log.w(TAG, "media server could not start: $it")
                server = null
            }
    }

    // ---- watching ---------------------------------------------------------------------

    /**
     * Asks a peer for one title and waits for its token.
     *
     * Blocking with a timeout, because the caller is a coroutine on IO and the alternative — a
     * callback into a screen that may have gone — is a leak. `null` means "no", and the reason is
     * already in the log; the screen says one sentence either way.
     */
    suspend fun requestStream(
        peer: ControlPeer,
        mediaId: MediaId,
        resumeAtMs: Long,
        timeoutMs: Long = STREAM_REQUEST_TIMEOUT_MS,
    ): StreamTicket? {
        val answer = CompletableDeferred<EnvelopeBody.StreamOpened>()
        val key = keyOf(peer.peer.deviceId, mediaId.value)
        pending[key] = answer
        val sent = runCatching {
            peer.send(
                EnvelopeBody.StreamOpen(
                    mediaId = mediaId.value,
                    resumeAtMs = resumeAtMs,
                    purpose = StreamPurpose.IN_APP.asWire(),
                ),
            )
        }.isSuccess
        if (!sent) {
            pending.remove(key, answer)
            return null
        }
        val opened = withTimeoutOrNull(timeoutMs) { answer.await() }
        pending.remove(key, answer)
        if (opened == null || opened.streamToken.isBlank()) return null

        // The link's own address first: it is the phone that just answered, so it is the phone
        // serving the bytes. The trust record's last-known address is the fallback, and its absence
        // must not produce `https://:47801` — a URL that parses to nothing.
        val host = peer.remoteHost
            ?: addressOf(peer.peer.deviceId)?.first
            ?: return null
        viewerTokens[mediaId.value] = StreamToken(opened.streamToken)
        val title = database.remoteTitle(peer.peer.deviceId.value, mediaId.value) ?: "CineMesh"
        return StreamTicket(
            mediaId = mediaId,
            title = title,
            url = "https://$host:${Cinemesh.MEDIA_PORT}/v1/media/${mediaId.value}",
            token = opened.streamToken,
            pin = peer.peer.tlsPin,
            resumeAtMs = resumeAtMs,
        )
    }

    /** A `StreamOpened` from a peer: completes whatever asked for that title. */
    fun onStreamOpened(from: DeviceId, opened: EnvelopeBody.StreamOpened) {
        pending[keyOf(from, opened.mediaId)]?.complete(opened)
    }

    private fun keyOf(owner: DeviceId, mediaId: String) = "${owner.value}/$mediaId"

    /**
     * One poster frame from a peer that owns the title.
     *
     * Returns the JPEG, an **empty** array when the peer answered that it has none (a refusal, a file
     * it cannot decode), or null when no answer came at all — the caller retries the null case on the
     * next catalogue and never the refusal, which is the difference between a flaky link and a title
     * with no artwork.
     */
    suspend fun requestPoster(
        peer: ControlPeer,
        mediaId: MediaId,
        width: Int,
        timeoutMs: Long = POSTER_TIMEOUT_MS,
    ): ByteArray? {
        val answer = CompletableDeferred<EnvelopeBody.PosterReply>()
        val key = keyOf(peer.peer.deviceId, mediaId.value)
        posterPending[key] = answer
        val sent = runCatching {
            peer.send(EnvelopeBody.PosterRequest(mediaId = mediaId.value, width = width))
        }.isSuccess
        val reply = if (!sent) null else withTimeoutOrNull(timeoutMs) { answer.await() }
        posterPending.remove(key, answer)
        return reply?.jpeg
    }

    /** A `PosterReply` from a peer: completes whatever asked for that frame. */
    fun onPosterReply(from: DeviceId, reply: EnvelopeBody.PosterReply) {
        posterPending[keyOf(from, reply.mediaId)]?.complete(reply)
    }

    /**
     * Renews a token from the media loader's thread.
     *
     * `PinnedMediaDataSource.renew` is synchronous because a `DataSource` call is, and a token lives
     * 120 s while a film runs 23 minutes, so renewal is the normal path rather than an error path.
     * Blocking here is bounded by [timeoutMs] and happens on a loader thread, never on the UI thread.
     */
    fun renewBlocking(peer: ControlPeer, mediaId: MediaId, timeoutMs: Long = 5_000): String? {
        val answer = CompletableDeferred<EnvelopeBody.StreamOpened>()
        val key = keyOf(peer.peer.deviceId, mediaId.value)
        pending[key] = answer
        val sent = runCatching {
            peer.send(
                EnvelopeBody.StreamOpen(
                    mediaId = mediaId.value,
                    purpose = StreamPurpose.IN_APP.asWire(),
                ),
            )
        }.isSuccess
        val opened = if (!sent) {
            null
        } else {
            runBlocking { withTimeoutOrNull(timeoutMs) { answer.await() } }
        }
        pending.remove(key, answer)
        return opened?.streamToken?.takeIf { it.isNotBlank() }
    }

    /** A peer's catalogue page replaced what this phone knew about it. */
    fun onCatalogPage(ownerDeviceId: DeviceId, ownerDisplayName: String, page: EnvelopeBody.CatalogPage) {
        val owner = ownerDeviceId.value
        // Page 0 starts a fresh catalogue; later pages add to it; the last one replaces the store.
        val collected = if (page.page == 0) {
            ArrayList<CatalogEntry>().also { partialCatalogs[owner] = it }
        } else {
            partialCatalogs.getOrPut(owner) { ArrayList() }
        }
        synchronized(collected) { collected += page.entries }
        if (page.more) return
        partialCatalogs.remove(owner)
        val entries = synchronized(collected) { collected.distinctBy { it.mediaId } }
        val rows = entries.map { entry ->
            RemoteEntryRow(
                ownerDeviceId = ownerDeviceId.value,
                mediaId = entry.mediaId,
                title = entry.title.ifBlank { "Untitled" },
                titleNorm = entry.title.lowercase().trim(),
                kind = entry.kind.value,
                season = entry.season.takeIf { it > 0 },
                episode = entry.episode.takeIf { it > 0 },
                durationMs = entry.durationMs.takeIf { it > 0 },
                sizeBytes = entry.sizeBytes,
                quickHash = entry.quickHash.takeIf { it.isNotEmpty() },
                contentKey = entry.quickHash.takeIf { it.isNotEmpty() }?.toHex(),
                posterRev = entry.posterRev,
                videoHeight = entry.videoHeight.takeIf { it > 0 },
                titleSource = entry.titleSource.value,
                addedEpochMs = entry.addedEpochMs,
                catalogVersion = page.catalogVersion,
                subtitlesJson = "[]",
                audioTracksJson = "[]",
                localConflict = false,
                syncedEpochMs = nowMs(),
            )
        }
        val availability = rows.map { row ->
            AvailabilityRow(
                ownerDeviceId = row.ownerDeviceId,
                mediaId = row.mediaId,
                online = true,
                activeStreams = 0,
                maxStreams = 1,
                accepting = true,
                batteryPct = UNKNOWN_BATTERY,
                thermal = ThermalState.NOMINAL,
                updatedEpochMs = nowMs(),
            )
        }
        database.replaceRemoteCatalog(ownerDeviceId.value, ownerDisplayName, rows, availability)
        Log.i(TAG, "catalog: ${rows.size} titles from ${ownerDeviceId.value.take(6)}")
        onLibraryChanged()
    }

    /** The owner withdrew titles, or the peer went away: stop watching what is no longer shared. */
    fun forget(ownerDeviceId: DeviceId) {
        database.clearRemoteCatalog(ownerDeviceId.value)
        onLibraryChanged()
    }

    /**
     * The owner unshared a title on this phone. Any stream of it stops at the next request, including
     * one this phone happens to be serving this very second.
     */
    fun withdraw(mediaIds: Collection<MediaId>) {
        if (mediaIds.isEmpty()) return
        var stopped = 0
        for (mediaId in mediaIds) {
            stopped += tokens.revokeForMedia(mediaId)
            catalogVersion++
        }
        if (stopped > 0) Log.i(TAG, "stream: stopped $stopped live stream(s) after a withdraw")
    }

    override fun close() {
        runCatching { server?.close() }
        server = null
        tokens.revokeAll()
    }

    // ---- helpers ----------------------------------------------------------------------

    /** The peer's media port, as `host:port`-free host, from its last signed address record. */
    private fun addressOf(deviceId: DeviceId): Pair<String, Int>? {
        val peer = database.trustedPeers().firstOrNull { it.deviceId == deviceId.value } ?: return null
        // The column holds a JSON array written by the trust mirror (`["10.0.0.4:47802"]`), so the
        // brackets and quotes are stripped before the port is dropped.
        val first = peer.addressesJson
            .split(',')
            .firstOrNull { it.isNotBlank() }
            ?.trim { character -> character in "[]\" \n" }
            ?: return null
        val host = first.removePrefix("https://").removePrefix("http://").substringBefore(':')
        return host.takeIf { it.isNotBlank() }?.let { it to Cinemesh.MEDIA_PORT }
    }

    private fun entryOf(row: OwnedMediaRow, version: Long): CatalogEntry = CatalogEntry(
        mediaId = row.mediaId,
        title = row.title,
        kind = row.kind.asWire(),
        season = row.season ?: 0,
        episode = row.episode ?: 0,
        durationMs = row.durationMs ?: 0L,
        sizeBytes = row.sizeBytes,
        quickHash = row.quickHash ?: ByteArray(0),
        ownerDeviceId = selfDeviceId.value,
        posterRev = row.posterRev,
        videoHeight = row.videoHeight ?: 0,
        titleSource = row.titleSource.asWire(),
        addedEpochMs = row.addedEpochMs,
        year = row.year ?: 0,
    )

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "CineMesh"
        const val PAGE_SIZE = 200
        const val MAX_ADVERTISED = 20_000
        const val UNKNOWN_BATTERY = 50
        const val STREAM_REQUEST_TIMEOUT_MS = 8_000L

        /**
         * A poster is one cached file read on the peer, so 6 s is generous; it exists to bound a
         * stalled link, not to make artwork slow.
         */
        const val POSTER_TIMEOUT_MS = 6_000L
    }
}
