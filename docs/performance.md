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
| Operator actions | problem queue with and without a problem filter (25), task card with attempts, messages and audit (25), registry with filters and deep pages (25), quarantine list (15), latest reconciliation (3), **start a reconciliation (1)**, then wait for it to complete (the virtual operator polls every 250 ms, not beyond the end of the window) | the operator's day; reconciliation is a rare but heavy action and is included on purpose |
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
| C4 | The completion report: **p95 < 2000 ms**. Since H30 a reconciliation is a background run, so it has two lines: **starting** it (`POST /api/reconciliation/runs`, answers 202) is a normal write, **p95 < 300 ms**; the **time to complete** (`reconciliation: time to complete`) is informational, no criterion (it grows with the scope, see Bottleneck 2). The time to complete is the server's own `finishedAt - startedAt` of the run, so it is not rounded by the poll step |
| C5 | The independent sensor of the emulator reports **`operationsExecutedMoreThanOnce = 0`** at the end (nothing was executed twice under load; D03/D08) |
| C6 | The app stays up for the whole run (no restart, the run ends normally) |

Informational, not pass/fail: with 50000 tasks (10x) reads should still have p95 < 500 ms; where they do not, the slow
query is named in section 7.

## 3a. Основной замер — CI, стандартный раннер

The assignment asks for reproducible conditions. The local machine below is shared with other work (the p95 of one endpoint
varied by about 40 % between runs), so the **main numbers come from a manually started CI run on a standard GitHub-hosted
runner** (`ubuntu-24.04`), against the real `docker compose` stack (the same images a reviewer starts). The local runs
(sections 4-6) stay as an additional, honest second source.

**Status: run once** — [https://github.com/INextYP/exchange-hub/actions/runs/51348475424](https://github.com/INextYP/exchange-hub/actions/runs/51348475424) (2026-12-23, commit `c4bcc0b`, the merge of PR8). The artifact `load-results` of
that run holds the result and the runner characteristics; copies are in `docs/performance-results/ci-5000.json` and
`docs/performance-results/ci-5000-runner.txt`.

### How to run it again

GitHub -> **Actions** -> workflow **load** -> **Run workflow**. Inputs: seed tasks (default 5000), virtual users (20),
measured seconds (300), warm-up seconds (60). The workflow is only started by hand, never on a pull request, and is not a
required check. It builds and starts `app` + `emulator` (+ their two PostgreSQL containers) with `docker compose up --build
--wait`, `DEMO_SEED_TASKS` set from the input, prints the runner characteristics, runs `scripts/load/load.mjs` against
`localhost:8080` / `:8081` and uploads the artifact **`load-results`**:

| File | Content |
|---|---|
| `runner.txt` | runner image and version (`ImageOS`, `ImageVersion`), `nproc`, CPU model, `free -h`, `uname -a`, Docker and Node versions, the inputs, the commit |
| `load-result.md` | the markdown table (per endpoint count, errors, p50 / p95 / p99 / max, req/s) |
| `load-result.json` | the full result (status codes, emulator counters before / after, `operationsExecutedMoreThanOnce`) |

The load generator, the application, the emulator and both databases run on the same runner VM (as locally), so the numbers
include their competition for the CPUs; the runner characteristics are in `runner.txt`.

### Results of the CI run

Run: [51348475424](https://github.com/INextYP/exchange-hub/actions/runs/51348475424), 2026-12-23, commit `c4bcc0b` · Runner: GitHub-hosted `ubuntu-24.04` (image ubuntu24 20261129.29.1),
4 vCPU AMD EPYC 9V45, 15 GiB RAM, Docker 28.0.4, Node 24.22.3 · Seed 5000 (4709 emulator operations before the run), 20 users
(12 initiators, 5 operators, 3 supervisors), 300 s after 60 s warm-up, one run.

| Endpoint | Count | Errors | p50 ms | p95 ms | p99 ms | max ms | req/s |
|---|---:|---:|---:|---:|---:|---:|---:|
| GET /api/audit | 62 | 0 | 2.4 | 3.6 | 5.2 | 5.2 | 0.2 |
| GET /api/audit?taskId | 34 | 0 | 1.7 | 2.7 | 3.5 | 3.5 | 0.1 |
| GET /api/operator/quarantine | 75 | 0 | 1.4 | 2.6 | 3.3 | 3.3 | 0.3 |
| GET /api/operator/queue | 494 | 0 | 2.8 | 4.1 | 5.3 | 6.4 | 1.6 |
| GET /api/operator/tasks/{id} (card) | 168 | 0 | 1.9 | 3.2 | 3.8 | 6 | 0.6 |
| GET /api/reconciliation/runs/latest | 28 | 0 | 1.4 | 2.9 | 3.9 | 3.9 | 0.1 |
| GET /api/reports/completion | 61 | 0 | 6 | 8.3 | 8.7 | 8.7 | 0.2 |
| GET /api/tasks (own, filter) | 118 | 0 | 2.3 | 3.8 | 4.9 | 5.9 | 0.4 |
| GET /api/tasks (own, page) | 389 | 0 | 1.9 | 3.2 | 4.3 | 6.4 | 1.3 |
| GET /api/tasks (registry, filter/page) | 264 | 0 | 2.5 | 4.2 | 5.8 | 7.6 | 0.9 |
| GET /api/tasks/{id} | 297 | 0 | 1.3 | 2.6 | 5.8 | 8.3 | 1 |
| GET /api/tasks/{id} (own new) | 107 | 0 | 1.4 | 2.5 | 2.7 | 5.1 | 0.4 |
| poll: integration status | 375 | 0 | 1.5 | 2.5 | 3.4 | 4.8 | 1.3 |
| poll: my tasks | 900 | 0 | 1.9 | 3.1 | 3.8 | 7.8 | 3 |
| poll: registry | 225 | 0 | 2 | 3.1 | 3.9 | 6 | 0.8 |
| POST /api/reconciliation/runs | 3 | 0 | 2 | 3.3 | 3.3 | 3.3 | 0 |
| POST /api/tasks (create) | 202 | 0 | 2.9 | 4.7 | 6.3 | 7.6 | 0.7 |
| POST /api/tasks (replay) | 24 | 0 | 1.8 | 3.9 | 4.3 | 4.3 | 0.1 |
| POST /api/tasks/similar | 103 | 0 | 1.7 | 3.2 | 4.9 | 6.1 | 0.3 |
| reconciliation: time to complete (server startedAt to finishedAt) | 3 | 0 | 91 | 123 | 123 | 123 | 0 |
| **All requests** | 3932 | 0 | 2.1 | 3.8 | 6.1 | 123 | 13.1 |

The "All requests" row is the script's summary: it also contains the 3 samples of the pseudo-endpoint «reconciliation: time to complete» (so 3929 HTTP requests plus 3 reconciliation times), and its max of 123 ms is a reconciliation time, not a request; the per-endpoint rows above are unaffected.

Emulator: 4986 operations, 4986 executions, `operationsExecutedMoreThanOnce = 0`; `inFlightAtEnd` 0.

| Criterion | CI run |
|---|---|
| C1 errors 0 % | **pass**: 0 of 3929 HTTP requests |
| C2 reads p95 < 300 ms, p99 < 1000 ms | **pass**: the worst read p95 is 4.2 ms (registry with filters), the worst read p99 5.8 ms |
| C3 create p95 < 500 ms, similar p95 < 300 ms | **pass**: 4.7 ms and 3.2 ms |
| C4 report p95 < 2000 ms, reconciliation start p95 < 300 ms | **pass**: report 8.3 ms; start (202) 3.3 ms — only 3 starts in the measured window (6 in the whole run with the warm-up, all completed, none refused as running), so it is the maximum of 3, not a percentile. Time to complete (informational): 91-123 ms over 3 runs |
| C5 `operationsExecutedMoreThanOnce = 0` | **pass**: 0 after 4986 operations |
| C6 app up for the whole run | **pass**: the workflow finished normally |

Why it is an order of magnitude faster than the local runs (p95 3.8 ms against 46-65 ms): on the runner nothing else competes
for the CPUs, PostgreSQL runs on Linux in a container, and the stack is the compose images; locally the same four processes
shared a Windows machine with other agents' builds. This is one run; the local runs below are the second, noisier source,
and the bottleneck analysis (plans, indexes, count cap) does not depend on the machine.

## 4. Additional: the local machine, environment

Everything below (sections 4-6) was measured locally and is **additional** to section 3a. Everything ran on **one machine**, load generator, application, emulator and both PostgreSQL databases together (no Docker on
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

## 5. How to reproduce locally (additional)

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

## 6. Additional: local machine, results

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
| POST /api/reconciliation/runs (до H30, синхронный запуск: время всего прогона) | 1427 / 1741 | 977 / 1345 | 6885 / 7237 | 6991 / 9843 |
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

Two more runs after the capped list count (section 7, H29), same conditions, 0 errors, `inFlightAtEnd` 0, `operationsExecutedMoreThanOnce` 0
(`docs/performance-results/*-capped-count.json`). `p50 / p95` in ms; the reconciliation row is the **maximum** of 4 and 5 runs,
not a p95:

| Endpoint | **5000 capped count** | **50000 capped count** |
|---|---:|---:|
| GET /api/audit | 25.2 / 45.2 | 46.5 / 274.9 |
| GET /api/audit?taskId | 19.9 / 47.5 | 20.9 / 56.6 |
| GET /api/operator/quarantine | 21.6 / 51.5 | 16.8 / 38.7 |
| GET /api/operator/queue | 29.1 / 69.9 | 57.2 / 117.7 |
| GET /api/operator/tasks/{id} (card) | 30.4 / 60.7 | 29.8 / 86.4 |
| GET /api/reconciliation/runs/latest | 19.9 / 62.6 | 23.1 / 58.7 |
| GET /api/reports/completion | 45.4 / 122.9 | 85.6 / 172.6 |
| GET /api/tasks (own, filter) | 22.9 / 60.6 | 31.3 / 85.8 |
| GET /api/tasks (own, page) | 21.8 / 57.6 | 25.6 / 77 |
| GET /api/tasks (registry, filter/page) | 25.7 / 66.7 | 27 / 95.8 |
| GET /api/tasks/{id} | 18.9 / 52.1 | 21 / 64.1 |
| GET /api/tasks/{id} (own new) | 21.3 / 53.4 | 19 / 64.1 |
| poll: integration status | 18.6 / 57.5 | 18.3 / 58.1 |
| **poll: my tasks** | 22 / 58.2 | **23.4 / 73.1** |
| **poll: registry** | 23.7 / 57.4 | **25 / 73** |
| POST /api/reconciliation/runs (до H30, синхронный запуск: время всего прогона; max of 4 / of 5) | 1271 / 1697 | 9801 / 12086 |
| POST /api/tasks (create) | 37.4 / 94.2 | 39 / 96.5 |
| POST /api/tasks (replay) | 20 / 65 | 18.3 / 71.6 |
| POST /api/tasks/similar | 20.1 / 66.3 | 18.6 / 76.7 |
| **All requests** | 23.7 / 64.8 | 27.6 / 93.1 |

| Run | Requests | Errors | Throughput | p99 (all) | max (all) |
|---|---:|---:|---:|---:|---:|
| 5000 capped count | 3876 | 0 | 12.9 req/s | 105.2 | 1697 |
| 50000 capped count | 3850 | 0 | 12.8 req/s | 181 | 12086 |

The p50 of the 5000 capped-count run is 5-10 ms above "5000 final" on all endpoints, including those nothing touched: noise of
a busier machine, see section 7. The reconciliation p95 in the earlier four columns above is likewise the maximum of 4-5 runs
(n=4 at 5000, n=5 at 50000), not a percentile.

## 7. Verdict, bottlenecks, the index and count changes

> The verdicts below are judged on the **local** runs (the only numbers available when this was written). They are to be re-checked
> against the CI table of section 3a once `load.yml` has been run; the bottleneck analysis (plans, indexes, the count cap) does not depend on the machine.

Two PR8 changes came out of the runs: two indexes (H25) and a capped list count (H29). The "5000 final" and "50000 after"
columns of section 6 have the indexes; the "capped count" columns have both. The criteria below are judged on the latest
5000-task run (capped count); the earlier "5000 final" run passes them as well.

### Criteria on the 5000-task database (latest run, capped count)

| # | Result |
|---|---|
| C1 errors 0 % | **pass**: 0 of 3876 |
| C2 reads p95 < 300 ms, p99 < 1000 ms | **pass**: the worst read p95 is 69.9 ms (`GET /api/operator/queue`), the worst read p99 is 160.7 ms (operator task card); the report is judged under C4. In the earlier "5000 final" run the worst read p95 was also the queue, 50.5 ms |
| C3 create p95 < 500 ms, similar p95 < 300 ms | **pass**: 94.2 ms and 66.3 ms |
| C4 report p95 < 2000 ms (and, since H30, start p95 < 300 ms) | **pass** for the report: p95 122.9 ms. The start of a reconciliation was not measured on the asynchronous version locally: the 1697 ms of this run is the whole run on the synchronous endpoint before H30, the **maximum of only 4 runs** (n=4, not a percentile), and says nothing about the 202 start. Start latency and time to complete come from the CI run (section 3) |
| C5 `operationsExecutedMoreThanOnce = 0` | **pass**: 0 after 4964 operations and 4964 executions |
| C6 app up for the whole run | **pass** |

Every request that was still in flight when the window closed was awaited and counted (`inFlightAtEnd` in the JSON: 0 in
both capped-count runs). The capped-count 5000 run is slower on **all** endpoints than "5000 final", also on those the change
did not touch (`poll: integration status` p95 57.5 against 40.1 ms): the machine was busier. Read the two as the same level
of performance with noise of tens of percent, not as a regression; the earlier run is kept in the table for that reason.

### Informational: 50000 tasks (10x)

Reads: p95 stays below 500 ms; the worst is `GET /api/audit` with 275 ms (56 calls; 207 / 439 ms in the two earlier runs, so
that endpoint is just noisy and was not touched). **The whole reconciliation run on the synchronous endpoint (before H30) took p50 9.8 s,
maximum 12.1 s of 5 runs (7-10 s before), above the 2000 ms of the then C4; since H30 the start is a 202 and this is the time to complete (Bottleneck 2).**

### Bottleneck 1: the `updated_at` sort (fixed with two indexes, H25)

The task registry and the lists the screens poll every 4 s use `sort=updatedAt,desc`. There was no index for it, so each poll
read and sorted all rows of the initiator (30 000 of 50 000 at that size). On 50000 tasks the polls had p50 87 ms (own tasks)
and 128 ms (registry) against 29 and 35 ms on 5000 tasks. Two indexes, in `V1__init.sql` (pre-release, edited in place, no
columns or constraints):

```sql
create index ix_tasks_initiator_updated on tasks (initiator_id, updated_at desc, id);
create index ix_tasks_updated on tasks (updated_at desc, id);
```

**The SQL is exactly what `TaskService.list` runs** (copied from the code, the parameter is the id of `initiator1`): the page
is `TaskRepository.SELECT + where + order by t.updated_at desc, t.id limit 20 offset 0`, i.e.
`select t.*, u.username as initiator_name from tasks t join users u on u.id = t.initiator_id ...`. The plans of the first
version of this document came from a simplified `select t.id` query and claimed an Index Only Scan that the real query does not
use (it reads `t.*`); they were replaced by these. Files: `docs/performance-results/explain/*.txt` (the files of 5000 hold
the plans taken with timing on, whose times are inflated by the timer; the 5000 times in the table are from a second pass with
`timing off`, printed to the console and not saved; the 50000 files are `timing off` and match the table; plans and buffers are the
evidence either way). Execution time in ms, warm cache (second run), seeded database:

| Query (own = `initiator1`) | 50000 before the indexes | 50000 with the indexes | 5000 before | 5000 with |
|---|---|---|---|---|
| B1 page, own tasks by `updated_at` | **49.3**, Seq Scan on `tasks` (29 933 rows) + top-N heapsort, 1844 buffers | **0.15**, Index Scan `ix_tasks_initiator_updated`, 20 rows, 22 buffers | 7.2 | 0.22 |
| B2 page, registry by `updated_at` | **84.2**, Seq Scan (50 000 rows) + top-N heapsort, 1844 buffers | **0.21**, Index Scan `ix_tasks_updated`, 20 rows, 25 buffers | 8.4 | 0.24 |
| A1 `count(*)`, own tasks | 26.1, Seq Scan (29 933 rows), 1845 buffers | 20.9, the same Seq Scan, 1844 buffers | 2.4 | 2.1 |
| A2 `count(*)`, registry | 29.6, Seq Scan (50 000 rows), 1844 buffers | 38.5, the same, 1843 buffers | 1.9 | 2.5 |
| B3 own tasks by `created_at` (default sort) | not measured at 50000 | | 0.24 | 0.23, unchanged plan (`ix_tasks_initiator_created`) |

The indexes fix the page query (two orders of magnitude fewer buffers). They do nothing for `count(*)`: the planner uses
a Seq Scan for it with or without them, and it grew into the largest remaining cost of a poll: **20-40 ms and about 1840
buffers per request at 50000 rows**, twice per 4 s per open screen (own-tasks poll and registry poll). The first 50000 "after"
load run showed it: `poll: my tasks` p50 40 ms against 87 ms before the indexes, still above the 5000 level (23 ms).

Effect of the indexes in the load run on 50000 tasks (one run each): `poll: my tasks` p50 87 -> 40 ms, p95 127 -> 114 ms;
`poll: registry` p50 128 -> 44 ms, p95 186 -> 103 ms.

### Bottleneck 1b: the exact `count(*)` of a list (fixed without schema, H29)

Since the plan shows the count dominating, the list no longer counts exactly on big lists. `TaskService.list` counts at most
`max(1000, offset + size + 1)` rows (`select count(*) from (select 1 ... limit :cap) c`). When the count stays below the cap
it is exact (`totalExact: true`); at the cap `totalElements` is a lower bound (`totalExact: false`) and there is always one more
page, so the pager can go on. The contract (`TaskPage.totalExact`) and the pager ("Страница 3 · всего не менее 1000") follow; the
action-required counter of the initiator stays exact while it is below 1000 (it counts rejected tasks, usually a handful).

| Query | 50000, with the indexes | Plan |
|---|---|---|
| A1c capped count, own tasks | **0.93** (exact: 20.9) | Seq Scan stopped by the limit after 1000 rows, 63 buffers (1844 exact) |
| A2c capped count, registry | **0.91** (exact: 38.5) | Seq Scan stopped after 1000 rows, 39 buffers (1843 exact) |

The poll's database time goes from about 21+0.15 ms (own) and 38+0.2 ms (registry) to about 1 ms each. Load run on 50000 with
the capped count (column "50000 capped count" of section 6): `poll: my tasks` p50 **23.4 / p95 73.1 ms** (was 39.6 / 113.6
with the indexes only, 86.8 / 126.5 without) and `poll: registry` 25.0 / 73.0 ms (was 43.6 / 103 and 127.6 / 186.2): the
50000 polls now cost what they cost at 5000 tasks. The run is one measurement and the machine noise of tens of percent
applies, but the direction agrees with the plans. The cost: a registry with more than 1000 matches shows "more than 1000"
instead of a number; filters that narrow the list below the cap show the exact number again. Honest limit: the cap only
helps lists with 1000 or more matches. A selective filter with few matches still reads every row its plan reads, as the exact
count did; the most frequent such query, the initiator's action-required counter (polled every 4 s), is not in the load
profile and was not measured separately.

Tests: `sSeed9` (a 2500-task seed: first page `totalElements` 1000, `totalExact` false, page 49 has a page 50 after it, a
9-item filter is exact) and a Vitest test of the pager.


### Bottleneck 2: a reconciliation run is slow at 50000 (made a background run in H30; its duration is unchanged)

Before H30 `POST /api/reconciliation/runs` was synchronous and its time grew with the scope (unfinished tasks, flagged ones and the
final ones of the last 24 hours, at most 10 000): p50 of about 1.0-1.4 s for about 190 tasks (5000 database; 977 / 1427 / 1271 ms in the three runs), 6.9-9.8 s p50 for about
1800 (50000; maximum 12.1 s in the last run). Measured separately on the 5000 stack, **one `status-batch` request of 500 keys to the emulator takes 2.0-2.8 s**
(4-6 ms per key); that is the dominant part. The scope query itself is 11-17 ms (Q4) and the comparison and inserts of the
app are small. The emulator is a stand-in whose batch endpoint does several queries per key, so the number is a property of
this emulator, not of the future real system. A run at the limit of 10 000 tasks would take on the order of tens of seconds
(extrapolation, not measured).

**Done (H30, H31):** the run is a background job: the start answers 202 at once, one run exists at a time, the screen shows
"a run is going" and, beside the last completed result, a failed attempt with its reason. The **duration of a run stayed linear
in the scope** (the numbers above are its duration, not a request latency anymore), and it is measured as its own line,
`reconciliation: time to complete`, by `scripts/load/load.mjs` and in the CI run. Narrowing the scope remains open if the volume grows.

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
  first (from the code and the numbers above, not measured): the reconciliation scope; `offset` paging on very
  deep pages of a registry that large (the `count(*)` was capped, section 7); the connection pool (Hikari default 10) if many users act at once; the dispatcher and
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
* **Some deliberate discrepancies are artificial.** The 9 `RECON-*` tasks include ACCEPTED tasks with no active result-timeout
  status check. A running system cannot reach that state (after acceptance there is always such a check; the dispatcher would
  repair it), so the seed builds it on purpose to give the reconciliation something to find. It is a fixture, not a scenario.
* **Seeding is gated.** While a demo seed runs the dispatcher claims nothing (`DispatchGate`), so the first seconds after a start
  do not show dispatch work; the gate opens when the seed is done, skipped or failed.
