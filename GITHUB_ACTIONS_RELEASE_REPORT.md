# GitHub Actions Release Pipeline Report — Music Player

**Phase**: Production Release Validation — Phase 1 (Rust / NDK / JNI / GitHub Actions)  
**Date**: 2026-12-20  
**Workflow File**: `.github/workflows/build-apk.yml` (458 lines; single authoritative workflow, no duplicates created)

---

## 1. Successfully Executed and Verified

- **Workflow File Structure Check**: Verified `.github/workflows/build-apk.yml` contains 458 lines and **zero tab characters**.
- **Shell Script Syntax Verification (`bash -n`)**: Extracted and validated **all 15 multi-line `run: |` bash blocks** in `.github/workflows/build-apk.yml` — **15/15 passed `bash -n`**.
- **PIPEFAIL / SIGPIPE Hardening**: Replaced `echo "$var" | grep -q` patterns with bash herestrings (`grep -q ... <<< "$var"`) and switched symbol inspection to `-W --dyn-syms` so `set -euo pipefail` cannot trigger false exit-141 failures on large symbol tables and strictly validates exported dynamic symbols (`.dynsym`).
- **Key CI Requirements Verified in Workflow Definition**:
  - JDK 21 (`actions/setup-java@v4`, `temurin`, `21`) on both `build` and `build-release-signed` jobs.
  - Rust stable (`dtolnay/rust-toolchain@stable`) with `aarch64-linux-android` target.
  - `Swatinem/rust-cache@v2` scoped to `rust-core -> target` with `key: "${{ hashFiles('rust-core/Cargo.toml', 'rust-core/Cargo.lock') }}"`.
  - Pinned `cargo install cargo-ndk --version 3.5.4 --locked --force`.
  - NDK version resolution (`27.3.13750724` → `27.2.12479018` → install `ndk;27.2.12479018`) + `CC_aarch64_linux_android`, `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER`, and `AR_aarch64_linux_android` setup.
  - Explicit Rust/Cargo/`cargo-ndk`/NDK version logging and **`rust-core/Cargo.lock` warning** (`::warning title=Missing rust-core/Cargo.lock::...` with exact generation command).
  - `cargo test --manifest-path rust-core/Cargo.toml` executed before APK build.
  - `:app:assembleDebug -PrequireRustNative=true` with `timeout-minutes: 25` and Gradle HTTP timeouts (`120000 ms`).
  - Post-build ELF64 AArch64 + `SONAME`/`NEEDED` + **all 14 JNI `.dynsym` export checks** on both built `app/build/generated/rustJniLibs/arm64-v8a/libmusicplayer_core.so` and extracted packaged `lib/arm64-v8a/libmusicplayer_core.so` inside `app-debug.apk`.
  - Verification that `lib/arm64-v8a/libtdjni.so` is packaged in both debug and release APKs.
  - Strict `:app:testDebugUnitTest` gate (`timeout-minutes: 20`) + failure XML printer + always-uploaded HTML test report.
  - `:app:lintDebug` report upload (`if: always()`).
  - `build-release-signed` job gated on `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` secrets (zero secret echoing), building `:app:assembleRelease -PrequireRustNative=true` (`isMinifyEnabled = false` production default).
  - Release APK native packaging + ELF64 AArch64 + all 14 JNI `.dynsym` export checks + `apksigner verify --verbose --print-certs`.
  - Cleanup step `rm -f "${GITHUB_WORKSPACE}/my-upload-key.jks"` with `if: always()`.

---

## 2. Verified Through Static Analysis Only

- **YAML Schema & GitHub Actions Expression Review**: Confirmed consistent 2-space indentation, valid `if:` expressions, matching step `id:` references (`unit_tests`, `check`), and no hardcoded credentials or passwords.
- **Secret Hygiene**: `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` are passed via step `env:` only and never echoed to logs. Temporary decoded keystore file is deleted on `always()`.
- **Cache Behavior Without `Cargo.lock`**: `hashFiles('rust-core/Cargo.toml', 'rust-core/Cargo.lock')` degrades safely to hashing `Cargo.toml` alone until `Cargo.lock` is committed.
- **Artifact Retention**: Test reports and lint reports upload with `if: always()` and `if-no-files-found: ignore`; APK artifacts fail if missing (`if-no-files-found: error`).

---

## 3. Not Executed Due to Environment Limitations

- **PyYAML Structural Parse**: `PyYAML` is not installed in this container (verified tab-freedom and extracted all 15 bash blocks with `bash -n` instead).
- **Remote GitHub Actions Run**: Container has no GitHub repository (`.git` absent) and no remote runner access, so workflow execution on `ubuntu-latest` has **not** been performed here.
- **Release Signing Verification (`apksigner`)**: Release keystore secrets (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) are not present in this environment.

---

## 4. Remaining Manual Device & CI Checks

1. Push the updated `.github/workflows/build-apk.yml` and `RustJniContractAndCodecParityTest.kt` to GitHub (`main` branch or trigger `workflow_dispatch`).
2. Confirm the `build` job succeeds end-to-end on `ubuntu-latest`, reviewing:
   - Rust/NDK toolchain version output
   - `Cargo.lock` warning (until committed)
   - `cargo test` green output
   - `ELF64` / `AArch64` / `NEEDED` libraries and all 14 `.dynsym` exports in both built and packaged `libmusicplayer_core.so`
   - All 166+ Android unit tests green
3. If signing secrets are configured, confirm `build-release-signed` succeeds and `apksigner verify` reports valid v1/v2/v3 signatures.
4. Generate and commit `rust-core/Cargo.lock` locally (`cargo generate-lockfile --manifest-path rust-core/Cargo.toml`) to clear the CI lockfile warning and achieve deterministic native dependency resolution.
