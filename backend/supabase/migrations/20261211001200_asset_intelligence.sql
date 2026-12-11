-- Asset intelligence profile: documents, durable timeline, and server-generated summaries.
-- Apply only after base migrations and proposed 20261209001100_recognition.sql.
-- This file is intentionally in proposed/: it has not been applied to Supabase.

-- ---------- preflight: verify the prior migration and bucket configuration -------------
-- Refuse to widen ai_usage.feature from an unexpected definition or replace any existing
-- profile objects. Keep machine_recognition when adding asset_summary.
do $$
declare
  def text;
  b record;
  expected_mimes constant text[] := array[
    'application/pdf', 'text/plain', 'text/csv',
    'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
  ];
begin
  if to_regclass('public.assets') is null or to_regclass('public.ai_usage') is null
     or to_regclass('public.recognition_sessions') is null or to_regclass('public.recognition_images') is null
     or to_regclass('public.inspections') is null or to_regclass('public.maintenance_records') is null
     or to_regtype('public.ai_provider') is null or to_regprocedure('public.owns_asset(uuid)') is null then
    raise exception 'Preflight: apply the base and recognition migrations before asset intelligence.';
  end if;
  if to_regclass('public.asset_documents') is not null
     or to_regclass('public.asset_timeline_events') is not null
     or to_regclass('public.asset_intelligence_summaries') is not null then
    raise exception 'Preflight: asset intelligence objects already exist; review partial prior application.';
  end if;

  select pg_get_constraintdef(c.oid) into def
  from pg_constraint c
  where c.conrelid = 'public.ai_usage'::regclass and c.conname = 'ai_usage_feature_check';
  if def is distinct from 'CHECK ((feature = ANY (ARRAY[''chat''::text, ''inspection_summary''::text, ''report''::text, ''machine_recognition''::text])))' then
    raise exception 'Preflight: ai_usage_feature_check does not match the expected post-recognition definition: %', def;
  end if;

  select id, public, file_size_limit, allowed_mime_types into b
  from storage.buckets where id = 'asset-documents' for update;
  if found and (b.public is distinct from false or b.file_size_limit is distinct from 26214400
      or b.allowed_mime_types is null
      or not (b.allowed_mime_types @> expected_mimes and b.allowed_mime_types <@ expected_mimes)) then
    raise exception using errcode = 'P0001',
      message = format('Bucket asset-documents exists with incompatible settings (public=%s, file_size_limit=%s, allowed_mime_types=%s); it was NOT changed.',
        b.public, b.file_size_limit, b.allowed_mime_types);
  end if;
end
$$;

-- ---------- asset documents -----------------------------------------------------------
create table public.asset_documents (
  id           uuid primary key default gen_random_uuid(),
  asset_id     uuid not null references public.assets (id) on delete cascade,
  owner_id     uuid not null default auth.uid() references auth.users (id) on delete cascade,
  file_name    text not null check (char_length(btrim(file_name)) between 1 and 240),
  mime_type    text not null check (mime_type in (
    'application/pdf', 'text/plain', 'text/csv',
    'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
  )),
  storage_path text not null unique,
  size_bytes   bigint not null check (size_bytes between 1 and 26214400),
  uploaded_at  timestamptz not null default now(),
  constraint asset_documents_path_scoped
    check (storage_path like owner_id::text || '/' || asset_id::text || '/%')
);

create index asset_documents_asset_date_idx on public.asset_documents (asset_id, uploaded_at desc);
alter table public.asset_documents enable row level security;

create policy "asset_documents: owner can read"
  on public.asset_documents for select to authenticated
  using (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "asset_documents: owner can insert for own asset"
  on public.asset_documents for insert to authenticated
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "asset_documents: owner can delete"
  on public.asset_documents for delete to authenticated
  using (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

revoke all on table public.asset_documents from anon, authenticated, service_role, public;
grant select, insert, delete on table public.asset_documents to authenticated;
grant select, insert, update, delete on table public.asset_documents to service_role;

-- Private files are stored at {owner_id}/{asset_id}/{document_id}.
do $$
begin
  insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
  values (
    'asset-documents', 'asset-documents', false, 26214400,
    array[
      'application/pdf', 'text/plain', 'text/csv',
      'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
      'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    ]
  ) on conflict (id) do nothing;
end;
$$;

create policy "asset documents storage: owner reads own asset files"
  on storage.objects for select to authenticated
  using (
    bucket_id = 'asset-documents'
    and (storage.foldername(name))[1] = (select auth.uid())::text
    and exists (
      select 1 from public.assets a
      where a.id::text = (storage.foldername(name))[2] and a.owner_id = (select auth.uid())
    )
  );

create policy "asset documents storage: owner uploads to own asset"
  on storage.objects for insert to authenticated
  with check (
    bucket_id = 'asset-documents'
    and (storage.foldername(name))[1] = (select auth.uid())::text
    and exists (
      select 1 from public.assets a
      where a.id::text = (storage.foldername(name))[2] and a.owner_id = (select auth.uid())
    )
  );

create policy "asset documents storage: owner deletes own asset files"
  on storage.objects for delete to authenticated
  using (
    bucket_id = 'asset-documents'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

-- ---------- unified, actual-event timeline --------------------------------------------
create table public.asset_timeline_events (
  id          uuid primary key default gen_random_uuid(),
  asset_id    uuid not null references public.assets (id) on delete cascade,
  owner_id    uuid not null references auth.users (id) on delete cascade,
  event_key   text not null,
  event_type  text not null check (event_type in (
    'asset_registered', 'asset_details_changed', 'asset_status_changed', 'recognition_confirmed',
    'inspection_saved', 'maintenance_saved', 'document_uploaded'
  )),
  title       text not null,
  detail      text,
  source_id   uuid,
  event_at    timestamptz not null,
  unique (asset_id, event_key)
);

create index asset_timeline_asset_date_idx on public.asset_timeline_events (asset_id, event_at desc);
alter table public.asset_timeline_events enable row level security;
create policy "asset_timeline_events: owner can read"
  on public.asset_timeline_events for select to authenticated
  using (owner_id = (select auth.uid()) and public.owns_asset(asset_id));
revoke all on table public.asset_timeline_events from anon, authenticated, service_role, public;
grant select on table public.asset_timeline_events to authenticated;
grant select, insert, update, delete on table public.asset_timeline_events to service_role;

create or replace function public.record_asset_timeline()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  if tg_op = 'INSERT' then
    insert into public.asset_timeline_events
      (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
    values (new.id, new.owner_id, 'asset:' || new.id::text, 'asset_registered', 'Asset registered', new.name, new.id, new.created_at)
    on conflict (asset_id, event_key) do nothing;
  elsif new.status is distinct from old.status then
    insert into public.asset_timeline_events
      (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
    values (
      new.id, new.owner_id, 'status:' || new.updated_at::text || ':' || new.status::text, 'asset_status_changed', 'Status changed',
      old.status::text || ' → ' || new.status::text, new.id, new.updated_at
    ) on conflict (asset_id, event_key) do nothing;
  end if;
  if tg_op = 'UPDATE' then
    if row(
        old.name, old.category, old.manufacturer, old.model_number, old.serial_number, old.location,
        old.installation_date, old.criticality, old.specifications, old.notes
      ) is distinct from row(
        new.name, new.category, new.manufacturer, new.model_number, new.serial_number, new.location,
        new.installation_date, new.criticality, new.specifications, new.notes
      ) then
      insert into public.asset_timeline_events
        (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
      values (
        new.id, new.owner_id, 'details:' || new.updated_at::text, 'asset_details_changed',
        'Asset details updated', 'Saved asset identity or specifications were edited', new.id, new.updated_at
      ) on conflict (asset_id, event_key) do nothing;
    end if;
  end if;
  return new;
end;
$$;

create or replace function public.record_inspection_timeline()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  if tg_op = 'DELETE' then
    delete from public.asset_timeline_events
      where asset_id = old.asset_id and event_key = 'inspection:' || old.id::text;
    return old;
  end if;
  insert into public.asset_timeline_events
    (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
  values (
    new.asset_id, new.owner_id, 'inspection:' || new.id::text, 'inspection_saved', 'Inspection saved',
    'Condition: ' || new.condition::text, new.id, new.inspected_at
  ) on conflict (asset_id, event_key) do update
    set title = excluded.title, detail = excluded.detail, event_at = excluded.event_at;
  return new;
end;
$$;

create or replace function public.record_maintenance_timeline()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  if tg_op = 'DELETE' then
    delete from public.asset_timeline_events
      where asset_id = old.asset_id and event_key = 'maintenance:' || old.id::text;
    return old;
  end if;
  insert into public.asset_timeline_events
    (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
  values (
    new.asset_id, new.owner_id, 'maintenance:' || new.id::text, 'maintenance_saved', 'Maintenance saved',
    new.title || ' · ' || new.status::text, new.id, coalesce(new.performed_on::timestamptz, new.created_at)
  ) on conflict (asset_id, event_key) do update
    set title = excluded.title, detail = excluded.detail, event_at = excluded.event_at;
  return new;
end;
$$;

create or replace function public.record_document_timeline()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  if tg_op = 'DELETE' then
    delete from public.asset_timeline_events
      where asset_id = old.asset_id and event_key = 'document:' || old.id::text;
    return old;
  end if;
  insert into public.asset_timeline_events
    (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
  values (
    new.asset_id, new.owner_id, 'document:' || new.id::text, 'document_uploaded', 'Document uploaded',
    new.file_name, new.id, new.uploaded_at
  ) on conflict (asset_id, event_key) do update
    set title = excluded.title, detail = excluded.detail, event_at = excluded.event_at;
  return new;
end;
$$;

create or replace function public.record_recognition_timeline()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
  if tg_op = 'DELETE' then
    if old.confirmed_asset_id is not null then
      delete from public.asset_timeline_events
        where asset_id = old.confirmed_asset_id and event_key = 'recognition:' || old.id::text;
    end if;
    return old;
  end if;
  if new.status = 'confirmed' and new.confirmed_asset_id is not null then
    insert into public.asset_timeline_events
      (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
    values (
      new.confirmed_asset_id, new.owner_id, 'recognition:' || new.id::text, 'recognition_confirmed',
      'Machine identification confirmed', 'AI result reviewed and linked to this asset', new.id,
      coalesce(new.confirmed_at, new.updated_at)
    ) on conflict (asset_id, event_key) do update
      set title = excluded.title, detail = excluded.detail, event_at = excluded.event_at;
  end if;
  return new;
end;
$$;

create trigger assets_timeline_after_insert_or_status
  after insert or update on public.assets
  for each row execute function public.record_asset_timeline();
create trigger inspections_timeline_after_save
  after insert or update or delete on public.inspections
  for each row execute function public.record_inspection_timeline();
create trigger maintenance_timeline_after_save
  after insert or update or delete on public.maintenance_records
  for each row execute function public.record_maintenance_timeline();
create trigger asset_documents_timeline_after_save
  after insert or delete on public.asset_documents
  for each row execute function public.record_document_timeline();
create trigger recognition_sessions_timeline_after_save
  after insert or update or delete on public.recognition_sessions
  for each row execute function public.record_recognition_timeline();

-- Seed the timeline from records that already exist. These are observed persisted rows;
-- status history before this migration is not reconstructed because it was not stored.
insert into public.asset_timeline_events
  (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
select id, owner_id, 'asset:' || id::text, 'asset_registered', 'Asset registered', name, id, created_at
from public.assets on conflict (asset_id, event_key) do nothing;

insert into public.asset_timeline_events
  (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
select asset_id, owner_id, 'inspection:' || id::text, 'inspection_saved', 'Inspection saved',
       'Condition: ' || condition::text, id, inspected_at
from public.inspections on conflict (asset_id, event_key) do nothing;

insert into public.asset_timeline_events
  (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
select asset_id, owner_id, 'maintenance:' || id::text, 'maintenance_saved', 'Maintenance saved',
       title || ' · ' || status::text, id, coalesce(performed_on::timestamptz, created_at)
from public.maintenance_records on conflict (asset_id, event_key) do nothing;

insert into public.asset_timeline_events
  (asset_id, owner_id, event_key, event_type, title, detail, source_id, event_at)
select confirmed_asset_id, owner_id, 'recognition:' || id::text, 'recognition_confirmed',
       'Machine identification confirmed', 'AI result reviewed and linked to this asset', id,
       coalesce(confirmed_at, updated_at)
from public.recognition_sessions
where status = 'confirmed' and confirmed_asset_id is not null
on conflict (asset_id, event_key) do nothing;

-- ---------- stored server-generated profile summary ----------------------------------
create table public.asset_intelligence_summaries (
  asset_id     uuid primary key references public.assets (id) on delete cascade,
  owner_id     uuid not null references auth.users (id) on delete cascade,
  summary      text not null check (char_length(btrim(summary)) between 1 and 6000),
  provider     public.ai_provider not null,
  model        text not null,
  generated_at timestamptz not null default now()
);

alter table public.asset_intelligence_summaries enable row level security;
create policy "asset_intelligence_summaries: owner can read"
  on public.asset_intelligence_summaries for select to authenticated
  using (owner_id = (select auth.uid()) and public.owns_asset(asset_id));
revoke all on table public.asset_intelligence_summaries from anon, authenticated, service_role, public;
grant select on table public.asset_intelligence_summaries to authenticated;
grant select, insert, update, delete on table public.asset_intelligence_summaries to service_role;

-- Register server-generated profile summaries in existing AI usage accounting.
alter table public.ai_usage drop constraint if exists ai_usage_feature_check;
alter table public.ai_usage add constraint ai_usage_feature_check
  check (feature in ('chat', 'inspection_summary', 'report', 'machine_recognition', 'asset_summary'));

-- Trigger-only writers: authenticated clients can read the resulting timeline, not forge events.
revoke all on function public.record_asset_timeline() from public, anon, authenticated;
revoke all on function public.record_inspection_timeline() from public, anon, authenticated;
revoke all on function public.record_maintenance_timeline() from public, anon, authenticated;
revoke all on function public.record_document_timeline() from public, anon, authenticated;
revoke all on function public.record_recognition_timeline() from public, anon, authenticated;
