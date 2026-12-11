-- RLS / constraint behaviour tests. Every block raises on failure (run with ON_ERROR_STOP).
\set ON_ERROR_STOP on

insert into auth.users (id, email, raw_user_meta_data) values
  ('11111111-1111-1111-1111-111111111111', 'alice@example.com', '{"full_name":"Alice Engineer"}'),
  ('22222222-2222-2222-2222-222222222222', 'bob@example.com',   '{"full_name":"Bob Technician"}');

-- helper to impersonate an API user
create or replace function pg_temp.act_as(uid text) returns void language plpgsql as $$
begin
  perform set_config('request.jwt.claim.sub', uid, false);
  execute 'set role authenticated';
end $$;

do $$ begin
  if (select count(*) from public.profiles) <> 3 then raise exception 'expected 3 profiles (1 backfilled + 2 via trigger), got %', (select count(*) from public.profiles); end if;
  if (select full_name from public.profiles where id = '33333333-3333-3333-3333-333333333333') <> 'Early Adopter'
    then raise exception 'backfill did not create the pre-existing user profile'; end if;
  if (select full_name from public.profiles where id = '11111111-1111-1111-1111-111111111111') <> 'Alice Engineer'
    then raise exception 'profile full_name not copied'; end if;
  if (select count(*) from public.asset_categories) < 10 then raise exception 'seed categories missing'; end if;
end $$;

-- ===== Alice creates data =====
select pg_temp.act_as('11111111-1111-1111-1111-111111111111');

insert into public.assets (id, name, category, serial_number, status, specifications)
values ('aaaaaaaa-0000-0000-0000-000000000001', 'CNC Mill 1', 'cnc_machine', 'sn-001 a', 'active', '{"Power":"5.5 kW"}');

do $$ begin
  if (select owner_id from public.assets where id = 'aaaaaaaa-0000-0000-0000-000000000001')
     <> '11111111-1111-1111-1111-111111111111' then raise exception 'owner_id default not applied'; end if;
  if (select serial_key from public.assets where id = 'aaaaaaaa-0000-0000-0000-000000000001') <> 'SN-001A'
    then raise exception 'serial_key normalisation wrong'; end if;
end $$;

-- duplicate serial (different case/spacing) must be rejected
do $$ begin
  begin
    insert into public.assets (name, serial_number) values ('Dup', 'SN-001A');
    raise exception 'TEST FAILED: duplicate serial accepted';
  exception when unique_violation then null;
  end;
end $$;

-- cannot create an asset owned by someone else
do $$ begin
  begin
    insert into public.assets (name, serial_number, owner_id) values ('Spoof', 'X1', '22222222-2222-2222-2222-222222222222');
    raise exception 'TEST FAILED: spoofed owner accepted';
  exception when insufficient_privilege then null;
  end;
end $$;

insert into public.inspections (id, asset_id, condition, checklist, notes)
values ('bbbbbbbb-0000-0000-0000-000000000001', 'aaaaaaaa-0000-0000-0000-000000000001', 'fair',
        '[{"item":"Guards in place","ok":true}]', 'Minor coolant leak');

insert into public.maintenance_records (asset_id, title, maintenance_type, status, performed_on, next_due_on)
values ('aaaaaaaa-0000-0000-0000-000000000001', 'Replace coolant seal', 'corrective', 'completed',
        current_date - 40, current_date - 10);

-- completed maintenance without date is rejected
do $$ begin
  begin
    insert into public.maintenance_records (asset_id, title, status) values ('aaaaaaaa-0000-0000-0000-000000000001', 'x', 'completed');
    raise exception 'TEST FAILED: completed record without date accepted';
  exception when check_violation then null;
  end;
end $$;

insert into public.asset_images (asset_id, storage_path)
values ('aaaaaaaa-0000-0000-0000-000000000001',
        '11111111-1111-1111-1111-111111111111/aaaaaaaa-0000-0000-0000-000000000001/front.jpg');

-- image path outside the owner/asset folder rejected
do $$ begin
  begin
    insert into public.asset_images (asset_id, storage_path) values ('aaaaaaaa-0000-0000-0000-000000000001', 'elsewhere/x.jpg');
    raise exception 'TEST FAILED: unscoped image path accepted';
  exception when check_violation then null;
  end;
end $$;

insert into public.ai_conversations (id, title, asset_id)
values ('cccccccc-0000-0000-0000-000000000001', 'Coolant leak', 'aaaaaaaa-0000-0000-0000-000000000001');

-- clients may not write AI messages or usage directly
do $$ begin
  begin
    insert into public.ai_messages (conversation_id, owner_id, role, content)
    values ('cccccccc-0000-0000-0000-000000000001', '11111111-1111-1111-1111-111111111111', 'assistant', 'fake');
    raise exception 'TEST FAILED: client inserted ai_message';
  exception when insufficient_privilege then null;
  end;
  begin
    insert into public.ai_usage (owner_id, provider, model, success)
    values ('11111111-1111-1111-1111-111111111111', 'groq', 'x', true);
    raise exception 'TEST FAILED: client inserted ai_usage';
  exception when insufficient_privilege then null;
  end;
end $$;

-- storage: own folder ok, other folder rejected
insert into storage.objects (bucket_id, name)
values ('asset-images', '11111111-1111-1111-1111-111111111111/aaaaaaaa-0000-0000-0000-000000000001/front.jpg');
do $$ begin
  begin
    insert into storage.objects (bucket_id, name) values ('asset-images', '22222222-2222-2222-2222-222222222222/x/y.jpg');
    raise exception 'TEST FAILED: upload into another user folder accepted';
  exception when insufficient_privilege then null;
  end;
end $$;

do $$
declare s jsonb;
begin
  s := public.dashboard_summary();
  if (s->>'total_assets')::int <> 1 then raise exception 'dashboard total wrong: %', s; end if;
  if (s->>'inspections_30d')::int <> 1 then raise exception 'dashboard inspections wrong: %', s; end if;
  if (s->>'maintenance_overdue')::int <> 1 then raise exception 'dashboard overdue wrong: %', s; end if;
  if jsonb_array_length(s->'recent_activity') <> 2 then raise exception 'recent activity wrong: %', s; end if;
end $$;

reset role;

-- ===== Service role (Edge Function) writes AI rows =====
set role service_role;
insert into public.ai_messages (conversation_id, owner_id, role, content, provider, model)
values ('cccccccc-0000-0000-0000-000000000001', '11111111-1111-1111-1111-111111111111', 'assistant', 'Check the seal.', 'groq', 'llama');
insert into public.ai_usage (owner_id, conversation_id, provider, model, prompt_tokens, completion_tokens, success)
values ('11111111-1111-1111-1111-111111111111', 'cccccccc-0000-0000-0000-000000000001', 'groq', 'llama', 100, 20, true);
reset role;

-- ===== Bob sees none of Alice's data and cannot touch it =====
select pg_temp.act_as('22222222-2222-2222-2222-222222222222');

do $$ begin
  if (select count(*) from public.assets) <> 0 then raise exception 'TEST FAILED: bob sees alice assets'; end if;
  if (select count(*) from public.inspections) <> 0 then raise exception 'TEST FAILED: bob sees inspections'; end if;
  if (select count(*) from public.maintenance_records) <> 0 then raise exception 'TEST FAILED: bob sees maintenance'; end if;
  if (select count(*) from public.ai_messages) <> 0 then raise exception 'TEST FAILED: bob sees ai messages'; end if;
  if (select count(*) from public.ai_usage) <> 0 then raise exception 'TEST FAILED: bob sees ai usage'; end if;
  if (select count(*) from public.profiles) <> 1 then raise exception 'TEST FAILED: bob sees other profiles'; end if;
  if (select count(*) from storage.objects) <> 0 then raise exception 'TEST FAILED: bob sees alice objects'; end if;
  if (public.dashboard_summary()->>'total_assets')::int <> 0 then raise exception 'TEST FAILED: dashboard leaks'; end if;
end $$;

-- Bob cannot attach records to Alice's asset
do $$ begin
  begin
    insert into public.maintenance_records (asset_id, title, status) values ('aaaaaaaa-0000-0000-0000-000000000001', 'hijack', 'scheduled');
    raise exception 'TEST FAILED: bob attached maintenance to alice asset';
  exception when insufficient_privilege then null;
  end;
  begin
    insert into public.ai_conversations (title, asset_id) values ('peek', 'aaaaaaaa-0000-0000-0000-000000000001');
    raise exception 'TEST FAILED: bob linked conversation to alice asset';
  exception when insufficient_privilege then null;
  end;
end $$;

-- Bob's update/delete on Alice's rows silently affect 0 rows
update public.assets set name = 'pwned' where id = 'aaaaaaaa-0000-0000-0000-000000000001';
delete from public.assets where id = 'aaaaaaaa-0000-0000-0000-000000000001';

-- Bob can use the same serial number in his own register (uniqueness is per owner)
insert into public.assets (name, serial_number) values ('Bob pump', 'SN-001A');

reset role;

do $$ begin
  if (select name from public.assets where id = 'aaaaaaaa-0000-0000-0000-000000000001') <> 'CNC Mill 1'
    then raise exception 'TEST FAILED: bob modified alice asset'; end if;
end $$;

-- anon (publishable key, not signed in) has no table privileges at all
set role anon;
do $$
declare t text;
begin
  foreach t in array array['assets','profiles','inspections','maintenance_records','ai_conversations','ai_messages','ai_usage','reports','asset_categories'] loop
    begin
      execute format('select count(*) from public.%I', t);
      raise exception 'TEST FAILED: anon can read %', t;
    exception when insufficient_privilege then null;
    end;
  end loop;
  begin
    perform public.dashboard_summary();
    raise exception 'TEST FAILED: anon can call dashboard_summary';
  exception when insufficient_privilege then null;
  end;
end $$;
reset role;

-- authenticated cannot update ai_usage / delete profiles (no privilege, independent of RLS)
select pg_temp.act_as('11111111-1111-1111-1111-111111111111');
do $$ begin
  begin
    update public.ai_usage set success = true;
    raise exception 'TEST FAILED: client updated ai_usage';
  exception when insufficient_privilege then null;
  end;
  begin
    delete from public.profiles;
    raise exception 'TEST FAILED: client deleted profiles';
  exception when insufficient_privilege then null;
  end;
  if (select count(*) from public.asset_categories) < 10 then raise exception 'TEST FAILED: categories not readable'; end if;
end $$;
reset role;

-- cascade: deleting Alice's asset removes children
select pg_temp.act_as('11111111-1111-1111-1111-111111111111');
delete from public.assets where id = 'aaaaaaaa-0000-0000-0000-000000000001';
do $$ begin
  if (select count(*) from public.inspections) <> 0 then raise exception 'cascade inspections failed'; end if;
  if (select count(*) from public.maintenance_records) <> 0 then raise exception 'cascade maintenance failed'; end if;
  if (select asset_id from public.ai_conversations where id = 'cccccccc-0000-0000-0000-000000000001') is not null
    then raise exception 'conversation asset_id not set null'; end if;
end $$;
reset role;

\echo 'ALL RLS TESTS PASSED'
