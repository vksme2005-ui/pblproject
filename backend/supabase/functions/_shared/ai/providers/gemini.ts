// Google Gemini generateContent API.
import { type AiProvider, type CompletionRequest, normalizeTurns, ProviderError } from "../types.ts";
import { num, postJson } from "./http_call.ts";

export interface GeminiOptions {
  apiKey: string;
  model: string;
  baseUrl?: string;
  fetch?: typeof fetch;
}

export function createGeminiProvider(opts: GeminiOptions): AiProvider {
  const f = opts.fetch ?? fetch;
  const base = (opts.baseUrl ?? "https://generativelanguage.googleapis.com/v1beta").replace(/\/+$/, "");
  return {
    id: "gemini",
    model: opts.model,
    async complete(req: CompletionRequest, signal: AbortSignal) {
      const started = Date.now();
      const { system, turns } = normalizeTurns(req.messages);
      if (!turns.length) throw new ProviderError("gemini", "bad_request", "No user message", undefined, false);
      const payload: Record<string, unknown> = {
        contents: turns.map((t) => ({ role: t.role === "assistant" ? "model" : "user", parts: [{ text: t.content }] })),
        generationConfig: { maxOutputTokens: req.maxTokens, temperature: req.temperature },
      };
      if (system) payload.systemInstruction = { parts: [{ text: system }] };
      const body = await postJson(
        "gemini",
        f,
        `${base}/models/${encodeURIComponent(opts.model)}:generateContent`,
        { "x-goog-api-key": opts.apiKey },
        payload,
        signal,
      );
      const candidates = body.candidates as Array<{ content?: { parts?: Array<{ text?: unknown }> } }> | undefined;
      const text = (candidates?.[0]?.content?.parts ?? [])
        .map((p) => (typeof p.text === "string" ? p.text : ""))
        .join("")
        .trim();
      if (!text) throw new ProviderError("gemini", "empty_response", "gemini returned no content");
      const usage = (body.usageMetadata ?? {}) as Record<string, unknown>;
      return {
        provider: "gemini",
        model: opts.model,
        content: text,
        promptTokens: num(usage.promptTokenCount),
        completionTokens: num(usage.candidatesTokenCount),
        latencyMs: Date.now() - started,
      };
    },
  };
}
