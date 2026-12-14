//! Friends: the people the Plex server is shared with, songs and playlists shared with them, and
//! listening together.
//!
//! - Friends come from plex.tv's list of who the server is shared with (shared_servers, which only
//!   the server's owner can read). It also gives each friend's own token for this server, so Plex
//!   Hub can act in their account: tokens stay here, in memory, and never reach the page.
//! - Sharing makes a playlist in the friend's account ("From Sam: Angel Dust"), or adds a song to
//!   one ("From Sam"), so it shows up in all their Plex apps.
//! - Listening together goes through the server too, with nothing else to sign up for. The host
//!   (the owner) keeps a playlist named "Listening with Sam" in each listener's account; its
//!   description holds the session's state as JSON (the song, where it is and when that was, playing
//!   or paused, the song after it), rewritten as the host's music changes and every few seconds. A
//!   listener's Plex Hub (signed in to their own account, playing from this server) finds it among
//!   their playlists, reads it every couple of seconds and plays along; it checks in by writing when
//!   it last did ("heard") into the same description, which the host reads back before each write.
//!   The host taking the playlist away ends the session.

use crate::plex::{s, xml_attr, PlexTrack};
use crate::{util, Core};
use anyhow::{anyhow, bail, Context, Result};
use reqwest::Method;
use serde::Serialize;
use serde_json::Value;
use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

/// The start of a listening session's playlist's title, in each listener's account.
pub const TOGETHER_PREFIX: &str = "Listening with ";

#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct Friend {
    /// Their plex.tv user id.
    pub id: String,
    pub name: String,
    pub username: String,
    /// Their picture (a plex.tv address), if they have one.
    pub thumb: String,
    /// In the owner's Plex Home.
    pub home: bool,
}

/// A listening session this account is in: its playlist and its state (JSON, as the host wrote it).
#[derive(Serialize, Clone, Debug, Default)]
pub struct TogetherInvite {
    pub playlist: String,
    pub title: String,
    pub state: String,
}

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

fn is_key(k: &str) -> bool {
    !k.is_empty() && k.bytes().all(|b| b.is_ascii_digit())
}

/// The friends in plex.tv's answers: who the server is shared with (with their tokens for it), and
/// the account's users (for their names and pictures). (friend, token) for each.
pub(crate) fn parse_friends(shared_xml: &str, users_xml: &str) -> Vec<(Friend, String)> {
    let mut users: HashMap<String, &str> = HashMap::new();
    for head in users_xml.split("<User ").skip(1) {
        let head = head.split('>').next().unwrap_or("");
        users.insert(xml_attr(&format!(" {head}"), "id"), head);
    }
    let mut out: Vec<(Friend, String)> = Vec::new();
    for head in shared_xml.split("<SharedServer ").skip(1) {
        let head = format!(" {}", head.split('>').next().unwrap_or(""));
        let id = xml_attr(&head, "userID");
        let token = xml_attr(&head, "accessToken");
        if id.is_empty() || token.is_empty() || out.iter().any(|(f, _)| f.id == id) {
            continue;
        }
        let user = users.get(&id).map(|u| format!(" {u}")).unwrap_or_default();
        let username = [xml_attr(&head, "username"), xml_attr(&user, "username")].into_iter().find(|n| !n.is_empty()).unwrap_or_default();
        let name = [xml_attr(&user, "title"), username.clone(), xml_attr(&head, "email")]
            .into_iter()
            .find(|n| !n.trim().is_empty())
            .unwrap_or_else(|| "Friend".into());
        let friend = Friend { id, name: name.trim().to_string(), username, thumb: xml_attr(&user, "thumb"), home: xml_attr(&user, "home") == "1" };
        out.push((friend, token));
    }
    out.sort_by_key(|(f, _)| f.name.to_lowercase());
    out
}

/// A session's state with when a listener last checked in ("heard") put in.
fn with_heard(state: &str, heard: u64) -> String {
    match serde_json::from_str::<Value>(state) {
        Ok(mut v) if v.is_object() => {
            v["heard"] = heard.into();
            v.to_string()
        }
        _ => state.to_string(),
    }
}

impl Core {
    /// Text from plex.tv as the signed-in account (its older answers are XML).
    fn plextv_text(&self, path: &str) -> Result<String> {
        let st = self.settings();
        if st.plex.token.is_empty() {
            bail!("Sign in to Plex first (Plex tab).");
        }
        let rb = self.http.get(format!("{}{path}", self.plextv));
        let resp = self.plex_headers(rb, &st.plex.token, &st.plex.client_id).send().context("Couldn't reach plex.tv")?;
        let status = resp.status();
        if !status.is_success() {
            bail!("plex.tv returned {status}");
        }
        Ok(resp.text()?)
    }

    /// A request to the Plex server as someone else (a friend, with their token for it).
    fn plex_as(&self, token: &str, method: Method, path: &str, query: &[(&str, String)]) -> Result<Value> {
        let st = self.settings();
        let base = st.plex.server_url.trim().trim_end_matches('/').to_string();
        if base.is_empty() {
            bail!("Connect to your Plex server first (Plex tab).");
        }
        let rb = self.http.request(method, format!("{base}{path}")).query(query);
        let resp = self.plex_headers(rb, token, &st.plex.client_id).send().with_context(|| format!("Can't reach Plex at {base}"))?;
        let status = resp.status();
        if !status.is_success() {
            bail!("Plex returned {status} for {path}");
        }
        let text = resp.text()?;
        Ok(if text.trim().is_empty() { Value::Null } else { serde_json::from_str(&text).unwrap_or(Value::Null) })
    }

    /// The people the server is shared with. Only its owner can see them.
    pub fn plex_friends(&self) -> Result<Vec<Friend>> {
        let st = self.settings();
        let mid = if st.plex.server_id.is_empty() { self.plex_machine_id()? } else { st.plex.server_id.clone() };
        let shared = self
            .plextv_text(&format!("/api/servers/{mid}/shared_servers"))
            .map_err(|e| anyhow!("Only your Plex server's owner can see who it's shared with ({e})."))?;
        let users = self.plextv_text("/api/users").unwrap_or_default();
        let found = parse_friends(&shared, &users);
        *util::lock(&self.friend_tokens) = found.iter().map(|(f, t)| (f.id.clone(), t.clone())).collect();
        Ok(found.into_iter().map(|(f, _)| f).collect())
    }

    fn friend_token(&self, id: &str) -> Result<String> {
        if let Some(t) = util::lock(&self.friend_tokens).get(id).cloned() {
            return Ok(t);
        }
        self.plex_friends()?;
        util::lock(&self.friend_tokens).get(id).cloned().context("That friend no longer has your Plex server.")
    }

    /// The URI naming these songs on this server.
    fn friend_uri(&self, keys: &[String]) -> Result<String> {
        if keys.is_empty() || !keys.iter().all(|k| is_key(k)) {
            bail!("Only songs from your Plex library can be shared.");
        }
        let st = self.settings();
        let mid = if st.plex.server_id.is_empty() { self.plex_machine_id()? } else { st.plex.server_id };
        Ok(format!("server://{mid}/com.plexapp.plugins.library/library/metadata/{}", keys.join(",")))
    }

    /// A (not smart) playlist of someone's with this title.
    fn playlist_titled(&self, token: &str, title: &str) -> Result<Option<String>> {
        let v = self.plex_as(token, Method::GET, "/playlists", &[("playlistType", "audio".into())])?;
        Ok(v["MediaContainer"]["Metadata"]
            .as_array()
            .into_iter()
            .flatten()
            .find(|p| s(&p["title"]) == title && !p["smart"].as_bool().unwrap_or(false))
            .map(|p| s(&p["ratingKey"])))
    }

    /// A new playlist in someone's account. Its id.
    fn playlist_make(&self, token: &str, title: &str, keys: &[String]) -> Result<String> {
        let v = self.plex_as(
            token,
            Method::POST,
            "/playlists",
            &[("type", "audio".into()), ("title", title.to_string()), ("smart", "0".into()), ("uri", self.friend_uri(keys)?)],
        )?;
        let pid = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        if pid.is_empty() {
            bail!("Plex didn't make the playlist.");
        }
        Ok(pid)
    }

    /// Songs put in a friend's Plex: a new playlist `title` in their account, or with `append`, added
    /// to their playlist `title` (made if they haven't one). The playlist's id.
    pub fn plex_share(&self, friend: &str, title: &str, keys: &[String], append: bool) -> Result<String> {
        let title = title.trim();
        if title.is_empty() {
            bail!("Give it a name.");
        }
        self.friend_uri(keys)?;
        let token = self.friend_token(friend)?;
        let mut chunks = keys.chunks(150);
        let pid = match if append { self.playlist_titled(&token, title)? } else { None } {
            Some(pid) => pid,
            None => self.playlist_make(&token, title, chunks.next().unwrap_or(&[]))?,
        };
        for c in chunks {
            self.plex_as(&token, Method::PUT, &format!("/playlists/{pid}/items"), &[("uri", self.friend_uri(c)?)])?;
        }
        Ok(pid)
    }

    // ---------- listening together: the host ----------

    /// Opens a listening session's playlist in each friend's account (one left from before is used
    /// again): named `title`, holding the song playing, its description the state. (friend, playlist)
    /// for each friend reached.
    pub fn together_open(&self, friends: &[String], title: &str, key: &str, state: &str) -> Result<Vec<(String, String)>> {
        if !is_key(key) {
            bail!("Play a song from your Plex library first.");
        }
        let mut out = Vec::new();
        let mut last = None;
        for f in friends {
            let r = (|| -> Result<String> {
                let token = self.friend_token(f)?;
                let pid = match self.playlist_titled(&token, title)? {
                    Some(p) => p,
                    None => self.playlist_make(&token, title, &[key.to_string()])?,
                };
                self.plex_as(&token, Method::PUT, &format!("/playlists/{pid}"), &[("summary", state.to_string())])?;
                Ok(pid)
            })();
            match r {
                Ok(pid) => out.push((f.clone(), pid)),
                Err(e) => last = Some(e),
            }
        }
        match (out.is_empty(), last) {
            (true, Some(e)) => Err(e),
            _ => Ok(out),
        }
    }

    /// The session's new state for each listener, keeping when they last checked in (read first).
    /// (friend, when they last checked in) for each that has.
    pub fn together_push(&self, targets: &[(String, String)], state: &str) -> Vec<(String, u64)> {
        let mut heard = Vec::new();
        for (f, pid) in targets {
            let Ok(token) = self.friend_token(f) else { continue };
            let path = format!("/playlists/{pid}");
            let was = self.plex_as(&token, Method::GET, &path, &[]).map(|v| s(&v["MediaContainer"]["Metadata"][0]["summary"])).unwrap_or_default();
            let at = serde_json::from_str::<Value>(&was).ok().and_then(|v| v["heard"].as_u64());
            let state = match at {
                Some(at) => {
                    heard.push((f.clone(), at));
                    with_heard(state, at)
                }
                None => state.to_string(),
            };
            let _ = self.plex_as(&token, Method::PUT, &path, &[("summary", state)]);
        }
        heard
    }

    /// Ends the session: says so, then takes the playlists away.
    pub fn together_close(&self, targets: &[(String, String)], state: &str) {
        for (f, pid) in targets {
            let Ok(token) = self.friend_token(f) else { continue };
            let path = format!("/playlists/{pid}");
            let _ = self.plex_as(&token, Method::PUT, &path, &[("summary", state.to_string())]);
            let _ = self.plex_as(&token, Method::DELETE, &path, &[]);
        }
    }

    // ---------- listening together: a listener ----------

    /// The sessions this account is in: its playlists named "Listening with …", with their state.
    pub fn together_invites(&self) -> Result<Vec<TogetherInvite>> {
        let v = self.plex_get("/playlists", &[("playlistType", "audio".into())])?;
        Ok(v["MediaContainer"]["Metadata"]
            .as_array()
            .into_iter()
            .flatten()
            .filter(|p| s(&p["title"]).starts_with(TOGETHER_PREFIX))
            .map(|p| TogetherInvite { playlist: s(&p["ratingKey"]), title: s(&p["title"]), state: s(&p["summary"]) })
            .collect())
    }

    /// A session's state now; None once it's over (the host took the playlist away).
    pub fn together_read(&self, playlist: &str) -> Result<Option<String>> {
        match self.plex_get(&format!("/playlists/{playlist}"), &[]) {
            Ok(v) => Ok(Some(s(&v["MediaContainer"]["Metadata"][0]["summary"]))),
            Err(e) if e.to_string().contains("404") => Ok(None),
            Err(e) => Err(e),
        }
    }

    /// A listener checking in: now, as "heard" in the session's state (the host reads it).
    pub fn together_heard(&self, playlist: &str) -> Result<()> {
        let path = format!("/playlists/{playlist}");
        let v = self.plex_get(&path, &[])?;
        let state = s(&v["MediaContainer"]["Metadata"][0]["summary"]);
        if serde_json::from_str::<Value>(&state).map_or(true, |v| !v.is_object() || v["end"].as_bool() == Some(true)) {
            return Ok(());
        }
        self.plex_call(Method::PUT, &path, &[("summary", with_heard(&state, now_ms()))])?;
        Ok(())
    }

    /// Songs by their Plex keys (a session's song and the one after it), ready to play.
    pub fn plex_tracks(&self, keys: &[String]) -> Result<Vec<PlexTrack>> {
        let keys: Vec<&String> = keys.iter().filter(|k| is_key(k)).collect();
        if keys.is_empty() {
            return Ok(Vec::new());
        }
        let list = keys.iter().map(|k| k.as_str()).collect::<Vec<_>>().join(",");
        let v = self.plex_get(&format!("/library/metadata/{list}"), &[])?;
        let ctx = self.stream_ctx();
        let lib = self.library_path_set();
        let items = v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default();
        // In the order asked for.
        let mut out: Vec<PlexTrack> = items.iter().map(|t| self.to_track(t, &ctx, &lib)).collect();
        out.sort_by_key(|t| keys.iter().position(|k| **k == t.key).unwrap_or(usize::MAX));
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_who_the_server_is_shared_with() {
        let shared = r#"<?xml version="1.0" encoding="UTF-8"?>
<MediaContainer friendlyName="myPlexSharedServers" identifier="com.plexapp.plugins.myplex" machineIdentifier="m1" size="3">
  <SharedServer id="11" username="sam_r" email="sam@example.com" userID="501" accessToken="tokSam" name="Home Server" owned="0"/>
  <SharedServer id="12" username="" email="jo@example.com" userID="502" accessToken="tokJo" name="Home Server">
    <Section id="1" key="6" title="Music" type="artist" shared="1"/>
  </SharedServer>
  <SharedServer id="13" username="nobody" userID="503" accessToken="" name="Home Server"/>
</MediaContainer>"#;
        let users = r#"<MediaContainer><User id="501" title="Sam &amp; Co" username="sam_r" thumb="https://plex.tv/users/a/avatar" home="1"><Server id="1"/></User><User id="502" title="" username="" home="0"/></MediaContainer>"#;
        let got = parse_friends(shared, users);
        assert_eq!(got.len(), 2, "the one with no token is left out");
        assert_eq!(got[0].0, Friend { id: "502".into(), name: "jo@example.com".into(), username: "".into(), thumb: "".into(), home: false });
        assert_eq!(got[0].1, "tokJo");
        assert_eq!(got[1].0, Friend { id: "501".into(), name: "Sam & Co".into(), username: "sam_r".into(), thumb: "https://plex.tv/users/a/avatar".into(), home: true });
        assert_eq!(got[1].1, "tokSam");
    }

    #[test]
    fn keeps_when_a_listener_checked_in() {
        let s = with_heard(r#"{"plexhub":1,"n":4,"key":"77"}"#, 1234);
        let v: Value = serde_json::from_str(&s).unwrap();
        assert_eq!((v["heard"].as_u64(), v["n"].as_u64(), v["key"].as_str()), (Some(1234), Some(4), Some("77")));
        assert_eq!(with_heard("not json", 5), "not json");
    }
}
