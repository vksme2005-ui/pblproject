-- Generated reports. Files live in the private 'reports' bucket at {owner_id}/{report_id}.csv.

create table public.reports (
  id            uuid primary key default gen_random_uuid(),
  owner_id      uuid not null default auth.uid() references auth.users (id) on delete cascade,
  report_type   public.report_type not null,
  title         text not null check (char_length(btrim(title)) between 1 and 160),
  parameters    jsonb not null default '{}'::jsonb check (jsonb_typeof(parameters) = 'object'),
  summary       jsonb not null default '{}'::jsonb check (jsonb_typeof(summary) = 'object'),
  status        public.report_status not null default 'pending',
  storage_path  text,
  row_count     int check (row_count >= 0),
  error_message text,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  constraint reports_path_scoped check (storage_path is null or storage_path like owner_id::text || '/%'),
  constraint reports_ready_has_file check (status <> 'ready' or storage_path is not null)
);

create index reports_owner_date_idx on public.reports (owner_id, created_at desc);

create trigger reports_set_updated_at
  before update on public.reports
  for each row execute function public.set_updated_at();

alter table public.reports enable row level security;

create policy "reports: owner can read"
  on public.reports for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "reports: owner can insert"
  on public.reports for insert to authenticated
  with check (owner_id = (select auth.uid()));

create policy "reports: owner can update"
  on public.reports for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()));

create policy "reports: owner can delete"
  on public.reports for delete to authenticated
  using (owner_id = (select auth.uid()));
