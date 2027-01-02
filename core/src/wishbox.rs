//! The Wishlist, the same on all your devices: kept in your Plex account, as text in the description
//! of a playlist named "Plexora Wishlist" (a playlist needs a song, so it holds one). Plexora leaves
//! it out of its own lists; other Plex apps show it. Each device puts its list and the kept one
//! together (wishSync in ui/js/04-now-playing.js) and writes the result back.
//!
//! The setup (pins, favourites, colours, mixes and lyrics timing) is kept the same way, in a playlist
//! of its own: setupSync in ui/js/13-settings.js. And so is the queue that played last, to carry on with
//! on another device: carrySend there.

use crate::library::norm_id;
use crate::plex::s;
use crate::{util, Core};
use anyhow::{bail, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use reqwest::Method;
use serde_json::Value;
use std::io::{Read, Write};

/// Something kept in a playlist's description.
pub struct Kept {
    title: &'static str,
    mark: &'static str,
    intro: &'static str,
    /// What it's called when something goes wrong.
    name: &'static str,
}

pub const WISHLIST: Kept = Kept {
    title: "Plexora Wishlist",
    mark: "plexora-wish:1:",
    intro: "Keeps your Wishlist the same in Plexora on all your devices. Deleting this playlist stops that.",
    name: "Wishlist",
};
pub const SETUP: Kept = Kept {
    title: "Plexora Setup",
    mark: "plexora-setup:1:",
    intro: "Keeps your pins, favourites, colours, mixes and lyrics timing the same in Plexora on all your devices. Deleting this playlist stops that.",
    name: "setup",
};
pub const QUEUE: Kept = Kept {
    title: "Plexora Queue",
    mark: "plexora-queue:1:",
    intro: "Keeps what you played last in Plexora, to carry on with it on another device. You can turn that off in Plexora's settings.",
    name: "queue",
};
/// The most a kept list may unpack to.
const MAX: u64 = 4 * 1024 * 1024;

/// Whether a playlist (its title and description) is one that Plexora keeps something in.
pub(crate) fn is_box(title: &str, summary: &str) -> bool {
    [WISHLIST, SETUP, QUEUE].iter().any(|k| k.holds(title, summary))
}

impl Kept {
    fn holds(&self, title: &str, summary: &str) -> bool {
        title == self.title && summary.contains(self.mark)
    }

    fn pack(&self, state: &str) -> Result<String> {
        let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
        z.write_all(state.as_bytes())?;
        Ok(format!("{} {}{}", self.intro, self.mark, URL_SAFE_NO_PAD.encode(z.finish()?)))
    }

    fn unpack(&self, summary: &str) -> Result<String> {
        let Some((_, b)) = summary.split_once(self.mark) else { bail!("The kept {} can't be read.", self.name) };
        let b = URL_SAFE_NO_PAD.decode(b.trim())?;
        let mut out = String::new();
        flate2::read::ZlibDecoder::new(&b[..]).take(MAX).read_to_string(&mut out)?;
        Ok(out)
    }
}

impl Core {
    /// The playlist's (key, description); the oldest, should there be two.
    fn kept_box(&self, what: &Kept) -> Result<Option<(String, String)>> {
        let v = self.plex_get("/playlists", &[("playlistType", "audio".into())])?;
        // An answer that isn't a list of playlists doesn't mean it's gone.
        if !v["MediaContainer"].is_object() {
            bail!("Plex didn't send its playlists.");
        }
        Ok(v["MediaContainer"]["Metadata"]
            .as_array()
            .into_iter()
            .flatten()
            .map(|p| (s(&p["ratingKey"]), s(&p["title"]), s(&p["summary"])))
            .filter(|(k, t, d)| !k.is_empty() && what.holds(t, d))
            .min_by_key(|(k, _, _)| k.parse::<u64>().unwrap_or(u64::MAX))
            .map(|(k, _, d)| (k, d)))
    }

    /// What's kept in Plex; None when there's none.
    pub fn kept_read(&self, what: &Kept) -> Result<Option<String>> {
        self.kept_box(what)?.map(|(_, d)| what.unpack(&d)).transpose()
    }

    /// Keeps this in Plex. False when there's no playlist for it (another device
    /// ended it) and `create` doesn't ask for one.
    pub fn kept_write(&self, what: &Kept, state: &str, create: bool) -> Result<bool> {
        let text = what.pack(state)?;
        if let Some((key, _)) = self.kept_box(what)? {
            self.kept_put(what, &key, &text)?;
            return Ok(true);
        }
        if !create {
            return Ok(false);
        }
        let sec = self.section_key()?;
        let v = self.plex_get(&format!("/library/sections/{sec}/all"), &[("type", "10".into()), ("X-Plex-Container-Start", "0".into()), ("X-Plex-Container-Size", "1".into())])?;
        let song = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        if song.is_empty() {
            bail!("Your Plex library has no songs yet.");
        }
        let key = self.plex_playlist_new(what.title, &song)?;
        if let Err(e) = self.kept_put(what, &key, &text) {
            let _ = self.plex_playlist_delete(&key);
            return Err(e);
        }
        Ok(true)
    }

    /// Writes the description and checks that Plex kept all of it.
    fn kept_put(&self, what: &Kept, key: &str, text: &str) -> Result<()> {
        let path = format!("/playlists/{key}");
        self.plex_call(Method::PUT, &path, &[("summary", text.to_string())])?;
        let v: Value = self.plex_get(&path, &[])?;
        if s(&v["MediaContainer"]["Metadata"][0]["summary"]).trim() != text {
            bail!("Plex didn't keep the whole {}.", what.name);
        }
        Ok(())
    }

    /// Ends it for every device: the playlist is deleted.
    pub fn kept_end(&self, what: &Kept) -> Result<()> {
        if let Some((key, _)) = self.kept_box(what)? {
            self.plex_playlist_delete(&key)?;
        }
        Ok(())
    }

    /// Plex's album for each album of the library folder (its id here -> "plex:<ratingKey>"), as
    /// other devices know them. Empty for a library that's browsed in Plex.
    pub fn setup_album_ids(&self) -> Result<std::collections::HashMap<String, String>> {
        let folders: Vec<(String, String)> = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            lib.albums().into_iter().map(|a| (util::path_key(&lib.dir_path(norm_id(&a.id)).to_string_lossy()), a.id)).collect()
        };
        if folders.is_empty() {
            return Ok(Default::default());
        }
        let plex = self.plex_albums_by_folder()?;
        Ok(folders.into_iter().filter_map(|(dir, id)| Some((id, format!("{}{}", crate::plexlib::PREFIX, plex.get(&dir)?)))).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::{plex, Asked};
    use serde_json::json;
    use std::sync::{Arc, Mutex};

    #[test]
    fn keeps_the_wishlist_in_a_playlist() {
        // A pretend Plex holding one playlist of the user's own, and the Wishlist's once made.
        let kept: Arc<Mutex<Option<String>>> = Arc::default();
        let k = kept.clone();
        let (bx, asked) = plex("wishbox", move |a: &Asked| {
            let mut k = k.lock().unwrap();
            let mut list = vec![json!({ "ratingKey": "5", "title": WISHLIST.title, "summary": "My own list" })];
            match (a.method.as_str(), a.path.as_str()) {
                ("GET", "/playlists") => {
                    if let Some(d) = &*k {
                        list.push(json!({ "ratingKey": "9", "title": WISHLIST.title, "summary": d }));
                    }
                    Some(json!({ "MediaContainer": { "Metadata": list } }).to_string())
                }
                ("GET", "/library/sections/1/all") => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"100"}]}}"#.into()),
                ("GET", "/identity") | ("GET", "/") => Some(r#"{"MediaContainer":{"machineIdentifier":"abc"}}"#.into()),
                ("POST", "/playlists") => Some(r#"{"MediaContainer":{"Metadata":[{"ratingKey":"9"}]}}"#.into()),
                ("PUT", "/playlists/9") => {
                    // (keeps no more than this much)
                    *k = a.get("summary").map(|t| t.chars().take(3000).collect());
                    Some("{}".into())
                }
                ("GET", "/playlists/9") => Some(json!({ "MediaContainer": { "Metadata": [{ "summary": k.clone().unwrap_or_default() }] } }).to_string()),
                ("DELETE", "/playlists/9") => {
                    *k = None;
                    Some("{}".into())
                }
                _ => None,
            }
        });
        let c = bx.core();
        assert_eq!(c.kept_read(&WISHLIST).unwrap(), None, "a playlist of the user's with that name isn't it");
        assert!(!c.kept_write(&WISHLIST, "x", false).unwrap(), "not made unasked");
        let list = r#"{"w":[["song","Señorita & más","Björk"]]}"#;
        assert!(c.kept_write(&WISHLIST, list, true).unwrap());
        assert_eq!(c.kept_read(&WISHLIST).unwrap().as_deref(), Some(list));
        assert_eq!(c.kept_read(&SETUP).unwrap(), None, "the setup's is another one");
        assert!(is_box("Plexora Setup", &SETUP.pack("{}").unwrap()) && !is_box("Plexora Setup", "Mine"));
        assert!(is_box("Plexora Queue", &QUEUE.pack("{}").unwrap()) && !is_box("Plexora Queue", "Mine"));
        assert!(c.kept_write(&WISHLIST, "second", false).unwrap());
        assert_eq!(c.kept_read(&WISHLIST).unwrap().as_deref(), Some("second"));
        assert_eq!(c.plex_playlists().unwrap().iter().map(|p| p.key.clone()).collect::<Vec<_>>(), ["5"], "left out of the playlists");
        // More than Plex keeps: said, not lost quietly.
        let noise: String = (0..4000u32).map(|i| format!("{:x}", i.wrapping_mul(2654435761))).collect();
        assert!(c.kept_write(&WISHLIST, &noise, false).is_err());
        c.kept_end(&WISHLIST).unwrap();
        assert_eq!(c.kept_read(&WISHLIST).unwrap(), None);
        assert!(asked.lock().unwrap().iter().all(|a| !(a.method == "DELETE" && a.path != "/playlists/9")));
    }

    #[test]
    fn folder_albums_are_known_by_plexs_numbers() {
        let song = |album: &str, file: &str| json!({ "ratingKey": "1", "parentRatingKey": album, "Media": [{ "Part": [{ "file": file }] }] });
        let songs = json!({ "MediaContainer": { "totalSize": 2, "Metadata": [song("201", "/music/a/One/01.flac"), song("202", "/music/B/Gone/01.flac")] } }).to_string();
        let (bx, _) = plex("setup-ids", move |a: &Asked| (a.path == "/library/sections/1/all").then(|| songs.clone()));
        let c = bx.core();
        assert!(c.setup_album_ids().unwrap().is_empty(), "browsed in Plex");
        c.update_settings(|s| {
            s.library_path = "/nas/music".into();
            s.plex.server_prefix = "/music".into();
            s.plex.local_prefix = "/nas/music".into();
        })
        .unwrap();
        {
            let mut lib = c.library.write().unwrap();
            lib.root = "/nas/music".into();
            for rel in ["A/One", "C/Not in Plex"] {
                lib.tracks.push(crate::library::Track { rel_dir: rel.into(), path: format!("/nas/music/{rel}/01.flac"), ..Default::default() });
            }
        }
        assert_eq!(c.setup_album_ids().unwrap().into_iter().collect::<Vec<_>>(), [("A/One".to_string(), "plex:201".to_string())]);
    }
}
