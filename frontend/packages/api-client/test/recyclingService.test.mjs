import test from 'node:test';
import assert from 'node:assert/strict';
import { recyclingService } from '../src/recyclingService.ts';

function setup(result = { id: 'recycling-1' }) {
  const calls = [];
  const service = recyclingService({ request: async (url, options) => {
    calls.push([url, options]);
    return { data: result };
  } });
  return { calls, service };
}

test('creates a recycling request with the caller idempotency key', async () => {
  const { calls, service } = setup();
  await service.create({ deviceId: 'device-1', providerOrganizationId: 'org-1', notes: 'Ready' }, 'key-1');
  assert.deepEqual(calls, [['/api/v1/recycling', {
    method: 'POST',
    json: { deviceId: 'device-1', providerOrganizationId: 'org-1', notes: 'Ready' },
    idempotencyKey: 'key-1',
  }]]);
});

test('reads detail and history by id', async () => {
  const { calls, service } = setup();
  await service.getById('a/b');
  await service.getHistory('a/b');
  assert.deepEqual(calls.map(([url]) => url), ['/api/v1/recycling/a%2Fb', '/api/v1/recycling/a%2Fb/history']);
});

test('uses expected versions for lifecycle actions', async () => {
  const { calls, service } = setup();
  const version = { expectedVersion: 2 };
  await service.accept('one', version);
  await service.reject('one', version);
  await service.receive('one', version);
  await service.process('one', version);
  await service.complete('one', version);
  await service.cancel('one', version);
  assert.deepEqual(calls.map(([url, options]) => [url, options.method, options.json]), [
    ['/api/v1/recycling/one/accept', 'POST', version],
    ['/api/v1/recycling/one/reject', 'POST', version],
    ['/api/v1/recycling/one/receive', 'POST', version],
    ['/api/v1/recycling/one/process', 'POST', version],
    ['/api/v1/recycling/one/complete', 'POST', version],
    ['/api/v1/recycling/one/cancel', 'POST', version],
  ]);
});

for (const status of [403, 409, 422, 503]) test(`propagates HTTP ${status}`, async () => {
  const failure = new Error(`HTTP ${status}`);
  const service = recyclingService({ request: async () => { throw failure; } });
  await assert.rejects(service.accept('one', { expectedVersion: 1 }), failure);
});
