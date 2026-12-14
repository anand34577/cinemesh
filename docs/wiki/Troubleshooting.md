# Troubleshooting

Messages are quoted as the app shows them, so you can search this page for the words on your
screen.

## Phones can't find each other

**"no phone is advertising nearby; type its address"**

The joining phone can't see the host on the network. In order:

1. Check both phones are on the same Wi-Fi network (same name, and not one on 2.4 GHz "guest").
2. Make sure CineMesh is open on the host and its Friends tab shows a code.
3. Tap **Can't find it? Enter an address** and type the address shown under the host's code,
   for example `192.168.1.37`.
4. Still nothing: turn on the hotspot on one phone and connect the other phones to it. Hotspots
   don't block phones from talking to each other.

Guest networks, hotel Wi-Fi and many office networks isolate devices from each other on purpose.
CineMesh can't work around that; use a hotspot.

**"Nothing answered at 192.168.1.37. Check that the other phone is hosting, that its address is right, and that both phones are on the same Wi-Fi."**

The address was reached but nothing replied on port 47802. The host may have closed the app, or its
address changed (phones get a new one when they reconnect to Wi-Fi). Check the address under the
host's code again.

**"CineMesh can't reach phones on this Wi-Fi"** (with a **Permission needed** card)

The local network permission was refused. Tap **Allow local network**. If Android doesn't ask again,
go to **Settings → Apps → CineMesh → Permissions** and allow local network access. Only Android 17 and newer have this permission.

## Joining fails

**"That QR code isn't a CineMesh invite."**

The camera read a different QR code. Make sure only the host's code is in view.

**"This phone can't scan right now. Type the six-digit code instead."**

The scanner needs Google Play services, which some phones don't have. Type the code instead.

**"That code didn't work. Check the six digits, and that both phones are on the same Wi-Fi."**

Check you typed all six digits. A code is valid for 5 minutes; after that the host shows a new one.

**"You're already in a group. Leave it first to join another."**

A phone is in one group at a time. **Friends → Leave this group**, then join.

**The six digits are different on the two phones**

Tap **Decline** on the host. Different digits mean the two phones aren't talking directly to each
other. Try again; if it keeps happening, use a hotspot instead of the shared network.

## A title won't start

**"Can't reach Tomás's Pixel 8 right now. Make sure it's on the same Wi-Fi with CineMesh open."**

The phone with the file is out of range or the app was closed there. Titles from phones that are
away have a grey dot in the library.

**"Tomás's Pixel 8 isn't sharing that title any more."**

The owner hid the title or paused the folder.

**"That file isn't in a folder this phone can open any more."**

The file was moved or deleted, or folder access was removed. Open **Settings → What you share** and
add the folder again.

**"You're in a watch party. Leave it first to watch something on your own."**

Close the party's player first.

## A video won't play

**"This phone's decoder can't handle this file — 10-bit HEVC is the usual reason."**

CineMesh retries in software automatically. If the next message appears, software didn't work either.

**"This phone has no decoder for this file (10-bit HEVC is the usual reason). Try another player, or watch it on the phone that owns it."**

Tap **Open in another player** and pick VLC (free on the Play Store). It decodes 10-bit HEVC in
software. Many phones from before 2020 can't play these files with their built-in decoders.

**"This film's audio (DTS) can't play on this phone, so it is silent."**

Pick another audio track from the subtitles button, or open it in another player.

**"The phone sharing this stopped sending. Check it's still nearby, on the same Wi-Fi and in the group."**

The connection dropped mid-film. Move closer to the router, or check the other phone didn't lock
and kill the app (see below).

**Stuttering, green frames or a black picture with sound**

Turn on **Settings → Always use software decoding** and try again.

## Streams stop when the screen turns off

While you're in a group, CineMesh keeps a notification in the shade so Android lets it keep running.
Some phones (Xiaomi, Oppo, Realme, Vivo, Huawei) still kill it to save battery. Open **Settings →
Apps → CineMesh → Battery** and choose **Unrestricted** or **No restrictions**.

## Getting logs for a bug report

With USB debugging on and the phone connected:

```bash
adb logcat -s CineMesh
```

Reproduce the problem, then copy the output into the [bug report](https://github.com/anand34577/cinemesh/issues/new/choose).
Check it for anything private first.
