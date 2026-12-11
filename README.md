# Reelcast

An Android video player with swipe-gesture controls that also plays your phone's videos on a TV (DLNA/UPnP), with subtitles.

Built first for a Samsung U8000 TV on a home network with several Wi-Fi access points.

## What it does

- **Library:** videos grouped by folder, thumbnails, durations, a "Continue watching" card, search.
- **Player (Media3/ExoPlayer):**
  - swipe left/right to seek, swipe up/down on the left for brightness and on the right for volume
  - double-tap left/right to skip back/forward (step set in Settings), double-tap the middle to pause
  - lock screen, rotate, aspect (Fit / Crop / Stretch), playback speed, audio and subtitle track pickers
  - remembers where you stopped in every video; plays the next file in the folder at the end
- **Play on TV:** sends the video and its subtitle to any DLNA renderer. The phone serves the file itself over HTTP (with seeking), and a TV remote screen controls play/pause, seek and TV volume. Casting keeps going with the screen off (foreground service with a Wi-Fi lock).
- **Finding the TV across access points:** normal SSDP multicast, then direct requests to TVs it has seen before, then (on "Search whole network" or when nothing answers) a sweep of every address on the /24 subnet, plus "Add by IP".
- **Subtitles:** sidecar `.srt`/`.vtt` next to the video where Android allows it; "Find on the web" (opens a browser search for the movie, no account needed) and "Load a downloaded file" (opens Downloads; takes `.srt`, `.vtt`, `.ass`/`.ssa` and `.zip`, picking the file in a zip whose name best matches the video); and optional in-app search/download from OpenSubtitles. Every subtitle is converted to UTF-8 SRT (non-UTF-8 files are read as Windows-1256 by default, which suits Arabic) and sent to the TV with Samsung's `CaptionInfo.sec` header and DIDL tags.

## Install

Every push to `main` builds a debug APK on GitHub Actions:

- the **Latest build** release has the newest APK, or
- the **Actions** tab › newest run › `reelcast-apk` artifact.

Open the APK on the phone and allow installing from that source. Builds are signed with the debug key in this repo, so each new build installs over the last one.

## Subtitles without any account

Subtitle menu › **Find on the web** opens a browser search for the movie in your first subtitle language. Download a subtitle there (`.srt` or `.zip` from sites like SubDL or OpenSubtitles), come back to Reelcast, and pick it from Downloads. It plays on the phone and is sent to the TV.

## Optional: in-app OpenSubtitles search

Every subtitle API (OpenSubtitles, SubDL) needs an API key tied to an account, so in-app search stays optional:

1. Make a free account at opensubtitles.com.
2. Create an API key (Profile › API consumers).
3. Paste it in Reelcast › Settings. "Search OpenSubtitles" then shows in the subtitle menu.

The key and login stay on the phone (app-private storage). Nothing is committed to this repo.

## Build locally

Android Studio (Ladybug or newer) or `./gradlew assembleDebug` with JDK 17 and the Android SDK (platform 35).

See [docs/HANDOFF.md](docs/HANDOFF.md) for how the code is laid out and why.
