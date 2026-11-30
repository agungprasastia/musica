import { describe, expect, it } from 'vitest';
import {
  EQ_BANDS,
  EQ_PRESETS,
  buildEqCurvePaths,
  clampGain,
  computeDynamicGains,
  estimateLimiterReduction,
} from '../src/lib/equalizer';

describe('Musica 7-band DSP Equalizer math', () => {
  it('defines all 7 real Musica frequency bands and clamps gains cleanly', () => {
    expect(EQ_BANDS.map((b) => b.freqHz)).toEqual([60, 150, 400, 1000, 2500, 6000, 14000]);
    expect(clampGain(14)).toBe(12);
    expect(clampGain(-16)).toBe(-12);
    expect(clampGain(Number.NaN)).toBe(0);
  });

  it('computes warm vs bright Dynamic DSP tilts and limiter reduction', () => {
    const warm = computeDynamicGains(-5, 0, true);
    const bright = computeDynamicGains(5, 0, true);
    expect(warm[0]).toBeGreaterThan(warm[6]);
    expect(bright[6]).toBeGreaterThan(bright[0]);

    expect(estimateLimiterReduction([5, 3, -1, 0, 1, 3, 4], true)).toBeGreaterThan(0);
    expect(estimateLimiterReduction([5, 3, -1, 0, 1, 3, 4], false)).toBe(0);
    expect(estimateLimiterReduction([0, 0, 0, 0, 0, 0, 0], true)).toBe(0);
  });

  it('builds valid SVG Bezier paths with 7 control points', () => {
    const curve = buildEqCurvePaths(EQ_PRESETS[0].gains);
    expect(curve.points).toHaveLength(7);
    expect(curve.linePath.startsWith('M ')).toBe(true);
    expect(curve.linePath).toContain(' C ');
    expect(curve.areaPath.endsWith(' Z')).toBe(true);
  });
});
