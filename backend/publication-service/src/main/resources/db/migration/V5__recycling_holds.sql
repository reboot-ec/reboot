CREATE TABLE recycling_holds (
    coordination_id uuid PRIMARY KEY,
    publication_id uuid NOT NULL REFERENCES publications(id),
    device_id uuid NOT NULL,
    operation_id uuid NOT NULL,
    owner_user_id uuid NOT NULL,
    ownership_revision bigint NOT NULL CHECK (ownership_revision > 0),
    reservation_id uuid NOT NULL,
    listing_version bigint NOT NULL CHECK (listing_version >= 0),
    consent_at timestamptz NOT NULL,
    state text NOT NULL CHECK (state IN ('HELD','RELEASED','CLOSED')),
    changed_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (publication_id, operation_id)
);
CREATE UNIQUE INDEX recycling_one_held ON recycling_holds(publication_id) WHERE state='HELD';
CREATE INDEX recycling_closed_revision ON recycling_holds(device_id, ownership_revision) WHERE state='CLOSED';
