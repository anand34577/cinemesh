# 01 — Module map

**Scope:** the Gradle modules, what each one owns, which direction dependencies are allowed
to point, and the interfaces at the seams. If you are writing code, this tells you where it
goes; [`02-control-protocol.md`](02-control-protocol.md) onward tell you what it does.

Design target: **one app module, many libraries, features that cannot reach the network or
the disk directly.** The point is that the sync engine can be unit-tested on the JVM with a
fake clock, and the permission rules can be tested without a socket.

---

## 1. Module list

```
cinemesh/
├── app                            application, navigation graph, Hilt graph, services
├── core/
│   ├── model                      pure Kotlin types. No Android imports.
│   ├── proto                      generated protobuf-lite wire types + mapping
│   ├── domain                     ports, use cases, permission rules
│   ├── crypto                     identity keys, TLS certs, pinning, SAS
│   ├── transport                  TLS sockets, framing, control client/server, heartbeats
│   ├── discovery                  NSD/mDNS, reachability probing, network-state watch
│   ├── pairing                    QR encode/decode, join handshake state machine
│   ├── mediaserver                HTTPS range server, token table, subtitle conversion
│   ├── relay                      loopback HTTP proxy for external players
│   ├── player                     Media3 wrapper, pinned DataSource, playback hooks
│   ├── library                    SAF scanning, filename parsing, hashing, Room database
│   ├── room                       room state machine, clock sync, drift correction
│   └── designsystem               theme, tokens, shared Compose components
├── feature/
│   ├── home                       Continue watching, recently added, active rooms
│   ├── library                    Grid, search, filters, file selection, permission editing
│   ├── player                     Full-screen player, tracks, subtitles, PiP
│   ├── together                   Create/join rooms, members, control policy
│   ├── devices                    Start/join group, QR, connected friends, sharing panel
│   └── settings                   The icon-behind-the-corner settings screen
└── service/
    └── sharing                    Foreground service that owns both listeners
```

## 2. Dependency rules

The arrows are absolute. Enforce them with a Gradle convention plugin
(`build-logic/convention`) and a `./gradlew checkModuleGraph` task, because a comment in a
README does not survive the second month. **Not built yet:** with six modules and no `feature:*`
module the rules are held by review; the plugin lands before the first feature module.

```
app ──▶ feature:* ──▶ core:domain ──▶ core:model
 │                        │
 │                        ├─▶ core:crypto       (interfaces only)
 │                        └─▶ core:library      (interfaces only)
 │
 ├─▶ service:sharing ──▶ core:transport, core:mediaserver, core:relay, core:discovery
 └─▶ implementation wiring for every core:* interface (Hilt @Provides)

core:transport ──▶ core:proto, core:crypto, core:domain
core:room      ──▶ core:domain, core:transport (send only), core:proto
core:player    ──▶ core:domain, core:transport (token requests only)
core:mediaserver ──▶ core:domain, core:crypto, core:library (read-only file access)
```

| Rule | Consequence |
| --- | --- |
| `core:model` depends on nothing but Kotlin and `java.time` | sync maths and parsing are JVM-testable |
| no `feature:*` module may depend on `core:transport`, `core:mediaserver` or `core:library` | features cannot cheat around permissions |
| no `core:*` module may depend on a `feature:*` module | no cycles |
| only `:app` and `:service:sharing` know about `core:proto` **and** instantiate transports | the wire format has exactly two entry points |
| `core:designsystem` is the only module a feature shares UI code through | no cross-feature imports |

```kotlin
// build-logic/convention/src/main/kotlin/ModuleGraphPlugin.kt  (sketch)
private val allowed = mapOf(
    "feature" to setOf("core:domain", "core:model", "core:designsystem"),
    "core:domain" to setOf("core:model"),
)
// walk each module's api/implementation deps, fail the build on a violation
```

## 3. The ports

`core:domain` declares what the app needs; implementations live in the `core:*` modules and
are bound in `:app`. Signatures below are the contract between features and everything else;
keep them this small and no larger.

```kotlin
// ── discovery ────────────────────────────────────────────────────────────────────
interface PeerDirectory {
    val peers: StateFlow<List<Peer>>
    val network: StateFlow<DiscoveryState>
    suspend fun startGroup(displayName: String): GroupTicket   // QR payload + 6-digit fallback
    suspend fun joinByTicket(ticket: GroupTicket): JoinProgress
    fun stop()
}

// ── transport ────────────────────────────────────────────────────────────────────
interface ControlLink {
    val peer: StateFlow<Peer>
    val link: StateFlow<PeerLink>
    val incoming: Flow<Envelope>          // already authenticated and de-duplicated
    suspend fun send(envelope: Envelope)
    suspend fun close(reason: ReasonCode)
}

interface ControlPlane {
    fun linkTo(deviceId: DeviceId): ControlLink?
    val links: StateFlow<Map<DeviceId, ControlLink>>
    suspend fun attach(device: DeviceId, pin: ByteArray)
    val clockOffsets: StateFlow<Map<DeviceId, ClockOffset>>   // see 05-room-sync.md
}

// ── library ──────────────────────────────────────────────────────────────────────
interface OwnedMediaStore {          // what this phone shares
    suspend fun scan(roots: List<TreeUri>): ScanResult
    suspend fun setGrant(mediaIds: List<MediaId>, scope: GrantScope, devices: List<DeviceId>)
    val grants: StateFlow<GrantTable>
    fun openForRead(mediaId: MediaId): ReadHandle       // never exposes the path upward
}

interface RemoteCatalog {            // what other phones share, as they advertise it
    val merged: StateFlow<LibraryView>
    suspend fun refresh(owner: DeviceId)
}

interface PlaybackHistory {          // local only, never leaves the device (S4)
    suspend fun resumeAt(mediaId: MediaId): Long?
    suspend fun record(mediaId: MediaId, positionMs: Long)
}

// ── streams ──────────────────────────────────────────────────────────────────────
interface StreamBroker {             // viewer side: token acquisition + renewal
    suspend fun open(mediaId: MediaId, purpose: StreamPurpose): StreamGrant
    suspend fun renew(token: StreamToken): StreamGrant
    suspend fun close(token: StreamToken)
}

interface MediaEndpoint {            // what the player needs to open a source
    fun specFor(grant: StreamGrant): MediaSpec   // URL, headers, seek support, duration
}

// ── rooms ────────────────────────────────────────────────────────────────────────
interface RoomController {
    val view: StateFlow<RoomView>            // members, who is ready, who may control
    suspend fun create(mediaId: MediaId, policy: ControlPolicy, invite: List<DeviceId>): RoomId
    suspend fun join(roomId: RoomId)
    suspend fun command(action: CommandAction, positionMs: Long = 0, rate: Float = 1f)
    suspend fun leave()
}

interface PlaybackPort {             // implemented by core:player, faked by tests
    val positionMs: StateFlow<Long>
    val bufferedUntilMs: StateFlow<Long>
    val state: StateFlow<PlaybackState>
    suspend fun prepare(spec: MediaSpec, atMs: Long)
    suspend fun playAt(hostInstant: HostInstant)         // scheduled, lead-time aware
    suspend fun pauseAt(hostInstant: HostInstant)
    suspend fun seekTo(positionMs: Long)                  // immediate, for repair
    fun setRate(rate: Float)                              // ±DRIFT_RATE_MAX, pitch preserved
}
```

`PlaybackPort` is the seam that makes `core:room` testable: a JVM test drives the state
machine with a fake clock and a fake player and asserts command ordering, drift correction
and election behaviour without a phone, a socket or a video.

## 4. Inside `core:transport` — threading and lifecycle

```
        ┌───────────── ControlPlaneSupervisor (one coroutine scope) ─────────────┐
        │  per peer: a LinkActor (Channel<Envelope>, capacity 64)                │
        │    ├─ reader  : TLS socket → decode → auth → incoming SharedFlow       │
        │    ├─ writer  : Channel → encode → TLS socket  (conflated on backpressure)
        │    ├─ ticker  : Ping every HEARTBEAT_INTERVAL_MS, PEER_TIMEOUT_MS guard │
        │    └─ dialer  : only if this side has the lower deviceId (R6)           │
        └────────────────────────────────────────────────────────────────────────┘
```

- Every peer gets **one actor**. No shared mutable state between peers; a wedged peer cannot
  stall another, which is what makes "other streams continue" (requirements §4.7) true.
- Sends are `suspend` and bounded. When a peer's queue is full, the *oldest* non-control
  message is dropped and a counter is incremented — telemetry and `Availability` are
  droppable, `RoomCommand` and `JoinProof` are not (they carry `msg_id` and are retried).
- The writer drops `Telemetry` and `Availability` first when backpressured, and never drops
  a message with `reply_to` set.
- Sockets are closed on `Bye`, on `PEER_TIMEOUT_MS`, and on `network → unavailable`. A
  reconnect uses the backoff in the constants table and re-runs `Hello` (the trust set
  survives, so it does not re-pair).
- Dispatchers: `IO` for socket reads and disk, `Default` for crypto, `Main.immediate` for
  the player. `core:room` is main-safe and lock-free — it is a single-threaded actor, which
  is the cheapest correct way to have an authoritative state machine on a phone.

## 5. Inside `core:room`

| File | Owns |
| --- | --- |
| `ClockSync.kt` | NTP-style offset estimation, RTT gate, EMA smoothing, per-peer offsets |
| `RoomHost.kt` | authoritative state, command numbering, permission/policy check, buffer gate |
| `RoomMember.kt` | apply commands, measure drift, request repair, report readiness |
| `Election.kt` | succession order, `RoomClaim`/`RoomClaimAck`, term monotonicity |
| `SyncLoop.kt` | the 1 Hz drift loop, tiered correction, dwell timer |
| `RoomMessages.kt` | mapping between `Envelope` bodies and domain commands |

Everything here is a pure function of `(state, event, now)` where `now` is injected. That
is deliberate: the drift maths, the election and the buffer gate are exactly the parts you
cannot debug on a phone.

## 6. Inside `core:library`

| File | Owns |
| --- | --- |
| `Scanner.kt` | SAF traversal, `DocumentsContract` paging, extension filters, cancellation |
| `FilenameParser.kt` | the regex ladder for `S01E03`, `1x03`, `Season 1 Episode 3`, years, tags |
| `Hasher.kt` | `quickHash` per the contract (size + head + tail), run at low priority |
| `PosterExtractor.kt` | `MediaMetadataRetriever` frame at `POSTER_EXTRACT_AT`, cached JPEG |
| `CineMeshDatabase.kt` | Room entities, DAOs, migrations |
| `GrantTable.kt` | the single source of truth for "who may see what", queried per request |

## 7. Inside `core:mediaserver`

`RangeServer.kt` (Ktor with the CIO engine, or a hand-rolled `ServerSocket` if throughput
disappoints), `TokenTable.kt` (in-memory, TTL, per-token permission binding),
`SubtitleConverter.kt` (SRT → WebVTT), `HealthProbe.kt`, and `TlsIdentity.kt` which lives in
`core:crypto` and is only *used* here. Serving uses `FileChannel.transferTo` into the socket
so bytes never round-trip through a `ByteArray`.

## 8. Feature modules

| Module | Screens | Depends on (in addition to domain) |
| --- | --- | --- |
| `feature:devices` | Start group (QR), Join (scan/manual), peer list, sharing panel, limits | designsystem, zxing (`com.google.zxing:core`, no Play Services) |
| `feature:library` | Grid, search, filters (owner, online, type), my files, permission editor | designsystem, coil (local files only, no network fetcher registered) |
| `feature:player` | Player surface, controls, track/subtitle sheet, PiP entry | designsystem, core:player |
| `feature:together` | Create room, invite, member list, control policy, readiness | designsystem |
| `feature:home` | Continue watching, recently added, active rooms | designsystem |
| `feature:settings` | Sharing limits, battery threshold, one-phone sound, audio delay, theme | designsystem |

Navigation is a single `NavHost` in `:app` with four destinations plus settings, matching
requirements §10. The "two taps from an open group to playing" rule is met by the library
grid's long-press quick action ("Watch here" / "Watch together") — no intermediate detail
screen is on the path.

## 9. Requirement traceability

| Requirement | Module | Document |
| --- | --- | --- |
| C1 QR join | `core:pairing`, `feature:devices` | 03 §2 |
| C2 code + manual address | `core:pairing`, `core:discovery` | 03 §2.4 |
| C3 automatic discovery, isolation warning | `core:discovery` | 03 §1, 07 §5 |
| C4 hotspot guidance | `feature:devices`, `core:discovery` | 03 §6, ADR-0012 |
| C5 trusted reconnect, address changes | `core:transport`, `core:crypto` | 03 §4, 02 §6 |
| L1 nothing shared by default | `core:library` `GrantTable` | 08 §4 |
| L2 group / per-device grants, revocable | `core:library`, `core:domain` | 08 §5 |
| L3 filename parsing, user correction | `core:library` `FilenameParser` | 08 §2 |
| L4 merged library with search/filters/status | `core:domain` `RemoteCatalog`, `feature:library` | 08 §6 |
| L5 content matching, source choice | `core:library` `Hasher` | 08 §3 |
| L6 posters from the video | `core:library` `PosterExtractor` | 08 §7 |
| S1 stream without full download, seek anywhere | `core:mediaserver`, `core:player` | 04 §2–4 |
| S2 per-viewer controls | `core:player` | 04 §6 |
| S3 same file, different positions | `core:mediaserver` `TokenTable` | 04 §5 |
| S4 history stays local | `core:library` `PlaybackHistory` | 08 §8 |
| T1 room creation + source approval | `core:room`, `core:domain` | 05 §7 |
| T2 member/ready/buffering/controller display | `core:room`, `feature:together` | 05 §4 |
| T3 host-only / everyone / chosen | `core:room` `RoomHost` | 05 §5 |
| T4 synced play/pause/seek/speed/episode | `core:room` | 05 §3 |
| T5 one foreground room, still serving | `:app`, `service:sharing` | 07 §3 |
| T6 external players only in Solo | `core:relay`, `core:room` | 04 §7 |
| P1–P5 player features | `core:player`, `feature:player` | 04 §6 |
| M1 sharing panel | `core:transport` `Telemetry` | 02 §4.1 |
| M2 stop stream / remove person / stop all | `core:mediaserver`, `core:domain` | 04 §8 |
| M3 stream limit, low-battery stop | `core:mediaserver` | 04 §8, 07 §6 |

## 10. Build configuration

| Setting | Value | Note |
| --- | --- | --- |
| `compileSdk` | **36** as built | 37 needs AGP 9 (ADR-0014); the permission is a manifest string, so nothing waits on it |
| `targetSdk` | 36 for v1, 37 when the Play declaration is approved | see ADR-0006 |
| AGP / Gradle | 8.13.2 / 8.14.3, wrapper committed | see ADR-0014 |
| AndroidX | core-ktx 1.16.0, activity 1.10.1, lifecycle 2.9.4, Compose BOM 2025.12.01, Media3 1.11.1 | the newest of each requires AGP 9, so these are pinned to match |
| `minSdk` | 29 (Android 10) | requirements §8; ExoPlayer and TLS 1.3 both fine |
| Kotlin | **2.4.21**, K2 compiler | explicit API mode deferred until the port surface settles |
| UI | Compose + Material 3, `androidx.compose.material3` adaptive scaffolding | |
| DI | **hand-written container** in `CineMeshApplication` for now; Hilt arrives with the service and player graphs | |
| Async | coroutines + `StateFlow`; no RxJava | |
| Media | `androidx.media3` 1.11.x (`exoplayer`, `exoplayer-hls` not needed, `ui`, `datasource-okhttp`) | pin exactly; the DataSource API moves |
| Server | Ktor 3.x CIO engine for `core:mediaserver` | `ktor-server-cio` pulls no Netty |
| DB | Room (KSP) with exported schemas | |
| Wire | `protobuf-lite` + `protobuf-kotlin-lite` codegen | see 02 §2 |
| Images | Coil with **only** the local/`FileFetcher` path registered | no network fetcher in the component |
| QR | `zxing:core` (encode + decode), no ML Kit, no Play Services | Play-policy clean and offline |
| Test | **JUnit4 via `kotlin.test`**; Robolectric where Android types are unavoidable; `androidx.benchmark` for the stream targets | |
