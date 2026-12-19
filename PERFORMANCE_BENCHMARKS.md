# Performance Benchmarks & Measurement Methodology

> **Important Note on Environment & Honesty of Measurements**:  
> The AI Studio Linux build container does not pre-install `rustc`, `cargo`, or the Android NDK toolchain (`ndk/`). Therefore:
> - **Section 1** records **actual measured JVM baselines** collected directly from running our benchmark tests inside `./gradlew :app:testDebugUnitTest` in this environment.
> - **Section 2** documents the exact **Rust Criterion & Android on-device (`arm64-v8a`) benchmark suite** added to `rust-core/benches/core_benchmarks.rs` (to be executed on CI / local workstation with Rust + NDK installed). **No unmeasured Rust ARM64 timings are estimated or fabricated here.**

---

## 1. Verified JVM Kotlin Baselines (Measured in Build Container)

**Test Harness**: `RustHybridBridgeAndCodecTest.measureJvmKotlinBaselinesForHybridModules` & `RustHybridFallbackRobolectricTest.measureAiSmartMixKotlinAndPayloadEncodeBaselines`  
**Command**:
```bash
./gradlew :app:testDebugUnitTest \
  --tests "com.laughing.musicplayer.RustHybridBridgeAndCodecTest" \
  --tests "com.laughing.musicplayer.RustHybridFallbackRobolectricTest" --info
```

### Measured Results

| Workload | Kotlin Baseline (Measured) | JNI Wire Encode Overhead (Measured) | Optimization Target in Rust |
| :--- | :--- | :--- | :--- |
| **10-Band Biquad EQ (`48 kHz` stereo, `1024` frames / buffer)** | **279.56 µs / buffer** | N/A (`DirectByteBuffer` in-place) | Eliminates per-sample `Double[][]` array-of-arrays indirection, bounds checks, and `ByteBuffer.short` boxing overhead on ART |
| **10-Band Biquad EQ (`48 kHz` stereo, `4096` frames / buffer)** | **646.39 µs / buffer** | N/A (`DirectByteBuffer` in-place) | Sustained LLVM vector/unrolled DF-I loop over flat contiguous channel delay lines (`x1`, `x2`, `y1`, `y2`) |
| **Duplicate Detector (`500` tracks)** | **6.77 ms / call** | **3.39 ms / call** | Eliminates per-track `Regex` + `Normalizer.normalize(NFD)` allocations on heap |
| **Duplicate Detector (`2,500` tracks)** | **42.07 ms / call** | **9.01 ms / call** | Eliminates GC pressure during library-wide scans; keeps UI thread free |
| **AI Smart Mix Planner (`500` tracks, offline discovery)** | **130.97 ms / call** | **2.51 ms / call** *(encode ~1.9% of Kotlin compute)* | Replaces hundreds of temporary keyword/artist map & `List<String>` allocations per track with static slice scanning |
| **AI Smart Mix Planner (`2,500` tracks, offline discovery)** | **618.95 ms / call** | **4.27 ms / call** *(encode ~0.69% of Kotlin compute)* | **Primary batch win**: serialization is < 4.5 ms vs ~619 ms Kotlin execution on JVM |

### Key Empirical Takeaway
On 2,500 tracks, serializing track metadata + behavioral signals into `RustBridgePayloads`'s compact little-endian binary format takes **4.27 ms** (~**0.69%** of Kotlin's **618.95 ms** Smart Mix compute time). This confirms that the batch binary JNI strategy avoids FFI chatty-call overhead and creates substantial headroom for Rust execution on-device.

---

## 2. Native Rust Benchmark Suite (`rust-core/benches/core_benchmarks.rs`)

Criterion benchmarks are pre-configured in `rust-core/benches/core_benchmarks.rs` covering the exact same input sizes:

1. `audio_dsp_biquad_eq/stereo_pcm16/{1024,4096}` — `BiquadEqProcessorCore::process_pcm16_le_in_place` at 48 kHz stereo with all 10 bands + preamp + ReplayGain + soft clipping enabled.
2. `library_duplicate_detector/find_duplicates/{500,2500}` — `find_duplicates` across 500 and 2,500 synthetic tracks with Vietnamese titles and mixed audio formats.
3. `smart_mix_scoring/plan_smart_mix/{500,2500}` — `plan_smart_mix` across 500 and 2,500 tracks with artist/keyword affinities, time-of-day genres, and skip signals.

### Running Native Benchmarks Locally (Host or `arm64-v8a` Android Device)
```bash
# Host Criterion benchmarks (Linux / macOS / Windows)
cd rust-core
cargo bench

# Cross-compile unit tests & release shared library for arm64-v8a
cargo ndk -t arm64-v8a -p 24 -o ../app/build/generated/rustJniLibs build --release
```

### Suggested Physical Device Verification (ART vs Rust `.so` via `adb`)
On an `arm64-v8a` device running the debug build built with `-PrequireRustNative=true`:
1. Confirm `ActivityLogger` (`Cài đặt > Nhật ký hoạt động`) logs:
   `Rust Core native engine initialized (Rust Native (v1))`
2. Profile audio thread CPU & frame timing via Android Studio Profiler (`Simpleperf` CPU trace) during dual-player crossfade (`playerA` + `playerB` active simultaneously with `BASS_BOOST` EQ).
3. Compare Smart Mix refresh latency and heap allocations in `AiSmartMixEngine` against `RustCoreBridge.setForceFallbackForTest(true)` in debug builds.

---

## 3. Unverified Physical-Device Metrics Status

> **Status: NOT VERIFIED ON PHYSICAL DEVICE / IN THIS CONTAINER**
- Cold/warm startup latency, Compose scroll frame times/jank, heap/PSS RAM usage on 2–4 GB RAM devices, and screen-off battery drain have **not** been measured on physical Android hardware.
- Native `arm64-v8a` `libmusicplayer_core.so` compilation and `cargo test` are **not** run in this container (`rustc`, `cargo`, `cargo-ndk`, and Android NDK are absent) and are executed by `.github/workflows/build-apk.yml`.
