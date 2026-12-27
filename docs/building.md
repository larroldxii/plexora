# Building Plexora

The Windows app is Rust with [Tauri](https://tauri.app) and a plain HTML/CSS/JS interface. The Android app is Kotlin with Jetpack Compose.

## Project layout

```
core/        Rust engine: library scan (lofty), tags, art, organize, import, MusicBrainz,
             Plex API, the library browsed in Plex (plexlib.rs), lyrics (lyrics.rs),
             device detection, sync + ffmpeg conversion, the audio player
app/         The Windows app's Tauri shell: commands/events for the UI (src/lib.rs), window config, icons
android/     The Android app, in Kotlin
ui/          The Windows app's interface (HTML/CSS/JS, no build step). Its code is in
             ui/js, in parts by area that index.html loads in order (01-base … 16-friends)
scripts/     setup-android.ps1 (toolchain), build-android.ps1 (the .apk), release.ps1
tests/ui/    The page check: opens the Windows interface with sample music in a browser
docs/        The guide, this page and the screenshots
```

## Tests

```
cargo test -p plexora-core --lib              # the Rust engine
cd tests/ui && npm ci && node smoke.mjs       # the page check (uses Microsoft Edge)
cd android && ./gradlew :core:test :app:testDebugUnitTest   # the Android app
```

GitHub runs all three on every push.

## Windows

1. **Install Rust.** Get `rustup-init.exe` from https://rustup.rs and take the default (MSVC) toolchain. If it asks for the Visual Studio C++ Build Tools, install the "Desktop development with C++" workload.
2. **Install ffmpeg.** Only conversions need it.
   ```
   winget install Gyan.FFmpeg
   ```
3. **Install the Tauri CLI.** This is needed once, for building the installer.
   ```
   cargo install tauri-cli --version "^2" --locked
   ```
4. **Build.** Open a terminal in the repository's main folder:
   ```
   cargo tauri build
   ```
   The installer appears in `target\release\bundle\nsis\Plexora_<version>_x64-setup.exe`, and the app itself is `target\release\Plexora.exe`.
   To just run it while trying things out: `cargo tauri dev`.
   Without the CLI, `cargo build --release` gives you `target\release\plexora-app.exe`.

The first build downloads and compiles the dependencies, which takes a few minutes. Later builds are fast.

The installer updates an existing Plexora in place and keeps its settings. Up to 0.5.0 the app's ID was `com.musichub.desktop`. It's `com.plexora.desktop` now, and the first start gives the settings folder that name too (`core/src/newid.rs`). Plexora was called Plex Hub before 0.3.73: its installer puts Plexora beside an old Plex Hub rather than over it, with the same settings. Uninstall Plex Hub afterwards (Settings → Apps), leaving "Delete the application data" unticked.

## Android

1. **Install the Android toolchain once.** This needs no admin rights and downloads a JDK and the Android SDK into `%LOCALAPPDATA%`. Running it accepts the Android SDK licence.
   ```
   powershell -ExecutionPolicy Bypass -File scripts\setup-android.ps1
   ```
2. **Build the app.**
   ```
   powershell -ExecutionPolicy Bypass -File scripts\build-android.ps1
   ```
   The app appears in `dist\Plexora-<version>.apk`. Beside it is `Plexora-<version>-old-android.apk`, the same app under its old ID (below).

The first build makes a signing key in `signing\`. **Back up that folder and keep it private.** Android only installs an update over the app when it's signed with the same key. Without the key you'd have to uninstall, and lose the app's settings, before installing a new version.

The Android app is in `android/`: `android/core` talks to Plex and keeps the library, playlists, lyrics and queue, and `android/app` is the player and the screens. Its version is the one in `app/tauri.conf.json`.

```
cd android
./gradlew :core:test :app:testDebugUnitTest   # its tests (add -Pscreenshots=DIR to save pictures of the screens)
./gradlew :app:assembleRelease                # "Plexora Kotlin", to try changes beside the real one (com.plexora.app.kotlin)
```

**The app's ID** is `com.plexora.app`. Up to 0.5.0 it was `com.musichub.app`, and Android takes a new ID for another app. So each release also has the app under the old ID. Phones with the old one update to that, and it offers the new one, which copies the sign-in, looks, Wishlist and downloads from it at its first start (`Move.kt`). Both have to be signed with the same key.

The app under the old ID also installs over the Android app that was made with Tauri (up to 0.4.60), and takes over its settings, sign-ins and downloads at the first start (`OldApp.kt`).

## Releasing

```
powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -Version X.Y.Z -Notes "What's new"
```

It runs the core tests and the page check, builds both apps, pushes the new version number to `main` and publishes the release, where the apps look for updates. `-NoPublish` stops after the builds. It needs the signing key in `signing\`.
