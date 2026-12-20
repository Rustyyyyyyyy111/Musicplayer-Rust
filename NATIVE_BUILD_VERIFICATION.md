# Native Build & APK Verification Report — Music Player

**Phase**: Production Release Validation — Phase 1 (Rust / NDK / JNI / GitHub Actions)  
**Date**: 2026-12-20  
**Application ID**: `com.laughing.musicplayer`  
**Debug APK Built**: `app/build/outputs/apk/debug/app-debug.apk` (**58,430,905 bytes / 55.72 MB**)  
**Production Default**: `isMinifyEnabled = false` (preserved)

---

## 1. Successfully Executed and Verified

### Local Regression & Build Suite Results
| Command | Status | Verified Result |
| --- | --- | --- |
| `./gradlew :app:compileDebugKotlin` | PASS | Compiled cleanly (pre-existing `CastPlaybackCoordinator` deprecation warnings only) |
| `./gradlew :app:compileReleaseKotlin --no-daemon` | PASS | `BUILD SUCCESSFUL` |
| `./gradlew :app:testDebugUnitTest --no-daemon --rerun-tasks` | PASS | **27 suites, 166 tests, 0 failures, 0 errors, 0 skipped** (includes new 8-test `RustJniContractAndCodecParityTest`) |
| `./gradlew :app:lintDebug --no-daemon` | PASS | **0 errors, 192 warnings** |
| `./gradlew :app:assembleDebug --no-daemon` | PASS | `app-debug.apk` generated (**58,430,905 bytes / 55.72 MB**) |
| Python `zipfile` inspection of `app-debug.apk` | PASS | Verified exact native `lib/` contents (below) |
| `.github/workflows/build-apk.yml` bash check | PASS | 15/15 multi-line shell blocks passed `bash -n`, zero tabs |

### Inspected `app-debug.apk` Native Library Contents (Local Container Build)
| Entry Path | Uncompressed Size | Status |
| --- | --- | --- |
| `lib/arm64-v8a/libandroidx.graphics.path.so` | 10,096 bytes | Present |
| `lib/arm64-v8a/libdatastore_shared_counter.so` | 7,112 bytes | Present |
| `lib/arm64-v8a/libtdjni.so` | 21,735,672 bytes | Present |
| `lib/arm64-v8a/libmusicplayer_core.so` | — | **ABSENT** (expected in container build without Rust/NDK) |

> **Honesty Note**: `lib/arm64-v8a/libmusicplayer_core.so` is **not** inside the locally built container `app-debug.apk` because `rustc`, `cargo`, `cargo-ndk`, and the Android NDK are not installed in this container. No placeholder or fake `.so` file was created.

---

## 2. Verified Through Static Analysis Only

- **ABI Filter Enforcement**: `app/build.gradle.kts:20-22` pins `ndk { abiFilters += "arm64-v8a" }`.
- **Fail-Closed CI Requirement**: Passing `-PrequireRustNative=true` causes `BuildRustCoreArm64Task` (`app/build.gradle.kts:128-129, 144-145`) to throw `GradleException` if Cargo, Android NDK, or `cargo-ndk` is missing—preventing silent release APKs without `libmusicplayer_core.so`.
- **CI Native Packaging Gates**: `.github/workflows/build-apk.yml` now asserts both `lib/arm64-v8a/libmusicplayer_core.so` and `lib/arm64-v8a/libtdjni.so` exist in both debug and release APKs, and extracts `libmusicplayer_core.so` from each APK to verify `ELF64`, `AArch64`, `SONAME`/`NEEDED`, and all 14 dynamic `.dynsym` JNI exports.
- **No Unnecessary Stripping Risks**: `rust-core/Cargo.toml` sets `strip = "symbols"`, which removes debug/local `.symtab` entries while retaining exported JNI symbols in `.dynsym` (verified automatically by CI using `llvm-readelf -W --dyn-syms`).

---

## 3. Not Executed Due to Environment Limitations

- **Building `libmusicplayer_core.so` (`arm64-v8a`)**: Blocked — `rustc`, `cargo`, `cargo-ndk`, and Android NDK are absent.
- **Strict Native Gradle Build (`:app:assembleDebug -PrequireRustNative=true`)**: Blocked for the same reason (would intentionally fail with `GradleException`).
- **ELF Header / `NEEDED` / `.dynsym` Inspection**: Blocked — `readelf` / `llvm-readelf` / `nm` / `objdump` are absent.
- **Signed Release APK Build & `apksigner verify`**: Blocked — release signing secrets (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) are not configured in this container.
- **Remote CI Pipeline Execution**: Blocked — no `.git` remote runner in this container.

---

## 4. Remaining Manual Device & Release Sign-Off Checks

1. Run `.github/workflows/build-apk.yml` on GitHub Actions (`push` to `main` or `workflow_dispatch`) to produce an `arm64-v8a` APK **containing** the real compiled `lib/arm64-v8a/libmusicplayer_core.so`.
2. Download the CI `app-debug` (and `app-release`, once signing secrets are configured) artifacts and verify `lib/arm64-v8a/libmusicplayer_core.so` is present and verified by the workflow's ELF/`.dynsym` step.
3. Install on a physical `arm64-v8a` Android device (API 24+) and verify:
   - App launches cleanly and reports `Rust Native (v1)` in native bridge status / Activity Logs.
   - Media3 / ExoPlayer remains active for playback, crossfade, background service notifications, and Cast.
   - Telegram (`libtdjni.so`) and YouTube Music (NewPipeExtractor) playback continue working unchanged.
   - Zero `UnsatisfiedLinkError`, native crashes, or audio distortion across EQ/Smart Mix/duplicate/lyrics/search/ReplayGain flows.
4. Commit `rust-core/Cargo.lock` from a machine with Cargo to ensure reproducible release builds.
