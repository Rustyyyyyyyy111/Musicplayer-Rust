# Clean Code Changelog — Music Player (`com.laughing.musicplayer`)

All changes strictly preserve: `applicationId = "com.laughing.musicplayer"`, Room schema **v6**, Media3/ExoPlayer as sole playback engine, lean Rust utility core, `isMinifyEnabled = false`, `signingConfigs`, `debug.keystore`, existing dependencies, Vietnamese (`vi-VN`) UI, and all existing features/tests.

---

## 1. Lint & Compiler Fixes (10 → 0 Lint Errors)

### `app/src/main/java/com/laughing/musicplayer/data/youtube/YouTubeDownloadWorker.kt`
- **Problem**: `[MissingPermission]` lint error on `NotificationManagerCompat.notify(...)`; unused private helper `canPostNotifications(context)` after inlining.
- **Root Cause**: Lint requires an inline permission check or catch around `notify` on API 33+.
- **Change**: Inlined `ContextCompat.checkSelfPermission(POST_NOTIFICATIONS)` check for API 33+, caught `SecurityException`, and deleted the now-dead `canPostNotifications` helper.
- **Tests**: `ConcurrencyAndEdgeCasesAuditTest.downloadNotificationHelper_whenPostNotificationsDenied_returnsSafely`.
- **Verification**: `:app:lintDebug` (0 errors), `:app:testDebugUnitTest` (pass).

### `app/src/main/AndroidManifest.xml`
- **Problem**: `[RemoveWorkManagerInitializer]` lint error because `MusicPlayerApplication` implements `androidx.work.Configuration.Provider`.
- **Change**: Added `androidx.startup.InitializationProvider` merge entry with `androidx.work.WorkManagerInitializer` `tools:node="remove"`.
- **Verification**: `:app:lintDebug` (0 errors). Note: manifest merger reports 1 benign warning (`no other declaration present`).

### `MusicPlayerApplication.kt`, `VoicePlaybackResolver.kt`, `WidgetStateManager.kt`
- **Problem**: 7 `[UnsafeOptInUsageError]` lint errors on unstable Media3 API calls. Initial edit used `kotlin.OptIn`, producing Kotlin compiler warnings because Media3's `UnstableApi` uses `androidx.annotation.RequiresOptIn`.
- **Change**: Annotated with `@androidx.annotation.OptIn(UnstableApi::class)` (`MusicPlayerApplication` class, `resolveTracksForVoiceRequest`, `resolveResumeTracks`, `updateWidgetsSafely`).
- **Verification**: `:app:compileDebugKotlin` (0 errors, 0 opt-in warnings), `:app:lintDebug` (0 errors).

---

## 2. Verified Bugs, Safety & Clean-Code Fixes

### `app/src/main/java/com/laughing/musicplayer/data/storage/AlbumArtworkManager.kt`
- **Problem**: Unbounded stream reads risked OOM on large/malicious HTTP or URI image inputs; broad `catch (_: Throwable)` risked swallowing `CancellationException` / `Error`.
- **Change**: Added `MAX_IMAGE_INPUT_BYTES = 20L * 1024 * 1024` and `internal fun readStreamBounded(input, maxBytes)` guarding `downloadImageBytes` and `readBytesFromUri`; narrowed `catch (_: Throwable)` to `catch (err: Exception)` with `CancellationException` rethrow in `applyRawImageBytes`; retained `hasSupportedImageMagicBytes`.
- **Tests**: `ConcurrencyAndEdgeCasesAuditTest.readStreamBounded_acceptsValidAndExactBoundary_rejectsOversizedStream`, `AlbumArtworkManagerTest` (5/5 pass).

### `app/src/main/java/com/laughing/musicplayer/audio/BiquadEqAudioProcessor.kt`
- **Problem**: Unsynchronized `@Volatile private var nativeHandle: Long` risked double-free or native handle leaks under concurrent reconfigure/teardown.
- **Change**: Replaced with `AtomicLong(0L)` + `nativeHandleLock` around double-checked creation and `getAndSet(0L)` release.
- **Tests**: `ConcurrencyAndEdgeCasesAuditTest.biquadEqAudioProcessor_concurrentLifecycleAndSettingsUpdates_remainSafe` (Kotlin fallback path). Native `.so` path not testable in this container.

### `app/src/main/java/com/laughing/musicplayer/ui/viewmodel/MusicPlayerViewModel.kt`
- **Problem**: `exportLogs()` used broad `catch (err: Throwable)`.
- **Change**: Narrowed to `catch (err: Exception)` and rethrew `kotlinx.coroutines.CancellationException`.

### `app/src/main/java/com/laughing/musicplayer/data/storage/AudioTagEditor.kt`
- **Problem**: `writeTagsToContentUri` and `updateMediaStoreRow` used `catch (err: Throwable)`.
- **Change**: Narrowed both catches to `catch (err: Exception)`.

### `app/src/main/java/com/laughing/musicplayer/ui/screens/SettingsAndToolsScreens.kt`
- **Problem**: `DownloadsScreen` filter chip `LazyRow` lacked stable keys/contentType.
- **Change**: Added `key = { it.name }` and `contentType = { "download_filter_chip" }`.

---

## 3. R8 / ProGuard Preparation

### `app/proguard-rules.pro`
- **Problem**: Rules had duplicated entries and lacked explicit keeps for reflective WorkManager, Glance receivers, Cast provider, `MusicLibraryService`, and `@Serializable` metadata.
- **Change**: Added clear *prepared / NOT runtime-verified* header, deduplicated `RustCoreBridge` and `SourceFile`/`LineNumberTable` entries, added explicit keeps and targeted `-dontwarn` rules for Cast, jsoup, and OkHttp platform checks.
- **Limitation**: `isMinifyEnabled = false` preserved; rules have **NOT** been runtime-verified under R8 shrinking/obfuscation.

---

## 4. Test Stabilization & New Coverage

### `app/src/test/java/com/laughing/musicplayer/BackgroundPlaybackRecoveryAndCrossfadeRobolectricTest.kt`
- **Problem**: Intermittent race under full-suite CPU load when `waitUntil` exited before swapped player finished `STATE_READY` / `crossfadeActive` reset.
- **Change**: Tightened `waitUntil(6_000L)` predicates (`playerA.playbackState == Player.STATE_IDLE && controller.activePlayer.isPlaying`, and `!controller.playbackState.value.crossfadeActive`). All original assertions retained unchanged.
- **Verification**: Passed cleanly in full 154-test suite run.

### `app/src/test/java/com/laughing/musicplayer/ConcurrencyAndEdgeCasesAuditTest.kt` *(New)*
- **Added**: 7 deterministic Robolectric/JUnit tests covering bounded stream reads, concurrent EQ lifecycle/settings, queue mutation edge cases, DataStore concurrency/cap/corrupt JSON recovery, `ArtworkEffectsCache` concurrent trim/invalidate, API 33+ denied notification permission handling, and `RustCoreBridge` fallback/buffer guards.
- **Verification**: 7/7 passed (`0.44s`).

---

## 5. Remaining Limitations

- **Rust/NDK toolchain absent**: `cargo`, `rustc`, `cargo-ndk`, and Android NDK are not installed; `libmusicplayer_core.so` was not rebuilt here.
- **Release build incomplete here**: `:app:assembleRelease` timed out at the 6-minute gateway limit during `compileReleaseArtProfile` (after compiling Kotlin, DEXing, and running `lintVitalAnalyzeRelease`), and release keystore secrets are not set in this environment.
- **Physical device metrics & R8 runtime testing**: Not executed in this container.
