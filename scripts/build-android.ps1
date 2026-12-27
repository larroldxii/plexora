# Builds the Android app (an .apk to install on a phone) into dist\, twice: Plexora-<version>.apk, and
# Plexora-<version>-old-android.apk, the same app under the id it had up to 0.5 (android/app/build.gradle.kts).
#   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1
# Needs the Android toolchain once: scripts\setup-android.ps1.
#
# The first run makes a signing key in signing\. Keep that folder safe (and private): Android only
# installs an update over the app when it's signed with the same key.

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$jdk = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Programs\PlexHub-JDK') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $env:JAVA_HOME -and $jdk) { $env:JAVA_HOME = $jdk.FullName }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not ($env:JAVA_HOME -and (Test-Path $env:ANDROID_HOME))) {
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
        -storepass $pw -keypass $pw -dname 'CN=Plexora'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
    Set-Content -Path $props -Encoding ascii -Value @(
        'storeFile=plexhub-release.jks'
        'keyAlias=plexhub'
        "password=$pw"
    )
    Write-Host "Made a signing key in $signing. Back it up: updates must be signed with it."
}

$version = (Get-Content (Join-Path $root 'app\tauri.conf.json') -Raw | ConvertFrom-Json).version
New-Item -ItemType Directory -Force (Join-Path $root 'dist') | Out-Null
$made = Join-Path $root 'android\app\build\outputs\apk\release\app-release.apk'
foreach ($app in @(@('plexora.real', "Plexora-$version.apk"), @('plexora.old', "Plexora-$version-old-android.apk"))) {
    if (Test-Path $made) { Remove-Item $made }
    Push-Location (Join-Path $root 'android')
    try {
        .\gradlew.bat ':app:assembleRelease' "-P$($app[0])=1" --console=plain
        if ($LASTEXITCODE -ne 0) { throw "The Android build failed ($LASTEXITCODE)" }
    } finally { Pop-Location }
    if (-not (Test-Path $made)) { throw 'No APK was produced.' }
    $out = Join-Path $root "dist\$($app[1])"
    Copy-Item $made $out -Force
    Write-Host ''
    Write-Host "Android app: $out"
}
