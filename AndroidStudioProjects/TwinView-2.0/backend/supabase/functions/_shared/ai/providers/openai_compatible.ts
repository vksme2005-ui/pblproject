// OpenAI Chat Completions API - also used for Groq, which exposes the same API.
import { type AiProvider, type CompletionRequest, ProviderError, type ProviderId } from "../types.ts";
import { num, postJson } from "./http_call.ts";

export interface OpenAICompatibleOptions {
  id: Extract<ProviderId, "openai" | "groq">;
  baseUrl: string;
  apiKey: string;
  model: string;
  fetch?: typeof fetch;
}

export function createOpenAICompatibleProvider(opts: OpenAICompatibleOptions): AiProvider {
  const f = opts.fetch ?? fetch;
  return {
    id: opts.id,
    model: opts.model,
    async complete(req: CompletionRequest, signal: AbortSignal) {
      const started = Date.now();
      // gpt-oss reasoning models: keep reasoning short so it does not use up the output budget,
      // and leave it out of the response (Groq). Other models get no extra parameters.
      const reasoning = /(^|\/)gpt-oss/.test(opts.model)
        ? { reasoning_effort: "low", ...(opts.id === "groq" ? { include_reasoning: false } : {}) }
        : {};
      const body = await postJson(opts.id, f, `${opts.baseUrl.replace(/\/+$/, "")}/chat/completions`, {
        Authorization: `Bearer ${opts.apiKey}`,
      }, {
        model: opts.model,
        messages: req.messages.filter((m) => m.content.trim()),
        max_completion_tokens: req.maxTokens,
        temperature: req.temperature,
        ...reasoning,
      }, signal);
      const choices = body.choices as Array<{ message?: { content?: unknown } }> | undefined;
      const content = choices?.[0]?.message?.content;
      if (typeof content !== "string" || !content.trim()) {
        throw new ProviderError(opts.id, "empty_response", `${opts.id} returned no content`);
      }
      const usage = (body.usage ?? {}) as Record<string, unknown>;
      return {
        provider: opts.id,
        model: typeof body.model === "string" ? body.model : opts.model,
        content: content.trim(),
        promptTokens: num(usage.prompt_tokens),
        completionTokens: num(usage.completion_tokens),
        latencyMs: Date.now() - started,
      };
    },
  };
}
