# ADR-0009 — Playback commands are scheduled in the future and repaired by tiered drift correction

- **Status:** Accepted
- **Closes:** requirements §6 ("how playback stays together"), §9 target of 250 ms
- **Affects:** `core:room`, `core:player`

## Context

Synchronising playback is the part of this app most likely to be subtly wrong. The
requirements already sketch the answer — measure clock differences, let the room host hold
the state, schedule slightly ahead, then compare and correct — but leave three things open:
what "slightly" means, what "correct" is allowed to do to the picture and the sound, and how
a slow phone is handled.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Apply commands on arrival | Trivial | Arrival jitter of 20–80 ms is directly visible as a stagger; no amount of ordering fixes it |
| Schedule in the future on the host's clock | Every phone has the same deadline; jitter is absorbed by the lead time | Requires an accurate clock offset before the first command, so joining must include a burst of clock samples |
| Stream relayed through the host | "One timeline" | Doubles hops and latency, puts the room behind one uplink, and violates §3 |
| Correct by seeking only, when drift exceeds a threshold | Simple, exact position | A seek is a visible stutter; doing it once a minute is worse than a small constant offset |
| Correct by nudging playback rate, then seeking as a last resort | Invisible for small drift | Rate changes colour the audio if pushed too far, so it needs a cap, a deadband and a dwell |

## Decision

Three mechanisms together:

1. **Offset measurement** over the control channel with the four-timestamp exchange, keeping
   the minimum-RTT sample of a burst, rejecting samples above `CLOCK_MAX_ACCEPTED_RTT_MS`,
   smoothed with `CLOCK_SMOOTHING_ALPHA`. All sync arithmetic uses
   `SystemClock.elapsedRealtimeNanos`, never wall clock.
2. **Scheduled application.** The host sets `effective_at_host_ns = now + COMMAND_LEAD_MS`
   (600 ms) and every member acts at that instant, not on receipt. The lead time must exceed
   the p99 control RTT or phones visibly stagger.
3. **Tiered repair** on a 1 Hz loop: below `DRIFT_DEADBAND_MS` (100 ms) do nothing; below
   `DRIFT_RATE_ZONE_MS` (1000 ms) set the playback rate to remove `DRIFT_RATE_GAIN` of the
   drift, capped at `DRIFT_RATE_MAX` (±3 %), pitch-preserved, and not re-set inside
   `DRIFT_RATE_MIN_DWELL_MS`; above 1000 ms seek to the expected position.

A slow member is handled by the buffer gate: it must report `RoomReady` with
`buffered_until_ms` at least `BUFFER_GATE_AHEAD_MS` past the pending position, or
`BUFFER_GATE_TIMEOUT_MS` (10 s) expires and the room proceeds without it. The laggard then
catches up by seeking — it is behind, visible only to its own owner, rather than holding up
three other people.

## Consequences

| | |
| --- | --- |
| **Positive** | The three numeric tiers give a clear contract for "how together is together", and the 250 ms target in §9 is met with a deadband that is a quarter of it. Pitch-preserved rate changes make corrections inaudible in the 100–1000 ms band, which is where most drift lives. |
| **Negative** | A room needs a clock offset before its first command, so joining costs a burst of samples — a join that skips this shows up as a permanent 30–80 ms offset that no repair loop will remove. Rate nudging interacts with the "sound on one phone" case, where a stray ±3 % is audible against the other phones' silence. |
| **Follow-up** | The thresholds are starting values. Stage 0 must measure real p99 control RTT and real per-command jitter on a 5 GHz link and on a 2.4 GHz hotspot, and the constants table is edited with the measurements, not with an opinion. |
