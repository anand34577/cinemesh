package com.cinemesh.core.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The owner's controls, as rules: which titles end up granted, and which never can.
 *
 * The interesting cases are the two that a folder-level switch alone gets wrong — a film hidden
 * inside a shared folder, and a film shared out of a paused one — plus the one that must never
 * regress: a tombstone is never granted, whatever else says otherwise.
 */
class SharePolicyTest {

    private val anime = "content://tree/primary%3AAnime"
    private val films = "content://tree/primary%3AFilms"

    private fun title(mediaId: String, treeUri: String = anime, deleted: Boolean = false) =
        OwnedTitle(mediaId = mediaId, treeUri = treeUri, deleted = deleted)

    private fun decisions(
        titles: List<OwnedTitle>,
        sharedFolders: Set<String> = setOf(anime, films),
        overrides: Map<String, Boolean> = emptyMap(),
    ): Map<String, Boolean> = SharePolicy
        .decide(titles, sharedFolders, overrides)
        .associate { it.mediaId to it.visibleToGroup }

    @Test
    fun `a shared folder publishes every title in it`() {
        val result = decisions(listOf(title("a"), title("b"), title("c")))
        assertEquals(3, result.size)
        assertTrue(result.values.all { it })
    }

    @Test
    fun `a paused folder publishes nothing`() {
        val result = decisions(listOf(title("a"), title("b")), sharedFolders = emptySet())
        assertTrue(result.values.none { it })
    }

    @Test
    fun `a title hidden by hand stays hidden inside a shared folder`() {
        val result = decisions(
            titles = listOf(title("a"), title("b")),
            overrides = mapOf("b" to false),
        )
        assertTrue(result.getValue("a"))
        assertFalse(result.getValue("b"), "the pin outranks the folder, or the switch would be a lie")
    }

    @Test
    fun `a title shared by hand is published out of a paused folder`() {
        val result = decisions(
            titles = listOf(title("a"), title("b")),
            sharedFolders = emptySet(),
            overrides = mapOf("a" to true),
        )
        assertTrue(result.getValue("a"))
        assertFalse(result.getValue("b"))
    }

    @Test
    fun `a tombstone is never granted, even when the folder and the pin both say yes`() {
        val result = decisions(
            titles = listOf(title("gone", deleted = true), title("here")),
            overrides = mapOf("gone" to true),
        )
        assertFalse(result.getValue("gone"), "a file that left the folder has no grant")
        assertTrue(result.getValue("here"))
    }

    @Test
    fun `a folder the app has never heard of is not published`() {
        // Deny-by-default reaches the last branch: the fall-through is refusal, not permission.
        val result = decisions(
            titles = listOf(title("a", treeUri = "content://tree/primary%3AElsewhere")),
            sharedFolders = setOf(anime),
        )
        assertFalse(result.getValue("a"))
    }

    @Test
    fun `decisions are one per title, sorted, whatever order the rows arrive in`() {
        val result = SharePolicy.decide(
            titles = listOf(title("c"), title("a"), title("c"), title("b")),
            sharedFolders = setOf(anime),
            overrides = emptyMap(),
        )
        assertEquals(listOf("a", "b", "c"), result.map { it.mediaId })
    }

    @Test
    fun `two folders resolve independently`() {
        val result = decisions(
            titles = listOf(title("anime1"), title("film1", treeUri = films)),
            sharedFolders = setOf(anime),
        )
        assertTrue(result.getValue("anime1"))
        assertFalse(result.getValue("film1"), "pausing one folder must not touch the other")
    }
}
