// Usage tracking + per-user daily request cap (enforced server-side).

import { HttpError, log } from "../http.ts";
import type { SupabaseRest } from "../supabase.ts";
import type { Attempt } from "./router.ts";
import type { CompletionResult } from "./types.ts";

export function startOfUtcDay(now: Date): string {
  return new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate())).toISOString();
}

export async function enforceDailyLimit(serviceDb: SupabaseRest, userId: string, limit: number, now = new Date()) {
  if (limit <= 0) return;
  const used = await serviceDb.count("ai_usage", {
    owner_id: `eq.${userId}`,
    created_at: `gte.${startOfUtcDay(now)}`,
  });
  if (used >= limit) {
    throw new HttpError(429, "ai_daily_limit_reached", `Daily AI request limit (${limit}) reached. Try again tomorrow.`, { limit, used });
  }
}

/** Writes one ai_usage row per provider attempt. Failures are logged, never thrown. */
export async function recordUsage(
  serviceDb: SupabaseRest,
  userId: string,
  feature: "chat" | "inspection_summary" | "asset_summary" | "report",
  attempts: Attempt[],
  result: CompletionResult | null,
  conversationId: string | null = null,
) {
  if (!attempts.length) return;
  const rows = attempts.map((a) => ({
    owner_id: userId,
    conversation_id: conversationId,
    feature,
    provider: a.provider,
    model: a.model,
    prompt_tokens: a.ok && result ? result.promptTokens : 0,
    completion_tokens: a.ok && result ? result.completionTokens : 0,
    latency_ms: a.latencyMs,
    success: a.ok,
    error_code: a.errorCode ?? null,
  }));
  try {
    await serviceDb.insert("ai_usage", rows);
  } catch (e) {
    log("warn", "ai_usage_write_failed", { userId, error: String(e) });
  }
}
