# Lyra

[中文](README.zh-Hans.md)

[![Downloads](https://img.shields.io/github/downloads/xiaosuyy/Lyra/total?label=downloads&color=2ea44f)](https://github.com/xiaosuyy/Lyra/releases)
[![Release](https://img.shields.io/github/v/release/xiaosuyy/Lyra?display_name=release&label=release&color=ff2d55)](https://github.com/xiaosuyy/Lyra/releases/latest)
[![Last Commit](https://img.shields.io/github/last-commit/xiaosuyy/Lyra/main?label=last%20commit&color=007aff)](https://github.com/xiaosuyy/Lyra/commits/main)
[![License](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

<p align="center">
  <img src="docs/icon.png" width="128" alt="Lyra icon" />
</p>

<p align="center">
  A native Android music player built with Kotlin and Jetpack Compose
</p>

> [!IMPORTANT]
> **This project is still in development.** Core features keep improving; online interfaces and OS versions can still change compatibility.

> This is an unofficial open-source project, not affiliated with, partnered with, or authorized by any content provider.

## Current version: 1.2.2

`1.2.2` (2026-12-16) is a playback fix release: online playback restored, displayed track matches actual playback, artwork and downloads fixed. See CHANGELOG.md.

- Download and full notes: [GitHub Releases](https://github.com/xiaosuyy/Lyra/releases/tag/1.2.2)
- Version history: [CHANGELOG.md](CHANGELOG.md)

> [!WARNING]
> Online content is configured by the user and depends on external interfaces; long-term availability cannot be guaranteed. Logs can be exported from Settings → About for troubleshooting; they may contain account state, track info, and request URLs, so review them before sharing.

## About

Lyra is a native Android music player. The goal is a complete listening experience built on native platform capabilities rather than a WebView shell:

- UI and interaction built with **Kotlin + Jetpack Compose**;
- Playback, background audio, and system media sessions via **AndroidX Media3**;
- Multiple accounts, online library, local music, lyrics, downloads, and sync in one place;
- Platform enhancements use standard system capabilities and degrade gracefully where unsupported.

Root access is not required for normal use.

## Features

### Accounts and library

- Multiple accounts with per-account isolation and encrypted session storage;
- Online search across tracks, playlists, albums, artists, and podcasts;
- Favorites, user playlists, and recently played;
- Create playlists; add and remove tracks;
- Charts, daily picks, and personalized recommendations;
- Podcast categories, subscriptions, and episode details;
- Cloud file browsing, search, upload, playback, and deletion;
- Single/batch downloads with quality choice, offline lyrics, auto-cache, pause/resume;
- Local library browsing by track, artist, album, and folder;
- Global library search.

### Player

- Mini player plus two full-screen player appearances;
- Queue, play-next, and queue reordering;
- Background playback, system media controls, and lock-screen info;
- Artwork with dynamic-color backgrounds;
- Dual-player preloading with crossfade transitions;
- Ten-band equalizer, presets, and sleep timer;
- Expand/collapse animation and landscape player;
- Lyrics picture-in-picture and floating lyrics;
- Output device selection (speaker, Bluetooth, wired/USB);
- Control, casting, transfer, and listen-together between devices on the local network.

### Audio quality

- Multiple quality tiers; actual quality depends on track availability, account entitlements, and region;
- Automatic fallback when the requested tier is unavailable, with the actual tier displayed;
- When a track is unavailable, the full audio can be fetched from another available channel (opt-in in settings).

### Lyrics

- Line-by-line and word-by-word lyrics with translation and ruby annotations;
- Current-line tracking, scrolling, focus, and color transitions;
- Interlude countdown, tap-to-seek, and long-press sharing;
- Multiple dynamic lyric layouts and landscape lyrics;
- System media lyrics and a standalone lyrics notification.

### Sync and data

- Sync isolated per account; account switches require confirmation;
- Local backup export/import with automatic pre-import snapshot;
- Local playlists are not cloud-synced; migrate them via backup;
- Update package integrity and signature verification;
- Redacted log export.

### More

- Listen-together rooms with member and queue sync;
- Contacts, conversations, and in-app sharing;
- Music recognition from microphone and system audio;
- First-launch onboarding, in-app changelog and log viewer;
- Feature toggles, page ordering, and settings reset;
- User-imported resolver scripts running in a restricted runtime.

## Tech stack

| Purpose | Implementation |
| --- | --- |
| UI | Kotlin + Jetpack Compose |
| Navigation / lifecycle | AndroidX Navigation / Lifecycle |
| Audio playback | AndroidX Media3 |
| System media control | MediaSession / MediaSessionService |
| Networking | OkHttp |
| Image / artwork loading | Coil 3 |
| Async work | Kotlin Coroutines |
| Glass / backdrop effects | Native backdrop implementation |

## Requirements

- Android 8.0 (API 26) or later;
- Android SDK 37;
- JDK 17;
- Gradle 9.5.0;
- Android Studio recommended for opening the `android/` directory.

Some visual capabilities require newer Android versions; older versions use degraded styles.

## Building locally

1. Clone the repository:

   ```bash
   git clone https://github.com/xiaosuyy/Lyra.git
   cd Lyra
   ```

2. Open `android/` in Android Studio, install Android SDK 37, and use JDK 17.

3. Or build the debug APK with Gradle:

   ```bash
   cd android
   ./gradlew :app:assembleDebug --no-daemon --max-workers=2 --stacktrace
   ```

4. Artifacts land in:

   ```text
   android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
   android/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk
   ```

## Release signing verification

Release APKs are signed with the project release certificate. Its SHA-256 fingerprint is:

```text
DF:CC:A9:86:5B:87:A4:02:D3:41:98:5A:48:EB:13:2B:D8:67:9D:FA:6D:9D:50:2F:36:5D:D1:62:10:A5:EB:E9
```

Verify with Android SDK Build Tools:

```bash
apksigner verify --verbose --print-certs Lyra-1.2.2.apk
```

## Project structure

```text
.
├── android/
│   ├── app/
│   │   └── src/main/
│   │       ├── kotlin/com/lladlam/melox/
│   │       │   ├── core/          # accounts, networking, quality, lyrics, library models
│   │       │   ├── playback/      # playback service and resource resolution
│   │       │   ├── platform/      # platform adapters
│   │       │   └── ui/            # screens, player, library, glass effects
│   │       └── res/
│   ├── build.gradle.kts
│   └── settings.gradle.kts
├── .github/workflows/             # CI / Release
├── LICENSE
└── README.md
```

## Open-source credits

The main codebase is GPLv3; bundled and directly used open-source components remain under their own licenses. Attribution for bundled code and main dependencies:

- Upstream open-source project [youshen2/MeloX](https://github.com/youshen2/MeloX) (GPLv3) — main source of the UI and business logic;
- AndroidX / Jetpack Compose and AndroidX Media3 (Apache License 2.0);
- Prebuilt audio decoder component (GPL-3.0) for software-decoding fallback on older devices;
- Coil, OkHttp, kotlinx.coroutines, ZXing (Apache License 2.0);
- Bundled catalog module (GPL-3.0) under `android/innertube/`;
- Stream-resolution library (GPL-3.0);
- Local inference runtime (MIT) for lyrics alignment;
- Script runtime (under its wrapper and engine licenses) for isolated resolver scripts;
- Glass-effect components and adapted examples (under their license);
- Font licensing: see [SF-Pro-NOTICE.md](docs/SF-Pro-NOTICE.md); body text uses the system font by default, optional fonts download on demand and are not bundled.

## Contributing

Contributions are welcome. Please file issues with screenshots and logs; send pull requests to the `contributor` branch with a screen recording or screenshots proving the change works on a real device.

Not accepted: features unrelated to music/experience, content violating laws or regulations, destructive changes.

## Disclaimer

This project is developed for learning, research, and open-source exchange.

- It does not aim to bypass payment, copyright, region, or service restrictions;
- Users must comply with local laws, the terms of services they use, and music copyright requirements;
- External interfaces may change; continued availability is not guaranteed;
- No warranty is provided, as stated in the license; use at your own risk.

## License

The main codebase is released under the **GNU General Public License version 3 (GPLv3)**; see [LICENSE](LICENSE).

When copying, modifying, or distributing this project, follow GPLv3 requirements on source availability, copyright notices, change notices, and same-license distribution.

## Sponsors

Thanks to these supporters!

| Sponsor | Amount |
| --- | --- |
| user\_26d40 | CNY 50 |
| user\_aec4c | CNY 6 |
| Bai | CNY 5 |
| 中末 | CNY 8.88 |
| user\_361ef | CNY 20 |
| user\_f8b67 | CNY 12.24 |
| 清风与黑糖C | CNY 18 |

Third-party code, libraries, resources, and models remain under their respective licenses. Contributors retain copyright in their contributions.
