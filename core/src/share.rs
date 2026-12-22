//! Sharing a song: its page on the streaming services, so a friend can play it on theirs. Only a
//! sure match counts (the same artist, title and version, about the same length); the page falls
//! back to a link that searches the service (see shareSheet in ui/js/04-now-playing.js).

use crate::covers::{base_title, wait_turn, DEEZER_GAP, ITUNES_GAP};
use crate::spotify::{first_artist, search_words};
use crate::{util, Core};
use anyhow::{bail, Context, Result};
use serde::Deserialize;
use serde_json::Value;
use std::time::{Duration, Instant};

#[derive(Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct ShareSong {
    pub title: String,
    pub artist: String,
    pub album: String,
    /// Seconds (0: not known).
    pub duration: f64,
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
}

const TIMEOUT: Duration = Duration::from_secs(12);

/// Words in a title's notes that make it another recording.
const VERSIONS: [&str; 26] = [
    "live", "remix", "mix", "rmx", "acoustic", "instrumental", "demo", "session", "sessions", "karaoke", "edit", "sped", "slowed", "cover",
    "unplugged", "reprise", "cappella", "acapella", "orchestral", "dub", "extended", "tribute", "stripped", "nightcore", "rerecorded", "version",
];

/// What a title says about which recording it is: the telling words in its notes ("(Live at …)",
/// "[X Remix]", "- Radio Edit"), sorted. Empty for the ordinary one.
fn version(title: &str) -> Vec<String> {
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
fn credits(s: &str) -> Vec<String> {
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

fn text(v: &Value) -> String {
    v.as_str().unwrap_or("").to_string()
}

impl Core {
    /// The song's page on "apple", "deezer" or "spotify"; None when it surely isn't found there.
    pub fn share_find(&self, service: &str, song: &ShareSong) -> Result<Option<String>> {
        if song.title.trim().is_empty() || song.artist.trim().is_empty() {
            return Ok(None);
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

    fn itunes_songs(&self, q: &str) -> Result<Vec<Hit>> {
        wait_turn(&self.itunes_gate, ITUNES_GAP);
        let resp = self
            .http
            .get("https://itunes.apple.com/search")
            .query(&[("term", q), ("media", "music"), ("entity", "song"), ("limit", "25")])
            .timeout(TIMEOUT)
            .send()
            .context("Couldn't reach Apple Music")?;
        if matches!(resp.status().as_u16(), 403 | 429) {
            *util::lock(&self.itunes_gate) = Instant::now() + Duration::from_secs(60);
            bail!("Apple Music asked to slow down");
        }
        let v: Value = resp.error_for_status()?.json()?;
        Ok(v["results"].as_array().into_iter().flatten().map(apple_hit).collect())
    }

    fn deezer_songs(&self, q: &str) -> Result<Vec<Hit>> {
        wait_turn(&self.deezer_gate, DEEZER_GAP);
        let v: Value = self
            .http
            .get("https://api.deezer.com/search/track")
            .query(&[("q", q), ("limit", "25")])
            .timeout(TIMEOUT)
            .send()
            .context("Couldn't reach Deezer")?
            .error_for_status()?
            .json()?;
        if let Some(e) = v.get("error") {
            bail!("Deezer: {}", e["message"].as_str().unwrap_or("search failed"));
        }
        Ok(v["data"].as_array().into_iter().flatten().map(deezer_hit).collect())
    }
}

fn apple_hit(r: &Value) -> Hit {
    Hit {
        title: text(&r["trackName"]),
        artists: vec![text(&r["artistName"])],
        album: text(&r["collectionName"]),
        secs: r["trackTimeMillis"].as_f64().unwrap_or(0.0) / 1000.0,
        url: text(&r["trackViewUrl"]).trim_end_matches("&uo=4").to_string(),
        cleaned: r["trackExplicitness"] == "cleaned",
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
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(title: &str, artist: &str, album: &str, duration: f64) -> ShareSong {
        ShareSong { title: title.into(), artist: artist.into(), album: album.into(), duration }
    }
    fn hit(title: &str, artist: &str, album: &str, secs: f64) -> Hit {
        Hit { title: title.into(), artists: vec![artist.into()], album: album.into(), secs, url: format!("https://x/{title}/{album}"), cleaned: false }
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
