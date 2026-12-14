# 06 — Security model and threat analysis

**Scope:** who can attack a CineMesh group, what they get if they win, and the mechanism that stops
them. Names, tags, reason codes and constants come from
[`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); module ownership
from [`01-module-map.md`](01-module-map.md). Nothing is redefined here.

Five claims carry the model; the rest argues for one or admits it fails. *Validate in Stage 0* marks
platform behaviour this design needs but has not proven on a device.

1. **Trust is a public key.** A key change is a new device; an address change is nothing (`R3`).
2. **Trust is not access.** Access is a grant-table row, re-checked per request (`R2`, `R4`).
3. **The pin is signed.** `tlsSpkiSha256` arrives inside a transcript signed by the identity key.
4. **Nothing leaves unless a human granted it,** and only to a phone that proved the key it claims.
5. **No internet.** No analytics, no crash reporting, no DNS, no cloud (`R9`).

## 1. Assets and what a compromise costs

| Asset | Where it lives | Why sensitive | Cost |
| --- | --- | --- | --- |
| Media files | The user's SAF trees; never copied | It is the content | Unauthorised viewing. No attribution, no post-hoc revocation, no way to learn it happened |
| Library metadata | `CineMeshDatabase` on the owner; merged cache on viewers | *Which titles exist on whose phone* is a statement about taste, language, region, religion, income | Social and legal exposure from filenames alone, with no video ever played |
| `quickHash` per file | With catalog entries at granted peers | A content fingerprint matchable offline against any list an attacker holds | Links a library to an outside catalogue without moving a byte of video |
| Playback history | Owner-side database only (`S4`) | Strongest behavioural signal in the app: what, when, how far, how often | Inference about habits, sleep, household, health, politics. The only asset with no legitimate network path, so any leak is a bug |
| Posters and merged view | `core:library` cache, `PosterReply`, viewer caches | Confirm in one image what a filename suggested; aggregate other people's metadata | One compromised phone exposes the metadata of everyone it trusted |
| `identityKey`, `tlsSpkiSha256` private keys | Keystore, one each, via `core:crypto` | The identity key signs pairing transcripts; the TLS key terminates the pinned session | Impersonation of a device its peer believes revoked; man-in-the-middle inside a trusted pair |
| The phones | — | Sole copy of all of the above | Total. No server to revoke, no audit log, no administrator |

Content is the *least* interesting asset: a film is recoverable by revoking a grant, a catalog merge is not.

## 2. Adversaries

| Adversary | Concrete capability | Mitigation | Residual |
| --- | --- | --- | --- |
| **Untrusted device on the LAN** | Sees mDNS, connects to `:47800` and `:47801`, sends arbitrary protobuf and HTTP | No session without a valid `identity_sig` over the transcript; trust set deny-by-default; no token without a grant check; `/v1/health` leaks a stream count only | Presence is observable: it learns a group exists and its `deviceId`s |
| **Trusted, then revoked** | What it had: stored pin, cached catalog, a live `streamToken` | Owner drops its tokens and socket on revocation; every HTTP request re-checks the current grant table, so a live token dies within one request (`R2`) | Keeps cached metadata forever; cross-pair window in §2.2 |
| **Holder of a leaked QR ticket** | The ticket: `groupId`, host pin, `joinSecret`, expiry | Single use, dies at `QR_TICKET_TTL_MS`; `JoinProof` needs a signature over `CM-JOIN ‖ join_secret ‖ nonce ‖ joiner_pub ‖ host_pub`; a human confirms `sas`; `PAIRING_MAX_ATTEMPTS` bounds guessing | A leaked ticket plus a live attacker is a *candidate*, not a member. A human who confirms an uncompared SAS admits them |
| **Another app on the same phone** | `MediaProjection` capture of player and ticket screen; notification listener reading titles | `FLAG_SECURE` on the ticket and SAS screens; no ticket material in notifications; no token in any notification, log or file | Player recording cannot be prevented (§7). Playback-notification titles are readable |
| **Hostile router or hotspot operator** | Observes, injects, spoofs DNS and mDNS, ARP-spoofs any pair, drops and rate-limits | TLS 1.3 with pinning; the pin is bound in a signed transcript; Keystore keys are non-exportable, so neither end of a spliced connection can be impersonated | Traffic analysis: sizes, timing, flow counts, `deviceId`s. Nothing beyond TLS |
| **Malicious app with accessibility privileges** | Reads every window, drives taps, presses the host's Approve button | **Out of scope**, per §2.1 | Everything visible on screen |

**2.1 Why the accessibility adversary is out of scope.** Such a service reads every window we draw,
taps our buttons and enumerates the grid, and there is no in-app defence: the OS lends it the user's
authority. Partial defences imply consent is trustworthy when it is not, so we detect nothing.

**2.2 The multi-pair window on revocation.** `TrustGranted` / `TrustRevoked` fan out per pair,
non-atomically, so a device A just revoked may still be trusted by B for a moment. Each grant table is its
own authority (`R4`), and `feature:devices` shows only *this phone's* view.

**2.3 The honest limit of fan-out.** A device is admitted by one pair comparing one SAS; everyone else
accepts `PeerInfo.identity_pub` and `PeerInfo.tls_spki_sha256` on that peer's word, with no comparison, so
trust is transitive and the group is as strong as its weakest admitting human — hence claim 2: a
vouched-in device sees nothing until an owner grants it a title.

## 3. Key management

### 3.1 The identity key

| Property | Value |
| --- | --- |
| Algorithm | EC P-256 ECDSA, Keystore, non-exportable, no `setUserAuthenticationRequired` |
| `deviceId` | Crockford base32 lowercase, unpadded: `SHA-256(identity public key)` truncated to 16 bytes |
| Signs | `Hello`/`HelloAck` over `CM-HELLO ‖ initiator_id ‖ responder_id ‖ initiator_spki ‖ responder_spki`; `JoinProof` over `CM-JOIN ‖ join_secret ‖ nonce ‖ joiner_pub ‖ host_pub` |

Those strings and their order are the contract's, character for character: one byte of whitespace or a
reordered field makes the signature unverifiable, and the failure looks exactly like a hostile peer.
Both SPKIs sit inside the transcript, so a signature is valid only in a TLS session using that pair of
certificates and a recorded `Hello` cannot be replayed against another.

### 3.2 The TLS key, the certificate, and rotation

| Property | Value |
| --- | --- |
| Key | EC P-256 in Keystore, non-exportable; one key and certificate serve 47800 and 47801 |
| Certificate | Self-signed, `SHA256withECDSA`, long validity so a clock-skewed peer does not reject it; re-issued on expiry, suspected compromise or invalidation. The SAN lists current LAN addresses so TLS stacks accept it, but peers do **not** verify hostname — the pin is the identity |
| Pin | `tlsSpkiSha256`: `SHA-256` of the DER `SubjectPublicKeyInfo`, raw 32 bytes |

Rotation is proven by the identity key, not by a CA and not by trust-on-first-use: the rotating device
sends `tls_spki_sha256` for the certificate it is *currently presenting* and signs the transcript with the
unchanged identity key. The peer accepts the new pin because the signature verifies against the
`PeerInfo.identity_pub` it holds and the transcript names the SPKI in use; a mismatched pin with an invalid
or absent signature closes the socket with `NOT_TRUSTED`, and the media port never falls back.

### 3.3 How the two keys relate

- `identity_pub` changed means a new `deviceId`, a new device, a new SAS and a new human decision — even
  with the same address, display name and history; `deviceId` changed under one `identity_pub` is a
  derivation bug, not a new device.
- The identity key signs the `Hello` transcript that carries `tls_spki_sha256`, so the pin is only ever a
  signed statement; a pin held without one is a hint, and is treated as one.
- No chain, and no reliance on Android key attestation (not verifiable off-Google, absent on many
  devices). The pin store is keyed by `deviceId`, never by address.

### 3.4 Keystore invalidation and device restore

The key can vanish unasked: factory reset, a restore carrying app data but not hardware keys, or
invalidation. *Validate in Stage 0* which of these invalidate a non-auth-bound P-256 entry, per OEM.

| Situation | Detection | Required behaviour |
| --- | --- | --- |
| Entry unreadable | `KeyStoreException` / `UnrecoverableKeyException` on first use | New identity key, new TLS key, new `deviceId`; keep media files and `mediaId`s, drop every pin and the trust mirror; `Notice` that this phone joins as a new device |
| Old peers see the new device | `identity_sig` fails against the stored `PeerInfo.identity_pub` | Close `NOT_TRUSTED`. No "this looks like the same phone" shortcut: that is a pin downgrade with a friendly dialog |
| DB present, keys lost | Derived `deviceId` differs from the stored one | Treat as a new installation: invalidate cached grants, re-grant nothing automatically |

### 3.5 Nothing is backed up

`android:allowBackup="false"`, data-extraction rules excluding everything, no cloud or `adb` backup, and no
key, grant or history export in v1. The cost, stated in settings rather than discovered: a new phone is a
new `deviceId`, so every group is rejoined by fresh QR, every grant re-issued, and history and posters are
gone — there is no server, account or ciphertext to restore from.

## 4. Transport security

| Item | Decision |
| --- | --- |
| Protocol, suites | TLS 1.3 on both ports at `TLS_MIN_VERSION`. TLS 1.2 only if a Stage 0 device forces it, with a note in `07-android-platform.md`. Suites: whatever Conscrypt offers for TLS 1.3 (`TLS_AES_128_GCM_SHA256`, `TLS_AES_256_GCM_SHA384`, `TLS_CHACHA20_POLY1305_SHA256`) — do not restrict the list, add no non-forward-secret suite. *Validate in Stage 0* that nothing negotiates below 1.3 |
| Trust anchor, validation | The pin bound to `deviceId`, checked by replacing `X509TrustManager` with a check on the SPKI digest of `X509Certificate.encoded`. No CA, no system trust store; `HostnameVerifier` returns true by design |
| Client authentication | None on the media port — `X-CM-Token` is the credential there (§6). On the control port the `Hello` signature authenticates the peer |

Pinning is forced by the deployment: there is no CA for a phone on a LAN. It means something only if the
pin is authentic, and there are three candidate sources.

| Source | Authenticity | Verdict |
| --- | --- | --- |
| mDNS TXT / `PeerInfo.addresses` | None: any LAN device may answer `_cinemesh._tcp` with any content, faster than the real one | **Never** a pin source |
| `tls_spki_sha256` in a signed `Hello`/`HelloAck` | Unforgeable without the Keystore key | Pin source for a known `deviceId` |
| The QR ticket, on first contact | Physical proximity — the camera read the host's screen | Pin source for a peer not yet trusted |

The discovery record is a routing hint — address, port, display name — and nothing else.

```mermaid
sequenceDiagram
    participant A as A (dialer, lower deviceId)
    participant B as B (listener)
    A->>B: TCP connect :47800, TLS 1.3 ClientHello
    B-->>A: Certificate (self-signed, SPKI_b)
    Note over A: trusted B: compare with stored pin.<br/>unknown: proceed, the signature decides.<br/>mismatch: proceed to the signature only.
    A->>B: Hello(device_id_A, SPKI_a, caps, identity_sig_A)
    Note over B: verify sig_A over "CM-HELLO" ‖ id_A ‖ id_B ‖ SPKI_a ‖ SPKI_b
    B-->>A: HelloAck(device_id_B, SPKI_b, caps, identity_sig_B)
    Note over A: verify sig_B over the same transcript, roles swapped.<br/>only now commit SPKI_b as the pin for id_B.
```

**Failure mode if the signed transcript is skipped.** Two builds fail here and neither crashes.
(i) *Pin from the discovery record:* an attacker advertises the group's `deviceId`s at its own address,
the client pins the attacker's SPKI, receives a catalog the attacker controls and streams bytes the
attacker chooses — and never checks the fake peer's signature against the real key, so nothing fails and
the title list looks right; with `quickHash` matching, a fake entry can claim to be a known file.
(ii) *Pin checked on the control port only:* the attacker need only win the address, since the media
port carries all the content and no identity. Both are silent in production, with no log line, and both
are the highest-value bug class in the system (item 1 in §12).

## 5. Authorisation

`GrantTable` in `core:library`, mirrored read-only into `core:domain` for the UI, is the single
authority, queried at request time by the media server, broker and catalog assembly; the trust set
decides only whether a socket may exist.

| # | Check | Source | Failure |
| --- | --- | --- | --- |
| 1 | TLS 1.3 up; presented SPKI equals the pin bound to the claimed `deviceId` | pin store | close, `NOT_TRUSTED` |
| 2 | `identity_sig` verifies over the session transcript | `PeerInfo.identity_pub` | close, `NOT_TRUSTED` |
| 3 | Peer is in the trust set | trust table | `NOT_TRUSTED` |
| 4 | A grant for this `mediaId` has a scope covering this `deviceId` | `GrantTable`, current | `NOT_PERMITTED`; a live stream also gets `StreamClosed(PERMISSION_REVOKED)` |
| 5 | Token valid, unexpired, bound to (`mediaId`, viewer, source) | `TokenTable` | `401` missing/invalid; `403` `NOT_PERMITTED`; `401` + `X-CM-Reason: TOKEN_EXPIRED` |
| 6 | Limits: `MAX_STREAMS_PER_SOURCE`, `MAX_SOCKETS_PER_PEER`, battery above `LOW_BATTERY_STOP_PCT` | counters | `BUSY` / `LOW_BATTERY` |

Checks 1–3 run once per control socket; 4–6 run on **every** media request, which is what makes `R2`
true and why the server never holds a resolved permission across requests.

| `GrantScope` | Covers | Trap |
| --- | --- | --- |
| `GROUP` | Every device in the trust set **at request time**, including devices admitted later | A phone admitted next month sees the title with no new decision; `feature:library` must say so at the tap |
| `DEVICES` | Only the listed `device_ids` | A revoked device re-admitted later has a new `deviceId` and inherits nothing — correct, and surfaced as "grant again" |

`ShareGrant` with `scope = UNSPECIFIED` grants nothing. `ShareRevoke` with empty `device_ids` removes
the grant for everyone. `PermissionSnapshot` replaces the mirror whole; an older `grants_version` is
discarded.

| Event | Enforced at | Enforcement latency | Bound on peer *display* convergence |
| --- | --- | --- | --- |
| `ShareRevoke`, peer connected | Owner's `GrantTable`; next HTTP request | Immediate — the next range request is `403` | One ordered control frame, tens of ms |
| `ShareRevoke`, peer disconnected | Owner's `GrantTable` | Immediate at the owner | `PEER_TIMEOUT_MS` 5000 + `RECONNECT_BACKOFF_MS` cap 8000 + `CONNECT_TIMEOUT_MS` 5000 ⇒ **≤ 18 s**, then `PermissionSnapshot` |
| `TrustRevoked` | Owner drops that peer's socket and every token bound to it | Immediate at the owner | Same 18 s worst case, per pair (§2.2) |
| Token expiry / process death | `TokenTable`, memory only | At `expires_at_epoch_ms` / immediately | Viewer gets `401` and re-opens |

18 s is the number to write into test expectations; the contract has no grant re-publication constant.

**A token narrows, never widens.** A token for A does not permit B, a second viewer's stream, or any
request after a `ShareRevoke`, and never substitutes for check 4 — it proves only that check 4 passed
recently.

## 6. Stream tokens and the relay

`streamToken` is 32 random bytes, base64url unpadded, and it is a **bearer** credential: whoever presents
it on `:47801` gets the bytes. Not signed, not bound to a source address, not a session — tolerable only
because of lifetime and binding.

| Property | Value | Consequence |
| --- | --- | --- |
| TTL | `STREAM_TOKEN_TTL_MS` 120000 | A leaked token has a two-minute window that starts at minting, not at leaking |
| Renewal | Viewer renews at `STREAM_TOKEN_RENEW_AT_MS` 60000 remaining via `StreamTokenRenew`; the owner re-runs checks 3–6 before answering `StreamOpened` | Streams outlive one token and the owner gets a refusal opportunity every two minutes |
| Binding | (`mediaId`, viewer `deviceId`, source `deviceId`), re-derived per request; `StreamPurpose` recorded | Enforced in `TokenTable`; `EXTERNAL_RELAY` also gates the relay's lifetime |
| Sockets | One token may back up to `MAX_SOCKETS_PER_PEER` 4 sockets | Seeking opens before closing; the token is not per-socket |
| Death | `StreamClosed`, `StreamKick`, expiry, `ShareRevoke`, `TrustRevoked`, process death; never written to disk, logged or notified | Immediate, per the contract — anything else turns a two-minute leak into a permanent one |

### 6.1 Loopback is safe, anything else is not

The relay exists because VLC and MX Player will not trust a self-signed certificate. It answers
`http://127.0.0.1:<ephemeral>/r/<relayId>/media.mp4` in plain HTTP and refuses every non-loopback
interface.

| On `127.0.0.1` | On any other interface |
| --- | --- |
| Plaintext never crosses a wire | Plaintext crosses the air, readable by the hotspot operator and every LAN device |
| The only reachable attackers are other apps on this phone, already inside the device boundary | Every LAN device is an attacker, with no token, no TLS and no identity |
| `relayId` is 8 Crockford characters (40 bits) — weak, but guessing needs local code execution within a `STREAM_TOKEN_TTL_MS` window | A 40-bit path value over the LAN is an unauthenticated download link |
| The URL is handed to one player, which gets exactly the stream it was shown | The URL becomes a shareable capability for the film, live until the process dies |

`relayId` is 640× weaker than `streamToken` and is defensible only because the listener is unreachable
off-device and Android has no per-app loopback isolation; a token on relay requests would not help, since
the same app can scan the port. A third-party player handed the URL becomes part of the trust boundary —
it can save the stream — so `EXTERNAL_RELAY` is Solo-only (`T6`).

### 6.2 What leaks when the device is compromised

| Compromised state | What the attacker gets |
| --- | --- |
| App sandbox readable (root, extracted data) | Live tokens in heap, pin store, grant table, SAF URIs, history. Revocation is the only remedy and cannot recall copied files |
| Keystore usable but not extractable | Active impersonation of this `deviceId` until a peer revokes it; the identity cannot be cloned to a second device |
| Relay port only | Exactly what it is serving, for the current token's life |
| A log file only | Nothing secret by design: `msg_id`s, `deviceId`s, reason codes, byte counts. Titles may appear in debug builds (§8) |

## 7. Data at rest and on screen

| Store | Contents | At rest | Decision |
| --- | --- | --- | --- |
| `CineMeshDatabase` (Room) | `mediaId`, title, kind, season/episode, duration, size, `quickHash`, subtitle and track lists, grants, trust mirror, history, poster cache | Unencrypted, app-private, inside Android file-based encryption | Accepted — §7.1 |
| History table | `mediaId`, position, last played | Same database | Accepted; encrypt first if an at-rest threat ever appears |
| Media files | The films | Wherever the user put them under SAF; never copied or moved | Out of our control; we make no claim about it |
| Pins, trust set, tokens | Pin store and mirror in the DB; tokens in memory | Unencrypted / volatile | Tokens are never persisted |

**7.1 Why the database is not encrypted at rest.** The threat it would address is an attacker reading
app-private files on an unlocked or rooted device — who can also open the films, enumerate them through
SAF and screenshot the UI, so ciphertext would hide a title list while the content stands open. On a
locked device, file-based encryption already covers all of `/data`. A database key would have to live in
the Keystore, inheriting the invalidation hazard of §3.4 and converting "your lock screen was reset" into
"your library is unreadable". We accept plaintext app-private storage and keep the claim narrow: **metadata
never leaves the device except to a granted, identity-verified peer, and confidentiality against
device-level compromise is not claimed.**

| Surface | Protection | Why |
| --- | --- | --- |
| QR ticket, `sas` confirmation | `FLAG_SECURE` | The ticket carries `joinSecret`; a screenshot is a leaked ticket. *Validate in Stage 0* that it blocks `MediaProjection` on API 36/37 |
| Player surface | **None** | Would break PiP, screenshots of your own library and casting, and protect nothing: the content is a local file the user owns, not DRM (§10) |

**Screen recording of playback cannot be prevented.** A second app capturing the screen is a documented
Android capability, a camera defeats any software control, and a modified OS defeats the flag.

## 8. Privacy footprint

| Data | Leaves the device? | To whom, under what condition |
| --- | --- | --- |
| Media bytes | Yes | The granted viewer, over pinned TLS, while a token for that `mediaId` is live; never through a third phone |
| Titles, season/episode, duration, size, `quickHash`, poster JPEGs, `mediaId` | Yes | Peers granted that `mediaId`; the catalog is assembled from grants, so an ungranted peer gets an empty one. `quickHash` is required by matching (`L5`); `mediaId` is random and never derived from a path (`R1`) |
| `deviceId`, display name, `Capabilities`, `Telemetry` | Yes | Trusted peers, plus `deviceId` on the LAN via mDNS — a stable, linkable pseudonym for the key's lifetime |
| Playback history, resume position | **No** | No message, no field, no api |
| Stream position inside a room | Yes | Room members, while the room exists — progress, scoped to a session the user started |
| Analytics, crash reports, attribution, ad ID, contacts, location, telephony, `ANDROID_ID` | **No** | No such SDK, none read; the dependency list is the enforcement, plus an egress test (§12) |
| Any DNS query, any NTP or time service | **No** | Peers are addressed by IP literal; mDNS is multicast on the wire, not a resolver query; Coil registers the local fetcher only; clock sync is in-band `Ping`/`Pong` |

Manifest permissions and why each exists: `INTERNET` (any socket, LAN included, needs it),
`ACCESS_NETWORK_STATE`, `CHANGE_WIFI_MULTICAST_STATE` (mDNS), `ACCESS_LOCAL_NETWORK` from `targetSdk` 37,
`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`. Nothing else: no
`READ_MEDIA_VIDEO`, no storage permission — SAF tree selection grants exactly the folders the user picked.

Notification and log content: the service notification carries a count ("Sharing 2 titles · 1 phone
watching"), never a title, token or peer name. The media-style notification in `feature:player` does show
the title, because it is the transport control — deliberate, and readable by any notification listener.
Logs carry `deviceId`s, `msg_id`s, `ReasonCode`s and byte counts, never titles, filenames, SAF paths,
tokens or keys; release logging is off unless enabled in settings, size-capped and app-private.

## 9. Play Store and policy surface

| Item | Position |
| --- | --- |
| `ACCESS_LOCAL_NETWORK` | The app's whole function is local-network traffic in both directions, so the permission and its Play Console declaration are unavoidable at `targetSdk` 37. v1 targets 36 (implicit access, ADR-0006); `compileSdk` 37 is needed to reference it. The declaration says what is true: streaming to phones on the same Wi-Fi, no server. The runtime request is wired and surfaced through `Notice` `PERMISSION_NEEDED_LOCAL_NETWORK` before it becomes mandatory, so the target move does not silently break the app |
| Foreground service type | `connectedDevice` with `FOREGROUND_SERVICE_CONNECTED_DEVICE` plus `CHANGE_WIFI_MULTICAST_STATE` as the matching permission (also required for mDNS). Justification: the service holds a socket a peer dials and a multicast listener that answers discovery — device-connection work. Not `dataSync` or `mediaProcessing`, which are capped at 6 h per 24 h on Android 15+; sharing must outlast a film |
| "No download in v1" | No export, no save-to-device, no write permission, no stream file picker, so the app does not function as a file-transfer utility — the classification that draws the most scrutiny |
| File-sharing scrutiny | Real: a LAN app moving video between phones can be read as a distribution tool. The listing stays factual — playback of files already on the user's own device, to devices they personally paired; no search, no catalogue, no URLs, no accounts, no downloading, no content identification. Expect review questions and answer with the manifest and the absence of egress (§8) |
| Not applied for | No `MediaDrm`, no privileged permissions, no `QUERY_ALL_PACKAGES` (the external-player check is an explicit intent probe), no accessibility service, no VPN service |

## 10. What we deliberately do not build

| Not built | Why, in one line |
| --- | --- |
| DRM bypass or key extraction | We only read what the user's own storage layer already permits; circumvention would change the app's legal category and cannot be made safe on a LAN |
| Content identification against online databases | Needs an internet service, an account, and a per-title query that leaks the library — all three excluded by the product's premise |
| Peer-to-peer over the internet | Needs NAT traversal, rendezvous and a server, i.e. an account, a DNS name and a permanent correlation point, and it dissolves the "same Wi-Fi" framing that makes the trust model explicable |
| Remote wipe | No server to issue it and nothing it could reach; a wipe message from a peer is remote code execution dressed as a feature, and the remedy is revocation (§5) |

## 11. Residual risks

| # | Risk | Likelihood | Impact | Status | What to watch |
| --- | --- | --- | --- | --- | --- |
| 1 | Trust fan-out admits a device no human at *this* phone compared (§2.3) | Medium | Medium | Accepted | Any UI implying group-wide safety; grants defaulting to `GROUP` |
| 2 | A device revoked by A still streams from a member that trusts it (§2.2) | Medium | Low | Accepted | Divergence between trust views; failed `TrustRevoked` processing |
| 3 | A leaked `streamToken` is usable from any LAN address for up to 120 s | Low | Medium | Accepted, bounded by TTL | Tokens in logs, notifications or bug text |
| 4 | Screen recording of playback | High | Low | Accepted, documented | Nothing technical; keep the settings sentence |
| 5 | Hostile hotspot operator performs traffic analysis (sizes, timing, `deviceId`s) | Medium | Low | Accepted | Whether discovery TXT records carry more than necessary |
| 6 | Merged metadata exposes the whole group through one phone | Medium | High | Accepted | Whether a `GROUP` grant is one tap; whether posters survive a revoke in cache |
| 7 | An accessibility service or rooted OS defeats every in-app control | Low | High | Out of scope (§2.1) | Any feature that assumes a clean screen |
| 8 | Keystore invalidation silently changes `deviceId`, stranding users | Medium | Medium | Mitigated with an explicit notice; frequency unmeasured | Stage 0 measurement on target OEMs |
| 9 | A build pins from discovery, or skips media-port verification (§4) | Low if tested, catastrophic if not | High | Mitigated by §12 item 1 | Any new `TrustManager` or media client |
| 10 | Parser bugs: oversized `CatalogPage`, huge varints, deep `oneof` nesting | Medium | Medium | Mitigated by a frame ceiling and §12 item 6 | Allocation size before parse |
| 11 | `/v1/health` reveals presence and stream counts to any LAN host | Certain | Low | Accepted | Whether it ever grows a field |
| 12 | Media files stay readable on the owner's storage after revocation, and metadata is plaintext at rest on a compromised device (§7.1) | Certain | High | Accepted — no revocation recalls a file | Say it in the UI at first grant |

## 12. Stage 0 / Stage 3 security review checklist

Items 1, 2, 3, 6 and 7 are release blockers.

| # | Test | Setup | Expected observation |
| --- | --- | --- | --- |
| 1 | **Pin mismatch** | Two paired phones; re-issue one phone's TLS certificate (new SPKI, same identity key). Separately, mutate a stored pin | Socket closes `NOT_TRUSTED` unless `identity_sig` verifies over a transcript naming the new SPKI, in which case the pin is replaced. The media port refuses with the old pin and serves no bytes |
| 2 | **Replayed ticket** | Capture a ticket, pair, present the same ticket again; replay captured `JoinHello`/`JoinProof` into a fresh socket | `PAIRING_EXPIRED`; the replayed proof fails the nonce check → `PAIRING_REJECTED`; `PAIRING_MAX_ATTEMPTS` enforced per device per 10 min |
| 3 | **Revoked device with a live token** | Stream to C, then `ShareRevoke` on the owner mid-playback | Next range request `403` with a body reason; the owner sends `StreamClosed`/`StreamKick` `PERMISSION_REVOKED`; playback stops within one request of buffer; no token for C remains |
| 4 | **Wrong transcript** | Hand-built `Hello` with `identity_sig` over swapped roles; over another session's SPKIs; over a reordered field; over the correct bytes minus one | The first three close with `NOT_TRUSTED`; only the correct one proceeds; the control plane shows no peer |
| 5 | **Downgrade attempt** | Peer advertising `proto_min` 2 / `proto_max` 3; a peer offering TLS 1.2 only; a `Hello` with an unknown body tag | `VERSION_UNSUPPORTED`, no session, no TLS 1.2 fallback unless configured; unknown tag ignored, logged once, socket stays open (`R7`) |
| 6 | **Oversized frame** | Length prefix `0xFFFFFFFF`; a 512 KiB frame; a `CatalogPage` claiming 100 000 entries | Connection closed before allocation; peak allocation under the 256 KiB ceiling implied by `CATALOG_PAGE_SIZE`; no OOM, no ANR |
| 7 | **Token from another media id** | Token valid for A, then `GET /v1/media/B` with it; also another viewer's token and a token after `StreamClosed` | `403` `NOT_PERMITTED` while A still streams; foreign token `403`; closed token `401` |
| 8 | **Relay containment** | With a relay stream live, connect from a laptop to `wlan0`'s address and port; scan loopback ports from a second app | Both refused off the loopback path; the loopback URL works and dies with the token |
| 9 | **New `deviceId`** | Clear app data on one phone (new identity key), reconnect with the same address and display name | New `deviceId`, untrusted, and no prior grant or token applies |
| 10 | **Egress and an empty catalog** | Full session captured at the router in release config; separately pair a phone, grant nothing and request the catalog | Traffic only to `:47800` and `:47801` of paired peers plus mDNS multicast — no DNS, no third-party endpoint (§8); the ungranted catalog is empty: no titles, no `quickHash`, no posters |

## Contract deltas — reconciled

Both gaps are closed in [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).

| # | Gap | Resolved as |
| --- | --- | --- |
| 1 | the frame ceiling had no name | `MAX_CONTROL_FRAME_BYTES` 262144, with the close-before-allocation rule, §7 |
| 2 | the identity key was said to sign room claims | §1 narrowed: it signs pairing transcripts only. Claims rest on the socket the peer proved itself on, plus `R5`, per `R11` |
