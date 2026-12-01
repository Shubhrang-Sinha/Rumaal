import { defineConfig } from '@playwright/test';

const baseURL = 'http://localhost:5173';

export default defineConfig({
  testDir: './tests',
  workers: 1,
  use: {
    baseURL,
    launchOptions: { executablePath: process.env.RUMAAL_TEST_CHROMIUM },
  },
  projects: [
    { name: 'api', testMatch: '**/*.api.spec.mjs' },
    { name: 'chromium', testMatch: '**/*.browser.spec.mjs', use: { browserName: 'chromium' } },
  ],
  webServer: {
    command: 'npm run dev -- --host localhost --port 5173 --strictPort',
    url: baseURL,
  },
});
