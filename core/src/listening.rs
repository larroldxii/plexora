//! What's been listened to and what's playing now, from the Plex server:
//!
//! - Plex's play history (Your stats and the year's recap): every song played under the owner's
//!   account, by Plexora, Plexamp or Plex's other apps.
//! - The songs friends are playing from this server right now (Friends listening now on Home):
//!   the server's own list of who's streaming, which only its owner can read.
//! - Songs that sound like a few others (Mixes for you), from Plex's sonic analysis.

use crate::plex::{photo_url, s, PlexTrack};
use crate::Core;
use anyhow::{bail, Result};
use reqwest::Method;
use serde::Serialize;
use serde_json::Value;
use std::collections::HashSet;

/// The owner's account on their own server (Plex numbers it 1).
const OWNER: &str = "1";
/// The most history read at once.
const HISTORY_MAX: usize = 40_000;

/// One play, from Plex's history.
#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct Play {
    pub key: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    /// The album's and the artist's Plex keys.
    pub album_key: String,
    pub artist_key: String,
    /// When it was played (seconds since 1970).
    pub at: i64,
    /// The album's cover.
    pub art_url: String,
}

/// A song a friend is playing from this server now.
#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct Listening {
    /// Their account's id on this server, their name and their picture.
    pub user_id: String,
    pub user: String,
    pub user_thumb: String,
    pub key: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub album_key: String,
    pub art_url: String,
    /// How far into the song they were when Plex was asked, and its length (seconds).
    pub offset: f64,
    pub duration: f64,
    /// "playing", "paused" or "buffering".
    pub state: String,
    /// The app they're playing it in ("Plexamp", "Plexora"...).
    pub player: String,
}

fn is_key(k: &str) -> bool {
    !k.is_empty() && k.bytes().all(|b| b.is_ascii_digit())
}

/// The key at the end of a Plex address ("/library/metadata/123" is 123).
fn key_of(v: &Value) -> String {
    s(v).rsplit('/').next().unwrap_or("").to_string()
}

/// A song's album key: Plex gives it as parentRatingKey, or only as parentKey.
fn album_key(t: &Value) -> String {
    let k = s(&t["parentRatingKey"]);
    if k.is_empty() { key_of(&t["parentKey"]) } else { k }
}

/// The plays in a page of Plex's history (songs only).
pub(crate) fn parse_plays(items: &[Value], art: &dyn Fn(&str) -> String) -> Vec<Play> {
    items
        .iter()
        .filter(|t| s(&t["type"]) == "track")
        .map(|t| {
            let key = s(&t["ratingKey"]);
            let thumb = [&t["parentThumb"], &t["thumb"], &t["grandparentThumb"]].iter().map(|v| s(v)).find(|x| !x.is_empty()).unwrap_or_default();
            let artist_key = s(&t["grandparentRatingKey"]);
            Play {
                key: if key.is_empty() { key_of(&t["key"]) } else { key },
                title: s(&t["title"]),
                artist: s(&t["grandparentTitle"]),
                album: s(&t["parentTitle"]),
                album_key: album_key(t),
                artist_key: if artist_key.is_empty() { key_of(&t["grandparentKey"]) } else { artist_key },
                at: t["viewedAt"].as_i64().unwrap_or(0),
                art_url: art(&thumb),
            }
        })
        .collect()
}

/// The songs friends are streaming in the server's list of sessions: not the owner's own (on any
/// of their devices), nor anything but music.
pub(crate) fn parse_sessions(v: &Value, art: &dyn Fn(&str) -> String) -> Vec<Listening> {
    v["MediaContainer"]["Metadata"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|t| s(&t["type"]) == "track")
        .filter(|t| {
            let id = s(&t["User"]["id"]);
            !id.is_empty() && id != OWNER
        })
        .map(|t| {
            let thumb = [&t["parentThumb"], &t["thumb"]].iter().map(|v| s(v)).find(|x| !x.is_empty()).unwrap_or_default();
            let player = &t["Player"];
            Listening {
                user_id: s(&t["User"]["id"]),
                user: s(&t["User"]["title"]),
                user_thumb: s(&t["User"]["thumb"]),
                key: s(&t["ratingKey"]),
                title: s(&t["title"]),
                artist: s(&t["grandparentTitle"]),
                album: s(&t["parentTitle"]),
                album_key: album_key(t),
                art_url: art(&thumb),
                offset: t["viewOffset"].as_f64().unwrap_or(0.0) / 1000.0,
                duration: t["duration"].as_f64().unwrap_or(0.0) / 1000.0,
                state: s(&player["state"]),
                player: [&player["title"], &player["product"]].iter().map(|v| s(v)).find(|x| !x.is_empty()).unwrap_or_default(),
            }
        })
        .collect()
}

impl Core {
    /// The songs played since `since` (seconds since 1970; 0 for all of them), newest first.
    pub fn plex_history(&self, since: i64) -> Result<Vec<Play>> {
        let sec = self.section_key()?;
        let ctx = self.stream_ctx();
        let art = |p: &str| photo_url(&ctx, p, 300, false);
        let size = 1000usize;
        let mut out = Vec::new();
        let mut start = 0usize;
        loop {
            let q: Vec<(&str, String)> = vec![
                ("sort", "viewedAt:desc".into()),
                ("accountID", OWNER.into()),
                ("librarySectionID", sec.clone()),
                ("X-Plex-Container-Start", start.to_string()),
                ("X-Plex-Container-Size", size.to_string()),
            ];
            let v = self.plex_get("/status/sessions/history/all", &q)?;
            let items = v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default();
            let n = items.len();
            let mut done = n < size;
            for p in parse_plays(&items, &art) {
                if since > 0 && p.at > 0 && p.at < since {
                    done = true;
                    break;
                }
                out.push(p);
            }
            start += n;
            if done || n == 0 || out.len() >= HISTORY_MAX {
                break;
            }
        }
        Ok(out)
    }

    /// What friends are playing from this server now.
    pub fn plex_sessions(&self) -> Result<Vec<Listening>> {
        let v = self.plex_get("/status/sessions", &[])?;
        let ctx = self.stream_ctx();
        Ok(parse_sessions(&v, &|p| photo_url(&ctx, p, 300, false)))
    }

    /// Songs that sound like any of `keys` (up to `per` for each), each once, none of `keys`
    /// themselves, nearest first for each. Empty when the server hasn't analysed them.
    pub fn plex_similar(&self, keys: &[String], per: u32) -> Result<Vec<PlexTrack>> {
        let ctx = self.stream_ctx();
        let lib = self.library_path_set();
        let mut seen: HashSet<String> = keys.iter().cloned().collect();
        let mut out = Vec::new();
        for k in keys.iter().filter(|k| is_key(k)) {
            let q: Vec<(&str, String)> = vec![("limit", per.clamp(1, 60).to_string()), ("maxDistance", "0.4".into())];
            let Ok(v) = self.plex_get(&format!("/library/metadata/{k}/nearest"), &q) else { continue };
            for t in v["MediaContainer"]["Metadata"].as_array().into_iter().flatten() {
                let tr = self.to_track(t, &ctx, &lib);
                if is_key(&tr.key) && seen.insert(tr.key.clone()) {
                    out.push(tr);
                }
            }
        }
        Ok(out)
    }

    /// A new playlist of these songs, in this order. Returns its key.
    pub fn plex_playlist_from(&self, title: &str, keys: &[String]) -> Result<String> {
        let title = title.trim();
        if title.is_empty() {
            bail!("Give the playlist a name.");
        }
        let keys: Vec<&str> = keys.iter().map(|k| k.as_str()).filter(|k| is_key(k)).collect();
        if keys.is_empty() {
            bail!("There are no songs to put in it.");
        }
        let mid = s(&self.plex_get("/", &[])?["MediaContainer"]["machineIdentifier"]);
        let uri = |ks: &[&str]| format!("server://{mid}/com.plexapp.plugins.library/library/metadata/{}", ks.join(","));
        // A part at a time: a long list doesn't fit in one address.
        let mut chunks = keys.chunks(150);
        let v = self.plex_call(
            Method::POST,
            "/playlists",
            &[("type", "audio".into()), ("title", title.to_string()), ("smart", "0".into()), ("uri", uri(chunks.next().unwrap_or(&[])))],
        )?;
        let pid = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        for c in chunks.filter(|_| !pid.is_empty()) {
            self.plex_call(Method::PUT, &format!("/playlists/{pid}/items"), &[("uri", uri(c))])?;
        }
        Ok(pid)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn reads_plays_from_the_history() {
        let items = vec![
            json!({"type": "track", "ratingKey": "51", "title": "Town", "grandparentTitle": "CASTLEBEAT", "parentTitle": "CASTLEBEAT",
                   "parentKey": "/library/metadata/50", "grandparentKey": "/library/metadata/49", "parentThumb": "/library/metadata/50/thumb/1", "viewedAt": 1764000000}),
            json!({"type": "episode", "ratingKey": "9", "title": "Not music", "viewedAt": 1764000001}),
        ];
        let plays = parse_plays(&items, &|p| format!("art:{p}"));
        assert_eq!(plays.len(), 1);
        let p = &plays[0];
        assert_eq!((p.key.as_str(), p.album_key.as_str(), p.artist_key.as_str()), ("51", "50", "49"));
        assert_eq!(p.at, 1764000000);
        assert_eq!(p.art_url, "art:/library/metadata/50/thumb/1");
    }

    #[test]
    fn lists_only_friends_playing_music() {
        let v = json!({"MediaContainer": {"Metadata": [
            {"type": "track", "ratingKey": "7", "title": "Video Tape", "grandparentTitle": "CASTLEBEAT", "parentRatingKey": "6",
             "viewOffset": 61000, "duration": 198000, "User": {"id": "501", "title": "Alex", "thumb": "https://plex.tv/u/a"},
             "Player": {"state": "playing", "title": "Alex's phone", "product": "Plexamp"}},
            {"type": "track", "ratingKey": "8", "title": "Mine", "User": {"id": "1", "title": "Owner"}, "Player": {"state": "playing"}},
            {"type": "movie", "ratingKey": "9", "title": "A film", "User": {"id": "502", "title": "Jo"}}
        ]}});
        let l = parse_sessions(&v, &|p| p.to_string());
        assert_eq!(l.len(), 1);
        assert_eq!((l[0].user.as_str(), l[0].key.as_str(), l[0].album_key.as_str()), ("Alex", "7", "6"));
        assert_eq!((l[0].offset, l[0].duration), (61.0, 198.0));
        assert_eq!(l[0].player, "Alex's phone");
    }
}
