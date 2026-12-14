# 0017 — This phone's own files are played by ExoPlayer directly

## Status

Accepted, implemented.

## Context

The library is now real: the folders the user picked in the system picker, scanned into the local
store, read back through the merged view. A title in that grid can be one of two things:

1. a file on **this** phone, already readable by this process under its persisted SAF grant;
2. a file on **another** phone, which must travel over the pinned media client in `core:player`
   with a stream token (docs/04, ADR-0002).

`core:player` is built and tested, but the hub does not yet issue tokens or answer a catalogue
request over a live channel, so case 2 has no path to completion today. The question is what
tapping "Play here" on case 1 should do.

## Options

**A. Route the local file through the pinned media client.** Start the media server, issue a token
to this phone's own client, and play it over `https://127.0.0.1:47801`. One code path for both
cases, and the local path would exercise the token machinery.

**B. Hand the document uri to ExoPlayer.** The player opens the `content://` uri the library
already holds.

**C. Convert the file to a temporary copy in app storage and play that.**

## Decision

**B.**

- A stream token exists to gate a *peer*. This phone already holds a persisted read grant to its own
  folder; a token would be a lock on a door that is already open, and the first thing that would go
  wrong is the token path being exercised only by the easy case.
- A is not one path, it is two: the local case would depend on the media server running, a
  foreground service, and loopback TLS, so a library that works offline would stop working whenever
  the service was refused. It also makes "why did my own film fail to start" three subsystems deep.
- C doubles the storage cost of every title the user plays and breaks the store's promise that a
  title's identity is the file, not a copy of it.
- The contract already separates the two cases: `v_source` marks local rows as their own pseudo-
  source, always online and accepting, with no token to spend.

## Consequences

- `:app` depends on `media3-exoplayer` and `media3-ui` itself, for the `PlayerView`. `:core:player`
  keeps the pinned client untouched, so nothing about the peer path changes.
- `LocalPlayerScreen` reports its position through `LibraryRepository.recordProgress` every five
  seconds and once on teardown, which is the whole of "resume where you stopped" for local playback.
- The screen takes a `PlayTarget(mediaId, title, uri, resumeAtMs)`. When streaming lands, a peer's
  title becomes the same target with a loopback uri, so the player and the sheet do not change
  shape — the source row that was tapped decides which uri is minted.
- A local file needs no `moov` repositioning, no `Content-Range`, and no renewal: the two code paths
  share ExoPlayer and nothing else. That asymmetry is deliberate and is recorded here so it is not
  "unified" later by accident.
