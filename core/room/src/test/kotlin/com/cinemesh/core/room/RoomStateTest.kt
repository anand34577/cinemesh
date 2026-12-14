package com.cinemesh.core.room

import com.cinemesh.core.model.CommandAction
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.RoomId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RoomStateTest {

    private val host = DeviceId.of(ByteArray(16) { 0x01 })
    private val peer = DeviceId.of(ByteArray(16) { 0x02 })
    private val room = RoomId.of(ByteArray(8) { 0x03 })
    private val media = MediaId.of(ByteArray(16) { 0x04 })
    private val otherMedia = MediaId.of(ByteArray(16) { 0x05 })

    private val anchorNs = 1_000_000_000_000L // an arbitrary host-clock instant
    private val ms = 1_000_000L

    private fun playing(seq: Long = 10) = RoomState(
        roomId = room,
        term = 1,
        commandSeq = seq,
        playing = true,
        anchorPositionMs = 60_000,
        anchorAtHostNs = anchorNs,
        rate = 1.0,
        mediaId = media,
    )

    private fun command(
        action: CommandAction,
        seq: Long = 11,
        term: Int = 1,
        effectiveInMs: Long = 600,
        positionMs: Long = 0,
        rate: Double = 1.0,
        mediaId: MediaId? = null,
    ) = RoomCommand(
        term = term,
        seq = seq,
        issuedBy = host,
        action = action,
        positionMs = positionMs,
        rate = rate,
        effectiveAtHostNs = anchorNs + effectiveInMs * ms,
        mediaId = mediaId,
    )

    @Test
    fun `position projects forward while playing and holds while paused`() {
        assertEquals(61_500L, playing().positionAt(anchorNs + 1_500 * ms))
        assertEquals(60_000L, playing().copy(playing = false).positionAt(anchorNs + 9_999 * ms))
    }

    @Test
    fun `projection never goes negative before the anchor`() {
        assertTrue(playing().positionAt(anchorNs - 500_000 * ms) >= 0)
    }

    @Test
    fun `a command from an older term is refused even with a newer sequence`() {
        val outcome = RoomMath.apply(playing(), command(CommandAction.PLAY, seq = 99, term = 0))
        assertIs<ApplyOutcome.Rejected>(outcome)
        assertEquals(ReasonCode.STALE_TERM, outcome.reason)
    }

    @Test
    fun `a newer term is adopted and the command then applies`() {
        val outcome = RoomMath.apply(playing(), command(CommandAction.SEEK, seq = 1, term = 2, positionMs = 2_000))
        assertIs<ApplyOutcome.Applied>(outcome)
        assertEquals(2, outcome.state.term)
        assertEquals(2_000L, outcome.state.anchorPositionMs)
    }

    @Test
    fun `a repeated sequence number is refused`() {
        val outcome = RoomMath.apply(playing(seq = 11), command(CommandAction.PAUSE, seq = 11))
        assertIs<ApplyOutcome.Rejected>(outcome)
        assertEquals(ReasonCode.STALE_SEQ, outcome.reason)
    }

    @Test
    fun `play schedules at the effective instant and keeps the projected position`() {
        val paused = playing().copy(playing = false, anchorPositionMs = 5_000)
        val outcome = RoomMath.apply(paused, command(CommandAction.PLAY))
        assertIs<ApplyOutcome.Applied>(outcome)
        assertTrue(outcome.state.playing)
        assertEquals(5_000L, outcome.state.anchorPositionMs)
        assertEquals(anchorNs + 600 * ms, outcome.state.anchorAtHostNs)
        assertEquals(11L, outcome.state.commandSeq)
    }

    @Test
    fun `pause freezes the position the room will have reached`() {
        val outcome = RoomMath.apply(playing(), command(CommandAction.PAUSE))
        assertIs<ApplyOutcome.Applied>(outcome)
        assertFalse(outcome.state.playing)
        // 600 ms after the anchor, the room is at 60 600.
        assertEquals(60_600L, outcome.state.anchorPositionMs)
        assertEquals(anchorNs + 600 * ms, outcome.state.anchorAtHostNs)
    }

    @Test
    fun `seek puts the room at the requested position at the scheduled instant`() {
        val outcome = RoomMath.apply(playing(), command(CommandAction.SEEK, positionMs = 12_000))
        assertIs<ApplyOutcome.Applied>(outcome)
        assertEquals(12_000L, outcome.state.anchorPositionMs)
        assertTrue(outcome.state.playing)
        assertEquals(12_000L, outcome.state.positionAt(anchorNs + 600 * ms))
    }

    @Test
    fun `rate change preserves where the room is, then applies the new speed`() {
        val outcome = RoomMath.apply(playing(), command(CommandAction.SET_RATE, rate = 1.5))
        assertIs<ApplyOutcome.Applied>(outcome)
        assertEquals(60_600L, outcome.state.anchorPositionMs)
        assertEquals(1.5, outcome.state.rate)
        assertEquals(62_100L, outcome.state.positionAt(anchorNs + 1_600 * ms))
    }

    @Test
    fun `loading another title restarts at the requested position`() {
        val outcome = RoomMath.apply(
            playing(),
            command(CommandAction.LOAD, positionMs = 0, mediaId = otherMedia),
        )
        assertIs<ApplyOutcome.Applied>(outcome)
        assertEquals(otherMedia, outcome.state.mediaId)
        assertEquals(0L, outcome.state.anchorPositionMs)
        assertTrue(outcome.state.playing)
    }

    @Test
    fun `an unspecified action is a protocol error, not a no-op`() {
        val outcome = RoomMath.apply(playing(), command(CommandAction.UNSPECIFIED))
        assertIs<ApplyOutcome.Rejected>(outcome)
        assertEquals(ReasonCode.PROTOCOL_ERROR, outcome.reason)
    }

    @Test
    fun `the host numbers commands and schedules them ahead of now`() {
        val sequencer = HostSequencer(playing(seq = 41))
        val issued = sequencer.issue(CommandAction.PAUSE, hostNowNs = anchorNs, issuedBy = host)

        assertEquals(42L, issued.seq)
        assertEquals(1, issued.term)
        assertEquals(anchorNs + 600 * ms, issued.effectiveAtHostNs)
        assertTrue(issued.effectiveAtHostNs > anchorNs)
    }

    @Test
    fun `committing the host's own command advances its authority`() {
        val sequencer = HostSequencer(playing(seq = 41))
        val issued = sequencer.issue(CommandAction.PAUSE, hostNowNs = anchorNs, issuedBy = host)

        assertEquals(ReasonCode.OK, sequencer.commit(issued))
        assertEquals(42L, sequencer.state.commandSeq)
        assertFalse(sequencer.state.playing)

        // Re-committing the same command is a stale sequence, not a second pause.
        assertEquals(ReasonCode.STALE_SEQ, sequencer.commit(issued))
    }

    @Test
    fun `adopting a claimed term resets command numbering`() {
        val sequencer = HostSequencer(playing(seq = 40))
        sequencer.adoptTerm(term = 3, lastKnown = playing(seq = 40))

        assertEquals(3, sequencer.state.term)
        assertEquals(0L, sequencer.state.commandSeq)
        // A claim's first command must be 1, never a continuation of the old numbering.
        assertEquals(1L, sequencer.issue(CommandAction.PLAY, anchorNs, peer).seq)
    }
}
