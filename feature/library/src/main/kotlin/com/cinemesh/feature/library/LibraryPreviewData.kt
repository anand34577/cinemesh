package com.cinemesh.feature.library

import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.LibraryItem
import com.cinemesh.core.domain.LibraryState
import com.cinemesh.core.domain.PeerSummary
import com.cinemesh.core.domain.SharingState
import com.cinemesh.core.domain.SourceRef
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.MediaId
import com.cinemesh.core.model.TitleKind

/**
 * A preview library with the awkward cases in it: a title on two phones, a series with episodes,
 * a title that only lives on a phone that is away, and a heavy 4K file.
 */
internal fun demoLibraryState(): LibraryUiState {
    val self = DeviceId.of(ByteArray(16) { 0x11 })
    val mira = DeviceId.of(ByteArray(16) { 0x22 })
    val jonah = DeviceId.of(ByteArray(16) { 0x33 })
    val fold = DeviceId.of(ByteArray(16) { 0x44 })

    fun item(
        seed: Int,
        title: String,
        year: Int,
        minutes: Int,
        sources: List<SourceRef>,
        kind: TitleKind = TitleKind.MOVIE,
        season: Int? = null,
        episode: Int? = null,
        resumeAtMs: Long? = null,
        addedAtMs: Long = 1_760_000_000_000L,
        sizeBytes: Long = 0L,
    ) = LibraryItem(
        mediaId = MediaId.of(ByteArray(16) { index -> (seed * 29 + index * 11).toByte() }),
        title = title,
        kind = kind,
        season = season,
        episode = episode,
        year = year,
        durationMs = minutes * 60_000L,
        sizeBytes = sizeBytes,
        videoHeight = 1080,
        sources = sources,
        resumeAtMs = resumeAtMs,
        addedAtMs = addedAtMs,
        posterKey = title,
    )

    val items = listOf(
        item(
            seed = 1,
            title = "Halcyon Drift",
            year = 2023,
            minutes = 124,
            sources = listOf(
                SourceRef(mira, "Mira's Pixel", online = true, isOwn = false),
                SourceRef(self, "This phone", online = true, isOwn = true),
            ),
            resumeAtMs = 41L * 60_000L + 12_000L,
            sizeBytes = 18_000_000_000L,
        ),
        item(
            seed = 2,
            title = "The Salt Road",
            year = 2019,
            minutes = 118,
            sources = listOf(SourceRef(self, "This phone", online = true, isOwn = true)),
            addedAtMs = 1_759_990_000_000L,
        ),
        item(
            seed = 3,
            title = "Tidewater",
            year = 2022,
            minutes = 52,
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 1,
            sources = listOf(SourceRef(mira, "Mira's Pixel", online = true, isOwn = false)),
            addedAtMs = 1_759_985_000_000L,
        ),
        item(
            seed = 4,
            title = "Tidewater",
            year = 2022,
            minutes = 52,
            kind = TitleKind.EPISODE,
            season = 1,
            episode = 2,
            sources = listOf(SourceRef(mira, "Mira's Pixel", online = true, isOwn = false)),
            addedAtMs = 1_759_980_000_000L,
        ),
        item(
            seed = 5,
            title = "Nightfall Protocol",
            year = 2021,
            minutes = 132,
            sources = listOf(SourceRef(jonah, "Jonah's S22", online = false, isOwn = false)),
            addedAtMs = 1_759_970_000_000L,
        ),
        item(
            seed = 6,
            title = "A Quiet Cartography",
            year = 2016,
            minutes = 97,
            sources = listOf(SourceRef(mira, "Mira's Pixel", online = true, isOwn = false)),
            addedAtMs = 1_759_960_000_000L,
        ),
        item(
            seed = 7,
            title = "The Lamplighter's Daughter",
            year = 2013,
            minutes = 108,
            sources = listOf(SourceRef(fold, "Priya's Fold", online = true, isOwn = false)),
            addedAtMs = 1_759_950_000_000L,
        ),
        item(
            seed = 8,
            title = "Grain & Ember",
            year = 2020,
            minutes = 89,
            sources = listOf(SourceRef(self, "This phone", online = true, isOwn = true)),
            addedAtMs = 1_759_940_000_000L,
        ),
        item(
            seed = 9,
            title = "Second Signal",
            year = 2024,
            minutes = 45,
            kind = TitleKind.EPISODE,
            season = 2,
            episode = 3,
            sources = listOf(SourceRef(self, "This phone", online = true, isOwn = true)),
            addedAtMs = 1_759_930_000_000L,
        ),
    )

    val peers = listOf(
        PeerSummary(deviceId = self, displayName = "This phone", online = true, isSelf = true, sharing = true, sharedTitleCount = 4, batteryPct = 76),
        PeerSummary(deviceId = mira, displayName = "Mira's Pixel", online = true, sharing = true, streamsServed = 2, sharedTitleCount = 6, batteryPct = 54, lastSeenMs = 1_760_000_000_000L),
        PeerSummary(deviceId = jonah, displayName = "Jonah's S22", online = false, sharedTitleCount = 1, lastSeenMs = 1_759_999_360_000L),
        PeerSummary(deviceId = fold, displayName = "Priya's Fold", online = true, sharing = true, streamsServed = 1, sharedTitleCount = 1, batteryPct = 31, lastSeenMs = 1_759_999_988_000L),
    )

    return LibraryUiState(
        library = LibraryState.Content(items = items, lastUpdatedMs = 1_760_000_000_000L),
        group = GroupState(joined = true, groupName = "Living room", selfName = "This phone", peers = peers),
        sharing = SharingState(
            enabled = true,
            sharedFolderCount = 2,
            activeStreams = 1,
            uploadingKbps = 8_200,
            batteryPct = 76,
            lowBatteryStopPct = Cinemesh.LOW_BATTERY_STOP_PCT,
        ),
    )
}
