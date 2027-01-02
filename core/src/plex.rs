//! Plex Media Server: sign-in (PIN flow), server/library selection, scans, playlists, artwork fixes.

use crate::library::norm_id;
use crate::settings::Settings;
use crate::{pathfmt, util, version, Core};
use std::path::Path;
use std::time::{Duration, Instant};
use anyhow::{bail, Context, Result};
use reqwest::blocking::RequestBuilder;
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::Value;

pub const PRODUCT: &str = "Plexora";

#[derive(Serialize, Clone, Debug)]
pub struct PlexPin {
    pub id: u64,
    pub code: String,
    pub url: String,
}

/// The signed-in Plex account (plex.tv's /api/v2/user): the name it goes by and its picture's
/// address (plex.tv's, which loads without a sign-in). Empty when it has none.
#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct PlexAccount {
    pub name: String,
    pub username: String,
    pub thumb: String,
}

impl PlexAccount {
    fn from_user(v: &Value) -> Self {
        let username = s(&v["username"]);
        // The name it goes by: its display name (Plex Home users have one), else its user name.
        let name = [s(&v["friendlyName"]), s(&v["title"]), username.clone()].into_iter().find(|n| !n.trim().is_empty()).unwrap_or_default();
        PlexAccount { name: name.trim().to_string(), username, thumb: s(&v["thumb"]) }
    }
}

#[derive(Serialize, Clone, Debug)]
pub struct PlexConnection {
    pub uri: String,
    pub local: bool,
    pub relay: bool,
    /// The server's IP address and port on that connection (`uri` is usually an https
    /// `*.plex.direct` name for it).
    pub address: String,
    pub port: u64,
}

#[derive(Serialize, Clone, Debug)]
pub struct PlexServer {
    /// The server's machine identifier.
    pub id: String,
    pub name: String,
    pub owned: bool,
    pub token: String,
    pub connections: Vec<PlexConnection>,
}

#[derive(Serialize, Clone, Debug)]
pub struct PlexSection {
    pub key: String,
    pub title: String,
    pub locations: Vec<String>,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct PlexStatus {
    pub signed_in: bool,
    pub connected: bool,
    /// Connected at an address on the home network (not from outside, or through Plex's relay).
    pub home: bool,
    /// How the address reaches the server: "home", "outside" or "relay".
    pub via: String,
    /// Better addresses tried last time (see plex_prefer_best) that didn't answer from here.
    pub tried: Vec<String>,
    pub server_name: String,
    pub version: String,
    pub section_title: String,
    pub error: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct PlexPlaylist {
    pub key: String,
    pub title: String,
    pub count: u64,
    pub duration: u64,
    pub smart: bool,
    /// Cover: the playlist's own poster, or else Plex's collage of its albums. Empty if neither.
    pub art_url: String,
    /// Its description (Plex's "summary"); empty if it has none.
    pub summary: String,
    /// When it last changed (seconds since 1970; 0 if Plex didn't say).
    pub updated: u64,
}

/// The playlists as last read, for when Plex is slow or away, and the server they're from (`owner`).
/// Their covers are kept as Plex's own paths (in `art_url`): an address would have the sign-in in it.
#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct KeptPlaylists {
    owner: String,
    list: Vec<PlexPlaylist>,
}

const PLAYLISTS_FILE: &str = "plex_playlists.json";

// (Read back too: downloaded playlists keep their songs in offline.json.)
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct PlexTrack {
    /// Plex ratingKey
    pub key: String,
    /// The song's entry in a playlist (Plex's playlistItemID), for moving or removing it.
    /// Empty outside playlists.
    pub item_id: String,
    /// The song's entry in a Plex play queue (playQueueItemID), for songs Plexamp sent to play.
    pub queue_item_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    /// Its number on the album, and the album's disc it's on (0 when Plex doesn't say).
    pub track: u64,
    pub disc: u64,
    pub duration: u64,
    pub server_path: String,
    pub local_path: String,
    pub in_library: bool,
    pub codec: String,
    pub sample_rate: u64,
    pub bit_depth: u64,
    pub bitrate: u64,
    /// Audio channels (6 for 5.1, 8 for 7.1).
    pub channels: u64,
    /// Plex's album (parentRatingKey): songs of one album follow each other without fades.
    pub album_key: String,
    pub liked: bool,
    /// The user's star rating as Plex keeps it: 0 to 10 in half stars (7 is 3½ stars), 0 for none.
    pub rating: f64,
    /// Original file, streamed as-is.
    pub stream_url: String,
    /// MP3 320 from Plex's transcoder, for formats the player can't decode (ALAC, WMA...).
    pub transcode_url: String,
    /// 300×300 cover for lists and the player bar.
    pub art_url: String,
    /// The cover at full size (never enlarged), for the full-screen player.
    pub art_hd_url: String,
}

/// A song taken out of a playlist: its entry, and the entry it came after (none: it was the first).
#[derive(Deserialize, Clone, Debug)]
pub struct PlaylistEntry {
    pub track_key: String,
    pub item_id: String,
    pub after: Option<String>,
}

pub(crate) struct StreamCtx {
    base: String,
    token: String,
    client_id: String,
}

fn url_with(base: &str, path: &str, params: &[(&str, String)]) -> String {
    reqwest::Url::parse_with_params(&format!("{base}{path}"), params).map(|u| u.to_string()).unwrap_or_default()
}

/// JPEG of a Plex image path (a thumb or a playlist composite) from the server's photo transcoder,
/// `size` pixels square. Thumbnails are scaled up to fill that size; `hd` images are never enlarged
/// (so `size` is a cap) and are encoded at high quality. Empty when there's no image.
pub(crate) fn photo_url(ctx: &StreamCtx, image_path: &str, size: u32, hd: bool) -> String {
    if image_path.is_empty() {
        return String::new();
    }
    let mut q: Vec<(&str, String)> = vec![
        ("width", size.to_string()),
        ("height", size.to_string()),
        ("minSize", "1".into()),
        ("upscale", if hd { "0" } else { "1" }.into()),
    ];
    if hd {
        q.push(("quality", "95".into()));
    }
    q.push(("url", image_path.to_string()));
    q.push(("X-Plex-Token", ctx.token.clone()));
    url_with(&ctx.base, "/photo/:/transcode", &q)
}

/// A Plex play queue, as Plexamp and other controllers hand them to a player.
#[derive(Serialize, Clone, Debug, Default)]
pub struct PlexPlayQueue {
    pub id: String,
    pub version: u64,
    pub shuffled: bool,
    /// Where in `tracks` to start.
    pub selected: usize,
    /// With `queue_item_id` set.
    pub tracks: Vec<PlexTrack>,
}

/// A library song's Plex key and star rating (0 to 10, 0 for none).
#[derive(Serialize, Clone, Debug, Default)]
pub struct TrackRating {
    pub key: String,
    pub rating: f64,
}

/// The identity Plexora's remote-control player presents (its own device on the account).
const PLAYER_PROVIDES: &str = "client,player,pubsub-player";

/// How many songs of a play queue handed to another player are read back (casting sends up to a
/// few hundred, and they're all wanted for the queue shown here).
pub(crate) const CAST_WINDOW: u32 = 400;

#[derive(Serialize, Clone, Debug)]
pub struct PlexAlbum {
    pub key: String,
    pub title: String,
    pub artist: String,
    pub year: u64,
}

/// Whether a server address is on the home network: a private IP (192.168.x.x, 10.x.x.x...),
/// written out or as Plex's `192-168-1-20.<id>.plex.direct` name for one.
pub(crate) fn is_home_url(url: &str) -> bool {
    use std::net::IpAddr;
    let Ok(u) = reqwest::Url::parse(url.trim()) else { return false };
    let home_ip = |ip: IpAddr| match ip {
        IpAddr::V4(v) => v.is_private() || v.is_loopback() || v.is_link_local(),
        IpAddr::V6(v) => v.is_loopback() || (v.segments()[0] & 0xfe00) == 0xfc00 || (v.segments()[0] & 0xffc0) == 0xfe80,
    };
    let Some(host) = u.host_str() else { return false };
    let host = host.trim_start_matches('[').trim_end_matches(']').to_ascii_lowercase();
    if let Ok(ip) = host.parse::<IpAddr>() {
        return home_ip(ip);
    }
    host == "localhost"
        || host
            .strip_suffix(".plex.direct")
            .and_then(|rest| rest.split('.').next())
            .and_then(|label| label.replace('-', ".").parse::<IpAddr>().ok())
            .is_some_and(home_ip)
}

/// This PC's side of the path mapping: the folder given on the Plex page, or, while that's empty
/// (Plex was set up before a library folder was picked), the library folder.
fn mapped_folder(st: &Settings) -> &str {
    let given = st.plex.local_prefix.trim();
    if given.is_empty() { st.library_path.trim() } else { given }
}

/// How an address reaches the server, judged from the address alone (for one picked by hand):
/// "home", "relay" (Plex's relay listens on 8443 at a `plex.direct` name) or "outside".
pub(crate) fn via_of(url: &str) -> &'static str {
    if is_home_url(url) {
        return "home";
    }
    match reqwest::Url::parse(url.trim()) {
        Ok(u) if u.host_str().is_some_and(|h| h.ends_with(".plex.direct")) && u.port() == Some(8443) => "relay",
        _ => "outside",
    }
}

/// How the saved address reaches the server: as recorded when it was picked, else judged from it.
fn current_via(st: &Settings) -> String {
    if st.plex.server_via.is_empty() { via_of(&st.plex.server_url).to_string() } else { st.plex.server_via.clone() }
}

/// How much an address is wanted, by how it reaches the server (0 = most). Automatic: home
/// first (fastest), then from outside, then Plex's relay (slow, and it won't send the original
/// files). Set to the remote address: from outside first, then home (for a router that can't
/// reach its own public address from inside), then the relay.
fn rank(st: &Settings, via: &str) -> u8 {
    match (st.plex.connect == "remote", via) {
        (_, "relay") => 2,
        (false, "home") | (true, "outside") => 0,
        _ => 1,
    }
}

/// The home addresses the server has answered at before (newest first), and the one it had
/// before Plexora last moved (when that's a home one): worth trying before plex.tv's list.
fn known_home_urls(st: &Settings) -> Vec<String> {
    let mut v: Vec<String> = st.plex.home_urls.iter().filter(|u| is_home_url(u)).cloned().collect();
    let before = st.plex.server_url_before.trim().trim_end_matches('/').to_string();
    if is_home_url(&before) && !v.contains(&before) {
        v.push(before);
    }
    v
}

/// A link to the server, at the address it's at now; None for one to another server (a friend's).
fn rebase(st: &Settings, link: &str) -> Option<String> {
    let trim = |u: &str| u.trim().trim_end_matches('/').to_string();
    let now = trim(&st.plex.server_url);
    let mut known = known_home_urls(st);
    known.extend([trim(&st.plex.server_url_before), now.clone()]);
    let path = known.iter().filter(|u| !u.is_empty()).find_map(|u| link.strip_prefix(u.as_str()).filter(|p| p.starts_with('/')))?;
    Some(format!("{now}{path}"))
}

/// Keep a home address that the server answered at (the newest four).
fn remember_home(s: &mut Settings, url: &str) {
    let url = url.trim().trim_end_matches('/').to_string();
    if !is_home_url(&url) {
        return;
    }
    s.plex.home_urls.retain(|u| *u != url);
    s.plex.home_urls.insert(0, url);
    s.plex.home_urls.truncate(4);
}

/// Whether a request failed because the server couldn't be reached at all (no answer at that
/// address), rather than answering with an error.
pub(crate) fn unreachable(e: &anyhow::Error) -> bool {
    e.chain().any(|c| c.downcast_ref::<reqwest::Error>().is_some_and(|r| r.is_connect() || r.is_timeout()))
}

pub(crate) fn s(v: &Value) -> String {
    match v {
        Value::String(x) => x.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

/// An attribute's value from an XML start tag (as plex.tv's devices.xml writes them).
pub(crate) fn xml_attr(head: &str, name: &str) -> String {
    let v = head.split(&format!(" {name}=\"")).nth(1).and_then(|s| s.split('"').next()).unwrap_or("");
    if v.contains('&') {
        v.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&apos;", "'").replace("&amp;", "&")
    } else {
        v.to_string()
    }
}

/// Percent-encodes everything but unreserved characters.
fn pct(v: &str) -> String {
    v.bytes()
        .map(|b| if b.is_ascii_alphanumeric() || b"-._~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") })
        .collect()
}

/// The loudness analysis on a song's audio stream, from Plex's answer for the song. Plex writes
/// the figures as numbers or as text ("-14.32", "1.000000"), depending on the field and version.
fn loudness_of(v: &Value) -> Option<crate::player::level::Loudness> {
    let streams = v["MediaContainer"]["Metadata"][0]["Media"][0]["Part"][0]["Stream"].as_array()?;
    let a = streams.iter().find(|x| x["streamType"].as_u64() == Some(2))?;
    let num = |k: &str| a[k].as_f64().or_else(|| a[k].as_str()?.trim().parse().ok()).map(|x| x as f32).filter(|x| x.is_finite());
    let text = |k: &str| a[k].as_str().unwrap_or("").to_string();
    let l = crate::player::level::Loudness {
        start_ramp: text("startRamp"),
        end_ramp: text("endRamp"),
        gain: num("gain"),
        album_gain: num("albumGain"),
        peak: num("peak"),
        album_peak: num("albumPeak"),
    };
    let has_ramps = !l.start_ramp.is_empty() && !l.end_ramp.is_empty();
    (has_ramps || l.gain.is_some() || l.album_gain.is_some()).then_some(l)
}

pub fn track_file(v: &Value) -> String {
    v["Media"][0]["Part"][0]["file"].as_str().unwrap_or("").to_string()
}

/// A device name as it's sent: trimmed, no control characters, at most 40 characters; "Plexora"
/// when that leaves nothing.
pub fn clean_device_name(name: &str) -> String {
    let n: String = name.chars().filter(|c| !c.is_control()).collect::<String>().trim().chars().take(40).collect();
    let n = n.trim().to_string();
    if n.is_empty() { PRODUCT.to_string() } else { n }
}

/// A name for an HTTP header: as it is (UTF-8 bytes are allowed there), or "Plexora".
pub(crate) fn name_header(name: &str) -> reqwest::header::HeaderValue {
    reqwest::header::HeaderValue::from_bytes(name.as_bytes()).unwrap_or(reqwest::header::HeaderValue::from_static(PRODUCT))
}

impl Core {
    /// What this device is called in Plex: in Plexamp's cast list (remote control), as the player
    /// in Plex's Now Playing, and in other Plexoras' cast lists. Set in Settings › Remote control.
    pub fn device_name(&self) -> String {
        clean_device_name(&self.settings().plex.device_name)
    }

    pub(crate) fn plex_headers(&self, rb: RequestBuilder, token: &str, client_id: &str) -> RequestBuilder {
        let rb = rb
            .header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", client_id)
            .header("X-Plex-Product", PRODUCT)
            .header("X-Plex-Version", version())
            .header("X-Plex-Platform", std::env::consts::OS)
            .header("X-Plex-Device-Name", name_header(&self.device_name()));
        if token.is_empty() {
            rb
        } else {
            rb.header("X-Plex-Token", token)
        }
    }

    /// A request to the Plex server. When the server can't be reached at its saved address, Plexora
    /// looks for it at its current one (plex_find_server) and asks again there.
    pub(crate) fn plex_call(&self, method: Method, path: &str, query: &[(&str, String)]) -> Result<Value> {
        self.plex_call_as(method, path, query, None)
    }

    /// The same, sent as another of Plexora's devices (`as_client`) instead of the usual one.
    pub(crate) fn plex_call_as(&self, method: Method, path: &str, query: &[(&str, String)], as_client: Option<&str>) -> Result<Value> {
        match self.plex_call_once(method.clone(), path, query, as_client) {
            Err(e) if unreachable(&e) => match self.plex_find_server() {
                Ok(_) => self.plex_call_once(method, path, query, as_client),
                Err(_) => Err(e),
            },
            r => r,
        }
    }

    fn plex_call_once(&self, method: Method, path: &str, query: &[(&str, String)], as_client: Option<&str>) -> Result<Value> {
        let st = self.settings();
        let base = st.plex.server_url.trim().trim_end_matches('/').to_string();
        if base.is_empty() || st.plex.token.is_empty() {
            bail!("Connect to your Plex server first (Plex tab).");
        }
        let url = format!("{base}{path}");
        let rb = self.http.request(method, &url).query(query);
        let resp = self
            .plex_headers(rb, st.plex_server_token(), as_client.unwrap_or(&st.plex.client_id))
            .send()
            .with_context(|| format!("Can't reach Plex at {base}"))?;
        let status = resp.status();
        if status.as_u16() == 401 {
            bail!("Plex rejected the sign-in (401). Sign in to Plex again.");
        }
        if !status.is_success() {
            bail!("Plex returned {status} for {path}");
        }
        let text = resp.text()?;
        if text.trim().is_empty() {
            return Ok(Value::Null);
        }
        Ok(serde_json::from_str(&text).unwrap_or(Value::Null))
    }

    pub(crate) fn plex_get(&self, path: &str, query: &[(&str, String)]) -> Result<Value> {
        self.plex_call(Method::GET, path, query)
    }

    /// A Plex address's body as text: lyrics files are served as they are, not as JSON.
    pub(crate) fn plex_text(&self, path: &str, timeout: Duration) -> Result<String> {
        let st = self.settings();
        let base = st.plex.server_url.trim().trim_end_matches('/').to_string();
        if base.is_empty() || st.plex.token.is_empty() {
            bail!("Connect to your Plex server first (Plex tab).");
        }
        let rb = self.http.get(format!("{base}{path}")).timeout(timeout);
        let resp = self
            .plex_headers(rb, st.plex_server_token(), &st.plex.client_id)
            .send()
            .with_context(|| format!("Can't reach Plex at {base}"))?;
        let status = resp.status();
        if !status.is_success() {
            bail!("Plex returned {status} for {path}");
        }
        Ok(crate::lyrics::decode_text(&resp.bytes()?))
    }

    /// A Plex address's body as it is, such as a cover image.
    pub(crate) fn plex_bytes(&self, path: &str, timeout: Duration) -> Result<Vec<u8>> {
        let st = self.settings();
        let base = st.plex.server_url.trim().trim_end_matches('/').to_string();
        if base.is_empty() || st.plex.token.is_empty() {
            bail!("Connect to your Plex server first (Plex tab).");
        }
        let rb = self.http.get(format!("{base}{path}")).timeout(timeout);
        let resp = self
            .plex_headers(rb, st.plex_server_token(), &st.plex.client_id)
            .send()
            .with_context(|| format!("Can't reach Plex at {base}"))?;
        let status = resp.status();
        if !status.is_success() {
            bail!("Plex returned {status} for {path}");
        }
        Ok(resp.bytes()?.to_vec())
    }

    pub(crate) fn plex_paged(&self, path: &str, extra: &[(&str, String)]) -> Result<Vec<Value>> {
        let mut out = Vec::new();
        let size = 500usize;
        let mut start = 0usize;
        loop {
            let mut q: Vec<(&str, String)> = extra.to_vec();
            q.push(("X-Plex-Container-Start", start.to_string()));
            q.push(("X-Plex-Container-Size", size.to_string()));
            let v = self.plex_get(path, &q)?;
            let mc = &v["MediaContainer"];
            let items = mc["Metadata"].as_array().cloned().unwrap_or_default();
            let n = items.len();
            out.extend(items);
            start += n;
            let total = mc["totalSize"].as_u64().map(|t| t as usize);
            if n == 0 || n < size || total.map_or(false, |t| start >= t) {
                break;
            }
        }
        Ok(out)
    }

    pub(crate) fn section_key(&self) -> Result<String> {
        let k = self.settings().plex.section_key;
        if k.is_empty() {
            bail!("Pick your Plex music library first (Plex tab).");
        }
        Ok(k)
    }

    // ---------- sign-in ----------

    pub fn plex_pin_start(&self) -> Result<PlexPin> {
        let st = self.settings();
        let rb = self.http.post("https://plex.tv/api/v2/pins").query(&[("strong", "true")]);
        let v: Value = self
            .plex_headers(rb, "", &st.plex.client_id)
            .send()
            .context("Couldn't reach plex.tv")?
            .error_for_status()?
            .json()?;
        let id = v["id"].as_u64().context("plex.tv didn't return a PIN")?;
        let code = s(&v["code"]);
        let url = format!(
            "https://app.plex.tv/auth#?clientID={}&code={}&context%5Bdevice%5D%5Bproduct%5D={}",
            st.plex.client_id,
            code,
            pct(PRODUCT)
        );
        let _ = util::open_url(&url);
        Ok(PlexPin { id, code, url })
    }

    /// The signed-in Plex account, as Home's banner shows it: its name and its picture.
    pub fn plex_account(&self) -> Result<PlexAccount> {
        let st = self.settings();
        if st.plex.token.is_empty() {
            bail!("Sign in to Plex first (Plex tab).");
        }
        let rb = self.http.get("https://plex.tv/api/v2/user").timeout(Duration::from_secs(12));
        let v: Value = self
            .plex_headers(rb, &st.plex.token, &st.plex.client_id)
            .send()
            .context("Couldn't reach plex.tv")?
            .error_for_status()?
            .json()?;
        Ok(PlexAccount::from_user(&v))
    }

    /// The Plex account's number (pubsub addresses use it), read with the player's sign-in.
    pub(crate) fn plex_account_id(&self, player_token: &str) -> Result<String> {
        let pcid = self.settings().plex.player_client_id;
        let rb = self.http.get("https://plex.tv/api/v2/user").timeout(Duration::from_secs(12));
        let v: Value = self.player_headers(rb, player_token, &pcid).send()?.error_for_status()?.json()?;
        let id = v["id"].as_u64().map(|n| n.to_string()).unwrap_or_default();
        if id.is_empty() {
            bail!("plex.tv gave no account number");
        }
        Ok(id)
    }

    /// Poll the PIN; when the user has approved it, the token is saved and true is returned.
    pub fn plex_pin_check(&self, id: u64) -> Result<bool> {
        let st = self.settings();
        let rb = self.http.get(format!("https://plex.tv/api/v2/pins/{id}"));
        let v: Value = self.plex_headers(rb, "", &st.plex.client_id).send()?.error_for_status()?.json()?;
        let token = v["authToken"].as_str().unwrap_or("").to_string();
        if token.is_empty() {
            return Ok(false);
        }
        self.update_settings(|s| s.plex.token = token)?;
        Ok(true)
    }

    pub fn plex_sign_out(&self) -> Result<Settings> {
        let _ = std::fs::remove_file(self.data_dir.join(PLAYLISTS_FILE));
        self.plex_lib_forget_tracks();
        self.forget_plex_folders();
        self.update_settings(|s| {
            let cid = s.plex.client_id.clone();
            s.plex = Default::default();
            s.plex.client_id = cid;
        })
    }

    pub fn plex_servers(&self) -> Result<Vec<PlexServer>> {
        let st = self.settings();
        if st.plex.token.is_empty() {
            bail!("Sign in to Plex first.");
        }
        let rb = self
            .http
            .get(format!("{}/api/v2/resources", self.plextv))
            .query(&[("includeHttps", "1"), ("includeRelay", "1")]);
        let v: Value = self
            .plex_headers(rb, &st.plex.token, &st.plex.client_id)
            .send()
            .context("Couldn't reach plex.tv")?
            .error_for_status()?
            .json()?;
        let mut out = Vec::new();
        for r in v.as_array().cloned().unwrap_or_default() {
            if !s(&r["provides"]).contains("server") {
                continue;
            }
            let mut conns: Vec<PlexConnection> = r["connections"]
                .as_array()
                .cloned()
                .unwrap_or_default()
                .iter()
                .map(|c| PlexConnection {
                    uri: s(&c["uri"]),
                    local: c["local"].as_bool().unwrap_or(false),
                    relay: c["relay"].as_bool().unwrap_or(false),
                    address: s(&c["address"]),
                    port: c["port"].as_u64().unwrap_or(0),
                })
                .collect();
            conns.sort_by_key(|c| (c.relay, !c.local));
            out.push(PlexServer {
                id: s(&r["clientIdentifier"]),
                name: s(&r["name"]),
                owned: r["owned"].as_bool().unwrap_or(false),
                token: s(&r["accessToken"]),
                connections: conns,
            });
        }
        Ok(out)
    }

    /// Connect to a server URL (from the list or typed in), check it works, and save it.
    /// `server_token` is the server's own access token from the server list, or a token typed in
    /// by hand; empty means "use the plex.tv sign-in token".
    pub fn plex_use_server(&self, url: &str, server_token: &str, name: &str) -> Result<Settings> {
        let url = url.trim().trim_end_matches('/').to_string();
        if url.is_empty() {
            bail!("Enter the server address, e.g. http://192.168.1.20:32400");
        }
        let st = self.settings();
        let tok = if server_token.trim().is_empty() { st.plex.token.clone() } else { server_token.trim().to_string() };
        if tok.is_empty() {
            bail!("Sign in to Plex (or paste a token) first.");
        }
        let rb = self.http.get(format!("{url}/library/sections"));
        let resp = self
            .plex_headers(rb, &tok, &st.plex.client_id)
            .send()
            .with_context(|| format!("Can't reach {url}"))?;
        if resp.status().as_u16() == 401 {
            bail!("The server at {url} didn't accept the token.");
        }
        if !resp.status().is_success() {
            bail!("{url} answered {}", resp.status());
        }
        let name = name.trim().to_string();
        // The server's id, to find it again if its address changes.
        let id = self.server_identity(&url, &tok, Duration::from_secs(10)).unwrap_or_default();
        self.forget_plex_folders();
        self.update_settings(|s| {
            if s.plex.token.is_empty() {
                s.plex.token = tok.clone();
            }
            s.plex.server_token = if tok == s.plex.token { String::new() } else { tok.clone() };
            // The same server at another address (a home one typed in while on the relay, say):
            // keep the old address so the queue and History can follow. Another server: they can't.
            let old = s.plex.server_url.trim().trim_end_matches('/').to_string();
            s.plex.server_url_before = if !id.is_empty() && id == s.plex.server_id && old != url { old } else { String::new() };
            s.plex.server_url = url.clone();
            s.plex.server_id = id.clone();
            s.plex.server_via = via_of(&url).to_string();
            remember_home(s, &url);
            if !name.is_empty() {
                s.plex.server_name = name.clone();
            }
        })
    }

    /// A server's machine identifier, asked of the server at `url` (which also shows it answers).
    fn server_identity(&self, url: &str, token: &str, timeout: Duration) -> Result<String> {
        let st = self.settings();
        let rb = self.http.get(format!("{url}/identity")).timeout(timeout);
        let resp = self.plex_headers(rb, token, &st.plex.client_id).send()?.error_for_status()?;
        let v: Value = resp.json()?;
        let id = s(&v["MediaContainer"]["machineIdentifier"]);
        if id.is_empty() {
            bail!("{url} didn't say which server it is");
        }
        Ok(id)
    }

    /// The saved server as plex.tv lists it now, with the addresses to try for it, best first,
    /// each with how it reaches the server: "home" (the home network), "outside", then "relay"
    /// (Plex's relay: slow, and it won't send the original files, so songs play as Plex's MP3
    /// conversion). Each home address is also tried as plain http to its IP: Plex gives them as
    /// https `*.plex.direct` names, which some routers refuse to look up because they point at a
    /// home address.
    fn plex_server_addresses(&self) -> Result<(PlexServer, Vec<(String, &'static str)>)> {
        let st = self.settings();
        let servers = self.plex_servers()?;
        // The same server: by its id, or (picked before ids were kept) by its name, or the only
        // server on the account that's the user's own.
        let server = servers
            .iter()
            .find(|x| !st.plex.server_id.is_empty() && x.id == st.plex.server_id)
            .or_else(|| servers.iter().find(|x| !st.plex.server_name.is_empty() && x.name == st.plex.server_name))
            .or_else(|| {
                let own: Vec<_> = servers.iter().filter(|x| x.owned).collect();
                if own.len() == 1 { Some(own[0]) } else { None }
            })
            .context("Plex didn't list your server. Is it on, and signed in to the same Plex account?")?
            .clone();
        let mut out: Vec<(String, &'static str)> = Vec::new();
        let mut add = |u: String, via: &'static str| {
            if !u.is_empty() && !out.iter().any(|(x, _)| *x == u) {
                out.push((u, via));
            }
        };
        for c in &server.connections {
            let via = if c.relay { "relay" } else if c.local { "home" } else { "outside" };
            add(c.uri.trim_end_matches('/').to_string(), via);
            if via == "home" && c.uri.starts_with("https://") && !c.address.is_empty() && c.port > 0 {
                let host = if c.address.contains(':') { format!("[{}]", c.address) } else { c.address.clone() };
                add(format!("http://{host}:{}", c.port), "home");
            }
        }
        Ok((server, out))
    }

    /// The server's address as in songs' links now, and as something else on the home network is to
    /// reach it: a home address when one answers (a plain one first, which every speaker can use).
    pub(crate) fn plex_address_for_speakers(&self) -> (String, String) {
        let st = self.settings();
        let now = st.plex.server_url.trim().trim_end_matches('/').to_string();
        let mut home: Vec<String> = std::iter::once(now.clone()).filter(|u| is_home_url(u)).chain(known_home_urls(&st)).collect();
        if !home.iter().any(|u| u.starts_with("http://")) {
            if let Ok((_, all)) = self.plex_server_addresses() {
                home.extend(all.into_iter().filter(|(_, via)| *via == "home").map(|(u, _)| u));
            }
        }
        home.sort_by_key(|u| !u.starts_with("http://"));
        home.dedup();
        let to = self.first_answering(&home, st.plex_server_token(), Duration::from_secs(3)).map(|i| home[i].clone());
        (now.clone(), to.unwrap_or(now))
    }

    /// Of `uris`, tried all at once (each waiting up to `wait`), the first in the list that answers.
    fn first_answering(&self, uris: &[String], token: &str, wait: Duration) -> Option<usize> {
        let answered: Vec<bool> = std::thread::scope(|sc| {
            let tries: Vec<_> = uris.iter().map(|u| sc.spawn(move || self.server_identity(u, token, wait).is_ok())).collect();
            tries.into_iter().map(|t| t.join().unwrap_or(false)).collect()
        });
        answered.iter().position(|ok| *ok)
    }

    /// The token to ask the server with: the one plex.tv gives for it, else the saved one.
    fn token_for(st: &Settings, server: Option<&PlexServer>) -> String {
        match server {
            Some(s) if !s.token.is_empty() => s.token.clone(),
            _ => st.plex_server_token().to_string(),
        }
    }

    /// Use `url` for the server from now on (keeping the old address, so saved songs can follow,
    /// and a home one in the list of home addresses that have worked).
    fn switch_server(&self, server: Option<&PlexServer>, url: &str, via: &str) -> Result<()> {
        let st = self.settings();
        let old = st.plex.server_url.trim().trim_end_matches('/').to_string();
        self.update_settings(|s| {
            if url != old {
                s.plex.server_url_before = old.clone();
            }
            s.plex.server_url = url.to_string();
            s.plex.server_via = via.to_string();
            if via == "home" {
                remember_home(s, url);
            }
            if let Some(server) = server {
                s.plex.server_id = server.id.clone();
                if !s.plex.server_token.is_empty() && !server.token.is_empty() {
                    s.plex.server_token = server.token.clone();
                }
            }
        })?;
        Ok(())
    }

    /// Every address to try for the saved server, each with how it reaches the server: the home
    /// addresses that have worked before, then the ones plex.tv lists (plex.tv's word on how an
    /// address reaches the server wins over the guess for one that worked before). Also the server
    /// as plex.tv lists it, or why plex.tv couldn't say.
    fn candidate_addresses(&self, st: &Settings) -> (Vec<(String, &'static str)>, Result<PlexServer>) {
        let mut cands: Vec<(String, &'static str)> = known_home_urls(st).into_iter().map(|u| (u, "home")).collect();
        let server = self.plex_server_addresses().map(|(server, addrs)| {
            for (u, via) in addrs {
                match cands.iter_mut().find(|(x, _)| *x == u) {
                    Some(c) => c.1 = via,
                    None => cands.push((u, via)),
                }
            }
            server
        });
        (cands, server)
    }

    /// The saved server stopped answering: its address changed (a router handing out a new one,
    /// say), or this device is on another network. Try the home addresses that have worked before
    /// and every address plex.tv lists for it now, all at once, and switch to the best that
    /// answers (see plex_server_addresses). Returns the new address. Tried at most every 20
    /// seconds, so a server that's simply off doesn't hold every request up.
    pub fn plex_find_server(&self) -> Result<String> {
        {
            let mut at = util::lock(&self.plex_found_at);
            if at.is_some_and(|t| t.elapsed() < Duration::from_secs(20)) {
                bail!("Looked for the Plex server a moment ago.");
            }
            *at = Some(Instant::now());
        }
        let st = self.settings();
        let (mut cands, server) = self.candidate_addresses(&st);
        let server = match server {
            Ok(server) => Some(server),
            Err(e) if cands.is_empty() => return Err(e),
            Err(_) => None,
        };
        // Best first (a stable sort: within a kind, the order above).
        cands.sort_by_key(|(_, via)| rank(&st, via));
        let token = Self::token_for(&st, server.as_ref());
        let uris: Vec<String> = cands.iter().map(|(u, _)| u.clone()).collect();
        let Some(i) = self.first_answering(&uris, &token, Duration::from_secs(6)) else {
            bail!(
                "Can't reach your Plex server{} at any of its addresses ({}). Is it on, and is this device online?",
                server.map(|s| format!(" \"{}\"", s.name)).unwrap_or_default(),
                uris.join(", ")
            );
        };
        self.switch_server(server.as_ref(), &uris[i], cands[i].1)?;
        Ok(uris[i].clone())
    }

    /// How the player fetches songs. When the server stops answering, it's looked for, and the
    /// song's link follows it to the address it answers at.
    pub fn song_net(self: &std::sync::Arc<Self>) -> Result<crate::player::source::Net> {
        let core = self.clone();
        Ok(crate::player::source::Net {
            http: self.http.clone(),
            // (time enough for a drive to spin up)
            quick: reqwest::blocking::Client::builder()
                .user_agent(format!("Plexora/{}", crate::version()))
                .connect_timeout(Duration::from_secs(8))
                .timeout(Duration::from_secs(30))
                .build()?,
            relink: std::sync::Arc::new(move |url| {
                if rebase(&core.settings(), url).is_some() {
                    let _ = core.plex_find_server();
                }
                rebase(&core.settings(), url).unwrap_or_else(|| url.to_string())
            }),
        })
    }

    /// When the saved address isn't the kind wanted most (see rank: through Plex's relay, which
    /// is slower and won't send the original files; from outside while at home; or at home when
    /// set to the remote address), see whether a better one answers now (a home address that has
    /// worked before, or one plex.tv lists) and switch to it. Returns whether it switched. The
    /// addresses that didn't answer are kept for the Plex page.
    pub fn plex_prefer_best(&self) -> Result<bool> {
        let st = self.settings();
        let now = rank(&st, &current_via(&st));
        if st.plex.token.is_empty() || st.plex.server_url.trim().is_empty() || now == 0 {
            util::lock(&self.plex_tried).clear();
            return Ok(false);
        }
        let (cands, server) = self.candidate_addresses(&st);
        let server = server.ok();
        let mut cands: Vec<_> = cands.into_iter().filter(|(_, via)| rank(&st, via) < now).collect();
        cands.sort_by_key(|(_, via)| rank(&st, via));
        let uris: Vec<String> = cands.iter().map(|(u, _)| u.clone()).collect();
        let token = Self::token_for(&st, server.as_ref());
        let Some(i) = self.first_answering(&uris, &token, Duration::from_secs(3)) else {
            *util::lock(&self.plex_tried) = uris;
            return Ok(false);
        };
        self.switch_server(server.as_ref(), &uris[i], cands[i].1)?;
        util::lock(&self.plex_tried).clear();
        Ok(true)
    }

    pub fn plex_sections(&self) -> Result<Vec<PlexSection>> {
        let v = self.plex_get("/library/sections", &[])?;
        let mut out = Vec::new();
        for d in v["MediaContainer"]["Directory"].as_array().cloned().unwrap_or_default() {
            if s(&d["type"]) != "artist" {
                continue;
            }
            out.push(PlexSection {
                key: s(&d["key"]),
                title: s(&d["title"]),
                locations: d["Location"]
                    .as_array()
                    .map(|l| l.iter().map(|x| s(&x["path"])).collect())
                    .unwrap_or_default(),
            });
        }
        Ok(out)
    }

    /// Choose the music library; fills in the path mapping if it's still empty.
    pub fn plex_select_section(&self, key: &str) -> Result<Settings> {
        let sections = self.plex_sections()?;
        let sec = sections.into_iter().find(|x| x.key == key).context("That library wasn't found on the server")?;
        self.forget_plex_folders();
        self.update_settings(|s| {
            s.plex.section_key = sec.key.clone();
            s.plex.section_title = sec.title.clone();
            if s.plex.server_prefix.is_empty() && s.plex.local_prefix.is_empty() {
                if let Some(loc) = sec.locations.first() {
                    s.plex.server_prefix = loc.clone();
                    s.plex.local_prefix = s.library_path.clone();
                }
            }
        })
    }

    pub fn plex_status(&self) -> PlexStatus {
        let st = self.settings();
        let mut r = PlexStatus {
            signed_in: !st.plex.token.is_empty(),
            server_name: st.plex.server_name.clone(),
            section_title: st.plex.section_title.clone(),
            ..Default::default()
        };
        if st.plex.server_url.is_empty() {
            return r;
        }
        match self.plex_get("/", &[]) {
            Ok(v) => {
                let mc = &v["MediaContainer"];
                r.connected = true;
                // (The address may have just changed: plex_get finds the server when it moves.)
                let now = self.settings();
                r.home = is_home_url(&now.plex.server_url);
                r.via = match now.plex.server_via.as_str() {
                    _ if r.home => "home".to_string(),
                    "" | "home" => via_of(&now.plex.server_url).to_string(),
                    v => v.to_string(),
                };
                // Answering at a home address: remember it, for when the server's list is wrong.
                if r.home && !now.plex.home_urls.contains(&now.plex.server_url) {
                    let url = now.plex.server_url.clone();
                    let _ = self.update_settings(|s| remember_home(s, &url));
                }
                r.tried = util::lock(&self.plex_tried).clone();
                r.version = s(&mc["version"]);
                let n = s(&mc["friendlyName"]);
                if !n.is_empty() {
                    r.server_name = n;
                }
            }
            Err(e) => r.error = format!("{e:#}"),
        }
        r
    }

    // ---------- path mapping ----------

    pub fn plex_to_local(&self, server_path: &str) -> String {
        let st = self.settings();
        pathfmt::map_prefix(server_path, &st.plex.server_prefix, mapped_folder(&st))
            .unwrap_or_else(|| server_path.to_string())
    }

    pub fn local_to_plex(&self, local_path: &str) -> Option<String> {
        let st = self.settings();
        pathfmt::map_prefix(local_path, mapped_folder(&st), &st.plex.server_prefix)
    }

    // ---------- library actions ----------

    /// Scan the whole music library, or just one folder (given as a local path).
    pub fn plex_scan(&self, local_dir: Option<&str>) -> Result<()> {
        let key = self.section_key()?;
        let mut q: Vec<(&str, String)> = Vec::new();
        if let Some(d) = local_dir {
            if let Some(sp) = self.local_to_plex(d) {
                q.push(("path", sp));
            }
        }
        self.plex_get(&format!("/library/sections/{key}/refresh"), &q)?;
        Ok(())
    }

    pub fn plex_empty_trash(&self) -> Result<()> {
        let key = self.section_key()?;
        self.plex_call(Method::PUT, &format!("/library/sections/{key}/emptyTrash"), &[])?;
        Ok(())
    }

    pub fn plex_playlists(&self) -> Result<Vec<PlexPlaylist>> {
        let owner = self.playlists_owner();
        let v = self.plex_get("/playlists", &[("playlistType", "audio".into())])?;
        // (an answer that isn't one doesn't take the place of the list from last time)
        if !v["MediaContainer"].is_object() {
            bail!("Plex didn't send the playlists.");
        }
        let list: Vec<PlexPlaylist> = v["MediaContainer"]["Metadata"]
            .as_array()
            .cloned()
            .unwrap_or_default()
            .iter()
            .filter(|p| !crate::wishbox::is_box(&s(&p["title"]), &s(&p["summary"])))
            .map(|p| {
                let poster = s(&p["thumb"]);
                PlexPlaylist {
                    key: s(&p["ratingKey"]),
                    title: s(&p["title"]),
                    count: p["leafCount"].as_u64().unwrap_or(0),
                    duration: p["duration"].as_u64().unwrap_or(0) / 1000,
                    smart: p["smart"].as_bool().unwrap_or(false),
                    art_url: if poster.is_empty() { s(&p["composite"]) } else { poster },
                    summary: s(&p["summary"]).trim().to_string(),
                    updated: p["updatedAt"].as_u64().unwrap_or(0),
                }
            })
            .collect();
        // (not when another server was picked meanwhile)
        if owner == self.playlists_owner() {
            self.keep_playlists(&KeptPlaylists { owner, list: list.clone() });
        }
        Ok(self.with_covers(list))
    }

    /// The playlists as they were last time, without asking Plex. None when this server's were never read.
    pub fn plex_playlists_kept(&self) -> Option<Vec<PlexPlaylist>> {
        self.kept_playlists().map(|k| self.with_covers(k.list))
    }

    fn with_covers(&self, mut list: Vec<PlexPlaylist>) -> Vec<PlexPlaylist> {
        let ctx = self.stream_ctx();
        for p in &mut list {
            p.art_url = photo_url(&ctx, &p.art_url, 300, false);
        }
        list
    }

    /// The server's id, which stays when its address changes.
    pub(crate) fn playlists_owner(&self) -> String {
        let p = self.settings().plex;
        if p.server_id.is_empty() { p.server_url.trim().trim_end_matches('/').to_string() } else { p.server_id }
    }

    fn kept_playlists(&self) -> Option<KeptPlaylists> {
        let owner = self.playlists_owner();
        let b = std::fs::read(self.data_dir.join(PLAYLISTS_FILE)).ok()?;
        serde_json::from_slice(&b).ok().filter(|k: &KeptPlaylists| !owner.is_empty() && k.owner == owner)
    }

    fn keep_playlists(&self, k: &KeptPlaylists) {
        if let Ok(json) = serde_json::to_vec(k) {
            let _ = util::write_atomic(&self.data_dir.join(PLAYLISTS_FILE), &json);
        }
    }

    pub fn plex_playlist_tracks(&self, key: &str) -> Result<Vec<PlexTrack>> {
        let items = self.plex_paged(&format!("/playlists/{key}/items"), &[])?;
        let ctx = self.stream_ctx();
        let lib_paths = self.library_path_set();
        Ok(items.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect())
    }

    // ---------- editing playlists (not smart ones: Plex fills those from their rules) ----------

    pub fn plex_playlist_remove(&self, key: &str, item_id: &str) -> Result<()> {
        self.plex_call(Method::DELETE, &format!("/playlists/{key}/items/{item_id}"), &[])?;
        Ok(())
    }

    /// Move a song to just after another one (`after`, by item id), or to the top.
    pub fn plex_playlist_move(&self, key: &str, item_id: &str, after: Option<&str>) -> Result<()> {
        let q: Vec<(&str, String)> = after.filter(|a| !a.is_empty()).map(|a| vec![("after", a.to_string())]).unwrap_or_default();
        self.plex_call(Method::PUT, &format!("/playlists/{key}/items/{item_id}/move"), &q)?;
        Ok(())
    }

    /// How Plex refers to a song when adding it to a playlist.
    fn track_uri(&self, track_key: &str) -> Result<String> {
        let mid = s(&self.plex_get("/", &[])?["MediaContainer"]["machineIdentifier"]);
        Ok(format!("server://{mid}/com.plexapp.plugins.library/library/metadata/{track_key}"))
    }

    /// Whether a song is in a playlist already.
    pub fn plex_playlist_has(&self, key: &str, track_key: &str) -> Result<bool> {
        Ok(self.plex_paged(&format!("/playlists/{key}/items"), &[])?.iter().any(|t| s(&t["ratingKey"]) == track_key))
    }

    /// Add a song to the end of a playlist.
    pub fn plex_playlist_add(&self, key: &str, track_key: &str) -> Result<()> {
        let uri = self.track_uri(track_key)?;
        self.plex_call(Method::PUT, &format!("/playlists/{key}/items"), &[("uri", uri)])?;
        Ok(())
    }

    /// Add songs to the end of a playlist, in this order, leaving out the ones it has already.
    /// Returns how many were added.
    pub fn plex_playlist_add_many(&self, key: &str, keys: &[String]) -> Result<usize> {
        let mut has: std::collections::HashSet<String> = self.plex_paged(&format!("/playlists/{key}/items"), &[])?.iter().map(|t| s(&t["ratingKey"])).collect();
        let new: Vec<String> = keys.iter().filter(|k| has.insert(k.to_string())).cloned().collect();
        self.playlist_append(key, &new)?;
        Ok(new.len())
    }

    /// Songs at the end of a playlist, a part at a time: a long list doesn't fit in one address. No
    /// song is twice in a part, as Plex would take it once.
    pub(crate) fn playlist_append(&self, key: &str, keys: &[String]) -> Result<()> {
        let mut parts: Vec<Vec<String>> = Vec::new();
        for k in keys {
            match parts.last_mut() {
                Some(p) if p.len() < 150 && !p.contains(k) => p.push(k.clone()),
                _ => parts.push(vec![k.clone()]),
            }
        }
        for p in parts {
            self.plex_call(Method::PUT, &format!("/playlists/{key}/items"), &[("uri", self.songs_uri(&p)?)])?;
        }
        Ok(())
    }

    /// Take several entries out of a playlist (Plex takes them one by one). Returns the ones that
    /// are out: fewer than asked when Plex stopped answering on the way.
    pub fn plex_playlist_remove_many(&self, key: &str, item_ids: &[String]) -> Result<Vec<String>> {
        // (an empty one would make this the address of the whole list)
        if item_ids.iter().any(|i| i.is_empty() || !i.bytes().all(|b| b.is_ascii_digit())) {
            bail!("Those songs can't be removed. Open the playlist again.");
        }
        let mut out = Vec::new();
        for id in item_ids {
            match self.plex_playlist_remove(key, id) {
                Ok(()) => out.push(id.clone()),
                Err(e) if out.is_empty() => return Err(e),
                Err(_) => break,
            }
        }
        Ok(out)
    }

    /// Put songs that were taken out back where they were (undo). They're added at the end, then
    /// each is moved to after the entry it followed, which can be one of the others put back.
    pub fn plex_playlist_put_back(&self, key: &str, songs: &[PlaylistEntry]) -> Result<()> {
        let path = format!("/playlists/{key}/items");
        let before: std::collections::HashSet<String> = self.plex_paged(&path, &[])?.iter().map(|t| s(&t["playlistItemID"])).collect();
        self.playlist_append(key, &songs.iter().map(|x| x.track_key.clone()).collect::<Vec<_>>())?;
        let mut new: Vec<(String, String)> = self
            .plex_paged(&path, &[])?
            .iter()
            .map(|t| (s(&t["ratingKey"]), s(&t["playlistItemID"])))
            .filter(|(_, id)| !before.contains(id))
            .collect();
        let mut now = std::collections::HashMap::new(); // the entry it was -> the one it is now
        for x in songs {
            let at = new.iter().position(|(k, _)| *k == x.track_key).context("Plex didn't add all the songs back")?;
            let id = new.remove(at).1;
            let after = x.after.as_ref().map(|a| now.get(a).unwrap_or(a).clone());
            self.plex_playlist_move(key, &id, after.as_deref())?;
            now.insert(x.item_id.clone(), id);
        }
        Ok(())
    }

    /// A new playlist holding one song. Returns the playlist's key.
    pub fn plex_playlist_new(&self, title: &str, track_key: &str) -> Result<String> {
        let title = title.trim();
        if title.is_empty() {
            bail!("Give the playlist a name.");
        }
        let uri = self.track_uri(track_key)?;
        let v = self.plex_call(
            Method::POST,
            "/playlists",
            &[("type", "audio".into()), ("title", title.to_string()), ("smart", "0".into()), ("uri", uri)],
        )?;
        Ok(s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]))
    }

    /// Songs that sound like this one, from Plex's sonic analysis, leaving out its own album.
    /// Empty when the server hasn't analysed the song (or has no sonic analysis).
    pub fn plex_related(&self, track_key: &str) -> Result<Vec<PlexTrack>> {
        let meta = self.plex_get(&format!("/library/metadata/{track_key}"), &[])?;
        let album = s(&meta["MediaContainer"]["Metadata"][0]["parentRatingKey"]);
        let mut q: Vec<(&str, String)> = vec![("limit", "30".into()), ("maxDistance", "0.35".into())];
        if !album.is_empty() {
            q.push(("excludeParentID", album));
        }
        let v = self.plex_get(&format!("/library/metadata/{track_key}/nearest"), &q)?;
        let items = v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default();
        let ctx = self.stream_ctx();
        let lib_paths = self.library_path_set();
        Ok(items.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect())
    }

    /// Guest DJ: a song to slip in after `key`, chosen the way the DJ `mode` likes (see `DJ_MODES`
    /// in the UI). `next_key` is the song queued after it (for "bridge"); songs in `avoid` (played
    /// lately or already queued) aren't picked, nor songs rated under 2½ stars. None when the DJ
    /// finds nothing suitable (e.g. the server hasn't run sonic analysis).
    pub fn plex_dj_pick(&self, mode: &str, key: &str, next_key: Option<&str>, avoid: &[String]) -> Result<Option<PlexTrack>> {
        let sec = self.section_key()?;
        let meta = self.plex_get(&format!("/library/metadata/{key}"), &[])?;
        let seed = meta["MediaContainer"]["Metadata"][0].clone();
        let artist = s(&seed["grandparentRatingKey"]);
        let album = s(&seed["parentRatingKey"]);
        let year = seed["parentYear"].as_u64().unwrap_or(0);
        let title = s(&seed["title"]).to_lowercase();
        let avoid: std::collections::HashSet<&str> = avoid.iter().map(String::as_str).collect();
        let rating = |t: &Value| t["userRating"].as_f64().unwrap_or(0.0);
        // Songs the DJ may play: not this one (or another version of it by the same artist), not
        // one in `avoid`, and nothing rated low.
        let ok = |t: &Value| {
            let k = s(&t["ratingKey"]);
            let r = rating(t);
            !k.is_empty()
                && k != key
                && !avoid.contains(k.as_str())
                && !(r > 0.0 && r < 5.0)
                && !(s(&t["grandparentRatingKey"]) == artist && s(&t["title"]).to_lowercase() == title)
        };
        let nearest = |limit: u32, max: f64| -> Vec<Value> {
            let mut q: Vec<(&str, String)> = vec![("limit", limit.to_string()), ("maxDistance", max.to_string())];
            if !album.is_empty() {
                q.push(("excludeParentID", album.clone()));
            }
            self.plex_get(&format!("/library/metadata/{key}/nearest"), &q)
                .map(|v| v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default())
                .unwrap_or_default()
        };
        let random_from = |q: &[(&str, String)]| -> Vec<Value> {
            let mut q = q.to_vec();
            q.extend([("type", "10".to_string()), ("sort", "random".into()), ("X-Plex-Container-Start", "0".into()), ("X-Plex-Container-Size", "40".into())]);
            self.plex_get(&format!("/library/sections/{sec}/all"), &q)
                .map(|v| v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default())
                .unwrap_or_default()
        };
        // One of the first `n` (the closest-sounding, for sonic lists), at random so the DJ doesn't
        // always answer a song with the same one.
        let one_of = |list: Vec<&Value>, n: usize| -> Option<Value> {
            if list.is_empty() {
                return None;
            }
            let i = (getrandom::u64().unwrap_or(0) as usize) % list.len().min(n.max(1));
            Some(list[i].clone())
        };
        let half_year = 183 * 24 * 3600;
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs());
        let not_lately = |t: &Value| t["lastViewedAt"].as_u64().map_or(true, |at| at + half_year < now);
        let pick = match mode {
            // The song that sounds most like this one.
            "twin" => one_of(nearest(30, 0.35).iter().filter(|t| ok(t)).collect(), 3),
            // A song that sounds halfway between this one and the next, from Plex's sonic path
            // between them; with nothing queued next, the closest-sounding song.
            "bridge" => {
                let path = next_key
                    .filter(|n| *n != key)
                    .and_then(|n| self.plex_get(&format!("/library/sections/{sec}/computePath"), &[("startID", key.to_string()), ("endID", n.to_string())]).ok())
                    .map(|v| v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default())
                    .unwrap_or_default();
                let inner: Vec<&Value> = path.iter().filter(|t| ok(t) && Some(s(&t["ratingKey"]).as_str()) != next_key).collect();
                if inner.is_empty() {
                    one_of(nearest(30, 0.35).iter().filter(|t| ok(t)).collect(), 3)
                } else {
                    Some(inner[inner.len() / 2].clone())
                }
            }
            // A song from the same few years that sounds like this one; else any from those years.
            "era" if year > 0 => {
                let near = nearest(120, 0.5);
                let close: Vec<&Value> = near.iter().filter(|t| ok(t) && t["parentYear"].as_u64().map_or(false, |y| y.abs_diff(year) <= 3)).collect();
                one_of(close, 5).or_else(|| {
                    // Plex's filters: "album.year>>=1999" is "after 1999" (the query string encodes the >>).
                    let any = random_from(&[("album.year>>", year.saturating_sub(4).to_string()), ("album.year<<", (year + 4).to_string())]);
                    one_of(any.iter().filter(|t| ok(t)).collect(), 40)
                })
            }
            "era" => one_of(nearest(30, 0.35).iter().filter(|t| ok(t)).collect(), 3),
            // Another song by this artist, from another album if there is one; for an artist with
            // no other songs, the closest-sounding song.
            "artist" => {
                let all = self.plex_get(&format!("/library/metadata/{artist}/allLeaves"), &[]).map(|v| v["MediaContainer"]["Metadata"].as_array().cloned().unwrap_or_default()).unwrap_or_default();
                let others: Vec<&Value> = all.iter().filter(|t| ok(t) && s(&t["parentRatingKey"]) != album).collect();
                if !others.is_empty() {
                    one_of(others, usize::MAX)
                } else {
                    one_of(all.iter().filter(|t| ok(t)).collect(), usize::MAX).or_else(|| one_of(nearest(30, 0.35).iter().filter(|t| ok(t)).collect(), 3))
                }
            }
            // One of your 4-star-and-up songs that sounds like this one; else any of them.
            "favorites" => {
                let near = nearest(150, 0.6);
                one_of(near.iter().filter(|t| ok(t) && rating(t) >= 8.0).collect(), 5)
                    .or_else(|| one_of(random_from(&[("userRating>>", "7".to_string())]).iter().filter(|t| ok(t)).collect(), 40))
            }
            // A song you rated well (3½ stars up) but haven't played for six months, preferring
            // ones that sound like this one.
            "rediscover" => {
                let near = nearest(150, 0.6);
                one_of(near.iter().filter(|t| ok(t) && rating(t) >= 7.0 && not_lately(t)).collect(), 5).or_else(|| {
                    let any = random_from(&[("userRating>>", "6".to_string()), ("lastViewedAt<<", "-183d".to_string())]);
                    one_of(any.iter().filter(|t| ok(t) && not_lately(t)).collect(), 40)
                })
            }
            _ => bail!("Unknown DJ: {mode}"),
        };
        let Some(t) = pick else { return Ok(None) };
        // Sonic lists leave out the media details a song needs to play: fetch it in full.
        let full = self.plex_get(&format!("/library/metadata/{}", s(&t["ratingKey"])), &[])?;
        let full = full["MediaContainer"]["Metadata"][0].clone();
        let t = if full.is_object() { full } else { t };
        let track = self.to_track(&t, &self.stream_ctx(), &self.library_path_set());
        Ok(if track.stream_url.is_empty() && track.transcode_url.is_empty() { None } else { Some(track) })
    }

    /// Put a removed song back where it was (undo): Plex adds it at the end, then it's moved after
    /// `after` (or to the top). Returns its new item id.
    pub fn plex_playlist_restore(&self, key: &str, track_key: &str, after: Option<&str>) -> Result<String> {
        let uri = self.track_uri(track_key)?;
        self.plex_call(Method::PUT, &format!("/playlists/{key}/items"), &[("uri", uri)])?;
        let items = self.plex_paged(&format!("/playlists/{key}/items"), &[])?;
        let item_id = items
            .iter()
            .rev()
            .find(|t| s(&t["ratingKey"]) == track_key)
            .map(|t| s(&t["playlistItemID"]))
            .context("Plex didn't add the song back")?;
        self.plex_playlist_move(key, &item_id, after)?;
        Ok(item_id)
    }

    /// Deletes a playlist from Plex, for good (its songs stay in the library). One of the user's own
    /// goes through plex_playlist_bin, so that it can come back.
    pub fn plex_playlist_delete(&self, key: &str) -> Result<()> {
        // Only ever one playlist: a key that isn't one would make another address of this.
        if key.is_empty() || !key.bytes().all(|b| b.is_ascii_digit()) {
            bail!("That isn't a Plex playlist.");
        }
        self.plex_call(Method::DELETE, &format!("/playlists/{key}"), &[])?;
        if let Some(mut k) = self.kept_playlists() {
            k.list.retain(|p| p.key != key);
            self.keep_playlists(&k);
        }
        Ok(())
    }

    pub fn plex_playlist_rename(&self, key: &str, title: &str) -> Result<()> {
        let title = title.trim();
        if title.is_empty() {
            bail!("Give the playlist a name.");
        }
        self.plex_call(Method::PUT, &format!("/playlists/{key}"), &[("title", title.to_string())])?;
        Ok(())
    }

    /// A playlist's description (empty: none).
    pub fn plex_playlist_summary(&self, key: &str, summary: &str) -> Result<()> {
        self.plex_call(Method::PUT, &format!("/playlists/{key}"), &[("summary", summary.trim().to_string())])?;
        Ok(())
    }

    /// New cover for a playlist from an image file (any size or format; sent as a JPEG).
    pub fn plex_playlist_cover(&self, key: &str, image_path: &str) -> Result<()> {
        let bytes = std::fs::read(image_path).with_context(|| format!("Couldn't read {image_path}"))?;
        let jpeg = crate::art::fit_jpeg(&bytes, 1500, 92)?;
        self.plex_upload_poster(key, &jpeg)
    }

    /// The same from the image itself, as base64 (Android: the page picks it, with no file path).
    pub fn plex_playlist_cover_data(&self, key: &str, b64: &str) -> Result<()> {
        use base64::Engine;
        let b64 = b64.rsplit_once(',').map_or(b64, |(_, d)| d); // a data: URL's head, if it has one
        let bytes = base64::engine::general_purpose::STANDARD.decode(b64.trim()).context("That image couldn't be read.")?;
        let jpeg = crate::art::fit_jpeg(&bytes, 1500, 92).context("That image couldn't be read. Try a JPEG or PNG.")?;
        self.plex_upload_poster(key, &jpeg)
    }

    pub(crate) fn stream_ctx(&self) -> StreamCtx {
        let st = self.settings();
        StreamCtx {
            base: st.plex.server_url.trim().trim_end_matches('/').to_string(),
            token: st.plex_server_token().to_string(),
            client_id: self.session_client_id(),
        }
    }

    /// The device that plays here, as Plex knows it: in songs' stream addresses and the Now
    /// Playing reports (nowplaying.rs). It's the remote-control player's id (made now if need be,
    /// then kept), so Home Assistant and other controllers match the playing session to the player
    /// they can control.
    pub(crate) fn session_client_id(&self) -> String {
        self.player_client_id().unwrap_or_else(|_| self.settings().plex.client_id)
    }

    pub(crate) fn library_path_set(&self) -> std::collections::HashSet<String> {
        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        lib.tracks.iter().map(|t| util::path_key(&t.path)).collect()
    }

    pub(crate) fn to_track(&self, t: &Value, ctx: &StreamCtx, lib_paths: &std::collections::HashSet<String>) -> PlexTrack {
        let media = &t["Media"][0];
        let part = &media["Part"][0];
        let stream = part["Stream"]
            .as_array()
            .and_then(|a| a.iter().find(|x| x["streamType"].as_u64() == Some(2)))
            .cloned()
            .unwrap_or(Value::Null);
        let sp = track_file(t);
        let lp = self.plex_to_local(&sp);
        let rk = s(&t["ratingKey"]);
        let part_key = s(&part["key"]);
        let thumb = {
            let a = s(&t["thumb"]);
            if a.is_empty() { s(&t["parentThumb"]) } else { a }
        };
        let artist = {
            let a = s(&t["originalTitle"]);
            if a.is_empty() { s(&t["grandparentTitle"]) } else { a }
        };
        PlexTrack {
            title: s(&t["title"]),
            artist,
            album: s(&t["parentTitle"]),
            track: t["index"].as_u64().unwrap_or(0),
            disc: t["parentIndex"].as_u64().unwrap_or(0),
            duration: t["duration"].as_u64().unwrap_or(0) / 1000,
            in_library: lib_paths.contains(&util::path_key(&lp)),
            codec: s(&media["audioCodec"]).to_lowercase(),
            sample_rate: stream["samplingRate"].as_u64().unwrap_or(0),
            bit_depth: stream["bitDepth"].as_u64().unwrap_or(0),
            bitrate: media["bitrate"].as_u64().unwrap_or(0),
            channels: media["audioChannels"].as_u64().or_else(|| stream["channels"].as_u64()).unwrap_or(0),
            album_key: s(&t["parentRatingKey"]),
            liked: t["userRating"].as_f64().map_or(false, |r| r >= 9.0),
            rating: t["userRating"].as_f64().unwrap_or(0.0).clamp(0.0, 10.0),
            stream_url: if part_key.is_empty() {
                String::new()
            } else {
                // The client id ties the stream to Plexora's Now Playing reports (nowplaying.rs),
                // so the server's Dashboard can stop it. (The token stays last: offline.rs swaps it.)
                url_with(
                    &ctx.base,
                    &part_key,
                    &[("X-Plex-Client-Identifier", ctx.client_id.clone()), ("X-Plex-Product", PRODUCT.into()), ("X-Plex-Token", ctx.token.clone())],
                )
            },
            transcode_url: url_with(
                &ctx.base,
                "/music/:/transcode/universal/start.mp3",
                &[
                    ("path", format!("/library/metadata/{rk}")),
                    ("mediaIndex", "0".into()),
                    ("partIndex", "0".into()),
                    ("protocol", "http".into()),
                    ("directPlay", "0".into()),
                    ("directStream", "0".into()),
                    ("musicBitrate", "320".into()),
                    ("X-Plex-Client-Identifier", ctx.client_id.clone()),
                    ("X-Plex-Product", PRODUCT.into()),
                    ("X-Plex-Platform", "Chrome".into()),
                    ("X-Plex-Token", ctx.token.clone()),
                ],
            ),
            art_url: photo_url(ctx, &thumb, 300, false),
            art_hd_url: photo_url(ctx, &thumb, 2000, true),
            item_id: s(&t["playlistItemID"]),
            queue_item_id: s(&t["playQueueItemID"]),
            key: rk,
            server_path: sp,
            local_path: lp,
        }
    }

    /// The other copies of a song whose file is gone: more files Plex keeps under the same song,
    /// then the same recording elsewhere in the library (title, artist and length alike). Each has
    /// the song's own key, with the copy's links and format.
    pub(crate) fn plex_other_copies(&self, t: &PlexTrack) -> Vec<PlexTrack> {
        let ctx = self.stream_ctx();
        let none = std::collections::HashSet::new();
        // An item's files, as songs (from the `skip`th on).
        let files = |item: &Value, skip: usize| -> Vec<PlexTrack> {
            let all = item["Media"].as_array().cloned().unwrap_or_default();
            (skip..all.len())
                .map(|i| {
                    let mut one = item.clone();
                    one["Media"] = Value::Array(vec![all[i].clone()]);
                    let mut c = self.to_track(&one, &ctx, &none);
                    c.transcode_url = c.transcode_url.replace("mediaIndex=0", &format!("mediaIndex={i}"));
                    c.key = t.key.clone();
                    c
                })
                .collect()
        };
        let mut out = Vec::new();
        if let Ok(v) = self.plex_get(&format!("/library/metadata/{}", t.key), &[]) {
            out.extend(files(&v["MediaContainer"]["Metadata"][0], 1));
        }
        let same = |a: &str, b: &str| !a.trim().is_empty() && a.trim().to_lowercase() == b.trim().to_lowercase();
        let found = self
            .section_key()
            .and_then(|k| self.plex_paged(&format!("/library/sections/{k}/all"), &[("type", "10".into()), ("title", t.title.clone())]))
            .unwrap_or_default();
        for item in found.iter().filter(|x| s(&x["ratingKey"]) != t.key) {
            let length = item["duration"].as_u64().unwrap_or(0) / 1000;
            let artist = same(&s(&item["originalTitle"]), &t.artist) || same(&s(&item["grandparentTitle"]), &t.artist);
            if artist && same(&s(&item["title"]), &t.title) && length > 0 && length.abs_diff(t.duration) <= 3 {
                out.extend(files(item, 0));
            }
        }
        out
    }

    /// The Plex version of a library album, ready to play. Found by its folder (where Plex's tracks
    /// live), which works even when Plex's album title differs from the tags; the old search by
    /// title and file paths is the fallback.
    pub fn plex_album_tracks(&self, album_id: &str) -> Result<Vec<PlexTrack>> {
        // An album from the library browsed in Plex (plexlib.rs): it's already Plex's.
        if let Some(rk) = album_id.strip_prefix(crate::plexlib::PREFIX) {
            return self.plex_album_children(rk);
        }
        let key = self.section_key()?;
        let (title, artist, paths, dir) = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            let a = lib.album(album_id).context("Album not found. Try rescanning the library.")?;
            let paths: Vec<String> = lib.album_tracks(album_id).into_iter().map(|t| t.path).collect();
            (a.album.clone(), a.artist.clone(), paths, lib.dir_path(norm_id(album_id)))
        };
        let children = |k: &str| self.plex_paged(&format!("/library/metadata/{k}/children"), &[]).ok().filter(|v| !v.is_empty());
        if let Some(k) = self.plex_album_for_dir(&dir)? {
            let mut kids = children(&k);
            if kids.is_none() {
                // That album is gone (Plex rescanned and renumbered it): look the folder up again.
                self.forget_plex_folders();
                kids = self.plex_album_for_dir(&dir)?.filter(|k2| *k2 != k).and_then(|k2| children(&k2));
            }
            if let Some(kids) = kids {
                let ctx = self.stream_ctx();
                let lib_paths = self.library_path_set();
                return Ok(kids.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect());
            }
        }
        let wanted: std::collections::HashSet<String> =
            paths.iter().filter_map(|p| self.local_to_plex(p)).map(|p| util::path_key(&p)).collect();
        let found = self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "9".into()), ("title", title.clone())])?;
        let ctx = self.stream_ctx();
        let lib_paths = self.library_path_set();
        let mut fallback: Option<Vec<Value>> = None;
        for alb in &found {
            let ak = s(&alb["ratingKey"]);
            let kids = self.plex_paged(&format!("/library/metadata/{ak}/children"), &[])?;
            if kids.iter().any(|t| wanted.contains(&util::path_key(&track_file(t)))) {
                return Ok(kids.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect());
            }
            if fallback.is_none() && s(&alb["parentTitle"]).eq_ignore_ascii_case(&artist) {
                fallback = Some(kids);
            }
        }
        match fallback {
            Some(kids) => Ok(kids.iter().map(|t| self.to_track(t, &ctx, &lib_paths)).collect()),
            None => bail!("Plex doesn't have \"{title}\" yet, or the path mapping on the Plex page is off. Try a Plex scan."),
        }
    }

    /// Plex's loudness analysis of a song: its start and end ("startRamp", "endRamp"), which shape
    /// sweet fades, and its song and album levels, for volume levelling (see player/level.rs).
    /// None if the song hasn't been analysed (or Plex can't be reached).
    pub fn plex_loudness(&self, key: &str) -> Option<crate::player::level::Loudness> {
        let v = self.plex_get(&format!("/library/metadata/{key}"), &[("includeLoudnessRamps", "1".into())]).ok()?;
        loudness_of(&v)
    }

    // ---------- Plexora as a player that Plexamp can control (see remote.rs) ----------
    //
    // Plexamp lists the players registered on the Plex account (plex.tv) with an address on the
    // home network. Plexora's player is a device of its own on the account ("Plexora",
    // providing "player"), approved once by the user on Plex's page, like signing in.

    fn player_headers(&self, rb: RequestBuilder, token: &str, pcid: &str) -> RequestBuilder {
        let rb = rb
            .header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", pcid)
            .header("X-Plex-Product", PRODUCT)
            .header("X-Plex-Version", version())
            .header("X-Plex-Platform", "Windows")
            .header("X-Plex-Device", "Windows")
            .header("X-Plex-Device-Name", name_header(&self.device_name()))
            .header("X-Plex-Model", "standalone")
            .header("X-Plex-Provides", PLAYER_PROVIDES);
        if token.is_empty() {
            rb
        } else {
            rb.header("X-Plex-Token", token)
        }
    }

    /// The player's own client id (made on first use, then kept).
    pub fn player_client_id(&self) -> Result<String> {
        let id = self.settings().plex.player_client_id;
        if !id.is_empty() {
            return Ok(id);
        }
        let id = util::new_id();
        self.update_settings(|s| s.plex.player_client_id = id.clone())?;
        Ok(id)
    }

    /// Starts setting Plexora up as a player: opens Plex's page to approve it (as when signing
    /// in). Then poll `remote_link_check`.
    pub fn remote_link_start(&self) -> Result<PlexPin> {
        if self.settings().plex.token.is_empty() {
            bail!("Sign in to Plex first (Plex page).");
        }
        let pcid = self.player_client_id()?;
        let rb = self.http.post("https://plex.tv/api/v2/pins").query(&[("strong", "true")]);
        let v: Value = self
            .player_headers(rb, "", &pcid)
            .send()
            .context("Couldn't reach plex.tv")?
            .error_for_status()?
            .json()?;
        let id = v["id"].as_u64().context("plex.tv didn't return a PIN")?;
        let code = s(&v["code"]);
        let url = format!(
            "https://app.plex.tv/auth#?clientID={pcid}&code={code}&context%5Bdevice%5D%5Bproduct%5D={p}&context%5Bdevice%5D%5BdeviceName%5D={n}&context%5Bdevice%5D%5Bplatform%5D=Windows",
            p = pct(PRODUCT),
            n = pct(&self.device_name())
        );
        let _ = util::open_url(&url);
        Ok(PlexPin { id, code, url })
    }

    /// True once the user has approved the player (its sign-in is then saved).
    pub fn remote_link_check(&self, id: u64) -> Result<bool> {
        let pcid = self.player_client_id()?;
        let rb = self.http.get(format!("https://plex.tv/api/v2/pins/{id}"));
        let v: Value = self.player_headers(rb, "", &pcid).send()?.error_for_status()?.json()?;
        let token = v["authToken"].as_str().unwrap_or("").to_string();
        if token.is_empty() {
            return Ok(false);
        }
        self.update_settings(|s| s.plex.player_token = token)?;
        Ok(true)
    }

    /// The player's device id on plex.tv.
    fn player_device_id(&self, token: &str, pcid: &str) -> Result<String> {
        let rb = self.http.get("https://plex.tv/devices.xml");
        let resp = self.player_headers(rb, token, pcid).header("Accept", "application/xml").send().context("Couldn't reach plex.tv")?;
        if resp.status().as_u16() == 401 {
            bail!("plex.tv no longer accepts Plexora's player. Set it up again in Settings.");
        }
        let xml = resp.error_for_status()?.text()?;
        for d in xml.split("<Device ").skip(1) {
            let head = d.split('>').next().unwrap_or("");
            if xml_attr(head, "clientIdentifier") == pcid {
                let id = xml_attr(head, "id");
                if !id.is_empty() {
                    return Ok(id);
                }
            }
        }
        bail!("Plexora's player isn't on your Plex account any more. Set it up again in Settings.")
    }

    /// Tells plex.tv where on the home network the player answers (Plexamp finds it there), and
    /// what it's called now.
    pub fn remote_publish(&self, uri: &str) -> Result<()> {
        let st = self.settings();
        let (pcid, token) = (st.plex.player_client_id, st.plex.player_token);
        if token.is_empty() {
            bail!("Plexora isn't set up as a player yet.");
        }
        let id = self.player_device_id(&token, &pcid)?;
        let url = format!("https://plex.tv/devices/{id}?Connection%5B%5D%5Buri%5D={}&name={}", pct(uri), pct(&self.device_name()));
        let resp = self.player_headers(self.http.put(&url), &token, &pcid).send().context("Couldn't reach plex.tv")?;
        if !resp.status().is_success() {
            bail!("plex.tv answered {} when given Plexora's address", resp.status());
        }
        Ok(())
    }

    /// Takes Plexora's player off the Plex account (best effort) and forgets it.
    pub fn remote_unlink(&self) -> Result<()> {
        let st = self.settings();
        let (pcid, token) = (st.plex.player_client_id, st.plex.player_token);
        if !token.is_empty() {
            if let Ok(id) = self.player_device_id(&token, &pcid) {
                let _ = self.player_headers(self.http.delete(format!("https://plex.tv/devices/{id}.xml")), &token, &pcid).send();
            }
        }
        // (The id stays: it's also the device in songs' stream addresses, see session_client_id.)
        self.update_settings(|s| s.plex.player_token.clear())?;
        Ok(())
    }

    /// The server's machineIdentifier (controllers name the server with it).
    pub fn plex_machine_id(&self) -> Result<String> {
        let v = self.plex_get("/identity", &[])?;
        Ok(s(&v["MediaContainer"]["machineIdentifier"]))
    }

    fn play_queue_from(&self, v: &Value) -> Result<PlexPlayQueue> {
        let mc = &v["MediaContainer"];
        let items = mc["Metadata"].as_array().cloned().unwrap_or_default();
        if items.is_empty() {
            bail!("That play queue is empty.");
        }
        let ctx = self.stream_ctx();
        let lib = self.library_path_set();
        let tracks: Vec<PlexTrack> = items.iter().map(|t| self.to_track(t, &ctx, &lib)).collect();
        let sel = s(&mc["playQueueSelectedItemID"]);
        let selected = tracks.iter().position(|t| !sel.is_empty() && t.queue_item_id == sel).unwrap_or(0);
        let shuffled = mc["playQueueShuffled"].as_bool().unwrap_or(false) || mc["playQueueShuffled"].as_u64() == Some(1);
        Ok(PlexPlayQueue { id: s(&mc["playQueueID"]), version: mc["playQueueVersion"].as_u64().unwrap_or(1), shuffled, selected, tracks })
    }

    /// A play queue on the server (`/playQueues/123`), taken over by Plexora.
    pub fn plex_play_queue(&self, id: &str) -> Result<PlexPlayQueue> {
        let v = self.plex_get(&format!("/playQueues/{id}"), &[("own", "1".into()), ("window", "200".into())])?;
        self.play_queue_from(&v)
    }

    /// A new play queue from a Plex item URI (a controller's createPlayQueue).
    pub fn plex_create_play_queue(&self, uri: &str, shuffle: bool) -> Result<PlexPlayQueue> {
        let q = [("type", "audio".to_string()), ("uri", uri.to_string()), ("shuffle", u8::from(shuffle).to_string()), ("continuous", "0".into())];
        let v = self.plex_call(Method::POST, "/playQueues", &q)?;
        self.play_queue_from(&v)
    }

    // ---------- play queues Plexora hands to another player (casting, see cast.rs) ----------

    /// The play queue with up to `window` songs around the one playing.
    pub fn plex_play_queue_window(&self, id: &str, window: u32) -> Result<PlexPlayQueue> {
        let v = self.plex_get(&format!("/playQueues/{id}"), &[("own", "1".into()), ("window", window.to_string())])?;
        self.play_queue_from(&v)
    }

    /// The URI naming these songs (Plex rating keys) on this server, in this order.
    fn songs_uri(&self, keys: &[String]) -> Result<String> {
        if keys.is_empty() || !keys.iter().all(|k| !k.is_empty() && k.bytes().all(|b| b.is_ascii_digit())) {
            bail!("Only songs from your Plex library can be played there.");
        }
        let mid = self.plex_machine_id()?;
        Ok(format!("server://{mid}/com.plexapp.plugins.library/library/metadata/{}", keys.join(",")))
    }

    /// A new play queue of these songs, starting at `keys[start]`.
    pub fn plex_queue_songs(&self, keys: &[String], start: usize, shuffle: bool, repeat: u8) -> Result<PlexPlayQueue> {
        let uri = self.songs_uri(keys)?;
        let first = keys.get(start).or(keys.first()).cloned().unwrap_or_default();
        let q = [
            ("type", "audio".to_string()),
            ("uri", uri),
            ("key", format!("/library/metadata/{first}")),
            ("shuffle", u8::from(shuffle).to_string()),
            ("repeat", repeat.min(2).to_string()),
            ("continuous", "0".into()),
            ("includeChapters", "0".into()),
            ("includeRelated", "0".into()),
            ("own", "1".into()),
        ];
        let v = self.plex_call(Method::POST, "/playQueues", &q)?;
        let id = s(&v["MediaContainer"]["playQueueID"]);
        if id.is_empty() {
            bail!("Plex didn't make a play queue of those songs.");
        }
        self.plex_play_queue_window(&id, CAST_WINDOW)
    }

    /// Adds songs to the end of a play queue, or (with `after`, a playQueueItemID) right after
    /// that song, in order.
    pub fn plex_queue_add(&self, id: &str, keys: &[String], after: Option<&str>) -> Result<PlexPlayQueue> {
        let uri = self.songs_uri(keys)?;
        self.plex_call(Method::PUT, &format!("/playQueues/{id}"), &[("uri", uri), ("next", "0".into())])?;
        if let Some(mut prev) = after.filter(|a| !a.is_empty()).map(str::to_string) {
            let pq = self.plex_play_queue_window(id, CAST_WINDOW)?;
            let added: Vec<String> = pq.tracks.iter().rev().take(keys.len()).rev().map(|t| t.queue_item_id.clone()).collect();
            for item in added.into_iter().filter(|i| !i.is_empty()) {
                self.plex_call(Method::PUT, &format!("/playQueues/{id}/items/{item}/move"), &[("after", prev.clone())])?;
                prev = item;
            }
        }
        self.plex_play_queue_window(id, CAST_WINDOW)
    }

    /// Takes one song (its playQueueItemID) out of a play queue.
    pub fn plex_queue_remove(&self, id: &str, item: &str) -> Result<PlexPlayQueue> {
        self.plex_call(Method::DELETE, &format!("/playQueues/{id}/items/{item}"), &[])?;
        self.plex_play_queue_window(id, CAST_WINDOW)
    }

    /// One song by its Plex key (`/library/metadata/123`).
    pub fn plex_track(&self, key: &str) -> Result<PlexTrack> {
        if !key.starts_with("/library/metadata/") {
            bail!("Not a song: {key}");
        }
        let v = self.plex_get(key, &[])?;
        let t = v["MediaContainer"]["Metadata"].as_array().and_then(|a| a.first()).cloned().context("Plex doesn't have that song.")?;
        Ok(self.to_track(&t, &self.stream_ctx(), &self.library_path_set()))
    }

    /// Count a play in Plex (called near the end of a track).
    pub fn plex_scrobble(&self, key: &str) -> Result<()> {
        self.plex_get("/:/scrobble", &[("key", key.to_string()), ("identifier", "com.plexapp.plugins.library".into())])?;
        Ok(())
    }

    /// Rate a track: 1 to 10 in half stars (10 is 5 stars, and what Like sets); 0 clears it.
    pub fn plex_rate(&self, key: &str, rating: f64) -> Result<()> {
        let r = rating.round().clamp(0.0, 10.0) as i64;
        self.plex_call(
            Method::PUT,
            "/:/rate",
            &[
                ("key", key.to_string()),
                ("identifier", "com.plexapp.plugins.library".into()),
                ("rating", if r == 0 { "-1".to_string() } else { r.to_string() }),
            ],
        )?;
        Ok(())
    }

    /// Every song's Plex key and star rating, by the song's local file (path key), for showing
    /// and changing ratings in the library's track list.
    pub fn plex_ratings(&self) -> Result<std::collections::HashMap<String, TrackRating>> {
        let key = self.section_key()?;
        let tracks = self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "10".into())])?;
        let mut map = std::collections::HashMap::new();
        for t in &tracks {
            let file = track_file(t);
            if file.is_empty() {
                continue;
            }
            let rating = t["userRating"].as_f64().unwrap_or(0.0).clamp(0.0, 10.0);
            map.insert(util::path_key(&self.plex_to_local(&file)), TrackRating { key: s(&t["ratingKey"]), rating });
        }
        Ok(map)
    }

    pub fn plex_missing_art(&self) -> Result<Vec<PlexAlbum>> {
        let key = self.section_key()?;
        let albums = self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "9".into())])?;
        Ok(albums
            .iter()
            .filter(|a| s(&a["thumb"]).is_empty())
            .map(|a| PlexAlbum {
                key: s(&a["ratingKey"]),
                title: s(&a["title"]),
                artist: s(&a["parentTitle"]),
                year: a["year"].as_u64().unwrap_or(0),
            })
            .collect())
    }

    /// Plex's album for each local album folder (path key of the folder -> album ratingKey), worked
    /// out from where Plex's tracks live, through the path mapping on the Plex page.
    pub fn plex_albums_by_folder(&self) -> Result<std::collections::HashMap<String, String>> {
        let map: std::collections::HashMap<String, String> =
            self.plex_album_keys_by_folder()?.into_iter().filter_map(|(dir, keys)| Some((dir, keys.into_iter().next()?))).collect();
        *util::lock(&self.plex_folders) = Some((Instant::now(), map.clone()));
        Ok(map)
    }

    /// Every Plex album holding each local album folder's songs: usually one, but Plex splits an
    /// album in two when its songs disagree (on the album artist, say), and each half has its own
    /// cover.
    pub fn plex_album_keys_by_folder(&self) -> Result<std::collections::HashMap<String, Vec<String>>> {
        let key = self.section_key()?;
        let tracks = self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "10".into())])?;
        Ok(self.albums_by_folder(&tracks))
    }

    fn albums_by_folder(&self, tracks: &[Value]) -> std::collections::HashMap<String, Vec<String>> {
        let mut map: std::collections::HashMap<String, Vec<String>> = std::collections::HashMap::new();
        for t in tracks {
            let (file, album) = (track_file(t), s(&t["parentRatingKey"]));
            if file.is_empty() || album.is_empty() {
                continue;
            }
            if let Some(dir) = Path::new(&self.plex_to_local(&file)).parent() {
                let keys = map.entry(util::path_key(&dir.to_string_lossy())).or_default();
                if !keys.contains(&album) {
                    keys.push(album);
                }
            }
        }
        map
    }

    /// The Plex album holding a local album folder, from the cached folder map. The map is worked
    /// out again when it doesn't know the folder and is over a minute old (new albums after a scan).
    pub(crate) fn plex_album_for_dir(&self, dir: &Path) -> Result<Option<String>> {
        let key = util::path_key(&dir.to_string_lossy());
        if let Some((at, map)) = util::lock(&self.plex_folders).as_ref() {
            if let Some(album) = map.get(&key) {
                return Ok(Some(album.clone()));
            }
            if at.elapsed() < Duration::from_secs(60) {
                return Ok(None);
            }
        }
        Ok(self.plex_albums_by_folder()?.get(&key).cloned())
    }

    /// The Plex album for each local album folder among the songs Plex added last: a light way to
    /// find albums just imported, without listing the whole library.
    pub fn plex_recent_albums_by_folder(&self) -> Result<std::collections::HashMap<String, Vec<String>>> {
        let key = self.section_key()?;
        let v = self.plex_get(
            &format!("/library/sections/{key}/all"),
            &[("type", "10".into()), ("sort", "addedAt:desc".into()), ("X-Plex-Container-Start", "0".into()), ("X-Plex-Container-Size", "400".into())],
        )?;
        Ok(self.albums_by_folder(v["MediaContainer"]["Metadata"].as_array().map_or(&[][..], |a| a.as_slice())))
    }

    /// The address of an album's cover in Plex (None when it has none).
    pub fn plex_album_thumb(&self, rating_key: &str) -> Result<Option<String>> {
        let v = self.plex_get(&format!("/library/metadata/{rating_key}"), &[])?;
        Ok(Some(s(&v["MediaContainer"]["Metadata"][0]["thumb"])).filter(|t| !t.is_empty()))
    }

    /// Keep an album's cover as it is when Plex refreshes the album's details (it would take the
    /// small folder.jpg again). Plex still lets you pick another one yourself.
    pub fn plex_lock_poster(&self, rating_key: &str) -> Result<()> {
        self.plex_lock_art(rating_key, "9")
    }

    /// The same for an album ("9") or an artist's photo ("8").
    pub(crate) fn plex_lock_art(&self, rating_key: &str, kind: &str) -> Result<()> {
        let key = self.section_key()?;
        self.plex_call(
            Method::PUT,
            &format!("/library/sections/{key}/all"),
            &[("type", kind.to_string()), ("id", rating_key.to_string()), ("thumb.locked", "1".into())],
        )?;
        Ok(())
    }

    /// Each album's cover in Plex, by the album's key: the address of the image Plex keeps.
    pub fn plex_album_thumbs(&self) -> Result<std::collections::HashMap<String, String>> {
        let key = self.section_key()?;
        let albums = self.plex_paged(&format!("/library/sections/{key}/all"), &[("type", "9".into())])?;
        Ok(albums.iter().map(|a| (s(&a["ratingKey"]), s(&a["thumb"]))).filter(|(k, t)| !k.is_empty() && !t.is_empty()).collect())
    }

    fn forget_plex_folders(&self) {
        *util::lock(&self.plex_folders) = None;
    }

    /// Give an album a new poster in Plex, selected right away. Used for sharper covers: when an
    /// album folder has both cover.jpg and folder.jpg, Plex picks the small folder.jpg by itself.
    pub fn plex_upload_poster(&self, rating_key: &str, jpeg: &[u8]) -> Result<()> {
        let st = self.settings();
        let base = st.plex.server_url.trim().trim_end_matches('/').to_string();
        if base.is_empty() || st.plex.token.is_empty() {
            bail!("Connect to your Plex server first (Plex tab).");
        }
        let rb = self
            .http
            .post(format!("{base}/library/metadata/{rating_key}/posters"))
            .header("Content-Type", "image/jpeg")
            .body(jpeg.to_vec());
        let resp = self
            .plex_headers(rb, st.plex_server_token(), &st.plex.client_id)
            .send()
            .with_context(|| format!("Can't reach Plex at {base}"))?;
        if !resp.status().is_success() {
            bail!("Plex returned {} for the new cover", resp.status());
        }
        Ok(())
    }

    pub fn plex_refresh_item(&self, key: &str) -> Result<()> {
        self.plex_call(Method::PUT, &format!("/library/metadata/{key}/refresh"), &[])?;
        Ok(())
    }

    /// Create a Plex playlist from library albums (in the order given). Returns tracks added.
    pub fn plex_create_playlist(&self, title: &str, album_ids: &[String]) -> Result<usize> {
        let key = self.section_key()?;
        if title.trim().is_empty() {
            bail!("Give the playlist a name.");
        }
        // Each album: Plex's own (from the library browsed in Plex), or a library album found by
        // its files.
        enum Src {
            Plex(String),
            Local(String, Vec<String>),
        }
        let albums: Vec<Src> = {
            let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
            album_ids
                .iter()
                .filter_map(|id| {
                    if let Some(rk) = id.strip_prefix(crate::plexlib::PREFIX) {
                        return Some(Src::Plex(rk.to_string()));
                    }
                    let a = lib.album(id)?;
                    Some(Src::Local(a.album.clone(), lib.album_tracks(id).into_iter().map(|t| t.path).collect()))
                })
                .collect()
        };
        let mut keys: Vec<String> = Vec::new();
        for src in &albums {
            let (album_title, paths) = match src {
                Src::Plex(rk) => {
                    let kids = self.plex_paged(&format!("/library/metadata/{rk}/children"), &[])?;
                    keys.extend(kids.iter().map(|t| s(&t["ratingKey"])).filter(|k| !k.is_empty()));
                    continue;
                }
                Src::Local(title, paths) => (title, paths),
            };
            let wanted: Vec<String> =
                paths.iter().filter_map(|p| self.local_to_plex(p)).map(|p| util::path_key(&p)).collect();
            if wanted.is_empty() {
                continue;
            }
            let found = self.plex_paged(
                &format!("/library/sections/{key}/all"),
                &[("type", "9".into()), ("title", album_title.clone())],
            )?;
            let mut by_path: std::collections::HashMap<String, String> = Default::default();
            for alb in &found {
                let ak = s(&alb["ratingKey"]);
                for t in self.plex_paged(&format!("/library/metadata/{ak}/children"), &[])? {
                    by_path.insert(util::path_key(&track_file(&t)), s(&t["ratingKey"]));
                }
            }
            for w in &wanted {
                if let Some(k) = by_path.get(w) {
                    keys.push(k.clone());
                }
            }
        }
        if keys.is_empty() {
            bail!("Plex doesn't have these albums yet (or the path mapping in the Plex tab is wrong). Try a Plex scan first.");
        }
        let mid = s(&self.plex_get("/", &[])?["MediaContainer"]["machineIdentifier"]);
        let uri = |ks: &[String]| format!("server://{mid}/com.plexapp.plugins.library/library/metadata/{}", ks.join(","));
        let mut chunks = keys.chunks(150);
        let first = chunks.next().unwrap_or(&[]);
        let v = self.plex_call(
            Method::POST,
            "/playlists",
            &[
                ("type", "audio".into()),
                ("title", title.trim().to_string()),
                ("smart", "0".into()),
                ("uri", uri(first)),
            ],
        )?;
        let pid = s(&v["MediaContainer"]["Metadata"][0]["ratingKey"]);
        if !pid.is_empty() {
            for c in chunks {
                self.plex_call(Method::PUT, &format!("/playlists/{pid}/items"), &[("uri", uri(c))])?;
            }
        }
        Ok(keys.len())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;

    #[test]
    fn reads_a_songs_loudness_analysis() {
        // As a Plex server sends it (figures as text), with a video stream first to skip.
        let v = serde_json::json!({ "MediaContainer": { "Metadata": [{ "Media": [{ "Part": [{ "Stream": [
            { "streamType": 1 },
            { "streamType": 2, "gain": "-14.32", "albumGain": "-12.5", "peak": "1.000000", "albumPeak": 0.98,
              "loudness": "-3.68", "startRamp": "-50 0;5 0.1;", "endRamp": "-50 0.1;5 0.2;" },
        ] }] }] }] } });
        let l = loudness_of(&v).unwrap();
        assert_eq!((l.gain, l.album_gain, l.peak, l.album_peak), (Some(-14.32), Some(-12.5), Some(1.0), Some(0.98)));
        assert_eq!((l.start_ramp.as_str(), l.end_ramp.as_str()), ("-50 0;5 0.1;", "-50 0.1;5 0.2;"));
        // Levels without ramps still count (and the other way round); nothing at all is None.
        let only = |s: serde_json::Value| serde_json::json!({ "MediaContainer": { "Metadata": [{ "Media": [{ "Part": [{ "Stream": [s] }] }] }] } });
        assert_eq!(loudness_of(&only(serde_json::json!({ "streamType": 2, "gain": -3.0 }))).unwrap().gain, Some(-3.0));
        assert!(loudness_of(&only(serde_json::json!({ "streamType": 2, "startRamp": "-50 0;", "endRamp": "-50 0;" }))).is_some());
        assert!(loudness_of(&only(serde_json::json!({ "streamType": 2, "codec": "flac" }))).is_none());
    }

    #[test]
    fn knows_a_song_is_in_a_playlist() {
        let (bx, _) = crate::testkit::plex("pl-has", |a| {
            (a.path == "/playlists/9/items").then(|| {
                serde_json::json!({ "MediaContainer": { "totalSize": 2, "Metadata": [{ "ratingKey": "31", "playlistItemID": 1 }, { "ratingKey": "412", "playlistItemID": 41 }] } }).to_string()
            })
        });
        let core = bx.core();
        assert!(core.plex_playlist_has("9", "412").unwrap());
        assert!(!core.plex_playlist_has("9", "41").unwrap());
        assert!(core.plex_playlist_has("8", "412").is_err());
    }

    #[test]
    fn keeps_the_playlists_for_when_plex_is_away() {
        let up = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(true));
        let on = up.clone();
        let (bx, _) = crate::testkit::plex("pl-kept", move |a| {
            if !on.load(std::sync::atomic::Ordering::Relaxed) {
                return None;
            }
            (a.path == "/playlists").then(|| {
                serde_json::json!({ "MediaContainer": { "Metadata": [
                    { "ratingKey": "9", "title": "Late drive", "leafCount": 3, "composite": "/playlists/9/composite/1" },
                    { "ratingKey": "10", "title": "Running" },
                ] } }).to_string()
            }).or_else(|| (a.method == "DELETE").then(String::new))
        });
        let core = bx.core();
        core.update_settings(|s| s.plex.token = "secret-token".into()).unwrap();
        assert!(core.plex_playlists_kept().is_none());
        let now = core.plex_playlists().unwrap();
        let titles = |l: Vec<PlexPlaylist>| l.into_iter().map(|p| p.title).collect::<Vec<_>>();
        up.store(false, std::sync::atomic::Ordering::Relaxed);
        assert!(core.plex_playlists().is_err());
        let kept = core.plex_playlists_kept().unwrap();
        assert_eq!((kept[0].count, &kept[0].art_url), (3, &now[0].art_url));
        assert!(kept[0].art_url.contains("secret-token"));
        assert!(!std::fs::read_to_string(core.data_dir.join(PLAYLISTS_FILE)).unwrap().contains("secret-token"), "the sign-in isn't written down");
        assert_eq!(titles(kept), ["Late drive", "Running"]);
        // One deleted here is gone from it, and another server has its own.
        up.store(true, std::sync::atomic::Ordering::Relaxed);
        core.plex_playlist_delete("10").unwrap();
        assert_eq!(titles(core.plex_playlists_kept().unwrap()), ["Late drive"]);
        let id = core.settings().plex.server_id;
        core.update_settings(|s| s.plex.server_id = "another".into()).unwrap();
        assert!(core.plex_playlists_kept().is_none());
        core.update_settings(|s| s.plex.server_id = id.clone()).unwrap();
        core.plex_sign_out().unwrap();
        assert!(!core.data_dir.join(PLAYLISTS_FILE).exists());
    }

    type Entries = std::sync::Arc<std::sync::Mutex<Vec<(u32, u32)>>>;
    // A playlist that keeps what's done to it, as Plex would: (entry, song).
    fn playlist(name: &str, songs: &[u32]) -> (crate::testkit::Sandbox, Entries) {
        let list: Entries = std::sync::Arc::new(std::sync::Mutex::new(songs.iter().enumerate().map(|(i, k)| (i as u32 + 1, *k)).collect()));
        let l = list.clone();
        let next = std::cell::Cell::new(100u32);
        let (bx, _) = crate::testkit::plex(name, move |a| {
            let mut l = l.lock().unwrap();
            let p: Vec<&str> = a.path.trim_start_matches('/').split('/').collect();
            match (a.method.as_str(), p.as_slice()) {
                ("GET", ["playlists", "9", "items"]) => {
                    let start: usize = a.get("X-Plex-Container-Start").and_then(|x| x.parse().ok()).unwrap_or(0);
                    let m: Vec<_> = l.iter().skip(start).take(500).map(|(i, k)| serde_json::json!({ "ratingKey": k.to_string(), "playlistItemID": i })).collect();
                    return Some(serde_json::json!({ "MediaContainer": { "totalSize": l.len(), "Metadata": m } }).to_string());
                }
                ("PUT", ["playlists", "9", "items"]) => {
                    let uri = a.get("uri")?;
                    for k in uri.rsplit('/').next()?.split(',') {
                        next.set(next.get() + 1);
                        l.push((next.get(), k.parse().ok()?));
                    }
                }
                ("PUT", ["playlists", "9", "items", id, "move"]) => {
                    let at = l.iter().position(|(i, _)| i.to_string() == *id)?;
                    let x = l.remove(at);
                    let to = match a.get("after") {
                        Some(after) => l.iter().position(|(i, _)| i.to_string() == after)? + 1,
                        None => 0,
                    };
                    l.insert(to, x);
                }
                ("DELETE", ["playlists", "9", "items", id]) => {
                    let at = l.iter().position(|(i, _)| i.to_string() == *id)?;
                    l.remove(at);
                }
                ("GET", _) => return Some(serde_json::json!({ "MediaContainer": { "machineIdentifier": "m1" } }).to_string()),
                _ => return None,
            }
            Some(String::new())
        });
        (bx, list)
    }

    #[test]
    fn takes_songs_out_of_a_playlist_and_puts_them_back() {
        let songs = [5, 6, 5, 5, 7, 8];
        let (bx, list) = playlist("pl-many", &songs);
        let core = bx.core();
        let order = || list.lock().unwrap().iter().map(|(_, k)| *k).collect::<Vec<_>>();
        // The first, two in a row of the same song, and the last.
        let e = |k: &str, i: &str, a: Option<&str>| PlaylistEntry { track_key: k.into(), item_id: i.into(), after: a.map(Into::into) };
        let out = [e("5", "1", None), e("5", "3", Some("2")), e("5", "4", Some("3")), e("8", "6", Some("5"))];
        let ids: Vec<String> = out.iter().map(|x| x.item_id.clone()).collect();
        assert_eq!(core.plex_playlist_remove_many("9", &ids).unwrap(), ids);
        assert_eq!(order(), [6, 7]);
        core.plex_playlist_put_back("9", &out).unwrap();
        assert_eq!(order(), songs);
        // One that isn't there stops it, and says what's out; a bad one touches nothing.
        assert_eq!(core.plex_playlist_remove_many("9", &["2".into(), "999".into(), "5".into()]).unwrap(), ["2"]);
        assert!(core.plex_playlist_remove_many("9", &["5".into(), String::new()]).is_err());
        assert_eq!(order(), [5, 5, 5, 7, 8]);
    }

    #[test]
    fn adds_songs_a_playlist_doesnt_have() {
        let (bx, list) = playlist("pl-add", &[5, 6]);
        let core = bx.core();
        let keys = |l: &[u32]| l.iter().map(u32::to_string).collect::<Vec<_>>();
        assert_eq!(core.plex_playlist_add_many("9", &keys(&[7, 6, 7, 8])).unwrap(), 2);
        assert_eq!(core.plex_playlist_add_many("9", &keys(&[5, 6])).unwrap(), 0);
        let many: Vec<u32> = (1000..1400).collect();
        assert_eq!(core.plex_playlist_add_many("9", &keys(&many)).unwrap(), 400);
        let now: Vec<u32> = list.lock().unwrap().iter().map(|(_, k)| *k).collect();
        assert_eq!(now[..4], [5, 6, 7, 8]);
        assert_eq!(now[4..], many[..]);
    }

    #[test]
    fn deletes_only_the_playlist_asked_for() {
        let asked = std::sync::Arc::new(std::sync::Mutex::new(Vec::new()));
        let log = asked.clone();
        let server = serve(move |p| {
            log.lock().unwrap().push(p.to_string());
            (p == "/playlists/77").then(String::new)
        });
        let dir = std::env::temp_dir().join(format!("plexhub-pdelete-{}", util::new_id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| {
            s.plex.server_url = server.clone();
            s.plex.token = "t".into();
        })
        .unwrap();
        for bad in ["", "77/items", "../library", "77?x=1"] {
            assert!(core.plex_playlist_delete(bad).is_err(), "{bad}");
        }
        assert!(asked.lock().unwrap().is_empty());
        core.plex_playlist_delete("77").unwrap();
        assert_eq!(*asked.lock().unwrap(), ["/playlists/77"]);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn reads_a_playlist_cover_sent_as_data() {
        use base64::Engine;
        let dir = std::env::temp_dir().join(format!("plexhub-pcover-{}", util::new_id()));
        let core = Core::open(dir.clone()).unwrap();
        // A PNG as the page sends it (a data URL): read and made a JPEG, then sent to Plex, which
        // isn't set up here, so that's where it stops.
        let mut png = Vec::new();
        image::DynamicImage::ImageRgb8(image::RgbImage::from_pixel(4, 4, image::Rgb([200, 40, 90])))
            .write_to(&mut std::io::Cursor::new(&mut png), image::ImageFormat::Png)
            .unwrap();
        let url = format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(&png));
        let e = core.plex_playlist_cover_data("9", &url).unwrap_err().to_string();
        assert!(e.contains("Connect to your Plex server"), "{e}");
        // Not an image: said so before anything is sent.
        let e = core.plex_playlist_cover_data("9", "bm90IGFuIGltYWdl").unwrap_err().to_string();
        assert!(e.contains("couldn't be read"), "{e}");
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn reads_the_account_name_and_picture() {
        let v: Value = serde_json::from_str(r#"{"id":1,"username":"djsam","title":"djsam","friendlyName":"","thumb":"https://plex.tv/users/abc/avatar?c=1"}"#).unwrap();
        assert_eq!(PlexAccount::from_user(&v), PlexAccount { name: "djsam".into(), username: "djsam".into(), thumb: "https://plex.tv/users/abc/avatar?c=1".into() });
        // A display name, when it has one, comes first; nothing at all gives an empty account.
        let v: Value = serde_json::from_str(r#"{"username":"djsam","title":"djsam","friendlyName":" Sam ","thumb":""}"#).unwrap();
        assert_eq!(PlexAccount::from_user(&v).name, "Sam");
        assert_eq!(PlexAccount::from_user(&Value::Null), PlexAccount::default());
    }

    /// An address where nothing answers. (Port 1, which the system never hands out: a port that was
    /// just free can go to another test's server, running at the same time.)
    fn nobody() -> String {
        "http://127.0.0.1:1".into()
    }

    /// A tiny HTTP server answering each request with `body(path)` (404 when that's None).
    fn serve(body: impl Fn(&str) -> Option<String> + Send + 'static) -> String {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = format!("http://{}", l.local_addr().unwrap());
        std::thread::spawn(move || {
            for stream in l.incoming().flatten() {
                let mut r = BufReader::new(stream.try_clone().unwrap());
                let mut line = String::new();
                if r.read_line(&mut line).is_err() {
                    continue;
                }
                let path = line.split_whitespace().nth(1).unwrap_or("/").split('?').next().unwrap_or("/").to_string();
                loop {
                    let mut h = String::new();
                    if r.read_line(&mut h).unwrap_or(0) <= 2 {
                        break;
                    }
                }
                let (status, text) = match body(&path) {
                    Some(b) => ("200 OK", b),
                    None => ("404 Not Found", String::new()),
                };
                let mut out = stream;
                let _ = write!(out, "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{text}", text.len());
            }
        });
        addr
    }

    #[test]
    fn home_addresses() {
        assert!(is_home_url("http://192.168.1.20:32400"));
        assert!(is_home_url("https://192-168-1-20.0123abcd.plex.direct:32400"));
        assert!(is_home_url("http://10.0.0.5:32400/"));
        assert!(is_home_url("http://[fd00::5]:32400"));
        assert!(!is_home_url("https://81-2-3-4.0123abcd.plex.direct:32400"));
        assert!(!is_home_url("https://203-0-113-9.0123abcd.plex.direct:8443"));
        assert!(!is_home_url("http://81.2.3.4:32400"));
        assert!(!is_home_url("not a url"));
    }

    #[test]
    fn goes_back_home_and_tries_plain_http() {
        let server = serve(|p| match p {
            "/identity" => Some(r#"{"MediaContainer":{"machineIdentifier":"abc123"}}"#.into()),
            _ => None,
        });
        let port = server.rsplit(':').next().unwrap().to_string();
        // Plex's home address is a plex.direct name this machine can't look up; the server's IP
        // and port are given too, and plain http to them works.
        let resources = format!(
            r#"[{{"name":"Home","clientIdentifier":"abc123","provides":"server","owned":true,"accessToken":"",
              "connections":[{{"uri":"https://127-0-0-1.0123abcd.invalid:{port}","address":"127.0.0.1","port":{port},"local":true,"relay":false}},
                             {{"uri":"https://203-0-113-9.0123abcd.plex.direct:8443","address":"203.0.113.9","port":8443,"local":false,"relay":true}}]}}]"#
        );
        let plextv = serve(move |p| (p == "/api/v2/resources").then(|| resources.clone()));
        let dir = std::env::temp_dir().join(format!("plexhub-home-{}", std::process::id()));
        let mut core = Core::open(dir.clone()).unwrap();
        core.plextv = plextv;
        // Last found through the relay.
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = "https://203-0-113-9.0123abcd.plex.direct:8443".into();
            s.plex.server_id = "abc123".into();
        })
        .unwrap();
        assert!(core.plex_prefer_best().unwrap());
        let st = core.settings();
        assert_eq!(st.plex.server_url, server);
        assert_eq!(st.plex.server_url_before, "https://203-0-113-9.0123abcd.plex.direct:8443");
        // Already home: nothing to do.
        assert!(!core.plex_prefer_best().unwrap());
        drop(core);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn goes_back_to_a_home_address_that_worked() {
        let server = serve(|p| match p {
            "/identity" => Some(r#"{"MediaContainer":{"machineIdentifier":"abc123"}}"#.into()),
            _ => None,
        });
        let dead = nobody();
        // plex.tv gives a home address the phone can't reach (a server in Docker, say), and the relay.
        let resources = format!(
            r#"[{{"name":"Home","clientIdentifier":"abc123","provides":"server","owned":true,"accessToken":"",
              "connections":[{{"uri":"{dead}","local":true,"relay":false}},
                             {{"uri":"https://203-0-113-9.0123abcd.plex.direct:8443","local":false,"relay":true}}]}}]"#
        );
        let plextv = serve(move |p| (p == "/api/v2/resources").then(|| resources.clone()));
        let dir = std::env::temp_dir().join(format!("plexhub-known-{}", std::process::id()));
        let mut core = Core::open(dir.clone()).unwrap();
        core.plextv = plextv;
        // Moved onto the relay, away from the home address the user had typed in.
        let relay = "https://203-0-113-9.0123abcd.plex.direct:8443";
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = relay.into();
            s.plex.server_url_before = server.clone();
            s.plex.server_via = "relay".into();
            s.plex.server_id = "abc123".into();
        })
        .unwrap();
        assert!(core.plex_prefer_best().unwrap());
        let st = core.settings();
        assert_eq!(st.plex.server_url, server);
        assert_eq!(st.plex.server_via, "home");
        assert_eq!(st.plex.home_urls, vec![server.clone()]);
        assert!(util::lock(&core.plex_tried).is_empty());

        // Away from home: no home address answers, and the ones tried are kept for the Plex page.
        core.update_settings(|s| {
            s.plex.server_url = relay.into();
            s.plex.server_via = "relay".into();
            s.plex.home_urls = vec![dead.clone()];
            s.plex.server_url_before.clear();
        })
        .unwrap();
        assert!(!core.plex_prefer_best().unwrap());
        assert_eq!(core.settings().plex.server_url, relay);
        assert_eq!(*util::lock(&core.plex_tried), vec![dead.clone()]);
        drop(core);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn uses_the_remote_address_when_asked() {
        let ident = |p: &str| (p == "/identity").then(|| r#"{"MediaContainer":{"machineIdentifier":"abc123"}}"#.to_string());
        let home = serve(ident);
        let remote = serve(ident);
        let dead = nobody();
        // plex.tv lists the server at home, at its public address (Remote Access), and the relay.
        let list = |outside: &str| {
            format!(
                r#"[{{"name":"Home","clientIdentifier":"abc123","provides":"server","owned":true,"accessToken":"",
                  "connections":[{{"uri":"{home}","local":true,"relay":false}},
                                 {{"uri":"{outside}","local":false,"relay":false}},
                                 {{"uri":"https://203-0-113-9.0123abcd.plex.direct:8443","local":false,"relay":true}}]}}]"#
            )
        };
        let resources = std::sync::Arc::new(std::sync::Mutex::new(list(&remote)));
        let r2 = resources.clone();
        let plextv = serve(move |p| (p == "/api/v2/resources").then(|| r2.lock().unwrap().clone()));
        let dir = std::env::temp_dir().join(format!("plexhub-remote-{}", std::process::id()));
        let mut core = Core::open(dir.clone()).unwrap();
        core.plextv = plextv;
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = home.clone();
            s.plex.server_via = "home".into();
            s.plex.server_id = "abc123".into();
        })
        .unwrap();
        // Automatic: at home, home is best.
        assert!(!core.plex_prefer_best().unwrap());
        // Set to the remote address: over to it, and it stays.
        core.update_settings(|s| s.plex.connect = "remote".into()).unwrap();
        assert!(core.plex_prefer_best().unwrap());
        assert_eq!((core.settings().plex.server_url, core.settings().plex.server_via), (remote.clone(), "outside".to_string()));
        assert!(!core.plex_prefer_best().unwrap());
        // Back to automatic: home again.
        core.update_settings(|s| s.plex.connect.clear()).unwrap();
        assert!(core.plex_prefer_best().unwrap());
        assert_eq!(core.settings().plex.server_url, home);

        // Remote Access not answering (off, or the router can't reach its own address from
        // inside): stays home, and says what it tried.
        *resources.lock().unwrap() = list(&dead);
        core.update_settings(|s| s.plex.connect = "remote".into()).unwrap();
        assert!(!core.plex_prefer_best().unwrap());
        assert_eq!(core.settings().plex.server_url, home);
        assert_eq!(*util::lock(&core.plex_tried), vec![dead.clone()]);

        // Looking for the server after its address stopped answering: the remote one comes first.
        *resources.lock().unwrap() = list(&remote);
        core.update_settings(|s| {
            s.plex.server_url = dead.clone();
            s.plex.server_via = "home".into();
        })
        .unwrap();
        assert_eq!(core.plex_find_server().unwrap(), remote);
        drop(core);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn tells_how_an_address_reaches_the_server() {
        assert_eq!(via_of("http://192.168.1.20:32400"), "home");
        assert_eq!(via_of("https://203-0-113-9.0123abcd.plex.direct:8443"), "relay");
        assert_eq!(via_of("https://81-2-3-4.0123abcd.plex.direct:32400"), "outside");
        let mut s = Settings::default();
        remember_home(&mut s, "http://192.168.1.20:32400/");
        remember_home(&mut s, "https://81-2-3-4.0123abcd.plex.direct:32400");
        remember_home(&mut s, "http://10.0.0.5:32400");
        remember_home(&mut s, "http://192.168.1.20:32400");
        assert_eq!(s.plex.home_urls, vec!["http://192.168.1.20:32400", "http://10.0.0.5:32400"]);
    }

    // Plex set up first and the library folder picked later: the mapping was filled in with only
    // Plex's side of it.
    #[test]
    fn maps_plex_paths_to_a_library_folder_picked_after_plex() {
        let dir = std::env::temp_dir().join(format!("plexhub-map-{}", std::process::id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| s.plex.server_prefix = "/data/Plex/Music/FLAC Library".into()).unwrap();
        let song = "/data/Plex/Music/FLAC Library/Videoclub/Euphories/13 - SMS.flac";
        // No folder yet: nothing to map to.
        assert_eq!(core.plex_to_local(song), song);
        core.update_settings(|s| s.library_path = r"P:\Music\FLAC Library".into()).unwrap();
        let local = r"P:\Music\FLAC Library\Videoclub\Euphories\13 - SMS.flac";
        assert_eq!(core.plex_to_local(song), local);
        assert_eq!(core.local_to_plex(local).as_deref(), Some(song));
        // A folder given on the Plex page comes first.
        core.update_settings(|s| s.plex.local_prefix = r"\\NAS\Plex\Music\FLAC Library".into()).unwrap();
        assert_eq!(core.plex_to_local(song), r"\\NAS\Plex\Music\FLAC Library\Videoclub\Euphories\13 - SMS.flac");
        drop(core);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_link_follows_the_server_but_not_a_friends() {
        let mut s = Settings::default();
        s.plex.server_url = "https://far.example:32400/".into();
        s.plex.server_url_before = "https://older.example:32400".into();
        s.plex.home_urls = vec!["http://192.168.1.20:32400".into()];
        for from in ["https://far.example:32400", "https://older.example:32400", "http://192.168.1.20:32400"] {
            assert_eq!(rebase(&s, &format!("{from}/library/parts/1/a.flac?x=1")).unwrap(), "https://far.example:32400/library/parts/1/a.flac?x=1");
        }
        assert_eq!(rebase(&s, "https://friend.example:32400/library/parts/1/a.flac"), None);
        assert_eq!(rebase(&s, "http://192.168.1.20:324001/a"), None);
    }

    #[test]
    fn finds_the_server_at_its_new_address() {
        let server = serve(|p| match p {
            "/identity" => Some(r#"{"MediaContainer":{"machineIdentifier":"abc123"}}"#.into()),
            "/library/sections" => Some(r#"{"MediaContainer":{"Directory":[]}}"#.into()),
            _ => None,
        });
        // The address the server used to have: nothing answers there now.
        let dead = nobody();
        let resources = format!(
            r#"[{{"name":"Home","clientIdentifier":"abc123","provides":"server","owned":true,"accessToken":"","connections":[{{"uri":"{dead}","local":true,"relay":false}},{{"uri":"{server}","local":true,"relay":false}}]}}]"#
        );
        let plextv = serve(move |p| (p == "/api/v2/resources").then(|| resources.clone()));
        let dir = std::env::temp_dir().join(format!("plexhub-find-{}", std::process::id()));
        let mut core = Core::open(dir.clone()).unwrap();
        core.plextv = plextv;
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = dead.clone();
            s.plex.server_name = "Home".into();
        })
        .unwrap();
        // The saved address doesn't answer: the request finds the server and is answered there.
        let v = core.plex_get("/library/sections", &[]).unwrap();
        assert!(v["MediaContainer"]["Directory"].is_array());
        let st = core.settings();
        assert_eq!(st.plex.server_url, server);
        assert_eq!(st.plex.server_id, "abc123");
        assert_eq!(st.plex.server_url_before, dead);
        // A server that's off everywhere: the original error, and no second search straight away.
        core.update_settings(|s| s.plex.server_url = dead.clone()).unwrap();
        assert!(core.plex_get("/library/sections", &[]).unwrap_err().to_string().contains("Can't reach Plex"));
        drop(core);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_device_name_is_tidied_and_can_be_sent() {
        assert_eq!(clean_device_name("  Sam's Fold \n"), "Sam's Fold");
        assert_eq!(clean_device_name(""), "Plexora");
        assert_eq!(clean_device_name(" \t "), "Plexora");
        assert_eq!(clean_device_name(&"x".repeat(60)).len(), 40);
        // Letters beyond ASCII (a curly apostrophe, an accent) still make a header, not an error.
        for n in ["Sam’s Fold", "Salón", "PC 🎧"] {
            assert_eq!(name_header(&clean_device_name(n)).as_bytes(), clean_device_name(n).as_bytes());
        }
    }
}