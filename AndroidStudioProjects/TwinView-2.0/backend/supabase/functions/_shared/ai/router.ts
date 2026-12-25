// Tries providers in order until one succeeds. Each attempt has its own timeout.

import { type AiProvider, type CompletionRequest, type CompletionResult, ProviderError, type ProviderId } from "./types.ts";

export interface Attempt {
  provider: ProviderId;
  model: string;
  ok: boolean;
  errorCode?: string;
  latencyMs: number;
}

export class AllProvidersFailedError extends Error {
  constructor(readonly attempts: Attempt[]) {
    super(attempts.length ? "All AI providers failed" : "No AI provider is configured");
    this.name = "AllProvidersFailedError";
  }
}

export async function completeWithFallback(
  providers: AiProvider[],
  req: CompletionRequest,
  timeoutMs: number,
): Promise<{ result: CompletionResult; attempts: Attempt[] }> {
  const attempts: Attempt[] = [];
  for (const p of providers) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    const started = Date.now();
    try {
      const result = await p.complete(req, controller.signal);
      attempts.push({ provider: p.id, model: result.model, ok: true, latencyMs: Date.now() - started });
      return { result, attempts };
    } catch (e) {
      const err = e instanceof ProviderError
        ? e
        : new ProviderError(p.id, controller.signal.aborted ? "timeout" : "unexpected_error", String(e));
      attempts.push({ provider: p.id, model: p.model, ok: false, errorCode: err.code, latencyMs: Date.now() - started });
      if (!err.retryable) break;
    } finally {
      clearTimeout(timer);
    }
  }
  throw new AllProvidersFailedError(attempts);
}
