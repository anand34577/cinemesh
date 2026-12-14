package com.cinemesh.core.library

import com.cinemesh.core.model.TitleKind
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Real-world display names, one per rung of the ladder and one per kind of release noise.
 *
 * Every case asserts the whole [ParsedTitle], so a change that fixes one rule cannot quietly break
 * another field.
 */
class FilenameParserTest {

    private fun assertParsed(
        fileName: String,
        title: String,
        kind: TitleKind,
        season: Int?,
        episode: Int?,
        year: Int?,
    ) {
        val parsed = FilenameParser.parse(fileName)
        assertEquals(title, parsed.title, "title of '$fileName'")
        assertEquals(kind, parsed.kind, "kind of '$fileName'")
        assertEquals(season, parsed.season, "season of '$fileName'")
        assertEquals(episode, parsed.episode, "episode of '$fileName'")
        assertEquals(year, parsed.year, "year of '$fileName'")
    }

    @Test
    fun `rung 1 reads S01E03 and keeps the series name`() {
        assertParsed(
            "Series Name S01E03.mp4",
            title = "Series Name",
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `rung 1 survives a full release name with codec and audio tags`() {
        assertParsed(
            "The.Bear.S03E07.1080p.WEB-DL.DDP5.1.H.264-NTb.mkv",
            title = "The Bear",
            kind = TitleKind.EPISODE,
            season = 3,
            episode = 7,
            year = null,
        )
    }

    @Test
    fun `rung 1 keeps the first episode of a range`() {
        assertParsed(
            "Show.S01E03E04.1080p.mkv",
            title = "Show",
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `rung 2 reads 1x03 and strips the scene group`() {
        assertParsed(
            "Show.1x03.1080p.WEB-DL.x264-GROUP.mkv",
            title = "Show",
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `rung 2 reads a lower resolution release name`() {
        assertParsed(
            "Breaking.Bad.1x03.720p.BluRay.x264.mkv",
            title = "Breaking Bad",
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `rung 2 ignores a frame size written as 1920x1080`() {
        assertParsed(
            "Holiday.Clip.1920x1080.mp4",
            title = "Holiday Clip 1920x1080",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = null,
        )
    }

    @Test
    fun `rung 3 reads Season 5 Episode 8`() {
        assertParsed(
            "Fargo.Season.5.Episode.8.1080p.AMZN.WEB-DL.mkv",
            title = "Fargo",
            kind = TitleKind.EPISODE,
            season = 5,
            episode = 8,
            year = null,
        )
    }

    @Test
    fun `rung 4 reads EP03 and leaves the season unknown`() {
        assertParsed(
            "Documentary - EP03.mp4",
            title = "Documentary",
            kind = TitleKind.EPISODE,
            season = null,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `rung 4 reads an absolute anime episode number`() {
        assertParsed(
            "One.Piece.EP1085.1080p.mkv",
            title = "One Piece",
            kind = TitleKind.EPISODE,
            season = null,
            episode = 1085,
            year = null,
        )
    }

    @Test
    fun `rung 4 reads a spelled-out episode with no season`() {
        assertParsed(
            "Show Episode 3.mkv",
            title = "Show",
            kind = TitleKind.EPISODE,
            season = null,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `rung 5 reads a bare episode number and drops bracketed groups`() {
        assertParsed(
            "Cowboy.Bebop.-.05.[1080p].[Dual.Audio].mkv",
            title = "Cowboy Bebop",
            kind = TitleKind.EPISODE,
            season = null,
            episode = 5,
            year = null,
        )
    }

    @Test
    fun `absolute numbered anime keeps its title`() {
        assertParsed(
            "[SubsPlease] Sousou no Frieren - 12 (1080p) [A1B2C3D4].mkv",
            title = "Sousou no Frieren",
            kind = TitleKind.EPISODE,
            season = null,
            episode = 12,
            year = null,
        )
    }

    @Test
    fun `a movie with a bracketed year and HDR tags is a movie`() {
        assertParsed(
            "Some Movie (2019) [2160p] [HDR].mkv",
            title = "Some Movie",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2019,
        )
    }

    @Test
    fun `underscores separate words and BluRay is stripped`() {
        assertParsed(
            "Another_Film.2011.BluRay.mkv",
            title = "Another Film",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2011,
        )
    }

    @Test
    fun `a year is kept even when the title also carries HDR and DV flags`() {
        assertParsed(
            "Dune.Part.Two.2024.2160p.WEB-DL.DV.HDR.HEVC-FLUX.mkv",
            title = "Dune Part Two",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2024,
        )
    }

    @Test
    fun `a numeric title keeps its own digits and loses only the release year`() {
        assertParsed(
            "2012.2009.1080p.BluRay.x264-GRP.mkv",
            title = "2012",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2009,
        )
    }

    @Test
    fun `a title that is a word plus a year keeps the word`() {
        assertParsed(
            "2001.A.Space.Odyssey.1968.1080p.mkv",
            title = "2001 A Space Odyssey",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 1968,
        )
    }

    @Test
    fun `release words around the title are stripped`() {
        assertParsed(
            "Alien.1979.REMASTERED.DC.1080p.BluRay.x264-GRP.mkv",
            title = "Alien",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 1979,
        )
    }

    @Test
    fun `a hyphen inside a title is not a scene group`() {
        assertParsed(
            "Spider-Man.2002.1080p.BluRay.x264-GRP.mkv",
            title = "Spider-Man",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2002,
        )
    }

    @Test
    fun `repeated separators and stray dots collapse`() {
        assertParsed(
            "The..Matrix..1999.mkv",
            title = "The Matrix",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 1999,
        )
    }

    @Test
    fun `a camera name and timestamp are left alone`() {
        assertParsed(
            "PXL_20240511_183000.mp4",
            title = "PXL 20240511 183000",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = null,
        )
    }

    @Test
    fun `a name that is only an episode marker has no title and falls back to the name`() {
        assertParsed(
            "S01E03.mkv",
            title = "S01E03",
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 3,
            year = null,
        )
    }

    @Test
    fun `a name that is only a year is a movie titled by the year`() {
        assertParsed(
            "2019.mkv",
            title = "2019",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2019,
        )
    }

    @Test
    fun `season zero collapses to unknown because zero means unknown on the wire`() {
        assertParsed(
            "Show.S00E04.mkv",
            title = "Show",
            kind = TitleKind.EPISODE,
            season = null,
            episode = 4,
            year = null,
        )
    }

    @Test
    fun `an ampersand and non-ASCII letters are preserved`() {
        assertParsed(
            "Amélie & Friends (2001).mkv",
            title = "Amélie & Friends",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2001,
        )
    }

    @Test
    fun `a non-Latin title survives untouched`() {
        assertParsed(
            "竜とそばかすの姫.2021.1080p.mkv",
            title = "竜とそばかすの姫",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2021,
        )
    }

    @Test
    fun `an empty name returns a placeholder instead of throwing`() {
        assertParsed(
            "",
            title = "Untitled",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = null,
        )
    }

    @Test
    fun `a name that is only an extension returns a placeholder instead of throwing`() {
        assertParsed(
            ".mkv",
            title = "Untitled",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = null,
        )
    }

    @Test
    fun `a name with no title at all keeps the original name`() {
        assertParsed(
            "1080p.WEB-DL.x264.mkv",
            title = "1080p WEB-DL x264",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = null,
        )
    }

    @Test
    fun `whitespace around a name is ignored`() {
        assertParsed(
            "   Some Movie (2019).mkv   ",
            title = "Some Movie",
            kind = TitleKind.MOVIE,
            season = null,
            episode = null,
            year = 2019,
        )
    }
}
