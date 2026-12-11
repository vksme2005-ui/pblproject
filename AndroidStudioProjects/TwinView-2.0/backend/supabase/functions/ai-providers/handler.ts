// GET /functions/v1/ai-providers → which providers are configured (never exposes keys).
import { json } from "../_shared/http.ts";
import { authenticate } from "../_shared/supabase.ts";
import type { AiDeps } from "../_shared/ai/deps.ts";
import { resolveOrder } from "../_shared/ai/registry.ts";

export function createProvidersHandler(deps: AiDeps) {
  return async (req: Request) => {
    await authenticate(req, deps.supabase, deps.fetch);
    const order = resolveOrder(deps.providers.keys(), undefined, deps.providerOrder);
    return json({
      default_provider: order[0] ?? null,
      providers: order.map((id) => ({ id, model: deps.providers.get(id)!.model })),
      daily_limit: deps.dailyLimit,
    });
  };
}
