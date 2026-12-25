-- Creates a profile for every existing auth user that does not have one.
-- Needed for accounts registered BEFORE 20261208000200_profiles.sql was applied: the
-- on_auth_user_created trigger only fires for new sign-ups. Idempotent and non-destructive:
-- existing profiles are never modified.
insert into public.profiles (id, full_name)
select u.id, left(coalesce(u.raw_user_meta_data ->> 'full_name', ''), 120)
from auth.users u
where not exists (select 1 from public.profiles p where p.id = u.id)
on conflict (id) do nothing;
