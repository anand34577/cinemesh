package com.cinemesh.core.designsystem.component

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One poster frame, decoded off the main thread and remembered.
 *
 * A poster is a 480 px JPEG that this phone extracted from the file it already owns (or was handed
 * by the peer that extracted it), so there is no network, no library and no downloader here: a file
 * path in, an `ImageBitmap` out. What there *is* is a hard rule about the main thread — decoding a
 * JPEG is disk I/O and allocation, and doing it in composition drops frames on a grid that scrolls.
 *
 * The cache is keyed by path, which already carries the title's revision
 * (`{mediaId}_{posterRev}.jpg`), so a changed file can never be served a stale frame.
 */
object PosterImages {

    /** About 40 frames at 480 × 270 ARGB: 20 MB of ceiling for a grid that shows nine of them. */
    private const val CACHE_BYTES = 20 * 1024 * 1024

    private val cache = object : LruCache<String, ImageBitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    /** A decoded frame if it is already in memory: what a scroll back to a card costs. */
    fun cached(path: String): ImageBitmap? = cache.get(path)

    fun put(path: String, bitmap: ImageBitmap) {
        cache.put(path, bitmap)
    }

    suspend fun load(path: String): ImageBitmap? = withContext(Dispatchers.IO) {
        decode(path)?.also { cache.put(path, it) }
    }

    /**
     * Decodes with a sampling factor chosen from the tile, so a 4K frame cannot be held at full size
     * for a 300 px card. Frames are stored at 480 px wide, which needs no sampling at all — the
     * factor exists for a poster written by another build or a future width.
     */
    private fun decode(path: String, targetWidthPx: Int = 720): ImageBitmap? {
        val file = File(path)
        if (!file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            // Halve while the result would still be at least the tile: a poster is stored at 480 px,
            // which needs no sampling, and a future larger frame costs memory, not frames.
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetWidthPx) sample *= 2
            val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            bitmap.asImageBitmap()
        } catch (failure: RuntimeException) {
            // A truncated JPEG is a poster that will be re-extracted, not a crash on a grid.
            null
        }
    }
}

/**
 * The frame for one card, or null while it is still being read.
 *
 * `produceState` keys on the path: a card that scrolls out keeps its decode in memory (the LRU), and
 * a card whose title changed gets a different path and therefore a different key.
 */
@Composable
fun rememberPoster(path: String?): State<ImageBitmap?> {
    val ready = remember(path) { path?.let(PosterImages::cached) }
    return produceState(initialValue = ready, key1 = path) {
        if (path == null) {
            value = null
            return@produceState
        }
        PosterImages.cached(path)?.let { hit ->
            value = hit
            return@produceState
        }
        value = PosterImages.load(path)
    }
}
