# SubStream Browser

Android video browser and player with **on-device AI audio-to-subtitle translation**, real-time dual subtitles, smart buffering, torrent streaming, and Google Cast support.

## Highlights (v2.8.0)

- **Adaptive Architecture (`AdaptiveBudgets` + `ThermalGovernor`):**
  - Replaced legacy fixed thermal tables and hardcoded thresholds with live OS-calibrated math driven by `PowerManager.thermalHeadroomThresholds` (API 35+), `ActivityManager.MemoryInfo`, `StatFs` free disk space, and `DisplayMetrics`.
  - Dynamic lookahead ceilings, sleep/resume floors, pending queue depth, `PipelineStatusBar` cushion hints, disk cache caps (`media_cache`, `torrent_streams`, `translation_cache`), AI context/output token budgets, and memory-aware idle eviction.
- **Direct Audio Pro & Local LLM:**
  - Single-owner `LlmEngineHolder` sharing one LiteRT-LM OpenCL GPU + CPU audio engine across subtitle translation, Direct Audio Pro, and benchmarks.
  - Zero-allocation adaptive RMS pause-snap windowing on `ExoPlayer:Playback` (`FastSilentAudioSink`).
  - Anti-loop / hallucination filtering, inline `SRC: | TR:` parsing, and softer `[SKIP]` prompting so quiet or music-backed dialogue is preserved.
  - Thread-safe `playerEngine.snapshot.value.isPlaying` thermal checks.
- **On-Device Diagnostics & Linux-First Verification:**
  - Zero-ADB thread/memory/FD breakdown (`RuntimeHealthTracker`), opt-in Subtitle QA comparison (`Original` vs `AI Audio → Text → Translate`), and `modelSkips` coverage tracking.
  - Shared `DebugReportValidator` with parity between in-app `Self-Audit` and `:cli validate-report`.
  - Automatic `cache=AUTO` reporting and optional fresh-cache prompt on launch.

## Project Structure

- `core/` — Pure-Kotlin business logic, parsers, validators, adaptive math, and JVM unit tests.
- `cli/` — Headless CLI for `self-test`, `sim` (zero-stall scenarios), `fuzz`, `validate-report`, and `diff-report`.
- `app/` — Android Jetpack Compose app (GeckoView, Media3, LiteRT-LM, whisper.cpp, ML Kit OCR, libtorrent4j, Cast).

## Build & Verify

```bash
# Run full Linux-first verification gate (guardrails, :core, :cli, file-size guard, Android tests, lint, DEX guard)
./scripts/verify.sh

# Validate a device debug report offline
./gradlew :cli:run --args="validate-report path/to/substream_debug_report.txt"
```

## Notes

- Targets `arm64-v8a` (API 26+, `compileSdk = 36`, `targetSdk = 36`).
- Debug APKs are built at `app/build/outputs/apk/debug/app-debug.apk`.
- On first launch after clearing caches, users are prompted whether to keep or clear runtime caches (settings, AI models, and offline downloads are never touched).
