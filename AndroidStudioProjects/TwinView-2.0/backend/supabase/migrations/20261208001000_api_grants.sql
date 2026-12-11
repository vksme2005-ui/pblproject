-- Explicit, least-privilege grants for the Supabase API roles.
--
-- Why: this project does not add default privileges for the API roles on new tables in
-- `public`, so every request failed with "42501 permission denied for table ..." (observed in
-- the TwinView 2.0 app log, 2026-12-08). GRANTs decide WHICH OPERATIONS a role may attempt on a
-- table; Row Level Security (unchanged, enabled on every table) decides WHICH ROWS.
-- Nothing here disables or weakens RLS. Idempotent: safe to re-run.
--
--   anon          -> no table access, no function access
--   authenticated -> exactly the operations that have an RLS policy, nothing more
--   service_role  -> DML only (Edge Functions; bypasses RLS by design; never in the Android app)
--
-- The project has no sequences (all keys are gen_random_uuid()), so none are granted.
-- New tables added later need their own GRANTs in their migration.

-- ---------------------------------------------------------------------------
-- Schema
-- ---------------------------------------------------------------------------
grant usage on schema public to authenticated, service_role;

-- ---------------------------------------------------------------------------
-- authenticated: one line per table, matching its RLS policies
-- ---------------------------------------------------------------------------
grant select, insert, update, delete on table public.assets              to authenticated;  -- 4 owner policies
grant select, insert, update, delete on table public.asset_images        to authenticated;  -- 4 owner policies
grant select, insert, update, delete on table public.inspections         to authenticated;  -- 4 owner policies
grant select, insert,         delete on table public.inspection_media    to authenticated;  -- no update policy
grant select, insert, update, delete on table public.maintenance_records to authenticated;  -- 4 owner policies
grant select, insert, update, delete on table public.ai_conversations    to authenticated;  -- 4 owner policies
grant select, insert, update, delete on table public.reports             to authenticated;  -- 4 owner policies
grant select,         update         on table public.profiles            to authenticated;  -- insert by trigger, delete by cascade
grant select                         on table public.asset_categories    to authenticated;  -- shared lookup
grant select                         on table public.ai_messages         to authenticated;  -- written by Edge Functions only
grant select                         on table public.ai_usage            to authenticated;  -- written by Edge Functions only

-- Belt and braces: anything broader that may already exist is removed.
revoke update on table public.inspection_media from authenticated;
revoke insert, delete on table public.profiles from authenticated;
revoke insert, update, delete on table public.asset_categories from authenticated;
revoke insert, update, delete on table public.ai_messages, public.ai_usage from authenticated;
revoke truncate, references, trigger on all tables in schema public from authenticated;
revoke all on all tables in schema public from anon;
-- PUBLIC (every role, including anon) never needs table or sequence access here. PostgreSQL does
-- not grant these by default; the REVOKEs make sure, whatever the live project's history.
revoke all on all tables    in schema public from public;
revoke all on all sequences in schema public from public, anon;

-- ---------------------------------------------------------------------------
-- service_role (Edge Functions)
-- ---------------------------------------------------------------------------
grant select, insert, update, delete on all tables in schema public to service_role;

-- ---------------------------------------------------------------------------
-- Functions: remove the implicit PUBLIC execute grant, then grant only what is used.
-- Listed one by one (not "all functions in schema public") so functions that the platform or an
-- extension may own in this schema are left untouched.
-- Intentionally NOT revoked from PUBLIC: USAGE on schema public (Supabase's own roles resolve
-- names through it; it gives no access to any object by itself) and USAGE on the enum types
-- (needed to read/write enum columns; types hold no data).
-- ---------------------------------------------------------------------------
revoke execute on function public.owns_asset(uuid)       from public, anon;
revoke execute on function public.normalize_serial(text) from public, anon;
revoke execute on function public.set_updated_at()       from public, anon;  -- trigger-only
revoke execute on function public.dashboard_summary()    from public, anon;
revoke execute on function public.ai_requests_today()    from public, anon;
revoke execute on function public.handle_new_user()      from public, anon, authenticated;  -- trigger-only

grant execute on function public.owns_asset(uuid)       to authenticated, service_role;  -- used by RLS policies
grant execute on function public.normalize_serial(text) to authenticated, service_role;  -- assets.serial_key
grant execute on function public.dashboard_summary()    to authenticated, service_role;  -- app RPC
grant execute on function public.ai_requests_today()    to authenticated, service_role;  -- app RPC
