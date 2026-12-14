# Changelog

All notable changes to CineMesh are written down here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [1.0.0] - 2026-12-14

First public release.

### Added

- Groups of up to 16 phones on one Wi-Fi network or hotspot. Every phone can share folders and
  stream from every other phone; there is no central server.
- Join by scanning a QR code, in the app or with the phone's own camera (`cinemesh://join`). The
  six-digit code still works for phones without a camera.
- Watch together: invite friends to a room and play, pause, seek and change speed for everyone.
  Clocks are measured between phones and drift is corrected continuously.
- Activity for owners: see who is watching which of your titles right now, how far along they are,
  and a history of past viewings. Viewers can turn progress sharing off in Settings.
- Series: episodes fold into one card, named from the folder when the file name only gives the
  episode. The player offers the next episode near the end and plays it after a 10-second countdown.
- Player: brightness and volume gestures, double-tap seek, audio and subtitle track picker, speed,
  fit/zoom/fill, rotation lock and a control lock.
- FFmpeg audio decoding for AC3, E-AC3, DTS and TrueHD, and an "always use software decoding"
  switch for phones whose hardware decoder misbehaves.
- "Open in another player" hands any title to VLC or another installed player through a loopback
  relay, for formats the phone can't decode itself.
- A foreground service keeps the phone reachable with the screen off while it's in a group.
- Remove a phone from the group; every phone forgets it and it needs a new invite to come back.

### Fixed

- The media server answered one request at a time, so a second viewer stalled the first.
- Large libraries were sent as one catalogue message; they now go out in pages of 200.
- Playing your own file from Home asked the network for it instead of opening it.
- Episode titles with curly apostrophes rendered with a gap on some phone fonts.

### Security

- Every connection is TLS 1.3 pinned to the other phone's key. Stream tokens last 120 seconds and
  are revoked the moment a title is hidden or a phone is removed.

[1.0.0]: https://github.com/anand34577/cinemesh/releases/tag/v1.0.0
