package com.cinemesh.core.library

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.DeadObjectException
import android.os.SystemClock
import android.provider.DocumentsContract

/**
 * A video the walk found.
 *
 * [displayName] and [parentDocumentId] never leave the device: the only handle that crosses it is
 * `mediaId`, which this record does not carry because it is minted after the diff (contract R1).
 *
 * [sizeBytes] and [lastModified] are null when the provider would not say. A caller that needs the
 * diff's shape passes `0` for both, which is the documented "provider blind" value.
 */
data class FileRecord(
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val parentDocumentId: String,
    val sizeBytes: Long?,
    val lastModified: Long?,
)

/** A directory that could not be listed. Recorded, then the walk continues. */
data class FailedDirectory(
    val parentDocumentId: String,
    val exception: String,
)

/**
 * Where a scan has got to.
 *
 * [filesFound] is what the walk has emitted so far — there is no cheap honest total while
 * enumerating, which is why docs/08 section 1.5 has no `filesTotal` here.
 *
 * [currentName] is a display name and only ever a display name: a path in a progress event is a
 * path in a log, and paths do not leave the phone (contract R1).
 *
 * Only [ScanPhase.ENUMERATING], [ScanPhase.DONE], [ScanPhase.CANCELLED] and [ScanPhase.FAILED] are
 * emitted by [SafScanner]. The other two belong to whatever owns the phases around it: hashing and
 * committing happen after the walk, so a coordinator reports them against the same shape.
 */
data class ScanProgress(
    val phase: ScanPhase,
    val filesFound: Int,
    val filesProcessed: Int,
    val currentName: String?,
    val elapsedMs: Long,
    val failedDirectories: Int,
)

/** The phases the library screen distinguishes; see [ScanProgress]. */
enum class ScanPhase {
    ENUMERATING,
    HASHING,
    COMMITTING,
    DONE,
    CANCELLED,
    FAILED,
}

/**
 * What one walk produced.
 *
 * [completedWalk] is false when the walk was cancelled **or** when any directory failed to list.
 * It gates deleted-file detection: a tombstone from a half-walk deletes a library, so a caller must
 * pass it straight into [ScanDiffClassifier.classify] and get no removals when it is false. A scan
 * that ran to the end with one unreadable folder is still a usable scan — it is just not evidence
 * that anything is missing.
 */
data class ScanResult(
    val records: List<FileRecord>,
    val failedDirectories: List<FailedDirectory>,
    val cancelled: Boolean,
    val completedWalk: Boolean,
)

/**
 * Enumerates one picker-granted tree into videos, depth-first, with an explicit stack.
 *
 * Not recursive: a misconfigured provider can report a cycle, and a stack lets a document id be
 * deduplicated on the way in, which a call stack cannot. Nothing here trusts the provider beyond
 * the one row it is reading — `SIZE` and `LAST_MODIFIED` are optional, sort order is ignored by
 * most implementations, and one folder failing must not fail the scan.
 *
 * **Cancellation is cooperative and it is a lambda, not a `CoroutineScope`.** This module depends
 * only on `:core:model`, and `kotlinx-coroutines` is not on its classpath, so `ensureActive()` is
 * not available here; a caller that owns the coroutine passes `{ coroutineContext[Job]?.isActive ==
 * false }` and gets the same checkpoints. The walk is a blocking loop and belongs on an IO
 * dispatcher either way, so nothing is lost but the suspend syntax.
 *
 * Checkpoints are once per popped directory and every [CANCELLATION_CHECK_EVERY] emitted rows,
 * which bounds the wait after Cancel at one binder round-trip plus 200 rows of cursor work.
 *
 * Never call `Cursor.getCount()`: it can force a full fill of the cursor window and double the cost
 * of a large directory, and the emit count is the progress figure anyway.
 */
class SafScanner(private val resolver: ContentResolver) {

    /**
     * @param treeUri a tree uri held under a persisted read grant.
     * @param isCancelled polled at the checkpoints described above.
     * @param onProgress called at most every [PROGRESS_INTERVAL_MS] while enumerating, plus once at
     *   the end. Replaces docs/08 section 1.5's conflated `StateFlow`, which needs coroutines.
     * @return what was found, in the order it was found: the caller sorts.
     */
    fun scan(
        treeUri: Uri,
        isCancelled: () -> Boolean = { false },
        onProgress: (ScanProgress) -> Unit = {},
    ): ScanResult {
        val startedAt = SystemClock.elapsedRealtime()
        val records = ArrayList<FileRecord>()
        val failed = ArrayList<FailedDirectory>()

        val rootDocumentId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: IllegalArgumentException) {
            // Not a tree uri, or a provider that does not implement the contract: nothing to walk.
            failed += FailedDirectory(parentDocumentId = "", exception = e.javaClass.simpleName)
            onProgress(progress(ScanPhase.FAILED, records, startedAt, failed))
            return ScanResult(records, failed, cancelled = false, completedWalk = false)
        }

        val stack = ArrayDeque<String>()
        val seen = HashSet<String>()
        stack.addLast(rootDocumentId)
        var cancelled = false
        var lastProgressAt = startedAt
        var rowsSinceCheck = 0

        while (stack.isNotEmpty() && !cancelled) {
            if (isCancelled()) {
                cancelled = true
                break
            }
            val parentId = stack.removeLast()
            if (!seen.add(parentId)) continue

            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            try {
                val cursor = resolver.query(childrenUri, PROJECTION, null, null, null)
                if (cursor == null) {
                    // Documented in docs/08 section 1.2's pseudocode as `?: recordFailed(pid)`.
                    failed += FailedDirectory(parentId, NULL_CURSOR)
                    continue
                }
                cursor.use { rows ->
                    while (rows.moveToNext()) {
                        val documentId = rows.getString(COLUMN_DOCUMENT_ID) ?: continue
                        val displayName = rows.getString(COLUMN_DISPLAY_NAME) ?: continue
                        // Dotfiles and the AppleDouble siblings a card reader leaves behind.
                        if (displayName.startsWith(".") || displayName.startsWith("._")) continue

                        val mimeType = rows.getString(COLUMN_MIME_TYPE)
                        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                            stack.addLast(documentId)
                            continue
                        }
                        if (!isVideo(displayName, mimeType)) continue

                        records += FileRecord(
                            documentId = documentId,
                            displayName = displayName,
                            mimeType = mimeType ?: "",
                            parentDocumentId = parentId,
                            sizeBytes = rows.longOrNull(COLUMN_SIZE),
                            lastModified = rows.longOrNull(COLUMN_LAST_MODIFIED),
                        )

                        rowsSinceCheck++
                        if (rowsSinceCheck >= CANCELLATION_CHECK_EVERY) {
                            rowsSinceCheck = 0
                            if (isCancelled()) {
                                cancelled = true
                                break
                            }
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastProgressAt >= PROGRESS_INTERVAL_MS) {
                            lastProgressAt = now
                            onProgress(progress(ScanPhase.ENUMERATING, records, startedAt, failed))
                        }
                    }
                }
            } catch (e: IllegalArgumentException) {
                failed += FailedDirectory(parentId, e.javaClass.simpleName)
            } catch (e: SecurityException) {
                failed += FailedDirectory(parentId, e.javaClass.simpleName)
            } catch (e: DeadObjectException) {
                failed += FailedDirectory(parentId, e.javaClass.simpleName)
            }
        }

        val finalPhase = if (cancelled) ScanPhase.CANCELLED else ScanPhase.DONE
        onProgress(progress(finalPhase, records, startedAt, failed))
        return ScanResult(
            records = records,
            failedDirectories = failed,
            cancelled = cancelled,
            completedWalk = !cancelled && failed.isEmpty(),
        )
    }

    private fun progress(
        phase: ScanPhase,
        records: List<FileRecord>,
        startedAt: Long,
        failed: List<FailedDirectory>,
    ): ScanProgress = ScanProgress(
        phase = phase,
        filesFound = records.size,
        // Enumeration processes nothing; hashing is the phase that moves this figure.
        filesProcessed = if (phase == ScanPhase.DONE) records.size else 0,
        currentName = records.lastOrNull()?.displayName,
        elapsedMs = SystemClock.elapsedRealtime() - startedAt,
        failedDirectories = failed.size,
    )

    /**
     * Providers disagree about both signals, so both are checked: a file inside the tree is a video
     * if its extension is one of the documented ones **or** its MIME type is in the video namespace
     * — the documented `video/` prefix. The extension list is the container set from docs/08 section
     * 1.2, narrower than the parser's, which also knows containers the scan filter deliberately does
     * not advertise.
     */
    private fun isVideo(displayName: String, mimeType: String?): Boolean {
        if (mimeType != null && mimeType.startsWith(VIDEO_MIME_PREFIX)) return true
        val dot = displayName.lastIndexOf('.')
        if (dot < 0 || dot == displayName.length - 1) return false
        return displayName.substring(dot + 1).lowercase() in VIDEO_EXTENSIONS
    }

    private fun Cursor.longOrNull(column: Int): Long? = if (isNull(column)) null else getLong(column)

    private companion object {
        const val COLUMN_DOCUMENT_ID = 0
        const val COLUMN_DISPLAY_NAME = 1
        const val COLUMN_MIME_TYPE = 2
        const val COLUMN_SIZE = 3
        const val COLUMN_LAST_MODIFIED = 4

        /**
         * Deliberately the five columns the walk needs. `FLAGS` is in docs/08 section 1.2's
         * projection but nothing here reads it, and every column asked for is a column the provider
         * must materialise into the cursor window for every child row.
         */
        val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        /** docs/08 section 1.2's container list. */
        val VIDEO_EXTENSIONS = setOf(
            "mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "mpg", "mpeg",
            "wmv", "flv", "3gp", "ogv",
        )

        const val VIDEO_MIME_PREFIX = "video/"

        /** Cancellation is polled at this row interval, so Cancel is felt during a huge folder. */
        const val CANCELLATION_CHECK_EVERY = 200

        /** docs/08 section 1.5's throttle; progress is conflated, not logged. */
        const val PROGRESS_INTERVAL_MS = 250L

        /** Recorded in [FailedDirectory.exception] when the provider returned no cursor at all. */
        const val NULL_CURSOR = "NullCursor"
    }
}
