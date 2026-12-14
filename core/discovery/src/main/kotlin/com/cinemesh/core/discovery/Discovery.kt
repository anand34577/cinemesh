package com.cinemesh.core.discovery

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId

/**
 * What a discovered service advertises in its TXT record.
 *
 * None of this is trusted (`docs/03` section 1.3). It exists so an incompatible, already-connected
 * or foreign-group peer can be skipped without spending a resolve or a TLS handshake; identity and
 * the pin always come from the signed `Hello` transcript.
 *
 * Keys and their values are fixed by `docs/reference/identifiers-and-contract.md` section 10.4.
 * Values are short because the record is re-broadcast on every query, and ASCII-only because whether
 * a given Android release accepts non-ASCII TXT values differs by OEM.
 */
data class DiscoveryTxt(
    val deviceId: DeviceId,
    val displayName: String,
    val protoMin: Int = Cinemesh.PROTOCOL_MIN,
    val protoMax: Int = Cinemesh.PROTOCOL_MAX,
    val groupId: GroupId? = null,
    val version: Int = SCHEMA_VERSION,
) {

    /** The attribute map to register with `NsdServiceInfo`. */
    fun encode(): Map<String, String> = buildMap {
        put(KEY_VERSION, version.toString())
        put(KEY_DEVICE_ID, deviceId.value)
        put(KEY_DISPLAY_NAME, asciiName())
        put(KEY_PROTO_MIN, protoMin.toString())
        put(KEY_PROTO_MAX, protoMax.toString())
        // '-' is what a phone with no group advertises: an absent key and "no group" are different
        // questions, and only one of them can be answered by a record.
        put(KEY_GROUP_ID, groupId?.value ?: NO_GROUP)
    }

    /** True when this peer's protocol range has something in common with ours (`R7`). */
    fun overlapsOurProtocol(): Boolean = protoMin <= Cinemesh.PROTOCOL_MAX && protoMax >= Cinemesh.PROTOCOL_MIN

    /** Both ends need the same schema version; another value is ignored rather than guessed at. */
    fun isKnownSchema(): Boolean = version == SCHEMA_VERSION

    /**
     * A display name, truncated to fit one DNS-SD attribute. Truncation is by byte, on a character
     * boundary, because splitting a multi-byte character produces a name no phone can render.
     */
    private fun asciiName(): String {
        val ascii = displayName.map { if (it.code in 0x20..0x7E) it else '?' }.joinToString("")
        if (ascii.length <= MAX_NAME_BYTES) return ascii
        val builder = StringBuilder(MAX_NAME_BYTES)
        for (character in ascii) {
            if (builder.length >= MAX_NAME_BYTES) break
            builder.append(character)
        }
        return builder.toString()
    }

    companion object {
        const val SCHEMA_VERSION = 1

        const val KEY_VERSION = "v"
        const val KEY_DEVICE_ID = "id"
        const val KEY_DISPLAY_NAME = "nm"
        const val KEY_PROTO_MIN = "pmin"
        const val KEY_PROTO_MAX = "pmax"
        const val KEY_GROUP_ID = "g"

        /** A TXT value is one length-prefixed string, so 24 bytes leaves room in a 255-byte record. */
        const val MAX_NAME_BYTES = 24

        /** Sentinel for "this phone is not in a group". */
        const val NO_GROUP = "-"

        /** The service instance name: `cinemesh-<deviceId>`, unique even when two phones share a name. */
        fun instanceName(deviceId: DeviceId): String = "cinemesh-${deviceId.value}"

        /**
         * Reads the attributes. Missing mandatory keys, or an id of the wrong length, mean the
         * result is not a CineMesh peer — a stranger's printer advertises something too.
         */
        fun decode(attributes: Map<String, String>): DiscoveryTxt? {
            val version = attributes[KEY_VERSION]?.toIntOrNull() ?: return null
            if (version != SCHEMA_VERSION) return null
            val deviceText = attributes[KEY_DEVICE_ID] ?: return null
            if (deviceText.length != DeviceId.LENGTH) return null
            val deviceId = try {
                DeviceId.parse(deviceText)
            } catch (malformed: IllegalArgumentException) {
                return null
            }
            val protoMin = attributes[KEY_PROTO_MIN]?.toIntOrNull() ?: Cinemesh.PROTOCOL_MIN
            val protoMax = attributes[KEY_PROTO_MAX]?.toIntOrNull() ?: Cinemesh.PROTOCOL_MAX
            val groupText = attributes[KEY_GROUP_ID]
            val groupId = if (groupText == null || groupText == NO_GROUP || groupText.length != GroupId.LENGTH) {
                null
            } else {
                try {
                    GroupId.parse(groupText)
                } catch (malformed: IllegalArgumentException) {
                    null
                }
            }
            return DiscoveryTxt(
                deviceId = deviceId,
                displayName = attributes[KEY_DISPLAY_NAME].orEmpty(),
                protoMin = protoMin,
                protoMax = protoMax,
                groupId = groupId,
                version = version,
            )
        }
    }
}

/** One resolved service: what went in, and the addresses that came out. */
data class DiscoveryCandidate(
    val txt: DiscoveryTxt,
    val address: String,
    val port: Int = Cinemesh.CONTROL_PORT,
    /** True when this result came from the instance the host registered for itself. */
    val isOurInstance: Boolean = false,
)

/** Why a discovered result is not shown to the user. */
enum class SkipReason {

    /** Our own advertisement; nothing to say about it. */
    SELF,

    /** A different TXT schema; the peer is a newer or older build. */
    UNKNOWN_SCHEMA,

    /** Some other port is not CineMesh, whatever the service type says. */
    WRONG_PORT,

    /** No protocol in common (`R7`): skipping it costs nothing, dialing it costs a handshake. */
    NO_PROTOCOL_OVERLAP,
}

/** The verdict on one result, before any resolve, probe or dial is spent on it. */
sealed interface CandidateVerdict {

    data class Accept(val candidate: DiscoveryCandidate) : CandidateVerdict

    data class Skip(val reason: SkipReason) : CandidateVerdict
}

/**
 * Filters raw results (`docs/03` section 1.2). Every test here is cheap and local, and each one
 * exists because the step it saves is not: a resolve, a TLS handshake, or a row the user has to
 * ask about.
 */
object CandidateFilter {

    fun judge(candidate: DiscoveryCandidate, selfDeviceId: DeviceId): CandidateVerdict = when {
        candidate.txt.deviceId == selfDeviceId || candidate.isOurInstance ->
            CandidateVerdict.Skip(SkipReason.SELF)

        !candidate.txt.isKnownSchema() -> CandidateVerdict.Skip(SkipReason.UNKNOWN_SCHEMA)
        candidate.port != Cinemesh.CONTROL_PORT -> CandidateVerdict.Skip(SkipReason.WRONG_PORT)
        !candidate.txt.overlapsOurProtocol() -> CandidateVerdict.Skip(SkipReason.NO_PROTOCOL_OVERLAP)
        else -> CandidateVerdict.Accept(candidate)
    }

    /**
     * Splits results into our group, another group, and our own. Another group is listed by name
     * and never auto-joined, probed more than once, or sent a `Hello` (`docs/03` section 3).
     */
    fun partition(
        candidates: List<DiscoveryCandidate>,
        selfDeviceId: DeviceId,
        ownGroupId: GroupId?,
    ): Partitioned {
        val accepted = candidates.mapNotNull { candidate ->
            (judge(candidate, selfDeviceId) as? CandidateVerdict.Accept)?.candidate
        }
        val own = accepted.filter { ownGroupId != null && it.txt.groupId == ownGroupId }
        val others = accepted.filter { ownGroupId == null || it.txt.groupId != ownGroupId }
        return Partitioned(ownGroup = own, otherGroups = others)
    }
}

/** Our group, and the other groups sharing the link. */
data class Partitioned(
    val ownGroup: List<DiscoveryCandidate>,
    val otherGroups: List<DiscoveryCandidate>,
) {
    /** Distinct foreign groups by name, which is all the UI shows of them. */
    val otherGroupNames: List<String>
        get() = otherGroups.mapNotNull { candidate -> candidate.txt.groupId?.value }.distinct()
}

/**
 * The probe rate limit: one probe per `(deviceId, address)` per [Cinemesh.PROBE_MIN_INTERVAL_MS].
 *
 * Without it a flapping advertisement becomes a probe storm on a 2.4 GHz channel that is already
 * the bottleneck. With it a user sees at most one extra round trip's worth of latency.
 */
class ProbeThrottle(
    private val minIntervalMs: Long = Cinemesh.PROBE_MIN_INTERVAL_MS,
    private val refreshMs: Long = Cinemesh.PROBE_REFRESH_MS,
) {

    private data class Key(val deviceId: String, val address: String)

    private val lastProbeAt = HashMap<Key, Long>()

    /** Whether a probe may start now. [dueForRefresh] distinguishes a first probe from a re-probe. */
    fun mayProbe(deviceId: DeviceId, address: String, nowMs: Long): Boolean {
        val key = Key(deviceId.value, address)
        val last = lastProbeAt[key] ?: return true
        return nowMs - last >= minIntervalMs
    }

    /** True when a peer that answered long ago should be re-probed because it has gone quiet. */
    fun isRefreshDue(deviceId: DeviceId, address: String, nowMs: Long): Boolean {
        val last = lastProbeAt[Key(deviceId.value, address)] ?: return true
        return nowMs - last >= refreshMs
    }

    fun record(deviceId: DeviceId, address: String, nowMs: Long) {
        lastProbeAt[Key(deviceId.value, address)] = nowMs
    }

    fun forget(deviceId: DeviceId, address: String) {
        lastProbeAt.remove(Key(deviceId.value, address))
    }

    fun clear() = lastProbeAt.clear()
}

/** The presence vocabulary of contract section 8, shared by both ends of every link. */
enum class PeerLink {

    /** A filtered result exists; nothing has been proved about it yet. */
    DISCOVERED,

    /** A probe or a dial is in flight. */
    CONNECTING,

    /** A pin was verified by a probe, or a signed `Hello` completed. */
    READY,

    /** Heartbeats are late, or media is failing; the link works but not well. */
    DEGRADED,

    /** The socket closed, the timeout passed, or the network changed. */
    LOST,

    /** An identity that is not in the trust set, or a pin that did not match. */
    UNTRUSTED,
}

/** What is known about one peer right now. [address] is a hint, never an identity. */
data class PeerPresence(
    val deviceId: DeviceId,
    val link: PeerLink,
    val address: String? = null,
    val displayName: String = "",
    val lastSeenMs: Long = 0L,
    val consecutiveFailures: Int = 0,
)

/**
 * The presence model of `docs/03` section 1.5, as a state machine over events.
 *
 * The rule that matters: a discovery loss is not authoritative and a `Ready` claim is not durable.
 * Presence comes from probes and heartbeats, so a phone that walks out of range decays to [LOST]
 * on a timeout rather than on a goodbye several mDNS stacks never deliver.
 */
class PresenceTracker(
    private val timeoutMs: Long = Cinemesh.PEER_TIMEOUT_MS,
    private val refreshMs: Long = Cinemesh.PROBE_REFRESH_MS,
) {

    private val peers = LinkedHashMap<String, PeerPresence>()

    fun all(): List<PeerPresence> = peers.values.toList()

    fun get(deviceId: DeviceId): PeerPresence? = peers[deviceId.value]

    /** A filtered service result appeared: show the row at once, then start proving it. */
    @Synchronized
    fun onFound(deviceId: DeviceId, address: String, displayName: String, nowMs: Long) {
        val existing = peers[deviceId.value]
        if (existing == null || existing.link == PeerLink.LOST) {
            peers[deviceId.value] = PeerPresence(
                deviceId = deviceId,
                link = PeerLink.DISCOVERED,
                address = address,
                displayName = displayName,
                lastSeenMs = nowMs,
            )
        } else {
            peers[deviceId.value] = existing.copy(address = address, displayName = displayName)
        }
    }

    @Synchronized
    fun onConnecting(deviceId: DeviceId, nowMs: Long) {
        val existing = peers[deviceId.value] ?: return
        peers[deviceId.value] = existing.copy(link = PeerLink.CONNECTING, lastSeenMs = nowMs)
    }

    /** A probe verified the pin, or a signed `Hello` completed. */
    @Synchronized
    fun onReady(deviceId: DeviceId, nowMs: Long, address: String? = null) {
        val existing = peers[deviceId.value] ?: again(deviceId)
        peers[deviceId.value] = existing.copy(
            link = PeerLink.READY,
            address = address ?: existing.address,
            lastSeenMs = nowMs,
            consecutiveFailures = 0,
        )
    }

    /**
     * Something answered but is not the peer we trust: a pin mismatch or an unknown identity. The
     * row stays visible as [PeerLink.UNTRUSTED] so the user can pair rather than wonder.
     */
    @Synchronized
    fun onUntrusted(deviceId: DeviceId, nowMs: Long, address: String? = null) {
        val existing = peers[deviceId.value] ?: again(deviceId)
        peers[deviceId.value] = existing.copy(
            link = PeerLink.UNTRUSTED,
            address = address ?: existing.address,
            lastSeenMs = nowMs,
        )
    }

    @Synchronized
    fun onProbeFailed(deviceId: DeviceId, nowMs: Long) {
        val existing = peers[deviceId.value] ?: return
        val failures = existing.consecutiveFailures + 1
        peers[deviceId.value] = existing.copy(
            link = if (failures >= FAILURES_BEFORE_LOST) PeerLink.LOST else PeerLink.DISCOVERED,
            consecutiveFailures = failures,
            lastSeenMs = nowMs,
        )
    }

    /** A `Ping` arrived, which is the only liveness signal that survives a quiet mDNS stack. */
    @Synchronized
    fun onHeartbeat(deviceId: DeviceId, nowMs: Long) {
        val existing = peers[deviceId.value] ?: return
        if (existing.link != PeerLink.READY && existing.link != PeerLink.DEGRADED) return
        peers[deviceId.value] = existing.copy(link = PeerLink.READY, lastSeenMs = nowMs, consecutiveFailures = 0)
    }

    /** Heartbeats are late: the link works but the room should expect jitter. */
    @Synchronized
    fun onHeartbeatLate(deviceId: DeviceId) {
        val existing = peers[deviceId.value] ?: return
        if (existing.link == PeerLink.READY) {
            peers[deviceId.value] = existing.copy(link = PeerLink.DEGRADED)
        }
    }

    @Synchronized
    fun onLost(deviceId: DeviceId, nowMs: Long) {
        val existing = peers[deviceId.value] ?: return
        peers[deviceId.value] = existing.copy(link = PeerLink.LOST, lastSeenMs = nowMs)
    }

    /** A network change drops every resolved address; cached ones stay as unverified hints. */
    @Synchronized
    fun onNetworkChanged(nowMs: Long) {
        peers.replaceAll { _, peer ->
            if (peer.link == PeerLink.READY || peer.link == PeerLink.DEGRADED || peer.link == PeerLink.CONNECTING) {
                peer.copy(link = PeerLink.DISCOVERED, lastSeenMs = nowMs, consecutiveFailures = 0)
            } else {
                peer
            }
        }
    }

    /** Ages out peers nobody has heard from. Returns the ones that moved to [PeerLink.LOST]. */
    @Synchronized
    fun sweep(nowMs: Long): List<PeerPresence> {
        val lost = mutableListOf<PeerPresence>()
        peers.replaceAll { _, peer ->
            val silentFor = nowMs - peer.lastSeenMs
            val expired = when (peer.link) {
                PeerLink.READY, PeerLink.DEGRADED -> silentFor >= timeoutMs
                PeerLink.CONNECTING -> silentFor >= Cinemesh.PROBE_TIMEOUT_MS
                PeerLink.DISCOVERED -> silentFor >= refreshMs
                else -> false
            }
            if (expired) {
                val next = peer.copy(link = PeerLink.LOST)
                lost += next
                next
            } else {
                peer
            }
        }
        return lost
    }

    @Synchronized
    fun clear() = peers.clear()

    private fun again(deviceId: DeviceId) =
        PeerPresence(deviceId = deviceId, link = PeerLink.READY)

    private companion object {
        /** Two failed probes in a row is a departure rather than a blip. */
        const val FAILURES_BEFORE_LOST = 2
    }
}
