package com.cinemesh.core.proto

import com.cinemesh.core.model.CommandAction
import com.cinemesh.core.model.ControlPolicy
import com.cinemesh.core.model.MemberState
import com.cinemesh.core.model.ReasonCode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Arms 50-59 (rooms) and the two types they carry, in both directions.
 *
 * A room frame is the one place where a lost or reordered field changes what the user sees on
 * every phone at once, so the tags are pinned here as constants and as bytes.
 */
class RoomTest {

    // ---- fixtures ----------------------------------------------------------------------

    private val hostId = "01j9z3k4m5n6p7q8r9s0t1v2w3"
    private val guestId = "0a2b3c4d5e6f7g8h9j0k1m2n3p"
    private val roomId = "0a2b3c4d"
    private val mediaId = "m1m2m3m4m5n6p7q8r9s0t1v2w3"

    private fun summary() = RoomSummary(
        roomId = roomId,
        title = "The Bear S02E05",
        mediaId = mediaId,
        sourceDeviceId = guestId,
        hostDeviceId = hostId,
        createdEpochMs = 1_733_000_000_000L,
        guestCount = 3,
    )

    private fun member(
        deviceId: String = hostId,
        displayName: String = "Pixel on the sofa",
        state: MemberState = MemberState.PLAYING,
        joinedSeq: Long = 1L,
        canControl: Boolean = true,
        driftMs: Int = 0,
    ) = Member(
        deviceId = deviceId,
        displayName = displayName,
        state = state.asWire(),
        joinedSeq = joinedSeq,
        canControl = canControl,
        driftMs = driftMs,
    )

    private fun roomState() = EnvelopeBody.RoomState(
        summary = summary(),
        term = 2,
        anchorPositionMs = 1_620_000L,
        anchorAtHostNs = 9_876_543_210_000L,
        playing = true,
        rate = 1.5f,
        commandSeq = 42L,
        members = listOf(
            member(),
            member(
                deviceId = guestId,
                displayName = "Tab on the shelf",
                joinedSeq = 2L,
                canControl = false,
                driftMs = -250,
            ),
        ),
        soundOnlyOnDeviceId = "",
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
    fun roomInviteCarriesItsInvitees() {
        val invite = EnvelopeBody.RoomInvite(
            summary = summary(),
            controlPolicy = ControlPolicy.HOST_ONLY.asWire(),
            invitees = listOf(hostId, guestId, ""),
        )
        val decoded = roundTrip(invite) as EnvelopeBody.RoomInvite
        assertEquals(invite, decoded)
        assertEquals(listOf(hostId, guestId, ""), decoded.invitees, "an empty invitee is data, not a default")
        assertEquals(ControlPolicy.HOST_ONLY, decoded.controlPolicy.value)
        assertEquals(summary(), decoded.summary)
    }

    @Test
    fun roomJoinRoundTrips() {
        val join = EnvelopeBody.RoomJoin(roomId = roomId, deviceId = guestId, joinedSeq = 7L)
        assertEquals(join, roundTrip(join))
    }

    @Test
    fun roomStateCarriesTwoMembers() {
        val state = roomState()
        val decoded = roundTrip(state) as EnvelopeBody.RoomState
        assertEquals(state, decoded)
        assertEquals(2, decoded.members.size)
        assertEquals(hostId, decoded.members[0].deviceId)
        assertEquals(MemberState.PLAYING, decoded.members[0].state.value)
        assertEquals(guestId, decoded.members[1].deviceId)
        assertEquals(MemberState.PLAYING, decoded.members[1].state.value)
        assertEquals(-250, decoded.members[1].driftMs, "a member can run behind the host")
        assertEquals(1.5f, decoded.rate)
        assertEquals(summary(), decoded.summary)
    }

    @Test
    fun roomCommandRoundTrips() {
        val command = EnvelopeBody.RoomCommand(
            term = 2,
            commandSeq = 43L,
            issuedBy = hostId,
            action = CommandAction.SEEK.asWire(),
            positionMs = 1_620_000L,
            rate = 1.0f,
            effectiveAtHostNs = 9_876_543_810_000L,
            mediaId = mediaId,
            episode = 5,
        )
        val decoded = roundTrip(command) as EnvelopeBody.RoomCommand
        assertEquals(command, decoded)
        assertEquals(CommandAction.SEEK, decoded.action.value)
    }

    @Test
    fun roomReadyRoundTrips() {
        val ready = EnvelopeBody.RoomReady(
            term = 2,
            commandSeq = 43L,
            deviceId = guestId,
            bufferedUntilMs = 1_622_000L,
            ready = true,
        )
        assertEquals(ready, roundTrip(ready))
    }

    @Test
    fun roomMemberStateRoundTrips() {
        val state = EnvelopeBody.RoomMemberState(
            deviceId = guestId,
            state = MemberState.BUFFERING.asWire(),
            driftMs = -180,
            bufferedUntilMs = 1_622_000L,
        )
        val decoded = roundTrip(state) as EnvelopeBody.RoomMemberState
        assertEquals(state, decoded)
        assertEquals(MemberState.BUFFERING, decoded.state.value)
        assertEquals(-180, decoded.driftMs)
    }

    @Test
    fun roomLeaveRoundTrips() {
        val leave = EnvelopeBody.RoomLeave(deviceId = guestId, reason = ReasonCode.CONTROL_LOST.asWire())
        assertEquals(leave, roundTrip(leave))
    }

    @Test
    fun roomClaimCarriesALastState() {
        val claim = EnvelopeBody.RoomClaim(
            term = 3,
            claimant = guestId,
            lastState = roomState(),
            successionIndex = 2,
        )
        val decoded = roundTrip(claim) as EnvelopeBody.RoomClaim
        assertEquals(claim, decoded)
        assertEquals(roomState(), decoded.lastState, "the claim carries a whole snapshot, not a reference")
        assertEquals(2, decoded.lastState.members.size)
        assertEquals(2, decoded.successionIndex)
    }

    @Test
    fun roomClaimAckRoundTrips() {
        val ack = EnvelopeBody.RoomClaimAck(
            term = 3,
            claimant = guestId,
            accepted = false,
            reason = ReasonCode.CLAIM_LOST.asWire(),
        )
        val decoded = roundTrip(ack) as EnvelopeBody.RoomClaimAck
        assertEquals(ack, decoded)
        assertEquals(ReasonCode.CLAIM_LOST, decoded.reason.value)
    }

    @Test
    fun sourceApprovalRequestRoundTrips() {
        val request = EnvelopeBody.SourceApprovalRequest(
            roomId = roomId,
            mediaId = mediaId,
            requester = hostId,
            approved = true,
        )
        assertEquals(request, roundTrip(request))
    }

    // ---- defaults ----------------------------------------------------------------------

    @Test
    fun everyRoomArmDecodesItsDefaultsFromAnEmptyPayload() {
        val expected = listOf(
            EnvelopeBody.RoomInvite() to 50,
            EnvelopeBody.RoomJoin() to 51,
            EnvelopeBody.RoomState() to 52,
            EnvelopeBody.RoomCommand() to 53,
            EnvelopeBody.RoomReady() to 54,
            EnvelopeBody.RoomMemberState() to 55,
            EnvelopeBody.RoomLeave() to 56,
            EnvelopeBody.RoomClaim() to 57,
            EnvelopeBody.RoomClaimAck() to 58,
            EnvelopeBody.SourceApprovalRequest() to 59,
        )
        for ((default, tag) in expected) {
            val decoded = decodeEmptyPayload(tag)
            assertEquals(default, decoded, "an absent ${default::class.simpleName} payload decodes to defaults")
            assertEquals(tag, decoded.tag)
        }
    }

    @Test
    fun anEmptyPayloadLeavesEveryRoomFieldAtItsDocumentedDefault() {
        val state = EnvelopeBody.RoomState.read(Reader(ByteArray(0)))
        assertEquals(RoomSummary(), state.summary)
        assertEquals(0, state.term)
        assertEquals(0L, state.anchorPositionMs)
        assertEquals(0L, state.anchorAtHostNs)
        assertEquals(false, state.playing)
        assertEquals(0F, state.rate)
        assertEquals(0L, state.commandSeq)
        assertEquals(emptyList(), state.members)
        assertEquals("", state.soundOnlyOnDeviceId, "empty means every phone is audible")

        val command = EnvelopeBody.RoomCommand.read(Reader(ByteArray(0)))
        assertEquals(0, command.term)
        assertEquals(0L, command.commandSeq)
        assertEquals("", command.issuedBy)
        assertEquals(CommandAction.UNSPECIFIED, command.action.value)
        assertEquals(0, command.action.raw)
        assertEquals(0L, command.positionMs)
        assertEquals(0F, command.rate)
        assertEquals(0L, command.effectiveAtHostNs)
        assertEquals("", command.mediaId)
        assertEquals(0, command.episode)

        val invite = EnvelopeBody.RoomInvite.read(Reader(ByteArray(0)))
        assertEquals(ControlPolicy.UNSPECIFIED, invite.controlPolicy.value)
        assertEquals(0, invite.controlPolicy.raw)
        assertEquals(emptyList(), invite.invitees)

        val claim = EnvelopeBody.RoomClaim.read(Reader(ByteArray(0)))
        assertEquals(EnvelopeBody.RoomState(), claim.lastState)
        assertEquals("", claim.claimant)
        assertEquals(0, claim.successionIndex)

        val summary = RoomSummary.read(Reader(ByteArray(0)))
        assertEquals("", summary.roomId)
        assertEquals(0L, summary.createdEpochMs)
        assertEquals(0, summary.guestCount)

        val member = Member.read(Reader(ByteArray(0)))
        assertEquals("", member.deviceId)
        assertEquals(MemberState.UNSPECIFIED, member.state.value)
        assertEquals(0, member.state.raw)
        assertEquals(0L, member.joinedSeq)
        assertEquals(false, member.canControl)
        assertEquals(0, member.driftMs)
    }

    // ---- arm tags ----------------------------------------------------------------------

    @Test
    fun theRoomArmTagsAreTheContractNumbers() {
        val arms = listOf(
            BodyTag.ROOM_INVITE to EnvelopeBody.RoomInvite(summary = summary()),
            BodyTag.ROOM_JOIN to EnvelopeBody.RoomJoin(roomId = roomId),
            BodyTag.ROOM_STATE to EnvelopeBody.RoomState(summary = summary()),
            BodyTag.ROOM_COMMAND to EnvelopeBody.RoomCommand(commandSeq = 1L),
            BodyTag.ROOM_READY to EnvelopeBody.RoomReady(deviceId = guestId),
            BodyTag.ROOM_MEMBER_STATE to EnvelopeBody.RoomMemberState(deviceId = guestId),
            BodyTag.ROOM_LEAVE to EnvelopeBody.RoomLeave(deviceId = guestId),
            BodyTag.ROOM_CLAIM to EnvelopeBody.RoomClaim(claimant = guestId),
            BodyTag.ROOM_CLAIM_ACK to EnvelopeBody.RoomClaimAck(claimant = guestId),
            BodyTag.SOURCE_APPROVAL_REQUEST to EnvelopeBody.SourceApprovalRequest(roomId = roomId),
        )
        assertEquals(listOf(50, 51, 52, 53, 54, 55, 56, 57, 58, 59), arms.map { it.first })
        for ((tag, arm) in arms) {
            assertEquals(tag, arm.tag, "tag of ${arm::class.simpleName}")
            assertArmTag(tag, arm)
        }
    }

    // ---- field tags --------------------------------------------------------------------

    @Test
    fun roomInviteFieldTags() {
        // summary is always written, so field 1 leads and the rest are pinned from the decode side.
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.RoomInvite()))

        val policy = EnvelopeBody.RoomInvite.read(reader { uint32(2, ControlPolicy.CHOSEN.wire) })
        assertEquals(ControlPolicy.CHOSEN, policy.controlPolicy.value)

        val invitees = EnvelopeBody.RoomInvite.read(reader { repeatedString(3, roomId) })
        assertEquals(listOf(roomId), invitees.invitees)
    }

    @Test
    fun roomJoinFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.RoomJoin(roomId = roomId)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.RoomJoin(deviceId = guestId)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.RoomJoin(joinedSeq = 1L)))
    }

    @Test
    fun roomStateFieldTags() {
        // summary is always written, so field 1 leads and the rest are pinned from the decode side.
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.RoomState()))

        assertEquals(3, EnvelopeBody.RoomState.read(reader { uint32(2, 3) }).term)
        assertEquals(1_620_000L, EnvelopeBody.RoomState.read(reader { uint64(3, 1_620_000L) }).anchorPositionMs)
        assertEquals(
            9_876_543_210_000L,
            EnvelopeBody.RoomState.read(reader { int64(4, 9_876_543_210_000L) }).anchorAtHostNs,
        )
        assertTrue(EnvelopeBody.RoomState.read(reader { bool(5, true) }).playing)
        assertEquals(1.5f, EnvelopeBody.RoomState.read(reader { float(6, 1.5f) }).rate)
        assertEquals(42L, EnvelopeBody.RoomState.read(reader { uint64(7, 42L) }).commandSeq)
        assertEquals(
            listOf(member()),
            EnvelopeBody.RoomState.read(reader { message(8, member().toWriter()) }).members,
        )
        assertEquals(
            guestId,
            EnvelopeBody.RoomState.read(reader { string(9, guestId) }).soundOnlyOnDeviceId,
        )
    }

    @Test
    fun roomCommandFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.RoomCommand(term = 1)))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.RoomCommand(commandSeq = 1L)))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.RoomCommand(issuedBy = hostId)))
        assertLeadsWith(
            4,
            WireType.VARINT,
            bodyPayload(EnvelopeBody.RoomCommand(action = CommandAction.PLAY.asWire())),
        )
        assertLeadsWith(5, WireType.VARINT, bodyPayload(EnvelopeBody.RoomCommand(positionMs = 1L)))
        assertLeadsWith(6, WireType.I32, bodyPayload(EnvelopeBody.RoomCommand(rate = 1.5f)))
        assertLeadsWith(7, WireType.VARINT, bodyPayload(EnvelopeBody.RoomCommand(effectiveAtHostNs = 1L)))
        assertLeadsWith(8, WireType.LEN, bodyPayload(EnvelopeBody.RoomCommand(mediaId = mediaId)))
        assertLeadsWith(9, WireType.VARINT, bodyPayload(EnvelopeBody.RoomCommand(episode = 5)))
    }

    @Test
    fun roomReadyFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.RoomReady(term = 1)))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.RoomReady(commandSeq = 1L)))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.RoomReady(deviceId = guestId)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.RoomReady(bufferedUntilMs = 1L)))
        assertLeadsWith(5, WireType.VARINT, bodyPayload(EnvelopeBody.RoomReady(ready = true)))
    }

    @Test
    fun roomMemberStateLeaveAndClaimAckFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.RoomMemberState(deviceId = guestId)))
        assertLeadsWith(
            2,
            WireType.VARINT,
            bodyPayload(EnvelopeBody.RoomMemberState(state = MemberState.READY.asWire())),
        )
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.RoomMemberState(driftMs = -1)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.RoomMemberState(bufferedUntilMs = 1L)))

        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.RoomLeave(deviceId = guestId)))
        assertLeadsWith(2, WireType.VARINT, bodyPayload(EnvelopeBody.RoomLeave(reason = ReasonCode.BUSY.asWire())))

        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.RoomClaimAck(term = 1)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.RoomClaimAck(claimant = guestId)))
        assertLeadsWith(3, WireType.VARINT, bodyPayload(EnvelopeBody.RoomClaimAck(accepted = true)))
        assertLeadsWith(
            4,
            WireType.VARINT,
            bodyPayload(EnvelopeBody.RoomClaimAck(reason = ReasonCode.CLAIM_LOST.asWire())),
        )
    }

    @Test
    fun roomClaimFieldTags() {
        assertLeadsWith(1, WireType.VARINT, bodyPayload(EnvelopeBody.RoomClaim(term = 1)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.RoomClaim(claimant = guestId)))
        // last_state is always written, so it leads once the two scalar fields are at their default.
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.RoomClaim(lastState = roomState())))

        assertEquals(2, EnvelopeBody.RoomClaim.read(reader { uint32(4, 2) }).successionIndex)
    }

    @Test
    fun sourceApprovalRequestFieldTags() {
        assertLeadsWith(1, WireType.LEN, bodyPayload(EnvelopeBody.SourceApprovalRequest(roomId = roomId)))
        assertLeadsWith(2, WireType.LEN, bodyPayload(EnvelopeBody.SourceApprovalRequest(mediaId = mediaId)))
        assertLeadsWith(3, WireType.LEN, bodyPayload(EnvelopeBody.SourceApprovalRequest(requester = hostId)))
        assertLeadsWith(4, WireType.VARINT, bodyPayload(EnvelopeBody.SourceApprovalRequest(approved = true)))
    }

    @Test
    fun roomSummaryFieldTags() {
        assertLeadsWith(1, WireType.LEN, RoomSummary(roomId = roomId).toWriter().toByteArray())
        assertLeadsWith(2, WireType.LEN, RoomSummary(title = "t").toWriter().toByteArray())
        assertLeadsWith(3, WireType.LEN, RoomSummary(mediaId = mediaId).toWriter().toByteArray())
        assertLeadsWith(4, WireType.LEN, RoomSummary(sourceDeviceId = guestId).toWriter().toByteArray())
        assertLeadsWith(5, WireType.LEN, RoomSummary(hostDeviceId = hostId).toWriter().toByteArray())
        assertLeadsWith(6, WireType.VARINT, RoomSummary(createdEpochMs = 1L).toWriter().toByteArray())
        assertLeadsWith(7, WireType.VARINT, RoomSummary(guestCount = 2).toWriter().toByteArray())
    }

    @Test
    fun memberFieldTags() {
        assertLeadsWith(1, WireType.LEN, Member(deviceId = guestId).toWriter().toByteArray())
        assertLeadsWith(2, WireType.LEN, Member(displayName = "n").toWriter().toByteArray())
        assertLeadsWith(3, WireType.VARINT, Member(state = MemberState.READY.asWire()).toWriter().toByteArray())
        assertLeadsWith(4, WireType.VARINT, Member(joinedSeq = 1L).toWriter().toByteArray())
        assertLeadsWith(5, WireType.VARINT, Member(canControl = true).toWriter().toByteArray())
        assertLeadsWith(6, WireType.VARINT, Member(driftMs = -1).toWriter().toByteArray())
    }

    @Test
    fun driftIsSignedSoAMemberCanRunAheadOfTheHost() {
        // sint32: the raw varint 1 is -1, not 1, which is what makes "ahead" representable.
        val ahead = EnvelopeBody.RoomMemberState.read(
            reader {
                putTag(3, WireType.VARINT)
                putVarint(1L)
            },
        )
        assertEquals(-1, ahead.driftMs)
        assertEquals(250, Member.read(reader { sint32(6, 250) }).driftMs)
        assertEquals(-250, Member.read(reader { sint32(6, -250) }).driftMs)
        assertEquals(Int.MIN_VALUE, Member.read(reader { sint32(6, Int.MIN_VALUE) }).driftMs)
    }

    // ---- forward compatibility ---------------------------------------------------------

    @Test
    fun anUnknownFieldInsideARoomBodyIsSkipped() {
        val payload = Writer().apply {
            putTag(99, WireType.LEN)
            putVarint(2)
            putRaw(byteArrayOf(0x01, 0x02))
            uint64(2, 43L)
            putTag(98, WireType.I32)
            putFixed32(7)
        }.toByteArray()
        val command = EnvelopeBody.RoomCommand.read(Reader(payload))
        assertEquals(43L, command.commandSeq, "the command still decodes past two unknown fields")
        assertEquals(CommandAction.UNSPECIFIED, command.action.value)
        assertEquals("", command.issuedBy)
    }

    @Test
    fun anUnknownMemberStateSurvivesTheRoundTrip() {
        val member = Member(deviceId = guestId, state = WireEnum(MemberState.UNSPECIFIED, 99))
        val decoded = roundTrip(
            EnvelopeBody.RoomState(summary = summary(), members = listOf(member)),
        ) as EnvelopeBody.RoomState
        val state = decoded.members.single().state
        assertEquals(MemberState.UNSPECIFIED, state.value, "R4: unknown is the zero member")
        assertEquals(99, state.raw, "the number itself is preserved")

        val memberState = roundTrip(
            EnvelopeBody.RoomMemberState(deviceId = guestId, state = WireEnum(MemberState.UNSPECIFIED, 99)),
        ) as EnvelopeBody.RoomMemberState
        assertEquals(99, memberState.state.raw)
    }

    @Test
    fun anUnknownCommandActionSurvivesTheRoundTrip() {
        val command = EnvelopeBody.RoomCommand(action = WireEnum(CommandAction.UNSPECIFIED, 99))
        val decoded = roundTrip(command) as EnvelopeBody.RoomCommand
        assertEquals(CommandAction.UNSPECIFIED, decoded.action.value)
        assertEquals(99, decoded.action.raw)
    }

    @Test
    fun anUnknownControlPolicySurvivesTheRoundTrip() {
        val invite = EnvelopeBody.RoomInvite(controlPolicy = WireEnum(ControlPolicy.UNSPECIFIED, 99))
        val decoded = roundTrip(invite) as EnvelopeBody.RoomInvite
        assertEquals(ControlPolicy.UNSPECIFIED, decoded.controlPolicy.value, "R4: unknown is the zero member")
        assertEquals(99, decoded.controlPolicy.raw, "the number itself is preserved")
    }
}
