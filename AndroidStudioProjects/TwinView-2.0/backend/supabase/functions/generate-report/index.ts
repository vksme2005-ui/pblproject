import { withHandler } from "../_shared/http.ts";
import { denoEnv, supabaseConfig } from "../_shared/env.ts";
import { createReportHandler } from "./handler.ts";

Deno.serve(withHandler(["POST"], createReportHandler({ supabase: supabaseConfig(denoEnv), fetch })));
