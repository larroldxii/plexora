//! Casting: Plexora plays on another Plex player (Plexamp on a phone, tablet or PC, Plexora on a
//! PC, a Plex app on a TV), the way Plexamp's cast button does. The other side of remote.rs.
//!
//! - The players: plex.tv lists the devices on the Plex account that provide "player", with the
//!   addresses they answer on (players publish them there, as Plexora's own does).
//! - The songs go over as a Plex play queue on the server, so the player plays through them by
//!   itself (also with this phone asleep or the app closed), and this app follows along.
//! - Plex's remote-control ("companion") protocol, from the controller's side: commands to
//!   /player/playback/... and what's playing from /player/timeline/poll, which the UI gets as
//!   "cast" events.
//! - Speakers on the home network that aren't Plex players (WiiM, Google Nest, Chromecast...) are listed and played on too,
//!   in another way: speakers.rs.

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use anyhow::{bail, Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::player::EmitFn;
use crate::plex::{s, xml_attr, PlexPlayQueue, PlexTrack, PRODUCT};
use crate::nowplaying::{Report, PAUSED_EVERY, PLAYING_EVERY};
use crate::speakers::{is_speaker, CastNow, Look, Speaker};
use crate::{version, Core};

/// A Plex player on the account, as the cast list shows it.
#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub struct CastPlayer {
    /// Its clientIdentifier.
    pub id: String,
    pub name: String,
    /// "Plexamp", "Plexora", "Plex for Android (TV)"...
    pub product: String,
    pub platform: String,
    /// Where it answers, home-network addresses first.
    pub uris: Vec<String>,
    /// One of them is on the home network (on Android 17 that needs local network access).
    pub local: bool,
}

/// Playing on a player: the session (the "cast" events carry it) and the play queue sent there.
#[derive(Serialize, Clone, Debug)]
pub struct CastSession {
    pub session: u64,
    pub player: CastPlayer,
    pub queue: PlexPlayQueue,
}

/// What a player says it's playing (its music timeline).
#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct Timeline {
    /// "playing", "paused", "buffering" or "stopped".
    pub state: String,
    /// Milliseconds.
    pub time: u64,
    pub duration: u64,
    /// The song's rating key, and its entry in the play queue.
    pub key: String,
    pub item_id: String,
    pub queue_id: String,
    pub queue_version: u64,
    /// 0 to 100, when the player says.
    pub volume: Option<u32>,
    pub shuffle: bool,
    pub repeat: u8,
    /// A speaker was sent Plex's MP3 of the song, not the file itself. None: not known (a Plex
    /// player gets its songs by itself).
    pub converted: Option<bool>,
}

/// The music timeline in a /player/timeline/poll answer; None when there's none.
pub fn parse_timeline(xml: &str) -> Option<Timeline> {
    let head = xml
        .split("<Timeline ")
        .skip(1)
        .map(|t| t.split('>').next().unwrap_or(""))
        .find(|h| xml_attr(&format!(" {h}"), "type") == "music")?;
    let h = format!(" {head}");
    let a = |k: &str| xml_attr(&h, k);
    let num = |k: &str| a(k).parse::<f64>().ok().map(|v| v.max(0.0) as u64).unwrap_or(0);
    let key = {
        let r = a("ratingKey");
        if r.is_empty() { a("key").rsplit('/').next().unwrap_or("").to_string() } else { r }
    };
    let queue_id = {
        let q = a("playQueueID");
        if q.is_empty() {
            a("containerKey").split("/playQueues/").nth(1).map(|r| r.chars().take_while(char::is_ascii_digit).collect()).unwrap_or_default()
        } else {
            q
        }
    };
    let state = a("state");
    Some(Timeline {
        state: if state.is_empty() { "stopped".into() } else { state },
        time: num("time"),
        duration: num("duration"),
        key,
        item_id: a("playQueueItemID"),
        queue_id,
        queue_version: num("playQueueVersion"),
        volume: a("volume").parse::<f64>().ok().map(|v| v.clamp(0.0, 100.0).round() as u32),
        shuffle: a("shuffle") == "1",
        repeat: a("repeat").parse().unwrap_or(0),
        converted: None,
    })
}

/// The player being played on.
#[derive(Clone)]
struct Target {
    session: u64,
    player: CastPlayer,
    /// The address that answered.
    uri: String,
    queue_id: String,
    /// It's a speaker, not a Plex player.
    speaker: Option<Arc<Speaker>>,
}

pub struct Cast {
    core: Arc<Core>,
    emit: EmitFn,
    target: Mutex<Option<Target>>,
    sessions: AtomicU64,
    /// Goes up with every request to a player (players echo it, and some want it to grow).
    command: AtomicU64,
    /// The player's volume (0 to 100, once it has said), and when it was last set from here: what it
    /// says just after may be from before.
    volume: Mutex<(Option<u32>, Option<Instant>)>,
    /// What a Plex player last said it's playing, and when (for [`Cast::now`]), with the songs of
    /// its queue seen so far.
    heard: Mutex<Heard>,
}

#[derive(Default)]
struct Heard {
    session: u64,
    at: Option<(Timeline, Instant)>,
    songs: std::collections::HashMap<String, PlexTrack>,
}

/// Commands the UI may send to the player.
const COMMANDS: &[&str] = &["play", "pause", "stop", "skipNext", "skipPrevious", "seekTo", "skipTo", "setParameters", "stepForward", "stepBack"];
/// Parameters those commands take.
const PARAMS: &[&str] = &["offset", "key", "playQueueItemID", "volume", "shuffle", "repeat"];
/// How long a player may go unheard from before casting gives up on it.
const LOST_AFTER: Duration = Duration::from_secs(30);

impl Core {
    /// Where Plexora could play now: the Plex players on the account that answer, and the speakers on the home network.
    pub fn cast_players(&self) -> Result<Vec<CastPlayer>> {
        let (players, speakers) = std::thread::scope(|sc| {
            let near = sc.spawn(|| self.speakers());
            (self.plex_players().map(|p| self.answering(p)), near.join().unwrap_or_default())
        });
        let mut out = match players {
            Ok(p) => p,
            Err(_) if !speakers.is_empty() => Vec::new(),
            Err(e) => return Err(e),
        };
        out.extend(speakers);
        Ok(out)
    }

    /// The Plex players on the account (not this app itself).
    fn plex_players(&self) -> Result<Vec<CastPlayer>> {
        let st = self.settings();
        if st.plex.token.is_empty() {
            bail!("Sign in to Plex first (Plex page).");
        }
        let rb = self
            .http
            .get(format!("{}/api/v2/resources", self.plextv))
            .query(&[("includeHttps", "1"), ("includeRelay", "0"), ("includeIPv6", "0")])
            .timeout(Duration::from_secs(15))
            .header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", &st.plex.client_id)
            .header("X-Plex-Product", PRODUCT)
            .header("X-Plex-Version", version())
            .header("X-Plex-Token", &st.plex.token);
        let resp = rb.send().context("Couldn't reach plex.tv. Is this device online?")?;
        match resp.status().as_u16() {
            401 | 403 => bail!("Plex didn't accept the sign-in. Sign in to Plex again on the Plex page."),
            s if !(200..300).contains(&s) => bail!("plex.tv answered {}. Try again in a moment.", resp.status()),
            _ => {}
        }
        let v: Value = resp.json().context("plex.tv's answer couldn't be read")?;
        let me = [st.plex.client_id.as_str(), st.plex.player_client_id.as_str()];
        let mut out = Vec::new();
        for r in v.as_array().cloned().unwrap_or_default() {
            let id = s(&r["clientIdentifier"]);
            if id.is_empty() || me.contains(&id.as_str()) || !s(&r["provides"]).split(',').any(|p| p.trim() == "player") {
                continue;
            }
            let mut conns: Vec<(String, bool)> = r["connections"]
                .as_array()
                .cloned()
                .unwrap_or_default()
                .iter()
                .filter(|c| !c["relay"].as_bool().unwrap_or(false))
                .map(|c| (s(&c["uri"]).trim_end_matches('/').to_string(), c["local"].as_bool().unwrap_or(false)))
                .filter(|(u, _)| u.starts_with("http"))
                .collect();
            conns.sort_by_key(|(_, local)| !*local);
            let mut uris: Vec<String> = Vec::new();
            for (u, _) in &conns {
                if !uris.contains(u) {
                    uris.push(u.clone());
                }
            }
            out.push(CastPlayer {
                id,
                name: s(&r["name"]),
                product: s(&r["product"]),
                platform: s(&r["platform"]),
                local: conns.iter().any(|(_, l)| *l),
                uris,
            });
        }
        out.sort_by_key(|p| p.name.to_lowercase());
        Ok(out)
    }

    /// Those of these players that answer from here. Plex keeps listing ones that are off or on another
    /// network, and what it says of whether they're on is often old, so each is asked, all at once.
    fn answering(&self, players: Vec<CastPlayer>) -> Vec<CastPlayer> {
        std::thread::scope(|sc| {
            let asked: Vec<_> = players
                .into_iter()
                .map(|p| {
                    let at: Vec<_> = p.uris.iter().cloned().map(|u| { let id = p.id.clone(); sc.spawn(move || self.answers(&id, &u)) }).collect();
                    (p, at)
                })
                .collect();
            asked.into_iter().filter_map(|(p, at)| at.into_iter().any(|t| t.join().unwrap_or(false)).then_some(p)).collect()
        })
    }

    /// Whether a player answers at this address. It isn't sent the sign-in: an old address may be someone
    /// else's by now. One that wants it (401, 403) is there too.
    fn answers(&self, id: &str, uri: &str) -> bool {
        self.ask_player(id, uri, "/resources", &[], Duration::from_secs(3), "").is_ok_and(|r| r.status().is_success() || matches!(r.status().as_u16(), 401 | 403))
    }

    /// A request to a player, as a controller makes them.
    fn ask_player(&self, id: &str, uri: &str, path: &str, query: &[(&str, String)], timeout: Duration, token: &str) -> reqwest::Result<reqwest::blocking::Response> {
        let st = self.settings();
        let mut rb = self
            .http
            .get(format!("{uri}{path}"))
            .query(query)
            .timeout(timeout)
            .header("X-Plex-Client-Identifier", &st.plex.client_id)
            .header("X-Plex-Target-Client-Identifier", id)
            .header("X-Plex-Product", PRODUCT)
            .header("X-Plex-Version", version())
            .header("X-Plex-Device-Name", crate::plex::name_header(&self.device_name()))
            .header("X-Plex-Platform", std::env::consts::OS)
            .header("Accept", "application/xml");
        if !token.is_empty() {
            rb = rb.header("X-Plex-Token", token);
        }
        rb.send()
    }
}

impl Cast {
    pub fn new(core: Arc<Core>, emit: EmitFn) -> Arc<Cast> {
        Arc::new(Cast { core, emit, target: Mutex::new(None), sessions: AtomicU64::new(0), command: AtomicU64::new(0), volume: Mutex::new((None, None)), heard: Mutex::default() })
    }

    fn lock(&self) -> MutexGuard<'_, Option<Target>> {
        self.target.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn current(&self) -> Result<Target> {
        self.lock().clone().context("Not playing on another player.")
    }

    /// A command to a player.
    fn send(&self, player: &CastPlayer, uri: &str, path: &str, query: &[(&str, String)], timeout: Duration) -> Result<String> {
        let mut q: Vec<(&str, String)> = query.to_vec();
        q.push(("commandID", (self.command.fetch_add(1, Ordering::SeqCst) + 1).to_string()));
        let resp = self
            .core
            .ask_player(&player.id, uri, path, &q, timeout, &self.core.settings().plex.token)
            .with_context(|| format!("Can't reach {}", player.name))?;
        let status = resp.status();
        if !status.is_success() {
            bail!("{} answered {status}", player.name);
        }
        Ok(resp.text().unwrap_or_default())
    }

    /// The first of the player's addresses that answers.
    fn reach(&self, p: &CastPlayer) -> Result<String> {
        if p.uris.is_empty() {
            bail!("{} hasn't told Plex where it can be reached. Is it on, signed in to your Plex account, and set to be found on the network?", p.name);
        }
        for u in &p.uris {
            if self.core.answers(&p.id, u) {
                return Ok(u.clone());
            }
        }
        bail!("{} isn't answering. Is it on and on the same network?", p.name)
    }

    /// Plays these songs (Plex rating keys) on the player, from `keys[start]`, `offset_ms` in.
    pub fn start(self: &Arc<Self>, player: CastPlayer, keys: Vec<String>, start: usize, offset_ms: u64, shuffle: bool, repeat: u8) -> Result<CastSession> {
        if keys.is_empty() {
            bail!("Nothing to play there.");
        }
        if is_speaker(&player) {
            return self.start_speaker(player, &keys, start, offset_ms, shuffle, repeat);
        }
        let same = self.lock().as_ref().filter(|t| t.player.id == player.id).map(|t| t.uri.clone());
        let uri = match same {
            Some(u) => u,
            None => self.reach(&player)?,
        };
        let queue = self.core.plex_queue_songs(&keys, start.min(keys.len() - 1), shuffle, repeat)?;
        let first = queue.tracks.get(queue.selected).map(|t| t.key.clone()).unwrap_or_default();
        let st = self.core.settings();
        let server = reqwest::Url::parse(st.plex.server_url.trim()).context("The Plex server's address isn't set.")?;
        let mid = self.core.plex_machine_id()?;
        let params = [
            ("key", format!("/library/metadata/{first}")),
            ("offset", offset_ms.to_string()),
            ("machineIdentifier", mid),
            ("protocol", server.scheme().to_string()),
            ("address", server.host_str().unwrap_or_default().to_string()),
            ("port", server.port_or_known_default().unwrap_or(32400).to_string()),
            ("token", st.plex_server_token().to_string()),
            ("containerKey", format!("/playQueues/{}?own=1&window=200", queue.id)),
            ("providerIdentifier", "com.plexapp.plugins.library".into()),
            ("shuffle", u8::from(shuffle).to_string()),
            ("repeat", repeat.min(2).to_string()),
            ("type", "music".into()),
        ];
        self.send(&player, &uri, "/player/playback/playMedia", &params, Duration::from_secs(15))?;
        self.begin(player, uri, queue, None)
    }

    /// The same on a speaker (speakers.rs).
    fn start_speaker(self: &Arc<Self>, player: CastPlayer, keys: &[String], start: usize, offset_ms: u64, shuffle: bool, repeat: u8) -> Result<CastSession> {
        let queue = self.core.plex_queue_songs(keys, start.min(keys.len() - 1), shuffle, repeat)?;
        let speaker = Speaker::open(self.core.clone(), &player, &queue, repeat)?;
        speaker.start(offset_ms)?;
        self.begin(player, String::new(), queue, Some(speaker))
    }

    fn begin(self: &Arc<Self>, player: CastPlayer, uri: String, queue: PlexPlayQueue, speaker: Option<Arc<Speaker>>) -> Result<CastSession> {
        let session = self.sessions.fetch_add(1, Ordering::SeqCst) + 1;
        let on_speaker = speaker.is_some();
        *crate::util::lock(&self.heard) = Heard { session, at: None, songs: queue.tracks.iter().map(|t| (t.key.clone(), t.clone())).collect() };
        *crate::util::lock(&self.volume) = (None, None);
        let before = self.lock().replace(Target { session, player: player.clone(), uri, queue_id: queue.id.clone(), speaker });
        // Moved over from another player: that one stops.
        if let Some(old) = before.filter(|t| t.player.id != player.id) {
            let me = self.clone();
            std::thread::spawn(move || me.stop_target(&old));
        }
        let me = self.clone();
        std::thread::Builder::new().name("cast-poll".into()).spawn(move || if on_speaker { me.follow_speaker(session) } else { me.follow(session) })?;
        Ok(CastSession { session, player, queue })
    }

    fn stop_target(&self, t: &Target) {
        match &t.speaker {
            Some(s) => s.stop(),
            None => {
                let _ = self.send(&t.player, &t.uri, "/player/playback/stop", &[("type", "music".into())], Duration::from_secs(5));
            }
        }
    }

    /// What the player cast to is playing (None: nothing cast).
    pub fn now(&self) -> Option<CastNow> {
        let t = self.lock().clone()?;
        if let Some(s) = t.speaker {
            return Some(s.now());
        }
        let h = crate::util::lock(&self.heard);
        // (just sent over: it hasn't said yet)
        let Some((tl, at)) = h.at.as_ref().filter(|_| h.session == t.session) else {
            return Some(CastNow { title: t.player.name, state: "paused".into(), ..Default::default() });
        };
        let song = h.songs.get(&tl.key);
        let playing = tl.state == "playing";
        Some(CastNow {
            title: song.map_or_else(|| t.player.name.clone(), |s| s.title.clone()),
            artist: song.map(|s| s.artist.clone()).unwrap_or_default(),
            album: song.map(|s| s.album.clone()).unwrap_or_default(),
            art_url: song.map(|s| s.art_url.clone()).unwrap_or_default(),
            state: if playing { "playing" } else { "paused" }.into(),
            pos: tl.time as f64 / 1000.0 + if playing { at.elapsed().as_secs_f64() } else { 0.0 },
            dur: tl.duration as f64 / 1000.0,
        })
    }

    /// Notes what a Plex player says, looking up a song that wasn't in the queue sent to it.
    fn hear(&self, session: u64, tl: &Timeline) {
        let known = {
            let mut h = crate::util::lock(&self.heard);
            if h.session != session {
                return;
            }
            h.at = Some((tl.clone(), Instant::now()));
            tl.key.is_empty() || h.songs.contains_key(&tl.key)
        };
        if !known {
            let song = self.core.plex_tracks(std::slice::from_ref(&tl.key)).ok().and_then(|v| v.into_iter().next());
            // (kept when it isn't found too, so it isn't asked for each time)
            crate::util::lock(&self.heard).songs.insert(tl.key.clone(), song.unwrap_or_default());
        }
    }

    /// The volume of the player cast to, 0 to 100 (None: not casting, or it hasn't said).
    pub fn volume_now(&self) -> Option<u32> {
        self.lock().as_ref()?;
        crate::util::lock(&self.volume).0
    }

    fn heard_volume(&self, v: Option<u32>) {
        let mut g = crate::util::lock(&self.volume);
        if v.is_some() && g.1.map_or(true, |t| t.elapsed() > Duration::from_millis(2500)) {
            g.0 = v;
        }
    }

    /// A command to the player playing (see COMMANDS), with its parameters.
    pub fn command(&self, cmd: &str, params: &[(String, String)]) -> Result<()> {
        if !COMMANDS.contains(&cmd) {
            bail!("Unknown command: {cmd}");
        }
        let t = self.current()?;
        if let Some(v) = params.iter().find(|(k, _)| k == "volume").and_then(|(_, v)| v.parse::<u32>().ok()) {
            *crate::util::lock(&self.volume) = (Some(v.min(100)), Some(Instant::now()));
        }
        if let Some(s) = &t.speaker {
            return s.command(cmd, params);
        }
        let mut q: Vec<(&str, String)> = params.iter().filter_map(|(k, v)| PARAMS.iter().find(|p| **p == k).map(|p| (*p, v.clone()))).collect();
        q.push(("type", "music".into()));
        self.send(&t.player, &t.uri, &format!("/player/playback/{cmd}"), &q, Duration::from_secs(8))?;
        Ok(())
    }

    /// The play queue on the player now (after it changed it: shuffle, or another controller).
    pub fn queue(&self, id: Option<&str>) -> Result<PlexPlayQueue> {
        let t = self.current()?;
        if let Some(s) = &t.speaker {
            return Ok(s.queue());
        }
        let id = id.filter(|i| !i.is_empty()).map(str::to_string).unwrap_or(t.queue_id);
        let pq = self.core.plex_play_queue_window(&id, crate::plex::CAST_WINDOW)?;
        if let Some(t) = self.lock().as_mut() {
            t.queue_id = pq.id.clone();
        }
        Ok(pq)
    }

    /// Tells the player its play queue changed.
    fn refresh(&self, t: &Target) {
        let _ = self.send(&t.player, &t.uri, "/player/playback/refreshPlayQueue", &[("playQueueID", t.queue_id.clone()), ("type", "music".into())], Duration::from_secs(8));
    }

    /// Adds songs to what the player plays: at the end, or right after `after` (a playQueueItemID).
    pub fn add(&self, keys: &[String], after: Option<&str>) -> Result<PlexPlayQueue> {
        let t = self.current()?;
        let pq = self.core.plex_queue_add(&t.queue_id, keys, after)?;
        if let Some(s) = &t.speaker {
            return Ok(s.added(pq, after));
        }
        self.refresh(&t);
        Ok(pq)
    }

    /// Takes a song (its playQueueItemID) out of what the player plays.
    pub fn remove(&self, item: &str) -> Result<PlexPlayQueue> {
        let t = self.current()?;
        let pq = self.core.plex_queue_remove(&t.queue_id, item)?;
        if let Some(s) = &t.speaker {
            return Ok(s.removed(item));
        }
        self.refresh(&t);
        Ok(pq)
    }

    /// Stops playing on the player (with `stop_player`, it stops too; else it carries on).
    pub fn stop(&self, stop_player: bool) {
        let t = self.lock().take();
        if let (Some(t), true) = (t, stop_player) {
            self.stop_target(&t);
        }
    }

    /// Walks a speaker through the queue while this session lasts, says what it plays as "cast"
    /// events, and tells the Plex server (so the plays count, as with any player).
    fn follow_speaker(self: Arc<Self>, session: u64) {
        let mut unheard: Option<Instant> = None;
        let mut last = Timeline::default();
        let mut told: Option<(Report, Instant)> = None;
        let end = |told: &mut Option<(Report, Instant)>, time_ms: u64| {
            if let Some((mut r, _)) = told.take() {
                r.state = "stopped";
                r.time_ms = r.time_ms.max(time_ms);
                let _ = self.core.send_timeline(&r);
            }
        };
        let mut n = 0u32;
        loop {
            let speaker = self.lock().as_ref().filter(|t| t.session == session).and_then(|t| t.speaker.clone());
            let Some(speaker) = speaker else {
                end(&mut told, last.time);
                return;
            };
            let gone = match speaker.look(n % 5 == 0) {
                Ok(Look::Playing(tl)) => {
                    unheard = None;
                    if self.lock().as_ref().map(|t| t.session) != Some(session) {
                        continue;
                    }
                    let mut v = serde_json::to_value(&tl).unwrap_or_default();
                    v["session"] = json!(session);
                    self.heard_volume(tl.volume);
                    (self.emit)("cast", v);
                    // The server: each change, and every few seconds.
                    let state = match tl.state.as_str() {
                        "playing" => Some("playing"),
                        "paused" => Some("paused"),
                        _ => None,
                    };
                    if told.as_ref().is_some_and(|(r, _)| r.key != tl.key || tl.state == "stopped") {
                        let at = if last.key == tl.key { tl.time } else { last.time };
                        end(&mut told, at);
                    }
                    if let Some(state) = state.filter(|_| !tl.key.is_empty()) {
                        let every = if state == "playing" { PLAYING_EVERY } else { PAUSED_EVERY };
                        if told.as_ref().map_or(true, |(r, at)| r.state != state || at.elapsed() >= every) {
                            let r = Report { key: tl.key.clone(), state, time_ms: tl.time, dur_ms: tl.duration };
                            if self.core.send_timeline(&r).is_some() {
                                speaker.stop(); // stopped from the server's Dashboard
                            }
                            told = Some((r, Instant::now()));
                        }
                    }
                    last = tl;
                    None
                }
                Ok(Look::Taken) => Some("taken".to_string()),
                Err(e) => {
                    let since = *unheard.get_or_insert_with(Instant::now);
                    (since.elapsed() >= LOST_AFTER).then(|| format!("{e:#}"))
                }
            };
            if let Some(why) = gone {
                end(&mut told, last.time);
                let mut g = self.lock();
                if g.as_ref().map(|t| t.session) == Some(session) {
                    *g = None;
                    drop(g);
                    (self.emit)("cast", json!({ "session": session, "gone": true, "error": why, "time": last.time, "key": last.key, "item_id": last.item_id }));
                }
                return;
            }
            n += 1;
            std::thread::sleep(Duration::from_millis(if unheard.is_some() { 2000 } else { 900 }));
        }
    }

    /// Follows what the player plays while this session lasts, as "cast" events.
    fn follow(self: Arc<Self>, session: u64) {
        let mut unheard: Option<Instant> = None;
        let mut last = Timeline::default();
        loop {
            let Some(t) = self.lock().clone().filter(|t| t.session == session) else { return };
            let asked = Instant::now();
            // wait=1: the player holds the answer until something changes (or a while passes).
            match self.send(&t.player, &t.uri, "/player/timeline/poll", &[("wait", "1".into())], Duration::from_secs(25)) {
                Ok(xml) => {
                    unheard = None;
                    if self.lock().as_ref().map(|t| t.session) != Some(session) {
                        return;
                    }
                    let tl = parse_timeline(&xml).unwrap_or_else(|| Timeline { state: "stopped".into(), ..Default::default() });
                    let mut v = serde_json::to_value(&tl).unwrap_or_default();
                    v["session"] = json!(session);
                    self.heard_volume(tl.volume);
                    self.hear(session, &tl);
                    (self.emit)("cast", v);
                    last = tl;
                    // Players that answer at once instead of waiting: not more than once a second.
                    if let Some(rest) = Duration::from_millis(900).checked_sub(asked.elapsed()) {
                        std::thread::sleep(rest);
                    }
                }
                Err(e) => {
                    let since = *unheard.get_or_insert_with(Instant::now);
                    if since.elapsed() >= LOST_AFTER {
                        let mut g = self.lock();
                        if g.as_ref().map(|t| t.session) == Some(session) {
                            *g = None;
                            drop(g);
                            (self.emit)("cast", json!({ "session": session, "gone": true, "error": format!("{e:#}"), "time": last.time, "key": last.key, "item_id": last.item_id }));
                        }
                        return;
                    }
                    std::thread::sleep(Duration::from_secs(2));
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;

    /// A tiny HTTP server answering `(method, path, query)` with `body`; every request is kept.
    fn serve(log: Arc<Mutex<Vec<String>>>, body: impl Fn(&str, &str, &HashMap<String, String>) -> Option<String> + Send + 'static) -> String {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = format!("http://{}", l.local_addr().unwrap());
        std::thread::spawn(move || {
            for stream in l.incoming().flatten() {
                let mut r = BufReader::new(stream.try_clone().unwrap());
                let mut line = String::new();
                if r.read_line(&mut line).is_err() {
                    continue;
                }
                loop {
                    let mut h = String::new();
                    if r.read_line(&mut h).unwrap_or(0) <= 2 {
                        break;
                    }
                }
                let mut parts = line.split_whitespace();
                let method = parts.next().unwrap_or("GET").to_string();
                let target = parts.next().unwrap_or("/").to_string();
                let url = reqwest::Url::parse(&format!("http://x{target}")).unwrap();
                let q: HashMap<String, String> = url.query_pairs().map(|(k, v)| (k.into_owned(), v.into_owned())).collect();
                log.lock().unwrap().push(format!("{method} {} {}", url.path(), url.query().unwrap_or("")));
                let (status, text) = match body(&method, url.path(), &q) {
                    Some(b) => ("200 OK", b),
                    None => ("404 Not Found", String::new()),
                };
                let mut out = stream;
                let _ = write!(out, "HTTP/1.1 {status}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{text}", text.len());
            }
        });
        addr
    }

    #[test]
    fn reads_a_players_timeline() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?><MediaContainer commandID="7" location="fullScreenMusic">
            <Timeline type="video" state="stopped"/>
            <Timeline state="playing" time="61234" duration="200000" ratingKey="1002" key="/library/metadata/1002" type="music" volume="80" shuffle="1" repeat="2" playQueueID="55" playQueueVersion="3" playQueueItemID="9002" containerKey="/playQueues/55"/>
            <Timeline type="photo" state="stopped"/></MediaContainer>"#;
        let t = parse_timeline(xml).unwrap();
        assert_eq!(t.state, "playing");
        assert_eq!((t.time, t.duration), (61234, 200000));
        assert_eq!((t.key.as_str(), t.item_id.as_str(), t.queue_id.as_str(), t.queue_version), ("1002", "9002", "55", 3));
        assert_eq!((t.volume, t.shuffle, t.repeat), (Some(80), true, 2));
        // Nothing playing: the music timeline just says stopped.
        let t = parse_timeline(r#"<MediaContainer><Timeline type="music" state="stopped" time="0"/></MediaContainer>"#).unwrap();
        assert_eq!((t.state.as_str(), t.key.as_str()), ("stopped", ""));
        // The queue named only in containerKey, the song only in key.
        let t = parse_timeline(r#"<MediaContainer><Timeline state="paused" key="/library/metadata/77" containerKey="/playQueues/12?own=1" type="music"/></MediaContainer>"#).unwrap();
        assert_eq!((t.key.as_str(), t.queue_id.as_str()), ("77", "12"));
        assert!(parse_timeline("<MediaContainer/>").is_none());
    }

    #[test]
    fn plays_the_queue_on_another_player() {
        let log = Arc::new(Mutex::new(Vec::new()));
        // The Plex server: its identity and the play queues made on it.
        let queue = |sel: &str| {
            format!(
                r#"{{"MediaContainer":{{"playQueueID":55,"playQueueVersion":1,"playQueueSelectedItemID":"{sel}","Metadata":[
                {{"ratingKey":"1001","title":"One","playQueueItemID":"9001","type":"track"}},
                {{"ratingKey":"1002","title":"Two","playQueueItemID":"9002","type":"track"}},
                {{"ratingKey":"1003","title":"Three","playQueueItemID":"9003","type":"track"}}]}}}}"#
            )
        };
        let server = serve(log.clone(), move |m, p, _| match (m, p) {
            (_, "/identity") => Some(r#"{"MediaContainer":{"machineIdentifier":"srv1"}}"#.into()),
            ("POST", "/playQueues") => Some(queue("9002")),
            (_, "/playQueues/55") => Some(queue("9002")),
            ("PUT", _) => Some(queue("9002")),
            _ => None,
        });
        // The player: Plexamp in the living room.
        let player = serve(log.clone(), |_, p, _| match p {
            "/resources" => Some("<MediaContainer><Player title=\"Living Room\"/></MediaContainer>".into()),
            "/player/timeline/poll" => Some(r#"<MediaContainer><Timeline type="music" state="playing" time="5000" duration="180000" ratingKey="1002" playQueueID="55" playQueueItemID="9002" playQueueVersion="1"/></MediaContainer>"#.into()),
            p if p.starts_with("/player/playback/") => Some("<Response code=\"200\" status=\"OK\"/>".into()),
            _ => None,
        });
        // plex.tv: the account's devices (this app, its own player, a server, and three players).
        let resources = format!(
            r#"[{{"name":"Plexora","clientIdentifier":"me","provides":"client,controller","connections":[]}},
               {{"name":"Plexora","clientIdentifier":"my-player","provides":"client,player,pubsub-player","connections":[{{"uri":"http://127.0.0.1:1","local":true}}]}},
               {{"name":"Home","clientIdentifier":"srv1","provides":"server","connections":[]}},
               {{"name":"Old TV","clientIdentifier":"tv","product":"Plex for Android (TV)","provides":"player","presence":false,"connections":[]}},
               {{"name":"Office PC","clientIdentifier":"off","product":"Plexora","provides":"player","presence":true,"connections":[{{"uri":"http://127.0.0.1:1","local":true}}]}},
               {{"name":"Living Room","clientIdentifier":"amp","product":"Plexamp","platform":"Linux","provides":"client,player,pubsub-player","presence":false,
                 "connections":[{{"uri":"https://relay.example","local":false,"relay":true}},{{"uri":"{player}","local":true,"relay":false}}]}}]"#
        );
        let plextv = serve(Arc::new(Mutex::new(Vec::new())), move |_, p, _| (p == "/api/v2/resources").then(|| resources.clone()));

        let dir = std::env::temp_dir().join(format!("plexhub-cast-{}", std::process::id()));
        let mut core = Core::open(dir.clone()).unwrap();
        core.plextv = plextv;
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.client_id = "me".into();
            s.plex.player_client_id = "my-player".into();
            s.plex.server_url = server.clone();
        })
        .unwrap();
        let core = Arc::new(core);

        // The list: other players only, without the relay.
        let players = core.plex_players().unwrap();
        assert_eq!(players.iter().map(|p| p.id.as_str()).collect::<Vec<_>>(), ["amp", "off", "tv"]);
        // Only the one that answers is offered: not one that's off, nor one without an address.
        let players = core.answering(players);
        assert_eq!(players.iter().map(|p| p.id.as_str()).collect::<Vec<_>>(), ["amp"]);
        assert_eq!(players[0].uris, [player.clone()]);
        assert!(players[0].local);

        let events = Arc::new(Mutex::new(Vec::<Value>::new()));
        let ev = events.clone();
        let cast = Cast::new(core.clone(), Arc::new(move |name: &str, v: Value| if name == "cast" { ev.lock().unwrap().push(v) }));
        let keys: Vec<String> = ["1001", "1002", "1003"].iter().map(|k| k.to_string()).collect();
        let s = cast.start(players[0].clone(), keys.clone(), 1, 61000, false, 2).unwrap();
        assert_eq!((s.queue.id.as_str(), s.queue.selected, s.queue.tracks.len()), ("55", 1, 3));

        let reqs = log.lock().unwrap().clone();
        // The play queue: these songs on this server, starting at the second.
        let made = reqs.iter().find(|r| r.starts_with("POST /playQueues")).expect("play queue made");
        assert!(made.contains("uri=server%3A%2F%2Fsrv1%2Fcom.plexapp.plugins.library%2Flibrary%2Fmetadata%2F1001%2C1002%2C1003"), "{made}");
        assert!(made.contains("key=%2Flibrary%2Fmetadata%2F1002") && made.contains("repeat=2"), "{made}");
        // The player is told to play it, from 61 seconds in, and where the server is.
        let play = reqs.iter().find(|r| r.starts_with("GET /player/playback/playMedia")).expect("playMedia sent");
        for want in ["key=%2Flibrary%2Fmetadata%2F1002", "offset=61000", "machineIdentifier=srv1", "containerKey=%2FplayQueues%2F55", "token=tok", "address=127.0.0.1", "commandID="] {
            assert!(play.contains(want), "{want} missing from {play}");
        }

        // What it plays comes back as events.
        let deadline = Instant::now() + Duration::from_secs(5);
        while events.lock().unwrap().is_empty() && Instant::now() < deadline {
            std::thread::sleep(Duration::from_millis(50));
        }
        let first = events.lock().unwrap().first().cloned().expect("a cast event");
        assert_eq!((first["session"].as_u64(), first["item_id"].as_str(), first["time"].as_u64()), (Some(s.session), Some("9002"), Some(5000)));

        // Commands, with only the parameters they take.
        cast.command("seekTo", &[("offset".into(), "90000".into()), ("bogus".into(), "1".into())]).unwrap();
        assert!(cast.command("format", &[]).is_err());
        let seek = log.lock().unwrap().iter().rev().find(|r| r.contains("/player/playback/seekTo")).cloned().unwrap();
        assert!(seek.contains("offset=90000") && !seek.contains("bogus"), "{seek}");

        // Play next: added to the queue, moved after the song playing, and the player told.
        cast.add(&["1004".to_string()], Some("9002")).unwrap();
        let reqs = log.lock().unwrap().clone();
        assert!(reqs.iter().any(|r| r.starts_with("PUT /playQueues/55 ") && r.contains("metadata%2F1004")));
        assert!(reqs.iter().any(|r| r.starts_with("PUT /playQueues/55/items/9003/move") && r.contains("after=9002")));
        assert!(reqs.iter().any(|r| r.contains("/player/playback/refreshPlayQueue") && r.contains("playQueueID=55")));

        // Songs not from the Plex library can't go.
        assert!(cast.add(&["../../x".to_string()], None).is_err());

        // Stopping: the player is told, and the events stop.
        cast.stop(true);
        assert!(log.lock().unwrap().iter().any(|r| r.contains("/player/playback/stop")));
        assert!(cast.command("play", &[]).is_err());
        let _ = std::fs::remove_dir_all(dir);
    }
}
