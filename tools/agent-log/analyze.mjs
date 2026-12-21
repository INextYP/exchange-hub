// Derives per-session facts from Claude Code JSONL transcripts and hook events.
import fs from 'node:fs';
import { isoLocal, readJsonl, readJson } from './lib.mjs';

/** Idle gaps longer than this are not counted as active time. */
export const ACTIVE_GAP_MS = 5 * 60 * 1000;

const emptyUsage = () => ({ input_tokens: 0, output_tokens: 0, cache_creation_input_tokens: 0, cache_read_input_tokens: 0 });

function addUsage(acc, u) {
  acc.input_tokens += u.input_tokens || 0;
  acc.output_tokens += u.output_tokens || 0;
  acc.cache_creation_input_tokens += u.cache_creation_input_tokens || 0;
  acc.cache_read_input_tokens += u.cache_read_input_tokens || 0;
}

/**
 * Analyzes one transcript's records.
 * Assistant messages may be split over several JSONL lines sharing message.id with identical usage,
 * so usage is counted once per message.id (falls back to requestId, then uuid).
 */
export function analyzeRecords(records) {
  const timestamps = [];
  const versions = new Set();
  const models = new Set();
  const usageByModel = {};
  const total = emptyUsage();
  const seenMsg = new Set();
  const toolUseIds = new Set();
  const toolCallsByName = {};
  let apiErrors = 0;
  let userPrompts = 0;
  let assistantMessages = 0;
  const fallbackTimestamps = [];
  for (const r of records) {
    if (r.timestamp) {
      const t = Date.parse(r.timestamp);
      // Only conversation records define the session's time span: subagent transcripts start with an
      // 'attachment' record carrying the parent session's start time.
      if (!Number.isNaN(t)) (r.type === 'user' || r.type === 'assistant' ? timestamps : fallbackTimestamps).push(t);
    }
    if (r.version) versions.add(r.version);
    if (r.type === 'user' && !r.isMeta && typeof r.message?.content === 'string') userPrompts++;
    if (r.type !== 'assistant' || !r.message) continue;
    if (r.isApiErrorMessage || r.error) apiErrors++;
    const model = r.message.model;
    const key = r.message.id || r.requestId || r.uuid;
    for (const block of Array.isArray(r.message.content) ? r.message.content : []) {
      if (block?.type === 'tool_use' && block.id && !toolUseIds.has(block.id)) {
        toolUseIds.add(block.id);
        toolCallsByName[block.name] = (toolCallsByName[block.name] || 0) + 1;
      }
    }
    if (seenMsg.has(key)) continue;
    seenMsg.add(key);
    if (!model || model === '<synthetic>') continue;
    assistantMessages++;
    models.add(model);
    if (r.message.usage) {
      usageByModel[model] ??= emptyUsage();
      addUsage(usageByModel[model], r.message.usage);
      addUsage(total, r.message.usage);
    }
  }
  if (timestamps.length === 0) timestamps.push(...fallbackTimestamps);
  timestamps.sort((a, b) => a - b);
  let activeMs = 0;
  for (let i = 1; i < timestamps.length; i++) {
    const gap = timestamps[i] - timestamps[i - 1];
    if (gap <= ACTIVE_GAP_MS) activeMs += gap;
  }
  const start = timestamps[0] ?? null;
  const end = timestamps.at(-1) ?? null;
  return {
    start: start != null ? isoLocal(new Date(start)) : null,
    end: end != null ? isoLocal(new Date(end)) : null,
    wall_ms: start != null ? end - start : 0,
    active_ms: activeMs,
    versions: [...versions],
    models: [...models],
    usage: total,
    usage_by_model: usageByModel,
    tool_calls: toolUseIds.size,
    tool_calls_by_name: toolCallsByName,
    user_prompts: userPrompts,
    assistant_messages: assistantMessages,
    api_errors: apiErrors,
  };
}

/** Builds registry entries. events: parsed events.jsonl; annotations: { [id]: {task,outcome,phase,type?} } */
export function buildSessions(transcripts, events, annotations, commitsMap) {
  const eventsBySession = new Map();
  for (const e of events) {
    if (!e.session_id) continue;
    if (!eventsBySession.has(e.session_id)) eventsBySession.set(e.session_id, []);
    eventsBySession.get(e.session_id).push(e);
  }
  const sessions = [];
  for (const t of transcripts) {
    const a = analyzeRecords(readJsonl(t.file));
    const meta = t.metaFile ? readJson(t.metaFile, {}) : {};
    const ann = annotations[t.id] || {};
    const evs = t.kind === 'session' ? (eventsBySession.get(t.id) || []) : [];
    let type = t.kind === 'subagent' ? 'subagent' : 'main';
    const starts = evs.filter((e) => e.event === 'SessionStart').map((e) => e.source);
    if (type === 'main' && starts.some((s) => s === 'resume' || s === 'fork')) type = 'restart';
    if (a.assistant_messages === 0 || evs.some((e) => e.event === 'StopFailure')) type = 'failed';
    if (ann.type) type = ann.type;
    const models = a.models.length ? a.models : (meta.model ? [meta.model] : []);
    sessions.push({
      id: t.id,
      parent_id: t.parentId,
      type,
      tool: 'Claude Code',
      tool_version: a.versions.join(', ') || null,
      model: models.join(', ') || null,
      agent_type: meta.agentType ?? null,
      description: meta.description ?? null,
      start: a.start,
      end: a.end,
      task: ann.task ?? meta.description ?? null,
      outcome: ann.outcome ?? null,
      phase: ann.phase ?? null,
      commits: (commitsMap.get(t.id) || []).map((c) => c.hash),
      transcript: t.kind === 'subagent' ? `transcripts/${t.parentId}/subagents/agent-${t.id}.jsonl` : `transcripts/${t.id}.jsonl`,
      hook_events: evs.length,
      session_start_sources: starts,
      _stats: a,
    });
  }
  sessions.sort((x, y) => String(x.start).localeCompare(String(y.start)));
  return sessions;
}

export function buildStats(sessions, { t0, submittedAt }) {
  const byModel = {};
  const total = emptyUsage();
  let toolCalls = 0;
  let wall = 0;
  let active = 0;
  const per = sessions.map((s) => {
    const a = s._stats;
    for (const [m, u] of Object.entries(a.usage_by_model)) {
      byModel[m] ??= emptyUsage();
      addUsage(byModel[m], u);
    }
    addUsage(total, a.usage);
    toolCalls += a.tool_calls;
    wall += a.wall_ms;
    active += a.active_ms;
    return {
      id: s.id, parent_id: s.parent_id, type: s.type, model: s.model,
      usage: a.usage, usage_by_model: a.usage_by_model,
      tool_calls: a.tool_calls, tool_calls_by_name: a.tool_calls_by_name,
      user_prompts: a.user_prompts, assistant_messages: a.assistant_messages, api_errors: a.api_errors,
      wall_seconds: Math.round(a.wall_ms / 1000), active_seconds: Math.round(a.active_ms / 1000),
    };
  });
  const calendarSeconds = t0 && submittedAt ? Math.round((Date.parse(submittedAt) - Date.parse(t0)) / 1000) : null;
  return {
    generated_at: isoLocal(),
    t0,
    submitted_at: submittedAt,
    calendar_duration_seconds: calendarSeconds,
    calendar_duration_note: 'T0 (PROGRESS.md, первая строка) → время итогового коммита',
    sessions_wall_time_sum_seconds: Math.round(wall / 1000),
    sessions_wall_time_note: 'сумма (конец − начало) по всем сессиям и субагентам; параллельные сессии суммируются, поэтому может превышать календарную длительность',
    sessions_active_time_sum_seconds: Math.round(active / 1000),
    sessions_active_time_note: `сумма интервалов между соседними записями транскрипта, паузы длиннее ${ACTIVE_GAP_MS / 60000} мин не учитываются`,
    tokens_total: total,
    tokens_by_model: byModel,
    tokens_note: 'из поля message.usage транскриптов, по одному разу на message.id; cache_* — входные токены из кеша/в кеш',
    tool_calls_total: toolCalls,
    sessions_count: sessions.length,
    cost: null,
    currency: null,
    cost_note: 'подписка Claude, стоимость за токены недоступна',
    cost_estimate: null,
    cost_estimate_note: 'оценка по публичным ценам API не приводится: цены для использованных моделей не сверены по официальному источнику на дату работы',
    sessions: per,
  };
}

export function stripStats(sessions) {
  return sessions.map(({ _stats, ...rest }) => rest);
}

export function readEvents(file) {
  return fs.existsSync(file) ? readJsonl(file).filter((e) => !e.__unparsed) : [];
}
