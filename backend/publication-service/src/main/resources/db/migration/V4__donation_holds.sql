ALTER TABLE publications
    ADD COLUMN ownership_revision bigint CHECK (ownership_revision > 0),
    ADD COLUMN held_attempt uuid;

CREATE TABLE donation_holds (
    attempt_id uuid PRIMARY KEY,
    publication_id uuid NOT NULL REFERENCES publications(id),
    device_id uuid NOT NULL,
    donor_id uuid NOT NULL,
    ownership_revision bigint NOT NULL CHECK (ownership_revision > 0),
    listing_version bigint NOT NULL CHECK (listing_version >= 0),
    reservation_id uuid NOT NULL,
    state text NOT NULL CHECK (state IN ('HELD','RELEASED','CLOSED')),
    changed_at timestamptz NOT NULL DEFAULT statement_timestamp()
);
CREATE UNIQUE INDEX donation_one_held ON donation_holds(device_id) WHERE state='HELD';
CREATE INDEX donation_closed_revision ON donation_holds(device_id,ownership_revision) WHERE state='CLOSED';
CREATE INDEX donation_pending_age ON donation_holds(changed_at) WHERE state='HELD';
