import { deepStrictEqual, ok, rejects, strictEqual } from "node:assert/strict";
import { AllProvidersFailedError, completeWithFallback } from "../../../backend/supabase/functions/_shared/ai/router.ts";
import { buildProviders, DEFAULT_MODELS, resolveOrder } from "../../../backend/supabase/functions/_shared/ai/registry.ts";
import { type AiProvider, ProviderError, type ProviderId } from "../../../backend/supabase/functions/_shared/ai/types.ts";

function fake(id: ProviderId, behaviour: "ok" | "fail" | "fatal" | "hang"): AiProvider {
  return {
    id,
    model: id + "-model",
    complete: (_r, signal) => {
      if (behaviour === "ok") {
        return Promise.resolve({ provider: id, model: id + "-model", content: "from " + id, promptTokens: 1, completionTokens: 1, latencyMs: 1 });
      }
      if (behaviour === "hang") {
        return new Promise((_res, rej) => signal.addEventListener("abort", () => rej(new ProviderError(id, "timeout", "t"))));
      }
      return Promise.reject(new ProviderError(id, behaviour === "fail" ? "rate_limited" : "bad_request", "x", 400, behaviour === "fail"));
    },
  };
}
const req = { messages: [{ role: "user" as const, content: "q" }], maxTokens: 10, temperature: 0 };

Deno.test("falls back to the next provider on failure", async () => {
  const { result, attempts } = await completeWithFallback([fake("groq", "fail"), fake("gemini", "ok"), fake("openai", "ok")], req, 1000);
  strictEqual(result.provider, "gemini");
  deepStrictEqual(attempts.map((a) => [a.provider, a.ok]), [["groq", false], ["gemini", true]]);
  strictEqual(attempts[0].errorCode, "rate_limited");
});

Deno.test("per-attempt timeout moves on", async () => {
  const { result, attempts } = await completeWithFallback([fake("groq", "hang"), fake("anthropic", "ok")], req, 20);
  strictEqual(result.provider, "anthropic");
  strictEqual(attempts[0].errorCode, "timeout");
});

Deno.test("non-retryable error stops the chain", async () => {
  await rejects(completeWithFallback([fake("groq", "fatal"), fake("gemini", "ok")], req, 1000), (e: unknown) => {
    ok(e instanceof AllProvidersFailedError);
    strictEqual(e.attempts.length, 1);
    return true;
  });
});

Deno.test("all providers failing raises AllProvidersFailedError with every attempt", async () => {
  await rejects(completeWithFallback([fake("groq", "fail"), fake("openai", "fail")], req, 1000), (e: unknown) =>
    e instanceof AllProvidersFailedError && e.attempts.length === 2);
});

Deno.test("resolveOrder: preference first, env order, only configured, no duplicates", () => {
  deepStrictEqual(resolveOrder(["openai", "gemini", "groq"], "openai", undefined), ["openai", "groq", "gemini"]);
  deepStrictEqual(resolveOrder(["openai", "gemini"], undefined, "anthropic, gemini ,bogus"), ["gemini", "openai"]);
  deepStrictEqual(resolveOrder([], "groq", undefined), []);
  deepStrictEqual(resolveOrder(["anthropic"], "groq", undefined), ["anthropic"]);
});

Deno.test("buildProviders registers only providers with keys; model overrides apply", () => {
  const env: Record<string, string> = { GROQ_API_KEY: "g", ANTHROPIC_API_KEY: " a ", ANTHROPIC_MODEL: "claude-custom", OPENAI_API_KEY: "  " };
  const m = buildProviders((n) => env[n]);
  deepStrictEqual([...m.keys()].sort(), ["anthropic", "groq"]);
  strictEqual(m.get("groq")!.model, DEFAULT_MODELS.groq);
  strictEqual(m.get("anthropic")!.model, "claude-custom");
});
