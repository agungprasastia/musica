export interface LyricLine {
  timeSec: number;
  words: string[];
  romanized: string;
  translationEn: string;
  translationId: string;
}

export interface DemoTrack {
  id: string;
  title: string;
  artist: string;
  album: string;
  durationSec: number;
  qualityLabel: string;
  coverPath: string;
  coverAlt: string;
  provider: string;
  meshColors: [string, string, string, string];
  accentColor: string;
  lyrics: LyricLine[];
}

export const DEMO_TRACKS: DemoTrack[] = [
  {
    id: 'midnight-glass',
    title: 'Afterglow in Shibuya',
    artist: 'Yuki Tanabe',
    album: 'Nocturne Glass',
    durationSec: 214,
    qualityLabel: 'Opus 160 kbps',
    coverPath: 'artwork/album-ember.jpg',
    coverAlt: 'Crimson and amber light refracting through wet midnight glass',
    provider: 'Lyrics by BetterLyrics',
    meshColors: ['#FA2D48', '#B83318', '#3B1124', '#160B18'],
    accentColor: '#FA2D48',
    lyrics: [
      {
        timeSec: 0,
        words: ['雨の', '歩道に', 'ネオンが', '溶けて'],
        romanized: 'Ame no hodou ni neon ga tokete',
        translationEn: 'Neon melts across the rain-lit sidewalk',
        translationId: 'Neon larut di trotoar basah hujan',
      },
      {
        timeSec: 4,
        words: ['君の', '鼓動が', 'ガラスを', '揺らす'],
        romanized: 'Kimi no kodou ga garasu o yurasu',
        translationEn: 'Your heartbeat trembles through the window glass',
        translationId: 'Detakmu menggetarkan kaca jendela',
      },
      {
        timeSec: 8,
        words: ['夜明け', '前まで', '音が', '満ちてく'],
        romanized: 'Yoake mae made oto ga michiteku',
        translationEn: 'Sound fills the room until dawn breaks',
        translationId: 'Suara memenuhi ruang hingga fajar tiba',
      },
      {
        timeSec: 12,
        words: ['光る', '波間で', '息を', '重ねた'],
        romanized: 'Hikaru namima de iki o kasaneta',
        translationEn: 'Breathing together between waves of light',
        translationId: 'Menyatukan napas di antara gelombang cahaya',
      },
    ],
  },
  {
    id: 'velvet-horizon',
    title: 'Velvet Frequency',
    artist: 'Sora & The Echoes',
    album: 'Refractions',
    durationSec: 198,
    qualityLabel: 'Opus 128 kbps',
    coverPath: 'artwork/album-velvet.jpg',
    coverAlt: 'Deep violet and rose ribbed glass catching a sharp studio rim light',
    provider: 'Lyrics by LRCLIB',
    meshColors: ['#7B2FF7', '#D6286E', '#2A1044', '#12081F'],
    accentColor: '#C56BFF',
    lyrics: [
      {
        timeSec: 0,
        words: ['Hold', 'the', 'warmth', 'inside', 'the', 'room'],
        romanized: 'Hold the warmth inside the room',
        translationEn: 'Hold the warmth inside the room',
        translationId: 'Simpan hangatnya di dalam ruang',
      },
      {
        timeSec: 4,
        words: ['Every', 'chord', 'begins', 'to', 'bloom'],
        romanized: 'Every chord begins to bloom',
        translationEn: 'Every chord begins to bloom',
        translationId: 'Setiap akor mulai mekar perlahan',
      },
      {
        timeSec: 8,
        words: ['Low', 'lights', 'bend', 'across', 'the', 'floor'],
        romanized: 'Low lights bend across the floor',
        translationEn: 'Low lights bend across the floor',
        translationId: 'Cahaya redup membias di atas lantai',
      },
      {
        timeSec: 12,
        words: ['Play', 'the', 'chorus', 'just', 'once', 'more'],
        romanized: 'Play the chorus just once more',
        translationEn: 'Play the chorus just once more',
        translationId: 'Putar reffnya sekali lagi saja',
      },
    ],
  },
  {
    id: 'tidal-signal',
    title: 'Deep Tide Pulse',
    artist: 'Minji Park',
    album: 'Pacific Static',
    durationSec: 232,
    qualityLabel: 'AAC 256 kbps',
    coverPath: 'artwork/album-ocean.jpg',
    coverAlt: 'Bioluminescent cobalt and teal ocean waves beneath a dark twilight sky',
    provider: 'Lyrics by lrc.red',
    meshColors: ['#1E88E5', '#00A896', '#0D2A4A', '#071422'],
    accentColor: '#35C6FF',
    lyrics: [
      {
        timeSec: 0,
        words: ['푸른', '파도가', '밤을', '비추고'],
        romanized: 'Pureun padoga bameul bichugo',
        translationEn: 'Blue waves illuminate the quiet night',
        translationId: 'Ombak biru menerangi malam yang sunyi',
      },
      {
        timeSec: 4,
        words: ['우리의', '노래가', '멀리', '퍼져가'],
        romanized: 'Uriui noraega meolli peojyeoga',
        translationEn: 'Our melody drifts far across the bay',
        translationId: 'Melodi kita mengalir jauh melintasi teluk',
      },
      {
        timeSec: 8,
        words: ['고요한', '숨결이', '리듬이', '되어'],
        romanized: 'Goyohan sumgyeori rideumi doeeo',
        translationEn: 'Still breaths settle into a steady rhythm',
        translationId: 'Hembusan tenang menyatu menjadi ritme',
      },
      {
        timeSec: 12,
        words: ['별빛', '아래서', '다시', '시작해'],
        romanized: 'Byeolbit araeseo dasi sijakhae',
        translationEn: 'Starting once again beneath the starlight',
        translationId: 'Memulai kembali di bawah cahaya bintang',
      },
    ],
  },
];

export function formatClock(seconds: number): string {
  const safe = Math.max(0, Math.floor(seconds));
  const m = Math.floor(safe / 60);
  const s = safe % 60;
  return `${m}:${String(s).padStart(2, '0')}`;
}
