import { useCallback, useMemo, useState } from 'react';
import * as React from 'react';
import { Navigate, useNavigate } from 'react-router-dom';
import { deviceService } from '@reboot/api-client';
import { useAuth } from '../../context/AuthContext';
import { useRecycling } from '../../context/useRecycling';
import { useOrganizations } from '../../context/useOrganizations';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Button } from '../../components/atoms/Button';
import { Spinner } from '../../components/atoms/Spinner';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';

export function RecyclingCreatePage() {
  const { user, request } = useAuth();
  const navigate = useNavigate();
  const recycling = useRecycling();
  const organizations = useOrganizations();
  const devices = useMemo(() => deviceService({ request }), [request]);
  const deviceQuery = useApiQuery(useCallback((signal: AbortSignal) => devices.list({ page: 0, status: 'ACTIVE', condition: '' }, signal), [devices]));
  const providerQuery = useApiQuery(useCallback((signal: AbortSignal) => organizations.list({ page: 0, pageSize: 50, type: 'RECYCLING_CENTER' }, signal), [organizations]));
  const [deviceId, setDeviceId] = useState('');
  const [providerOrganizationId, setProviderOrganizationId] = useState('');
  const [publicationId, setPublicationId] = useState('');
  const [notes, setNotes] = useState('');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>();

  if (!user) return <Navigate replace to="/login" />;
  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if (!deviceId || !providerOrganizationId || notes.trim().length < 3) {
      setError(new Error('Select a device and recycling center, and enter notes of at least 3 characters.'));
      return;
    }
    setPending(true); setError(undefined);
    try {
      await recycling.create({ deviceId, providerOrganizationId, notes: notes.trim(), ...(publicationId.trim() ? { publicationId: publicationId.trim() } : {}) }, crypto.randomUUID());
      navigate('/recycling');
    } catch (failure) { setError(failure); } finally { setPending(false); }
  }
  return <section className="container dashboard"><h1>Request recycling</h1>{(deviceQuery.pending || providerQuery.pending) && <Spinner />}{Boolean(deviceQuery.error || providerQuery.error) && <ErrorBanner error={deviceQuery.error || providerQuery.error} />}{Boolean(error) && <ErrorBanner error={error} />}<form className="card" onSubmit={submit}><label>Device<select required value={deviceId} onChange={event => setDeviceId(event.target.value)}><option value="">Select an active device</option>{deviceQuery.data?.items.map(device => <option key={device.id} value={device.id}>{device.deviceType} {device.brand || ''} {device.model || ''}</option>)}</select></label><label>Recycling center<select required value={providerOrganizationId} onChange={event => setProviderOrganizationId(event.target.value)}><option value="">Select a recycling center</option>{providerQuery.data?.items.filter(provider => provider.status === 'ACTIVE').map(provider => <option key={provider.id} value={provider.id}>{provider.name}</option>)}</select></label><label>Publication ID (optional)<input value={publicationId} onChange={event => setPublicationId(event.target.value)} /></label><label>Notes<textarea required minLength={3} maxLength={1000} value={notes} onChange={event => setNotes(event.target.value)} /></label><div className="badges"><Button type="submit" disabled={pending}>{pending ? 'Submitting…' : 'Submit request'}</Button><Button type="button" className="quiet-button" onClick={() => navigate('/recycling')}>Cancel</Button></div></form></section>;
}
