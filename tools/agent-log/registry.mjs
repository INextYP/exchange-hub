#!/usr/bin/env node
// Builds agent-log/sessions.json and agent-log/stats.json from Claude Code transcripts + hook events + annotations.
// Usage: node tools/agent-log/registry.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  claudeConfigDir, repoRoot, findProjectDirs, listTranscripts, commitsBySession, readT0, readJson, isoLocal,
} from './lib.mjs';
import { buildSessions, buildStats, stripStats, readEvents } from './analyze.mjs';

export function collect({ repo = repoRoot(), configDir = claudeConfigDir(), submittedAt } = {}) {
  const projectDirs = findProjectDirs(configDir, repo);
  const transcripts = listTranscripts(projectDirs);
  const events = readEvents(path.join(repo, 'agent-log', 'events.jsonl'));
  const annotations = readJson(path.join(repo, 'agent-log', 'annotations.json'), {});
  const sessions = buildSessions(transcripts, events, annotations.sessions || {}, commitsBySession(repo));
  const stats = buildStats(sessions, { t0: readT0(repo), submittedAt: submittedAt ?? isoLocal() });
  return { repo, projectDirs, transcripts, events, sessions, stats };
}

export function writeRegistry(result) {
  const dir = path.join(result.repo, 'agent-log');
  fs.mkdirSync(dir, { recursive: true });
  const registry = {
    generated_at: isoLocal(),
    source: 'Claude Code JSONL transcripts (<CLAUDE_CONFIG_DIR>/projects/<encoded-repo-path>[--worktrees-*]/) + agent-log/events.jsonl + agent-log/annotations.json',
    sessions: stripStats(result.sessions),
  };
  fs.writeFileSync(path.join(dir, 'sessions.json'), JSON.stringify(registry, null, 2) + '\n', 'utf8');
  fs.writeFileSync(path.join(dir, 'stats.json'), JSON.stringify(result.stats, null, 2) + '\n', 'utf8');
  return registry;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const r = collect();
  const reg = writeRegistry(r);
  console.log(`project dirs: ${r.projectDirs.length}, sessions: ${reg.sessions.length}, events: ${r.events.length}`);
  for (const s of reg.sessions) console.log(`${s.type.padEnd(9)} ${s.id} ${s.model ?? '-'} ${s.start} → ${s.end} commits=${s.commits.length}`);
}
