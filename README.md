# Plexora

A music player and library manager for **Plex**, on **Windows and Android**. It plays your Plex music library with gapless playback, smooth fades, volume levelling, synced lyrics and visualizers. It manages your playlists and can cast to Plexamp and Plex apps. On Windows it also looks after the music files themselves: tags, covers, imports, and syncing to iPods, Walkmans and other players.

<p>
  <img src="docs/screenshots/desktop-album.png" alt="An album's page in Plexora on Windows" width="64%">
  <img src="docs/screenshots/phone-player.png" alt="The full-screen player on a phone" width="22%">
</p>

**[Download the newest version](https://github.com/larroldxii/plexora/releases/latest)**: `Plexora-….apk` for Android (the one without `old` in its name), `Plexora-…-windows-setup.exe` for Windows. You need a Plex Media Server with a music library. After that, Plexora tells you when a new version is out and updates from inside the app (Settings → Updates).

On Android, opening the APK may first ask you to allow installing apps from your browser or file manager. Plexora isn't on the Play Store.

<details>
<summary>More screenshots</summary>

<img src="docs/screenshots/desktop-home.png" alt="Home on Windows" width="64%"> <img src="docs/screenshots/phone-home.png" alt="Home on a phone" width="22%">

The covers in these screenshots are placeholders.
</details>

The Windows app is written in Rust with [Tauri](https://tauri.app), the Android app in Kotlin with Jetpack Compose. Plexora is free and open source under the [MIT License](LICENSE).

## Windows and Android

Two apps with the same pages and features. A phone can't open the NAS share, so the Android app works through Plex alone.

| | Windows | Android |
|---|---|---|
| Library (albums, artists, tracks) | From the library folder on the NAS, or from Plex when no folder is set | From Plex |
| Playback: gapless, sweet fades, Guest DJ, queue, history, ratings, related songs | ✓ | ✓ with lock-screen, notification and headset controls, and it keeps playing with the screen off |
| Lyrics in the full-screen player, lit line by line when they're synced | ✓ (also from the songs' tags) | ✓ |
| Customize: accent colour, background, the full-screen player's buttons and tabs, Home, the menu, cover size, start page | ✓ | ✓ |
| Colours of your own for each part (background, menu, player, bottom bar, cards, text, accent) and saved looks | ✓ | ✓ |
| Wide layout: the menu with your playlists, the page, and a panel with the song playing and what's next, all movable, in colours of your own, saved as looks | ✓ | |
| Plex playlists: play, reorder, rename, new from albums | ✓ (and change covers) | ✓ |
| Copy playlists to Spotify | ✓ (and save as CSV) | ✓ |
| Plex: sign in, scans, empty trash, albums without artwork | ✓ | ✓ |
| Plexamp can cast to it (Settings → Remote control), under a name you give each device | ✓ | ✓ |
| Cast to Plexamp, Plexora on a PC or a Plex app on a TV, and control it from here | ✓ | ✓ |
| Tag editing, MusicBrainz, covers, folder.jpg | ✓ | — |
| Import, Cleanup, Devices (sync to players), audio output choice | ✓ | — |

On a narrow window or a phone the layout adapts. The sidebar slides in from ☰, the player bar becomes a mini player (tap it for the full-screen player, and swipe that down to shrink it back), and menus open from the bottom. Long-press an album, song or playlist entry for its menu. On Android the back button closes what's open, then goes back a page.

Windows also gains the Plex library mode. If no library folder is set (say, on a laptop away from home), the Albums, Artists and Tracks pages show your Plex library instead.

| Page | What it does |
|---|---|
| **Library** | Browse albums from the NAS with cover art. Edit tags and covers, look albums up on MusicBrainz, write Rockbox `folder.jpg`. Filter by lossless, hi-res, missing art and more. |
| **Import** | A drop folder for purchases (Qobuz, Bandcamp, 7digital…) and CD rips. Files get renamed into `Artist/Album/NN - Title` on the NAS and get a `folder.jpg`, then Plex scans the new album. Plex would take that small `folder.jpg` as the album's cover, so once Plex has added the album, Plexora sends it the album's sharpest cover instead. Auto-import is optional. |
| **Devices** | Detects USB players when you plug them in. Pick all music, or chosen artists, albums and Plex playlists. Previews space before syncing. Converts FLAC/hi-res when needed, writes playlists, and on later syncs copies only what changed. |
| **Playback** | Streams from your Plex server: play albums, artists, tracks or Plex playlists, with shuffle, repeat, a queue, likes, and Windows media keys. Plex play counts update as you listen. Pick any output device, such as a Voicemeeter AUX input, from the player or Settings. FLAC (including hi-res), MP3, AAC, Opus and Ogg play as-is; ALAC and WMA are converted to MP3 320 by Plex on the fly. |
| **Plex** | Sign in with Plex and pick your server and music library. Run scans, empty the trash, browse playlists, and refresh albums that have no artwork. Can create Plex playlists from albums you select. |
| **Cleanup** | Finds missing tags, missing art and duplicates. Renames the whole library to your naming pattern (with a preview first) and fills in missing `folder.jpg`. Finds bigger covers online, and **Send covers to Plex** gives Plex each album's sharpest cover (the art in its songs, or its `cover.jpg`) wherever Plex only has the 500 px `folder.jpg`, so covers are sharp in Plexora on a phone and in Plexamp too. |

## Supported devices

| Device | How it works |
|---|---|
| iPod with **Rockbox** | Copied directly. FLAC plays natively. Writes `folder.jpg` at 500×500 and `.m3u8` playlists. There's also a "space saver" profile that converts to MP3 V0. |
| **PSP** | Converted to MP3 320 (or AAC) in `MUSIC/` with 300×300 embedded art. |
| **Sony Walkman** | Two profiles: FLAC models (NW-A/ZX) and MP3/AAC models (NWZ). The player must be in **Mass Storage (MSC)** USB mode. |
| Generic MP3 player | Everything becomes MP3 320 with ID3v2.3 tags. Works on almost anything. |
| **Zune** | Zunes only accept music through Microsoft's Zune software. Add a **Zune export folder** on the Devices page, then point the Zune software at that folder. |
| iPod with **Apple firmware** | Same idea: add an **iTunes export folder** and add it to iTunes / Apple Devices. Or install Rockbox. |
| Anything else | Duplicate any profile in Settings and set the formats, sample-rate limit, folders, art size and playlist style. |

## Build it on Windows

1. **Install Rust.** Get `rustup-init.exe` from https://rustup.rs and take the default (MSVC) toolchain. If it asks for the Visual Studio C++ Build Tools, install the "Desktop development with C++" workload.
2. **Install ffmpeg.** Only conversions need it.
   ```
   winget install Gyan.FFmpeg
   ```
3. **Install the Tauri CLI.** This is needed once, for building the installer.
   ```
   cargo install tauri-cli --version "^2" --locked
   ```
4. **Build.** Open a terminal in this folder (the one with this README):
   ```
   cargo tauri build
   ```
   The installer appears in `target\release\bundle\nsis\Plexora_0.6.0_x64-setup.exe`, and the app itself is `target\release\Plexora.exe`.
   To just run it while trying things out: `cargo tauri dev`.
   Without the CLI, `cargo build --release` gives you `target\release\plexora-app.exe`.

The first build downloads and compiles the dependencies, which takes a few minutes. Later builds are fast.

The installer updates an existing Plexora in place and keeps its settings. Up to 0.5.0 the app's ID was `com.musichub.desktop`. It's `com.plexora.desktop` now, and the first start gives the settings folder that name too (`core/src/newid.rs`). Plexora was called Plex Hub before 0.3.73: its installer puts Plexora beside an old Plex Hub rather than over it, with the same settings. Uninstall Plex Hub afterwards (Settings → Apps), leaving "Delete the application data" unticked.

## Build it for Android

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

The app under the old ID also installs over the Android app that was made with Tauri (up to 0.4.60, `app/gen/android`), and takes over its settings, sign-ins and downloads at the first start (`OldApp.kt`).

## Install it on your phone

1. Copy `Plexora-….apk` to the phone, for example over USB, Google Drive or email to yourself.
2. Open it on the phone. Android asks to allow installing apps from that source (Files, Drive, Gmail…). Allow it, then choose **Install**.
3. To update later, install the new APK over the old one. Settings are kept.

It runs on Android 8 and later, on phones and tablets, both 64-bit and older 32-bit ones such as many Rockchip tablets and car units.

## First run on Android

1. **Plex:** open ☰ → **Plex**, choose *Sign in with Plex* and approve in the browser, then come back. Pick your server (the **Local** address while you're at home) and your music library.
2. **Library:** your albums, artists and songs load from Plex. Long-press for options, or tap an album to open it.
3. **Playback:** the music keeps playing with the screen off. Control it from the lock screen, the notification or your headphones. *Close* on the notification stops it. It pauses for phone calls and picks up again after, pauses when headphones are unplugged or Bluetooth disconnects, and stops when another app starts playing music.

## First run

1. **Library:** choose your Synology music share, either a mapped drive (`M:\`) or `\\DS920\music`. Then scan. The first scan reads every file. Later scans only read what changed. After that, music copied into the share turns up by itself: Plexora looks for changes shortly after it starts, every 5 minutes, and when you switch back to its window (it only lists the folders, a few seconds even for a big library, and scans only when something changed).
2. **Plex:** click *Sign in with Plex* and approve in the browser, then pick your server and music library. The path mapping fills itself in. Check it says something like `/volume1/music` ↔ `\\DS920\music`. This also turns on playback.
3. **Import:** choose a folder on your PC, such as `Music\Import`. Drop albums in, check they show **Ready**, and import.
4. **Devices:** plug in a player, check its device type, choose what to sync, then **Preview** and **Sync now**.

## Good to know

- **The app only deletes files it put on a device.** It keeps a `.plexora-sync.json` list on each device. "Remove music I've unselected" only touches files on that list.
- **Conversions run in parallel and copying runs one file at a time.** Both are fast on flash storage. Converted files are temporary and deleted after copying, so nothing piles up on your PC.
- **Organizing the library moves files.** Plex may treat moved tracks as new, so play counts and ratings on those tracks can reset. The preview warns you before anything moves.
- **Players in MTP mode** (no drive letter in File Explorer) aren't supported. Switch them to Mass Storage/MSC.
- **Updates:** Plexora asks GitHub once a day whether a newer version is out and, when one is, shows a notice with **Download**. Settings → Updates shows the version you have, checks on demand, and turns the daily check off. After an update, the first start shows that version's notes once (also under **What's new** there). Finished versions are published on this repository's [Releases](https://github.com/larroldxii/plexora/releases) page, by `scripts\release.ps1 -Version 0.3.xx -Notes "What's new"` (it tests, builds both and publishes).
- **Diagnostics:** Plexora keeps a short log of what went wrong (`plexora.log` in its data folder, at most 512 KB, with sign-ins taken out). Settings → Diagnostics and storage → **Copy diagnostics** (also on error messages) copies the version, how it's set up (yes or no answers, no addresses or sign-ins) and the recent log, to paste into a message.
- **Your sign-ins are sealed.** The Plex and Spotify sign-ins in `settings.json` are encrypted with a key only Windows (for your user account) or the phone's Android Keystore can use. Copied to another PC or phone, or restored from a backup, the file has no sign-ins and you sign in again. Song links saved for the queue, history and offline playlists hold a stand-in instead of the Plex sign-in.
- **Where lyrics come from:** Plex first, which has `.lrc` (synced) or `.txt` lyrics files saved beside your songs with the same name, and LyricFind's lyrics with Plex Pass. On Windows, lyrics saved in a song's tags count too. When those have none, Plexora looks on [LRCLIB](https://lrclib.net), a free lyrics library, sending it the song's title, artist, album and length. Turn that off in Settings → Ratings and lyrics. The **Lyrics** tab at the bottom of the full-screen player (or **L**) shows them over the cover. Tap a synced line to play from there. On a phone held upright, the title, artist, the buttons beside them and the progress bar fade away as soon as the lyrics show, so the lyrics get more room, with the song's name moving to the top bar; playing or paused; a tap anywhere else brings them back for a few seconds.
- **The wide layout** (Windows, in a window at least 1200 pixels wide): the menu with your playlists down one side, the page across everything between, a panel with the song playing, Up next, its lyrics, related songs and history down the other, and the player right across. **Edit layout** (top right on Home, or Customize › Layout and saved looks) lets you drag the menu, the panel and the player where you want them, reorder the menu's pages and Home's sections, put sections side by side (full width, ⅔, ½ or ⅓), and pick a colour for the background, menu, panel, player bar, cards, text and accent. **Player bar** can be black instead of taking the album's colours. Drag the edge of the menu or panel to make it wider. Undo goes back a step at a time. **Saved looks** keep all of it under a name, to switch between. Turned off on the Customize page, a wide window has the sidebar or bottom bar as a small one does.
- **Customize** (in the menu, above Settings) changes how the app looks and is laid out, live, a section at a time: the accent colour (presets or any colour), the background (dark, black for OLED, dim, or tinted), the full-screen player's colour (from the cover, accent, plain or black), where each of its buttons goes (a round button beside the controls, in the top right corner, in the ⋮ menu, or hidden; some can also be a tab along the bottom, and the format can sit under the progress bar, between the times) and in what order, whether the title and buttons tuck away for lyrics, the sections of Home and their order, which pages the menu lists, album cover size and the start page. It's kept on each device; **Reset all** puts everything back (with Undo).
- **The full-screen player's colour** (what the cover fades into, and the Up next list below): from each album's cover, your accent colour, plain grey or black, set on the Customize page. When the colour taken from a cover doesn't suit an album, tap ⋮ at the end of the full-screen player's buttons while it plays and choose *Background colour*. You can pick another colour from the cover, black or any colour, and it shows straight away. The album keeps that colour (Auto puts it back to the usual one). Very light colours are darkened so the white text stays readable. The panel also changes the usual colour for every album. Choices are kept on each device. The Customize page says how many albums have their own colour and can put them all back.
- **An artist's page** (tap an artist, or *Go to artist*): their photo from Plex runs edge to edge at the top (down the left side on a wide window) and fades into a backdrop in its colour, as the cover does in the full-screen player. The top bar floats over it and turns solid, with the artist's name, once you scroll past. Then their name, genres, how many albums and songs, and the years. Below are Shuffle and Play (all their albums, oldest first) and Plex's biography (*More* shows the rest). Then their five top songs: the ones most listened to everywhere, which Plex knows from Last.fm, or, when Plex doesn't have that, the ones you play and rate most (*Your top songs*). A song on both a single and an album counts once. Tap one to play the five from there; ⋯ (or a long-press) has *Play next*, *Add to queue* and *Go to album*. Their albums are below, newest first. With no photo in Plex, the newest album's cover stands in. On Windows with a library folder, the photo, biography and top songs come from Plex too, by the artist's name.
- **An album's page** (tap an album, or *Go to album*) is laid out the same way, on a backdrop in its cover's colour, or the colour you picked for it in the full-screen player. The cover fades into that backdrop as the artist's photo does, at the same size: across the top on a phone, down the left side on a wider window. Then the title, the artist (tap for their page), genres, year, how many songs, how long and the format. Below are Shuffle, Play and ⋮ (*Play next*, *Add to queue*, *New Plex playlist…*, *Go to artist*), and Plex's review of the album (*More* shows the rest). Then all its songs, under *Disc 1*, *Disc 2*… on an album with several discs. Tap one to play the album from there. ⋯ (or a long-press) has *Play next*, *Add to queue* and *Add to playlist…*. Underneath: when it came out and the label, then the artist's other albums. Back returns to where you were in the list you came from. On Windows the page is laid out like a playlist's instead: the cover with the buttons beside it, then each song with its artist, stars and format. An album of the library folder shows its songs even when Plex is away (Plex is what plays them), and ✎ opens the tag editor (tags, cover, MusicBrainz, `folder.jpg`).
- **In a playlist:** find songs by title, artist or album, and sort them (by title, artist, album or newest added; only how they're listed, Plex keeps your order). ⋮ on a song › *Select* picks several, to add to a playlist, play next, queue or remove. ⋮ at the top › *Find duplicates* shows the songs that are in it more than once and removes the extras. Removing can be undone.
- **Save as a playlist**, in Up next, makes a Plex playlist of the song playing and what's to come.
- **Adding to a playlist:** when the song is in that playlist already, a pop-up says so and the song isn't added a second time. Its style (plain, card with the cover, from the bottom, or a small notice) and look (the artwork's colour, black glass or clear glass) are in Customize › Pop-ups.
- **Changing a cover or photo:** ⋮ › *Change cover…* on an album (or hold it in a list), and the picture button at the top of an artist's page. Pick one Plex already has, one found online (Apple Music, Deezer and MusicBrainz for covers, Deezer and Wikimedia Commons for photos; change the words to look for something else), or a picture of your own. It's changed in Plex, so every Plex app shows it, and it stays when Plex refreshes. The old one stays in the list to go back to. For an album in a library folder (Windows) it also replaces the folder's cover.jpg. Only the server's owner can change artwork.
- **Visualizers:** hold the cover in the full-screen player to show a visualizer in its place, and hold the visualizer for the list of them and their colour (Cover, at the top, brings the cover back). On Windows click the cover instead, and right-click it for the list. Swiping the cover sideways skips to the next song or the one before, as on the mini player; with a visualizer showing, a swipe goes to the next visualizer or the one before instead; **V** and **Shift+V** step through them on a keyboard. There are 25, named after Plexamp's (Plexamp's own code isn't public, so these are Plexora's take on each): bars and lines (Spectrum with falling peaks, Dot Matrix, Strings, Pulsar, Soundprint, Freaqy, Spiderweb, Waffles, Tralis), shapes (Neutrona, Shuriken, Amoeba, Amnesiac, Tahitian Pearls, Disco Ball, Scratch, Retrospect, Galaxy) and colour and light (Lava Lamp, Aurora, Rothko, Bloodstream, Trails, Sick Vape, Hyper Paint). It plays in the album cover's place (dimmed behind the lyrics when they're on), in colours taken from the cover or one you choose.
- **Speakers:** the cast button also lists speakers and streamers on your home network that aren't Plex players, such as a WiiM (over UPnP/DLNA). They play the original files straight from your Plex server where they can (MP3 where they can't), with the next song lined up early. Plexora has to stay running for the queue to go on.
- **Casting:** the cast button (beside the controls in the full-screen player, and in the player bar on Windows) lists the Plex players on your account: Plexamp on another phone, tablet or computer (including a headless Plexamp), Plexora on a computer (with Settings → Remote control on there), and Plex apps on TVs. Pick one and what's playing carries on there, from the same spot. It gets the song playing and up to 249 after it, as a Plex play queue, so it plays on by itself even with this phone asleep or Plexora closed. While casting, play and pause, Next and Previous, seeking, shuffle and repeat, picking a song in Up next, adding songs (*Play next*, *Add to queue*) and taking them out all go to that player. The button shows its name, and the panel has its volume. Pick *This phone* (or *This computer*) to bring the music back, from where it was. If the player stops answering for 30 seconds, the music comes back here, paused. The Guest DJ waits while casting. Players are reached on the home network: on Android 17 that takes local network access, which Plexora asks for. A player that Plex doesn't know an address for shows as *Can't be reached from here*.
- **⋮ in the full-screen player** (at the end of its buttons) has *Background colour* (above), the sleep timer, *Share*, *Go to album* and *Go to artist*.
- **Volume levelling** (Settings → Playback) plays songs at about the same loudness, so a quiet old album doesn't follow a loud new one at half the volume. It uses Plex's own loudness analysis of each song and album (Plex does it during its sonic analysis; songs it hasn't analysed yet play as they are), aimed at about the loudness Spotify plays at, and never raises a song past its loudest point. *Automatic* keeps an album's quiet and loud songs as they are when you play the album in order, and evens out shuffles and playlists song by song. *Every song alike*, *Every album alike* and *Off* are there too. It isn't used when casting to another player.
- **Streaming quality** (Settings → Playback): the original files, or MP3 at 320, 192 or 128 kbps that your Plex server makes as you listen, chosen apart for Wi-Fi and mobile data on Android. It changes from the next song. Downloaded songs and casting aren't affected.
- **Smart playlists** (*New playlist* → *Smart playlist*): rules on rating, plays, genre, years and when songs were added, such as 4 stars and up, not played in 3 months. Plex keeps the playlist filled, in every Plex app.
- **Your stats** (in the menu once it's turned on in *Customize › Navigation*): your top artists, songs and albums for the week, month, year or all time, from Plex's play history, and your year's recap. Share any of them as a picture.
- **Back up and restore** (Settings): colours, layout, pins, player settings, your Wishlist and your own pictures in one file, to keep or to set up another device with. Your sign-ins are never in it.
- **Sleep timer** (⋮ in the full-screen player): after 15 or 30 minutes up to 2 hours, the music fades out over ten seconds and pauses, or it stops at the end of the song playing (the next one waits, paused). While it's set, the time left shows after the other buttons, and a tap there changes it or turns it off. It works with the phone's screen off, and on a player or speaker you're casting to. *Customize › Navigation › Mini player* can put a sleep timer button on the mini player too, with the time left on it.
- **Share** (⋮ in the full-screen player, and in a song's menu) looks the song up on streaming services, so a friend can play it on theirs, and sends its link to any app through Android's share sheet. Apple Music and Deezer go straight to the song when there's a sure match (same artist, title and version, about the same length), and so does Spotify when it's connected in Settings; YouTube Music, Tidal and Amazon Music open a search for it. The copy button beside the song's name copies its title and artist. *Friend on Plex* adds the song to a friend's Plex instead. Hold a service to keep it at the top; *Customize › Pop-ups › Share icons* sets how they look. Only the song's artist and title are looked up. The Share button on an album's page (and in its menu) does the same with the album; a playlist's or mix's sends its song list as text, copies it, or adds it to a friend's Plex. On Windows it uses the system's share window if it can, or copies the text.
- **Links from friends** (Android): share a song or album link from Spotify, Apple Music, Deezer, YouTube Music or Tidal to Plexora (*Find in Plexora* in Android's share sheet), and it looks for it in your library, to play, queue or open its album. If it isn't there, it shows other versions you have and the artist's page. Plexora asks the service the link is from what it's of; nothing about your library is sent. Amazon Music's links can't be read.
- **Playlists from friends** (Android): share a Spotify, Apple Music or Deezer playlist to Plexora and it shows which of its songs you have. Play those, make a Plex playlist of them, and save the missing ones to your Wishlist. The playlist has to be public, and Spotify shows other apps only the first 100 songs.
- **Wishlist:** when a friend's song or album isn't in your library, *Save for later* keeps it on the Wishlist page (in the menu and on the Library page). You can also look up any song or album there and save it (from Deezer's catalogue, or Apple's when that can't be reached), and send the list to someone as text. Plexora tells you when something on it turns up in your library; on Android, the bell on the page turns on a phone notification for it, which works with Plexora closed too (it looks every few hours). Swipe one sideways to take it off, hold one (or tap Select) to pick several, or clear them all. The list is kept on this device, unless you tap the ⟳ button on the page: then it's the same on all your devices. For that it's kept in your own Plex account, as text in the description of a playlist named *Plexora Wishlist*, which Plexora hides and other Plex apps show.
- **Casting:** hold a cast button to bring the music straight back to this device; a tap opens the list of players. On Android the phone's volume buttons change the volume of the player you're casting to; they do with the screen off too.
- **App icon shortcuts** (Android): hold Plexora's icon for Search, Downloads, Wishlist and shuffling your library.
- **History**, next to Up next at the bottom of the full-screen player, lists the songs played lately on that device (the last 100), newest first. Tap one to play it again, or + to play it next. *Clear history* at the end of the list empties it (with Undo).
- **When the server's address changes** (a router handing it a new one, or a phone leaving home), Plexora asks plex.tv where the server is now and switches to the best address that answers: the home network first, then from outside, then Plex's relay. Your queue and History move over with it. If it still can't reach the server, the Plex page lists your servers to pick from. Once back home (the phone joins the Wi-Fi, or the app comes back to the front), it switches back to a home address that answers, trying the ones that have worked before first.
- **Plex's relay won't send original files.** When the server can only be reached through Plex's relay (away from home with Remote Access off), Plex refuses the original files there, so songs play as Plex's MP3 conversion (320 kbps). The Plex page says when that's happening and why. To get the originals away from home, turn on Remote Access on the server (Plex: Settings → Remote Access).
- **Connection** (on the Plex page): *Automatic* uses the server's home address at home and its remote one away. *Remote address only* uses the remote address (Remote Access) everywhere, falling back to the home address or the relay only when it doesn't answer. On Android 17 that also means no home-network permission is needed. It works at home as long as the router lets devices inside reach its own public address (most do).
- **Android 17 asks before an app can reach the home network** ("local network" access, listed under Nearby devices in the app's permissions). Without it the server's home address never answers and Plexora can only use the relay. Plexora asks once; if you said no, the Plex page has the button to allow it.
- **Choosing an output:** Windows only reveals audio output names after audio-device access is allowed once. Click *Show all outputs* and allow it. Plexora never records anything.
- **Settings and the library index** are stored in `%APPDATA%\com.plexora.desktop\`.

## Project layout

```
core/        Rust engine: library scan (lofty), tags, art, organize, import, MusicBrainz,
             Plex API, the library browsed in Plex (plexlib.rs), lyrics (lyrics.rs),
             device detection, sync + ffmpeg conversion, the audio player
app/         The Windows app's Tauri shell: commands/events for the UI (src/lib.rs), window config, icons
app/gen/android/  The Android app before 0.5, with src/android.rs (no longer built)
android/     The Android app, in Kotlin
ui/          The Windows app's interface (HTML/CSS/JS, no build step). Its code is in
             ui/js, in parts by area that index.html loads in order (01-base … 16-friends)
scripts/     setup-android.ps1 (toolchain), build-android.ps1 (the .apk)
```

Run the engine's unit tests with `cargo test -p plexora-core`.
