# Local Media Sharing and Watch Together: Requirements

Android app · Requirements and system design · Draft 1 · 14 December 2026

## 1. What we are building

My friends and I each have movies, series and videos on our phones. We want to watch from each other's collections without copying files first. Each person can watch something different, or several of us can watch one title together.

The app must:

- Let every phone share its chosen videos and watch other people's, at the same time.
- Offer two ways to watch: **Solo** (my own controls) and **Together** (play, pause and seek happen for everyone).
- Work on a local network with no internet, account or cloud server.
- Be secure: nothing is visible until its owner allows it.
- Be modern and simple enough to use without instructions.

The working name is CineMesh. It has not been checked for trademark or store availability.

## 2. Problems found in the earlier draft, and the fixes

| Gap | Why it matters | Decision |
| --- | --- | --- |
| Unclear whether friends need the app | "Play in their player" and secure sync pull in different directions | Everyone installs the app. External players are an option inside it |
| Encrypted streams plus VLC or MX Player | External players will generally reject a phone's self-made certificate | The viewer's app receives the encrypted stream and passes it to the player on that same phone |
| Party created by someone who does not own the movie | The creator could expose another person's file | The owner must approve each title used in a party |
| Hotspot on a phone that is not the source | Data crosses the air twice, which lowers capacity | Suggest that the busiest source turns on the hotspot |
| Phones playing sound in one room | Small timing gaps are heard as echo | Add "Sound on one phone" and a per-phone audio delay setting |
| Slow viewer in a party | "Configurable buffering" did not say what happens | Wait up to 10 seconds, then continue; the slow phone catches up |
| No first release defined | The full feature list is too large to build and test at once | Version 1 is limited as listed in section 12 |
| Newer Android network rules missing | Discovery and streaming can fail without permission | Handled in section 8 |

## 3. Roles and terms

These roles are independent. One phone can hold any combination of them.

| Role | Meaning |
| --- | --- |
| Network host | Provides the hotspot. A Wi-Fi router can do this instead |
| Source | Owns a file and streams it |
| Viewer | Plays a stream or a local file |
| Room host | Created a Together room and sets who may control it |

There is no central server. Video travels from the source to each viewer and is never relayed through the room host. On a hotspot or router, the data still passes through that access point.

## 4. Scenarios that must work

The main example has four people: Me, P1, P2 and P3.

| Viewer | Watches from | Mode |
| --- | --- | --- |
| P1 | P3's phone | Solo |
| P2 | P1's phone | Solo |
| P3 and Me | P1's phone, same movie | Together, or Solo at different times |

Here P1 is watching and also sending three streams.

The same design must also handle:

1. **One person has all the media.** Others have empty libraries but can still browse, watch and join rooms. The owner can watch too.
2. **Everyone watches one movie together** from any one phone, including the source owner.
3. **Several rooms at once**, even when they use the same source.
4. **Separate roles:** one person provides the hotspot, another the movie, a third creates the room.
5. **Late joining:** a new member starts at the room's current position.
6. **Short disconnection:** the viewer reconnects and resumes, or rejoins at the room's position.
7. **Source leaves:** buffered video plays out, affected viewers are told why, and other streams continue.
8. **Room host leaves:** the longest-present member takes over. Playback continues if the source is still there.
9. **Network host leaves:** the app says the network is lost and helps everyone rejoin another. Playback cannot move across without a break.
10. **Access removed:** new requests are refused and active streams of that title stop.

## 5. Functional requirements

### Connecting

- C1. One person taps **Start group** and shows a QR code. Others tap **Join** and scan it.
- C2. A 6-digit code and manual address entry are fallbacks.
- C3. Devices on the same network are found automatically. If the router blocks phones from seeing each other, the app says so and suggests a hotspot.
- C4. The app guides the user to switch on the hotspot in Android settings.
- C5. Trusted devices reconnect without scanning again, even if their address changes.

### Sharing and library

- L1. Nothing is shared by default. The owner picks folders or files.
- L2. Access can be set for everyone in the group or per person, and removed at any time.
- L3. Titles, seasons and episodes are read from file names such as `Series Name S01E03.mp4`. The owner can correct mistakes.
- L4. One combined library shows all titles the user is allowed to see, with search, filters, owner and online status.
- L5. Identical files on two phones appear once, with a choice of source. They are matched by content, not by name.
- L6. Posters come from the video itself. Online artwork is never required.

### Solo watching

- S1. Playback starts without downloading the whole file, and seeking works anywhere.
- S2. Each viewer controls play, pause, seek, speed, audio track, subtitles, volume and brightness.
- S3. Several people can watch the same file at different positions.
- S4. Resume position and history are stored only on the viewer's phone.

### Watching together

- T1. A user picks a title, taps **Watch together** and invites people. The source owner approves if it is someone else.
- T2. The room shows members, who is ready, who is buffering and who may control playback.
- T3. Control options are **Host only** (default), **Everyone** or **Chosen people**.
- T4. Play, pause, seek, speed and episode changes apply to everyone. Volume, brightness, audio language and subtitles stay personal.
- T5. A phone can be in one foreground room or Solo session at a time, while still serving others.
- T6. External players work in Solo mode only, because the app cannot reliably control them.

### Player

- P1. Full screen, rotation, double-tap skip, swipe controls, screen lock and picture-in-picture.
- P2. Built-in and external subtitles, with timing adjustment.
- P3. Next and previous episode, with optional autoplay.
- P4. MP4, MKV and WebM are the main formats. MOV, AVI and codecs such as H.265 or AV1 depend on testing and the viewer's hardware.
- P5. If a phone cannot play a video or audio track, it says which one and offers another track or an external player.

### Sharing controls

- M1. A sharing panel shows who is connected, what they are watching, data speed and battery.
- M2. The owner can stop one stream, remove a person or stop all sharing.
- M3. The owner can limit the number of streams and set a low-battery stop level.

## 6. System design

Every phone runs the same app with these parts:

| Part | Job | Suggested technology |
| --- | --- | --- |
| Discovery and pairing | Find phones and establish trust | Android NSD (mDNS), QR code |
| Control channel | Library lists, permissions, room commands, clock checks | Secure WebSocket |
| Media server | Send files in requested byte ranges | Ktor or another embedded HTTPS server |
| Player | Play local and remote video | AndroidX Media3 (ExoPlayer) |
| Room coordinator | Keep one shared playback state | Runs on the room host's phone |
| Library | Scan and store titles and permissions | Storage Access Framework, Room |
| App base | Interface and structure | Kotlin, Jetpack Compose, MVVM, Hilt |

Control messages and video use separate connections, so heavy streaming does not queue commands behind video data.

### How playback stays together

1. Each member measures the difference between its clock and the room host's clock, and repeats this during playback.
2. The room host holds the state: title, source, playing or paused, position, speed, the time that position applies, and a command number.
3. A member sends a request. The room host checks permission, numbers it and sends it to everyone. Older numbers are ignored.
4. Play and seek are scheduled slightly in the future so that phones can prepare and start at the same moment.
5. Each phone compares its position with the expected one. Below about 0.1 seconds it does nothing. Up to about 1 second it adjusts speed slightly. Above that it seeks.
6. If the room host disappears, the next member on the agreed list takes over from the last state.

The thresholds are starting values to tune on real phones.

## 7. Security and privacy

- Each installation creates its own key pair, kept with the Android Keystore. The QR code carries the fingerprint so that phones can confirm each other.
- A new device needs the owner's approval. A 6-digit code alone must not be enough, and repeated wrong attempts are blocked.
- Control and video traffic are encrypted and authenticated.
- Each stream uses a short-lived token tied to one viewer and one title.
- Every request is checked against current permissions. Requests use media IDs, never file paths.
- An external player gets an address that works only on that phone, with its own short-lived token.
- The app opens no ports to the internet and collects no analytics.
- Saving files is not offered in version 1. This cannot stop someone from screen recording.
- Users share only media they are allowed to share. The app does not bypass copy protection.

## 8. Android limits to design for

- **Local network permission:** apps targeting Android 17 (API 37) or later must request `ACCESS_LOCAL_NETWORK` ([Android documentation](https://developer.android.com/privacy-and-security/local-network-permission)). Ask when the user first starts or joins a group.
- **Sharing in the background:** use a foreground service with a visible notification. The `connectedDevice` type is the proposed fit and must be validated. Avoid `dataSync`, which is limited to 6 hours in 24 on Android 15 and later ([Android documentation](https://developer.android.com/develop/background-work/services/fgs/timeout)).
- **Battery saving:** some phone makers stop background apps aggressively. The app must detect interrupted sharing and explain how to allow it.
- **Files:** ask only for the folders the user picks. External subtitle files are found inside those folders.
- **Versions:** the proposed minimum is Android 10. Phones with incompatible app versions are told to update.

## 9. Capacity and performance

Capacity depends on video bitrate, Wi-Fi quality and the phones. As an example, three viewers at 8 Mbps need 24 Mbps, or about 32 Mbps with a safety margin. Higher-bitrate 4K needs much more.

Version 1 sends the original file and does not convert it. If the network is too slow, the app warns the viewer and buffers. It cannot lower the quality.

Targets for the reference test (four phones, one 5 GHz network, 1080p at 8 Mbps):

| Measure | Target |
| --- | --- |
| Start of playback | Within 3 seconds |
| Seek | Resumes within 2 seconds |
| Difference between phones in a room | Under 250 ms for 95% of the time |
| Three remote streams from one phone | 30 minutes without a stall |

These are goals to verify, not guarantees.

## 10. Interface

Four tabs, with Settings behind an icon:

| Tab | Contents |
| --- | --- |
| Home | Continue watching, recently added, active rooms |
| Library | All movies and series, search, filters, my files |
| Together | Create and join rooms |
| Devices | Start or join a group, connected friends, sharing controls |

Design rules:

- Poster-based browsing, clear type, dark and light themes.
- From an open group, playing a title takes no more than two taps.
- Every title shows whose phone it is on and whether it is available.
- A small sharing indicator is always visible while others can stream.
- Errors use plain words and offer a next step.
- Every screen has loading, empty, offline and permission-denied states.
- Screen readers, large text and large touch targets are supported.

## 11. Acceptance tests

1. The main example in section 4 runs for 30 minutes with no internet.
2. One phone holds all media and three others watch different titles while the owner watches a fourth.
3. Two rooms use one source at the same time without affecting each other.
4. Pause and seek reach all room members, and a late member joins at the right position.
5. Disconnecting the source, room host or network host produces the behaviour in section 4.
6. An unapproved device cannot list or stream anything.
7. Removing access stops an active stream.
8. Sharing continues for over an hour with the screen locked on each test phone model.

## 12. Delivery plan

| Stage | Contents |
| --- | --- |
| 0. Prototype | Test streaming, sync, hotspot capacity and background serving on real phones |
| 1. Solo | Pairing, encryption, permissions, sharing, library, player |
| 2. Together | Rooms, sync, control options, late join, host takeover |
| 3. Release | External players, security review, battery and device testing, polish |

Stages 0 to 3 make up version 1. Later options are Wi-Fi Direct, downloads, chat, format conversion, TV, desktop, iPhone and browser viewing, and internet access from afar.

## 13. Decisions to confirm

| Question | Assumed answer |
| --- | --- |
| May friends be asked to install the app? | Yes |
| Is any friend using an iPhone or laptop? | No, Android only |
| Should friends be able to save files? | Not in version 1 |
| Will the app be published on Google Play? | Yes, so it must follow Play policies |
