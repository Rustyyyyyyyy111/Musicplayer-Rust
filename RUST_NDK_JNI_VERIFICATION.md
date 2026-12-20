# Rust / NDK / JNI Verification Report — Music Player

- **Crate**: `rust-core` (`musicplayer_core` `v0.2.0`, `crate-type = ["cdylib", "rlib"]`)
- **Required Android ABI**: `arm64-v8a` (`aarch64-linux-android`, API `24+`)
- **Expected Library**: `libmusicplayer_core.so`
- **Dependencies** (`rust-core/Cargo.toml`): `jni = "0.21"`, `sha2 = "0.10"`, `unicode-normalization = "0.1"` (`dev-dependencies`: `criterion = "0.5"`). Zero audio playback/decoder crates — Media3/ExoPlayer remains the **only** playback engine.
- **Release Profile**: `opt-level = 3`, `lto = "thin"`, `codegen-units = 1`, `panic = "unwind"`, `strip = "symbols"`.

---

## 1. Local vs Remote Verification Matrix

| Check | Status | Details |
| --- | --- | --- |
| `rust-core/Cargo.toml` inspected | **Verified locally** | Lean utility crate confirmed (`version = "0.2.0"`, no audio engine deps). |
| `rust-core/Cargo.lock` on disk | **Absent locally** | File is not present in this container workspace. CI enforces its presence and runs `--locked`. |
| Gradle Rust integration (`BuildRustCoreArm64Task`) | **Verified locally** | `app/build.gradle.kts:81-183`; updated to append `--locked` whenever `rust-core/Cargo.lock` exists. |
| Kotlin JNI contract & codec parity unit tests | **Verified locally** | `RustJniContractAndCodecParityTest.kt` (8 tests) passes as part of 166/166 `testDebugUnitTest`. |
| `rustc` / `cargo` / `cargo-ndk` build (`aarch64-linux-android`) | **Not verified due to environment limitations** | `rustc`, `cargo`, `rustup`, `cargo-ndk`, and Android NDK are not installed in this container. |
| `cargo metadata --locked` & `cargo test --locked` | **Not verified due to environment limitations** | Requires `cargo` and committed `rust-core/Cargo.lock` (configured in GitHub Actions). |
| ELF64 / AArch64 / `ET_DYN` & glibc-leak inspection | **Not verified due to environment limitations** | Requires `llvm-readelf` / `readelf` against a genuinely compiled `.so` (configured in GitHub Actions). |
| 14/14 `.dynsym` JNI exports in compiled & packaged `.so` | **Not verified due to environment limitations** | Enforced on **both** built and APK-extracted `.so` inside GitHub Actions. |
| Remote GitHub Actions native run | **Not verified due to environment limitations** | No `.git` repository, `gh` CLI, or remote runner access in this container. |

---

## 2. All 14 Required JNI Exports (Verified in Kotlin Reflection Tests & Enforced in CI)

Every symbol below is checked via reflection in `RustJniContractAndCodecParityTest.kt` (**Verified locally**) and enforced in `.dynsym` on both the built `app/build/generated/rustJniLibs/arm64-v8a/libmusicplayer_core.so` and the extracted `lib/arm64-v8a/libmusicplayer_core.so` from `app-debug.apk` inside `.github/workflows/build-apk.yml`:

1. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeGetBridgeVersion`
2. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeInitialize`
3. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeCreateEqProcessor`
4. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeConfigureEqProcessor`
5. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeFlushEqProcessor`
6. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeUpdateEqSettings`
7. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeProcessPcm16Direct`
8. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeReleaseEqProcessor`
9. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeComputeSha256File`
10. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeFindDuplicates`
11. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativePlanSmartMix`
12. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeParseLrc`
13. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeQueryTracks`
14. `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeAnalyzeAudioHeaders`

---

## 3. Static Safety & Hardening Findings (`rust-core/`, Prior Static Inspection)

- **Only 1 `unsafe` block**: `rust-core/src/bridge/jni_bridge.rs:336` (bounds-checked `slice::from_raw_parts_mut` for `DirectByteBuffer` PCM16 processing).
- **Panic isolation**: All 14 JNI exports are wrapped in `guard()` (`catch_unwind`), matching `panic = "unwind"`.
- **Minor non-blocking hardening items (deliberately not edited without `cargo`)**:
  1. `rust-core/src/smart_mix/scoring.rs:594-610` — uncapped `Vec::with_capacity` for affinity/genre maps.
  2. `rust-core/src/library/duplicate.rs:130` — `sig.trim().is_empty()` is always `false` because `sig` includes `'|'`.
  3. `rust-core/src/library/duplicate.rs:280,293,307` — unchecked `self.pos + len` additions (safe on 64-bit targets).
  4. `rust-core/src/bridge/jni_bridge.rs:26` — `INITIALIZED` `AtomicBool` is written but never read; no `nativeShutdown()` counterpart.

---

## 4. Gradle Native Packaging Behavior

- In `app/build.gradle.kts`, `BuildRustCoreArm64Task` registers `app/build/generated/rustJniLibs` as a generated `jniLibs` source directory for all variants.
- **This container**: prints `[RustCore] Rust/NDK toolchain unavailable (cargo=false, ndk=false); skipping native build (Kotlin runtime fallback active).` No fake `.so` is created.
- **GitHub Actions CI**: builds Rust first with `cargo ndk -t arm64-v8a -p 24 -o "$GITHUB_WORKSPACE/app/build/generated/rustJniLibs" build --release --locked`, checks ELF64/AArch64/ET_DYN + 14 `.dynsym` exports, and then invokes `:app:assembleDebug -PrequireRustNative=true` (where `BuildRustCoreArm64Task` also appends `--locked` when `Cargo.lock` exists).

---

## 5. Exact Next Verification Required

Push/merge to `main` (or trigger `workflow_dispatch`) on the GitHub repository with `rust-core/Cargo.lock` committed. Confirm job `Build, Verify & Deliver Debug APK (arm64-v8a)` passes steps 7–12 and 18–19 with real ELF64/AArch64 + 14/14 `.dynsym` output and `lib/arm64-v8a/libtdjni.so` present.
