#!/usr/bin/env node
// MVP smoke run over HTTP against a running stack (docker compose or two bootRun processes), real time, demo users.
// Usage: node scripts/mvp-smoke.mjs [--app http://localhost:8080] [--emulator http://localhost:8081] [--admin-token <token>] [--web http://localhost:3000]
// --web is optional: without it the web UI checks are skipped (compose serves it on :3000).
// Defaults match compose.yaml (DEMO-ONLY tokens). Exits 1 on the first failed check, printing what was expected and what came.
import { randomUUID } from 'node:crypto';

const arg = (name, def) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : process.env[`SMOKE_${name.toUpperCase().replace('-', '_')}`] ?? def;
};
const APP = arg('app', 'http://localhost:8080');
const EMU = arg('emulator', 'http://localhost:8081');
const ADMIN = arg('admin-token', 'DEMO-ONLY-emulator-admin-token');
const WEB = arg('web', '');
const TIMEOUT_MS = Number(arg('timeout-ms', '180000'));

class SmokeFailure extends Error { }
// a failed check (or any unexpected error) stops the run and prints the summary
const results = [];
let current = '';
const ok = (cond, what, got) => {
  results.push({ section: current, what, passed: !!cond });
  if (!cond) {
    console.log(`  FAIL  ${what}\n        got: ${typeof got === 'string' ? got.slice(0, 500) : JSON.stringify(got)?.slice(0, 500)}`);
    throw new SmokeFailure(what);
  }
  console.log(`  ok    ${what}`);
};
const section = (t) => { current = t; console.log(`\n== ${t}`); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

class Session {
  constructor(base) { this.base = base; this.cookies = new Map(); }
  async call(method, path, body, headers = {}) {
    const h = { Accept: 'application/json', ...headers };
    if (this.cookies.size) h.Cookie = [...this.cookies].map(([k, v]) => `${k}=${v}`).join('; ');
    const xsrf = this.cookies.get('XSRF-TOKEN');
    if (xsrf && method !== 'GET') h['X-XSRF-TOKEN'] = decodeURIComponent(xsrf);
    if (body !== undefined) h['Content-Type'] = 'application/json';
    const r = await fetch(this.base + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body) });
    for (const c of r.headers.getSetCookie?.() ?? []) {
      const [kv] = c.split(';');
      const i = kv.indexOf('=');
      this.cookies.set(kv.slice(0, i), kv.slice(i + 1));
    }
    const text = await r.text();
    let json = null;
    try { json = text ? JSON.parse(text) : null; } catch { /* not json */ }
    return { status: r.status, json, text };
  }
  get(p) { return this.call('GET', p); }
  post(p, b, h) { return this.call('POST', p, b ?? {}, h); }
  static async login(user) {
    const s = new Session(APP);
    await s.get('/api/auth/csrf');
    const r = await s.post('/api/auth/login', { username: user, password: `demo-${user}` });
    ok(r.status === 200, `login ${user}`, r.text);
    await s.get('/api/auth/csrf'); // the token rotates on login
    return s;
  }
}

const admin = async (method, path, body) => {
  const r = await fetch(EMU + path, {
    method, headers: { 'X-Admin-Token': ADMIN, 'Content-Type': 'application/json', Accept: 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await r.text();
  return { status: r.status, json: text ? JSON.parse(text) : null, text };
};
const executions = async (id) => (await admin('GET', `/api/v1/admin/operations/${id}/executions`)).json;

async function waitFor(what, probe, done, timeout = TIMEOUT_MS) {
  const until = Date.now() + timeout;
  let last;
  while (Date.now() < until) {
    last = await probe();
    if (done(last)) return last;
    await sleep(1000);
  }
  ok(false, `${what} within ${timeout / 1000} s`, last);
}

async function create(s, reference, key = randomUUID()) {
  const r = await s.post('/api/tasks', { operationType: 'CLOSE_CONTRACT', reference }, { 'Idempotency-Key': key });
  ok(r.status === 201 || r.status === 200, `create task ${reference}`, r.text);
  return { id: r.json.task.id, key, res: r };
}

async function main() {
  const run = randomUUID().slice(0, 8);
  const from = new Date(Date.now() - 3600_000).toISOString();

  console.log(`MVP smoke: app ${APP}, emulator ${EMU}`);
  section('health');
  ok((await new Session(APP).get('/actuator/health')).status === 200, 'app is up', '');
  ok((await admin('POST', '/api/v1/admin/faults/reset')).status === 200, 'emulator admin reachable, faults reset', '');

  const initiator = await Session.login('initiator1');
  const operator = await Session.login('operator1');
  const supervisor = await Session.login('supervisor1');

  section('roles are enforced on the server');
  ok((await initiator.get('/api/operator/queue')).status === 403, 'initiator → operator queue 403', '');
  const anon = new Session(APP);
  await anon.get('/api/auth/csrf');
  ok((await anon.get('/api/operator/queue')).status === 401, 'anonymous → 401', '');

  section('D01 idempotent creation, D02 completed only with a real result, D08 executed once');
  const a = await create(initiator, `SMOKE-${run}-A`);
  const replay = await initiator.post('/api/tasks', { operationType: 'CLOSE_CONTRACT', reference: `SMOKE-${run}-A` }, { 'Idempotency-Key': a.key });
  ok(replay.json?.replayed === true && replay.json.task.id === a.id, 'same Idempotency-Key → same task, replayed', replay.text);
  const done = await waitFor('task A COMPLETED', () => initiator.get(`/api/tasks/${a.id}`), (r) => r.json?.state === 'COMPLETED');
  ok(Array.isArray(done.json.timeline) && done.json.timeline.length > 0, 'initiator sees a plain-language timeline', done.json.timeline);
  ok((await executions(a.id)).executionCount === 1, 'emulator executed A exactly once', await executions(a.id));

  section('lost response → recovered without a second execution (D03)');
  // the emulator executes and commits, then holds the HTTP answer beyond the app read timeout (5 s)
  await admin('PUT', '/api/v1/admin/faults', { loseResponseNext: 1, loseResponseDelayMs: 20000 });
  const b = await create(initiator, `SMOKE-${run}-B`);
  await waitFor('task B COMPLETED', () => initiator.get(`/api/tasks/${b.id}`), (r) => r.json?.state === 'COMPLETED');
  const faultsAfterB = (await admin('GET', '/api/v1/admin/faults')).json;
  ok(faultsAfterB.loseResponseNext === 0, 'the lost-response fault really fired on B', faultsAfterB);
  const exB = await executions(b.id);
  ok(exB.executionCount === 1, 'emulator executed B exactly once (result by push or by status check, never a resend that executes)', exB);
  await admin('POST', '/api/v1/admin/faults/reset');

  section('garbage → quarantine, answered 2xx, operator resolves it (D05)');
  ok((await admin('POST', '/api/v1/admin/inject/garbage')).status < 300, 'emulator sends garbage', '');
  const q = await waitFor('garbage in quarantine', () => operator.get('/api/operator/quarantine'),
    (r) => (r.json?.items ?? []).some((i) => i.reason === 'UNPARSEABLE'));
  const item = q.json.items.find((i) => i.reason === 'UNPARSEABLE');
  ok((await operator.post(`/api/operator/quarantine/${item.id}/resolve`, { comment: 'Мусор, проверено smoke' })).status === 200, 'operator resolves quarantine', '');

  section('manual close needs a reason, is not counted as completed (D06)');
  // execution far in the future: C stays ACCEPTED, so the close below is deterministic (no race with a result)
  await admin('PUT', '/api/v1/admin/faults', { executionDelayMs: 3_600_000 });
  const c = await create(initiator, `SMOKE-${run}-C`);
  await waitFor('task C ACCEPTED', () => operator.get(`/api/operator/tasks/${c.id}`), (r) => r.json?.task?.state === 'ACCEPTED');
  const v = (await operator.get(`/api/operator/tasks/${c.id}`)).json.task.version;
  const noReason = await operator.post(`/api/operator/tasks/${c.id}/close`, { expectedVersion: v, reason: '' });
  ok(noReason.status === 422, 'close without a reason → 422', noReason.text);
  const closed = await operator.post(`/api/operator/tasks/${c.id}/close`, { expectedVersion: v, reason: 'Smoke: закрыто вручную' });
  ok(closed.status === 200, 'operator closes C with a reason', closed.text);
  const again = await operator.post(`/api/operator/tasks/${c.id}/close`, { expectedVersion: v, reason: 'Smoke: второй клик' });
  ok(again.status === 409 && again.json?.code === 'STALE_VERSION', 'a second click with the old version → 409 STALE_VERSION', again.text);
  const cView = (await initiator.get(`/api/tasks/${c.id}`)).json;
  ok(cView.state === 'CLOSED_MANUALLY' && cView.userStatus?.tone !== 'success' && cView.userStatus?.code !== 'COMPLETED', 'the initiator does not see C as completed (not green)', cView.userStatus);
  await admin('POST', '/api/v1/admin/faults/reset');

  section('report shows only real results; audit records who and why');
  const to = new Date(Date.now() + 3600_000).toISOString();
  const report = await supervisor.get(`/api/reports/completion?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`);
  ok(report.status === 200, 'supervisor gets the report', report.text);
  const ids = (report.json.items ?? []).map((i) => i.taskId ?? i.id);
  ok(ids.includes(a.id) && ids.includes(b.id), 'A and B (real results) are in the report', ids);
  ok(!ids.includes(c.id), 'C (closed manually) is not counted as completed', ids);
  const audit = await supervisor.get(`/api/audit?taskId=${c.id}`);
  ok(audit.status === 200 && audit.json.items.length > 0, 'audit trail for C', audit.text);
  ok(audit.json.items.some((e) => e.actor === 'operator1' && e.reason === 'Smoke: закрыто вручную'), 'audit: operator1 closed C with the reason', audit.json.items);

  section('reconciliation and the independent sensor');
  // H30/H31: the start answers 202 with a RUNNING run; the result is the last completed run of GET latest (or currentAttempt FAILED)
  const rec = await operator.post('/api/reconciliation/runs', {});
  ok(rec.status === 202 && rec.json?.status === 'RUNNING', 'operator runs a reconciliation (202, RUNNING)', rec.text);
  const recDone = await waitFor('the reconciliation run is completed', () => supervisor.get('/api/reconciliation/runs/latest'),
    (r) => r.json?.lastCompleted?.id === rec.json?.id || (r.json?.currentAttempt?.id === rec.json?.id && r.json.currentAttempt.status === 'FAILED'), 60_000);
  ok(recDone.status === 200 && recDone.json?.lastCompleted?.id === rec.json?.id && recDone.json.lastCompleted.status === 'COMPLETED',
    'supervisor reads the completed reconciliation', recDone.text);

  section('demo scenario button: the task is marked and audited under the operator (H21, H22)');
  const cat = await operator.get('/api/demo/scenarios');
  ok(cat.status === 200 && cat.json.length === 8, 'eight ready-made demo scenarios', cat.text);
  ok((await initiator.get('/api/demo/scenarios')).status === 403, 'initiator → demo scenarios 403', '');
  const runR = await operator.post('/api/demo/scenarios/REJECTED/run', {});
  ok(runR.status === 200 && runR.json?.taskId, 'operator runs the REJECTED scenario, a task is created', runR.text);
  const d = runR.json.taskId;
  const dView = await waitFor('scenario task REJECTED', () => initiator.get(`/api/tasks/${d}`), (r) => r.json?.state === 'REJECTED');
  ok(dView.json.demoScenario === 'REJECTED', 'initiator1 sees the task marked as created by a demo scenario', dView.json);
  const need = await initiator.get('/api/tasks?actionRequired=true&size=1');
  ok(need.json?.totalElements > 0, 'initiator1 has «Нужно ваше действие» > 0 (D01 header counter)', need.json);
  const dAudit = await supervisor.get(`/api/audit?taskId=${d}`);
  ok(dAudit.status === 200 && dAudit.json.items.length > 0 && dAudit.json.items.every((e) => e.actor !== 'initiator1'),
    'audit: nothing on the scenario task is attributed to initiator1', dAudit.json?.items);
  await operator.post('/api/demo/faults/reset', {});

  if (WEB) {
    section('web UI is served and proxies the API');
    const page = await fetch(WEB + '/');
    ok(page.status === 200 && (await page.text()).includes('id="root"'), 'web UI index page', page.status);
    const deep = await fetch(WEB + '/operator/queue');
    ok(deep.status === 200, 'deep link falls back to the SPA', deep.status);
    ok((await new Session(WEB).get('/api/auth/csrf')).status < 300, '/api through the web container reaches the app', '');
  }

  const stats = (await admin('GET', '/api/v1/admin/stats')).json;
  ok(stats.operationsExecutedMoreThanOnce === 0, 'emulator: no operation executed more than once', stats);
  await finish(0);
}

main().catch((e) => {
  if (!(e instanceof SmokeFailure)) {
    const msg = `unexpected error: ${e?.cause?.code ?? e?.message ?? e}`;
    results.push({ section: current, what: msg, passed: false });
    console.log(`  FAIL  ${msg}`);
  }
  return finish(1);
});

/** Summary: passed/failed per section, then the emulator execution counters (the independent sensor, D08). */
async function finish(code) {
  console.log('\n== summary');
  const sections = [...new Set(results.map((r) => r.section))];
  for (const s of sections) {
    const rs = results.filter((r) => r.section === s);
    const failed = rs.filter((r) => !r.passed).length;
    console.log(`  ${failed ? 'FAIL' : 'ok  '}  ${s} (${rs.length - failed}/${rs.length})`);
  }
  try {
    const st = (await admin('GET', '/api/v1/admin/stats')).json;
    console.log(`\nemulator counters: operations ${st.operations}, executions ${st.executions}, executed more than once ${st.operationsExecutedMoreThanOnce}, submissions ${st.submissions}, duplicate submissions ${st.duplicateSubmissions}`);
  } catch (e) {
    console.log(`\nemulator counters: unavailable (${e.message})`);
  }
  const passed = results.filter((r) => r.passed).length;
  console.log(`\nMVP smoke ${code ? 'FAILED' : 'passed'}: ${passed}/${results.length} checks.`);
  process.exit(code);
}
