-- Tests for the PROPOSED recognition migration (run with WITH_PROPOSED=1). Every block raises on failure.
\set ON_ERROR_STOP on

create or replace function pg_temp.act_as(uid text) returns void language plpgsql as $$
begin perform set_config('request.jwt.claim.sub', uid, false); execute 'set role authenticated'; end $$;

-- ---------- structure ----------------------------------------------------------------
do $$ begin
  if not (select relrowsecurity from pg_class where oid = 'public.recognition_sessions'::regclass) then
    raise exception 'TEST FAILED: RLS off on recognition_sessions'; end if;
  if not (select relrowsecurity from pg_class where oid = 'public.recognition_images'::regclass) then
    raise exception 'TEST FAILED: RLS off on recognition_images'; end if;
  if not exists (select 1 from storage.buckets where id = 'recognition-images' and public = false
                 and file_size_limit = 10485760
                 and allowed_mime_types = array['image/jpeg','image/png','image/webp']) then
    raise exception 'TEST FAILED: recognition-images bucket missing or not private/limited'; end if;
  -- existing storage policies untouched: still exactly 4 of them plus 3 new ones
  if (select count(*) from pg_policies where schemaname = 'storage' and tablename = 'objects') <> 7 then
    raise exception 'TEST FAILED: expected 4 existing + 3 new storage policies, got %',
      (select count(*) from pg_policies where schemaname = 'storage' and tablename = 'objects'); end if;
  if exists (select 1 from pg_policies where schemaname = 'storage' and policyname like 'recognition storage:%' and cmd = 'UPDATE') then
    raise exception 'TEST FAILED: recognition storage must have no UPDATE policy'; end if;
  if has_table_privilege('anon', 'public.recognition_sessions', 'SELECT')
     or has_table_privilege('anon', 'public.recognition_images', 'SELECT') then
    raise exception 'TEST FAILED: anon can read recognition tables'; end if;
  if has_column_privilege('authenticated', 'public.recognition_images', 'sha256', 'UPDATE')
     or has_column_privilege('authenticated', 'public.recognition_images', 'original_path', 'UPDATE') then
    raise exception 'TEST FAILED: immutable image columns are updatable'; end if;
  if not has_column_privilege('authenticated', 'public.recognition_images', 'ocr', 'UPDATE') then
    raise exception 'TEST FAILED: ocr column should be updatable'; end if;
end $$;

-- ai_usage: new feature value accepted, existing values still accepted, garbage still rejected
set role service_role;
insert into public.ai_usage (owner_id, provider, model, feature, success)
values ('11111111-1111-1111-1111-111111111111', 'groq', 'm', 'machine_recognition', true),
       ('11111111-1111-1111-1111-111111111111', 'groq', 'm', 'chat', true);
do $$ begin
  begin
    insert into public.ai_usage (owner_id, provider, model, feature, success)
    values ('11111111-1111-1111-1111-111111111111', 'groq', 'm', 'bogus', true);
    raise exception 'TEST FAILED: unknown ai_usage feature accepted';
  exception when check_violation then null;
  end;
end $$;
reset role;

-- ---------- Bob: an asset and a session to attack -------------------------------------
select pg_temp.act_as('22222222-2222-2222-2222-222222222222');
insert into public.assets (id, name, serial_number) values ('bbbbbbbb-1111-0000-0000-000000000001', 'Bob Pump', 'BOB-PUMP-1');
insert into public.recognition_sessions (id, client_session_id, pipeline_version)
values ('dddddddd-2222-0000-0000-000000000001', 'bob-session-0001', 'tv-img-1.0.0');
reset role;

-- ---------- Alice: normal use ---------------------------------------------------------
select pg_temp.act_as('11111111-1111-1111-1111-111111111111');
insert into public.assets (id, name, serial_number) values ('aaaaaaaa-1111-0000-0000-000000000001', 'Alice Motor', 'ALICE-MOTOR-1');
insert into public.recognition_sessions (id, client_session_id, pipeline_version, recognition_engine, quality_summary)
values ('dddddddd-1111-0000-0000-000000000001', 'alice-session-0001', 'tv-img-1.0.0', 'ocr:mlkit-text-latin-16.0.1',
        '{"photos":2,"retake":1}');

do $$ begin
  if (select owner_id from public.recognition_sessions where id = 'dddddddd-1111-0000-0000-000000000001')
     <> '11111111-1111-1111-1111-111111111111' then raise exception 'TEST FAILED: owner default'; end if;
  if (select status from public.recognition_sessions where id = 'dddddddd-1111-0000-0000-000000000001') <> 'draft'
    then raise exception 'TEST FAILED: default status'; end if;
  if (select count(*) from public.recognition_sessions) <> 1 then raise exception 'TEST FAILED: alice sees bob session'; end if;
end $$;

-- duplicate client session id (retry) is rejected -> the app reuses the existing row
do $$ begin
  begin
    insert into public.recognition_sessions (client_session_id, pipeline_version) values ('alice-session-0001', 'x');
    raise exception 'TEST FAILED: duplicate client_session_id accepted';
  exception when unique_violation then null;
  end;
end $$;

-- spoofed owner rejected
do $$ begin
  begin
    insert into public.recognition_sessions (owner_id, client_session_id, pipeline_version)
    values ('22222222-2222-2222-2222-222222222222', 'spoof-session-01', 'x');
    raise exception 'TEST FAILED: spoofed owner accepted';
  exception when insufficient_privilege then null;
  end;
end $$;

-- cannot confirm against someone else's asset; confirmed needs confirmed_at
do $$ begin
  begin
    update public.recognition_sessions set confirmed_asset_id = 'bbbbbbbb-1111-0000-0000-000000000001'
    where id = 'dddddddd-1111-0000-0000-000000000001';
    raise exception 'TEST FAILED: confirmed against another user asset';
  exception when insufficient_privilege then null;
  end;
  begin
    update public.recognition_sessions set status = 'confirmed' where id = 'dddddddd-1111-0000-0000-000000000001';
    raise exception 'TEST FAILED: confirmed without confirmed_at';
  exception when check_violation then null;
  end;
end $$;
update public.recognition_sessions
set status = 'confirmed', confirmed_at = now(), confirmed_asset_id = 'aaaaaaaa-1111-0000-0000-000000000001'
where id = 'dddddddd-1111-0000-0000-000000000001';
update public.recognition_sessions set status = 'analysed', confirmed_at = null, confirmed_asset_id = null
where id = 'dddddddd-1111-0000-0000-000000000001';

-- images
insert into public.recognition_images (id, session_id, client_capture_id, kind, original_path, processed_path,
  sha256, mime_type, width, height, size_bytes, processed_width, processed_height, quality_verdict,
  quality_metrics, processing, pipeline_version, pipeline_fingerprint)
values ('eeeeeeee-1111-0000-0000-000000000001', 'dddddddd-1111-0000-0000-000000000001', 'alice-capture-0001', 'nameplate',
  '11111111-1111-1111-1111-111111111111/dddddddd-1111-0000-0000-000000000001/alice-capture-0001/original.jpg',
  '11111111-1111-1111-1111-111111111111/dddddddd-1111-0000-0000-000000000001/alice-capture-0001/processed.jpg',
  repeat('a', 64), 'image/jpeg', 1440, 1920, 61000, 1200, 600, 'usable',
  '{"sharpness":140.2}', '{"steps":[]}', 'tv-img-1.0.0', '0123456789abcdef');

do $$ begin
  -- path outside the owner/session folder
  begin
    insert into public.recognition_images (session_id, client_capture_id, kind, original_path, sha256, mime_type, size_bytes, pipeline_version)
    values ('dddddddd-1111-0000-0000-000000000001', 'alice-capture-0002', 'component',
            'elsewhere/original.jpg', repeat('b', 64), 'image/jpeg', 10, 'x');
    raise exception 'TEST FAILED: unscoped path accepted';
  exception when check_violation then null;
  end;
  -- image in Bob's session
  begin
    insert into public.recognition_images (session_id, client_capture_id, kind, original_path, sha256, mime_type, size_bytes, pipeline_version)
    values ('dddddddd-2222-0000-0000-000000000001', 'alice-capture-0003', 'component',
            '11111111-1111-1111-1111-111111111111/dddddddd-2222-0000-0000-000000000001/x/original.jpg',
            repeat('c', 64), 'image/jpeg', 10, 'x');
    raise exception 'TEST FAILED: image added to another user session';
  exception when insufficient_privilege then null;
  end;
  -- disallowed type / size / hash
  begin
    insert into public.recognition_images (session_id, client_capture_id, kind, original_path, sha256, mime_type, size_bytes, pipeline_version)
    values ('dddddddd-1111-0000-0000-000000000001', 'alice-capture-0004', 'component',
            '11111111-1111-1111-1111-111111111111/dddddddd-1111-0000-0000-000000000001/y/original.gif',
            repeat('d', 64), 'image/gif', 10, 'x');
    raise exception 'TEST FAILED: gif accepted';
  exception when check_violation then null;
  end;
  begin
    insert into public.recognition_images (session_id, client_capture_id, kind, original_path, sha256, mime_type, size_bytes, pipeline_version)
    values ('dddddddd-1111-0000-0000-000000000001', 'alice-capture-0005', 'component',
            '11111111-1111-1111-1111-111111111111/dddddddd-1111-0000-0000-000000000001/z/original.jpg',
            'not-a-hash', 'image/jpeg', 10485761, 'x');
    raise exception 'TEST FAILED: bad hash / oversize accepted';
  exception when check_violation then null;
  end;
  -- originals are immutable
  begin
    update public.recognition_images set sha256 = repeat('f', 64) where id = 'eeeeeeee-1111-0000-0000-000000000001';
    raise exception 'TEST FAILED: sha256 updated';
  exception when insufficient_privilege then null;
  end;
  begin
    update public.recognition_images set original_path = original_path || 'x' where id = 'eeeeeeee-1111-0000-0000-000000000001';
    raise exception 'TEST FAILED: original_path updated';
  exception when insufficient_privilege then null;
  end;
end $$;
update public.recognition_images set ocr = '{"schema":"twinview.ocr.v1"}' where id = 'eeeeeeee-1111-0000-0000-000000000001';

-- storage
insert into storage.objects (bucket_id, name) values
  ('recognition-images', '11111111-1111-1111-1111-111111111111/dddddddd-1111-0000-0000-000000000001/alice-capture-0001/original.jpg'),
  ('recognition-images', '11111111-1111-1111-1111-111111111111/dddddddd-1111-0000-0000-000000000001/alice-capture-0001/processed.jpg');

do $$
declare n int;
begin
  begin  -- own folder, but Bob's session id
    insert into storage.objects (bucket_id, name)
    values ('recognition-images', '11111111-1111-1111-1111-111111111111/dddddddd-2222-0000-0000-000000000001/x/original.jpg');
    raise exception 'TEST FAILED: upload into a session the user does not own';
  exception when insufficient_privilege then null;
  end;
  begin  -- not a uuid: rejected without a cast error
    insert into storage.objects (bucket_id, name)
    values ('recognition-images', '11111111-1111-1111-1111-111111111111/not-a-session/x/original.jpg');
    raise exception 'TEST FAILED: non-uuid session folder accepted';
  exception when insufficient_privilege then null;
  end;
  begin  -- another user's folder
    insert into storage.objects (bucket_id, name)
    values ('recognition-images', '22222222-2222-2222-2222-222222222222/dddddddd-2222-0000-0000-000000000001/x/original.jpg');
    raise exception 'TEST FAILED: upload into another user folder accepted';
  exception when insufficient_privilege then null;
  end;
  begin  -- too shallow: no session folder at all
    insert into storage.objects (bucket_id, name)
    values ('recognition-images', '11111111-1111-1111-1111-111111111111/original.jpg');
    raise exception 'TEST FAILED: object without a session folder accepted';
  exception when insufficient_privilege then null;
  end;
  -- no overwrite: UPDATE has no policy, so it changes nothing
  update storage.objects set name = name || '.bak' where bucket_id = 'recognition-images';
  get diagnostics n = row_count;
  if n <> 0 then raise exception 'TEST FAILED: recognition object was updated'; end if;
end $$;

reset role;

-- ---------- Bob cannot see or touch Alice's recognition data ----------------------------
select pg_temp.act_as('22222222-2222-2222-2222-222222222222');
do $$
declare n int;
begin
  if (select count(*) from public.recognition_sessions) <> 1 then raise exception 'TEST FAILED: bob sees alice sessions'; end if;
  if (select count(*) from public.recognition_images) <> 0 then raise exception 'TEST FAILED: bob sees alice images'; end if;
  if (select count(*) from storage.objects where bucket_id = 'recognition-images') <> 0 then
    raise exception 'TEST FAILED: bob sees alice recognition objects'; end if;
  delete from public.recognition_sessions where id = 'dddddddd-1111-0000-0000-000000000001';
  get diagnostics n = row_count;
  if n <> 0 then raise exception 'TEST FAILED: bob deleted alice session'; end if;
  delete from storage.objects where bucket_id = 'recognition-images' and name like '11111111-%';
  get diagnostics n = row_count;
  if n <> 0 then raise exception 'TEST FAILED: bob deleted alice objects'; end if;
  update public.recognition_images set ocr = '{}' where session_id = 'dddddddd-1111-0000-0000-000000000001';
  get diagnostics n = row_count;
  if n <> 0 then raise exception 'TEST FAILED: bob updated alice image'; end if;
end $$;
reset role;

-- ---------- anon has nothing -------------------------------------------------------------
set role anon;
do $$ begin
  begin
    perform 1 from public.recognition_sessions;
    raise exception 'TEST FAILED: anon read recognition_sessions';
  exception when insufficient_privilege then null;
  end;
end $$;
reset role;

-- ---------- deleting a session removes its image rows; asset deletion keeps the session --
select pg_temp.act_as('11111111-1111-1111-1111-111111111111');
update public.recognition_sessions
set status = 'confirmed', confirmed_at = now(), confirmed_asset_id = 'aaaaaaaa-1111-0000-0000-000000000001'
where id = 'dddddddd-1111-0000-0000-000000000001';
delete from public.assets where id = 'aaaaaaaa-1111-0000-0000-000000000001';
do $$ begin
  if (select confirmed_asset_id from public.recognition_sessions where id = 'dddddddd-1111-0000-0000-000000000001') is not null
    then raise exception 'TEST FAILED: confirmed_asset_id not cleared on asset delete'; end if;
  if (select status from public.recognition_sessions where id = 'dddddddd-1111-0000-0000-000000000001') <> 'confirmed'
    then raise exception 'TEST FAILED: confirmation history lost'; end if;
end $$;
delete from public.recognition_sessions where id = 'dddddddd-1111-0000-0000-000000000001';
do $$ begin
  if (select count(*) from public.recognition_images) <> 0 then raise exception 'TEST FAILED: images not cascaded'; end if;
end $$;
reset role;

select 'recognition tests passed' as result;
