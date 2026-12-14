//! The sleep timer: after a while the music fades out and pauses. It runs here rather than in
//! the page, which a phone may keep asleep while its screen is off; the music keeps the phone
//! itself awake, so the timer fires on time.

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime};

/// What the timer does to the music.
pub struct Hooks {
    /// The volume now (0..1), before the fade.
    pub volume: Box<dyn Fn() -> f32 + Send>,
    pub set_volume: Box<dyn Fn(f32) + Send>,
    pub pause: Box<dyn Fn() + Send>,
    /// After the pause, with the timer's number.
    pub done: Box<dyn Fn(u64) + Send>,
}

#[derive(Default)]
pub struct SleepTimer {
    /// The number of the timer running; a new timer, or turning it off, moves it on.
    gen: Arc<AtomicU64>,
}

impl SleepTimer {
    /// Turns off the timer running, if any. Returns the new number (no timer has it).
    pub fn cancel(&self) -> u64 {
        self.gen.fetch_add(1, Ordering::SeqCst) + 1
    }

    /// Pauses the music in `secs` seconds (replacing a timer running), turning it down over the
    /// last `fade` seconds first; the volume goes back up once it's paused. Returns the timer's
    /// number, which `done` is given.
    pub fn start(&self, secs: f64, fade: f64, hooks: Hooks) -> u64 {
        let id = self.cancel();
        let gen = self.gen.clone();
        let secs = if secs.is_finite() { secs.max(0.0) } else { 0.0 };
        let total = Duration::from_secs_f64(secs);
        let fade = Duration::from_secs_f64(if fade.is_finite() { fade.clamp(0.0, secs) } else { 0.0 });
        // Clock time, which (unlike Instant) goes on while the phone sleeps.
        let started = SystemTime::now();
        std::thread::spawn(move || {
            let live = || gen.load(Ordering::SeqCst) == id;
            let left = || total.saturating_sub(started.elapsed().unwrap_or_default());
            loop {
                if !live() {
                    return;
                }
                let l = left();
                if l <= fade {
                    break;
                }
                std::thread::sleep((l - fade).min(Duration::from_secs(1)));
            }
            let vol = (hooks.volume)();
            let mut faded = false;
            let restore = |faded: bool| {
                if faded {
                    (hooks.set_volume)(vol);
                }
            };
            if !fade.is_zero() {
                loop {
                    if !live() {
                        restore(faded);
                        return;
                    }
                    let l = left();
                    if l.is_zero() {
                        break;
                    }
                    (hooks.set_volume)(vol * (l.as_secs_f32() / fade.as_secs_f32()).min(1.0));
                    faded = true;
                    std::thread::sleep(Duration::from_millis(100).min(l));
                }
            }
            if !live() {
                restore(faded);
                return;
            }
            (hooks.pause)();
            if faded {
                // Back up once the pause has reached the speakers.
                std::thread::sleep(Duration::from_millis(400));
                restore(true);
            }
            (hooks.done)(id);
        });
        id
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    fn hooks(log: &Arc<Mutex<Vec<String>>>) -> Hooks {
        let (a, b, c) = (log.clone(), log.clone(), log.clone());
        Hooks {
            volume: Box::new(|| 0.8),
            set_volume: Box::new(move |v| a.lock().unwrap().push(format!("vol {v:.2}"))),
            pause: Box::new(move || b.lock().unwrap().push("pause".into())),
            done: Box::new(move |id| c.lock().unwrap().push(format!("done {id}"))),
        }
    }

    #[test]
    fn fades_out_pauses_and_turns_the_volume_back_up() {
        let t = SleepTimer::default();
        let log = Arc::new(Mutex::new(Vec::new()));
        let id = t.start(0.5, 0.3, hooks(&log));
        std::thread::sleep(Duration::from_millis(1200));
        let log = log.lock().unwrap().clone();
        let p = log.iter().position(|x| x == "pause").expect("paused");
        let fade: Vec<f32> = log[..p].iter().map(|x| x[4..].parse().unwrap()).collect();
        assert!(fade.len() >= 2, "{log:?}");
        assert!(fade.windows(2).all(|w| w[1] <= w[0]) && fade[0] <= 0.8 && *fade.last().unwrap() < 0.4, "{log:?}");
        assert_eq!(log[p + 1..], [format!("vol 0.80"), format!("done {id}")]);
    }

    #[test]
    fn turning_it_off_or_starting_another_stops_it() {
        let t = SleepTimer::default();
        let log = Arc::new(Mutex::new(Vec::new()));
        t.start(0.3, 0.0, hooks(&log));
        t.cancel();
        // Off in the middle of the fade: the volume goes back.
        t.start(0.6, 0.5, hooks(&log));
        std::thread::sleep(Duration::from_millis(300));
        t.cancel();
        std::thread::sleep(Duration::from_millis(600));
        let l = log.lock().unwrap().clone();
        assert!(!l.iter().any(|x| x == "pause" || x.starts_with("done")), "{l:?}");
        assert_eq!(l.last().map(String::as_str), Some("vol 0.80"), "{l:?}");
        // A new one replaces the one running.
        log.lock().unwrap().clear();
        t.start(5.0, 0.0, hooks(&log));
        let id = t.start(0.1, 0.0, hooks(&log));
        std::thread::sleep(Duration::from_millis(500));
        assert_eq!(*log.lock().unwrap(), ["pause".to_string(), format!("done {id}")]);
    }
}
