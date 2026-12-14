package com.cinemesh.feature.devices

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cinemesh.core.designsystem.component.ActionButton
import com.cinemesh.core.designsystem.component.ActionSheet
import com.cinemesh.core.designsystem.component.ActionTone
import com.cinemesh.core.designsystem.component.BottomNav
import com.cinemesh.core.designsystem.component.Hairline
import com.cinemesh.core.designsystem.component.MetaRow
import com.cinemesh.core.designsystem.component.Panel
import com.cinemesh.core.designsystem.component.Pill
import com.cinemesh.core.designsystem.component.SectionHeader
import com.cinemesh.core.designsystem.component.SheetAction
import com.cinemesh.core.designsystem.component.SharingIndicator
import com.cinemesh.core.designsystem.component.StatusDot
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.designsystem.component.TopBar
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.designsystem.theme.Tone
import com.cinemesh.core.domain.JoinRequest
import com.cinemesh.core.domain.PeerSummary
import com.cinemesh.core.model.Cinemesh

/**
 * Devices: who is in the group, how to get in or out, and what this phone is currently serving.
 *
 * Stateless. The screen owns no repository and no timer; everything it shows arrives in
 * [DevicesUiState] and every button reports upward. Destructive actions never fire from a tap on
 * the panel: they ask once, in the sheet.
 *
 * TODO: three things the ports do not expose yet, and the UI is honest about all three -
 * `GroupState` carries no pairing ticket, so this phone cannot show a join QR or a code to hand
 * out; `SharingState` reports a stream count but no per-stream identities, so the owner cannot
 * end one named viewer (SharingController.stopStream has no id to pass); and there is no setter
 * for the low-battery threshold, so that row only reports Cinemesh.LOW_BATTERY_STOP_PCT.
 */
@Composable
fun DevicesScreen(
    state: DevicesUiState,
    onNameChange: (String) -> Unit,
    onStartGroup: () -> Unit,
    onJoinCodeChange: (String) -> Unit,
    onJoinHostChange: (String) -> Unit,
    onJoin: () -> Unit,
    onAnswerJoin: (Boolean) -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onLeave: () -> Unit,
    onStartSharing: () -> Unit,
    onStopSharing: () -> Unit,
    onStopEverything: () -> Unit,
    onAskConfirm: (DeviceConfirm) -> Unit,
    onDismissConfirm: () -> Unit,
    onSettings: () -> Unit,
    onTabSelected: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    onScanQr: () -> Unit = {},
    onAskRemove: (PeerSummary) -> Unit = {},
    onRemove: (PeerSummary) -> Unit = {},
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        TopBar(
            title = "Friends",
            eyebrow = if (state.group.joined) "Group" else "CineMesh",
            subtitle = state.subtitle(),
            onSettings = onSettings,
            settingsContentDescription = "Settings",
        )
        if (state.sharing.shouldShowIndicator) {
            SharingIndicator(
                folderCount = state.sharing.sharedFolderCount,
                activeStreams = state.sharing.activeStreams,
                uploadingKbps = state.sharing.uploadingKbps,
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md)
                .padding(top = Spacing.md, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            if (state.localNetworkBlocked) {
                LocalNetworkCard(onAllow = onAllowLocalNetwork)
            }

            GroupCard(state = state, onLeave = { onAskConfirm(DeviceConfirm.LEAVE_GROUP) })

            // A phone is waiting at the join leg. It goes first, above everything, because it is the
            // only thing on this screen that is holding another person up.
            state.group.pendingJoin?.let { request ->
                JoinApprovalCard(
                    request = request,
                    digits = state.approvalCodeSpoken(),
                    onAnswer = onAnswerJoin,
                )
            }

            if (!state.group.joined) {
                StartGroupCard(
                    state = state,
                    onNameChange = onNameChange,
                    onStartGroup = onStartGroup,
                )
                JoinWithCodeCard(
                    state = state,
                    onJoinCodeChange = onJoinCodeChange,
                    onJoinHostChange = onJoinHostChange,
                    onJoin = onJoin,
                    onScanQr = onScanQr,
                )
            } else {
                InviteCard(state = state)
            }

            SectionHeader(
                title = "Who's here",
                supporting = when {
                    state.group.peers.isEmpty() -> "No phones have checked in yet"
                    state.others().isEmpty() -> "Only this phone so far"
                    else -> "${state.peersHere()} of ${state.group.peers.size} phones reachable right now"
                },
            )
            PeerList(state = state, onAskRemove = onAskRemove)

            SectionHeader(
                title = "Sharing from this phone",
                supporting = if (state.sharing.enabled) {
                    "Friends can stream from your folders"
                } else {
                    "Nothing is being served right now"
                },
            )
            SharingPanel(
                state = state,
                onStartSharing = onStartSharing,
                onAskConfirm = onAskConfirm,
            )
        }
        BottomNav(selected = Tab.DEVICES, onSelect = onTabSelected)
    }

    when (state.confirm) {
        DeviceConfirm.STOP_SHARING -> ActionSheet(
            title = "Stop sharing?",
            subtitle = "Friends will not be able to start anything new from this phone, " +
                "and ${state.sharing.activeStreams} stream will drop.",
            onDismiss = onDismissConfirm,
            actions = listOf(
                SheetAction(
                    label = "Stop sharing",
                    onClick = onStopSharing,
                    tone = ActionTone.DESTRUCTIVE,
                    description = "You can turn it back on whenever you like.",
                ),
            ),
        )

        DeviceConfirm.STOP_EVERYTHING -> ActionSheet(
            title = "Stop every stream?",
            subtitle = "Everything this phone is uploading ends now, and nobody can start " +
                "anything until you turn sharing back on.",
            onDismiss = onDismissConfirm,
            actions = listOf(
                SheetAction(
                    label = "Stop every stream",
                    onClick = onStopEverything,
                    tone = ActionTone.DESTRUCTIVE,
                    description = "The people watching will see a plain message, not an error.",
                ),
            ),
        )

        DeviceConfirm.LEAVE_GROUP -> ActionSheet(
            title = "Leave this group?",
            subtitle = "Your folders stop being shared, your resume positions stay on this phone, " +
                "and the room closes if you were hosting it.",
            onDismiss = onDismissConfirm,
            actions = listOf(
                SheetAction(
                    label = "Leave group",
                    onClick = onLeave,
                    tone = ActionTone.DESTRUCTIVE,
                    description = "You can join again with a code.",
                ),
            ),
        )

        null -> Unit
    }

    state.removing?.let { peer ->
        ActionSheet(
            title = "Remove ${peer.displayName}?",
            subtitle = "They stop seeing everyone's library and any stream from you ends now. " +
                "They can come back only with a new invite.",
            onDismiss = onDismissConfirm,
            actions = listOf(
                SheetAction(
                    label = "Remove from group",
                    onClick = { onRemove(peer) },
                    tone = ActionTone.DESTRUCTIVE,
                    description = "Every phone in the group forgets this one.",
                ),
            ),
        )
    }
}

@Composable
private fun GroupCard(state: DevicesUiState, onLeave: () -> Unit) {
    val palette = CineMeshTheme.colors
    Panel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Pill(
                label = if (state.group.joined) "Joined" else "Solo",
                tone = if (state.group.joined) Tone.ACCENT else Tone.NEUTRAL,
            )
        }
        Text(
            text = state.groupTitle(),
            style = CineMeshTheme.typography.headlineMedium,
            color = palette.textPrimary,
            modifier = Modifier.padding(top = Spacing.xxs),
        )
        Text(
            text = state.groupBody(),
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        if (state.group.joined) {
            Spacer(Modifier.height(Spacing.xs))
            Hairline()
            MetaRow(label = "Phones in the group", value = "${state.group.peers.size} of ${Cinemesh.MAX_PEERS}")
            MetaRow(label = "Here right now", value = "${state.peersHere()}")
            MetaRow(label = "Room for", value = "${state.roomForMore()} more")
            Spacer(Modifier.height(Spacing.xs))
            ActionButton(
                label = "Leave this group",
                onClick = onLeave,
                tone = ActionTone.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The OS is holding back the traffic this whole app is built on.
 *
 * It goes first and it says what is blocked and why, because the alternative is a join that times
 * out for five seconds and blames the network. On Android 16 and later `ACCESS_LOCAL_NETWORK` is a
 * runtime permission, denied by default, and every connection to a private address fails while it
 * is denied.
 */
@Composable
private fun LocalNetworkCard(onAllow: () -> Unit) {
    val palette = CineMeshTheme.colors
    Panel {
        Text(
            text = "Permission needed",
            style = CineMeshTheme.typography.labelSmall,
            color = palette.alert,
        )
        Text(
            text = "CineMesh can't reach phones on this Wi-Fi",
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        Text(
            text = "Android keeps local-network access behind a permission. Until it is allowed, " +
                "finding phones, joining a group and sharing folders all fail. Nothing leaves the " +
                "Wi-Fi when you allow it.",
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(Spacing.sm))
        ActionButton(
            label = "Allow local network",
            onClick = onAllow,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "If no prompt appears, allow it in Settings, Apps, CineMesh, Permissions.",
            style = CineMeshTheme.typography.bodySmall,
            color = palette.textTertiary,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }
}

@Composable
private fun StartGroupCard(
    state: DevicesUiState,
    onNameChange: (String) -> Unit,
    onStartGroup: () -> Unit,
) {
    val palette = CineMeshTheme.colors
    Panel {
        Text(
            text = "Start a group",
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        Text(
            text = "This phone keeps the group's list of who is in it. Nobody needs an account, " +
                "and nothing leaves the Wi-Fi.",
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(Spacing.sm))
        Text(
            text = "THIS PHONE SHOWS UP AS",
            style = CineMeshTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        UnderlinedField(
            value = state.nameDraft,
            onValueChange = onNameChange,
            placeholder = "Priya's Fold",
            contentDescription = "The name this phone shows to friends",
            modifier = Modifier.padding(top = Spacing.xxs),
        )
        Spacer(Modifier.height(Spacing.md))
        InviteCode(state = state)
        Spacer(Modifier.height(Spacing.md))
        ActionButton(
            label = "Start a group",
            onClick = onStartGroup,
            prominent = true,
            enabled = state.nameDraft.isNotBlank() && !state.busy && !state.localNetworkBlocked,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.nameDraft.isBlank()) {
            Text(
                text = "Give this phone a name first, so friends know whose phone it is.",
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textTertiary,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
    }
}

/**
 * The invite code this phone is handing out, or the frame a real symbol will occupy.
 *
 * The six digits are the whole admissions story: a code alone never authorises a join (the host user
 * must still approve, and both phones compare a second code afterwards), so showing them here is
 * what makes pairing possible with no camera in the build yet. A drawn fake QR would be a lie; a
 * dashed square that says what is missing is not.
 */
@Composable
private fun InviteCode(state: DevicesUiState) {
    val spoken = state.inviteCodeSpoken()
    if (spoken != null) {
        val palette = CineMeshTheme.colors
        val link = state.group.inviteLink
        if (link != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                QrCode(text = link, contentDescription = "Invite QR code")
            }
            Text(
                text = "Scan it in CineMesh (Friends → Scan QR code) or with the phone's camera.",
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs),
            )
        }
        Panel {
            Text(
                text = "Read this out",
                style = CineMeshTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
            Text(
                text = spoken,
                style = CineMeshTheme.typography.displaySmall,
                color = palette.accent,
                modifier = Modifier.padding(vertical = Spacing.xs),
            )
            Text(
                text = "No camera? Type it on the other phone, on the same Wi-Fi. Then approve that " +
                    "phone here and check the six digits match on both screens.",
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
            if (state.group.joined) {
                Spacer(Modifier.height(Spacing.xs))
                state.inviteAddress()?.let { MetaRow(label = "Address", value = it) }
                MetaRow(label = "Valid for", value = "5 minutes")
            }
        }
    } else {
        QrFrame(groupName = "this group")
    }
}

@Composable
private fun QrFrame(groupName: String?) {
    val palette = CineMeshTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.xl),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 200.dp)
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRoundRect(
                    color = palette.hairline,
                    cornerRadius = CornerRadius(12f, 12f),
                    size = Size(size.width, size.height),
                    style = Stroke(
                        width = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(9f, 9f), 0f),
                    ),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(Spacing.md),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = palette.textTertiary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = "Invite not ready",
                    style = CineMeshTheme.typography.labelSmall,
                    color = palette.textTertiary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Spacing.xxs))
                Text(
                    text = "The QR for ${groupName ?: "this group"} appears here once this phone " +
                        "can hand out a pairing ticket.",
                    style = CineMeshTheme.typography.bodySmall,
                    color = palette.textTertiary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun JoinWithCodeCard(
    state: DevicesUiState,
    onJoinCodeChange: (String) -> Unit,
    onJoinHostChange: (String) -> Unit,
    onJoin: () -> Unit,
    onScanQr: () -> Unit,
) {
    val palette = CineMeshTheme.colors
    // Open already when an address is typed, and otherwise left exactly as the user set it. Keying
    // this on the error re-collapsed the field the moment they typed, which is a fight, not a hint.
    var showAddress by rememberSaveable { mutableStateOf(state.joinHost.isNotEmpty()) }
    Panel {
        Text(
            text = "Join a friend's group",
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        Text(
            text = "Scan the QR code on their Friends screen. It fills in everything for you.",
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(Spacing.sm))
        ActionButton(
            label = "Scan QR code",
            onClick = onScanQr,
            enabled = !state.busy && !state.localNetworkBlocked,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(Spacing.md))
        Text(
            text = "Or type the six digits they read out",
            style = CineMeshTheme.typography.labelLarge,
            color = palette.textTertiary,
        )
        Spacer(Modifier.height(Spacing.xs))
        CodeField(
            code = state.joinCode,
            onCodeChange = onJoinCodeChange,
            contentDescription = "Six digit join code",
        )
        val digits = state.joinDigitsSpoken()
        if (state.waitingForHost() && digits != null) {
            Spacer(Modifier.height(Spacing.sm))
            ComparingDigits(
                label = "Check on the other phone",
                digits = digits,
                body = "The phone that started the group has to approve you, and both screens " +
                    "must show these same digits. If they differ, decline on that phone.",
            )
        }
        if (state.joinError != null) {
            Text(
                text = state.joinError,
                style = CineMeshTheme.typography.bodySmall,
                color = palette.alert,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        ActionButton(
            label = if (state.busy) "Asking the other phone" else "Join this group",
            tone = ActionTone.SECONDARY,
            onClick = onJoin,
            enabled = state.joinCodeComplete() && !state.busy && !state.localNetworkBlocked,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!state.joinCodeComplete()) {
            Text(
                text = "${Cinemesh.SAS_DIGITS - state.joinCode.length} digits to go.",
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textTertiary,
                modifier = Modifier.padding(top = Spacing.xs),
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        ActionButton(
            label = if (showAddress) "Hide the address" else "Can't find it? Enter an address",
            onClick = { showAddress = !showAddress },
            tone = ActionTone.QUIET,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showAddress) {
            UnderlinedField(
                value = state.joinHost,
                onValueChange = onJoinHostChange,
                placeholder = "192.168.1.20",
                contentDescription = "Host phone address",
            )
            Text(
                text = "Only when the phones can't see each other: guest Wi-Fi and some routers " +
                    "block the multicast that finds them. The address is on the other phone's " +
                    "Devices screen once it is hosting.",
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
        }
    }
}

/**
 * The six digits both phones show during a join, set large.
 *
 * Code mode has no shared pin, so this comparison is the only thing standing between a joining
 * phone and a relay sitting between the two. The wording is the contract's own: the digits must
 * match, and matching digits mean "no relay", not "connected" (`docs/03` section 5.1).
 */
@Composable
private fun ComparingDigits(label: String, digits: String, body: String) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.surfaceRaised, CineMeshTheme.shapes.small)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
    ) {
        Text(
            text = label,
            style = CineMeshTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Text(
            text = digits,
            style = CineMeshTheme.typography.displaySmall,
            color = palette.accent,
            modifier = Modifier.padding(vertical = Spacing.xs),
        )
        Text(
            text = body,
            style = CineMeshTheme.typography.bodySmall,
            color = palette.textSecondary,
        )
    }
}

/**
 * A phone asking to be let in.
 *
 * The host decides from three facts: the name the device signed for, where it is calling from, and
 * the digits — never from a notification's dismiss button (contract section 5.3). Approve is the
 * primary action because the common case is a friend who typed the code you read out.
 */
@Composable
private fun JoinApprovalCard(
    request: JoinRequest,
    digits: String?,
    onAnswer: (Boolean) -> Unit,
) {
    val palette = CineMeshTheme.colors
    Panel {
        Text(
            text = "Approval needed",
            style = CineMeshTheme.typography.labelSmall,
            color = palette.accent,
        )
        Text(
            text = "${request.displayName} wants to join",
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        Text(
            text = "Calling from ${request.address}",
            style = CineMeshTheme.typography.bodySmall,
            color = palette.textTertiary,
        )
        if (digits != null) {
            Spacer(Modifier.height(Spacing.xs))
            ComparingDigits(
                label = "These must match on both phones",
                digits = digits,
                body = "Ask them to read out the six digits on their screen. If the numbers differ, " +
                    "something between the two phones is not what it claims to be: decline.",
            )
        }
        Spacer(Modifier.height(Spacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ActionButton(
                label = "Decline",
                onClick = { onAnswer(false) },
                tone = ActionTone.SECONDARY,
                modifier = Modifier.weight(1f),
            )
            ActionButton(
                label = "Approve",
                onClick = { onAnswer(true) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Six digits set large and spaced out, so a code read aloud across a room can be typed and
 * checked at a glance. Only digits survive, and only six of them.
 */
@Composable
private fun CodeField(
    code: String,
    onCodeChange: (String) -> Unit,
    contentDescription: String,
) {
    val palette = CineMeshTheme.colors
    val complete = code.length == Cinemesh.SAS_DIGITS
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.surfaceRaised, CineMeshTheme.shapes.small)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
    ) {
        if (code.isEmpty()) {
            Text(
                text = "000000",
                style = CineMeshTheme.typography.displaySmall,
                color = palette.textTertiary.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
        BasicTextField(
            value = code,
            onValueChange = { typed -> onCodeChange(typed.filter { it.isDigit() }.take(Cinemesh.SAS_DIGITS)) },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { this.contentDescription = contentDescription },
            textStyle = CineMeshTheme.typography.displaySmall.copy(
                color = if (complete) palette.accent else palette.textPrimary,
                letterSpacing = 8.sp,
                textAlign = TextAlign.Center,
            ),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            interactionSource = interaction,
            cursorBrush = SolidColor(palette.accent),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.Center) {
                    inner()
                }
            },
        )
    }
}

@Composable
private fun InviteCard(state: DevicesUiState) {
    val palette = CineMeshTheme.colors
    Panel {
        Text(
            text = "Invite someone",
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        Text(
            text = "Anyone on this Wi-Fi can join once you show them the code. " +
                "You don't need to be in the same room as long as the phones share a network.",
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(Spacing.sm))
        InviteCode(state = state)
    }
}

@Composable
private fun PeerList(state: DevicesUiState, onAskRemove: (PeerSummary) -> Unit) {
    if (state.group.peers.isEmpty()) {
        Text(
            text = "Nobody has checked in yet. When a friend joins, their phone appears here with " +
                "its battery and what it is serving.",
            style = CineMeshTheme.typography.bodyMedium,
            color = CineMeshTheme.colors.textSecondary,
        )
        return
    }
    Column {
        state.group.peers.forEachIndexed { index, peer ->
            if (index > 0) Hairline()
            PeerRow(peer = peer, nowMs = state.nowMs, onRemove = { onAskRemove(peer) })
        }
    }
}

@Composable
private fun PeerRow(peer: PeerSummary, nowMs: Long, onRemove: () -> Unit) {
    val palette = CineMeshTheme.colors
    val battery = CineMeshFormat.percent(peer.batteryPct)
    val serving = when (peer.streamsServed) {
        0 -> "not serving anything"
        1 -> "serving 1 stream"
        else -> "serving ${peer.streamsServed} streams"
    }
    val titles = if (peer.sharedTitleCount == 1) "1 title" else "${peer.sharedTitleCount} titles"
    val seen = if (peer.online) "here now" else CineMeshFormat.lastSeen(nowMs, peer.lastSeenMs)
    val detail = listOfNotNull(
        peer.batteryPct?.let { "$battery battery" },
        serving,
        "$titles shared",
    ).joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        StatusDot(
            tone = if (peer.online) Tone.ACCENT else Tone.ALERT,
            modifier = Modifier.padding(top = Spacing.xs),
            contentDescription = if (peer.online) "Online" else "Offline",
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    text = peer.displayName,
                    style = CineMeshTheme.typography.titleSmall,
                    color = palette.textPrimary,
                )
                if (peer.isSelf) {
                    Pill(label = "This phone", tone = Tone.NEUTRAL)
                }
            }
            Text(
                text = detail,
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textSecondary,
                modifier = Modifier.padding(top = Spacing.xxs),
            )
            Text(
                text = seen,
                style = CineMeshTheme.typography.labelLarge,
                color = if (peer.online) palette.accent else palette.textTertiary,
                modifier = Modifier.padding(top = Spacing.xxs),
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            if (peer.sharing && peer.online) {
                Pill(label = "Sharing", tone = Tone.ACCENT)
            } else if (!peer.online) {
                Pill(label = "Away", tone = Tone.NEUTRAL)
            }
            if (!peer.isSelf) {
                androidx.compose.material3.TextButton(onClick = onRemove) {
                    Text("Remove", color = palette.alert, style = CineMeshTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun SharingPanel(
    state: DevicesUiState,
    onStartSharing: () -> Unit,
    onAskConfirm: (DeviceConfirm) -> Unit,
) {
    val palette = CineMeshTheme.colors
    Panel {
        if (!state.sharing.enabled) {
            Text(
                text = "Sharing is off. Nothing on this phone is visible to the group right now.",
                style = CineMeshTheme.typography.bodyMedium,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(Spacing.xs))
            ActionButton(
                label = "Start sharing",
                onClick = onStartSharing,
                prominent = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Spacing.sm))
            Hairline()
            MetaRow(label = "Shared folders", value = "${state.sharing.sharedFolderCount}")
            MetaRow(
                label = "Stops sharing at",
                value = "${state.sharing.lowBatteryStopPct}% battery",
            )
            MetaRow(label = "This phone's battery", value = CineMeshFormat.percent(state.sharing.batteryPct))
            return@Panel
        }

        MetaRow(label = "Shared folders", value = "${state.sharing.sharedFolderCount}", valueEmphasis = true)
        MetaRow(
            label = "Streams playing",
            value = "${state.sharing.activeStreams} of ${Cinemesh.MAX_STREAMS_PER_SOURCE}",
            valueEmphasis = true,
        )
        MetaRow(label = "Upload", value = CineMeshFormat.rate(state.sharing.uploadingKbps))
        Hairline()
        MetaRow(
            label = "Stops sharing at",
            value = "${state.sharing.lowBatteryStopPct}% battery",
        )
        MetaRow(
            label = "This phone's battery",
            value = CineMeshFormat.percent(state.sharing.batteryPct),
            valueTone = if ((state.sharing.batteryPct ?: 100) <= state.sharing.lowBatteryStopPct) {
                Tone.ALERT
            } else {
                null
            },
        )
        Text(
            text = if (state.streamCapacityLeft() == 0) {
                "This phone is at its limit; a fourth viewer would make everyone stutter."
            } else {
                "Room for ${state.streamCapacityLeft()} more ${if (state.streamCapacityLeft() == 1) "stream" else "streams"}."
            },
            style = CineMeshTheme.typography.bodySmall,
            color = palette.textTertiary,
            modifier = Modifier.padding(top = Spacing.xxs),
        )
        Spacer(Modifier.height(Spacing.sm))
        ActionButton(
            label = "Stop sharing",
            onClick = { onAskConfirm(DeviceConfirm.STOP_SHARING) },
            tone = ActionTone.DESTRUCTIVE,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.sharing.activeStreams > 0) {
            Spacer(Modifier.height(Spacing.xs))
            ActionButton(
                label = "Stop every stream now",
                onClick = { onAskConfirm(DeviceConfirm.STOP_EVERYTHING) },
                tone = ActionTone.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** A field with a rule under it, for a single line of text in a card. */
@Composable
private fun UnderlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val palette = CineMeshTheme.colors
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.touchTarget)
                .padding(vertical = Spacing.xs),
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = CineMeshTheme.typography.titleMedium,
                    color = palette.textTertiary,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { this.contentDescription = contentDescription },
                textStyle = CineMeshTheme.typography.titleMedium.copy(color = palette.textPrimary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                interactionSource = interaction,
                cursorBrush = SolidColor(palette.accent),
            )
        }
        Hairline()
    }
}

@Preview(name = "Devices, joined", heightDp = 1200)
@Composable
private fun DevicesScreenPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        DevicesScreen(
            state = demoJoinedState(),
            onNameChange = {},
            onStartGroup = {},
            onJoinCodeChange = {},
            onJoinHostChange = {},
            onJoin = {},
            onAnswerJoin = {},
            onAllowLocalNetwork = {},
            onLeave = {},
            onStartSharing = {},
            onStopSharing = {},
            onStopEverything = {},
            onAskConfirm = {},
            onDismissConfirm = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}

@Preview(name = "Devices, solo", heightDp = 1200)
@Composable
private fun DevicesSoloPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        DevicesScreen(
            state = demoSoloState(),
            onNameChange = {},
            onStartGroup = {},
            onJoinCodeChange = {},
            onJoinHostChange = {},
            onJoin = {},
            onAnswerJoin = {},
            onAllowLocalNetwork = {},
            onLeave = {},
            onStartSharing = {},
            onStopSharing = {},
            onStopEverything = {},
            onAskConfirm = {},
            onDismissConfirm = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}

@Preview(name = "Devices, light", heightDp = 1000)
@Composable
private fun DevicesLightPreview() {
    CineMeshPreview(pagePadding = 0.dp, darkTheme = false) {
        DevicesScreen(
            state = demoJoinedState(),
            onNameChange = {},
            onStartGroup = {},
            onJoinCodeChange = {},
            onJoinHostChange = {},
            onJoin = {},
            onAnswerJoin = {},
            onAllowLocalNetwork = {},
            onLeave = {},
            onStartSharing = {},
            onStopSharing = {},
            onStopEverything = {},
            onAskConfirm = {},
            onDismissConfirm = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}
