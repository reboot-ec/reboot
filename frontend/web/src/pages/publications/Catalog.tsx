import { useCallback } from 'react';
import { Link, Route, useParams, useSearchParams } from 'react-router-dom';
import { publicationService } from '@reboot/api-client';
import type { Publication, PublicationStatus, PublicationType } from '@reboot/shared-types';
import { api } from '../../context/api';
import { usePublications } from '../../context/usePublications';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Badge } from '../../components/atoms/Badge';
import { Button } from '../../components/atoms/Button';
import { Spinner } from '../../components/atoms/Spinner';
import { ErrorBanner } from '../../components/molecules/ErrorBanner';
import { SelectField } from '../../components/molecules/SelectField';
import { FormField } from '../../components/molecules/FormField';
import { Pagination } from '../../components/molecules/Pagination';
import { conditions } from '../devices/DeviceForm';
import './publications.css';

const catalog = publicationService(api);
export const types: Record<PublicationType, string> = { SALE: 'Sale', DONATION: 'Donation', RECYCLING: 'Recycling' };
const statuses: Record<PublicationStatus, string> = {
  DRAFT: 'Draft', PENDING_CONFIRMATION: 'Pending confirmation', PUBLISHED: 'Published',
  CLOSED: 'Closed', CANCELLED: 'Cancelled',
};

export function options(values: Record<string, string>) {
  return Object.entries(values).map(([key, name]) => <option key={key} value={key}>{name}</option>);
}

export function PublicationCard({ item, to }: { item: Publication; to?: string }) {
  const title = item.title || 'Untitled publication';
  return <article className="card publication-card">
    <div className="card-header">
      <strong>{types[item.publicationType]}</strong>
      <Badge tone={item.status === 'PUBLISHED' ? 'positive' : 'neutral'}>{statuses[item.status]}</Badge>
    </div>
    <h2>{to ? <Link to={to}>{title}</Link> : title}</h2>
    <p>{[item.category, item.deviceCondition && conditions[item.deviceCondition], item.location].filter(Boolean).join(' · ')}</p>
    {item.price != null && <strong>{item.currency} {item.price.toFixed(2)}</strong>}
    {item.description && <p className={to ? 'excerpt' : 'description'}>{item.description}</p>}
    <small>Updated {new Date(item.updatedAt).toLocaleDateString()}</small>
  </article>;
}

export function QueryError({ error, reload }: { error: unknown; reload: () => void }) {
  return <div><ErrorBanner error={error} /><Button onClick={reload}>Retry</Button></div>;
}

export function MyPublications() {
  return <PublicationList mine={usePublications()} />;
}

function PublicationList({ mine }: { mine?: typeof catalog }) {
  const [params, setParams] = useSearchParams();
  const page = Math.max(0, Number.parseInt(params.get('page') || '0', 10) || 0);
  const type = params.get('type') as PublicationType | null;
  const status = params.get('status') as PublicationStatus | null;
  const category = params.get('category') || undefined;
  const location = params.get('location') || undefined;
  const list = useApiQuery(useCallback((signal: AbortSignal) => {
    const query = { page, type: type && Object.hasOwn(types, type) ? type : undefined };
    return mine
      ? mine.listMine({ ...query, status: status && Object.hasOwn(statuses, status) ? status : undefined }, signal)
      : catalog.listPublic({ ...query, category, location }, signal);
  }, [mine, page, type, status, category, location]));

  return <section className="publications">
    <header className="card-header">
      <h1>{mine ? 'My publications' : 'Explore publications'}</h1>
      <div className="publication-actions">
        <Link to={mine ? '/publications' : '/publications/mine'}>{mine ? 'Explore publications' : 'My publications'}</Link>
        {mine && <Link className="secondary-action" to="/publications/new">New draft</Link>}
      </div>
    </header>
    {mine && <p>Personal publications only. Start an organization draft from its device inventory.</p>}
    <form className="card publication-filters" key={params.toString()} onSubmit={event => {
      event.preventDefault();
      const filters = new URLSearchParams();
      new FormData(event.currentTarget).forEach((value, key) => {
        if (String(value).trim()) filters.set(key, String(value).trim());
      });
      setParams(filters);
    }}>
      <SelectField label="Type" name="type" defaultValue={type || ''}>
        <option value="">All types</option>{options(types)}
      </SelectField>
      {mine ? <SelectField label="Status" name="status" defaultValue={status || ''}>
        <option value="">All statuses</option>{options(statuses)}
      </SelectField> : <>
        <FormField label="Category" name="category" maxLength={64} defaultValue={category} />
        <FormField label="Location" name="location" maxLength={128} defaultValue={location} />
      </>}
      <div className="publication-actions"><Button type="submit">Apply filters</Button>
        <Button className="quiet-button" onClick={event => {
          event.currentTarget.form?.reset();
          setParams({});
        }}>Reset</Button></div>
    </form>
    {list.pending ? <Spinner /> : !list.data ? <QueryError {...list} /> : <>
      {!list.data.items.length && <p role="status">No publications found.</p>}
      <div className="card-grid">{list.data.items.map(item =>
        <PublicationCard key={item.id} item={item} to={(mine ? '/publications/mine/' : '/publications/') + item.id} />)}
      </div>
      <Pagination page={page} totalPages={list.data.totalPages} onPage={next => {
        const updated = new URLSearchParams(params);
        updated.set('page', String(next));
        setParams(updated);
      }} />
    </>}
  </section>;
}

function PublicDetail() {
  const { id = '' } = useParams();
  const result = useApiQuery(useCallback((signal: AbortSignal) => catalog.getPublic(id, signal), [id]));
  return <section className="publications">
    <Link to="/publications">Explore publications</Link>
    {result.pending ? <Spinner /> : result.data ? <PublicationCard item={result.data} /> : <QueryError {...result} />}
  </section>;
}

export const publicPublicationRoutes = <>
  <Route path="/publications" element={<PublicationList />} />
  <Route path="/publications/:id" element={<PublicDetail />} />
</>;
