import { deepStrictEqual, ok, strictEqual } from "node:assert/strict";
import { createChatHandler } from "../../../backend/supabase/functions/ai-chat/handler.ts";
import { createReportHandler } from "../../../backend/supabase/functions/generate-report/handler.ts";
import { createProvidersHandler } from "../../../backend/supabase/functions/ai-providers/handler.ts";
import { createAssetIntelligenceSummaryHandler } from "../../../backend/supabase/functions/asset-intelligence-summary/handler.ts";
import { withHandler } from "../../../backend/supabase/functions/_shared/http.ts";
import type { AiDeps } from "../../../backend/supabase/functions/_shared/ai/deps.ts";
import type { AiProvider, ProviderId } from "../../../backend/supabase/functions/_shared/ai/types.ts";
import { ProviderError } from "../../../backend/supabase/functions/_shared/ai/types.ts";
import { authedRequest, FakeBackend, jsonRes, SERVICE, supabaseCfg, USER_ID, USER_JWT } from "./fake_backend.ts";

const ASSET = "aaaaaaaa-0000-0000-0000-000000000001";
const CONV = "cccccccc-0000-0000-0000-000000000001";

function provider(id: ProviderId, fail = false): AiProvider {
  return {
    id,
    model: id + "-m",
    complete: () =>
      fail
        ? Promise.reject(new ProviderError(id, "provider_unavailable", "down", 503))
        : Promise.resolve({ provider: id, model: id + "-m", content: "Check the coolant seal.", promptTokens: 50, completionTokens: 8, latencyMs: 5 }),
  };
}

function deps(fb: FakeBackend, providers: AiProvider[], dailyLimit = 100): AiDeps {
  return {
    supabase: supabaseCfg(),
    providers: new Map(providers.map((p) => [p.id, p])),
    providerOrder: undefined,
    timeoutMs: 1000,
    dailyLimit,
    maxOutputTokens: 256,
    fetch: fb.fetch,
  };
}

function chatBackend() {
  const fb = new FakeBackend();
  let n = 0;
  fb.on((c) => {
    const p = c.url.pathname;
    if (p === "/rest/v1/ai_conversations" && c.method === "POST") return jsonRes([{ id: CONV, asset_id: ASSET, title: "t" }], 201);
    if (p === "/rest/v1/ai_conversations" && c.method === "PATCH") return jsonRes([{ id: CONV }]);
    if (p === "/rest/v1/ai_conversations" && c.method === "GET") {
      return jsonRes(c.url.searchParams.get("id") === `eq.${CONV}` ? [{ id: CONV, asset_id: ASSET, title: "t" }] : []);
    }
    if (p === "/rest/v1/assets") {
      return jsonRes(c.url.searchParams.get("id") === `eq.${ASSET}` ? [{ id: ASSET, name: "CNC Mill" }] : []);
    }
    if (p === "/rest/v1/maintenance_records" || p === "/rest/v1/inspections") return jsonRes([]);
    if (p === "/rest/v1/ai_messages" && c.method === "GET") return jsonRes([{ role: "assistant", content: "earlier" }]);
    if (p === "/rest/v1/ai_messages" && c.method === "POST") {
      return jsonRes((c.body as unknown[]).map((r) => ({ id: "m" + ++n, created_at: "2026-12-08T00:00:00Z", ...(r as object) })), 201);
    }
    if (p === "/rest/v1/ai_usage" && c.method === "POST") return jsonRes([], 201);
  });
  return fb;
}

Deno.test("ai-chat: new conversation, asset context, service-role writes with verified owner", async () => {
  const fb = chatBackend();
  const handler = withHandler(["POST"], createChatHandler(deps(fb, [provider("groq")])));
  const res = await handler(authedRequest("ai-chat", { message: "Why is it leaking?", asset_id: ASSET, owner_id: "spoof" }));
  strictEqual(res.status, 200);
  const { data } = await res.json();
  strictEqual(data.conversation_id, CONV);
  strictEqual(data.assistant_message.content, "Check the coolant seal.");
  strictEqual(data.usage.provider, "groq");

  const msgWrite = fb.find("POST", "/rest/v1/ai_messages")[0];
  strictEqual(msgWrite.headers.get("authorization"), `Bearer ${SERVICE}`);
  for (const row of msgWrite.body as { owner_id: string }[]) strictEqual(row.owner_id, USER_ID);

  const convCreate = fb.find("POST", "/rest/v1/ai_conversations")[0];
  strictEqual(convCreate.headers.get("authorization"), `Bearer ${USER_JWT}`, "conversation created under user RLS");
  ok(!("owner_id" in (convCreate.body as object)), "owner comes from DB default auth.uid()");

  const usage = fb.find("POST", "/rest/v1/ai_usage")[0].body as { success: boolean; prompt_tokens: number }[];
  deepStrictEqual(usage.map((u) => [u.success, u.prompt_tokens]), [[true, 50]]);
});

Deno.test("ai-chat: rejects missing/invalid token", async () => {
  const fb = chatBackend();
  const handler = withHandler(["POST"], createChatHandler(deps(fb, [provider("groq")])));
  strictEqual((await handler(authedRequest("ai-chat", { message: "x" }, "wrong"))).status, 401);
  const noAuth = new Request("https://fn.test/ai-chat", { method: "POST", headers: { "content-type": "application/json" }, body: "{}" });
  strictEqual((await handler(noAuth)).status, 401);
});

Deno.test("ai-chat: validation errors are 422 with field", async () => {
  const handler = withHandler(["POST"], createChatHandler(deps(chatBackend(), [provider("groq")])));
  const res = await handler(authedRequest("ai-chat", { message: "", provider: "groq" }));
  strictEqual(res.status, 422);
  strictEqual((await res.json()).error.details.field, "message");
  const res2 = await handler(authedRequest("ai-chat", { message: "hi", provider: "skynet" }));
  strictEqual(res2.status, 422);
});

Deno.test("ai-chat: unknown conversation (RLS hides it) is 404", async () => {
  const handler = withHandler(["POST"], createChatHandler(deps(chatBackend(), [provider("groq")])));
  const res = await handler(authedRequest("ai-chat", { message: "hi", conversation_id: "dddddddd-0000-0000-0000-000000000009" }));
  strictEqual(res.status, 404);
});

Deno.test("ai-chat: daily limit returns 429 before calling any provider", async () => {
  const fb = chatBackend();
  fb.usageCountToday = 5;
  let called = false;
  const p: AiProvider = { ...provider("groq"), complete: () => { called = true; return provider("groq").complete({} as never, new AbortController().signal); } };
  const handler = withHandler(["POST"], createChatHandler(deps(fb, [p], 5)));
  const res = await handler(authedRequest("ai-chat", { message: "hi" }));
  strictEqual(res.status, 429);
  strictEqual((await res.json()).error.code, "ai_daily_limit_reached");
  strictEqual(called, false);
});

Deno.test("ai-chat: fallback provider answers; failed attempt is recorded", async () => {
  const fb = chatBackend();
  const handler = withHandler(["POST"], createChatHandler(deps(fb, [provider("groq", true), provider("gemini")])));
  const res = await handler(authedRequest("ai-chat", { message: "hi" }));
  strictEqual(res.status, 200);
  const { data } = await res.json();
  strictEqual(data.usage.provider, "gemini");
  const usage = fb.find("POST", "/rest/v1/ai_usage")[0].body as { provider: string; success: boolean; error_code: string | null }[];
  deepStrictEqual(usage.map((u) => [u.provider, u.success, u.error_code]), [["groq", false, "provider_unavailable"], ["gemini", true, null]]);
});

Deno.test("ai-chat: all providers down → 502, no messages stored, failures recorded", async () => {
  const fb = chatBackend();
  const handler = withHandler(["POST"], createChatHandler(deps(fb, [provider("groq", true)])));
  const res = await handler(authedRequest("ai-chat", { message: "hi" }));
  strictEqual(res.status, 502);
  strictEqual(fb.find("POST", "/rest/v1/ai_messages").length, 0);
  strictEqual(fb.find("POST", "/rest/v1/ai_usage").length, 1);
});

Deno.test("ai-chat: no provider configured → 503", async () => {
  const handler = withHandler(["POST"], createChatHandler(deps(chatBackend(), [])));
  strictEqual((await handler(authedRequest("ai-chat", { message: "hi" }))).status, 503);
});

Deno.test("ai-providers lists configured providers without keys", async () => {
  const fb = chatBackend();
  const handler = withHandler(["GET"], createProvidersHandler(deps(fb, [provider("anthropic"), provider("groq")])));
  const res = await handler(new Request("https://fn.test/ai-providers", { headers: { authorization: `Bearer ${USER_JWT}` } }));
  const { data } = await res.json();
  strictEqual(data.default_provider, "groq");
  deepStrictEqual(data.providers.map((p: { id: string }) => p.id), ["groq", "anthropic"]);
  ok(!JSON.stringify(data).toLowerCase().includes("key"));
});

Deno.test("asset-intelligence-summary: uses only caller-visible stored data and saves server-owned summary", async () => {
  const fb = new FakeBackend();
  fb.on((c) => {
    const p = c.url.pathname;
    if (p === "/rest/v1/assets" && c.method === "GET") return jsonRes([{ id: ASSET, name: "Press 8", model_number: "M-8" }]);
    if (p === "/rest/v1/inspections") return jsonRes([{ condition: "fair", notes: "Vibration recorded" }]);
    if (p === "/rest/v1/maintenance_records") return jsonRes([{ title: "Bearing inspection", performed_on: "2026-11-01" }]);
    if (p === "/rest/v1/asset_documents") return jsonRes([{ file_name: "manual.pdf" }]);
    if (p === "/rest/v1/recognition_sessions") return jsonRes([{ recognition_result: { fields: { model_number: { value: "M-8", source: "ocr" } } } }]);
    if (p === "/rest/v1/ai_usage" && c.method === "POST") return jsonRes([], 201);
    if (p === "/rest/v1/asset_intelligence_summaries" && c.method === "POST") return jsonRes([c.body], 201);
  });
  let sentContext = "";
  const summaryProvider: AiProvider = {
    id: "groq",
    model: "qwen-test",
    complete: (request) => {
      sentContext = request.messages.map((m) => m.content).join("\n");
      return Promise.resolve({ provider: "groq", model: "qwen-test", content: "Press 8 is recorded as model M-8. Inspection noted vibration; a bearing inspection is recorded.", promptTokens: 70, completionTokens: 20, latencyMs: 4 });
    },
  };
  const handler = withHandler(["POST"], createAssetIntelligenceSummaryHandler(deps(fb, [summaryProvider])));
  const res = await handler(authedRequest("asset-intelligence-summary", { asset_id: ASSET, owner_id: "spoof" }));
  strictEqual(res.status, 200);
  const { data } = await res.json();
  strictEqual(data.summary.includes("M-8"), true);
  for (const fact of ["Press 8", "Vibration recorded", "Bearing inspection", "manual.pdf", "ocr"]) strictEqual(sentContext.includes(fact), true);
  const saved = fb.find("POST", "/rest/v1/asset_intelligence_summaries")[0];
  strictEqual(saved.headers.get("authorization"), `Bearer ${SERVICE}`);
  strictEqual((saved.body as { owner_id: string }).owner_id, USER_ID);
  strictEqual(saved.url.searchParams.get("on_conflict"), "asset_id");
});

Deno.test("asset-intelligence-summary: RLS-hidden asset and invalid authentication are rejected", async () => {
  const fb = new FakeBackend();
  fb.on((c) => c.url.pathname === "/rest/v1/assets" ? jsonRes([]) : undefined);
  const handler = withHandler(["POST"], createAssetIntelligenceSummaryHandler(deps(fb, [provider("groq")])));
  strictEqual((await handler(authedRequest("asset-intelligence-summary", { asset_id: ASSET }))).status, 404);
  strictEqual((await handler(authedRequest("asset-intelligence-summary", { asset_id: ASSET }, "wrong"))).status, 401);
});

Deno.test("generate-report: builds CSV, uploads to owner folder, marks ready", async () => {
  const fb = new FakeBackend();
  const RID = "eeeeeeee-0000-0000-0000-000000000001";
  fb.on((c) => {
    const p = c.url.pathname;
    if (p === "/rest/v1/reports" && c.method === "POST") return jsonRes([{ id: RID, status: "pending" }], 201);
    if (p === "/rest/v1/reports" && c.method === "PATCH") return jsonRes([{ id: RID, ...(c.body as object) }]);
    if (p === "/rest/v1/maintenance_records") {
      return jsonRes([
        { performed_on: "2026-11-01", title: "=cmd()", maintenance_type: "corrective", status: "completed", cost: 120.5, downtime_minutes: 30, assets: { name: "Pump", serial_number: "S1" } },
        { performed_on: "2026-11-10", title: "Oil change", maintenance_type: "preventive", status: "completed", cost: 40, downtime_minutes: 10, assets: { name: "Pump", serial_number: "S1" } },
      ]);
    }
    if (p.startsWith("/storage/v1/object/reports/")) return jsonRes({ Key: "ok" });
  });
  const handler = withHandler(["POST"], createReportHandler({ supabase: supabaseCfg(), fetch: fb.fetch }));
  const res = await handler(authedRequest("generate-report", { report_type: "maintenance_history", from: "2026-11-01", to: "2026-11-30" }));
  strictEqual(res.status, 201);
  const { data } = await res.json();
  strictEqual(data.status, "ready");
  strictEqual(data.storage_path, `${USER_ID}/${RID}.csv`);
  deepStrictEqual(data.summary, { total: 2, total_cost: 160.5, total_downtime_minutes: 40, by_type: { corrective: 1, preventive: 1 } });

  const sel = fb.find("GET", "/rest/v1/maintenance_records")[0];
  strictEqual(sel.url.searchParams.get("and"), "(performed_on.gte.2026-11-01,performed_on.lte.2026-11-30)");
  const up = fb.calls.find((c) => c.url.pathname.startsWith("/storage/v1/object/reports/"))!;
  strictEqual(up.headers.get("authorization"), `Bearer ${USER_JWT}`, "upload runs under user storage policies");
  ok(String(up.body).includes("'=cmd()"), "formula neutralised in CSV");
});

Deno.test("generate-report: failure marks the row failed", async () => {
  const fb = new FakeBackend();
  fb.on((c) => {
    if (c.url.pathname === "/rest/v1/reports" && c.method === "POST") return jsonRes([{ id: "r1" }], 201);
    if (c.url.pathname === "/rest/v1/reports" && c.method === "PATCH") return jsonRes([{ id: "r1" }]);
    if (c.url.pathname === "/rest/v1/assets") return jsonRes({ message: "boom" }, 500);
  });
  const handler = withHandler(["POST"], createReportHandler({ supabase: supabaseCfg(), fetch: fb.fetch }));
  const res = await handler(authedRequest("generate-report", { report_type: "asset_register" }));
  strictEqual(res.status, 502);
  const patch = fb.find("PATCH", "/rest/v1/reports")[0];
  strictEqual((patch.body as { status: string }).status, "failed");
});

Deno.test("generate-report: from after to is rejected", async () => {
  const handler = withHandler(["POST"], createReportHandler({ supabase: supabaseCfg(), fetch: new FakeBackend().fetch }));
  const res = await handler(authedRequest("generate-report", { report_type: "ai_usage", from: "2026-12-02", to: "2026-12-01" }));
  strictEqual(res.status, 422);
});

Deno.test("inspection-summary: summarises own inspection and saves it under user RLS", async () => {
  const { createInspectionSummaryHandler } = await import("../../../backend/supabase/functions/inspection-summary/handler.ts");
  const INSP = "bbbbbbbb-0000-0000-0000-000000000001";
  const fb = new FakeBackend();
  fb.on((c) => {
    const p = c.url.pathname;
    if (p === "/rest/v1/inspections" && c.method === "GET") {
      return jsonRes(c.url.searchParams.get("id") === `eq.${INSP}` ? [{ id: INSP, asset_id: ASSET, condition: "fair", notes: "leak" }] : []);
    }
    if (p === "/rest/v1/inspections" && c.method === "PATCH") return jsonRes([{ id: INSP }]);
    if (p === "/rest/v1/assets") return jsonRes([{ name: "Pump" }]);
    if (p === "/rest/v1/ai_usage") return jsonRes([], 201);
  });
  const handler = withHandler(["POST"], createInspectionSummaryHandler(deps(fb, [provider("anthropic")])));
  const res = await handler(authedRequest("inspection-summary", { inspection_id: INSP }));
  strictEqual(res.status, 200);
  const { data } = await res.json();
  strictEqual(data.saved, true);
  strictEqual(data.provider, "anthropic");
  const patch = fb.find("PATCH", "/rest/v1/inspections")[0];
  strictEqual(patch.headers.get("authorization"), `Bearer ${USER_JWT}`);
  strictEqual((patch.body as { ai_summary: string }).ai_summary, "Check the coolant seal.");
  const missing = await handler(authedRequest("inspection-summary", { inspection_id: "bbbbbbbb-0000-0000-0000-000000000099" }));
  strictEqual(missing.status, 404);
});
