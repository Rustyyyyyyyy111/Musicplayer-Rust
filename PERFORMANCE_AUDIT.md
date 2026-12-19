# Performance Audit — Music Player (`com.laughing.musicplayer`)

> **Honesty Notice**: No physical Android device or emulator is attached in this build environment. All runtime FPS, frame-time jank, cold-start milliseconds, PSS/native heap RAM, CPU utilization, and battery drain numbers are explicitly marked **NOT VERIFIED ON PHYSICAL DEVICE**.

---

## 1. Static & JVM-Level Optimizations Verified in This Audit

| Area | Change / Existing Mechanism | Expected Benefit | Verification Status |
|---|---|---|---|
| **Memory / OOM Prevention** (`AlbumArtworkManager.kt`) | Added `MAX_IMAGE_INPUT_BYTES = 20L * 1024 * 1024` + `readStreamBounded` for HTTP downloads and content/local URIs; added `hasSupportedImageMagicBytes`. | Prevents unbounded heap allocation from oversized/corrupt artwork streams before bitmap decoding. | **Verified via JVM/Robolectric** (`ConcurrencyAndEdgeCasesAuditTest`, `AlbumArtworkManagerTest`). |
| **Native DSP Handle Safety** (`BiquadEqAudioProcessor.kt`) | Replaced `@Volatile Long` with `AtomicLong` + `nativeHandleLock` double-checked creation and `getAndSet(0L)` release. | Eliminates potential native handle leak or double-free race during concurrent EQ reconfigure/release. | **Verified fallback path on JVM**; native `.so` path **Category D/E**. |
| **Compose List Stability** (`SettingsAndToolsScreens.kt`) | Added stable `key = { it.name }` and `contentType = { "download_filter_chip" }` to `DownloadsScreen` filter chip `LazyRow`. | Enables slot reuse and avoids unnecessary recompositions when switching download filters. | **Verified via compilation & static review**. |
| **DataStore Queue Snapshot Cap** (`SettingsDataStore.kt`) | Existing cap `MAX_SAVED_QUEUE_IDS = 200` and `MAX_SEARCH_HISTORY = 20`, plus cached JSON parsing (`parseLayoutConfigCached`). | Prevents unbounded DataStore payload growth and redundant JSON parsing on preference emissions. | **Verified via JVM/Robolectric** (2,000-track queue strictly capped at 200). |
| **Artwork Effects LRU Cache** (`Theme.kt`) | Bounded `LruCache` (`MAX_CACHE_ENTRIES = 24`), low-RAM blur target (`80px` vs `128px`), and `trimMemory` eviction tiers. | Keeps blurred background artwork bounded on 2–4 GB RAM devices. | **Thread safety verified via JVM** (`ConcurrencyAndEdgeCasesAuditTest`). |
| **Native Resource Cleanup** (`AudioFormatDetector.kt`, `AlbumArtworkManager.kt`, `AudioTagEditor.kt`) | Confirmed `MediaMetadataRetriever` and `MediaExtractor` are released on all paths. | Prevents native fd/memory leaks during library scanning and tag/artwork inspection. | **Static code verification**. |

---

## 2. Build & Artifact Size Snapshot

| Metric | Measured Value | Notes |
|---|---|---|
| Debug APK (`app-debug.apk`) | **57 MB** | Built with `:app:assembleDebug` (`isMinifyEnabled = false`, `arm64-v8a` filter, includes TDLib + NewPipeExtractor + Media3). |
| Release APK (`app-release.apk`) | **Not produced** | `:app:assembleRelease` timed out at 6-min HTTP limit during `compileReleaseArtProfile`; no release keystore env vars configured. |
| Rust Native Core (`libmusicplayer_core.so`) | **Not built here** | `rustc`, `cargo`, `cargo-ndk`, and Android NDK absent in container; Kotlin fallback active. |

---

## 3. Metrics Requiring Physical Device Profiling (**NOT VERIFIED**)

| Metric | Target Device Class | Status |
|---|---|---|
| Cold & warm startup time (ms) | 2–4 GB RAM `arm64-v8a` | **NOT VERIFIED ON PHYSICAL DEVICE** |
| Scroll FPS / frame jank (P95/P99) | Library, Queue, Now Playing, Glass Blur | **NOT VERIFIED ON PHYSICAL DEVICE** |
| PSS / Java / Native Heap RAM during crossfade | Active dual-ExoPlayer + Coil + TDLib | **NOT VERIFIED ON PHYSICAL DEVICE** |
| CPU usage & wake-lock battery drain | Background playback, screen off | **NOT VERIFIED ON PHYSICAL DEVICE** |
| Rust native (`libmusicplayer_core.so`) speedup | SHA-256, Smart Mix, LRC parsing, EQ DSP | **NOT VERIFIED (Toolchain absent)** |
| R8 shrunk APK size & startup impact | `isMinifyEnabled = true` on `arm64-v8a` | **NOT VERIFIED (`isMinifyEnabled = false`)** |

---

## 4. Recommended Follow-Up Checks (Out of Scope for Safe Cleanup)

- **Compose / Lint warning triage**: 85 `UnusedResources` and 44 `UseKtx` warnings are candidates for a future low-risk cleanup pass.
- **Large coordinator modularization**: `DualPlayerCrossfadeController.kt` (2,683 lines) and `MusicPlayerViewModel.kt` (2,381 lines) could be split incrementally with test coverage once device profiling identifies hot paths.
- **R8 activation test branch**: Enable `isMinifyEnabled = true` on a dedicated test branch and smoke-test TDLib login/streaming, NewPipeExtractor YouTube playback, Glance widgets, WorkManager downloads, and Rust JNI loading on a physical `arm64-v8a` device before shipping minified builds.
