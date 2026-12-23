#!/usr/bin/env node
// Load test (PR8, docs/performance.md): 20 concurrent virtual users with a role mix over HTTP against a running stack.
// Plain Node (fetch + timers), no dependencies. Demo users, real time.
//
// Usage: node scripts/load/load.mjs [--app http://localhost:8080] [--emulator http://localhost:8081]
//          [--admin-token DEMO-ONLY-emulator-admin-token] [--duration 300] [--warmup 60]
//          [--initiators 12] [--operators 5] [--supervisors 3] [--think-ms 3000] [--poll-ms 4000]
//          [--out build/load-result.json] [--label "5000 tasks"]
// Every option can also be given as LOAD_<NAME> (e.g. LOAD_DURATION=60).
// Output: a markdown table on stdout and the full result as JSON (default build/load-result.json).
import { randomUUID } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, relative, resolve, sep } from 'node:path';
import os from 'node:os';

const arg = (name, def) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : process.env[`LOAD_${name.toUpperCase().replace(/-/g, '_')}`] ?? def;
};
const CFG = {
  app: arg('app', 'http://localhost:8080'),
  emulator: arg('emulator', 'http://localhost:8081'),
  adminToken: arg('admin-token', 'DEMO-ONLY-emulator-admin-token'),
  duration: Number(arg('duration', '300')),
  warmup: Number(arg('warmup', '60')),
  initiators: Number(arg('initiators', '12')),
  operators: Number(arg('operators', '5')),
  supervisors: Number(arg('supervisors', '3')),
  thinkMs: Number(arg('think-ms', '3000')),
  pollMs: Number(arg('poll-ms', '4000')),
  out: arg('out', 'build/load-result.json'),
  label: arg('label', ''),
};

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const pick = (a) => a[Math.floor(Math.random() * a.length)];
// think time: uniform 0.33x .. 1.67x of the mean (a bounded stand-in for human pauses)
const think = () => CFG.thinkMs * (0.33 + Math.random() * 1.34);
function weighted(table) {
  let r = Math.random() * table.reduce((s, [w]) => s + w, 0);
  for (const [w, fn] of table) { r -= w; if (r <= 0) return fn; }
  return table[table.length - 1][1];
}

// ---- measurement ---------------------------------------------------------------------------------------------------
let measureFrom = Infinity; // set when the warm-up ends
let measureTo = Infinity;
const samples = new Map(); // label -> { lat: number[], errors: number, statuses: {code: n} }
// answers that are normal behaviour, not errors: a start while another operator's run is going is refused with 409 (H30)
const EXPECTED = new Map([['POST /api/reconciliation/runs', new Set([409])]]);
function record(label, ms, status, startedAt) {
  if (startedAt < measureFrom || startedAt >= measureTo) return;
  let s = samples.get(label);
  if (!s) samples.set(label, (s = { lat: [], errors: 0, statuses: {} }));
  s.lat.push(ms);
  s.statuses[status] = (s.statuses[status] ?? 0) + 1;
  if ((status === 0 || status >= 400) && !EXPECTED.get(label)?.has(status)) s.errors++;
}

// H30/H31: a reconciliation is a background run. The start answers 202 at once (its latency is the endpoint "POST /api/reconciliation/runs");
// the operator then waits for the run, and that wait is measured separately as "reconciliation: time to complete". The time is the server's
// own (finishedAt - startedAt of the run), so the poll step does not round it; the poll only decides when the virtual operator moves on.
const RECON_FINISH_LABEL = 'reconciliation: time to complete (server startedAt to finishedAt)';
const RECON_POLL_STEP_MS = 250;
const RECON_GRACE_MS = 5000; // after the end of the measured window a run may still be waited for this long
const reconciliationRuns = { started: 0, completed: 0, failed: 0, refusedBecauseRunning: 0, notDoneInTime: 0 };
async function reconcile(s, measured = true, stopAt = Infinity) {
  const t0 = performance.now();
  const startedAt = Date.now();
  const r = await s.post(measured ? 'POST /api/reconciliation/runs' : null, '/api/reconciliation/runs');
  if (r.status === 409) { reconciliationRuns.refusedBecauseRunning++; return r; }
  if (r.status !== 202) return r;
  reconciliationRuns.started++;
  const id = r.json?.id;
  const deadline = Math.min(Date.now() + 10 * 60_000, stopAt + RECON_GRACE_MS); // never holds the virtual user past the window
  while (Date.now() < deadline) {
    await sleep(RECON_POLL_STEP_MS);
    const latest = await s.get(null, '/api/reconciliation/runs/latest'); // polling of the screen, not measured
    const done = latest.json?.lastCompleted;
    const attempt = latest.json?.currentAttempt;
    if (latest.status === 200 && done?.id === id) {
      reconciliationRuns.completed++;
      if (measured) record(RECON_FINISH_LABEL, Date.parse(done.finishedAt) - Date.parse(done.startedAt), 200, startedAt);
      return r;
    }
    if (latest.status === 200 && attempt?.id === id && attempt.status === 'FAILED') {
      reconciliationRuns.failed++;
      if (measured) record(RECON_FINISH_LABEL, Date.parse(attempt.finishedAt) - Date.parse(attempt.startedAt), 500, startedAt);
      return r;
    }
  }
  reconciliationRuns.notDoneInTime++; // not an error of the service: the window ended first (the run goes on in the background)
  return r;
}

// requests in flight: polls are fired by timers and nobody awaits them, so the end of the run waits for them (review PR8 #5030728488)
const pending = new Set();

class Session {
  constructor(user) { this.user = user; this.cookies = new Map(); }
  call(label, ...args) {
    const p = this.request(label, ...args);
    pending.add(p);
    p.finally(() => pending.delete(p));
    return p;
  }
  async request(label, method, path, body, headers = {}) {
    const h = { Accept: 'application/json', ...headers };
    if (this.cookies.size) h.Cookie = [...this.cookies].map(([k, v]) => `${k}=${v}`).join('; ');
    const xsrf = this.cookies.get('XSRF-TOKEN');
    if (xsrf && method !== 'GET') h['X-XSRF-TOKEN'] = decodeURIComponent(xsrf);
    if (body !== undefined) h['Content-Type'] = 'application/json';
    const t0 = performance.now();
    const startedAt = Date.now();
    let status = 0;
    let json = null;
    try {
      const r = await fetch(CFG.app + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(30000) });
      status = r.status;
      for (const c of r.headers.getSetCookie?.() ?? []) {
        const [kv] = c.split(';');
        const i = kv.indexOf('=');
        this.cookies.set(kv.slice(0, i), kv.slice(i + 1));
      }
      const text = await r.text();
      try { json = text ? JSON.parse(text) : null; } catch { /* not JSON */ }
    } catch { /* network error or timeout: status 0 */ }
    if (label) record(label, performance.now() - t0, status, startedAt);
    return { status, json };
  }
  get(label, p) { return this.call(label, 'GET', p); }
  post(label, p, b, h) { return this.call(label, 'POST', p, b ?? {}, h); }
  static async login(user) {
    const s = new Session(user);
    await s.call(null, 'GET', '/api/auth/csrf');
    const r = await s.call(null, 'POST', '/api/auth/login', { username: user, password: `demo-${user}` });
    if (r.status !== 200) throw new Error(`login ${user} failed: ${r.status}`);
    await s.call(null, 'GET', '/api/auth/csrf'); // the token rotates on login
    return s;
  }
}

// ---- virtual users ---------------------------------------------------------------------------------------------------
const STATES = ['COMPLETED', 'REJECTED', 'ACCEPTED', 'CLOSED_MANUALLY'];
const TYPES = ['ISSUE_CERTIFICATE', 'UPDATE_ADDRESS', 'CLOSE_CONTRACT'];
const ids = (r) => (r.json?.items ?? []).map((i) => i.task?.id ?? i.id).filter(Boolean);
const taskInput = () => ({
  operationType: pick(TYPES), reference: `LOAD-${randomUUID().slice(0, 8)}`,
  amount: (10 + Math.floor(Math.random() * 4000)).toFixed(2), comment: Math.random() < 0.3 ? 'load test' : null,
});

async function initiator(s, stopAt) {
  let known = [];
  let mine = [];
  const refresh = async (label, path) => { const r = await s.get(label, path); const got = ids(r); if (got.length) known = got; return r; };
  // the UI polls its list every few seconds while the screen is open
  const poll = setInterval(() => { refresh('poll: my tasks', '/api/tasks?page=0&size=20&sort=updatedAt,desc'); }, CFG.pollMs);
  try {
    await refresh('GET /api/tasks (own, page)', '/api/tasks?page=0&size=20');
    const actions = [
      [30, () => refresh('GET /api/tasks (own, page)', `/api/tasks?page=${Math.floor(Math.random() * 20)}&size=20`)],
      [12, () => refresh('GET /api/tasks (own, filter)', pick([`/api/tasks?state=${pick(STATES)}&size=20`, '/api/tasks?actionRequired=true&size=20', `/api/tasks?q=CERT-10&size=20`]))],
      [25, () => known.length ? s.get('GET /api/tasks/{id}', `/api/tasks/${pick(known)}`) : null],
      [8, () => s.post('POST /api/tasks/similar', '/api/tasks/similar', taskInput())],
      [15, async () => {
        // D01: one key per form; the first submit is the real one, 1 in 8 repeats the same key (a double click / network retry)
        const key = randomUUID();
        const body = taskInput();
        const r = await s.post('POST /api/tasks (create)', '/api/tasks', body, { 'Idempotency-Key': key });
        const id = r.json?.task?.id;
        if (id) mine.push(id);
        if (id && Math.random() < 0.125) await s.post('POST /api/tasks (replay)', '/api/tasks', body, { 'Idempotency-Key': key });
        return r;
      }],
      [10, () => mine.length ? s.get('GET /api/tasks/{id} (own new)', `/api/tasks/${pick(mine)}`) : null],
    ];
    while (Date.now() < stopAt) {
      await weighted(actions)();
      await sleep(think());
    }
  } finally { clearInterval(poll); }
}

async function operator(s, stopAt) {
  let known = [];
  const queue = async (p = '') => { const r = await s.get('GET /api/operator/queue', `/api/operator/queue?page=0&size=20${p}`); const got = ids(r); if (got.length) known = got; return r; };
  const poll = setInterval(() => { s.get('poll: integration status', '/api/operator/integration-status'); queue(); }, CFG.pollMs);
  try {
    await queue();
    const actions = [
      [25, () => queue(pick(['', '', `&problem=${pick(['ATTENTION_REQUIRED', 'OUTCOME_UNKNOWN', 'REJECTED', 'DISCREPANCY', 'RESULT_OVERDUE', 'CLOSED_UNVERIFIED'])}`]))],
      [25, () => known.length ? s.get('GET /api/operator/tasks/{id} (card)', `/api/operator/tasks/${pick(known)}`) : null],
      [25, async () => {
        const path = pick([`/api/tasks?page=${Math.floor(Math.random() * 40)}&size=50`, `/api/tasks?state=${pick(STATES)}&page=${Math.floor(Math.random() * 20)}&size=50`,
          `/api/tasks?operationType=${pick(TYPES)}&size=50`, '/api/tasks?discrepancy=true&size=50', '/api/tasks?q=CERT-10&size=50', `/api/tasks?initiator=initiator1&state=${pick(STATES)}&size=50`]);
        const r = await s.get('GET /api/tasks (registry, filter/page)', path);
        const got = ids(r); if (got.length) known = got;
        return r;
      }],
      [15, () => s.get('GET /api/operator/quarantine', `/api/operator/quarantine?resolved=${Math.random() < 0.3}&size=20`)],
      [1, () => reconcile(s, true, stopAt)],
      [3, () => s.get('GET /api/reconciliation/runs/latest', '/api/reconciliation/runs/latest')],
    ];
    while (Date.now() < stopAt) {
      await weighted(actions)();
      await sleep(think());
    }
  } finally { clearInterval(poll); }
}

async function supervisor(s, stopAt) {
  let known = [];
  const iso = (d) => new Date(d).toISOString();
  const actions = [
    [35, async () => {
      const path = pick([`/api/tasks?page=${Math.floor(Math.random() * 40)}&size=50`, `/api/tasks?state=${pick(STATES)}&size=50`,
        `/api/tasks?createdFrom=${encodeURIComponent(iso(Date.now() - 7 * 864e5))}&size=50`, `/api/tasks?operationType=${pick(TYPES)}&sort=updatedAt,desc&size=50`]);
      const r = await s.get('GET /api/tasks (registry, filter/page)', path);
      const got = ids(r); if (got.length) known = got;
      return r;
    }],
    [20, () => { const days = pick([7, 30, 60]); return s.get('GET /api/reports/completion', `/api/reports/completion?from=${encodeURIComponent(iso(Date.now() - days * 864e5))}&to=${encodeURIComponent(iso(Date.now()))}`); }],
    [20, () => s.get('GET /api/audit', pick([`/api/audit?page=${Math.floor(Math.random() * 20)}&size=50`, '/api/audit?actor=operator1&size=50', '/api/audit?actor=system:inbound&size=50'])
      .replace('system:inbound', 'system%3Ainbound'))],
    [10, () => known.length ? s.get('GET /api/audit?taskId', `/api/audit?taskId=${pick(known)}&size=50`) : null],
    [10, () => known.length ? s.get('GET /api/operator/tasks/{id} (card)', `/api/operator/tasks/${pick(known)}`) : null],
    [5, () => s.get('GET /api/reconciliation/runs/latest', '/api/reconciliation/runs/latest')],
  ];
  const poll = setInterval(() => { s.get('poll: registry', '/api/tasks?page=0&size=20&sort=updatedAt,desc'); }, CFG.pollMs);
  try {
    while (Date.now() < stopAt) {
      await weighted(actions)();
      await sleep(think());
    }
  } finally { clearInterval(poll); }
}

// ---- report ------------------------------------------------------------------------------------------------------------------
const pct = (sorted, p) => (sorted.length ? sorted[Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1)] : 0);
const r1 = (x) => Math.round(x * 10) / 10;
function summarize(lat, errors, seconds) {
  const s = [...lat].sort((a, b) => a - b);
  return { count: s.length, errors, errorRate: s.length ? errors / s.length : 0, p50: r1(pct(s, 50)), p95: r1(pct(s, 95)), p99: r1(pct(s, 99)), max: r1(s[s.length - 1] ?? 0), throughput: r1(s.length / seconds) };
}

async function emulatorStats() {
  try {
    const r = await fetch(`${CFG.emulator}/api/v1/admin/stats`, { headers: { 'X-Admin-Token': CFG.adminToken, Accept: 'application/json' } });
    return r.ok ? await r.json() : { error: `HTTP ${r.status}` };
  } catch (e) { return { error: String(e) }; }
}

async function main() {
  const before = await emulatorStats();
  const sessions = [];
  const plan = [];
  for (let i = 0; i < CFG.initiators; i++) plan.push([i % 2 ? 'initiator2' : 'initiator1', initiator]);
  for (let i = 0; i < CFG.operators; i++) plan.push(['operator1', operator]);
  for (let i = 0; i < CFG.supervisors; i++) plan.push(['supervisor1', supervisor]);
  for (const [user, fn] of plan) sessions.push([await Session.login(user), fn]);
  // one unmeasured run before the start, like an operator's first action of the day
  await reconcile(sessions.find(([s]) => s.user === 'operator1')[0], false);

  const started = Date.now();
  measureFrom = started + CFG.warmup * 1000;
  measureTo = measureFrom + CFG.duration * 1000;
  const stopAt = measureTo;
  console.error(`load: ${plan.length} virtual users, warm-up ${CFG.warmup} s, measured ${CFG.duration} s against ${CFG.app}`);
  await Promise.all(sessions.map(([s, fn], i) => sleep(i * 150).then(() => fn(s, stopAt)))); // ramp: users come in over 3 s
  const inFlightAtEnd = pending.size;
  await Promise.allSettled([...pending]); // bounded by the 30 s request timeout; their latency and errors are counted like the others
  const after = await emulatorStats();

  const endpoints = [...samples.entries()].map(([label, s]) => ({ endpoint: label, ...summarize(s.lat, s.errors, CFG.duration), statuses: s.statuses }))
    .sort((a, b) => a.endpoint.localeCompare(b.endpoint));
  const all = [...samples.values()];
  const overall = summarize(all.flatMap((s) => s.lat), all.reduce((n, s) => n + s.errors, 0), CFG.duration);
  const cpus = os.cpus();
  const result = {
    // the result is committed to docs/: never an absolute local path in it, only the path relative to the working directory
    config: { ...CFG, out: relative(process.cwd(), resolve(CFG.out)).split(sep).join('/') }, label: CFG.label, startedAt: new Date(started).toISOString(), measuredSeconds: CFG.duration,
    machine: { cpus: cpus.length, cpuModel: cpus[0]?.model, totalMemBytes: os.totalmem(), node: process.version, platform: `${os.type()} ${os.release()}` },
    virtualUsers: { initiators: CFG.initiators, operators: CFG.operators, supervisors: CFG.supervisors },
    inFlightAtEnd, reconciliationRuns, overall, endpoints, emulator: { before, after, operationsExecutedMoreThanOnce: after.operationsExecutedMoreThanOnce },
  };
  mkdirSync(dirname(CFG.out), { recursive: true });
  writeFileSync(CFG.out, JSON.stringify(result, null, 2) + '\n');

  const lines = ['| Endpoint | Count | Errors | Err % | p50 ms | p95 ms | p99 ms | max ms | req/s |', '|---|---:|---:|---:|---:|---:|---:|---:|---:|'];
  const row = (n, s) => `| ${n} | ${s.count} | ${s.errors} | ${r1(s.errorRate * 100)} | ${s.p50} | ${s.p95} | ${s.p99} | ${s.max} | ${s.throughput} |`;
  endpoints.forEach((e) => lines.push(row(e.endpoint, e)));
  lines.push(row('**All requests**', overall));
  console.log(lines.join('\n'));
  console.log(`\nEmulator: operations ${after.operations}, executions ${after.executions}, operationsExecutedMoreThanOnce = ${after.operationsExecutedMoreThanOnce}` +
    ` (before the run: ${before.operations} operations, ${before.operationsExecutedMoreThanOnce} more than once)`);
  console.log(`Result file: ${CFG.out}`);
  process.exit(0);
}

main().catch((e) => { console.error(e); process.exit(1); });
