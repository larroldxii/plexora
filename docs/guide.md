# Using Plexora

How each part of Plexora works, on Windows and Android. New here? Start with the [README](../README.md).

- [Install it on your phone](#install-it-on-your-phone)
- [First run on Android](#first-run-on-android)
- [First run on Windows](#first-run-on-windows)
- [Getting around](#getting-around)
- [The Windows pages](#the-windows-pages)
- [Supported devices](#supported-devices)
- [The look and layout](#the-look-and-layout)
- [Albums and artists](#albums-and-artists)
- [Playing](#playing)
- [Playlists](#playlists)
- [Downloads](#downloads)
- [In the car](#in-the-car)
- [Casting and speakers](#casting-and-speakers)
- [Sharing and the Wishlist](#sharing-and-the-wishlist)
- [Connecting to your server](#connecting-to-your-server)
- [Files and devices (Windows)](#files-and-devices-windows)
- [Updates, backup and privacy](#updates-backup-and-privacy)

## Install it on your phone

1. Get `Plexora-<version>.apk` from the [Releases](https://github.com/larroldxii/plexora/releases/latest) page on the phone, or copy it there over USB or Google Drive.
2. Open it. Android asks to allow installing apps from that source (your browser, Files, Drive…). Allow it, then choose **Install**.
3. Later versions install from inside the app (Settings → Updates), and settings are kept.

It runs on Android 8 and later, on phones and tablets, both 64-bit and older 32-bit ones such as many Rockchip tablets and car units.

## First run on Android

1. **Plex:** open ☰ → **Plex**, choose *Sign in with Plex* and approve in the browser, then come back. Pick your server (the **Local** address while you're at home) and your music library.
2. **Library:** your albums, artists and songs load from Plex. Long-press for options, or tap an album to open it.
3. **Playback:** the music keeps playing with the screen off. Control it from the lock screen, the notification or your headphones. *Close* on the notification stops it. It pauses for phone calls and picks up again after, pauses when headphones are unplugged or Bluetooth disconnects, and stops when another app starts playing music.

## First run on Windows

1. **Library:** choose your NAS's music share, either a mapped drive (`M:\`) or `\\NAS\music`. Then scan. The first scan reads every file. Later scans only read what changed. After that, music copied into the share turns up by itself: Plexora looks for changes shortly after it starts, every 5 minutes, and when you switch back to its window (it only lists the folders, a few seconds even for a big library, and scans only when something changed).
2. **Plex:** click *Sign in with Plex* and approve in the browser, then pick your server and music library. The path mapping fills itself in. Check it says something like `/volume1/music` ↔ `\\NAS\music`. This also turns on playback.
3. **Import:** choose a folder on your PC, such as `Music\Import`. Drop albums in, check they show **Ready**, and import.
4. **Devices:** plug in a player, check its device type, choose what to sync, then **Preview** and **Sync now**.

## Getting around

On a narrow window or a phone the layout adapts. The sidebar slides in from ☰, the player bar becomes a mini player (tap it for the full-screen player, and swipe that down to shrink it back), and menus open from the bottom. Long-press an album, song or playlist entry for its menu. On Android the back button closes what's open, then goes back a page.

**Search** looks through your artists, albums, songs and playlists. Type words in any order, such as an artist and a song together (*drake one dance*). Accents and punctuation don't matter (*beyonce*, *acdc*), and when nothing is called what you typed, it shows what comes close, for a letter or two wrong. The search boxes on the Albums, Artists and Tracks pages work the same way.

## The Windows pages

With no library folder set (say, on a laptop away from home), the Albums, Artists and Tracks pages show your Plex library instead.

| Page | What it does |
|---|---|
| **Library** | Browse albums from the NAS with cover art. Edit tags and covers, look albums up on MusicBrainz, write Rockbox `folder.jpg`. Filter by lossless, hi-res, missing art and more. |
| **Import** | A drop folder for purchases (Qobuz, Bandcamp, 7digital…) and CD rips. Files get renamed into `Artist/Album/NN - Title` on the NAS and get a `folder.jpg`, then Plex scans the new album. Plex would take that small `folder.jpg` as the album's cover, so once Plex has added the album, Plexora sends it the album's sharpest cover instead. Auto-import is optional. |
| **Devices** | Detects USB players when you plug them in. Pick all music, or chosen artists, albums and Plex playlists. Previews space before syncing. Converts FLAC/hi-res when needed, writes playlists, and on later syncs copies only what changed. |
| **Playback** | Streams from your Plex server: play albums, artists, tracks or Plex playlists, with shuffle, repeat, a queue, likes, and Windows media keys. Plex play counts update as you listen. Pick any output device, such as a Voicemeeter AUX input, from the player or Settings. FLAC (including hi-res), MP3, AAC, Opus and Ogg play as-is; ALAC and WMA are converted to MP3 320 by Plex on the fly. |
| **Plex** | Sign in with Plex and pick your server and music library. Run scans, empty the trash, browse playlists, and refresh albums that have no artwork. Can create Plex playlists from albums you select. |
| **Cleanup** | Finds missing tags, missing art and duplicates (**Choose which to keep** opens the [Duplicates](#albums-and-artists) page). Renames the whole library to your naming pattern (with a preview first) and fills in missing `folder.jpg`. Finds bigger covers online, and **Send covers to Plex** gives Plex each album's sharpest cover (the art in its songs, or its `cover.jpg`) wherever Plex only has the 500 px `folder.jpg`, so covers are sharp in Plexora on a phone and in Plexamp too. |

## Supported devices

Players the Windows app can sync music to.

| Device | How it works |
|---|---|
| iPod with **Rockbox** | Copied directly. FLAC plays natively. Writes `folder.jpg` at 500×500 and `.m3u8` playlists. There's also a "space saver" profile that converts to MP3 V0. |
| **PSP** | Converted to MP3 320 (or AAC) in `MUSIC/` with 300×300 embedded art. |
| **Sony Walkman** | Two profiles: FLAC models (NW-A/ZX) and MP3/AAC models (NWZ). The player must be in **Mass Storage (MSC)** USB mode. |
| Generic MP3 player | Everything becomes MP3 320 with ID3v2.3 tags. Works on almost anything. |
| **Zune** | Zunes only accept music through Microsoft's Zune software. Add a **Zune export folder** on the Devices page, then point the Zune software at that folder. |
| iPod with **Apple firmware** | Same idea: add an **iTunes export folder** and add it to iTunes / Apple Devices. Or install Rockbox. |
| Anything else | Duplicate any profile in Settings and set the formats, sample-rate limit, folders, art size and playlist style. |

## The look and layout

- **Customize** (in the menu, above Settings) changes how the app looks and is laid out, live, a section at a time: the accent colour (presets or any colour), the background (dark, black for OLED, dim, or tinted), the full-screen player's colour (from the cover, accent, plain or black), where each of its buttons goes (a round button beside the controls, in the top right corner, in the ⋮ menu, or hidden; some can also be a tab along the bottom, and the format can sit under the progress bar, between the times) and in what order, whether the title and buttons tuck away for lyrics, the sections of Home and their order, which pages the menu lists, album cover size and the start page. It's kept on each device; **Reset all** puts everything back (with Undo).
- **The wide layout** (Windows, in a window at least 1200 pixels wide): the menu with your playlists down one side, the page across everything between, a panel with the song playing, Up next, its lyrics, related songs and history down the other, and the player right across. **Edit layout** (top right on Home, or Customize › Layout and saved looks) lets you drag the menu, the panel and the player where you want them, reorder the menu's pages and Home's sections, put sections side by side (full width, ⅔, ½ or ⅓), and pick a colour for the background, menu, panel, player bar, cards, text and accent. **Player bar** can be black instead of taking the album's colours. Drag the edge of the menu or panel to make it wider. Undo goes back a step at a time. **Saved looks** keep all of it under a name, to switch between. Turned off on the Customize page, a wide window has the sidebar or bottom bar as a small one does.
- **Banners:** ⋮ on Home's banner puts a picture, GIF or video of your own there, from the device or with **Paste a link**. The Library page's banner and tiles take pictures and GIFs the same way. Plexora keeps its own copy. *Customize › Home banner › Banner shows* is a slider for the part that shows, from top to bottom.
- **Cover Flow** is a section for Home: flip through playlists, artists or albums, your favourites or all of them. Its menu sets the size and what a tap on the middle cover does: open it, play it, or flip it over to its first songs.
- **Mixes for you**, on Home, are up to three mixes a day, each around a few of the artists you play most: songs you play often, with others that sound like them.
- **The full-screen player's colour** (what the cover fades into, and the Up next list below): from each album's cover, your accent colour, plain grey or black, set on the Customize page. When the colour taken from a cover doesn't suit an album, tap ⋮ at the end of the full-screen player's buttons while it plays and choose *Background colour*. You can pick another colour from the cover, black or any colour, and it shows straight away. The album keeps that colour (Auto puts it back to the usual one). Very light colours are darkened so the white text stays readable. The panel also changes the usual colour for every album. Choices are kept on each device. The Customize page says how many albums have their own colour and can put them all back.
- **Now playing widget** (Android): the cover, the song, its controls and your favourite playlists on the home screen, or on the lock screen with Good Lock's LockStar on a Samsung phone.
- **Quick Settings tile** (Android): play and pause from the panel you pull down from the top of the screen. With nothing to go on with, a tap shuffles your library. To add it, open the panel, edit its buttons and drag *Plexora* in.
- **App icon shortcuts** (Android): hold Plexora's icon for Search, Downloads, Wishlist and shuffling your library.

## Albums and artists

- **The Artists page** has six looks, picked with the *Look and size* button at its top (or in Customize → Library): *Round* photos, *Records* (each artist's albums in a stack, with the record showing), *Shelf* (covers stood side by side: tap one to pull it out, again to open the artist), *Glass*, *Posters* and *List*. **Size** makes the artists smaller or bigger in every look but the list. In *Round* you can also choose how many **columns**, and how many **rows** fit on the screen. Those then set the size, and moving Size puts them back to Auto. A small screen and a wide one each keep their own columns and rows, so a Fold can have one set closed and another open.
- **An artist's page** (tap an artist, or *Go to artist*): their photo from Plex runs edge to edge at the top (down the left side on a wide window) and fades into a backdrop in its colour, as the cover does in the full-screen player. The top bar floats over it and turns solid, with the artist's name, once you scroll past. Then their name, genres, how many albums and songs, and the years. Below are Shuffle and Play (all their albums, oldest first) and Plex's biography (*More* shows the rest). Then their five top songs: the ones most listened to everywhere, which Plex knows from Last.fm, or, when Plex doesn't have that, the ones you play and rate most (*Your top songs*). A song on both a single and an album counts once. Tap one to play the five from there; ⋯ (or a long-press) has *Play next*, *Add to queue* and *Go to album*. Their albums are below, newest first. With no photo in Plex, the newest album's cover stands in. On Windows with a library folder, the photo, biography and top songs come from Plex too, by the artist's name.
- **An album's page** (tap an album, or *Go to album*) is laid out the same way, on a backdrop in its cover's colour, or the colour you picked for it in the full-screen player. The cover fades into that backdrop as the artist's photo does, at the same size: across the top on a phone, down the left side on a wider window. Then the title, the artist (tap for their page), genres, year, how many songs, how long and the format. Below are Shuffle, Play and ⋮ (*Play next*, *Add to queue*, *New Plex playlist…*, *Go to artist*), and Plex's review of the album (*More* shows the rest). Then all its songs, under *Disc 1*, *Disc 2*… on an album with several discs. Tap one to play the album from there. ⋯ (or a long-press) has *Play next*, *Add to queue* and *Add to playlist…*. Underneath: when it came out and the label, then the artist's other albums. Back returns to where you were in the list you came from. On Windows the page is laid out like a playlist's instead: the cover with the buttons beside it, then each song with its artist, stars and format. An album of the library folder shows its songs even when Plex is away (Plex is what plays them), and ✎ opens the tag editor (tags, cover, MusicBrainz, `folder.jpg`).
- **Changing a cover or photo:** ⋮ › *Change cover…* on an album (or hold it in a list), and the picture button at the top of an artist's page. Pick one Plex already has, one found online (Apple Music, Deezer and MusicBrainz for covers, Deezer and Wikimedia Commons for photos; change the words to look for something else), or a picture of your own. It's changed in Plex, so every Plex app shows it, and it stays when Plex refreshes. The old one stays in the list to go back to. For an album in a library folder (Windows) it also replaces the folder's cover.jpg. Only the server's owner can change artwork.
- **Duplicates** (on the Library page, and *Find duplicate songs* on the Plex page) finds the songs your Plex library has more than once: same artist, same title and about the same length. Live, acoustic and other versions count as different songs. Each copy shows its album, format, size, plays and file, with the best sounding one at the top, and a **Play** button to compare them. Set the ones you don't want to **Delete**, or tap **Keep only the top one**, then **Delete…** at the bottom (at the top on Windows) and confirm. **Keep both** (**Keep all 3**, and so on) keeps every copy, and that song doesn't come up again on any of your devices, unless it gets another copy. It's under **Kept** if you change your mind. (Plexora remembers it as a label on the songs in Plex, *Plexora kept*, which only the server's owner can set.) One copy of every song always stays. Deleting removes the files from your Plex server's disk and **can't be undone**. In your playlists, the copy you keep takes the deleted one's place. (Playlists in other people's Plex accounts lose the deleted copy.) It needs *Allow media deletion* in Plex (Settings › Library), and only the server's owner can delete.

## Playing

- **⋮ in the full-screen player** (at the end of its buttons) has *Background colour* (see [The look and layout](#the-look-and-layout)), the sleep timer, *Share*, *Go to album* and *Go to artist*.
- **Play songs like this**, in any song's ⋮ menu (and the full-screen player's), makes a queue of up to 50 songs: that one, then the songs in your library that sound most like it, the closest first and no more than three by an artist when there are enough others. Songs you rated under 2½ stars stay out. The song playing goes on without starting again, and the new songs replace what was coming up. It uses Plex's sonic analysis (Plex Pass). For a song Plex hasn't analysed, you get others by the artist and of the same genre, and Plexora says so.
- **Where lyrics come from:** Plex first, which has `.lrc` (synced) or `.txt` lyrics files saved beside your songs with the same name, and LyricFind's lyrics with Plex Pass. On Windows, lyrics saved in a song's tags count too. When those have none, Plexora looks on [LRCLIB](https://lrclib.net), a free lyrics library, sending it the song's title, artist, album and length. Turn that off in Settings → Ratings and lyrics. On Android, downloaded songs keep their lyrics on the phone, so they show with no connection. The **Lyrics** tab at the bottom of the full-screen player (or **L**) shows them over the cover. Tap a synced line to play from there. On a phone held upright, the title, artist, the buttons beside them and the progress bar fade away as soon as the lyrics show, so the lyrics get more room, with the song's name moving to the top bar; playing or paused; a tap anywhere else brings them back for a few seconds.
- **Lyrics timing:** when a song's synced lyrics run early or late, choose *Lyrics timing* in the full-screen player's ⋮ menu (or *Fix the timing* at the end of the lyrics). Tap the line being sung now, or move the words a quarter of a second at a time with *Earlier* and *Later*. It's kept for that song on this device, and goes along in a backup.
- **Visualizers:** hold the cover in the full-screen player to show a visualizer in its place, and hold the visualizer for the list of them and their colour (Cover, at the top, brings the cover back). On Windows click the cover instead, and right-click it for the list. Swiping the cover sideways skips to the next song or the one before, as on the mini player; with a visualizer showing, a swipe goes to the next visualizer or the one before instead; **V** and **Shift+V** step through them on a keyboard. There are 25, named after Plexamp's (Plexamp's own code isn't public, so these are Plexora's take on each): bars and lines (Spectrum with falling peaks, Dot Matrix, Strings, Pulsar, Soundprint, Freaqy, Spiderweb, Waffles, Tralis), shapes (Neutrona, Shuriken, Amoeba, Amnesiac, Tahitian Pearls, Disco Ball, Scratch, Retrospect, Galaxy) and colour and light (Lava Lamp, Aurora, Rothko, Bloodstream, Trails, Sick Vape, Hyper Paint). It plays in the album cover's place (dimmed behind the lyrics when they're on), in colours taken from the cover or one you choose.
- **History**, next to Up next at the bottom of the full-screen player, lists the songs played lately on that device (the last 100), newest first. Tap one to play it again, or + to play it next. *Clear history* at the end of the list empties it (with Undo).
- **Volume levelling** (Settings → Playback) plays songs at about the same loudness, so a quiet old album doesn't follow a loud new one at half the volume. It uses Plex's own loudness analysis of each song and album (Plex does it during its sonic analysis; songs it hasn't analysed yet play as they are), aimed at about the loudness Spotify plays at, and never raises a song past its loudest point. *Automatic* keeps an album's quiet and loud songs as they are when you play the album in order, and evens out shuffles and playlists song by song. *Every song alike*, *Every album alike* and *Off* are there too. It isn't used when casting to another player.
- **Equalizer:** Settings → Playback → Equalizer.
- **Streaming quality** (Settings → Playback): the original files, or MP3 at 320, 192 or 128 kbps that your Plex server makes as you listen, chosen apart for Wi-Fi and mobile data on Android. It changes from the next song. Downloaded songs and casting aren't affected.
- **Signal path:** tap the format in the full-screen player (or *Signal path* in its ⋮ menu; on Windows and an open Fold, also the format in the player bar) to see how the song playing gets from its file to your speakers. The top line sums it up: *Lossless*, *High Quality* or *Standard Quality* (compressed below 256 kbps). Under it is each step: the file, Plex's conversion and why, the decoder, volume levelling, the equalizer, the volume on Windows, the mixer (which can change the sample rate) and what it plays on, with how long the sound takes to get there. Green steps leave the sound as it is, blue ones adjust it, amber ones compress it, and grey ones can't be seen. *Change* goes to the setting behind a step. When you're casting, it shows what is sent, but not what the other player does with it. On Windows, Plexora can't see when Bluetooth compresses the sound.
- **Mini player** (Windows): the button beside Full screen in the player bar, or **Ctrl+M**, swaps Plexora's window for a small one that stays on top of the others: the cover, the song, Like, Previous, Play and Next, and a bar to move through the song. Drag it anywhere; it opens there the next time. Its last button, or Esc, brings Plexora back.
- **Sleep timer** (⋮ in the full-screen player): after 15 or 30 minutes up to 2 hours, the music fades out over ten seconds and pauses, or it stops at the end of the song playing (the next one waits, paused). While it's set, the time left shows after the other buttons, and a tap there changes it or turns it off. It works with the phone's screen off, and on a player or speaker you're casting to. *Customize › Navigation › Mini player* can put a sleep timer button on the mini player too, with the time left on it.
- **Your stats** (in the menu once it's turned on in *Customize › Navigation*): your top artists, songs and albums for the week, month, year or all time, from Plex's play history, and your year's recap. Share any of them as a picture.

## Playlists

- **Copy to Spotify…**, in a playlist's ⋮ menu, makes the playlist in your Spotify account. Windows can also save it as a CSV file.
- **New playlists and Add songs:** a playlist can start with just a name. **Add songs** searches your library, and you tick the songs to add. Plex doesn't take empty playlists, so a new one is kept on the device until its first song.
- **In a playlist:** find songs by title, artist or album, and sort them (by title, artist, album or newest added; only how they're listed, Plex keeps your order). ⋮ on a song › *Select* picks several, to add to a playlist, play next, queue or remove. ⋮ at the top › *Find duplicates* shows the songs that are in it more than once and removes the extras. Removing can be undone.
- **Mix** (the button with two crossing lines) has a playlist's songs run into each other the way a DJ would do it. Plexora listens to each song for its tempo, its beats and its key, and shows them beside it: *124* beats a minute, and the key on the Camelot wheel, such as *8A* (neighbours on it go well together). Where two tempos are close, the beats fall on each other; otherwise one song fades into the next.
  - Between two songs is how the one goes into the other. *Auto* picks for you. Tap it to choose *Blend* (both play, and the bass passes over halfway), *Fade*, *Rise*, *Melt*, *Cut* or *No mix*. The play button in the middle plays just that moment, and a white line goes along with it to show where you are. It stops by itself at the end.
  - Or make it yourself in the same window. The two songs are drawn one above the other: drag either one sideways to choose where they meet, up to 30 seconds from the end of the first and the start of the next, and drag the grip at the end of the mix for its length (at most 20 seconds), or pick one below it. They still meet on the beat. Drag the points on the songs to draw the *Volume*, *Bass*, *Treble* and *Filter* of each through the mix. *Start over* leaves it to Plexora again.
  - *Smoothest mix*, among the ways to sort, lists the songs in the order in which they go together best. Your order in Plex stays as it is.
- **Find songs that mix well** (in any song's ⋮ menu, and a playlist's) looks through your whole library for songs that go well after that one, or after one of the playlist's. First come those whose beats and keys both go together, then those where only the beats do, each with its tempo, its key and why it fits. *Play next* and *Add* are beside each. In a playlist, *Add* puts the song right after the one it goes with. From a single song, *Save as a playlist* makes one of what was found, in the smoothest order and with Mix on.
  - Plexora can only tell this of songs it has listened to. So while the window is open it listens to up to 200 more, those that sound most like yours first (from Plex's sonic analysis, or else by the same artist and of the same genre), and adds what fits as it goes. What it learns is kept on this device. Android doesn't fetch songs for this on mobile data.
  - It works in any order, shuffled too, and takes the place of the transition chosen in Settings › Playback for that playlist. It doesn't when you're casting. On mobile data only downloaded songs are listened to; others just overlap until you've been on Wi-Fi.
  - Your choices are kept on the device. *Back up and restore* in Settings takes them to another one.
- **Save as a playlist**, in Up next, makes a Plex playlist of the song playing and what's to come.
- **Adding to a playlist:** when the song is in that playlist already, a pop-up says so and the song isn't added a second time. Its style (plain, card with the cover, from the bottom, or a small notice) and look (the artwork's colour, black glass or clear glass) are in Customize › Pop-ups.
- **Smart playlists** (*New playlist* → *Smart playlist*): rules on rating, plays, genre, years and when songs were added, such as 4 stars and up, not played in 3 months. Plex keeps the playlist filled, in every Plex app.

## Downloads

- **Downloads:** open a playlist or an album and tap **Download**, or pick *Download…* in a song's ⋮ menu, to keep the songs on the device and play them with no connection, as the original files or smaller ones (about 10 MB a song). One downloads at a time, and the others wait their turn. The Downloads page lists them with the space they take. With **Keep favourites downloaded** there, every playlist you've given a ♥ downloads by itself and picks up its new songs. On Android downloads go on with the screen off, with a notification that shows how far they are, and each song's lyrics are saved with it; songs downloaded before that get theirs by themselves while the app is open.

## In the car

Plexora works with **Android Auto**, on phones with Android 9 or later. As it isn't from the Play Store, Android Auto hides it until you allow that, once:

1. Open the Android Auto settings on the phone (search for *Android Auto* in the phone's settings).
2. Scroll down to **Version** and tap it, then tap the version and permission details about 10 times, until it asks to allow development settings. Choose **OK**.
3. Tap ⋮ at the top, then **Developer settings**, and tick **Unknown sources**.
4. Connect to the car again. If Plexora still isn't among its apps, look under **Customise launcher** in the Android Auto settings.

On the car's screen:

- **Home** has a shuffle of your whole library, your mixes for the day, what you played lately, your downloads, what you've pinned to Home and the newest albums. **Playlists** starts with your favourites. **Albums** and **Artists** are in order of name, by letter when there are more than 300.
- Tap a song to play its list from there, or **Shuffle** at the top. Very long lists show their first 300 songs, and all of them play.
- **Search and voice:** ask for a playlist, artist, album, song or genre by name, such as "play Late drive on Plexora".
- **Without a signal** your downloads still play. A playlist or album that's downloaded in full doesn't use any data.

Set Plexora up on the phone first: signing in can't be done in the car.

## Casting and speakers

- **Casting:** the cast button (beside the controls in the full-screen player, and in the player bar on Windows) lists the Plex players on your account: Plexamp on another phone, tablet or computer (including a headless Plexamp), Plexora on a computer (with Settings → Remote control on there), and Plex apps on TVs. Pick one and what's playing carries on there, from the same spot. It gets the song playing and up to 249 after it, as a Plex play queue, so it plays on by itself even with this phone asleep or Plexora closed. While casting, play and pause, Next and Previous, seeking, shuffle and repeat, picking a song in Up next, adding songs (*Play next*, *Add to queue*) and taking them out all go to that player. The button shows its name, and the panel has its volume. Pick *This phone* (or *This computer*) to bring the music back, from where it was. If the player stops answering for 30 seconds, the music comes back here, paused. The Guest DJ waits while casting. Players are reached on the home network: on Android 17 that takes local network access, which Plexora asks for. A player that Plex doesn't know an address for shows as *Can't be reached from here*.
- **Casting:** hold a cast button to bring the music straight back to this device; a tap opens the list of players. On Android the phone's volume buttons change the volume of the player you're casting to; they do with the screen off too.
- **Playing here from Plexamp:** with Settings → Remote control on, Plexamp can cast to this device, under a name you give it.
- **Speakers:** the cast button also lists speakers and streamers on your home network that aren't Plex players, such as a WiiM (over UPnP/DLNA). They play the original files straight from your Plex server where they can (MP3 where they can't), with the next song lined up early. Plexora has to stay running for the queue to go on.
- **Google speakers and Chromecast:** Google Nest and Home speakers, Chromecasts, speaker groups made in the Google Home app, and TVs and speakers with Google Cast built in are in the same list, and work the same way. On a screen you see the song and its cover. They play FLAC up to 96 kHz as it is; ALAC and higher rates go over as MP3. A speaker that also takes UPnP is listed once.

## Sharing and the Wishlist

- **Friends:** the people your Plex server is shared with. Send one a song, album or playlist, which shows up in their Plex apps as a playlist, or listen together in Plexora. Only the server's owner sees them.
- **Share** (⋮ in the full-screen player, and in a song's menu) looks the song up on streaming services, so a friend can play it on theirs, and sends its link to any app through Android's share sheet. Apple Music and Deezer go straight to the song when there's a sure match (same artist, title and version, about the same length), and so does Spotify when it's connected in Settings; YouTube Music, Tidal and Amazon Music open a search for it. The copy button beside the song's name copies its title and artist. *Friend on Plex* adds the song to a friend's Plex instead. Hold a service to keep it at the top; *Customize › Pop-ups › Share icons* sets how they look. Only the song's artist and title are looked up. The Share button on an album's page (and in its menu) does the same with the album; a playlist's or mix's sends its song list as text, copies it, or adds it to a friend's Plex. On Windows it uses the system's share window if it can, or copies the text.
- **Links from friends:** share a song or album link from Spotify, Apple Music, Deezer, YouTube Music or Tidal to Plexora (*Find in Plexora* in Android's share sheet). On Windows, copy the link and press **Ctrl+V** anywhere in Plexora, or use **Open a link** on the Search page. Plexora looks for it in your library, to play, queue or open its album. If it isn't there, it shows other versions you have and the artist's page. Plexora asks the service the link is from what it's of; nothing about your library is sent. Amazon Music's links can't be read.
- **Playlists from friends:** share a Spotify, Apple Music or Deezer playlist to Plexora (or paste its link, on Windows) and it shows which of its songs you have. Play those, make a Plex playlist of them, and save the missing ones to your Wishlist. The playlist has to be public, and Spotify shows other apps only the first 100 songs.
- **Wishlist:** when a friend's song or album isn't in your library, *Save for later* keeps it on the Wishlist page (in the menu and on the Library page). You can also look up any song or album there and save it (from Deezer's catalogue, or Apple's when that can't be reached), and send the list to someone as text. Plexora tells you when something on it turns up in your library; on Android, the bell on the page turns on a phone notification for it, which works with Plexora closed too (it looks every few hours). Swipe one sideways to take it off, hold one (or tap Select) to pick several, or clear them all. The list is kept on this device, unless you tap the ⟳ button on the page: then it's the same on all your devices. For that it's kept in your own Plex account, as text in the description of a playlist named *Plexora Wishlist*, which Plexora hides and other Plex apps show.

## Connecting to your server

- **When the server's address changes** (a router handing it a new one, or a phone leaving home), Plexora asks plex.tv where the server is now and switches to the best address that answers: the home network first, then from outside, then Plex's relay. Your queue and History move over with it. If it still can't reach the server, the Plex page lists your servers to pick from. Once back home (the phone joins the Wi-Fi, or the app comes back to the front), it switches back to a home address that answers, trying the ones that have worked before first.
- **When the connection drops** while a song is streaming (Android), the music plays on to the end of what has loaded, then waits and carries on by itself from the same spot once the server answers again. After an hour or more without an answer it stops, and Play picks it up.
- **Songs played with no connection** still count in Plex. Plexora keeps a list of the ones played to the end and tells the server once it can reach it again (while the app is open or playing), so play counts, *Your stats* and the recap have them. Plex dates them when it's told, not when you played them.
- **Plex's relay won't send original files.** When the server can only be reached through Plex's relay (away from home with Remote Access off), Plex refuses the original files there, so songs play as Plex's MP3 conversion (320 kbps). The Plex page says when that's happening and why. To get the originals away from home, turn on Remote Access on the server (Plex: Settings → Remote Access).
- **Connection** (on the Plex page): *Automatic* uses the server's home address at home and its remote one away. *Remote address only* uses the remote address (Remote Access) everywhere, falling back to the home address or the relay only when it doesn't answer. On Android 17 that also means no home-network permission is needed. It works at home as long as the router lets devices inside reach its own public address (most do).
- **Android 17 asks before an app can reach the home network** ("local network" access, listed under Nearby devices in the app's permissions). Without it the server's home address never answers and Plexora can only use the relay. Plexora asks once; if you said no, the Plex page has the button to allow it.

## Files and devices (Windows)

- **The app only deletes files it put on a device.** It keeps a `.plexora-sync.json` list on each device. "Remove music I've unselected" only touches files on that list.
- **Conversions run in parallel and copying runs one file at a time.** Both are fast on flash storage. Converted files are temporary and deleted after copying, so nothing piles up on your PC.
- **Organizing the library moves files.** Plex may treat moved tracks as new, so play counts and ratings on those tracks can reset. The preview warns you before anything moves.
- **Players in MTP mode** (no drive letter in File Explorer) aren't supported. Switch them to Mass Storage/MSC.
- **Choosing an output:** Windows only reveals audio output names after audio-device access is allowed once. Click *Show all outputs* and allow it. Plexora never records anything.

## Updates, backup and privacy

- **Updates:** Plexora asks GitHub once a day whether a newer version is out and, when one is, shows a notice. On Windows, **Install and restart** there downloads it, checks that it arrived whole, installs it and opens Plexora again (if that doesn't work, you keep the version you have and it offers the installer to run yourself); on Android, **Download** gets the new app to open. Settings → Updates shows the version you have, checks on demand, and turns the daily check off. After an update, the first start shows that version's notes once (also under **What's new** there). Every version is on the [Releases](https://github.com/larroldxii/plexora/releases) page.
- **Back up and restore** (Settings): colours, layout, pins, player settings, your mixed playlists, your Wishlist and your own pictures in one file, to keep or to set up another device with. Your sign-ins are never in it.
- **Your sign-ins are sealed.** The Plex and Spotify sign-ins in `settings.json` are encrypted with a key only Windows (for your user account) or the phone's Android Keystore can use. Copied to another PC or phone, or restored from a backup, the file has no sign-ins and you sign in again. Song links saved for the queue, history and offline playlists hold a stand-in instead of the Plex sign-in.
- **Diagnostics:** Plexora keeps a short log of what went wrong (`plexora.log` in its data folder, at most 512 KB, with sign-ins taken out). Settings → Diagnostics and storage → **Copy diagnostics** (also on error messages) copies the version, how it's set up (yes or no answers, no addresses or sign-ins) and the recent log, to paste into a message.
- **Settings and the library index** are stored in `%APPDATA%\com.plexora.desktop\`.
