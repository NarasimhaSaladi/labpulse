# Run the on-device tests (app smoke, real HTTPS download/resume/verify, real model inference)
# on the USB phone or a running emulator.
# Usage: .\scripts\device-test.ps1                       (phone, arm64)
#        .\scripts\device-test.ps1 -Emulator             (x86_64 emulator build)
#        .\scripts\device-test.ps1 -Model C:\models\Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm
#            pushes the model first so ModelInferenceTest really loads it and generates text
param([string]$Model, [switch]$Emulator)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
if ($Model) { & (Join-Path $PSScriptRoot 'push-model.ps1') -Model $Model }
$abis = if ($Emulator) { 'x86_64' } else { 'arm64-v8a' }
$gradleArgs = @('connectedDebugAndroidTest', "-Plabpulse.abis=$abis")
if ($Model) { $gradleArgs += "-Pandroid.testInstrumentationRunnerArguments.model=$(Split-Path -Leaf $Model)" }
Push-Location $repo
try {
    & .\gradlew.bat @gradleArgs
    $code = $LASTEXITCODE
} finally { Pop-Location }
Write-Host "Report: $repo\app\build\reports\androidTests\connected\debug\index.html"
Write-Host "Model timings: adb logcat -d -s LabPulseE2E"
exit $code
