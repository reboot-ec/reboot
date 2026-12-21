import { useCallback, useState } from 'react';
import { Link, Navigate, useSearchParams } from 'react-router-dom';
import { Spinner } from '../components/atoms/Spinner';
import { ErrorBanner } from '../components/molecules/ErrorBanner';
import { Pagination } from '../components/molecules/Pagination';
import { OrganizationCard } from '../components/organisms/OrganizationCard';
import { useAuth } from '../context/AuthContext';
import { useOrganizations } from '../context/useOrganizations';
import { useApiQuery } from '../hooks/useApiQuery';

export function MyOrganizationsPage() {
  const { profileType } = useAuth();
  if (profileType !== 'ORG_REPRESENTATIVE') return <Navigate replace to="/dashboard" />;
  return <MembershipList />;
}

function MembershipList() {
  const { organizationId, organizationPending, organizationError, refreshOrganization } = useAuth();
  const [params, setParams] = useSearchParams();
  const value = Number(params.get('page'));
  const page = Number.isSafeInteger(value) && value >= 0 && value <= 2147483647 ? value : 0;
  const service = useOrganizations();
  const load = useCallback((signal: AbortSignal) => service.listMine(page, 20, signal), [page, service]);
  const memberships = useApiQuery(load);
  const invitations = useApiQuery(useCallback((signal: AbortSignal) => service.invitations(signal), [service]));
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);

  return <>
    <header className="directory-header directory-intro">
      <div><h1>My organizations</h1><p>Open an organization to see its profile and team.</p></div>
      {!organizationId && !organizationPending && !organizationError &&
        <Link className="secondary-action" to="/organizations/new">Register organization</Link>}
    </header>
    {invitations.data?.map(invitation => <button key={invitation.id} disabled={busy} onClick={async () => {
      setBusy(true);
      setError(undefined);
      try {
        await service.accept(invitation);
        invitations.reload();
        memberships.reload();
        refreshOrganization();
      } catch (failure) {
        setError(failure);
      } finally {
        setBusy(false);
      }
    }}>Accept {invitation.role} invitation for organization {invitation.organizationId}</button>)}
    {(error != null || invitations.error != null) && <>
      <ErrorBanner error={error ?? invitations.error} />
      <button onClick={() => { setError(undefined); invitations.reload(); }}>Retry</button>
    </>}
    {memberships.pending && <Spinner />}
    {memberships.error != null && <ErrorBanner error={memberships.error} />}
    {memberships.data && <>
      {memberships.data.items.length > 0
        ? <div className="card-grid">{memberships.data.items.map(item =>
          <OrganizationCard key={item.id} organization={item} />)}</div>
        : <p className="card directory-empty">No organizations are linked to your account yet.</p>}
      <Pagination page={memberships.data.page} totalPages={memberships.data.totalPages}
        onPage={next => setParams({ page: String(next) })} />
    </>}
  </>;
}
