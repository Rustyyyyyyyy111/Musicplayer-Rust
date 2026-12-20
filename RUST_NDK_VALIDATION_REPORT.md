# Rust & NDK Validation Report — Music Player (`com.laughing.musicplayer`)

**Phase**: Production Release Validation — Phase 1 (Rust / NDK / JNI / GitHub Actions)  
**Date**: 2026-12-20  
**Crate**: `musicplayer_core` (`rust-core/Cargo.toml`, `version = "0.2.0"`, `edition = "2021"`, `crate-type = ["cdylib", "rlib"]`)  
**Target ABI**: `arm64-v8a` (`aarch64-linux-android`, API 24)  
**Architectural Constraint Check**: Media3 / ExoPlayer remains the **only** playback engine; `rust-core` remains a lightweight utility core (SHA-256 hashing, duplicate detection, Smart Mix scoring, Vietnamese query normalization, LRC parsing, header tag extraction, and optional biquad EQ DSP).

---

## 1. Successfully Executed and Verified

- **Environment Toolchain Audit**: Confirmed installed tools (`OpenJDK Temurin 21.0.13.1+2-LTS`, `Python 3.11.2`, `ANDROID_SDK_ROOT=/opt/android/sdk`).
- **Gradle Native Build Task Inspection**: Verified `BuildRustCoreArm64Task` (`buildRustCoreArm64`) in `app/build.gradle.kts:81-174` wires `variant.sources.jniLibs?.addGeneratedSourceDirectory(...)`, targets `arm64-v8a` API 24 via `cargo ndk -t arm64-v8a -p 24 -o <outDir> build --release`, respects `-PrequireRustNative=true/false`, and sets `abiFilters += "arm64-v8a"`.
- **Android Build Integration Verification**: Ran `:app:compileDebugKotlin`, `:app:compileReleaseKotlin`, `:app:testDebugUnitTest` (**27 suites, 166 tests, 0 failures, 0 errors, 0 skipped**), `:app:lintDebug` (**0 errors, 192 warnings**), and `:app:assembleDebug` (**55.72 MB** APK).
- **Graceful Fallback Verification**: Confirmed `buildRustCoreArm64` skips cleanly when `requireRustNative=false` and Rust/NDK are absent, while Kotlin runtime fallback stays fully operational.

---

## 2. Verified Through Static Analysis Only

### Workspace & Dependency Inventory
- `rust-core/Cargo.toml`:
  - Dependencies: `jni = "0.21"`, `sha2 = "0.10"`, `unicode-normalization = "0.1"`
  - Dev-dependencies: `criterion = "0.5"` (`benches/core_benchmarks.rs`)
  - Release profile: `opt-level = 3`, `lto = "thin"`, `codegen-units = 1`, `panic = "unwind"`, `strip = "symbols"` (`panic = "unwind"` is required so `catch_unwind` in `jni_bridge.rs:29` catches panics instead of aborting the process; `strip = "symbols"` preserves `.dynsym` exports).
- **`rust-core/Cargo.lock` Status**: **MISSING** — not committed in repository. Dependencies are not pinned across CI runs until generated and committed locally (`cargo generate-lockfile --manifest-path rust-core/Cargo.toml`). Per user approval, CI now emits a `::warning::` annotation with generation instructions when `Cargo.lock` is missing.
- **No CMake / ndk-build**: Project uses pure `cargo-ndk` invoked from `BuildRustCoreArm64Task`.

### Complete Rust Source Inventory (14 files)
| File | Responsibility | Static Safety Notes |
| --- | --- | --- |
| `rust-core/src/lib.rs` | Module exports, `BRIDGE_VERSION = 1` | Matches `RustCoreBridge.EXPECTED_BRIDGE_VERSION = 1` |
| `rust-core/src/error.rs` | `RustCoreError` enum (`Display`, `Error`) | Clean, zero `unsafe` |
| `rust-core/src/audio/mod.rs` | Re-exports `eq` | Clean |
| `rust-core/src/audio/eq.rs` | 10-band biquad EQ DSP + `OnceLock<Mutex<HashMap<i64, Arc<Mutex<...>>>>>` handle registry | Zero `unsafe`; `AtomicI64` handles avoid raw pointers across JNI |
| `rust-core/src/bridge/mod.rs` | Re-exports `jni_bridge` | Clean |
| `rust-core/src/bridge/jni_bridge.rs` | 14 `#[no_mangle] pub extern "system"` JNI exports wrapped in `guard()` (`catch_unwind`) | **Only 1 `unsafe` block in entire crate** (line 336, bounds-checked `slice::from_raw_parts_mut`) |
| `rust-core/src/library/mod.rs` | `vietnamese_normalize` (NFD + strip `U+0300..=U+036F` + `đ/Đ -> d`) | Clean, matches Kotlin `VietnameseTextNormalizer` |
| `rust-core/src/library/hash.rs` | Streaming 64 KB `BufReader` SHA-256 hex digest | Clean, bounded stack buffer |
| `rust-core/src/library/duplicate.rs` | Quality scoring, hash/metadata clustering, `BinReader` / `write_*` | Minor notes below (unchecked `pos + len`, blank-title `"\|"` signature) |
| `rust-core/src/library/metadata.rs` | FLAC VorbisComment, MP3 ID3v2 (v3/v4), Ogg Vorbis/Opus header parser | Caps file read to `512 KB`, Vorbis comments to `512` |
| `rust-core/src/library/query.rs` | Batched Vietnamese track search/filter | Caps `count <= 200_000` |
| `rust-core/src/lyrics/mod.rs` | Multi-tag LRC parser + Hangul/Hiragana romanizer | `.unwrap()` on line 127 guarded by `while i < bytes.len()` |
| `rust-core/src/smart_mix/mod.rs` | Re-exports `scoring` | Clean |
| `rust-core/src/smart_mix/scoring.rs` | Smart Mix ranking, artist/keyword affinity, Java UTF-16 `hashCode` jitter | Minor note below (uncapped affinity/genre map counts in decoder) |

### Low/Medium Static-Analysis Findings (Not Blindly Modified Without `cargo`)
1. **`rust-core/src/smart_mix/scoring.rs:594-610` (Low-Medium)**: `decode_smart_mix_request` calls `Vec::with_capacity` on `artist_aff_count`, `kw_aff_count`, and `tb_genre_count` without upper-bound caps (unlike `track_count <= 200_000` on line 613). Recommend adding reasonable caps (e.g., `<= 50_000`) when editing with a working Cargo toolchain.
2. **`rust-core/src/library/duplicate.rs:130` (Low)**: `extract_version_safe_signature` always includes `'|'`, so `sig.trim().is_empty()` is always `false`. Tracks with blank titles share signature `"|"` and could cluster together if artist/duration or size matches. Recommend checking `norm_title.is_empty()` instead (align with `DuplicateDetector.kt:101` too).
3. **`rust-core/src/library/duplicate.rs:280,293,307` (Low)**: `BinReader` uses `self.pos + 4`, `self.pos + 8`, and `self.pos + len` without `checked_add`. Safe on 64-bit `arm64-v8a` (`len` is `u32`), but `checked_add` is cleaner hardening.
4. **`rust-core/src/bridge/jni_bridge.rs:26` (Info)**: `INITIALIZED` `AtomicBool` is written in `nativeInitialize()` and never read elsewhere; no `nativeShutdown()` entry point exists.

### Build & Dependency Flow Diagram
```text
rust-core/Cargo.toml (+ Cargo.lock when committed)
        │
        ▼ cargo ndk -t arm64-v8a -p 24 -o app/build/generated/rustJniLibs build --release
app/build/generated/rustJniLibs/arm64-v8a/libmusicplayer_core.so
        │
        ▼ BuildRustCoreArm64Task -> variant.sources.jniLibs.addGeneratedSourceDirectory()
app/build/outputs/apk/{debug,release}/app-{debug,release}.apk
        │  (abiFilters += "arm64-v8a", alongside prebuilt libtdjni.so)
        ▼ System.loadLibrary("musicplayer_core") in RustCoreBridge.kt
6 Feature Callers:
  • MusicPlayerApplication (post-first-frame init)
  • BiquadEqAudioProcessor (EQ DSP via DirectByteBuffer + AtomicLong handle lock)
  • DuplicateDetector (SHA-256 + duplicate clustering)
  • AiSmartMixEngine (Smart Mix planning)
  • LyricsEngine (LRC parsing + romanization)
  • ReplayGainExtractor (header tags) + MusicPlayerViewModel (batched query)
```

---

## 3. Not Executed Due to Environment Limitations

The following tools are **NOT installed** in this container:
- `rustc` / `cargo` / `rustup`
- `cargo-ndk`
- Android NDK (`ANDROID_NDK_HOME` empty; `/opt/android/sdk/ndk` does not exist)
- `readelf` / `llvm-readelf` / `nm` / `objdump`

Therefore, the following commands **could not be executed** here:
- `cargo test --manifest-path rust-core/Cargo.toml`
- `cargo generate-lockfile --manifest-path rust-core/Cargo.toml`
- `cargo ndk -t arm64-v8a -p 24 build --release`
- `./gradlew :app:assembleDebug -PrequireRustNative=true`
- ELF64 / AArch64 / `.dynsym` binary inspection of `libmusicplayer_core.so`

No fake or placeholder `.so` file was generated.

### Reproducible Local Setup Instructions
```bash
rustup target add aarch64-linux-android
cargo install cargo-ndk --version 3.5.4 --locked
# Install NDK 27.3.13750724 or 27.2.12479018 via sdkmanager:
sdkmanager "ndk;27.2.12479018"
export ANDROID_NDK_HOME="$ANDROID_SDK_ROOT/ndk/27.2.12479018"

# Generate and commit lockfile for reproducible builds:
cargo generate-lockfile --manifest-path rust-core/Cargo.toml
cargo test --manifest-path rust-core/Cargo.toml

# Build arm64-v8a release .so & debug APK requiring native library:
./gradlew :app:assembleDebug -PrequireRustNative=true
```

---

## 4. Remaining Manual Device Checks

- Install a CI-built `arm64-v8a` APK (with `lib/arm64-v8a/libmusicplayer_core.so` present) on a physical `arm64-v8a` Android device (API 24+).
- Verify Activity Logs report `Rust Core native engine initialized (Rust Native (v1))` instead of `Kotlin fallback`.
- Verify EQ switching, crossfade seek/flush, duplicate scan, Smart Mix generation, Vietnamese search, LRC parsing, and ReplayGain/BPM extraction operate without crashes, ANRs, or audible glitches.
- Verify no `UnsatisfiedLinkError` or native `SIGSEGV`/`SIGABRT` appears in `logcat` during cold start, background playback, and process teardown.
