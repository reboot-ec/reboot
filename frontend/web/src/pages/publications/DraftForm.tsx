import { useCallback, useMemo, useState } from 'react';
import type { FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { deviceService } from '@reboot/api-client';
import type { Publication, PublicationPatchRequest, PublicationType } from '@reboot/shared-types';
import { useAuth } from '../../context/AuthContext';
import { usePublications } from '../../context/usePublications';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Button } from '../../components/atoms/Button';
import { Spinner } from '../../components/atoms/Spinner';
import { FormField } from '../../components/molecules/FormField';
import { SelectField } from '../../components/molecules/SelectField';
import { Pagination } from '../../components/molecules/Pagination';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';
import { conditions } from '../devices/DeviceForm';
import { options, QueryError, types } from './Catalog';

function DevicePicker({ organizationId }: { organizationId?: string }) {
  const { request } = useAuth();
  const service = useMemo(() => deviceService({ request }), [request]);
  const [page, setPage] = useState(0);
  const list = useApiQuery(useCallback((signal: AbortSignal) =>
    service.list({ page, organizationId, condition: '', status: 'ACTIVE' }, signal),
  [service, page, organizationId]));
  if (list.pending) return <Spinner />;
  if (!list.data) return <QueryError {...list} />;
  const active = list.data.items.filter(device => device.status === 'ACTIVE');
  return <div className="publication-picker">
    <SelectField label="Active device" name="deviceId">
      <option value="">Select later</option>
      {active.map(device => <option key={device.id} value={device.id}>
        {[device.deviceType, device.brand, device.model].filter(Boolean).join(' ')} · {conditions[device.condition]} · {device.id.slice(0, 8)}
      </option>)}
    </SelectField>
    <Pagination page={page} totalPages={list.data.totalPages} onPage={setPage} />
    {!active.length && <Link to={organizationId ? '/organizations/' + organizationId + '/devices' : '/devices'}>
      Register an active device
    </Link>}
    <small>You need an active device to publish. Once linked, it cannot be replaced.</small>
  </div>;
}

export function DraftForm({ item, organizationId, saved, cancel }: {
  item?: Publication; organizationId?: string; saved: (item: Publication) => void; cancel: () => void;
}) {
  const service = usePublications();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [message, setMessage] = useState('');
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    const form = new FormData(event.currentTarget);
    const field = (key: string) => String(form.get(key) ?? '').trim();
    const patch: PublicationPatchRequest = {};
    for (const key of ['title', 'description', 'category', 'location'] as const) {
      if (field(key) !== (item?.[key] ?? '')) patch[key] = field(key);
    }
    if (field('deviceId')) patch.deviceId = field('deviceId');
    if (field('price') && Number(field('price')) !== item?.price) patch.price = Number(field('price'));
    if (field('currency') !== (item?.currency ?? 'USD')) patch.currency = field('currency');
    setError(undefined);
    if (item && !Object.keys(patch).length) {
      setMessage('Change at least one field before saving.');
      return;
    }
    setMessage('');
    setBusy(true);
    try {
      saved(item ? await service.update(item.id, patch) : await service.create({
        ...patch, publicationType: field('publicationType') as PublicationType, organizationId,
      }));
    } catch (failure) {
      setError(failure);
    } finally {
      setBusy(false);
    }
  }

  return <form className="card" onSubmit={submit}>
    <fieldset disabled={busy}>
      {!item && <SelectField name="publicationType" label="Type" required defaultValue="">
        <option disabled value="">Choose a type</option>{options(types)}
      </SelectField>}
      <FormField label="Title" name="title" defaultValue={item?.title ?? ''} maxLength={150} />
      <label className="field">Description
        <textarea rows={5} name="description" maxLength={10000} defaultValue={item?.description ?? ''} />
      </label>
      <div className="card-grid">
        <FormField name="category" label="Category" maxLength={64} defaultValue={item?.category ?? ''} />
        <FormField name="location" label="Location" maxLength={128} defaultValue={item?.location ?? ''} />
        <FormField name="price" label="Price" type="number" min="0" step="0.01" max="9999999999.99"
          required={item?.price != null} defaultValue={item?.price ?? ''} />
        <FormField name="currency" label="Currency (3 uppercase letters)" required pattern="[A-Z]{3}"
          maxLength={3} defaultValue={item?.currency ?? 'USD'} />
      </div>
      {!item?.deviceId && (!item || item.status === 'DRAFT') && <DevicePicker organizationId={organizationId} />}
      {message && <p role="alert">{message}</p>}
      <ErrorBanner error={error} />
      <div className="publication-actions">
        <Button type="submit">{busy ? 'Saving…' : item ? 'Save changes' : 'Save draft'}</Button>
        <Button className="quiet-button" onClick={cancel}>Discard changes</Button>
      </div>
    </fieldset>
  </form>;
}
