package com.cinemesh.core.domain

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The demo catalogue is what every screenshot and every manual test runs against, so it has to obey
 * the one rule a grid needs: two titles may not share an identity.
 *
 * A device found this the hard way: the id was folded from a seed by byte index, which dropped the
 * tail of any seed longer than sixteen bytes, so `Second Signal/2/1` and `Second Signal/2/2` shared
 * an id and `LazyVerticalGrid` threw `Key ... was already used` on first frame.
 */
class DemoCatalogueTest {

    @Test
    fun `no two titles share a media id`() = runTest {
        val repository = DemoLibraryRepository()
        repository.refresh()
        val items = (repository.state.first() as LibraryState.Content).items
        assertTrue(items.size >= 10, "the demo catalogue should be big enough to look real")
        val duplicates = items.groupBy { it.mediaId }.filterValues { it.size > 1 }
        assertEquals(emptyMap(), duplicates, "duplicate media ids: ${duplicates.keys}")
    }

    @Test
    fun `every title can be told apart by title, season and episode`() = runTest {
        val repository = DemoLibraryRepository()
        repository.refresh()
        val items = (repository.state.first() as LibraryState.Content).items
        val tuples = items.map { Triple(it.title, it.season ?: 0, it.episode ?: 0) }
        assertEquals(tuples.size, tuples.distinct().size, "two entries share a title tuple")
    }

    @Test
    fun `series episodes have distinct episode numbers within their season`() = runTest {
        val repository = DemoLibraryRepository()
        repository.refresh()
        val items = (repository.state.first() as LibraryState.Content).items
        val series = items.filter { it.kind == com.cinemesh.core.model.TitleKind.EPISODE }
        assertTrue(series.isNotEmpty(), "the demo should include a series")
        series.groupBy { it.title to it.season }.forEach { (key, episodes) ->
            assertEquals(
                episodes.size,
                episodes.map { it.episode }.distinct().size,
                "$key has two episodes with the same number",
            )
        }
    }

    @Test
    fun `a title with resume progress is the one the shelf shows`() = runTest {
        val repository = DemoLibraryRepository()
        repository.refresh()
        val items = (repository.state.first() as LibraryState.Content).items
        val started = items.filter { it.resumeAtMs != null }
        assertTrue(started.isNotEmpty(), "the continue shelf would be empty")
        assertTrue(started.all { it.resumeAtMs!! > 0 })
    }
}
