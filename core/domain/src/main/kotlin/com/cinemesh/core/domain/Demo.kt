package com.cinemesh.core.domain

import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.TitleKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/**
 * Search, filter and sort as pure functions, so the library screen holds no logic and the
 * behaviour is testable without a UI.
 */
object LibraryQuery {

    fun apply(
        items: List<LibraryItem>,
        query: String = "",
        filter: LibraryFilter = LibraryFilter.ALL,
        sort: LibrarySort = LibrarySort.RECENTLY_ADDED,
    ): List<LibraryItem> {
        val needle = query.trim().lowercase()
        val filtered = items.asSequence()
            .filter { item ->
                when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.MOVIES -> item.kind == TitleKind.MOVIE
                    LibraryFilter.SERIES -> item.kind == TitleKind.EPISODE
                    LibraryFilter.MINE -> item.isOwnedHere
                    LibraryFilter.AVAILABLE -> item.isPlayable
                }
            }
            .filter { item ->
                needle.isEmpty() ||
                    item.title.lowercase().contains(needle) ||
                    item.year?.toString() == needle
            }
            .toList()

        return when (sort) {
            LibrarySort.RECENTLY_ADDED -> filtered.sortedByDescending { it.addedAtMs }
            LibrarySort.TITLE -> filtered.sortedBy { it.sortKey() }
            LibrarySort.DURATION -> filtered.sortedByDescending { it.durationMs ?: 0L }
        }
    }

    /** Series sort by name, then season, then episode: an episode list must read in order. */
    private fun LibraryItem.sortKey(): String = buildString {
        append(title.lowercase())
        season?.let { append("%02d".format(it)) }
        episode?.let { append("%03d".format(it)) }
    }
}

/**
 * A believable library so the app can be built and reviewed before a second phone exists.
 *
 * This is deliberately *not* random: it exercises the states the UI has to handle — a title with
 * two sources where one is offline, a series with several episodes, one heavy 4K file that the
 * capacity maths warns about, and two titles with resume positions. Nothing here is read from
 * disk, and every id is derived from the title so it is stable between runs.
 */
class DemoLibraryRepository(
    private val nowMs: () -> Long = System::currentTimeMillis,
) : LibraryRepository {

    private val self = DeviceId.of(ByteArray(16) { 0x11 })
    private val mira = DeviceId.of(ByteArray(16) { 0x22 })
    private val jonah = DeviceId.of(ByteArray(16) { 0x33 })
    private val fold = DeviceId.of(ByteArray(16) { 0x44 })

    private val progress = HashMap<MediaId, Long>()

    private val _state = MutableStateFlow<LibraryState>(LibraryState.Loading)
    override val state: StateFlow<LibraryState> = _state.asStateFlow()

    private val _folders = MutableStateFlow(
        listOf(
            SharedFolder(
                treeUri = "demo://films",
                name = "Films",
                titleCount = catalogue().size,
                sharedCount = catalogue().count { it.sharedWithGroup },
                shared = true,
            ),
        ),
    )
    override val folders: StateFlow<List<SharedFolder>> = _folders.asStateFlow()

    override suspend fun addFolder(treeUri: String) = Unit

    /** The demo has no peers to hear from; the grid it describes is already in memory. */
    override fun onPeersChanged() = Unit

    /**
     * The demo catalogue has no folders to publish from, so the switches move the flag the previews
     * draw and nothing else. The real repository is the one that reaches a peer.
     */
    override suspend fun setTitleShared(mediaId: MediaId, shared: Boolean) {
        (_state.value as? LibraryState.Content)?.let { content ->
            _state.value = content.copy(
                items = content.items.map {
                    if (it.mediaId == mediaId) it.copy(sharedWithGroup = shared) else it
                },
            )
        }
    }

    override suspend fun setFolderShared(treeUri: String, shared: Boolean) {
        _folders.value = _folders.value.map { folder ->
            if (folder.treeUri != treeUri) {
                folder
            } else {
                folder.copy(
                    shared = shared,
                    sharedCount = if (shared) folder.titleCount else 0,
                )
            }
        }
    }

    override suspend fun removeFolder(treeUri: String) {
        _folders.value = _folders.value.filterNot { it.treeUri == treeUri }
    }

    override suspend fun refresh() {
        _state.value = LibraryState.Content(items = catalogue().map { item ->
            progress[item.mediaId]?.let { item.copy(resumeAtMs = it) } ?: item
        }, lastUpdatedMs = nowMs())
    }

    override suspend fun recordProgress(mediaId: MediaId, positionMs: Long) {
        progress[mediaId] = positionMs
        (_state.value as? LibraryState.Content)?.let { content ->
            _state.value = content.copy(items = content.items.map {
                if (it.mediaId == mediaId) it.copy(resumeAtMs = positionMs) else it
            })
        }
    }

    override suspend fun clearProgress(mediaId: MediaId) {
        progress.remove(mediaId)
        (_state.value as? LibraryState.Content)?.let { content ->
            _state.value = content.copy(items = content.items.map {
                if (it.mediaId == mediaId) it.copy(resumeAtMs = null) else it
            })
        }
    }

    /**
     * A stable id derived from the title tuple, by hashing it.
     *
     * The first version folded the seed's bytes into sixteen by index, which silently dropped the
     * tail of any seed longer than sixteen characters: `Second Signal/2/1` and `Second Signal/2/2`
     * are seventeen bytes, so both episodes got one id and the home grid crashed on a duplicate
     * key. Hashing the whole seed is the fix, and it is what the contract does for `deviceId`.
     */
    private fun id(title: String, season: Int = 0, episode: Int = 0): MediaId {
        val digest = MessageDigest.getInstance("SHA-256").digest("$title/$season/$episode".toByteArray())
        return MediaId.of(digest.copyOf(16))
    }

    private fun catalogue(): List<LibraryItem> {
        val base = nowMs() - 86_400_000L * 3
        var cursor = base

        // Kotlin has no compound-assignment expressions, so the counter advances in a block.
        fun stamp(): Long {
            cursor += 3_600_000L
            return cursor
        }

        val movies = listOf(
            Triple("The Salt Road", 2019, 118),
            Triple("Nightfall Protocol", 2021, 132),
            Triple("A Quiet Cartography", 2016, 97),
            Triple("Halcyon Drift", 2023, 124),
            Triple("The Lamplighter's Daughter", 2013, 108),
            Triple("Grain & Ember", 2020, 89),
        ).map { (title, year, minutes) ->
            LibraryItem(
                mediaId = id(title),
                title = title,
                kind = TitleKind.MOVIE,
                year = year,
                durationMs = minutes * 60_000L,
                sizeBytes = minutes * 60_000L / 1000 * 1_000_000L, // ~8 Mbps: the reference bitrate
                videoHeight = if (title == "Halcyon Drift") 2160 else 1080,
                sources = when (title) {
                    "The Salt Road" -> listOf(SourceRef(self, "This phone", online = true, isOwn = true))
                    "Nightfall Protocol" -> listOf(SourceRef(jonah, "Jonah's S22", online = false, isOwn = false))
                    "Halcyon Drift" -> listOf(
                        SourceRef(mira, "Mira's Pixel", online = true, isOwn = false),
                        SourceRef(self, "This phone", online = true, isOwn = true),
                    )
                    "A Quiet Cartography" -> listOf(SourceRef(mira, "Mira's Pixel", online = true, isOwn = false))
                    "The Lamplighter's Daughter" -> listOf(SourceRef(fold, "Priya's Fold", online = true, isOwn = false))
                    else -> listOf(SourceRef(self, "This phone", online = true, isOwn = true))
                }.let { sources ->
                    if (title == "Halcyon Drift") sources else sources
                },
                resumeAtMs = when (title) {
                    "The Salt Road" -> 41L * 60_000L + 12_000L
                    "A Quiet Cartography" -> 8L * 60_000L
                    else -> null
                },
                addedAtMs = stamp(),
            )
        }

        // A 4K file is 18 GB, which the capacity maths says one phone cannot serve to three people.
        val heavy = movies.first { it.title == "Halcyon Drift" }.copy(sizeBytes = 18_000_000_000L)

        val tidewater = (1..4).map { episode ->
            LibraryItem(
                mediaId = id("Tidewater", 1, episode),
                title = "Tidewater",
                kind = TitleKind.EPISODE,
                season = 1,
                episode = episode,
                year = 2022,
                durationMs = 52 * 60_000L,
                sizeBytes = 52 * 60_000L / 1000 * 1_000_000L,
                videoHeight = 1080,
                sources = listOf(SourceRef(mira, "Mira's Pixel", online = true, isOwn = false)),
                addedAtMs = stamp(),
            )
        }

        val secondSignal = (1..2).map { episode ->
            LibraryItem(
                mediaId = id("Second Signal", 2, episode),
                title = "Second Signal",
                kind = TitleKind.EPISODE,
                season = 2,
                episode = episode,
                year = 2024,
                durationMs = 45 * 60_000L,
                sizeBytes = 45 * 60_000L / 1000 * 1_100_000L,
                videoHeight = 1080,
                sources = listOf(SourceRef(self, "This phone", online = true, isOwn = true)),
                addedAtMs = stamp(),
            )
        }

        return (movies.filterNot { it.title == "Halcyon Drift" } + heavy + tidewater + secondSignal)
            .sortedByDescending { it.addedAtMs }
    }
}

/** A group of three friends, one of them offline, matching the demo library's sources. */
class DemoGroupRepository(
    private val nowMs: () -> Long = System::currentTimeMillis,
) : GroupRepository {

    private val self = PeerSummary(
        deviceId = DeviceId.of(ByteArray(16) { 0x11 }),
        displayName = "This phone",
        online = true,
        isSelf = true,
        sharing = true,
        sharedTitleCount = 8,
        batteryPct = 76,
        lastSeenMs = nowMs(),
    )

    private val _state = MutableStateFlow(
        GroupState(
            joined = true,
            groupName = "Living room",
            selfName = self.displayName,
            peers = listOf(
                self,
                PeerSummary(
                    deviceId = DeviceId.of(ByteArray(16) { 0x22 }),
                    displayName = "Mira's Pixel",
                    online = true,
                    sharing = true,
                    streamsServed = 2,
                    batteryPct = 54,
                    sharedTitleCount = 6,
                    lastSeenMs = nowMs() - 4_000,
                ),
                PeerSummary(
                    deviceId = DeviceId.of(ByteArray(16) { 0x33 }),
                    displayName = "Jonah's S22",
                    online = false,
                    sharing = false,
                    batteryPct = null,
                    sharedTitleCount = 1,
                    lastSeenMs = nowMs() - 640_000,
                ),
                PeerSummary(
                    deviceId = DeviceId.of(ByteArray(16) { 0x44 }),
                    displayName = "Priya's Fold",
                    online = true,
                    sharing = true,
                    streamsServed = 1,
                    batteryPct = 31,
                    sharedTitleCount = 5,
                    lastSeenMs = nowMs() - 12_000,
                ),
            ),
        ),
    )
    override val state: StateFlow<GroupState> = _state.asStateFlow()

    override suspend fun startGroup(displayName: String) {
        _state.value = _state.value.copy(joined = true, groupName = "New group", selfName = displayName)
    }

    override suspend fun joinWithCode(code: String, host: String?) {
        _state.value = _state.value.copy(joined = true, groupName = "Living room")
    }

    override suspend fun answerJoin(approved: Boolean) = Unit

    override suspend fun leave() {
        _state.value = GroupState(joined = false)
    }
}

class DemoSharingController : SharingController {
    private val _state = MutableStateFlow(
        SharingState(
            enabled = true,
            sharedFolderCount = 2,
            activeStreams = 2,
            uploadingKbps = 16_400,
            batteryPct = 76,
            lowBatteryStopPct = Cinemesh.LOW_BATTERY_STOP_PCT,
        ),
    )
    override val state: StateFlow<SharingState> = _state.asStateFlow()

    override suspend fun start() {
        _state.value = _state.value.copy(enabled = true)
    }

    override suspend fun stop() {
        _state.value = _state.value.copy(enabled = false, activeStreams = 0, uploadingKbps = 0)
    }

    override suspend fun stopStream(streamId: String) {
        _state.value = _state.value.copy(activeStreams = (_state.value.activeStreams - 1).coerceAtLeast(0))
    }

    override suspend fun stopEverything() {
        _state.value = _state.value.copy(enabled = false, activeStreams = 0, uploadingKbps = 0)
    }
}
