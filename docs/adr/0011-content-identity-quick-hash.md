# ADR-0011 — Content identity is a cheap structural hash; duplicates collapse at display time

- **Status:** Accepted
- **Closes:** requirements L5
- **Affects:** `core:library`

## Context

"Identical files on two phones appear once, with a choice of source. They are matched by
content, not by name." Hashing a 4 GB file on a phone to decide whether it matches a friend's
copy costs minutes of I/O and battery per title; matching by name is explicitly rejected.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Full-file SHA-256 of everything at scan time | No false positives | Scanning a 200-title library hashes hundreds of gigabytes; the phone is hot and the scan takes an hour |
| Full hash lazily, only between phones that both claim a similar size | Far cheaper | Still hashes both full files before a title can be deduplicated; needs coordination between two phones |
| Quick hash: size plus first and last 1 MiB | Milliseconds per file; catches renames, re-containerisation and truncation, which is what actually happens | Cannot distinguish two files that differ only in the middle |
| Name and size | Free | Explicitly rejected by L5; release groups rename constantly |

## Decision

`quickHash = SHA-256(size_le64 ‖ head 1 MiB ‖ tail 1 MiB)` (`QUICK_HASH_EDGE_BYTES`),
computed during the scan at low priority. A match is a *candidate*: the UI shows one title
with two sources, and the owner of either copy can check. If playback or a user report
reveals a false match, the entry splits, and the app records that pair as "not the same" so
it does not recur.

## Consequences

| | |
| --- | --- |
| **Positive** | A 5000-file library scans in a time a person will tolerate, and the case that actually occurs — the same movie copied between phones, possibly renamed or remuxed — is caught. |
| **Negative** | A false positive is possible for files with identical size and identical first and last megabytes (two cuts of the same release, differing mid-file). Worst case the user picks a source and gets the wrong version of the film. The mitigation is a visible source list rather than a silent merge, which is also what L5's "choice of source" asks for. |
| **Follow-up** | Keep the full hash available as an opt-in "verify" action on a single title. Never make it part of the scan path. |
