export interface EqBand {
  id: string;
  freqHz: number;
  label: string;
}

export const EQ_BANDS: EqBand[] = [
  { id: 'b60', freqHz: 60, label: '60' },
  { id: 'b150', freqHz: 150, label: '150' },
  { id: 'b400', freqHz: 400, label: '400' },
  { id: 'b1k', freqHz: 1000, label: '1k' },
  { id: 'b2k5', freqHz: 2500, label: '2.5k' },
  { id: 'b6k', freqHz: 6000, label: '6k' },
  { id: 'b14k', freqHz: 14000, label: '14k' },
];

export interface EqPreset {
  id: string;
  nameEn: string;
  nameId: string;
  gains: [number, number, number, number, number, number, number];
}

export const EQ_PRESETS: EqPreset[] = [
  {
    id: 'electronic',
    nameEn: 'Electronic',
    nameId: 'Elektronik',
    gains: [5, 3, -1, 0, 1, 3, 4],
  },
  {
    id: 'flat',
    nameEn: 'Flat',
    nameId: 'Datar',
    gains: [0, 0, 0, 0, 0, 0, 0],
  },
  {
    id: 'bass-boost',
    nameEn: 'Bass Boost',
    nameId: 'Bas Kuat',
    gains: [6, 4, 1.5, 0, 0, 0, 0],
  },
  {
    id: 'vocal',
    nameEn: 'Vocal',
    nameId: 'Vokal',
    gains: [-3, -1.5, 1, 3.5, 3, 1, -1],
  },
  {
    id: 'acoustic',
    nameEn: 'Acoustic',
    nameId: 'Akustik',
    gains: [3, 1.5, 0, 1.5, 2.5, 2, 1],
  },
  {
    id: 'rock',
    nameEn: 'Rock',
    nameId: 'Rock',
    gains: [4, 2.5, -1, -1.5, 1, 3, 3.5],
  },
  {
    id: 'late-night',
    nameEn: 'Late Night',
    nameId: 'Larut Malam',
    gains: [3, 1, 0, 1.5, 1, -1, -3],
  },
];

export const MIN_GAIN_DB = -12;
export const MAX_GAIN_DB = 12;

export function clampGain(db: number): number {
  if (!Number.isFinite(db)) return 0;
  return Math.max(MIN_GAIN_DB, Math.min(MAX_GAIN_DB, Math.round(db * 10) / 10));
}

/**
 * Computes the 7-band equivalent gains for Musica's Dynamic DSP mode,
 * driven by Warm/Bright tonal tilt (-6..+6) and Mid Contour (-6..+6).
 */
export function computeDynamicGains(
  toneTilt: number,
  midContour: number,
  wideBandwidth: boolean,
): [number, number, number, number, number, number, number] {
  const t = Math.max(-6, Math.min(6, toneTilt));
  const m = Math.max(-6, Math.min(6, midContour));
  const spread = wideBandwidth ? 0.65 : 0.35;

  const raw = [
    -t * 0.95 + m * 0.1,
    -t * 0.65 + m * spread * 0.45,
    -t * 0.2 + m * spread,
    m,
    t * 0.25 + m * spread,
    t * 0.65 + m * spread * 0.3,
    t * 0.95,
  ];

  return raw.map((v) => clampGain(v)) as [
    number,
    number,
    number,
    number,
    number,
    number,
    number,
  ];
}

/**
 * Estimates soft-clip auto-limiter attenuation (in dB) when peak gain exceeds 0 dB.
 */
export function estimateLimiterReduction(gains: readonly number[], limiterEnabled: boolean): number {
  if (!limiterEnabled) return 0;
  const maxBoost = Math.max(0, ...gains);
  if (maxBoost <= 1.5) return 0;
  return Math.round((maxBoost - 1.5) * 0.68 * 10) / 10;
}

/**
 * Generates smooth SVG path geometry (curve stroke + area fill) for the 7-band DSP curve.
 */
export function buildEqCurvePaths(
  gains: readonly number[],
  width: number = 560,
  height: number = 176,
  padX: number = 28,
  padY: number = 22,
): { linePath: string; areaPath: string; points: Array<{ x: number; y: number; db: number }> } {
  const usableW = width - padX * 2;
  const usableH = height - padY * 2;
  const count = gains.length;

  const points = gains.map((db, idx) => {
    const clamped = clampGain(db);
    const x = padX + (usableW * idx) / Math.max(1, count - 1);
    const ratio = (MAX_GAIN_DB - clamped) / (MAX_GAIN_DB - MIN_GAIN_DB);
    const y = padY + ratio * usableH;
    return {
      x: Math.round(x * 10) / 10,
      y: Math.round(y * 10) / 10,
      db: clamped,
    };
  });

  if (points.length === 0) {
    return { linePath: '', areaPath: '', points: [] };
  }

  let linePath = `M ${points[0].x} ${points[0].y}`;
  for (let i = 0; i < points.length - 1; i++) {
    const p0 = points[Math.max(0, i - 1)];
    const p1 = points[i];
    const p2 = points[i + 1];
    const p3 = points[Math.min(points.length - 1, i + 2)];

    const cp1x = p1.x + (p2.x - p0.x) / 6;
    const cp1y = p1.y + (p2.y - p0.y) / 6;
    const cp2x = p2.x - (p3.x - p1.x) / 6;
    const cp2y = p2.y - (p3.y - p1.y) / 6;

    linePath += ` C ${cp1x.toFixed(1)} ${cp1y.toFixed(1)}, ${cp2x.toFixed(1)} ${cp2y.toFixed(1)}, ${p2.x} ${p2.y}`;
  }

  const baselineY = height - padY;
  const last = points[points.length - 1];
  const areaPath = `${linePath} L ${last.x} ${baselineY} L ${points[0].x} ${baselineY} Z`;

  return { linePath, areaPath, points };
}
