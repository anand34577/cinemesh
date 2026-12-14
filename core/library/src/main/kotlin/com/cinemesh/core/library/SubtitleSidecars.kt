package com.cinemesh.core.library

/**
 * One subtitle file that belongs to a video.
 *
 * [index] is the ordinal the media endpoint addresses as `/subs/{index}`, so it must be stable
 * across scans and across phones: it is assigned from a total order over the matching sidecars,
 * never from the order a provider happened to page the directory in.
 *
 * [language] is a lowercase two-letter BCP-47 tag when the file name carried one (`film.en.srt`)
 * and the empty string when it did not (`film.srt`). The contract asks for a tag, not a display
 * name, so no locale data is pulled in.
 *
 * [format] is `"srt"` or `"vtt"` — the endpoint converts to `text/vtt` on the way out, and `.ass`
 * and `.ssa` are out of v1 (docs/07 section 6).
 *
 * [displayName] is the sibling's own display name, which the caller needs in order to open it. It
 * stays on the device: a file name is a path fragment and never crosses the wire (contract R1).
 */
data class Sidecar(
    val index: Int,
    val displayName: String,
    val language: String,
    val label: String,
    val format: String,
    val isDefault: Boolean,
)

/**
 * Finds the subtitle sidecars of a video among the display names of its parent folder.
 *
 * Pure Kotlin, no Android imports: whoever already holds the SAF cursor reads the folder listing
 * (docs/07 section 6 — the tree grant is recursive, which is what makes sibling lookup possible at
 * all), and this decides which of those names belong to the film.
 *
 * A sidecar belongs to a video when its base name matches the video's base name,
 * case-insensitively, and what follows is one of the documented shapes: `film.srt`, `film.vtt`,
 * `film.en.srt`, `film.en.vtt`. The base comparison is the whole point — it keeps `film2.srt` off
 * `film.mkv` and one episode's subtitles out of another's, because a folder holds siblings, not a
 * namespace.
 *
 * Ordering, and therefore [Sidecar.index] and [Sidecar.isDefault], is: the untagged file first,
 * then language variants alphabetically, `.srt` before `.vtt` within a language, and the display
 * name as the final tie-break. Two phones listing one folder in different orders agree on the
 * indices, which is what `/subs/{index}` needs.
 */
object SubtitleSidecars {

    /** The two formats v1 serves; anything else in the folder is ignored, `.ass` included. */
    private val FORMATS = listOf("srt", "vtt")

    /** Label for a sidecar whose name gave no language, e.g. `Subtitles (SRT)`. */
    private const val UNTAGGED_LABEL = "Subtitles"

    /**
     * Display names for the two-letter tags worth naming. A tag that is missing here is shown
     * upper-cased (`PL`), which is honest and needs no locale data. Deliberately short: this is a
     * label in a menu, not a translation.
     */
    private val LANGUAGE_LABELS = mapOf(
        "ar" to "Arabic",
        "cs" to "Czech",
        "da" to "Danish",
        "de" to "German",
        "el" to "Greek",
        "en" to "English",
        "es" to "Spanish",
        "fi" to "Finnish",
        "fr" to "French",
        "he" to "Hebrew",
        "hi" to "Hindi",
        "hu" to "Hungarian",
        "id" to "Indonesian",
        "it" to "Italian",
        "ja" to "Japanese",
        "ko" to "Korean",
        "nl" to "Dutch",
        "no" to "Norwegian",
        "pl" to "Polish",
        "pt" to "Portuguese",
        "ro" to "Romanian",
        "ru" to "Russian",
        "sv" to "Swedish",
        "th" to "Thai",
        "tr" to "Turkish",
        "uk" to "Ukrainian",
        "vi" to "Vietnamese",
        "zh" to "Chinese",
    )

    /**
     * @param videoDisplayName the video's display name, e.g. `The.Bear.S03E07.mkv`, never a path.
     * @param siblingDisplayNames every display name in the same parent folder, the video included;
     *   the video's own name is skipped because it cannot be a sidecar of itself.
     * @return the matching sidecars in the documented order, indexed from 0. Empty when the folder
     *   carries none, which is the common case and not an error.
     */
    fun sidecarsFor(videoDisplayName: String, siblingDisplayNames: Collection<String>): List<Sidecar> {
        val videoBase = baseName(videoDisplayName) ?: return emptyList()

        // Keyed by (language, format): two files that would occupy the same slot, such as
        // `film.srt` and `film.SRT`, collapse to the first in the deterministic order below.
        val found = HashMap<String, Sidecar>()
        for (sibling in siblingDisplayNames) {
            if (sibling.equals(videoDisplayName, ignoreCase = true)) continue
            val parts = sibling.split('.')
            if (parts.size < 2) continue

            val format = parts.last().lowercase()
            if (format !in FORMATS) continue

            val stem = parts.subList(0, parts.size - 1)
            val tagged = stem.size >= 2 && isLanguageTag(stem.last())
            val language = if (tagged) stem.last().lowercase() else ""
            val base = (if (tagged) stem.subList(0, stem.size - 1) else stem).joinToString(".")
            if (!base.equals(videoBase, ignoreCase = true)) continue

            found.putIfAbsent(
                "$language/$format",
                Sidecar(
                    index = 0,
                    displayName = sibling,
                    language = language,
                    label = label(language, format),
                    format = format,
                    isDefault = false,
                ),
            )
        }

        return found.values
            .sortedWith(
                compareBy<Sidecar>(
                    // Untagged first: a bare `film.srt` is the file the user made for this copy.
                    { if (it.language.isEmpty()) 0 else 1 },
                    { it.language },
                    { FORMATS.indexOf(it.format) },
                    { it.displayName },
                ),
            )
            .mapIndexed { index, sidecar -> sidecar.copy(index = index, isDefault = index == 0) }
    }

    /** Everything before the last dot: `film` out of `film.mkv`, `film.en` out of `film.en.srt`. */
    private fun baseName(displayName: String): String? {
        val dot = displayName.lastIndexOf('.')
        return if (dot <= 0) null else displayName.substring(0, dot)
    }

    /** Two ASCII letters: `en`, `pt`. Regional subtags are out of scope for v1. */
    private fun isLanguageTag(candidate: String): Boolean =
        candidate.length == 2 && candidate.all { it in 'a'..'z' || it in 'A'..'Z' }

    private fun label(language: String, format: String): String {
        val name = when {
            language.isEmpty() -> UNTAGGED_LABEL
            else -> LANGUAGE_LABELS[language] ?: language.uppercase()
        }
        return "$name (${format.uppercase()})"
    }
}
