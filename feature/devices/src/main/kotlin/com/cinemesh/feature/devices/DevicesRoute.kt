package com.cinemesh.feature.devices

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.domain.GroupRepository
import com.cinemesh.core.domain.SharingController
import com.cinemesh.core.model.Cinemesh
import kotlinx.coroutines.launch

/**
 * The thin edge of Devices: two flows in, state and callbacks out.
 *
 * Joining and starting are suspending calls on the ports, so the work happens here on the screen's
 * scope. A refusal from the group port is turned into a sentence under the code field, because a
 * failure has to say what to do next (contract R8).
 */
@Composable
fun DevicesRoute(
    groupRepository: GroupRepository,
    sharingController: SharingController,
    localNetworkBlocked: Boolean = false,
    onAllowLocalNetwork: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onTabSelected: (Tab) -> Unit = {},
    /** Opens a QR scanner and hands back whatever it read, or null when the user backed out. */
    scanQr: ((String?) -> Unit) -> Unit = {},
    /** A `cinemesh://join` link the app was opened with; joined once, then [onLinkConsumed]. */
    incomingLink: String? = null,
    onLinkConsumed: () -> Unit = {},
) {
    val group by groupRepository.state.collectAsStateWithLifecycle()
    val sharing by sharingController.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var nameDraft by remember { mutableStateOf(group.selfName) }
    var joinCode by remember { mutableStateOf("") }
    var joinHost by remember { mutableStateOf("") }
    var joinError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<DeviceConfirm?>(null) }
    var removing by remember { mutableStateOf<com.cinemesh.core.domain.PeerSummary?>(null) }

    fun joinLink(link: String) {
        if (busy) return
        busy = true
        joinError = null
        scope.launch {
            try {
                groupRepository.joinWithLink(link)
                joinError = null
            } catch (refusal: Exception) {
                joinError = refusal.message?.takeIf { it.isNotBlank() }
                    ?: "That QR code didn't work. Make sure both phones are on the same Wi-Fi."
            } finally {
                busy = false
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(incomingLink) {
        val link = incomingLink ?: return@LaunchedEffect
        onLinkConsumed()
        if (!group.joined) joinLink(link) else joinError = "You're already in a group. Leave it first to join another."
    }

    // Re-read the clock whenever the group changes, so "seen 11 minutes ago" is measured from now
    // rather than from whenever this screen was first opened. No ticker: nothing here counts up.
    val now = remember(group) { System.currentTimeMillis() }

    DevicesScreen(
        state = DevicesUiState(
            group = group,
            sharing = sharing,
            nameDraft = nameDraft,
            joinCode = joinCode,
            joinHost = joinHost,
            inviteCode = group.inviteCode,
            joinError = joinError,
            localNetworkBlocked = localNetworkBlocked,
            busy = busy,
            nowMs = now,
            confirm = confirm,
            removing = removing,
        ),
        onScanQr = { scanQr { text -> if (text != null) joinLink(text) } },
        onAskRemove = { peer -> removing = peer },
        onRemove = { peer ->
            removing = null
            scope.launch { groupRepository.removePeer(peer.deviceId) }
        },
        onNameChange = { typed -> nameDraft = typed.take(32) },
        onStartGroup = {
            if (nameDraft.isNotBlank() && !busy) {
                busy = true
                scope.launch {
                    try {
                        groupRepository.startGroup(nameDraft.trim())
                    } finally {
                        busy = false
                    }
                }
            }
        },
        onJoinCodeChange = { typed ->
            joinCode = typed.filter { it.isDigit() }.take(Cinemesh.SAS_DIGITS)
            joinError = null
        },
        onJoinHostChange = { typed ->
            joinHost = typed.take(64)
            joinError = null
        },
        onJoin = {
            if (joinCode.length == Cinemesh.SAS_DIGITS && !busy) {
                busy = true
                // A new attempt starts clean: an old failure must not sit on screen while this
                // phone is waiting for the other one to approve it.
                joinError = null
                scope.launch {
                    try {
                        groupRepository.joinWithCode(joinCode, joinHost.takeIf { it.isNotBlank() })
                        joinCode = ""
                        joinError = null
                    } catch (refusal: Exception) {
                        // The group port reports a refusal by throwing, and its message is the one
                        // the user can act on: a bad address, no host nearby, a stale code.
                        joinError = refusal.message?.takeIf { it.isNotBlank() }
                            ?: "That code didn't work. Check the six digits, and that both " +
                            "phones are on the same Wi-Fi."
                    } finally {
                        busy = false
                    }
                }
            }
        },
        onAnswerJoin = { approved -> scope.launch { groupRepository.answerJoin(approved) } },
        onAllowLocalNetwork = onAllowLocalNetwork,
        onLeave = {
            confirm = null
            scope.launch { groupRepository.leave() }
        },
        onStartSharing = { scope.launch { sharingController.start() } },
        onStopSharing = {
            confirm = null
            scope.launch { sharingController.stop() }
        },
        onStopEverything = {
            confirm = null
            scope.launch { sharingController.stopEverything() }
        },
        onAskConfirm = { action -> confirm = action },
        onDismissConfirm = {
            confirm = null
            removing = null
        },
        onSettings = onOpenSettings,
        onTabSelected = onTabSelected,
    )
}
