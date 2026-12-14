package com.cinemesh.core.pairing

import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.proto.DevicePermissions

/**
 * One trusted phone, as this device remembers it.
 *
 * Trust is anchored in [identityPublicKey], never in an address or a name (contract `R3`). The
 * pin beside it is rotatable: a reissued certificate arrives inside an identity-signed `Hello`
 * and is accepted as the same device, which is what makes certificate rotation cost a reconnect
 * rather than a re-pair.
 */
data class PeerRecord(
    val deviceId: DeviceId,
    val displayName: String,
    val identityPublicKey: ByteArray,
    val tlsPin: ByteArray,
    val trustedEpochMs: Long,
    val revokedEpochMs: Long? = null,
    val groupId: GroupId? = null,
    val addedVia: PairingMethod = PairingMethod.UNSPECIFIED,
    val permissions: DevicePermissions = DevicePermissions(),
    val lastSeenEpochMs: Long = 0L,
    val addresses: List<String> = emptyList(),
) {

    val isTrusted: Boolean get() = revokedEpochMs == null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PeerRecord) return false
        return deviceId == other.deviceId &&
            displayName == other.displayName &&
            identityPublicKey.contentEquals(other.identityPublicKey) &&
            tlsPin.contentEquals(other.tlsPin) &&
            trustedEpochMs == other.trustedEpochMs &&
            revokedEpochMs == other.revokedEpochMs &&
            groupId == other.groupId &&
            addedVia == other.addedVia &&
            permissions == other.permissions &&
            lastSeenEpochMs == other.lastSeenEpochMs &&
            addresses == other.addresses
    }

    override fun hashCode(): Int {
        var result = deviceId.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + identityPublicKey.contentHashCode()
        result = 31 * result + tlsPin.contentHashCode()
        result = 31 * result + trustedEpochMs.hashCode()
        result = 31 * result + (revokedEpochMs?.hashCode() ?: 0)
        result = 31 * result + (groupId?.hashCode() ?: 0)
        result = 31 * result + addedVia.hashCode()
        result = 31 * result + permissions.hashCode()
        result = 31 * result + lastSeenEpochMs.hashCode()
        result = 31 * result + addresses.hashCode()
        return result
    }

    override fun toString(): String =
        "PeerRecord(${deviceId.value.take(6)}…, '$displayName', trusted=$trustedEpochMs, revoked=$revokedEpochMs)"
}

/** What a merge or a revocation did, so the caller can audit it rather than guess. */
sealed interface TrustOutcome {

    data class Applied(val record: PeerRecord) : TrustOutcome

    data class Unchanged(val record: PeerRecord) : TrustOutcome

    data class Refused(val reason: TrustRefusal) : TrustOutcome
}

/** Why a trusted-set write was refused. Each maps to a line in the audit log. */
enum class TrustRefusal {

    /** Same `device_id`, different identity key: impossible by construction, so a corrupt row. */
    KEY_CONFLICT,

    /** A tombstone newer than the arriving grant; the phone was removed and stays removed. */
    TOMBSTONED,

    /** An equal-or-older grant for a device already known: nothing to write. */
    STALE_GRANT,

    /** The record never existed, so there is nothing to revoke. */
    UNKNOWN_DEVICE,
}

/**
 * The trust set: the one answer to "do I trust this device" (`docs/03` section 6).
 *
 * Convergence is a merge, not a replacement. Every phone is authoritative about its own opinions
 * and about the peers it admitted, so a `PeerList` unions by `device_id`, the maximum
 * `trusted_epoch_ms` wins, and a tombstone beats any older grant however late it arrives. That
 * rule is the whole reason [TrustRevoked] carries a timestamp.
 *
 * The store keeps no database: [onChange] hands each written record to the caller, which is where
 * persistence belongs (`core:library` owns the schema). A pure in-memory set is also what makes
 * the merge rules testable without Android.
 */
class TrustStore(
    initial: List<PeerRecord> = emptyList(),
    private val onChange: (PeerRecord) -> Unit = {},
) {

    private val records = LinkedHashMap<String, PeerRecord>()
    private val events = ArrayList<TrustEvent>()

    init {
        initial.forEach { records[it.deviceId.value] = it }
    }

    val size: Int get() = records.size

    /** Every record, trusted or tombstoned, in insertion order. Tombstones are kept on purpose. */
    @Synchronized
    fun all(): List<PeerRecord> = records.values.toList()

    /** The trusted subset, which is what a `PeerList` carries and what the mesh dials. */
    @Synchronized
    fun trusted(): List<PeerRecord> = records.values.filter { it.isTrusted }

    @Synchronized
    fun get(deviceId: DeviceId): PeerRecord? = records[deviceId.value]

    @Synchronized
    fun isTrusted(deviceId: DeviceId): Boolean = records[deviceId.value]?.isTrusted == true

    /** The append-only audit trail this session produced. */
    @Synchronized
    fun audit(): List<TrustEvent> = events.toList()

    /**
     * Admits or updates a peer. Called by the admitting host after a pairing, and by every phone
     * that receives a [com.cinemesh.core.proto.EnvelopeBody.TrustGranted] or a `PeerList`.
     */
    @Synchronized
    fun merge(incoming: PeerRecord): TrustOutcome {
        val existing = records[incoming.deviceId.value]

        if (existing != null && !existing.identityPublicKey.contentEquals(incoming.identityPublicKey)) {
            record(TrustEvent.Kind.KEY_CONFLICT, incoming.deviceId, "identity key differs from the stored one")
            return TrustOutcome.Refused(TrustRefusal.KEY_CONFLICT)
        }

        val tombstone = existing?.revokedEpochMs ?: 0L
        if (tombstone > incoming.trustedEpochMs) {
            record(TrustEvent.Kind.REFUSED_GRANT, incoming.deviceId, "grant predates revocation at $tombstone")
            return TrustOutcome.Refused(TrustRefusal.TOMBSTONED)
        }

        if (existing != null && incoming.trustedEpochMs < existing.trustedEpochMs) {
            return TrustOutcome.Refused(TrustRefusal.STALE_GRANT)
        }

        // An equal epoch with an equal key is the common case after a reconnect: keep the newer
        // pin and name, which is what a certificate rotation and a rename both arrive as.
        val merged = incoming.copy(
            trustedEpochMs = maxOf(incoming.trustedEpochMs, existing?.trustedEpochMs ?: 0L),
            revokedEpochMs = null,
            lastSeenEpochMs = maxOf(incoming.lastSeenEpochMs, existing?.lastSeenEpochMs ?: 0L),
        )
        if (merged == existing) return TrustOutcome.Unchanged(merged)

        records[merged.deviceId.value] = merged
        if (existing != null && !existing.tlsPin.contentEquals(merged.tlsPin)) {
            record(TrustEvent.Kind.PIN_ROTATED, merged.deviceId, "certificate reissued, identity key unchanged")
        } else if (existing == null) {
            record(TrustEvent.Kind.GRANTED, merged.deviceId, "added via ${merged.addedVia}")
        }
        onChange(merged)
        return TrustOutcome.Applied(merged)
    }

    /**
     * Removes a peer. The row stays as a tombstone so a later grant cannot resurrect it, and a
     * reappearance can still be labelled "previously removed" rather than silently re-admitted.
     */
    @Synchronized
    fun revoke(deviceId: DeviceId, epochMs: Long, reason: String = ""): TrustOutcome {
        val existing = records[deviceId.value]
            ?: return TrustOutcome.Refused(TrustRefusal.UNKNOWN_DEVICE)
        val alreadyRevokedAt = existing.revokedEpochMs
        if (alreadyRevokedAt != null && alreadyRevokedAt >= epochMs) {
            return TrustOutcome.Unchanged(existing)
        }
        val tombstoned = existing.copy(revokedEpochMs = epochMs)
        records[deviceId.value] = tombstoned
        record(TrustEvent.Kind.REVOKED, deviceId, reason)
        onChange(tombstoned)
        return TrustOutcome.Applied(tombstoned)
    }

    /**
     * Records that a trusted peer answered, so the peer list can show "seen 2 minutes ago" without
     * another table. A tombstoned peer is never marked seen: it is not in the group any more.
     */
    @Synchronized
    fun noteSeen(deviceId: DeviceId, epochMs: Long, address: String? = null) {
        val existing = records[deviceId.value] ?: return
        if (!existing.isTrusted) return
        val addresses = if (address == null) {
            existing.addresses
        } else {
            (existing.addresses - address).let { listOf(address) + it }.take(MAX_ADDRESSES)
        }
        val updated = existing.copy(lastSeenEpochMs = maxOf(existing.lastSeenEpochMs, epochMs), addresses = addresses)
        if (updated == existing) return
        records[deviceId.value] = updated
        onChange(updated)
    }

    /** Forgets a record entirely: only used when the user resets this device. */
    @Synchronized
    fun forget(deviceId: DeviceId) {
        records.remove(deviceId.value)
    }

    private fun record(kind: TrustEvent.Kind, deviceId: DeviceId, detail: String) {
        events += TrustEvent(kind, deviceId, detail)
    }

    private companion object {
        /** `MAX_PEERS` bounds the set; a peer with more addresses than this is lying or multi-homed. */
        const val MAX_ADDRESSES = 4
    }
}

/** One line of the local audit trail. Never sent anywhere; it exists so a user can see why. */
data class TrustEvent(val kind: Kind, val deviceId: DeviceId, val detail: String) {

    enum class Kind { GRANTED, REVOKED, PIN_ROTATED, KEY_CONFLICT, REFUSED_GRANT }
}
