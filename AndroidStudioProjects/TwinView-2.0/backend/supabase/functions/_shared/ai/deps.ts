// Dependencies shared by the AI functions, built once per cold start from secrets.

import { denoEnv, type EnvReader, intEnv, supabaseConfig, type SupabaseConfig } from "../env.ts";
import { buildProviders } from "./registry.ts";
import type { AiProvider, ProviderId } from "./types.ts";

export interface AiDeps {
  supabase: SupabaseConfig;
  providers: Map<ProviderId, AiProvider>;
  providerOrder: string | undefined;
  timeoutMs: number;
  dailyLimit: number;
  maxOutputTokens: number;
  fetch: typeof fetch;
}

export function aiDepsFromEnv(env: EnvReader = denoEnv, f: typeof fetch = fetch): AiDeps {
  return {
    supabase: supabaseConfig(env),
    providers: buildProviders(env, f),
    providerOrder: env("AI_PROVIDER_ORDER"),
    timeoutMs: intEnv(env, "AI_REQUEST_TIMEOUT_MS", 30_000, 1_000),
    dailyLimit: intEnv(env, "AI_DAILY_REQUEST_LIMIT", 100, 0),
    maxOutputTokens: intEnv(env, "AI_MAX_OUTPUT_TOKENS", 2048, 64),
    fetch: f,
  };
}
