# Music Player (Android)

> **Personal Offline-First & Cloud-Backed Android Music Player**  
> Built with Kotlin + Lean Rust Utility Core (`arm64-v8a`), Jetpack Compose (Material 3), Media3 / ExoPlayer (dual-player crossfade), Room (schema v6), TDLib, and NewPipeExtractor — featuring a Vietnamese-localized (`vi-VN`) Apple Music & Liquid Glass interface.

---

## 1. Project Overview

**Music Player** is an Android audio player application (`com.laughing.musicplayer`) designed around personal music libraries across three integrated sources:

- **Telegram (Personal Account via TDLib)**: Stream and download audio files (`FLAC`, `MP3`, `M4A`, `ALAC`, `WAV`, `OGG`, `OPUS`, `AAC`, `APE`) from personal Telegram chats, groups, channels, and **Forum Topics** (mapped like artists/collections).
- **YouTube (Audio-Only via NewPipeExtractor `ServiceList.YouTube` + Optional WebView Cookie Session)**: Search regular YouTube tracks, channels, and playlists, explore mood/genre shelves, stream audio-only (`OPUS` first, `M4A` fallback — no video playback), auto-expand continuous "Up Next" queues, cache streams temporarily, and download tracks offline via WorkManager.
- **Local / Offline Device Library**: Index tracks from Android `MediaStore`, `/sdcard/Music/Musicplayer/`, `/sdcard/Music Player/YouTube/`, or any user-chosen folder via Storage Access Framework (`SAF`), and edit embedded audio tags (`MP3`, `FLAC`, `M4A`).

### Verified Core Capabilities vs. Platform / Optional Behavior

- **Verified Core Features**: Media3/ExoPlayer **sole playback engine** with dual-player crossfade (`OFF`/`2s`/`4s`/`6s`), **Advanced Queue Management** (drag reorder, swipe-to-dismiss with Undo, multi-select batch actions, clear upcoming, collapsible history, DataStore queue ID persistence), **Immersive Full-Screen Player** (header toggle inside Now Playing, vinyl mode, auto-hiding controls, swipe-down dismiss, Artwork/Lyrics/Queue pager), **Customizable Home & Layout** (`AppLayoutConfig` in DataStore with live preview & reset), **Album Artwork Manager** (MusicBrainz + Cover Art Archive search, local/embedded discovery, zero-permission `PickVisualMedia`, app cache default + explicit-confirmation MP3/FLAC/M4A tag embed), 10-band Biquad Equalizer (isolated `eqProcessorA`/`eqProcessorB` across crossfade slots + `tanh` soft-clipping limiter), ReplayGain & BPM extraction (with lean Rust header parsing fallback), synced `.lrc` & LRCLIB lyrics with Hangul/Hiragana romanization, offloaded Vietnamese library query filtering, local on-device AI Smart Mix (`AiSmartMixEngine`), full User Playlist CRUD + M3U import/export, smart playlists, duplicate detector, LRU stream cache manager, async activity logger, startup/hot-path Baseline Profile (`androidx.profileinstaller:1.4.1`), 3 themes (`Light`, `Dark OLED`, `Liquid Glass`), adaptive `NavigationBar` / `NavigationRail`, and Car Mode UI.
- **Platform-Specific / Optional Integrations**:
  - **Telegram TDLib (`arm64-v8a` only)**: Native `libtdjni.so` is filtered to `arm64-v8a` in `app/build.gradle.kts`; non-ARM64 emulators/devices do not load TDLib. `TelegramRateLimiter` is wired into TDLib components for per-account flood-wait cooldowns and circuit-breaking.
  - **Chromecast (`CastPlaybackCoordinator`)**: Uses Media3 `CastPlayer` + `MediaRouter` dynamically when Google Play Services Cast framework is available; falls back to enumerating local audio output routes and launching Android's system output switcher / Bluetooth settings.
  - **Android Auto & Google Assistant Voice (`MusicLibraryService`, `VoicePlaybackResolver`)**: Exposes a `MediaLibraryService` browse tree (`Library`, `Playlists`, `Artists`, `Albums`, `Favorites`, `Queue`, paginated children, `onPlaybackResumption`), full `MediaSession` transport/seek/shuffle/repeat sync (`DualPlayerCrossfadeController`), `MEDIA_PLAY_FROM_SEARCH` handling (`MainActivity` & `MediaSession` search extras prioritizing Offline → Telegram → YouTube), live YouTube stream URL resolution in `onAddMediaItems()`, and lock-screen live lyric subtitles.
  - **Home Screen Widgets (`Glance`)**: `MiniPlayerGlanceWidget` and `LiquidGlassPlaylistGlanceWidget` using Jetpack Glance with bounded remote artwork disk caching (`WidgetStateManager`).

---

## 2. Features

### Interface & Experience
- **Apple Music-Inspired Adaptive UI (`vi-VN`)**: Switches automatically between a bottom `NavigationBar` (`< 600.dp`), a labeled `NavigationRail` on tablet portrait (`>= 600.dp`), and an **icon-only `56.dp` left `NavigationRail`** in landscape with `48.dp` touch targets, TalkBack semantics, safe-area window insets, `AutoCollapsingVinylMiniPlayer` with dynamic `LocalMiniPlayerBottomClearance`, compact landscape headers/filter strips/song rows across `LibraryScreen`, `ListenNowScreen`, and `SearchScreen`, and a responsive `NowPlayingSheet` (single-column in portrait, two-column split with dynamic artwork/lyrics left and scrollable controls right in landscape).
- **Adaptive UI, Auto-Collapsing Vinyl Mini Player & Explore Density**:
  - **Auto-Collapsing Rotating Vinyl Mini Player (`Bottom-Right FAB`)**:
    - *Context-Aware Collapse*: Displays the horizontal mini player bar when a new track starts (when not mid-scroll) or when expanded by the user, and smoothly morphs into a circular **`54.dp` floating vinyl disc** anchored in the bottom-right corner across both Portrait and Landscape after **3.5 seconds of inactivity** or immediately upon scrolling track lists.
    - *Continuous Artwork Rotation*: Spins circular album artwork smoothly while `isPlaying == true` using `Animatable` with exact pause-angle preservation (freezing without snapping back to `0°`), framed by a frosted vinyl rim and circular playback progress ring (honoring system Reduced Motion accessibility settings).
    - *Two-Step Interaction & Dynamic Clearance*: First tap on the collapsed vinyl disc expands it back into the mini player bar (restarting the 3.5s countdown); second tap on the expanded bar or swiping up opens `NowPlayingSheet`. Scrollable lists dynamically reserve safe bottom clearance via `LocalMiniPlayerBottomClearance` so final track actions remain unobstructed, and the overlay hides cleanly while the soft IME keyboard is open.
  - **Pinned Compact Explore Header & Horizontal Source Filters (`SearchScreen`)**:
    - Consolidates the header and slim `~42.dp` search bar (`Offline`, `Telegram`, `YouTube Music`, Vietnamese diacritic-insensitive search) pinned above the scrollable list—arranging title, search field, and action controls on a single row in landscape.
    - Renders a pinned **`~30.dp` horizontally scrollable `LazyRow` source filter strip** (`Tất cả`, `Thư viện Offline`, `Telegram`, `YouTube Music`) directly beneath the search bar so additional sources scale cleanly without multi-line chip wrapping.
  - **Landscape `56.dp` Icon-Only Rail & High-Density Track Rows**:
    - Uses an icon-only `56.dp` left `NavigationRail` on wide landscape viewports (`>= 600.dp && width > height`), freeing horizontal space for track titles while keeping the portrait bottom `NavigationBar` unchanged.
    - Renders compact `TrackRowItem` rows at **`52–56.dp` height** (`40.dp` artwork, single-line title, single-line `Artist • Format • Sample Rate • Bitrate` metadata, and `48.dp` favorite/overflow touch targets).
- **Unified Search History & Online Autocomplete (`SearchScreen`, `SettingsDataStore`)**: Persists submitted search queries locally in DataStore (case-insensitive deduplication, newest first, max 20 entries, single-item delete & Clear All) displayed inline when the query is blank, and fetches debounced (~250ms) live query suggestions from NewPipe's `SuggestionExtractor` while typing (`>= 2` characters) without polluting search history with raw typing or temporary autocomplete lists.
- **3 Visual Themes**:
  - **Light**: Clean light surface with `#FA243C` accent.
  - **Dark OLED**: True black (`#000000`) & `#1C1C1E` cards.
  - **Liquid Glass**: Extracts dynamic accent/gradient palettes from track artwork using `androidx.palette` and renders frosted translucent surfaces (`ArtworkEffectsCache`).
- **Car Mode (`CarModeScreen`)**: Large touch-target playback controls with oversized artwork, queue navigation, and quick Sleep Timer/Shuffle/Repeat controls.

### Multi-Source Discovery & Playback
- **Telegram Source (`TelegramCore`, `TelegramChatBrowser`, `TelegramMessageScanner`)**:
  - Multi-account slot support (`SecureCredentialStore`), phone + OTP + 2FA login, strictly read-only client policy (does not send messages or mutate chats).
  - Supports private chats, Saved Messages, basic groups, supergroups, channels, and **Forum Topics**.
  - Progressive audio streaming via custom `tg://` `DataSource` (`TelegramAudioDataSource`) and Room delta sync checkpoints (`SyncCheckpointEntity`).
- **Regular YouTube Audio-Only Source (`YouTubeMusicRepository`)**:
  - Live NewPipeExtractor (`ServiceList.YouTube`) search across regular YouTube videos, `channels`, and `playlists` with continuation-page pagination collecting up to **50 unique** results per search (retaining earlier pages if a later continuation page fails), plus debounced `SuggestionExtractor` autocomplete, `YouTubePlaylistDetailScreen`, and mood/trending browse shelves.
  - Optional Google/YouTube WebView login (`YouTubeAuthScreen`) with encrypted cookie persistence (`YouTubeSessionCookieManager`).
  - Automatic continuous "Up Next" queue for any YouTube track played outside an explicit playlist (fetching watch-page related streams, related Mix playlists, and diversified regular YouTube queries with session-wide deduplication), **Opus-first / M4A fallback** audio-only stream selection, and deterministic `RepeatMode.OFF` library fallback (**Local Offline first, then Telegram**) when online recommendations are exhausted or unavailable.
- **Offline & Local Scanning (`OfflineMusicRepository`)**:
  - Dual-mode scanner (`LocalMusicScannerSheet`): full-device `MediaStore` scan + recursive SAF `DocumentFile` folder scan.
  - Reconciles deleted local files (`@Transaction` track + playlist-ref pruning) while preserving SAF `content://` entries on `SecurityException` and leaving cloud tracks untouched.
  - Deterministic IDs (`local_<uri>`) preserving user favorites, play counts, and manual genres across rescans, with Vietnamese diacritic-insensitive search normalization (`VietnameseTextNormalizer`).

### Audio Engine, DSP & Now Playing Suite
- **Dual-Player Crossfade (`DualPlayerCrossfadeController`)**: `Application`-scoped controller (`AppContainer`) managing `playerA` and lazy `playerB` `ExoPlayer` instances with equal-power (`cos`/`sin`) volume curves (`OFF`, `2s`, `4s`, `6s`); `MusicPlayerViewModel.onCleared()` cancels UI collectors without tearing down background playback.
- **10-Band Biquad EQ & Loudness (`BiquadEqAudioProcessor`, `ReplayGainExtractor`)**:
  - Dedicated `eqProcessorA` and `eqProcessorB` filter instances (`31 Hz – 16 kHz` peaking EQ bands, `-12..+12 dB` preamp, 9 presets, Auto-EQ by 13 genres, `ENCODING_PCM_16BIT` processing, `tanh` soft-clipping limiter) preventing filter state corruption during overlapping crossfades.
  - ReplayGain/EBU R128 loudness normalization (`ID3v2` `TXXX`/`TBPM` & FLAC `VORBIS_COMMENT`).
- **Lyrics (`LyricsEngine`)**: Reads sidecar/app-managed `.lrc` files, searches [LRCLIB](https://lrclib.net), adjusts lyric offset (`±0.5s`), displays active synced lines on lock-screen media notifications, and romanizes Hangul/Hiragana.
- **Now Playing `•••` Overflow Controls & New Suite Features**:
  - **Advanced Queue Management (`AdvancedQueueSheet`)**: Drag-and-drop reorder with TalkBack move up/down actions, swipe-to-dismiss with inline Undo banner, multi-select batch Favorite / Add to Playlist / Remove, Clear Upcoming, collapsible history, and crossfade-safe mutations backed by compact DataStore track ID persistence (`MAX_SAVED_QUEUE_IDS = 200`, zero Room schema changes).
  - **Immersive Full-Screen Player (`ImmersivePlayerOverlay`)**: Optional toggle button inside the `NowPlayingSheet` header; reuses pre-blurred `ArtworkEffectsCache` backdrop, gates vinyl rotation on playback/lifecycle/Reduced Motion, auto-hides chrome while playing, supports vertical swipe-down dismiss and portrait/landscape split layout, and provides a 3-pane `HorizontalPager` (*Bìa nhạc* / tap-to-seek *Lời nhạc* / embedded dark-backdrop *Hàng đợi*).
  - **Customizable Home & Layout (`LayoutCustomizationScreen`, `AppLayoutConfig`)**: Reorder/toggle Home sections, Library categories (`ALL_SONGS` locked), bottom nav tabs (`Listen Now`, `Library`, and `Settings` mandatory), optional Now Playing buttons, compact/comfortable density, list/grid style, live preview card, and one-tap reset in DataStore.
  - **Album Artwork Manager (`AlbumArtworkManager`, `AlbumArtworkManagerSheet`)**: Rate-limited MusicBrainz WS/2 + Cover Art Archive search (proxy-aware OkHttp, `1100ms` spacing, LRU cache), local/embedded candidate discovery, zero-permission `ActivityResultContracts.PickVisualMedia` picker, app cover cache storage by default, optional explicit-confirmation MP3/FLAC/M4A tag embedding (`SafeArtworkEmbedder` temp-file atomic swap), cache invalidation, restore, and remove.
  - **Sleep Timer**: Presets (`15m`, `30m`, `45m`, `1h`, `End of track`), custom minutes or track count, and optional 30-second quadratic fade-out.
  - **Sleep Mode Calm Lock**: Dims Now Playing with a 1.5s hold-to-unlock overlay to prevent accidental touches.
  - **Technical Track Info (`TrackMetadataInspector`)**: Codec, bitrate, sample rate, channel count, file size, and path.
  - **Offline Audio Tag Editor (`AudioTagEditor`)**: Edits title, artist, album, album artist, genre, and year in `MP3` (ID3v2.3 UTF-16), `FLAC` (VorbisComment), and `M4A` (`moov/udta/meta/ilst` atoms with `stco`/`co64` offset rewriting), with SAF write-through and `RecoverableSecurityException` handling.

### Library Intelligence & Utilities
- **On-Device AI Smart Mix (`AiSmartMixEngine`) & Personalization Reset**: Scores local tracks (and optional YouTube discovery when enabled) using time-of-day listening buckets, artist/keyword affinity, completion rate, and early-skip penalties stored in `ListeningBehaviorStore`. Includes **Đặt lại đề xuất & lịch sử nghe** in *Cài đặt > Nhạc và phát lại* (with confirmation dialog) to clear listening history, track play counts, behavioral signals, auto-generated `isSmartMix` mixes, and in-memory YouTube related caches while preserving Favorites, user playlists, local files, accounts, and audio settings.
- **Smart Playlists (`PlaylistAndSmartMixManager`)**: *Recently Added*, *Not Played in 30 Days*, *Most Played This Month*, *High Energy (>=130 BPM)*, and genre playlists.
- **User Playlists & M3U Import/Export**: Create, rename, delete, reorder, add/remove tracks via `LibraryScreen` & `AddToPlaylistDialog`, view playlist detail headers/tracklists, prevent duplicate entries, perform atomic `@Transaction` Room cleanup, and import/export `.m3u` files.
- **Duplicate Detector (`DuplicateDetector`)**: Groups duplicate tracks by normalized title/artist/duration while separating remixes/covers, recommending the highest-quality format (`FLAC > ALAC > WAV > APE > OPUS > M4A > AAC > MP3 > OGG`).
- **Network Proxy (`NetworkProxyManager`)**: Supports `DIRECT`, `HTTP`, and `SOCKS5` proxy configuration across OkHttp API/download/lyrics requests and ExoPlayer `OkHttpDataSource` HTTP streaming, with capped HTTP 407 retries and scoped SOCKS5 authenticator cleanup.

---

## 3. Screenshots / UI Preview

> Add captured emulator or physical-device screenshots under `docs/screenshots/` before publishing on GitHub.

| Listen Now (Liquid Glass) | Library (`Telegram \| YouTube Music \| Offline`) | Now Playing & Synced Lyrics |
| :---: | :---: | :---: |
| ![Listen Now](docs/screenshots/listen_now.png) | ![Library](docs/screenshots/library.png) | ![Now Playing](docs/screenshots/now_playing.png) |

| 10-Band Equalizer | Telegram Sources & Forum Topics | Settings & Downloads Manager |
| :---: | :---: | :---: |
| ![Equalizer](docs/screenshots/equalizer.png) | ![Telegram Sources](docs/screenshots/telegram_sources.png) | ![Settings](docs/screenshots/settings.png) |

---

## 4. Technology Stack

All versions below are verified against `gradle/libs.versions.toml` and `app/build.gradle.kts`:

| Category | Technology / Library | Version |
| :--- | :--- | :--- |
| **Language** | Kotlin (with `kotlinx-coroutines`, `kotlinx-serialization-json`) | `2.2.10` / Coroutines `1.10.2` / Serialization `1.8.0` |
| **Build System** | Android Gradle Plugin (AGP) + Gradle + KSP + Secrets Plugin | AGP `9.1.1` / Gradle `9.3.1` / KSP `2.3.5` / Secrets `2.0.1` |
| **SDK Targets** | `minSdk` 24 / `targetSdk` 36 / `compileSdk` 36 (minor 1) | Java 17 + `desugar_jdk_libs_nio` `2.1.4` |
| **UI Framework** | Jetpack Compose BOM, Material 3, Material Icons Extended, Navigation Compose | BOM `2024.09.00` / Navigation `2.8.9` |
| **Widgets** | Jetpack Glance (`glance-appwidget`, `glance-material3`) | `1.1.1` |
| **Audio & Media** | AndroidX Media3 (`exoplayer`, `session`, `ui`, `datasource`, `datasource-okhttp`, `extractor`, `cast`) & `mediarouter` | Media3 `1.11.1` / MediaRouter `1.7.0` |
| **Persistence** | Room (`room-runtime`, `room-ktx`, KSP) & Preferences DataStore | Room `2.7.0` / DataStore `1.1.7` |
| **Background Tasks** | AndroidX WorkManager (`work-runtime-ktx`) | `2.10.0` |
| **Telegram** | TDLib Android (`com.github.tdlibx:td` via JitPack) | `1.8.56` (`arm64-v8a`) |
| **YouTube** | NewPipeExtractor (`com.github.TeamNewPipe:NewPipeExtractor` via JitPack) | `v0.27.0` |
| **Networking & Images** | OkHttp (`okhttp`), Coil (`coil-compose`), Palette (`palette-ktx`) | OkHttp `4.10.0` / Coil `2.7.0` / Palette `1.0.0` |
| **Testing** | JUnit4, Robolectric, AndroidX Compose UI Test, Coroutines Test | JUnit `4.13.2` / Robolectric `4.16.1` |
| **Native Rust Core (Lean)** | Rust crate (`rust-core`, `musicplayer_core` `v0.2.0`), Direct JNI + `DirectByteBuffer`, `sha2 0.10`, `unicode-normalization 0.1` | Rust `2021` / `jni 0.21` (`arm64-v8a`, Kotlin fallback; utility & optional EQ DSP only — playback stays Media3/ExoPlayer) |
| **Performance** | AndroidX Profile Installer + startup/hot-path `baseline-prof.txt` | `profileinstaller 1.4.1` |

See also: [`ARCHITECTURE.md`](ARCHITECTURE.md), [`RUST_MIGRATION.md`](RUST_MIGRATION.md), [`GITHUB_ACTIONS_AUDIT.md`](GITHUB_ACTIONS_AUDIT.md), and [`PERFORMANCE_BENCHMARKS.md`](PERFORMANCE_BENCHMARKS.md).

---

## 5. Project Architecture

The app follows a pragmatic **single-module MVVM + Manual Container Dependency Injection (`AppContainer`)** pattern rooted in `MusicPlayerApplication`. `MusicPlayerViewModel` coordinates UI state across screens and delegates to repositories, storage managers, and the singleton `DualPlayerCrossfadeController`.

```mermaid
flowchart TB
    subgraph UI["UI Layer (Jetpack Compose & Glance)"]
        MA[MainActivity + Type-Safe Navigation Compose]
        SCR["Screens: ListenNow / Library / Search / Settings / EQ / CarMode / Auth"]
        NP["NowPlayingSheet + More/Queue/Tag/Cast Sheets"]
        WDG["Glance Widgets: MiniPlayer & LiquidGlassPlaylist"]
    end

    subgraph VM["State Layer"]
        MPVM["MusicPlayerViewModel (StateFlows + UI Actions)"]
        APP["MusicPlayerApplication.AppContainer (Singletons)"]
    end

    subgraph AUDIO["Audio, Media3 & Background Layer"]
        DPC["DualPlayerCrossfadeController (playerA / lazy playerB)"]
        EQ["BiquadEqAudioProcessor (10-Band EQ + Limiter)"]
        MLS["MusicLibraryService (MediaLibraryService + Lock-Screen Lyrics)"]
        CAST["CastPlaybackCoordinator (MediaRouter + CastPlayer)"]
        WKM["YouTubeDownloadWorker (WorkManager Foreground DataSync)"]
    end

    subgraph DATA["Repositories, Integrations & Persistence"]
        TG["Telegram Stack: TelegramCore (TDLib) / Auth / FileResolver / TelegramAudioDataSource / Scanners"]
        YT["YouTube Stack: YouTubeMusicRepository (NewPipe) / CookieManager / DownloadManager"]
        STG["Storage Stack: OfflineMusicRepository / UnifiedStorageManager / CacheManager / AudioTagEditor"]
        INT["Integrations & Lyrics: AiSmartMixEngine / PlaylistAndSmartMixManager / LyricsEngine / NetworkProxyManager"]
        DB["Persistence: Room (music_player.db v6) / SettingsDataStore / ListeningBehaviorStore / SecureCredentialStore"]
    end

    MA --> SCR
    MA --> NP
    SCR --> MPVM
    NP --> MPVM
    WDG --> APP
    MPVM --> APP
    MPVM --> DPC
    MPVM --> TG
    MPVM --> YT
    MPVM --> STG
    MPVM --> INT
    DPC --> EQ
    DPC --> TG
    DPC --> YT
    DPC --> STG
    MLS --> DPC
    MLS --> INT
    CAST --> DPC
    WKM --> YT
    WKM --> STG
    TG --> DB
    YT --> DB
    STG --> DB
    INT --> DB
```

---

## 6. Project Structure

```text
.
├── .env.example                                   # Telegram API credential keys template
├── .github/workflows/build-apk.yml                # GitHub Actions Rust + APK build workflow
├── build.gradle.kts                               # Root Gradle plugins
├── gradle.properties                              # JVM heap, parallel, nonTransitiveRClass, config cache
├── gradle/libs.versions.toml                      # Centralized dependency & plugin catalog
├── metadata.json                                  # AI Studio metadata descriptor
├── settings.gradle.kts                            # Repositories (google, mavenCentral, jitpack) & :app module
└── app/
    ├── build.gradle.kts                           # App config (SDK 36, arm64-v8a, Secrets plugin, signing)
    ├── proguard-rules.pro                         # ProGuard rules
    └── src/
        ├── androidTest/java/com/laughing/musicplayer/
        │   └── ExampleInstrumentedTest.kt
        ├── test/java/com/laughing/musicplayer/    # Unit & Robolectric test suites (21 files)
        └── main/
            ├── AndroidManifest.xml                # Permissions, services, widgets, FileProvider, Auto/Cast meta
            ├── baseline-prof.txt                  # Startup & hot-path ART Baseline Profile rules
            ├── res/
            │   ├── drawable/                      # Launcher assets, widget icons, default/hero JPEGs
            │   ├── font/                          # be_vietnam_pro.ttf, plus_jakarta_sans.ttf
            │   ├── mipmap-*/                      # Adaptive launcher mipmaps
            │   ├── values/                        # strings.xml, colors.xml, themes.xml
            │   └── xml/                           # automotive_app_desc, backup/extraction rules, file_paths, widget XMLs
            └── java/com/laughing/musicplayer/
                ├── MainActivity.kt                # Single-activity Compose host & type-safe NavHost
                ├── MusicPlayerApplication.kt      # Application + AppContainer manual DI graph & background queue fallback
                ├── audio/                         # Playback, Rust engine adapter, DSP, MediaLibraryService, Locks, Diagnostics, Voice, Cast
                │   ├── BiquadEqAudioProcessor.kt
                │   ├── CastPlaybackCoordinator.kt
                │   ├── DualPlayerCrossfadeController.kt
                │   ├── MediaCodecPcmBridge.kt
                │   ├── MusicLibraryService.kt
                │   ├── PlaybackDiagnostics.kt
                │   ├── PlaybackPowerLockHelper.kt
                │   ├── RustAudioEngineController.kt
                │   ├── RustMedia3PlayerAdapter.kt
                │   ├── RustStreamFeeder.kt
                │   └── VoicePlaybackResolver.kt
                ├── core/
                │   ├── model/MusicModels.kt       # @Immutable domain models, PlaybackEngineMode, AudioQualityDisplay
                │   └── util/                      # Logger (with query-param redaction), format/duplicate/ReplayGain/Vietnamese/KeyStore utils
                ├── data/
                │   ├── local/                     # Room DB (v6), Entities, DAOs, DataStores
                │   ├── storage/                   # UnifiedStorageManager, CacheManager, OfflineRepo, AudioTagEditor
                │   ├── telegram/                  # TDLib core, auth, file resolver, tg:// DataSource, chat/topic scanners
                │   └── youtube/                   # NewPipe repo, CookieManager, DownloadManager, WorkManager worker
                ├── integrations/                  # AiSmartMixEngine, NetworkMonitor, NetworkProxyManager, PlaylistAndSmartMixManager
                ├── lyrics/LyricsEngine.kt         # LRC parser (Rust + Kotlin fallback), local storage, LRCLIB search, romanization
                ├── ui/
                │   ├── components/                # MiniPlayer, TrackRows (decodeSizePx=160), Cast/Scan/More/Permission sheets
                │   ├── screens/                   # All top-level & detail Compose screens (contentType hints, offloaded filtering)
                │   ├── theme/                     # Color, Type, Theme, AppleMotion, ArtworkEffectsCache
                │   └── viewmodel/MusicPlayerViewModel.kt
                ├── nativebridge/                  # RustCoreBridge + little-endian binary wire codecs & RustEngineSnapshot
                └── widget/                        # Glance home widgets, actions, and SharedPreferences state
└── rust-core/                                     # Rust native core crate (cdylib: libmusicplayer_core.so)
    ├── Cargo.toml                                 # symphonia 0.5, jni 0.21, sha2, unicode-normalization, cc 1.2 build-dep
    ├── build.rs                                   # Compiles native/android_audio_out.c for Android targets only
    ├── native/android_audio_out.c                 # AAudio (dlopen, API 27+) + OpenSL ES (minSdk 24) output driver
    ├── benches/core_benchmarks.rs                 # Criterion benchmarks (DSP, DuplicateDetector, SmartMix)
    └── src/
        ├── audio/                                 # engine, deck, mixer, crossfade, gapless, buffering, resampler,
        │   │                                      # limiter, volume, output, session, source, format, eq
        │   ├── codecs/symphonia_decoder.rs        # Pure-Rust Symphonia 0.5 decoder (MP3/FLAC/WAV/OGG/AAC/ISOMP4/PCM)
        │   └── dsp/replay_gain.rs                 # ReplayGain DSP scaling
        ├── bridge/jni_bridge.rs                   # Panic-safe Direct JNI + DirectByteBuffer entry points
        ├── library/                               # Vietnamese NFD, SHA-256, duplicate.rs, query.rs, metadata.rs
        ├── lyrics/mod.rs                          # LRC timestamp parser & Hangul/Hiragana romanization
        └── smart_mix/scoring.rs                   # AiSmartMixEngine scoring & ranking planner
```

### Kotlin + Lean Rust Utility Architecture (`rust-core/` + `nativebridge/`)

CPU- and allocation-sensitive utility kernels and optional PCM16 EQ DSP can execute in the **lean `rust-core` crate (`libmusicplayer_core.so`, `arm64-v8a`)** via **Direct JNI + `DirectByteBuffer`** (`RustCoreBridge`), while **Media3 / ExoPlayer remains the sole audio playback engine** and Android lifecycle, Compose UI, Media3 session hosting, TDLib, NewPipe, Room v6, and SAF stay in Kotlin:

- **Zero-Copy Audio DSP (`BiquadEqAudioProcessor` → `eq.rs`)**: Processes `ENCODING_PCM_16BIT` DirectByteBuffers in place with independent per-instance native handles (`eqProcessorA` / `eqProcessorB`), pre-allocated in-place biquad coefficients, ReplayGain scaling, and `tanh` soft-clipping protection.
- **Batched Utility Kernels (`DuplicateDetector`, `AiSmartMixEngine`, `LyricsEngine`, `ReplayGainExtractor`, `queryTracksWithRustFallback`)**: Uses compact little-endian binary payloads (`RustBridgePayloads`) for Vietnamese NFD normalization, SHA-256 hashing (`64 KB` buffered I/O), duplicate clustering, Smart Mix planning, LRC parsing/romanization, library search/filtering, and audio header ReplayGain/BPM extraction.
- **Automatic Kotlin Runtime Fallback**: `MusicPlayerApplication` initializes `RustCoreBridge` lazily/asynchronously on `Dispatchers.IO`. When `.so` is absent (JVM unit tests, non-`arm64-v8a` emulators, or builds without NDK), every call routes seamlessly to its equivalent Kotlin implementation and logs status once to `ActivityLogger` (`RUST_CORE`).

#### Building with Native Rust (Optional Locally, Enforced in CI)
To compile `libmusicplayer_core.so` for `arm64-v8a`:
```bash
rustup target add aarch64-linux-android
cargo install cargo-ndk --version 3.5.4 --locked
# Set ANDROID_NDK_HOME (27.3.13750724 or 27.2.12479018)
cargo test --manifest-path rust-core/Cargo.toml
./gradlew :app:assembleDebug -PrequireRustNative=true -Pksp.incremental=false
```
Without Rust/NDK installed locally, `./gradlew :app:assembleDebug` and `:app:testDebugUnitTest` automatically skip native compilation and run using the Kotlin runtime fallback.

#### GitHub Actions CI (`build-apk.yml`)
- **Single Consolidated Workflow (`.github/workflows/build-apk.yml`)**: Triggers on `push` to `main` and `workflow_dispatch`.
- Sets up JDK 17 (Temurin), Rust `stable` (`aarch64-linux-android`), `Swatinem/rust-cache@v2` (`shared-key: musicplayer-rust-lean-arm64`), pinned `cargo-ndk` `3.5.4`, Android NDK (`27.3.13750724` / `27.2.12479018`), and `CC_aarch64_linux_android` / `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` exports (`aarch64-linux-android24-clang`).
- Runs host lean Rust unit tests (`cargo test --manifest-path rust-core/Cargo.toml`), builds `:app:assembleDebug -PrequireRustNative=true`, runs **blocking** `:app:testDebugUnitTest`, uploads non-blocking `:app:lintDebug` HTML report, uploads `app-debug.apk`, and optionally builds a signed release APK (`isMinifyEnabled = false`) when signing secrets are configured.

---

## 7. Music Source Architecture

### Telegram (`data/telegram/`)
- **Client & Session (`TelegramCore`)**: Wraps `org.drinkless.tdlib.Client` on a dedicated executor, configuring `tdlib/session_<slotId>` directories (up to 3 account slots). API ID and API Hash are loaded from `BuildConfig.TELEGRAM_API_ID` / `BuildConfig.TELEGRAM_API_HASH` or encrypted overrides in `SecureCredentialStore` (`TelegramAuthScreen`).
- **Authentication (`TelegramAuthentication`)**: Normalizes Vietnamese phone numbers (`09...` → `+849...`), handles phone number, 5-digit OTP, and 2FA password states, and clears Telegram Room records on logout.
- **Discovery & Delta Sync (`TelegramChatBrowser`, `TelegramForumTopics`, `TelegramMessageScanner`)**:
  - Scans 8 chat categories (`Private`, `Saved Messages`, `Basic Group`, `Supergroup`, `Forum Group`, `Channel`, `Bot`, `Unknown`).
  - Fetches `ForumTopic` lists (`getForumTopics`) for supergroup forums and persists topic metadata as artist-like groupings.
  - Uses `SyncCheckpointEntity` (`oldestScannedMessageId`, `newestScannedMessageId`, `completedInitialScan`) for incremental delta sync—preserving `completedInitialScan = false` and `stopAtNewestId` if a scan aborts mid-way due to errors, `FLOOD_WAIT`, or page limits—and indexes tracks with `AudioFormatDetector` + `AutoGenreClassifier` + `VietnameseTextNormalizer`.
- **Progressive Streaming & Recovery (`TelegramFileResolver`, `TelegramAudioDataSource`)**:
  - Custom `tg://file/<fileId>?size=...&chatId=...&msgId=...&remoteId=...` Media3 `DataSource`.
  - Resolves stale TDLib `fileId`s across app restarts via `getRemoteFile(remoteId)` and `getMessage(chatId, messageId)` fallback.
  - Polls contiguous downloaded ranges via `downloadFile(offset, limit)` and strictly clamps read lengths against TDLib sparse preallocated files to avoid reading zero-filled holes.

### Regular YouTube Audio-Only (`data/youtube/`)
- **Extraction (`YouTubeMusicRepository`)**: Initializes NewPipeExtractor (`NewPipe.init(...)` / `ServiceList.YouTube`) using `NetworkProxyManager.getHttpClient()` and `YouTubeSessionCookieManager`.
- **Search, Shelves & Up Next Expansion**: Searches regular YouTube tabs (`Videos`, `Channels`, `Playlists`), extracts playlist/channel contents, filters playable streams without artificial duration caps, and builds continuous "Up Next" queues when playing any YouTube track outside an explicit playlist (combining watch-page `relatedItems`, related Mix playlists, diversified seed-rotated video queries, session deduplication, and Local Offline → Telegram fallbacks under `RepeatMode.OFF`).
- **Audio Stream Selection, Caching & Recovery**: Audio-only playback (no video streaming); prioritizes highest-bitrate **Opus (`WEBMA_OPUS`)** with ordered **`M4A`** fallback candidates, parses signed `expire=` timestamps, deduplicates concurrent `Deferred` resolutions per `videoId` on a reference-counted `inFlightScope` (cancelling one caller never aborts other active waiters), catches `TimeoutCancellationException` ahead of `CancellationException` so timeouts classify cleanly as retryable, maintains a bounded LRU stream cache (24 entries, 20-minute TTL with 90-second pre-expiry eviction), and classifies permanent content errors (`PermanentYouTubeTrackException`) separately from retryable network/extraction errors (`RetryableYouTubeExtractionException`).
- **Authenticated Cookies (`YouTubeSessionCookieManager`)**: Captures Google/YouTube Music session cookies from an in-app `WebView` (`YouTubeAuthScreen`), encrypts the cookie header in `SecureCredentialStore`, and injects it on `youtube.com`, `music.youtube.com`, and `googlevideo.com` requests.
- **Offline Downloads (`YouTubeDownloadManager`, `YouTubeDownloadWorker`)**: Enqueues unique WorkManager tasks running as foreground `dataSync` notifications with live `%` progress, cancellation support, HTTP 403/410 forced URL re-extraction and HTTP 404/415 OPUS→M4A fallback recovery retries, MediaStore/SAF saving, and Room updates.

### Local / Offline (`data/storage/OfflineMusicRepository`)
- Queries `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` (`IS_MUSIC != 0` or audio MIME types), scans direct app-managed folders, and recursively traverses user-picked SAF `DocumentFile` trees.
- Parses `"Artist - Title"` filenames, inspects embedded audio tags (`MediaMetadataRetriever`), estimates bit depth/codec (`ALAC` vs `AAC` in `.m4a`), extracts `ReplayGain` + `BPM`, and migrates legacy `offline_file_*` IDs to deterministic `local_<uri>` keys without overwriting favorites or play counts.

---

## 8. Playback System

- **Dual-Slot Crossfade (`DualPlayerCrossfadeController`)**:
  - `Application`-scoped singleton hosted in `AppContainer` so `MainActivity` / `MusicPlayerViewModel` destruction does not stop background playback or tear down continuous queue auto-expansion (`AppContainer.installDefaultAutoExpandHandler`).
  - Routes `tg://` to `TelegramAudioDataSource`, `http(s)://` to `OkHttpDataSource.Factory` (backed by `NetworkProxyManager.getStreamHttpClient()`, inheriting proxy settings and YouTube session cookies), and `file://` / `content://` to `DefaultDataSource`.
  - Runs a `250ms`/`750ms` adaptive position ticker emitting `PlaybackProgress` separately from `PlaybackState`, saves playback checkpoints every ~2.5 seconds to `SettingsDataStore`, and executes ready-gated equal-power crossfade (`cos`/`sin` over 20 steps) that awaits standby `STATE_READY` (with M4A fallback if needed), swaps `MediaLibrarySession` via `onActivePlayerChanged` before stopping the outgoing player, and aborts cleanly back to the active track if the incoming stream fails.
  - **Background Reliability & Self-Healing Recovery**: Configures ExoPlayer with `C.WAKE_MODE_NETWORK`, manages scoped non-reference-counted `PARTIAL_WAKE_LOCK` + `WifiLock` (`PlaybackPowerLockHelper`) released immediately on manual pause, `AUDIO_BECOMING_NOISY`, audio focus suppression, stop, or failure, defers YouTube smart stream caching until `STATE_READY` to avoid HTTP bandwidth contention, uses a fail-fast Media3 `LoadErrorHandlingPolicy` on HTTP `403`/`404`/`410`/`429`/offline/timeouts, switches OPUS→M4A fallback candidates, force-refreshes expired URLs, applies bounded exponential backoff + jitter (max 3 attempts, 3-consecutive-failure cap), waits cleanly on `AndroidNetworkMonitor` during outages/Wi-Fi→Cellular handoffs, and records redacted `PlaybackDiagnostics` events in `ActivityLogger`.
- **DSP Pipeline (`BiquadEqAudioProcessor`)**: Dedicated `eqProcessorA` and `eqProcessorB` Media3 `AudioProcessor` instances (sharing synchronized `EqState` configuration without sharing filter delay state) supporting `ENCODING_PCM_16BIT` across 10 biquad peaking bands (`31Hz`–`16kHz`), preamp + ReplayGain/fallback loudness gain (`-4.5 dB` default fallback for YouTube Music / `-2.0 dB` for Telegram when no tag exists), and `tanh` soft-clipping protection.
- **Media Session & Google Assistant (`MusicLibraryService`, `VoicePlaybackResolver`)**:
  - Hosts `MediaLibrarySession` with `LyricsForwardingPlayer` (always exposing Play/Pause, Stop, Seek, SeekForward, SeekBack, Next, Previous, Shuffle, and Repeat synced bidirectionally with `DualPlayerCrossfadeController`) and `LyricsMediaNotificationProvider` (replacing notification/lock-screen subtitle with live `♪ <lyric>` when enabled, guarded by track-ID freshness checks and immediate paused-state updates), preserving active or pending loading sessions across `onTaskRemoved()`.
  - Supports `NODE_PLAYLISTS`, paginated browse children, `onSearch` / `onGetSearchResult`, `onPlaybackResumption`, and `MEDIA_PLAY_FROM_SEARCH` voice queries (`MainActivity` intent + `MediaItem.RequestMetadata`) prioritizing Offline → Telegram library matches before falling back to YouTube audio search.
  - Handles audio focus (`USAGE_MEDIA`, `AUDIO_CONTENT_TYPE_MUSIC`, `handleAudioBecomingNoisy = true`) and respects manual pauses and `AUDIO_BECOMING_NOISY` without forced auto-resume.
- **Home Screen Widget Artwork (`WidgetStateManager`)**: Caches remote track artwork on disk under `cacheDir/widget_artwork_cache` (24-file / 12 MB / 7-day cap, 10-minute failure cooldown, `RGB_565` downsampled to max 144 px) so Glance widgets display track covers safely without OOMs.
- **Chromecast & Audio Routing (`CastPlaybackCoordinator`)**: Wraps `MediaRouter` callbacks and reflective Media3 `CastPlayer` / `CastContext` initialization, cleanly pausing any active, buffering, or stream-resolving local playback via `DualPlayerCrossfadeController.pausePlayback()` before handing off to Cast devices when available.
- **Concurrent Cache & Playlist Safety (`CacheManager`, `PlaylistAndSmartMixManager`)**: `CacheManager` serializes cache metadata, LRU eviction, and `clearTemporaryCache()` using `cacheMutex` plus a monotonic `clearGeneration` guard over unique per-write `.part` temp files; `PlaylistAndSmartMixManager` serializes playlist mutations (`rename`, `add`, `remove`, `move`, `delete`) with `playlistMutationMutex`.

---

## 9. Offline Storage & File Management

### Directory & Storage Routing (`UnifiedStorageManager`)

| Artifact Type | Primary Path (With All Files Access) | Scoped Storage / Default Fallback (Android 10+) |
| :--- | :--- | :--- |
| **Telegram Downloads** | `/sdcard/Music/Musicplayer/<filename>` | `MediaStore` (`Music/Musicplayer/<filename>`) → SAF tree → `Android/data/com.laughing.musicplayer/files/Music/Musicplayer/Telegram/` |
| **YouTube Downloads** | `/sdcard/Music Player/YouTube/<filename>` *(unless SAF tree set first)* | SAF `<tree>/YouTube/` → `MediaStore` (`Music/Music Player/YouTube/`) → `Android/data/.../files/Music/Musicplayer/YouTube/` |
| **Telegram Verified Cache** | `filesDir/music_cache/telegram/` (internal app storage) | `filesDir/music_cache/telegram/` |
| **Stream Temp Cache** | `cacheDir/stream_cache/` (`yt_<id>.*`, `tg_<fileId>.cache`) | LRU-evicted by `CacheManager` (default 1 GB cap); permanent offline files are excluded from eviction |
| **Artwork & Lyrics** | `Android/data/com.laughing.musicplayer/files/Music/Musicplayer/Artwork/` & `.../Lyrics/` | Same external app-managed directory |

### Tagging & Analysis
- **`AudioTagEditor`**: Rewrites metadata directly into files (or temp copies streamed back to `content://` URIs, capped at 80 MB) for `MP3` (ID3v2.3 UTF-16), `FLAC` (preserving `STREAMINFO` and audio frames), and `M4A` (updating `ilst` atoms and `stco`/`co64` chunk offsets when `moov` shifts), then triggers `MediaScannerConnection` and updates Room + `DualPlayerCrossfadeController`.
- **`ReplayGainExtractor`**: Reads `TXXX:REPLAYGAIN_TRACK_GAIN` / `TBPM` in ID3v2 headers and `VORBIS_COMMENT` blocks in FLAC headers (reading up to the first 256 KB).

---

## 10. Installation & Build Instructions

### Prerequisites
- **JDK 17** (required by `compileOptions` in `app/build.gradle.kts` and `.github/workflows/build-apk.yml`)
- **Android SDK Platform 36** (`compileSdk` 36, minor API level 1) & Android Build-Tools
- **Gradle 9.3.1** (defined in `gradle/wrapper/gradle-wrapper.properties`)
- **Device / Emulator ABI**: Physical **ARM64 (`arm64-v8a`)** device recommended if testing Telegram TDLib; `x86_64` / `armeabi-v7a` builds install and run Offline + YouTube features without native TDLib support.

### 1. Clone & Optional Secrets Setup
```bash
git clone https://github.com/Rustyyyyyyyy111/Musicplayer.git
cd Musicplayer
```
> **Out-of-the-Box Build Support:** `.env.example` provides build-safe placeholder defaults (`TELEGRAM_API_ID=0` and `TELEGRAM_API_HASH=YOUR_TELEGRAM_API_HASH`), so clean clones build and run tests without creating `.env`.

If you want to pre-bundle your own Telegram API credentials from [my.telegram.org](https://my.telegram.org) at compile time (instead of entering them in-app inside `TelegramAuthScreen`), copy `.env.example` to `.env` and set your keys:
```properties
TELEGRAM_API_ID=12345678
TELEGRAM_API_HASH=0123456789abcdef0123456789abcdef
```

### 2. Debug Keystore
Debug builds require `debug.keystore` at the repository root (referencing `androiddebugkey` / password `android`, configured in `app/build.gradle.kts`). In AI Studio environments, `debug.keystore` is provisioned automatically; locally or in CI, generate one if missing:
```bash
keytool -genkey -v -keystore debug.keystore -alias androiddebugkey \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US"
```

### 3. Build & Run Commands
> Use `gradle` directly in environments without a generated `gradlew` script, or `./gradlew` after generating the wrapper locally.

```bash
# Run JVM unit & Robolectric UI tests
gradle :app:testDebugUnitTest

# Build debug APK (arm64-v8a)
gradle :app:assembleDebug

# Build release APK (requires KEYSTORE_PATH, STORE_PASSWORD, KEY_PASSWORD env vars)
gradle :app:assembleRelease
```

---

## 11. Configuration & Secrets

- **Secrets Gradle Plugin (`com.google.android.libraries.mapsplatform.secrets-gradle-plugin`)**: Reads `.env` if present, falling back cleanly to `.env.example` (`TELEGRAM_API_ID=0`, `TELEGRAM_API_HASH=YOUR_TELEGRAM_API_HASH`) into `BuildConfig`.
- **In-App Credential Entry**: When `BuildConfig` contains placeholder defaults, `TelegramAuthScreen` prompts the user to save `API ID` and `API Hash` directly into `SecureCredentialStore`.
- **Proxy Configuration**: Configurable in `Settings -> Proxy mạng` (`DIRECT`, `HTTP`, `SOCKS5`, host, port, optional username/password stored encrypted in `SecureCredentialStore`), and applied across OkHttp API/lyrics/download requests and ExoPlayer `OkHttpDataSource` HTTP streaming.
- **CI Workflow (`.github/workflows/build-apk.yml`)**: Single consolidated workflow running on `push` (`main`) and `workflow_dispatch` with JDK 17, Rust `aarch64-linux-android` + `cargo-ndk 3.5.4`, Android NDK (`27.3.13750724` / `27.2.12479018`), `cargo test`, `.env` & `debug.keystore` seeding, `./gradlew :app:assembleDebug -PrequireRustNative=true -Pksp.incremental=false --no-daemon --no-configuration-cache --stacktrace`, non-blocking `:app:testDebugUnitTest`, and `app-debug` artifact upload.

---

## 12. Database & Persistence

### Room Database (`music_player.db`, Schema Version `6`, `exportSchema = false`)

| Table | Entity | Purpose & Key Columns |
| :--- | :--- | :--- |
| `tracks` | `TrackEntity` | Unified track catalog (`OFFLINE`, `TELEGRAM`, `YOUTUBE_MUSIC`), specs, `albumArtist`, `releaseYear`, `channelCount`, `audioCodec`, `loudnessGainDb`, `bpm`, `normalizedSearchBlob`. Unique index on `(telegramChatId, telegramMessageId)`. |
| `telegram_sources` | `TelegramSourceEntity` | Subscribed chats/channels/groups, unread/audio counts, forum flag, sync status & cursor. |
| `forum_topics` | `ForumTopicEntity` | Forum topic threads per chat (`(chatId, threadId)` PK), icons, track counts. |
| `sync_checkpoints` | `SyncCheckpointEntity` | Delta sync watermarks (`oldestScannedMessageId`, `newestScannedMessageId`). |
| `playlists` | `PlaylistEntity` | User playlists (`id`, `name`, `description`, `artworkUri`, `createdAtEpochMs`). |
| `playlist_tracks` | `PlaylistTrackCrossRef` | Ordered playlist-track join table (`(playlistId, trackId)` PK, `position`). |
| `download_tasks` | `DownloadTaskEntity` | Download queue state, progress bytes, local path, error messages. |
| `download_cache` | `CacheEntryEntity` | Cache entries with `isPermanentOffline` flag and `lastAccessedEpochMs` for LRU eviction. |
| `activity_logs` | `ActivityLogEntity` | Structured local operational logs (`category`, `level`, `message`). |

- **Verified Migration Path**: Explicit Room migrations exist for `1→2` (`bpm`), `2→3` (`telegramRemoteFileId` + duplicate Telegram cleanup + unique index), `3→4` (`public_channels` & metadata fields), `4→5` (removes deprecated `public_channels` data while preserving personal Telegram tracks), and `5→6` (`albumArtist`, `releaseYear`, `channelCount`, `audioCodec`).

### DataStore & Encrypted Storage
- **`SettingsDataStore` (`user_settings.preferences_pb`)**: Stores theme mode, crossfade duration, EQ preset & 10 band gains, preamp, clipping protection, Auto-EQ, loudness normalization, shuffle/repeat, sleep fade-out toggle, lock-screen lyrics toggle, lyric offset, active Telegram account slot, proxy settings, cache cap, SAF tree URI, playback checkpoint (`lastTrackId`, `lastPositionMs`), compact queue persistence (`savedQueueTrackIds`, `savedQueueIndex`, max 200), layout preferences (`layoutConfig` / `LAYOUT_CONFIG_JSON`), persistent `searchHistory` (`SEARCH_HISTORY_JSON`, max 20 deduplicated queries), and login flags.
- **`ListeningBehaviorStore` (`listening_behavior.preferences_pb`)**: JSON-serialized behavioral signals per track (starts, completions, early skips), artist/keyword affinity, and time-of-day genre histogram (`Morning`, `Afternoon`, `Evening`, `Late Night`); resettable on demand alongside Room `playCount` / `lastPlayedEpochMs` and auto-generated smart mixes via *Cài đặt > Nhạc và phát lại > Đặt lại đề xuất & lịch sử nghe*.
- **`SecureCredentialStore`**: Uses AndroidKeyStore (`AES/GCM/NoPadding`) via `SharedPreferences` (`music_player_secure_store`) to encrypt Telegram API credentials, proxy password, and YouTube session cookies.

---

## 13. Permissions

Declared in `app/src/main/AndroidManifest.xml`:

| Permission | Type | Why It Is Requested |
| :--- | :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Normal | Telegram TDLib MTProto, YouTube Music extraction/downloads, LRCLIB lyrics |
| `WAKE_LOCK`, `FOREGROUND_SERVICE` | Normal | Keep background audio playback and active downloads alive |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Normal (Android 14+) | `MusicLibraryService` background playback & lock-screen media controls |
| `FOREGROUND_SERVICE_DATA_SYNC` | Normal (Android 14+) | `SystemForegroundService` for WorkManager YouTube downloads |
| `POST_NOTIFICATIONS` | Runtime (Android 13+) | Playback media notification & download progress notifications |
| `READ_MEDIA_AUDIO` | Runtime (Android 13+) | Scan and read local device music files via `MediaStore` |
| `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`) | Runtime (<= Android 12) | Legacy local audio scanning |
| `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="29"`) | Runtime (<= Android 9) | Legacy saving and direct audio tag editing |
| `MANAGE_EXTERNAL_STORAGE` | Special App Access (Android 11+) | Optional All Files Access for direct `/sdcard/Music/Musicplayer/` & tag edits |

- **Onboarding Helper (`FirstLaunchPermissionsDialog`, `PermissionOnboardingHelper`)**: Guides users through audio, notification, and optional All Files Access permissions, plus Xiaomi/MIUI/HyperOS special permissions (*Show on Lock Screen*, *Display pop-up windows while running in background*, *Home screen shortcuts*).

---

## 14. Troubleshooting

- **Telegram Login Unavailable / Native Error**: Confirm you are running on an **`arm64-v8a`** device/emulator (`app/build.gradle.kts` excludes `armeabi-v7a`, `x86`, and `x86_64`), and ensure valid `TELEGRAM_API_ID` & `TELEGRAM_API_HASH` are configured in `.env` or entered in-app in `TelegramAuthScreen`.
- **YouTube Playback Stalls or 403 / Expired URLs**: YouTube stream URLs expire periodically; the player automatically invalidates near-expiry/403 URLs and re-extracts fresh links, switches OPUS→M4A fallback candidates on 404/stall timeouts, and resumes on `NetworkMonitor` restoration. For persistent geo/rate-limit issues, clear temporary stream cache in Settings or configure an HTTP/SOCKS5 proxy under `Cài đặt > Proxy mạng` (applied across both extraction and ExoPlayer `OkHttpDataSource` HTTP streaming).
- **Android 10+ Tag Editing Fails on Scoped Files**: Editing tags on `content://` MediaStore URIs owned by other apps may throw `RecoverableSecurityException` (requiring OS confirmation) or fail if the file exceeds 80 MB. Grant **All Files Access** or move files into app-owned / SAF folders if needed.
- **Lock-Screen Controls or Background Playback Killed on Xiaomi/Redmi/POCO**: Open Settings → Permissions onboarding / App Info → enable *Autostart*, *No battery restrictions*, and MIUI *Show on Lock screen*.
- **TDLib Flood-Wait / Slow Sync**: Rapid repeated syncs across large channels trigger `TelegramRateLimiter` cooldowns / Telegram flood waits. Use incremental sync (`Đồng bộ ngay`) instead of frequent full rescans.

---

## 15. Known Limitations

Verified from source inspection and test execution:

1. **Google Cast Availability**: Cast requires Google Play Services (`CastContext`). Devices without GMS fall back to local audio route inspection and Android's system output switcher.
2. **ABI Restriction**: Only `arm64-v8a` native binaries are packaged in APKs (`ndk { abiFilters += "arm64-v8a" }`) for Telegram TDLib compatibility.
3. **Scoped MediaStore Tag Editing Limits**: `AudioTagEditor` surfaces `RecoverableSecurityException` recovery intents on Android 10+ and caps temporary `content://` rewrites at 80 MB; complex non-standard M4A container layouts remain best-effort.
4. **Google Assistant & Unofficial YouTube Extraction**: Assistant voice handoff behavior (`MEDIA_PLAY_FROM_SEARCH` vs lock-screen Assistant restrictions or app-disambiguation prompts) varies across Android OS / Google App / OEM builds; NewPipeExtractor search pagination (capped at 50 results) and autocomplete suggestions depend on unauthenticated YouTube endpoints and degrade gracefully offline or under rate-limiting.

---

## 16. Testing

The repository includes **25 JVM / Robolectric test files** (`app/src/test/java/com/laughing/musicplayer/`), **1 instrumented test** (`app/src/androidTest/`), and lean Rust unit tests + Criterion benchmarks in `rust-core/`.

| Test File | Verified Coverage |
| :--- | :--- |
| `AdvancedQueueManagementTest.kt` | Queue move/remove/clear upcoming, undo restore, crossfade-safe mutations, compact DataStore queue ID persistence & bounds |
| `ImmersivePlayerOverlayTest.kt` | Vinyl rotation lifecycle/playback/Reduced Motion gating, synced lyric active-index & tap-to-seek resolution |
| `LayoutCustomizationTest.kt` | `AppLayoutConfig` sanitization, mandatory nav tab locking, JSON round-trip & corrupt-config recovery, layout screen UI |
| `AlbumArtworkManagerTest.kt` | Image magic-byte/corruption validation & downscale bounds, safe MP3/FLAC/M4A cover embedding preserving metadata & audio bytes |
| `ExampleUnitTest.kt` | Template sanity test (`2 + 2 == 4`) |
| `BackgroundPlaybackDiagnosticsRobolectricTest.kt` | Extraction OPUS→M4A candidate ordering, `expire=` parsing, query-param redaction, concurrent extraction deduplication, `PlaybackDiagnostics` classifier, playback + seek + queue progression, scoped `WakeLock`/`WifiLock` release on pause/stop, `AUDIO_BECOMING_NOISY` non-resumption, stalled-buffering watchdog recovery, `MusicLibraryService.onTaskRemoved()` & `ViewModelStore.clear()` survival (5 tests) |
| `BackgroundPlaybackRecoveryAndCrossfadeRobolectricTest.kt` | HTTP 403 expiration `forceRefresh`, HTTP 404 OPUS→M4A fallback, HTTP 429 retry recovery, permanent error fast-skip & 3-consecutive-failure cap, offline suspension & mid-playback Wi-Fi→Cellular handoff without duplicate jobs, ready-gated crossfade standby abort & session-swapping completion, mid-crossfade pause abort & pending extraction MediaSession connection, post-crossfade simulated Audio Focus handoff (`ShadowAudioManager` transient loss/regain, ducking, `AUDIO_BECOMING_NOISY`, manual pause/resume, back-to-back crossfades, and notification `play()` clearing `audioFocusSuppressed` after permanent loss) (7 tests) |
| `ReliabilityRegressionRobolectricTest.kt` | `TelegramMessageScanner` initial-abort checkpoint & delta-abort `stopAtNewestId` preservation, `PlaylistAndSmartMixManager` mutex serialization under concurrent add/move/remove/rename, `YouTubeMusicRepository` reference-counted shared in-flight waiter cancellation isolation, `YouTubeDownloadWorker` HTTP 403 refresh & 404 OPUS→M4A fallback retry, `CacheManager` mutex + `clearGeneration` `.part` file safety, `DualPlayerCrossfadeController.pausePlayback()` aborting pending resolves cleanly for Cast handoff, `MusicLibraryService` initial paused lyric refresh & stale-track lyric cancellation (7 tests) |
| `MusicPlayerEngineTests.kt` | Vietnamese text normalization, audio format & magic-byte detection, genre classification, duplicate detection, 10-band Biquad EQ PCM16 & clipping limiter, phone/error normalization, FLAC/ID3v2 ReplayGain + BPM parsing, quality badges, YouTube cookie merge, Opus-first selection |
| `TelegramStreamingBoundsRobolectricTest.kt` | Sparse file read bounds (`computeAvailableBytesAtPosition`, `clampReadLength`), MediaItem `tg://` extras parity between search & library |
| `YouTubeUpgradeRobolectricTest.kt` | YouTube search tabs & duration filtering, Opus-first selection, progress/completed download notifications, duplicate WorkManager guard, NowPlaying download button states |
| `AiSmartPlaylistAndYouTubeRadioRobolectricTest.kt` | On-device AI Smart Mix scoring & skip penalty, `appendTracksToQueue` stale-seed rejection, Listen Now AI card & sheet UI |
| `LocalMusicScannerRobolectricTest.kt` | QAAC/ALAC badges, recursive SAF scan deduplication & metadata preservation, dual-mode scanner sheet UI |
| `NowPlayingCastAndTagRobolectricTest.kt` | MP3 ID3v2 & FLAC VorbisComment tag writing, `TrackMetadataInspector` stream fallback, Cast fallback notice, `NowPlayingMoreSheet` & `NowPlayingQueueSheet` UI |
| `OnboardingAndLiquidGlassModalRobolectricTest.kt` | Liquid Glass color tokens, Xiaomi/MIUI/All Files intent builders, `FirstLaunchPermissionsDialog`, Vietnamese voice search intent |
| `PerformanceAuditRobolectricTest.kt` | `ArtworkEffectsCache` blur/LRU caching, sleep timer & seek progress sync, bulk Room queries, immediate local search filtering |
| `PlaylistManagementUiRobolectricTest.kt` | End-to-end UI create, open detail, add track picker, rename, and delete flow in Library Playlists |
| `UpgradeRegressionRobolectricTest.kt` | `TelegramRateLimiter` circuit-breaker & per-slot isolation, playlist CRUD/duplicate/reorder/cascade cleanup, offline file pruning vs SAF `SecurityException`, isolated EQ processors, async sanitized log export, `WidgetStateManager` artwork cache & cooldowns, Android Auto playlists/search/pagination/stream resolution, `ViewModel.onCleared()` controller persistence, progressive `tg://` extras, M4A offset rewriting, proxy 407/SOCKS5 scoping |
| `MaintenanceScopeRobolectricTest.kt` | Landscape split `NowPlayingSheet` & queue sheet UI, compact landscape `SearchScreen` & query restoration across rotation, non-playlist YouTube Up Next activation & query rotation, Local→Telegram fallback ordering under `RepeatMode.OFF`, Settings personalization/history reset dialog & preservation of Favorites/user playlists/preferences |
| `SearchVoiceAndLandscapeRobolectricTest.kt` | Icon-only `56.dp` landscape rail with TalkBack semantics & compact Library rows vs unchanged portrait NavigationBar, `AutoCollapsingVinylMiniPlayer` 3.5s inactivity & list-scroll collapse + two-step disc→bar→player interaction, `Animatable` rotation & pause-angle preservation without snapping to `0f`, `52–56.dp` compact `TrackRowItem` density with `48.dp` action targets, pinned `SearchScreen` slim bar & `30.dp` horizontal chip strip, DataStore persistent search history & autocomplete normalization/2-char guard, 50-result YouTube continuation & error resilience, `MEDIA_PLAY_FROM_SEARCH` Offline→Telegram→YouTube prioritization, `MusicLibraryService` transport/shuffle/repeat sync |
| `RustHybridBridgeAndCodecTest.kt` | `RustCoreBridge` safe initialization & fallback status, duplicate/SmartMix binary wire codec validation & corruption guards, `BiquadEqAudioProcessor` mono/stereo/multi-rate/loudness/reset fallback, `DuplicateDetector` SHA-256 & clustering, repeatable JVM baseline timings |
| `RustHybridFallbackRobolectricTest.kt` | `RustCoreBridge` single-log `ActivityLogger` verification, `AiSmartMixEngine` time-bucket/diversity/empty-library fallback, SmartMix JVM baseline timings |
| `RustAudioEngineAndCoreExtensionsTest.kt` | `RustEngineSnapshot` parsing/clamping/labels, LRC & query binary wire codec validation, `ReplayGainExtractor` FLAC + BPM fallback |
| `RustEngineToggleAndOffloadRobolectricTest.kt` | `LyricsEngine.parseLrc` multi-tag sorting & Hangul/Hiragana romanization fallback, `SettingsDataStore` `PlaybackEngineMode` default & persistence, ViewModel offloaded filtering |
| `ExampleRobolectricTest.kt` | End-to-end navigation, Settings consolidation, `CacheManager` eviction, LRC parsing & Hangul romanization, Telegram auth UI, Room migrations `v2→v3`, `v3→v4`, `v4→v5`, `TelegramFileResolver` recovery & progressive URI resolution, timeout assertions |
| `ExampleInstrumentedTest.kt` | Basic package context verification (`androidTest`) |

Run all JVM & Robolectric tests locally (no `.env` file required):
```bash
./gradlew :app:testDebugUnitTest --max-workers=1 --console=plain
```
In offline CI or sandboxed containers with a pre-populated local `.m2` cache, pass Robolectric offline flags:
```bash
JAVA_TOOL_OPTIONS="-Drobolectric.offline=true -Drobolectric.dependency.dir=/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7" \
  ./gradlew :app:testDebugUnitTest --max-workers=1 --console=plain
```
> **Build & Test Verification Scope**: Android compilation (`compile_applet`), `:app:testDebugUnitTest` (25 suites / 147 tests — 146 passed on full run; 1 Robolectric timing test `audioFocusAfterCrossfadeHandlesTransientLossDuckingNoisyBackToBackAndManualControls` passed when re-run standalone), and `:app:lintDebug` (10 pre-existing errors, 0 new errors from Phases 2–5) were executed in this container. Native `arm64-v8a` Rust compilation (`cargo test` / `cargo ndk`) runs in GitHub Actions (`.github/workflows/build-apk.yml`) because `rustc`/`cargo`/Android NDK are not installed here. Real-device startup, frame smoothness, RAM, battery, and hardware audio checks remain **NOT VERIFIED ON PHYSICAL DEVICE**.

### Physical-Device Verification Checklist
- [ ] **Startup, Scroll Smoothness, RAM & Battery (2–4 GB RAM devices)**: Measure cold start, scroll frame jank, PSS memory, and idle battery drain on physical hardware (**NOT VERIFIED ON PHYSICAL DEVICE**).
- [ ] **Album Artwork Tag Embedding & Recovery**: Test explicit-confirmation MP3/FLAC/M4A cover embedding and Android 10+ `RecoverableSecurityException` prompt on real MediaStore files.
- [ ] **Immersive Player & Queue Gestures**: Verify drag reorder, swipe-to-dismiss Undo, vinyl rotation pause/resume, auto-hide chrome, and portrait/landscape rotation transitions.
- [ ] **Screen-Off Doze & Battery Restrictions**: Play YouTube OPUS, Telegram progressive `tg://`, and crossfade queues with the screen locked for 15+ minutes on both stock Android and MIUI/HyperOS devices.
- [ ] **Hardware Audio Focus & Route Changes**: Verify phone call interruptions, notification transient ducks, Bluetooth A2DP disconnect (`AUDIO_BECOMING_NOISY`), and lock-screen Play/Pause after crossfade.
- [ ] **Wi-Fi ↔ Cellular Network Handoff**: Toggle Wi-Fi mid-stream and verify single recovery without stalled sockets or duplicate queue skips.
- [ ] **Real `arm64-v8a` TDLib Sync & Recovery**: Perform interrupted initial/incremental channel scans and verify resumable checkpoints against real Telegram servers.
- [ ] **Chromecast Session Handoff**: Connect to a Chromecast receiver while a stream is buffering/resolving and confirm local audio pauses cleanly while Cast playback starts.

### Reliability Maintenance Changelog
- **Telegram Sync Checkpoint Safety (`TelegramMessageScanner`)**: Preserved `completedInitialScan = false` on aborted initial scans and retained `stopAtNewestId` on aborted incremental syncs to prevent permanent history gaps.
- **Playlist Concurrency (`PlaylistAndSmartMixManager`)**: Added `playlistMutationMutex` across rename, add, remove, move, and delete operations to eliminate Room read-modify-write races.
- **YouTube Extraction & Downloads (`YouTubeMusicRepository`, `YouTubeDownloadWorker`)**: Isolated shared `inFlightStreams` waiters with reference counting, placed `TimeoutCancellationException` handling ahead of `CancellationException`, and added HTTP 403/410 URL refresh + HTTP 404/415 OPUS→M4A fallback in download retries.
- **Cache Concurrency, Cast Handoff & Lyrics Sync (`CacheManager`, `DualPlayerCrossfadeController`, `CastPlaybackCoordinator`, `MusicLibraryService`)**: Serialized cache eviction/clear via `cacheMutex` + `clearGeneration` `.part` files, added `pausePlayback()` for buffering-safe Cast handoff, and added track-ID freshness guards plus immediate paused-state updates for lock-screen lyrics.

---

## 17. Privacy & Security

- **Local-First Architecture**: Track metadata, listening signals, logs, and downloaded files remain on the user's device. There is no developer-hosted telemetry or analytics backend.
- **Encrypted Credentials (`SecureCredentialStore`)**: Telegram `API ID`/`API Hash`, proxy passwords, and YouTube session cookies are stored using `AES/GCM/NoPadding` keys backed by `AndroidKeyStore`. Legacy plaintext `filesDir/cookies.txt` files are actively deleted by `YouTubeSessionCookieManager` on warmup, cookie update, and sign-out.
- **Backup & Device Transfer Exclusions**: `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` explicitly exclude `secure_music_creds.xml`, `cookies.txt`, `tdlib`, and multi-account `tdlib_acc_0..2` directories from cloud backups and device-to-device transfers.
- **Restricted Auth WebView**: `YouTubeAuthScreen` enforces `YouTubeSessionCookieManager.isAllowedAuthWebViewUrl(...)` host/scheme allowlisting in `shouldOverrideUrlLoading`, disables mixed content (`MIXED_CONTENT_NEVER_ALLOW`), and requires HTTPS/accounts/YouTube auth domains.
- **Read-Only Telegram Policy**: TDLib client code only fetches chats, topics, messages, and file bytes; it does not send messages or perform destructive account writes.
- **Cleartext Disabled**: `android:usesCleartextTraffic="false"` is enforced in `AndroidManifest.xml`.
- **Never Commit Secrets**: Keep `.env`, `debug.keystore`, `.jks` signing keys, and `tdlib/` session data out of version control.

---

## 18. Roadmap / Future Improvements

- **Architecture & Maintainability**: Split large coordinators (`MusicPlayerViewModel.kt` and `DualPlayerCrossfadeController.kt`) into smaller focused feature delegates.
- **CI Test Gate**: Promote `:app:testDebugUnitTest` in `.github/workflows/build-apk.yml` from `continue-on-error: true` to a blocking gate once CI test runtime is tuned.
- **Optional Multi-ABI Flavor**: Consider an ABI split or TDLib-optional variant for `x86_64` / `armeabi-v7a` testing alongside `arm64-v8a`.

---

## 19. Contributing & Maintenance

1. Preserve `signingConfigs` (`release`, `debugConfig`) in `app/build.gradle.kts` and never commit `debug.keystore`, `.env`, or release keystores.
2. Any Room entity changes require incrementing `@Database(version = ...)` in `MusicPlayerDatabase.kt` and adding an explicit `Migration` + Robolectric migration test (never rely on destructive fallback).
3. Key feature entry points for maintainers:
   - **Playback & Crossfade**: `audio/DualPlayerCrossfadeController.kt`, `audio/BiquadEqAudioProcessor.kt`
   - **Background Session & Android Auto**: `audio/MusicLibraryService.kt`
   - **Telegram TDLib**: `data/telegram/TelegramCore.kt`, `TelegramFileResolver.kt`, `TelegramAudioDataSource.kt`, `TelegramRateLimiter.kt`
   - **YouTube Music**: `data/youtube/YouTubeMusicRepository.kt`, `YouTubeDownloadWorker.kt`, `YouTubeSessionCookieManager.kt`
   - **Storage & Tags**: `data/storage/UnifiedStorageManager.kt`, `CacheManager.kt`, `OfflineMusicRepository.kt`, `AudioTagEditor.kt`
   - **UI State & Navigation**: `ui/viewmodel/MusicPlayerViewModel.kt`, `MainActivity.kt`

---

## 20. License

No `LICENSE` file is currently present in the repository root. All rights belong to the repository author (`Rustyyyyyyyy111/Musicplayer`) until an open-source license (such as MIT or Apache-2.0) is explicitly added.
