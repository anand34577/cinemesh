# 00 — System overview

**Scope:** how CineMesh is put together and why, at the level of boxes, sockets and
sequences. Numbers and names come from
[`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); this
document explains the shape that the contract is written into.

---

## 1. The shape of the system

Every installation of CineMesh is the same app with the same capabilities. There is no
server, no account and no cloud. Each phone that shares holds two listeners; each phone
that watches holds outbound connections to the phones it watches from.

```
                        ┌──────────────────────────── one Wi-Fi LAN ────────────────────────────┐
                        │                                                                       │
   ┌────────────────┐   │   ┌────────────────┐   ┌────────────────┐   ┌──────────────────────┐   │
   │  P1  viewer    │   │   │  P2  viewer    │   │  P3  source    │   │  P4  room host       │   │
   │                │   │   │                │   │                │   │                      │   │
   │  player ───────┼───┼──▶│  player        │   │  control :47800│◀──┼─ room coordinator    │   │
   │  room member   │   │   │  actor         │   │  media   :47801│   │  (state, seq, term)  │   │
   │  media :47801◀─┼───┼───┼────────────────┼───┼────────────────┤   │                      │   │
   └────────────────┘   │   └────────────────┘   └────────────────┘   └──────────────────────┘   │
          │  ▲          │                                                        ▲              │
          │  └──────────┼──────── control sockets, one per trusted peer ─────────┘              │
          │             │                                                                       │
          └─────────────┴─────────────── streams travel source → viewer ────────────────────────┘
                                       (never relayed through the room host)
```

Four properties fall out of this picture, and each one is a decision worth defending:

1. **Video never passes through a third phone.** A room host coordinates; it does not relay.
   Relaying would double the hops, double the latency and put the whole room behind one
   device's uplink. The room host's only power is deciding *what* everyone plays, not moving
   the bytes.
2. **Control and media are separate ports.** `47800` carries protobuf commands, `47801`
   carries bytes. A seek storm cannot starve a `RoomCommand`, and a stalled stream cannot
   block a heartbeat that would otherwise trigger a host election.
3. **Control channels are per peer, not per group.** With four trusted phones each holds
   three sockets. Nothing is aggregated centrally, so the "combined library" is a merge done
   independently on every phone, and the departure of any one phone removes exactly one
   socket.
4. **The source is authoritative about its own files.** Permissions live on the owner. A
   viewer that lies about its identity gets nothing, because the media server re-checks the
   token and the grant on every request.

The cost of this shape is that the phone with the most files on it is also a phone with the
most upload traffic — which is why the spec suggests the busiest source turns on the
hotspot: on a hotspot, the access point itself is the choke point, and it is better to have
the heaviest sender already wired to it than to cross the air twice.

## 2. Roles are independent

| Role | Holds | Fails how |
| --- | --- | --- |
| Network host (hotspot / router) | the L2 link | everyone loses the link at once (`NETWORK_LOST`) |
| Source | files, `:47801`, grant table | its viewers starve after buffer; other sources unaffected |
| Viewer | player, per-peer control sockets | only itself; the room continues |
| Room host | room state machine, command numbering, term | one election among remaining members |

One phone commonly holds all four. The reference scenario in requirements §4 has P1
watching *and* serving three streams, while P3 and the user watch P1's file together.

## 3. The three flows

### 3.1 Joining a group (once)

```mermaid
sequenceDiagram
    participant H as Host phone
    participant Q as QR code
    participant V as Joining phone
    H->>H: Start group → groupId, identity key, TLS cert
    H->>Q: Pairing ticket (groupId, host key pin, joinSecret, expiry)
    V->>Q: scan
    V->>H: TLS to :47800, pin check against ticket
    V->>H: JoinHello(joinSecretId, identityPub, tlsSpki)
    H->>V: JoinChallenge(nonce, hostIdentityPub, hostPin)
    V->>H: JoinProof(sig over secret‖nonce‖both keys)
    H->>H: user sees "P2 wants to join" + 6-digit SAS
    V->>V: user sees the same 6-digit SAS
    H->>V: JoinDecision(approved, peer record)
    H->>H: TrustGranted fan-out to existing peers
```

The QR code is a *transport for a key pin plus a one-time secret*, not a password. What
makes the join safe is that the joiner pins the host's key before sending anything
sensitive, and the host verifies a signature made with the joiner's identity key over a
secret only the QR holder could have. The six-digit code exists so two humans can confirm
they are looking at the same exchange — it is never sufficient by itself (requirements §7).
Details in [`03-discovery-pairing-trust.md`](03-discovery-pairing-trust.md).

### 3.2 Watching something on someone else's phone (Solo)

```mermaid
sequenceDiagram
    participant Exo as ExoPlayer (viewer)
    participant DS as PinnedHttpsDataSource
    participant Ctl as Control socket
    participant Src as Media server (owner)
    Exo->>DS: open(mediaId, position)
    DS->>Ctl: StreamOpen(mediaId, resumeAt)
    Ctl->>Src: StreamOpen
    Src->>Src: check trust → grant (current) → limits
    Src-->>Ctl: StreamOpened(token, expiresAt)
    Ctl-->>DS: token
    DS->>Src: GET /v1/media/{id} Range: bytes=N-
    Src-->>DS: 206 + Content-Range
    DS-->>Exo: bytes
    Exo->>DS: seek → new open() at a new offset
    Note over DS,Src: a second socket, up to MAX_SOCKETS_PER_PEER
    DS->>Ctl: StreamTokenRenew when < STREAM_TOKEN_RENEW_AT_MS left
```

Solo needs no room and no coordinator. Its hard parts are the pinned TLS trust manager
(there is no CA), correct `206` range semantics so seeking works anywhere in the file, and
token renewal that does not interrupt playback. See
[`04-media-streaming.md`](04-media-streaming.md).

An external player is the same flow with one extra hop: the viewer's app opens a loopback
relay (`127.0.0.1:<ephemeral>`) with a `relayId` in the path, hands the resulting `http://`
URL to VLC or MX Player, and proxies its range requests to the source over the pinned
connection. That is what makes external players work at all with a self-made certificate —
the player talks plain HTTP to software on its own phone, and never meets our TLS.

### 3.3 Watching together

```mermaid
sequenceDiagram
    participant Host as Room host
    participant A as Member A
    participant B as Member B (slow)
    Host->>A: RoomState(term=1, anchor, playing, seq=41)
    Host->>B: RoomState(term=1, anchor, playing, seq=41)
    A->>Host: RoomCommand(seek 00:12:00, effective_at = host_now + 600ms)
    Host->>Host: permission check (policy), seq=42, schedule
    Host->>A: RoomCommand(seq=42, effective_at)
    Host->>B: RoomCommand(seq=42, effective_at)
    A->>Host: RoomReady(seq=42, buffered_until)
    B->>Host: RoomReady(seq=42, buffered_until)
    Host->>Host: all ready, or BUFFER_GATE_TIMEOUT_MS elapsed
    Note over A,B: both act at effective_at, then a 1 Hz drift loop<br/>keeps them within DRIFT_DEADBAND_MS
    A->>Host: RoomMemberState(drift -40ms, PLAYING)
    B->>Host: RoomMemberState(drift +180ms, PLAYING)
```

Commands are *scheduled slightly in the future* rather than applied on arrival, because
arrival times differ by tens of milliseconds and no amount of sequence numbering fixes
that. The host holds the truth: `(mediaId, playing, anchorPosition, anchorAtHostClock, rate,
commandSeq, term)`. Every member converts "anchor at host clock" into its own clock using a
measured offset. Correction is tiered: do nothing under `DRIFT_DEADBAND_MS`, nudge playback
rate under `DRIFT_RATE_ZONE_MS`, seek above it. See
[`05-room-sync.md`](05-room-sync.md).

A room changes hands if the host disappears: members hold `joined_seq` as an agreed
succession order, the next one claims with a higher `term`, and everyone accepts the highest
term, tie-broken by the lowest `deviceId`.

## 4. Trust boundaries

```
┌─ device boundary ─────────────────────────────────────────────┐
│  UI (Compose)         ← sees only domain models, never bytes  │
│  domain use cases     ← permission checks are re-run here too  │
│  ─────────────────────────────────────────────────────────────│
│  transport layer      ← the only place that parses protobuf    │
│  crypto               ← the only place that touches Keystore   │
│  media server         ← the only place that touches SAF paths  │
└───────────────────────────────────────────────────────────────┘
        ▲ TLS 1.3, pinned certificate, identity-signed transcript
        ▼
   another phone's identical stack
```

Three invariants are worth stating because they are the ones that break quietly:

- **A `mediaId` is the only handle that crosses the boundary.** Paths, URIs and filenames
  stay on the owner. (`R1`)
- **The transport never decides permission, and the UI never decides it either.** Both ask
  the same permission table, at request time, which is what makes revocation stop an
  in-flight stream. (`R2`)
- **Trust is a public key, not an address.** Reconnecting after an IP change is free;
  a changed key is a new device. (`R3`)

## 5. Android 17 and the local network

The app's whole reason to exist is `ACCESS_LOCAL_NETWORK`-class traffic, and from Android 17
that is gated. Both directions are affected — mDNS, outbound connects to peers, and the
listeners that accept inbound connections. See
[`07-android-platform.md`](07-android-platform.md) for the permission, foreground-service
and battery rules, and [`ADR-0006`](adr/0006-target-sdk-36-with-local-network-path.md)
for the target-SDK decision this forces.

## 6. Where the hard problems live

| Problem | Looks easy | Is actually |
| --- | --- | --- |
| Seeking anywhere instantly | "send the right range" | MP4 `moov` placement, `206` semantics, ExoPlayer reopening the source on seek, and a token that must not expire mid-seek |
| Phones starting together | "send play to everyone" | clock offset accuracy, scheduling lead time, buffer gates, and corrective nudges that are inaudible |
| Host loss | "pick someone else" | two phones claiming at once, a state that both believe, and members that must not flap |
| Three streams from one phone | "Wi-Fi is fast" | sustained uplink on a phone radio, thermal throttling, and a foreground service the OEM will try to kill |
| External players | "hand it the URL" | self-signed TLS, range support, and subtitle formats |

## 7. Reading order

| If you want to | Read |
| --- | --- |
| know what code goes where | [`01-module-map.md`](01-module-map.md) |
| implement the control channel | [`02-control-protocol.md`](02-control-protocol.md) |
| implement discovery and pairing | [`03-discovery-pairing-trust.md`](03-discovery-pairing-trust.md) |
| implement streaming and seeking | [`04-media-streaming.md`](04-media-streaming.md) |
| implement sync and elections | [`05-room-sync.md`](05-room-sync.md) |
| understand the trust model | [`06-security-model.md`](06-security-model.md) |
| deal with Android | [`07-android-platform.md`](07-android-platform.md) |
| implement scanning, matching, posters | [`08-library-and-data-model.md`](08-library-and-data-model.md) |
| plan the work and the tests | [`09-milestones-and-test-plan.md`](09-milestones-and-test-plan.md) |
| know why a decision was made | [`adr/`](adr/) |
| look up a constant or a field number | [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md) |
