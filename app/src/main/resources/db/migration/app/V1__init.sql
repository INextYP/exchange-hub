-- Exchange Hub main application schema (spec v1.1). Times are timestamptz; all comparisons against
-- "now" are done with a parameter from the injected Clock, never with SQL now() (ADR-0002).

-- identity ---------------------------------------------------------------------------------------------
create table users (
    id            uuid primary key,
    username      text        not null unique,
    display_name  text        not null,
    password_hash text        not null,
    role          text        not null check (role in ('INITIATOR', 'OPERATOR', 'SUPERVISOR')),
    created_at    timestamptz not null
);

-- tasks ------------------------------------------------------------------------------------------------
create table tasks (
    id                               uuid primary key,              -- = external operationKey (ADR-0003)
    initiator_id                     uuid        not null references users (id),
    idempotency_key                  uuid        not null,
    content_hash                     char(64)    not null,
    operation_type                   text        not null check (operation_type in ('ISSUE_CERTIFICATE', 'UPDATE_ADDRESS', 'CLOSE_CONTRACT')),
    reference                        text        not null,
    amount                           numeric(10, 2),
    comment                          text,
    state                            text        not null check (state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN', 'ACCEPTED', 'COMPLETED', 'REJECTED', 'CLOSED_MANUALLY')),
    version                          bigint      not null default 0,
    attention_required               boolean     not null default false,
    attention_since                  timestamptz,
    discrepancy                      boolean     not null default false,
    rejection_ack_by_initiator       boolean     not null default false,
    rejection_ack_by_operator        boolean     not null default false,
    last_sequence                    integer,
    first_attempt_at                 timestamptz,
    accepted_at                      timestamptz,
    completed_at                     timestamptz,                   -- COMPLETED only: result actually received
    result_outcome                   text check (result_outcome in ('SUCCEEDED', 'FAILED')),
    result_code                      text,
    result_message                   text,
    rejection_reason                 text,
    close_reason                     text,
    closed_by                        text,
    closed_at                        timestamptz,
    external_verdict                 text check (external_verdict in ('UNKNOWN', 'NOT_FOUND', 'RESULT_RECEIVED')),
    external_result_outcome          text check (external_result_outcome in ('SUCCEEDED', 'FAILED')),
    external_result_code             text,
    external_result_received_at      timestamptz,
    confirmed_after_manual_close     boolean     not null default false,
    demo_scenario                    text,                          -- set when a demo scenario button created the task (H22)
    created_at                       timestamptz not null,
    updated_at                       timestamptz not null,
    constraint uq_tasks_initiator_idempotency unique (initiator_id, idempotency_key)
);

create index ix_tasks_initiator_created on tasks (initiator_id, created_at desc);
create index ix_tasks_state_created on tasks (state, created_at desc);
create index ix_tasks_created on tasks (created_at desc);
create index ix_tasks_completed_at on tasks (completed_at) where state = 'COMPLETED';
create index ix_tasks_attention on tasks (attention_since) where attention_required;
create index ix_tasks_discrepancy on tasks (updated_at) where discrepancy;
create index ix_tasks_similar on tasks (initiator_id, content_hash, created_at desc);
create index ix_tasks_reference on tasks (reference text_pattern_ops);
-- PR8 (H25): the registry and the polling lists sort by updated_at; without these a list of 50000 tasks was sorted on every poll
create index ix_tasks_initiator_updated on tasks (initiator_id, updated_at desc, id);
create index ix_tasks_updated on tasks (updated_at desc, id);

-- dispatch (transactional outbox, ADR-0002) ---------------------------------------------------------
create table dispatch_outbox (
    id                   uuid primary key,
    task_id              uuid        not null references tasks (id),
    kind                 text        not null check (kind in ('SUBMIT', 'STATUS_CHECK')),
    state                text        not null check (state in ('PENDING', 'IN_FLIGHT', 'DONE', 'CANCELLED')),
    trigger              text        not null check (trigger in ('AUTO', 'MANUAL', 'LEASE_EXPIRED', 'RESULT_TIMEOUT', 'RECONCILIATION')),
    attempts             integer     not null default 0,
    consecutive_failures integer     not null default 0,
    next_attempt_at      timestamptz not null,
    lease_until          timestamptz,
    lease_owner          text,
    last_error           text,
    version              bigint      not null default 0,
    created_at           timestamptz not null,
    updated_at           timestamptz not null
);

-- at most one active record per task
create unique index uq_outbox_active_task on dispatch_outbox (task_id) where state in ('PENDING', 'IN_FLIGHT');
create index ix_outbox_ready on dispatch_outbox (next_attempt_at) where state = 'PENDING';
create index ix_outbox_lease on dispatch_outbox (lease_until) where state = 'IN_FLIGHT';

create table dispatch_attempt (
    id              uuid primary key,                               -- attemptId sent to the external system
    task_id         uuid        not null references tasks (id),
    outbox_id       uuid        not null references dispatch_outbox (id),
    kind            text        not null check (kind in ('SUBMIT', 'STATUS_CHECK')),
    trigger         text        not null check (trigger in ('AUTO', 'MANUAL', 'LEASE_EXPIRED', 'RESULT_TIMEOUT', 'RECONCILIATION')),
    actor           text        not null,
    started_at      timestamptz not null,
    finished_at     timestamptz,
    duration_ms     bigint,
    http_status     integer,
    outcome         text        not null check (outcome in ('IN_FLIGHT', 'ACCEPTED', 'DUPLICATE_ACCEPTED', 'TRANSIENT_ERROR', 'OUTCOME_UNKNOWN',
                                                       'PERMANENT_ERROR', 'FOUND', 'RESULT_FOUND', 'NOT_FOUND', 'STATUS_ERROR',
                                                       'DISCARDED_TASK_FINAL', 'LEASE_EXPIRED', 'LEASE_LOST')),
    error_class     text,
    error_detail    text,
    next_attempt_at timestamptz
);

create index ix_attempt_task on dispatch_attempt (task_id, started_at);

-- inbound (raw first, then process; ADR-0006) -------------------------------------------------------
create table inbound_message (
    id                 uuid primary key,
    received_at        timestamptz not null,
    raw_body           bytea       not null,
    content_type       text,
    headers            jsonb       not null,                        -- object of selected headers
    status             text        not null check (status in ('RECEIVED', 'PROCESSED', 'QUARANTINED')),
    message_id         uuid,
    operation_key      uuid,
    task_id            uuid references tasks (id),
    sequence           integer,
    kind               text,
    outcome            text,
    decision           text,
    decision_note      text,
    quarantine_reason  text check (quarantine_reason in ('UNPARSEABLE', 'UNKNOWN_OPERATION', 'SCHEMA_VIOLATION', 'PAYLOAD_TOO_LARGE', 'PROCESSING_FAILED')),
    quarantine_detail  text,
    resolved_by        text,
    resolved_at        timestamptz,
    resolution_comment text,
    processed_at       timestamptz,
    process_attempts   integer     not null default 0,                -- background reprocessing claims (optimistic, ADR-0009)
    next_process_at    timestamptz                                    -- backoff: not before this instant
);

create index ix_inbound_task on inbound_message (task_id, received_at);
create index ix_inbound_stuck on inbound_message (received_at) where status = 'RECEIVED';
create index ix_inbound_quarantine on inbound_message (received_at desc) where status = 'QUARANTINED';

-- only messages applied in the same transaction occupy the dedup key (B1)
create table processed_message (
    message_id    uuid primary key,
    operation_key uuid        not null references tasks (id),
    sequence      integer     not null,
    source        text        not null check (source in ('CALLBACK', 'STATUS_CHECK')),
    inbound_id    uuid references inbound_message (id),             -- empty only for STATUS_CHECK (latestResult, reconciliation)
    decision      text        not null,
    processed_at  timestamptz not null,
    constraint uq_processed_operation_sequence unique (operation_key, sequence),
    constraint ck_processed_source_inbound check ((source = 'STATUS_CHECK') = (inbound_id is null))
);

-- audit (append-only) ---------------------------------------------------------------------------------
create table audit_log (
    id         bigserial primary key,
    at         timestamptz not null,
    actor      text        not null,
    action     text        not null,
    task_id    uuid,
    from_state text,
    to_state   text,
    reason     text,
    attempt_id uuid,
    message_id uuid,
    details    jsonb
);

create index ix_audit_task on audit_log (task_id, id);
create index ix_audit_at on audit_log (at desc);
create index ix_audit_actor on audit_log (actor, at desc);

create function audit_log_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'audit_log is append-only (% not allowed)', tg_op;
end;
$$;

create trigger trg_audit_log_append_only
    before update or delete on audit_log
    for each row execute function audit_log_append_only();

-- reconciliation ------------------------------------------------------------------------------------
create table reconciliation_run (
    id          uuid primary key,
    seq         bigint      generated always as identity,          -- "latest" must not depend on the clock resolution
    started_at  timestamptz not null,
    finished_at timestamptz,
    status      text        not null default 'RUNNING' check (status in ('RUNNING', 'COMPLETED', 'FAILED')),
    failure     text,                                                   -- why a FAILED run failed
    started_by  text        not null,
    checked     integer     not null default 0,
    matched     integer     not null default 0,
    constraint ck_recon_run_end check ((status = 'RUNNING') = (finished_at is null)),
    constraint ck_recon_run_failure check ((status = 'FAILED') = (failure is not null))
);

create table reconciliation_item (
    id                       uuid primary key,
    run_id                   uuid        not null references reconciliation_run (id),
    task_id                  uuid        not null references tasks (id),
    type                     text        not null,
    our_state                text        not null,
    external_state           text,
    external_execution_count integer,
    task_version             bigint      not null,
    suggested_actions        text        not null,                  -- comma-separated ReconciliationAction
    resolved_action          text,
    resolved_by              text,
    resolved_at              timestamptz,
    comment                  text
);

create index ix_recon_item_run on reconciliation_item (run_id);
