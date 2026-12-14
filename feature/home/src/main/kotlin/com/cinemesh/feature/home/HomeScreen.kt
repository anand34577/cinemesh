package com.cinemesh.feature.home

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.alpha
import com.cinemesh.core.designsystem.component.PosterData
import com.cinemesh.core.designsystem.component.posterBrush
import com.cinemesh.core.domain.LibraryEntry
import com.cinemesh.core.domain.LibraryGrouping

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.component.ActionButton
import com.cinemesh.core.designsystem.component.ActionTone
import com.cinemesh.core.designsystem.component.BottomNav
import com.cinemesh.core.designsystem.component.EmptyState
import com.cinemesh.core.designsystem.component.ErrorState
import com.cinemesh.core.designsystem.component.LoadingState
import com.cinemesh.core.designsystem.component.Panel
import com.cinemesh.core.designsystem.component.PosterBackdrop
import com.cinemesh.core.designsystem.component.PosterGrid
import com.cinemesh.core.designsystem.component.ResumeBar
import com.cinemesh.core.designsystem.component.SectionHeader
import com.cinemesh.core.designsystem.component.SharingIndicator
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.designsystem.component.TopBar
import com.cinemesh.core.designsystem.component.fullSpanItem
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Dimens
import com.cinemesh.core.designsystem.theme.PosterType
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.Notices

/**
 * Home: what to carry on with, what is new, and whether a room is open.
 *
 * Stateless by design - it draws a [HomeUiState] and reports taps - so every state including the
 * empty library and the offline failure can be reviewed without a second phone.
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onContinueWatching: (LibraryItem) -> Unit,
    onTitleClick: (LibraryItem) -> Unit,
    onSeeAll: () -> Unit,
    onOpenTogether: () -> Unit,
    onOpenDevices: () -> Unit,
    onRetry: () -> Unit,
    onSettings: () -> Unit,
    onTabSelected: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSeries: (String) -> Unit = {},
    onWatchTogether: (LibraryItem) -> Unit = {},
) {
    val palette = CineMeshTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        TopBar(
            title = "Home",
            eyebrow = "CineMesh",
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
        Box(modifier = Modifier.weight(1f)) {
            when (val library = state.library) {
                LibraryState.Loading -> LoadingState(
                    message = "Reading the folders this phone can see. This takes a moment the first time.",
                    modifier = Modifier.padding(Spacing.md),
                )

                is LibraryState.Empty -> Box(modifier = Modifier.padding(Spacing.md)) {
                    // Both of the reasons a folder fixes are answered in Library, where the picker
                    // lives; sending the user to Devices for those would be a dead end.
                    val fixIsInLibrary = library.reason == LibraryState.EmptyReason.FILTERED_OUT ||
                        library.reason == LibraryState.EmptyReason.NO_FOLDER
                    EmptyState(
                        title = emptyTitle(library.reason),
                        body = emptyBody(library.reason, state.group.groupName),
                        actionLabel = if (fixIsInLibrary) "Open Library" else "Open Devices",
                        onAction = if (fixIsInLibrary) onSeeAll else onOpenDevices,
                    )
                }

                is LibraryState.Failed -> Box(modifier = Modifier.padding(Spacing.md)) {
                    val hint = Notices.actionHintFor(library.notice)
                    ErrorState(
                        message = noticeSentence(library.notice),
                        detail = library.detail,
                        nextStepLabel = nextStepLabel(hint),
                        onNextStep = when (hint) {
                            ActionHint.OPEN_DEVICES -> onOpenDevices
                            ActionHint.OPEN_SETTINGS, ActionHint.OPEN_HOTSPOT_SETTINGS,
                            ActionHint.OPEN_STORAGE_SETTINGS, ActionHint.UPDATE_APP -> onSettings
                            else -> onRetry
                        },
                    )
                }

                is LibraryState.Content -> HomeContent(
                    state = state,
                    onContinueWatching = onContinueWatching,
                    onTitleClick = onTitleClick,
                    onSeeAll = onSeeAll,
                    onOpenTogether = onOpenTogether,
                    onOpenDevices = onOpenDevices,
                    onOpenSeries = onOpenSeries,
                    onWatchTogether = onWatchTogether,
                )
            }
        }
        BottomNav(selected = Tab.HOME, onSelect = onTabSelected)
    }
}

@Composable
private fun HomeContent(
    state: HomeUiState,
    onContinueWatching: (LibraryItem) -> Unit,
    onTitleClick: (LibraryItem) -> Unit,
    onSeeAll: () -> Unit,
    onOpenTogether: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSeries: (String) -> Unit,
    onWatchTogether: (LibraryItem) -> Unit,
) {
    val palette = CineMeshTheme.colors
    val continuing = state.continueWatching()
    val recent = state.recentlyAdded()
    val entries = LibraryGrouping.group(recent)
    val featured: LibraryItem? = continuing.firstOrNull()
        ?: entries.firstOrNull()?.let { if (it is LibraryEntry.Series) it.next else (it as LibraryEntry.Single).item }
    val friends = state.group.peers.filter { !it.isSelf }

    PosterGrid(
        items = entries.map { it.toHomePoster(state.posterPaths) },
        onItemClick = { poster ->
            if (poster.key.startsWith("series:")) {
                onOpenSeries(poster.key)
            } else {
                recent.firstOrNull { it.mediaId.value == poster.key }?.let(onTitleClick)
            }
        },
        header = {
            if (featured != null) {
                fullSpanItem(key = "hero") {
                    FeaturedHero(
                        item = featured,
                        posterPath = state.posterPaths[featured.mediaId.value],
                        onPlay = { onContinueWatching(featured) },
                        onWatchTogether = { onWatchTogether(featured) },
                        modifier = Modifier.padding(top = Spacing.xs),
                    )
                }
            }
            fullSpanItem(key = "friends") {
                FriendsStrip(
                    friends = friends,
                    onClick = onOpenDevices,
                    modifier = Modifier.padding(top = Spacing.md),
                )
            }
            if (continuing.size > 1 || (continuing.size == 1 && featured != continuing.first())) {
                fullSpanItem(key = "continue-header") {
                    SectionHeader(
                        title = "Continue watching",
                        supporting = "Pick up where you left off",
                        modifier = Modifier.padding(top = Spacing.lg, bottom = Spacing.sm),
                    )
                }
                fullSpanItem(key = "continue-row") {
                    LazyRow(
                        contentPadding = PaddingValues(0.dp),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        items(items = continuing.drop(if (featured == continuing.firstOrNull()) 1 else 0), key = { item -> item.mediaId.value }) { item ->
                            ContinueCard(
                                item = item,
                                posterPath = state.posterPaths[item.mediaId.value],
                                onClick = { onContinueWatching(item) },
                            )
                        }
                    }
                }
            }
            fullSpanItem(key = "recent-header") {
                SectionHeader(
                    title = "Recently added",
                    supporting = if (entries.size == 1) "1 title" else "${entries.size} titles",
                    actionLabel = "See all",
                    onAction = onSeeAll,
                    modifier = Modifier.padding(top = Spacing.lg, bottom = Spacing.sm),
                )
            }
        },
        footer = {
            fullSpanItem(key = "rooms") {
                ActiveRoomsCard(
                    openRoomCount = state.openRoomCount,
                    onOpenTogether = onOpenTogether,
                    modifier = Modifier.padding(top = Spacing.lg),
                )
            }
        },
    )
}

/** The one title the page leads with: what you were watching, or the newest arrival. */
@Composable
private fun FeaturedHero(
    item: LibraryItem,
    posterPath: String?,
    onPlay: () -> Unit,
    onWatchTogether: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = CineMeshTheme.colors
    val episode = CineMeshFormat.episode(item.season, item.episode)
    val runtime = CineMeshFormat.runtime(item.durationMs)
    val started = item.resumeAtMs != null
    val fraction = CineMeshFormat.progressFraction(item.resumeAtMs, item.durationMs)
    PosterBackdrop(
        posterKey = item.posterKey,
        posterPath = posterPath,
        scrimStrength = 0.95f,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 10f)
            .clip(RoundedCornerShape(28.dp)),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(Spacing.lg),
        ) {
            Text(
                text = (if (started) "CONTINUE WATCHING" else "NEW IN YOUR GROUP"),
                style = CineMeshTheme.typography.labelSmall,
                color = palette.accent,
            )
            Spacer(Modifier.height(Spacing.xxs))
            Text(
                text = item.title,
                style = CineMeshTheme.typography.headlineLarge,
                color = palette.posterInk,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(episode, runtime.ifEmpty { null }, item.ownerLabel()).joinToString(" · "),
                style = CineMeshTheme.typography.bodySmall,
                color = palette.posterInk.copy(alpha = 0.75f),
            )
            if (fraction != null && fraction > 0f) {
                Spacer(Modifier.height(Spacing.xs))
                ResumeBar(
                    fraction = fraction,
                    modifier = Modifier.fillMaxWidth(0.6f),
                    trackColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.25f),
                    fillColor = palette.accent,
                )
            }
            Spacer(Modifier.height(Spacing.md))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                HeroButton(
                    label = if (started) "Resume" else "Play",
                    icon = Icons.Rounded.PlayArrow,
                    primary = true,
                    enabled = item.isPlayable,
                    onClick = onPlay,
                )
                HeroButton(
                    label = "Watch together",
                    icon = Icons.Rounded.Groups,
                    primary = false,
                    enabled = item.isPlayable,
                    onClick = onWatchTogether,
                )
            }
        }
    }
}

@Composable
private fun HeroButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = CineMeshTheme.colors
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .then(
                if (primary) {
                    Modifier.background(androidx.compose.ui.graphics.Color.White)
                } else {
                    Modifier
                        .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.16f))
                        .border(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.25f), shape)
                },
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (primary) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = CineMeshTheme.typography.labelLarge,
            color = if (primary) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White,
        )
    }
}

/** Who is around right now, at a glance: the reason this app exists. */
@Composable
private fun FriendsStrip(
    friends: List<com.cinemesh.core.domain.PeerSummary>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = CineMeshTheme.colors
    val online = friends.filter { it.online }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surfaceRaised)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (online.isEmpty()) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(palette.accentQuiet),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PersonAdd, null, tint = palette.accent, modifier = Modifier.size(20.dp)) }
        } else {
            Box {
                online.take(4).forEachIndexed { index, friend ->
                    Box(
                        Modifier
                            .padding(start = (index * 22).dp)
                            .size(36.dp)
                            .clip(CircleShape)
                            .border(2.dp, palette.surfaceRaised, CircleShape)
                            .background(posterBrush(friend.displayName)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            friend.displayName.take(1).uppercase(),
                            style = CineMeshTheme.typography.labelLarge,
                            color = palette.posterInk,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(Spacing.sm))
        Column(Modifier.weight(1f)) {
            Text(
                text = when {
                    friends.isEmpty() -> "Invite your friends"
                    online.isEmpty() -> "No friends nearby"
                    online.size == 1 -> "${online.first().displayName} is online"
                    else -> "${online.size} friends online"
                },
                style = CineMeshTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
            )
            Text(
                text = when {
                    friends.isEmpty() -> "Start a group and share films phone to phone"
                    online.isEmpty() -> "They'll appear when they open CineMesh on your Wi-Fi"
                    else -> "Their shared titles are in your library"
                },
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textSecondary,
                maxLines = 1,
            )
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = palette.textTertiary)
    }
}

private fun LibraryEntry.toHomePoster(posterPaths: Map<String, String>): PosterData = when (this) {
    is LibraryEntry.Single -> item.toPosterData(posterPaths[item.mediaId.value])
    is LibraryEntry.Series -> PosterData(
        key = key,
        title = title,
        posterKey = key,
        contentDescription = "$title, series, ${episodes.size} episodes",
        eyebrow = "Series · ${episodes.size} episodes",
        meta = next.ownerLabel(),
        available = isPlayable,
        resumeFraction = CineMeshFormat.progressFraction(next.resumeAtMs, next.durationMs),
        posterPath = posterPaths[next.mediaId.value] ?: episodes.firstNotNullOfOrNull { posterPaths[it.mediaId.value] },
    )
}

/**
 * A wide variant of the poster for the continue row: same duotone ground, but the title is set
 * larger and the strip along the bottom is the resume position.
 */
@Composable
private fun ContinueCard(item: LibraryItem, posterPath: String?, onClick: () -> Unit) {
    val palette = CineMeshTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val episode = CineMeshFormat.episode(item.season, item.episode)
    val runtime = CineMeshFormat.runtime(item.durationMs)
    val eyebrow = listOfNotNull(episode, runtime.ifEmpty { null }).joinToString(" · ")
    val fraction = CineMeshFormat.progressFraction(item.resumeAtMs, item.durationMs) ?: 0f
    val spoken = buildString {
        append("Continue ${item.title}")
        if (eyebrow.isNotEmpty()) append(", $eyebrow")
        item.resumeAtMs?.let { append(", " + CineMeshFormat.resumeSentence(it, item.durationMs)) }
        append(", on ${item.ownerLabel()}")
    }

    PosterBackdrop(
        posterKey = item.posterKey,
        posterPath = posterPath,
        scrimStrength = 0.85f,
        modifier = Modifier
            .width(264.dp)
            .aspectRatio(Dimens.heroAspect)
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = "Continue ${item.title}",
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = spoken },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = Spacing.sm, end = Spacing.sm, bottom = Spacing.md),
        ) {
            if (eyebrow.isNotEmpty()) {
                Text(
                    text = eyebrow.uppercase(),
                    style = PosterType.eyebrow,
                    color = palette.posterInk.copy(alpha = 0.72f),
                )
                Spacer(Modifier.height(Spacing.xxs))
            }
            Text(
                text = item.title,
                style = CineMeshTheme.typography.headlineSmall,
                color = palette.posterInk,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(Spacing.xxs))
            Text(
                text = buildString {
                    item.resumeAtMs?.let { append(CineMeshFormat.resumeSentence(it, item.durationMs) + " · ") }
                    append(item.ownerLabel())
                },
                style = PosterType.meta,
                color = palette.posterInk.copy(alpha = 0.7f),
                maxLines = 1,
            )
        }
        ResumeBar(
            fraction = fraction,
            modifier = Modifier.align(Alignment.BottomCenter),
            trackColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f),
            fillColor = palette.accent,
            contentDescription = item.resumeAtMs?.let {
                CineMeshFormat.resumeSentence(it, item.durationMs)
            },
        )
    }
}

/** A way into watch parties from the bottom of Home. */
@Composable
private fun ActiveRoomsCard(
    openRoomCount: Int,
    onOpenTogether: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = CineMeshTheme.colors
    Panel(modifier = modifier) {
        Text(
            text = "Watch together",
            style = CineMeshTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        Text(
            text = "Start a watch party and everyone sees the same moment — play, pause and seek in sync.",
            style = CineMeshTheme.typography.bodyMedium,
            color = palette.textSecondary,
            modifier = Modifier.padding(top = Spacing.xxs),
        )
        ActionButton(
            label = "Start a watch party",
            onClick = onOpenTogether,
            tone = ActionTone.PRIMARY,
            modifier = Modifier.padding(top = Spacing.xs),
        )
    }
}

private fun emptyTitle(reason: LibraryState.EmptyReason): String = when (reason) {
    LibraryState.EmptyReason.NO_GROUP -> "You're on your own for now"
    LibraryState.EmptyReason.NO_SHARED_TITLES -> "Nothing shared yet"
    LibraryState.EmptyReason.NO_FOLDER -> "Nothing on this phone yet"
    LibraryState.EmptyReason.FILTERED_OUT -> "Everything is filtered out"
}

private fun emptyBody(reason: LibraryState.EmptyReason, groupName: String?): String = when (reason) {
    LibraryState.EmptyReason.NO_GROUP ->
        "Home shows what you and your friends are watching, so it needs a group first. " +
            "Start one on Devices, or type the six-digit code a friend reads out."

    LibraryState.EmptyReason.NO_SHARED_TITLES ->
        "You're in ${groupName ?: "a group"}, but nobody has a folder this phone can see. " +
            "Ask a friend to turn on sharing on their phone, then look again."

    LibraryState.EmptyReason.NO_FOLDER ->
        "Home shows what you and your friends are watching. Add a folder of videos in Library " +
            "and it appears here."

    LibraryState.EmptyReason.FILTERED_OUT ->
        "Every title in the library is hidden by the current search or filter. " +
            "Clear them in Library to see everything again."
}

/** Plain words for a notice. Every failure gets a sentence, and the button next to it is the fix. */
private fun noticeSentence(notice: NoticeCode): String = when (notice) {
    NoticeCode.NONE -> "Something went wrong while reading the library on this phone."
    NoticeCode.NETWORK_LOST -> "This phone isn't on the Wi-Fi network any more, so it can't see your friends' phones."
    NoticeCode.SOURCE_LEFT -> "The phone that had this title went away."
    NoticeCode.HOST_LEFT -> "The phone that was holding the connection together left."
    NoticeCode.ACCESS_REMOVED -> "The owner of that phone removed your access to the folder."
    NoticeCode.BATTERY_STOP -> "Sharing stopped to save battery."
    NoticeCode.ROUTER_ISOLATION -> "The router won't let phones talk to each other. Turn on device isolation, or use a hotspot."
    NoticeCode.PERMISSION_NEEDED_LOCAL_NETWORK -> "CineMesh isn't allowed to use the local network, so it can't find other phones."
    NoticeCode.APP_VERSION_MISMATCH -> "A phone in the group runs a different version of CineMesh."
    NoticeCode.BUFFER_STARVED -> "The stream couldn't keep up with playback."
    NoticeCode.STREAM_LIMIT -> "That phone is already serving as many streams as it allows."
    NoticeCode.SHARING_STOPPED_BY_SYSTEM -> "Android stopped sharing in the background."
    NoticeCode.IDENTITY_CHANGED -> "Another phone in the group was set up again, so it looks new."
    NoticeCode.UNSUPPORTED_CODEC -> "This phone can't decode that file."
    NoticeCode.MEDIA_UNAVAILABLE -> "The file moved or was deleted on the phone that had it."
    NoticeCode.STREAM_RENEW_FAILED -> "The stream's permission expired and couldn't be renewed."
    NoticeCode.STREAM_STOPPED -> "The owner stopped that stream."
    NoticeCode.PAIRING_REJECTED -> "That phone didn't accept the pairing."
    NoticeCode.PAIRING_EXPIRED -> "That code has expired."
    NoticeCode.PAIRING_BUSY -> "That phone is busy pairing with somebody else."
    NoticeCode.PAIRING_RATE_LIMITED -> "Too many tries in a row. Wait a moment and try again."
}

private fun nextStepLabel(hint: ActionHint): String = when (hint) {
    ActionHint.NONE, ActionHint.RETRY -> "Try again"
    ActionHint.OPEN_DEVICES -> "Open Devices"
    ActionHint.OPEN_SETTINGS -> "Open Settings"
    ActionHint.CHOOSE_ANOTHER_SOURCE -> "Open Library"
    ActionHint.OPEN_STORAGE_SETTINGS -> "Open storage settings"
    ActionHint.UPDATE_APP -> "Update CineMesh"
    ActionHint.OPEN_HOTSPOT_SETTINGS -> "Open hotspot settings"
}

@Preview(name = "Home, dark", heightDp = 1000)
@Composable
private fun HomeScreenPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        HomeScreen(
            state = demoHomeState(),
            onContinueWatching = {},
            onTitleClick = {},
            onSeeAll = {},
            onOpenTogether = {},
            onOpenDevices = {},
            onRetry = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}

@Preview(name = "Home, empty group", heightDp = 800)
@Composable
private fun HomeEmptyPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        HomeScreen(
            state = demoHomeState().copy(
                library = LibraryState.Empty(LibraryState.EmptyReason.NO_GROUP),
            ),
            onContinueWatching = {},
            onTitleClick = {},
            onSeeAll = {},
            onOpenTogether = {},
            onOpenDevices = {},
            onRetry = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}

@Preview(name = "Home, light", heightDp = 900)
@Composable
private fun HomeLightPreview() {
    CineMeshPreview(pagePadding = 0.dp, darkTheme = false) {
        HomeScreen(
            state = demoHomeState(),
            onContinueWatching = {},
            onTitleClick = {},
            onSeeAll = {},
            onOpenTogether = {},
            onOpenDevices = {},
            onRetry = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}
