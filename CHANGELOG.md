# Changelog

All notable changes to **Musica** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.1.0] - 2026-12-01

### Added
- **Motion, Liquid Glass & Adaptive UI:**
  - Continuous MiniPlayer pull-up gesture and shared-element artwork flight (`PlayerDock`, `PlayerSheetMotion`), mirror-symmetric G2-continuous squircle geometry (`ContinuousCornerShape`), smooth Play/Pause contour morph, rhythmic tactile haptics (`MusicaHaptics`), and Haptic Touch held context menus (`HeldContextMenu`).
  - Optical AGSL Liquid Glass refraction, progressive `TopFadeBlur`, vibrant Now Playing chrome compositing (`PlayerVibrancy`), scroll-folding `FloatingGlassNavBar`, compact `32.dp` Now Playing top dismiss handle with *Playing From* caption, and boxless floating inline lyric preview strip.
  - Adaptive `FloatingGlassNavRail` for wide windows (`>=600dp x >=480dp`), `LiquidGlassSnackbarHost` with Undo/Retry actions, dismissible Home sign-in banner, offline Downloads shortcut, and WebView login progress overlay with error/retry state.
- **Loudness Normalization & Backup Restore Modes:**
  - Per-track ReplayGain/loudness normalization (`LoudnessNormalizer`) driven by resolved `loudnessDb` with smooth gain ramping.
  - Explicit `MERGE` and `REPLACE` backup restore mode dialog with typed import results, `schemaVersion <= 2` upper-bound validation, bounded import/export guards, and bidirectional atomic rollback across Room and DataStore (`#44`).
- **Native OEM Media Island, Live Alerts & Notification Controls (`#63`):**
  - Declared `android:appCategory="audio"`, Samsung One UI 7+ Now Bar opt-in (`com.samsung.android.support.ongoing_activity`), `singleTask` launch mode, and `APP_MUSIC` / `MUSIC_PLAYER` system music-app intent filters.
  - Added Musica's monochrome Kinetic Wave notification icon (`ic_notification_musica`) across playback (`DefaultMediaNotificationProvider`) and download (`MusicaDownloadService`) notifications, rounded Media3 transport glyphs, reactive **Favorite** and **Shuffle** `MediaSession` controls with reserved Prev/Next slots, and `PlayerDeepLink` so tapping the media card or island opens Now Playing directly.
- **Project Website (`site/`):**
  - Bilingual (English and Bahasa Indonesia) Astro + Tailwind CSS v4 landing page with interactive phone player preview, benchmarks, and release download resolver, backed by Vitest tests and automated Cloudflare Pages deployment (`musica-app.pages.dev`).

### Changed & Refactored
- **Modular ViewModel & UI Architecture (`#40`):**
  - Split `MainViewModel` (from 1,748 to 385 lines) into 5 domain controllers (`BrowseFeedController`, `SearchController`, `DetailAndLibraryController`, `LyricsController`, `SettingsAndUpdatesController`) behind constructor-injected `MainViewModelDeps`.
  - Unified detail and utility navigation onto a single LIFO stack in `AppNavigator`, decoupled high-frequency `PlaybackProgress` from `PlayerUiState` to eliminate unnecessary chrome recompositions, and decomposed `MusicaApp`, `NowPlayingSheet`, and `SyncedLyricsPanel` into focused composables.
- **Just-In-Time Runtime Permissions:**
  - Deferred `POST_NOTIFICATIONS` requests strictly to offline download start/retry instead of playback startup.
  - Gated Audio Output Bluetooth device names behind `BLUETOOTH_CONNECT` with `BluetoothClass.Device` fallback (`BLUETOOTH` capped at `maxSdkVersion=30`), and refined API 26 to 28 gallery save permission handling.

### Improved & Optimized
- **Async Stream Resolution & HD Artwork (`#39`):**
  - Removed all `runBlocking` calls on the ExoPlayer loader thread in `MusicaPlaybackService`, replacing them with asynchronous queue pre-resolution, `+3` track prefetch, 12-second bounded timeouts, and 10-minute stale stream cache re-probing.
  - Invoked `InnerTubeExtractor.extract(...)` directly with full client rotation and `NewPipeFallbackSource` fallback, added YouTube `i.ytimg.com` HD thumbnail upgrading (`maxresdefault -> sddefault -> hqdefault`), and pinned expanded Coil decode size during shared-element artwork flight.
- **Parallel Lyrics Engine & Visual Polish (`#41`):**
  - Replaced serial provider fallback with a `select {}` completion race using an 800ms grace window, staggered waves, exponential circuit breaker backoff, and `SharedDocuments.inFlight` eviction.
  - Improved Genius match scoring, anti-shift translation alignment, per-batch translation retry, and lyrics error recovery UI.
  - Polished synced lyrics layout with unified `26.dp` horizontal glow room alignment, fixed multi-line `DstIn` karaoke sweep slicing, restored romanization/translation karaoke sweep, symmetric dimming of sung lines, 5-stop cubic top/bottom fades, and floating Liquid Glass controls.
- **Accessibility, Legibility & Startup (`#47`):**
  - Honored system Reduce Animation (`ANIMATOR_DURATION_SCALE`), enforced contrast floors and `48dp` minimum touch targets, and added TalkBack semantics (`stateDescription`, `customActions`, `setProgress`, headings) across Explore, Equalizer, MiniPlayer, Navigation Bar/Rail, Now Playing, Queue, and Lyrics.
  - Deferred non-frame-1 `AppContainer` initialization lazily, virtualized `PlaylistPickerSheet`, bounded `VideoShelfCard` Coil decode sizes, and debounced Equalizer slider writes to DataStore.
- **Pre-Release APK Size, Backdrop & Memory Optimizations (`#64`):**
  - Restricted release native ABIs to `arm64-v8a` and `armeabi-v7a` inside `buildTypes.release`, shrinking the Release APK by `1.77 MB` (`8.52 MB -> 6.74 MB`, `-20.8%`) while keeping `debug` unfiltered for `x86_64` CI emulators.
  - Eliminated double full-screen offscreen capture (`recordAppBackdrop` + `hazeSource`) on API 31+ phones via `shouldActivateRootHazeSource`, promoted `TopFadeBlur` to a proper sibling using a single cached `0.25x` `RenderEffect` pass, and added `OpticalGlassRenderCache` to stop per-frame `RenderEffect`, `Outline`/`Path`, `FloatArray`, and shader uniform churn.
  - Added a 3-minute idle eviction timer (`DEFAULT_IDLE_TIMEOUT_MS`) and `onTrimMemory(TRIM_MEMORY_BACKGROUND)` hook to `PoTokenWebViewProvider` so the offscreen Chromium BotGuard `WebView` is destroyed when idle and transparently recreated on demand (`WebViews: 1 -> 0`, reclaiming ~30–59 MB PSS in background).

### Fixed
- **Playback Playability & Crossfade Reliability (`#38`, `#45`):**
  - Added `playabilityStatus` parsing, typed `StreamError` reasons, age-gate client rotation, and `PlaybackErrorPolicy` so YouTube Music playback failures report actionable causes.
  - Enforced single-owner `CrossfadeStateMachine.tryClaimSwap()`, required `standbyReady` before fading/swapping, added event-driven standby listening, dynamic crossfade headroom trim to prevent mixer clipping, cancellation on audio-focus loss or becoming noisy, and monotonic `elapsedRealtime` persisted sleep timer tracking.
  - Replaced deprecated `super.onConnect()` in `MusicaPlaybackService` with `AcceptedResultBuilder()` and `DEFAULT_PLAYER_COMMANDS` so Media3 `1.11.1` restores foreground media notifications, hardware/Bluetooth media keys, and full ColorOS/OEM playback controls (`#63`).
- **Downloads, Database & Sync Resilience:**
  - Migrated Room schema to v4 with safety-net tests, added download cache integrity verification, partial retry, free-storage guard, and `EvictDownloadAndRetry` recovery.
  - Inspected JSON error payloads inside HTTP 200 responses in `MusicaInnertubeClient.postMusic()`, added optimistic mutation rollback, `detailCache` TTL eviction, network/pagination recovery, preserved local playlist additions and newer timestamps during `MERGE` backup restores, and decoupled `focusLine` from manual-scroll lyrics auto-resume.
- **Listening History Deduplication & Member-Since Persistence (`#64`):**
  - Prevented duplicate `play_history` rows when resuming from `LastPlayedSnapshot` (`resumeAtMs > 0`), restarting abandoned `<15s` stubs, or re-tapping the same track within 30 seconds in `PlayHistorySessionTracker` and `MusicaPlaybackService`, and deduplicated `HistoryScreen` per date section (`Today` / `Yesterday` / `Earlier`) while preserving raw full plays for accurate Replay counts.
  - Persisted `memberSinceMs` in `SettingsStore` (seeded from `PackageInfo.firstInstallTime`, guarded against newer reinstall timestamps via `ensureMemberSinceAtMost`) and included it in `MusicaBackupV2` export/import (with earliest-timestamp recovery for legacy v2 backups) so the Replay Pass `MM/YY` badge survives reinstalls and restores.

### Security & Supply Chain
- **Fail-Closed Auto-Updater & Release Signing (`#42`):** Required verified SHA-256 checksums before downloading and again before `installApk()`, and hardened release CI with fail-fast signing secret checks, `apksigner`, and `sha256sum` verification.
- **Keystore Session Resilience (`#43`):** Preserved existing sessions on transient Keystore failures, isolated `StrongBoxUnavailableException` behind `@RequiresApi(28)` with TEE fallback, encrypted persisted `visitorData`, and surfaced corrupt session notices once via snackbar.
- **Dependency & Build Hardening (`#45`):** Added JitPack artifact SHA-256 verification (`:app:verifyJitPackChecksums`), removed unused `rhino-engine`, and narrowed R8 keep rules while keeping required `InnerTubeX` and `NewPipe` runtime classes intact.

### Testing & CI
- **Automated CI Emulator Instrumentation Suite (`#46`, `#64`):** Added an `Instrumentation Tests (Emulator)` job (API 33 `aosp_atd`, KVM) to `.github/workflows/ci.yml` and `.github/workflows/release.yml` (gating release publication), removed duplicate `v*` tag runs from `ci.yml`, added an ARM-only ABI verification guard in `release.yml`, and hardened `TopPicksCarouselUiTest` with deterministic `performScrollTo()`.
- **Expanded Test Coverage:** Grew the suite to **278 JVM unit tests** and **54 Android instrumentation tests**, adding `DownloadStateEngine` + `DownloadRepositoryTest`, `MediaNotificationAndDeepLinkTest`, `PoTokenWebViewProviderTest`, `BotGuardCodecTest`, `MainViewModelTest`, `ChromeRecompositionUiTest`, `AccessibilityAndLegibilityUiTest`, `MusicaDatabaseSafetyNetTest`, motion/shape/haptics/history/member-since tests, and viewport-independent scrolling via `performScrollToKey` in `LibraryScreenUiTest`.

## [1.0.0] - 2026-11-29

Initial stable release of **Musica** — a fast, lightweight, Liquid Glass YouTube Music client for Android (`minSdk 26`, `targetSdk 37`).

### Added

#### Playback & Audio Engine
- **Media3 ExoPlayer Playback Service** with gapless timeline, `ChunkedDataSource`, multi-source stream resolution (including BotGuard PoToken support and API 26+ compatibility), and automatic `LastPlayed` session restore.
- **In-App DSP Equalizer** (`EqualizerScreen`) featuring Dynamic (`Warm / Bright`, `Mid Contour`, Wide/Focused bandwidth) and **7-band Manual** modes (`60 Hz`–`14 kHz`), built-in presets, soft-clipping auto-limiter, L/R channel balance, and direct launch to the device's System Equalizer (`MusicFX`).
- **Dual-Player Equal-Power Crossfade**, Skip Silence, Playback Speed (`0.5×`–`2.0×`), Sleep Timer with fade-out (including End of Track), interactive drag-to-reorder Queue, Autoplay, and Audio Output Device Picker.

#### Now Playing & Synced Lyrics
- **Full-Bleed Now Playing Redesign** with unified shared-element artwork collapse/expand, selectable player backdrops (`Artwork`, `Mesh`, `Blur`), Full-Bleed vs. Framed cover art toggle, live lyric preview strip, and borderless audio quality indicator.
- **12-Provider Word & Syllable-Synced Lyrics Engine** with 60fps interpolated highlighting, progressive depth blur for unfocused lines, instrumental countdown indicators, manual timing offset adjustment, live translation/romanization, and long-press PNG lyric share card export.

#### Browsing, Search & Library
- **Home, Explore & Mixes** featuring the editorial *Top Picks for You* & instant station carousel, 4-row paged quick-pick shelves, Explore category directory, and personalized/guest Mixes.
- **Rich Search Experience** with live media typeahead suggestions, recent media entity cards (songs, artists, albums, playlists) alongside query history, filter chips, and infinite pagination.
- **Library & 2-Way YouTube Music Sync** with Google login (`FLAG_SECURE`-protected WebView, Android Keystore `AES-256-GCM` encrypted cookies), 4-card *Listening Pass* Replay carousel, Liked Songs, Listening History & Replay stats, local & synced playlists with pin-to-top, **Saved Albums & Playlists**, **Subscribed Artists**, and full-bleed Artist/Album/Playlist detail pages with in-page search, sorting, and full *Top Songs* expansion.

#### Offline, Auto-Update, Backup & Personalization
- **In-App GitHub Releases Auto-Updater** (`AppUpdateChecker` & Liquid Glass `UpdateAvailableDialog`) with once-per-launch check, Home top-bar badge, manual **Check for Updates** in Settings, live download progress & cancellation, **SHA-256 checksum verification**, and `FileProvider` package installer handoff with Unknown Sources permission guidance.
- **Foreground Offline Downloads** (`MusicaDownloadService`) with configurable download/Wi-Fi/cellular audio quality, Wi-Fi-only guard, collection downloads, and dynamic LRU audio cache management.
- **Full Local Backup & Restore (v2 JSON)** via Android Storage Access Framework (`musica-backup.json`) covering settings, local playlists, likes, history, saved collections, and subscribed artists.
- **3-Tier Liquid Glass Design System** with Kinetic Wave app branding, 2-step editorial onboarding, Light/Dark/System theme support, Frosted Glass & Reduce Animation toggles, and bilingual localization (**English** & **Bahasa Indonesia**).

### Improved & Optimized
- **90 Hz GPU Performance Pass:** Removed redundant full-resolution `RenderEffect` blur on `MeshGradientBackground` (`smootherstep` radial gradients widened for identical softness), conditionally gated root & detail `.hazeSource` captures, attached `playerHazeState` only while modal sheets are open, and recorded `backdropLayer` only during lyrics share selection.
  - Reduced Home scroll jank (Frosted Glass ON) from **4.59% to 2.03%** (`p95: 19 ms`) and Now Playing + Lyrics legacy jank from **43.19% to 8.32%** (`1.13%` jank) on a 90 Hz device.
- **Lean Signed R8 Release Build:** ~9.5 MB R8-minified release APK signed with a persistent release keystore for seamless in-place auto-updates, with ~475 ms cold start and R8 disabled in `debug` builds for fast development compiles.
- **Friendly Offline & Error UX:** Replaced raw network/DNS exceptions with clear localized messages (`ErrorFormatter`), instant skeleton transitions on *Retry*, and automatic screen recovery when connectivity returns.
- **UI Ergonomics & Contrast:** Refined Light Mode contrast, opaque top protective scrim over bright detail artwork, modal hoisting over live refractive glass, and Settings live search.

### Fixed
- **Artist & Detail Page Layout:** Top-aligned horizontal track carousels so partial final pages never float mid-screen, fixed floating top-bar haze scrim cutoff, wired Artist *Top Songs* `>` header to open the full track list, and excluded `last_played.json` from Android Auto Backup so fresh installs start clean.
- **Owned Editable YouTube Music Playlists:** Unwrapped `musicEditablePlaylistDetailHeaderRenderer`, isolated primary playlist tracks & continuations from secondary *Suggestions* shelves, added cover art fallback, and hid the redundant Save button on owned playlists.
- **Library Saved & Subscribed Persistence:** Rendered locally saved albums/playlists and subscribed artists in `LibraryScreen` with remote shelf deduplication and active `isPlaying` indicator propagation.
- **System Equalizer Launch & Reliability Sweep:** Fixed system equalizer intent launch behavior and resolved playback, crossfade, queue, download/cache eviction, network monitor, Room migration, and backup serialization edge cases identified during full-app RCA and live device QA.

### Testing & Quality
- **150 JVM unit tests** (`testDebugUnitTest`) and **45 Android instrumentation tests** (`connectedDebugAndroidTest`) covering Room DAOs, Keystore auth, InnerTube parsers, lyrics clock & translation, crossfade/queue/audio routing, error formatting, app auto-updater, backup serializer, Equalizer, Search, Library, Detail carousels, Update dialog, and Now Playing UI.
- **Zero Kotlin compiler warnings** and **zero actionable Android Lint warnings**.
- Automated **GitHub Actions CI** (`ci.yml`) and tag-triggered signed **Release APK** workflow (`release.yml`) with SHA-256 `checksums.txt`.

[Unreleased]: https://github.com/agungprasastia/musica/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/agungprasastia/musica/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/agungprasastia/musica/releases/tag/v1.0.0
