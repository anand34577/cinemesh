# Testing a group across two devices

A join is the one thing in this app that cannot be proven in a unit test: it needs two phones, a
clock, and a human tapping Approve. This is the bench that was used, what it measured, and the
recipe to repeat it.

## The bench

The run that counts is two real devices on one Wi-Fi:

| | Device | API | Address |
| --- | --- | --- | --- |
| Phone | motorola edge 60 pro (`cybert_g_sys`) | 37 | `192.168.10.104` |
| Tablet | Realme Pad `RMP2103` | 30 | `192.168.10.241` |

Both were attached over wireless adb. Host machine: Windows, JDK 17,
`./gradlew test :app:assembleDebug`.

What a run between them proves: the phone hosts, the tablet types only the six digits (no address —
it found the host with mDNS), both show `066 642`, the phone approves, and both lists say
`2 of 2 phones here` with each other's battery. Reversing the roles (tablet hosts, phone joins,
digits `171 100`) worked the same way. `adb shell "ss -tn | grep 47800"` on the joiner shows
`ESTAB 192.168.10.241:<port> 192.168.10.104:47800` — a real socket between the two, not a loopback.

Discovery between the two is the part that had never worked: a joiner used to browse nothing, so
join-by-code always fell back to "type its address". `NsdDiscovery.browseOnly()` and browsing from
launch fixed that, and this pair is how it was checked — there is no JVM seam for `NsdManager`.

## The emulator bench (fallback)

An AVD is still useful when only one phone is on the desk, but it is not the LAN.

## Two things to settle before anything else (either bench)

**1. The local-network permission.** Both devices report `ACCESS_LOCAL_NETWORK: granted=false` on a
fresh install, and while it is denied every outbound connection to a private address fails with a
five-second timeout — which looks exactly like a router that isolates clients. Allow it on both:

```bash
adb -s <serial> shell pm grant com.cinemesh.app android.permission.ACCESS_LOCAL_NETWORK
adb -s <serial> shell "dumpsys package com.cinemesh.app | grep 'ACCESS_LOCAL_NETWORK: granted'"
```

**2. An emulator's network is not the LAN.** Measured on this build of the emulator: the guest can
open TCP to the host (`10.0.2.2` and the host's own Wi-Fi address) and to nothing else on the
`192.168.10.0/24` — a connect to the phone's address times out while the identical socket succeeds
from `adb shell`. mDNS does not cross that boundary either. So the two phones can only meet through
a bridge on the host, in one of two directions.

### Path A — the phone hosts, the emulator joins

```bash
adb -s <phone> forward tcp:47802 tcp:47802     # join leg
adb -s <phone> forward tcp:47800 tcp:47800     # control channel
```

On the emulator: Devices → type the six digits → *Can't find it? Enter an address* → `10.0.2.2`
→ Join. On the phone: Approve.

### Path B — the emulator hosts, the phone joins

`adb forward` binds the PC's loopback, so the phone cannot reach it; the emulator's own `redir` does
the same. Bridge it to the LAN instead:

```bash
adb -s emulator-5554 emu redir add tcp:48802:47802
adb -s emulator-5554 emu redir add tcp:48800:47800
python shots/lan_bridge.py      # 0.0.0.0:47802 -> 127.0.0.1:48802, 0.0.0.0:47800 -> 127.0.0.1:48800
```

On the emulator: start a group. On the phone: the six digits, then the PC's Wi-Fi address
(`192.168.10.121`) → Join. On the emulator: Approve (the card may be below the fold — scroll).

## What a pass looks like

| Evidence | Where |
| --- | --- |
| The same six digits on both screens while the host decides | both Devices screens |
| Host row shows the joiner's signed name, address and digits | host's approval card |
| `2 of 2 phones here` on both, one row each, names correct | both Devices screens |
| The far phone's battery in its row, not "unknown" | both peer lists |
| `ESTAB … :47800` on the joiner | `adb shell "ss -tn \| grep 47800"` |
| `control: link up with …` and `peers: 1 … [<id>:READY:true]` | `adb logcat -s CineMesh` on both |
| Declining ends in one sentence | joiner shows "the host declined the join" |
| Letting the window expire ends in a *different* one | joiner shows "nobody answered on the other phone in time" — the host sends `PAIRING_EXPIRED`, not `PAIRING_REJECTED` |
| The prompt finds the host wherever it is | tap Join while the host is on Library: the host switches to Devices by itself and says "<phone> wants to join" |

## Streaming, after the pair

| Evidence | Where |
| --- | --- |
| `catalog: sent N titles to …` / `catalog: N titles from …` | `adb logcat -s CineMesh` on both |
| The viewer's grid counts the owner's titles, and each card names the owner | viewer's Library (`N titles from 1 phone`) |
| `stream: opened '<title>' for …` then `serve: media 206` | owner's log |
| `Playing from <owner>` in the player header, a live scrub bar and a real duration | viewer's screen |
| Hiding a title mid-stream: `stream: stopped 1 live stream(s)`, `catalog: sent N-1`, viewer drops to `N-1` | both, one second apart |
| Reinstalling both: the host comes back with a code, the member re-dials, both grids return without re-pairing | both |

A viewer that cannot decode the file is a *result*, not a failure of the run: the player shows the
decoder sentence and the title still plays on the owner. The pad on this bench decodes no 10-bit HEVC,
which is every title in that library.

## Automation notes

- `shots/ui.py <serial> dump | tap "<label>" | type <text>` drives the UI; it walks up to the
  nearest clickable node, so it taps a button rather than the sentence describing it.
- The whole run has to fit inside one shell command: the approval window is 60 s, and each
  round trip of a separate command costs more than that.
- Dismiss the soft keyboard with `input keyevent KEYCODE_BACK`. With no keyboard up, BACK leaves the
  app instead, so send it only right after typing.
- `MSYS_NO_PATHCONV=1` for any `adb` argument that looks like a path, or Git Bash rewrites
  `/sdcard/ui.xml` into a Windows path.
- **The Realme Pad's system file picker ignores injected input.** `input tap`, `input swipe`,
  `motionevent` and DPAD all reach the app on that device but are dropped by its
  `com.google.android.documentsui`; the phone's picker accepts the same commands. Choosing a folder
  on the tablet therefore has to be done by hand once. The bottom sheet it opens on is the storage
  root, which that ROM marks "Can't use this folder" — pick a folder below it. Everything after the
  grant is the same code that was measured on the phone
  ([doc 11](11-local-library-and-player.md)).
