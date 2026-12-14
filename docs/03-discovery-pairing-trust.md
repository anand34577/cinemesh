# 03 — Discovery, group formation, pairing and trust
**Scope:** how phones find each other on one link, how a group forms, how two phones establish mutual trust with no server, and how trust survives address changes, revocation and disagreement. Names, tags, reason codes and constants come from [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); module boundaries from [`01-module-map.md`](01-module-map.md). Code: `core:discovery`, `core:pairing`, `core:crypto`; UI: `feature:devices` only. Requirements **C1–C5**. Facts not verifiable from SDK docs are marked **validate in Stage 0**.

## 1. Discovery
Discovery produces candidate `(address, port)` pairs for devices claiming to be CineMesh. It is never an identity check and never presence on its own.

### 1.1 Registration and TXT record
Service type `NSD_SERVICE_TYPE` = `_cinemesh._tcp` (lowercase, dot-terminated at registration), instance `CM-<deviceId>` (28 bytes, under the 63-byte label limit), port `CONTROL_PORT` = 47800, behind it the control listener on `0.0.0.0`. Keys are short — re-broadcast on every query and goodbye — and ASCII-only, because whether Android accepts non-ASCII TXT values differs by release and OEM (**validate in Stage 0**).

| Key | Req | Value | Why it is on the wire |
| --- | --- | --- | --- |
| `v` | yes | `1` | TXT schema version; an unknown value is ignored, never guessed at |
| `id` | yes | `deviceId`, 26 chars | matches a result to a trust row before any TLS is spent, and is the authoritative id — DNS-SD conflict resolution may rename the instance |
| `pm`/`px` | yes | `proto_min`/`proto_max` | discard a no-overlap result (R7) with no connection |
| `g` | yes | `groupId`, 13 chars, or `-` | separates "my group" from "someone else's group on this LAN" |
| `n` | no | display name, ASCII, ≤ 24 bytes | a label before first contact; the authoritative name arrives in `JoinHello`/`HelloAck` |
| `c` | no | caps bitmask: `1` serve_media, `2` host_room, `4` external_player | advisory hint before the peer is proven |
| `p` | yes | `47800` | a result advertising any other port is not probed |
Nothing else: no filenames, no counts, no secrets — mDNS reaches every device on the link, including a stranger's laptop. `g` reveals membership unavoidably, because that is what it is for; a `groupId` is a label, not a credential.

### 1.2 Browse lifecycle and the multicast lock
| Rule | Detail |
| --- | --- |
| when to browse | the Devices tab is visible, or the sharing service is `Hosting`/`Joined`; restart on every network change, because a browse bound to a vanished network object returns nothing forever |
| `onServiceFound`, `onServiceLost` | a find gives a name, not an address: resolve separately and cancel if the service vanishes. A loss is **not** authoritative — several stacks never deliver it for a phone that lost power — so presence comes from probes and heartbeats (§1.4, §1.5) |
| filter before the UI | drop our own `deviceId`, require a known `v`, `p == CONTROL_PORT`, proto overlap |
| multicast lock | `WifiManager.MulticastLock` (permission `CHANGE_WIFI_MULTICAST_STATE`) or the radio drops mDNS frames while the screen is off: one process-wide reference-counted lock, held exactly while a browse runs or the service is registered, released in `finally`. It keeps the chip awake, so it follows an active browse or group, never mere installation. Whether advertising alone needs it is device-dependent (**validate in Stage 0**). |
### 1.3 What a result gives, and what it must never be trusted for
A result gives addresses, the control port, a claimed `deviceId` and display name, a protocol range, capability hints and a `groupId`. None of it is proof.

| Never trusted for | Established instead by |
| --- | --- |
| identity, or the TLS pin (deliberately absent from TXT) | the pin inside an identity-signed `Hello`/`HelloAck`, or the pin in a ticket |
| that the device is trusted | a `peer` row committed by pairing (§6) |
| permissions or grants | the owner's permission table, re-read per request (R2, R4) |
| capability flags, liveness, or that it is CineMesh at all | `caps` in the signed `Hello`, then the probe (§1.4), then `PEER_TIMEOUT_MS` |
`id=P2 at 10.0.0.7` is a claim; the signed pin decides whether it was true.

### 1.4 The reachability probe
A short-timeout TLS connect to `:47800` that sends no application data (`core:discovery`, `Probe.kt`): connect under `PROBE_TIMEOUT_MS` → TLS 1.3 handshake with a recording, never-rejecting trust manager → `pin = SHA-256(leaf SPKI DER)`, compared when a pin is expected → `close_notify`.

| Decision | Reason |
| --- | --- |
| TLS, not a bare TCP connect | a TCP accept proves a listener, not a CineMesh one — a printer page or captive portal also accepts; one extra RTT rules them out |
| `PROBE_TIMEOUT_MS` = 1000 | 10–30× a healthy same-link RTT, short enough that a dead address does not visibly hold a row in `Connecting` |
| no client certificate | the probe is anonymous and leaks nothing about us; `Hello` is what proves identity |
| pin compared during the probe | so `Ready` can mean *verified reachable*, not merely *something answered* |
| one probe per `(deviceId, address)` per `PROBE_MIN_INTERVAL_MS` = 2000 | the browse loop cannot become a flood and a flapping result cannot cause a storm |
An inbound connection that never sends `Hello` closes after `HANDSHAKE_TIMEOUT_MS`, holds no peer slot (`MAX_PEERS` counts authenticated peers) and never counts against `PAIRING_MAX_ATTEMPTS`.

### 1.5 Presence model
| State | Entered when | Left when |
| --- | --- | --- |
| `Discovered` | a filtered result exists, no fresh probe or link | a probe or dial starts, the row is filtered out, or it ages past one refresh |
| `Connecting` | probe in flight, or (dialer) the dial in flight | success, or its deadline |
| `Ready` | pin verified by probe, or `Hello`/`HelloAck` completed | `PEER_TIMEOUT_MS` without a `Ping` reply, `Bye`, network change |
| `Degraded` / `Lost` | heartbeat late or media failing / socket closed, timeout, `NETWORK_LOST` | `Ready`, or a new probe or dial |
| `Untrusted` | a probe or `Hello` showed an identity not in the trust set, or a pin mismatch | pairing, or the candidate is dropped |
Both ends use the same three words and reach them differently, because only the lower `deviceId` dials (R6). The dialer goes `Discovered → Connecting` (dial; the probe is redundant because `Hello` proves more, sooner) `→ Ready`; the listener goes `Discovered → Connecting` (probe) `→ Ready`, because it must not dial yet still needs to know the peer is real. It feels instant because the row appears as `Discovered` on the frame after `onServiceFound` (≤ 16 ms), a probe or dial starts immediately, TLS 1.3 costs one RTT so `Ready` lands at 20–80 ms on a quiet 5 GHz link, and `Connecting` gives up at 1000 ms into a `Discovered` row with a retry; a 30 s foreground re-probe turns a goodbye-less departure into `Lost`. Perceived latency is mDNS, not us — Android's NSD stack batches callbacks and has been seen taking several hundred milliseconds on a busy 2.4 GHz channel (**validate in Stage 0**), so do not debounce on top and do not blank the list while resolving.

## 2. AP/client isolation (C3)
Client isolation ("AP isolation", "guest network") makes the access point drop traffic between associated clients while forwarding both to the internet: every phone online, none visible. No public Android API reports it, so the app infers it and says so.

| # | Signal | Reads as |
| --- | --- | --- |
| 1 | the browse returns **our own** instance | our own stack works: lock held, permission granted, receive path alive. It does not prove the AP forwards frames between clients — no single-device test can ([`07-android-platform.md`](07-android-platform.md) §5) — so it is the control that makes the rest diagnosable, not proof of health |
| 2 | `ACCESS_LOCAL_NETWORK` denied on a target-37 build | `LocalNetworkDenied`, a different problem with a different fix |
| 3 | zero results for 8 s with signal 1 true, Wi-Fi up, DHCP lease held | isolation, or the other phone is not advertising |
| 4 | typed `ip:port` connect **times out** rather than being refused | the link drops the host — the isolation signature |
| 5 | typed `ip:port` connect is **refused** | host reachable, nothing listening: that phone has no group |
| 6 | different SSIDs, one phone on cellular, one-way visibility | wrong network, or asymmetric filtering: guest SSID, band steering, VPN profile |
Signals 1 and 4 narrow a guess into a diagnosis. Location permission is never requested — reading the SSID would need it — so the app never reads the SSID and asks the user to compare network names on two screens.

| Case | What the app tells the user |
| --- | --- |
| **no devices appear at all** | signal 1 picks the story. Our own instance missing means it is *us*: multicast blocked, lock not held, an mDNS-dropping captive portal, or permission denied (`PERMISSION_NEEDED_LOCAL_NETWORK` + `OPEN_SETTINGS` when that is the cause). Our instance present and nothing else means isolation, or the other phone has not opened CineMesh — one screen answers both: check the other phone shows a group, then try a hotspot. |
| **one device appears, another does not** | asymmetry, not isolation → a checklist, not a retry: is CineMesh open on the missing phone with a group started (the only branch the app can answer: no result at all, so no `g`); do both show the same network name; is one on a 5 GHz-only SSID with a different VLAN. Then the hotspot offer. |
| isolation inferred (1, 3) | `ROUTER_ISOLATION` + `OPEN_DEVICES`: "Your router blocks phones from seeing each other. Try a hotspot.", followed by the §8 panel |
| Wi-Fi gone | `NETWORK_LOST` + `OPEN_DEVICES`: "Rejoin a group" |
Show a notice once per network, not once per browse cycle: store it against the current network identity (interface name plus gateway address, never the SSID) and re-arm on network change.

**Why the fix is a hotspot.** On the router the phones are clients and the AP's ACL is the obstacle, which the app cannot change. Run the hotspot on one phone and that phone *is* the AP: the others associate to it, traffic between them is bridged locally, and there is no upstream policy, guest VLAN or captive portal. Caveats in the same sheet of text: some OEM hotspots isolate clients too (**validate in Stage 0**); a shared hotspot costs cellular data unless it is local-only; and switching changes every address, which is a network change, not a re-pair (§7).

## 3. Group model
A **group** is a `groupId` plus the trust set that carries it — not a network, a server or a permission scope. It exists so the UI can say "these phones are mine" and so `scope = GROUP` grants name something.

| Concept | Representation | Lifetime |
| --- | --- | --- |
| group | `groupId`, 8 random bytes (13 Crockford chars) | **Start group** until **Leave group**; stored locally and in TXT `g` |
| trust set | `peer` rows (§6) | independent of the network; survives reboot and address changes |
| L2 network | whatever link is shared now | seconds to hours; irrelevant to membership |
**Start group**, in order, aborting before any QR is drawn if a step fails: allocate a `groupId`; ensure the identity key and TLS certificate exist; start both listeners in `service:sharing`; register the NSD service with TXT carrying that `groupId`; open a pairing ticket (§4) and render it. State becomes `Hosting`.

**Joined** means a `peer` row exists for the group's other phones and our TXT `g` equals the group's id. It says nothing about being connected: a joined phone that walks out of range is still joined, is not `Ready`, and appears as "Not on this network" with its last-known address.

**Two groups on one LAN.** Nothing special happens, by design: both advertise, both browse, `g` separates them. The UI shows one section for our group and, collapsed, "Other groups on this network" by name only. Those devices are never auto-joined, never sent a `Hello`, probed at most once, and shown as `Untrusted`; joining needs a ticket or code and an approval, like a stranger. They are listed because "I can see four phones but none are mine" is the most confusing state a user hits.

**Group host, network host, room host.** The phone that tapped *Start group* holds the ticket and admits devices; it does not coordinate rooms (that is the per-room elected host) and need not own the hotspot (§8). One phone usually holds all three. *Leave group* fans out `TrustRevoked` for every member, stops advertising, deletes the group row and returns to `Idle`; a phone that leaves silently just stops advertising, so others decay to `Lost` within `PEER_TIMEOUT_MS` and keep their rows — which makes re-joining one tap, not a re-pair.

## 4. The pairing ticket
The ticket is the only way to learn the host's pin and a `joinSecret` without a channel. It is a **versioned, length-prefixed binary payload in Crockford base32** — not a URL, not JSON, not a `cinemesh://` deep link. A deep link invites scanning with a generic camera app and leaks the secret to whatever handles it; uppercase base32 sits entirely inside QR alphanumeric mode (11 bits per 2 characters instead of 8); and length-prefixed TLVs let an old build skip a field it does not know.

### 4.1 Layout
A five-byte header — magic `0x43 0x4D` (ASCII `CM`), payload version `1`, payload kind `1` for a group ticket, flags `0`, TLV count — then TLVs of `tag` (1 byte), `len` (1 byte), value. Order is fixed but readers walk the TLVs, so a new tag is additive and an unknown version shows "update the app" instead of decoding.

| Tag | Len | Field | Why it is in the ticket |
| --- | --- | --- | --- |
| `0x01` | 26 | `hostDeviceId` (ASCII base32) | the joiner knows who it is pinning before connecting, and can label the screen |
| `0x02` | 65 | `hostIdentityPub`, uncompressed P-256 `04‖X‖Y` | anchors trust; `deviceId` must hash these bytes (delta D2) |
| `0x03` | 32 | `hostTlsSpkiSha256` | verified during the handshake; without it the join is trust-on-first-use |
| `0x04` | 8 | `joinSecretId` | lookup key for the pending ticket, safe in the clear |
| `0x05` | 32 | `joinSecret` | the bearer half of the proof, delivered only here |
| `0x06` | 8 | `groupId` | names the group on screen, prefills TXT `g` for the joiner |
| `0x07` | 8 | `issuedAtEpochMs` | diagnostics and clock-skew detection; never a security input |
| `0x08` | 8 | `expiresAtEpochMs` = issue + `QR_TICKET_TTL_MS` | refused by the joiner before dialling, and again by the host |
| `0x09` | 2 | `protoMin`, `protoMax` | a version mismatch shows on screen, not as a socket error |
| `0x0A` | ≤ 32 | `hostDisplayName`, UTF-8 | the join screen says whose group it is before the network is touched |
### 4.2 Size budget and lifetime
Fixed parts total **258 bytes worst case**, 228 with a short name. Base32 is 5 bits per character, so 258 bytes → **413 characters**: version 12 at error-correction level M with margin, version 14 at level Q. The ceiling is *one screen, one hand, no zoom* — about 430 characters at level M including the quiet zone — and a larger ticket is rejected at creation rather than drawn at a size nobody can scan. Encode uppercase, accept either case on decode, accept `I`/`L`→`1` and `O`→`0` per the contract's alphabet rule, and reject a payload whose `deviceId` does not hash to `hostIdentityPub`, whose expiry is more than 60 s past (clock slack), or whose magic or version is unknown.

| Rule | Value |
| --- | --- |
| lifetime | `QR_TICKET_TTL_MS` = 300000 |
| pending tickets | one per host; a new one invalidates the old `joinSecretId` |
| display, reissue | full-screen QR at maximum width, brightness raised, the 6-digit code beneath; reissued on reopening the screen, never on a timer while someone watches; revoked on screen exit |
| single use | consumed only by `JoinDecision(approved = true)` — a failed attempt that burned the ticket would make the 5-attempt budget (§9) unusable |
### 4.3 Manual fallback 1 — the 6-digit code (C2)
For when the host's screen cannot be scanned (broken camera, phone across the room, the host running the hotspot), normally combined with a typed address (§4.4).

| Item | Value |
| --- | --- |
| value | `SAS_DIGITS` = 6 decimal digits shown `123 456`, from a CSPRNG and **not** derived from `joinSecret`, so a photographed code reveals nothing about it; entropy 10⁶ ≈ 20 bits |
| delivered by | the host's screen, read aloud or typed by a human |
| sent in | `JoinProof`'s transcript in place of `join_secret`, with `JoinHello.join_secret_id` empty to select code mode (delta D5) |
| lifetime, rate limit | the ticket's; `PAIRING_MAX_ATTEMPTS` = 5 per 10 min per device, plus a per-source-address limit (delta D9) |
**What the code is for, given that a code alone never authorises.** It is a *weak out-of-band secret* proving the typist can see the host's screen, and nothing more. The host user must still tap **Approve** after seeing the joining device's signed name and address; both users must still compare the `sas` from `JoinDecision` (§5.3), and the joiner must recompute a match; and the SAS is what catches an active relay, because a relay produces two transcripts and therefore two SAS values. In QR mode the secret is 256 bits and the pin is pre-shared, so those human steps are belt and braces; in code mode they are load-bearing, and the host screen must read "These must match on both phones", never "Connected".

### 4.4 Manual fallback 2 — typed `ip:port` (C2)
Offered whenever discovery yields nothing for the peer: "Can't see your friend's phone?" in the join sheet, and as an edit action on a trusted peer whose addresses went stale.

| Field | Validation |
| --- | --- |
| address | IPv4 dotted quad, or IPv6 as `[addr]:port` (delta D12); loopback and link-local rejected |
| port | must equal `CONTROL_PORT`; anything else is refused with an explanation, not a timeout |
| reachability | the probe (§1.4) runs first, so a refusal says "nothing is listening on that phone" |
| trust | a typed address **never** establishes trust — it is only an address for a join that still needs a ticket, code or approval |
Typing one for a device already in the trust set is the C5 fallback: the probe verifies the pin, and if it matches the phone is `Ready` again with no pairing.

## 5. The join handshake
Four catalog messages on the control port over TLS 1.3, the joiner accepting any certificate until the pin is checked.

```mermaid
sequenceDiagram
    participant V as Joining phone
    participant H as Group host
    V->>H: TLS, leaf SPKI must equal the ticket pin
    V->>H: JoinHello(join_secret_id, device_id, identity_pub, tls_spki, name, proto range)
    H->>H: find the ticket, check attempts and proto overlap, hash identity_pub
    H->>V: JoinChallenge(nonce 32, host_identity_pub, host_tls_spki, host_device_id, group_id)
    V->>H: JoinProof(sig over the transcript in 5.1)
    H->>H: verify sig, compute SAS, show "P4 wants to join - 123 456"
    V->>V: compute SAS, show "Confirm 123 456 on the other phone"
    H->>V: JoinDecision(approved, sas, reason, peer)
    V->>V: recompute and compare sas, then commit the peer row
    H->>H: commit the peer row, TrustGranted to every trusted peer
```

| Step | Validates | On failure |
| --- | --- | --- |
| TLS | leaf SPKI equals the ticket's pin (QR mode) | abort before sending anything, "this code is for a different phone" |
| `JoinHello` | `join_secret_id` matches an open ticket with attempts left; `device_id` is 26 chars and not ours; `identity_pub` hashes to `device_id`; ranges overlap (R7) | `Bye(VERSION_UNSUPPORTED)` or `Bye(NOT_TRUSTED)`, one attempt consumed |
| `JoinChallenge` | QR mode: host keys and pin equal the ticket's. Code mode: recorded, unverified. | abort as `PAIRING_REJECTED` |
| `JoinProof` | signature verifies with the joiner's `identity_pub`; secret matches the ticket's `joinSecret` (QR) or the on-screen code | `JoinDecision(approved=false, PAIRING_REJECTED)`, attempt consumed, host shows "attempt 3 of 5" |
| `JoinDecision` | `approved`; `sas` equals the locally computed value; `peer.identity_pub` equals what `JoinHello` showed; then commit | on mismatch do not commit; `PAIRING_REJECTED`, retry on a fresh ticket |
### 5.1 The signed transcripts, byte for byte
`JoinProof` signs with the joiner's identity key (`SHA256withECDSA`, DER signature — delta D3):

```
"CM-JOIN" (7 ASCII) ‖ join_secret (32, QR mode) | code (6 ASCII digits, code mode)
                    ‖ nonce (32, from JoinChallenge)
                    ‖ joiner_pub (65, uncompressed P-256) ‖ host_pub (65, from JoinChallenge)
```

201 bytes in QR mode, 175 in code mode. Both sides know the mode from `JoinHello.join_secret_id`, so it is unambiguous today, but the secret slot is the only variable-length member and that is exactly what breaks in a second implementation — hence delta D6, a one-byte mode tag. `Hello`/`HelloAck` sign, unchanged from the contract and restated because role order is where signers go wrong:

```
"CM-HELLO" (8) ‖ initiator_id (26 ASCII) ‖ responder_id (26 ASCII)
               ‖ initiator_spki (32) ‖ responder_spki (32)          = 124 bytes
```

All fields fixed width, so no separators; `HelloAck` signs the same bytes with roles swapped. A verification failure closes the socket rather than sending `Bye`, because a peer that cannot sign is not a peer.

### 5.2 SAS derivation
```
T   = the exact bytes JoinProof signs (§5.1)
sas = bigEndianUint32( SHA-256("CM-SAS" ‖ T)[0..4] ) mod 1_000_000, zero-padded to 6 digits
```

It includes the nonce, so a replayed old transcript yields a different value, and both public keys, so a relay produces a different value on each side — that mismatch *is* the detection. The host sends it in `JoinDecision.sas`; the joiner **recomputes and refuses to commit on a mismatch**, rather than displaying whatever arrived, which would make the field decorative.

### 5.3 Screens, timeouts, retries, cancellation
| Step | Joiner | Host |
| --- | --- | --- |
| decode | "Join *name*'s group?" with remaining minutes | "Pairing code ready · 4:12 remaining" |
| `JoinHello` | "Connecting…" | "P4 wants to join · 192.168.1.44", name from `JoinHello`, marked unverified |
| `JoinProof` sent | "Confirm on the other phone: **123 456**", large, no other controls | "Is this the same on their phone? **123 456**" with **Approve** / **Decline** |
| decision or failure | "Joined *group*. Found 3 phones." / the sentence from §2 or §10 with its `ActionHint` | "*P4* joined. 4 phones in the group." / attempt counter and reason |
The `123 456` grouping halves comparison errors in reading tests, and the host copy is a question so the tap is a decision, not a dismissal.

| Situation | Behaviour |
| --- | --- |
| TCP connect; each of the four exchanges | `CONNECT_TIMEOUT_MS` = 5000; `HANDSHAKE_TIMEOUT_MS` = 5000 send-to-response, `msg_id`/`reply_to` correlating so a late answer to a dead attempt is discarded |
| whole attempt | the four exchanges plus the human wait; the hard stop is the ticket's `expiresAtEpochMs`, at which the host answers `JoinDecision(approved=false, PAIRING_EXPIRED)` |
| transient socket failure | one immediate automatic retry on the same ticket; a second failure surfaces `RETRY` |
| joiner cancels | close the socket; the host abandons the attempt **without consuming it** and commits no row |
| decline, exhaustion, `MAX_PEERS` = 16 | `PAIRING_REJECTED`, then `RATE_LIMITED`, then `BUSY`; every decline counts as an attempt |
| the window closes with nobody there | the host answers `PAIRING_EXPIRED` — *not* `PAIRING_REJECTED` — and the joiner says "nobody answered on the other phone in time". A refusal and an absence are different events, and telling a person they were declined when nobody looked sends them hunting a disagreement that never happened |
| the host is on another screen | the prompt is not a Devices-tab secret: the app switches to Devices when a request arrives and announces it, because a question nobody sees is a question that expires |
Commit ordering is deliberate: the **host commits its `peer` row before sending `JoinDecision(approved=true)`**, and the joiner commits on receipt. A join that dies between those points leaves one side trusting and one not; §6.4 resolves it in favour of the refusing phone.

## 6. The trust store
### 6.1 Record
Trust is anchored in the identity key ([ADR-0005](adr/0005-trust-from-identity-keys.md)). One Room database (`CineMeshDatabase`, `core:library`), three tables read through one DAO by the transport, the permission table and the media server, so there is exactly one answer to "do I trust this device". Room rather than a file because grants are re-read per request (R2, R4) and an exported schema makes a migration bug visible in review.

| `peer` column | Type | Notes |
| --- | --- | --- |
| `device_id`, `identity_pub` | TEXT PK, BLOB | 26 Crockford chars; the 65-byte P-256 point never changes for a `device_id` — a different value is a bug or an attack, rejected and logged `KEY_CONFLICT` |
| `tls_spki_sha256` | BLOB | 32 bytes; **rotatable**, a new pin is accepted when it arrives inside an identity-signed `Hello` |
| `display_name`, `added_via` | TEXT, INTEGER | last name from a signed `Hello`, never TXT; `QR`, `CODE`, `ADDRESS` or `TRUSTGRANTED` for the "how do I know this phone" line |
| `trusted_epoch_ms`, `revoked_epoch_ms` | INTEGER, INTEGER NULL | admission wall clock, maximum wins on merge; tombstone that refuses any older grant (delta D7) |
| `group_id`, `last_seen_epoch_ms`, `permissions` | TEXT, INTEGER, BLOB | group at admission; last contact (display only); `DevicePermissions` (delta D8) |
`peer_address`: PK `(device_id, address)` with `last_ok_epoch_ms`, `fail_count` (reset on success, orders candidates in §7) and `iface` (the local interface that reached it); `address` is `ip:port`, IPv6 bracketed. `trust_event`: append-only audit of `epoch_ms`, `device_id`, `kind` (`GRANTED`, `REVOKED`, `PIN_ROTATED`, `KEY_CONFLICT`, `REFUSED_GRANT`), `reason`, `detail`.

### 6.2 How the set converges
Admission is the only place a row is created from the network; everything else is propagation.

1. The admitting host commits its row, then sends `TrustGranted(peer)` to **every already-trusted peer** over existing links — not to the newcomer.
2. Each receiver upserts: insert if unknown, else keep the maximum `trusted_epoch_ms` and refuse the write if `revoked_epoch_ms` is newer. It then dials the newcomer if it holds the lower `deviceId` (R6), completes `Hello`, and the two exchange `PeerList`.
3. `PeerList` answers every newly connected peer with the full set, as a **merge, not a replacement**: a phone is authoritative about its own trust opinions and about peers it admitted, not about the whole set. Union by `device_id`, maximum epoch, tombstones beat older grants.
4. A phone offline during an admission learns of it on its next connect, from `PeerList` or from a `TrustGranted` the admitting host retried.

Invariants to assert: no row is created by a `Hello` or a probe; `identity_pub` never changes for a `device_id`; every phone can reach every phone it believes it trusts.

### 6.3 Revocation, and the streams it cuts
Any trusted phone may revoke any peer it knows — "remove this person" is local, with no server to arbitrate. In order: write `revoked_epoch_ms` (tombstone, not delete, so a reappearance can be labelled "previously removed"); send `TrustRevoked(device_id, reason)` to every other trusted peer **excluding the revoked one**; close its socket with `Bye(NOT_TRUSTED)`; purge its `TokenTable` entries so every `streamToken` bound to it dies; drop it from room membership and the catalog merge. Receivers do the same and re-send the tombstone on their next connect to any peer whose `trusted_epoch_ms` predates it.

| Live stream affected | Effect | Codes |
| --- | --- | --- |
| revoked device was **watching our file** | token purged, the in-flight response cut at the next permission check, `StreamClosed(token, PERMISSION_REVOKED)` sent, its loopback relay destroyed | player shows `ACCESS_REMOVED` once the buffer drains; relay URL 404s immediately |
| revoked device was **our source** | playback dies when the buffer runs out; its catalog entries stay in the database but leave the merged view | `SOURCE_LEFT` locally; `NOT_TRUSTED` for anything it tries afterwards |
| a third phone has not heard yet | it keeps trusting until it does (§6.4) | — |
Revocation need not reach every phone to be effective: the revoking phone stops answering, and that is the only guarantee a serverless design can offer. Convergence turns "one phone stopped answering" into "the set agrees".

### 6.4 When two phones disagree
| Disagreement | Resolution |
| --- | --- |
| A trusts B, B does not trust A | the **refusing phone wins**: A's `Hello` gets `Bye(NOT_TRUSTED)`, A marks B `Untrusted`, keeps its own row (it may be right about an old admission) and offers "pair again", which needs a fresh ticket or code. Nothing re-establishes trust automatically. |
| A has a tombstone for C, B has a live grant | the tombstone wins locally: A refuses C's grant and keeps its socket closed; B still trusts C. Shown in the peer list rather than hidden, or the user cannot explain "P4 streams to P2 but not to me". |
| same `device_id`, different `identity_pub` | impossible by construction, so a corrupt row or a collision attempt: refuse, log `KEY_CONFLICT`, keep the existing row |
| same `device_id`, different pin or older epoch | expected and safe (reinstall, certificate rotation): accept a new pin that arrives inside a verified `Hello` and audit `PIN_ROTATED`; otherwise keep the maximum epoch |

## 7. Reconnect and address changes (C5)
A trusted phone reconnects without scanning because trust is anchored in `identity_pub` (R3) and the address is only a hint. The hint comes from, in order: an NSD result whose `id` matches a trusted peer; last-known addresses from `peer_address` and other peers' `PeerInfo.addresses`; a typed `ip:port` (§4.4), the only source that always works and never works automatically.

- On a network change, resolved addresses are dropped but cached `peer_address` rows are demoted to "unverified" — still worth a probe — and the reconnect timers restart at the first step. The dialer (lower `deviceId`) walks candidates with `RECONNECT_BACKOFF_MS` (500, 1000, 2000, 4000, 8000 cap): probe, and dial only when the pin verifies. The listener never dials; it waits and can be pulled forward by an inbound connection. Retrying continues while the peer is discoverable and stops when it is not, so a phone left in another city does not burn two radio wakeups a minute forever; a `PeerInfo` from a third phone re-arms the timers, which is what makes the next journey reconnect.
- **Discovery blocked but the last-known address still works** is common: AP isolation often blocks multicast while permitting unicast, and some routers filter IGMP or snoop mDNS off entirely. Discovery is therefore an address *oracle*, not a prerequisite — probes against cached addresses continue on the backoff schedule even while the browse returns nothing, and a probe with a verified pin brings the link up with no NSD result at all. Say so plainly ("Using last known address (192.168.1.44)"): a user whose network shows no phones needs to know the connection is real. The unrecoverable case is an address change **and** blocked discovery — then only a typed address or a third peer's `PeerInfo` helps, and the empty state must say so instead of spinning.
- **Multi-homed phones** (Wi-Fi plus hotspot at once) hold several addresses for one peer. Prefer the address the NSD result arrived on; then an address on the interface running tethering (that is where the group is when the uplink is elsewhere); then a private-range Wi-Fi address; then any other verified address; never IPv6 link-local. Bind every probe and dial to a `Network` from `ConnectivityManager` rather than letting the kernel choose — on a multi-homed phone the default route is frequently the uplink and the group is not — and record the network a success came from in `peer_address.iface`. Two verified addresses for one peer is normal: the pin, not the address, decides identity. Whether per-network NSD overloads exist across the API range is **validate in Stage 0**; the fallback is one browse plus per-network socket binding, which suffices because the probe and the dial are what must be on the right interface.

## 8. Hotspot guidance (C4)
The preferred path is the local-only hotspot ([ADR-0012](adr/0012-local-only-hotspot-first.md)). **The app cannot turn tethering on through a stable public API.** `TetheringManager.startTethering` requires `TETHER_PRIVILEGED` (signature level) and `WifiManager.setWifiApEnabled` has not been usable by third-party apps for years; snippets claiming otherwise reflect against hidden APIs that non-SDK restrictions and Play policy both forbid.

| Capability | API | Notes |
| --- | --- | --- |
| start a **local-only hotspot** | `WifiManager.startLocalOnlyHotspot(…)`, API 26+, overloads changed at 30 | preferred path. Returns a reservation with the `SoftApConfiguration` (SSID, passphrase) and a state callback. No internet sharing, so no data cost and no operator policy question. |
| show credentials, optionally as a QR for the system camera | the same reservation | with a copy button, plus the gateway address other phones will use to reach the host |
| open the relevant Settings screen | `Settings.ACTION_WIRELESS_SETTINGS`, `Settings.Panel.ACTION_INTERNET_CONNECTIVITY` | fallback. Which screens accept a deep link varies by OEM and release (**validate in Stage 0**), so always render the written path ("Wi-Fi → Hotspot & tethering → Wi-Fi hotspot") beside the button. |
| detect that *some* hotspot is likely active | interface enumeration, `ConnectivityManager` capabilities | heuristic only; there is no public "am I an AP" query (**validate in Stage 0**) |
Small print for the panel: `startLocalOnlyHotspot` needs `CHANGE_WIFI_STATE`, plus `NEARBY_WIFI_DEVICES` on 13+ and location on older releases (exact set per API level **validate in Stage 0**); a denial is `PERMISSION_NEEDED_LOCAL_NETWORK` + `OPEN_SETTINGS`, not a crash. Starting it commonly disconnects the phone from its current Wi-Fi — warn first, and do not read the SSID to fill the warning in, ask. It fails on some devices and carriers: treat every non-success callback as "not available here" and fall through to the Settings path immediately, with no retry loop. Hold the single reservation in `service:sharing`, not a screen, or it dies with a configuration change. Whether hotspot clients can reach each other on the target builds is **validate in Stage 0** with two physical devices; if an OEM isolates clients, the hotspot fixes nothing and the path must be marked unsupported on that profile.

**How the group host relates to the hotspot owner.** They are independent roles ([`00-architecture-overview.md`](00-architecture-overview.md) §2): the group host holds the ticket and admits devices, the hotspot owner holds the L2 link, the room host coordinates playback. Any combination is legal; the recommendation is only a recommendation — the **busiest file source should own the hotspot**, so its uploads cross the air once instead of twice. Two consequences to implement rather than assume: switching to a hotspot is a **network change, not a group change** (every address changes, all links drop with `NETWORK_LOST`, NSD re-registers, trusted peers reconnect with no pairing per §7); and if the hotspot owner leaves, every member loses the link at once — `NETWORK_LOST` for all, `HOST_LEFT` only if that phone was also the room host and an election can succeed on a surviving link. On a hotspot there is no surviving link, so the room is suspended, not migrated, and the UI says "waiting for the network".

## 9. Threat analysis of the pairing path
Attacker: on the same L2 link, able to send, receive, advertise a fake `_cinemesh._tcp` service and photograph a screen; unable to break TLS 1.3 or P-256; holds no trust anchor.

| Threat | What it costs them | Answered by |
| --- | --- | --- |
| **Replay of a captured ticket** | the ticket is a bearer credential, so a replay is a join *as the attacker's own identity*. It works only if the host approves an unrecognised device, and the SAS the host sees is the attacker's transcript, which the legitimate joiner cannot match. | single use on approval, `QR_TICKET_TTL_MS` = 300 s, one pending ticket, the approval tap, SAS mismatch on the real joiner's screen, `PAIRING_MAX_ATTEMPTS` |
| **Hostile device on the LAN** advertising a plausible service | one registration; it can spoof `id`, `n`, `c` and answer the probe | TXT is never trusted (§1.3); the probe compares the pin, so a mismatch is `Untrusted`, never `Ready`, never auto-dialled; typed addresses establish no trust; `MAX_PEERS` bounds sockets; unauthenticated `/v1/health` exposes only a stream count |
| **Spoofing the host at its old address** (DHCP reuse) | one fake advertisement and a listener | the joiner verifies the TLS leaf against the ticket's `hostTlsSpkiSha256` **before** sending `JoinHello`, so no secret leaves the phone — this is why the pin is in the ticket and why a URL-shaped ticket would be a downgrade |
| **Photographed or shared QR** | `joinSecret` (256 bits), the host pin and `groupId`, so steps 1–4 of §5 pass. They still need to be on the same link, hold an identity key they control, get an unfamiliar name and address approved, and survive the SAS — derived from *their* keys, so it cannot match the real joiner's screen. | approval is a decision, not a dismissal (§5.3 wording); the host screen shows name **and** address; tickets are shown on demand, revoked on exit, and have no share-sheet action by design |
| **Brute force on the 6-digit code** | 10⁶ candidates; 5 per 10 min per device is one attempt per 120 s, ≈ 3.8 years per identity, and ≤ 5 × 10⁻⁶ within one 300 s ticket. A fresh identity key resets the per-device counter, hence the per-address limit (delta D9). | code mode exists only behind an approval and an SAS comparison, so even a correct guess yields no session without the human |
| **Relay / man in the middle**, replayed `TrustGranted`, probe flooding, mass fake advertisements | two TLS sessions, undetectable at the TLS layer in code mode because there is no pin; grants need an authenticated socket; probes are rate-limited to one per `(deviceId, address)` per 2000 ms; advertisements are capped at `MAX_PEERS` + 8 candidates, filtered on `v`/`p`/proto range before any resolve, with a twice-failing resolve remembered for a minute | SAS mismatch (two transcripts, two values), certificate pinning on the QR path, tombstone ordering (§6.4), and a bounded scan instead of an unbounded one. Code mode is the weakest path and is labelled as such. |
Out of scope, stated so nobody assumes otherwise: a compromised phone whose Keystore is read is a trusted device; a user who approves everything trains the attack instead of blocking it; photos of a screen are a physical-channel problem, which is why the ticket is short-lived and single-use rather than long-lived and convenient.

## 10. Failures and test plan
### 10.1 Failure table
`NONE*` marks a pairing failure the contract has no `NoticeCode` for (delta D10). `ActionHint` uses contract values only.

| Condition | ReasonCode | NoticeCode | ActionHint |
| --- | --- | --- | --- |
| ticket expired before connecting or while awaiting approval; QR scanned for a different host | `PAIRING_EXPIRED` / `PAIRING_REJECTED` | `NONE*` | `RETRY` |
| `device_id` does not hash to `identity_pub`, or `Hello` signature fails | `PAIRING_REJECTED` / `NOT_TRUSTED` | `NONE*` | `RETRY` |
| no protocol overlap | `VERSION_UNSUPPORTED` | `APP_VERSION_MISMATCH` | `UPDATE_APP` |
| wrong 6-digit code, SAS mismatch, attempts exhausted | `PAIRING_REJECTED`, then `RATE_LIMITED` | `NONE*` | `RETRY` |
| host declined, or host at `MAX_PEERS` | `PAIRING_REJECTED` / `BUSY` | `NONE*` | `NONE` |
| typed address refused / times out | `SOURCE_OFFLINE` | `NONE*` / `ROUTER_ISOLATION` | `RETRY` / `OPEN_DEVICES` |
| multicast filtered, isolation inferred, permission denied | `UNSPECIFIED` (not a protocol failure) | `ROUTER_ISOLATION` / `PERMISSION_NEEDED_LOCAL_NETWORK` | `OPEN_DEVICES` / `OPEN_SETTINGS` |
| Wi-Fi lost while in a group | `NETWORK_LOST` | `NETWORK_LOST` | `OPEN_DEVICES` |
| revoked while it streamed from us / we streamed from it | `NOT_TRUSTED` / `PERMISSION_REVOKED` | `ACCESS_REMOVED` | `CHOOSE_ANOTHER_SOURCE` / `NONE` |
### 10.2 Test plan
Every step of §1, §5 and §6 has an induced-failure test. `JVM` runs in `core:pairing` with a fake clock and socket; `DEVICE` needs two physical phones; `LAB` needs a router whose isolation setting can be toggled.

| ID | Level | Inject | Expected |
| --- | --- | --- | --- |
| P-01 | JVM | bad magic, unknown version, truncated TLV, `deviceId` not hashing to `identityPub` | typed decode failure, no dial, no partial state |
| P-02 | JVM | clock past expiry + 60 s slack; then a 258-byte worst-case ticket | `PAIRING_EXPIRED` before any socket opens; the large ticket encodes to ≤ 413 chars, round-trips byte-identically and accepts `I`/`L`/`O` |
| P-03 | DEVICE | scan a ticket issued for another host; then drop the TLS handshake mid-way and leave `JoinHello` unanswered | pin mismatch at the TLS step, proved by a frame-recording listener that sees no `JoinHello`; then `HANDSHAKE_TIMEOUT_MS`, one automatic retry, `RETRY`, with the ticket still valid so a second attempt succeeds |
| P-04 | JVM | `JoinProof` signed with the wrong key; code-mode transcript with 6 ASCII digits; two different transcripts (simulated relay); `Hello` signed with roles swapped | rejection with `PAIRING_REJECTED` and an attempt consumed; an independent implementation reproduces the 175-byte transcript and cross-verifies the signature; SAS values differ so the joiner refuses to commit; the swapped `Hello` closes the socket with no peer slot |
| P-05 | JVM | six wrong codes on one ticket; a grant older than a local tombstone | five `PAIRING_REJECTED` then `RATE_LIMITED`, and the valid code fails until the window expires; the stale grant is refused, `REFUSED_GRANT` audited, no row written |
| P-06 | DEVICE | kill the host between committing the row and sending `JoinDecision` | joiner does not commit; on reconnect `TrustGranted` re-fans and the sets converge; no phantom peer |
| P-07 | DEVICE | revoke during a live stream, both directions | token purged, player stops within the buffer with `ACCESS_REMOVED`, relay 404s immediately |
| P-08 | DEVICE | move a trusted phone to another AP on the same subnet; reinstall it with a new certificate | discovery finds the address, no pairing, `< 2 s` to `Ready`; the new pin is accepted inside the signed `Hello` with `PIN_ROTATED` audited. Separately, with AP isolation on: own instance visible, zero peers, `ROUTER_ISOLATION` + `OPEN_DEVICES`, hotspot panel offered; with multicast filtered but unicast allowed, discovery stays empty yet the cached address connects and the UI says "using last known address" |
| P-09 | DEVICE | local-only hotspot on P1, join from P2 then P3; then two groups on one LAN | all reach `Ready` with no re-pair, addresses change, `groupId` unchanged; the second group's phones are listed but never auto-joined, probed at most once, sent no `Hello` |
| P-10 | DEVICE | Wi-Fi off for 10 min, then on; deny `ACCESS_LOCAL_NETWORK` on a target-37 build | `NETWORK_LOST`, all rows `Lost`, the browse restarts on the new network object, peers return without pairing; denial gives `LocalNetworkDenied` + `OPEN_SETTINGS` with no crash loop |
| P-11 | DEVICE | probe 20 times in 1 s | at most one probe per 2000 ms per `(deviceId, address)` reaches the wire |
Stage 0 also settles the platform questions collected above: mDNS latency distribution, non-ASCII TXT values, whether the multicast lock is needed to advertise, `startLocalOnlyHotspot` permissions and failure modes per API level, per-network NSD and Settings deep-link availability, and hotspot client-to-client forwarding on the target OEMs.

## Contract deltas — reconciled

Every gap below is closed in [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).
The D-numbering is kept so that references in the body still resolve.

| # | Gap | Resolved as |
| --- | --- | --- |
| D1 | ticket layout and version undefined | contract §10.3 fixes the byte layout; `TICKET_VERSION = 1` is in §7 |
| D2 | `deviceId` key encoding unspecified | §1: SHA-256 over the 65-byte uncompressed P-256 point |
| D3 | no hash or encoding for signatures | §10.1: `SHA256withECDSA`, ASN.1 DER |
| D4 | SAS derivation undefined | §10.2 gives the formula and the zero-padding |
| D5 | code mode has no `join_secret_id` | §10.1: an empty id means code mode, with the six digits in the secret slot |
| D6 | join transcript lacks a mode tag | §10.1: `u8` mode (`1` ticket, `2` code) and `u8` length prefixes |
| D7 | `TrustRevoked` cannot beat a late grant | field `3 revoked_epoch_ms` plus the tombstone rule, §4.1 |
| D8 | `DevicePermissions` undefined | §4.8 |
| D9 | attempts counted per device only | `PAIRING_MAX_ATTEMPTS_PER_SOURCE` = 20 per 10 min, §7 |
| D10 | no pairing `NoticeCode`s | 17 `PAIRING_REJECTED`, 18 `PAIRING_EXPIRED`, 19 `PAIRING_BUSY`, 20 `PAIRING_RATE_LIMITED` |
| D11 | TXT keys and probe timings unspecified | §10.4 fixes the key set; `PROBE_TIMEOUT_MS` 1000, `PROBE_MIN_INTERVAL_MS` 2000, `PROBE_REFRESH_MS` 30000 |
| D12 | no hotspot hint, address format unstated | `ActionHint` 7 `OPEN_HOTSPOT_SETTINGS`; §10.5 fixes `[addr]:port` with an optional zone |
