import http from 'k6/http';
import exec from 'k6/execution';
import crypto from 'k6/crypto';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend, Gauge } from 'k6/metrics';

const identity = 'http://127.0.0.1:8081/api/v1/identity';
const organizations = 'http://127.0.0.1:8082/api/v1/organizations';
const devices = 'http://127.0.0.1:8083/api/v1/devices';
const publications = 'http://127.0.0.1:8084/api/v1/publications';
const donations = 'http://127.0.0.1:8086/api/v1/donations';
const profile = __ENV.DONATION_LOAD_PROFILE || 'smoke';
const phases = {
  smoke: [[5, 30]], load: [[20, 120]], stress: [[20, 60], [40, 60], [60, 60]],
  spike: [[5, 30], [60, 30], [5, 30]],
};
const baseline = profile === 'baseline';
if (!baseline && !phases[profile]) throw new Error('Unknown donation profile');
const scenarios = {};
let elapsed = 0;
if (baseline) {
  scenarios.baseline = { executor: 'constant-arrival-rate', rate: 10, timeUnit: '1s',
    duration: '10m', preAllocatedVUs: 12, maxVUs: 40 };
} else {
  for (const [vus, duration] of phases[profile]) {
    scenarios['phase_' + elapsed] = { executor: 'constant-vus', vus, startTime: elapsed + 's',
      duration: duration + 's', gracefulStop: '8s' };
    elapsed += duration;
  }
}

const latency = new Trend('donation_latency', true);
const requests = new Counter('donation_requests');
const conflicts = new Counter('donation_expected_conflicts');
const errors = new Rate('donation_unexpected');
const active = new Gauge('donation_active_vus');
const recovery = new Rate('donation_recovery');
export const options = {
  scenarios, maxRedirects: 0, setupTimeout: '5m', teardownTimeout: '3m',
  systemTags: ['name', 'status', 'method', 'scenario', 'expected_response'],
  thresholds: {
    donation_latency: ['p(95)<2000'], donation_unexpected: ['rate<0.01'], checks: ['rate>0.99'],
    donation_recovery: ['rate==1'], donation_expected_conflicts: ['count==1'],
    ...(baseline ? { dropped_iterations: ['count==0'], donation_requests: ['count==6000'] } : {}),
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
  const response = http.post(url, JSON.stringify(body), params(token, name, url.startsWith(donations)));
  if (response.status !== status) throw new Error(name + ' failed with ' + response.status);
  return response.json('data');
}

function login(category) {
  const username = 'donation-' + uuid().replace(/-/g, '').slice(0,24);
  const password = uuid() + 'Aa7';
  seed(identity + '/register', null, { username, password, email: username + '@example.test',
    fullName: 'Donation Fixture', accountCategory: category }, 201, 'register');
  return seed(identity + '/login', null, { usernameOrEmail: username, password }, 200, 'login').accessToken;
}

function institution() {
  const token = login('ORGANIZATIONAL');
  const org = seed(organizations, token, { name: 'School ' + uuid(), organizationType: 'INSTITUTION' }, 201, 'school');
  return { token, scope: '?organizationId=' + org.id };
}

function listing(owner) {
  const deviceId = seed(devices, owner, { deviceType: 'Laptop', condition: 'WORKING', serialNumber: uuid() },
    201, 'device').id;
  const draft = seed(publications, owner, { deviceId, publicationType: 'DONATION', title: 'Donation',
    category: 'Computers', deviceCondition: 'WORKING' }, 201, 'draft');
  seed(publications + '/' + draft.id + '/publish', owner, null, 200, 'publish');
  return draft.id;
}

function apply(party, publicationId) {
  return seed(donations + party.scope, party.token, { publicationId, purpose: 'Lab' }, 201, 'request');
}

export function setup() {
  const owner = login('INDIVIDUAL');
  const school = institution();
  const pool = [];
  const size = baseline ? 40 : phases[profile].reduce((n, [vus]) => n + vus, 0);
  for (let i = 0; i < size; i++) pool.push(listing(owner));
  return { school, owner, pool, sample: apply(school, listing(owner)), race: listing(owner), other: institution() };
}

// A VU owns one listing and alternates application and withdrawal. One measured request per iteration.
let current;
export default function ({ school, pool, sample }) {
  const step = exec.scenario.iterationInTest % 5;
  const write = step === 0;
  const action = write ? (current ? 'withdraw' : 'apply') : (step % 2 ? 'detail' : 'list');
  const root = donations + school.scope;
  const opts = params(school.token, action, write);
  let response;
  if (action === 'apply') {
    response = http.post(root, JSON.stringify({ publicationId: pool[exec.vu.idInTest - 1], purpose: 'Lab' }), opts);
  } else if (action === 'withdraw') {
    response = http.post(donations + '/' + current.id + '/cancel' + school.scope,
      JSON.stringify({ expectedVersion: current.version }), opts);
  } else {
    response = http.get(action === 'list' ? root + '&limit=10' :
      donations + '/' + sample.id + school.scope, opts);
  }
  let data;
  try { data = response.json('data'); } catch (_) { data = null; }
  const ok = check(data, { [action]: row => !!row && response.status === (action === 'apply' ? 201 : 200) &&
    (action === 'list' ? Array.isArray(row.items) && row.items.length <= 10 :
      action === 'withdraw' ? row.id === current.id && row.version === 2 && row.status === 'CANCELLED' :
        !!row.id && row.status === 'REQUESTED' && row.version === 1 && (write || row.id === sample.id)) });
  latency.add(response.timings.duration, { action });
  requests.add(1, { action });
  errors.add(!ok, { action });
  active.add(exec.instance.vusActive);
  if (write && ok) current = current ? null : data;
  if (!baseline) sleep(0.25);
}

function consistent({ owner, school, other, race, sample }) {
  const read = id => http.get(donations + '/' + id, params(owner, 'verify')).json('data');
  const candidates = [apply(school, race), apply(other, race)];
  const results = http.batch(candidates.map(row => ({
    method: 'POST', url: donations + '/' + row.id + '/accept', body: JSON.stringify({ expectedVersion: 1 }),
    params: { ...params(owner, 'race', true), responseCallback: http.expectedStatuses(200, 409) },
  })));
  const winner = results.findIndex(r => r.status === 200);
  const expected = results.filter(r => r.status === 409 &&
    ['OPERATION_PENDING', 'VERSION_CONFLICT'].includes(r.json('error.code'))).length;
  conflicts.add(expected);
  if (winner < 0 || expected !== 1 || read(candidates[1 - winner].id).status !== 'REJECTED') return false;
  const id = candidates[winner].id;
  if (read(id).status !== 'ACCEPTED') return false;
  seed(donations + '/' + id + '/cancel', owner, { expectedVersion: 2 }, 200, 'cancel');
  for (let i = 0; i < 40; i++) {
    const row = read(id);
    if (!row.pendingAction) {
      const visible = http.get(publications + '/' + race, params(null, 'visibility'));
      if (row.status !== 'CANCELLED' || row.version !== 3 || visible.status !== 200 ||
          visible.json('data.status') !== 'PUBLISHED' || read(sample.id).status !== 'REQUESTED') return false;
      return seed(devices + '/' + visible.json('data.deviceId') + '/archive', owner, null, 200, 'release').status === 'ARCHIVED';
    }
    sleep(0.5);
  }
  return false;
}

export function teardown(data) {
  let ok = false;
  try { ok = consistent(data); } finally {
    recovery.add(ok);
    check(ok, { 'one winner and cleanup confirmed': value => value });
  }
}
