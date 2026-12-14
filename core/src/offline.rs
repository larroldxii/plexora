//! Playlists kept on this device, to play with no server and without streaming ("Download" on a
//! playlist's page). Each song is saved once in offline/ (named by its Plex ratingKey, so a song in
//! two playlists is kept once): the original file, or Plex's MP3 320 when that's asked for (smaller)
//! or the player can't decode the original. offline.json lists the playlists with their songs, so
//! their pages and the player work with no server, and the files.
//!
//! A download doesn't take the app's job slot (begin_job): it runs alongside the library refresh
//! and the rest, one playlist at a time, and can be cancelled. Running it again for the same
//! playlist brings it up to date: new songs are fetched, songs no longer in any kept playlist go.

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

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct OfflinePlaylist {
    pub key: String,
    pub title: String,
    pub art_url: String,
    /// "original" or "mp3".
    pub quality: String,
    pub tracks: Vec<PlexTrack>,
    /// Every song is saved (false while downloading, or after some failed or it was cancelled).
    pub complete: bool,
    pub saved_at: u64,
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

/// A kept playlist, for the UI.
#[derive(Serialize, Clone, Debug, Default)]
pub struct OfflineSummary {
    pub key: String,
    pub title: String,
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
}

/// What's kept on this device.
#[derive(Serialize, Clone, Debug, Default)]
pub struct OfflineState {
    pub playlists: Vec<OfflineSummary>,
    /// Song (ratingKey) -> the saved file's path, which the player plays instead of streaming.
    pub files: HashMap<String, String>,
    /// Bytes used in all.
    pub size: u64,
    /// The playlist being downloaded now ("" when none).
    pub busy: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct DownloadResult {
    /// Songs fetched now, songs that were saved already, and songs that couldn't be fetched.
    pub downloaded: usize,
    pub kept: usize,
    pub failed: usize,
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

/// Deletes saved songs that no kept playlist has any more, and leftovers of broken downloads.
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
                    art_url: p.art_url.clone(),
                    quality: p.quality.clone(),
                    count: p.tracks.len(),
                    saved: saved.len(),
                    size: saved.iter().map(|f| f.size).sum(),
                    duration: p.tracks.iter().map(|t| t.duration).sum(),
                    complete: p.complete && saved.len() == p.tracks.len(),
                    saved_at: p.saved_at,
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

    /// A kept playlist's songs, as they were when it was downloaded (for its page with no server).
    pub fn offline_tracks(&self, key: &str) -> Option<Vec<PlexTrack>> {
        let _g = util::lock(&self.offline.lock);
        self.offline_read().playlists.into_iter().find(|p| p.key == key).map(|p| p.tracks)
    }

    pub fn offline_cancel(&self) {
        self.offline.cancel.store(true, Ordering::SeqCst);
    }

    /// Stops keeping a playlist: its songs go, unless another kept playlist has them.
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

    /// Saves a playlist's songs on this device (or brings a kept one up to date). `quality`:
    /// "original" or "mp3". Progress comes as "offline" events: { key, done, total, current }, and
    /// { key, finished: true } at the end.
    pub fn offline_download(&self, key: &str, title: &str, art_url: &str, quality: &str, emit: &Emit) -> Result<DownloadResult> {
        {
            let mut busy = util::lock(&self.offline.busy);
            if !busy.is_empty() {
                bail!("Another playlist is downloading. Wait for it to finish, or cancel it.");
            }
            *busy = key.to_string();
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
        let tracks = self.plex_playlist_tracks(key).context("Couldn't read the playlist from Plex")?;
        let dir = self.offline_dir();
        std::fs::create_dir_all(&dir)?;
        // Listed straight away (not complete yet), so what's saved already plays from here.
        self.offline_edit(|m| {
            let p = OfflinePlaylist {
                key: key.into(),
                title: title.into(),
                art_url: art_url.into(),
                quality: quality.into(),
                tracks: tracks.clone(),
                complete: false,
                saved_at: util::now_secs(),
            };
            match m.playlists.iter_mut().find(|x| x.key == key) {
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
            match self.offline_fetch(t, mp3, &dir) {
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
                    if res.error.is_empty() {
                        res.error = format!("{}: {e:#}", t.title);
                    }
                }
            }
            tell(i + 1, &t.title);
        }
        let complete = !res.cancelled && res.failed == 0;
        self.offline_edit(|m| {
            if let Some(p) = m.playlists.iter_mut().find(|p| p.key == key) {
                p.complete = complete;
            }
            prune(m, &dir);
        })?;
        emit("offline", serde_json::json!({ "key": key, "finished": true }));
        Ok(res)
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

    #[test]
    fn saved_names_keep_the_original_extension() {
        assert_eq!(extension(&track("1", "flac", "/music/A/01 Song.FLAC"), false), "flac");
        assert_eq!(extension(&track("1", "alac", ""), false), "m4a");
        assert_eq!(extension(&track("1", "flac", "/music/x.flac"), true), "mp3");
        assert_eq!(safe_name("12/../34"), "1234");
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
