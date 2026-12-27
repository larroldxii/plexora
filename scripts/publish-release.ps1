# Publishes the version in app/tauri.conf.json as a release of Plexora's (public) repository
# (larroldxii/plexora), which Plexora checks for updates (core/src/update.rs). The release holds
# the finished APK, the one under the old id (for phones that still have that app: it moves them to the new
# one) and the Windows installer.
#
# Build both first (scripts\build-android.ps1 and cargo tauri build), then:
#   powershell -ExecutionPolicy Bypass -File scripts\publish-release.ps1 -Notes "What's new"
param([string]$Notes = "")

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
$repo = "larroldxii/plexora"
$gh = "C:\Program Files\GitHub CLI\gh.exe"

$ver = (Get-Content (Join-Path $root "app\tauri.conf.json") -Raw | ConvertFrom-Json).version
$apk = Join-Path $root "dist\Plexora-$ver.apk"
$old = Join-Path $root "dist\Plexora-$ver-old-android.apk"
$setup = Get-ChildItem (Join-Path $root "target\release\bundle\nsis") -Filter "*_${ver}_x64-setup.exe" -ErrorAction SilentlyContinue | Select-Object -First 1

if (-not ((Test-Path $apk) -and (Test-Path $old))) { throw "No Android app for ${ver}: run scripts\build-android.ps1 first." }
if (-not $setup) { throw "No Windows installer for ${ver}: run cargo tauri build first." }

# A name without spaces (GitHub would turn them into dots).
$exe = Join-Path $root "dist\Plexora-$ver-windows-setup.exe"
Copy-Item $setup.FullName $exe -Force

if (-not $Notes) { $Notes = "Plexora $ver." }
& $gh release create "v$ver" $apk $old $exe --repo $repo --title "Plexora $ver" --notes $Notes
if ($LASTEXITCODE -ne 0) { throw "Publishing failed." }
Write-Host "Published: https://github.com/$repo/releases/tag/v$ver"
