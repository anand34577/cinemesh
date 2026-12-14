# 08 — Library and data model

**Scope:** everything between "a folder exists on this phone" and "a tile appears in the merged grid": SAF scanning, filename parsing, content identity, the grant table, the Room schema, the merged-library query, posters, local history, data lifecycle and tests. All of it lives in `core:library` (module map §6), except the parser types, mirrored in `core:model`. Message names, `quickHash`, `GrantScope`, `TitleKind`, `TitleSource` and every numeric constant come from [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md). Two rules govern the document. **Contract R1:** no path, filename, volume id or SAF URI leaves the device — the only shared handle is `mediaId`, and filenames are stored and used locally only. **Deny by default:** a title with no grant row is invisible; scanning is not publishing.

---

## 1. Scanning with SAF

### 1.1 Roots, pickers, persisted permission

| Entry point | Contract | Use |
| --- | --- | --- |
| **Add folder** (primary) | `ActivityResultContracts.OpenDocumentTree` | one tree per invocation; the user picks `Movies`, an SD-card folder or a volume root |
| **Add folder again** | same | multiple roots by repetition — the tree picker is single-select by design |
| **Start at last location** | `DocumentsContract.EXTRA_INITIAL_URI` (26+) | convenience; ignore if a provider rejects it |
| **Add a single file** (optional) | `ACTION_OPEN_DOCUMENT`, `video/*` | films loose in Downloads; identical grant mechanics |

`ACTION_GET_CONTENT` is never used: it yields a copyable stream, not a durable tree. DocumentsUI is system-mediated, so the `ACCESS_LOCAL_NETWORK` runtime permission ([07](07-android-platform.md)) plays no part in file access — do not conflate them. After a pick: read the result flags, then `resolver.takePersistableUriPermission(treeUri, FLAG_GRANT_READ_URI_PERMISSION)` (it requires `FLAG_GRANT_PERSISTABLE_URI_PERMISSION` in those flags); read-only, never write. A lost grant is repaired by re-prompting the picker or by sending the user to storage settings. Persisted grants survive process death and reboot, but not uninstall, a provider clearing its data, or the user removing the folder in system storage. Reconcile `resolver.persistedUriPermissions` against the stored roots at every start; a missing root is marked `ACCESS_LOST` and surfaces `NoticeCode.ACCESS_REMOVED` with `ActionHint.OPEN_STORAGE_SETTINGS`. A per-package cap on persisted URI permissions exists (commonly 128 on AOSP builds — **validate in Stage 0**); with ≤ 8 roots it is distant, but a ninth root must be refused with a message rather than silently displacing the first. Root bookkeeping (tree URI, display name, last scan, file count, state) lives in `settings` under `library.roots` as JSON; a dedicated table earns nothing at this cardinality.

### 1.2 Traversal and cancellation

Depth-first with an **explicit stack**, not recursion: shallow in practice, but a misconfigured provider can report a cycle, and a stack lets us deduplicate document ids on the way in. Projection: `DOCUMENT_ID, DISPLAY_NAME, MIME_TYPE, SIZE, LAST_MODIFIED, FLAGS`.

```
enumerate(root):  stack ← [getTreeDocumentId(root)];  seen ← ∅
  while stack:                                     // cancellation point per directory
    pid ← stack.pop();  if pid ∈ seen: continue;  seen += pid
    resolver.query(buildChildDocumentsUriUsingTree(root, pid), PROJECTION, null, null, null)?.use { c →
      while c.moveToNext():                        // cancellation point every 200 rows
        n ← c.str(DISPLAY_NAME); m ← c.str(MIME_TYPE)
        if n startsWith "." or "._": continue
        if m == MIME_TYPE_DIR: stack.push(c.str(DOCUMENT_ID))
        else if isVideo(n, m): emit(FileRecord(id, n, m, c.longOrNull(SIZE), c.longOrNull(LAST_MODIFIED)))
    } ?: recordFailed(pid)
```

| Hazard | Handling |
| --- | --- |
| **Paging.** No offset API for SAF. The framework pages a `Cursor` through a `CursorWindow` (~2 MB), refilling as the position advances, so a 20 000-child directory arrives in several binder round-trips automatically | never call `getCount()` (it can force a full fill and double the cost); iterate `moveToNext()` and derive progress from the emit count |
| `SIZE`/`LAST_MODIFIED` null or 0, duplicated children (card readers do this), `sortOrder` ignored by most providers | treat size/time as unknown (force a hash next pass, diff by `(documentId, displayName)`); deduplicate and sort by `documentId` in Kotlin |
| `query` throws `IllegalArgumentException`, `SecurityException`, `DeadObjectException` | catch per directory, record `(parentId, class)` in `ScanResult.failedDirectories`, continue — one lost folder must not fail a scan |
| remote/metered providers (Drive, SMB bridges) | reject at pick time unless the authority is on-device; the app is offline by design |

Extension filter `.mkv .mp4 .m4v .webm .avi .mov .ts .m2ts .mpg .mpeg .wmv .flv .3gp .ogv` **and** `MIME_TYPE` starting `video/` — providers disagree about both, so check both. Cancellation is cooperative, checked once per popped directory and every 200 emitted children (`yield()` suffices; every provider `query` is a binder suspension point anyway). A cancelled scan **keeps what it committed** — a partial library is valid and the user asked to stop — but **deleted-file detection does not run** unless enumeration completed for every root, because tombstones from a half-walk delete the library. The scan generation is not advanced, so the next scan reconciles. Cursors close in `use`; stack and `seen` are dropped.

### 1.3 Incremental rescan by `(documentId, lastModified, size)`

| Case | Condition | Action |
| --- | --- | --- |
| **Unchanged** | same id, `lastModified`, size | keep `mediaId`, hash, poster revision; no I/O beyond the row read |
| **New** | id absent | new random `mediaId`, hash, parse, enqueue metadata probe |
| **Touched** | id matches, `lastModified` or size differs | keep `mediaId` (grants and history survive), re-hash, re-parse only if `title_source ≠ USER_CORRECTED`, bump `poster_rev` |
| **Moved** | id under a new parent | keep everything, update the parent reference |
| **Removed** | id absent from a *completed* walk | tombstone (§9), revoke grants, emit `CatalogDelta.removed` |
| **Provider blind** | `lastModified == 0` or size null | treat as touched; skip the hash only if both stored values still match |

`quickHash` is the fallback identity when a file is copied and the old id vanishes in the same scan: a "new" record whose hash equals a tombstoned record's hash inherits that `mediaId`, so grants and resume positions stay attached to content that merely left and re-entered scope.

### 1.4 How long a 5000-file tree takes

Budget for a mid-range 2021 phone on UFS 2.2, warm cache — engineering targets to measure in Stage 0, not platform facts.

| Phase | Work | Per item | 5000 items |
| --- | --- | --- | --- |
| Enumeration | one `query` per directory, ~1.5 ms per child row + 3 ms per directory | ~1.6 ms | **≈ 8 s** |
| Diff vs `owned_media` | indexed SELECT, batched 200 | ~20 µs | < 0.2 s |
| `quickHash` | open, read 2 MiB, SHA-256, close; **4-way parallel** on `Dispatchers.IO` | ~35 ms wall | **≈ 45 s** (≈ 175 s serial) |
| Parse | pure CPU | ~15 µs | < 0.1 s |
| Metadata probe (duration, height) | **deferred, low priority, thermal-gated** | ~120 ms | ≈ 10 min background |
| Poster extraction | **on demand**, visible tiles only | ~300 ms | one grid page ≈ 18 s, spread over scrolling |

Usable grid in **under 15 s**; hashes done well under a minute; enrichment runs in the background while the user browses. A warm rescan with nothing changed is under 2 s; 50 new files cost ~3 s plus 0.5 s hashing. Probe and poster work is never on the enumeration path — done serially inside the scan it turns 45 seconds into 12 minutes and burns battery for titles nobody opens.

### 1.5 Progress

```kotlin
data class ScanProgress(val phase: Phase,   // IDLE ENUMERATING HASHING COMMITTING ENRICHING DONE CANCELLED FAILED
    val rootIndex: Int, val rootCount: Int, val filesFound: Int,
    val filesTotal: Int?,                   // null while enumerating: there is no cheap honest total
    val filesProcessed: Int, val currentName: String?,   // display name only, never a path
    val elapsedMs: Long, val failedDirectories: Int)
```

`ScanCoordinator` (application-scoped) exposes `StateFlow<ScanProgress>`, emitted at most every 250 ms on a conflated flow plus once per phase change. The library screen shows a determinate bar during `HASHING` (`filesProcessed / filesFound`), indeterminate during `ENUMERATING`, a text row "12,340 files found · hashing 4,110", and Cancel. A scan outliving the screen continues in the app process; if the process dies it is simply re-run, since the diff makes that cheap — no work queue. `:service:sharing`'s `connectedDevice` foreground service, when alive, keeps it running.

## 2. Filename parsing

`FilenameParser` is pure Kotlin (types in `core:model`): no Android imports, no I/O. Input is a display name; output a `ParsedTitle`. Rules run in order; the first structural match sets `season`/`episode`, then tag stripping runs on the residue.

| # | Rule | Regex | Sets |
| --- | --- | --- | --- |
| 1 | `S01E03`, `S01.E03`, `S01E03E04` | `(?i)s(\d{1,2})[\s._-]*e(\d{1,3})(?:[-.]?e(\d{1,3}))?` | season, episode (first of a range), `episodeCount` |
| 2 | `1x03` | `(?i)(?<![\d.])(\d{1,2})x(\d{1,3})(?![\d.])` | season, episode |
| 3 | `Season 1 Episode 3` | `(?i)season[\s._-]*(\d{1,2})[\s._-]*(?:episode\|ep\|e)[\s._-]*(\d{1,3})` | season, episode |
| 4 | `EP03`, `Episode 3`, `E03` | `(?i)\b(?:episode\|ep\|e)[\s._-]*(\d{1,4})\b` | episode, season unknown |
| 5 | season pack `S02`, no episode | `(?i)(?:^\|[\s._-])s(?:eason)?[\s._-]*(\d{1,2})(?![\d\s._-]*e)` | season, episode unknown, kind `OTHER` |
| 6 | **year**, bare or bracketed | `(?<!\d)(19\d{2}\|20\d{2})(?!\d)` | `year`; **last** match wins |
| 7 | resolution and codec tokens | token list below | `videoHeight`, stripped |
| 8 | release tags | token list below | stripped |
| 9 | **absolute number** (anime): `… - 12`, `… - 07v2` | `[\s._-]+(\d{1,4})(?:v\d)?(?:[\s._\[]\|$)` | episode, season unknown |
| 10 | nothing matched | — | `kind = OTHER`, cleaned stem is the title |

Tokens. Resolution: `2160p|4K|UHD → videoHeight 2160`; `1440p|1080p|720p|576p|480p|360p → n`. Codec, stripped and never sent (`Capabilities.codecs` is advisory only): `x264|H.264|AVC|x265|H.265|HEVC|AV1|VP9|XviD|DivX`. Audio and HDR, stripped: `AAC2.0|DDP5.1|DD5.1|DTS|TrueHD|Atmos|FLAC|OPUS|MULTi|DUAL|10bit|8bit|HDR|HDR10|DV|DoVi|SDR`. Release tags stripped: `WEB-DL WEBRip WEB HDTV BluRay BDRip BRRip HDRip DVDRip REMUX PROPER REPACK REAL EXTENDED UNRATED UNCUT REMASTERED DC "Directors Cut" iNTERNAL LIMITED COMPLETE AMZN NF DS4K HMAX ATVP`, plus a trailing `-GROUP`, a leading `[Group]` and a trailing `[A1B2C3D4]` block. `.`, `_` and `-` runs become spaces; whitespace collapses.

```kotlin
data class ParsedTitle(val title: String, val season: Int?, val episode: Int?, val episodeCount: Int = 1,
                       val year: Int?, val kind: TitleKind, val videoHeight: Int?,
                       val confidence: Float, val rule: Int)   // confidence and rule are local only
```

Kind: `EPISODE` if `episode != null`; `MOVIE` if `year != null` and no episode; `OTHER` otherwise. Confidence 1.0 (rules 1–3), 0.85 (4–6), 0.6 (7–9), 0.3 (10) — it drives the "we guessed" flag and nothing else. An empty title stem falls back to the **parent folder's display name**, then `"Untitled"`. On the wire, unknown `season`/`episode` become `0` and `title_source = FILENAME`.

| Filename | kind | title | S | E | year | height | rule |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `The.Bear.S03E07.1080p.WEB-DL.DDP5.1.H.264-NTb.mkv` | EPISODE | The Bear | 3 | 7 | — | 1080 | 1 |
| `Dune.Part.Two.2024.2160p.WEB-DL.DV.HDR.HEVC-FLUX.mkv` | MOVIE | Dune Part Two | — | — | 2024 | 2160 | 6,7 |
| `Breaking.Bad.1x03.720p.BluRay.x264.mkv` | EPISODE | Breaking Bad | 1 | 3 | — | 720 | 2 |
| `Fargo.Season.5.Episode.8.1080p.AMZN.WEB-DL.mkv` | EPISODE | Fargo | 5 | 8 | — | 1080 | 3 |
| `[SubsPlease] Sousou no Frieren - 12 (1080p) [A1B2C3D4].mkv` | EPISODE | Sousou no Frieren | — | 12 | — | 1080 | 9,8 |
| `2012.2009.1080p.BluRay.x264-GRP.mkv` | MOVIE | 2012 | — | — | 2009 | 1080 | 6,7 |
| `Alien.1979.REMASTERED.DC.1080p.BluRay.x264-GRP.mkv` | MOVIE | Alien | — | — | 1979 | 1080 | 6,7,8 |
| `PXL_20240511_183000.mp4` | OTHER | PXL 20240511 183000 | — | — | — | — | 10 |
| `S01E03.mkv` | EPISODE | *(parent folder name)* | 1 | 3 | — | — | 1, fallback |
| `Cowboy.Bebop.-.05.[1080p].[Dual.Audio].mkv` | EPISODE | Cowboy Bebop | — | 5 | — | 1080 | 9,8 |

`EP`-only numbering (`One.Piece.EP1085…`) is rule 4: episode 1085, season unknown. An absolute number with a season present is rule 1 and keeps the season; the parser never maps absolute numbers to seasons — that needs a metadata service, and there is no network. **Correction:** the detail sheet edits title, kind, season, episode, year; saving sets `title_source = USER_CORRECTED` (`MANUAL` is for `kind = OTHER` files the user names themselves). Corrected values live in different columns from parsed ones (`title`/`season`/`episode` vs `parsed_title`/`parsed_season`/`parsed_episode`), so a rescan refreshes parsed columns and never touches corrected ones — including when `lastModified` changed or the file was renamed under the same `documentId`. If the `documentId` changed (moved root, provider rewrite), the correction is carried across by `quickHash` match. **Re-parse from filename** clears the corrected columns, resets `title_source` to `FILENAME` and refreshes `parse_version`; a parser release re-parses only rows whose `title_source = FILENAME` and whose `parse_version` is stale.

## 3. Content identity

**`quickHash`, exactly as the contract defines it:** `SHA-256(size_le64 ‖ first 1 MiB ‖ last 1 MiB)`, `QUICK_HASH_EDGE_BYTES = 1 MiB`; a file smaller than 2 MiB is hashed whole, once, after the size. Read through a `ParcelFileDescriptor` with one reusable 64 KiB buffer and a single sequential `MessageDigest` — never allocate per chunk. Cost is bounded at 2 MiB per file whatever the file size. **Why size plus head plus tail suffices:** the job is to recognise the same *file*, not the same film: two copies of one release are byte-identical, so both edges match trivially; a different encode differs throughout its `mdat`, so both edges differ and it is correctly a different file.

| Difference | Caught by | Result |
| --- | --- | --- |
| rename, copy, move, second device | nothing differs | **match** — the intended case |
| different release or re-encode | head bytes (encoder metadata, muxer tags) and tail | no match |
| truncated or partial download | `size_le64` | no match |
| re-muxed container | head bytes | no match, and that is the safe outcome: the byte ranges are not interchangeable |
| difference only in the unsampled middle | — | **false match**, last paragraph of this section |

**Collision reasoning.** A match needs equal 64-bit size *and* 2 MiB of identical sampled bytes: the size gate rejects essentially everything unrelated, and the residue is a SHA-256 collision on 2 MiB against a specific 256-bit target, 2⁻²⁵⁶ for a given pair. A false merge costs a wrong "play from" suggestion, never data, and it merges *sources*, never two files that both exist locally. It is not a security boundary: a peer may advertise any hash for its own file and mislead only the presentation of a title it already owns.

**A match between two phones.** Both entries stay. Nothing is deduplicated at rest — the local `owned_media` row and the remote `remote_catalog_entry` row keep their own `mediaId`, because `mediaId` is the only handle that crosses the device boundary and a peer's ids are never rewritten locally. What changes is presentation: both share a `content_key` (`"q:" + hex(quickHash)`), so §6 shows one title with two sources. Each `mediaId` stays valid, granted by its own owner, checked against its own grant — there is no "real one". The user chooses (long-press → **Play from**) or the rule below decides; a stored choice is keyed by `content_key`, so it survives rescans, renames and id churn.

| Order | Key | Direction | Why |
| --- | --- | --- | --- |
| 1 | `isLocal` | local first | no radio, no peer battery cost, zero hop |
| 2 | `online && accepting` | true first | an offline or refusing source cannot serve |
| 3 | spare `max_streams − active_streams` | high first | spreads load; a source at its ceiling stalls |
| 4 | `battery_pct` | high first | `LOW_BATTERY_STOP_PCT = 15` is a hard cut, so a 20 % phone loses |
| 5 | `thermal` | `NOMINAL < FAIR < SERIOUS < CRITICAL` | a throttled phone cannot sustain a stream |
| 6 | `hops` | low first | 0 local, 1 a peer reached directly on-link; a source reachable only through a third peer's advertised address counts 2 and is deprioritised — nothing is relayed through a third phone (00 §1) |
| 7 | `deviceId` | ascending | total-order tie-break, so every phone in a room agrees on the source |

Unknown values are neutral, never best: unknown battery 50, unknown stream count `max_streams`, unknown thermal `FAIR`. The tuple is computed on demand per title (sources ≤ `MAX_PEERS`), never stored; an explicit user choice outranks it. **The false positive, plainly.** A match between two files differing **only inside the unsampled middle** is a false positive: the hash says "same content", the bytes disagree. A difference in the last 1 MiB is *not* this case — the tail is sampled, so those files hash differently and stay separate. The failure needs identical size, identical first 1 MiB and identical last 1 MiB, which in practice means two cuts of one release sharing opening and closing credits. What the user sees: (1) the title lists a second source and nothing looks broken; (2) playing the peer's source plays *a different cut at the same timestamp* — a jump, a missing scene, subtitles out of line — and because resume is time-based (`StreamOpen.resume_at_ms`), never a torn frame; (3) the app never migrates a live session between sources, so the damage is bounded to one explicit choice; (4) one tap fixes it — **Not the same as my copy** sets `remote_catalog_entry.local_conflict = 1`, which drops that row out of the local content group so it stands alone as its own title. One local row, no contract change.

## 4. The grant table as data

The grant table is the single source of truth for "who may see what", queried on every media request (contract R2), so it must be an indexed lookup — not a scan, and not a snapshot expanded at grant time.

| Element | Representation |
| --- | --- |
| Entity | one `owned_grant` row per granted title: `(mediaId) → (scope, deviceIds)` |
| Scope | `GROUP` = every currently trusted device; `DEVICES` = exactly the listed ids |
| Resolution | **at request time**: `GROUP` resolves against `peer_trust` on each check, so a newly trusted peer gains access immediately and a revoked peer loses it without rewriting 5000 grant rows |
| Absence | denial — no row, no access, even for a trusted peer (R4) |
| Version | one monotonic `grants_version` per device in `settings`, bumped on every change; receivers keep `device.last_grants_version` |
| Revocation | delete the row, or remove one id from a `DEVICES` list (§9) |

The wire side carries versions, not diffs (contract §4.4): `ShareGrant` (40) adds or widens, `ShareRevoke` (41) removes, `PermissionSnapshot` (42) sends everything. A receiver applies a message only when its `grants_version` is strictly greater than the last applied one; on a gap it does not guess — it requests a `PermissionSnapshot`, with `CATALOG_FULL_RESYNC_MS` (900 000) as the backstop for anything that drifted. Deny-by-default has three enforcement points and all three must hold: **advertise** (`CatalogPage`/`CatalogDelta` filtered by the grant table, so an un-granted title is never described), **open** (`StreamOpen` re-checks trust → grant → limits in that order), **serve** (every `GET /v1/media/{mediaId}` re-checks token *and* current grant, so revocation stops a live stream within one request).

### 4.1 Who writes a grant, and what the owner controls

Nothing in the scan path writes a grant. Rows appear only when the owner publishes, and what they
decide is stored, not the grant itself ([ADR-0018](adr/0018-owner-controls-what-is-shared.md)):

| Input | Where it lives | What it means |
| --- | --- | --- |
| Folder published | beside the folder, under `library.roots` bookkeeping | "every title in this directory, as the picker chose it" |
| Title pin | `share_override` (local-only) | "this one, whatever the folder says" |
| Effective grant | `owned_grant` | the enforced answer, derived from the two above |

`SharePolicy.decide(titles, sharedFolders, overrides)` is pure Kotlin in `core:library` and resolves
them in that order: a pin wins over its folder, a folder decides the rest, a folder the app does not
know decides *no*, and a tombstoned title is never granted whatever else says otherwise.
`LiveLibraryRepository.reconcile()` writes the result and runs after every scan, folder switch and
title switch, so the table cannot lag the switch on screen. It is idempotent — it reads, decides and
writes the difference — which is also what makes it safe to run on start.

`share_override` is deliberately not a grant table: `media_id`, `visible`, `updated_epoch_ms`, and no
`scope` or `device_ids`, because it answers "what did the owner say" and never "may this peer open
it". The pin is dropped when it agrees with its folder, so it cannot survive as a stale exception to
a later folder change.

Picking a folder publishes it (ADR-0018, Q2): the picker is the consent, and a library that appears
empty after you shared it reads as broken. A folder written by a build that predates the flag reads
as **not shared**, because an upgrade must never widen what a peer can see.

## 5. Room schema (version 1)

Room with KSP, `exportSchema = true`, schemas committed under `schemas/`. One database `cinemesh.db`: local-only and peer-mirrored tables share it because the merged view is a join across both.

| Entity | Columns | Keys | Indices / FKs |
| --- | --- | --- | --- |
| `device` | `device_id`, `display_name`, `identity_pub` BLOB, `tls_spki_sha256` BLOB, `is_self`, `trusted_epoch_ms`, `last_seen_epoch_ms`, `addresses` JSON, `caps_serve_media`, `caps_max_streams`, `last_grants_version`, `last_catalog_version` | PK `device_id` | unique `identity_pub` |
| `peer_trust` | `device_id`, `trusted_epoch_ms`, `via_device_id`, `group_id`, `state` (0 untrusted, 1 trusted, 2 revoked) | PK `device_id` | FK → `device` CASCADE |
| `owned_media` | `media_id`, `tree_uri`, `document_id`, `display_name`, `mime_type`, `size_bytes`, `last_modified`, `quick_hash` BLOB, `content_key`, `title`, `title_norm`, `parsed_title`, `parsed_season`, `parsed_episode`, `season`, `episode`, `kind`, `title_source`, `year`, `video_height`, `duration_ms`, `added_epoch_ms`, `poster_rev`, `poster_state`, `subtitles` JSON, `audio_tracks` JSON, `scan_state`, `parse_version`, `deleted` | PK `media_id` | unique `(tree_uri, document_id)`; `quick_hash`; `content_key`; `title_norm`; `(deleted, kind)` |
| `owned_grant` | `media_id`, `scope`, `device_ids` (space-separated base32), `updated_epoch_ms` | PK `media_id` | FK → `owned_media` CASCADE |
| `share_override` | `media_id`, `visible` (0/1), `updated_epoch_ms` | PK `media_id` | FK → `owned_media` CASCADE |
| `remote_catalog_entry` | `owner_device_id`, `media_id`, `title`, `title_norm`, `kind`, `season`, `episode`, `duration_ms`, `size_bytes`, `quick_hash` BLOB, `content_key`, `poster_rev`, `video_height`, `title_source`, `added_epoch_ms`, `catalog_version`, `subtitles` JSON, `audio_tracks` JSON, `local_conflict`, `synced_epoch_ms` | PK `(owner_device_id, media_id)` | FK → `device` CASCADE; `content_key`; `quick_hash`; `(owner_device_id, title_norm)` |
| `remote_availability` | `owner_device_id`, `media_id`, `online`, `active_streams`, `max_streams`, `accepting`, `battery_pct`, `thermal`, `updated_epoch_ms` | PK `(owner_device_id, media_id)` | FK → `remote_catalog_entry` CASCADE |
| `playback_history` | `media_id`, `content_key`, `quick_hash` BLOB, `owner_device_id`?, `position_ms`, `duration_ms`, `completed`, `play_count`, `last_played_epoch_ms` | PK `media_id` | `content_key`; `last_played_epoch_ms`; FK → `owned_media` **SET NULL** (history outlives the file) |
| `poster_cache` | `media_id`, `poster_rev`, `width_px`, `file_name`, `size_bytes`, `origin` (1 extract, 2 peer reply), `created_epoch_ms`, `last_access_epoch_ms` | PK `media_id` | `last_access_epoch_ms` |
| `room_cache` | `room_id`, `title`, `media_id`, `source_device_id`, `host_device_id`, `term`, `anchor_position_ms`, `anchor_at_host_ns`, `playing`, `rate`, `command_seq`, `members` JSON, `updated_epoch_ms` | PK `room_id` | `updated_epoch_ms` |
| `stream_token_log` | `id`, `token_prefix` (first 6 chars), `media_id`, `peer_device_id`, `direction`, `purpose`, `opened_epoch_ms`, `expires_at_epoch_ms`, `closed_epoch_ms`, `bytes_sent`, `reason` | PK `id` | `(media_id, opened_epoch_ms)` |
| `settings` | `key`, `value` TEXT, `updated_epoch_ms` | PK `key` | — |

`owned_grant.device_ids` is a space-separated string rather than a child table: `MAX_PEERS = 16` bounds it at ~450 bytes, and the grant read sits on the hot path of every media request, where one indexed row beats a join. Split it if that cardinality ever grows — not before. `stream_token_log` stores a prefix, never a token: tokens are memory-only, and a log that could replay one would be a credential leak on the device.

```kotlin
@Entity("owned_media", indices = [Index(value = ["tree_uri", "document_id"], unique = true),
    Index("quick_hash"), Index("content_key"), Index("title_norm"), Index(value = ["deleted", "kind"])])
data class OwnedMediaEntity(
    @PrimaryKey @ColumnInfo("media_id") val mediaId: String,
    @ColumnInfo("tree_uri") val treeUri: String, @ColumnInfo("document_id") val documentId: String,
    @ColumnInfo("display_name") val displayName: String, @ColumnInfo("mime_type") val mimeType: String,
    @ColumnInfo("size_bytes") val sizeBytes: Long, @ColumnInfo("last_modified") val lastModified: Long,
    @ColumnInfo("quick_hash") val quickHash: ByteArray?, @ColumnInfo("content_key") val contentKey: String?,
    val title: String, @ColumnInfo("title_norm") val titleNorm: String,   // lowercase, de-accented
    @ColumnInfo("parsed_title") val parsedTitle: String,                  // correction columns beside these
    @ColumnInfo("parsed_season") val parsedSeason: Int?, @ColumnInfo("parsed_episode") val parsedEpisode: Int?,
    val season: Int?, val episode: Int?, val kind: Int, @ColumnInfo("title_source") val titleSource: Int,
    val year: Int?, @ColumnInfo("video_height") val videoHeight: Int?, @ColumnInfo("duration_ms") val durationMs: Long?,
    @ColumnInfo("added_epoch_ms") val addedEpochMs: Long, @ColumnInfo("poster_rev") val posterRev: Int,
    @ColumnInfo("poster_state") val posterState: Int, @ColumnInfo("scan_state") val scanState: Int,
    @ColumnInfo("parse_version") val parseVersion: Int, val deleted: Int = 0)

@Entity("remote_catalog_entry", primaryKeys = ["owner_device_id", "media_id"],
    foreignKeys = [ForeignKey(DeviceEntity::class, ["device_id"], ["owner_device_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["owner_device_id", "title_norm"]), Index("content_key"), Index("quick_hash")])
data class RemoteCatalogEntryEntity(
    @ColumnInfo("owner_device_id") val ownerDeviceId: String, @ColumnInfo("media_id") val mediaId: String,
    val title: String, @ColumnInfo("title_norm") val titleNorm: String, val kind: Int,
    @ColumnInfo("quick_hash") val quickHash: ByteArray?, @ColumnInfo("content_key") val contentKey: String?,
    @ColumnInfo("local_conflict") val localConflict: Int = 0, @ColumnInfo("synced_epoch_ms") val syncedEpochMs: Long)
```

Both sketches elide mechanical columns; the entity table above is normative. `playback_history` is the third entity of the same shape, with `ForeignKey(OwnedMediaEntity::class, ["media_id"], ["media_id"], onDelete = ForeignKey.SET_NULL)` and indices on `content_key` and `last_played_epoch_ms`.

```sql
SELECT scope, device_ids FROM owned_grant WHERE media_id = ?;   -- hot path: every media request, one row
UPDATE owned_media SET content_key = 'q:' || lower(hex(quick_hash)) WHERE media_id = ?;
SELECT document_id, last_modified, size_bytes, media_id, quick_hash   -- rescan diff, batched 200 per root
  FROM owned_media WHERE tree_uri = ? AND deleted = 0;
SELECT media_id FROM owned_media WHERE quick_hash = ? AND scan_state = 1 LIMIT 1;   -- re-adopt a moved file
```

### 5.1 The merged-library query

Sources unify into a view, then group by `content_key`. Availability is **joined**, never folded into the catalog row.

```sql
CREATE VIEW v_source AS
SELECT m.content_key, m.media_id, m.title, m.title_norm, m.kind, m.season, m.episode, m.duration_ms,
       m.poster_rev, m.added_epoch_ms, m.title_source, NULL AS owner_device_id, 1 AS is_local,
       1 AS online, 1 AS accepting, 0 AS spare_streams, 100 AS battery_pct, 1 AS thermal, 0 AS hops
FROM owned_media m WHERE m.deleted = 0
UNION ALL
SELECT r.content_key, r.media_id, r.title, r.title_norm, r.kind, r.season, r.episode, r.duration_ms,
       r.poster_rev, r.added_epoch_ms, r.title_source, r.owner_device_id, 0 AS is_local,
       COALESCE(a.online, 0), COALESCE(a.accepting, 0), COALESCE(a.max_streams - a.active_streams, 0),
       COALESCE(a.battery_pct, 50), COALESCE(a.thermal, 2), 1 AS hops
FROM remote_catalog_entry r
JOIN peer_trust t ON t.device_id = r.owner_device_id AND t.state = 1
LEFT JOIN remote_availability a ON a.owner_device_id = r.owner_device_id AND a.media_id = r.media_id
WHERE r.local_conflict = 0;

WITH g AS (SELECT content_key, COUNT(*) AS source_count, MAX(online) AS any_online,
                  MAX(is_local) AS has_local, MAX(added_epoch_ms) AS added_epoch_ms, MIN(kind) AS kind,
                  MAX(season) AS season, MAX(episode) AS episode, MIN(duration_ms) AS duration_ms,
                  MAX(poster_rev) AS poster_rev
           FROM v_source GROUP BY content_key)
SELECT g.*,
  (SELECT s.title FROM v_source s WHERE s.content_key = g.content_key ORDER BY (s.title_source IN (2,3)) DESC,
          s.is_local DESC, COALESCE(s.owner_device_id,'') ASC, s.media_id ASC LIMIT 1) AS display_title,
  (SELECT s.media_id FROM v_source s WHERE s.content_key = g.content_key ORDER BY s.is_local DESC, s.online DESC,
          s.spare_streams DESC, s.battery_pct DESC, s.thermal ASC, s.hops ASC,
          COALESCE(s.owner_device_id,'') ASC LIMIT 1) AS preferred_media_id
FROM g
WHERE (:q IS NULL OR EXISTS (SELECT 1 FROM v_source s WHERE s.content_key = g.content_key AND s.title_norm LIKE :q))
  AND (:owner IS NULL OR EXISTS (SELECT 1 FROM v_source s WHERE s.content_key = g.content_key AND s.owner_device_id = :owner))
ORDER BY g.added_epoch_ms DESC, g.content_key ASC LIMIT :pageSize;
```

**Why owner and availability are joined, not denormalised.** They change on different clocks. A catalog row changes when a file is scanned, corrected or granted, at `catalog_version` cadence, and that row is the unit of the `CatalogPage`/`CatalogDelta` contract. Availability changes every few seconds (`Availability`, at most once per 5 s) for every shared title. Folding `online`/`streams` into `remote_catalog_entry` would rewrite 5000 rows per heartbeat — 5000-row transactions on flash, fifty times a minute per peer — and would let `catalog_version` and availability disagree about which value is current, so a `CatalogDelta` could resurrect a stale `online = 1`. Kept apart, availability is a small upsert keyed `(owner, media)` that touches only what changed and can be dropped wholesale on disconnect without touching the catalog. The join is one indexed lookup per remote row against a table that fits in a page of memory. The shipped view also carries `video_height` for the resolution badge, omitted above for readability. **API-29 caveat:** no window functions — `minSdk 29` ships SQLite 3.22 and they arrived in 3.25, hence `GROUP BY` plus correlated subqueries. `androidx.sqlite:sqlite-bundled` would allow `ROW_NUMBER()` and a single-pass merge; evaluate in Stage 0, and if adopted re-export the schema and re-run the benchmarks.

## 6. The merged library view

`RemoteCatalog.merged` is a `Flow<LibraryView>` recomputed from a Room invalidation tracker on `owned_media`, `remote_catalog_entry`, `remote_availability` and `playback_history`.

**Collapse.** Every source sharing a `content_key` becomes one row carrying `display_title`, `source_count`, `any_online`, `has_local`, `preferred_media_id`. `display_title` priority is `USER_CORRECTED`/`MANUAL`, then local, then lowest `owner_device_id` — the same total order every phone computes, so two phones describe one title identically. A null `content_key` (hash not yet computed) is its own group and renders a "matching pending" dot until the hash lands.

| Control | Semantics |
| --- | --- |
| Search | `title_norm LIKE '%'||:q||'%'` on the collapsed title, case- and accent-folded; a secondary hint ("matches a filename on my phone") when only the local file matched |
| Owner | any source whose `owner_device_id` is in the selection; local is its own pseudo-owner |
| Availability | `Playable now` (preferred source online and accepting), `Online only` (`any_online = 1` or `has_local = 1`), `All` (default — an offline-only title stays visible, dimmed) |
| Kind | `MOVIE` / `EPISODE` / `OTHER`; opening a series groups by `season`, `episode` within the `content_key` |
| Unwatched | exclude groups with a `playback_history` row where `completed = 1`; resumed titles stay visible |
| Sort | `Recently added` (`MAX(added_epoch_ms)` desc, default), `Title` (ICU `Collator` in Kotlin, because SQLite `NOCASE` is ASCII-only; the DB supplies `title_norm` as stable secondary key), `Duration`, `Season/Episode` inside a series |

**Pagination** is keyset, never `LIMIT/OFFSET`: page size `LIBRARY_PAGE_SIZE = 60` (local constant), cursor `(sortKey, content_key)`, stable against inserts mid-scroll; a `PagingSource` fetches the next page 20 items before the end. Changing filter or sort resets the cursor, because the sort key is part of it. **When a title's only source goes offline** the row stays — the catalog is cached independently of reachability — the grid keeps the title and poster, dims the tile to 60 % and shows an **Offline** chip naming the owner. Play is disabled with `ReasonCode.SOURCE_OFFLINE` and `ActionHint.CHOOSE_ANOTHER_SOURCE`; the sheet offers Retry (re-probe, re-request availability) and Hide (local, per `content_key`). A title disappears only on `ShareRevoke` or `TrustRevoked`, because "you may not see this" is not "you cannot reach it now". `remote_availability` rows older than 15 s (three missed `Availability` periods) read as `online = 0` through the view's `COALESCE`, and are deleted when the control link drops.

## 7. Posters

Extraction happens on the owning device, from the file, never from the network: `MediaMetadataRetriever.setDataSource(fd)`, then `getFrameAtTime((durationMs * POSTER_EXTRACT_AT).toLong() * 1000, OPTION_CLOSEST_SYNC)` — `POSTER_EXTRACT_AT` is 0.2 of duration, which avoids black frames, fades and title cards. Scale to `POSTER_WIDTH_PX = 480`, JPEG quality 80, 25–40 KB. Extraction is **on demand**: when a tile becomes visible, or when a peer sends `PosterRequest`. It never runs inside the scan (§1.4). Failure (no keyframe, DRM, unreadable track) sets `poster_state = FAILED` and the tile keeps its placeholder for good — at most one retry per file, since it costs 300 ms and fails identically. **Cache key** `(media_id, poster_rev)`: `poster_rev` increments on re-hash, on `lastModified` change, and when a peer's `CatalogEntry.poster_rev` rises, so a changed file can never serve a stale frame. Bytes live at `cacheDir/posters/<mediaId>_<rev>.jpg`; `poster_cache` holds metadata only. Write the file first and the row second, and sweep orphan files at start-up. **Eviction** is LRU on `last_access_epoch_ms`, run at start-up and whenever the cache exceeds a local 128 MiB cap (≈ 4000 posters): delete file, then row, skipping entries pinned by the current grid page and the resume shelf. Posters are cheap to regenerate, so eviction is never a correctness risk.

**Before a poster arrives** the tile shows a deterministic placeholder: the title's initials on a solid colour derived from a hash of `content_key` — stable across rescans and across phones, so one title looks the same everywhere — with the title text. No shimmer, no spinner, no grey rectangle, no motion that could read as progress. Coil is configured with **only** the local file fetcher: no `HttpFetcher`, no OkHttp client, no network disk cache. `PosterRequest`/`PosterReply` travel over the pinned control channel to a *peer*; a received JPEG is written into the same cache and read back from disk. There is no code path that fetches an image from the internet, and no poster URL exists to fetch.

## 8. Playback history and resume

History is **local only** (requirement S4): it appears in no message — not `CatalogEntry`, not `Telemetry`. `PlaybackHistory` is keyed by `media_id` and stores `position_ms`, `duration_ms`, `completed`, `play_count`, `last_played_epoch_ms`, plus `content_key` and `quick_hash` as the pointers that make it follow the content. Writes happen on pause, on player teardown, when a room `PAUSE`/`SEEK` applies, and every 5 s while playing (single-row upsert, so a crash loses ≤ 5 s). `completed` is set above 95 % of duration, with `position_ms` reset to 0 so the title leaves Continue watching but stays out of the unwatched filter. **Same file on two phones:** a row is written under the **local** `media_id` whenever one exists with the same `quick_hash` — playing a peer's copy of a film you also own records against your own row. With no local copy, the row is written under the remote `media_id` with `owner_device_id` set and `content_key`/`quick_hash` populated; if a local copy appears later (a scan, or a copy the user makes), the resume lookup finds the row by `content_key`, the local row adopts the position, and the stale remote-keyed row is folded in and swept. Two phones therefore keep independent histories for one title — nothing is shared, as required — while each phone's history survives a source switch, a source going offline, a rename and a move.

```sql
-- Continue watching (feature:home shelf)
SELECT h.media_id, h.content_key, h.position_ms, h.duration_ms,
       COALESCE((SELECT m.title FROM owned_media m WHERE m.content_key = h.content_key AND m.deleted = 0 LIMIT 1),
                h.media_id) AS display_title
FROM playback_history h
WHERE h.completed = 0 AND h.position_ms > 30000
  AND h.last_played_epoch_ms > :now - 2592000000            -- 30 days
  AND EXISTS (SELECT 1 FROM v_source s WHERE s.content_key = h.content_key AND s.online = 1)
ORDER BY h.last_played_epoch_ms DESC LIMIT 12;
```

`resumeAt(mediaId)` resolves through `content_key` to the freshest row and passes the value as `StreamOpen.resume_at_ms` — a *time*, never a byte offset, which is why an inexact `quickHash` match (§3) degrades to a wrong scene and never to a corrupt stream.

## 9. Data lifecycle

| Trigger | Deleted | Kept | Wire effect |
| --- | --- | --- | --- |
| **Grant revoked** (owner) | `owned_grant` row, or the single id from `device_ids`; that `(media, peer)` token; live streams closed `PERMISSION_REVOKED` | `owned_media`, poster, parse, history | `ShareRevoke`, `grants_version` bumped |
| **Grant revoked** (receiver) | `remote_catalog_entry` + `remote_availability` rows for those ids; poster file — a poster is content, and the right to see the title is gone | local `playback_history` (local, names no peer) | `NoticeCode.ACCESS_REMOVED` |
| **Peer removed** (`TrustRevoked`) | `peer_trust` → cascade `device` → its catalog and availability rows; their posters; `room_cache` rows naming it; `stream_token_log` rows past the audit window | `owned_media` and its grants (the file is still yours), history | `TrustRevoked`; socket closed, `CONTROL_LOST` if a room depended on it |
| **Scan removes a file** | nothing at once: `scan_state = 1`, `deleted = 1`, grant revoked, tokens dropped | row and poster for one scan generation, so an unmounted SD card does not destroy the library | `CatalogDelta.removed` |
| **Tombstone ages out** | `owned_media` row and poster, on the *second* completed scan that still lacks the document | `playback_history`, re-keyed to `content_key` | — |
| **Uninstall / data cleared** | everything, including persisted SAF grants | — | — |

Local retention constants: `STREAM_TOKEN_LOG_KEEP_DAYS = 7`, `ORPHAN_POSTER_SWEEP = on start`, `TOMBSTONE_SCAN_GENERATIONS = 2`. **Migration policy:** version 1 is the shipped schema, `exportSchema = true`, every version's JSON committed under `schemas/` and checked by CI; **additive only** within a major — new columns with defaults, new tables, new indices, no renames (add, backfill, stop writing the old column, drop in the next major). The local-only tables — `remote_catalog_entry`, `remote_availability`, `poster_cache`, `room_cache`, `stream_token_log` — may be rebuilt destructively in a migration, because each is reconstructible from a peer or from the file; the migration then requests a full catalog (`since_version = 0`) and requeues poster work. `owned_media`, `owned_grant` and `playback_history` are **never** dropped or recreated: orphaning `mediaId` loses grants and history and is the one unrecoverable mistake in this schema, so those get hand-written migrations and a test per version. Downgrade is refused, not tolerated: if `user_version` exceeds the code's, the database is not opened and the UI says "This library was written by a newer CineMesh. Update the app" — `fallbackToDestructiveMigrationOnDowngrade()` is not used. Every migration ships with a `MigrationTestHelper` test from the previous exported schema *and* a data-preservation assertion on the three protected tables.

## 10. Test plan

**Parser** (JVM, table-driven, no Android). A fixture file of ~120 names; the ten above are the minimum, and these must also be present: `One.Piece.EP1085.1080p.CR.WEB-DL.AAC2.0.H.264-VARYG.mkv`, `The.Office.US.S02.COMPLETE.1080p.BluRay.x264`, `Anime.Show.-.07v2.[1080p].mkv`, `Movie.Title.2024.HC.HDRip.XviD.AC3-EVO.avi`, `1923.S02E01.1080p.mkv` (a year-shaped title that is a series), `Se7en.1995.1080p.mkv`, `[Group] Title - 03 [BD 1080p].mkv`, a 300-character name, a CJK title, an RTL title, and `.hidden.mkv` (skipped upstream, never parsed). Assertions on `kind`, `title`, `season`, `episode`, `year`, `videoHeight`, `rule`, `confidence`; property tests that it never throws on arbitrary UTF-8, always returns a non-empty title after fallbacks, and is idempotent on structural fields under re-parsing. **Hash** (JVM on temp files, plus one instrumented run through `ParcelFileDescriptor`). Generated fixtures: (a) 3 MiB file with a golden hex digest captured once; (b) same bytes under two names → equal; (c) same size, different middle → **equal** — the documented false positive, asserted deliberately so nobody "fixes" it by hashing more; (d) same size, last 1 MiB differs → different; (e) first 1 MiB differs → different; (f) one byte larger → different; (g) 1 MiB file (whole-file path); (h) exactly 2 MiB; (i) 0-byte file → defined digest, no crash; (j) premature close mid-read → `MEDIA_UNAVAILABLE`, never a partial hash.

**DAO** (Robolectric in-memory Room, plus one real-file run). Cascades: deleting a `device` removes its catalog and availability rows and nothing else; a `GROUP` grant resolves false for an untrusted device and true the moment `peer_trust.state = 1`, with no grant rows rewritten; deleting an `owned_media` row nulls `playback_history.media_id` rather than deleting history. Merged query: two owners with one `quickHash` collapse to `source_count = 2`; local plus remote prefers the local `media_id`; `local_conflict = 1` splits the group; offline-only titles persist and sort last under `Playable now`. Keyset pagination over the full set at page size 60 yields no duplicates and no gaps while rows are inserted between pages. History follows `content_key` across a source switch and a rename; removing a peer leaves local history intact. **Scan and benchmark:** instrumented against a generated `DocumentsProvider` rather than real files — 5000 files across 40 directories enumerate in under 10 s; cancellation mid-walk leaves the previous library intact with no tombstones; a re-scan with nothing changed issues zero hash reads (counted by a fake hasher); a provider that throws on one directory yields `failedDirectories = 1` and a completed scan. The synthetic 5000-entry catalog benchmark (`androidx.benchmark` macrobenchmark plus a JVM DAO bench) seeds 5000 local and 15 000 remote rows across four owners, then records insert time (< 3 s), merged page query p50/p95 (< 25 ms / 60 ms), search over the full set (< 50 ms), a 200-entry `CatalogDelta` applied and re-grouped (< 100 ms), source-preference resolution for one title (< 1 ms) and the merged-view recompute after one `Availability` tick. Those are budgets, not measurements: they exist so a regression has something to regress against, and Stage 0 replaces them with device numbers.

## Contract deltas — reconciled

All four items are in [`reference/identifiers-and-contract.md`](reference/identifiers-and-contract.md).

| # | Gap | Resolved as |
| --- | --- | --- |
| 1 | `MediaAvailability` undefined | §4.8: `media_id`, `online`, `active_streams`, `accepting`, `battery_pct`, `thermal` |
| 2 | `SubtitleInfo` and `TrackInfo` undefined | §4.8 |
| 3 | no year on `CatalogEntry` | `uint32 year = 16`, §4.3 |
| 4 | `season`/`episode` of `0` ambiguous | §4.3 states that `0` means unknown |
