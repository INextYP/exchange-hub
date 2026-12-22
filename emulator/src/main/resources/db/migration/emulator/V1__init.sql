-- External system emulator schema. Everything that drives behaviour (operations, executions, queues,
-- fault configuration) is persisted: an emulator restart loses nothing (D08, spec §6.2).

create table operations (
    operation_key  uuid primary key,
    operation_type text        not null,
    payload        text        not null,          -- canonical JSON of the payload
    payload_hash   char(64)    not null,
    status         text        not null check (status in ('RECEIVED', 'COMPLETED', 'FAILED')),
    received_at    timestamptz not null,
    executed_at    timestamptz,
    submissions    integer     not null default 1,
    next_sequence  integer     not null default 1,
    result_outcome text check (result_outcome in ('SUCCEEDED', 'FAILED')),
    result_code    text,
    -- per-key metrics (H07): repeats that arrived and were cut off, status requests received
    duplicates_suppressed integer not null default 0,
    status_requests       integer not null default 0
);

-- every attemptId seen per operation (submissions and status requests), in arrival order
create table operation_attempts (
    id            bigserial primary key,
    operation_key uuid        not null,
    attempt_id    uuid        not null,
    kind          text        not null check (kind in ('SUBMIT', 'STATUS', 'STATUS_BATCH')),
    at            timestamptz not null
);

create index ix_op_attempts_key on operation_attempts (operation_key, id);

-- the dedup GUARD: primary key = at most one execution per operation key (D03). Not used as the counter (H07).
-- No foreign key on purpose: "forget operation" keeps the recorded fact.
create table executions (
    operation_key uuid primary key,
    executed_at   timestamptz not null,
    outcome       text        not null check (outcome in ('SUCCEEDED', 'FAILED')),
    result_code   text
);

-- the independent SENSOR (H07, D08): append-only, one row per actual execution side effect, no uniqueness on the
-- key, so it can show a double execution even when the guard above is bypassed (test-only mode). Survives "forget".
create table execution_log (
    id            bigserial primary key,
    operation_key uuid        not null,
    attempt_id    uuid,                            -- last submit attempt known at that moment; null for seeded rows
    executed_at   timestamptz not null
);

create index ix_execution_log_key on execution_log (operation_key, id);

create table execution_queue (
    operation_key uuid primary key references operations (operation_key) on delete cascade,
    due_at        timestamptz not null
);

create index ix_exec_queue_due on execution_queue (due_at);

-- outgoing result/progress messages; also the message log used for status.latestResult.
-- HELD = PROGRESS of an operation with the reorder fault: released right after its RESULT is created.
create table outbound_messages (
    id            uuid primary key,
    message_id    uuid        not null,
    operation_key uuid        not null references operations (operation_key) on delete cascade,
    sequence      integer     not null,
    kind          text        not null check (kind in ('PROGRESS', 'RESULT')),
    body          text        not null,
    state         text        not null check (state in ('PENDING', 'HELD', 'DELIVERED', 'DROPPED', 'REJECTED')),
    due_at        timestamptz not null,
    attempts      integer     not null default 0,
    last_error    text,
    created_at    timestamptz not null,
    delivered_at  timestamptz
);

-- one row per message and per (operation, sequence): duplicate delivery re-sends the same row (D04, review PR1 #13)
create unique index uq_outbound_message_id on outbound_messages (message_id);
create unique index uq_outbound_op_sequence on outbound_messages (operation_key, sequence);
create index ix_outbound_due on outbound_messages (due_at, sequence) where state = 'PENDING';

-- garbage messages are not tied to an operation
create table garbage_messages (
    id         uuid primary key,
    body       text        not null,
    state      text        not null check (state in ('PENDING', 'DELIVERED', 'REJECTED')),
    due_at     timestamptz not null,
    attempts   integer     not null default 0,
    created_at timestamptz not null
);

create table fault_config (
    id         integer primary key check (id = 1),
    config     text        not null,              -- JSON FaultConfig
    updated_at timestamptz not null
);

create table counters (
    name  text primary key,
    value bigint not null
);
