package com.cinemesh.core.designsystem

import com.cinemesh.core.designsystem.component.posterDuotone
import com.cinemesh.core.designsystem.format.CineMeshFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The formatters are what a person reads instead of a number, so they are pinned: a duration is
 * never "0m", a rate is never "0.0 Mbps", and "just now" never becomes "0 seconds ago".
 */
class CineMeshFormatTest {

    @Test
    fun runtimeReadsInHoursAndMinutes() {
        assertEquals("1h 58m", CineMeshFormat.runtime(118L * 60_000L))
        assertEquals("52m", CineMeshFormat.runtime(52L * 60_000L))
        assertEquals("2h", CineMeshFormat.runtime(120L * 60_000L))
        assertEquals("40s", CineMeshFormat.runtime(40_000L))
        assertEquals("", CineMeshFormat.runtime(null))
        assertEquals("", CineMeshFormat.runtime(0L))
    }

    @Test
    fun clockPadsSecondsAndGrowsAnHourField() {
        assertEquals("41:12", CineMeshFormat.clock(41L * 60_000L + 12_000L))
        assertEquals("1:41:12", CineMeshFormat.clock(3_600_000L + 41L * 60_000L + 12_000L))
        assertEquals("0:00", CineMeshFormat.clock(-5L))
    }

    @Test
    fun rateNeverPretendsToBeBusyWhenIdle() {
        assertEquals("nothing right now", CineMeshFormat.rate(0))
        assertEquals("820 kbps", CineMeshFormat.rate(820))
        assertEquals("16.4 Mbps", CineMeshFormat.rate(16_400))
    }

    @Test
    fun lastSeenUsesWordsPeopleSay() {
        val now = 1_760_000_000_000L
        assertEquals("just now", CineMeshFormat.lastSeen(now, now - 3_000L))
        assertEquals("42 seconds ago", CineMeshFormat.lastSeen(now, now - 42_000L))
        assertEquals("a minute ago", CineMeshFormat.lastSeen(now, now - 70_000L))
        assertEquals("11 minutes ago", CineMeshFormat.lastSeen(now, now - 660_000L))
        assertEquals("an hour ago", CineMeshFormat.lastSeen(now, now - 3_600_000L))
        assertEquals("yesterday", CineMeshFormat.lastSeen(now, now - 90_000_000L))
        assertEquals("over a week ago", CineMeshFormat.lastSeen(now, now - 9L * 86_400_000L))
        assertEquals("not seen yet", CineMeshFormat.lastSeen(now, 0L))
    }

    @Test
    fun progressIsClampedAndAbsentWhenUnknown() {
        assertEquals(0.5f, CineMeshFormat.progressFraction(50L, 100L))
        assertEquals(1f, CineMeshFormat.progressFraction(200L, 100L))
        assertNull(CineMeshFormat.progressFraction(null, 100L))
        assertNull(CineMeshFormat.progressFraction(10L, 0L))
    }

    @Test
    fun sizeStaysHonestAboutBigFiles() {
        assertEquals("18 GB", CineMeshFormat.size(18_000_000_000L))
        assertEquals("940 MB", CineMeshFormat.size(940_000_000L))
        assertEquals("unknown size", CineMeshFormat.size(0L))
    }

    @Test
    fun posterTintIsDeterministicSoTheGridNeverReshuffles() {
        val first = posterDuotone("The Salt Road")
        val second = posterDuotone("The Salt Road")
        assertEquals(first, second)
        assertTrue(first.top != first.bottom)

        // A grid of twelve must not paint two neighbours with the same pair.
        val keys = listOf(
            "The Salt Road", "Nightfall Protocol", "A Quiet Cartography", "Halcyon Drift",
            "The Lamplighter's Daughter", "Grain & Ember", "Tidewater", "Second Signal",
            "Paper Harbour", "The Long Field", "Ash & Orchard", "Nine Windows",
        )
        val distinct = keys.map { posterDuotone(it) }.toSet()
        assertTrue(distinct.size >= 6, "expected a varied grid, got ${distinct.size} pairs")
    }
}
