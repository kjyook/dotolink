import { defineConfig } from '@playwright/test';
import { resolve } from 'node:path';

const webRoot = resolve(__dirname, '../..');
const baseURL = 'http://127.0.0.1:34371';
export default defineConfig({
  testDir: '.',
  testMatch: 'web-ocr-jobs.spec.ts',
  outputDir: '../../.turbo/ocr-job-browser-results',
  reporter: 'list',
  workers: 1,
  timeout: 30_000,
  use: { baseURL, browserName: 'chromium', channel: 'chrome', serviceWorkers: 'block' },
  webServer: [
    {
      command:
        'node --experimental-strip-types e2e/place-candidate-ocr-jobs/backend-double.mjs 34372',
      cwd: webRoot,
      port: 34372,
    },
    {
      command: 'node scripts/static-edge-emulator.mjs --port=34371 --backend-port=34372',
      cwd: webRoot,
      url: baseURL,
    },
  ],
});
