#!/usr/bin/env bash
# Negative/edge scenarios for the proposed recognition migration (local cluster only).
# Each scenario runs in its own transaction that is rolled back, so the database is unchanged.
# Usage: 96_recognition_preflight_tests.sh <psql args...>   (called by run.sh with WITH_PROPOSED=1)
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
MIG="$(ls "$HERE"/../../../backend/supabase/proposed/*_recognition.sql)"
PSQL=("$@")
fail() { echo "PREFLIGHT TEST FAILED: $*"; exit 1; }

expect_error() { # name, sql-before, expected message fragment
  local out
  out=$("${PSQL[@]}" -v mig="$MIG" 2>&1 <<SQL
begin;
$2
\i :mig
rollback;
SQL
)
  local rc=$?
  [ $rc -ne 0 ] || fail "$1: migration was expected to abort but succeeded"
  grep -q -- "$3" <<<"$out" || fail "$1: expected '$3', got: $out"
  echo "ok - $1 (aborted: $3)"
}

# 1. Existing bucket that is PUBLIC -> abort, bucket untouched.
expect_error "existing public bucket is refused" \
  "insert into storage.buckets (id,name,public,file_size_limit,allowed_mime_types) values ('recognition-images','recognition-images',true,10485760,array['image/jpeg','image/png','image/webp']);" \
  "It was NOT changed"
# 2. Existing bucket with a larger size limit -> abort.
expect_error "existing bucket with other size limit is refused" \
  "insert into storage.buckets (id,name,public,file_size_limit,allowed_mime_types) values ('recognition-images','recognition-images',false,52428800,array['image/jpeg','image/png','image/webp']);" \
  "It was NOT changed"
# 3. Existing bucket that also allows GIF -> abort.
expect_error "existing bucket with extra mime type is refused" \
  "insert into storage.buckets (id,name,public,file_size_limit,allowed_mime_types) values ('recognition-images','recognition-images',false,10485760,array['image/jpeg','image/png','image/webp','image/gif']);" \
  "It was NOT changed"
# 4. Existing bucket with no mime restriction -> abort.
expect_error "existing bucket without mime restriction is refused" \
  "insert into storage.buckets (id,name,public,file_size_limit,allowed_mime_types) values ('recognition-images','recognition-images',false,10485760,null);" \
  "It was NOT changed"
# 5. ai_usage CHECK changed elsewhere -> preflight abort (nothing dropped).
expect_error "unexpected ai_usage_feature_check is refused" \
  "alter table public.ai_usage drop constraint ai_usage_feature_check; alter table public.ai_usage add constraint ai_usage_feature_check check (feature in ('chat','inspection_summary','report','other'));" \
  "differs from the expected definition"
# 6. owns_asset missing -> preflight abort.
expect_error "missing owns_asset is refused" \
  "alter function public.owns_asset(uuid) rename to owns_asset_renamed;" \
  "owns_asset(uuid) is missing"

# 7. Existing bucket with the expected config (mime types in another order) -> accepted, unchanged.
out=$("${PSQL[@]}" -v mig="$MIG" 2>&1 <<SQL
begin;
insert into storage.buckets (id,name,public,file_size_limit,allowed_mime_types)
  values ('recognition-images','Recognition (pre-existing)',false,10485760,array['image/webp','image/jpeg','image/png']);
\i :mig
do \$\$ begin
  if (select name from storage.buckets where id='recognition-images') <> 'Recognition (pre-existing)'
     or (select allowed_mime_types from storage.buckets where id='recognition-images') <> array['image/webp','image/jpeg','image/png']
  then raise exception 'matching pre-existing bucket was modified'; end if;
end \$\$;
rollback;
SQL
) || fail "matching pre-existing bucket: $out"
grep -q "left unchanged" <<<"$out" || fail "matching pre-existing bucket: no notice: $out"
echo "ok - matching pre-existing bucket accepted and left unchanged"

# 8. Nothing leaked from the rolled-back scenarios.
left=$("${PSQL[@]}" -At -c "select count(*) from storage.buckets where id='recognition-images'")
[ "$left" = "0" ] || fail "scenario state leaked into the database"
echo "ok - all preflight scenarios rolled back"
