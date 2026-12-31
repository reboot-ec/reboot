ALTER TABLE devices DROP CONSTRAINT devices_status_allowed,
    ADD CONSTRAINT devices_status_allowed CHECK (status IN ('ACTIVE', 'ARCHIVED', 'RECYCLED'));

ALTER TABLE device_reservations DROP CONSTRAINT reservation_consent,
    ADD CONSTRAINT reservation_consent CHECK (
        (purpose='REPAIR' AND recipient_organization_id IS NULL AND ownership_revision IS NULL
         AND consent_at IS NULL AND state <> 'COMPLETED')
        OR (purpose='DONATION' AND recipient_organization_id IS NOT NULL AND ownership_revision IS NOT NULL
            AND ownership_revision > 0 AND (consent_at IS NULL) = (state='CANCELLED'))
        OR (purpose='RECYCLING' AND recipient_organization_id IS NULL AND ownership_revision IS NOT NULL
            AND ownership_revision > 0 AND (consent_at IS NOT NULL) = (state IN ('ACTIVE','COMPLETED')))
    );

ALTER TABLE device_history DROP CONSTRAINT device_history_change_type_allowed,
    ADD CONSTRAINT device_history_change_type_allowed CHECK (change_type IN
        ('CREATED','DETAILS_UPDATED','CONDITION_CHANGED','STATUS_CHANGED','OWNERSHIP_TRANSFERRED','RECYCLED'));

CREATE TABLE device_recycling_completions (
    completion_id uuid PRIMARY KEY,
    device_id uuid NOT NULL REFERENCES devices(id),
    reservation_id uuid NOT NULL UNIQUE REFERENCES device_reservations(reservation_id),
    operation_id uuid NOT NULL,
    owner_user_id uuid NOT NULL,
    ownership_revision bigint NOT NULL CHECK (ownership_revision > 0),
    coordination_id uuid NOT NULL,
    consent_at timestamptz NOT NULL,
    committed_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (device_id, operation_id)
);
