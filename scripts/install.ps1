# One-command build + install over adb (optionally pushes a model file too).
# Usage:  .\scripts\install.ps1                       # build debug APK and install
#         .\scripts\install.ps1 -Model C:\models\gemma3-1b-it-int4.task
param([string]$Model)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

Push-Location $root
try {
    & .\gradlew.bat --quiet assembleDebug
    if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
    & $adb install -r -g 'app\build\outputs\apk\debug\app-debug.apk'
    if ($LASTEXITCODE -ne 0) { throw 'adb install failed (is USB debugging on and the phone authorised?)' }
    if ($Model) { & (Join-Path $PSScriptRoot 'push-model.ps1') -Model $Model }
    & $adb shell am start -n com.psl.lab/.MainActivity | Out-Null
    Write-Host 'Installed and launched Pocket Science Lab.'
} finally { Pop-Location }
