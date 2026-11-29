<div align="center">

<img src="docs/assets/icon-512.png" width="96" alt="Kafe TV icon">

# Kafe TV

**A fast, clean, ad-free home screen for Google TV / Android TV, LG (webOS), and Samsung (Tizen).**

Liquid Glass design, built-in **AirPlay** receiver for iPhone & iPad, sunset-aware day/night themes, live weather, QR-code phone photo uploads, and streaming picks from your own apps.<br>
No ads. No telemetry. One click to return to the stock launcher.

![Android TV](https://img.shields.io/badge/Android%20TV%20%2F%20Google%20TV-API%2026%2B-3DDC84?logo=android&logoColor=white)
![webOS](https://img.shields.io/badge/LG-webOS-A50034)
![Tizen](https://img.shields.io/badge/Samsung-Tizen%202.3%2B-1428A0)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

**English** | [Português (Brasil)](README.pt-BR.md)

<br>

<img src=".github/preview.png" width="880" alt="Kafe TV home screen">

</div>

---

## What's New in Kafe TV

Kafe TV started as a fork of [free-my-tv](https://github.com/simbasjungles/free-my-tv) and introduces a new identity (`io.kafetv`, v1.0) along with major features and visual refinements:

- **Native AirPlay Receiver (iPhone & iPad)** — Mirror screen and audio from iOS/iPadOS directly to your Android TV without paid third-party apps. Built natively in Java + C/JNI (`libairplay.so` with `mdnsd`, FairPlay, Ed25519, and Curve25519), featuring low-latency H.264 `MediaCodec` video, AAC-ELD audio, automatic portrait/landscape scaling, automatic mDNS recovery on boot or Wi-Fi reconnect, and a toggle in *System → AirPlay*.
- **Liquid Glass Clock Screen & Bundled 4K Wallpaper** — Refractive AGSL Liquid Glass clock paired with a bundled 4K mountain wallpaper, zero gray flash on startup, and unified screensaver fallback across Android TV, webOS, and Tizen.
- **QR Code Phone Photo Manager** — Upload and delete your own screensaver/home photos straight from your phone over local Wi-Fi by scanning a QR code on the TV (*Screensaver → My Photos*), with no computer or ADB required.
- **Reorganized Apple tvOS-Style Settings** — Clean, focused settings categories (*Home Screen, Home Settings, Picks, Screensaver, Weather, System, TV Settings*) with solid light/dark tvOS-inspired presentation.
- **Long-Press App Context Menu** — Hold **OK** on any app in the shelf or *All Apps* to reorder, pin/unpin, inspect, or uninstall; pinned shelf apps remain accessible inside *All Apps*.
- **Customizable Top-Right Quick Buttons** — Choose and reorder the quick shortcuts in the top-right corner (*Live TV* and *HDMI Inputs*, alongside fixed *Notifications* and *Settings*).
- **Atomic Background TMDB Caching & Nuvio Support** — Disk and RAM preloaded recommendations so cards never appear blank on wake, plus direct **Nuvio** deep links and personal **Plex** server picks.
- **Built-In TMDB Search** — Search movies and TV shows directly from the home screen with recent search history, async streaming provider resolution, and rich result cards.
- **Dcolor GD1 4K Remote Button Remapping** — Dedicated remote button remapping for Dcolor GD1 4K alongside TCL, Sony, Hisense, Xiaomi, Vestel, KTC, and Formovie devices.

---

## Core Features

- **Zero Ads & Zero Bloat** — No sponsored rows, promotional banners, or auto-playing trailers.
- **Liquid Glass App Shelf** — Crisp brand-colored tiles (Netflix, YouTube, SmartTube, Globoplay, Prime Video, Disney+, HBO Max, Crunchyroll, Nuvio, LocalSend, Apple TV, Spotify, Plex, Stremio, Kodi, VLC, and more).
- **Trending Picks & Continue Watching** — Choose between *Picks* (filtered to your installed streaming apps), Android TV's *Continue Watching* row, or the minimalist *Liquid Glass Clock* at the top of the home screen.
- **Weather & Bottom Drawer** — Press down from the shelf to open TV inputs, quick shortcuts, and the full weather card (current conditions, daily high/low, 6-hour or 5-day forecast, and sunrise/sunset via Open-Meteo).
- **Now Playing** — Displays currently playing music, podcasts, or radio in the top bar and on the screensaver.
- **Sunset-Aware Light & Dark Theme** — Automatically switches between light and dark modes based on your city's real sunrise and sunset times.
- **Built-In Screensaver** — Full-screen Ken Burns slideshow using trending artwork or your own uploaded photos, topped with a Liquid Glass clock.
- **Sleep Timer** — Automatically turns off the TV after 5 minutes to 4 hours, with an optional floating countdown pill over any app.
- **Safe & Reversible** — No root required. System packages are never uninstalled (only disabled per-user via local ADB). One click on *Original* restores everything, and a built-in watchdog automatically reverts if repeated crashes ever occur.

---

## Installation

### Google TV / Android TV

#### Prerequisites
- **On the TV:** Enable *Developer options* (*Settings → System → About → Android TV OS build* 7 times) and enable **USB debugging** (or **Wireless debugging**).
- **On your computer:** JDK 17+, Android SDK (`build-tools;34.0.0`, `platforms;android-34`, and `ndk` to compile `libairplay.so`), `adb`, and Bash (Git Bash or WSL on Windows).

#### 1. Configure (`config.properties`)
Running `./build.sh` the first time creates `config.properties` (git-ignored) from `config.example.properties`. All settings are optional and can also be adjusted on the TV:

| Key | Description | Default |
|---|---|---|
| `tmdb_key` | Free [TMDB API key](https://www.themoviedb.org/settings/api) for trending picks (can also be sent from your phone via QR code on the TV) | empty |
| `tmdb_region` | Two-letter streaming catalog region (`US`, `BR`, `PT`, `DE`, …) | `US` |
| `watchmode_key` | Optional [Watchmode API key](https://api.watchmode.com/) to deep-link picks directly to title pages | empty |
| `plex_url`, `plex_token` | Optional `plex.direct` URL and token to include your Plex server's latest titles | empty |
| `latitude`, `longitude`, `city` | Initial weather coordinates and city name (editable on the TV under *Weather → City*) | — |
| `language` | `auto` (follows TV language) or language code (`en`, `pt`, `es`, `de`, …) | `auto` |
| `temperature` | `C`, `F`, or `auto` | `auto` |
| `theme` | `auto` (dark from sunset to sunrise), `light`, or `dark` | `auto` |
| `screensaver` | `true` to use Kafe TV's screensaver; `false` to keep the TV's original screensaver | `true` |

#### 2. Build & Install
```bash
./build.sh
adb connect <TV_IP>:<PORT>
adb install -r KafeTV.apk
```

> **Tip:** To build a generic APK without `config.properties` (auto-detecting city/region from the TV's time zone), run `./build.sh --generic`.

#### 3. Activate on the TV
Open **Kafe TV → Home Screen → Kafe TV** and accept the *Allow USB debugging?* prompt with *Always allow*.

To switch back to the stock launcher at any time: **Kafe TV → Home Screen → Original**.

---

### LG (webOS) & Samsung (Tizen)

Kafe TV includes a lightweight ES5 web version (`web/`) packaged for LG webOS and Samsung Tizen TVs:

```bash
# LG webOS (Developer Mode)
python3 webos/build.py
python3 webos/install.py <TV_IP>

# Samsung Tizen (Developer Mode, signed with your Tizen/Samsung certificate profile)
python3 tizen/build.py --sign <PROFILE>
python3 tizen/install.py <TV_IP>
```

---

## Uploading Your Own Photos

You can add up to 100 custom photos for the home screen and screensaver in two ways:

1. **From your phone (QR Code):** On the TV, open **Kafe TV → Screensaver → My Photos**, scan the QR code with your phone on the same Wi-Fi network, and upload or delete photos directly in your browser.
2. **From your computer (ADB):**
   ```bash
   python3 tools/photos.py <TV_IP> photo1.jpg holidays/
   ```

Photos are automatically cropped to 16:9 at 1080p with EXIF/GPS metadata stripped.

---

## Architecture

The Android app is built **without Gradle and with zero third-party Java dependencies** (`aapt2 → clang (NDK) → javac → d8 → zipalign → apksigner`), producing a lean ~3 MB APK rendered directly on a single `Canvas` at 60 fps with AGSL shaders.

| File / Directory | Purpose |
|---|---|
| [`HomeView.java`](app/src/io/kafetv/HomeView.java), [`HomeDrawer.java`](app/src/io/kafetv/HomeDrawer.java), [`AllAppsSheet.java`](app/src/io/kafetv/AllAppsSheet.java), [`ContextMenuPanel.java`](app/src/io/kafetv/ContextMenuPanel.java), [`NotificationPanel.java`](app/src/io/kafetv/NotificationPanel.java) | Home screen rendering, bottom drawer, All Apps grid, held-OK context menu, and Notification Center |
| [`HomeApps.java`](app/src/io/kafetv/HomeApps.java) | App discovery, shelf management, customizable top buttons, TV inputs, and streaming-stick detection |
| [`HomeMode.java`](app/src/io/kafetv/HomeMode.java) | Switching between Kafe TV and Original via local ADB (`127.0.0.1:5555`), safe debloat, and `PROTECTED` package guardrails |
| [`AirPlayServer.java`](app/src/io/kafetv/AirPlayServer.java), [`AirPlayActivity.java`](app/src/io/kafetv/AirPlayActivity.java), [`AirPlayCrypto.java`](app/src/io/kafetv/AirPlayCrypto.java), [`BinaryPlist.java`](app/src/io/kafetv/BinaryPlist.java) | Native AirPlay receiver (RTSP, low-latency H.264 `MediaCodec` mirroring, AAC-ELD audio, Binary Plist) |
| [`app/jni/`](app/jni) | Native `libairplay.so` library (C/JNI: IPv4/IPv6 `mdnsd` advertiser, FairPlay `playfair`, `Ed25519`, `Curve25519`) |
| [`RemoteKeys.java`](app/src/io/kafetv/RemoteKeys.java), [`RemoteKeyService.java`](app/src/io/kafetv/RemoteKeyService.java) | Dedicated remote button remapping (Dcolor GD1 4K, TCL, Sony, Hisense, Xiaomi, Vestel, KTC, Formovie) |
| [`Recs.java`](app/src/io/kafetv/Recs.java), [`PlexClient.java`](app/src/io/kafetv/PlexClient.java), [`WatchmodeClient.java`](app/src/io/kafetv/WatchmodeClient.java), [`WatchEnricher.java`](app/src/io/kafetv/WatchEnricher.java) | TMDB trending picks with atomic background caching, Nuvio/Watchmode deep links, Continue Watching enrichment, and Plex integration |
| [`TmdbSearchDialog.java`](app/src/io/kafetv/TmdbSearchDialog.java) | Modal TMDB search dialog with search history, async streaming provider resolution, and rich result cards |
| [`HomeData.java`](app/src/io/kafetv/HomeData.java) | Weather forecasts, sunrise/sunset times, and city geocoding (Open-Meteo) |
| [`DreamView.java`](app/src/io/kafetv/DreamView.java), [`GlassClock.java`](app/src/io/kafetv/GlassClock.java) | Ken Burns screensaver and AGSL Liquid Glass clock |
| [`SettingsActivity.java`](app/src/io/kafetv/SettingsActivity.java), [`QrPairingScreen.java`](app/src/io/kafetv/QrPairingScreen.java) | Apple tvOS-inspired settings UI for home screen, AirPlay, shelf, top buttons, remote keys, weather, My Photos, and TMDB key |
| [`LanServer.java`](app/src/io/kafetv/LanServer.java), [`PhotoPage.java`](app/src/io/kafetv/PhotoPage.java), [`KeyPage.java`](app/src/io/kafetv/KeyPage.java), [`Qr.java`](app/src/io/kafetv/Qr.java) | Local one-time HTTP servers and QR code generator for phone photo uploads and TMDB key entry |
| [`WatchNext.java`](app/src/io/kafetv/WatchNext.java), [`WatchArt.java`](app/src/io/kafetv/WatchArt.java) | Android TV *Continue Watching* channel reader and local artwork loader |
| [`SleepTimer.java`](app/src/io/kafetv/SleepTimer.java), [`SleepOverlay.java`](app/src/io/kafetv/SleepOverlay.java) | Sleep timer scheduling and floating countdown overlay |
| [`Watchdog.java`](app/src/io/kafetv/Watchdog.java) | Crash safety net that automatically restores the stock launcher after 3 crashes in 5 minutes |
| [`web/`](web), [`webos/`](webos), [`tizen/`](tizen) | ES5 web home screen and packagers for LG webOS and Samsung Tizen |
| [`tools/`](tools) | Build validation (`check.sh`), artwork generator (`make_art.py`), translation validator (`translate.py`), and photo uploader (`photos.py`) |

---

## Privacy

No accounts, no analytics, no telemetry, and no trackers. Kafe TV communicates exclusively with:

- **TMDB** (`api.tmdb.org` / `image.tmdb.org`) — trending picks and artwork (only when a TMDB key is configured).
- **Open-Meteo** (`api.open-meteo.com` / `geocoding-api.open-meteo.com`) — weather forecasts and sunrise/sunset times for your selected city.
- **Watchmode** / **Plex** — only if you explicitly configure their keys/URL in `config.properties`.
- **Local Wi-Fi Network** — mDNS announcements for the AirPlay receiver (when enabled) and temporary local HTTP servers while the QR-code screens (*My Photos* / *TMDB Key*) are open.

---

## Credits & Acknowledgments

- **Upstream Project:** Kafe TV is forked from and built upon **[Free My TV](https://github.com/simbasjungles/free-my-tv)** by [`simbasjungles`](https://github.com/simbasjungles) and its contributors. Huge thanks to them for creating the original fast, ad-free TV home screen foundation.
- **Typography & Icons:** [Inter](https://rsms.me/inter/) font (OFL) and [Material Symbols](https://fonts.google.com/icons) (Apache 2.0).
- **QR Code Encoder:** Based on [Project Nayuki's QR Code generator](https://www.nayuki.io/page/qr-code-generator-library) (MIT).

---

## License

Released under the [MIT License](LICENSE).
