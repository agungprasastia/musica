import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const siteDir = path.resolve(__dirname, '..');
const distDir = path.join(siteDir, 'dist');
const distIndex = path.join(distDir, 'index.html');

describe('Musica static Astro build output', () => {
  it('renders complete Musica showcase HTML without 3D WebGL or Theme Studio, with Bento, Benchmarks, Footer Wordmark, and 6 WebP screenshots', () => {
    expect(fs.existsSync(distIndex)).toBe(true);
    const html = fs.readFileSync(distIndex, 'utf-8');

    expect(html).toContain('<title>Musica: Liquid Glass YouTube Music Client for Android</title>');
    expect(html).toContain('property="og:site_name" content="Musica"');
    expect(html).toContain('property="og:image" content="https://musica.agungprasastiiaa.workers.dev/social-preview.jpg"');
    expect(html).toContain('rel="canonical" href="https://musica.agungprasastiiaa.workers.dev/"');
    expect(html.toLowerCase()).not.toContain('mujica');
    expect(html).not.toContain('monument-gl');
    expect(html).not.toContain('—');
    expect(html).not.toContain(' – ');

    // Signature Mujica-grade sections adapted for Musica Android
    expect(html).toContain('id="player"');
    expect(html).toContain('id="architecture"');
    expect(html).toContain('id="features"');
    expect(html).not.toContain('id="themes"');
    expect(html).toContain('id="benchmarks"');
    expect(html).toContain('id="download"');
    expect(html).toContain('mc-bento');
    expect(html).toContain('mc-mem-grid');
    expect(html).toContain('mc-footer-wordmark');

    // Modern web guidance accessibility hooks
    expect(html).toContain('focusgroup="tablist nomemory"');
    expect(html).toContain('hidden="until-found"');
    expect(html).toContain('closedby="any"');
    expect(html).toContain('name="musica-faq"');
    expect((html.match(/<button[^>]*role="tab"/g) || []).length).toBe(6);

    // Built CSS contains non-occluding tabpanel rule, spring linear() curve, and zero transition: all
    const astroCssDir = path.join(distDir, '_astro');
    const cssFiles = fs.readdirSync(astroCssDir).filter((f) => f.endsWith('.css'));
    const combinedCss = cssFiles
      .map((f) => fs.readFileSync(path.join(astroCssDir, f), 'utf-8'))
      .join('\n');
    expect(combinedCss).toMatch(/\[role=["']?tabpanel["']?\]\[hidden\][^}]*pointer-events:\s*none/);
    expect(combinedCss).toContain('linear(');
    expect(combinedCss).not.toMatch(/transition\s*:\s*all\b/);

    // Cloudflare _headers present
    const headersFile = path.join(distDir, '_headers');
    expect(fs.existsSync(headersFile)).toBe(true);
    const headersText = fs.readFileSync(headersFile, 'utf-8');
    expect(headersText).toContain('X-Content-Type-Options: nosniff');
    expect(headersText).toContain('/artwork/*');

    // All 6 real Musica Android WebP screenshots synced into dist
    for (const shot of [
      'home.webp',
      'now-playing.webp',
      'lyrics.webp',
      'explore.webp',
      'library.webp',
      'equalizer.webp',
    ]) {
      expect(html).toContain(`screenshots/${shot}`);
      expect(fs.existsSync(path.join(distDir, 'screenshots', shot))).toBe(true);
    }

    for (const asset of [
      'icon.png',
      'social-preview.jpg',
      'artwork/album-ember.jpg',
      'artwork/album-velvet.jpg',
      'artwork/album-ocean.jpg',
    ]) {
      expect(fs.existsSync(path.join(distDir, asset))).toBe(true);
    }
  });

  it('honors BASE_PATH subpath and CF_PAGES_URL root deployments', () => {
    const astroPkg = JSON.parse(
      fs.readFileSync(path.join(siteDir, 'node_modules', 'astro', 'package.json'), 'utf-8'),
    );
    const binRel = typeof astroPkg.bin === 'string' ? astroPkg.bin : astroPkg.bin.astro;
    const astroBin = path.join(siteDir, 'node_modules', 'astro', binRel);

    const clearAstroCache = () => {
      fs.rmSync(path.join(siteDir, '.astro'), { recursive: true, force: true });
      fs.rmSync(path.join(siteDir, 'node_modules', '.vite'), { recursive: true, force: true });
    };

    const cacheParent = path.join(siteDir, 'node_modules', '.cache');
    fs.mkdirSync(cacheParent, { recursive: true });
    const tmpRoot = fs.mkdtempSync(path.join(cacheParent, 'musica-astro-build-'));
    try {
      const subpathOut = path.join(tmpRoot, 'subpath');
      const cfOut = path.join(tmpRoot, 'cf-pages');

      clearAstroCache();
      execFileSync(process.execPath, [astroBin, 'build', '--outDir', subpathOut], {
        cwd: siteDir,
        env: {
          ...process.env,
          ASTRO_TELEMETRY_DISABLED: '1',
          SITE_URL: 'https://agungprasastia.github.io',
          BASE_PATH: '/musica',
        },
        stdio: 'pipe',
      });

      const subpathHtml = fs.readFileSync(path.join(subpathOut, 'index.html'), 'utf-8');
      expect(subpathHtml).toContain('/musica/icon.png');
      expect(subpathHtml).toContain('/musica/screenshots/now-playing.webp');
      expect(subpathHtml).toContain('https://agungprasastia.github.io/musica/social-preview.jpg');
      expect(subpathHtml).not.toContain('//musica/');

      clearAstroCache();
      const cfEnv = {
        ...process.env,
        ASTRO_TELEMETRY_DISABLED: '1',
        CF_PAGES_URL: 'https://preview.musica-app.pages.dev',
        BASE_PATH: '/',
      };
      delete cfEnv.SITE_URL;
      execFileSync(process.execPath, [astroBin, 'build', '--outDir', cfOut], {
        cwd: siteDir,
        env: cfEnv,
        stdio: 'pipe',
      });

      const cfHtml = fs.readFileSync(path.join(cfOut, 'index.html'), 'utf-8');
      expect(cfHtml).toContain('https://preview.musica-app.pages.dev/social-preview.jpg');
      expect(cfHtml).toContain('rel="canonical" href="https://preview.musica-app.pages.dev/"');
      expect(cfHtml).toContain('href="/icon.png"');
    } finally {
      fs.rmSync(tmpRoot, { recursive: true, force: true });
    }
  }, 45000);
});
