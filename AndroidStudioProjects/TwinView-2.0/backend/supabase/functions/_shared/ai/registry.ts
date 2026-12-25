// Builds the set of configured providers from Edge Function secrets.
// A provider is "configured" only when its API key secret is present.

import type { EnvReader } from "../env.ts";
import { type AiProvider, PROVIDER_IDS, type ProviderId } from "./types.ts";
import { createOpenAICompatibleProvider } from "./providers/openai_compatible.ts";
import { createGeminiProvider } from "./providers/gemini.ts";
import { createAnthropicProvider } from "./providers/anthropic.ts";

/** Default models; override per deployment with GROQ_MODEL, OPENAI_MODEL, GEMINI_MODEL, ANTHROPIC_MODEL. */
export const DEFAULT_MODELS: Record<ProviderId, string> = {
  groq: "openai/gpt-oss-120b",
  openai: "gpt-4o-mini",
  gemini: "gemini-2.5-flash",
  anthropic: "claude-haiku-4-5",
};

export const DEFAULT_ORDER: ProviderId[] = ["groq", "gemini", "openai", "anthropic"];

export function buildProviders(env: EnvReader, f: typeof fetch = fetch): Map<ProviderId, AiProvider> {
  const out = new Map<ProviderId, AiProvider>();
  const model = (id: ProviderId) => env(`${id.toUpperCase()}_MODEL`)?.trim() || DEFAULT_MODELS[id];
  const key = (name: string) => env(name)?.trim();

  const groq = key("GROQ_API_KEY");
  if (groq) {
    out.set("groq", createOpenAICompatibleProvider({
      id: "groq", baseUrl: "https://api.groq.com/openai/v1", apiKey: groq, model: model("groq"), fetch: f,
    }));
  }
  const openai = key("OPENAI_API_KEY");
  if (openai) {
    out.set("openai", createOpenAICompatibleProvider({
      id: "openai", baseUrl: env("OPENAI_BASE_URL")?.trim() || "https://api.openai.com/v1", apiKey: openai,
      model: model("openai"), fetch: f,
    }));
  }
  const gemini = key("GEMINI_API_KEY");
  if (gemini) out.set("gemini", createGeminiProvider({ apiKey: gemini, model: model("gemini"), fetch: f }));
  const anthropic = key("ANTHROPIC_API_KEY");
  if (anthropic) out.set("anthropic", createAnthropicProvider({ apiKey: anthropic, model: model("anthropic"), fetch: f }));
  return out;
}

/** Provider order: the caller's preference first, then AI_PROVIDER_ORDER (or the default),
 *  keeping only configured providers and dropping duplicates/unknown ids. */
export function resolveOrder(
  configured: Iterable<ProviderId>,
  preferred: ProviderId | undefined,
  orderEnv: string | undefined,
): ProviderId[] {
  const available = new Set(configured);
  const fromEnv = (orderEnv ?? "")
    .split(",")
    .map((s) => s.trim().toLowerCase())
    .filter((s): s is ProviderId => (PROVIDER_IDS as readonly string[]).includes(s));
  const base = fromEnv.length ? fromEnv : DEFAULT_ORDER;
  const seq = [...(preferred ? [preferred] : []), ...base, ...PROVIDER_IDS];
  const out: ProviderId[] = [];
  for (const id of seq) if (available.has(id) && !out.includes(id)) out.push(id);
  return out;
}
