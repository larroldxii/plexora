# Builds the Android app (an .apk to install on a phone) into dist\.
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1              # phones and tablets (64- and 32-bit ARM)
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1 -Emulator    # + x86_64, for the emulator
# Needs the Android toolchain once: scripts\setup-android.ps1.
#
# The first run makes a signing key in signing\. Keep that folder safe (and private): Android only
# installs an update over the app when it's signed with the same key.

param([switch]$Emulator)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$jdk = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Programs\PlexHub-JDK') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $env:JAVA_HOME -and $jdk) { $env:JAVA_HOME = $jdk.FullName }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not $env:NDK_HOME) {
    $ndk = Get-ChildItem (Join-Path $env:ANDROID_HOME 'ndk') -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
    if ($ndk) { $env:NDK_HOME = $ndk.FullName }
}
if (-not ($env:JAVA_HOME -and (Test-Path $env:ANDROID_HOME) -and $env:NDK_HOME)) {
    throw 'The Android toolchain is missing. Run scripts\setup-android.ps1 first.'
}

# Release signing key, made once.
$signing = Join-Path $root 'signing'
$props = Join-Path $signing 'keystore.properties'
if (-not (Test-Path $props)) {
    New-Item -ItemType Directory -Force $signing | Out-Null
    $chars = [char[]]'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] 24
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $pw = -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
    & (Join-Path $env:JAVA_HOME 'bin\keytool.exe') -genkeypair -keystore (Join-Path $signing 'plexhub-release.jks') `
        -storetype PKCS12 -keyalg RSA -keysize 2048 -validity 10000 -alias plexhub `
        -storepass $pw -keypass $pw -dname 'CN=Plex Hub'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
    Set-Content -Path $props -Encoding ascii -Value @(
        'storeFile=plexhub-release.jks'
        'keyAlias=plexhub'
        "password=$pw"
    )
    Write-Host "Made a signing key in $signing. Back it up: updates must be signed with it."
}

# arm64 for current phones; armv7 for 32-bit devices (older or budget phones, tablets, car units).
$targets = @('--target', 'aarch64', '--target', 'armv7')
if ($Emulator) { $targets += @('--target', 'x86_64') }
cargo tauri android build --apk @targets
if ($LASTEXITCODE -ne 0) { throw "The Android build failed ($LASTEXITCODE)" }

$version = (Get-Content (Join-Path $root 'app\tauri.conf.json') -Raw | ConvertFrom-Json).version
$apk = Get-ChildItem (Join-Path $root 'app\gen\android\app\build\outputs\apk') -Recurse -Filter '*-release.apk' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $apk) { throw 'No APK was produced.' }
New-Item -ItemType Directory -Force (Join-Path $root 'dist') | Out-Null
$out = Join-Path $root "dist\PlexHub-$version-android.apk"
Copy-Item $apk.FullName $out -Force
Write-Host ''
Write-Host "Android app: $out"
