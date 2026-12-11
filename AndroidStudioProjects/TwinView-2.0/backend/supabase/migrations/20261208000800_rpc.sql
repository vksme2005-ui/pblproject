-- Read-only RPCs used by the dashboard and reports screens.
-- SECURITY INVOKER: they run under the caller's RLS and only ever see the caller's rows.

create or replace function public.dashboard_summary()
returns jsonb
language sql
stable
security invoker
set search_path = ''
as $$
  select jsonb_build_object(
    'total_assets',        (select count(*) from public.assets),
    'active_assets',       (select count(*) from public.assets where status = 'active'),
    'attention_assets',    (select count(*) from public.assets where status in ('faulty', 'under_maintenance')),
    'inactive_assets',     (select count(*) from public.assets where status in ('inactive', 'decommissioned')),
    'inspections_30d',     (select count(*) from public.inspections where inspected_at >= now() - interval '30 days'),
    'maintenance_overdue', (select count(*) from public.maintenance_records
                             where next_due_on < current_date and status <> 'cancelled'
                               and not exists (
                                 select 1 from public.maintenance_records later
                                 where later.asset_id = maintenance_records.asset_id
                                   and later.performed_on >= maintenance_records.next_due_on
                               )),
    'maintenance_due_14d', (select count(*) from public.maintenance_records
                             where next_due_on between current_date and current_date + 14
                               and status <> 'cancelled'),
    'ai_requests_30d',     (select count(*) from public.ai_usage where created_at >= now() - interval '30 days'),
    'status_breakdown',    coalesce((select jsonb_object_agg(status, n)
                                     from (select status, count(*) n from public.assets group by status) s), '{}'::jsonb),
    'recent_activity',     coalesce((
      select jsonb_agg(x order by x.at desc) from (
        (select 'inspection' as kind, i.id, a.name as asset_name, i.condition::text as detail, i.inspected_at as at
           from public.inspections i join public.assets a on a.id = i.asset_id
           order by i.inspected_at desc limit 5)
        union all
        (select 'maintenance', m.id, a.name, m.title, coalesce(m.performed_on::timestamptz, m.created_at)
           from public.maintenance_records m join public.assets a on a.id = m.asset_id
           order by coalesce(m.performed_on::timestamptz, m.created_at) desc limit 5)
      ) x
    ), '[]'::jsonb)
  );
$$;

revoke execute on function public.dashboard_summary() from public, anon;
grant execute on function public.dashboard_summary() to authenticated;

-- Count of AI requests the caller made today (UTC); used for client-side display.
create or replace function public.ai_requests_today()
returns int
language sql
stable
security invoker
set search_path = ''
as $$
  select count(*)::int from public.ai_usage
  where created_at >= date_trunc('day', now() at time zone 'utc') at time zone 'utc';
$$;

revoke execute on function public.ai_requests_today() from public, anon;
grant execute on function public.ai_requests_today() to authenticated;
