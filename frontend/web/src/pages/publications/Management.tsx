import { useCallback, useState } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import type { Publication } from '@reboot/shared-types';
import { useAuth } from '../../context/AuthContext';
import { usePublications } from '../../context/usePublications';
import { useApiQuery } from '../../hooks/useApiQuery';
import { Button } from '../../components/atoms/Button';
import { Spinner } from '../../components/atoms/Spinner';
import { OrganizationScope } from '../devices/DevicesPage';
import { PublicationCard, QueryError } from './Catalog';
import { DraftForm } from './DraftForm';

const actions = {
  confirmAiDraft: ['Confirm reviewed draft', 'I have reviewed this AI-generated draft and approve its contents.'],
  publish: ['Publish', 'Make this publication visible to everyone?'],
  close: ['Retire', 'Remove this publication from the catalog? It cannot be reopened.'],
  cancel: ['Cancel publication', 'Cancel this publication permanently? This cannot be undone.'],
};
type Action = keyof typeof actions;

export function Management({ editing = false }: { editing?: boolean }) {
  const { user } = useAuth();
  const { organizationId, id } = useParams();
  if (!user) return null;
  const base = organizationId ? '/organizations/' + organizationId + '/publications' : '/publications/mine';
  const back = organizationId ? '/organizations/' + organizationId + '/devices' : base;
  const content = <section className="publications" key={[user.id, base, id, editing].join(':')}>
    <Link to={back}>{organizationId ? 'Organization devices' : 'My publications'}</Link>
    {organizationId && <p>Organization publications are separate from your personal list. Bookmark the management link after saving.</p>}
    {id ? <ManageItem id={id} base={base} editing={editing} organizationId={organizationId} />
      : <CreateDraft base={base} back={back} organizationId={organizationId} />}
  </section>;
  return organizationId ? <OrganizationScope id={organizationId} userId={user.id}>
    {(name, canWrite) => canWrite ? <><h1>{name}</h1>{content}</> : <p role="alert">Owner or administrator access required.</p>}
  </OrganizationScope> : content;
}

function CreateDraft({ base, back, organizationId }: { base: string; back: string; organizationId?: string }) {
  const navigate = useNavigate();
  return <>
    <h1>New draft</h1>
    <DraftForm organizationId={organizationId} cancel={() => navigate(back)}
      saved={item => navigate(base + '/' + item.id, { replace: true, state: { saved: true } })} />
  </>;
}

function ManageItem({ id, base, editing, organizationId }: {
  id: string; base: string; editing: boolean; organizationId?: string;
}) {
  const service = usePublications();
  const navigate = useNavigate();
  const { state } = useLocation();
  const result = useApiQuery(useCallback((signal: AbortSignal) => service.get(id, signal), [service, id]));
  const [action, setAction] = useState<Action>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [notice, setNotice] = useState(state?.saved ? 'Draft saved.' : '');
  const url = base + '/' + id;

  async function execute(next: Action) {
    if (busy) return;
    setBusy(true);
    setNotice('');
    setError(undefined);
    try {
      const updated = await service[next](id);
      result.updateData(() => updated);
      setNotice(next === 'confirmAiDraft' ? 'Draft confirmed.' : 'Publication updated.');
    } catch (failure) {
      setError(failure);
    } finally {
      setAction(undefined);
      setBusy(false);
    }
  }

  if (result.pending) return <Spinner />;
  if (!result.data) return <QueryError {...result} />;
  const item: Publication = result.data;
  const draft = item.status === 'DRAFT' || item.status === 'PENDING_CONFIRMATION';
  const needsReview = item.aiGenerated && !item.userConfirmed;
  const published = item.status === 'PUBLISHED';
  const trigger = (key: Action) => <Button onClick={() => setAction(key)}>{actions[key][0]}</Button>;

  return <>
    <h1>{editing && draft ? 'Edit draft' : 'Manage publication'}</h1>
    {notice && <p role="status">{notice}</p>}
    {organizationId && <Link to={url}>Management link</Link>}
    <PublicationCard item={item} />
    {item.deviceId && <p>Linked device · {item.deviceId}</p>}
    {error != null && <QueryError error={error} reload={() => {
      setError(undefined);
      result.reload();
    }} />}
    {editing && draft ? <DraftForm item={item} organizationId={organizationId}
      cancel={() => navigate(url, { replace: true })}
      saved={() => navigate(url, { replace: true, state: { saved: true } })} />
    : action ? <div className="card" role="group" aria-label={actions[action][0]}>
      <p>{actions[action][1]}</p>
      <div className="publication-actions">
        <Button disabled={busy} onClick={() => void execute(action)}>{busy ? 'Updating…' : 'Confirm'}</Button>
        <Button disabled={busy} className="quiet-button" onClick={() => setAction(undefined)}>Go back</Button>
      </div>
    </div> : <>
      {draft && !item.deviceId && <p>{item.status === 'DRAFT'
        ? 'Link an active device before publishing.'
        : 'This pending draft has no device. Start a new draft to link one.'}</p>}
      <div className="publication-actions">
        {draft && <Link className="secondary-action" to={url + '/edit'}>Edit draft</Link>}
        {draft && needsReview && trigger('confirmAiDraft')}
        {draft && !needsReview && item.deviceId && trigger('publish')}
        {published && trigger('close')}
        {(draft || published) && trigger('cancel')}
      </div>
    </>}
  </>;
}
