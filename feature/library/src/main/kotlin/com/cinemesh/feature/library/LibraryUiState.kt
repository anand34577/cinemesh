package com.cinemesh.feature.library

import com.cinemesh.core.designsystem.component.PosterData
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.LibraryFilter
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryQuery
import com.cinemesh.core.domain.LibrarySort
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.SharingState
import com.cinemesh.core.domain.SourceRef

/**
 * What the library screen is showing, including what the user typed. Search, filter and sort all
 * feed [visibleItems], which is the pure domain query, so what the screen paints and what a test
 * checks are the same function.
 */
data class LibraryUiState(
    val library: LibraryState = LibraryState.Loading,
    val group: GroupState = GroupState(),
    val sharing: SharingState = SharingState(),
    val query: String = "",
    val filter: LibraryFilter = LibraryFilter.ALL,
    val sort: LibrarySort = LibrarySort.RECENTLY_ADDED,
    /** `mediaId → poster file path`: what the extractor has drawn so far, and it grows as it does. */
    val posterPaths: Map<String, String> = emptyMap(),
)

/** Every title the library holds, before the query. */
fun LibraryUiState.allItems(): List<LibraryItem> =
    (library as? LibraryState.Content)?.items.orEmpty()

/** What the grid actually draws. Filtering and sorting are the domain's, not the UI's. */
fun LibraryUiState.visibleItems(): List<LibraryItem> = LibraryQuery.apply(
    items = allItems(),
    query = query,
    filter = filter,
    sort = sort,
)

/** True when the library has titles but the current search or filter hides all of them. */
fun LibraryUiState.isFilteredOut(): Boolean = allItems().isNotEmpty() && visibleItems().isEmpty()

/**
 * The phone a "Play here" tap should start from: this phone if it has the file, otherwise the
 * first reachable phone. Null means nothing can serve it right now, and the sheet says so.
 */
fun LibraryItem.bestSource(): SourceRef? =
    sources.firstOrNull { it.isOwn && it.online } ?: sources.firstOrNull { it.online }

/** How many phones this phone can actually reach, for the line under the title. */
fun LibraryUiState.reachablePhoneCount(): Int =
    allItems().flatMap { it.sources }.filter { it.online }.map { it.deviceId }.distinct().size

/** One plain sentence under the screen title: how much is here and where it came from. */
fun LibraryUiState.subtitle(): String {
    val all = allItems()
    val visible = visibleItems()
    val phones = reachablePhoneCount()
    val phoneText = if (phones == 1) "1 phone" else "$phones phones"
    return when {
        // An empty library is empty for one of two reasons now, and the sentence under the title has
        // to name the right one: nothing on this phone yet, or nothing shared with it.
        all.isEmpty() -> if (
            library is LibraryState.Empty &&
            library.reason == LibraryState.EmptyReason.NO_FOLDER
        ) {
            "Nothing on this phone yet"
        } else {
            "Nothing shared with this phone yet"
        }

        visible.size == all.size -> "${all.size} titles from $phoneText"
        else -> "${visible.size} of ${all.size} titles"
    }
}

/** A title as a poster: the same rules Home uses, so a cover never changes between screens. */
fun LibraryItem.toPosterData(posterPath: String? = null): PosterData {
    val episodeLabel = CineMeshFormat.episode(season, episode)
    val runtime = CineMeshFormat.runtime(durationMs)
    val eyebrow = listOfNotNull(year?.toString(), episodeLabel, runtime.ifEmpty { null })
        .joinToString(" · ")
    val owner = ownerLabel()
    val availability = if (isPlayable) "available" else "offline"
    // "Private" is this phone's decision about its own file. A friend's title is theirs to
    // share or hold back, so the badge and the sentence are left off entirely: a viewer must
    // never be shown a switch it does not own (ADR-0018).
    val privacy = if (sharedWithGroup || !isOwnedHere) "" else ", private to this phone"
    return PosterData(
        key = mediaId.value,
        title = title,
        posterKey = posterKey,
        contentDescription = "$title, $eyebrow, on $owner, $availability$privacy",
        eyebrow = eyebrow.ifEmpty { null },
        meta = owner,
        available = isPlayable,
        resumeFraction = CineMeshFormat.progressFraction(resumeAtMs, durationMs),
        private = isOwnedHere && !sharedWithGroup,
        posterPath = posterPath,
    )
}

/** Whose phone a title is on, in words, never an id. */
fun LibraryItem.ownerLabel(): String {
    if (sources.isEmpty()) return "not on any phone yet"
    if (isOwnedHere) {
        val others = sources.count { !it.isOwn }
        return if (others == 0) "This phone" else "This phone + $others"
    }
    val first = sources.first()
    return if (sources.size == 1) first.deviceName else "${first.deviceName} + ${sources.size - 1}"
}
