import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { check, collectResults, formatBaseline, parseBaseline, readAtRef } from '../acceptance-ratchet.mjs';

const P = 'dev.exchangehub.app.acceptance.';

function results(green, red = []) {
  return { all: new Set([...green, ...red]), green: new Set(green) };
}
const bl = (tests) => parseBaseline(JSON.stringify({ tests }));

test('collectResults reads green/red acceptance cases and ignores other packages', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'ratchet-'));
  fs.writeFileSync(path.join(dir, 'TEST-a.xml'), `<testsuite>
    <testcase name="ok()" classname="${P}AuditAcceptanceTest" time="0.1"/>
    <testcase name="bad()" classname="${P}AuditAcceptanceTest" time="0.1"><failure message="x">trace</failure></testcase>
    <testcase name="err()" classname="${P}EmulatorAcceptanceTest" time="0.1"><error message="x"/></testcase>
    <testcase name="skip()" classname="${P}EmulatorAcceptanceTest"><skipped/></testcase>
    <testcase name="mod()" classname="dev.exchangehub.app.ModularityTest" time="0.1"/>
  </testsuite>`);
  const r = collectResults(dir);
  assert.deepEqual([...r.green], ['AuditAcceptanceTest.ok']);
  assert.equal(r.all.size, 4);
});

test('red suite with unchanged baseline passes (red does not block)', () => {
  const r = check({ results: results(['A.x'], ['A.y', 'B.z']), base: bl(['A.x']), head: bl(['A.x']) });
  assert.equal(r.ok, true, r.summary);
});

test('a test green in main that turns red is a regression', () => {
  const r = check({ results: results(['A.x'], ['A.y']), base: bl(['A.x', 'A.y']), head: bl(['A.x', 'A.y']) });
  assert.equal(r.ok, false);
  assert.deepEqual(r.regressions, ['A.y']);
});

test('lowering the baseline in the branch does not hide a regression against main', () => {
  const r = check({ results: results(['A.x'], ['A.y']), base: bl(['A.x', 'A.y']), head: bl(['A.x']) });
  assert.equal(r.ok, false);
  assert.deepEqual(r.regressions, ['A.y']);
});

test('swapping one green test for another is still a regression (count alone is not enough)', () => {
  const r = check({ results: results(['A.x', 'B.new'], ['A.y']), base: bl(['A.x', 'A.y']), head: bl(['A.x', 'B.new']) });
  assert.equal(r.ok, false);
  assert.deepEqual(r.regressions, ['A.y']);
});

test('newly green tests must be added to the baseline in the same PR', () => {
  const stale = check({ results: results(['A.x', 'A.y']), base: bl(['A.x']), head: bl(['A.x']) });
  assert.equal(stale.ok, false);
  assert.deepEqual(stale.unlisted, ['A.y']);
  const updated = check({ results: results(['A.x', 'A.y']), base: bl(['A.x']), head: bl(['A.x', 'A.y']) });
  assert.equal(updated.ok, true, updated.summary);
});

test('baseline must not list red tests', () => {
  const r = check({ results: results(['A.x'], ['A.y']), base: bl([]), head: bl(['A.x', 'A.y']) });
  assert.equal(r.ok, false);
  assert.deepEqual(r.listedButRed, ['A.y']);
});

test('no results at all fails', () => {
  const r = check({ results: results([]), base: bl([]), head: bl([]) });
  assert.equal(r.ok, false);
});

test('missing base baseline (first PR) is treated as empty', () => {
  assert.deepEqual(parseBaseline(null), { green: 0, tests: [] });
  const text = formatBaseline(new Set(['B.b', 'A.a']));
  assert.deepEqual(parseBaseline(text).tests, ['A.a', 'B.b']);
  assert.equal(JSON.parse(text).green, 2);
});

test('base ref fails closed: empty or unknown ref throws, missing file at a real ref is empty', () => {
  const git = (args) => (args[0] === 'rev-parse' ? (args[3].startsWith('origin/main') ? 'abc\n' : null) : null);
  assert.throws(() => readAtRef('', 'f', git), /required/);
  assert.throws(() => readAtRef(undefined, 'f', git), /required/);
  assert.throws(() => readAtRef('origin/nope', 'f', git), /not found/);
  assert.equal(readAtRef('origin/main', 'f', git), null);
});
