import { useCallback, useState } from 'react';
import { Link } from 'react-router-dom';
import type { RecyclingStatus } from '@reboot/shared-types';
import { useAuth } from '../../context/AuthContext';
import { useRecycling } from '../../context/useRecycling';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Button } from '../../components/atoms/Button';
import { Spinner } from '../../components/atoms/Spinner';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';

const labels: Record<RecyclingStatus, string> = { REQUESTED: 'Requested', ACCEPTED: 'Accepted', REJECTED: 'Rejected', RECEIVED: 'Received', PROCESSING: 'Processing', COMPLETED: 'Completed', CANCELLED: 'Cancelled' };
const terminal: RecyclingStatus[] = ['REJECTED', 'COMPLETED', 'CANCELLED'];
type Action = 'accept' | 'reject' | 'receive' | 'process' | 'complete' | 'cancel';

export function RecyclingPage() { const [selected, setSelected] = useState<string>(); return <section className="container dashboard"><header className="card-header"><h1>Recycling</h1>{!selected && <Link to="/recycling/new">Request recycling</Link>}</header>{selected ? <RecyclingDetail id={selected} back={() => setSelected(undefined)} /> : <RecyclingList select={setSelected} />}</section>; }

function RecyclingList({ select }: { select: (id: string) => void }) {
  const [id, setId] = useState('');
  return <form className="card" onSubmit={event => { event.preventDefault(); if (id.trim()) select(id.trim()); }}><label>Recycling request ID<input required value={id} onChange={event => setId(event.target.value)} /></label><Button type="submit">Track request</Button><p>Use the ID returned when the request was created.</p></form>;
}

function RecyclingDetail({ id, back }: { id: string; back: () => void }) {
  const { user, organizationId } = useAuth();
  const service = useRecycling();
  const query = useApiQuery(useCallback((signal: AbortSignal) => service.getById(id, organizationId || undefined, signal), [service, id, organizationId]));
  const history = useApiQuery(useCallback((signal: AbortSignal) => service.getHistory(id, organizationId || undefined, signal), [service, id, organizationId]));
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>();
  const detail = query.data;
  async function act(action: Action) { if (!detail) return; setPending(true); setError(undefined); try { await service[action](id, { expectedVersion: detail.version }, organizationId || undefined); query.reload(); history.reload(); } catch (failure) { setError(failure); } finally { setPending(false); } }
  if (query.pending) return <Spinner />;
  if (!detail) return <>{Boolean(query.error) && <ErrorBanner error={query.error} />}<Button onClick={back}>Back</Button></>;
  const owner = detail.ownerId === user?.id;
  const provider = organizationId === detail.providerOrganizationId;
  const canProvider = provider && !terminal.includes(detail.status);
  const canCancel = owner && !['RECEIVED', 'PROCESSING', 'COMPLETED', 'CANCELLED', 'REJECTED'].includes(detail.status);
  return <><Button className="quiet-button" onClick={back}>Back to recycling</Button><article className="card"><h2>{labels[detail.status]}</h2>{detail.pendingAction && <p role="status">Action pending: {detail.pendingAction}</p>}<p>Device: {detail.deviceId}</p><p>Notes: {detail.notes || '—'}</p><p>Version {detail.version}</p>{Boolean(error) && <ErrorBanner error={error} />}<div className="badges">{canProvider && detail.status === 'REQUESTED' && <><Button disabled={pending} onClick={() => act('accept')}>Accept</Button><Button disabled={pending} onClick={() => act('reject')}>Reject</Button></>}{canProvider && detail.status === 'ACCEPTED' && <Button disabled={pending} onClick={() => act('receive')}>Receive</Button>}{canProvider && detail.status === 'RECEIVED' && <Button disabled={pending} onClick={() => act('process')}>Process</Button>}{canProvider && detail.status === 'PROCESSING' && <Button disabled={pending} onClick={() => act('complete')}>Complete</Button>}{canCancel && <Button className="quiet-button" disabled={pending} onClick={() => act('cancel')}>Cancel</Button>}</div></article><section className="card"><h3>History</h3>{history.pending && <Spinner />}{Boolean(history.error) && <ErrorBanner error={history.error} />}{history.data?.map(item => <p key={item.id}>v{item.version}: {item.fromStatus ? labels[item.fromStatus] : 'Created'} -&gt; {labels[item.toStatus]} ({item.actorSide})</p>)}</section></>;
}
