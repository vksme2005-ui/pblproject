// Minimal, dependency-free client for the Supabase REST APIs used by the functions.
// - A client built with the caller's JWT runs every query under that user's RLS.
// - A client built with the service-role key bypasses RLS; it is used ONLY for rows the
//   schema reserves for server writes (ai_messages, ai_usage) and always sets owner_id
//   from the verified JWT, never from the request body.

import { HttpError, log } from "./http.ts";
import { isOpaqueApiKey, type SupabaseConfig } from "./env.ts";

export type Fetch = typeof fetch;

export interface AuthUser {
  id: string;
  email?: string;
}

export class SupabaseRest {
  constructor(
    private readonly cfg: SupabaseConfig,
    private readonly bearer: string,
    private readonly fetchImpl: Fetch = fetch,
  ) {}

  static forUser(cfg: SupabaseConfig, jwt: string, f?: Fetch) {
    return new SupabaseRest(cfg, jwt, f);
  }

  static forService(cfg: SupabaseConfig, f?: Fetch) {
    return new SupabaseRest(cfg, cfg.serviceRoleKey, f);
  }

  private headers(extra: Record<string, string> = {}): Record<string, string> {
    const isService = this.bearer === this.cfg.serviceRoleKey;
    const apikey = isService ? this.cfg.serviceRoleKey : this.cfg.anonKey;
    // An sb_secret_ key is not a JWT: Supabase accepts it in the apikey header only.
    if (isService && isOpaqueApiKey(apikey)) return { apikey, ...extra };
    return { apikey, Authorization: `Bearer ${this.bearer}`, ...extra };
  }

  private async send<T>(path: string, init: RequestInit): Promise<{ body: T; res: Response }> {
    const res = await this.fetchImpl(`${this.cfg.url}${path}`, init);
    const text = await res.text();
    let body: unknown = null;
    if (text) {
      try {
        body = JSON.parse(text);
      } catch {
        body = text;
      }
    }
    if (!res.ok) {
      // Diagnostics for the function logs: table path, status and PostgREST code only
      // (no query string, headers, keys or row data).
      const code = typeof body === "object" && body && "code" in body ? String((body as { code: unknown }).code) : null;
      log("warn", "upstream_request_failed", { method: init.method ?? "GET", path: path.split("?")[0], status: res.status, code });
      const msg = typeof body === "object" && body && "message" in body ? String((body as { message: unknown }).message) : res.statusText;
      if (res.status === 401 || res.status === 403) throw new HttpError(403, "forbidden", "Not allowed.");
      if (res.status === 409) throw new HttpError(409, "conflict", msg);
      throw new HttpError(502, "upstream_database_error", "Database request failed.", { status: res.status });
    }
    return { body: body as T, res };
  }

  async select<T>(table: string, query: Record<string, string>): Promise<T[]> {
    const qs = new URLSearchParams(query).toString();
    const { body } = await this.send<T[]>(`/rest/v1/${table}?${qs}`, { method: "GET", headers: this.headers() });
    return body ?? [];
  }

  async insert<T>(table: string, rows: unknown): Promise<T[]> {
    const { body } = await this.send<T[]>(`/rest/v1/${table}`, {
      method: "POST",
      headers: this.headers({ "Content-Type": "application/json", Prefer: "return=representation" }),
      body: JSON.stringify(rows),
    });
    return body ?? [];
  }

  async upsert<T>(table: string, rows: unknown, conflict: string): Promise<T[]> {
    const qs = new URLSearchParams({ on_conflict: conflict }).toString();
    const { body } = await this.send<T[]>(`/rest/v1/${table}?${qs}`, {
      method: "POST",
      headers: this.headers({
        "Content-Type": "application/json",
        Prefer: "resolution=merge-duplicates,return=representation",
      }),
      body: JSON.stringify(rows),
    });
    return body ?? [];
  }

  async update<T>(table: string, filter: Record<string, string>, patch: unknown): Promise<T[]> {
    const qs = new URLSearchParams(filter).toString();
    const { body } = await this.send<T[]>(`/rest/v1/${table}?${qs}`, {
      method: "PATCH",
      headers: this.headers({ "Content-Type": "application/json", Prefer: "return=representation" }),
      body: JSON.stringify(patch),
    });
    return body ?? [];
  }

  async rpc<T>(functionName: string, args: unknown): Promise<T> {
    if (!/^[a-z][a-z0-9_]{0,62}$/.test(functionName)) throw new Error("Invalid RPC name.");
    const { body } = await this.send<T>(`/rest/v1/rpc/${functionName}`, {
      method: "POST",
      headers: this.headers({ "Content-Type": "application/json" }),
      body: JSON.stringify(args),
    });
    return body;
  }

  async download(bucket: string, path: string, maxBytes: number): Promise<{ bytes: Uint8Array; contentType: string }> {
    const encodedPath = path.split("/").map(encodeURIComponent).join("/");
    const res = await this.fetchImpl(`${this.cfg.url}/storage/v1/object/${bucket}/${encodedPath}`, {
      method: "GET",
      headers: this.headers(),
    });
    if (!res.ok) {
      if (res.status === 401 || res.status === 403 || res.status === 404) {
        throw new HttpError(502, "recognition_image_unavailable", "A saved recognition photo could not be read.");
      }
      throw new HttpError(502, "storage_unavailable", "Recognition photo storage is temporarily unavailable.");
    }
    const declared = Number(res.headers.get("content-length") ?? 0);
    if (declared > maxBytes) throw new HttpError(413, "recognition_image_too_large", "A recognition photo exceeds the processing limit.");
    const bytes = new Uint8Array(await res.arrayBuffer());
    if (!bytes.byteLength || bytes.byteLength > maxBytes) {
      throw new HttpError(bytes.byteLength ? 413 : 422, bytes.byteLength ? "recognition_image_too_large" : "recognition_image_empty",
        bytes.byteLength ? "A recognition photo exceeds the processing limit." : "A saved recognition photo is empty.");
    }
    const contentType = (res.headers.get("content-type") ?? "image/jpeg").split(";")[0].trim().toLowerCase();
    if (!["image/jpeg", "image/png", "image/webp"].includes(contentType)) {
      throw new HttpError(415, "unsupported_image", "A saved recognition photo has an unsupported format.");
    }
    return { bytes, contentType };
  }

  async count(table: string, filter: Record<string, string>): Promise<number> {
    const qs = new URLSearchParams({ select: "id", ...filter }).toString();
    const { res } = await this.send<unknown>(`/rest/v1/${table}?${qs}`, {
      method: "HEAD",
      headers: this.headers({ Prefer: "count=exact", Range: "0-0" }),
    });
    const range = res.headers.get("content-range") ?? "*/0";
    const total = Number.parseInt(range.split("/")[1] ?? "0", 10);
    return Number.isFinite(total) ? total : 0;
  }

  async upload(bucket: string, path: string, content: BodyInit, contentType: string): Promise<void> {
    const encodedPath = path.split("/").map(encodeURIComponent).join("/");
    await this.send(`/storage/v1/object/${bucket}/${encodedPath}`, {
      method: "POST",
      headers: this.headers({ "Content-Type": contentType, "x-upsert": "true" }),
      body: content,
    });
  }
}

/** Verifies a user JWT with Supabase Auth and returns the user. */
export async function getUser(cfg: SupabaseConfig, jwt: string, f: Fetch = fetch): Promise<AuthUser> {
  const res = await f(`${cfg.url}/auth/v1/user`, {
    headers: { apikey: cfg.anonKey, Authorization: `Bearer ${jwt}` },
  });
  if (!res.ok) throw new HttpError(401, "unauthorized", "Invalid or expired session.");
  const u = await res.json();
  if (!u || typeof u.id !== "string") throw new HttpError(401, "unauthorized", "Invalid or expired session.");
  return { id: u.id, email: u.email };
}

export function bearerToken(req: Request): string {
  const h = req.headers.get("authorization") ?? "";
  const m = /^Bearer\s+(.+)$/i.exec(h);
  if (!m) throw new HttpError(401, "unauthorized", "Missing bearer token.");
  return m[1].trim();
}

/** Authenticates the request and returns the user plus RLS-scoped and service clients. */
export async function authenticate(req: Request, cfg: SupabaseConfig, f: Fetch = fetch) {
  const jwt = bearerToken(req);
  if (jwt === cfg.anonKey) throw new HttpError(401, "unauthorized", "Sign in required.");
  const user = await getUser(cfg, jwt, f);
  return {
    user,
    userDb: SupabaseRest.forUser(cfg, jwt, f),
    serviceDb: SupabaseRest.forService(cfg, f),
  };
}
