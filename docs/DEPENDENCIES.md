# Dependencies

## Android (`android/gradle/libs.versions.toml`)
| Library | Version | Why |
|---|---|---|
| Android Gradle Plugin (built-in Kotlin) | 9.4.1 | same toolchain as TwinView 1.x (already installed) |
| AndroidX core-ktx / appcompat / activity / fragment | 1.19.0 / 1.8.0 / 1.13.0 / 1.8.6 | platform basics |
| Material Components | 1.14.0 | Material 3 widgets, dark theme |
| ConstraintLayout / RecyclerView / SwipeRefreshLayout | 2.2.2 / 1.4.0 / 1.1.0 | layouts, lists, pull-to-refresh |
| Lifecycle (ViewModel, runtime) | 2.9.0 | MVVM, `repeatOnLifecycle` |
| Navigation (fragment, ui) | 2.9.0 | nav graphs, bottom nav, toolbar |
| kotlinx-coroutines-android | 1.10.2 | async work |
| Retrofit + converter-gson | 2.11.0 | Supabase REST/Auth/Storage/Functions |
| OkHttp + logging-interceptor | 4.12.0 | interceptors, authenticator, debug logging (redacted) |
| Gson | 2.11.0 | JSON |
| Coil | 2.7.0 | loading signed image URLs |
| Test: JUnit 4.13.2, coroutines-test 1.10.2, MockWebServer 4.12.0, AndroidX test | | |

Not used by design: Firebase, Supabase-kt (avoids extra Ktor/serialization plugin versions), Hilt/KSP (see ARCHITECTURE), DINOv2/ONNX/OpenCV.

## Backend
* Supabase CLI ≥ 2.x, PostgreSQL 17 (hosted), Deno 2 (Edge runtime).
* Edge Functions have **no third-party imports** — plain `fetch` to Supabase REST and provider APIs.

## Tooling used for verification
Python 3, Deno 2.x, PostgreSQL 16 binaries, Kotlin 2.0 compiler + JUnit from a Gradle 8.14 distribution.
