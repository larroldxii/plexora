//! Plexora's audio engine. Songs stream from Plex and are decoded here (not in the web view), so
//! they can join with no gap, crossfade ("sweet fades" shaped by Plex's loudness analysis), and
//! play in 5.1/7.1 on a surround output.
//!
//! The UI owns the queue: it says which song to play now (`load`) and which comes next
//! (`set_next`). The engine opens the next song ahead of time and moves on to it by itself,
//! reporting the change in its status; the UI then names the one after.
//!
//! One thread (the engine) decodes and mixes into a short queue (about a third of a second) that
//! the sound card's callback plays from. Status goes to the UI as "player" events.

pub mod blend;
pub mod eq;
pub mod fade;
pub mod level;
pub mod output;
pub mod source;
pub mod voice;

use std::collections::VecDeque;
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use realfft::num_complex::Complex;
use realfft::{RealFftPlanner, RealToComplex};
use reqwest::blocking::Client;
use serde::{Deserialize, Serialize};

use blend::Blend;
use fade::{Edges, Mode, Plan};
use level::{Level, LevelMode, Loudness};
use output::{Output, OutputInfo, VIZ_LEN};
use source::{retry_wait, Fail, Feed, HttpSource, Net};
use voice::Voice;

use crate::mix::{self, Facts, Handover};

/// A song to play, as the UI describes it.
#[derive(Deserialize, Serialize, Clone, Debug, Default)]
#[serde(default)]
pub struct TrackReq {
    /// Chosen by the UI; the status names the song playing by it.
    pub id: u64,
    /// The original file (a Plex part URL, or a local path).
    pub url: String,
    /// Plex's conversion to MP3, for files the engine can't decode.
    pub fallback_url: String,
    /// The conversion is wanted, at this many kbps, to use less data (Settings > Playback): it's
    /// played first, and the original only if Plex can't make it. 0: the original first.
    pub kbps: u32,
    /// Plex ratingKey: its loudness analysis shapes sweet fades.
    pub key: String,
    /// Plex album: consecutive songs of one album always play gaplessly.
    pub album_key: String,
    /// Played as part of its album (the songs around it in the queue are from it, and it isn't
    /// shuffled): volume levelling's Auto then uses the album's level.
    pub in_album: bool,
    /// Seconds, from Plex (used when the file doesn't say).
    pub duration: f64,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub art_url: String,
    /// The song before it goes into this one like this: they play from a playlist that's mixed.
    pub mix: Option<mix::Ask>,
}

/// What's playing, for the UI and the system media controls.
#[derive(Serialize, Clone, Debug, Default)]
pub struct Status {
    /// Goes up with every change.
    pub seq: u64,
    /// The song you hear (the UI's id), 0 for none.
    pub id: u64,
    /// "idle", "loading", "playing", "paused", "ended" or "error".
    pub state: String,
    pub pos: f64,
    pub dur: f64,
    pub error: String,
    /// e.g. "FLAC 24/96 5.1"
    pub format: String,
    /// Playing Plex's MP3 conversion rather than the original.
    pub converted: bool,
    /// Why the original wasn't played (when `converted`).
    pub converted_why: String,
    /// The conversion was asked for, at this many kbps (0: not asked for).
    pub kbps: u32,
    /// The song after it is there, ready to follow.
    pub ready: bool,
    /// The music has stopped because the Plex server doesn't answer ("loading": it carries on by
    /// itself once it does; "error": that was given up).
    pub lost: bool,
    /// The song after this one can't be had: the Plex server doesn't answer. It keeps being tried.
    pub next_lost: bool,
    /// Two songs overlap right now.
    pub fading: bool,
    pub output: String,
    pub out_channels: u16,
    pub out_rate: u32,
    pub signal: Signal,
    /// 0..1
    pub volume: f32,
    /// The song's Plex ratingKey (for remote controllers).
    pub key: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub art_url: String,
}

/// What the song heard is, and what the engine does to it on its way out (the UI's signal path).
#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct Signal {
    /// The stream decoded: the file itself, or Plex's conversion. "FLAC", "MP3"…
    pub codec: String,
    pub rate: u32,
    /// 0 when it has none (MP3 and the like).
    pub bits: u32,
    pub channels: u16,
    /// Its file is on this device.
    pub local: bool,
    /// What volume levelling plays it at: 1 for as it is.
    pub level: f32,
    /// The equalizer changes it.
    pub eq: bool,
    /// The output takes this many bits of each sample.
    pub out_bits: u16,
    /// How long the sound takes from here to the speakers, in ms (0 while nothing plays).
    pub delay: u32,
}

/// Plex's loudness analysis for a ratingKey: the ramps that shape sweet fades, and the levels
/// for volume levelling.
pub type RampFetch = Arc<dyn Fn(&str) -> Option<Loudness> + Send + Sync>;
/// What's known of a song for mixing it (see mix.rs). When it's asked to, it listens to a song that
/// isn't known yet, which takes a few seconds.
pub type FactsFetch = Arc<dyn Fn(&TrackReq, bool) -> Option<Facts> + Send + Sync>;
pub type EmitFn = Arc<dyn Fn(&str, serde_json::Value) + Send + Sync>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Slot {
    Cur,
    Next,
}

struct Opened {
    voice: Voice,
    edges: Edges,
    level: Level,
    /// Some(why the original wasn't played) when this is Plex's MP3 conversion.
    converted: Option<String>,
    /// How the song before it goes into this one, which then has been opened where it comes in.
    handover: Option<Handover>,
}

/// Why a song couldn't be opened, in words too.
#[derive(Debug)]
struct Failed {
    why: Fail,
    text: String,
}

enum Msg {
    Load { req: TrackReq, start: f64, play: bool, next: Option<TrackReq> },
    Next(Option<TrackReq>),
    Play,
    Pause,
    Stop,
    Seek(f64),
    Volume(f32),
    Duck(bool),
    Output(Option<String>),
    Options { mode: Mode, secs: f64 },
    Level(LevelMode),
    Eq(eq::EqSettings),
    Loaded { gen: u64, slot: Slot, req: TrackReq, res: Result<Opened, Failed> },
}

/// What's known about a song for the status line (kept with the marks, since the song itself
/// may be done decoding while it's still being heard).
#[derive(Clone, Debug)]
struct Info {
    req: TrackReq,
    format: String,
    converted: Option<String>,
    len_secs: f64,
    level: Level,
    signal: Signal,
}

impl Info {
    fn new(req: &TrackReq, voice: &Voice, level: Level, converted: Option<String>, len_secs: f64) -> Info {
        let signal = Signal {
            codec: voice.codec.clone(),
            rate: voice.in_rate,
            bits: voice.bits,
            channels: voice.channels as u16,
            local: converted.is_none() && !req.url.starts_with("http://") && !req.url.starts_with("https://"),
            level: 1.0,
            ..Default::default()
        };
        Info { req: req.clone(), format: voice.desc.clone(), converted, len_secs, level, signal }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum MarkKind {
    /// From here on the listener hears this song.
    Song,
    /// Nothing more after this point.
    End,
}

/// A point in the output stream where what you hear changes.
#[derive(Clone, Debug)]
struct Mark {
    at: u64,
    kind: MarkKind,
    /// Frames into the song at `at`.
    pos: u64,
    info: Option<Arc<Info>>,
}

struct Track {
    req: TrackReq,
    voice: Voice,
    edges: Edges,
    level: Level,
    /// The level it's playing at right now (NaN until its first samples), which glides to a new
    /// one when the setting changes.
    gain_now: f32,
    info: Arc<Info>,
    /// How the song before goes into this one.
    handover: Option<Handover>,
}

impl Track {
    fn new(req: TrackReq, voice: Voice, edges: Edges, level: Level, info: Arc<Info>) -> Track {
        Track { req, voice, edges, level, gain_now: f32::NAN, info, handover: None }
    }

    /// Applies its volume level to samples just read from it.
    fn apply_level(&mut self, mode: LevelMode, buf: &mut [f32], ch: usize) {
        let target = self.level.factor(mode, self.req.in_album);
        level::apply(buf, ch, &mut self.gain_now, target);
    }

    /// Nothing done to it can take it past full scale.
    fn untouched(&self) -> bool {
        self.voice.untouched() && self.gain_now <= 1.0
    }
}

struct Fade {
    plan: Plan,
    done: u64,
    /// The songs are mixed, rather than faded as planned.
    blend: Option<Box<Blend>>,
}

/// Plays the current song and hands over to the next: gaplessly, or overlapping per the plan.
struct Mixer {
    rate: u32,
    ch: usize,
    mode: Mode,
    max_secs: f64,
    /// Volume levelling (see level.rs).
    level_mode: LevelMode,
    cur: Option<Track>,
    next: Option<Track>,
    /// The next song is on its way (so the end of this one waits for it rather than stopping).
    next_pending: bool,
    fade: Option<Fade>,
    /// The current song's position (frames) at which the planned overlap starts.
    fade_start: Option<u64>,
    plan: Plan,
    marks: VecDeque<Mark>,
    /// The song stands still until more of it arrives.
    waiting: bool,
    tmp_a: Vec<f32>,
    tmp_b: Vec<f32>,
}

/// Gentle limiting above about -0.4 dBFS: overlapping songs, or surround folded into stereo,
/// can add up past full scale.
fn soft_clip(x: f32) -> f32 {
    const K: f32 = 0.95;
    let a = x.abs();
    if a <= K {
        x
    } else {
        x.signum() * (K + (1.0 - K) * ((a - K) / (1.0 - K)).tanh())
    }
}

impl Mixer {
    fn new(rate: u32, ch: usize) -> Mixer {
        Mixer {
            rate,
            ch,
            mode: Mode::Sweet,
            max_secs: 8.0,
            level_mode: LevelMode::Auto,
            cur: None,
            next: None,
            next_pending: false,
            fade: None,
            fade_start: None,
            plan: Plan::GAPLESS,
            marks: VecDeque::new(),
            waiting: false,
            tmp_a: Vec::new(),
            tmp_b: Vec::new(),
        }
    }

    fn clear(&mut self) {
        self.cur = None;
        self.next = None;
        self.next_pending = false;
        self.fade = None;
        self.fade_start = None;
        self.plan = Plan::GAPLESS;
        self.marks.clear();
        self.waiting = false;
    }

    /// Whether what's playing would have to wait for the server.
    fn starved(&self) -> bool {
        let short = |t: &Option<Track>| t.as_ref().is_some_and(|t| !t.voice.ready());
        short(&self.cur) || self.fade.is_some() && short(&self.next)
    }

    /// The song playing broke off because the server went away.
    fn cut(&self) -> bool {
        self.fade.is_none() && self.cur.as_ref().is_some_and(|c| c.voice.cut())
    }

    /// The streams of what's playing.
    fn feeds(&self) -> impl Iterator<Item = &Feed> {
        let next = self.next.as_ref().filter(|_| self.fade.is_some());
        self.cur.iter().chain(next).filter_map(|t| t.voice.feed.as_ref())
    }

    fn mark_song(&mut self, at: u64, t: &Track) {
        self.marks.push_back(Mark { at, kind: MarkKind::Song, pos: t.voice.pos, info: Some(t.info.clone()) });
    }

    /// Works out the handover from the current song to the next.
    fn replan(&mut self) {
        if self.fade.is_some() {
            return;
        }
        self.fade_start = None;
        self.plan = Plan::GAPLESS;
        // A gapless join at the same sample rate runs through one rate converter (see Voice).
        let chain = match (&self.cur, &self.next) {
            (Some(c), Some(n)) => c.voice.can_chain_into(&n.voice),
            _ => false,
        };
        if let Some(c) = self.cur.as_mut() {
            c.voice.hold_tail = chain;
        }
        let (Some(cur), Some(next)) = (&self.cur, &self.next) else { return };
        // Without the exact length there's no knowing when to start: join them at the end.
        let Some(len) = cur.voice.len else { return };
        let r = self.rate as f64;
        let same_album = !cur.req.album_key.is_empty() && cur.req.album_key == next.req.album_key;
        let next_len = next.voice.len.map_or(next.req.duration, |l| l as f64 / r);
        if let Some(h) = next.handover {
            let start = (h.out_at * r) as u64;
            if cur.voice.pos < start && start < len {
                self.fade_start = Some(start);
                if let Some(c) = self.cur.as_mut() {
                    c.voice.hold_tail = false;
                }
            }
            return;
        }
        // To be mixed, but nothing is known of the songs (yet): one fades into the other.
        let (mode, same_album) = match next.req.mix {
            Some(m) if m.style == mix::Style::Off => (Mode::Gapless, same_album),
            Some(_) => (Mode::Crossfade, false),
            None => (self.mode, same_album),
        };
        let p = fade::plan(mode, self.max_secs, &cur.edges, &next.edges, same_album, len as f64 / r, next_len);
        if p.overlap <= 0.0 {
            return;
        }
        let start = len.saturating_sub((p.overlap * r) as u64);
        if cur.voice.pos >= start {
            return;
        }
        self.plan = p;
        self.fade_start = Some(start);
        if let Some(c) = self.cur.as_mut() {
            c.voice.hold_tail = false;
        }
    }

    /// Plays up to `n` frames of a mix into `out`, and says how many. The last of them hands over
    /// to the next song.
    fn blend(&mut self, n: usize, out: &mut [f32]) -> usize {
        let (ch, lm) = (self.ch, self.level_mode);
        let (Some(cur), Some(next), Some(b)) = (self.cur.as_mut(), self.next.as_mut(), self.fade.as_mut().and_then(|f| f.blend.as_mut())) else {
            self.fade = None;
            return 0;
        };
        let k = n.min((b.len - b.done) as usize);
        self.tmp_a.resize(self.tmp_a.len().max(CHUNK * ch), 0.0);
        while b.short_of(k) {
            let got = cur.voice.read(&mut self.tmp_a[..CHUNK * ch]);
            cur.apply_level(lm, &mut self.tmp_a[..got * ch], ch);
            b.feed(&self.tmp_a[..got * ch]);
            if got < CHUNK {
                b.end();
            }
        }
        let out = &mut out[..k * ch];
        out.fill(0.0);
        // (a song shorter than the mix has silence after it)
        let got = next.voice.read(out);
        next.apply_level(lm, &mut out[..got * ch], ch);
        b.run(out);
        if b.over() {
            self.fade = None;
            self.cur = self.next.take();
            self.fade_start = None;
            self.plan = Plan::GAPLESS;
        }
        k
    }

    /// Mixes up to `n` frames into `out`; `pushed` is where they'll sit in the output stream.
    /// Returns the frames written (fewer at the end, or while waiting for the next song).
    fn produce(&mut self, n: usize, pushed: u64, out: &mut Vec<f32>) -> usize {
        let ch = self.ch;
        out.clear();
        out.resize(n * ch, 0.0);
        let mut filled = 0usize;
        // Whether it may go past full scale. A song played as it is isn't limited: its own loudest
        // samples are to come out as they are in the file.
        let mut hot = false;
        self.waiting = false;
        while filled < n {
            if self.cur.is_none() {
                break;
            }
            if self.starved() {
                self.waiting = true;
                break;
            }
            if self.fade.as_ref().is_some_and(|f| f.blend.is_some()) {
                hot = true;
                filled += self.blend(n - filled, &mut out[filled * ch..]);
                continue;
            }
            if self.fade.is_some() {
                hot = true;
                let k = n - filled;
                if self.tmp_a.len() < k * ch {
                    self.tmp_a.resize(k * ch, 0.0);
                    self.tmp_b.resize(k * ch, 0.0);
                }
                let lm = self.level_mode;
                let cur = self.cur.as_mut().expect("current song");
                let a = cur.voice.read(&mut self.tmp_a[..k * ch]);
                cur.apply_level(lm, &mut self.tmp_a[..a * ch], ch);
                let cur_done = a < k || cur.voice.done();
                let b = match self.next.as_mut() {
                    Some(nx) => {
                        let b = nx.voice.read(&mut self.tmp_b[..k * ch]);
                        nx.apply_level(lm, &mut self.tmp_b[..b * ch], ch);
                        b
                    }
                    None => 0,
                };
                let m = a.max(b);
                let fade = self.fade.as_mut().expect("fade");
                let r = self.rate as f64;
                for fr in 0..m {
                    let (ga, gb) = fade.plan.gains((fade.done + fr as u64) as f64 / r);
                    let o = (filled + fr) * ch;
                    for c in 0..ch {
                        let x = if fr < a { self.tmp_a[fr * ch + c] * ga } else { 0.0 };
                        let y = if fr < b { self.tmp_b[fr * ch + c] * gb } else { 0.0 };
                        out[o + c] = x + y;
                    }
                }
                fade.done += m as u64;
                filled += m;
                if cur_done {
                    // The outgoing song has finished: the incoming one carries on alone.
                    self.fade = None;
                    self.cur = self.next.take();
                    self.fade_start = None;
                    self.plan = Plan::GAPLESS;
                }
                if m == 0 && !cur_done {
                    break;
                }
                continue;
            }
            let cur_pos = self.cur.as_ref().map_or(0, |c| c.voice.pos);
            let limit = match self.fade_start {
                Some(fs) if self.next.is_some() => fs.saturating_sub(cur_pos),
                _ => u64::MAX,
            };
            if limit == 0 && self.next.as_ref().is_some_and(|nx| !nx.voice.ready()) {
                // Nothing of the next song is here yet: this one plays to its end instead.
                self.fade_start = None;
                self.plan = Plan::GAPLESS;
                continue;
            }
            if limit == 0 {
                // The overlap begins: from here the next song is the one "playing".
                let at = pushed + filled as u64;
                let nx = self.next.take().expect("next song");
                self.mark_song(at, &nx);
                let blend = nx.handover.map(|h| Box::new(Blend::new(&h, self.rate, ch)));
                self.next = Some(nx);
                self.fade = Some(Fade { plan: self.plan, done: 0, blend });
                self.fade_start = None;
                continue;
            }
            let k = ((n - filled) as u64).min(limit) as usize;
            let lm = self.level_mode;
            let cur = self.cur.as_mut().expect("current song");
            let got = cur.voice.read(&mut out[filled * ch..(filled + k) * ch]);
            cur.apply_level(lm, &mut out[filled * ch..(filled + got) * ch], ch);
            hot |= !cur.untouched();
            filled += got;
            if got < k && self.cut() {
                break; // the engine opens it again from here
            }
            if got < k {
                // This song has ended. Straight on to the next one if it's ready (gapless).
                if let Some(mut nx) = self.next.take() {
                    let cur = self.cur.as_mut().expect("current song");
                    if !cur.voice.hand_over_to(&mut nx.voice) && cur.voice.release_tail() {
                        // Its last moments are still to play.
                        self.next = Some(nx);
                        continue;
                    }
                    let at = pushed + filled as u64;
                    self.mark_song(at, &nx);
                    self.cur = Some(nx);
                    self.fade_start = None;
                    self.plan = Plan::GAPLESS;
                    self.replan();
                    continue;
                }
                if self.cur.as_mut().is_some_and(|c| c.voice.release_tail()) {
                    continue;
                }
                if self.next_pending {
                    break; // it's still loading: carry on when it arrives
                }
                self.marks.push_back(Mark { at: pushed + filled as u64, kind: MarkKind::End, pos: 0, info: None });
                self.cur = None;
                break;
            }
        }
        if hot {
            for x in &mut out[..filled * ch] {
                *x = soft_clip(*x);
            }
        }
        filled
    }
}

/// The visualizers' view of the sound: the same numbers a Web Audio analyser gives (4096-sample
/// window, Blackman window, smoothing 0.7, -100..-30 dB), so the existing drawings work unchanged.
struct Viz {
    fft: Arc<dyn RealToComplex<f32>>,
    window: Vec<f32>,
    input: Vec<f32>,
    spectrum: Vec<Complex<f32>>,
    scratch: Vec<Complex<f32>>,
    smooth: Vec<f32>,
}

impl Viz {
    fn new() -> Viz {
        let fft = RealFftPlanner::<f32>::new().plan_fft_forward(VIZ_LEN);
        let n = VIZ_LEN as f32;
        let window = (0..VIZ_LEN)
            .map(|i| {
                let x = i as f32 / n;
                0.42 - 0.5 * (2.0 * std::f32::consts::PI * x).cos() + 0.08 * (4.0 * std::f32::consts::PI * x).cos()
            })
            .collect();
        Viz {
            input: fft.make_input_vec(),
            spectrum: fft.make_output_vec(),
            scratch: fft.make_scratch_vec(),
            smooth: vec![0.0; VIZ_LEN / 2],
            fft,
            window,
        }
    }

    /// `samples`: the last VIZ_LEN samples, oldest first. Returns 2048 frequency bytes, then
    /// 4096 waveform bytes.
    fn frame(&mut self, samples: &[f32]) -> Vec<u8> {
        let mut out = Vec::with_capacity(VIZ_LEN / 2 + VIZ_LEN);
        for (i, x) in self.input.iter_mut().enumerate() {
            *x = samples[i] * self.window[i];
        }
        if self.fft.process_with_scratch(&mut self.input, &mut self.spectrum, &mut self.scratch).is_err() {
            out.resize(VIZ_LEN / 2, 0);
        } else {
            let scale = 1.0 / VIZ_LEN as f32;
            for k in 0..VIZ_LEN / 2 {
                let mag = self.spectrum[k].norm() * scale;
                self.smooth[k] = 0.7 * self.smooth[k] + 0.3 * mag;
                let db = 20.0 * self.smooth[k].max(1e-12).log10();
                out.push((255.0 * (db + 100.0) / 70.0).clamp(0.0, 255.0) as u8);
            }
        }
        out.extend(samples.iter().map(|s| (128.0 + s * 128.0).clamp(0.0, 255.0) as u8));
        out
    }
}

/// How much audio is kept queued ahead of the sound card.
const AHEAD_SECS: f64 = 0.35;
const CHUNK: usize = 2048;
/// An idle output is released after this long (so Windows can sleep).
const IDLE_RELEASE: Duration = Duration::from_secs(30);
/// The volume while ducked under another app's short sound (about -14 dB, as Android ducks).
const DUCK_GAIN: f32 = 0.2;

/// How long the music waits for a server that can't be reached before it stops for good, and for
/// one that answers but isn't ready.
const LOST_LIMIT: Duration = Duration::from_secs(3600);
const BUSY_LIMIT: Duration = Duration::from_secs(120);
/// A conversion that has sent nothing for this long is asked for again.
const STALL_LIMIT: Duration = Duration::from_secs(20);

/// A song that couldn't be played.
struct Broken {
    id: u64,
    text: String,
    /// It's the server that couldn't be reached.
    lost: bool,
    /// How far into the song it was.
    pos: f64,
}

struct Engine {
    rx: Receiver<Msg>,
    tx: Sender<Msg>,
    net: Net,
    ramps: RampFetch,
    facts: FactsFetch,
    emit: EmitFn,
    status: Arc<Mutex<Status>>,
    out_slot: Arc<Mutex<Option<Arc<Mutex<output::Shared>>>>>,
    out: Option<Output>,
    want_output: Option<String>,
    volume: f32,
    /// Turned down for a moment under another app's sound (a notification on Android). Kept
    /// apart from `volume`, which is the user's and what the UI shows.
    ducked: bool,
    /// The equalizer's settings (applied to each output as it opens).
    eq: eq::EqSettings,
    mode: Mode,
    max_secs: f64,
    mix: Mixer,
    playing: bool,
    cur_gen: u64,
    next_gen: u64,
    /// The song being opened to play now: (request, start).
    loading: Option<(TrackReq, f64)>,
    /// The song the UI wants next (kept to reopen it after an output change).
    next_req: Option<TrackReq>,
    /// A next song asked for during an overlap, applied once it's over.
    next_after_fade: Option<Option<TrackReq>>,
    error: Option<Broken>,
    /// Since when the music has been waiting for a server that doesn't answer.
    lost_since: Option<Instant>,
    /// Since when it's been answering that it isn't ready.
    busy_since: Option<Instant>,
    /// Since when it's been waiting for more of the song, for whatever reason.
    stalled_since: Option<Instant>,
    /// How often the song to play now couldn't be opened for want of the server, and when to try again.
    tries: u32,
    retry_at: Option<Instant>,
    /// The same for the next song.
    next_tries: u32,
    next_retry_at: Option<Instant>,
    /// The server couldn't be reached for the next song when it was last tried.
    next_lost: bool,
    /// Where a song last broke off (its id, seconds), and how often in a row there.
    broke: (u64, f64, u32),
    idle_since: Option<Instant>,
    last_check: Instant,
    /// The output's delay in seconds, evened out: it goes up and down with each chunk.
    delay: f64,
    last_emit: Instant,
    last_sig: String,
    seq: u64,
    chunk: Vec<f32>,
}

fn url_ext(url: &str) -> String {
    let path = url.split(['?', '#']).next().unwrap_or("");
    let file = path.rsplit(['/', '\\']).next().unwrap_or("");
    match file.rsplit_once('.') {
        Some((_, e)) if e.len() <= 5 => e.to_ascii_lowercase(),
        _ => String::new(),
    }
}

/// Opens a song: the original file, or Plex's MP3 conversion if that fails (or can't be decoded),
/// with why the original wasn't played. The other way round when the conversion is what's wanted.
fn open_track(net: &Net, req: &TrackReq, start: f64, rate: u32, ch: usize) -> Result<(Voice, Option<String>), Failed> {
    let open = |url: &str, live: bool, seek: f64, starts_at: f64| -> Result<Voice, Failed> {
        let fail = |why: Fail, e: anyhow::Error| Failed { why, text: format!("{e:#}") };
        let ext = url_ext(url);
        if url.starts_with("http://") || url.starts_with("https://") {
            let src = HttpSource::open(net, url, live).map_err(|(why, e)| fail(why, e))?.0;
            let feed = src.feed();
            let mut v = Voice::open(Box::new(src), &ext, seek, starts_at, rate, ch).map_err(|e| fail(if feed.lost() { Fail::Away } else if feed.cut() { Fail::Slow } else { Fail::Song }, e))?;
            v.feed = Some(feed);
            Ok(v)
        } else {
            let src = std::fs::File::open(url).map_err(|e| fail(Fail::Song, anyhow::anyhow!("Can't open {url}: {e}")))?;
            Voice::open(Box::new(src), &ext, seek, starts_at, rate, ch).map_err(|e| fail(Fail::Song, e))
        }
    };
    if req.kbps > 0 && !req.fallback_url.is_empty() {
        // (a song Plexora can't play itself has nothing after this: its own error is the one to show)
        let small = TrackReq { url: String::new(), kbps: 0, ..req.clone() };
        match open_track(net, &small, start, rate, ch) {
            Ok((mut v, _)) => {
                v.desc = format!("MP3 {}", req.kbps);
                return Ok((v, Some(String::new())));
            }
            Err(e) if req.url.is_empty() || e.why == Fail::Away => return Err(e),
            Err(_) => return open_track(net, &TrackReq { fallback_url: String::new(), kbps: 0, ..req.clone() }, start, rate, ch),
        }
    }
    let mut err = String::new();
    let mut because = Fail::Song;
    if !req.url.is_empty() {
        match open(&req.url, false, start, 0.0) {
            Ok(v) => return Ok((v, None)),
            // (the conversion would come from the same place)
            Err(e) if e.why == Fail::Away => return Err(e),
            Err(e) => (err, because) = (e.text, e.why),
        }
    }
    let why = if req.url.is_empty() { "Plexora doesn't play this format itself".to_string() } else { err.clone() };
    if !req.fallback_url.is_empty() {
        // Plex's converter starts part-way through when asked, so no seeking is needed.
        let url = if start > 0.5 {
            let sep = if req.fallback_url.contains('?') { '&' } else { '?' };
            format!("{}{sep}offset={}", req.fallback_url, start.floor())
        } else {
            req.fallback_url.clone()
        };
        let at = if start > 0.5 { start.floor() } else { 0.0 };
        match open(&url, true, 0.0, at) {
            Ok(mut v) => {
                v.desc = "MP3 320 (converted by Plex)".into();
                return Ok((v, Some(why)));
            }
            Err(e) => {
                if err.is_empty() {
                    err = e.text;
                }
                because = match (because, e.why) {
                    (Fail::Song, b) => b,
                    (a, Fail::Song) => a,
                    (_, b) => b,
                };
            }
        }
    }
    Err(Failed { why: because, text: if err.is_empty() { "Nothing to play".into() } else { err } })
}

/// Hears the start and the end of a song, for mixing it (see mix.rs).
pub fn listen(client: &Client, req: &TrackReq) -> anyhow::Result<mix::Heard> {
    let (mut v, _) = open_track(&Net::plain(client), req, 0.0, mix::RATE, 1).map_err(|e| anyhow::anyhow!(e.text))?;
    let edge = (mix::EDGE * mix::RATE as f64) as usize;
    let mut head = vec![0.0f32; edge];
    let n = v.read(&mut head);
    head.truncate(n);
    let mut tail = VecDeque::from(head.clone());
    if n == edge {
        // The rest can be skipped where jumping is exact: not in MP3s and the like.
        if let Some(len) = v.len.filter(|&l| v.bits > 0 && l > 3 * edge as u64) {
            if v.seek((len - edge as u64) as f64 / mix::RATE as f64).is_ok() {
                tail.clear();
            }
        }
        let mut buf = vec![0.0f32; 8192];
        loop {
            let got = v.read(&mut buf);
            tail.extend(&buf[..got]);
            tail.drain(..tail.len().saturating_sub(edge));
            if got < buf.len() {
                break;
            }
        }
    }
    if let Some(e) = v.failed.take() {
        anyhow::bail!(e);
    }
    let r = mix::RATE as f64;
    let len = v.pos as f64 / r;
    Ok(mix::Heard { len, tail_at: len - tail.len() as f64 / r, head, tail: tail.into() })
}

impl Engine {
    /// `tries`: how often the server hasn't answered for it already.
    fn spawn_open(&self, slot: Slot, gen: u64, mut req: TrackReq, start: f64, tries: u32) {
        let (Some(out), tx, net, ramps, facts) = (self.out.as_ref(), self.tx.clone(), self.net.clone(), self.ramps.clone(), self.facts.clone()) else {
            return;
        };
        let (rate, ch) = (out.rate, out.channels);
        // The song it's mixed with, when it's to be.
        let before = req.mix.filter(|m| slot == Slot::Next && m.style != mix::Style::Off).and_then(|m| Some((self.before_next()?, m)));
        let _ = std::thread::Builder::new().name("player-open".into()).spawn(move || {
            if tries > 1 {
                // It may have moved to another address.
                for url in [&mut req.url, &mut req.fallback_url] {
                    if url.starts_with("http") {
                        *url = (net.relink)(url);
                    }
                }
            }
            let handover = |listen: bool| {
                let (a, m) = before.as_ref()?;
                mix::handover(&facts(a, listen)?, &facts(&req, listen)?, *m)
            };
            let open = |h: Option<Handover>| {
                let res = open_track(&net, &req, h.map_or(start, |h| h.in_at), rate, ch).map(|(voice, converted)| {
                    let a = if req.key.is_empty() { None } else { ramps(&req.key) };
                    let edges = a.as_ref().map(|a| Edges::from_plex(&a.start_ramp, &a.end_ramp)).unwrap_or_default();
                    let level = a.as_ref().map(Level::from).unwrap_or_default();
                    Opened { voice, edges, level, converted, handover: h }
                });
                let _ = tx.send(Msg::Loaded { gen, slot, req: req.clone(), res });
            };
            let known = handover(false);
            open(known);
            // The songs still have to be listened to: it's opened again once they can be mixed.
            if before.is_some() && known.is_none() {
                if let Some(h) = handover(true) {
                    open(Some(h));
                }
            }
        });
    }

    /// The song that the next one will follow.
    fn before_next(&self) -> Option<TrackReq> {
        self.loading.as_ref().map(|l| l.0.clone()).or_else(|| self.mix.cur.as_ref().map(|c| c.req.clone()))
    }

    /// What the output plays at: the user's volume, lower while ducked.
    fn out_volume(&self) -> f32 {
        if self.ducked { self.volume * DUCK_GAIN } else { self.volume }
    }

    fn apply_volume(&self) {
        if let Some(o) = &self.out {
            o.lock().volume = self.out_volume();
        }
    }

    fn apply_eq(&self) {
        if let Some(o) = &self.out {
            let (rate, ch) = (o.rate, o.channels);
            let mut sh = o.lock();
            let old = sh.eq.take();
            sh.eq = eq::Dsp::retune(old, &self.eq, rate, ch);
        }
    }

    fn ensure_output(&mut self) -> bool {
        if self.out.is_some() {
            return true;
        }
        match Output::open(self.want_output.as_deref(), self.out_volume()) {
            Ok(o) => {
                {
                    let (rate, ch) = (o.rate, o.channels);
                    o.lock().eq = eq::Dsp::new(&self.eq, rate, ch);
                }
                if o.rate != self.mix.rate || o.channels != self.mix.ch {
                    let (mode, secs, level_mode) = (self.mix.mode, self.mix.max_secs, self.mix.level_mode);
                    self.mix = Mixer::new(o.rate, o.channels);
                    self.mix.mode = mode;
                    self.mix.max_secs = secs;
                    self.mix.level_mode = level_mode;
                }
                *self.out_slot.lock().unwrap_or_else(|e| e.into_inner()) = Some(o.shared.clone());
                self.out = Some(o);
                true
            }
            Err(e) => {
                let id = self.loading.as_ref().map_or(0, |l| l.0.id);
                self.error = Some(Broken { id, text: format!("{e:#}"), lost: false, pos: 0.0 });
                false
            }
        }
    }

    fn flush(&mut self) {
        if let Some(o) = &self.out {
            o.lock().flush();
        }
        self.mix.marks.clear();
    }

    fn pushed(&self) -> u64 {
        self.out.as_ref().map_or(0, |o| o.lock().pushed)
    }

    fn set_playing(&mut self, on: bool) {
        self.playing = on;
        if let Some(o) = self.out.as_mut() {
            o.lock().playing = on;
            if on {
                o.set_running(true);
            }
        }
    }

    fn request_next(&mut self, req: Option<TrackReq>) {
        self.next_gen += 1;
        self.next_req = req.clone();
        self.mix.next = None;
        self.mix.next_pending = false;
        self.next_tries = 0;
        self.next_retry_at = None;
        self.next_lost = false;
        if let Some(r) = req {
            if self.out.is_some() {
                self.mix.next_pending = true;
                self.spawn_open(Slot::Next, self.next_gen, r, 0.0, 0);
            }
        }
        self.mix.replan();
    }

    /// The song being heard and how far into it, from the marks.
    fn heard(&mut self) -> (Option<Mark>, u64) {
        let played = self.out.as_ref().map_or(0, |o| o.lock().played);
        while self.mix.marks.len() > 1 && self.mix.marks[1].at <= played {
            self.mix.marks.pop_front();
        }
        let m = self.mix.marks.front().filter(|m| m.at <= played).cloned();
        (m, played)
    }

    fn handle(&mut self, msg: Msg) {
        match msg {
            Msg::Load { req, start, play, next } => {
                self.error = None;
                self.cur_gen += 1;
                self.next_gen += 1;
                self.next_req = None;
                self.next_after_fade = None;
                self.next_retry_at = None;
                self.next_lost = false;
                self.settle();
                self.flush();
                self.mix.clear();
                self.loading = Some((req.clone(), start));
                self.playing = play;
                if !self.ensure_output() {
                    self.loading = None;
                    return;
                }
                self.set_playing(play);
                self.spawn_open(Slot::Cur, self.cur_gen, req, start, 0);
                if next.is_some() {
                    self.request_next(next);
                }
            }
            Msg::Loaded { gen, slot: Slot::Cur, req, res } => {
                if gen != self.cur_gen {
                    return;
                }
                let start = self.loading.take().map_or(0.0, |l| l.1);
                match res {
                    Ok(o) => {
                        self.settle();
                        let len_secs = o.voice.len.map_or(req.duration, |l| l as f64 / o.voice.rate() as f64);
                        let info = Arc::new(Info::new(&req, &o.voice, o.level, o.converted, len_secs));
                        let t = Track::new(req, o.voice, o.edges, o.level, info);
                        self.flush();
                        let at = self.pushed();
                        self.mix.mark_song(at, &t);
                        self.mix.cur = Some(t);
                        self.mix.replan();
                        let playing = self.playing;
                        self.set_playing(playing);
                    }
                    Err(e) => {
                        let now = Instant::now();
                        let away = now - *self.lost_since.get_or_insert(now);
                        self.busy_since = self.busy_since.filter(|_| e.why == Fail::Busy).or((e.why == Fail::Busy).then_some(now));
                        let (wait, lost) = match e.why {
                            Fail::Song => (false, false),
                            Fail::Busy => (self.busy_since.is_some_and(|t| now - t < BUSY_LIMIT), false),
                            Fail::Slow | Fail::Away => (away < LOST_LIMIT, true),
                        };
                        if wait {
                            // The server's away: keep trying, and carry on from there once it's back.
                            self.tries += 1;
                            self.retry_at = Some(now + retry_wait(self.tries));
                            self.loading = Some((req, start));
                        } else {
                            self.settle();
                            self.error = Some(Broken { id: req.id, text: e.text, lost, pos: start });
                        }
                    }
                }
            }
            Msg::Loaded { gen, slot: Slot::Next, req, res } => {
                if gen != self.next_gen {
                    return;
                }
                // (opened again to be mixed, but it plays already)
                let late = self.mix.fade.is_some() || !self.next_req.as_ref().is_some_and(|n| n.id == req.id);
                if late && !self.mix.next_pending {
                    return;
                }
                self.mix.next_pending = false;
                self.next_lost = res.as_ref().is_err_and(|e| matches!(e.why, Fail::Away | Fail::Slow));
                if let Err(e) = &res {
                    if e.why != Fail::Song && self.next_tries < 240 {
                        self.next_tries += 1;
                        self.next_retry_at = Some(Instant::now() + retry_wait(self.next_tries));
                    }
                }
                if let Ok(o) = res {
                    let len_secs = o.voice.len.map_or(req.duration, |l| l as f64 / o.voice.rate() as f64);
                    let info = Arc::new(Info::new(&req, &o.voice, o.level, o.converted, len_secs));
                    let mut t = Track::new(req, o.voice, o.edges, o.level, info);
                    t.handover = o.handover;
                    self.mix.next = Some(t);
                    self.mix.replan();
                }
                // A next song that won't open: this one just ends, and the UI moves on (and
                // reports the problem) as it would for any song.
            }
            Msg::Next(req) => {
                let same = |a: &Option<TrackReq>, b: &Option<TrackReq>| a.as_ref().map(|r| r.id) == b.as_ref().map(|r| r.id);
                if self.mix.fade.is_some() {
                    self.next_after_fade = Some(req);
                    return;
                }
                if same(&self.next_req, &req) && (self.mix.next.is_some() || self.mix.next_pending || req.is_none()) {
                    return;
                }
                self.request_next(req);
            }
            Msg::Play => {
                if self.mix.cur.is_some() || self.loading.is_some() {
                    self.set_playing(true);
                }
            }
            Msg::Pause => self.set_playing(false),
            Msg::Stop => {
                self.cur_gen += 1;
                self.next_gen += 1;
                self.loading = None;
                self.next_req = None;
                self.next_retry_at = None;
                self.next_lost = false;
                self.error = None;
                self.settle();
                self.flush();
                self.mix.clear();
                self.set_playing(false);
            }
            Msg::Seek(t) => self.seek(t),
            Msg::Volume(v) => {
                self.volume = v.clamp(0.0, 1.0);
                self.apply_volume();
            }
            Msg::Duck(on) => {
                self.ducked = on;
                self.apply_volume();
            }
            Msg::Eq(set) => {
                self.eq = set;
                self.apply_eq();
            }
            Msg::Output(name) => {
                if self.want_output != name {
                    self.want_output = name;
                    self.reopen_output();
                }
            }
            Msg::Options { mode, secs } => {
                self.mode = mode;
                self.max_secs = secs;
                self.mix.mode = mode;
                self.mix.max_secs = secs;
                self.mix.replan();
            }
            // Songs already playing glide to their new level (see level::apply).
            Msg::Level(mode) => self.mix.level_mode = mode,
        }
    }

    /// Not waiting for the server (any more).
    fn settle(&mut self) {
        self.lost_since = None;
        self.busy_since = None;
        self.stalled_since = None;
        self.tries = 0;
        self.retry_at = None;
    }

    /// Everything that's here of the song has been heard, and there's more to come.
    fn stalled(&self) -> bool {
        self.mix.waiting && self.out.as_ref().is_some_and(|o| o.lock().queued() == 0)
    }

    /// Follows how the music waits for the server, and tries again when it's time to.
    fn mind_server(&mut self) {
        let now = Instant::now();
        if self.retry_at.is_some_and(|t| now >= t) {
            self.retry_at = None;
            if let Some((req, start)) = self.loading.clone() {
                self.spawn_open(Slot::Cur, self.cur_gen, req, start, self.tries);
            }
        }
        if self.next_retry_at.is_some_and(|t| now >= t) {
            self.next_retry_at = None;
            if let (Some(req), None, None) = (self.next_req.clone(), &self.mix.next, &self.mix.fade) {
                self.spawn_open(Slot::Next, self.next_gen, req, 0.0, self.next_tries);
            }
        }
        if self.loading.is_some() || !self.playing {
            return;
        }
        if !self.stalled() {
            self.stalled_since = None;
            self.lost_since = None;
            if self.mix.cut() && self.out.as_ref().is_some_and(|o| o.lock().queued() == 0) {
                self.open_again();
            }
            return;
        }
        let since = *self.stalled_since.get_or_insert(now);
        if self.mix.feeds().any(Feed::lost) {
            if now - *self.lost_since.get_or_insert(now) >= LOST_LIMIT {
                let (id, pos) = self.heard_song().map(|(r, p)| (r.id, p)).unwrap_or_default();
                self.cur_gen += 1;
                self.request_next(None);
                self.flush();
                self.mix.clear();
                self.settle();
                self.error = Some(Broken { id, text: "Lost the connection to Plex".into(), lost: true, pos });
            }
        } else {
            self.lost_since = None;
            if now - since >= STALL_LIMIT && self.mix.feeds().any(|f| !f.ranged()) {
                self.open_again();
            }
        }
    }

    /// The song heard, and how many seconds into it.
    fn heard_song(&mut self) -> Option<(TrackReq, f64)> {
        let (mark, played) = self.heard();
        let m = mark.filter(|m| m.kind == MarkKind::Song)?;
        Some((m.info.as_ref()?.req.clone(), (m.pos + played.saturating_sub(m.at)) as f64 / self.mix.rate as f64))
    }

    /// The song's stream broke off: opens it again and carries on from the same spot.
    fn open_again(&mut self) {
        let Some((req, pos)) = self.heard_song() else { return };
        let (id, at, times) = self.broke;
        let times = if id == req.id && (pos - at).abs() < 1.5 { times + 1 } else { 1 };
        self.broke = (req.id, pos, times);
        if times > 3 {
            // The server answers, but never gets past this point.
            self.broke = (0, 0.0, 0);
            self.request_next(None);
            self.flush();
            self.mix.clear();
            self.error = Some(Broken { id: req.id, text: "Plex keeps breaking off at the same spot".into(), lost: false, pos });
            return;
        }
        let (play, next) = (self.playing, self.next_req.clone());
        self.handle(Msg::Load { req, start: pos, play, next });
    }

    fn seek(&mut self, t: f64) {
        if let Some((req, _)) = self.loading.take() {
            // Still opening: open it again at the new spot.
            self.cur_gen += 1;
            self.retry_at = None;
            self.loading = Some((req.clone(), t));
            self.spawn_open(Slot::Cur, self.cur_gen, req, t, self.tries);
            return;
        }
        // During an overlap the song being heard is the incoming one: finish the handover first.
        if self.mix.fade.is_some() {
            self.mix.fade = None;
            if let Some(nx) = self.mix.next.take() {
                self.mix.cur = Some(nx);
            }
            if let Some(n) = self.next_after_fade.take() {
                self.next_req = n;
            }
            self.next_gen += 1;
            let n = self.next_req.clone();
            self.request_next(n);
        }
        let Some(cur) = self.mix.cur.as_mut() else { return };
        let ok = cur.info.converted.is_none() && cur.voice.seek(t).is_ok();
        if !ok {
            // Plex's conversion can't jump around: restart it at the new spot.
            let req = cur.req.clone();
            let play = self.playing;
            let next = self.next_req.clone();
            self.handle(Msg::Load { req, start: t, play, next });
            return;
        }
        self.flush();
        let at = self.pushed();
        let cur = self.mix.cur.as_ref().expect("current song");
        self.mix.marks.push_back(Mark { at, kind: MarkKind::Song, pos: cur.voice.pos, info: Some(cur.info.clone()) });
        self.mix.replan();
    }

    /// Opens the output again (another device picked, the default changed, or it failed) and
    /// picks up the song where it was.
    fn reopen_output(&mut self) {
        let (mark, played) = self.heard();
        let resume = match (&self.loading, mark) {
            (Some((req, start)), _) => Some((req.clone(), *start)),
            (None, Some(m)) if m.kind == MarkKind::Song => m.info.as_ref().map(|i| {
                let rate = self.mix.rate as f64;
                (i.req.clone(), (m.pos + played.saturating_sub(m.at)) as f64 / rate)
            }),
            _ => None,
        };
        let play = self.playing;
        let next = self.next_req.clone();
        self.flush();
        self.mix.clear();
        self.out = None;
        *self.out_slot.lock().unwrap_or_else(|e| e.into_inner()) = None;
        self.loading = None;
        if let Some((req, start)) = resume {
            self.handle(Msg::Load { req, start, play, next });
        }
    }

    /// Keeps the sound card's queue topped up.
    fn fill(&mut self) {
        let Some(out) = self.out.as_ref() else { return };
        let target = (out.rate as f64 * AHEAD_SECS) as u64;
        let ch = out.channels;
        let shared = out.shared.clone();
        loop {
            if self.mix.cur.is_none() {
                break;
            }
            let pushed = {
                let s = output::lock(&shared);
                if s.queued() >= target {
                    break;
                }
                s.pushed
            };
            let mut chunk = std::mem::take(&mut self.chunk);
            let got = self.mix.produce(CHUNK, pushed, &mut chunk);
            if got > 0 {
                let mut s = output::lock(&shared);
                s.buf.extend(&chunk[..got * ch]);
                s.pushed += got as u64;
            }
            self.chunk = chunk;
            // Once the handover to the next song has begun, it's no longer "next": the UI will
            // name the one after.
            let incoming = if self.mix.fade.is_some() { self.mix.next.as_ref() } else { self.mix.cur.as_ref() };
            if let (Some(t), Some(n)) = (incoming, self.next_req.as_ref()) {
                if t.req.id == n.id {
                    self.next_req = None;
                }
            }
            if got < CHUNK {
                break;
            }
        }
        // A next song asked for during an overlap, now that it's over.
        if self.mix.fade.is_none() {
            if let Some(n) = self.next_after_fade.take() {
                self.next_gen += 1;
                self.request_next(n);
            }
        }
    }

    fn housekeeping(&mut self) {
        let now = Instant::now();
        let failed = self.out.as_ref().is_some_and(|o| o.lock().failed.is_some());
        if failed || (now.duration_since(self.last_check) >= Duration::from_secs(2) && self.want_output.is_none() && self.out.is_some()) {
            self.last_check = now;
            let changed = failed || self.out.as_ref().is_some_and(|o| output::default_name().is_some_and(|d| d != o.name));
            if changed {
                self.reopen_output();
            }
        }
        // Let the device go when nothing has played for a while.
        let busy = self.playing && (self.mix.cur.is_some() || self.loading.is_some());
        if busy {
            self.idle_since = None;
        } else if self.idle_since.is_none() {
            self.idle_since = Some(now);
        }
        if let (Some(since), Some(o)) = (self.idle_since, self.out.as_mut()) {
            if now.duration_since(since) >= IDLE_RELEASE && o.running() {
                o.set_running(false);
            }
        }
    }

    fn publish(&mut self) {
        let (mark, played) = self.heard();
        let rate = self.mix.rate.max(1) as f64;
        let mut s = Status::default();
        if let Some(o) = &self.out {
            s.output = o.name.clone();
            s.out_channels = o.channels as u16;
            s.out_rate = o.rate;
        }
        s.volume = self.volume;
        let (level_mode, eq, out_bits) = (self.mix.level_mode, self.eq.active(), self.out.as_ref().map_or(0, |o| o.bits));
        self.delay = match &self.out {
            Some(o) if self.playing => {
                let now = o.lock().delay();
                if self.delay > 0.0 { self.delay + (now - self.delay) * 0.05 } else { now }
            }
            _ => 0.0,
        };
        let delay = (self.delay * 100.0).round() as u32 * 10;
        let set_info = |s: &mut Status, i: &Info| {
            s.signal = Signal { level: i.level.factor(level_mode, i.req.in_album), eq, out_bits, delay, ..i.signal.clone() };
            s.id = i.req.id;
            s.key = i.req.key.clone();
            s.dur = i.len_secs;
            s.format = i.format.clone();
            s.converted = i.converted.is_some();
            s.converted_why = i.converted.clone().unwrap_or_default();
            s.kbps = if s.converted { i.req.kbps } else { 0 };
            s.title = i.req.title.clone();
            s.artist = i.req.artist.clone();
            s.album = i.req.album.clone();
            s.art_url = i.req.art_url.clone();
        };
        if let Some(b) = &self.error {
            s.state = "error".into();
            s.id = b.id;
            s.error = b.text.clone();
            s.lost = b.lost;
            s.pos = b.pos;
        } else if let Some((req, start)) = &self.loading {
            s.state = "loading".into();
            s.lost = self.lost_since.is_some();
            s.id = req.id;
            s.key = req.key.clone();
            s.pos = *start;
            s.dur = req.duration;
            s.title = req.title.clone();
            s.artist = req.artist.clone();
            s.album = req.album.clone();
            s.art_url = req.art_url.clone();
        } else if let Some(m) = &mark {
            match (m.kind, &m.info) {
                (MarkKind::Song, Some(i)) => {
                    set_info(&mut s, i);
                    s.pos = ((m.pos + played.saturating_sub(m.at)) as f64 / rate).min(s.dur.max(0.0) + 1.0);
                    s.state = if self.playing { "playing" } else { "paused" }.into();
                    s.fading = self.mix.fade.is_some();
                }
                _ => s.state = "ended".into(),
            }
        } else if let Some(cur) = &self.mix.cur {
            // Queued but not yet reached the sound card.
            set_info(&mut s, &cur.info);
            s.pos = cur.voice.pos as f64 / rate;
            s.state = if self.playing { "playing" } else { "paused" }.into();
        } else {
            s.state = "idle".into();
        }
        if s.state == "playing" && self.stalled() {
            s.state = "loading".into();
            s.lost = self.lost_since.is_some();
        }
        s.ready = self.mix.next.is_some();
        s.next_lost = self.next_lost;
        let sig = format!("{}|{}|{}|{}|{}|{}|{}|{}|{}|{}|{}", s.lost, s.next_lost, s.ready, s.id, s.state, s.error, s.format, s.output, s.fading, s.signal.eq, s.signal.level);
        let now = Instant::now();
        let periodic = s.state == "playing" && now.duration_since(self.last_emit) >= Duration::from_millis(250);
        if sig != self.last_sig || periodic {
            self.seq += 1;
            s.seq = self.seq;
            self.last_sig = sig;
            self.last_emit = now;
            *self.status.lock().unwrap_or_else(|e| e.into_inner()) = s.clone();
            (self.emit)("player", serde_json::to_value(&s).unwrap_or_default());
        } else {
            let mut cur = self.status.lock().unwrap_or_else(|e| e.into_inner());
            s.seq = cur.seq;
            *cur = s;
        }
    }

    fn run(mut self) {
        loop {
            let busy = self.mix.cur.is_some() || self.loading.is_some();
            let wait = if busy { Duration::from_millis(10) } else { Duration::from_millis(100) };
            match self.rx.recv_timeout(wait) {
                Ok(m) => self.handle(m),
                Err(RecvTimeoutError::Timeout) => {}
                Err(RecvTimeoutError::Disconnected) => return,
            }
            while let Ok(m) = self.rx.try_recv() {
                self.handle(m);
            }
            self.fill();
            self.mind_server();
            self.housekeeping();
            self.publish();
        }
    }
}

pub struct Player {
    tx: Mutex<Sender<Msg>>,
    status: Arc<Mutex<Status>>,
    out: Arc<Mutex<Option<Arc<Mutex<output::Shared>>>>>,
    viz: Mutex<Viz>,
}

impl Player {
    /// Starts the engine thread. `ramps` looks up Plex's loudness analysis for a song; `emit`
    /// sends status events to the UI. `facts` is for mixing.
    pub fn start(net: Net, ramps: RampFetch, facts: FactsFetch, emit: EmitFn) -> Player {
        let (tx, rx) = mpsc::channel();
        let status = Arc::new(Mutex::new(Status { state: "idle".into(), ..Default::default() }));
        let out = Arc::new(Mutex::new(None));
        let (tx2, status2, out2) = (tx.clone(), status.clone(), out.clone());
        // Built on its own thread: the sound card stream it opens must stay on that thread.
        let make = move || Engine {
            rx,
            tx: tx2,
            net,
            ramps,
            facts,
            emit,
            status: status2,
            out_slot: out2,
            out: None,
            want_output: None,
            volume: 1.0,
            ducked: false,
            eq: eq::EqSettings::default(),
            mode: Mode::Sweet,
            max_secs: 8.0,
            mix: Mixer::new(48_000, 2),
            playing: false,
            cur_gen: 0,
            next_gen: 0,
            loading: None,
            next_req: None,
            next_after_fade: None,
            error: None,
            lost_since: None,
            busy_since: None,
            stalled_since: None,
            tries: 0,
            retry_at: None,
            next_tries: 0,
            next_retry_at: None,
            next_lost: false,
            broke: (0, 0.0, 0),
            idle_since: None,
            last_check: Instant::now(),
            delay: 0.0,
            last_emit: Instant::now(),
            last_sig: String::new(),
            seq: 0,
            chunk: Vec::new(),
        };
        let _ = std::thread::Builder::new().name("player".into()).spawn(move || make().run());
        Player { tx: Mutex::new(tx), status, out, viz: Mutex::new(Viz::new()) }
    }

    fn send(&self, m: Msg) {
        let _ = self.tx.lock().unwrap_or_else(|e| e.into_inner()).send(m);
    }

    /// Plays `req` from `start` seconds (or gets it ready, paused, when `play` is false), with
    /// the song to move on to after it.
    pub fn load(&self, req: TrackReq, start: f64, play: bool, next: Option<TrackReq>) {
        self.send(Msg::Load { req, start, play, next });
    }
    /// The song to move on to when this one ends (None: stop there).
    pub fn set_next(&self, req: Option<TrackReq>) {
        self.send(Msg::Next(req));
    }
    pub fn play(&self) {
        self.send(Msg::Play);
    }
    pub fn pause(&self) {
        self.send(Msg::Pause);
    }
    pub fn stop(&self) {
        self.send(Msg::Stop);
    }
    pub fn seek(&self, secs: f64) {
        self.send(Msg::Seek(secs.max(0.0)));
    }
    pub fn set_volume(&self, v: f32) {
        self.send(Msg::Volume(v));
    }
    /// Turns the music down (true) under another app's short sound, such as a notification, and
    /// back up (false). The volume the UI set is left as it is.
    pub fn set_ducked(&self, on: bool) {
        self.send(Msg::Duck(on));
    }
    /// Plays through the output with this name (None: Windows' default, following it as it changes).
    pub fn set_output(&self, name: Option<String>) {
        self.send(Msg::Output(name.filter(|n| !n.is_empty())));
    }
    /// "gapless", "sweet" or "crossfade"; `secs`: the crossfade length (the longest sweet fade).
    pub fn set_options(&self, transition: &str, secs: f64) {
        self.send(Msg::Options { mode: Mode::parse(transition), secs: secs.clamp(0.0, 20.0) });
    }
    /// Volume levelling: "off", "song", "album" or "auto" (see level.rs).
    pub fn set_level(&self, mode: &str) {
        self.send(Msg::Level(LevelMode::parse(mode)));
    }
    /// The equalizer's settings (see eq.rs).
    pub fn set_eq(&self, set: eq::EqSettings) {
        self.send(Msg::Eq(set));
    }
    pub fn status(&self) -> Status {
        self.status.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }
    pub fn outputs() -> Vec<OutputInfo> {
        output::list()
    }
    /// The visualizers' frame: 2048 frequency bytes then 4096 waveform bytes (all silence when
    /// nothing is playing).
    pub fn viz(&self) -> Vec<u8> {
        let mut samples = vec![0.0f32; VIZ_LEN];
        if let Some(sh) = self.out.lock().unwrap_or_else(|e| e.into_inner()).clone() {
            let s = output::lock(&sh);
            let p = s.viz_pos;
            samples[..VIZ_LEN - p].copy_from_slice(&s.viz[p..]);
            samples[VIZ_LEN - p..].copy_from_slice(&s.viz[..p]);
        }
        self.viz.lock().unwrap_or_else(|e| e.into_inner()).frame(&samples)
    }
}

#[cfg(test)]
mod tests;
