# Installation

CineMesh runs on Android 10 or newer, on phones and tablets. Every phone in a group needs the app.

## What you need

- Two or more Android devices running Android 10 (released 2019) or newer. To check: **Settings →
  About phone → Android version**.
- All of them on the same Wi-Fi network, or connected to one phone's hotspot.
- Videos on at least one of them.

## Install the APK

There's no Play Store listing yet, so you install the APK file (the Android app package) directly.
Get it from the [Releases page](https://github.com/anand34577/cinemesh/releases) when one is
published, or [build it yourself](Building-From-Source).

1. Copy `cinemesh.apk` to the phone (USB, a messaging app, or a shared drive all work).
2. Open the file from the phone's **Files** app.
3. If Android says "For your security, your phone is not allowed to install unknown apps from this
   source", tap **Settings**, turn on **Allow from this source**, and go back.
4. Tap **Install**.

When it worked, CineMesh shows up in the app drawer with an orange play-button icon.

### From a computer with adb

If you have the Android platform tools installed and USB debugging turned on:

```bash
adb install cinemesh.apk
```

You should see `Success`.

## Permissions it asks for

| Permission | Why |
| --- | --- |
| Local network (Android 17 and newer only) | To find and talk to the other phones on your Wi-Fi. Without it nothing connects. Older Android versions don't ask. |
| Notifications | To show the "Connected to 2 friends" notification while you're in a group. Optional. |

Folder access is asked for separately, one folder at a time, when you share a folder. CineMesh
never sees files outside the folders you pick.

Next: [Getting Started](Getting-Started).
