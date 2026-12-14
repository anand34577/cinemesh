package com.cinemesh.feature.devices

import com.cinemesh.core.domain.GroupState
import com.cinemesh.core.domain.PeerSummary
import com.cinemesh.core.domain.SharingState
import com.cinemesh.core.model.Cinemesh
import com.cinemesh.core.model.DeviceId

/** A group of four where one phone is away, which is the state the peer list has to explain well. */
internal fun demoJoinedState(): DevicesUiState {
    val now = 1_760_000_000_000L
    val self = PeerSummary(
        deviceId = DeviceId.of(ByteArray(16) { 0x11 }),
        displayName = "Priya's Fold",
        online = true,
        isSelf = true,
        sharing = true,
        sharedTitleCount = 4,
        batteryPct = 76,
        lastSeenMs = now,
    )
    val peers = listOf(
        self,
        PeerSummary(
            deviceId = DeviceId.of(ByteArray(16) { 0x22 }),
            displayName = "Mira's Pixel",
            online = true,
            sharing = true,
            streamsServed = 2,
            batteryPct = 54,
            sharedTitleCount = 6,
            lastSeenMs = now - 4_000L,
        ),
        PeerSummary(
            deviceId = DeviceId.of(ByteArray(16) { 0x33 }),
            displayName = "Jonah's S22",
            online = false,
            sharedTitleCount = 1,
            lastSeenMs = now - 660_000L,
        ),
        PeerSummary(
            deviceId = DeviceId.of(ByteArray(16) { 0x44 }),
            displayName = "Priya's Nord",
            online = true,
            sharing = true,
            streamsServed = 1,
            batteryPct = 31,
            sharedTitleCount = 2,
            lastSeenMs = now - 12_000L,
        ),
    )
    return DevicesUiState(
        group = GroupState(
            joined = true,
            groupName = "Living room",
            selfName = self.displayName,
            peers = peers,
        ),
        sharing = SharingState(
            enabled = true,
            sharedFolderCount = 2,
            activeStreams = 2,
            uploadingKbps = 16_400,
            batteryPct = 76,
            lowBatteryStopPct = Cinemesh.LOW_BATTERY_STOP_PCT,
        ),
        nameDraft = self.displayName,
        nowMs = now,
    )
}

/** No group yet: the start card and the code field, which is the screen a first-run phone sees. */
internal fun demoSoloState(): DevicesUiState = DevicesUiState(
    group = GroupState(joined = false),
    sharing = SharingState(enabled = false, sharedFolderCount = 0),
    nameDraft = "",
    nowMs = 1_760_000_000_000L,
)
