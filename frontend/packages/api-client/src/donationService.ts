import type { DonationCreateRequest, DonationDetail, DonationListQuery, DonationPage, DonationSummary, DonationVersionRequest } from '@reboot/shared-types';
import type { createApiClient } from './index.ts';

type ScopedQuery = { organizationId?: string };

export function donationService({ request }: Pick<ReturnType<typeof createApiClient>, 'request'>) {
  const base = '/api/v1/donations';
  const path = (id: string) => base + '/' + encodeURIComponent(id);
  async function data<T>(url: string, options: Parameters<typeof request>[1]) {
    const response = await request<T>(url, options);
    if (!response) throw new Error('Missing donation response');
    return response.data;
  }
  function query(values: Record<string, string | number | undefined>) {
    const params = new URLSearchParams();
    for (const [key, value] of Object.entries(values)) if (value !== undefined && value !== '') params.set(key, String(value));
    const result = params.toString();
    return result ? '?' + result : '';
  }
  const transition = (action: string) => (id: string, json: DonationVersionRequest, organizationId?: string, signal?: AbortSignal) => data<DonationSummary>(path(id) + '/' + action + query({ organizationId }), { method: 'POST', json, idempotencyKey: crypto.randomUUID(), ...(signal !== undefined ? { signal } : {}) });
  return {
    create: (json: DonationCreateRequest, idempotencyKey: string, organizationId?: string, signal?: AbortSignal) => data<DonationSummary>(base + query({ organizationId }), { method: 'POST', json, idempotencyKey, ...(signal !== undefined ? { signal } : {}) }),
    list: (values: DonationListQuery = {}, signal?: AbortSignal) => data<DonationPage<DonationSummary>>(base + query({ ...values }), { ...(signal !== undefined ? { signal } : {}) }),
    get: (id: string, values: ScopedQuery = {}, signal?: AbortSignal) => data<DonationDetail>(path(id) + query(values), { ...(signal !== undefined ? { signal } : {}) }),
    accept: transition('accept'),
    reject: transition('reject'),
    cancel: transition('cancel'),
    deliver: transition('deliver'),
    confirmReceipt: transition('confirm-receipt'),
  };
}
