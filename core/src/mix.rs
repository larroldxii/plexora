//! Mixing a playlist's songs into each other, as a DJ would: what has to be known about each song
//! (its tempo, where its beats fall, its key, where its music really starts and ends), and from two
//! songs, where the one goes into the other. How that sounds is player/blend.rs.
//!
//! The Android app has the same in Kotlin (Mixing.kt): change both together.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use realfft::{RealFftPlanner, RealToComplex};
use serde::{Deserialize, Serialize};

use crate::util::{lock, write_atomic};

/// Songs are listened to at this rate, left and right as one.
pub const RATE: u32 = 11_025;
/// How much of a song's start and end is listened to, in seconds.
pub const EDGE: f64 = 45.0;
/// The part of that nearest the edge, which the beats are read from.
const GRID: f64 = 26.0;
/// Samples from one look at the sound to the next.
const HOP: usize = 128;
const WIN: usize = 512;
/// Goes up when songs have to be listened to again.
const VERSION: u32 = 2;

/// Where the beats are, near one end of a song.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default, PartialEq)]
pub struct Beats {
    pub bpm: f64,
    /// When one that starts a bar falls, in seconds into the song.
    pub at: f64,
    /// They're steady and clear enough to mix on.
    pub sure: bool,
}

impl Beats {
    pub fn period(&self) -> f64 {
        60.0 / self.bpm.max(1.0)
    }
}

/// What's known about a song for mixing it.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
pub struct Facts {
    pub len: f64,
    /// When something is first heard, and when the music ends or has mostly faded out.
    pub start: f64,
    pub end: f64,
    pub head: Beats,
    pub tail: Beats,
    /// 0 to 11: C major to B major; 12 to 23: C minor to B minor; -1: none found.
    pub key: i32,
}

impl Facts {
    /// The tempo to show, or 0 when it has none that's clear.
    pub fn bpm(&self) -> f64 {
        match (self.head.sure, self.tail.sure) {
            (true, _) => self.head.bpm,
            (_, true) => self.tail.bpm,
            _ => 0.0,
        }
    }
}

/// A key's place on the Camelot wheel, on which neighbours go together: (1 to 12, major).
pub fn camelot(key: i32) -> Option<(i32, bool)> {
    match key {
        0..=11 => Some(((key * 7 + 7) % 12 + 1, true)),
        12..=23 => Some((((key - 12 + 3) * 7 + 7) % 12 + 1, false)),
        _ => None,
    }
}

/// Whether two keys sound well together: the same, or next to each other on the wheel.
pub fn keys_fit(a: i32, b: i32) -> bool {
    let (Some((na, ma)), Some((nb, mb))) = (camelot(a), camelot(b)) else { return false };
    let far = (na - nb).rem_euclid(12);
    na == nb || ma == mb && (far == 1 || far == 11)
}

/// How one song goes into the next.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum Style {
    /// Plexora picks one.
    #[default]
    Auto,
    /// Both play, and the bass is handed over halfway.
    Blend,
    /// One fades out as the other fades in.
    Fade,
    /// The first loses its low notes and thins out upwards.
    Rise,
    /// The first loses its high notes and sinks away.
    Melt,
    /// The next starts on the beat, at once.
    Cut,
    /// As it was drawn by hand ([`Curves`]).
    Own,
    /// They just follow each other.
    #[serde(other)]
    Off,
}

/// What's heard of a song during a mix, at five moments from its start to its end, as straight lines
/// between them: its volume, bass and treble (0 to 1), and a filter (-1: only the lowest notes, 0:
/// everything, 1: only the highest).
pub type Curve = [[f32; 5]; 4];

/// The same for the song ending (`a`) and the one starting (`b`).
#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq)]
pub struct Curves {
    pub a: Curve,
    pub b: Curve,
}

impl Curves {
    /// Without what would be heard as a jump: the mix starts with all of the first song, and ends with
    /// all of the second and none of the first.
    pub fn sound(mut self) -> Curves {
        for c in [&mut self.a, &mut self.b] {
            for (i, l) in c.iter_mut().enumerate() {
                for v in l.iter_mut() {
                    *v = if v.is_finite() { v.clamp(if i == 3 { -1.0 } else { 0.0 }, 1.0) } else { 0.0 };
                }
            }
        }
        for i in 0..4 {
            let whole = if i == 3 { 0.0 } else { 1.0 };
            self.a[i][0] = whole;
            self.b[i][4] = whole;
        }
        self.a[0][4] = 0.0;
        self
    }
}

/// What's asked for between two songs. `beats`: how long, or 0 for what suits them.
#[derive(Serialize, Deserialize, Clone, Copy, Debug, Default, PartialEq)]
#[serde(default)]
pub struct Ask {
    pub style: Style,
    pub beats: u32,
    /// When the mix starts in the first song, and from where the next one plays, in seconds, when
    /// that was chosen. It's the beat nearest to it.
    pub out: Option<f64>,
    pub into: Option<f64>,
    /// For [`Style::Own`].
    pub curves: Option<Curves>,
}

/// Where and how a song goes into the next.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Handover {
    pub style: Style,
    /// When the next song joins, in seconds into this one.
    pub out_at: f64,
    /// Where the next song starts from.
    pub in_at: f64,
    /// How long both play.
    pub secs: f64,
    /// How fast this song plays meanwhile, so that its beats keep to the next one's.
    pub rate: f64,
    /// A beat of the mix, in seconds, and the most it can be long, in beats.
    pub beat: f64,
    pub most: f64,
    /// For [`Style::Own`].
    pub curves: Option<Curves>,
}

/// Songs aren't sped up or slowed down by more than this to match.
const MOST_STRETCH: f64 = 0.06;
const LONGEST: f64 = 20.0;
/// How far from the end of the first song, and the start of the next, a mix can be put by hand.
const REACH: f64 = 30.0;

/// How fast a song at `a` beats a minute has to play for its beats to fall on those of one at `b`
/// (every second one, when one is about twice as fast).
pub fn match_rate(a: f64, b: f64) -> f64 {
    [1.0, 2.0, 0.5].iter().map(|k| b * k / a).min_by(|x, y| (x - 1.0).abs().total_cmp(&(y - 1.0).abs())).unwrap_or(1.0)
}

/// How `a` goes into `b`. None when they can't be mixed (or aren't to be): they follow each other.
pub fn handover(a: &Facts, b: &Facts, ask: Ask) -> Option<Handover> {
    if ask.style == Style::Off {
        return None;
    }
    let (ga, gb) = (a.tail, b.head);
    let rate = if ga.sure && gb.sure { match_rate(ga.bpm, gb.bpm) } else { 0.0 };
    let matched = (rate - 1.0).abs() <= MOST_STRETCH;
    let rate = if matched { rate } else { 1.0 };
    let style = match ask.style {
        Style::Auto if matched => Style::Blend,
        Style::Auto => Style::Fade,
        Style::Own if ask.curves.is_none() => Style::Fade,
        s => s,
    };
    // The next song comes in on its first beat (which can be a little into it).
    let (in_at, in_bar) = if let Some(x) = ask.into {
        let most = (b.start + REACH).min(b.end * 0.6);
        if gb.sure {
            let on = |k: f64| gb.at + k * gb.period();
            let mut k = ((x.clamp(0.0, most.max(0.0)) - gb.at) / gb.period()).round();
            if on(k) < 0.0 {
                k += 1.0;
            }
            (on(k), (k as i64).rem_euclid(4))
        } else {
            (x.clamp(0.0, most.max(0.0)), 0)
        }
    } else if gb.sure {
        let k = ((b.start - 0.06 - gb.at) / gb.period()).ceil();
        let at = gb.at + k * gb.period();
        if at < 0.0 { (at + gb.period(), (k as i64 + 1).rem_euclid(4)) } else { (at, (k as i64).rem_euclid(4)) }
    } else {
        ((b.start - 0.02).max(0.0), 0)
    };
    let beat = if gb.sure { gb.period() } else if ga.sure { ga.period() } else { 0.5 };
    let most = LONGEST.min((a.end - a.start) * 0.4).min((b.end - in_at) * 0.4);
    if most < 0.5 {
        return None;
    }
    let chosen = ask.out.map(|x| {
        let x = x.clamp((a.end - REACH).max(a.start + 0.6), (a.len - 0.5).max(a.start + 0.6));
        if !ga.sure {
            return x;
        }
        let on = |k: f64| ga.at + k * ga.period();
        let k = ((x - ga.at) / ga.period()).round();
        on(if on(k) > a.len - 0.3 { k - 1.0 } else if on(k) <= a.start + 0.5 { k + 1.0 } else { k })
    });
    if style == Style::Cut {
        // On the beat that would have come next.
        let last = a.len - 0.05;
        let out_at = if let Some(x) = chosen {
            x
        } else if ga.sure {
            let on = |k: f64| ga.at + k * ga.period();
            let k = ((a.end - ga.at) / ga.period()).round();
            on(if on(k) > last { k - 1.0 } else { k })
        } else {
            a.end
        };
        let out_at = out_at.min(last);
        return (out_at > a.start).then_some(Handover { style, out_at, in_at, secs: 0.03, rate: 1.0, beat, most: most / beat, curves: None });
    }
    let mut beats = match (ask.beats, matched) {
        (0, true) if keys_fit(a.key, b.key) => 32.0,
        (0, true) => 16.0,
        // (without a beat in common, two songs at once soon sound like two songs at once)
        (0, false) => 12.0,
        (n, _) => n as f64,
    };
    // (as long as there's something left of the first song)
    let most = chosen.map_or(most, |x| most.min((a.len - x) / rate));
    if chosen.is_some() && ask.beats > 0 {
        // (moved along, it only gets as much shorter as it has to)
        beats = beats.min((most / beat).floor()).max(1.0);
    }
    while beats * beat > most && beats > 1.0 {
        beats /= 2.0;
    }
    let secs = beats * beat;
    let wanted = a.end - secs * rate;
    let out_at = if let Some(x) = chosen {
        x
    } else if ga.sure {
        // On a beat of its own; when they keep time together, on the same one of the bar.
        let p = ga.period();
        let bars = matched && (gb.bpm / ga.bpm - 1.0).abs() <= MOST_STRETCH;
        let (step, first) = if bars { (4.0 * p, ga.at + in_bar as f64 * p) } else { (p, ga.at) };
        first + ((wanted - first) / step + 0.05).floor() * step
    } else {
        wanted
    };
    (out_at > a.start + 0.5).then_some(Handover { style, out_at, in_at, secs, rate, beat, most: most / beat, curves: ask.curves.filter(|_| style == Style::Own).map(Curves::sound) })
}

/// A song that goes well after another one.
#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct Fit {
    pub key: String,
    /// The song it goes best after, of those asked about.
    pub to: String,
    /// Why, such as "2 BPM faster · keys go together".
    pub how: String,
    /// Their keys go together too, not just their beats.
    pub keys: bool,
    pub shown: Shown,
}

/// How well `b` goes after `a`: whether their keys fit, how far apart they are (0: not at all), and
/// that in words. None when their beats can't fall together.
fn fit(a: &Facts, b: &Facts) -> Option<(bool, f64, String)> {
    let (ga, gb) = (a.tail, b.head);
    if !ga.sure || !gb.sure {
        return None;
    }
    let rate = match_rate(ga.bpm, gb.bpm);
    let off = (rate - 1.0).abs();
    if off > MOST_STRETCH {
        return None;
    }
    let times = rate * ga.bpm / gb.bpm;
    let more = ((rate - 1.0) * ga.bpm).round() as i32;
    let tempo = match (times > 1.5, times < 0.75, more) {
        (true, ..) => "half the tempo".to_string(),
        (_, true, _) => "twice the tempo".to_string(),
        (.., 0) => "same tempo".to_string(),
        (.., n) => format!("{} BPM {}", n.abs(), if n > 0 { "faster" } else { "slower" }),
    };
    let keys = keys_fit(a.key, b.key);
    let (far, key) = if keys && a.key == b.key { (0.0, " · same key") } else if keys { (0.3, " · keys go together") } else { (1.0, "") };
    Some((keys, off / MOST_STRETCH + far, format!("{tempo}{key}")))
}

/// The songs in `all` that go well after one of `seeds`, the best first, each once. Those that sound
/// like them (`alike`) come before others that fit as well. (Mixing.kt has the same.)
pub fn fits(seeds: &[(String, Facts)], all: &[(String, Facts)], alike: &HashSet<String>) -> Vec<Fit> {
    let mut out: Vec<(f64, Fit)> = Vec::new();
    for (key, b) in all {
        let best = seeds.iter().filter_map(|(to, a)| fit(a, b).map(|f| (to, f))).min_by(|(_, x), (_, y)| y.0.cmp(&x.0).then(x.1.total_cmp(&y.1)));
        let Some((to, (keys, far, how))) = best else { continue };
        let near = alike.contains(key);
        let how = if near { format!("{how} · sounds alike") } else { how };
        out.push((far - if near { 0.5 } else { 0.0 }, Fit { key: key.clone(), to: to.clone(), how, keys, shown: Shown::from(b) }));
    }
    out.sort_by(|(x, a), (y, b)| b.keys.cmp(&a.keys).then(x.total_cmp(y)).then_with(|| a.key.cmp(&b.key)));
    out.into_iter().map(|(_, f)| f).collect()
}

// ---------- listening to a song ----------

/// The first and last [`EDGE`] seconds of a song (the same, for a short one).
#[derive(Default)]
pub struct Heard {
    pub len: f64,
    pub head: Vec<f32>,
    pub tail: Vec<f32>,
    /// When the tail starts, in seconds into the song.
    pub tail_at: f64,
}

pub fn facts_of(h: &Heard) -> Option<Facts> {
    let r = RATE as f64;
    if h.head.len() < RATE as usize || h.tail.len() < RATE as usize {
        return None;
    }
    let (lh, lt) = (levels(&h.head), levels(&h.tail));
    let loud = |l: &[f32]| {
        let mut s = l.to_vec();
        s.sort_by(f32::total_cmp);
        s[(s.len() * 9 / 10).min(s.len() - 1)]
    };
    let step = LEVEL as f64 / r;
    let quiet = (loud(&lh) * 0.0316).max(1e-3);
    let start = lh.iter().position(|&x| x > quiet)? as f64 * step;
    let faded = (loud(&lt) * 0.25).max(1e-3);
    let end = (h.tail_at + (lt.iter().rposition(|&x| x > faded)? + 1) as f64 * step).min(h.len);
    let near = (GRID * r) as usize;
    let s = (start * r) as usize;
    let e = (((end - h.tail_at) * r) as usize).min(h.tail.len());
    let t = e.saturating_sub(near);
    let head = beats_of(&h.head[s..(s + near).min(h.head.len())], start);
    let tail = beats_of(&h.tail[t..e], h.tail_at + t as f64 / r);
    Some(Facts { len: h.len, start, end, head, tail, key: key_of(&[&h.head[s..], &h.tail[..e]]) })
}

const LEVEL: usize = 441;

fn levels(x: &[f32]) -> Vec<f32> {
    x.chunks(LEVEL).map(|c| (c.iter().map(|v| v * v).sum::<f32>() / c.len() as f32).sqrt()).collect()
}

fn hann(n: usize) -> Vec<f32> {
    (0..n).map(|i| 0.5 - 0.5 * (2.0 * std::f32::consts::PI * i as f32 / n as f32).cos()).collect()
}

/// How strongly something new sounds at each moment, in all and in the bass.
fn onsets(x: &[f32]) -> (Vec<f32>, Vec<f32>) {
    let fft = RealFftPlanner::<f32>::new().plan_fft_forward(WIN);
    let (win, mut buf, mut spec) = (hann(WIN), fft.make_input_vec(), fft.make_output_vec());
    let mut was = vec![0.0f32; WIN / 2 + 1];
    let (mut all, mut low) = (Vec::new(), Vec::new());
    let mut at = 0;
    while at + WIN <= x.len() {
        for i in 0..WIN {
            buf[i] = x[at + i] * win[i];
        }
        let _ = fft.process(&mut buf, &mut spec);
        let (mut a, mut l) = (0.0, 0.0);
        for (k, c) in spec.iter().enumerate().skip(1) {
            let now = (1.0 + 100.0 * c.norm()).ln();
            let up = (now - was[k]).max(0.0);
            was[k] = now;
            a += up;
            // (up to about 150 Hz)
            if k <= 7 {
                l += up;
            }
        }
        all.push(a);
        low.push(l);
        at += HOP;
    }
    // (the first look has nothing before it to compare with)
    if let Some(f) = all.first_mut() {
        *f = 0.0;
    }
    if let Some(f) = low.first_mut() {
        *f = 0.0;
    }
    (sharpened(&all), sharpened(&low))
}

/// What stands out from the half second around it.
fn sharpened(x: &[f32]) -> Vec<f32> {
    let half = 22;
    let mut sums = vec![0.0f32; x.len() + 1];
    for (i, v) in x.iter().enumerate() {
        sums[i + 1] = sums[i] + v;
    }
    (0..x.len())
        .map(|i| {
            let (a, b) = (i.saturating_sub(half), (i + half + 1).min(x.len()));
            (x[i] - (sums[b] - sums[a]) / (b - a) as f32).max(0.0)
        })
        .collect()
}

fn between(x: &[f32], at: f64) -> f64 {
    let i = at.floor();
    if i < 0.0 || i as usize + 1 >= x.len() {
        return 0.0;
    }
    let f = at - i;
    x[i as usize] as f64 * (1.0 - f) + x[i as usize + 1] as f64 * f
}

/// How much of `x` falls on beats `period` apart, the first at `first`.
fn on_beats(x: &[f32], first: f64, period: f64) -> f64 {
    let (mut sum, mut n, mut at) = (0.0, 0, first);
    while at < x.len() as f64 - 1.0 {
        sum += between(x, at);
        n += 1;
        at += period;
    }
    sum / n.max(1) as f64
}

/// The beats of a piece of a song that starts `from` seconds into it.
fn beats_of(x: &[f32], from: f64) -> Beats {
    let (all, low) = onsets(x);
    let hops = RATE as f64 / HOP as f64;
    if (all.len() as f64) < hops * 8.0 {
        return Beats::default();
    }
    // Which tempo repeats best, of 60 to 190 beats a minute, those near 120 being the likeliest.
    let same = |lag: f64| -> f64 {
        let n = all.len() - lag.ceil() as usize - 1;
        (0..n).map(|i| all[i] as f64 * between(&all, i as f64 + lag)).sum::<f64>() / n as f64
    };
    let mut best = (0.0, 0.0);
    let mut bpm = 60.0;
    while bpm < 190.0 {
        let lag = hops * 60.0 / bpm;
        let likely = (-0.5 * ((bpm / 120.0f64).log2() / 0.6).powi(2)).exp();
        let score = (same(lag) + 0.5 * same(lag * 2.0) + 0.25 * same(lag * 4.0)) * likely;
        if score > best.0 {
            best = (score, bpm);
        }
        bpm *= 1.01;
    }
    if best.1 == 0.0 {
        return Beats::default();
    }
    // Then exactly, with where the beats fall.
    let mut fit = (0.0, best.1, 0.0);
    let mut look = |span: f64, step: f64, around: f64| {
        let mut b = around * (1.0 - span);
        while b <= around * (1.0 + span) {
            let p = hops * 60.0 / b;
            let mut first = 0.0;
            while first < p {
                let s = on_beats(&all, first, p);
                if s > fit.0 {
                    fit = (s, b, first);
                }
                first += 0.5;
            }
            b *= 1.0 + step;
        }
        fit.1
    };
    let near = look(0.025, 0.001, best.1);
    look(0.001, 0.0002, near);
    let (score, bpm, first) = fit;
    let p = hops * 60.0 / bpm;
    let mean = all.iter().sum::<f32>() as f64 / all.len() as f64;
    // The bar starts on the beat with the most bass.
    let bar = (0..4).max_by(|&a, &b| on_beats(&low, first + a as f64 * p, 4.0 * p).total_cmp(&on_beats(&low, first + b as f64 * p, 4.0 * p))).unwrap_or(0);
    // (a look sees a sound come in once it's about in its middle)
    let at = from + ((first + bar as f64 * p) * HOP as f64 + WIN as f64 / 2.0) / RATE as f64;
    Beats { bpm, at, sure: mean > 1e-6 && score / mean > SURE }
}

/// How much more has to happen on the beats than at any other moment.
const SURE: f64 = 2.6;

/// The key whose notes are heard most (Krumhansl and Kessler's profiles).
fn key_of(parts: &[&[f32]]) -> i32 {
    const N: usize = 4096;
    const MAJOR: [f64; 12] = [6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88];
    const MINOR: [f64; 12] = [6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17];
    let fft: Arc<dyn RealToComplex<f32>> = RealFftPlanner::<f32>::new().plan_fft_forward(N);
    let (win, mut buf, mut spec) = (hann(N), fft.make_input_vec(), fft.make_output_vec());
    let mut notes = [0.0f64; 12];
    for x in parts {
        for c in x.chunks_exact(N) {
            for i in 0..N {
                buf[i] = c[i] * win[i];
            }
            let _ = fft.process(&mut buf, &mut spec);
            let mag: Vec<f64> = spec.iter().map(|c| c.norm() as f64).collect();
            for k in 30..600 {
                // Only what stands out as a note.
                if mag[k] <= mag[k - 1] || mag[k] < mag[k + 1] {
                    continue;
                }
                let hz = k as f64 * RATE as f64 / N as f64;
                let n = 12.0 * (hz / 440.0).log2() + 69.0;
                let off = (n - n.round()).abs();
                notes[(n.round() as i64).rem_euclid(12) as usize] += mag[k].sqrt() * (1.0 - off);
            }
        }
    }
    let mean = notes.iter().sum::<f64>() / 12.0;
    let spread = notes.iter().map(|n| (n - mean).powi(2)).sum::<f64>().sqrt();
    if mean <= 0.0 || spread / mean < 0.1 {
        return -1;
    }
    let alike = |p: &[f64; 12], root: usize| {
        let m = p.iter().sum::<f64>() / 12.0;
        let s = p.iter().map(|v| (v - m).powi(2)).sum::<f64>().sqrt();
        (0..12).map(|i| (p[i] - m) * (notes[(i + root) % 12] - mean)).sum::<f64>() / (s * spread)
    };
    let (best, k) = (0..24).map(|k| (alike(if k < 12 { &MAJOR } else { &MINOR }, k % 12), k)).fold((0.0, -1i32), |a, (s, k)| if s > a.0 { (s, k as i32) } else { a });
    if best > 0.4 { k } else { -1 }
}

/// How loud a song is through its first and last [`EDGE`] seconds, to draw it: [`WAVE`] times a
/// second, 0 to 255.
#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
pub struct Wave {
    pub len: f64,
    pub head: Vec<u8>,
    pub tail: Vec<u8>,
    pub tail_at: f64,
}

pub const WAVE: f64 = 10.0;

pub fn wave_of(h: &Heard) -> Wave {
    let n = RATE as f64 / WAVE;
    let peaks = |x: &[f32]| -> Vec<f32> {
        let bars = (x.len() as f64 / n) as usize;
        (0..bars).map(|i| x[(i as f64 * n) as usize..((i + 1) as f64 * n) as usize].iter().fold(0.0, |a: f32, v| a.max(v.abs()))).collect()
    };
    let (head, tail) = (peaks(&h.head), peaks(&h.tail));
    let most = head.iter().chain(&tail).fold(0.01, |a: f32, v| a.max(*v));
    let drawn = |x: Vec<f32>| x.into_iter().map(|v| (v / most * 255.0).round() as u8).collect();
    Wave { len: h.len, head: drawn(head), tail: drawn(tail), tail_at: h.tail_at }
}

// ---------- keeping what was found ----------

#[derive(Serialize, Deserialize, Default)]
struct Kept {
    version: u32,
    songs: HashMap<String, Facts>,
}

/// The facts of the songs listened to so far, in a file.
pub struct Store {
    path: PathBuf,
    kept: Mutex<Option<Kept>>,
    /// One song is listened to at a time.
    ear: Mutex<()>,
}

impl Store {
    pub fn open(dir: &Path) -> Store {
        Store { path: dir.join("mixing.json"), kept: Mutex::new(None), ear: Mutex::new(()) }
    }

    fn with<T>(&self, f: impl FnOnce(&mut Kept) -> T) -> T {
        let mut k = lock(&self.kept);
        f(k.get_or_insert_with(|| {
            std::fs::read(&self.path)
                .ok()
                .and_then(|b| serde_json::from_slice::<Kept>(&b).ok())
                .filter(|k| k.version == VERSION)
                .unwrap_or(Kept { version: VERSION, songs: HashMap::new() })
        }))
    }

    pub fn get(&self, id: &str) -> Option<Facts> {
        self.with(|k| k.songs.get(id).copied())
    }

    /// All that's known of one server's songs, by their keys.
    pub fn all(&self, server: &str) -> Vec<(String, Facts)> {
        let own = format!("{server}/");
        self.with(|k| k.songs.iter().filter_map(|(id, f)| Some((id.strip_prefix(&own)?.to_string(), *f))).collect())
    }

    fn wave_path(&self, id: &str) -> PathBuf {
        let name: String = id.chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '-' }).collect();
        self.path.with_file_name("waves").join(format!("{name}.json"))
    }

    pub fn wave(&self, id: &str) -> Option<Wave> {
        serde_json::from_slice(&std::fs::read(self.wave_path(id)).ok()?).ok()
    }

    /// What's known, or found out now with `listen`, which takes a few seconds.
    pub fn find(&self, id: &str, listen: impl FnOnce() -> anyhow::Result<Heard>) -> Option<Facts> {
        if let Some(f) = self.get(id) {
            return Some(f);
        }
        let _one = lock(&self.ear);
        if let Some(f) = self.get(id) {
            return Some(f);
        }
        let heard = listen().ok()?;
        let f = facts_of(&heard)?;
        if let Ok(b) = serde_json::to_vec(&wave_of(&heard)) {
            let _ = std::fs::create_dir_all(self.path.with_file_name("waves"));
            let _ = write_atomic(&self.wave_path(id), &b);
        }
        self.with(|k| {
            k.songs.insert(id.to_string(), f);
            if let Ok(b) = serde_json::to_vec(k) {
                let _ = write_atomic(&self.path, &b);
            }
        });
        Some(f)
    }
}

// ---------- for the app ----------

/// A song's tempo and key, for the page.
#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct Shown {
    /// 0: none that's clear.
    pub bpm: u32,
    /// On the Camelot wheel, such as "8A", and by name, such as "A minor". Empty: none found.
    pub key: String,
    pub name: String,
}

impl From<&Facts> for Shown {
    fn from(f: &Facts) -> Shown {
        const NAMES: [&str; 12] = ["C", "D♭", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B"];
        let (key, name) = match camelot(f.key) {
            Some((n, major)) => (format!("{n}{}", if major { 'B' } else { 'A' }), format!("{} {}", NAMES[f.key as usize % 12], if major { "major" } else { "minor" })),
            None => Default::default(),
        };
        Shown { bpm: f.bpm().round() as u32, key, name }
    }
}

/// What a transition comes to, for the page.
#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct Planned {
    pub style: Style,
    /// When it starts, in seconds into the first song, and how long it takes.
    pub at: f64,
    pub secs: f64,
    /// Where the next song starts from, and how fast the first plays meanwhile.
    pub into: f64,
    pub rate: f64,
    pub beat: f64,
    pub most: f64,
    /// What's heard of each: drawn by hand, or what the style comes to.
    pub curves: Curves,
    /// The beats of both fall together.
    pub in_time: bool,
    pub keys_fit: bool,
}

impl crate::Core {
    fn mix_id(&self, key: &str) -> String {
        format!("{}/{key}", self.settings().plex.server_id)
    }

    /// What's known of a song for mixing it; with `listen`, found out now if need be.
    pub fn mix_facts(&self, req: &crate::player::TrackReq, listen: bool) -> Option<Facts> {
        if req.key.is_empty() {
            return None;
        }
        let id = self.mix_id(&req.key);
        if listen { self.mixing.find(&id, || crate::player::listen(&self.http, req)) } else { self.mixing.get(&id) }
    }

    /// The tempo and key of those of these songs that are known.
    pub fn mix_known(&self, keys: &[String]) -> HashMap<String, Shown> {
        keys.iter().filter_map(|k| Some((k.clone(), Shown::from(&self.mixing.get(&self.mix_id(k))?)))).collect()
    }

    /// A song drawn, when it's been listened to.
    pub fn mix_wave(&self, key: &str) -> Option<Wave> {
        self.mixing.wave(&self.mix_id(key))
    }

    /// The songs listened to so far that go well after one of `seeds`, the best first, without those in `not`.
    pub fn mix_fits(&self, seeds: &[String], alike: &[String], not: &[String]) -> Vec<Fit> {
        let known: Vec<(String, Facts)> = seeds.iter().filter_map(|k| Some((k.clone(), self.mixing.get(&self.mix_id(k))?))).collect();
        let not: HashSet<&String> = seeds.iter().chain(not).collect();
        let mut all = self.mixing.all(&self.settings().plex.server_id);
        all.retain(|(k, _)| !not.contains(k));
        fits(&known, &all, &alike.iter().cloned().collect())
    }

    pub fn mix_plan(&self, a: &str, b: &str, ask: Ask) -> Option<Planned> {
        let (a, b) = (self.mixing.get(&self.mix_id(a))?, self.mixing.get(&self.mix_id(b))?);
        let h = handover(&a, &b, ask)?;
        let in_time = a.tail.sure && b.head.sure && (match_rate(a.tail.bpm, b.head.bpm) - 1.0).abs() <= MOST_STRETCH;
        let curves = h.curves.unwrap_or_else(|| crate::player::blend::curves_of(h.style));
        Some(Planned { style: h.style, at: h.out_at, secs: h.secs, into: h.in_at, rate: h.rate, beat: h.beat, most: h.most, curves, in_time, keys_fit: keys_fit(a.key, b.key) })
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A made-up song: drums at `bpm` with the first bar at `first` seconds, over a chord.
    pub fn song(rate: u32, secs: f64, bpm: f64, first: f64, chord: &[f64]) -> Vec<f32> {
        let n = (secs * rate as f64) as usize;
        let mut x = vec![0.0f32; n];
        let mut seed = 7u32;
        for (i, v) in x.iter_mut().enumerate() {
            let t = i as f64 / rate as f64;
            if t < first {
                continue;
            }
            for hz in chord {
                *v += 0.04 * (std::f64::consts::TAU * hz * t).sin() as f32;
            }
            let b = (t - first) * bpm / 60.0;
            let (beat, into) = (b.floor() as u64, b.fract() * 60.0 / bpm);
            let hz = 50.0 + 60.0 * (-into * 40.0).exp();
            let kick = if beat % 4 == 0 { 0.6 } else { 0.25 };
            *v += (kick * (-into * 12.0).exp() * (std::f64::consts::TAU * hz * into).sin()) as f32;
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let noise = (seed >> 16) as f64 / 32768.0 - 1.0;
            *v += (0.15 * noise * (-into * 60.0).exp()) as f32;
        }
        x
    }

    pub fn heard(x: &[f32]) -> Heard {
        let r = RATE as usize;
        let n = (EDGE * RATE as f64) as usize;
        let t = x.len().saturating_sub(n);
        Heard { len: x.len() as f64 / r as f64, head: x[..n.min(x.len())].to_vec(), tail: x[t..].to_vec(), tail_at: t as f64 / r as f64 }
    }

    const A_MINOR: [f64; 5] = [220.0, 261.63, 329.63, 440.0, 523.25];
    const C_MAJOR: [f64; 6] = [261.63, 329.63, 392.0, 523.25, 196.0, 293.66];

    /// How far `at` is from a beat of a song at `bpm` with one at `first`, in seconds.
    fn off(at: f64, bpm: f64, first: f64, beats: f64) -> f64 {
        let p = 60.0 / bpm * beats;
        let x = (at - first).rem_euclid(p);
        x.min(p - x)
    }

    #[test]
    fn finds_the_tempo_the_beats_and_the_key() {
        for (bpm, first) in [(124.0, 0.73), (92.5, 1.4), (140.0, 0.2), (171.0, 0.5)] {
            let f = facts_of(&heard(&song(RATE, 120.0, bpm, first, &A_MINOR))).unwrap();
            for b in [f.head, f.tail] {
                let ratio = b.bpm / bpm;
                assert!(b.sure && [0.5, 1.0].iter().any(|r| (ratio / r - 1.0).abs() < 0.002), "{bpm}: {f:?}");
                assert!(off(b.at, bpm, first, 1.0) < 0.025, "{bpm}: {b:?} is {} off", off(b.at, bpm, first, 1.0));
                if ratio > 0.9 {
                    assert!(off(b.at, bpm, first, 4.0) < 0.025, "{bpm}: the bar, {b:?}");
                }
            }
            assert!((f.start - first).abs() < 0.06, "{f:?}");
            assert_eq!(camelot(f.key), Some((8, false)), "{f:?}");
        }
        let f = facts_of(&heard(&song(RATE, 60.0, 120.0, 0.0, &C_MAJOR))).unwrap();
        assert_eq!(camelot(f.key), Some((8, true)), "{f:?}");
    }

    #[test]
    fn is_not_sure_of_beats_that_are_not_there() {
        let mut seed = 5u32;
        let x: Vec<f32> = (0..RATE as usize * 60)
            .map(|_| {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                ((seed >> 16) as f32 / 32768.0 - 1.0) * 0.2
            })
            .collect();
        let f = facts_of(&heard(&x)).unwrap();
        assert!(!f.head.sure && !f.tail.sure, "{f:?}");
        assert_eq!(f.bpm(), 0.0);
    }

    #[test]
    fn songs_meet_on_the_beat() {
        let a = facts_of(&heard(&song(RATE, 150.0, 124.0, 0.73, &A_MINOR))).unwrap();
        let b = facts_of(&heard(&song(RATE, 150.0, 121.0, 0.31, &C_MAJOR))).unwrap();
        let h = handover(&a, &b, Ask::default()).unwrap();
        assert_eq!(h.style, Style::Blend);
        assert!((h.rate - 121.0 / 124.0).abs() < 0.003, "{h:?}");
        assert!((h.secs - 32.0 * 60.0 / 121.0).abs() < 0.1, "{h:?}");
        assert!(off(h.out_at, 124.0, 0.73, 4.0) < 0.03 && off(h.in_at, 121.0, 0.31, 4.0) < 0.03, "{h:?}");
        assert!(h.out_at + h.secs * h.rate <= a.end + 0.2, "{h:?}");
        // Another tempo altogether: a plain, shorter fade.
        let c = facts_of(&heard(&song(RATE, 150.0, 97.0, 0.0, &C_MAJOR))).unwrap();
        let h = handover(&a, &c, Ask::default()).unwrap();
        assert!(h.style == Style::Fade && h.rate == 1.0 && h.secs < 9.0, "{h:?}");
        assert!(handover(&a, &b, Ask { style: Style::Off, ..Ask::default() }).is_none());
        let cut = handover(&a, &b, Ask { style: Style::Cut, ..Ask::default() }).unwrap();
        assert!(cut.secs < 0.1 && off(cut.out_at, 124.0, 0.73, 1.0) < 0.06, "{cut:?}");
    }

    #[test]
    fn finds_the_songs_that_go_after_one() {
        let f = |bpm: f64, key: i32| {
            let b = Beats { bpm, at: 0.0, sure: bpm > 0.0 };
            Facts { len: 200.0, start: 0.0, end: 199.0, head: b, tail: b, key }
        };
        let song = |k: &str, bpm: f64, key: i32| (k.to_string(), f(bpm, key));
        // 21: A minor (8A); 0: C major (8B); 16: E minor (9A); 13: C sharp minor (12A).
        let all = [
            song("clash", 124.0, 13), song("major", 122.0, 0), song("next", 127.0, 16), song("far", 140.0, 21),
            song("none", 0.0, 21), song("half", 62.0, 21), song("same", 124.0, 21), song("no-key", 124.0, -1), song("edge", 130.0, 21),
        ];
        let got = fits(&[song("a", 124.0, 21)], &all, &HashSet::from(["next".to_string()]));
        let list: Vec<_> = got.iter().map(|x| (x.key.as_str(), x.how.as_str(), x.keys)).collect();
        assert_eq!(list, [
            ("half", "half the tempo · same key", true),
            ("same", "same tempo · same key", true),
            ("next", "3 BPM faster · keys go together · sounds alike", true),
            ("major", "2 BPM slower · keys go together", true),
            ("edge", "6 BPM faster · same key", true),
            ("clash", "same tempo", false),
            ("no-key", "same tempo", false),
        ]);
        assert_eq!((got[1].shown.bpm, got[1].shown.key.as_str()), (124, "8A"));
        // Of several songs, the one it goes best after.
        let got = fits(&[song("a", 124.0, 21), song("b", 139.0, 21), song("c", 124.0, 13)], &all, &HashSet::new());
        let to = |k: &str| got.iter().find(|x| x.key == k).map(|x| x.to.as_str());
        assert_eq!((to("far"), to("clash"), to("same"), to("none")), (Some("b"), Some("c"), Some("a"), None));
        assert!(fits(&[song("a", 0.0, 21)], &all, &HashSet::new()).is_empty());
    }

    #[test]
    fn a_mix_can_be_put_somewhere_else() {
        let a = facts_of(&heard(&song(RATE, 150.0, 124.0, 0.73, &A_MINOR))).unwrap();
        let b = facts_of(&heard(&song(RATE, 150.0, 121.0, 0.31, &C_MAJOR))).unwrap();
        let ask = Ask { beats: 12, out: Some(130.1), into: Some(16.4), ..Ask::default() };
        let h = handover(&a, &b, ask).unwrap();
        assert!((h.out_at - 130.1).abs() < 0.25 && off(h.out_at, 124.0, 0.73, 1.0) < 0.03, "{h:?}");
        assert!((h.in_at - 16.4).abs() < 0.25 && off(h.in_at, 121.0, 0.31, 1.0) < 0.03, "{h:?}");
        assert!((h.secs - 12.0 * 60.0 / 121.0).abs() < 0.05, "{h:?}");
        // Not too far, and no longer than the first song lasts.
        let h = handover(&a, &b, Ask { out: Some(20.0), into: Some(100.0), ..Ask::default() }).unwrap();
        assert!((h.out_at - (a.end - 30.0)).abs() < 0.3 && (h.in_at - (b.start + 30.0)).abs() < 0.3, "{h:?}");
        let h = handover(&a, &b, Ask { out: Some(147.0), beats: 32, ..Ask::default() }).unwrap();
        assert!(h.secs <= 3.3 && h.secs >= 2.4 && h.most * h.beat <= 3.3, "{h:?}");
        assert!(handover(&a, &b, Ask { out: Some(999.0), into: Some(-5.0), ..Ask::default() }).is_some());
        let cut = handover(&a, &b, Ask { style: Style::Cut, out: Some(130.1), ..Ask::default() }).unwrap();
        assert!((cut.out_at - 130.1).abs() < 0.25);
        // Drawn by hand, as sent by the page; and what's known of older ones still reads.
        let ask: Ask = serde_json::from_str(r#"{"style":"own","beats":0,"curves":{"a":[[0.5,1,1,1,1],[1,1,1,1,0],[1,1,1,1,1],[0,0,0,0,-3]],"b":[[0,1,1,1,0],[1,1,1,1,1],[1,1,1,1,1],[0,0,0,0,0]]}}"#).unwrap();
        let c = handover(&a, &b, ask).unwrap().curves.unwrap();
        assert!(c.a[0] == [1.0, 1.0, 1.0, 1.0, 0.0] && c.a[3][4] == -1.0 && c.b[0][4] == 1.0, "{c:?}");
        assert_eq!(serde_json::from_str::<Ask>(r#"{"style":"rise","beats":16}"#).unwrap(), Ask { style: Style::Rise, beats: 16, ..Ask::default() });
        assert_eq!(handover(&a, &b, Ask { style: Style::Own, ..Ask::default() }).unwrap().style, Style::Fade);
    }

    #[test]
    fn a_song_is_drawn() {
        let w = wave_of(&heard(&song(RATE, 100.0, 120.0, 2.0, &A_MINOR)));
        assert!(w.head.len() == 450 && w.tail.len() == 450 && (w.tail_at - 55.0).abs() < 0.01);
        assert!(w.head[..19].iter().all(|v| *v == 0) && w.head.iter().max() == Some(&255));
    }

    #[test]
    fn the_wheel() {
        assert_eq!(camelot(0), Some((8, true)));
        assert_eq!(camelot(7), Some((9, true)));
        assert_eq!(camelot(21), Some((8, false)));
        assert_eq!(camelot(16), Some((9, false)));
        assert!(keys_fit(0, 21) && keys_fit(0, 7) && keys_fit(0, 5) && !keys_fit(0, 6) && !keys_fit(-1, 0) && !keys_fit(7, 21));
    }
}
