//! The library browsed straight from Plex, for when Plexora can't see the music files: always on
//! Android (a phone can't open the NAS share), and on Windows when no library folder is set.
//! The Albums, Artists and Tracks pages then list Plex's albums and songs. Their album ids are
//! "plex:<ratingKey>", so playing, queueing and making playlists go straight to Plex.
//!
//! The album list is kept on disk (plex_library.json), so the app opens with it at once; the page
//! refreshes it from Plex in the background. Songs (for Search and the Tracks page) are fetched when
//! such a page is first opened and kept in memory, and on disk too (plex_tracks.json): the page finds
//! songs in the list from last time until Plex has sent them again, or while it can't be reached.

use crate::library::{AlbumSummary, ScanSummary, TrackRow};
use crate::plex::{photo_url, s, track_file, PlexTrack};
use crate::{progress, util, Core, Emit};
use anyhow::{bail, Result};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::time::Instant;

/// Album ids of the Plex-browsed library start with this.
pub const PREFIX: &str = "plex:";

pub(crate) const CACHE_FILE: &str = "plex_library.json";
pub(crate) const TRACKS_FILE: &str = "plex_tracks.json";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LibrarySource {
    /// The library folder Plexora scans itself.
    Local,
    /// Plex's music library.
    Plex,
    /// Neither is set up yet.
    None,
}

impl LibrarySource {
    pub fn as_str(self) -> &'static str {
        match self {
            LibrarySource::Local => "local",
            LibrarySource::Plex => "plex",
            LibrarySource::None => "none",
        }
    }
}

/// What was fetched from Plex, and for which server and library (`owner`).
#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
pub struct PlexLibrary {
    owner: String,
    fetched_at: u64,
    albums: Vec<AlbumSummary>,
    /// Album ratingKey -> its cover (a Plex image path).
    thumbs: HashMap<String, String>,
    #[serde(skip)]
    tracks: Option<Vec<TrackRow>>,
}

/// The songs as last read, and the server and library they're from (`owner`). Their paths are Plex's
/// own: the mapping to this PC's folders can change meanwhile.
#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct KeptTracks {
    owner: String,
    tracks: Vec<TrackRow>,
}

const LOSSLESS: &[&str] = &["flac", "alac", "wav", "aiff", "pcm", "ape", "wavpack"];

/// An artist, for their page.
#[derive(Serialize, Clone, Debug, Default)]
pub struct PlexArtist {
    pub key: String,
    pub name: String,
    /// Plex's biography (empty when it has none).
    pub summary: String,
    pub genres: Vec<String>,
    pub country: String,
    /// Their photo, from Plex's photo transcoder; empty when Plex has none.
    pub photo_url: String,
    /// How many of their songs are in the library.
    pub songs: usize,
    /// How the top songs were picked: "popular" (how much they're listened to everywhere, which
    /// Plex gets from Last.fm), "played" (your plays and ratings), or "" (neither is known: the
    /// newest album's first songs).
    pub top_by: String,
    pub top: Vec<PlexTrack>,
}

/// One value of a Plex library filter (a genre, style, mood or release type), for the Library page.
#[derive(Serialize, Clone, Debug, Default)]
pub struct BrowseValue {
    /// What albums are filtered by (Plex's number for it).
    pub key: String,
    pub title: String,
}

/// The filters the Library page browses by.
const BROWSE_FIELDS: &[&str] = &["genre", "style", "mood", "subformat", "format"];

/// An album of the library folder and when Plex added it (see plex_recent_albums).
#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct RecentAlbum {
    /// As the library pages know it: its folder, relative to the library folder.
    pub id: String,
    pub added: u64,
}

/// How many of the songs Plex added last are read for plex_recent_albums: the albums of weeks or
/// months, usually, and one quick request.
const RECENT_SONGS: usize = 600;

/// What Plex knows about an album, for its page (its songs come from plex_album_tracks).
#[derive(Serialize, Clone, Debug, Default)]
pub struct PlexAlbumInfo {
    /// Plex's review of it (empty when it has none).
    pub summary: String,
    pub genres: Vec<String>,
    /// Plex's finer genres ("Dream Pop", "Synthwave").
    pub styles: Vec<String>,
    /// The record label.
    pub studio: String,
    /// When it came out, as Plex has it ("2017-07-21"), or "".
    pub released: String,
}

/// The `n` top songs of an artist's songs (Plex metadata), and how they were picked (see
/// PlexArtist::top_by). The same song on two albums (a single and the album) counts once.
pub(crate) fn top_songs(songs: &[serde_json::Value], n: usize) -> (&'static str, Vec<serde_json::Value>) {
    let num = |t: &serde_json::Value, k: &str| t[k].as_f64().or_else(|| s(&t[k]).parse().ok()).unwrap_or(0.0);
    let mut list: Vec<&serde_json::Value> = songs.iter().collect();
    let by = if list.iter().any(|t| num(t, "ratingCount") > 0.0) {
        list.sort_by(|a, b| num(b, "ratingCount").total_cmp(&num(a, "ratingCount")).then(num(b, "viewCount").total_cmp(&num(a, "viewCount"))));
        "popular"
    } else if list.iter().any(|t| num(t, "viewCount") > 0.0 || num(t, "userRating") > 0.0) {
        list.sort_by(|a, b| num(b, "viewCount").total_cmp(&num(a, "viewCount")).then(num(b, "userRating").total_cmp(&num(a, "userRating"))));
        "played"
    } else {
        list.sort_by(|a, b| num(b, "parentYear").total_cmp(&num(a, "parentYear")).then(num(a, "parentIndex").total_cmp(&num(b, "parentIndex"))).then(num(a, "index").total_cmp(&num(b, "index"))));
        ""
    };
    let mut seen = HashSet::new();
    let picked = list
        .into_iter()
        .filter(|t| seen.insert(s(&t["title"]).trim().to_lowercase()))
        .take(n)
        .cloned()
        .collect();
    (by, picked)
}

impl Core {
    pub fn library_source(&self) -> LibrarySource {
        let st = self.settings();
        let plex_ready = !st.plex.server_url.trim().is_empty() && !st.plex.section_key.is_empty();
        if cfg!(not(target_os = "android")) && !st.library_path.trim().is_empty() {
            LibrarySource::Local
        } else if plex_ready {
            LibrarySource::Plex
        } else {
            LibrarySource::None
        }
    }

    /// The library folder's albums in the order Plex added them, newest first, as far back as the
    /// songs Plex added last reach, for "Recently added" to be Plex's (Windows, with both a library
    /// folder and Plex). Plex's songs are matched to their folders through the path mapping on the
    /// Plex page; ones in a folder the library doesn't have are left out.
    pub fn plex_recent_albums(&self) -> Result<Vec<RecentAlbum>> {
        let key = self.section_key()?;
        let root = util::path_key(self.settings().library_path.trim());
        if root.is_empty() {
            return Ok(Vec::new());
        }
        // The library's album folders, by how Windows compares paths (any case).
        let ids: HashMap<String, String> = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            lib.tracks.iter().map(|t| (util::path_key(&t.rel_dir), t.rel_dir.clone())).collect()
        };
        let v = self.plex_get(
            &format!("/library/sections/{key}/all"),
            &[
                ("type", "10".into()),
                ("sort", "addedAt:desc".into()),
                ("X-Plex-Container-Start", "0".into()),
                ("X-Plex-Container-Size", RECENT_SONGS.to_string()),
            ],
        )?;
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        for t in v["MediaContainer"]["Metadata"].as_array().map_or(&[][..], |a| a.as_slice()) {
            let file = crate::plex::track_file(t);
            if file.is_empty() {
                continue;
            }
            let local = util::path_key(&self.plex_to_local(&file));
            let Some((dir, _)) = local.rsplit_once('/') else { continue };
            // In the library folder (not one beside it whose name starts the same).
            let Some(rel) = dir.strip_prefix(&root) else { continue };
            if !(rel.is_empty() || rel.starts_with('/')) {
                continue;
            }
            let Some(id) = ids.get(rel.trim_start_matches('/')) else { continue };
            if seen.insert(id.clone()) {
                out.push(RecentAlbum { id: if id.is_empty() { "/".into() } else { id.clone() }, added: t["addedAt"].as_u64().unwrap_or(0) });
            }
        }
        Ok(out)
    }

    fn plex_lib_owner(&self) -> String {
        let st = self.settings();
        format!("{}|{}", st.plex.server_url.trim().trim_end_matches('/'), st.plex.section_key)
    }

    /// Albums for the library pages, from wherever they come from.
    pub fn library_albums(&self) -> Result<Vec<AlbumSummary>> {
        match self.library_source() {
            LibrarySource::Plex => self.plex_lib_albums(),
            _ => Ok(self.albums()),
        }
    }

    /// Songs for the Tracks page.
    pub fn library_track_rows(&self) -> Result<Vec<TrackRow>> {
        match self.library_source() {
            LibrarySource::Plex => self.plex_lib_tracks(),
            _ => Ok(self.track_rows()),
        }
    }

    /// The cached Plex library, read from disk the first time. None when there's none for the
    /// server and library chosen now.
    fn with_plex_lib<R>(&self, f: impl FnOnce(&mut PlexLibrary) -> R) -> Option<R> {
        let owner = self.plex_lib_owner();
        let mut g = util::lock(&self.plex_lib);
        if g.as_ref().map_or(true, |l| l.owner != owner) {
            let disk: Option<PlexLibrary> = std::fs::read(self.data_dir.join(CACHE_FILE))
                .ok()
                .and_then(|b| serde_json::from_slice(&b).ok())
                .filter(|l: &PlexLibrary| l.owner == owner);
            *g = disk;
        }
        g.as_mut().map(f)
    }

    fn plex_lib_albums(&self) -> Result<Vec<AlbumSummary>> {
        if let Some(albums) = self.with_plex_lib(|l| l.albums.clone()) {
            return Ok(albums);
        }
        self.plex_lib_fetch()?;
        Ok(self.with_plex_lib(|l| l.albums.clone()).unwrap_or_default())
    }

    /// Reads Plex's albums again and saves them. Returns (albums before, albums now).
    fn plex_lib_fetch(&self) -> Result<(Vec<AlbumSummary>, Vec<AlbumSummary>)> {
        let owner = self.plex_lib_owner();
        let key = self.section_key()?;
        // The section's /albums list: the same albums as /all?type=9, but with each one's track
        // count (leafCount), which newer servers leave out of /all. /all if a server hasn't /albums.
        let items = match self.plex_paged(&format!("/library/sections/{key}/albums"), &[]) {
            Ok(items) if !items.is_empty() => items,
            _ => self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "9".into())])?,
        };
        let mut thumbs = HashMap::new();
        let mut albums: Vec<AlbumSummary> = items
            .iter()
            .filter_map(|a| {
                let rk = s(&a["ratingKey"]);
                if rk.is_empty() {
                    return None;
                }
                let thumb = s(&a["thumb"]);
                let has_art = !thumb.is_empty();
                if has_art {
                    thumbs.insert(rk.clone(), thumb);
                }
                let genre = a["Genre"].as_array().and_then(|g| g.first()).map(|g| s(&g["tag"])).unwrap_or_default();
                let artist = s(&a["parentTitle"]);
                Some(AlbumSummary {
                    id: format!("{PREFIX}{rk}"),
                    artist: if artist.is_empty() { "Unknown artist".into() } else { artist },
                    album: s(&a["title"]),
                    year: a["year"].as_u64().unwrap_or(0) as u32,
                    genre,
                    tracks: a["leafCount"].as_u64().unwrap_or(0) as usize,
                    duration: a["duration"].as_f64().unwrap_or(0.0) / 1000.0,
                    has_art,
                    // Not something a Plex library has: keeps the "missing folder.jpg" hints away.
                    has_folder_jpg: true,
                    added: a["addedAt"].as_u64().unwrap_or(0),
                    ..Default::default()
                })
            })
            .collect();
        albums.sort_by(|a, b| {
            (a.artist.to_lowercase(), a.year, a.album.to_lowercase()).cmp(&(b.artist.to_lowercase(), b.year, b.album.to_lowercase()))
        });
        let before = {
            let mut g = util::lock(&self.plex_lib);
            let before = g.as_ref().filter(|l| l.owner == owner).map(|l| l.albums.clone()).unwrap_or_default();
            let lib = PlexLibrary { owner, fetched_at: util::now_secs(), albums: albums.clone(), thumbs, tracks: None };
            if let Ok(json) = serde_json::to_vec(&lib) {
                let _ = util::write_atomic(&self.data_dir.join(CACHE_FILE), &json);
            }
            *g = Some(lib);
            before
        };
        Ok((before, albums))
    }

    /// "Scan" for a Plex library: read it from Plex again (unless that was just done: the page asks
    /// for a refresh at start-up, right after a first start has fetched it).
    pub fn plex_lib_refresh(&self, emit: &Emit) -> Result<ScanSummary> {
        let _job = self.begin_job("Library refresh")?;
        let t0 = Instant::now();
        let fresh = self.with_plex_lib(|l| util::now_secs().saturating_sub(l.fetched_at) < 20).unwrap_or(false);
        progress(emit, "plexlib", "Reading your Plex library", 0, 0, "");
        let (before, now) = if fresh {
            let a = self.with_plex_lib(|l| l.albums.clone()).unwrap_or_default();
            (a.clone(), a)
        } else {
            self.plex_lib_fetch()?
        };
        let old: HashSet<&str> = before.iter().map(|a| a.id.as_str()).collect();
        let new: HashSet<&str> = now.iter().map(|a| a.id.as_str()).collect();
        let summary = ScanSummary {
            tracks: now.iter().map(|a| a.tracks).sum(),
            albums: now.len(),
            added: new.difference(&old).count(),
            removed: old.difference(&new).count(),
            unreadable: 0,
            seconds: t0.elapsed().as_secs_f64(),
        };
        progress(emit, "plexlib", "done", summary.albums, summary.albums, "");
        // Redrawn when albums came or went, or their songs changed in number.
        let counts = |l: &[AlbumSummary]| l.iter().map(|a| (a.id.clone(), a.tracks)).collect::<Vec<_>>();
        if summary.added > 0 || summary.removed > 0 || before.len() != now.len() || counts(&before) != counts(&now) {
            emit("library-changed", serde_json::json!({}));
        }
        Ok(summary)
    }

    fn plex_lib_tracks(&self) -> Result<Vec<TrackRow>> {
        if let Some(Some(rows)) = self.with_plex_lib(|l| l.tracks.clone()) {
            return Ok(rows);
        }
        let owner = self.tracks_owner();
        let key = self.section_key()?;
        let items = self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "10".into())])?;
        let tracks: Vec<TrackRow> = items
            .iter()
            .filter_map(|t| {
                let album = s(&t["parentRatingKey"]);
                if album.is_empty() {
                    return None;
                }
                let media = &t["Media"][0];
                let codec = s(&media["audioCodec"]).to_lowercase();
                let artist = {
                    let a = s(&t["originalTitle"]);
                    if a.is_empty() { s(&t["grandparentTitle"]) } else { a }
                };
                Some(TrackRow {
                    path: track_file(t),
                    album_id: format!("{PREFIX}{album}"),
                    title: s(&t["title"]),
                    artist,
                    album: s(&t["parentTitle"]),
                    year: t["parentYear"].as_u64().unwrap_or(0) as u32,
                    track: t["index"].as_u64().unwrap_or(0) as u32,
                    disc: t["parentIndex"].as_u64().unwrap_or(0) as u32,
                    duration: t["duration"].as_f64().unwrap_or(0.0) / 1000.0,
                    // Plex's list has no sample rate or bit depth; a lossless file's bitrate isn't
                    // worth showing either.
                    bitrate: if LOSSLESS.contains(&codec.as_str()) { 0 } else { media["bitrate"].as_u64().unwrap_or(0) as u32 },
                    codec,
                    sample_rate: 0,
                    bit_depth: 0,
                    size: media["Part"][0]["size"].as_u64().unwrap_or(0),
                    key: s(&t["ratingKey"]),
                    rating: t["userRating"].as_f64().map_or(0, |r| r.round().clamp(0.0, 10.0) as u32),
                    plays: t["viewCount"].as_u64().unwrap_or(0) as u32,
                    added: t["addedAt"].as_u64().unwrap_or(0),
                })
            })
            .collect();
        // (not when another library was picked meanwhile; and an answer without any songs doesn't
        // take the place of the list from last time)
        let same = owner == self.tracks_owner();
        let kept = KeptTracks { owner, tracks };
        if same && !kept.tracks.is_empty() {
            if let Ok(json) = serde_json::to_vec(&kept) {
                let _ = util::write_atomic(&self.data_dir.join(TRACKS_FILE), &json);
            }
        }
        let rows = self.with_local_paths(kept.tracks);
        if same {
            self.with_plex_lib(|l| l.tracks = Some(rows.clone()));
        }
        Ok(rows)
    }

    /// The songs as they were last time, without asking Plex. None when this library's were never read.
    pub fn plex_tracks_kept(&self) -> Option<Vec<TrackRow>> {
        let b = std::fs::read(self.data_dir.join(TRACKS_FILE)).ok()?;
        let kept: KeptTracks = serde_json::from_slice(&b).ok()?;
        (kept.owner == self.tracks_owner()).then(|| self.with_local_paths(kept.tracks))
    }

    /// The same paths the player's songs carry (see to_track), so the one playing is marked and "play
    /// from here" finds it.
    fn with_local_paths(&self, mut tracks: Vec<TrackRow>) -> Vec<TrackRow> {
        for t in &mut tracks {
            t.path = self.plex_to_local(&t.path);
        }
        tracks
    }

    /// The server (by its id, which stays when its address changes) and library.
    fn tracks_owner(&self) -> String {
        format!("{}|{}", self.playlists_owner(), self.settings().plex.section_key)
    }

    /// The songs are read again when they're next asked for: some were deleted, or you signed out.
    pub(crate) fn plex_lib_forget_tracks(&self) {
        self.with_plex_lib(|l| l.tracks = None);
        let _ = std::fs::remove_file(self.data_dir.join(TRACKS_FILE));
    }

    /// Cover of a Plex-browsed album: a URL of Plex's photo transcoder.
    pub(crate) fn plex_lib_art(&self, rating_key: &str, size: u32) -> Option<String> {
        let thumb = self.with_plex_lib(|l| l.thumbs.get(rating_key).cloned()).flatten()?;
        Some(photo_url(&self.stream_ctx(), &thumb, size.clamp(64, 1200), false))
    }

    /// The values of a filter among the library's albums, for the Library page: "genre", "style",
    /// "mood", or the release types ("subformat" and "format": Compilation, Live, Single...).
    /// Every value an album has counts (the album list only carries each album's first genre).
    pub fn plex_browse_values(&self, field: &str) -> Result<Vec<BrowseValue>> {
        if !BROWSE_FIELDS.contains(&field) {
            bail!("Plexora can't browse by {field}.");
        }
        let section = self.section_key()?;
        let v = self.plex_get(&format!("/library/sections/{section}/{field}"), &[("type", "9".into())])?;
        let mut list: Vec<BrowseValue> = v["MediaContainer"]["Directory"]
            .as_array()
            .map(|a| {
                a.iter()
                    .filter_map(|d| {
                        let title = s(&d["title"]).trim().to_string();
                        // What to filter by: the entry's key (a number), or the end of its filter path.
                        let key = s(&d["key"]).rsplit('=').next().unwrap_or("").to_string();
                        (!title.is_empty() && !key.is_empty()).then_some(BrowseValue { key, title })
                    })
                    .collect()
            })
            .unwrap_or_default();
        list.sort_by_key(|b| b.title.to_lowercase());
        Ok(list)
    }

    /// The albums ("plex:<ratingKey>") with this value of a filter (see plex_browse_values).
    pub fn plex_browse_albums(&self, field: &str, value: &str) -> Result<Vec<String>> {
        if !BROWSE_FIELDS.contains(&field) {
            bail!("Plexora can't browse by {field}.");
        }
        let section = self.section_key()?;
        let items = self.plex_paged(&format!("/library/sections/{section}/all"), &[("type", "9".into()), (field, value.to_string())])?;
        Ok(items.iter().map(|a| s(&a["ratingKey"])).filter(|k| !k.is_empty()).map(|k| format!("{PREFIX}{k}")).collect())
    }

    /// Plex's number for an artist (see plex_artist).
    pub(crate) fn plex_artist_key(&self, name: &str, album_id: Option<&str>) -> Result<String> {
        let mut key = String::new();
        if let Some(rk) = album_id.and_then(|a| a.strip_prefix(PREFIX)) {
            let v = self.plex_get(&format!("/library/metadata/{rk}"), &[])?;
            key = s(&v["MediaContainer"]["Metadata"][0]["parentRatingKey"]);
        }
        if key.is_empty() {
            let section = self.section_key()?;
            let v = self.plex_get(&format!("/library/sections/{section}/all"), &[("type", "8".into()), ("title", name.to_string())])?;
            let norm = |x: &str| x.trim().to_lowercase();
            key = v["MediaContainer"]["Metadata"]
                .as_array()
                .and_then(|list| list.iter().find(|a| norm(&s(&a["title"])) == norm(name)))
                .map(|a| s(&a["ratingKey"]))
                .unwrap_or_default();
        }
        if key.is_empty() {
            bail!("Plex doesn't know {name}.");
        }
        Ok(key)
    }

    /// An album's new cover in Plex, for the library already read.
    pub(crate) fn plex_lib_set_thumb(&self, rating_key: &str, thumb: &str) {
        self.with_plex_lib(|l| {
            l.thumbs.insert(rating_key.to_string(), thumb.to_string());
            if let Some(a) = l.albums.iter_mut().find(|a| a.id.strip_prefix(PREFIX) == Some(rating_key)) {
                a.has_art = true;
            }
            if let Ok(json) = serde_json::to_vec(l) {
                let _ = util::write_atomic(&self.data_dir.join(CACHE_FILE), &json);
            }
        });
    }

    /// An artist's page: what Plex knows about them and their five top songs. `album_id` is one of
    /// their albums (a Plex album id finds them exactly; otherwise they're looked up by name).
    pub fn plex_artist(&self, name: &str, album_id: Option<&str>) -> Result<PlexArtist> {
        let key = self.plex_artist_key(name, album_id)?;
        let v = self.plex_get(&format!("/library/metadata/{key}"), &[])?;
        let m = &v["MediaContainer"]["Metadata"][0];
        let tags = |k: &str| m[k].as_array().map(|a| a.iter().map(|g| s(&g["tag"])).filter(|t| !t.is_empty()).collect::<Vec<_>>()).unwrap_or_default();
        let ctx = self.stream_ctx();
        let photo = s(&m["thumb"]);
        let songs = self.plex_paged(&format!("/library/metadata/{key}/allLeaves"), &[])?;
        let (top_by, picked) = top_songs(&songs, 5);
        let lib_paths = self.library_path_set();
        Ok(PlexArtist {
            key,
            name: { let t = s(&m["title"]); if t.is_empty() { name.to_string() } else { t } },
            summary: s(&m["summary"]).trim().to_string(),
            genres: tags("Genre"),
            country: tags("Country").into_iter().next().unwrap_or_default(),
            photo_url: if photo.is_empty() { String::new() } else { photo_url(&ctx, &photo, 800, false) },
            songs: songs.len(),
            top_by: top_by.to_string(),
            top: picked.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect(),
        })
    }

    /// An album's page: its review, genres, label and release date (album_id: "plex:<ratingKey>").
    pub fn plex_album_info(&self, album_id: &str) -> Result<PlexAlbumInfo> {
        let Some(rk) = album_id.strip_prefix(PREFIX) else { bail!("That album isn't from the Plex library.") };
        let v = self.plex_get(&format!("/library/metadata/{rk}"), &[])?;
        let m = &v["MediaContainer"]["Metadata"][0];
        if m.is_null() {
            bail!("Plex doesn't have that album any more. Refresh the library.");
        }
        let tags = |k: &str| m[k].as_array().map(|a| a.iter().map(|g| s(&g["tag"])).filter(|t| !t.is_empty()).collect::<Vec<_>>()).unwrap_or_default();
        Ok(PlexAlbumInfo {
            summary: s(&m["summary"]).trim().to_string(),
            genres: tags("Genre"),
            styles: tags("Style"),
            studio: s(&m["studio"]).trim().to_string(),
            released: s(&m["originallyAvailableAt"]),
        })
    }

    /// A Plex album's songs, ready to play.
    pub(crate) fn plex_album_children(&self, rating_key: &str) -> Result<Vec<PlexTrack>> {
        let kids = self.plex_paged(&format!("/library/metadata/{rating_key}/children"), &[])?;
        if kids.is_empty() {
            bail!("Plex doesn't have that album any more. Refresh the library.");
        }
        let ctx = self.stream_ctx();
        let lib_paths = self.library_path_set();
        Ok(kids.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;

    /// A tiny HTTP server answering `(path, query)` with `body` (404 when that's None).
    fn serve(body: impl Fn(&str, &str) -> Option<String> + Send + 'static) -> String {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = format!("http://{}", l.local_addr().unwrap());
        std::thread::spawn(move || {
            for stream in l.incoming().flatten() {
                let mut r = BufReader::new(stream.try_clone().unwrap());
                let mut line = String::new();
                if r.read_line(&mut line).is_err() {
                    continue;
                }
                loop {
                    let mut h = String::new();
                    if r.read_line(&mut h).unwrap_or(0) <= 2 {
                        break;
                    }
                }
                let target = line.split_whitespace().nth(1).unwrap_or("/").to_string();
                let (path, query) = target.split_once('?').unwrap_or((&target, ""));
                let (status, text) = match body(path, query) {
                    Some(b) => ("200 OK", b),
                    None => ("404 Not Found", String::new()),
                };
                let mut out = stream;
                let _ = write!(out, "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{text}", text.len());
            }
        });
        addr
    }

    fn song(key: &str, title: &str, year: u64, index: u64, extra: serde_json::Value) -> serde_json::Value {
        let mut v = json!({ "ratingKey": key, "title": title, "parentYear": year, "parentIndex": 1, "index": index, "type": "track" });
        for (k, x) in extra.as_object().unwrap() {
            v[k] = x.clone();
        }
        v
    }

    #[test]
    fn picks_the_top_songs() {
        // Plex knows how popular they are: the most listened to first, a song on two albums once.
        let songs = vec![
            song("1", "Intro", 2020, 1, json!({ "ratingCount": 900 })),
            song("2", "Hit", 2020, 2, json!({ "ratingCount": 250000, "viewCount": 3 })),
            song("3", "Hit", 2021, 1, json!({ "ratingCount": 240000 })),
            song("4", "Deep Cut", 2021, 2, json!({ "ratingCount": "12000" })),
            song("5", "B-Side", 2019, 3, json!({})),
        ];
        let (by, top) = top_songs(&songs, 3);
        assert_eq!(by, "popular");
        assert_eq!(top.iter().map(|t| s(&t["ratingKey"])).collect::<Vec<_>>(), ["2", "4", "1"]);
        // Only your plays and ratings to go on.
        let songs = vec![
            song("1", "One", 2020, 1, json!({ "viewCount": 2 })),
            song("2", "Two", 2020, 2, json!({ "viewCount": 9 })),
            song("3", "Three", 2020, 3, json!({ "userRating": 10.0 })),
        ];
        let (by, top) = top_songs(&songs, 5);
        assert_eq!(by, "played");
        assert_eq!(top.iter().map(|t| s(&t["ratingKey"])).collect::<Vec<_>>(), ["2", "1", "3"]);
        // Nothing known: the newest album's first songs.
        let songs = vec![song("1", "Old", 2001, 1, json!({})), song("2", "New 2", 2024, 2, json!({})), song("3", "New 1", 2024, 1, json!({}))];
        let (by, top) = top_songs(&songs, 2);
        assert_eq!(by, "");
        assert_eq!(top.iter().map(|t| s(&t["ratingKey"])).collect::<Vec<_>>(), ["3", "2"]);
    }

    #[test]
    fn finds_the_artist_and_their_top_songs() {
        let server = serve(|p, q| match p {
            "/library/metadata/201" => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"201","title":"Lust for Life","parentRatingKey":"77"}]}}"#.into()),
            "/library/metadata/77" => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"77","title":"Lana Del Rey","summary":"  Singer and songwriter.  ","thumb":"/library/metadata/77/thumb/9","Genre":[{"tag":"Pop"},{"tag":"Alternative"}],"Country":[{"tag":"United States of America"}]}]}}"#.into()),
            "/library/metadata/77/allLeaves" => Some(json!({ "MediaContainer": { "totalSize": 3, "Metadata": [
                song("301", "Love", 2017, 1, json!({ "ratingCount": 500000, "parentRatingKey": "201", "parentTitle": "Lust for Life", "grandparentTitle": "Lana Del Rey" })),
                song("302", "13 Beaches", 2017, 3, json!({ "ratingCount": 90000 })),
                song("303", "Video Games", 2012, 4, json!({ "ratingCount": 900000 })),
            ] } }).to_string()),
            // By name: Plex's title filter matches parts of names, so only the exact one counts.
            "/library/sections/1/all" if q.contains("type=8") => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"78","title":"Lana Del Rey Tribute Band"},{"ratingKey":"77","title":"lana del rey"}]}}"#.into()),
            _ => None,
        });
        let dir = std::env::temp_dir().join(format!("plexhub-artist-{}", std::process::id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = server.clone();
            s.plex.section_key = "1".into();
        })
        .unwrap();
        let a = core.plex_artist("Lana Del Rey", Some("plex:201")).unwrap();
        assert_eq!((a.key.as_str(), a.name.as_str(), a.summary.as_str()), ("77", "Lana Del Rey", "Singer and songwriter."));
        assert_eq!(a.genres, ["Pop", "Alternative"]);
        assert_eq!(a.country, "United States of America");
        assert!(a.photo_url.contains("thumb%2F9") || a.photo_url.contains("thumb/9"), "{}", a.photo_url);
        assert_eq!((a.songs, a.top_by.as_str()), (3, "popular"));
        assert_eq!(a.top.iter().map(|t| t.title.as_str()).collect::<Vec<_>>(), ["Video Games", "Love", "13 Beaches"]);
        assert_eq!(a.top[1].album, "Lust for Life");
        // A library album (not Plex's): found by name.
        let b = core.plex_artist("Lana Del Rey", Some("a1b2c3")).unwrap();
        assert_eq!(b.key, "77");
        assert!(core.plex_artist("Nobody", None).is_err());
        let _ = std::fs::remove_dir_all(dir);
    }

    fn core_for(server: &str, name: &str) -> (Core, std::path::PathBuf) {
        let dir = std::env::temp_dir().join(format!("plexhub-{name}-{}", util::new_id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = server.to_string();
            s.plex.section_key = "1".into();
        })
        .unwrap();
        (core, dir)
    }

    #[test]
    fn orders_the_library_folders_albums_as_plex_added_them() {
        let song = |added: u64, file: &str| json!({ "addedAt": added, "Media": [{ "Part": [{ "file": file }] }] });
        let body = json!({ "MediaContainer": { "Metadata": [
            song(300, "/volume1/music/B/New/01.flac"),
            song(299, "/volume1/music/B/New/02.flac"),
            // The folder's name in another case than the library has it (Windows doesn't mind).
            song(200, "/volume1/music/a/old/01.flac"),
            // Outside the library folder, and in a folder beside it: left out.
            song(150, "/volume1/other/X/01.flac"),
            song(100, "/volume1/music2/Y/01.flac"),
            // A folder the library doesn't have (not scanned yet): left out.
            song(90, "/volume1/music/C/Unknown/01.flac"),
        ] } })
        .to_string();
        let server = serve(move |p, q| (p == "/library/sections/1/all" && q.contains("type=10") && q.contains("addedAt")).then(|| body.clone()));
        let (core, dir) = core_for(&server, "recent");
        core.update_settings(|s| {
            s.library_path = r"\\NAS\music".into();
            s.plex.server_prefix = "/volume1/music".into();
            s.plex.local_prefix = r"\\NAS\music".into();
        })
        .unwrap();
        {
            let mut lib = core.library.write().unwrap();
            for (rel, f) in [("A/Old", "01.flac"), ("B/New", "01.flac"), ("B/New", "02.flac")] {
                lib.tracks.push(crate::library::Track { rel_dir: rel.into(), path: format!(r"\\NAS\music\{}\{f}", rel.replace('/', "\\")), ..Default::default() });
            }
        }
        let r = core.plex_recent_albums().unwrap();
        assert_eq!(r, vec![RecentAlbum { id: "B/New".into(), added: 300 }, RecentAlbum { id: "A/Old".into(), added: 200 }]);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn songs_carry_when_plex_added_them() {
        let server = serve(|p, q| (p == "/library/sections/1/all" && q.contains("type=10")).then(|| r#"{"MediaContainer":{"totalSize":1,"Metadata":[{"ratingKey":"11","parentRatingKey":"201","title":"New","addedAt":1766000000}]}}"#.into()));
        let (core, dir) = core_for(&server, "songs-added");
        let rows = core.plex_lib_tracks().unwrap();
        assert_eq!((rows[0].key.as_str(), rows[0].added), ("11", 1766000000));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn keeps_the_songs_for_when_plex_is_away() {
        let up = std::sync::Arc::new(std::sync::atomic::AtomicU8::new(1));
        let is = up.clone();
        let server = serve(move |p, q| match is.load(std::sync::atomic::Ordering::Relaxed) {
            0 => None,
            2 => Some("{}".into()),
            _ => (p == "/library/sections/1/all" && q.contains("type=10")).then(|| {
                json!({ "MediaContainer": { "totalSize": 2, "Metadata": [
                    song("11", "Undertow", 2001, 1, json!({ "parentRatingKey": "201", "userRating": 8.0, "viewCount": 3, "Media": [{ "audioCodec": "flac", "Part": [{ "file": "/music/A/1.flac" }] }] })),
                    song("12", "Ferry", 2001, 2, json!({ "parentRatingKey": "201" })),
                ] } }).to_string()
            }),
        });
        let (core, dir) = core_for(&server, "songs-kept");
        assert!(core.plex_tracks_kept().is_none());
        let now = core.plex_lib_tracks().unwrap();
        up.store(0, std::sync::atomic::Ordering::Relaxed);
        // As after a restart, with Plex away.
        let again = Core::open(dir.clone()).unwrap();
        assert!(again.plex_lib_tracks().is_err());
        let kept = again.plex_tracks_kept().unwrap();
        assert_eq!(serde_json::to_string(&kept).unwrap(), serde_json::to_string(&now).unwrap());
        assert_eq!((kept[0].title.as_str(), kept[0].rating, kept[0].plays), ("Undertow", 8, 3));
        // An answer that isn't one leaves them be.
        up.store(2, std::sync::atomic::Ordering::Relaxed);
        assert!(again.plex_lib_tracks().unwrap().is_empty());
        assert_eq!(again.plex_tracks_kept().unwrap().len(), 2);
        // The paths follow the mapping as it is now.
        again.update_settings(|s| { s.plex.server_prefix = "/music".into(); s.plex.local_prefix = r"\\NAS\music".into(); }).unwrap();
        assert_eq!(again.plex_tracks_kept().unwrap()[0].path, again.plex_to_local("/music/A/1.flac"));
        assert_ne!(again.plex_tracks_kept().unwrap()[0].path, "/music/A/1.flac");
        // Another library has its own, and signing out forgets them.
        again.update_settings(|s| s.plex.section_key = "2".into()).unwrap();
        assert!(again.plex_tracks_kept().is_none());
        again.update_settings(|s| s.plex.section_key = "1".into()).unwrap();
        assert!(again.plex_tracks_kept().is_some());
        again.plex_sign_out().unwrap();
        assert!(!dir.join(TRACKS_FILE).exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn counts_each_albums_songs() {
        // Newer servers leave leafCount out of /all?type=9; the section's /albums list has it.
        let server = serve(|p, q| match p {
            "/library/sections/1/albums" => Some(r#"{"MediaContainer":{"totalSize":2,"Metadata":[{"ratingKey":"201","title":"Lust for Life","parentTitle":"Lana Del Rey","leafCount":16},{"ratingKey":"202","title":"Bare","parentTitle":"Lana Del Rey","leafCount":3}]}}"#.into()),
            "/library/sections/1/all" if q.contains("type=9") => Some(r#"{"MediaContainer":{"totalSize":2,"Metadata":[{"ratingKey":"201","title":"Lust for Life"},{"ratingKey":"202","title":"Bare"}]}}"#.into()),
            _ => None,
        });
        let (core, dir) = core_for(&server, "albums");
        let albums = core.plex_lib_albums().unwrap();
        assert_eq!(albums.iter().map(|a| (a.id.as_str(), a.tracks)).collect::<Vec<_>>(), [("plex:202", 3), ("plex:201", 16)]);
        let _ = std::fs::remove_dir_all(dir);
        // A server without /albums: /all, as before.
        let server = serve(|p, q| (p == "/library/sections/1/all" && q.contains("type=9")).then(|| r#"{"MediaContainer":{"totalSize":1,"Metadata":[{"ratingKey":"301","title":"Old","leafCount":7}]}}"#.into()));
        let (core, dir) = core_for(&server, "albums-old");
        assert_eq!(core.plex_lib_albums().unwrap().iter().map(|a| a.tracks).collect::<Vec<_>>(), [7]);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn browses_by_genre_and_release_type() {
        let server = serve(|p, q| match p {
            // Keys as numbers, or as filter paths; listed A to Z whatever Plex's order.
            "/library/sections/1/genre" if q.contains("type=9") => Some(r#"{"MediaContainer":{"Directory":[{"key":"12","title":"Rock"},{"key":"/library/sections/1/all?type=9&genre=7","title":"electronic"},{"key":"","title":"Broken"}]}}"#.into()),
            "/library/sections/1/subformat" => Some(r#"{"MediaContainer":{"Directory":[{"key":"40","title":"Compilation"},{"key":"41","title":"Live"}]}}"#.into()),
            "/library/sections/1/all" if q.contains("genre=7") && q.contains("type=9") => Some(r#"{"MediaContainer":{"totalSize":2,"Metadata":[{"ratingKey":"201"},{"ratingKey":"202"}]}}"#.into()),
            _ => None,
        });
        let (core, dir) = core_for(&server, "browse");
        let genres = core.plex_browse_values("genre").unwrap();
        assert_eq!(genres.iter().map(|g| (g.key.as_str(), g.title.as_str())).collect::<Vec<_>>(), [("7", "electronic"), ("12", "Rock")]);
        assert_eq!(core.plex_browse_values("subformat").unwrap()[0].title, "Compilation");
        assert_eq!(core.plex_browse_albums("genre", "7").unwrap(), ["plex:201", "plex:202"]);
        assert!(core.plex_browse_values("mood").is_err(), "a filter the server doesn't have is an error");
        assert!(core.plex_browse_values("../secret").is_err());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn downloads_a_playlist_to_play_offline() {
        let part = |file: &str| json!([{ "Part": [{ "key": format!("/library/parts/{file}"), "file": format!("/music/{file}") }], "audioCodec": file.rsplit('.').next().unwrap() }]);
        let items = json!({ "MediaContainer": { "totalSize": 3, "Metadata": [
            { "ratingKey": "501", "title": "One", "Media": part("1/one.flac") },
            // The player can't decode WMA: Plex's MP3 is saved instead.
            { "ratingKey": "502", "title": "Two", "Media": part("2/two.wma") },
            { "ratingKey": "503", "title": "Three", "Media": part("3/three.mp3") },
        ] } })
        .to_string();
        let server = serve(move |p, _| match p {
            "/playlists/9/items" => Some(items.clone()),
            "/library/parts/1/one.flac" => Some("FLAC-DATA".into()),
            "/library/parts/3/three.mp3" => Some("MP3-ORIGINAL".into()),
            "/music/:/transcode/universal/start.mp3" => Some("MP3-FROM-PLEX".into()),
            _ => None,
        });
        let (core, dir) = core_for(&server, "offline");
        let events = std::sync::Arc::new(std::sync::Mutex::new(Vec::new()));
        let seen = events.clone();
        let emit = move |e: &str, v: serde_json::Value| seen.lock().unwrap().push((e.to_string(), v));
        let r = core.offline_download(&crate::offline::OfflineAsk { key: "9".into(), title: "Mix".into(), quality: "original".into(), ..Default::default() }, &emit).unwrap();
        assert_eq!((r.downloaded, r.kept, r.failed, r.cancelled), (3, 0, 0, false), "{}", r.error);
        let st = core.offline_state();
        assert_eq!(st.playlists.len(), 1);
        assert!(st.playlists[0].complete && st.playlists[0].saved == 3);
        let read = |k: &str| std::fs::read_to_string(&st.files[k]).unwrap();
        assert_eq!((read("501"), read("502"), read("503")), ("FLAC-DATA".into(), "MP3-FROM-PLEX".into(), "MP3-ORIGINAL".into()));
        assert!(st.files["501"].ends_with("501.flac") && st.files["502"].ends_with("502.mp3"));
        assert_eq!(core.offline_tracks("9").unwrap().len(), 3);
        // Again: nothing to fetch. Then progress came as events, ending with "finished".
        let r = core.offline_download(&crate::offline::OfflineAsk { key: "9".into(), title: "Mix".into(), quality: "original".into(), ..Default::default() }, &emit).unwrap();
        assert_eq!((r.downloaded, r.kept), (0, 3));
        assert!(events.lock().unwrap().last().is_some_and(|(e, v)| e == "offline" && v["finished"] == true));
        // Removed: the files go.
        let path = st.files["501"].clone();
        core.offline_remove("9").unwrap();
        assert!(core.offline_state().playlists.is_empty() && !std::path::Path::new(&path).exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn reads_an_albums_page() {
        let server = serve(|p, _| match p {
            "/library/metadata/201" => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"201","title":"Lust for Life","summary":" A review. \n","studio":"Polydor","originallyAvailableAt":"2017-07-21","Genre":[{"tag":"Pop"}],"Style":[{"tag":"Dream Pop"},{"tag":"Baroque Pop"}]}]}}"#.into()),
            "/library/metadata/202" => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"202","title":"Bare"}]}}"#.into()),
            "/library/metadata/203" => Some(r#"{"MediaContainer":{"size":0}}"#.into()),
            "/library/metadata/201/children" => Some(json!({ "MediaContainer": { "totalSize": 2, "Metadata": [
                song("301", "Love", 2017, 2, json!({ "parentIndex": 1 })),
                song("302", "Tomorrow Never Came", 2017, 1, json!({ "parentIndex": 2 })),
            ] } }).to_string()),
            _ => None,
        });
        let dir = std::env::temp_dir().join(format!("plexhub-album-{}", std::process::id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = server.clone();
            s.plex.section_key = "1".into();
        })
        .unwrap();
        let a = core.plex_album_info("plex:201").unwrap();
        assert_eq!((a.summary.as_str(), a.studio.as_str(), a.released.as_str()), ("A review.", "Polydor", "2017-07-21"));
        assert_eq!((a.genres.as_slice(), a.styles.as_slice()), (&["Pop".to_string()][..], &["Dream Pop".to_string(), "Baroque Pop".to_string()][..]));
        // Plex knows nothing more: all empty, not an error.
        let b = core.plex_album_info("plex:202").unwrap();
        assert!(b.summary.is_empty() && b.genres.is_empty() && b.released.is_empty());
        assert!(core.plex_album_info("plex:203").is_err());
        assert!(core.plex_album_info("a1b2c3").is_err());
        // The songs carry their numbers and discs.
        let songs = core.plex_album_tracks("plex:201").unwrap();
        assert_eq!(songs.iter().map(|t| (t.disc, t.track)).collect::<Vec<_>>(), [(1, 2), (2, 1)]);
        let _ = std::fs::remove_dir_all(dir);
    }
}
