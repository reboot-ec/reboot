export type DonationStatus = 'REQUESTED' | 'ACCEPTED' | 'REJECTED' | 'CANCELLED' | 'DELIVERED' | 'COMPLETED';

export interface DonationSummary {
  id: string;
  status: DonationStatus;
  version: number;
  pendingAction: string | null;
}

export interface DonationDetail extends DonationSummary {
  deviceId: string;
  publicationId: string;
  donorId: string;
  recipientOrganizationId: string;
  requesterId: string;
  purpose: string;
  createdAt: string;
  updatedAt: string;
}

export interface DonationPage<T> { items: T[]; nextCursor: string | null; }
export interface DonationCreateRequest { publicationId: string; purpose: string; }
export interface DonationVersionRequest { expectedVersion: number; }
export interface DonationListQuery {
  organizationId?: string;
  status?: DonationStatus;
  limit?: number;
  cursor?: string;
}
