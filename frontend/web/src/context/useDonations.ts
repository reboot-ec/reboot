import { useMemo } from 'react';
import { donationService } from '@reboot/api-client';
import { useAuth } from './AuthContext';

export function useDonations() {
  const { request } = useAuth();
  return useMemo(() => donationService({ request }), [request]);
}
