<div align="center">
  <img src="docs/icon.png" alt="Musica app icon featuring the Kinetic Wave mark" width="112" height="112" />
  <h1>Musica</h1>
  <p><strong>A fast, lightweight, Liquid Glass YouTube Music client for Android</strong></p>

  <p>
    <a href="https://github.com/agungprasastia/musica/actions/workflows/ci.yml">
      <img src="https://github.com/agungprasastia/musica/actions/workflows/ci.yml/badge.svg" alt="Android CI build status" />
    </a>
    <a href="https://github.com/agungprasastia/musica/releases">
      <img src="https://img.shields.io/github/v/release/agungprasastia/musica?style=flat-square&label=Release&color=FA2D48" alt="Latest GitHub release" />
    </a>
    <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Requires Android 8.0 or newer" />
    <img src="https://img.shields.io/badge/Kotlin-2.4-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Built with Kotlin 2.4" />
    <img src="https://img.shields.io/badge/Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose and Material 3" />
    <img src="https://img.shields.io/badge/Media3-1.11-FF6F00?style=flat-square" alt="AndroidX Media3 1.11" />
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-GPLv3-2E7D32?style=flat-square" alt="GNU General Public License v3.0" />
    </a>
  </p>

  <p>
    <a href="#screenshots">Screenshots</a> ·
    <a href="#features">Features</a> ·
    <a href="#performance">Performance</a> ·
    <a href="#tech-stack">Tech Stack</a> ·
    <a href="#building--testing-from-source">Build</a> ·
    <a href="#download">Download</a> ·
    <a href="CHANGELOG.md">Changelog</a>
  </p>
</div>

---

## Screenshots

<div align="center">
  <table>
    <tr>
      <td align="center">
        <img src="docs/screenshots/home.webp" alt="Musica Home screen with Top Picks, Recently Played, MiniPlayer, and Liquid Glass navigation bar" width="240" /><br />
        <sub><b>Home &amp; Liquid Glass Nav</b></sub>
      </td>
      <td align="center">
        <img src="docs/screenshots/now-playing.webp" alt="Musica Now Playing screen with full-bleed album art and live word-synced lyric preview" width="240" /><br />
        <sub><b>Now Playing</b></sub>
      </td>
      <td align="center">
        <img src="docs/screenshots/lyrics.webp" alt="Musica fullscreen synced lyrics view with progressive blur and dynamic backdrop" width="240" /><br />
        <sub><b>Synced Lyrics</b></sub>
      </td>
    </tr>
    <tr>
      <td align="center">
        <img src="docs/screenshots/explore.webp" alt="Musica Explore screen with Moods, Genres, and Charts cards" width="240" /><br />
        <sub><b>Explore &amp; Moods</b></sub>
      </td>
      <td align="center">
        <img src="docs/screenshots/library.webp" alt="Musica Library screen with Listening Pass stats, Downloads, History, Liked Songs, and Playlists" width="240" /><br />
        <sub><b>Library &amp; Listening Pass</b></sub>
      </td>
      <td align="center">
        <img src="docs/screenshots/equalizer.webp" alt="Musica in-app 7-band Manual and Dynamic DSP Equalizer" width="240" /><br />
        <sub><b>In-App DSP Equalizer</b></sub>
      </td>
    </tr>
  </table>
</div>

---

## Features

| Area | Highlights |
| :--- | :--- |
| **3-Tier Liquid Glass UI** | Downscaled refractive floating navigation bar, MiniPlayer, detached modal sheets & popover menus, specular capsule controls, Light/Dark/System themes, and a single Settings toggle for **Frosted Glass** or **Reduce Animation**. |
| **Playback & In-App DSP Equalizer** | Media3 ExoPlayer gapless playback, dual-player equal-power crossfade, in-app **Dynamic & 7-Band Manual DSP Equalizer** with presets, auto-limiter, L/R balance & System Equalizer (`MusicFX`) bridge, skip silence, playback speed (`0.5×`–`2.0×`), sleep timer with fade-out, drag-to-reorder queue, autoplay, and audio output picker. |
| **Now Playing & Synced Lyrics** | Full-bleed Now Playing with shared-element artwork collapse, selectable backdrops (`Artwork`, `Mesh`, `Blur`), live lyric preview strip, and a **12-provider word & syllable-synced lyrics engine** with 60fps highlighting, progressive blur, timing offset, live translation/romanization, and PNG lyric share cards. |
| **Discovery & Rich Search** | Editorial *Top Picks* & instant station carousel, Explore category directory, personalized & guest Mixes, live media typeahead suggestions, rich entity recent searches (songs, artists, albums, playlists), filter chips, and infinite pagination. |
| **Library & 2-Way YTM Sync** | `FLAG_SECURE`-protected Google sign-in with Android Keystore (`AES-256-GCM`) encrypted credentials, 4-card *Listening Pass* Replay stats, Liked Songs, Listening History, local & remote playlists with pin-to-top, **Saved Albums & Playlists**, **Subscribed Artists**, and full-bleed Detail pages with in-page search and sorting. |
| **Offline, Auto-Update & Backup** | Foreground `MusicaDownloadService` with quality & Wi-Fi guards, dynamic LRU audio cache, built-in **GitHub Releases Auto-Updater** with SHA-256 verification, full v2 JSON local backup/restore (`musica-backup.json`) via Storage Access Framework, and live **English** / **Bahasa Indonesia** switching. |

---

## Performance

Musica is engineered for fluid scrolling and low GPU overhead even on mid-range 90 Hz Android devices:

- **~9.5 MB** R8-minified release APK with **~475 ms** cold startup.
- **Conditional GPU Layers:** Haze backdrop capture and offscreen layers attach only when visible and needed, keeping mesh gradients blur-free with `smootherstep` radial math.
- **Verified Smoothness (90 Hz Release):** ~2% Home scroll jank with Frosted Glass enabled and ~1.1% jank across Now Playing, Synced Lyrics, and Queue.
- **Quality Gate:** 150 JVM unit tests, 45 Android instrumentation tests, and zero Kotlin compiler or actionable Android Lint warnings.

---

## Tech Stack

| Layer | Technologies |
| :--- | :--- |
| **UI & Rendering** | Kotlin `2.4.21`, Jetpack Compose (`BOM 2026.11.01`), Material 3, Haze `1.6.10`, Coil `3.0.4`, Palette `1.0.0` |
| **Audio & Playback** | AndroidX Media3 `1.11.1` (`ExoPlayer`, `MediaSessionService`, OkHttp `DataSource`, `DownloadManager`), custom DSP `AudioProcessor` |
| **Data & Networking** | Ktor `3.6.1`, OkHttp, Kotlinx Serialization `1.11.0`, Room `2.8.5`, DataStore Preferences `1.1.7`, Android Keystore (`AES-256-GCM`) |
| **Extraction** | InnerTubeX `v0.7.0`, NewPipeExtractor `v0.26.3`, QuickJS `1.0.14`, Jsoup `1.24.1` |
| **Build & CI** | AGP `9.5.2`, Gradle Kotlin DSL, KSP `2.3.14`, R8 Full Mode (release only), GitHub Actions |

---

## Project Structure

```text
app/src/main/java/com/music/musica/
├── core/         # Domain models, Room database, Keystore auth, network monitor, settings store
├── data/         # InnerTube client & parsers, stream resolvers, lyrics pipeline, downloads, backup, repositories
├── playback/     # Media3 playback service, DSP equalizer, dual-player crossfade, queue manager, autoplay, sleep timer
└── ui/           # 3-tier Liquid Glass components, Now Playing, synced lyrics, queue, and feature screens
```

---

## Building & Testing from Source

### Prerequisites

- Android Studio (latest stable) or **JDK 17+**
- Android SDK Platform **37** (`compileSdk 37.1`, `minSdk 26`, `targetSdk 37`)

### Gradle Commands

```bash
# Run JVM unit tests (150 tests)
./gradlew :app:testDebugUnitTest

# Run Android Lint
./gradlew :app:lintDebug

# Run on-device instrumentation tests (45 tests)
./gradlew :app:connectedDebugAndroidTest

# Build fast Debug APK (R8 disabled for rapid development)
./gradlew :app:assembleDebug

# Build R8-minified Release APK
./gradlew :app:assembleRelease
```

---

## Download

Download the latest APK and verify its SHA-256 checksum from **[GitHub Releases](https://github.com/agungprasastia/musica/releases)**.

- Requires **Android 8.0 (API 26)** or higher.
- Release builds are optimized with **R8 Full Mode** and resource shrinking (**~9.5 MB** APK).
- Built-in **Auto-Update** notifies you inside Musica when a new release is published and verifies the APK's SHA-256 checksum before installing.
- See [CHANGELOG.md](CHANGELOG.md) for the complete version history.

---

## License

Musica is free software licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) for full details.

## Disclaimer

Musica is an independent, open-source YouTube Music client and is not affiliated with, endorsed by, or connected to Google LLC or YouTube.
