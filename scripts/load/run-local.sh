#!/usr/bin/env bash
# Reproducible local load run without Docker (docs/performance.md): creates two scratch databases on a local PostgreSQL,
# starts the emulator and the app (demo profile, seeded on first start) from the built jars, runs scripts/load/load.mjs,
# then stops what it started and drops the databases.
#
#   ./gradlew :app:bootJar :emulator:bootJar
#   scripts/load/run-local.sh [seed-tasks=5000] [duration-s=300] [warmup-s=60] [db-suffix=_load] [label]
#
# Needs: psql and a PostgreSQL 17 at localhost:5434 (override with PGPORT), user postgres without a password; node 24.
# The databases are `exchange_hub<suffix>` and `emulator<suffix>`; they are dropped at the start and at the end.
# Result: build/load-<seed-tasks>.json, logs in build/load-run/.
set -euo pipefail

SEED=${1:-5000}
DURATION=${2:-300}
WARMUP=${3:-60}
SUF=${4:-_load}
LABEL=${5:-"$SEED tasks"}
PGPORT=${PGPORT:-5434}
APP_PORT=18280
EMU_PORT=18281
APP_DB="exchange_hub$SUF"
EMU_DB="emulator$SUF"
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
RUN="$ROOT/build/load-run"
mkdir -p "$RUN"
APP_JAR=$(ls "$ROOT"/app/build/libs/app-*.jar 2>/dev/null | grep -v -- -plain | head -1 || true)
EMU_JAR=$(ls "$ROOT"/emulator/build/libs/emulator-*.jar 2>/dev/null | grep -v -- -plain | head -1 || true)
if [ -z "$APP_JAR" ] || [ -z "$EMU_JAR" ]; then echo "no jars: run  ./gradlew :app:bootJar :emulator:bootJar  first" >&2; exit 1; fi
psqlc() { psql -h localhost -p "$PGPORT" -U postgres -v ON_ERROR_STOP=1 -q "$@"; }

PIDS=()
cleanup() {
  for p in "${PIDS[@]:-}"; do [ -n "$p" ] && kill "$p" 2>/dev/null || true; done
  sleep 2
  psqlc -c "drop database if exists $APP_DB with (force)" -c "drop database if exists $EMU_DB with (force)" >/dev/null 2>&1 || true
}
trap cleanup EXIT

psqlc -c "drop database if exists $APP_DB with (force)" -c "drop database if exists $EMU_DB with (force)"
psqlc -c "create database $APP_DB" -c "create database $EMU_DB"

export INBOUND_HMAC_SECRET=DEMO-ONLY-inbound-hmac-secret-not-for-production
export EMULATOR_CLIENT_TOKEN=DEMO-ONLY-emulator-client-token
export EMULATOR_ADMIN_TOKEN=DEMO-ONLY-emulator-admin-token
export SPRING_PROFILES_ACTIVE=demo

EMULATOR_PORT=$EMU_PORT EMULATOR_DB_URL="jdbc:postgresql://localhost:$PGPORT/$EMU_DB" EMULATOR_DB_USER=postgres EMULATOR_DB_PASSWORD= \
  EMULATOR_CALLBACK_URL="http://localhost:$APP_PORT/api/inbound/results" \
  java -jar "$EMU_JAR" >"$RUN/emulator.log" 2>&1 &
PIDS+=($!)
for _ in $(seq 60); do curl -fsS "http://localhost:$EMU_PORT/actuator/health" >/dev/null 2>&1 && break; sleep 1; done

APP_PORT=$APP_PORT APP_DB_URL="jdbc:postgresql://localhost:$PGPORT/$APP_DB" APP_DB_USER=postgres APP_DB_PASSWORD= \
  EMULATOR_BASE_URL="http://localhost:$EMU_PORT" DEMO_SEED_TASKS=$SEED \
  java -jar "$APP_JAR" >"$RUN/app.log" 2>&1 &
PIDS+=($!)
# the seed runs after the web server is up: wait for its log line, not for the health endpoint
for _ in $(seq 600); do grep -q "Demo seed" "$RUN/app.log" 2>/dev/null && break; sleep 1; done
grep "Demo seed" "$RUN/app.log" | sed 's/^.*Demo seed/Demo seed/'
curl -fsS "http://localhost:$APP_PORT/actuator/health" >/dev/null

# let the in-flight seeded tasks finish before measuring
sleep 5
if [ "$DURATION" = "0" ]; then
  # no load: keep the seeded stack for HOLD seconds (default 900), e.g. to run EXPLAIN against exchange_hub$SUF
  echo "stack is up (app :$APP_PORT, databases $APP_DB / $EMU_DB); holding for ${HOLD:-900} s"
  sleep "${HOLD:-900}"
  exit 0
fi
cd "$ROOT"   # the result keeps the relative path build/load-N.json (no local path in committed results)
node scripts/load/load.mjs --app "http://localhost:$APP_PORT" --emulator "http://localhost:$EMU_PORT" \
  --duration "$DURATION" --warmup "$WARMUP" --label "$LABEL" --out "build/load-$SEED.json"
