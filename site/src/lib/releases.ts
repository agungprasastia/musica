import { APP_VERSION, DEFAULT_APK_SIZE_LABEL } from './app-meta';

export interface MusicaRelease {
  version: string;
  tagName: string;
  releasePageUrl: string;
  apkUrl: string;
  apkName: string;
  apkSizeLabel: string;
  checksumsUrl: string;
}

export const MUSICA_REPO_URL = 'https://github.com/agungprasastia/musica';
export const MUSICA_RELEASES_API =
  'https://api.github.com/repos/agungprasastia/musica/releases/latest';
export const MUSICA_RELEASES_LATEST = `${MUSICA_REPO_URL}/releases/latest`;
const TRUSTED_DOWNLOAD_PREFIX = `${MUSICA_REPO_URL}/releases/download/`;
const TRUSTED_TAG_PREFIX = `${MUSICA_REPO_URL}/releases/tag/`;

function isTrustedDownloadUrl(raw: unknown): raw is string {
  if (typeof raw !== 'string') return false;
  try {
    const parsed = new URL(raw);
    return parsed.protocol === 'https:' && raw.startsWith(TRUSTED_DOWNLOAD_PREFIX);
  } catch {
    return false;
  }
}

export function formatMegabytes(bytes: unknown): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) {
    return DEFAULT_APK_SIZE_LABEL;
  }
  const mb = bytes / (1024 * 1024);
  return `${mb.toFixed(1)} MB`;
}

export function resolveMusicaRelease(
  apiPayload: unknown,
  fallbackVersion: string = APP_VERSION,
): MusicaRelease {
  const fallbackTag = fallbackVersion.startsWith('v')
    ? fallbackVersion
    : `v${fallbackVersion}`;
  const fallbackApkName = `musica-${fallbackTag}.apk`;

  const result: MusicaRelease = {
    version: fallbackVersion.replace(/^v/, ''),
    tagName: fallbackTag,
    releasePageUrl: MUSICA_RELEASES_LATEST,
    apkUrl: MUSICA_RELEASES_LATEST,
    apkName: fallbackApkName,
    apkSizeLabel: DEFAULT_APK_SIZE_LABEL,
    checksumsUrl: MUSICA_RELEASES_LATEST,
  };

  if (!apiPayload || typeof apiPayload !== 'object') return result;
  const obj = apiPayload as Record<string, unknown>;
  if (obj.draft === true || obj.prerelease === true) return result;

  if (typeof obj.tag_name === 'string' && /^v?\d+\.\d+\.\d+/.test(obj.tag_name.trim())) {
    const cleanTag = obj.tag_name.trim();
    result.version = cleanTag.replace(/^v/, '');
    result.tagName = cleanTag.startsWith('v') ? cleanTag : `v${cleanTag}`;
    result.apkName = `musica-${result.tagName}.apk`;
  }

  if (typeof obj.html_url === 'string' && obj.html_url.startsWith(TRUSTED_TAG_PREFIX)) {
    result.releasePageUrl = obj.html_url;
  }

  if (!Array.isArray(obj.assets)) return result;

  let bestApkRank = -1;
  for (const item of obj.assets) {
    if (!item || typeof item !== 'object') continue;
    const asset = item as Record<string, unknown>;
    if (typeof asset.state === 'string' && asset.state.toLowerCase() !== 'uploaded') {
      continue;
    }
    const rawName = typeof asset.name === 'string' ? asset.name : '';
    const lowerName = rawName.toLowerCase();
    const url = asset.browser_download_url;
    if (!lowerName || !isTrustedDownloadUrl(url)) continue;

    if (lowerName.endsWith('.apk')) {
      if (
        lowerName.includes('-debug') ||
        lowerName.endsWith('debug.apk') ||
        lowerName.includes('x86')
      ) {
        continue;
      }
      const rank =
        lowerName.startsWith('musica-') && !lowerName.includes('armeabi') && !lowerName.includes('arm-v7a')
          ? 3
          : lowerName.startsWith('musica-')
            ? 2
            : 1;
      if (rank > bestApkRank) {
        bestApkRank = rank;
        result.apkUrl = url;
        result.apkName = rawName;
        result.apkSizeLabel = formatMegabytes(asset.size);
      }
    } else if (lowerName === 'checksums.txt') {
      result.checksumsUrl = url;
    }
  }

  return result;
}
