# Architecture

## Android

Single-activity-per-flow MVVM with clean layering (one Gradle module, layers enforced by package):

| Layer | Package | Depends on | Notes |
|---|---|---|---|
| Domain | `domain` | Kotlin stdlib + coroutines only | Models, `AppResult`/`AppError`, repository interfaces, validators, use cases. Compiles and is unit-tested without Android. |
| Data | `data` | domain, Retrofit/OkHttp/Gson | DTOs, mappers, `ErrorMapper`, `ApiCaller`, `SessionManager`, repository implementations. |
| Core | `core` | data, Android | `AppConfig` (from BuildConfig), `AppContainer` (DI), `AndroidLogger`, `NetworkMonitor`, `SecureSessionStore`, `HttpClients`. |
| Presentation | `ui` | domain, core | Fragments + ViewModels (StateFlow state, Channel events), view binding, Navigation component. |

**Dependency injection** — `core/di/AppContainer` is a manual constructor-injection graph created
once in `TwinViewApp`. ViewModels get dependencies via `appViewModels { container, savedState -> … }`.
Chosen over Hilt for this phase because annotation-processor/KSP versions could not be verified
against AGP 9.4's built-in Kotlin in this environment; migrating is mechanical (see REMAINING_TASKS).

**Navigation** — `MainActivity` (launcher) checks the session, then hosts `nav_main` with a bottom
bar (Dashboard, Assets, Inspect, Assistant, Reports) and a Settings toolbar action.
`AuthActivity` hosts `nav_auth` (sign in, register, reset). If a token refresh is rejected,
`SessionManager` clears the session and `MainActivity` routes to sign-in.

**Errors** — no exception crosses a layer. `ApiCaller` maps HTTP bodies (GoTrue, PostgREST,
Storage, Functions shapes) and exceptions to `AppError`; `ui/common/ErrorText.kt` turns them into
localized messages; validation errors map to individual `TextInputLayout`s.

**Network** — `ApiKeyInterceptor` (apikey), `UserTokenInterceptor` (fresh JWT, refresh 60 s
before expiry), `TokenRefreshAuthenticator` (single retry on 401, serialized refresh).
`NetworkMonitor` drives an offline banner. HTTPS only, except emulator/localhost for local dev.

**Credentials** — only `SUPABASE_URL` and the anon key are compiled in (from `local.properties`);
RLS is the security boundary. Session tokens are AES-256-GCM encrypted with an Android Keystore
key and excluded from backups. Logs redact JWTs/bearer tokens; HTTP logging is debug-only.

## Backend (Supabase)

* **Auth** — email/password; `handle_new_user` trigger creates `profiles`.
* **PostgreSQL** — UUID keys, FKs with cascades, enums, check constraints, `updated_at` triggers.
  Every table has RLS: rows are visible/editable only where `owner_id = auth.uid()`; child
  inserts must reference an asset the caller owns (`owns_asset()`).
* **Storage** — private buckets `asset-images`, `inspection-media`, `reports`; first path
  segment must equal the caller's uid. Clients read via 1-hour signed URLs.
* **Edge Functions** — dependency-free Deno code calling Supabase REST with the **caller's JWT**
  (RLS applies) and the service role only for `ai_messages`/`ai_usage` writes, with `owner_id`
  taken from the verified JWT.

```
Android ──JWT──► PostgREST / Storage (RLS)
   │
   └─JWT──► Edge Function ──► Groq | Gemini | OpenAI | Claude (keys = function secrets)
                  └─service role──► ai_messages, ai_usage
```

Consistent function envelope: `{ "data": … }` or `{ "error": { "code", "message", "request_id", "details?" } }`.
