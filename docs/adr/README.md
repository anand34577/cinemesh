# Decision records

One file per decision that someone could reasonably have made differently. Each states the
context, the options considered with their trade-offs, the decision, and what it costs. The
options that lost are the most useful part: they stop the same argument being had twice.

Numbering is permanent. A record is never deleted and never renumbered; a decision that
changes gets a new ADR that supersedes the old one, and the old one's status line says so.

| ADR | Title | Status |
| --- | --- | --- |
| [0001](0001-everyone-installs-one-build.md) | Everyone installs the app; one binary holds every role | Accepted |
| [0002](0002-external-players-solo-loopback-relay.md) | External players are Solo-only, and reach the stream through a loopback relay | Accepted |
| [0003](0003-per-peer-control-mesh.md) | Control channels are per peer, not per group | Accepted |
| [0004](0004-protobuf-websocket-dedicated-port.md) | Protobuf over WebSocket on a dedicated control port | Accepted |
| [0005](0005-trust-from-identity-keys.md) | Trust is anchored in identity keys, not certificates or codes | Accepted |
| [0006](0006-target-sdk-36-with-local-network-path.md) | targetSdk 36 for version 1, with the Android 17 permission path built and gated | Accepted, revisit before submission |
| [0007](0007-connected-device-foreground-service.md) | `connectedDevice` foreground service for sharing, `mediaPlayback` for playback | Accepted, validate in Stage 0 |
| [0008](0008-no-transcoding-in-v1.md) | No transcoding in version 1; send the original file | Accepted |
| [0009](0009-scheduled-commands-tiered-drift.md) | Playback commands are scheduled in the future, repaired by tiered drift correction | Accepted |
| [0010](0010-election-by-join-order.md) | Room host election by join order with monotonic terms | Accepted |
| [0011](0011-content-identity-quick-hash.md) | Content identity is a cheap structural hash | Accepted |
| [0012](0012-local-only-hotspot-first.md) | Try the local-only hotspot API, fall back to Settings guidance | Accepted, validate per OEM |
| [0013](0013-saf-only-no-downloads.md) | Storage Access Framework only, and no saving files in version 1 | Accepted |
| [0015](0015-implementation-deviations.md) | Deviations taken while building pairing, discovery, relay, player and the store |
| [0014](0014-pinned-agp-8-stack.md) | Pin AGP 8.13 with a matching AndroidX set; take AGP 9 deliberately | Accepted, follow-up scheduled |

## Template

```markdown
# ADR-000N — Title in one line, stating the decision not the topic

- **Status:** Proposed | Accepted | Superseded by ADR-000M
- **Closes:** the requirement or gap this answers
- **Affects:** modules and documents

## Context
What forced a decision, in enough detail that a newcomer can judge the options.

## Options
| Option | Pros | Cons |
| --- | --- | --- |

## Decision
One paragraph, in the imperative: what will be true.

## Consequences
| | |
| --- | --- |
| **Positive** | |
| **Negative** | |
| **Follow-up** | what must be measured, tested or revisited, and when |
| [0016](0016-local-network-permission-is-enforced.md) | The local-network permission is enforced below target 37 on some builds, so it is requested at launch | Accepted |
| [0017](0017-local-files-play-directly.md) | This phone's own files are played by ExoPlayer directly, not through the pinned media client | Accepted |
| [0018](0018-owner-controls-what-is-shared.md) | The owner's share controls are intent (folder switch, per-title pin), derived into the one grant table | Accepted |
| [0019](0019-watching-a-peers-file.md) | A peer's catalogue is one authoritative page, the viewer's grid unions every source, and one player plays both kinds of title | Accepted |
| [0020](0020-artwork-and-software-decoding.md) | Artwork is a frame extracted by the owner (or asked of it), and a decoder refusal is retried on the platform's software decoders | Accepted |
```
