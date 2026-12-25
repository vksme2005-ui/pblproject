# Setup

## 1. Supabase
Hosted project: **jzhrjnzvwnkufkmzhigq**. Prepared scripts (each shows what it will do and asks you
to type the project ref before writing anything):
* `scripts\supabase_db_setup.ps1` – link, migration list, dry run, then `db push --include-seed`
* `scripts\deploy_functions.ps1` – checks `functions\.env`, uploads secrets, deploys the 4 functions

Manual steps (equivalent):
1. Create a project at supabase.com (or run locally: install the Supabase CLI + Docker, then `cd backend && supabase start`).
2. Link and push the schema:
   ```
   cd backend
   supabase link --project-ref YOUR-PROJECT-REF
   supabase db push                # applies migrations/
   supabase db execute --file supabase/seed/seed.sql   # or paste seed.sql into the SQL editor
   ```
3. Auth → Providers → Email: enable. Decide whether email confirmation is required (the app handles both).
4. Edge Function secrets — copy `supabase/functions/.env.example` to `supabase/functions/.env`, add at least one provider key, then:
   ```
   supabase secrets set --env-file supabase/functions/.env
   supabase functions deploy ai-chat ai-providers inspection-summary generate-report
   ```

## 2. Android
1. Open **`TwinView-2.0/android`** in Android Studio (same AGP 9.4.1 / Gradle 9.6 toolchain as TwinView 1.x).
2. Copy `android/local.properties.example` values into `android/local.properties`:
   `SUPABASE_URL`, `SUPABASE_ANON_KEY` (Project Settings → API). For the local stack on the emulator use `http://10.0.2.2:54321`.
3. Sync Gradle, run `app`. Unit tests: `./gradlew testDebugUnitTest`; lint: `./gradlew lintDebug`.

## 3. Checks without the SDK
`scripts/run_all_checks.sh` (needs Python 3, Deno 2, PostgreSQL 15+ binaries, and a Gradle 8.x distribution for the bundled Kotlin compiler).
