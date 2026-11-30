import { defineConfig } from 'astro/config';
import tailwindcss from '@tailwindcss/vite';

function normalizeBasePath(raw) {
  if (!raw) return '/';
  const trimmed = raw.trim();
  if (!trimmed || trimmed === '/') return '/';
  const withLeading = trimmed.startsWith('/') ? trimmed : `/${trimmed}`;
  return withLeading.replace(/\/+$/, '');
}

const resolvedBase = normalizeBasePath(process.env.BASE_PATH);
process.env.BASE_URL = resolvedBase;

export default defineConfig({
  output: 'static',
  site:
    process.env.SITE_URL?.trim() ||
    process.env.CF_PAGES_URL?.trim() ||
    'https://musica.agungprasastiiaa.workers.dev',
  base: resolvedBase,
  vite: {
    plugins: [tailwindcss()],
  },
});
