# TwinView 2.0 - apply database migrations + seed to the HOSTED Supabase project.
# Run from PowerShell:  cd C:\Users\Vibha\AndroidStudioProjects\TwinView-2.0 ; .\scripts\supabase_db_setup.ps1
#
# Targets the cloud project only. Supabase CLI v3 commands default to the LOCAL database
# (127.0.0.1:54322); every database command below therefore passes --remote=<project ref>,
# which pins the exact cloud project (a bare --remote would mean "whatever is linked").
# No command here starts Docker or touches the local stack.
#
# Safe by design: it links ONLY to the expected project, shows the remote migration status and a
# remote dry run, and writes nothing until you type the project ref. Nothing is deleted; all
# migrations are additive. Requires a Supabase CLI that supports --remote (v3+); an older CLI
# stops with "unknown flag: --remote" before anything is applied.
$ErrorActionPreference = "Stop"
$ExpectedRef = "jzhrjnzvwnkufkmzhigq"
$Remote = "--remote=$ExpectedRef"
Set-Location (Join-Path $PSScriptRoot "..\backend")

# Runs a Supabase CLI command and stops the script if it fails (native exit codes do not
# trigger $ErrorActionPreference, so each call is checked explicitly). Arguments are passed as
# quoted strings so PowerShell never mistakes "--flag" tokens for its own parameters.
function Invoke-Supabase {
    $cliArgs = @($args)
    Write-Host "> supabase $($cliArgs -join ' ')" -ForegroundColor DarkGray
    & supabase @cliArgs
    if ($LASTEXITCODE -ne 0) {
        throw "supabase $($cliArgs -join ' ') failed with exit code $LASTEXITCODE. Nothing further was run."
    }
}

if (-not (Get-Command supabase -ErrorAction SilentlyContinue)) {
    Write-Error "Supabase CLI not found. Install: scoop install supabase  (or: npm i -g supabase)"
}
Invoke-Supabase '--version'

Write-Host "`n== 1. Linking to $ExpectedRef (you will be asked for the DATABASE password) ==" -ForegroundColor Cyan
Invoke-Supabase 'link' '--project-ref' $ExpectedRef
$linked = (Get-Content "supabase\.temp\project-ref" -ErrorAction SilentlyContinue).Trim()
if ($linked -ne $ExpectedRef) { Write-Error "Linked project is '$linked', expected '$ExpectedRef'. Stopping." }
Write-Host "Linked project confirmed: $linked" -ForegroundColor Green

Write-Host "`n== 2. Migration status on the CLOUD project $ExpectedRef (Local files vs Remote history) ==" -ForegroundColor Cyan
Invoke-Supabase 'migration' 'list' $Remote

Write-Host "`n== 3. Dry run on the CLOUD project: what WOULD be applied (migrations + seed) ==" -ForegroundColor Cyan
Invoke-Supabase 'db' 'push' $Remote '--dry-run' '--include-seed'

$answer = Read-Host "`nType the project ref ($ExpectedRef) to apply these migrations + seed to the CLOUD project, or anything else to stop"
if ($answer -ne $ExpectedRef) { Write-Host "Stopped. Nothing was applied."; exit 0 }

Write-Host "`n== 4. Applying migrations + seed to the CLOUD project $ExpectedRef ==" -ForegroundColor Cyan
Invoke-Supabase 'db' 'push' $Remote '--include-seed'

Write-Host "`n== 5. Migration status after push (CLOUD) ==" -ForegroundColor Cyan
Invoke-Supabase 'migration' 'list' $Remote
Write-Host "`nDone. Next: reopen Dashboard / Assets / Reports in the app." -ForegroundColor Green
