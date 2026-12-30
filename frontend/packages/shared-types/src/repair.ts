export type RepairStatus = 'REQUESTED' | 'QUOTED' | 'ACCEPTED' | 'IN_PROGRESS' | 'COMPLETED' | 'CLOSED' | 'CANCELLED' | 'REJECTED';
export type RepairSide = 'REQUESTER' | 'PROVIDER';
export interface RepairQuote { id: string; work: string; amount: string; currency: string; createdAt: string; }
export interface RepairSummary { id: string; deviceId: string; providerOrganizationId: string; status: RepairStatus; version: number; createdAt: string; updatedAt: string; }
export interface RepairDetail extends RepairSummary { problem: string; quote: RepairQuote | null; }
export interface RepairHistory { version: number; fromStatus: RepairStatus | null; toStatus: RepairStatus; actorSide: RepairSide; occurredAt: string; }
export interface RepairPage<T> { items: T[]; nextCursor: string | null; }
export interface RepairCreateRequest { deviceId: string; providerOrganizationId: string; problem: string; }
export interface RepairVersionRequest { version: number; }
export interface RepairDecisionRequest extends RepairVersionRequest { quoteId: string; }
export interface RepairOfferRequest extends RepairVersionRequest { work: string; amount: string; currency: string; }
