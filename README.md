<p align="center">
  <img alt="CineMesh: stream your friends' films phone to phone over Wi-Fi, alone or in sync" src="assets/banner.png" width="100%">
</p>

<p align="center">
  Watch the films on your friends' phones without copying them first. Android, local Wi-Fi only, no account.
</p>

<p align="center">
  <a href="https://github.com/anand34577/cinemesh/actions/workflows/ci.yml"><img alt="CI" src="https://github.com/anand34577/cinemesh/actions/workflows/ci.yml/badge.svg"></a>
  <img alt="Version 1.0.0" src="https://img.shields.io/badge/version-1.0.0-ff7a3d">
  <img alt="Android 10 and newer" src="https://img.shields.io/badge/Android-10%2B-3ccf8e">
  <a href="LICENSE"><img alt="MIT licence" src="https://img.shields.io/badge/licence-MIT-a7adbd"></a>
</p>

<p align="center">
  <img alt="The Home screen: a film to resume, four friends online, and recently added titles from their phones" src="assets/screenshot-home.png" width="80%">
</p>

## Why

Between four friends there are usually a few hundred films and shows, spread over four phones.
Watching one of them together meant copying gigabytes around first, or casting from one phone and
crowding round it. CineMesh lets every phone in a group browse everyone's library and stream
straight from the phone that has the file, either on its own controls or in a watch party where
play, pause and seek happen on every phone at once.

Nothing goes through the internet. The phones talk to each other over the Wi-Fi network or hotspot
they're already on.

## Features

- Browse one library made of every phone's shared folders, with the owner shown on each title
- Stream any title from the phone that has it; nobody copies anything
- Watch together: invite friends to a room and everyone's player follows the same timeline, kept
  within about a tenth of a second
- Join a group by scanning a QR code, in the app or with the phone's normal camera
- See who is watching your titles right now and how far they got, plus a history of who watched what
- Series fold into one card per show, and the next episode plays when one ends
- Pick which folders to share and hide single titles; hiding one stops any stream of it immediately
- Play AC3, E-AC3, DTS and TrueHD audio through the bundled FFmpeg decoder
- Fall back to software decoding when a phone's hardware decoder refuses a file, or hand the title to
  VLC in one tap
- Keep working with the screen off while you're in a group (a foreground service, shown in the
  notification shade)

<table>
  <tr>
    <td><img alt="Together tab: a watch party in progress and two friends streaming titles from this phone" src="assets/screenshot-together.png"></td>
    <td><img alt="Friends tab: the invite QR code, the six-digit code, and the phones in the group" src="assets/screenshot-friends.png"></td>
  </tr>
  <tr>
    <td colspan="2"><img alt="The player in landscape during a watch party, with two friends shown as in sync" src="assets/screenshot-player.png"></td>
  </tr>
</table>

## Quick start

You need JDK 17 and the Android SDK (platform 36). Android Studio installs the SDK for you.

```bash
git clone https://github.com/anand34577/cinemesh.git
cd cinemesh
./gradlew :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/app-debug.apk`. Install it on two or more phones
(`adb install app/build/outputs/apk/debug/app-debug.apk`, or copy the file over and open it), then:

1. On the first phone, open **Friends** and tap **Start a group**. A QR code appears.
2. On the second phone, open **Friends**, tap **Scan QR code** and point it at the first phone.
3. Check that both phones show the same six digits, then tap **Approve** on the first phone.
4. On each phone, open **Settings → Add a folder** and pick a folder with videos in it.

Both libraries now show every shared title. The [Getting Started](docs/wiki/Getting-Started.md)
page has the same steps with screenshots and what to do when a step fails.

## Configuration

The app has no config file. The few settings are in the app under **Settings**:

| Setting | What it does | Default |
| --- | --- | --- |
| Your name | How you appear on other phones | The phone's model |
| Shared folders | Which folders friends can see; each can be paused | None |
| Always use software decoding | Decode every video on the CPU. For phones that stutter or show green frames | Off |
| Share my progress with the owner | Lets the phone you stream from see what you watch and how far you got | On |

Building has three things to set up, all optional except the SDK path:

| File or variable | Purpose |
| --- | --- |
| `local.properties` | `sdk.dir=` path to the Android SDK. Android Studio writes it on first open. |
| `JAVA_HOME` | A JDK 17. The JetBrains Runtime 25 bundled with recent Android Studio fails with the bare message `25.0.2`. |
| `keystore.properties` | Release signing. Copy [`keystore.properties.example`](keystore.properties.example); without it release builds are unsigned. |

The phones use TCP ports **47800** (control), **47801** (media) and **47802** (joining) and
mDNS (`_cinemesh._tcp`) to find each other. Guest Wi-Fi networks that isolate clients block this;
a phone hotspot always works.

## How it works

Every phone runs the same app and can be a source, a viewer and a watch-party host at once.
Video goes from the phone that owns the file straight to the phone playing it, over HTTPS with
range requests, so seeking doesn't download what you skipped. The watch-party host only decides
*what* everyone plays; it never relays anyone's video.

A few rules the code keeps:

1. No file path or file name leaves the phone that owns it. Other phones only see an opaque id.
2. Every connection is TLS 1.3 pinned to the other phone's key, set when the two phones paired.
   A changed key is a new phone that needs approval.
3. Every media request is checked against what the owner currently shares, which is why hiding a
   title stops a stream that's already playing.
4. There is no internet code path. No analytics, no crash reporting, no cloud.

The design documents in [`docs/`](docs/README.md) go much further: the protocol, pairing, the
sync algorithm, the security model, and a decision record for every non-obvious choice.

## Testing

```bash
./gradlew test                 # 767 unit tests across all modules
./gradlew :app:assembleRelease # R8-shrunk release build
```

Most of the interesting behaviour needs two devices. [docs/10-testing-two-devices.md](docs/10-testing-two-devices.md)
covers a phone plus an emulator, and two phones.

## Known limits

- 10-bit HEVC plays only on phones with a decoder for it. The bundled FFmpeg build decodes audio,
  not video, so those files need another player (the app offers to open VLC).
- A viewer finds out its phone can't decode a title when it tries to play it; the library doesn't
  carry codec details yet.
- Up to 16 phones per group.

## Documentation

- [Wiki](docs/wiki/Home.md): setup, everyday use, troubleshooting, FAQ
- [Design documents](docs/README.md): architecture, protocol and security
- [Changelog](CHANGELOG.md)
- [Development notes](docs/development-notes.md): what was measured on real devices while building it

## Contributing

Bug reports from real phones help most. See [CONTRIBUTING.md](CONTRIBUTING.md), and report
security problems privately as described in [SECURITY.md](SECURITY.md).

## Licence

[MIT](LICENSE). The bundled FFmpeg decoder (from the Jellyfin Media3 build) is under the LGPL.
