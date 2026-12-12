CREATE TABLE publications (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    device_id uuid,
    owner_user_id uuid NOT NULL,
    owner_organization_id uuid,
    publication_type varchar(32) NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'DRAFT',
    title varchar(150),
    description text,
    category varchar(64),
    device_condition varchar(32),
    location varchar(128),
    price numeric(12, 2),
    currency varchar(3) DEFAULT 'USD',
    ai_generated boolean NOT NULL DEFAULT false,
    user_confirmed boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT publications_type_allowed
        CHECK (publication_type IN ('SALE', 'DONATION', 'RECYCLING')),
    CONSTRAINT publications_status_allowed
        CHECK (status IN ('DRAFT', 'PENDING_CONFIRMATION', 'PUBLISHED', 'CLOSED', 'CANCELLED')),
    CONSTRAINT publications_price_nonnegative
        CHECK (price IS NULL OR price >= 0)
);

CREATE UNIQUE INDEX idx_unique_active_publication_per_device
    ON publications (device_id)
    WHERE device_id IS NOT NULL AND status IN ('DRAFT', 'PENDING_CONFIRMATION', 'PUBLISHED');

CREATE INDEX idx_publications_status ON publications (status);
CREATE INDEX idx_publications_owner_user ON publications (owner_user_id);
CREATE INDEX idx_publications_owner_org ON publications (owner_organization_id);

CREATE TABLE publication_media (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    publication_id uuid NOT NULL,
    object_key varchar(512) NOT NULL,
    media_type varchar(32) NOT NULL DEFAULT 'IMAGE',
    display_order integer NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT publication_media_publication_fk
        FOREIGN KEY (publication_id) REFERENCES publications (id) ON DELETE CASCADE,
    CONSTRAINT publication_media_display_order_nonnegative
        CHECK (display_order >= 0)
);

CREATE INDEX idx_publication_media_publication
    ON publication_media (publication_id, display_order);

CREATE TABLE publication_outbox (
    event_id uuid PRIMARY KEY,
    publication_id uuid NOT NULL,
    topic varchar(128) NOT NULL,
    payload jsonb NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at timestamptz,
    attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT publication_outbox_attempts_nonnegative CHECK (attempts >= 0)
);

CREATE INDEX idx_publication_outbox_pending
    ON publication_outbox (next_attempt_at)
    WHERE published_at IS NULL;

CREATE TABLE consumed_events (
    event_id uuid PRIMARY KEY,
    event_type varchar(128) NOT NULL,
    processed_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
