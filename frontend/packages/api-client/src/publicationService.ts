import type { Publication, PublicationCreateRequest, PublicationPage, PublicationPatchRequest,
  PublicationStatus, PublicationType } from '@reboot/shared-types';
import type { createApiClient } from './index.ts';

type Query = { page: number; pageSize?: number; type?: PublicationType };
type PublicQuery = Query & { category?: string; location?: string };
type MineQuery = Query & { status?: PublicationStatus };

function params(query: PublicQuery | MineQuery) {
  const result = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== '') result.set(key, String(value));
  }
  return '?' + result;
}

export function publicationService({ request }: Pick<ReturnType<typeof createApiClient>, 'request'>) {
  const base = '/api/v1/publications';
  const path = (id: string) => base + '/' + encodeURIComponent(id);

  async function data<T = Publication>(url: string, options: Parameters<typeof request>[1]) {
    const response = await request<T>(url, options);
    if (!response) throw new Error('Missing publication response');
    return response.data;
  }

  const transition = (action: string) => (id: string, signal?: AbortSignal) =>
    data(path(id) + '/' + action, { method: 'POST', signal });

  return {
    listPublic: (query: PublicQuery, signal?: AbortSignal) =>
      data<PublicationPage>(base + params(query), { authenticated: false, signal }),
    listMine: (query: MineQuery, signal?: AbortSignal) =>
      data<PublicationPage>(base + '/mine' + params(query), { signal }),
    get: (id: string, signal?: AbortSignal) => data(path(id), { signal }),
    getPublic: (id: string, signal?: AbortSignal) => data(path(id), { authenticated: false, signal }),
    create: (json: PublicationCreateRequest, signal?: AbortSignal) => data(base, { method: 'POST', json, signal }),
    update: (id: string, json: PublicationPatchRequest, signal?: AbortSignal) =>
      data(path(id), { method: 'PATCH', json, signal }),
    confirmAiDraft: transition('confirm-ai-draft'),
    publish: transition('publish'),
    close: transition('close'),
    cancel: transition('cancel'),
  };
}
