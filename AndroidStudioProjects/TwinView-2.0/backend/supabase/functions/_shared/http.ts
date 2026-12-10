// HTTP helpers shared by every TwinView Edge Function.

export const corsHeaders: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

/** An error that maps directly onto an HTTP response with a stable machine-readable code. */
export class HttpError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly details?: unknown,
  ) {
    super(message);
    this.name = "HttpError";
  }
}

/** Consistent API envelope: success → { data }, failure → { error: { code, message, details? } }. */
export function json(data: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify({ data }), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json", ...extraHeaders },
  });
}

export function errorResponse(err: unknown, requestId: string): Response {
  const e = err instanceof HttpError
    ? err
    : new HttpError(500, "internal_error", "An unexpected error occurred.");
  if (!(err instanceof HttpError)) {
    log("error", "unhandled_error", { requestId, error: String(err instanceof Error ? err.stack ?? err.message : err) });
  }
  const body: Record<string, unknown> = { code: e.code, message: e.message, request_id: requestId };
  if (e.details !== undefined) body.details = e.details;
  return new Response(JSON.stringify({ error: body }), {
    status: e.status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}

export async function readJson<T = Record<string, unknown>>(req: Request, maxBytes = 64 * 1024): Promise<T> {
  const ct = req.headers.get("content-type") ?? "";
  if (!ct.toLowerCase().includes("application/json")) {
    throw new HttpError(415, "unsupported_media_type", "Content-Type must be application/json.");
  }
  const text = await req.text();
  if (new TextEncoder().encode(text).length > maxBytes) {
    throw new HttpError(413, "payload_too_large", `Request body exceeds ${maxBytes} bytes.`);
  }
  try {
    const parsed = JSON.parse(text);
    if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
      throw new Error("not an object");
    }
    return parsed as T;
  } catch {
    throw new HttpError(400, "invalid_json", "Request body must be a JSON object.");
  }
}

export type Handler = (req: Request, ctx: { requestId: string }) => Promise<Response>;

/** Wraps a handler with CORS pre-flight, method checks, request ids, timing and error mapping. */
export function withHandler(methods: string[], handler: Handler): (req: Request) => Promise<Response> {
  return async (req: Request) => {
    if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
    const requestId = crypto.randomUUID();
    const started = Date.now();
    try {
      if (!methods.includes(req.method)) {
        throw new HttpError(405, "method_not_allowed", `Use ${methods.join(" or ")}.`);
      }
      const res = await handler(req, { requestId });
      log("info", "request", { requestId, path: new URL(req.url).pathname, status: res.status, ms: Date.now() - started });
      return res;
    } catch (err) {
      const res = errorResponse(err, requestId);
      log("warn", "request_failed", {
        requestId,
        path: new URL(req.url).pathname,
        status: res.status,
        code: err instanceof HttpError ? err.code : "internal_error",
        ms: Date.now() - started,
      });
      return res;
    }
  };
}

/** Structured JSON logs. Never pass secrets, tokens or prompt contents in `fields`. */
export function log(level: "debug" | "info" | "warn" | "error", event: string, fields: Record<string, unknown> = {}) {
  const line = JSON.stringify({ level, event, ts: new Date().toISOString(), ...fields });
  if (level === "error") console.error(line);
  else if (level === "warn") console.warn(line);
  else console.log(line);
}
