# Pull recorded sensor traces and the AI bench log from the phone to .\pulled\
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }
$out = Join-Path $root 'pulled'
New-Item -ItemType Directory -Force $out | Out-Null
& $adb pull /sdcard/Android/data/com.psl.lab/files/traces $out
& $adb pull /sdcard/Android/data/com.psl.lab/files/bench_log.csv $out
Write-Host "Saved to $out"
