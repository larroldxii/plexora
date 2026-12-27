# Makes a release in one go:
#   1. checks everything is committed (commit your changes first, with their own message)
#   2. sets the new version in app/tauri.conf.json, app/Cargo.toml and the README
#   3. runs the core tests and the page check (tests/ui), and stops if either fails
#   4. builds the Android app and the Windows installer
#   5. commits and pushes the version change
#   6. publishes both as a release of larroldxii/plexora, where the apps look for updates
#
#   powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -Version 0.3.75 -Notes "What's new"
#
# -NoPublish stops after step 4 (try the builds first, then run scripts\publish-release.ps1).
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Notes = "",
    [switch]$NoPublish
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root
$git = "C:\Program Files\Git\cmd\git.exe"

function Step($text) { Write-Host "`n== $text" -ForegroundColor Cyan }
function Check($what, $code = $LASTEXITCODE) { if ($code -ne 0) { throw "$what failed (exit $code). Nothing was published." } }

if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw "Version should look like 0.3.75" }

Step "Checking everything is committed"
$dirty = & $git status --porcelain
if ($dirty) { throw "There are uncommitted changes. Commit them first:`n$($dirty -join "`n")" }

$old = (Get-Content app\tauri.conf.json -Raw | ConvertFrom-Json).version
if ([version]$Version -le [version]$old) { throw "$Version isn't newer than $old" }

Step "Version $old -> $Version"
$utf8 = New-Object Text.UTF8Encoding($false)
foreach ($f in 'app\tauri.conf.json', 'app\Cargo.toml') {
    $p = Join-Path $root $f
    $t = [IO.File]::ReadAllText($p)
    $n = [regex]::Replace($t, '("version"\s*:\s*"|^version = ")' + [regex]::Escape($old) + '"', { param($m) $m.Groups[1].Value + $Version + '"' }, 'Multiline')
    if ($n -eq $t) { throw "Couldn't find version $old in $f" }
    [IO.File]::WriteAllText($p, $n, $utf8)
}
$readme = Join-Path $root 'README.md'
[IO.File]::WriteAllText($readme, [IO.File]::ReadAllText($readme).Replace("Plexora_${old}_x64-setup.exe", "Plexora_${Version}_x64-setup.exe"), $utf8)

Step "Core tests"
Push-Location core
cargo test --lib
$code = $LASTEXITCODE
Pop-Location
Check "The core tests" $code

Step "Page check"
Push-Location tests\ui
if (-not (Test-Path node_modules)) { npm ci --no-audit --no-fund; Check "Installing the page check" }
node smoke.mjs
$code = $LASTEXITCODE
Pop-Location
Check "The page check" $code

Step "Android build"
powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1
Check "The Android build"
foreach ($f in "dist\Plexora-$Version.apk", "dist\Plexora-$Version-old-android.apk") { if (-not (Test-Path $f)) { throw "The Android build made no $f" } }

Step "Windows build"
cargo tauri build
Check "The Windows build"

if ($NoPublish) {
    Write-Host "`nBuilt $Version (not committed or published). To publish: scripts\publish-release.ps1 -Notes `"...`"" -ForegroundColor Green
    exit 0
}

Step "Commit and push"
& $git add app/tauri.conf.json app/Cargo.toml README.md Cargo.lock
& $git commit -q -m "$Version"
Check "Committing"
& $git push -q origin main
Check "Pushing"

Step "Publish"
powershell -ExecutionPolicy Bypass -File scripts\publish-release.ps1 -Notes $Notes
Check "Publishing"
Write-Host "`nPlexora $Version is out." -ForegroundColor Green
