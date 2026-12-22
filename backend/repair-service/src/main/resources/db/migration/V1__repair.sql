CREATE DOMAIN repair_status AS varchar(16) CHECK (VALUE IN (
    'REQUESTED','QUOTED','ACCEPTED','IN_PROGRESS','COMPLETED','CLOSED','CANCELLED','REJECTED'
));

CREATE TABLE repair_creation_intents (
    repair_id uuid PRIMARY KEY,
    reservation_id uuid NOT NULL UNIQUE,
    requester_id uuid NOT NULL,
    idempotency_key uuid NOT NULL,
    device_id uuid NOT NULL,
    provider_organization_id uuid NOT NULL,
    problem varchar(1000) NOT NULL CHECK (btrim(problem) <> ''),
    service_subject text NOT NULL CHECK (btrim(service_subject) <> ''),
    purpose text NOT NULL DEFAULT 'REPAIR' CHECK (purpose = 'REPAIR'),
    created_at timestamptz NOT NULL DEFAULT now(),
    outcome text NOT NULL DEFAULT 'PENDING' CHECK (outcome IN ('PENDING','CREATED','ABANDONED')),
    release_pending boolean NOT NULL DEFAULT false,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz,
    closed_at timestamptz,
    last_error_code varchar(64),
    UNIQUE (requester_id, idempotency_key),
    CHECK (NOT release_pending OR (closed_at IS NULL AND outcome <> 'PENDING'))
);
CREATE INDEX pending_intents ON repair_creation_intents(created_at) WHERE outcome='PENDING';
CREATE INDEX due_releases ON repair_creation_intents(next_attempt_at) WHERE release_pending;

CREATE TABLE repair_requests (
    id uuid PRIMARY KEY REFERENCES repair_creation_intents(repair_id) ON DELETE RESTRICT,
    device_id uuid NOT NULL,
    owner_user_id uuid NOT NULL,
    provider_organization_id uuid NOT NULL,
    problem varchar(1000) NOT NULL CHECK (btrim(problem) <> ''),
    status repair_status NOT NULL,
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);
CREATE UNIQUE INDEX active_device ON repair_requests(device_id)
    WHERE status IN ('REQUESTED','QUOTED','ACCEPTED','IN_PROGRESS','COMPLETED');
CREATE INDEX owner_page ON repair_requests(owner_user_id,created_at DESC,id DESC);
CREATE INDEX shop_page ON repair_requests(provider_organization_id,created_at DESC,id DESC);

CREATE TABLE repair_quotes (
    id uuid PRIMARY KEY,
    repair_id uuid NOT NULL UNIQUE REFERENCES repair_requests(id) ON DELETE RESTRICT,
    author_user_id uuid NOT NULL,
    work varchar(1000) NOT NULL CHECK (btrim(work) <> ''),
    amount numeric(12,2) NOT NULL CHECK (amount > 0 AND amount <> 'NaN'::numeric),
    currency char(3) NOT NULL CHECK (currency='USD'),
    created_at timestamptz NOT NULL
);

CREATE TABLE repair_status_history (
    repair_id uuid NOT NULL REFERENCES repair_requests(id) ON DELETE RESTRICT,
    version bigint NOT NULL CHECK (version > 0),
    from_status repair_status,
    to_status repair_status NOT NULL,
    actor_user_id uuid NOT NULL,
    actor_side varchar(10) NOT NULL CHECK (actor_side IN ('REQUESTER','PROVIDER')),
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (repair_id,version),
    CHECK ((version=1) = (from_status IS NULL))
);

CREATE TABLE repair_outbox (
    event_id uuid PRIMARY KEY,
    repair_id uuid NOT NULL,
    version bigint NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts>=0),
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    exhausted_at timestamptz,
    UNIQUE (repair_id,version),
    FOREIGN KEY (repair_id,version) REFERENCES repair_status_history(repair_id,version) ON DELETE RESTRICT,
    CHECK (published_at IS NULL OR exhausted_at IS NULL)
);
CREATE INDEX due_events ON repair_outbox(next_attempt_at,created_at)
    WHERE published_at IS NULL AND exhausted_at IS NULL;
