# Rust Migration Audit — Complete Codebase & Subsystem Inventory

**Target Project**: Music Player (`com.laughing.musicplayer`)  
**Scope**: Rust-First Audio Engine + Expanded Processing Core + Android/Compose Performance + Split CI/CD  
**Status**: Phase 0 Audit Complete (Grounded in full repository source inspection)

---

## 1. Existing Hybrid Baseline Summary

Before starting the Rust-First Audio Engine migration, the repository already contains an operational Kotlin + Rust (`arm64-v8a`) foundation:
- **Gradle & ABI**: `BuildRustCoreArm64Task` in `app/build.gradle.kts` compiles `rust-core/Cargo.toml` for `aarch64-linux-android` via `cargo-ndk` (min platform 24) into `app/build/generated/rustJniLibs/arm64-v8a/libmusicplayer_core.so`, with graceful Kotlin fallback when Rust/NDK is absent and strict enforcement under `-PrequireRustNative=true`.
- **JNI Bridge (`RustCoreBridge` + `jni_bridge.rs`)**: `BRIDGE_VERSION = 1`, `catch_unwind` panic guards, `DirectByteBuffer` for 10-band DF-I Biquad EQ (`BiquadEqAudioProcessor` ↔ `rust-core/src/audio/eq.rs`), SHA-256 (`library/hash.rs`), Duplicate Detector (`library/duplicate.rs`), and AI Smart Mix Planner (`smart_mix/scoring.rs`).
- **Existing Playback Stack (`DualPlayerCrossfadeController` + `MusicLibraryService`)**: 2,457-line dual `ExoPlayer` controller managing `playerA`/`playerB`, `BiquadEqAudioProcessor` A/B, queue/shuffle/repeat, equal-power crossfade (`0s`, `2s`, `4s`, `6s`), sleep timer + fade-out, Telegram `tg://` (`TelegramAudioDataSource`), YouTube HTTP (`OkHttpDataSource` + proxy/cookies), local MediaStore/SAF, Chromecast (`CastPlaybackCoordinator`), Android Auto / lockscreen lyrics (`MusicLibraryService` + `LyricsForwardingPlayer`), Voice search (`VoicePlaybackResolver`), and Glance widgets (`WidgetStateManager`).

---

## 2. File-by-File Module Classification Matrix

### Class A — Keep in Kotlin (Android Framework, UI, Network, Storage, Platform Lifecycle)
| File / Package | Current Responsibility | Keep-in-Kotlin Rationale |
| :--- | :--- | :--- |
| `MainActivity.kt`, `ui/*`, `widget/*` | Jetpack Compose M3 UI, themes (Light / Dark OLED / Liquid Glass), Navigation, Glance widgets | Direct Android UI toolkit & AppWidget framework. Optimized for Compose stability and frame pacing (Phase 6). |
| `MusicPlayerApplication.kt` | Manual `AppContainer` DI, startup warm-up, widget snapshot publisher | Android `Application` lifecycle & container root. |
| `MusicLibraryService.kt`, `CarConnectionSafeContext.kt` | Media3 `MediaLibraryService`, lock-screen synced `.lrc`, Android Auto browse tree | Requires Android `MediaLibraryService` & `MediaSession`. Will wrap active backend (`ExoPlayer` or `RustPlayerAdapter`) via `Player` contract. |
| `CastPlaybackCoordinator.kt`, `PlaybackPowerLockHelper.kt`, `VoicePlaybackResolver.kt` | Cast `MediaRouter`, WakeLock/WifiLock, Google Assistant voice intent resolution | Direct Android MediaRouter / PowerManager / Intent APIs. |
| `data/local/*` (`MusicPlayerDatabase` v6, `Daos.kt`, `Entities.kt`, `SettingsDataStore.kt`, `ListeningBehaviorStore.kt`) | Room schema v6 + DataStore preferences + listening telemetry | Must preserve schema v6 untouched; Android SQLite/Room + Proto/Preferences DataStore. |
| `data/telegram/*` | TDLib (`tdlib-android:1.8.56`, `libtdjni.so` `arm64-v8a`), 3 account slots, chat/topic scanner, `TelegramAudioDataSource` | TDLib is already native C++ via JNI with Android-managed auth/flood-wait. Kotlin exposes bounded progressive reader to Rust engine. |
| `data/youtube/*` | NewPipeExtractor `v0.27.0`, cookie WebView login, proxy-aware `OkHttpClient`, `YouTubeDownloadManager` | Java/Android extractor + cookie store + OkHttp TLS/Proxy stack. Feeds resolved stream URLs & byte chunks to Rust engine. |
| `data/storage/*` (`OfflineMusicRepository`, `UnifiedStorageManager`, `CacheManager`, `AudioTagEditor`, `TrackMetadataInspector`) | MediaStore/SAF scanning, scoped storage, LRU cache eviction, SAF tag editing | Direct Android `ContentResolver`, `MediaStore`, `DocumentFile`, `IntentSender` write permission APIs. |
| `integrations/NetworkMonitor.kt`, `NetworkProxyManager.kt`, `PlaylistAndSmartMixManager.kt` | `ConnectivityManager` callbacks, OkHttp proxy config, Room playlist CRUD & M3U I/O | Android network callbacks & Room persistence. |

### Class B — Migrate / Expand in Rust Core (`rust-core/`)
| Target Module | Rust Crate Location | Specific Responsibilities & Expected Gains |
| :--- | :--- | :--- |
| **Rust-First Audio Engine & Oboe Output** | `rust-core/src/audio/` (`engine.rs`, `session.rs`, `deck.rs`, `mixer.rs`, `crossfade.rs`, `gapless.rs`, `resampler.rs`, `volume.rs`, `limiter.rs`, `buffering.rs`, `source.rs`, `decoder.rs`, `output.rs`, `format.rs`) | Real-time lock-free audio thread via Oboe (`AAudio` on API 27+, `OpenSL ES` fallback for API 24–26), dual-deck state machine (`Deck A` / `Deck B`), equal-power `cos`/`sin` crossfade, sample-accurate gapless transition, SPSC lock-free ring buffers, linear/polyphase resampler, gain ramp + soft-clip limiter. |
| **Pure-Rust Decoder (Symphonia) + Hybrid MediaCodec Bridge** | `rust-core/src/audio/codecs/symphonia_decoder.rs` + `MediaCodecPcmBridge` (Kotlin) | Pure-Rust Symphonia decodes MP3, FLAC, WAV, OGG Vorbis, baseline AAC/M4A directly in Rust without JVM heap allocations. Unsupported/proprietary variants (Opus, HE-AAC/xHE-AAC, ALAC, APE, edge containers) stream PCM16 frames via Android `MediaCodec` + `MediaExtractor` over `DirectByteBuffer` into the Rust deck's SPSC ring buffer. |
| **10-Band Biquad EQ + ReplayGain DSP** | `rust-core/src/audio/eq.rs`, `dsp/replay_gain.rs` | Reused inside **both** the Rust Audio Engine (`Deck A`/`Deck B`) and ExoPlayer's `BiquadEqAudioProcessor` so EQ/ReplayGain sound identical under both engines. |
| **Native Engine Handle & Session JNI** | `rust-core/src/bridge/handles.rs`, `bridge/jni_bridge.rs` | Exposes handle-based session lifecycle (`create_engine`, `load_deck`, `feed_encoded_chunk`, `feed_pcm_direct`, `set_crossfade`, `set_eq`, `seek`, `poll_state_packed`, `release_engine`) with `catch_unwind` safety. |
| **LRC Parser & Sync Indexer** | `rust-core/src/lyrics/` | Single-pass zero-regex timestamp parser `[mm:ss.xx]`/`[mm:ss.xxx]`, multi-tag splitting, Hangul/Kana romanization, binary-searchable sorted index. Eliminates regex & `List<MatchResult>` allocations per `.lrc` load. |
| **Library Batch Search, Filter, Sort & Grouping** | `rust-core/src/library/query.rs` | Batched Vietnamese diacritic-insensitive search, source/genre filtering, sorting, and Artist/Album grouping over compact binary payload (`DirectByteBuffer`/wire `ByteArray`), eliminating main-thread Compose filtering stutter on large libraries (2,500–10,000+ tracks). |
| **Audio Header Tag / BPM / ReplayGain Analyzer** | `rust-core/src/library/metadata.rs` | Rust parser for FLAC `VORBIS_COMMENT`, ID3v2 `TBPM`/`TXXX` (`REPLAYGAIN_*`), Ogg `OpusTags`/`vorbis` `R128_TRACK_GAIN`, and title BPM hints; replaces Kotlin multi-allocation `RandomAccessFile` byte slicing in `ReplayGainExtractor.analyzeBytes`. |
| **Duplicate Detector & Smart Mix Scorer (Existing)** | `rust-core/src/library/duplicate.rs`, `hash.rs`, `smart_mix/scoring.rs` | Preserve existing verified wire contracts (`BRIDGE_VERSION` compatible or cleanly bumped alongside Kotlin codec). |

### Class C — Hybrid Adapters & Fallback Boundaries (Kotlin ↔ Rust)
| Component | Design Contract | Fallback Behavior |
| :--- | :--- | :--- |
| `PlaybackEngineBackend` interface + `ExoPlayerBackend` + `RustEngineBackend` | Unified playback contract consumed by `DualPlayerCrossfadeController` / playback orchestrator. | Settings toggle (`PlaybackEnginePreference`: `EXOPLAYER` default vs `RUST_ENGINE`). Automatic fallback to `ExoPlayer` if `libmusicplayer_core.so` fails to load or user toggles off. |
| `RustPlayerAdapter` (`Player` implementation for Media3) | Projects `RustEngineBackend` state/metadata/commands as a Media3 `Player` for `MusicLibraryService`. | Seamless switching via `onActivePlayerChanged` when toggling engine or crossfading. |
| `RustStreamingSourceBridge` | Pull-based chunk fetcher connecting Local FD/URI, `TelegramAudioDataSource`, and YouTube `OkHttp` range streams to Rust bounded ring buffers. | If stream probe/decode hits unsupported codec or mid-stream failure, notifies `MediaCodecPcmBridge` or falls back cleanly with PlaybackDiagnostics logging. |

### Class D — Forbidden to Break or Bypass
- Application ID: `com.laughing.musicplayer`
- Room database schema v6 (`MusicPlayerDatabase.kt`) & migrations
- `signingConfigs` (`release` and `debugConfig`) in `app/build.gradle.kts`
- TDLib (`arm64-v8a`), NewPipeExtractor audio-only extraction, Android Auto (`CarConnectionSafeContext`), Chromecast, and Glance widgets
- Per-feature Kotlin fallback behavior when `.so` is unavailable (JVM unit tests, Robolectric, non-ARM64 environments)

---

## 3. High-Impact Bottlenecks & Risks Identified

1. **`DualPlayerCrossfadeController` Coupling (2,457 lines)**: Playback UI state, queue management, ExoPlayer lifecycle, crossfade coroutine math, sleep timer, and failure recovery all live in one class. Extracting a clean `PlaybackEngineBackend` abstraction isolates ExoPlayer vs Rust Engine while keeping queue/sleep-timer/history/diagnostics 100% intact.
2. **UI Composition-Thread Work (`LibraryScreen.kt`)**: `sourceTracks` and `localFilteredTracks` run `VietnameseTextNormalizer.matches(...)` synchronously inside `@Composable` memory blocks, risking frame drops on libraries > 1,000 tracks. Moving library filtering/grouping to a background `StateFlow` backed by Rust batch query (+ Kotlin fallback) removes composition-thread work entirely.
3. **Real-Time Audio Thread Safety**: Rust's audio output callback (`onAudioReady` from Oboe AAudio/OpenSL ES) MUST NEVER lock mutexes that block on disk/network I/O, allocate heap memory, or call JNI. Wait-free SPSC ring buffers (`lockfree`/atomic head-tail) + lock-free atomic snapshot/parameter swaps guarantee glitch-free playback.
4. **In-Container Toolchain Absence**: Neither `rustc` nor Android NDK is installed in the AI Studio Linux container. All Rust audio/DSP modules must be strictly checked for lifetime/ownership soundness and verified via both Linux CI `cargo test --lib` / `cargo clippy` and `cargo ndk` APK builds, while all Kotlin interfaces, adapters, wire codecs, MediaCodec bridge, and UI optimizations are verified locally via `./gradlew :app:testDebugUnitTest` and `compile_applet`.
