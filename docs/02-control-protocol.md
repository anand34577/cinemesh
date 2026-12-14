# 02 — Control protocol

**Scope:** one TLS 1.3 WebSocket per peer on `CONTROL_PORT` 47800, the protobuf framing on it,
the lifecycle of a link, and the checks `core:transport` applies before anything reaches
`core:domain`. Names, field tags, codes and constants are normative in
[`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md). Room
semantics are [`05-room-sync.md`](05-room-sync.md), stream mechanics
[`04-media-streaming.md`](04-media-streaming.md), pairing
[`03-discovery-pairing-trust.md`](03-discovery-pairing-trust.md). Module boundaries and the
seams cited below as "01 §n" are in [`01-module-map.md`](01-module-map.md). This document is
what you implement in `core:transport`.

---

## 1. Transport

One WebSocket per peer, TLS 1.3, port 47800 bound to `0.0.0.0`, at
`wss://<peer-ip>:47800/v1/control`. No `Sec-WebSocket-Protocol` is negotiated: version agreement
is `Hello.proto_min/proto_max` (contract §4.1), not the HTTP upgrade.

| Property | Value | Source |
| --- | --- | --- |
| Port / bind | 47800, all interfaces | contract §2 |
| TLS | 1.3 only; any certificate accepted at the TLS layer, pinned afterwards | contract §5, §7 |
| Frames | binary only; a TEXT frame is a protocol violation | contract §3 |
| Envelopes per frame | exactly one, each direction; a fragmented message is reassembled first | this doc |
| Max frame | 262144 bytes (256 KiB), enforced on send and receive | derived, §3 |
| Listener cap | `MAX_PEERS` = 16 accepted sockets | contract §7 |
| Client | OkHttp `WebSocket` (already present via `media3-datasource-okhttp`) | 01 §10 |
| Server | Ktor server CIO `WebSockets`, same engine as `:47801` | 01 §7 |

The listener lives in `service:sharing`, foreground service type `connectedDevice`
(uncapped, declared with `FOREGROUND_SERVICE_CONNECTED_DEVICE` plus `CHANGE_NETWORK_STATE`). At
`targetSdk` 36 local-network traffic is not gated; the `ACCESS_LOCAL_NETWORK` request and Play
declaration must already exist so moving to 37 is a flip. See
[`07-android-platform.md`](07-android-platform.md).

### 1.1 Why a WebSocket and not a raw socket stream

Multiplexing is not wanted — one peer, one ordered message stream, and `:47801` already isolates
bulk bytes. Three other properties are wanted, and each is a class of bug we do not write:

| Property | Without it you write | With it you get |
| --- | --- | --- |
| Framing | a length prefix, a max-length guard, a partial-read loop | the protocol delimits messages; the frame *is* the `Envelope` |
| Close semantics | "FIN or abort?" plus a write/close race | an orderly close frame with a code, distinguishable from a transport abort |
| Per-message delivery | dedupe, byte counting and size limiting against a byte stream | the frame is the unit of dedupe, of the `bytes` log field and of the size check |

Costs, honestly: a 2–6 byte per-frame header (masked client→server, unmasked server→client), one
extra round trip folded behind the TLS handshake, and a dependency we already carry. Never
hand-roll the masking.

Close codes: `1000` after `Bye`, `1002` protocol violation, `1003` a TEXT frame, `1009` over the
cap, `1011` internal. The `4000`–`4999` range is unused — a close code reaches no UI, `Bye` does.

**validate in Stage 0:** that OkHttp's `wss` upgrade against a Ktor CIO TLS connector does not
negotiate `h2` by ALPN (pin ALPN to `http/1.1` on 47800 if it does); that neither library's own
frame ceiling or fragmentation boundary is below 256 KiB; that TLS 1.3 is selectable via
`ConnectionSpec.Builder(...).tlsVersions(TLS_1_3)` on API 29.

### 1.2 The dialing rule (R6) and duplicate dials

Only the peer with the **lexicographically lower `deviceId`** dials, and only it retries. Compare
the 26-character lowercase Crockford string. Because that alphabet is ASCII-ascending at fixed
width, string comparison and raw 16-byte comparison agree on every pair — pick one and cover it
with a property test.

A listener needs four behaviours once it has parsed an inbound `Hello`:

| Case | Action |
| --- | --- |
| peer `deviceId` **higher** than ours | R6 violation — that peer should be listening. `Bye(INTERNAL, "r6_violation")`, close, keep our own outbound link. It retries at the capped backoff: a bounded, logged cost. Never accept, or the pair grows a second socket. |
| peer `deviceId` **lower**, no existing link | accept |
| existing `Ready` link from that authenticated `deviceId` | duplicate dial: `Bye(OK, "duplicate")` on the **new** socket, keep the incumbent. A working socket carries in-flight state (a scheduled `RoomCommand`, an open page stream); if it is really dead, its `PEER_TIMEOUT_MS` watchdog reaps it and the next dial succeeds. |
| already `MAX_PEERS` sockets | `Bye(BUSY)`, close, no history |

The rule is per pair, so `n` trusted phones hold `n(n-1)/2` sockets and each phone holds at most
`n-1`.

---

## 2. Connection lifecycle

One state machine per peer, driven only by that peer's `LinkActor` (01 §4). Every state has a
timer; there is no state without one.

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Dialing: lower deviceId, peer reachable
    Idle --> TlsHandshake: listener accepts
    Dialing --> TlsHandshake: TCP established
    Dialing --> Closed: refused or connect timeout
    TlsHandshake --> HelloSent: TLS 1.3 + upgrade done, Hello/HelloAck written
    TlsHandshake --> Closed: handshake timeout
    HelloSent --> Ready: peer frame verified
    HelloSent --> Closed: timeout, verify failure, no overlap
    Ready --> Draining: Bye sent or received, peer timeout, network lost
    Draining --> Closed: close frame, or drain deadline
    Closed --> Idle: reconnect scheduled with backoff
    Closed --> [*]: retired (revoked, untrusted, app stopping)
```

| State | Who | Timer | On expiry |
| --- | --- | --- | --- |
| `Idle` | both; the dialer waits here between attempts | `RECONNECT_BACKOFF_MS` 500→8000 cap | redial while the peer is in NSD; never give up on a discoverable peer |
| `Dialing` | dialer only | `CONNECT_TIMEOUT_MS` 5000 | abort → `Closed` |
| `TlsHandshake` | both: TLS handshake, certificate capture, HTTP upgrade | `CONNECT_TIMEOUT_MS` 5000, a second timer | abort → `Closed` |
| `HelloSent` | dialer: `Hello` written, awaiting `HelloAck`. Listener: transient — it verifies in `Hello`, answers, and is `Ready` in the same turn | `HANDSHAKE_TIMEOUT_MS` 5000 | best-effort `Bye(INTERNAL,"hello_timeout")` → `Closed` |
| `Ready` | both; `Ping` every `HEARTBEAT_INTERVAL_MS` 1000 | `PEER_TIMEOUT_MS` 5000 with no inbound frame | `CONTROL_LOST` to domain → `Draining` → `Closed` |
| `Draining` | both; no new sends, flush, `Bye` if we initiated | one `HEARTBEAT_INTERVAL_MS` 1000 | abort socket → `Closed` |
| `Closed` | terminal for this socket; the actor survives to schedule the next attempt | — | — |

Transport failures and where they land:

| Failure | Result | Retried |
| --- | --- | --- |
| TCP refused / unreachable / `CONNECT_TIMEOUT_MS` | `Closed`, backoff | yes, ladder |
| TLS failure or no TLS 1.3 | `Closed`, backoff, log | yes (stale session, mid-flight cert rotation are transient) |
| captured leaf SPKI ≠ `Hello.tls_spki_sha256`, or ≠ the pinned value | `Closed`, `PeerLink.Untrusted` | **no** — a changed key is a new device (R3) |
| `identity_sig` does not verify | `Closed`, `NOT_TRUSTED`, log `INTERNAL` | no; next scheduled reconnect only |
| no `[proto_min, proto_max]` overlap | `Bye(VERSION_UNSUPPORTED)` → `Closed` | no |
| first non-`Hello` frame, TEXT frame, oversize frame | `Bye(INTERNAL)` best-effort, close `1002`/`1003`/`1009` | at the next reconnect |
| `PEER_TIMEOUT_MS` | `Closed`, `CONTROL_LOST` if we were `Ready` | yes, ladder |
| network interface gone | all links `Closed`, `NETWORK_LOST`, backoff reset | when it returns |
| `Bye` carrying `NETWORK_LOST`, `CONTROL_LOST` or `INTERNAL` | `Closed`, backoff | yes |
| `Bye` carrying `NOT_TRUSTED`, `PAIRING_REJECTED` or `VERSION_UNSUPPORTED` | `Closed`, link retired | no |

`Ready → Degraded` is a `PeerLink` judgement in `core:domain`, not a transport state: the
transport reports queue depth and missed heartbeat samples; the sharing panel decides.

---

## 3. Framing and codegen

### 3.1 The file

One file, `core/proto/src/main/proto/cinemesh.proto`, reproduced complete in
[Appendix A](#appendix-a--cinemeshproto): proto3, `package cinemesh.v1`, `LITE_RUNTIME`. Body
arms take tags 10–99 in families of ten (R1); body fields start at 1 and are never reused (R2),
1–15 for the always-present small fields (R3). `Envelope.body` is a `oneof`, so the wire names
the arm itself with no discriminator and no way to carry two arms at once — that is the whole
reason for the `oneof`.

### 3.2 Gradle sketch

`core:proto` is a **plain JVM Kotlin module**, not an Android one, so the generated types are
testable in `core:transport`'s JVM tests with no Robolectric.

```kotlin
// core/proto/build.gradle.kts — pin one protobuf version for the whole build and check it
// against Media3's transitive protobuf before release.
plugins { kotlin("jvm"); id("com.google.protobuf") }
dependencies { api("com.google.protobuf:protobuf-kotlin-lite:<pinned>") } // brings javalite
protobuf {
    protoc { artifact = "com.google.protobuf:protoc:<pinned>" }
    generateProtoTasks { all().forEach { t ->
        t.builtins { create("java") { option("lite") } }
        t.plugins  { create("kotlin") { option("lite") } }
    } }
}
```

Generated sources land in `build/generated/source/proto/main/{java,kotlin}/` and are never
checked in. The Kotlin DSL with lite options gives builders, `oneof` case enums and `getXValue()`
accessors — the last is required by §4 item 6, so do not fall back to plain `java`.

### 3.3 Where the types live, and what `core:proto` may not contain

| Rule | Why |
| --- | --- |
| package `com.cinemesh.core.proto.wire`, `java_multiple_files = true` | one class per message, no 4000-line outer class |
| `optimize_for = LITE_RUNTIME` + the `lite` options | no descriptors, no reflection, smaller APK, faster parse |
| only `core:transport`, `core:room`, `core:player`, `:app`, `:service:sharing` may depend on it (01 §2) | two entry points for the wire format; `feature:*` can never see a byte |
| **no decisions** | no validation, no state, no I/O, no logging, no coroutines, no `android.*`. `Wire.kt` mapping functions are pure and total: `Envelope` → domain type and back. Every check in §8 lives in `core:transport`, enforced by a convention-plugin grep for `suspend`, `Logger`, `java.io`, `android.` |
| `MAX_CONTROL_FRAME_BYTES` = 262144 | the contract fixes no frame cap; `CATALOG_PAGE_SIZE` ("stays under a 256 KiB frame") fixes the operative ceiling. Do not raise it for posters — `POSTER_WIDTH_PX` 480 fits |

`Envelope.protocol` guards the wrapper (always 1, rejected before the body is read) and is not
the same number as `Hello.proto_min/proto_max`, which negotiates the body catalog. Both are
checked; §4.

---

## 4. Versioning and compatibility

| Number | Where | Meaning |
| --- | --- | --- |
| `Envelope.protocol` | every frame | envelope layout, always 1 in v1 |
| `Hello.proto_min` / `proto_max` | first frame | body-catalog range this build speaks |
| `HelloAck.proto` | second frame | the single version the listener selected |

1. **Overlap decides acceptance.** `lo = max(our.min, theirs.min)`, `hi = min(our.max,
   theirs.max)`. If `lo > hi` there is no overlap: the listener answers `Bye(VERSION_UNSUPPORTED)`
   and closes; the dialer treats it as final, does not retry, and shows
   `APP_VERSION_MISMATCH / UPDATE_APP`.
2. **The listener chooses, the dialer verifies.** The listener holds both ranges and answers
   `HelloAck(proto = hi)`. The dialer checks `hi` lies inside its own range and inside what it
   advertised; anything else closes with `INTERNAL`. `HelloAck` carries one number because a
   chosen version is not a range.
3. **The chosen version gates behaviour, not parsing.** It is exposed on the link; an arm added
   in version 2 is only sent when `link.protocol >= 2`. Parsing is always the newest schema we
   were built with.
4. **Unknown oneof arm.** Protobuf-lite leaves the field unset, so `bodyCase == BODY_NOT_SET`.
   Drop the message, log once per `(peer, tag)` at DEBUG, keep the socket (R7). Never close, and
   never call it `INTERNAL` — a version-2 peer on a version-1 link is *expected* to send arms we
   do not know.
5. **An empty envelope** is also `BODY_NOT_SET` and is dropped the same way; the two are
   indistinguishable on the wire.
6. **Unknown enum value.** Proto3 enums are open: an unrecognised number is preserved in the
   field and surfaced by `getXValue()`, not dumped into unknown fields. Because R4 says an
   unknown value means `UNSPECIFIED`, mapping switches on the **value**, never on the Kotlin
   `when (enumConstant)` form — an anonymous `else` would turn a future `MemberState` into a
   crash. One test per enum feeds an out-of-range number and asserts the domain default.
7. **Adding** an arm or a field is always safe; adding an arm a peer *must* act on is a
   `proto_min` bump.
8. **Removing** a message or field takes two releases: mark it `[deprecated = true]` and keep
   sending; then, once every supported build has `proto_min` above the version that introduced
   it, delete it and `reserved` **both** its number and its name in the same commit. A half
   removal — number without name — is a bug.
9. `proto_min` advances only when a build genuinely cannot understand an older peer. It is a
   release decision, not a refactor: it is a mesh-wide break.

---

## 5. The catalog in use

### 5.1 Session establishment, byte for byte

The dialer is the lower `deviceId` (§1.2); `initiator` is always the dialer, `responder` always
the listener, in both messages. The signed transcript for `Hello` **and** `HelloAck` is these
124 bytes, concatenated with no separators and no length prefixes — every field is fixed width,
so the concatenation is unambiguous:

| Offset | Length | Content |
| --- | --- | --- |
| 0 | 8 | ASCII `CM-HELLO` (`43 4D 2D 48 45 4C 4C 4F`) |
| 8 | 26 | `initiator` `deviceId`, lowercase Crockford, ASCII |
| 34 | 26 | `responder` `deviceId`, same encoding |
| 60 | 32 | `initiator` `tls_spki_sha256`, raw bytes as carried in the message |
| 92 | 32 | `responder` `tls_spki_sha256`, raw |
| 124 | — | total |

ECDSA P-256 with SHA-256 over those bytes, DER-encoded, via
`Signature.getInstance("SHA256withECDSA")` and the Keystore identity key.
`Hello.identity_sig` is the dialer's, `HelloAck.identity_sig` the listener's, and both sign the
**same** 124 bytes. The contract's "same transcript with the roles swapped" is read here as the
*signer* role swapping, not the field order: a per-side ordering would need two transcripts and
double the chance of an implementation that verifies itself and nothing else.

1. Dialer: TCP connect, TLS 1.3 handshake. The trust manager accepts any certificate but
   captures `SHA-256(SubjectPublicKeyInfo)` of the leaf **per socket**, never in a static.
2. Dialer sends `Hello(device_id, tls_spki_sha256, display_name, proto_min, proto_max, caps,
   identity_sig)`.
3. Listener reads `Envelope.protocol`, then `Hello`; requires `lower(its id, peer id)`.
4. Listener looks up `device_id` in the trust set. Absent → `Bye(NOT_TRUSTED)`, close. That is
   the only refusal reason for an unknown device; pairing (03) is how one is admitted.
5. Listener checks `device_id == trunc16(SHA-256(identity_pub))` against its own `PeerInfo`
   record. Mismatch → `Bye(NOT_TRUSTED)`, log `INTERNAL`, cache nothing.
6. Listener verifies `identity_sig` over the 124 bytes, placing its own id and captured SPKI in
   the responder slots. Failure → close, no retry.
7. Listener checks `Hello.tls_spki_sha256` equals **both** the SPKI captured from this socket's
   certificate and the pin in its trust record. All three must agree; two out of three is the
   attack.
8. Listener checks the ranges (§4), sends `HelloAck`.
9. Dialer runs steps 3–8 against `HelloAck` using its own captured SPKI. On success both sides
   are `Ready` in the same tick.

The certificate is therefore never the anchor: it is delivered *inside* a signature over an
identity key, so re-issuing a certificate is free and a changed identity key is a new device.

On `Ready`, in order: `PeerList`, `PermissionSnapshot` if this side owns grants, then
`CatalogRequest(since_version = cached, page_size = CATALOG_PAGE_SIZE)`. The pairing transcript
(`CM-JOIN`) is 03's subject and follows the same concatenation rules, with the caveat in §11.

### 5.2 Library paging and deltas

| Message | Transport duty |
| --- | --- |
| `CatalogRequest` | correlated; clamp `page_size` to `CATALOG_PAGE_SIZE` 500 |
| `CatalogPage` | stage, do not apply; one page stream per peer at a time |
| `CatalogDelta` | apply atomically, version-gated |
| `Availability` | droppable, conflated, at most one send per 5 s |
| `PosterRequest` / `PosterReply` | correlated and retried (§6); bytes never logged |

One page stream per peer, enforced locally: while a `CatalogPage(more = true)` is outstanding, a
second `CatalogRequest` to that peer raises instead of being sent. The receiver stages pages and
commits only on `more = false`, taking `catalog_version` from the final page; a `CatalogDelta`
with a higher version arriving mid-stream cancels the stream, discards the staging and re-requests
from the committed `since_version`. One branch, and every interleaving question disappears.
`CATALOG_FULL_RESYNC_MS` 900000 forces a full reconcile regardless, so a missed delta papers over
within 15 minutes. An owner that cannot fit a poster inside the frame cap re-encodes smaller and,
failing that, answers `PosterReply(jpeg = null, reason = MEDIA_UNAVAILABLE)`.

### 5.3 Permission versioning

`grants_version` is monotonic per owner, shared by `ShareGrant`, `ShareRevoke` and
`PermissionSnapshot`, and **persisted** so a process restart never re-uses a number.

| Event | Sender | Receiver |
| --- | --- | --- |
| title becomes visible | `ShareGrant(v+1)` | apply iff `v+1 > cached` |
| title or device loses access | `ShareRevoke(v+1)` | apply iff `v+1 > cached` |
| first grants message after `Ready` | `PermissionSnapshot(v)` | apply iff `v >= cached`, replacing the whole per-owner table |
| `v <= cached` on a delta | — | ignore, DEBUG log, no reply |
| `v < cached` on a snapshot | — | ignore the message; a stale snapshot is not authoritative |

The snapshot goes first on a reconnect precisely so a `ShareRevoke` lost with the old socket
cannot leave a grant forever. Neither ordering nor versioning is a permission *decision*: the
transport applies versions, hands the table to `core:domain`, and `core:mediaserver` re-checks it
on every request (R2). A stale table can make the grid briefly wrong; it cannot leak bytes.

### 5.4 Rooms

Ten room messages (`RoomInvite` `RoomJoin` `RoomState` `RoomCommand` `RoomReady`
`RoomMemberState` `RoomLeave` `RoomClaim` `RoomClaimAck` `SourceApprovalRequest`) are routed by
tag into `core:room` and are otherwise opaque. **The state machine, `term`/`command_seq`
ordering, the buffer gate and the election are [`05-room-sync.md`](05-room-sync.md).** Transport
contributes four things only: total order per peer, `msg_id` dedupe, structural sanity (`term`,
`seq`, finite `rate`, `issued_by == link identity`), and correlation for the two real
request/response pairs (`RoomClaim`→`RoomClaimAck`, `RoomInvite`→`RoomJoin`).
`SourceApprovalRequest` is one tag used both ways: the request carries `approved = false` and no
`reply_to`, the answer sets `reply_to` and the owner's verdict.

### 5.5 Streams

Six stream messages are relayed between `core:player`/`core:mediaserver` and the peer.
**Token issuance, TTL, renewal, the per-request permission re-check and the HTTP contract are
[`04-media-streaming.md`](04-media-streaming.md).** Transport duties: correlation of
`StreamOpen`/`StreamTokenRenew` to `StreamOpened`, reply caching so a retry cannot mint a second
token (§6.3), `StreamStats` droppable, `StreamKick` reliable-once, and `stream_token` treated as
an opaque string — never parsed, never logged in full, never length-checked.

### 5.6 Notices

`Notice` is the only message whose purpose is a sentence plus a next step (R8). Sent once, never
retried, never dropped by backpressure, deduped at the UI on `(notice, detail)` for one minute.
It never replaces the `ReasonCode` of the message that failed; it accompanies one (§9).

---

## 6. Reliability

### 6.1 Correlation

`msg_id` is a UUIDv4, lowercase, hyphenated, 36 characters, unique per sender. `reply_to` is the
`msg_id` being answered; a reply that matches no request we sent is dropped, not trusted.

| Request | Reply | Correlation |
| --- | --- | --- |
| `Hello` | `HelloAck` | `reply_to` |
| `JoinHello` → `JoinChallenge` → `JoinProof` → `JoinDecision` | chain | `reply_to` (03) |
| `CatalogRequest` | every `CatalogPage` of the stream | `reply_to` on each page |
| `PosterRequest` | `PosterReply` | `reply_to` |
| `Ping` | `Pong` | `reply_to`, **and** `t1_ns` echoed — the field is authoritative, so a lost `reply_to` still syncs clocks |
| `StreamOpen`, `StreamTokenRenew` | `StreamOpened` | `reply_to` |
| `RoomClaim` | `RoomClaimAck` | `reply_to` |
| `RoomInvite` | `RoomJoin` | `reply_to` |
| `SourceApprovalRequest` (request) | `SourceApprovalRequest` (answer) | `reply_to` + same `media_id` |

### 6.2 Retry policy

| Class | Messages | Retried | Deadline |
| --- | --- | --- | --- |
| **Session** | `Hello`, `HelloAck` | not within a socket; a failed exchange closes it and the dialer re-dials | `HANDSHAKE_TIMEOUT_MS` 5000 per attempt, ladder caps at 8000 |
| **Request/response** | `CatalogRequest`, `PosterRequest`, `StreamOpen`, `StreamTokenRenew`, `RoomClaim`, `SourceApprovalRequest` | yes, **same `msg_id`** every transmission | 3 transmissions at +0/500/1500 ms, 2000 ms reply window each; caller times out at 3500 ms and treats the link as suspect |
| **Reliable-once** | `Bye`, `PeerList`, `TrustGranted`, `TrustRevoked`, `Notice`, `JoinProof`, `JoinDecision`, `PermissionSnapshot`, `ShareGrant`, `ShareRevoke`, `CatalogPage`, `CatalogDelta`, `RoomInvite`, `RoomJoin`, `RoomState`, `RoomCommand`, `RoomReady`, `RoomLeave`, `RoomClaimAck`, `StreamOpened`, `StreamClosed`, `StreamKick` | no | — |
| **Droppable** | `Telemetry`, `Availability`, `StreamStats`, `RoomMemberState`, `Ping`, `Pong` | no; the next tick supersedes it | — |

Reliable-once is not unreliable: these ride a TLS stream that delivers or dies, and each family
has its own repair — `RoomState` every `TIMELINE_BROADCAST_MS`, `CatalogDelta` plus the periodic
full resync, `PermissionSnapshot` on every reconnect, `PeerList` on every `Hello`. Retrying them
at the transport would duplicate state changes for no gain.

**These timings (`REPLY_TIMEOUT_MS` 2000, three transmissions on the `RECONNECT_BACKOFF_MS`
prefix) are this document's policy, not contract constants — §11.**

### 6.3 Idempotency and the duplicate window

| Family | Idempotent by | Note |
| --- | --- | --- |
| Session | `msg_id`; a second `Hello` on a `Ready` link is a violation | reconnection re-runs the exchange |
| Trust | `device_id` set semantics | last writer wins |
| Library | `catalog_version` (delta), `more = false` (page commit) | a duplicate delta is a no-op |
| Posters, notices | `media_id`; `(notice, detail)` | |
| Permissions | `grants_version` | |
| Rooms | `(term, command_seq)`; `(room_id, device_id)` for joins, host returns the same `joined_seq` | a duplicate `RoomJoin` must not re-assign succession |
| Streams | `msg_id` with a **cached reply** | the one family where a naive retry has a real side effect: the owner caches the `StreamOpened` it produced per `msg_id` and replays it instead of minting a second token. 32 entries per peer, expiring with `STREAM_TOKEN_TTL_MS` |

Duplicate suppression is a per-peer LRU of the last 256 received `msg_id`s pruned at 60 s,
checked for **every** message before dispatch. Duplicates are dropped with a counter; the reply
cache makes the drop invisible to the caller.

---

## 7. Backpressure

Each peer owns a `Channel<Envelope>` of capacity 64 and exactly one writer coroutine, so frames
are never interleaved and send order equals enqueue order. `send` is bounded: a wedged peer must
never stall another peer or the room.

| Order | Class | Messages | When full |
| --- | --- | --- | --- |
| 1 | conflated, never queued | `Telemetry`, `Availability`, `StreamStats` | one pending slot per class; a new value replaces it, so the queue never holds two |
| 2 | droppable | `Pong`, `Ping`, `RoomMemberState` | drop oldest, increment `dropped` |
| 3 | degradable | `Notice` | drop only if the queue is full of class 4–5; log the loss |
| 4 | never dropped, no reply | room / trust / permission / stream state, `CatalogPage`, `CatalogDelta`, `RoomCommand` | `send` suspends; the caller is already a coroutine |
| 5 | never dropped, reply expected | anything with `reply_to` set, `Hello`, `HelloAck`, `JoinProof`, `Bye` | `send` suspends, never dropped |

Never-dropped is absolute: `RoomCommand`, `JoinProof`, `Bye`, `Hello`/`HelloAck` and anything
carrying `reply_to` are lost only by losing the socket — a `CONTROL_LOST` with a reconnect behind
it, not a silent gap. A writer that cannot complete a socket write for `PEER_TIMEOUT_MS` 5000
aborts the socket (`Ready → Draining → Closed`); a queue full of never-dropped messages is a
symptom of that, not a state to manage.

---

## 8. Validation on receipt

Cheapest first; all of it in `core:transport`, none of it in `core:proto`.

| # | Check | On failure |
| --- | --- | --- |
| 1 | frame is BINARY | close `1003` |
| 2 | length ≤ `MAX_CONTROL_FRAME_BYTES` 262144 (also on send) | close `1009` |
| 3 | payload parses as `Envelope` | close `1002` |
| 4 | `Envelope.protocol == 1` | `Bye(VERSION_UNSUPPORTED)`, close |
| 5 | `msg_id` is 36 chars, UUIDv4 shape, not in the dedupe window | drop; malformed closes `1002` |
| 6 | arm allowed in this state (§8.1) | `Bye(INTERNAL)`, close |
| 7 | `Hello` only: R6 direction, trust membership, `device_id == trunc16(SHA-256(identity_pub))`, transcript signature, SPKI equality across message/certificate/pin, proto overlap | §5.1, §2 |
| 8 | `reply_to`, if set, matches an outstanding request of ours (exempt: `Pong`, correlated by `t1_ns`, and `Bye`) | drop, DEBUG log |
| 9 | body identity fields equal the link's authenticated peer: `RoomJoin.device_id`, `RoomCommand.issued_by`, `RoomClaim.claimant`, `RoomReady.device_id`, `RoomLeave.device_id`, `SourceApprovalRequest.requester` | drop, WARN — never "repair" by trusting the field |
| 10 | sanity: `term >= 1`, `command_seq >= 1`, `joined_seq >= 1`, `rate` finite and within ±4×, positions within the media duration, `entries` ≤ 500, `battery_pct` ≤ 100 or 255 | clamp when clamping is safe, else drop |
| 11 | strings reaching a log or the database are truncated (`detail` 512 B, `display_name` 64 B) | truncate |

**What the transport must not decide:** whether a peer may see a title, whether a room action is
allowed by the control policy, whether a `mediaId` exists locally, who should host, or what the
drift correction is. Those belong to `core:domain`, `core:room` and `core:mediaserver`, answered
against the same tables at request time (R2). The transport also never synthesises a
`ReasonCode`: it forwards the one received, and for a socket failure that produced no message it
reports the local condition (`NETWORK_LOST`, `CONTROL_LOST`) that §9 maps.

### 8.1 Arms allowed per state

| State | Accepted |
| --- | --- |
| `TlsHandshake` | `Hello`, `JoinHello`, `Bye` |
| `HelloSent` (dialer) | `HelloAck`, `Bye` |
| `HelloSent` (listener, transient) | `Hello`, `JoinHello`, `Bye` |
| `Ready` | everything except `Hello`, `HelloAck`, `JoinHello`, `JoinChallenge`, `JoinProof` |
| `Draining` | `Bye` only; the rest is dropped and counted |

`JoinChallenge`, `JoinProof`, `JoinDecision`, `PeerList`, `TrustGranted` are valid in `Ready` on a
pairing session; 03 owns that sub-machine.

---

## 9. Failure and error mapping

Every user-visible failure carries all three codes (R8). Rows marked *silent* are never shown.

| Condition | Detected by | `ReasonCode` | `NoticeCode` | `ActionHint` |
| --- | --- | --- | --- | --- |
| peer not in trust set | listener, `Hello` | `NOT_TRUSTED` | `NONE` (Devices shows `PeerLink.Untrusted`) | `NONE` |
| identity key changed / pin mismatch | either, `Hello` | `NOT_TRUSTED` | `NONE` | `OPEN_DEVICES` |
| no proto overlap | listener | `VERSION_UNSUPPORTED` | `APP_VERSION_MISMATCH` | `UPDATE_APP` |
| title not granted to this device | owner, `StreamOpen` | `NOT_PERMITTED` | `ACCESS_REMOVED` | `CHOOSE_ANOTHER_SOURCE` |
| grant removed mid-stream | owner, per-request re-check | `PERMISSION_REVOKED` | `ACCESS_REMOVED` | `CHOOSE_ANOTHER_SOURCE` |
| token expired | viewer, HTTP `401` / `X-CM-Reason` | `TOKEN_EXPIRED` | `NONE` (renew silently once) | `RETRY` |
| stream or peer limit reached | owner | `BUSY` | `STREAM_LIMIT` | `CHOOSE_ANOTHER_SOURCE` |
| owner below `LOW_BATTERY_STOP_PCT` | owner | `LOW_BATTERY` | `BATTERY_STOP` | `CHOOSE_ANOTHER_SOURCE` |
| file missing / SAF grant withdrawn | owner | `MEDIA_UNAVAILABLE` | `SOURCE_LEFT` | `CHOOSE_ANOTHER_SOURCE` |
| owner unreachable | viewer | `SOURCE_OFFLINE` | `SOURCE_LEFT` | `CHOOSE_ANOTHER_SOURCE` |
| room gone, host left permanently | host or member | `ROOM_NOT_FOUND` | `HOST_LEFT` | `OPEN_DEVICES` |
| command below current term | `core:room` (R5) | `STALE_TERM` | `NONE` *silent* | `NONE` |
| command already applied | `core:room` (R5) | `STALE_SEQ` | `NONE` *silent* | `NONE` |
| socket silent for `PEER_TIMEOUT_MS` | transport | `CONTROL_LOST` | `NONE` while retrying, `NETWORK_LOST` once the ladder is spent | `RETRY`, then `OPEN_DEVICES` |
| network interface gone | discovery / transport | `NETWORK_LOST` | `NETWORK_LOST` | `OPEN_DEVICES` |
| peers discoverable, never connectable | discovery | `NETWORK_LOST` | `ROUTER_ISOLATION` | `OPEN_SETTINGS` |
| `ACCESS_LOCAL_NETWORK` denied (target 37+) | listener start | `NOT_PERMITTED` | `PERMISSION_NEEDED_LOCAL_NETWORK` | `OPEN_SETTINGS` |
| too many pairing attempts | listener, `JoinHello` | `RATE_LIMITED` | `NONE` | `RETRY` |
| ticket or join secret expired | listener, `JoinHello` | `PAIRING_EXPIRED` | `NONE` | `OPEN_DEVICES` |
| user declined the join | listener | `PAIRING_REJECTED` | `NONE` | `NONE` |
| codec unsupported on this viewer | viewer, player | `UNSUPPORTED_CODEC` | `NONE` | `CHOOSE_ANOTHER_SOURCE` |
| bug, `msg_id` in the log | any | `INTERNAL` | `NONE` | `RETRY` |
| R6 violation or duplicate dial | listener | `INTERNAL` (detail names it) | `NONE` *silent* | `NONE` |

Two compromises are recorded in §11: `INTERNAL` is doing duty as a generic protocol violation,
and `NoticeCode` has no entry for a changed device identity.

---

## 10. Observability

One line per frame per direction through a single `ControlLog` helper — not scattered `Log.d`,
because these fields are what makes a bug report actionable.

| Field | Content |
| --- | --- |
| `msg_id` | first 8 characters; `-` when the frame failed to parse |
| `peer` | first 8 characters of the authenticated `deviceId`; `-` before `Hello` verifies |
| `arm` | the oneof case name, `BODY_NOT_SET` for an unknown arm |
| `bytes` | payload length as measured on the wire |
| `dir`, `link` | `tx`/`rx`, and the §2 state |
| `seq`, `term`, `grants_version` | only when the arm carries one, for ordering disputes |
| `lat_ms` | `now - sent_mono_ns` for our own send path only. An inbound `sent_mono_ns` is on the *peer's* clock: use it for same-peer deltas (queueing, retransmit detection), never as a latency estimate |

Counted per arm and per peer and surfaced in the debug panel: frames sent and dropped, queue
depth, retransmissions, duplicate `msg_id`s suppressed, reply timeouts, handshake attempts per
hour. `display_name` is never logged, `detail` is truncated to 512 bytes, and a `stream_token`
appears as its first 6 characters and nothing else.

**Faking a peer.** Three seams, in increasing cost: (1) a `ControlLink` fake — two `Channel`
ends, `Flow`-shaped `incoming`, injected clock — drives `core:room` with no socket and no
protobuf (01 §4); (2) an in-memory `FakePeer` with a fault policy (latency, drop, reorder,
duplicate, unknown arm, unknown enum, oversize frame) tests dedupe, retry, backpressure order and
the §8 table; (3) a Ktor CIO server or OkHttp client against a self-signed certificate minted
into a test Keystore, with a seeded `MsgIdSource`, tests the transcript, frame limits, close
codes and pin capture. `ScriptedPeer` replays a length-delimited `frames.bin` recorded locally
(never uploaded) and diffs the reply stream — the regression test that catches an accidental tag
renumbering. Assert wire shapes against generated types, never against hand-written byte literals.

---

## 11. Contract deltas — reconciled

Every item below was accepted into [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md);
none is a local convention any more. The numbering is kept so that references elsewhere in this
document and in Appendix A still point at the same item.

1. **WebSocket path.** Resolved: `CONTROL_PATH = /v1/control` is normative (contract §2, §7).
2. **Frame cap.** Resolved: `MAX_CONTROL_FRAME_BYTES = 262144`, with the rule that a larger declared
   frame closes the connection before allocation (contract §7).
3. **Four undefined types.** Resolved: `DevicePermissions`, `MediaAvailability`, `SubtitleInfo` and
   `TrackInfo` are defined in contract §4.8. Appendix A below now emits them instead of reserving
   their tags.
4. **Retry and dedupe timings.** Resolved: `REPLY_TIMEOUT_MS` 2000, `REPLY_RETRY_OFFSETS_MS`
   0/500/1500, `DEDUPE_WINDOW_MS` 60000, `DEDUPE_MAX_IDS` 256 (contract §7).
5. **`HelloAck` roles.** Resolved: contract §10.1 states that both peers sign identical bytes, the
   dialer filling the initiator role. §5.1's reading is the normative one.
6. **`CM-JOIN` encoding.** Resolved: contract §10.1 fixes the transcript with one `uint8` length
   prefix per variable-length field and a `u8` mode byte, so DER key widths are not load-bearing.
7. **No code for a protocol violation.** Resolved: `ReasonCode` 21 `PROTOCOL_ERROR`, kept separate
   from `INTERNAL` so a log can tell a bad peer from our own bug.
8. **No notice for a changed identity.** Resolved: `NoticeCode` 12 `IDENTITY_CHANGED` with
   `ActionHint.OPEN_DEVICES`.
9. **Enum value names collide in one package.** Resolved: contract §10.6 makes the numbers
   normative and the generated prefixes a local choice; this file's prefixes are correct.

---

## Appendix A — `cinemesh.proto`

`core/proto/src/main/proto/cinemesh.proto`. Complete for every message, field and tag in
contract §4; enum values prefixed per §11.9. `PeerInfo` 6, `Availability` 1 and `CatalogEntry`
11–12 carry the definitions from contract §4.8. Nothing in this file is reserved for a type
that does not exist.

```proto
syntax = "proto3";

package cinemesh.v1;

option java_package        = "com.cinemesh.core.proto.wire";
option java_outer_classname = "CineMeshWire";
option java_multiple_files  = true;
option optimize_for         = LITE_RUNTIME;

// Body arms take tags 10..99 in families of ten (R1); a retired arm's number and name are
// reserved forever (R1/R2). Free: 16-19, 27-29, 36-39, 43-49, 66-69, 71-99.
message Envelope {
  uint32 protocol     = 1; // = 1 (PROTOCOL_VERSION)
  string msg_id       = 2; // UUIDv4, lowercase, hyphenated, unique per sender
  string reply_to     = 3; // msg_id being answered; empty if unsolicited
  sint64 sent_mono_ns = 4; // sender's SystemClock.elapsedRealtimeNanos()
  oneof body {
    Hello         hello            = 10; // 4.1 session lifecycle
    HelloAck      hello_ack        = 11;
    Bye           bye              = 12;
    Ping          ping             = 13;
    Pong          pong             = 14;
    Telemetry     telemetry        = 15;
    JoinHello     join_hello        = 20; // 4.2 pairing and trust
    JoinChallenge join_challenge    = 21;
    JoinProof     join_proof        = 22;
    JoinDecision  join_decision     = 23;
    TrustGranted  trust_granted     = 24;
    TrustRevoked  trust_revoked     = 25;
    PeerList      peer_list         = 26;
    CatalogRequest catalog_request  = 30; // 4.3 library
    CatalogPage    catalog_page     = 31;
    CatalogDelta   catalog_delta    = 32;
    Availability   availability     = 33;
    PosterRequest  poster_request   = 34;
    PosterReply    poster_reply     = 35;
    ShareGrant         share_grant         = 40; // 4.4 permissions
    ShareRevoke        share_revoke        = 41;
    PermissionSnapshot permission_snapshot = 42;
    RoomInvite            room_invite             = 50; // 4.5 rooms
    RoomJoin              room_join               = 51;
    RoomState             room_state              = 52;
    RoomCommand           room_command            = 53;
    RoomReady             room_ready              = 54;
    RoomMemberState       room_member_state       = 55;
    RoomLeave             room_leave              = 56;
    RoomClaim             room_claim              = 57;
    RoomClaimAck          room_claim_ack          = 58;
    SourceApprovalRequest source_approval_request = 59;
    StreamOpen       stream_open        = 60; // 4.6 streams
    StreamOpened     stream_opened      = 61;
    StreamClosed     stream_closed      = 62;
    StreamTokenRenew stream_token_renew = 63;
    StreamKick       stream_kick        = 64;
    StreamStats      stream_stats       = 65;
    Notice           notice             = 70; // 4.7 notices
  }
}

message Capabilities {
  bool serve_media       = 1; // willing to run the media server
  bool host_room         = 2; // willing to coordinate a room
  bool external_player   = 3; // has an external player activity installed
  repeated string codecs = 4; // advisory only, e.g. "video/hevc"
  uint32 max_streams     = 5; // current upload ceiling
  uint32 battery_pct     = 6; // 0..100, or 255 when unknown
}
message Hello {
  string device_id       = 1;
  bytes  tls_spki_sha256 = 2;
  string display_name    = 3;
  uint32 proto_min       = 4;
  uint32 proto_max       = 5;
  Capabilities caps      = 6;
  bytes  identity_sig    = 7; // over "CM-HELLO" | initiator | responder | spki | spki
}
message HelloAck {
  uint32 proto           = 1;
  string device_id       = 2;
  bytes  tls_spki_sha256 = 3;
  string display_name    = 4;
  Capabilities caps      = 5;
  bytes  identity_sig    = 6; // same 124 bytes as Hello
}
message Bye {
  ReasonCode reason = 1;
  string detail     = 2;
}
message Ping { int64 t1_ns = 1; } // initiator's local monotonic send time
message Pong {
  int64 t1_ns = 1; // echoed from Ping
  int64 t2_ns = 2; // responder's local monotonic receive time
  int64 t3_ns = 3; // responder's local monotonic send time
}
message Telemetry {
  uint32 battery_pct    = 1;
  bool   charging       = 2;
  uint32 active_streams = 3;
  uint32 upload_kbps    = 4;
  bool   serving        = 5;
  ThermalState thermal  = 6;
}
message JoinHello {
  string join_secret_id  = 1;
  string device_id       = 2;
  bytes  identity_pub    = 3;
  bytes  tls_spki_sha256 = 4;
  string display_name    = 5;
  uint32 proto_min       = 6;
  uint32 proto_max       = 7;
}
message JoinChallenge {
  bytes  nonce                = 1; // 32 random bytes
  bytes  host_identity_pub    = 2;
  bytes  host_tls_spki_sha256 = 3;
  string host_device_id       = 4;
  string group_id             = 5;
}
message JoinProof {
  bytes sig = 1; // over "CM-JOIN" | join_secret | nonce | joiner_pub | host_pub
}
message JoinDecision {
  bool       approved = 1;
  string     sas      = 2; // 6 digits (SAS_DIGITS); never sufficient alone
  ReasonCode reason   = 3;
  PeerInfo   peer     = 4;
}
message TrustGranted { PeerInfo peer = 1; }
message TrustRevoked {
  string     device_id = 1;
  ReasonCode reason    = 2;
}
message PeerList { repeated PeerInfo peers = 1; }
message PeerInfo {
  string device_id        = 1;
  string display_name     = 2;
  bytes  identity_pub     = 3;
  bytes  tls_spki_sha256  = 4;
  int64  trusted_epoch_ms = 5;
  DevicePermissions permissions = 6;
  repeated string addresses = 7; // last-known "ip:port", advisory
}
message CatalogRequest {
  int64  since_version = 1; // 0 means "everything"
  uint32 page_size     = 2; // clamped to CATALOG_PAGE_SIZE (500)
}
message CatalogPage {
  repeated CatalogEntry entries         = 1;
  int64                 catalog_version = 2;
  bool                  more            = 3;
  uint32                page            = 4;
}
message CatalogDelta {
  repeated string       added           = 1;
  repeated string       removed         = 2;
  repeated CatalogEntry upserted        = 3;
  int64                 catalog_version = 4;
}
message Availability {
  repeated MediaAvailability items = 1;
}
message PosterRequest {
  string media_id = 1;
  uint32 width    = 2;
}
message PosterReply {
  string     media_id = 1;
  bytes      jpeg     = 2; // null plus a reason means "no poster available"
  ReasonCode reason   = 3;
}
message CatalogEntry {
  string      media_id        = 1;
  string      title           = 2;
  TitleKind   kind            = 3;
  uint32      season          = 4;
  uint32      episode         = 5;
  uint64      duration_ms     = 6;
  uint64      size_bytes      = 7;
  bytes       quick_hash      = 8;
  string      owner_device_id = 9;
  uint32      poster_rev      = 10;
  repeated SubtitleInfo subtitles = 11;
  repeated TrackInfo audio = 12;
  uint32      video_height    = 13;
  TitleSource title_source    = 14;
  int64       added_epoch_ms  = 15;
}
message ShareGrant {
  repeated string media_ids      = 1;
  GrantScope      scope          = 2;
  repeated string device_ids     = 3;
  int64           grants_version = 4;
}
message ShareRevoke {
  repeated string media_ids      = 1;
  repeated string device_ids     = 2; // empty means everyone
  int64           grants_version = 3;
}
message PermissionSnapshot {
  repeated Grant grants         = 1;
  int64          grants_version = 2;
}
message Grant {
  string          media_id   = 1;
  GrantScope      scope      = 2;
  repeated string device_ids = 3;
}
message RoomInvite {
  RoomSummary     summary        = 1;
  ControlPolicy   control_policy = 2;
  repeated string invitees       = 3;
}
message RoomJoin {
  string room_id    = 1;
  string device_id  = 2;
  uint64 joined_seq = 3; // assigned by the host; succession order
}
message RoomSummary {
  string room_id          = 1;
  string title            = 2;
  string media_id         = 3;
  string source_device_id = 4;
  string host_device_id   = 5;
  int64  created_epoch_ms = 6;
  uint32 guest_count      = 7;
}
message Member {
  string      device_id    = 1;
  string      display_name = 2;
  MemberState state        = 3;
  uint64      joined_seq   = 4;
  bool        can_control  = 5;
  sint32      drift_ms     = 6;
}
message RoomState {
  RoomSummary   summary            = 1;
  uint32        term               = 2;
  uint64        anchor_position_ms = 3;
  int64         anchor_at_host_ns  = 4;
  bool          playing            = 5;
  float         rate               = 6;
  uint64        command_seq        = 7;
  repeated Member members          = 8;
}
message RoomCommand {
  uint32        term                 = 1;
  uint64        command_seq          = 2;
  string        issued_by            = 3;
  CommandAction action               = 4;
  uint64        position_ms          = 5;
  float         rate                 = 6;
  int64         effective_at_host_ns = 7;
  string        media_id             = 8;
  uint32        episode              = 9;
}
message RoomReady {
  uint32 term              = 1;
  uint64 command_seq       = 2;
  string device_id         = 3;
  uint64 buffered_until_ms = 4;
  bool   ready             = 5;
}
message RoomMemberState {
  string      device_id         = 1;
  MemberState state             = 2;
  sint32      drift_ms          = 3;
  uint64      buffered_until_ms = 4;
}
message RoomLeave {
  string     device_id = 1;
  ReasonCode reason    = 2;
}
message RoomClaim {
  uint32    term             = 1;
  string    claimant         = 2;
  RoomState last_state       = 3;
  uint32    succession_index = 4;
}
message RoomClaimAck {
  uint32     term     = 1;
  string     claimant = 2;
  bool       accepted = 3;
  ReasonCode reason   = 4;
}
message SourceApprovalRequest {
  string room_id   = 1;
  string media_id  = 2;
  string requester = 3;
  bool   approved  = 4; // false on the request; the owner's verdict on the reply
}
message StreamOpen {
  string        media_id     = 1;
  uint64        resume_at_ms = 2;
  StreamPurpose purpose      = 3;
}
message StreamOpened {
  string     media_id            = 1;
  string     stream_token        = 2;
  int64      expires_at_epoch_ms = 3;
  ReasonCode reason              = 4;
  uint32     max_concurrent      = 5;
}
message StreamClosed {
  string     stream_token = 1;
  ReasonCode reason       = 2;
}
message StreamTokenRenew { string stream_token = 1; }
message StreamKick {
  string     stream_token = 1;
  ReasonCode reason       = 2;
}
message StreamStats {
  string stream_token = 1;
  uint64 bytes_sent   = 2;
  uint32 kbps         = 3;
  uint32 buffer_ms    = 4;
}
message Notice {
  NoticeCode notice      = 1;
  string     detail      = 2;
  ActionHint action_hint = 3;
}

// Enums (contract §6). Open enums: unknown values map to the 0 case (R4).
enum ReasonCode {
  REASON_UNSPECIFIED         = 0; // never sent deliberately
  REASON_OK                  = 1;
  REASON_NOT_TRUSTED         = 2;
  REASON_NOT_PERMITTED       = 3;
  REASON_PERMISSION_REVOKED  = 4;
  REASON_STALE_SEQ           = 5;
  REASON_STALE_TERM          = 6;
  REASON_ROOM_NOT_FOUND      = 7;
  REASON_MEDIA_UNAVAILABLE   = 8;
  REASON_SOURCE_OFFLINE      = 9;
  REASON_BUSY                = 10;
  REASON_LOW_BATTERY         = 11;
  REASON_TOKEN_EXPIRED       = 12;
  REASON_VERSION_UNSUPPORTED = 13;
  REASON_RATE_LIMITED        = 14;
  REASON_PAIRING_REJECTED    = 15;
  REASON_PAIRING_EXPIRED     = 16;
  REASON_NETWORK_LOST        = 17;
  REASON_CONTROL_LOST        = 18;
  REASON_UNSUPPORTED_CODEC   = 19;
  REASON_INTERNAL            = 20;
}
enum NoticeCode {
  NOTICE_NONE                            = 0;
  NOTICE_NETWORK_LOST                    = 1;
  NOTICE_SOURCE_LEFT                     = 2;
  NOTICE_HOST_LEFT                       = 3;
  NOTICE_ACCESS_REMOVED                  = 4;
  NOTICE_BATTERY_STOP                    = 5;
  NOTICE_ROUTER_ISOLATION                = 6;
  NOTICE_PERMISSION_NEEDED_LOCAL_NETWORK = 7;
  NOTICE_APP_VERSION_MISMATCH            = 8;
  NOTICE_BUFFER_STARVED                  = 9;
  NOTICE_STREAM_LIMIT                    = 10;
}
enum ActionHint {
  ACTION_NONE                  = 0;
  ACTION_OPEN_DEVICES          = 1;
  ACTION_OPEN_SETTINGS         = 2;
  ACTION_RETRY                 = 3;
  ACTION_CHOOSE_ANOTHER_SOURCE = 4;
  ACTION_OPEN_STORAGE_SETTINGS = 5;
  ACTION_UPDATE_APP            = 6;
}
enum ThermalState {
  THERMAL_UNSPECIFIED = 0;
  THERMAL_NOMINAL     = 1;
  THERMAL_FAIR        = 2;
  THERMAL_SERIOUS     = 3;
  THERMAL_CRITICAL    = 4;
}
enum TitleKind {
  TITLE_KIND_UNSPECIFIED = 0;
  TITLE_KIND_MOVIE       = 1;
  TITLE_KIND_EPISODE     = 2;
  TITLE_KIND_OTHER       = 3;
}
enum TitleSource {
  TITLE_SOURCE_UNSPECIFIED    = 0;
  TITLE_SOURCE_FILENAME       = 1;
  TITLE_SOURCE_USER_CORRECTED = 2;
  TITLE_SOURCE_MANUAL         = 3;
}
enum GrantScope {
  GRANT_SCOPE_UNSPECIFIED = 0;
  GRANT_SCOPE_GROUP       = 1; // all trusted devices
  GRANT_SCOPE_DEVICES     = 2; // explicit list
}
enum ControlPolicy {
  CONTROL_POLICY_UNSPECIFIED = 0;
  CONTROL_POLICY_HOST_ONLY   = 1;
  CONTROL_POLICY_EVERYONE    = 2;
  CONTROL_POLICY_CHOSEN      = 3;
}
enum CommandAction {
  COMMAND_UNSPECIFIED      = 0;
  COMMAND_PLAY             = 1;
  COMMAND_PAUSE            = 2;
  COMMAND_SEEK             = 3;
  COMMAND_SET_RATE         = 4;
  COMMAND_NEXT_EPISODE     = 5;
  COMMAND_PREVIOUS_EPISODE = 6;
  COMMAND_LOAD             = 7; // start a different title in the same room
}
enum MemberState {
  MEMBER_UNSPECIFIED  = 0;
  MEMBER_INVITED      = 1;
  MEMBER_JOINING      = 2;
  MEMBER_BUFFERING    = 3;
  MEMBER_READY        = 4;
  MEMBER_PLAYING      = 5;
  MEMBER_PAUSED       = 6;
  MEMBER_RECONNECTING = 7;
  MEMBER_LEFT         = 8;
  MEMBER_KICKED       = 9;
}
enum StreamPurpose {
  STREAM_PURPOSE_UNSPECIFIED    = 0;
  STREAM_PURPOSE_IN_APP         = 1;
  STREAM_PURPOSE_EXTERNAL_RELAY = 2;
}
message DevicePermissions {
  bool can_control_rooms  = 1;
  bool can_open_streams   = 2;
  uint32 max_streams      = 3;
  PairingMethod added_via = 4;
}

enum PairingMethod {
  PAIRING_UNSPECIFIED = 0;
  PAIRING_QR          = 1;
  PAIRING_CODE        = 2;
  PAIRING_MANUAL      = 3;
}

message MediaAvailability {
  string media_id       = 1;
  bool online           = 2;
  uint32 active_streams = 3;
  bool accepting        = 4;
  uint32 battery_pct    = 5;
  ThermalState thermal  = 6;
}

message SubtitleInfo {
  uint32 index    = 1;
  string language = 2;
  string label    = 3;
  string format   = 4;
  bool is_default = 5;
}

message TrackInfo {
  string language = 1;
  string codec    = 2;
  uint32 channels = 3;
  bool is_default = 4;
}

```
