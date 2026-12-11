export const PROVIDER_IDS = ["groq", "openai", "gemini", "anthropic"] as const;
export type ProviderId = typeof PROVIDER_IDS[number];

export interface ChatMessage {
  role: "system" | "user" | "assistant";
  content: string;
}

export interface CompletionRequest {
  messages: ChatMessage[];
  maxTokens: number;
  temperature: number;
}

export interface CompletionResult {
  provider: ProviderId;
  model: string;
  content: string;
  promptTokens: number;
  completionTokens: number;
  latencyMs: number;
}

export interface AiProvider {
  readonly id: ProviderId;
  readonly model: string;
  complete(req: CompletionRequest, signal: AbortSignal): Promise<CompletionResult>;
}

/** A failed call to one provider. `retryable` = a different provider may well succeed. */
export class ProviderError extends Error {
  constructor(
    readonly provider: ProviderId,
    readonly code: string,
    message: string,
    readonly status?: number,
    readonly retryable = true,
  ) {
    super(message);
    this.name = "ProviderError";
  }
}

export function errorCodeForStatus(status: number): string {
  if (status === 401 || status === 403) return "auth_failed";
  if (status === 404) return "model_not_found";
  if (status === 408) return "timeout";
  if (status === 429) return "rate_limited";
  if (status >= 500) return "provider_unavailable";
  return "bad_request";
}

/** Separates system text from the chat turns and merges consecutive same-role turns
 *  (Anthropic and Gemini require strictly alternating user/assistant turns starting with user). */
export function normalizeTurns(messages: ChatMessage[]): { system: string; turns: ChatMessage[] } {
  const system = messages.filter((m) => m.role === "system").map((m) => m.content).join("\n\n");
  const turns: ChatMessage[] = [];
  for (const m of messages) {
    if (m.role === "system" || !m.content.trim()) continue;
    const last = turns[turns.length - 1];
    if (last && last.role === m.role) last.content += "\n\n" + m.content;
    else turns.push({ role: m.role, content: m.content });
  }
  while (turns.length && turns[0].role !== "user") turns.shift();
  return { system, turns };
}
