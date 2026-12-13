import type { createApiClient } from './index.ts';

export type DeviceCondition = 'WORKING' | 'DAMAGED' | 'PARTIALLY_WORKING' | 'UNKNOWN';
export interface Device {
  id: string;
  deviceType: string;
  brand: string | null;
  model: string | null;
  description: string | null;
  condition: DeviceCondition;
  status: 'ACTIVE' | 'ARCHIVED';
  version: number;
  createdAt: string;
  updatedAt: string;
}

export interface DeviceInput {
  deviceType: string;
  brand?: string;
  model?: string;
  description?: string;
  serialNumber?: string;
}

export interface DeviceChange {
  deviceVersion: number;
  changeType: 'CREATED' | 'DETAILS_UPDATED' | 'CONDITION_CHANGED' | 'STATUS_CHANGED';
  occurredAt: string;
}

interface Page<T> {
  items: T[];
  page: number;
  totalPages: number;
  totalElements: number;
}

export function deviceService({ request }: Pick<ReturnType<typeof createApiClient>, 'request'>) {
  const base = '/api/v1/devices';
  const path = (id: string) => base + '/' + encodeURIComponent(id);

  async function data<T>(url: string, options: Parameters<typeof request>[1]) {
    const response = await request<T>(url, options);
    if (!response) throw new Error('Missing device response');
    return response.data;
  }

  return {
    list(query: { page: number; organizationId?: string; status: Device['status']; condition: DeviceCondition | '' }, signal: AbortSignal) {
      const params = new URLSearchParams({ page: String(query.page), status: query.status });
      if (query.organizationId) params.set('organizationId', query.organizationId);
      if (query.condition) params.set('condition', query.condition);
      return data<Page<Device>>(base + '?' + params, { signal });
    },
    create(json: DeviceInput & { condition: DeviceCondition }, organizationId?: string) {
      const scope = organizationId ? '?organizationId=' + encodeURIComponent(organizationId) : '';
      return data<Device>(base + scope, { method: 'POST', json });
    },
    get: (id: string, signal: AbortSignal) => data<Device>(path(id), { signal }),
    history: (id: string, page: number, signal: AbortSignal) =>
      data<Page<DeviceChange>>(path(id) + '/history?page=' + page, { signal }),
    update: (id: string, json: Partial<DeviceInput>) => data<Device>(path(id), { method: 'PATCH', json }),
    condition: (id: string, condition: DeviceCondition) =>
      data<Device>(path(id) + '/condition', { method: 'PATCH', json: { condition } }),
    archive: (id: string) => data<Device>(path(id) + '/archive', { method: 'POST' }),
  };
}
