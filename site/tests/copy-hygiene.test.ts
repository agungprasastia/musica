import { describe, expect, it } from 'vitest';
import { APP_SPECS, FAQ_ITEMS, REAL_SCREENS, TRANSLATIONS } from '../src/lib/i18n';

describe('Musica copy and i18n hygiene', () => {
  it('contains zero em-dashes or spaced en-dashes across EN/ID copy, screens, specs, and FAQs', () => {
    const allStrings: string[] = [
      ...Object.values(TRANSLATIONS.en),
      ...Object.values(TRANSLATIONS.id),
      ...REAL_SCREENS.flatMap((s) => [
        s.tabEn,
        s.tabId,
        s.titleEn,
        s.titleId,
        s.descEn,
        s.descId,
        ...s.highlightsEn,
        ...s.highlightsId,
      ]),
      ...APP_SPECS.flatMap((s) => [s.labelEn, s.labelId, s.valueEn, s.valueId]),
      ...FAQ_ITEMS.flatMap((f) => [f.qEn, f.qId, f.aEn, f.aId]),
    ];

    for (const str of allStrings) {
      expect(str).not.toContain('—');
      expect(str).not.toContain(' – ');
    }
  });

  it('includes all 6 real Musica Android screens and zero legacy leftovers', () => {
    expect(REAL_SCREENS).toHaveLength(6);
    expect(APP_SPECS.length).toBeGreaterThanOrEqual(8);
    expect(JSON.stringify(TRANSLATIONS).toLowerCase()).not.toContain('mujica');
  });
});
