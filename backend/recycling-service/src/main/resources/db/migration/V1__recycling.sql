CREATE TABLE recycling_requests (
    id UUID PRIMARY KEY,
    device_id UUID NOT NULL,
    owner_id UUID NOT NULL,
    provider_organization_id UUID NOT NULL,
    ownership_revision BIGINT NOT NULL CHECK (ownership_revision >= 0),
    consent_id UUID NOT NULL UNIQUE,
    reservation_id UUID NOT NULL UNIQUE,
    coordination_id UUID NOT NULL UNIQUE,
    completion_id UUID NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL CHECK (status IN (
        'REQUESTED', 'ACCEPTED', 'REJECTED', 'RECEIVED', 'PROCESSING', 'COMPLETED', 'CANCELLED'
    )),
    version BIGINT NOT NULL CHECK (version >= 0),
    notes TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uq_recycling_requests_active_device
    ON recycling_requests (device_id)
    WHERE status IN ('REQUESTED', 'ACCEPTED', 'RECEIVED', 'PROCESSING');
CREATE INDEX ix_recycling_requests_owner_created
    ON recycling_requests (owner_id, created_at DESC, id DESC);
CREATE INDEX ix_recycling_requests_provider_created
    ON recycling_requests (provider_organization_id, created_at DESC, id DESC);

CREATE TABLE recycling_history (
    id UUID PRIMARY KEY,
    recycling_id UUID NOT NULL REFERENCES recycling_requests (id),
    version BIGINT NOT NULL CHECK (version >= 0),
    from_status VARCHAR(32) CHECK (from_status IS NULL OR from_status IN (
        'REQUESTED', 'ACCEPTED', 'REJECTED', 'RECEIVED', 'PROCESSING', 'COMPLETED', 'CANCELLED'
    )),
    to_status VARCHAR(32) NOT NULL CHECK (to_status IN (
        'REQUESTED', 'ACCEPTED', 'REJECTED', 'RECEIVED', 'PROCESSING', 'COMPLETED', 'CANCELLED'
    )),
    actor_side VARCHAR(16) NOT NULL CHECK (actor_side IN ('REQUESTER', 'PROVIDER')),
    occurred_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_recycling_history_version UNIQUE (recycling_id, version)
);
CREATE INDEX ix_recycling_history_recycling_version
    ON recycling_history (recycling_id, version);

CREATE TABLE recycling_commands (
    id UUID PRIMARY KEY,
    actor_id UUID NOT NULL,
    actor_scope VARCHAR(64) NOT NULL CHECK (actor_scope = 'PERSONAL' OR actor_scope ~ '^[0-9a-fA-F-]{36}$'),
    idempotency_key UUID NOT NULL,
    command_type VARCHAR(32) NOT NULL CHECK (command_type IN (
        'CREATE', 'ACCEPT', 'REJECT', 'RECEIVE', 'PROCESS', 'COMPLETE', 'CANCEL'
    )),
    request_fingerprint CHAR(64) NOT NULL CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    recycling_id UUID REFERENCES recycling_requests (id),
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    response_status INT CHECK (response_status BETWEEN 100 AND 599),
    response_payload JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_recycling_commands_actor_key UNIQUE (actor_id, actor_scope, idempotency_key)
);
CREATE INDEX ix_recycling_commands_pending ON recycling_commands (created_at) WHERE status = 'PENDING';

CREATE TABLE recycling_operations (
    id UUID PRIMARY KEY,
    command_id UUID NOT NULL UNIQUE REFERENCES recycling_commands (id),
    recycling_id UUID REFERENCES recycling_requests (id),
    device_id UUID NOT NULL,
    owner_id UUID NOT NULL,
    provider_organization_id UUID NOT NULL,
    ownership_revision BIGINT NOT NULL CHECK (ownership_revision >= 0),
    consent_id UUID NOT NULL,
    reservation_id UUID NOT NULL,
    publication_coordination_id UUID NOT NULL,
    completion_id UUID NOT NULL,
    operation_type VARCHAR(16) NOT NULL CHECK (operation_type IN ('CREATE', 'ACCEPT', 'CANCEL', 'COMPLETE')),
    phase VARCHAR(40) NOT NULL CHECK (phase IN (
        'CONSENT_PENDING', 'RESERVING', 'HOLDING', 'RELEASING_DEVICE', 'RELEASING_PUBLICATION',
        'REVOKING_CONSENT', 'CLOSING_PUBLICATION', 'COMPLETING_DEVICE', 'DONE', 'ABORTED'
    )),
    confirmed_evidence JSONB NOT NULL DEFAULT '{}'::jsonb,
    attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ,
    exhausted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX uq_recycling_operations_active_device
    ON recycling_operations (device_id)
    WHERE phase NOT IN ('DONE', 'ABORTED');
CREATE INDEX ix_recycling_operations_due
    ON recycling_operations (next_attempt_at, created_at)
    WHERE phase NOT IN ('DONE', 'ABORTED') AND exhausted_at IS NULL;

CREATE TABLE recycling_outbox (
    id UUID PRIMARY KEY,
    aggregate_id UUID NOT NULL REFERENCES recycling_requests (id),
    aggregate_version BIGINT NOT NULL CHECK (aggregate_version >= 0),
    event_type VARCHAR(128) NOT NULL CHECK (event_type = 'recycling.status-changed.v1'),
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    attempts INT NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ,
    exhausted_at TIMESTAMPTZ,
    CONSTRAINT uq_recycling_outbox_version UNIQUE (aggregate_id, aggregate_version)
);
CREATE INDEX ix_recycling_outbox_due
    ON recycling_outbox (next_attempt_at, created_at)
    WHERE processed_at IS NULL AND exhausted_at IS NULL;
CREATE INDEX ix_recycling_outbox_aggregate_order
    ON recycling_outbox (aggregate_id, aggregate_version)
    WHERE processed_at IS NULL;
