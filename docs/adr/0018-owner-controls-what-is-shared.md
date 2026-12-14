# 0018 — What the owner shares: a folder switch, a per-title pin, and one grant table

## Status

Accepted, implemented.

## Context

The library had no way to publish anything. `owned_grant` was created, indexed, resolved
(`grantAllows`) and documented as deny-by-default — "a title with no grant row is invisible; scanning
is not publishing" — but nothing ever wrote a row, so every title on every phone was invisible and
nothing in the UI could change that.

The owner now needs the controls a person actually expects before lending their library:

- publish a folder (the unit they chose in the picker), and withdraw it again;
- hide one film inside a published folder, or publish one film out of a withdrawn folder;
- see, at a glance, which of their titles nobody else can see;
- choose a single directory rather than "everything on my phone".

Three questions had to be settled, and each could reasonably have gone the other way.

## Options

**Q1: where does the owner's decision live?**

**A.** Expand it into `owned_grant` at the moment of the click: one row per title, `GROUP` scope,
deleted on withdraw. One table, nothing to keep in step.
**B.** Keep the decision and derive the grant. A folder flag (with the folder) plus a per-title pin
(new local table), resolved by one pure function into `owned_grant` writes.

**Q2: what does a freshly picked folder default to?**

**A.** Paused — the user must then publish it explicitly.
**B.** Published — picking the folder *is* the publishing act.

**Q3: how much per-peer granularity now?**

**A.** Full per-device selection (the contract's `DEVICES` scope, a checklist of trusted peers).
**B.** Group-wide (`GROUP`) now; the scope and its `device_ids` column stay exactly as the contract
draws them, so per-device is a UI change later, not a migration.

## Decision

**Q1 — B.** The decision is stored, the grant is derived (a folder flag beside the folder, a pin in
`share_override`), and `SharePolicy.decide` turns both into one decision per title which
`LiveLibraryRepository.reconcile()` writes. A reconcile runs after every scan, every folder switch
and every title switch, and it is idempotent: it reads the rows, decides, and writes the difference.

- A is fewer moving parts but wrong the moment a second input exists. A folder is "share everything
  here"; a pin is "except this one"; with A there is nothing left to say *except*, so a later folder
  toggle would silently overwrite a hand-hidden film. That is the one class of bug this feature
  cannot ship with: the switch on screen saying private while the table says shared.
- With B, `owned_grant` stays the single enforced truth — the table every media request reads, the
  table a `PermissionSnapshot` carries, the table `grantAllows` resolves against the trust set. No
  code that answers "may this peer see it" learned anything new today, and no query gained a branch.
- The pin is local-only, like the poster cache: it names no peer, never crosses the device boundary,
  and losing it costs the owner two taps. It is not a second source of authority, and the schema test
  asserts it carries no `scope` and no `device_ids`.

**Q2 — B.** Picking a folder in the system picker is the consent. The user stood in a dialog, chose
one directory out of their storage and tapped "Use this folder"; asking again afterwards would be a
second confirmation of the same act, and a library that looks empty after you shared it reads as
broken. "Scanning is not publishing" survives intact — scanning a folder that is already there
publishes nothing new, and the walk itself still writes no grants.

**Q3 — B.** `GROUP` for now. Everything is in place for `DEVICES`: the scope enum, the space-separated
`device_ids` column, `grantAllows` resolving it, and the trust set it resolves against. The missing
piece is a peer checklist in the sheet, and that is a rendering problem, not a schema one.

## Consequences

| | |
| --- | --- |
| **Positive** | One table answers access, one function answers intent, and the two cannot disagree because the second writes the first. The library's poster says PRIVATE exactly when the grant is absent, because both read the same decision list. |
| **Positive** | The schema change is additive and one statement: `share_override`, version 1 → 2, `CREATE TABLE` in `onUpgrade`. `owned_media`, `owned_grant` and `playback_history` are untouched, which the migration policy requires. |
| **Negative** | Two sources of intent to keep coherent (folder flag in preferences, pins in SQL). They are read together in one place, but they are two files to lose independently. |
| **Negative** | A reconcile is O(titles) SQL writes after every scan. At 5 000 titles that is 5 000 upserts on a scan that already walked a filesystem; it is not on any interactive path, but it is not free and should become a diff (write only changed grants) if it ever shows up in a profile. |
| **Follow-up** | A per-device checklist in the sheet (`DEVICES` scope), the search-bar filter for hidden titles, and the `SharingIndicator`'s folder count, which still comes from the streaming port and still reads 0. |
| **Follow-up** | A folder written by an older build reads as **not shared** on upgrade: an upgrade must not widen what a peer can see. The Settings panel shows it paused with one switch. |
