import http from 'k6/http';
import exec from 'k6/execution';
import crypto from 'k6/crypto';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';

// This suite deliberately has no remote URL overrides.
const identity = 'http://127.0.0.1:8081/api/v1/identity';
const organizations = 'http://127.0.0.1:8082/api/v1/organizations';
const devices = 'http://127.0.0.1:8083/api/v1/devices';
const repairs = 'http://127.0.0.1:8085/api/v1/repairs';
const latency = new Trend('repair_latency', true);
const errors = new Rate('repair_unexpected');
const conflicts = new Counter('repair_expected_conflicts');
const unexpected = new Counter('repair_unexpected_count');
const operations = new Counter('repair_requests');
const recovery = new Rate('repair_recovery');
const profiles = {
  smoke: [[5, 30]],
  baseline: [[10, 600]],
  load: [[20, 120]],
  stress: [[20, 60], [40, 60], [60, 60]],
  spike: [[5, 30], [60, 30], [5, 30]],
};
const phases = profiles[__ENV.REPAIR_LOAD_PROFILE || 'smoke'];
if (!phases) throw new Error('Unknown Repair profile');

const scenarios = {};
let elapsed = 0;
let fixtures = 0;
for (const [rate, seconds] of phases) {
  // Six writes per independent lifecycle, four reads per write.
  for (const [fn, arrivals] of [['read', rate * 24], ['workflow', rate]]) {
    scenarios[fn + elapsed] = {
      executor: 'constant-arrival-rate', exec: fn, startTime: elapsed + 's',
      duration: seconds + 's', timeUnit: '30s', rate: arrivals,
      preAllocatedVUs: fn === 'read' ? 16 : 4, maxVUs: fn === 'read' ? 100 : 30,
      env: { OFFSET: String(fixtures) }, gracefulStop: '40s',
    };
  }
  fixtures += rate * seconds / 30;
  elapsed += seconds;
}

export const options = {
  scenarios, setupTimeout: '10m', teardownTimeout: '90s', maxRedirects: 0,
  systemTags: ['name', 'status', 'method', 'scenario', 'expected_response'],
  thresholds: {
    repair_latency: ['p(95)<' + (__ENV.REPAIR_P95_MS || 2000)],
    repair_unexpected: ['rate<' + (__ENV.REPAIR_ERROR_RATE || 0.01)],
    checks: ['rate>' + (__ENV.REPAIR_CHECK_RATE || 0.99)],
    repair_recovery: ['rate==1'],
    repair_expected_conflicts: ['count>=1'],
    dropped_iterations: ['count==0'],
  },
};

function uuid() {
  const bytes = new Uint8Array(crypto.randomBytes(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const h = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
  return [h.slice(0,8), h.slice(8,12), h.slice(12,16), h.slice(16,20), h.slice(20)].join('-');
}

function params(token, name, create = false) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  if (create) headers['Idempotency-Key'] = uuid();
  return { headers, tags: { name }, timeout: '6s' };
}

function seed(url, token, body, status, name) {
  const response = http.post(url, JSON.stringify(body), params(token, name, url === repairs));
  if (response.status !== status) throw new Error(name + ' failed with ' + response.status);
  return response.json('data');
}

function login(category) {
  const username = 'repair-' + uuid().replace(/-/g, '').slice(0,24);
  const password = uuid() + 'Aa7';
  seed(identity + '/register', null, { username, password, email: username + '@example.test',
    fullName: 'Repair Fixture', accountCategory: category }, 201, 'register');
  return seed(identity + '/login', null, { usernameOrEmail: username, password }, 200, 'login').accessToken;
}

function input(deviceId, providerOrganizationId) {
  return { deviceId, providerOrganizationId, problem: 'Screen' };
}

export function setup() {
  const owner = login('INDIVIDUAL');
  const provider = login('ORGANIZATIONAL');
  const shop = seed(organizations, provider, { name: 'Workshop ' + uuid(), organizationType: 'REPAIR_SHOP' },
    201, 'shop').id;
  const equipment = () => seed(devices, owner, { deviceType: 'Laptop', condition: 'WORKING',
    serialNumber: uuid() }, 201, 'equipment').id;
  const sample = seed(repairs, owner, input(equipment(), shop), 201, 'seed');
  const pool = [];
  for (let i = 0; i < fixtures; i++) pool.push(equipment());
  return { owner, provider, shop, sample, pool, race: equipment() };
}

function measured(response, name, status, valid) {
  let row;
  try { row = response.json('data'); } catch (_) { row = null; }
  const ok = check(row, { [name]: value => response.status === status && !!value && valid(value) });
  latency.add(response.timings.duration, { action: name });
  operations.add(1, { action: name });
  errors.add(!ok);
  unexpected.add(ok ? 0 : 1);
  return ok ? row : null;
}

export function read({ owner, provider, shop, sample }) {
  const index = exec.scenario.iterationInTest % 4;
  const byShop = index >= 2;
  const list = index % 2 === 0;
  const route = list ? (byShop ? '?side=PROVIDER&organizationId=' + shop : '?side=REQUESTER')
    + '&limit=3' : '/' + sample.id + (byShop ? '?organizationId=' + shop : '');
  const name = list ? 'list' : 'detail';
  measured(http.get(repairs + route, params(byShop ? provider : owner, name)), name, 200,
    row => list ? Array.isArray(row.items) && row.items.length > 0 &&
      row.items.every(item => item.providerOrganizationId === shop && !('problem' in item))
      : row.id === sample.id && row.status === 'REQUESTED');
}

export function workflow({ owner, provider, shop, pool }) {
  const device = pool[Number(__ENV.OFFSET) + exec.scenario.iterationInTest];
  let row = measured(http.post(repairs, JSON.stringify(input(device, shop)), params(owner, 'create', true)),
    'create', 201, r => r.deviceId === device && r.status === 'REQUESTED' && r.version === 1);
  if (!row) return;
  const id = row.id;
  for (const [action, target, byShop] of [['quote','QUOTED',true], ['accept','ACCEPTED',false],
    ['start','IN_PROGRESS',true], ['complete','COMPLETED',true], ['confirm','CLOSED',false]]) {
    const body = { version: row.version };
    if (action === 'quote') Object.assign(body, { work: 'Cable', amount: '1.25', currency: 'USD' });
    if (action === 'accept') body.quoteId = row.quote.id;
    const path = repairs + '/' + id + '/' + action + (byShop ? '?organizationId=' + shop : '');
    row = measured(http.post(path, JSON.stringify(body), params(byShop ? provider : owner, action)),
      action, 200, r => r.id === id && r.status === target && r.version === body.version + 1 &&
        !!r.quote && !!r.quote.id && (!row.quote || row.quote.id === r.quote.id));
    if (!row) return;
  }
}

export function teardown({ owner, shop, sample, race }) {
  const pair = http.batch([0, 1].map(() => ({ method: 'POST', url: repairs,
    body: JSON.stringify(input(race, shop)), params: { ...params(owner, 'race', true),
      responseCallback: http.expectedStatuses(201, 409) } })));
  const winners = pair.filter(r => r.status === 201);
  const blocked = pair.filter(r => r.status === 409 && r.json('error.code') === 'DEVICE_RESERVED');
  conflicts.add(blocked.length);
  const exclusive = winners.length === 1 && blocked.length === 1;
  unexpected.add(exclusive ? 0 : 1);
  recovery.add(exclusive);
  if (!exclusive) throw new Error('Reservation exclusivity failed');
  for (const row of [sample, winners[0].json('data')]) {
    const cancelled = seed(repairs + '/' + row.id + '/cancel', owner, { version: 1 }, 200, 'cancel');
    if (cancelled.status !== 'CANCELLED') throw new Error('Cancellation failed');
    const deadline = Date.now() + 25000;
    let released = false;
    while (Date.now() < deadline) {
      const response = http.post(devices + '/' + row.deviceId + '/archive', null,
        { ...params(owner, 'archive'), responseCallback: http.expectedStatuses(200,409) });
      if (response.status === 200) { released = response.json('data.status') === 'ARCHIVED'; break; }
      if (response.status !== 409 || response.json('error.code') !== 'DEVICE_RESERVED') break;
      conflicts.add(1);
      sleep(0.25);
    }
    recovery.add(released);
    if (!released) throw new Error('Release did not recover');
  }
}
