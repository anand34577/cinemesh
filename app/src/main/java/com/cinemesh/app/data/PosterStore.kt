package com.cinemesh.app.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryRepository
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.library.CineMeshDatabase
import com.cinemesh.core.library.PosterExtractor
import com.cinemesh.core.library.PosterRow
import com.cinemesh.core.library.posterFileName
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The poster frames a grid draws, and the work that produces them.
 *
 * Two sources, one lookup. A title this phone owns is decoded from its own file by
 * [PosterExtractor]; a peer's title is asked for over the control channel (`PosterRequest`), because
 * a viewer has no bytes to decode and the owner's own extraction is the only honest source. Both land
 * as `cacheDir/posters/{mediaId}_{rev}.jpg` with a `poster_cache` row, so the grid asks one question —
 * *what file belongs to this id* — and never cares where the frame came from.
 *
 * **Why this is a queue and not a pass.** Extraction opens the container, seeks and decodes: about
 * 200–400 ms per title. Seventy titles on the main thread is a frozen app, and seventy at once is a
 * decoder storm. Two at a time, published one by one, is a grid that fills in while you look at it.
 *
 * **What is never done here.** No network, no peer's file, no poster for a title the peer did not
 * advertise: on the serving side a request is answered only for a granted id, because a poster shows
 * a frame of a film and is exactly as private as the film.
 */
class PosterStore(
    private val context: Context,
    private val database: CineMeshDatabase,
    private val library: LibraryRepository,
    private val scope: CoroutineScope,
    /** Asks the owning phone for one frame; null when the link is down or the peer refuses. */
    private val remote: suspend (owner: DeviceId, mediaId: MediaId) -> ByteArray? = { _, _ -> null },
) {

    companion object {
        private const val TAG = "CineMesh"
        private const val POSTER_DIR = "posters"

        /** Two decoders at a time: one more than the eye can look at, one fewer than a stall. */
        private const val POSTER_WORKERS = 2

        /** `poster_cache.origin = 2`: a peer's reply, as against `1` extracted here. */
        private const val POSTER_ORIGIN_PEER = 2

        /** The width a viewer asks for: the poster width the contract already fixes, not a guess. */
        val REQUEST_WIDTH: Int = Cinemesh.POSTER_WIDTH_PX
    }

    private val work = CoroutineScope(scope.coroutineContext + SupervisorJob() + Dispatchers.IO)
    private val extractor = PosterExtractor(context.contentResolver, context.cacheDir, database)
    private val dir = File(context.cacheDir, POSTER_DIR)
    private val permits = Semaphore(POSTER_WORKERS)

    /** Ids already queued, so a re-published grid cannot queue the same frame twice at once. */
    private val queued = ConcurrentHashMap.newKeySet<String>()

    /** Ids a peer has already answered for, so a refusal is not re-asked on every scroll. */
    private val answered = ConcurrentHashMap.newKeySet<String>()

    /** Ids this session gave up on: no duration, no keyframe, or a file it cannot open. */
    private val hopeless = ConcurrentHashMap.newKeySet<String>()

    private val _paths = MutableStateFlow<Map<String, String>>(emptyMap())

    /** `mediaId → poster file path`, as the grid reads it. Grows one frame at a time. */
    val paths: StateFlow<Map<String, String>> = _paths.asStateFlow()

    init {
        work.launch { runCatching { extractor.sweepOrphans() } }
        // One collector: a scan, a new folder, a peer's catalogue or a re-share all arrive as a new
        // library state, and each one is the moment to fill in whatever frame is missing.
        scope.launch {
            library.state.collect { state ->
                if (state is LibraryState.Content) ensure(state.items)
            }
        }
    }

    /**
     * Makes sure every visible title has its frame queued, if it can have one.
     *
     * Cheap on purpose: a hit in `poster_cache` with the file present is one row read and one `isFile`
     * and costs no decode, which is why a launch over a full library settles within a second or two.
     */
    fun ensure(items: List<LibraryItem>) {
        val drawn = _paths.value
        for (item in items) {
            val mediaId = item.mediaId.value
            // Already on screen, already answered, or already given up: the map is read first because
            // it is the cheapest and the most common case, and `publish()` fires on every progress
            // write while a film plays.
            if (mediaId in drawn) continue
            if (mediaId in hopeless || mediaId in answered) continue
            if (!queued.add(mediaId)) continue
            val owned = item.isOwnedHere
            work.launch {
                try {
                    if (owned) extractOwn(mediaId) else fetchFromPeer(mediaId)
                } catch (failure: Throwable) {
                    Log.w(TAG, "poster for ${mediaId.take(6)} failed: $failure")
                } finally {
                    queued.remove(mediaId)
                }
            }
        }
    }

    /** The bytes a peer asked for, or null when this phone cannot or will not draw that frame. */
    fun bytesFor(mediaId: String): ByteArray? {
        val row = database.ownedMediaById(mediaId) ?: return null
        if (row.deleted) return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(row.treeUri), row.documentId)
        return when (val result = extractor.extract(row.mediaId, row.posterRev, uri, row.durationMs ?: 0L)) {
            is PosterExtractor.Result.Extracted -> runCatching { result.file.readBytes() }.getOrNull()
            else -> null
        }
    }

    // ---- the two ways a frame arrives ---------------------------------------------------

    private suspend fun extractOwn(mediaId: String) {
        val row = database.ownedMediaById(mediaId) ?: return
        if (row.deleted) return
        val cached = database.posterCacheFor(mediaId)
        val existing = cached?.let { File(dir, it.fileName) }
        if (existing != null && cached.posterRev == row.posterRev && existing.isFile) {
            publish(mediaId, existing)
            return
        }
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(row.treeUri), row.documentId)
        permits.withPermit {
            when (val result = extractor.extract(row.mediaId, row.posterRev, uri, row.durationMs ?: 0L)) {
                is PosterExtractor.Result.Extracted -> publish(mediaId, result.file)
                // A file with no duration or no keyframe will fail the same way next time: one
                // attempt per launch, then the duotone stands for it until the file changes.
                else -> hopeless.add(mediaId)
            }
        }
    }

    private suspend fun fetchFromPeer(mediaId: String) {
        val cached = database.posterCacheFor(mediaId)
        val existing = cached?.let { File(dir, it.fileName) }
        // The revision is the invalidation: a file at a stale revision is re-asked for, so an owner
        // who re-extracts its frame is not showing the viewer last week's picture forever.
        val current = database.remotePosterRev(mediaId)
        val fresh = cached != null && existing != null && existing.isFile &&
            (current == null || cached.posterRev == current)
        if (fresh) {
            publish(mediaId, existing!!)
            return
        }
        if (mediaId in answered) return
        val owner = database.remoteOwnerOf(mediaId)?.let { runCatching { DeviceId.parse(it) }.getOrNull() }
            ?: return
        val jpeg = remote(owner, MediaId.parse(mediaId))
        if (jpeg == null) return // the link is down: try again on the next catalogue
        answered.add(mediaId)
        if (jpeg.isEmpty()) return
        store(mediaId, jpeg, database.remotePosterRev(mediaId) ?: 0)
    }

    /**
     * Writes a JPEG a peer sent, then the row that points at it.
     *
     * Same order as the extractor, for the same reason: a crash between the two leaves an orphan file
     * that the launch sweep deletes, never a row that names nothing.
     */
    private suspend fun store(mediaId: String, jpeg: ByteArray, revision: Int) = withContext(Dispatchers.IO) {
        if (!dir.isDirectory && !dir.mkdirs()) return@withContext
        val target = File(dir, posterFileName(mediaId, revision))
        try {
            target.writeBytes(jpeg)
        } catch (failure: IOException) {
            target.delete()
            Log.w(TAG, "storing a poster for ${mediaId.take(6)} failed: $failure")
            return@withContext
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        runCatching {
            database.upsertPosterCache(
                PosterRow(
                    mediaId = mediaId,
                    posterRev = revision,
                    widthPx = bounds.outWidth.coerceAtLeast(0),
                    fileName = target.name,
                    sizeBytes = target.length(),
                    origin = POSTER_ORIGIN_PEER,
                    createdEpochMs = System.currentTimeMillis(),
                    lastAccessEpochMs = System.currentTimeMillis(),
                ),
            )
        }
        publish(mediaId, target)
    }

    private fun publish(mediaId: String, file: File) {
        val current = _paths.value
        if (current[mediaId] == file.absolutePath) return
        _paths.value = current + (mediaId to file.absolutePath)
    }
}
