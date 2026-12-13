export type PublicationType = 'SALE' | 'DONATION' | 'RECYCLING';
export type PublicationStatus = 'DRAFT' | 'PENDING_CONFIRMATION' | 'PUBLISHED' | 'CLOSED' | 'CANCELLED';
export type PublicationCategory = string;
export type PublicationCondition = 'WORKING' | 'DAMAGED' | 'PARTIALLY_WORKING' | 'UNKNOWN';

export interface Publication {
  id: string;
  deviceId: string | null;
  publicationType: PublicationType;
  status: PublicationStatus;
  title: string | null;
  description: string | null;
  category: PublicationCategory | null;
  deviceCondition: PublicationCondition | null;
  location: string | null;
  price: number | null;
  currency: string;
  aiGenerated: boolean;
  userConfirmed: boolean;
  version: number;
  createdAt: string;
  updatedAt: string;
}

export type PublicationPatchRequest = Partial<{
  [K in 'title' | 'description' | 'category' | 'location' | 'price' | 'currency' | 'deviceId' | 'deviceCondition']: NonNullable<Publication[K]>
}>;

export interface PublicationCreateRequest extends PublicationPatchRequest {
  publicationType: PublicationType;
  organizationId?: string;
  aiGenerated?: boolean;
}

export interface PublicationPage {
  items: Publication[];
  page: number;
  pageSize: number;
  totalElements: number;
  totalPages: number;
}
