# TwinView 2.0 - deploy Edge Functions (and optionally upload their secrets).
#
# The Supabase project lives in backend\supabase, NOT in the repository root. Every CLI call below
# passes --workdir backend so it works no matter which folder you run it from.
#
# Examples (from C:\Users\Vibha\AndroidStudioProjects\TwinView-2.0):
#   .\scripts\deploy_functions.ps1 -Functions ai-chat -SkipSecrets     # redeploy one function only
#   .\scripts\deploy_functions.ps1                                     # upload secrets + deploy all four
#
# Reads AI keys from backend\supabase\functions\.env (git-ignored). Keys are never printed.
# verify_jwt = true for every function comes from backend\supabase\config.toml.
param(
    [ValidateSet("ai-chat", "ai-providers", "inspection-summary", "generate-report")]
    [string[]]$Functions = @("ai-chat", "ai-providers", "inspection-summary", "generate-report"),
    [switch]$SkipSecrets
)
$ErrorActionPreference = "Stop"
$ExpectedRef = "jzhrjnzvwnkufkmzhigq"
$BackendDir = (Resolve-Path (Join-Path $PSScriptRoot "..\backend")).Path
Set-Location $BackendDir

# The CLI must see backend\supabase\config.toml and each function's entrypoint.
if (-not (Test-Path "supabase\config.toml")) { Write-Error "supabase\config.toml not found under $BackendDir." }
foreach ($f in $Functions) {
    if (-not (Test-Path "supabase\functions\$f\index.ts")) { Write-Error "Entrypoint missing: supabase\functions\$f\index.ts" }
    if (-not (Select-String -Path "supabase\config.toml" -Pattern "^\[functions\.$f\]" -Quiet)) {
        Write-Error "[functions.$f] (verify_jwt) is missing from supabase\config.toml."
    }
}

$linked = (Get-Content "supabase\.temp\project-ref" -ErrorAction SilentlyContinue)
if ($linked) { $linked = $linked.Trim() }
if ($linked -ne $ExpectedRef) { Write-Error "backend\supabase is not linked to $ExpectedRef (found '$linked'). Run scripts\supabase_db_setup.ps1 first." }

$envFile = "supabase\functions\.env"
if (-not $SkipSecrets) {
    if (-not (Test-Path $envFile)) { Write-Error "$envFile not found. Copy .env.example to .env and add at least one provider key." }
    $keys = Get-Content $envFile | Where-Object { $_ -match '^(GROQ|OPENAI|GEMINI|ANTHROPIC)_API_KEY=\S+' } |
            ForEach-Object { ($_ -split '=')[0] }
    if ($keys.Count -eq 0) { Write-Error "No provider key filled in $envFile (GROQ/OPENAI/GEMINI/ANTHROPIC_API_KEY)." }
    Write-Host "Provider keys present (values hidden): $($keys -join ', ')" -ForegroundColor Green
}

Write-Host "Project:   $ExpectedRef"
Write-Host "Workdir:   $BackendDir"
Write-Host "Functions: $($Functions -join ', ')"
Write-Host "Secrets:   $(if ($SkipSecrets) { 'NOT changed' } else { "uploaded from $envFile" })"
$answer = Read-Host "Type the project ref ($ExpectedRef) to continue"
if ($answer -ne $ExpectedRef) { Write-Host "Stopped. Nothing was deployed."; exit 0 }

if (-not $SkipSecrets) {
    supabase secrets set --env-file $envFile --project-ref $ExpectedRef --workdir $BackendDir
    if ($LASTEXITCODE -ne 0) { Write-Error "secrets set failed (exit $LASTEXITCODE)." }
    supabase secrets list --project-ref $ExpectedRef --workdir $BackendDir   # names + digests only, never values
}
supabase functions deploy @Functions --project-ref $ExpectedRef --workdir $BackendDir
if ($LASTEXITCODE -ne 0) { Write-Error "functions deploy failed (exit $LASTEXITCODE)." }
supabase functions list --project-ref $ExpectedRef --workdir $BackendDir
