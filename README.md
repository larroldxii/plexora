# Plexora

A music player for your own **Plex** library, on **Android and Windows**. Gapless playback, synced lyrics, visualizers, offline downloads and casting, with a look you can change to suit you. On Windows it also takes care of the music files: tags, covers, imports, and syncing to iPods, Walkmans and other players.

<p align="center">
  <img src="docs/previews/windows-home.webp" alt="Home on Windows, with Cover Flow, your playlists and lyrics beside the page" width="71%">
  <img src="docs/previews/player.webp" alt="The full-screen player on a phone: swiping from song to song" width="19.5%">
</p>

## Download

**[Get the newest version](https://github.com/larroldxii/plexora/releases/latest)**

| For | File |
|---|---|
| **Android** 8 or later | `Plexora-<version>.apk` |
| **Windows** | `Plexora-<version>-windows-setup.exe` |

You need a [Plex Media Server](https://www.plex.tv/media-server-downloads/) with a music library. Plexora isn't on the Play Store, so Android may first ask you to allow installing apps from your browser or file manager. After that, Plexora tells you when a new version is out and updates from inside the app.

## Getting started

1. Open **Plex** in the menu, choose **Sign in with Plex** and approve it in the browser.
2. Pick your server and your music library. Your albums, artists and playlists load from Plex.
3. On Windows, you can also choose the folder your music is in, to edit tags, import albums and sync players.

On Android 17, allow home network access when Plexora asks. Without it, Plexora can't reach your server's home address.

The [guide](docs/guide.md) explains everything else.

## See it move

**The full-screen player** (at the top of this page) grows out of the mini player. Swipe the cover for the next song, and the whole screen fades to that cover's colours. Swipe down to shrink it back.

| Synced lyrics | Visualizers |
|:---:|:---:|
| <img src="docs/previews/lyrics.webp" alt="Lyrics lighting up line by line" width="280"> | <img src="docs/previews/visualizers.webp" alt="Five of the visualizers, one after another" width="280"> |
| The cover dims, the buttons tuck away and each line lights up as it's sung. Tap a line to play from there. | Hold the cover to swap it for one of 25 that move with the music, in the cover's colours or one you pick. |

| Cover Flow | Artists and albums |
|:---:|:---:|
| <img src="docs/previews/coverflow.webp" alt="Flicking through Cover Flow and turning a cover over" width="280"> | <img src="docs/previews/artist.webp" alt="Opening an artist, then one of their albums" width="280"> |
| Flick through playlists, artists or albums on Home. The middle cover can turn over to show its songs, with Play and Shuffle. | Each page takes its colours from the photo or cover, which fades away under the top bar as you scroll. |

**Make it yours, live.** On Windows, move the menu, the panel and the player where you want them, and give each part a colour of its own.

<img src="docs/previews/layout.webp" alt="Moving the parts of the Windows app and changing its colours in Edit layout" width="100%">

## What it does

**Listening**
- Gapless playback, crossfade, or sweet fades that blend one song into the next
- Mix a playlist like a DJ: beats matched, with a choice of transition between any two songs, or your own
- *Find songs that mix well*: songs from your whole library that match a song's or a playlist's beats and key
- Volume levelling, so a quiet old album doesn't follow a loud new one at half the volume
- A 10-band equalizer with presets, and room for your own
- *Play songs like this*: a whole queue from one song
- Build a playlist song by song: pick a song, then add or skip others like it as they play
- A Guest DJ that slips in songs: sound-alikes, the same era, the same artist, or favourites you haven't heard in months
- A sleep timer that fades the music out, or stops at the end of the song

**Your Home and your look**
- Sections you choose and order: Cover Flow, quick picks, mixes, pins, favourites, recently added, most played, albums to rediscover
- Up to three new mixes a day, made around the artists you play most
- A banner with your own picture, GIF or video
- Your own accent and background, a pure black look for OLED screens, glass bars, and a choice of buttons in the player and the menu

**Playlists and library**
- Make, reorder, search and sort playlists, find songs that are in one twice, and undo what you remove
- Smart playlists that Plex keeps filled, such as 4 stars and up, not played in 3 months
- Copy a playlist to Spotify
- Browse by genre, mood, style and year, and change covers and artist photos
- Find songs your library has more than once, and choose which copies to keep

**Offline and around the house**
- Download playlists to play with no connection. Your favourite ones can download and update by themselves.
- Stop on one device and carry on at the same spot on another
- Cast to Plexamp, Plex apps on TVs, Plexora on a computer, Google Nest speakers, Chromecasts, and speakers such as a WiiM

**With friends**
- Share a song so a friend can open it on Apple Music, Deezer, Spotify, YouTube Music, Tidal or Amazon Music
- Listen together with the people your Plex server is shared with
- Save music you don't have yet to a Wishlist, which tells you when it turns up in your library
- See your top artists, songs and albums, and a recap of your year to share as a picture

| Only on Android | Only on Windows |
|---|---|
| Lock screen, notification and headset controls | Tag and cover editing, with MusicBrainz |
| Android Auto: your playlists, albums, artists and downloads on the car's screen | Import: names and files new albums into your library |
| Now playing widget, and a play and pause tile in Quick Settings | Cleanup: missing tags, missing art and duplicates |
| Open links and playlists from Spotify, Apple Music, Deezer and others in your own library | Sync to iPods with Rockbox, Walkmans, PSPs and other players |
| Different streaming quality on Wi-Fi and mobile data | Wide layout with movable panels, and a choice of audio output |

<details>
<summary><b>More pictures</b></summary>

<img src="docs/previews/windows-album.webp" alt="An album on Windows" width="49%"> <img src="docs/previews/windows-player.webp" alt="The full-screen player on Windows" width="49%">

<img src="docs/previews/phone-home.webp" alt="Home on a phone" width="32%"> <img src="docs/previews/phone-album.webp" alt="An album on a phone" width="32%"> <img src="docs/previews/phone-playlist.webp" alt="A playlist on a phone" width="32%">

<img src="docs/previews/phone-library.webp" alt="The Library page on a phone" width="32%"> <img src="docs/previews/phone-stats.webp" alt="Your stats on a phone" width="32%"> <img src="docs/previews/phone-equalizer.webp" alt="The equalizer on a phone" width="32%">
</details>

The artists, albums and covers in these previews are made up.

## More

- [Guide](docs/guide.md): every page and feature, supported players, and help with connections
- [Building Plexora](docs/building.md): project layout, tests, and building both apps
- [Releases](https://github.com/larroldxii/plexora/releases): every version and what changed

Plexora is free and open source under the [MIT License](LICENSE). It isn't made by or connected to Plex.
