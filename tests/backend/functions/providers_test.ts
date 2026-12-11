import { deepStrictEqual, ok, rejects, strictEqual } from "node:assert/strict";
import { createOpenAICompatibleProvider } from "../../../backend/supabase/functions/_shared/ai/providers/openai_compatible.ts";
import { createGeminiProvider } from "../../../backend/supabase/functions/_shared/ai/providers/gemini.ts";
import { createAnthropicProvider, ANTHROPIC_VERSION } from "../../../backend/supabase/functions/_shared/ai/providers/anthropic.ts";
import { normalizeTurns, ProviderError, type ChatMessage } from "../../../backend/supabase/functions/_shared/ai/types.ts";
import { FakeBackend, jsonRes } from "./fake_backend.ts";

const msgs: ChatMessage[] = [
  { role: "system", content: "SYS" },
  { role: "assistant", content: "stray leading assistant turn" },
  { role: "user", content: "hello" },
  { role: "user", content: "again" },
  { role: "assistant", content: "hi" },
  { role: "user", content: "question" },
];
const req = { messages: msgs, maxTokens: 100, temperature: 0.3 };
const sig = () => new AbortController().signal;

Deno.test("normalizeTurns drops system, merges same-role turns, starts with user", () => {
  const { system, turns } = normalizeTurns(msgs);
  strictEqual(system, "SYS");
  deepStrictEqual(turns.map((t) => t.role), ["user", "assistant", "user"]);
  strictEqual(turns[0].content, "hello\n\nagain");
});

Deno.test("groq/openai adapter: request shape and parsing", async () => {
  const fb = new FakeBackend().on((c) =>
    c.url.href === "https://api.groq.com/openai/v1/chat/completions"
      ? jsonRes({ model: "llama-x", choices: [{ message: { content: " Answer " } }], usage: { prompt_tokens: 12, completion_tokens: 3 } })
      : undefined
  );
  const p = createOpenAICompatibleProvider({ id: "groq", baseUrl: "https://api.groq.com/openai/v1", apiKey: "gk", model: "llama-x", fetch: fb.fetch });
  const r = await p.complete(req, sig());
  strictEqual(r.content, "Answer");
  strictEqual(r.promptTokens, 12);
  strictEqual(r.completionTokens, 3);
  const call = fb.calls[0];
  strictEqual(call.headers.get("authorization"), "Bearer gk");
  const body = call.body as Record<string, unknown>;
  strictEqual(body.model, "llama-x");
  strictEqual(body.max_completion_tokens, 100);
  strictEqual((body.messages as unknown[]).length, msgs.length);
  strictEqual(body.reasoning_effort, undefined, "non-reasoning models get no reasoning params");
});

Deno.test("groq gpt-oss: low reasoning effort, reasoning excluded, content parsed", async () => {
  const fb = new FakeBackend().on(() =>
    jsonRes({ model: "openai/gpt-oss-120b", choices: [{ message: { content: "Check bearings.", reasoning: "hidden" } }], usage: {} })
  );
  const p = createOpenAICompatibleProvider({ id: "groq", baseUrl: "https://api.groq.com/openai/v1", apiKey: "gk", model: "openai/gpt-oss-120b", fetch: fb.fetch });
  const r = await p.complete(req, sig());
  strictEqual(r.content, "Check bearings.");
  const body = fb.calls[0].body as Record<string, unknown>;
  strictEqual(body.model, "openai/gpt-oss-120b");
  strictEqual(body.reasoning_effort, "low");
  strictEqual(body.include_reasoning, false);
  strictEqual(body.reasoning_format, undefined, "reasoning_format is not supported for gpt-oss");
});

Deno.test("gemini adapter: systemInstruction, model role, key header", async () => {
  const fb = new FakeBackend().on((c) =>
    c.url.pathname.endsWith("/models/gemini-2.5-flash:generateContent")
      ? jsonRes({ candidates: [{ content: { parts: [{ text: "Gem" }, { text: "ini" }] } }], usageMetadata: { promptTokenCount: 7, candidatesTokenCount: 2 } })
      : undefined
  );
  const p = createGeminiProvider({ apiKey: "gem-key", model: "gemini-2.5-flash", fetch: fb.fetch });
  const r = await p.complete(req, sig());
  strictEqual(r.content, "Gemini");
  strictEqual(r.promptTokens, 7);
  const call = fb.calls[0];
  strictEqual(call.headers.get("x-goog-api-key"), "gem-key");
  ok(!call.url.search.includes("gem-key"), "key must not be in URL");
  const body = call.body as { systemInstruction: { parts: { text: string }[] }; contents: { role: string }[] };
  strictEqual(body.systemInstruction.parts[0].text, "SYS");
  deepStrictEqual(body.contents.map((c) => c.role), ["user", "model", "user"]);
});

Deno.test("anthropic adapter: headers, system field, text blocks", async () => {
  const fb = new FakeBackend().on((c) =>
    c.url.href === "https://api.anthropic.com/v1/messages"
      ? jsonRes({ model: "claude-x", content: [{ type: "text", text: "Claude says" }], usage: { input_tokens: 20, output_tokens: 4 } })
      : undefined
  );
  const p = createAnthropicProvider({ apiKey: "ak", model: "claude-x", fetch: fb.fetch });
  const r = await p.complete(req, sig());
  strictEqual(r.content, "Claude says");
  strictEqual(r.completionTokens, 4);
  const call = fb.calls[0];
  strictEqual(call.headers.get("x-api-key"), "ak");
  strictEqual(call.headers.get("anthropic-version"), ANTHROPIC_VERSION);
  const body = call.body as { system: string; messages: { role: string }[]; max_tokens: number };
  strictEqual(body.system, "SYS");
  strictEqual(body.max_tokens, 100);
  deepStrictEqual(body.messages.map((m) => m.role), ["user", "assistant", "user"]);
});

Deno.test("HTTP 429 maps to retryable rate_limited ProviderError", async () => {
  const fb = new FakeBackend().on(() => jsonRes({ error: "slow down" }, 429));
  const p = createAnthropicProvider({ apiKey: "ak", model: "m", fetch: fb.fetch });
  await rejects(p.complete(req, sig()), (e: unknown) => {
    ok(e instanceof ProviderError);
    strictEqual(e.code, "rate_limited");
    strictEqual(e.retryable, true);
    return true;
  });
});

Deno.test("empty completion is an error", async () => {
  const fb = new FakeBackend().on(() => jsonRes({ choices: [{ message: { content: "  " } }] }));
  const p = createOpenAICompatibleProvider({ id: "openai", baseUrl: "https://x.test/v1", apiKey: "k", model: "m", fetch: fb.fetch });
  await rejects(p.complete(req, sig()), (e: unknown) => e instanceof ProviderError && e.code === "empty_response");
});

Deno.test("aborted request maps to timeout", async () => {
  const c = new AbortController();
  const hanging: typeof fetch = (_i, init) =>
    new Promise((_res, rej) => init?.signal?.addEventListener("abort", () => rej(new DOMException("aborted", "AbortError"))));
  const p = createGeminiProvider({ apiKey: "k", model: "m", fetch: hanging });
  const pending = p.complete(req, c.signal);
  c.abort();
  await rejects(pending, (e: unknown) => e instanceof ProviderError && e.code === "timeout");
});
