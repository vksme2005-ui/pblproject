import { HttpError } from "./http.ts";

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isUuid(v: unknown): v is string {
  return typeof v === "string" && UUID_RE.test(v);
}

export function optionalUuid(body: Record<string, unknown>, field: string): string | undefined {
  const v = body[field];
  if (v === undefined || v === null || v === "") return undefined;
  if (!isUuid(v)) throw new HttpError(422, "validation_failed", `${field} must be a UUID.`, { field });
  return v.toLowerCase();
}

export function requireUuid(body: Record<string, unknown>, field: string): string {
  const v = optionalUuid(body, field);
  if (!v) throw new HttpError(422, "validation_failed", `${field} is required.`, { field });
  return v;
}

export function requireString(body: Record<string, unknown>, field: string, min: number, max: number): string {
  const v = body[field];
  if (typeof v !== "string") throw new HttpError(422, "validation_failed", `${field} must be a string.`, { field });
  const t = v.trim();
  if (t.length < min || t.length > max) {
    throw new HttpError(422, "validation_failed", `${field} must be ${min}-${max} characters.`, { field });
  }
  return t;
}

export function optionalEnum<T extends string>(
  body: Record<string, unknown>,
  field: string,
  allowed: readonly T[],
): T | undefined {
  const v = body[field];
  if (v === undefined || v === null || v === "") return undefined;
  if (typeof v !== "string" || !(allowed as readonly string[]).includes(v)) {
    throw new HttpError(422, "validation_failed", `${field} must be one of: ${allowed.join(", ")}.`, { field });
  }
  return v as T;
}

const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;

export function optionalDate(body: Record<string, unknown>, field: string): string | undefined {
  const v = body[field];
  if (v === undefined || v === null || v === "") return undefined;
  if (typeof v !== "string" || !DATE_RE.test(v) || Number.isNaN(Date.parse(v + "T00:00:00Z"))) {
    throw new HttpError(422, "validation_failed", `${field} must be a date (YYYY-MM-DD).`, { field });
  }
  return v;
}
