//! Google's speakers, Chromecasts, and what else has Google Cast built in (many TVs and speakers),
//! as speakers to play on (speakers.rs). They're spoken to directly: messages over TLS, played by
//! the player that's on all of them (Google's "default media receiver"). The Kotlin app does the
//! same (GoogleCast.kt).

use std::collections::HashMap;
use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use anyhow::{anyhow, bail, Result};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, ClientConnection, DigitallySignedStruct, SignatureScheme, StreamOwned};
use serde_json::{json, Value};

use crate::speakers::{CantPlay, Handed, Line, Said};

// ---------- finding them ----------

/// A Google Cast device (or a group of them) as it announces itself.
#[derive(Clone, Debug, PartialEq)]
pub(crate) struct Device {
    pub id: String,
    pub name: String,
    pub model: String,
    can: u32,
    pub host: Ipv4Addr,
    pub port: u16,
}

impl Device {
    /// It has a screen.
    pub(crate) fn screen(&self) -> bool {
        self.can & 1 != 0
    }
    pub(crate) fn group(&self) -> bool {
        self.can & 32 != 0 || self.model == "Google Cast Group"
    }
}

fn u16_at(p: &[u8], at: usize) -> Option<usize> {
    Some((*p.get(at)? as usize) << 8 | *p.get(at + 1)? as usize)
}

/// The name at `at`, and where what follows it begins.
fn name_at(p: &[u8], mut at: usize) -> Option<(String, usize)> {
    let mut parts = Vec::new();
    let mut end = None;
    let mut jumps = 0;
    loop {
        let n = *p.get(at)? as usize;
        if n >= 0xc0 {
            end = end.or(Some(at + 2));
            jumps += 1;
            if jumps > 20 {
                return None;
            }
            at = u16_at(p, at)? & 0x3fff;
        } else if n == 0 {
            return Some((parts.join("."), end.unwrap_or(at + 1)));
        } else {
            parts.push(String::from_utf8_lossy(p.get(at + 1..at + 1 + n)?).into_owned());
            at += 1 + n;
        }
    }
}

/// The Google Cast devices in an mDNS answer, which came from `from`.
pub(crate) fn devices(p: &[u8], from: Ipv4Addr) -> Vec<Device> {
    let mut places: Vec<(String, String, u16)> = Vec::new();
    let mut texts: HashMap<String, HashMap<String, String>> = HashMap::new();
    let mut hosts: HashMap<String, Ipv4Addr> = HashMap::new();
    // (None: cut off, or not an answer. What was read before that counts.)
    let mut read = || -> Option<()> {
        let mut at = 12;
        for _ in 0..u16_at(p, 4)? {
            at = name_at(p, at)?.1 + 4;
        }
        for _ in 0..u16_at(p, 6)? + u16_at(p, 8)? + u16_at(p, 10)? {
            let (who, rest) = name_at(p, at)?;
            let data = rest + 10;
            let d = p.get(data..data + u16_at(p, rest + 8)?)?;
            match u16_at(p, rest)? {
                1 => {
                    if let Ok(ip) = <[u8; 4]>::try_from(d) {
                        hosts.insert(who.to_lowercase(), ip.into());
                    }
                }
                16 => {
                    let mut said = HashMap::new();
                    let mut i = 0;
                    while i < d.len() {
                        let end = (i + 1 + d[i] as usize).min(d.len());
                        let s = String::from_utf8_lossy(&d[i + 1..end]).into_owned();
                        let (k, v) = s.split_once('=').unwrap_or((&s, ""));
                        said.entry(k.to_lowercase()).or_insert_with(|| v.to_string());
                        i = end;
                    }
                    texts.insert(who, said);
                }
                33 => places.push((who, name_at(p, data + 6)?.0, u16_at(p, data + 4)? as u16)),
                _ => {}
            }
            at = data + d.len();
        }
        Some(())
    };
    let _ = read();
    let mut out = Vec::new();
    for (who, host, port) in places {
        let Some(t) = texts.get(&who) else { continue };
        let get = |k: &str| t.get(k).cloned().unwrap_or_default();
        if !who.to_lowercase().ends_with("._googlecast._tcp.local") || get("id").is_empty() || port == 0 {
            continue;
        }
        let (name, model) = (get("fn"), get("md"));
        out.push(Device {
            id: get("id"),
            name: if name.is_empty() { model.clone() } else { name },
            model,
            can: get("ca").parse().unwrap_or(0),
            host: hosts.get(&host.to_lowercase()).copied().unwrap_or(from),
            port,
        });
    }
    out
}

// ---------- the messages ----------

/// A message as the devices send and take them (a protobuf with these fields).
#[derive(Clone, Debug, Default, PartialEq)]
struct Message {
    from: String,
    to: String,
    about: String,
    text: String,
}

impl Message {
    fn bytes(&self) -> Vec<u8> {
        let mut b = vec![0x08, 0]; // the protocol's version
        let text = |b: &mut Vec<u8>, field: u8, s: &str| {
            b.push(field << 3 | 2);
            let mut n = s.len();
            while n > 0x7f {
                b.push((n & 0x7f) as u8 | 0x80);
                n >>= 7;
            }
            b.push(n as u8);
            b.extend_from_slice(s.as_bytes());
        };
        text(&mut b, 2, &self.from);
        text(&mut b, 3, &self.to);
        text(&mut b, 4, &self.about);
        b.extend_from_slice(&[0x28, 0]); // its content is text
        text(&mut b, 6, &self.text);
        b
    }

    fn read(b: &[u8]) -> Option<Message> {
        fn number(b: &[u8], at: &mut usize) -> Option<u64> {
            let mut v = 0u64;
            for shift in (0..64).step_by(7) {
                let n = *b.get(*at)?;
                *at += 1;
                v |= u64::from(n & 0x7f) << shift;
                if n & 0x80 == 0 {
                    return Some(v);
                }
            }
            None
        }
        let mut m = Message::default();
        let mut at = 0;
        while at < b.len() {
            let tag = number(b, &mut at)?;
            match tag & 7 {
                0 => {
                    number(b, &mut at)?;
                }
                1 => at += 8,
                5 => at += 4,
                2 => {
                    let n = usize::try_from(number(b, &mut at)?).ok()?;
                    let s = String::from_utf8_lossy(b.get(at..at.checked_add(n)?)?).into_owned();
                    at += n;
                    match tag >> 3 {
                        2 => m.from = s,
                        3 => m.to = s,
                        4 => m.about = s,
                        6 => m.text = s,
                        _ => {}
                    }
                }
                _ => return None,
            }
        }
        Some(m)
    }
}

/// Each device has a certificate that it made itself, so there's nothing to check it against. (It's
/// only ever used for an address on the home network, as with the speakers that have no TLS at all.)
#[derive(Debug)]
struct OwnCertificate;

impl ServerCertVerifier for OwnCertificate {
    fn verify_server_cert(&self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime) -> Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }
    fn verify_tls12_signature(&self, _: &[u8], _: &CertificateDer<'_>, _: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        Ok(HandshakeSignatureValid::assertion())
    }
    fn verify_tls13_signature(&self, _: &[u8], _: &CertificateDer<'_>, _: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        Ok(HandshakeSignatureValid::assertion())
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        rustls::crypto::ring::default_provider().signature_verification_algorithms.supported_schemes()
    }
}

/// Why a message didn't get through: the connection is gone, or the device took too long.
#[derive(Debug)]
struct Lost {
    slow: bool,
}
impl std::fmt::Display for Lost {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(if self.slow { "it didn't answer in time" } else { "the connection was lost" })
    }
}
impl std::error::Error for Lost {}

fn lost(e: std::io::Error) -> anyhow::Error {
    Lost { slow: matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) }.into()
}

/// The connection to a device: messages, each after its length, over TLS.
struct Wire(StreamOwned<ClientConnection, TcpStream>);

impl Wire {
    fn open(at: SocketAddr) -> Result<Wire> {
        let tcp = TcpStream::connect_timeout(&at, Duration::from_secs(4)).map_err(lost)?;
        tcp.set_read_timeout(Some(Duration::from_secs(8))).map_err(lost)?;
        tcp.set_write_timeout(Some(Duration::from_secs(8))).map_err(lost)?;
        let _ = tcp.set_nodelay(true);
        let config = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_safe_default_protocol_versions()?
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(OwnCertificate))
            .with_no_client_auth();
        let tls = ClientConnection::new(Arc::new(config), ServerName::IpAddress(at.ip().into()))?;
        Ok(Wire(StreamOwned::new(tls, tcp)))
    }
    fn send(&mut self, m: &Message) -> Result<()> {
        let b = m.bytes();
        let mut all = (b.len() as u32).to_be_bytes().to_vec();
        all.extend(b);
        self.0.write_all(&all).and_then(|()| self.0.flush()).map_err(lost)
    }
    /// The next message, waiting until `end` for it. After a timeout this connection is of no use any more.
    fn read(&mut self, end: Instant) -> Result<Message> {
        let left = end.checked_duration_since(Instant::now()).filter(|d| !d.is_zero()).ok_or(Lost { slow: true })?;
        self.0.sock.set_read_timeout(Some(left)).map_err(lost)?;
        let mut n = [0u8; 4];
        self.0.read_exact(&mut n).map_err(lost)?;
        let n = u32::from_be_bytes(n) as usize;
        if n > 1 << 20 {
            return Err(Lost { slow: false }.into());
        }
        let mut b = vec![0; n];
        self.0.read_exact(&mut b).map_err(lost)?;
        Message::read(&b).ok_or_else(|| Lost { slow: false }.into())
    }
}

// ---------- playing on one ----------

const ME: &str = "sender-0";
const DEVICE: &str = "receiver-0";
const CONNECTION: &str = "urn:x-cast:com.google.cast.tp.connection";
const HEARTBEAT: &str = "urn:x-cast:com.google.cast.tp.heartbeat";
const RECEIVER: &str = "urn:x-cast:com.google.cast.receiver";
const MEDIA: &str = "urn:x-cast:com.google.cast.media";
/// Google's own player for any app's music.
const PLAYER: &str = "CC1AD845";
const ANSWER: Duration = Duration::from_secs(8);
/// Starting its player, or a song.
const START: Duration = Duration::from_secs(20);

#[derive(Default)]
struct State {
    wire: Option<Wire>,
    asked: u64,
    /// Our player there: where it takes messages, and its session. None while it isn't running.
    player: Option<String>,
    session: String,
    /// What runs there instead, if anything does.
    other: String,
    volume: Option<u32>,
    /// What it plays, as it last said.
    media: Option<i64>,
    says: String,
    address: String,
    position: u64,
    item: Option<i64>,
    /// The songs of its queue that it has told of: their numbers there, and addresses, in order.
    queue: Vec<(i64, String)>,
}

/// A Google Cast device. It's asked and answers over one connection, made again when it's lost.
pub(crate) struct GoogleCast {
    name: String,
    at: Vec<SocketAddr>,
    state: Mutex<State>,
}

fn s(v: &Value) -> &str {
    v.as_str().unwrap_or("")
}

impl State {
    fn close(&mut self) {
        self.wire = None;
        self.player = None;
    }
    fn tell(&mut self, to: &str, about: &str, what: &Value) -> Result<()> {
        let m = Message { from: ME.into(), to: to.into(), about: about.into(), text: what.to_string() };
        self.wire.as_mut().ok_or(Lost { slow: false })?.send(&m)
    }

    /// The next thing it says, taken note of.
    fn next(&mut self, end: Instant) -> Result<Value> {
        let m = self.wire.as_mut().ok_or(Lost { slow: false })?.read(end)?;
        let said: Value = serde_json::from_str(&m.text).unwrap_or_default();
        let ours = self.player.as_deref() == Some(m.from.as_str());
        match (m.about.as_str(), s(&said["type"])) {
            (HEARTBEAT, "PING") => self.tell(&m.from, HEARTBEAT, &json!({"type": "PONG"}))?,
            (CONNECTION, "CLOSE") if m.from == DEVICE => return Err(Lost { slow: false }.into()),
            (CONNECTION, "CLOSE") if ours => self.player = None,
            (RECEIVER, "RECEIVER_STATUS") => self.running(&said["status"])?,
            (MEDIA, "MEDIA_STATUS") if ours => self.playing(&said["status"][0]),
            _ => {}
        }
        Ok(said)
    }

    fn running(&mut self, st: &Value) -> Result<()> {
        if let Some(v) = st["volume"]["level"].as_f64() {
            self.volume = Some((v * 100.0).round().clamp(0.0, 100.0) as u32);
        }
        let app = st["applications"].as_array().and_then(|a| a.iter().find(|a| a["isIdleScreen"] != true));
        let at = app.map_or("", |a| s(&a["transportId"])).to_string();
        if app.is_some_and(|a| s(&a["sessionId"]) == self.session) && !at.is_empty() {
            self.other.clear();
            if self.player.as_ref() != Some(&at) {
                self.join(at)?;
            }
        } else {
            self.other = app.map(|a| [s(&a["displayName"]), s(&a["appId"])].into_iter().find(|x| !x.is_empty()).unwrap_or("app").to_string()).unwrap_or_default();
            self.player = None;
        }
        Ok(())
    }
    fn join(&mut self, at: String) -> Result<()> {
        self.media = None;
        self.says = "IDLE".into();
        self.tell(&at, CONNECTION, &json!({"type": "CONNECT"}))?;
        self.player = Some(at);
        Ok(())
    }

    fn playing(&mut self, st: &Value) {
        if !st.is_object() {
            self.media = None;
            self.says = "IDLE".into();
            return;
        }
        self.media = st["mediaSessionId"].as_i64();
        self.says = s(&st["playerState"]).to_string();
        // (between two songs)
        if self.says == "IDLE" && (st["extendedStatus"]["playerState"] == "LOADING" || st["loadingItemId"].is_number()) {
            self.says = "BUFFERING".into();
        }
        if let Some(t) = st["currentTime"].as_f64() {
            self.position = (t.max(0.0) * 1000.0) as u64;
        }
        if let Some(items) = st["items"].as_array().filter(|i| !i.is_empty()) {
            let known: HashMap<i64, String> = self.queue.drain(..).collect();
            self.queue = items
                .iter()
                .filter_map(|i| {
                    let n = i["itemId"].as_i64()?;
                    let at = s(&i["media"]["contentId"]);
                    Some((n, if at.is_empty() { known.get(&n).cloned().unwrap_or_default() } else { at.to_string() }))
                })
                .collect();
        }
        let on = st["currentItemId"].as_i64();
        // The song itself is only told of when it's another one.
        let told = s(&st["media"]["contentId"]);
        if !told.is_empty() {
            self.address = told.to_string();
        } else if on != self.item {
            if let Some((_, at)) = self.queue.iter().find(|(n, _)| Some(*n) == on) {
                self.address = at.clone();
            }
        }
        self.item = on;
    }
}

impl GoogleCast {
    /// Connects to it. `uris` are as [`crate::Core::speakers`] lists them: cast://192.168.1.30:8009.
    pub(crate) fn open(name: &str, uris: &[String]) -> Result<GoogleCast> {
        // (only ever on the home network)
        let near = |a: &SocketAddr| matches!(a.ip(), IpAddr::V4(ip) if ip.is_private() || ip.is_loopback());
        let at = uris.iter().filter_map(|u| u.strip_prefix("cast://")?.parse().ok()).filter(near).collect();
        let me = GoogleCast { name: name.into(), at, state: Mutex::default() };
        me.live(|_| Ok(()))?;
        Ok(me)
    }

    /// Does `what` with a connection that works. One that turns out to be gone is made anew, once.
    fn live<T>(&self, what: impl Fn(&mut State) -> Result<T>) -> Result<T> {
        let mut g = crate::util::lock(&self.state);
        let had = g.wire.is_some();
        let mut tried = self.connect(&mut g).and_then(|()| what(&mut g));
        if had && matches!(&tried, Err(e) if e.downcast_ref::<Lost>().is_some_and(|l| !l.slow)) {
            g.close();
            tried = self.connect(&mut g).and_then(|()| what(&mut g));
        }
        tried.map_err(|e| {
            if e.is::<Lost>() {
                g.close();
                return e.context(format!("Can't reach {}", self.name));
            }
            e
        })
    }

    fn connect(&self, g: &mut State) -> Result<()> {
        if g.wire.is_some() {
            return Ok(());
        }
        let mut why = anyhow!(Lost { slow: false });
        for at in &self.at {
            match Wire::open(*at) {
                Ok(w) => {
                    g.wire = Some(w);
                    break;
                }
                Err(e) => why = e,
            }
        }
        if g.wire.is_none() {
            return Err(why);
        }
        g.player = None;
        g.tell(DEVICE, CONNECTION, &json!({"type": "CONNECT"}))?;
        self.ask(g, DEVICE, RECEIVER, "GET_STATUS", ANSWER, json!({}))?;
        // (still playing what it was given, after a lost connection)
        if let Some(p) = g.player.clone() {
            self.ask(g, &p, MEDIA, "GET_STATUS", ANSWER, json!({}))?;
        }
        Ok(())
    }

    /// Asks it something, and waits for the answer. What else it says meanwhile is heard too.
    fn ask(&self, g: &mut State, to: &str, about: &str, kind: &str, wait: Duration, mut what: Value) -> Result<Value> {
        g.asked += 1;
        let id = g.asked;
        what["type"] = kind.into();
        what["requestId"] = id.into();
        g.tell(to, about, &what)?;
        let end = Instant::now() + wait;
        loop {
            let said = g.next(end)?;
            if said["requestId"].as_u64() != Some(id) {
                continue;
            }
            match s(&said["type"]) {
                "RECEIVER_STATUS" | "MEDIA_STATUS" => return Ok(said),
                // (a TV may ask whether it's all right first)
                "LAUNCH_STATUS" => {}
                "LOAD_FAILED" | "LOAD_CANCELLED" => return Err(CantPlay(format!("{} couldn't play that song from your Plex server.", self.name)).into()),
                "LAUNCH_ERROR" => bail!("{} couldn't start its player.", self.name),
                t => {
                    let why = [s(&said["reason"]), t].into_iter().find(|x| !x.is_empty()).unwrap_or("no reason");
                    bail!("{} said no to {kind} ({why})", self.name)
                }
            }
        }
    }

    /// Starts our player there, unless it runs.
    fn start(&self, g: &mut State) -> Result<String> {
        if let Some(p) = &g.player {
            return Ok(p.clone());
        }
        // (the one that others' music plays on is the same: it's taken over, as everywhere)
        let end = Instant::now() + START;
        let mut said = self.ask(g, DEVICE, RECEIVER, "LAUNCH", START, json!({"appId": PLAYER}))?;
        loop {
            let app = said["status"]["applications"].as_array().and_then(|a| a.iter().find(|a| a["appId"] == PLAYER && !s(&a["transportId"]).is_empty()));
            if let Some(app) = app {
                let at = s(&app["transportId"]).to_string();
                g.session = s(&app["sessionId"]).to_string();
                g.other.clear();
                g.queue.clear();
                g.join(at.clone())?;
                return Ok(at);
            }
            said = g.next(end)?;
        }
    }

    /// A command for the song playing.
    fn command(&self, kind: &str, what: Value) -> Result<()> {
        self.live(|g| {
            let (Some(to), Some(m)) = (g.player.clone(), g.media) else { bail!("{} has stopped.", self.name) };
            let mut what = what.clone();
            what["mediaSessionId"] = m.into();
            self.ask(g, &to, MEDIA, kind, ANSWER, what).map(|_| ())
        })
    }
}

fn song(h: &Handed) -> Value {
    let t = h.track;
    let mut about = json!({ "metadataType": 3, "title": t.title, "artist": t.artist, "albumName": t.album });
    if !h.cover.is_empty() {
        about["images"] = json!([{ "url": h.cover }]);
    }
    let mut v = json!({ "contentId": h.url, "contentType": h.kind, "streamType": "BUFFERED", "metadata": about });
    if t.duration > 0 {
        v["duration"] = t.duration.into();
    }
    v
}

impl Line for GoogleCast {
    fn formats(&self) -> &str {
        // (what Google says all of them play; no ALAC)
        "audio/flac,audio/mpeg,audio/mp4,audio/aac,audio/ogg,audio/wav"
    }
    fn max_rate(&self) -> u64 {
        96_000
    }
    fn play(&self, h: &Handed, from: u64) -> Result<bool> {
        self.live(|g| {
            let to = self.start(g)?;
            self.ask(g, &to, MEDIA, "LOAD", START, json!({ "media": song(h), "autoplay": true, "currentTime": from as f64 / 1000.0 }))
        })?;
        Ok(true)
    }
    fn next(&self, h: &Handed) -> Result<()> {
        // What was lined up before isn't to play any more.
        let old: Vec<i64> = {
            let g = crate::util::lock(&self.state);
            match g.queue.iter().position(|(n, _)| Some(*n) == g.item) {
                Some(i) => g.queue[i + 1..].iter().map(|(n, _)| *n).collect(),
                None => Vec::new(),
            }
        };
        if !old.is_empty() {
            self.command("QUEUE_REMOVE", json!({ "itemIds": old }))?;
            crate::util::lock(&self.state).queue.retain(|(n, _)| !old.contains(n));
        }
        self.command("QUEUE_INSERT", json!({ "items": [{ "media": song(h), "autoplay": true, "preloadTime": 20 }] }))
    }
    fn resume(&self) -> Result<bool> {
        self.live(|g| {
            // (left paused for long, it closes its player)
            let (Some(to), Some(m)) = (g.player.clone(), g.media) else { return Ok(false) };
            self.ask(g, &to, MEDIA, "PLAY", ANSWER, json!({ "mediaSessionId": m })).map(|_| true)
        })
    }
    fn pause(&self) -> Result<()> {
        self.command("PAUSE", json!({}))
    }
    fn stop(&self) -> Result<()> {
        // Its player is closed, so that a TV goes back to what it shows when nothing plays.
        let done = self.live(|g| {
            if g.player.is_some() {
                let session = g.session.clone();
                self.ask(g, DEVICE, RECEIVER, "STOP", ANSWER, json!({ "sessionId": session }))?;
            }
            Ok(())
        });
        self.close();
        done
    }
    fn seek(&self, ms: u64) -> Result<()> {
        self.command("SEEK", json!({ "currentTime": ms as f64 / 1000.0 }))
    }
    fn volume(&self, percent: u32) -> Result<bool> {
        self.live(|g| self.ask(g, DEVICE, RECEIVER, "SET_VOLUME", ANSWER, json!({ "volume": { "level": f64::from(percent) / 100.0 } })))?;
        Ok(true)
    }
    fn look(&self, volume: bool) -> Result<Said> {
        self.live(|g| {
            if volume || g.player.is_none() {
                self.ask(g, DEVICE, RECEIVER, "GET_STATUS", ANSWER, json!({}))?;
            }
            let Some(to) = g.player.clone() else {
                let says = if g.other.is_empty() { "STOPPED" } else { "PLAYING" };
                return Ok(Said { says: says.into(), uri: g.other.clone(), rel: None, volume: g.volume });
            };
            self.ask(g, &to, MEDIA, "GET_STATUS", ANSWER, json!({}))?;
            let says = match g.says.as_str() {
                "PLAYING" => "PLAYING",
                "PAUSED" => "PAUSED_PLAYBACK",
                "IDLE" | "" => "STOPPED",
                _ => "TRANSITIONING",
            };
            Ok(Said { says: says.into(), uri: g.address.clone(), rel: Some(g.position), volume: g.volume })
        })
    }
    fn close(&self) {
        crate::util::lock(&self.state).close();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cast::{CastPlayer, Timeline};
    use crate::plex::{PlexPlayQueue, PlexTrack};
    use crate::speakers::{Look, Speaker};
    use std::net::TcpListener;

    /// A pretend Google Cast device, as strict as the real ones about what it's sent.
    #[derive(Default)]
    struct Nest {
        /// The app running: its id and session.
        app: Option<(String, String)>,
        level: f64,
        state: String,
        at: f64,
        media: i64,
        on: i64,
        ids: i64,
        queue: Vec<(i64, Value)>,
        /// A kind of music it won't play.
        refuses: String,
        log: Vec<String>,
        open: Vec<TcpStream>,
    }

    impl Nest {
        /// The entries in our queue of the songs it has.
        fn has(&self) -> Vec<String> {
            self.queue.iter().map(|(_, m)| s(&m["contentId"]).rsplit('=').next().unwrap().to_string()).collect()
        }
        fn add(&mut self, m: &Value) -> i64 {
            self.ids += 1;
            self.queue.push((self.ids, m.clone()));
            self.ids
        }
        /// Goes on to what's lined up, as it does by itself.
        fn go_on(&mut self) {
            let i = self.queue.iter().position(|(n, _)| *n == self.on).unwrap();
            self.on = self.queue[i + 1].0;
            self.at = 0.0;
        }
        fn drop_all(&mut self) {
            for c in self.open.drain(..) {
                let _ = c.shutdown(std::net::Shutdown::Both);
            }
        }
    }

    fn serve(n: Arc<Mutex<Nest>>) -> SocketAddr {
        let own = rcgen::generate_simple_self_signed(vec!["cast".into()]).unwrap();
        let key = rustls::pki_types::PrivatePkcs8KeyDer::from(own.key_pair.serialize_der());
        let config = rustls::ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(vec![own.cert.der().clone()], key.into())
            .unwrap();
        let config = Arc::new(config);
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let at = l.local_addr().unwrap();
        std::thread::spawn(move || {
            for c in l.incoming().flatten() {
                n.lock().unwrap().open.push(c.try_clone().unwrap());
                let (n, config) = (n.clone(), config.clone());
                std::thread::spawn(move || talk(&n, StreamOwned::new(rustls::ServerConnection::new(config).unwrap(), c)));
            }
        });
        at
    }

    /// Answers one connection until it's closed.
    fn talk(n: &Mutex<Nest>, mut c: StreamOwned<rustls::ServerConnection, TcpStream>) -> Option<()> {
        let mut joined: Vec<String> = Vec::new();
        let mut told = -1;
        loop {
            let mut len = [0u8; 4];
            c.read_exact(&mut len).ok()?;
            let mut b = vec![0; u32::from_be_bytes(len) as usize];
            c.read_exact(&mut b).ok()?;
            let m = Message::read(&b).unwrap();
            let d: Value = serde_json::from_str(&m.text).unwrap();
            let mut say = |from: &str, about: &str, v: Value| {
                let b = Message { from: from.into(), to: "*".into(), about: about.into(), text: v.to_string() }.bytes();
                c.write_all(&(b.len() as u32).to_be_bytes()).and_then(|()| c.write_all(&b)).and_then(|()| c.flush()).ok()
            };
            let kind = s(&d["type"]);
            let id = &d["requestId"];
            if m.about == CONNECTION {
                joined.push(m.to.clone());
                // (a question of its own, in between)
                say(DEVICE, HEARTBEAT, json!({"type": "PING"}))?;
                continue;
            }
            if kind == "PONG" {
                continue;
            }
            assert!(joined.contains(&m.to), "spoken to before it was connected to: {}", m.to);
            let mut g = n.lock().unwrap();
            if kind != "GET_STATUS" {
                let more = match kind {
                    "LOAD" => format!(" {} {}", d["currentTime"], s(&d["media"]["contentType"])),
                    "SEEK" => format!(" {}", d["currentTime"]),
                    "QUEUE_REMOVE" => format!(" {}", d["itemIds"]),
                    _ => String::new(),
                };
                g.log.push(format!("{kind}{more}"));
            }
            if m.to == DEVICE {
                match kind {
                    "LAUNCH" => {
                        say(DEVICE, RECEIVER, json!({"type": "LAUNCH_STATUS", "requestId": id, "status": "USER_ALLOWED"}))?;
                        g.app = Some((s(&d["appId"]).into(), format!("s{}", g.log.len())));
                        g.media = 0;
                        g.queue.clear();
                    }
                    "SET_VOLUME" => g.level = d["volume"]["level"].as_f64().unwrap(),
                    "STOP" if g.app.as_ref().is_some_and(|a| a.1 == s(&d["sessionId"])) => {
                        g.app = None;
                        g.media = 0;
                    }
                    _ => {}
                }
                let apps: Vec<Value> = g.app.iter().map(|(a, se)| json!({"appId": a, "displayName": a, "sessionId": se, "transportId": format!("t-{se}")})).collect();
                say(DEVICE, RECEIVER, json!({"type": "RECEIVER_STATUS", "requestId": id, "status": {"volume": {"level": g.level}, "applications": apps}}))?;
                continue;
            }
            if !matches!(kind, "LOAD" | "GET_STATUS") && (g.media == 0 || d["mediaSessionId"] != g.media) {
                say(&m.to, MEDIA, json!({"type": "INVALID_REQUEST", "requestId": id, "reason": "INVALID_MEDIA_SESSION_ID"}))?;
                continue;
            }
            match kind {
                "LOAD" if d["media"]["contentType"] == g.refuses.as_str() => {
                    say(&m.to, MEDIA, json!({"type": "LOAD_FAILED", "requestId": id}))?;
                    continue;
                }
                "LOAD" => {
                    g.media += 1;
                    g.queue.clear();
                    g.on = g.add(&d["media"]);
                    g.at = d["currentTime"].as_f64().unwrap();
                    g.state = "PLAYING".into();
                }
                "QUEUE_INSERT" => {
                    for i in d["items"].as_array().unwrap() {
                        assert!(i.get("itemId").is_none());
                        g.add(&i["media"]);
                    }
                }
                "QUEUE_REMOVE" => g.queue.retain(|(n, _)| !d["itemIds"].as_array().unwrap().contains(&json!(n))),
                "PLAY" => g.state = "PLAYING".into(),
                "PAUSE" => g.state = "PAUSED".into(),
                "SEEK" => g.at = d["currentTime"].as_f64().unwrap(),
                _ => {}
            }
            let mut status = Vec::new();
            if g.media != 0 {
                let i = g.queue.iter().position(|(n, _)| *n == g.on).unwrap();
                let items: Vec<Value> = g.queue[i..].iter().map(|(n, m)| json!({"itemId": n, "media": m})).collect();
                let mut st = json!({"mediaSessionId": g.media, "playerState": g.state, "currentTime": g.at, "currentItemId": g.on, "items": items});
                // (the song itself only when it's asked for, or another one)
                if kind == "GET_STATUS" || told != g.on {
                    st["media"] = g.queue[i].1.clone();
                }
                told = g.on;
                status.push(st);
            }
            say(&m.to, MEDIA, json!({"type": "MEDIA_STATUS", "requestId": id, "status": status}))?;
        }
    }

    fn song(n: u32, codec: &str) -> PlexTrack {
        PlexTrack {
            key: format!("10{n}"),
            queue_item_id: format!("90{n}"),
            title: format!("Song {n} & \"co\""),
            duration: 100,
            codec: codec.into(),
            channels: 2,
            sample_rate: 44100,
            stream_url: format!("http://192.168.1.2:32400/parts/{n}?X-Plex-Token=t"),
            transcode_url: format!("http://192.168.1.2:32400/mp3/{n}?X-Plex-Token=t"),
            art_url: format!("http://192.168.1.2:32400/art/{n}"),
            ..Default::default()
        }
    }
    fn open(n: &Arc<Mutex<Nest>>, tracks: Vec<PlexTrack>) -> (Arc<Speaker>, crate::testkit::Sandbox) {
        let mut sb = crate::testkit::Sandbox::new("googlecast");
        let core = Arc::new(sb.core.take().unwrap());
        let p = CastPlayer { id: "cast:abc".into(), name: "Kitchen".into(), uris: vec![format!("cast://{}", serve(n.clone()))], ..Default::default() };
        let q = PlexPlayQueue { id: "55".into(), version: 1, tracks, ..Default::default() };
        (Speaker::open(core, &p, &q, 0).unwrap(), sb)
    }
    fn four() -> Vec<PlexTrack> {
        vec![song(1, "flac"), song(2, "alac"), song(3, "flac"), song(4, "mp3")]
    }
    fn look(sp: &Speaker) -> Timeline {
        match sp.look(true).unwrap() {
            Look::Playing(t) => t,
            Look::Taken => panic!("taken"),
        }
    }

    #[test]
    fn walks_through_the_queue() {
        let n = Arc::new(Mutex::new(Nest { level: 0.3, ..Default::default() }));
        let (sp, _sb) = open(&n, four());
        sp.start(61_000).unwrap();
        {
            // The original, from where the song was, with what a screen shows of it.
            let g = n.lock().unwrap();
            assert_eq!(g.log, ["LAUNCH", "LOAD 61.0 audio/flac"]);
            let m = &g.queue[0].1;
            assert_eq!(m["contentId"], "http://192.168.1.2:32400/parts/1?X-Plex-Token=t&plexoraItem=901");
            assert_eq!((&m["metadata"]["title"], &m["metadata"]["images"][0]["url"]), (&json!("Song 1 & \"co\""), &json!("http://192.168.1.2:32400/art/1")));
        }
        let t = look(&sp);
        assert_eq!((t.state.as_str(), t.item_id.as_str(), t.volume, t.time / 1000), ("playing", "901", Some(30), 61));
        // The next is lined up (as MP3: it doesn't take ALAC), and it goes on to it by itself.
        assert!(s(&n.lock().unwrap().queue[1].1["contentId"]).contains("/mp3/2?"));
        n.lock().unwrap().go_on();
        let t = look(&sp);
        assert_eq!((t.item_id.as_str(), t.time < 1500), ("902", true));
        assert_eq!(n.lock().unwrap().has(), ["901", "902", "903"]);
        // The one lined up is taken out of the queue: it's swapped for the one after it.
        sp.removed("903");
        look(&sp);
        assert_eq!(n.lock().unwrap().has(), ["901", "902", "904"]);
        // Paused, on again, somewhere else in the song, and the volume.
        sp.command("pause", &[]).unwrap();
        assert_eq!(look(&sp).state, "paused");
        sp.command("play", &[]).unwrap();
        sp.command("seekTo", &[("offset".into(), "20000".into())]).unwrap();
        sp.command("setParameters", &[("volume".into(), "55".into())]).unwrap();
        let t = look(&sp);
        assert_eq!((t.state.as_str(), t.volume, t.time / 1000), ("playing", Some(55), 20));
        // Stopped, its player is closed too.
        sp.stop();
        assert!(n.lock().unwrap().app.is_none());
        assert_eq!(look(&sp).state, "stopped");
    }

    #[test]
    fn a_lost_connection_is_made_again() {
        let n = Arc::new(Mutex::new(Nest::default()));
        let (sp, _sb) = open(&n, four());
        sp.start(0).unwrap();
        look(&sp);
        n.lock().unwrap().drop_all();
        assert_eq!(look(&sp).state, "playing");
        n.lock().unwrap().drop_all();
        sp.command("pause", &[]).unwrap();
        {
            let mut g = n.lock().unwrap();
            assert_eq!((g.state.as_str(), g.log.iter().filter(|l| *l == "LAUNCH").count()), ("PAUSED", 1));
            // Paused for long, it closed its player: the song is sent again, from where it was.
            g.app = None;
            g.media = 0;
            g.drop_all();
        }
        sp.command("play", &[]).unwrap();
        assert!(n.lock().unwrap().log.last().unwrap().starts_with("LOAD "));
        assert_eq!(look(&sp).state, "playing");
    }

    #[test]
    fn what_it_cant_play_goes_as_mp3() {
        let n = Arc::new(Mutex::new(Nest { refuses: "audio/flac".into(), ..Default::default() }));
        let (sp, _sb) = open(&n, four());
        sp.start(0).unwrap();
        assert_eq!(n.lock().unwrap().log[1..], ["LOAD 0.0 audio/flac", "LOAD 0.0 audio/mpeg"]);
        assert_eq!(look(&sp).converted, Some(true));
        // Not even that: it can't reach the server, say.
        n.lock().unwrap().refuses = "audio/mpeg".into();
        let e = sp.command("skipTo", &[("playQueueItemID".into(), "904".into())]).unwrap_err();
        assert_eq!(e.to_string(), "Kitchen couldn't play that song from your Plex server.");
        // A higher sample rate than it takes isn't tried.
        let n = Arc::new(Mutex::new(Nest::default()));
        let (sp, _sb) = open(&n, vec![PlexTrack { sample_rate: 192_000, ..song(1, "flac") }]);
        sp.start(0).unwrap();
        assert_eq!(n.lock().unwrap().log[1], "LOAD 0.0 audio/mpeg");
    }

    #[test]
    fn sees_what_else_plays() {
        let n = Arc::new(Mutex::new(Nest::default()));
        let c = GoogleCast::open("Kitchen", &[format!("cast://{}", serve(n.clone()))]).unwrap();
        assert_eq!(c.look(true).unwrap().says, "STOPPED");
        n.lock().unwrap().app = Some(("Spotify".into(), "theirs".into()));
        let said = c.look(true).unwrap();
        assert_eq!((said.says.as_str(), said.uri.as_str()), ("PLAYING", "Spotify"));
        // Stopping leaves it alone. And only devices at home are spoken to.
        c.stop().unwrap();
        assert!(n.lock().unwrap().app.is_some());
        assert!(GoogleCast::open("Far", &["cast://8.8.4.4:8009".into()]).is_err());
    }

    /// An answer as the devices give it, names shortened with pointers.
    fn answer(id: &str, name: &str, model: &str, can: u32, port: u16, ip: [u8; 4]) -> Vec<u8> {
        fn label(b: &mut Vec<u8>, l: &str) {
            b.push(l.len() as u8);
            b.extend_from_slice(l.as_bytes());
        }
        fn record(b: &mut Vec<u8>, kind: u8, data: &[u8]) {
            b.extend_from_slice(&[0, kind, 0x80, 1, 0, 0, 0, 120, 0, data.len() as u8]);
            b.extend_from_slice(data);
        }
        let mut b = vec![0, 0, 0x84, 0, 0, 0, 0, 1, 0, 0, 0, 3];
        for l in ["_googlecast", "_tcp", "local"] {
            label(&mut b, l); // at 12, 24 and 29
        }
        b.push(0);
        let at = b.len() as u8 + 10;
        record(&mut b, 12, &[4, b'N', b'e', b's', b't', 0xc0, 12]);
        let mut text = Vec::new();
        for t in [format!("id={id}"), format!("md={model}"), format!("fn={name}"), format!("ca={can}")] {
            label(&mut text, &t);
        }
        b.extend_from_slice(&[0xc0, at]);
        record(&mut b, 16, &text);
        b.extend_from_slice(&[0xc0, at]);
        record(&mut b, 33, &[0, 0, 0, 0, (port >> 8) as u8, port as u8, 4, b'h', b'o', b's', b't', 0xc0, 29]);
        label(&mut b, "host");
        b.extend_from_slice(&[0xc0, 29]);
        record(&mut b, 1, &ip);
        b
    }

    #[test]
    fn reads_what_a_device_answers() {
        let from = Ipv4Addr::new(192, 168, 1, 9);
        let a = answer("abc", "Küche", "Google Nest Mini", 199_172, 8009, [192, 168, 1, 30]);
        let d = devices(&a, from).remove(0);
        assert_eq!(d, Device { id: "abc".into(), name: "Küche".into(), model: "Google Nest Mini".into(), can: 199_172, host: Ipv4Addr::new(192, 168, 1, 30), port: 8009 });
        assert!(!d.screen() && !d.group());
        // Cut off anywhere, or pointing at itself, it does no harm.
        for n in 0..a.len() {
            devices(&a[..n], from);
        }
        assert!(devices(&[0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xc0, 12], from).is_empty());
        // Messages survive the trip, and rubbish isn't one.
        let m = Message { from: ME.into(), to: DEVICE.into(), about: MEDIA.into(), text: "é".repeat(300) };
        assert_eq!(Message::read(&m.bytes()), Some(m.clone()));
        assert_eq!(Message::read(&m.bytes()[..50]), None);

        // In the cast list: a TV and a group, but not a speaker that's there over UPnP already.
        let all = [
            answer("tv", "Living room", "Chromecast", 463_365, 8009, [192, 168, 1, 31]),
            answer("wiim", "WiiM Pro", "WiiM Pro", 198_660, 8009, [192, 168, 1, 30]),
            answer("all", "Everywhere", "Google Cast Group", 199_204, 32187, [192, 168, 1, 30]),
        ];
        let got = crate::speakers::google_players(all.iter().chain(&all).flat_map(|a| devices(a, from)).collect(), &["192.168.1.30".to_string()].into());
        let got: Vec<_> = got.iter().map(|p| (p.id.as_str(), p.product.as_str(), p.platform.as_str(), p.uris.join(" "))).collect();
        assert_eq!(got, [("cast:tv", "Chromecast", "chromecast", "cast://192.168.1.31:8009".to_string()), ("cast:all", "Speaker group", "speaker", "cast://192.168.1.30:32187".to_string())]);
    }
}
