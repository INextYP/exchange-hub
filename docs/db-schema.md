# Схемы баз данных

Две независимые базы PostgreSQL 17 (ADR-0007): приложение и эмулятор не видят таблиц друг друга, у каждого своя Flyway-локация (`classpath:db/migration/app`, `classpath:db/migration/emulator`). Источник истины — миграции `V1__init.sql` (по одной на базу); этот документ объясняет назначение. Время — `timestamptz`; «сейчас» берётся параметром из внедряемого `Clock`, не SQL `now()` (ADR-0002). Это прототип без боевых баз, поэтому схема правилась в `V1` на месте (см. README, «Как делалось»); с первой установкой в эксплуатацию — только новые миграции.

## База приложения (`app/src/main/resources/db/migration/app/V1__init.sql`)

Девять таблиц и одна функция-триггер. Владелец таблицы — модуль, который в неё пишет; чужие модули ходят через публичный API владельца (границы проверяет `ModularityTest`).

| Таблица | Модуль | Назначение |
|---|---|---|
| `users` | identity | демо-пользователи и роли |
| `tasks` | tasks | задание; `id` — внешний `operationKey` |
| `dispatch_outbox` | dispatch | транзакционный outbox |
| `dispatch_attempt` | dispatch | журнал попыток отправки и проверок статуса |
| `inbound_message` | inbound | входящие сообщения, сначала сырыми |
| `processed_message` | tasks | ключи дедупликации применённых сообщений |
| `audit_log` | audit | неизменяемый журнал |
| `reconciliation_run` | reconciliation | запуск сверки |
| `reconciliation_item` | reconciliation | найденные расхождения |

### `users` (identity)

`id uuid` PK; `username` text, **unique**; `display_name`; `password_hash` (BCrypt); `role` — check `INITIATOR` / `OPERATOR` / `SUPERVISOR`; `created_at`.

### `tasks` (tasks)

`id uuid` PK = внешний `operationKey` (ADR-0003, раздел «Почему `operationKey` — это `tasks.id`»). Ключевые колонки:

- `initiator_id` → `users(id)`, `idempotency_key uuid`, `content_hash char(64)`; **`unique (initiator_id, idempotency_key)`** (`uq_tasks_initiator_idempotency`) — D01: гонку одинаковых запросов решает БД.
- Содержимое: `operation_type` — check `ISSUE_CERTIFICATE` / `UPDATE_ADDRESS` / `CLOSE_CONTRACT`; `reference`; `amount numeric(10,2)`; `comment`.
- Состояние: `state` — check `PENDING_DISPATCH` / `OUTCOME_UNKNOWN` / `ACCEPTED` / `COMPLETED` / `REJECTED` / `CLOSED_MANUALLY`; `version bigint` (оптимистическая блокировка); `last_sequence`.
- Флаги: `attention_required`, `attention_since`, `discrepancy`, `rejection_ack_by_initiator`, `rejection_ack_by_operator`, `confirmed_after_manual_close`.
- Время этапов: `first_attempt_at`, `accepted_at`, `completed_at` (только COMPLETED: результат действительно получен), `created_at`, `updated_at`.
- Результат: `result_outcome` — check `SUCCEEDED` / `FAILED`; `result_code`, `result_message`; `rejection_reason`.
- Ручное закрытие: `close_reason`, `closed_by`, `closed_at`.
- Внешний вердикт сверки: `external_verdict` — check `UNKNOWN` / `NOT_FOUND` / `RESULT_RECEIVED`; `external_result_outcome` — check `SUCCEEDED` / `FAILED`; `external_result_code`, `external_result_received_at`.
- `demo_scenario` — заполняется, когда задание создала кнопка демо-сценария (H22).

Индексы:

| Индекс | Колонки | Для чего |
|---|---|---|
| `ix_tasks_initiator_created` | `(initiator_id, created_at desc)` | свои задания |
| `ix_tasks_state_created` | `(state, created_at desc)` | реестр по состоянию |
| `ix_tasks_created` | `(created_at desc)` | реестр |
| `ix_tasks_completed_at` | `(completed_at) where state = 'COMPLETED'` | отчёт о завершении |
| `ix_tasks_attention` | `(attention_since) where attention_required` | очередь проблем |
| `ix_tasks_discrepancy` | `(updated_at) where discrepancy` | расхождения |
| `ix_tasks_similar` | `(initiator_id, content_hash, created_at desc)` | подсказка похожих |
| `ix_tasks_reference` | `(reference text_pattern_ops)` | поиск по префиксу ссылки |
| `ix_tasks_initiator_updated` | `(initiator_id, updated_at desc, id)` | сортировка своих заданий по `updated_at`; добавлен в PR8 (H25) |
| `ix_tasks_updated` | `(updated_at desc, id)` | сортировка реестра и опроса по `updated_at`; добавлен в PR8 (H25) |

Два последних индекса появились после замера: на 50000 заданий список сортировался заново на каждом опросе. Подробности и планы — `docs/performance.md`.

### `dispatch_outbox` (dispatch)

Транзакционный outbox: что и когда отправить. `id` PK; `task_id` → `tasks`; `kind` — check `SUBMIT` / `STATUS_CHECK`; `state` — check `PENDING` / `IN_FLIGHT` / `DONE` / `CANCELLED`; `trigger` — check `AUTO` / `MANUAL` / `LEASE_EXPIRED` / `RESULT_TIMEOUT` / `RECONCILIATION`; `attempts`, `consecutive_failures`, `next_attempt_at`, аренда (`lease_until`, `lease_owner`), `last_error`, `version`, `created_at`, `updated_at`.

- **Не больше одной активной записи на задание:** частичный уникальный индекс `uq_outbox_active_task (task_id) where state in ('PENDING', 'IN_FLIGHT')`.
- `ix_outbox_ready (next_attempt_at) where state = 'PENDING'` — выборка готовых (`FOR UPDATE SKIP LOCKED`, D07).
- `ix_outbox_lease (lease_until) where state = 'IN_FLIGHT'` — поиск просроченных аренд.

### `dispatch_attempt` (dispatch)

Журнал попыток. `id` = `attemptId`, который уходит во внешнюю систему (новый на каждую попытку, D03); `task_id` → `tasks`; `outbox_id` → `dispatch_outbox`; `kind` (как в outbox); `trigger` (как в outbox); `actor`; `started_at`, `finished_at`, `duration_ms`, `http_status`, `error_class`, `error_detail`, `next_attempt_at`.

`outcome` — check на значения: `IN_FLIGHT`, `ACCEPTED`, `DUPLICATE_ACCEPTED`, `TRANSIENT_ERROR`, `OUTCOME_UNKNOWN`, `PERMANENT_ERROR`, `FOUND`, `RESULT_FOUND`, `NOT_FOUND`, `STATUS_ERROR`, `DISCARDED_TASK_FINAL`, `LEASE_EXPIRED`, `LEASE_LOST`. Индекс `ix_attempt_task (task_id, started_at)`.

### `inbound_message` (inbound)

Каждое входящее сообщение сохраняется **сначала сырым** (ADR-0006), затем идёт решение. `id` PK; `received_at`; `raw_body bytea`; `content_type`; `headers jsonb` (объект выбранных заголовков); `status` — check `RECEIVED` / `PROCESSED` / `QUARANTINED`; разобранные поля `message_id`, `operation_key`, `sequence`, `kind`, `outcome`; `task_id` → `tasks`; решение `decision`, `decision_note`, `processed_at`; карантин: `quarantine_reason` — check `UNPARSEABLE` / `UNKNOWN_OPERATION` / `SCHEMA_VIOLATION` / `PAYLOAD_TOO_LARGE` / `PROCESSING_FAILED`, `quarantine_detail`; разбор: `resolved_by`, `resolved_at`, `resolution_comment`; фоновая дообработка: `process_attempts`, `next_process_at` (ADR-0009).

Индексы: `ix_inbound_task (task_id, received_at)`; частичные `ix_inbound_stuck (received_at) where status = 'RECEIVED'` (зависшие, дообработка) и `ix_inbound_quarantine (received_at desc) where status = 'QUARANTINED'` (открытый карантин).

### `processed_message` (tasks)

Ключ дедупликации. Запись появляется **в той же транзакции**, что и применение сообщения (B1), поэтому неудачная обработка ключ не занимает. PK `message_id`; `operation_key` → `tasks`; `sequence`; `source` — check `CALLBACK` / `STATUS_CHECK` (обратный вызов или `latestResult` из запроса статуса при сверке); `inbound_id` → `inbound_message`; `decision`; `processed_at`.

- `unique (operation_key, sequence)` (`uq_processed_operation_sequence`).
- `ck_processed_source_inbound`: `(source = 'STATUS_CHECK') = (inbound_id is null)` — ссылка на входящее сообщение пуста **только** у `STATUS_CHECK`, иначе схема молча пропустила бы потерянную ссылку у обычного сообщения.

### `audit_log` (audit)

Журнал только на добавление. `id bigserial` PK; `at`, `actor`, `action`; `task_id` (без внешнего ключа), `from_state`, `to_state`, `reason`; `attempt_id`, `message_id`; `details jsonb`. Индексы `ix_audit_task (task_id, id)`, `ix_audit_at (at desc)`, `ix_audit_actor (actor, at desc)`.

**Триггер** `trg_audit_log_append_only` (`before update or delete`, `for each row`) вызывает функцию `audit_log_append_only()`, которая бросает исключение «audit_log is append-only». Проверяет `AuditAcceptanceTest`.

### `reconciliation_run` и `reconciliation_item` (reconciliation)

`reconciliation_run`: `id` PK; `seq bigint generated always as identity` (понятие «последний» не зависит от разрешения часов); `started_at`, `finished_at`, `started_by`; `checked`, `matched`; **`status`** — check `RUNNING` / `COMPLETED` / `FAILED`, по умолчанию `RUNNING`; **`failure`** — причина, почему запуск упал (H31).

- `ck_recon_run_end`: `(status = 'RUNNING') = (finished_at is null)` — идущий запуск не имеет времени окончания, завершённый и упавший имеют.
- `ck_recon_run_failure`: `(status = 'FAILED') = (failure is not null)` — причина есть у упавшего запуска и только у него.

`reconciliation_item`: `id` PK; `run_id` → `reconciliation_run`; `task_id` → `tasks`; `type`; `our_state`, `external_state`, `external_execution_count`; `task_version` (защита от устаревших строк); `suggested_actions` (текст через запятую); разбор: `resolved_action`, `resolved_by`, `resolved_at`, `comment`. Индекс `ix_recon_item_run (run_id)`.

Экран сверки показывает последний **завершённый** запуск (`COMPLETED`) с его расхождениями и отдельно строку о идущем или упавшем запуске: упавший запуск не прячет открытые расхождения (тест `sD07_16`).

## База эмулятора (`emulator/src/main/resources/db/migration/emulator/V1__init.sql`)

Всё, что определяет поведение, хранится в БД: перезапуск эмулятора ничего не теряет (D08).

| Таблица | Назначение и ключевое |
|---|---|
| `operations` | принятые операции, PK `operation_key`: `operation_type`, `payload` (канонический JSON) и `payload_hash`, `status` — check `RECEIVED` / `COMPLETED` / `FAILED`, `received_at`, `executed_at`, `submissions` (число отправок), `next_sequence`, `result_outcome` — check `SUCCEEDED` / `FAILED`, `result_code`, `duplicates_suppressed` и `status_requests` (метрики по ключу, H07) |
| `operation_attempts` | все увиденные `attemptId` по операции в порядке прихода: `id bigserial`, `operation_key`, `attempt_id`, `kind` — check `SUBMIT` / `STATUS` / `STATUS_BATCH`, `at`; индекс `ix_op_attempts_key (operation_key, id)` |
| `executions` | **страж дедупликации**: PK `operation_key` — не больше одного исполнения на ключ (D03); `executed_at`, `outcome` — check `SUCCEEDED` / `FAILED`, `result_code`. Внешнего ключа нет намеренно: «забыть операцию» не стирает зафиксированный факт. Счётчиком не служит (H07) |
| `execution_log` | **независимый датчик** исполнений (H07, D08): только добавление, одна строка на каждое реальное исполнение, **без** уникальности по ключу, поэтому показывает двойное исполнение, даже когда страж обойдён (тестовый режим). `id bigserial`, `operation_key`, `attempt_id` (пуст у засеянных строк), `executed_at`; индекс `ix_execution_log_key (operation_key, id)`. Переживает «забыть операцию» |
| `execution_queue` | отложенное исполнение: PK `operation_key` → `operations` (`on delete cascade`), `due_at`; индекс `ix_exec_queue_due (due_at)` |
| `outbound_messages` | исходящие PROGRESS / RESULT: `id` PK, `message_id`, `operation_key` → `operations` (`on delete cascade`), `sequence`, `kind` — check `PROGRESS` / `RESULT`, `body`, `state` — check `PENDING` / `HELD` / `DELIVERED` / `DROPPED` / `REJECTED`, `due_at`, `attempts`, `last_error`, `created_at`, `delivered_at`. `HELD` — PROGRESS операции со сбоем «перестановка», выпускается сразу после создания RESULT. Уникальные индексы `uq_outbound_message_id (message_id)` и `uq_outbound_op_sequence (operation_key, sequence)`: повторная доставка шлёт ту же строку (D04). Частичный индекс `ix_outbound_due (due_at, sequence) where state = 'PENDING'`. Заодно журнал для `latestResult` в ответе статуса |
| `garbage_messages` | мусорные сообщения для сбоя «мусор», не привязаны к операции: `id`, `body`, `state` — check `PENDING` / `DELIVERED` / `REJECTED`, `due_at`, `attempts`, `created_at` |
| `fault_config` | одна строка (`id` check `= 1`): `config` — JSON текущих сбоев, `updated_at`; переживает перезапуск |
| `counters` | служебные счётчики: PK `name`, `value bigint` |
