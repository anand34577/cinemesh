package com.cinemesh.core.room

/**
 * The only clock sync arithmetic may use: `SystemClock.elapsedRealtimeNanos()` on a device,
 * an injected counter in a test. Monotonic, unaffected by the user changing the time zone.
 * Wall clock is banned from sync (contract section 3.1).
 */
fun interface MonotonicClock {
    fun nowNs(): Long
}
