# Database schema

Migrations: `backend/supabase/migrations/` (apply in filename order). Verified by
`tests/backend/sql/run.sh` (25+ RLS/constraint assertions on PostgreSQL 16).

| Table | Purpose | Key constraints |
|---|---|---|
| `profiles` | 1:1 with `auth.users` | created by trigger; owner read/update |
| `asset_categories` | lookup (seeded) | read-only for signed-in users |
| `assets` | asset register | `unique(owner_id, serial_key)` (case/space-insensitive serial), install date not future, `specifications` JSON object |
| `asset_images` | image metadata | path must be `{owner}/{asset}/…` |
| `inspections` | inspection history | condition enum, checklist JSON array, AI summary fields |
| `inspection_media` | inspection photos | path `{owner}/{inspection}/…` |
| `maintenance_records` | maintenance log | completed ⇒ `performed_on`; `next_due_on ≥ performed_on`; cost/downtime ≥ 0; optional `inspection_id` |
| `ai_conversations` | chat threads | optional asset link (must be owned) |
| `ai_messages` | chat messages | **server-write only** |
| `ai_usage` | per-attempt token/latency log | **server-write only**; generated `total_tokens` |
| `reports` | generated report metadata | ready ⇒ file path; path under owner folder |

Enums: `asset_status`, `asset_criticality`, `inspection_condition`, `inspection_status`,
`maintenance_type`, `maintenance_status`, `ai_provider`, `ai_message_role`, `report_type`, `report_status`.

`20261208000900_backfill_profiles.sql` creates missing `profiles` rows for accounts that existed before the schema (idempotent).

RPCs (security invoker): `dashboard_summary()` → JSON counts, status breakdown, overdue/due maintenance,
recent activity; `ai_requests_today()`.

Deleting an asset cascades its images rows, inspections and maintenance; conversations keep
existing with `asset_id = null`. The app also deletes the asset's image files from Storage.
