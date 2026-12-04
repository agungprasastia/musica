import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { APP_TAG, APP_VERSION, DEFAULT_APK_SIZE_LABEL } from '../src/lib/app-meta';
import { formatMegabytes, resolveMusicaRelease } from '../src/lib/releases';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const gradleFile = path.resolve(__dirname, '..', '..', 'app', 'build.gradle.kts');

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
    expect(draft.version).toBe(APP_VERSION);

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
    expect(formatMegabytes(0)).toBe(DEFAULT_APK_SIZE_LABEL);
  });

  it('keeps generated app-meta.ts in sync with app/build.gradle.kts versionName', () => {
    const gradleContent = fs.readFileSync(gradleFile, 'utf-8');
    const match = gradleContent.match(/\bversionName\s*=\s*"([^"]+)"/);
    expect(match).not.toBeNull();
    const gradleVersion = match![1].trim().replace(/^v/, '');
    expect(APP_VERSION).toBe(gradleVersion);
    expect(APP_TAG).toBe(`v${gradleVersion}`);
  });

  it('skips non-uploaded, debug, and x86 assets and prefers universal release musica APK', () => {
    const release = resolveMusicaRelease({
      tag_name: 'v1.2.0',
      html_url: 'https://github.com/agungprasastia/musica/releases/tag/v1.2.0',
      draft: false,
      prerelease: false,
      assets: [
        {
          name: 'app-release.apk',
          state: 'uploaded',
          size: 7_000_000,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.2.0/app-release.apk',
        },
        {
          name: 'musica-v1.2.0-debug.apk',
          state: 'uploaded',
          size: 12_000_000,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.2.0/musica-v1.2.0-debug.apk',
        },
        {
          name: 'musica-v1.2.0-x86_64.apk',
          state: 'uploaded',
          size: 8_000_000,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.2.0/musica-v1.2.0-x86_64.apk',
        },
        {
          name: 'musica-v1.2.0.apk',
          state: 'uploaded',
          size: 7_500_000,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.2.0/musica-v1.2.0.apk',
        },
        {
          name: 'musica-v1.2.0-universal.apk',
          state: 'starter',
          size: 9_000_000,
          browser_download_url:
            'https://github.com/agungprasastia/musica/releases/download/v1.2.0/musica-v1.2.0-universal.apk',
        },
      ],
    });

    expect(release.apkName).toBe('musica-v1.2.0.apk');
    expect(release.apkUrl).toBe(
      'https://github.com/agungprasastia/musica/releases/download/v1.2.0/musica-v1.2.0.apk',
    );
  });
});
