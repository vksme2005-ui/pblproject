# Status and remaining tasks

## Verified in this phase
* SQL migrations apply cleanly on PostgreSQL 16; RLS/constraint suite passes, and a deliberately broken policy makes it fail.
* Edge Functions: `deno check` + `deno lint` clean; 32 tests pass (handlers end-to-end with fake Supabase/providers, adapters, routing/fallback, rate limit, CSV, validation).
* Android: 23 JVM unit tests pass (domain validation/use cases, DTO mappers, error mapping). Static validator: all XML well-formed; every resource, view-binding field, nav destination/argument, manifest component and internal import resolves. Full-source Kotlin parse: no syntax errors.

## NOT verified here (needs your machine)
* **Gradle build of the Android app.** This environment has no Android SDK and cannot reach Google Maven, so `assembleDebug` was not run. First thing to do: open `android/` in Android Studio, sync, build, fix any compile errors that appear (most likely spots: library API details, since Android code was checked statically only).
* Live calls to Supabase and to Groq/OpenAI/Gemini/Anthropic (no project or keys available). Default model names in `registry.ts` may need updating.
* UI on a device/emulator (layout, insets, dark theme rendering).

## Next implementation tasks
1. Build & run on emulator; run `./gradlew lintDebug testDebugUnitTest`.
2. Create Supabase project, push migrations, deploy functions, set secrets; smoke-test sign-up → asset → inspection → AI summary → report.
3. Inspection photos UI (`inspection-media` bucket + table exist; screen not wired yet).
4. ViewModel unit tests with fakes + `kotlinx-coroutines-test`; Retrofit tests with MockWebServer; Espresso smoke test.
5. Offline read cache (Room) and queued writes; currently online-only with clear offline messaging.
6. Pagination for large asset/inspection lists (lists cap at 200–300 rows).
7. Optional: migrate manual DI to Hilt once KSP version for AGP 9.4 is confirmed.
8. AI: streaming responses, per-conversation provider pinning, run `ai/evals` cases against each provider, cost dashboard from `ai_usage`.
9. Release hardening: enable R8 with keep rules, signing config, Supabase email templates, CAPTCHA on sign-up, CI running `scripts/run_all_checks.sh` + Gradle build.
10. Optional: asset QR/label scan to open a digital twin (replacing the old image-identification idea without DINOv2).
