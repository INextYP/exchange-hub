T0: 2026-12-21T14:44:23+03:00 | Срок: 2026-12-24T14:44:23+03:00 (T0+72ч) | Цель сдачи: 2026-12-24T06:44:23+03:00 (T0+64ч)

# PROGRESS

Единственный источник состояния между сессиями. Новая сессия: прочитать `CLAUDE.md`, `PROGRESS.md`, `docs/spec.md`.

## Текущая фаза

**Фаза 3** — приложение по PR. Слиты: PR1 (9990d1d, H06), PR2 эмулятор (7833d35, H07), PR3 ядро задач/вход/аудит/профиль demo/compose (1811ade, H08–H09). Приёмочных зелёных 14/57. Обязательные проверки `main`: `build`, `node`, `acceptance-ratchet`, `compose` (с H09, проверено чтением защиты); `acceptance` — необязательная, пока набор не позеленеет полностью.

Ранее: СТОП 1 пройден 2026-12-21 15:26 (H03). **Фаза 2** — каркас и красные приёмочные тесты, PR1 `feat/skeleton-red-tests`.
**Процесс с фазы 2 (H04):** ветки и PR через `gh`, `main` защищён (только PR + зелёный CI), слияние только merge commit; разбивка на PR — `docs/plan.md`, правила — `CLAUDE.md`. «СТОП» = PR готов и ждёт руководителя. Фаза 1 — тег `phase-1` (ecb7efb), коммиты фазы 1 шли напрямую в `main`.

## Сделано

- 2026-12-21 14:44 — T0 записан. Задание `docs/assignment.md` и `PROMPT.md` прочитаны.
- Раздел 1. Документация Claude Code сверена через WebFetch (субагент web-fetch); раскладка транскриптов подтверждена на диске (`agent-log/README.md`). Хуки в `.claude/settings.json` → `tools/agent-log/hook.mjs` → `agent-log/events.jsonl` (подхватились на лету уже в первой сессии). `registry.mjs`, `export.mjs` (+ `sanitize.mjs`, `zip.mjs`), 13 тестов `node --test` зелёные; пробный экспорт на реальных транскриптах — повторная проверка на секреты чистая. Коммит 639636d.
- Раздел 2. `scripts/preflight` (+ `.cmd`, `.mjs`): java 25.0.5.1, node 24.18, pnpm 11.25, git 2.55, gh 2.96 (INextYP), psql 17.6, PG 5434 доступен, Docker нет → режим тестов «внешний PostgreSQL». start.spring.io: Boot 4.2.1 по умолчанию, Modulith [4.0.0, 4.3.0-M1). Коммит ce139e6.
- Фаза 1. `docs/spec.md`, `docs/decisions.md`, `contracts/{app,emulator}.openapi.yaml` (redocly lint зелёный), `docs/adr/0001–0008`, `docs/questions-to-company.md` (Q01–Q15), `docs/plan.md`, `CLAUDE.md`. Коммиты 5f2665f…5d6a28f.
- Независимое ревью фазы 1 (субагент, Opus, свежий контекст): 2 BLOCKER, 12 MAJOR, 24 MINOR — все приняты и исправлены: спека v1.1, контракты, ADR, decisions. `docs/reviews/phase-1-spec-review.md`, ответ — `docs/reviews/phase-1-response.md`.
- Реестр: исправлен расчёт начала сессии субагента (первая запись — вложение со временем родителя), тест добавлен.
- Репозиторий: https://github.com/INextYP/exchange-hub (публичный), remote переключён на HTTPS.

- Фаза 2 (ветка `feat/skeleton-red-tests`): Gradle-каркас `app` + `emulator` (Boot 4.2.1, Modulith 2.2.0, Java 25), Flyway V1 обеих БД, тестовая инфраструктура (`TestSystem`: два контекста на свободных портах, общий `MutableClock`, точки сбоев, `pump()`), `docs/scenarios.md`, 54 приёмочных теста (после ревью — 55). Локально на PG 5434: `InfrastructureTest` 2/2 и `ModularityTest` 3/3 зелёные; приёмочные 53 красные по делу (нет эндпоинтов: 401 на вход и API управления эмулятора), 1 зелёный (`sAud2` — триггер append-only в схеме). `sD08_3` по указанию руководителя (H05) переделан: проверяет `code=INVALID_CLIENT_TOKEN`/`INVALID_ADMIN_TOKEN` в Problem Details (коды добавлены в контракт эмулятора и спеку §6) — теперь красный по делу.
- Храповик приёмочных (H05): `tools/ci/acceptance-ratchet.mjs` + 9 тестов, базовая линия `ci/acceptance-baseline.json` (сейчас 1/54), обязательная проверка CI `acceptance-ratchet`.
- 2026-12-21 15:46 — переход на PR (H04). Сверка с документацией, не по памяти: локальная справка `gh pr merge --help` (`--merge`), `gh repo edit --help` (`--enable-squash-merge`, `--enable-rebase-merge`), `gh pr create/review --help`; документация GitHub через субагент web-fetch: REST «Update branch protection» (`required_status_checks.checks[].context`, `required_approving_review_count` 0–6, `enforce_admins`), «About protected branches» (PR обязателен — прямой пуш запрещён; защищённые ветки доступны в публичных репозиториях на Free), REST «Update a repository» (`allow_merge_commit/allow_squash_merge/allow_rebase_merge`), REST reviews/comments (`event: COMMENT`, `comments[{path,line,side,body}]`, ответ — `/comments/{id}/replies`). Не подтверждено документацией и проверяется на деле: имя проверки Actions = имя задачи; может ли автор оставлять ревью `COMMENT` на свой PR.
- Тег `phase-1` на ecb7efb (аннотированный), отправлен в origin.
- PR2 (ветка `feat/emulator`): правки схемы по H06 (jsonb, check) и ADR-0003 (`tasks.id` = `operationKey`) отдельными коммитами; эмулятор реализовал исполнитель Sonnet в worktree по TDD (тесты 58d6d53 → код e965bde). Проверено основной сессией: `:emulator:test` 37/37, быстрая сборка зелёная, приёмочные 3/55 (новые зелёные: `sD08_1`, `sD08_3`), храповик OK. Коды ошибок эмулятора внесены в контракт; правило доставки при 4xx записано в спеку §6.2. Worktree удалён (каталог держал Gradle daemon — остановлен `./gradlew --stop`).
- Ревью PR2 (субагент Opus): 0 BLOCKER, 2 MAJOR, 13 MINOR, 3 NIT, 1 вопрос; исправления — тот же исполнитель в новом worktree по решениям основной сессии (тесты 638aef3 → исправления 7afc6fb…a1bdede), контракт/спека — основная сессия (c425cfa). Проверено: `:emulator:test` 53/53, быстрая сборка зелёная, приёмочные 3/55, храповик OK. Ответы во всех 15 тредах, треды закрыты; сводка `docs/reviews/phase-3-pr2-review.md`. Каталог `.worktrees/emulator` после второго раунда остался занят процессом (вероятно, фоновой задачей исполнителя) — в `.gitignore`, удалить позже.
- PR1 https://github.com/INextYP/exchange-hub/pull/1 открыт. Первый прогон CI: `build` ✓, `node` ✓, `acceptance` ✗ (54 теста, 53 красных — как локально; путь Testcontainers работает), `acceptance-ratchet` ✓ (1/54). Имя проверки Actions = имя задачи, `app_id` 15368 (github-actions) — подтверждено по check-runs.
- Настройки репозитория: разрешён только merge commit (`gh repo edit`, проверено `gh repo view`). Защита `main` (REST PUT protection): обязательные `build`, `node`, `acceptance-ratchet` (strict — ветка должна быть актуальна с `main`), `enforce_admins`, PR обязателен с 0 одобрений, обязательное разрешение обсуждений (замечания ревью должны быть закрыты), force push и удаление запрещены. Проверено чтением: `branches/main` → `protected: true`, `enforcement_level: everyone`. Пробный прямой push в `main` не выполнялся — заблокирован автоматической проверкой действий агента; защита подтверждена только через API.
- Ревью PR1 (субагент Opus, свежий контекст, комментарии в PR): 2 BLOCKER, 5 MAJOR, 8 MINOR, 3 NIT — все исправлены, сводка `docs/reviews/phase-2-pr1-review.md`. Главное: контекст эмулятора в тестах получал Spring Security с classpath приложения (исправлено, проверяется); три сценария гонялись с push-доставкой (теперь «только диспетчер»); храповик молча выключался при пустой базовой ссылке (теперь отказ). После исправлений: приёмочных 55 (добавлен S-D05-11, 429), 54 красных по делу, 1 зелёный; тестовые БД пересоздаются при каждом запуске.
- CI после исправлений: lint контракта упал на незакавыченном `Retry-After: 5` в YAML (локальный lint после этой правки не запускал) — исправлено, правило в `CLAUDE.md`; `build` один раз упал на 429 от Maven Central (временный сбой раннера), на следующем коммите зелёный.

## Дальше

1. PR6 смержен (4d3a758, H20) — СТОП 3 пройден: smoke 29/29 против чистого compose, чистый клон — сборка и приёмочные 79/79. `acceptance` — обязательная проверка `main` с H20 (проверено чтением защиты: build, node, acceptance-ratchet, compose, acceptance).
2. **PR7 `feat/web-ui`** (H21): контракт (`UserStatus.hint`, демо-сценарии одной кнопкой), compose `web` :3000, CI (web в `node`, Playwright e2e в `compose`), README — закоммичены основной сессией. Исполнители: `.worktrees/demo` (`wip/demo-backend`, маршруты `/api/demo/*`, `TEST_DB_SUFFIX=_demo`) и `.worktrees/web` (`wip/web-frontend`, 12 экранов, e2e, базы `_web`). PR7 ждёт руководителя (контракт, D01/D02/D04/D06/D07).
3. Затем PR8 нагрузка и сид, PR9 документы к сдаче.

**Изменения приёмочных тестов по решениям руководителя (не ослабление):** H14 — S-D05-5 и S-SEC-8 больше не ждут карантина `INVALID_SIGNATURE` (сообщение с неверной подписью не сохраняется), вместо этого проверяют отсутствие записи и счётчик отказов. Исправление дефекта моего теста: S-SEC-8/9 сравнивали число обработанных сообщений с нулём, хотя PROGRESS уже пришёл push-ом — теперь «до/после».

## Инциденты

- 2026-12-22 — временный лог линтера записался на рабочий стол (вне проекта) относительным путём `../../../` из worktree; сразу удалён, ничего не читалось. Правило в `CLAUDE.md` (H09): временные файлы только в scratchpad или игнорируемой папке проекта.

- 2026-12-21 15:04 (по журналу хуков) — при переключении remote на HTTPS агент вызвал `gh auth setup-git`, который пишет в **глобальный** `~/.gitconfig` (`credential.https://github.com.helper` и `credential.https://gist.github.com.helper` = gh). Были ли эти строки там раньше — неизвестно (агент не проверил до вызова). Не откатывал сам, чтобы не сломать возможно существовавшую настройку; вынесено руководителю. В проекте добавлен локальный helper в `.git/config`, так что глобальный не нужен.
  - **Откат 2026-12-21 15:26** (с разрешения руководителя, H03: до T0 глобального файла не было): перед удалением просмотрено содержимое — файл создан в 15:04 и содержал только две секции `credential` от gh; файл удалён целиком (`rm ~/.gitconfig`). Проверка: `git config --global --list` → «unable to read config file» (файла нет); `git config --show-origin --get-all credential.https://github.com.helper` → только `file:.git/config`; `GIT_TRACE=1 git push` после коммита — helper `gh auth git-credential` вызван из локального конфига, push прошёл (см. коммит с этим текстом в origin/main).
  - Правило: глобальные настройки не трогать вообще (`CLAUDE.md`, раздел «Запреты»).
- 2026-12-21 ~15:20 — при проверке API Testcontainers 2 и Jackson 3 агент читал jar-файлы из кеша Gradle `~/.gradle/caches` (`unzip -l`, `javap`) — это чтение за пределами папки проекта (только чтение, ничего не менял). Впредь API библиотек смотреть через Gradle-задачи проекта или документацию.

## Открытые вопросы

- Q01–Q15 переданы руководителю для пересылки; до ответа — допущения по умолчанию. Когда ответы придут: внести в `docs/questions-to-company.md`, `HUMAN_INTERVENTIONS.md`, проверить затронутое.

## Сессии

| session_id | модель | роль |
|---|---|---|
| 99cfbc45-6752-4916-bd65-3faa83e635a8 | claude-opus-5-5 | основная, разделы 1–2, фаза 1 |
| ac6a8b8d7f19348db | claude-haiku-5-5 | субагент web-fetch (встроенный тип агента сам выбирает Haiku; модель не задавалась): сверка документации хуков |
| ac6ea05ef2ffea95f | claude-opus-5-5 | субагент general-purpose: независимое ревью фазы 1 |
