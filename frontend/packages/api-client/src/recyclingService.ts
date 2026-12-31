import type { CreateRecyclingPayload, RecyclingHistoryItem, RecyclingRequest, RecyclingTransitionPayload } from '@reboot/shared-types';
import type { createApiClient } from './index.ts';

export function recyclingService({ request }: Pick<ReturnType<typeof createApiClient>, 'request'>) {
  const base = '/api/v1/recycling';
  const path = (id: string) => base + '/' + encodeURIComponent(id);
  async function data<T>(url: string, options: Parameters<typeof request>[1]) {
    const response = await request<T>(url, options);
    if (!response) throw new Error('Missing recycling response');
    return response.data;
  }
  function query(organizationId?: string) {
    return organizationId ? '?organizationId=' + encodeURIComponent(organizationId) : '';
  }
  const transition = (action: string) => (id: string, json: RecyclingTransitionPayload, organizationId?: string, signal?: AbortSignal) =>
    data<RecyclingRequest>(path(id) + '/' + action + query(organizationId), {
      method: 'POST',
      json,
      idempotencyKey: crypto.randomUUID(),
      ...(signal !== undefined ? { signal } : {}),
    });
  return {
    create: (json: CreateRecyclingPayload, idempotencyKey: string, signal?: AbortSignal) =>
      data<RecyclingRequest>(base, { method: 'POST', json, idempotencyKey, ...(signal !== undefined ? { signal } : {}) }),
    getById: (id: string, organizationId?: string, signal?: AbortSignal) =>
      data<RecyclingRequest>(path(id) + query(organizationId), { ...(signal !== undefined ? { signal } : {}) }),
    getHistory: (id: string, organizationId?: string, signal?: AbortSignal) =>
      data<RecyclingHistoryItem[]>(path(id) + '/history' + query(organizationId), { ...(signal !== undefined ? { signal } : {}) }),
    accept: transition('accept'),
    reject: transition('reject'),
    receive: transition('receive'),
    process: transition('process'),
    complete: transition('complete'),
    cancel: transition('cancel'),
  };
}
