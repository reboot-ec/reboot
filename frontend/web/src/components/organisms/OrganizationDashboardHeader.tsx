import { Link } from 'react-router-dom';
import type { Organization } from '@reboot/shared-types';
import { Badge } from '../atoms/Badge';
import { organizationTypeLabels, statusLabels } from '../molecules/organizationOptions';

export function OrganizationDashboardHeader({ organization }: { organization: Organization }) {
  return (
    <header className="organization-hero directory-header">
      <div className="organization-hub-heading">
        <h1>{organization.name}</h1>
        <div className="badges">
          <Badge>{organizationTypeLabels[organization.organizationType]}</Badge>
          <Badge tone="positive">{statusLabels[organization.status]}</Badge>
        </div>
      </div>
      <Link className="organization-primary-link" to={`/organizations/${organization.id}`}>Manage profile &amp; team</Link>
    </header>
  );
}
