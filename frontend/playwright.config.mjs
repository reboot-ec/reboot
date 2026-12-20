import process from 'node:process';
import { defineConfig } from '@playwright/test';

const baseURL = 'http://localhost:3000';

export default defineConfig({
  testDir: './e2e',
  forbidOnly: Boolean(process.env.CI),
  workers: 1,
  timeout: 60000,
  expect: { timeout: 8000 },
  reporter: [
    ['list'],
    ['html', { open: 'never' }],
    ['junit', { outputFile: 'test-results/junit.xml' }],
  ],
  use: { baseURL, trace: 'retain-on-failure', screenshot: 'only-on-failure' },
  webServer: {
    command: 'npm run dev --workspace @reboot/web -- --host localhost --port 3000 --strictPort',
    url: baseURL,
    env: {
      VITE_API_BASE_URL: '',
      VITE_IDENTITY_OIDC_ISSUER: '',
      VITE_IDENTITY_OIDC_CLIENT_ID: '',
      VITE_IDENTITY_API_URL: 'http://localhost:8081',
      VITE_ORGANIZATION_API_URL: 'http://localhost:8082',
      VITE_DEVICE_API_URL: 'http://localhost:8083',
      VITE_PUBLICATION_API_URL: 'http://localhost:8084',
    },
  },
});
