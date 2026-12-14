# ADR-0008 — No transcoding in version 1; send the original file

- **Status:** Accepted
- **Closes:** requirements §9 ("cannot lower the quality"), §12 later options
- **Affects:** `core:mediaserver`, `feature:player`

## Context

A phone's uplink over Wi-Fi is the binding constraint on a shared film, and the temptation is
to encode a lower-bitrate rendition on the source. The requirements already say version 1
sends the original and warns instead of adapting.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Original file only | Trivial server; no quality loss; no CPU/thermal cost on a phone that is already serving three streams; seeking is honest | A 4K 40 Mbps file cannot be watched by three people on a phone hotspot, at all |
| On-the-fly transcode per viewer | Adapts to the network | A phone cannot sustain software H.265 encode plus three streams without melting; a single encode per title is minutes of battery; output quality is worse and the scope explodes (bitrate ladders, keyframe alignment, HLS packaging) |
| Pre-transcode to a cache on first play | Adapt once, reuse | Minutes of wait before the first play, storage cost per title, and a licence to keep two versions of a file in sync |
| Server-side relay that transcodes | Not applicable | There is no server (`ADR-0001`, §3) |

## Decision

Version 1 serves the original container bytes. If the network cannot carry the stream, the
viewer is told in plain words (`NoticeCode.BUFFER_STARVED`, `ActionHint.CHOOSE_ANOTHER_SOURCE`)
and the player buffers. The library shows the file's bitrate estimate and the availability
model marks a title as "heavy" when its bitrate exceeds what the owner's recent throughput
suggests.

## Consequences

| | |
| --- | --- |
| **Positive** | The media server stays small and auditable. Numbers in requirements §9 (8 Mbps × 3 viewers) are checkable arithmetic rather than a negotiation with an encoder. Thermal behaviour on the source phone stays sane. |
| **Negative** | Some libraries are simply unwatchable to three people at once, and no amount of UI can hide a 40 Mbps source on a 25 Mbps link. This is a product limitation, stated in the empty state rather than discovered during the film. |
| **Follow-up** | Transcoding is a later option, and if it ever arrives it should be a cached rendition produced while the phone is charging, not a live path — record that when it is designed. |
