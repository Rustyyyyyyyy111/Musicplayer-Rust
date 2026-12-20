# GitHub Actions Debug APK Delivery Report

- **Workflow File**: `.github/workflows/build-apk.yml` (updated in place; no duplicate workflow files created)
- **Workflow Name**: `Music Player Debug APK CI`
- **Job Architecture**: Single job `build-debug-apk` (`Build, Verify & Deliver Debug APK (arm64-v8a)`) on `ubuntu-latest` (`timeout-minutes: 45`). Legacy `build-release-signed` job was removed per user selection to focus exclusively on Debug APK delivery.

---

## 1. Key Workflow Controls & Hardening

| Setting | Value |
| --- | --- |
| Triggers | `push` (`main`), `pull_request` (`main`), `workflow_dispatch` |
| Permissions | `contents: read` (least privilege) |
| Concurrency | `group: "${{ github.workflow }}-${{ github.ref }}"`, `cancel-in-progress: true` |
| JDK & Gradle Cache | Temurin JDK `21` + `gradle/actions/setup-gradle@v4` |
| Android NDK | `27.3.13750724` (installs via `sdkmanager` if missing; exports `ANDROID_NDK_HOME`, `CC_aarch64_linux_android`, `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER`, `AR_aarch64_linux_android`) |
| Rust & Cargo Cache | `dtolnay/rust-toolchain@stable` (`targets: aarch64-linux-android`) + `Swatinem/rust-cache@v2` (`rust-core -> target`) |
| `cargo-ndk` | Pinned `3.5.4` (`--locked`) |
| `Cargo.lock` Policy | **Strict**: fails immediately if `rust-core/Cargo.lock` is missing or empty; never silently regenerates or discards it |
| `lintDebug` Policy | **Strict on errors, warnings allowed**: zero `continue-on-error`; Android Lint default (`abortOnError = true`, `warningsAsErrors = false`) |
| Critical Step Failures | Zero `continue-on-error: true` anywhere in the workflow |
| Secrets Exposure | Zero `secrets.*` references, zero keystore/password echoes or uploads |

---

## 2. Exact Execution Order

1. Checkout repository (`actions/checkout@v4`).
2. Set up Temurin JDK 21 and Gradle cache (`gradle/actions/setup-gradle@v4`).
3. Align Android SDK & NDK `27.3.13750724` and export cross-compiler environment variables.
4. Set up Rust stable (`aarch64-linux-android`) and Cargo cache (`Swatinem/rust-cache@v2`).
5. Verify `aarch64-linux-android` target installed and log toolchain versions to `$GITHUB_STEP_SUMMARY`.
6. Install/verify pinned `cargo-ndk 3.5.4` (`--locked`).
7. Validate committed `rust-core/Cargo.lock` exists and is non-empty (**strict fail if missing**).
8. Validate dependency graph (`cargo metadata --format-version 1 --locked`) and run `cargo test --locked`.
9. Clean `app/build/generated/rustJniLibs` and compile ARM64 release library via `cargo ndk -t arm64-v8a -p 24 -o "$GITHUB_WORKSPACE/app/build/generated/rustJniLibs" build --release --locked`.
10. Verify built `libmusicplayer_core.so` is non-empty, `ELF64`, `AArch64`, `ET_DYN`, and has no desktop glibc/host library dependencies (`libc.so.6`, `ld-linux`, `libstdc++.so`).
11. Verify all **14/14** `.dynsym` JNI exports via `llvm-readelf -W --dyn-syms` (herestrings `<<<`, safe under `pipefail`).
12. Confirm `app/build/generated/rustJniLibs/arm64-v8a/libmusicplayer_core.so` path and record exact byte size.
13. Prepare `.env` (from `.env.example` if missing), `debug.keystore` (if missing), and executable `./gradlew`.
14. Run `:app:testDebugUnitTest` (on failure, prints full JUnit XML stack traces; always writes summary and uploads `unit-test-report-debug`).
15. Run `:app:compileDebugKotlin`.
16. Run `:app:compileReleaseKotlin`.
17. Run `:app:lintDebug` (fails on lint errors, allows warnings; always writes summary and uploads `lint-report-debug` HTML + XML).
18. Run `:app:assembleDebug -PrequireRustNative=true -Pksp.incremental=false` with 120 s HTTP timeouts.
19. Inspect `app/build/outputs/apk/debug/app-debug.apk`: require both `lib/arm64-v8a/libmusicplayer_core.so` and `lib/arm64-v8a/libtdjni.so`, reject any non-`arm64-v8a` ABI libs, extract `libmusicplayer_core.so`, and re-verify `ELF64`/`AArch64`/`ET_DYN`, no glibc leaks, and **14/14** `.dynsym` JNI exports. Record APK size and SHA-256 in `$GITHUB_STEP_SUMMARY`.
20. Upload **`Music-Player-Debug-APK`** (`app/build/outputs/apk/debug/app-debug.apk`, `retention-days: 14`, `if-no-files-found: error`, **no `if: always()`** so any failed gate blocks upload).

---

## 3. Local Static Workflow Validation (Verified Locally)

Ran a Python validator against `.github/workflows/build-apk.yml` (**exit code `0`**):
- **478 lines**, **0 tab characters**.
- **17/17 `run: |` bash blocks** passed `bash -n`.
- **3/3 embedded Python scripts** passed `compile()`.
- All **14 JNI export symbol names** confirmed **2× each** (built `.so` + packaged APK `.so`).
- Confirmed presence of `contents: read`, `pull_request`, `workflow_dispatch`, `concurrency`, `cancel-in-progress: true`, `27.3.13750724`, `3.5.4`, `--locked`, `requireRustNative=true`, `Music-Player-Debug-APK`, `retention-days: 14`.
- Confirmed absence of `build-release-signed`, `continue-on-error`, `generate-lockfile`, `secrets.`, keystore env vars, `app-release.apk`, and any `if:` bypass on the APK upload step.

> **Note**: `PyYAML` is not installed in this container, so full YAML AST parsing was not executed locally; GitHub Actions will parse the file on push.

---

## 4. Exact Artifact Download Location (After Successful Remote Run)

1. Open your GitHub repository → **Actions** tab.
2. Select workflow **`Music Player Debug APK CI`**.
3. Open the latest green (passing) run for your commit or PR.
4. Scroll to **Artifacts** at the bottom of the run summary page.
5. Download **`Music-Player-Debug-APK`** (contains `app-debug.apk`, retained for **14 days**).
   - Diagnostic artifacts (also 14-day retention, uploaded on pass or fail): `unit-test-report-debug` and `lint-report-debug`.

---

## 5. Remote Verification Status

- **Verified by remote GitHub Actions**: **NONE** — this container has no `.git` repository, GitHub CLI (`gh`), or remote access.
