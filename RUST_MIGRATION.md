# Rust Hybrid Migration Report & Guide

## 1. Phase 0/1 Source Audit & Module Classification

Before adding native Rust code, every subsystem in `com.laughing.musicplayer` was audited against the real source tree:

| Class | Meaning | Modules | Rationale |
| :--- | :--- | :--- | :--- |
| **A — Keep in Kotlin** | Android SDK, Lifecycle, UI, Network, Media3, DB | `MainActivity`, Compose UI (`ui/*`), Glance (`widget/*`), `DualPlayerCrossfadeController`, `MusicLibraryService`, `CastPlaybackCoordinator`, `VoicePlaybackResolver`, `Room` v6, `SettingsDataStore`, `ListeningBehaviorStore`, `SecureCredentialStore`, `WorkManager`, `Telegram*` (TDLib), `YouTube*` (NewPipe + WebView + OkHttp), `OfflineMusicRepository`, `NetworkProxyManager`, `ActivityLogger`, `LyricsEngine` | Direct Android API coupling, existing C++ native TDLib, or I/O-bound network/database operations where FFI adds complexity with no latency gain. |
| **B — Migrated to Rust Core** | Hot-path DSP & CPU/allocation-heavy batch algorithms | `BiquadEqAudioProcessor` (DSP kernel), `DuplicateDetector` (`findDuplicates` + `computeSha256`), `AiSmartMixEngine` (local track scoring & planning) | Per-sample inner loops (`BiquadEqAudioProcessor`) and O(N) / O(N log N) string normalization + hashing + scoring across thousands of tracks benefit directly from LLVM optimization and zero-GC execution. |
| **C — Optional Future Candidates** | Secondary CPU parsers cleanly isolatable later | `ReplayGainExtractor.analyzeBytes`, `VietnameseTextNormalizer`, `AudioFormatDetector.detectFromSignature`, LRC timestamp parsing | Low current CPU share compared to Priority 1 & 2; kept in Kotlin for simplicity in Phase 1 while `vietnamese_normalize` already lives in `rust-core/src/library/mod.rs` for Priority 2 parity. |
| **D — Must Never Move** | Playback control & Android hardware integration | ExoPlayer instances, MediaSession, AudioFocus, WakeLock/WifiLock, Android KeyStore, SAF/MediaStore writes | Replacing Media3 with a custom Rust audio player violates stability, Cast, Gapless/Crossfade, and Android Auto/Assistant requirements. |

---

## 2. Bridge & Wire Contract (`rust-core` ↔ `RustCoreBridge`)

### Strategy: Direct JNI + `DirectByteBuffer`
- **No external FFI codegen runtime** (avoids UniFFI/JNA APK bloat).
- **Audio DSP**: `BiquadEqAudioProcessor.queueInput()` uses Media3's direct `outputBuffer`, writes input bytes into it once, and invokes `nativeProcessPcm16Direct(handle, outBuffer, 0, validBytes)`. Rust resolves `GetDirectBufferAddress` + bounds check and transforms PCM16 little-endian samples in place.
- **Batch Intelligence (`RustBridgePayloads`)**: Uses compact little-endian `ByteArray` payloads instead of JSON or per-track JNI object traversal.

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
  - `BuildRustCoreArm64Task` (`buildRustCoreArm64`) is registered via AGP `androidComponents.onVariants { variant.sources.jniLibs?.addGeneratedSourceDirectory(...) }` and is **Gradle configuration-cache compatible**.
  - When `cargo`, `cargo-ndk`, and Android NDK are present, it builds `target/aarch64-linux-android/release/libmusicplayer_core.so` into `app/build/generated/rustJniLibs/arm64-v8a/`.
  - When Rust/NDK is absent in a local/sandboxed container, it logs a clear lifecycle message and skips native compilation so Kotlin fallback builds succeed (`-PrequireRustNative=true` enforces strict failure in CI).
- **CI (`.github/workflows/main.yml`)**: Installs `aarch64-linux-android`, `cargo-ndk`, and Android NDK `27.2.12479018`, runs `cargo test --lib` in `rust-core/`, builds native `.so` during `:app:assembleDebug -PrequireRustNative=true`, and executes `:app:testDebugUnitTest`.

---

## 4. Per-Feature Verification & Rollback Strategy

1. **Runtime Safe Fallback**: Calling `RustCoreBridge.setForceFallbackForTest(true)`—or removing/failing to load `libmusicplayer_core.so`—routes `BiquadEqAudioProcessor`, `DuplicateDetector`, and `AiSmartMixEngine` back to pure Kotlin with zero user impact.
2. **ProGuard / R8 Safety**: `app/proguard-rules.pro` explicitly keeps `com.laughing.musicplayer.nativebridge.RustCoreBridge` and all `@JvmStatic private external` methods so minified release builds never strip or mangle JNI symbol resolution.
3. **Full Rollback**: If any native regression were ever discovered in production, turning `RustCoreBridge.isNativeAvailable()` off immediately restores 100% pure-Kotlin behavior while leaving all Room v6 data, DataStore settings, playlists, and media caches untouched.
