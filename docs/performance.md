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

## 4. Environment

Everything ran on **one machine**, load generator, application, emulator and both PostgreSQL databases together (no Docker on
it, see section 9).

| Item | Value (read from the machine, not assumed) |
|---|---|
| OS | Windows Server (Node `os`: `Windows_NT 10.0.26100`) |
| CPU | 8 logical CPUs, Intel Xeon Gold 6336Y @ 2.40 GHz |
| RAM | 34 359 115 776 bytes (32 GiB) |
| Java | OpenJDK 25.0.5.1 (Temurin), default JVM options (default heap), one JVM for the app, one for the emulator |
| PostgreSQL | 17.6, one local server on `localhost:5434`, default settings (`shared_buffers` 128MB, `max_connections` 200); the app and the emulator use separate databases (`exchange_hub_load`, `emulator_load`) |
| Node | v24.18.0 (load generator, plain `fetch`) |
| App / emulator | the built jars of this branch, profile `demo` (the compose profile), ports 18280 / 18281, real time, real dispatcher and callbacks |
| Seed | `DemoDataSeeder`, 5000 tasks (59 506 app rows, 4705 emulator operations) or 50000 tasks (594 749 rows, 47 050 operations) |

The machine was **not dedicated**: other work (builds and tests of parallel sessions on the same server) may have run at the
same time. That adds noise; see section 9.

## 5. How to reproduce

```
./gradlew :app:bootJar :emulator:bootJar
scripts/load/run-local.sh 5000 300 60          # seed 5000, 300 s measured after a 60 s warm-up -> build/load-5000.json
scripts/load/run-local.sh 50000 300 60         # the 10x run -> build/load-50000.json
scripts/load/run-local.sh 5000 0 0             # no load: keep the seeded stack up for 15 min (HOLD=seconds), e.g. for EXPLAIN
```

`run-local.sh` creates the scratch databases `exchange_hub_load` / `emulator_load` (PostgreSQL on `localhost:5434`, user
`postgres`, no password, override the port with `PGPORT`), starts the emulator and the app with the demo secrets from
`compose.yaml`, waits for the seed, runs `scripts/load/load.mjs`, stops what it started and drops the databases. Against an
already running stack (for example `docker compose up`) only the script is needed:

```
node scripts/load/load.mjs --app http://localhost:8080 --emulator http://localhost:8081 --duration 300 --warmup 60
```

Options: `--initiators/--operators/--supervisors` (12/5/3), `--think-ms` (3000), `--poll-ms` (4000), `--out`. The script
prints a markdown table and writes the full JSON (per endpoint count, errors, status codes, p50/p95/p99/max, throughput; the
emulator's counters before and after; the machine facts). The result files of the runs below are in
`docs/performance-results/`. The seed has a fixed random seed and fixed ids, the load script uses `Math.random`, so two runs
have the same data but not the same request sequence.

## 6. Results

Four complete runs, each 300 s measured after 60 s warm-up, 20 virtual users, **0 errors in all four**. "Before" is the code
without the two `updated_at` indexes, "after" is the final code (section 7). Times are milliseconds, `p50 / p95`.

| Endpoint | 5000 before | **5000 final** | 50000 before | 50000 after |
|---|---:|---:|---:|---:|
| GET /api/audit | 26.7 / 77.4 | 25.9 / 45.3 | 34.1 / 207.1 | 49.8 / 439.2 |
| GET /api/audit?taskId | 19.2 / 38.6 | 22.5 / 38.5 | 15.2 / 36.2 | 21.1 / 66.5 |
| GET /api/operator/quarantine | 21.8 / 49 | 19.1 / 37.9 | 15.4 / 33.1 | 21.6 / 60.3 |
| GET /api/operator/queue | 28.1 / 64.5 | 27.6 / 50.5 | 46.6 / 79 | 51 / 97.8 |
| GET /api/operator/tasks/{id} (card) | 25.9 / 53.9 | 25.2 / 47.6 | 24.2 / 52 | 27.7 / 90.7 |
| GET /api/reconciliation/runs/latest | 20.6 / 44.6 | 23 / 37 | 20.2 / 86.6 | 30.9 / 80 |
| GET /api/reports/completion | 46.5 / 87.1 | 42.5 / 59.3 | 63.9 / 121.1 | 75 / 133.5 |
| GET /api/tasks (own, filter) | 23.5 / 61.2 | 23.1 / 43.4 | 24.4 / 52.8 | 33.6 / 99.4 |
| GET /api/tasks (own, page) | 23.2 / 48.6 | 24.3 / 42.2 | 36.6 / 62.2 | 42.4 / 102.4 |
| GET /api/tasks (registry, filter/page) | 25.7 / 59.9 | 24.9 / 49.4 | 38.2 / 104.7 | 38.8 / 96.5 |
| GET /api/tasks/{id} | 19.3 / 40.4 | 21.6 / 40.3 | 14.9 / 34.5 | 20.7 / 66.7 |
| GET /api/tasks/{id} (own new) | 17.5 / 50.2 | 20.5 / 46 | 14.7 / 31.5 | 21.2 / 63 |
| poll: integration status | 19.3 / 45.3 | 20.2 / 40.1 | 13.8 / 34.8 | 19.8 / 61.1 |
| **poll: my tasks** | 29.2 / 60.7 | 23.5 / 43 | **86.8 / 126.5** | **39.6 / 113.6** |
| **poll: registry** | 35.1 / 84 | 24.3 / 44.2 | **127.6 / 186.2** | **43.6 / 103** |
| POST /api/reconciliation/runs | 1427 / 1741 | 977 / 1345 | 6885 / 7237 | 6991 / 9843 |
| POST /api/tasks (create) | 33.7 / 81.9 | 31.5 / 53.7 | 25.9 / 54.1 | 33.3 / 102.6 |
| POST /api/tasks (replay) | 18.4 / 47.9 | 16.5 / 36.9 | 16.9 / 51.9 | 19.7 / 49.9 |
| POST /api/tasks/similar | 17.6 / 43.8 | 20.7 / 42.2 | 17.5 / 34.2 | 17.7 / 63.2 |
| **All requests** | 25.7 / 60.1 | **24.1 / 46.4** | 39.7 / 126.2 | 36.7 / 103.6 |

| Run | Requests | Errors | Throughput | p99 (all) | max (all) | `operationsExecutedMoreThanOnce` |
|---|---:|---:|---:|---:|---:|---:|
| 5000 before | 3876 | 0 | 12.9 req/s | 99.5 | 1741 | 0 |
| **5000 final** | 3871 | 0 | 12.9 req/s | 64.3 | 1345 | 0 |
| 50000 before | 3868 | 0 | 12.9 req/s | 167.7 | 7237 | 0 |
| 50000 after | 3854 | 0 | 12.8 req/s | 186.9 | 9843 | 0 |

The throughput matches the model of section 2 (13 req/s expected, 12.8-12.9 measured): the users are thinking, not waiting.
Notes on honesty: the "5000 before" run was made before two fixes that came out of these runs (the seed order, below, and the
script making one reconciliation before the start); the first "5000 final" attempt on the final jar had 18 errors, all of
them `404 GET /api/reconciliation/runs/latest` before any run existed, which is a flaw of the script, not of the service; it
was fixed and the run repeated (the table shows the repeat). Each configuration was measured **once**: differences of tens
of percent on endpoints the change did not touch (compare the 50000 "before" and "after" columns) are noise, not effects.

## 7. Verdict, bottlenecks, the index change

### Criteria on the 5000-task database (final run)

| # | Result |
|---|---|
| C1 errors 0 % | **pass**: 0 of 3871 |
| C2 reads p95 < 300 ms, p99 < 1000 ms | **pass**: the worst read p95 is 59.3 ms (completion report), the worst read p99 is 114 ms (registry) |
| C3 create p95 < 500 ms, similar p95 < 300 ms | **pass**: 53.7 ms and 42.2 ms |
| C4 report and reconciliation p95 < 2000 ms | **pass**: 59.3 ms and 1345 ms (the "before" run: 1741 ms, close to the limit) |
| C5 `operationsExecutedMoreThanOnce = 0` | **pass**: 0 after 4972 operations and 4972 executions |
| C6 app up for the whole run | **pass** |

The "5000 before" run passes as well.

### Informational: 50000 tasks (10x)

Reads: p95 stays below 500 ms in both runs (the worst, `GET /api/audit`, is 207 ms before and 439 ms after, a single
second run on a noisy machine, not an effect of the change). **Starting a reconciliation fails the 2000 ms criterion:
about 7 s p50, up to 9.8 s.**

### Bottleneck 1: the `updated_at` sort (fixed with two indexes, H25)

The task registry and the lists the screens poll every 4 s use `sort=updatedAt,desc`. There was no index for it, so each poll
read and sorted all rows of the initiator (30 000 of 50 000 at that size). On 50000 tasks the polls had p50 87 ms (own tasks)
and 128 ms (registry) against 29 and 35 ms on 5000 tasks. Two indexes, in `V1__init.sql` (pre-release, edited in place, no
columns or constraints):

```sql
create index ix_tasks_initiator_updated on tasks (initiator_id, updated_at desc, id);
create index ix_tasks_updated on tasks (updated_at desc, id);
```

`EXPLAIN (ANALYZE, BUFFERS)` of the queries the app runs, on the seeded database. Q1 is the initiator's poll
(`where t.initiator_id = ? order by t.updated_at desc, t.id limit 20`), Q2 the registry poll (the same without the filter).
Execution time in ms; the "before" figures of 50000 are two consecutive runs. EXPLAIN ANALYZE itself is slow on this machine
(the plain sequential scans took 1.1-2.5 s under it, while the app answered the same polls in 87-128 ms), so compare the
plans and the ratio, not the absolute numbers with the API latencies.

| Query | Database | Before (plan) | After (plan) |
|---|---|---|---|
| Q1 own tasks by `updated_at` | 50000 | **1126 / 1460**, Seq Scan on `tasks` (29 933 rows) + top-N heapsort, 1835 buffers | **2.4**, Index Only Scan `ix_tasks_initiator_updated`, 20 rows, 21 buffers |
| Q2 registry by `updated_at` | 50000 | **2457 / 2162**, Seq Scan (50 000 rows) + top-N heapsort, 1835 buffers | **1.3**, Index Scan `ix_tasks_updated`, 20 rows, 13 buffers |
| Q1 | 5000 | 99.2, Seq Scan (3004 rows) + heapsort | 1.9, Index Only Scan |
| Q2 | 5000 | 190.7, Seq Scan (5000 rows) + heapsort | 1.6, Index Scan |
| Q3 own tasks by `created_at` (default sort), page 5 | 50000 / 5000 | 169 and 11 / 9.7, already `ix_tasks_initiator_created` + incremental sort | 17.6 / 13.6, unchanged plan (no index needed) |
| Q4 reconciliation scope (spec §8) | 50000 / 5000 | 276 and 174 / 16.7, Seq Scan | 122 / 11.3, Bitmap Heap Scan with `ix_tasks_updated` among the indexes |

Effect in the load run on 50000 tasks (a single run each, see the note above): `poll: my tasks` p50 87 -> 40 ms, p95 127 ->
114 ms; `poll: registry` p50 128 -> 44 ms, p95 186 -> 103 ms. On 5000 tasks the final run has all polls at p50 23-24 ms. The
other endpoints of the 50000 "after" run are not faster; they are as noisy as they were.

### Bottleneck 2: a reconciliation run is slow at 50000 (not changed, reported)

`POST /api/reconciliation/runs` is synchronous and its time grows with the scope (unfinished tasks, flagged ones and the
final ones of the last 24 hours, at most 10 000): 977-1489 ms for about 190 tasks (5000 database), 6.9-9.8 s for about 1800
(50000). Measured separately on the 5000 stack, **one `status-batch` request of 500 keys to the emulator takes 2.0-2.8 s**
(4-6 ms per key); that is the dominant part. The scope query itself is 11-17 ms (Q4) and the comparison and inserts of the
app are small. The emulator is a stand-in whose batch endpoint does several queries per key, so the number is a property of
this emulator, not of the future real system; what it shows is that the action is linear in the scope and runs inside one HTTP
request. A run at the limit of 10 000 tasks would take on the order of tens of seconds (extrapolation, not measured). Nothing
was changed in this PR (it is the emulator's code and D07's behaviour); if the volume grows, make the run asynchronous or
narrow its scope.

### Bug found by the load run and fixed

The seed wrote the emulator first; the emulator executed the seeded in-flight operations within a second and called the app
back while the app rows were still being written, so 14 callbacks went to the quarantine as `UNKNOWN_OPERATION`. The seeder now
sends the in-flight operations after the app rows are committed (commit `fix(demo): seed the in-flight operations ...`); a
live reconciliation right after the start then finds exactly the 9 deliberate items.

## 8. Interpretation: what this is enough for

* **The assignment's reference** (5000 tasks, 20 simultaneous users who read, create and poll) is served with large margin: on
  the final 5000-task run every endpoint except the reconciliation has p95 < 60 ms, 0 errors, against criteria of 300 and 500 ms.
  The service was running at about 13 requests/s (it is the arithmetic of 20 people with a 3 s pause plus 4 s polling) and
  used a small part of an 8-CPU machine shared with the database, the emulator and the load generator.
* **Ten times the data** (50000 tasks) is still comfortable for reading, creating and polling (p95 about 100 ms) once the
  `updated_at` sort has its indexes. The first thing that does not scale linearly is the reconciliation run (section 7).
* **What was not measured:** the point where the service breaks. One load level (the profile of section 2) was run; there is
  no stress or soak test, so no statement about 50, 100 or 1000 users, and none about long uptime. What would likely come
  first (from the code and the numbers above, not measured): the reconciliation scope; `count(*)` and `offset` paging on very
  deep pages of a registry that large; the connection pool (Hikari default 10) if many users act at once; the dispatcher and
  the emulator under a large burst of new tasks (the profile creates about 0.6 tasks/s).
* **For what work it is enough:** an operations team of a few dozen people on an order-of-5000-to-50000-task registry with an
  external system of the speed of the emulator, one application instance. A burst workload (thousands of tasks created at once)
  is a different test and is not covered.

## 9. Limitations

* **One machine, Windows, no Docker.** Load generator, app, emulator and PostgreSQL share 8 CPUs and the disk; there is no
  network between them. A deployed system has latencies this does not show (and a load generator that does not steal CPU).
* **The machine was not quiet.** Parallel sessions were building and testing in the same server while some runs were going.
  Individual p95 and max values of one run can be 2x noise (section 6 shows it); each configuration was run once, no
  confidence intervals.
* **Default settings:** PostgreSQL `shared_buffers` 128MB, default JVM heap, default Hikari pool; nothing was tuned.
* **The seed is synthetic** (two initiator users, `initiator1` and `initiator2`, hold all 5000 tasks, 60/40; the
  history is generated with a fixed random seed). Real data would be less even. The ids of seeded inbound messages in the app
  are the app's own (the emulator's seed endpoint takes no message ids), so they differ from the emulator's message log; this
  does not affect the measured paths.
* **Closed-loop users with think time**, not an open arrival rate; the numbers describe people at screens, not an API client
  that fires as fast as it can.
* **The emulator is a stand-in** for the external system: its speed (and the reconciliation batch cost) is its own.
* EXPLAIN ANALYZE timings on this machine are inflated by the timer (section 7); the plans and ratios are the evidence.
