# Music Player — Hybrid Kotlin + Rust Architecture

## 1. Architectural Principles

**Music Player** (`com.laughing.musicplayer`) uses a **Kotlin-first Android architecture backed by a targeted Rust performance core (`rust-core`)**:

1. **Android Owns the Platform & Playback Lifecycle**: Jetpack Compose (M3), Navigation Compose, Media3 / ExoPlayer (`playerA` / `playerB`), `MusicLibraryService`, Room (schema v6), Preferences DataStore, WorkManager, TDLib (`arm64-v8a`), NewPipeExtractor, MediaStore/SAF, Cast, and Glance Widgets remain 100% Kotlin.
2. **Rust Owns Hot-Path Compute & DSP**: Deterministic, allocation-sensitive audio DSP and batch library-intelligence kernels live in `rust-core/` (`libmusicplayer_core.so`, `arm64-v8a`), invoked over **Direct JNI + `DirectByteBuffer`** and compact little-endian binary wire buffers.
3. **Graceful Kotlin Runtime Fallback**: `RustCoreBridge` isolates all JNI loading and native handles. If `libmusicplayer_core.so` is absent (e.g., JVM unit/Robolectric tests, non-ARM64 emulators, or local builds without NDK), every offloaded module transparently executes its pure-Kotlin implementation with identical domain semantics.

---

## 2. System Boundary Diagram

```mermaid
flowchart LR
    subgraph KOTLIN["Kotlin / Android Runtime"]
        UI["Compose UI + MusicPlayerViewModel + Glance"]
        DPC["DualPlayerCrossfadeController (playerA / playerB)"]
        EQK["BiquadEqAudioProcessor (eqProcessorA / eqProcessorB)"]
        DUP["DuplicateDetector"]
        MIX["AiSmartMixEngine + YouTube Discovery"]
        BRIDGE["RustCoreBridge + RustBridgePayloads"]
    end

    subgraph JNI["Direct JNI + Zero/Minimal-Copy Boundary"]
        DBUF["DirectByteBuffer (PCM16 in-place)"]
        BIN["Compact Little-Endian ByteArray Wire"]
    end

    subgraph RUST["rust-core (libmusicplayer_core.so · arm64-v8a)"]
        JNI_RS["bridge/jni_bridge.rs (catch_unwind guard)"]
        EQ_RS["audio/eq.rs (Handle Registry + 10-band DF-I Biquad + Soft Clip)"]
        DUP_RS["library/ (Vietnamese NFD + SHA-256 + Duplicate Clustering)"]
        MIX_RS["smart_mix/scoring.rs (Affinity, Skip Penalty, Interleave Plan)"]
    end

    UI --> DPC
    DPC --> EQK
    EQK -- "DirectByteBuffer (when native loaded)" --> DBUF --> JNI_RS --> EQ_RS
    DUP -- "Binary request/response" --> BIN --> JNI_RS --> DUP_RS
    MIX -- "Local library plan" --> BIN --> JNI_RS --> MIX_RS
    EQK -. "Fallback" .-> EQK
    DUP -. "Fallback" .-> DUP
    MIX -. "Fallback" .-> MIX
```

---

## 3. Component Ownership Matrix

| Layer | Owner | Modules |
| :--- | :--- | :--- |
| **UI, Themes & Widgets** | Kotlin | `ui/screens/*`, `ui/components/*`, `ui/theme/*`, `widget/*` |
| **State & DI** | Kotlin | `MusicPlayerApplication.AppContainer`, `MusicPlayerViewModel` |
| **Playback Engine & Session** | Kotlin (Media3) | `DualPlayerCrossfadeController`, `MusicLibraryService`, `CastPlaybackCoordinator`, `VoicePlaybackResolver` |
| **Audio DSP Kernel** | **Rust (`audio/eq.rs`) + Kotlin Fallback** | `BiquadEqAudioProcessor` (independent A/B handles, PCM16 DirectByteBuffer) |
| **Library Duplicate & Hashing** | **Rust (`library/*`) + Kotlin Fallback** | `DuplicateDetector.findDuplicates`, `DuplicateDetector.computeSha256` |
| **Smart Mix Scoring & Planning** | **Rust (`smart_mix/scoring.rs`) + Kotlin Fallback** | `AiSmartMixEngine` (local ranking in Rust; YouTube online discovery remains in Kotlin) |
| **Networking, Sources & Storage** | Kotlin | `Telegram*` (TDLib), `YouTube*` (NewPipe + OkHttp), `OfflineMusicRepository`, `AudioTagEditor`, `LyricsEngine`, `CacheManager`, Room v6 |

---

## 4. Threading & Lifecycle Guarantees

- **Initialization (`AppContainer.onFirstFrameRendered`)**: `RustCoreBridge.ensureInitialized(activityLogger)` runs asynchronously on `Dispatchers.IO` after the first frame so cold start and splash rendering are never blocked.
- **Audio Thread (`BiquadEqAudioProcessor`)**:
  - `playerA` and `playerB` each own a separate `BiquadEqAudioProcessor` instance and therefore a distinct `nativeHandle` in Rust's `Mutex<HashMap<i64, Arc<Mutex<BiquadEqProcessorCore>>>>` registry.
  - Per-buffer `process_pcm16_le_in_place` allocates **zero heap memory** on the Rust side, operating directly on Media3's `DirectByteBuffer`.
  - Handles are released deterministically via `onReset()` and `DualPlayerCrossfadeController.release()` (`releaseNative()`).
- **Panic Safety (`jni_bridge.rs`)**: Every JNI export is wrapped in `std::panic::catch_unwind` and returns sentinel failure values (`false`, `-1`, `null`) rather than unwinding across FFI/aborting the ART process; Kotlin treats any sentinel failure by dropping seamlessly into the Kotlin fallback path.
