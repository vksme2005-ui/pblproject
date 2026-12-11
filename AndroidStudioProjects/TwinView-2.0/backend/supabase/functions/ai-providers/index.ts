import { withHandler } from "../_shared/http.ts";
import { aiDepsFromEnv } from "../_shared/ai/deps.ts";
import { createProvidersHandler } from "./handler.ts";

Deno.serve(withHandler(["GET"], createProvidersHandler(aiDepsFromEnv())));
