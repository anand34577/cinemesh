package com.cinemesh.core.library

import com.cinemesh.core.model.TitleKind

/**
 * What a display name says about one file.
 *
 * A `null` [season] or [episode] means the name did not say. The wire contract encodes "unknown"
 * as `0` in `CatalogEntry.season` and `CatalogEntry.episode`, so `0` is reserved for the wire and
 * never appears in this model: a name that literally reads `S00E00` collapses to `null` rather
 * than claiming a season zero, because a zero on the wire already carries that meaning.
 */
data class ParsedTitle(
    val title: String,
    val kind: TitleKind,
    val season: Int?,
    val episode: Int?,
    val year: Int?,
)

/**
 * Reads a season, an episode and a year out of a video file's display name.
 *
 * Pure Kotlin: no Android imports, no I/O, no network. A metadata service would do better, but
 * this app has no internet, so the filename is the only evidence available and the parser is
 * written to guess conservatively — a wrong guess is corrected by hand in the detail sheet, and
 * the correction is stored apart from the parsed value (`08` section 2).
 *
 * Order of work, on the same string throughout so offsets stay valid:
 *
 * 1. drop the container extension, turn `.` and `_` into spaces, collapse whitespace;
 * 2. the first structural match in the ladder below sets [ParsedTitle.season] and
 *    [ParsedTitle.episode], and the matched text is cut out so it cannot reach the title;
 * 3. the last four-digit year in 1900..2099 is taken and cut out;
 * 4. release noise — bracketed groups, resolution, source, codec and audio tokens, a trailing
 *    `-GROUP` — is stripped from what is left;
 * 5. what survives, tidied, is the title.
 *
 * Odd input never throws. When nothing matches, the original name comes back as the title.
 */
object FilenameParser {

    /** Shown instead of an empty title; a tile with no label is a bug, not a state. */
    private const val UNTITLED = "Untitled"

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "mpg", "mpeg",
        "wmv", "flv", "rmvb", "3gp", "vob", "ogv",
    )

    private val WHITESPACE = Regex("""\s+""")

    // Rung 1: S01E03, S01.E03, S1E3, and a range S01E03E04 whose first episode is the one we keep.
    private val SEASON_EPISODE = Regex("""(?i)s(\d{1,2})[\s._-]*e(\d{1,3})(?:[-.]?e\d{1,3})?""")

    // Rung 2: 1x03. The lookarounds keep 1920x1080 and 2x03x04 out.
    private val EPISODE_CROSS = Regex("""(?i)(?<![\d.])(\d{1,2})x(\d{1,3})(?![\d.])""")

    // Rung 3: "Season 1 Episode 3".
    private val SEASON_WORD_EPISODE = Regex(
        """(?i)season[\s._-]*(\d{1,2})[\s._-]*(?:episode|ep|e)[\s._-]*(\d{1,3})""",
    )

    // Rung 4: EP03, Episode 3, E03 — an episode with no season, which is how anime is numbered.
    private val EPISODE_WORD = Regex("""(?i)\b(?:episode|ep|e)[\s._-]*(\d{1,4})\b""")

    // Rung 5 candidate: a number standing on its own, not glued to a word ("1080p") or a codec ("x264").
    private val NUMBER_TOKEN = Regex("""(?<![\p{L}\p{N}])(\d{1,4})(?:v\d)?(?![\p{L}\p{N}])""")

    // A four-digit token that is a plausible year. The `x` guards keep a frame size such as
    // 1920x1080 from being read as the year 1920.
    private val YEAR = Regex("""(?i)(?<![\dx])(\d{4})(?![\dx])""")
    private const val YEAR_MIN = 1900
    private const val YEAR_MAX = 2099

    // A bare number that is only a resolution; "Movie.1080.mkv" is not episode 1080.
    private val VIDEO_HEIGHTS = setOf(360, 480, 576, 720, 1080, 1440, 2160, 4320)

    private val BRACKETED = Regex("""\[[^\]]*]|\([^)]*\)""")

    /**
     * Release noise that is never part of a title. Ordered from specific to general because a
     * shorter token can sit inside a longer one ("H 264" inside "DDP5 1 H 264-NTb").
     */
    private val STRIPPED_TOKENS: List<Regex> = listOf(
        // Resolution, height first: the trailing p/i is what makes a number a resolution.
        Regex("""(?i)\b(?:4320|2160|1440|1080|720|576|480|360)[pi]\b|\b(?:4k|uhd)\b"""),
        // Source.
        Regex("""(?i)\b(?:web[\s-]?dl|web[\s-]?rip|blu[\s-]?ray|bdrip|brrip|hdrip|dvdrip|dvd|hdtv|remux)\b"""),
        // Codec. Advertised nowhere: `Capabilities.codecs` is advisory and comes from the muxer.
        Regex("""(?i)\b(?:x|h)[\s.]?26[45]\b|\b(?:hevc|avc|av1|vp9|xvid|divx)\b"""),
        // Audio, with the channel suffix only where a real release writes one ("DDP5.1", "DD5.1").
        Regex("""(?i)\b(?:ddp|dd|ac3|eac3)(?:[\s.]?\d[\s.]?\d)?\b"""),
        Regex("""(?i)\b(?:dts|aac|truehd|atmos|flac|opus|mp3|m4a|multi|dual)\b"""),
        // HDR flags and other release words that cannot be a title on their own.
        Regex(
            """(?i)\b(?:hdr10\+?|hdr|dolby[\s-]?vision|dovi|dv|sdr|10[\s-]?bit|8[\s-]?bit|proper|""" +
                """repack|remastered|extended|unrated|uncut|dc|internal|limited|complete|""" +
                """amzn|nf|atvp|dsnp|hmax|ds4k)\b""",
        ),
    )

    /**
     * A trailing scene group, e.g. the `-NTb` in `...DDP5.1.H.264-NTb`. It must be separated by a
     * space at this point, which is what a stripped token leaves behind; a hyphen glued to a word
     * is part of the title and stays, so `Spider-Man` survives.
     */
    private val TRAILING_GROUP = Regex("""\s-\s*[A-Za-z0-9]{1,12}$""")

    /**
     * @return a best guess for [fileName], which is a display name such as
     *   `The.Bear.S03E07.1080p.WEB-DL.DDP5.1.H.264-NTb.mkv`, never a path.
     */
    fun parse(fileName: String): ParsedTitle {
        val rawName = fileName.trim()
        val rawStem = stripVideoExtension(rawName)
        val text = normalize(rawStem)

        val marker = findStructuralMarker(text)
        val withoutMarker = if (marker == null) text else text.removeRange(marker.range)
        val (withoutYear, year) = stripYear(withoutMarker)
        val cleaned = stripTags(withoutYear)

        // Falls back to the original name when everything was release noise, and to a fixed label
        // when the name was empty to begin with.
        val title = cleaned.ifBlank { normalize(rawStem) }.ifBlank { UNTITLED }

        return ParsedTitle(
            title = title,
            kind = if (marker == null) TitleKind.MOVIE else TitleKind.EPISODE,
            season = marker?.season,
            episode = marker?.episode,
            year = year,
        )
    }

    /** A structural match: where it is, and what it said. */
    private class Marker(val range: IntRange, val season: Int?, val episode: Int?)

    /** Runs the ladder; the first rung that matches wins and no later rung may override it. */
    private fun findStructuralMarker(text: String): Marker? {
        SEASON_EPISODE.find(text)?.let { return it.toMarker(seasonGroup = 1, episodeGroup = 2) }
        EPISODE_CROSS.find(text)?.let { return it.toMarker(seasonGroup = 1, episodeGroup = 2) }
        SEASON_WORD_EPISODE.find(text)?.let { return it.toMarker(seasonGroup = 1, episodeGroup = 2) }
        EPISODE_WORD.find(text)?.let { return it.toMarker(seasonGroup = null, episodeGroup = 1) }
        return findBareNumber(text)
    }

    /**
     * The last rung: a standalone number, as in `Cowboy Bebop - 05`. It is accepted only when the
     * remainder still reads like a title, so a name that is nothing but numbers stays a title.
     */
    private fun findBareNumber(text: String): Marker? {
        for (match in NUMBER_TOKEN.findAll(text)) {
            val value = match.groupValues[1].toInt()
            // A year, or a height that arrived without its p.
            if (value in YEAR_MIN..YEAR_MAX && match.groupValues[1].length == 4) continue
            if (value in VIDEO_HEIGHTS) continue
            val residue = text.removeRange(match.range)
            if (residue.none { it.isLetter() }) continue
            return Marker(match.range, season = null, episode = value)
        }
        return null
    }

    private fun MatchResult.toMarker(seasonGroup: Int?, episodeGroup: Int): Marker = Marker(
        range = range,
        season = seasonGroup?.let { positiveOrNull(groupValues[it]) },
        episode = positiveOrNull(groupValues[episodeGroup]),
    )

    /** 0 means "unknown" on the wire, so a parsed 0 collapses to "the name did not say". */
    private fun positiveOrNull(text: String): Int? = text.toIntOrNull()?.takeIf { it > 0 }

    /**
     * Takes the last plausible year out of [text], because a remake's name may open with the year
     * of the original (`2012.2009` is the film `2012` released in 2009).
     */
    private fun stripYear(text: String): Pair<String, Int?> {
        val match = YEAR.findAll(text)
            .lastOrNull { it.groupValues[1].toInt() in YEAR_MIN..YEAR_MAX }
            ?: return text to null
        return text.removeRange(match.range) to match.groupValues[1].toInt()
    }

    /** Removes bracketed groups, release tokens and a trailing scene group from [text]. */
    private fun stripTags(text: String): String {
        var stripped = BRACKETED.replace(text, " ")
        for (token in STRIPPED_TOKENS) {
            stripped = token.replace(stripped, " ")
        }
        stripped = tidy(stripped)
        stripped = tidy(TRAILING_GROUP.replace(stripped, ""))
        return stripped
    }

    /** Drops one container extension; repeated so `name.mkv.tmp` also loses the container. */
    private fun stripVideoExtension(name: String): String {
        var stem = name
        repeat(2) {
            val dot = stem.lastIndexOf('.')
            if (dot < 0) return stem
            if (stem.substring(dot + 1).lowercase() !in VIDEO_EXTENSIONS) return stem
            stem = stem.substring(0, dot)
        }
        return stem
    }

    /** Separators become single spaces: the form every regex above and below expects. */
    private fun normalize(text: String): String =
        text.replace('.', ' ').replace('_', ' ')
            // Typographic quotes become plain ones: several phone fonts have no glyph for them,
            // and "I’m" drawn as "I m" is worse than a straight apostrophe.
            .replace('\u2019', '\'').replace('\u2018', '\'').replace('\u201C', '"').replace('\u201D', '"')
            .replace(WHITESPACE, " ").trim()

    /** Collapses whitespace and trims separators that a removal left dangling at either end. */
    private fun tidy(text: String): String {
        val collapsed = text.replace(WHITESPACE, " ").trim()
        return collapsed.trim { it == ' ' || it == '-' || it == '.' || it == ',' || it == ':' || it == '|' }
    }
}
