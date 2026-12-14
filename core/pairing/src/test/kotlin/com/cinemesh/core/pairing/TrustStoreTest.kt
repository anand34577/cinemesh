package com.cinemesh.core.pairing

import com.cinemesh.core.crypto.JvmIdentityKey
import com.cinemesh.core.crypto.SpkiPin
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.PairingMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The trust set's merge rules are the whole convergence story of a serverless design: two phones
 * that were apart must agree when they meet again, and a removal must beat a late grant.
 */
class TrustStoreTest {

    private val groupId = GroupId.of(ByteArray(8) { 0x02 })
    private val alice = JvmIdentityKey.generate()
    private val bob = JvmIdentityKey.generate()

    private fun record(
        key: JvmIdentityKey,
        trustedEpochMs: Long = 1_000L,
        name: String = "Phone",
        pin: ByteArray = SpkiPin.of(key.publicKeyEncoded),
        addedVia: PairingMethod = PairingMethod.QR,
    ) = PeerRecord(
        deviceId = key.deviceId,
        displayName = name,
        identityPublicKey = key.publicKeyEncoded,
        tlsPin = pin,
        trustedEpochMs = trustedEpochMs,
        groupId = groupId,
        addedVia = addedVia,
    )

    @Test
    fun `a new peer is admitted and reported as applied`() {
        val store = TrustStore()
        val outcome = store.merge(record(alice))
        assertTrue(outcome is TrustOutcome.Applied)
        assertTrue(store.isTrusted(alice.deviceId))
        assertEquals(1, store.trusted().size)
        assertEquals(TrustEvent.Kind.GRANTED, store.audit().single().kind)
    }

    @Test
    fun `the same grant twice changes nothing and writes nothing`() {
        val store = TrustStore()
        val first = record(alice)
        store.merge(first)
        val second = store.merge(first)
        assertTrue(second is TrustOutcome.Unchanged)
        assertEquals(1, store.audit().size)
    }

    @Test
    fun `an older grant for a known peer is refused`() {
        val store = TrustStore()
        store.merge(record(alice, trustedEpochMs = 5_000L))
        val stale = store.merge(record(alice, trustedEpochMs = 1_000L))
        assertTrue(stale is TrustOutcome.Refused)
        assertEquals(TrustRefusal.STALE_GRANT, (stale as TrustOutcome.Refused).reason)
    }

    @Test
    fun `a revocation is a tombstone that a late grant cannot undo`() {
        val store = TrustStore()
        store.merge(record(alice, trustedEpochMs = 1_000L))
        store.revoke(alice.deviceId, epochMs = 2_000L, reason = "removed by the user")
        assertTrue(!store.isTrusted(alice.deviceId))

        val lateGrant = store.merge(record(alice, trustedEpochMs = 1_500L))
        assertTrue(lateGrant is TrustOutcome.Refused)
        assertEquals(TrustRefusal.TOMBSTONED, (lateGrant as TrustOutcome.Refused).reason)
        assertTrue(!store.isTrusted(alice.deviceId))
        assertEquals(TrustEvent.Kind.REFUSED_GRANT, store.audit().last().kind)
    }

    @Test
    fun `a grant newer than a tombstone re-admits the phone, as an equal epoch would not`() {
        val store = TrustStore()
        store.merge(record(alice, trustedEpochMs = 1_000L))
        store.revoke(alice.deviceId, epochMs = 2_000L)
        val newer = store.merge(record(alice, trustedEpochMs = 3_000L))
        assertTrue(newer is TrustOutcome.Applied)
        assertTrue(store.isTrusted(alice.deviceId))
    }

    @Test
    fun `an equal epoch with a reissued certificate rotates the pin and keeps the identity`() {
        val store = TrustStore()
        val original = record(alice, trustedEpochMs = 1_000L)
        store.merge(original)
        val rotated = record(
            alice,
            trustedEpochMs = 1_000L,
            pin = SpkiPin.of(JvmIdentityKey.generate().publicKeyEncoded),
        )
        val outcome = store.merge(rotated)
        assertTrue(outcome is TrustOutcome.Applied)
        val record = (outcome as TrustOutcome.Applied).record
        assertEquals(alice.deviceId, record.deviceId)
        assertTrue(record.tlsPin.contentEquals(rotated.tlsPin))
        assertTrue(store.audit().any { it.kind == TrustEvent.Kind.PIN_ROTATED })
    }

    @Test
    fun `the same device id under a different identity key is refused and audited`() {
        val store = TrustStore()
        store.merge(record(alice))
        val impostor = record(alice).copy(identityPublicKey = bob.publicKeyEncoded)
        val outcome = store.merge(impostor)
        assertTrue(outcome is TrustOutcome.Refused)
        assertEquals(TrustRefusal.KEY_CONFLICT, (outcome as TrustOutcome.Refused).reason)
        assertEquals(alice.publicKeyEncoded.size, store.get(alice.deviceId)!!.identityPublicKey.size)
        assertTrue(store.get(alice.deviceId)!!.identityPublicKey.contentEquals(alice.publicKeyEncoded))
        assertEquals(TrustEvent.Kind.KEY_CONFLICT, store.audit().last().kind)
    }

    @Test
    fun `revoking an unknown device is refused rather than inventing a tombstone`() {
        val store = TrustStore()
        val outcome = store.revoke(bob.deviceId, epochMs = 1_000L)
        assertEquals(TrustRefusal.UNKNOWN_DEVICE, (outcome as TrustOutcome.Refused).reason)
        assertNull(store.get(bob.deviceId))
    }

    @Test
    fun `a peer list merges as a union and keeps the maximum epoch`() {
        val carol = JvmIdentityKey.generate()
        val store = TrustStore(initial = listOf(record(alice, trustedEpochMs = 4_000L)))
        store.merge(record(alice, trustedEpochMs = 6_000L))
        store.merge(record(bob, trustedEpochMs = 1_000L))
        store.merge(record(carol, trustedEpochMs = 1_000L))
        assertEquals(3, store.trusted().size)
        assertEquals(6_000L, store.get(alice.deviceId)!!.trustedEpochMs)
    }

    @Test
    fun `a tombstoned peer is never marked seen and keeps its place in the audit`() {
        val store = TrustStore()
        store.merge(record(alice))
        store.revoke(alice.deviceId, epochMs = 5_000L)
        store.noteSeen(alice.deviceId, epochMs = 6_000L, address = "192.168.1.44:47800")
        assertEquals(0L, store.get(alice.deviceId)!!.lastSeenEpochMs)
        assertEquals(TrustEvent.Kind.REVOKED, store.audit().last().kind)
    }

    @Test
    fun `a trusted peer's address is remembered once and moved to the front`() {
        val store = TrustStore()
        store.merge(record(alice))
        store.noteSeen(alice.deviceId, 1_000L, "192.168.1.10:47800")
        store.noteSeen(alice.deviceId, 2_000L, "192.168.1.11:47800")
        val addresses = store.get(alice.deviceId)!!.addresses
        assertEquals(listOf("192.168.1.11:47800", "192.168.1.10:47800"), addresses)
        assertEquals(2_000L, store.get(alice.deviceId)!!.lastSeenEpochMs)
        repeat(10) { index -> store.noteSeen(alice.deviceId, 3_000L + index, "10.0.0.$index:47800") }
        assertEquals(4, store.get(alice.deviceId)!!.addresses.size)
    }

    @Test
    fun `a written record is handed to the caller so it can be persisted`() {
        val written = mutableListOf<PeerRecord>()
        val store = TrustStore(onChange = { written += it })
        store.merge(record(alice))
        store.revoke(alice.deviceId, epochMs = 2_000L)
        assertEquals(2, written.size)
        assertTrue(written.last().revokedEpochMs != null)
    }
}

/**
 * The attempt budget exists because a six-digit code is only 20 bits. Five attempts in ten minutes
 * per device is one per 120 seconds, and the per-source counter backs it up when an attacker mints
 * a new identity key.
 */
class AttemptLimiterTest {

    private val device = DeviceId.of(ByteArray(16) { 0x42 })
    private val now = 1_000_000L

    @Test
    fun `five attempts are allowed and the sixth is refused`() {
        val limiter = AttemptLimiter()
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS) { index ->
            val verdict = limiter.consume(device, "192.168.1.9:5000", now + index)
            assertTrue(verdict is AttemptVerdict.Allowed, "attempt ${index + 1} was refused")
            assertEquals(Cinemesh.PAIRING_MAX_ATTEMPTS - index - 1, (verdict as AttemptVerdict.Allowed).remaining)
        }
        val refused = limiter.consume(device, "192.168.1.9:5000", now + 10)
        val limited = refused as AttemptVerdict.RateLimited
        assertEquals(AttemptScope.DEVICE, limited.scope)
        assertTrue(limited.retryAfterMs > 0)
    }

    @Test
    fun `a refused attempt does not extend its own block`() {
        val limiter = AttemptLimiter()
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS) { limiter.consume(device, "192.168.1.9:5000", now) }
        val first = (limiter.consume(device, "192.168.1.9:5000", now) as AttemptVerdict.RateLimited).retryAfterMs
        val second = (limiter.consume(device, "192.168.1.9:5000", now) as AttemptVerdict.RateLimited).retryAfterMs
        assertEquals(first, second)
    }

    @Test
    fun `the window slides, so a patient attacker is allowed again`() {
        val limiter = AttemptLimiter()
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS) { limiter.consume(device, "192.168.1.9:5000", now) }
        assertTrue(limiter.consume(device, "192.168.1.9:5000", now) is AttemptVerdict.RateLimited)
        val later = now + Cinemesh.PAIRING_ATTEMPT_WINDOW_MS + 1
        assertTrue(limiter.consume(device, "192.168.1.9:5000", later) is AttemptVerdict.Allowed)
    }

    @Test
    fun `a fresh identity key from one address is bounded by the per-source counter`() {
        val limiter = AttemptLimiter()
        val address = "192.168.1.9:5000"
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS_PER_SOURCE) { index ->
            val key = DeviceId.of(ByteArray(16) { index.toByte() })
            assertTrue(limiter.consume(key, address, now) is AttemptVerdict.Allowed, "attempt ${index + 1}")
        }
        val next = DeviceId.of(ByteArray(16) { 0x7F })
        val limited = limiter.consume(next, address, now) as AttemptVerdict.RateLimited
        assertEquals(AttemptScope.SOURCE, limited.scope)
    }

    @Test
    fun `a different address is its own budget`() {
        val limiter = AttemptLimiter()
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS_PER_SOURCE) { index ->
            limiter.consume(DeviceId.of(ByteArray(16) { index.toByte() }), "192.168.1.9:5000", now)
        }
        val fresh = limiter.consume(DeviceId.of(ByteArray(16) { 0x33 }), "192.168.1.10:5000", now)
        assertTrue(fresh is AttemptVerdict.Allowed)
    }

    @Test
    fun `resetting the budget forgets both counters`() {
        val limiter = AttemptLimiter()
        repeat(Cinemesh.PAIRING_MAX_ATTEMPTS) { limiter.consume(device, "192.168.1.9:5000", now) }
        limiter.reset()
        assertEquals(0, limiter.attemptsFor(device, now))
        assertTrue(limiter.consume(device, "192.168.1.9:5000", now) is AttemptVerdict.Allowed)
    }
}
