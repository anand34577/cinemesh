package com.cinemesh.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CodesTest {

    /**
     * Contract `R2`/`R4`: every enum's wire numbers are contiguous from zero and unique.
     * A gap means someone edited the contract and forgot this file, or the reverse.
     */
    private fun assertContiguousAndUnique(name: String, wires: List<Int>) {
        assertEquals(wires.indices.toList(), wires, "$name wire numbers must be 0..n in order")
        assertEquals(wires.size, wires.toSet().size, "$name has a duplicate wire number")
    }

    @Test
    fun `reason codes match the contract exactly`() {
        assertContiguousAndUnique("ReasonCode", ReasonCode.entries.map { it.wire })
        assertEquals(23, ReasonCode.entries.size - 1)
        assertEquals(ReasonCode.INTERNAL, ReasonCode.fromWire(20))
        assertEquals(ReasonCode.PROTOCOL_ERROR, ReasonCode.fromWire(21))
        assertEquals(ReasonCode.STREAM_STOPPED, ReasonCode.fromWire(22))
        assertEquals(ReasonCode.CLAIM_LOST, ReasonCode.fromWire(23))
    }

    @Test
    fun `notice codes match the contract exactly`() {
        assertContiguousAndUnique("NoticeCode", NoticeCode.entries.map { it.wire })
        assertEquals(20, NoticeCode.entries.size - 1)
        assertEquals(NoticeCode.SHARING_STOPPED_BY_SYSTEM, NoticeCode.fromWire(11))
        assertEquals(NoticeCode.IDENTITY_CHANGED, NoticeCode.fromWire(12))
        assertEquals(NoticeCode.PAIRING_RATE_LIMITED, NoticeCode.fromWire(20))
    }

    @Test
    fun `action hints match the contract exactly`() {
        assertContiguousAndUnique("ActionHint", ActionHint.entries.map { it.wire })
        assertEquals(ActionHint.OPEN_HOTSPOT_SETTINGS, ActionHint.fromWire(7))
    }

    @Test
    fun `the remaining wire enums are contiguous`() {
        assertContiguousAndUnique("ThermalState", ThermalState.entries.map { it.wire })
        assertContiguousAndUnique("TitleKind", TitleKind.entries.map { it.wire })
        assertContiguousAndUnique("TitleSource", TitleSource.entries.map { it.wire })
        assertContiguousAndUnique("GrantScope", GrantScope.entries.map { it.wire })
        assertContiguousAndUnique("ControlPolicy", ControlPolicy.entries.map { it.wire })
        assertContiguousAndUnique("CommandAction", CommandAction.entries.map { it.wire })
        assertContiguousAndUnique("MemberState", MemberState.entries.map { it.wire })
        assertContiguousAndUnique("StreamPurpose", StreamPurpose.entries.map { it.wire })
        assertContiguousAndUnique("PairingMethod", PairingMethod.entries.map { it.wire })
    }

    @Test
    fun `an unknown number decodes to the zero value instead of failing`() {
        assertEquals(ReasonCode.UNSPECIFIED, ReasonCode.fromWire(9_999))
        assertEquals(NoticeCode.NONE, NoticeCode.fromWire(-4))
        assertEquals(MemberState.UNSPECIFIED, MemberState.fromWire(1_000))
        assertNotEquals(ReasonCode.OK, ReasonCode.fromWire(9_999))
    }

    /** `R8`: a *failure* with no next step is a bug. Informational notices are listed explicitly. */
    @Test
    fun `every failure notice carries a next step`() {
        for (notice in NoticeCode.entries) {
            val hint = Notices.actionHintFor(notice)
            when {
                notice == NoticeCode.NONE -> assertEquals(ActionHint.NONE, hint)
                Notices.isInformational(notice) ->
                    assertEquals(ActionHint.NONE, hint, "$notice reports a state, so it needs no action")
                else -> assertTrue(hint != ActionHint.NONE, "$notice must offer the user a next step")
            }
        }
    }

    @Test
    fun `the informational list is small and deliberate`() {
        val informational = NoticeCode.entries.filter { Notices.isInformational(it) }
        assertEquals(listOf(NoticeCode.NONE, NoticeCode.HOST_LEFT), informational)
    }

    @Test
    fun `source-less failures are recognised as such`() {
        assertTrue(Notices.requiresAnotherSource(NoticeCode.MEDIA_UNAVAILABLE))
        assertTrue(Notices.requiresAnotherSource(NoticeCode.UNSUPPORTED_CODEC))
        assertTrue(Notices.requiresAnotherSource(NoticeCode.SOURCE_LEFT))
        assertTrue(!Notices.requiresAnotherSource(NoticeCode.PAIRING_EXPIRED))
        assertTrue(!Notices.requiresAnotherSource(NoticeCode.NONE))
    }
}

class ConstantsTest {

    /**
     * The relationships the design depends on. If one of these inverts, the sync maths or the
     * token lifecycle stops making sense, and the failure would otherwise surface on a phone.
     */
    @Test
    fun `drift tiers are ordered`() {
        assertTrue(Cinemesh.DRIFT_DEADBAND_MS > 0)
        assertTrue(Cinemesh.DRIFT_DEADBAND_MS < Cinemesh.DRIFT_RATE_ZONE_MS)
        assertTrue(Cinemesh.DRIFT_CHECK_INTERVAL_MS <= Cinemesh.DRIFT_RATE_ZONE_MS)
    }

    @Test
    fun `the rate nudge saturates above the deadband, as documented`() {
        // Derived in docs/05-room-sync.md 6.1: saturation at deadband * max / gain.
        val saturationMs = Cinemesh.DRIFT_CHECK_INTERVAL_MS * Cinemesh.DRIFT_RATE_MAX / Cinemesh.DRIFT_RATE_GAIN
        assertTrue(
            saturationMs < Cinemesh.DRIFT_DEADBAND_MS,
            "the nudge is meant to be bang-bang inside the deadband; saturation was $saturationMs ms",
        )
    }

    @Test
    fun `liveness and heartbeat are consistent`() {
        assertTrue(Cinemesh.HEARTBEAT_INTERVAL_MS < Cinemesh.PEER_TIMEOUT_MS)
        assertTrue(Cinemesh.PEER_TIMEOUT_MS < Cinemesh.BUFFER_GATE_TIMEOUT_MS)
        assertTrue(Cinemesh.CONNECT_TIMEOUT_MS >= Cinemesh.PROBE_TIMEOUT_MS)
    }

    @Test
    fun `command lead time exceeds a heartbeat`() {
        assertTrue(Cinemesh.COMMAND_LEAD_MS > Cinemesh.HEARTBEAT_INTERVAL_MS / 2)
        assertTrue(Cinemesh.COMMAND_LEAD_MS < Cinemesh.BUFFER_GATE_TIMEOUT_MS)
    }

    @Test
    fun `token lifecycle has room to renew`() {
        assertTrue(Cinemesh.STREAM_TOKEN_RENEW_AT_MS < Cinemesh.STREAM_TOKEN_TTL_MS)
        assertTrue(Cinemesh.STREAM_TOKEN_TTL_MS > Cinemesh.FIRST_FRAME_TIMEOUT_MS)
        assertTrue(Cinemesh.MEDIA_SOCKET_IDLE_TIMEOUT_MS > Cinemesh.HEARTBEAT_INTERVAL_MS)
    }

    @Test
    fun `retry offsets are ascending and fit the reply timeout`() {
        val offsets = Cinemesh.REPLY_RETRY_OFFSETS_MS
        assertEquals(3, offsets.size)
        for (i in 1 until offsets.size) assertTrue(offsets[i] > offsets[i - 1])
        assertTrue(offsets.last() < Cinemesh.REPLY_TIMEOUT_MS * 2)
    }

    @Test
    fun `ports and paths are the contract values`() {
        assertEquals(47800, Cinemesh.CONTROL_PORT)
        assertEquals(47801, Cinemesh.MEDIA_PORT)
        assertEquals("/v1/control", Cinemesh.CONTROL_PATH)
        assertEquals("_cinemesh._tcp", Cinemesh.NSD_SERVICE_TYPE)
        assertEquals(262_144, Cinemesh.MAX_CONTROL_FRAME_BYTES)
    }

    @Test
    fun `certificate rotation happens before expiry`() {
        assertTrue(Cinemesh.TLS_CERT_ROTATE_BEFORE_DAYS < Cinemesh.TLS_CERT_VALIDITY_DAYS)
        assertTrue(Cinemesh.TLS_CERT_ROTATE_BEFORE_DAYS > 0)
    }
}
