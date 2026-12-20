# Music Player — Phase 2 Remote CI Runbook

Use this runbook to execute `.github/workflows/build-apk.yml` on GitHub Actions, obtain a real compiled `arm64-v8a` `libmusicplayer_core.so`, verify all 14 JNI exports and APK packaging, and commit the CI-generated `rust-core/Cargo.lock`.

---

## Step 1 — Push Project to GitHub

1. Click the inline **GitHub** button shown in chat (or open the workspace GitHub panel).
2. Connect or push to your repository (`main` branch).
   - Pushing to `main` automatically triggers **Build Musicplayer-Rust APK** (`.github/workflows/build-apk.yml`).
3. Confirm these files are included in the push:
   - `.github/workflows/build-apk.yml`
   - `app/src/test/java/com/laughing/musicplayer/RustJniContractAndCodecParityTest.kt`
   - `RUST_NDK_VALIDATION_REPORT.md`, `JNI_COMPATIBILITY_REPORT.md`, `GITHUB_ACTIONS_RELEASE_REPORT.md`, `NATIVE_BUILD_VERIFICATION.md`
   - `PHASE2_REMOTE_CI_RUNBOOK.md`, `PHASE2_RELEASE_VERIFICATION_REPORT.md`

---

## Step 2 — (Optional) Configure Release Signing Secrets

To enable the `build-release-signed` job and `apksigner verify` check, add these three repository secrets under **Settings → Secrets and variables → Actions**:

| Secret Name | Value |
| --- | --- |
| `KEYSTORE_BASE64` | Base64-encoded contents of your release upload keystore (`base64 -w0 my-upload-key.jks`) |
| `STORE_PASSWORD` | Release keystore password |
| `KEY_PASSWORD` | Release key password (alias must match `upload` in `app/build.gradle.kts`) |

> Never commit `.jks` files or paste passwords into workflow files or chat. If these secrets are omitted, `build-release-signed` safely skips and logs `SKIPPED` in the Job Summary.

---

## Step 3 — Monitor the GitHub Actions Run

1. Open **Actions → Build Musicplayer-Rust APK**.
2. If you pushed to a different branch, click **Run workflow** (`workflow_dispatch`).
3. After the run completes, open the **Summary** tab (`$GITHUB_STEP_SUMMARY`) and verify every row:
   - **`rustc` / `cargo` / `cargo-ndk` / Android NDK / `aarch64-linux-android`**: Real versions printed.
   - **`rust-core/Cargo.lock`**: On first run shows *Generated in CI (download artifact `rust-core-cargo-lock` and commit)*.
   - **Dependency resolution (`--locked`)**: `PASS`.
   - **Lean Rust Core Unit Tests (`cargo test --locked`)**: `PASS`.
   - **Built `libmusicplayer_core.so`**: `ELF64 AArch64`, `14/14 .dynsym JNI exports`.
   - **Packaged debug APK `.so`**: `ELF64 AArch64`, `14/14 .dynsym JNI exports`.
   - **`NEEDED` shared libraries**: Android bionic/NDK libs only (no desktop glibc).
   - **`lib/arm64-v8a/libtdjni.so`**: `Present`.
   - **Android Unit Tests (`testDebugUnitTest`)**: `0` failures, `0` errors, `0` skipped (`27` suites, `166`+ tests).
   - **Signed Release APK Verification** (if secrets set): `ELF64 AArch64`, `14/14 .dynsym JNI exports`, `isMinifyEnabled = false`, `Signature verification: PASS (apksigner verify)`.

---

## Step 4 — Download & Commit `rust-core/Cargo.lock`

1. From the completed workflow run's **Artifacts** section, download **`rust-core-cargo-lock`**.
2. Unzip and place `Cargo.lock` at `rust-core/Cargo.lock` in your repository.
3. Commit and push `rust-core/Cargo.lock` to `main`:
   ```bash
   git add rust-core/Cargo.lock
   git commit -m "chore(rust): commit CI-generated Cargo.lock for reproducible arm64 builds"
   git push origin main
   ```
4. On the next CI run, confirm:
   - No `Missing rust-core/Cargo.lock` warning appears.
   - Summary shows **`rust-core/Cargo.lock`: Committed in repository**.
   - `rust-core-cargo-lock` artifact is no longer uploaded.

*(Alternative: on any local machine with Rust installed, run `cargo generate-lockfile --manifest-path rust-core/Cargo.toml && cargo test --manifest-path rust-core/Cargo.toml --locked` and commit `rust-core/Cargo.lock`.)*

---

## Step 5 — Download Verified APK & Physical Device QA

1. Download **`app-debug`** (and **`app-release`** if signing secrets are configured) from **Artifacts**.
2. Verify inside the downloaded APK locally (optional):
   ```bash
   unzip -l app-debug.apk | grep "lib/arm64-v8a/"
   # Expected: libmusicplayer_core.so, libtdjni.so, libandroidx.graphics.path.so, libdatastore_shared_counter.so
   ```
3. Install on a physical `arm64-v8a` Android device (API 24+) and confirm:
   - Activity Logs show `Rust Core native engine initialized (Rust Native (v1))` (not `Kotlin fallback`).
   - Media3 / ExoPlayer handles playback, dual-player crossfade, background notifications, and Cast.
   - Telegram (`libtdjni.so`) and YouTube Music (NewPipeExtractor) playback continue working unchanged.
   - Zero `UnsatisfiedLinkError`, native crashes, or audio glitches across EQ, duplicate detection, Smart Mix, lyrics parsing, Vietnamese search, and ReplayGain/BPM extraction.

---

## Troubleshooting

- **`cargo-ndk` / NDK mismatch**: Workflow checks NDK `27.3.13750724` then `27.2.12479018` and installs `ndk;27.2.12479018` via `sdkmanager` if missing.
- **Missing JNI export error**: Verify the exported symbol name in `rust-core/src/bridge/jni_bridge.rs` matches the exact `@JvmStatic private external fun` name in `RustCoreBridge.kt`.
- **Release job skipped**: Confirm all three secrets (`KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) are saved in the repository's Actions secrets (not Dependabot secrets).
- **Gradle timeout**: Workflow sets `-Dorg.gradle.internal.http.connectionTimeout=120000` and `socketTimeout=120000`; retry the failed job if GitHub experiences transient Maven Central latency.
