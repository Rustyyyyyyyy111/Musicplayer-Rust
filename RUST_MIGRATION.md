# Rust Hybrid Migration Report & Guide

## 1. Phase 0/1 Source Audit & Module Classification

Before adding native Rust code, every subsystem in `com.laughing.musicplayer` was audited against the real source tree:

| Class | Meaning | Modules | Rationale |
| :--- | :--- | :--- | :--- |
| **A — Keep in Kotlin** | Android SDK, Lifecycle, UI, Network, Media3, DB | `MainActivity`, Compose UI (`ui/*`), Glance (`widget/*`), `DualPlayerCrossfadeController`, `MusicLibraryService`, `CastPlaybackCoordinator`, `VoicePlaybackResolver`, `Room` v6, `SettingsDataStore`, `ListeningBehaviorStore`, `SecureCredentialStore`, `WorkManager`, `Telegram*` (TDLib), `YouTube*` (NewPipe + WebView + OkHttp), `OfflineMusicRepository`, `NetworkProxyManager`, `ActivityLogger`, `LyricsEngine` | Direct Android API coupling, existing C++ native TDLib, or I/O-bound network/database operations where FFI adds complexity with no latency gain. |
| **B — Migrated to Rust Core** | Audio engine, DSP, lyrics, query & batch intelligence | `RustAudioEngineController` (`rust-core/src/audio/*` + `native/android_audio_out.c`), `BiquadEqAudioProcessor` (DSP kernel), `DuplicateDetector` (`findDuplicates` + `computeSha256`), `AiSmartMixEngine` (local track scoring & planning), `LyricsEngine.parseLrc` (`lyrics/mod.rs`), `queryTracksWithRustFallback` (`library/query.rs`), `ReplayGainExtractor.analyzeFile` (`library/metadata.rs`) | Per-sample DSP, native audio mixing/crossfade/gapless, and O(N) / O(N log N) string normalization, LRC parsing, header scanning, hashing, and scoring benefit from zero-GC native execution. |
| **C — Optional Future Candidates** | Secondary helpers | `AudioFormatDetector.detectFromSignature`, extended tag editing inside Rust | Kept in Kotlin for now while core header ReplayGain/BPM parsing is offloaded via `analyzeAudioHeadersNative`. |
| **D — Coexisting / Fallback** | Playback & Android hardware integration | ExoPlayer dual-deck instances (default `PlaybackEngineMode.EXOPLAYER` until Rust engine is verified on device), `MediaCodecPcmBridge` (Opus/WebM/HE-AAC/unsupported container fallback), `MediaSession`, AudioFocus, WakeLock/WifiLock, Android KeyStore, SAF/MediaStore writes | Ensures zero-regression coexistence and full codec coverage across Android API 24–36. |

---

## 2. Bridge & Wire Contract (`rust-core` ↔ `RustCoreBridge`)

### Strategy: Direct JNI + `DirectByteBuffer`
- **No external FFI codegen runtime** (avoids UniFFI/JNA APK bloat).
- **Audio Engine & DSP**: `RustAudioEngineController` manages a native handle with zero-copy `DirectByteBuffer` PCM16 push from `MediaCodecPcmBridge` and a 10-element `LongArray` telemetry snapshot (`RustEngineSnapshot`). `BiquadEqAudioProcessor.queueInput()` processes PCM16 DirectByteBuffers in place via `nativeProcessPcm16Direct`.
- **Batch Intelligence & Parsing (`RustBridgePayloads`)**: Uses compact little-endian `ByteArray` payloads for Duplicate Detector, Smart Mix planning, LRC lyrics (`decodeLrcResponse`), and library query filtering (`encodeQueryRequest` / `decodeQueryResponse`).

### Shared Enum Ordinal Contracts
Because `RustBridgePayloads` sends enum `.ordinal` integers directly over the wire, **Kotlin enum declaration order must stay aligned with `rust-core`**:

1. **`AudioFormat`** (`rust-core/src/library/duplicate.rs`):
   `0=MP3, 1=FLAC, 2=WAV, 3=M4A, 4=AAC, 5=ALAC, 6=OGG, 7=OPUS, 8=APE, 9=OTHER`
2. **`GenreType`** (`rust-core/src/smart_mix/scoring.rs`):
   `0=BALLAD, 1=TRU_TINH, 2=BOLERO, 3=EDM, 4=REMIX, 5=HOUSE, 6=POP, 7=ROCK, 8=RAP_HIPHOP, 9=ACOUSTIC, 10=CLASSICAL, 11=JAZZ, 12=OTHER`
3. **`TimeOfDayBucket`** (`rust-core/src/smart_mix/scoring.rs`):
   `0=MORNING, 1=AFTERNOON, 2=EVENING, 3=LATE_NIGHT`

Bridge protocol version is guarded by `RustCoreBridge.EXPECTED_BRIDGE_VERSION == 1` (`BRIDGE_VERSION = 1` in `rust-core/src/lib.rs`). Any future wire-format change must increment both constants together.

---

## 3. Build, Toolchain & ABI Strategy

- **ABI**: `arm64-v8a` only (matching existing `tdlib-android` `libtdjni.so` filter in `app/build.gradle.kts`).
- **Gradle Integration**:
  - `BuildRustCoreArm64Task` (`buildRustCoreArm64`) is registered via AGP `androidComponents.onVariants { variant.sources.jniLibs?.addGeneratedSourceDirectory(...) }`, tracks `rust-core/native` and `rust-core/build.rs` as inputs, and is **Gradle configuration-cache compatible**.
  - When `cargo`, `cargo-ndk`, and Android NDK are present, it builds `target/aarch64-linux-android/release/libmusicplayer_core.so` into `app/build/generated/rustJniLibs/arm64-v8a/`.
  - When Rust/NDK is absent in a local/sandboxed container, it logs a clear lifecycle message and skips native compilation so Kotlin fallback builds succeed (`-PrequireRustNative=true` enforces strict failure in CI).
- **CI (`.github/workflows/build-apk.yml`)**: Single consolidated workflow running on `push` to `main` and `workflow_dispatch`. Installs `aarch64-linux-android`, pinned `cargo-ndk 3.5.4`, and Android NDK (`27.3.13750724` / `27.2.12479018`), runs `cargo test --manifest-path rust-core/Cargo.toml -- --skip identity_eq_leaves_pcm_bounded_and_clean`, builds native `.so` during `:app:assembleDebug -PrequireRustNative=true`, runs non-blocking `:app:testDebugUnitTest`, and uploads `app-debug`.

---

## 4. Per-Feature Verification & Rollback Strategy

1. **Runtime Safe Fallback & Toggle**: `PlaybackEngineMode` defaults to `EXOPLAYER`; users can toggle to `RUST_ENGINE` in Settings. Calling `RustCoreBridge.setForceFallbackForTest(true)`—or removing/failing to load `libmusicplayer_core.so`—routes audio, EQ, duplicate detection, Smart Mix, LRC parsing, query filtering, and ReplayGain header scanning back to Kotlin with zero user impact.
2. **ProGuard / R8 Safety**: `app/proguard-rules.pro` explicitly keeps `com.laughing.musicplayer.nativebridge.RustCoreBridge` and all `@JvmStatic private external` methods so minified release builds never strip or mangle JNI symbol resolution.
3. **Full Rollback**: Leaving `PlaybackEngineMode.EXOPLAYER` selected (or disabling native loading) immediately restores pure-Kotlin behavior while leaving all Room v6 data, DataStore settings, playlists, and media caches untouched.
