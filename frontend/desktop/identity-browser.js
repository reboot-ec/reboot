const http = require('node:http');
const path = require('node:path');
const { readFile } = require('node:fs/promises');
const { URL } = require('node:url');
const { setTimeout, clearTimeout } = require('node:timers');
const { ipcMain, shell } = require('electron');

const origin = 'http://localhost:3000';
const callback = origin + '/oauth/callback';
const mimeTypes = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript',
  '.css': 'text/css',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
};

function startIdentityBrowser(webRoot, rendererUrl) {
  let pending;
  const rendererOrigin = new URL(rendererUrl).origin;
  const server = http.createServer(async (request, response) => {
    response.setHeader('Cache-Control', 'no-store');
    response.setHeader('X-Content-Type-Options', 'nosniff');
    if (request.method !== 'GET' || request.headers.host !== 'localhost:3000' ||
        !request.url?.startsWith('/') || request.url.startsWith('//')) {
      response.writeHead(400).end();
      return;
    }

    try {
      const url = new URL(request.url, origin);
      if (url.origin !== origin) {
        response.writeHead(400).end();
        return;
      }
      if (url.pathname === '/oauth/callback') {
        if (!pending || url.searchParams.get('state') !== pending.state) {
          response.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' })
            .end('This request has expired. Start again in REBOOT.');
          return;
        }
        response.writeHead(200, {
          'Content-Type': 'text/plain; charset=utf-8',
          'Referrer-Policy': 'no-referrer',
        }).end('You can close this tab and return to REBOOT.');
        pending.finish(null, url.href);
        return;
      }
      if (!webRoot) {
        response.writeHead(404).end();
        return;
      }
      const asset = path.resolve(webRoot, '.' + decodeURIComponent(url.pathname === '/' ? '/index.html' : url.pathname));
      if (!asset.startsWith(webRoot + path.sep)) {
        response.writeHead(404).end();
        return;
      }
      const data = await readFile(asset);
      response.writeHead(200, { 'Content-Type': mimeTypes[path.extname(asset)] ?? 'application/octet-stream' }).end(data);
    } catch {
      response.writeHead(404).end();
    }
  });

  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(3000, '127.0.0.1', () => {
      ipcMain.handle('identity:authenticate', (event, { url, state }) => {
        const frame = event.senderFrame;
        if (!frame || frame.parent || new URL(frame.url).origin !== rendererOrigin) {
          throw new Error('Untrusted authentication caller.');
        }
        const target = new URL(url);
        const redirect = target.searchParams.get('redirect_uri') ?? target.searchParams.get('post_logout_redirect_uri');
        if (target.protocol !== 'https:' || target.username || target.password ||
            !/\/realms\/[^/]+\/protocol\/openid-connect\/(auth|logout)$/.test(target.pathname) ||
            redirect !== callback || !state || target.searchParams.get('state') !== state) {
          throw new Error('Invalid Keycloak request.');
        }
        pending?.finish(new Error('Authentication was replaced by a new request.'));
        return new Promise((accept, fail) => {
          const finish = (error, result) => {
            clearTimeout(timer);
            pending = undefined;
            if (error) fail(error);
            else accept({ url: result });
          };
          const timer = setTimeout(() => finish(new Error('Keycloak did not return to REBOOT.')), 300_000);
          pending = { state, finish };
          shell.openExternal(target.href).catch(error => {
            if (pending?.finish === finish) finish(error);
          });
        });
      });
      resolve(() => {
        ipcMain.removeHandler('identity:authenticate');
        pending?.finish(new Error('REBOOT is closing.'));
        server.close();
      });
    });
  });
}

module.exports = { origin, startIdentityBrowser };
