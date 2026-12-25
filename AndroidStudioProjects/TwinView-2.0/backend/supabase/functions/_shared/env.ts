// Environment access behind a small interface so handlers can be tested without Deno.env.

export type EnvReader = (name: string) => string | undefined;

export const denoEnv: EnvReader = (name) => Deno.env.get(name);

export interface SupabaseConfig {
  url: string;
  anonKey: string;
  serviceRoleKey: string;
}

/** Reads `{"default": "..."}`-style key dictionaries; returns undefined on absent/bad JSON. */
function defaultFromKeyDict(raw: string | undefined): string | undefined {
  if (!raw) return undefined;
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object") {
      const v = (parsed as Record<string, unknown>)["default"] ?? Object.values(parsed)[0];
      return typeof v === "string" && v ? v : undefined;
    }
  } catch {
    // fall through to the next source; the value is never logged
  }
  return undefined;
}

/**
 * Resolves the project keys. New API keys (SUPABASE_PUBLISHABLE_KEYS / SUPABASE_SECRET_KEYS,
 * JSON dictionaries injected by Supabase) are preferred; the singular forms and the legacy
 * SUPABASE_ANON_KEY / SUPABASE_SERVICE_ROLE_KEY are fallbacks, so the functions keep working
 * when the legacy JWT keys are disabled. Error messages name variables, never values.
 */
export function supabaseConfig(env: EnvReader): SupabaseConfig {
  const url = env("SUPABASE_URL");
  const anonKey = defaultFromKeyDict(env("SUPABASE_PUBLISHABLE_KEYS")) ?? env("SUPABASE_PUBLISHABLE_KEY") ??
    env("SUPABASE_ANON_KEY");
  const serviceRoleKey = defaultFromKeyDict(env("SUPABASE_SECRET_KEYS")) ?? env("SUPABASE_SECRET_KEY") ??
    env("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !anonKey || !serviceRoleKey) {
    throw new Error(
      "SUPABASE_URL plus a publishable key (SUPABASE_PUBLISHABLE_KEYS or SUPABASE_ANON_KEY) and a secret key " +
        "(SUPABASE_SECRET_KEYS or SUPABASE_SERVICE_ROLE_KEY) must be set",
    );
  }
  return { url: url.replace(/\/+$/, ""), anonKey, serviceRoleKey };
}

/** New-style API keys (sb_publishable_/sb_secret_) are not JWTs and must only go in the apikey header. */
export function isOpaqueApiKey(key: string): boolean {
  return key.startsWith("sb_");
}

export function intEnv(env: EnvReader, name: string, fallback: number, min = 0): number {
  const raw = env(name);
  if (!raw) return fallback;
  const n = Number.parseInt(raw, 10);
  return Number.isFinite(n) && n >= min ? n : fallback;
}
