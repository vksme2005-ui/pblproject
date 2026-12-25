import { denoEnv, intEnv, supabaseConfig } from "../_shared/env.ts";
import { withHandler } from "../_shared/http.ts";
import { createMachineRecognitionHandler } from "./handler.ts";

const deps = {
  supabase: supabaseConfig(denoEnv),
  env: denoEnv,
  fetch,
  timeoutMs: intEnv(denoEnv, "GROQ_VISION_TIMEOUT_MS", 45000, 1000),
  dailyLimit: intEnv(denoEnv, "AI_DAILY_REQUEST_LIMIT", 100, 0),
};

Deno.serve(withHandler(["POST"], createMachineRecognitionHandler(deps)));
