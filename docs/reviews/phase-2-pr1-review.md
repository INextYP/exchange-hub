# Ревью PR1 (фаза 2): каркас, тестовая инфраструктура, красный набор

Ревьюер — субагент со свежим контекстом (Opus); замечания оставлены комментариями в PR: https://github.com/INextYP/exchange-hub/pull/1#pullrequestreview-6440684798 . Итог: 2 BLOCKER, 5 MAJOR, 8 MINOR, 3 NIT. Ответы и ссылки на коммиты — в тредах PR; здесь сводка.

| # | Уровень | Где | Суть | Решение | Коммит |
|---|---|---|---|---|---|
| 1 | BLOCKER | `RetryAcceptanceTest` `sD05_9` | никогда не позеленеет: `unavailable` не останавливает push, задача завершается доставкой | тест ведёт только диспетчер (`dispatchOnly`), эмулятор не исполняет и не доставляет; контракт не менялся | 3994d72, bc65979 |
| 2 | BLOCKER | `DurabilityAcceptanceTest` `sD07_2` | push завершает задачу раньше истечения аренды — `LEASE_EXPIRED` недостижим | только диспетчер до истечения аренды; проверка `SUBMIT, STATUS_CHECK` и `ACCEPTED`, затем обмен → `COMPLETED` | 3994d72 |
| 3 | MAJOR | `ExactlyOnceAcceptanceTest` | ожидание `STATUS_CHECK` зависит от порядка работ в `pump()` | только диспетчер: таймаут → часы +3 с → запрос статуса; поздние push проверяются отдельно | 3994d72 |
| 4 | MAJOR | `InboundAcceptanceTest` `sD05_6` | +2 мин > порога дообработки — зеленеет не за счёт повторной доставки; `APPLIED = 2` зависит от порядка | +5 с; пауза повторной доставки эмулятора и порядок `due_at, sequence` записаны в спеку §6.2; утверждения — `processed_message = 2`, две сырые `RECEIVED` | 3994d72, 609d06b |
| 5 | MAJOR | `TestSystem` | контекст эмулятора получал Spring Security с classpath приложения | автоконфигурации security исключены (список строится во время выполнения), `InfrastructureTest` проверяет | bc65979 |
| 6 | MAJOR | `dispatch/package-info.java` | путь pull (`dispatch`, `reconciliation`) требует шага применения из `inbound` | шаг применения (порядок + `processed_message`) — API модуля `tasks`; граф не меняется; ADR-0001, `CLAUDE.md`; реализация PR3/PR5 | 8cc0473 |
| 7 | MAJOR | `acceptance-ratchet.mjs` | ошибка `git show` (нет ссылки, пустой `before`) → пустая базовая линия → проверка молча выключена | неизвестная/пустая ссылка — отказ (exit 2); пустая только при отсутствии файла в существующем коммите; тест | ad59040 |
| 8 | MINOR | `ci.yml` | `workflow_dispatch` → пустая ссылка; PR может ослабить храповик | вне PR сравнение с `origin/main`; правило: PR с изменениями `.github/workflows/`, `tools/ci/` или удалением из базовой линии ждут руководителя | ad59040, 8cc0473 |
| 9 | MINOR | `acceptance-ratchet.mjs` | флейки-тест блокирует чужие PR, процедуры нет | процедура в `CLAUDE.md`: флейки — дефект, чинится отдельным PR, удаление из линии — только с «да» руководителя | 8cc0473 |
| 10 | MINOR | `ConcurrencyAcceptanceTest`, `IdempotencyAcceptanceTest` | общий ForkJoinPool — гонки может не быть | свои пулы и стартовый барьер | 3994d72 |
| 11 | MINOR | `Api.java` | `at()` → `null` → NPE вместо ассерта | `MissingNode`; `sSec6` теперь падает на ассерте кода | bc65979 |
| 12 | MINOR | `ReconciliationAcceptanceTest` | любой 409 | `code = RECONCILIATION_STALE` | 3994d72 |
| 13 | MINOR | эмулятор `V1__init.sql` | нет уникальности `message_id` и `(operation_key, sequence)` | добавлены уникальные индексы (дубль доставки — повтор той же строки) | 609d06b |
| 14 | MINOR | `RetryAcceptanceTest` | нет сценария 429 + `Retry-After` | S-D05-11; эмулятор всегда шлёт `Retry-After: 5` (контракт, спека) | 3994d72, 609d06b |
| 15 | NIT | `docs/scenarios.md` | у 6 тестов нет строк; описание PR ссылалось на несуществующие ID | строки добавлены, описание PR исправлено | 3994d72 |
| 16 | NIT | `CLAUDE.md` | уточнить: синхронный `@EventListener`, не `@ApplicationModuleListener` | уточнено | 8cc0473 |
| 17 | MINOR | спека §7.5 (в сводке) | дообработка после простоя > 5 мин уйдёт в карантин из-за окна `X-Timestamp` | окно считается от `received_at` записи | 609d06b |
| 18 | NIT | защита `main` (в сводке) | `required_conversation_resolution` не описано в документах | описано в README, `plan.md`, `CLAUDE.md` | 8cc0473 |

Без замечаний ревьюер отметил: границы модулей против `CLAUDE.md`, ключевые ограничения схемы (идемпотентность, одна активная запись outbox, PK исполнений и дедупликации, append-only аудит), секреты и `.env.example`, отсутствие `Thread.sleep`, тег `phase-1`.

После исправлений: быстрый набор зелёный (Infrastructure 2/2, Modularity 3/3), тесты инструментов 23/23, приёмочные — 55, из них 54 красных по делу и 1 зелёный (`sAud2`); храповик OK (1/55).
