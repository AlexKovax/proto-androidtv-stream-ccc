# CCC Live TV

A lightweight, remote-first **Android TV** application to watch the **5 main halls** live streams from the Chaos Communication Congress ([streaming.media.ccc.de](https://streaming.media.ccc.de/)) **and browse/play 40C3 VOD replays** ([media.ccc.de](https://media.ccc.de/)), built and tested for **Xiaomi Mi Box** and compatible with any Android TV / Google TV device (Android 5.0+, API 21+).

The app opens straight onto a single-screen 3+2 grid of the 5 main halls with live preview frames and current talk metadata — press **OK** on your TV remote to watch live in fullscreen, or switch to the **40C3 Replays** tab in the header to browse and watch recorded talks on demand.

---

## Features

- **All 5 Main Halls on one screen** — dynamically fetched from the official C3VOC API (e.g. `access`, `distribute`, `fork`, `inspect`, `modify` for **40C3: Model Citizens**, and automatically adapts to future CCC events).
- **Live thumbnails, progress & schedule** — displays each room's live preview poster, current talk title, speaker, time slot, live progress bar + remaining time, and the upcoming talk (auto-refreshing every 60 seconds).
- **Full day schedule (Fahrplan) drawer** — open the **Schedule** side drawer inside the player to browse today's full lineup for the current hall (times, durations, languages, speakers, and abstracts), automatically scrolled to the active talk.
- **Native HLS fullscreen player with live-edge status** — powered by **AndroidX Media3 (ExoPlayer)** with hardware H.264/AAC decoding, HTTP 302 edge-redirect support, screen wake-lock (`keepScreenOn`), automatic reconnection, and a dynamic **LIVE / PAUSED / delay (`-25s`)** badge with one-click jump back to live.
- **Multi-language audio & quality dropdowns** — pick directly from an anchored dropdown menu for `Native`, `Translated`, and `Translated-2` audio tracks embedded in the C3VOC HLS v6 master playlist, or choose video quality (`Auto` / `1080p` / `576p`).
- **Fast room zapping with live talk titles** — the in-player HUD shows all 5 halls with their current talk titles (or upcoming talk during breaks) so you can see what's playing elsewhere and switch in one click (or via `CH+` / `CH-`).
- **40C3 Replays catalog & VOD player** — switch to the **40C3 Replays** tab in the header to browse all recorded **40C3** talks in a remote-friendly 3-column grid with filters (**All**, **Featured**, **Day 1–4**, tracks), language filter (**All / EN / DE / FR** including talks with French live translation), and sorting (**Recent / Popular / Schedule**).
- **Full-featured Replay player with resume** — plays multi-audio-track H.264 MP4 recordings with instant audio language switching, **1080p / 576p** quality switching, playback speed (`0.75×` to `2×`), quick D-pad seeking (`-10s/+10s` & `-30s/+30s`), a scrollable **Talk Details** side drawer, and automatic local watch-progress / resume memory.
- **Localized (EN / FR) & tiny footprint** — English default with French (`values-fr`) localization, pure Kotlin + Android Views + Media3 (~7.2 MB APK), zero telemetry, zero ads.

---

## Remote Controls

### Home Screen (Live & 40C3 Replays)

| Button | Action |
| --- | --- |
| **D-Pad (Arrows)** | Move focus between the 5 live halls (or 3-column replay grid), filters, header tabs (**Live** / **40C3 Replays**), and **Refresh** |
| **OK / Enter** | Watch the focused hall / replay, switch tab, or apply a filter / language / sort option |
| **Back** | Return to **Live** when in **40C3 Replays**, or exit the app from **Live** |

### Fullscreen Live Player

| Button | Action |
| --- | --- |
| **OK / Arrows / Menu** | Show the HUD overlay (5-hall cards with live talk titles, audio & quality dropdowns, schedule drawer, jump to live) |
| **CH+ / CH-** | Zap directly to the next / previous main hall |
| **Play / Pause** | Toggle playback |
| **Back** | Close open schedule drawer / dropdown, hide the HUD overlay, or return to the 5-hall grid |

### Fullscreen Replay Player

| Button | Action |
| --- | --- |
| **OK / Enter** | Toggle Play / Pause (when HUD is hidden) or activate focused HUD control |
| **Left / Right** | Quick seek `-10s` / `+10s` when HUD is hidden, or navigate HUD buttons |
| **Up / Down / Menu** | Show the HUD overlay (timeline, `-30s/+30s`, audio language, quality, speed, talk details drawer) |
| **Rewind / Fast-Forward** | Seek `-30s` / `+30s` |
| **Back** | Close open details drawer / dropdown, hide the HUD overlay, or return to the 40C3 Replays grid |

---

## How It Works

### Live Streams

The app queries the public, unauthenticated **C3VOC** live stream API:

```
https://streaming.media.ccc.de/streams/v2.json
```

1. Selects the currently streaming conference (`isCurrentlyStreaming: true`) and its `Main Halls` group.
2. Reads each room's live preview image (`poster` / `thumb`), schedule metadata (`talks.current` & `talks.next`), and video HLS URL (`hd-native`, e.g. `https://cdn.c3voc.de/hls/s1/native_hd.m3u8`).
3. Feeds the HLS v6 master playlist directly to **Media3 ExoPlayer**, which follows the CDN's HTTP 302 redirect to the nearest edge server and exposes both the adaptive video renditions (`1920x1080`, `1024x576`) and the live interpretation audio tracks (`Native`, `Translated`, `Translated-2`).

### 40C3 Replays (VOD)

The **40C3 Replays** tab queries the public **media.ccc.de** (Voctoweb) REST API:

```
https://api.media.ccc.de/public/conferences/40c3
https://api.media.ccc.de/public/events/<guid>
```

1. Loads the 40C3 conference catalog (titles, speakers, thumbnails, view counts, days, halls, tracks, and available translation languages) with a 5-minute in-memory cache and bounded LRU thumbnail caching.
2. When a talk is opened, fetches its recordings and prioritizes multi-audio-track H.264 MP4 files (`h264-hd` 1080p and `h264-sd` 576p) for universal hardware decoding and instant audio track switching in **Media3 ExoPlayer**.
3. Persists playback progress locally in `SharedPreferences` so partially watched talks display a progress bar and resume automatically.

---

## Build & Sideload

### Prerequisites

- **JDK 17+** (tested with OpenJDK 21)
- **Android SDK** with platform `android-34`, `build-tools;34.0.0`, and `platform-tools` (`adb`)

### 1. Build the APK

```bash
git clone https://github.com/AlexKovax/proto-androidtv-stream-ccc.git
cd proto-androidtv-stream-ccc

# Point Gradle to your local Android SDK (if ANDROID_HOME is not set)
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew assembleDebug
```

The compiled APK will be generated at:

```
app/build/outputs/apk/debug/app-debug.apk
```

### 2. Enable ADB on Your Android TV / Mi Box

1. Go to **Settings → Device Preferences → About** and click **Build** 7 times to unlock Developer Options.
2. Go to **Settings → Device Preferences → Developer Options** and enable **USB debugging** (on Mi Box / Android TV, this also enables ADB over TCP port `5555`).
3. Find your TV's local IP address under **Settings → Network & Internet**.

### 3. Sideload & Launch over the Network

```bash
# Connect to your Android TV (accept the RSA authorization prompt on your TV screen)
adb connect <TV_IP>:5555

# Install the APK
adb -s <TV_IP>:5555 install -r app/build/outputs/apk/debug/app-debug.apk

# Launch the app immediately
adb -s <TV_IP>:5555 shell am start -n de.ccc.streamtv/.MainActivity
```

Once installed, **CCC Live** also appears natively in your Android TV app drawer with a Leanback TV banner.

---

## Project Structure

```
app/src/main/
├── AndroidManifest.xml                   # Leanback TV launcher & permissions
├── java/de/ccc/streamtv/
│   ├── CccModels.kt                      # Live data models (ConferenceStreams, RoomStream, TalkInfo, ScheduleDay)
│   ├── CccApi.kt                         # Client & JSON parser for streams/v2.json
│   ├── ScheduleApi.kt                    # Fahrplan XML parser & 15-min cache for today's hall schedule
│   ├── StreamRepository.kt               # Shared in-memory live stream state
│   ├── ReplayModels.kt                   # Replay data models (ReplayCatalog, ReplayEvent, ReplayRecording, ReplayMediaBundle)
│   ├── ReplaysApi.kt                     # Client & parser for media.ccc.de 40C3 conference & event recordings API
│   ├── ReplaysRepository.kt              # In-memory cache for 40C3 replay catalog & event media bundles
│   ├── WatchHistoryStore.kt              # Local SharedPreferences watch-progress & resume store
│   ├── ReplayGridAdapter.kt              # 3-column RecyclerView adapter for 40C3 replay cards
│   ├── ThumbnailLoader.kt                # Async image loader (fresh live posters + bounded LRU cache for replays)
│   ├── MainActivity.kt                   # Live 5-hall grid & 40C3 Replays tab with filters, sort, and D-pad navigation
│   ├── PlayerActivity.kt                 # Fullscreen Media3 HLS live player, HUD, dropdowns, schedule drawer & live-delay badge
│   └── ReplayPlayerActivity.kt           # Fullscreen Media3 VOD player with seek, multi-audio, quality, speed, resume & info drawer
└── res/
    ├── layout/                           # activity_main.xml, item_room_card.xml, item_replay_card.xml, activity_player.xml, activity_replay_player.xml, item_hud_room.xml, item_schedule_event.xml
    ├── drawable/                         # TV banner, focus borders, HUD cards/dropdowns, progress bars, live/replay/duration badges
    ├── color/                            # Focus-aware TV pill text colors
    ├── values/                           # Dark TV theme, colors, English strings (default)
    └── values-fr/                        # French strings
```

---

## Credits & License

- Live streams, thumbnails, and metadata are generously provided by the **Chaos Computer Club Video Operation Center ([C3VOC](https://c3voc.de/))** at [streaming.media.ccc.de](https://streaming.media.ccc.de/).
- This project is released under the **MIT License** — see [LICENSE](LICENSE).
