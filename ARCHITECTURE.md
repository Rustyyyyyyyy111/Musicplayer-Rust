# Music Player — Media3 + Lean Rust Utility Architecture

## 1. Architectural Principles

**Music Player** (`com.laughing.musicplayer`) uses **Media3 / ExoPlayer as the sole playback engine** paired with a **lean Rust utility core** (`arm64-v8a`) for CPU- and allocation-sensitive library tasks and optional EQ DSP:

1. **Android & Media3 Own Playback, Platform Integration & UI**: Jetpack Compose (M3), Navigation Compose, `DualPlayerCrossfadeController` (`playerA` / lazy `playerB` dual-player crossfade), `MusicLibraryService` (`MediaLibraryService`), Room (schema v6), Preferences DataStore, WorkManager, TDLib (`arm64-v8a`), NewPipeExtractor, MediaStore/SAF, Cast, and Glance Widgets remain Kotlin.
2. **Lean Rust Core (`rust-core` v0.2.0)**: Keeps only `jni`, `sha2`, and `unicode-normalization` — handling SHA-256 hashing, duplicate detection, Smart Mix scoring, Vietnamese track query filtering, LRC parsing/romanization, audio header ReplayGain/BPM parsing, and optional in-place biquad EQ DSP.
3. **Graceful Kotlin Runtime Fallback**: `RustCoreBridge` isolates all JNI loading and native handles. If `libmusicplayer_core.so` is absent (JVM tests, non-ARM64 emulators, or builds without NDK), every call routes transparently to its Kotlin equivalent.
4. **No Schema Breaking Changes**: Room schema remains strictly **v6**; new features (compact queue IDs, `AppLayoutConfig`) persist in `SettingsDataStore`, and album artwork edits default to app cover cache with optional explicit-confirmation tag embedding.

---

## 2. System Boundary Diagram

```mermaid
flowchart LR
    subgraph KOTLIN["Kotlin / Android Runtime"]
        UI["Compose UI (Offloaded StateFlows, LayoutConfig, Immersive Player, Advanced Queue, Artwork Manager)"]
        DPC["DualPlayerCrossfadeController (Media3 ExoPlayer Sole Engine)"]
        EQK["BiquadEqAudioProcessor (eqProcessorA / eqProcessorB)"]
        COREK["DuplicateDetector / AiSmartMixEngine / LyricsEngine / ReplayGainExtractor"]
        BRIDGE["RustCoreBridge + RustBridgePayloads"]
    end

    subgraph JNI["Direct JNI + Zero/Minimal-Copy Boundary"]
        DBUF["DirectByteBuffer (PCM16 in-place)"]
        BIN["Compact Little-Endian ByteArray Wire"]
    end

    subgraph RUST["rust-core (libmusicplayer_core.so · arm64-v8a · lean)"]
        JNI_RS["bridge/jni_bridge.rs (catch_unwind guard)"]
        EQ_RS["eq.rs (optional 10-band biquad EQ DSP)"]
        LIB_RS["library/ (NFD, SHA-256, duplicate, query, metadata) + lyrics/ + smart_mix/"]
    end

    UI --> DPC
    DPC --> EQK
    EQK --> DBUF
    COREK --> BIN
    DBUF --> JNI_RS
    BIN --> JNI_RS
    JNI_RS --> EQ_RS
    JNI_RS --> LIB_RS
    EQK -. "Fallback" .-> EQK
    COREK -. "Fallback" .-> COREK
```

---

## 3. Component Ownership Matrix

| Layer | Owner | Modules |
| :--- | :--- | :--- |
| **UI, Themes & Startup** | Kotlin + Baseline Profile | `ui/screens/*`, `ui/components/*` (`AdvancedQueueSheet`, `ImmersivePlayerOverlay`, `AlbumArtworkManagerSheet`), `LayoutCustomizationScreen`, `ArtworkEffectsCache`, `baseline-prof.txt` |
| **State & Offloaded Filtering** | Kotlin (`Dispatchers.Default`) | `MusicPlayerApplication.AppContainer` (`by lazy` dependencies), `MusicPlayerViewModel` (`layoutConfig`, `queueUndoBanner`, artwork states, offloaded filtering) |
| **Playback Coordination** | Kotlin (Media3 **Sole Engine**) | `DualPlayerCrossfadeController` (with crossfade-safe queue mutations & debounced DataStore queue persistence), `MusicLibraryService`, `CastPlaybackCoordinator`, `VoicePlaybackResolver` |
| **Lean Native Utility Core** | **Rust** | `rust-core/src/` (SHA-256, duplicate clustering, Vietnamese NFD query, Smart Mix scoring, LRC parsing, header ReplayGain/BPM, optional biquad EQ DSP) |
| **Networking, Sources & Storage** | Kotlin | `Telegram*` (TDLib), `YouTube*` (NewPipe + OkHttp), `OfflineMusicRepository`, `AudioTagEditor`, `AlbumArtworkManager` (MusicBrainz + CAA + `SafeArtworkEmbedder`), `CacheManager`, Room v6 |

---

## 4. Threading, Compose Performance & Safety Guarantees

- **Initialization**: Heavy singletons in `AppContainer` use `by lazy`; `RustCoreBridge.ensureInitialized(activityLogger)` runs asynchronously on `Dispatchers.IO` after the first frame.
- **Compose Optimizations**: `@Immutable` domain models (`AppLayoutConfig`, etc.), stable `LazyColumn` keys + `contentType` hints, signature-gated `duplicateGroups`, narrowed `RootPlaybackUiSlice` in `MainActivity`, in-place `BiquadEqAudioProcessor` coefficients, `ArtworkEffectsCache.trimMemory` & `invalidate`, and `baseline-prof.txt`.
- **Verification Note**: Native `arm64-v8a` Rust compilation is verified in GitHub Actions only (no `rustc`/`cargo`/NDK in this container). Startup time, scroll smoothness, RAM, and battery metrics are **NOT VERIFIED ON PHYSICAL DEVICE**.
- **Panic Safety**: Every JNI export wraps execution in `std::panic::catch_unwind` so Rust never unwinds across FFI or crashes the ART process.

