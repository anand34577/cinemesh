package com.cinemesh.feature.devices

import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.PeerSummary
import com.cinemesh.core.domain.SharingState
import com.cinemesh.core.model.Cinemesh

/** A destructive action waiting for a second tap, shown in the action sheet. */
enum class DeviceConfirm { STOP_SHARING, STOP_EVERYTHING, LEAVE_GROUP }

/**
 * Everything the devices screen draws.
 *
 * @param nameDraft the name this phone will appear as; empty until the user types one.
 * @param joinCode six digits, digits only.
 * @param joinError set when joining was refused, so the field can say why under itself.
 * @param nowMs read once per group change, which is what "seen 11 minutes ago" is measured from.
 *   No ticker: a peer list does not need to count seconds, it needs to be right when it changes.
 */
data class DevicesUiState(
    val group: GroupState = GroupState(),
    val sharing: SharingState = SharingState(),
    val nameDraft: String = "",
    val joinCode: String = "",
    /**
     * The host's address, typed only when discovery found nothing. Multicast never crosses a NAT
     * or a network that isolates its clients, so the escape hatch has to exist.
     */
    val joinHost: String = "",
    /** The digits this phone is handing out, from the group port. Null when it is not hosting. */
    val inviteCode: String? = null,
    val joinError: String? = null,
    /**
     * True when the OS is holding back local-network traffic and the user has not allowed it yet.
     * Nothing on this screen can work in that state, so it says so instead of failing at a socket.
     */
    val localNetworkBlocked: Boolean = false,
    val busy: Boolean = false,
    val nowMs: Long = 0L,
    val confirm: DeviceConfirm? = null,
    /** A friend waiting for the second tap that removes them from the group. */
    val removing: PeerSummary? = null,
)

/** The host's own address, read off the invite link, for typing on a phone with no camera. */
fun DevicesUiState.inviteAddress(): String? =
    group.inviteLink?.let { com.cinemesh.core.domain.InviteLink.parse(it)?.host }

/** The phone's own row in the peer list, if the repository reports one. */
fun DevicesUiState.selfPeer(): PeerSummary? = group.peers.firstOrNull { it.isSelf }

/** Everyone except this phone, as a person thinks of "who is here". */
fun DevicesUiState.others(): List<PeerSummary> = group.peers.filterNot { it.isSelf }

fun DevicesUiState.peersHere(): Int = group.peers.count { it.online }

/** One line under the title. Says the interesting number first. */
fun DevicesUiState.subtitle(): String = when {
    !group.joined -> "Not in a group yet"
    group.peers.isEmpty() -> "No phones have checked in yet"
    else -> "${peersHere()} of ${group.peers.size} phones here"
}

fun DevicesUiState.groupTitle(): String = if (group.joined) {
    // The group id is a random identifier, not a name anyone chose: never show it as a title.
    when (val friends = others().size) {
        0 -> "Your group"
        1 -> "You and 1 friend"
        else -> "You and $friends friends"
    }
} else {
    "You're on your own"
}

fun DevicesUiState.groupBody(): String = if (group.joined) {
    "Everyone listed can share a folder and watch from each other's phones. " +
        "You can be in one group at a time."
} else {
    "Start a group and friends join by scanning its QR code (or typing the six digits), " +
        "or join a friend's group the same way. Phones have to be on the same Wi-Fi."
}

/** The invite code grouped for reading aloud: `123 456`, never `123456`. */
fun DevicesUiState.inviteCodeSpoken(): String? = digitsSpoken(inviteCode)

/** The digits the joining phone shows while the host decides. */
fun DevicesUiState.joinDigitsSpoken(): String? = digitsSpoken(group.joinDigits)

/** The digits the host shows for the phone asking to be let in. */
fun DevicesUiState.approvalCodeSpoken(): String? = digitsSpoken(group.pendingJoin?.code)

/** Six digits grouped for reading aloud: `123 456`, never `123456`. */
fun digitsSpoken(digits: String?): String? = digits
    ?.takeIf { it.length == Cinemesh.SAS_DIGITS }
    ?.let { six -> six.substring(0, 3) + " " + six.substring(3) }

/** True while this phone has shown its digits and is still waiting on the host's answer. */
fun DevicesUiState.waitingForHost(): Boolean = busy && !group.joined && group.joinDigits != null

/** The code is complete when it has the six digits the contract fixes for pairing. */
fun DevicesUiState.joinCodeComplete(): Boolean = joinCode.length == Cinemesh.SAS_DIGITS

/** How many more phones the group has room for, from the protocol's own limit. */
fun DevicesUiState.roomForMore(): Int = (Cinemesh.MAX_PEERS - group.peers.size).coerceAtLeast(0)

/** Whether this phone can still take another viewer, used by the sharing panel's honest line. */
fun DevicesUiState.streamCapacityLeft(): Int =
    (Cinemesh.MAX_STREAMS_PER_SOURCE - sharing.activeStreams).coerceAtLeast(0)
