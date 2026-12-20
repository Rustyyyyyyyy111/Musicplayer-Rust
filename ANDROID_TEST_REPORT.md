# Android Test & Build Report — Music Player

## 1. Unit Test Results (`testDebugUnitTest`)

- **Status**: **Verified locally — PASS**
- **Command**: `./gradlew :app:testDebugUnitTest --no-daemon --console=plain`
- **Totals**: **27 suites, 166 tests, 166 passed, 0 failures, 0 errors, 0 skipped**
- **Notable**: A prior cold `--rerun-tasks` attempt timed out at the 6-minute HTTP gateway limit during `kspDebugUnitTestKotlin`; re-running without `--rerun-tasks` completed cleanly with all 166 tests passing. No tests were deleted, skipped, weakened, or modified.

---

## 2. Investigation of Reported Single CI Failure

No JUnit failure XML or remote CI log exists in this container, and all **166/166** local unit tests pass. Static concurrency/timing audit of `app/src/test/java/` identified **3 timing-sensitive Robolectric tests** that can flake on contended 2-vCPU GitHub Actions runners:

| Test File & Lines | Pattern Observed | Flake Risk | Action Taken |
| --- | --- | --- | --- |
| `RustHybridFallbackRobolectricTest.kt:55-80` | `repeat(20) { ... delay(25) }` (**500 ms** timeout waiting for `ActivityLogger` Room IO coroutine) | **High** under slow CI IO | Left untouched (no speculative sleep added without a reproduced stack trace) |
| `RustEngineToggleAndOffloadRobolectricTest.kt:90-131` | `repeat(30) { idle(); ... delay(30) }` (**900 ms** timeout) | **Moderate** under CPU contention | Left untouched |
| `BackgroundPlaybackRecoveryAndCrossfadeRobolectricTest.kt:370-420` | `waitUntil(1_500L)` / `waitUntil(2_000L)` / `waitUntil(4_000L)` | **Low–Moderate** | Left untouched |

**CI Diagnostic Upgrade**: `.github/workflows/build-apk.yml` includes a `Print failed unit test details` step (parses `app/build/test-results/testDebugUnitTest/*.xml` on failure) and uploads `unit-test-report-debug` (`if: always()`, 14-day retention) so any future remote failure provides an immediate exact stack trace.

---

## 3. Kotlin Compilation & Lint Results

- **Command**: `./gradlew :app:compileDebugKotlin :app:compileReleaseKotlin :app:lintDebug --no-daemon --console=plain`
- **Result**: **Verified locally — `BUILD SUCCESSFUL in 4m 44s`** (38 actionable tasks: 13 executed, 4 from cache, 21 up-to-date)
- **Compile Warnings**: 2 pre-existing Media3 deprecations in `CastPlaybackCoordinator.kt:142,144` (`CastPlayer(CastContext)` and `setSessionAvailabilityListener`).
- **Android Lint** (`app/build/reports/lint-results-debug.xml`): **0 errors, 0 fatal, 192 warnings, 0 informational** (`Performance`: 87, `Correctness`: 51, `Productivity`: 44, `Usability:Icons`: 8, `Correctness:Chrome OS`: 1, `Security`: 1). Full breakdown is documented in `FINAL_PROJECT_AUDIT.md`.

---

## 4. Debug APK Build & Archive Inspection

- **Command**: `./gradlew :app:assembleDebug --no-daemon --console=plain`
- **Result**: **Verified locally — `BUILD SUCCESSFUL in 36s`** (41 actionable tasks: 1 executed, 40 up-to-date)
- **Artifact Path**: `app/build/outputs/apk/debug/app-debug.apk`
- **Exact Size**: **58,430,905 bytes (55.72 MB)**
- **SHA-256**: `535941a3125055956a614c2a296457e3b8a7c497c8a8c140c8aebc9a438fbc3b`
- **Archive Structure**: 2,436 entries, 19 DEX files (`classes.dex` .. `classes19.dex`), `0` non-`arm64-v8a` ABI folders or desktop libraries (`.dll`/`.dylib`/`.exe`).
- **Packaged Native Libraries (Local Container)**:
  - `lib/arm64-v8a/libtdjni.so` — **21,735,672 bytes** (present)
  - `lib/arm64-v8a/libandroidx.graphics.path.so` — **10,096 bytes** (present)
  - `lib/arm64-v8a/libdatastore_shared_counter.so` — **7,112 bytes** (present)
  - `lib/arm64-v8a/libmusicplayer_core.so` — **NOT present locally** (expected: Rust/NDK unavailable in this container; mandatory in GitHub Actions CI).

---

## 5. Not Verified Due to Environment Limitations

- Instrumentation tests (`app/src/androidTest/`) — no Android emulator or ADB available in this container.
- Live runtime playback, Bluetooth/Android Auto routing, TDLib network login, NewPipe YouTube streaming, and hardware audio DSP behavior on an ARM64 device.
- `app-debug.apk` built with a real compiled `libmusicplayer_core.so` (requires GitHub Actions runner with Rust + NDK `27.3.13750724`).
