#!/usr/bin/env node
// Claude Code hook: appends one JSON line per event to agent-log/events.jsonl.
// Records metadata only: never file contents, prompts, tool inputs/outputs or secrets.
// Must never block the agent: always exits 0, swallows all errors.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { isoLocal, encodeProjectPath } from './lib.mjs';

/**
 * Paths are stored relative to known roots so the log carries no home-directory paths:
 * project paths as "$PROJECT/...", transcripts as "$CLAUDE_CONFIG_DIR/projects/$PROJECT_ENC[--worktrees-x]/...".
 * The encoded project folder name (it embeds the home path) is replaced by "$PROJECT_ENC".
 */
export function relPath(p, roots = defaultRoots()) {
  if (typeof p !== 'string' || !p) return p ?? null;
  const norm = (x) => x.replace(/\\/g, '/').replace(/\/+$/, '');
  let np = norm(p);
  const project = roots.find(([l]) => l === '$PROJECT')?.[1];
  for (const [label, root] of roots) {
    if (!root) continue;
    const nr = norm(root);
    if (np.toLowerCase() === nr.toLowerCase()) { np = label; break; }
    if (np.toLowerCase().startsWith(nr.toLowerCase() + '/')) { np = label + np.slice(nr.length); break; }
  }
  if (project) {
    const enc = encodeProjectPath(project);
    np = np.replace(new RegExp(enc.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'gi'), '$$PROJECT_ENC');
  }
  return np;
}

function defaultRoots() {
  const here = path.dirname(fileURLToPath(import.meta.url));
  return [
    ['$CLAUDE_CONFIG_DIR', process.env.CLAUDE_CONFIG_DIR],
    ['$PROJECT', process.env.CLAUDE_PROJECT_DIR || path.resolve(here, '..', '..')],
  ];
}

export function buildEvent(input, now = new Date(), roots = defaultRoots()) {
  const ev = {
    ts: isoLocal(now),
    session_id: input.session_id ?? null,
    event: input.hook_event_name ?? null,
    cwd: relPath(input.cwd, roots),
    transcript_path: relPath(input.transcript_path, roots),
  };
  if (input.agent_id) ev.agent_id = input.agent_id;
  if (input.agent_type) ev.agent_type = input.agent_type;
  if (input.permission_mode) ev.permission_mode = input.permission_mode;
  switch (input.hook_event_name) {
    case 'SessionStart':
      ev.source = input.source ?? null;
      if (input.model) ev.model = typeof input.model === 'string' ? input.model : (input.model.id ?? null);
      break;
    case 'SessionEnd':
      ev.reason = input.reason ?? null;
      break;
    case 'UserPromptSubmit':
      // length only, never the prompt text
      ev.prompt_chars = typeof input.prompt === 'string' ? input.prompt.length : null;
      break;
    case 'PostToolUse':
      ev.tool_name = input.tool_name ?? null;
      ev.tool_use_id = input.tool_use_id ?? null;
      ev.success = true;
      if (input.duration_ms != null) ev.duration_ms = input.duration_ms;
      break;
    case 'PostToolUseFailure':
      ev.tool_name = input.tool_name ?? null;
      ev.tool_use_id = input.tool_use_id ?? null;
      ev.success = false;
      ev.is_interrupt = input.is_interrupt ?? false;
      if (input.duration_ms != null) ev.duration_ms = input.duration_ms;
      break;
    case 'SubagentStart':
      break;
    case 'SubagentStop':
      ev.agent_transcript_path = relPath(input.agent_transcript_path, roots);
      break;
    case 'Stop':
    case 'StopFailure':
      ev.stop_hook_active = input.stop_hook_active ?? null;
      break;
    case 'PreCompact':
    case 'PostCompact':
      ev.trigger = input.trigger ?? null;
      break;
    default:
      break;
  }
  return ev;
}

export function logFile() {
  const here = path.dirname(fileURLToPath(import.meta.url));
  // CLAUDE_PROJECT_DIR stays fixed to the main checkout even inside worktrees.
  const root = process.env.CLAUDE_PROJECT_DIR || path.resolve(here, '..', '..');
  return path.join(root, 'agent-log', 'events.jsonl');
}

async function main() {
  let raw = '';
  for await (const chunk of process.stdin) raw += chunk;
  let input = {};
  try { input = JSON.parse(raw || '{}'); } catch { input = { hook_event_name: 'unparsed-hook-input' }; }
  const file = logFile();
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.appendFileSync(file, JSON.stringify(buildEvent(input)) + '\n', 'utf8');
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch(() => {}).finally(() => process.exit(0));
}
