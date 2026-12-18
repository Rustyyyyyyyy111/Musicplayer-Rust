# GitHub Actions CI/CD Audit

**Target Repository**: `Musicplayer-Rust` (`com.laughing.musicplayer`)  
**Current State**: Two overlapping workflows in `.github/workflows/` (`main.yml` and `build-apk.yml`)  
**Target State**: Cleanly separated `.github/workflows/rust-tests.yml`, `.github/workflows/android-build.yml`, and `.github/workflows/release.yml`

---

## 1. Current Workflow Audit

### Existing `.github/workflows/main.yml` & `.github/workflows/build-apk.yml`
- **Duplication**: Both trigger on `push: branches: [ main, master ]` and both run `cargo test` + `./gradlew :app:assembleDebug :app:testDebugUnitTest -PrequireRustNative=true` + upload `app-debug`, doubling CI minutes and creating conflicting artifact/check names on every push.
- **Missing Rust Quality Gates**: Neither workflow runs `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, nor tests/checks with Android target features or cross-compile verification prior to Gradle.
- **Missing APK Native Verification**: Neither workflow inspects the built `app-debug.apk` to verify:
  1. `lib/arm64-v8a/libmusicplayer_core.so` is actually packaged inside the APK.
  2. `lib/arm64-v8a/libtdjni.so` (TDLib) is preserved.
  3. Only `arm64-v8a` native ABI libraries are bundled (no bloated unwanted ABIs).
  4. `applicationId` remains `com.laughing.musicplayer`.
- **Missing Diagnostic Artifact Uploads**: On failure or success, Gradle/JUnit XML reports (`app/build/test-results/`), generated native `.so` listing, and build logs are not preserved as artifacts.
- **Missing Release Signing Pipeline**: There is no workflow for tagged releases (`v*.*.*`) or manual release dispatch supporting GitHub Secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) to generate signed `.apk` and `.aab`.

---

## 2. Target Split Workflow Architecture

| Workflow File | Triggers | Purpose & Gates |
| :--- | :--- | :--- |
| `.github/workflows/rust-tests.yml` | `push` / `pull_request` (focused on `rust-core/**` or workflow/Cargo changes) + `workflow_dispatch` | Installs Rust stable (`clippy`, `rustfmt`, `aarch64-linux-android` target), caches via `Swatinem/rust-cache@v2`, runs `cargo fmt --manifest-path rust-core/Cargo.toml --all -- --check`, `cargo clippy --manifest-path rust-core/Cargo.toml --all-targets -- -D warnings`, `cargo test --manifest-path rust-core/Cargo.toml`, and verifies `cargo check --manifest-path rust-core/Cargo.toml --target aarch64-linux-android`. |
| `.github/workflows/android-build.yml` | `push` (`main`, `master`), `pull_request` (`main`, `master`), `workflow_dispatch` | Runs JDK 17 Temurin, Rust `aarch64-linux-android` + `cargo-ndk` (with automatic fallback `cargo install cargo-ndk --locked`), Android NDK `27.2.12479018`, seeds `.env` & `debug.keystore` if missing, runs `cargo test --manifest-path rust-core/Cargo.toml`, builds `:app:assembleDebug` and `:app:testDebugUnitTest` with `-PrequireRustNative=true -Pksp.incremental=false --no-daemon --stacktrace`, verifies APK native contents (`unzip -l` checks `lib/arm64-v8a/libmusicplayer_core.so`, `lib/arm64-v8a/libtdjni.so`), and uploads `app-debug` APK + native library summary + JUnit XML test reports (`always()`). |
| `.github/workflows/release.yml` | `push: tags: ['v*']`, `workflow_dispatch` | Builds Release APK & AAB with `-PrequireRustNative=true` (`:app:assembleRelease :app:bundleRelease`). Safely decodes `ANDROID_KEYSTORE_BASE64` and passes `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` matching `app/build.gradle.kts` `signingConfigs.release` (with clear skip/error message if secrets are unset on fork runs). Verifies native `.so` packaging and uploads signed release artifacts (`app-release-apk`, `app-release-aab`). |

---

## 3. Gradle `signingConfigs.release` Alignment Note

Inspecting `app/build.gradle.kts`:
```kotlin
create("release") {
  val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
  storeFile = file(keystorePath)
  storePassword = System.getenv("STORE_PASSWORD")
  keyAlias = "upload"
  keyPassword = System.getenv("KEY_PASSWORD")
}
```
Notice `keyAlias` is hardcoded as `"upload"` in `app/build.gradle.kts` unless overridden. In `release.yml`, we can either preserve `"upload"` or enhance `app/build.gradle.kts` cleanly (without changing signingConfig structure/assignment in `buildTypes`) to read `System.getenv("KEY_ALIAS") ?: "upload"` so `ANDROID_KEY_ALIAS` works seamlessly with custom upload keystores while defaulting to `"upload"` for AI Studio!
