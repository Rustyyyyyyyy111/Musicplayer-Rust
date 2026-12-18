# Android & Jetpack Compose Performance Audit

**Target Application**: Music Player (`com.laughing.musicplayer`)  
**Scope**: Compose Recomposition, LazyList Smoothness, Main-Thread Offloading, Image/Artwork Memory, Startup & Baseline Profiles  
**Status**: Phase 0 Audit Complete (Grounded in inspected UI & ViewModel source files)

---

## 1. Existing Optimizations Already in Place (Preserve!)

1. **`MiniPlayerProgressHost` Isolation (`MainActivity.kt`)**: Collects `playbackProgress` inside a tiny leaf composable wrapping the progress bar, preventing 250ms ticks from recomposing the whole app shell.
2. **`ArtworkEffectsCache` (`ui/theme/`)**: Downscales and blurs Liquid Glass backdrop artwork to `<= 128px` cached bitmaps off the UI thread (verified in `PerformanceAuditRobolectricTest`).
3. **`ArtworkImage` (`AppleMusicComponents.kt`)**: Uses Coil `ImageRequest` with `Precision.INEXACT` and `decodeSizePx` parameter (`720px` in `NowPlayingSheet`, `256px` default).
4. **Deferred Post-First-Frame Initialization (`AppContainer.onFirstFrameRendered`)**: Delays `RustCoreBridge`, Cookie warm-up, Proxy warm-up, and TDLib startup until after first Compose frame.

---

## 2. Concrete Compose & Runtime Bottlenecks Found

### Bottleneck 1 — Unannotated Domain Models & Instable Collections (`MusicModels.kt`, `DualPlayerCrossfadeController.kt`)
- **Finding**: `Track`, `ArtistGroup`, `AlbumGroup`, `PlaylistItem`, `DuplicateGroup`, `LyricLine`, `EqState`, `PlaybackState`, and `PlaybackProgress` are plain Kotlin `data class`es without `@Immutable` / `@Stable`. In Compose 1.7 (`composeBom = 2024.09.00`) without strong skipping guaranteeing `List<T>` parameters from separate types or `Track` fields (`kotlinx.serialization` / collections), `TrackRowItem`, `NowPlayingQueueSheet`, and `LibraryScreen` lists can trigger unnecessary recompositions when sibling state changes.
- **Fix**: Annotate read-only UI domain models with `@Immutable` (`androidx.compose.runtime.Immutable`) or use Compose runtime stability where safe without pulling Compose UI into pure models (note: `androidx.compose.runtime:runtime` or Compose compiler stability config file `compose_compiler_config.conf` — **even better**, a Compose compiler `stabilityConfigurationFile` keeps domain `core/model/*` pure Kotlin/Serializable with zero extra Compose dependency in `core/model`, OR `androidx.compose.runtime.Immutable` annotation! Actually let's check: Compose `androidx.compose.runtime` is already on the classpath of `:app` since everything is in `:app`, and a `stability_config.conf` + `@Immutable` handles `kotlin.collections.List` / `Set` wrappers cleanly).

### Bottleneck 2 — Main-Thread Synchronous Filtering & Vietnamese NFD Normalization in `LibraryScreen.kt`
- **Finding (`LibraryScreen.kt:278-312`)**:
  - `sourceTracks = remember(allTracks, selectedSource) { allTracks.filter { it.source == selectedSource } }`
  - `localFilteredTracks = remember(allTracks, localSearchQuery, isFilteringLocally) { allTracks.filter { ... VietnameseTextNormalizer.matches(blob, localSearchQuery) } }`
  - `artistDrillTracks`, `albumDrillTracks`, `genreDrillTracks` all run synchronously **on the Compose main thread** during composition! On libraries of 2,500–10,000 tracks, `Normalizer.normalize(NFD)` + Regex allocations inside composition cause dropped frames while typing or switching tabs.
- **Fix**: Move `LibraryScreen` source filtering, local search filtering (`VietnameseTextNormalizer` / Rust `library/query.rs` batch search), and drill-down track resolution into `MusicPlayerViewModel` on `Dispatchers.Default` with `flowOn(Dispatchers.Default)` + `stateIn(...)`.

### Bottleneck 3 — Missing `contentType` and Unstable Per-Row Lambda Allocations in `LazyColumn` / `LazyRow`
- **Finding (`LibraryScreen.kt`, `ListenNowScreen.kt`, `SearchScreen.kt`, `NowPlayingSheet.kt`, `SettingsAndToolsScreens.kt`)**:
  - Most `LazyColumn` calls specify `key = { ... }` but omit `contentType = { ... }`. When headers, section cards, empty states, playlists, and `TrackRowItem` rows share a single `LazyColumn`, Compose's slot reuse pool cannot separate row types, increasing view-slot churn during fast flings.
  - Per-row callbacks like `onClick = { viewModel.playTrack(track, list) }` create fresh lambda captures inside `items(...)` on every recomposition of the parent list.
- **Fix**: Add explicit `contentType` to every heterogeneous `LazyColumn` / `LazyRow`, hoist stable item-click handlers via `remember(viewModel)` or indexed callbacks, and use `TrackRowItem` optimized slot composition.

### Bottleneck 4 — Excess Subscription Scope in `NowPlayingSheet.kt`
- **Finding (`NowPlayingSheet.kt:173-183`)**: `NowPlayingSheet` collects the entire `allTracks` flow (`val allTracks by viewModel.allTracks.collectAsStateWithLifecycle()`) just to execute `allTracks.firstOrNull { it.id == rawTrack.id }` on every library emission (such as during an Offline scan or Telegram sync!). Every library DB insert causes the entire full-screen `NowPlayingSheet` (blurred shader/Crossfade/controls) to recompose!
- **Fix**: Expose a dedicated `currentTrackFlow: Flow<Track?>` (or `distinctUntilChanged` single-track lookup in `MusicPlayerViewModel`) so `NowPlayingSheet` only recomposes when the *active track's metadata* actually changes.

### Bottleneck 5 — `ArtworkImage` Thumbnail Over-Decoding & Liquid Glass Layer Overdraw
- **Finding**: Small 48dp–56dp list thumbnails (`TrackRowItem`) default to `decodeSizePx = 256` (`256x256` ARGB_8888 = 256 KB per bitmap vs `144px` = 81 KB, saving ~68% bitmap memory/decode bandwidth during fast scroll on dense libraries).
- **Fix**: Tune row thumbnail `decodeSizePx` (`160px` for 48–56dp list rows, `360px` for cards, `720px` for `NowPlayingSheet`) and verify `AppleMusicSurfaceBackground` uses `graphicsLayer` where animated so gradient scrims do not invalidate underlying bitmaps.

### Bottleneck 6 — Baseline Profiles & Macrobenchmark Readiness
- **Finding**: No `profileinstaller` or Baseline Profile rules exist yet, leaving ART JIT warm-up to happen during initial scroll/first playback open.
- **Fix**: Add Compose stability config + `androidx.profileinstaller:profileinstaller` (after validating via `dependency-advisor`) and document reproducible Macrobenchmark + Perfetto frame timing checks.
