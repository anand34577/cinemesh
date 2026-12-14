# CineMesh documentation

Two kinds of document live here, and the difference matters when you change one.

- **Normative** — [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).
  The single source of truth for message names, protobuf field tags, ports, identifier
  formats, reason codes and every numeric constant. Code is written *against* it. If code
  needs something it lacks, the contract changes first, never after.
- **Descriptive** — everything else. Explains how the systems named in the contract fit
  together. A descriptive document may be wrong about a detail; the contract may not.

## Documents

| Doc | Covers | Read it when |
| --- | --- | --- |
| [00 — System overview](00-architecture-overview.md) | topology, roles, the three flows, trust boundaries, where the hard problems live | first |
| [01 — Module map](01-module-map.md) | Gradle modules, dependency rules, the domain ports, threading, requirement traceability, build config | before writing code |
| [02 — Control protocol](02-control-protocol.md) | WebSocket lifecycle, framing and codegen, versioning, reliability, backpressure, validation, plus the full `.proto` appendix | implementing the control channel |
| [03 — Discovery, pairing, trust](03-discovery-pairing-trust.md) | mDNS, AP isolation, the pairing ticket, the join handshake, the trust store, hotspot guidance | implementing anything that connects two phones |
| [04 — Media streaming](04-media-streaming.md) | pinned TLS, range serving, MP4 `moov`, tokens, ExoPlayer integration, the loopback relay, owner controls | implementing the server or the player |
| [05 — Room sync](05-room-sync.md) | clock offsets, the room state machine, scheduled commands, drift correction, the buffer gate, elections | implementing Together |
| [06 — Security model](06-security-model.md) | assets, adversaries, key management, authorisation, residual risks, the review checklist | reviewing anything |
| [07 — Android platform](07-android-platform.md) | permissions, `ACCESS_LOCAL_NETWORK`, foreground services, battery, SAF, API matrix, device matrix | touching the manifest or a service |
| [08 — Library and data model](08-library-and-data-model.md) | SAF scanning, filename parsing, content identity, the Room schema, the merged library | implementing the library |
| [09 — Milestones and test plan](09-milestones-and-test-plan.md) | the four stages, the four Stage 0 experiments, the eight acceptance tests as procedures, the risk register | planning work |

## Decision records

Each ADR states the context, the options that lost, the decision and its consequences. Read
the one nearest the code you are about to touch before you disagree with it.

| ADR | Decision |
| --- | --- |
| [0001](adr/0001-everyone-installs-one-build.md) | Everyone installs the app; one build holds every role |
| [0002](adr/0002-external-players-solo-loopback-relay.md) | External players are Solo-only, reached through a loopback relay |
| [0003](adr/0003-per-peer-control-mesh.md) | Control channels are per peer, not per group |
| [0004](adr/0004-protobuf-websocket-dedicated-port.md) | Protobuf over WebSocket on a dedicated control port |
| [0005](adr/0005-trust-from-identity-keys.md) | Trust is anchored in identity keys, not certificates or codes |
| [0006](adr/0006-target-sdk-36-with-local-network-path.md) | targetSdk 36 for v1, with the Android 17 permission path built and gated |
| [0007](adr/0007-connected-device-foreground-service.md) | `connectedDevice` for sharing, `mediaPlayback` for playback |
| [0008](adr/0008-no-transcoding-in-v1.md) | No transcoding in version 1; send the original file |
| [0009](adr/0009-scheduled-commands-tiered-drift.md) | Scheduled commands and tiered drift correction |
| [0010](adr/0010-election-by-join-order.md) | Election by join order with monotonic terms; availability over consistency |
| [0011](adr/0011-content-identity-quick-hash.md) | Content identity by quick hash, duplicates collapse at display time |
| [0012](adr/0012-local-only-hotspot-first.md) | Local-only hotspot API first, Settings guidance as fallback |
| [0013](adr/0013-saf-only-no-downloads.md) | SAF only, and no saving files in version 1 |
| [0014](adr/0014-pinned-agp-8-stack.md) | Pin AGP 8.13 with a matching AndroidX set; take AGP 9 deliberately |
| [0015](adr/0015-implementation-deviations.md) | Five deviations from the design, each with the work that closes it |
| [0016](adr/0016-local-network-permission-is-enforced.md) | The local-network permission is enforced below target 37, so request it at launch |
| [0017](adr/0017-local-files-play-directly.md) | This phone's own files are played by ExoPlayer directly, not through the pinned media client |
| [0018](adr/0018-owner-controls-what-is-shared.md) | The owner's share controls are stored as intent (folder switch, per-title pin) and derived into the one grant table |
| [10](10-testing-two-devices.md) | The two-device bench: permissions, emulator networking, the bridge recipe, and what a pass looks like |
| [11](11-local-library-and-player.md) | The real library: picker to merged view to playing this phone's own file, what was measured, and what is still missing |

## Conventions

- Every timer, threshold and limit lives in the constants table in the contract, with a
  reason beside it. A magic number in code is a bug against this documentation.
- Times on the wire use the sender's monotonic clock and say so in the field name
  (`*_host_ns`, `*_host_ms`) — or the wall clock and say so (`*_epoch_ms`). Nothing else.
- Diagrams are Mermaid, so they diff and review like the prose around them.
- A document that proposes a change to the contract ends with a **Contract deltas — reconciled** section,
  recording how the gap was closed and where, or that it was rejected and why. Nothing here is a proposal left hanging.

## Open questions

These are decisions this documentation set deliberately leaves to a human, because each one
trades product quality against something else that only the people involved can weigh.

1. **Is the `connectedDevice` foreground service accepted in Play review for a LAN media
   server?** ADR-0007 assumes yes and Stage 0 must prove it. If not, the fallback is
   `specialUse` with a declaration, which is a review dependency before any release.
2. **When does the target SDK flip to 37?** ADR-0006 keeps it at 36 for v1 so that the
   `ACCESS_LOCAL_NETWORK` Play declaration is not on the critical path. That borrows against
   Play's target-API requirement, and someone has to own the date.
3. **Is 600 ms the right command lead time, and are 100 ms / 1 s the right drift tiers?**
   The constants are reasoned, not measured. Stage 0 measures the real p99 control RTT and
   the real jitter, and the table is edited with those numbers.
4. **Should a room survive the room host's phone dying for good,** or dissolve and let
   someone create a new one? ADR-0010 elects a successor; the product question is whether
   users find that surprising after a phone is switched off mid-film.
5. **Does five minutes feel too short for a QR ticket,** or too long? `QR_TICKET_TTL_MS` is a
   security convenience trade with a human on the other end of it.
6. **How loud is the "sound on one phone" feature in practice?** The requirements add it to
   avoid echo in one room; the audio-delay setting that goes with it is the least defined
   part of the player design and needs a real room to tune.
