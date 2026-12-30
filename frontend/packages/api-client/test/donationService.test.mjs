import test from 'node:test';
import assert from 'node:assert/strict';
import { donationService } from '../src/donationService.ts';

function setup(result = { id: 'donation-1' }) {
  const calls = [];
  const service = donationService({ request: async (url, options) => {
    calls.push([url, options]);
    return { data: result };
  } });
  return { calls, service };
}

test('creates a donation with the caller idempotency key', async () => {
  const { calls, service } = setup();
  await service.create({ publicationId: 'publication-1', purpose: 'School equipment' }, 'key-1', 'org-1');
  assert.deepEqual(calls, [[
    '/api/v1/donations?organizationId=org-1',
    { method: 'POST', json: { publicationId: 'publication-1', purpose: 'School equipment' }, idempotencyKey: 'key-1' },
  ]]);
});

test('lists with filters and reads detail', async () => {
  const { calls, service } = setup();
  await service.list({ organizationId: 'org-1', status: 'REQUESTED', limit: 10, cursor: 'next' });
  await service.get('a/b', { organizationId: 'org-1' });
  assert.deepEqual(calls.map(([url]) => url), [
    '/api/v1/donations?organizationId=org-1&status=REQUESTED&limit=10&cursor=next',
    '/api/v1/donations/a%2Fb?organizationId=org-1',
  ]);
});

test('uses expected versions for lifecycle actions', async () => {
  const { calls, service } = setup();
  const version = { expectedVersion: 2 };
  await service.accept('one', version, 'org-1');
  await service.reject('one', version);
  await service.cancel('one', version);
  await service.deliver('one', version);
  await service.confirmReceipt('one', version);
  assert.deepEqual(calls.map(([url, options]) => [url, options.method, options.json]), [
    ['/api/v1/donations/one/accept?organizationId=org-1', 'POST', version],
    ['/api/v1/donations/one/reject', 'POST', version],
    ['/api/v1/donations/one/cancel', 'POST', version],
    ['/api/v1/donations/one/deliver', 'POST', version],
    ['/api/v1/donations/one/confirm-receipt', 'POST', version],
  ]);
});

for (const status of [403, 409, 422]) test(`propagates HTTP ${status}`, async () => {
  const failure = new Error(`HTTP ${status}`);
  const service = donationService({ request: async () => { throw failure; } });
  await assert.rejects(service.accept('one', { expectedVersion: 1 }), failure);
});
