# ADR-0002 — External players are Solo-only, and reach the stream through a loopback relay

- **Status:** Accepted
- **Closes:** requirements §2 rows 2 and 6, T6
- **Affects:** `core:relay`, `core:player`, `core:mediaserver`

## Context

The requirements want VLC and MX Player to be usable, and also want encrypted streams. Those
two wishes collide: a third-party player will not trust a certificate this app minted, and
even if it did, the app cannot control its transport, its clock or its position.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Hand the player a pinned `https://` URL | No extra software | Third-party players reject unknown CAs; some pin their own trust store. Unusable in practice |
| Disable TLS for the media port when an external player is in use | Trivial | Anyone on the LAN reads the film; destroys the security model in §7 |
| Loopback relay: player talks plain HTTP to `127.0.0.1`, the app proxies with its own pinned TLS | Player sees a normal local URL; encryption is preserved end to end on the network; the relay dies with the token | One extra hop inside the process; position from the player is unavailable or unreliable |
| Refuse external players entirely | Simplest, safest | Loses a stated requirement for codecs and subtitles we cannot render |

## Decision

External players get `http://127.0.0.1:<ephemeral>/r/<relayId>/…`, a plain-HTTP loopback
endpoint that forwards byte ranges to the source over the app's pinned TLS connection.
Loopback is the one address family Android 17 exempts from the local-network permission, and
it is unreachable from any other device. Because the app cannot observe the external
player's position, cannot schedule its start, and cannot force it to seek, external playback
is offered **in Solo mode only**.

## Consequences

| | |
| --- | --- |
| **Positive** | External players work without weakening transport security. Subtitles can be converted to WebVTT on the way through, which fixes the subtitle gap for players that only read VTT. |
| **Negative** | `Together` must refuse the handoff, and the UI must say why in one plain sentence rather than silently disabling a button. Progress and history for external playback are best-effort or absent. |
| **Follow-up** | The relay's `relayId` and the underlying token must expire together; a stale relay URL that still resolves is a bug. Bound the relay's socket to loopback explicitly, not to "any interface". |
