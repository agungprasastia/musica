import { APP_TAG, DEFAULT_APK_SIZE_LABEL } from './app-meta';

export type Lang = 'en' | 'id';

export interface ScreenItem {
  id: string;
  tabEn: string;
  tabId: string;
  badge: string;
  glow: string;
  titleEn: string;
  titleId: string;
  descEn: string;
  descId: string;
  highlightsEn: [string, string, string];
  highlightsId: [string, string, string];
  image: string;
  altEn: string;
  altId: string;
}

export const REAL_SCREENS: ScreenItem[] = [
  {
    id: 'now-playing',
    tabEn: 'Now Playing',
    tabId: 'Sedang Diputar',
    badge: 'Full-Bleed + Mesh',
    glow: 'rgba(255, 138, 61, 0.34)',
    titleEn: 'Full-bleed artwork with shared-element fluidity',
    titleId: 'Sampul album penuh dengan transisi elemen halus',
    descEn:
      'Album art expands edge to edge with unified shared-element collapse, selectable Artwork, Mesh, or Blur backdrops, a live word-synced lyric strip, and instant audio output switching.',
    descId:
      'Sampul album tampil penuh dengan transisi elemen halus, pilihan latar Artwork, Mesh, atau Blur, cuplikan lirik sinkron langsung, dan pemilih perangkat output audio.',
    highlightsEn: [
      'Artwork, Mesh, and Blur dynamic player backdrops',
      'Live word-synced lyric preview right beneath the track title',
      'Drag-to-reorder queue, equal-power crossfade, and sleep timer',
    ],
    highlightsId: [
      'Pilihan latar dinamis Artwork, Mesh, dan Blur',
      'Pratinjau lirik sinkron tepat di bawah judul lagu',
      'Antrean seret untuk urutkan, crossfade, dan pengatur waktu tidur',
    ],
    image: 'screenshots/now-playing.webp',
    altEn: 'Musica Now Playing screen with full-bleed album art and live word-synced lyric preview',
    altId: 'Layar Sedang Diputar Musica dengan sampul penuh dan pratinjau lirik sinkron per kata',
  },
  {
    id: 'lyrics',
    tabEn: 'Synced Lyrics',
    tabId: 'Lirik Sinkron',
    badge: '12 Providers · 60 fps',
    glow: 'rgba(250, 45, 72, 0.32)',
    titleEn: 'Word and syllable lyrics synced at 60 fps',
    titleId: 'Lirik per kata dan suku kata sinkron di 60 fps',
    descEn:
      'Twelve lyric providers power word and syllable highlighting with progressive depth blur for unfocused lines, manual timing offset, live romanization and translation, and PNG share card export.',
    descId:
      'Dua belas penyedia lirik menghadirkan sorotan per kata dan suku kata dengan blur kedalaman progresif, offset waktu manual, romanisasi dan terjemahan langsung, serta ekspor kartu PNG.',
    highlightsEn: [
      '12-provider pipeline including lrc.red, BetterLyrics, LRCLIB, and YTM',
      'Live romanization and translation toggles right on screen',
      'Long-press any verse to render a clean PNG lyric share card',
    ],
    highlightsId: [
      'Jalur 12 penyedia termasuk lrc.red, BetterLyrics, LRCLIB, dan YTM',
      'Sakelar romanisasi dan terjemahan langsung di layar',
      'Tekan lama bait mana pun untuk mengekspor kartu lirik PNG',
    ],
    image: 'screenshots/lyrics.webp',
    altEn: 'Musica fullscreen synced lyrics view with progressive blur and dynamic backdrop',
    altId: 'Tampilan lirik sinkron layar penuh Musica dengan blur progresif dan latar dinamis',
  },
  {
    id: 'equalizer',
    tabEn: 'DSP Equalizer',
    tabId: 'Equalizer DSP',
    badge: '7-Band + Dynamic',
    glow: 'rgba(48, 209, 88, 0.28)',
    titleEn: 'Studio-grade DSP built right into Media3',
    titleId: 'DSP audio langsung di dalam mesin Media3',
    descEn:
      'Shape every frequency inside Musica with Dynamic tone contouring or 7-band Manual sliders from 60 Hz to 14 kHz, backed by 16 presets, soft-clip peak limiting, L/R balance, and System MusicFX handoff.',
    descId:
      'Atur karakter suara di dalam Musica dengan mode Dinamis atau slider Manual 7-band dari 60 Hz hingga 14 kHz, lengkap dengan 16 preset, auto-limiter, keseimbangan L/R, dan akses MusicFX sistem.',
    highlightsEn: [
      'Dynamic Warm/Bright + Mid Contour and 7-band Manual control (-12 to +12 dB)',
      '16 built-in presets with soft-clipping auto-limiter headroom protection',
      'Direct launch bridge to Android System Equalizer (MusicFX)',
    ],
    highlightsId: [
      'Kontur Dinamis Hangat/Cerah dan slider Manual 7-band (-12 s.d. +12 dB)',
      '16 preset bawaan dengan auto-limiter pencegah distorsi puncak otomatis',
      'Jembatan langsung ke Equalizer Sistem Android (MusicFX)',
    ],
    image: 'screenshots/equalizer.webp',
    altEn: 'Musica in-app 7-band Manual and Dynamic DSP Equalizer',
    altId: 'Equalizer DSP Manual 7-band dan Dinamis bawaan Musica',
  },
  {
    id: 'home',
    tabEn: 'Home & Glass Nav',
    tabId: 'Beranda & Kaca',
    badge: '3-Tier Liquid Glass',
    glow: 'rgba(250, 45, 72, 0.28)',
    titleEn: 'Editorial Top Picks behind floating glass chrome',
    titleId: 'Top Picks editorial di balik navigasi kaca melayang',
    descEn:
      'Top Picks carousels, recently played tracks, and 4-row quick picks glide cleanly beneath the downscaled refractive MiniPlayer and floating 5-tab Liquid Glass bar.',
    descId:
      'Karusel Top Picks, lagu baru diputar, dan rak Quick Picks mengalir halus di balik MiniPlayer kaca refraktif dan bilah navigasi Liquid Glass 5-tab.',
    highlightsEn: [
      'Editorial Top Picks and instant station carousels',
      'Floating glass MiniPlayer and 5-tab specular pill navigation bar',
      'Frosted Glass, zero-blur Glass Performance Mode, and Reduce Animation toggles',
    ],
    highlightsId: [
      'Karusel Top Picks editorial dan stasiun instan',
      'MiniPlayer kaca melayang dan bilah navigasi kapsul spekular 5-tab',
      'Sakelar Frosted Glass, Mode Performa Kaca tanpa blur, dan Reduce Animation',
    ],
    image: 'screenshots/home.webp',
    altEn: 'Musica Home screen with Top Picks, Recently Played, MiniPlayer, and Liquid Glass navigation bar',
    altId: 'Layar Beranda Musica dengan Top Picks, Baru Diputar, MiniPlayer, dan navigasi Liquid Glass',
  },
  {
    id: 'explore',
    tabEn: 'Explore & Search',
    tabId: 'Jelajah & Cari',
    badge: 'Typeahead + Mixes',
    glow: 'rgba(123, 47, 247, 0.30)',
    titleEn: 'Moods, regional charts, and rich entity search',
    titleId: 'Suasana hati, tangga lagu, dan pencarian entitas kaya',
    descEn:
      'Browse curated moods, genres, and charts, or search with live media typeahead suggestions, recent entity cards for songs, artists, albums, and playlists, and infinite pagination.',
    descId:
      'Telusuri suasana hati, genre, dan tangga lagu, atau cari dengan saran media langsung, kartu riwayat lagu, artis, album, playlist, serta paginasi tanpa batas.',
    highlightsEn: [
      'Curated Moods, Genres, and live Charts directory',
      'Media typeahead suggestions with rich recent entity cards',
      'Filter chips for songs, artists, albums, and playlists',
    ],
    highlightsId: [
      'Direktori Suasana Hati, Genre, dan Tangga Lagu terbaru',
      'Saran ketik media langsung dengan kartu entitas lengkap',
      'Filter cepat untuk lagu, artis, album, dan playlist',
    ],
    image: 'screenshots/explore.webp',
    altEn: 'Musica Explore screen with Moods, Genres, and Charts cards',
    altId: 'Layar Jelajah Musica dengan kartu Suasana Hati, Genre, dan Tangga Lagu',
  },
  {
    id: 'library',
    tabEn: 'Library & Sync',
    tabId: 'Pustaka & Sync',
    badge: 'AES-256-GCM',
    glow: 'rgba(214, 40, 110, 0.30)',
    titleEn: 'Two-way YouTube Music sync and Listening Pass',
    titleId: 'Sinkronisasi dua arah YouTube Music dan Listening Pass',
    descEn:
      'Sign in optionally via FLAG_SECURE WebView with Android Keystore AES-256-GCM encrypted credentials, inspect your 4-card Listening Pass Replay stats, and back up everything locally to JSON.',
    descId:
      'Masuk opsional lewat WebView FLAG_SECURE dengan kredensial terenkripsi Android Keystore AES-256-GCM, pantau statistik Listening Pass 4 kartu, dan cadangkan semuanya ke JSON lokal.',
    highlightsEn: [
      '4-card Listening Pass Replay stats carousel',
      '2-way synced playlists, Saved Albums, and Subscribed Artists',
      'Complete v2 JSON backup & restore via Storage Access Framework',
    ],
    highlightsId: [
      'Karusel statistik Replay Listening Pass 4 kartu',
      'Sinkronisasi playlist dua arah, Album Tersimpan, dan Artis Diikuti',
      'Cadangan & pemulihan lengkap JSON v2 lewat Storage Access Framework',
    ],
    image: 'screenshots/library.webp',
    altEn: 'Musica Library screen with Listening Pass stats, Downloads, History, Liked Songs, and Playlists',
    altId: 'Layar Pustaka Musica dengan statistik Listening Pass, Unduhan, Riwayat, Lagu Disukai, dan Playlist',
  },
];

export interface AppSpecItem {
  labelEn: string;
  labelId: string;
  valueEn: string;
  valueId: string;
}

export const APP_SPECS: AppSpecItem[] = [
  {
    labelEn: 'Android requirement',
    labelId: 'Kebutuhan Android',
    valueEn: 'Android 8.0+ (API 26 to 37)',
    valueId: 'Android 8.0+ (API 26 hingga 37)',
  },
  {
    labelEn: 'UI & language',
    labelId: 'Antarmuka & bahasa',
    valueEn: 'Kotlin 2.4.21 · Compose M3',
    valueId: 'Kotlin 2.4.21 · Compose M3',
  },
  {
    labelEn: 'Liquid Glass renderer',
    labelId: 'Mesin Liquid Glass',
    valueEn: 'Haze 1.7.3 (3-tier)',
    valueId: 'Haze 1.7.3 (3 tingkat)',
  },
  {
    labelEn: 'Playback & DSP audio',
    labelId: 'Audio & pemutar DSP',
    valueEn: 'Media3 1.11.1 · 10-slot SVF',
    valueId: 'Media3 1.11.1 · 10-slot SVF',
  },
  {
    labelEn: 'YouTube extraction',
    labelId: 'Ekstraksi YouTube',
    valueEn: 'InnerTubeX · NewPipe',
    valueId: 'InnerTubeX · NewPipe',
  },
  {
    labelEn: 'Storage & database',
    labelId: 'Penyimpanan lokal',
    valueEn: 'Room 2.8.5 · DataStore',
    valueId: 'Room 2.8.5 · DataStore',
  },
  {
    labelEn: 'Account security',
    labelId: 'Keamanan akun',
    valueEn: 'FLAG_SECURE · AES-256-GCM',
    valueId: 'FLAG_SECURE · AES-256-GCM',
  },
  {
    labelEn: 'Backup & updates',
    labelId: 'Cadangan & pembaruan',
    valueEn: 'JSON v2 (SAF) · SHA-256',
    valueId: 'JSON v2 (SAF) · SHA-256',
  },
  {
    labelEn: 'License',
    labelId: 'Lisensi',
    valueEn: 'GNU GPL v3.0',
    valueId: 'GNU GPL v3.0',
  },
];

export interface FaqItem {
  qEn: string;
  qId: string;
  aEn: string;
  aId: string;
}

export const FAQ_ITEMS: FaqItem[] = [
  {
    qEn: 'Do I need a Google account or API key to use Musica?',
    qId: 'Apakah saya harus masuk akun Google atau memakai API key?',
    aEn: 'No. Guest browsing, search, playback, 12-provider synced lyrics, offline downloads, and local playlists work right away. Signing in is optional and enables 2-way YouTube Music sync protected by FLAG_SECURE WebView and Android Keystore AES-256-GCM encryption.',
    aId: 'Tidak perlu. Menjelajah, mencari, memutar lagu, lirik sinkron 12 penyedia, unduhan offline, dan playlist lokal langsung berjalan. Masuk bersifat opsional untuk sinkronisasi dua arah YouTube Music yang dilindungi FLAG_SECURE dan enkripsi Android Keystore AES-256-GCM.',
  },
  {
    qEn: 'Which Android versions and refresh rates are supported?',
    qId: 'Versi Android dan refresh rate apa saja yang didukung?',
    aEn: `Musica supports Android 8.0 (API 26) through Android SDK 37. The signed R8 release APK stays compact (${DEFAULT_APK_SIZE_LABEL}) with ~64 MB startup RAM (-71%), ~415 ms cold start, and smooth 90 Hz+ scrolling (8.36% >16ms jank and 0 missed VSyncs in Glass Performance Mode).`,
    aId: `Musica mendukung Android 8.0 (API 26) hingga Android SDK 37. APK rilis R8 bertanda tangan tetap ringkas (${DEFAULT_APK_SIZE_LABEL}) dengan RAM awal ~64 MB (-71%), cold start ~415 ms, serta guliran 90 Hz+ yang halus (8,36% jank >16ms dan 0 frame terlewat di Mode Performa Kaca).`,
  },
  {
    qEn: 'How does the built-in GitHub Releases Auto-Updater work?',
    qId: 'Bagaimana cara kerja Auto-Updater GitHub Releases bawaan?',
    aEn: 'Musica checks GitHub Releases once per launch or manually from Settings, downloads the signed APK with live progress and cancellation, verifies its SHA-256 checksum against checksums.txt, and opens Android Package Installer safely.',
    aId: 'Musica memeriksa GitHub Releases sekali saat dibuka atau manual dari Pengaturan, mengunduh APK bertanda tangan dengan progres langsung, memverifikasi checksum SHA-256 terhadap checksums.txt, lalu menyerahkannya secara aman ke pemasang paket Android.',
  },
  {
    qEn: 'Can I switch to lightweight glass or back up my library?',
    qId: 'Bisakah memakai kaca ringan atau mencadangkan pustaka?',
    aEn: 'Yes. Settings provides instant toggles for Frosted Glass, zero-blur Glass Performance Mode, Reduce Animation, Dark/Light/System theme, and live English/Indonesian switching. You can also export and restore a full v2 JSON backup (musica-backup.json) via Android Storage Access Framework.',
    aId: 'Bisa. Pengaturan menyediakan sakelar instan untuk Frosted Glass, Mode Performa Kaca bebas blur, Reduce Animation, tema Gelap/Terang/Sistem, serta bahasa Inggris/Indonesia langsung. Anda juga dapat mengekspor dan memulihkan cadangan lengkap JSON v2 (musica-backup.json) lewat Storage Access Framework.',
  },
];

export interface SiteCopy {
  navPlayer: string;
  navFeatures: string;
  navBenchmarks: string;
  navDownload: string;
  navStar: string;
  heroSubtitle: string;
  heroCtaPrimary: string;
  heroCtaTry: string;
  heroCtaStar: string;
  playerHeading: string;
  playerSub: string;
  archHeading: string;
  archSub: string;
  archTile1Title: string;
  archTile1Desc: string;
  archTile2Title: string;
  archTile2Desc: string;
  archTile3Title: string;
  archTile3Desc: string;
  archTile4Title: string;
  archTile4Desc: string;
  archTile5Title: string;
  archTile5Desc: string;
  archTile6Title: string;
  archTile6Desc: string;
  featuresHeading: string;
  featuresSub: string;
  featuresInspect: string;
  featuresClose: string;
  benchHeading: string;
  benchSub: string;
  benchReplay: string;
  benchFoot: string;
  downloadHeading: string;
  downloadSub: string;
  downloadRecommended: string;
  downloadApkCta: string;
  downloadChecksums: string;
  downloadBuildHeading: string;
  copyCommand: string;
  copiedCommand: string;
  specsHeading: string;
  faqHeading: string;
  openHeading: string;
  openDesc: string;
  footerDownload: string;
  footerLegal: string;
}

export const TRANSLATIONS: Record<Lang, SiteCopy> = {
  en: {
    navPlayer: 'Player',
    navFeatures: 'Features',
    navBenchmarks: 'Performance',
    navDownload: 'Download',
    navStar: 'Star on GitHub',
    heroSubtitle:
      'Ad-free playback, 12-provider word-synced lyrics, a 7-band Media3 DSP equalizer, and conditional Liquid Glass in a free, open-source Kotlin app.',
    heroCtaPrimary: 'Download APK',
    heroCtaTry: 'Try live player',
    heroCtaStar: 'Star on GitHub',
    playerHeading: 'Try the live Android experience.',
    playerSub:
      'Pick a track, toggle word-synced Romaji and Translation, test the 7-band Media3 DSP equalizer with live audio preview, or explore Liquid Glass Home.',
    archHeading: 'What is inside Musica',
    archSub:
      'Native Kotlin 2.4, Jetpack Compose, AndroidX Media3 1.11, and Haze 1.7.3 tuned so Liquid Glass stays calm and responsive on everyday 90 Hz phones.',
    archTile1Title: '12-provider word-synced lyrics',
    archTile1Desc:
      'Word and syllable highlighting renders smoothly with progressive depth blur, timing offset controls, live romanization and translation, and long-press PNG lyric share cards.',
    archTile2Title: 'In-app 7-band & Dynamic DSP EQ',
    archTile2Desc:
      'Custom Media3 AudioProcessor shapes 60 Hz to 14 kHz with Dynamic tone contouring, 16 built-in presets, soft-clip auto-limiter, L/R balance, and System MusicFX bridge.',
    archTile3Title: 'Gapless playback & equal-power crossfade',
    archTile3Desc:
      'Dual ExoPlayer decks blend tracks smoothly without gaps, paired with skip silence, 0.5x to 2.0x playback speed, drag-to-reorder queue, and fade-out sleep timer.',
    archTile4Title: 'Conditional GPU Liquid Glass at 90 Hz',
    archTile4Desc:
      'Haze backdrop captures attach only while visible, Glass Performance Mode offers a zero-blur smoked glass fast path, and the compact R8 release APK is verified by 462 automated JVM unit tests.',
    archTile5Title: 'Encrypted 2-way YouTube Music sync',
    archTile5Desc:
      'Optional Google sign-in runs inside a FLAG_SECURE WebView with Android Keystore AES-256-GCM credentials, 4-card Listening Pass Replay stats, Saved Albums, and Subscribed Artists.',
    archTile6Title: 'Offline downloads, Auto-Updater & JSON backup',
    archTile6Desc:
      'Foreground MusicaDownloadService enforces Wi-Fi and quality guards with dynamic LRU caching, built-in GitHub Releases SHA-256 Auto-Updater, v2 JSON backup via SAF, and live EN/ID switching.',
    featuresHeading: 'Every screen, built for one hand',
    featuresSub: `Real captures from Musica ${APP_TAG} across Now Playing, Synced Lyrics, DSP Equalizer, Home, Explore, and Library. Click any phone to zoom.`,
    featuresInspect: 'Inspect full resolution capture',
    featuresClose: 'Close',
    benchHeading: 'Light on memory. Fluid at 90 Hz.',
    benchSub:
      'Measured on mid-range Snapdragon 680 / Android 16 (90 Hz) release hardware with lazy PoToken loading, zero-blur Glass Performance Mode, and VSync-paced Now Playing.',
    benchReplay: 'Replay comparison',
    benchFoot: `Measured on signed R8 Full Mode release APK (${APP_TAG}) with 462 JVM unit tests, 55 on-device Android instrumentation tests, and zero Kotlin or actionable Android Lint warnings.`,
    downloadHeading: 'Get Musica for your Android phone.',
    downloadSub:
      'Signed release APKs published directly on GitHub Releases with SHA-256 verification and built-in in-app Auto-Updater.',
    downloadRecommended: 'Recommended',
    downloadApkCta: 'Download APK',
    downloadChecksums: 'SHA-256 checksums',
    downloadBuildHeading: 'Build from source (JDK 17+ · Android SDK 37)',
    copyCommand: 'Copy command',
    copiedCommand: 'Copied',
    specsHeading: 'At a glance.',
    faqHeading: 'Questions & answers.',
    openHeading: 'Built in the open',
    openDesc:
      'Musica is free and open source under the GNU GPL v3.0: native Kotlin, Jetpack Compose, and Media3 with zero ads or trackers. Bug reports, Indonesian and English refinements, and pull requests are welcome.',
    footerDownload: 'Download',
    footerLegal:
      'Free and open source under the GNU GPL v3.0. YouTube Music is a trademark of Google LLC; Musica is an independent open-source Android client.',
  },
  id: {
    navPlayer: 'Pemutar',
    navFeatures: 'Fitur',
    navBenchmarks: 'Performa',
    navDownload: 'Unduh',
    navStar: 'Bintang di GitHub',
    heroSubtitle:
      'Pemutaran bebas iklan, lirik sinkron 12 penyedia per kata, equalizer DSP 7-band Media3, dan Liquid Glass bersyarat dalam aplikasi Kotlin sumber terbuka.',
    heroCtaPrimary: 'Unduh APK',
    heroCtaTry: 'Coba player',
    heroCtaStar: 'Bintang di GitHub',
    playerHeading: 'Coba langsung pengalaman Androidnya.',
    playerSub:
      'Pilih lagu, nyalakan Romanisasi dan Terjemahan pada lirik sinkron, uji equalizer DSP 7-band Media3 lengkap dengan audio langsung, atau jelajahi Beranda Liquid Glass.',
    archHeading: 'Di dalam Musica',
    archSub:
      'Kotlin 2.4 native, Jetpack Compose, AndroidX Media3 1.11, dan Haze 1.7.3 yang disetel agar Liquid Glass tetap mulus di ponsel 90 Hz harian.',
    archTile1Title: 'Lirik sinkron 12 penyedia per kata',
    archTile1Desc:
      'Sorotan per kata dan suku kata berjalan halus dengan blur kedalaman progresif, pengatur offset waktu, romanisasi serta terjemahan langsung, dan ekspor kartu lirik PNG.',
    archTile2Title: 'Equalizer DSP 7-band & Dinamis bawaan',
    archTile2Desc:
      'Media3 AudioProcessor kustom mengatur 60 Hz hingga 14 kHz dengan kontur Dinamis, 16 preset bawaan, auto-limiter, keseimbangan L/R, dan jembatan MusicFX sistem.',
    archTile3Title: 'Putar gapless & crossfade equal-power',
    archTile3Desc:
      'Dua dek ExoPlayer menyambung lagu mulus tanpa jeda, lengkap dengan lewati hening, kecepatan 0,5x hingga 2,0x, antrean seret-urut, dan timer tidur fade-out.',
    archTile4Title: 'Liquid Glass GPU bersyarat di 90 Hz',
    archTile4Desc:
      'Tangkapan latar Haze hanya aktif saat terlihat, Mode Performa Kaca memberi jalur cepat kaca asap tanpa blur, dan APK rilis R8 yang ringkas terverifikasi oleh 462 tes unit JVM otomatis.',
    archTile5Title: 'Sinkronisasi dua arah YouTube Music terenkripsi',
    archTile5Desc:
      'Login Google opsional berjalan di WebView FLAG_SECURE dengan kredensial Android Keystore AES-256-GCM, kartu statistik Listening Pass, Album Tersimpan, dan Artis Diikuti.',
    archTile6Title: 'Unduhan offline, Auto-Updater & cadangan JSON',
    archTile6Desc:
      'MusicaDownloadService menjaga batas Wi-Fi dan kualitas dengan cache LRU dinamis, Auto-Updater SHA-256 GitHub Releases, cadangan JSON v2 via SAF, serta ganti bahasa EN/ID langsung.',
    featuresHeading: 'Setiap layar, nyaman satu tangan',
    featuresSub: `Tangkapan layar asli dari Musica ${APP_TAG} mulai dari Sedang Diputar, Lirik Sinkron, Equalizer DSP, Beranda, Jelajah, hingga Pustaka. Klik ponsel untuk memperbesar.`,
    featuresInspect: 'Lihat tangkapan layar penuh',
    featuresClose: 'Tutup',
    benchHeading: 'Hemat memori. Halus di 90 Hz.',
    benchSub:
      'Diukur pada perangkat rilis Android 16 kelas menengah Snapdragon 680 (90 Hz) dengan PoToken lazy, Mode Performa Kaca bebas blur, dan Now Playing terukur VSync.',
    benchReplay: 'Ulangi perbandingan',
    benchFoot: `Diukur pada APK rilis bertanda tangan R8 Full Mode (${APP_TAG}) dengan 462 tes unit JVM, 55 tes instrumentasi Android di perangkat fisik, dan nol peringatan Kotlin maupun Android Lint.`,
    downloadHeading: 'Pasang Musica di ponsel Android Anda.',
    downloadSub:
      'APK rilis bertanda tangan langsung dari GitHub Releases lengkap dengan verifikasi SHA-256 dan Auto-Updater bawaan di dalam aplikasi.',
    downloadRecommended: 'Disarankan',
    downloadApkCta: 'Unduh APK',
    downloadChecksums: 'Checksum SHA-256',
    downloadBuildHeading: 'Kompilasi dari kode sumber (JDK 17+ · Android SDK 37)',
    copyCommand: 'Salin perintah',
    copiedCommand: 'Tersalin',
    specsHeading: 'Ringkasan teknis.',
    faqHeading: 'Tanya jawab.',
    openHeading: 'Dibangun secara terbuka',
    openDesc:
      'Musica gratis dan sumber terbuka di bawah lisensi GNU GPL v3.0: Kotlin native, Jetpack Compose, dan Media3 tanpa iklan maupun pelacak. Laporan bug, terjemahan, dan pull request sangat diterima.',
    footerDownload: 'Unduh',
    footerLegal:
      'Gratis dan sumber terbuka di bawah GNU GPL v3.0. YouTube Music adalah merek dagang Google LLC; Musica adalah klien Android sumber terbuka yang independen.',
  },
};
