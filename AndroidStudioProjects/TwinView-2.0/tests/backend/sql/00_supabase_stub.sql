-- Minimal stand-in for the parts of a Supabase database the migrations depend on.
-- Used ONLY by the local test harness (tests/backend/sql/run.sh); never applied to Supabase.
create role anon nologin noinherit;
create role authenticated nologin noinherit;
create role service_role nologin noinherit bypassrls;

create schema if not exists extensions;
create schema auth;
create schema storage;

grant usage on schema public, extensions, auth, storage to anon, authenticated, service_role;

create table auth.users (
  id uuid primary key,
  email text unique,
  raw_user_meta_data jsonb default '{}'::jsonb,
  created_at timestamptz default now()
);

create function auth.uid() returns uuid language sql stable as $$
  select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid
$$;

create table storage.buckets (
  id text primary key, name text not null, public boolean default false,
  file_size_limit bigint, allowed_mime_types text[]
);
create table storage.objects (
  id uuid primary key default gen_random_uuid(),
  bucket_id text references storage.buckets(id),
  name text not null,
  owner uuid,
  created_at timestamptz default now()
);
alter table storage.objects enable row level security;
create function storage.foldername(name text) returns text[] language sql immutable as $$
  select (string_to_array(name, '/'))[1:array_length(string_to_array(name, '/'), 1) - 1]
$$;

grant select on auth.users to service_role;
grant all on storage.objects to anon, authenticated, service_role;
grant select on storage.buckets to anon, authenticated, service_role;

-- No automatic table grants to the API roles. Older Supabase projects add default privileges
-- for anon/authenticated/service_role in public; the TwinView 2.0 project (jzhrjnzvwnkufkmzhigq)
-- does NOT (observed: "42501 permission denied for table profiles"). The migrations therefore
-- grant exactly what each role needs (20261208001000_api_grants.sql) and must pass without
-- relying on defaults. Postgres still grants EXECUTE on new functions to PUBLIC by default.
--
-- Observed on the live project (read-only pg_default_acl check, 2026-12-09): tables created by
-- role postgres in public DO get TRUNCATE/REFERENCES/TRIGGER/MAINTAIN ("Dxtm") for anon,
-- authenticated and service_role. Mirrored here (MAINTAIN exists only on PostgreSQL 17+) so the
-- privilege tests catch any new table that forgets to revoke them.
do $$ begin
  if current_setting('server_version_num')::int >= 170000 then
    execute 'alter default privileges for role postgres in schema public grant truncate, references, trigger, maintain on tables to anon, authenticated, service_role';
  else
    execute 'alter default privileges for role postgres in schema public grant truncate, references, trigger on tables to anon, authenticated, service_role';
  end if;
end $$;
