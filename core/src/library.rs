//! The music library on the NAS: scanning, the cached index, albums, tags and cover art.

use crate::tags::{self, TagEdit};
use crate::{art, codec, pathfmt, progress, util, Core, Emit};
use anyhow::{bail, Result};
use base64::Engine;
use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Instant;
use walkdir::WalkDir;

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct Track {
    pub path: String,
    /// Folder relative to the library root, '/'-separated. Also the album id.
    pub rel_dir: String,
    pub file: String,
    pub size: u64,
    pub mtime: u64,
    /// When the file was created where it is (0: the file system doesn't say).
    pub ctime: u64,
    /// When Plexora first found it in the library (0: it was there at the first scan).
    pub seen: u64,
    pub codec: String,
    pub lossless: bool,
    pub sample_rate: u32,
    pub bit_depth: u32,
    pub bitrate: u32,
    pub duration: f64,
    pub title: String,
    pub artist: String,
    pub album_artist: String,
    pub album: String,
    pub genre: String,
    pub year: u32,
    pub track: u32,
    pub track_total: u32,
    pub disc: u32,
    pub disc_total: u32,
    pub has_art: bool,
    pub mb_album_id: String,
    /// Set when the tags couldn't be read.
    pub error: String,
}

impl Track {
    pub fn from_file(path: &Path, rel_dir: String, size: u64, mtime: u64) -> Track {
        let mut t = Track {
            path: path.to_string_lossy().into_owned(),
            rel_dir,
            file: path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(),
            size,
            mtime,
            ..Default::default()
        };
        match tags::read(path) {
            Ok(r) => {
                t.codec = r.codec;
                t.sample_rate = r.sample_rate;
                t.bit_depth = r.bit_depth;
                t.bitrate = r.bitrate;
                t.duration = r.duration;
                t.title = r.title;
                t.artist = r.artist;
                t.album_artist = r.album_artist;
                t.album = r.album;
                t.genre = r.genre;
                t.year = r.year;
                t.track = r.track;
                t.track_total = r.track_total;
                t.disc = r.disc;
                t.disc_total = r.disc_total;
                t.has_art = r.has_art;
                t.mb_album_id = r.mb_album_id;
            }
            Err(e) => {
                t.codec = codec::codec_from_ext(&util::ext_lower(path));
                t.error = format!("{e}");
            }
        }
        t.lossless = codec::is_lossless(&t.codec);
        t
    }

    /// Read a file on disk (stat + tags).
    pub fn load(path: &Path, rel_dir: String) -> Option<Track> {
        let md = fs::metadata(path).ok()?;
        let mut t = Track::from_file(path, rel_dir, md.len(), util::mtime_secs(&md));
        t.ctime = util::ctime_secs(&md);
        Some(t)
    }

    /// When it came into the library, for "Recently added": when Plexora found it there, else
    /// (it was there from the start) when the file was created there, else its modified date. Not
    /// the modified date first: music copied or downloaded keeps the date it was made, so a new
    /// album would look years old; and a retag shouldn't make an album new.
    pub fn added_at(&self) -> u64 {
        if self.seen > 0 {
            self.seen
        } else if self.ctime > 0 {
            self.ctime
        } else {
            self.mtime
        }
    }

    pub fn stem(&self) -> String {
        Path::new(&self.file).file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default()
    }

    pub fn fields<'a>(&'a self, stem: &'a str) -> pathfmt::Fields<'a> {
        pathfmt::Fields {
            artist: &self.artist,
            album_artist: &self.album_artist,
            album: &self.album,
            title: &self.title,
            genre: &self.genre,
            year: self.year,
            track: self.track,
            disc: self.disc,
            disc_total: self.disc_total,
            fallback_title: stem,
        }
    }

    pub fn display_artist(&self) -> &str {
        if !self.album_artist.is_empty() {
            &self.album_artist
        } else if !self.artist.is_empty() {
            &self.artist
        } else {
            "Unknown Artist"
        }
    }

    pub fn hires(&self) -> bool {
        self.lossless && (self.sample_rate > 48_000 || self.bit_depth > 16)
    }
}

#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
pub struct Library {
    pub root: String,
    pub scanned_at: u64,
    pub tracks: Vec<Track>,
    /// Image files found in each folder (folder rel path -> file names).
    pub dir_images: BTreeMap<String, Vec<String>>,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct AlbumSummary {
    pub id: String,
    pub artist: String,
    pub album: String,
    pub year: u32,
    pub genre: String,
    pub tracks: usize,
    pub duration: f64,
    pub size: u64,
    pub formats: Vec<String>,
    pub lossless: bool,
    pub hires: bool,
    pub has_art: bool,
    pub has_folder_jpg: bool,
    pub dir: String,
    /// Newest file date in the album (seconds), used for "Recently added".
    pub added: u64,
}

/// One row of the Tracks table (kept small: big libraries have tens of thousands).
#[derive(Serialize, Clone, Debug)]
pub struct TrackRow {
    pub path: String,
    pub album_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub year: u32,
    pub track: u32,
    pub disc: u32,
    pub duration: f64,
    pub codec: String,
    pub sample_rate: u32,
    pub bit_depth: u32,
    pub bitrate: u32,
    pub size: u64,
    /// A library browsed in Plex: the song's Plex key, its rating (0 to 10, half stars) and how
    /// many times it's been played. Empty and 0 for the library folder's songs.
    pub key: String,
    pub rating: u32,
    pub plays: u32,
    /// When it was added (Plex's date, or Track::added_at), for Recently added.
    pub added: u64,
}

#[derive(Serialize, Clone, Debug)]
pub struct AlbumDetail {
    pub album: AlbumSummary,
    pub tracks: Vec<Track>,
    pub art_file: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct ScanSummary {
    pub tracks: usize,
    pub albums: usize,
    pub added: usize,
    pub removed: usize,
    pub unreadable: usize,
    pub seconds: f64,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct FolderArtResult {
    pub written: usize,
    pub skipped: usize,
    pub no_art: usize,
    pub failed: Vec<String>,
}

pub enum ArtSource {
    File(PathBuf),
    Embedded(PathBuf),
}

impl ArtSource {
    pub fn path(&self) -> &Path {
        match self {
            ArtSource::File(p) | ArtSource::Embedded(p) => p,
        }
    }

    pub fn bytes(&self) -> Option<Vec<u8>> {
        match self {
            ArtSource::File(p) => fs::read(p).ok(),
            ArtSource::Embedded(p) => tags::first_picture(p),
        }
    }

    pub fn cache_key(&self) -> String {
        let p = self.path();
        let (len, m) = fs::metadata(p).map(|md| (md.len(), util::mtime_secs(&md))).unwrap_or((0, 0));
        format!("{}|{len}|{m}", p.to_string_lossy())
    }
}

/// Pixel size of an image, read from its header.
pub fn image_dims(bytes: &[u8]) -> Option<(u32, u32)> {
    image::ImageReader::new(std::io::Cursor::new(bytes)).with_guessed_format().ok()?.into_dimensions().ok()
}

/// The largest of several cover sources, compared by pixel size: (image bytes, width, height).
/// Reads every source, so call it without holding the library lock.
pub fn largest_art(sources: &[ArtSource]) -> Option<(Vec<u8>, u32, u32)> {
    let mut best: Option<(Vec<u8>, u32, u32)> = None;
    for s in sources {
        let Some(bytes) = s.bytes() else { continue };
        let Some((w, h)) = image_dims(&bytes) else { continue };
        if best.as_ref().map_or(true, |b| w.min(h) > b.1.min(b.2)) {
            best = Some((bytes, w, h));
        }
    }
    best
}

/// Album ids are folder paths; the library root itself is shown as "/".
pub fn norm_id(id: &str) -> &str {
    if id == "/" {
        ""
    } else {
        id.trim_matches('/')
    }
}

fn most_common<'a>(items: impl Iterator<Item = &'a str>) -> String {
    let mut counts: Vec<(&str, usize)> = Vec::new();
    for s in items {
        if s.is_empty() {
            continue;
        }
        match counts.iter_mut().find(|(k, _)| *k == s) {
            Some(e) => e.1 += 1,
            None => counts.push((s, 1)),
        }
    }
    let mut best: Option<(&str, usize)> = None;
    for (k, n) in counts {
        if best.map_or(true, |(_, bn)| n > bn) {
            best = Some((k, n));
        }
    }
    best.map(|(k, _)| k.to_string()).unwrap_or_default()
}

impl Library {
    pub fn load(path: &Path) -> Library {
        fs::read(path).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
    }

    pub fn save(&self, path: &Path) -> Result<()> {
        util::write_atomic(path, &serde_json::to_vec(self)?)?;
        Ok(())
    }

    pub fn root_path(&self) -> PathBuf {
        PathBuf::from(&self.root)
    }

    pub fn dir_path(&self, rel_dir: &str) -> PathBuf {
        util::join_rel(&self.root_path(), rel_dir)
    }

    pub fn has_folder_jpg(&self, rel_dir: &str) -> bool {
        self.dir_images
            .get(rel_dir)
            .map_or(false, |v| v.iter().any(|n| n.eq_ignore_ascii_case("folder.jpg")))
    }

    pub fn art_file(&self, rel_dir: &str) -> Option<String> {
        self.dir_images.get(rel_dir).and_then(|v| util::pick_cover(v)).cloned()
    }

    /// Where to get an album's cover. `for_folder_jpg` prefers the embedded/original art over an
    /// existing folder.jpg so we never shrink a shrunken copy.
    pub fn art_source(&self, rel_dir: &str, for_folder_jpg: bool) -> Option<ArtSource> {
        let dir = self.dir_path(rel_dir);
        let images = self.dir_images.get(rel_dir).cloned().unwrap_or_default();
        let embedded = self
            .tracks
            .iter()
            .filter(|t| t.rel_dir == rel_dir && t.has_art)
            .min_by_key(|t| (t.disc, t.track))
            .map(|t| ArtSource::Embedded(PathBuf::from(&t.path)));
        if for_folder_jpg {
            let non_folder: Vec<String> =
                images.iter().filter(|n| !n.eq_ignore_ascii_case("folder.jpg")).cloned().collect();
            if let Some(e) = embedded {
                return Some(e);
            }
            if let Some(n) = util::pick_cover(&non_folder) {
                return Some(ArtSource::File(dir.join(n)));
            }
            return util::pick_cover(&images).map(|n| ArtSource::File(dir.join(n)));
        }
        if let Some(n) = util::pick_cover(&images) {
            return Some(ArtSource::File(dir.join(n)));
        }
        embedded
    }

    /// Every place an album's cover might come from: an embedded picture (the given track's when it
    /// has one, else the album's first track with one) and each cover-named image in its folder.
    pub fn art_candidates(&self, rel_dir: &str, track_path: Option<&str>) -> Vec<ArtSource> {
        let mut v = Vec::new();
        let own = track_path.and_then(|p| {
            let k = util::path_key(p);
            self.tracks.iter().find(|t| t.has_art && util::path_key(&t.path) == k)
        });
        let first = || self.tracks.iter().filter(|t| t.rel_dir == rel_dir && t.has_art).min_by_key(|t| (t.disc, t.track));
        if let Some(t) = own.or_else(first) {
            v.push(ArtSource::Embedded(PathBuf::from(&t.path)));
        }
        let dir = self.dir_path(rel_dir);
        if let Some(names) = self.dir_images.get(rel_dir) {
            v.extend(util::cover_files(names).into_iter().map(|n| ArtSource::File(dir.join(n))));
        }
        v
    }

    fn summarize(&self, dir: &str, ts: &[&Track]) -> AlbumSummary {
        let album_artists: Vec<&str> = ts.iter().map(|t| t.album_artist.as_str()).filter(|s| !s.is_empty()).collect();
        let artist = if !album_artists.is_empty() {
            most_common(album_artists.into_iter())
        } else {
            let distinct: HashSet<&str> = ts.iter().map(|t| t.artist.as_str()).filter(|s| !s.is_empty()).collect();
            if distinct.len() > 1 && ts.len() > 2 && distinct.len() * 2 > ts.len() {
                "Various Artists".to_string()
            } else {
                most_common(ts.iter().map(|t| t.artist.as_str()))
            }
        };
        let artist = if artist.is_empty() { "Unknown Artist".to_string() } else { artist };
        let mut album = most_common(ts.iter().map(|t| t.album.as_str()));
        if album.is_empty() {
            album = dir.rsplit('/').next().filter(|s| !s.is_empty()).unwrap_or("Unknown Album").to_string();
        }
        let mut formats: Vec<String> = Vec::new();
        for t in ts {
            let f = t.codec.to_uppercase();
            if !formats.contains(&f) {
                formats.push(f);
            }
        }
        AlbumSummary {
            id: if dir.is_empty() { "/".to_string() } else { dir.to_string() },
            artist,
            album,
            year: ts.iter().map(|t| t.year).max().unwrap_or(0),
            genre: most_common(ts.iter().map(|t| t.genre.as_str())),
            tracks: ts.len(),
            duration: ts.iter().map(|t| t.duration).sum(),
            size: ts.iter().map(|t| t.size).sum(),
            formats,
            lossless: ts.iter().all(|t| t.lossless),
            hires: ts.iter().any(|t| t.hires()),
            has_art: self.art_file(dir).is_some() || ts.iter().any(|t| t.has_art),
            has_folder_jpg: self.has_folder_jpg(dir),
            dir: self.dir_path(dir).to_string_lossy().into_owned(),
            added: ts.iter().map(|t| t.added_at()).max().unwrap_or(0),
        }
    }

    pub fn albums(&self) -> Vec<AlbumSummary> {
        let mut groups: BTreeMap<&str, Vec<&Track>> = BTreeMap::new();
        for t in &self.tracks {
            groups.entry(t.rel_dir.as_str()).or_default().push(t);
        }
        let mut out: Vec<AlbumSummary> = groups.iter().map(|(d, ts)| self.summarize(d, ts)).collect();
        out.sort_by(|a, b| {
            a.artist
                .to_lowercase()
                .cmp(&b.artist.to_lowercase())
                .then(a.year.cmp(&b.year))
                .then(a.album.to_lowercase().cmp(&b.album.to_lowercase()))
        });
        out
    }

    pub fn album(&self, id: &str) -> Option<AlbumSummary> {
        let id = norm_id(id);
        let ts: Vec<&Track> = self.tracks.iter().filter(|t| t.rel_dir == id).collect();
        if ts.is_empty() {
            None
        } else {
            Some(self.summarize(id, &ts))
        }
    }

    pub fn album_tracks(&self, id: &str) -> Vec<Track> {
        let id = norm_id(id);
        let mut v: Vec<Track> = self.tracks.iter().filter(|t| t.rel_dir == id).cloned().collect();
        sort_tracks(&mut v);
        v
    }

    /// Files read again (retagged) keep when they were first found; files new to the library
    /// (imported, moved in) are found now.
    pub fn upsert_many(&mut self, items: Vec<Track>) {
        let mut idx: HashMap<String, usize> =
            self.tracks.iter().enumerate().map(|(i, t)| (util::path_key(&t.path), i)).collect();
        let now = util::now_secs();
        for mut t in items {
            let k = util::path_key(&t.path);
            match idx.get(&k) {
                Some(&i) => {
                    if t.seen == 0 {
                        t.seen = self.tracks[i].seen;
                    }
                    self.tracks[i] = t;
                }
                None => {
                    if t.seen == 0 {
                        t.seen = now;
                    }
                    idx.insert(k, self.tracks.len());
                    self.tracks.push(t);
                }
            }
        }
    }

    pub fn remove_paths(&mut self, paths: &HashSet<String>) {
        self.tracks.retain(|t| !paths.contains(&util::path_key(&t.path)));
    }

    /// Re-list the images in one folder.
    pub fn refresh_dir_images(&mut self, rel_dir: &str) {
        let dir = self.dir_path(rel_dir);
        let mut names: Vec<String> = fs::read_dir(&dir)
            .map(|rd| {
                rd.filter_map(|e| e.ok())
                    .filter(|e| e.path().is_file() && util::is_image(&e.path()))
                    .map(|e| e.file_name().to_string_lossy().into_owned())
                    .collect()
            })
            .unwrap_or_default();
        names.sort();
        if names.is_empty() {
            self.dir_images.remove(rel_dir);
        } else {
            self.dir_images.insert(rel_dir.to_string(), names);
        }
    }
}

pub fn sort_tracks(v: &mut [Track]) {
    v.sort_by(|a, b| {
        (a.disc.max(1), a.track, a.file.to_lowercase()).cmp(&(b.disc.max(1), b.track, b.file.to_lowercase()))
    });
}

/// A music file found in the library folder: its path, folder (relative), size, modified date and
/// created date.
type Found = (PathBuf, String, u64, u64, u64);

/// List the library folder: its music files, and each folder's pictures (sorted). Reads no tags.
fn walk(root: &Path, emit: &Emit, cancelled: &(dyn Fn() -> bool + Sync)) -> Result<(Vec<Found>, BTreeMap<String, Vec<String>>)> {
    let mut found: Vec<Found> = Vec::new();
    let mut images: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let walker = WalkDir::new(root).follow_links(false).into_iter().filter_entry(|e| e.depth() == 0 || !util::skip_name(e.file_name()));
    for entry in walker {
        if cancelled() {
            bail!("Cancelled");
        }
        let Ok(entry) = entry else { continue };
        if !entry.file_type().is_file() {
            continue;
        }
        let p = entry.path();
        let rel_dir = p.parent().map(|d| util::rel_string(root, d)).unwrap_or_default();
        if util::is_audio(p) {
            let Ok(md) = entry.metadata() else { continue };
            if found.len() % 250 == 0 {
                progress(emit, "scan", "Finding music files", found.len(), 0, &rel_dir);
            }
            found.push((p.to_path_buf(), rel_dir, md.len(), util::mtime_secs(&md), util::ctime_secs(&md)));
        } else if util::is_image(p) {
            images.entry(rel_dir).or_default().push(entry.file_name().to_string_lossy().into_owned());
        }
    }
    for v in images.values_mut() {
        v.sort();
    }
    Ok((found, images))
}

/// Whether the index still matches the folder as listed: the same music files (same size and
/// dates, in the same folders) and the same pictures. (An index from before created dates were
/// kept doesn't: the scan then fills them in, reading no tags.)
fn index_matches(lib: &Library, found: &[Found], images: &BTreeMap<String, Vec<String>>) -> bool {
    if lib.tracks.len() != found.len() || lib.dir_images != *images {
        return false;
    }
    let known: HashMap<&str, &Track> = lib.tracks.iter().map(|t| (t.path.as_str(), t)).collect();
    found.iter().all(|(p, rel, size, mtime, ctime)| {
        known
            .get(p.to_string_lossy().as_ref())
            .is_some_and(|t| t.size == *size && t.mtime == *mtime && t.ctime == *ctime && t.rel_dir == *rel)
    })
}

/// Walk the library and build a fresh index, reusing entries whose size and date haven't changed.
/// Files the index didn't have are found now (unless this is the first scan: they were all there
/// already); files read again keep when they were found.
pub fn scan(root: &Path, prev: &Library, emit: &Emit, cancelled: &(dyn Fn() -> bool + Sync)) -> Result<Library> {
    let (found, images) = walk(root, emit, cancelled)?;
    let prev_map: HashMap<&str, &Track> = prev.tracks.iter().map(|t| (t.path.as_str(), t)).collect();
    let now = if prev.tracks.is_empty() { 0 } else { util::now_secs() };
    let total = found.len();
    let done = AtomicUsize::new(0);
    let tracks: Vec<Option<Track>> = found
        .par_iter()
        .map(|(p, rel, size, mtime, ctime)| {
            if cancelled() {
                return None;
            }
            let key = p.to_string_lossy();
            let old = prev_map.get(key.as_ref());
            let mut t = match old {
                Some(old) if old.size == *size && old.mtime == *mtime && old.rel_dir == *rel => (*old).clone(),
                _ => Track::from_file(p, rel.clone(), *size, *mtime),
            };
            t.ctime = *ctime;
            t.seen = old.map_or(now, |o| o.seen);
            let n = done.fetch_add(1, Ordering::Relaxed) + 1;
            if n % 40 == 0 || n == total {
                progress(emit, "scan", "Reading tags", n, total, &t.file);
            }
            Some(t)
        })
        .collect();
    if cancelled() {
        bail!("Cancelled");
    }
    let mut tracks: Vec<Track> = tracks.into_iter().flatten().collect();
    tracks.sort_by(|a, b| a.path.cmp(&b.path));
    Ok(Library { root: root.to_string_lossy().into_owned(), scanned_at: util::now_secs(), tracks, dir_images: images })
}

impl Core {
    pub fn scan_library(&self, emit: &Emit) -> Result<ScanSummary> {
        if self.library_source() == crate::plexlib::LibrarySource::Plex {
            return self.plex_lib_refresh(emit);
        }
        let _job = self.begin_job("Library scan")?;
        let root = self.library_root()?;
        let t0 = Instant::now();
        let root_s = root.to_string_lossy().into_owned();
        let cancelled = || self.cancelled();
        let (new, added, removed) = {
            let prev = self.library.read().unwrap_or_else(|e| e.into_inner());
            let empty = Library::default();
            let base = if prev.root == root_s { &*prev } else { &empty };
            let new = scan(&root, base, emit, &cancelled)?;
            let old: HashSet<&str> = base.tracks.iter().map(|t| t.path.as_str()).collect();
            let now: HashSet<&str> = new.tracks.iter().map(|t| t.path.as_str()).collect();
            let added = now.difference(&old).count();
            let removed = old.difference(&now).count();
            (new, added, removed)
        };
        let summary = ScanSummary {
            tracks: new.tracks.len(),
            albums: new.tracks.iter().map(|t| t.rel_dir.as_str()).collect::<HashSet<_>>().len(),
            added,
            removed,
            unreadable: new.tracks.iter().filter(|t| !t.error.is_empty()).count(),
            seconds: t0.elapsed().as_secs_f64(),
        };
        *self.library.write().unwrap_or_else(|e| e.into_inner()) = new;
        self.save_library()?;
        progress(emit, "scan", "done", summary.tracks, summary.tracks, "");
        emit("library-changed", serde_json::json!({}));
        Ok(summary)
    }

    /// Music copied into the library folder (or removed, or retagged) since the last scan turns
    /// up by itself: the folder is listed (a few seconds, no tags read), and only when it differs
    /// from the index is it scanned, reading just the files that changed. Nothing happens when
    /// the library is Plex's, the folder can't be reached (the NAS asleep, say), or another job is
    /// running. Returns the scan's summary when there was one.
    pub fn library_check(&self, emit: &Emit) -> Result<Option<ScanSummary>> {
        if self.library_source() != crate::plexlib::LibrarySource::Local || self.current_job().is_some() {
            return Ok(None);
        }
        // One check at a time (the timer and the window coming to the front can coincide).
        if self.lib_checking.swap(true, Ordering::SeqCst) {
            return Ok(None);
        }
        struct Done<'a>(&'a std::sync::atomic::AtomicBool);
        impl Drop for Done<'_> {
            fn drop(&mut self) {
                self.0.store(false, Ordering::SeqCst);
            }
        }
        let _done = Done(&self.lib_checking);
        let Ok(root) = self.library_root() else { return Ok(None) };
        let quiet: &Emit = &|_: &str, _: serde_json::Value| {};
        let (found, images) = walk(&root, quiet, &|| false)?;
        {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            if lib.root == root.to_string_lossy() && index_matches(&lib, &found, &images) {
                return Ok(None);
            }
        }
        if self.current_job().is_some() {
            return Ok(None);
        }
        self.scan_library(emit).map(Some)
    }

    pub fn albums(&self) -> Vec<AlbumSummary> {
        self.library.read().unwrap_or_else(|e| e.into_inner()).albums()
    }

    pub fn track_rows(&self) -> Vec<TrackRow> {
        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        lib.tracks
            .iter()
            .map(|t| TrackRow {
                path: t.path.clone(),
                album_id: if t.rel_dir.is_empty() { "/".to_string() } else { t.rel_dir.clone() },
                title: if t.title.is_empty() { t.stem() } else { t.title.clone() },
                artist: if t.artist.is_empty() { t.display_artist().to_string() } else { t.artist.clone() },
                album: t.album.clone(),
                year: t.year,
                track: t.track,
                disc: t.disc,
                duration: t.duration,
                codec: t.codec.clone(),
                sample_rate: t.sample_rate,
                bit_depth: t.bit_depth,
                bitrate: t.bitrate,
                size: t.size,
                key: String::new(),
                rating: 0,
                plays: 0,
                added: t.added_at(),
            })
            .collect()
    }

    pub fn album_detail(&self, id: &str) -> Result<AlbumDetail> {
        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        let Some(album) = lib.album(id) else { bail!("Album not found — try rescanning the library.") };
        Ok(AlbumDetail {
            tracks: lib.album_tracks(id),
            art_file: lib.art_file(norm_id(id)).unwrap_or_default(),
            album,
        })
    }

    /// Small square JPEG of an album's cover as a data: URL (cached on disk).
    pub fn album_art(&self, id: &str, size: u32) -> Result<Option<String>> {
        // An album of the library browsed in Plex: Plex's cover (a URL, not a data: URL).
        if let Some(rk) = id.strip_prefix(crate::plexlib::PREFIX) {
            return Ok(self.plex_lib_art(rk, size));
        }
        let src = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            lib.art_source(norm_id(id), false)
        };
        let Some(src) = src else { return Ok(None) };
        let size = size.clamp(64, 1200);
        let key = util::sha1_hex(&format!("{}|{size}", src.cache_key()));
        let cache = self.cache_dir("thumbs").join(format!("{key}.jpg"));
        let jpg = match fs::read(&cache) {
            Ok(b) => b,
            Err(_) => {
                let Some(bytes) = src.bytes() else { return Ok(None) };
                let Ok(jpg) = art::square_jpeg(&bytes, size, 82) else { return Ok(None) };
                let _ = util::write_atomic(&cache, &jpg);
                jpg
            }
        };
        Ok(Some(format!("data:image/jpeg;base64,{}", base64::engine::general_purpose::STANDARD.encode(jpg))))
    }

    /// Image file -> data URL preview (used when picking a new cover).
    pub fn image_preview(&self, path: &str) -> Result<String> {
        let bytes = fs::read(path)?;
        let jpg = art::square_jpeg(&bytes, 300, 85)?;
        Ok(format!("data:image/jpeg;base64,{}", base64::engine::general_purpose::STANDARD.encode(jpg)))
    }

    /// A cover from the web (a Plex server's), as a small data URL the page can read the colours of:
    /// a server that doesn't let the page read its pixels (no CORS for the app's origin) still
    /// gives them to the app. `size`: the whole cover instead, at most that big (Share). Only http(s) links, and only pictures.
    pub fn cover_sample(&self, url: &str, size: Option<u32>) -> Result<String> {
        let u = url.trim();
        if !(u.starts_with("http://") || u.starts_with("https://")) {
            bail!("not a web link");
        }
        let bytes = self.http.get(u).timeout(std::time::Duration::from_secs(15)).send()?.error_for_status()?.bytes()?;
        let jpg = match size {
            Some(max) => art::fit_jpeg(&bytes, max.clamp(32, 2000), 90)?,
            None => art::square_jpeg(&bytes, 32, 90)?,
        };
        Ok(format!("data:image/jpeg;base64,{}", base64::engine::general_purpose::STANDARD.encode(jpg)))
    }

    /// The sharpest cover we have for a library file, for the full-screen player, as a data: URL:
    /// the largest of its embedded picture and the cover images in its folder (such as a cover.jpg
    /// saved by "Find bigger covers"). Sent untouched when it's at most `max` pixels, else shrunk
    /// to fit. None when the file isn't in the library or has no art.
    pub fn track_art_hd(&self, path: &str, max: u32) -> Result<Option<String>> {
        let sources = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            let key = util::path_key(path);
            match lib.tracks.iter().find(|t| util::path_key(&t.path) == key) {
                Some(t) => lib.art_candidates(&t.rel_dir, Some(&t.path)),
                None => return Ok(None),
            }
        };
        let Some((bytes, w, h)) = largest_art(&sources) else { return Ok(None) };
        let (mime, out) = match image::guess_format(&bytes) {
            Ok(f @ (image::ImageFormat::Jpeg | image::ImageFormat::Png | image::ImageFormat::WebP)) if w <= max && h <= max => {
                (f.to_mime_type(), bytes)
            }
            _ => ("image/jpeg", art::fit_jpeg(&bytes, max, 92)?),
        };
        Ok(Some(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(out))))
    }

    /// Re-read files after their tags changed (or they moved) and update the index.
    pub fn refresh_paths(&self, paths: &[String]) {
        let Ok(root) = self.library_root() else { return };
        let root_key = util::path_key(&root.to_string_lossy());
        let mut fresh = Vec::new();
        let mut gone = HashSet::new();
        for p in paths {
            let pk = util::path_key(p);
            if !pk.starts_with(&root_key) {
                continue;
            }
            let path = PathBuf::from(p);
            let rel_dir = path.parent().map(|d| util::rel_string(&root, d)).unwrap_or_default();
            match Track::load(&path, rel_dir) {
                Some(t) => fresh.push(t),
                None => {
                    gone.insert(pk);
                }
            }
        }
        {
            let mut lib = self.library.write().unwrap_or_else(|e| e.into_inner());
            if lib.root.is_empty() {
                lib.root = root.to_string_lossy().into_owned();
            }
            lib.remove_paths(&gone);
            lib.upsert_many(fresh);
        }
        let _ = self.save_library();
    }

    /// Save tag edits; `cover_path` (an image file) is embedded as the front cover when given.
    pub fn save_tags(&self, edits: &[TagEdit], cover_path: Option<&str>) -> Result<usize> {
        let cover = match cover_path {
            Some(p) if !p.trim().is_empty() => Some(art::fit_jpeg(&fs::read(p)?, 1000, 92)?),
            _ => None,
        };
        let mut n = 0;
        let mut errors = Vec::new();
        for e in edits {
            match tags::write(e, cover.as_deref()) {
                Ok(()) => n += 1,
                Err(err) => errors.push(format!(
                    "{}: {err:#}",
                    Path::new(&e.path).file_name().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default()
                )),
            }
        }
        self.refresh_paths(&edits.iter().map(|e| e.path.clone()).collect::<Vec<_>>());
        if !errors.is_empty() {
            bail!("Saved {n} file(s), but {} failed: {}", errors.len(), errors.join("; "));
        }
        Ok(n)
    }

    /// Write a square folder.jpg (Rockbox album art) into album folders on the NAS.
    pub fn write_folder_art(&self, ids: &[String], overwrite: bool, emit: &Emit) -> Result<FolderArtResult> {
        let _job = self.begin_job("Writing folder.jpg")?;
        self.library_root()?;
        let size = self.settings().folder_art_size.clamp(100, 1500);
        let targets: Vec<String> = if ids.is_empty() {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            let set: std::collections::BTreeSet<String> = lib.tracks.iter().map(|t| t.rel_dir.clone()).collect();
            set.into_iter().collect()
        } else {
            ids.iter().map(|i| norm_id(i).to_string()).collect()
        };
        let mut res = FolderArtResult::default();
        for (i, id) in targets.iter().enumerate() {
            if self.cancelled() {
                break;
            }
            progress(emit, "folderart", "Writing folder.jpg", i, targets.len(), id);
            let (has, src, dir) = {
                let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
                (lib.has_folder_jpg(id), lib.art_source(id, true), lib.dir_path(id))
            };
            if has && !overwrite {
                res.skipped += 1;
                continue;
            }
            let Some(src) = src else {
                res.no_art += 1;
                continue;
            };
            let result = src
                .bytes()
                .ok_or_else(|| anyhow::anyhow!("couldn't read the cover"))
                .and_then(|b| art::square_jpeg(&b, size, 90))
                .and_then(|jpg| util::write_atomic(&dir.join("folder.jpg"), &jpg).map_err(Into::into));
            match result {
                Ok(()) => {
                    res.written += 1;
                    self.library.write().unwrap_or_else(|e| e.into_inner()).refresh_dir_images(id);
                }
                Err(e) => res.failed.push(format!("{id}: {e:#}")),
            }
        }
        self.save_library()?;
        progress(emit, "folderart", "done", targets.len(), targets.len(), "");
        emit("library-changed", serde_json::json!({}));
        Ok(res)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picks_up_music_copied_into_the_folder() {
        let base = std::env::temp_dir().join(format!("plexhub-libcheck-{}", std::process::id()));
        let music = base.join("music");
        fs::create_dir_all(music.join("Artist/Album")).unwrap();
        fs::write(music.join("Artist/Album/01 - One.mp3"), b"not really audio").unwrap();
        let core = Core::open(base.join("data")).unwrap();
        core.update_settings(|s| s.library_path = music.to_string_lossy().into_owned()).unwrap();
        let events = std::sync::Arc::new(std::sync::Mutex::new(Vec::<String>::new()));
        let seen = events.clone();
        let emit = move |name: &str, _: serde_json::Value| seen.lock().unwrap().push(name.to_string());

        // Never scanned: the first check scans.
        let r = core.library_check(&emit).unwrap().expect("a scan");
        assert_eq!((r.tracks, r.added), (1, 1));
        // Nothing new: no scan, and no redraw.
        events.lock().unwrap().clear();
        assert!(core.library_check(&emit).unwrap().is_none());
        assert!(!events.lock().unwrap().iter().any(|e| e == "library-changed"));

        // An album copied in (and a cover beside the first): found, and only the new file read.
        fs::create_dir_all(music.join("Artist/New Album")).unwrap();
        fs::write(music.join("Artist/New Album/01 - Two.mp3"), b"also not audio").unwrap();
        let r = core.library_check(&emit).unwrap().expect("a scan");
        assert_eq!((r.tracks, r.added, r.removed), (2, 1, 0));
        assert!(events.lock().unwrap().iter().any(|e| e == "library-changed"));
        assert_eq!(core.albums().len(), 2);
        fs::write(music.join("Artist/Album/cover.jpg"), b"jpg").unwrap();
        assert!(core.library_check(&emit).unwrap().is_some());
        assert!(core.library_check(&emit).unwrap().is_none());

        // Removed again.
        fs::remove_dir_all(music.join("Artist/New Album")).unwrap();
        let r = core.library_check(&emit).unwrap().expect("a scan");
        assert_eq!((r.tracks, r.removed), (1, 1));

        // Another job running: left alone until it's done.
        fs::write(music.join("Artist/Album/02 - Three.mp3"), b"x").unwrap();
        let job = core.begin_job("Something else").unwrap();
        assert!(core.library_check(&emit).unwrap().is_none());
        drop(job);
        assert!(core.library_check(&emit).unwrap().is_some());

        // The folder unreachable (the NAS asleep): quietly nothing.
        core.update_settings(|s| s.library_path = base.join("gone").to_string_lossy().into_owned()).unwrap();
        assert!(core.library_check(&emit).unwrap().is_none());
        drop(core);
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn recently_added_is_when_an_album_came_in_not_its_file_dates() {
        use std::time::{Duration, UNIX_EPOCH};
        let base = std::env::temp_dir().join(format!("plexhub-added-{}", std::process::id()));
        let music = base.join("music");
        fs::create_dir_all(music.join("Old/Album")).unwrap();
        fs::write(music.join("Old/Album/01.mp3"), b"x").unwrap();
        let core = Core::open(base.join("data")).unwrap();
        core.update_settings(|s| s.library_path = music.to_string_lossy().into_owned()).unwrap();
        let emit = |_: &str, _: serde_json::Value| {};
        core.library_check(&emit).unwrap().expect("the first scan");

        // An album copied in that keeps the date its files were made (2015).
        fs::create_dir_all(music.join("New/Album")).unwrap();
        let f = music.join("New/Album/01.mp3");
        fs::write(&f, b"y").unwrap();
        let made = UNIX_EPOCH + Duration::from_secs(1_420_070_400);
        fs::File::options().write(true).open(&f).unwrap().set_modified(made).unwrap();
        core.library_check(&emit).unwrap().expect("a scan");
        let added = |id: &str| core.albums().into_iter().find(|a| a.id == id).map(|a| a.added).unwrap();
        let (new, old) = (added("New/Album"), added("Old/Album"));
        assert!(new > 1_600_000_000, "dated by its files: {new}");
        assert!(new >= old, "the new album comes first: {new} vs {old}");

        // Retagged later (re-read): still when it came in.
        core.refresh_paths(&[f.to_string_lossy().into_owned()]);
        assert_eq!(added("New/Album"), new);
        drop(core);
        let _ = fs::remove_dir_all(&base);
    }
}