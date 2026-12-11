import { withHandler } from "../_shared/http.ts";
import { aiDepsFromEnv } from "../_shared/ai/deps.ts";
import { createAssetIntelligenceSummaryHandler } from "./handler.ts";

Deno.serve(withHandler(["POST"], createAssetIntelligenceSummaryHandler(aiDepsFromEnv())));
