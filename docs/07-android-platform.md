# 07 — Android platform

**Scope:** the platform constraints CineMesh lives inside. Names and constants come from
[`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); modules from
[`01-module-map.md`](01-module-map.md). Build: `minSdk` 29, `compileSdk` 37, `targetSdk` 36 for v1 — which is why a
third of this document covers a permission v1 does not enforce. **Stage 0** marks behaviour to confirm on hardware
before coding against it; nothing so marked may be assumed. Target-SDK decision:
[`ADR-0006`](adr/0006-target-sdk-36-with-local-network-path.md).

## 1. Permissions

`dangerous` means a runtime request; the rest are granted at install and lost only by uninstalling.
Contract-governed strings are quoted from [`§6`](reference/identifiers-and-contract.md).

| Permission | Protection | Requested | If denied | UI |
| --- | --- | --- | --- | --- |
| `INTERNET` | normal | never | cannot be denied; an OEM firewall or data saver can still block it | no string; symptom is `NETWORK_LOST` with no peers |
| `ACCESS_NETWORK_STATE` | normal | never | n/a | — (`core:discovery` network callbacks) |
| `ACCESS_WIFI_STATE` | normal | never | n/a | — (network name and band in the sharing panel) |
| `CHANGE_WIFI_STATE` | normal | never | n/a | — (nothing is modified; declared as a `connectedDevice` prerequisite, §3) |
| `CHANGE_WIFI_MULTICAST_STATE` | normal | never | n/a | — (required by `MulticastLock`, §5) |
| `NEARBY_WIFI_DEVICES` (`neverForLocation`) | dangerous, 33+ | first **Start group** or **Join**, with §2 | panel shows "Wi-Fi network" instead of an SSID | row "Name the network you are on" → `OPEN_SETTINGS` |
| `POST_NOTIFICATIONS` | dangerous, 33+ | same moment, before `service:sharing` starts | no notification; the service still runs (**Stage 0**: skins, Task Manager) | "Notifications are off. Sharing continues, but you will not see when it stops." → `OPEN_SETTINGS` |
| `FOREGROUND_SERVICE` | normal, 28+ | never | n/a | — |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | normal, 34+ | never | n/a — a missing declaration throws at `startForeground` | — |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | normal, 34+ | never | as above | — |
| `ACCESS_LOCAL_NETWORK` | dangerous, 37+ | first **Start group** or **Join**, never at launch (§2) | nothing binds, dials or discovers; `DiscoveryState.LocalNetworkDenied` | `PERMISSION_NEEDED_LOCAL_NETWORK`: "Allow local network access to use CineMesh." → `OPEN_SETTINGS` |
| `WAKE_LOCK` | normal | never | n/a | — (held only while serving, §4) |

`NEARBY_WIFI_DEVICES` has one purpose: separating "phones on different networks" from "router isolates clients"
needs the SSID. We never start a hotspot; the user does, in Settings. `<queries>` behaves like a permission
instead: from API 30 the package list is filtered, so `Capabilities.external_player` (field 3) needs intent
queries for VLC and MX Player.

| Not declared | Why |
| --- | --- |
| `READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE` | a SAF tree grant carries all access needed (§6): no storage permission is used and all-files is never requested — it also fails Play review. **Stage 0:** confirm a tree grant confers no implicit media permission. |
| `ACCESS_COARSE/FINE_LOCATION`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | neither NSD nor sockets need location; the exemption list is deep-linked instead of requested (§4) |
| `PACKAGE_USAGE_STATS`, `RECEIVE_BOOT_COMPLETED`, `BLUETOOTH_*`, `NFC` | no special access and no boot start: kills are detected from symptoms (§4), and `CHANGE_WIFI_STATE` already satisfies `connectedDevice` |

## 2. `ACCESS_LOCAL_NETWORK`

Gated per socket at bind/connect time, in both directions, for apps targeting 37+.

| Path | Gated | Consequence |
| --- | --- | --- |
| `bind :47800` control listener, `bind :47801` media server | yes | no listener means no peer can dial us, and R6 makes half of every pair the listener |
| outbound connect to a peer's `:47800` / `:47801` | yes | the dialer leg of every link |
| NSD register `_cinemesh._tcp`, browse, resolve | yes | invisible even to a peer we could reach; callbacks never fire |
| multicast receive via `MulticastLock` | yes | mDNS responses never arrive (§5) |
| loopback relay listener, and a player connecting to it | exempt | the relay binds and answers but reaches nothing: pre-flight and refuse, never hand a player a broken URL |

One request, at the tap that leaves `Idle`:

1. `feature:devices` asks `core:domain.localNetworkGate()` — the permission-rules owner, so no `feature:*` module
   routes around it; `Missing` shows what breaks and what still works.
2. One `RequestPermission` launcher, one attempt per session, never at launch: the idle experience needs no LAN.
3. On grant `service:sharing` starts; only then are sockets bound and NSD registered.
4. On denial, `DeniedPermanently` (`shouldShowRequestPermissionRationale` false) goes to `OPEN_SETTINGS`; from
   Android 11 two denials end the dialog for good.

| `targetSdk` | Platform | Code must |
| --- | --- | --- |
| ≤ 36 | access is implicit; the platform does not define the permission | gate on `SDK_INT >= 37` only. A request for an undefined permission is denied at once with no dialog (**Stage 0**), silently pinning the app to `LocalNetworkDenied` |
| 37 | both directions gated; runtime grant; Play declaration | the flow above, plus the declaration and degradation below |

A 36-targeting app keeps implicit access on Android 17, so v1 never exercises this code; a `targetSdk 37` build
must exist in Stage 0 from week one, because the exposure arrives the day Play requires 37.

**Play declaration**: two TCP listeners (`47800`, `47801`), same link only, in a user-started foreground service;
`_cinemesh._tcp` mDNS only to find other installs; no analytics, DNS, account, or data leaving the LAN (R9).

| When denied | Consequence |
| --- | --- |
| scan own folders, browse, play a local file | still works: nothing socket-facing; `core:player` reads the SAF handle directly |
| both listeners, discovery, pairing, rooms | dead: `service:sharing` does not start; Start group and Join disabled, notice once, no retry loop |
| external-player relay | binds but reaches nothing: refuse to open the external player rather than let VLC report our failure |

**Testing** needs a `targetSdk 37` build on Android 17: `adb shell dumpsys package <pkg> | grep -i
ACCESS_LOCAL_NETWORK`, deny in Settings, walk Start group (no bind, no NSD register, `LocalNetworkDenied`,
notice), grant, recover. **Stage 0:** revoke while two peers are connected — torn-down versus refused sockets
decides whether an on-revoke teardown is needed.

## 3. Foreground services

**Why.** Two listeners, up to `MAX_PEERS` (16) control channels, `MAX_STREAMS_PER_SOURCE` (4) streams and a 1 s
heartbeat (`HEARTBEAT_INTERVAL_MS`) for a whole film: a cached process loses its sockets and CPU slices.

| Type | Prerequisite | Capped | Fit |
| --- | --- | --- | --- |
| `connectedDevice` | `FOREGROUND_SERVICE_CONNECTED_DEVICE` **and** one of `BLUETOOTH_*`, `CHANGE_NETWORK_STATE`, `CHANGE_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NFC`, `TRANSMIT_IR`, `UWB_RANGING`, USB device access | no | listeners, peer sockets, serving — the work *is* a connection to nearby devices |
| `mediaPlayback` | `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | no | a viewer whose picture continues screen-off or in PiP |
| `dataSync` | `FOREGROUND_SERVICE_DATA_SYNC` | **6 h per 24 h, 15+** | rejected, below |

`dataSync` is rejected twice over: capped at six hours in twenty-four on Android 15+, where `Service.onTimeout`
forces `stopSelf()` or a kill, so an evening's sharing dies mid-film; and it means remote-endpoint sync, the cloud
shape CineMesh lacks.

```xml
<service android:name=".sharing.SharingService" android:exported="false"
    android:stopWithTask="false" android:foregroundServiceType="connectedDevice|mediaPlayback" />
```

`startForeground(id, notification, FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)` is the first statement of
`onStartCommand`, before any bind, inside the ~5 s window; `MEDIA_PLAYBACK` is added only for background playback.
From Android 12 it starts only from a visible Activity, and a background kill cannot restart it: peers see
`CONTROL_LOST` (18). Adding a type is a second `startForeground` with the union (**Stage 0**: 34–37 only).

One notification, owned by `service:sharing`, and the only durable evidence a phone serves while closed. A playing
stream adds `MediaStyle` and the session token, so the session exists before the first `startForeground`
(**Stage 0**: `mediaPlayback` need not mean `MediaSessionService`).

| Element | Value |
| --- | --- |
| channel, flags | `sharing` at `IMPORTANCE_LOW`, `setOngoing(true)`, `setOnlyAlertOnce(true)`, `setSilent(true)`, plus `setForegroundServiceBehavior(FOREGROUND_SERVICE_IMMEDIATE)` on 31+ |
| content, update | `Serving 2 of 4 streams · 74%` from `Telemetry`, refreshed no faster than every ~5 s regardless of `TELEMETRY_INTERVAL_MS` (2000): the platform rate-limits updates |
| tap, action | opens the `feature:devices` sharing panel; `Stop sharing` via `PendingIntent.getService(..., FLAG_IMMUTABLE)` — mutability is mandatory from 31, and notification trampolines are banned |

**Swiped away, or task removed.** On stock Android an ongoing notification cannot be swiped; several skins allow
it, and the service keeps running — never infer liveness from the notification; re-post on the next tick.
`stopWithTask="false"` survives `onTaskRemoved`, so a film outlives the task. Keep serving while a room is live.

| `startForeground` throws | Cause | Response |
| --- | --- | --- |
| `ForegroundServiceStartNotAllowedException` (31+) | background start | catch → **foreground-only mode**: bind and dial only while an Activity is resumed (`ProcessLifecycleOwner`); say sharing pauses when the app closes |
| `SecurityException`, `MissingForegroundServiceTypeException` (34+) | a `FOREGROUND_SERVICE_*` permission missing from the merged manifest, or no type passed | catch, log the type, retry once with `CONNECTED_DEVICE`, then treat as a build defect — `INTERNAL` (20) |

**Recommendation.** One service, `connectedDevice` permanently, `mediaPlayback` added for playback, started from a
visible Activity. Stage-0 checks: the type union, `MediaStyle` without `MediaSessionService`, six-hour `dataSync`.

## 4. Battery and OEM behaviour

While `service:sharing` holds a foreground service the app is not idle: Doze does not defer its network and App
Standby does not demote it. **Stage 0:** screen-off heartbeats for 30 minutes, per skin.

| Signal | API | Meaning |
| --- | --- | --- |
| `ActivityManager.isBackgroundRestricted()`, `PowerManager.isIgnoringBatteryOptimizations(pkg)` | 28, 23 | "Restricted" denies background network and locks; unexempted means Doze defers us |
| `PowerManager.isDeviceIdleMode()`, `PowerManager.isPowerSaveMode()` | 23, 21 | Doze active now; battery saver may clamp the radio |
| `BatteryManager` charging state | 23 | keeps the low-battery stop from firing while charging |

| Kill signal | How | Proves |
| --- | --- | --- |
| dirty shutdown | `running=true` in DataStore on `onCreate`, cleared only on deliberate `stopSelf` | the service ended without us asking |
| heartbeat gap | persist `(currentTimeMillis, elapsedRealtime)` every 30 s; a backwards `elapsedRealtime` means a reboot and voids the gap | how long sharing was down, and that it was not a reboot |
| peer reconnects | peers reconnect in a burst after restart, `CONTROL_LOST` logged before | the outage hit the room, not just the app |

The platform never says why an app died: report the gap and settings state. **Diagnostics** — a "Sharing health"
row (sharing panel, `feature:settings`): build fingerprint, skin, those signals at the last kill, gap, SSID.

| Need | Intent | Permission |
| --- | --- | --- |
| battery-optimisation list | `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` | none — preferred; the user finds CineMesh in the list |
| exemption for us | `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + `package:` | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` — not shipped |
| app details, notifications | `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`, `Settings.ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE` | none — the fallback for every permission path, including §2 |

OEM autostart and "protected apps" screens have no public intent — unexported Activities; advise per skin.

| Lock | Hold when | Release | Never |
| --- | --- | --- | --- |
| `PARTIAL_WAKE_LOCK` (server) | ≥1 stream live and screen off, always with a timeout, renewed while streams remain | last stream closes or service stops | without a timeout; while only control sockets are live |
| `WifiLock` `WIFI_MODE_FULL_LOW_LATENCY` | ≥1 media stream live | last close | permanently, or while idle-listening — a visible background drain |
| `MulticastLock` | a bounded discovery window, or after a link drop while re-finding peers | peers `Ready`, or window ends | for the app's lifetime |
| `SCREEN_DIM/FULL_WAKE_LOCK`, `ACQUIRE_CAUSES_WAKEUP`, `WIFI_MODE_FULL_HIGH_PERF` | never (deprecated since 29 or screen-burning) | — | always |

The viewer does not hand-roll these: `core:player` sets Media3's `setWakeMode(C.WAKE_MODE_NETWORK)`.
`LOW_BATTERY_STOP_PCT` (15, adjustable in M3) is enforced in `core:mediaserver`: crossing it unplugged closes
streams with `LOW_BATTERY` (11) and raises `BATTERY_STOP`.

## 5. Local network realities

**Multicast lock.** Wi-Fi power save drops multicast frames, so mDNS needs
`WifiManager.createMulticastLock` (`CHANGE_WIFI_MULTICAST_STATE`): acquire before discovery, release when peers
are `Ready`. Held permanently it wakes the radio for every packet — a battery bug, not a reliability fix.

| NSD failure | Mitigation |
| --- | --- |
| callbacks stop after screen-off or a network change | re-register on every `ConnectivityManager` change; tie registration to the network object, not the process |
| browse finds nothing while peers are up | fall back in order: last-known `PeerInfo.addresses`, manual entry (C2), isolation diagnosis |
| instance-name collision for two phones sharing a display name | prefix the instance name with `deviceId`; a duplicate may fail with `FAILURE_ALREADY_ACTIVE` (**Stage 0**) |
| the AP phone cannot see its own advertisement | self-discovery is not interesting; see the hotspot row below |

Assume `NsdManager` is unreliable: `NSD_SERVICE_TYPE` registers lowercase, dot-terminated, with no defined payload.

**IPv6.** A link-local address needs a zone (`[fe80::1c2b%wlan0]:47801`) and a v6 literal needs brackets, so a bare
`fe80::` in `PeerInfo.addresses` is dead weight. `0.0.0.0` accepts IPv4 only; both families need the v6 wildcard
with dual-stack, whereas the contract says `0.0.0.0`. Prefer IPv4 when both are published (**Stage 0:** sequencing).

**AP isolation.** No local probe proves it — a connect to our own LAN address succeeds even when isolated.

| Observation | Reading |
| --- | --- |
| no peers discovered, no known address reachable | wrong network, or mDNS filtered; ask about the SSID |
| peers discovered, all connects time out | `ROUTER_ISOLATION` (6): "Your router blocks phones from seeing each other. Try a hotspot." → `OPEN_DEVICES` |
| some peers connect, some never | band split or guest network; same notice plus the SSID read-out |
| all links died at once after working | the AP changed — `NETWORK_LOST` (17), not isolation |

| Scenario | AP | Addresses | Failure to expect |
| --- | --- | --- | --- |
| Phone hotspot (preferred when one phone serves most streams) | one of the phones | `192.168.x.1` gateway, `.2+` clients | the AP phone's station link drops, or multicast does not cross its own AP interface (**Stage 0** per device) |
| Home router | the router | DHCP pool, mixed 2.4/5 GHz | client isolation, guest networks, band separation, VLANs |
| Tethering from another phone (USB or Wi-Fi) | that phone | `192.168.42.x`-style | the tetherer's station mode drops when its hotspot starts, killing every socket at once |

Hotspot is first-line advice when one phone carries most of the upload (overview §1).

## 6. Storage

`core:library` takes one `ACTION_OPEN_DOCUMENT_TREE` grant per picked folder, calls
`takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)` and stores the URI; the grant is recursive,
which is what makes sidecar discovery possible. The platform caps persisted grants, so we cap at four folders and
reconcile stored URIs against `persistedUriPermissions` at every start.

| Event | Symptom | Handling |
| --- | --- | --- |
| folder access revoked in Settings | URI absent from `persistedUriPermissions`; opening throws `SecurityException` | mark those titles `MEDIA_UNAVAILABLE` (8), publish an `Availability` change so peers stop offering them, show "Folder access was removed" → `OPEN_STORAGE_SETTINGS` (5) |
| SD card removed or volume unmounted | `FileNotFoundException`, or a dead document id | same path; the tree URI does not reliably survive a different card — offer a re-pick |

Never regenerate `mediaId` when a file disappears and returns: it is opaque and stable by contract, and grants,
resume positions and `quickHash` matching hang off it. **Picked folder versus all files:** SAF gives the user's
choice and nothing else — R4 enforced before any code runs. A single-file `ACTION_OPEN_DOCUMENT` grant covers no
siblings, so a video's `.srt` would be unreadable: always take the tree.

**Subtitle sidecars.** A listing of each video's parent, matching the base name: `film.srt`, `film.vtt`, and
`film.en.srt`-style language variants. `.ass`/`.ssa` are out of v1 — the endpoint serves `text/vtt` only. §7
assumes `SubtitleInfo` carries `index` (matching `/subs/{index}`), label and language.

**`DocumentsContract` paging** is where the scanner dies: a cursor over tens of thousands of children fails with
`Cursor window allocation of 2048 kb failed`, because the provider materialises rows into a `CursorWindow`. Page
with `QUERY_ARG_LIMIT`/`QUERY_ARG_OFFSET` and `QUERY_ARG_SQL_SORT_ORDER` (30+), walk bounded chunks on 29, never
hold a cursor across a suspension point, and check `ensureActive()` between pages on `Dispatchers.IO`.

**The migration path we will not take.** `MANAGE_EXTERNAL_STORAGE` would give real paths and the whole device, but
Play's all-files review expects a file manager, backup or antivirus core function; a player sharing picked folders
does not qualify. `READ_MEDIA_VIDEO` (33+) gives MediaStore videos only — no sidecars, a second data path. Per-file
`ACTION_OPEN_DOCUMENT` breaks sidecars.

## 7. Playback and display

`androidx.media3` 1.11.x pinned exactly (`exoplayer`, `ui`, `session`, `datasource-okhttp`). `PinnedHttpsDataSource`
wraps `OkHttpDataSource` with a `Call.Factory` pinning `tlsSpkiSha256` and verifying no hostname; the `StreamOpen`
exchange lives inside the `DataSource`, so a reopening seek renews on the same path. `MediaItem`s are URL-only with
an explicit subtitle MIME. `READY` means 2000 ms past the pending position (`BUFFER_GATE_AHEAD_MS`), so a 30 s
read-ahead per member is four readers pulling harder than one phone can serve. `setWakeMode(C.WAKE_MODE_NETWORK)`
and an explicit `handleAudioFocus`; v1 uses `PlayerView`, and `core:room` drives only `PlaybackPort`.

**PiP.** Manifest: `android:supportsPictureInPicture="true"` and `android:configChanges="screenSize|
smallestScreenSize|screenLayout|orientation|uiMode"`, without which entering PiP recreates the Activity. On 29–30
use `enterPictureInPictureMode(params)` from a button and `onUserLeaveHint`; from 31 `setAutoEnterEnabled(true)`.
PiP is local state with no message, and its controls come from the `MediaSession`, which must route PLAY/PAUSE/SEEK
into `RoomController.command(...)`, never into the `Player`; under `ControlPolicy.HOST_ONLY` a non-host member's
commands are refused with `NOT_PERMITTED` (3). Without `mediaPlayback`, PiP dismissal stops room playback.

**Orientation and multi-window.** `resizeableActivity` stays true; the player sizes from `BoxWithConstraints` in
split-screen and freeform alike, and entering PiP from split-screen is refused by the platform (**Stage 0**); exit arrives as `onPictureInPictureModeChanged`.

**Audio focus and "sound on one phone".** One phone is audible; each decides locally, so no message is needed.

| Situation | Audio track | Focus | Volume |
| --- | --- | --- | --- |
| solo playback | selected | `AUDIOFOCUS_GAIN`, `USAGE_MEDIA`, `CONTENT_TYPE_MOVIE` | 1.0 |
| room, this phone audible | selected | as above | 1.0, ducked on `LOSS_TRANSIENT_CAN_DUCK` |
| room, this phone muted | **selected** | **never requested** | 0.0 |

Never remove the audio track to mute: re-creating the renderer can shift the position reference, and the drift loop
(`DRIFT_DEADBAND_MS`, `DRIFT_RATE_ZONE_MS`) measures a different pipeline. Volume 0.0 keeps every phone identical.

**Subtitle rendering.** `/v1/media/{mediaId}/subs/{index}` has no extension, so Media3 cannot infer the type: every
sidecar needs a `SubtitleConfiguration` with `MimeTypes.TEXT_VTT` explicit, or the track never loads. Style follows
`CaptioningManager.userStyle` → `CaptionStyleCompat`. Our captions do not appear in PiP; burning in means transcoding.

**HDR and 4K by device class.** Serving is decode-independent: a phone that cannot play 4K can still serve it.
`Capabilities.codecs` (field 4) is advisory — never refuse a stream the user asked for.

| Class | Example | Reliable decode | HDR | 4K | What the user sees |
| --- | --- | --- | --- | --- | --- |
| low | 2–4 GB entry phones | 1080p H.264, sometimes 1080p HEVC | no | no | `UNSUPPORTED_CODEC` (19) with a "play on another phone" hint |
| mid | Pixel a-series, mid Samsung | 1080p–1440p HEVC | HDR10 sometimes | no | HDR may tone-map or wash out (**Stage 0**) |
| high | flagship 2021+ | 4K HEVC, AV1 on newer | HDR10/10+, Dolby Vision licensing decides | yes | high-bitrate 4K HEVC may still starve: `BUFFER_STARVED` |

Decoder failure is `DecoderInitializationException` → `UNSUPPORTED_CODEC`; no transcode fallback by design.
HDR needs a `SurfaceView` and an HDR display (`Display.getHdrCapabilities()`).

## 8. API-level behaviour matrix

| API | What changes | Effect here | Action |
| --- | --- | --- | --- |
| 29 | scoped storage; SAF the path to other apps' files; `foregroundServiceType` exists; `WIFI_MODE_FULL_LOW_LATENCY` replaces high-perf; TLS 1.3 | forces the storage and lock design | baseline: SAF only, `LOW_LATENCY` |
| 30 | package visibility filtering; `QUERY_ARG_LIMIT`/`QUERY_ARG_OFFSET` | `<queries>` needed for external-player detection; paging gets cheap | add `<queries>`; limit/offset when `SDK_INT >= 30` |
| 31 | background FGS start banned; notification trampolines banned; `PendingIntent` mutability; explicit `android:exported`; PiP auto-enter | start only from a visible Activity; immutable PendingIntents | §3, §7 |
| 32 | nothing new for us; the last level before the notification permission exists | the sharing notification must be right while it can never be refused | test notification-first paths on 32 |
| 33 | `POST_NOTIFICATIONS` runtime; `NEARBY_WIFI_DEVICES` with `neverForLocation`; FGS visible in Task Manager | denial becomes a real state; the SSID needs a grant | §1, §3 |
| 34 | FGS types mandatory with matching `FOREGROUND_SERVICE_*`; runtime receivers declare exported-ness | a wrong manifest throws at start instead of warning | §3 |
| 35 | `dataSync`/`mediaProcessing` capped at 6 h per 24 h with `Service.onTimeout`; edge-to-edge when targeting 35 | confirms the `dataSync` rejection; player chrome respects insets | insets in `feature:player` |
| 36 | v1 target: local-network access still implicit | the shipped app never exercises §2, never needs the declaration | keep a 37 build in CI from week one |
| 37 | `ACCESS_LOCAL_NETWORK` enforced both directions; runtime grant; Play declaration; loopback and system pickers exempt | half the product sits behind a revocable grant | §2 in full; `compileSdk 37` to reference the constant |

## 9. Device test matrix

Four physical phones minimum (three members plus one source that is also a member), plus one hotspot device.
Emulators supplement; they never supply evidence.

| Device | Android | Why | Check |
| --- | --- | --- | --- |
| Pixel 4a/5 | 29, 30 | `minSdk` floor; no `POST_NOTIFICATIONS`, no FGS type prerequisites | Start group → join → stream; 5000-file folder scan without a cursor failure; PiP via button |
| Pixel 6/7 | 33, 34 | reference mid/high; permission and FGS-type rules enforced | notification denial then sharing; `SecurityException` path from a debug build missing a permission; three concurrent streams |
| Pixel 8/9 | 36 and 37 | the only place `ACCESS_LOCAL_NETWORK` can be exercised | deny → grant → revoke-while-connected; hotspot plus mDNS; relay under denial |
| Samsung A-series | 34, 35 | the field's most common hardware; battery policy differs from stock | 30-minute screen-off serving; whether the app lands in "Sleeping apps" |
| Xiaomi/Redmi | 33, 34 | the most aggressive killer | kill detection fires; diagnostics name the right settings; recovery after a kill |
| Low-end near-stock (2–3 GB) | 29, 30 | decode and memory limits are real | 4K refusal shows `UNSUPPORTED_CODEC`; no OOM during scan or poster extraction |

Emulator limits that force hardware: mDNS and multicast between two emulators is unreliable through the virtual
router and nothing is reachable inbound without `adb forward`; no real hotspot can be created; radio power save,
`MulticastLock` and `LOW_LATENCY` effects do not reproduce; there is no thermal throttling, no OEM killer and no
meaningful sustained uplink; and `ACCESS_LOCAL_NETWORK` enforcement may not reproduce at all. Useful for forcing
Doze (`adb shell dumpsys deviceidle force-idle`), permission flows, and SAF paging over a synthesised tree.

## 10. Pitfalls that will bite in Stage 0

| # | Symptom | Cause | Fix |
| --- | --- | --- | --- |
| 1 | straight to `LocalNetworkDenied` on Android 10–16 | a permission the running platform does not define reads as denied | gate on `SDK_INT >= 37`; never request it below 37 |
| 2 | discovery finds nothing, manual address works | multicast dropped in power save | `MulticastLock` before browse, released when peers are `Ready` |
| 3 | peers vanish after minutes screen-off | NSD callbacks died with the network object | re-register on network change; fall back to `PeerInfo.addresses` |
| 4 | two phones never see each other, no error | duplicate NSD instance names | prefix the instance name with `deviceId` |
| 5 | scan dies on one large folder only | cursor window overflow | limit/offset paging, bounded chunks on 29, `ensureActive()` between pages |
| 6 | posters fail only for SAF files | retriever given a path | `setDataSource(fd)` from `openFileDescriptor` |
| 7 | an IPv6 peer times out while IPv4 works | `0.0.0.0` is IPv4-only | dual-stack bind, or publish v4 only (§5) |
| 8 | 401 on every request after an hour asleep | `expires_at_epoch_ms` is wall clock; the clock jumped | renew at `STREAM_TOKEN_RENEW_AT_MS`; on 401 + `X-CM-Reason: TOKEN_EXPIRED` renew and retry once |
| 9 | every link dies the moment a hotspot is enabled | the AP phone's station link dropped | expect a `NETWORK_LOST` burst; backoff reconnect; say "rejoin", not "error" |
| 10 | sharing silently does not resume after a background kill | Android 12+ forbids a background FGS start | detect the gap and ask the user to reopen; do not pretend it recovered |
| 11 | one PiP tap freezes the room | PiP controls wired to the `Player` | route session commands through `RoomController`; `NOT_PERMITTED` when policy forbids |

## Contract deltas — reconciled

All three gaps are closed in [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).

| # | Gap | Resolved as |
| --- | --- | --- |
| 1 | NSD advertisement unspecified | §10.4: instance `cinemesh-<deviceId>`, TXT `v`/`id`/`nm`/`pmin`/`pmax`, none of it trusted |
| 2 | listeners bound IPv4 only, no IPv6 address spelling | `CONTROL_BIND` = `::` with `IPV6_V6ONLY = 0`; §10.5 fixes bracketed `[addr]:port` with an optional zone |
| 3 | no notice for a system-ended service; track types undefined | 11 `SHARING_STOPPED_BY_SYSTEM` with `OPEN_SETTINGS`; `SubtitleInfo` and `TrackInfo` in §4.8 |
