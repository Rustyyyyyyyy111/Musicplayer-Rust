# Music Player — Rust-First Hybrid Kotlin + Rust Architecture

## 1. Architectural Principles

**Music Player** (`com.laughing.musicplayer`) uses a **Kotlin + Rust hybrid architecture** preserving 100% of existing features while expanding Rust across the audio engine, DSP, lyrics, library query/filtering, duplicate detection, and Smart Mix:

1. **Android Owns Platform Integration & UI**: Jetpack Compose (M3), Navigation Compose, `MusicLibraryService` (`MediaLibraryService`), Room (schema v6), Preferences DataStore, WorkManager, TDLib (`arm64-v8a`), NewPipeExtractor, MediaStore/SAF, Cast, and Glance Widgets remain Kotlin.
2. **Coexisting Audio Engines (`PlaybackEngineMode`)**: Users can switch in *Cài đặt > Nhạc và phát lại > Động cơ phát nhạc* between **`EXOPLAYER`** (default until Rust engine is verified on device) and **`RUST_ENGINE`** (`RustAudioEngineController` + `RustMedia3PlayerAdapter`). Both engines feed the same `MediaLibrarySession` and preserve `DualPlayerCrossfadeController`'s `activePlayer: ExoPlayer` and `onActivePlayerChanged` contracts.
3. **Oboe-Compatible Native Output & Hybrid Codecs**: `rust-core/native/android_audio_out.c` targets **AAudio** (API 27+) via dynamic `dlopen("libaaudio.so")` with **OpenSL ES** fallback (`minSdk = 24`). Pure-Rust **Symphonia `0.5`** decodes `WAV`, `MP3`, `FLAC`, `OGG`, `Vorbis`, `AAC`, `ISOMP4`, and `PCM`; Android **`MediaCodecPcmBridge`** supplies PCM16 frames over `DirectByteBuffer` for Opus/WebM/HE-AAC/ALAC/APE or any stream Symphonia rejects.
4. **Graceful Kotlin Runtime Fallback**: `RustCoreBridge` isolates all JNI loading and native handles. If `libmusicplayer_core.so` is absent (JVM tests, non-ARM64 emulators, or builds without NDK), every call transparently routes to its Kotlin equivalent.

---

## 2. System Boundary Diagram

```mermaid
flowchart LR
    subgraph KOTLIN["Kotlin / Android Runtime"]
        UI["Compose UI (Offloaded StateFlows + contentType) + Glance"]
        DPC["DualPlayerCrossfadeController (EXOPLAYER default | RUST_ENGINE toggle)"]
        RMA["RustMedia3PlayerAdapter (SimpleBasePlayer) + RustStreamFeeder"]
        MC["MediaCodecPcmBridge (Opus/WebM/HE-AAC fallback)"]
        EQK["BiquadEqAudioProcessor (eqProcessorA / eqProcessorB)"]
        COREK["DuplicateDetector / AiSmartMixEngine / LyricsEngine / ReplayGainExtractor"]
        BRIDGE["RustCoreBridge + RustBridgePayloads"]
    end

    subgraph JNI["Direct JNI + Zero/Minimal-Copy Boundary"]
        DBUF["DirectByteBuffer (PCM16 in-place & MediaCodec push)"]
        BIN["Compact Little-Endian ByteArray Wire"]
    end

    subgraph RUST["rust-core (libmusicplayer_core.so · arm64-v8a)"]
        JNI_RS["bridge/jni_bridge.rs (catch_unwind guard)"]
        ENG_RS["audio/engine.rs + deck/mixer/crossfade/gapless/resampler/limiter"]
        DEC_RS["audio/codecs/symphonia_decoder.rs + dsp/replay_gain.rs + eq.rs"]
        OUT_C["native/android_audio_out.c (AAudio + OpenSL ES)"]
        LIB_RS["library/ (NFD, SHA-256, duplicate, query, metadata) + lyrics/ + smart_mix/"]
    end

    UI --> DPC
    DPC --> EQK
    DPC --> RMA --> BRIDGE
    RMA --> MC --> DBUF
    EQK --> DBUF
    COREK --> BIN
    DBUF --> JNI_RS
    BIN --> JNI_RS
    JNI_RS --> ENG_RS --> DEC_RS
    ENG_RS --> OUT_C
    JNI_RS --> LIB_RS
    EQK -. "Fallback" .-> EQK
    COREK -. "Fallback" .-> COREK
```

---

## 3. Component Ownership Matrix

| Layer | Owner | Modules |
| :--- | :--- | :--- |
| **UI, Themes & Startup** | Kotlin + Baseline Profile | `ui/screens/*`, `ui/components/*`, `ui/theme/*`, `widget/*`, `baseline-prof.txt`, `androidx.profileinstaller:1.4.1` |
| **State & Offloaded Filtering** | Kotlin (`Dispatchers.Default`) | `MusicPlayerApplication.AppContainer`, `MusicPlayerViewModel` (`librarySourceTracks`, `libraryLocalFilteredTracks`, drill-down & `currentResolvedTrack` StateFlows) |
| **Playback Coordination** | Kotlin (Media3) | `DualPlayerCrossfadeController`, `RustMedia3PlayerAdapter`, `RustStreamFeeder`, `MusicLibraryService`, `CastPlaybackCoordinator`, `VoicePlaybackResolver` |
| **Native Audio Engine & Output** | **Rust + C11 (`android_audio_out.c`)** | `rust-core/src/audio/*` (Symphonia `0.5`, ring buffer, resampler, gapless, crossfade, mixer, limiter, EQ, ReplayGain) + AAudio/OpenSL ES |
| **Codec Fallback** | Kotlin (`MediaCodec`) | `MediaCodecPcmBridge` (feeds PCM16 via `DirectByteBuffer` when `STATE_NEEDS_EXTERNAL_CODEC` or container requires it) |
| **Library, Lyrics & Intelligence** | **Rust + Kotlin Fallback** | `DuplicateDetector`, `AiSmartMixEngine`, `LyricsEngine.parseLrc`, `ReplayGainExtractor.analyzeFile`, `MusicPlayerViewModel.queryTracksWithRustFallback` |
| **Networking, Sources & Storage** | Kotlin | `Telegram*` (TDLib), `YouTube*` (NewPipe + OkHttp), `OfflineMusicRepository`, `AudioTagEditor`, `CacheManager`, Room v6 |

---

## 4. Threading, Compose Performance & Safety Guarantees

- **Initialization**: `RustCoreBridge.ensureInitialized(activityLogger)` runs asynchronously on `Dispatchers.IO` after the first frame so cold start is never blocked.
- **Compose Optimizations**: `@Immutable` domain models, `LazyColumn` `key` + `contentType` hints across `LibraryScreen`, `NowPlayingSheet`, `SearchScreen`, and `ListenNowScreen`, offloaded `Dispatchers.Default` filtering in `MusicPlayerViewModel`, `decodeSizePx = 160` artwork decoding in `TrackRowItem`, and startup/hot-path rules in `app/src/main/baseline-prof.txt`.
- **Audio & Panic Safety**: Every JNI export in `jni_bridge.rs` wraps execution in `std::panic::catch_unwind` and returns sentinel failure values so Rust never unwinds across FFI or crashes the ART process.

