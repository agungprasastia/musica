import { defineConfig } from 'cf/config';

export default defineConfig({
  worker: {
    name: 'musica',
    compatibilityDate: '2026-11-30',
    assets: {
      htmlHandling: 'auto-trailing-slash',
    },
    workersDev: true,
    previewUrls: true,
  },
});
