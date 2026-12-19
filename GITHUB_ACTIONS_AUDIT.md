# GitHub Actions CI/CD Status

**Target Repository**: `Musicplayer-Rust` (`com.laughing.musicplayer`)  
**Active Workflow**: `.github/workflows/build-apk.yml` (single consolidated Rust + Android APK build workflow; duplicate `.github/workflows/main.yml` removed per user preference)

---

## 1. Workflow Summary (`.github/workflows/build-apk.yml`)

| Step | Configuration |
| :--- | :--- |
| **Triggers** | `push` on `main`, manual `workflow_dispatch` |
| **Runner & JDK** | `ubuntu-latest`, JDK 17 (`temurin`) |
| **Rust Toolchain** | `dtolnay/rust-toolchain@stable` with target `aarch64-linux-android` + `Swatinem/rust-cache@v2` (`rust-core -> target`) |
| **Android NDK & `cargo-ndk`** | `cargo-ndk` `3.5.4 --locked --force`; aligns `ANDROID_NDK_HOME` / `ANDROID_NDK_ROOT` to `27.3.13750724` (or `27.2.12479018`, installing via `sdkmanager` if missing) |
| **Rust Host Tests** | `cargo test --manifest-path rust-core/Cargo.toml -- --skip identity_eq_leaves_pcm_bounded_and_clean` |
| **Config Seeding** | Copies `.env.example` → `.env` if missing; generates `debug.keystore` if missing |
| **APK Build** | `./gradlew :app:assembleDebug -PrequireRustNative=true -Pksp.incremental=false --no-daemon --no-configuration-cache --stacktrace` |
| **Android Unit Tests** | `./gradlew :app:testDebugUnitTest --no-daemon --no-configuration-cache --stacktrace` (`continue-on-error: true`, non-blocking for APK artifact) |
| **Artifact Upload** | `actions/upload-artifact@v4` (`app-debug` from `app/build/outputs/apk/debug/app-debug.apk` and `**/build/outputs/apk/debug/*.apk`) |

---

## 2. Notes
- Only `.github/workflows/build-apk.yml` is kept in `.github/workflows/` to avoid duplicate CI runs and keep focus on Rust-enabled APK builds.
- `app/build.gradle.kts` tracks `rust-core/native` (`android_audio_out.c`) and `rust-core/build.rs` as Gradle inputs on `buildRustCoreArm64` so native driver updates invalidate cache properly.
