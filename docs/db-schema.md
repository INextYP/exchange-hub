# Схемы баз данных (черновик, фаза 2)

Две независимые базы PostgreSQL 17 (ADR-0007): приложение и эмулятор не видят таблиц друг друга, у каждого своя Flyway-локация (`classpath:db/migration/app`, `classpath:db/migration/emulator`). Источник истины — миграции `V1__init.sql`; этот документ объясняет назначение. Время — `timestamptz`; «сейчас» берётся параметром из внедряемого `Clock`, не SQL `now()` (ADR-0002). Финальная версия — в фазе 5.

## База приложения (`app/src/main/resources/db/migration/app`)

| Таблица | Модуль | Назначение | Ключевые ограничения и индексы |
|---|---|---|---|
| `users` | identity | демо-пользователи и роли INITIATOR / OPERATOR / SUPERVISOR | `username` unique; пароль — BCrypt |
| `tasks` | tasks | `id` = внешний `operationKey` (ADR-0003, раздел «Почему `operationKey` — это `tasks.id`»); задание: содержимое, состояние автомата, флаги (внимание, расхождение, разбор отказа), результат, ручное закрытие, внешний вердикт, `version` для оптимистичной блокировки | **unique (`initiator_id`, `idempotency_key`)** — D01, гонку 20 запросов решает БД; индексы под реестр, очереди, отчёт (`completed_at where COMPLETED`), подсказку похожих (`initiator_id, content_hash, created_at`), сортировку по `updated_at` для реестра и опроса (`ix_tasks_updated`, `ix_tasks_initiator_updated`, PR8/H25) |
| `dispatch_outbox` | dispatch | транзакционный outbox: что и когда отправить (SUBMIT / STATUS_CHECK), аренда (`lease_owner`, `lease_until`), счётчики неудач | **не больше одной активной записи на задание** (частичный unique index по PENDING/IN_FLIGHT); выборка готовых — `FOR UPDATE SKIP LOCKED` по `ix_outbox_ready` (D07) |
| `dispatch_attempt` | dispatch | журнал попыток: `id` = `attemptId` (новый на каждую, D03), вид, причина, HTTP-статус, классификация, следующая попытка | `check` на `kind`, `trigger`, `outcome` (значения как в контракте `DispatchAttempt`); индекс по заданию и времени |
| `inbound_message` | inbound | каждое входящее сообщение **сначала сырым** (`raw_body bytea`, выбранные заголовки — `jsonb`), затем решение: применено / дубль / устарело / карантин | частичные индексы: зависшие `RECEIVED` (дообработка), открытый карантин |
| `processed_message` | tasks | ключ дедупликации `messageId`; запись появляется **в той же транзакции**, что и применение (B1) — неудачная обработка ключ не занимает. `operation_key`, `sequence` — задание и номер сообщения; `source` = `CALLBACK` (приход по подписанному вызову) / `STATUS_CHECK` (`latestResult` из запроса статуса, сверка) | PK `message_id`; `unique (operation_key, sequence)`; `inbound_id` пуст **только** у `STATUS_CHECK` (check `(source = 'STATUS_CHECK') = (inbound_id is null)`), иначе схема молча пропустила бы потерянную ссылку у обычного сообщения |
| `audit_log` | audit | неизменяемый журнал: актор, действие, переход `from → to`, причина, попытка / сообщение, подробности (`details jsonb`) | триггер запрещает UPDATE и DELETE (проверяет `AuditAcceptanceTest`) |
| `reconciliation_run`, `reconciliation_item` | reconciliation | запуск сверки (`status` RUNNING / COMPLETED / FAILED, `failure` — причина только у FAILED; проверки: RUNNING ⇔ `finished_at is null`, FAILED ⇔ `failure is not null`) и найденные расхождения с типом, предложенными действиями и `task_version` (защита от устаревших строк) | — |

## База эмулятора (`emulator/src/main/resources/db/migration/emulator`)

Всё, что определяет поведение, хранится в БД: перезапуск эмулятора ничего не теряет (D08).

| Таблица | Назначение |
|---|---|
| `operations` | принятые операции по `operation_key`: содержимое и его хеш, статус, число отправок `submissions`, следующий `sequence` |
| `operation_attempts` | все увиденные `attemptId` (отправки и запросы статуса) в порядке прихода |
| `executions` | **независимый факт исполнения**: PK `operation_key` — не больше одного исполнения на ключ (D03); без внешнего ключа, чтобы «забыть операцию» не стирало историю счётчика |
| `execution_queue` | отложенное исполнение (`due_at`) |
| `outbound_messages` | исходящие PROGRESS / RESULT с `sequence`, состоянием доставки и повторами; заодно журнал для `latestResult` в ответе статуса |
| `garbage_messages` | мусорные сообщения для сбоя «мусор» |
| `fault_config` | одна строка: JSON текущих сбоев (переживает перезапуск) |
| `counters` | служебные счётчики |
