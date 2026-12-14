package com.cinemesh.core.mediaserver

/**
 * The outcome of looking at a `Range` header (contract section 5).
 *
 * Only single ranges exist here: a multipart response is never produced and a request for one
 * is refused, because the only client this server has (ExoPlayer, or a relayed external
 * player) asks for one range at a time.
 */
sealed interface RangeDecision {
    /** No `Range` header: serve the whole file with `200`. */
    data class Full(val size: Long) : RangeDecision

    /** Serve `206` with these inclusive bounds. */
    data class Partial(val start: Long, val endInclusive: Long) : RangeDecision

    /** The range cannot be satisfied: `416` with `Content-Range: bytes * /size`. */
    data class Unsatisfiable(val size: Long) : RangeDecision

    /** The header is not something we implement: `400`. */
    data class Malformed(val reason: String) : RangeDecision
}

object HttpRanges {

    fun parse(header: String?, size: Long): RangeDecision {
        if (size <= 0) return RangeDecision.Unsatisfiable(0)
        if (header.isNullOrBlank()) return RangeDecision.Full(size)

        val trimmed = header.trim()
        val equals = trimmed.indexOf('=')
        if (equals <= 0) return RangeDecision.Malformed("no unit in '$trimmed'")

        val unit = trimmed.substring(0, equals).trim()
        if (!unit.equals("bytes", ignoreCase = true)) return RangeDecision.Malformed("unsupported unit '$unit'")

        val spec = trimmed.substring(equals + 1).trim()
        if (spec.isEmpty()) return RangeDecision.Malformed("empty range")
        if (spec.contains(',')) return RangeDecision.Malformed("multipart ranges are not implemented")

        val dash = spec.indexOf('-')
        if (dash < 0) return RangeDecision.Malformed("missing '-' in '$spec'")

        val startText = spec.substring(0, dash).trim()
        val endText = spec.substring(dash + 1).trim()

        // Syllabus case: "bytes=-n" is the last n bytes.
        if (startText.isEmpty()) {
            // A second dash ("bytes=--5") is not a negative suffix, it is nonsense.
            if (endText.startsWith("-")) return RangeDecision.Malformed("negative suffix '$endText'")
            val suffix = endText.toLongOrNull() ?: return RangeDecision.Malformed("bad suffix '$endText'")
            if (suffix <= 0) return RangeDecision.Unsatisfiable(size)
            val start = (size - suffix).coerceAtLeast(0)
            return RangeDecision.Partial(start, size - 1)
        }

        val start = startText.toLongOrNull() ?: return RangeDecision.Malformed("bad start '$startText'")
        if (start < 0) return RangeDecision.Malformed("negative start '$startText'")

        if (endText.isEmpty()) {
            if (start >= size) return RangeDecision.Unsatisfiable(size)
            return RangeDecision.Partial(start, size - 1)
        }

        val end = endText.toLongOrNull() ?: return RangeDecision.Malformed("bad end '$endText'")
        if (end < start) return RangeDecision.Malformed("end $end before start $start")
        if (start >= size) return RangeDecision.Unsatisfiable(size)

        return RangeDecision.Partial(start, minOf(end, size - 1))
    }

    fun contentRange(start: Long, endInclusive: Long, size: Long): String = "bytes $start-$endInclusive/$size"

    fun unsatisfiedContentRange(size: Long): String = "bytes */$size"

    /** Bytes a `Partial` decision will actually send. */
    fun lengthOf(decision: RangeDecision): Long = when (decision) {
        is RangeDecision.Partial -> decision.endInclusive - decision.start + 1
        is RangeDecision.Full -> decision.size
        else -> 0
    }
}
