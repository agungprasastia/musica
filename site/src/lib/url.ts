export function withBase(assetPath: string, base: string = '/'): string {
  const cleanAsset = assetPath.replace(/^\/+/, '');
  const trimmedBase = (base || '/').trim().replace(/\/+$/, '');
  if (!trimmedBase || trimmedBase === '/') {
    return `/${cleanAsset}`;
  }
  const normalizedBase = trimmedBase.startsWith('/') ? trimmedBase : `/${trimmedBase}`;
  return `${normalizedBase}/${cleanAsset}`;
}
