CREATE TABLE device_recycling_consents (
    consent_id uuid PRIMARY KEY,
    device_id uuid NOT NULL REFERENCES devices(id),
    operation_id uuid NOT NULL,
    requester_id uuid NOT NULL,
    provider_organization_id uuid NOT NULL,
    ownership_revision bigint NOT NULL CHECK (ownership_revision > 0),
    reservation_id uuid NOT NULL,
    state text NOT NULL CHECK (state IN ('GRANTED', 'REVOKED')),
    recorded_at timestamptz NOT NULL DEFAULT statement_timestamp()
);

ALTER TABLE device_reservations
    ADD COLUMN provider_organization_id uuid,
    ADD COLUMN consent_id uuid,
    DROP CONSTRAINT reservation_consent,
    ADD CONSTRAINT reservation_consent CHECK (
        (purpose='REPAIR' AND recipient_organization_id IS NULL AND ownership_revision IS NULL
         AND consent_at IS NULL AND state <> 'COMPLETED'
         AND provider_organization_id IS NULL AND consent_id IS NULL)
        OR (purpose='DONATION' AND recipient_organization_id IS NOT NULL AND ownership_revision IS NOT NULL
            AND ownership_revision > 0 AND (consent_at IS NULL) = (state='CANCELLED')
            AND provider_organization_id IS NULL AND consent_id IS NULL)
        OR (purpose='RECYCLING' AND recipient_organization_id IS NULL AND consent_at IS NULL
            AND ownership_revision IS NOT NULL AND ownership_revision > 0 AND state <> 'COMPLETED'
            AND provider_organization_id IS NOT NULL AND consent_id IS NOT NULL));
