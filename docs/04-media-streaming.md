# 04 — Media streaming: server, tokens, playback

**Scope:** everything between "a viewer taps play" and pixels — the pinned TLS range server on `47801`, its certificate, the token table, the Media3 integration, the loopback relay for external players, the owner's stop controls, and what happens when the link cannot carry the picture. Names, ports, tags, codes and tunables come from [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); module boundaries from [`01-module-map.md`](01-module-map.md). The code lives in `core:mediaserver`, `core:player`, `core:relay` and `core:crypto` (`TlsIdentity`), hosted by `service:sharing`. Sections follow implementation order: where `01-module-map.md` cites §2–4 for streaming, §5 for tokens, §6 for player features, §7 for the relay and §8 for owner controls, and the contract's §5 cites "§3" for pinning, read §2–4, §4, §5, §8, §9 and §1 here respectively.

---

## 1. Listener and TLS identity

The media listener serves TLS 1.3 with a self-signed certificate the device generates for itself: there is no CA on a Wi-Fi LAN and none can be provisioned offline.

| Property | Value | Note |
| --- | --- | --- |
| Key | EC P-256, `ecdsa-with-SHA256` | separate from `identityKey`, which signs transcripts; Android Keystore alias `cinemesh-tls` |
| Subject, SAN | `CN=cinemesh`, one DNS SAN `cinemesh.local`, no IP SANs | the address is unknown at generation and hostname verification is off anyway |
| Extensions | CA = false, `keyUsage=digitalSignature`, `extendedKeyUsage=serverAuth` | it signs nothing |
| Validity | `TLS_CERT_VALIDITY_DAYS` = 730, rotated under `TLS_CERT_ROTATE_BEFORE_DAYS` = 90 remaining | contract §7; the identity key signs the new pin, so rotation does not re-pair |

The pin is `tlsSpkiSha256` — `SHA-256` of the DER `SubjectPublicKeyInfo`, 32 raw bytes — and it is not a first-use decision: it arrives inside the `Hello`/`HelloAck` transcript signed by the peer's `identityKey`, whose trust comes from pairing. Rotating the certificate therefore costs a reconnect, not a re-pair, because no component caches a pin across connections. Rotation triggers are under-90-days validity (checked at start-up), an `identityKey` reset (a new device, R3), or the user's "reset this device".

The viewer's expected pin is the responder's `tls_spki_sha256` from the transcript it just verified. `core:player` builds an `SSLContext("TLSv1.3")` whose only `TrustManager` is `PinnedTrustManager(pin)` — `getAcceptedIssuers()` empty, the platform store never consulted — and that context yields one `SSLSocketFactory` for one `OkHttpClient`, created per (peer, control-link generation) and discarded with it.

### 1.1 The danger, stated plainly

With hostname verification replaced by pinning, subject and SANs are decoration and the chain is meaningless. A client that reaches 47801 **without** the pin check is an unauthenticated HTTP client talking to whatever answers on that address: any device on the LAN can present any certificate and receive the request, token header included, and a substituted certificate goes unnoticed because nothing else anchors trust.

- The pinned client is the **only** client that may open a socket to `MEDIA_PORT`: no default `OkHttpClient`, no default `HttpDataSource.Factory`, no `WebView`, no `DownloadManager`, no in-app diagnostic fetch, no permissive verifier arriving through a transitive dependency. Anything that needs a URL without letting us own the client — a third-party video player — goes through the loopback relay (§8) and never sees 47801 or the token.
- `hostnameVerifier { _, _ -> true }` is set on the media client and nowhere else; on a shared client it is a regression for every other request that client makes. `build-logic` fails the build if any module other than `core:player` couples a custom `SSLSocketFactory` to a custom `hostnameVerifier`.

### 1.2 What the trust manager must check instead

| # | Check | On failure |
| --- | --- | --- |
| 1 | chain holds exactly one certificate, self-issued (`subject == issuer`) | `CertificateException` |
| 2 | CA = false; `digitalSignature` in `keyUsage`; `serverAuth` in EKU if EKU present | `CertificateException` |
| 3 | public key `EC` on `secp256r1`; signature is ECDSA/SHA-256 | `CertificateException` |
| 4 | `notBefore − 10 min ≤ now ≤ notAfter + 10 min` | `CertificateException` |
| 5 | `SHA-256(leaf.publicKey.encoded)` equals the expected pin, via `MessageDigest.isEqual` | `CertificateException` |

The ten minutes are a local constant: phones disagree about wall-clock time and a skewed clock must not read as an attack. The bootstrap connection on 47800 is the exception — the pin is not yet known there, so its `TrustManager` accepts the leaf, records the SPKI into a one-shot slot of that connection's immutable instance, and the `Hello` handler compares the slot to the transcript once the signature verifies. A mismatch closes the socket and marks the peer untrusted. Whether that slot mechanism survives every OEM's TLS stack is **validate in Stage 0**, together with whether every device in the matrix drives an `SSLSocket` server handshake from a Keystore `EC` key with `PURPOSE_SIGN`; the fallback is a software P-256 key in app-private storage — no weaker where it counts, since trust rides on the pin and the identity key — but it must be recorded as deliberate. Also confirm inbound sockets on 47801 under v1 `targetSdk` 36: under 37 the listener itself needs `ACCESS_LOCAL_NETWORK` ([`07-android-platform.md`](07-android-platform.md)).

---

## 2. Range serving

One handler, `RangeServer`, serves `GET|HEAD /v1/media/{mediaId}` and the sidecar routes. Parsing is strict, whitespace around `=` and the numbers excepted: a mis-read offset shows as corrupt video, not as an error. `HEAD` with a `Range` is answered as the plain `200` row, because clients probe total size that way.

| `Range` header | Result |
| --- | --- |
| absent | `200`, whole file |
| `bytes=a-b`, `a ≤ b`, `a < size` | `206`, `a` to `min(b, size−1)` |
| `bytes=a-b`, `b ≥ size` | `206`, clamped to `size−1` |
| `bytes=a-`, `a < size` | `206`, `a` to `size−1` |
| `bytes=a-`, `a ≥ size` | `416` |
| `bytes=-n`, `0 < n < size` | `206`, last `n` bytes |
| `bytes=-n`, `n ≥ size` | `206`, whole file |
| `bytes=-0` | `416` |
| `bytes=a-b`, `a > b` | `400` |
| `bytes=-`, non-numeric or otherwise unparsable | `400` |
| two or more ranges (any comma) | `400` — multipart/byteranges is not implemented and ExoPlayer never asks |
| unit other than `bytes` | `416` per the contract; RFC 9110 would ignore the header and answer `200` |
| any `Range` on a zero-length file | `416`, `Content-Range: bytes */0` |

The response header set, exactly:

| Case | Status | Headers |
| --- | --- | --- |
| full body | `200` | `Content-Type` (sniffed, §7), `Content-Length: <size>`, `Accept-Ranges: bytes`, `ETag: "<mediaId>"`, `Cache-Control: no-store` |
| partial | `206` | the above plus `Content-Range: bytes a-b/<size>`, `Content-Length: b−a+1` |
| unsatisfiable | `416` | `Content-Range: bytes */<size>`, `Content-Length: 0`, `Accept-Ranges: bytes`, `ETag` |
| multi-range, malformed | `400` | `Content-Length: 0` |
| no token, unknown token, token bound to another media or viewer | `401` | `Content-Length: 0` |
| token past expiry | `401` | `Content-Length: 0`, `X-CM-Reason: TOKEN_EXPIRED` |
| valid token, grant or file gone | `403` | `Content-Type: text/plain`, `Content-Length`, body = the `ReasonCode` name |

Never sent: `Server` (no version disclosure), `WWW-Authenticate` (OkHttp would hunt for a challenge scheme; the header we honour is `X-CM-Token`), `Last-Modified`, and any `Content-Encoding` — ranges address stored bytes, so compressing a `206` would falsify the offsets. `ETag` is the quoted `mediaId` and never changes; `If-Range` and `If-None-Match` are ignored. The sidecar routes need the token too and answer `text/vtt` with a `Content-Disposition` carrying the original subtitle name, or `image/jpeg`, both `no-store`.

- HTTP/1.1 only, ALPN advertises `http/1.1`: HTTP/2 buys nothing on a LAN and duplicates range semantics in a second code path. `keep-alive` is the normal case — one socket carries every range request of one playback until the player reopens at a new offset; `Connection: close` is honoured at once, and an idle socket is closed on a local idle timeout — the contract names none, so see Contract deltas.
- **Per-peer cap** `MAX_SOCKETS_PER_PEER` = 4, enforced twice: by remote address before a token exists, then by `viewerDeviceId` after it does, because a device can appear under two addresses after a DHCP renewal. A fifth socket completes TCP/TLS, then closes with no response and a counter bump; a correct viewer holds at most two, the old request plus one a seek opened.

`FileChannel.transferTo` is the licensed fast path and exactly what the relay uses: its client is a plain `SocketChannel`, so the kernel moves file pages to the wire without the bytes entering the JVM heap. The TLS listener cannot use it, and this document will not pretend otherwise: `transferTo` needs a `WritableByteChannel` and a TLS socket is not one — every byte must cross the record layer to be encrypted. So: a preallocated **direct** `ByteBuffer` per connection (64 KiB), `fileChannel.read(buffer, position)` → flip → TLS-wrap → write. No per-chunk `ByteArray` and no per-chunk heap copy; the cost is CPU per byte, unavoidable and measurable.

- `transferTo(position, count, …)` is position-based and does not move the channel pointer, so one `FileChannel` per open file serves three streams without a `position()` race; where a provider makes that awkward, take a `dup()`-ed descriptor per stream.
- `OwnedMediaStore.openForRead(mediaId)` returns the only handle the socket layer sees: a `ReadHandle` over a `ParcelFileDescriptor`, so no path, URI or filename crosses it (R1). A provider that cannot do positioned reads cannot serve ranges — detect at scan time and do not share it. **Validate in Stage 0:** whether Ktor CIO can be fed from a direct `ByteBuffer` without materialising a `ByteArray`, or whether the listener should be an `SSLEngine` loop; if neither lands, a reused 64 KiB `ByteArray` per connection is acceptable, since the cost is allocation churn and not correctness.

---

## 3. The `moov` placement problem

An MP4 needs its `moov` atom — sample tables, track headers, durations — before one frame decodes. Downloads are usually cut down with `moov` first; some recorders and raw camera or disc copies put it **after** `mdat`, and then nothing in the first bytes says where a sample is.

`Mp4Extractor` reads box headers from the front, meets `mdat`, and must get past a payload it will not use: it advances the input position beyond the box, which over a seekable `DataSource` can become a `DataSpec` open at the tail — one extra request returning a few kilobytes of `moov`, after which every seek target is known from the sample table and playback starts. Two behaviours are possible in Media3 1.11.x and only measurement distinguishes them: advance the position (a reopen, tens of milliseconds) or read-and-discard through `mdat` (which would download the file before the first frame). **Validate in Stage 0** with an instrumented test against a known `moov`-at-tail file plus the server's request log: two requests and a few kilobytes before `onRenderedFirstFrame` means the fast path.

| Cost | What the user sees |
| --- | --- |
| one extra round trip before the first frame | a slightly longer spinner, tens of ms on a LAN |
| `mdat` length 0 ("to end of file") cannot be skipped by size | treat as pathological: flag the title (§3.1) and let it be slow |
| the first request is at a distant offset and cannot ride the head prefetch | one extra socket briefly, which §2 allows |

The app cannot rewrite the file: the SAF grant is read access and rewriting was never requested; a 3.6 GB file means reading and writing 3.6 GB on the device that is already the busiest one, an hour of I/O, and a window where a power loss leaves a half-written copy of the user's only version. It would also modify a library we treat as read-only input. The same objection kills a faststart duplicate, which doubles storage for files nobody may want.

### 3.1 What we do instead

Accept it, and make the cost legible. `Hasher` already reads the first 1 MiB (`QUICK_HASH_EDGE_BYTES`), so scan that window for a `moov` before the first `mdat` and record `slow_start` locally — UI only, no wire field, no new message. While buffering such a title the status line reads "Preparing this file…" with a 15 s first-frame timeout instead of 8 s, progress reported from the player's own buffered position rather than a determinate bar (there is no honest denominator), and the library adds one quiet secondary line: "This file starts slowly. Re-muxing it on a computer fixes it." — dismissible per title. Nothing is refused and nothing is sent to anyone: a slow file is not an error.

---

## 4. Token model

`StreamOpen(media_id, resume_at_ms, purpose)` travels on the control socket, never on the media port. The owner's `TokenTable` mints 32 random bytes (base64url, no padding) and answers `StreamOpened(media_id, stream_token, expires_at_epoch_ms, reason, max_concurrent)`. Checks before minting, in `02-control-protocol.md`'s order: trusted (`NOT_TRUSTED`), current grant table permits this `mediaId` for this device (`NOT_PERMITTED`), under the stream ceiling and the file still readable (`BUSY`, `MEDIA_UNAVAILABLE`). Nothing is minted on a refusal.

`TokenTable` is a `ConcurrentHashMap<token, StreamGrant>` plus four indexes, never on disk.

| Field | Purpose |
| --- | --- |
| `token` | map key; compared on decoded bytes with `MessageDigest.isEqual` |
| `mediaId`, `viewerDeviceId`, `purpose`, `relayId` | the binding; any mismatch is `401`; `relayId` is set only for `EXTERNAL_RELAY` and is the only value an external player ever sees |
| `expiresAtEpochMs` | minted at `now + STREAM_TOKEN_TTL_MS` (120 s) |
| `bytesSent`, `openSockets`, `lastKbps`, `closeReason` | `StreamStats` and §10; the last is set on revocation so the `403` body can name it |

Indexes `byViewer`, `byMedia`, `byViewerAndMedia`, `byRelay` make revocation a lookup. The triple is a **scope, not a unique key**: `StreamOpen` always mints a new token, because one viewer legitimately holds three for the same title (§6). A deduplicating table would merge three independent positions into one stream — the bug S3 exists to prevent. A token is **reusable** — every range request of one playback presents the same one, and a seek needs no new token because it is not bound to a byte offset — and **not transferable**: another device gets `401`, and so does the right device for another `mediaId`. TTL is `STREAM_TOKEN_TTL_MS` = 120 s, long enough for a seek storm, short enough that a leaked token dies fast. The viewer renews through `StreamTokenRenew` once less than `STREAM_TOKEN_RENEW_AT_MS` = 60 s remains; the owner re-checks permission and extends the *same* row. Renewal rides the control socket, so no stream outlives control by more than 120 s — `CONTROL_LOST` is a notice, not a kill, and reconnect lands inside that window. Parallel requests share one renewal behind a per-token `Mutex`, so three ranges cannot emit three `StreamTokenRenew`.

| Event | Table action | Viewer learns it by |
| --- | --- | --- |
| `StreamClosed`, either direction | row removed | its own close, then `401` |
| `StreamKick` (M2) | row removed, `closeReason` set | the kick, then `403` + body |
| `ShareRevoke`, grant narrowed or edited | rows in `byMedia ∩ byViewer` removed | `403` + `PERMISSION_REVOKED` |
| `TrustRevoked` for a device | rows in `byViewer` removed, control socket dropped | nothing arrives; next request is `401` |
| stop-all, low-battery stop (M2/M3) | table cleared | `StreamKick` per token, then `403` |
| process death (crash, OEM kill, force stop) | empty on next start | `401`, no `X-CM-Reason` |
| TTL passes unrenewed | row kept until `now > expiresAtEpochMs` | `401` + `X-CM-Reason: TOKEN_EXPIRED` |

That last distinction is a rule: **a bare `401` means start over** (`StreamOpen` again, which re-checks permission) and `401` + `TOKEN_EXPIRED` means renew and retry once. Confusing them yields a player renewing a token the source no longer has, forever.

The token never appears in a URL because a URI ends up where we do not control it: `MediaItem` dumps in bug reports, `MediaSession` metadata any app holding a `MediaController` can read (so the token would reach a lock screen or a head unit), `HttpDataSource` exception text, verbose logcat, and screenshots of a debug overlay. Header values pass one interceptor that redacts them and nothing else formats them. External players need a URL, so they get `relayId` — meaningless off the device.

---

## 5. Player integration

The stack is `ExoPlayer` → `DefaultMediaSourceFactory(context, TokenDataSource.Factory)` → `TokenDataSource` → `OkHttpDataSource.Factory(pinnedClient)` → the pinned `OkHttpClient`. `TokenDataSource` adds `X-CM-Token`, handles the `401` path and counts bytes; it is a `DataSource` wrapper rather than a `ResolvingDataSource` because it must see `open()`'s status, which a resolver cannot. There is one `pinnedClient` per (peer, control-link generation), with `Dispatcher.maxRequestsPerHost` set to `MAX_SOCKETS_PER_PEER` so the client cannot trip the server's own cap. Passing an explicit `DataSource.Factory` means no default HTTP stack can be substituted, and `exoplayer-hls`/`exoplayer-dash` are absent from the classpath so a manifest URL cannot play by accident.

**Progressive HTTP only.** No transcoder means no renditions, so a manifest over one 8 Mbps variant is a slower way to say "range requests"; HLS needs segments and segments mean rewriting the file (§3); adaptive switching solves a problem this LAN does not have. The consequence is accepted: a file whose bitrate exceeds the link is not watchable here, and the UI says so (§10) instead of pretending to degrade.

**How a seek works.** There is no seek on the wire. `player.seekTo(n)` makes `ProgressiveMediaPeriod` close the current `DataSpec` and open a new one at the offset the sample table gives, so `TokenDataSource.open` sees a new position and sends `Range: bytes=N-` on the same token, usually on a fresh socket while the old closes. Both sides are built for it: the server never invalidates a token because a connection closed, and the player routes the resulting `401` through the ordinary renew-and-retry path. While the user drags, the player applies `SeekParameters.CLOSEST_SYNC` so each preview lands on a keyframe and costs one small request; on release the exact seek follows.

| `DefaultLoadControl` | Value | Why |
| --- | --- | --- |
| `bufferForPlaybackMs` | 500 | first frame matters more than depth on a LAN |
| `minBufferMs` | 2000 | matches `BUFFER_GATE_AHEAD_MS`, so a room member is ready when buffered |
| `maxBufferMs` | 20000 | 20 MB per stream at 8 Mbps; three must stay affordable |

Local tuning values, not protocol constants; `bufferForPlaybackAfterRebufferMs` is 1500 so one re-buffer never needs two seconds. Load errors use `DefaultLoadErrorHandlingPolicy` with three retries and backoff, because the common failures are transient; `X-CM-Reason: TOKEN_EXPIRED` is not a load error and is handled before the policy sees it. **Subtitles** are always served as WebVTT, so the player needs no format decision: one `MediaItem.SubtitleConfiguration` per entry of `CatalogEntry.subtitles`, URI `"$base/v1/media/$mediaId/subs/$index"`, `setMimeType(MimeTypes.TEXT_VTT)`, `setLanguage`, `setLabel`, `setId(index)`, and `C.SELECTION_FLAG_DEFAULT` when the owner marked a default. `index` is the owner's stable ordinal. Selection uses `TrackSelectionParameters.setPreferredTextLanguage(...)` with `setSelectUndeterminedTextLanguage(false)`; the sheet overrides with `setTrackSelectionOverrides`, which is local UI state that never leaves the device.

**Audio tracks** cannot be chosen from the catalog: `CatalogEntry.audio` is advisory and the real tracks exist only after `moov` is parsed, so the sheet is populated from `onTracksChanged` and a choice is applied with `DefaultTrackSelector.setSelectionOverride(groupIndex, groups, override)` for the audio group's index in `currentTracks`. Default is the first track matching the device locale, else the first; the choice is remembered per `mediaId` locally. Switching is a decoder restart — same token, same socket, no server involvement.

### 5.1 The exact `TOKEN_EXPIRED` behaviour

```mermaid
sequenceDiagram
    participant D as TokenDataSource
    participant B as StreamBroker
    participant S as Media server
    D->>S: open, X-CM-Token
    S-->>D: 401 TOKEN_EXPIRED
    D->>B: renew, single flight
    alt granted
        B-->>D: new expiry
        D->>S: retry the same DataSpec, once
        S-->>D: 206
    else refused or offline
        D-->>D: propagate to the player
    end
```

1. Renew only on `401` **with** `X-CM-Reason: TOKEN_EXPIRED`. A bare `401` is a dead token: `StreamBroker` does a full `StreamOpen` instead, which is not counted as the retry. One retry per `open()`, ever; a second `401` propagates. The retry re-sends the identical `DataSpec`, so the requested offset survives — renewal never moves position.
2. On failure the player surfaces `ReasonCode.TOKEN_EXPIRED` with `NoticeCode.SOURCE_LEFT` and `ActionHint.RETRY` (rationale in Contract deltas), and local `PlaybackHistory` keeps the position so Retry resumes. If renewal failed because permission changed, the notice is `ACCESS_REMOVED` and there is no Retry button.

---

## 6. Concurrent streams

| Case | What happens | Limited by |
| --- | --- | --- |
| one player, many seeks | one token, one row, many opens at different offsets | `MAX_SOCKETS_PER_PEER` |
| one viewer, three positions of one file | three `StreamOpen`s, three tokens, three `byViewerAndMedia` rows | `MAX_STREAMS_PER_SOURCE` |
| three viewers, one file, three positions | three tokens across three `byMedia` rows, offsets independent | `MAX_STREAMS_PER_SOURCE` |
| three files from one source | three tokens, three `FileChannel`s, three sockets | `MAX_STREAMS_PER_SOURCE` |
| source plays a title locally while serving it | reads the file directly, not over HTTP | not counted |

`MAX_STREAMS_PER_SOURCE` = 4 by default, owner-adjustable 1–8 (M3, §9), counted in live rows so a seek storm never consumes slots. `MAX_SOCKETS_PER_PEER` = 4 is per viewer device, by address and then by `viewerDeviceId`. `MAX_PEERS` = 16 bounds the control mesh, not the media port. Nothing serialises across streams: one read path per file, one writer coroutine per socket, one mutex per row; a wedged socket closes itself on write timeout and cannot stall another, which is what makes "other streams continue" true. `bytes_sent` is per row so §10 can tell one struggling stream from three healthy ones — a total-only counter would hide the failure the sharing panel exists to expose.

---

## 7. Formats and codecs (P4, P5)

`mediaId` hides the filename (R1), so the server sniffs on the first request per `(mediaId, size_bytes)` and caches it:

| Signature | Container | `Content-Type` |
| --- | --- | --- |
| `ftyp` at offset 4 | MP4 / MOV | `video/mp4` |
| `1A 45 DF A3`, DocType `matroska` | MKV | `video/x-matroska` |
| `1A 45 DF A3`, DocType `webm` | WebM | `video/webm` |
| `0x47` every 188 bytes | MPEG-TS | `video/mp2t` |
| anything else | unknown | not offered for playback |

The viewer needs this before it can build a `MediaItem`, since the URI has no extension for `DefaultMediaSourceFactory` to infer from: `MediaEndpoint.specFor(grant)` does a token-gated `HEAD` and returns `MediaSpec(contentType, size)`, and the player calls `setMimeType(...)`. Extension filters still *find* candidates at scan time, but every candidate is confirmed by sniffing — a `.mkv` that is really an MP4 is common and plays better declared as `video/mp4`.

"Depends on hardware" is operational, not vague: H.264 8-bit is universal on Android 10+, HEVC Main10 common but not universal, AV1 decode only on newer SoCs, 10-bit H.264 effectively never. `MediaCodecList`/`MediaCodecSelector` answers for the device in hand, the answer changes with a system update, so it is asked rather than assumed and any cache is keyed by build fingerprint. The catalog cannot answer it for the viewer — `CatalogEntry` has no codec field and `Capabilities.codecs` is advisory — so the unsupported case is detected **at open time**, from the player: `TYPE_DECODER_ERROR`/`TYPE_RENDERER` with a `DecoderException` or a `MediaCodec` init failure means this track cannot be decoded here. That is a normal path, not a bug. Fallback: (1) offer another track in the same sheet — the other video track if there is one, or another audio track, since a file with a fine picture and E-AC-3 audio is often fixed by switching; (2) in Solo only, offer the external player (§8), which may ship its own decoders; (3) otherwise the exact copy is

> **This phone cannot play this video** — `{title}` uses HEVC Main 10, which this phone's decoder does not support. · Open in another player (VLC or MX Player) · Choose this title from another phone · Back

with `ReasonCode.UNSUPPORTED_CODEC`, `NoticeCode.NONE` (the player screen owns the message; the notice catalogue has no codec code — see Contract deltas) and `ActionHint.CHOOSE_ANOTHER_SOURCE`. The same card serves an unusable audio track, with an audio-specific first line, because "cannot play" is the wrong sentence for a file whose picture is fine.

---

## 8. The loopback relay for external players (T6)

VLC and MX Player will not accept a self-signed certificate and cannot send `X-CM-Token`, so the app proxies over loopback and hands the player a URL meaningful only inside this device:

```
http://127.0.0.1:<ephemeral>/r/<relayId>/media.mp4
http://127.0.0.1:<ephemeral>/r/<relayId>/subs/<index>.vtt
```

Plain HTTP because there is no network in the path — the connection never leaves the device, `ACCESS_LOCAL_NETWORK` exempts loopback, and nothing needs trusting. The listener binds `127.0.0.1` on port 0 and refuses anything arriving on another interface before parsing the path. The path carries `relayId`, not the token, because players keep URLs in history, resume databases and "recently played"; `media.mp4` is a fixed literal for the same reason (R1) and because several players decide from the extension whether to try at all. `Content-Type` is accurate, which is what VLC and MX Player actually use; a player that trusts the extension will treat an MKV as an MP4 and fail — a documented risk of this shape, not something fixable without inventing a second route.

**Lifetime** is a normal row with `purpose = EXTERNAL_RELAY` and a `relayId`, minted by the same `StreamOpen` so every trust, grant, ceiling and file check applies, dying when the token dies: expiry, `StreamKick`, a permission change, a trust change, stop-all, the battery rule, process death. The difference is who renews: the external player cannot, so `core:relay` renews its own token on the `STREAM_TOKEN_RENEW_AT_MS` schedule while it serves. That keeps a two-hour film watchable without pretending the TTL is absent — a relay whose app is gone is a dead socket, not a live credential. If renewal fails the relay closes open responses and posts `ACCESS_REMOVED`, "Playback in VLC stopped: access to this title was removed."

| From the player | Relay |
| --- | --- |
| `GET`/`HEAD` with `Range` | forwarded verbatim: pinned HTTPS to the peer, or an in-process `RangeServer` call when the file is local |
| `200`/`206`/`416` | status copied with `Content-Range`, `Content-Length`, `Content-Type`, `ETag`, `Accept-Ranges` |
| `401` from the source | never forwarded: renew, retry once, then `503` and stop |
| bytes transferred | counted into the same `bytes_sent`, so the panel sees external playback |

The relay resolves through the same `StreamBroker` + `MediaEndpoint` pair the in-app player uses, so there is one token path and one range path in the app; a local file does not loop through TLS on 47801, because encrypting a loopback hop to ourselves buys nothing. **Subtitles** are converted SRT → WebVTT by `SubtitleConverter` as the media contract requires: strip cue numbers, `,` → `.` in timings, normalise `HH:MM:SS.mmm`, prepend `WEBVTT`, drop a BOM, and decode a legacy single-byte charset to UTF-8 when the bytes are not valid UTF-8. WebVTT passes through unchanged. ASS/SSA is not offered in v1: flattening its styling to plain cues changes what the viewer sees without saying so, and the endpoint returns `text/vtt` for every index. Unknown indices return `404`.

**What is verifiably broken.** An external player is a black box: no intent or API accepts "start at host-clock instant T", none reports its position back, none reports buffering state we could gate on. No shared clock, no position telemetry, no readiness signal — the three inputs [`05-room-sync.md`](05-room-sync.md) needs. Together playback with an external player is impossible, not merely unimplemented, and the UI says so:

- In a room, "Open in another player" is disabled with the reason inline: "Watching together needs CineMesh's own player."
- Starting an external player and then joining sends `RoomLeave` for that device with `ReasonCode.NOT_PERMITTED`; the member list marks it "playing outside CineMesh".
- Position is not recorded to `PlaybackHistory` (S4) from an external player because we never see it: "Playback position is not saved for external players."

---

## 9. Owner controls (M2, M3)

Every row is a local action plus wire messages, and every revocation goes through the token table, because that table is what the media port consults on each request (R2).

| Action | Wire | Token table | Viewer sees |
| --- | --- | --- | --- |
| Stop one stream (M2) | `StreamKick(token, PERMISSION_REVOKED)` | row removed, `closeReason` set; its responses close after the current 64 KiB chunk | player error → `ACCESS_REMOVED`, "Access to this title was removed."; buffered seconds still play |
| Remove a person (M2) | `TrustRevoked(device_id, PERMISSION_REVOKED)` to everyone, plus `StreamKick` per token | all rows in `byViewer` removed; grants naming the device dropped; control socket closed | `ACCESS_REMOVED` + `OPEN_DEVICES`; a reconnect gets `NOT_TRUSTED` |
| Stop all sharing (M2) | `ShareRevoke(all media_ids, device_ids = empty)`, one `StreamKick` per token, `Availability` not accepting | table cleared | `ACCESS_REMOVED` per stream; the title leaves every grid |
| Lower the ceiling (M3) | none; local setting advertised in `Capabilities.max_streams` and `StreamOpened.max_concurrent` | unchanged; enforced in the `StreamOpen` handler | live streams continue; new opens get `StreamOpened(BUSY)` and `STREAM_LIMIT` |
| Low-battery stop (M3) | `StreamKick(token, LOW_BATTERY)` per token, `Telemetry.serving = false`, `Availability` not accepting | cleared once, on the edge | `BATTERY_STOP`, "Sharing stopped to save battery." |

A truncated `206` body is a protocol violation — it lies about `Content-Length` — so the server writes the current chunk, then closes, and the player reports an unexpected EOF rather than a short last frame. The battery rule: trigger when `Telemetry.battery_pct <= LOW_BATTERY_STOP_PCT` (15, owner-editable) **and** `charging = false`; `battery_pct` 255 means unknown and disables it. Evaluate on each `TELEMETRY_INTERVAL_MS` tick but act on the edge only, clearing the table once per crossing. Charging suppresses the stop, and plugging in mid-film does not resurrect killed streams — the user starts again, one tap, unambiguous. The rule never touches the source's own local playback; it stops only what leaves the device. `LOW_BATTERY` is distinct from `PERMISSION_REVOKED` so the notice can be `BATTERY_STOP` with its own next step.

---

## 9.1 What is wired, as of this build

Sections 1–9 describe the design. This is the part that exists in code and was measured on two
physical devices on one Wi-Fi — a motorola edge 60 pro (API 37) serving and a Realme Pad RMP2103
(API 30) watching.

**The catalogue is a join on the grant table.** `grantedOwnedRows()` reads `owned_media` joined
against `owned_grant` for `GROUP`/`DEVICES` scope, so an un-granted title cannot be described to a
peer even by mistake. With one title pinned private the phone logged
`catalog: sent 70 titles` for `share: 70 of 71 titles visible to the group`; hiding another sent 69.
The receiving phone logged `catalog: 69 titles from 4n6e7w` and its grid said `16 of 69 titles`
inside a search — the number the sender chose, not a number it guessed.

**The exchange is two messages each way.**

| Direction | Message | What the code does |
| --- | --- | --- |
| viewer → owner | `CatalogRequest` | on link-up, and after any change the owner made |
| owner → viewer | `CatalogPage` | built from the granted rows, one transaction on arrival (`replaceRemoteCatalog`), then `onLibraryChanged()` |
| viewer → owner | `StreamOpen(mediaId, resumeAtMs, purpose)` | waits up to 8 s for the answer, on IO |
| owner → viewer | `StreamOpened(streamToken)` | after `grantAllows(mediaId, peer)`, the row lookup and a lazy start of `MediaServer` |

A refusal is the absence of a token, never a token with a flag: `stream: refused …` on the owner, one
sentence on the viewer, and the tap does nothing else.

**The viewer builds the URL from the link, not from a stored address.** `ControlPeer.remoteHost` is
the socket's own peer address, so the media port is reached on the phone that just answered. The
stored address is a fallback — and it has to be parsed as the JSON array the column documents, a bug
that produced `https://[]:47801` and an `Invalid authority field` in ExoPlayer on the first run.

**Renewal is the ordinary path.** `STREAM_TOKEN_TTL_MS` is 120 s and a film runs 23 minutes, so the
pinned `DataSource` asks for a new token from the loader thread when the server answers `401` with
`TOKEN_EXPIRED`; `renewBlocking` is a bounded `runBlocking` on that thread, never on the UI thread.

**Withdrawing cuts the bytes, not just the row.** `PeerStreaming.withdraw()` calls
`TokenTable.revokeForMedia`, which is why the measured sequence is one log line and an immediate stop:

```
stream: stopped 1 live stream(s) after a withdraw
catalog: sent 69 titles to CineMesh on RMP2103
share: 69 of 71 titles visible to the group
```

**Two things had to be repaired to get there, and both are enforcements working on the wrong input.**
Trust is anchored in the pairing keys and lives with the pairing code, so the database's `peer_trust`
mirror is now written from the trust store on every change and once at launch: without it `GROUP`
grants resolve against an empty table (every stream refused as untrusted) and `v_source` joins
nothing (the viewer's grid stays empty while the catalogue sits in the database). And a remote row's
`device` parent is now created by `replaceRemoteCatalog` inside its own transaction, because trust can
land a beat after the first page and a foreign key must not make a phone's library depend on which
thread wrote first.

**What the bench could and could not prove.** The bytes flow: `serve: media 206` on the owner,
`Playing from CineMesh on motorola edge 60 pro` in the viewer's player, a known duration, a working
scrub bar. Decoding is a device capability, and the pad is the honest negative case — every title in
that library is HEVC 10-bit, and the pad's renderer reports
`format_supported=NO_EXCEEDS_CAPABILITIES`, so the player shows:

> This phone's decoder can't handle this file — 10-bit HEVC is the usual reason. It still plays on
> the phone that owns it. (`ERROR_CODE_DECODING_FAILED`)

That sentence is the whole of §11's codec row made visible, and the next step it names is true: the
same title plays on the phone that owns it. A codec hint in `CatalogEntry` would let the viewer be
told before it asks for a token; that is a `Follow-up` in
[ADR-0019](adr/0019-watching-a-peers-file.md), not a claim this build can make.

---

## 10. Capacity and measurement

Average bitrate is derivable without a new field: `kbps = size_bytes × 8000 / duration_ms`. A stream costs `Mbps × 450 MB` per hour, and uplink cost is the sum over live streams.

| Content | Typical average | 30 min | 3 concurrent |
| --- | --- | --- | --- |
| 1080p H.264 | 8 Mbps | 1.8 GB | 24 Mbps |
| 1080p HEVC | 4 Mbps | 0.9 GB | 12 Mbps |
| 4K HEVC | 20 Mbps | 4.5 GB | 60 Mbps — not achievable here |

Per stream, budget the file's average plus ~20 % for peaks. On 2.4 GHz 802.11n 1×1, sustained TCP goodput in a room with other networks present lands well under the PHY rate, so three 1080p H.264 streams is the honest edge of a ceiling of 4 — which is why the ceiling is a setting and the panel shows throughput, not only a "3/4" badge.

Measure what the app controls, not the radio: `WifiManager`'s link speed is a PHY rate rather than goodput, is restricted differently across versions, and needs location-adjacent permissions. Per row, `bytesSent` is monotonic; every `TELEMETRY_INTERVAL_MS` (2 s) the owner takes `kbps = (bytes_n − bytes_{n−1}) × 8 / (1000 × Δs)` and emits `StreamStats(token, bytes_sent, kbps, buffer_ms)`, where `buffer_ms` is the viewer's reported buffer — `RoomReady.buffered_until_ms` in a room, the player's own periodic report in Solo. Deltas, not totals: a cumulative counter cannot tell "just started" from "stalled six seconds". The panel shows per-stream kbps beside the required bitrate so the diagnosis is visible — 2.1 against 8 is congestion, 8 against 8 with a starved viewer is a client problem.

| Observation | Threshold | Effect |
| --- | --- | --- |
| `kbps` below 0.9 × required for 3 samples (~6 s) | per stream | mark `Degraded`, hint on the panel, do not stop it |
| `buffer_ms` under `BUFFER_GATE_AHEAD_MS` ÷ 2 and not rising for 10 s | per stream | viewer shows `BUFFER_STARVED`, "The network is too slow for this video.", `ActionHint.RETRY` |
| a `StreamOpen` would exceed `MAX_STREAMS_PER_SOURCE` | per source | `BUSY`, `STREAM_LIMIT`, "This phone is already sending as many streams as it allows." |

The remedy is text, not a code: "Move closer to the phone sharing the video, or turn on its hotspot." **No transcoding in v1.** Not because `MediaCodec` is hard to call, but because the source is already the busiest device and a real-time 1080p encode is a core it does not have spare; the battery rule exists to stop exactly that drain; every extra rendition multiplies the uplink that is the actual constraint; and encoder availability and quality vary per device, so the feature would work on some phones and silently not on others. The honest consequence, stated rather than hidden: **we ship the bytes as they are on disk.** A file too large for the link is unwatchable here, and the answer is a smaller file, another phone's copy, or an external player — not a lower quality tier that does not exist.

---

## 11. Failure matrix

Each row ends in a `NoticeCode` and `ActionHint` because R8 requires it; resume positions come from local `PlaybackHistory` (S4) and `StreamOpen.resume_at_ms`. Two rules cut across the table: the viewer never retries a `403`, and never retries a bare `401` as if it were an expiry (§4) — both loops exist in the wild and both end in a hot radio and no picture.

| Failure | Detected by | `ReasonCode` | Notice / hint | Resume |
| --- | --- | --- | --- | --- |
| network drops mid-stream | socket error, then discovery | `NETWORK_LOST` | `NETWORK_LOST` / `OPEN_DEVICES` | halts at the last rendered position; on rejoin `StreamOpen(resume_at_ms)`; buffered seconds still play |
| source screen locked, OEM kills it | media socket reset, control timeout `PEER_TIMEOUT_MS` | `SOURCE_OFFLINE` | `SOURCE_LEFT` / `RETRY` | table died with the process, so the next request is a bare `401`: full reopen, which fails until it returns |
| SAF grant withdrawn | `openForRead` throws on the next request | `MEDIA_UNAVAILABLE` | `ACCESS_REMOVED` / `OPEN_STORAGE_SETTINGS` | none until re-granted; the owner stops advertising it in `Availability` |
| file deleted mid-play | not-found on reopen, or `403` | `MEDIA_UNAVAILABLE` | `ACCESS_REMOVED` / `CHOOSE_ANOTHER_SOURCE` | none; the entry leaves the catalog at the owner's next scan |
| disk read error mid-body | `IOException` after headers were sent | `MEDIA_UNAVAILABLE` | `ACCESS_REMOVED` / `RETRY` | loader retries up to 3×; the connection is closed rather than completed short; three failures at the same offsets mark the file locally unhealthy and drop it from `Availability` |
| thermal throttle (`Telemetry.thermal ≥ SERIOUS`) | own thermal listener | `BUSY` on new opens | `STREAM_LIMIT` / `RETRY` | live streams are not killed — throttled throughput starves them into `BUFFER_STARVED`; opens are refused until `thermal ≤ FAIR`, and at `CRITICAL` the panel warns "This phone is hot" |
| token expired, renewal failed | `401` + `TOKEN_EXPIRED` twice | `TOKEN_EXPIRED` | `SOURCE_LEFT` / `RETRY` | retry reopens at `resume_at_ms` |
| permission removed while playing | `403`, body `PERMISSION_REVOKED` | `PERMISSION_REVOKED` | `ACCESS_REMOVED` / `OPEN_DEVICES` | none; Retry is absent on purpose |
| unsupported track | `TYPE_DECODER_ERROR` from the player | `UNSUPPORTED_CODEC` | `NONE` (player copy) / `CHOOSE_ANOTHER_SOURCE` | another track, or the external player in Solo (§7) |

---

## 12. Test plan

Prerequisites: two paired phones, one shared title, `TOK` from a `StreamOpened` in a debug build, `MID` the `mediaId`. `curl -k` is legitimate here because it exercises server behaviour, not trust — it is exactly the unmodified client of §1.1. Pin enforcement is asserted separately, with the pinned `OkHttpClient` and a deliberately wrong pin.

```bash
B=https://192.168.1.23:47801/v1/media/$MID; H="X-CM-Token: $TOK"
SIZE=$(curl -ksI -H "$H" $B | awk '/[Cc]ontent-[Ll]ength/{print $2}' | tr -d '\r')
curl -ksI -H "$H" $B                                   # 200, Accept-Ranges, ETag
curl -ks -H "$H" -o /tmp/full.bin -w '%{http_code} %{size_download}\n' $B
curl -ks -H "$H" -r 100-199 $B -D - -o /dev/null       # 206, bytes 100-199/SIZE, len 100
curl -ks -H "$H" -r 1000-  $B -o /dev/null -w '%{size_download}\n'   # SIZE-1000
curl -ks -H "$H" -r -512   $B -o /dev/null -w '%{size_download}\n'   # 512
```

| Unhappy path | Expect |
| --- | --- |
| `-r 999999999-` | `416`, `Content-Range: bytes */SIZE`, empty body |
| `-H 'Range: bytes=0-99,200-299'` | `400` |
| `-H 'Range: bytes=200-100'` and `-H 'Range: bytes=-'` | `400` |
| `-H 'Range: items=0-9'` | `416` |
| no `X-CM-Token`, or a well-formed bogus token | `401`, no body |
| valid `$TOK` against a different `$MID` | `401` |
| wait 121 s without renewal, then `-r 0-0` | `401` + `X-CM-Reason: TOKEN_EXPIRED` |
| source revokes the grant, then `-r 0-0` | `403`, body `PERMISSION_REVOKED` |
| `.../subs/0` and `.../subs/999` | `200 text/vtt` starting `WEBVTT`; `404` |
| full download vs `sha256sum` of the original | identical |
| two `curl --parallel` on one token, then five from one address | both `206` and independent; of five, the fifth closes with no response and four survive |

**Seek storm.** 300 seeks at random offsets over 3 minutes on a live token, at most two sockets at a time, crossing at least two renewal windows. Record p50/p95/p99 time-to-first-byte, any `5xx`, any `416` at a valid offset, sockets per peer over time (peak ≤ 4, never climbing), renewals per minute (about one, never one per seek), and whether the player surfaced an error. Assert that a seek inside a renewal window does not emit a doubled `StreamTokenRenew`.

**Three-stream soak.** Three viewers on one 1080p H.264 file for 30 minutes, one seeking every 90 s, source screen off for the last 10 minutes, one viewer killed at minute 20 and restarted. Record per minute: `bytes_sent` per token and derived kbps against the required bitrate (§10); buffer ahead per viewer; battery %, charging and `thermal`; sockets per peer, token count, renewals; dropped frames, jank and `onRenderedFirstFrame` latency; whether the process and foreground service survived the screen-off window; PSS/RSS and GC pauses on both sides. Pass criteria: sustained ≥ 0.95 × required bitrate for ≥ 99 % of samples; no `5xx`; no unexplained token; the service survives a 10-minute screen-off on every OEM in the matrix — this is the test that fails on aggressive OEMs, and the failure is a platform finding to record per device, not a bug to paper over; `thermal` never above `FAIR` at the rated ceiling.

## Contract deltas — reconciled

Every gap below is closed in [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).
Numbering kept so that references in the body still resolve.

| # | Gap | Resolved as |
| --- | --- | --- |
| 1 | socket and first-byte timeouts absent | `MEDIA_SOCKET_IDLE_TIMEOUT_MS` 30000, `FIRST_FRAME_TIMEOUT_MS` 15000, §7 |
| 2 | `SubtitleInfo` and `TrackInfo` undefined | §4.8 |
| 3 | no notices for codec, missing file, dead token, owner stop | 13 `UNSUPPORTED_CODEC`, 14 `MEDIA_UNAVAILABLE`, 15 `STREAM_RENEW_FAILED`, 16 `STREAM_STOPPED` |
| 4 | a kick cannot be told from a revocation | `ReasonCode` 22 `STREAM_STOPPED`, plus `StreamKick` field `3 detail` |
| 5 | socket cap and sidecar errors unstated | §5: `429` with `X-CM-Reason: SOCKET_LIMIT`; sidecars answer `200` or `404` and never `403` of their own |
| 6 | `StreamStats` cadence unspecified | every `TELEMETRY_INTERVAL_MS`, §5 |
