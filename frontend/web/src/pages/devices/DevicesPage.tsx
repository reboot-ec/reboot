import { useCallback, useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import { Link, useParams } from 'react-router-dom';
import { deviceService } from '@reboot/api-client';
import type { Device, DeviceCondition } from '@reboot/api-client';
import { useAuth } from '../../context/AuthContext';
import { useOrganizations } from '../../context/useOrganizations';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Button } from '../../components/atoms/Button';
import { Badge } from '../../components/atoms/Badge';
import { Spinner } from '../../components/atoms/Spinner';
import { FormField } from '../../components/molecules/FormField';
import { SelectField } from '../../components/molecules/SelectField';
import { Pagination } from '../../components/molecules/Pagination';
import { DeviceError } from './DeviceError';
import { DeviceForm, conditions, conditionOptions } from './DeviceForm';
import type { Action } from './DeviceForm';
import './devices.css';

export function DevicesPage() {
  const { organizationId } = useParams();
  const { user } = useAuth();
  if (!user) return null;
  return organizationId
    ? <OrganizationScope key={organizationId + user.id} id={organizationId} userId={user.id}>
      {(name, canWrite) => <Inventory organizationId={organizationId} name={name} canWrite={canWrite} />}
    </OrganizationScope>
    : <Inventory key={user.id} canWrite />;
}

export function OrganizationScope({ id, userId, children }: {
  id: string; userId: string; children: (name: string, canWrite: boolean) => ReactNode;
}) {
  const organizations = useOrganizations();
  const scope = useApiQuery(useCallback(async (signal: AbortSignal) => {
    const [organization, members] = await Promise.all([organizations.get(id, signal), organizations.listMembers(id, signal)]);
    const role = members.find(member => member.userId === userId && member.status === 'ACTIVE')?.role;
    return { organization, role };
  }, [organizations, id, userId]));
  if (scope.pending) return <Spinner />;
  if (!scope.data) return <DeviceError error={scope.error} retry={scope.reload} />;
  const { organization, role } = scope.data;
  if (!role || organization.status !== 'ACTIVE') return <p role="alert">Active organization membership required.</p>;
  return <>
    <Link to={`/organizations/${id}`}>Back to {organization.name}</Link>
    {children(organization.name, role === 'OWNER' || role === 'ADMIN')}
  </>;
}

type Service = ReturnType<typeof deviceService>;

function Inventory({ organizationId, name, canWrite }: { organizationId?: string; name?: string; canWrite: boolean }) {
  const { request } = useAuth();
  const service = useMemo(() => deviceService({ request }), [request]);
  const [page, setPage] = useState(0);
  const [condition, setCondition] = useState<DeviceCondition | ''>('');
  const [status, setStatus] = useState<Device['status']>('ACTIVE');
  const [search, setSearch] = useState('');
  const [selected, setSelected] = useState<string>();
  const [creating, setCreating] = useState(false);
  const [notice, setNotice] = useState('');
  const list = useApiQuery(useCallback((signal: AbortSignal) =>
    service.list({ page, status, condition, organizationId }, signal),
  [service, page, status, condition, organizationId]));
  const items = list.data?.items.filter(item =>
    [item.deviceType, item.brand, item.model].join(' ').toLowerCase().includes(search.trim().toLowerCase()));

  function saved(device: Device, message: string) {
    setCreating(false);
    setSelected(device.id);
    setNotice(message);
    setSearch('');
    setCondition('');
    setStatus(device.status);
    setPage(0);
  }

  return <section className="devices">
    <header className="card-header">
      <h1>{name ? name + ' · Devices' : 'My devices'}</h1>
      {!selected && !creating && canWrite && <>
        <Link to={organizationId ? '/organizations/' + organizationId + '/publications/new' : '/publications/new'}>New draft</Link>
        <Button onClick={() => setCreating(true)}>Register device</Button>
      </>}
    </header>
    {!canWrite && <p>Read only. An owner or administrator can manage devices.</p>}
    {notice && <p role="status">{notice}</p>}
    {creating ? <DeviceForm service={service} organizationId={organizationId} action="create"
      cancel={() => setCreating(false)} saved={device => saved(device, 'Device registered.')} />
    : selected ? <DeviceDetails id={selected} service={service} canWrite={canWrite}
      back={() => { setSelected(undefined); setNotice(''); list.reload(); }}
      saved={saved} clearNotice={() => setNotice('')} />
    : <>
      <div className="card-grid">
        <SelectField label="Status" value={status} onChange={event => {
          setPage(0); setStatus(event.target.value as Device['status']);
        }}>
          <option value="ACTIVE">Active</option><option value="ARCHIVED">Archived</option>
        </SelectField>
        <SelectField label="Condition" value={condition} onChange={event => {
          setPage(0); setCondition(event.target.value as DeviceCondition | '');
        }}>
          <option value="">All conditions</option>{conditionOptions}
        </SelectField>
        <FormField label="Search this page" type="search" placeholder="Type, brand or model" value={search}
          onChange={event => setSearch(event.target.value)} />
      </div>
      {list.pending && <Spinner />}
      <DeviceError error={list.error} retry={list.reload} />
      {items && !items.length && <p className="card">{search || condition || page
        ? 'No matches on this page. Try changing your filters or page.'
        : status === 'ARCHIVED' ? 'No archived devices.' : 'No active devices yet.'}</p>}
      <div className="card-grid">{items?.map(item => <article className="card" key={item.id}>
        <h2>{item.deviceType}</h2>
        <p>{item.brand} {item.model}</p>
        <Badge>{conditions[item.condition]}</Badge>
        <Button className="quiet-button" onClick={() => setSelected(item.id)}>View details</Button>
      </article>)}</div>
      {list.data && <Pagination page={page} totalPages={list.data.totalPages} onPage={setPage} />}
    </>}
  </section>;
}

const changes = { CREATED: 'Registered', DETAILS_UPDATED: 'Details updated',
  CONDITION_CHANGED: 'Condition updated', STATUS_CHANGED: 'Status changed' };

function DeviceDetails({ service, id, canWrite, back, saved, clearNotice }: {
  service: Service; id: string; canWrite: boolean; back: () => void;
  saved: (device: Device, message: string) => void; clearNotice: () => void;
}) {
  const [action, setAction] = useState<Action>();
  const query = useApiQuery(useCallback((signal: AbortSignal) => service.get(id, signal), [service, id]));
  const device = query.data;
  function start(next: Action) {
    clearNotice();
    setAction(next);
  }
  return <>
    {!action && <div><Button className="quiet-button" onClick={back}>Back to devices</Button></div>}
    {query.pending && <Spinner />}
    <DeviceError error={query.error} retry={query.reload} />
    {device && <>
      <article className="card">
        <h2>{device.deviceType}</h2>
        <div className="badges">
          <Badge>{conditions[device.condition]}</Badge>
          <Badge tone={device.status === 'ACTIVE' ? 'positive' : 'muted'}>{device.status}</Badge>
        </div>
        <p>Brand: {device.brand || 'Unspecified'} · Model: {device.model || 'Unspecified'}</p>
        <p>{device.description || 'No description provided.'}</p>
        <small>Registered {new Date(device.createdAt).toLocaleString()} · Updated {new Date(device.updatedAt).toLocaleString()}</small>
        {canWrite && device.status === 'ACTIVE' && !action && <div className="badges">
          <Button onClick={() => start('edit')}>Edit details</Button>
          <Button onClick={() => start('condition')}>Update condition</Button>
          <Button className="quiet-button" onClick={() => start('archive')}>Archive</Button>
        </div>}
      </article>
      {action ? <DeviceForm service={service} device={device} action={action} cancel={() => setAction(undefined)}
        saved={value => {
          query.updateData(() => value);
          setAction(undefined);
          saved(value, action === 'archive' ? 'Device archived.' : 'Changes saved.');
        }} /> : <History service={service} id={id} />}
    </>}
  </>;
}

function History({ service, id }: { service: Service; id: string }) {
  const [page, setPage] = useState(0);
  const history = useApiQuery(useCallback((signal: AbortSignal) => service.history(id, page, signal), [service, id, page]));
  return <section className="card">
    <h2>History</h2>
    {history.pending && <Spinner />}
    <DeviceError error={history.error} retry={history.reload} />
    {history.data && <>
      {!history.data.items.length && <p>No changes recorded.</p>}
      {history.data.items.map(item => <p key={item.deviceVersion}>
        {changes[item.changeType]} · {new Date(item.occurredAt).toLocaleString()}
      </p>)}
      <Pagination page={page} totalPages={history.data.totalPages} onPage={setPage} />
    </>}
  </section>;
}
