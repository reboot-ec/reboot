import { useCallback } from 'react';
import { Link, Navigate } from 'react-router-dom';
import { Spinner } from '../components/atoms/Spinner';
import { ErrorBanner } from '../components/molecules/ErrorBanner';
import { OrganizationDashboardHeader } from '../components/organisms/OrganizationDashboardHeader';
import { OrganizationOperationalMetrics } from '../components/organisms/OrganizationOperationalMetrics';
import { useAuth } from '../context/AuthContext';
import { useOrganizations } from '../context/useOrganizations';
import { useApiQuery } from '../hooks/useApiQuery';

function OrganizationDashboard({ id }: { id: string }) {
  const service = useOrganizations();
  const load = useCallback((signal: AbortSignal) => service.get(id, signal), [service, id]);
  const { data, error, pending } = useApiQuery(load);

  if (pending) return <Spinner />;
  if (!data) return <ErrorBanner error={error} />;
  if (data.status !== 'ACTIVE') return <Navigate replace to={`/organizations/${data.id}`} />;

  return (
    <>
      <OrganizationDashboardHeader organization={data} />
      <OrganizationOperationalMetrics organizationId={data.id} />
      <section className="organization-section" aria-label="Organization navigation">
        <h2>Workspace</h2>
        <div className="card-grid">
          <Link className="card organization-shortcut" to={`/organizations/${id}/devices`}>
            <strong>Organization devices</strong><span>Review equipment and its history.</span>
          </Link>
          <Link className="card organization-shortcut" to="/organizations/mine">
            <strong>My organizations</strong><span>Open organizations linked to your account.</span>
          </Link>
          <Link className="card organization-shortcut" to="/organizations">
            <strong>Organization directory</strong><span>Find repair shops, recyclers and other organizations.</span>
          </Link>
        </div>
      </section>
    </>
  );
}

export function OrganizationDashboardPage() {
  const { profileType, organizationId, organizationPending, organizationError } = useAuth();

  if (profileType !== 'ORG_REPRESENTATIVE') return <Navigate replace to="/dashboard" />;
  if (organizationPending) return <Spinner />;
  if (organizationError) return <ErrorBanner error={organizationError} />;
  if (!organizationId) return <Navigate replace to="/organizations/new" />;

  return <OrganizationDashboard key={organizationId} id={organizationId} />;
}
