# TwinView 2.0 — Phase 2, Batch 1 report (Milestones 2 + 3)

Date: 2026-12-09. Status: implemented and tested locally. **The migration is NOT applied. Nothing was deployed.**

## 1. Milestone 2 — on-device OCR + nameplate parser

- **Engine:** ML Kit Text Recognition v2, standalone SDK, bundled Latin model (`com.google.mlkit:text-recognition:16.0.1`, the current release). Works offline; no google-services.json, no Firebase project, no FirebaseApp.
- **Flow:** capture → OpenCV processing → quality check → OCR → parser.
  - OCR runs automatically only for photos typed **Nameplate**. It reads the processed (deskewed, contrast-enhanced, cropped) copy, before the bitmap is released.
  - Component photos can be read on request ("Read text" in the photo details). Full-machine photos are never read.
  - The original photo is never touched. OCR failure is recorded as `ocr.status=failed`; the photo is kept.
  - Raw OCR is stored per photo in `ocr.json` (schema `twinview.ocr.v1`): blocks, lines and elements with text, confidence, bounding boxes, angle, engine/version, image variant and duration.
- **Parser** (`NameplateParser`, `tv-ocr-parser-1.0.1`, pure Kotlin):
  - **22 fields:** manufacturer, brand, model, serial, designation, kW, HP, V, A, Hz, rpm, phases, PF, IP, insulation class, efficiency class, efficiency %, duty, frame, ambient temperature, weight, year.
  - **Each field carries:** value, unit, confidence, raw text, source image id, bounding box, notes, alternatives, status (`extracted`/`uncertain`/`conflict`/`not_found`) and source (`ocr`).
  - **Supports both plate layouts:** IEC (value then unit, "400 V 50 Hz") and NEMA (label then value, "HP 5 VOLTS 460 HZ 60"). Each line is read in one layout only, so "HP 5 VOLTS" can never become 5 V.
  - **Never fabricates a value:**
    - OCR fixes (O→0, I/l→1), thousands separators, values outside the plausible range, a value taken from the line below its label, and photos rated *retake* all make the field `uncertain`, with a note saying why.
    - Distinct readings of one field become `conflict` with no value chosen.
    - Duplicate readings collapse into one.
    - Manufacturer is extracted only from an explicit label. A recognised brand is offered as an *uncertain* manufacturer.
    - Lines that match no field are kept and shown as "Other text on the plate".
- **Review UI** (`NameplateReviewFragment`):
  - Shows the source photo, every found field with a status/confidence chip, raw text, notes and conflicting readings, a "Not found on the plate" section and the unparsed lines.
  - Each value is editable, with a "Confirmed by me" box. Editing a value ticks the box.
  - The chip changes from grey/amber "OCR 93%" / "Uncertain 61%" / red "Conflict" to green "Confirmed / Corrected / Entered by you".
  - The review is stored **separately** (`nameplate_review.json`, `twinview.nameplate-review.v1`, source `user`) with the extracted value and status kept for audit. The OCR reading itself is never changed.
  - Saving the review never creates or edits an asset.

## 2. Milestone 3 — Supabase recognition storage

- **Proposed migration** `backend/supabase/proposed/20261209001100_recognition.sql` (full SQL in §8):
  - two tables, two helper functions, a private bucket, three new storage policies, owner-only RLS, least-privilege grants, and `machine_recognition` added to `ai_usage.feature`.
  - It is kept outside `migrations/`, so `supabase db push` cannot pick it up.
- **Android data layer:**
  - DTOs, Retrofit endpoints, domain models.
  - `RecognitionRepository` with: ensureSession (idempotent via `client_session_id`), uploadImage, saveOcrResults, getSession.
  - `RecognitionSync` use case: session → every photo (original + processed + metadata + raw OCR) → parsed reading + review + quality summary.
- **Upload behaviour:**
  - Uploads use `x-upsert: false`.
  - A photo already on the server is skipped, so retries do not duplicate.
  - If the row insert fails, files uploaded in that attempt are removed.
  - Upload happens only when the user taps **Save to TwinView** and confirms. Until the migration is applied, the app shows the existing "backend not set up" message (`BackendNotReady`).
  - No asset is ever created.

## 3. Files created / modified

**New:**
- `imaging/core/Ocr.kt`, `NameplateParser.kt`, `NameplateReviewLogic.kt`
- `imaging/android/OcrEngine.kt`, `Recognition.kt` (NameplateService, RecognitionSync)
- `data/repository/RecognitionRepositoryImpl.kt`
- `ui/recognition/NameplateReview.kt`
- `res/layout/fragment_nameplate_review.xml`, `item_nameplate_field.xml`
- `test/.../NameplateParserTest.kt` (19 tests), `NameplateReviewLogicTest.kt` (9)
- `androidTest/.../imaging/OcrInstrumentedTest.kt` (4)
- `backend/supabase/proposed/20261209001100_recognition.sql`
- `tests/backend/sql/97_recognition_tests.sql`
- this report

**Modified:**
- `gradle/libs.versions.toml`, `app/build.gradle.kts` (ML Kit dependency)
- `core/di/AppContainer.kt`, `core/config/AppConfig.kt` (bucket name)
- `data/remote/dto/Dtos.kt`, `data/remote/api/Apis.kt`
- `domain/model/Models.kt`, `domain/repository/Repositories.kt`
- `imaging/core/CaptureModels.kt` (`CaptureRecord.ocr`)
- `imaging/android/CaptureStore.kt`, `CaptureProcessor.kt`
- `ui/recognition/MachineCapture.kt`
- `res/layout/fragment_machine_capture.xml`, `item_capture.xml`, `res/values/strings.xml`, `res/navigation/nav_main.xml`
- `androidTest/.../LayoutInflationTest.kt` (the 2 new layouts)
- `tests/backend/sql/95_privileges_tests.sql`, `tests/backend/sql/run.sh` (`WITH_PROPOSED=1`)
- `scripts/test_android_jvm.sh`

AI chat, inspection summary, reports, Edge Functions and existing schema/policies: untouched.

## 4. Dependencies and APK size

- **Added:** `com.google.mlkit:text-recognition:16.0.1` only.
- **Native library:** `libmlkit_google_ocr_pipeline.so` is 11.1 MB (arm64-v8a) / 11.6 MB (x86_64), stored uncompressed.
- **Models:** about 1 MB in `assets/mlkit-google-ocr-models`.
- **Total impact:** about 12–13 MB per ABI split. OpenCV (24.7 MB arm64) remains the largest library.
- **16 KB pages:** all three `.so` files have 16384-byte LOAD alignment.
- **Firebase check (dex scan of the built APK):**
  - No `FirebaseApp`, Analytics, Messaging or google-services config.
  - ML Kit itself pulls in the small `firebase-components` / `firebase-encoders` libraries (internal dependency injection, about 90 classes) and `datatransport`. **Disclosure:** ML Kit uses datatransport to send anonymous usage/performance logs to Google; image content is not sent.

## 5. OCR extraction examples (emulator, real ML Kit, synthetic Canvas-drawn plates)

| Plate | Fields asserted on device |
|---|---|
| IEC (Siemens-style text) | 400 V, 50 Hz, 7.5 kW, 1460 rpm, IP55, IE3, brand Siemens |
| NEMA | 5 HP, 1750 rpm, 60 Hz, 3 phases, model found |
| ABB-style via full capture pipeline | 400 V, 11 kW; OCR on the processed copy; machine photo not read; original unchanged |
| Blank image | no text, all 22 fields `not_found` |

The parser, run on the same texts (JVM), gives:
- **IEC:** manufacturer=Siemens (uncertain, from brand), brand, 7.5 kW, 400 V, 14.6 A, 50 Hz, 1460 rpm, 3 phases, PF 0.83, IP55, class F, IE3.
- **NEMA:** model EM3615T, serial 7F21A0093, 5 HP, 230/460 V, 13.4/6.7 A, 60 Hz, 1750 rpm, 3 phases, class F, 89.5 %.

## 6. Test results

| Suite | Result |
|---|---|
| JVM unit tests (Android Studio `testDebugUnitTest`) | **84/84 passed** |
| Sandbox JVM script | 84/84 |
| OcrInstrumentedTest (Pixel 7 API 37 emulator) | **4/4 passed** |
| ImagingPipelineInstrumentedTest (OpenCV) | **10/10 passed** |
| LayoutInflationTest (includes the 2 new layouts) | **3/3 passed** |
| ActivityLaunchTest | 3 passed, 1 skipped (signed-in MainActivity test needs a session; Gradle-run instrumented tests uninstall the app) |
| `validate_android.py` | OK (77 XML, 66 Kotlin, 30 layouts) |
| SQL tests, current migrations | passed |
| SQL tests with the proposed migration (`WITH_PROPOSED=1`, includes 97_recognition_tests) | passed |

Writing the parser fixtures for the instrumented test exposed a real bug: NEMA label-first lines were read as value-then-unit, giving voltage=5 and frequency=1750. It was fixed before the device run, and regression assertions were added.

## 7. Emulator evidence

- Pixel 7 API 37 (emulator-5554). Debug build compiled and installed by every instrumented run (BUILD SUCCESSFUL).
- Runs logged under tag `TV-OCR`.
- Not done: manual tapping through the new screens with a signed-in account. No adb or keyboard access from here, and the emulator was signed out. Those screens are covered by the layout tests and by compilation only.

## 8. Migration SQL (proposed, not applied)

```sql
-- =====================================================================================
-- 20261209001100_recognition.sql   *** PROPOSED - NOT APPLIED ***
--
-- Machine recognition storage (Milestones 2-3): recognition sessions, their photos, a private
-- Storage bucket for those photos, and the 'machine_recognition' AI-usage feature value.
--
-- Additive only. It does not modify any existing table, policy, grant or bucket except one
-- CHECK constraint on public.ai_usage.feature, which is widened (existing values unchanged).
-- A preflight block aborts on an unexpected schema; an existing recognition-images bucket is
-- never altered (the migration aborts unless its configuration already matches exactly).
-- Security follows 0300/0700/1000: owner-only RLS, (select auth.uid()) in policies, explicit
-- least-privilege grants, nothing for anon/PUBLIC, functions locked down.
--
-- Kept in backend/supabase/proposed/ so `supabase db push` cannot apply it before approval.
-- To apply after approval: move it into backend/supabase/migrations/ and push.
-- =====================================================================================

-- ---------- preflight: refuse to run against an unexpected schema ----------------------
-- Read-only checks. Any mismatch aborts the migration before anything is created.
do $$
declare
  def text;
begin
  if to_regclass('public.assets') is null then
    raise exception 'Preflight: public.assets is missing.';
  end if;
  if to_regprocedure('public.owns_asset(uuid)') is null then
    raise exception 'Preflight: public.owns_asset(uuid) is missing.';
  end if;
  if to_regprocedure('public.set_updated_at()') is null then
    raise exception 'Preflight: public.set_updated_at() is missing.';
  end if;
  if to_regclass('public.recognition_sessions') is not null or to_regclass('public.recognition_images') is not null
     or to_regtype('public.recognition_status') is not null or to_regtype('public.recognition_image_kind') is not null then
    raise exception 'Preflight: recognition objects already exist; this migration has been applied or partly applied.';
  end if;
  -- The ai_usage.feature CHECK must be exactly the one created by 20261208000500_ai.sql, so that
  -- dropping and re-adding it below cannot lose a value added elsewhere.
  select pg_get_constraintdef(c.oid) into def
  from pg_constraint c
  where c.conrelid = 'public.ai_usage'::regclass and c.conname = 'ai_usage_feature_check';
  if def is null then
    raise exception 'Preflight: constraint ai_usage_feature_check not found.';
  end if;
  if def <> 'CHECK ((feature = ANY (ARRAY[''chat''::text, ''inspection_summary''::text, ''report''::text])))' then
    raise exception 'Preflight: ai_usage_feature_check differs from the expected definition: %', def;
  end if;
end
$$;

-- ---------- types ---------------------------------------------------------------------
create type public.recognition_status as enum ('draft', 'analysed', 'confirmed', 'discarded');
create type public.recognition_image_kind as enum ('full_machine', 'nameplate', 'component');

-- ---------- recognition_sessions ------------------------------------------------------
-- One attempt to identify ONE machine from one or more photos.
create table public.recognition_sessions (
  id                  uuid primary key default gen_random_uuid(),
  owner_id            uuid not null default auth.uid() references auth.users (id) on delete cascade,
  -- Id of the session on the device; makes uploads idempotent (a retry finds the same row).
  client_session_id   text not null check (client_session_id ~ '^[A-Za-z0-9-]{8,64}$'),
  status              public.recognition_status not null default 'draft',
  -- Parsed nameplate fields + the user's review (twinview.nameplate.v1 / nameplate-review.v1).
  ocr_results         jsonb not null default '{}'::jsonb
                        check (jsonb_typeof(ocr_results) = 'object' and pg_column_size(ocr_results) <= 524288),
  -- Per-photo quality verdicts and counts.
  quality_summary     jsonb not null default '{}'::jsonb
                        check (jsonb_typeof(quality_summary) = 'object' and pg_column_size(quality_summary) <= 65536),
  -- Milestone 4 placeholder (vision recognition output). Null until then.
  recognition_result  jsonb check (recognition_result is null
                        or (jsonb_typeof(recognition_result) = 'object' and pg_column_size(recognition_result) <= 524288)),
  -- Candidate assets found by matching (later milestone). Array of objects.
  candidate_matches   jsonb not null default '[]'::jsonb
                        check (jsonb_typeof(candidate_matches) = 'array' and pg_column_size(candidate_matches) <= 131072),
  -- Set only when the user confirms the identification (later milestone). Must be the owner's asset.
  confirmed_asset_id  uuid references public.assets (id) on delete set null,
  confirmed_at        timestamptz,
  -- e.g. 'ocr:mlkit-text-latin-16.0.1'; later 'vision:<provider>/<model>' or 'twinview-cv:<version>'.
  recognition_engine  text check (char_length(recognition_engine) <= 80),
  pipeline_version    text not null check (char_length(btrim(pipeline_version)) between 1 and 40),
  created_at          timestamptz not null default now(),
  updated_at          timestamptz not null default now(),
  constraint recognition_sessions_client_unique unique (owner_id, client_session_id),
  -- A confirmed session records when it was confirmed. (confirmed_asset_id may later become null
  -- if the asset is deleted; the confirmation history is kept.)
  constraint recognition_sessions_confirmed_has_time check (status <> 'confirmed' or confirmed_at is not null)
);

comment on table public.recognition_sessions is 'One attempt to identify a machine from photos (owner-only).';
comment on column public.recognition_sessions.recognition_result is 'Reserved for Milestone 4 (vision AI). Null until then.';

create index recognition_sessions_owner_updated_idx on public.recognition_sessions (owner_id, updated_at desc);
create index recognition_sessions_confirmed_asset_idx on public.recognition_sessions (confirmed_asset_id)
  where confirmed_asset_id is not null;

create trigger recognition_sessions_set_updated_at
  before update on public.recognition_sessions
  for each row execute function public.set_updated_at();

-- Helper for RLS/storage policies (same pattern as public.owns_asset).
create or replace function public.owns_recognition_session(p_session_id uuid)
returns boolean
language sql
stable
security invoker
set search_path = ''
as $$
  select exists (
    select 1 from public.recognition_sessions s
    where s.id = p_session_id and s.owner_id = (select auth.uid())
  );
$$;

-- Storage helper: takes the folder name as text so a non-uuid folder is rejected instead of
-- raising a cast error (CASE guarantees the regex check runs before the cast).
create or replace function public.owns_recognition_folder(p_folder text)
returns boolean
language sql
stable
security invoker
set search_path = ''
as $$
  select case
    when p_folder ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
      then public.owns_recognition_session(p_folder::uuid)
    else false
  end;
$$;

alter table public.recognition_sessions enable row level security;

create policy "recognition_sessions: owner can read"
  on public.recognition_sessions for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "recognition_sessions: owner can insert"
  on public.recognition_sessions for insert to authenticated
  with check (
    owner_id = (select auth.uid())
    and (confirmed_asset_id is null or public.owns_asset(confirmed_asset_id))
  );

create policy "recognition_sessions: owner can update"
  on public.recognition_sessions for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (
    owner_id = (select auth.uid())
    and (confirmed_asset_id is null or public.owns_asset(confirmed_asset_id))
  );

create policy "recognition_sessions: owner can delete"
  on public.recognition_sessions for delete to authenticated
  using (owner_id = (select auth.uid()));

-- ---------- recognition_images --------------------------------------------------------
-- One photo in a session. Original and processed copies live in the recognition-images bucket.
create table public.recognition_images (
  id                    uuid primary key default gen_random_uuid(),
  session_id            uuid not null references public.recognition_sessions (id) on delete cascade,
  owner_id              uuid not null default auth.uid() references auth.users (id) on delete cascade,
  client_capture_id     text not null check (client_capture_id ~ '^[A-Za-z0-9-]{8,64}$'),
  kind                  public.recognition_image_kind not null,
  original_path         text not null unique,
  processed_path        text unique,
  sha256                text not null check (sha256 ~ '^[0-9a-f]{64}$'),
  mime_type             text not null check (mime_type in ('image/jpeg', 'image/png', 'image/webp')),
  width                 int check (width > 0),
  height                int check (height > 0),
  size_bytes            bigint not null check (size_bytes between 1 and 10485760),
  processed_width       int check (processed_width > 0),
  processed_height      int check (processed_height > 0),
  quality_verdict       text check (quality_verdict in ('good', 'usable', 'retake')),
  quality_metrics       jsonb not null default '{}'::jsonb
                          check (jsonb_typeof(quality_metrics) = 'object' and pg_column_size(quality_metrics) <= 16384),
  -- OpenCV steps as they ran (name/status/params/timing).
  processing            jsonb not null default '{}'::jsonb
                          check (jsonb_typeof(processing) = 'object' and pg_column_size(processing) <= 65536),
  pipeline_version      text not null check (char_length(btrim(pipeline_version)) between 1 and 40),
  pipeline_fingerprint  text check (pipeline_fingerprint ~ '^[0-9a-f]{16}$'),
  -- Raw OCR of this photo (twinview.ocr.v1). Null for photos that were not read.
  ocr                   jsonb check (ocr is null or (jsonb_typeof(ocr) = 'object' and pg_column_size(ocr) <= 524288)),
  captured_at           timestamptz,
  created_at            timestamptz not null default now(),
  constraint recognition_images_capture_unique unique (session_id, client_capture_id),
  -- Paths must sit in the owner's folder for this session: <owner>/<session>/...
  constraint recognition_images_original_scoped
    check (original_path like owner_id::text || '/' || session_id::text || '/%'),
  constraint recognition_images_processed_scoped
    check (processed_path is null or processed_path like owner_id::text || '/' || session_id::text || '/%')
);

comment on table public.recognition_images is 'Photos of a recognition session; originals are immutable.';

create index recognition_images_session_idx on public.recognition_images (session_id, created_at);
create index recognition_images_owner_idx on public.recognition_images (owner_id);

alter table public.recognition_images enable row level security;

create policy "recognition_images: owner can read"
  on public.recognition_images for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "recognition_images: owner can insert into own session"
  on public.recognition_images for insert to authenticated
  with check (owner_id = (select auth.uid()) and public.owns_recognition_session(session_id));

-- Only the columns granted below can change (processed copy and OCR may arrive after the original).
create policy "recognition_images: owner can update"
  on public.recognition_images for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()) and public.owns_recognition_session(session_id));

create policy "recognition_images: owner can delete"
  on public.recognition_images for delete to authenticated
  using (owner_id = (select auth.uid()));

-- ---------- Storage: private recognition-images bucket ---------------------------------
-- Created only if absent. If a bucket with this id already exists, it is NEVER modified:
-- the migration accepts it only when its configuration is exactly the expected one, and
-- otherwise aborts (the whole migration rolls back) so a human can review it.
do $$
declare
  expected_mimes constant text[] := array['image/jpeg', 'image/png', 'image/webp'];
  b record;
begin
  select id, public, file_size_limit, allowed_mime_types into b
  from storage.buckets where id = 'recognition-images';

  if not found then
    insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
    values ('recognition-images', 'recognition-images', false, 10485760, expected_mimes);
  elsif b.public is distinct from false
     or b.file_size_limit is distinct from 10485760
     or b.allowed_mime_types is null
     or not (b.allowed_mime_types @> expected_mimes and b.allowed_mime_types <@ expected_mimes) then
    raise exception using
      errcode = 'P0001',
      message = format('Bucket recognition-images already exists with a different configuration '
                       '(public=%s, file_size_limit=%s, allowed_mime_types=%s). It was NOT changed. '
                       'Review it manually before applying this migration.',
                       b.public, b.file_size_limit, b.allowed_mime_types);
  else
    raise notice 'Bucket recognition-images already exists with the expected configuration; left unchanged.';
  end if;
end
$$;

-- Separate policies (the existing four storage policies are NOT modified).
-- Path: <owner uid>/<recognition session id>/<capture id>/original.<ext> | processed.jpg
create policy "recognition storage: owner reads own objects"
  on storage.objects for select to authenticated
  using (
    bucket_id = 'recognition-images'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

create policy "recognition storage: owner uploads into own session folder"
  on storage.objects for insert to authenticated
  with check (
    bucket_id = 'recognition-images'
    and (storage.foldername(name))[1] = (select auth.uid())::text
    and public.owns_recognition_folder((storage.foldername(name))[2])
  );

-- No UPDATE policy: stored photos can never be overwritten (upsert is refused).
create policy "recognition storage: owner deletes own objects"
  on storage.objects for delete to authenticated
  using (
    bucket_id = 'recognition-images'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

-- ---------- AI usage: allow the 'machine_recognition' feature -------------------------
-- Widens the CHECK only; existing values, defaults, limits and accounting are unchanged.
alter table public.ai_usage drop constraint ai_usage_feature_check;
alter table public.ai_usage add constraint ai_usage_feature_check
  check (feature in ('chat', 'inspection_summary', 'report', 'machine_recognition'));

-- ---------- grants (same approach as 20261208001000_api_grants.sql) --------------------
-- Start from nothing. The live project's default privileges (role postgres, schema public) give
-- anon/authenticated/service_role TRUNCATE, REFERENCES, TRIGGER and (PostgreSQL 17) MAINTAIN on
-- every new table; REVOKE ALL removes all of them before the exact grants below (service_role
-- gets DML back below, authenticated gets only what the app needs).
revoke all on table public.recognition_sessions, public.recognition_images from anon, authenticated, service_role, public;
grant select, insert, update, delete on table public.recognition_sessions to authenticated;
grant select, insert,         delete on table public.recognition_images   to authenticated;
-- Column-level: originals, hashes, paths of originals and metadata are immutable once written.
grant update (processed_path, processed_width, processed_height, ocr) on table public.recognition_images to authenticated;

grant select, insert, update, delete on table public.recognition_sessions, public.recognition_images to service_role;

revoke execute on function public.owns_recognition_session(uuid) from public, anon;
revoke execute on function public.owns_recognition_folder(text)  from public, anon;
grant execute on function public.owns_recognition_session(uuid) to authenticated, service_role;  -- RLS + storage policies
grant execute on function public.owns_recognition_folder(text)  to authenticated, service_role;  -- storage policy

-- The enum types need no grants: USAGE on types is granted to PUBLIC by default, as for the
-- existing enums (asset_status, etc.), which the privilege audit already allows.
```

## 9. Tables and columns

**recognition_sessions** — one attempt to identify one machine.
- `owner_id`: defaults to `auth.uid()`.
- `client_session_id`: the device session id. Unique per owner, which makes uploads idempotent.
- `status`: draft → analysed (OCR saved) → confirmed / discarded.
- `ocr_results`: parsed reading + user review (≤512 KB).
- `quality_summary`: photo counts by verdict.
- `recognition_result`: reserved for Milestone 4, null until then.
- `candidate_matches`: array, later milestone.
- `confirmed_asset_id` → assets, ON DELETE SET NULL. `confirmed_at` is required when status is confirmed.
- `recognition_engine`, `pipeline_version`, timestamps; `updated_at` trigger.

**recognition_images** — one photo.
- `session_id` (cascade), `owner_id`, `client_capture_id` (unique per session), `kind`.
- `original_path` / `processed_path`: unique, and must start with `<owner>/<session>/`.
- `sha256`, `mime_type` (jpeg/png/webp), width/height, `size_bytes` ≤10 MB, processed dimensions.
- `quality_verdict` / `quality_metrics`, `processing` (OpenCV steps), `pipeline_version` / `fingerprint`.
- `ocr`: raw OCR, ≤512 KB.
- `captured_at`.

**ai_usage.feature:** `machine_recognition` added for the future Milestone 4 accounting. Existing values are unchanged.

## 10. RLS and storage policies

- **Sessions:** select/insert/update/delete only where `owner_id = auth.uid()`. Insert/update may set `confirmed_asset_id` only to an asset the user owns (`owns_asset`).
- **Images:**
  - Owner-only.
  - Insert also requires the session to belong to the user.
  - UPDATE is limited by column grants to `processed_path`, processed dimensions and `ocr`. Originals, hashes and paths are immutable.
- **Bucket `recognition-images`:** private, 10 MB, JPEG/PNG/WebP, signed URLs only.
  - **SELECT/DELETE:** first folder = own uid.
  - **INSERT:** first folder = own uid **and** second folder is a session the user owns. A non-uuid folder is rejected, not cast.
  - **No UPDATE policy**, so files cannot be overwritten.
  - The existing four storage policies are not modified.
- **Helpers:** `security invoker`, `search_path=''`; execute revoked from anon/public.

## 11. Security review

- No anon or PUBLIC table access. `service_role` is server-side only and never in the APK. No new secrets or keys.
- **Verified by the local tests:**
  - Alice/Bob isolation on rows and objects.
  - Spoofed `owner_id` rejected.
  - Confirming against another user's asset rejected.
  - Uploads into another user's session, into a non-uuid folder or without a session row rejected.
  - Overwrite (UPDATE) affects 0 rows.
  - GIF, oversized and bad-hash rows rejected.
  - Immutable columns raise 42501.
  - Anon denied.
  - Cascade and set-null behaviour correct.
- OCR runs on the device; only the user's explicit Save uploads anything.
- Logs carry counts and ids, never OCR text or keys.
- **Residual items:**
  - ML Kit usage telemetry (§4).
  - Delete policy lets the owner remove their own photos; this is intended.
  - The live database is **not** verified; every check here is local.

## 12. Remaining limitations

- Latin script only. Embossed or stamped plates, glare and curved plates will need better photos or vision AI (Milestone 4).
- Some serial-number layouts are not recognised, e.g. "No. N123…" without an S/N or SER label.
- A dual rating such as "230/460 V" is kept as one string.
- The review is saved on the device and uploaded only on the next Save.
- There is no server-side download or viewing of recognition photos yet (signed URLs planned).
- The ML Kit engine version is a constant and must be bumped with the dependency.
- Manual UI pass of the review and Save screens is still to be done after sign-in.
- Upload against the real backend is untested until the migration is approved and applied.

## 13. Deployment commands (run only after approval)

From `C:\Users\Vibha\AndroidStudioProjects\TwinView-2.0`, in PowerShell:

```powershell
# 1. Promote the reviewed migration
Move-Item backend\supabase\proposed\20261209001100_recognition.sql backend\supabase\migrations\

# 2. Preview, then apply (migrations only, cloud project pinned)
cd backend
supabase migration list --remote=jzhrjnzvwnkufkmzhigq
supabase db push --remote=jzhrjnzvwnkufkmzhigq --dry-run
supabase db push --remote=jzhrjnzvwnkufkmzhigq
```

Alternatively, `.\scripts\supabase_db_setup.ps1` does the same with a typed confirmation, but it also uses `--include-seed`.

No Edge Function deploy and no new secrets are needed for this batch.


---

# Revision 2 (2026-12-09, pre-approval tasks)

Nothing was applied to Supabase and nothing was deployed. Every live check was a read-only SELECT in the SQL editor.

## R1. Migration changes

1. **Bucket creation.** The unconditional `ON CONFLICT DO UPDATE` is gone. A `DO` block now handles three cases:
   - Bucket absent: it is created.
   - Bucket present with exactly the expected configuration (private, 10485760 bytes, exactly JPEG/PNG/WebP in any order): it is accepted and **left unchanged** (NOTICE).
   - Bucket present with anything else: the migration raises an exception naming the actual values, and the whole migration rolls back. Nothing is altered.
2. **Preflight block** (read-only checks; any mismatch aborts before anything is created):
   - `public.assets`, `owns_asset(uuid)` and `set_updated_at()` must exist.
   - No recognition tables or types may exist yet.
   - `ai_usage_feature_check` must be exactly the definition from migration 0500, so dropping and re-adding it cannot lose a value.
3. **Grants hardened after the live check.**
   - On the live project, the default privileges of role `postgres` in `public` give anon/authenticated/service_role TRUNCATE, REFERENCES, TRIGGER and MAINTAIN on every new table.
   - The migration now starts with `REVOKE ALL … FROM anon, authenticated, service_role, PUBLIC`, then grants exactly what is needed.
   - The previous version would have left `authenticated` with MAINTAIN, and `service_role` with TRUNCATE/REFERENCES/TRIGGER, on the new tables.

## R2. Live verification (read-only, 2026-12-09 15:0x–15:20 UTC)

| Check | Live result | Migration impact |
|---|---|---|
| PostgreSQL | 17.12 | MAINTAIN privilege exists → handled by REVOKE ALL |
| `recognition-images` bucket | absent; 0 objects with that bucket id | will be created |
| Existing buckets | asset-images, inspection-media (10 MB, jpeg/png/webp, private), reports (20 MB, csv/json/pdf, private) | untouched |
| `storage.buckets` columns | include public, file_size_limit, allowed_mime_types | INSERT compatible |
| `storage.foldername(text)` | present | policies compatible |
| storage.objects policies | the 4 existing TwinView policies only | no name collisions; new policies are bucket-scoped |
| `ai_usage_feature_check` | `CHECK ((feature = ANY (ARRAY['chat'::text, 'inspection_summary'::text, 'report'::text])))` | matches the preflight string exactly |
| ai_usage features in use | chat, inspection_summary | still valid after widening |
| assets / owns_asset / set_updated_at | present, assets.id uuid | FK + helpers OK |
| recognition tables/types/functions | none | clean apply |
| Migrations applied | 20261208000100 … 20261208001000 | next = 20261209001100 |
| After the app's Save attempt | 0 storage objects in last 2 h, 0 assets created in last 2 h, no recognition table | the failed Save wrote nothing |

**Pre-existing finding, not changed (needs your decision):**
- `authenticated` holds MAINTAIN on all 11 existing public tables (PG17 privilege; migration 10 revokes TRUNCATE/REFERENCES/TRIGGER but not MAINTAIN).
- `service_role` holds TRUNCATE/REFERENCES/TRIGGER on all 11.
- MAINTAIN lets a signed-in user run VACUUM/ANALYZE/REINDEX/CLUSTER/LOCK-style maintenance on those tables. It gives **no** read or write access to data, but it is not least-privilege.
- Optional separate fix, for later approval:
  `revoke maintain on all tables in schema public from authenticated, anon;` plus `revoke truncate, references, trigger, maintain on all tables in schema public from service_role;`, then re-grant DML to service_role if any were removed.

**Local tests updated to match the live project:**
- The local stub now mirrors the live default ACL. `95_privileges_tests.sql` reports the pre-existing service_role extras as a NOTICE, but fails if a recognition table has them.
- New `96_recognition_preflight_tests.sh` covers 8 scenarios, all in rolled-back transactions:
  - public, other-size, extra-mime and no-mime existing buckets are refused;
  - a changed ai_usage CHECK is refused;
  - a missing owns_asset is refused;
  - a matching existing bucket is accepted and left unchanged;
  - no leak between scenarios.

## R3. Manual signed-in emulator walkthrough (Pixel 7 API 37, signed in as the test account)

Test images are synthetic, labelled "SYNTHETIC TEST PLATE – NOT REAL EQUIPMENT", and were published to the emulator gallery by `NameplateFixtureMediaTest`. Screenshots are in "Phase2 manual test evidence.zip".

1. **Identify Machine → Gallery, type Machine.** The photo was processed (perspective-corrected), with no OCR, and "Review nameplate" stayed disabled. OCR does not run on machine photos.
2. **Type Nameplate.** The photo was processed, then OCR ran automatically: "Text (OCR): done, 8 line(s), 1935 ms, mlkit-text-latin on processed image" (1308×828 crop).
3. **Review nameplate.**
   - Shows the source photo and fields with chips: Manufacturer "Uncertain 75%" (from the brand), Brand "OCR 75%", Model "OCR 79%", Voltage 400 / Frequency 50 / kW 7.5 "OCR 84%", Speed 1460 "OCR 80%".
   - Raw text appears under each field.
   - A "Not found" section lists HP, frame, ambient, weight, year.
   - "Other text on the plate" shows the synthetic-plate label.
4. **Editing and confirming:**
   - Brand ticked → "Confirmed by you".
   - Manufacturer edited to "Siemens AG" → box auto-ticked, "Corrected by you", and "Read as: SIEMENS" is still shown.
   - Voltage ticked → "Confirmed by you".
   - Insulation class (missing) typed "F" → "Entered by you".
   - Save review → "Review saved on this device."
5. **Persistence.** Left the screen and reopened it: all user decisions were restored, OCR raw text was unchanged, and untouched fields still showed OCR chips. The new instrumented test `reviewIsStoredSeparatelyAndLeavesOcrUntouched` proves `ocr.json` stays byte-identical and the re-parsed reading is unchanged after a review.
6. **Save to TwinView** (migration not applied):
   - The confirmation dialog appeared.
   - Then the toast "The TwinView backend is not set up yet (database migrations or server functions…)".
   - The button stayed "Save to TwinView" (no server id stored).
   - The live read-only check confirmed nothing was written.
7. **Second plate (NEMA) added to the same machine:**
   - Model and Serial show "Conflict" with no value chosen ("Different values on the plate: …").
   - Voltage now shows "Different values on the plate: 400 V / 230/460 V" while keeping the user's 400, marked "Corrected by you".

**Bugs found during the walkthrough and fixed** (parser `tv-ocr-parser-1.0.1`):
- **Serial read as "N0".** ML Kit read "SER. NO." as "SER. N0.", and the parser took "N0" as the serial (shown as OCR 84%). Label variants N0/NO/NR are now accepted, and a bare label word is never accepted as a value. After the fix the device shows "TST2026-0001".
- **Thermal class missed.** ML Kit read "Th.Cl. F" as "Th.CI. F", so insulation class was missed. It is now extracted as F, **uncertain**, with the note "label read as 'Th.CI.' (OCR noise)".
- **Label duplication.** "Rated power (kW) (kW)" is now "Rated power (kW)".
- 2 new JVM tests cover these.

## R4. Firebase / Google services audit

Checked in the repository, the merged manifest and the built APK (dex scan):
- **Not present:**
  - google-services Gradle plugin, `com.google.gms` plugin, `google-services.json`, `google_app_id` resource;
  - FirebaseApp, Firebase Auth, Analytics, Messaging, Crashlytics, Firestore.
  - App authentication remains Supabase Auth only.
- **Present, pulled in by `com.google.mlkit:text-recognition:16.0.1`** (library versions from the APK):
  - `firebase-components` 16.1.0, `firebase-annotations` 16.0.0, `firebase-encoders` 16.1.0, `firebase-encoders-json` 17.1.0. ML Kit uses these for internal dependency injection (`MlKitComponentDiscoveryService` registrars) and serialisation only. They don't initialise Firebase and need no Firebase project.
  - `play-services-base` 18.5.0, `-basement` 18.4.0, `-tasks` 18.2.0, `play-services-mlkit-text-recognition(-common)` 19.0.1 / 19.1.0.
    - `play-services-base` also contains Google Sign-In type references, which the app does not use.
    - The OCR model used is the **bundled** one: `text-recognition-bundled-common` 17.0.0, `libmlkit_google_ocr_pipeline.so`, and models in `assets/mlkit-google-ocr-models`. It ran on the emulator with no model download.
  - `datatransport` (transport-api 2.2.1, transport-runtime 2.2.6, transport-backend-cct 2.3.3) with `JobInfoSchedulerService`, `AlarmManagerSchedulerBroadcastReceiver` and `MlKitInitProvider`.
- **Telemetry.** ML Kit uses datatransport to send anonymous usage and performance logs to Google, such as API, latency and device info. According to Google's ML Kit documentation, the images and the recognised text are not sent. I know of no public switch to turn this off. Removing it would mean replacing ML Kit. This was not verified by network capture.
- **Documented:** in `app/build.gradle.kts` next to the dependency (the size note is corrected to ~12–13 MB per ABI).

## R5. Test results after the changes

| Suite | Result |
|---|---|
| JVM unit tests (sandbox, same sources) | **86/86** (2 new parser tests) |
| `validate_android.py` | OK |
| OcrInstrumentedTest (emulator; includes new review-preservation test) | **5/5** (run after the parser fix) |
| ImagingPipelineInstrumentedTest | **10/10** |
| LayoutInflationTest | **3/3** |
| ActivityLaunchTest | 3 passed, 1 skipped (signed-in variant; Gradle test runs uninstall the app) |
| NameplateFixtureMediaTest (fixture publisher, emulator only) | 1/1 |
| SQL tests, current migrations | passed (with live-like default ACLs) |
| SQL tests with the proposed migration + preflight scenarios | passed |
| Debug build / install on the emulator | success (3 installs) |

The emulator froze once (clock stopped). It was cold-booted and every instrumented suite was re-run.

## R6. Remaining limitations

- OCR spacing can cut a value. "TYPE 1LE1003-1DB23" was extracted as "1LE1003-1" (likely an OCR space). The raw line is shown, and the user must correct it. A future parser rule could join suffixes that look like they belong.
- Latin script only. Embossed, glare-heavy or curved plates need better photos or Milestone 4 vision.
- After a review is saved, a later OCR re-read can change a field's state, e.g. a field the user "entered" is later also found by OCR. The user's value is kept, but the chip may relabel the decision ("Confirmed" instead of "Entered").
- The review is device-only until the next "Save to TwinView". Upload is untested against a real backend until the migration is applied.
- The signed-in ActivityLaunch test cannot pass under Gradle-run instrumented tests (the app is uninstalled). The signed-in path was covered manually this time.
- ML Kit telemetry and transitive Firebase component libraries (R4).
- Pre-existing MAINTAIN/service_role privileges on existing tables (R2), not changed.
- No signed URLs or viewer for recognition photos yet.
