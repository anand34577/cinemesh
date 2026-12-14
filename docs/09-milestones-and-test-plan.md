# 09 — Milestones and test plan

**Scope:** how the work is sequenced, what each stage must produce, and how each acceptance test in
requirements §11 is proven. Names, ports, reason codes and numeric constants come from
[`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); requirement ids
(`C1`, `S1`, `T4`, …) from [`requirements.md`](requirements.md). Nothing here introduces a wire name.

A stage is a gate, not a date. Work on stage *n+1* starts when stage *n*'s exit criteria are met and
its measurements are written into [`07-android-platform.md`](07-android-platform.md) or the ADR they
touch. Where a claim rests on Android behaviour nobody has yet observed on a device, it says
**validate in Stage 0**.

---

## 1. The four stages as work packages

| Stage (requirements §12) | Contents | The question its gate answers |
| --- | --- | --- |
| 0 — Prototype | streaming, sync, hotspot capacity, background serving on real phones | are the assumptions in §2.4 true? |
| 1 — Solo | pairing, encryption, permissions, sharing, library, player | can two phones stream, seek and revoke with no room engine? |
| 2 — Together | rooms, sync, control options, late join, host takeover | do four phones hold the drift target for thirty minutes and survive losing their host? |
| 3 — Release | external players, security review, battery and device testing, polish | does A1–A8 pass on the release candidate, on the matrix, in the store build? |

### 1.1 Stage 0 — Prototype

| WP | Work package and artefacts | Entry | Exit |
| --- | --- | --- | --- |
| 0.1 | Rig: four phones (one on API 37), 5 GHz router with the WAN port unplugged, test-media set, adb capture. Artefacts: rig section in `07`, `testmedia/probe.txt` | phones available | four phones reach each other with no internet; `ffprobe` confirms each title's bitrate, faststart flag, codec |
| 0.2 | E1: bare range server (Ktor CIO) + Media3 1.11.x, no auth, no UI. Artefacts: E1 table, moov policy decision | 0.1 | numbers recorded per §2.2; an ADR if moov-at-end files change the design |
| 0.3 | E2: clock-sync harness, `Ping`/`Pong` pair plus a two-screen skew readout. Artefacts: E2 table, proposed constant edits | 0.1 | offset error measured against an external reference; RTT histogram under load |
| 0.4 | E3: three viewers pulling three titles from one phone. Artefacts: E3 table, default `max_streams` per device class | 0.2 (the server *is* the load generator) | thirty-minute throughput, thermal and battery records on three OEM families |
| 0.5 | E4: four foreground-service candidate builds, screen locked. Artefacts: E4 table, ADR-0007 confirmed or replaced | 0.2 | two hours per candidate per phone; survival, notification text, socket state recorded |
| 0.6 | Assumption ledger (§2.4) and a written go/no-go. Artefacts: ledger with an owner and verdict per row; contract constants edited if a measurement moved one | 0.2–0.5 | every row proven, falsified, or accepted as named risk; next stage allowed or a design changed |

### 1.2 Stage 1 — Solo

> Carried in from the build: upgrade to AGP 9 + `compileSdk 37` + current
> AndroidX in one change, and re-run the suite (`ADR-0014`).

| WP | Work package and artefacts | Entry | Exit |
| --- | --- | --- | --- |
| 1.1 | Skeleton: `build-logic` convention plugin with `checkModuleGraph`, Hilt graph, `NavHost`, tokens. Artefact: a build that fails on a module-rule violation | 0.6 | four tabs navigate with loading/empty/offline states; the guard rejects a deliberate bad dependency |
| 1.2 | `core:model` + `core:proto` with codegen and golden-byte tests. Artefacts: generated classes, tag-assertion suite | 1.1 | `Envelope` round-trips with the contract's tags; a changed tag fails a test, not a phone |
| 1.3 | `core:crypto` + `core:pairing`: Keystore P-256 identity, self-signed cert, pin, QR, 6-digit and manual-address paths, join handshake, trust store. Artefacts: pairing state machine, trust DB | 1.2 | two phones pair both ways; the pair survives an IP change; `PAIRING_MAX_ATTEMPTS` blocks a brute-force loop |
| 1.4 | `core:transport`: TLS 1.3 listener and dialer with the R6 rule, `Hello` transcript verification, heartbeat, backoff, per-peer actor, validation. Artefacts: `LinkActor`, reconnect log | 1.2, 1.3 | four phones hold `n(n-1)/2` = 6 sockets, no duplicates; a Wi-Fi toggle reconnects inside `RECONNECT_BACKOFF_MS` without re-pairing |
| 1.5 | `core:library`: SAF scan, filename parser, `quickHash`, posters, Room schema, `GrantTable`. Artefacts: parser table, hashing fixtures | 1.1 | a 2 000-file folder scans without dropping entries; nothing is shared by default (L1); a revoked grant is invisible to every read path |
| 1.6 | `core:mediaserver`: HTTPS range server, token table, SRT→VTT, health probe. Artefacts: the request matrix as tests | 1.4, 1.5 | every row of contract §5 returns its documented status, including `416`, multi-range `400`, `401` with `X-CM-Reason: TOKEN_EXPIRED`, `403` with a reason name |
| 1.7 | `core:player`: pinned `DataSource`, `PlaybackPort`, tracks, subtitles. Artefacts: the data source, the JVM fake of `PlaybackPort` | 1.6 | a remote title plays, seeks and resumes on all four phones |
| 1.8 | `service:sharing`, `feature:devices`, `library`, `home`, `player`. Artefacts: the Stage 1 build | 1.7 | one hour of serving with the screen locked on every matrix phone; the panel shows what M1 requires |

### 1.3 Stage 2 — Together

| WP | Work package and artefacts | Entry | Exit |
| --- | --- | --- | --- |
| 2.1 | `ClockSync`: offset estimation, RTT gate, EMA, per-peer state. Artefacts: estimator plus JVM scenarios | 1.4 | scenarios green; on device, residual offset inside the E2 result for a whole session |
| 2.2 | `RoomHost` + `RoomMember`: authoritative state, command numbering, policy check, buffer gate. Artefacts: state machine, scenario list | 2.1 | forty JVM scenarios green, including duplicate, stale and out-of-order commands |
| 2.3 | `SyncLoop`: 1 Hz comparison, tiered correction, dwell timer. Artefacts: correction traces from the fake | 2.2 | from a 900 ms starting error a fake member converges inside `DRIFT_DEADBAND_MS` and never oscillates |
| 2.4 | Commands on the wire: `RoomCommand`, `RoomState`, `RoomReady`, `RoomMemberState`, `RoomLeave`. Artefacts: mapping tests | 2.2 | R5 enforced both ways; a stale `term` is ignored, never applied |
| 2.5 | `Election`: succession order, `RoomClaim`/`RoomClaimAck`, term monotonicity. Artefacts: election traces | 2.4 | three simultaneous claims converge on one winner (highest `term`, lowest `device_id`), no member flaps back |
| 2.6 | `SourceApprovalRequest`, `ControlPolicy`, personal versus shared settings. Artefacts: policy matrix tests | 2.4 | a non-owner cannot room someone else's title without approval; volume, brightness, audio language and subtitles stay local (T4) |
| 2.7 | `feature:together` and the late-join path. Artefacts: the Stage 2 build | 2.5, 2.6 | a mid-playback joiner lands on the room position; a room stays up while that phone also serves three streams (T5) |

---

## 2. Stage 0 in detail

Stage 0 produces no shippable code. Every artefact is a measurement or a decision.

### 2.1 The rig

Four phones on one table, 5 GHz SSID with no internet path, chargers on, screen timeout raised except
where a test needs the screen locked. Test media is prepared on a workstation and pushed over USB:
four 1080p H.264 titles at ~8 Mbps, 40 minutes, `moov` at the front; the same content re-contained
with `moov` at the end; one MKV, one HEVC, one 4K at ~25 Mbps; one title with a sidecar `.srt` and
one with an embedded subtitle track.

### 2.2 The four experiments

| Experiment | What is measured | The number that changes the design | Decision it gates |
| --- | --- | --- | --- |
| **E1** range streaming to ExoPlayer | tap-to-first-frame from the app's own `elapsedRealtimeNanos` at the gesture and at `onRenderedFirstFrame`, so it is not a human reaction time; seek-to-first-frame at 25 %, 50 % and a random offset; bytes read before the first frame; the same three numbers for the `moov`-at-end file; the `206`/`416` responses the player actually provokes | p95 start above 3 s, or a `moov`-at-end file whose seek exceeds 2 s | the moov policy — play, warn or refuse — and the shape of `04`'s seek path |
| **E2** clock accuracy over a real link | `Ping`/`Pong` RTT distribution for the `CLOCK_SAMPLES_AT_JOIN` burst and the periodic pair every 15 000 ms; the fraction discarded above `CLOCK_MAX_ACCEPTED_RTT_MS`; residual offset error against an external reference — both phones show a running counter from their own estimate and are filmed side by side at 240 fps, where one frame of skew is 4.2 ms; repeated at minute 1, 10 and 30, and once with three streams running | p95 RTT above 100 ms (the gate discards everything and sync dies), residual error above ~60 ms (no headroom under 250 ms once `COMMAND_LEAD_MS` is 600), or offset movement past the deadband inside one 15 000 ms period | the tier thresholds, `CLOCK_SAMPLES_PERIODIC` and `COMMAND_LEAD_MS` — ADR-0009 |
| **E3** hotspot capacity with three concurrent streams | one phone serves three distinct 8 Mbps titles to three viewers, once through a phone hotspot and once through the router, thirty minutes each; aggregate throughput at the access point, per-stream `kbps` from `StreamStats`, rebuffer events, `Telemetry` thermal and battery, and whether `startLocalOnlyHotspot` starts at all per OEM | sustained aggregate under 24 Mbps, a stream that cannot hold 8 Mbps for five minutes, or thermal `SERIOUS` before thirty minutes | default `max_streams` per device class, whether admission control is measured rather than assumed, and ADR-0012's hotspot guidance |
| **E4** background serving with the screen locked | four candidate builds (`connectedDevice`, `mediaPlayback`, `dataSync`, `specialUse`), two hours each, screen locked, one stream, on every matrix phone; minutes until the service dies or the listener is reaped, what the notification reads, whether a new `GET` after twenty idle minutes is answered, battery drain per hour | any phone where `connectedDevice` dies before 120 minutes, or keeps the notification but loses the listener | the long-lived service type in ADR-0007, and whether `07` needs an OEM guidance screen |

### 2.3 What a person does, concretely

- **Start latency:** one hand taps the poster, the other runs a stopwatch only as a cross-check;
  the recorded number is the log's delta. Ten taps per title.
- **Seek latency:** double-tap to skip ten minutes; the log supplies gesture and first frame.
  Five seeks per phone.
- **Room skew:** prop both phones in a stand, film them with a third phone at 240 fps, tap Pause on
  the host, count frames between the two screens freezing. Five times, take the worst: this is the
  one measurement needing a human eye, and it decides whether a feature ships.
- **Service survival:** lock the screen, note the time, walk away. Request one stream at each
  ten-minute mark; write down the minute it stopped.

### 2.4 The assumptions Stage 0 can falsify

| # | Assumption | Tested by | If false |
| --- | --- | --- | --- |
| A-1 | `connectedDevice` is the right long-lived type for a LAN server and carries no time limit | E4, two hours, four candidates | `specialUse` with a declaration (ADR-0007), a review dependency |
| A-2 | `ACCESS_LOCAL_NETWORK` gates mDNS, outbound connects and inbound listeners as documented, and exempts loopback | a throwaway `targetSdk = 37` build on the API 37 phone: register NSD, accept an inbound connection, run the relay with the permission denied (ADR-0006) | keep `targetSdk = 36`; the permission path ships dormant and the flip moves past v1 |
| A-3 | a local-only hotspot can be created by the app on most of the matrix and survives a locked screen | E3 per OEM: start, read credentials, discover across it, lock the screen | Settings guidance becomes the default path; the API is a bonus (ADR-0012) |
| A-4 | Android NSD on `_cinemesh._tcp` finds peers within seconds on routers and hotspots, across OEMs | ten discovery cycles per device pair from 1.3 onward | the 6-digit code and manual address (C2) become first-class; `03`'s assumptions are rewritten |
| A-5 | one phone sustains three concurrent 8 Mbps streams for thirty minutes | E3 | `max_streams` defaults drop, admission control is measured, the copy says so |
| A-6 | Media3 1.11.x keeps stable `DataSource` behaviour for pinned TLS and never asks for multipart ranges | E1 plus a dependency-pin test | vendor a copy of the data source, or answer `400` on a real multi-range request |
| A-7 | the team's own files are mostly faststart; `moov`-at-end is rare | E1 on real files from the team's phones | scanning flags the file at add time and the UI warns before the first play |
| A-8 | battery drain while serving is tolerable without a charger for a full-length film | E4 and E3 drain records | low-battery stop becomes default-on at `LOW_BATTERY_STOP_PCT`, stated in the panel |

A-2, A-6 and A-7 are **validate in Stage 0** rows: no document settles them, and an emulator enforces
neither local-network permission nor a real radio, so only hardware counts.

---

## 3. Stage 1 and 2 sequencing

```mermaid
flowchart LR
  M["core:model"] --> P["core:proto"] --> C["core:crypto"] --> T["core:transport"]
  T --> D["core:discovery"] --> PR["core:pairing"] --> L["core:library"]
  L --> MS["core:mediaserver"] --> PL["core:player"]
  T --> R["core:room"]
  MS --> R
  PL --> R
  R --> F["feature:together"]
  PL --> F
```

| Must exist before | Because it is unusable otherwise |
| --- | --- |
| `core:proto` after `core:model` | wire types map to domain types, never the reverse |
| `core:transport` after `core:crypto`, before `core:pairing` | `Hello` is signed and verified, and the join handshake rides the transport |
| `core:library` before `core:mediaserver` | the server resolves `mediaId` through the store and the grant table; without them it is an open file share |
| `core:mediaserver` and `core:player` before `core:room` | a room that cannot schedule playback proves nothing |
| `core:room` before `feature:together` | the UI projects room state; it never owns it |
| `service:sharing` before any long run | every test longer than five minutes needs the foreground service |

| Slice | Stage | Demonstrated by | Proves |
| --- | --- | --- | --- |
| Pair two phones | 1 | QR scan, matching 6-digit SAS, both list each other | C1, C2, trust store, `PeerList` |
| Survive an address change | 1 | move one phone to another SSID and back | C5, R3 |
| Scan and browse locally | 1 | 2 000 files, parsed titles, posters, a corrected name | L1, L3, L6 |
| Stream one file, seek anywhere | 1 | ten seeks a test, worst case under 2 s | S1, S2 |
| Revoke mid-stream | 1 | the owner removes a title while it plays | L2, R2, A7 |
| Merge two libraries | 1 | one duplicate pair collapses to one row with two sources | L4, L5 |
| Serve with the screen locked | 1 | one hour, locked, two streams | A8 groundwork |
| One room, two members, then everyone controls | 2 | host-only play and pause, then a member seeks; the host applies it under a new `command_seq` | T1–T4 |
| Late join | 2 | a third phone joins at minute 22 | T1, A4 |
| Host takeover | 2 | force-stop the host; the longest-present member continues | T5, A5 |
| Two rooms, one source | 2 | a seek in room A does not move room B | A3 |

---

## 4. The eight acceptance tests as procedures

Reference conditions unless stated: four phones, one 5 GHz network with no internet, 1080p at 8 Mbps,
charging, everyone paired. Every run goes in the soak file *and* on a sheet naming tester and models.

| Test | Requirements §9 target it exercises |
| --- | --- |
| A1 | all four: start, seek, 250 ms drift, thirty-minute three-stream run |
| A2 | start latency; three remote streams |
| A3 | drift across two independent rooms; capacity indirectly |
| A4 | seek within 2 s, drift under 250 ms, late join |
| A5 | drift across a takeover; no numeric start or seek target |
| A6, A7 | none; they are security tests |
| A8 | the thirty-minute three-stream target, extended to seventy minutes |

**A1 — the reference scenario, thirty minutes, no internet.** *Setup:* P1 holds a library, the other
three hold one title each, all paired, router WAN unplugged. *Steps:* P1 starts the group and shares
to it; P3 and Me create a room on P1's title; P1 also watches P3's title Solo; P2 watches a P1 title
Solo; start a 30:00 timer when all four play. *Record:* start latency per phone, two seeks per viewer,
drift samples, rebuffers, bytes per stream, battery and thermal at 0/15/30 min. *Pass:* four
concurrent playbacks for thirty minutes with no internet and no crash; P1 sends three streams for the
full run with no stall; starts within 3 s; seeks within 2 s; room members inside 250 ms on 95 % of
samples.

**A2 — one library, four screens.** *Setup:* P1 holds everything, the other libraries are empty, four
distinct titles. *Steps:* P1 grants group scope; P2, P3 and Me each start a different Solo title from
P1; P1 starts a fourth locally with no stream; run 15:00. *Record:* per-stream `kbps`, `STREAM_LIMIT`
or `BUSY` occurrences, start latency, rebuffers, P1's thermal state and battery slope. *Pass:* three
remote streams plus one local playback, zero rebuffers, zero `BUSY` (the default
`MAX_STREAMS_PER_SOURCE` is 4), every start within 3 s, and empty libraries still browse and search.

**A3 — two rooms, one source.** *Setup:* P1 owns title X; room A is hosted by P2 with P3, both on X;
room B is hosted by Me, also on X. *Steps:* start both rooms; seek to 00:12:00 in A; pause in B; seek
in B; play in A. *Record:* every `RoomCommand` with its `room_id`, `term` and `command_seq`;
per-member drift; the two stream rates from P1. *Pass:* no command from one room appears in the
other; each room's members stay inside 250 ms; each room keeps playing while the other seeks.

**A4 — pause and seek reach everyone, and a late member lands correctly.** *Setup:* three phones in
one room, `ControlPolicy = HOST_ONLY` for the first half. *Steps:* host pauses, waits five seconds,
plays; host seeks to 00:20:00; switch to `EVERYONE` and have a member seek to 00:05:00; then a fourth
phone joins at about 00:22:00. *Record:* per event, the gesture instant and each phone's first frame
at the new position from the logs; the late joiner's first rendered position against the anchor.
*Pass:* every member reacts within 250 ms of the host's render; every seek resumes within 2 s on every
phone; the late joiner starts inside 250 ms, or waits at most `BUFFER_GATE_TIMEOUT_MS` and joins.

**A5 — losing the source, the host, and the network.** *Setup:* three sub-runs from a healthy state:
(a) P1 serves P2 and a room on P1's title; (b) room host P2, source P1; (c) the hotspot runs on one
phone. *Steps:* (a) force-stop CineMesh on P1; (b) force-stop it on P2; (c) switch the hotspot off, or
power the router down. *Record:* the notice and its `NoticeCode`, the instant of the kill and of each
visible reaction, seconds of buffered video played out, whether the unaffected stream kept running.
*Pass:* (a) buffered video plays out and each affected viewer sees `SOURCE_LEFT` with a next step;
(b) the longest-present member becomes host within `PEER_TIMEOUT_MS` plus one `TIMELINE_BROADCAST_MS`
(7 s), applies the last state, playback continues without restarting the title; (c) every phone shows
`NETWORK_LOST` and offers a rejoin, and none claims playback survived the break.

**A6 — an unapproved device gets nothing.** *Setup:* phone U, clean install, paired with nobody, on
the same LAN, plus a debug build that speaks the protocol. *Steps:* let U discover the service; send
`Hello` to `:47800`; try `GET /v1/media/{mediaId}` with no token, a random token, an expired token and
a token issued to another device; try `/v1/health`; loop the join handshake to hit
`PAIRING_MAX_ATTEMPTS`. *Record:* status code and reason per attempt, and the bodies, which must
contain no `mediaId`. *Pass:* the untrusted `Hello` closes the socket with `NOT_TRUSTED`; media
returns `401`, `401` with `X-CM-Reason: TOKEN_EXPIRED` and `403` `NOT_PERMITTED` for the borrowed
token; no `CatalogPage` or `PeerList` entry reaches U; the join loop ends in `RATE_LIMITED` after five
attempts in ten minutes; `/v1/health` returns only a stream count.

**A7 — removing access stops a live stream.** *Setup:* P2 streaming P1's title X Solo, two minutes
in. *Steps:* (i) revoke X for P2 only; (ii) repeat for the group; (iii) repeat while the viewer is
paused, then press play; (iv) remove P2 from the trust set. *Record:* bytes served after the revoke
(`StreamStats.bytes_sent` deltas plus the server log), time to the viewer's reaction, the notice, the
`StreamClosed` reason. *Pass:* at most the one in-flight request completes after the revoke and none
after it; the viewer sees `ACCESS_REMOVED` with a next step; the token is refused `403`
`PERMISSION_REVOKED`; renewal never succeeds; (iv) drops the socket and every token.

**A8 — over an hour of serving with the screen locked.** *Setup:* one model at a time as source,
serving two viewers, screen locked, run once on the charger and once on battery. *Steps:* start both
viewers, lock the source, leave it seventy minutes, request one new stream from a third viewer at each
ten-minute mark, then wake and request once more. *Record:* minutes served, service alive per mark,
battery per ten minutes, thermal state, notification text, and the OEM's report if it killed the
service. *Pass:* seventy minutes of continuous serving on every matrix phone, no service death, no
reaped listener, a new stream accepted at minute 70. A failure on one model becomes a risk-register
entry and a shown limitation, not a quiet exception.

---

## 5. Test infrastructure

### 5.1 JVM tests

| Suite | Module | Faked | Assertions worth writing |
| --- | --- | --- | --- |
| Clock sync | `core:room` | `MutableMonotonicClock`, scripted RTT and asymmetry | offset converges; a 120 ms sample is discarded; EMA honours `CLOCK_SMOOTHING_ALPHA`; a wall-clock jump changes nothing |
| Drift loop | `core:room` | `PlaybackPort` fake | nothing at 99 ms; rate within `DRIFT_RATE_MAX` at 400 ms; seek above 1000 ms; no new rate inside `DRIFT_RATE_MIN_DWELL_MS` |
| Command ordering | `core:room` | fake host clock | equal `command_seq` ignored, lower `term` ignored, both checks in R5's order |
| Election | `core:room` | three fake members, one scheduler | one winner per term; tie by lowest `device_id`; terms never go backwards |
| Buffer gate | `core:room` | fake readiness | proceed when all ready; proceed at `BUFFER_GATE_TIMEOUT_MS` regardless |
| Permission table | `core:domain` | time and peers, not IO | absent grant denies; a per-device grant excludes a third peer; revoke flips an open token to denied in the same instant |
| Filename parser | `core:library` | nothing | `S01E03`, `1x03`, years, and a corrected title staying corrected |
| `quickHash` | `core:library` | fixture files | under 2 MiB hashes whole; exactly 2 MiB matches the golden; a truncated tail differs |
| Proto mapping | `core:proto` | nothing | golden bytes per message; every tag asserted against the contract |

These suites import nothing Android, so they run in a plain JUnit5 process with no emulator.

### 5.2 Instrumentation tests

| Area | Approach | Note |
| --- | --- | --- |
| SAF scanning | a test `ContentProvider` serving `DocumentsContract` trees, plus Espresso-Intents returning a canned tree URI | **validate in Stage 0**: the tree-permission injection path is the fragile part |
| Range server | start it on `127.0.0.1` in-test, drive it with a real socket | covers contract §5's full status matrix including `416` and multi-range `400` |
| TLS pinning | generate a cert in-test, connect with the wrong pin, expect failure | proves the pin check is real and not hostname verification |
| Foreground service | start, lock, wait, assert the listener still answers | the short version; the hour lives in A8 |
| Permission flow | request `ACCESS_LOCAL_NETWORK`, deny, assert `LocalNetworkDenied` and the notice | **validate in Stage 0**: an emulator may not enforce the gate, so a green test proves nothing about hardware |

### 5.3 The rigs

| Rig | Devices | Used for |
| --- | --- | --- |
| Desk pair | 2 phones, one router | every slice from 1.3 to 1.7; fast enough to loop ten times an hour |
| Reference four | 4 phones, 5 GHz router with no WAN | A1–A5 and every drift number that matters |
| Capacity four | 4 phones, phone hotspot | E3, A2, A8; the only rig where the radio is the variable |

Keep the rigs physically fixed: same table, same distance, same charging state. A drift figure taken
while someone walks past with a phone in a pocket is not a measurement.

### 5.4 Soak metrics and getting them off the phone

| Metric | Source | Cadence | Purpose |
| --- | --- | --- | --- |
| drift sample | `RoomMemberState.drift_ms`, per member | `DRIFT_CHECK_INTERVAL_MS` | the 250 ms / 95 % target |
| start latency | gesture at `elapsedRealtimeNanos`, then `onRenderedFirstFrame` | per play | the 3 s target |
| seek latency | seek gesture, first frame after it | per seek | the 2 s target |
| rebuffer count | `Player.Listener` transitions plus total stall time | per event | the thirty-minute no-stall target |
| bytes per stream | `StreamStats.bytes_sent`, `kbps`, `buffer_ms` | per event, 2 s sample | where the bits went, who is starving |
| battery, thermal, streams | `Telemetry` | `TELEMETRY_INTERVAL_MS` | drain slope, throttle point |
| RTT histogram | `Ping`/`Pong` samples, accepted and rejected separately | per exchange | whether sync was possible at all |

Logging is a ring buffer of NDJSON in the app's own external files directory, rotated at 8 MiB and
capped, one wall-clock field per line for correlation and every interval from the monotonic clock.
Nothing is uploaded: R9 forbids a network path and the test build adds none. Three ways out, best
first:

1. `adb pull /sdcard/Android/data/<app>/files/cinemesh-logs/` over USB.
2. Settings → Diagnostics → Export, a ZIP through `ACTION_CREATE_DOCUMENT` to a USB stick or
   Downloads — the only path on a device without developer options.
3. Photograph the on-screen summary (worst drift, rebuffers, bytes, minutes served) when the phone
   belongs to someone who will not enable adb.

---

## 6. Risk register

| Risk | Detected by | Fallback | Decides |
| --- | --- | --- | --- |
| Play rejects or restricts the `ACCESS_LOCAL_NETWORK` declaration | submit early in Stage 1 while `targetSdk` is 36 (ADR-0006) | ship on 36 without it; the flip waits for approval | product owner with eng lead |
| `connectedDevice` is refused, restricted, or reaps the listener on an OEM | E4, two hours per candidate | `specialUse` with a declaration; failing that, OEM guidance and a supported-device list | eng lead |
| OEM battery savers kill the service with the screen locked | A8 per model | detect the stop, show the requirements §8 explanation, link to the OEM setting; drop the model from the matrix if unresolved | eng lead; product owner for the matrix |
| Sustained uplink on a phone hotspot cannot hold three 8 Mbps streams | E3 | lower default `max_streams` per class, warn before the third stream, prefer the router and put the hotspot on the least-loaded source | eng lead |
| Three concurrent 8 Mbps streams exceed a phone's radio even on a good router | E3, A1, A2 | admission control from a measured throughput figure; `STREAM_LIMIT` and `BUFFER_STARVED` surfaced earlier and honestly; no quality ladder in v1 (ADR-0008) | eng lead |
| `moov` at the end makes first play and seek miss their targets | E1 on real files; a scan-time probe | flag the title, warn before play, refuse the external-player handoff; remuxing stays out of v1 | eng lead |
| mDNS unreliable on some routers or OEMs, or blocked by AP isolation | ten discovery cycles per pair, then every slice | the 6-digit code and manual address (C2) become first-class; `ROUTER_ISOLATION` suggests a hotspot | eng lead |
| Real p95 RTT above `CLOCK_MAX_ACCEPTED_RTT_MS`, so no sample is ever accepted | E2 histogram, counting rejected samples | raise the constant, accept the larger error, raise `COMMAND_LEAD_MS`; edit the contract with the measurement beside it | eng lead |
| Media3 1.11.x changes the `DataSource` API under a bump | the version pin plus an E1 harness re-run | vendor a minimal copy of the data source; the pin already forbids silent upgrades | eng lead |
| SAF grant withdrawn underneath a running stream | A7 variant, or a manual revoke in system settings | `MEDIA_UNAVAILABLE` with a next step, and no crash on the reader thread | eng lead |
| The four tabs cannot meet "two taps to play" once permissions and room choice are in the path | Stage 1 UX pass, timed with a stopwatch by someone who has not seen the app | long-press quick actions on the grid, as `01` §8 assumes | product owner |

---

## 7. Definition of done

| Stage | Done when |
| --- | --- |
| 0 | four experiments on three OEM families including one API 37 phone, tables here and a decision line each; every §2.4 row has a verdict and an owner; any constant a measurement moved is edited in the contract in the same change, with the measurement beside it; a written go/no-go names the design changes now in force |
| 1 | two phones pair by QR and by manual address, each surviving an address change, and a brute-force loop is refused; four phones hold six control sockets with no duplicates and reconnect after a Wi-Fi toggle without re-pairing; ten-offset seeks all under 2 s and p95 start under 3 s on the reference rig; a revoke stops a live stream within one request (A7, Stage 1 form); two libraries merge with one duplicate collapsed by content and no path or filename in a packet capture; one hour of locked-screen serving on every matrix phone; the §5.1 suites green in CI and the module-graph check failing the build on a violation |
| 2 | A1, A3, A4 and A5 pass on the reference rig with drift read from the logs rather than from impression; a room survives losing its host within 7 s without restarting the title; a late joiner lands inside 250 ms; one foreground room plus three served streams on the same phone (T5) for thirty minutes; no command accepted twice and no stale term applied, proven by the JVM scenarios |
| 3 | A1–A8 pass on the release candidate on the final matrix, sheets and logs archived; the `06` checklist complete with no open high finding, including token binding, the pin check and the parser fuzz; VLC and MX Player each play a remote title through the loopback relay with working seeks and subtitles on three phones; the accessibility pass done and every error string carrying a `ReasonCode`, a `NoticeCode` and an `ActionHint` (R8); every matrix phone given an A8 verdict, with any failure shown in the app; the Play submission filed as below |

**What version 1 means.** Exactly these four stages completed and A1–A8 passing on the release
candidate, shipping `minSdk 29`, `compileSdk 37`, `targetSdk 36`, `PROTOCOL_VERSION` 1, with no
transcoding, no saving of files, Android only, and external players in Solo mode only. The Play
submission carries the foreground-service declaration, the data-safety form (nothing collected),
and either an approved `ACCESS_LOCAL_NETWORK` declaration or a recorded decision to ship on 36 with
the flip scheduled. The known-limitations list is written down: no quality reduction on a slow
network, `moov`-at-end files flagged rather than fixed, external players Solo-only, no Wi-Fi
Direct, no downloads, no iPhone or desktop viewer.

---

## Contract deltas — reconciled

1. **Accepted — a notice for a sharing stop the app did not choose.** `NoticeCode` 11
   `SHARING_STOPPED_BY_SYSTEM` with `ActionHint.OPEN_SETTINGS` is now in the contract, so the plan
   and the implementation use it rather than borrowing `BATTERY_STOP`. The A8 cases in §5 should
   read that way.
2. **Rejected — a source-side rebuffer count.** `StreamStats` already carries `kbps` and
   `buffer_ms`, and the viewer's own log carries the count. No change, recorded here so the idea is
   not proposed again.
