//! Two songs mixed into each other (mix.rs says where): the first kept in time with the second,
//! and what's heard of each as the one takes over from the other.
//!
//! The Android app has the same in Kotlin (Blend.kt): change both together.

use std::f64::consts::{FRAC_PI_2, PI};

use crate::mix::{Curve, Curves, Handover, Style};

/// What's heard of a song at one moment.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Heard {
    pub gain: f64,
    /// How much of its bass, 0 to 1.
    pub bass: f64,
    /// How much of its highest notes, 0 to 1.
    pub treble: f64,
    /// Only what's above this many Hz (0: everything)...
    pub above: f64,
    /// ...and below this (0: everything).
    pub below: f64,
}

const WHOLE: Heard = Heard { gain: 1.0, bass: 1.0, treble: 1.0, above: 0.0, below: 0.0 };
/// What counts as bass, in Hz.
const BASS: f64 = 180.0;
const TREBLE: f64 = 3000.0;

/// 0 before `from`, 1 after `to`, smoothly in between.
fn ease(t: f64, from: f64, to: f64) -> f64 {
    let x = ((t - from) / (to - from)).clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

/// What's heard of the song ending and the one starting, `t` (0 to 1) of the way through. At the
/// start the first is whole, and at the end the second.
pub fn shape(style: Style, t: f64) -> (Heard, Heard) {
    let t = t.clamp(0.0, 1.0);
    let rising = |from: f64, to: f64| (((t - from) / (to - from)).clamp(0.0, 1.0) * FRAC_PI_2).sin();
    let falling = |from: f64, to: f64| (((t - from) / (to - from)).clamp(0.0, 1.0) * FRAC_PI_2).cos();
    match style {
        Style::Blend => {
            // (both at full loudness in the middle would stand out)
            let both = 1.0 - 0.18 * (PI * t).sin();
            let x = ease(t, 0.45, 0.55);
            (Heard { gain: falling(0.5, 1.0) * both, bass: 1.0 - x, ..WHOLE }, Heard { gain: rising(0.0, 0.5) * both, bass: x, ..WHOLE })
        }
        Style::Rise => (
            Heard { gain: falling(0.7, 1.0), above: 20.0 * 200f64.powf(t), ..WHOLE },
            Heard { gain: rising(0.0, 0.6), bass: ease(t, 0.35, 0.55), ..WHOLE },
        ),
        Style::Melt => (Heard { gain: falling(0.4, 1.0), below: 20_000.0 * 0.01f64.powf(t), ..WHOLE }, Heard { gain: rising(0.1, 0.9), bass: ease(t, 0.5, 0.75), ..WHOLE }),
        _ => (Heard { gain: falling(0.0, 1.0), ..WHOLE }, Heard { gain: rising(0.0, 1.0), ..WHOLE }),
    }
}

/// The same for a mix drawn by hand.
fn drawn(c: &Curves, t: f64) -> (Heard, Heard) {
    let at = t.clamp(0.0, 1.0) * 4.0;
    let i = (at as usize).min(3);
    let one = |c: &Curve| {
        let v = |k: usize| c[k][i] as f64 + (c[k][i + 1] - c[k][i]) as f64 * (at - i as f64);
        // (both all the time, wherever the line is, so that neither is heard coming on)
        let filtered = c[3].iter().any(|&x| x != 0.0);
        let f = v(3);
        Heard {
            gain: v(0),
            bass: v(1),
            treble: v(2),
            above: if filtered { 20.0 * 200f64.powf(f.max(0.0)) } else { 0.0 },
            below: if filtered { 20_000.0 * 0.01f64.powf((-f).max(0.0)) } else { 0.0 },
        }
    };
    (one(&c.a), one(&c.b))
}

fn heard(h: &Handover, t: f64) -> (Heard, Heard) {
    h.curves.map_or_else(|| shape(h.style, t), |c| drawn(&c, t))
}

/// A style as curves, to go on from by hand.
pub fn curves_of(style: Style) -> Curves {
    let at = |i: usize| shape(style, i as f64 / 4.0);
    let one = |f: &dyn Fn(usize) -> Heard| -> Curve {
        let line = |v: &dyn Fn(Heard) -> f64| std::array::from_fn(|i| v(f(i)) as f32);
        [
            line(&|h| h.gain),
            line(&|h| h.bass),
            line(&|h| h.treble),
            line(&|h| if h.above > 0.0 { (h.above / 20.0).log(200.0) } else if h.below > 0.0 { -(h.below / 20_000.0).log(0.01) } else { 0.0 }),
        ]
    };
    Curves { a: one(&|i| at(i).0), b: one(&|i| at(i).1) }.sound()
}

/// A filter that can be moved while it runs (Andrew Simper's state variable filter), for each channel.
#[derive(Clone, Copy, Default)]
struct Svf {
    a1: f64,
    a2: f64,
    a3: f64,
}

const K: f64 = std::f64::consts::SQRT_2;

impl Svf {
    fn at(hz: f64, rate: f64) -> Svf {
        let g = (PI * (hz / rate).min(0.49)).tan();
        let a1 = 1.0 / (1.0 + g * (g + K));
        Svf { a1, a2: g * a1, a3: g * g * a1 }
    }

    /// (what's below, what's above)
    fn run(&self, z: &mut [f64; 2], x: f64) -> (f64, f64) {
        let v3 = x - z[1];
        let v1 = self.a1 * z[0] + self.a2 * v3;
        let v2 = z[1] + self.a2 * z[0] + self.a3 * v3;
        z[0] = 2.0 * v1 - z[0];
        z[1] = 2.0 * v2 - z[1];
        (v2, x - K * v1 - v2)
    }
}

/// How much of a filter is heard, by how far it's from letting everything through: it comes on, and
/// goes off, without a jump.
fn edge(far: f64) -> f64 {
    (far.ln() / 0.25).clamp(0.0, 1.0)
}

/// One song's filters and volume.
struct Strip {
    rate: f64,
    bass: Svf,
    treble: Svf,
    above: Svf,
    below: Svf,
    now: Heard,
    z: Vec<[[f64; 2]; 4]>,
}

impl Strip {
    fn new(rate: u32, ch: usize) -> Strip {
        let r = rate as f64;
        Strip { rate: r, bass: Svf::at(BASS, r), treble: Svf::at(TREBLE, r), above: Svf::default(), below: Svf::default(), now: WHOLE, z: vec![[[0.0; 2]; 4]; ch] }
    }

    fn set(&mut self, h: Heard) {
        if h.above > 0.0 {
            self.above = Svf::at(h.above, self.rate);
        }
        if h.below > 0.0 {
            self.below = Svf::at(h.below, self.rate);
        }
        self.now = h;
    }

    fn run(&mut self, c: usize, x: f32, gain: f64) -> f64 {
        let z = &mut self.z[c];
        let mut y = x as f64;
        // (always run, so that it's ready when it's needed)
        let high = self.bass.run(&mut z[0], y).1;
        y = self.now.bass * y + (1.0 - self.now.bass) * high;
        let low = self.treble.run(&mut z[3], y).0;
        y = self.now.treble * y + (1.0 - self.now.treble) * low;
        if self.now.above > 0.0 {
            y += edge(self.now.above / 20.0) * (self.above.run(&mut z[1], y).1 - y);
        }
        if self.now.below > 0.0 {
            y += edge(20_000.0 / self.now.below) * (self.below.run(&mut z[2], y).0 - y);
        }
        y * gain
    }
}

/// Plays sound faster or slower without changing its pitch: short pieces of it, overlapping, each
/// taken from where it goes on best from the one before (WSOLA).
pub struct Stretch {
    speed: f64,
    ch: usize,
    /// Half a piece: how far apart they start.
    hop: usize,
    /// How far around its place a piece is looked for.
    seek: usize,
    input: Vec<f32>,
    /// Frames of the song before `input`.
    dropped: usize,
    /// Pieces made so far, and where the last one was taken from.
    pieces: usize,
    last: usize,
    ended: bool,
}

impl Stretch {
    pub fn new(rate: u32, ch: usize, speed: f64) -> Stretch {
        let hop = rate as usize / 40;
        Stretch { speed, ch, hop, seek: hop / 2, input: Vec::new(), dropped: 0, pieces: 0, last: 0, ended: false }
    }

    fn plain(&self) -> bool {
        (self.speed - 1.0).abs() < 1e-4
    }

    /// Takes in more of the song and adds what's ready to `out`.
    pub fn feed(&mut self, x: &[f32], out: &mut Vec<f32>) {
        if self.plain() {
            out.extend_from_slice(x);
            return;
        }
        self.input.extend_from_slice(x);
        while self.piece(out) {}
    }

    /// There's no more of the song: silence from here on.
    pub fn end(&mut self, out: &mut Vec<f32>) {
        if !self.ended && !self.plain() {
            self.input.extend(std::iter::repeat_n(0.0, (3 * self.hop + 2 * self.seek) * self.ch));
            while self.piece(out) {}
        }
        self.ended = true;
    }

    fn piece(&mut self, out: &mut Vec<f32>) -> bool {
        let (ch, hop) = (self.ch, self.hop);
        let have = self.dropped + self.input.len() / ch;
        let want = (self.pieces as f64 * hop as f64 * self.speed) as usize;
        if want + self.seek + 2 * hop > have {
            return false;
        }
        let base = self.dropped;
        let x = |f: usize, c: usize| self.input[(f - base) * ch + c];
        if self.pieces == 0 {
            // The first half of the first piece is the song itself.
            for f in 0..hop {
                out.extend((0..ch).map(|c| x(f, c)));
            }
            self.pieces = 1;
            self.last = 0;
            return true;
        }
        // Where it goes on most like the last piece would have.
        let next = self.last + hop;
        let mono = |f: usize| (0..ch).map(|c| x(f, c)).sum::<f32>();
        let like: Vec<f32> = (0..hop).step_by(4).map(|i| mono(next + i)).collect();
        let score = |from: usize| -> f32 {
            let (mut dot, mut power) = (0.0, 1e-9);
            for (i, l) in like.iter().enumerate() {
                let v = mono(from + i * 4);
                dot += l * v;
                power += v * v;
            }
            dot / power.sqrt()
        };
        let low = want.saturating_sub(self.seek).max(base);
        let high = want + self.seek;
        let mut best = (f32::MIN, want);
        let mut look = |from: usize, to: usize, step: usize| {
            for p in (from..=to).step_by(step) {
                let s = score(p);
                if s > best.0 {
                    best = (s, p);
                }
            }
            best.1
        };
        let about = look(low, high, 8);
        let from = look(about.saturating_sub(7).max(low), (about + 7).min(high), 1);
        for i in 0..hop {
            let w = (0.5 - 0.5 * (PI * (i as f64 + 0.5) / hop as f64).cos()) as f32;
            for c in 0..ch {
                out.push(x(next + i, c) * (1.0 - w) + x(from + i, c) * w);
            }
        }
        self.last = from;
        self.pieces += 1;
        // Nothing before the next piece's place, or the last one's end, is needed again.
        let keep = (self.last + hop).min(((self.pieces as f64 * hop as f64 * self.speed) as usize).saturating_sub(self.seek));
        if keep > base + 8 * hop {
            self.input.drain(..(keep - base) * ch);
            self.dropped = keep;
        }
        true
    }
}

/// A mix under way.
pub struct Blend {
    how: Handover,
    ch: usize,
    /// How many frames it takes, and how many have been.
    pub len: u64,
    pub done: u64,
    stretch: Stretch,
    ready: Vec<f32>,
    used: usize,
    out: Strip,
    into: Strip,
    /// Volumes glide from one setting of the filters to the next.
    gains: (f64, f64),
}

/// The filters move this often, in frames.
const STEP: u64 = 32;

impl Blend {
    pub fn new(h: &Handover, rate: u32, ch: usize) -> Blend {
        Blend {
            how: *h,
            ch,
            len: ((h.secs * rate as f64) as u64).max(1),
            done: 0,
            stretch: Stretch::new(rate, ch, h.rate),
            ready: Vec::new(),
            used: 0,
            out: Strip::new(rate, ch),
            into: Strip::new(rate, ch),
            gains: { let (a, b) = heard(h, 0.0); (a.gain, b.gain) },
        }
    }

    pub fn over(&self) -> bool {
        self.done >= self.len
    }

    /// How many more frames of the song ending are needed for the next `n`.
    pub fn short_of(&self, n: usize) -> bool {
        !self.stretch.ended && (self.ready.len() - self.used) / self.ch < n
    }

    pub fn feed(&mut self, x: &[f32]) {
        if self.used > 0 {
            self.ready.drain(..self.used);
            self.used = 0;
        }
        self.stretch.feed(x, &mut self.ready);
    }

    pub fn end(&mut self) {
        self.stretch.end(&mut self.ready);
    }

    /// Mixes the song ending into `b`, the one starting.
    pub fn run(&mut self, b: &mut [f32]) {
        for f in b.chunks_exact_mut(self.ch) {
            if self.over() {
                return;
            }
            let i = self.done % STEP;
            if i == 0 {
                self.gains = (self.out.now.gain, self.into.now.gain);
                if self.done == 0 {
                    let (o, n) = heard(&self.how, 0.0);
                    self.gains = (o.gain, n.gain);
                }
                let (o, n) = heard(&self.how, (self.done + STEP) as f64 / self.len as f64);
                self.out.set(o);
                self.into.set(n);
            }
            let part = (i + 1) as f64 / STEP as f64;
            let ga = self.gains.0 + (self.out.now.gain - self.gains.0) * part;
            let gb = self.gains.1 + (self.into.now.gain - self.gains.1) * part;
            for (c, y) in f.iter_mut().enumerate() {
                let a = self.ready.get(self.used + c).copied().unwrap_or(0.0);
                *y = (self.out.run(c, a, ga) + self.into.run(c, *y, gb)) as f32;
            }
            self.used = (self.used + self.ch).min(self.ready.len());
            self.done += 1;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const STYLES: [Style; 5] = [Style::Blend, Style::Fade, Style::Rise, Style::Melt, Style::Cut];

    #[test]
    fn each_style_goes_from_the_one_song_to_the_other() {
        for s in STYLES {
            let (a, b) = shape(s, 0.0);
            assert!(a.gain > 0.999 && a.bass == 1.0 && a.above <= 20.0 && (a.below == 0.0 || a.below >= 20_000.0) && b.gain < 1e-6, "{s:?} {a:?} {b:?}");
            let (a, b) = shape(s, 1.0);
            assert!(a.gain < 1e-6 && (b.gain - 1.0).abs() < 1e-6 && b.bass == 1.0 && b.above == 0.0 && b.below == 0.0, "{s:?} {a:?} {b:?}");
            // Never a hole: one of them is always well heard, and never two basses.
            for i in 0..=100 {
                let (a, b) = shape(s, i as f64 / 100.0);
                assert!(a.gain.max(b.gain) > 0.65, "{s:?} at {i}: {a:?} {b:?}");
                if s == Style::Blend {
                    assert!(a.bass + b.bass < 1.001);
                }
            }
        }
    }

    fn sine(hz: f64, n: usize, rate: f64) -> Vec<f32> {
        (0..n).map(|i| (std::f64::consts::TAU * hz * i as f64 / rate).sin() as f32 * 0.5).collect()
    }

    /// How often it goes up through zero, a second.
    fn pitch(x: &[f32], rate: f64) -> f64 {
        x.windows(2).filter(|w| w[0] < 0.0 && w[1] >= 0.0).count() as f64 * rate / x.len() as f64
    }

    #[test]
    fn stretching_changes_the_tempo_but_not_the_pitch() {
        for speed in [0.95, 1.0, 1.05] {
            let x = sine(440.0, 5 * 44_100, 44_100.0);
            let mut s = Stretch::new(44_100, 1, speed);
            let mut out = Vec::new();
            for c in x.chunks(1000) {
                s.feed(c, &mut out);
            }
            let secs = out.len() as f64 / 44_100.0;
            assert!((secs - 5.0 / speed).abs() < 0.1, "{speed}: {secs}");
            assert!((pitch(&out, 44_100.0) - 440.0).abs() < 2.0, "{speed}: {}", pitch(&out, 44_100.0));
            let peak = out.iter().fold(0.0f32, |a, x| a.max(x.abs()));
            let step = out.windows(2).fold(0.0f32, |a, w| a.max((w[1] - w[0]).abs()));
            assert!(peak < 0.52 && step < 0.05, "{speed}: clicks ({peak}, {step})");
        }
    }

    #[test]
    fn stretched_clicks_stay_in_time() {
        // A click every half second, played 4% faster: one every 0.4808 s.
        let mut x = vec![0.0f32; 44_100 * 10];
        for i in (0..x.len()).step_by(22_050) {
            for k in 0..200 {
                x[i + k] = (k as f32 * 0.3).sin() * (1.0 - k as f32 / 200.0);
            }
        }
        let mut s = Stretch::new(44_100, 1, 1.04);
        let mut out = Vec::new();
        s.feed(&x, &mut out);
        for n in 1..18 {
            let want = (n as f64 * 22_050.0 / 1.04) as usize;
            let near = &out[want - 1200..want + 1200];
            let at = near.iter().position(|v| v.abs() > 0.2).unwrap_or(9999) as i64 - 1200;
            assert!(at.abs() < 800, "click {n} is {at} frames off");
        }
    }

    #[test]
    fn a_style_can_be_gone_on_from_by_hand() {
        let r = curves_of(Style::Rise);
        assert!(r.a[0][0] == 1.0 && r.a[0][4] == 0.0 && (r.a[3][2] - 0.5).abs() < 1e-6 && r.b[1][0] == 0.0 && r.b[1][2] > 0.5, "{r:?}");
        let m = curves_of(Style::Melt);
        assert!((m.a[3][4] + 1.0).abs() < 1e-6 && m.b[3] == [0.0; 5], "{m:?}");
        // The same filter as the style's own.
        let (d, s) = (drawn(&r, 0.5).0, shape(Style::Rise, 0.5).0);
        assert!((d.above - s.above).abs() < 0.1 && d.gain == s.gain, "{d:?} {s:?}");
    }

    #[test]
    fn a_mix_starts_and_ends_without_a_jump() {
        let wild = Curves { a: [[1.0, 0.3, 1.0, 0.8, 0.0], [1.0, 0.0, 1.0, 0.0, 0.0], [1.0, 0.0, 0.0, 1.0, 1.0], [0.0, 1.0, -1.0, 0.0, 0.5]], b: [[0.0, 1.0, 0.2, 1.0, 1.0], [0.0, 0.0, 1.0, 0.0, 1.0], [0.0, 1.0, 1.0, 0.0, 1.0], [-1.0, 0.0, 1.0, 0.5, 0.0]] };
        for style in STYLES.into_iter().chain([Style::Own]) {
            let h = Handover { style, beat: 0.5, most: 40.0, curves: (style == Style::Own).then_some(wild), out_at: 0.0, in_at: 0.0, secs: if style == Style::Cut { 0.03 } else { 2.0 }, rate: 0.98 };
            let mut m = Blend::new(&h, 44_100, 1);
            let a = sine(300.0, 4 * 44_100, 44_100.0);
            // (where the first left off and where the second goes on)
            let b = sine(300.0, m.len as usize, 44_100.0);
            m.feed(&a);
            let mut out = b.clone();
            for c in out.chunks_mut(777) {
                m.run(c);
            }
            assert!(m.over());
            assert!((out[0] - a[0]).abs() < 0.03, "{style:?}");
            let n = out.len() - 1;
            assert!((out[n] - b[n]).abs() < 0.02, "{style:?}: {} and {}", out[n], b[n]);
            let step = out.windows(2).fold(0.0f32, |x, w| x.max((w[1] - w[0]).abs()));
            assert!(step < 0.08, "{style:?} jumps by {step}");
        }
    }
}
