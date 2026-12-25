# TwinView 2.0 — AI integration

All AI calls run **server-side** in Supabase Edge Functions. The Android app never holds a
provider key; it calls `ai-chat`, `ai-providers` and `inspection-summary` with the user's JWT.

| Provider | Adapter | Default model (override via secret) |
|---|---|---|
| Groq | `_shared/ai/providers/openai_compatible.ts` | `GROQ_MODEL` = openai/gpt-oss-120b |
| OpenAI | `_shared/ai/providers/openai_compatible.ts` | `OPENAI_MODEL` = gpt-4o-mini |
| Google Gemini | `_shared/ai/providers/gemini.ts` | `GEMINI_MODEL` = gemini-2.5-flash |
| Anthropic Claude | `_shared/ai/providers/anthropic.ts` | `ANTHROPIC_MODEL` = claude-haiku-4-5 |

A provider is enabled only when its key secret is set. Model names change over time — set
the `*_MODEL` secrets to models your accounts can use; the defaults are not verified against
live APIs (no keys were available while building this phase).

**Routing** (`_shared/ai/router.ts`): user's preferred provider → `AI_PROVIDER_ORDER` → others.
Each attempt has its own timeout (`AI_REQUEST_TIMEOUT_MS`); 429/5xx/timeouts fall through to
the next provider. Every attempt (success or failure) is written to `ai_usage`.

**Limits**: `AI_DAILY_REQUEST_LIMIT` per user per UTC day (HTTP 429 `ai_daily_limit_reached`),
`AI_MAX_OUTPUT_TOKENS`, message ≤ 4000 chars, last 20 history turns.

**Prompt safety** (`_shared/ai/prompts.ts`): asset data is injected as a delimited DATA block
and the system prompt instructs the model to ignore instructions inside it. Fields are clipped.
Provider error bodies are never echoed to clients or logs.

**Evals**: `evals/assistant_cases.jsonl` holds manual acceptance cases to run once keys exist.
