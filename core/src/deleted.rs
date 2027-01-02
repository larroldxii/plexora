//! Playlists deleted in Plexora, which can be brought back for a while. Plex forgets a playlist at
//! once, so what it takes to make it again is read first and kept on this device: its name,
//! description and cover, and its songs in order, or a smart one's rules exactly as Plex has them
//! (also those Plexora has no words for). Brought back, it's a new playlist to Plex, with another
//! key. (DeletedPlaylists.kt in android/core does the same.)

use crate::plex::s;
use crate::{util, Core};
use anyhow::{bail, Context, Result};
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashSet;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::Duration;

/// How long they're kept.
pub const DAYS: u64 = 30;

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
struct Entry {
    id: String,
    /// The playlist's key before.
    key: String,
    /// The server it was on (its machine identifier).
    server: String,
    title: String,
    summary: String,
    count: u64,
    /// When it was deleted (s).
    at: u64,
    /// A smart one's rules: the address of its songs, as Plex keeps it. Else empty.
    rules: String,
    songs: Vec<String>,
    /// Whether it had a cover of its own (kept beside the list, `<id>.img`).
    cover: bool,
    /// What the page wants back with it (its pin and ♥).
    page: Value,
}

/// A deleted playlist, as the page lists it.
#[derive(Serialize, Debug, PartialEq)]
pub struct DeletedPlaylist {
    pub id: String,
    pub key: String,
    pub title: String,
    pub count: u64,
    pub smart: bool,
    pub at: u64,
    pub days_left: u64,
}

/// What came of bringing one back.
#[derive(Serialize, Debug)]
pub struct Restored {
    pub key: String,
    pub old_key: String,
    pub title: String,
    /// Songs that aren't in the library any more.
    pub missing: usize,
    /// False when Plex didn't take its cover again.
    pub cover: bool,
    pub page: Value,
}

/// The list is read and written by one at a time, and one playlist is brought back at a time (so
/// that two clicks don't make two).
static LIST: Mutex<()> = Mutex::new(());
static RESTORING: Mutex<()> = Mutex::new(());

/// The address of a smart playlist's songs, from what Plex gives ("content").
fn rules_of(content: &str) -> String {
    let whole = if content.contains("/library/") { content.to_string() } else { crate::smart::decode(content) };
    whole.find("/library/").map_or(String::new(), |at| whole[at..].to_string())
}

impl Core {
    fn deleted_dir(&self) -> PathBuf {
        self.data_dir.join("deleted-playlists")
    }

    /// The ones kept, newest first, after `change`. Those that are too old go, with their covers.
    fn deleted_change(&self, change: impl FnOnce(&mut Vec<Entry>)) -> Result<Vec<Entry>> {
        let _one = util::lock(&LIST);
        let dir = self.deleted_dir();
        let file = dir.join("list.json");
        let mut all: Vec<Entry> = match std::fs::read(&file) {
            Ok(b) => serde_json::from_slice(&b).unwrap_or_default(),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Vec::new(),
            Err(e) => return Err(e).context("The deleted playlists can't be read."),
        };
        let was: Vec<String> = all.iter().map(|e| e.id.clone()).collect();
        change(&mut all);
        let now = util::now_secs();
        all.retain(|e| e.at + DAYS * 86400 > now);
        let ids: Vec<String> = all.iter().map(|e| e.id.clone()).collect();
        if ids != was {
            std::fs::create_dir_all(&dir)?;
            util::write_atomic(&file, &serde_json::to_vec(&all)?)?;
            for id in was.iter().filter(|id| !ids.contains(id)) {
                let _ = std::fs::remove_file(self.deleted_cover(id));
            }
        }
        Ok(all)
    }

    fn deleted_cover(&self, id: &str) -> PathBuf {
        self.deleted_dir().join(format!("{id}.img"))
    }

    /// Deletes a playlist from Plex, once what brings it back is kept here.
    pub fn plex_playlist_bin(&self, key: &str, page: Value) -> Result<()> {
        if key.is_empty() || !key.bytes().all(|b| b.is_ascii_digit()) {
            bail!("That isn't a Plex playlist.");
        }
        let path = format!("/playlists/{key}");
        let v = self.plex_get(&path, &[])?;
        let p = &v["MediaContainer"]["Metadata"][0];
        if s(&p["title"]).is_empty() {
            bail!("Plex didn't send the playlist, so it wasn't deleted. Try again.");
        }
        let rules = if p["smart"].as_bool().unwrap_or(false) { rules_of(&s(&p["content"])) } else { String::new() };
        // (a smart one whose rules Plex doesn't tell comes back with the songs it has now)
        let songs: Vec<String> = if rules.is_empty() {
            self.plex_paged(&format!("{path}/items"), &[])?.iter().map(|t| s(&t["ratingKey"])).filter(|k| !k.is_empty()).collect()
        } else {
            Vec::new()
        };
        let at = util::now_secs();
        let mut e = Entry {
            id: format!("{at}-{key}"),
            key: key.into(),
            server: self.plex_machine_id()?,
            title: s(&p["title"]),
            summary: s(&p["summary"]),
            count: p["leafCount"].as_u64().unwrap_or(songs.len() as u64),
            at,
            rules,
            songs,
            cover: false,
            page,
        };
        // Only one it was given: Plex makes the other kind itself.
        let thumb = s(&p["thumb"]);
        if !thumb.is_empty() {
            // (one that Plex can't show any more doesn't keep the playlist from being deleted)
            if let Ok(b) = self.plex_bytes(&thumb, Duration::from_secs(20)) {
                std::fs::create_dir_all(self.deleted_dir())?;
                util::write_atomic(&self.deleted_cover(&e.id), &b).context("The playlist's cover couldn't be kept, so it wasn't deleted.")?;
                e.cover = true;
            }
        }
        let id = e.id.clone();
        self.deleted_change(|l| l.insert(0, e)).context("The playlist couldn't be kept to bring back, so it wasn't deleted.")?;
        if let Err(e) = self.plex_playlist_delete(key) {
            // Still there: nothing to bring back. (When Plex doesn't say, it's better kept.)
            if self.plex_get(&path, &[]).is_ok() {
                let _ = self.deleted_change(|l| l.retain(|x| x.id != id));
            }
            return Err(e);
        }
        Ok(())
    }

    /// The playlists that can be brought back to this server, the last deleted first.
    pub fn plex_deleted_playlists(&self) -> Result<Vec<DeletedPlaylist>> {
        let server = self.settings().plex.server_id;
        let now = util::now_secs();
        Ok(self
            .deleted_change(|_| {})?
            .into_iter()
            .filter(|e| server.is_empty() || e.server == server)
            .map(|e| DeletedPlaylist {
                days_left: (e.at + DAYS * 86400).saturating_sub(now).div_ceil(86400),
                smart: !e.rules.is_empty(),
                id: e.id,
                key: e.key,
                title: e.title,
                count: e.count,
                at: e.at,
            })
            .collect())
    }

    /// Makes a deleted playlist again. It stays in the list when that fails.
    pub fn plex_playlist_bring_back(&self, id: &str) -> Result<Restored> {
        let _one = util::lock(&RESTORING);
        let e = self.deleted_change(|_| {})?.into_iter().find(|e| e.id == id).context("That playlist is back already, or was deleted too long ago.")?;
        let server = self.plex_machine_id()?;
        if server != e.server {
            bail!("That playlist was on another Plex server. Switch to that one to bring it back.");
        }
        let mut missing = 0;
        let (smart, uri, rest) = if e.rules.is_empty() {
            let there = self.songs_there(&e.songs)?;
            let songs: Vec<String> = e.songs.iter().filter(|k| there.contains(*k)).cloned().collect();
            missing = e.songs.len() - songs.len();
            let Some(first) = songs.first() else {
                bail!("{}", if missing > 0 { "None of its songs are in your library any more." } else { "It had no songs, and Plex can't make an empty playlist." });
            };
            (false, format!("server://{server}/com.plexapp.plugins.library/library/metadata/{first}"), songs[1..].to_vec())
        } else {
            (true, format!("server://{server}/com.plexapp.plugins.library{}", e.rules), Vec::new())
        };
        let v = self.plex_call(Method::POST, "/playlists", &[("type", "audio".into()), ("title", e.title.clone()), ("smart", u8::from(smart).to_string()), ("uri", uri)])?;
        let key = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        if key.is_empty() {
            bail!("Plex didn't make the playlist.");
        }
        let filled = self.playlist_append(&key, &rest).and_then(|()| if e.summary.is_empty() { Ok(()) } else { self.plex_playlist_summary(&key, &e.summary) });
        if let Err(x) = filled {
            // Not half a playlist: it can be brought back another time.
            let _ = self.plex_playlist_delete(&key);
            return Err(x);
        }
        let cover = !e.cover || std::fs::read(self.deleted_cover(&e.id)).map_err(Into::into).and_then(|b| self.plex_upload_poster(&key, &b)).is_ok();
        // (it's back, whether or not that can be written down)
        let _ = self.deleted_change(|l| l.retain(|x| x.id != e.id));
        Ok(Restored { key, old_key: e.key, title: e.title, missing, cover, page: e.page })
    }

    /// Which of these songs the library still has.
    fn songs_there(&self, keys: &[String]) -> Result<HashSet<String>> {
        let mut there = HashSet::new();
        for part in keys.chunks(150) {
            let v = match self.plex_get(&format!("/library/metadata/{}", part.join(",")), &[]) {
                Ok(v) => v,
                // (none of them)
                Err(e) if e.to_string().starts_with("Plex returned 404") => continue,
                Err(e) => return Err(e),
            };
            let list = v["MediaContainer"]["Metadata"].as_array().context("Plex didn't say which songs it has. Try again.")?;
            there.extend(list.iter().map(|t| s(&t["ratingKey"])));
        }
        Ok(there)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::{plex, Sandbox};
    use serde_json::json;
    use std::sync::{atomic::{AtomicBool, Ordering}, Arc};

    const RULES: &str = "/library/sections/1/all?type=10&sort=titleSort%3Adesc&push=1&track.userRating>>=6&or=1&artist.title=A%26B&pop=1&limit=4";

    /// A server with the playlists 7 (songs 1 to 3 and 1 again) and 8 (smart), whose song 2 is gone by
    /// the time they come back. `full`: songs can't be added.
    fn server(name: &str, full: Arc<AtomicBool>) -> (Sandbox, Arc<Mutex<Vec<crate::testkit::Asked>>>) {
        let content = format!("library://x/directory/{}", RULES.bytes().map(|b| if b.is_ascii_alphanumeric() { (b as char).to_string() } else { format!("%{b:02X}") }).collect::<String>());
        let list = |v: Value| Some(json!({"MediaContainer": {"machineIdentifier": "m", "Metadata": v}}).to_string());
        plex(name, move |a| match (a.method.as_str(), a.path.as_str()) {
            ("GET", "/identity") => list(json!([])),
            ("GET", "/playlists/7") => list(json!([{"ratingKey": "7", "title": "Road", "summary": "For the car", "leafCount": 4, "thumb": "/cover/7"}])),
            ("GET", "/playlists/8") => list(json!([{"ratingKey": "8", "title": "Loved", "smart": true, "leafCount": 30, "content": content}])),
            ("GET", "/playlists/7/items") => list(json!(["1", "2", "3", "1"].map(|k| json!({"ratingKey": k})))),
            ("GET", "/cover/7") => Some("a cover".into()),
            ("GET", "/library/metadata/1,2,3,1") => list(json!([{"ratingKey": "1"}, {"ratingKey": "3"}])),
            ("POST", "/playlists") => list(json!([{"ratingKey": "70"}])),
            ("PUT", "/playlists/70/items") if full.load(Ordering::Relaxed) => None,
            ("PUT" | "POST" | "DELETE", _) => Some(String::new()),
            _ => None,
        })
    }

    #[test]
    fn a_deleted_playlist_comes_back() {
        let full = Arc::new(AtomicBool::new(true));
        let (bx, asked) = server("bin-songs", full.clone());
        let core = bx.core();
        assert!(core.plex_playlist_bin("", Value::Null).is_err());
        core.plex_playlist_bin("7", json!({"fav": 2})).unwrap();
        assert!(asked.lock().unwrap().iter().any(|a| a.method == "DELETE" && a.path == "/playlists/7"));
        let l = core.plex_deleted_playlists().unwrap();
        assert_eq!((l[0].title.as_str(), l[0].count, l[0].smart, l[0].days_left), ("Road", 4, false, DAYS));

        // Plex stops halfway: nothing half is left, and it can be tried again.
        assert!(core.plex_playlist_bring_back(&l[0].id).is_err());
        assert_eq!(asked.lock().unwrap().last().map(|a| (a.method.clone(), a.path.clone())), Some(("DELETE".into(), "/playlists/70".into())));
        full.store(false, Ordering::Relaxed);
        asked.lock().unwrap().clear();

        let r = core.plex_playlist_bring_back(&l[0].id).unwrap();
        assert_eq!((r.key.as_str(), r.old_key.as_str(), r.missing, r.cover, &r.page), ("70", "7", 1, true, &json!({"fav": 2})));
        let asked = asked.lock().unwrap();
        let songs: Vec<String> = asked.iter().filter_map(|a| a.get("uri")).map(|u| u.rsplit('/').next().unwrap().to_string()).collect();
        assert_eq!(songs, ["1", "3,1"]);
        assert!(asked.iter().any(|a| a.path == "/playlists/70" && a.get("summary").as_deref() == Some("For the car")));
        assert!(asked.iter().any(|a| a.method == "POST" && a.path == "/library/metadata/70/posters"));
        drop(asked);
        // Once only, and its cover isn't kept any longer.
        assert!(core.plex_playlist_bring_back(&l[0].id).is_err());
        assert!(core.plex_deleted_playlists().unwrap().is_empty());
        assert!(!core.deleted_cover(&l[0].id).exists());
    }

    #[test]
    fn a_smart_one_gets_its_rules_back() {
        let (bx, asked) = server("bin-smart", Arc::default());
        let core = bx.core();
        core.plex_playlist_bin("8", Value::Null).unwrap();
        let l = core.plex_deleted_playlists().unwrap();
        assert!(l[0].smart);
        core.plex_playlist_bring_back(&l[0].id).unwrap();
        let asked = asked.lock().unwrap();
        let made = asked.iter().find(|a| a.method == "POST").unwrap();
        assert_eq!(made.get("smart").as_deref(), Some("1"));
        assert_eq!(made.get("uri").unwrap(), format!("server://m/com.plexapp.plugins.library{RULES}"));
    }

    #[test]
    fn they_go_after_a_while_and_stay_with_their_server() {
        let (bx, _) = server("bin-old", Arc::default());
        let core = bx.core();
        core.plex_playlist_bin("7", Value::Null).unwrap();
        core.update_settings(|s| s.plex.server_id = "other".into()).unwrap();
        assert!(core.plex_deleted_playlists().unwrap().is_empty());
        core.update_settings(|s| s.plex.server_id = "m".into()).unwrap();
        let l = core.plex_deleted_playlists().unwrap();
        assert!(core.deleted_cover(&l[0].id).exists());
        core.deleted_change(|l| l[0].at -= DAYS * 86400).unwrap();
        assert!(core.plex_deleted_playlists().unwrap().is_empty());
        assert!(!core.deleted_cover(&l[0].id).exists());
    }
}
