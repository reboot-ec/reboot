import type { Organization } from '@reboot/shared-types';
import { Badge } from '../atoms/Badge';
import { organizationTypeLabels, statusLabels } from '../molecules/organizationOptions';

export function OrganizationProfile({ organization }: { organization: Organization }) {
  const { name, organizationType, status, description, contactEmail, contactPhone, address } = organization;
  const email = contactEmail?.trim();
  const phone = contactPhone?.trim().replace(/[^+\d]/g, '');
  const contactUrl = email ? `mailto:${encodeURIComponent(email).replace(/%40/g, '@')}`
    : phone ? `tel:${phone}` : undefined;

  return (
    <section className="organization-public-profile">
      <header className="organization-hero">
        <div className="organization-hub-heading">
          <h1>{name}</h1>
          <div className="badges">
            <Badge>{organizationTypeLabels[organizationType]}</Badge>
            <Badge tone={status === 'ACTIVE' ? 'positive' : 'muted'}>{statusLabels[status]}</Badge>
          </div>
        </div>
        {contactUrl && <a className="organization-primary-link" href={contactUrl}>Contact organization</a>}
      </header>
      {description && <section className="card"><h2>About</h2><p>{description}</p></section>}
      <section className="card">
        <h2>Contact details</h2>
        {(email || contactPhone || address) ? (
        <dl className="organization-info">
          {email && <div><dt>Email</dt><dd>{email}</dd></div>}
          {contactPhone && <div><dt>Phone</dt><dd>{contactPhone}</dd></div>}
          {address && <div><dt>Address</dt><dd>{address}</dd></div>}
        </dl>
        ) : <p>No contact information is listed.</p>}
      </section>
    </section>
  );
}
