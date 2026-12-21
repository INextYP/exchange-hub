// Shared helpers for agent-log tools. No external dependencies (Node >= 22).
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

/** ISO-8601 timestamp in local time with explicit UTC offset, e.g. 2026-12-21T14:44:23.123+03:00 */
export function isoLocal(input = new Date()) {
  const d = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(d.getTime())) return null;
  const p = (n, w = 2) => String(Math.trunc(Math.abs(n))).padStart(w, '0');
  const off = -d.getTimezoneOffset();
  const sign = off >= 0 ? '+' : '-';
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}.${p(d.getMilliseconds(), 3)}${sign}${p(off / 60)}:${p(off % 60)}`;
}

/** Claude Code encodes a project cwd into a folder name by replacing every non-alphanumeric char with '-'. */
export function encodeProjectPath(p) {
  return p.replace(/[^A-Za-z0-9]/g, '-');
}

export function claudeConfigDir() {
  return process.env.CLAUDE_CONFIG_DIR || path.join(os.homedir(), '.claude');
}

/** Main repository root (worktree-aware: resolves to the main checkout, not the worktree). */
export function repoRoot(start = path.dirname(fileURLToPath(import.meta.url))) {
  try {
    const common = execFileSync('git', ['rev-parse', '--path-format=absolute', '--git-common-dir'], {
      cwd: start, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
    }).trim();
    return path.resolve(path.dirname(common));
  } catch {
    return path.resolve(start, '..', '..');
  }
}

/**
 * Project transcript folders for this repo: every folder in <config>/projects whose name equals the encoded
 * repo path, or is a worktree inside it: .worktrees/<x> -> <repo>--worktrees-<x>, .claude/worktrees/<x> ->
 * <repo>--claude-worktrees-<x>. Siblings such as "<repo>-check" are deliberately NOT matched (ambiguous encoding).
 */
export function findProjectDirs(configDir, repoPath) {
  const base = path.join(configDir, 'projects');
  if (!fs.existsSync(base)) return [];
  const prefix = encodeProjectPath(repoPath);
  return fs.readdirSync(base, { withFileTypes: true })
    .filter((e) => e.isDirectory())
    .filter((e) => e.name.toLowerCase() === prefix.toLowerCase()
      || (e.name.toLowerCase().startsWith(prefix.toLowerCase() + '-')
        && /^(--worktrees-|--claude-worktrees-)/.test(e.name.slice(prefix.length))))
    .map((e) => path.join(base, e.name));
}

export function readJsonl(file) {
  if (!fs.existsSync(file)) return [];
  const out = [];
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    if (!line.trim()) continue;
    try { out.push(JSON.parse(line)); } catch { out.push({ __unparsed: true, raw: line }); }
  }
  return out;
}

/**
 * Lists transcripts: [{ kind: 'session'|'subagent', id, parentId, file, metaFile, projectDir }]
 * Layout (verified on disk, Claude Code 2.1.353):
 *   <projectDir>/<sessionId>.jsonl
 *   <projectDir>/<sessionId>/subagents/agent-<agentId>.jsonl (+ .meta.json)
 */
export function listTranscripts(projectDirs) {
  const out = [];
  for (const dir of projectDirs) {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      if (e.isFile() && e.name.endsWith('.jsonl')) {
        const id = e.name.slice(0, -'.jsonl'.length);
        out.push({ kind: 'session', id, parentId: null, file: path.join(dir, e.name), metaFile: null, projectDir: dir });
        const subDir = path.join(dir, id, 'subagents');
        if (fs.existsSync(subDir)) {
          for (const s of fs.readdirSync(subDir)) {
            const m = /^agent-(.+)\.jsonl$/.exec(s);
            if (!m) continue;
            const meta = path.join(subDir, `agent-${m[1]}.meta.json`);
            out.push({
              kind: 'subagent', id: m[1], parentId: id, file: path.join(subDir, s),
              metaFile: fs.existsSync(meta) ? meta : null, projectDir: dir,
            });
          }
        }
      }
    }
  }
  return out;
}

/** Commits grouped by Agent-Session trailer value. */
export function commitsBySession(repoPath) {
  const map = new Map();
  let raw = '';
  try {
    raw = execFileSync('git', ['log', '--all', '--format=%H%x1f%cI%x1f%s%x1f%(trailers:key=Agent-Session,valueonly,separator=%x2c)%x1e'], {
      cwd: repoPath, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
    });
  } catch { return map; }
  for (const rec of raw.split('\x1e')) {
    const [hash, date, subject, trailers] = rec.trim().split('\x1f');
    if (!hash) continue;
    for (const sid of (trailers || '').split(',').map((s) => s.trim()).filter(Boolean)) {
      if (!map.has(sid)) map.set(sid, []);
      map.get(sid).push({ hash, date, subject });
    }
  }
  return map;
}

export function gitHead(repoPath) {
  try {
    return execFileSync('git', ['rev-parse', 'HEAD'], { cwd: repoPath, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch { return null; }
}

export function gitRemoteUrl(repoPath) {
  try {
    return execFileSync('git', ['remote', 'get-url', 'origin'], { cwd: repoPath, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch { return null; }
}

/** Reads T0 from the first line of PROGRESS.md ("T0: <iso> | ..."). */
export function readT0(repoPath) {
  const f = path.join(repoPath, 'PROGRESS.md');
  if (!fs.existsSync(f)) return null;
  const m = /^T0:\s*(\S+)/.exec(fs.readFileSync(f, 'utf8'));
  return m ? m[1] : null;
}

export function readJson(file, fallback) {
  try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch { return fallback; }
}
