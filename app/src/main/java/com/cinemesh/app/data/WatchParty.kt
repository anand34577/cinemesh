package com.cinemesh.app.data

import android.util.Log
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.CommandAction
import com.cinemesh.core.model.ControlPolicy
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.MemberState
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.RoomId
import com.cinemesh.core.proto.EnvelopeBody
import com.cinemesh.core.proto.Member
import com.cinemesh.core.proto.RoomSummary
import com.cinemesh.core.proto.asWire
import com.cinemesh.core.room.ApplyOutcome
import com.cinemesh.core.room.BurstOutcome
import com.cinemesh.core.room.ClockSample
import com.cinemesh.core.room.HostSequencer
import com.cinemesh.core.room.PeerClockEstimator
import com.cinemesh.core.room.RoomCommand
import com.cinemesh.core.room.RoomMath
import com.cinemesh.core.room.RoomState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.SecureRandom

/**
 * Watch together: one timeline, many phones.
 *
 * The phone that starts a room is its **host**. It owns the timeline (play/pause, the anchor
 * position and the moment it applies) and stamps every command [Cinemesh.COMMAND_LEAD_MS] into the
 * future on its own monotonic clock, so every member applies it at the same instant. A member
 * measures its offset to the host's clock with ping bursts (NTP-style), converts each command's
 * moment to its own clock, and repairs drift continuously (see `RoomPlayerSync`).
 *
 * The bytes are not the host's business: every member, the host included, streams the film from
 * the phone that owns it (`summary.sourceDeviceId`), over the same pinned, token-gated path as a
 * solo stream. Anyone in the room may play, pause or seek (`ControlPolicy.EVERYONE`): a member's
 * press is a request to the host, which sequences it and sends it back to everybody.
 */
class WatchParty(
    private val hub: SharingHub,
    private val selfId: DeviceId,
    private val scope: CoroutineScope,
) {

    data class Invite(
        val roomId: String,
        val hostId: DeviceId,
        val hostName: String,
        val title: String,
        val mediaId: MediaId,
        val sourceId: DeviceId,
        val receivedAtMs: Long,
    )

    data class MemberView(
        val deviceId: DeviceId,
        val name: String,
        val state: MemberState,
        val driftMs: Int,
        val isHost: Boolean,
        val isSelf: Boolean,
    )

    data class Room(
        val roomId: String,
        val title: String,
        val mediaId: MediaId,
        val sourceId: DeviceId,
        val hostId: DeviceId,
        val isHost: Boolean,
        val timeline: RoomState,
        /** The local `nanoTime` at which [timeline]'s latest command takes effect. */
        val effectiveAtLocalNs: Long,
        val members: List<MemberView>,
        /** False until this phone knows the host's clock well enough to follow it. */
        val clockReady: Boolean,
    )

    data class PartyState(
        val invites: List<Invite> = emptyList(),
        val room: Room? = null,
        /** One sentence about the last thing that happened, for a snackbar. */
        val event: String? = null,
        val eventSeq: Long = 0,
    )

    private val _state = MutableStateFlow(PartyState())
    val state: StateFlow<PartyState> = _state.asStateFlow()

    private val lock = Any()
    private var sequencer: HostSequencer? = null
    private val members = LinkedHashMap<String, MemberView>()
    private var clock = PeerClockEstimator(maxRttNs = MAX_RTT_NS)
    private var loop: Job? = null

    /** Drift this phone last measured against the timeline, reported to the host. */
    @Volatile
    var localDriftMs: Int = 0

    @Volatile
    var localState: MemberState = MemberState.JOINING

    init {
        hub.roomSink = { from, body, receivedNs -> onMessage(from, body, receivedNs) }
        hub.linkListener = { peer, up -> onLink(peer, up) }
    }

    // ---- clock -----------------------------------------------------------------------

    /** Now, on the host's monotonic clock. */
    fun hostNowNs(): Long {
        val room = _state.value.room
        val now = System.nanoTime()
        return if (room == null || room.isHost) now else clock.localToPeer(now)
    }

    /** Converts a moment on the host's clock to this phone's `nanoTime`. */
    private fun hostToLocal(hostNs: Long, isHost: Boolean): Long = if (isHost) hostNs else clock.peerToLocal(hostNs)

    // ---- host -------------------------------------------------------------------------

    /**
     * Opens a room on this phone and invites [invitees]. The timeline starts paused at the
     * beginning, so nobody misses the opening while their player buffers; the first Play starts
     * it for everyone.
     */
    fun createRoom(mediaId: MediaId, title: String, sourceId: DeviceId, invitees: List<DeviceId>, startAtMs: Long = 0L) {
        leaveRoom(announce = true)
        val roomId = RoomId.of(ByteArray(8).also(SecureRandom()::nextBytes))
        val now = System.nanoTime()
        val timeline = RoomState(
            roomId = roomId,
            term = 1,
            commandSeq = 0,
            playing = false,
            anchorPositionMs = startAtMs.coerceAtLeast(0L),
            anchorAtHostNs = now,
            rate = 1.0,
            mediaId = mediaId,
        )
        synchronized(lock) {
            sequencer = HostSequencer(timeline)
            members.clear()
            members[selfId.value] = MemberView(selfId, hub.nameOf(selfId), MemberState.JOINING, 0, isHost = true, isSelf = true)
            invitees.forEach { id ->
                members[id.value] = MemberView(id, hub.nameOf(id), MemberState.INVITED, 0, isHost = false, isSelf = false)
            }
        }
        _state.update {
            it.copy(
                room = Room(
                    roomId = roomId.value,
                    title = title,
                    mediaId = mediaId,
                    sourceId = sourceId,
                    hostId = selfId,
                    isHost = true,
                    timeline = timeline,
                    effectiveAtLocalNs = now,
                    members = memberList(),
                    clockReady = true,
                ),
            )
        }
        val invite = EnvelopeBody.RoomInvite(
            summary = summaryOf(_state.value.room!!),
            controlPolicy = ControlPolicy.EVERYONE.asWire(),
            invitees = invitees.map { it.value },
        )
        invitees.forEach { hub.sendTo(it, invite) }
        Log.i(TAG, "room: opened '$title' for ${invitees.size} invitee(s)")
        startLoop()
    }

    /** Invites more phones into the room this phone is hosting. */
    fun inviteMore(invitees: List<DeviceId>) {
        val room = _state.value.room?.takeIf { it.isHost } ?: return
        val invite = EnvelopeBody.RoomInvite(
            summary = summaryOf(room),
            controlPolicy = ControlPolicy.EVERYONE.asWire(),
            invitees = invitees.map { it.value },
        )
        synchronized(lock) {
            invitees.forEach { id ->
                if (id.value !in members) {
                    members[id.value] = MemberView(id, hub.nameOf(id), MemberState.INVITED, 0, isHost = false, isSelf = false)
                }
            }
        }
        invitees.forEach { hub.sendTo(it, invite) }
        publishMembers()
    }

    private fun hostIssue(action: CommandAction, positionMs: Long = 0L, rate: Double = 1.0, issuedBy: DeviceId = selfId) {
        val command: RoomCommand
        val timeline: RoomState
        synchronized(lock) {
            val seq = sequencer ?: return
            command = seq.issue(action, System.nanoTime(), issuedBy, positionMs = positionMs, rate = rate)
            if (seq.commit(command) != ReasonCode.OK) return
            timeline = seq.state
        }
        _state.update { state ->
            state.copy(room = state.room?.copy(timeline = timeline, effectiveAtLocalNs = command.effectiveAtHostNs))
        }
        broadcast(command.toWire())
    }

    // ---- member -----------------------------------------------------------------------

    fun acceptInvite(invite: Invite) {
        leaveRoom(announce = true)
        clock = PeerClockEstimator(maxRttNs = MAX_RTT_NS)
        _state.update { state ->
            state.copy(
                invites = state.invites.filterNot { it.roomId == invite.roomId },
                room = Room(
                    roomId = invite.roomId,
                    title = invite.title,
                    mediaId = invite.mediaId,
                    sourceId = invite.sourceId,
                    hostId = invite.hostId,
                    isHost = false,
                    timeline = RoomState(playing = false, mediaId = invite.mediaId),
                    effectiveAtLocalNs = 0L,
                    members = emptyList(),
                    clockReady = false,
                ),
            )
        }
        hub.sendTo(invite.hostId, EnvelopeBody.RoomJoin(roomId = invite.roomId, deviceId = selfId.value))
        startLoop()
    }

    fun declineInvite(invite: Invite) {
        _state.update { state -> state.copy(invites = state.invites.filterNot { it.roomId == invite.roomId }) }
        hub.sendTo(invite.hostId, EnvelopeBody.RoomLeave(deviceId = selfId.value, reason = ReasonCode.OK.asWire()))
    }

    // ---- controls: anyone in the room ------------------------------------------------

    fun play() = command(CommandAction.PLAY)

    fun pause() = command(CommandAction.PAUSE)

    fun seekTo(positionMs: Long) = command(CommandAction.SEEK, positionMs = positionMs.coerceAtLeast(0L))

    fun setRate(rate: Float) = command(CommandAction.SET_RATE, rate = rate.toDouble())

    private fun command(action: CommandAction, positionMs: Long = 0L, rate: Double = 1.0) {
        val room = _state.value.room ?: return
        if (room.isHost) {
            hostIssue(action, positionMs, rate)
        } else {
            // A request: the host sequences it and sends it back to everyone, this phone included.
            hub.sendTo(
                room.hostId,
                EnvelopeBody.RoomCommand(
                    term = room.timeline.term,
                    commandSeq = 0,
                    issuedBy = selfId.value,
                    action = action.asWire(),
                    positionMs = positionMs,
                    rate = rate.toFloat(),
                ),
            )
        }
    }

    /** Leaves (or, for the host, ends) the room this phone is in. */
    fun leaveRoom(announce: Boolean = true) {
        val room = _state.value.room ?: return
        if (announce) {
            val leave = EnvelopeBody.RoomLeave(deviceId = selfId.value, reason = ReasonCode.OK.asWire())
            if (room.isHost) broadcast(leave) else hub.sendTo(room.hostId, leave)
        }
        loop?.cancel()
        loop = null
        synchronized(lock) {
            sequencer = null
            members.clear()
        }
        _state.update { it.copy(room = null) }
    }

    fun consumeEvent() = _state.update { it.copy(event = null) }

    // ---- wire -------------------------------------------------------------------------

    private fun onMessage(from: DeviceId, body: EnvelopeBody, receivedNs: Long) {
        when (body) {
            is EnvelopeBody.Pong -> onPong(from, body, receivedNs)
            is EnvelopeBody.RoomInvite -> onInvite(from, body)
            is EnvelopeBody.RoomJoin -> onJoin(from, body)
            is EnvelopeBody.RoomState -> onRoomState(from, body)
            is EnvelopeBody.RoomCommand -> onCommand(from, body)
            is EnvelopeBody.RoomMemberState -> onMemberState(from, body)
            is EnvelopeBody.RoomLeave -> onLeave(from, body)
            else -> Unit
        }
    }

    private fun onInvite(from: DeviceId, body: EnvelopeBody.RoomInvite) {
        val summary = body.summary
        val mediaId = runCatching { MediaId.parse(summary.mediaId) }.getOrNull() ?: return
        val sourceId = runCatching { DeviceId.parse(summary.sourceDeviceId) }.getOrNull() ?: return
        if (_state.value.room?.roomId == summary.roomId) return
        val invite = Invite(
            roomId = summary.roomId,
            hostId = from,
            hostName = hub.nameOf(from),
            title = summary.title.ifBlank { "a film" },
            mediaId = mediaId,
            sourceId = sourceId,
            receivedAtMs = System.currentTimeMillis(),
        )
        _state.update { state ->
            state.copy(
                invites = state.invites.filterNot { it.roomId == invite.roomId } + invite,
                event = "${invite.hostName} invited you to watch ${invite.title}",
                eventSeq = state.eventSeq + 1,
            )
        }
    }

    private fun onJoin(from: DeviceId, body: EnvelopeBody.RoomJoin) {
        val room = _state.value.room?.takeIf { it.isHost && it.roomId == body.roomId }
        if (room == null) {
            // The room is gone: say so, so the member is not left waiting on nothing.
            hub.sendTo(from, EnvelopeBody.RoomLeave(deviceId = selfId.value, reason = ReasonCode.ROOM_NOT_FOUND.asWire()))
            return
        }
        synchronized(lock) {
            members[from.value] = MemberView(from, hub.nameOf(from), MemberState.JOINING, 0, isHost = false, isSelf = false)
        }
        publishMembers()
        _state.update { it.copy(event = "${hub.nameOf(from)} joined", eventSeq = it.eventSeq + 1) }
        broadcast(roomStateWire())
    }

    private fun onRoomState(from: DeviceId, body: EnvelopeBody.RoomState) {
        val room = _state.value.room ?: return
        if (room.isHost || from != room.hostId || body.summary.roomId != room.roomId) return
        val incoming = RoomState(
            roomId = runCatching { RoomId.parse(body.summary.roomId) }.getOrNull(),
            term = body.term,
            commandSeq = body.commandSeq,
            playing = body.playing,
            anchorPositionMs = body.anchorPositionMs,
            anchorAtHostNs = body.anchorAtHostNs,
            rate = body.rate.toDouble().takeIf { it > 0.0 } ?: 1.0,
            mediaId = room.mediaId,
        )
        val members = body.members.mapNotNull { member ->
            val id = runCatching { DeviceId.parse(member.deviceId) }.getOrNull() ?: return@mapNotNull null
            MemberView(
                deviceId = id,
                name = member.displayName.ifBlank { hub.nameOf(id) },
                state = member.state.value,
                driftMs = member.driftMs,
                isHost = id == room.hostId,
                isSelf = id == selfId,
            )
        }
        _state.update { state ->
            val current = state.room ?: return@update state
            // A snapshot never rolls the timeline back: a command that arrived first is newer.
            val adopt = incoming.term > current.timeline.term ||
                (incoming.term == current.timeline.term && incoming.commandSeq >= current.timeline.commandSeq)
            state.copy(
                room = current.copy(
                    timeline = if (adopt) incoming else current.timeline,
                    effectiveAtLocalNs = if (adopt) hostToLocal(incoming.anchorAtHostNs, false) else current.effectiveAtLocalNs,
                    members = members,
                ),
            )
        }
    }

    private fun onCommand(from: DeviceId, body: EnvelopeBody.RoomCommand) {
        val room = _state.value.room ?: return
        val action = body.action.value
        if (room.isHost) {
            // A member's request: everyone may control the room.
            if (body.commandSeq != 0L) return
            if (members[from.value] == null) return
            hostIssue(action, body.positionMs, body.rate.toDouble().takeIf { it > 0.0 } ?: 1.0, issuedBy = from)
            return
        }
        if (from != room.hostId) return
        val command = RoomCommand(
            term = body.term,
            seq = body.commandSeq,
            issuedBy = runCatching { DeviceId.parse(body.issuedBy) }.getOrDefault(from),
            action = action,
            positionMs = body.positionMs,
            rate = body.rate.toDouble().takeIf { it > 0.0 } ?: 1.0,
            effectiveAtHostNs = body.effectiveAtHostNs,
        )
        when (val outcome = RoomMath.apply(room.timeline, command)) {
            is ApplyOutcome.Applied -> _state.update { state ->
                val current = state.room ?: return@update state
                val who = if (command.issuedBy == selfId) null else hub.nameOf(command.issuedBy)
                state.copy(
                    room = current.copy(
                        timeline = outcome.state.copy(mediaId = current.mediaId),
                        effectiveAtLocalNs = hostToLocal(command.effectiveAtHostNs, false),
                    ),
                    event = who?.let { "$it ${describe(action)}" } ?: state.event,
                    eventSeq = if (who != null) state.eventSeq + 1 else state.eventSeq,
                )
            }
            is ApplyOutcome.Rejected -> Log.d(TAG, "room: command refused ${outcome.reason}")
        }
    }

    private fun onMemberState(from: DeviceId, body: EnvelopeBody.RoomMemberState) {
        if (_state.value.room?.isHost != true) return
        synchronized(lock) {
            val existing = members[from.value] ?: return
            members[from.value] = existing.copy(state = body.state.value, driftMs = body.driftMs)
        }
        publishMembers()
    }

    private fun onLeave(from: DeviceId, body: EnvelopeBody.RoomLeave) {
        val room = _state.value.room
        // An invite whose host gave up.
        _state.update { state -> state.copy(invites = state.invites.filterNot { it.hostId == from }) }
        if (room == null) return
        if (!room.isHost && from == room.hostId) {
            leaveRoom(announce = false)
            val why = if (body.reason.value == ReasonCode.ROOM_NOT_FOUND) "That room has already ended" else "${hub.nameOf(from)} ended the room"
            _state.update { it.copy(event = why, eventSeq = it.eventSeq + 1) }
            return
        }
        if (room.isHost) {
            synchronized(lock) { members.remove(from.value) }
            publishMembers()
            _state.update { it.copy(event = "${hub.nameOf(from)} left the room", eventSeq = it.eventSeq + 1) }
            broadcast(roomStateWire())
        }
    }

    private fun onLink(peer: DeviceId, up: Boolean) {
        val room = _state.value.room ?: return
        if (room.isHost) {
            synchronized(lock) {
                val member = members[peer.value] ?: return
                members[peer.value] = member.copy(state = if (up) MemberState.JOINING else MemberState.RECONNECTING)
            }
            publishMembers()
            if (up) hub.sendTo(peer, roomStateWire())
        } else if (peer == room.hostId && up) {
            // Back after a drop: ask in again, and resync the clock from scratch.
            hub.sendTo(peer, EnvelopeBody.RoomJoin(roomId = room.roomId, deviceId = selfId.value))
            scope.launch { burst(Cinemesh.CLOCK_SAMPLES_AT_JOIN) }
        }
    }

    // ---- clock sync -------------------------------------------------------------------

    private fun onPong(from: DeviceId, body: EnvelopeBody.Pong, receivedNs: Long) {
        val room = _state.value.room ?: return
        if (room.isHost || from != room.hostId) return
        synchronized(lock) {
            clock.onSample(ClockSample(sentNs = body.t1Ns, peerRecvNs = body.t2Ns, peerSendNs = body.t3Ns, receivedNs = receivedNs))
        }
    }

    private suspend fun burst(samples: Int) {
        val room = _state.value.room ?: return
        if (room.isHost) return
        repeat(samples) {
            hub.sendTo(room.hostId, EnvelopeBody.Ping(t1Ns = System.nanoTime()))
            delay(PING_SPACING_MS)
        }
        delay(BURST_SETTLE_MS)
        val outcome = synchronized(lock) { clock.endBurst() }
        if (outcome !is BurstOutcome.NoUsableSamples) {
            _state.update { state ->
                val current = state.room ?: return@update state
                state.copy(
                    room = current.copy(
                        clockReady = true,
                        // The anchor's local moment moves with the offset estimate.
                        effectiveAtLocalNs = clock.peerToLocal(current.timeline.anchorAtHostNs),
                    ),
                )
            }
        }
    }

    private fun startLoop() {
        loop?.cancel()
        loop = scope.launch {
            var tick = 0L
            if (_state.value.room?.isHost == false) {
                // Fast first sync; repeat until one burst lands, the room is useless without it.
                while (isActive && _state.value.room?.clockReady == false) {
                    burst(Cinemesh.CLOCK_SAMPLES_AT_JOIN)
                }
            }
            while (isActive) {
                delay(LOOP_MS)
                tick += LOOP_MS
                val room = _state.value.room ?: break
                if (room.isHost) {
                    synchronized(lock) {
                        members[selfId.value]?.let { members[selfId.value] = it.copy(state = localState, driftMs = 0) }
                    }
                    publishMembers()
                    if (tick % Cinemesh.TIMELINE_BROADCAST_MS == 0L) broadcast(roomStateWire())
                } else {
                    hub.sendTo(
                        room.hostId,
                        EnvelopeBody.RoomMemberState(
                            deviceId = selfId.value,
                            state = localState.asWire(),
                            driftMs = localDriftMs,
                        ),
                    )
                    if (tick % Cinemesh.CLOCK_SAMPLES_PERIOD_MS == 0L) burst(Cinemesh.CLOCK_SAMPLES_PERIODIC + 2)
                }
            }
        }
    }

    // ---- helpers ----------------------------------------------------------------------

    private fun broadcast(body: EnvelopeBody) {
        val targets = synchronized(lock) { members.keys.filter { it != selfId.value } }
        targets.forEach { id -> runCatching { hub.sendTo(DeviceId.parse(id), body) } }
    }

    private fun memberList(): List<MemberView> = synchronized(lock) { members.values.toList() }

    private fun publishMembers() {
        val list = memberList()
        _state.update { state -> state.copy(room = state.room?.copy(members = list)) }
    }

    private fun summaryOf(room: Room) = RoomSummary(
        roomId = room.roomId,
        title = room.title,
        mediaId = room.mediaId.value,
        sourceDeviceId = room.sourceId.value,
        hostDeviceId = room.hostId.value,
        createdEpochMs = System.currentTimeMillis(),
        guestCount = memberList().size,
    )

    private fun roomStateWire(): EnvelopeBody.RoomState {
        val room = _state.value.room ?: return EnvelopeBody.RoomState()
        val timeline = synchronized(lock) { sequencer?.state } ?: room.timeline
        return EnvelopeBody.RoomState(
            summary = summaryOf(room),
            term = timeline.term,
            anchorPositionMs = timeline.anchorPositionMs,
            anchorAtHostNs = timeline.anchorAtHostNs,
            playing = timeline.playing,
            rate = timeline.rate.toFloat(),
            commandSeq = timeline.commandSeq,
            members = memberList().map { member ->
                Member(
                    deviceId = member.deviceId.value,
                    displayName = member.name,
                    state = member.state.asWire(),
                    canControl = true,
                    driftMs = member.driftMs,
                )
            },
        )
    }

    private fun RoomCommand.toWire() = EnvelopeBody.RoomCommand(
        term = term,
        commandSeq = seq,
        issuedBy = issuedBy.value,
        action = action.asWire(),
        positionMs = positionMs,
        rate = rate.toFloat(),
        effectiveAtHostNs = effectiveAtHostNs,
    )

    private fun describe(action: CommandAction) = when (action) {
        CommandAction.PLAY -> "pressed play"
        CommandAction.PAUSE -> "paused"
        CommandAction.SEEK -> "jumped"
        CommandAction.SET_RATE -> "changed the speed"
        else -> "changed the room"
    }

    private companion object {
        const val TAG = "CineMesh"
        const val LOOP_MS = 1_000L
        const val PING_SPACING_MS = 40L
        const val BURST_SETTLE_MS = 400L

        /** Busy home Wi-Fi often sits above the contract's 100 ms; a looser filter still converges. */
        const val MAX_RTT_NS = 250L * 1_000_000L
    }
}
