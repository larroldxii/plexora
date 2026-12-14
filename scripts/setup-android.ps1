# One-time setup of what building the Android app needs: a JDK, the Android SDK + NDK, and the
# Rust Android targets. Nothing needs admin rights; everything goes under %LOCALAPPDATA%.
#   powershell -ExecutionPolicy Bypass -File scripts\setup-android.ps1
# Running it again skips whatever is already installed.

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Invoke-WebRequest is very slow with the progress bar

$jdkRoot = Join-Path $env:LOCALAPPDATA 'Programs\PlexHub-JDK'
$sdk     = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$ndkVer  = '27.2.12479018'
$tmp     = Join-Path $env:TEMP 'plexhub-android-setup'
New-Item -ItemType Directory -Force $tmp | Out-Null

function Get-Zip($url, $name) {
    $zip = Join-Path $tmp $name
    if (-not (Test-Path $zip)) {
        Write-Host "Downloading $url"
        Invoke-WebRequest -Uri $url -OutFile "$zip.part" -UseBasicParsing
        Move-Item "$zip.part" $zip
    }
    $zip
}

# 1. JDK 17 (Gradle and the Android build tools run on it).
$java = Get-ChildItem $jdkRoot -Filter java.exe -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $java) {
    $zip = Get-Zip 'https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip' 'jdk17.zip'
    New-Item -ItemType Directory -Force $jdkRoot | Out-Null
    Expand-Archive $zip -DestinationPath $jdkRoot -Force
    $java = Get-ChildItem $jdkRoot -Filter java.exe -Recurse | Select-Object -First 1
}
$env:JAVA_HOME = $java.Directory.Parent.FullName
Write-Host "JDK: $env:JAVA_HOME"

# 2. Android command-line tools (sdkmanager).
$sdkmanager = Join-Path $sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
if (-not (Test-Path $sdkmanager)) {
    $zip = Get-Zip 'https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip' 'cmdline-tools.zip'
    $x = Join-Path $tmp 'cmdline-tools-x'
    if (Test-Path $x) { Remove-Item -Recurse -Force $x }
    Expand-Archive $zip -DestinationPath $x -Force
    New-Item -ItemType Directory -Force (Join-Path $sdk 'cmdline-tools') | Out-Null
    $dest = Join-Path $sdk 'cmdline-tools\latest'
    if (Test-Path $dest) { Remove-Item -Recurse -Force $dest }
    Move-Item (Join-Path $x 'cmdline-tools') $dest
}

# 3. SDK packages. Installing them means accepting the Android SDK licence terms.
$env:ANDROID_HOME = $sdk
# (sdkmanager.bat only sees the answers through cmd's < redirect, not a PowerShell pipe.)
$yes = Join-Path $tmp 'yes.txt'
Set-Content -Path $yes -Value (@('y') * 40) -Encoding ascii
cmd /c "`"$sdkmanager`" --sdk_root=`"$sdk`" --licenses < `"$yes`"" | Out-Null
cmd /c "`"$sdkmanager`" --sdk_root=`"$sdk`" --install platform-tools platforms;android-36 build-tools;35.0.0 ndk;$ndkVer < `"$yes`"" | Select-String -NotMatch '^\s*\[=*\s*\]' | Select-Object -Last 5
if (-not (Test-Path (Join-Path $sdk "ndk\$ndkVer\source.properties"))) { throw 'The NDK did not install (see the sdkmanager output above).' }
if (-not (Test-Path (Join-Path $sdk 'platform-tools\adb.exe'))) { throw 'platform-tools did not install.' }

# 4. Rust targets for phones (64- and 32-bit ARM) and the emulator (x86_64).
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

Write-Host ''
Write-Host 'Android toolchain ready:'
Write-Host "  JAVA_HOME    = $env:JAVA_HOME"
Write-Host "  ANDROID_HOME = $sdk"
Write-Host "  NDK_HOME     = $(Join-Path $sdk "ndk\$ndkVer")"
