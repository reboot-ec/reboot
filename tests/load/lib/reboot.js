import { check, sleep } from 'k6';
import exec from 'k6/execution';
import http from 'k6/http';
import { Rate } from 'k6/metrics';

const gatewayUrl = __ENV.API_GATEWAY_URL;
const oidcIssuer = (__ENV.OIDC_ISSUER || '').replace(/\/+$/, '');
const identityUrl = (__ENV.IDENTITY_BASE_URL || gatewayUrl || 'http://127.0.0.1:8081')
  .replace(/\/+$/, '');
const organizationUrl = (__ENV.ORGANIZATION_BASE_URL || gatewayUrl || 'http://127.0.0.1:8082')
  .replace(/\/+$/, '');
const identity = `${identityUrl}/api/v1/identity`;
const organizations = `${organizationUrl}/api/v1/organizations`;
const success = new Rate('reboot_flow_success');
const ok = http.expectedStatuses(200);
const created = http.expectedStatuses(201);

export function setup() {
  const nonce = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
  return { nonce };
}

export function thresholds({ errorRate, loginMs, readMs, writeMs }) {
  const common = {
    iterations: ['count>0'],
    http_req_failed: [`rate<${errorRate}`],
    reboot_flow_success: [`rate>${1 - errorRate}`],
    'http_req_duration{operation:organization_list}': [`p(95)<${readMs}`],
  };
  if (oidcIssuer) {
    return { ...common, 'http_req_duration{operation:oidc_discovery}': [`p(95)<${readMs}`] };
  }
  return {
    ...common,
    'http_req_duration{operation:login}': [`p(95)<${loginMs}`],
    'http_req_duration{operation:profile}': [`p(95)<${readMs}`],
    'http_req_duration{operation:organization_detail}': [`p(95)<${readMs}`],
    'http_req_duration{operation:organization_create}': [`p(95)<${writeMs}`],
    'http_req_duration{operation:register}': [`p(95)<${writeMs}`],
  };
}

function request({ method, url, name, operation, expected, body, token, verify, wrapped = true }) {
  const headers = { Accept: 'application/json' };
  if (body) {
    headers['Content-Type'] = 'application/json';
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  const response = http.request(method, url, body ? JSON.stringify(body) : null, {
    headers,
    tags: { name, operation },
    redirects: 0,
    timeout: '10s',
    responseCallback: expected === 201 ? created : ok,
  });
  let data;
  if (response.status === expected) {
    try {
      data = wrapped ? response.json('data') : response.json();
    } catch (_) {
      // The contract check below records malformed JSON as a failed step.
    }
  }
  return check(response, {
    [`${operation}: HTTP ${expected}`]: (result) => result.status === expected,
    [`${operation}: response contract`]: () => Boolean(data && verify(data)),
  }) ? data : null;
}

function journey(nonce) {
  // Each owner can create one organization. Register a new owner for each journey.
  const suffix = `${nonce}-${exec.vu.idInTest}-${exec.scenario.iterationInTest}`;
  const username = `load-${suffix}`;
  const email = `${username}@example.test`;
  const password = `Reboot!${Math.random().toString(36).slice(2)}-${suffix}`;
  const registered = request({
    method: 'POST', url: `${identity}/register`, name: 'POST /api/v1/identity/register',
    operation: 'register', expected: 201,
    body: { username, email, password, accountCategory: 'ORGANIZATIONAL', fullName: 'REBOOT Load Test' },
    verify: (data) => data.id && data.email === email,
  });
  if (!registered) return false;

  sleep(0.5 + Math.random() * 1);
  const auth = request({
    method: 'POST', url: `${identity}/login`, name: 'POST /api/v1/identity/login',
    operation: 'login', expected: 200,
    body: { usernameOrEmail: email, password, authProvider: 'LOCAL', clientType: 'WEB' },
    verify: (data) =>
      typeof data.accessToken === 'string' && data.accessToken.split('.').length === 3 &&
      data.user && data.user.id === registered.id,
  });
  if (!auth) return false;

  const token = auth.accessToken;
  const profile = request({
    method: 'GET', url: `${identity}/me`, name: 'GET /api/v1/identity/me',
    operation: 'profile', expected: 200, token,
    verify: (data) => data.id === registered.id && data.email === email,
  });
  if (!profile) return false;

  const listing = request({
    method: 'GET', url: `${organizations}?page=0&pageSize=10`,
    name: 'GET /api/v1/organizations', operation: 'organization_list', expected: 200,
    verify: (data) => Array.isArray(data.items),
  });
  if (!listing) return false;

  sleep(1 + Math.random() * 2);
  const organizationName = `REBOOT Load ${suffix}`;
  const organization = request({
    method: 'POST', url: organizations, name: 'POST /api/v1/organizations',
    operation: 'organization_create', expected: 201, token,
    body: { name: organizationName, organizationType: 'COMPANY', contactEmail: email },
    verify: (data) => data.id && data.name === organizationName &&
      data.createdByUserId === registered.id,
  });
  if (!organization) return false;

  return Boolean(request({
    method: 'GET', url: `${organizations}/${encodeURIComponent(organization.id)}`,
    name: 'GET /api/v1/organizations/:id', operation: 'organization_detail', expected: 200,
    verify: (data) => data.id === organization.id && data.name === organizationName,
  }));
}

export default function run({ nonce }) {
  success.add(oidcIssuer ? oidcReadJourney() : journey(nonce));
  sleep(1 + Math.random() * 2);
}

function oidcReadJourney() {
  const metadata = request({
    method: 'GET', url: `${oidcIssuer}/.well-known/openid-configuration`,
    name: 'GET OIDC discovery', operation: 'oidc_discovery', expected: 200, wrapped: false,
    verify: (data) => data.issuer === oidcIssuer &&
      data.token_endpoint === `${oidcIssuer}/protocol/openid-connect/token`,
  });
  if (!metadata) return false;
  return Boolean(request({
    method: 'GET', url: `${organizations}?page=0&pageSize=10`,
    name: 'GET /api/v1/organizations', operation: 'organization_list', expected: 200,
    verify: (data) => Array.isArray(data.items),
  }));
}
