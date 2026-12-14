package com.cinemesh.app.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryRepository
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.SharedFolder
import com.cinemesh.core.domain.SourceRef
import com.cinemesh.core.library.CineMeshDatabase
import com.cinemesh.core.library.FileRecord
import com.cinemesh.core.library.FilenameParser
import com.cinemesh.core.library.MetadataProbe
import com.cinemesh.core.library.OwnedMediaRow
import com.cinemesh.core.library.ParsedTitle
import com.cinemesh.core.library.PreviousRow
import com.cinemesh.core.library.QuickHash
import com.cinemesh.core.library.SafScanner
import com.cinemesh.core.library.ScanDiffClassifier
import com.cinemesh.core.library.ScannedFile
import com.cinemesh.core.library.SeekableInput
import com.cinemesh.core.library.SharePolicy
import com.cinemesh.core.library.VideoMetadata
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GrantScope
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.TitleSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The library, for real: folders the user picked, scanned into the store, read back as one grid, and
 * published to the group only as far as the owner allows.
 *
 * This replaces the demo catalogue. The path is the documented one (docs/08): enumerate with
 * `SafScanner`, classify with `ScanDiffClassifier` so a rescan can never delete a library, write
 * `owned_media` rows, and read the merged view — the same query a peer's catalogue will feed once
 * streaming lands, so the screen does not change shape when that arrives.
 *
 * Four details that matter more than they look:
 *  - a `mediaId` is minted once per document and then kept, because grants, resume positions and
 *    poster revisions hang off it;
 *  - `content_key` is the quick hash, so two copies of one film collapse into one title;
 *  - the hash is taken before the row is written, so a file that moves can be re-adopted rather
 *    than re-added under a new id;
 *  - **scanning publishes nothing.** What a peer may see is a separate decision, resolved by
 *    [SharePolicy] from the folder the title came from and any pin the owner set on the title, and
 *    written into `owned_grant` — the one table a media request reads (ADR-0018).
 */
class LiveLibraryRepository(
    private val context: Context,
    private val database: CineMeshDatabase,
    private val folderStore: MediaFolders,
    /**
     * Told which titles just entered or left the shared set, so a peer's grid and any live stream of
     * one are corrected at once rather than at the next scan.
     */
    private val onSharingChanged: (Collection<MediaId>) -> Unit = {},
) : LibraryRepository {

    private val _state = MutableStateFlow<LibraryState>(LibraryState.Loading)
    override val state: StateFlow<LibraryState> = _state.asStateFlow()

    private val _folders = MutableStateFlow<List<SharedFolder>>(emptyList())
    override val folders: StateFlow<List<SharedFolder>> = _folders.asStateFlow()

    private val busy = AtomicBoolean(false)
    private val resolver = context.contentResolver

    /** The titles currently granted, as of the last reconcile. Drives the "private" marker. */
    private var sharedIds: Set<String> = emptySet()

    /**
     * The uri a title can be opened by, or null when it is not this phone's own file.
     *
     * Rebuilt from the tree and the document id rather than stored, so a file that was moved inside
     * the same tree still opens.
     */
    fun documentUriFor(mediaId: MediaId): String? = database.ownedMediaById(mediaId.value)
        ?.let { row -> DocumentsContract.buildDocumentUriUsingTree(Uri.parse(row.treeUri), row.documentId).toString() }

    override suspend fun refresh() = scan()

    /**
     * A peer's catalogue changed. No folder is walked — the merged view already reads
     * `remote_catalog_entry`, so re-publishing is enough to make a friend's phone appear or vanish.
     */
    override fun onPeersChanged() = publish()

    override suspend fun addFolder(treeUri: String) {
        // Picking a folder is the publishing act: the user chose this directory, so its titles go
        // out (ADR-0018). Anything they want kept back is one switch away, and the folder itself can
        // be paused without losing it.
        folderStore.add(treeUri, shared = true)
        scan()
    }

    override suspend fun setTitleShared(mediaId: MediaId, shared: Boolean) = withContext(Dispatchers.IO) {
        val row = database.ownedMediaById(mediaId.value) ?: return@withContext
        val folder = folderStore.all().firstOrNull { it.treeUri == row.treeUri }
        if (shared == (folder?.shared ?: false)) {
            // The pin agrees with the folder, so holding it would only be a second copy of the same
            // answer — and it would survive a later folder change the owner did not intend it to.
            database.clearShareOverride(mediaId.value)
        } else {
            database.setShareOverride(mediaId.value, shared)
        }
        reconcile()
        publish()
    }

    override suspend fun setFolderShared(treeUri: String, shared: Boolean) = withContext(Dispatchers.IO) {
        folderStore.setShared(treeUri, shared)
        reconcile()
        publish()
    }

    override suspend fun removeFolder(treeUri: String) = withContext(Dispatchers.IO) {
        // The file is still on the phone; CineMesh just stops looking at it. Tombstoning keeps the
        // ids, so re-adding the folder re-adopts the rows with their resume positions intact.
        for (row in database.ownedMediaFor(treeUri)) {
            database.deleteGrant(row.mediaId)
            database.markRemoved(row.mediaId)
        }
        folderStore.remove(treeUri)
        reconcile()
        publish()
    }

    override suspend fun recordProgress(mediaId: MediaId, positionMs: Long) = withContext(Dispatchers.IO) {
        val row = database.ownedMediaById(mediaId.value) ?: return@withContext
        database.recordProgress(mediaId.value, positionMs, row.durationMs ?: 0L, completed = false)
        // The grid and "Continue watching" read the position out of the same page, so a position
        // written without a re-read stays invisible until the next scan. This is the write that
        // makes the difference between "resumed where you stopped" and "started over".
        publish()
    }

    override suspend fun clearProgress(mediaId: MediaId) = withContext(Dispatchers.IO) {
        val row = database.ownedMediaById(mediaId.value) ?: return@withContext
        // "Finished" is how the store forgets a position: it resets to zero and keeps the row.
        database.recordProgress(mediaId.value, 0L, row.durationMs ?: 0L, completed = true)
        publish()
    }

    /**
     * One pass over every granted folder, then one reconcile, then one read of the merged grid.
     *
     * Guarded: a second refresh while the first is walking a card full of films would hash
     * everything twice and write the same rows twice.
     */
    private suspend fun scan() = withContext(Dispatchers.IO) {
        if (!busy.compareAndSet(false, true)) return@withContext
        try {
            val permissions = folderStore.all()
            if (permissions.isEmpty()) {
                _folders.value = emptyList()
                // A phone with no folder of its own is not a phone with an empty grid. The merged
                // view is where a friend's titles live, and this phone is expected to watch them:
                // deciding the grid from the folder list alone left a viewer staring at "No folder
                // yet" while the other phone's library sat in the database.
                reconcile()
                publish()
                return@withContext
            }
            _state.value = LibraryState.Loading
            val scanner = SafScanner(resolver)
            val probe = MetadataProbe(resolver)
            for (permission in permissions) {
                runCatching { scanTree(scanner, probe, permission.treeUri) }
                    .onFailure { Log.w(TAG, "scan of ${permission.treeUri} failed: $it") }
            }
            reconcile()
            publish()
        } finally {
            busy.set(false)
        }
    }

    private fun scanTree(scanner: SafScanner, probe: MetadataProbe, treeUri: String) {
        val tree = Uri.parse(treeUri)
        val walk = scanner.scan(tree)
        // Live rows plus tombstones: the tombstones are what lets a file that was deleted and then
        // put back keep its id, and so its resume position and its grants.
        val previous = database.ownedMediaFor(treeUri).map { row ->
            PreviousRow(
                documentId = row.documentId,
                lastModified = row.lastModified,
                sizeBytes = row.sizeBytes,
                mediaId = row.mediaId,
                quickHash = row.contentKey,
                deleted = row.deleted,
            )
        } + database.tombstonesFor(treeUri)
        // The hashes are computed for the files the diff asks about, not for the walk: an unchanged
        // file is never re-read, which is what keeps a rescan of a full card cheap.
        val scanned = walk.records.map { record ->
            ScannedFile(
                documentId = record.documentId,
                lastModified = record.lastModified ?: 0L,
                sizeBytes = record.sizeBytes ?: 0L,
                quickHash = null,
            )
        }
        val diff = ScanDiffClassifier.classify(previous, scanned, walk.completedWalk)

        // Rows written by an older parser keep their file facts but get today's title rules.
        val byDocument = walk.records.associateBy { it.documentId }
        for (row in database.ownedMediaFor(treeUri)) {
            if (row.deleted || row.parseVersion >= PARSER_VERSION) continue
            val record = byDocument[row.documentId] ?: continue
            val parsed = titled(FilenameParser.parse(record.displayName), record)
            database.upsertOwnedMedia(
                row.copy(
                    title = if (row.titleSource == TitleSource.FILENAME) parsed.title else row.title,
                    titleNorm = if (row.titleSource == TitleSource.FILENAME) parsed.title.lowercase().trim() else row.titleNorm,
                    parsedTitle = parsed.title,
                    parsedSeason = parsed.season,
                    parsedEpisode = parsed.episode,
                    parseVersion = PARSER_VERSION,
                ),
            )
        }

        for (entry in diff.added + diff.touched + diff.moved) {
            val record = walk.records.firstOrNull { it.documentId == entry.documentId } ?: continue
            database.upsertOwnedMedia(buildRow(tree, record, probe, keepMediaId = entry.mediaId))
        }
        // A tombstone whose file is still there has to be brought back by hand. The classifier calls
        // it "unchanged" — same document id, same size, same timestamp — and an unchanged row costs
        // no write, which is exactly right for a live row and exactly wrong for a deleted one: the
        // row keeps `deleted = 1` and the title stays invisible. This is the path that makes
        // "stop using this folder", then pick it again, restore the library instead of emptying it.
        for (entry in diff.unchanged) {
            val tombstone = previous.firstOrNull { it.documentId == entry.documentId && it.deleted }
                ?: continue
            val record = walk.records.firstOrNull { it.documentId == entry.documentId } ?: continue
            database.upsertOwnedMedia(buildRow(tree, record, probe, keepMediaId = tombstone.mediaId))
        }
        for (entry in diff.removed) {
            entry.mediaId?.let { mediaId ->
                database.markRemoved(mediaId)
                // docs/08 section 9: a removed file loses its grant in the same breath.
                database.deleteGrant(mediaId)
            }
        }
        Log.i(
            TAG,
            "scan ${tree.lastPathSegment}: ${walk.records.size} files, +${diff.added.size} " +
                "~${diff.touched.size} >${diff.moved.size} -${diff.removed.size}",
        )
    }

    /**
     * Re-derives every grant from the owner's intent and writes it.
     *
     * Runs after a scan, after a folder switch and after a title switch, so the grant table is never
     * a step behind what the owner sees on screen — the one thing that must never be true is "the
     * switch says private and the table says shared". Idempotent by construction: it reads the rows,
     * decides, and writes the difference, so running it twice writes nothing the second time.
     */
    private fun reconcile() {
        val titles = database.allOwnedTitles()
        val permissions = folderStore.all()
        val sharedFolders = permissions.filter { it.shared }.mapTo(HashSet()) { it.treeUri }
        val decisions = SharePolicy.decide(
            titles = titles,
            sharedFolders = sharedFolders,
            overrides = database.shareOverrides(),
        )

        val previously = sharedIds
        var granted = 0
        for (decision in decisions) {
            if (decision.visibleToGroup) {
                granted++
                database.upsertGrant(decision.mediaId, GrantScope.GROUP, emptySet())
            } else {
                database.deleteGrant(decision.mediaId)
            }
        }
        sharedIds = decisions.filter { it.visibleToGroup }.mapTo(HashSet()) { it.mediaId }

        // A change to the shared set is not a UI state: someone may be watching one of these films
        // right now, and someone else's grid is showing the old list. Both halves matter — a title
        // that left has its tokens revoked so the next range request is refused, and a title that
        // came back has to be re-advertised or the peer's library keeps saying it is gone.
        val changed = previously.union(sharedIds) - previously.intersect(sharedIds)
        if (changed.isNotEmpty()) onSharingChanged(changed.mapNotNull { MediaId.parse(it) })

        // Per-folder totals for the sharing screen, counted off the same decision list so the numbers
        // can never disagree with what is actually advertised.
        val stats = HashMap<String, Pair<Int, Int>>()
        val treeOf = titles.associate { it.mediaId to it.treeUri }
        for (decision in decisions) {
            val tree = treeOf[decision.mediaId] ?: continue
            val (total, sharedCount) = stats[tree] ?: (0 to 0)
            stats[tree] = (total + 1) to (sharedCount + if (decision.visibleToGroup) 1 else 0)
        }
        _folders.value = permissions.toSharedFolders(stats)
        Log.i(TAG, "share: $granted of ${titles.size} titles visible to the group")
    }

    private fun buildRow(
        tree: Uri,
        record: FileRecord,
        probe: MetadataProbe,
        keepMediaId: String?,
    ): OwnedMediaRow {
        val parsed = titled(FilenameParser.parse(record.displayName), record)
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, record.documentId)
        val metadata = runCatching { probe.probe(document) }.getOrDefault(VideoMetadata.UNKNOWN)
        val hash = runCatching { quickHashOf(document, record.sizeBytes ?: 0L) }.getOrNull()
        return OwnedMediaRow(
            mediaId = keepMediaId ?: mintMediaId(record.documentId),
            treeUri = tree.toString(),
            documentId = record.documentId,
            displayName = record.displayName,
            mimeType = record.mimeType,
            sizeBytes = record.sizeBytes ?: 0L,
            lastModified = record.lastModified ?: 0L,
            quickHash = hash,
            contentKey = hash?.toHex(),
            title = parsed.title,
            titleNorm = parsed.title.lowercase().trim(),
            parsedTitle = parsed.title,
            parsedSeason = parsed.season,
            parsedEpisode = parsed.episode,
            season = parsed.season,
            episode = parsed.episode,
            kind = parsed.kind,
            titleSource = TitleSource.FILENAME,
            year = parsed.year,
            videoHeight = metadata.videoHeight,
            durationMs = metadata.durationMs,
            addedEpochMs = record.lastModified ?: System.currentTimeMillis(),
            posterRev = 0,
            posterState = 0,
            subtitlesJson = "[]",
            audioTracksJson = "[]",
            scanState = 0,
            parseVersion = PARSER_VERSION,
            deleted = false,
        )
    }

    /**
     * The structural hash of one file, read through one descriptor.
     *
     * The descriptor is the handle that owns the file: the stream is opened on it and never closed
     * on its own, because closing the stream closes the same descriptor the `use` block closes, and
     * closing a raw fd twice can land on whatever was allocated in between. `QuickHash` asks for two
     * edges, so the channel is positioned rather than the stream re-opened.
     */
    private fun quickHashOf(document: Uri, sizeHint: Long): ByteArray? {
        val descriptor = resolver.openFileDescriptor(document, "r") ?: return null
        return descriptor.use { open ->
            val size = open.sizeOf(sizeHint)
            if (size <= 0L) return@use null
            val channel = FileInputStream(open.fileDescriptor).channel
            val input = object : SeekableInput {
                override fun size(): Long = size

                override fun read(offset: Long, into: ByteArray): Int = runCatching {
                    channel.position(offset)
                    channel.read(ByteBuffer.wrap(into))
                }.getOrDefault(-1)
            }
            QuickHash.compute(input)
        }
    }

    /** `statSize` is -1 when the provider will not say, which is what the walk's size is for. */
    private fun ParcelFileDescriptor.sizeOf(sizeHint: Long): Long {
        val stated = runCatching { statSize }.getOrDefault(-1L)
        return if (stated > 0L) stated else sizeHint
    }

    /**
     * Reads the grid back out and hands it to the screens.
     *
     * Every empty outcome is reported as [LibraryState.EmptyReason.NO_FOLDER], including "the folder
     * is there but holds no videos": both are fixed by the same button, and until peers can feed
     * this view there is no other way for the library to be empty.
     *
     * A failing read is a [LibraryState.Failed], not an exception on the caller's scope: a query
     * that breaks must produce the error card with its next step, never a phone that closes the app
     * while the user is looking at their library.
     */
    private fun publish() {
        runCatching {
            val rows = database.mergedPage(limit = MERGED_PAGE, offset = 0)
            // A peer's catalogue row carries its device id, and the grid has to print a name: the
            // trusted set is the only place that knows it, so it is read once for the whole page.
            val peerNames = database.trustedPeers().associate { it.deviceId to it.displayName }
            val items = rows.mapNotNull { row ->
                val mediaId = row.preferredMediaId
                    ?.let { runCatching { MediaId.parse(it) }.getOrNull() }
                    ?: return@mapNotNull null
                val owned = database.ownedMediaById(mediaId.value)
                LibraryItem(
                    mediaId = mediaId,
                    title = row.displayTitle ?: owned?.title ?: "Untitled",
                    kind = row.kind,
                    season = row.season,
                    episode = row.episode,
                    year = owned?.year,
                    durationMs = row.durationMs,
                    sizeBytes = owned?.sizeBytes ?: 0L,
                    videoHeight = row.videoHeight,
                    sources = sourcesOf(row.sources, peerNames),
                    resumeAtMs = database.resumeFor(mediaId.value),
                    addedAtMs = row.addedEpochMs,
                    posterKey = mediaId.value,
                    // The granted set decides the marker, not a second guess at the policy: what the
                    // screen says and what a peer could open come from the same decision.
                    sharedWithGroup = owned != null && mediaId.value in sharedIds,
                )
            }
            _state.value = if (items.isEmpty()) {
                LibraryState.Empty(emptyReason())
            } else {
                LibraryState.Content(items = items, lastUpdatedMs = System.currentTimeMillis())
            }
        }.onFailure { failure ->
            Log.e(TAG, "reading the library failed", failure)
            _state.value = LibraryState.Failed(
                notice = NoticeCode.NONE,
                detail = failure.javaClass.simpleName,
            )
        }
    }

    /**
     * The phones a title can come from, in the order the merged query ranked them.
     *
     * The row's own id alone is not enough: a title only a peer owns has no local row, and claiming
     * "This phone" for it produced a card that could not be opened — the tap looked for a document
     * this phone never had. `''` is this phone's entry in that list; every other entry is a peer.
     */
    private fun sourcesOf(
        encoded: String,
        peerNames: Map<String, String>,
    ): List<SourceRef> = encoded
        .split(';')
        .mapNotNull { token ->
            val parts = token.split('|')
            if (parts.size != 2) return@mapNotNull null
            val owner = parts[0]
            val online = parts[1] != "0"
            if (owner.isEmpty()) {
                SourceRef(
                    deviceId = OWN_DEVICE,
                    deviceName = "This phone",
                    online = true,
                    isOwn = true,
                )
            } else {
                val deviceId = runCatching { DeviceId.parse(owner) }.getOrNull()
                    ?: return@mapNotNull null
                SourceRef(
                    deviceId = deviceId,
                    deviceName = peerNames[owner] ?: "A phone",
                    online = online,
                    isOwn = false,
                )
            }
        }

    /**
     * Why the grid is empty, in the words the screen will use.
     *
     * An empty grid means two very different things: this phone has nothing to show and should be
     * offered a folder, or it is in a group whose phones share nothing right now and should be told
     * to look at Devices. Asking the trusted set is what separates them.
     */
    private fun emptyReason(): LibraryState.EmptyReason =
        if (database.trustedPeers().isEmpty()) {
            LibraryState.EmptyReason.NO_FOLDER
        } else {
            LibraryState.EmptyReason.NO_SHARED_TITLES
        }

    private fun mintMediaId(documentId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(documentId.toByteArray())
        return MediaId.of(digest.copyOf(IDENTITY_BYTES)).value
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "CineMesh"
        const val PARSER_VERSION = 4

        /** Folder names that say "which season", never "which show". */
        private val SEASON_DIR = Regex(
            """(?i)^(?:s\d{1,2}|season[\s._-]*\d{1,2}|series[\s._-]*\d{1,2}|specials?|extras?|""" +
                """disc[\s._-]*\d+|\d{1,2})$""",
        )

        /** A display name that opens with the episode marker: the show's name is not in it. */
        private val LEADING_MARKER = Regex(
            """(?i)^(?:\[[^\]]*]\s*)*(?:s\d{1,2}[\s._-]*e\d{1,3}|\d{1,2}x\d{1,3}|ep?(?:isode)?[\s._-]*\d{1,4})\b""",
        )

        /**
         * The show a file belongs to, read off its folders when its own name only says the episode:
         * `Show/S1/S01E10-Episode_Name.mp4` is an episode of "Show", not a show called "Episode Name".
         * The nearest folder that is not a season folder wins.
         */
        internal fun showFromPath(documentId: String): String? {
            val path = documentId.substringAfter(':', documentId)
            val dirs = path.split('/').dropLast(1).filter { it.isNotBlank() }
            for (dir in dirs.asReversed()) {
                if (SEASON_DIR.matches(dir.trim())) continue
                val title = FilenameParser.parse(dir).title
                return title.takeIf { it.isNotBlank() && it != "Untitled" }
            }
            return null
        }

        internal fun titled(parsed: ParsedTitle, record: FileRecord): ParsedTitle {
            if (parsed.episode == null) return parsed
            val show = showFromPath(record.documentId) ?: return parsed
            return when {
                // `Show/S1/S01E10-Episode_Name.mp4`: the name only says the episode.
                LEADING_MARKER.containsMatchIn(record.displayName.trim()) -> parsed.copy(title = show)
                // `I'm Show/I_m_Show_S2_-_01.mkv`: the same show, but the folder kept the punctuation.
                letters(show) == letters(parsed.title) -> parsed.copy(title = show)
                else -> parsed
            }
        }

        private fun letters(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }
        const val MERGED_PAGE = 500
        const val IDENTITY_BYTES = 16

        /**
         * The source id used for this phone's own files.
         *
         * `SourceRef` only needs to say "here", and the hub holds the real device id; the library
         * port has no business reaching into it, so a local source carries the all-zero id that
         * every phone will read as "not a peer".
         */
        val OWN_DEVICE: DeviceId = DeviceId.of(ByteArray(IDENTITY_BYTES))
    }
}
