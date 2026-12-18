# Rust Audio Engine Architecture (`musicplayer_core`)

**Document Status**: Phase 0 Architecture Specification  
**Primary Audio Output Backend**: **Oboe** (`AAudio` on API 27+ / `OpenSL ES` fallback on API 24–26)  
**Decoder Strategy**: **Pure-Rust Symphonia** + **Android `MediaCodec` PCM DirectByteBuffer Fallback**  
**Rollout Mode**: **Side-by-side Settings Toggle** (Default: `ExoPlayer` until Rust Engine passes full compatibility suite)

---

## 1. High-Level Audio Engine Topology

```mermaid
flowchart TB
    subgraph KOTLIN["Kotlin / Android Platform Layer"]
        VM["MusicPlayerViewModel / PlaybackController"]
        SET["SettingsDataStore (PlaybackEngineMode: EXOPLAYER | RUST_ENGINE)"]
        SRC["Streaming Source Adapters\n• Local File / SAF ContentResolver\n• Telegram tdlib (tg://)\n• YouTube OkHttp Range Proxy"]
        MC["MediaCodecPcmBridge\n(Opus / HE-AAC / ALAC / APE fallback)"]
        MPL["RustMedia3PlayerAdapter\n(Media3 Player bridge for MusicLibraryService)"]
    end

    subgraph JNI["JNI + DirectByteBuffer Boundary (RustCoreBridge)"]
        CMD["Lock-free Engine Commands\n(Load, Play, Pause, Seek, Crossfade, EQ, ReplayGain)"]
        PCM_IN["DirectByteBuffer Encoded Chunks / Fallback PCM16"]
        STATE_OUT["Packed Telemetry Atomic Snapshot\n(position_ms, duration_ms, buffered_ms, state, underruns)"]
    end

    subgraph RUST["rust-core/src/audio/ (libmusicplayer_core.so)"]
        ENG["RustAudioEngine & PlaybackSession"]
        DECK_A["Deck A\n• Source Stream Reader\n• Symphonia Decoder / Fallback PCM Queue\n• Resampler (Hermite/Linear)\n• 10-Band Biquad EQ + ReplayGain"]
        DECK_B["Deck B\n• Pre-buffered Standby Deck\n• Same DSP & Resample Pipeline"]
        XF["Crossfade & Gapless Mixer\n• Equal-Power cos/sin curve (0/2/4/6s)\n• Sample-accurate gapless stitch"]
        LIM["Master Volume + Soft-Clip Limiter"]
        RING["Lock-Free SPSC Output Ring Buffer"]
        OBOE["Oboe Output Driver (C++ NDK Shim)\n• API 27+: AAudio Low-Latency\n• API 24-26: OpenSL ES Fallback"]
    end

    VM --> SET
    SET -- "EXOPLAYER (default)" --> EXO["DualPlayerCrossfadeController (ExoPlayer A/B)"]
    SET -- "RUST_ENGINE" --> ENG
    ENG --> MPL
    SRC --> PCM_IN
    MC --> PCM_IN
    CMD --> ENG
    PCM_IN --> DECK_A
    PCM_IN --> DECK_B
    DECK_A --> XF
    DECK_B --> XF
    XF --> LIM --> RING --> OBOE
    ENG --> STATE_OUT --> VM
```

---

## 2. Threading & Real-Time Audio Safety Contract

| Thread | Allowed Operations | Strictly Forbidden Operations |
| :--- | :--- | :--- |
| **Oboe Audio Callback Thread (`onAudioReady`)** | Read lock-free SPSC ring buffer (`f32`/`i16` stereo frames), update atomic sample counter, apply atomic master gain & branchless soft-clipper, zero-fill on underrun. | Heap allocation (`Vec::push`, `Box::new`), `Mutex::lock`, file/network I/O, JNI calls, logging, panicking. |
| **Rust Engine Mixer / Render Thread** | Pull decoded frames from Active Deck (and Standby Deck during crossfade/gapless pre-roll), run sample-rate conversion (`Resampler`), apply Deck EQ (`BiquadEqProcessorCore`) + ReplayGain, compute equal-power crossfade `cos`/`sin`, push mixed frames to Oboe SPSC ring buffer. | Blocking on network calls inside mixer loop (reads non-blocking from per-deck decode ring; inserts silence or signals buffering state if empty). |
| **Per-Deck Decode Worker Thread(s)** | Run `symphonia` demuxer/decoder or consume `MediaCodecPcmBridge` PCM chunks into Deck SPSC decode ring buffer; seek & refill packets. | Calling UI/Main thread directly. |
| **Kotlin I/O Feeder Coroutines (`Dispatchers.IO`)** | Stream bounded encrypted/proxied bytes from Local `File`/SAF `InputStream`, Telegram `tg://` progressive file reader, or YouTube HTTP Range requests into Rust bounded encoded byte queue (`feed_encoded_chunk`). | Holding locks across UI main thread. |

---

## 3. Native Oboe Output Design (`aarch64-linux-android`)

- **Why a Thin C++ Oboe Shim + Rust `extern "C"` Callback**:
  - Oboe is Google's official C++ Android audio output library supporting `AAudio` (Android 8.1+ / API 27+) and automatic `OpenSL ES` fallback (`minSdk = 24`) plus automatic device-disconnect / Bluetooth A2DP / wired headset rerouting (`onErrorAfterClose` stream restart).
  - **Build Container Compatibility**: When `rustc`/`cargo`/Android NDK are absent (like in this container), `BuildRustCoreArm64Task` skips native compilation cleanly unless `-PrequireRustNative=true`. Keeping the Oboe C++ shim either vendored/fetched via CMake/build.rs inside `rust-core` (guarded by `#[cfg(target_os = "android")]`) ensures **host `cargo test`** runs on standard Linux CI (`x86_64-unknown-linux-gnu`) against a `MockAudioSink` without needing Android NDK!
  - Let's verify how `rust-core/build.rs` handles Android vs Host:
    - On `CARGO_CFG_TARGET_OS == "android"`: compiles minimal C++ `oboe_shim.cpp` linking `-laaudio -lOpenSLES -llog` (either wrapping Oboe or direct AAudio dynamic `dlopen("libaaudio.so")` + OpenSL ES `<SLES/OpenSLES_Android.h>` fallback so there is zero external network download failure during offline `cargo-ndk` builds!).
    - Wait — **important architectural check**: Linking Oboe via `com.google.oboe:oboe` Prefab OR a zero-external-fetch NDK-native `AAudio` (dynamic `dlopen` on API 27+) + `OpenSL ES` (NDK built-in `<SLES/OpenSLES_Android.h>` on API 24–26) C++ shim in `rust-core/native/oboe_shim.cpp`:
      - Using `com.google.oboe:oboe` C++ static/shared library via Gradle Prefab requires Gradle `externalNativeBuild` (CMake), which fails if NDK isn't installed in a container! Alternatively, bundling Oboe's Apache-2.0 compatible C++ AAudio/OpenSLES dual-backend driver shim directly in `rust-core/native/` (linking NDK's built-in `libOpenSLES` + `dlopen("libaaudio.so")` for `AAudioStreamBuilder` on API 27+ + `AudioDeviceCallback` notification from Kotlin) compiles 100% self-contained inside `cargo ndk build --release` with **zero CMake/network fetches**, **zero container build risk**, and **100% real hardware AAudio + OpenSL ES execution on Android**!
      - Let's check if we should also support Oboe Prefab if configured, or keep the self-contained Oboe-compatible AAudio/OpenSLES C++ output backend in `rust-core/native/android_audio_out.cpp`: self-contained C++ compiled by `cc` crate in `rust-core/build.rs` only on `target_os = "android"` works out-of-the-box with `BuildRustCoreArm64Task` (`cargo ndk -t arm64-v8a -p 24 ...`) and `Swatinem/rust-cache@v2`!

---

## 4. Codec & Container Support Matrix

| Format | Primary Decoder | Fallback Decoder | Notes |
| :--- | :--- | :--- | :--- |
| **MP3** | Symphonia (`mp3`) | `MediaCodecPcmBridge` | Pure Rust frame-accurate decode + Xing/LAME seek |
| **FLAC** | Symphonia (`flac`) | `MediaCodecPcmBridge` | Pure Rust 16/24-bit lossless decode, `> 48kHz` preserved or cleanly resampled |
| **WAV (PCM)** | Symphonia (`pcm`, `wav`) | `MediaCodecPcmBridge` | Pure Rust LPCM 16/24/32f |
| **OGG Vorbis** | Symphonia (`ogg`, `vorbis`) | `MediaCodecPcmBridge` | Pure Rust Vorbis |
| **M4A / AAC-LC** | Symphonia (`isomp4`, `aac`) | `MediaCodecPcmBridge` | Standard AAC-LC & ISO-BMFF handled in Rust; HE-AAC / xHE-AAC / edge atoms fall back to `MediaCodec` |
| **OPUS / WebM** | `MediaCodecPcmBridge` | ExoPlayer (if toggled) | `MediaExtractor` + `MediaCodec` (`audio/opus`) streams PCM16 into Rust Deck via `DirectByteBuffer` |
| **ALAC / APE** | `MediaCodecPcmBridge` | ExoPlayer (if toggled) | Decoded via Android `MediaCodec` / platform extractor into Rust DSP & Crossfade mixer |

---

## 5. Dual-Deck Crossfade & Gapless State Machine

1. **Active Deck (`A` or `B`)** plays continuously into `Mixer`.
2. When `preloadNextTrack` is active or `crossfadeSeconds > 0`, **Standby Deck** opens & buffers the next track into its decode ring buffer before the active track reaches `duration_ms - crossfade_ms`.
3. **Crossfade (`2s`, `4s`, `6s`, or custom `1–12s`)**:
   - At `t_remaining <= crossfade_ms` (and when next track is buffered), Standby Deck transitions to `Playing` synchronously in the mixer thread.
   - Normalized progress $p \in [0.0, 1.0]$ drives equal-power gain curves:
     $$g_{\text{out}} = \cos\left(\frac{\pi}{2} p\right), \quad g_{\text{in}} = \sin\left(\frac{\pi}{2} p\right)$$
   - Both decks retain their **own** `BiquadEqProcessorCore` state and **own** `ReplayGain` trim before summing at the crossfade node, preventing volume jumps between tracks of different sources (e.g., Local FLAC → YouTube AAC).
   - At $p = 1.0$, Active & Standby swap cleanly and the old deck drains & resets.
4. **Gapless (`crossfadeSeconds == 0`)**:
   - At EOF of Active Deck, Mixer seamlessly switches read source to Standby Deck's already-primed PCM ring buffer within the same audio callback buffer (zero silence gap, zero AudioTrack recreate click).

---

## 6. Media3 & Platform Compatibility Adapter

To preserve 100% compatibility with Android Auto (`MusicLibraryService`), Lock-Screen `.lrc` subtitles (`LyricsForwardingPlayer`), Media Notification transport controls, Headset buttons, and Bluetooth AVRCP metadata without maintaining two separate Notification systems:
- Introduce **`RustMedia3PlayerAdapter`** extending `SimpleBasePlayer` (or lightweight `BasePlayer`) synchronized with `RustEngineBackend` state/position.
- `DualPlayerCrossfadeController` exposes the active `Player` reference (`ExoPlayer` when `EXOPLAYER` backend is selected, or `RustMedia3PlayerAdapter` when `RUST_ENGINE` is selected) via `onActivePlayerChanged`.
- Chromecast (`CastPlaybackCoordinator`) remains routed to external Cast devices over Google Cast SDK when connected, independent of local device engine choice.
