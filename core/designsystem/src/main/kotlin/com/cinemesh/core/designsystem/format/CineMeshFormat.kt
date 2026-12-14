package com.cinemesh.core.designsystem.format

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Every number the interface shows a person goes through here, so "1h 58m" is spelled the same
 * way on the library card, the sheet and the devices panel. Pure functions: no clock is read
 * inside, so a caller can test a state at a fixed instant.
 */
object CineMeshFormat {

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L

    /** "1h 58m", "52m", "40s". Empty for an unknown duration, so a row can drop the slot. */
    fun runtime(durationMs: Long?): String {
        if (durationMs == null || durationMs <= 0L) return ""
        val totalMinutes = durationMs / MINUTE_MS
        if (totalMinutes < 1L) return "${durationMs / 1000L}s"
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "${hours}h"
            else -> "${minutes}m"
        }
    }

    /** A player position as "41:12" or "1:41:12". */
    fun clock(positionMs: Long): String {
        val safe = if (positionMs < 0L) 0L else positionMs
        val totalSeconds = safe / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /** "41 of 118 minutes", used as the spoken resume position. */
    fun resumeSentence(positionMs: Long, durationMs: Long?): String {
        val minutesIn = (positionMs / MINUTE_MS).coerceAtLeast(0L)
        val total = durationMs?.let { it / MINUTE_MS }
        return if (total != null && total > 0L) {
            "$minutesIn of $total minutes in"
        } else {
            "$minutesIn minutes in"
        }
    }

    /** A file size for the panels: "18 GB", "940 MB". */
    fun size(sizeBytes: Long): String {
        if (sizeBytes <= 0L) return "unknown size"
        val gigabytes = sizeBytes / 1_000_000_000.0
        if (gigabytes >= 1.0) return "%.1f GB".format(gigabytes).replace(".0 GB", " GB")
        val megabytes = sizeBytes / 1_000_000.0
        if (megabytes >= 1.0) return "${megabytes.roundToInt()} MB"
        return "${sizeBytes / 1000L} KB"
    }

    /** Uplink as a person reads it: "16.4 Mbps", "820 kbps", "nothing right now". */
    fun rate(kbps: Int): String = when {
        kbps <= 0 -> "nothing right now"
        kbps >= 1_000 -> "%.1f Mbps".format(kbps / 1_000.0)
        else -> "$kbps kbps"
    }

    /** "54%", or "charging"? Not known here, so only the number. */
    fun percent(value: Int?): String = value?.let { "$it%" } ?: "unknown"

    /** "S1 E2", "S2 E11". */
    fun episode(season: Int?, episode: Int?): String? = when {
        season != null && episode != null -> "S$season E$episode"
        episode != null -> "E$episode"
        else -> null
    }

    /**
     * Last seen in words a person would use out loud. Anything older than a week stops counting
     * days, because "23 days ago" tells nobody anything useful.
     */
    fun lastSeen(nowMs: Long, thenMs: Long): String {
        if (thenMs <= 0L) return "not seen yet"
        val delta = abs(nowMs - thenMs)
        return when {
            delta < 10_000L -> "just now"
            delta < MINUTE_MS -> "${delta / 1000L} seconds ago"
            delta < 2 * MINUTE_MS -> "a minute ago"
            delta < HOUR_MS -> "${delta / MINUTE_MS} minutes ago"
            delta < 2 * HOUR_MS -> "an hour ago"
            delta < DAY_MS -> "${delta / HOUR_MS} hours ago"
            delta < 2 * DAY_MS -> "yesterday"
            delta < 7 * DAY_MS -> "${delta / DAY_MS} days ago"
            else -> "over a week ago"
        }
    }

    /** How far into a title a resume position sits, clamped, or null when nothing is known. */
    fun progressFraction(positionMs: Long?, durationMs: Long?): Float? {
        if (positionMs == null || durationMs == null || durationMs <= 0L) return null
        return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }
}
