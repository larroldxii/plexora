//! Sharper album art: look up bigger front covers for albums whose best cover is small (the Cover
//! Art Archive, found through MusicBrainz, then Apple Music and Deezer), let the user review them,
//! then save the chosen ones as cover.jpg in the album folder (and, if asked, embed them in the
//! music files).

use crate::library::{self, norm_id, ArtSource};
use crate::musicbrainz::MbRelease;
use crate::tags::{self, TagEdit};
use crate::{art, progress, util, Core, Emit};
use anyhow::{bail, Context, Result};
use base64::Engine;
use serde::Serialize;
use serde_json::Value;
use std::collections::{HashSet, VecDeque};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// A bigger cover found for an album, waiting for the user to accept it.
#[derive(Serialize, Clone, Debug)]
pub struct CoverCandidate {
    pub id: String,
    pub artist: String,
    pub album: String,
    /// Size of the album's best cover now (0 when it has none).
    pub old_w: u32,
    pub old_h: u32,
    pub new_w: u32,
    pub new_h: u32,
    pub new_kb: u64,
    /// "tag": the MusicBrainz release id in the files' tags. "exact": same artist and title.
    /// "similar": same artist, and the titles only match without notes like "(Deluxe)".
    pub matched_by: String,
    /// The release it came from, e.g. "Title – Artist (2014, GB)". Empty for "tag".
    pub release: String,
    /// Where the cover came from: "MusicBrainz", "Apple Music" or "Deezer".
    pub source: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct CoverScan {
    pub total: usize,
    pub checked: usize,
    /// Albums whose cover is already at least the size asked for.
    pub already_sharp: usize,
    /// No confident MusicBrainz match, or the match has no cover.
    pub not_found: usize,
    /// A cover was found but it isn't clearly bigger (or isn't square).
    pub not_bigger: usize,
    pub failed: usize,
    /// The first lookup error, when some failed.
    pub error: String,
    pub candidates: Vec<CoverCandidate>,
    pub cancelled: bool,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct CoverApplyResult {
    pub albums: usize,
    pub files_embedded: usize,
    pub errors: Vec<String>,
    /// Albums whose new cover was sent to Plex.
    pub plex_updated: usize,
    /// Albums Plex doesn't have (or the path mapping on the Plex page doesn't cover).
    pub plex_not_found: usize,
    /// Why Plex couldn't be updated, if it couldn't (it's then skipped for the rest).
    pub plex_error: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct CoverPushResult {
    /// Albums with a cover clearly sharper than the copy Plex has.
    pub albums: usize,
    pub updated: usize,
    /// Albums Plex already has about as sharp as the library does.
    pub already: usize,
    pub not_found: usize,
    pub error: String,
    pub cancelled: bool,
}

/// What the scan needs about one album, copied out while the library is locked.
struct AlbumJob {
    id: String,
    artist: String,
    album: String,
    tracks: usize,
    mb_release: String,
    sources: Vec<ArtSource>,
}

enum Outcome {
    Sharp,
    NotFound,
    NotBigger,
    Failed(String),
    Found(CoverCandidate),
}

struct Found {
    bytes: Vec<u8>,
    matched_by: &'static str,
    release: String,
    source: &'static str,
}

/// An album found in a music store's search.
struct StoreAlbum {
    title: String,
    artist: String,
    tracks: u64,
    /// Its biggest cover.
    art: String,
}

/// Apple allows about 20 searches a minute; Deezer 50 requests in 5 seconds.
pub(crate) const ITUNES_GAP: Duration = Duration::from_millis(3100);
pub(crate) const DEEZER_GAP: Duration = Duration::from_millis(150);
/// Store covers bigger than this are shrunk to it (Apple's go up to 3000 px, several MB each).
const MAX_SAVED: u32 = 2000;

/// Wait until `gate` (the time the next request may go) allows another request, then book the next.
pub(crate) fn wait_turn(gate: &Mutex<Instant>, gap: Duration) {
    let mut next = util::lock(gate);
    let now = Instant::now();
    if *next > now {
        std::thread::sleep(*next - now);
    }
    *next = Instant::now() + gap;
}

/// Apple Music's address for a cover at its full size (up to 3000 px, never enlarged), from the
/// 100 px one its search returns.
pub(crate) fn itunes_full_art(url: &str) -> Option<String> {
    url.strip_suffix("100x100bb.jpg").map(|base| format!("{base}3000x3000bb.jpg"))
}

/// A title without edition or format notes: "Lydia (Single)" -> "Lydia",
/// "Album - EP" -> "Album", "X (Deluxe) [Remastered]" -> "X".
pub(crate) fn base_title(s: &str) -> String {
    let mut t = s.trim().to_string();
    loop {
        let before = t.len();
        for suf in [" - single", " - ep"] {
            let n = t.len();
            if n > suf.len() && t.is_char_boundary(n - suf.len()) && t[n - suf.len()..].eq_ignore_ascii_case(suf) {
                t.truncate(n - suf.len());
            }
        }
        let open = match t.chars().last() {
            Some(')') => Some('('),
            Some(']') => Some('['),
            _ => None,
        };
        if let Some(i) = open.and_then(|o| t.rfind(o)) {
            if i > 0 {
                t.truncate(i);
            }
        }
        t = t.trim_end().to_string();
        if t.len() == before {
            break;
        }
    }
    if t.is_empty() {
        s.trim().to_string()
    } else {
        t
    }
}

/// Same artist, allowing extra credits on either side ("Artist" vs "Artist feat. Someone").
pub(crate) fn same_artist(a: &str, b: &str) -> bool {
    let (a, b) = (util::norm_key(a), util::norm_key(b));
    if a.is_empty() || b.is_empty() {
        return false;
    }
    let (short, long) = if a.len() <= b.len() { (&a, &b) } else { (&b, &a) };
    a == b || (short.chars().count() >= 3 && long.starts_with(short.as_str()))
}

/// How an album title matches a MusicBrainz release title, if it does.
fn title_match(ours: &str, theirs: &str) -> Option<&'static str> {
    let (a, b) = (util::norm_key(ours), util::norm_key(theirs));
    if !a.is_empty() && a == b {
        return Some("exact");
    }
    let (a, b) = (util::norm_key(&base_title(ours)), util::norm_key(&base_title(theirs)));
    (!a.is_empty() && a == b).then_some("similar")
}

fn describe(r: &MbRelease) -> String {
    let extra: Vec<&str> = [r.date.get(0..4).unwrap_or(""), r.country.as_str()].into_iter().filter(|s| !s.is_empty()).collect();
    if extra.is_empty() {
        format!("{} – {}", r.title, r.artist)
    } else {
        format!("{} – {} ({})", r.title, r.artist, extra.join(", "))
    }
}

/// The Cover Art Archive's biggest ready-made size ("front-1200").
const FULL_SIZE: u32 = 1200;

/// How good a cover is, best last: big enough (1000 px) first, then a sure match (the tagged
/// release or the exact title) over a similar title, then size. So an exact 1000 px cover beats
/// a similar title's 2000 px one (which may be a remix or another edition), but a similar title's
/// big cover still beats a small exact one.
fn rank(side: u32, matched_by: &str) -> (bool, bool, u32) {
    (side >= 1000, matched_by != "similar", side)
}

/// Keep `bytes` as the best cover so far if it's better. True once it's a sure, full-size match
/// (stop looking).
fn keep_better(best: &mut Option<(Found, u32)>, bytes: Vec<u8>, matched_by: &'static str, release: String, source: &'static str) -> bool {
    let side = library::image_dims(&bytes).map_or(0, |(w, h)| w.min(h));
    if best.as_ref().map_or(true, |b| rank(side, matched_by) > rank(b.1, b.0.matched_by)) {
        *best = Some((Found { bytes, matched_by, release, source }, side));
    }
    done_at(best, FULL_SIZE)
}

/// Whether the best cover so far is a sure match at least `size` pixels (no need to look further).
fn done_at(best: &Option<(Found, u32)>, size: u32) -> bool {
    best.as_ref().map_or(false, |b| b.1 >= size && b.0.matched_by != "similar")
}

/// A store's album title without its format note: Apple Music lists "Title - Single" / "Title - EP".
fn store_title(s: &str) -> String {
    let t = s.trim();
    for suf in [" - single", " - ep"] {
        if t.len() > suf.len() && t.is_char_boundary(t.len() - suf.len()) && t[t.len() - suf.len()..].eq_ignore_ascii_case(suf) {
            return t[..t.len() - suf.len()].trim_end().to_string();
        }
    }
    t.to_string()
}

fn is_mbid(s: &str) -> bool {
    s.len() == 36 && s.chars().all(|c| c.is_ascii_hexdigit() || c == '-')
}

impl Core {
    pub(crate) fn cover_cache_path(&self, id: &str) -> PathBuf {
        self.cache_dir("covers").join(format!("{}.img", util::sha1_hex(norm_id(id))))
    }

    /// Look the album up and download the biggest front cover available: first the Cover Art
    /// Archive, then (when it has nothing full size) Apple Music and Deezer. Err only when every
    /// place tried couldn't be reached.
    fn find_cover(&self, job: &AlbumJob) -> Result<Option<Found>> {
        let mut best: Option<(Found, u32)> = None;
        let caa = self.caa_cover(job, &mut best);
        let vague = job.artist == "Unknown Artist" || base_title(&job.album).is_empty();
        let stores = if !done_at(&best, FULL_SIZE) && !vague { self.store_cover(job, &mut best) } else { Ok(()) };
        match best {
            Some((f, _)) => Ok(Some(f)),
            None => match (caa, stores) {
                (Err(e), Err(_)) => Err(e),
                _ => Ok(None),
            },
        }
    }

    /// The Cover Art Archive: the release id from the tags when there is one, else the best
    /// confident name matches on MusicBrainz. For each release its own cover, then its release
    /// group's (all editions of the album, often a better scan). Stops at the first full-size one.
    fn caa_cover(&self, job: &AlbumJob, best: &mut Option<(Found, u32)>) -> Result<()> {
        let tagged = is_mbid(&job.mb_release);
        // (kind, id, how it matched, release shown to the user)
        let mut attempts: Vec<(&'static str, String, &'static str, String)> = Vec::new();
        if tagged {
            attempts.push(("release", job.mb_release.clone(), "tag", String::new()));
        } else {
            if job.artist == "Unknown Artist" || base_title(&job.album).is_empty() {
                return Ok(()); // too vague to match safely
            }
            let mut matches: Vec<(MbRelease, &'static str)> = self
                .mb_search(&job.artist, &base_title(&job.album))?
                .into_iter()
                .filter(|r| r.score >= 85 && same_artist(&job.artist, &r.artist))
                .filter_map(|r| title_match(&job.album, &r.title).map(|m| (r, m)))
                .collect();
            // Exact titles first, then the same number of tracks, then MusicBrainz's own ranking.
            matches.sort_by_key(|(r, m)| (*m != "exact", r.tracks as usize != job.tracks, std::cmp::Reverse(r.score)));
            let mut groups = HashSet::new();
            for (r, m) in matches.iter().take(4) {
                attempts.push(("release", r.id.clone(), *m, describe(r)));
                if !r.release_group.is_empty() && groups.insert(r.release_group.clone()) {
                    attempts.push(("release-group", r.release_group.clone(), *m, describe(r)));
                }
            }
        }
        for (kind, id, matched_by, release) in attempts {
            match self.caa_front(kind, &id) {
                Ok(Some(bytes)) => {
                    if keep_better(best, bytes, matched_by, release, "MusicBrainz") {
                        break;
                    }
                }
                Ok(None) => {}
                Err(_) if best.is_some() => break, // keep what we have
                Err(e) => return Err(e),
            }
        }
        // A tagged release without a full-size cover: try the album's other editions too.
        if tagged && !done_at(best, FULL_SIZE) {
            if let Ok(rg) = self.mb_release_group(&job.mb_release) {
                if let (false, Ok(Some(bytes))) = (rg.is_empty(), self.caa_front("release-group", &rg)) {
                    keep_better(best, bytes, "tag", String::new(), "MusicBrainz");
                }
            }
        }
        Ok(())
    }

    /// Apple Music (covers up to 3000 px), then Deezer (1000 px) while no sure match at least that
    /// big has turned up: the same artist and title, exact titles first. Err only when no store
    /// could be searched.
    fn store_cover(&self, job: &AlbumJob, best: &mut Option<(Found, u32)>) -> Result<()> {
        type Search = fn(&Core, &str, &str) -> Result<Vec<StoreAlbum>>;
        let stores: [(&'static str, Search, u32); 2] = [("Apple Music", Core::itunes_albums, FULL_SIZE), ("Deezer", Core::deezer_albums, 1000)];
        let title = base_title(&job.album);
        let mut error = None;
        let mut searched = false;
        for (store, search, gives) in stores {
            if self.cancelled() || done_at(best, gives) {
                continue;
            }
            let found = match search(self, &job.artist, &title) {
                Ok(f) => f,
                Err(e) => {
                    error.get_or_insert(e);
                    continue;
                }
            };
            searched = true;
            let mut matches: Vec<(StoreAlbum, &'static str)> = found
                .into_iter()
                .filter(|a| same_artist(&job.artist, &a.artist))
                .filter_map(|a| title_match(&job.album, &a.title).map(|m| (a, m)))
                .collect();
            matches.sort_by_key(|(a, m)| (*m != "exact", a.tracks as usize != job.tracks));
            for (a, m) in matches.into_iter().take(2) {
                if let Ok(bytes) = self.store_art(&a.art) {
                    keep_better(best, bytes, m, format!("{} – {}", a.title, a.artist), store);
                    break;
                }
            }
        }
        match error {
            Some(e) if !searched => Err(e),
            _ => Ok(()),
        }
    }

    fn itunes_albums(&self, artist: &str, album: &str) -> Result<Vec<StoreAlbum>> {
        wait_turn(&self.itunes_gate, ITUNES_GAP);
        let resp = self
            .http
            .get("https://itunes.apple.com/search")
            .query(&[("term", format!("{artist} {album}")), ("media", "music".into()), ("entity", "album".into()), ("limit", "10".into())])
            .send()
            .context("Couldn't reach Apple Music")?;
        if matches!(resp.status().as_u16(), 403 | 429) {
            // Searched too fast: give it a minute before the next search.
            *util::lock(&self.itunes_gate) = Instant::now() + Duration::from_secs(60);
            bail!("Apple Music asked to slow down");
        }
        let v: Value = resp.error_for_status()?.json()?;
        Ok(v["results"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|r| {
                Some(StoreAlbum {
                    art: itunes_full_art(r["artworkUrl100"].as_str()?)?,
                    title: store_title(r["collectionName"].as_str().unwrap_or("")),
                    artist: r["artistName"].as_str().unwrap_or("").to_string(),
                    tracks: r["trackCount"].as_u64().unwrap_or(0),
                })
            })
            .collect())
    }

    fn deezer_albums(&self, artist: &str, album: &str) -> Result<Vec<StoreAlbum>> {
        wait_turn(&self.deezer_gate, DEEZER_GAP);
        let v: Value = self
            .http
            .get("https://api.deezer.com/search/album")
            .query(&[("q", format!("{artist} {album}")), ("limit", "10".into())])
            .send()
            .context("Couldn't reach Deezer")?
            .error_for_status()?
            .json()?;
        if let Some(e) = v.get("error") {
            bail!("Deezer: {}", e["message"].as_str().unwrap_or("search failed"));
        }
        Ok(v["data"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|r| {
                let art = r["cover_xl"].as_str().filter(|u| !u.is_empty() && !u.contains("/cover//"))?; // "//": no cover
                Some(StoreAlbum {
                    art: art.to_string(),
                    title: r["title"].as_str().unwrap_or("").to_string(),
                    artist: r["artist"]["name"].as_str().unwrap_or("").to_string(),
                    tracks: r["nb_tracks"].as_u64().unwrap_or(0),
                })
            })
            .collect())
    }

    /// Download a store's cover, shrunk to MAX_SAVED pixels if it's bigger.
    fn store_art(&self, url: &str) -> Result<Vec<u8>> {
        let bytes = self.http.get(url).send()?.error_for_status()?.bytes()?.to_vec();
        match library::image_dims(&bytes) {
            Some((w, h)) if w > MAX_SAVED || h > MAX_SAVED => art::fit_jpeg(&bytes, MAX_SAVED, 92),
            Some(_) => Ok(bytes),
            None => bail!("not an image"),
        }
    }

    fn check_album(&self, job: &AlbumJob, min: u32) -> Outcome {
        let (cw, ch) = library::largest_art(&job.sources).map(|(_, w, h)| (w, h)).unwrap_or((0, 0));
        if cw.min(ch) >= min {
            return Outcome::Sharp;
        }
        let found = match self.find_cover(job) {
            Ok(Some(f)) => f,
            Ok(None) => return Outcome::NotFound,
            Err(e) => return Outcome::Failed(format!("{e:#}")),
        };
        let Some((nw, nh)) = library::image_dims(&found.bytes) else { return Outcome::NotFound };
        let ratio = f64::from(nw) / f64::from(nh.max(1));
        // Only worth offering when clearly bigger, and still a square-ish front cover.
        if f64::from(nw.min(nh)) < f64::from(cw.min(ch)) * 1.4 || nw.min(nh) < 600 || !(0.85..=1.18).contains(&ratio) {
            return Outcome::NotBigger;
        }
        if let Err(e) = util::write_atomic(&self.cover_cache_path(&job.id), &found.bytes) {
            return Outcome::Failed(format!("Couldn't keep the downloaded cover: {e}"));
        }
        Outcome::Found(CoverCandidate {
            id: job.id.clone(),
            artist: job.artist.clone(),
            album: job.album.clone(),
            old_w: cw,
            old_h: ch,
            new_w: nw,
            new_h: nh,
            new_kb: found.bytes.len() as u64 / 1024,
            matched_by: found.matched_by.to_string(),
            release: found.release,
            source: found.source.to_string(),
        })
    }

    /// Look for bigger covers for every album whose best cover is under `min_size` pixels. Covers
    /// found are kept in the cache until `cover_apply` saves them; nothing in the library changes.
    pub fn cover_scan(&self, min_size: u32, emit: &Emit) -> Result<CoverScan> {
        let _job = self.begin_job("Finding bigger covers")?;
        self.library_root()?;
        let min = min_size.clamp(300, 3000);
        let jobs: VecDeque<AlbumJob> = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            lib.albums()
                .into_iter()
                .map(|a| {
                    let rel = norm_id(&a.id).to_string();
                    let mb_release = lib
                        .tracks
                        .iter()
                        .find(|t| t.rel_dir == rel && !t.mb_album_id.is_empty())
                        .map(|t| t.mb_album_id.clone())
                        .unwrap_or_default();
                    AlbumJob { sources: lib.art_candidates(&rel, None), mb_release, tracks: a.tracks, artist: a.artist, album: a.album, id: a.id }
                })
                .collect()
        };
        let total = jobs.len();
        let queue = Mutex::new(jobs);
        let out = Mutex::new(CoverScan { total, ..Default::default() });
        let done = AtomicUsize::new(0);
        let give_up = AtomicBool::new(false);
        progress(emit, "covers", "Looking for bigger covers", 0, total, "");
        // A few albums at a time: MusicBrainz searches are limited to one a second (shared by all
        // workers), but reading the current covers and downloading new ones can overlap them.
        std::thread::scope(|sc| {
            for _ in 0..4 {
                sc.spawn(|| loop {
                    if self.cancelled() || give_up.load(Ordering::Relaxed) {
                        break;
                    }
                    let Some(job) = util::lock(&queue).pop_front() else { break };
                    let outcome = self.check_album(&job, min);
                    let n = done.fetch_add(1, Ordering::Relaxed) + 1;
                    progress(emit, "covers", "Looking for bigger covers", n, total, &job.album.replace(['/', '\\'], "-"));
                    let mut o = util::lock(&out);
                    o.checked += 1;
                    match outcome {
                        Outcome::Sharp => o.already_sharp += 1,
                        Outcome::NotFound => o.not_found += 1,
                        Outcome::NotBigger => o.not_bigger += 1,
                        Outcome::Found(c) => o.candidates.push(c),
                        Outcome::Failed(e) => {
                            o.failed += 1;
                            if o.error.is_empty() {
                                o.error = e;
                            }
                        }
                    }
                    // Every lookup failing (offline, MusicBrainz down): stop instead of waiting
                    // out the whole library.
                    if o.failed >= 8 && o.not_found + o.not_bigger + o.candidates.len() == 0 {
                        give_up.store(true, Ordering::Relaxed);
                    }
                });
            }
        });
        let mut r = out.into_inner().unwrap_or_else(|e| e.into_inner());
        r.cancelled = self.cancelled();
        r.candidates.sort_by_key(|c| (c.artist.to_lowercase(), c.album.to_lowercase()));
        progress(emit, "covers", "done", r.checked, total, "");
        Ok(r)
    }

    /// Small preview of a found cover (data: URL) for the review list.
    pub fn cover_candidate_preview(&self, id: &str) -> Result<Option<String>> {
        let Ok(bytes) = fs::read(self.cover_cache_path(id)) else { return Ok(None) };
        let jpg = art::square_jpeg(&bytes, 240, 85)?;
        Ok(Some(format!("data:image/jpeg;base64,{}", base64::engine::general_purpose::STANDARD.encode(jpg))))
    }

    /// Save found covers: cover.jpg in each album folder (as downloaded), folder.jpg remade from it
    /// when the album has one, with `embed` the cover written into every track as well, and with
    /// `plex` the cover uploaded to the album in Plex (which would otherwise keep showing its old
    /// copy, and pick the small folder.jpg when it next refreshes).
    pub fn cover_apply(&self, ids: &[String], embed: bool, plex: bool, emit: &Emit) -> Result<CoverApplyResult> {
        let _job = self.begin_job("Upgrading covers")?;
        self.library_root()?;
        let folder_size = self.settings().folder_art_size.clamp(100, 1500);
        let mut r = CoverApplyResult::default();
        let mut retagged: Vec<String> = Vec::new();
        let mut plex_albums = None;
        if plex {
            progress(emit, "coverapply", "Finding the albums in Plex", 0, ids.len(), "");
            match self.plex_album_keys_by_folder() {
                Ok(m) => plex_albums = Some(m),
                Err(e) => r.plex_error = format!("{e:#}"),
            }
        }
        for (i, id) in ids.iter().enumerate() {
            if self.cancelled() {
                break;
            }
            let rel = norm_id(id).to_string();
            let (dir, paths, has_folder_jpg, name) = {
                let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
                let name = lib.album(&rel).map(|a| a.album).unwrap_or_else(|| rel.clone());
                let paths: Vec<String> = lib.tracks.iter().filter(|t| t.rel_dir == rel).map(|t| t.path.clone()).collect();
                (lib.dir_path(&rel), paths, lib.has_folder_jpg(&rel), name)
            };
            let label = name.replace(['/', '\\'], "-");
            progress(emit, "coverapply", "Saving covers", i, ids.len(), &label);
            let cache = self.cover_cache_path(id);
            let Ok(bytes) = fs::read(&cache) else {
                r.errors.push(format!("{name}: the downloaded cover is gone, search again"));
                continue;
            };
            let jpeg = if matches!(image::guess_format(&bytes), Ok(image::ImageFormat::Jpeg)) {
                bytes
            } else {
                match art::fit_jpeg(&bytes, 2000, 92) {
                    Ok(j) => j,
                    Err(e) => {
                        r.errors.push(format!("{name}: {e:#}"));
                        continue;
                    }
                }
            };
            if let Err(e) = util::write_atomic(&dir.join("cover.jpg"), &jpeg) {
                r.errors.push(format!("{name}: couldn't save cover.jpg ({e})"));
                continue;
            }
            if has_folder_jpg {
                // Keep Rockbox's copy in step with the new cover.
                if let Ok(small) = art::square_jpeg(&jpeg, folder_size, 90) {
                    let _ = util::write_atomic(&dir.join("folder.jpg"), &small);
                }
            }
            // Every Plex album holding the folder's songs (Plex can split one in two), kept there.
            let sent = plex_albums.as_ref().map(|m| {
                m.get(&util::path_key(&dir.to_string_lossy())).map(|keys| {
                    keys.iter().try_for_each(|k| {
                        self.plex_upload_poster(k, &jpeg)?;
                        let _ = self.plex_lock_poster(k);
                        anyhow::Ok(())
                    })
                })
            });
            match sent {
                Some(Some(Ok(()))) => r.plex_updated += 1,
                Some(Some(Err(e))) => {
                    r.plex_error = format!("{e:#}");
                    plex_albums = None; // Plex stopped answering: don't try every album
                }
                Some(None) => r.plex_not_found += 1,
                None => {}
            }
            if embed {
                for p in &paths {
                    if self.cancelled() {
                        break;
                    }
                    let file = Path::new(p).file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
                    progress(emit, "coverapply", "Embedding covers", i, ids.len(), &file);
                    match tags::write(&TagEdit { path: p.clone(), ..Default::default() }, Some(&jpeg)) {
                        Ok(()) => r.files_embedded += 1,
                        Err(e) => r.errors.push(format!("{file}: {e:#}")),
                    }
                }
                retagged.extend(paths);
            }
            self.library.write().unwrap_or_else(|e| e.into_inner()).refresh_dir_images(&rel);
            let _ = fs::remove_file(&cache);
            r.albums += 1;
        }
        if !retagged.is_empty() {
            self.refresh_paths(&retagged);
        }
        self.save_library()?;
        progress(emit, "coverapply", "done", ids.len(), ids.len(), "");
        emit("library-changed", serde_json::json!({}));
        Ok(r)
    }

    /// Give Plex each album's sharpest cover. Plex keeps its own copy of a cover, and when an album
    /// folder has a folder.jpg (the small copy made for Rockbox) it takes that one, so everything
    /// that shows the album through Plex (Plexora on a phone, Plexamp, a TV) gets a 500 px cover.
    /// Every album whose own cover (the art in its songs, or a cover image in its folder other than
    /// folder.jpg) is clearly bigger than the copy Plex has now gets it as its Plex poster.
    pub fn cover_push_plex(&self, emit: &Emit) -> Result<CoverPushResult> {
        let _job = self.begin_job("Sending covers to Plex")?;
        self.library_root()?;
        // (album name, folder, where its cover can come from) for every album with art.
        let albums: Vec<(String, PathBuf, Vec<ArtSource>)> = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            let dirs: std::collections::BTreeSet<&str> = lib.tracks.iter().map(|t| t.rel_dir.as_str()).collect();
            dirs.into_iter()
                .filter_map(|rel| {
                    let sources: Vec<ArtSource> = lib.art_candidates(rel, None).into_iter().filter(|s| !is_folder_jpg(s)).collect();
                    if sources.is_empty() {
                        return None;
                    }
                    let name = lib.album(rel).map(|a| a.album).unwrap_or_else(|| rel.to_string());
                    Some((name, lib.dir_path(rel), sources))
                })
                .collect()
        };
        progress(emit, "coverplex", "Finding the albums in Plex", 0, albums.len(), "");
        let in_plex = self.plex_album_keys_by_folder()?;
        let thumbs = self.plex_album_thumbs()?;
        let mut r = CoverPushResult::default();
        for (i, (name, dir, sources)) in albums.iter().enumerate() {
            if self.cancelled() {
                r.cancelled = true;
                break;
            }
            progress(emit, "coverplex", "Comparing covers with Plex", i, albums.len(), &name.replace(['/', '\\'], "-"));
            let Some(keys) = in_plex.get(&util::path_key(&dir.to_string_lossy())) else {
                r.not_found += 1;
                continue;
            };
            match self.send_to_albums(keys, sources, Some(&thumbs)) {
                Ok(Pushed::Sent) => {
                    r.albums += 1;
                    r.updated += 1;
                }
                Ok(Pushed::Already) => r.already += 1,
                Ok(Pushed::NoArt) => {}
                Err(e) => {
                    r.albums += 1;
                    r.error = format!("{e:#}");
                    break;
                }
            }
        }
        progress(emit, "coverplex", "done", albums.len(), albums.len(), "");
        Ok(r)
    }

    /// send_sharpest_cover for each Plex album holding one folder's songs: Sent when any of them
    /// got the cover, Already when none needed it.
    fn send_to_albums(&self, keys: &[String], sources: &[ArtSource], thumbs: Option<&std::collections::HashMap<String, String>>) -> Result<Pushed> {
        let mut out = Pushed::NoArt;
        for key in keys {
            match self.send_sharpest_cover(key, sources, thumbs.and_then(|t| t.get(key)).map(String::as_str))? {
                Pushed::Sent => out = Pushed::Sent,
                Pushed::Already if !matches!(out, Pushed::Sent) => out = Pushed::Already,
                _ => {}
            }
        }
        Ok(out)
    }

    /// Give a Plex album the sharpest of `sources` when that's clearly bigger than the cover Plex
    /// has (at `thumb`; looked up when None), and keep it there.
    fn send_sharpest_cover(&self, key: &str, sources: &[ArtSource], thumb: Option<&str>) -> Result<Pushed> {
        let thumb = match thumb {
            Some(t) => Some(t.to_string()),
            None => self.plex_album_thumb(key)?,
        };
        // How sharp Plex's copy is (0 when it has none, or it couldn't be read).
        let plex_side = thumb
            .and_then(|t| self.plex_bytes(&t, Duration::from_secs(30)).ok())
            .and_then(|b| library::image_dims(&b))
            .map_or(0, |(w, h)| w.min(h));
        let Some((bytes, w, h)) = sharpest_art(sources) else { return Ok(Pushed::NoArt) };
        if !worth_sending(w.min(h), plex_side) {
            return Ok(Pushed::Already);
        }
        // Sent as it is when it's a JPEG of a sensible size, else as a JPEG of at most 2000 px.
        let jpeg = if matches!(image::guess_format(&bytes), Ok(image::ImageFormat::Jpeg)) && w.max(h) <= 2000 {
            bytes
        } else {
            match art::fit_jpeg(&bytes, 2000, 92) {
                Ok(j) => j,
                Err(_) => return Ok(Pushed::NoArt),
            }
        };
        self.plex_upload_poster(key, &jpeg)?;
        let _ = self.plex_lock_poster(key);
        Ok(Pushed::Sent)
    }

    /// Albums just imported (plex_cover_wait): once Plex has added one, it gets the album's
    /// sharpest cover, as Plex takes the small folder.jpg by itself. Called every half minute;
    /// an album Plex hasn't added after 20 minutes is let go.
    pub fn plex_cover_followup(&self) {
        let due: Vec<String> = {
            let mut w = util::lock(&self.plex_cover_wait);
            w.retain(|(_, at)| at.elapsed() < Duration::from_secs(20 * 60));
            w.iter().filter(|(_, at)| at.elapsed() >= Duration::from_secs(60)).map(|(d, _)| d.clone()).collect()
        };
        if due.is_empty() {
            return;
        }
        let Ok(recent) = self.plex_recent_albums_by_folder() else { return }; // Plex isn't answering: later
        for dir in due {
            let Some(keys) = recent.get(&util::path_key(&dir)) else { continue }; // not in Plex yet
            let sources: Vec<ArtSource> = {
                let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
                let rel = util::rel_string(&lib.root_path(), Path::new(&dir));
                lib.art_candidates(&rel, None).into_iter().filter(|s| !is_folder_jpg(s)).collect()
            };
            if self.send_to_albums(keys, &sources, None).is_err() {
                continue; // tried again in half a minute
            }
            util::lock(&self.plex_cover_wait).retain(|(d, _)| *d != dir);
        }
    }
}

enum Pushed {
    Sent,
    Already,
    NoArt,
}

fn is_folder_jpg(s: &ArtSource) -> bool {
    matches!(s, ArtSource::File(p) if p.file_name().is_some_and(|n| n.eq_ignore_ascii_case("folder.jpg")))
}

/// The biggest of an album's covers: (image bytes, width, height). Cover images in the folder are
/// measured from their headers and only the winner is read in full, as they can be large and on a
/// network drive.
fn sharpest_art(sources: &[ArtSource]) -> Option<(Vec<u8>, u32, u32)> {
    let mut best: Option<(Option<Vec<u8>>, &ArtSource, u32, u32)> = None;
    for s in sources {
        let (bytes, (w, h)) = match s {
            ArtSource::File(p) => match image::image_dimensions(p) {
                Ok(d) => (None, d),
                Err(_) => continue,
            },
            ArtSource::Embedded(_) => {
                let Some(b) = s.bytes() else { continue };
                let Some(d) = library::image_dims(&b) else { continue };
                (Some(b), d)
            }
        };
        if best.as_ref().map_or(true, |b| w.min(h) > b.2.min(b.3)) {
            best = Some((bytes, s, w, h));
        }
    }
    let (bytes, src, w, h) = best?;
    Some((bytes.or_else(|| src.bytes())?, w, h))
}

/// Whether an album's own cover (`ours`, its shorter side in pixels) is worth sending to Plex,
/// whose copy is `plex` pixels (0 for none): only when it's clearly sharper.
fn worth_sending(ours: u32, plex: u32) -> bool {
    plex == 0 || f64::from(ours) >= f64::from(plex) * 1.4
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base_title_drops_edition_notes() {
        assert_eq!(base_title("Lydia (Single)"), "Lydia");
        assert_eq!(base_title("Ateriavia (Deluxe Edition)"), "Ateriavia");
        assert_eq!(base_title("Album - EP"), "Album");
        assert_eq!(base_title("X (Deluxe) [Remastered]"), "X");
        assert_eq!(base_title("(What's the Story) Morning Glory?"), "(What's the Story) Morning Glory?");
        assert_eq!(base_title("(Untitled)"), "(Untitled)");
        assert_eq!(base_title("  Plain  "), "Plain");
    }

    #[test]
    fn artist_matching_is_strict_but_allows_extra_credits() {
        assert!(same_artist("Beach House", "Beach House"));
        assert!(same_artist("AC/DC", "AC-DC"));
        assert!(same_artist("Artist", "Artist feat. Someone"));
        assert!(!same_artist("Air", "Fairport Convention"));
        assert!(!same_artist("", "Anyone"));
    }

    #[test]
    fn title_matching_marks_loose_matches() {
        assert_eq!(title_match("Depression Cherry", "Depression Cherry"), Some("exact"));
        assert_eq!(title_match("xx (Bonus Track Version)", "xx"), Some("similar"));
        assert_eq!(title_match("Avalon", "Avalon Sutra"), None);
        // Apple Music's " - Single" / " - EP" is a format note, not part of the title.
        assert_eq!(title_match("Shaken by a Low Sound", "Shaken By A Low Sound"), Some("exact"));
        assert_eq!(title_match("NE CMOTPN", &store_title("NE CMOTPN - Single")), Some("exact"));
        assert_eq!(title_match("It Can't Come Quickly Enough (Hardtekk)", &store_title("It Can't Come Quickly Enough (Hardtekk) - EP")), Some("exact"));
        assert_eq!(title_match("я не счастлив", &store_title("я не счастлив (Remix) - Single")), Some("similar"));
        assert!(same_artist("STAKILLAZ;ZAYDERA", "STAKILLAZ & ZAYDERA"));
    }

    #[test]
    fn a_sure_match_beats_a_bigger_similar_one() {
        assert!(rank(1000, "exact") > rank(2000, "similar"));
        assert!(rank(1000, "tag") > rank(2000, "similar"));
        assert!(rank(2000, "similar") > rank(600, "exact")); // a small exact cover isn't worth it
        assert!(rank(1500, "exact") > rank(1200, "exact"));
    }

    #[test]
    fn apple_music_cover_address_asks_for_full_size() {
        assert_eq!(
            itunes_full_art("https://is1-ssl.mzstatic.com/image/thumb/Music221/v4/f4/dc/x.png/100x100bb.jpg").as_deref(),
            Some("https://is1-ssl.mzstatic.com/image/thumb/Music221/v4/f4/dc/x.png/3000x3000bb.jpg")
        );
        assert_eq!(itunes_full_art("https://example.com/cover.jpg"), None);
    }

    #[test]
    fn plex_gets_the_sharpest_cover_but_never_folder_jpg() {
        let dir = std::env::temp_dir().join(format!("plexhub-push-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let save = |name: &str, side: u32| {
            let p = dir.join(name);
            image::RgbImage::new(side, side).save(&p).unwrap();
            ArtSource::File(p)
        };
        let (folder, cover, front) = (save("folder.jpg", 500), save("cover.png", 1000), save("front.jpg", 700));
        assert!(is_folder_jpg(&folder) && !is_folder_jpg(&cover));
        assert!(is_folder_jpg(&ArtSource::File(dir.join("Folder.JPG"))));
        let (bytes, w, h) = sharpest_art(&[front, cover, ArtSource::File(dir.join("missing.jpg"))]).unwrap();
        assert_eq!((w, h), (1000, 1000));
        assert_eq!(library::image_dims(&bytes), Some((1000, 1000))); // the winner's own bytes
        assert!(sharpest_art(&[ArtSource::File(dir.join("missing.jpg"))]).is_none());
        // Sent only when clearly sharper than Plex's copy, or Plex has none.
        assert!(worth_sending(1000, 500));
        assert!(worth_sending(300, 0));
        assert!(!worth_sending(600, 500));
        assert!(!worth_sending(2000, 2000));
        let _ = fs::remove_dir_all(&dir);
    }
}
