# Music Player — Rust-First Migration Roadmap

**Repository**: `Musicplayer-Rust` (`com.laughing.musicplayer`)  
**Rollout Policy**: Incremental, reversible, Kotlin fallback preserved at every phase, `ExoPlayer` default until Rust Engine verification passes.

---

## Phase 0 — Audits & Architecture Blueprint *(Complete)*
- `RUST_MIGRATION_AUDIT.md` — Subsystem inventory & Class A/B/C/D ownership matrix.
- `AUDIO_ENGINE_ARCHITECTURE.md` — Oboe (`AAudio` + `OpenSL ES`), Symphonia + `MediaCodec` PCM fallback, dual-deck SPSC lock-free architecture, Media3 bridge.
- `ANDROID_PERFORMANCE_AUDIT.md` — Compose stability, `contentType`, off-main-thread library search/filter, `NowPlayingSheet` subscription scoping, image decode sizing.
- `GITHUB_ACTIONS_AUDIT.md` — Split `rust-tests.yml`, `android-build.yml`, `release.yml` + native `.so` APK verification.
- `MIGRATION_ROADMAP.md` — This phased execution & verification plan.

---

## Phase 1 — Rust Audio Foundation & Oboe Output Integration
- **Rust (`rust-core/src/audio/`)**:
  - `format.rs` (sample rate, channel count, PCM f32/i16 frame geometry)
  - `buffering.rs` (lock-free SPSC ring buffer using `AtomicUsize` Acquire/Release, zero mutex/alloc on consumer)
  - `resampler.rs` (linear + Hermite interpolation resampler for sample-rate conversion)
  - `volume.rs` & `limiter.rs` (smoothed gain ramp + soft-clipping peak guard)
  - `dsp/replay_gain.rs` + existing `eq.rs` (10-band Biquad EQ shared across decks)
  - `output.rs` + `rust-core/native/android_audio_out.cpp` (self-contained Oboe-compatible `AAudio` dynamic API 27+ + `OpenSL ES` API 24–26 fallback C++ driver, compiled on `target_os = "android"` only; `MockAudioSink` for host unit tests)
  - `bridge/handles.rs` & `bridge/jni_bridge.rs` (session handle registry + `catch_unwind` exports)
- **Kotlin**:
  - `AudioEngineMode` (`EXOPLAYER` default / `RUST_ENGINE`) persisted in `SettingsDataStore`
  - `PlaybackEngineBackend` abstraction + `RustAudioEngineBackend` + `RustMedia3PlayerAdapter`
  - Settings UI toggle & native diagnostic status indicator in `SettingsAndToolsScreens.kt`
- **Verification Gate**: Rust unit tests for SPSC ring, resampler, limiter, EQ parity; JVM/Robolectric tests for `SettingsDataStore` preference & fallback when native library is absent.

---

## Phase 2 — Local Playback & Hybrid Decoder Pipeline (Symphonia + `MediaCodec` Fallback)
- **Rust**: `codecs/symphonia_decoder.rs` (`mp3`, `flac`, `wav`, `ogg`/`vorbis`, baseline `isomp4`/`aac` via Symphonia), `decoder.rs`, `source.rs`.
- **Kotlin**: `MediaCodecPcmBridge` using `MediaExtractor` + `MediaCodec` for Opus, HE-AAC, ALAC, APE, and Symphonia fallback formats, streaming PCM16 DirectByteBuffers into Rust deck ring buffers.
- **Verification Gate**: Rust decoder tests on generated WAV/PCM frames + invalid header safety; Kotlin `MediaCodecPcmBridge` state/fallback unit tests.

---

## Phase 3 — Dual Deck, Equal-Power Crossfade & Gapless Engine
- **Rust**: `deck.rs`, `crossfade.rs` (`cos`/`sin` equal-power curves for `0s`/`2s`/`4s`/`6s`/`0-12s`), `gapless.rs`, `mixer.rs`, `session.rs`, `engine.rs`.
- **Kotlin**: Integration inside `DualPlayerCrossfadeController` + `MusicLibraryService` (`LyricsForwardingPlayer` works transparently over `RustMedia3PlayerAdapter`).
- **Verification Gate**: Rust mixer tests verifying equal-power energy sum, zero-gap continuity, independent Deck A/B EQ & ReplayGain, seek/pause/resume state transitions.

---

## Phase 4 — Streaming Source Adapters (Telegram, YouTube, Local SAF)
- **Kotlin → Rust Stream Feeders (`RustStreamFeeder.kt`)**:
  - Local `File` & SAF `ContentResolver.openAssetFileDescriptor` range-capable stream reader.
  - Telegram `tg://` bounded reader backed by `TelegramFileResolver` + `TelegramCore` chunk windowing.
  - YouTube HTTP range reader backed by `NetworkProxyManager.getStreamHttpClient()`, `YouTubeSessionCookieManager`, and expiry refresh callback.
- **Verification Gate**: Non-blocking buffer underrun recovery tests, cancellation on rapid skip, no deadlocks across rapid track switches.

---

## Phase 5 — Expanded Rust Processing Core (`lyrics`, `library/query`, `library/metadata`)
- **Rust**:
  - `lyrics/mod.rs`: Single-pass `.lrc` parser + Hangul/Kana romanization + sorted timestamp lookup.
  - `library/query.rs`: Batch Vietnamese-normalized search, source/genre filtering, Artist/Album grouping.
  - `library/metadata.rs`: Fast FLAC `VORBIS_COMMENT`, ID3v2 `TBPM`/`TXXX`, and Ogg `OpusTags` ReplayGain/BPM tag parser.
- **Kotlin**: Wire codecs in `RustBridgePayloads` + graceful Kotlin parity fallbacks in `LyricsEngine`, `MusicPlayerViewModel`, and `ReplayGainExtractor`.
- **Verification Gate**: Parity tests comparing Rust wire output vs Kotlin output on Vietnamese strings, LRC timestamps, and ID3/FLAC/Opus headers.

---

## Phase 6 — Jetpack Compose Smoothness & Frame-Pacing Optimization
- Compose Compiler Stability Configuration + `@Immutable` state models.
- Offload `LibraryScreen` synchronous filtering (`sourceTracks`, `localFilteredTracks`, drill-downs) off composition onto `Dispatchers.Default` in `MusicPlayerViewModel`.
- Isolate `NowPlayingSheet` from `allTracks` broad emissions.
- Add `contentType` across heterogeneous `LazyColumn` / `LazyRow` lists and size `ArtworkImage` thumbnails (`160px` for list rows).
- Add `androidx.profileinstaller` (if policy-approved via `dependency-advisor`) and document Macrobenchmark / Perfetto verification.

---

## Phase 7 — Split GitHub Actions Workflows, Documentation & Final Verification
- Split workflows into `.github/workflows/rust-tests.yml`, `.github/workflows/android-build.yml`, and `.github/workflows/release.yml` (removing legacy overlapping `main.yml` / `build-apk.yml`).
- Update `README.md`, `ARCHITECTURE.md`, `RUST_MIGRATION.md`, `PERFORMANCE_BENCHMARKS.md`, and `GITHUB_ACTIONS.md`.
- Run `./gradlew :app:testDebugUnitTest` and `compile_applet`.
