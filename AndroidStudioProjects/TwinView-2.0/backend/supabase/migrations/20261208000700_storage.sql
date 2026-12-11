-- Private storage buckets. Every object path starts with the owner's user id:
--   asset-images/{owner_id}/{asset_id}/{file}
--   inspection-media/{owner_id}/{inspection_id}/{file}
--   reports/{owner_id}/{report_id}.csv
-- Clients read through short-lived signed URLs.

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values
  ('asset-images', 'asset-images', false, 10485760, array['image/jpeg', 'image/png', 'image/webp']),
  ('inspection-media', 'inspection-media', false, 10485760, array['image/jpeg', 'image/png', 'image/webp']),
  ('reports', 'reports', false, 20971520, array['text/csv', 'application/json', 'application/pdf'])
on conflict (id) do update
  set public = excluded.public,
      file_size_limit = excluded.file_size_limit,
      allowed_mime_types = excluded.allowed_mime_types;

create policy "storage: owner reads own objects"
  on storage.objects for select to authenticated
  using (
    bucket_id in ('asset-images', 'inspection-media', 'reports')
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

create policy "storage: owner uploads into own folder"
  on storage.objects for insert to authenticated
  with check (
    bucket_id in ('asset-images', 'inspection-media', 'reports')
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

create policy "storage: owner updates own objects"
  on storage.objects for update to authenticated
  using (
    bucket_id in ('asset-images', 'inspection-media', 'reports')
    and (storage.foldername(name))[1] = (select auth.uid())::text
  )
  with check (
    bucket_id in ('asset-images', 'inspection-media', 'reports')
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

create policy "storage: owner deletes own objects"
  on storage.objects for delete to authenticated
  using (
    bucket_id in ('asset-images', 'inspection-media', 'reports')
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );
