CREATE TABLE devices (
    id uuid PRIMARY KEY,
    owner_user_id uuid,
    owner_organization_id uuid,
    device_type varchar(60) NOT NULL,
    brand varchar(100),
    model varchar(100),
    serial_number varchar(128),
    description varchar(2000),
    condition varchar(24) NOT NULL DEFAULT 'UNKNOWN',
    status varchar(16) NOT NULL DEFAULT 'ACTIVE',
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT devices_exactly_one_owner CHECK ((owner_user_id IS NULL) <> (owner_organization_id IS NULL)),
    CONSTRAINT devices_condition_allowed CHECK (condition IN ('WORKING', 'PARTIALLY_WORKING', 'DAMAGED', 'UNKNOWN')),
    CONSTRAINT devices_status_allowed CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    CONSTRAINT devices_version_nonnegative CHECK (version >= 0)
);

CREATE INDEX devices_user_scope_idx ON devices (owner_user_id, status, created_at DESC, id DESC)
    WHERE owner_user_id IS NOT NULL;
CREATE INDEX devices_organization_scope_idx ON devices (owner_organization_id, status, created_at DESC, id DESC)
    WHERE owner_organization_id IS NOT NULL;

CREATE TABLE device_history (
    device_id uuid NOT NULL,
    device_version bigint NOT NULL,
    change_type varchar(24) NOT NULL,
    actor_user_id uuid NOT NULL,
    changed_fields jsonb NOT NULL,
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (device_id, device_version),
    CONSTRAINT device_history_device_fk FOREIGN KEY (device_id) REFERENCES devices (id) ON DELETE RESTRICT,
    CONSTRAINT device_history_version_nonnegative CHECK (device_version >= 0),
    CONSTRAINT device_history_change_type_allowed
        CHECK (change_type IN ('CREATED', 'DETAILS_UPDATED', 'CONDITION_CHANGED', 'STATUS_CHANGED')),
    CONSTRAINT device_history_changed_fields_shape
        CHECK ((jsonb_typeof(changed_fields) = 'object' AND jsonb_typeof(changed_fields -> 'fields') = 'array') IS TRUE)
);
