# CLAUDE.md — Exchange Hub

Новая сессия: прочитать `CLAUDE.md` → `PROGRESS.md` (состояние, фаза, что дальше) → `docs/spec.md`. Решения D01–D08 — `docs/decisions.md`, **не менять без «да» руководителя**. Исходные инструкции — `PROMPT.md`, задание — `docs/assignment.md`.

## Окружение
- Windows Server, PowerShell 5.1 + Git Bash. **Docker и WSL нет.** JDK 25 — `JAVA_HOME`. PostgreSQL 17 для проекта — `localhost:5434`, `postgres` без пароля (`TEST_DB_URL`, `TEST_DB_USER`). Порт 5433 — чужой, не трогать.
- Проверка окружения: `sh scripts/preflight` (или `scripts\preflight.cmd`).
- Файлы создавать инструментами Write/Edit (PowerShell `Set-Content` пишет BOM — javac падает). Переводы строк LF (`.gitattributes`).

## Команды
| Что | Команда |
|---|---|
| Сборка и все тесты JVM | `./gradlew build` |
| Тесты приложения / эмулятора | `./gradlew :app:test`, `./gradlew :emulator:test` |
| Один тест | `./gradlew :app:test --tests '*IdempotencyAcceptanceTest'` |
| Проверка границ модулей | `./gradlew :app:test --tests '*ModularityTest'` |
| Фронтенд | `cd web && pnpm install && pnpm dev` / `pnpm test` / `pnpm generate:api` |
| Линт контрактов | `pnpm lint:contracts` (корень) |
| Журнал агентов: тесты / реестр / архив | `pnpm test:agent-log` / `pnpm agent-log:registry` / `pnpm agent-log:export` |

## Правила работы
- Порядок: спецификация → контракт → красный тест → код → рефакторинг. Тест отдельным коммитом перед кодом, где осмысленно.
- Нельзя ослаблять/удалять падающий тест или помечать пропущенным без записи в `PROGRESS.md` и согласия руководителя.
- Приёмочные тесты — против реального PostgreSQL и реального эмулятора (отдельный Spring-контекст на своём порту, своя БД). **Никаких моков эмулятора в приёмочных тестах.**
- Время только через внедряемый `Clock` (в тестах `MutableClock`), случайность — через внедряемый источник. Никаких `Thread.sleep` в тестах для ожидания логики.
- Конечный автомат задания — только `TaskStateMachine` (модуль `tasks`). Любая смена состояния идёт через него и пишет аудит в той же транзакции.
- Ошибки API — Problem Details с полем `code`. Новые эндпоинты — сначала в `contracts/app.openapi.yaml`.
- После **любой** правки `contracts/*.yaml` — `pnpm lint:contracts` до коммита. Строки с `: `, `#`, запятыми или обратными кавычками в YAML — в кавычках (ошибка повторялась: фаза 1 и PR1).
- Сгенерированный клиент `web/src/api/generated/` руками не правится.
- Коммиты: маленькие, Conventional Commits, английский, трейлеры `Agent-Session: <session_id>` и `Co-Authored-By`.
- «Готово» — только после запуска проверки и просмотра результата. Большие логи сжимать до «файл:строка → ошибка».
- Ошибка повторилась дважды → правило сюда или автоматическая проверка.

## Ветки и PR (с фазы 2, H04)
- Каждый кусок — ветка от свежего `main` и PR через `gh pr create` (разбивка — `docs/plan.md`). Прямые пуши в `main` запрещены, `main` защищён (обязательные проверки CI `build`, `node`, `acceptance-ratchet`, `compose` — с H09, `acceptance` — с H20; одобрения не требуются — один аккаунт).
- Храповик: зелёные в `main` приёмочные тесты должны остаться зелёными; позеленели в PR — `./gradlew :app:test -Ptests=acceptance && pnpm acceptance:baseline` и закоммитить `ci/acceptance-baseline.json` в том же PR. Когда весь набор зелёный — `acceptance` становится обязательной проверкой.
- Описание PR: что сделано · затронутые D01–D08 · тесты (сначала красные, потом зелёные) · как проверить руками за пару минут · что не решено.
- Ревью — субагент со свежим контекстом, комментарии в PR (`gh api .../pulls/N/reviews`, `event: COMMENT`); на каждое — исправляющий коммит или ответ (`.../comments/{id}/replies`).
- Все обсуждения в PR должны быть закрыты (в защите включено `required_conversation_resolution`): ответил или исправил — отметить обсуждение решённым.
- Флейки-тест, мешающий храповику, — это дефект: исправить отдельным PR; убрать тест из базовой линии нельзя без «да» руководителя (это ослабление теста). PR, меняющие `.github/workflows/`, `tools/ci/` или убирающие тесты из `ci/acceptance-baseline.json`, ждут руководителя.
- Слияние только `gh pr merge --merge` (squash и rebase в репозитории отключены). Сам мержить можно только мелкие PR с зелёным CI и закрытым ревью; D01–D08, контракты, схема БД, безопасность — ждут руководителя. «СТОП» = PR готов, ссылку руководителю.

## Границы модулей `app` (`dev.exchangehub.app.*`)
Модуль → от чего может зависеть: `audit` → `common` · `identity` → `audit` · `tasks` → `identity`, `audit` · `dispatch` → `tasks`, `audit` · `inbound` → `tasks`, `audit` · `operator` → `tasks`, `dispatch`, `inbound`, `identity`, `audit` · `reconciliation` → `tasks`, `dispatch`, `identity`, `audit` · `demo` → `tasks`, `dispatch`, `identity`, `audit` (H21) (все — ещё `common`). `tasks` не знает о `dispatch`: outbox создаётся слушателем событий `tasks` в той же транзакции — синхронный `@EventListener`, **не** `@ApplicationModuleListener` (тот срабатывает после коммита и ломает D07). Применение внешнего сообщения (порядок по `sequence` + `processed_message`) — **одна** точка входа в публичном API модуля `tasks`, идемпотентная по `sequence`; её вызывают `inbound`, `dispatch`, `reconciliation` (ADR-0001, H06). Внутренние пакеты `internal` других модулей не импортировать. Проверяет `ModularityTest` (Spring Modulith `verify()`). `app` в main-коде не импортирует `dev.exchangehub.emulator`.

## Запреты
- Не выходить за папку проекта (кроме чтения транскриптов `$CLAUDE_CONFIG_DIR/projects/` для архива). Не трогать чужие папки, серверы, SSH.
- Не читать и не трогать `.claude/settings.local.json`; строку о нём в `.gitignore` не удалять.
- Временные файлы — только в scratchpad сессии или в игнорируемой папке внутри проекта (`build/`, `.worktrees/<имя>/build/`). Никаких относительных путей наружу (`../`) из worktree: из `.worktrees/<имя>` три уровня вверх — уже рабочий стол (инцидент 2026-12-22, H09).
- Не ставить программы глобально; всё через Gradle wrapper / pnpm в проекте.
- Не читать кеши инструментов вне проекта (`~/.gradle/caches`, `~/.m2`, глобальный store pnpm): API библиотек — по документации или через задачи Gradle проекта (повторилось дважды: 2026-12-21 и 2026-12-23).
- **Глобальные и системные настройки не трогать вообще** (`~/.gitconfig`, `git config --global`, `gh auth setup-git`, `npm config -g`, переменные окружения пользователя и т.п.). Нужно — спросить руководителя. Git-доступ к GitHub — только через локальный helper в `.git/config` (`!gh auth git-credential`), remote по HTTPS, не SSH. (Инцидент 2026-12-21, H03.)
- Не коммитить секреты, `.env`, личные данные. Секреты — только из окружения, `.env.example` в репозитории.
- Не выдумывать цифры (производительность, токены, стоимость, время).

## Журнал агентов
- Хуки → `agent-log/events.jsonl` (автоматически). При запуске субагента и в конце сессии — запись в `agent-log/annotations.json` (task, outcome, phase).
- Решения/ответы руководителя → `HUMAN_INTERVENTIONS.md`.
- Субагенты: не больше 3 параллельно, в `.worktrees/<имя>` на отдельных ветках, без пересечения файлов; сливает основная сессия после зелёных тестов. Параллельные worktree на одном PostgreSQL — каждому свой суффикс тестовых баз: `TEST_DB_SUFFIX=_<имя> ./gradlew ...` (по умолчанию пусто). Имена баз в коде не переименовывать.
