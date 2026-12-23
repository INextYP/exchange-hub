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
 * path by a line wrap. They live only in an ignored local file (`${PRIVATE_WORDS_FILE}`, one word per line): no form
 * of them — not even a hash, which short words do not survive — is written into the repository. Without the file
 * (in CI) the list is empty and only the patterns and the hashed machine names are checked.
 */
export const PRIVATE_WORDS_FILE = 'private-words.local.txt';

export function loadPrivateWords(file = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', '..', PRIVATE_WORDS_FILE)) {
  if (!fs.existsSync(file)) return [];
  const buf = fs.readFileSync(file);
  const text = buf.toString('utf8');
  // PowerShell 5.1 `>` writes UTF-16, Notepad may write cp1251: such a file would load "fine" and never match
  if (buf.includes(0) || text.includes('\uFFFD')) throw new Error(`${PRIVATE_WORDS_FILE}: not UTF-8 — save it as UTF-8`);
  return text.replace(/^\uFEFF/, '').split(/\r?\n/).map((w) => w.trim()).filter((w) => w.length >= 4 && !w.startsWith('#'));
}

const wordRes = new WeakMap();
/** @returns {{index:number, length:number}[]} non-overlapping matches, longest word first */
export function findPrivateWords(text, words) {
  if (!words.length || !text) return [];
  let re = wordRes.get(words);
  if (!re) {
    re = new RegExp([...words].sort((a, b) => b.length - a.length).map(escapeRe).join('|'), 'giu');
    wordRes.set(words, re);
  }
  return [...text.matchAll(re)].map((m) => ({ index: m.index, length: m[0].length }));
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
