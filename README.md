# SubStream Browser

An Android video browser, Media3 player, and **on-device AI dual-subtitle studio** built with Kotlin, Jetpack Compose, and Mozilla GeckoView.

**Latest version:** `v2.7.5` (`arm64-v8a` · Android 8.0+ / API 26–36)

---

## Features

### Built-in Browser & Media Detection
- Powered by **Mozilla GeckoView** with a bundled WebExtension media sniffer.
- Detects direct video streams (MP4, HLS `.m3u8`, DASH `.mpd`, YouTube streams) and external subtitles (VTT/SRT) in real time.
- Ad/popup blocking, per-tab history & bookmarks, desktop mode toggle, and swipe-on-address-bar tab switching.

### Native Video Player (Media3 / ExoPlayer)
- Supports **HLS, DASH, RTSP, MP4, MKV, and FFmpeg** software decoding fallback.
- **Adaptive bitrate & RAM-aware buffering** for smooth playback and instant seeking.
- **Unified player gestures:**
  - Single tap: toggle controls HUD
  - Double-tap left/right: seek `-10s` / `+10s`
  - Long-press: hold `2.0x` playback speed (restores prior speed on release)
  - Horizontal swipe: smooth timeline scrub with preview
  - Vertical swipe left/right: adjust brightness / volume
  - Two-finger pinch: smooth zoom (`1.0x–3.0x`)
- Picture-in-Picture (PiP) with remote controls, A–B loop, sleep timer, night filter, and DLNA/TV casting.

### Dual Subtitles & On-Device AI
- **Dual Subtitle Overlay** with full RTL support (Arabic, Hebrew, Persian, Urdu), customizable font sizes, colors, background opacity, padding, and offset sync (`±60s`).
- **Offline On-Device AI Translation:**
  - **LiteRT-LM** (e.g., Gemma) with automatic **OpenCL GPU / CPU** selection, GPU crash safe-mode fallback, and playhead-first micro-batching.
  - **Google ML Kit Translate** offline language packs and optional online fallback.
- **Offline Speech-to-Text (Whisper):** On-device ASR subtitle generation with background ahead-prefetching.
- **Burned-In Subtitle OCR (ML Kit):** Extracts and translates hardcoded subtitles from video frames.
- **Hardware-Aware Auto-Tuning:** Probes RAM, CPU big/little topology, GPU OpenCL availability, and thermal status off the Main thread to tune `FAST`, `BALANCED` (default), or `MAX_QUALITY` profiles automatically.

### Torrent Streaming & Offline Downloads
- Stream **magnet links and `.torrent` files** directly over a loopback HTTP server with sequential piece look-ahead and multi-file selection.
- Download streams and AI models offline with background progress notifications and a private Vault in Library.

### Adaptive Phone & Tablet UI
- **Phone (`< 600dp`):** Bottom navigation bar with mini-player & progress chip.
- **Tablet & Large Screens (`>= 600dp`):** Edge **Navigation Rail**, adaptive multi-column Library grids (`LazyVerticalGrid`), centered capped reading widths in Settings & Downloads, and density-aware gestures enabled inline without forcing landscape.

### Privacy & Security
- Strict input validation and SSRF/loopback protections for external media URLs.
- Automatic cross-origin `Cookie` / `Authorization` header stripping on redirects.
- Scoped `FileProvider` exports (`cacheDir/exports/`) and URL/token log redaction.
- `android:allowBackup="false"` and ML Kit background telemetry services removed from the merged manifest.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language & UI | Kotlin · Jetpack Compose · Material 3 |
| Browser Engine | Mozilla GeckoView + WebExtension (JS) |
| Video Player | AndroidX Media3 (ExoPlayer, HLS, DASH, RTSP, OkHttp, FFmpeg) |
| On-Device AI | LiteRT-LM (OpenCL GPU / CPU) · Whisper.cpp · ML Kit Translate & OCR |
| Torrents | libtorrent4j + local HTTP range server |
| Storage | Jetpack DataStore · Scoped `FileProvider` |
| Requirements | Android 8.0+ (`minSdk = 26`, `targetSdk = 36`, `compileSdk = 36`, `arm64-v8a`) |

---

## Installation

1. Download the latest APK from the **Releases** tab on GitHub.
2. Open the APK on your `arm64-v8a` Android device (Android 8.0+) and allow installation from unknown sources if prompted.
3. Optional: Open **Settings → AI Models** inside the app to download offline translation or Whisper models.

---

## Building from Source

### Prerequisites
- **JDK 17**
- **Android SDK** (API 36) & Android NDK

### Commands
```bash
# Build debug APK
./gradlew :app:assembleDebug

# Run unit tests
./gradlew :app:testDebugUnitTest

# Full verification pipeline (JS syntax, -Werror compile, tests, APK, DEX guard)
./scripts/verify.sh
```

> Kotlin warnings are treated as errors (`allWarningsAsErrors = true`).

---

## Project Structure

```text
app/src/main/java/com/substream/browser/
├── ai/          # Hardware profiling, LiteRT-LM, Whisper, OCR, model downloads
├── browser/     # GeckoView manager, tabs, prompt shield, WebExtension bridge
├── data/        # Settings, media state, downloads, torrent stream server, security
├── downloads/   # Video picker, offline downloads, torrent UI
├── library/     # Bookmarks, history, local videos, private vault
├── model/       # Shared domain models & trace state
├── player/      # Media3 engine, adaptive buffering, unified gestures, overlays
├── settings/    # Settings pages, AI tuning, diagnostics
├── subtitle/    # Cue parsers, translation pipeline, exporters
└── ui/          # Theme, navigation bar/rail, shared components
```

---

## Disclaimer

SubStream Browser is a general-purpose web browser and media player. Users are responsible for ensuring they have the rights to access and download any media they view or save.
