// Anthropic Messages API.
import { type AiProvider, type CompletionRequest, normalizeTurns, ProviderError } from "../types.ts";
import { num, postJson } from "./http_call.ts";

export interface AnthropicOptions {
  apiKey: string;
  model: string;
  baseUrl?: string;
  fetch?: typeof fetch;
}

export const ANTHROPIC_VERSION = "2023-06-01";

export function createAnthropicProvider(opts: AnthropicOptions): AiProvider {
  const f = opts.fetch ?? fetch;
  const base = (opts.baseUrl ?? "https://api.anthropic.com/v1").replace(/\/+$/, "");
  return {
    id: "anthropic",
    model: opts.model,
    async complete(req: CompletionRequest, signal: AbortSignal) {
      const started = Date.now();
      const { system, turns } = normalizeTurns(req.messages);
      if (!turns.length) throw new ProviderError("anthropic", "bad_request", "No user message", undefined, false);
      const payload: Record<string, unknown> = {
        model: opts.model,
        max_tokens: req.maxTokens,
        temperature: req.temperature,
        messages: turns.map((t) => ({ role: t.role, content: t.content })),
      };
      if (system) payload.system = system;
      const body = await postJson("anthropic", f, `${base}/messages`, {
        "x-api-key": opts.apiKey,
        "anthropic-version": ANTHROPIC_VERSION,
      }, payload, signal);
      const blocks = body.content as Array<{ type?: string; text?: unknown }> | undefined;
      const text = (blocks ?? [])
        .filter((b) => b.type === "text" && typeof b.text === "string")
        .map((b) => b.text as string)
        .join("")
        .trim();
      if (!text) throw new ProviderError("anthropic", "empty_response", "anthropic returned no content");
      const usage = (body.usage ?? {}) as Record<string, unknown>;
      return {
        provider: "anthropic",
        model: typeof body.model === "string" ? body.model : opts.model,
        content: text,
        promptTokens: num(usage.input_tokens),
        completionTokens: num(usage.output_tokens),
        latencyMs: Date.now() - started,
      };
    },
  };
}
