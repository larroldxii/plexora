//! What's been listened to and what's playing now, from the Plex server:
//!
//! - Plex's play history (Your stats and the year's recap): every song played under the owner's
//!   account, by Plexora, Plexamp or Plex's other apps.
//! - The songs friends are playing from this server right now (Friends listening now on Home):
//!   the server's own list of who's streaming, which only its owner can read.
//! - Songs that sound like a few others (Mixes for you) or like one (Play songs like this), from
//!   Plex's sonic analysis.

use crate::plex::{photo_url, s, PlexTrack};
use crate::Core;
use anyhow::{bail, Context, Result};
use reqwest::Method;
use serde::Serialize;
use serde_json::Value;
use std::collections::{HashMap, HashSet};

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

/// A queue made from one song, which comes first (Play songs like this).
#[derive(Serialize, Clone, Debug)]
pub struct Likes {
    pub songs: Vec<PlexTrack>,
    /// False when Plex hasn't analysed how the song sounds: they share its artist and genre instead.
    pub alike: bool,
}

/// How many songs such a queue has after the first, and how few are too few.
const LIKE_SIZE: usize = 49;
const LIKE_ENOUGH: usize = 24;

/// Songs that may mix well with others, to be listened to.
#[derive(Serialize, Clone, Debug)]
pub struct Near {
    pub keys: Vec<String>,
    /// They sound like them, by Plex's sonic analysis.
    pub alike: bool,
}

/// How many of those there are at most, and around how many of a playlist's songs they're looked for.
const NEAR_SIZE: usize = 200;
const NEAR_SEEDS: usize = 8;

/// Who a song is by; on a compilation, the song's own artist.
fn by(t: &Value) -> String {
    let artist = s(&t["grandparentTitle"]);
    let own = s(&t["originalTitle"]);
    if artist.eq_ignore_ascii_case("Various Artists") && !own.is_empty() { own.to_lowercase() } else { artist.to_lowercase() }
}

/// The songs picked for a queue, from Plex's lists.
struct Picked {
    songs: Vec<Value>,
    keys: HashSet<String>,
    names: HashSet<(String, String)>,
    per: HashMap<String, usize>,
}

impl Picked {
    fn after(seed: &Value) -> Picked {
        Picked {
            songs: Vec::new(),
            keys: HashSet::from([s(&seed["ratingKey"])]),
            names: HashSet::from([(by(seed), s(&seed["title"]).to_lowercase())]),
            per: HashMap::from([(by(seed), 1)]),
        }
    }

    /// Adds songs until there are `up_to`, at most `most` by an artist. Not one rated under 2½
    /// stars, nor another version of a song that's in already.
    fn add(&mut self, from: &[Value], most: usize, up_to: usize) {
        for t in from {
            if self.songs.len() >= up_to {
                return;
            }
            let key = s(&t["ratingKey"]);
            let r = t["userRating"].as_f64().unwrap_or(0.0);
            let artist = by(t);
            let name = (artist.clone(), s(&t["title"]).to_lowercase());
            if !is_key(&key) || self.keys.contains(&key) || (r > 0.0 && r < 5.0) || self.names.contains(&name) || self.per.get(&artist).copied().unwrap_or(0) >= most {
                continue;
            }
            self.keys.insert(key);
            self.names.insert(name);
            *self.per.entry(artist).or_insert(0) += 1;
            self.songs.push(t.clone());
        }
    }

    /// Their keys in the same order, but for an artist's songs that would follow each other, where
    /// there are others to put between.
    fn spread(self, seed: &Value) -> Vec<String> {
        let mut left = self.songs;
        let mut last = by(seed);
        let mut out = Vec::new();
        while !left.is_empty() {
            let t = left.remove(left.iter().position(|t| by(t) != last).unwrap_or(0));
            last = by(&t);
            out.push(s(&t["ratingKey"]));
        }
        out
    }
}

fn shuffle(list: &mut [Value]) {
    list.sort_by_cached_key(|_| getrandom::u64().unwrap_or(0));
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

    /// "Play songs like this": the song, then those that sound most like it, the closest first
    /// (SongsLike.kt in the Android app). `not`: songs it's to do without.
    pub fn plex_songs_like(&self, key: &str, not: &[String]) -> Result<Likes> {
        if !is_key(key) {
            bail!("Plex doesn't have that song.");
        }
        let list = |path: &str, q: &[(&str, String)]| -> Result<Vec<Value>> { Ok(self.plex_get(path, q)?["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default()) };
        let seed = list(&format!("/library/metadata/{key}"), &[])?.into_iter().next().context("Plex doesn't have that song any more.")?;
        let album = s(&seed["parentRatingKey"]);
        let mut q: Vec<(&str, String)> = vec![("limit", (150 + not.len().min(350)).to_string()), ("maxDistance", "0.5".into())];
        if !album.is_empty() {
            q.push(("excludeParentID", album.clone()));
        }
        // (a server without sonic analysis has no such list)
        let near = list(&format!("/library/metadata/{key}/nearest"), &q).unwrap_or_default();
        // The closest first, though not in the same order every time.
        let mut close: Vec<(usize, Value)> = near.into_iter().enumerate().map(|(i, t)| (i + getrandom::u64().unwrap_or(0) as usize % 20, t)).collect();
        close.sort_by_key(|(at, _)| *at);
        let close: Vec<Value> = close.into_iter().map(|(_, t)| t).collect();
        let mut picked = Picked::after(&seed);
        picked.keys.extend(not.iter().cloned());
        picked.add(&close, 3, LIKE_SIZE);
        // A small library: more by each artist rather than a short queue.
        if picked.songs.len() < LIKE_ENOUGH {
            picked.add(&close, 8, LIKE_SIZE);
        }
        let had = picked.songs.len();
        if had < LIKE_ENOUGH {
            let artist = s(&seed["grandparentRatingKey"]);
            let mut theirs = if is_key(&artist) { list(&format!("/library/metadata/{artist}/allLeaves"), &[]).unwrap_or_default() } else { Vec::new() };
            shuffle(&mut theirs);
            picked.add(&theirs, 8, LIKE_SIZE);
            let genre = if is_key(&album) { list(&format!("/library/metadata/{album}"), &[]).unwrap_or_default() } else { Vec::new() };
            let genre = genre.first().map(|a| s(&a["Genre"][0]["id"])).unwrap_or_default();
            if is_key(&genre) {
                let q = [("album.genre", genre), ("type", "10".into()), ("sort", "random".into()), ("X-Plex-Container-Start", "0".into()), ("X-Plex-Container-Size", "100".into())];
                let others = list(&format!("/library/sections/{}/all", self.section_key()?), &q).unwrap_or_default();
                picked.add(&others, 3, LIKE_ENOUGH);
            }
            shuffle(&mut picked.songs[had..]);
        }
        // Plex's lists of songs that sound alike leave out what's needed to play them.
        let mut keys = vec![key.to_string()];
        keys.extend(picked.spread(&seed));
        let mut songs = self.plex_tracks(&keys)?;
        songs.retain(|t| !t.stream_url.is_empty() || !t.transcode_url.is_empty());
        if songs.first().map_or(true, |t| t.key != key) {
            bail!("Plex can't play that song.");
        }
        Ok(Likes { songs, alike: had > 0 })
    }

    /// Which songs to listen to, to find some that mix well with `keys`: those that sound most like
    /// them, the closest first. When Plex hasn't analysed them, others by the artist and of the genre
    /// (and not `alike`). (MixFinder in the Android app's SongsLike.kt.)
    pub fn mix_near(&self, keys: &[String]) -> Result<Near> {
        let mut seeds: Vec<&String> = keys.iter().filter(|k| is_key(k)).collect();
        if seeds.len() > NEAR_SEEDS {
            seeds.sort_by_cached_key(|_| getrandom::u64().unwrap_or(0));
            seeds.truncate(NEAR_SEEDS);
        }
        let Some(first) = seeds.first() else { bail!("Plex doesn't have that song.") };
        let q = [("limit", (NEAR_SIZE / seeds.len()).to_string()), ("maxDistance", "0.5".to_string())];
        let lists: Vec<Vec<Value>> = seeds
            .iter()
            .map(|k| self.plex_get(&format!("/library/metadata/{k}/nearest"), &q).ok().and_then(|v| v["MediaContainer"]["Metadata"].as_array().cloned()).unwrap_or_default())
            .collect();
        let mut had: HashSet<String> = keys.iter().cloned().collect();
        let mut near = Vec::new();
        for i in 0..lists.iter().map(Vec::len).max().unwrap_or(0) {
            for t in lists.iter().filter_map(|l| l.get(i)) {
                let (key, r) = (s(&t["ratingKey"]), t["userRating"].as_f64().unwrap_or(0.0));
                if is_key(&key) && !(r > 0.0 && r < 5.0) && had.insert(key.clone()) {
                    near.push(key);
                }
            }
        }
        if !near.is_empty() {
            return Ok(Near { keys: near, alike: true });
        }
        let others = self.plex_songs_like(first, &[])?.songs;
        Ok(Near { keys: others.into_iter().map(|t| t.key).filter(|k| had.insert(k.clone())).collect(), alike: false })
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
    use crate::testkit::{plex, Asked};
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

    fn track(key: usize, artist: usize) -> Value {
        json!({"ratingKey": key.to_string(), "title": format!("T{key}"), "grandparentRatingKey": artist.to_string(), "grandparentTitle": format!("A{artist}"),
               "parentRatingKey": "900", "Media": [{"audioCodec": "mp3", "Part": [{"key": format!("/p/{key}"), "file": format!("/m/{key}.mp3")}]}]})
    }

    fn many(v: Vec<Value>) -> Option<String> {
        Some(json!({"MediaContainer": {"Metadata": v}}).to_string())
    }

    /// What Plex says about the songs asked for by key.
    fn whole(a: &Asked) -> Option<String> {
        many(a.path.rsplit('/').next()?.split(',').filter_map(|k| k.parse().ok()).map(|k: usize| track(k, k % 100)).collect())
    }

    #[test]
    fn makes_a_queue_of_songs_like_one() {
        // 100 songs by 20 artists, one of them rated low.
        let (bx, asked) = plex("songs-like", |a| {
            if a.path.ends_with("/nearest") {
                let mut near: Vec<Value> = (0..100).map(|i| track(1000 + i / 20 * 100 + i % 20, i % 20)).collect();
                near[0]["userRating"] = json!(4.0);
                return many(near);
            }
            whole(a)
        });
        let l = bx.core().plex_songs_like("100", &[]).unwrap();
        assert!(l.alike);
        assert_eq!(l.songs.len(), 50);
        assert_eq!(l.songs[0].key, "100");
        assert!(l.songs.iter().all(|t| t.key != "1000"));
        // (only the last few can run out of others to put between)
        assert!(l.songs.windows(2).filter(|w| w[0].artist == w[1].artist).count() <= 2);
        for t in &l.songs {
            assert!(l.songs.iter().filter(|x| x.artist == t.artist).count() <= 3);
        }
        assert_eq!(asked.lock().unwrap().iter().find(|a| a.path.ends_with("/nearest")).unwrap().get("excludeParentID").as_deref(), Some("900"));
    }

    #[test]
    fn leaves_out_songs_it_is_to_do_without() {
        let (bx, asked) = plex("songs-like-not", |a| if a.path.ends_with("/nearest") { many((0..100).map(|i| track(1000 + i, i)).collect()) } else { whole(a) });
        let not: Vec<String> = (0..70).map(|i| (1000 + i).to_string()).collect();
        let l = bx.core().plex_songs_like("100", &not).unwrap();
        assert_eq!(l.songs.len(), 31);
        assert!(l.alike && l.songs.iter().all(|t| !not.contains(&t.key)));
        assert_eq!(asked.lock().unwrap().iter().find(|a| a.path.ends_with("/nearest")).unwrap().get("limit").as_deref(), Some("220"));
    }

    #[test]
    fn songs_like_one_without_sonic_analysis_share_its_artist_and_genre() {
        let (bx, asked) = plex("songs-like-none", |a| match a.path.as_str() {
            p if p.ends_with("/nearest") => None,
            "/library/metadata/7/allLeaves" => many((1..=20).map(|i| track(i * 100 + 7, 7)).collect()),
            "/library/metadata/900" => many(vec![json!({"ratingKey": "900", "Genre": [{"id": 12, "tag": "Rock"}]})]),
            "/library/sections/1/all" => many((0..60).map(|i| track(5000 + i, i)).collect()),
            _ => whole(a),
        });
        let l = bx.core().plex_songs_like("107", &[]).unwrap();
        assert!(!l.alike);
        assert_eq!(l.songs.len(), 25);
        assert_eq!(l.songs.iter().filter(|t| t.artist == "A7").count(), 8);
        assert_eq!(asked.lock().unwrap().iter().find(|a| a.path.ends_with("/all")).unwrap().get("album.genre").as_deref(), Some("12"));
    }

    #[test]
    fn finds_songs_to_listen_to_for_a_mix() {
        let (bx, asked) = plex("mix-near", |a| match a.path.as_str() {
            "/library/metadata/1/nearest" => many(vec![track(10, 1), track(2, 1), track(11, 1)]),
            "/library/metadata/2/nearest" => {
                let mut low = track(12, 1);
                low["userRating"] = json!(4.0);
                many(vec![track(20, 1), low, track(10, 1), track(21, 1)])
            }
            _ => whole(a),
        });
        let mut n = bx.core().mix_near(&["1".into(), "2".into()]).unwrap();
        n.keys.sort();
        assert_eq!((n.keys, n.alike), (["10", "11", "20", "21"].map(String::from).to_vec(), true));
        assert_eq!(asked.lock().unwrap()[0].get("limit").as_deref(), Some("100"));
    }

    #[test]
    fn without_sonic_analysis_songs_for_a_mix_share_the_artist() {
        let (bx, _) = plex("mix-near-none", |a| match a.path.as_str() {
            p if p.ends_with("/nearest") => None,
            "/library/metadata/7/allLeaves" => many((2..=5).map(|i| track(i * 100 + 7, 7)).collect()),
            _ => whole(a),
        });
        let n = bx.core().mix_near(&["107".into()]).unwrap();
        assert_eq!((n.keys.len(), n.alike), (4, false));
    }
}
