import { useMemo } from 'react';
import { recyclingService } from '@reboot/api-client';
import { useAuth } from './AuthContext';

export function useRecycling() {
  const { request } = useAuth();
  return useMemo(() => recyclingService({ request }), [request]);
}
