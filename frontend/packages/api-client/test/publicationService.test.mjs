import test from 'node:test';
import assert from 'node:assert/strict';
import { publicationService } from '../src/publicationService.ts';

function setup() {
  const calls = [];
  const client = publicationService({ request: async (path, options) => {
    calls.push([path, options]);
    return { data: { id: 'one' } };
  } });
  return { calls, client };
}

const { AbortController } = globalThis;
const base = '/api/v1/publications';

test('only public reads opt out of authentication and filters are encoded', async () => {
  const { client, calls } = setup();
  const { signal } = new AbortController();
  await client.listPublic({ page: 0, type: 'SALE', location: 'San José', category: 'A&B' }, signal);
  await client.getPublic('one', signal);
  await client.listMine({ page: 1, pageSize: 10, status: 'DRAFT', type: undefined }, signal);
  await client.get('one', signal);
  assert.deepEqual(calls, [
    [base + '?page=0&type=SALE&location=San+Jos%C3%A9&category=A%26B', { authenticated: false, signal }],
    [base + '/one', { authenticated: false, signal }],
    [base + '/mine?page=1&pageSize=10&status=DRAFT', { signal }],
    [base + '/one', { signal }],
  ]);
});

test('create, patch and transitions preserve payloads, path and cancellation signal', async () => {
  const { client, calls } = setup();
  const { signal } = new AbortController();
  const input = { publicationType: 'DONATION', organizationId: 'team' };
  const patch = { deviceId: 'laptop' };
  assert.deepEqual(await client.create(input, signal), { id: 'one' });
  await client.update('a/b', patch, signal);
  for (const action of ['confirmAiDraft', 'publish', 'close', 'cancel']) await client[action]('one', signal);
  assert.deepEqual(calls, [
    [base, { method: 'POST', json: input, signal }],
    [base + '/a%2Fb', { method: 'PATCH', json: patch, signal }],
    ...['confirm-ai-draft', 'publish', 'close', 'cancel'].map(action =>
      [base + '/one/' + action, { method: 'POST', signal }]),
  ]);
});

test('access and transition errors reach the caller', async () => {
  const failure = new Error('DEVICE_CHANGED');
  const client = publicationService({ request: async () => { throw failure; } });
  await assert.rejects(client.publish('one'), failure);
  await assert.rejects(client.listMine({ page: 0 }), failure);
});
