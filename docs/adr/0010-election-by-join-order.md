# ADR-0010 — Room host election by join order with monotonic terms; availability over consistency

- **Status:** Accepted
- **Closes:** requirements §4 case 8, §6 last bullet
- **Affects:** `core:room`

## Context

The room state lives on one phone. When that phone leaves, playback should continue if the
source is still there. Requirements say "the longest-present member takes over", which
settles *who* but not *how* — and two phones can both believe they are next.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Longest-present member simply starts hosting | Matches the requirement literally; no extra messages | Two members with the same view of who left can both start hosting and diverge; a member that missed a `RoomLeave` has a stale order |
| Quorum election (Raft-style majority vote) | Safe under any partition | A two-member room cannot elect (no majority of 3+); rooms of 2–4 are the common case, so the mechanism fails exactly where it is needed |
| Join-order succession plus claim with a monotonic term, last-writer-wins on the highest term | Deterministic order without voting; a single extra round-trip; works for two members | Not consensus: a partition can briefly produce two hosts, reconciled by term |
| Deterministic lowest `deviceId` becomes host | No messages at all | Ignores presence order; a phone that joined last and knows nothing about playback state becomes authoritative |

## Decision

The host assigns every member a `joined_seq` at admission; that list is the succession order
and every member holds the same copy. On host loss (`PEER_TIMEOUT_MS` of silence), the
next member in the order sends `RoomClaim(term = current + 1, last_state)`; members accept
the highest term, tie-broken by the lowest `deviceId`, and answer `RoomClaimAck`. During the
election window each phone **keeps playing locally** rather than pausing, then reconciles to
the winner's last state. `term` only ever increases.

This chooses availability over strict consistency: it is better for four friends to keep
watching with a few milliseconds of divergence than for a film to stop because one phone
walked to the kitchen. Divergence is bounded by the election window, and the drift loop then
repairs it.

## Consequences

| | |
| --- | --- |
| **Positive** | No quorum, so a two-person room survives a host leaving — the most common failure. The succession order is data every member already has, so a claim needs no discovery. |
| **Negative** | Two simultaneous claims are possible and resolved by term, which means the loser must abandon its short-lived authority and re-apply the winner's state. That path must be written and tested, not assumed away. `last_state` may be up to `TIMELINE_BROADCAST_MS` (2 s) stale, so a takeover can rewind playback slightly; the lead-time scheduling makes that a seek rather than a jump. |
| **Follow-up** | Test with three hosts: kill the host, then kill the next claimant mid-election, and confirm exactly one term wins with no flapping. A phone that was `RECONNECTING` during the election must not later claim a stale term. |
