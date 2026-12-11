# TwinView 2.0

Industrial asset management and digital-twin app: asset register, inspections, maintenance,
reports and an AI assistant. Android (Kotlin, MVVM + clean layers) on a Supabase-only backend
(Auth, PostgreSQL + RLS, Storage, Edge Functions) with Groq / OpenAI / Gemini / Claude behind a
server-side router. Independent of TwinView 1.x — no Firebase, no DINOv2, no shared backend.

```
TwinView-2.0/
├── android/                 Android Studio project (open THIS folder in Android Studio)
│   └── app/src/main/java/com/twinview/app/
│       ├── core/            config, DI container, logging, network, keystore session store
│       ├── domain/          models, repository interfaces, validation, use cases (pure Kotlin)
│       ├── data/            Retrofit APIs, DTOs, mappers, session/token refresh, repositories
│       └── ui/              auth, dashboard, assets, inspection, maintenance, assistant, reports, settings
├── backend/supabase/
│   ├── config.toml          Supabase CLI config
│   ├── migrations/          versioned SQL (schema, RLS, storage, RPCs)
│   ├── seed/seed.sql        reference data (asset categories)
│   └── functions/           Edge Functions: ai-chat, ai-providers, inspection-summary, generate-report
├── ai/                      AI design notes + eval cases
├── docs/                    architecture, schema, setup, dependencies, UI migration, remaining tasks
├── tests/backend/           SQL/RLS tests and Edge Function tests
└── scripts/                 validation + test runners, demo data
```

Start with **docs/SETUP.md**. Status of this phase: **docs/REMAINING_TASKS.md**.
