package com.cinemesh.core.room

import com.cinemesh.core.model.Cinemesh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClockSyncTest {

    private val ms = 1_000_000L

    /** Builds a sample with a known peer offset and asymmetric delays. */
    private fun sample(
        localSentMs: Long,
        peerOffsetMs: Long,
        outboundMs: Long,
        peerHoldMs: Long,
        inboundMs: Long,
    ): ClockSample {
        val t1 = localSentMs * ms
        val peerRecv = (localSentMs + outboundMs + peerOffsetMs) * ms
        val peerSend = peerRecv + peerHoldMs * ms
        val received = (localSentMs + outboundMs + inboundMs + peerHoldMs) * ms
        return ClockSample(t1, peerRecv, peerSend, received)
    }

    @Test
    fun `offset is recovered when the two directions are symmetric`() {
        val estimator = PeerClockEstimator()
        val result = estimator.onSample(sample(1_000, peerOffsetMs = 500, outboundMs = 20, peerHoldMs = 5, inboundMs = 20))
        assertTrue(result is SampleResult.Accepted)
        assertEquals(40 * ms, result.rttNs)
        assertEquals(500 * ms, result.offsetNs)

        val outcome = estimator.endBurst()
        assertEquals(500 * ms, (outcome as BurstOutcome.Seeded).offsetNs)
        assertTrue(estimator.isSeeded)
        // Uncertainty is bounded by half the best round trip.
        assertEquals(20 * ms, estimator.uncertaintyNs)
    }

    @Test
    fun `an asymmetric link biases the offset by half the difference`() {
        val estimator = PeerClockEstimator()
        estimator.onSample(sample(1_000, peerOffsetMs = 0, outboundMs = 60, peerHoldMs = 1, inboundMs = 20))
        val seeded = estimator.endBurst() as BurstOutcome.Seeded
        // 40 ms of asymmetry shows up as a 20 ms offset error, which is why high-RTT samples are dropped.
        assertEquals(20 * ms, seeded.offsetNs)
    }

    @Test
    fun `a slow sample is rejected rather than trusted`() {
        val estimator = PeerClockEstimator()
        val slow = estimator.onSample(
            sample(1_000, peerOffsetMs = 500, outboundMs = 150, peerHoldMs = 1, inboundMs = 150),
        )
        assertTrue(slow is SampleResult.Rejected)
        assertEquals(SampleResult.Rejected.Reason.HIGH_RTT, slow.reason)
        assertEquals(BurstOutcome.NoUsableSamples, estimator.endBurst())
        assertFalse(estimator.isSeeded)
    }

    @Test
    fun `a negative round trip is refused`() {
        val estimator = PeerClockEstimator()
        // The peer claims to have held the message for 450 ms while less than 100 ms elapsed
        // on our side: either the clocks disagree wildly or the reply is a replay.
        val impossible = ClockSample(
            sentNs = 100 * ms,
            peerRecvNs = 50 * ms,
            peerSendNs = 500 * ms,
            receivedNs = 200 * ms,
        )
        assertTrue(impossible.roundTripNs < 0, "the fixture must actually be impossible")
        val result = estimator.onSample(impossible)
        assertTrue(result is SampleResult.Rejected)
        assertEquals(SampleResult.Rejected.Reason.IMPOSSIBLE_RTT, result.reason)
    }

    @Test
    fun `a burst uses its best sample, not its first`() {
        val estimator = PeerClockEstimator()
        estimator.onSample(sample(1_000, peerOffsetMs = 400, outboundMs = 45, peerHoldMs = 1, inboundMs = 45))
        estimator.onSample(sample(1_100, peerOffsetMs = 400, outboundMs = 3, peerHoldMs = 1, inboundMs = 3))
        val seeded = estimator.endBurst() as BurstOutcome.Seeded
        assertEquals(400 * ms, seeded.offsetNs)
        assertEquals(6 * ms, seeded.rttNs)
        assertEquals(3 * ms, estimator.uncertaintyNs)
    }

    @Test
    fun `later bursts are smoothed rather than snapped`() {
        val estimator = PeerClockEstimator(alpha = 0.25)
        estimator.onSample(sample(1_000, peerOffsetMs = 500, outboundMs = 2, peerHoldMs = 1, inboundMs = 2))
        estimator.endBurst()

        estimator.onSample(sample(20_000, peerOffsetMs = 600, outboundMs = 2, peerHoldMs = 1, inboundMs = 2))
        val smoothed = estimator.endBurst() as BurstOutcome.Smoothed
        assertEquals(500 * ms, smoothed.previousOffsetNs)
        assertEquals(525 * ms, smoothed.offsetNs)
    }

    @Test
    fun `conversions round trip`() {
        val estimator = PeerClockEstimator()
        estimator.onSample(sample(1_000, peerOffsetMs = -250, outboundMs = 2, peerHoldMs = 1, inboundMs = 2))
        estimator.endBurst()

        val local = 7_000 * ms
        assertEquals(local, estimator.peerToLocal(estimator.localToPeer(local)))
        assertEquals(local + estimator.offsetNs, estimator.localToPeer(local))
    }

    @Test
    fun `a fresh estimator has no usable offset`() {
        val estimator = PeerClockEstimator()
        assertFalse(estimator.isSeeded)
        assertEquals(Long.MAX_VALUE, estimator.uncertaintyNs)
        assertEquals(BurstOutcome.NoUsableSamples, estimator.endBurst())
        // Never trusted as zero in anger: the uncertainty says "unknown".
        assertTrue(estimator.uncertaintyNs > Cinemesh.CLOCK_MAX_ACCEPTED_RTT_MS * ms)
    }
}
