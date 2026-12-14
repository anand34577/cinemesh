package com.cinemesh.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.domain.GroupRepository
import com.cinemesh.core.domain.LibraryFilter
import com.cinemesh.core.domain.LibraryRepository
import com.cinemesh.core.domain.LibrarySort
import com.cinemesh.core.domain.SharingController
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import kotlinx.coroutines.launch

/**
 * The thin edge of the library: flows in, values and callbacks out.
 *
 * The search text, the filter, the sort and which title's sheet is open are this screen's own
 * business, so they live here and the screen stays a pure function of them. Repositories arrive
 * as parameters; nothing is constructed in a feature module.
 */
@Composable
fun LibraryRoute(
    libraryRepository: LibraryRepository,
    groupRepository: GroupRepository,
    sharingController: SharingController,
    onPlay: (MediaId, DeviceId) -> Unit = { _, _ -> },
    onWatchTogether: (MediaId) -> Unit = {},
    onAddFolder: () -> Unit = {},
    onOpenDevices: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onTabSelected: (Tab) -> Unit = {},
    /** `mediaId → poster file`, as the extractor publishes them; empty means duotone for now. */
    posterPaths: Map<String, String> = emptyMap(),
    /** A series to open on arrival, e.g. from a series card on Home. */
    initialSeries: String? = null,
) {
    val library by libraryRepository.state.collectAsStateWithLifecycle()
    val group by groupRepository.state.collectAsStateWithLifecycle()
    val sharing by sharingController.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var sort by remember { mutableStateOf(LibrarySort.RECENTLY_ADDED) }
    var selectedId by remember { mutableStateOf<MediaId?>(null) }

    LaunchedEffect(libraryRepository) { libraryRepository.refresh() }

    LibraryScreen(
        state = LibraryUiState(
            library = library,
            group = group,
            sharing = sharing,
            query = query,
            filter = filter,
            sort = sort,
            posterPaths = posterPaths,
        ),
        selectedId = selectedId,
        onQueryChange = { query = it },
        onFilterSelect = { filter = it },
        onSortSelect = { sort = it },
        onClearFilters = {
            query = ""
            filter = LibraryFilter.ALL
        },
        onOpenTitle = { id -> selectedId = id },
        onDismissSheet = { selectedId = null },
        onPlay = { item, source ->
            selectedId = null
            onPlay(item.mediaId, source.deviceId)
        },
        onWatchTogether = { item ->
            selectedId = null
            onWatchTogether(item.mediaId)
        },
        // The sheet stays open: withdrawing a title is a decision made while looking at what it is,
        // and closing the sheet would hide the switch that just moved.
        onSetShared = { item, shared ->
            scope.launch { libraryRepository.setTitleShared(item.mediaId, shared) }
        },
        onRefresh = { scope.launch { libraryRepository.refresh() } },
        onAddFolder = onAddFolder,
        onOpenDevices = onOpenDevices,
        onSettings = onOpenSettings,
        onTabSelected = onTabSelected,
        initialSeries = initialSeries,
    )
}
