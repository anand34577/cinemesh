package com.cinemesh.core.room

import com.cinemesh.core.model.Cinemesh
import kotlin.math.abs

sealed interface DriftDecision {
    /** Inside the deadband, or a nudge is still settling: deliberately do nothing. */
    data object Hold : DriftDecision

    /** Multiply the nominal rate by [factor] (1 ± `DRIFT_RATE_MAX`), preserving pitch. */
    data class Nudge(val factor: Double) : DriftDecision

    /** Too far gone for a rate nudge: seek to [targetPositionMs] and hold until the instant. */
    data class Seek(val targetPositionMs: Long) : DriftDecision
}

/**
 * The three-tier correction from `docs/05-room-sync.md` section 6.
 *
 * Drift is `actual − expected`: positive means this phone is *ahead* of the room, so every
 * correction slows it or moves it back. The tiers are not arbitrary — the deadband is a
 * quarter of the 250 ms room target, and the rate zone is where a nudge would take longer to
 * converge than a single seek costs.
 *
 * The controller is stateful only in two ways: an active nudge must be allowed to *cross* the
 * deadband before it is cleared (hysteresis), and a new rate cannot be set inside the dwell
 * window, so the correction is a slow inaudible slide rather than a warble.
 */
class DriftController(
    private val deadbandMs: Long = Cinemesh.DRIFT_DEADBAND_MS,
    private val rateZoneMs: Long = Cinemesh.DRIFT_RATE_ZONE_MS,
    private val gain: Double = Cinemesh.DRIFT_RATE_GAIN,
    private val maxRate: Double = Cinemesh.DRIFT_RATE_MAX,
    private val dwellMs: Long = Cinemesh.DRIFT_RATE_MIN_DWELL_MS,
    private val intervalMs: Long = Cinemesh.DRIFT_CHECK_INTERVAL_MS,
    private val seekLeadMs: Long = Cinemesh.COMMAND_LEAD_MS,
) {
    /** Exit threshold of an active nudge, derived rather than configured. */
    private val exitThresholdMs: Long = deadbandMs / 2

    private var nudgeActive = false
    private var lastRateChangeNs: Long = Long.MIN_VALUE

    fun evaluate(
        driftMs: Long,
        nowNs: Long,
        expectedPositionMs: Long,
    ): DriftDecision {
        val magnitude = abs(driftMs)

        if (nudgeActive && magnitude <= exitThresholdMs) {
            nudgeActive = false
            return DriftDecision.Hold
        }
        if (magnitude <= deadbandMs) {
            return DriftDecision.Hold
        }
        if (magnitude > rateZoneMs) {
            nudgeActive = false
            return DriftDecision.Seek(expectedPositionMs + seekLeadMs)
        }

        val sinceLastChange = nowNs - lastRateChangeNs
        val dwellElapsed = lastRateChangeNs == Long.MIN_VALUE || sinceLastChange >= dwellMs * 1_000_000L
        if (nudgeActive && !dwellElapsed) return DriftDecision.Hold

        val raw = -gain * driftMs / intervalMs
        val clamped = raw.coerceIn(-maxRate, maxRate)
        nudgeActive = true
        lastRateChangeNs = nowNs
        return DriftDecision.Nudge(1.0 + clamped)
    }

    fun reset() {
        nudgeActive = false
        lastRateChangeNs = Long.MIN_VALUE
    }

    val isNudging: Boolean get() = nudgeActive
}
