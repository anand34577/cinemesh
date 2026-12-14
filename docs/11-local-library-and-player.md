# The local library and the local player

The library screen used to be believable and not truthful: twelve demo titles from
`core/domain/Demo.kt`. It is now the folders the user picked, scanned, stored, and played. This
document says what runs, in what order, and what was measured on the two-device bench.

The demo catalogue is still in the tree. Previews and the feature-module tests use it; nothing at
runtime does.

## The path, in order

```
system picker ─▶ takePersistableUriPermission ─▶ MediaFolders (prefs)
      │
      └─▶ LibraryRepository.addFolder(treeUri)
                │
                ├─▶ SafScanner.scan(tree)                 walk the tree, depth-first
                ├─▶ ScanDiffClassifier.classify(...)      added / touched / moved / removed
                ├─▶ OwnedMediaRow per file                id, hash, parsed title, probe
                └─▶ publish()                             mergedPage() ─▶ LibraryItem
```

| Step | Code | What it decides |
| --- | --- | --- |
| picker | `CineMeshApp` + `ActivityResultContracts.OpenDocumentTree` | the folder, and the persisted grant that outlives a reboot |
| store of folders | `MediaFolders` | a tree uri list in `SharedPreferences`; losing it costs one picker trip, not the library |
| walk | `core:library` `SafScanner` | videos only, cycle-safe, one unreadable folder cannot fail the scan |
| diff | `core:library` `ScanDiffClassifier` | a half-walk never tombstones; a moved file keeps its id |
| row | `LiveLibraryRepository.buildRow` | `mediaId`, `contentKey`, title from the filename, duration and height |
| read back | `CineMeshDatabase.mergedPage` | the same query a peer's catalogue will feed |
| play | `LocalPlayerScreen` | ExoPlayer on the document uri (ADR-0017) |
| resume | `LibraryRepository.recordProgress` | every 5 s and on teardown, then a re-read |

## Identity

- **`mediaId`** is minted once from `SHA-256(documentId)`, first 16 bytes, Crockford base32 — 26
  characters, the contract's `MediaId`. Derived, not random, so a rescan of the same document never
  produces a second title.
- **`contentKey`** is the quick hash (ADR-0011) as lowercase hex. Two copies of one film on one
  phone collapse into a single entry in the merged view; a file that has not been hashed yet groups
  by `'m:' || media_id` and stands alone, which is what the merged view's `COALESCE` is for.
- **Tombstones** are read alongside the live rows and handed to the diff, so a file that was deleted
  and put back is re-adopted under its old id and keeps its resume position.
- **A tombstone whose file is still there is revived by hand.** The classifier calls such a row
  "unchanged" — same document id, size and timestamp — and an unchanged row costs no write, which is
  right for a live row and wrong for a deleted one: it would keep `deleted = 1` and the title would
  stay invisible. That is the path "stop using this folder", then pick it again, depends on.

## What the owner decides

Nothing is published by being scanned. What a peer may see is a separate decision, made in two
places, stored as intent and derived into the one grant table ([ADR-0018](adr/0018-owner-controls-what-is-shared.md)):

| Where | Control | What it does |
| --- | --- | --- |
| Settings → **What you share** | a switch per folder, plus "Stop using this folder" | publishes or withdraws every title in that directory; the line above the list is the total (`37 of 71 titles are visible to your group`) |
| Library → a title's sheet | **Shared with your group** | hides one film inside a published folder, or publishes one out of a withdrawn folder |

A title nobody else can see carries a `PRIVATE` marker on its poster and says "private to this phone"
to a screen reader, so the owner can see the state of their library at a glance rather than opening
each title.

`SharePolicy.decide` resolves the two inputs, `reconcile()` writes `owned_grant`, and the marker on
the poster reads the same decision list — screen and table cannot disagree. Reconcile runs after
every scan, folder switch and title switch, and logs one line: `share: 70 of 71 titles visible to the
group`.

Two rules worth knowing:

- **A folder written by an older build reads as not shared.** An upgrade must never widen what a peer
  can see; the folder shows up paused with one switch.
- **A pin outranks its folder, and is dropped when it agrees with it.** Hiding a film, then unsharing
  the whole folder, then sharing the folder again leaves that film still hidden — which is what the
  owner meant both times.

## What the screens say when there is nothing

An empty grid now has two causes that need two different sentences, and `publish()` asks the trusted
set which one it is. A phone with no folder and no group gets `NO_FOLDER` — "No folder yet", with
"Choose a folder" as the action, because its own titles are the thing it can add. A phone that is in a
group whose phones share nothing right now gets `NO_SHARED_TITLES` — "You're in a group, but nobody
has a folder this phone can see. Ask a friend to turn on sharing, then look again." The action
appears twice on the first case: as the empty state's main action, and as a quiet "Add folder" beside
the sort control once there are titles.

That distinction was a real bug before it was copy. `scan()` returned early when the folder list was
empty and wrote the empty state itself, so a viewer with no folder of its own — the tablet, the whole
point of the feature — never read the merged view at all: the friend's 70 titles were in the database
and the grid said "No folder yet". It now reconciles and publishes either way, and the grid is the
merged view on every phone.

## Artwork: a frame, not a logo

A poster is a frame of the film, taken a third of the way in — the first second of a film is
routinely black, a fade, or a title card, and a black tile reads as a broken tile. Three things
produce one, and the card asks a single question: *is there a file for this id?*

| Where it comes from | When | Who paints it |
| --- | --- | --- |
| `PosterExtractor` on the file itself | on the owning phone, after a scan, on demand | the grid, the continue row, the sheet |
| a peer's `PosterReply` | the viewer asks for a frame it cannot decode, because it has no bytes | the same three places, identically |
| the duotone | while neither exists, or for a title whose file has no keyframe | the fallback, and it is a fallback |

The work is a queue, not a pass: extraction opens a container, seeks and decodes — 200–400 ms each —
so it runs two at a time on IO and publishes one frame at a time. A grid that is already on screen
fills in as it goes; seventy titles never block the main thread. A hit in `poster_cache` with the file
present costs one row read, which is why a launch over a full library settles in a second or two.

**A poster is as private as the film.** The serving side answers a `PosterRequest` only after
`grantAllows(mediaId, peer)`, so hiding a title also hides its frame: there is no artwork path that
bypasses the grant table. The file name carries the revision (`{mediaId}_{rev}.jpg`), so a re-extracted
frame is a new file and a stale one can never be served; an owner that re-extracts is re-asked for
because the catalogue's `poster_rev` moved.

`PosterImages` decodes with `inSampleSize` chosen from the tile, holds about twenty frames in an LRU,
and does it off the main thread — a 480 px JPEG is 25–40 KB on disk and one allocation in memory.

## Decoding: hardware, then software

A phone's hardware decoder is fast, cool, and opinionated. 10-bit HEVC is the ordinary case that
breaks it: the decoder opens, inspects the profile, and reports the *format* as beyond its
capabilities. That is a playback error, not a broken file, so the session rebuilds itself on the
platform's **software** decoders (`c2.android.*` / `OMX.google.*`, selected by `softwareOnly`, never by
name) and resumes at the position it had reached. The subtitle then reads "… · software decoding",
because a phone doing this in software gets warm and drops frames, and the user deserves to know why.

`setEnableDecoderFallback(true)` is also on: it covers the cheaper case where a phone has a second
hardware decoder that can open what the first refused. The two mechanisms are different — one retries
inside Media3, the other rebuilds the player — and the second is what a 10-bit file needs.

What this cannot do is invent a decoder. The Realme Pad on the bench has neither a Main10 hardware
decoder nor a Main10 software one: both were tried and both refused, and the card says so in one
sentence. Matching a player that bundles its own decoder (MX Player, VLC) would mean shipping an
FFmpeg extension — an NDK build and a licence question, recorded as a follow-up rather than pretended.

## The player

One screen, `PlayerScreen`, for a local file and for a peer's stream: what differs is the
`PlayerSession` it is handed, never the chrome.

| | |
| --- | --- |
| **Edge-to-edge, and it knows it** | the picture runs to the screen edges; every control is padded by `statusBarsPadding`/`navigationBarsPadding`, so the title sits under the clock, not in it. The system bars hide while the film plays (`ImmersiveBars`, transient-by-swipe) and come back with the chrome — fullscreen means hidden, not black stripe under a status bar |
| **The chrome gets out of the way** | a tap toggles it; it stays while paused or while a thumb is on the bar, and leaves after 3.5 s of playback. It fades in 180 ms rather than appearing |
| **Every second is reachable** | a custom `ScrubBar` (played accent, buffered grey, 14 dp thumb) takes a tap anywhere on the track and a drag that follows the finger before the player has seeked, plus horizontal drag anywhere on the picture (a full swipe is a tenth of the film), plus ±10 s buttons, plus double-tap left/right |
| **The numbers read like a player** | `m:ss` under an hour, `h:mm:ss` over it, `0:32 / 23:40`; a live clock under the thumb while scrubbing with "Release to jump to …" |
| **Speed** | a pill showing `1×`, a menu of Normal, 0.5–2×, applied through `PlaybackParameters` |
| **Failure says what to do** | the code is mapped to one sentence by cause: decoder (`ERROR_CODE_DECODING_FAILED` → "This phone's decoder can't handle this file — 10-bit HEVC is the usual reason. It still plays on the phone that owns it."), decoder after the software retry (both refused, said so), link (`IO_`/`NETWORK`/`TIMEOUT` → "The phone serving this stopped sending…"), anything else → "Playback stopped: this file could not be read." |
| **Both sources** | a local `content://` uri through Media3's default source; a peer's `https://…:47801/v1/media/{id}` through the pinned `ProgressiveMediaDataSource`, with **no** MIME type supplied (a guessed `video/*` would break an mkv), and a token renewal hook on the loader thread |

The status-bar overlap the user reported is exactly the first row: the old player drew its title at
`y = 0` on a window that did not reserve the insets, so the film's own header sat under the clock. The
fix is not a padding on one screen — it is that the player is the only surface that goes edge-to-edge,
and it is the only one that owns its insets.

## What was measured, on two phones

Phone: motorola edge 60 pro (API 37) with `/sdcard/Anime` and 71 titles. Tablet: Realme Pad RMP2103
(API 30), no folder of its own — the viewer, which is the case the feature exists for.

| Step | Evidence |
| --- | --- |
| Pair, then catalogue | phone `catalog: sent 70 titles`; tablet `catalog: 70 titles from 4n6e7w` |
| Viewer's grid | tablet: `70 titles from 1 phone`, every card `on CineMesh on motorola edge 60 pro`, no PRIVATE badge (a peer's privacy is not the viewer's to see) |
| Ask for a stream | phone `media server listening on 47801`, `stream: opened 'Free! Dive to the Future' for CineMesh on RMP2103` |
| Bytes | phone `serve: media 206`; tablet's player header `Playing from CineMesh on motorola edge 60 pro`, duration `23:40`, scrub bar live |
| Decoder limit | tablet `format_supported=NO_EXCEEDS_CAPABILITIES` (HEVC 10-bit) → the decoder sentence above; the same title plays on the phone that owns it |
| Privacy, live | hide one title on the phone: `stream: stopped 1 live stream(s) after a withdraw`, `catalog: sent 69 titles`, `share: 69 of 71`; the tablet's grid goes `16 of 70` → `16 of 69` in the same second |
| Privacy, restored | re-share it: `share: 70 of 71`, and the tablet is back to 70 |
| A restart is not leaving | install and relaunch both: host resumes with a fresh code, member re-dials from its saved group file (`4f42n0kbj0wjm` / `member` / host id) and the tablet shows `70 titles from 1 phone` again |

Four bugs were found by that run and fixed, each one a case of a component trusting an input the
other component had not written yet:

1. **The join prompt only existed on the Devices tab.** A host looking at its library let the 60 s
   window expire, and the joiner was told "the host declined the join" — a sentence about a decision
   nobody made. The app now switches to Devices when a request arrives, and an expired window travels
   as `PAIRING_EXPIRED` with "nobody answered on the other phone in time".
2. **`FOREIGN KEY constraint failed` on the first catalogue page.** `remote_catalog_entry` names its
   owner in `device`, and trust can land a beat after the page. The page now creates its owner's row
   inside its own transaction.
3. **The trust set only existed in a file.** `peer_trust` — what `GROUP` grants resolve against and
   what `v_source` joins — was never written, so a paired phone's grid stayed empty and its stream
   requests were refused as untrusted. `mirrorTrust()` writes it on every change and once at launch.
4. **A member could not say what it belonged to.** The challenge carries the host's group id and the
   joiner dropped it, so a member's group file was never written: after a restart it was solo again
   while still trusting the host. The joiner now keeps the challenge's group, and the file records
   the role and the host to dial.

## What was measured, on the bench

Phone: motorola edge 60 pro, API 37, `/sdcard/Anime` chosen in the picker.

| Step | Evidence |
| --- | --- |
| Scan | `logcat -s CineMesh`: `scan primary:Anime: 71 files, +71 ~0 >0 -0` |
| Grid | Library: `71 titles from 1 phone`; filenames parsed to `Free! Dive to the Future, S1 E12 · 23M`; every card says `This phone` |
| Play | tapping a poster opened the player and the position moved `0:00 → 0:13` against a `23:40` duration |
| Resume | `Done` then Home: `71 titles from 1 phone · 1 started`, `Continue watching: … 0 of 23 minutes in` |
| Resume for real | `Continue` reopened the film at `0:20`, not `0:00` |

Two bugs were found by that run and fixed:

1. **`no such column: g.content_key`.** The merged select ordered by `g.content_key`, but the
   grouped CTE exposes `group_key`; the alias only exists in the outer projection. Every library
   read crashed the app until it was corrected to `g.group_key`. The schema tests assert on the
   text of the statement, which is why they passed — the statement had never been executed against
   a real SQLite. `publish()` now reports a failed read as `LibraryState.Failed` instead of letting
   it escape to the caller's coroutine, so the next mistake of this kind is a card with a next step,
   not a closed app.
2. **A recorded position was invisible.** `recordProgress` wrote the row and never re-read the page,
   so `Continue watching` stayed empty until the next scan. It now re-reads after the write.

## What was measured for the share controls

Same phone, same folder. Each line is one action and the log line it produced:

| Action | `share:` | Screen |
| --- | --- | --- |
| folder switched **on** | `71 of 71 titles visible` | `71 of 71 titles are visible to your group`, `71 titles, 71 shared` |
| one title's **Shared with your group** switched **off** | `70 of 71` | that poster gains `PRIVATE`; its sheet reads "Private to this phone" |
| folder switched **off** | `0 of 71` | every poster is private |
| folder switched **on** again | `70 of 71` | the pin survived the round trip — which is the whole reason intent is stored apart from the grant |
| **Stop using this folder** | `0 of 71` | Settings: "No folder yet"; the library asks for one |
| the folder picked again | `70 of 71` | `71 titles from 1 phone`, the same title still private |

The last two also exercise the revive rule above: without it, re-picking the folder would have left
all 71 rows tombstoned and the log would have said `0 of 71` with an empty grid — which is exactly
what it did before the fix, on the device.

## Known quirks of the bench

- **The Realme Pad's system file picker ignores injected touches.** `input tap`, `input swipe` and
  `motionevent` all reach the app but are dropped by `com.google.android.documentsui` on that ROM;
  the phone's picker accepts them. So the tablet's folder has to be chosen by hand, once. Nothing in
  CineMesh is implicated: the picker is system UI, and the rest of the tablet's path (scan, grid,
  play) is the same code that was measured on the phone.
- The picker opens on the storage root, which that ROM marks "Can't use this folder". Pick a folder
  below it; the root is not grantable by design.
- A folder chosen is recursive: picking `/sdcard/Anime` picks up `S1`, `OVAs` and the loose files
  next to them.

## Not built yet

| | |
| --- | --- |
| Subtitles | `SubtitleSidecars` finds them; the player shows none |
| Per-device sharing | the scope and its `device_ids` column are ready; there is no checklist of trusted peers in the sheet yet |
| Rescan triggers | a scan runs at launch and after adding a folder; nothing watches the folder for changes |
| Hidden-title filter | hidden titles are marked on their poster, but there is no filter chip that lists only them |
| Codec pre-flight | a viewer is told its decoder cannot handle a title only after it asks for the token; `CatalogEntry` carries no codec yet |
| Peer resume positions | a peer's title has no resume row, so `Continue watching` only holds this phone's own films |
| Subtitles over a stream | the media server serves the sidecar routes; the player still shows no track |
| Loopback relay in the UI | built and tested, but nothing in the app launches an external player yet |
