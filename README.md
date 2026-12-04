<div align="center">
  <img src="docs/icon.png" alt="Musica app icon featuring the monochrome Kinetic Wave mark" width="112" height="112" />
  <h1>Musica</h1>
  <p><strong>A fast, lightweight, Liquid Glass YouTube Music client for Android</strong></p>

  <p>
    <a href="https://musica-app.pages.dev">
      <img src="https://img.shields.io/badge/Website-musica--app.pages.dev-08090D?style=flat-square&logo=cloudflarepages&logoColor=white" alt="Musica website" />
    </a>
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
    <a href="https://musica-app.pages.dev">Website</a> ·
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
| **3-Tier Liquid Glass & Adaptive UI** | Optical AGSL 7-band refractive floating navigation bar (API 33+), scroll-folding inline MiniPlayer + glass orbs, zero-blur **Glass Performance Mode** fast path for mid-range 90 Hz phones, adaptive phone-landscape & tablet `FloatingGlassNavRail`, detached `LiquidGlassSheet` & `HeldContextMenu`, G2-continuous squircle geometry, tactile haptics, Light/Dark/System themes, and Reduce Animation support. |
| **Playback, Crossfade & In-App DSP EQ** | Media3 ExoPlayer gapless playback with 48 kHz Opus streaming, dual-player equal-power crossfade, per-track ReplayGain loudness normalization, in-app **Dynamic & 7-Band Manual DSP Equalizer** (16 presets, soft-clip auto-limiter, L/R balance, System `MusicFX` bridge), skip silence, `0.5×`–`2.0×` speed, fade-out sleep timer, drag-to-reorder queue, autoplay, cold-start Bluetooth/`MEDIA_BUTTON` resumption, and OEM Media Island / Now Bar integration. |
| **Now Playing & 12-Provider Synced Lyrics** | Full-bleed Now Playing with interactive shared-element artwork flight, selectable `Artwork`, `Mesh`, and `Blur` backdrops, live word-synced lyric preview strip, and a **12-provider word & syllable-synced lyrics engine** with VSync-paced highlighting, progressive depth blur, manual timing offset, live translation & romanization, and PNG lyric share cards. |
| **Discovery & Rich Search** | Editorial 7-style *Top Picks* & instant station carousel, Explore moods/genres/charts directory, personalized & guest Mixes, live media typeahead suggestions, rich entity recent searches, filter chips, row-level multi-word Settings search, and infinite pagination. |
| **Library & Encrypted 2-Way YTM Sync** | Optional `FLAG_SECURE` WebView Google sign-in with lazy off-Main Android Keystore (`AES-256-GCM`) encrypted credentials and Brand Channel support, 4-card *Listening Pass* Replay stats, Liked Songs, deduplicated Listening History, local & remote playlists with pin-to-top, **Saved Albums & Playlists**, and **Subscribed Artists**. |
| **Offline, Auto-Updater & JSON Backup** | Android 14+/15+ resilient `MusicaDownloadService` with quality & Wi-Fi guards, isolated stream/download LRU caches, built-in **GitHub Releases Auto-Updater** with SHA-256 & multi-signer verification, atomic v2 JSON local backup/restore (`MERGE` / `REPLACE`) via Storage Access Framework, and live **English** / **Bahasa Indonesia** switching. |

---

## Performance

Measured on a physical mid-range 90 Hz Android device (**Android 16 / API 36**) running the signed **R8 Full Mode** release APK (`~7.20 MB`, ARM-only ABIs):

| Metric | Before Optimization | After Optimization | Result |
| :--- | :---: | :---: | :--- |
| **Cold-Start RAM (T+5s, Total PSS)** | `223.6 MB` (`1` WebView) | **`~64 MB`** (`0` WebViews) | **-71% RAM** (lazy PoToken) |
| **Cold Start (`speed-profile`)** | `521 ms` median | **`413–455 ms`** | **-21% faster** · 0 Main-thread Keystore IPC |
| **Home Scroll — Glass Performance Mode (90 Hz)** | `57.09%` >16ms jank · GPU P50 `16.84 ms` | **`8.36%`** >16ms (`1.38%` VSync) · GPU P50 **`8–12 ms`** | **6.8× lower jank** · `0` missed VSyncs |
| **Now Playing Steady-State (5s, Playing)** | `462` GPU frames (`92.4 fps`) | **`101` GPU frames** (`30.0 fps` word sweep) | **-78% GPU frames** · `0` missed VSyncs |
| **Now Playing Idle (4s, Paused)** | `8` frames (`2.0 Hz`) | **`0` frames (`0.0 fps`)** | **Zero idle GPU wakeups** |

- **Quality Gate:** **462 JVM unit tests** (62 suites), **55 on-device Android instrumentation tests**, **0 Kotlin compiler warnings**, and **0 actionable Android Lint warnings**.

---

## Tech Stack

| Layer | Technologies |
| :--- | :--- |
| **UI & Rendering** | Kotlin `2.4.21`, Jetpack Compose (`BOM 2026.11.01`), Material 3, Haze `1.7.3`, Coil `3.0.4`, Palette `1.0.0`, AGSL `RuntimeShader` |
| **Audio & Playback** | AndroidX Media3 `1.11.1` (`ExoPlayer`, `MediaSessionService`, OkHttp `DataSource`, `DownloadManager`), custom SVF DSP `AudioProcessor` |
| **Data & Security** | Ktor `3.6.1`, OkHttp, Kotlinx Serialization `1.11.0`, Room `2.8.5`, DataStore Preferences `1.1.7`, Android Keystore (`AES-256-GCM`) |
| **Extraction** | InnerTubeX `v0.7.0`, NewPipeExtractor `v0.26.3`, QuickJS `1.0.14`, Jsoup `1.24.1` |
| **Build, Site & CI** | AGP `9.5.2`, Gradle Kotlin DSL, KSP `2.3.14`, R8 Full Mode (release), Astro 7 + Tailwind CSS v4 + Vitest (`site/`), GitHub Actions |

---

## Project Structure

```text
musica/
├── app/src/main/java/com/music/musica/
│   ├── core/       # Models, Room DB & migration safety net, lazy Keystore auth, network monitor, settings
│   ├── data/       # Off-Main InnerTube client, stream/PoToken resolvers, 12-provider lyrics, downloads, backup
│   ├── playback/   # Media3 playback service, DSP equalizer, crossfade, queue manager, autoplay, media resumption
│   └── ui/         # 3-tier Liquid Glass & AGSL shaders, Now Playing, synced lyrics, ViewModel controllers, screens
├── docs/           # Brand icon and real device screenshots (synced to site/)
└── site/           # Bilingual EN/ID Astro showcase, live Web Audio player demo, and Vitest verification suite
```

---

## Building & Testing from Source

### Prerequisites

- Android Studio (latest stable) or **JDK 17+**
- Android SDK Platform **37** (`compileSdk 37.1`, `minSdk 26`, `targetSdk 37`)

### Gradle Commands

```bash
# Verify JitPack checksums and run JVM unit tests (462 tests across 62 suites)
./gradlew :app:verifyJitPackChecksums :app:testDebugUnitTest

# Run Android Lint
./gradlew :app:lintDebug

# Run on-device / emulator instrumentation tests (55 tests)
./gradlew :app:connectedDebugAndroidTest

# Build fast Debug APK (R8 disabled for development)
./gradlew :app:assembleDebug

# Build signed R8 Full Mode Release APK (~7.2 MB, ARM-only ABIs)
./gradlew :app:assembleRelease
```

### Website (`site/`)

```bash
cd site
npm ci
npm test   # Vitest unit/hygiene tests + Astro static build + dist output checks
```

---

## Download

Download the latest signed APK and verify its SHA-256 checksum from **[GitHub Releases](https://github.com/agungprasastia/musica/releases)** or via the **[Musica Website](https://musica-app.pages.dev)**.

- Requires **Android 8.0 (API 26)** or higher.
- Release builds are optimized with **R8 Full Mode**, resource shrinking, and ARM-only native ABIs (**~7.2 MB** APK).
- Built-in **Auto-Updater** notifies you inside Musica when a new release is published and verifies the APK's SHA-256 checksum before installing.
- See [CHANGELOG.md](CHANGELOG.md) for the complete version history.

---

## License

Musica is free software licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) for full details.

## Disclaimer

Musica is an independent, open-source YouTube Music client and is not affiliated with, endorsed by, or connected to Google LLC or YouTube.
