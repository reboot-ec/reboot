export type RecyclingStatus =
  | 'REQUESTED'
  | 'ACCEPTED'
  | 'REJECTED'
  | 'RECEIVED'
  | 'PROCESSING'
  | 'COMPLETED'
  | 'CANCELLED';

export type RecyclingRequest = {
  id: string;
  deviceId: string;
  ownerId: string;
  providerOrganizationId: string;
  publicationId: string | null;
  version: number;
  notes: string | null;
  status: RecyclingStatus;
  pendingAction: string | null;
  createdAt: string;
  updatedAt: string;
};

export type RecyclingHistoryItem = {
  id: string;
  recyclingId: string;
  version: number;
  fromStatus: RecyclingStatus | null;
  toStatus: RecyclingStatus;
  actorSide: 'REQUESTER' | 'PROVIDER';
  occurredAt: string;
};

export type CreateRecyclingPayload = {
  deviceId: string;
  providerOrganizationId: string;
  notes?: string;
  publicationId?: string;
};

export type RecyclingTransitionPayload = { expectedVersion: number };
