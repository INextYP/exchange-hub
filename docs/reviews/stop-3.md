# СТОП 3: прогон MVP из чистого клона

Дата: 2026-12-22. Ветка `feat/operator-reconciliation` (PR #7), коммит `06c7505`. Решение руководителя H17: СТОП 3 — сразу после PR6, не дожидаясь UI.

## Что проверено и где

| Проверка | Где | Результат |
|---|---|---|
| `docker compose up` из чистого клона, профиль `demo`, без настройки | CI, задача `compose` (чистый checkout) | поднялся, health зелёный, демо-вход работает |
| Весь путь MVP по HTTP против этого compose (`scripts/mvp-smoke.mjs`, H18) | CI, задача `compose` | **29/29** |
| Без профиля `demo` с демо-секретами — отказ стартовать | CI, задача `compose` | приложение и эмулятор отказались |
| Сборка и все тесты JVM из чистого клона ветки | локально: `git clone`, `TEST_DB_SUFFIX=_clean ./gradlew build` | зелёные; эмулятор — 64 теста |
| Весь приёмочный набор (реальный PostgreSQL и реальный эмулятор, без моков) из того же клона | локально: `./gradlew :app:test -Ptests=acceptance` | **79/79** |
| Обязательные проверки CI | PR #7 | `build`, `node`, `acceptance-ratchet`, `compose` — зелёные; `acceptance` (необязательная) — тоже зелёная |

Локально Docker нет, поэтому compose проверяется только в CI. Локальный прогон проверяет тот же код из чистого клона против PostgreSQL 17 на 5434. Тестовые базы получили суффикс `_clean` и после прогона удалены.

## Вывод smoke (артефакт `mvp-smoke` задачи `compose`)

```
MVP smoke: app http://localhost:8080, emulator http://localhost:8081

== health
  ok    app is up
  ok    emulator admin reachable, faults reset
  ok    login initiator1
  ok    login operator1
  ok    login supervisor1

== roles are enforced on the server
  ok    initiator → operator queue 403
  ok    anonymous → 401

== D01 idempotent creation, D02 completed only with a real result, D08 executed once
  ok    create task SMOKE-49f5ddf1-A
  ok    same Idempotency-Key → same task, replayed
  ok    initiator sees a plain-language timeline
  ok    emulator executed A exactly once

== lost response → recovered without a second execution (D03)
  ok    create task SMOKE-49f5ddf1-B
  ok    the lost-response fault really fired on B
  ok    emulator executed B exactly once (result by push or by status check, never a resend that executes)

== garbage → quarantine, answered 2xx, operator resolves it (D05)
  ok    emulator sends garbage
  ok    operator resolves quarantine

== manual close needs a reason, is not counted as completed (D06)
  ok    create task SMOKE-49f5ddf1-C
  ok    close without a reason → 422
  ok    operator closes C with a reason
  ok    a second click with the old version → 409 STALE_VERSION
  ok    the initiator does not see C as completed (not green)

== report shows only real results; audit records who and why
  ok    supervisor gets the report
  ok    A and B (real results) are in the report
  ok    C (closed manually) is not counted as completed
  ok    audit trail for C
  ok    audit: operator1 closed C with the reason

== reconciliation and the independent sensor
  ok    operator runs a reconciliation
  ok    supervisor reads the latest reconciliation
  ok    emulator: no operation executed more than once

== summary
  ok    health (5/5)
  ok    roles are enforced on the server (2/2)
  ok    D01 idempotent creation, D02 completed only with a real result, D08 executed once (4/4)
  ok    lost response → recovered without a second execution (D03) (3/3)
  ok    garbage → quarantine, answered 2xx, operator resolves it (D05) (2/2)
  ok    manual close needs a reason, is not counted as completed (D06) (5/5)
  ok    report shows only real results; audit records who and why (5/5)
  ok    reconciliation and the independent sensor (3/3)

emulator counters: operations 3, executions 2, executed more than once 0, submissions 3, duplicate submissions 0

MVP smoke passed: 29/29 checks.
```

`executions 2` при трёх операциях — задание не потерялось: исполнение задания C в разделе D06 намеренно отложено эмулятором на час, чтобы ручное закрытие шло без гонки; путь «результат пришёл после ручного закрытия → флаг расхождения» доказан приёмочным тестом S-D06-2 (реальные маршруты и эмулятор). Ни одна операция не исполнена больше одного раза.

## Что не входит в СТОП 3

- Экраны (PR7). Маршруты `/api/demo/*` описаны в контракте, но ещё не реализованы — их ждёт экран «Демо-сценарии».
- Нагрузка и сид 5000+ (PR8).
- На подтверждение руководителю — семантика сверки после ревью. Подробно — в описании PR #7.
