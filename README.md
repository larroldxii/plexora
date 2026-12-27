# Plexora

A music player for your own **Plex** library, on **Android and Windows**. Gapless playback, synced lyrics, visualizers, offline downloads and casting, with a look you can change to suit you. On Windows it also takes care of the music files: tags, covers, imports, and syncing to iPods, Walkmans and other players.

<p>
  <img src="docs/screenshots/desktop-album.png" alt="An album's page in Plexora on Windows" width="64%">
  <img src="docs/screenshots/phone-player.png" alt="The full-screen player on a phone" width="22%">
</p>

## Download

**[Get the newest version](https://github.com/larroldxii/plexora/releases/latest)**

| For | File |
|---|---|
| **Android** 8 or later | `Plexora-<version>.apk` |
| **Windows** | `Plexora-<version>-windows-setup.exe` |

You need a [Plex Media Server](https://www.plex.tv/media-server-downloads/) with a music library. Plexora isn't on the Play Store, so Android may first ask you to allow installing apps from your browser or file manager. After that, Plexora tells you when a new version is out and updates from inside the app.

If you have Plexora 0.5.0 or earlier on your phone, install the new one from here and sign in again. Android treats it as a new app, so remove the old one afterwards.

## Getting started

1. Open **Plex** in the menu, choose **Sign in with Plex** and approve it in the browser.
2. Pick your server and your music library. Your albums, artists and playlists load from Plex.
3. On Windows, you can also choose the folder your music is in, to edit tags, import albums and sync players.

On Android 17, allow home network access when Plexora asks. Without it, Plexora can't reach your server's home address.

The [guide](docs/guide.md) explains everything else.

## What it does

- **Playback:** gapless, crossfade or sweet fades, volume levelling, an equalizer, a Guest DJ that picks songs, and a sleep timer.
- **Full-screen player:** colours from the cover, lyrics lit line by line, and 25 visualizers.
- **Home your way:** Cover Flow, daily mixes, pins, and a banner with your own picture, GIF or video. Colours, menu and player buttons can all be changed.
- **Playlists:** make, reorder and search them, find duplicates, set up smart playlists, and copy them to Spotify.
- **Downloads:** keep playlists on the device to play with no connection. Favourites can download by themselves.
- **Casting:** play on Plexamp, Plex apps on TVs, Plexora on a computer, and speakers such as a WiiM.
- **Sharing:** send a song so friends can open it on their streaming service, or listen together with friends on your Plex server.
- **Wishlist and stats:** save music you don't have yet, and see your top artists, songs and albums.

| Only on Android | Only on Windows |
|---|---|
| Lock screen, notification and headset controls | Tag and cover editing, with MusicBrainz |
| Now playing widget | Import: names and files new albums into your library |
| Open links and playlists from Spotify, Apple Music, Deezer and others in your own library | Cleanup: missing tags, missing art and duplicates |
| Different streaming quality on Wi-Fi and mobile data | Sync to iPods with Rockbox, Walkmans, PSPs and other players |
| | Wide layout with movable panels, and a choice of audio output |

<details>
<summary>More screenshots</summary>

<img src="docs/screenshots/desktop-home.png" alt="Home on Windows" width="64%"> <img src="docs/screenshots/phone-home.png" alt="Home on a phone" width="22%">

The covers in these screenshots are placeholders.
</details>

## More

- [Guide](docs/guide.md): every page and feature, supported players, and help with connections
- [Building Plexora](docs/building.md): project layout, tests, and building both apps
- [Releases](https://github.com/larroldxii/plexora/releases): every version and what changed

Plexora is free and open source under the [MIT License](LICENSE). It isn't made by or connected to Plex.
