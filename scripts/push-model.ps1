# Push a quantised model file to the phone where the AI bench can find it.
# Usage: .\scripts\push-model.ps1 -Model C:\models\gemma3-1b-it-int4.task
param([Parameter(Mandatory = $true)][string]$Model)

$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

$dest = '/sdcard/Android/data/com.psl.lab/files/models/'
& $adb shell mkdir -p $dest
& $adb push $Model $dest
if ($LASTEXITCODE -ne 0) {
    # Some phones block shell writes into Android/data; fall back to the MediaPipe default location.
    & $adb shell mkdir -p /data/local/tmp/llm
    & $adb push $Model /data/local/tmp/llm/
    & $adb shell chmod -R 755 /data/local/tmp/llm
}
Write-Host "Pushed $(Split-Path -Leaf $Model). In the app: AI bench → Refresh → Load."
