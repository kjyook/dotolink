import { defineConfig } from '@playwright/test';
const port = Number(process.env.PINPOP_COMMUNICATION_BROWSER_PORT ?? 34541);
export default defineConfig({
  testDir: '.',
  outputDir: '../../test-results/announcements-support',
  fullyParallel: false,
  workers: 1,
  timeout: 30_000,
  expect: { timeout: 8_000 },
  use: {
    baseURL: 'http://127.0.0.1:' + port,
    browserName: 'chromium',
    channel: 'chrome',
    viewport: { width: 390, height: 844 },
    trace: 'retain-on-failure',
  },
  webServer: {
    cwd: process.cwd(),
    command:
      'node scripts/static-edge-emulator.mjs --port=' + port + ' --backend-port=' + (port + 1),
    port,
    reuseExistingServer: false,
    timeout: 30_000,
  },
});
