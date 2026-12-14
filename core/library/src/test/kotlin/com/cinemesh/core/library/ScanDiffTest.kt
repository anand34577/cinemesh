package com.cinemesh.core.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every row of the incremental-rescan table in docs/08 section 1.3, plus the two rules that are easy
 * to get wrong and impossible to notice: quickHash re-adoption, and no tombstones from a half-walk.
 *
 * All of it is pure Kotlin, which is the point of keeping the classifier free of Android imports.
 */
class ScanDiffTest {

    private fun previous(
        documentId: String,
        mediaId: String,
        lastModified: Long = 1_000L,
        sizeBytes: Long = 5_000L,
        quickHash: String? = null,
        deleted: Boolean = false,
    ) = PreviousRow(
        documentId = documentId,
        lastModified = lastModified,
        sizeBytes = sizeBytes,
        mediaId = mediaId,
        quickHash = quickHash,
        deleted = deleted,
    )

    private fun scanned(
        documentId: String,
        lastModified: Long = 1_000L,
        sizeBytes: Long = 5_000L,
        quickHash: String? = null,
    ) = ScannedFile(
        documentId = documentId,
        lastModified = lastModified,
        sizeBytes = sizeBytes,
        quickHash = quickHash,
    )

    private fun ids(entries: List<DiffEntry>): List<String> = entries.map { it.documentId }

    @Test
    fun `same id, timestamp and size is unchanged`() {
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1")),
            current = listOf(scanned("doc-1")),
            completedWalk = true,
        )

        assertEquals(listOf("doc-1"), ids(diff.unchanged))
        assertEquals("media-1", diff.unchanged.single().mediaId)
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.touched.isEmpty())
        assertTrue(diff.moved.isEmpty())
        assertTrue(diff.removed.isEmpty())
    }

    @Test
    fun `an id the walk has never seen is new and carries no media id`() {
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1")),
            current = listOf(scanned("doc-1"), scanned("doc-2")),
            completedWalk = true,
        )

        assertEquals(listOf("doc-2"), ids(diff.added))
        assertEquals(null, diff.added.single().mediaId, "minting an id is the caller's job")
    }

    @Test
    fun `a changed timestamp is touched and keeps its media id`() {
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1", lastModified = 1_000L)),
            current = listOf(scanned("doc-1", lastModified = 2_000L)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-1"), ids(diff.touched))
        assertEquals("media-1", diff.touched.single().mediaId, "grants and history survive an edit")
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.removed.isEmpty())
    }

    @Test
    fun `a changed size is touched`() {
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1", sizeBytes = 5_000L)),
            current = listOf(scanned("doc-1", sizeBytes = 5_001L)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-1"), ids(diff.touched))
        assertTrue(diff.unchanged.isEmpty())
    }

    @Test
    fun `the same content under a new id is moved and keeps its media id`() {
        val hash = "00ff00ff00ff00ff"
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-old", "media-1", quickHash = hash)),
            current = listOf(scanned("doc-new", quickHash = hash)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-new"), ids(diff.moved))
        assertEquals("media-1", diff.moved.single().mediaId)
        assertTrue(diff.added.isEmpty(), "a moved file is not a new file")
        assertTrue(
            diff.removed.isEmpty(),
            "the row a moved file came from must not be tombstoned in the same pass",
        )
    }

    @Test
    fun `a new record re-adopts a tombstoned rows hash`() {
        val hash = "abcdef0123456789"
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-gone", "media-9", quickHash = hash, deleted = true)),
            current = listOf(scanned("doc-returned", quickHash = hash)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-returned"), ids(diff.moved))
        assertEquals(
            "media-9",
            diff.moved.single().mediaId,
            "a copy that leaves and re-enters scope keeps its resume position",
        )
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.removed.isEmpty())
    }

    @Test
    fun `a hash match is claimed once, so a second copy is new`() {
        val hash = "ffee0011"
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-gone", "media-9", quickHash = hash, deleted = true)),
            current = listOf(scanned("doc-a", quickHash = hash), scanned("doc-b", quickHash = hash)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-a"), ids(diff.moved))
        assertEquals(listOf("doc-b"), ids(diff.added))
    }

    @Test
    fun `an id missing from a completed walk is removed`() {
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1"), previous("doc-2", "media-2")),
            current = listOf(scanned("doc-1")),
            completedWalk = true,
        )

        assertEquals(listOf("doc-2"), ids(diff.removed))
        assertEquals("media-2", diff.removed.single().mediaId)
    }

    @Test
    fun `a cancelled walk produces no removals`() {
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1"), previous("doc-2", "media-2")),
            current = listOf(scanned("doc-1")),
            completedWalk = false,
        )

        assertTrue(
            diff.removed.isEmpty(),
            "a half-walk cannot prove a file is gone, and tombstones from one delete the library",
        )
        assertEquals(listOf("doc-1"), ids(diff.unchanged))
    }

    @Test
    fun `a provider-blind row is touched, never unchanged`() {
        // lastModified 0 and size 0 are what a provider that will not answer looks like, and 0 == 0
        // proves nothing about the file.
        val diff = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1", lastModified = 0L, sizeBytes = 0L)),
            current = listOf(scanned("doc-1", lastModified = 0L, sizeBytes = 0L)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-1"), ids(diff.touched))
        assertTrue(diff.unchanged.isEmpty())
    }

    @Test
    fun `a blind timestamp alone is enough to be touched`() {
        val byTimestamp = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1", lastModified = 0L, sizeBytes = 5_000L)),
            current = listOf(scanned("doc-1", lastModified = 0L, sizeBytes = 5_000L)),
            completedWalk = true,
        )
        val bySize = ScanDiffClassifier.classify(
            previous = listOf(previous("doc-1", "media-1", lastModified = 1_000L, sizeBytes = 0L)),
            current = listOf(scanned("doc-1", lastModified = 1_000L, sizeBytes = 0L)),
            completedWalk = true,
        )

        assertEquals(listOf("doc-1"), ids(byTimestamp.touched))
        assertEquals(listOf("doc-1"), ids(bySize.touched))
    }

    @Test
    fun `duplicate children collapse to one entry and the order is deterministic`() {
        val diff = ScanDiffClassifier.classify(
            previous = emptyList(),
            current = listOf(scanned("doc-b"), scanned("doc-a"), scanned("doc-a")),
            completedWalk = true,
        )

        assertEquals(listOf("doc-a", "doc-b"), ids(diff.added))
    }

    @Test
    fun `an empty previous library makes everything new and nothing removed`() {
        val diff = ScanDiffClassifier.classify(
            previous = emptyList(),
            current = listOf(scanned("doc-1"), scanned("doc-2")),
            completedWalk = true,
        )

        assertEquals(listOf("doc-1", "doc-2"), ids(diff.added))
        assertTrue(diff.removed.isEmpty())
        assertTrue(diff.unchanged.isEmpty())
    }
}
