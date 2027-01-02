//! New albums by the favourite artists that aren't in the library, for a section of Home (newMusic in
//! ui/js/06-home.js). They come from Deezer, which is sent the artists' names and nothing else, and
//! only once the user has turned it on (Settings::new_music). Each artist is looked up about once a
//! day; what was found is kept in newmusic.json. (NewMusic.kt has the same for Android.)

use crate::share::{credits, plain_album, version, ShareSong};
use crate::{log, util, Core};
use anyhow::Result;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashSet};

/// An artist is looked up again after this long (seconds).
const AGAIN: u64 = 20 * 3600;
/// How long an album is new (seconds).
const NEW_FOR: u64 = 365 * 86400;
/// The most pages of an artist's albums read, 100 each.
const PAGES: usize = 5;

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub struct NewAlbum {
    pub title: String,
    /// As the library names them.
    pub artist: String,
    /// When it came out, or will: "2026-12-04".
    pub date: String,
    pub cover: String,
    /// Its page on Deezer.
    pub url: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct NewMusic {
    /// Newest first.
    pub albums: Vec<NewAlbum>,
    /// Some of the artists are due to be looked up.
    pub due: bool,
    /// Why some couldn't be looked up just now.
    pub error: String,
}

/// What's known of an artist, and when that was asked.
#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct Known {
    at: u64,
    albums: Vec<NewAlbum>,
}

/// A time as a date: "2026-12-04".
fn day(secs: u64) -> String {
    log::stamp(secs)[..10].to_string()
}

type Ask<'a> = &'a dyn Fn(&str, &[(&str, &str)]) -> Result<Value>;

fn rows(v: &Value) -> &[Value] {
    v["data"].as_array().map_or(&[], Vec::as_slice)
}

fn text(v: &Value) -> String {
    v.as_str().unwrap_or("").to_string()
}

fn web(v: &Value) -> String {
    v.as_str().filter(|u| u.starts_with("https://")).unwrap_or("").to_string()
}

/// A name that isn't one artist's.
fn nobody(name: &str) -> bool {
    name.trim().is_empty() || matches!(util::norm_key(name).as_str(), "variousartists" | "various" | "unknownartist")
}

/// The artist's albums on Deezer. Of several with the same name, the one with an album the library has
/// (`owned`: plain titles); with none that has, only a name nobody shares is sure enough.
fn albums_of(ask: Ask, name: &str, owned: &HashSet<String>) -> Result<Vec<Value>> {
    let key = credits(name).into_iter().next();
    let found = ask("search/artist", &[("q", name), ("limit", "25")])?;
    let mut same: Vec<&Value> = rows(&found).iter().filter(|a| credits(a["name"].as_str().unwrap_or("")).into_iter().next() == key).collect();
    same.sort_by_key(|a| std::cmp::Reverse(a["nb_fan"].as_u64().unwrap_or(0)));
    let alone = same.len() == 1;
    for a in same.into_iter().take(4) {
        let Some(id) = a["id"].as_u64() else { continue };
        let mut all = Vec::new();
        for page in 0..PAGES {
            let got = ask(&format!("artist/{id}/albums"), &[("limit", "100"), ("index", &(page * 100).to_string())])?;
            all.extend_from_slice(rows(&got));
            if rows(&got).len() < 100 {
                break;
            }
        }
        if alone || all.iter().any(|r| owned.contains(&plain_album(r["title"].as_str().unwrap_or("")))) {
            return Ok(all);
        }
    }
    Ok(Vec::new())
}

/// The albums and EPs among these that came out since `since`, each once (not its clean or deluxe copy too).
fn new_ones(name: &str, all: &[Value], since: &str) -> Vec<NewAlbum> {
    let mut new: Vec<&Value> = all
        .iter()
        .filter(|r| matches!(r["record_type"].as_str(), Some("album" | "ep")) && r["release_date"].as_str().is_some_and(|d| d.len() == 10 && d >= since))
        .collect();
    // (the one with the most listeners stands for its copies)
    new.sort_by_key(|r| std::cmp::Reverse(r["fans"].as_u64().unwrap_or(0)));
    let mut seen = HashSet::new();
    new.into_iter()
        .filter(|r| {
            let t = r["title"].as_str().unwrap_or("");
            !t.is_empty() && seen.insert((plain_album(t), version(t)))
        })
        .map(|r| NewAlbum { title: text(&r["title"]), artist: name.to_string(), date: text(&r["release_date"]), cover: web(&r["cover_medium"]), url: web(&r["link"]) })
        .collect()
}

impl Core {
    /// New albums by `artists` that the library doesn't have, as far as that's known. `look`: first
    /// asks Deezer about the artists it wasn't asked about lately. Turned off, nothing is asked and
    /// what was kept goes.
    pub fn new_music(&self, artists: &[String], look: bool) -> Result<NewMusic> {
        self.new_music_by(artists, look, &|path, query| self.deezer(path, query))
    }

    fn new_music_by(&self, artists: &[String], look: bool, ask: Ask) -> Result<NewMusic> {
        let file = self.data_dir.join("newmusic.json");
        if !self.settings().new_music {
            let _ = std::fs::remove_file(&file);
            return Ok(NewMusic::default());
        }
        let now = util::now_secs();
        let since = day(now.saturating_sub(NEW_FOR));
        let mut known: BTreeMap<String, Known> = std::fs::read(&file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        // (a time ahead of now: the clock was wrong then)
        let due = |known: &BTreeMap<String, Known>, a: &String| !nobody(a) && known.get(a).map_or(true, |k| k.at > now || now - k.at > AGAIN);
        let mut out = NewMusic::default();
        if look && artists.iter().any(|a| due(&known, a)) {
            let library = self.library_albums()?;
            let mut failed = 0;
            for a in artists {
                if !due(&known, a) {
                    continue;
                }
                if !self.settings().new_music {
                    return self.new_music_by(artists, false, ask); // (turned off meanwhile)
                }
                let owned = library.iter().filter(|x| x.artist == *a).map(|x| plain_album(&x.album)).collect();
                match albums_of(ask, a, &owned) {
                    Ok(all) => {
                        failed = 0;
                        known.insert(a.clone(), Known { at: now, albums: new_ones(a, &all, &since) });
                    }
                    Err(e) => {
                        failed += 1;
                        out.error = e.to_string();
                        if failed == 2 {
                            break; // not reached, most likely: the rest next time
                        }
                    }
                }
            }
            known.retain(|a, _| artists.contains(a));
            util::write_atomic(&file, &serde_json::to_vec(&known)?)?;
        }
        out.due = artists.iter().any(|a| due(&known, a));
        let mut seen = HashSet::new();
        let mut all: Vec<NewAlbum> = artists
            .iter()
            .filter_map(|a| known.get(a))
            .flat_map(|k| &k.albums)
            .filter(|x| x.date >= since && seen.insert(if x.url.is_empty() { format!("{}|{}", x.artist, x.title) } else { x.url.clone() }))
            .cloned()
            .collect();
        if !all.is_empty() {
            let asked: Vec<ShareSong> = all.iter().map(|x| ShareSong { kind: "album".into(), title: x.title.clone(), artist: x.artist.clone(), ..Default::default() }).collect();
            let mut have = self.share_have(&asked)?.into_iter();
            all.retain(|_| have.next().map_or(true, |h| h.album.is_empty()));
        }
        all.sort_by(|a, b| b.date.cmp(&a.date).then_with(|| a.title.cmp(&b.title)));
        out.albums = all;
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::Sandbox;
    use anyhow::bail;
    use serde_json::json;
    use std::cell::{Cell, RefCell};

    fn album(title: &str, kind: &str, date: &str, fans: u64) -> Value {
        json!({ "title": title, "record_type": kind, "release_date": date, "fans": fans, "link": format!("https://d/{title}/{fans}"), "cover_medium": "https://c/1" })
    }

    #[test]
    fn new_albums_by_the_right_artist_that_arent_here() {
        let bx = Sandbox::new("newmusic");
        bx.index(vec![
            bx.song("Juno/First/01.flac", "Juno", "First Light", "A", 1, b"a"),
            bx.song("Juno/Have/01.flac", "Juno", "Already Here", "A", 1, b"b"),
            bx.song("Lone/X/01.flac", "Lone", "Basement", "A", 1, b"c"),
        ]);
        let core = bx.core();
        let soon = day(util::now_secs() + 20 * 86400);
        let lately = day(util::now_secs() - 30 * 86400);
        let asked = RefCell::new(Vec::new());
        let down = Cell::new(false);
        let ask = |path: &str, q: &[(&str, &str)]| -> Result<Value> {
            asked.borrow_mut().push(format!("{path} {}", q[0].1));
            if down.get() {
                bail!("Couldn't reach Deezer");
            }
            Ok(match (path, q[0].1) {
                // (the more popular Juno is somebody else)
                ("search/artist", "Juno") => json!({ "data": [{ "id": 1, "name": "Juno", "nb_fan": 900 }, { "id": 2, "name": "JUNO", "nb_fan": 5 }, { "id": 3, "name": "Juno Reactor", "nb_fan": 999 }] }),
                ("artist/1/albums", _) => json!({ "data": [album("Not Ours", "album", &lately, 1)] }),
                ("artist/2/albums", _) => json!({ "data": [
                    album("First Light", "album", "2001-01-01", 1), album("Night Drive", "album", &lately, 1), album("Night Drive (Deluxe)", "album", &lately, 7),
                    album("Night Drive (Live)", "album", &lately, 1), album("Already Here (Deluxe Edition)", "album", &lately, 1), album("Just a Song", "single", &lately, 1),
                    album("Old", "ep", "2001-01-01", 1), album("Small One", "ep", &soon, 1), album("No Date", "album", "0000-00-00", 1)] }),
                // Two of this name, and neither has an album that's here: not known which.
                ("search/artist", "Lone") => json!({ "data": [{ "id": 4, "name": "Lone" }, { "id": 5, "name": "Lone" }] }),
                ("artist/4/albums" | "artist/5/albums", _) => json!({ "data": [album("Guess", "album", &lately, 1)] }),
                _ => bail!("not asked for: {path}"),
            })
        };
        let names: Vec<String> = ["Juno", "Lone", "Various Artists"].map(String::from).to_vec();

        // Off, as it comes: nothing is asked.
        assert!(core.new_music_by(&names, true, &ask).unwrap().albums.is_empty() && asked.borrow().is_empty());

        core.update_settings(|s| s.new_music = true).unwrap();
        let first = core.new_music_by(&names, false, &ask).unwrap();
        assert!(first.due && first.albums.is_empty() && asked.borrow().is_empty());
        let got = core.new_music_by(&names, true, &ask).unwrap();
        assert_eq!(got.albums.iter().map(|a| a.title.as_str()).collect::<Vec<_>>(), ["Small One", "Night Drive (Deluxe)", "Night Drive (Live)"]);
        assert!(!got.due && got.error.is_empty());
        assert!(!asked.borrow().iter().any(|a| a.contains("Various")));

        // Kept: the same again without asking. An artist who's no favourite any more isn't shown.
        let n = asked.borrow().len();
        assert_eq!(core.new_music_by(&names, true, &ask).unwrap().albums.len(), 3);
        assert!(core.new_music_by(&names[1..], false, &ask).unwrap().albums.is_empty());
        assert_eq!(asked.borrow().len(), n);

        // Deezer not reached: what was known stays, and it's tried again next time.
        down.set(true);
        let more = [names.clone(), vec!["New One".into()]].concat();
        let got = core.new_music_by(&more, true, &ask).unwrap();
        assert!(got.albums.len() == 3 && got.due && got.error.contains("Deezer"));

        // Turned off: what was kept goes.
        core.update_settings(|s| s.new_music = false).unwrap();
        assert!(core.new_music_by(&names, true, &ask).unwrap().albums.is_empty());
        assert!(!core.data_dir.join("newmusic.json").exists());
    }
}
