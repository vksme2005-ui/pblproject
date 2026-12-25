#!/usr/bin/env bash
# Runs every check that does not need the Android SDK or a Supabase project.
#   1. Android static validation (resources, bindings, nav args, imports)
#   2. Pure-JVM Android unit tests (domain, DTOs, mappers, error mapping)
#   3. Edge Functions: deno check + lint + tests
#   4. SQL migrations + RLS tests on a throwaway PostgreSQL (run as a non-root user)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
echo "== 1. Android static validation";   python3 "$ROOT/scripts/validate_android.py"
echo "== 2. Android JVM unit tests";      "$ROOT/scripts/test_android_jvm.sh"
echo "== 3. Edge Functions";              "$ROOT/tests/backend/functions/run.sh"
echo "== 4. SQL + RLS";                   "$ROOT/tests/backend/sql/run.sh"
echo "All checks passed."
