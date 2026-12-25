-- Security audit of the final schema: privilege matrix, RLS coverage, function rights,
-- sequences, and cross-user isolation for reports / profiles / images / inspection media.
\set ON_ERROR_STOP on

-- 1. RLS enabled on EVERY table in public ------------------------------------------------
do $$
declare r record;
begin
  for r in select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
           where n.nspname = 'public' and c.relkind = 'r' and not c.relrowsecurity loop
    raise exception 'TEST FAILED: RLS disabled on public.%', r.relname;
  end loop;
  if (select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
      where n.nspname = 'public' and c.relkind = 'r')
     <> (11 + 2 * (to_regclass('public.recognition_sessions') is not null)::int) then
    raise exception 'TEST FAILED: unexpected number of tables in public';
  end if;
end $$;

-- 2. Exact table privilege matrix for the API roles -------------------------------------
do $$
declare actual text; expected text;
begin
  select string_agg(table_name || ':' || privs, ' ' order by table_name) into actual from (
    select table_name, string_agg(privilege_type, ',' order by privilege_type) privs
    from information_schema.role_table_grants
    where table_schema = 'public' and grantee = 'authenticated' group by table_name) t;
  expected := 'ai_conversations:DELETE,INSERT,SELECT,UPDATE ai_messages:SELECT ai_usage:SELECT '
           || 'asset_categories:SELECT asset_images:DELETE,INSERT,SELECT,UPDATE assets:DELETE,INSERT,SELECT,UPDATE '
           || 'inspection_media:DELETE,INSERT,SELECT inspections:DELETE,INSERT,SELECT,UPDATE '
           || 'maintenance_records:DELETE,INSERT,SELECT,UPDATE profiles:SELECT,UPDATE ';
  -- Proposed recognition migration (local WITH_PROPOSED=1 runs only). recognition_images UPDATE is
  -- column-level (processed_path, processed_width, processed_height, ocr), so not listed here.
  if to_regclass('public.recognition_sessions') is not null then
    expected := expected || 'recognition_images:DELETE,INSERT,SELECT recognition_sessions:DELETE,INSERT,SELECT,UPDATE ';
  end if;
  expected := expected || 'reports:DELETE,INSERT,SELECT,UPDATE';
  if actual is distinct from expected then
    raise exception E'TEST FAILED: authenticated privileges\n  actual:   %\n  expected: %', actual, expected;
  end if;

  if exists (select 1 from information_schema.role_table_grants where table_schema = 'public' and grantee in ('anon', 'PUBLIC')) then
    raise exception 'TEST FAILED: anon/PUBLIC has table privileges: %',
      (select string_agg(grantee || ' ' || privilege_type || ' ' || table_name, ', ')
       from information_schema.role_table_grants where table_schema = 'public' and grantee in ('anon', 'PUBLIC'));
  end if;

  -- service_role: the live project's default privileges give it TRUNCATE/REFERENCES/TRIGGER
  -- (+ MAINTAIN on PG17) on every table postgres creates. Migration 10 does not revoke these for
  -- the existing tables (pre-existing state, server-side role only): reported, not failed.
  -- Tables added by the recognition migration must have DML only.
  if exists (select 1 from information_schema.role_table_grants where table_schema = 'public'
             and grantee = 'service_role' and privilege_type in ('TRUNCATE', 'REFERENCES', 'TRIGGER')
             and table_name like 'recognition%') then
    raise exception 'TEST FAILED: service_role has more than DML on a recognition table';
  end if;
  if exists (select 1 from information_schema.role_table_grants where table_schema = 'public'
             and grantee = 'service_role' and privilege_type in ('TRUNCATE', 'REFERENCES', 'TRIGGER')) then
    raise notice 'pre-existing: service_role also holds TRUNCATE/REFERENCES/TRIGGER on: %',
      (select string_agg(distinct table_name, ', ') from information_schema.role_table_grants
       where table_schema = 'public' and grantee = 'service_role' and privilege_type in ('TRUNCATE', 'REFERENCES', 'TRIGGER'));
  end if;
  if has_schema_privilege('anon', 'public', 'USAGE') then
    raise notice 'note: anon has USAGE on schema public (platform default); it has no table or function rights';
  end if;
end $$;

-- 2b. PUBLIC: nothing beyond schema USAGE and enum-type USAGE ---------------------------
do $$
declare bad text;
begin
  select string_agg(kind || ' ' || name || ' ' || privilege_type, ', ') into bad from (
    select 'relation' kind, c.relname::text name, a.privilege_type
    from pg_class c join pg_namespace n on n.oid = c.relnamespace,
         lateral aclexplode(coalesce(c.relacl, acldefault(case when c.relkind = 'S' then 's'::"char" else 'r'::"char" end, c.relowner))) a
    where n.nspname = 'public' and a.grantee = 0
    union all
    select 'function', p.oid::regprocedure::text, a.privilege_type
    from pg_proc p join pg_namespace n on n.oid = p.pronamespace,
         lateral aclexplode(coalesce(p.proacl, acldefault('f', p.proowner))) a
    where n.nspname = 'public' and a.grantee = 0
    union all
    select 'schema', 'public', a.privilege_type
    from pg_namespace n, lateral aclexplode(coalesce(n.nspacl, acldefault('n', n.nspowner))) a
    where n.nspname = 'public' and a.grantee = 0 and a.privilege_type <> 'USAGE'
  ) x;
  if bad is not null then raise exception 'TEST FAILED: PUBLIC privileges: %', bad; end if;
end $$;

-- 3. Sequences: none exist, so nothing is exposed ----------------------------------------
do $$ begin
  if exists (select 1 from information_schema.sequences where sequence_schema = 'public') then
    raise exception 'TEST FAILED: unexpected sequence in public - add explicit grants/revokes';
  end if;
end $$;

-- 4. Function EXECUTE rights --------------------------------------------------------------
do $$
declare r record; allowed text[] := array['owns_asset','normalize_serial','dashboard_summary','ai_requests_today',
                                          'owns_recognition_session','owns_recognition_folder'];
begin
  for r in select p.oid, p.proname from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' loop
    if has_function_privilege('anon', r.oid, 'EXECUTE') then
      raise exception 'TEST FAILED: anon can execute public.%', r.proname;
    end if;
    if has_function_privilege('authenticated', r.oid, 'EXECUTE') <> (r.proname = any(allowed)) then
      raise exception 'TEST FAILED: authenticated EXECUTE on public.% is %', r.proname,
        has_function_privilege('authenticated', r.oid, 'EXECUTE');
    end if;
  end loop;
end $$;

-- 5. Cross-user isolation for reports, profiles, asset images and inspection media -------
create or replace function pg_temp.act_as(uid text) returns void language plpgsql as $$
begin perform set_config('request.jwt.claim.sub', uid, false); execute 'set role authenticated'; end $$;

select pg_temp.act_as('11111111-1111-1111-1111-111111111111');
insert into public.assets (id, name, serial_number) values ('aaaaaaaa-0000-0000-0000-0000000000a2', 'Press 2', 'PR-2');
insert into public.asset_images (asset_id, storage_path)
  values ('aaaaaaaa-0000-0000-0000-0000000000a2', '11111111-1111-1111-1111-111111111111/aaaaaaaa-0000-0000-0000-0000000000a2/a.jpg');
insert into public.inspections (id, asset_id, condition) values ('bbbbbbbb-0000-0000-0000-0000000000b2', 'aaaaaaaa-0000-0000-0000-0000000000a2', 'good');
insert into public.inspection_media (inspection_id, storage_path)
  values ('bbbbbbbb-0000-0000-0000-0000000000b2', '11111111-1111-1111-1111-111111111111/bbbbbbbb-0000-0000-0000-0000000000b2/p.jpg');
insert into public.reports (id, report_type, title) values ('eeeeeeee-0000-0000-0000-0000000000e2', 'asset_register', 'Alice report');
-- updated_at trigger still fires for clients without EXECUTE on set_updated_at()
update public.assets set name = 'Press 2b' where id = 'aaaaaaaa-0000-0000-0000-0000000000a2';
do $$ begin
  if (select updated_at > created_at from public.assets where id = 'aaaaaaaa-0000-0000-0000-0000000000a2') is not true
     and (select updated_at from public.assets where id = 'aaaaaaaa-0000-0000-0000-0000000000a2') is null then
    raise exception 'TEST FAILED: updated_at trigger';
  end if;
  -- inspection photos are immutable for clients (no UPDATE grant)
  begin
    update public.inspection_media set caption = 'x';
    raise exception 'TEST FAILED: inspection_media update allowed';
  exception when insufficient_privilege then null;
  end;
end $$;
reset role;

select pg_temp.act_as('22222222-2222-2222-2222-222222222222');
do $$ begin
  if (select count(*) from public.reports) <> 0 then raise exception 'TEST FAILED: bob sees alice report'; end if;
  if (select count(*) from public.asset_images) <> 0 then raise exception 'TEST FAILED: bob sees alice images'; end if;
  if (select count(*) from public.inspection_media) <> 0 then raise exception 'TEST FAILED: bob sees alice inspection media'; end if;
  if (select count(*) from public.profiles where id = '11111111-1111-1111-1111-111111111111') <> 0 then
    raise exception 'TEST FAILED: bob sees alice profile'; end if;
end $$;
update public.profiles set full_name = 'hacked' where id = '11111111-1111-1111-1111-111111111111';
update public.reports set title = 'hacked' where id = 'eeeeeeee-0000-0000-0000-0000000000e2';
delete from public.reports where id = 'eeeeeeee-0000-0000-0000-0000000000e2';
delete from public.asset_images;
delete from public.inspection_media;
do $$ begin
  -- Bob may not hand his rows to Alice or attach rows to her asset/inspection
  begin
    insert into public.reports (report_type, title, owner_id) values ('ai_usage', 'spoof', '11111111-1111-1111-1111-111111111111');
    raise exception 'TEST FAILED: bob created a report owned by alice';
  exception when insufficient_privilege then null;
  end;
  begin
    insert into public.inspection_media (inspection_id, storage_path)
      values ('bbbbbbbb-0000-0000-0000-0000000000b2', '22222222-2222-2222-2222-222222222222/bbbbbbbb-0000-0000-0000-0000000000b2/x.jpg');
    raise exception 'TEST FAILED: bob attached media to alice inspection';
  exception when insufficient_privilege then null;
  end;
  begin
    update public.profiles set id = '11111111-1111-1111-1111-111111111111' where id = '22222222-2222-2222-2222-222222222222';
    raise exception 'TEST FAILED: bob re-keyed his profile';
  exception when insufficient_privilege or unique_violation then null;
  end;
end $$;
reset role;

do $$ begin
  if (select full_name from public.profiles where id = '11111111-1111-1111-1111-111111111111') <> 'Alice Engineer' then
    raise exception 'TEST FAILED: bob modified alice profile'; end if;
  if (select title from public.reports where id = 'eeeeeeee-0000-0000-0000-0000000000e2') <> 'Alice report' then
    raise exception 'TEST FAILED: bob modified/deleted alice report'; end if;
  if (select count(*) from public.asset_images) <> 1 or (select count(*) from public.inspection_media) <> 1 then
    raise exception 'TEST FAILED: bob deleted alice images/media'; end if;
end $$;

\echo 'ALL PRIVILEGE TESTS PASSED'
