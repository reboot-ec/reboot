ALTER TABLE recycling_requests
    ADD COLUMN publication_id UUID NULL,
    ADD COLUMN listing_version BIGINT NULL,
    ADD COLUMN consent_at TIMESTAMPTZ NULL;

CREATE INDEX ix_recycling_requests_publication
    ON recycling_requests (publication_id)
    WHERE publication_id IS NOT NULL;
