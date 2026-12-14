# ADR-0013 — Storage Access Framework only, and no saving files in version 1

- **Status:** Accepted
- **Closes:** requirements L1, §7 last bullets, §13 row 3
- **Affects:** `core:library`, `:app` manifest

## Context

The app must read a user's chosen folders and nothing else, on Android 10 through 17, without
asking for blanket storage access, and it must not offer to copy a friend's film onto the
viewer's phone in version 1.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| `READ_EXTERNAL_STORAGE` / `READ_MEDIA_VIDEO` | Simple enumeration | Grants the whole store, including files the user never chose, and misses subtitles stored beside videos under non-media extensions. Contradicts L1's "nothing is shared by default" in spirit |
| `MANAGE_EXTERNAL_STORAGE` | Total access, no prompts | Play restricted-permission declaration, and an app with a file-sharing feature asking for all-files access is exactly what the policy is designed to refuse |
| Storage Access Framework folder picker with persisted URI grants | Scoped to what the user picked; survives reboots; subtitles are readable as ordinary documents; no restricted permission | Tree traversal is slower and has paging pitfalls; grants can be revoked behind the app's back; no reliable file watching, so rescan is explicit |
| Downloads in version 1 | Friends could keep a copy | Explicitly out of scope in §13; also turns the app into a file-transfer utility, with the policy and trust implications that follow |

## Decision

SAF folder selection with `takePersistableUriPermission`, stored per root. All file access
goes through `DocumentsContract`; no path, URI or filename ever leaves the device. Version 1
offers no saving, copying or downloading. When a persisted grant is lost, the affected
titles go `MEDIA_UNAVAILABLE` with `ActionHint.OPEN_STORAGE_SETTINGS` and the owner is told
which folder needs re-picking.

## Consequences

| | |
| --- | --- |
| **Positive** | The permission footprint stays small and defensible, which matters for Play review of an app that also asks for a local-network declaration. L1's promise is enforced by the OS, not by the app's good intentions. |
| **Negative** | Traversal on a large tree is slow enough that the scan needs progress and cancellation, and incremental rescans by `(documentId, lastModified, size)` are mandatory rather than an optimisation. Re-verifying a folder grant is a user-visible interruption. |
| **Follow-up** | Deliberately revisit "no download" if version 2 wants it: the trust model and the token model both already support per-device revocation, but the content-licensing and Play-policy questions are new. |
