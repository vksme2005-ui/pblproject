#!/usr/bin/env bash
# Type-checks, lints and tests the Edge Functions. Requires Deno 2.x. No network needed.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
FN="$HERE/../../../backend/supabase/functions"
DENO="${DENO:-deno}"
(cd "$FN" && "$DENO" check ai-chat/index.ts ai-providers/index.ts inspection-summary/index.ts generate-report/index.ts machine-recognition/index.ts && "$DENO" lint)
"$DENO" test --quiet "$HERE"
