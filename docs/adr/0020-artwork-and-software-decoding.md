# 0020 — Artwork is a frame, and a refusal is retried in software

## Status

Accepted, implemented. Measured on the phone (motorola edge 60 pro, API 37) and the pad (Realme Pad
RMP2103, API 30).

## Context

Two complaints, one root each.

**"Why are the thumbnails not visible?"** Because nothing ever drew one. `PosterExtractor` existed,
was tested, and had no caller; the grid painted a deterministic duotone with the title set in serif.
That is a defensible placeholder and a poor answer to a library of seventy films: a person recognises
a film by its picture, not by its name in a grid of names.

**"My phone can't play some of them."** The pad refused every title in the library with
`ERROR_CODE_DECODING_FAILED` and `format_supported=NO_EXCEEDS_CAPABILITIES`: the files are
`HEVC x265 10bit`, and a budget tablet's hardware decoder opens, inspects the profile, and gives up.
The player reported the failure and stopped, which is correct and useless.

## Options

**Q1: where does a poster come from?**

**A.** Extract locally only: a title shows artwork on the phone that owns it, and a viewer sees
duotone forever. **B.** Extract locally **and** request a peer's frame over the control channel
(`PosterRequest`/`PosterReply`, already in the protobuf catalog). **C.** Generate artwork in the app
(typographic "poster" per title, as the duotone does).

**Q2: when does extraction happen?**

**A.** Inside the scan: one pass over the folder, every frame decoded in order. **B.** A queue: two
decodes at a time, published one at a time, asked for by whatever is visible.

**Q3: what does the player do when the decoder refuses the file?**

**A.** Report it, with a sentence that says what a person can do instead. **B.** Rebuild on the
platform's **software** decoders and resume at the same position, then report it if that also fails.
**C.** Ship an FFmpeg-based decoder extension (what MX Player and VLC do).

## Decision

**Q1 — B.** A title's artwork is a frame of the film, and the only honest source is a phone that has
the bytes. The owner extracts on demand and answers with a JPEG; the viewer stores it under the same
`{mediaId}_{rev}.jpg` name, with `poster_cache.origin = 2`. The serving side checks
`grantAllows(mediaId, peer)` first: a poster shows a frame of the film, so it is exactly as private as
the film, and a hidden title must not answer with artwork.

The duotone stays, as the fallback it always was: a title with no frame yet, a file with no keyframe,
a peer that answered "none". C is rejected because a library of seventy films drawn as seventy
typographic tiles is a placeholder pretending to be a design.

**Q2 — B.** Extraction is 200–400 ms of decode per title. In-scan it would make a folder pick feel
broken at seventy files and would run for titles nobody looks at; the queue runs two at a time on IO
and publishes each frame as it lands, so the grid fills in front of the user. A `poster_cache` hit with
the file present is one row read and no decode, which is what makes the next launch instant.

**Q3 — B, then A.** A decoder that refuses a *format* is a case worth one retry: Media3's decoder
fallback handles init failures, but a `MediaCodec` that opens and then reports
`NO_EXCEEDS_CAPABILITIES` is a playback error, so the session rebuilds the player on a
`MediaCodecSelector` that returns only `softwareOnly` decoders, at the position it had reached, and the
subtitle says "software decoding" so the user knows why the phone is warm. If that also fails, the card
says both refused, in one sentence, and names the one thing that still works: the film plays on the
phone that owns it.

C is the honest long-term answer for a library of 10-bit files and is **not** taken here: an FFmpeg
extension is an NDK build, a per-ABI binary in the APK, and a licence decision (LGPL vs GPL, and what
that means for a distributed app). It is a project of its own, not a patch.

## Consequences

| | |
| --- | --- |
| **Positive** | The library looks like a library on both phones, including the one that owns none of the films — which is the case the product exists for. |
| **Positive** | Artwork obeys the same grant table as the bytes. There is no second privacy story to keep in step. |
| **Positive** | A phone whose hardware decoder is picky now plays a file it used to refuse, with no user action and no settings screen: the retry is automatic, and the reason is on screen in four words. |
| **Negative** | A viewer's first look at a peer's library costs one request per title (~15 KB each) and one extraction per title on the owner. Bounded by two workers, but a seventy-title grid is a minute of chatting on a cold cache. |
| **Negative** | The retry can double the cost of a failure: two players created, two decoders tried, before the card appears. It happens once per play attempt, not per frame. |
| **Follow-up** | Residual edge: a poster is keyed by the owner's `poster_rev`, which only moves on a re-hash; an owner who re-extracts for another reason will keep serving the old revision to a viewer. |
| **Follow-up** | Handing the film to an external player (the loopback relay already serves it) would let a device with a bundled decoder play what this app cannot. Not wired: no external player is installed on the bench, so it could not be verified. |
