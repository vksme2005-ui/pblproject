// Every TwinView Edge Function must authenticate the caller itself (independently of the
// platform's verify_jwt gateway check) BEFORE reading the body, querying the database or
// calling an AI provider.
import { deepStrictEqual, strictEqual } from "node:assert/strict";
import { withHandler } from "../../../backend/supabase/functions/_shared/http.ts";
import { createChatHandler } from "../../../backend/supabase/functions/ai-chat/handler.ts";
import { createProvidersHandler } from "../../../backend/supabase/functions/ai-providers/handler.ts";
import { createInspectionSummaryHandler } from "../../../backend/supabase/functions/inspection-summary/handler.ts";
import { createReportHandler } from "../../../backend/supabase/functions/generate-report/handler.ts";
import type { AiDeps } from "../../../backend/supabase/functions/_shared/ai/deps.ts";
import type { AiProvider } from "../../../backend/supabase/functions/_shared/ai/types.ts";
import { ANON, FakeBackend, SERVICE, supabaseCfg } from "./fake_backend.ts";

function setup() {
  const fb = new FakeBackend();
  let aiCalls = 0;
  const provider: AiProvider = {
    id: "groq", model: "m",
    complete: () => { aiCalls++; return Promise.reject(new Error("must not be called")); },
  };
  const deps: AiDeps = {
    supabase: supabaseCfg(), providers: new Map([["groq", provider]]), providerOrder: undefined,
    timeoutMs: 1000, dailyLimit: 100, maxOutputTokens: 100, fetch: fb.fetch,
  };
  const fns: Record<string, { method: string; h: (r: Request) => Promise<Response> }> = {
    "ai-chat": { method: "POST", h: withHandler(["POST"], createChatHandler(deps)) },
    "ai-providers": { method: "GET", h: withHandler(["GET"], createProvidersHandler(deps)) },
    "inspection-summary": { method: "POST", h: withHandler(["POST"], createInspectionSummaryHandler(deps)) },
    "generate-report": { method: "POST", h: withHandler(["POST"], createReportHandler({ supabase: supabaseCfg(), fetch: fb.fetch })) },
  };
  return { fb, fns, aiCalls: () => aiCalls };
}

const BAD_AUTH: Array<[string, Record<string, string>]> = [
  ["no Authorization header", {}],
  ["malformed header", { authorization: "Token abc" }],
  ["anon key as bearer", { authorization: `Bearer ${ANON}` }],
  ["publishable key as bearer", { authorization: "Bearer sb_publishable_example" }],
  ["service-role key as bearer", { authorization: `Bearer ${SERVICE}` }],
  ["forged / expired JWT", { authorization: "Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.forged" }],
];

for (const [label, headers] of BAD_AUTH) {
  Deno.test(`all four functions reject: ${label}`, async () => {
    const { fb, fns, aiCalls } = setup();
    for (const [name, { method, h }] of Object.entries(fns)) {
      const res = await h(new Request(`https://fn.test/${name}`, {
        method,
        headers: { "content-type": "application/json", ...headers },
        body: method === "POST"
          ? JSON.stringify({ message: "hi", inspection_id: "bbbbbbbb-0000-0000-0000-000000000001", report_type: "asset_register" })
          : undefined,
      }));
      strictEqual(res.status, 401, `${name} returned ${res.status} for ${label}`);
      strictEqual((await res.json()).error.code, "unauthorized");
    }
    // Only the token check against Supabase Auth may have happened: no table, storage or AI access.
    const touched = fb.calls.map((c) => c.url.pathname).filter((p) => p !== "/auth/v1/user");
    deepStrictEqual(touched, []);
    strictEqual(aiCalls(), 0);
  });
}
