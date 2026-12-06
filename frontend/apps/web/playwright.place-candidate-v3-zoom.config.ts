import { defineConfig } from '@playwright/test';

const edgePort = 34_141;
const backendPort = 34_142;
const baseURL = `http://127.0.0.1:${edgePort}`;
const chromeExecutablePath = process.env.PINPOP_HERO_CHROME_EXECUTABLE;

export default defineConfig({
  testDir: './e2e/place-candidate-selection-v3',
  outputDir: '.turbo/hero-zoom-results',
  reporter: [['list'], ['json', { outputFile: '.turbo/hero-zoom-report.json' }]],
  testMatch: ['hero-title-zoom.manual.spec.ts'],
  metadata: { pinpopHeroVerification: 'REAL_ZOOM' },
  fullyParallel: false,
  workers: 1,
  timeout: 0,
  expect: { timeout: 8_000 },
  use: {
    actionTimeout: 8_000,
    baseURL,
    viewport: null,
    headless: false,
    launchOptions: {
      args: ['--window-size=960,1000'],
      executablePath: chromeExecutablePath,
    },
    browserName: 'chromium',
    channel: chromeExecutablePath ? undefined : 'chrome',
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
