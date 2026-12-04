import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const siteDir = path.resolve(__dirname, '..');
const docsDir = path.resolve(siteDir, '..', 'docs');
const publicDir = path.join(siteDir, 'public');
const publicShotsDir = path.join(publicDir, 'screenshots');

fs.mkdirSync(publicShotsDir, { recursive: true });

for (const topAsset of ['icon.png', 'social-preview.jpg']) {
  const src = path.join(docsDir, topAsset);
  if (fs.existsSync(src)) {
    fs.copyFileSync(src, path.join(publicDir, topAsset));
  }
}

const shotsSrcDir = path.join(docsDir, 'screenshots');
if (fs.existsSync(shotsSrcDir)) {
  const allowed = new Set(['.webp', '.png']);
  for (const entry of fs.readdirSync(shotsSrcDir)) {
    const ext = path.extname(entry).toLowerCase();
    if (allowed.has(ext)) {
      fs.copyFileSync(path.join(shotsSrcDir, entry), path.join(publicShotsDir, entry));
    }
  }
}
