# Push a custom model list to the phone. It replaces the built-in app/src/main/assets/models.json without a rebuild.
# Usage: .\scripts\push-config.ps1 [-Config .\my-models.json]     (-Remove goes back to the built-in list)
param([string]$Config = "$PSScriptRoot\..\app\src\main\assets\models.json", [switch]$Remove)

$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

$dest = '/sdcard/Android/data/com.psl.lab/files/models.json'
if ($Remove) {
    & $adb shell rm -f $dest
    Write-Host "Removed the override. In the app: AI bench → Refresh to use the built-in list."
    return
}
Get-Content -Raw $Config | ConvertFrom-Json | Out-Null   # fail early on broken JSON
& $adb shell mkdir -p /sdcard/Android/data/com.psl.lab/files
& $adb push $Config $dest
Write-Host "Pushed $(Split-Path -Leaf $Config). In the app: AI bench → Refresh. Invalid entries are reported on screen and the built-in list is used."
