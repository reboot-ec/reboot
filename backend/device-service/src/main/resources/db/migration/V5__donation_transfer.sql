ALTER TABLE devices ADD COLUMN ownership_revision bigint NOT NULL DEFAULT 1 CHECK (ownership_revision > 0);
ALTER TABLE device_history DROP CONSTRAINT device_history_change_type_allowed,
    ADD CONSTRAINT device_history_change_type_allowed CHECK (change_type IN
        ('CREATED','DETAILS_UPDATED','CONDITION_CHANGED','STATUS_CHANGED','OWNERSHIP_TRANSFERRED'));

ALTER TABLE device_reservations DROP CONSTRAINT device_reservations_state_check,
    ADD COLUMN recipient_organization_id uuid,
    ADD COLUMN ownership_revision bigint,
    ADD COLUMN consent_at timestamptz,
    ADD CONSTRAINT reservation_state CHECK (state IN ('ACTIVE','CANCELLED','RELEASED','COMPLETED')),
    ADD CONSTRAINT reservation_consent CHECK (
        (purpose='REPAIR' AND recipient_organization_id IS NULL AND ownership_revision IS NULL
         AND consent_at IS NULL AND state <> 'COMPLETED')
        OR (purpose='DONATION' AND recipient_organization_id IS NOT NULL AND ownership_revision IS NOT NULL
            AND ownership_revision > 0 AND (consent_at IS NULL) = (state='CANCELLED')));

CREATE TABLE device_transfers (
    transfer_id uuid PRIMARY KEY,
    reservation_id uuid NOT NULL UNIQUE REFERENCES device_reservations(reservation_id),
    actor_id uuid NOT NULL,
    old_revision bigint NOT NULL,
    new_revision bigint NOT NULL CHECK (new_revision = old_revision + 1),
    committed_at timestamptz NOT NULL DEFAULT statement_timestamp()
);
