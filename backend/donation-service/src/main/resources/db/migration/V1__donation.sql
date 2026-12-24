create table donation (
    id uuid primary key,
    device_id uuid not null,
    publication_id uuid not null,
    listing_version bigint not null check(listing_version >= 0),
    ownership_revision bigint not null check(ownership_revision > 0),
    donor_id uuid not null,
    recipient_organization_id uuid not null,
    requester_id uuid not null check(requester_id <> donor_id),
    purpose text not null check(char_length(purpose) between 1 and 1000 and btrim(purpose) <> ''),
    status text not null check(status in ('REQUESTED','ACCEPTED','REJECTED','CANCELLED','DELIVERED','COMPLETED')),
    version bigint not null check(version > 0),
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    unique(id, device_id)
);
create unique index one_winner on donation(device_id) where status in ('ACCEPTED','DELIVERED');
create unique index one_open_request on donation(device_id, recipient_organization_id)
    where status in ('REQUESTED','ACCEPTED','DELIVERED');
create index by_donor on donation(donor_id,created_at desc,id desc);
create index by_recipient on donation(recipient_organization_id,created_at desc,id desc);
create index by_device on donation(device_id,status);

create table donation_history (
    donation_id uuid not null references donation,
    version bigint not null check(version > 0),
    from_status text,
    to_status text not null,
    actor_kind text not null check(actor_kind in ('USER','SYSTEM')),
    actor_id uuid,
    reason_code text,
    occurred_at timestamptz not null,
    primary key(donation_id,version),
    check((actor_kind='SYSTEM') = (actor_id is null)),
    check((version=1) = (from_status is null)),
    check(case when from_status is null then to_status='REQUESTED'
               when from_status='REQUESTED' then to_status in ('ACCEPTED','REJECTED','CANCELLED')
               when from_status='ACCEPTED' then to_status in ('CANCELLED','DELIVERED')
               when from_status='DELIVERED' then to_status='COMPLETED' else false end)
);

create table donation_command (
    id uuid primary key,
    actor_id uuid not null,
    scope text not null,
    command_key uuid not null,
    donation_id uuid not null references donation,
    action text not null check(action in ('CREATE','ACCEPT','REJECT','CANCEL','DELIVER','CONFIRM_RECEIPT')),
    expected_version bigint not null,
    request_hash text not null,
    outcome text not null check(outcome in ('PENDING','COMMITTED','ABORTED')),
    result_version bigint,
    error_code text,
    created_at timestamptz not null default clock_timestamp(),
    unique(actor_id,scope,command_key),
    foreign key(donation_id,result_version) references donation_history,
    check((outcome='COMMITTED') = (result_version is not null))
);

create table donation_operation (
    attempt_id uuid primary key,
    donation_id uuid not null,
    device_id uuid not null,
    reservation_id uuid not null unique,
    acceptance_id uuid not null unique references donation_command,
    expected_version bigint not null check(expected_version>0),
    phase text not null check(phase in ('RESERVING','HOLDING','ACTIVE','RELEASING','CLOSING','TRANSFERRING','DONE','ABORTED')),
    transfer_id uuid unique,
    receipt_id uuid unique references donation_command,
    receipt_actor_id uuid,
    receipt_at timestamptz,
    closure_proof jsonb,
    transfer_proof jsonb,
    attempts int not null default 0 check(attempts between 0 and 10),
    next_attempt_at timestamptz not null default clock_timestamp(),
    last_error_code text,
    suspended_at timestamptz,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    foreign key(donation_id,device_id) references donation(id,device_id),
    check(num_nonnulls(receipt_id, receipt_actor_id, receipt_at, transfer_id) in (0,4)),
    check(phase not in ('CLOSING','TRANSFERRING') or transfer_id is not null),
    check(phase <> 'TRANSFERRING' or closure_proof is not null),
    check(transfer_proof is null or (closure_proof is not null and phase='DONE'))
);
create unique index one_operation on donation_operation(device_id) where phase not in ('DONE','ABORTED');
create index operation_due on donation_operation(phase,next_attempt_at) where suspended_at is null;
create index latest_attempt on donation_operation(device_id,created_at desc,attempt_id desc);

create table donation_outbox (
    event_id uuid primary key,
    donation_id uuid not null,
    version bigint not null,
    event_type text not null check(event_type='donation.status-changed.v1'),
    payload jsonb not null,
    occurred_at timestamptz not null,
    attempts int not null default 0 check(attempts between 0 and 10),
    next_attempt_at timestamptz not null default clock_timestamp(),
    lease uuid,
    published_at timestamptz,
    exhausted_at timestamptz,
    error_code text,
    unique(donation_id,version),
    foreign key(donation_id,version) references donation_history
);
create index pending_events on donation_outbox(next_attempt_at,occurred_at) where published_at is null;
