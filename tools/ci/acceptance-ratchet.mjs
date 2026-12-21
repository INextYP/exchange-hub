#!/usr/bin/env node
// Acceptance ratchet (H05): the red acceptance suite must not block merges, but a regression must.
//
//   check: node tools/ci/acceptance-ratchet.mjs --results app/build/test-results/test --base-ref origin/main
//   write: node tools/ci/acceptance-ratchet.mjs --results app/build/test-results/test --write
//
// Rules for `check`:
//   1. every test green in the base baseline (main) is green now — otherwise REGRESSION (fails);
//   2. the baseline file in this branch lists exactly the tests that are green now — newly green tests
//      must be added in the same PR (so the ratchet only moves up), and nothing red may be listed.
// A green test that disappeared (renamed/deleted) counts as a regression: deleting or weakening a test
// needs the team lead's consent (CLAUDE.md), and the baseline update makes it visible in review.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

export const BASELINE_PATH = 'ci/acceptance-baseline.json';
const ACCEPTANCE_PACKAGE = 'dev.exchangehub.app.acceptance.';

/** Parses JUnit XML files; returns { all: Set, green: Set } of "SimpleClass.method" ids from the acceptance package. */
export function collectResults(dir) {
  const all = new Set();
  const green = new Set();
  if (!fs.existsSync(dir)) return { all, green };
  for (const file of fs.readdirSync(dir).filter((f) => f.endsWith('.xml'))) {
    const xml = fs.readFileSync(path.join(dir, file), 'utf8');
    const re = /<testcase\s+([^>]*?)(\/>|>([\s\S]*?)<\/testcase>)/g;
    for (const m of xml.matchAll(re)) {
      const attrs = m[1];
      const name = /\bname="([^"]*)"/.exec(attrs)?.[1];
      const cls = /\bclassname="([^"]*)"/.exec(attrs)?.[1];
      if (!name || !cls || !cls.startsWith(ACCEPTANCE_PACKAGE)) continue;
      const id = `${cls.slice(ACCEPTANCE_PACKAGE.length)}.${name.replace(/\(\)$/, '')}`;
      all.add(id);
      const body = m[3] ?? '';
      if (!/<(failure|error|skipped)\b/.test(body)) green.add(id);
    }
  }
  return { all, green };
}

export function parseBaseline(text) {
  if (!text) return { green: 0, tests: [] };
  const b = JSON.parse(text);
  return { green: b.tests.length, tests: [...b.tests].sort() };
}

export function formatBaseline(green) {
  const tests = [...green].sort();
  return JSON.stringify({ note: 'Acceptance ratchet baseline: tests that must stay green. Update with `pnpm acceptance:baseline` in the PR that turns tests green.', green: tests.length, tests }, null, 2) + '\n';
}

/** Pure decision: returns { ok, regressions, unlisted, listedButRed, summary }. */
export function check({ results, base, head }) {
  const { all, green } = results;
  const regressions = base.tests.filter((t) => !green.has(t));
  const headSet = new Set(head.tests);
  const unlisted = [...green].filter((t) => !headSet.has(t)).sort();
  const listedButRed = head.tests.filter((t) => !green.has(t));
  const noResults = all.size === 0;
  const ok = !noResults && regressions.length === 0 && unlisted.length === 0 && listedButRed.length === 0;
  const lines = [
    `### Acceptance ratchet: ${ok ? 'OK' : 'FAILED'}`,
    '',
    `green now: **${green.size}/${all.size}** · baseline in main: **${base.tests.length}** · baseline in this branch: **${head.tests.length}**`,
    '',
  ];
  if (noResults) lines.push('- No acceptance results found (did the suite run?).');
  if (regressions.length) lines.push(`- **Regression** — green in main, not green now (${regressions.length}):`, ...regressions.map((t) => `  - \`${t}\``));
  if (unlisted.length) lines.push(`- Newly green but not in \`${BASELINE_PATH}\` — run \`pnpm acceptance:baseline\` and commit (${unlisted.length}):`, ...unlisted.map((t) => `  - \`${t}\``));
  if (listedButRed.length) lines.push(`- Listed in \`${BASELINE_PATH}\` but not green (${listedButRed.length}):`, ...listedButRed.map((t) => `  - \`${t}\``));
  return { ok, regressions, unlisted, listedButRed, summary: lines.join('\n') + '\n' };
}

/**
 * Baseline file at a git ref. Fails closed (review PR1 #7): an unresolvable ref throws; only a ref that exists
 * but has no baseline file yet (before the first ratchet PR is merged) yields an empty baseline.
 */
export function readAtRef(ref, file, git = gitRun) {
  if (!ref || !ref.trim()) throw new Error('--base-ref is required (empty ref would silently disable the regression check)');
  if (git(['rev-parse', '--verify', '--quiet', `${ref}^{commit}`]) === null) throw new Error(`base ref not found: ${ref}`);
  return git(['show', `${ref}:${file}`]); // null → file absent at that commit
}

function gitRun(args) {
  try {
    return execFileSync('git', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] });
  } catch {
    return null;
  }
}

function main(argv) {
  const arg = (k) => { const i = argv.indexOf(k); return i >= 0 ? argv[i + 1] : undefined; };
  const resultsDir = arg('--results') ?? 'app/build/test-results/test';
  const results = collectResults(resultsDir);
  if (argv.includes('--write')) {
    if (results.all.size === 0) { console.error(`no acceptance results in ${resultsDir}; run ./gradlew :app:test -Ptests=acceptance first`); process.exit(1); }
    fs.mkdirSync(path.dirname(BASELINE_PATH), { recursive: true });
    fs.writeFileSync(BASELINE_PATH, formatBaseline(results.green));
    console.log(`${BASELINE_PATH}: ${results.green.size}/${results.all.size} green`);
    return;
  }
  let base;
  try {
    base = parseBaseline(readAtRef(arg('--base-ref'), BASELINE_PATH));
  } catch (e) {
    console.error(`acceptance ratchet: ${e.message}`);
    process.exit(2);
  }
  const head = parseBaseline(fs.existsSync(BASELINE_PATH) ? fs.readFileSync(BASELINE_PATH, 'utf8') : null);
  const r = check({ results, base, head });
  console.log(r.summary);
  if (process.env.GITHUB_STEP_SUMMARY) fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, r.summary);
  process.exit(r.ok ? 0 : 1);
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) {
  main(process.argv.slice(2));
}
