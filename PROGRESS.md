T0: 2026-12-21T14:44:23+03:00 | Срок: 2026-12-24T14:44:23+03:00 (T0+72ч) | Цель сдачи: 2026-12-24T06:44:23+03:00 (T0+64ч)

# PROGRESS

Единственный источник состояния между сессиями. Новая сессия: прочитать `CLAUDE.md`, `PROGRESS.md`, `docs/spec.md`.

## Текущая фаза

СТОП 1 пройден 2026-12-21 15:26 (H03). **Фаза 2** — каркас и красные приёмочные тесты.

## Сделано

- 2026-12-21 14:44 — T0 записан. Задание `docs/assignment.md` и `PROMPT.md` прочитаны.
- Раздел 1. Документация Claude Code сверена через WebFetch (субагент web-fetch); раскладка транскриптов подтверждена на диске (`agent-log/README.md`). Хуки в `.claude/settings.json` → `tools/agent-log/hook.mjs` → `agent-log/events.jsonl` (подхватились на лету уже в первой сессии). `registry.mjs`, `export.mjs` (+ `sanitize.mjs`, `zip.mjs`), 13 тестов `node --test` зелёные; пробный экспорт на реальных транскриптах — повторная проверка на секреты чистая. Коммит 639636d.
- Раздел 2. `scripts/preflight` (+ `.cmd`, `.mjs`): java 25.0.5.1, node 24.18, pnpm 11.25, git 2.55, gh 2.96 (INextYP), psql 17.6, PG 5434 доступен, Docker нет → режим тестов «внешний PostgreSQL». start.spring.io: Boot 4.2.1 по умолчанию, Modulith [4.0.0, 4.3.0-M1). Коммит ce139e6.
- Фаза 1. `docs/spec.md`, `docs/decisions.md`, `contracts/{app,emulator}.openapi.yaml` (redocly lint зелёный), `docs/adr/0001–0008`, `docs/questions-to-company.md` (Q01–Q15), `docs/plan.md`, `CLAUDE.md`. Коммиты 5f2665f…5d6a28f.
- Независимое ревью фазы 1 (субагент, Opus, свежий контекст): 2 BLOCKER, 12 MAJOR, 24 MINOR — все приняты и исправлены: спека v1.1, контракты, ADR, decisions. `docs/reviews/phase-1-spec-review.md`, ответ — `docs/reviews/phase-1-response.md`.
- Реестр: исправлен расчёт начала сессии субагента (первая запись — вложение со временем родителя), тест добавлен.
- Репозиторий: https://github.com/INextYP/exchange-hub (публичный), remote переключён на HTTPS.

## Дальше (после «да» на СТОП 1)

1. Фаза 2: каркас со start.spring.io (app, emulator) + web; Flyway-схемы; тестовая инфраструктура (2 контекста, MutableClock, TEST_DB_URL/Testcontainers); `docs/scenarios.md`; красные приёмочные тесты; CI.

## Инциденты

- 2026-12-21 15:04 (по журналу хуков) — при переключении remote на HTTPS агент вызвал `gh auth setup-git`, который пишет в **глобальный** `~/.gitconfig` (`credential.https://github.com.helper` и `credential.https://gist.github.com.helper` = gh). Были ли эти строки там раньше — неизвестно (агент не проверил до вызова). Не откатывал сам, чтобы не сломать возможно существовавшую настройку; вынесено руководителю. В проекте добавлен локальный helper в `.git/config`, так что глобальный не нужен.
  - **Откат 2026-12-21 15:26** (с разрешения руководителя, H03: до T0 глобального файла не было): перед удалением просмотрено содержимое — файл создан в 15:04 и содержал только две секции `credential` от gh; файл удалён целиком (`rm ~/.gitconfig`). Проверка: `git config --global --list` → «unable to read config file» (файла нет); `git config --show-origin --get-all credential.https://github.com.helper` → только `file:.git/config`; `GIT_TRACE=1 git push` после коммита — helper `gh auth git-credential` вызван из локального конфига, push прошёл (см. коммит с этим текстом в origin/main).
  - Правило: глобальные настройки не трогать вообще (`CLAUDE.md`, раздел «Запреты»).

## Открытые вопросы

- Q01–Q15 переданы руководителю для пересылки; до ответа — допущения по умолчанию. Когда ответы придут: внести в `docs/questions-to-company.md`, `HUMAN_INTERVENTIONS.md`, проверить затронутое.

## Сессии

| session_id | модель | роль |
|---|---|---|
| 99cfbc45-6752-4916-bd65-3faa83e635a8 | claude-opus-5-5 | основная, разделы 1–2, фаза 1 |
| ac6a8b8d7f19348db | claude-haiku-5-5 | субагент web-fetch (встроенный тип агента сам выбирает Haiku; модель не задавалась): сверка документации хуков |
| ac6ea05ef2ffea95f | claude-opus-5-5 | субагент general-purpose: независимое ревью фазы 1 |
