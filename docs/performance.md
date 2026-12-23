# Performance

> Status of this document: sections 1-3 (goal, profile, acceptance criteria) were written and committed **before** the
> first measurement. The other sections are filled in after it. Criteria are not changed after seeing the numbers; if a
> criterion fails, that is reported as a failure in section 7.

## 1. Goal and the work the service must support

The assignment gives the reference point: **5000 records of the main registry and 20 users working at the same time**,
measurements in reproducible conditions, and an explanation of *what work the service is enough for*. The profile and the
criteria are our own choice and are justified here.

The work the service supports: an organisation where staff create tasks for an external system (certificate, address
change, contract closing), and a small operations team watches them, resolves the problems and reconciles the two systems.
That is an interactive back office, not a high-throughput gateway: the load is people clicking and screens polling, plus the
background dispatcher and the inbound callbacks of the external system.

## 2. Load profile and why

| Part | Value | Why |
|---|---|---|
| Data | 5000 tasks seeded in both databases (60 days of history, mixed states, attempts, messages, audit), a second run with 50000 | the assignment's reference size; 10x shows headroom |
| Virtual users | 20 at once: **12 initiators**, **5 operators**, **3 supervisors** | initiators are the mass role; a few operators serve the problem queue; supervisors only read |
| Initiator actions | own task list pages (30), list with a filter (12), open a card (25), similar-task hint (8), create a task with `Idempotency-Key` (15; one in eight repeats the same key like a double click), open own new task (10) | the real screens of the web UI (spec §10) |
| Operator actions | problem queue with and without a problem filter (25), task card with attempts, messages and audit (25), registry with filters and deep pages (25), quarantine list (15), latest reconciliation (3), **start a reconciliation (1)** | the operator's day; reconciliation is a rare but heavy action and is included on purpose |
| Supervisor actions | registry with filters (35), completion report for 7/30/60 days (20), audit pages and filters (20), audit of one task (10), task card (10), latest reconciliation (5) | read-only screens (D07) |
| Think time | uniform 1.0-5.0 s between actions (mean 3 s) | a person reads a screen before the next click |
| Polling | each user's open screen is refreshed every 4 s (own list / problem queue and integration status / registry) | the UI polls like this (a stricter reading of "3-5 s") |
| Warm-up / measured | 60 s warm-up (JIT, pools, caches), then **300 s** measured; requests started in the warm-up are not counted | steady state |
| Background | the real dispatcher (poll 500 ms), inbound reprocessor and emulator run normally; the seeded in-flight tasks (about 2 %) complete in the first seconds | the load must not be measured on an idle system |

From this model the expected rate is about **13 requests/s** in total (12 initiators x 0.58/s + 5 operators x 0.83/s +
3 supervisors x 0.58/s: an action every 3 s plus polling). This is arithmetic of the model, written down before measuring,
to compare with what the run really produced.

## 3. Acceptance criteria (written before measuring)

The run **passes** if all of the following hold for the 300 s measured window on the 5000-task database:

| # | Criterion |
|---|---|
| C1 | Errors: **0 %** of requests end with a 4xx/5xx status or a network error / timeout (the script counts every non-2xx/3xx as an error; the profile sends only valid requests) |
| C2 | Reads (lists, task cards, the problem queue, the quarantine, the registry with filters, the audit, polling): **p95 < 300 ms**, p99 < 1000 ms, per endpoint |
| C3 | Creating a task (`POST /api/tasks`, including the replay with the same key): **p95 < 500 ms**; similar-task hint: p95 < 300 ms |
| C4 | The two heavy rare actions, the completion report and starting a reconciliation: **p95 < 2000 ms** |
| C5 | The independent sensor of the emulator reports **`operationsExecutedMoreThanOnce = 0`** at the end (nothing was executed twice under load; D03/D08) |
| C6 | The app stays up for the whole run (no restart, the run ends normally) |

Informational, not pass/fail: with 50000 tasks (10x) reads should still have p95 < 500 ms; where they do not, the slow
query is named in section 7.
