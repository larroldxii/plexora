//! Sharing a song or an album: its page on the streaming services, so a friend can play it on theirs. Only a
//! sure match counts (the same artist, title and version, about the same length); the page falls
//! back to a link that searches the service (see shareSheet in ui/js/04-now-playing.js). And the
//! other way round: a link a friend sent, looked for in the library (linkSheet there).

use crate::covers::{base_title, wait_turn, DEEZER_GAP, ITUNES_GAP};
use crate::spotify::{first_artist, search_words};
use crate::library::{AlbumSummary, TrackRow};
use crate::{util, Core};
use anyhow::{bail, Context, Result};
use reqwest::Url;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashMap;
use std::time::{Duration, Instant};

#[derive(Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct ShareSong {
    /// "album" for a whole album (`title` is its name); a song otherwise.
    pub kind: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    /// Seconds (0: not known).
    pub duration: f64,
    /// An album's songs (0: not known).
    pub tracks: u32,
}

/// A song a service's search found.
#[derive(Clone, Debug, Default)]
struct Hit {
    title: String,
    artists: Vec<String>,
    album: String,
    secs: f64,
    url: String,
    /// A version with words cut out: only when there's no other.
    cleaned: bool,
    /// An album's songs (0: not known).
    tracks: u32,
}

const TIMEOUT: Duration = Duration::from_secs(12);

/// Words in a title's notes that make it another recording.
const VERSIONS: [&str; 26] = [
    "live", "remix", "mix", "rmx", "acoustic", "instrumental", "demo", "session", "sessions", "karaoke", "edit", "sped", "slowed", "cover",
    "unplugged", "reprise", "cappella", "acapella", "orchestral", "dub", "extended", "tribute", "stripped", "nightcore", "rerecorded", "version",
];

/// What a title says about which recording it is: the telling words in its notes ("(Live at …)",
/// "[X Remix]", "- Radio Edit"), sorted. Empty for the ordinary one.
pub(crate) fn version(title: &str) -> Vec<String> {
    let mut notes = String::new();
    let mut depth = 0;
    for c in title.chars() {
        match c {
            '(' | '[' => { depth += 1; notes.push(' '); }
            ')' | ']' => { depth -= 1; notes.push(' '); }
            _ if depth > 0 => notes.push(c),
            _ => {}
        }
    }
    if let Some((_, after)) = title.split_once(" - ") {
        notes.push(' ');
        notes.push_str(after);
    }
    let notes = notes.to_lowercase().replace("re-recorded", "rerecorded");
    let words: Vec<&str> = notes.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).collect();
    let mut out: Vec<String> = Vec::new();
    for (i, w) in words.iter().enumerate() {
        // "Album Version", "Remastered Version" and the like are the ordinary recording.
        let ordinary = i > 0 && matches!(words[i - 1], "album" | "single" | "original" | "explicit" | "clean" | "remastered" | "remaster" | "stereo" | "mono" | "lp" | "studio");
        if VERSIONS.contains(w) && !(ordinary && matches!(*w, "version" | "mix")) {
            out.push(w.trim_end_matches('s').to_string());
        }
    }
    out.sort();
    out.dedup();
    out
}

/// A title on its own: no notes, featured artists or "- Remastered 2011".
fn plain(title: &str) -> String {
    let mut t = base_title(title);
    if let Some((before, after)) = t.split_once(" - ") {
        let a = after.to_lowercase();
        if !before.trim().is_empty() && (a.contains("remaster") || !version(title).is_empty()) {
            t = before.to_string();
        }
    }
    let lower = t.to_lowercase();
    if lower.len() == t.len() {
        if let Some(i) = [" feat. ", " feat ", " ft. ", " featuring "].iter().filter_map(|c| lower.find(c)).min() {
            t.truncate(i);
        }
    }
    let key = util::norm_key(&t);
    if key.is_empty() { title.trim().to_lowercase() } else { key }
}

/// The artists credited in a name ("A, B & C feat. D"), and the whole name, without "The".
pub(crate) fn credits(s: &str) -> Vec<String> {
    let mut parts = vec![s.to_lowercase()];
    let mut all = parts.clone();
    for sep in [", ", " & ", " and ", " feat. ", " feat ", " ft. ", " featuring ", " with ", " x ", " / ", "; ", " (feat. "] {
        parts = parts.iter().flat_map(|p| p.split(sep).map(String::from).collect::<Vec<_>>()).collect();
    }
    all.extend(parts);
    all.iter()
        .map(|p| {
            let p = p.trim();
            let bare = p.strip_prefix("the ").unwrap_or(p);
            let key = util::norm_key(bare);
            if key.is_empty() { bare.to_string() } else { key } // ("!!!" has no letters)
        })
        .filter(|p| !p.is_empty())
        .collect()
}

/// The page of the hit that surely is this song: the same album first, then the nearest length.
fn pick(song: &ShareSong, hits: &[Hit]) -> Option<String> {
    let (title, kind, ours) = (plain(&song.title), version(&song.title), credits(&song.artist));
    let album = plain(&song.album);
    hits.iter()
        .filter(|h| h.url.starts_with("https://") && plain(&h.title) == title && version(&h.title) == kind)
        .filter(|h| h.artists.iter().flat_map(|a| credits(a)).any(|a| ours.contains(&a)))
        .filter_map(|h| {
            let off = if song.duration > 0.0 && h.secs > 0.0 { (h.secs - song.duration).abs() } else { 0.0 };
            let same_album = !song.album.trim().is_empty() && plain(&h.album) == album;
            // (the same album's copy may have a longer silence at its end)
            let allowed = if same_album { (song.duration * 0.1).max(15.0) } else { (song.duration * 0.04).max(6.0) };
            (off <= allowed).then_some(((h.cleaned, !same_album, off as u64), h))
        })
        .min_by_key(|(rank, _)| *rank)
        .map(|(_, h)| h.url.clone())
}

/// An album's name on its own: no edition, "- Single" or "- EP".
pub(crate) fn plain_album(title: &str) -> String {
    let t = title.trim();
    let t = [" - Single", " - EP"].iter().find_map(|x| t.strip_suffix(x)).unwrap_or(t);
    plain(t)
}

/// The page of the hit that surely is this album: the nearest number of songs, so the ordinary
/// one rather than a deluxe one. A single named after the album isn't the album.
fn pick_album(want: &ShareSong, hits: &[Hit]) -> Option<String> {
    let (title, kind, ours) = (plain_album(&want.title), version(&want.title), credits(&want.artist));
    hits.iter()
        .filter(|h| h.url.starts_with("https://") && plain_album(&h.title) == title && version(&h.title) == kind)
        .filter(|h| h.artists.iter().flat_map(|a| credits(a)).any(|a| ours.contains(&a)))
        .filter(|h| h.tracks == 0 || h.tracks * 2 >= want.tracks)
        .min_by_key(|h| (h.cleaned, if want.tracks > 0 && h.tracks > 0 { h.tracks.abs_diff(want.tracks) } else { 0 }))
        .map(|h| h.url.clone())
}

fn text(v: &Value) -> String {
    v.as_str().unwrap_or("").to_string()
}

impl Core {
    /// The song's page on "apple", "deezer" or "spotify"; None when it surely isn't found there.
    pub fn share_find(&self, service: &str, song: &ShareSong) -> Result<Option<String>> {
        if song.title.trim().is_empty() || song.artist.trim().is_empty() {
            return Ok(None);
        }
        if song.kind == "album" {
            return self.share_find_album(service, song);
        }
        // (a live or remixed song's notes are part of what to look for)
        let title = if version(&song.title).is_empty() { base_title(&song.title) } else { song.title.clone() };
        let q = search_words(&format!("{} {title}", first_artist(&song.artist)));
        let hits = match service {
            "apple" => self.itunes_songs(&q)?,
            "deezer" => self.deezer_songs(&q)?,
            "spotify" => {
                if !self.spotify_status().connected {
                    return Ok(None);
                }
                self.spotify_search(q, 10)?.iter().map(spotify_hit).collect()
            }
            _ => bail!("Unknown service"),
        };
        Ok(pick(song, &hits))
    }

    fn share_find_album(&self, service: &str, album: &ShareSong) -> Result<Option<String>> {
        let q = search_words(&format!("{} {}", first_artist(&album.artist), base_title(&album.title)));
        let hits: Vec<Hit> = match service {
            "apple" => self.itunes("search", &[("term", &q), ("media", "music"), ("entity", "album"), ("limit", "25")])?.iter().map(apple_album).collect(),
            "deezer" => self.deezer("search/album", &[("q", &q), ("limit", "25")])?["data"].as_array().into_iter().flatten().map(deezer_album).collect(),
            "spotify" => {
                if !self.spotify_status().connected {
                    return Ok(None);
                }
                self.spotify_search_albums(q, 10)?.iter().map(spotify_album).collect()
            }
            _ => bail!("Unknown service"),
        };
        Ok(pick_album(album, &hits))
    }

    fn itunes_songs(&self, q: &str) -> Result<Vec<Hit>> {
        Ok(self.itunes("search", &[("term", q), ("media", "music"), ("entity", "song"), ("limit", "25")])?.iter().map(apple_hit).collect())
    }

    /// Apple's public catalogue: "search" or "lookup".
    pub(crate) fn itunes(&self, what: &str, query: &[(&str, &str)]) -> Result<Vec<Value>> {
        wait_turn(&self.itunes_gate, ITUNES_GAP);
        let resp = self
            .http
            .get(format!("https://itunes.apple.com/{what}"))
            .query(query)
            .timeout(TIMEOUT)
            .send()
            .context("Couldn't reach Apple Music")?;
        if matches!(resp.status().as_u16(), 403 | 429) {
            *util::lock(&self.itunes_gate) = Instant::now() + Duration::from_secs(60);
            bail!("Apple Music asked to slow down");
        }
        let mut v: Value = resp.error_for_status()?.json()?;
        Ok(match v["results"].take() {
            Value::Array(a) => a,
            _ => Vec::new(),
        })
    }

    fn deezer_songs(&self, q: &str) -> Result<Vec<Hit>> {
        Ok(self.deezer("search/track", &[("q", q), ("limit", "25")])?["data"].as_array().into_iter().flatten().map(deezer_hit).collect())
    }

    pub(crate) fn deezer(&self, path: &str, query: &[(&str, &str)]) -> Result<Value> {
        wait_turn(&self.deezer_gate, DEEZER_GAP);
        let v: Value = self
            .http
            .get(format!("https://api.deezer.com/{path}"))
            .query(query)
            .timeout(TIMEOUT)
            .send()
            .context("Couldn't reach Deezer")?
            .error_for_status()?
            .json()?;
        if let Some(e) = v.get("error") {
            bail!("Deezer: {}", e["message"].as_str().unwrap_or("search failed"));
        }
        Ok(v)
    }

    /// What a link from a streaming service is of, and the library's copies of it.
    pub fn share_open(&self, link: &str) -> Result<Linked> {
        let mut out = self.link_read(link)?;
        // (Plex not answering: said plainly, not as a failed request)
        let unread = |_| anyhow::anyhow!("Couldn't get your library from Plex to look for “{}”. Is the server on, and can this device reach it?", out.title);
        let albums = self.library_albums().map_err(unread)?;
        if out.kind == "album" {
            out.albums = albums_like(&out, &albums);
        } else {
            let rows = self.library_track_rows().map_err(unread)?;
            if out.kind == "playlist" {
                let index = by_title(&rows);
                for i in &mut out.items {
                    i.song = have_song(&index, &i.title, &i.artist, &i.album, i.duration);
                }
                return Ok(out);
            }
            (out.songs, out.others) = songs_like(&out, &rows);
            // (a video's name can have the two the other way round)
            if out.service == "youtube" && out.songs.is_empty() && out.others.is_empty() {
                let mut swapped = out.clone();
                std::mem::swap(&mut swapped.title, &mut swapped.artist);
                (swapped.songs, swapped.others) = songs_like(&swapped, &rows);
                if !swapped.songs.is_empty() || !swapped.others.is_empty() {
                    out = swapped;
                }
            }
        }
        out.library_artist = credits(&out.artist)
            .iter()
            .find_map(|c| albums.iter().find(|a| credits(&a.artist).first() == Some(c)))
            .map(|a| a.artist.clone())
            .unwrap_or_default();
        Ok(out)
    }

    /// Which of these (a wishlist) are in the library now, in the same order.
    pub fn share_have(&self, items: &[ShareSong]) -> Result<Vec<Have>> {
        let albums = self.library_albums()?;
        let rows = if items.iter().any(|i| i.kind != "album") { self.library_track_rows()? } else { Vec::new() };
        let index = by_title(&rows);
        Ok(items
            .iter()
            .map(|i| {
                if i.kind == "album" {
                    let want = Linked { title: i.title.clone(), artist: i.artist.clone(), tracks: i.tracks, ..Default::default() };
                    Have { album: albums_like(&want, &albums).into_iter().next().unwrap_or_default(), song: None }
                } else {
                    Have { album: String::new(), song: have_song(&index, &i.title, &i.artist, &i.album, i.duration) }
                }
            })
            .collect())
    }

    /// Songs and albums by these words, from a music service's catalogue, to put on the wishlist:
    /// albums first, each with where the library has it (nowhere, if Plex isn't answering).
    pub fn share_search(&self, q: &str) -> Result<Vec<Found>> {
        let q = q.trim();
        if q.is_empty() {
            return Ok(Vec::new());
        }
        let mut out = match self.search_deezer(q) {
            Ok(v) if !v.is_empty() => v,
            r => match self.search_apple(q) {
                Ok(v) => v,
                Err(e) => return r.map_err(|_| e),
            },
        };
        let mut seen = std::collections::HashSet::new();
        out.retain(|f| !f.title.is_empty() && seen.insert(format!("{}|{}|{}", f.kind, f.title.to_lowercase(), f.artist.to_lowercase())));
        let asked: Vec<ShareSong> = out
            .iter()
            .map(|f| ShareSong { kind: f.kind.clone(), title: f.title.clone(), artist: f.artist.clone(), album: f.album.clone(), duration: f.duration, tracks: f.tracks })
            .collect();
        if let Ok(have) = self.share_have(&asked) {
            for (f, h) in out.iter_mut().zip(have) {
                f.have = h;
            }
        }
        Ok(out)
    }

    fn search_deezer(&self, q: &str) -> Result<Vec<Found>> {
        let rows = |v: Value| v["data"].as_array().cloned().unwrap_or_default();
        let mut out: Vec<Found> = rows(self.deezer("search/album", &[("q", q), ("limit", "8")])?)
            .iter()
            .map(|r| Found::of("album", deezer_album(r), text(&r["cover_medium"])))
            .collect();
        out.extend(rows(self.deezer("search/track", &[("q", q), ("limit", "25")])?).iter().map(|r| Found::of("song", deezer_hit(r), text(&r["album"]["cover_medium"]))));
        Ok(out)
    }

    fn search_apple(&self, q: &str) -> Result<Vec<Found>> {
        let cover = |r: &Value| text(&r["artworkUrl100"]).replace("100x100", "300x300");
        let find = |entity: &str, limit: &str| self.itunes("search", &[("term", q), ("media", "music"), ("entity", entity), ("limit", limit)]);
        let mut out: Vec<Found> = find("album", "8")?.iter().map(|r| Found::of("album", apple_album(r), cover(r))).collect();
        out.extend(find("song", "25")?.iter().map(|r| Found::of("song", apple_hit(r), cover(r))));
        Ok(out)
    }

    /// What of a wishlist the library has, if anything was added to it since `mark` (the newest song
    /// then; None: nothing was). With it, the mark for next time.
    pub fn wish_news(&self, items: &[ShareSong], mark: &str) -> Result<Option<(String, Vec<Have>)>> {
        let key = self.section_key()?;
        let v = self.plex_get(
            &format!("/library/sections/{key}/all"),
            &[("type", "10".into()), ("sort", "addedAt:desc".into()), ("X-Plex-Container-Start", "0".into()), ("X-Plex-Container-Size", "1".into())],
        )?;
        let t = &v["MediaContainer"]["Metadata"][0];
        let now = format!("{key}/{}/{}/{}", v["MediaContainer"]["totalSize"].as_u64().unwrap_or(0), text(&t["ratingKey"]), t["addedAt"].as_u64().unwrap_or(0));
        if now == mark {
            return Ok(None);
        }
        Ok(Some((now, self.share_have(items)?)))
    }

    fn link_read(&self, link: &str) -> Result<Linked> {
        let mut url = Url::parse(link).context("That isn't a link")?;
        let service = service_of(&url)?;
        let mut at = link_id(service, &url);
        // A short link (spotify.link/…, link.deezer.com/…): where it leads.
        if at.is_none() && matches!(service, "spotify" | "deezer") {
            let resp = self.http.get(url.clone()).timeout(TIMEOUT).send().context("Couldn't open the link")?;
            url = resp.url().clone();
            if service_of(&url).ok() == Some(service) {
                at = link_id(service, &url);
            }
            if at.is_none() && service == "spotify" {
                // (or a page that says where)
                let body = resp.text().unwrap_or_default();
                at = body.split("https://open.spotify.com/").skip(1).find_map(|rest| {
                    let end = rest.find(|c: char| !(c.is_ascii_alphanumeric() || matches!(c, '/' | '-'))).unwrap_or(rest.len());
                    link_id(service, &Url::parse(&format!("https://open.spotify.com/{}", &rest[..end])).ok()?)
                });
            }
        }
        let Some((kind, id)) = at else { bail!("That link isn't to a song, an album or a playlist") };
        if kind == "playlist" {
            let mut out = match service {
                "spotify" => spotify_list(&self.link_page(&format!("https://open.spotify.com/embed/playlist/{id}"))?).context("Couldn't read that Spotify playlist. Is it public?")?,
                "apple" => apple_list(&self.link_page(url.as_str())?).context("Couldn't read that Apple Music playlist. Is it public?")?,
                "deezer" => self.deezer_list(&id)?,
                _ => bail!("Playlists can be read from Spotify, Apple Music and Deezer only"),
            };
            if out.items.is_empty() {
                bail!("There are no songs in that playlist, or it isn't public");
            }
            if !out.cover.starts_with("https://") {
                out.cover.clear();
            }
            out.service = service.into();
            out.kind = kind.into();
            out.tracks = out.tracks.max(out.items.len() as u32);
            return Ok(out);
        }
        let album = kind == "album";
        let mut out = match service {
            "spotify" => {
                let page = self.link_page(&format!("https://open.spotify.com/embed/{kind}/{id}"))?;
                spotify_page(&page).context("Couldn't read that Spotify link")?
            }
            "apple" => {
                // The shop of the link's country: not every song is in every one.
                let country = url.path_segments().and_then(|mut p| p.next()).filter(|c| c.len() == 2).unwrap_or("us").to_string();
                let found = self.itunes("lookup", &[("id", &id), ("country", &country)])?;
                let r = found.first().context("Apple Music doesn't have that any more")?;
                let h = if album { apple_album(r) } else { apple_hit(r) };
                Linked { cover: text(&r["artworkUrl100"]).replace("100x100", "300x300"), ..Linked::of(h) }
            }
            "deezer" => {
                let r = self.deezer(&format!("{kind}/{id}"), &[])?;
                let h = if album { deezer_album(&r) } else { deezer_hit(&r) };
                Linked { cover: text(if album { &r["cover_medium"] } else { &r["album"]["cover_medium"] }), ..Linked::of(h) }
            }
            "youtube" => {
                let v: Value = self
                    .http
                    .get("https://www.youtube.com/oembed")
                    .query(&[("format", "json"), ("url", &format!("https://www.youtube.com/watch?v={id}"))])
                    .timeout(TIMEOUT)
                    .send()
                    .context("Couldn't reach YouTube")?
                    .error_for_status()
                    .context("YouTube doesn't have that any more")?
                    .json()?;
                let (title, artist) = video_song(v["title"].as_str().unwrap_or(""), v["author_name"].as_str().unwrap_or(""));
                Linked { title, artist, cover: text(&v["thumbnail_url"]), ..Default::default() }
            }
            _ => tidal_page(&self.link_page(&format!("https://tidal.com/{kind}/{id}"))?).context("Couldn't read that Tidal link")?,
        };
        if out.title.is_empty() {
            bail!("Couldn't read that link");
        }
        if !out.cover.starts_with("https://") {
            out.cover.clear();
        }
        out.service = service.into();
        out.kind = if album { "album" } else { "song" }.into();
        Ok(out)
    }

    fn deezer_list(&self, id: &str) -> Result<Linked> {
        let r = self.deezer(&format!("playlist/{id}"), &[("limit", "1")])?;
        let mut out = Linked {
            title: text(&r["title"]),
            artist: text(&r["creator"]["name"]),
            tracks: r["nb_tracks"].as_u64().unwrap_or(0) as u32,
            cover: text(&r["picture_medium"]),
            ..Default::default()
        };
        // A hundred at a time, up to LIST_MAX.
        while out.items.len() < LIST_MAX {
            let v = self.deezer(&format!("playlist/{id}/tracks"), &[("limit", "100"), ("index", &out.items.len().to_string())])?;
            let page = v["data"].as_array().cloned().unwrap_or_default();
            let n = page.len();
            out.items.extend(page.iter().map(|t| ListItem::of(deezer_hit(t), text(&t["album"]["cover_medium"]))));
            if n < 100 {
                break;
            }
        }
        Ok(out)
    }

    fn link_page(&self, url: &str) -> Result<String> {
        Ok(self.http.get(url).timeout(TIMEOUT).send().context("Couldn't open the link")?.error_for_status()?.text()?)
    }
}

/// A link's song or album, and where it is in the library.
#[derive(Serialize, Clone, Debug, Default)]
pub struct Linked {
    pub service: String,
    /// "song" or "album".
    pub kind: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub tracks: u32,
    /// A picture of it on the service.
    pub cover: String,
    /// The library's copies of the song, the best first…
    pub songs: Vec<TrackRow>,
    /// …and its other versions there (live, a remix, a radio edit).
    pub others: Vec<TrackRow>,
    /// The library's albums that are this one (their ids), the best first.
    pub albums: Vec<String>,
    /// The artist, as the library names them (empty: not there).
    pub library_artist: String,
    /// A playlist's songs (`artist` is whose it is, `tracks` how many it has: a service may show fewer).
    pub items: Vec<ListItem>,
}

/// The most songs read of a playlist.
const LIST_MAX: usize = 2000;

/// A song of a playlist, and the library's copy of it.
#[derive(Serialize, Clone, Debug, Default)]
pub struct ListItem {
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub cover: String,
    pub url: String,
    pub song: Option<TrackRow>,
}

impl ListItem {
    fn of(h: Hit, cover: String) -> ListItem {
        ListItem { title: h.title, artist: h.artists.join(", "), album: h.album, duration: h.secs, url: h.url, cover, song: None }
    }
}

/// A song or an album a search found.
#[derive(Serialize, Clone, Debug, Default)]
pub struct Found {
    /// "song" or "album".
    pub kind: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub tracks: u32,
    pub cover: String,
    pub url: String,
    pub have: Have,
}

impl Found {
    fn of(kind: &str, h: Hit, cover: String) -> Found {
        Found {
            kind: kind.into(),
            title: h.title,
            artist: h.artists.join(", "),
            album: h.album,
            duration: h.secs,
            tracks: h.tracks,
            url: h.url,
            cover: if cover.starts_with("https://") { cover } else { String::new() },
            have: Have::default(),
        }
    }
}

/// Where a wished-for song or album is in the library (neither: it isn't).
#[derive(Serialize, Clone, Debug, Default)]
pub struct Have {
    pub song: Option<TrackRow>,
    /// The album's id.
    pub album: String,
}

impl Linked {
    fn of(h: Hit) -> Linked {
        Linked { title: h.title, artist: h.artists.join(", "), album: h.album, duration: h.secs, tracks: h.tracks, ..Default::default() }
    }
}

/// The service a link is from. Only these are ever asked about a link.
fn service_of(url: &Url) -> Result<&'static str> {
    let host = url.host_str().unwrap_or("").trim_start_matches("www.").to_lowercase();
    if !matches!(url.scheme(), "https" | "http") {
        bail!("That isn't a link");
    }
    Ok(match host.as_str() {
        "open.spotify.com" | "spotify.link" | "spotify.app.link" => "spotify",
        "music.apple.com" | "itunes.apple.com" | "geo.music.apple.com" => "apple",
        "deezer.com" | "link.deezer.com" | "deezer.page.link" => "deezer",
        "youtube.com" | "music.youtube.com" | "m.youtube.com" | "youtu.be" => "youtube",
        "tidal.com" | "listen.tidal.com" => "tidal",
        h if h.starts_with("music.amazon.") => bail!("Amazon Music doesn't say what its links are of"),
        _ => bail!("That isn't a link from a music service Plexora knows"),
    })
}

/// What a link points at: "track", "album" or "playlist", and its id.
fn link_id(service: &str, url: &Url) -> Option<(&'static str, String)> {
    let ok = |s: &str| (!s.is_empty() && s.len() < 64 && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_'))).then(|| s.to_string());
    let param = |k: &str| url.query_pairs().find(|(n, _)| n == k).and_then(|(_, v)| ok(&v));
    let parts: Vec<&str> = url.path_segments()?.filter(|p| !p.is_empty()).collect();
    if service == "youtube" {
        let id = if url.host_str() == Some("youtu.be") { parts.first().and_then(|p| ok(p)) } else { param("v") };
        return id.map(|id| ("track", id)).or_else(|| param("list").map(|id| ("playlist", id)));
    }
    let at = parts.iter().position(|p| matches!(*p, "track" | "album" | "song" | "playlist"))?;
    let kind = match parts[at] {
        "album" => "album",
        "playlist" => "playlist",
        _ => "track",
    };
    if service == "apple" && kind == "playlist" {
        return parts.last().filter(|id| id.starts_with("pl.")).map(|id| (kind, id.to_string()));
    }
    if service == "apple" {
        // …/album/<name>/<id>?i=<song's id>, or …/song/<name>/<id>
        if let Some(song) = param("i") {
            return Some(("track", song));
        }
        let id = ok(parts.last()?.trim_start_matches("id"))?;
        return id.chars().all(|c| c.is_ascii_digit()).then_some((kind, id));
    }
    Some((kind, ok(parts.get(at + 1)?)?))
}

/// Spotify's player for other sites says what it plays, in the page's data.
fn spotify_entity(page: &str) -> Option<Value> {
    let from = page.find("\"entity\":")? + "\"entity\":".len();
    serde_json::Deserializer::from_str(&page[from..]).into_iter::<Value>().next()?.ok()
}

/// A playlist there: its first 100 songs.
fn spotify_list(page: &str) -> Option<Linked> {
    let v = spotify_entity(page)?;
    let image = v["visualIdentity"]["image"].as_array().and_then(|a| a.get(1).or(a.first())).map(|i| text(&i["url"]));
    let items = v["trackList"].as_array()?.iter().filter(|t| t["entityType"] != "episode").map(|t| ListItem {
        title: text(&t["title"]),
        artist: text(&t["subtitle"]).replace('\u{a0}', " "),
        duration: t["duration"].as_f64().unwrap_or(0.0) / 1000.0,
        url: text(&t["uri"]).strip_prefix("spotify:track:").map(|id| format!("https://open.spotify.com/track/{id}")).unwrap_or_default(),
        ..Default::default()
    });
    Some(Linked {
        title: text(&v["name"]),
        artist: text(&v["subtitle"]),
        cover: image.unwrap_or_default(),
        items: items.filter(|i| !i.title.is_empty()).collect(),
        ..Default::default()
    })
}

/// A playlist's page on Apple Music has its songs in the page's data.
fn apple_list(page: &str) -> Option<Linked> {
    let data = |mark: &str| -> Option<Value> {
        let at = page.find(mark)?;
        let from = at + page[at..].find('>')? + 1;
        serde_json::from_str(page[from..from + page[from..].find("</script>")?].trim()).ok()
    };
    let about = data("id=schema:music-playlist").or_else(|| data("id=\"schema:music-playlist\""))?;
    let body = data("id=\"serialized-server-data\"")?;
    let items = body["data"][0]["data"]["sections"]
        .as_array()?
        .iter()
        .flat_map(|x| x["items"].as_array().into_iter().flatten())
        .filter(|t| t["contentDescriptor"]["kind"] == "song" && t["artistName"].is_string())
        .map(|t| ListItem {
            title: text(&t["title"]),
            artist: text(&t["artistName"]),
            album: text(&t["tertiaryLinks"][0]["title"]),
            duration: t["duration"].as_f64().unwrap_or(0.0) / 1000.0,
            cover: text(&t["artwork"]["dictionary"]["url"]).replace("{w}x{h}bb.{f}", "300x300bb.jpg"),
            url: text(&t["contentDescriptor"]["url"]),
            song: None,
        });
    let items: Vec<ListItem> = items.collect();
    Some(Linked {
        title: text(&about["name"]),
        artist: text(&about["author"]["name"]),
        tracks: about["numTracks"].as_u64().unwrap_or(0) as u32,
        cover: items.first().map(|i| i.cover.clone()).unwrap_or_default(),
        items,
        ..Default::default()
    })
}

fn spotify_page(page: &str) -> Option<Linked> {
    let v = spotify_entity(page)?;
    let artists: Vec<String> = v["artists"].as_array().into_iter().flatten().map(|a| text(&a["name"])).collect();
    Some(Linked {
        title: text(&v["name"]),
        artist: if artists.is_empty() { text(&v["subtitle"]) } else { artists.join(", ") },
        duration: v["duration"].as_f64().unwrap_or(0.0) / 1000.0,
        tracks: v["trackList"].as_array().map_or(0, |t| t.len() as u32),
        cover: text(&v["visualIdentity"]["image"][0]["url"]),
        ..Default::default()
    })
}

/// Tidal's pages are titled "Artist - Title".
fn tidal_page(page: &str) -> Option<Linked> {
    let meta = |name: &str| {
        let key = format!("property=\"{name}\" content=\"");
        let from = page.find(&key)? + key.len();
        let v = &page[from..];
        Some(unescape(&v[..v.find('"')?]))
    };
    let name = meta("og:title")?;
    let (artist, title) = name.split_once(" - ")?;
    Some(Linked { title: title.into(), artist: artist.into(), cover: meta("og:image").unwrap_or_default(), ..Default::default() })
}

fn unescape(s: &str) -> String {
    s.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

/// The song and artist of a video: "Artist - Song (Official Video)", or the song alone on the
/// artist's own channel ("alt-J - Topic", "DaftPunkVEVO").
fn video_song(title: &str, channel: &str) -> (String, String) {
    if let Some(artist) = channel.strip_suffix(" - Topic") {
        return (title.trim().into(), artist.into());
    }
    // Without "ft. …" and "(Official Video)" at the end.
    let lower = title.to_ascii_lowercase();
    let end = [" ft. ", " feat. ", " feat "].iter().filter_map(|c| lower.find(c)).min().unwrap_or(title.len());
    let mut title = title[..end].trim();
    while let Some(i) = title.rfind(['(', '[']).filter(|i| *i > 0 && title.ends_with([')', ']'])) {
        let note = title[i..].to_ascii_lowercase();
        if !["official", "video", "audio", "lyric", "visuali"].iter().any(|w| note.contains(w)) || !version(title).is_empty() {
            break;
        }
        title = title[..i].trim_end();
    }
    match title.split_once(" - ").or_else(|| title.split_once(" \u{2013} ")) {
        Some((artist, song)) => (song.trim().into(), artist.trim().into()),
        None => (title.trim().into(), channel.trim_end_matches("VEVO").trim_end_matches(" Official").trim().into()),
    }
}

/// The library's copies of a link's song (the same album first, then the nearest length), and its
/// other versions there.
fn songs_like<'a>(link: &Linked, rows: impl IntoIterator<Item = &'a TrackRow>) -> (Vec<TrackRow>, Vec<TrackRow>) {
    let (title, kind, theirs, album) = (plain(&link.title), version(&link.title), credits(&link.artist), plain_album(&link.album));
    let mut songs = Vec::new();
    let mut others = Vec::new();
    for r in rows {
        if plain(&r.title) != title || !credits(&r.artist).iter().any(|a| theirs.contains(a)) {
            continue;
        }
        let off = if link.duration > 0.0 && r.duration > 0.0 { (r.duration - link.duration).abs() } else { 0.0 };
        let elsewhere = link.album.is_empty() || plain_album(&r.album) != album;
        if version(&r.title) == kind && off <= (link.duration * 0.06).max(12.0) {
            songs.push(((elsewhere, off as u64), r));
        } else {
            others.push(((elsewhere, off as u64), r));
        }
    }
    let best = |mut v: Vec<((bool, u64), &TrackRow)>| {
        v.sort_by_key(|(rank, _)| *rank);
        v.into_iter().take(6).map(|(_, r)| r.clone()).collect()
    };
    (best(songs), best(others))
}

/// The library's songs by title, to look up many at once.
fn by_title(rows: &[TrackRow]) -> HashMap<String, Vec<&TrackRow>> {
    let mut m: HashMap<String, Vec<&TrackRow>> = HashMap::new();
    for r in rows {
        m.entry(plain(&r.title)).or_default().push(r);
    }
    m
}

fn have_song(index: &HashMap<String, Vec<&TrackRow>>, title: &str, artist: &str, album: &str, duration: f64) -> Option<TrackRow> {
    let want = Linked { title: title.into(), artist: artist.into(), album: album.into(), duration, ..Default::default() };
    songs_like(&want, index.get(&plain(title))?.iter().copied()).0.into_iter().next()
}

/// The library's albums that are the link's, the nearest number of songs first.
fn albums_like(link: &Linked, albums: &[AlbumSummary]) -> Vec<String> {
    let (title, kind, theirs) = (plain_album(&link.title), version(&link.title), credits(&link.artist));
    let mut found: Vec<&AlbumSummary> = albums
        .iter()
        .filter(|a| plain_album(&a.album) == title && version(&a.album) == kind && credits(&a.artist).iter().any(|c| theirs.contains(c)))
        .collect();
    found.sort_by_key(|a| (a.tracks as u32).abs_diff(link.tracks));
    found.iter().take(6).map(|a| a.id.clone()).collect()
}

fn apple_hit(r: &Value) -> Hit {
    Hit {
        title: text(&r["trackName"]),
        artists: vec![text(&r["artistName"])],
        album: text(&r["collectionName"]),
        secs: r["trackTimeMillis"].as_f64().unwrap_or(0.0) / 1000.0,
        url: text(&r["trackViewUrl"]).trim_end_matches("&uo=4").to_string(),
        cleaned: r["trackExplicitness"] == "cleaned",
        tracks: 0,
    }
}

fn deezer_hit(r: &Value) -> Hit {
    Hit {
        title: text(&r["title"]),
        artists: vec![text(&r["artist"]["name"])],
        album: text(&r["album"]["title"]),
        secs: r["duration"].as_f64().unwrap_or(0.0),
        url: text(&r["link"]),
        cleaned: false,
        tracks: 0,
    }
}

fn spotify_hit(r: &Value) -> Hit {
    Hit {
        title: text(&r["name"]),
        artists: r["artists"].as_array().into_iter().flatten().map(|a| text(&a["name"])).collect(),
        album: text(&r["album"]["name"]),
        secs: r["duration_ms"].as_f64().unwrap_or(0.0) / 1000.0,
        url: text(&r["external_urls"]["spotify"]),
        cleaned: false,
        tracks: 0,
    }
}

fn apple_album(r: &Value) -> Hit {
    Hit {
        title: text(&r["collectionName"]),
        artists: vec![text(&r["artistName"])],
        url: text(&r["collectionViewUrl"]).trim_end_matches("?uo=4").to_string(),
        cleaned: r["collectionExplicitness"] == "cleaned",
        tracks: r["trackCount"].as_u64().unwrap_or(0) as u32,
        ..Default::default()
    }
}

fn deezer_album(r: &Value) -> Hit {
    Hit {
        title: text(&r["title"]),
        artists: vec![text(&r["artist"]["name"])],
        url: text(&r["link"]),
        tracks: r["nb_tracks"].as_u64().unwrap_or(0) as u32,
        ..Default::default()
    }
}

fn spotify_album(r: &Value) -> Hit {
    Hit { url: text(&r["external_urls"]["spotify"]), tracks: r["total_tracks"].as_u64().unwrap_or(0) as u32, ..spotify_hit(r) }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(title: &str, artist: &str, album: &str, duration: f64) -> ShareSong {
        ShareSong { title: title.into(), artist: artist.into(), album: album.into(), duration, ..Default::default() }
    }
    fn hit(title: &str, artist: &str, album: &str, secs: f64) -> Hit {
        Hit { title: title.into(), artists: vec![artist.into()], album: album.into(), secs, url: format!("https://x/{title}/{album}"), cleaned: false, tracks: 0 }
    }

    #[test]
    fn other_versions_are_not_the_song() {
        let hits = [
            hit("Breezeblocks (Live)", "alt-J", "Artists Den One (Live)", 226.0),
            hit("Breezeblocks (iTunes Session)", "alt-J", "iTunes Session", 226.0),
            hit("Breezeblocks (Tinlicker Remix)", "alt-J", "Remixes", 227.0),
            hit("Breezeblocks", "Tribute to alt-J", "Covers", 227.0),
        ];
        assert_eq!(pick(&song("Breezeblocks", "alt-J", "An Awesome Wave", 227.0), &hits), None);
        // …but a live one is found as the live one.
        assert_eq!(pick(&song("Breezeblocks (Live)", "alt-J", "", 226.0), &hits), Some(hits[0].url.clone()));
    }

    #[test]
    fn the_radio_edit_is_too_short() {
        let full = song("Get Lucky", "Daft Punk", "Random Access Memories", 369.0);
        let edit = hit("Get Lucky (Radio Edit - feat. Pharrell Williams and Nile Rodgers)", "Daft Punk", "Get Lucky", 248.0);
        let plain_edit = hit("Get Lucky", "Daft Punk, Pharrell Williams & Nile Rodgers", "Get Lucky - Single", 248.0);
        let album = hit("Get Lucky (feat. Pharrell Williams and Nile Rodgers)", "Daft Punk", "Random Access Memories", 369.0);
        assert_eq!(pick(&full, &[edit.clone(), plain_edit.clone()]), None);
        assert_eq!(pick(&full, &[edit, plain_edit, album.clone()]), Some(album.url));
    }

    #[test]
    fn same_album_first_and_loose_names() {
        let best = hit("Mr. Brightside - Remastered 2011", "The Killers", "Hot Fuss (Deluxe)", 224.0);
        let hits = [hit("Mr Brightside", "Killers", "Direct Hits", 222.0), best.clone()];
        assert_eq!(pick(&song("Mr. Brightside", "The Killers", "Hot Fuss", 222.0), &hits), Some(best.url));
        // Short names aren't found inside longer ones.
        assert_eq!(pick(&song("Take On Me", "a-ha", "", 225.0), &[hit("Take On Me", "Omaha Band", "", 225.0)]), None);
        assert!(version("Live Forever").is_empty() && version("Song (Album Version)").is_empty());
        // Songs whose names have no letters are told apart.
        assert_eq!(pick(&song("???", "!!!", "", 0.0), &[hit("...", "!!!", "", 0.0)]), None);
    }

    #[test]
    fn albums_not_their_singles() {
        let h = |title: &str, tracks| Hit { tracks, ..hit(title, "Daft Punk", "", 0.0) };
        let want = ShareSong { kind: "album".into(), tracks: 13, ..song("Random Access Memories", "Daft Punk", "", 0.0) };
        let hits = [h("Random Access Memories - Single", 1), h("Random Access Memories (10th Anniversary Edition)", 22), h("Random Access Memories", 13)];
        assert_eq!(pick_album(&want, &hits), Some(hits[2].url.clone()));
        assert_eq!(pick_album(&want, &hits[..1]), None);
        assert_eq!(pick_album(&want, &[Hit { artists: vec!["Someone".into()], ..hits[2].clone() }]), None);
    }

    #[test]
    fn links_say_what_they_are_of() {
        let id = |l: &str| {
            let u = Url::parse(l).unwrap();
            service_of(&u).ok().and_then(|s| link_id(s, &u).map(|(k, id)| format!("{s} {k} {id}"))).unwrap_or_default()
        };
        assert_eq!(id("https://open.spotify.com/intl-de/track/69kOkLUC?si=abc"), "spotify track 69kOkLUC");
        assert_eq!(id("https://open.spotify.com/album/4m2880"), "spotify album 4m2880");
        assert_eq!(id("https://music.apple.com/us/album/get-lucky/617154241?i=617154366"), "apple track 617154366");
        assert_eq!(id("https://music.apple.com/gb/album/an-awesome-wave/558262493"), "apple album 558262493");
        assert_eq!(id("https://music.apple.com/us/song/get-lucky/617154366"), "apple track 617154366");
        assert_eq!(id("https://www.deezer.com/en/track/67238735"), "deezer track 67238735");
        assert_eq!(id("https://music.youtube.com/watch?v=5NV6Rdv1a3I&si=x"), "youtube track 5NV6Rdv1a3I");
        assert_eq!(id("https://youtu.be/5NV6Rdv1a3I?t=3"), "youtube track 5NV6Rdv1a3I");
        assert_eq!(id("https://tidal.com/browse/track/20115564/u"), "tidal track 20115564");
        assert_eq!(id("https://open.spotify.com/playlist/37i9?si=1"), "spotify playlist 37i9");
        assert_eq!(id("https://music.apple.com/us/playlist/todays-hits/pl.f4d1-x"), "apple playlist pl.f4d1-x");
        assert_eq!(id("https://www.deezer.com/en/playlist/3155776842"), "deezer playlist 3155776842");
        for no in ["https://open.spotify.com/artist/37i9", "https://evil.example/track/1", "https://open.spotify.com.evil.example/track/1", "https://music.amazon.com/albums/B00", "ftp://tidal.com/track/1"] {
            assert_eq!(id(no), "", "{no}");
        }
    }

    #[test]
    fn a_link_in_the_library() {
        let row = |title: &str, artist: &str, album: &str, duration: f64| TrackRow {
            path: String::new(), album_id: String::new(), title: title.into(), artist: artist.into(), album: album.into(), year: 0, track: 0, disc: 0, duration,
            codec: String::new(), sample_rate: 0, bit_depth: 0, bitrate: 0, size: 0, key: String::new(), rating: 0, plays: 0, added: 0,
        };
        let rows = [row("Get Lucky (Radio Edit)", "Daft Punk", "Get Lucky", 248.0), row("Get Lucky", "Daft Punk", "Hits", 367.0), row("Get Lucky", "Daft Punk", "Random Access Memories", 369.0), row("Get Lucky", "Halestorm", "ReAniMate", 240.0)];
        let (title, artist) = video_song("Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams, Nile Rodgers", "DaftPunkVEVO");
        let mut link = Linked { title, artist, ..Default::default() };
        let (songs, others) = songs_like(&link, &rows);
        assert_eq!((songs.len(), others.len()), (2, 1));
        link = Linked { title: "Get Lucky (feat. Pharrell Williams)".into(), artist: "Daft Punk, Pharrell Williams".into(), album: "Random Access Memories".into(), duration: 369.0, ..Default::default() };
        assert_eq!(songs_like(&link, &rows).0[0].album, "Random Access Memories");
        link.artist = "Nobody".into();
        assert!(songs_like(&link, &rows).0.is_empty());
        assert_eq!(video_song("Breezeblocks", "alt-J - Topic"), ("Breezeblocks".into(), "alt-J".into()));
        assert_eq!(unescape("A &amp; B&#39;s"), "A & B's");
        // Many at once, as for a playlist or the wishlist.
        let index = by_title(&rows);
        assert_eq!(have_song(&index, "Get Lucky", "Daft Punk", "", 369.0).map(|r| r.album), Some("Random Access Memories".into()));
        assert!(have_song(&index, "Get Lucky (Live)", "Daft Punk", "", 369.0).is_none() && have_song(&index, "One More Time", "Daft Punk", "", 0.0).is_none());
    }

    /// Reads one link of each service (needs the internet).
    #[test]
    #[ignore]
    fn real_links() {
        let dir = std::env::temp_dir().join(format!("plexora-links-{}", std::process::id()));
        let core = Core::open(dir.clone()).unwrap();
        for l in [
            "https://open.spotify.com/track/69kOkLUCkxIZYexIgSG8rq", "https://open.spotify.com/album/4m2880jivSbbyEGAKfITCa",
            "https://music.apple.com/us/album/get-lucky/617154241?i=617154366", "https://music.apple.com/us/album/an-awesome-wave/558262493",
            "https://www.deezer.com/track/67238735", "https://www.deezer.com/en/album/6361163",
            "https://music.youtube.com/watch?v=5NV6Rdv1a3I", "https://tidal.com/browse/track/20115564",
        ] {
            println!("{l}\n  {:?}", core.link_read(l).map(|x| (x.kind, x.title, x.artist, x.album, x.duration, x.tracks, x.cover)));
        }
        for l in [
            "https://open.spotify.com/playlist/5ABHKGoOzxkaa28ttQV9sE", "https://music.apple.com/us/playlist/top-100-usa/pl.606afcbb70264d2eb2b51d8dbcfa6a12",
            "https://www.deezer.com/en/playlist/3155776842",
        ] {
            println!("{l}\n  {:?}", core.link_read(l).map(|x| (x.kind, x.title, x.artist, x.tracks, x.cover, x.items.len(), x.items.into_iter().next())));
        }
        let a = ShareSong { kind: "album".into(), tracks: 14, ..song("An Awesome Wave", "alt-J", "", 0.0) };
        for on in ["apple", "deezer"] {
            println!("album on {on}: {:?}", core.share_find(on, &a));
        }
        let _ = std::fs::remove_dir_all(dir);
    }

    /// Asks Apple Music and Deezer for a well-known song (needs the internet).
    #[test]
    #[ignore]
    fn on_the_real_services() {
        let dir = std::env::temp_dir().join(format!("plexora-share-{}", std::process::id()));
        let core = Core::open(dir.clone()).unwrap();
        for s in [
            song("Breezeblocks", "alt-J", "An Awesome Wave", 227.0),
            song("Get Lucky", "Daft Punk", "Random Access Memories", 369.0),
            song("Take On Me", "a-ha", "Hunting High and Low", 225.0),
            song("Zzqx Nobody Has This", "Qwxz Unknown", "", 200.0),
        ] {
            for on in ["apple", "deezer"] {
                println!("{} on {on}: {:?}", s.title, core.share_find(on, &s));
            }
        }
        let _ = std::fs::remove_dir_all(dir);
    }
}
