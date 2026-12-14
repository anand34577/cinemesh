# 0019 — Watching a peer's file: a full page, a mirrored trust set, and one player

## Status

Accepted, implemented. Measured across two physical devices on one Wi-Fi (see
[`../04-media-streaming.md`](../04-media-streaming.md) §11 and
[`../11-local-library-and-player.md`](../11-local-library-and-player.md)).

## Context

Every piece of peer playback existed and none of it was connected. `core:mediaserver` served ranges
with tokens, `core:player` owned the only pinned client allowed to reach `47801`, the merged-view
query already unioned `remote_catalog_entry`, and the grant table was enforced on advertise. What was
missing was the two messages and the three decisions that turn those parts into "a friend's film
plays here".

Three decisions could each have gone another way, and each one shows up as a user-visible bug when
answered wrongly.

## Options

**Q1: how does a peer's catalogue arrive — a page, or deltas?**

**A.** `CatalogDelta` messages: entries added, entries removed, keyed by a per-owner version.
**B.** One `CatalogPage` per (re)link and after every change, replacing that owner's rows wholesale.

**Q2: what does a viewer's grid read?**

**A.** Only `owned_media`, with each row carrying its peers as sources: a viewer sees the titles it
owns, and a friend's titles appear only if the viewer happens to own the same film.
**B.** Every source: `owned_media` plus the trusted peers' `remote_catalog_entry`, which is exactly
what `v_source` already unions, with a source list per title.

**Q3: whose player runs a peer's stream?**

**A.** A second player screen, because the source is a URL rather than a document uri.
**B.** The same player screen, handed a different `PlayerSession`.

## Decision

**Q1 — B, a full page.** A page is authoritative for its owner, which is the property every later
question depends on: a title that is withdrawn must vanish from the viewer's grid, and a delta stream
cannot distinguish "removed" from "the message that said so never arrived". The page is written in one
transaction and the rows are replaced, so a viewer never holds half a catalogue.

The cost is bandwidth per change — 70 entries, a few kilobytes, on a LAN. The savings of deltas
(about 30×) buy nothing there, and deltas would need per-owner sequencing, gap detection and a
resync path. When a library is 5 000 titles this becomes worth revisiting; the message already
carries `catalogVersion`, so a delta is additive later.

**Q2 — B, every source.** This is the one that decides whether the feature exists. A viewer whose
phone has no folder of its own — the common case, the tablet on the bench — has no `owned_media` rows,
so A draws an empty library while the friend's 70 titles sit in the database. The merged view already
answers the union, so the grid, the search, the filters and the "who has it" line are the same code
on both kinds of title.

The consequence is that a title's identity is its content, not its owner: the row's *preferred* media
id is whichever source ranks first (local, then online, then spare streams), and the taps that follow
name the phone they were aimed at. `LibraryItem.sources` is therefore built from `v_source`, not
assumed to be "this phone" — the earlier hardcoded single source made every remote card claim to be a
local file and fail on the tap.

**Q3 — B, one player.** The difference between a local film and a peer's is the `PlayerSession` it is
given: a `content://` uri through `DefaultMediaSourceFactory`, or an `https://` uri through the pinned
`ProgressiveMediaDataSource` with no MIME type supplied (a guessed `video/*` breaks an mkv). Everything
else — insets, chrome, gestures, speed, resume reporting — is written once, so the local and remote
paths cannot drift.

Two supporting rules were needed to make this hold on a real device:

- **The trust set is mirrored into SQLite.** Trust is anchored in the pairing keys and lives with the
  pairing code; the queries that act on it (`GROUP` grants resolving against `peer_trust`, and
  `v_source` joining the same table) read the database. With the mirror missing, a paired phone's
  grid stayed empty and its stream requests were refused as untrusted — deny-by-default working
  exactly as designed, on the wrong input.
- **A remote row's parent is created by the write that needs it.** `remote_catalog_entry` has a
  foreign key to `device`, and trust can land a beat after the first page on a fast link. The page
  therefore creates its owner's device row inside its own transaction, instead of failing the whole
  catalogue on an insert order two threads happened to pick.

## Consequences

| | |
| --- | --- |
| **Positive** | One grid, one player, one set of filters for both kinds of title. The viewer's library is the group's library, which is what "watch your friends' films" means. |
| **Positive** | Enforcement is unchanged and exercised on the device: hide a title and the phone logs `share: 69 of 71`, sends a 69-entry page, revokes the live token (`stream: stopped 1 live stream(s)`), and the viewer's grid drops to 69 in the same second. |
| **Negative** | The grid's cost is now (titles × sources) in one query with two correlated subqueries per group; that shape is the documented one (docs/08 §6, minSdk-29-safe) and it is fine at 70, unproven at 5 000. |
| **Negative** | A member's group file gained a role and a host id, so a restart can re-host or re-dial instead of coming back solo. Files written by the previous build have no role line and read as a member: safe (it dials, it does not advertise), but the first build after this one that opens an old file will show a host with no invite code until it starts a group again. |
| **Follow-up** | Deltas, if a library ever justifies them; a codec hint in `CatalogEntry`, so a viewer can be told "this phone can't decode it" before it asks for a token; and playback position for a peer's title, which is the owner's to keep today. |
