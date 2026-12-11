-- Inspection history and maintenance records.

create table public.inspections (
  id              uuid primary key default gen_random_uuid(),
  asset_id        uuid not null references public.assets (id) on delete cascade,
  owner_id        uuid not null default auth.uid() references auth.users (id) on delete cascade,
  inspected_at    timestamptz not null default now(),
  inspector_name  text check (char_length(inspector_name) <= 120),
  status          public.inspection_status not null default 'completed',
  condition       public.inspection_condition not null,
  -- Checklist items: [{"item": "Guards in place", "ok": true, "note": "..."}]
  checklist       jsonb not null default '[]'::jsonb check (jsonb_typeof(checklist) = 'array'),
  notes           text check (char_length(notes) <= 4000),
  ai_summary      text,
  ai_provider     public.ai_provider,
  ai_model        text,
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now()
);

create index inspections_owner_date_idx on public.inspections (owner_id, inspected_at desc);
create index inspections_asset_date_idx on public.inspections (asset_id, inspected_at desc);

create trigger inspections_set_updated_at
  before update on public.inspections
  for each row execute function public.set_updated_at();

alter table public.inspections enable row level security;

create policy "inspections: owner can read"
  on public.inspections for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "inspections: owner can insert for own asset"
  on public.inspections for insert to authenticated
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "inspections: owner can update"
  on public.inspections for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "inspections: owner can delete"
  on public.inspections for delete to authenticated
  using (owner_id = (select auth.uid()));

-- Photos attached to an inspection ('inspection-media' bucket: {owner_id}/{inspection_id}/{file}).
create table public.inspection_media (
  id             uuid primary key default gen_random_uuid(),
  inspection_id  uuid not null references public.inspections (id) on delete cascade,
  owner_id       uuid not null default auth.uid() references auth.users (id) on delete cascade,
  storage_path   text not null unique,
  caption        text check (char_length(caption) <= 200),
  created_at     timestamptz not null default now(),
  constraint inspection_media_path_scoped check (storage_path like owner_id::text || '/' || inspection_id::text || '/%')
);

create index inspection_media_inspection_idx on public.inspection_media (inspection_id);

alter table public.inspection_media enable row level security;

create policy "inspection_media: owner can read"
  on public.inspection_media for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "inspection_media: owner can insert for own inspection"
  on public.inspection_media for insert to authenticated
  with check (
    owner_id = (select auth.uid())
    and exists (
      select 1 from public.inspections i
      where i.id = inspection_id and i.owner_id = (select auth.uid())
    )
  );

create policy "inspection_media: owner can delete"
  on public.inspection_media for delete to authenticated
  using (owner_id = (select auth.uid()));

create table public.maintenance_records (
  id                uuid primary key default gen_random_uuid(),
  asset_id          uuid not null references public.assets (id) on delete cascade,
  owner_id          uuid not null default auth.uid() references auth.users (id) on delete cascade,
  inspection_id     uuid references public.inspections (id) on delete set null,
  maintenance_type  public.maintenance_type not null default 'preventive',
  status            public.maintenance_status not null default 'completed',
  title             text not null check (char_length(btrim(title)) between 1 and 160),
  description       text check (char_length(description) <= 4000),
  technician        text check (char_length(technician) <= 120),
  performed_on      date,
  next_due_on       date,
  cost              numeric(12, 2) check (cost >= 0),
  downtime_minutes  int check (downtime_minutes >= 0),
  created_at        timestamptz not null default now(),
  updated_at        timestamptz not null default now(),
  constraint maintenance_completed_has_date check (status <> 'completed' or performed_on is not null),
  constraint maintenance_due_after_performed check (
    next_due_on is null or performed_on is null or next_due_on >= performed_on
  )
);

create index maintenance_owner_date_idx on public.maintenance_records (owner_id, performed_on desc nulls last);
create index maintenance_asset_date_idx on public.maintenance_records (asset_id, performed_on desc nulls last);
create index maintenance_owner_due_idx on public.maintenance_records (owner_id, next_due_on) where next_due_on is not null;

create trigger maintenance_set_updated_at
  before update on public.maintenance_records
  for each row execute function public.set_updated_at();

alter table public.maintenance_records enable row level security;

create policy "maintenance: owner can read"
  on public.maintenance_records for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "maintenance: owner can insert for own asset"
  on public.maintenance_records for insert to authenticated
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "maintenance: owner can update"
  on public.maintenance_records for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "maintenance: owner can delete"
  on public.maintenance_records for delete to authenticated
  using (owner_id = (select auth.uid()));
