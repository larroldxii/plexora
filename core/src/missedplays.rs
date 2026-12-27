//! The plays Plex couldn't be told of as they happened, kept to be sent once it can be reached
//! (missed-plays.json).
//!
//! A Plex server counts a play when it's told of a place in the first half of a song (after 0:00)
//! and then of one past 90% of it. So a play is missed when it went that way here, a report of it
//! failed, and those two didn't both arrive. Where every report arrived, whatever the server made
//! of it stands.

use std::path::PathBuf;
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::nowplaying::Report;
use crate::{util, Core};

const FILE: &str = "missed-plays.json";
const HALF: f64 = 0.5;
const END: f64 = 0.9;
/// How many are sent in one go, between the reports of what's playing.
const AT_ONCE: usize = 20;
const MOST: usize = 5000;

/// A song played to its end that the server doesn't know of. `at`: seconds since 1970.
#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub(crate) struct MissedPlay {
    pub server: String,
    pub key: String,
    pub dur_ms: u64,
    pub at: u64,
}

/// What became of telling the server of a missed play.
pub(crate) enum Sent {
    /// It knows now, or the song has gone from the library and there's nothing to count.
    Done,
    /// The server can't be reached: no use trying the others.
    Unreachable,
    /// It didn't take this one: another time.
    Refused,
}

/// One song being played, from its start to its end.
#[derive(Default)]
struct Play {
    id: u64,
    key: String,
    place: f64,
    /// Heard in its first half, and then to its end.
    early: bool,
    ended: bool,
    /// The server was told of each of those, and whether anything didn't reach it.
    told_early: bool,
    told_end: bool,
    failed: bool,
    missed: Option<MissedPlay>,
}

#[derive(Default)]
struct State {
    /// The plays kept, each with its `Play::id` (or one of its own when read back).
    kept: Vec<(u64, MissedPlay)>,
    /// Changed since it was written down.
    dirty: bool,
    last_id: u64,
    on: Option<Play>,
    before: Option<Play>,
}

impl State {
    fn id(&mut self) -> u64 {
        self.last_id += 1;
        self.last_id
    }

    fn settle(&mut self, before: bool) {
        let Some(p) = (if before { &self.before } else { &self.on }) else { return };
        let Some(m) = &p.missed else { return };
        let missed = p.failed && !p.told_end;
        let at = self.kept.iter().position(|(id, _)| *id == p.id);
        match at {
            None if missed => {
                self.kept.push((p.id, m.clone()));
                if self.kept.len() > MOST {
                    self.kept.remove(0);
                }
                self.dirty = true;
            }
            // (it did arrive in the end)
            Some(i) if !missed => {
                self.kept.remove(i);
                self.dirty = true;
            }
            _ => {}
        }
    }
}

pub(crate) struct MissedPlays {
    file: PathBuf,
    state: Mutex<State>,
}

fn place(r: &Report) -> Option<f64> {
    (r.dur_ms > 0).then(|| r.time_ms as f64 / r.dur_ms as f64)
}

impl MissedPlays {
    pub fn open(core: &Core) -> MissedPlays {
        let file = core.data_dir.join(FILE);
        let read: Vec<MissedPlay> = std::fs::read_to_string(&file).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        let mut st = State::default();
        for m in read {
            let id = st.id();
            st.kept.push((id, m));
        }
        MissedPlays { file, state: Mutex::new(st) }
    }

    pub fn any(&self) -> bool {
        !util::lock(&self.state).kept.is_empty()
    }

    /// Follows what's playing. Called about once a second, whether or not the server answers.
    pub fn watch(&self, now: Option<&Report>, server: &str, at: u64) {
        let mut guard = util::lock(&self.state);
        let st = &mut *guard;
        let here = now.and_then(place);
        // (gone back after its end: played once more)
        if st.on.as_ref().is_some_and(|p| now.map_or(true, |n| n.key != p.key) || p.ended && here.is_some_and(|h| h < HALF)) {
            st.before = st.on.take();
        }
        let (Some(now), Some(here)) = (now, here) else { return };
        if st.on.is_none() {
            let id = st.id();
            st.on = Some(Play { id, key: now.key.clone(), ..Default::default() });
        }
        let Some(p) = &mut st.on else { return };
        p.place = here;
        if here > 0.0 && here < HALF {
            p.early = true;
        }
        if here >= END && p.early && !p.ended {
            p.ended = true;
            p.missed = Some(MissedPlay { server: server.into(), key: now.key.clone(), dur_ms: now.dur_ms, at });
        }
        st.settle(false);
    }

    /// `report` was sent to the server, and whether it `arrived`.
    pub fn told(&self, report: &Report, arrived: bool) {
        let Some(at) = place(report) else { return };
        let mut guard = util::lock(&self.state);
        let st = &mut *guard;
        let last = st.before.as_ref().is_some_and(|p| p.key == report.key);
        let on = st.on.as_ref().is_some_and(|p| p.key == report.key && !(at >= END && p.place < END && last));
        if !on && !last {
            return;
        }
        let Some(p) = (if on { &mut st.on } else { &mut st.before }) else { return };
        if !arrived {
            p.failed = true;
        } else if at > 0.0 && at < HALF {
            p.told_early = true;
        } else if at >= END && p.told_early {
            p.told_end = true;
        }
        st.settle(!on);
    }

    /// Has `send` tell `server` of the plays kept for it, oldest first, a few at a time. `now` is
    /// what was last reported: a play whose last report may still be sent waits. Returns whether to
    /// go on straight away: there are more, and the server answers.
    pub fn send(&self, now: Option<&Report>, server: &str, send: impl Fn(&MissedPlay) -> Sent) -> bool {
        let plays: Vec<(u64, MissedPlay)> = {
            let st = util::lock(&self.state);
            let on = st.on.as_ref().map(|p| p.id);
            let before = st.before.as_ref().filter(|p| now.is_some_and(|n| n.key == p.key)).map(|p| p.id);
            st.kept.iter().filter(|(id, m)| m.server == server && Some(*id) != on && Some(*id) != before).cloned().collect()
        };
        let mut well = true;
        for (id, m) in plays.iter().take(AT_ONCE) {
            match send(m) {
                Sent::Unreachable => return false,
                Sent::Refused => well = false,
                Sent::Done => {
                    let mut st = util::lock(&self.state);
                    st.kept.retain(|(k, _)| k != id);
                    st.dirty = true;
                    drop(st);
                    self.save();
                }
            }
        }
        well && plays.len() > AT_ONCE
    }

    /// Writes the list down, when it has changed.
    pub fn save(&self) {
        let mut st = util::lock(&self.state);
        if !st.dirty {
            return;
        }
        let list: Vec<&MissedPlay> = st.kept.iter().map(|(_, m)| m).collect();
        let Ok(text) = serde_json::to_string(&list) else { return };
        match util::write_atomic(&self.file, text.as_bytes()) {
            Ok(()) => st.dirty = false,
            Err(e) => crate::log::add("plex", &format!("Couldn't keep the plays Plex missed: {e}")),
        }
    }
}

impl Core {
    /// Counts a play from when the server couldn't be told, at the time it's told now. (As the usual
    /// client: what plays now has its own. Plex's scrobble wouldn't put it in the history.)
    pub(crate) fn send_missed(&self, m: &MissedPlay) -> Sent {
        for (state, at) in [("playing", m.dur_ms / 4), ("stopped", m.dur_ms)] {
            let q = [
                ("ratingKey", m.key.clone()),
                ("key", format!("/library/metadata/{}", m.key)),
                ("state", state.to_string()),
                ("time", at.to_string()),
                ("duration", m.dur_ms.to_string()),
                ("hasMDE", "1".to_string()),
                ("offline", "1".to_string()),
                ("updated", m.at.to_string()),
            ];
            if let Err(e) = self.plex_get("/:/timeline", &q) {
                if e.to_string().starts_with("Plex returned 404") {
                    return Sent::Done;
                }
                return if crate::plex::unreachable(&e) { Sent::Unreachable } else { Sent::Refused };
            }
        }
        Sent::Done
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::{Cell, RefCell};
    use std::collections::HashSet;

    /// What the server counted, by the rule a real one (1.43) goes by.
    #[derive(Default)]
    struct Server {
        early: HashSet<String>,
        counted: Vec<String>,
    }

    impl Server {
        fn hears(&mut self, key: &str, at: f64) {
            if at > 0.0 && at < 0.5 {
                self.early.insert(key.into());
            }
            if at >= 0.9 && self.early.remove(key) {
                self.counted.push(key.into());
            }
        }
    }

    fn report(key: &str, sec: u64) -> Report {
        Report { key: key.into(), state: "playing", time_ms: sec * 1000, dur_ms: 200_000 }
    }

    /// Plays a song from one second to another, telling the server every five seconds while it can be
    /// reached, and of where it was left.
    fn song(p: &MissedPlays, sv: &mut Server, key: &str, secs: std::ops::Range<u64>, next: Option<&Report>, online: impl Fn(u64) -> bool) {
        let mut tell = |r: &Report, ok: bool| {
            if ok {
                sv.hears(&r.key, r.time_ms as f64 / r.dur_ms as f64);
            }
            p.told(r, ok);
        };
        let last = secs.end - 1;
        for s in secs {
            let r = report(key, s);
            p.watch(Some(&r), "srv", 1000 + s);
            if s % 5 == 0 {
                tell(&r, online(s));
            }
        }
        p.watch(next, "srv", 2000);
        tell(&report(key, last), online(last + 1));
    }

    fn send(p: &MissedPlays, sv: &mut Server) -> bool {
        let sv = RefCell::new(sv);
        p.send(None, "srv", |m| {
            sv.borrow_mut().hears(&m.key, 0.25);
            sv.borrow_mut().hears(&m.key, 1.0);
            Sent::Done
        })
    }

    #[test]
    fn every_play_is_counted_once_wherever_the_connection_breaks() {
        let sb = crate::testkit::Sandbox::new("missed-once");
        for gone in (0..=200).step_by(7) {
            for back in (gone..=210).step_by(7) {
                let p = MissedPlays::open(sb.core());
                let mut sv = Server::default();
                song(&p, &mut sv, "a", 0..200, Some(&report("b", 0)), |s| !(gone..back).contains(&s));
                song(&p, &mut sv, "b", 0..200, None, |_| true);
                send(&p, &mut sv);
                sv.counted.sort();
                assert_eq!(sv.counted, ["a", "b"], "gone {gone} to {back}");
                assert!(!p.any());
            }
        }
    }

    #[test]
    fn offline_plays_are_kept_until_the_server_is_back() {
        let sb = crate::testkit::Sandbox::new("missed-kept");
        let p = MissedPlays::open(sb.core());
        let mut sv = Server::default();
        song(&p, &mut sv, "a", 0..200, Some(&report("a", 0)), |_| false); // twice in a row
        song(&p, &mut sv, "a", 0..200, None, |_| false);
        song(&p, &mut sv, "b", 0..100, None, |_| false); // skipped
        song(&p, &mut sv, "c", 150..200, None, |_| false); // only its end
        song(&p, &mut sv, "d", 0..200, None, |_| false);
        p.save();
        let p = MissedPlays::open(sb.core());
        assert!(!p.send(None, "srv", |_| Sent::Unreachable));
        assert!(!p.send(None, "other", |_| panic!("another server's")));
        send(&p, &mut sv);
        assert_eq!(sv.counted, ["a", "a", "d"]);
        assert!(!MissedPlays::open(sb.core()).any());
    }

    #[test]
    fn many_go_a_few_at_a_time_and_a_refused_one_stays() {
        let sb = crate::testkit::Sandbox::new("missed-many");
        let p = MissedPlays::open(sb.core());
        let mut sv = Server::default();
        for i in 0..30 {
            song(&p, &mut sv, &i.to_string(), 0..200, None, |_| false);
        }
        let asked = Cell::new(0);
        assert!(p.send(None, "srv", |_| { asked.set(asked.get() + 1); Sent::Done }));
        assert_eq!(asked.get(), 20);
        p.send(None, "srv", |m| if m.key == "25" { Sent::Refused } else { Sent::Done });
        assert_eq!(util::lock(&p.state).kept.iter().map(|(_, m)| m.key.clone()).collect::<Vec<_>>(), ["25"]);
    }

    #[test]
    fn the_server_is_told_of_the_start_and_the_end() {
        let (bx, asked) = crate::testkit::plex("missed-sent", |a| (a.get("ratingKey").as_deref() == Some("5")).then(String::new));
        let m = |key: &str| MissedPlay { server: "srv".into(), key: key.into(), dur_ms: 200_000, at: 1_700_000_000 };
        assert!(matches!(bx.core().send_missed(&m("5")), Sent::Done));
        // (gone from the library)
        assert!(matches!(bx.core().send_missed(&m("6")), Sent::Done));
        let asked = asked.lock().unwrap();
        let said: Vec<_> = asked[..2].iter().map(|a| (a.path.as_str(), a.get("state").unwrap(), a.get("time").unwrap(), a.get("offline").unwrap())).collect();
        assert_eq!(said, [("/:/timeline", "playing".into(), "50000".into(), "1".into()), ("/:/timeline", "stopped".into(), "200000".into(), "1".into())]);
    }
}
