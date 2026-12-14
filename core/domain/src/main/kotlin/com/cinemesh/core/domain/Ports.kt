package com.cinemesh.core.domain

import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import kotlinx.coroutines.flow.StateFlow

/**
 * The ports the UI talks to. Implementations live in `core:*` modules and are bound in `:app`,
 * which is the only module allowed to know both sides (docs/01-module-map.md).
 *
 * Every one of them exposes state as a `StateFlow` so a screen can be a pure function of it,
 * and every mutating call is `suspend` and cancellable.
 */

interface LibraryRepository {
    val state: StateFlow<LibraryState>

    /** The folders this phone was given, newest first, with their published state. */
    val folders: StateFlow<List<SharedFolder>>

    /** Re-scans local folders and re-merges what peers advertise. Safe to call while idle. */
    suspend fun refresh()

    /**
     * A peer's catalogue arrived or went away: re-read the merged grid.
     *
     * Separate from [refresh] on purpose. A refresh re-scans every granted folder and costs a
     * filesystem walk; a catalogue page costs one query, and the grid has to change the moment a
     * friend's phone appears or leaves.
     */
    fun onPeersChanged()

    /**
     * Takes a folder the user picked in the system picker, as a persisted tree uri, and scans it.
     *
     * The grant itself is taken by the caller, because only the activity that launched the picker
     * can hold it; the port's job starts at the uri.
     */
    suspend fun addFolder(treeUri: String)

    /**
     * Publishes or withdraws one title (requirements L6).
     *
     * Withdrawing hides it from every peer — it stops being advertised, an open stream is cut, and
     * the next request is refused — while leaving it in this phone's own library, where it is
     * still the owner's film to watch.
     */
    suspend fun setTitleShared(mediaId: MediaId, shared: Boolean)

    /** Publishes or withdraws every title in one folder, except the ones pinned by hand. */
    suspend fun setFolderShared(treeUri: String, shared: Boolean)

    /**
     * Forgets a folder: its titles leave the library and lose their grants, and the rows are
     * tombstoned so that re-adding the folder re-adopts them with their ids and history intact.
     */
    suspend fun removeFolder(treeUri: String)

    /** Local player only: remembers where the user stopped (requirements S4). */
    suspend fun recordProgress(mediaId: MediaId, positionMs: Long)

    suspend fun clearProgress(mediaId: MediaId)
}

/** Who is in the group, and what are they doing. Two screens read this: Devices and Together. */
interface GroupRepository {
    val state: StateFlow<GroupState>

    suspend fun startGroup(displayName: String)

    /** [host] is the address typed on the join sheet; null means "find it with discovery". */
    suspend fun joinWithCode(code: String, host: String? = null)

    /**
     * The host's answer to a phone that is waiting at the join leg. An admission is a decision the
     * user makes after reading the device's name and address and comparing the digits, never a
     * dismissal of a notification (contract section 5.3).
     */
    suspend fun answerJoin(approved: Boolean)

    suspend fun leave()

    /**
     * Joins from a scanned invite (`cinemesh://join?...`): the code, the host's address and its
     * certificate pin in one go, so nothing is typed and the TLS session is pinned from the start.
     */
    suspend fun joinWithLink(link: String) {
        throw UnsupportedOperationException("this build cannot join from a link")
    }

    /** Takes a phone out of the group for everyone; it has to be invited again to come back. */
    suspend fun removePeer(deviceId: DeviceId) = Unit
}

data class GroupState(
    val joined: Boolean = false,
    val groupName: String? = null,
    val selfName: String = "This phone",
    val peers: List<PeerSummary> = emptyList(),
    /**
     * The six digits this phone is currently handing out, or `null` when it is not the one admitting
     * devices. It is a short-lived secret, so it lives in the state that already refreshes, not in a
     * field the screen caches.
     */
    val inviteCode: String? = null,
    /** The same invitation as a link the QR code carries; null when [inviteCode] is. */
    val inviteLink: String? = null,
    /**
     * A phone waiting for this one's answer, or `null` when nobody is. It arrives before the proof is
     * verified, which is deliberate: the host reads the name, the address and the digits, and the tap
     * is what admits the device (contract section 5.1).
     */
    val pendingJoin: JoinRequest? = null,
    /**
     * The six digits the *joining* phone shows while it waits. Recomputed independently on both
     * phones from the same transcript, so a relay produces two different values and the human
     * comparison is what catches it (contract section 5.2).
     */
    val joinDigits: String? = null,
) {
    val othersOnline: Int get() = peers.count { it.online }
    val others: List<PeerSummary> get() = peers.filterNot { it.isSelf }
}

/** One attempt to join this phone's group, as the host screen needs to draw it. */
data class JoinRequest(
    val deviceId: DeviceId,
    val displayName: String,
    val address: String,
    val code: String,
)

data class PeerSummary(
    val deviceId: DeviceId,
    val displayName: String,
    val online: Boolean,
    val isSelf: Boolean = false,
    val sharing: Boolean = false,
    val streamsServed: Int = 0,
    val batteryPct: Int? = null,
    val sharedTitleCount: Int = 0,
    val lastSeenMs: Long = 0L,
)

/** What this phone is serving right now, for the sharing panel and the persistent indicator (M1). */
interface SharingController {
    val state: StateFlow<SharingState>

    suspend fun start()

    suspend fun stop()

    /** Owner action: end one viewer's stream (M2). */
    suspend fun stopStream(streamId: String)

    /** Owner action: end every stream and stop advertising (M2). */
    suspend fun stopEverything()
}

data class SharingState(
    val enabled: Boolean = false,
    val sharedFolderCount: Int = 0,
    val activeStreams: Int = 0,
    val uploadingKbps: Int = 0,
    val batteryPct: Int? = null,
    val lowBatteryStopPct: Int = 10,
) {
    /** The small always-visible indicator of requirements section 10. */
    val shouldShowIndicator: Boolean get() = enabled && sharedFolderCount > 0
}
