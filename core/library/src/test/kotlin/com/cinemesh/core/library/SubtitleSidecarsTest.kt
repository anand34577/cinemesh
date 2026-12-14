package com.cinemesh.core.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The sidecar forms docs/07 section 6 allows, and the near-misses that must not attach to a film.
 *
 * The index is what `/subs/{index}` addresses, so ordering is asserted as well as membership: two
 * phones must agree on which file is subtitle 0 without shipping each other a listing.
 */
class SubtitleSidecarsTest {

    private val folder = listOf(
        "film.mkv",
        "film.srt",
        "film.vtt",
        "film.en.srt",
        "film.en.vtt",
        "film.fr.srt",
        "other.mkv",
        "other.srt",
        "film.en.ass",
        "film.forced.srt",
        "note.txt",
    )

    private fun names(sidecars: List<Sidecar>): List<String> = sidecars.map { it.displayName }

    @Test
    fun `the four documented forms are found and nothing else is`() {
        val sidecars = SubtitleSidecars.sidecarsFor("film.mkv", folder)

        assertEquals(
            listOf("film.srt", "film.vtt", "film.en.srt", "film.en.vtt", "film.fr.srt"),
            names(sidecars),
            "untagged first, then languages alphabetically, then srt before vtt",
        )
    }

    @Test
    fun `a sidecar whose base name differs is not a sidecar`() {
        val sidecars = SubtitleSidecars.sidecarsFor("film.mkv", folder)

        assertTrue(sidecars.none { it.displayName == "other.srt" }, "another film's subtitles")
        assertTrue(sidecars.none { it.displayName == "film.forced.srt" }, "'forced' is not a language tag")
        assertTrue(sidecars.none { it.displayName == "note.txt" }, "not a subtitle format")
        assertTrue(sidecars.none { it.displayName == "film.en.ass" }, ".ass is out of v1")
    }

    @Test
    fun `a second video in the same folder keeps its own subtitles`() {
        val siblings = listOf("film.mkv", "film.srt", "film2.mkv", "film2.srt")

        assertEquals(listOf("film.srt"), names(SubtitleSidecars.sidecarsFor("film.mkv", siblings)))
        assertEquals(listOf("film2.srt"), names(SubtitleSidecars.sidecarsFor("film2.mkv", siblings)))
    }

    @Test
    fun `the video's own name is never returned as its sidecar`() {
        assertTrue(SubtitleSidecars.sidecarsFor("film.mkv", listOf("film.mkv")).isEmpty())
    }

    @Test
    fun `a language variant yields its BCP-47 tag and a label`() {
        val sidecars = SubtitleSidecars.sidecarsFor("film.mkv", listOf("film.mkv", "film.en.srt", "film.srt"))

        val english = sidecars.single { it.displayName == "film.en.srt" }
        assertEquals("en", english.language)
        assertEquals("srt", english.format)
        assertEquals("English (SRT)", english.label)

        val untagged = sidecars.single { it.displayName == "film.srt" }
        assertEquals("", untagged.language, "no variant means no tag, not a guessed one")
        assertEquals("Subtitles (SRT)", untagged.label)
    }

    @Test
    fun `an unknown language tag is labelled from the tag itself`() {
        val sidecars = SubtitleSidecars.sidecarsFor("film.mkv", listOf("film.mkv", "film.xx.vtt"))

        assertEquals("xx", sidecars.single().language)
        assertEquals("XX (VTT)", sidecars.single().label)
    }

    @Test
    fun `indices are stable ordinals starting at zero with the first as default`() {
        val sidecars = SubtitleSidecars.sidecarsFor("film.mkv", folder)

        assertEquals(listOf(0, 1, 2, 3, 4), sidecars.map { it.index })
        assertEquals(listOf(true, false, false, false, false), sidecars.map { it.isDefault })
    }

    @Test
    fun `the order does not depend on the listing order`() {
        val forwards = SubtitleSidecars.sidecarsFor("film.mkv", folder)
        val backwards = SubtitleSidecars.sidecarsFor("film.mkv", folder.reversed())

        assertEquals(names(forwards), names(backwards))
        assertEquals(forwards.map { it.index }, backwards.map { it.index })
    }

    @Test
    fun `two files in the same slot collapse to one`() {
        val sidecars = SubtitleSidecars.sidecarsFor("film.mkv", listOf("film.mkv", "film.srt", "film.SRT"))

        assertEquals(1, sidecars.size)
        assertEquals(0, sidecars.single().index)
    }

    @Test
    fun `a name with dots in the title still matches its own sidecars`() {
        val siblings = listOf("S.W.A.T.2017.mkv", "S.W.A.T.2017.srt", "S.W.A.T.2017.en.srt")

        assertEquals(
            listOf("S.W.A.T.2017.srt", "S.W.A.T.2017.en.srt"),
            names(SubtitleSidecars.sidecarsFor("S.W.A.T.2017.mkv", siblings)),
        )
    }

    @Test
    fun `an empty folder is not an error`() {
        assertTrue(SubtitleSidecars.sidecarsFor("film.mkv", emptyList()).isEmpty())
    }
}
