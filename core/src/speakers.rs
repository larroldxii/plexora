//! Speakers and streamers on the home network that aren't Plex players, for casting (cast.rs): WiiM
//! and others that take music over UPnP/DLNA, and Google Cast devices (googlecast.rs).
//!
//! - Finding them: a question to the network (SSDP, and mDNS for Google's and those that only answer
//!   that), each answer's description read from the device itself (Google's say it all right away).
//! - They know nothing of Plex, so a song goes over as its address on the Plex server, which they
//!   fetch by themselves, with the one after it lined up early (so there's no gap where they can).
//!   This app walks through the queue: it has to keep running, unlike with a Plex player.
//! - They don't tell the Plex server what they play either: that's done from here (nowplaying.rs).

use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use anyhow::{bail, Context, Result};

use crate::cast::{CastPlayer, Timeline};
use crate::plex::{PlexPlayQueue, PlexTrack};
use crate::{googlecast, Core};

/// How a speaker's id starts in the cast list (the rest is its own UDN).
const PREFIX: &str = "upnp:";
const GOOGLE: &str = "cast:";
/// Added to a song's address, naming its entry in the queue: the speaker says the address it's
/// playing, and that tells which song it is.
const MARK: &str = "plexoraItem";
const MP3: &str = "audio/mpeg";
/// How long a song may take to start before a speaker that says "stopped" is believed.
const GRACE: Duration = Duration::from_secs(12);

pub(crate) fn is_speaker(p: &CastPlayer) -> bool {
    p.id.starts_with(PREFIX) || p.id.starts_with(GOOGLE)
}

// ---------- reading what they send (small, flat XML) ----------

fn unesc(s: &str) -> String {
    s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")
}
fn esc(s: &str) -> String {
    s.chars().filter(|c| !c.is_control()).collect::<String>().replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}
/// The text of the first `<name>` (attributes allowed), as it stands.
fn raw<'a>(xml: &'a str, name: &str) -> Option<&'a str> {
    let open = format!("<{name}");
    let mut from = 0;
    while let Some(i) = xml[from..].find(&open) {
        let at = from + i + open.len();
        from = at;
        let rest = &xml[at..];
        if !rest.starts_with(['>', ' ', '\t', '\r', '\n', '/']) {
            continue; // a longer name
        }
        let gt = rest.find('>')?;
        if rest[..gt].ends_with('/') {
            return Some("");
        }
        let body = &rest[gt + 1..];
        return body.find(&format!("</{name}>")).map(|e| &body[..e]);
    }
    None
}
fn text(xml: &str, name: &str) -> String {
    unesc(raw(xml, name).unwrap_or("").trim())
}

/// "0:03:25" (or with a fraction) in milliseconds; None for NOT_IMPLEMENTED and the like.
fn hms(s: &str) -> Option<u64> {
    let mut it = s.trim().split(':');
    let (h, m, sec) = (it.next()?.parse::<u64>().ok()?, it.next()?.parse::<u64>().ok()?, it.next()?.parse::<f64>().ok()?);
    (it.next().is_none() && sec.is_finite() && sec >= 0.0).then(|| (h * 3600 + m * 60) * 1000 + (sec * 1000.0) as u64)
}
fn to_hms(ms: u64) -> String {
    let s = ms / 1000;
    format!("{:02}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60)
}

/// A speaker as its description says.
#[derive(Clone, Debug, PartialEq)]
struct Device {
    udn: String,
    name: String,
    model: String,
    /// Where its services take commands.
    transport: String,
    volume: Option<String>,
    formats: Option<String>,
}

/// None when it isn't something that plays music handed to it (or is a Plex app, listed already).
fn parse_device(xml: &str, location: &str) -> Option<Device> {
    let base = reqwest::Url::parse(location).ok()?;
    let service = |kind: &str| {
        xml.split("<service>").skip(1).find_map(|s| {
            let s = s.split("</service>").next().unwrap_or("");
            if !text(s, "serviceType").contains(&format!(":service:{kind}:")) {
                return None;
            }
            // On the device itself, whatever its description says.
            base.join(&text(s, "controlURL")).ok().filter(|u| u.host_str() == base.host_str()).map(|u| u.to_string())
        })
    };
    let (name, model, maker) = (text(xml, "friendlyName"), text(xml, "modelName"), text(xml, "manufacturer"));
    let udn = text(xml, "UDN");
    if udn.is_empty() || !xml.contains(":device:MediaRenderer:") || [&model, &maker].iter().any(|x| x.to_lowercase().contains("plex")) {
        return None;
    }
    Some(Device {
        udn,
        name: if name.is_empty() { model.clone() } else { name },
        model,
        transport: service("AVTransport")?,
        volume: service("RenderingControl"),
        formats: service("ConnectionManager"),
    })
}

// ---------- finding them ----------

/// This device's addresses on private networks (the ones a home network could be behind).
fn own_addresses(server_url: &str) -> Vec<Ipv4Addr> {
    let server = reqwest::Url::parse(server_url).ok().and_then(|u| {
        let h = u.host_str()?;
        // 192-168-1-20.<id>.plex.direct is 192.168.1.20
        h.parse::<Ipv4Addr>().ok().or_else(|| h.split('.').next()?.replace('-', ".").parse().ok())
    });
    let mut out = Vec::new();
    for to in server.into_iter().chain([[239, 255, 255, 250], [192, 168, 1, 1], [192, 168, 0, 1], [10, 0, 0, 1], [8, 8, 8, 8]].map(Ipv4Addr::from)) {
        let Ok(s) = UdpSocket::bind("0.0.0.0:0") else { continue };
        if s.connect((to, 9)).is_err() {
            continue; // (nothing is sent: this only asks which address would be used)
        }
        if let Ok(IpAddr::V4(ip)) = s.local_addr().map(|a| a.ip()) {
            if ip.is_private() && !out.contains(&ip) {
                out.push(ip);
            }
        }
    }
    out
}

fn mdns_question(name: &str) -> Vec<u8> {
    let mut q = vec![0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0];
    for l in name.split('.') {
        q.push(l.len() as u8);
        q.extend_from_slice(l.as_bytes());
    }
    q.extend_from_slice(&[0, 0, 12, 0x80, 1]); // PTR, answered to us alone
    q
}

/// Asks the network behind `me` for about `wait`: the addresses of device descriptions, and Google
/// Cast devices.
fn ask(me: Ipv4Addr, wait: Duration) -> (HashSet<String>, Vec<googlecast::Device>) {
    let mut found = HashSet::new();
    let mut google: Vec<googlecast::Device> = Vec::new();
    let Ok(sock) = UdpSocket::bind((me, 0)) else { return (found, google) };
    let _ = sock.set_read_timeout(Some(Duration::from_millis(120)));
    let search = |host: &str| format!("M-SEARCH * HTTP/1.1\r\nHOST: {host}:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n");
    let mut hosts: HashSet<IpAddr> = HashSet::new();
    let begun = Instant::now();
    let mut asked = 0;
    let mut buf = [0u8; 9000];
    while begun.elapsed() < wait {
        if asked < 3 && begun.elapsed() >= Duration::from_millis(500) * asked {
            asked += 1;
            let _ = sock.send_to(search("239.255.255.250").as_bytes(), ("239.255.255.250", 1900));
            for kind in ["_linkplay", "_googlecast", "_raop", "_spotify-connect"] {
                let _ = sock.send_to(&mdns_question(&format!("{kind}._tcp.local")), ("224.0.0.251", 5353));
            }
        }
        let Ok((n, SocketAddr::V4(from))) = sock.recv_from(&mut buf) else { continue };
        let said = String::from_utf8_lossy(&buf[..n]).into_owned();
        if said.starts_with("HTTP/1.1 200") {
            let at = said.lines().find_map(|l| l.split_once(':').filter(|(k, _)| k.trim().eq_ignore_ascii_case("location")).map(|(_, v)| v.trim().to_string()));
            // Only what's on the device that answered.
            if let Some(at) = at.filter(|a| reqwest::Url::parse(a).is_ok_and(|u| u.scheme() == "http" && u.host_str() == Some(&from.ip().to_string()))) {
                found.insert(at);
            }
            continue;
        }
        if n > 12 && said.contains("_googlecast") {
            google.extend(googlecast::devices(&buf[..n], *from.ip()).into_iter().filter(|d| d.host.is_private()));
        }
        if n > 12 && *from.ip() != me && from.ip().is_private() && hosts.insert(IpAddr::V4(*from.ip())) {
            // Some networks don't pass the first question on: ask those heard of this way directly.
            let host = from.ip().to_string();
            let _ = sock.send_to(search(&host).as_bytes(), (host.as_str(), 1900));
            if said.contains("_linkplay") {
                found.insert(format!("http://{host}:49152/description.xml"));
            }
        }
    }
    (found, google)
}

/// Google Cast devices as the cast list shows them. A speaker that takes UPnP too (its address is in
/// `both`) is left out: that way it takes more formats.
pub(crate) fn google_players(all: Vec<googlecast::Device>, both: &HashSet<String>) -> Vec<CastPlayer> {
    let mut out: Vec<CastPlayer> = Vec::new();
    for d in all {
        if !d.screen() && !d.group() && both.contains(&d.host.to_string()) {
            continue;
        }
        let (id, uri) = (format!("{GOOGLE}{}", d.id), format!("cast://{}:{}", d.host, d.port));
        match out.iter_mut().find(|p| p.id == id) {
            Some(p) if p.uris.contains(&uri) => {}
            Some(p) => p.uris.push(uri),
            None => out.push(CastPlayer {
                id,
                product: if d.group() { "Speaker group".into() } else { d.model.clone() },
                platform: if d.screen() { "chromecast" } else { "speaker" }.into(),
                name: d.name,
                online: true,
                uris: vec![uri],
                local: true,
            }),
        }
    }
    out
}

/// Descriptions that led to a speaker before (while the app runs): asked again too.
static KNOWN: Mutex<Vec<String>> = Mutex::new(Vec::new());

impl Core {
    fn speaker_at(&self, location: &str) -> Option<Device> {
        let r = self.http.get(location).header("Connection", "close").timeout(Duration::from_secs(3)).send().ok()?;
        if !r.status().is_success() {
            return None;
        }
        parse_device(&r.text().ok()?, location)
    }

    /// The speakers on the home network now (none away from it), in about two seconds.
    pub(crate) fn speakers(&self) -> Vec<CastPlayer> {
        let mine = own_addresses(&self.settings().plex.server_url);
        let answers: Vec<(HashSet<String>, Vec<googlecast::Device>)> = std::thread::scope(|sc| {
            let all: Vec<_> = mine.iter().map(|ip| sc.spawn(move || ask(*ip, Duration::from_millis(2200)))).collect();
            all.into_iter().map(|t| t.join().unwrap_or_default()).collect()
        });
        let (mut at, mut google) = (HashSet::new(), Vec::new());
        for (a, g) in answers {
            at.extend(a);
            google.extend(g);
        }
        if !mine.is_empty() {
            at.extend(crate::util::lock(&KNOWN).iter().cloned());
        }
        let got: Vec<(String, Device)> = std::thread::scope(|sc| {
            let all: Vec<_> = at.into_iter().map(|l| sc.spawn(move || self.speaker_at(&l).map(|d| (l, d)))).collect();
            all.into_iter().filter_map(|t| t.join().ok().flatten()).collect()
        });
        *crate::util::lock(&KNOWN) = got.iter().map(|(l, _)| l.clone()).collect();
        let both = got.iter().filter_map(|(l, _)| Some(reqwest::Url::parse(l).ok()?.host_str()?.to_string())).collect();
        let mut out = google_players(google, &both);
        for (l, d) in got {
            let id = format!("{PREFIX}{}", d.udn);
            match out.iter_mut().find(|p| p.id == id) {
                Some(p) => p.uris.push(l),
                None => out.push(CastPlayer { id, name: d.name, product: d.model, platform: "speaker".into(), online: true, uris: vec![l], local: true }),
            }
        }
        out.iter_mut().for_each(|p| p.uris.sort());
        out.sort_by_key(|p| p.name.to_lowercase());
        out
    }
}

// ---------- playing on one ----------

#[derive(Default)]
struct Play {
    tracks: Vec<PlexTrack>,
    /// The entries in the order they came, for turning shuffle off.
    order: Vec<String>,
    version: u64,
    shuffle: bool,
    repeat: u8,
    /// The song playing.
    at: usize,
    /// The one lined up after it on the speaker; tried: asked for (it may not take one).
    next: Option<usize>,
    tried: bool,
    /// The entry the speaker was last given to play next. It can't be told "nothing after all", so
    /// when it's not to play (taken out, or repeat turned off), it's stopped as it begins.
    given: Option<String>,
    /// Changes with every command, so an answer from before it isn't taken for one after.
    turn: u64,
    /// When this song was sent; heard: the speaker has said it's playing it.
    sent: Option<Instant>,
    heard: bool,
    /// Where to go to once it plays.
    seek: Option<u64>,
    stopped: bool,
    /// Its position (ms) and when, moving on while playing.
    pos: u64,
    pos_at: Option<Instant>,
    state: &'static str,
    volume: Option<u32>,
    /// The speaker plays something that isn't ours, since.
    other: Option<Instant>,
}

impl Play {
    fn now(&self) -> u64 {
        let run = if self.state == "playing" { self.pos_at.map_or(0, |t| t.elapsed().as_millis() as u64) } else { 0 };
        let dur = self.duration();
        (self.pos + run).min(if dur > 0 { dur } else { u64::MAX })
    }
    fn duration(&self) -> u64 {
        self.tracks.get(self.at).map_or(0, |t| t.duration * 1000)
    }
    fn move_to(&mut self, ms: u64) {
        self.pos = ms;
        self.pos_at = Some(Instant::now());
    }
    /// The song after this one, by itself (`skip`: when asked to, so past a repeated one).
    fn after(&self, skip: bool) -> Option<usize> {
        if self.repeat == 1 && !skip {
            return Some(self.at);
        }
        if self.at + 1 < self.tracks.len() {
            return Some(self.at + 1);
        }
        (self.repeat == 2 && !self.tracks.is_empty()).then_some(0)
    }
    /// The queue changed: what's lined up may not be next any more.
    fn changed(&mut self) {
        self.version += 1;
        self.next = None;
        self.tried = false;
    }
    fn index_of(&self, item: &str) -> Option<usize> {
        self.tracks.iter().position(|t| !item.is_empty() && t.queue_item_id == item)
    }
}

/// What a speaker plays, for Android's notification (which keeps the app running) and lock screen.
#[derive(Clone, Debug, Default)]
pub struct CastNow {
    pub title: String,
    pub artist: String,
    pub album: String,
    pub art_url: String,
    pub state: String,
    pub pos: f64,
    pub dur: f64,
}

/// What came of looking at the speaker once.
pub(crate) enum Look {
    Playing(Timeline),
    /// Something else has taken it over.
    Taken,
}

/// A song as a speaker gets it: its address on the server, what's there, and its cover's.
pub(crate) struct Handed<'a> {
    pub track: &'a PlexTrack,
    pub url: String,
    pub kind: &'static str,
    pub cover: String,
}

/// What a speaker says: its state in UPnP's words, the address it plays, where in it (ms), and how
/// loud (0 to 100).
pub(crate) struct Said {
    pub says: String,
    pub uri: String,
    pub rel: Option<u64>,
    pub volume: Option<u32>,
}

/// It got a song that it can't play.
#[derive(Debug)]
pub(crate) struct CantPlay(pub String);
impl std::fmt::Display for CantPlay {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}
impl std::error::Error for CantPlay {}

/// How one kind of speaker is spoken to.
pub(crate) trait Line: Send + Sync {
    /// The formats it says it takes, in lower case ("" when it didn't say), and up to what sample rate.
    fn formats(&self) -> &str;
    fn max_rate(&self) -> u64;
    /// Plays a song. False when it can't start at `from`: it's to be sent there once it plays.
    fn play(&self, h: &Handed, from: u64) -> Result<bool>;
    /// Lines up the song after the one playing, in place of one lined up before.
    fn next(&self, h: &Handed) -> Result<()>;
    /// False when it has let go of the song, which has to be sent again.
    fn resume(&self) -> Result<bool>;
    fn pause(&self) -> Result<()>;
    fn stop(&self) -> Result<()>;
    fn seek(&self, ms: u64) -> Result<()>;
    /// False when its volume can't be set.
    fn volume(&self, percent: u32) -> Result<bool>;
    /// What it's doing; with how loud it is when `volume`, if that takes asking.
    fn look(&self, volume: bool) -> Result<Said>;
    fn close(&self) {}
}

/// A speaker that takes music over UPnP/DLNA.
struct Upnp {
    http: reqwest::blocking::Client,
    dev: Device,
    formats: String,
}

impl Upnp {
    fn open(core: &Core, dev: Device) -> Upnp {
        let mut me = Upnp { http: core.http.clone(), dev, formats: String::new() };
        me.formats = me.dev.formats.clone().and_then(|u| me.call(&u, "ConnectionManager", "GetProtocolInfo", &[]).ok()).map(|x| text(&x, "Sink").to_lowercase()).unwrap_or_default();
        me
    }

    /// One command to one of its services.
    fn call(&self, url: &str, service: &str, action: &str, args: &[(&str, String)]) -> Result<String> {
        let ns = format!("urn:schemas-upnp-org:service:{service}:1");
        let id = if service == "ConnectionManager" { "" } else { "<InstanceID>0</InstanceID>" };
        let args: String = args.iter().map(|(k, v)| format!("<{k}>{}</{k}>", esc(v))).collect();
        let body = format!(
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:{action} xmlns:u=\"{ns}\">{id}{args}</u:{action}></s:Body></s:Envelope>"
        );
        let r = self
            .http
            .post(url)
            .timeout(Duration::from_secs(8))
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            // (They hang up after each answer, some without saying so: a connection kept would be dead.)
            .header("Connection", "close")
            .header("SOAPACTION", format!("\"{ns}#{action}\""))
            .body(body)
            .send()
            .with_context(|| format!("Can't reach {}", self.dev.name))?;
        let ok = r.status().is_success();
        let x = r.text().unwrap_or_default();
        if !ok {
            let why = text(&x, "errorDescription");
            bail!("{} said no to {action}{}", self.dev.name, if why.is_empty() { String::new() } else { format!(" ({why})") });
        }
        Ok(x)
    }
    fn transport(&self, action: &str, args: &[(&str, String)]) -> Result<String> {
        self.call(&self.dev.transport, "AVTransport", action, args)
    }

    /// The song as the speaker's own display and app show it.
    fn describe(h: &Handed) -> String {
        let t = h.track;
        format!(
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"{}\" parentID=\"0\" restricted=\"1\"><dc:title>{}</dc:title><dc:creator>{}</dc:creator><upnp:artist>{}</upnp:artist><upnp:album>{}</upnp:album><upnp:albumArtURI>{}</upnp:albumArtURI><upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:{}:*\" duration=\"{}\">{}</res></item></DIDL-Lite>",
            esc(&t.queue_item_id),
            esc(&t.title),
            esc(&t.artist),
            esc(&t.artist),
            esc(&t.album),
            esc(&h.cover),
            h.kind,
            to_hms(t.duration * 1000),
            esc(&h.url)
        )
    }
}

impl Line for Upnp {
    fn formats(&self) -> &str {
        &self.formats
    }
    fn max_rate(&self) -> u64 {
        192_000
    }
    fn play(&self, h: &Handed, _from: u64) -> Result<bool> {
        self.transport("SetAVTransportURI", &[("CurrentURI", h.url.clone()), ("CurrentURIMetaData", Self::describe(h))])?;
        self.transport("Play", &[("Speed", "1".into())])?;
        Ok(false)
    }
    fn next(&self, h: &Handed) -> Result<()> {
        self.transport("SetNextAVTransportURI", &[("NextURI", h.url.clone()), ("NextURIMetaData", Self::describe(h))]).map(|_| ())
    }
    fn resume(&self) -> Result<bool> {
        self.transport("Play", &[("Speed", "1".into())]).map(|_| true)
    }
    fn pause(&self) -> Result<()> {
        self.transport("Pause", &[]).map(|_| ())
    }
    fn stop(&self) -> Result<()> {
        self.transport("Stop", &[]).map(|_| ())
    }
    fn seek(&self, ms: u64) -> Result<()> {
        self.transport("Seek", &[("Unit", "REL_TIME".into()), ("Target", to_hms(ms))]).map(|_| ())
    }
    fn volume(&self, percent: u32) -> Result<bool> {
        let Some(url) = &self.dev.volume else { return Ok(false) };
        self.call(url, "RenderingControl", "SetVolume", &[("Channel", "Master".into()), ("DesiredVolume", percent.to_string())])?;
        Ok(true)
    }
    fn look(&self, volume: bool) -> Result<Said> {
        let info = self.transport("GetTransportInfo", &[])?;
        let place = self.transport("GetPositionInfo", &[])?;
        let loud = self.dev.volume.as_ref().filter(|_| volume);
        Ok(Said {
            says: text(&info, "CurrentTransportState").to_uppercase(),
            uri: text(&place, "TrackURI"),
            rel: hms(&text(&place, "RelTime")),
            volume: loud.and_then(|u| self.call(u, "RenderingControl", "GetVolume", &[("Channel", "Master".into())]).ok()).and_then(|x| text(&x, "CurrentVolume").parse().ok()),
        })
    }
}

pub(crate) struct Speaker {
    core: Arc<Core>,
    name: String,
    line: Box<dyn Line>,
    /// The Plex server's address as in the songs' links, and as the speaker is to reach it.
    from: String,
    to: String,
    queue_id: String,
    play: Mutex<Play>,
    /// One command at a time.
    busy: Mutex<()>,
    /// Whether each entry of the queue handed over went as Plex's MP3.
    made: Mutex<HashMap<String, bool>>,
}

impl Speaker {
    /// Gets hold of the speaker, ready to play `queue`.
    pub(crate) fn open(core: Arc<Core>, p: &CastPlayer, queue: &PlexPlayQueue, repeat: u8) -> Result<Arc<Speaker>> {
        let line: Box<dyn Line> = if p.id.starts_with(GOOGLE) {
            Box::new(googlecast::GoogleCast::open(&p.name, &p.uris)?)
        } else {
            let dev = p.uris.iter().find_map(|u| core.speaker_at(u)).with_context(|| format!("{} isn't answering. Is it on and on the same network?", p.name))?;
            Box::new(Upnp::open(&core, dev))
        };
        let (from, to) = core.plex_address_for_speakers();
        let me = Speaker { core, name: p.name.clone(), line, from, to, queue_id: queue.id.clone(), play: Mutex::new(Play::default()), busy: Mutex::new(()), made: Mutex::default() };
        {
            let mut g = me.lock();
            g.tracks = queue.tracks.clone();
            g.order = queue.tracks.iter().map(|t| t.queue_item_id.clone()).collect();
            g.at = queue.selected.min(queue.tracks.len().saturating_sub(1));
            g.version = queue.version;
            g.shuffle = queue.shuffled;
            g.repeat = repeat;
            g.state = "buffering";
        }
        Ok(Arc::new(me))
    }

    fn lock(&self) -> MutexGuard<'_, Play> {
        crate::util::lock(&self.play)
    }

    fn takes(&self, kinds: &[&str]) -> bool {
        kinds.iter().any(|k| self.line.formats().contains(k))
    }
    /// The song's address for the speaker, and its kind: the original file when it can play that,
    /// else (or when `mp3`) Plex's MP3 conversion.
    fn hand<'a>(&self, t: &'a PlexTrack, mp3: bool) -> Handed<'a> {
        let c = t.codec.as_str();
        let (kind, known): (&'static str, bool) = match c {
            "flac" => ("audio/flac", self.takes(&["audio/flac", "audio/x-flac"])),
            "mp3" => (MP3, true),
            "aac" => ("audio/mp4", self.takes(&["audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac"])),
            "alac" => ("audio/mp4", self.takes(&["audio/alac", "audio/m4a", "audio/x-m4a"])),
            "vorbis" => ("audio/ogg", self.takes(&["audio/ogg", "application/ogg"])),
            c if c.starts_with("pcm") => ("audio/wav", self.takes(&["audio/wav", "audio/x-wav"]) && t.server_path.to_lowercase().ends_with(".wav")),
            _ => (MP3, false),
        };
        let fits = t.channels <= 2 && t.bit_depth <= 24 && (mp3 || self.rate(t) <= self.line.max_rate());
        let original = !mp3 && !t.stream_url.is_empty() && fits && (known || (self.line.formats().is_empty() && matches!(c, "flac" | "aac")));
        let (link, kind) = if original { (&t.stream_url, kind) } else { (&t.transcode_url, MP3) };
        crate::util::lock(&self.made).insert(t.queue_item_id.clone(), !original);
        // (A conversion of its own for each song, so lining one up doesn't end the one playing.)
        let own = if original { String::new() } else { format!("&session=plexora-{}", t.queue_item_id) };
        Handed { track: t, url: format!("{}{own}&{MARK}={}", self.reach(link), t.queue_item_id), kind, cover: self.reach(&t.art_url) }
    }
    /// Its sample rate. Plex's lists leave it out, so it's asked for where too high a one wouldn't play.
    fn rate(&self, t: &PlexTrack) -> u64 {
        if t.sample_rate > 0 || !matches!(t.codec.as_str(), "flac" | "pcm" | "wav") || self.line.max_rate() >= 192_000 {
            return t.sample_rate;
        }
        self.core.plex_track(&format!("/library/metadata/{}", t.key)).map_or(0, |t| t.sample_rate)
    }
    fn reach(&self, link: &str) -> String {
        match link.strip_prefix(self.from.as_str()) {
            Some(rest) if !self.from.is_empty() => format!("{}{rest}", self.to),
            _ => link.to_string(),
        }
    }
    /// Plays song `i` of the queue, from `offset` ms in.
    pub(crate) fn play_at(&self, i: usize, offset: u64) -> Result<()> {
        let _one = crate::util::lock(&self.busy);
        self.play_now(i, offset)
    }
    fn play_now(&self, i: usize, offset: u64) -> Result<()> {
        let t = {
            let mut g = self.lock();
            let t = g.tracks.get(i).cloned().context("That song isn't in the queue any more.")?;
            g.turn += 1;
            g.at = i;
            g.next = None;
            g.tried = false;
            g.given = None;
            g.sent = Some(Instant::now());
            g.heard = false;
            g.stopped = false;
            g.other = None;
            g.seek = None;
            g.state = "buffering";
            g.move_to(offset);
            t
        };
        let song = self.hand(&t, false);
        let there = match self.line.play(&song, offset) {
            Err(e) if e.is::<CantPlay>() && song.kind != MP3 => {
                crate::log::add("cast", &format!("{} didn't take \"{}\" as {}, so it gets MP3", self.name, t.title, song.kind));
                self.line.play(&self.hand(&t, true), offset)?
            }
            r => r?,
        };
        let mut g = self.lock();
        g.seek = (!there && offset > 1500).then_some(offset);
        g.sent = Some(Instant::now());
        g.turn += 1;
        Ok(())
    }
    pub(crate) fn start(&self, offset: u64) -> Result<()> {
        let at = self.lock().at;
        self.play_at(at, offset)
    }

    /// Lines up the song after this one.
    fn line_up(&self) {
        let _one = crate::util::lock(&self.busy);
        let (i, t, turn) = {
            let mut g = self.lock();
            if g.tried || !g.heard {
                return;
            }
            g.tried = true;
            let i = g.after(false);
            (i, i.and_then(|i| g.tracks.get(i).cloned()), g.turn)
        };
        let Some(t) = t else { return };
        let ok = self.line.next(&self.hand(&t, false)).is_ok();
        let mut g = self.lock();
        if ok {
            g.given = Some(t.queue_item_id);
            if g.turn == turn {
                g.next = i;
            }
        }
    }

    pub(crate) fn command(&self, cmd: &str, params: &[(String, String)]) -> Result<()> {
        let get = |k: &str| params.iter().find(|(n, _)| n == k).map(|(_, v)| v.as_str());
        let _one = crate::util::lock(&self.busy);
        let wake = |s: &'static str| {
            let mut g = self.lock();
            let p = g.now();
            g.move_to(p);
            g.state = s;
            g.turn += 1;
        };
        match cmd {
            "play" => {
                if self.line.resume()? {
                    wake("playing");
                } else {
                    let (at, ms) = {
                        let g = self.lock();
                        (g.at, g.now())
                    };
                    self.play_now(at, ms)?;
                }
            }
            "pause" => {
                self.line.pause()?;
                wake("paused");
            }
            "stop" => self.halt()?,
            "seekTo" => {
                let ms = get("offset").and_then(|v| v.parse().ok()).unwrap_or(0);
                self.seek(ms)?;
            }
            "skipNext" => {
                let next = self.lock().after(true);
                match next {
                    Some(i) => self.play_now(i, 0)?,
                    None => self.halt()?,
                }
            }
            "skipPrevious" => {
                let (i, back) = {
                    let g = self.lock();
                    (g.at, g.now() < 4000 && g.at > 0)
                };
                if back { self.play_now(i - 1, 0)? } else { self.play_now(i, 0)? }
            }
            "skipTo" => {
                let i = self.lock().index_of(get("playQueueItemID").unwrap_or("")).context("That song isn't in the queue any more.")?;
                self.play_now(i, 0)?;
            }
            "setParameters" => {
                if let Some(v) = get("volume").and_then(|v| v.parse::<u32>().ok()) {
                    if self.line.volume(v.min(100))? {
                        self.lock().volume = Some(v.min(100));
                    }
                }
                if let Some(r) = get("repeat").and_then(|v| v.parse::<u8>().ok()) {
                    let mut g = self.lock();
                    g.repeat = r.min(2);
                    g.next = None;
                    g.tried = false;
                }
                if let Some(on) = get("shuffle") {
                    self.shuffle(on == "1");
                }
            }
            _ => bail!("{} can't do that.", self.name),
        }
        Ok(())
    }
    fn halt(&self) -> Result<()> {
        {
            let mut g = self.lock();
            g.stopped = true;
            g.state = "stopped";
            g.turn += 1;
        }
        self.line.stop()
    }
    pub(crate) fn stop(&self) {
        let _one = crate::util::lock(&self.busy);
        let _ = self.halt();
    }
    fn seek(&self, ms: u64) -> Result<()> {
        self.line.seek(ms)?;
        let mut g = self.lock();
        g.move_to(ms);
        g.turn += 1;
        // (Some drop what was lined up when they jump.)
        g.next = None;
        g.tried = false;
        Ok(())
    }
    /// The songs after this one in a new order, or all back in the order they came.
    fn shuffle(&self, on: bool) {
        let mut g = self.lock();
        if g.shuffle == on || g.tracks.is_empty() {
            return;
        }
        g.shuffle = on;
        let at = g.at;
        if on {
            for i in (at + 2..g.tracks.len()).rev() {
                let mut b = [0u8; 8];
                let _ = getrandom::fill(&mut b);
                let j = at + 1 + (u64::from_le_bytes(b) % (i - at) as u64) as usize;
                g.tracks.swap(i, j);
            }
        } else {
            let item = g.tracks[at].queue_item_id.clone();
            let order = g.order.clone();
            g.tracks.sort_by_key(|t| order.iter().position(|o| *o == t.queue_item_id).unwrap_or(usize::MAX));
            g.at = g.index_of(&item).unwrap_or(0);
        }
        g.changed();
    }

    /// The queue as it plays here (its order is kept here, not on the server).
    pub(crate) fn queue(&self) -> PlexPlayQueue {
        let g = self.lock();
        PlexPlayQueue { id: self.queue_id.clone(), version: g.version, shuffled: g.shuffle, selected: g.at, tracks: g.tracks.clone() }
    }
    /// Songs added on the server, put in the queue here: after `after`, or at the end.
    pub(crate) fn added(&self, pq: PlexPlayQueue, after: Option<&str>) -> PlexPlayQueue {
        {
            let mut g = self.lock();
            let new: Vec<PlexTrack> = pq.tracks.into_iter().filter(|t| g.index_of(&t.queue_item_id).is_none()).collect();
            let i = after.and_then(|a| g.index_of(a)).map_or(g.tracks.len(), |i| i + 1);
            let o = after.and_then(|a| g.order.iter().position(|x| x == a)).map_or(g.order.len(), |i| i + 1);
            let ids: Vec<String> = new.iter().map(|t| t.queue_item_id.clone()).collect();
            if i <= g.at {
                g.at += new.len();
            }
            g.order.splice(o..o, ids);
            g.tracks.splice(i..i, new);
            g.changed();
        }
        self.queue()
    }
    pub(crate) fn removed(&self, item: &str) -> PlexPlayQueue {
        {
            let mut g = self.lock();
            if let Some(i) = g.index_of(item).filter(|i| *i != g.at) {
                g.tracks.remove(i);
                g.order.retain(|x| x != item);
                if i < g.at {
                    g.at -= 1;
                }
                g.changed();
            }
        }
        self.queue()
    }

    /// Asks the speaker what it's doing, goes on to the next song when it's time, and says what's
    /// playing. Called about once a second.
    pub(crate) fn look(&self, volume: bool) -> Result<Look> {
        let turn = self.lock().turn;
        let Said { says, uri, rel, volume: vol } = self.line.look(volume)?;
        let item = uri.split_once(&format!("{MARK}=")).map(|(_, r)| r.chars().take_while(|c| c.is_ascii_alphanumeric()).collect::<String>());
        let mut go: Option<usize> = None;
        let mut jump = None;
        let mut over = false;
        {
            let mut g = self.lock();
            if g.turn != turn {
                return Ok(Look::Playing(self.timeline(&g))); // (asked before a command, so out of date)
            }
            if vol.is_some() {
                g.volume = vol;
            }
            let young = g.sent.is_some_and(|t| t.elapsed() < GRACE);
            let playing = says == "PLAYING";
            match item.as_deref().and_then(|i| g.index_of(i)) {
                Some(i) if i == g.at => {
                    g.other = None;
                    let dur = g.duration();
                    let was = g.now();
                    if playing && g.heard && dur > 0 && was + 6000 >= dur && rel.is_some_and(|r| r + 6000 < was) {
                        // The same song again: repeated, or not any more.
                        if g.next == Some(i) { self.moved_on(&mut g, i) } else if g.given == item { over = g.after(false).is_none() }
                    }
                    if playing {
                        g.heard = true;
                    }
                }
                // On to the one lined up, but it's not to play after all.
                Some(_) if playing && g.next.is_none() && g.tried && g.given == item => over = true,
                // On to another by itself: the one lined up, or one picked on the speaker or in its app.
                Some(i) if playing && (g.next == Some(i) || !young) => {
                    g.other = None;
                    self.moved_on(&mut g, i);
                }
                Some(_) => {}
                // One of ours that's been taken out of the queue since it was lined up: not that one.
                None if playing && item.is_some() && g.heard => match g.after(false) {
                    Some(i) => go = Some(i),
                    None => over = true,
                },
                None if item.is_some() => {}
                None if playing && !uri.is_empty() && !young => {
                    let since = *g.other.get_or_insert_with(Instant::now);
                    if since.elapsed() > Duration::from_secs(4) {
                        self.line.close();
                        return Ok(Look::Taken);
                    }
                }
                None => {}
            }
            let ours = item.as_deref().is_some_and(|i| g.tracks.get(g.at).is_some_and(|t| t.queue_item_id == i));
            match says.as_str() {
                _ if g.stopped => {}
                "PLAYING" if ours => {
                    if g.state != "playing" {
                        let p = g.now();
                        g.state = "playing";
                        g.move_to(p);
                    }
                    if let Some(r) = rel {
                        // Whole seconds, so ours runs on unless it's off by more. Just after a song
                        // starts, some still say where the last one was.
                        let new = g.sent.is_some_and(|t| t.elapsed() < Duration::from_secs(4)) && g.seek.is_none();
                        let p = g.now();
                        if (p / 1000).abs_diff(r / 1000) > 1 && !(new && r > p) {
                            g.move_to(r);
                        }
                    }
                    jump = g.seek.take();
                }
                "PAUSED_PLAYBACK" if g.heard => {
                    let p = rel.unwrap_or_else(|| g.now());
                    g.state = "paused";
                    g.move_to(p);
                }
                "STOPPED" | "NO_MEDIA_PRESENT" if g.heard => {
                    // At its end, with nothing lined up (or it doesn't do that): the next is sent now.
                    let dur = g.duration();
                    let ended = dur == 0 || g.now() + 5000 >= dur;
                    match g.after(false).filter(|_| ended) {
                        Some(i) => go = Some(i),
                        None => {
                            g.state = "stopped";
                            g.stopped = true;
                        }
                    }
                }
                "STOPPED" | "NO_MEDIA_PRESENT" if !young => {
                    let name = g.tracks.get(g.at).map(|t| t.title.clone()).unwrap_or_default();
                    crate::log::add("cast", &format!("{} didn't start \"{name}\"", self.name));
                    // It couldn't play it: on to the next, but not round and round.
                    match (g.at + 1 < g.tracks.len()).then_some(g.at + 1) {
                        Some(i) => go = Some(i),
                        None => {
                            g.state = "stopped";
                            g.stopped = true;
                        }
                    }
                }
                _ => {}
            }
        }
        if over {
            self.stop();
        } else if let Some(i) = go {
            self.play_at(i, 0)?;
        } else if let Some(ms) = jump {
            let _one = crate::util::lock(&self.busy);
            let _ = self.seek(ms);
        } else {
            let ready = {
                let g = self.lock();
                g.state == "playing" && g.heard && !g.tried && g.seek.is_none()
            };
            if ready {
                self.line_up();
            }
        }
        let g = self.lock();
        Ok(Look::Playing(self.timeline(&g)))
    }
    fn moved_on(&self, g: &mut Play, i: usize) {
        g.at = i;
        g.next = None;
        g.tried = false;
        g.given = None;
        g.heard = true;
        g.sent = Some(Instant::now());
        g.state = "playing";
        g.move_to(0);
    }

    fn timeline(&self, g: &Play) -> Timeline {
        let t = g.tracks.get(g.at).cloned().unwrap_or_default();
        let converted = crate::util::lock(&self.made).get(&t.queue_item_id).copied();
        Timeline {
            converted,
            state: g.state.to_string(),
            time: g.now(),
            duration: t.duration * 1000,
            key: t.key,
            item_id: t.queue_item_id,
            queue_id: self.queue_id.clone(),
            queue_version: g.version,
            volume: g.volume,
            shuffle: g.shuffle,
            repeat: g.repeat,
        }
    }
    pub(crate) fn now(&self) -> CastNow {
        let g = self.lock();
        let t = g.tracks.get(g.at).cloned().unwrap_or_default();
        CastNow {
            title: t.title,
            artist: t.artist,
            album: t.album,
            art_url: t.art_url,
            // (paused, not gone, between songs: the notification stays, and the phone awake)
            state: match g.state { "stopped" => "stopped", "paused" => "paused", _ => "playing" }.into(),
            pos: g.now() as f64 / 1000.0,
            dur: t.duration as f64,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{BufRead, BufReader, Read, Write};
    use std::net::TcpListener;

    const WIIM: &str = r#"<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device>
        <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>WiiM Pro</friendlyName>
        <manufacturer>Linkplay Technology Inc.</manufacturer><modelName>WiiM Pro Receiver</modelName><UDN>uuid:FF98-1</UDN><serviceList>
        <service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/upnp/control/rendertransport1</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/upnp/control/renderconnmgr1</controlURL></service>
        <service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/upnp/control/rendercontrol1</controlURL></service>
        </serviceList></device></root>"#;

    #[test]
    fn reads_a_speakers_description() {
        let d = parse_device(WIIM, "http://192.168.1.9:49152/description.xml").unwrap();
        assert_eq!((d.name.as_str(), d.model.as_str(), d.udn.as_str()), ("WiiM Pro", "WiiM Pro Receiver", "uuid:FF98-1"));
        assert_eq!(d.transport, "http://192.168.1.9:49152/upnp/control/rendertransport1");
        assert!(d.volume.unwrap().ends_with("/rendercontrol1"));
        // Not one that plays, a Plex app, or one that sends commands somewhere else.
        assert!(parse_device(&WIIM.replace("MediaRenderer", "MediaServer"), "http://192.168.1.9/d.xml").is_none());
        assert!(parse_device(&WIIM.replace("Linkplay Technology Inc.", "Plex, Inc."), "http://192.168.1.9/d.xml").is_none());
        assert!(parse_device(&WIIM.replace("/upnp/control/rendertransport1", "http://evil.example/x"), "http://192.168.1.9/d.xml").is_none());
        assert_eq!((hms("0:03:25"), hms("00:00:07.500"), hms("NOT_IMPLEMENTED")), (Some(205_000), Some(7_500), None));
        assert_eq!((to_hms(3_725_999).as_str(), text("<a><Res>x</Res><R b='1'>A &amp;amp; B</R></a>", "R").as_str()), ("01:02:05", "A &amp; B"));
    }

    /// A pretend speaker: what it's playing, what's lined up, and every command it got.
    #[derive(Default)]
    struct Fake {
        uri: String,
        next: String,
        state: String,
        rel: u64,
        volume: u32,
        log: Vec<String>,
        no_next: bool,
    }
    fn fake(f: Arc<Mutex<Fake>>) -> String {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = format!("http://{}", l.local_addr().unwrap());
        std::thread::spawn(move || {
            for s in l.incoming().flatten() {
                let mut r = BufReader::new(s.try_clone().unwrap());
                let (mut first, mut len, mut action) = (String::new(), 0usize, String::new());
                let _ = r.read_line(&mut first);
                loop {
                    let mut h = String::new();
                    if r.read_line(&mut h).unwrap_or(0) <= 2 {
                        break;
                    }
                    let low = h.to_lowercase();
                    if let Some(v) = low.strip_prefix("content-length:") {
                        len = v.trim().parse().unwrap_or(0);
                    }
                    if low.starts_with("soapaction:") {
                        action = h.rsplit('#').next().unwrap_or("").trim().trim_matches('"').to_string();
                    }
                }
                let mut b = vec![0; len];
                let _ = r.read_exact(&mut b);
                let b = String::from_utf8_lossy(&b).into_owned();
                let mut g = f.lock().unwrap();
                let mut status = "200 OK";
                let arg = |n: &str| text(&b, n);
                let out = match action.as_str() {
                    "" => WIIM.to_string(),
                    "GetProtocolInfo" => "<Sink>http-get:*:audio/flac:*,http-get:*:audio/mpeg:*</Sink>".into(),
                    "GetTransportInfo" => format!("<CurrentTransportState>{}</CurrentTransportState>", g.state),
                    "GetPositionInfo" => format!("<TrackURI>{}</TrackURI><RelTime>{}</RelTime>", esc(&g.uri), to_hms(g.rel)),
                    "GetVolume" => format!("<CurrentVolume>{}</CurrentVolume>", g.volume),
                    a => {
                        let what = [arg("CurrentURI"), arg("NextURI"), arg("Target"), arg("DesiredVolume")].concat();
                        g.log.push(format!("{a} {what}"));
                        match a {
                            "SetAVTransportURI" => { g.uri = arg("CurrentURI"); g.next.clear(); g.rel = 0; g.state = "STOPPED".into(); }
                            "SetNextAVTransportURI" if g.no_next => status = "500 Internal Server Error",
                            "SetNextAVTransportURI" => g.next = arg("NextURI"),
                            "Play" => g.state = "PLAYING".into(),
                            "Pause" => g.state = "PAUSED_PLAYBACK".into(),
                            "Stop" => g.state = "STOPPED".into(),
                            "Seek" => g.rel = hms(&arg("Target")).unwrap(),
                            "SetVolume" => g.volume = arg("DesiredVolume").parse().unwrap(),
                            _ => {}
                        }
                        String::new()
                    }
                };
                let mut s = s;
                let _ = write!(s, "HTTP/1.1 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{out}", out.len());
            }
        });
        addr
    }

    fn song(n: u32, codec: &str) -> PlexTrack {
        PlexTrack {
            key: format!("10{n}"),
            queue_item_id: format!("90{n}"),
            title: format!("Song {n} & co"),
            duration: 100,
            codec: codec.into(),
            channels: 2,
            sample_rate: 44100,
            stream_url: format!("https://far.example/parts/{n}?X-Plex-Token=t"),
            transcode_url: format!("https://far.example/mp3/{n}?X-Plex-Token=t"),
            ..Default::default()
        }
    }
    fn speaker(f: &Arc<Mutex<Fake>>, repeat: u8) -> (Speaker, crate::testkit::Sandbox) {
        let mut sb = crate::testkit::Sandbox::new("speaker");
        let core = Arc::new(sb.core.take().unwrap());
        let at = format!("{}/d.xml", fake(f.clone()));
        let p = CastPlayer { id: "upnp:x".into(), name: "WiiM Pro".into(), uris: vec![at], ..Default::default() };
        let q = PlexPlayQueue { id: "55".into(), version: 1, tracks: vec![song(1, "flac"), song(2, "opus"), song(3, "flac"), song(4, "mp3")], ..Default::default() };
        let mut s = Arc::into_inner(Speaker::open(core, &p, &q, repeat).unwrap()).unwrap();
        s.from = "https://far.example".into();
        s.to = "http://192.168.1.2:32400".into();
        (s, sb)
    }
    fn look(s: &Speaker) -> Timeline {
        match s.look(true).unwrap() {
            Look::Playing(t) => t,
            Look::Taken => panic!("taken"),
        }
    }

    #[test]
    fn walks_through_the_queue() {
        let f = Arc::new(Mutex::new(Fake { volume: 30, ..Default::default() }));
        let (s, _sb) = speaker(&f, 0);
        s.start(61_000).unwrap();
        // The original, from the server's address at home, named so it's known again.
        assert_eq!(f.lock().unwrap().uri, "http://192.168.1.2:32400/parts/1?X-Plex-Token=t&plexoraItem=901");
        // Playing: it goes to where the song was, then lines up the next (as MP3: it doesn't take Opus).
        let t = look(&s);
        assert_eq!((t.state.as_str(), t.item_id.as_str(), t.volume), ("playing", "901", Some(30)));
        assert_eq!(t.converted, Some(false));
        assert!(f.lock().unwrap().log.contains(&"Seek 00:01:01".to_string()));
        look(&s);
        assert!(f.lock().unwrap().next.starts_with("http://192.168.1.2:32400/mp3/2?"), "{}", f.lock().unwrap().next);
        // It goes on by itself: known, from the start, and the one after lined up.
        {
            let mut g = f.lock().unwrap();
            g.uri = std::mem::take(&mut g.next);
            g.rel = 0;
        }
        let t = look(&s);
        assert_eq!((t.item_id.as_str(), t.time < 1500), ("902", true));
        look(&s);
        assert!(f.lock().unwrap().next.contains("plexoraItem=903"));
        // Taking out the next song lines up the one after it.
        assert_eq!(s.removed("903").tracks.len(), 3);
        look(&s);
        assert!(f.lock().unwrap().next.contains("plexoraItem=904"));
        // Lined up all the same, and playing: it's taken off again.
        {
            let mut g = f.lock().unwrap();
            g.uri = g.uri.replace("=902", "=903");
        }
        assert_eq!(look(&s).item_id, "904");
        s.command("skipTo", &[("playQueueItemID".into(), "902".into())]).unwrap();
        look(&s);
        // Skipping, back (from near the start), and a song picked in the queue.
        s.command("skipNext", &[]).unwrap();
        assert_eq!(look(&s).item_id, "904");
        s.command("skipPrevious", &[]).unwrap();
        assert_eq!(look(&s).item_id, "902");
        s.command("skipTo", &[("playQueueItemID".into(), "901".into())]).unwrap();
        assert_eq!(look(&s).item_id, "901");
        // Pause, volume, seek.
        s.command("pause", &[]).unwrap();
        assert_eq!(look(&s).state, "paused");
        s.command("setParameters", &[("volume".into(), "12".into())]).unwrap();
        assert_eq!(look(&s).volume, Some(12));
        s.command("play", &[]).unwrap();
        s.command("seekTo", &[("offset".into(), "40000".into())]).unwrap();
        assert!((40_000..42_000).contains(&look(&s).time));
        // Past the last song it stops.
        s.command("skipTo", &[("playQueueItemID".into(), "904".into())]).unwrap();
        look(&s);
        s.command("skipNext", &[]).unwrap();
        assert_eq!(look(&s).state, "stopped");
    }

    #[test]
    fn goes_on_without_lining_up_and_repeats() {
        let f = Arc::new(Mutex::new(Fake { no_next: true, ..Default::default() }));
        let (s, _sb) = speaker(&f, 2);
        s.command("skipTo", &[("playQueueItemID".into(), "904".into())]).unwrap();
        look(&s);
        // Stopped part way (on the speaker): it stays stopped.
        s.command("seekTo", &[("offset".into(), "98000".into())]).unwrap();
        look(&s);
        // Stopped at its end: round to the first again.
        f.lock().unwrap().state = "STOPPED".into();
        assert_eq!(look(&s).item_id, "901");
        look(&s);
        f.lock().unwrap().state = "STOPPED".into();
        let t = look(&s);
        assert_eq!((t.state.as_str(), t.item_id.as_str()), ("stopped", "901"));
    }

    #[test]
    fn stops_what_is_not_to_follow() {
        let f = Arc::new(Mutex::new(Fake::default()));
        let (s, _sb) = speaker(&f, 2);
        // The last song, with the first lined up after it (repeat): repeat off, so it ends there.
        s.command("skipTo", &[("playQueueItemID".into(), "904".into())]).unwrap();
        look(&s);
        look(&s);
        assert!(f.lock().unwrap().next.contains("plexoraItem=901"));
        s.command("setParameters", &[("repeat".into(), "0".into())]).unwrap();
        look(&s);
        {
            let mut g = f.lock().unwrap();
            g.uri = std::mem::take(&mut g.next);
        }
        let t = look(&s);
        assert_eq!((t.state.as_str(), t.item_id.as_str(), f.lock().unwrap().state.as_str()), ("stopped", "904", "STOPPED"));
        // Another app plays something: left to it.
        s.command("skipTo", &[("playQueueItemID".into(), "901".into())]).unwrap();
        look(&s);
        f.lock().unwrap().uri = "http://radio.example/live".into();
        s.lock().sent = Instant::now().checked_sub(GRACE);
        assert!(matches!(s.look(false).unwrap(), Look::Playing(_)));
        s.lock().other = Instant::now().checked_sub(Duration::from_secs(9));
        assert!(matches!(s.look(false).unwrap(), Look::Taken));
    }

    #[test]
    fn shuffles_what_is_left_and_back() {
        let f = Arc::new(Mutex::new(Fake::default()));
        let (s, _sb) = speaker(&f, 0);
        s.command("skipTo", &[("playQueueItemID".into(), "902".into())]).unwrap();
        let ids = |q: PlexPlayQueue| q.tracks.into_iter().map(|t| t.queue_item_id).collect::<Vec<_>>();
        let v = s.queue().version;
        s.command("setParameters", &[("shuffle".into(), "1".into())]).unwrap();
        let q = s.queue();
        assert!(q.version > v && q.shuffled && q.selected == 1);
        assert_eq!(ids(q)[..2], ["901", "902"]);
        // Play next, while shuffled.
        let more = PlexPlayQueue { tracks: vec![song(1, "flac"), song(5, "flac")], ..Default::default() };
        assert_eq!(ids(s.added(more, Some("902")))[1..3], ["902", "905"]);
        s.command("setParameters", &[("shuffle".into(), "0".into())]).unwrap();
        let q = s.queue();
        assert_eq!(q.selected, 1);
        assert_eq!(ids(q), ["901", "902", "905", "903", "904"]);
    }

    /// On a real speaker, by hand: PLEXORA_SPEAKER is its description's address, PLEXORA_FAKE_PLEX
    /// a pretend Plex server with a short queue of quiet songs.
    #[test]
    #[ignore]
    fn on_a_real_speaker() {
        let (Ok(at), Ok(server)) = (std::env::var("PLEXORA_SPEAKER"), std::env::var("PLEXORA_FAKE_PLEX")) else { return };
        let mut sb = crate::testkit::Sandbox::new("real-speaker");
        let core = Arc::new(sb.core.take().unwrap());
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.client_id = "me".into();
            s.plex.server_url = server;
        })
        .unwrap();
        let found = core.speakers();
        println!("found: {:?}", found.iter().map(|p| (&p.name, &p.product, &p.uris)).collect::<Vec<_>>());
        let p = found.into_iter().find(|p| p.uris.contains(&at)).expect("the speaker is found");
        let begun = Instant::now();
        let say = move |v: serde_json::Value| println!("{:6.2} {} {} {:>6} ms  item {} v{} {}", begun.elapsed().as_secs_f32(), v["state"], v["key"], v["time"], v["item_id"], v["queue_version"], if v["gone"] == true { "GONE" } else { "" });
        let cast = crate::cast::Cast::new(core, Arc::new(move |n: &str, v: serde_json::Value| if n == "cast" { say(v) }));
        let wait = |s: u64| std::thread::sleep(Duration::from_secs(s));
        let keys: Vec<String> = ["1", "2", "3"].map(String::from).to_vec();
        cast.start(p, keys, 0, 3000, false, 0).unwrap();
        wait(13); // through the end of the first (12 s long, from 3 s) into the second
        println!("-- pause");
        cast.command("pause", &[]).unwrap();
        wait(3);
        println!("-- play");
        cast.command("play", &[]).unwrap();
        wait(3);
        println!("-- next");
        cast.command("skipNext", &[]).unwrap();
        wait(5);
        println!("-- previous");
        cast.command("skipPrevious", &[]).unwrap();
        wait(4);
        println!("-- third taken out of the queue");
        cast.remove("903").unwrap();
        wait(17); // the second ends; nothing after it
        cast.stop(true);
        wait(1);
    }
}
