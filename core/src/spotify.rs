//! Copying playlists to Spotify through its Web API, signed in as the user. Uses the sign-in flow
//! for apps without a server (authorization code with PKCE): the user registers their own free
//! Spotify developer app, pastes its Client ID into Plexora, and approves it once in the browser.
//! No secret is needed or stored; Plexora keeps the refresh token and renews access itself.

use crate::covers::base_title;
use crate::export::ExportTrack;
use crate::{progress, util, Core, Emit};
use anyhow::{bail, Context, Result};
use base64::Engine;
use reqwest::Method;
use serde::Serialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::TcpListener;
use std::time::{Duration, Instant};

/// Plexora listens here for Spotify's answer after sign-in. The Spotify developer app must have
/// exactly this Redirect URI (see `redirect_uri`).
pub const REDIRECT_PORT: u16 = 43827;
const SCOPES: &str = "playlist-modify-private playlist-modify-public";
const API: &str = "https://api.spotify.com/v1";

pub fn redirect_uri() -> String {
    format!("http://127.0.0.1:{REDIRECT_PORT}/callback")
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct SpotifyStatus {
    pub client_id: String,
    pub connected: bool,
    pub user: String,
    pub redirect_uri: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct MissingTrack {
    pub title: String,
    pub artist: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct SpotifyCopyResult {
    pub name: String,
    /// Link to the new playlist on Spotify (empty if none was made).
    pub url: String,
    pub total: usize,
    pub added: usize,
    /// Songs matched exactly by ISRC (the rest by title, artist and length).
    pub by_isrc: usize,
    pub missing: Vec<MissingTrack>,
    /// Stopped before the playlist was made; nothing was added to Spotify.
    pub cancelled: bool,
}

/// An error answer from the Web API, so a bad search can be told apart from a lost connection.
#[derive(Debug)]
struct ApiError {
    status: u16,
    message: String,
}

impl std::fmt::Display for ApiError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let said = if self.message.is_empty() { String::new() } else { format!(" Spotify said: \"{}\"", self.message) };
        if self.status == 403 {
            // What a personal ("Development Mode") app is allowed to do depends on the dashboard.
            return write!(
                f,
                "Spotify refused access (403).{said}\n\nFor a personal developer app, Spotify only allows:\n\
                 • the account that owns the app, and only with Spotify Premium;\n\
                 • other accounts added under the app's User Management (up to five).\n\n\
                 Check at developer.spotify.com/dashboard that you signed in with the account that owns the app (or add your \
                 account under User Management), that it has Premium, and that Web API is selected for the app if the \
                 dashboard offers it. Then connect again."
            );
        }
        write!(f, "Spotify answered {}.{said}", self.status)
    }
}

impl std::error::Error for ApiError {}

fn random_string(len: usize) -> Result<String> {
    const CHARS: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
    let mut bytes = vec![0u8; len];
    getrandom::fill(&mut bytes).map_err(|e| anyhow::anyhow!("Couldn't get random numbers: {e}"))?;
    Ok(bytes.iter().map(|b| CHARS[*b as usize % CHARS.len()] as char).collect())
}

fn pkce_challenge(verifier: &str) -> String {
    base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()))
}

/// Wait (up to five minutes) for the browser to come back to the redirect address after the user
/// approves Plexora on Spotify; answers it with a short page and returns the address it asked for.
fn wait_for_redirect(listener: &TcpListener, cancelled: impl Fn() -> bool) -> Result<reqwest::Url> {
    let deadline = Instant::now() + Duration::from_secs(300);
    loop {
        if cancelled() {
            bail!("Cancelled");
        }
        if Instant::now() > deadline {
            bail!("Timed out waiting for the Spotify sign-in. Try again.");
        }
        let (mut stream, _) = match listener.accept() {
            Ok(s) => s,
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(200));
                continue;
            }
            Err(e) => return Err(e.into()),
        };
        stream.set_nonblocking(false)?;
        stream.set_read_timeout(Some(Duration::from_secs(5)))?;
        let mut buf = [0u8; 8192];
        let n = stream.read(&mut buf).unwrap_or(0);
        let request = String::from_utf8_lossy(&buf[..n]);
        let target = request.split_whitespace().nth(1).unwrap_or("/");
        let url = reqwest::Url::parse(&format!("http://127.0.0.1{target}"))?;
        if url.path() != "/callback" {
            let _ = stream.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            continue;
        }
        let ok = url.query_pairs().any(|(k, _)| k == "code");
        let text = if ok {
            "Plexora is connected to Spotify. You can close this tab."
        } else {
            "The Spotify sign-in didn't finish. Close this tab and try again in Plexora."
        };
        let html = format!(
            "<!doctype html><meta charset=utf-8><title>Plexora</title><body style=\"margin:0;height:100vh;display:grid;place-items:center;background:#0b0b0c;color:#f5f5f7;font:16px system-ui\"><p>{text}</p>"
        );
        let _ = stream.write_all(
            format!("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}", html.len()).as_bytes(),
        );
        return Ok(url);
    }
}

/// The title to search for: without notes like "(Remastered)" or "feat. Someone".
fn clean_title(s: &str) -> String {
    let t = base_title(s);
    let lower = t.to_lowercase();
    if lower.len() == t.len() {
        for cut in [" feat. ", " feat ", " ft. ", " featuring "] {
            if let Some(i) = lower.find(cut) {
                return t[..i].trim().to_string();
            }
        }
    }
    t
}

/// The first credited artist ("A, B" / "A & B" / "A feat. B" -> "A"), for the search.
pub(crate) fn first_artist(s: &str) -> String {
    let lower = s.to_lowercase();
    let mut end = s.len();
    if lower.len() == s.len() {
        for sep in [", ", " & ", " feat. ", " feat ", " ft. ", " / ", "; "] {
            if let Some(i) = lower.find(sep) {
                end = end.min(i);
            }
        }
    }
    s[..end].trim().to_string()
}

/// Search words without the characters Spotify's search treats as syntax.
pub(crate) fn search_words(s: &str) -> String {
    s.chars().map(|c| if matches!(c, ':' | '"') { ' ' } else { c }).collect::<String>().split_whitespace().collect::<Vec<_>>().join(" ")
}

/// One of the track's Spotify artists is ours ("A & B" matches a track by A).
fn artist_ok(ours: &str, theirs: &[String]) -> bool {
    let o = util::norm_key(ours);
    if o.is_empty() {
        return true;
    }
    theirs.iter().any(|a| {
        let a = util::norm_key(a);
        !a.is_empty() && (a == o || (a.chars().count() >= 3 && o.contains(&a)) || (o.chars().count() >= 3 && a.contains(&o)))
    })
}

/// The best search result for a song: same artist and title, and about the same length (so a
/// sped-up or extended edit isn't swapped for the original). Exact titles beat loose ones.
fn best_match(t: &ExportTrack, items: &[Value]) -> Option<String> {
    let full = util::norm_key(&t.title);
    let base = util::norm_key(&clean_title(&t.title));
    let mut best: Option<(bool, u64, String)> = None; // (exact title, length difference, uri)
    for it in items {
        let Some(uri) = it["uri"].as_str() else { continue };
        let name = it["name"].as_str().unwrap_or("");
        let artists: Vec<String> = it["artists"].as_array().map(|a| a.iter().filter_map(|x| x["name"].as_str().map(String::from)).collect()).unwrap_or_default();
        if !artist_ok(&t.artist, &artists) {
            continue;
        }
        let exact = !full.is_empty() && util::norm_key(name) == full;
        if !exact && (base.is_empty() || util::norm_key(&clean_title(name)) != base) {
            continue;
        }
        let theirs = it["duration_ms"].as_u64().unwrap_or(0) / 1000;
        let diff = theirs.abs_diff(t.duration);
        if t.duration > 0 && theirs > 0 {
            let allowed = if exact { (t.duration * 12 / 100).max(15) } else { (t.duration * 4 / 100).max(6) };
            if diff > allowed {
                continue;
            }
        } else if !exact {
            continue;
        }
        if best.as_ref().map_or(true, |b| (!exact, diff) < (!b.0, b.1)) {
            best = Some((exact, diff, uri.to_string()));
        }
    }
    best.map(|b| b.2)
}

impl Core {
    pub fn spotify_status(&self) -> SpotifyStatus {
        let s = self.settings().spotify;
        SpotifyStatus {
            connected: !s.refresh_token.is_empty() && !s.client_id.trim().is_empty(),
            user: s.user_name,
            client_id: s.client_id,
            redirect_uri: redirect_uri(),
        }
    }

    /// Sign in to Spotify in the browser and keep the result (runs as a job, so it can be stopped).
    pub fn spotify_connect(&self, emit: &Emit) -> Result<SpotifyStatus> {
        let client_id = self.settings().spotify.client_id.trim().to_string();
        if client_id.is_empty() {
            bail!("Paste your Spotify app's Client ID first.");
        }
        let _job = self.begin_job("Waiting for Spotify sign-in")?;
        let listener = TcpListener::bind(("127.0.0.1", REDIRECT_PORT)).with_context(|| {
            format!("Port {REDIRECT_PORT} is in use by another program, so Spotify can't send the sign-in back to Plexora. Close that program and try again.")
        })?;
        listener.set_nonblocking(true)?;
        let verifier = random_string(64)?;
        let state = random_string(16)?;
        let mut auth = reqwest::Url::parse("https://accounts.spotify.com/authorize")?;
        auth.query_pairs_mut()
            .append_pair("client_id", &client_id)
            .append_pair("response_type", "code")
            .append_pair("redirect_uri", &redirect_uri())
            .append_pair("code_challenge_method", "S256")
            .append_pair("code_challenge", &pkce_challenge(&verifier))
            .append_pair("scope", SCOPES)
            .append_pair("state", &state);
        progress(emit, "spotifyauth", "Approve Plexora in your browser", 0, 0, "");
        util::open_url(auth.as_str())?;
        let back = wait_for_redirect(&listener, || self.cancelled())?;
        drop(listener);
        let q: HashMap<String, String> = back.query_pairs().into_owned().collect();
        if let Some(err) = q.get("error") {
            if err == "access_denied" {
                bail!("Plexora wasn't allowed on Spotify.");
            }
            bail!("The Spotify sign-in failed: {err}");
        }
        if q.get("state") != Some(&state) {
            bail!("Spotify's answer didn't match this sign-in. Try again.");
        }
        let code = q.get("code").context("Spotify didn't send a sign-in code")?;
        let tok = self.spotify_token_request(&[
            ("grant_type", "authorization_code"),
            ("code", code),
            ("redirect_uri", &redirect_uri()),
            ("client_id", &client_id),
            ("code_verifier", &verifier),
        ])?;
        let refresh = tok["refresh_token"].as_str().unwrap_or("").to_string();
        self.cache_spotify_access(&tok)?;
        // Check what copying needs (the user's playlists). The profile is only for showing the
        // name: Spotify sometimes refuses it to personal apps while playlists still work.
        if let Err(e) = self.spotify_call(Method::GET, "/me/playlists", &[("limit", "1".into())], None) {
            *util::lock(&self.spotify_access) = None;
            return Err(e);
        }
        let me = self.spotify_call(Method::GET, "/me", &[], None).unwrap_or(Value::Null);
        let user = me["display_name"].as_str().filter(|s| !s.is_empty()).or(me["id"].as_str()).unwrap_or("").to_string();
        self.update_settings(|s| {
            s.spotify.refresh_token = refresh;
            s.spotify.user_name = user;
        })?;
        progress(emit, "spotifyauth", "done", 1, 1, "");
        Ok(self.spotify_status())
    }

    pub fn spotify_disconnect(&self) -> Result<SpotifyStatus> {
        *util::lock(&self.spotify_access) = None;
        self.update_settings(|s| {
            s.spotify.refresh_token.clear();
            s.spotify.user_name.clear();
        })?;
        Ok(self.spotify_status())
    }

    fn spotify_token_request(&self, form: &[(&str, &str)]) -> Result<Value> {
        let resp = self.http.post("https://accounts.spotify.com/api/token").form(form).send().context("Couldn't reach Spotify")?;
        let status = resp.status();
        let v: Value = resp.json().unwrap_or(Value::Null);
        if !status.is_success() {
            let why = v["error_description"].as_str().or(v["error"].as_str()).unwrap_or("");
            bail!("Spotify refused the sign-in ({status}){}", if why.is_empty() { String::new() } else { format!(": {why}") });
        }
        Ok(v)
    }

    fn cache_spotify_access(&self, tok: &Value) -> Result<String> {
        let access = tok["access_token"].as_str().context("Spotify didn't send an access token")?.to_string();
        let secs = tok["expires_in"].as_u64().unwrap_or(3600).saturating_sub(60);
        *util::lock(&self.spotify_access) = Some((access.clone(), Instant::now() + Duration::from_secs(secs)));
        Ok(access)
    }

    /// A working access token: the cached one, or a fresh one from the saved sign-in.
    fn spotify_access_token(&self) -> Result<String> {
        if let Some((token, until)) = util::lock(&self.spotify_access).as_ref() {
            if Instant::now() < *until {
                return Ok(token.clone());
            }
        }
        let st = self.settings().spotify;
        if st.refresh_token.is_empty() || st.client_id.trim().is_empty() {
            bail!("Connect Plexora to Spotify first (Settings or a playlist's Export menu).");
        }
        let tok = self
            .spotify_token_request(&[("grant_type", "refresh_token"), ("refresh_token", &st.refresh_token), ("client_id", st.client_id.trim())])
            .map_err(|e| anyhow::anyhow!("{e:#}. Connect to Spotify again in Settings."))?;
        // Spotify may hand out a new refresh token; the old one then stops working.
        if let Some(r) = tok["refresh_token"].as_str().filter(|r| !r.is_empty() && *r != st.refresh_token) {
            let r = r.to_string();
            self.update_settings(|s| s.spotify.refresh_token = r)?;
        }
        self.cache_spotify_access(&tok)
    }

    /// A Web API request, paced to stay under Spotify's rate limit, waiting when it asks to.
    fn spotify_call(&self, method: Method, path: &str, query: &[(&str, String)], body: Option<&Value>) -> Result<Value> {
        let mut renewed = false;
        for attempt in 0..5 {
            {
                let mut last = util::lock(&self.spotify_gate);
                let wait = Duration::from_millis(110).saturating_sub(last.elapsed());
                if !wait.is_zero() {
                    std::thread::sleep(wait);
                }
                *last = Instant::now();
            }
            let token = self.spotify_access_token()?;
            let mut rb = self.http.request(method.clone(), format!("{API}{path}")).query(query).bearer_auth(token);
            if let Some(b) = body {
                rb = rb.json(b);
            }
            let resp = rb.send().context("Couldn't reach Spotify")?;
            let status = resp.status().as_u16();
            let retry_after = resp.headers().get("retry-after").and_then(|v| v.to_str().ok()).and_then(|v| v.trim().parse::<u64>().ok());
            let text = resp.text().unwrap_or_default();
            let v: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
            match status {
                200..=299 => return Ok(v),
                401 if !renewed => {
                    renewed = true;
                    *util::lock(&self.spotify_access) = None;
                    continue;
                }
                429 if text.contains("QUOTA_EXCEEDED") => {
                    bail!("Spotify's request limit for your developer app has been reached. Try again later.");
                }
                429 if attempt < 4 => {
                    std::thread::sleep(Duration::from_secs(retry_after.unwrap_or(2).clamp(1, 60)));
                    continue;
                }
                500..=599 if attempt < 4 => {
                    std::thread::sleep(Duration::from_secs(1));
                    continue;
                }
                _ => {}
            }
            let message = v["error"]["message"].as_str().or(v["error_description"].as_str()).unwrap_or("").to_string();
            return Err(ApiError { status, message }.into());
        }
        bail!("Spotify is busy right now. Try again in a minute.")
    }

    /// Search Spotify; a query it rejects counts as no results.
    pub(crate) fn spotify_search(&self, q: String, limit: u32) -> Result<Vec<Value>> {
        match self.spotify_call(Method::GET, "/search", &[("q", q), ("type", "track".into()), ("limit", limit.to_string())], None) {
            Ok(v) => Ok(v["tracks"]["items"].as_array().cloned().unwrap_or_default()),
            Err(e) if e.downcast_ref::<ApiError>().is_some_and(|a| a.status == 400) => Ok(Vec::new()),
            Err(e) => Err(e),
        }
    }

    pub(crate) fn spotify_search_albums(&self, q: String, limit: u32) -> Result<Vec<Value>> {
        let v = self.spotify_call(Method::GET, "/search", &[("q", q), ("type", "album".into()), ("limit", limit.to_string())], None)?;
        Ok(v["albums"]["items"].as_array().cloned().unwrap_or_default())
    }

    /// Find a song on Spotify: by ISRC when the file has one, else by title and artist.
    /// Returns its Spotify URI and whether the ISRC found it.
    fn spotify_find(&self, t: &ExportTrack) -> Result<Option<(String, bool)>> {
        if !t.isrc.is_empty() {
            let hits = self.spotify_search(format!("isrc:{}", t.isrc), 5)?;
            if let Some(uri) = hits.first().and_then(|x| x["uri"].as_str()) {
                return Ok(Some((uri.to_string(), true)));
            }
        }
        let title = search_words(&clean_title(&t.title));
        if title.is_empty() {
            return Ok(None);
        }
        let artist = search_words(&first_artist(&t.artist));
        let mut queries = Vec::new();
        if artist.is_empty() {
            queries.push(format!("track:{title}"));
        } else {
            queries.push(format!("track:{title} artist:{artist}"));
            queries.push(format!("{title} {artist}"));
        }
        for q in queries {
            if let Some(uri) = best_match(t, &self.spotify_search(q, 10)?) {
                return Ok(Some((uri, false)));
            }
        }
        Ok(None)
    }

    /// Copy a Plex playlist to a new private playlist on the user's Spotify. Songs are matched
    /// first; the Spotify playlist is only made if that finishes (stopping leaves nothing behind).
    pub fn spotify_copy_playlist(&self, key: &str, name: &str, emit: &Emit) -> Result<SpotifyCopyResult> {
        let _job = self.begin_job("Copying a playlist to Spotify")?;
        self.spotify_access_token()?; // not connected: say so before reading anything
        let tracks = self.playlist_export_tracks(key, "spotify", emit)?;
        let mut r = SpotifyCopyResult { name: name.to_string(), total: tracks.len(), ..Default::default() };
        let mut uris: Vec<String> = Vec::new();
        for (i, t) in tracks.iter().enumerate() {
            if self.cancelled() {
                r.cancelled = true;
                progress(emit, "spotify", "done", i, tracks.len(), "");
                return Ok(r);
            }
            progress(emit, "spotify", "Finding songs on Spotify", i, tracks.len(), &t.title);
            match self.spotify_find(t)? {
                Some((uri, by_isrc)) => {
                    uris.push(uri);
                    r.by_isrc += usize::from(by_isrc);
                }
                None => r.missing.push(MissingTrack { title: t.title.clone(), artist: t.artist.clone() }),
            }
        }
        if uris.is_empty() {
            bail!("None of the songs in \"{name}\" were found on Spotify, so no playlist was made.");
        }
        progress(emit, "spotify", "Creating the playlist", tracks.len(), tracks.len(), name);
        let pl = self.spotify_call(
            Method::POST,
            "/me/playlists",
            &[],
            Some(&json!({ "name": name, "description": "Copied from Plex with Plexora", "public": false })),
        )?;
        let id = pl["id"].as_str().context("Spotify didn't return the new playlist")?.to_string();
        r.url = pl["external_urls"]["spotify"].as_str().unwrap_or("").to_string();
        for chunk in uris.chunks(100) {
            self.spotify_call(Method::POST, &format!("/playlists/{id}/items"), &[], Some(&json!({ "uris": chunk })))?;
            r.added += chunk.len();
        }
        progress(emit, "spotify", "done", tracks.len(), tracks.len(), "");
        Ok(r)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(title: &str, artist: &str, duration: u64) -> ExportTrack {
        ExportTrack { title: title.into(), artist: artist.into(), duration, ..Default::default() }
    }

    fn hit(uri: &str, name: &str, artist: &str, secs: u64) -> Value {
        json!({ "uri": uri, "name": name, "artists": [{ "name": artist }], "duration_ms": secs * 1000 })
    }

    #[test]
    fn pkce_challenge_is_base64url_sha256() {
        // SHA-256("abc") is the FIPS 180-2 test vector ba7816bf…f20015ad, here base64url without padding.
        assert_eq!(pkce_challenge("abc"), "ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0");
        let verifier = random_string(64).unwrap();
        assert_eq!(verifier.len(), 64);
        assert!(verifier.chars().all(|c| c.is_ascii_alphanumeric() || "-._~".contains(c)));
    }

    #[test]
    fn the_browser_redirect_is_caught() {
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        listener.set_nonblocking(true).unwrap();
        let port = listener.local_addr().unwrap().port();
        let browser = std::thread::spawn(move || {
            let ask = |path: &str| {
                let mut s = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
                s.write_all(format!("GET {path} HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").as_bytes()).unwrap();
                let mut page = String::new();
                let _ = s.read_to_string(&mut page);
                page
            };
            let stray = ask("/favicon.ico");
            let page = ask("/callback?code=abc123&state=xyz");
            (stray, page)
        });
        let url = wait_for_redirect(&listener, || false).unwrap();
        let (stray, page) = browser.join().unwrap();
        assert!(stray.starts_with("HTTP/1.1 404"));
        assert!(page.contains("connected to Spotify"));
        let q: HashMap<String, String> = url.query_pairs().into_owned().collect();
        assert_eq!(q.get("code").map(String::as_str), Some("abc123"));
        assert_eq!(q.get("state").map(String::as_str), Some("xyz"));
    }

    #[test]
    fn a_403_explains_what_spotify_allows() {
        let e = ApiError { status: 403, message: "Check settings on developer.spotify.com/dashboard, the user may not be registered.".into() }.to_string();
        assert!(e.contains("403") && e.contains("the user may not be registered") && e.contains("User Management") && e.contains("Premium"));
        let other = ApiError { status: 404, message: String::new() }.to_string();
        assert_eq!(other, "Spotify answered 404.");
    }

    #[test]
    fn search_terms_are_cleaned() {
        assert_eq!(clean_title("Song (Remastered 2011)"), "Song");
        assert_eq!(clean_title("Song feat. Someone"), "Song");
        assert_eq!(first_artist("A, B & C"), "A");
        assert_eq!(first_artist("Artist feat. Guest"), "Artist");
        assert_eq!(search_words("Re: \"Stacks\""), "Re Stacks");
    }

    #[test]
    fn matching_prefers_the_same_recording() {
        let t = track("Do I Wanna Know?", "Arctic Monkeys", 272);
        let items = vec![
            hit("wrong-artist", "Do I Wanna Know?", "Cover Band", 272),
            hit("live", "Do I Wanna Know? - Live", "Arctic Monkeys", 300),
            hit("album", "Do I Wanna Know?", "Arctic Monkeys", 272),
        ];
        assert_eq!(best_match(&t, &items).as_deref(), Some("album"));
    }

    #[test]
    fn a_sped_up_edit_is_not_matched_to_the_original() {
        let t = track("Doktorspiele (Nightcore Version)", "Alex C.", 160);
        let items = vec![hit("original", "Doktorspiele", "Alex C.", 210)];
        assert_eq!(best_match(&t, &items), None);
    }

    #[test]
    fn collaborations_match_on_any_credited_artist() {
        let t = track("Song", "Alpha & Bravo", 200);
        let items = vec![hit("x", "Song", "Bravo", 201)];
        assert_eq!(best_match(&t, &items).as_deref(), Some("x"));
    }
}
