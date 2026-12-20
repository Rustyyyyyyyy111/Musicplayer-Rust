# Performance Audit — Music Player (`com.laughing.musicplayer`)

> **Honesty Notice**: No physical Android device, emulator, Macrobenchmark module, or JankStats runtime trace is available in this environment (and zero new dependencies were added per project instructions). All FPS, jank, startup ms, PSS RAM, CPU, and battery metrics are explicitly marked **Requires physical-device testing**.

---

## 1. Static & JVM-Level Checks

| Area | Verification / Fix | Status |
|---|---|---|
| **Artwork OOM Guard** (`AlbumArtworkManager.kt`) | Added `MAX_IMAGE_INPUT_BYTES = 20L * 1024 * 1024`, `readStreamBounded`, and magic-byte validation. | **Fixed and retested** |
| **Native EQ Handle Synchronization** (`BiquadEqAudioProcessor.kt`) | Replaced `@Volatile Long` with `AtomicLong(0L)` + `nativeHandleLock` double-checked creation & `getAndSet(0L)` release. | **Fixed and retested** (Kotlin fallback) / **Blocked by environment** (native `.so`) |
| **Compose List Keys** (`SettingsAndToolsScreens.kt`) | Added stable `key = { it.name }` and `contentType = { "download_filter_chip" }` on `DownloadsScreen` filter chip `LazyRow`. | **Fixed and retested** |
| **Main-Thread Blocking Scan** (`app/src/main/java/`) | Verified **0** occurrences of `GlobalScope`, `runBlocking(`, or `Thread.sleep(`. | **Verified successfully** |
| **DataStore Snapshot Bound** (`SettingsDataStore.kt`) | 2,000-track queue snapshot strictly capped at `MAX_SAVED_QUEUE_IDS = 200`; `parseLayoutConfigCached` avoids redundant JSON parses. | **Verified successfully** |
| **Artwork Blur LRU Cache** (`Theme.kt`) | Bounded `LruCache` (`MAX_CACHE_ENTRIES = 24`), low-RAM blur target (`80px` vs `128px`), and `trimMemory` eviction tiers verified thread-safe. | **Verified successfully** |
| **Cache Eviction & Part Cleanup** (`CacheManager`) | Eviction of temporary files without deleting permanent offline files + concurrent write safety verified in Robolectric tests. | **Verified successfully** |
| **Room v6 Query & Concurrency** (`TrackDao`) | 20 parallel IO coroutines upserting, querying, and toggling favorites completed cleanly without loss or lock errors. | **Verified successfully** |

---

## 2. Artifact Size & Build Snapshot

| Metric | Measured Value | Status |
|---|---|---|
| Debug APK (`app/build/outputs/apk/debug/app-debug.apk`) | **57 MB** (`isMinifyEnabled = false`, `arm64-v8a`) | **Verified successfully** |
| R8 Mapping Outputs (`app/build/outputs/mapping/release/`) | `seeds.txt` **6.5 MB**, `usage.txt` **7.2 MB**, `mapping.prt` **12 MB**, `configuration.txt` **90 KB** (via opt-in `-PverifyR8=true`) | **Fixed and retested** (shrink-time outputs) |
| Signed Release APK (`app-release.apk`) | Not built (missing keystore env vars) | **Blocked by environment** |
| Rust Native Library (`libmusicplayer_core.so`) | Not built (`cargo`/`ndk` absent) | **Blocked by environment** |

---

## 3. Metrics Requiring Physical Hardware (**Requires physical-device testing**)

| Metric | Target Device Class | Status |
|---|---|---|
| Cold & warm startup latency (ms) | 2–4 GB RAM `arm64-v8a` | **Requires physical-device testing** |
| Scroll FPS & frame jank (P95/P99) | Library, Queue, Now Playing, Liquid Glass blur | **Requires physical-device testing** |
| Compose recomposition counts (Layout Inspector) | Now Playing progress / lyrics / mini-player | **Requires physical-device testing** |
| PSS / Java / Native Heap RAM during crossfade | Active dual-ExoPlayer + Coil + TDLib | **Requires physical-device testing** |
| SQLite / Room query latency (large 10k+ track DB) | Mid/low-end eMMC/UFS storage | **Requires physical-device testing** |
| Background playback CPU & wake-lock battery drain | Screen-off, Bluetooth, Wi-Fi/Cellular handoff | **Requires physical-device testing** |
| Rust native speedup vs Kotlin fallback | SHA-256, Smart Mix, LRC parsing, EQ DSP | **Blocked by environment** |
