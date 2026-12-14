# Publishes the version in app/tauri.conf.json as a release of the public downloads repository
# (larroldxii/plexora-releases), which Plexora checks for updates (core/src/update.rs). Only the
# finished APK and Windows installer go there, never the code.
#
# Build both first (scripts\build-android.ps1 and cargo tauri build), then:
#   powershell -ExecutionPolicy Bypass -File scripts\publish-release.ps1 -Notes "What's new"
param([string]$Notes = "")

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
$repo = "larroldxii/plexora-releases"
$gh = "C:\Program Files\GitHub CLI\gh.exe"

$ver = (Get-Content (Join-Path $root "app\tauri.conf.json") -Raw | ConvertFrom-Json).version
$apk = Join-Path $root "dist\Plexora-$ver-android.apk"
$setup = Get-ChildItem (Join-Path $root "target\release\bundle\nsis") -Filter "*_${ver}_x64-setup.exe" -ErrorAction SilentlyContinue | Select-Object -First 1

if (-not (Test-Path $apk)) { throw "No Android app for ${ver}: run scripts\build-android.ps1 first." }
if (-not $setup) { throw "No Windows installer for ${ver}: run cargo tauri build first." }

# A name without spaces (GitHub would turn them into dots).
$exe = Join-Path $root "dist\Plexora-$ver-windows-setup.exe"
Copy-Item $setup.FullName $exe -Force

if (-not $Notes) { $Notes = "Plexora $ver." }
& $gh release create "v$ver" $apk $exe --repo $repo --title "Plexora $ver" --notes $Notes
if ($LASTEXITCODE -ne 0) { throw "Publishing failed." }
Write-Host "Published: https://github.com/$repo/releases/tag/v$ver"
