-- Asset register (digital-twin master data) and asset images.

create table public.asset_categories (
  slug        text primary key check (slug ~ '^[a-z0-9_]{2,40}$'),
  label       text not null,
  sort_order  int not null default 100
);

comment on table public.asset_categories is 'Shared, read-only lookup of asset categories (seeded).';

alter table public.asset_categories enable row level security;

create policy "asset_categories: anyone signed in can read"
  on public.asset_categories for select to authenticated
  using (true);

create table public.assets (
  id                 uuid primary key default gen_random_uuid(),
  owner_id           uuid not null default auth.uid() references auth.users (id) on delete cascade,
  name               text not null check (char_length(btrim(name)) between 1 and 120),
  category           text references public.asset_categories (slug) on update cascade,
  manufacturer       text check (char_length(manufacturer) <= 120),
  model_number       text check (char_length(model_number) <= 80),
  serial_number      text not null check (char_length(btrim(serial_number)) between 1 and 80),
  serial_key         text generated always as (public.normalize_serial(serial_number)) stored,
  location           text check (char_length(location) <= 160),
  installation_date  date,
  status             public.asset_status not null default 'active',
  criticality        public.asset_criticality not null default 'medium',
  specifications     jsonb not null default '{}'::jsonb check (jsonb_typeof(specifications) = 'object'),
  notes              text check (char_length(notes) <= 4000),
  primary_image_path text,
  created_at         timestamptz not null default now(),
  updated_at         timestamptz not null default now(),
  constraint assets_serial_unique_per_owner unique (owner_id, serial_key),
  constraint assets_installation_date_not_future check (installation_date is null or installation_date <= current_date + 1)
);

comment on table public.assets is 'Industrial assets owned by a user.';
comment on column public.assets.serial_key is 'Normalised serial used for per-owner duplicate detection.';

create index assets_owner_updated_idx on public.assets (owner_id, updated_at desc);
create index assets_owner_status_idx on public.assets (owner_id, status);

create trigger assets_set_updated_at
  before update on public.assets
  for each row execute function public.set_updated_at();

alter table public.assets enable row level security;

create policy "assets: owner can read"
  on public.assets for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "assets: owner can insert"
  on public.assets for insert to authenticated
  with check (owner_id = (select auth.uid()));

create policy "assets: owner can update"
  on public.assets for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()));

create policy "assets: owner can delete"
  on public.assets for delete to authenticated
  using (owner_id = (select auth.uid()));

-- Ownership check used by child-table policies: is this asset owned by the caller?
-- SECURITY INVOKER on purpose: it runs under the caller's RLS, so it can never reveal
-- the existence of another user's asset.
create or replace function public.owns_asset(p_asset_id uuid)
returns boolean
language sql
stable
security invoker
set search_path = ''
as $$
  select exists (
    select 1 from public.assets a
    where a.id = p_asset_id and a.owner_id = (select auth.uid())
  );
$$;

-- Images of an asset. Binary data lives in the private 'asset-images' bucket under
-- {owner_id}/{asset_id}/{file}; this table stores metadata only.
create table public.asset_images (
  id            uuid primary key default gen_random_uuid(),
  asset_id      uuid not null references public.assets (id) on delete cascade,
  owner_id      uuid not null default auth.uid() references auth.users (id) on delete cascade,
  storage_path  text not null unique,
  caption       text check (char_length(caption) <= 200),
  width         int check (width > 0),
  height        int check (height > 0),
  size_bytes    bigint check (size_bytes >= 0),
  created_at    timestamptz not null default now(),
  constraint asset_images_path_scoped check (storage_path like owner_id::text || '/' || asset_id::text || '/%')
);

create index asset_images_asset_idx on public.asset_images (asset_id, created_at);

alter table public.asset_images enable row level security;

create policy "asset_images: owner can read"
  on public.asset_images for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "asset_images: owner can insert for own asset"
  on public.asset_images for insert to authenticated
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "asset_images: owner can update"
  on public.asset_images for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()) and public.owns_asset(asset_id));

create policy "asset_images: owner can delete"
  on public.asset_images for delete to authenticated
  using (owner_id = (select auth.uid()));
