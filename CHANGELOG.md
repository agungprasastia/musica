# Changelog

All notable changes to **Musica** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.3.2] - 2027-01-01

### Security
- **Security, WebView, Backup & Updater Hardening (`#103`):**
  - Hashed `InnerTubeXSource` cache filenames with SHA-256, verified canonical cache directory boundaries, and enforced a 5 MiB read cap with safe `.tmp` cleanup.
  - Guarded `PlayerDeepLink` and `MusicaMediaButtonReceiver` against `BadParcelableException` from untrusted third-party intents.
  - Hardened `FullBackupSerializer` with a `KNOWN_V1_SETTINGS_KEYS` allowlist, `https://`-only thumbnail URL checks, bounded ID/text/list/duration sanitization, mutually exclusive like/dislike normalization, `remoteSongCount` preservation, and `importMutex`.
  - Hardened `PoTokenWebViewProvider`, `BotGuardCodec`, and `YtMusicLoginWebView` with one-shot JS bridge guards, bounded snapshot/body sizes, `60..86400s` TTL clamping, disabled third-party cookies, narrowed HTTPS-only (`:443`) login allowlist, full `WebStorage`/cache/history cleanup on release, and session capture origin re-verification.
  - Required `FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP` for trusted system MediaSession packages, stripped `X-Goog-Visitor-Id` and `Proxy-Authorization` across origins, enforced HTTPS `:443` without userinfo on tracking URLs, and hardened `AppUpdateChecker` with `downloadMutex`, partial APK cleanup on copy failure, 1 MiB release JSON cap, and strict GitHub release URL checks.

### Fixed
- **Library Card Subtitle Clipping & Remote Playlist Song Count (`#101`, `#102`):** Kept library card subtitle descenders inside clipped bounds and displayed the real synced song count for remote YouTube Music playlists without sync-race corruption.
- **Playback, Service Lifecycle, Cache & Streaming (`#103`):**
  - Released `MediaController` via `PlayerController.disconnect()` on task removal so swiping Musica from Recents cleanly clears the playback service and notification.
  - Replaced `System.nanoTime()` play-history tokens with a monotonic `AtomicLong`, added cancellable OkHttp extraction in `NewPipeFallbackSource`, and added a lock-free `isStreamCached()` key index plus saturation/eviction accounting fixes in `DynamicLruCacheEvictor`.
  - Threw `EOFException` on exhausted empty `ChunkedDataSource` ranges, respected YouTube `expire=` URL timestamps with a 2-minute margin, and fixed `pendingResumePositionMs`, retry reset, mid-fade crossfade swap, `failedUpcoming`, `clearIfLatest`, `maybeFetchAutoplay`, and `removeQueueItem` edge cases.
- **Offline Downloads, Settings, Database Scale & Lyrics (`#103`):**
  - Fixed `DownloadRepository.reconcileFromManager()` reading Media3 `DownloadIndex` off-main so completed and failed resumable downloads are preserved across app kills, with strict cached-byte verification and incremental completion checks.
  - Hardened `SettingsStore` with transient `IOException` `retryWhen` recovery, synchronized Wi-Fi-only mirror seeding, and `Float.NaN`/`Infinity` guards.
  - Added lossless Room migration **v5 → v6** (`MIGRATION_5_6`) creating 4 hot-path indices (`songs(isLiked, likedAtMs)`, `songs(isDisliked)`, `playlist_songs(playlistId, position)`, `downloads(status, updatedAtMs)`), serialized library syncs with `syncMutex`, raised Liked Songs pagination to 150 pages, guarded playlist add/remove races, added `fd.sync()` before atomic snapshot renames, and keyed Replay artist aggregation by `browseId`.
  - Replaced quadratic QRC lyrics regex with a strictly linear O(N) scanner, added LRC `[offset:+/-ms]` support, eliminated duplicate `BiniLyrics.identify()` calls, added 300ms mirror hedging in `LyricsPlusProvider`, added catalog validation to Musixmatch/KuGou, surfaced cached lyrics immediately, and fixed lyric offset persistence across track skips and provider switches.
- **InnerTube Parsers, Gestures, Controllers & UI (`#103`):**
  - Fixed Artist "See All" (`MPAD*`) and Charts (`FEmusic_*`) grid drops, blank `directVideoId` masking `overlayVideoId`, multi-column duration extraction, and highest-resolution thumbnail selection.
  - Fixed `NowPlayingDeck` short vertical drag dismissal & interrupted drag cleanup, guarded controller `finally` loading flags against stale job clobbering, serialized async playback actions, refreshed open remote playlists on song add, fixed `loadMoreDetail` duplicate `setVideoId` handling, guarded cold-start `signOut()`/`ensureExploreLoaded()`, and reset scroll positions on lyrics provider switch and search filter/query changes.

### Changed
- **Dead-Code & Warning Cleanup (`#103`):** Removed verified unused symbols, unused UI/Composable parameters, redundant modal handlers, unused imports, and unused string resources — verified with **564/564 JVM unit tests**, **0 code/resource Android Lint warnings**, and green Android 13 emulator instrumentation tests.

## [1.3.1] - 2026-12-30

### Fixed
- **Shuffle at Queue End (`#92`):** Turning shuffle on while the current track sits at or near the end of the queue now pulls unplayed earlier tracks into the upcoming queue and shuffles them, instead of leaving nothing to shuffle. Played tracks stay in "Previously played", manually queued tracks keep their order, AutoPlay stays at the tail, and turning shuffle off restores the original playlist order.
- **Lyrics Credit Headers (`#93`):** Provider title and credit header lines (for example "Lyrics by:" / "Composed by:" lines from BetterLyrics Portato) are stripped from synced lyrics for every provider, including lyrics already in cache, so they no longer appear as lyric lines.
- **Permanent Track Errors (`#94`):** A permanently unplayable track (age-restricted, geo-blocked, or deleted) now auto-skips to the next track within the auto-skip budget instead of stopping the whole queue; `LoginRequired` still stops immediately. The auto-skip budget now only resets after a track has genuinely played for 5 seconds or on manual actions, so repeated failures cannot skip through a queue indefinitely.

## [1.3.0] - 2026-12-29

### Added
- **Remove from Playlist (`#86`, fixes `#84`):** Songs can now be removed from local playlists and owned YouTube Music playlists from the song actions menu (Liked Songs excluded). Duplicate entries remove the exact instance tapped, removals roll back locally if the remote request fails (including consecutive offline removals), and double-taps cannot trigger a second removal.

### Fixed
- **Queue History Label (`#85`, fixes `#84`):** Tapping a track mid-playlist no longer labels every preceding context track "Previously played". Only tracks actually played in the session get that label; unplayed context tracks sit under the new "Earlier in queue" section, and the labels survive app restarts.
- **Playback Transitions (`#87`):** Crossfade into short tracks is capped by the next track's duration, the sleep-after-track timer cancels an active crossfade instead of swapping mid-fade, pressing Play after a playback error retries immediately, and cancelled AutoPlay fetches no longer append to the queue.
- **Stream Resolve & Sign-Out (`#88`):** Stream resolution now budgets time per phase so the fallback source keeps enough of the 20-second window, permanent-error negative caching no longer blocks signed-in playback, library sync no longer prunes local items when a remote section comes back empty, and a sign-out whose session clear failed to commit is finished on next startup instead of silently signing back in with a wiped library.
- **Accessibility (`#89`):** Queue Clear, lyrics Cancel/Share, and search add-to-queue touch targets now reach 48dp, Reduce Animation is respected in scroll behavior, headings expose proper semantics, and EQ controls have TalkBack labels (EN+ID). Six smaller icon buttons remain below 48dp and are tracked in `#90`.

### Changed
- **Dependency & CI Upgrades (`#78`–`#83`):** Kotlin (`2.4.21 -> 2.5.0`), Jetpack Compose BOM (`2026.11.01 -> 2026.12.00`), `kotlinx-serialization-json` (`1.11.0 -> 1.13.0`), DataStore Preferences (`1.1.7 -> 1.3.0`), Gradle wrapper (`9.6.0 -> 9.9.3`), and `actions/setup-node` (`v6 -> v7`). Note: the Kotlin 2.5.0 / KSP / AGP 9.5.2 pairing is outside Kotlin's fully supported AGP range; CI (unit tests, Lint, debug+release APK, emulator instrumentation) is green, but on-device verification before release is recommended.

## [1.2.0] - 2026-12-04

### Added
- **Refined Queue, Shuffle & Repeat Semantics (`#73`):** Improved shuffle, repeat, and autoplay queue behavior for predictable queue ordering across track taps, backward skips, unshuffle, and autoplay handoffs.
- **Redesigned Project Website & Clean Release Captures (`#76`):** Rebuilt `site/` with an interactive refractive Liquid Glass acoustic-wave canvas canopy, morphing ScrollSpy navbar, 6 off-screen-paused Bento vignettes, a 6-column real screenshot gallery with native `<dialog closedby="any">` Lightbox, fresh status-bar-free WebP captures (`docs/screenshots/`), and Gradle-driven single-source version synchronization.

### Changed
- **Monochrome Brand Icon (`#75`):** Recolored Musica's Kinetic Wave launcher icon (`ic_launcher_foreground`/`ic_launcher_background`, adaptive/legacy WebP mipmaps, `docs/icon.png`, `site/public/icon.png`) and Home header brand emblem (`MusicaBrandEmblem`) to pure monochrome (`#FFFFFF` on `#08090C` / `onSurface`).
- **Dependency & CI Upgrades (`#65`–`#72`):** Updated Coil (`3.0.4 -> 3.6.3`), Haze (`1.6.10 -> 1.7.3`), `kotlinx-coroutines` (`1.10.2 -> 1.11.0`), Ktor (`3.6.1 -> 3.6.2`), AndroidX AppCompat (`1.7.1 -> 1.8.0`), and GitHub Actions (`checkout@v7`, `setup-node@v6`, `wrangler-action@v4`).

### Improved & Optimized
- **Streaming, InnerTube & Thumbnail Pipeline (`#74`):**
  - Hardened `StreamResolver` and `OkHttpStreamProber` with shared monotonic clocks, short chunked-body detection without `clen`, bounded LRU `MintedClientTracker`, and clean cache generation invalidation.
  - Added global Coil `YouTubeThumbnailFallback` step-down (`maxresdefault -> sddefault -> hqdefault`) caching only permanent HTTP 404/410 misses, and removed eager cold-start `InnerTubeXSource` WebView prewarm in favor of lazy on-demand PoToken initialization on first playback.
  - Moved `SettingsStore` Wi-Fi-only mirror synchronization onto `Dispatchers.IO` with serialized writes, wired `LiveEqOverlay` (`vm.settings`) directly into Settings and Equalizer screens without dropping pending Tone/Band/Balance edits across toggles or mode switches, and switched `MusicaPlaybackService` upcoming timeline updates to minimal diffs.
- **Startup, Memory & 90 Hz Runtime Performance (Device Profiling):**
  - Moved all `MusicaInnertubeClient` HTTP/JSON parsing onto `Dispatchers.IO` and switched `KeystoreAuthStore` to lazy off-Main initialization (`eagerLoad = false`) with lock-free publication ordering (`isLoaded` / `startupReady` / `ensureAuthLoadedOffMain()`), eliminating cold-start Main-thread Keystore2 Binder IPC while keeping cold-start playback resumption, downloads, Top Picks, Mixes, and Library free of guest-auth races.
  - Eliminated eager cold-start Chromium `WebView` PoToken prewarm, cutting cold-start total PSS RAM by **-71%** (`223.6 MB -> ~63–64 MB`, `WebViews: 0` at T+5s) and reducing `speed-profile` cold start to **`413–455 ms`** on mid-range Snapdragon 680 / Android 16 hardware.
  - Reworked **Glass Performance Mode** (`GlassRenderTier.LIGHTWEIGHT_GLASS`) into a true zero-blur, high-contrast smoked glass fast path (cutting 90 Hz Home scroll `>16ms` jank from `57.09% -> 8.36%`, VSync jank to `1.38%`, and GPU P50 from `16.84 ms -> 12.34 ms`), deferred Frame #1 AGSL backdrop capture, gated unused `FloatingGlassNavBar` offscreen pill exports, and removed the dead `ROUNDED_RECT_REFRACTION_AGSL` shader.
  - Added `LocalBackgroundContentOccluded` (`compositionLocalOf`) + occluded root draw-skip (guarded by `nowPlayingMounted`), VSync sleep pacing in `LyricClock` (`30 ms` preview / `14 ms` full lyrics), single-pass `additiveChrome` vibrancy on `ThinSlider`, static `reduceAnimation` path in `SweptLyricLine`, cached steady-state `artworkBottomFade` brush, and Search focus clearing across all 6 dismiss paths — cutting Now Playing steady-state GPU frames by **-78%** (`462 -> 101` frames / 5s, locked `30.0 FPS` during word-synced sweep, `0` missed VSyncs) and paused wakeups to **`0.0 FPS`**.

### Fixed
- **Playback, MediaSession & DSP Reliability (`#74`):**
  - Stabilized dual-player crossfade MediaSession swaps with `StableSessionPlayer` invariant guards (`isLoading`/`playerError`), kept `EqualizerProcessor.onConfigure()` pure until `onFlush()` for clean gapless format transitions, and aligned offline error recovery (`resolveDataSpec` fail-fast `FileNotFoundException`, `awaitDownloadIndexReady()`, and `dispatchPlaybackErrorDecision` offline checks).
  - Implemented 3-argument `onPlaybackResumption(..., isForPlayback)` respecting pending account cleanup, tagged `PlaybackProgress` with `videoId` to eliminate stale lyrics durations across track switches, fixed 0-arg `seekToDefaultPosition()` forwarding and relative queue-window external seeks, and ordered stop-after-track pause before cancelling the sleep timer.
- **Account Transitions, Library Sync & Offline Downloads (`#74`):**
  - Guarded `MusicaInnertubeClient` (`sessionScope`, `visitorData`, and 401/403 retries — preserving adopted Brand Channel/secondary-account scope across shell refreshes and skipping non-idempotent 403 retries), `InnerTubeXSource` (`authUser` + `dataSyncId` sync), `PlaybackTracker` (synchronized session state transitions), `YtMusicRepository` caches/detail invalidations, and `LibraryRepository` playlist transactions with session/account generation tokens so in-flight requests never leak across sign-out, account switch, or Brand Channel changes.
  - Hardened `FullBackupSerializer` against malformed non-integer `schemaVersion` values and unrelated JSON objects containing `"settings"`, preserved `onboardingCompleted` across partial/legacy backup imports, fixed `SafeMigrationOpenHelper` recovery on canonical `"database disk image is malformed"` SQLite errors, and enforced full-disk `SharedPreferences.Editor.commit()` return checks in `KeystoreAuthStore`.
  - Recovered cleanly when `saveSession()` fails during onboarding, sign-in, account switch, or same-account Brand Channel re-login (resetting onboarding lock state and showing `LiquidGlassSnackbarHost` feedback on the onboarding screen).
  - Hardened `MusicaDownloadService` against headless/prefix-missing partial cache splicing via `FreshProgressiveDownloader` and `startsAtZero` checks, fixed `DownloadStateEngine` epoch cleanup on terminal and `STATE_REMOVING` transitions, serialized `AppUpdateChecker` download/cancel attempts, and preserved WAL/journal consistency in Android Auto Backup rules.
  - Added Android 14+/15+ `dataSync` foreground-service timeout and `PlatformSchedulerService` resilience (`MusicaDownloadService.onTimeout` / `ForegroundServiceStartNotAllowedException` fallback preserving foreground `ACTION_RESUME_DOWNLOADS`/`ACTION_ADD_DOWNLOAD`/`ACTION_RESTART` execution and `ON_RESUME` recovery after `DownloadManager.isInitialized`, manifest `<service>` registration, `AudioCacheProvider` off-Main lazy playback cache attachment with independent `streamCache`/`downloadCache` fault isolation and environmental error preservation during `SimpleCache.checkInitialization()` corruption recovery, fail-closed `wifiOnlyDownloads` mirror preservation across DataStore I/O errors, off-Main cache warm/removal, and API 28+ multi-signer APK metadata verification in `AppUpdateChecker`).
- **Playback Resumption, Queue Integrity & Audio Focus (Release Hardening):**
  - Guarded cold-start `MEDIA_BUTTON` FGS launches with `MusicaMediaButtonReceiver`, promoted deferred fallback FGS on 3s online prefetch timeout, suppressed Media3's post-failure fallback play on rejected/offline resumption without disabling FGS pause timeouts, preserved `StopWithError` resume positions across `STATE_IDLE`, and enforced `isPlaybackOngoing()` + active/buffering/transient-focus-loss checks in `onTaskRemoved()`.
  - Fixed `RepeatMode.ALL` tail `USER_QUEUE` consumption, monotonic tier ordering on backward skips/jumps, `AUTOPLAY` history retention on unshuffle, controller `SessionResult` retry in `PlayerController`, active-shuffle preservation across track taps, audio focus handoff ordering on crossfade swap, and clearing `AutoplayController` session history across account transitions.
- **Lyrics Pipeline & UI Stability (`#74` + Release Hardening):**
  - Isolated `SharedDocuments` transport failures in `Result` under a cancellable child `SupervisorJob` + `supervisorScope` so a failing or stalled document fetch never kills or stalls sibling providers; preserved user `offsetMs` across cache upgrades and `forceRefresh`, anchored multi-timestamp A2 ELRC chorus leading words accurately, and fixed negative-offset `LyricClock` playback rate.
  - Hardened `PoTokenWebViewProvider` lock-free in-flight timeout tracking and transient WebView-update cooldowns, added 1–2 MiB response bounds and HTTPS-only link guards across lyrics and translation clients, enabled `FLAG_SECURE` and per-attempt retry isolation during `YtMusicLoginWebView`, fixed `local_*` playlist routing, route-transition & `HeldContextMenu` exit `BackHandler` precedence, transition concurrency (`AtomicBoolean` + `updateTransition`), API 26–30 Haze offscreen capture gating with solid/scrim surface fallbacks, Home load-more spinner/retry footer, `pendingBackupImport` + `backupNotice` survival across config/language changes, and `site/` release asset selection/hydration.
  - Fixed `ArtworkPaletteExtractor` waiter cancellation ANR loop, removed unsafe manual `Bitmap.recycle()` in `LyricsShareSheet`, hardened `AppBackdrop`/`OpticalGlassModifier` coordinates across visibility toggles, rethrew `CancellationException` around backdrop capture, and fixed site component hydration/accessibility (`site/`).
- **UI & Adaptive Layout Polish (Device E2E):**
  - Upgraded `SettingsScreen` search to row-level and combined section+row multi-word matching (`shouldShowSettingsRow`) with dynamic divider gating, and made **Glass Performance Mode** visible on all API 31+ RenderEffect devices.
  - Enabled phone-landscape `FloatingGlassNavRail` (`>= 320dp` height with compact vertical sizing) paired with symmetric `WindowInsets.safeDrawing.only(WindowInsetsSides.End)` content padding so top-right actions (such as Library `+`) clear landscape 3-button navigation bars cleanly.
  - Fixed `360dp` Indonesian header/footer truncation in `DownloadsScreen` and `LibraryReplayPassCarousel`, and added adaptive `LocalWindowInfo`-based top clearance in `LiquidGlassSheet` to prevent overlapping Now Playing drag handles.

### Security
- **MediaSession, Redirect & Login WebView Hardening (`#74`):**
  - Hardened `MusicaPlaybackService.evaluateControllerAccess` to require `uid == ownUid` for notification controllers and `isPackageNameVerified` for automotive/system packages while declaring `<queries>` visibility for trusted watch, car, Assistant, and Bluetooth companions.
  - Enforced port-aware HTTPS cross-origin auth header stripping in `HttpClients`, added store-level locking and atomic commits in `KeystoreAuthStore`, and replaced the `YtMusicLoginWebView` host regex with an explicit allowlist of official Google domains parsed via OkHttp `HttpUrl` (blocking untrusted TLDs and embedded userinfo while allowing valid OAuth query characters).

### Testing & Quality
- **Expanded JVM & On-Device Test Suite (`#74` + Release Hardening):** Grew the suite to **462 JVM unit tests** across **62 test suites** and **55 Android instrumentation tests** verified on physical Android 16 hardware (adding `HttpClientsTest`, `YouTubeThumbnailFallbackTest`, `ArtistPortraitResolverTest`, `LibraryRepositoryTest`, `TopPicksCacheStoreTest`, `PlaybackErrorPolicyTest`, `StableSessionPlayerTest`, `YtMusicLoginWebViewTest`, and release-hardening/startup-concurrency/search-matcher regression coverage), passing with **0 Kotlin compiler warnings**, **0 actionable Android Lint warnings**, R8 release APK verification (`7.20 MB`), and `site/` Vitest + Astro checks.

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

[Unreleased]: https://github.com/agungprasastia/musica/compare/v1.3.2...HEAD
[1.3.2]: https://github.com/agungprasastia/musica/compare/v1.3.1...v1.3.2
[1.3.1]: https://github.com/agungprasastia/musica/compare/v1.3.0...v1.3.1
[1.3.0]: https://github.com/agungprasastia/musica/compare/v1.2.0...v1.3.0
[1.2.0]: https://github.com/agungprasastia/musica/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/agungprasastia/musica/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/agungprasastia/musica/releases/tag/v1.0.0
