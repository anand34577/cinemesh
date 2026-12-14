package com.cinemesh.core.library

import android.content.ContentResolver
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.cinemesh.core.model.Cinemesh
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Extracts one poster frame from a video the user owns, and keeps the cache honest.
 *
 * Posters are made on the owning device from the file, never fetched: there is no code path in this
 * app that loads an image over a network, and no poster URL exists to load (docs/08 section 7).
 *
 * The frame is taken at [Cinemesh.POSTER_EXTRACT_AT_DURATION_FRACTION] of the duration rather than
 * at the start, because the first second of a film is routinely black, a fade or a title card, and
 * a black tile reads as a broken tile.
 *
 * **Cache key is `(mediaId, posterRev)`, and the revision is the invalidation.** `poster_rev` rises
 * on a re-hash, on a `lastModified` change and when a peer's `CatalogEntry.poster_rev` rises, so a
 * changed file can never be served a stale frame. File first, row second: a crash between the two
 * leaves an orphan file, which [sweepOrphans] deletes, and never a row pointing at nothing.
 *
 * Extraction is on demand — a visible tile, or a peer's `PosterRequest` — and never runs inside a
 * scan. A failure costs about 300 ms and fails identically the second time, so the caller allows one
 * retry and then lets the placeholder stand; that policy lives with the caller, and this class only
 * reports what happened.
 */
class PosterExtractor(
    private val resolver: ContentResolver,
    cacheDir: File,
    private val database: CineMeshDatabase,
) {

    /** Where posters live: `cacheDir/posters`, inside the app's cache so the system may reclaim it. */
    private val posterDir: File = File(cacheDir, POSTER_DIR_NAME)

    /** What one extraction attempt did. There is no "retry" answer: retrying is the caller's call. */
    sealed interface Result {
        /** A JPEG exists at [file] and a `poster_cache` row describes it. */
        data class Extracted(val file: File) : Result

        /** The container opened but no keyframe could be decoded at the seek point. */
        data object NoKeyframe : Result

        /** The file could not be opened or decoded at all: gone, DRM'd, truncated, revoked. */
        data object Unreadable : Result

        /** Not worth opening: the duration is unknown, so there is no seek point to seek to. */
        data object NotAttempted : Result
    }

    /**
     * @param mediaId the id the cache key and the file name are built from.
     * @param posterRev the revision the caller believes is current; a different cached revision is
     *   left alone and overwritten on success. Its file then becomes an orphan — the row names the
     *   new file — and [sweepOrphans] is what removes it at start-up.
     * @param documentUri the video itself.
     * @param durationMs from [MetadataProbe]; `0` or less means [Result.NotAttempted].
     */
    fun extract(mediaId: String, posterRev: Int, documentUri: Uri, durationMs: Long): Result {
        if (durationMs <= 0L) return Result.NotAttempted

        val target = posterFile(mediaId, posterRev)
        val cached = database.posterCacheFor(mediaId)
        if (cached?.posterRev == posterRev && target.isFile) return Result.Extracted(target)

        val frame = decodeFrame(documentUri, durationMs) ?: return Result.NoKeyframe
        val width: Int
        try {
            val scaled = scaleToPosterWidth(frame) ?: return Result.Unreadable
            try {
                width = scaled.width
                if (!posterDir.isDirectory && !posterDir.mkdirs()) return Result.Unreadable
                val written = FileOutputStream(target).use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
                if (!written) {
                    target.delete()
                    return Result.Unreadable
                }
            } finally {
                // `scaleToPosterWidth` hands back the original when it is already poster-sized.
                if (scaled !== frame) scaled.recycle()
            }
        } catch (e: IOException) {
            target.delete()
            return Result.Unreadable
        } finally {
            frame.recycle()
        }

        // Row second, file first: the sweep cleans a file whose row never arrived.
        database.upsertPosterCache(
            PosterRow(
                mediaId = mediaId,
                posterRev = posterRev,
                widthPx = width,
                fileName = target.name,
                sizeBytes = target.length(),
                origin = POSTER_ORIGIN_EXTRACTED,
                createdEpochMs = System.currentTimeMillis(),
                lastAccessEpochMs = System.currentTimeMillis(),
            ),
        )
        return Result.Extracted(target)
    }

    /** The file a `(mediaId, posterRev)` pair lives at. Read back from disk; never handed to a peer. */
    fun posterFile(mediaId: String, posterRev: Int): File = File(posterDir, posterFileName(mediaId, posterRev))

    /**
     * Deletes poster files that no `poster_cache` row claims, and returns how many went.
     *
     * Run at start-up. Between a crash mid-extraction and a row deleted under a file, orphans
     * accumulate at roughly 30 KB a time; they are also the one failure mode that a cache clean
     * cannot fix, because only the database knows which file is still wanted.
     */
    fun sweepOrphans(): Int {
        val files = posterDir.listFiles() ?: return 0
        val known = database.posterFileNames()
        var deleted = 0
        for (file in files) {
            if (!file.isFile) continue
            if (file.name in known) continue
            if (file.delete()) deleted++
        }
        return deleted
    }

    /** Opens, seeks and decodes; `null` only when the container opened but held no usable frame. */
    private fun decodeFrame(documentUri: Uri, durationMs: Long): Bitmap? {
        val atMicros = (durationMs * Cinemesh.POSTER_EXTRACT_AT_DURATION_FRACTION).toLong() * MICROS_PER_MILLI
        return try {
            resolver.openFileDescriptor(documentUri, "r")?.use { descriptor ->
                MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(descriptor.fileDescriptor)
                    retriever.getFrameAtTime(atMicros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: RuntimeException) {
            // The retriever reports a corrupt or unsupported track this way.
            null
        }
    }

    /**
     * Scales to [Cinemesh.POSTER_WIDTH_PX] wide, height from the frame's own aspect ratio. A frame
     * already at or below poster width is left alone: upscaling costs bytes and adds nothing at
     * 480 px, where the grid draws a tile a few hundred pixels wide.
     */
    private fun scaleToPosterWidth(frame: Bitmap): Bitmap? {
        if (frame.width <= 0 || frame.height <= 0) return null
        if (frame.width <= Cinemesh.POSTER_WIDTH_PX) return frame
        val height = (frame.height.toLong() * Cinemesh.POSTER_WIDTH_PX / frame.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(frame, Cinemesh.POSTER_WIDTH_PX, height, true)
    }

    private companion object {
        const val POSTER_DIR_NAME = "posters"

        /**
         * JPEG quality 80 (docs/08 section 7), which lands a 480 px frame at 25–40 KB. A local
         * constant rather than a `Cinemesh` entry: the contract's constant table has no poster
         * quality, and adding one there is a contract change, not a code change.
         */
        const val JPEG_QUALITY = 80

        /** `poster_cache.origin = 1`: extracted here, as against `2` for a peer's reply. */
        const val POSTER_ORIGIN_EXTRACTED = 1

        /** `getFrameAtTime` takes microseconds; the duration and the fraction are milliseconds. */
        const val MICROS_PER_MILLI = 1_000L
    }
}

/** `deadbeef…_3.jpg`: the media id and the revision, and nothing that names the file. */
/** The file name a `(mediaId, revision)` pair lives at, shared with whoever stores a peer's reply. */
fun posterFileName(mediaId: String, posterRev: Int): String = "${mediaId}_$posterRev.jpg"
