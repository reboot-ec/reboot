CREATE TABLE device_observations (
    device_id uuid PRIMARY KEY,
    device_version bigint NOT NULL,
    archived boolean NOT NULL
);

ALTER TABLE publication_outbox ADD COLUMN dispatch_order bigint GENERATED ALWAYS AS IDENTITY;
CREATE INDEX publication_dispatch_order ON publication_outbox(publication_id, dispatch_order)
    WHERE published_at IS NULL;
