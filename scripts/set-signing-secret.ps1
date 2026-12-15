# One-time: store this laptop's debug signing key as a GitHub secret, so CI-built APKs and
# laptop-built (adb) APKs share one signature and phones can update without uninstalling.
# Run inside the repo folder after `gh auth login` and pushing the repo.
$ErrorActionPreference = 'Stop'
$ks = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $ks)) { throw "No $ks yet. Build once locally (.\gradlew.bat assembleDebug) to create it." }
$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($ks))
$b64 | gh secret set DEBUG_KEYSTORE_BASE64
if ($LASTEXITCODE -ne 0) { throw 'gh secret set failed (run gh auth login, and run this inside the repo folder).' }
Write-Host 'Secret DEBUG_KEYSTORE_BASE64 set. Next CI build will use the same key as this laptop.'
