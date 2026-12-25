import { withHandler } from "../_shared/http.ts";
import { aiDepsFromEnv } from "../_shared/ai/deps.ts";
import { createInspectionSummaryHandler } from "./handler.ts";

Deno.serve(withHandler(["POST"], createInspectionSummaryHandler(aiDepsFromEnv())));
