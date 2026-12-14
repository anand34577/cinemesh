package com.cinemesh.core.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The poster cache key.
 *
 * `poster_cache` and the files beside it agree only if the same `(mediaId, posterRev)` always maps to
 * the same name, and that is what makes a re-extraction unable to serve a stale frame: a new revision
 * is a new file, never an overwrite in place. It is also the name that crosses to a viewer when a
 * peer's reply is stored, so it is a small contract between two modules and worth holding still.
 */
class PosterNameTest {

    private val mediaId = "4rj99jbqb22736ar1dmjc9es7g"

    @Test
    fun `the name is the id and the revision, and nothing else`() {
        assertEquals("${mediaId}_0.jpg", posterFileName(mediaId, 0))
        assertEquals("${mediaId}_7.jpg", posterFileName(mediaId, 7))
    }

    @Test
    fun `a new revision is a new file`() {
        assertNotEquals(posterFileName(mediaId, 1), posterFileName(mediaId, 2))
    }

    @Test
    fun `the name cannot escape the poster directory`() {
        val name = posterFileName(mediaId, 3)
        assertTrue(name.none { it == '/' || it == '\\' }, "a cache file name is a name, not a path")
    }
}
