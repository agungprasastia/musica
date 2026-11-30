import { describe, expect, it } from 'vitest';
import { formatMegabytes, resolveMusicaRelease } from '../src/lib/releases';

describe('Musica GitHub Releases resolver', () => {
  it('resolves valid signed APK and checksums.txt from trusted GitHub release payload', () => {
    const release = resolveMusicaRelease({
      tag_name: 'v1.0.0',
      html_url: 'https://github.com/agungprasastia/musica/releases/tag/v1.0.0',
      draft: false,
      prerelease: false,
      assets: [
        {
          name: 'musica-v1.0.0.apk',
          size: 9_961_472,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.0.0/musica-v1.0.0.apk',
        },
        {
          name: 'checksums.txt',
          size: 128,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.0.0/checksums.txt',
        },
      ],
    });

    expect(release.version).toBe('1.0.0');
    expect(release.tagName).toBe('v1.0.0');
    expect(release.apkName).toBe('musica-v1.0.0.apk');
    expect(release.apkSizeLabel).toBe('9.5 MB');
    expect(release.apkUrl).toBe(
      'https://github.com/agungprasastia/musica/releases/download/v1.0.0/musica-v1.0.0.apk',
    );
    expect(release.checksumsUrl).toBe(
      'https://github.com/agungprasastia/musica/releases/download/v1.0.0/checksums.txt',
    );
  });

  it('rejects untrusted asset hosts, drafts, and prereleases', () => {
    const draft = resolveMusicaRelease({
      tag_name: 'v2.0.0',
      draft: true,
      assets: [],
    });
    expect(draft.version).toBe('1.0.0');

    const untrusted = resolveMusicaRelease({
      tag_name: 'v1.2.0',
      assets: [
        {
          name: 'musica-v1.2.0.apk',
          size: 9_000_000,
          browser_download_url: 'https://evil.example.com/musica-v1.2.0.apk',
        },
      ],
    });
    expect(untrusted.apkUrl).toBe('https://github.com/agungprasastia/musica/releases/latest');
    expect(formatMegabytes(0)).toBe('~9.5 MB');
  });
});
