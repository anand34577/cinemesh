package com.cinemesh.core.pairing

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId

/**
 * The budget of join attempts, per device and per source address.
 *
 * Two counters because a fresh identity key resets the per-device one (contract section 7,
 * delta D9): an attacker on a fast connection can mint identities, but every one of them still
 * arrives from an address, and an address rotates far more slowly than a keypair.
 *
 * Only attempts that reached the host's verification count. A joiner that closed the socket
 * mid-handshake abandoned its attempt without spending one (`docs/03` section 5.3), which is why
 * the caller consumes an attempt at the verification step and not at the greeting.
 */
class AttemptLimiter(
    private val maxPerDevice: Int = Cinemesh.PAIRING_MAX_ATTEMPTS,
    private val maxPerSource: Int = Cinemesh.PAIRING_MAX_ATTEMPTS_PER_SOURCE,
    private val windowMs: Long = Cinemesh.PAIRING_ATTEMPT_WINDOW_MS,
) {

    private val byDevice = HashMap<String, ArrayDeque<Long>>()
    private val bySource = HashMap<String, ArrayDeque<Long>>()

    /** Attempts kept for [deviceId] inside the window, oldest first. Exposed for the host screen. */
    @Synchronized
    fun attemptsFor(deviceId: DeviceId, nowMs: Long): Int {
        prune(byDevice[deviceId.value], nowMs)
        return byDevice[deviceId.value]?.size ?: 0
    }

    /**
     * Records one attempt and reports whether it is allowed.
     *
     * A refusal records nothing, so a blocked caller cannot extend its own block by hammering.
     */
    @Synchronized
    fun consume(deviceId: DeviceId, sourceAddress: String, nowMs: Long): AttemptVerdict {
        val device = byDevice.getOrPut(deviceId.value) { ArrayDeque() }
        val source = bySource.getOrPut(sourceAddress) { ArrayDeque() }
        prune(device, nowMs)
        prune(source, nowMs)

        if (device.size >= maxPerDevice) {
            return AttemptVerdict.RateLimited(
                retryAfterMs = retryAfter(device, nowMs),
                scope = AttemptScope.DEVICE,
                remaining = 0,
            )
        }
        if (source.size >= maxPerSource) {
            return AttemptVerdict.RateLimited(
                retryAfterMs = retryAfter(source, nowMs),
                scope = AttemptScope.SOURCE,
                remaining = 0,
            )
        }

        device.addLast(nowMs)
        source.addLast(nowMs)
        return AttemptVerdict.Allowed(remaining = maxPerDevice - device.size)
    }

    /** Forgets everything: called when a group is left, because the budget belongs to a group. */
    @Synchronized
    fun reset() {
        byDevice.clear()
        bySource.clear()
    }

    private fun prune(entries: ArrayDeque<Long>?, nowMs: Long) {
        if (entries == null) return
        while (entries.isNotEmpty() && nowMs - entries.first() >= windowMs) entries.removeFirst()
    }

    private fun retryAfter(entries: ArrayDeque<Long>, nowMs: Long): Long =
        if (entries.isEmpty()) 0L else (windowMs - (nowMs - entries.first())).coerceAtLeast(0L)
}

/** Whether a join may proceed. [Allowed.remaining] drives the host's "attempt 3 of 5" copy. */
sealed interface AttemptVerdict {

    data class Allowed(val remaining: Int) : AttemptVerdict

    data class RateLimited(
        val retryAfterMs: Long,
        val scope: AttemptScope,
        val remaining: Int = 0,
    ) : AttemptVerdict
}

/** Which budget ran out, so the host can say "wait a minute" or "this phone is trying too often". */
enum class AttemptScope { DEVICE, SOURCE }
