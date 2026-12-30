import http from 'k6/http';
import crypto from 'k6/crypto';
import { check } from 'k6';
import { Rate, Trend } from 'k6/metrics';

const identity = 'http://127.0.0.1:8081/api/v1/identity';
const organizations = 'http://127.0.0.1:8082/api/v1/organizations';
const devices = 'http://127.0.0.1:8083/api/v1/devices';
const publications = 'http://127.0.0.1:8084/api/v1/publications';
const recycling = 'http://127.0.0.1:8087/api/v1/recycling';
const profile = __ENV.RECYCLING_LOAD_PROFILE || 'smoke';
const phases = { smoke: [[5, 30]], baseline: [[10, 60]], load: [[20, 120]],
  stress: [[20, 60], [40, 60], [60, 60]], spike: [[5, 30], [60, 30], [5, 30]] };
if (!phases[profile]) throw new Error('Unknown Recycling profile');
const latency = new Trend('recycling_latency', true);
const errors = new Rate('recycling_unexpected');
const scenarios = {};
let elapsed = 0;
for (const [vus, duration] of phases[profile]) {
  scenarios['phase_' + elapsed] = { executor: 'constant-vus', vus, startTime: elapsed + 's',
    duration: duration + 's', gracefulStop: '8s' };
  elapsed += duration;
}

export const options = {
  scenarios, maxRedirects: 0, setupTimeout: '5m',
  systemTags: ['name', 'status', 'method', 'scenario', 'expected_response'],
  thresholds: { recycling_latency: ['p(95)<2000'], recycling_unexpected: ['rate<0.01'],
    checks: ['rate>0.99'] },
};

function uuid() {
  const bytes = new Uint8Array(crypto.randomBytes(16));
  bytes[6] = (bytes[6] & 15) | 64; bytes[8] = (bytes[8] & 63) | 128;
  const h = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
  return [h.slice(0,8), h.slice(8,12), h.slice(12,16), h.slice(16,20), h.slice(20)].join('-');
}
function params(token, name, create = false, idempotencyKey = null) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  if (create) headers['Idempotency-Key'] = idempotencyKey || uuid();
  return { headers, tags: { name }, timeout: '6s' };
}
function request(method, url, token, name, body, status, create = false, idempotencyKey = null) {
  const response = http.request(method, url, body && JSON.stringify(body), params(token, name, create, idempotencyKey));
  let data; try { data = response.json('data'); } catch (_) { data = null; }
  const acceptedStatus = Array.isArray(status) ? status.includes(response.status) : response.status === status;
  const ok = check(data, { [name]: row => acceptedStatus && (response.status === 503 || !!row) });
  latency.add(response.timings.duration, { action: name }); errors.add(!ok, { action: name });
  if (!ok) console.error(`${name} failed: status=${response.status} body=${response.body}`);
  return ok ? data : null;
}
function probe(method, url, token, name, expectedStatus, predicate) {
  const response = http.request(method, url, null, params(token, name));
  let body; try { body = response.json(); } catch (_) { body = null; }
  const ok = check(body, { [name]: value => response.status === expectedStatus && predicate(value) });
  latency.add(response.timings.duration, { action: name }); errors.add(!ok, { action: name });
  if (!ok) console.error(`${name} failed: status=${response.status} body=${response.body}`);
  return ok;
}
function register(category, prefix) {
  const username = prefix + '-' + uuid().replace(/-/g, '').slice(0, 20);
  const password = uuid() + 'Aa7';
  request('POST', identity + '/register', '', 'register', { username, password,
    email: username + '@example.test', fullName: 'Recycling Load Fixture',
    accountCategory: category }, 201);
  return request('POST', identity + '/login', '', 'login',
    { usernameOrEmail: username, password }, 200).accessToken;
}
export function setup() {
  const token = register('INDIVIDUAL', 'recycling-owner');
  const providerToken = register('ORGANIZATIONAL', 'recycling-center');
  const organization = request('POST', organizations, providerToken, 'organization', {
    name: 'Recycling Load Center ' + uuid(), organizationType: 'RECYCLING_CENTER' }, 201);
  const device = request('POST', devices, token, 'device', {
    deviceType: 'Laptop', condition: 'WORKING', serialNumber: 'private-' + uuid() }, 201);
  if (!organization) throw new Error('Recycling fixture organization creation failed; see response above');
  if (!device) throw new Error('Recycling fixture device creation failed; see response above');
  const deviceId = device.id;
  const providerOrganizationId = organization.id;
  const publication = request('POST', publications, token, 'publication', {
    deviceId, publicationType: 'RECYCLING', title: 'Recycle laptop', category: 'Computers',
    deviceCondition: 'WORKING' }, 201);
  if (!publication) throw new Error('Recycling fixture publication creation failed; see response above');
  request('POST', publications + '/' + publication.id + '/publish', token, 'publish', null, 200);
  const idempotencyKey = uuid();
  const row = request('POST', recycling, token, 'create', { deviceId, providerOrganizationId,
    publicationId: publication.id,
    notes: 'Recycle after inspection' }, [201, 503], true, idempotencyKey);
  return { token, id: row && row.id, deviceId, providerOrganizationId,
    publicationId: publication.id, idempotencyKey };
}
export default function (fixture) {
  probe('GET', 'http://127.0.0.1:8087/actuator/health', '', 'health', 200,
    body => body && body.status === 'UP');
  probe('POST', recycling, '', 'unauthorized_create', 401, () => true);
  const row = request('POST', recycling, fixture.token, 'create_authenticated', {
    deviceId: fixture.deviceId, providerOrganizationId: fixture.providerOrganizationId,
    publicationId: fixture.publicationId, notes: 'Recycle after inspection' }, [201, 503], true,
    fixture.idempotencyKey);
  if (row && fixture.id) {
    request('GET', recycling + '/' + fixture.id, fixture.token, 'detail', null, 200);
    request('GET', recycling + '/' + fixture.id + '/history', fixture.token, 'history', null, 200);
  }
}
