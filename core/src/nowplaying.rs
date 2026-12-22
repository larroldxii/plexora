//! Tells the Plex server what's playing here, so it shows in the server's Dashboard (Now Playing
//! and the activity history) like any other Plex player, and the server counts the play.
//!
//! Plex players report "timelines" to the server: `/:/timeline` with the song, its position and
//! the state, when anything changes and every few seconds while playing. When the song changes
//! or playback stops, the last song gets a final "stopped" report so the server ends its session.
//!
//! The server links the report to the song's stream by the client id in the stream's address
//! (plex.rs, to_track). That gives the session an id, so it can be stopped from the Dashboard
//! (⋯ › Stop playback): the server cuts the stream and answers the next report with
//! terminationText, the reason given there. Plexora then pauses and shows it.

use std::sync::Arc;
use std::time::{Duration, Instant};

use crate::player::{EmitFn, Player};
use crate::Core;

/// How often to report while nothing changes.
pub(crate) const PLAYING_EVERY: Duration = Duration::from_secs(5);
pub(crate) const PAUSED_EVERY: Duration = Duration::from_secs(30);

/// Plex's name for a player state; None when nothing is playing.
fn plex_state(state: &str) -> Option<&'static str> {
    match state {
        "playing" => Some("playing"),
        "paused" => Some("paused"),
        "loading" => Some("buffering"),
        _ => None,
    }
}

#[derive(Clone, PartialEq, Debug)]
pub(crate) struct Report {
    pub key: String,
    pub state: &'static str,
    pub time_ms: u64,
    pub dur_ms: u64,
}

impl Core {
    /// Sends a report. Some(reason) when the server says this playback was stopped from its Dashboard.
    pub(crate) fn send_timeline(&self, r: &Report) -> Option<String> {
        let q = [
            ("ratingKey", r.key.clone()),
            ("key", format!("/library/metadata/{}", r.key)),
            ("state", r.state.to_string()),
            ("time", r.time_ms.to_string()),
            ("duration", r.dur_ms.to_string()),
            ("hasMDE", "1".to_string()),
        ];
        let me = self.session_client_id();
        match self.plex_call_as(reqwest::Method::GET, "/:/timeline", &q, Some(&me)) {
            Ok(v) => {
                let mc = &v["MediaContainer"];
                let text = mc["terminationText"].as_str().unwrap_or("").trim().to_string();
                (!text.is_empty() || !mc["terminationCode"].is_null()).then(|| if text.is_empty() { "Your Plex server stopped this playback.".to_string() } else { text })
            }
            Err(e) => {
                crate::log::add("plex", &format!("Now Playing report failed: {e:#}"));
                None
            }
        }
    }
}

/// Watches the player and reports to the Plex server, for as long as the app runs.
pub fn start(core: Arc<Core>, player: Arc<Player>, emit: EmitFn) {
    let _ = std::thread::Builder::new().name("plex-nowplaying".into()).spawn(move || {
        // The last report sent, and the latest seen (whose position ends the session).
        let mut sent: Option<Report> = None;
        let mut seen: Option<Report> = None;
        let mut sent_at = Instant::now();
        let mut stopped_key = String::new();
        loop {
            std::thread::sleep(Duration::from_secs(1));
            let s = player.status();
            let now = match plex_state(&s.state) {
                Some(state) if !s.key.is_empty() => Some(Report {
                    key: s.key.clone(),
                    state,
                    time_ms: (s.pos.max(0.0) * 1000.0) as u64,
                    dur_ms: (s.dur.max(0.0) * 1000.0) as u64,
                }),
                _ => None,
            };
            // After a stop from the Dashboard, stay quiet until another song plays (or it's played again).
            if !stopped_key.is_empty() {
                if now.as_ref().is_some_and(|n| n.key == stopped_key && n.state != "playing") {
                    continue;
                }
                stopped_key.clear();
            }
            // Stopped, or on to another song: end the last one's session.
            if let Some(prev) = &sent {
                if now.as_ref().map_or(true, |n| n.key != prev.key) {
                    let mut end = seen.clone().filter(|r| r.key == prev.key).unwrap_or_else(|| prev.clone());
                    end.state = "stopped";
                    let _ = core.send_timeline(&end);
                    sent = None;
                }
            }
            if let Some(n) = &now {
                let due = match &sent {
                    None => true,
                    Some(prev) => {
                        let every = if n.state == "playing" { PLAYING_EVERY } else { PAUSED_EVERY };
                        // A jump in position (a seek) is worth reporting at once.
                        let moved = if prev.state == "playing" { sent_at.elapsed().as_millis() as u64 } else { 0 };
                        let seeked = n.time_ms.abs_diff(prev.time_ms + moved) > 3000;
                        n.state != prev.state || seeked || sent_at.elapsed() >= every
                    }
                };
                if due {
                    if let Some(why) = core.send_timeline(n) {
                        // Stopped from the server's Dashboard: pause here too and say why.
                        crate::log::add("plex", &format!("Stopped from the Plex Dashboard: {why}"));
                        player.pause();
                        emit("remote", serde_json::json!({ "cmd": "stop", "message": why }));
                        let mut end = n.clone();
                        end.state = "stopped";
                        let _ = core.send_timeline(&end);
                        sent = None;
                        seen = None;
                        // Until this song changes, don't report it again (it would start a new session).
                        stopped_key = n.key.clone();
                        continue;
                    }
                    sent = Some(n.clone());
                    sent_at = Instant::now();
                }
            }
            seen = now;
        }
    });
}
