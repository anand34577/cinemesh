package com.cinemesh.feature.home

import com.cinemesh.core.designsystem.component.PosterData
import com.cinemesh.core.designsystem.format.CineMeshFormat
import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryQuery
import com.cinemesh.core.domain.LibrarySort
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.SharingState

/**
 * Everything the home screen draws, in one value. The screen is a pure function of it, so every
 * combination - loading, empty, offline, twelve posters - is reachable in a preview.
 */
data class HomeUiState(
    val library: LibraryState = LibraryState.Loading,
    val group: GroupState = GroupState(),
    val sharing: SharingState = SharingState(),
    /**
     * Rooms are not in the ports yet, so this is always zero and the card says so honestly.
     * TODO: `core:domain` exposes no room state; when a room port lands, carry open room name,
     * member count and what is playing here and let the card list them.
     */
    val openRoomCount: Int = 0,
    /** `mediaId → poster file path`: what the extractor has drawn so far, and it grows as it does. */
    val posterPaths: Map<String, String> = emptyMap(),
)

/** Titles somebody has started, most recently added first. */
fun HomeUiState.continueWatching(): List<LibraryItem> {
    val items = (library as? LibraryState.Content)?.items.orEmpty()
    return LibraryQuery.apply(items.filter { it.resumeAtMs != null }, sort = LibrarySort.RECENTLY_ADDED)
}

/** Everything else, in the order the library would show it without a query. */
fun HomeUiState.recentlyAdded(): List<LibraryItem> {
    val items = (library as? LibraryState.Content)?.items.orEmpty()
    return LibraryQuery.apply(items, sort = LibrarySort.RECENTLY_ADDED)
}

/** One plain sentence about the library, used under the screen title. */
fun HomeUiState.subtitle(): String {
    val items = (library as? LibraryState.Content)?.items
    if (items == null) {
        // Three different nothings, said three different ways: still reading, no folder on this
        // phone yet, or a group that shares nothing this phone can see.
        val empty = library as? LibraryState.Empty
        return when {
            empty == null -> "Looking for titles on this Wi-Fi"
            empty.reason == LibraryState.EmptyReason.NO_FOLDER -> "It starts with a folder on this phone"
            else -> "Nobody has shared anything yet"
        }
    }
    if (items.isEmpty()) return "Nobody has shared anything yet"
    // The same count the Library screen shows: phones that are here now, not phones that once had
    // the file. Two screens saying "from 4 phones" and "from 3 phones" about one library is a bug
    // in the words, not a subtlety.
    val phones = items.flatMap { it.sources }.filter { it.online }.map { it.deviceId }.distinct().size
    val started = items.count { it.resumeAtMs != null }
    val titles = if (items.size == 1) "1 title" else "${items.size} titles"
    val from = if (phones == 1) "1 phone" else "$phones phones"
    return when (started) {
        0 -> "$titles from $from"
        1 -> "$titles from $from · 1 started"
        else -> "$titles from $from · $started started"
    }
}

/**
 * A title as the library and the home row both paint it: the poster key decides the colour, the
 * owner is spelled out, and an unreachable title says so in the card's own sentence.
 */
fun LibraryItem.toPosterData(posterPath: String? = null): PosterData {
    val episodeLabel = CineMeshFormat.episode(season, episode)
    val runtime = CineMeshFormat.runtime(durationMs)
    val eyebrow = listOfNotNull(year?.toString(), episodeLabel, runtime.ifEmpty { null })
        .joinToString(" · ")
    val owner = ownerLabel()
    val availability = if (isPlayable) "available" else "offline"
    val resume = resumeAtMs?.let { " · " + CineMeshFormat.resumeSentence(it, durationMs) }.orEmpty()
    // "Private" is this phone's decision about its own file. A friend's title is theirs to
    // share or hold back, so the badge and the sentence are left off entirely: a viewer must
    // never be shown a switch it does not own (ADR-0018).
    val privacy = if (sharedWithGroup || !isOwnedHere) "" else ", private to this phone"
    return PosterData(
        key = mediaId.value,
        title = title,
        posterKey = posterKey,
        contentDescription = "$title, $eyebrow, on $owner, $availability$resume$privacy",
        eyebrow = eyebrow.ifEmpty { null },
        meta = owner,
        available = isPlayable,
        resumeFraction = CineMeshFormat.progressFraction(resumeAtMs, durationMs),
        private = isOwnedHere && !sharedWithGroup,
        posterPath = posterPath,
    )
}

/** Whose phone a title is on, in words a person would use: never a device id. */
fun LibraryItem.ownerLabel(): String {
    if (sources.isEmpty()) return "not on any phone yet"
    if (isOwnedHere) {
        val others = sources.count { !it.isOwn }
        return if (others == 0) "This phone" else "This phone + $others"
    }
    val first = sources.first()
    return if (sources.size == 1) first.deviceName else "${first.deviceName} + ${sources.size - 1}"
}

/** A short label for a title in a list that already names it elsewhere. */
fun LibraryItem.shortLabel(): String = CineMeshFormat.episode(season, episode) ?: (year?.toString() ?: "")
