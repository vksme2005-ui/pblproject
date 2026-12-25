# Tests

| Suite | Location | Run |
|---|---|---|
| SQL migrations + RLS (real PostgreSQL, stubbed `auth`/`storage`) | `tests/backend/sql/` | `tests/backend/sql/run.sh` (as a non-root user) |
| Edge Functions (handlers, provider adapters, routing, CSV) | `tests/backend/functions/` | `DENO=deno tests/backend/functions/run.sh` |
| Android JVM unit tests (domain, DTO mappers, error mapping) | `android/app/src/test/` | Android Studio / `gradlew testDebugUnitTest`, or `scripts/test_android_jvm.sh` without the SDK |
| Android static validation | `scripts/validate_android.py` | `python3 scripts/validate_android.py` |

`scripts/run_all_checks.sh` runs all four.
