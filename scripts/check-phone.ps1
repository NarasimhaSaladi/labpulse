# Check what is installed on the USB-connected phone: app version, signing, model files and their SHA-256.
# Usage: .\scripts\check-phone.ps1            (fast: sizes only)
#        .\scripts\check-phone.ps1 -Hash      (also hashes every model on the phone; ~10 s per GB)
param([switch]$Hash)

$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

$devices = (& $adb devices) -match "`tdevice$"
if (-not $devices) { throw "No phone found. Plug in USB, allow USB debugging, then run 'adb devices'." }
Write-Host "Phone: $(& $adb shell getprop ro.product.manufacturer) $(& $adb shell getprop ro.product.model), Android $(& $adb shell getprop ro.build.version.release), ABI $(& $adb shell getprop ro.product.cpu.abi)"

$pkg = & $adb shell dumpsys package com.psl.lab
$ver = ($pkg | Select-String 'versionName=(\S+)').Matches | Select -First 1
$code = ($pkg | Select-String 'versionCode=(\d+)').Matches | Select -First 1
if ($ver) { Write-Host "✓ LabPulse installed: version $($ver.Groups[1].Value) (code $($code.Groups[1].Value))" }
else { Write-Host "✗ LabPulse is not installed" -ForegroundColor Yellow }

# Expected models (file → size, sha) from the bundled list; a pushed override wins, as in the app.
$repo = Split-Path -Parent $PSScriptRoot
$cfg = Get-Content (Join-Path $repo 'app\src\main\assets\models.json') -Raw | ConvertFrom-Json
$expected = @{}
foreach ($m in $cfg.models) { $expected[$m.file] = $m }

$found = 0
foreach ($dir in '/sdcard/Android/data/com.psl.lab/files/models', '/data/local/tmp/llm') {
    $lines = & $adb shell "ls -l $dir 2>/dev/null"
    foreach ($l in $lines) {
        $parts = ($l -split '\s+')
        if ($parts.Count -lt 8 -or $l.StartsWith('total')) { continue }
        $name = $parts[-1]; $size = [long]$parts[4]
        if ($name -match '\.ok$') { continue }
        $found++
        $e = $expected[$name]
        $status = if ($name -like '*.part') { '⏸ partial download' }
                  elseif (-not $e) { '• not in models.json' }
                  elseif ($e.bytes -and [long]$e.bytes -ne $size) { "⚠ wrong size (expected $($e.bytes))" }
                  else { '☑ size OK' }
        if ($Hash -and $e -and $e.sha256 -and $status -eq '☑ size OK') {
            $sha = ((& $adb shell "sha256sum '$dir/$name'") -split '\s+')[0]
            $status = if ($sha -eq $e.sha256) { '✅ SHA-256 matches' } else { "❌ SHA-256 MISMATCH ($sha)" }
        }
        Write-Host ("  {0,-55} {1,8:N0} MB  {2}" -f "$dir/$name", ($size / 1MB), $status)
    }
}
if ($found -eq 0) { Write-Host "✗ No model files on the phone yet. Download in the app (AI bench) or run scripts\push-model.ps1" -ForegroundColor Yellow }
$free = (& $adb shell df -h /sdcard | Select -Last 1)
Write-Host "Storage (/sdcard): $free"
