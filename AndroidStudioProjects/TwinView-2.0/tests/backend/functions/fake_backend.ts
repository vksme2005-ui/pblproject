// In-memory fake of Supabase REST/Auth/Storage + AI provider endpoints, for handler tests.

export interface Call {
  method: string;
  url: URL;
  headers: Headers;
  body: unknown;
}

type Route = (call: Call) => Response | Promise<Response> | undefined;

export const SUPABASE_URL = "https://proj.supabase.test";
export const ANON = "anon-key";
export const SERVICE = "service-key";
export const USER_JWT = "user-jwt";
export const USER_ID = "11111111-1111-1111-1111-111111111111";

export function jsonRes(body: unknown, status = 200, headers: Record<string, string> = {}) {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json", ...headers },
  });
}

export class FakeBackend {
  calls: Call[] = [];
  routes: Route[] = [];
  usageCountToday = 0;

  constructor() {
    // auth
    this.on((c) => {
      if (c.url.pathname === "/auth/v1/user") {
        return c.headers.get("authorization") === `Bearer ${USER_JWT}`
          ? jsonRes({ id: USER_ID, email: "alice@example.com" })
          : jsonRes({ msg: "bad jwt" }, 401);
      }
    });
    // ai_usage count (HEAD)
    this.on((c) => {
      if (c.method === "HEAD" && c.url.pathname === "/rest/v1/ai_usage") {
        return new Response(null, { status: 200, headers: { "content-range": `0-0/${this.usageCountToday}` } });
      }
    });
  }

  on(route: Route) {
    this.routes.unshift(route);
    return this;
  }

  fetch: typeof fetch = async (input, init) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
    const headers = new Headers(init?.headers);
    let body: unknown = undefined;
    if (typeof init?.body === "string") {
      try {
        body = JSON.parse(init.body);
      } catch {
        body = init.body;
      }
    }
    const call = { method: init?.method ?? "GET", url, headers, body };
    this.calls.push(call);
    // Real PostgREST rule (verified live): a bulk insert whose objects have different key sets is
    // rejected with 400 PGRST102 before anything else is checked.
    if (call.method === "POST" && url.pathname.startsWith("/rest/v1/") && Array.isArray(body) && body.length > 1) {
      const keys = (o: unknown) => Object.keys(o as Record<string, unknown>).sort().join(",");
      if (body.some((o) => keys(o) !== keys(body[0]))) {
        return jsonRes({ code: "PGRST102", details: null, hint: null, message: "All object keys must match" }, 400);
      }
    }
    for (const r of this.routes) {
      const res = await r(call);
      if (res) return res;
    }
    return jsonRes({ message: `no fake route for ${call.method} ${url.pathname}` }, 404);
  };

  find(method: string, path: string) {
    return this.calls.filter((c) => c.method === method && c.url.pathname === path);
  }
}

export function supabaseCfg() {
  return { url: SUPABASE_URL, anonKey: ANON, serviceRoleKey: SERVICE };
}

export function authedRequest(path: string, body: unknown, token = USER_JWT) {
  return new Request(`https://fn.test/${path}`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
    body: JSON.stringify(body),
  });
}
