# ADR-0012 — Try the local-only hotspot API; fall back to guiding the user into Settings

- **Status:** Accepted, availability to be validated per OEM in Stage 0
- **Closes:** requirements C4, §2 row 4
- **Affects:** `core:discovery`, `feature:devices`

## Context

Requirement C4 says the app "guides the user to switch on the hotspot in Android settings",
and §2 adds that the busiest source should be the one turning it on. Guiding someone through
Settings is a poor experience and, worse, the user then has to remember which phone is the
access point. Android has an app-facing API for a local-only hotspot, which is exactly the
primitive this app needs — no internet, no tethering plan, just a Wi-Fi link.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Settings guidance only | Works on every device | Multi-step manual flow; the app cannot tell whether it succeeded except by waiting for discovery; the user can accidentally enable internet tethering |
| `startLocalOnlyHotspot` (app-facing local-only hotspot) | The app creates and owns a link with no internet; credentials can be handed to peers over the existing control path; stopping it is deterministic | Availability and behaviour vary by OEM and some devices refuse it; each start yields fresh credentials, so peers need to be told |
| Wi-Fi Direct (P2P group) | Works without an existing network; no router | Later-option in §12; a group owner still has to be chosen; NSD over a P2P interface is uneven across OEMs |
| Require an existing router | Nothing to build | Contradicts "works on a local network with no internet" when there is no router |

## Decision

Offer both, in this order: attempt `startLocalOnlyHotspot` when the user taps **Create a
network** on the busiest-serving phone; if the API is unavailable, throws, or the resulting
network does not carry discovery within a short window, fall back to the guided Settings
flow with a per-OEM instruction rather than a generic one. Whichever path succeeded is what
the app tells the other phones, via the QR code's address hint or the control channel.

## Consequences

| | |
| --- | --- |
| **Positive** | The common case becomes one tap instead of a manual Settings walk, and the app knows whether it worked. The busiest source being the access point is what §2 asks for, so this decision also fixes the double-hop capacity concern. |
| **Negative** | A second code path to test across OEMs, and a hotspot that the OS may stop on its own (battery saver, no clients). The app must detect the loss and say `NETWORK_LOST` rather than silently failing to serve. |
| **Follow-up** | Stage 0 matrix: at least three OEM families, check start, credentials, discovery across the hotspot, and behaviour when the screen locks. If fewer than half the test devices support it, keep the feature but make Settings the default path. |
