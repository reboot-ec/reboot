import { Link } from 'react-router-dom';
import type { Organization } from '@reboot/shared-types';
import { Badge } from '../atoms/Badge';
import { organizationTypeLabels, statusLabels } from '../molecules/organizationOptions';
import { CardHeader } from '../molecules/CardHeader';

export function OrganizationCard({ organization }: { organization: Organization }) {
  return (
    <article className="card organization-card">
      <CardHeader title={organization.name}>
        <div className="badges">
          <Badge>{organizationTypeLabels[organization.organizationType]}</Badge>
          <Badge tone={organization.status === 'ACTIVE' ? 'positive' : 'muted'}>{statusLabels[organization.status]}</Badge>
        </div>
      </CardHeader>
      {organization.description && <p>{organization.description}</p>}
      <Link className="organization-card-link" to={`/organizations/${organization.id}`} aria-label={`View ${organization.name}`}>View profile <span aria-hidden="true">→</span></Link>
    </article>
  );
}
