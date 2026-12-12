CREATE TABLE device_outbox (
    event_id uuid PRIMARY KEY,
    device_id uuid NOT NULL REFERENCES devices(id),
    topic varchar(100) NOT NULL,
    payload jsonb NOT NULL,
    occurred_at timestamptz NOT NULL,
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    published_at timestamptz,
    UNIQUE (device_id, topic)
);

CREATE INDEX device_outbox_pending_idx
    ON device_outbox (next_attempt_at, occurred_at, event_id)
    WHERE published_at IS NULL;
