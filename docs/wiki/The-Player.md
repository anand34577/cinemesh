# The player

![The player in landscape during a watch party](https://raw.githubusercontent.com/anand34577/cinemesh/main/assets/screenshot-player.png)

| Gesture or button | Does |
| --- | --- |
| Tap | Show or hide the controls |
| Double-tap left or right | Back or forward 10 seconds |
| Drag sideways | Scrub; let go to jump there |
| Drag up or down on the left half | Brightness |
| Drag up or down on the right half | Volume |
| Subtitles button | Choose the audio track and subtitles |
| Speed button | 0.5× to 2× |
| Resize button | Fit, zoom or fill the screen |
| Lock | Ignore touches until you tap the lock again |
| Rotate | Toggle between portrait and landscape |
| Open in another player | Hand the title to VLC or any player you have installed |

The player picks landscape for wide videos by itself, keeps the screen on while it's open, and
pauses when you leave the app (except in a watch party, where it keeps time with the room).

## Series

Near the end of an episode a **Next episode** button appears. When the episode ends, the next one
starts after a 10-second countdown; tap **Cancel** to stay.

## When a video won't play

Phones decode video with a hardware chip. If it refuses a file, CineMesh retries with the phone's
software decoder automatically, and the subtitle line says **software decoding**. If that fails too,
the player tells you and offers **Open in another player**. VLC decodes almost anything in software.

Films with AC3, E-AC3, DTS or TrueHD audio play through the bundled FFmpeg decoder. If a track
still can't play, a note at the top says so and you can pick another audio track.

See [Troubleshooting](Troubleshooting#a-video-wont-play) for specific messages.
