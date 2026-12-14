package com.cinemesh.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cinemesh.core.designsystem.component.Tab
import com.cinemesh.core.domain.GroupRepository
import com.cinemesh.core.domain.LibraryRepository
import com.cinemesh.core.domain.SharingController
import com.cinemesh.core.model.MediaId
import kotlinx.coroutines.launch

/**
 * The thin edge of Home: it collects the three flows the screen needs and hands the screen a
 * value plus callbacks.
 *
 * The repositories arrive as parameters and are never constructed here, so `:app` owns their
 * lifetime and this module stays testable against a fake.
 */
@Composable
fun HomeRoute(
    libraryRepository: LibraryRepository,
    groupRepository: GroupRepository,
    sharingController: SharingController,
    onPlay: (MediaId) -> Unit = {},
    onResume: (MediaId) -> Unit = {},
    onSeeAll: () -> Unit = {},
    onOpenTogether: () -> Unit = {},
    onOpenDevices: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onTabSelected: (Tab) -> Unit = {},
    /** `mediaId → poster file`, as the extractor publishes them; empty means duotone for now. */
    posterPaths: Map<String, String> = emptyMap(),
    onOpenSeries: (String) -> Unit = {},
    onWatchTogether: (MediaId) -> Unit = {},
) {
    val library by libraryRepository.state.collectAsStateWithLifecycle()
    val group by groupRepository.state.collectAsStateWithLifecycle()
    val sharing by sharingController.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // A first look at the library, and the retry the error state offers.
    LaunchedEffect(libraryRepository) { libraryRepository.refresh() }

    HomeScreen(
        state = HomeUiState(library = library, group = group, sharing = sharing, posterPaths = posterPaths),
        onContinueWatching = { item -> onResume(item.mediaId) },
        onTitleClick = { item -> onPlay(item.mediaId) },
        onSeeAll = onSeeAll,
        onOpenTogether = onOpenTogether,
        onOpenDevices = onOpenDevices,
        onRetry = { scope.launch { libraryRepository.refresh() } },
        onSettings = onOpenSettings,
        onTabSelected = onTabSelected,
        onOpenSeries = onOpenSeries,
        onWatchTogether = { item -> onWatchTogether(item.mediaId) },
    )
}
