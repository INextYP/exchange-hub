# agent-log — журнал агентских сессий

Собирается с первой минуты работы (T0 = 2026-12-21T14:44:23+03:00, см. `PROGRESS.md`).

## Источники (сверено 2026-12-21)

Документация: <https://code.claude.com/docs/en/hooks>, <https://code.claude.com/docs/en/settings>, <https://code.claude.com/docs/en/sub-agents> (прочитана субагентом `web-fetch`, сессия `ac6a8b8d7f19348db`). Раскладка файлов проверена на диске, Claude Code 2.1.353:

| Что | Где |
|---|---|
| Транскрипт основной сессии | `$CLAUDE_CONFIG_DIR/projects/<закодированный путь репозитория>/<session_id>.jsonl` |
| Транскрипт субагента | `.../<session_id>/subagents/agent-<agentId>.jsonl` + `agent-<agentId>.meta.json` (тип агента, модель, описание задачи) |
| Сессии в worktree | отдельные папки `.../projects/<закодированный путь>--worktrees-<имя>/` |

Кодирование пути: каждый не буквенно-цифровой символ → `-` (`C:\...\exchange-hub` → `C--...-exchange-hub`). `CLAUDE_CONFIG_DIR` переносит всю эту структуру из `~/.claude` (в этом окружении он задан).

Папка `...-exchange-hub-check` (проверка окружения человеком до T0) к проекту не относится и не собирается: сопоставляются только папка репозитория и его worktree (`--worktrees-*`, `--claude-worktrees-*`).

## Файлы

| Файл | Что | Кто пишет |
|---|---|---|
| `events.jsonl` | одна строка на событие хука: `ts` (локальное время с поясом), `session_id`, `event`, `cwd`, `transcript_path`, `tool_name`, `success`, `agent_id`/`agent_type`, `source`/`reason`/`trigger` | `tools/agent-log/hook.mjs` (хуки в `.claude/settings.json`) |
| `annotations.json` | поля, которых нет в журналах: задача, исход, фаза (и тип, если надо переопределить) | агент руками: в конце сессии и при запуске субагента |
| `sessions.json` | реестр сессий | `node tools/agent-log/registry.mjs` |
| `stats.json` | токены, вызовы инструментов, время | `node tools/agent-log/registry.mjs` |

Хук пишет только метаданные: не содержимое файлов, не текст промтов (только длину), не ввод/вывод инструментов. Пути хранятся относительно `$PROJECT` и `$CLAUDE_CONFIG_DIR`, закодированное имя папки проекта заменяется на `$PROJECT_ENC` — домашняя папка в журнал не попадает. Хук всегда завершается с кодом 0 и не может заблокировать агента.

Хуки: `SessionStart`, `SessionEnd`, `UserPromptSubmit`, `PostToolUse`, `PostToolUseFailure`, `SubagentStart`, `SubagentStop`, `Stop`, `StopFailure`, `PreCompact`.

## Первая сессия

Хуки подключены во время первой сессии `99cfbc45-6752-4916-bd65-3faa83e635a8`. Ожидалось, что они заработают со следующей сессии; фактически Claude Code подхватил `.claude/settings.json` на лету, и события `PostToolUse` пишутся с 14:47:47 (+03:00). Событий `SessionStart` и `UserPromptSubmit` у первой сессии нет; до 14:47 она есть только в штатном транскрипте (он полный).

Первые ~15 строк `events.jsonl` записаны ранней версией хука с абсолютными путями; они один раз переписаны той же функцией `relPath` (меняются только поля путей, остальное не тронуто).

## Типы сессий в реестре

- `main` — основная сессия; `subagent` — транскрипт в `subagents/`, `parent_id` = основная сессия;
- `restart` — у сессии есть `SessionStart` с `source` = `resume`/`fork`;
- `failed` — нет ни одного ответа модели или было событие `StopFailure`;
- ручное переопределение — `annotations.json` → `type`.

Коммиты привязываются по трейлеру `Agent-Session: <session_id>`.

## Сборка архива

```
node tools/agent-log/export.mjs            # → dist/agent-sessions.zip
node --test "tools/agent-log/test/*.test.mjs"
```

Экспорт чистит секреты и личные данные (см. `sanitize.mjs`), пишет `sanitize-report.json` и повторно проверяет готовое содержимое; если что-то осталось, завершается с кодом 1.
