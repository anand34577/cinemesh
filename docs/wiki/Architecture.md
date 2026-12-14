# Architecture

This page is the short version. The full design is in the repository's
[`docs/`](https://github.com/anand34577/cinemesh/tree/main/docs) folder.

## The shape

Every phone runs the same app and plays three roles at once:

- **Source**: serves its shared files over HTTPS on port 47801
- **Viewer**: plays files from other phones
- **Room host**: when it starts a watch party, decides what everyone plays and when

```
   Phone A (has the film)          Phone B                 Phone C
   ┌──────────────────────┐   control :47800 (TLS 1.3)  ┌──────────┐
   │ media server :47801  │◄───────────────────────────►│  viewer  │
   │ control      :47800  │◄──────────┐                 └────▲─────┘
   └──────────▲───────────┘           │                      │
              │  HTTPS range requests │ control              │ video
              └───────────────────────┴──── Phone B ─────────┘
```

Each pair of phones keeps one control connection (a WebSocket over pinned TLS) carrying catalogue
pages, stream requests, posters and watch-party traffic. Video uses separate HTTPS range requests
straight from the phone that owns the file, so a busy control channel never stalls playback and the
room host never relays anyone's bytes.

## Trust

Each installation creates a P-256 identity key and a self-signed certificate. Pairing exchanges
keys and both humans compare six digits derived from the handshake. After that, every connection
is pinned to the other phone's key, so a changed IP address is fine and a changed key is a new phone.

## Streaming

A viewer asks the owner for a title by its opaque id. The owner checks the share rules and answers
with a URL and a token valid for 120 seconds, renewed while playing. The media server checks the
token and the current share rules on every range request, so hiding a title cuts off a stream that's
already running.

## Watch parties

The host keeps a timeline (`playing`, position, rate, when it changed) and sends commands scheduled
600 ms ahead on its own clock. Members estimate their clock offset from the host with ping bursts
and correct drift: under 100 ms do nothing, under 1 s change the playback rate slightly, above that
seek.

## Activity

While playing a friend's title, the viewer sends a `StreamStats` message every 5 seconds with the
title id, position, duration and play state. The owner keeps live viewings in memory and the last
300 on disk.
