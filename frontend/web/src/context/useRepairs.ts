import { useMemo } from 'react';
import { repairService } from '@reboot/api-client';
import { useAuth } from './AuthContext';
export function useRepairs() { const { request } = useAuth(); return useMemo(() => repairService({ request }), [request]); }
