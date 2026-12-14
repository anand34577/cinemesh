package com.cinemesh.core.proto

import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.model.ReasonCode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Arms 20-26 (pairing and trust) and 34-35 (posters), in both directions.
 *
 * The pairing arms are the ones a hostile phone reaches first, so the numbers are pinned twice:
 * once as a constant and once as the bytes that open the arm, which is what stops a refactor from
 * renumbering the contract silently.
 */
class PairingTest {

    // ---- fixtures ----------------------------------------------------------------------

    private val deviceId = "01j9z3k4m5n6p7q8r9s0t1v2w3"
    private val otherDeviceId = "0a2b3c4d5e6f7g8h9j0k1m2n3p"
    private val identityPub = ByteArray(65) { (it + 1).toByte() }
    private val otherIdentityPub = ByteArray(65) { (it * 2).toByte() }
    private val pin = ByteArray(32) { (it + 1).toByte() }
    private val nonce = ByteArray(32) { (it * 5).toByte() }
    private val signature = ByteArray(72) { (it * 3).toByte() }
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00, 0x10)

    private fun permissions() = DevicePermissions(
        canControlRooms = true,
        canOpenStreams = true,
        maxStreams = 2,
        addedVia = PairingMethod.QR.asWire(),
    )

    private fun peer(
        id: String = deviceId,
        name: String = "Pixel on the sofa",
        pub: ByteArray = identityPub,
    ) = PeerInfo(
        deviceId = id,
        displayName = name,
        identityPub = pub,
        tlsSpkiSha256 = pin,
        trustedEpochMs = 1_733_000_000_000L,
        permissions = permissions(),
        addresses = listOf("192.168.1.42:47800", "[fe80::1c2b%wlan0]:47800", ""),
    )

    private fun joinHello() = EnvelopeBody.JoinHello(
        joinSecretId = "01j9z3k4",
        deviceId = deviceId,
        identityPub = identityPub,
        tlsSpkiSha256 = pin,
        displayName = "Pixel on the sofa",
        protoMin = 1,
        protoMax = 1,
    )

    private fun joinChallenge() = EnvelopeBody.JoinChallenge(
        nonce = nonce,
        hostIdentityPub = otherIdentityPub,
        hostTlsSpkiSha256 = pin,
        hostDeviceId = otherDeviceId,
        groupId = "0a2b3c4d",
    )

    private fun roundTrip(body: EnvelopeBody): EnvelopeBody {
        val envelope = Envelope(
            protocol = 1,
            msgId = "6f1d9a1e-0000-4000-8000-000000000001",
            replyTo = "6f1d9a1e-0000-4000-8000-000000000002",
            sentMonoNs = -9_876_543_210L,
            body = body,
        )
        val bytes = Codec.encode(envelope)
        val decoded = Codec.decode(bytes)
        assertEquals(envelope, decoded, "round trip of ${body::class.simpleName}")
        assertContentEquals(bytes, Codec.encode(decoded), "re-encoding is byte exact")
        return decoded.body
    }

    private fun bodyPayload(body: EnvelopeBody): ByteArray = body.toWriter().toByteArray()

    private fun assertLeadsWith(field: Int, wireType: Int, payload: ByteArray) {
        val expected = Writer().apply { putTag(field, wireType) }.toByteArray()
        assertContentEquals(expected, payload.copyOfRange(0, expected.size), "tag of field $field")
    }

    private fun assertArmTag(expected: Int, body: EnvelopeBody) {
        val bytes = Codec.encode(Envelope(protocol = 1, msgId = "", replyTo = "", sentMonoNs = 0L, body = body))
        val prefix = Writer().apply {
            putTag(1, WireType.VARINT)
            putVarint(1)
            putTag(expected, WireType.LEN)
        }.toByteArray()
        assertContentEquals(prefix, bytes.copyOfRange(0, prefix.size), "arm tag $expected")
    }

    /** A reader over a payload holding exactly the fields the block writes. */
    private fun reader(payload: Writer.() -> Unit): Reader = Reader(Writer().apply(payload).toByteArray())

    /**
     * Decodes an arm whose payload is empty, which is how a peer that omits every optional default
     * appears on the wire.
     */
    private fun decodeEmptyPayload(tagNumber: Int): EnvelopeBody {
        val bytes = Writer().apply {
            putTag(1, WireType.VARINT)
            putVarint(1)
            putTag(tagNumber, WireType.LEN)
            putVarint(0)
        }.toByteArray()
        return Codec.decode(bytes).body
    }

    // ---- round trips -------------------------------------------------------------------

    @Test
    fun joinHelloRoundTrips() {
        assertEquals(joinHello(), roundTrip(joinHello()))
    }

    @Test
    fun joinChallengeRoundTrips() {
        assertEquals(joinChallenge(), roundTrip(joinChallenge()))
    }

    @Test
    fun joinProofRoundTrips() {
        val proof = EnvelopeBody.JoinProof(sig = signature)
        assertEquals(proof, roundTrip(proof))
    }

    @Test
    fun joinDecisionCarriesItsPeer() {
        val decision = EnvelopeBody.JoinDecision(
            approved = true,
            sas = "402913",
            reason = ReasonCode.OK.asWire(),
            peer = peer(),
        )
        val decoded = roundTrip(decision) as EnvelopeBody.JoinDecision
        assertEquals(decision, decoded)
        assertEquals(peer(), decoded.peer, "the admitted device travels inside the verdict")
        assertEquals(permissions(), decoded.peer.permissions)
        assertEquals("402913", decoded.sas)
        assertTrue(decoded.approved)
    }

    @Test
    fun trustGrantedCarriesItsPeer() {
        val granted = EnvelopeBody.TrustGranted(peer = peer())
        val decoded = roundTrip(granted) as EnvelopeBody.TrustGranted
        assertEquals(granted, decoded)
        assertEquals(listOf("192.168.1.42:47800", "[fe80::1c2b%wlan0]:47800", ""), decoded.peer.addresses)
    }

    @Test
    fun trustRevokedRoundTrips() {
        val revoked = EnvelopeBody.TrustRevoked(
            deviceId = deviceId,
            reason = ReasonCode.PERMISSION_REVOKED.asWire(),
            revokedEpochMs = 1_733_000_120_000L,
        )
        assertEquals(revoked, roundTrip(revoked))
    }

    @Test
    fun peerListWithTwoPeersRoundTrips() {
        val list = EnvelopeBody.PeerList(
            peers = listOf(
                peer(),
                peer(id = otherDeviceId, name = "Tab on the shelf", pub = otherIdentityPub),
            ),
        )
        val decoded = roundTrip(list) as EnvelopeBody.PeerList
        assertEquals(2, decoded.peers.size)
        assertEquals(peer(), decoded.peers[0])
        assertEquals(otherDeviceId, decoded.peers[1].deviceId)
        assertContentEquals(otherIdentityPub, decoded.peers[1].identityPub)
        assertEquals("", decoded.peers[1].addresses.last(), "an empty address is data, not a default")
    }

    @Test
    fun posterRequestRoundTrips() {
        val request = EnvelopeBody.PosterRequest(mediaId = "m1m2m3m4m5n6p7q8r9s0t1v2w3", width = 480)
        assertEquals(request, roundTrip(request))
    }

    @Test
    fun posterReplyRoundTrips() {
        val reply = EnvelopeBody.PosterReply(
            mediaId = "m1m2m3m4m5n6p7q8r9s0t1v2w3",
            jpeg = jpeg,
            reason = ReasonCode.OK.asWire(),
        )
        val decoded = roundTrip(reply) as EnvelopeBody.PosterReply
        assertEquals(reply, decoded)
        assertContentEquals(jpeg, decoded.jpeg)
    }

    @Test
    fun aPosterReplyWithNoJpegCarriesItsReason() {
        val reply = EnvelopeBody.PosterReply(mediaId = "m1", reason = ReasonCode.MEDIA_UNAVAILABLE.asWire())
        val decoded = roundTrip(reply) as EnvelopeBody.PosterReply
        assertEquals(0, decoded.jpeg.size, "no poster is an empty jpeg, never a placeholder image")
        assertEquals(ReasonCode.MEDIA_UNAVAILABLE, decoded.reason.value)
    }

    // ---- defaults ----------------------------------------------------------------------

    @Test
    fun everyPairingArmDecodesItsDefaultsFromAnEmptyPayload() {
        val expected = listOf(
            EnvelopeBody.JoinHello() to 20,
            EnvelopeBody.JoinChallenge() to 21,
            EnvelopeBody.JoinProof() to 22,
            EnvelopeBody.JoinDecision() to 23,
            EnvelopeBody.TrustGranted() to 24,
            EnvelopeBody.TrustRevoked() to 25,
            EnvelopeBody.PeerList() to 26,
            EnvelopeBody.PosterRequest() to 34,
            EnvelopeBody.PosterReply() to 35,
        )
        for ((default, tag) in expected) {
            val decoded = decodeEmptyPayload(tag)
            assertEquals(default, decoded, "an absent ${default::class.simpleName} payload decodes to defaults")
            assertEquals(tag, decoded.tag)
        }
    }

    @Test
    fun anEmptyPayloadLeavesEveryOptionalFieldAtItsDocumentedDefault() {
        val hello = EnvelopeBody.JoinHello.read(Reader(ByteArray(0)))
        assertEquals("", hello.joinSecretId)
        assertEquals("", hello.deviceId)
        assertEquals(0, hello.identityPub.size, "an absent key is an empty ByteArray")
        assertEquals(0, hello.tlsSpkiSha256.size)
        assertEquals("", hello.displayName)
        assertEquals(0, hello.protoMin)
        assertEquals(0, hello.protoMax)

        val decision = EnvelopeBody.JoinDecision.read(Reader(ByteArray(0)))
        assertEquals(false, decision.approved)
        assertEquals("", decision.sas)
        assertEquals(ReasonCode.UNSPECIFIED, decision.reason.value)
        assertEquals(0, decision.reason.raw)
        assertEquals(PeerInfo(), decision.peer)

        val peerInfo = PeerInfo.read(Reader(ByteArray(0)))
        assertEquals("", peerInfo.deviceId)
        assertEquals(0L, peerInfo.trustedEpochMs)
        assertEquals(0, peerInfo.identityPub.size)
        assertEquals(0, peerInfo.tlsSpkiSha256.size)
        assertEquals(emptyList(), peerInfo.addresses)
        assertEquals(DevicePermissions(), peerInfo.permissions)

        val permissions = DevicePermissions.read(Reader(ByteArray(0)))
        assertEquals(false, permissions.canControlRooms)
        assertEquals(false, permissions.canOpenStreams)
        assertEquals(0, permissions.maxStreams)
        assertEquals(PairingMethod.UNSPECIFIED, permissions.addedVia.value)
        assertEquals(0, permissions.addedVia.raw)

        assertEquals(emptyList(), EnvelopeBody.PeerList.read(Reader(ByteArray(0))).peers)
        assertEquals(0, EnvelopeBody.PosterReply.read(Reader(ByteArray(0))).jpeg.size)
    }

    // ---- arm tags ----------------------------------------------------------------------

    @Test
    fun thePairingArmTagsAreTheContractNumbers() {
        val arms = listOf(
            BodyTag.JOIN_HELLO to EnvelopeBody.JoinHello(joinSecretId = "s"),
            BodyTag.JOIN_CHALLENGE to EnvelopeBody.JoinChallenge(hostDeviceId = "d"),
            BodyTag.JOIN_PROOF to EnvelopeBody.JoinProof(sig = signature),
            BodyTag.JOIN_DECISION to EnvelopeBody.JoinDecision(sas = "123456"),
            BodyTag.TRUST_GRANTED to EnvelopeBody.TrustGranted(peer = peer()),
            BodyTag.TRUST_REVOKED to EnvelopeBody.TrustRevoked(deviceId = "d"),
            BodyTag.PEER_LIST to EnvelopeBody.PeerList(peers = listOf(peer())),
            BodyTag.POSTER_REQUEST to EnvelopeBody.PosterRequest(mediaId = "m"),
            BodyTag.POSTER_REPLY to EnvelopeBody.PosterReply(mediaId = "m"),
        )
        val expected = listOf(20, 21, 22, 23, 24, 25, 26, 34, 35)
        assertEquals(expected, arms.map { it.first })
        for ((tag, arm) in arms) {
            assertEquals(tag, arm.tag, "tag of ${arm::class.simpleName}")
            assertArmTag(tag, arm)
        }
    }

    // ---- field tags --------------------------------------------------------------------

    @Test
    fun joinHelloFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.JoinHello(joinSecretId = "s")))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.JoinHello(deviceId = "d")))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.JoinHello(identityPub = identityPub)))
        assertLeadsWith(4, WireType.LEN, bodyPayload(EnvelopeBody.JoinHello(tlsSpkiSha256 = pin)))
        assertLeadsWith(5, WireType.LEN, bodyPayload(EnvelopeBody.JoinHello(displayName = "d")))
        assertLeadsWith(6, WireType.VARINT, bodyPayload(EnvelopeBody.JoinHello(protoMin = 1)))
        assertLeadsWith(7, WireType.VARINT, bodyPayload(EnvelopeBody.JoinHello(protoMax = 1)))
    }

    @Test
    fun joinChallengeFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.JoinChallenge(nonce = nonce)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.JoinChallenge(hostIdentityPub = otherIdentityPub)))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.JoinChallenge(hostTlsSpkiSha256 = pin)))
        assertLeadsWith(4, WireType.LEN, bodyPayload(EnvelopeBody.JoinChallenge(hostDeviceId = "d")))
        assertLeadsWith(5, WireType.LEN, bodyPayload(EnvelopeBody.JoinChallenge(groupId = "g")))
    }

    @Test
    fun joinProofDecisionAndTrustFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.JoinProof(sig = signature)))

        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.JoinDecision(approved = true)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.JoinDecision(sas = "123456")))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.JoinDecision(reason = ReasonCode.OK.asWire())))
        assertLeadsWith(4, WireType.LEN, bodyPayload(EnvelopeBody.JoinDecision(peer = peer())))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.TrustGranted(peer = peer())))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.TrustRevoked(deviceId = "d")))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.TrustRevoked(reason = ReasonCode.BUSY.asWire())))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.TrustRevoked(revokedEpochMs = 1L)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.PeerList(peers = listOf(peer()))))
    }

    @Test
    fun posterFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.PosterRequest(mediaId = "m")))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.PosterRequest(width = 480)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.PosterReply(mediaId = "m")))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.PosterReply(jpeg = jpeg)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.PosterReply(reason = ReasonCode.OK.asWire())))
    }

    @Test
    fun peerInfoFieldTags() {
        assertLeadsWith(1, WireType.LEN, PeerInfo(deviceId = "d").toWriter().toByteArray())
        assertLeadsWith(2, WireType.LEN, PeerInfo(displayName = "n").toWriter().toByteArray())
        assertLeadsWith(3, WireType.LEN, PeerInfo(identityPub = identityPub).toWriter().toByteArray())
        assertLeadsWith(4, WireType.LEN, PeerInfo(tlsSpkiSha256 = pin).toWriter().toByteArray())
        assertLeadsWith(5, WireType.VARINT, PeerInfo(trustedEpochMs = 1L).toWriter().toByteArray())
        // permissions is always written, so field 6 leads once the scalars are at their default
        // and addresses follow it; field 7 is therefore pinned from the decode side.
        assertLeadsWith(
            6,
            WireType.LEN,
            PeerInfo(permissions = DevicePermissions(canControlRooms = true)).toWriter().toByteArray(),
        )
        assertEquals(
            listOf("192.168.1.42:47800"),
            PeerInfo.read(reader { repeatedString(7, "192.168.1.42:47800") }).addresses,
        )
    }

    @Test
    fun devicePermissionsFieldTags() {
        assertLeadsWith(1, WireType.VARINT, DevicePermissions(canControlRooms = true).toWriter().toByteArray())
        assertLeadsWith(2, WireType.VARINT, DevicePermissions(canOpenStreams = true).toWriter().toByteArray())
        assertLeadsWith(3, WireType.VARINT, DevicePermissions(maxStreams = 4).toWriter().toByteArray())
        assertLeadsWith(
            4,
            WireType.VARINT,
            DevicePermissions(addedVia = PairingMethod.CODE.asWire()).toWriter().toByteArray(),
        )
    }

    @Test
    fun pairingMethodTravelsAsItsWireNumber() {
        val payload = DevicePermissions(addedVia = PairingMethod.MANUAL.asWire()).toWriter().toByteArray()
        assertContentEquals(byteArrayOf(0x20, 3), payload, "added_via = 4, PAIRING_MANUAL = 3")
        assertEquals(PairingMethod.MANUAL, DevicePermissions.read(Reader(payload)).addedVia.value)
    }

    // ---- forward compatibility ---------------------------------------------------------

    @Test
    fun anUnknownFieldInsideAPairingBodyIsSkipped() {
        val payload = Writer().apply {
            putTag(99, WireType.LEN)
            putVarint(2)
            putRaw(byteArrayOf(0x01, 0x02))
            bool(1, true)
            putTag(98, WireType.VARINT)
            putVarint(7L)
        }.toByteArray()
        val decision = EnvelopeBody.JoinDecision.read(Reader(payload))
        assertTrue(decision.approved, "approved still decodes past two unknown fields")
        assertEquals("", decision.sas)
        assertEquals(PeerInfo(), decision.peer)
        assertEquals(BodyTag.JOIN_DECISION, EnvelopeBody.JoinDecision().tag)
    }

    @Test
    fun anUnknownPairingMethodSurvivesTheRoundTrip() {
        val peer = PeerInfo(
            deviceId = deviceId,
            permissions = DevicePermissions(addedVia = WireEnum(PairingMethod.UNSPECIFIED, 99)),
        )
        val decoded = roundTrip(EnvelopeBody.PeerList(peers = listOf(peer))) as EnvelopeBody.PeerList
        val addedVia = decoded.peers.single().permissions.addedVia
        assertEquals(PairingMethod.UNSPECIFIED, addedVia.value, "R4: unknown is the zero member")
        assertEquals(99, addedVia.raw, "the number itself is preserved")
    }
}
