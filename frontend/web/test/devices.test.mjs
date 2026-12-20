import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const chrome = process.env.CHROME_BIN || [
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  '/usr/bin/google-chrome', '/usr/bin/chromium',
].find(existsSync);

let server;
let report;
before(async () => {
  assert.ok(chrome, 'Set CHROME_BIN to a Chromium browser executable');
  server = await createServer({
    root: fileURLToPath(new URL('../', import.meta.url)),
    envFile: false,
    define: {
      'import.meta.env.VITE_API_BASE_URL': '""',
      'import.meta.env.VITE_PUBLICATION_API_URL': JSON.stringify('http://localhost:18084'),
      'import.meta.env.VITE_IDENTITY_OIDC_ISSUER': '""',
      'import.meta.env.VITE_IDENTITY_OIDC_CLIENT_ID': '""',
    },
    server: { host: '127.0.0.1', port: 0, hmr: false, open: false },
    plugins: [{
      name: 'device-browser-test',
      transformIndexHtml(html) {
        return html.replace('/src/main.tsx', '/test/deviceJourney.js');
      },
      configureServer(vite) {
        vite.middlewares.use('/result', async (req, res) => {
          let message = '';
          for await (const chunk of req) message += chunk;
          res.end();
          report(message);
        });
      },
    }],
  });
  await server.listen();
});
after(async () => server?.close());

for (const scenario of ['lifecycle', 'authentication', 'organization', 'oidc', 'publications', 'catalog']) {
  test('Shared UI / ' + scenario, async () => {
    const profile = await mkdtemp(join(tmpdir(), 'reboot-test-'));
    const result = new Promise(resolve => { report = resolve; });
    const browser = spawn(chrome, [
      '--headless', '--no-first-run', '--disable-background-networking', '--disable-sync',
      '--user-data-dir=' + profile, '--window-size=390,850',
      server.resolvedUrls.local[0] + '?scenario=' + scenario,
    ], { windowsHide: true, stdio: 'ignore' });
    const stopped = new Promise(resolve => {
      browser.once('error', error => { report(error.message); resolve(); });
      browser.once('exit', code => { report('Browser exited: ' + code); resolve(); });
    });
    const timer = setTimeout(() => report('Browser timed out'), 30000);
    try {
      const message = await result;
      assert.equal(message, 'passed', message);
    } finally {
      clearTimeout(timer);
      browser.kill();
      await stopped;
      await rm(profile, { recursive: true, force: true, maxRetries: 5 });
    }
  });
}
