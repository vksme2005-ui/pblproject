// POST /functions/v1/ai-chat
// Body: { message: string, conversation_id?: uuid, asset_id?: uuid, provider?: groq|openai|gemini|anthropic }
// Returns: { data: { conversation_id, user_message, assistant_message, usage, attempts } }

import { HttpError, json, readJson } from "../_shared/http.ts";
import { authenticate } from "../_shared/supabase.ts";
import { optionalEnum, optionalUuid, requireString } from "../_shared/validation.ts";
import type { AiDeps } from "../_shared/ai/deps.ts";
import { resolveOrder } from "../_shared/ai/registry.ts";
import { AllProvidersFailedError, completeWithFallback } from "../_shared/ai/router.ts";
import { buildAssetContext, buildChatMessages, titleFromMessage } from "../_shared/ai/prompts.ts";
import { enforceDailyLimit, recordUsage } from "../_shared/ai/usage.ts";
import { PROVIDER_IDS } from "../_shared/ai/types.ts";

interface ConversationRow {
  id: string;
  asset_id: string | null;
  title: string;
}

interface MessageRow {
  id: string;
  role: string;
  content: string;
  provider: string | null;
  model: string | null;
  created_at: string;
}

export const MAX_MESSAGE_CHARS = 4000;

export function createChatHandler(deps: AiDeps) {
  return async (req: Request): Promise<Response> => {
    const { user, userDb, serviceDb } = await authenticate(req, deps.supabase, deps.fetch);
    const body = await readJson(req);
    const message = requireString(body, "message", 1, MAX_MESSAGE_CHARS);
    let conversationId = optionalUuid(body, "conversation_id");
    let assetId = optionalUuid(body, "asset_id");
    const preferred = optionalEnum(body, "provider", PROVIDER_IDS);

    const order = resolveOrder(deps.providers.keys(), preferred, deps.providerOrder);
    if (!order.length) throw new HttpError(503, "ai_not_configured", "No AI provider is configured on the server.");

    await enforceDailyLimit(serviceDb, user.id, deps.dailyLimit);

    // Conversation: load (RLS proves ownership) or create.
    let conversation: ConversationRow;
    if (conversationId) {
      const rows = await userDb.select<ConversationRow>("ai_conversations", {
        select: "id,asset_id,title",
        id: `eq.${conversationId}`,
      });
      if (!rows.length) throw new HttpError(404, "conversation_not_found", "Conversation not found.");
      conversation = rows[0];
      assetId = assetId ?? conversation.asset_id ?? undefined;
    } else {
      if (assetId) {
        const owned = await userDb.select("assets", { select: "id", id: `eq.${assetId}` });
        if (!owned.length) throw new HttpError(404, "asset_not_found", "Asset not found.");
      }
      const created = await userDb.insert<ConversationRow>("ai_conversations", {
        title: titleFromMessage(message),
        asset_id: assetId ?? null,
      });
      conversation = created[0];
      conversationId = conversation.id;
    }

    // Context, all read under the caller's RLS.
    let assetContext: string | null = null;
    if (assetId) {
      const [assets, maintenance, inspections] = await Promise.all([
        userDb.select<Record<string, unknown>>("assets", {
          select: "name,category,manufacturer,model_number,serial_number,location,installation_date,status,criticality,specifications,notes",
          id: `eq.${assetId}`,
        }),
        userDb.select<Record<string, unknown>>("maintenance_records", {
          select: "title,description,maintenance_type,status,performed_on,next_due_on",
          asset_id: `eq.${assetId}`,
          order: "performed_on.desc.nullslast",
          limit: "5",
        }),
        userDb.select<Record<string, unknown>>("inspections", {
          select: "inspected_at,condition,notes",
          asset_id: `eq.${assetId}`,
          order: "inspected_at.desc",
          limit: "3",
        }),
      ]);
      assetContext = buildAssetContext({ asset: assets[0], maintenance, inspections });
    }

    const history = await userDb.select<MessageRow>("ai_messages", {
      select: "role,content",
      conversation_id: `eq.${conversationId}`,
      order: "created_at.desc",
      limit: "20",
    });
    history.reverse();

    const providers = order.map((id) => deps.providers.get(id)!);
    const messages = buildChatMessages(history, message, assetContext);

    let outcome;
    try {
      outcome = await completeWithFallback(providers, {
        messages,
        maxTokens: deps.maxOutputTokens,
        temperature: 0.3,
      }, deps.timeoutMs);
    } catch (e) {
      if (e instanceof AllProvidersFailedError) {
        await recordUsage(serviceDb, user.id, "chat", e.attempts, null, conversationId);
        throw new HttpError(502, "ai_unavailable", "The AI service is temporarily unavailable. Please try again.", {
          attempts: e.attempts.map((a) => ({ provider: a.provider, error: a.errorCode })),
        });
      }
      throw e;
    }
    const { result, attempts } = outcome;

    // PostgREST rejects a bulk insert whose objects have different keys (400 PGRST102),
    // so both rows carry the same columns; the user row leaves the model fields null.
    const [userMsg, assistantMsg] = await serviceDb.insert<MessageRow>("ai_messages", [
      {
        conversation_id: conversationId,
        owner_id: user.id,
        role: "user",
        content: message,
        provider: null,
        model: null,
        prompt_tokens: null,
        completion_tokens: null,
      },
      {
        conversation_id: conversationId,
        owner_id: user.id,
        role: "assistant",
        content: result.content,
        provider: result.provider,
        model: result.model,
        prompt_tokens: result.promptTokens,
        completion_tokens: result.completionTokens,
      },
    ]);
    await recordUsage(serviceDb, user.id, "chat", attempts, result, conversationId);
    await userDb.update("ai_conversations", { id: `eq.${conversationId}` }, { updated_at: new Date().toISOString() });

    return json({
      conversation_id: conversationId,
      user_message: userMsg,
      assistant_message: assistantMsg,
      usage: {
        provider: result.provider,
        model: result.model,
        prompt_tokens: result.promptTokens,
        completion_tokens: result.completionTokens,
        latency_ms: result.latencyMs,
      },
      attempts: attempts.map((a) => ({ provider: a.provider, ok: a.ok, error: a.errorCode ?? null })),
    });
  };
}
