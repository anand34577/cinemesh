package com.cinemesh.core.room

import com.cinemesh.core.model.Cinemesh

/**
 * One four-timestamp exchange (contract 10.1's `Ping`/`Pong`), all values in nanoseconds.
 *
 * [sentNs] and [receivedNs] are on our monotonic clock; [peerRecvNs] and [peerSendNs] are on
 * the peer's. The difference between the two clocks is what we are after.
 */
data class ClockSample(
    val sentNs: Long,
    val peerRecvNs: Long,
    val peerSendNs: Long,
    val receivedNs: Long,
) {
    /** Total time on the wire, minus the time the peer held the message. */
    val roundTripNs: Long get() = (receivedNs - sentNs) - (peerSendNs - peerRecvNs)

    /** (peer clock) − (our clock), assuming the two one-way delays are equal. */
    val offsetNs: Long get() = ((peerRecvNs - sentNs) + (peerSendNs - receivedNs)) / 2
}

sealed interface SampleResult {
    data class Accepted(val offsetNs: Long, val rttNs: Long) : SampleResult

    data class Rejected(val reason: Reason, val rttNs: Long) : SampleResult {
        enum class Reason {
            /** The round trip is longer than we are willing to trust; its error can exceed the deadband. */
            HIGH_RTT,

            /** A negative round trip means the clocks or the peer's arithmetic are lying. */
            IMPOSSIBLE_RTT,
        }
    }
}

sealed interface BurstOutcome {
    data class Seeded(val offsetNs: Long, val rttNs: Long) : BurstOutcome
    data class Smoothed(val offsetNs: Long, val rttNs: Long, val previousOffsetNs: Long) : BurstOutcome
    data object NoUsableSamples : BurstOutcome
}

/**
 * Estimates the offset between our monotonic clock and one peer's.
 *
 * A burst is a small group of samples taken together (a join takes
 * [Cinemesh.CLOCK_SAMPLES_AT_JOIN] of them). Inside a burst only the **minimum-RTT** sample is
 * used, because its offset error is bounded by RTT/2 and everything else is noise. Across
 * bursts the offset is smoothed by an EMA, so one unlucky burst cannot move the room.
 */
class PeerClockEstimator(
    private val alpha: Double = Cinemesh.CLOCK_SMOOTHING_ALPHA,
    private val maxRttNs: Long = Cinemesh.CLOCK_MAX_ACCEPTED_RTT_MS * 1_000_000L,
) {
    private val burst = ArrayList<ClockSample>()

    var offsetNs: Long = 0L
        private set

    /** RTT of the best sample ever accepted: the bound on our uncertainty is half of it. */
    var bestRttNs: Long = Long.MAX_VALUE
        private set

    var acceptedSamples: Int = 0
        private set

    private var seeded = false

    val isSeeded: Boolean get() = seeded

    /** How wrong the offset could be: RTT/2 of the best sample seen. */
    val uncertaintyNs: Long
        get() = when (bestRttNs) {
            Long.MAX_VALUE -> Long.MAX_VALUE
            else -> bestRttNs / 2
        }

    fun onSample(sample: ClockSample): SampleResult {
        val rtt = sample.roundTripNs
        if (rtt < 0) return SampleResult.Rejected(SampleResult.Rejected.Reason.IMPOSSIBLE_RTT, rtt)
        if (rtt > maxRttNs) return SampleResult.Rejected(SampleResult.Rejected.Reason.HIGH_RTT, rtt)

        burst += sample
        acceptedSamples++
        if (rtt < bestRttNs) bestRttNs = rtt
        return SampleResult.Accepted(sample.offsetNs, rtt)
    }

    /** Closes the current burst, applying its best sample. Called after the samples are in. */
    fun endBurst(): BurstOutcome {
        val best = burst.minByOrNull { it.roundTripNs } ?: return BurstOutcome.NoUsableSamples
        burst.clear()

        val rtt = best.roundTripNs
        if (rtt < 0 || rtt > maxRttNs) return BurstOutcome.NoUsableSamples

        val measured = best.offsetNs
        return if (!seeded) {
            seeded = true
            offsetNs = measured
            BurstOutcome.Seeded(offsetNs, rtt)
        } else {
            val previous = offsetNs
            offsetNs = Math.round(offsetNs + alpha * (measured - offsetNs))
            BurstOutcome.Smoothed(offsetNs, rtt, previous)
        }
    }

    /** Converts an instant on the peer's clock into ours. */
    fun peerToLocal(peerNs: Long): Long = peerNs - offsetNs

    /** Converts an instant on our clock into the peer's. */
    fun localToPeer(localNs: Long): Long = localNs + offsetNs

    fun reset() {
        burst.clear()
        offsetNs = 0L
        bestRttNs = Long.MAX_VALUE
        acceptedSamples = 0
        seeded = false
    }
}
