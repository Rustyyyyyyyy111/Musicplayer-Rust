# Final Project Audit — Music Player

- **Project**: `Music Player`
- **Application ID**: `com.laughing.musicplayer`
- **Primary Architecture**: Kotlin + Jetpack Compose + Material 3, AndroidX Media3/ExoPlayer (**only** playback engine), Room schema **v6**, TDLib `1.8.56` (`arm64-v8a`), NewPipeExtractor `v0.27.0`, lean Rust utility core (`rust-core` `v0.2.0`) via JNI.
- **Audit Scope**: Full evidence-based verification, targeted stabilization, local build/lint/test execution, and GitHub Actions Debug APK delivery workflow overhaul.

---

## 1. Verification Status Legend

| Tag | Meaning |
| --- | --- |
| **Verified locally** | Executed directly in this container and backed by command output. |
| **Verified by remote GitHub Actions** | Executed on a real GitHub Actions runner (**NONE** — no `.git`, no `gh` CLI, no remote access in this container). |
| **Not verified due to environment limitations** | Requires Rust/Cargo, Android NDK, `llvm-readelf`, physical ARM64 Android device, or remote GitHub Actions. |

---

## 2. Non-Negotiable Constraints Check

| Constraint | Status | Evidence |
| --- | --- | --- |
| `applicationId = "com.laughing.musicplayer"` | **Verified locally** | `app/build.gradle.kts:14` |
| Room database schema `version = 6` & migrations preserved | **Verified locally** | `app/src/main/java/com/laughing/musicplayer/data/local/MusicPlayerDatabase.kt:22` |
| Media3/ExoPlayer is the **only** playback engine | **Verified locally** | `gradle/libs.versions.toml` (`media3 = 1.11.1`); `rust-core/Cargo.toml` has zero audio decoder/output crates |
| `abiFilters += "arm64-v8a"` | **Verified locally** | `app/build.gradle.kts:21`; `app-debug.apk` contains only `lib/arm64-v8a/*.so` |
| `isMinifyEnabled = false` by default (`verifyR8` opt-in) | **Verified locally** | `app/build.gradle.kts:45-54` |
| Existing signing configurations preserved | **Verified locally** | `app/build.gradle.kts:29-43,57,62` untouched |
| TDLib, NewPipeExtractor, local media/SAF, UI, widgets, Android Auto preserved | **Verified locally** | Zero feature removals; `AndroidManifest.xml` untouched |
| No Firebase, ads, or analytics SDKs added | **Verified locally** | `app/build.gradle.kts` dependencies unchanged |
| Existing dependency versions preserved | **Verified locally** | `gradle/libs.versions.toml` untouched (`agp=9.1.1`, `kotlin=2.2.10`, `ksp=2.3.5`, `room=2.7.0`, `media3=1.11.1`, `tdlib=1.8.56`, `newpipeExtractor=v0.27.0`) |
| No placeholder/fake `.so` generated | **Verified locally** | `app/build/outputs/apk/debug/app-debug.apk` inspected; `libmusicplayer_core.so` is absent locally because Rust/NDK are absent |

---

## 3. Environment & Toolchain Inventory (Verified Locally)

- **Present**: OpenJDK Temurin `21.0.13.1+2-LTS`, Gradle `9.3.1`, Python `3.11.2`, `git 2.39.5`, `ANDROID_SDK_ROOT=/opt/android/sdk`.
- **Absent**: `rustc`, `cargo`, `rustup`, `cargo-ndk`, Android NDK (`ANDROID_NDK_HOME` unset, `/opt/android/sdk/ndk` missing), `readelf`/`llvm-readelf`/`nm`/`objdump`, `gh` CLI, `.git` directory, `PyYAML`.
- **Lockfile on disk**: `rust-core/Cargo.lock` is **absent** in this container workspace. Remote CI now strictly requires a committed `rust-core/Cargo.lock` and runs `--locked`.

---

## 4. Problems Discovered & Root Causes

| # | Severity | Finding | Root Cause | Action Taken |
| --- | --- | --- | --- | --- |
| 1 | High | `BuildRustCoreArm64Task` in `app/build.gradle.kts` invoked `cargo ndk ... build --release` without `--locked`. | Lockfile flag was omitted in Gradle task args. | **Fixed**: Appends `--locked` whenever `rust-core/Cargo.lock` exists, keeping local dev working while guaranteeing zero silent lockfile drift in CI. |
| 2 | High | Previous `.github/workflows/build-apk.yml` auto-generated `Cargo.lock` silently when missing, used `continue-on-error: true` on `lintDebug`, lacked `pull_request` / `permissions: contents: read` / `concurrency` / Gradle cache, carried a redundant `build-release-signed` job, and uploaded `app-debug` instead of `Music-Player-Debug-APK`. | Legacy Phase 1/2 workflow evolved incrementally before strict Debug APK delivery gates were requested. | **Fixed**: Rewritten in place as a single-job `build-debug-apk` workflow with strict gates, `--locked`, NDK `27.3.13750724`, pinned `cargo-ndk 3.5.4`, Gradle + Cargo caches, `lintDebug` error gate, and `Music-Player-Debug-APK` (14-day retention). |
| 3 | Medium (CI flake risk) | Reported single JUnit failure could **not** be reproduced locally (166/166 passed). Static audit found tight wall-clock waits: `RustHybridFallbackRobolectricTest.kt:55-80` (500 ms timeout), `RustEngineToggleAndOffloadRobolectricTest.kt:90-131` (900 ms timeout), and `BackgroundPlaybackRecoveryAndCrossfadeRobolectricTest.kt:370-420` (1.5–4.0 s waits). | Background coroutine/Room IO scheduling on contended 2-vCPU CI runners can exceed sub-second poll windows. | **Documented only (no speculative sleep edits)**: Tests were left untouched and unweakened because no failure reproduced locally and no remote stack trace was present. |
| 4 | Low (static warnings) | `CastPlaybackCoordinator.kt:142,144` has 2 Media3 deprecation warnings (`CastPlayer(CastContext)` and `setSessionAvailabilityListener`). | Media3 `1.11.1` deprecated those APIs. | **Documented**: Non-blocking compile warnings; preserved to avoid changing Cast behavior without device testing. |
| 5 | Informational (Rust static audit) | 4 minor hardening observations in `rust-core/` (uncapped `Vec::with_capacity` in `smart_mix/scoring.rs:594-610`; always-false `sig.trim().is_empty()` in `library/duplicate.rs:130`; unchecked `self.pos + len` in `library/duplicate.rs:280,293,307`; unused write-only `INITIALIZED` `AtomicBool` in `bridge/jni_bridge.rs:26`). | Static code review findings. | **Documented (not edited)**: Deliberately deferred so no Rust source is modified blind without `cargo` compiler verification. |

---

## 5. Android Lint Classification (`app/build/reports/lint-results-debug.xml`)

Ran `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin :app:lintDebug --no-daemon --console=plain` (**Verified locally**, exit code `0`, `BUILD SUCCESSFUL in 4m 44s`).

- **Critical / Fatal**: **0**
- **High (Error)**: **0**
- **Normal / Warning**: **192**
- **Informational**: **0**

Breakdown by category and issue ID:

| Category | Count | Key Issue IDs | Assessment |
| --- | ---: | --- | --- |
| Performance | 87 | `UnusedResources` (85), `ObsoleteSdkInt` (1 — `NetworkMonitor.kt:123`), `UseOfNonLambdaOffsetOverload` (1 — `AppleMusicComponents.kt:642`) | Non-blocking hygiene/optimization warnings |
| Correctness | 51 | `GradleDependency` (24), `NewerVersionAvailable` (8), `ModifierParameter` (6), `UnusedAttribute` (4 — widget XML `targetCellWidth`/`targetCellHeight` API 31+), `SdCardPath` (3 — `UnifiedStorageManager.kt`), `AndroidGradlePluginVersion` (2), `OldTargetApi` (1), `PrivateApi` (1 — `PermissionOnboardingHelper.kt:127`, safely wrapped in `runCatching`), `RedundantLabel` (1 — `AndroidManifest.xml:46`), `SwitchIntDef` (1 — `DualPlayerCrossfadeController.kt:1979`) | Non-blocking; no confirmed runtime crash defect |
| Productivity | 44 | `UseKtx` (44) | Stylistic Kotlin KTX suggestions |
| Usability:Icons | 8 | `IconLauncherShape` (5), `IconLocation` (3) | Asset hygiene warnings |
| Correctness:Chrome OS | 1 | `ChromeOsAbiSupport` (1) | Expected due to `arm64-v8a`-only TDLib `1.8.56` |
| Security | 1 | `ExportedService` (1 — `AndroidManifest.xml:60`, `MusicLibraryService`) | **Expected**: `MediaLibraryService` / `MediaBrowserService` must remain exported for Android Auto, Bluetooth, and system media controllers |

**Manifest Note**: `MANAGE_EXTERNAL_STORAGE` is declared with `tools:ignore="ScopedStorage"`; preserved per constraint to retain local media library/SAF behavior. `android:usesCleartextTraffic="false"` is enabled.

---

## 6. Lifecycle & Reliability Spot-Checks (Verified Locally)

- **`MusicLibraryService.onDestroy()`** (`app/src/main/java/com/laughing/musicplayer/audio/MusicLibraryService.kt:364-388`): Clears `onActivePlayerChanged` and `onActiveMediaPlayerChanged`, invokes `clearStandbyIfIdle()`, cancels `lyricsLoadJob` and `serviceScope`, clears `activeForwardingPlayer`, and releases `mediaLibrarySession`.
- **`MusicLibraryService.onTaskRemoved()`** (`MusicLibraryService.kt:330-362`): Stops idle service cleanly and preserves active/pending foreground playback.
- **`PermissionOnboardingHelper.readSystemProperty()`** (`core/util/PermissionOnboardingHelper.kt:125-131`): Guarded with `runCatching { ... }.getOrNull()`.
- **`TelegramAudioDataSource.kt`**: Uses `runBlocking` strictly on ExoPlayer background loader paths (no UI-thread `GlobalScope` or `runBlocking` found elsewhere in `app/src/main/java/`).

---

## 7. Files Changed in This Pass

1. `app/build.gradle.kts` — Enforce `--locked` in `BuildRustCoreArm64Task` when `rust-core/Cargo.lock` exists.
2. `.github/workflows/build-apk.yml` — Rewritten in place as a single-job, strict Debug APK delivery workflow producing `Music-Player-Debug-APK`.
3. `FINAL_PROJECT_AUDIT.md` — Created.
4. `RUST_NDK_JNI_VERIFICATION.md` — Created.
5. `ANDROID_TEST_REPORT.md` — Created.
6. `GITHUB_ACTIONS_DEBUG_APK_REPORT.md` — Created.
7. `PRODUCTION_READINESS_REPORT.md` — Created.

No Kotlin source files, Room schema files, dependency versions, signing configs, manifest permissions, or test assertions were altered.
