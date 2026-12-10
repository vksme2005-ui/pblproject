#!/usr/bin/env bash
# Applies the Supabase migrations + seed to a throwaway local PostgreSQL cluster
# (with stubbed auth/storage schemas) and runs the RLS test suite.
# Requires PostgreSQL 15+ binaries (initdb, pg_ctl, psql). Does not touch Supabase.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
PGBIN="${PGBIN:-$(dirname "$(ls /usr/lib/postgresql/*/bin/initdb 2>/dev/null | sort -V | tail -1)")}"
WORK="$(mktemp -d)"
PORT="${PGPORT_TEST:-55432}"
cleanup() { "$PGBIN/pg_ctl" -D "$WORK/data" stop -m immediate >/dev/null 2>&1 || true; rm -rf "$WORK"; }
trap cleanup EXIT
"$PGBIN/initdb" -D "$WORK/data" -U postgres --auth=trust >/dev/null
"$PGBIN/pg_ctl" -D "$WORK/data" -o "-p $PORT -k $WORK -c listen_addresses=''" -l "$WORK/log" start >/dev/null
PSQL=(psql -h "$WORK" -p "$PORT" -U postgres -d postgres -v ON_ERROR_STOP=1 -q)
"${PSQL[@]}" -f "$HERE/00_supabase_stub.sql"
"${PSQL[@]}" -f "$HERE/05_preexisting_user.sql"
for f in "$ROOT"/backend/supabase/migrations/*.sql; do
  echo "migrate: $(basename "$f")"
  "${PSQL[@]}" -f "$f"
done
if [ "${WITH_PROPOSED:-0}" = "1" ]; then
  echo "proposed migration: preflight / existing-bucket scenarios (rolled back)"
  "$HERE/96_recognition_preflight_tests.sh" "${PSQL[@]}"
  for f in "$ROOT"/backend/supabase/proposed/*.sql; do
    echo "proposed (local only): $(basename "$f")"
    "${PSQL[@]}" -f "$f"
  done
fi
echo "re-apply: 20261208000900_backfill_profiles.sql (must be idempotent)"
"${PSQL[@]}" -f "$ROOT/backend/supabase/migrations/20261208000900_backfill_profiles.sql"
"${PSQL[@]}" -f "$ROOT/backend/supabase/seed/seed.sql"
"${PSQL[@]}" -f "$HERE/90_rls_tests.sql"
"${PSQL[@]}" -f "$HERE/95_privileges_tests.sql"
if [ "${WITH_PROPOSED:-0}" = "1" ]; then
  "${PSQL[@]}" -f "$HERE/97_recognition_tests.sql"
fi
echo "SQL tests passed${WITH_PROPOSED:+ (WITH_PROPOSED=$WITH_PROPOSED)}"
