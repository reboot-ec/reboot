import test from 'node:test';
import assert from 'node:assert/strict';
import { repairService } from '../src/repairService.ts';

function setup(result = { id: 'repair-1' }) {
  const calls = [];
  const service = repairService({ request: async (url, options) => {
    calls.push([url, options]);
    return { data: result };
  } });
  return { calls, service };
}

test('creates a repair with the caller idempotency key', async () => {
  const { calls, service } = setup();
  await service.create({ deviceId: 'device-1', providerOrganizationId: 'shop-1', problem: 'Screen damage' }, 'key-1');
  assert.deepEqual(calls, [[
    '/api/v1/repairs',
    { method: 'POST', json: { deviceId: 'device-1', providerOrganizationId: 'shop-1', problem: 'Screen damage' }, idempotencyKey: 'key-1' },
  ]]);
});

test('lists with requester/provider filters and reads detail history', async () => {
  const { calls, service } = setup();
  await service.list({ side: 'PROVIDER', organizationId: 'shop-1', status: 'REQUESTED', limit: 10, cursor: 'next' });
  await service.get('a/b', { organizationId: 'shop-1' });
  await service.history('a/b', { organizationId: 'shop-1', limit: 5, cursor: 'history' });
  assert.deepEqual(calls.map(([url]) => url), [
    '/api/v1/repairs?side=PROVIDER&organizationId=shop-1&status=REQUESTED&limit=10&cursor=next',
    '/api/v1/repairs/a%2Fb?organizationId=shop-1',
    '/api/v1/repairs/a%2Fb/history?organizationId=shop-1&limit=5&cursor=history',
  ]);
});

test('uses versioned lifecycle actions and propagates HTTP failures', async () => {
  const { calls, service } = setup();
  const version = { version: 2 };
  await service.quote('one', { ...version, work: 'Replace screen', amount: '25.00', currency: 'USD' }, 'shop-1');
  await service.accept('one', { ...version, quoteId: 'quote-1' });
  await service.start('one', version);
  await service.complete('one', version);
  await service.confirm('one', version);
  await service.cancel('one', version);
  assert.deepEqual(calls.map(([url, options]) => [url, options.method, options.json]), [
    ['/api/v1/repairs/one/quote?organizationId=shop-1', 'POST', { ...version, work: 'Replace screen', amount: '25.00', currency: 'USD' }],
    ['/api/v1/repairs/one/accept', 'POST', { ...version, quoteId: 'quote-1' }],
    ['/api/v1/repairs/one/start', 'POST', version],
    ['/api/v1/repairs/one/complete', 'POST', version],
    ['/api/v1/repairs/one/confirm', 'POST', version],
    ['/api/v1/repairs/one/cancel', 'POST', version],
  ]);
  const failure = new Error('HTTP 409');
  const denied = repairService({ request: async () => { throw failure; } });
  await assert.rejects(denied.accept('one', { version: 2, quoteId: 'quote-1' }), failure);
});
