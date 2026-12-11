import { ok, strictEqual, throws } from "node:assert/strict";
import { csvCell, toCsv } from "../../../backend/supabase/functions/_shared/csv.ts";
import { buildAssetContext, buildAssetIntelligenceMessages, buildChatMessages, titleFromMessage } from "../../../backend/supabase/functions/_shared/ai/prompts.ts";
import { optionalDate, requireString } from "../../../backend/supabase/functions/_shared/validation.ts";
import { HttpError } from "../../../backend/supabase/functions/_shared/http.ts";
import { startOfUtcDay } from "../../../backend/supabase/functions/_shared/ai/usage.ts";

Deno.test("csv escapes quotes/commas/newlines and neutralises formulas", () => {
  strictEqual(csvCell('a "b", c'), '"a ""b"", c"');
  strictEqual(csvCell("=HYPERLINK(1)"), "'=HYPERLINK(1)");
  strictEqual(csvCell("@cmd"), "'@cmd");
  strictEqual(csvCell(-5), "-5");
  strictEqual(csvCell(null), "");
  strictEqual(toCsv(["x", "y"], [[1, "a\nb"]]), 'x,y\r\n1,"a\nb"\r\n');
});

Deno.test("asset context is delimited, clipped and null without an asset", () => {
  strictEqual(buildAssetContext({ asset: null }), null);
  const ctx = buildAssetContext({
    asset: { name: "Pump 7", notes: "x".repeat(2000) },
    maintenance: [{ title: "Seal", performed_on: "2026-01-01" }],
  })!;
  ok(ctx.startsWith("<<<ASSET CONTEXT"));
  ok(ctx.endsWith(">>>"));
  ok(ctx.includes("Pump 7"));
  ok(ctx.length < 2000);
});

Deno.test("chat messages: system prompt, context, history trimmed, user last", () => {
  const history = Array.from({ length: 30 }, (_, i) => ({ role: i % 2 ? "assistant" : "user", content: "h" + i }));
  const m = buildChatMessages(history, "now?", "CTX", 20);
  strictEqual(m[0].role, "system");
  strictEqual(m[1].content, "CTX");
  strictEqual(m.length, 2 + 20 + 1);
  strictEqual(m[m.length - 1].content, "now?");
});

Deno.test("asset profile prompt is grounded in stored records and does not ask for inferred specifications", () => {
  const messages = buildAssetIntelligenceMessages({
    asset: { name: "Pump 4", specifications: { power: "not recorded" } },
    inspections: [{ condition: "good", notes: "No leak observed" }],
    maintenance: [{ title: "Seal check", performed_on: "2026-10-01" }],
    documents: [{ file_name: "manual.pdf" }],
    recognitions: [{ recognition_result: { fields: { model_number: { value: null } } } }],
  });
  const prompt = messages.map((m) => m.content).join("\n");
  ok(prompt.includes("Pump 4"));
  ok(prompt.includes("No leak observed"));
  ok(prompt.includes("manual.pdf"));
  ok(prompt.includes("Do not invent or infer model numbers, specifications"));
  ok(prompt.includes("OCR, vision, and user corrections"));
});

Deno.test("titleFromMessage clips to 60 chars", () => {
  ok(titleFromMessage("a ".repeat(100)).length <= 60);
  strictEqual(titleFromMessage("   "), "New conversation");
});

Deno.test("validation helpers", () => {
  strictEqual(requireString({ m: "  hi " }, "m", 1, 10), "hi");
  throws(() => requireString({ m: "" }, "m", 1, 10), HttpError);
  throws(() => optionalDate({ d: "2026-13-45" }, "d"), HttpError);
  strictEqual(optionalDate({ d: "2026-02-03" }, "d"), "2026-02-03");
});

Deno.test("startOfUtcDay", () => {
  strictEqual(startOfUtcDay(new Date("2026-12-08T23:59:00+05:30")), "2026-12-08T00:00:00.000Z");
});

Deno.test("supabaseConfig prefers new API key dictionaries, falls back to legacy keys", async () => {
  const { supabaseConfig } = await import("../../../backend/supabase/functions/_shared/env.ts");
  const mk = (vars: Record<string, string>) => (n: string) => vars[n];
  const fresh = supabaseConfig(mk({
    SUPABASE_URL: "https://x.supabase.co/",
    SUPABASE_PUBLISHABLE_KEYS: '{"default":"sb_publishable_A"}',
    SUPABASE_SECRET_KEYS: '{"default":"sb_secret_B"}',
    SUPABASE_ANON_KEY: "legacy-anon",
    SUPABASE_SERVICE_ROLE_KEY: "legacy-service",
  }));
  strictEqual(fresh.url, "https://x.supabase.co");
  strictEqual(fresh.anonKey, "sb_publishable_A");
  strictEqual(fresh.serviceRoleKey, "sb_secret_B");
  const legacy = supabaseConfig(mk({ SUPABASE_URL: "u", SUPABASE_ANON_KEY: "a", SUPABASE_SERVICE_ROLE_KEY: "s", SUPABASE_SECRET_KEYS: "not json" }));
  strictEqual(legacy.anonKey, "a");
  strictEqual(legacy.serviceRoleKey, "s");
  let msg = "";
  try { supabaseConfig(mk({ SUPABASE_URL: "u", SUPABASE_SECRET_KEYS: '{"default":"sb_secret_SHOULD_NOT_LEAK"}' })); } catch (e) { msg = String(e); }
  ok(msg.includes("SUPABASE_PUBLISHABLE_KEYS"));
  ok(!msg.includes("SHOULD_NOT_LEAK"));
});

Deno.test("service client sends sb_secret_ keys only as apikey, never as Bearer", async () => {
  const { SupabaseRest } = await import("../../../backend/supabase/functions/_shared/supabase.ts");
  const seen: Headers[] = [];
  const f = ((_u: string, init: RequestInit) => {
    seen.push(new Headers(init.headers));
    return Promise.resolve(new Response("[]", { status: 200 }));
  }) as typeof fetch;
  const cfg = { url: "https://x", anonKey: "sb_publishable_A", serviceRoleKey: "sb_secret_B" };
  await SupabaseRest.forService(cfg, f).select("ai_usage", { select: "id" });
  strictEqual(seen[0].get("apikey"), "sb_secret_B");
  strictEqual(seen[0].get("authorization"), null);
  await SupabaseRest.forUser(cfg, "user.jwt.token", f).select("assets", { select: "id" });
  strictEqual(seen[1].get("apikey"), "sb_publishable_A");
  strictEqual(seen[1].get("authorization"), "Bearer user.jwt.token");
  const legacy = { url: "https://x", anonKey: "eyJanon", serviceRoleKey: "eyJservice" };
  await SupabaseRest.forService(legacy, f).select("ai_usage", { select: "id" });
  strictEqual(seen[2].get("authorization"), "Bearer eyJservice");
});
