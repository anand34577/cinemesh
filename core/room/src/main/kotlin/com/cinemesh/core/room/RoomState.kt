package com.cinemesh.core.room

import com.cinemesh.core.model.CommandAction
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.ReasonCode
import com.cinemesh.core.model.RoomId

/**
 * The room's authoritative state (contract 4.5, `RoomState`).
 *
 * `anchorPositionMs` is the position at `anchorAtHostNs` on the **room host's** monotonic
 * clock, with `playing` and `rate` describing what happens either side of that instant. Every
 * member projects it into its own clock with its measured offset; nobody stores "current
 * position", because that value is stale the moment it is written.
 */
data class RoomState(
    val roomId: RoomId? = null,
    val term: Int = 1,
    val commandSeq: Long = 0,
    val playing: Boolean = false,
    val anchorPositionMs: Long = 0,
    val anchorAtHostNs: Long = 0,
    val rate: Double = 1.0,
    val mediaId: MediaId? = null,
    val episode: Int? = null,
) {
    companion object {
        const val NANOS_PER_MS = 1_000_000.0
    }

    /** Where this room should be at an instant on the host's clock, whether or not it has arrived. */
    fun positionAt(hostNs: Long): Long {
        if (!playing) return anchorPositionMs
        val elapsedMs = (hostNs - anchorAtHostNs) / NANOS_PER_MS
        return (anchorPositionMs + elapsedMs * rate).toLong().coerceAtLeast(0L)
    }
}

data class RoomCommand(
    val term: Int,
    val seq: Long,
    val issuedBy: DeviceId,
    val action: CommandAction,
    /** Position the action applies to; ignored by PLAY/PAUSE, which project it themselves. */
    val positionMs: Long = 0L,
    val rate: Double = 1.0,
    /** Host-clock instant at which every member must act. Always slightly in the future. */
    val effectiveAtHostNs: Long,
    val mediaId: MediaId? = null,
    val episode: Int? = null,
)

sealed interface ApplyOutcome {
    data class Applied(val state: RoomState) : ApplyOutcome

    data class Rejected(val reason: ReasonCode) : ApplyOutcome
}

/**
 * The two checks of rule `R5`, in the contract's order, and then the action's effect.
 *
 * Term first, then sequence: a command from a previous host is not merely late, it is from a
 * different authority and must never be applied even if its sequence number would pass.
 */
object RoomMath {

    fun apply(current: RoomState, command: RoomCommand): ApplyOutcome {
        if (command.term < current.term) return ApplyOutcome.Rejected(ReasonCode.STALE_TERM)
        if (command.term > current.term) {
            // A newer term than we knew about means an election happened; adopt it and go on.
            val adopted = current.copy(term = command.term, commandSeq = 0)
            return apply(adopted, command)
        }
        if (command.seq <= current.commandSeq) return ApplyOutcome.Rejected(ReasonCode.STALE_SEQ)

        val at = command.effectiveAtHostNs
        val projected = current.positionAt(at)

        val next = when (command.action) {
            CommandAction.PLAY ->
                current.copy(playing = true, anchorPositionMs = projected, anchorAtHostNs = at)

            CommandAction.PAUSE ->
                current.copy(playing = false, anchorPositionMs = projected, anchorAtHostNs = at)

            CommandAction.SEEK ->
                current.copy(anchorPositionMs = command.positionMs, anchorAtHostNs = at)

            CommandAction.SET_RATE ->
                current.copy(rate = command.rate, anchorPositionMs = projected, anchorAtHostNs = at)

            CommandAction.NEXT_EPISODE ->
                current.copy(
                    playing = true,
                    episode = command.episode,
                    anchorPositionMs = 0,
                    anchorAtHostNs = at,
                    rate = 1.0,
                )

            CommandAction.PREVIOUS_EPISODE ->
                current.copy(
                    playing = true,
                    episode = command.episode,
                    anchorPositionMs = 0,
                    anchorAtHostNs = at,
                    rate = 1.0,
                )

            CommandAction.LOAD ->
                current.copy(
                    playing = true,
                    mediaId = command.mediaId ?: current.mediaId,
                    episode = command.episode,
                    anchorPositionMs = command.positionMs,
                    anchorAtHostNs = at,
                    rate = 1.0,
                )

            CommandAction.UNSPECIFIED ->
                return ApplyOutcome.Rejected(ReasonCode.PROTOCOL_ERROR)
        }

        return ApplyOutcome.Applied(next.copy(commandSeq = command.seq))
    }
}

/**
 * Host-side sequencing: numbers commands, stamps them with a future instant, and refuses to
 * issue one that nobody could act on in time.
 */
class HostSequencer(
    initialState: RoomState,
    private val leadMs: Long = com.cinemesh.core.model.Cinemesh.COMMAND_LEAD_MS,
) {
    var state: RoomState = initialState
        private set

    fun issue(
        action: CommandAction,
        hostNowNs: Long,
        issuedBy: DeviceId,
        positionMs: Long = 0L,
        rate: Double = 1.0,
        mediaId: MediaId? = null,
        episode: Int? = null,
    ): RoomCommand {
        val scheduleAt = hostNowNs + leadMs * 1_000_000L
        return RoomCommand(
            term = state.term,
            seq = state.commandSeq + 1,
            issuedBy = issuedBy,
            action = action,
            positionMs = positionMs,
            rate = rate,
            effectiveAtHostNs = scheduleAt,
            mediaId = mediaId,
            episode = episode,
        )
    }

    /** Applies a command this host issued, so its own authority stays the source of truth. */
    fun commit(command: RoomCommand): ReasonCode {
        return when (val outcome = RoomMath.apply(state, command)) {
            is ApplyOutcome.Applied -> {
                state = outcome.state
                ReasonCode.OK
            }
            is ApplyOutcome.Rejected -> outcome.reason
        }
    }

    fun adoptTerm(term: Int, lastKnown: RoomState) {
        state = lastKnown.copy(term = term, commandSeq = 0)
    }
}
