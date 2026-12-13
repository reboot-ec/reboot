import { useMemo } from 'react';
import { publicationService } from '@reboot/api-client';
import { useAuth } from './AuthContext';

export function usePublications() {
  const { request } = useAuth();
  return useMemo(() => publicationService({ request }), [request]);
}
