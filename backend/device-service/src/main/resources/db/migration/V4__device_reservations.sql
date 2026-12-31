CREATE TABLE device_reservations (
    reservation_id uuid PRIMARY KEY,
    device_id uuid NOT NULL REFERENCES devices(id),
    purpose text NOT NULL,
    operation_id uuid NOT NULL,
    requester_id uuid NOT NULL,
    service_subject text NOT NULL,
    state text NOT NULL CHECK (state IN ('ACTIVE', 'RELEASED', 'CANCELLED')),
    created_at timestamptz NOT NULL,
    acquired_at timestamptz,
    closed_at timestamptz,
    CHECK ((state = 'CANCELLED') = (acquired_at IS NULL)),
    CHECK ((state = 'ACTIVE') = (closed_at IS NULL))
);

CREATE UNIQUE INDEX device_one_active ON device_reservations(device_id) WHERE state = 'ACTIVE';
