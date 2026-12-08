import { useCallback } from 'react';
import { useAuth } from '../../context/AuthContext';
import { useOrganizations } from '../../context/useOrganizations';
import { useApiQuery } from '../../hooks/useApiQuery';
import { roleLabels } from '../molecules/organizationOptions';

export function OrganizationOperationalMetrics({ organizationId }: { organizationId: string }) {
  const service = useOrganizations();
  const { user } = useAuth();
  const loadMembers = useCallback((signal: AbortSignal) => service.listMembers(organizationId, signal), [service, organizationId]);
  const { data, pending } = useApiQuery(loadMembers);
  const activeCount = data?.filter(member => member.status === 'ACTIVE').length;
  const role = data?.find(member => member.userId === user?.id && member.status === 'ACTIVE')?.role;

  return (
    <section className="organization-section organization-metrics" aria-labelledby="team-overview">
      <h2 id="team-overview">Team overview</h2>
      <dl className="card-grid">
        <div className="card">
          <dt>Active members</dt>
          <dd aria-live="polite">{pending ? 'Loading…' : activeCount ?? 'Unavailable'}</dd>
        </div>
        {role && <div className="card"><dt>Your role</dt><dd>{roleLabels[role]}</dd></div>}
      </dl>
    </section>
  );
}
