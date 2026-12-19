# Reelcast handoff notes

Short notes for whoever works on this next (person or Claude session).

## Stack

- Kotlin 2.0.21, AGP 8.7.3, Gradle 8.10.2, JDK 17. minSdk 26, targetSdk/compileSdk 35.
- UI: Jetpack Compose (Material 3, dark theme, orange accent `#FF8A3D`). Original look and name; it borrows MX Player's *interaction model* (gestures, lock, aspect, track switches, folder library) but none of its branding or assets.
- Playback: AndroidX Media3 ExoPlayer 1.5.1 with `PlayerView` (`useController = false`); controls are Compose.
- Network: plain `HttpURLConnection`/`DatagramSocket` for UPnP; OkHttp for OpenSubtitles.
- No dependency-injection framework; `ReelcastApp` holds the two singletons (`Prefs`, `CastManager`).

## Layout (`app/src/main/java/app/reelcast`)

| File | Role |
|---|---|
| `ReelcastApp.kt` | Application: prefs, cast manager, notification channel, Coil video-thumbnail loader |
| `MainActivity.kt` | Library (folders, videos, search, continue watching) and Settings screens |
| `data/VideoRepository.kt` | MediaStore query, folder grouping, in-memory `Playlist` |
| `data/Prefs.kt` | SharedPreferences: settings, resume positions, per-video subtitle, remembered TVs |
| `player/PlayerActivity.kt` | ExoPlayer lifecycle, playlist, subtitles, start/stop casting, brightness, rotation |
| `player/PlayerScreen.kt` | Compose player UI, gestures, TV remote screen |
| `player/Dialogs.kt` | Subtitle menu, OpenSubtitles search, audio track, speed |
| `cast/Discovery.kt` | SSDP multicast, unicast M-SEARCH, subnet sweep, probe of `:9197/dmr` (Samsung) |
| `cast/Renderer.kt` | Device description parsing (AVTransport/RenderingControl control URLs) |
| `cast/Upnp.kt` | SOAP calls: SetAVTransportURI, Play, Pause, Stop, Seek, GetPositionInfo, volume |
| `cast/MediaServer.kt` | Tiny HTTP server: byte ranges, DLNA headers, `CaptionInfo.sec`, subtitle with BOM |
| `cast/CastManager.kt` | Discovery state, cast session, 1 s polling, DIDL-Lite metadata |
| `cast/CastService.kt` | Foreground service (mediaPlayback): Wi-Fi and wake locks, Media3 `MediaSession`, media-style notification |
| `cast/CastSessionPlayer.kt` | Media3 `SimpleBasePlayer` that mirrors the TV session, so the notification, lock screen and volume keys control the TV |
| `subs/SubtitleFiles.kt` | Encoding detection to UTF-8, VTT/ASS→SRT, zip extraction, sidecar lookup, OpenSubtitles movie hash |
| `subs/OpenSubtitles.kt` | REST API v1 client (search, login, download) |
| `subs/OpenSubtitlesOrg.kt` | Keyless opensubtitles.org search and download, with the unofficial API as fallback |
| `subs/SubDL.kt` | SubDL API client (search with key, zip download without) |

## Decisions and why

- **Own UPnP code instead of jUPnP/Cling:** casting needs about six SOAP actions; a small client is easier to debug on a Samsung TV and avoids a large, partly unmaintained library.
- **Multi-access-point networks:** SSDP multicast often doesn't cross APs (or is filtered by "multicast enhancement"/IGMP snooping). So discovery also contacts saved TVs directly, sweeps the /24 (unicast M-SEARCH plus HTTP probe of the Samsung DMR port 9197), and offers "Add by IP". TVs are remembered by UDN; a new IP updates the saved address.
- **Samsung subtitles:** sent three ways at once: `CaptionInfo.sec` HTTP header on the video response, `sec:CaptionInfoEx`/`sec:CaptionInfo` in DIDL, and a second `<res>` with `text/srt`. Subtitle is UTF-8 with BOM.
- **Samsung "Allow" prompt:** the first SetAVTransportURI can hang until the user answers on the TV, so it gets a 45 s timeout and one retry.
- **MKV MIME type:** `video/x-matroska`. If a Samsung model refuses MKV, try `video/x-mkv` in `MediaServer.mimeFor`.
- **Fixed debug keystore in the repo** so CI builds install over each other. It is a throwaway debug key, not a release key.
- **Builds run on GitHub Actions** (`.github/workflows/build.yml`), which also updates the "Latest build" pre-release.

## Not done yet / ideas

- Not yet tested on the real U8000; first things to check are MKV playback, subtitle display, and seeking from the remote screen.
- Subtitle delay/offset control, subtitle styling options beyond size.
- Picture-in-picture, background audio for *local* playback (phone only), network shares (SMB) as sources.
- Casting directly from the library list without opening the player.
- On Android 13+, sidecar `.srt` files can't be read automatically (no broad storage permission); "Load from a file" covers that.

## Subtitle sources (0.1.2)

Joseph asked to avoid making an API key. Every subtitle API checked (OpenSubtitles REST v1, SubDL) needs one tied to an account. 0.1.1 tried a keyless browser search plus file picker; he found it impractical. 0.1.2 brings search back inside the app with SubDL (`subs/SubDL.kt`, strong Arabic coverage, free key, keyless zip downloads) and keeps OpenSubtitles as an optional second source. The search dialog queries every source that has a key in parallel and ranks by OpenSubtitles hash match, then file-name closeness, then downloads. Keys are user settings only: the release APK is public, so a key built into it could be extracted.

## Keyless search (0.1.3)

Joseph pointed to github.com/bipuldey19/Opensubtitles-Unofficial-API and said to use it. `subs/OpenSubtitlesOrg.kt` searches opensubtitles.org with no key: first `rest.opensubtitles.org/search/...` (X-User-Agent `TemporaryUserAgent`; path parts in alphabetical order; hash + size search, then title search; downloads are `.gz`), and if that fails, that project's hosted demo (`opensubtitles.bymirrorx.eu.org/api/{lang}/search` then `/view`). Language codes go from two letters to opensubtitles.org's three (`ar`→`ara`). Neither path could be tested from the build sandbox (network blocked), so the first real test is on the phone. Known risk: opensubtitles.org may answer anonymous downloads with a "become VIP" page once a free limit is hit; the app reports that instead of saving it.

## 0.1.4: hidden folders and background casting

Joseph asked for a hide button on folders, and for casting to keep going when he leaves the app, with a Spotify-style notification.

- **Hidden folders:** ⋮ on a folder row (or long press) → "Hide folder", with Undo on a snackbar. Stored in `Prefs.hiddenFolders` (bucket id → name, JSON in SharedPreferences, exposed as a `StateFlow`). Hidden folders are left out of the list, search and "Continue watching". A footer line in the library counts them and opens Settings, where each can be shown again.
- **Background casting:** `CastManager` already lived in the `Application`, so the session survived leaving the player; what was missing was a proper media notification and session. `CastService` now owns a Media3 `MediaSession` around `CastSessionPlayer` (no playback, it mirrors `CastManager.session` and forwards play/pause, seek, stop and device volume). The notification is a `MediaStyle` with Back / Play-Pause / Forward / Stop, the video frame as artwork, `VISIBILITY_PUBLIC` for the lock screen. On Android 13+ the system draws the controls from the session: a seek bar from the player state and Back/Forward/Stop from the session's custom layout. The player reports `PLAYBACK_TYPE_REMOTE` with volume 0–100, so the phone's volume keys change the TV volume while casting.
- The service stays in the foreground while paused (so the HTTP server keeps serving), keeps running if the app is swiped from recents, and stops itself when the cast stops, finishes or fails.
- Tapping the notification opens `PlayerActivity` with `EXTRA_FROM_CAST`; if the player is still open it keeps its state, otherwise it reopens on the cast video without restarting it.
- Android 13+: the notification permission is asked the first time he casts (it was only asked together with the video permission before).
- Not tested on a phone yet. Things to check: notification controls on his phone's Android version, lock-screen controls, volume keys, and that a long cast survives screen-off. Some phone makers' battery savers kill background apps; if casting stops with the screen off, setting Reelcast's battery use to "Unrestricted" is the fix.
