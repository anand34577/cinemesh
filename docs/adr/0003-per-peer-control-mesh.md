# ADR-0003 — Control channels are per peer, not per group

- **Status:** Accepted
- **Amends:** requirements §6 (control channel row is silent on topology)
- **Affects:** `core:transport`, `core:discovery`

## Context

Section 6 says control traffic carries library lists, permissions, room commands and clock
checks, but not who talks to whom. With four phones and no server, the choice is a mesh or a
broker.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Full mesh: one socket per trusted peer | No single point of failure; a departed peer removes exactly one socket; every phone holds the whole picture; room commands fan out directly | `n(n-1)/2` sockets; the room host sends N-1 copies of a command instead of one |
| Broker: everyone connects to the group host | Fewer sockets; one place to fan out | The group host becomes a single point of failure for *control* even when its files are not involved; a broker restart loses presence for everyone; contradicts "no central server" in §3 |
| Broker only inside rooms | Cheap fan-out per room | Two topologies to build and test, and presence, trust and library traffic still need the mesh |

## Decision

Per-peer TLS WebSocket, dialled by exactly one side of each pair: the peer with the
lexicographically lower `deviceId` dials and retries, the other listens (`R6`). Library,
grants, telemetry and clock sync are pairwise. Room commands are sent N-1 times by the room
host, which is a trivial cost against the benefit of having no control-plane single point of
failure.

## Consequences

| | |
| --- | --- |
| **Positive** | Requirements §4 case 3 (several rooms at once, one source) and case 8 (room host leaves) both fall out of the topology instead of needing special handling in the transport. A wedged peer cannot stall another because each peer has its own actor. |
| **Negative** | 16 peers means 120 sockets, which is why `MAX_PEERS` is 16 rather than "unlimited". Library reconciliation is O(peers), not O(1). |
| **Follow-up** | The duplicate-dial and reconnect-storm behaviour must be tested explicitly: two phones that both believe they are the lower id will loop. Compare full ids, not prefixes. |
