// Fails when a tracked file (or an archive entry) contains a local path or the machine's identity (H33).
// The machine and user names cannot be written into the repository without leaking them, so the fixed patterns cover
// paths, and the names of the machine that runs the check are added at run time (locally, and for the session archive).
//
//   node tools/ci/no-local-paths.mjs            # scans `git ls-files`
//   node tools/ci/no-local-paths.mjs --no-identity   # the fixed patterns, the hashed names and private words (what CI checks)
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

/** Files that contain made-up local paths or the patterns on purpose (agent-log sanitizer tests, this check and its test). */
export const ALLOWED = [/^tools\/agent-log\/test\//, /^tools\/ci\/test\/no-local-paths\.test\.mjs$/, /^tools\/ci\/no-local-paths\.mjs$/];

const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** @param {{username?:string, hostname?:string}} [identity] names of the machine running the check */
export function patterns(identity = {}) {
  const p = [
    { name: 'windows path C:/Users', re: /[A-Za-z]:[\\/]+Users[\\/]/i },
    { name: 'git-bash path /c/Users', re: /(^|[^A-Za-z0-9])\/[a-z]\/Users\//i },
    { name: 'windows path \\Users\\', re: /\\Users\\/i },
    { name: 'encoded project path C--Users-', re: /\b[A-Za-z]--Users-/ },
  ];
  if (identity.username && identity.username.length >= 3) {
    p.push({ name: 'user name', re: new RegExp(escapeRe(identity.username), 'i') });
  }
  if (identity.hostname && identity.hostname.length >= 4) {
    p.push({ name: 'machine name', re: new RegExp(`\\b${escapeRe(identity.hostname)}\\b`, 'i') });
  }
  return p;
}

const sha256 = (s) => createHash('sha256').update(s.toLowerCase()).digest('hex');

/** Hashes of the development machine's names (`identity-hashes.json`): found in CI without writing the names down. */
export function loadIdentityHashes(file = path.join(path.dirname(fileURLToPath(import.meta.url)), 'identity-hashes.json')) {
  return fs.existsSync(file) ? new Set(JSON.parse(fs.readFileSync(file, 'utf8')).sha256) : new Set();
}

/**
 * H34: private words (names, folder names) are found anywhere and in any case, also inside other words and split from a
 * path by a line wrap. Only {len, head, sha256} is stored: the length, the first two lower-case letters (to keep the scan
 * fast) and the SHA-256 of the lower-cased word, so the words themselves are not written into the repository.
 * New entries: `node tools/ci/hash-private-words.mjs` reads words from stdin.
 */
export function privateWordEntry(word) {
  const w = word.toLowerCase();
  return { len: w.length, head: w.slice(0, 2), sha256: sha256(w) };
}

export function loadPrivateWords(file = path.join(path.dirname(fileURLToPath(import.meta.url)), 'identity-hashes.json')) {
  return fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')).words || [] : [];
}

/** @returns {{index:number, length:number}[]} non-overlapping matches, longest word first at each position */
export function findPrivateWords(text, words) {
  if (!words.length || !text) return [];
  const index = wordIndex(words);
  const lower = text.toLowerCase();
  const sameIndex = lower.length === text.length; // toLowerCase can change the length of a few rare characters
  const out = [];
  // the native regex finds the candidate positions by their first two letters; only those are hashed
  const re = new RegExp(index.heads.source, 'g');
  for (let m = re.exec(lower); m; m = re.exec(lower)) {
    const i = m.index;
    for (const w of index.byHead.get(m[0])) {
      const part = sameIndex ? lower.slice(i, i + w.len) : text.slice(i, i + w.len).toLowerCase();
      if (part.length === w.len && hashOf(part) === w.sha256) { out.push({ index: i, length: w.len }); re.lastIndex = i + w.len; break; }
    }
    if (re.lastIndex === i + 1 || re.lastIndex <= i) re.lastIndex = i + 1;
  }
  return out;
}

// text repeats the same candidate substrings ("value", "alpha"…): remember their hashes
const seen = new Map();
function hashOf(part) {
  let h = seen.get(part);
  if (h === undefined) {
    if (seen.size > 500_000) seen.clear();
    h = sha256(part);
    seen.set(part, h);
  }
  return h;
}

const indexes = new WeakMap();
function wordIndex(words) {
  let idx = indexes.get(words);
  if (idx) return idx;
  const byHead = new Map();
  for (const w of [...words].sort((a, b) => b.len - a.len)) {
    if (!byHead.has(w.head)) byHead.set(w.head, []);
    byHead.get(w.head).push(w);
  }
  idx = { byHead, heads: new RegExp([...byHead.keys()].map(escapeRe).join('|'), 'g') };
  indexes.set(words, idx);
  return idx;
}

/** @returns {{line:number, pattern:string}[]} */
export function scanText(text, pats, hashes = new Set(), words = []) {
  const hits = [];
  const lines = text.split('\n');
  for (let i = 0; i < lines.length; i++) {
    for (const { name, re } of pats) if (re.test(lines[i])) hits.push({ line: i + 1, pattern: name });
    if (hashes.size) {
      // every word, and the parts of dotted / underscored / hyphenated words, against the hashed names
      const tokens = new Set();
      for (const w of lines[i].split(/[^A-Za-z0-9_.-]+/)) {
        if (w.length < 3) continue;
        tokens.add(w);
        for (const part of w.split(/[_.-]+/)) if (part.length >= 3) tokens.add(part);
      }
      for (const t of tokens) if (hashes.has(sha256(t))) { hits.push({ line: i + 1, pattern: 'hashed machine or user name' }); break; }
    }
    if (words.length && findPrivateWords(lines[i], words).length) hits.push({ line: i + 1, pattern: 'private word' });
  }
  return hits;
}

/** @param {{name:string, text:string}[]} files */
export function scanFiles(files, pats, hashes = new Set(), words = []) {
  const findings = [];
  for (const f of files) {
    if (ALLOWED.some((a) => a.test(f.name))) continue;
    for (const h of scanText(f.text, pats, hashes, words)) findings.push({ file: f.name, ...h });
  }
  return findings;
}

function isBinary(buf) {
  return buf.subarray(0, 8000).includes(0);
}

export function trackedFiles(repo) {
  const names = execFileSync('git', ['ls-files', '-z'], { cwd: repo, encoding: 'utf8' }).split('\0').filter(Boolean);
  const files = [];
  for (const name of names) {
    const full = path.join(repo, name);
    if (!fs.existsSync(full) || fs.statSync(full).isDirectory()) continue;
    const buf = fs.readFileSync(full);
    if (!isBinary(buf)) files.push({ name, text: buf.toString('utf8') });
  }
  return files;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const repo = execFileSync('git', ['rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trim();
  const identity = process.argv.includes('--no-identity') ? {} : { username: os.userInfo().username, hostname: os.hostname() };
  const findings = scanFiles(trackedFiles(repo), patterns(identity), loadIdentityHashes(), loadPrivateWords());
  if (findings.length) {
    // the matched text itself is not printed: it is what must not leak
    for (const f of findings) console.error(`${f.file}:${f.line} → ${f.pattern}`);
    console.error(`local paths or machine identity in ${findings.length} place(s); use relative paths`);
    process.exit(1);
  }
  console.log('no local paths in tracked files');
}
