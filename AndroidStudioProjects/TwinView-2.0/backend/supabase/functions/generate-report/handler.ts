// POST /functions/v1/generate-report
// Body: { report_type: asset_register|maintenance_history|inspection_summary|ai_usage,
//         title?: string, from?: YYYY-MM-DD, to?: YYYY-MM-DD, asset_id?: uuid }
// Creates a reports row, builds a CSV from the caller's data (RLS-scoped), uploads it to
// reports/{uid}/{report_id}.csv and marks the row ready. Returns the reports row.

import { HttpError, json, log, readJson } from "../_shared/http.ts";
import { authenticate, type SupabaseRest } from "../_shared/supabase.ts";
import type { SupabaseConfig } from "../_shared/env.ts";
import { optionalDate, optionalEnum, optionalUuid } from "../_shared/validation.ts";
import { toCsv } from "../_shared/csv.ts";

export const REPORT_TYPES = ["asset_register", "maintenance_history", "inspection_summary", "ai_usage"] as const;
export type ReportType = typeof REPORT_TYPES[number];

const MAX_ROWS = 5000;

const DEFAULT_TITLES: Record<ReportType, string> = {
  asset_register: "Asset register",
  maintenance_history: "Maintenance history",
  inspection_summary: "Inspection summary",
  ai_usage: "AI usage",
};

export interface ReportParams {
  from?: string;
  to?: string;
  asset_id?: string;
}

interface Built {
  csv: string;
  rowCount: number;
  summary: Record<string, unknown>;
}

function countBy<T>(rows: T[], key: (r: T) => string): Record<string, number> {
  const out: Record<string, number> = {};
  for (const r of rows) out[key(r)] = (out[key(r)] ?? 0) + 1;
  return out;
}

function rangeFilter(column: string, p: ReportParams, isTimestamp: boolean): Record<string, string> {
  const parts: string[] = [];
  if (p.from) parts.push(`${column}.gte.${p.from}`);
  if (p.to) parts.push(`${column}.${isTimestamp ? "lt" : "lte"}.${isTimestamp ? nextDay(p.to) : p.to}`);
  return parts.length ? { and: `(${parts.join(",")})` } : {};
}

function nextDay(d: string): string {
  const t = new Date(d + "T00:00:00Z");
  t.setUTCDate(t.getUTCDate() + 1);
  return t.toISOString().slice(0, 10);
}

export async function buildReport(db: SupabaseRest, type: ReportType, p: ReportParams): Promise<Built> {
  const assetFilter: Record<string, string> = p.asset_id ? { asset_id: `eq.${p.asset_id}` } : {};
  switch (type) {
    case "asset_register": {
      const rows = await db.select<Record<string, unknown>>("assets", {
        select: "name,category,manufacturer,model_number,serial_number,location,installation_date,status,criticality,updated_at",
        order: "name.asc",
        limit: String(MAX_ROWS),
        ...(p.asset_id ? { id: `eq.${p.asset_id}` } : {}),
      });
      const headers = ["name", "category", "manufacturer", "model_number", "serial_number", "location", "installation_date", "status", "criticality", "updated_at"];
      return {
        csv: toCsv(headers, rows.map((r) => headers.map((h) => r[h]))),
        rowCount: rows.length,
        summary: { total: rows.length, by_status: countBy(rows, (r) => String(r.status)) },
      };
    }
    case "maintenance_history": {
      const rows = await db.select<Record<string, unknown>>("maintenance_records", {
        select: "performed_on,title,maintenance_type,status,technician,cost,downtime_minutes,next_due_on,description,assets(name,serial_number)",
        order: "performed_on.desc.nullslast",
        limit: String(MAX_ROWS),
        ...assetFilter,
        ...rangeFilter("performed_on", p, false),
      });
      const asset = (r: Record<string, unknown>) => (r.assets ?? {}) as Record<string, unknown>;
      const totalCost = rows.reduce((s, r) => s + (Number(r.cost) || 0), 0);
      const totalDowntime = rows.reduce((s, r) => s + (Number(r.downtime_minutes) || 0), 0);
      return {
        csv: toCsv(
          ["performed_on", "asset", "serial_number", "title", "type", "status", "technician", "cost", "downtime_minutes", "next_due_on", "description"],
          rows.map((r) => [r.performed_on, asset(r).name, asset(r).serial_number, r.title, r.maintenance_type, r.status, r.technician, r.cost, r.downtime_minutes, r.next_due_on, r.description]),
        ),
        rowCount: rows.length,
        summary: {
          total: rows.length,
          total_cost: Math.round(totalCost * 100) / 100,
          total_downtime_minutes: totalDowntime,
          by_type: countBy(rows, (r) => String(r.maintenance_type)),
        },
      };
    }
    case "inspection_summary": {
      const rows = await db.select<Record<string, unknown>>("inspections", {
        select: "inspected_at,condition,status,inspector_name,notes,ai_summary,assets(name,serial_number)",
        order: "inspected_at.desc",
        limit: String(MAX_ROWS),
        ...assetFilter,
        ...rangeFilter("inspected_at", p, true),
      });
      const asset = (r: Record<string, unknown>) => (r.assets ?? {}) as Record<string, unknown>;
      return {
        csv: toCsv(
          ["inspected_at", "asset", "serial_number", "condition", "status", "inspector", "notes", "ai_summary"],
          rows.map((r) => [r.inspected_at, asset(r).name, asset(r).serial_number, r.condition, r.status, r.inspector_name, r.notes, r.ai_summary]),
        ),
        rowCount: rows.length,
        summary: { total: rows.length, by_condition: countBy(rows, (r) => String(r.condition)) },
      };
    }
    case "ai_usage": {
      const rows = await db.select<Record<string, unknown>>("ai_usage", {
        select: "created_at,feature,provider,model,prompt_tokens,completion_tokens,total_tokens,latency_ms,success,error_code",
        order: "created_at.desc",
        limit: String(MAX_ROWS),
        ...rangeFilter("created_at", p, true),
      });
      const headers = ["created_at", "feature", "provider", "model", "prompt_tokens", "completion_tokens", "total_tokens", "latency_ms", "success", "error_code"];
      return {
        csv: toCsv(headers, rows.map((r) => headers.map((h) => r[h]))),
        rowCount: rows.length,
        summary: {
          requests: rows.length,
          failed: rows.filter((r) => r.success === false).length,
          total_tokens: rows.reduce((s, r) => s + (Number(r.total_tokens) || 0), 0),
          by_provider: countBy(rows, (r) => String(r.provider)),
        },
      };
    }
  }
}

export function createReportHandler(deps: { supabase: SupabaseConfig; fetch: typeof fetch }) {
  return async (req: Request): Promise<Response> => {
    const { user, userDb } = await authenticate(req, deps.supabase, deps.fetch);
    const body = await readJson(req);
    const type = optionalEnum(body, "report_type", REPORT_TYPES);
    if (!type) throw new HttpError(422, "validation_failed", "report_type is required.", { field: "report_type" });
    const params: ReportParams = {
      from: optionalDate(body, "from"),
      to: optionalDate(body, "to"),
      asset_id: optionalUuid(body, "asset_id"),
    };
    if (params.from && params.to && params.from > params.to) {
      throw new HttpError(422, "validation_failed", "from must be on or before to.", { field: "from" });
    }
    const rawTitle = typeof body.title === "string" ? body.title.trim().slice(0, 160) : "";
    const title = rawTitle || DEFAULT_TITLES[type];

    const [report] = await userDb.insert<Record<string, unknown>>("reports", {
      report_type: type,
      title,
      parameters: params,
      status: "pending",
    });
    const reportId = String(report.id);
    try {
      const built = await buildReport(userDb, type, params);
      const path = `${user.id}/${reportId}.csv`;
      await userDb.upload("reports", path, built.csv, "text/csv");
      const [ready] = await userDb.update<Record<string, unknown>>("reports", { id: `eq.${reportId}` }, {
        status: "ready",
        storage_path: path,
        row_count: built.rowCount,
        summary: built.summary,
      });
      return json(ready, 201);
    } catch (e) {
      log("warn", "report_failed", { reportId, error: String(e) });
      await userDb.update("reports", { id: `eq.${reportId}` }, {
        status: "failed",
        error_message: "Report generation failed.",
      }).catch(() => {});
      throw e instanceof HttpError ? e : new HttpError(500, "report_failed", "Report generation failed.");
    }
  };
}
