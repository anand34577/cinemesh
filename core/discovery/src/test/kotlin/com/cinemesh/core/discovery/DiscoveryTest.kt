package com.cinemesh.core.discovery

import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.NoticeCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Discovery is the first thing a user sees and the first thing that can lie: a result is a claim,
 * and every test here is about not believing it.
 */
class DiscoveryTxtTest {

    private val deviceId = DeviceId.of(ByteArray(16) { 0x31 })
    private val groupId = GroupId.of(ByteArray(8) { 0x44 })

    private fun txt(displayName: String = "Priya's Pixel") = DiscoveryTxt(
        deviceId = deviceId,
        displayName = displayName,
        groupId = groupId,
    )

    @Test
    fun `the record round-trips through the documented keys`() {
        val encoded = txt().encode()
        assertEquals(setOf("v", "id", "nm", "pmin", "pmax", "g"), encoded.keys)
        assertEquals("1", encoded["v"])
        assertEquals(deviceId.value, encoded["id"])
        assertEquals(groupId.value, encoded["g"])
        assertEquals(txt(), DiscoveryTxt.decode(encoded))
    }

    @Test
    fun `a phone with no group advertises the sentinel rather than omitting the key`() {
        val encoded = txt().copy(groupId = null).encode()
        assertEquals(DiscoveryTxt.NO_GROUP, encoded["g"])
        assertNull(DiscoveryTxt.decode(encoded)!!.groupId)
    }

    @Test
    fun `another schema version is ignored rather than guessed at`() {
        val encoded = txt().encode().toMutableMap().apply { put("v", "2") }
        assertNull(DiscoveryTxt.decode(encoded))
    }

    @Test
    fun `an id of the wrong length is not a CineMesh peer`() {
        val encoded = txt().encode().toMutableMap().apply { put("id", "short") }
        assertNull(DiscoveryTxt.decode(encoded))
    }

    @Test
    fun `a missing mandatory key is refused`() {
        val encoded = txt().encode().toMutableMap().apply { remove("pmin") }
        // pmin has a documented default, so the record still decodes; the id does not.
        assertTrue(DiscoveryTxt.decode(encoded)!!.protoMin == Cinemesh.PROTOCOL_MIN)
        assertNull(DiscoveryTxt.decode(encoded.apply { remove("id") }))
    }

    @Test
    fun `a non-ASCII display name becomes question marks and never exceeds the attribute budget`() {
        val encoded = txt("Priya's Pixel · 日本語 · living room television").encode()
        val name = encoded["nm"]!!
        assertTrue(name.length <= DiscoveryTxt.MAX_NAME_BYTES, "name was ${name.length} bytes")
        assertTrue(name.all { it.code in 0x20..0x7E }, "name carried a non-ASCII character: $name")
    }

    @Test
    fun `the instance name is built from the id so two phones with one name stay distinct`() {
        assertEquals("cinemesh-${deviceId.value}", DiscoveryTxt.instanceName(deviceId))
        val other = DeviceId.of(ByteArray(16) { 0x32 })
        assertTrue(DiscoveryTxt.instanceName(deviceId) != DiscoveryTxt.instanceName(other))
    }

    @Test
    fun `protocol overlap is the contract's range test`() {
        assertTrue(txt().overlapsOurProtocol())
        assertTrue(!txt().copy(protoMin = 7, protoMax = 9).overlapsOurProtocol())
    }

    @Test
    fun `our own result is dropped before any resolve is spent on it`() {
        val verdict = CandidateFilter.judge(
            DiscoveryCandidate(txt = txt(), address = "192.168.1.10:47800"),
            selfDeviceId = deviceId,
        )
        assertEquals(CandidateVerdict.Skip(SkipReason.SELF), verdict)
    }

    @Test
    fun `a stranger on another port is dropped`() {
        val other = DeviceId.of(ByteArray(16) { 0x77 })
        val verdict = CandidateFilter.judge(
            DiscoveryCandidate(txt = txt().copy(deviceId = other), address = "192.168.1.10:80", port = 80),
            selfDeviceId = deviceId,
        )
        assertEquals(CandidateVerdict.Skip(SkipReason.WRONG_PORT), verdict)
    }

    @Test
    fun `a peer with no protocol in common is dropped without a handshake`() {
        val other = DeviceId.of(ByteArray(16) { 0x78 })
        val verdict = CandidateFilter.judge(
            DiscoveryCandidate(
                txt = txt().copy(deviceId = other, protoMin = 5, protoMax = 6),
                address = "192.168.1.11:47800",
            ),
            selfDeviceId = deviceId,
        )
        assertEquals(CandidateVerdict.Skip(SkipReason.NO_PROTOCOL_OVERLAP), verdict)
    }

    @Test
    fun `our group and another group are separated, and the other group is only named`() {
        val mine = DeviceId.of(ByteArray(16) { 0x51.toByte() })
        val theirs = DeviceId.of(ByteArray(16) { 0x52.toByte() })
        val foreignGroup = GroupId.of(ByteArray(8) { 0x99.toByte() })
        val partitioned = CandidateFilter.partition(
            candidates = listOf(
                DiscoveryCandidate(txt().copy(deviceId = mine), "192.168.1.20:47800"),
                DiscoveryCandidate(txt().copy(deviceId = theirs, groupId = foreignGroup), "192.168.1.21:47800"),
            ),
            selfDeviceId = deviceId,
            ownGroupId = groupId,
        )
        assertEquals(listOf(mine), partitioned.ownGroup.map { it.txt.deviceId })
        assertEquals(listOf(theirs), partitioned.otherGroups.map { it.txt.deviceId })
        assertEquals(listOf(foreignGroup.value), partitioned.otherGroupNames)
    }
}

/** The probe budget: a flapping advertisement must not become a storm on a 2.4 GHz channel. */
class ProbeThrottleTest {

    private val deviceId = DeviceId.of(ByteArray(16) { 0x61 })
    private val address = "192.168.1.44:47800"

    @Test
    fun `the first probe is always allowed`() {
        assertTrue(ProbeThrottle().mayProbe(deviceId, address, nowMs = 1_000L))
    }

    @Test
    fun `twenty probes in a second reach the wire once`() {
        val throttle = ProbeThrottle()
        var allowed = 0
        for (index in 0 until 20) {
            if (throttle.mayProbe(deviceId, address, 1_000L + index)) {
                allowed++
                throttle.record(deviceId, address, 1_000L + index)
            }
        }
        assertEquals(1, allowed)
    }

    @Test
    fun `the interval is per device and address`() {
        val throttle = ProbeThrottle()
        throttle.record(deviceId, address, 1_000L)
        assertTrue(!throttle.mayProbe(deviceId, address, 1_500L))
        assertTrue(throttle.mayProbe(deviceId, "192.168.1.45:47800", 1_500L))
        assertTrue(throttle.mayProbe(DeviceId.of(ByteArray(16) { 0x62 }), address, 1_500L))
    }

    @Test
    fun `a silent peer becomes due for a refresh, and forgetting resets the budget`() {
        val throttle = ProbeThrottle()
        throttle.record(deviceId, address, 0L)
        assertTrue(!throttle.isRefreshDue(deviceId, address, Cinemesh.PROBE_REFRESH_MS - 1))
        assertTrue(throttle.isRefreshDue(deviceId, address, Cinemesh.PROBE_REFRESH_MS))
        throttle.forget(deviceId, address)
        assertTrue(throttle.mayProbe(deviceId, address, 0L))
    }
}

/** Presence is the vocabulary of contract section 8; the transitions are what the user sees. */
class PresenceTrackerTest {

    private val peer = DeviceId.of(ByteArray(16) { 0x71 })

    @Test
    fun `a found service shows a row immediately at Discovered`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        assertEquals(PeerLink.DISCOVERED, tracker.get(peer)!!.link)
    }

    @Test
    fun `a verified pin, or a signed hello, makes it Ready`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onConnecting(peer, nowMs = 1L)
        tracker.onReady(peer, nowMs = 2L)
        assertEquals(PeerLink.READY, tracker.get(peer)!!.link)
        assertEquals(0, tracker.get(peer)!!.consecutiveFailures)
    }

    @Test
    fun `an untrusted identity is a row, not a silent drop`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onUntrusted(peer, nowMs = 5L)
        assertEquals(PeerLink.UNTRUSTED, tracker.get(peer)!!.link)
    }

    @Test
    fun `two failed probes make a peer Lost, one does not`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onProbeFailed(peer, nowMs = 1L)
        assertEquals(PeerLink.DISCOVERED, tracker.get(peer)!!.link)
        tracker.onProbeFailed(peer, nowMs = 2L)
        assertEquals(PeerLink.LOST, tracker.get(peer)!!.link)
    }

    @Test
    fun `a peer that stops answering heartbeats decays on a timeout, not on a goodbye`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onReady(peer, nowMs = 0L)
        assertEquals(0, tracker.sweep(Cinemesh.PEER_TIMEOUT_MS - 1).size)
        val lost = tracker.sweep(Cinemesh.PEER_TIMEOUT_MS)
        assertEquals(1, lost.size)
        assertEquals(PeerLink.LOST, tracker.get(peer)!!.link)
    }

    @Test
    fun `a late heartbeat is Degraded and a fresh one is Ready again`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onReady(peer, nowMs = 0L)
        tracker.onHeartbeatLate(peer)
        assertEquals(PeerLink.DEGRADED, tracker.get(peer)!!.link)
        tracker.onHeartbeat(peer, nowMs = 100L)
        assertEquals(PeerLink.READY, tracker.get(peer)!!.link)
    }

    @Test
    fun `a network change demotes every live link but keeps the rows`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onReady(peer, nowMs = 0L)
        tracker.onNetworkChanged(nowMs = 50L)
        assertEquals(PeerLink.DISCOVERED, tracker.get(peer)!!.link)
        assertEquals(1, tracker.all().size)
    }

    @Test
    fun `a heartbeat cannot revive a peer that is Lost`() {
        val tracker = PresenceTracker()
        tracker.onFound(peer, "192.168.1.44:47800", "P4", nowMs = 0L)
        tracker.onProbeFailed(peer, 1L)
        tracker.onProbeFailed(peer, 2L)
        tracker.onHeartbeat(peer, nowMs = 3L)
        assertEquals(PeerLink.LOST, tracker.get(peer)!!.link)
    }
}

/** AP isolation has no API, so it is inferred from four signals and then said out loud. */
class IsolationDiagnosisTest {

    @Test
    fun `a denied local network grant is its own diagnosis with a settings hint`() {
        val diagnosis = IsolationDiagnosis.of(DiscoverySignals(wifiUp = true, localNetworkDenied = true))
        assertEquals(IsolationDiagnosis.LocalNetworkDenied, diagnosis)
        assertEquals(NoticeCode.PERMISSION_NEEDED_LOCAL_NETWORK, diagnosis.notice)
        assertEquals(ActionHint.OPEN_SETTINGS, diagnosis.hint)
    }

    @Test
    fun `no wifi is a network failure, not isolation`() {
        val diagnosis = IsolationDiagnosis.of(DiscoverySignals(wifiUp = false))
        assertEquals(IsolationDiagnosis.NetworkDown, diagnosis)
        assertEquals(NoticeCode.NETWORK_LOST, diagnosis.notice)
    }

    @Test
    fun `peers visible is healthy whatever else is true`() {
        assertEquals(
            IsolationDiagnosis.Healthy,
            IsolationDiagnosis.of(DiscoverySignals(peersFound = 3, secondsBrowsing = 1L)),
        )
    }

    @Test
    fun `a young browse with nothing found is undetermined, not a diagnosis`() {
        val diagnosis = IsolationDiagnosis.of(DiscoverySignals(secondsBrowsing = 3L))
        assertEquals(IsolationDiagnosis.Undetermined, diagnosis)
        assertEquals(NoticeCode.NONE, diagnosis.notice)
        assertEquals(ActionHint.NONE, diagnosis.hint)
    }

    @Test
    fun `our own instance missing after the silence window means multicast is blocked`() {
        val diagnosis = IsolationDiagnosis.of(
            DiscoverySignals(
                ownInstanceSeen = false,
                secondsBrowsing = DiscoverySignals.SILENCE_BEFORE_DIAGNOSIS_S,
            ),
        )
        assertEquals(IsolationDiagnosis.MulticastBlocked, diagnosis)
        assertEquals(NoticeCode.ROUTER_ISOLATION, diagnosis.notice)
        assertEquals(ActionHint.OPEN_DEVICES, diagnosis.hint)
    }

    @Test
    fun `our instance visible and nothing else is the isolation signature`() {
        val diagnosis = IsolationDiagnosis.of(
            DiscoverySignals(
                ownInstanceSeen = true,
                secondsBrowsing = DiscoverySignals.SILENCE_BEFORE_DIAGNOSIS_S,
            ),
        )
        assertEquals(IsolationDiagnosis.RouterIsolation, diagnosis)
        assertTrue(diagnosis.sentence.contains("hotspot"))
    }

    @Test
    fun `a refused typed address means the phone is reachable with no group`() {
        val diagnosis = IsolationDiagnosis.of(
            DiscoverySignals(secondsBrowsing = 1L, typedAddressOutcome = TypedOutcome.REFUSED),
        )
        assertEquals(IsolationDiagnosis.HostReachableNoGroup, diagnosis)
        assertEquals(NoticeCode.NONE, diagnosis.notice)
        assertTrue(diagnosis.sentence.contains("has not started"))
    }

    @Test
    fun `a timed-out typed address is the isolation signature`() {
        val diagnosis = IsolationDiagnosis.of(
            DiscoverySignals(secondsBrowsing = 1L, typedAddressOutcome = TypedOutcome.TIMED_OUT),
        )
        assertEquals(IsolationDiagnosis.HostUnreachable, diagnosis)
        assertEquals(ActionHint.OPEN_DEVICES, diagnosis.hint)
    }

    @Test
    fun `every diagnosis that shows a notice also shows a next step`() {
        val all = listOf(
            DiscoverySignals(),
            DiscoverySignals(wifiUp = false),
            DiscoverySignals(localNetworkDenied = true),
            DiscoverySignals(secondsBrowsing = 20L, ownInstanceSeen = true),
            DiscoverySignals(secondsBrowsing = 20L),
            DiscoverySignals(typedAddressOutcome = TypedOutcome.TIMED_OUT),
        ).map { IsolationDiagnosis.of(it) }
        all.filter { it.notice != NoticeCode.NONE }.forEach { diagnosis ->
            assertTrue(diagnosis.hint != ActionHint.NONE, "$diagnosis has a notice and no next step")
            assertTrue(diagnosis.sentence.isNotEmpty(), "$diagnosis has a notice and no sentence")
        }
    }
}

/** A typed address is the fallback that always works by hand and never establishes trust. */
class ManualAddressTest {

    @Test
    fun `a dotted quad with the control port is accepted`() {
        val parsed = ManualAddress.parse(" 192.168.1.44:47800 ") as ManualAddress.Parsed.Ok
        assertEquals("192.168.1.44", parsed.host)
        assertEquals(Cinemesh.CONTROL_PORT, parsed.port)
    }

    @Test
    fun `a bracketed IPv6 address with a zone is accepted`() {
        val parsed = ManualAddress.parse("[fe80::1c2b%wlan0]:47800") as ManualAddress.Parsed.Ok
        assertEquals("fe80::1c2b%wlan0", parsed.host)
    }

    @Test
    fun `another port is refused with an explanation rather than a timeout`() {
        val parsed = ManualAddress.parse("192.168.1.44:8080") as ManualAddress.Parsed.Rejected
        assertTrue(parsed.reason.contains("47800"))
    }

    @Test
    fun `loopback is refused because it is this phone`() {
        val parsed = ManualAddress.parse("127.0.0.1:47800") as ManualAddress.Parsed.Rejected
        assertTrue(parsed.reason.contains("this phone"))
    }

    @Test
    fun `a link-local address without a zone is refused`() {
        assertTrue(ManualAddress.parse("[fe80::1c2b]:47800") is ManualAddress.Parsed.Rejected)
    }

    @Test
    fun `a missing port is refused before any socket is opened`() {
        assertTrue(ManualAddress.parse("192.168.1.44") is ManualAddress.Parsed.Rejected)
        assertTrue(ManualAddress.parse("") is ManualAddress.Parsed.Rejected)
    }

    @Test
    fun `formatting brackets the v6 form and leaves the v4 form alone`() {
        assertEquals("192.168.1.44:47800", ManualAddress.format("192.168.1.44"))
        assertEquals("[fe80::1c2b%wlan0]:47800", ManualAddress.format("fe80::1c2b%wlan0"))
    }

    @Test
    fun `the join card takes a bare address, which is what a person actually types`() {
        val parsed = ManualAddress.forJoin(" 192.168.10.104 ") as ManualAddress.Parsed.Ok
        assertEquals("192.168.10.104", parsed.host)
        assertEquals(Cinemesh.PAIRING_PORT, parsed.port)
    }

    @Test
    fun `either port the app listens on is accepted on the join card`() {
        assertEquals(
            "192.168.10.104",
            (ManualAddress.forJoin("192.168.10.104:47802") as ManualAddress.Parsed.Ok).host,
        )
        assertEquals(
            "192.168.10.104",
            (ManualAddress.forJoin("192.168.10.104:47800") as ManualAddress.Parsed.Ok).host,
        )
    }

    @Test
    fun `a port neither leg listens on is refused with both ports named`() {
        val parsed = ManualAddress.forJoin("192.168.10.104:8080") as ManualAddress.Parsed.Rejected
        assertTrue(parsed.reason.contains("47800"))
        assertTrue(parsed.reason.contains("47802"))
    }

    @Test
    fun `the join card refuses this phone and a link-local address without a zone`() {
        assertTrue(ManualAddress.forJoin("127.0.0.1") is ManualAddress.Parsed.Rejected)
        assertTrue(ManualAddress.forJoin("fe80::1c2b") is ManualAddress.Parsed.Rejected)
        assertTrue(ManualAddress.forJoin("") is ManualAddress.Parsed.Rejected)
        assertEquals(
            "fe80::1c2b%wlan0",
            (ManualAddress.forJoin("[fe80::1c2b%wlan0]") as ManualAddress.Parsed.Ok).host,
        )
    }
}
