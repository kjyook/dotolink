import { defineConfig } from '@playwright/test';

const port = Number(process.env.PINPOP_BROWSER_TEST_PORT ?? 34_131);
const backendPort = port + 1;
const baseURL = `http://127.0.0.1:${port}`;

export default defineConfig({
  testDir: './e2e',
  testIgnore: ['**/place-candidate-selection-v3/**'],
  fullyParallel: false,
  workers: 1,
  timeout: 30_000,
  expect: { timeout: 8_000 },
  use: {
    baseURL,
    browserName: 'chromium',
    channel: 'chrome',
    trace: 'retain-on-failure',
  },
  webServer: [
    {
      command: `node scripts/saved-place-detail-backend-double.mjs --port=${backendPort}`,
      port: backendPort,
      reuseExistingServer: false,
      timeout: 30_000,
    },
    {
      command: `node scripts/static-edge-emulator.mjs --port=${port} --backend-port=${backendPort}`,
      url: baseURL,
      reuseExistingServer: false,
      timeout: 30_000,
    },
  ],
});
