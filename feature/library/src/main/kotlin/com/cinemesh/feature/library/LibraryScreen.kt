package com.cinemesh.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.component.PosterData
import com.cinemesh.core.designsystem.component.ResumeBar
import com.cinemesh.core.domain.LibraryEntry
import com.cinemesh.core.domain.LibraryGrouping
import com.cinemesh.core.domain.isFinished

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.cinemesh.core.designsystem.component.ActionButton
import com.cinemesh.core.designsystem.component.ActionSheet
import com.cinemesh.core.designsystem.component.ActionTone
import com.cinemesh.core.designsystem.component.BottomNav
import com.cinemesh.core.designsystem.component.EmptyState
import com.cinemesh.core.designsystem.component.ErrorState
import com.cinemesh.core.designsystem.component.FilterChips
import com.cinemesh.core.designsystem.component.FilterOption
import com.cinemesh.core.designsystem.component.Hairline
import com.cinemesh.core.designsystem.component.LoadingState
import com.cinemesh.core.designsystem.component.Pill
import com.cinemesh.core.designsystem.component.PosterGrid
import com.cinemesh.core.designsystem.component.SearchField
import com.cinemesh.core.designsystem.component.SectionHeader
import com.cinemesh.core.designsystem.component.SheetAction
import com.cinemesh.core.designsystem.component.SharingIndicator
import com.cinemesh.core.designsystem.component.SourceRow
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.designsystem.component.ToggleRow
import com.cinemesh.core.designsystem.component.TopBar
import com.cinemesh.core.designsystem.component.fullSpanItem
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.designsystem.theme.CineMeshPreview
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import com.cinemesh.core.designsystem.theme.Spacing
import com.cinemesh.core.designsystem.theme.Tone
import com.cinemesh.core.domain.LibraryFilter
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibrarySort
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.SourceRef
import com.cinemesh.core.model.ActionHint
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.NoticeCode
import com.cinemesh.core.model.Notices

/**
 * Library: every title this phone can see, with whose phone it is on and whether that phone is
 * reachable. Stateless; the query, the filter and the open sheet all arrive as values.
 *
 * Two taps from an open group to playing: tap a poster, tap "Play here".
 */
@Composable
fun LibraryScreen(
    state: LibraryUiState,
    selectedId: MediaId?,
    onQueryChange: (String) -> Unit,
    onFilterSelect: (LibraryFilter) -> Unit,
    onSortSelect: (LibrarySort) -> Unit,
    onClearFilters: () -> Unit,
    onOpenTitle: (MediaId) -> Unit,
    onDismissSheet: () -> Unit,
    onPlay: (LibraryItem, SourceRef) -> Unit,
    onWatchTogether: (LibraryItem) -> Unit,
    onSetShared: (LibraryItem, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onAddFolder: () -> Unit,
    onOpenDevices: () -> Unit,
    onSettings: () -> Unit,
    onTabSelected: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    initialSeries: String? = null,
) {
    val palette = CineMeshTheme.colors
    val selected = selectedId?.let { id -> state.allItems().firstOrNull { it.mediaId == id } }
    var openSeries by remember(initialSeries) { mutableStateOf(initialSeries) }
    val series = openSeries?.let { key ->
        LibraryGrouping.group(state.allItems()).filterIsInstance<LibraryEntry.Series>().firstOrNull { it.key == key }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background),
    ) {
        TopBar(
            title = "Library",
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
                    message = "Reading the folders this phone can see. Big libraries take a few seconds.",
                    modifier = Modifier.padding(Spacing.md),
                )

                is LibraryState.Empty -> Box(modifier = Modifier.padding(Spacing.md)) {
                    // The first thing a new install shows, and the one empty state with an action
                    // that adds something: a folder is what turns this screen on.
                    val noFolder = library.reason == LibraryState.EmptyReason.NO_FOLDER
                    val noGroup = library.reason == LibraryState.EmptyReason.NO_GROUP
                    EmptyState(
                        title = when {
                            noFolder -> "No folder yet"
                            noGroup -> "No group, no library"
                            else -> "Nothing shared yet"
                        },
                        body = when {
                            noFolder -> "CineMesh plays the videos already on this phone. Pick a " +
                                "folder and everything inside it appears here. Nothing is uploaded " +
                                "and nothing is copied."
                            noGroup -> "The library is everything your group shares. Join a group on " +
                                "Devices and this fills up on its own."
                            else -> "You're in ${state.group.groupName ?: "a group"}, but nobody has " +
                                "a folder this phone can see. Ask a friend to turn on sharing, then " +
                                "look again."
                        },
                        actionLabel = if (noFolder) "Choose a folder" else "Open Devices",
                        onAction = if (noFolder) onAddFolder else onOpenDevices,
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
                            ActionHint.OPEN_SETTINGS, ActionHint.OPEN_HOTSPOT_SETTINGS -> onSettings
                            else -> onRefresh
                        },
                    )
                }

                is LibraryState.Content -> LibraryContent(
                    state = state,
                    onQueryChange = onQueryChange,
                    onFilterSelect = onFilterSelect,
                    onSortSelect = onSortSelect,
                    onClearFilters = onClearFilters,
                    onOpenTitle = onOpenTitle,
                    onOpenSeries = { openSeries = it },
                    onRefresh = onRefresh,
                    onAddFolder = onAddFolder,
                )
            }
        }
        BottomNav(selected = Tab.LIBRARY, onSelect = onTabSelected)
    }

    if (series != null) {
        SeriesSheet(
            series = series,
            posterPaths = state.posterPaths,
            onDismiss = { openSeries = null },
            onOpenEpisode = { onOpenTitle(it.mediaId) },
            onPlay = onPlay,
            onWatchTogether = onWatchTogether,
        )
    }

    if (selected != null) {
        TitleSheet(
            item = selected,
            posterPath = state.posterPaths[selected.mediaId.value],
            onDismiss = onDismissSheet,
            onPlay = onPlay,
            onWatchTogether = onWatchTogether,
            onSetShared = onSetShared,
        )
    }
}

@Composable
private fun LibraryContent(
    state: LibraryUiState,
    onQueryChange: (String) -> Unit,
    onFilterSelect: (LibraryFilter) -> Unit,
    onSortSelect: (LibrarySort) -> Unit,
    onClearFilters: () -> Unit,
    onOpenTitle: (MediaId) -> Unit,
    onOpenSeries: (String) -> Unit,
    onRefresh: () -> Unit,
    onAddFolder: () -> Unit,
) {
    val palette = CineMeshTheme.colors
    val visible = state.visibleItems()
    // While searching, every matching episode is shown on its own; otherwise a show is one card.
    val entries = if (state.query.isBlank()) LibraryGrouping.group(visible) else visible.map { LibraryEntry.Single(it) }

    PosterGrid(
        items = entries.map { it.toPosterData(state.posterPaths) },
        onItemClick = { poster ->
            if (poster.key.startsWith("series:")) onOpenSeries(poster.key) else onOpenTitle(MediaId.parse(poster.key))
        },
        contentPadding = PaddingValues(
            start = Spacing.md,
            end = Spacing.md,
            bottom = Spacing.lg,
        ),
        header = {
            fullSpanItem(key = "controls") {
                Column(modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.md)) {
                    SearchField(
                        value = state.query,
                        onValueChange = onQueryChange,
                        onClear = { onQueryChange("") },
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    FilterChips(
                        options = filterOptions,
                        selectedKey = state.filter.name,
                        onSelect = { key -> onFilterSelect(LibraryFilter.valueOf(key)) },
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        Text(
                            text = if (entries.size == visible.size) {
                                if (visible.size == 1) "1 title" else "${visible.size} titles"
                            } else {
                                "${entries.size} shows · ${visible.size} videos"
                            },
                            style = CineMeshTheme.typography.labelMedium,
                            color = palette.textTertiary,
                            modifier = Modifier.weight(1f),
                        )
                        ActionButton(
                            label = "Add folder",
                            onClick = onAddFolder,
                            tone = ActionTone.QUIET,
                        )
                        SortControl(selected = state.sort, onSelect = onSortSelect)
                    }
                    Spacer(Modifier.height(Spacing.sm))
                    Hairline()
                }
            }
            if (visible.isEmpty()) {
                fullSpanItem(key = "filtered-out") {
                    Column(modifier = Modifier.padding(top = Spacing.sm)) {
                        EmptyState(
                            title = "Nothing matches that",
                            body = filteredOutBody(state),
                            actionLabel = "Clear filters",
                            onAction = onClearFilters,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun SortControl(selected: LibrarySort, onSelect: (LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Pill(
            label = sortLabel(selected),
            onClick = { open = true },
            tone = Tone.ACCENT,
            contentDescription = "Sort by ${sortLabel(selected)}. Change the order.",
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LibrarySort.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = sortLabel(option),
                            style = CineMeshTheme.typography.bodyMedium,
                            color = CineMeshTheme.colors.textPrimary,
                        )
                    },
                    onClick = {
                        open = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

/**
 * A title's actions, with every phone it lives on listed first: this is where "whose phone is it
 * on, and is that phone here" gets answered before anything starts playing.
 */
@Composable
private fun TitleSheet(
    item: LibraryItem,
    posterPath: String?,
    onDismiss: () -> Unit,
    onPlay: (LibraryItem, SourceRef) -> Unit,
    onWatchTogether: (LibraryItem) -> Unit,
    onSetShared: (LibraryItem, Boolean) -> Unit,
) {
    val palette = CineMeshTheme.colors
    val runtime = CineMeshFormat.runtime(item.durationMs)
    val size = CineMeshFormat.size(item.sizeBytes)
    val subtitle = listOfNotNull(
        item.year?.toString(),
        runtime.ifEmpty { null },
        size,
        item.ownerLabel(),
    ).joinToString(" · ")
    val playableFrom = item.bestSource()

    ActionSheet(
        title = item.title,
        subtitle = subtitle,
        posterPath = posterPath,
        posterKey = item.posterKey,
        onDismiss = onDismiss,
        body = {
            Text(
                text = "LIVES ON",
                style = CineMeshTheme.typography.labelSmall,
                color = palette.textTertiary,
                modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.xxs),
            )
            if (item.sources.isEmpty()) {
                Text(
                    text = "No phone has this file right now. Ask the owner to open CineMesh again.",
                    style = CineMeshTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )
            } else {
                item.sources.forEach { source ->
                    SourceRow(
                        deviceName = source.deviceName,
                        online = source.online,
                        isSelf = source.isOwn,
                        onClick = if (source.online) {
                            { onPlay(item, source) }
                        } else {
                            null
                        },
                    )
                }
            }
            if (item.resumeAtMs != null) {
                Text(
                    text = "You stopped at " + CineMeshFormat.clock(item.resumeAtMs ?: 0L) + ".",
                    style = CineMeshTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(top = Spacing.xs),
                )
            }
            // The owner's decision sits on the title it is about, under the list of phones that have
            // it: you see who can reach it, then you say whether they should.
            if (item.isOwnedHere) {
                Box(modifier = Modifier.padding(vertical = Spacing.sm)) { Hairline() }
                ToggleRow(
                    label = "Shared with your group",
                    checked = item.sharedWithGroup,
                    supporting = if (item.sharedWithGroup) {
                        "Anyone in the group can find this title in their library."
                    } else {
                        "Private to this phone. It never appears in anyone else's library."
                    },
                    onCheckedChange = { shared -> onSetShared(item, shared) },
                )
            }
        },
        actions = listOf(
            SheetAction(
                label = if (item.resumeAtMs != null) "Resume here" else "Play here",
                onClick = { playableFrom?.let { onPlay(item, it) } },
                tone = ActionTone.PRIMARY,
                enabled = playableFrom != null,
                description = when {
                    playableFrom == null -> "No phone that has this is reachable right now."
                    // "from This phone" is what the generic sentence turns into for a local file.
                    playableFrom.isOwn -> "Starts on this phone."
                    else -> "Starts on this phone, from ${playableFrom.deviceName}."
                },
            ),
            SheetAction(
                label = "Watch together",
                onClick = { onWatchTogether(item) },
                description = "Everyone sees the same moment: play, pause and seek in sync.",
            ),
        ),
    )
}

/** A show: what to play next, then every episode by season. */
@Composable
private fun SeriesSheet(
    series: LibraryEntry.Series,
    posterPaths: Map<String, String>,
    onDismiss: () -> Unit,
    onOpenEpisode: (LibraryItem) -> Unit,
    onPlay: (LibraryItem, SourceRef) -> Unit,
    onWatchTogether: (LibraryItem) -> Unit,
) {
    val palette = CineMeshTheme.colors
    val next = series.next
    val nextSource = next.bestSource()
    val seasons = series.seasons
    var season by remember(series.key) { mutableStateOf(next.season ?: seasons.firstOrNull()) }
    val owners = series.episodes.flatMap { it.sources }.map { it.deviceName }.distinct()
    val nextLabel = CineMeshFormat.episode(next.season, next.episode) ?: "Episode"

    ActionSheet(
        title = series.title,
        subtitle = listOfNotNull(
            if (series.episodes.size == 1) "1 episode" else "${series.episodes.size} episodes",
            seasons.size.takeIf { it > 1 }?.let { "$it seasons" },
            owners.take(2).joinToString(", ").ifBlank { null },
        ).joinToString(" · "),
        posterPath = posterPaths[next.mediaId.value] ?: series.episodes.firstNotNullOfOrNull { posterPaths[it.mediaId.value] },
        posterKey = series.key,
        onDismiss = onDismiss,
        cancelLabel = "Close",
        actions = listOf(
            SheetAction(
                label = if (next.resumeAtMs != null && !next.isFinished()) "Resume $nextLabel" else "Play $nextLabel",
                onClick = { nextSource?.let { onPlay(next, it) } },
                tone = ActionTone.PRIMARY,
                enabled = nextSource != null,
                description = if (nextSource == null) "No phone with this episode is reachable right now." else null,
            ),
            SheetAction(
                label = "Watch $nextLabel together",
                onClick = { onWatchTogether(next) },
                description = "Play, pause and seek in sync with friends.",
            ),
        ),
        body = {
            if (seasons.size > 1) {
                FilterChips(
                    options = seasons.map { FilterOption(key = it.toString(), label = "Season $it") },
                    selectedKey = season?.toString() ?: "",
                    onSelect = { season = it.toIntOrNull() },
                )
                Spacer(Modifier.height(Spacing.xs))
            }
            series.ordered
                .filter { seasons.size <= 1 || it.season == season }
                .forEach { episode ->
                    EpisodeRow(
                        episode = episode,
                        isNext = episode.mediaId == next.mediaId,
                        onClick = { onOpenEpisode(episode) },
                    )
                }
        },
    )
}

@Composable
private fun EpisodeRow(episode: LibraryItem, isNext: Boolean, onClick: () -> Unit) {
    val palette = CineMeshTheme.colors
    val label = CineMeshFormat.episode(episode.season, episode.episode) ?: "—"
    val fraction = CineMeshFormat.progressFraction(episode.resumeAtMs, episode.durationMs)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(if (isNext) palette.accentQuiet else palette.surfaceRaised)
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = episode.episode?.toString() ?: label,
            style = CineMeshTheme.typography.titleLarge,
            color = if (isNext) palette.accent else palette.textTertiary,
            modifier = Modifier.width(40.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = listOfNotNull(label, CineMeshFormat.runtime(episode.durationMs).ifEmpty { null }).joinToString(" · "),
                style = CineMeshTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            Text(
                text = when {
                    !episode.isPlayable -> "Offline · ${episode.ownerLabel()}"
                    episode.isFinished() -> "Watched · ${episode.ownerLabel()}"
                    else -> episode.ownerLabel()
                },
                style = CineMeshTheme.typography.bodySmall,
                color = palette.textTertiary,
            )
            if (fraction != null && fraction > 0f) {
                Spacer(Modifier.height(4.dp))
                ResumeBar(fraction = fraction, fillColor = palette.accent, trackColor = palette.hairline)
            }
        }
        Icon(
            imageVector = Icons.Rounded.PlayCircle,
            contentDescription = "Play $label",
            tint = if (episode.isPlayable) palette.accent else palette.textTertiary,
            modifier = Modifier.size(30.dp),
        )
    }
}

/** A grid card for one title or a whole show. */
private fun LibraryEntry.toPosterData(posterPaths: Map<String, String>): PosterData = when (this) {
    is LibraryEntry.Single -> item.toPosterData(posterPaths[item.mediaId.value])
    is LibraryEntry.Series -> {
        val next = next
        val count = episodes.size
        val seasonsText = seasons.takeIf { it.size > 1 }?.let { "${it.size} seasons" }
        PosterData(
            key = key,
            title = title,
            posterKey = key,
            contentDescription = "$title, series, $count episodes, on ${next.ownerLabel()}",
            eyebrow = listOfNotNull("Series", seasonsText ?: "$count episodes").joinToString(" · "),
            meta = next.ownerLabel(),
            available = isPlayable,
            resumeFraction = CineMeshFormat.progressFraction(next.resumeAtMs, next.durationMs),
            private = false,
            posterPath = posterPaths[next.mediaId.value] ?: episodes.firstNotNullOfOrNull { posterPaths[it.mediaId.value] },
        )
    }
}

private val filterOptions = listOf(
    FilterOption(key = LibraryFilter.ALL.name, label = "All"),
    FilterOption(key = LibraryFilter.MOVIES.name, label = "Movies"),
    FilterOption(key = LibraryFilter.SERIES.name, label = "Series"),
    FilterOption(key = LibraryFilter.MINE.name, label = "Mine"),
    FilterOption(key = LibraryFilter.AVAILABLE.name, label = "Available"),
)

private fun sortLabel(sort: LibrarySort): String = when (sort) {
    LibrarySort.RECENTLY_ADDED -> "Newest"
    LibrarySort.TITLE -> "A to Z"
    LibrarySort.DURATION -> "Longest"
}

private fun filteredOutBody(state: LibraryUiState): String {
    val filterWord = when (state.filter) {
        LibraryFilter.ALL -> ""
        LibraryFilter.MOVIES -> "movies"
        LibraryFilter.SERIES -> "series"
        LibraryFilter.MINE -> "titles on this phone"
        LibraryFilter.AVAILABLE -> "titles you can play right now"
    }
    val because = when {
        state.query.isNotBlank() && filterWord.isNotEmpty() -> "Nothing here is a $filterWord matching \"${state.query}\"."
        state.query.isNotBlank() -> "No title contains \"${state.query}\"."
        filterWord.isNotEmpty() -> "None of the ${state.allItems().size} titles are $filterWord."
        else -> "Nothing here matches the current filters."
    }
    return "$because Clear the filters to see the whole library again."
}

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
    ActionHint.CHOOSE_ANOTHER_SOURCE -> "Pick another title"
    ActionHint.OPEN_STORAGE_SETTINGS -> "Open storage settings"
    ActionHint.UPDATE_APP -> "Update CineMesh"
    ActionHint.OPEN_HOTSPOT_SETTINGS -> "Open hotspot settings"
}

@Preview(name = "Library, dark", heightDp = 1000)
@Composable
private fun LibraryScreenPreview() {
    CineMeshPreview(pagePadding = 0.dp) {
        LibraryScreen(
            state = demoLibraryState(),
            selectedId = null,
            onQueryChange = {},
            onFilterSelect = {},
            onSortSelect = {},
            onClearFilters = {},
            onOpenTitle = {},
            onDismissSheet = {},
            onPlay = { _, _ -> },
            onWatchTogether = {},
            onSetShared = { _, _ -> },
            onRefresh = {},
            onAddFolder = {},
            onOpenDevices = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}

@Preview(name = "Library, filtered out", heightDp = 800)
@Composable
private fun LibraryFilteredPreview() {
    CineMeshPreview(pagePadding = 0.dp, darkTheme = false) {
        LibraryScreen(
            state = demoLibraryState().copy(query = "tidewater", filter = LibraryFilter.MOVIES),
            selectedId = null,
            onQueryChange = {},
            onFilterSelect = {},
            onSortSelect = {},
            onClearFilters = {},
            onOpenTitle = {},
            onDismissSheet = {},
            onPlay = { _, _ -> },
            onWatchTogether = {},
            onSetShared = { _, _ -> },
            onRefresh = {},
            onAddFolder = {},
            onOpenDevices = {},
            onSettings = {},
            onTabSelected = {},
        )
    }
}
