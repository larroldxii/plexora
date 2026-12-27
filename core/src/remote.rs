//! Plexora as a Plex player: Plexamp (and the Plex apps) on your phone, tablet or another PC
//! list it in their cast menu and drive its playback.
//!
//! - plex.tv: Plexora has a player device of its own on the Plex account (set up once from
//!   Settings, see plex.rs), and its address on the home network is published there. That's
//!   where Plexamp looks for players.
//! - Plex's remote-control ("companion") protocol: a small web server on the home network that
//!   describes the player (/resources), reports what's playing ("timelines", polled or pushed to
//!   subscribed controllers) and takes commands (/player/playback/...). Commands go to the UI as
//!   "remote" events, since the UI owns the queue.
//! - plex.tv's pubsub: a websocket held open to plex.tv. While it's open plex.tv lists the player
//!   as present, which Home Assistant (and other controllers going by plex.tv's list) require;
//!   and controllers that can't reach the player directly send their commands through it.

use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{IpAddr, TcpListener, TcpStream, ToSocketAddrs, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU16, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::player::{EmitFn, Player};
use crate::Core;

/// Ports tried for the web server (Plexamp itself uses 32500, so stay clear of it).
const PORTS: std::ops::RangeInclusive<u16> = 32510..=32519;
const CONTROLLABLE: &str = "volume,repeat,skipPrevious,seekTo,stepBack,stepForward,stop,playPause,shuffle,skipNext";

/// What the UI knows about the queue that the engine doesn't.
#[derive(Deserialize, Serialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub struct Ctx {
    /// The Plex play queue the songs came from (when a controller sent them), and its version.
    pub queue_id: String,
    pub queue_version: u64,
    /// The playing song's entry in that queue.
    pub item_id: String,
    pub shuffle: bool,
    /// 0 off, 1 one, 2 all (Plex's numbers).
    pub repeat: u8,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct RemoteStatus {
    /// Set up as a player on the Plex account.
    pub linked: bool,
    /// Answering on the home network.
    pub running: bool,
    /// e.g. http://192.168.4.20:32510
    pub address: String,
    /// Last problem (empty when fine).
    pub error: String,
}

struct Sub {
    url: String,
    last: Instant,
}

#[derive(Default)]
struct State {
    ctx: Ctx,
    subs: HashMap<String, Sub>,
    /// The last commandID each controller sent (echoed back in its timelines).
    commands: HashMap<String, String>,
    /// Goes up with every timeline sent (long polls wait for it).
    seq: u64,
    address: String,
    published: Option<(String, Instant)>,
    error: String,
    /// The server's machineIdentifier and address, for timelines.
    server: Option<(String, String, String, String)>,
}

pub struct Remote {
    core: Arc<Core>,
    player: Arc<Player>,
    emit: EmitFn,
    st: Mutex<State>,
    cv: Condvar,
    port: AtomicU16,
    stop: AtomicBool,
}

fn xml_esc(s: &str) -> String {
    s.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;").replace('>', "&gt;")
}

/// This PC's address on the network that reaches the Plex server.
fn lan_ip(server_url: &str) -> Option<IpAddr> {
    let probe = |target: &str| -> Option<IpAddr> {
        let addr = target.to_socket_addrs().ok()?.find(|a| a.is_ipv4())?;
        let s = UdpSocket::bind("0.0.0.0:0").ok()?;
        s.connect(addr).ok()?;
        let ip = s.local_addr().ok()?.ip();
        (!ip.is_loopback() && !ip.is_unspecified()).then_some(ip)
    };
    let from_server = reqwest::Url::parse(server_url)
        .ok()
        .and_then(|u| Some(format!("{}:{}", u.host_str()?, u.port_or_known_default()?)))
        .and_then(|t| probe(&t));
    from_server.or_else(|| probe("8.8.8.8:80"))
}

struct Request {
    method: String,
    path: String,
    query: HashMap<String, String>,
    headers: HashMap<String, String>,
    peer: IpAddr,
}

impl Request {
    fn q(&self, k: &str) -> Option<&str> {
        self.query.get(k).map(String::as_str)
    }
    /// The controller's id: a header, or the same in the query (some send it there).
    fn client(&self) -> String {
        self.headers
            .get("x-plex-client-identifier")
            .cloned()
            .or_else(|| self.query.get("X-Plex-Client-Identifier").cloned())
            .unwrap_or_default()
    }
}

fn read_request(stream: &mut TcpStream) -> Option<Request> {
    let mut buf = Vec::with_capacity(2048);
    let mut chunk = [0u8; 2048];
    while !buf.windows(4).any(|w| w == b"\r\n\r\n") {
        let n = stream.read(&mut chunk).ok()?;
        if n == 0 || buf.len() > 64 * 1024 {
            return None;
        }
        buf.extend_from_slice(&chunk[..n]);
    }
    let text = String::from_utf8_lossy(&buf).to_string();
    let mut lines = text.split("\r\n");
    let mut first = lines.next()?.split(' ');
    let method = first.next()?.to_string();
    let target = first.next()?.to_string();
    let mut headers = HashMap::new();
    for l in lines {
        if l.is_empty() {
            break;
        }
        if let Some((k, v)) = l.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }
    let url = reqwest::Url::parse(&format!("http://localhost{target}")).ok()?;
    let query = url.query_pairs().map(|(k, v)| (k.into_owned(), v.into_owned())).collect();
    Some(Request { method, path: url.path().to_string(), query, headers, peer: stream.peer_addr().ok()?.ip() })
}

fn xml_unesc(s: &str) -> String {
    s.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

/// The attributes of an XML tag's text (`<Name a="1" b="2"/>`).
fn tag_attrs(tag: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    let mut rest = tag;
    while let Some(eq) = rest.find("=\"") {
        let key = rest[..eq].rsplit(|c: char| c.is_whitespace() || c == '<').next().unwrap_or("").to_string();
        let after = &rest[eq + 2..];
        let Some(end) = after.find('"') else { break };
        if !key.is_empty() {
            out.insert(key, xml_unesc(&after[..end]));
        }
        rest = &after[end + 1..];
    }
    out
}

/// A command plex.tv relays through pubsub, as a request to the player:
/// `<Message command="processRemoteControlCommand"><Command path="/player/playback/pause" commandID="3" .../></Message>`.
fn relayed_command(xml: &str) -> Option<Request> {
    let first_end = xml.find('>')?;
    if tag_attrs(&xml[..first_end]).get("command").map(String::as_str) != Some("processRemoteControlCommand") {
        return None;
    }
    let inner = &xml[first_end + 1..];
    let start = inner.find('<')?;
    let end = inner[start..].find('>')? + start;
    let mut attrs = tag_attrs(&inner[start..end]);
    let full = attrs.remove("path")?;
    let (path, q) = full.split_once('?').unwrap_or((&full, ""));
    let path = if path.starts_with('/') { path.to_string() } else { format!("/{path}") };
    let mut query = attrs;
    if let Ok(u) = reqwest::Url::parse(&format!("http://localhost/?{q}")) {
        query.extend(u.query_pairs().map(|(k, v)| (k.into_owned(), v.into_owned())));
    }
    let mut headers = HashMap::new();
    if let Some(c) = query.get("clientIdentifier").or_else(|| query.get("X-Plex-Client-Identifier")) {
        headers.insert("x-plex-client-identifier".to_string(), c.clone());
    }
    Some(Request { method: "GET".into(), path, query, headers, peer: IpAddr::from([0, 0, 0, 0]) })
}

impl Remote {
    pub fn new(core: Arc<Core>, player: Arc<Player>, emit: EmitFn) -> Arc<Remote> {
        Arc::new(Remote {
            core,
            player,
            emit,
            st: Mutex::new(State::default()),
            cv: Condvar::new(),
            port: AtomicU16::new(0),
            stop: AtomicBool::new(false),
        })
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.st.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn linked(&self) -> bool {
        !self.core.settings().plex.player_token.is_empty()
    }

    pub fn status(&self) -> RemoteStatus {
        let st = self.lock();
        RemoteStatus { linked: self.linked(), running: self.port.load(Ordering::SeqCst) != 0, address: st.address.clone(), error: st.error.clone() }
    }

    pub fn set_context(&self, ctx: Ctx) {
        let mut st = self.lock();
        if st.ctx != ctx {
            st.ctx = ctx;
            drop(st);
            self.cv.notify_all();
        }
    }

    /// Starts answering on the home network (once set up as a player). Safe to call again.
    pub fn start(self: &Arc<Self>) -> Result<u16> {
        let running = self.port.load(Ordering::SeqCst);
        if running != 0 {
            self.stop.store(false, Ordering::SeqCst);
            return Ok(running);
        }
        let listener = PORTS
            .clone()
            .find_map(|p| TcpListener::bind(("0.0.0.0", p)).ok())
            .context("No free port for remote control (32510-32519)")?;
        let port = listener.local_addr()?.port();
        listener.set_nonblocking(true)?;
        self.stop.store(false, Ordering::SeqCst);
        self.port.store(port, Ordering::SeqCst);
        if let Some(ip) = lan_ip(&self.core.settings().plex.server_url) {
            self.lock().address = format!("http://{ip}:{port}");
        }
        let me = self.clone();
        std::thread::Builder::new().name("remote-http".into()).spawn(move || me.serve(listener))?;
        let me = self.clone();
        std::thread::Builder::new().name("remote-timeline".into()).spawn(move || me.timelines())?;
        let me = self.clone();
        std::thread::Builder::new().name("remote-publish".into()).spawn(move || me.publish_loop())?;
        let me = self.clone();
        std::thread::Builder::new().name("remote-pubsub".into()).spawn(move || me.pubsub_loop())?;
        Ok(port)
    }

    /// Stops answering (the threads wind down within a second).
    pub fn stop(&self) {
        self.stop.store(true, Ordering::SeqCst);
        self.cv.notify_all();
    }

    fn serve(self: Arc<Self>, listener: TcpListener) {
        loop {
            if self.stop.load(Ordering::SeqCst) {
                self.port.store(0, Ordering::SeqCst);
                return;
            }
            match listener.accept() {
                Ok((stream, _)) => {
                    let me = self.clone();
                    let _ = std::thread::Builder::new().name("remote-req".into()).spawn(move || me.handle(stream));
                }
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => std::thread::sleep(Duration::from_millis(50)),
                Err(_) => std::thread::sleep(Duration::from_millis(200)),
            }
        }
    }

    fn player_id(&self) -> String {
        self.core.settings().plex.player_client_id
    }

    fn respond(&self, stream: &mut TcpStream, status: &str, body: &str) {
        let head = format!(
            "HTTP/1.1 {status}\r\nContent-Type: text/xml; charset=utf-8\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, POST, OPTIONS\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Expose-Headers: X-Plex-Client-Identifier\r\nX-Plex-Client-Identifier: {}\r\nConnection: close\r\n\r\n",
            body.len(),
            self.player_id()
        );
        let _ = stream.write_all(head.as_bytes());
        let _ = stream.write_all(body.as_bytes());
        let _ = stream.flush();
    }

    fn handle(self: Arc<Self>, mut stream: TcpStream) {
        let _ = stream.set_nonblocking(false);
        let _ = stream.set_read_timeout(Some(Duration::from_secs(10)));
        let Some(req) = read_request(&mut stream) else { return };
        let (status, body) = self.route(&req);
        self.respond(&mut stream, status, &body);
        if req.path == "/player/timeline/subscribe" && status.starts_with("200") {
            self.send_timeline_to(&req.client());
        }
    }

    /// Answers a request (or a command plex.tv relays, see pubsub): (HTTP status, body).
    fn route(&self, req: &Request) -> (&'static str, String) {
        const OK: &str = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Response code=\"200\" status=\"OK\"/>";
        let ok = || ("200 OK", OK.to_string());
        if req.method == "OPTIONS" {
            return ("200 OK", String::new());
        }
        let client = req.client();
        if let (Some(c), false) = (req.q("commandID"), client.is_empty()) {
            self.lock().commands.insert(client.clone(), c.to_string());
        }
        match req.path.as_str() {
            "/resources" => ("200 OK", self.resources_xml()),
            "/" => {
                let pid = self.player_id();
                ("200 OK", format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><MediaContainer machineIdentifier=\"{pid}\" version=\"1.0\"><Player title=\"{}\" machineIdentifier=\"{pid}\"/></MediaContainer>", xml_esc(&self.core.device_name())))
            }
            "/player/timeline/subscribe" => {
                let port = req.q("port").unwrap_or("");
                if client.is_empty() || port.is_empty() {
                    return ("400 Bad Request", String::new());
                }
                let proto = req.q("protocol").unwrap_or("http");
                let url = format!("{proto}://{}:{port}", req.peer);
                self.lock().subs.insert(client.clone(), Sub { url, last: Instant::now() });
                ok()
            }
            "/player/timeline/unsubscribe" => {
                self.lock().subs.remove(&client);
                ok()
            }
            "/player/timeline/poll" => {
                if let Some(s) = self.lock().subs.get_mut(&client) {
                    s.last = Instant::now();
                }
                if req.q("wait") == Some("1") {
                    // Hold the request until there's news (or a while passes).
                    let seq = self.lock().seq;
                    let deadline = Instant::now() + Duration::from_secs(15);
                    let mut st = self.lock();
                    while st.seq == seq && Instant::now() < deadline && !self.stop.load(Ordering::SeqCst) {
                        st = self.cv.wait_timeout(st, Duration::from_millis(500)).map(|(g, _)| g).unwrap_or_else(|e| e.into_inner().0);
                    }
                }
                let cmd = req.q("commandID").unwrap_or("0").to_string();
                ("200 OK", self.timeline_xml(&cmd))
            }
            "/player/playback/playMedia" => match self.play_media(req) {
                Ok(()) => ok(),
                Err(e) => {
                    self.lock().error = format!("{e:#}");
                    ("500 Internal Server Error", String::new())
                }
            },
            "/player/playback/createPlayQueue" => {
                let uri = req.q("uri").unwrap_or("").to_string();
                let shuffle = req.q("shuffle") == Some("1");
                match self.core.plex_create_play_queue(&uri, shuffle) {
                    Ok(pq) => {
                        self.emit_play(&pq, pq.selected, 0.0, shuffle, None);
                        ok()
                    }
                    Err(e) => {
                        self.lock().error = format!("{e:#}");
                        ("500 Internal Server Error", String::new())
                    }
                }
            }
            "/player/playback/refreshPlayQueue" => {
                let id = req.q("playQueueID").unwrap_or("").to_string();
                // (whether it's shuffled now, when the controller, a Plexora, says)
                let shuffled = req.q("shuffled").map(|v| v == "1");
                match self.core.plex_play_queue(&id) {
                    Ok(pq) => {
                        (self.emit)("remote", json!({ "cmd": "queue", "queue": { "id": pq.id, "version": pq.version }, "tracks": pq.tracks, "shuffled": shuffled }));
                        ok()
                    }
                    Err(_) => ("404 Not Found", String::new()),
                }
            }
            p if p.starts_with("/player/playback/") => {
                let cmd = &p["/player/playback/".len()..];
                let mut v = json!({ "cmd": cmd });
                for k in ["offset", "key", "playQueueItemID", "volume", "shuffle", "repeat"] {
                    if let Some(x) = req.q(k) {
                        v[k] = json!(x);
                    }
                }
                (self.emit)("remote", v);
                self.cv.notify_all();
                ok()
            }
            // Navigation and mirroring are for TV apps; accept and ignore.
            p if p.starts_with("/player/") => ok(),
            _ => ("404 Not Found", String::new()),
        }
    }

    /// playMedia: a song, usually within a Plex play queue the controller made.
    fn play_media(&self, req: &Request) -> Result<()> {
        let key = req.q("key").unwrap_or("").to_string();
        let container = req.q("containerKey").unwrap_or("");
        let offset = req.q("offset").and_then(|o| o.parse::<f64>().ok()).unwrap_or(0.0) / 1000.0;
        // ("shuffled": a Plexora has put the songs in that order itself)
        let shuffle = req.q("shuffle") == Some("1") || req.q("shuffled") == Some("1");
        let repeat = req.q("repeat").and_then(|r| r.parse::<u8>().ok());
        if let Some(rest) = container.split("/playQueues/").nth(1) {
            let id: String = rest.chars().take_while(char::is_ascii_digit).collect();
            let pq = self.core.plex_play_queue(&id)?;
            // Start at the song named by `key` if it's in the queue, else at the queue's pick.
            let start = pq.tracks.iter().position(|t| !key.is_empty() && format!("/library/metadata/{}", t.key) == key).unwrap_or(pq.selected);
            self.emit_play(&pq, start, offset, shuffle || pq.shuffled, repeat);
            return Ok(());
        }
        let t = self.core.plex_track(&key)?;
        let pq = crate::plex::PlexPlayQueue { tracks: vec![t], ..Default::default() };
        self.emit_play(&pq, 0, offset, shuffle, repeat);
        Ok(())
    }

    fn emit_play(&self, pq: &crate::plex::PlexPlayQueue, start: usize, offset: f64, shuffle: bool, repeat: Option<u8>) {
        (self.emit)(
            "remote",
            json!({
                "cmd": "playMedia",
                "queue": { "id": pq.id, "version": pq.version },
                "tracks": pq.tracks,
                "start": start,
                "offset": offset,
                "shuffle": shuffle,
                "repeat": repeat,
            }),
        );
        self.cv.notify_all();
    }

    fn resources_xml(&self) -> String {
        let pid = self.player_id();
        let st = self.lock();
        let addr = st.address.trim_start_matches("http://").to_string();
        let (ip, port) = addr.split_once(':').map(|(a, b)| (a.to_string(), b.to_string())).unwrap_or_default();
        drop(st);
        let state = match self.player.status().state.as_str() {
            "playing" => "playing",
            "paused" | "loading" => "paused",
            _ => "stopped",
        };
        format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><MediaContainer><Player title=\"{name}\" protocol=\"plex\" protocolVersion=\"1\" protocolCapabilities=\"timeline,playback,playqueues\" machineIdentifier=\"{pid}\" product=\"Plexora\" platform=\"Windows\" platformVersion=\"\" deviceClass=\"pc\" state=\"{state}\" address=\"{ip}\" port=\"{port}\" version=\"{}\" provides=\"client,player,pubsub-player\"><Connection protocol=\"http\" address=\"{ip}\" port=\"{port}\" uri=\"http://{ip}:{port}\" local=\"1\"/></Player></MediaContainer>",
            crate::version(),
            name = xml_esc(&self.core.device_name())
        )
    }

    /// The server as timelines name it: (machineIdentifier, address, port, protocol).
    fn server(&self) -> Option<(String, String, String, String)> {
        if let Some(s) = self.lock().server.clone() {
            return Some(s);
        }
        let url = reqwest::Url::parse(self.core.settings().plex.server_url.trim()).ok()?;
        let mid = self.core.plex_machine_id().ok()?;
        let s = (mid, url.host_str()?.to_string(), url.port_or_known_default()?.to_string(), url.scheme().to_string());
        self.lock().server = Some(s.clone());
        Some(s)
    }

    fn timeline_xml(&self, command_id: &str) -> String {
        let s = self.player.status();
        let ctx = self.lock().ctx.clone();
        let state = match s.state.as_str() {
            "playing" => "playing",
            "paused" => "paused",
            "loading" => "buffering",
            _ => "stopped",
        };
        let volume = (s.volume * 100.0).round() as i64;
        let common = format!(
            "type=\"music\" volume=\"{volume}\" shuffle=\"{}\" repeat=\"{}\" controllable=\"{CONTROLLABLE}\"",
            u8::from(ctx.shuffle),
            ctx.repeat
        );
        let music = match (state, s.key.is_empty(), self.server()) {
            ("stopped", _, _) | (_, true, _) | (_, _, None) => format!("<Timeline state=\"stopped\" time=\"0\" {common}/>"),
            (_, false, Some((mid, address, port, protocol))) => {
                let mut a = format!(
                    "<Timeline state=\"{state}\" time=\"{}\" duration=\"{}\" ratingKey=\"{}\" key=\"/library/metadata/{}\" {common} machineIdentifier=\"{}\" address=\"{}\" port=\"{}\" protocol=\"{}\"",
                    (s.pos * 1000.0).round() as i64,
                    (s.dur * 1000.0).round() as i64,
                    xml_esc(&s.key),
                    xml_esc(&s.key),
                    xml_esc(&mid),
                    xml_esc(&address),
                    xml_esc(&port),
                    xml_esc(&protocol)
                );
                if !ctx.queue_id.is_empty() {
                    a.push_str(&format!(
                        " playQueueID=\"{}\" playQueueVersion=\"{}\" containerKey=\"/playQueues/{}\"",
                        xml_esc(&ctx.queue_id),
                        ctx.queue_version,
                        xml_esc(&ctx.queue_id)
                    ));
                    if !ctx.item_id.is_empty() {
                        a.push_str(&format!(" playQueueItemID=\"{}\"", xml_esc(&ctx.item_id)));
                    }
                }
                a.push_str("/>");
                a
            }
        };
        format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><MediaContainer commandID=\"{}\" location=\"fullScreenMusic\">{music}<Timeline type=\"video\" state=\"stopped\"/><Timeline type=\"photo\" state=\"stopped\"/></MediaContainer>",
            xml_esc(command_id)
        )
    }

    fn send_timeline_to(&self, client: &str) {
        let Some(url) = self.lock().subs.get(client).map(|s| s.url.clone()) else { return };
        let cmd = self.lock().commands.get(client).cloned().unwrap_or_else(|| "0".into());
        let body = self.timeline_xml(&cmd);
        let r = self
            .core
            .http
            .post(format!("{url}/:/timeline"))
            .header("X-Plex-Client-Identifier", self.player_id())
            .header("X-Plex-Device-Name", crate::plex::name_header(&self.core.device_name()))
            .header("X-Plex-Product", "Plexora")
            .header("Content-Type", "text/xml")
            .timeout(Duration::from_secs(4))
            .body(body)
            .send();
        if r.is_err() {
            // Gone: forget it once it's also stopped polling.
            let mut st = self.lock();
            if st.subs.get(client).is_some_and(|s| s.last.elapsed() > Duration::from_secs(30)) {
                st.subs.remove(client);
            }
        }
    }

    /// Pushes timelines to subscribed controllers: at once on a change, every second while
    /// playing, every few seconds otherwise.
    fn timelines(self: Arc<Self>) {
        let mut last_sig = String::new();
        let mut last_sent = Instant::now();
        loop {
            if self.stop.load(Ordering::SeqCst) {
                return;
            }
            {
                let st = self.lock();
                let _ = self.cv.wait_timeout(st, Duration::from_millis(250));
            }
            let s = self.player.status();
            let ctx = self.lock().ctx.clone();
            let sig = format!("{}|{}|{}|{:.2}|{:?}", s.id, s.state, s.key, s.volume, ctx);
            let every = if s.state == "playing" { Duration::from_secs(1) } else { Duration::from_secs(5) };
            if sig == last_sig && last_sent.elapsed() < every {
                continue;
            }
            last_sig = sig;
            last_sent = Instant::now();
            let clients: Vec<String> = {
                let mut st = self.lock();
                st.seq += 1;
                st.subs.retain(|_, s| s.last.elapsed() < Duration::from_secs(90));
                st.subs.keys().cloned().collect()
            };
            self.cv.notify_all();
            for c in clients {
                self.send_timeline_to(&c);
            }
        }
    }

    /// Holds the pubsub websocket to plex.tv open while the player is on (see the top of this
    /// file), reconnecting after a drop, and runs the commands that come through it.
    fn pubsub_loop(self: Arc<Self>) {
        let mut wait = 5u64;
        let mut user_id = String::new();
        while !self.stop.load(Ordering::SeqCst) {
            let st = self.core.settings();
            let (pid, token) = (st.plex.player_client_id.clone(), st.plex.player_token.clone());
            if pid.is_empty() || token.is_empty() {
                std::thread::sleep(Duration::from_secs(2));
                continue;
            }
            if user_id.is_empty() {
                user_id = self.core.plex_account_id(&token).unwrap_or_default();
            }
            let res = if user_id.is_empty() { Err(anyhow::anyhow!("couldn't read the Plex account")) } else { self.pubsub_session(&user_id, &pid, &token) };
            if let Err(e) = res {
                crate::log::add("remote", &format!("plex.tv connection (pubsub) dropped: {e:#}"));
            } else {
                wait = 5;
            }
            // Again after a pause, longer each time it fails (up to two minutes).
            for _ in 0..wait {
                if self.stop.load(Ordering::SeqCst) {
                    return;
                }
                std::thread::sleep(Duration::from_secs(1));
            }
            wait = (wait * 2).min(120);
        }
    }

    /// One pubsub connection, until it drops or the player is turned off. Ok when it was up for a
    /// while (so the next try comes soon).
    fn pubsub_session(&self, user_id: &str, pid: &str, token: &str) -> Result<()> {
        let url = format!("wss://pubsub.plex.tv/sub/websockets/{user_id}/{pid}?X-Plex-Token={token}");
        let (mut ws, _) = tungstenite::connect(url.as_str()).map_err(|e| anyhow::anyhow!("{e}"))?;
        let tcp = match ws.get_mut() {
            tungstenite::stream::MaybeTlsStream::Rustls(s) => s.get_mut(),
            tungstenite::stream::MaybeTlsStream::Plain(s) => s,
            _ => anyhow::bail!("unexpected connection type"),
        };
        tcp.set_read_timeout(Some(Duration::from_secs(1)))?;
        let since = Instant::now();
        let mut pinged = Instant::now();
        loop {
            let st = self.core.settings();
            if self.stop.load(Ordering::SeqCst) || st.plex.player_token != token || st.plex.player_client_id != pid {
                let _ = ws.close(None);
                return Ok(());
            }
            if pinged.elapsed() > Duration::from_secs(30) {
                ws.send(tungstenite::Message::Ping(Vec::new().into())).map_err(|e| anyhow::anyhow!("{e}"))?;
                pinged = Instant::now();
            }
            match ws.read() {
                Ok(tungstenite::Message::Text(t)) => {
                    if let Some(req) = relayed_command(t.as_str()) {
                        let _ = self.route(&req);
                    }
                }
                Ok(tungstenite::Message::Close(_)) => {
                    return if since.elapsed() > Duration::from_secs(60) { Ok(()) } else { Err(anyhow::anyhow!("closed by plex.tv")) };
                }
                Ok(_) => {}
                Err(tungstenite::Error::Io(e)) if matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut) => {}
                Err(e) => {
                    return if since.elapsed() > Duration::from_secs(60) { Ok(()) } else { Err(anyhow::anyhow!("{e}")) };
                }
            }
        }
    }

    /// Keeps plex.tv up to date with where the player answers.
    fn publish_loop(self: Arc<Self>) {
        loop {
            if self.stop.load(Ordering::SeqCst) {
                return;
            }
            let port = self.port.load(Ordering::SeqCst);
            let settings = self.core.settings();
            if port != 0 && !settings.plex.player_token.is_empty() {
                if let Some(ip) = lan_ip(&settings.plex.server_url) {
                    let uri = format!("http://{ip}:{port}");
                    // (Again as soon as the name changes, so plex.tv has the new one.)
                    let sig = format!("{uri}|{}", self.core.device_name());
                    let due = {
                        let st = self.lock();
                        match &st.published {
                            Some((u, at)) => *u != sig || at.elapsed() > Duration::from_secs(30 * 60),
                            None => true,
                        }
                    };
                    if due {
                        let res = self.core.remote_publish(&uri);
                        let mut st = self.lock();
                        st.address = uri.clone();
                        match res {
                            Ok(()) => {
                                st.published = Some((sig, Instant::now()));
                                st.error.clear();
                            }
                            Err(e) => st.error = format!("{e:#}"),
                        }
                    }
                }
            }
            let name = self.core.device_name();
            for _ in 0..60 {
                if self.stop.load(Ordering::SeqCst) {
                    return;
                }
                if self.core.device_name() != name {
                    break; // renamed in Settings: tell plex.tv now
                }
                std::thread::sleep(Duration::from_secs(1));
            }
        }
    }
}

#[cfg(test)]
mod pubsub_tests {
    use super::*;

    #[test]
    fn reads_commands_relayed_by_plex_tv() {
        let r = relayed_command(r#"<Message command="processRemoteControlCommand"><Command path="/player/playback/seekTo" offset="61000" commandID="7" clientIdentifier="ha-1"/></Message>"#).unwrap();
        assert_eq!(r.path, "/player/playback/seekTo");
        assert_eq!(r.q("offset"), Some("61000"));
        assert_eq!(r.client(), "ha-1");
        // The query can also come in the path.
        let r = relayed_command(r#"<Message command="processRemoteControlCommand"><C path="player/playback/playMedia?key=%2Flibrary%2Fmetadata%2F5&amp;offset=0"/></Message>"#).unwrap();
        assert_eq!(r.path, "/player/playback/playMedia");
        assert_eq!(r.q("key"), Some("/library/metadata/5"));
        assert!(relayed_command(r#"<Message command="somethingElse"><C path="/x"/></Message>"#).is_none());
        assert!(relayed_command("").is_none());
    }
}
