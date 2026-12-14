# Development notes

The engineering status log kept while CineMesh was built, moved here from the README at 1.0.0. The README now describes the app; this page keeps the measurements and the reasoning behind them.

## Status

**Stage 1 complete on the wire, verified across two devices.** A physical motorola edge 60 pro
(API 37) and an API 37 emulator form a group: one starts it, the other joins with the six digits,
both show the same six digits (the SAS), the host approves, and both lists show two phones online
with each other's battery over a live control channel. It works in both directions: phone hosting
with the emulator joining, and emulator hosting with the phone joining. On two real devices on one
Wi-Fi — the phone and a Realme Pad — the same run passes in both directions.

**The library is real too.** Pick a folder, and the videos in it appear with their filenames parsed
into titles, and play. Measured on the phone: 71 files from `/sdcard/Anime` scanned, `71 titles from
1 phone` on the grid, a film played `0:00 → 0:13`, and `Continue watching` reopened it at `0:20`.

**What you share is yours to decide.** Picking a folder publishes it; a switch per folder withdraws
it again, and a switch on any title's sheet hides that one film inside a shared folder (or shares one
out of a paused one). Hidden titles carry a `PRIVATE` marker and the Settings panel counts what is
out: `70 of 71 titles are visible to your group`. The decision is stored as intent — folder flag plus
per-title pin — and derived into `owned_grant`, the one table a media request reads
([ADR-0018](adr/0018-owner-controls-what-is-shared.md)).

**Watching a friend's file works.** A paired phone publishes its granted titles as one catalogue page,
and the viewer's grid is the *group's* library: 70 of the phone's 71 titles, every card naming whose
phone it is on, and a tap asks the owner for a `StreamOpen`. The owner checks the grant, starts its
media server once, and answers with a token; the viewer plays `https://<the phone that just
answered>:47801/v1/media/{id}` through the pinned client, renewing a 120 s token from the loader
thread. Measured on the phone and the Realme Pad: `stream: opened 'Free! Dive to the Future'`, then
`serve: media 206`, and the pad's player showed `Playing from CineMesh on motorola edge 60 pro` with a
live scrub bar.

**Posters are real frames now.** A title's artwork is a frame of the film, taken a third of the way
in: extracted from the file on the phone that owns it, and asked for over the control channel
(`PosterRequest`/`PosterReply`) by a phone that has no bytes to decode. Two decodes run at a time and
each frame appears as it lands, so the grid fills in while you look at it. The duotone is what a title
with no frame yet falls back to. The sheet shows it too, and a poster is only served for a granted
title — hiding a film hides its frame.

The limits are honest rather than hidden. The pad decodes no 10-bit HEVC — the whole library is
`HEVC x265 10bit`. The player retries on the platform's **software** decoders when the hardware one
refuses the file (the subtitle says "software decoding"), and on this pad both refuse: it has no
Main10 decoder of either kind, and the card says so in one sentence. Matching a player that bundles
its own decoder would mean shipping an FFmpeg extension — an NDK build and a licence question, noted
as a follow-up rather than pretended. And privacy is enforced live, not only in the UI: hiding
a title mid-stream produces `stream: stopped 1 live stream(s)`, sends a 69-title page, and the viewer's
grid drops from 70 to 69 in the same second.

A group also survives a restart now. Closing the app is not leaving the group: the host comes back
advertising with a fresh code, and a member re-dials the phone that admitted it.

| | |
| --- | --- |
| Unit tests | **767** executions across variants, 0 failures (`./gradlew test`) |
| App | builds a debug APK (`./gradlew :app:assembleDebug`) |
| Design | complete, in [`docs/`](README.md) |

### Working, and tested

| Module | What it does |
| --- | --- |
| `core:model` | Crockford-base32 identifiers, every wire enum with its contract number, all 56 tunables |
| `core:proto` | hand-written protobuf codec and the **complete** body catalog: session, pairing, trust, library, permissions, rooms, streams, notices (149 tests) |
| `core:crypto` | P-256 identity keys, self-signed X.509 from raw DER, pinning, `CM-HELLO`/`CM-JOIN` transcripts, the six-digit code, signature verification |
| `core:transport` | WebSocket framing (frame cap enforced before allocation), TLS 1.3 listener and dialer, the mutual signed hello |
| `core:pairing` | the pairing ticket as a versioned base32 payload, the host and joiner state machines, the attempt budget, the trust set with tombstones, and the whole exchange over real loopback TLS (53 tests) |
| `core:discovery` | TXT record, result filter, presence model, probe throttle, AP-isolation inference, DNS-SD registration and browsing, the TLS reachability probe |
| `core:mediaserver` | HTTPS range server (`200`/`206`/`416`/`400`/`401`/`403`/`429`), stream-token table with TTL, renewal and revocation |
| `core:relay` | loopback HTTP range relay for external players, SRT to WebVTT conversion (20 tests, one of them a real socket round trip) |
| `core:player` | the pinned `DataSource` — the only client allowed to reach a peer's media port — with the `401`/`TOKEN_EXPIRED` renewal path, plus the ExoPlayer wiring |
| `core:library` | filename parser, structural quick hash, SAF scanner, the SQLite store and the merged-view query, poster extraction and its cache key, metadata probe, subtitle sidecars (81 tests) |
| `core:room` | clock-offset estimation, the room state tuple and command ordering, the three-tier drift controller |
| `core:designsystem` | cinematic-editorial theme, typographic duotone posters, and the component set the screens are made of |
| `:app` | four tabs, Settings, a real identity on disk, a real trust set mirrored into SQLite, group formation wired to discovery and pairing (and restored on launch), the host's approval card with the SAS, per-second telemetry (battery both ways), the local-network permission requested at launch (ADR-0016), the **real library** — folder picker, scan, merged grid of every source — the owner's share controls derived into the grant table (ADR-0018), peer streaming with catalogues, tokens and renewal (ADR-0019), and one player for both kinds of title with edge-to-edge chrome, gesture seeking, speed and a failure sentence (ADR-0017) |

The proofs that matter are the ones that use a real socket: a TLS 1.3 handshake that succeeds
against a pinned key and fails against another, a signed `Hello` exchange that rejects a forged
signature, a **four-message join over loopback TLS** where both sides end up with the same six digits
and the same peer row, a relay answering `206` with the documented `Content-Range`, and a media
server serving two viewers the same title at different offsets.

### Demo, not real yet

`core/domain/Demo.kt` is still the catalogue the previews and the feature-module tests render.
Nothing at runtime binds it: `CineMeshApplication` now builds `LiveLibraryRepository`, so the group,
sharing and library ports are all real.

### Added in the 1.0 pass

| | |
| --- | --- |
| Mesh | every phone dials every trusted phone and keeps redialling; any phone can stream from any other |
| Watch together | rooms wired to live peers: invites, shared play/pause/seek/speed, clock sync and drift correction |
| QR join | the host's Friends screen shows a QR code (code, address and certificate pin); scan it in the app or with the phone camera (`cinemesh://join`) |
| Activity | the owner sees who is watching which of their titles, live with progress, plus a history; viewers can opt out in Settings |
| Series | episodes fold into one show, named from the folder when the filename only says the episode; "Up next" plays the next episode |
| Old phones | automatic software-decoding fallback, an "always software" switch, FFmpeg audio (AC3, E-AC3, DTS, TrueHD), a clear notice when a track can't play, and "Open in another player" |
| Service | a `connectedDevice` foreground service keeps the phone reachable with the screen off |

### Still open

| | |
| --- | --- |
| Codec pre-flight | a viewer learns its decoder cannot handle a title only after it asks for the token: `CatalogEntry` carries no codec string yet |
| 10-bit HEVC in-app | the FFmpeg build bundled here decodes audio only; a phone with no Main10 decoder still needs another player (VLC) for those files |

Five implementation deviations, each with its reason and the work to close it, are recorded in
[ADR-0015](adr/0015-implementation-deviations.md). The one that changes something a firewall
sees is the join leg listening on 47802 instead of the control port.

## Building

Requires a JDK 17-21 on `JAVA_HOME` and the Android SDK with platform 36. The Gradle wrapper is
committed (8.14.3), so nothing else needs installing.

```bash
export JAVA_HOME="/c/Program Files/Eclipse Adoptium/jdk-17.0.19.10-hotspot"
./gradlew test                 # 767 unit tests, 0 failures
./gradlew :app:assembleRelease # signed when keystore.properties exists (git-ignored)
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

Two environment notes, both recorded in [ADR-0014](adr/0014-pinned-agp-8-stack.md):

- **Use JDK 17, not the Android Studio JBR.** Studio now bundles a JetBrains Runtime 25 whose
  version string Kotlin's compiler cannot parse, and the build fails with the bare message
  `25.0.2`. `gradle.properties` pins the JDK for that reason.
- **`compileSdk` is 36.** The newest AndroidX releases require AGP 9 and `compileSdk 37`;
  taking that upgrade is a deliberate, separate change.

`local.properties` (git-ignored) must point at the SDK, which Android Studio creates on first
open:

```properties
sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
```

## What the design says

- Every phone runs the same app and can be, at the same time, a media source, a viewer, and
  the coordinator of a watch-together room.
- Video travels source → viewer, never through a third phone. The room host decides *what*
  everyone plays; it does not carry anyone's bytes.
- Control messages live on their own TLS port (47800) in front of the media port (47801), so
  a seek storm cannot starve a room command.
- Trust is anchored in a per-installation key in the Android Keystore. A QR code carries a
  one-time join secret and the host's key pin; a six-digit code lets two humans confirm the
  exchange but never authorises anything on its own.
- Together playback schedules every command slightly in the future on the room host's clock,
  then repairs drift in three tiers: ignore under 100 ms, nudge the rate under 1 s, seek
  above that.
- Sharing runs in a `connectedDevice` foreground service; Android 17's
  `ACCESS_LOCAL_NETWORK` permission is implemented now and gated behind a target-SDK
  decision (ADR-0006).

## Reading order

| Start here | |
| --- | --- |
| [System overview](00-architecture-overview.md) | the boxes, the sockets, the three flows |
| [Module map](01-module-map.md) | where the code goes and what may depend on what |
| [Contract reference](reference/identifiers-and-contract.md) | **normative**: identifiers, ports, protobuf catalog, every constant |

Then, by area: [control protocol](02-control-protocol.md) ·
[discovery and pairing](03-discovery-pairing-trust.md) ·
[media streaming](04-media-streaming.md) ·
[room sync](05-room-sync.md) ·
[security model](06-security-model.md) ·
[Android platform](07-android-platform.md) ·
[library and data model](08-library-and-data-model.md) ·
[milestones and test plan](09-milestones-and-test-plan.md).

Every non-obvious decision has a record under [`docs/adr/`](adr/), with the options that
lost.

## The rules this design keeps

1. No file path, filename or storage URI ever leaves the phone that owns it. The only shared
   handle is an opaque `mediaId`.
2. Nothing is shared until its owner grants it, and every media request is re-checked against
   the current grant — which is what makes revoking access stop a stream that is already
   playing.
3. Trust is a public key, not an address. Reconnecting after an IP change is free; a changed
   key is a new device that needs approval.
4. No internet code path exists. No analytics, no crash reporting, no DNS, no cloud.
5. Every user-visible failure carries a plain sentence and a next step.

## Contributing to the design

The contract is normative and everything else derives from it. If an implementation needs a
message or a constant that is not in
[`docs/reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md),
add it there first, with a never-before-used field number, in the same change as the code
that uses it. Never reuse a field number. Never rename a message: add a new one.

Open questions that still need a human decision are listed in
[`docs/README.md`](README.md#open-questions).
