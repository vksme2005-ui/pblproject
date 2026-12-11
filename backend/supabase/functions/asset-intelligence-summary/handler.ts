// POST /functions/v1/asset-intelligence-summary { asset_id, provider? }
// Summarizes only saved records visible to the authenticated owner, then stores the result server-side.

import { HttpError, json, readJson } from "../_shared/http.ts";
import { authenticate } from "../_shared/supabase.ts";
import { optionalEnum, requireUuid } from "../_shared/validation.ts";
import type { AiDeps } from "../_shared/ai/deps.ts";
import { resolveOrder } from "../_shared/ai/registry.ts";
import { AllProvidersFailedError, completeWithFallback } from "../_shared/ai/router.ts";
import { buildAssetIntelligenceMessages } from "../_shared/ai/prompts.ts";
import { enforceDailyLimit, recordUsage } from "../_shared/ai/usage.ts";
import { PROVIDER_IDS } from "../_shared/ai/types.ts";

export function createAssetIntelligenceSummaryHandler(deps: AiDeps) {
  return async (req: Request): Promise<Response> => {
    const { user, userDb, serviceDb } = await authenticate(req, deps.supabase, deps.fetch);
    const body = await readJson(req);
    const assetId = requireUuid(body, "asset_id");
    const preferred = optionalEnum(body, "provider", PROVIDER_IDS);
    const order = resolveOrder(deps.providers.keys(), preferred, deps.providerOrder);
    if (!order.length) throw new HttpError(503, "ai_not_configured", "No AI provider is configured on the server.");

    const assets = await userDb.select<Record<string, unknown>>("assets", {
      select: "id,name,category,manufacturer,model_number,serial_number,location,installation_date,status,criticality,specifications,notes,created_at,updated_at",
      id: `eq.${assetId}`,
    });
    if (!assets.length) throw new HttpError(404, "asset_not_found", "Asset not found.");

    const [inspections, maintenance, documents, recognitions] = await Promise.all([
      userDb.select<Record<string, unknown>>("inspections", {
        select: "inspected_at,inspector_name,condition,checklist,notes,ai_summary",
        asset_id: `eq.${assetId}`, order: "inspected_at.desc", limit: "20",
      }),
      userDb.select<Record<string, unknown>>("maintenance_records", {
        select: "title,description,maintenance_type,status,performed_on,next_due_on,technician",
        asset_id: `eq.${assetId}`, order: "created_at.desc", limit: "20",
      }),
      userDb.select<Record<string, unknown>>("asset_documents", {
        select: "file_name,mime_type,size_bytes,uploaded_at",
        asset_id: `eq.${assetId}`, order: "uploaded_at.desc", limit: "40",
      }),
      userDb.select<Record<string, unknown>>("recognition_sessions", {
        select: "status,recognition_engine,ocr_results,recognition_result,created_at,confirmed_at",
        confirmed_asset_id: `eq.${assetId}`, order: "created_at.desc", limit: "10",
      }),
    ]);

    await enforceDailyLimit(serviceDb, user.id, deps.dailyLimit);
    let outcome;
    try {
      outcome = await completeWithFallback(
        order.map((id) => deps.providers.get(id)!),
        {
          messages: buildAssetIntelligenceMessages({ asset: assets[0], inspections, maintenance, documents, recognitions }),
          maxTokens: Math.min(deps.maxOutputTokens, 500),
          temperature: 0.2,
        },
        deps.timeoutMs,
      );
    } catch (e) {
      if (e instanceof AllProvidersFailedError) {
        await recordUsage(serviceDb, user.id, "asset_summary", e.attempts, null);
        throw new HttpError(502, "ai_unavailable", "The AI service is temporarily unavailable. Please try again.");
      }
      throw e;
    }

    const { result, attempts } = outcome;
    const summary = result.content.trim().slice(0, 6000);
    if (!summary) throw new HttpError(502, "invalid_ai_response", "The AI service returned an empty profile summary.");
    const generatedAt = new Date().toISOString();
    await recordUsage(serviceDb, user.id, "asset_summary", attempts, result);
    await serviceDb.upsert("asset_intelligence_summaries", {
      asset_id: assetId,
      owner_id: user.id,
      summary,
      provider: result.provider,
      model: result.model,
      generated_at: generatedAt,
    }, "asset_id");

    return json({ asset_id: assetId, summary, provider: result.provider, model: result.model, generated_at: generatedAt });
  };
}
