//! The Wishlist, the same on all your devices: kept in your Plex account, as text in the description
//! of a playlist named "Plexora Wishlist" (a playlist needs a song, so it holds one). Plexora leaves
//! it out of its own lists; other Plex apps show it. Each device puts its list and the kept one
//! together (wishSync in ui/js/04-now-playing.js) and writes the result back.

use crate::plex::s;
use crate::Core;
use anyhow::{bail, Result};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use reqwest::Method;
use serde_json::Value;
use std::io::{Read, Write};

pub const TITLE: &str = "Plexora Wishlist";
const MARK: &str = "plexora-wish:1:";
const INTRO: &str = "Keeps your Wishlist the same in Plexora on all your devices. Deleting this playlist stops that.";
/// The most a kept list may unpack to.
const MAX: u64 = 4 * 1024 * 1024;

/// Whether a playlist (its title and description) is the one the Wishlist is kept in.
pub(crate) fn is_box(title: &str, summary: &str) -> bool {
    title == TITLE && summary.contains(MARK)
}

fn pack(state: &str) -> Result<String> {
    let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::best());
    z.write_all(state.as_bytes())?;
    Ok(format!("{INTRO} {MARK}{}", URL_SAFE_NO_PAD.encode(z.finish()?)))
}

fn unpack(summary: &str) -> Result<String> {
    let Some((_, b)) = summary.split_once(MARK) else { bail!("The kept Wishlist can't be read.") };
    let b = URL_SAFE_NO_PAD.decode(b.trim())?;
    let mut out = String::new();
    flate2::read::ZlibDecoder::new(&b[..]).take(MAX).read_to_string(&mut out)?;
    Ok(out)
}

impl Core {
    /// The playlist's (key, description); the oldest, should there be two.
    fn wish_box(&self) -> Result<Option<(String, String)>> {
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
            .filter(|(k, t, d)| !k.is_empty() && is_box(t, d))
            .min_by_key(|(k, _, _)| k.parse::<u64>().unwrap_or(u64::MAX))
            .map(|(k, _, d)| (k, d)))
    }

    /// The Wishlist kept in Plex; None when there's none.
    pub fn wish_box_read(&self) -> Result<Option<String>> {
        self.wish_box()?.map(|(_, d)| unpack(&d)).transpose()
    }

    /// Keeps this as the Wishlist in Plex. False when there's no playlist for it (another device
    /// ended it) and `create` doesn't ask for one.
    pub fn wish_box_write(&self, state: &str, create: bool) -> Result<bool> {
        let text = pack(state)?;
        if let Some((key, _)) = self.wish_box()? {
            self.wish_box_put(&key, &text)?;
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
        let key = self.plex_playlist_new(TITLE, &song)?;
        if let Err(e) = self.wish_box_put(&key, &text) {
            let _ = self.plex_playlist_delete(&key);
            return Err(e);
        }
        Ok(true)
    }

    /// Writes the description and checks that Plex kept all of it.
    fn wish_box_put(&self, key: &str, text: &str) -> Result<()> {
        let path = format!("/playlists/{key}");
        self.plex_call(Method::PUT, &path, &[("summary", text.to_string())])?;
        let v: Value = self.plex_get(&path, &[])?;
        if s(&v["MediaContainer"]["Metadata"][0]["summary"]).trim() != text {
            bail!("Plex didn't keep the whole Wishlist.");
        }
        Ok(())
    }

    /// Ends it for every device: the playlist is deleted.
    pub fn wish_box_end(&self) -> Result<()> {
        if let Some((key, _)) = self.wish_box()? {
            self.plex_playlist_delete(&key)?;
        }
        Ok(())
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
            let mut list = vec![json!({ "ratingKey": "5", "title": TITLE, "summary": "My own list" })];
            match (a.method.as_str(), a.path.as_str()) {
                ("GET", "/playlists") => {
                    if let Some(d) = &*k {
                        list.push(json!({ "ratingKey": "9", "title": TITLE, "summary": d }));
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
        assert_eq!(c.wish_box_read().unwrap(), None, "a playlist of the user's with that name isn't it");
        assert!(!c.wish_box_write("x", false).unwrap(), "not made unasked");
        let list = r#"{"w":[["song","Señorita & más","Björk"]]}"#;
        assert!(c.wish_box_write(list, true).unwrap());
        assert_eq!(c.wish_box_read().unwrap().as_deref(), Some(list));
        assert!(c.wish_box_write("second", false).unwrap());
        assert_eq!(c.wish_box_read().unwrap().as_deref(), Some("second"));
        assert_eq!(c.plex_playlists().unwrap().iter().map(|p| p.key.clone()).collect::<Vec<_>>(), ["5"], "left out of the playlists");
        // More than Plex keeps: said, not lost quietly.
        let noise: String = (0..4000u32).map(|i| format!("{:x}", i.wrapping_mul(2654435761))).collect();
        assert!(c.wish_box_write(&noise, false).is_err());
        c.wish_box_end().unwrap();
        assert_eq!(c.wish_box_read().unwrap(), None);
        assert!(asked.lock().unwrap().iter().all(|a| !(a.method == "DELETE" && a.path != "/playlists/9")));
    }
}
