# ADR-0007 — `connectedDevice` foreground service for sharing, `mediaPlayback` for playback

- **Status:** Accepted, to be validated in Stage 0
- **Closes:** requirements §8 row 2 ("must be validated")
- **Affects:** `service:sharing`, `:app` manifest

## Context

Sharing must keep running with the screen locked for over an hour (acceptance test 8), which
requires a foreground service. Android 14+ demands a declared type with matching permissions,
and the types are not interchangeable: `dataSync` is capped at 6 hours in any 24 on Android
15+, which is generous for a one-hour test but semantically wrong and can be shortened again.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| `dataSync` | Easy; no extra permission | Capped at 6 h/24 h; the name describes syncing data to the cloud, and a reviewer can reasonably ask why a LAN server is "syncing" |
| `connectedDevice` | Describes serving devices on a local network; requires `CHANGE_WIFI_MULTICAST_STATE`, which the app needs anyway for mDNS; not subject to the 6-hour cap | Its documented prerequisites are Bluetooth/NFC/UWB/USB-centric; the exact fit for a Wi-Fi LAN server is what Stage 0 must prove. Also needs a visible notification the whole time |
| `mediaPlayback` for everything | No extra permission | Only honest while this phone is *playing*; a phone that is purely a source is not playing anything |
| `specialUse` | Escape hatch | Requires a declaration and justification, and reviewers treat it as a smell when a specific type fits |

## Decision

Two services declared with distinct types: `SharingService` (`connectedDevice`) owns both
listeners and runs whenever this phone is sharing or has peers connected;
`PlaybackService` (`mediaPlayback`) runs while a viewer is playing, and covers the room
case. When both are needed, `SharingService` holds the sockets and `PlaybackService` is
short-lived, so the long-lived service is the one with no time cap. Required manifest
permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`,
`FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `CHANGE_WIFI_MULTICAST_STATE`.

## Consequences

| | |
| --- | --- |
| **Positive** | A phone that is only serving is not playing, so its service carries no playback semantics, and it is not on the 6-hour clock. Sockets live in one owner, which is also what makes "stop all sharing" (M2) a single call. |
| **Negative** | If `connectedDevice` turns out to be rejected or unexpectedly restricted on some OEM build, the fallback is `specialUse` with a declaration — a Play-review dependency. Also, a permanent notification is a product cost the user sees. |
| **Follow-up** | Stage 0 experiment: run all four foreground-type candidates for two hours with a locked screen on each test phone, record whether the service survives, what the notification says, and whether the sockets are reaped. Do not proceed past Stage 0 without this result. |
