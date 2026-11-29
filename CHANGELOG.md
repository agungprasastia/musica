# Changelog

All notable changes to **Musica** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.0.0] - 2026-11-29

Initial stable release of **Musica** — a lightweight, Liquid Glass YouTube Music client for Android (`minSdk 26`, `targetSdk 37`).

### Added

#### Playback & Audio Engine
- **Media3 ExoPlayer Playback Service** with gapless timeline, `ChunkedDataSource`, multi-source stream resolution (including BotGuard PoToken support and API 26+ compatibility), and automatic `LastPlayed` session restore.
- **In-App DSP Equalizer** (`EqualizerScreen`) featuring Dynamic (`Warm / Bright`, `Mid Contour`, Wide/Focused bandwidth) and 5-band Manual modes, built-in presets, soft-clipping auto-limiter, L/R channel balance, and direct launch to the device's System Equalizer (`MusicFX`).
- **Dual-Player Equal-Power Crossfade**, Skip Silence, Playback Speed (`0.5×`–`2.0×`), Sleep Timer with fade-out (including End of Track), interactive drag-to-reorder Queue, Autoplay, and Audio Output Device Picker.

#### Now Playing & Synced Lyrics
- **Full-Bleed Now Playing Redesign** with unified shared-element artwork collapse/expand, selectable player backdrops (`Artwork`, `Mesh`, `Blur`), Full-Bleed vs. Framed cover art toggle, live lyric preview strip, and borderless audio quality indicator.
- **12-Provider Word & Syllable-Synced Lyrics Engine** with 60fps interpolated highlighting, progressive depth blur for unfocused lines, instrumental countdown indicators, manual timing offset adjustment, live translation/romanization, and long-press PNG lyric share card export.

#### Browsing, Search & Library
- **Home, Explore & Mixes** featuring the editorial *Top Picks for You* & instant station carousel, 4-row paged quick-pick shelves, Explore category directory, and personalized/guest Mixes.
- **Rich Search Experience** with live media typeahead suggestions, recent media entity cards (songs, artists, albums, playlists) alongside query history, filter chips, and infinite pagination.
- **Library & 2-Way YouTube Music Sync** with Google login (`FLAG_SECURE`-protected WebView, Android Keystore `AES-256-GCM` encrypted cookies), 4-card *Listening Pass* Replay carousel, Liked Songs, Listening History & Replay stats, local & synced playlists with pin-to-top, **Saved Albums & Playlists**, **Subscribed Artists**, and full-bleed Artist/Album/Playlist detail pages with in-page search and sorting.

#### Offline, Backup & Personalization
- **Foreground Offline Downloads** (`MusicaDownloadService`) with configurable download/Wi-Fi/cellular audio quality, Wi-Fi-only guard, collection downloads, and dynamic LRU audio cache management.
- **Full Local Backup & Restore (v2 JSON)** via Android Storage Access Framework (`musica-backup.json`) covering settings, local playlists, likes, history, saved collections, and subscribed artists.
- **3-Tier Liquid Glass Design System** with Kinetic Wave app branding, 2-step editorial onboarding, Light/Dark/System theme support, Frosted Glass & Reduce Animation toggles, and bilingual localization (**English** & **Bahasa Indonesia**).

### Improved & Optimized
- **90 Hz GPU Performance Pass:** Removed redundant full-resolution `RenderEffect` blur on `MeshGradientBackground` (`smootherstep` radial gradients widened for identical softness), conditionally gated root & detail `.hazeSource` captures, attached `playerHazeState` only while modal sheets are open, and recorded `backdropLayer` only during lyrics share selection.
  - Reduced Home scroll jank (Frosted Glass ON) from **4.59% to 2.03%** (`p95: 19 ms`) and Now Playing + Lyrics legacy jank from **43.19% to 8.32%** (`1.13%` jank) on a 90 Hz device.
- **Lean R8-Minified Release Build:** ~9.45 MB release APK with ~475 ms cold start while keeping R8 disabled in `debug` builds for fast development compiles.
- **UI Ergonomics & Contrast:** Refined Light Mode contrast, top protective scrim over bright detail artwork, modal hoisting over live refractive glass, and Settings live search.

### Fixed
- **Owned Editable YouTube Music Playlists:** Unwrapped `musicEditablePlaylistDetailHeaderRenderer`, isolated primary playlist tracks & continuations from secondary *Suggestions* shelves, added cover art fallback, and hid the redundant Save button on owned playlists.
- **Library Saved & Subscribed Persistence:** Rendered locally saved albums/playlists and subscribed artists in `LibraryScreen` with remote shelf deduplication and active `isPlaying` indicator propagation.
- **System Equalizer Launch & Reliability Sweep:** Fixed system equalizer intent launch behavior and resolved playback, crossfade, queue, download/cache eviction, network monitor, Room migration, and backup serialization edge cases identified during full-app RCA and live device QA.

### Testing & Quality
- **140 JVM unit tests** (`testDebugUnitTest`) and **41 Android instrumentation tests** (`connectedDebugAndroidTest`) covering Room DAOs, Keystore auth, InnerTube parsers, lyrics clock & translation, crossfade/queue/audio routing, backup serializer, Equalizer, Search, Library, and Now Playing UI.
- **Zero Kotlin compiler warnings** and **zero actionable Android Lint warnings**.
- Automated **GitHub Actions CI** (`ci.yml`) and tag-triggered **Release APK** workflow (`release.yml`).
