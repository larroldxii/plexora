//! Playlists, albums and songs kept on this device, to play with no server and without streaming
//! ("Download"). Which it is shows in its key: a playlist's own ratingKey, "album:<the album's id>"
//! or "song:<ratingKey>". Each song is saved once in offline/ (named by its Plex ratingKey, so a song
//! in two of them is kept once): the original file, or Plex's MP3 320 when that's asked for (smaller)
//! or the player can't decode the original. offline.json lists the downloads with their songs, so
//! their pages and the player work with no server, and the files.
//!
//! A download doesn't take the app's job slot (begin_job): it runs alongside the library refresh
//! and the rest, one download at a time, and can be cancelled. Running it again for the same
//! playlist brings it up to date: new songs are fetched, songs no longer in any download go.

use crate::plex::PlexTrack;
use crate::{util, Core, Emit};
use anyhow::{bail, Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Write};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::Duration;

const DIR: &str = "offline";
const MANIFEST: &str = "offline.json";
/// What the player decodes itself (the UI's ENGINE_CODECS); anything else is saved as MP3.
const PLAYABLE: &[&str] = &["flac", "mp3", "aac", "alac", "vorbis", "pcm", "wav", "aiff"];

/// The download in progress and its cancel switch; the lock keeps offline.json to one writer.
#[derive(Default)]
pub struct OfflineCtl {
    busy: Mutex<String>,
    cancel: AtomicBool,
    lock: Mutex<()>,
}

/// Something kept on this device: a playlist, an album or a song (see its key).
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct OfflinePlaylist {
    pub key: String,
    pub title: String,
    /// An album's or a song's artist.
    pub artist: String,
    pub art_url: String,
    /// "original" or "mp3".
    pub quality: String,
    pub tracks: Vec<PlexTrack>,
    /// Every song is saved (false while downloading, or after some failed or it was cancelled).
    pub complete: bool,
    pub saved_at: u64,
    /// How many songs Plex said it has, when it was downloaded. That can be more than `tracks`: Plex
    /// goes on counting songs it has lost. 0: not known (downloaded before this was kept).
    pub listed: u64,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
struct OfflineFile {
    /// Its name in offline/.
    file: String,
    size: u64,
    /// "original" (the original, or the best there is: an MP3 when the player can't decode the
    /// original) or "mp3" (asked for as MP3).
    quality: String,
}

#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct Manifest {
    playlists: Vec<OfflinePlaylist>,
    /// Song (ratingKey) -> its file.
    files: HashMap<String, OfflineFile>,
}

/// What to keep on this device, and how.
#[derive(Clone, Debug, Default)]
pub struct OfflineAsk {
    pub key: String,
    pub title: String,
    /// An album's or a song's.
    pub artist: String,
    pub art_url: String,
    /// "original" or "mp3".
    pub quality: String,
    /// How many songs Plex's list of playlists says it has (0: not known).
    pub listed: u64,
}

/// What a download's key says it is.
#[derive(Clone, Copy, PartialEq, Debug)]
enum Wanted<'a> {
    Playlist(&'a str),
    Album(&'a str),
    Song(&'a str),
}

fn wanted(key: &str) -> Wanted<'_> {
    if let Some(id) = key.strip_prefix("album:") {
        Wanted::Album(id)
    } else if let Some(k) = key.strip_prefix("song:") {
        Wanted::Song(k)
    } else {
        Wanted::Playlist(key)
    }
}

/// A download, for the UI.
#[derive(Serialize, Clone, Debug, Default)]
pub struct OfflineSummary {
    pub key: String,
    pub title: String,
    pub artist: String,
    pub art_url: String,
    pub quality: String,
    /// Its songs, and how many of them are saved.
    pub count: usize,
    pub saved: usize,
    /// Bytes of its songs.
    pub size: u64,
    pub duration: u64,
    pub complete: bool,
    pub saved_at: u64,
    /// How many songs Plex said it has, then (0: not known).
    pub listed: u64,
}

/// What's kept on this device.
#[derive(Serialize, Clone, Debug, Default)]
pub struct OfflineState {
    pub playlists: Vec<OfflineSummary>,
    /// Song (ratingKey) -> the saved file's path, which the player plays instead of streaming.
    pub files: HashMap<String, String>,
    /// Bytes used in all.
    pub size: u64,
    /// The key of what's being downloaded now ("" when none).
    pub busy: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct DownloadResult {
    /// Songs fetched now, songs that were saved already, and songs that couldn't be fetched.
    pub downloaded: usize,
    pub kept: usize,
    pub failed: usize,
    /// Of those that couldn't, the ones Plex has no file for (trying again soon won't help).
    pub gone: usize,
    /// The first song that failed, and why.
    pub error: String,
    pub cancelled: bool,
    /// Bytes fetched now.
    pub bytes: u64,
}

/// The extension a song is saved with: the original's own (from its file on the server, or its
/// codec), or mp3.
fn extension(t: &PlexTrack, mp3: bool) -> String {
    if mp3 {
        return "mp3".into();
    }
    let from_path = Path::new(&t.server_path)
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.to_ascii_lowercase())
        .filter(|e| e.len() <= 5 && e.chars().all(|c| c.is_ascii_alphanumeric()));
    from_path.unwrap_or_else(|| match t.codec.as_str() {
        "aac" | "alac" => "m4a".into(),
        "vorbis" => "ogg".into(),
        "pcm" => "wav".into(),
        c if !c.is_empty() && c.chars().all(|x| x.is_ascii_alphanumeric()) => c.into(),
        _ => "bin".into(),
    })
}

/// A file name made only of safe characters (ratingKeys are numbers anyway).
fn safe_name(key: &str) -> String {
    key.chars().filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_').collect()
}

/// Plex lists the song but has no file for it (404 or 410: moved or deleted on the server).
fn no_file(e: &anyhow::Error) -> bool {
    e.downcast_ref::<reqwest::Error>().and_then(|e| e.status()).is_some_and(|s| matches!(s.as_u16(), 404 | 410))
}

/// Deletes saved songs that no download has any more, and leftovers of broken downloads.
fn prune(m: &mut Manifest, dir: &Path) {
    let wanted: HashSet<&str> = m.playlists.iter().flat_map(|p| p.tracks.iter().map(|t| t.key.as_str())).collect();
    let gone: Vec<String> = m.files.keys().filter(|k| !wanted.contains(k.as_str())).cloned().collect();
    for k in gone {
        if let Some(f) = m.files.remove(&k) {
            let _ = std::fs::remove_file(dir.join(&f.file));
        }
    }
    let kept: HashSet<&str> = m.files.values().map(|f| f.file.as_str()).collect();
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            if !kept.contains(name.as_str()) {
                let _ = std::fs::remove_file(e.path());
            }
        }
    }
}

impl Core {
    fn offline_dir(&self) -> std::path::PathBuf {
        self.data_dir.join(DIR)
    }

    /// offline.json, its song links holding the Plex sign-in again (it's kept without: hide_tokens).
    fn offline_read(&self) -> Manifest {
        std::fs::read_to_string(self.data_dir.join(MANIFEST))
            .ok()
            .and_then(|t| serde_json::from_str(&self.show_tokens(&t)).ok())
            .unwrap_or_default()
    }

    /// Changes offline.json (one change at a time).
    fn offline_edit<R>(&self, f: impl FnOnce(&mut Manifest) -> R) -> Result<R> {
        let _g = util::lock(&self.offline.lock);
        let mut m = self.offline_read();
        let r = f(&mut m);
        let text = self.hide_tokens(&serde_json::to_string(&m)?);
        util::write_atomic(&self.data_dir.join(MANIFEST), text.as_bytes())?;
        Ok(r)
    }

    pub fn offline_state(&self) -> OfflineState {
        let m = {
            let _g = util::lock(&self.offline.lock);
            self.offline_read()
        };
        let dir = self.offline_dir();
        // Only files that are really there (storage cleared, or a broken download).
        let present: HashMap<&str, &OfflineFile> = m.files.iter().filter(|(_, f)| dir.join(&f.file).is_file()).map(|(k, f)| (k.as_str(), f)).collect();
        let playlists = m
            .playlists
            .iter()
            .map(|p| {
                let saved: Vec<&OfflineFile> = p.tracks.iter().filter_map(|t| present.get(t.key.as_str()).copied()).collect();
                OfflineSummary {
                    key: p.key.clone(),
                    title: p.title.clone(),
                    artist: p.artist.clone(),
                    art_url: p.art_url.clone(),
                    quality: p.quality.clone(),
                    count: p.tracks.len(),
                    saved: saved.len(),
                    size: saved.iter().map(|f| f.size).sum(),
                    duration: p.tracks.iter().map(|t| t.duration).sum(),
                    complete: p.complete && saved.len() == p.tracks.len(),
                    saved_at: p.saved_at,
                    listed: p.listed,
                }
            })
            .collect();
        OfflineState {
            playlists,
            files: present.iter().map(|(k, f)| (k.to_string(), dir.join(&f.file).to_string_lossy().to_string())).collect(),
            size: present.values().map(|f| f.size).sum(),
            busy: util::lock(&self.offline.busy).clone(),
        }
    }

    /// Room left where downloads are kept (bytes; 0 when it can't be told).
    pub fn offline_free(&self) -> u64 {
        #[cfg(unix)]
        {
            let _ = std::fs::create_dir_all(self.offline_dir());
            fs2::available_space(self.offline_dir()).unwrap_or(0)
        }
        #[cfg(not(unix))]
        {
            0
        }
    }

    /// A download's songs, as they were when it was downloaded (for its page with no server).
    pub fn offline_tracks(&self, key: &str) -> Option<Vec<PlexTrack>> {
        let _g = util::lock(&self.offline.lock);
        self.offline_read().playlists.into_iter().find(|p| p.key == key).map(|p| p.tracks)
    }

    pub fn offline_cancel(&self) {
        self.offline.cancel.store(true, Ordering::SeqCst);
    }

    /// Stops keeping a playlist, an album or a song: its songs go, unless another download has them.
    pub fn offline_remove(&self, key: &str) -> Result<()> {
        if *util::lock(&self.offline.busy) == key {
            self.offline_cancel();
        }
        let dir = self.offline_dir();
        self.offline_edit(|m| {
            m.playlists.retain(|p| p.key != key);
            prune(m, &dir);
        })
    }

    /// What a download is of, read from Plex now.
    fn offline_songs(&self, key: &str) -> Result<Vec<PlexTrack>> {
        let (list, what) = match wanted(key) {
            Wanted::Playlist(k) => return self.plex_playlist_tracks(k).context("Couldn't read the playlist from Plex"),
            Wanted::Album(id) => (self.plex_album_tracks(id).context("Couldn't read the album from Plex")?, "album"),
            Wanted::Song(k) => (self.plex_tracks(&[k.to_string()]).context("Couldn't read the song from Plex")?, "song"),
        };
        if list.is_empty() {
            bail!("Plex doesn't have that {what} any more.");
        }
        Ok(list)
    }

    /// Saves the songs of a playlist, an album or one song on this device (or brings a kept one up
    /// to date). Progress comes as "offline" events: { key, done, total, current }, and
    /// { key, finished: true } at the end.
    pub fn offline_download(&self, ask: &OfflineAsk, emit: &Emit) -> Result<DownloadResult> {
        let OfflineAsk { key, title, artist, art_url, quality, listed } = ask;
        {
            let mut busy = util::lock(&self.offline.busy);
            if !busy.is_empty() {
                bail!("Something else is downloading. Wait for it to finish, or stop it.");
            }
            *busy = key.clone();
        }
        struct Idle<'a>(&'a Core);
        impl Drop for Idle<'_> {
            fn drop(&mut self) {
                util::lock(&self.0.offline.busy).clear();
            }
        }
        let _idle = Idle(self);
        self.offline.cancel.store(false, Ordering::SeqCst);
        let mp3 = quality == "mp3";
        let quality = if mp3 { "mp3" } else { "original" };
        let tracks = self.offline_songs(key)?;
        // An album's and a song's cover is their songs' (the page may only have a picture of its own
        // making for them).
        let art_url = match (wanted(key), tracks.first()) {
            (Wanted::Album(_) | Wanted::Song(_), Some(t)) => &t.art_url,
            _ => art_url,
        };
        let dir = self.offline_dir();
        std::fs::create_dir_all(&dir)?;
        // Listed straight away (not complete yet), so what's saved already plays from here.
        self.offline_edit(|m| {
            let p = OfflinePlaylist {
                key: key.clone(),
                title: title.clone(),
                artist: artist.clone(),
                art_url: art_url.clone(),
                quality: quality.into(),
                tracks: tracks.clone(),
                complete: false,
                saved_at: util::now_secs(),
                listed: *listed,
            };
            match m.playlists.iter_mut().find(|x| x.key == *key) {
                Some(x) => *x = p,
                None => m.playlists.push(p),
            }
        })?;
        let total = tracks.len();
        let tell = |done: usize, current: &str| emit("offline", serde_json::json!({ "key": key, "done": done, "total": total, "current": current }));
        tell(0, "");
        let have = self.offline_read().files;
        let mut res = DownloadResult::default();
        let mut seen = HashSet::new();
        for (i, t) in tracks.iter().enumerate() {
            if self.offline.cancel.load(Ordering::SeqCst) {
                res.cancelled = true;
                break;
            }
            // Saved already, as good as asked for (an original does for MP3 too), or twice in the list.
            let saved = have.get(&t.key).is_some_and(|f| (f.quality == quality || f.quality == "original") && dir.join(&f.file).is_file());
            if saved || !seen.insert(t.key.clone()) {
                res.kept += 1;
                tell(i + 1, &t.title);
                continue;
            }
            // (its file is gone: another copy of it, if Plex has one)
            let got = self.offline_fetch(t, mp3, &dir).or_else(|e| {
                let copies = if no_file(&e) { self.plex_other_copies(t) } else { Vec::new() };
                copies.iter().find_map(|c| self.offline_fetch(c, mp3, &dir).ok()).ok_or(e)
            });
            match got {
                Ok(f) => {
                    res.downloaded += 1;
                    res.bytes += f.size;
                    let k = t.key.clone();
                    self.offline_edit(|m| {
                        if let Some(old) = m.files.insert(k, f.clone()) {
                            if old.file != f.file {
                                let _ = std::fs::remove_file(dir.join(&old.file));
                            }
                        }
                    })?;
                }
                Err(e) => {
                    if self.offline.cancel.load(Ordering::SeqCst) {
                        res.cancelled = true;
                        break;
                    }
                    res.failed += 1;
                    let gone = no_file(&e);
                    if gone {
                        res.gone += 1;
                    }
                    crate::log::error(&format!("offline_download: {}: {e:#}", t.title));
                    if res.error.is_empty() {
                        res.error = if gone {
                            format!("{}: Plex can't find its file on the server.", t.title)
                        } else {
                            format!("{}: {}", t.title, crate::log::shown(&format!("{e:#}")))
                        };
                    }
                }
            }
            tell(i + 1, &t.title);
        }
        let complete = !res.cancelled && res.failed == 0;
        self.offline_edit(|m| {
            if let Some(p) = m.playlists.iter_mut().find(|p| p.key == *key) {
                p.complete = complete;
            }
            prune(m, &dir);
        })?;
        emit("offline", serde_json::json!({ "key": key, "finished": true }));
        Ok(res)
    }

    /// Songs are being downloaded now.
    pub(crate) fn offline_busy(&self) -> bool {
        !util::lock(&self.offline.busy).is_empty()
    }

    /// Fetches one song into `dir`: the original when the player decodes it (unless `mp3`), else
    /// Plex's MP3 320. Written to a .part file first, so a broken download never looks finished.
    fn offline_fetch(&self, t: &PlexTrack, mp3: bool, dir: &Path) -> Result<OfflineFile> {
        let original = !mp3 && !t.stream_url.is_empty() && PLAYABLE.contains(&t.codec.as_str());
        let url = if original { &t.stream_url } else { &t.transcode_url };
        if url.is_empty() || safe_name(&t.key).is_empty() {
            bail!("Plex has no file for it");
        }
        let name = format!("{}.{}", safe_name(&t.key), extension(t, !original));
        let part = dir.join(format!("{name}.part"));
        // A big file on a slow connection takes a while: no overall time limit but an hour.
        let mut resp = self.http.get(url).timeout(Duration::from_secs(3600)).send()?.error_for_status()?;
        let mut out = std::fs::File::create(&part)?;
        let mut buf = vec![0u8; 64 * 1024];
        let mut size = 0u64;
        let copied = (|| -> Result<()> {
            loop {
                if self.offline.cancel.load(Ordering::SeqCst) {
                    bail!("Cancelled");
                }
                let n = resp.read(&mut buf)?;
                if n == 0 {
                    break;
                }
                out.write_all(&buf[..n])?;
                size += n as u64;
            }
            out.flush()?;
            Ok(())
        })();
        drop(out);
        if let Err(e) = copied {
            let _ = std::fs::remove_file(&part);
            return Err(e);
        }
        if size == 0 {
            let _ = std::fs::remove_file(&part);
            bail!("Plex sent an empty file");
        }
        std::fs::rename(&part, dir.join(&name))?;
        Ok(OfflineFile { file: name, size, quality: if mp3 { "mp3".into() } else { "original".into() } })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(key: &str, codec: &str, path: &str) -> PlexTrack {
        PlexTrack { key: key.into(), codec: codec.into(), server_path: path.into(), ..Default::default() }
    }

    fn ask(key: &str, title: &str, listed: u64) -> OfflineAsk {
        OfflineAsk { key: key.into(), title: title.into(), artist: "Ann".into(), quality: "original".into(), listed, ..Default::default() }
    }

    #[test]
    fn saved_names_keep_the_original_extension() {
        assert_eq!(extension(&track("1", "flac", "/music/A/01 Song.FLAC"), false), "flac");
        assert_eq!(extension(&track("1", "alac", ""), false), "m4a");
        assert_eq!(extension(&track("1", "flac", "/music/x.flac"), true), "mp3");
        assert_eq!(safe_name("12/../34"), "1234");
    }

    #[test]
    fn a_song_plex_has_no_file_for_is_told_apart() {
        let sb = crate::testkit::Sandbox::new("offline-404");
        let core = sb.core();
        let server = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = server.local_addr().unwrap();
        std::thread::spawn(move || {
            for status in ["404 Not Found", "500 Internal Server Error"] {
                let (mut c, _) = server.accept().unwrap();
                let _ = c.read(&mut [0u8; 4096]);
                let _ = c.write_all(format!("HTTP/1.1 {status}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").as_bytes());
            }
        });
        let mut t = track("1", "flac", "");
        t.stream_url = format!("http://{addr}/library/parts/1/file.flac?X-Plex-Token=sampleTOKEN1");
        let gone = core.offline_fetch(&t, false, &sb.core().data_dir).unwrap_err();
        assert!(no_file(&gone), "{gone:#}");
        let other = core.offline_fetch(&t, false, &sb.core().data_dir).unwrap_err();
        assert!(!no_file(&other));
        let said = crate::log::shown(&format!("{other:#}"));
        assert!(said.contains("500") && !said.contains("http://") && !said.contains("sampleTOKEN1"), "{said}");
    }

    #[test]
    fn a_missing_song_is_saved_from_its_other_copy() {
        use serde_json::json;
        let song = |key: &str, title: &str, artist: &str, secs: u64, parts: &[&str]| {
            let media: Vec<_> = parts.iter().map(|p| json!({ "audioCodec": "flac", "Part": [{ "key": format!("/library/parts/{p}/file.flac"), "file": format!("/music/{p}.flac") }] })).collect();
            json!({ "ratingKey": key, "title": title, "grandparentTitle": artist, "duration": secs * 1000, "Media": media })
        };
        let (bx, asked) = crate::testkit::plex("offline-copy", move |a| {
            let list = |v: Vec<serde_json::Value>| Some(json!({ "MediaContainer": { "Metadata": v } }).to_string());
            // 1: two files under one song. 2: the good one is a song of its own. 3: only look-alikes.
            let (one, two, three) = (song("1", "One", "Ann", 200, &["dead1", "good1"]), song("2", "Two", "Ann", 200, &["dead2"]), song("3", "Three", "Ann", 200, &["dead3"]));
            match a.path.as_str() {
                "/playlists/9/items" => list(vec![one, two, three]),
                "/library/metadata/1" => list(vec![one]),
                "/library/metadata/2" => list(vec![two]),
                "/library/metadata/3" => list(vec![three]),
                p if p.starts_with("/library/sections/") => match a.get("title").as_deref() {
                    Some("Two") => list(vec![two, song("22", "two", "ann", 202, &["good2"])]),
                    Some("Three") => list(vec![three, song("31", "Three", "Bob", 200, &["bad"]), song("32", "Three (Live)", "Ann", 200, &["bad"]), song("33", "Three", "Ann", 260, &["bad"])]),
                    _ => list(vec![]),
                },
                "/library/parts/good1/file.flac" => Some("first".into()),
                "/library/parts/good2/file.flac" => Some("second".into()),
                "/library/parts/bad/file.flac" => Some("wrong song".into()),
                _ => None,
            }
        });
        let core = bx.core();
        let r = core.offline_download(&ask("9", "Mine", 4), &crate::testkit::quiet()).unwrap();
        assert_eq!((r.downloaded, r.failed, r.gone), (2, 1, 1), "{}", r.error);
        assert_eq!(r.error, "Three: Plex can't find its file on the server.");
        // Plex counts four, and gives three: both are kept, to tell when it really changes.
        let kept = core.offline_state().playlists.remove(0);
        assert_eq!((kept.count, kept.listed), (3, 4));
        let files = core.offline_state().files;
        assert_eq!(std::fs::read_to_string(&files["1"]).unwrap(), "first");
        assert_eq!(std::fs::read_to_string(&files["2"]).unwrap(), "second");
        assert!(!files.contains_key("3"));
        assert!(!asked.lock().unwrap().iter().any(|a| a.path.contains("/parts/bad/")));
    }

    #[test]
    fn albums_and_songs_are_kept_like_playlists() {
        use serde_json::json;
        let song = |key: &str, title: &str| {
            json!({ "ratingKey": key, "title": title, "grandparentTitle": "Ann", "parentTitle": "First", "parentRatingKey": "50", "duration": 200000,
                "Media": [{ "audioCodec": "flac", "Part": [{ "key": format!("/library/parts/{key}/file.flac"), "file": format!("/music/{key}.flac") }] }] })
        };
        let (bx, _) = crate::testkit::plex("offline-album", move |a| {
            let list = |v: Vec<serde_json::Value>| Some(json!({ "MediaContainer": { "Metadata": v } }).to_string());
            match a.path.as_str() {
                "/library/metadata/50/children" => list(vec![song("1", "One"), song("2", "Two")]),
                "/library/metadata/2" => list(vec![song("2", "Two")]),
                "/library/metadata/3" => list(vec![]),
                p if p.starts_with("/library/parts/") => Some(p.into()),
                _ => None,
            }
        });
        let core = bx.core();
        let quiet = crate::testkit::quiet();
        let r = core.offline_download(&OfflineAsk { art_url: "data:image/jpeg;base64,xx".into(), ..ask("album:plex:50", "First", 0) }, &quiet).unwrap();
        assert_eq!((r.downloaded, r.failed), (2, 0), "{}", r.error);
        // A song of that album, downloaded by itself: it's here already.
        let r = core.offline_download(&ask("song:2", "Two", 0), &quiet).unwrap();
        assert_eq!((r.downloaded, r.kept), (0, 1));
        let s = core.offline_state();
        let has: Vec<_> = s.playlists.iter().map(|p| (p.key.as_str(), p.title.as_str(), p.artist.as_str(), p.count, p.complete)).collect();
        assert_eq!(has, [("album:plex:50", "First", "Ann", 2, true), ("song:2", "Two", "Ann", 1, true)]);
        assert!(!s.playlists[0].art_url.starts_with("data:"));
        assert_eq!(core.offline_tracks("album:plex:50").unwrap().len(), 2);
        // The album goes, and the song stays.
        core.offline_remove("album:plex:50").unwrap();
        assert_eq!(core.offline_state().files.keys().collect::<Vec<_>>(), ["2"]);
        // One that's gone from Plex isn't listed as a download.
        assert!(core.offline_download(&ask("song:3", "Three", 0), &quiet).is_err());
        assert_eq!(core.offline_state().playlists.len(), 1);
    }

    #[test]
    fn songs_no_playlist_keeps_are_deleted() {
        let dir = std::env::temp_dir().join(format!("plexhub-offline-{}", util::new_id()));
        std::fs::create_dir_all(&dir).unwrap();
        for f in ["1.flac", "2.mp3", "3.flac.part"] {
            std::fs::write(dir.join(f), b"x").unwrap();
        }
        let mut m = Manifest::default();
        m.playlists.push(OfflinePlaylist { key: "p".into(), tracks: vec![track("1", "flac", "")], ..Default::default() });
        m.files.insert("1".into(), OfflineFile { file: "1.flac".into(), size: 1, quality: "original".into() });
        m.files.insert("2".into(), OfflineFile { file: "2.mp3".into(), size: 1, quality: "mp3".into() });
        prune(&mut m, &dir);
        assert!(dir.join("1.flac").is_file());
        assert!(!dir.join("2.mp3").exists() && !dir.join("3.flac.part").exists());
        assert_eq!(m.files.len(), 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn saved_song_links_leave_the_sign_in_out_of_the_file() {
        let sb = crate::testkit::Sandbox::new("offline-token");
        let core = sb.core();
        core.update_settings(|s| s.plex.server_token = "serverTOKEN123".into()).unwrap();
        let link = "http://10.0.0.5:32400/library/parts/1/file.flac?X-Plex-Token=serverTOKEN123";
        core.offline_edit(|m| {
            let mut t = track("1", "flac", "");
            t.stream_url = link.into();
            m.playlists.push(OfflinePlaylist { key: "p".into(), art_url: format!("{link}&art"), tracks: vec![t], ..Default::default() })
        })
        .unwrap();
        let file = std::fs::read_to_string(core.data_dir.join(MANIFEST)).unwrap();
        assert!(!file.contains("serverTOKEN123"));
        assert_eq!(core.offline_tracks("p").unwrap()[0].stream_url, link);
        // Signed in again with a new sign-in: the saved links use it.
        core.update_settings(|s| s.plex.server_token = "newerTOKEN456".into()).unwrap();
        assert!(core.offline_tracks("p").unwrap()[0].stream_url.ends_with("X-Plex-Token=newerTOKEN456"));
    }
}
