package com.cinemesh.core.room

import com.cinemesh.core.model.Cinemesh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DriftControllerTest {

    private val ms = 1_000_000L
    private val t0 = 5_000_000_000_000L

    @Test
    fun `inside the deadband nothing happens`() {
        val controller = DriftController()
        for (drift in listOf(0L, 1L, -1L, 99L, -99L, Cinemesh.DRIFT_DEADBAND_MS)) {
            assertEquals(DriftDecision.Hold, controller.evaluate(drift, t0, expectedPositionMs = 10_000), "drift $drift")
        }
        assertFalse(controller.isNudging)
    }

    @Test
    fun `a moderate drift is nudged, and the nudge is clamped`() {
        val controller = DriftController()
        val decision = controller.evaluate(driftMs = 150, nowNs = t0, expectedPositionMs = 10_000)
        assertIs<DriftDecision.Nudge>(decision)
        // 0.5 * 150 / 1000 = 0.075, clamped to 0.03: this phone is ahead, so it slows down.
        assertEquals(0.97, decision.factor, 1e-9)
        assertTrue(controller.isNudging)
    }

    @Test
    fun `a phone behind the room speeds up`() {
        val decision = DriftController().evaluate(driftMs = -150, nowNs = t0, expectedPositionMs = 10_000)
        assertIs<DriftDecision.Nudge>(decision)
        assertEquals(1.03, decision.factor, 1e-9)
    }

    @Test
    fun `the nudge saturates well inside the deadband`() {
        // Every drift the controller actually acts on is already clamped; documented in 05 §6.1.
        for (drift in listOf(101L, 111L, 333L, 900L, Cinemesh.DRIFT_RATE_ZONE_MS)) {
            val decision = DriftController().evaluate(drift, t0, expectedPositionMs = 0)
            assertIs<DriftDecision.Nudge>(decision, "drift $drift")
            assertEquals(0.97, decision.factor, 1e-9, "drift $drift")
        }
    }

    @Test
    fun `beyond the rate zone it seeks to a future position`() {
        val decision = DriftController().evaluate(
            driftMs = Cinemesh.DRIFT_RATE_ZONE_MS + 1,
            nowNs = t0,
            expectedPositionMs = 42_000,
        )
        assertIs<DriftDecision.Seek>(decision)
        // The seek targets where the room will be when the first frame lands, not where it is now.
        assertEquals(42_000 + Cinemesh.COMMAND_LEAD_MS, decision.targetPositionMs)
    }

    @Test
    fun `a new rate is not set inside the dwell window`() {
        val controller = DriftController()
        assertIs<DriftDecision.Nudge>(controller.evaluate(200, t0, 0))

        // Half a dwell later the drift is still there, but changing the rate again would warble.
        val held = controller.evaluate(200, t0 + Cinemesh.DRIFT_RATE_MIN_DWELL_MS / 2 * ms, 0)
        assertEquals(DriftDecision.Hold, held)
        assertEquals(true, controller.isNudging)

        // Once the dwell elapses, correcting again is allowed.
        val again = controller.evaluate(200, t0 + Cinemesh.DRIFT_RATE_MIN_DWELL_MS * ms, 0)
        assertIs<DriftDecision.Nudge>(again)
    }

    @Test
    fun `an active nudge must cross the deadband before it is cleared`() {
        val controller = DriftController()
        assertIs<DriftDecision.Nudge>(controller.evaluate(150, t0, 0))

        // Inside the band but outside the exit threshold: hold, keep the nudge armed.
        assertEquals(DriftDecision.Hold, controller.evaluate(60, t0 + 3_000 * ms, 0))
        assertTrue(controller.isNudging)

        // Past the exit threshold (half the deadband) the nudge is retired.
        assertEquals(DriftDecision.Hold, controller.evaluate(40, t0 + 4_000 * ms, 0))
        assertFalse(controller.isNudging)
    }

    @Test
    fun `a seek clears the nudge state so the next comparison is clean`() {
        val controller = DriftController()
        assertIs<DriftDecision.Nudge>(controller.evaluate(300, t0, 0))
        assertIs<DriftDecision.Seek>(controller.evaluate(5_000, t0 + 100 * ms, 0))
        assertFalse(controller.isNudging)

        // Immediately after a seek the dwell no longer suppresses a fresh correction.
        assertIs<DriftDecision.Nudge>(controller.evaluate(200, t0 + 200 * ms, 0))
    }

    @Test
    fun `the factor never leaves the audible-safety bounds`() {
        val controller = DriftController()
        for (drift in 101L..Cinemesh.DRIFT_RATE_ZONE_MS) {
            val decision = controller.evaluate(drift, t0 + drift * ms, 0)
            if (decision is DriftDecision.Nudge) {
                assertTrue(
                    decision.factor >= 1 - Cinemesh.DRIFT_RATE_MAX - 1e-9 &&
                        decision.factor <= 1 + Cinemesh.DRIFT_RATE_MAX + 1e-9,
                    "factor ${decision.factor} at drift $drift",
                )
            }
        }
    }
}
