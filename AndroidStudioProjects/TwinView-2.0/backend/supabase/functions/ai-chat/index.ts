import { withHandler } from "../_shared/http.ts";
import { aiDepsFromEnv } from "../_shared/ai/deps.ts";
import { createChatHandler } from "./handler.ts";

Deno.serve(withHandler(["POST"], createChatHandler(aiDepsFromEnv())));
