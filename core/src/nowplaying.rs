//! Tells the Plex server what's playing here, so it shows in the server's Dashboard (Now Playing
//! and the activity history) like any other Plex player, and the server counts the play.
//!
//! Plex players report "timelines" to the server: `/:/timeline` with the song, its position and
//! the state, when anything changes and every few seconds while playing. When the song changes
//! or playback stops, the last song gets a final "stopped" report so the server ends its session.

use std::sync::Arc;
use std::time::{Duration, Instant};

use crate::player::Player;
use crate::Core;

/// How often to report while nothing changes.
const PLAYING_EVERY: Duration = Duration::from_secs(10);
const PAUSED_EVERY: Duration = Duration::from_secs(30);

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
struct Report {
    key: String,
    state: &'static str,
    time_ms: u64,
    dur_ms: u64,
}

impl Core {
    fn send_timeline(&self, r: &Report) {
        let q = [
            ("ratingKey", r.key.clone()),
            ("key", format!("/library/metadata/{}", r.key)),
            ("state", r.state.to_string()),
            ("time", r.time_ms.to_string()),
            ("duration", r.dur_ms.to_string()),
            ("hasMDE", "1".to_string()),
        ];
        if let Err(e) = self.plex_get("/:/timeline", &q) {
            crate::log::add("plex", &format!("Now Playing report failed: {e:#}"));
        }
    }
}

/// Watches the player and reports to the Plex server, for as long as the app runs.
pub fn start(core: Arc<Core>, player: Arc<Player>) {
    let _ = std::thread::Builder::new().name("plex-nowplaying".into()).spawn(move || {
        // The last report sent, and the latest seen (whose position ends the session).
        let mut sent: Option<Report> = None;
        let mut seen: Option<Report> = None;
        let mut sent_at = Instant::now();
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
            // Stopped, or on to another song: end the last one's session.
            if let Some(prev) = &sent {
                if now.as_ref().map_or(true, |n| n.key != prev.key) {
                    let mut end = seen.clone().filter(|r| r.key == prev.key).unwrap_or_else(|| prev.clone());
                    end.state = "stopped";
                    core.send_timeline(&end);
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
                    core.send_timeline(n);
                    sent = Some(n.clone());
                    sent_at = Instant::now();
                }
            }
            seen = now;
        }
    });
}
