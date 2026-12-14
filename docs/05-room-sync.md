# 05 — Room sync, clocks, drift and elections

**Scope:** how several phones play one file at one instant, stay together, survive the coordinator leaving, and recover when the link dies. Names, messages, fields and numbers come from [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md); module layout from [`01-module-map.md`](01-module-map.md) (`core:room`: `ClockSync.kt`, `RoomHost.kt`, `RoomMember.kt`, `Election.kt`, `SyncLoop.kt`). Everything there is a pure function of `(state, event, now)` with `now` injected, for the reason in §14.2.

## 1. Clocks: one clock on the wire

| Clock | API | Role |
| --- | --- | --- |
| Local monotonic | `SystemClock.elapsedRealtimeNanos()` | Monotonic since boot, **advances across deep sleep**, immune to wall-clock, NTP and time-zone changes. The only clock in offset and drift arithmetic: `sent_mono_ns`, `t1/t2/t3_ns` |
| Host clock | a peer's same clock | Same clock, unrelated epoch. Carries `anchor_at_host_ns` and `effective_at_host_ns`, always read through a measured offset |
| Wall clock | `System.currentTimeMillis()` | Display, logs, `*_epoch_ms` expiry. **Never sync** |

Only `elapsedRealtimeNanos()` qualifies: a later read never returns a smaller value, it keeps counting while the CPU dozes, and no user or network can change its rate. It maps to Linux `CLOCK_BOOTTIME` (includes suspend), where `uptimeMillis()` maps to `CLOCK_MONOTONIC` (excludes suspend), so a dozing phone would lose time on the latter. `System.nanoTime()` is documented as monotonic but its suspend behaviour is not in the Android API contract: not used, **validate in Stage 0** before anyone proposes it.

1. **Epochs differ arbitrarily, and a reboot resets them.** A phone up three days reports ~2.6×10¹⁴ ns, a peer up an hour ~3.6×10¹², so offsets are large and either sign (`sint64`, contract R5); and each `Hello` discards that peer's stored offset and starts a fresh burst, because a pre-reboot offset is wrong by the whole old uptime.
2. **Suspend/resume keeps the clock and ruins the estimate.** The value stays correct, so no arithmetic changes, but the offset and player position are stale: on resume the drift loop discards its first sample (it measures the outage, not drift) and takes one fresh burst. Wall-clock and time-zone changes, by contrast, must be invisible — `ACTION_TIME_CHANGED` and `ACTION_TIMEZONE_CHANGED` reach only the display layer, and a test injects ±1 hour jumps mid-room and asserts offsets, tuple and drift series unchanged.

Conversions: `instant_in_my_clock = host_ns − θ_host` for `effective_at_host_ns`, and `host_time_of(now) = local_ns + θ_host` for projecting a local position into the host frame. The host uses `θ_host = 0`. No room message carries wall-clock time; the only `_epoch_ms` values a room touches are ticket and token expiry, checked by the device that issued them.

## 2. Offset estimation: four timestamps, one offset

`Ping(t1_ns)` stamps the sender's monotonic clock; `Pong(t1_ns, t2_ns, t3_ns)` echoes `t1` and adds the responder's receive and send stamps; the initiator stamps arrival as `t4`. The responder keeps no state and neither side reads a wall clock.

```
d1  = t2 − t1                   forward path, responder frame
d2  = t4 − t3                   reverse path, responder frame
rtt = (t4 − t1) − (t3 − t2)     = d1 + d2
θ   = (d1 − d2)/2               = ((t2 − t1) + (t3 − t4))/2      // remote − local
```

A sample's error is bounded by half its round trip, `|θ̂ − θ| ≤ rtt/2`, because the whole unknown is how the one-way delay splits. That bound is why `CLOCK_MAX_ACCEPTED_RTT_MS` exists: a 100 ms sample cannot localise the offset better than ±50 ms, half the deadband, so it is discarded rather than averaged in.

| Sample | Action |
| --- | --- |
| `rtt < 0`, `t3 < t2`, `rtt > CLOCK_MAX_ACCEPTED_RTT_MS`, or `Pong.t1_ns` matches no `Ping` we sent | Drop: corrupt samples, stale replays (`reply_to` is checked first) and anything past the 100 ms gate may not move the estimate |
| Valid | Candidate for this burst |

Rejection is per sample, not per burst: a burst of `CLOCK_SAMPLES_AT_JOIN` (8) normally keeps one good sample on a busy link. The **minimum-RTT** candidate wins, the bound being monotone in RTT; ties go to the later sample, and its `rtt_min` is retained for §7. Smoothing runs once per burst with `CLOCK_SMOOTHING_ALPHA = 0.25`:

```
θ_smoothed ← 0.25·θ_sample + 0.75·θ_smoothed
```

One guard, because smoothing a discontinuity is wrong: if `|θ_sample − θ_smoothed|` exceeds the combined uncertainty (`rtt_min_old/2 + rtt_min_new/2`), the sample replaces the estimate instead of being blended. Without it a rebooted peer needs a dozen bursts to recover.

**Worked example.** Phone P pings phone Q; all stamps in ns — `t1 = 1 000 000 000`, `t2 = 4 412 300 000`, `t3 = 4 412 650 000`, `t4 = 1 005 900 000`.

```
d1  = 4 412 300 000 − 1 000 000 000             =  3 412 300 000
d2  = 1 005 900 000 − 4 412 650 000             = −3 406 750 000
rtt = (1 005 900 000 − 1 000 000 000) − 350 000 = 5 550 000 ns   = 5.55 ms
θ   = (3 412 300 000 + 3 406 750 000)/2         = 3 409 525 000 ns = 3409.525 ms
```

Q is 3409.525 ms ahead of P, good to ±2.775 ms. Given `effective_at_host_ns = 4 420 000 000 000`, P acts when its own clock reads `4 420 000 000 000 − 3 409 525 000 = 4 416 590 475 000`. Smoothed against a previous 3 409 000 000 ns: `0.25 × 3 409 525 000 + 0.75 × 3 409 000 000 = 3 409 131 250`.

**Per-peer state, cadence and uncertainty.** The state is `(offsetNs, rttMinNs, lastAcceptedAtLocalNs, valid)` in `ControlPlane.clockOffsets` — one entry per peer, shared by every room on the phone, because an offset is a property of the link, not of a film. `valid` is false until the first accepted sample, and no command may be scheduled meanwhile. `CLOCK_SAMPLES_AT_JOIN` (8) run right after `HelloAck`, paced so no two samples share a socket write batch and none is slower than `HEARTBEAT_INTERVAL_MS`; then `CLOCK_SAMPLES_PERIODIC` (2) every 15 000 ms on the heartbeat `Ping` — 8 samples per minute per peer.

Uncertainty per estimate: `rtt_min/2` with a 3.2 ms minimum (±1.6 ms), plus thermal drift of 20 ppm over one 15 s cadence (0.30 ms), plus EMA lag of `((1−α)/α) × 0.15 ms` ≈ 0.45 ms — **under 5 ms** before contention. That is 5 % of `DRIFT_DEADBAND_MS` and 2 % of the 250 ms target, so clock error never decides whether the room stays in sync; scheduling and buffering do. A peer clamped near the 100 ms cap carries a ±50 ms estimate and is flagged in the member list; the room still plays.

## 3. The authoritative tuple and the command lifecycle

```
RoomTuple { roomId, term, commandSeq, mediaId, episode,
            playing: Boolean, rate: Float,        // room's nominal rate, never a nudge (§6)
            anchorPositionMs: Long,               // position AT the anchor instant
            anchorAtHostNs: Long,                 // host clock
            controlPolicy, hostDeviceId, sourceDeviceId, members[] }
```

Its wire projection is `RoomState` (fields 1–8). The invariant that carries the design: **`(anchorPositionMs, anchorAtHostNs)` always means "this position at this instant", past or future.** A late joiner projects forward, a pending command projects forward, a member that missed three broadcasts projects from a past anchor. One formula (§5), no special cases.

| Step | Who | What happens |
| --- | --- | --- |
| 1 Request | requester | Member with `can_control` sends `RoomCommand(action, position_ms, rate)`; the host's own UI builds the same structure locally |
| 2 Check | host | `ControlPolicy` (`HOST_ONLY`/`EVERYONE`/`CHOSEN`) against `Member.can_control`; for `LOAD`/`NEXT_EPISODE` also the grant on the target `mediaId`. Refusal: `NOT_PERMITTED`/`MEDIA_UNAVAILABLE`, tuple untouched, no seq burnt |
| 3 Sequence | host | `commandSeq += 1`, `term = currentTerm`, `issued_by = requester`, then `effective_at_host_ns = host_now + COMMAND_LEAD_MS` (600 ms); the tuple is updated **at issue**, with a future anchor |
| 4 Fan out | host | One `RoomCommand` per `ControlLink`, never shed for backpressure, re-sent on reconnect |
| 5 Gate | host | Collect `RoomReady`; ready means `buffered_until_ms ≥ anchorPositionMs + BUFFER_GATE_AHEAD_MS` (2000 ms). Extension rule in §7 |
| 6 Apply | member | Act at `effective_at_host_ns − θ_host`, then run the 1 Hz drift loop (§6) and repair locally, reporting the residual in `RoomMemberState.drift_ms` |
| — Net | host | `RoomState` re-published every `TIMELINE_BROADCAST_MS` (2000 ms), so lost commands and members repair without an ack protocol |

**A future instant is unavoidable.** Fan-out is asynchronous — frames leave on per-peer sockets with independent queues and can arrive 100 ms apart, so applying on arrival *is* the stagger we must avoid; the work before playback (token, range request, decoder flush, first frame) is hundreds of ms and differs per device; and readiness is only meaningful against a deadline.

**The lead must exceed the p99 control RTT.** With lead `L`, p99 one-way delivery `R99`, p99 prepare-to-first-frame `S99` and slack `J`, a member applies on time iff `L > R99 + S99 + J`. The budget: congested-AP write→read 150 ms, actor queue 20 ms, `StreamOpen` 60 ms where a token round trip is needed, prepare-and-first-frame 250 ms, timer slack 30 ms — **~510 ms p99 against the 600 ms lead**. Below ~400 ms phones visibly stagger (contract §7); members that still miss the instant are §7's problem.

Timer discipline: convert the instant once to a local deadline and arm an absolute wakeup (`Handler.postAtTime` against `SystemClock.uptimeMillis()`, or a `delay` re-checked against `elapsedRealtimeNanos`). A relative `delay(600)` accumulates error under load and is never trusted; the player is prepared first, so the deadline only flips a ready player.

## 4. Member state machine

`MemberState` is per member per room. The host owns the copy in `RoomState.members` and announces changes in `RoomMemberState`; the member mirrors it locally. The copies may disagree for one broadcast interval; the host's copy is what other people see.

```mermaid
stateDiagram-v2
    [*] --> INVITED: RoomInvite
    INVITED --> JOINING: user accepts / RoomJoin
    JOINING --> BUFFERING: RoomState snapshot
    BUFFERING --> READY: buffered ≥ position + 2000 ms / RoomReady(true)
    READY --> PLAYING: instant, playing = true
    READY --> PAUSED: instant, playing = false
    PLAYING --> PAUSED: instant, playing = false
    PAUSED --> PLAYING: instant, playing = true
    PLAYING --> BUFFERING: SEEK / LOAD / NEXT_EPISODE needs prepare
    PAUSED --> BUFFERING: SEEK / LOAD / NEXT_EPISODE needs prepare
    BUFFERING --> RECONNECTING: link lost (PEER_TIMEOUT_MS)
    READY --> RECONNECTING: link lost
    PLAYING --> RECONNECTING: link lost
    PAUSED --> RECONNECTING: link lost
    RECONNECTING --> BUFFERING: Hello + RoomState / RoomJoin re-sent
    BUFFERING --> KICKED: host removes / RoomLeave(NOT_PERMITTED)
    PLAYING --> LEFT: user leaves / RoomLeave(OK)
    LEFT --> [*]
    KICKED --> [*]
```

Every non-terminal state also has two exits, drawn once each: a user leave (`RoomLeave(OK)` → `LEFT`) and a host removal (`RoomLeave(NOT_PERMITTED)` → `KICKED`). Each edge names its event, then the message announcing the result: `RoomInvite`, `RoomJoin`, `RoomMemberState`/`RoomReady`, `RoomState.playing`, `RoomLeave`. Per state the player: `JOINING` fetches a token and opens the media; `BUFFERING` prepares or refills; `READY` holds at the gated position; `PLAYING`/`PAUSED` follow the tuple; `RECONNECTING` **keeps playing locally**; `LEFT`/`KICKED` stop and close tokens.

Two deliberate omissions. Host loss does not produce `RECONNECTING`: the link to the host is gone but the room is not, so the member stays `PLAYING` through the election (§10). And `READY` is never terminal — a holding member is `PAUSED` (position frozen) or `BUFFERING` (needs bytes).

## 5. Apply rules per action

Every receiver computes `E = effective_at_host_ns − θ_host` in its own clock and

```
p(t) = anchorPositionMs                                    // t_host < E
p(t) = anchorPositionMs + rate × (t_host − E)/1000         // t_host ≥ E, playing
p(t) = anchorPositionMs                                    // t_host ≥ E, paused
```

then compares `p(E)` with what it is doing. The jump `j = anchorPositionMs − p_prev(E)` selects the technique, not the action name.

| Action | Tuple change | Receiver behaviour |
| --- | --- | --- |
| `PLAY` | `playing = true`; anchor = projection at `E`; `anchorAtHostNs = E` | `|j| ≤ DRIFT_DEADBAND_MS`: keep playing and re-anchor, §6 absorbs it (no stutter). Larger: prepare at the anchor, hold, `playAt(E)` |
| `PAUSE` | `playing = false`; anchor = projection at `E` | Play on, pause at exactly `E` and exactly the anchor; residual under the deadband absorbed, above it seeked at `E` |
| `SEEK` | position changes, `playing` unchanged, anchor = target, `anchorAtHostNs = E` | Always a discontinuity: prepare, `RoomReady`, hold, then jump and resume the tuple's playing state at `E` |
| `SET_RATE` | `rate = r`, anchor = projection at `E` | At `E` set the nominal rate pitch-preserved, then trim the residual in the drift loop |
| `NEXT_EPISODE`/`PREVIOUS_EPISODE` | as `SEEK` plus `mediaId`, `episode`; `rate` preserved as a room preference | Close the old stream, `StreamOpen` the new `mediaId` (possibly another owner), prepare at 0, gate, act at `E` |
| `LOAD` | `mediaId` (+`episode`), anchor = `position_ms`, `playing` unchanged | As above; the host must already hold a grant and a `SourceApprovalRequest` approval from the new owner, or the command never leaves the host |

`SET_RATE` and the nudge must not fight: the tuple's `rate` is the user's choice, the nudge a local multiplier (`local = rate × (1 + ε)`) never written back or reported, because a drift calculation using the nudged rate would chase its own correction.

### 5.1 Rejection order (contract R5), first match wins

| # | Test | Result |
| --- | --- | --- |
| 1 | Sender is not `RoomState.summary.host_device_id` | Not a command but a **request**: if we are host, run §3 step 2; else ignore and log |
| 2 | `term < currentTerm` | Drop, `STALE_TERM` — cheapest test, and it removes a superseded host's command before `command_seq` is read |
| 3 | `term > currentTerm` | Do not apply: we missed an election. Suspend, wait up to `TIMELINE_BROADCAST_MS` for that term's `RoomState`; on receipt adopt the term, reset `appliedSeq` to 0 (seq is monotonic *per term*) and re-test from 2. On timeout drop and enter `RECONNECTING` |
| 4 | `command_seq ≤ appliedSeq` | Drop, `STALE_SEQ` (duplicate or reorder) |
| 5 | `command_seq > appliedSeq + 1` | Accept, `appliedSeq = command_seq`; the gap is one lost command and the tuple is absolute, so nothing is missing |
| 6 | Otherwise | Apply per the table; if `E` is already past by more than `DRIFT_DEADBAND_MS`, apply now and repair at the next drift tick |

Dropped commands get no reply: the 2 s `RoomState` is the repair path, which is the only reason that safety net exists.

## 6. Drift correction

Once applied, a member's only job is to stay on `p(t)`. Every `DRIFT_CHECK_INTERVAL_MS` (1000 ms):

```
expected = p(host_time_of(local_now))   // the tuple, never the nudged rate
actual   = PlaybackPort.positionMs      // Media3 currentPosition, video domain
drift    = actual − expected            // positive = this phone is AHEAD of the room
```

Positive means it is further into the film than it should be, so every correction slows or moves back. `drift` is what `RoomMemberState.drift_ms` and `Member.drift_ms` carry as `sint32`, measured on the member from its own offset, so the host treats it as advisory. Noise is the Media3 position estimate, roughly 10 ms, so the loop acts on the median of three samples: one late frame must not cause a visible repair.

| Tier | Condition | Correction |
| --- | --- | --- |
| 0 | `|drift| ≤ DRIFT_DEADBAND_MS` (100 ms) | Nothing; if a nudge is active, return to nominal |
| 1 | `100 < |drift| ≤ DRIFT_RATE_ZONE_MS` (1000 ms) | Rate nudge, pitch preserved, capped at `DRIFT_RATE_MAX` |
| 2 | `|drift| > 1000 ms` | Seek repair to a scheduled future target (§6.2) |

### 6.1 The rate-nudge law

```
ε_raw = − DRIFT_RATE_GAIN × drift / DRIFT_CHECK_INTERVAL_MS     // g = 0.5, Δt = 1000 ms
ε     = clamp(ε_raw, −DRIFT_RATE_MAX, +DRIFT_RATE_MAX)          // ±0.03
local rate = tuple.rate × (1 + ε)                               // PlaybackParameters, pitch 1.0
```

Two non-obvious consequences. The clamp engages at `|drift| > Δt·DRIFT_RATE_MAX/DRIFT_RATE_GAIN = 60 ms`, *inside* the 100 ms deadband, so every correction that runs is clamped and the effective law is bang-bang at ±3 %: 30 ms removed per second of nudge, the gain mattering only for drifts the deadband ignores. And convergence is `|drift| / 30 ms/s` — 150 ms ≈ 5 s, 400 ms ≈ 13 s, 1000 ms ≈ 33 s; the 1000 ms boundary exists because 33 s of catch-up is worse than one seek. The dwell timer (`DRIFT_RATE_MIN_DWELL_MS`, 2000 ms) forbids a new rate before it elapses, so at most 60 ms goes per window and the correction is a slow inaudible slide. Only `SyncLoop.kt` calls `setRate`.

**Why pitch-preserving speed is acceptable, and where it stops.** Media3 applies `PlaybackParameters(speed, pitch)` through a time-stretcher (Sonic) that changes tempo and holds pitch (`pitch = 1.0`). At ±3 % the tempo change stays below what listeners reliably notice in speech and is marginal for strongly rhythmic music — which is why the cap is a product decision, not a technical limit. It stops being acceptable when the needed correction exceeds ±3 % (clamped, so it becomes a seek); when pitch would follow speed (chipmunk audio — never); when the user already chose a nominal rate away from 1.0 (`1.5 × 0.97 = 1.455`), where the cap applies to the multiplier; or when the audio is bitstream passthrough, which the stretcher cannot process, so tier 1 must degrade to tier 2 rather than silently do nothing — **validate in Stage 0**, as also whether `setPlaybackParameters` causes an audible discontinuity or shifts reported `currentPosition` on target devices (the dwell timer and the discarded post-change sample hide both if it does).

### 6.2 Hysteresis and seek repair

Hysteresis matters because the deadband is entered from above: a nudge ending at 99 ms would re-arm one tick later at 101 ms. The exit threshold is `DRIFT_DEADBAND_MS/2` (50 ms, derived from the constant rather than added as one): a nudge stays active until it has crossed the band, not touched its edge. Tier changes happen once per dwell window, so at most one rate change and one seek per 2 s.

A tier-2 repair must target the future, because a seek to `p(now)` lands at `p(now + seek_cost)` by the first frame:

```
target_host   = host_time_of(local_now) + seek_lead_ns
repair_target = p(target_host)                    // projection; tuple unchanged
seekTo(repair_target), hold until local_now ≥ target_host, then resume
```

`seek_lead` is measured: an EWMA of this member's issue-to-first-frame cost per (mediaId, position class), using its p90 floored at `DRIFT_DEADBAND_MS`. A repair never bumps `command_seq`, is never sent as a command (only reported as `drift_ms`) and never touches the tuple. Afterwards the dwell timer and nudge state reset and the next comparison is skipped: the sample after a seek measures the seek, not the room.

## 7. Buffer gate and slow members

| Concept | Rule |
| --- | --- |
| Ready | `buffered_until_ms ≥ anchorPositionMs + BUFFER_GATE_AHEAD_MS` (2000 ms past the pending position). Gated set: members in `BUFFERING` or `READY`; `PLAYING`/`PAUSED` members are already there |
| Timeout | `BUFFER_GATE_TIMEOUT_MS` (10 s) from the **first** issue, not per extension |
| Extension | At `E − max(rtt)` the host checks: if a gated member is not ready and `E + COMMAND_LEAD_MS` still fits the timeout, it re-issues the same action as a **new `command_seq`** with `effective_at_host_ns = host_now + COMMAND_LEAD_MS` |
| Give up | When the timeout would be exceeded, one final re-issue proceeds without the laggards, left `BUFFERING` |

Re-issuing beats mutating `effective_at_host_ns` in place: a command that changes its own instant is indistinguishable from a duplicate, and R5's `command_seq` check would have nothing to reject it with.

**"Continue without them" is not silence.** The laggard keeps membership, tokens and every later command, and is corrected like anyone else: it applies late, its first drift sample is large by construction, it takes a tier-2 repair to `p(future)` and joins at the correct position — typically within one lead time plus one seek. It shows as `BUFFERING` meanwhile, and nobody waits for it again inside that command. No permanent strike: the network can recover between commands.

Starvation no sync logic can fix is not a synchronisation problem, and hiding it wastes everyone's patience. Surface it: `StreamState.Starved`, `Notice(BUFFER_STARVED)`, `ActionHint.RETRY`, plus one honest offer — if the same title exists on another phone (`quickHash` match, [`08`](08-library-and-data-model.md)), `LOAD` that owner's `mediaId` and move the room to a nearer source in one scheduled command. There is no adaptive bitrate to fall back to; the file is the file.

## 8. Late join

Joining is **not a command**: it never bumps `command_seq`, re-anchors the room or pauses anyone. The tuple is continuous in time, so any future instant is a legal join instant.

| Situation | Procedure |
| --- | --- |
| Playing | `RoomJoin`; the host assigns `joined_seq` and replies `RoomState`. Joiner projects `p(now + prepare_estimate)` (starting at `COMMAND_LEAD_MS`, then its own measured prepare cost), `StreamOpen(resume_at_ms)`, prepare, `RoomReady`, act at its chosen instant. Existing members see only a new name in `RoomState.members` |
| Paused | `p(t) = anchorPositionMs` for all `t`: prepare exactly there, `READY`, hold, and be gated into the next command |
| Command pending | The snapshot already carries the pending tuple, because the host updates it at issue (§3 step 3). The joiner behaves like everyone else — prepare at the new anchor, gate, act at `E` — and reports `ready = false` if it cannot make `E`, joining the extension decision |
| Election running | No host to answer: wait for the first `RoomState` from a claimed host, then as above; if none arrives within the election window the join fails with `ROOM_NOT_FOUND` |

A joiner never infers position from its own history: both `resume_at_ms` and the prepare position are `p(t)`. Local history (`PlaybackHistory`, S4) is for Solo only.

## 9. Source-specific events

The source is a role, not a room: `RoomSummary.source_device_id` may be any member, a phone outside the room, or the host itself.

| Event | Detection | Room behaviour |
| --- | --- | --- |
| Source offline, host fine | media sockets fail, `StreamClosed(SOURCE_OFFLINE)` | Buffered playback continues — exactly what `Notice(SOURCE_LEFT)` promises. The host issues `PAUSE` at the projected position so the tuple stops advancing at roughly what people saw, then `Notice(SOURCE_LEFT)` |
| Source returns | re-`StreamOpen` succeeds | `BUFFERING` → `READY`; resuming is a real `PLAY` command issued when the user taps the notice — a room must not lurch back into playback unprompted |
| Source is also host | `source_device_id == host_device_id` | Host and source loss coincide: elect first (§10), then the new host looks for a `quickHash`-matching copy anywhere in the room. Found → `LOAD` it and continue; not found → `ROOM_NOT_FOUND` and each phone plays out its buffered tail locally |
| `NEXT_EPISODE` lands on another phone's file | catalog lookup by title/season/episode | The command carries the new `mediaId`; every member opens a stream to the **new** owner and closes the old one. Token negotiation sits inside the lead, which is what §7's extension logic is for. A refusal aborts the command: tuple untouched, everyone stays on the current episode, `Notice(ACCESS_REMOVED)` |
| Source kicked or revoked | `StreamKick`, `ShareRevoke` | As offline, except `ACCESS_REMOVED`, and the host also clears grant-dependent state |

The invariant: **no phone's position depends on any one phone having bytes.** That is why the tuple lives on the host and the drift loop derives position from the tuple, not from a player's history.

## 10. Host loss and election

Detection: `PEER_TIMEOUT_MS` (5000 ms, five missed heartbeats) on the host's link, or an explicit `RoomLeave`/`Bye`. One late heartbeat is not a loss: the transport's link state is the input, not a counter in the room.

**Succession order** is `joined_seq` ascending — the longest-present member first (Requirements §4.8) — assigned by the host at join and carried in `RoomState.members[].joined_seq` — visible to all, agreed at join, fixed while a member stays. `RoomClaim.succession_index` lets a claimant state its case and every receiver check it. For a member at index `k`:

1. Arm the claim at `local_now + k × HEARTBEAT_INTERVAL_MS`: the next in line acts at once and each other candidate waits one heartbeat per step, so a single failure yields one claim. Hearing any valid claim cancels the timer.
2. On firing, `newTerm = currentTerm + 1` and broadcast `RoomClaim(term, claimant, last_state = newest RoomState held, succession_index = k)`.

| Received claim | Local state | Reaction |
| --- | --- | --- |
| `term < myTerm` | any | `RoomClaimAck(accepted = false, reason = STALE_TERM)` |
| `term == myTerm`, `claimant < myDeviceId` | candidate | Step down, become member, ack `accepted = true` |
| `term == myTerm`, `claimant > myDeviceId` | candidate | Lose the tie: ack `accepted = false`, `STALE_TERM` |
| `term > myTerm` | member or candidate | Adopt the term, reset `appliedSeq` to 0, become member, ack `accepted = true` |
| `last_state.term > term − 1` | — | Invalid (forged or stale state): reject, `INTERNAL`, log `msg_id` |

3. The claimant becomes host on the first `accepted` ack, or after `TIMELINE_BROADCAST_MS` if it heard no rejection — a single-member room must be able to elect itself. It publishes `RoomState` immediately rather than on the 2 s cadence, which reconciles everyone. A losing candidate sends nothing further in that term.

**Split-brain prevention is the `deviceId` tie-break.** Two phones incrementing from the same base produce claims with the *same* term, and the lexicographically lower id wins identically on every phone that sees both. With term monotonicity and R5's term check, two hosts in different terms cannot both be obeyed: only the higher term applies, and a stale host learns it is stale on first sight of a higher term.

**What every phone plays during the window:** the last known tuple, projected with its own clock, unchanged — no pause, no seek, no rate change. The drift loop still computes but **suppresses repairs**, because a repair against a tuple about to be replaced guarantees a second seek when the new `RoomState` lands. The bound is `PEER_TIMEOUT_MS` plus the stagger, so a few seconds of locally consistent playback, then one reconcile against the highest term: the room is out by a few hundred milliseconds, once, not once per phone.

## 11. Network host loss

Here the offender is the link, not a member: every socket fails in the same window, `ConnectivityManager` reports the interface down, and the transport closes each link with `NETWORK_LOST`. **Election must not run** — all members incrementing `term` at once yields undeliverable claims, several local hosts, and a max-term scramble on recovery.

| Condition | Behaviour |
| --- | --- |
| Interface down, or more than one peer link lost within `PEER_TIMEOUT_MS` | No claim. Roles unchanged, tuple frozen at its last projection, drift loop suspended, playback continues locally |
| Interface returns | Reconnect on the same L2 (addresses may change; trust is keyed on identity, R3), members re-send `RoomJoin`, host answers `RoomState`. Every projection drifted by the outage length, so the first host recognised issues one `PLAY` at the projection of *its* clock and the room re-synchronises in one lead time |

If the phone that vanished was the *network* host, the others are reconnected to each other but not to it, so one normal election runs (§10) now that claims are deliverable. The UI shows `Notice(NETWORK_LOST)` with `ActionHint.OPEN_DEVICES`; the player plays out its buffer and stalls, which is honest. Trust set, token ownership and peer table survive — only the socket does not. Rejoin mechanics (backoff, re-`Hello`, no re-pairing) are in [`03-discovery-pairing-trust.md`](03-discovery-pairing-trust.md) §7.

## 12. Personal versus shared settings

Requirement T4 fixes the shared set; everything outside it is per phone, and that is not negotiable — forcing a subtitle track or a volume onto another person's phone is a bug.

| Shared, through the tuple | Per phone, never leaves the device |
| --- | --- |
| Play / pause | Volume, mute |
| Seek (including "skip 10 s", which is `SEEK`) | Subtitles on/off, styling |
| Playback speed (`SET_RATE`) | Subtitle and audio track selection |
| Episode (`NEXT_EPISODE`, `PREVIOUS_EPISODE`) | Audio delay, below |
| Title (`LOAD`) | Brightness, PiP, orientation, external player |
| Control policy, membership | "Sound on one phone" selection, below |

**"Sound on one phone".** Honest status: **the contract has no field for it** (see Contract deltas). It is implemented locally as *every phone except one mutes itself*. The user picks the audible phone in the room sheet, which shows "playing sound"; every other phone mutes on entering, so a late joiner is muted by its own default rather than by an instruction; if the chosen phone leaves, the sheet shows its audio owner as `LEFT` and offers a new pick. This works and needs no protocol change, but it rests on each phone agreeing who was chosen — until the proposed field lands, treat it as a room-scoped UI convention, not distributed state.

**Per-phone audio delay.** Purpose: align this phone's audio to a device whose output lags (a TV fed by another phone, a Bluetooth speaker), or align two phones by delaying the earlier one. Media3 exposes **no public audio-offset setting** — unlike VLC, ExoPlayer has no global A/V delay API.

| Approach | How | Limits |
| --- | --- | --- |
| Delaying `AudioProcessor` | A processor that holds input in a ring buffer for N ms (prepending silence at start, then passing through), inserted via a custom `RenderersFactory` / `DefaultAudioSink.Builder().setAudioProcessorChain(...)` | Delay only. The media clock derives from the audio sink, so `player.currentPosition` shifts by N and the drift loop **must** subtract it or it will seek-correct a phantom error. Costs N ms of latency and ~176 KB per 100 ms at 44.1 kHz stereo 16-bit. No effect on passthrough |
| Scheduled start offset | Not viable: the renderer schedules audio against the media clock, so delaying audio relative to video needs the same sink-side buffering, and faking it with seek offsets desynchronises video and subtitles | Rejected |

State in the UI, not a footnote: useful range roughly 0–500 ms; never negative (advancing audio means dropping samples, which clicks); Bluetooth output latency is reported imprecisely (`AudioTrack.getTimestamp`, `AudioManager` properties), so an "auto-calibrate" button would be guessing — **validate in Stage 0** before promising one. The value is per phone, stored locally, applied at the next prepare, and **never** part of the tuple: the room neither knows nor cares.

## 13. Multi-room isolation

Two rooms can exist on one LAN and both stream the same file from the same phone (Requirements §4.3, accepted by §11 test 3). They are isolated by construction:

| State | Scope | Why it cannot leak |
| --- | --- | --- |
| `roomId` | per room | Only in `RoomSummary`/`RoomState`/`RoomInvite`; a phone is in at most one room at a time (T5: one foreground room, still serving) |
| `term`, `command_seq` | per room per term | Owned by that room's host; a foreign host's term is never adopted because we hold no room with it |
| The tuple, `joined_seq` | per room | Written only by that room's host, which also assigns `joined_seq` at join |
| `streamToken` | per `(mediaId, viewer, source)` | Unrelated tokens; both count against `MAX_STREAMS_PER_SOURCE` |

`θ` per peer is transport-level and shared across rooms, correctly: an offset is a property of the link. The consequence that bites: two rooms each watching 3 streams from one source need 6 against a default ceiling of 4 (`MAX_STREAMS_PER_SOURCE`), so the sixth viewer gets `BUSY` with `Notice(STREAM_LIMIT)`. Fixes are the owner's ceiling (1–8, M3) or `LOAD` to another owner's copy — never a shared stream, because position is per viewer (S3). Structurally, `RoomCommand` carries no `room_id`: safe only via the one-room-per-phone invariant plus §5.1 check 1 (authoritative only from the host of the room we are in), the second being the load-bearing one for a stray frame.

## 14. Failure matrix and the deterministic harness

**Failure matrix.** Mapped to Requirements §11 tests 4 ("Pause and seek reach all room members, and a late member joins at the right position") and 5 ("Disconnecting the source, room host or network host produces the behaviour in section 4"), with the drift rows carrying the §9 target of under 250 ms for 95 % of the time.

| Fault | Detected by | Behaviour | Wire evidence | Test |
| --- | --- | --- | --- | --- |
| Command lost | seq gap | Applies the next one; absolute tuple makes the gap harmless; the 2 s `RoomState` covers it | `command_seq` jump | 4 |
| One member slow | `RoomReady(ready=false)` | Stays `BUFFERING`, catches up by seek; host extends once, then continues without it | `RoomReady`, new `command_seq` | 4 |
| Late joiner, playing or paused, command pending | join during a pending command | Projects `p(now + prepare)` from the snapshot and acts at `E`; the room is untouched | `RoomState`, `RoomReady` | 4 |
| Member starved for minutes | repeated `Starved` | `Notice(BUFFER_STARVED)`, keeps membership; host offers `LOAD` to another copy | `StreamStats`, `Notice` | 4 |
| Drift 100–1000 ms | 1 Hz drift loop | Rate nudge ≤ ±3 %, dwell 2 s; host records the reported drift | `drift_ms` | §9 |
| Drift > 1000 ms | drift loop | Scheduled seek repair | `drift_ms` spike, then zero | §9 |
| Host leaves gracefully | `RoomLeave` from host | Stays `PLAYING`, election, successor claims | `RoomLeave`, `RoomClaim` | 5 |
| Host disappears | `PEER_TIMEOUT_MS` | Stays `PLAYING`, staggered claim with `term + 1` and `last_state` | `RoomClaim`, `RoomClaimAck` | 5 |
| Two claimants, one term | term, then `deviceId` | Adopt the winner, loser steps down | two `RoomClaim`s, one accepted | 5 |
| Command from superseded host | term before seq | Drop, `STALE_TERM` | `term` | 5 |
| Whole network gone | interface down, all links lost | Keeps playing locally, no claim; rejoin per [`03`](03-discovery-pairing-trust.md) §7, then one `PLAY` at the host's projection | `NETWORK_LOST`, `RoomState` | 5 |
| Source gone (host fine) | media socket failure | Plays out buffer, then stalls; host `PAUSE`s at the projection. If the source was also the host: election first, then `LOAD` another copy or `ROOM_NOT_FOUND` | `StreamClosed`, `Notice(SOURCE_LEFT)`, `RoomClaim` | 5 |

The quantitative claim test 4 and the §9 target must check: p95 drift under 250 ms. The budget is `DRIFT_DEADBAND_MS` (100) + clock uncertainty (≤5) + measurement noise (~10) + nudge undershoot (~15) ≈ 130 ms — a factor of two of margin. If that margin disappears, the constant to revisit is the deadband, not the offset estimator.

**The harness.** `core:room` is JVM-testable because every input is injected: `FakeClock` whose `now()` only the test advances; `FakePlaybackPort`, where `positionMs` is a pure function of `(state, rate, elapsed, seeks)` with injectable stall; `FakeLink`, a per-peer queue with configurable delay distribution, loss, duplication, reordering and `partition(peers)`; and `FakeNetwork`, one switch failing every link in the same instant, which is behaviourally different from a peer failure. Seeded generators plus `FakeClock` as the only source of `now` make a failed run reproducible from its seed and event log. Properties worth asserting, in the order worth writing them:

1. **Ordering.** No member ever applies a command below the current term, and `appliedSeq` is strictly increasing within a term, for every duplication/reordering setting.
2. **One host per term.** At most one member is host at any instant, checked by replaying the trace rather than by inspecting code.
3. **Handover continuity.** After a host loss the position error stays under `DRIFT_RATE_ZONE_MS` and converges inside `DRIFT_DEADBAND_MS` in a bounded number of ticks.
4. **Gate bound.** No member applies a command later than `first_issue + BUFFER_GATE_TIMEOUT_MS + COMMAND_LEAD_MS`, with no more extensions than the arithmetic allows.
5. **Convergence.** From injected drift `d`, tier 1 reaches `|drift| < DRIFT_DEADBAND_MS/2` in at most `ceil(|d|/(DRIFT_RATE_MAX × DRIFT_CHECK_INTERVAL_MS)) + 1` windows, with no rate change inside a dwell window.
6. **Repair cadence.** At most one seek per member per `DRIFT_RATE_MIN_DWELL_MS`; a seek storm is a test failure, not a performance note.
7. **Clock resilience.** ±1 hour wall-clock jumps and a 600 s suspend/resume gap leave the offset table, tuple and drift series unchanged, modulo the one discarded post-resume sample.
8. **Determinism.** Replaying an event log twice yields byte-identical state serialisations — the property that makes every other property debuggable.

## Contract deltas — reconciled

Every gap below is closed in [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).
Numbering kept so that references in the body still resolve.

| # | Gap | Resolved as |
| --- | --- | --- |
| 1 | `RoomCommand` carries no `room_id` | rule `R11`: commands and claims are authenticated by the socket, and a phone is in one room per role |
| 2 | the sound-on-one-phone choice is not on the wire | `RoomState` field `9 sound_only_on_device_id`, §4.5 |
| 3 | a lost election tie looks like a stale term | `ReasonCode` 23 `CLAIM_LOST` |
| 4 | the buffer-gate extension rule is unstated | rule `R12`: a re-issue is a new `command_seq`, bounded by `BUFFER_GATE_TIMEOUT_MS` |
