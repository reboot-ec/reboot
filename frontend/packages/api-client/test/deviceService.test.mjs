import test from 'node:test';
import assert from 'node:assert/strict';
import { deviceService } from '../src/deviceService.ts';

test('personal and organization inventories keep ownership out of the body', async () => {
  const calls = [];
  const service = deviceService({ request: async (url, options) => {
    calls.push([url, options]);
    return { data: { id: 'device' } };
  } });
  const input = { deviceType: 'Laptop', condition: 'UNKNOWN' };
  assert.deepEqual(await service.create(input), { id: 'device' });
  await service.create(input, 'team');
  await service.list({ page: 1, status: 'ARCHIVED', condition: 'DAMAGED', organizationId: 'team' });
  assert.deepEqual(calls, [
    ['/api/v1/devices', { method: 'POST', json: input }],
    ['/api/v1/devices?organizationId=team', { method: 'POST', json: input }],
    ['/api/v1/devices?page=1&status=ARCHIVED&organizationId=team&condition=DAMAGED', { signal: undefined }],
  ]);
});

test('details, history and mutations use distinct operations and propagate access errors', async () => {
  const calls = [];
  const denied = new Error('Forbidden');
  const service = deviceService({ request: async (url, options) => {
    calls.push([url, options]);
    if (url.endsWith('/archive')) throw denied;
    return { data: {} };
  } });
  await service.get('a');
  await service.history('a', 2);
  await service.update('a', { model: 'X' });
  await service.condition('a', 'WORKING');
  await assert.rejects(service.archive('a'), denied);
  assert.deepEqual(calls, [
    ['/api/v1/devices/a', { signal: undefined }],
    ['/api/v1/devices/a/history?page=2', { signal: undefined }],
    ['/api/v1/devices/a', { method: 'PATCH', json: { model: 'X' } }],
    ['/api/v1/devices/a/condition', { method: 'PATCH', json: { condition: 'WORKING' } }],
    ['/api/v1/devices/a/archive', { method: 'POST' }],
  ]);
});
