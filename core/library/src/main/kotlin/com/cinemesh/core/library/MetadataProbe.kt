package com.cinemesh.core.library

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.IOException

/**
 * The two facts a probe adds, and no others.
 *
 * Both are nullable because a container can refuse either one, and "unknown" is a state the UI
 * draws differently from "zero": the duration drives the timeline and the height drives the
 * resolution badge, and a tile that invents 0 for either is worse than one that shows nothing.
 */
data class VideoMetadata(
    val durationMs: Long?,
    val videoHeight: Int?,
) {
    companion object {
        val UNKNOWN = VideoMetadata(durationMs = null, videoHeight = null)
    }
}

/**
 * Reads duration and video height out of one file, through one retriever.
 *
 * This runs in the scan's deferred enrichment phase, never on the enumeration path (docs/08 section
 * 1.4): a probe costs roughly 120 ms, so doing it inside the walk turns a 45-second scan into an
 * hour of battery cost for titles nobody opened. Low priority, thermal-gated, best effort.
 *
 * Failures are not exceptions to the caller: a DRM'd, truncated or unreadable file simply has no
 * metadata, and the title still appears in the grid. Everything this method can throw is caught
 * here because there is nothing a caller could do with it, and a probe must never take a scan down.
 */
class MetadataProbe(private val resolver: ContentResolver) {

    /** @param documentUri a document uri the caller still holds a read grant for. */
    fun probe(documentUri: Uri): VideoMetadata = try {
        resolver.openFileDescriptor(documentUri, "r")?.use { descriptor ->
            // The platform retriever, not a media parser of our own: it is the only reader that
            // understands every container the app will enumerate, and `use` closes the native
            // handle on API 29 where `MediaMetadataRetriever` became `AutoCloseable`.
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(descriptor.fileDescriptor)
                VideoMetadata(
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L },
                    videoHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull()
                        ?.takeIf { it > 0 },
                )
            }
        } ?: VideoMetadata.UNKNOWN
    } catch (e: IOException) {
        VideoMetadata.UNKNOWN
    } catch (e: IllegalArgumentException) {
        // An unknown or unsupported data source.
        VideoMetadata.UNKNOWN
    } catch (e: SecurityException) {
        // The grant was withdrawn between the walk and the probe.
        VideoMetadata.UNKNOWN
    } catch (e: RuntimeException) {
        // The retriever reports a broken file as a runtime failure: MEDIA_UNAVAILABLE upstream.
        VideoMetadata.UNKNOWN
    }
}
