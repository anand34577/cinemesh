# CineMesh — canonical identifiers and wire contract (protocol v1)

**Status:** normative. Every other document in `docs/` derives its names and numbers from
this file. If an implementation needs something that is not here, add it here first, in the
same change, with a field number that has not been used before. Never re-use a field number.

This document fixes:

1. Identifier formats.
2. Ports and endpoints.
3. The `Envelope` framing and field-numbering rules.
4. The complete message catalog.
5. The media HTTP contract.
6. Reason codes.
7. Every tunable constant, in one table.
8. State enums.
9. The rules that must hold everywhere.

---

## 1. Identifiers

| Name | Format | Bytes | Notes |
| --- | --- | --- | --- |
| `deviceId` | Crockford base32, lowercase, no padding | 16 (128 bit) | `SHA-256(identity public key)` truncated to 16 bytes. The identity key never changes for the life of an installation, so `deviceId` is stable across networks, IP changes and reinstalls *of the same key*. The key is encoded as the **65-byte uncompressed P-256 point** (`0x04‖X‖Y`) before hashing. |
| `identityKey` | EC P-256 (ECDSA), Android Keystore, non-exportable | — | Signs pairing transcripts. Room commands and election claims are **not** separately signed: they are authenticated by the per-peer socket whose peer already proved this key (`R11`). |
| `tlsSpkiSha256` | raw 32 bytes | 32 | `SHA-256` of the DER `SubjectPublicKeyInfo` of the device's TLS certificate. This is the pin. Certificates may be re-issued; the **identity key** is what trust is anchored to, and the TLS pin is delivered inside a transcript signed by the identity key. |
| `mediaId` | Crockford base32, lowercase, no padding | 16 (128 bit) | Random on first scan, then stored. Opaque. **Never** a path, filename, hash of a path, or anything derived from one. |
| `roomId` | Crockford base32, lowercase, no padding | 8 (64 bit) | Random at room creation. Rooms are ephemeral; ids are not reused within a session. |
| `groupId` | Crockford base32, lowercase, no padding | 8 (64 bit) | Random when someone taps **Start group**. Identifies one "network of friends", not a server. |
| `joinSecret` | random | 32 | Delivered only via the QR code. Single use, expires with the ticket. |
| `joinSecretId` | Crockford base32 | 8 | Lookup key for a pending ticket, safe to send in the clear over an unpinned connection. |
| `streamToken` | base64url, no padding | 32 random | Bearer credential for one `(mediaId, viewer, source)` triple. |
| `relayId` | Crockford base32 | 8 | Path element for the loopback relay that external players use. |
| `commandSeq` | `uint64` | — | Monotonic per room per term. |
| `term` | `uint32` | — | Room-host election term. Starts at 1. |
| `quickHash` | hex of 32 bytes | 32 | `SHA-256(size_le64 ‖ first 1 MiB ‖ last 1 MiB)`; if the file is smaller than 2 MiB, the whole file is hashed once after the size. Used to recognise the same file on two phones. |

Base32 alphabet (Crockford): `0123456789abcdefghjkmnpqrstvwxyz` — no `i`, `l`, `o`, `u`.
16 bytes encode to 26 characters. Decoders accept `I`→`1`, `L`→`1`, `O`→`0` to survive
hand-typing.

## 2. Ports and endpoints

| Purpose | Transport | Port | Bind |
| --- | --- | --- | --- |
| Control channel | TLS 1.3 WebSocket, binary frames | **47800** | `0.0.0.0`, all interfaces |
| Media server | TLS 1.3 HTTPS | **47801** | `0.0.0.0`, all interfaces |
| External-player relay | plain HTTP (no TLS) | ephemeral, loopback only | `127.0.0.1` |
| Discovery | mDNS / DNS-SD | `_cinemesh._tcp` | — |

Two ports, two protocols, deliberately: a 30-minute 8 Mbps stream must never queue behind a
room command in the same socket. Both listeners live in the same foreground service and
share one process, one Keystore identity and one permission table.

The control listener answers a WebSocket upgrade on path **`/v1/control`** and nothing else; any
other path is closed without a response. Both listeners bind the IPv6 wildcard with
`IPV6_V6ONLY = 0`, so IPv4 and IPv6 peers both reach them (`CONTROL_BIND`).

The control channel is **per peer**, not per group: with four trusted phones present there
are three sockets per phone (six total, but each side dials only once — see §9 rule R6).
Media streams are **per stream** on the media port.

The relay is plain HTTP because third-party players reject self-signed TLS. It listens only
on loopback, holds a token the player never sees, and dies with the app.

## 3. Envelope

One protobuf message wraps every control frame. Use `protobuf-lite` with generated classes
and `oneof` for the body; no JSON on this channel (library catalogs are bulk data and
JSON plus base64 makes them four times bigger).

```proto
syntax = "proto3";
package cinemesh.v1;

message Envelope {
  uint32 protocol      = 1;  // = 1. Reject a peer whose range excludes ours.
  string msg_id        = 2;  // UUIDv4, lowercase, hyphenated. Unique per sender.
  string reply_to      = 3;  // msg_id of the message being answered. Empty if unsolicited.
  sint64 sent_mono_ns  = 4;  // sender's SystemClock.elapsedRealtimeNanos() at send.
  oneof body { /* tags 10..99, see §4 */ }
}

message Capabilities {
  bool serve_media      = 1;  // willing to run the media server
  bool host_room        = 2;  // willing to coordinate a room
  bool external_player  = 3;  // has at least one external player activity installed
  repeated string codecs = 4; // e.g. "video/hevc", "video/av01" — advisory only
  uint32 max_streams    = 5;  // this device's current upload ceiling
  uint32 battery_pct    = 6;  // 0..100, or 255 when unknown
}
```

Field-numbering rules:

- **R1.** Body arms take tags **10–99** in the catalog below. New arms take the next free
  number. A deleted arm's number is retired forever.
- **R2.** Inside each body message, tags start at 1 and are never reused.
- **R3.** Inside each body message, tags 1–15 are reserved for the fields that are always
  present and small (ids, enums, sequence numbers), because that is where varint encoding
  costs one byte.
- **R4.** Enums always carry an explicit `UNSPECIFIED = 0` and unknown values must be
  treated as `UNSPECIFIED`, never as a fatal parse error.
- **R5.** `sint64` for values that can go negative (clock offsets), `int64` for monotonic
  timestamps, `uint64` for sequence numbers and durations.

### 3.1 Time

Two different clocks appear on the wire and confusing them is the single easiest bug to
write:

| Clock | Type | Used for |
| --- | --- | --- |
| **Local monotonic** — `SystemClock.elapsedRealtimeNanos()` | `sint64` ns | All clock-sync arithmetic, `sent_mono_ns`, drift measurement. Unaffected by the user changing the time zone or the wall clock. |
| **Host clock** — the room host's local monotonic clock, labelled as such | `int64` ns/ms | Anchor positions and schedule instants inside a room. A guest converts with its measured offset. |
| **Wall clock** — `System.currentTimeMillis()` | `int64` ms | Display, logs, token expiry, QR ticket expiry. **Never** for sync. |

Every message name that carries host-clock time ends in `_host_ns` or `_host_ms`, and every
one that carries wall-clock time ends in `_epoch_ms`. A field that does neither is a bug.

## 4. Message catalog

Directions: `→` dialer to listener, `↔` either side may send.

### 4.1 Session lifecycle

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 10 | `Hello` | → | 1 `device_id` string, 2 `tls_spki_sha256` bytes, 3 `display_name` string, 4 `proto_min` uint32, 5 `proto_max` uint32, 6 `caps` Capabilities, 7 `identity_sig` bytes | First frame after the TLS handshake. `identity_sig` signs the transcript `"CM-HELLO" ‖ initiator_id ‖ responder_id ‖ initiator_spki ‖ responder_spki`. Failure to verify closes the socket. |
| 11 | `HelloAck` | → | 1 `proto` uint32, 2 `device_id` string, 3 `tls_spki_sha256` bytes, 4 `display_name` string, 5 `caps` Capabilities, 6 `identity_sig` bytes | Response to `Hello`, same transcript with the roles swapped. |
| 12 | `Bye` | ↔ | 1 `reason` ReasonCode, 2 `detail` string | Graceful close. The peer is expected to reconnect with backoff. |
| 13 | `Ping` | ↔ | 1 `t1_ns` int64 | One leg of a clock-sync exchange; initiator's local monotonic send time. |
| 14 | `Pong` | ↔ | 1 `t1_ns` int64, 2 `t2_ns` int64, 3 `t3_ns` int64 | Responder's receive and send times on its own local monotonic clock. |
| 15 | `Telemetry` | ↔ | 1 `battery_pct` uint32, 2 `charging` bool, 3 `active_streams` uint32, 4 `upload_kbps` uint32, 5 `serving` bool, 6 `thermal` ThermalState | Periodic (2 s) snapshot that feeds the sharing panel. |

### 4.2 Pairing and trust

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 20 | `JoinHello` | → | 1 `join_secret_id` string, 2 `device_id` string, 3 `identity_pub` bytes, 4 `tls_spki_sha256` bytes, 5 `display_name` string, 6 `proto_min` uint32, 7 `proto_max` uint32 | Opens a join on a ticket. Sent over TLS to the host's *paired* listener; the joiner cannot verify the host yet, and the host cannot verify the joiner. |
| 21 | `JoinChallenge` | → | 1 `nonce` bytes (32), 2 `host_identity_pub` bytes, 3 `host_tls_spki_sha256` bytes, 4 `host_device_id` string, 5 `group_id` string | Host proves itself: the nonce and its keys go into a transcript the joiner records. |
| 22 | `JoinProof` | → | 1 `sig` bytes | Joiner's identity-key signature over `"CM-JOIN" ‖ join_secret ‖ nonce ‖ joiner_pub ‖ host_pub`. Possession of the QR-carried secret *and* the identity key are both proven. |
| 23 | `JoinDecision` | → | 1 `approved` bool, 2 `sas` string (6 digits), 3 `reason` ReasonCode, 4 `peer` PeerInfo | Host's verdict. `sas` is shown on both screens; the user compares and confirms. A code alone never authorises. |
| 24 | `TrustGranted` | ↔ | 1 `peer` PeerInfo | Sent to every already-trusted peer when a new device is admitted, so all phones converge on the same trust set. |
| 25 | `TrustRevoked` | ↔ | 1 `device_id` string, 2 `reason` ReasonCode, 3 `revoked_epoch_ms` int64 | Removes a device from the trust set. Receivers drop the control socket and all tokens for that device. The timestamp makes it a tombstone: a `TrustGranted` older than a revocation never resurrects the peer, even when it arrives later. |
| 26 | `PeerList` | ↔ | 1 `repeated PeerInfo` peers | Full trust set, sent to a newly connected peer. |

`PeerInfo`: 1 `device_id`, 2 `display_name`, 3 `identity_pub` bytes, 4 `tls_spki_sha256`
bytes, 5 `trusted_epoch_ms` int64, 6 `permissions` DevicePermissions, 7 `repeated string
addresses` (last-known `ip:port`, advisory).

### 4.3 Library

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 30 | `CatalogRequest` | ↔ | 1 `since_version` int64, 2 `page_size` uint32 | Ask an owner for its shared catalog. `since_version = 0` means "everything". |
| 31 | `CatalogPage` | ↔ | 1 `repeated CatalogEntry` entries, 2 `catalog_version` int64, 3 `more` bool, 4 `page` uint32 | Bulk transfer. Sender pages until `more = false`; receiver must not issue a second `CatalogRequest` while a page stream is open. |
| 32 | `CatalogDelta` | ↔ | 1 `repeated string` added, 2 `repeated string` removed, 3 `repeated CatalogEntry` upserted, 4 `catalog_version` int64 | Incremental change. Receivers apply atomically and replace their cached version. |
| 33 | `Availability` | ↔ | 1 `repeated MediaAvailability` items | Per-title online state, current stream count, and whether the owner is accepting new streams. Sent on change and at most once every 5 s. |
| 34 | `PosterRequest` | ↔ | 1 `media_id` string, 2 `width` uint32 | Fallback when the owner has not pushed a poster: the owner extracts a frame and answers `PosterReply`. |
| 35 | `PosterReply` | ↔ | 1 `media_id` string, 2 `jpeg` bytes, 3 `reason` ReasonCode | Null `jpeg` plus a reason means "no poster available". |

`CatalogEntry`: 1 `media_id`, 2 `title`, 3 `kind` TitleKind, 4 `season` uint32, 5 `episode`
uint32, 6 `duration_ms` uint64, 7 `size_bytes` uint64, 8 `quick_hash` bytes, 9 `owner_device_id`,
10 `poster_rev` uint32, 11 `repeated SubtitleInfo` subtitles, 12 `repeated TrackInfo` audio,
13 `video_height` uint32, 14 `title_source` TitleSource (parsed / corrected), 15 `added_epoch_ms`
int64, 16 `year` uint32. A `season` or `episode` of `0` means *unknown*, not season zero
and not a special — the only honest encoding in a `uint32` for `EP1085` or `- 12`.

### 4.4 Permissions

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 40 | `ShareGrant` | ↔ | 1 `repeated string` media_ids, 2 `scope` GrantScope, 3 `repeated string` device_ids, 4 `grants_version` int64 | Owner advertises that titles are now visible. `scope = GROUP` means everyone trusted; `DEVICES` means the listed `device_ids` only. |
| 41 | `ShareRevoke` | ↔ | 1 `repeated string` media_ids, 2 `repeated string` device_ids, 3 `grants_version` int64 | Removes visibility. `device_ids` empty means everyone. |
| 42 | `PermissionSnapshot` | ↔ | 1 `repeated Grant` grants, 2 `grants_version` int64 | Full state after a reconnect, so a missed `ShareRevoke` cannot leave a stale grant. |

`Grant`: 1 `media_id`, 2 `scope` GrantScope, 3 `repeated string` device_ids.

### 4.5 Rooms

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 50 | `RoomInvite` | → | 1 `summary` RoomSummary, 2 `control_policy` ControlPolicy, 3 `repeated string` invitees | Room host invites peers. |
| 51 | `RoomJoin` | ↔ | 1 `room_id` string, 2 `device_id` string, 3 `joined_seq` uint64 | Member accepts; `joined_seq` is assigned by the host and is the succession order. |
| 52 | `RoomState` | → | 1 `summary` RoomSummary, 2 `term` uint32, 3 `anchor_position_ms` uint64, 4 `anchor_at_host_ns` int64, 5 `playing` bool, 6 `rate` float, 7 `command_seq` uint64, 8 `repeated Member` members, 9 `sound_only_on_device_id` string | Authoritative snapshot. Sent on join, on takeover, and every `TIMELINE_BROADCAST_MS` while playing. Field 9 empty means every phone is audible; otherwise only that device plays sound (requirements §2 row 5). |
| 53 | `RoomCommand` | → | 1 `term` uint32, 2 `command_seq` uint64, 3 `issued_by` string, 4 `action` CommandAction, 5 `position_ms` uint64, 6 `rate` float, 7 `effective_at_host_ns` int64, 8 `media_id` string, 9 `episode` uint32 | The only way playback changes. Receivers ignore `command_seq` ≤ the last one applied, and ignore any `term` below the current term. |
| 54 | `RoomReady` | → | 1 `term` uint32, 2 `command_seq` uint64, 3 `device_id` string, 4 `buffered_until_ms` uint64, 5 `ready` bool | Member reports buffered position for a pending command. |
| 55 | `RoomMemberState` | → | 1 `device_id` string, 2 `state` MemberState, 3 `drift_ms` sint32, 4 `buffered_until_ms` uint64 | Non-command membership change. |
| 56 | `RoomLeave` | → | 1 `device_id` string, 2 `reason` ReasonCode | Member or host departure. |
| 57 | `RoomClaim` | ↔ | 1 `term` uint32, 2 `claimant` string, 3 `last_state` RoomState, 4 `succession_index` uint32 | Host-loss election. Highest `term` wins; tie broken by lowest `device_id`. |
| 58 | `RoomClaimAck` | ↔ | 1 `term` uint32, 2 `claimant` string, 3 `accepted` bool, 4 `reason` ReasonCode | Members confirm or reject a claim. |
| 59 | `SourceApprovalRequest` | → | 1 `room_id` string, 2 `media_id` string, 3 `requester` string, 4 `approved` bool | Asks the file's owner to allow its title in a room the requester created. |

`RoomSummary`: 1 `room_id`, 2 `title`, 3 `media_id`, 4 `source_device_id`, 5
`host_device_id`, 6 `created_epoch_ms`, 7 `guest_count` uint32.

`Member`: 1 `device_id`, 2 `display_name`, 3 `state` MemberState, 4 `joined_seq` uint64, 5
`can_control` bool, 6 `drift_ms` sint32.

### 4.6 Streams

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 60 | `StreamOpen` | → | 1 `media_id` string, 2 `resume_at_ms` uint64, 3 `purpose` StreamPurpose | Viewer asks the owner for permission to stream. |
| 61 | `StreamOpened` | → | 1 `media_id` string, 2 `stream_token` string, 3 `expires_at_epoch_ms` int64, 4 `reason` ReasonCode, 5 `max_concurrent` uint32 | Grant with a short-lived token, or a refusal with a reason. |
| 62 | `StreamClosed` | ↔ | 1 `stream_token` string, 2 `reason` ReasonCode | Either side ends a stream. The token is dead immediately. |
| 63 | `StreamTokenRenew` | → | 1 `stream_token` string | Viewer asks for a new expiry on a live stream; owner re-checks permission before answering `StreamOpened`. |
| 64 | `StreamKick` | → | 1 `stream_token` string, 2 `reason` ReasonCode, 3 `detail` string | Owner stops one stream (M2). `detail` is the owner note for its own audit log and is never shown to the viewer. |
| 65 | `StreamStats` | ↔ | 1 `stream_token` string, 2 `bytes_sent` uint64, 3 `kbps` uint32, 4 `buffer_ms` uint32 | Feeds the sharing panel and the low-battery stop rule. |

### 4.7 Notices

| Tag | Message | Dir | Fields | Meaning |
| --- | --- | --- | --- | --- |
| 70 | `Notice` | ↔ | 1 `notice` NoticeCode, 2 `detail` string, 3 `action_hint` ActionHint | Human-facing event the receiving UI must surface (network lost, source left, permission removed). |

### 4.8 Types the catalog refers to

`PeerInfo.permissions` (§4.2), `Availability.items` (§4.3) and `CatalogEntry` 11–12 (§4.3) named
types that the first draft of this contract never defined. They are defined here; the referring
tags above do not change.

```proto
enum PairingMethod { PAIRING_UNSPECIFIED = 0; PAIRING_QR = 1; PAIRING_CODE = 2; PAIRING_MANUAL = 3; }

message DevicePermissions {
  bool can_control_rooms  = 1;  // may issue RoomCommand when the policy allows it
  bool can_open_streams   = 2;  // may ask for a stream token at all
  uint32 max_streams      = 3;  // 0 means no individual limit; the owner ceiling still applies
  PairingMethod added_via = 4;
}

message MediaAvailability {
  string media_id       = 1;
  bool online           = 2;  // owner reachable
  uint32 active_streams = 3;
  bool accepting        = 4;  // owner is accepting new streams right now
  uint32 battery_pct    = 5;
  ThermalState thermal  = 6;
}

message SubtitleInfo {
  uint32 index     = 1;  // the {index} in /v1/media/{id}/subs/{index}
  string language  = 2;  // BCP-47 where known, empty otherwise
  string label     = 3;  // what the UI shows
  string format    = 4;  // "srt", "vtt", "ass", "pgs" — advisory
  bool is_default  = 5;
}

message TrackInfo {
  string language = 1;
  string codec    = 2;  // "aac", "eac3", "ac3", "flac"
  uint32 channels = 3;
  bool is_default = 4;
}
```

These field tags are new here, so they start at 1 (`R2`), with the small always-present fields
inside the first 15 (`R3`).

## 5. Media HTTP contract

Base: `https://<ip>:47801`, TLS 1.3, the owner's self-signed certificate. The client
verifies the peer key against the pin from the signed `Hello` transcript and does **not**
use hostname verification (see `04-media-streaming.md` §3).

| Request | Response |
| --- | --- |
| `HEAD /v1/media/{mediaId}` | `200`, `Content-Length`, `Accept-Ranges: bytes`, `ETag: "<mediaId>"`, `Content-Type` guessed from the container |
| `GET /v1/media/{mediaId}` with `X-CM-Token` | `200` or `206` + `Content-Range`, `Content-Length`, `Accept-Ranges: bytes`, `ETag`, `Cache-Control: no-store` |
| `GET /v1/media/{mediaId}/subs/{index}` | `200` `text/vtt` (SRT is converted on the fly), `Content-Disposition` with the original name |
| `GET /v1/media/{mediaId}/poster.jpg` | `200` `image/jpeg` |
| `GET /v1/health` | `200` `{"streams":n}` — unauthenticated, for discovery sanity checks only |

Headers and statuses that the server must implement:

- `Range: bytes=a-b`, `bytes=a-`, `bytes=-n` → `206`. Anything it cannot satisfy → `416`
  with `Content-Range: bytes */<size>`. Multipart ranges are **not** implemented (ExoPlayer
  never asks for them); answer `400` to a multi-range request.
- `X-CM-Token` is required on every media request. Missing or invalid → `401`; valid but
  no longer permitted → `403` with a body `ReasonCode` name; expired → `401` with
  `X-CM-Reason: TOKEN_EXPIRED` so the player can renew over the control channel and retry
  once.
- `If-Range` is ignored; `ETag` never changes for a given `mediaId`.
- `Connection: keep-alive` is honoured, and a viewer may hold up to two sockets so that a
  seek can open a new request before the old one closes. The server caps sockets per peer
  at 4. A request beyond the cap closes the oldest idle socket; if none is idle the answer is
  `429` with `X-CM-Reason: SOCKET_LIMIT`.
- The sidecar routes (`subs/{index}`, `poster.jpg`) require the same token as the media request
  and answer `200` or `404`. `404` means the index no longer exists after a rescan, or the poster
  has not been extracted yet — never a `403` of their own.
- `StreamStats` is emitted every `TELEMETRY_INTERVAL_MS` for as long as the stream is live.

The **loopback relay** exposes, for external players only:

```
http://127.0.0.1:<ephemeral>/r/<relayId>/media.mp4
http://127.0.0.1:<ephemeral>/r/<relayId>/subs/<index>.vtt
```

`relayId` is meaningless off the device and expires with the stream token. The relay
forwards byte ranges to the source and returns plain HTTP, because VLC and MX Player will
not trust our certificate. Requests arriving on any interface other than loopback are
refused.

## 6. Reason and notice codes

`ReasonCode` (shared by every `reason` field):

| # | Name | Meaning |
| --- | --- | --- |
| 0 | `UNSPECIFIED` | Never sent deliberately. |
| 1 | `OK` | Success. |
| 2 | `NOT_TRUSTED` | Peer is not in the trust set. |
| 3 | `NOT_PERMITTED` | Trusted, but this title or this action is not allowed. |
| 4 | `PERMISSION_REVOKED` | Access was removed while a stream was live. |
| 5 | `STALE_SEQ` | Command sequence number already applied. |
| 6 | `STALE_TERM` | Election term older than the current one. |
| 7 | `ROOM_NOT_FOUND` | Room is gone or the host left permanently. |
| 8 | `MEDIA_UNAVAILABLE` | File missing, unreadable, or SAF grant withdrawn. |
| 9 | `SOURCE_OFFLINE` | Owner device not reachable. |
| 10 | `BUSY` | Stream or peer limit reached. |
| 11 | `LOW_BATTERY` | Owner's stop threshold reached. |
| 12 | `TOKEN_EXPIRED` | Stream token past its expiry. |
| 13 | `VERSION_UNSUPPORTED` | No protocol overlap. |
| 14 | `RATE_LIMITED` | Too many attempts; back off. |
| 15 | `PAIRING_REJECTED` | Host or user declined the join. |
| 16 | `PAIRING_EXPIRED` | Ticket or join secret no longer valid. |
| 17 | `NETWORK_LOST` | Local network interface went away. |
| 18 | `CONTROL_LOST` | Control socket lost; media may still be flowing. |
| 19 | `UNSUPPORTED_CODEC` | Viewer cannot decode this track (P5). |
| 20 | `INTERNAL` | Bug. Logged with `msg_id`. |
| 21 | `PROTOCOL_ERROR` | A `msg_id` was reused, a frame exceeded `MAX_CONTROL_FRAME_BYTES`, a message arrived in a state that does not allow it, or a dialing-rule violation. Separate from `INTERNAL` so a log can tell a hostile or buggy peer from our own bug. |
| 22 | `STREAM_STOPPED` | The owner stopped this stream deliberately (M2). Distinct from `PERMISSION_REVOKED`, which means the viewer lost access. |
| 23 | `CLAIM_LOST` | An election claim was refused: equal term and the claimant has the higher `deviceId`. |

`NoticeCode` (user-facing, always rendered with a next step):

| # | Name | Next step shown to the user |
| --- | --- | --- |
| 0 | `NONE` | — |
| 1 | `NETWORK_LOST` | "Rejoin a group" → Devices tab |
| 2 | `SOURCE_LEFT` | "This phone stopped sharing. Buffered video continues." |
| 3 | `HOST_LEFT` | "Another member is now in charge." |
| 4 | `ACCESS_REMOVED` | "Access to this title was removed." |
| 5 | `BATTERY_STOP` | "Sharing stopped to save battery." |
| 6 | `ROUTER_ISOLATION` | "Your router blocks phones from seeing each other. Try a hotspot." |
| 7 | `PERMISSION_NEEDED_LOCAL_NETWORK` | "Allow local network access to use CineMesh." |
| 8 | `APP_VERSION_MISMATCH` | "Update CineMesh to join this group." |
| 9 | `BUFFER_STARVED` | "The network is too slow for this video." |
| 10 | `STREAM_LIMIT` | "This phone is already sending as many streams as it allows." |
| 11 | `SHARING_STOPPED_BY_SYSTEM` | "Android ended sharing. Open CineMesh to keep sharing." → `OPEN_SETTINGS` |
| 12 | `IDENTITY_CHANGED` | "This phone is a new device now. Approve it again to watch from it." → `OPEN_DEVICES` |
| 13 | `UNSUPPORTED_CODEC` | "This phone cannot play that video or audio track." → `CHOOSE_ANOTHER_SOURCE` |
| 14 | `MEDIA_UNAVAILABLE` | "The file is no longer on its owner phone." → `CHOOSE_ANOTHER_SOURCE` |
| 15 | `STREAM_RENEW_FAILED` | "Lost the connection to the phone sending this video." → `RETRY` |
| 16 | `STREAM_STOPPED` | "The owner stopped sharing this video." → `CHOOSE_ANOTHER_SOURCE` |
| 17 | `PAIRING_REJECTED` | "The join was declined on the other phone." → `RETRY` |
| 18 | `PAIRING_EXPIRED` | "That code has expired. Show a new one." → `RETRY` |
| 19 | `PAIRING_BUSY` | "That phone is already joining a group." → `RETRY` |
| 20 | `PAIRING_RATE_LIMITED` | "Too many attempts. Wait a minute and try again." → `RETRY` |

`ActionHint`: 0 `NONE`, 1 `OPEN_DEVICES`, 2 `OPEN_SETTINGS`, 3 `RETRY`, 4 `CHOOSE_ANOTHER_SOURCE`,
5 `OPEN_STORAGE_SETTINGS`, 6 `UPDATE_APP`, 7 `OPEN_HOTSPOT_SETTINGS`.

`ThermalState`: 0 `UNSPECIFIED`, 1 `NOMINAL`, 2 `FAIR`, 3 `SERIOUS`, 4 `CRITICAL`.

`TitleKind`: 0 `UNSPECIFIED`, 1 `MOVIE`, 2 `EPISODE`, 3 `OTHER`.

`TitleSource`: 0 `UNSPECIFIED`, 1 `FILENAME`, 2 `USER_CORRECTED`, 3 `MANUAL`.

`GrantScope`: 0 `UNSPECIFIED`, 1 `GROUP` (all trusted devices), 2 `DEVICES` (explicit list).

`ControlPolicy`: 0 `UNSPECIFIED`, 1 `HOST_ONLY`, 2 `EVERYONE`, 3 `CHOSEN`.

`CommandAction`: 0 `UNSPECIFIED`, 1 `PLAY`, 2 `PAUSE`, 3 `SEEK`, 4 `SET_RATE`, 5 `NEXT_EPISODE`,
6 `PREVIOUS_EPISODE`, 7 `LOAD` (start a different title in the same room).

`MemberState`: 0 `UNSPECIFIED`, 1 `INVITED`, 2 `JOINING`, 3 `BUFFERING`, 4 `READY`, 5 `PLAYING`,
6 `PAUSED`, 7 `RECONNECTING`, 8 `LEFT`, 9 `KICKED`.

`StreamPurpose`: 0 `UNSPECIFIED`, 1 `IN_APP`, 2 `EXTERNAL_RELAY`.

## 7. Constants

One table. Every value is read from here, and each has a reason written next to it, because
these are the numbers people will want to change and guess wrong.

| Constant | Value | Why |
| --- | --- | --- |
| `PROTOCOL_VERSION` | 1 | See §9 R7 for compatibility. |
| `CONTROL_PORT` | 47800 | Fixed so a manually typed address works (C2). |
| `MEDIA_PORT` | 47801 | As above. |
| `NSD_SERVICE_TYPE` | `_cinemesh._tcp` | Must be lowercase and dot-terminated when registered. |
| `TLS_MIN_VERSION` | TLS 1.3 | Android 10+ supports it; TLS 1.2 fallback only if a device profile demands it. |
| `CONNECT_TIMEOUT_MS` | 5000 | Long enough for a congested 2.4 GHz handshake, short enough to feel instant. |
| `HANDSHAKE_TIMEOUT_MS` | 5000 | `Hello`/`HelloAck` must complete in this window or the socket closes. |
| `HEARTBEAT_INTERVAL_MS` | 1000 | Peer liveness and the clock-sync carrier. |
| `PEER_TIMEOUT_MS` | 5000 | Five missed heartbeats ⇒ `CONTROL_LOST` ⇒ room election may start. |
| `RECONNECT_BACKOFF_MS` | 500, 1000, 2000, 4000, 8000 (cap) | Reconnect on the same L2 network is cheap; don't give up while the peer is discoverable. |
| `CLOCK_SAMPLES_AT_JOIN` | 8 | Enough to find a low-RTT sample on a quiet network. |
| `CLOCK_SAMPLES_PERIODIC` | 2 every 15000 ms | Tracks thermal drift without visible control traffic. |
| `CLOCK_MAX_ACCEPTED_RTT_MS` | 100 | Samples above this are discarded; the offset error is bounded by RTT/2. |
| `CLOCK_SMOOTHING_ALPHA` | 0.25 | EMA weight for new offsets. |
| `COMMAND_LEAD_MS` | 600 | How far ahead `effective_at_host_ns` is set so every phone can prepare. Below ~400 ms phones visibly stagger. |
| `DRIFT_DEADBAND_MS` | 100 | Below this, do nothing — matches the "under 250 ms for 95%" target with margin. |
| `DRIFT_RATE_ZONE_MS` | 1000 | Between deadband and this, correct by nudging rate; above it, seek. |
| `DRIFT_RATE_GAIN` | 0.5 | Fraction of the drift to remove per correction interval. With `DRIFT_RATE_MAX` and a 1 s interval this saturates above 60 ms of drift, so the nudge behaves as ±3 % bang-bang in practice; that is intended, and `05` §6.1 works the arithmetic. |
| `DRIFT_RATE_MAX` | 0.03 | ±3 % speed; above that the audio artefact is worse than the drift. |
| `DRIFT_RATE_MIN_DWELL_MS` | 2000 | A new rate is not set again until this elapses, so the correction is audible as nothing. |
| `DRIFT_CHECK_INTERVAL_MS` | 1000 | One comparison per second per member. |
| `TIMELINE_BROADCAST_MS` | 2000 | Host re-publishes `RoomState` at this cadence as a safety net. |
| `BUFFER_GATE_AHEAD_MS` | 2000 | A member is "ready" when it has buffered two seconds beyond the pending position. |
| `BUFFER_GATE_TIMEOUT_MS` | 10000 | The spec's "wait up to 10 seconds, then continue". |
| `MAX_PEERS` | 16 | Control sockets per phone; above this the mesh is chatty for no gain. |
| `MAX_STREAMS_PER_SOURCE` | 4 | Default upload ceiling, owner-adjustable 1–8 (M3). |
| `MAX_SOCKETS_PER_PEER` | 4 | Two hls-esque seeks can overlap; beyond that is a bug, not a pattern. |
| `STREAM_TOKEN_TTL_MS` | 120000 | Long enough to cover a seek storm, short enough that a leaked token dies quickly. |
| `STREAM_TOKEN_RENEW_AT_MS` | 60000 | Viewer renews when the remaining life drops below this. |
| `QR_TICKET_TTL_MS` | 300000 | Five minutes to scan a code is generous; anything longer is a security liability. |
| `SAS_DIGITS` | 6 | Compared by a human, not typed. |
| `PAIRING_MAX_ATTEMPTS` | 5 per 10 min per device | Blocks brute force on the join secret and the code. |
| `CATALOG_PAGE_SIZE` | 500 entries | Stays under a 256 KiB frame at realistic entry sizes. |
| `CATALOG_FULL_RESYNC_MS` | 900000 | A 15-minute full reconcile paper over any missed delta. |
| `QUICK_HASH_EDGE_BYTES` | 1 MiB | Head and tail; catches renames, re-containerised files and truncation. |
| `POSTER_WIDTH_PX` | 480 | Enough for a 1080-wide grid at 2.5x. |
| `POSTER_EXTRACT_AT` | 0.2 of duration | Avoids black frames and title cards. |
| `LOW_BATTERY_STOP_PCT` | 15 | Owner-configurable (M3). |
| `TELEMETRY_INTERVAL_MS` | 2000 | Feeds the sharing panel without waking the radio more than it already is. |
| `LAYOUT_ANCHOR_EPSILON_MS` | 50 | Reserved for UI comparisons. |
| `CONTROL_PATH` | `/v1/control` | The only WebSocket path the control listener answers. |
| `CONTROL_BIND` | `::`, `IPV6_V6ONLY = 0` | Dual-stack wildcard for both listeners, so IPv4 and IPv6 peers both connect. |
| `MAX_CONTROL_FRAME_BYTES` | 262144 | A larger declared frame closes the connection before allocation, which is what makes the `CATALOG_PAGE_SIZE` budget enforceable. |
| `REPLY_TIMEOUT_MS` | 2000 | A request with an unsatisfied `reply_to` is retransmitted after this: long enough for a congested control socket, short enough to read as a failure. |
| `REPLY_RETRY_OFFSETS_MS` | 0, 500, 1500 | Three transmissions in total, then the caller sees `CONTROL_LOST` rather than waiting forever. |
| `DEDUPE_WINDOW_MS` | 60000 | A repeated `msg_id` inside this window is dropped without re-dispatch, which is what makes retransmission safe. |
| `DEDUPE_MAX_IDS` | 256 | Bounded per-peer ring; older ids become forgettable. |
| `PROBE_TIMEOUT_MS` | 1000 | Discovery probe connect timeout. A slower answer means "present, not joinable right now". |
| `PROBE_MIN_INTERVAL_MS` | 2000 | Never probe the same peer more often than this, whatever discovery reports. |
| `PROBE_REFRESH_MS` | 30000 | Re-probe interval for a peer still advertised but gone silent. |
| `MEDIA_SOCKET_IDLE_TIMEOUT_MS` | 30000 | An idle media socket is closed. Players reconnect; leaked sockets do not. |
| `FIRST_FRAME_TIMEOUT_MS` | 15000 | Request to first byte. Beyond this the viewer is told `BUFFER_STARVED` instead of watching a spinner. |
| `PAIRING_MAX_ATTEMPTS_PER_SOURCE` | 20 per 10 min | A rotated identity key resets the per-device counter, so the per-source-address counter backs it up. |
| `TICKET_VERSION` | 1 | Byte 0 of the pairing ticket (§10). |
| `TLS_CERT_VALIDITY_DAYS` | 730 | Two years: long enough that rotation is not a routine event, short enough that a leaked key ages out. |
| `TLS_CERT_ROTATE_BEFORE_DAYS` | 90 | Rotate while a third of the remaining life is intact, so a failed rotation can be retried. The identity key signs the new pin, so the peer sees the same device (`R3`). |

## 8. State enums (app layer)

These never go on the wire; they are the local model the UI observes.

```
DiscoveryState:  Idle | Scanning | Hosting | Joined | NetworkUnavailable | LocalNetworkDenied
PeerLink:        Discovered | Connecting | Ready | Degraded | Lost | Untrusted
StreamState:     Idle | Negotiating | Buffering | Playing | Starved | Closed(reason)
RoomRole:        None | Host | Member
```

## 9. Rules that hold everywhere

- **R1.** No file path, filename, volume id or SAF URI ever leaves the owning device. The
  only shared handle is `mediaId`.
- **R2.** Every media request is re-checked against the *current* permission table, so
  revoking access stops an in-flight stream within one request. `StreamToken` narrows a
  request; it never widens it.
- **R3.** Trust is anchored in the identity key, not in an address. An address change is
  invisible to the trust set; a key change is a new device requiring approval.
- **R4.** Nothing is shared that the owner did not explicitly grant. Absence of a grant is a
  denial, including for a trusted peer.
- **R5.** A room command applies only if `term` matches the current term **and**
  `command_seq` is greater than the last applied one. Both checks, in that order.
- **R6.** Between two peers, only the one with the **lexicographically lower `deviceId`**
  dials, and only it retries. The higher-id peer listens. This keeps the mesh at
  `n(n-1)/2` sockets with no duplicates and no dial storms.
- **R7.** Protocol compatibility: accept a peer when the ranges `[proto_min, proto_max]`
  overlap; use the highest common version. If a peer sends an unknown body tag, ignore that
  message (protobuf already does) and log once — never close the socket for it.
- **R8.** Every user-visible failure carries a `ReasonCode`, a `NoticeCode` and an
  `ActionHint`. A UI string without a next step is a bug (section 10 of the requirements).
- **R9.** Nothing binds to an internet-reachable address, and no analytics, crash reporting
  or DNS call is made. The only sockets are the two listeners, the loopback relay, and
  outbound connections to peers on the same link.
- **R11.** A room command or election claim is trusted because it arrived on a socket whose peer
  proved its identity key, and because `R5` holds — not because of a signature inside the message.
  A phone is in at most **one room per role** at a time, which is why `RoomCommand` carries no
  `room_id`.
- **R12.** A buffer-gate extension is a *new* command: the same action re-issued with the next
  `command_seq` and a later `effective_at_host_ns`, bounded by `BUFFER_GATE_TIMEOUT_MS` from the
  first issue. There is no "extend" field, because a receiver that missed the original must be
  able to ignore the extension.
- **R13.** Anything narrower than a message or a number — transcript byte layouts, the ticket
  layout, TXT keys, address spelling, enum naming in generated code — lives in §10 and is
  equally normative.
- **R10.** Idle cost: a phone that shares nothing and watches nothing still runs the
  control listener but advertises `caps.serve_media = false` and holds no media sockets.

## 10. Byte-level conventions

The catalog fixes names and tags. These fix the bytes, because two implementations that agree on a
message and disagree on a transcript are two incompatible implementations.

### 10.1 Signed transcripts

Signed with the identity key using `SHA256withECDSA`, ASN.1 DER encoded, over exactly these bytes.
Every variable-length field is length-prefixed with one `uint8`, so there is no ambiguity about
where a key ends.

```
CM-HELLO, identical bytes signed by both sides:
  "CM-HELLO" || u8 len(initiator_id) || initiator_id || u8 len(responder_id) || responder_id
             || u8 len(initiator_spki) || initiator_spki || u8 len(responder_spki) || responder_spki

CM-JOIN, signed by the joiner (JoinProof.sig):
  "CM-JOIN" || u8 mode || u8 len(secret) || secret
            || u8 len(nonce) || nonce
            || u8 len(joiner_pub) || joiner_pub
            || u8 len(host_pub) || host_pub
```

`mode` is `1` when `secret` is the 32-byte ticket secret and `2` when it is the six ASCII digits of
the code path. In `CM-HELLO` both peers sign the same bytes, the dialer filling the initiator role
and the listener the responder role. Verification fails closed. In code mode the ticket id is empty and `secret` carries the six
ASCII digits; a host with no pending ticket for an empty id must fall back to code mode, never
to ticket mode.

### 10.2 The human code

```
sas = be32(SHA-256("CM-SAS" || join_transcript_bytes)[0..4]) mod 1000000, zero-padded to 6 digits
```

Both screens show the same six digits. The code confirms an exchange; it never authorises one, and
`JoinProof` is what authorises.

### 10.3 The pairing ticket

Byte 0 is `TICKET_VERSION` (1). Then, in order, every variable-length field prefixed with a single
`u8` length unless stated: the group id (13 ASCII), the host device id (26 ASCII), the host identity
public key (65 bytes, uncompressed), the host TLS pin (32 bytes), the join secret id (8 bytes), the
join secret (32 bytes), a `u16` length plus an address hint (`ip:port`, contract 10.5), an `int64`
`expires_epoch_ms`, an `int64` clock-skew hint, `u8` `proto_min`, `u8` `proto_max`, and a `u16`
length plus the host display name (UTF-8). The whole payload is Crockford base32 in the QR symbol,
and a reader rejects an unknown version rather than guessing at it. Trailing fields after the clock
skew are optional on read, so a version-1 ticket written before they were added still decodes.
Budget: 258 bytes worst case, 413 base32 characters, which keeps the symbol within one screen at
error-correction level M; the ceiling of 430 characters is enforced at creation.

### 10.4 What discovery advertises

Instance name `cinemesh-<deviceId>`, service type `_cinemesh._tcp`, port `CONTROL_PORT`. TXT keys,
all short because the record is small: `v=1`, `id=<deviceId>`, `nm=<display name>`,
`pmin=<proto_min>`, `pmax=<proto_max>`, `g=<groupId>` or `-` when this phone is in no group. Nothing
in TXT is trusted: it is an optimisation that lets an incompatible or already-connected peer be
skipped without a resolve. The pin always comes from the signed transcript.

`g` was added while implementing discovery, because `03-discovery-pairing-trust.md` section 1.1
needs it to separate "my group" from "another group on this LAN" and this section is where TXT keys
are fixed (R13). The key is a label, not a credential: a `groupId` reveals membership on the link,
which is what it is for.

### 10.5 Addresses

`PeerInfo.addresses` entries are `ip:port`, with IPv6 written `[addr]:port` and an optional zone,
for example `[fe80::1c2b%wlan0]:47801`. A parser that cannot read the bracketed form skips the
entry, not the peer.

### 10.6 Generated names

The numbers in §4 and §6 are the contract. Proto3 puts enum values in the package namespace, so
generated source prefixes them (`REASON_`, `NOTICE_`, `ACTION_`). Two implementations may choose
different prefixes and still interoperate; they may not choose different numbers.
