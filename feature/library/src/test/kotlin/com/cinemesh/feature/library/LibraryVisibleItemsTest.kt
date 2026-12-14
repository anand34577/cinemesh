package com.cinemesh.feature.library

import com.cinemesh.core.domain.LibraryFilter
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibrarySort
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.SourceRef
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.TitleKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The library screen holds no filtering of its own: it asks the domain. These tests pin the two
 * things the screen *does* decide - when "nothing matches" should be shown instead of an empty
 * grid, and which phone a "Play here" tap should start from.
 */
class LibraryVisibleItemsTest {

    private val self = DeviceId.of(ByteArray(16) { 0x11 })
    private val mira = DeviceId.of(ByteArray(16) { 0x22 })

    private fun item(
        seed: Int,
        title: String,
        kind: TitleKind = TitleKind.MOVIE,
        sources: List<SourceRef>,
        addedAtMs: Long = 0L,
        durationMs: Long = 60_000L,
    ) = LibraryItem(
        mediaId = MediaId.of(ByteArray(16) { index -> (seed * 37 + index).toByte() }),
        title = title,
        kind = kind,
        sources = sources,
        addedAtMs = addedAtMs,
        durationMs = durationMs,
        posterKey = title,
    )

    private val mine = item(
        seed = 1,
        title = "The Salt Road",
        sources = listOf(SourceRef(self, "This phone", online = true, isOwn = true)),
        addedAtMs = 3L,
    )
    private val onMira = item(
        seed = 2,
        title = "Tidewater",
        kind = TitleKind.EPISODE,
        sources = listOf(SourceRef(mira, "Mira's Pixel", online = true, isOwn = false)),
        addedAtMs = 2L,
    )
    private val onAwayPhone = item(
        seed = 3,
        title = "Nightfall Protocol",
        sources = listOf(SourceRef(mira, "Jonah's S22", online = false, isOwn = false)),
        addedAtMs = 1L,
    )

    private fun stateOf(vararg items: LibraryItem) = LibraryUiState(
        library = LibraryState.Content(items = items.toList(), lastUpdatedMs = 0L),
    )

    @Test
    fun mineKeepsOnlyTitlesOnThisPhone() {
        val visible = stateOf(mine, onMira).copy(filter = LibraryFilter.MINE).visibleItems()
        assertEquals(listOf("The Salt Road"), visible.map { it.title })
    }

    @Test
    fun availableDropsTitlesWhoseOnlyPhoneIsAway() {
        val visible = stateOf(mine, onMira, onAwayPhone)
            .copy(filter = LibraryFilter.AVAILABLE)
            .visibleItems()
        assertEquals(listOf("The Salt Road", "Tidewater"), visible.map { it.title })
    }

    @Test
    fun seriesFilterUsesTheDomainDefinitionOfEpisode() {
        val visible = stateOf(mine, onMira).copy(filter = LibraryFilter.SERIES).visibleItems()
        assertEquals(listOf("Tidewater"), visible.map { it.title })
    }

    @Test
    fun searchIsCaseInsensitiveAndSurvivesNothing() {
        val visible = stateOf(mine, onMira).copy(query = "TIDEWATER").visibleItems()
        assertEquals(listOf("Tidewater"), visible.map { it.title })
    }

    @Test
    fun sortByTitleReadsInAlphabeticalOrder() {
        val visible = stateOf(mine, onMira, onAwayPhone).copy(sort = LibrarySort.TITLE).visibleItems()
        assertEquals(listOf("Nightfall Protocol", "The Salt Road", "Tidewater"), visible.map { it.title })
    }

    @Test
    fun filteredOutOnlyWhenThereIsSomethingToHide() {
        assertTrue(stateOf(mine, onMira).copy(query = "zzz").isFilteredOut())
        assertFalse(stateOf(mine, onMira).isFilteredOut())
        // An empty library is empty, not filtered out: the screen must say "nothing shared yet".
        assertFalse(stateOf().copy(query = "zzz").isFilteredOut())
    }

    @Test
    fun playHerePrefersThisPhoneThenTheFirstReachableOne() {
        val twoPhones = item(
            seed = 4,
            title = "Halcyon Drift",
            sources = listOf(
                SourceRef(mira, "Mira's Pixel", online = true, isOwn = false),
                SourceRef(self, "This phone", online = true, isOwn = true),
            ),
        )
        assertEquals(self, twoPhones.bestSource()?.deviceId)
        assertEquals(mira, onMira.bestSource()?.deviceId)
        assertNull(onAwayPhone.bestSource())
    }

    @Test
    fun ownerLabelNamesThePhoneNotAnId() {
        assertEquals("This phone", mine.ownerLabel())
        assertEquals("Mira's Pixel", onMira.ownerLabel())
        assertEquals("not on any phone yet", item(9, "Nowhere", sources = emptyList()).ownerLabel())
    }
}
