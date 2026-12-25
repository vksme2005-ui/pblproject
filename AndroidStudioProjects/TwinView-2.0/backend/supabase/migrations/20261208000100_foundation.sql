-- TwinView 2.0 - foundation: extensions, enums, shared helpers.
-- All application tables live in the public schema and are protected by RLS.

create extension if not exists pgcrypto with schema extensions;

-- ---------------------------------------------------------------------------
-- Enumerations
-- ---------------------------------------------------------------------------
create type public.asset_status as enum (
  'active', 'inactive', 'under_maintenance', 'faulty', 'decommissioned'
);

create type public.asset_criticality as enum ('low', 'medium', 'high', 'critical');

create type public.inspection_condition as enum ('good', 'fair', 'poor', 'critical');

create type public.inspection_status as enum ('draft', 'completed');

create type public.maintenance_type as enum (
  'preventive', 'corrective', 'predictive', 'inspection_follow_up', 'calibration', 'other'
);

create type public.maintenance_status as enum ('scheduled', 'in_progress', 'completed', 'cancelled');

create type public.ai_provider as enum ('groq', 'openai', 'gemini', 'anthropic');

create type public.ai_message_role as enum ('user', 'assistant', 'system');

create type public.report_type as enum (
  'asset_register', 'maintenance_history', 'inspection_summary', 'ai_usage'
);

create type public.report_status as enum ('pending', 'ready', 'failed');

-- ---------------------------------------------------------------------------
-- Helpers
-- ---------------------------------------------------------------------------

-- Keeps updated_at current on every UPDATE.
create or replace function public.set_updated_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.updated_at := now();
  return new;
end;
$$;

-- Canonical serial-number key: case/whitespace-insensitive ("ab 12-3" == "AB12-3").
create or replace function public.normalize_serial(serial text)
returns text
language sql
immutable
parallel safe
set search_path = ''
as $$
  select upper(regexp_replace(coalesce(serial, ''), '\s+', '', 'g'));
$$;
