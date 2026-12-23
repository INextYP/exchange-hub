#!/usr/bin/env node
// Builds dist/agent-sessions.zip: sanitized copies of all Claude Code transcripts of this project (sessions +
// subagents, incl. worktrees), hook events, registry, stats, human interventions, README and a scrub report.
// Usage: node tools/agent-log/export.mjs [--out dist/agent-sessions.zip]
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { gitHead, gitRemoteUrl, isoLocal, readJson } from './lib.mjs';
import { collect } from './registry.mjs';
import { stripStats } from './analyze.mjs';
import { createSanitizer, defaultIdentity } from './sanitize.mjs';
import { loadIdentityHashes, loadPrivateWords, patterns as localPathPatterns, scanFiles } from '../ci/no-local-paths.mjs';
import { createZip } from './zip.mjs';

const SECRET_NAME = /(SECRET|TOKEN|PASSWORD|PASSWD|API_KEY|HMAC|PRIVATE_KEY|COOKIE)/i;

/** Secret values known locally: from .env files in the repo (never .env.example) and from the environment. */
export function collectSecretLiterals(repo, env = process.env) {
  const values = [];
  for (const f of fs.existsSync(repo) ? fs.readdirSync(repo) : []) {
    if (!/^\.env(\..+)?$/.test(f) || f === '.env.example') continue;
    for (const line of fs.readFileSync(path.join(repo, f), 'utf8').split(/\r?\n/)) {
      const m = /^\s*([A-Za-z0-9_]+)\s*=\s*["']?(.*?)["']?\s*$/.exec(line);
      if (m && SECRET_NAME.test(m[1]) && m[2]) values.push(m[2]);
    }
  }
  for (const [k, v] of Object.entries(env)) if (SECRET_NAME.test(k) && v && v.length >= 8) values.push(v);
  return values;
}

function readme({ repoUrl, head, generatedAt, dirty, counts, residuals, sessions, stats }) {
  return `# agent-sessions — архив метаданных агентских сессий

Сгенерирован: ${generatedAt}
Репозиторий: ${repoUrl ?? '(remote origin не настроен)'}
Итоговый коммит: ${head ?? '(нет коммитов)'}${dirty ? '\n\n**Внимание:** на момент сборки в рабочем дереве были незакоммиченные изменения.' : ''}

## Состав

| Путь | Что это | Источник |
|---|---|---|
| \`transcripts/<session_id>.jsonl\` | штатный транскрипт основной сессии Claude Code | \`<CLAUDE_CONFIG_DIR>/projects/<путь-репозитория>/\` |
| \`transcripts/<session_id>/subagents/agent-<id>.jsonl\` (+ \`.meta.json\`) | транскрипты субагентов (тип, модель, описание задачи в meta) | там же |
| \`events.jsonl\` | журнал хуков: SessionStart/End, UserPromptSubmit, PostToolUse(+Failure), SubagentStart/Stop, Stop(+Failure), PreCompact | \`tools/agent-log/hook.mjs\` |
| \`sessions.json\` | реестр сессий: id, parent_id, тип, инструмент и версия, модель, начало/конец с поясом, задача, исход, фаза, коммиты | \`tools/agent-log/registry.mjs\` + \`annotations.json\` |
| \`stats.json\` | токены по сессиям и моделям, вызовы инструментов, время; календарная длительность отдельно от суммы времени сессий; стоимость | вычислено из транскриптов |
| \`annotations.json\` | ручные поля реестра (задача, исход, фаза) по session_id | ведётся агентом |
| \`HUMAN_INTERVENTIONS.md\` | решения и правки человека | ведётся агентом |
| \`sanitize-report.json\` | что и сколько вычищено | \`tools/agent-log/sanitize.mjs\` |

## Как читать

1. \`sessions.json\` — точка входа. \`parent_id\` связывает субагента с основной сессией; \`commits\` — коммиты с трейлером \`Agent-Session: <id>\`.
2. Транскрипт сессии — JSONL, одна запись на строку. Поля \`type\` (\`user\`/\`assistant\`/\`attachment\`/…), \`timestamp\` (UTC), \`sessionId\`, \`message.model\`, \`message.usage\`, блоки \`tool_use\`/\`tool_result\` внутри \`message.content\`.
3. \`events.jsonl\` связан с транскриптами по \`session_id\`; время в событиях — локальное с поясом.
4. Сессий: ${sessions}. Токены и время: см. \`stats.json\` (стоимость: ${stats.cost === null ? 'недоступна — ' + stats.cost_note : stats.cost}).

## Ограничения

- Хуки подключены в первой сессии и действуют со следующей: первая сессия представлена только штатным транскриптом.
- Время «активной работы» — оценка по интервалам между записями транскрипта (паузы > 5 мин отброшены).
- Служебные файлы Claude Code (кеш tool-results, memory) в архив не входят.

## Очистка

Удалены/заменены: токены и ключи API, GitHub-токены, JWT, Bearer, cookies, значения секретов из локальных \`.env\` и переменных окружения (в т.ч. HMAC-секрет), значения полей учётной записи (accountUuid, organizationUuid, credential, email), email-адреса (кроме служебных доменов anthropic.com/example.*/noreply), пути домашней папки (→ \`<HOME>\`), имя пользователя Windows (→ \`<USER>\`), имя машины (→ \`<HOST>\`). UUID сессий, сообщений и вызовов не тронуты — связи сохранены.

Счётчики замен: ${JSON.stringify(counts)}
Повторная проверка готового архива на остатки: ${Object.keys(residuals).length ? 'НАЙДЕНО ' + JSON.stringify(residuals) : 'остатков не найдено'}
`;
}

export function buildArchive({ repo, configDir, identity = defaultIdentity(), env = process.env, out } = {}) {
  const head = gitHead(repo);
  let submittedAt = null;
  let dirty = false;
  try {
    submittedAt = execFileSync('git', ['show', '-s', '--format=%cI', 'HEAD'], { cwd: repo, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim() || null;
    dirty = execFileSync('git', ['status', '--porcelain'], { cwd: repo, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim().length > 0;
  } catch { /* no commits yet */ }
  const result = collect({ repo, configDir, submittedAt: submittedAt ?? isoLocal() });
  const s = createSanitizer({ identity, literals: collectSecretLiterals(repo, env) });
  const perFile = {};
  const entries = [];
  const addText = (name, text, jsonl = false) => {
    const before = JSON.stringify(s.counts);
    const clean = jsonl ? s.sanitizeJsonl(text) : s.sanitizeString(text);
    if (JSON.stringify(s.counts) !== before) perFile[name] = true;
    entries.push({ name, data: clean });
  };

  for (const t of result.transcripts) {
    const base = t.kind === 'subagent' ? `transcripts/${t.parentId}/subagents/agent-${t.id}` : `transcripts/${t.id}`;
    addText(`${base}.jsonl`, fs.readFileSync(t.file, 'utf8'), true);
    if (t.metaFile) addText(`${base}.meta.json`, fs.readFileSync(t.metaFile, 'utf8'), true);
  }
  const eventsFile = path.join(repo, 'agent-log', 'events.jsonl');
  addText('events.jsonl', fs.existsSync(eventsFile) ? fs.readFileSync(eventsFile, 'utf8') : '', true);
  addText('sessions.json', JSON.stringify({ generated_at: isoLocal(), sessions: stripStats(result.sessions) }, null, 2));
  addText('stats.json', JSON.stringify(result.stats, null, 2));
  addText('annotations.json', JSON.stringify(readJson(path.join(repo, 'agent-log', 'annotations.json'), {}), null, 2));
  const hi = path.join(repo, 'HUMAN_INTERVENTIONS.md');
  addText('HUMAN_INTERVENTIONS.md', fs.existsSync(hi) ? fs.readFileSync(hi, 'utf8') : '(нет файла)\n');

  const residuals = {};
  for (const e of entries) {
    for (const [k, v] of Object.entries(s.findResiduals(e.data))) residuals[k] = (residuals[k] || 0) + v;
  }
  const counts = { ...s.counts };
  const report = {
    generated_at: isoLocal(),
    head,
    replacements: counts,
    files_with_replacements: Object.keys(perFile),
    residuals_after_scrub: residuals,
    kept: 'UUID сессий/сообщений/вызовов инструментов, имена моделей, временные метки, имена инструментов',
  };
  entries.push({ name: 'sanitize-report.json', data: JSON.stringify(report, null, 2) });
  entries.push({
    name: 'README.md',
    data: s.sanitizeString(readme({
      repoUrl: gitRemoteUrl(repo), head, generatedAt: isoLocal(), dirty, counts, residuals,
      sessions: result.sessions.length, stats: result.stats,
    })),
  });
  const zip = createZip(entries);
  if (out) {
    fs.mkdirSync(path.dirname(out), { recursive: true });
    fs.writeFileSync(out, zip);
  }
  return { zip, entries, report, head, dirty, sessions: result.sessions.length };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const { repoRoot, claudeConfigDir } = await import('./lib.mjs');
  const repo = repoRoot();
  const i = process.argv.indexOf('--out');
  const out = path.resolve(repo, i > 0 ? process.argv[i + 1] : 'dist/agent-sessions.zip');
  const r = buildArchive({ repo, configDir: claudeConfigDir(), out });
  console.log(`archive: ${out} (${r.zip.length} bytes, ${r.entries.length} files, ${r.sessions} sessions)`);
  console.log(`head: ${r.head}${r.dirty ? ' (working tree dirty!)' : ''}`);
  console.log(`replacements: ${JSON.stringify(r.report.replacements)}`);
  if (Object.keys(r.report.residuals_after_scrub).length) {
    console.error(`RESIDUAL SECRETS FOUND: ${JSON.stringify(r.report.residuals_after_scrub)}`);
    process.exit(1);
  }
  console.log('residual check: clean');
  // H34: without the local word list the checks below would pass vacuously (fresh clone, worktree): stop instead
  const words = loadPrivateWords();
  if (!words.length) {
    console.error('private-words.local.txt is missing or empty in this checkout: private words were neither scrubbed nor checked');
    process.exit(1);
  }
  // H33/H34: the same patterns, hashed names and private words as the CI check of tracked files, plus this machine's names
  const id = defaultIdentity();
  const textEntries = r.entries.filter((e) => !/\.(png|zip)$/i.test(e.name))
    .map((e) => ({ name: e.name, text: Buffer.isBuffer(e.data) ? e.data.toString('utf8') : String(e.data) }));
  const leaks = scanFiles(textEntries, localPathPatterns({ username: id.username, hostname: id.hostname }),
    loadIdentityHashes(), words);
  if (leaks.length) {
    for (const l of leaks.slice(0, 50)) console.error(`${l.file}:${l.line} → ${l.pattern}`);
    console.error(`LOCAL PATHS OR MACHINE NAMES IN THE ARCHIVE: ${leaks.length}`);
    process.exit(1);
  }
  console.log('local path check: clean');
}
