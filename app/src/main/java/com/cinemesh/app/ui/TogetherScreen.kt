package com.cinemesh.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cinemesh.app.data.WatchParty
import com.cinemesh.core.designsystem.component.ActionButton
import com.cinemesh.core.designsystem.component.ActionTone
import com.cinemesh.core.designsystem.component.BottomNav
import com.cinemesh.core.designsystem.component.Panel
import com.cinemesh.core.designsystem.component.SectionHeader
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.designsystem.component.TopBar
import com.cinemesh.core.designsystem.component.posterBrush
import com.cinemesh.core.designsystem.component.rememberPoster
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.PeerSummary
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MemberState

/**
 * Watch together: invitations waiting for an answer, the room this phone is in, and how a room works.
 */
@Composable
internal fun TogetherScreen(
    party: WatchParty.PartyState,
    groupState: GroupState,
    posterPaths: Map<String, String>,
    onAccept: (WatchParty.Invite) -> Unit,
    onDecline: (WatchParty.Invite) -> Unit,
    onLeaveRoom: () -> Unit,
    onOpenSettings: () -> Unit,
    onTabSelected: (Tab) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenFriends: () -> Unit,
    inviteBadge: Int,
    watchingNow: List<com.cinemesh.app.data.ViewingActivity.Viewing> = emptyList(),
    history: List<com.cinemesh.app.data.ViewingActivity.Viewing> = emptyList(),
    onClearHistory: () -> Unit = {},
) {
    val palette = CineMeshTheme.colors
    val online = groupState.peers.count { !it.isSelf && it.online }
    var showAllHistory by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(palette.background)) {
        TopBar(
            title = "Together",
            eyebrow = "Watch party · Activity",
            subtitle = when (watchingNow.size) {
                0 -> "Watch in sync, and see who is watching from your phone."
                1 -> "1 friend is watching from your phone right now."
                else -> "${watchingNow.size} friends are watching from your phone right now."
            },
            onSettings = onOpenSettings,
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = Spacing.md, end = Spacing.md, bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            party.room?.let { room ->
                item { ActiveRoomCard(room, posterPaths[room.mediaId.value], onLeaveRoom) }
            }

            if (party.invites.isNotEmpty()) {
                item { SectionHeader(title = "Invitations", supporting = "Friends asking you to join") }
                items(party.invites.reversed(), key = { it.roomId }) { invite ->
                    InviteCard(invite, posterPaths[invite.mediaId.value], { onAccept(invite) }, { onDecline(invite) })
                }
            }

            if (watchingNow.isNotEmpty()) {
                item { SectionHeader(title = "Watching from your phone", supporting = "Live, updated every few seconds") }
                items(watchingNow, key = { "live/" + it.key }) { viewing -> ViewingRow(viewing, live = true) }
            }

            if (party.room == null) {
                item { StartPartyHero(online = online, onOpenLibrary = onOpenLibrary, onOpenFriends = onOpenFriends) }
            }

            if (history.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            SectionHeader(title = "Who watched what", supporting = "Your titles, watched by friends")
                        }
                        TextButton(onClick = { confirmClear = true }) {
                            Text("Clear", color = palette.textSecondary)
                        }
                    }
                }
                val shown = if (showAllHistory) history else history.take(8)
                items(shown, key = { "hist/" + it.key }) { viewing -> ViewingRow(viewing, live = false) }
                if (history.size > 8) {
                    item {
                        ActionButton(
                            label = if (showAllHistory) "Show less" else "Show all ${history.size}",
                            onClick = { showAllHistory = !showAllHistory },
                            tone = ActionTone.QUIET,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            item { SectionHeader(title = "How it works") }
            item {
                Panel {
                    Step(Icons.Rounded.VideoLibrary, "Pick a title", "Open any film or episode in the Library and tap “Watch together”.")
                    Step(Icons.Rounded.PersonAdd, "Invite friends", "Choose who joins. Each phone streams straight from the phone that has the file.")
                    Step(Icons.Rounded.TouchApp, "Anyone can drive", "Play, pause, seek or change speed on any phone — everyone follows.")
                    Step(Icons.Rounded.Sync, "Stays in step", "Clocks are measured and drift is corrected continuously, within a tenth of a second.")
                }
            }
        }
        BottomNav(selected = Tab.TOGETHER, onSelect = onTabSelected, badges = mapOf(Tab.TOGETHER to inviteBadge))
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear viewing history?") },
            text = { Text("This forgets who watched what from your phone. It stays on this phone only and can't be undone.") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; onClearHistory() }) { Text("Clear", color = palette.alert) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
            containerColor = palette.surfaceRaised,
        )
    }
}

/** One friend and one of your titles: how far they got, and whether they are on it right now. */
@Composable
private fun ViewingRow(viewing: com.cinemesh.app.data.ViewingActivity.Viewing, live: Boolean) {
    val palette = CineMeshTheme.colors
    val fmt = com.cinemesh.core.designsystem.format.CineMeshFormat
    val now = System.currentTimeMillis()
    val status = when {
        live && viewing.playing -> "Playing"
        live -> "Paused"
        viewing.finished -> "Finished"
        else -> "Stopped"
    }
    val progress = if (viewing.durationMs > 0) {
        "${fmt.clock(viewing.positionMs)} of ${fmt.clock(viewing.durationMs)} · ${(viewing.fraction * 100).toInt()}%"
    } else {
        fmt.clock(viewing.positionMs)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceRaised)
            .padding(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Avatar(viewing.viewerName, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = viewing.viewerName,
                style = CineMeshTheme.typography.titleSmall,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = viewing.title,
                style = CineMeshTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .padding(vertical = 4.dp)
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(palette.hairline),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(viewing.fraction)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(if (viewing.finished) palette.positive else palette.accent),
                )
            }
            Text(
                text = if (live) "$status · $progress" else "$status · $progress · ${fmt.lastSeen(now, viewing.updatedAtMs)}",
                style = CineMeshTheme.typography.labelMedium,
                color = if (live) palette.accent else palette.textTertiary,
            )
        }
    }
}

@Composable
private fun StartPartyHero(online: Int, onOpenLibrary: () -> Unit, onOpenFriends: () -> Unit) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(palette.surfaceRaised)
            .border(1.dp, palette.hairline, RoundedCornerShape(28.dp))
            .padding(Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Icon(Icons.Rounded.Groups, null, tint = palette.accent, modifier = Modifier.size(40.dp))
        Text("Start a watch party", style = CineMeshTheme.typography.headlineMedium, color = palette.textPrimary)
        Text(
            text = when (online) {
                0 -> "Nobody's connected yet. Add friends first — they'll appear here when they're nearby."
                1 -> "1 friend is online and ready."
                else -> "$online friends are online and ready."
            },
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(Spacing.xxs))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(palette.accent)
                .clickable(onClick = if (online == 0) onOpenFriends else onOpenLibrary)
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (online == 0) Icons.Rounded.PersonAdd else Icons.Rounded.PlayCircle,
                null,
                tint = palette.onAccent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(Spacing.xs))
            Text(
                if (online == 0) "Add friends" else "Choose a title",
                color = palette.onAccent,
                style = CineMeshTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun ActiveRoomCard(room: WatchParty.Room, posterPath: String?, onLeave: () -> Unit) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(palette.surfaceRaised)
            .border(1.dp, palette.accent.copy(alpha = 0.5f), RoundedCornerShape(24.dp)),
    ) {
        PosterStrip(room.mediaId.value, posterPath, Modifier.fillMaxWidth().height(140.dp)) {
            Column(Modifier.align(Alignment.BottomStart).padding(Spacing.md)) {
                Text("NOW WATCHING TOGETHER", style = CineMeshTheme.typography.labelSmall, color = palette.accent)
                Text(room.title, style = CineMeshTheme.typography.headlineSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            room.members.forEach { member ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val (label, color) = memberStatus(member.state)
                    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(Spacing.sm))
                    Text(
                        text = if (member.isSelf) "You" else member.name,
                        style = CineMeshTheme.typography.bodyMedium,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (member.isHost) {
                        Text("HOST", style = CineMeshTheme.typography.labelSmall, color = palette.accent, modifier = Modifier.padding(end = Spacing.xs))
                    }
                    Text(label, style = CineMeshTheme.typography.bodySmall, color = palette.textTertiary)
                }
            }
            Spacer(Modifier.height(Spacing.xs))
            ActionButton(
                label = if (room.isHost) "End watch party" else "Leave watch party",
                onClick = onLeave,
                tone = ActionTone.DESTRUCTIVE,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun InviteCard(invite: WatchParty.Invite, posterPath: String?, onJoin: () -> Unit, onDecline: () -> Unit) {
    val palette = CineMeshTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surfaceRaised)
            .padding(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PosterStrip(invite.mediaId.value, posterPath, Modifier.size(width = 64.dp, height = 92.dp).clip(RoundedCornerShape(12.dp))) {}
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(invite.hostName, style = CineMeshTheme.typography.labelLarge, color = palette.accent)
            Text(invite.title, style = CineMeshTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(Spacing.xs))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                ActionButton(label = "Join", onClick = onJoin)
                ActionButton(label = "Not now", onClick = onDecline, tone = ActionTone.QUIET)
            }
        }
    }
}

@Composable
private fun PosterStrip(posterKey: String, posterPath: String?, modifier: Modifier, overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    Box(modifier.background(posterBrush(posterKey))) {
        val frame by rememberPoster(posterPath)
        frame?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.55f)))
        overlay()
    }
}

@Composable
private fun Step(icon: ImageVector, title: String, body: String) {
    val palette = CineMeshTheme.colors
    Row(Modifier.padding(vertical = Spacing.xxs), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(palette.accentQuiet),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = palette.accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(Spacing.sm))
        Column {
            Text(title, style = CineMeshTheme.typography.titleMedium, color = palette.textPrimary)
            Text(body, style = CineMeshTheme.typography.bodySmall, color = palette.textSecondary)
        }
    }
}

@Composable
private fun memberStatus(state: MemberState): Pair<String, Color> {
    val palette = CineMeshTheme.colors
    return when (state) {
        MemberState.INVITED -> "Invited" to palette.textTertiary
        MemberState.JOINING -> "Joining…" to Color(0xFFFBBF24)
        MemberState.BUFFERING -> "Loading…" to Color(0xFFFBBF24)
        MemberState.READY, MemberState.PAUSED -> "Ready" to palette.positive
        MemberState.PLAYING -> "In sync" to palette.positive
        MemberState.RECONNECTING -> "Reconnecting…" to palette.alert
        else -> "" to palette.textTertiary
    }
}

/** "Priya invited you to watch Dune together" — wherever in the app this phone happens to be. */
@Composable
internal fun InviteDialog(
    invite: WatchParty.Invite,
    posterPath: String?,
    onJoin: () -> Unit,
    onDecline: () -> Unit,
) {
    val palette = CineMeshTheme.colors
    AlertDialog(
        onDismissRequest = onDecline,
        containerColor = palette.surfaceRaised,
        shape = RoundedCornerShape(28.dp),
        icon = { Icon(Icons.Rounded.Groups, null, tint = palette.accent, modifier = Modifier.size(32.dp)) },
        title = { Text("Watch party", color = palette.textPrimary) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PosterStrip(invite.mediaId.value, posterPath, Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(16.dp))) {
                    Text(
                        invite.title,
                        style = CineMeshTheme.typography.titleLarge,
                        color = Color.White,
                        maxLines = 2,
                        modifier = Modifier.align(Alignment.BottomStart).padding(Spacing.sm),
                    )
                }
                Spacer(Modifier.height(Spacing.sm))
                Text(
                    "${invite.hostName} invited you to watch together. Playback stays in sync for everyone.",
                    color = palette.textSecondary,
                    style = CineMeshTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = { ActionButton(label = "Join now", onClick = onJoin) },
        dismissButton = { TextButton(onClick = onDecline) { Text("Not now", color = palette.textSecondary) } },
    )
}

/** Chooses who joins a room: everyone online is ticked to begin with, because that is the usual case. */
@Composable
internal fun FriendPickerDialog(
    title: String,
    friends: List<PeerSummary>,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (List<DeviceId>) -> Unit,
) {
    val palette = CineMeshTheme.colors
    var chosen by remember(friends) { mutableStateOf(friends.map { it.deviceId }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = RoundedCornerShape(28.dp),
        title = { Text(title, color = palette.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                if (friends.isEmpty()) {
                    Text("Nobody else is online right now.", color = palette.textSecondary)
                }
                friends.forEach { friend ->
                    val on = friend.deviceId in chosen
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { chosen = if (on) chosen - friend.deviceId else chosen + friend.deviceId }
                            .padding(horizontal = Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(friend.displayName)
                        Spacer(Modifier.width(Spacing.sm))
                        Text(friend.displayName, color = palette.textPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(
                            if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            null,
                            tint = if (on) palette.accent else palette.textTertiary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            ActionButton(label = confirmLabel, onClick = { onConfirm(chosen.toList()) }, enabled = chosen.isNotEmpty())
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = palette.textSecondary) } },
    )
}

@Composable
internal fun Avatar(name: String, size: androidx.compose.ui.unit.Dp = 36.dp) {
    val palette = CineMeshTheme.colors
    Box(
        Modifier.size(size).clip(CircleShape).background(posterBrush(name)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name.trim().split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }.ifBlank { "?" },
            color = palette.posterInk,
            style = CineMeshTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}
