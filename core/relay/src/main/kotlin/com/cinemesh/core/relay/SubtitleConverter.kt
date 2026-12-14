package com.cinemesh.core.relay

/**
 * SRT to WebVTT, because the media contract serves every subtitle as `text/vtt` and most sidecars
 * in the wild are SRT.
 *
 * The conversion is deliberately literal: cue numbers are dropped, `,` becomes `.` in the timings,
 * timings are normalised to `HH:MM:SS.mmm`, and a BOM or a legacy single-byte charset is dealt with
 * before anything else. What it does not do is flatten `ASS`/`SSA` styling — that changes what the
 * viewer sees without saying so, which is why those formats are not offered at all in v1.
 */
object SubtitleConverter {

    /** Formats the media endpoint is willing to serve. Everything else is absent, not approximated. */
    val SUPPORTED = setOf("srt", "vtt")

    /** The MIME type the endpoint always answers with (contract section 5). */
    const val CONTENT_TYPE = "text/vtt"

    private val TIMING = Regex(
        """^\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})(.*)$""",
    )
    private val CUE_NUMBER = Regex("""^\s*\d{1,5}\s*$""")

    /**
     * Converts [bytes] to WebVTT text. Already-valid WebVTT passes through with its header
     * normalised, so one code path serves both formats and a caller never has to know which it holds.
     */
    fun toWebVtt(bytes: ByteArray, format: String): String {
        require(format.lowercase() in SUPPORTED) { "'$format' is not a subtitle format this build serves" }
        val text = decode(bytes).removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')
        val alreadyVtt = format.equals("vtt", ignoreCase = true) ||
            lines.firstOrNull { it.isNotBlank() }?.trim()?.startsWith("WEBVTT") == true
        val body = if (alreadyVtt) lines.dropWhile { !it.trim().startsWith("WEBVTT") }.drop(1) else lines

        val out = StringBuilder(text.length + 16)
        out.append("WEBVTT\n\n")
        for (index in body.indices) {
            val line = body[index]
            if (TIMING.matches(line)) {
                out.append(normaliseTiming(line)).append('\n')
                continue
            }
            // A bare number is SRT's cue index only when the next line is a timing; anything else
            // that happens to be a number is dialogue and stays.
            val dropAsIndex = CUE_NUMBER.matches(line) &&
                body.getOrNull(index + 1)?.let { TIMING.matches(it) } == true
            if (dropAsIndex) continue
            out.append(line).append('\n')
        }
        return out.toString().trimEnd() + "\n"
    }

    /**
     * Decodes the bytes. UTF-8 first, with a fallback rather than replacement characters: a legacy
     * `.srt` from a Windows tool is single-byte, and mojibake is worse than an approximation.
     */
    fun decode(bytes: ByteArray): String =
        runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
            .getOrElse { String(bytes, Charsets.ISO_8859_1) }

    /**
     * `HH:MM:SS.mmm` with the hours field mandatory, because a player that has to guess whether
     * `01:02,3` means minutes or hours guesses wrong. Any cue settings after the arrow are kept.
     */
    private fun normaliseTiming(line: String): String {
        val groups = TIMING.matchEntire(line)?.groupValues ?: return line
        val from = stamp(
            hours = groups[1].ifEmpty { "0" }.toLong(),
            minutes = groups[2].toLong(),
            seconds = groups[3].toLong(),
            millis = groups[4],
        )
        val to = stamp(
            hours = groups[5].ifEmpty { "0" }.toLong(),
            minutes = groups[6].toLong(),
            seconds = groups[7].toLong(),
            millis = groups[8],
        )
        return "$from --> $to${groups[9]}"
    }

    private fun stamp(hours: Long, minutes: Long, seconds: Long, millis: String): String {
        val totalMillis = hours * 3_600_000 + minutes * 60_000 + seconds * 1_000 + millis.padEnd(3, '0').toLong()
        val stampHours = totalMillis / 3_600_000
        val stampMinutes = (totalMillis % 3_600_000) / 60_000
        val stampSeconds = (totalMillis % 60_000) / 1_000
        val stampMillis = totalMillis % 1_000
        return "%02d:%02d:%02d.%03d".format(stampHours, stampMinutes, stampSeconds, stampMillis)
    }
}
