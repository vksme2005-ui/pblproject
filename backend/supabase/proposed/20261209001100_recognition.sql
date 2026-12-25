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
  -- Server-generated Groq Vision result. Clients cannot write this column.
  recognition_result  jsonb check (recognition_result is null
                        or (jsonb_typeof(recognition_result) = 'object' and pg_column_size(recognition_result) <= 524288)),
  recognition_attempts integer not null default 0 check (recognition_attempts between 0 and 100),
  recognition_attempted_at timestamptz,
  recognition_error    text check (recognition_error is null or char_length(recognition_error) <= 80),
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
comment on column public.recognition_sessions.recognition_result is 'Validated Groq Vision identification plus user-reviewed values and provenance.';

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

-- ---------- atomic, owner-checked asset confirmation ----------------------------------
-- Only the authenticated Edge Function can call this routine. It locks the recognition row,
-- creates the asset, and associates it in one transaction. Repeated confirmation returns the
-- same asset instead of creating another one.
create or replace function public.confirm_recognition_asset(
  p_owner_id uuid,
  p_session_id uuid,
  p_asset jsonb,
  p_reviewed_result jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  s public.recognition_sessions%rowtype;
  a public.assets%rowtype;
  category_slug text;
  asset_name text;
  serial text;
  specs jsonb;
begin
  if p_owner_id is null or p_session_id is null or jsonb_typeof(p_asset) is distinct from 'object'
     or jsonb_typeof(p_reviewed_result) is distinct from 'object' then
    raise exception using errcode = '22023', message = 'Invalid confirmation payload.';
  end if;

  select * into s
    from public.recognition_sessions
    where id = p_session_id and owner_id = p_owner_id
    for update;
  if not found then
    raise exception using errcode = '42501', message = 'Recognition session not found.';
  end if;

  if s.status = 'confirmed' then
    if s.confirmed_asset_id is null then
      raise exception using errcode = 'P0002', message = 'Previously confirmed asset was deleted.';
    end if;
    select * into a from public.assets where id = s.confirmed_asset_id and owner_id = p_owner_id;
    if not found then
      raise exception using errcode = 'P0002', message = 'Previously confirmed asset was deleted.';
    end if;
    return jsonb_build_object('asset', to_jsonb(a), 'created', false, 'session_id', s.id);
  end if;
  if s.status <> 'analysed' or s.recognition_result is null then
    raise exception using errcode = '55000', message = 'Recognition must succeed before confirmation.';
  end if;

  asset_name := nullif(btrim(p_asset->>'name'), '');
  serial := nullif(btrim(p_asset->>'serial_number'), '');
  category_slug := nullif(btrim(p_asset->>'category'), '');
  specs := coalesce(p_asset->'specifications', '{}'::jsonb);
  if asset_name is null or char_length(asset_name) > 120 or serial is null or char_length(serial) > 80 then
    raise exception using errcode = '22023', message = 'Asset name and serial number are required.';
  end if;
  if jsonb_typeof(specs) <> 'object' then
    raise exception using errcode = '22023', message = 'Specifications must be an object.';
  end if;
  if category_slug is not null and not exists (
    select 1 from public.asset_categories c where c.slug = category_slug
  ) then
    raise exception using errcode = '22023', message = 'Unknown asset category.';
  end if;

  insert into public.assets (
    owner_id, name, category, manufacturer, model_number, serial_number, location,
    installation_date, status, criticality, specifications, notes
  ) values (
    p_owner_id,
    asset_name,
    category_slug,
    nullif(btrim(p_asset->>'manufacturer'), ''),
    nullif(btrim(p_asset->>'model_number'), ''),
    serial,
    nullif(btrim(p_asset->>'location'), ''),
    nullif(p_asset->>'installation_date', '')::date,
    coalesce(nullif(p_asset->>'status', ''), 'active')::public.asset_status,
    coalesce(nullif(p_asset->>'criticality', ''), 'medium')::public.asset_criticality,
    specs,
    nullif(btrim(p_asset->>'notes'), '')
  ) returning * into a;

  update public.recognition_sessions
    set status = 'confirmed', confirmed_asset_id = a.id, confirmed_at = now(),
        recognition_result = p_reviewed_result, recognition_error = null
    where id = s.id;

  return jsonb_build_object('asset', to_jsonb(a), 'created', true, 'session_id', s.id);
end;
$$;

-- ---------- grants (same approach as 20261208001000_api_grants.sql) --------------------
-- Start from nothing. The live project's default privileges (role postgres, schema public) give
-- anon/authenticated/service_role TRUNCATE, REFERENCES, TRIGGER and (PostgreSQL 17) MAINTAIN on
-- every new table; REVOKE ALL removes all of them before the exact grants below (service_role
-- gets DML back below, authenticated gets only what the app needs).
revoke all on table public.recognition_sessions, public.recognition_images from anon, authenticated, service_role, public;
grant select, delete on table public.recognition_sessions to authenticated;
grant insert (client_session_id, pipeline_version, recognition_engine, quality_summary) on table public.recognition_sessions to authenticated;
grant update (ocr_results, quality_summary, recognition_engine) on table public.recognition_sessions to authenticated;
grant select, insert,         delete on table public.recognition_images   to authenticated;
-- Column-level: originals, hashes, paths of originals and metadata are immutable once written.
grant update (processed_path, processed_width, processed_height, ocr) on table public.recognition_images to authenticated;

grant select, insert, update, delete on table public.recognition_sessions, public.recognition_images to service_role;

revoke execute on function public.owns_recognition_session(uuid) from public, anon;
revoke execute on function public.owns_recognition_folder(text)  from public, anon;
revoke all on function public.confirm_recognition_asset(uuid, uuid, jsonb, jsonb) from public, anon, authenticated;
grant execute on function public.owns_recognition_session(uuid) to authenticated, service_role;  -- RLS + storage policies
grant execute on function public.owns_recognition_folder(text)  to authenticated, service_role;  -- storage policy
grant execute on function public.confirm_recognition_asset(uuid, uuid, jsonb, jsonb) to service_role;

-- The enum types need no grants: USAGE on types is granted to PUBLIC by default, as for the
-- existing enums (asset_status, etc.), which the privilege audit already allows.
