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
- Сгенерированный клиент `web/src/api/generated/` руками не правится.
- Коммиты: маленькие, Conventional Commits, английский, трейлеры `Agent-Session: <session_id>` и `Co-Authored-By`.
- «Готово» — только после запуска проверки и просмотра результата. Большие логи сжимать до «файл:строка → ошибка».
- Ошибка повторилась дважды → правило сюда или автоматическая проверка.

## Границы модулей `app` (`dev.exchangehub.app.*`)
`tasks` ← `identity`, `common` · `dispatch` ← `tasks` · `inbound` ← `tasks` · `operator` ← `tasks`, `dispatch`, `inbound`, `identity` · `reconciliation` ← `tasks`, `dispatch`, `identity` · `audit` ← `tasks` (события), `identity` · `demo` ← `dispatch` · `identity` ← `common`. Внутренние пакеты `internal` других модулей не импортировать. Проверяет `ModularityTest` (Spring Modulith `verify()`). `app` в main-коде не импортирует `dev.exchangehub.emulator`.

## Запреты
- Не выходить за папку проекта (кроме чтения транскриптов `$CLAUDE_CONFIG_DIR/projects/` для архива). Не трогать чужие папки, серверы, SSH.
- Не читать и не трогать `.claude/settings.local.json`; строку о нём в `.gitignore` не удалять.
- Не ставить программы глобально; всё через Gradle wrapper / pnpm в проекте.
- **Глобальные и системные настройки не трогать вообще** (`~/.gitconfig`, `git config --global`, `gh auth setup-git`, `npm config -g`, переменные окружения пользователя и т.п.). Нужно — спросить руководителя. Git-доступ к GitHub — только через локальный helper в `.git/config` (`!gh auth git-credential`), remote по HTTPS, не SSH. (Инцидент 2026-12-21, H03.)
- Не коммитить секреты, `.env`, личные данные. Секреты — только из окружения, `.env.example` в репозитории.
- Не выдумывать цифры (производительность, токены, стоимость, время).

## Журнал агентов
- Хуки → `agent-log/events.jsonl` (автоматически). При запуске субагента и в конце сессии — запись в `agent-log/annotations.json` (task, outcome, phase).
- Решения/ответы руководителя → `HUMAN_INTERVENTIONS.md`.
- Субагенты: не больше 3 параллельно, в `.worktrees/<имя>` на отдельных ветках, без пересечения файлов; сливает основная сессия после зелёных тестов.
