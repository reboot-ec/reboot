
const { document, history, location, Response, Event, URL, URLSearchParams, setTimeout } = globalThis;
const scenario = new URLSearchParams(location.search).get('scenario');
const post = globalThis.fetch.bind(globalThis);
const user = { id: scenario === 'organization' ? 'representative' : 'person', status: 'ACTIVE',
  classificationStatus: 'VERIFIED', firstSelectionEligible: false,
  accountCategory: scenario === 'organization' ? 'ORGANIZATIONAL' : 'INDIVIDUAL', fullName: 'Test User', roles: [], email: 'test@example.invalid' };
const team = { id: 'team', name: 'Test Lab', organizationType: 'REPAIR_SHOP', status: 'ACTIVE' };
const page = items => ({ items, page: 0, totalPages: 1, totalElements: items.length });
const ok = data => Response.json({ data, meta: { requestId: 'test' } });
const fail = (status, message, details = []) => Response.json({ error: {
  code: status === 422 ? 'VALIDATION_FAILED' : 'ERROR', message, details, requestId: 'test',
} }, { status });

let device = { id: 'one', deviceType: 'Laptop', brand: 'Example', model: 'A1', status: 'ACTIVE',
  condition: 'UNKNOWN', createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z' };
let registered = scenario !== 'lifecycle';
let publication = { id: 'post', title: 'Reusable laptop', publicationType: 'DONATION',
  deviceId: 'one', status: 'PUBLISHED', updatedAt: device.updatedAt };
let token = 'initial';
let expired = false;
let role = 'MEMBER';
let archiveCount = 0;
let writes = 0;
let gate;
let failure;
const errors = [];

function check(value, message) {
  if (!value) throw new Error(message);
}

globalThis.fetch = async (url, init = {}) => {
  const { pathname, searchParams } = new URL(url, location.href);
  const path = pathname.replace('/api/v1/', '');
  const body = init.body && JSON.parse(init.body);
  const method = init.method || 'GET';
  if (path === 'identity/login') return ok({ user, accessToken: token, refreshToken: 'mock', expiresIn: 3600 });
  if (path === 'identity/refresh') {
    if (scenario === 'oidc') errors.push('OIDC used local token refresh');
    if (expired) return fail(401, 'Expired');
    token = 'renewed';
    return ok({ accessToken: token, refreshToken: 'mock2', expiresIn: 3600 });
  }
  if (path === 'organizations/invitations/mine') return ok([]);
  if (path === 'identity/me') return ok(user);
  if (path === 'organizations/mine' && scenario === 'oidc') return ok(page([]));
  if (path === 'organizations' || path === 'organizations/mine') return ok(page([team]));
  if (path === 'organizations/team') return ok(team);
  if (path === 'organizations/team/members') return ok([{ userId: user.id, role, status: 'ACTIVE' }]);
  if (path.startsWith('publications')) {
    if (new URL(url).port !== '18084') errors.push('Wrong Publication Service URL');
    const bearer = init.headers.get('Authorization');
    const publicRead = method === 'GET' && (path === 'publications' || scenario === 'catalog');
    if (bearer !== (publicRead ? null : 'Bearer ' + token)) errors.push('Wrong publication authentication');
    if (method === 'GET') {
      if (path === 'publications/mine') return ok(page(publication.status === 'PUBLISHED' ? [] : [publication]));
      if (path === 'publications') return ok(page(searchParams.get('category') === 'empty' ? [] : [publication]));
      return ok(publication);
    }
    writes++;
    if (path === 'publications') {
      if (body.ownerUserId || body.aiGenerated || body.organizationId !== (scenario === 'organization' ? 'team' : undefined))
        errors.push('Unexpected draft ownership');
      publication = { ...body, id: 'post', status: 'DRAFT', updatedAt: device.updatedAt };
    } else if (method === 'PATCH') {
      if (body.publicationType || body.deviceId !== 'one') errors.push('Incorrect patch');
      Object.assign(publication, body);
    } else if (path.endsWith('/publish')) {
      if (failure) return failure();
      publication.status = 'PUBLISHED';
    } else if (path.endsWith('/close')) publication.status = 'CLOSED';
    else if (path.endsWith('/cancel')) publication.status = 'CANCELLED';
    else if (path.endsWith('/confirm-ai-draft')) publication.userConfirmed = true;
    else errors.push('Unexpected action');
    return ok(publication);
  }
  if (path.startsWith('devices')) {
    if (init.headers.get('Authorization') !== 'Bearer ' + token) errors.push('Missing or stale bearer token');
    if (scenario === 'authentication' && (token === 'initial' || expired)) return fail(401, 'Unauthorized');
    if (method !== 'GET') writes++;
    if (gate) await gate;
    if (failure) return failure();
    if (path === 'devices') {
      const scoped = searchParams.get('organizationId') === team.id;
      if (scoped !== (scenario === 'organization')) errors.push('Wrong device scope');
      if (method === 'GET' && scenario === 'publications') {
        if (searchParams.get('status') !== 'ACTIVE') errors.push('Missing active filter');
        return ok(page([device, { ...device, id: 'old', status: 'ARCHIVED' }]));
      }
      if (method === 'GET') return ok(page(registered && device.status === searchParams.get('status') ? [device] : []));
      if (body.brand === 'Invalid') return fail(422, 'Invalid input', ['brand: Check brand']);
      if (body.deviceType !== 'Tablet' || body.serialNumber !== 'PRIVATE' || body.ownerUserId) errors.push('Invalid registration');
      registered = true;
      device = { ...device, ...body };
      delete device.serialNumber;
      return ok(device);
    }
    if (path === 'devices/one/history') return ok(page([{ changeType: 'CREATED', occurredAt: device.createdAt, deviceVersion: 1 }]));
    if (path === 'devices/one/archive') {
      archiveCount++;
      device.status = 'ARCHIVED';
    }
    if (method === 'PATCH') {
      if ('serialNumber' in body || 'ownerOrganizationId' in body) errors.push('Unexpected private field');
      Object.assign(device, body);
    }
    return ok(device);
  }
  errors.push('Unexpected request ' + path);
  return fail(404, 'Unexpected request');
};

const find = selector => document.querySelector(selector);
const text = () => document.body.innerText;
async function wait(predicate, label) {
  for (let attempt = 0; attempt < 250; attempt++) {
    const result = predicate();
    if (result) return result;
    await new Promise(resolve => setTimeout(resolve, 20));
  }
  throw new Error('Missing ' + label + ' at ' + location.pathname + '\n' + text());
}
const see = label => wait(() => text().includes(label), label);
const control = label => [...document.querySelectorAll('button,a')].find(el => el.innerText.trim() === label);
async function click(label) {
  const element = await wait(() => control(label), label);
  check(!element.disabled, label + ' disabled');
  element.click();
}
function fill(name, value) {
  const input = find('[name="' + name + '"]');
  Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), 'value').set.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
}
function pauseRequests() {
  let release;
  gate = new Promise(resolve => { release = resolve; });
  return () => { gate = undefined; release(); };
}

async function lifecycle() {
  const release = pauseRequests();
  await click('My devices');
  await wait(() => find('.devices .spinner'), 'loading indicator');
  release();
  await see('No active devices yet.');
  await click('Register device');
  await wait(() => find('[name=deviceType]'), 'device form');
  await click('Register device');
  await see('This field is required.');
  fill('deviceType', '   ');
  await click('Register device');
  await see('Enter a device type.');
  check(!writes, 'Invalid form reached API');
  fill('deviceType', ' Tablet ');
  fill('brand', 'Invalid');
  fill('serialNumber', 'PRIVATE');
  await click('Register device');
  await wait(() => find('[name=brand][aria-invalid=true]'), 'field error');
  await see('Check brand');
  fill('brand', 'Example');
  const finish = pauseRequests();
  await click('Register device');
  await see('Saving');
  check(find('button[type=submit]').disabled, 'Duplicate submit possible');
  finish();
  await see('Device registered.');
  await see('History');
  await wait(() => find('.devices section p')?.textContent.includes('Registered'), 'history entry');
  check(!text().includes('PRIVATE'), 'Serial disclosed');
  await click('Edit details');
  await click('Save changes');
  await see('Change at least one field');
  fill('model', 'B2');
  await click('Save changes');
  await see('Model: B2');
  await click('Update condition');
  const select = await wait(() => find('form select'), 'condition selector');
  select.value = 'WORKING';
  select.dispatchEvent(new Event('change', { bubbles: true }));
  await click('Update condition');
  await see('Working');
  await click('Archive');
  await click('Cancel');
  await click('Archive');
  check(!archiveCount, 'Archived without confirmation');
  await click('Confirm archive');
  await see('Device archived.');
  check(archiveCount === 1 && !control('Edit details') && !control('Archive'), 'Invalid archived actions');
  await click('Back to devices');
  await see('Example B2');
  check(find('.devices select').value === 'ARCHIVED', 'Archived filter lost');
  await click('View details');
  await see('Model: B2');
  await click('Directory');
  await see('Test Lab');
  await click('Home');
  await see('Welcome, Test User');
}

async function authentication() {
  failure = () => fail(503, 'Temporarily unavailable');
  await click('My devices');
  await see('Temporarily unavailable');
  check(token === 'renewed', 'Token was not refreshed');
  failure = undefined;
  await click('Retry');
  await see('Example A1');
  failure = () => fail(404, 'Device not found');
  await click('View details');
  await see('Device not found');
  failure = undefined;
  await click('Retry');
  await see('Model: A1');
  await click('Archive');
  failure = () => fail(403, 'Access denied');
  await click('Confirm archive');
  await see('Access denied');
  check(!archiveCount && !text().includes('Device archived.'), 'Denied archive reported success');
  await click('Cancel');
  expired = true;
  await click('Back to devices');
  await wait(() => find('[name=usernameOrEmail]'), 'login after failed refresh');
}

function choose(name, value) {
  const field = find('[name=' + name + ']');
  field.value = value;
  field.dispatchEvent(new Event('change', { bubbles: true }));
}

async function catalog() {
  history.replaceState(null, '', '/publications');
  await import('../src/main.tsx');
  await see('Reusable laptop');
  fill('category', 'empty');
  await click('Apply filters');
  await see('No publications found.');
  await click('Reset');
  await click('Reusable laptop');
  await wait(() => location.pathname === '/publications/post', 'public detail');
  await see('Reusable laptop');
  check(!control('Retire') && !control('Edit draft'), 'Public write controls');
}

async function publications() {
  await click('My publications');
  await click('New draft');
  await wait(() => find('[name=deviceId]'), 'picker');
  check(!find('option[value=old]'), 'Archived device offered');
  check(document.documentElement.scrollWidth <= globalThis.innerWidth, 'Draft overflows viewport');
  await click('Save draft');
  await see('Select an option.');
  choose('publicationType', 'SALE');
  fill('title', 'Laptop sale');
  fill('price', '-1');
  await click('Save draft');
  await see('Check the value');
  check(!writes, 'Invalid draft submitted');
  fill('price', '12.50');
  await click('Save draft');
  await see('Draft saved.');
  check(!control('Publish'), 'Missing device');
  await click('Edit draft');
  await wait(() => find('[name=deviceId]'), 'picker');
  choose('deviceId', 'one');
  await click('Save changes');
  await click('Publish');
  await click('Go back');
  check(publication.status === 'DRAFT', 'No confirmation');
  failure = () => fail(409, 'Device changed.');
  await click('Publish');
  await click('Confirm');
  await see('Device changed.');
  failure = null;
  await click('Publish');
  await click('Confirm');
  await see('Published');
  check(!control('Edit draft'), 'Editable after publication');
  await click('Retire');
  await click('Confirm');
  await see('Closed');
  check(!control('Cancel publication') && !control('Retire'), 'Closed state');
  publication = { ...publication, status: 'PENDING_CONFIRMATION', aiGenerated: true };
  await click('My publications');
  await wait(() => find('[name=status]'), 'status filter');
  choose('status', 'PENDING_CONFIRMATION');
  choose('type', 'SALE');
  await click('Apply filters');
  await wait(() => location.search.includes('status=PENDING_CONFIRMATION') && location.search.includes('type=SALE'), 'mine filters');
  await click('Laptop sale');
  await see('Confirm reviewed draft');
  check(!control('Publish'), 'Unconfirmed draft');
  await click('Confirm reviewed draft');
  await click('Confirm');
  await see('Draft confirmed.');
  await click('Cancel publication');
  await click('Confirm');
  await see('Cancelled');
  check(!control('Publish') && !control('Edit draft'), 'Cancelled state');
}

async function organization() {
  await click('Overview');
  await see('Team overview');
  const link = await wait(() => find('a[href="/organizations/team/devices"]'), 'organization devices');
  link.click();
  await see('Example A1');
  check(!control('Register device') && !control('New draft'), 'Member can write');
  await click('View details');
  await see('Model: A1');
  check(!control('Edit details') && !control('Archive'), 'Member can write');
  role = 'ADMIN';
  await click('Overview');
  await wait(() => find('a[href="/organizations/team/devices"]'), 'organization devices').then(el => el.click());
  await see('Example A1');
  await click('Register device');
  await wait(() => find('[name=deviceType]'), 'organization form');
  fill('deviceType', 'Tablet');
  fill('serialNumber', 'PRIVATE');
  await click('Register device');
  await see('Device registered.');
  await see('Test Lab · Devices');
  await click('Back to devices');
  await click('New draft');
  await wait(() => find('[name=deviceId]'), 'team picker');
  choose('publicationType', 'DONATION');
  choose('deviceId', 'one');
  await click('Save draft');
  await see('Draft saved.');
  check(location.pathname === '/organizations/team/publications/post', 'Wrong organization management URL');
}

async function oidc() {
  const { createElement } = await import('react');
  const { createRoot } = await import('react-dom/client');
  const { HashRouter } = await import('react-router-dom');
  const { OidcOrganizationArea } = await import('../src/pages/OidcOrganizationArea');
  token = 'oidc-access';
  let signedOut = false;
  location.hash = '#/dashboard';
  createRoot(find('#root')).render(createElement(HashRouter, null, createElement(OidcOrganizationArea, {
    manager: { getUser: async () => ({ access_token: token, expired: false }) },
    signOut: async () => { signedOut = true; },
    renderProfile: () => null,
  })));
  await see('Welcome, Test User');
  await click('My devices');
  await see('Example A1');
  check(location.hash === '#/devices', 'Hash navigation failed');
  await click('My publications');
  await see('No publications found.');
  await click('My devices');
  await see('Example A1');
  failure = () => fail(401, 'Expired');
  await click('View details');
  await click('Sign out to sign in again');
  check(signedOut, 'OIDC sign-out was not called');
}

async function run() {
  if (scenario === 'catalog') {
    await catalog();
    check(!errors.length, errors.join(', '));
    return;
  }
  if (scenario === 'oidc') {
    await oidc();
    check(!errors.length, errors.join(', '));
    return;
  }
  history.replaceState(null, '', '/devices');
  await import('../src/main.tsx');
  await wait(() => find('[name=usernameOrEmail]'), 'protected route redirect');
  check(!writes && location.pathname === '/login', 'Anonymous access');
  fill('usernameOrEmail', user.email);
  fill('password', 'mock');
  await click('Sign in');
  await see(scenario === 'organization' ? 'Test Lab' : 'Welcome, Test User');
  await ({ lifecycle, authentication, organization, publications })[scenario]();
  check(!errors.length, errors.join(', '));
}

run().then(() => 'passed', error => error.stack).then(body => post('/result', { method: 'POST', body }));
