// POST /functions/v1/inspection-summary  Body: { inspection_id: uuid, provider?: ... }
// Generates an AI summary for one of the caller's inspections and stores it on the row.

import { HttpError, json, readJson } from "../_shared/http.ts";
import { authenticate } from "../_shared/supabase.ts";
import { optionalEnum, requireUuid } from "../_shared/validation.ts";
import type { AiDeps } from "../_shared/ai/deps.ts";
import { resolveOrder } from "../_shared/ai/registry.ts";
import { AllProvidersFailedError, completeWithFallback } from "../_shared/ai/router.ts";
import { buildInspectionMessages } from "../_shared/ai/prompts.ts";
import { enforceDailyLimit, recordUsage } from "../_shared/ai/usage.ts";
import { PROVIDER_IDS } from "../_shared/ai/types.ts";

export function createInspectionSummaryHandler(deps: AiDeps) {
  return async (req: Request): Promise<Response> => {
    const { user, userDb, serviceDb } = await authenticate(req, deps.supabase, deps.fetch);
    const body = await readJson(req);
    const inspectionId = requireUuid(body, "inspection_id");
    const preferred = optionalEnum(body, "provider", PROVIDER_IDS);

    const order = resolveOrder(deps.providers.keys(), preferred, deps.providerOrder);
    if (!order.length) throw new HttpError(503, "ai_not_configured", "No AI provider is configured on the server.");

    const rows = await userDb.select<Record<string, unknown>>("inspections", {
      select: "id,asset_id,inspected_at,inspector_name,condition,checklist,notes",
      id: `eq.${inspectionId}`,
    });
    if (!rows.length) throw new HttpError(404, "inspection_not_found", "Inspection not found.");
    const inspection = rows[0];
    const assets = await userDb.select<Record<string, unknown>>("assets", {
      select: "name,category,manufacturer,model_number",
      id: `eq.${inspection.asset_id}`,
    });

    await enforceDailyLimit(serviceDb, user.id, deps.dailyLimit);

    let outcome;
    try {
      outcome = await completeWithFallback(
        order.map((id) => deps.providers.get(id)!),
        { messages: buildInspectionMessages(inspection, assets[0] ?? null), maxTokens: 400, temperature: 0.2 },
        deps.timeoutMs,
      );
    } catch (e) {
      if (e instanceof AllProvidersFailedError) {
        await recordUsage(serviceDb, user.id, "inspection_summary", e.attempts, null);
        throw new HttpError(502, "ai_unavailable", "The AI service is temporarily unavailable. Please try again.");
      }
      throw e;
    }
    const { result, attempts } = outcome;
    await recordUsage(serviceDb, user.id, "inspection_summary", attempts, result);

    const updated = await userDb.update<Record<string, unknown>>("inspections", { id: `eq.${inspectionId}` }, {
      ai_summary: result.content,
      ai_provider: result.provider,
      ai_model: result.model,
    });
    return json({
      inspection_id: inspectionId,
      summary: result.content,
      provider: result.provider,
      model: result.model,
      saved: updated.length === 1,
    });
  };
}
