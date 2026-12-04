import { defineConfig, devices } from '@playwright/test';

if (!process.env.RETOLAB_E2E_URL) {
  throw new Error('Configura RETOLAB_E2E_URL para una instancia de pruebas con base de datos desechable.');
}

export default defineConfig({
  testDir: './tests',
  timeout: 55_000,
  expect: { timeout: 15_000 },
  use: {
    ...devices['Desktop Chrome'],
    baseURL: process.env.RETOLAB_E2E_URL,
    locale: 'es-ES',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  workers: 1,
});
