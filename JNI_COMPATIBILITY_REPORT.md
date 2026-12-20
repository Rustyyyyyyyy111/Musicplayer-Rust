# JNI Compatibility Report — Music Player (`com.laughing.musicplayer`)

**Phase**: Production Release Validation — Phase 1 (Rust / NDK / JNI / GitHub Actions)  
**Date**: 2026-12-20  
**Kotlin Bridge**: `app/src/main/java/com/laughing/musicplayer/nativebridge/RustCoreBridge.kt`  
**Binary Wire Codecs**: `app/src/main/java/com/laughing/musicplayer/nativebridge/RustBridgePayloads.kt`  
**Rust JNI Exports**: `rust-core/src/bridge/jni_bridge.rs`  
**Bridge Version**: `EXPECTED_BRIDGE_VERSION = 1` / `BRIDGE_VERSION: i32 = 1`

---

## 1. Successfully Executed and Verified

- **Reflection JNI Signature Check (`RustJniContractAndCodecParityTest`)**: Verified in JVM unit tests that `RustCoreBridge` declares **exactly 14** `private static native` (`@JvmStatic private external fun`) methods matching the exact names, parameter types, and return types expected by `rust-core/src/bridge/jni_bridge.rs`.
- **All 14 Kotlin Wrappers Fallback & Edge-Case Verification**: Tested `ensureInitialized` idempotency, `status`, `isNativeAvailable`, `setForceFallbackForTest`, `resetForTest`, invalid/negative handles, heap vs direct `ByteBuffer` rejection, zero/negative buffer offsets/lengths, empty/blank strings, empty byte arrays, and nonexistent file paths across all 14 wrappers.
- **Multi-Threaded Concurrency Test**: Executed 8 concurrent threads invoking `ensureInitialized()` and all wrapper entry points simultaneously with zero exceptions and consistent `NativeBridgeStatus`.
- **Enum Ordinal Parity**: Verified exact ordinal alignment with Rust for:
  - `AudioFormat` (10 values: `0=MP3` .. `9=OTHER`)
  - `GenreType` (13 values: `0=BALLAD` .. `12=OTHER`)
  - `TimeOfDayBucket` (4 values: `0=MORNING` .. `3=LATE_NIGHT` + `fromHour()` boundaries)
- **Wire Codec Field-by-Field Parity**: Verified exact little-endian encoding/decoding and corrupt-payload rejection for:
  - `encodeDuplicateRequest` / `decodeDuplicateResponse` (including Vietnamese UTF-8, `bitDepth = null -> 16`, offline/completed flag)
  - `encodeSmartMixRequest` / `decodeSmartMixResponse` (including `UNKNOWN_GENRE` skip, `hasSignal`, unknown bucket fallback to `EVENING`, `favCount > 64` rejection)
  - `decodeLrcResponse` (including Vietnamese text, Hangul romanization, `count > 20_000` rejection, truncated string rejection)
  - `encodeQueryRequest` / `decodeQueryResponse` (`null` filters -> `-1`, search blob concatenation, out-of-range index rejection)
- **Full Android Unit Test Suite**: `27 suites, 166 tests, 0 failures, 0 errors, 0 skipped`.

---

## 2. Verified Through Static Analysis Only

### Complete 14-Function JNI Export Matrix
| # | Kotlin Method | Rust Export Symbol | JNI Descriptor | Panic Guard | Null / Error Handling |
| --- | --- | --- | --- | --- | --- |
| 1 | `nativeGetBridgeVersion()` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeGetBridgeVersion` | `()I` | Constant return | Returns `BRIDGE_VERSION = 1` |
| 2 | `nativeInitialize()` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeInitialize` | `()Z` | `guard(JNI_FALSE)` | Sets `INITIALIZED = true` (`Release`) |
| 3 | `nativeCreateEqProcessor()` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeCreateEqProcessor` | `()J` | `guard(-1)` | Returns monotonic `AtomicI64` handle ID (`>= 1`) |
| 4 | `nativeConfigureEqProcessor(handle, sr, ch)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeConfigureEqProcessor` | `(JII)Z` | `guard(JNI_FALSE)` | Checks handle lookup + mutex lock; clamps `sr >= 8000`, `ch in 1..16` |
| 5 | `nativeFlushEqProcessor(handle)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeFlushEqProcessor` | `(J)Z` | `guard(JNI_FALSE)` | Checks handle lookup + mutex lock |
| 6 | `nativeUpdateEqSettings(...)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeUpdateEqSettings` | `(JZ[FFZZF)Z` | `guard(JNI_FALSE)` | Clamps array length to `BAND_COUNT` (10); `get_float_array_region` handles error |
| 7 | `nativeProcessPcm16Direct(handle, buf, off, len)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeProcessPcm16Direct` | `(JLjava/nio/ByteBuffer;II)I` | `guard(-1)` | Checks `isDirect`, `off >= 0`, `len > 0`, `checked_add`, non-null ptr, `end <= cap` |
| 8 | `nativeReleaseEqProcessor(handle)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeReleaseEqProcessor` | `(J)Z` | `guard(JNI_FALSE)` | Removes handle from `HashMap` registry; returns `false` if already released |
| 9 | `nativeComputeSha256File(path)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeComputeSha256File` | `(Ljava/lang/String;)Ljava/lang/String;` | `guard(null)` | `get_string` + `to_string_lossy()`; Kotlin checks `length == 64` |
| 10 | `nativeFindDuplicates(payload)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeFindDuplicates` | `([B)[B` | `guard(null)` | `convert_byte_array` + strict `BinReader` decode; returns `null` on error |
| 11 | `nativePlanSmartMix(payload)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativePlanSmartMix` | `([B)[B` | `guard(null)` | `convert_byte_array` + strict `BinReader` decode; returns `null` on error |
| 12 | `nativeParseLrc(lrcContent)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeParseLrc` | `(Ljava/lang/String;)[B` | `guard(null)` | Kotlin skips blank input; Rust uses `to_string_lossy()` |
| 13 | `nativeQueryTracks(payload)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeQueryTracks` | `([B)[B` | `guard(null)` | `convert_byte_array` + strict `BinReader` decode; returns `null` on error |
| 14 | `nativeAnalyzeAudioHeaders(path)` | `Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_nativeAnalyzeAudioHeaders` | `(Ljava/lang/String;)[F` | `guard(null)` | Returns `[hasRg, rgDb, bpm as f32]`; `bpm` is `0` or `40..=260` (exact in `f32`) |

### Memory Ownership, UTF-8, Thread Safety & ProGuard/R8
- **Ownership**: No raw C pointers cross JNI. EQ processors live inside `Arc<Mutex<BiquadEqProcessorCore>>` stored in a static `OnceLock<Mutex<HashMap<i64, ...>>>` keyed by monotonic `AtomicI64` handles. `BiquadEqAudioProcessor` stores the handle in `AtomicLong` guarded by `nativeHandleLock` and releases on `onReset()` / `releaseNative()`.
- **UTF-8 Conversion**: `jni-rs` `get_string()` converts JVM Modified UTF-8 to Rust strings safely via `to_string_lossy()`. Binary wire codecs use explicit length-prefixed standard UTF-8 (`StandardCharsets.UTF_8` ↔ `String::from_utf8`).
- **Unsafe Block Audit**: Only 1 `unsafe` block exists (`rust-core/src/bridge/jni_bridge.rs:336`, `slice::from_raw_parts_mut(ptr.add(off), len)`), guarded by `off.checked_add(len)` and `end <= cap`. Callers only pass writable direct buffers allocated by ExoPlayer's `BaseAudioProcessor.replaceOutputBuffer`.
- **Exception Containment**: Every export returning a computed value is wrapped in `catch_unwind(AssertUnwindSafe(...))` returning a safe typed default (`JNI_FALSE`, `-1`, or `null_mut()`). Kotlin wrappers additionally wrap native calls in `runCatching`.
- **ProGuard / R8 Keep Rules (`app/proguard-rules.pro:18-24`)**: Keeps `com.laughing.musicplayer.nativebridge.RustCoreBridge` `native <methods>` and `public static ** INSTANCE`, plus all `native <methods>` in `com.laughing.musicplayer.nativebridge.**`. Production default remains `isMinifyEnabled = false`.
- **Lifecycle Note**: `nativeInitialize()` sets `INITIALIZED`, which is never read; there is no `nativeShutdown()` method (acceptable because the stateless functions and handle-based EQ processors release deterministically).
- **Zero-Length Edge Case**: In `nativeProcessPcm16Direct`, `byte_offset >= 0 && byte_length == 0` returns `0` before checking handle validity (Kotlin already guards `handle > 0L` and `validBytes > 0`).
- **Other Native Libraries**: `TelegramCore.kt:95` loads prebuilt `libtdjni.so` (`tdlib-android:1.8.56`), verified present in `app-debug.apk`.

---

## 3. Not Executed Due to Environment Limitations

- **Real Runtime JNI Invocation**: `libmusicplayer_core.so` cannot be compiled or loaded on this `x86_64` JVM container (no `rustc`, `cargo`, `cargo-ndk`, or Android NDK).
- **Binary `.dynsym` Export Check**: `llvm-readelf` / `readelf` are absent locally; automated `.dynsym` verification for all 14 symbols is now enforced in `.github/workflows/build-apk.yml`.
- **Live Kotlin ↔ Rust Cross-Engine Execution Parity**: Comparing actual Rust outputs against Kotlin fallback outputs on identical inputs requires either `cargo test` (for Rust-side unit tests) or an `arm64-v8a` Android runtime.

---

## 4. Remaining Manual Device Checks

- Confirm all 14 JNI exports resolve cleanly without `UnsatisfiedLinkError` when exercising every feature on a real `arm64-v8a` device:
  - EQ toggle/preset/band gain/flush/track change (tests #3–#8)
  - Duplicate scanner on local files (tests #9–#10)
  - AI Smart Mix generation (test #11)
  - Lyrics `.lrc` loading including Hangul/Japanese lines (test #12)
  - Library search with Vietnamese diacritics (test #13)
  - ReplayGain/BPM header extraction (test #14)
- Confirm zero native crashes during rapid track switching and dual-player crossfade teardown.
