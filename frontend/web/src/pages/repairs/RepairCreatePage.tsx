import { useCallback, useMemo, useState } from 'react';
import type { FormEvent } from 'react';
import * as React from 'react';
import { Navigate, useNavigate } from 'react-router-dom';
import { deviceService } from '@reboot/api-client';
import { useAuth } from '../../context/AuthContext';
import { useRepairs } from '../../context/useRepairs';
import { useOrganizations } from '../../context/useOrganizations';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Button } from '../../components/atoms/Button';
import { Spinner } from '../../components/atoms/Spinner';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';

export function RepairCreatePage() {
  const { user, request } = useAuth(); const navigate = useNavigate(); const repairs = useRepairs(); const organizations = useOrganizations();
  const devices = useMemo(() => deviceService({ request }), [request]);
  const deviceQuery = useApiQuery(useCallback((signal: AbortSignal) => devices!.list({ page: 0, status: 'ACTIVE', condition: '' }, signal), [devices]));
  const shops = useApiQuery(useCallback((signal: AbortSignal) => organizations.list({ page: 0, pageSize: 50, type: 'REPAIR_SHOP' }, signal), [organizations]));
  const [deviceId, setDeviceId] = useState(''); const [providerOrganizationId, setProviderOrganizationId] = useState(''); const [problem, setProblem] = useState(''); const [pending, setPending] = useState(false); const [error, setError] = useState<unknown>();
  if (!user) return <Navigate replace to="/login" />;
  async function submit(event: React.FormEvent) { event.preventDefault(); if (!deviceId || !providerOrganizationId || problem.trim().length < 3) { setError(new Error('Select a device and repair shop, and describe the problem.')); return; } setPending(true); setError(undefined); try { const key = crypto.randomUUID(); const result = await repairs.create({ deviceId, providerOrganizationId, problem: problem.trim() }, key); navigate('/repairs'); void result; } catch (failure) { setError(failure); } finally { setPending(false); } }
  return <section className="container dashboard"><h1>Request repair</h1>{(deviceQuery.pending || shops.pending) && <Spinner />}{Boolean(deviceQuery.error || shops.error) && <ErrorBanner error={deviceQuery.error || shops.error} />}{Boolean(error) && <ErrorBanner error={error} />}<form className="card" onSubmit={submit}><label>Device<select required value={deviceId} onChange={e => setDeviceId(e.target.value)}><option value="">Select an active device</option>{deviceQuery.data?.items.map(device => <option key={device.id} value={device.id}>{device.deviceType} {device.brand || ''} {device.model || ''}</option>)}</select></label><label>Repair shop<select required value={providerOrganizationId} onChange={e => setProviderOrganizationId(e.target.value)}><option value="">Select a repair shop</option>{shops.data?.items.map(shop => <option key={shop.id} value={shop.id}>{shop.name}</option>)}</select></label><label>Problem description<textarea required minLength={3} maxLength={1000} value={problem} onChange={e => setProblem(e.target.value)} /></label><div className="badges"><Button type="submit" disabled={pending}>Submit request</Button><Button type="button" className="quiet-button" onClick={() => navigate('/repairs')}>Cancel</Button></div></form></section>;
}
