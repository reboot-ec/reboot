import { check } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { Rate } from 'k6/metrics';

const deviceUrl = (__ENV.DEVICE_BASE_URL || 'http://127.0.0.1:8083').replace(/\/+$/, '');
const identityUrl = (__ENV.IDENTITY_BASE_URL || 'http://127.0.0.1:8081').replace(/\/+$/, '');
const identity = `${identityUrl}/api/v1/identity`;
const devices = `${deviceUrl}/api/v1/devices`;
const flowSuccess = new Rate('device_flow_success');

export const profiles = {
  smoke: {
    scenarios: { smoke: { executor: 'constant-vus', vus: 1, duration: '30s' } },
    thresholds: thresholds(0.01, 1200, 500, 1200),
  },
  baseline: {
    scenarios: { baseline: { executor: 'constant-vus', vus: 1, duration: '1m' } },
    thresholds: thresholds(0.01, 1200, 750, 1500),
  },
  load: {
    scenarios: {
      local_load: {
        executor: 'ramping-vus',
        startVUs: 0,
        stages: [
          { duration: '30s', target: 5 },
          { duration: '2m', target: 5 },
          { duration: '30s', target: 0 },
        ],
      },
    },
    thresholds: thresholds(0.01, 1200, 750, 1500),
  },
  stress: {
    scenarios: {
      local_stress: {
        executor: 'ramping-vus',
        startVUs: 0,
        stages: [
          { duration: '30s', target: 10 },
          { duration: '1m', target: 20 },
          { duration: '30s', target: 30 },
          { duration: '45s', target: 30 },
          { duration: '30s', target: 0 },
        ],
      },
    },
    thresholds: thresholds(0.05, 2500, 1500, 3000),
  },
  spike: {
    scenarios: {
      local_spike: {
        executor: 'ramping-vus',
        startVUs: 0,
        stages: [
          { duration: '30s', target: 5 },
          { duration: '10s', target: 30 },
          { duration: '30s', target: 30 },
          { duration: '30s', target: 5 },
          { duration: '20s', target: 0 },
        ],
      },
    },
    thresholds: thresholds(0.05, 2500, 1500, 3000),
  },
};

const profileName = __ENV.DEVICE_LOAD_PROFILE || 'load';
if (!profiles[profileName]) {
  throw new Error(`Unknown DEVICE_LOAD_PROFILE "${profileName}". Choose smoke, baseline, load, stress, or spike.`);
}

export const options = profiles[profileName];

export function setup() {
  const username = __ENV.DEVICE_LOAD_USERNAME;
  const password = __ENV.DEVICE_LOAD_PASSWORD;
  if (!username || !password) {
    throw new Error('Set DEVICE_LOAD_USERNAME and DEVICE_LOAD_PASSWORD to a dedicated local test account.');
  }
  for (const [name, url] of [['DEVICE_BASE_URL', deviceUrl], ['IDENTITY_BASE_URL', identityUrl]]) {
    if (!/^https?:\/\/(localhost|127\.0\.0\.1|host\.docker\.internal)(:\d+)?$/i.test(url)) {
      throw new Error(`${name} must use a loopback or Docker Desktop host URL; this script is restricted to local testing.`);
    }
  }
  return { username, password, nonce: `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}` };
}

export default function run(credentials) {
  const suffix = `${credentials.nonce}-${exec.vu.idInTest}-${exec.scenario.iterationInTest}`;
  const auth = request({
    method: 'POST',
    url: `${identity}/login`,
    name: 'POST /api/v1/identity/login',
    operation: 'login',
    expected: 200,
    body: { usernameOrEmail: credentials.username, password: credentials.password },
    verify: (data) => typeof data.accessToken === 'string'
      && data.accessToken.split('.').length === 3,
  });
  if (!auth) {
    flowSuccess.add(false);
    return;
  }

  const deviceType = `Load-${suffix}`;
  const serialNumber = `local-${suffix}`;
  const created = request({
    method: 'POST',
    url: devices,
    name: 'POST /api/v1/devices',
    operation: 'device_create',
    expected: 201,
    token: auth.accessToken,
    body: { deviceType, serialNumber, condition: 'WORKING' },
    verify: (data) => Boolean(data.id)
      && data.deviceType === deviceType
      && data.condition === 'WORKING'
      && data.serialNumber === undefined,
  });
  if (!created) {
    flowSuccess.add(false);
    return;
  }

  const page = request({
    method: 'GET',
    url: `${devices}?page=0&pageSize=10&condition=WORKING`,
    name: 'GET /api/v1/devices',
    operation: 'device_list',
    expected: 200,
    token: auth.accessToken,
    verify: (data) => Array.isArray(data.items)
      && data.items.some((device) => device.id === created.id)
      && data.items.every((device) => device.serialNumber === undefined),
  });
  if (!page) {
    flowSuccess.add(false);
    return;
  }

  const description = `Updated ${suffix}`;
  const updated = request({
    method: 'PATCH',
    url: `${devices}/${encodeURIComponent(created.id)}`,
    name: 'PATCH /api/v1/devices/:id',
    operation: 'device_update',
    expected: 200,
    token: auth.accessToken,
    body: { description },
    verify: (data) => data.id === created.id
      && data.description === description
      && data.serialNumber === undefined,
  });
  flowSuccess.add(Boolean(updated));
}

function request({ method, url, name, operation, expected, body, token, verify }) {
  const headers = { Accept: 'application/json' };
  if (body) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = http.request(method, url, body ? JSON.stringify(body) : null, {
    headers,
    tags: { name, operation },
    redirects: 0,
    timeout: '10s',
    responseCallback: http.expectedStatuses(expected),
  });
  let data;
  if (response.status === expected) {
    try {
      data = response.json('data');
    } catch (_) {
      // The response contract check below records malformed JSON as a failed step.
    }
  }
  const passed = check(response, {
    [`${operation}: HTTP ${expected}`]: (result) => result.status === expected,
    [`${operation}: response contract`]: () => Boolean(data) && verify(data),
  });
  return passed ? data : null;
}

function thresholds(errorRate, loginMs, readMs, writeMs) {
  return {
    iterations: ['count>0'],
    checks: [`rate>${1 - errorRate}`],
    http_req_failed: [`rate<${errorRate}`],
    device_flow_success: [`rate>${1 - errorRate}`],
    'http_req_duration{operation:login}': [`p(95)<${loginMs}`],
    'http_req_duration{operation:device_list}': [`p(95)<${readMs}`],
    'http_req_duration{operation:device_create}': [`p(95)<${writeMs}`],
    'http_req_duration{operation:device_update}': [`p(95)<${writeMs}`],
  };
}
