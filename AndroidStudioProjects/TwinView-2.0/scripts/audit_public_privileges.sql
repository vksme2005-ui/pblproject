-- Read-only audit: every privilege held by PUBLIC (and anon) on objects in schema `public`.
-- Safe to run in the Supabase SQL Editor; it changes nothing.
with objs as (
  select 'schema' as kind, n.nspname as name, n.nspacl as acl, n.nspowner as owner
  from pg_namespace n where n.nspname = 'public'
  union all
  select case c.relkind when 'r' then 'table' when 'p' then 'table' when 'v' then 'view'
                        when 'm' then 'materialized view' when 'S' then 'sequence' when 'f' then 'foreign table' end,
         c.relname, c.relacl, c.relowner
  from pg_class c join pg_namespace n on n.oid = c.relnamespace
  where n.nspname = 'public' and c.relkind in ('r','p','v','m','S','f')
  union all
  select 'function', p.oid::regprocedure::text, coalesce(p.proacl, acldefault('f', p.proowner)), p.proowner
  from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public'
  union all
  select 'type', t.typname, coalesce(t.typacl, acldefault('T', t.typowner)), t.typowner
  from pg_type t join pg_namespace n on n.oid = t.typnamespace
  where n.nspname = 'public' and t.typtype in ('e','d','c') and t.typrelid = 0
)
select o.kind, o.name,
       case when a.grantee = 0 then 'PUBLIC' else pg_get_userbyid(a.grantee) end as grantee,
       a.privilege_type
from objs o, lateral aclexplode(coalesce(o.acl,
  case o.kind when 'schema' then acldefault('n', o.owner) when 'sequence' then acldefault('s', o.owner) else acldefault('r', o.owner) end)) a
where a.grantee = 0 or pg_get_userbyid(a.grantee) = 'anon'
order by 1, 2, 3, 4;
