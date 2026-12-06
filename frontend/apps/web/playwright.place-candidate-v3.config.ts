import { defineConfig } from '@playwright/test';

const edgePort = 34_141;
const backendPort = 34_142;
const baseURL = `http://127.0.0.1:${edgePort}`;

export default defineConfig({
  testDir: './e2e/place-candidate-selection-v3',
  outputDir: '.turbo/hero-auto-results',
  reporter: [['list'], ['json', { outputFile: '.turbo/hero-auto-report.json' }]],
  testMatch: ['transport.spec.ts', 'hero-title.spec.ts'],
  metadata: { pinpopHeroVerification: 'AUTO' },
  fullyParallel: false,
  workers: 1,
  timeout: 30_000,
  expect: { timeout: 8_000 },
  use: {
    baseURL,
    browserName: 'chromium',
    channel: 'chrome',
    trace: 'retain-on-failure',
    serviceWorkers: 'block',
  },
  webServer: [
    {
      command: `node scripts/place-candidate-resolution-v3-backend-double.mjs --port=${backendPort}`,
      port: backendPort,
      reuseExistingServer: false,
      timeout: 30_000,
    },
    {
      command: `node scripts/static-edge-emulator.mjs --port=${edgePort} --backend-port=${backendPort}`,
      url: baseURL,
      reuseExistingServer: false,
      timeout: 30_000,
    },
  ],
});
