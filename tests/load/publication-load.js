import { check } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { Counter, Rate } from 'k6/metrics';

const publicationUrl = (__ENV.PUBLICATION_BASE_URL || 'http://127.0.0.1:8084').replace(/\/+$/, '');
const deviceUrl = (__ENV.DEVICE_BASE_URL || 'http://127.0.0.1:8083').replace(/\/+$/, '');
const identityUrl = (__ENV.IDENTITY_BASE_URL || 'http://127.0.0.1:8081').replace(/\/+$/, '');
const identity = `${identityUrl}/api/v1/identity`;
const devices = `${deviceUrl}/api/v1/devices`;
const publications = `${publicationUrl}/api/v1/publications`;
const flowSuccess = new Rate('publication_flow_success');
const concurrentAccepted = new Counter('publication_concurrency_accepted');
const concurrentConflicts = new Counter('publication_concurrency_conflicts');
const concurrentUnexpected = new Counter('publication_concurrency_unexpected');
const concurrentVus = 5;

export const profiles = {
  smoke: {
    scenarios: {
      smoke: { executor: 'constant-vus', vus: 1, duration: '30s' },
      publication_unique_device_race: concurrentRace(),
    },
    thresholds: thresholds(0.01, 1200, 500, 1200),
  },
  baseline: {
    scenarios: {
      baseline: { executor: 'constant-vus', vus: 1, duration: '1m' },
      publication_unique_device_race: concurrentRace(),
    },
    thresholds: thresholds(0.01, 1200, 500, 1200),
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
      publication_unique_device_race: concurrentRace(),
    },
    thresholds: thresholds(0.01, 1200, 500, 1200),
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
      publication_unique_device_race: concurrentRace(),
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
      publication_unique_device_race: concurrentRace(),
    },
    thresholds: thresholds(0.05, 2500, 1500, 3000),
  },
};

const profileName = __ENV.PUBLICATION_LOAD_PROFILE || 'load';
if (!profiles[profileName]) {
  throw new Error(`Unknown PUBLICATION_LOAD_PROFILE "${profileName}". Choose smoke, baseline, load, stress, or spike.`);
}

export const options = profiles[profileName];

export function setup() {
  const username = __ENV.PUBLICATION_LOAD_USERNAME;
  const password = __ENV.PUBLICATION_LOAD_PASSWORD;
  if (!username || !password) {
    throw new Error('Set PUBLICATION_LOAD_USERNAME and PUBLICATION_LOAD_PASSWORD to a dedicated local test account.');
  }
  for (const [name, url] of [
    ['PUBLICATION_BASE_URL', publicationUrl],
    ['DEVICE_BASE_URL', deviceUrl],
    ['IDENTITY_BASE_URL', identityUrl],
  ]) {
    if (!/^https?:\/\/(localhost|127\.0\.0\.1|host\.docker\.internal)(:\d+)?$/i.test(url)) {
      throw new Error(`${name} must use a loopback or Docker Desktop host URL; this script is restricted to local testing.`);
    }
  }
  const setupAuth = http.post(`${identity}/login`, JSON.stringify({
    usernameOrEmail: username,
    password,
  }), { headers: { Accept: 'application/json', 'Content-Type': 'application/json' } });
  if (setupAuth.status !== 200) {
    throw new Error(`Local Identity setup login failed with HTTP ${setupAuth.status}.`);
  }
  const setupToken = setupAuth.json('data.accessToken');
  if (typeof setupToken !== 'string' || setupToken.split('.').length !== 3) {
    throw new Error('Local Identity setup login returned an invalid access token.');
  }
  const nonce = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
  const deviceType = `Publication-Race-${nonce}`;
  const sharedDevice = http.post(devices, JSON.stringify({
    deviceType,
    condition: 'WORKING',
  }), {
    headers: {
      Accept: 'application/json',
      'Content-Type': 'application/json',
      Authorization: `Bearer ${setupToken}`,
    },
  });
  if (sharedDevice.status !== 201) {
    throw new Error(`Could not create the local unique-index test device (HTTP ${sharedDevice.status}).`);
  }
  const sharedDeviceId = sharedDevice.json('data.id');
  if (typeof sharedDeviceId !== 'string') {
    throw new Error('Local Device setup returned no device ID for the unique-index test.');
  }
  return {
    username,
    password,
    nonce,
    sharedDeviceId,
  };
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

  const deviceType = `Publication-Load-${suffix}`;
  const device = request({
    method: 'POST',
    url: devices,
    name: 'POST /api/v1/devices',
    operation: 'device_create',
    expected: 201,
    token: auth.accessToken,
    body: { deviceType, condition: 'WORKING' },
    verify: (data) => Boolean(data.id)
      && data.deviceType === deviceType
      && data.condition === 'WORKING',
  });
  if (!device) {
    flowSuccess.add(false);
    return;
  }

  const category = `load-${suffix}`;
  const created = request({
    method: 'POST',
    url: publications,
    name: 'POST /api/v1/publications',
    operation: 'publication_create',
    expected: 201,
    token: auth.accessToken,
    body: {
      deviceId: device.id,
      publicationType: 'SALE',
      title: 'Synthetic Publication load test',
      category,
      deviceCondition: 'WORKING',
    },
    verify: (data) => Boolean(data.id)
      && data.deviceId === device.id
      && data.status === 'DRAFT'
      && data.publicationType === 'SALE',
  });
  if (!created) {
    flowSuccess.add(false);
    return;
  }

  const published = request({
    method: 'POST',
    url: `${publications}/${encodeURIComponent(created.id)}/publish`,
    name: 'POST /api/v1/publications/:id/publish',
    operation: 'publication_publish',
    expected: 200,
    token: auth.accessToken,
    verify: (data) => data.id === created.id && data.status === 'PUBLISHED',
  });
  if (!published) {
    flowSuccess.add(false);
    return;
  }

  const page = request({
    method: 'GET',
    url: `${publications}?category=${encodeURIComponent(category)}&page=0&pageSize=10`,
    name: 'GET /api/v1/publications',
    operation: 'publication_list',
    expected: 200,
    verify: (data) => Array.isArray(data.items)
      && data.items.some((item) => item.id === created.id && item.status === 'PUBLISHED'),
  });
  flowSuccess.add(Boolean(page));
}

export function concurrencyRace(credentials) {
  const suffix = `${credentials.nonce}-${exec.vu.idInTest}`;
  const auth = request({
    method: 'POST',
    url: `${identity}/login`,
    name: 'POST /api/v1/identity/login',
    operation: 'race_login',
    expected: 200,
    body: { usernameOrEmail: credentials.username, password: credentials.password },
    verify: (data) => typeof data.accessToken === 'string'
      && data.accessToken.split('.').length === 3,
  });
  if (!auth) {
    concurrentAccepted.add(0);
    concurrentConflicts.add(0);
    return;
  }

  const response = http.post(publications, JSON.stringify({
    deviceId: credentials.sharedDeviceId,
    publicationType: 'SALE',
    title: 'Synthetic concurrent uniqueness check',
    category: `race-${suffix}`,
    deviceCondition: 'WORKING',
  }), {
    headers: {
      Accept: 'application/json',
      'Content-Type': 'application/json',
      Authorization: `Bearer ${auth.accessToken}`,
    },
    tags: {
      name: 'POST /api/v1/publications (shared device race)',
      operation: 'publication_unique_race',
    },
    redirects: 0,
    timeout: '10s',
    responseCallback: http.expectedStatuses(201, 409),
  });
  let payload;
  try {
    payload = response.json();
  } catch (_) {
    payload = null;
  }
  const data = payload && payload.data;
  const error = payload && payload.error;
  const created = response.status === 201
    && Boolean(data)
    && data.deviceId === credentials.sharedDeviceId
    && data.status === 'DRAFT';
  const conflict = response.status === 409
    && Boolean(error)
    && error.code === 'RESOURCE_CONFLICT';
  const unexpected = !created && !conflict;
  check(response, {
    'publication unique-index race returns an accepted or expected conflict outcome': () => !unexpected,
    'publication unique-index race conflict is explicit': () => response.status !== 409 || conflict,
  });
  concurrentAccepted.add(created ? 1 : 0);
  concurrentConflicts.add(conflict ? 1 : 0);
  concurrentUnexpected.add(unexpected ? 1 : 0);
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
    publication_flow_success: [`rate>${1 - errorRate}`],
    'http_req_duration{operation:login}': [`p(95)<${loginMs}`],
    'http_req_duration{operation:race_login}': [`p(95)<${loginMs}`],
    'http_req_duration{operation:publication_list}': [`p(95)<${readMs}`],
    'http_req_duration{operation:device_create}': [`p(95)<${writeMs}`],
    'http_req_duration{operation:publication_create}': [`p(95)<${writeMs}`],
    'http_req_duration{operation:publication_publish}': [`p(95)<${writeMs}`],
    // Latencia bajo contención concurrente (race) para múltiples VUs compitiendo
    // por el índice único del dispositivo, superior a una escritura individual aislada.
    'http_req_duration{operation:publication_unique_race}': ['p(95)<2500'],
    publication_concurrency_accepted: ['count==1'],
    publication_concurrency_conflicts: [`count==${concurrentVus - 1}`],
    publication_concurrency_unexpected: ['count==0'],
  };
}

function concurrentRace() {
  return {
    executor: 'per-vu-iterations',
    exec: 'concurrencyRace',
    vus: concurrentVus,
    iterations: 1,
    maxDuration: '30s',
  };
}
