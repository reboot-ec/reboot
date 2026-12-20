// Run from frontend/. CI builds never read developer-specific Vite env files.
import { createRequire } from 'node:module';
import { appendFileSync, readFileSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import assert from 'node:assert/strict';

const { TARGET, BUILD_CLIENT_ARTIFACTS, WEB_ISSUER, WEB_CLIENT, WEB_REDIRECT } = process.env;
const action = process.argv[2];
assert(['web', 'native', 'verify'].includes(action));
assert(['qa', 'prod'].includes(TARGET));
assert(['true', 'false'].includes(BUILD_CLIENT_ARTIFACTS));
const release = BUILD_CLIENT_ARTIFACTS === 'true';
const native = action !== 'web';
const variable = TARGET.toUpperCase() + '_API_BASE_URL';
const origin = release ? process.env[variable]?.trim().replace(/\/$/, '') : '';
const production = JSON.parse(process.env.PRODUCTION_CONFIG || '{}');
if (production.api_base_url) {
  assert(release && TARGET === 'prod' && production.api_base_url === origin);
  assert(!production.keycloak_issuer || production.keycloak_issuer === origin + '/realms/reboot');
}
const issuer = !release ? '' : production.api_base_url ? production.keycloak_issuer :
  TARGET === 'qa' ? origin + '/realms/reboot' :
  native ? origin + '/realms/reboot' : WEB_ISSUER || '';
const client = !issuer ? '' : native ? 'reboot-native' : WEB_CLIENT || 'reboot-web';
const redirect = issuer && !native ? WEB_REDIRECT || '' : '';

function https(value) {
  const url = new URL(value);
  assert(url.protocol === 'https:' && !url.username && !url.password &&
    !url.search && !url.hash && !/[\r\n]/.test(value), 'Expected a public HTTPS URL');
  return url;
}

if (release) {
  assert(origin, 'Missing ' + variable);
  if (TARGET === 'qa') {
    assert(!WEB_ISSUER || WEB_ISSUER === issuer, 'Unexpected QA issuer');
    assert(native || client === 'reboot-web', 'Unexpected QA web client');
    assert(!redirect || redirect === 'https://reboot-qa-web-553205503252.s3.us-east-1.amazonaws.com/index.html',
      'Unexpected QA callback');
  }
  const url = https(origin);
  assert(!url.port && origin === url.origin, variable + ' must be a canonical HTTPS origin');
  if (issuer) https(issuer);
  if (redirect) https(redirect);
}

const dist = resolve(process.argv[3] || 'web/dist');
if (action !== 'verify') {
  Object.assign(process.env, {
    VITE_API_BASE_URL: origin,
    VITE_IDENTITY_OIDC_ISSUER: issuer,
    VITE_IDENTITY_OIDC_CLIENT_ID: client,
    VITE_IDENTITY_OIDC_REDIRECT_URI: redirect,
  });
  // Only s3 changes routing. Both native wrappers detect their platform at runtime.
  const web = createRequire(resolve('web/package.json'));
  const { build } = await import(pathToFileURL(web.resolve('vite')));
  await build({ root: resolve('web'), envFile: false, mode: native ? 'production' : 's3',
    build: { outDir: dist } });
}

const index = readFileSync(resolve(dist, 'index.html'), 'utf8');
const assets = resolve(dist, 'assets');
const scripts = readdirSync(assets).filter(file => file.endsWith('.js'));
assert(scripts.some(file => index.includes('assets/' + file)), 'Missing Vite entry point');
const code = scripts.map(file => readFileSync(resolve(assets, file), 'utf8')).join('\n');
for (const value of [origin, issuer, client, redirect].filter(Boolean)) {
  assert(code.includes(JSON.stringify(value)), 'Missing API or OIDC setting in bundle');
}
if (release && action === 'verify' && process.env.GITHUB_ENV) {
  appendFileSync(process.env.GITHUB_ENV,
    'VITE_API_BASE_URL=' + origin + '\nVITE_IDENTITY_OIDC_CLIENT_ID=' + client + '\n');
}
