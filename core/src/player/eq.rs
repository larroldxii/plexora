//! The equalizer: ten bands an octave apart (31 Hz to 16 kHz), each a peaking filter that boosts or
//! cuts by up to 12 dB, and a preamp. Run on the output's samples just before the volume, so it
//! shapes everything played here, whatever the song's own format (not casting, which plays
//! elsewhere).
//!
//! "Keep it from distorting" turns the whole thing down by as much as the biggest boost, so a boost
//! doesn't push loud songs past full scale; whatever still would is softly limited.

use serde::Deserialize;

/// The bands' centre frequencies (Hz).
pub const BANDS: [f32; 10] = [31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0];
/// How far a band (or the preamp) can go either way (dB).
pub const RANGE: f32 = 12.0;
/// Each band's width: an octave.
const Q: f64 = 1.41;

#[derive(Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub struct EqSettings {
    pub on: bool,
    /// Each band's boost or cut (dB), lowest first.
    pub bands: Vec<f32>,
    pub preamp: f32,
    /// Keep it from distorting.
    pub limit: bool,
}

impl EqSettings {
    /// Whether it changes anything at all.
    pub fn active(&self) -> bool {
        self.on && (self.preamp.abs() > 0.01 || self.bands.iter().any(|b| b.abs() > 0.01))
    }
}

/// One filter's coefficients (normalised: a0 = 1).
#[derive(Clone, Copy, Debug)]
struct Coefs {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
}

/// A peaking filter (the Audio EQ Cookbook's), `gain` dB at `freq` Hz.
fn peaking(freq: f32, gain: f32, rate: u32) -> Coefs {
    let a = 10f64.powf(gain as f64 / 40.0);
    let w0 = 2.0 * std::f64::consts::PI * freq as f64 / rate as f64;
    let alpha = w0.sin() / (2.0 * Q);
    let cos = w0.cos();
    let a0 = 1.0 + alpha / a;
    Coefs {
        b0: ((1.0 + alpha * a) / a0) as f32,
        b1: ((-2.0 * cos) / a0) as f32,
        b2: ((1.0 - alpha * a) / a0) as f32,
        a1: ((-2.0 * cos) / a0) as f32,
        a2: ((1.0 - alpha / a) / a0) as f32,
    }
}

/// The equalizer as it runs on the output: its filters, and each channel's memory of them.
pub struct Dsp {
    filters: Vec<Coefs>,
    /// Per channel, per filter: the two state values (transposed direct form II).
    state: Vec<Vec<[f32; 2]>>,
    gain: f32,
    limit: bool,
}

impl Dsp {
    /// The equalizer for these settings at this sample rate and channel count; None when it would
    /// change nothing.
    pub fn new(set: &EqSettings, rate: u32, channels: usize) -> Option<Dsp> {
        if !set.active() || rate == 0 {
            return None;
        }
        let nyquist = rate as f32 / 2.0;
        let bands: Vec<(f32, f32)> = BANDS
            .iter()
            .zip(set.bands.iter().chain(std::iter::repeat(&0.0)))
            .map(|(&f, &g)| (f, g.clamp(-RANGE, RANGE)))
            .filter(|&(f, g)| g.abs() > 0.01 && f < nyquist * 0.9)
            .collect();
        let filters: Vec<Coefs> = bands.iter().map(|&(f, g)| peaking(f, g, rate)).collect();
        let boost = bands.iter().map(|&(_, g)| g).fold(0.0f32, f32::max);
        let db = set.preamp.clamp(-RANGE, RANGE) - if set.limit { boost } else { 0.0 };
        let n = filters.len();
        Some(Dsp { filters, state: vec![vec![[0.0; 2]; n]; channels.max(1)], gain: 10f32.powf(db / 20.0), limit: set.limit })
    }

    /// The same equalizer with new settings, keeping where its filters were (no click when a
    /// band moves while music plays, unless bands come or go).
    pub fn retune(old: Option<Dsp>, set: &EqSettings, rate: u32, channels: usize) -> Option<Dsp> {
        let mut new = Dsp::new(set, rate, channels)?;
        if let Some(old) = old {
            if old.filters.len() == new.filters.len() && old.state.len() == new.state.len() {
                new.state = old.state;
            }
        }
        Some(new)
    }

    /// One sample of channel `ch`.
    #[inline]
    pub fn run(&mut self, ch: usize, x: f32) -> f32 {
        let Some(st) = self.state.get_mut(ch) else { return x };
        let mut v = x * self.gain;
        for (c, z) in self.filters.iter().zip(st.iter_mut()) {
            let y = c.b0 * v + z[0];
            z[0] = c.b1 * v - c.a1 * y + z[1];
            z[1] = c.b2 * v - c.a2 * y;
            v = y;
        }
        // Tiny values left ringing in the filters slow some processors down a lot: let them go.
        for z in st.iter_mut() {
            if z[0].abs() < 1e-20 {
                z[0] = 0.0;
            }
            if z[1].abs() < 1e-20 {
                z[1] = 0.0;
            }
        }
        if self.limit && v.abs() > 0.9 {
            // A soft knee from 0.9 to full scale, never past it.
            let s = v.signum();
            let over = v.abs() - 0.9;
            v = s * (0.9 + 0.1 * (over / (over + 0.1)));
        }
        v
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone_level(set: &EqSettings, freq: f32) -> f32 {
        let rate = 48_000;
        let mut d = Dsp::new(set, rate, 1).expect("active");
        let mut peak = 0.0f32;
        for i in 0..rate {
            let x = 0.25 * (2.0 * std::f32::consts::PI * freq * i as f32 / rate as f32).sin();
            let y = d.run(0, x);
            if i > rate / 2 {
                peak = peak.max(y.abs());
            }
        }
        20.0 * (peak / 0.25).log10()
    }

    #[test]
    fn a_band_boosts_its_own_frequency() {
        let mut bands = vec![0.0; 10];
        bands[5] = 6.0; // 1 kHz
        let set = EqSettings { on: true, bands, preamp: 0.0, limit: false };
        let at = tone_level(&set, 1000.0);
        assert!((at - 6.0).abs() < 0.5, "1 kHz: {at} dB");
        let far = tone_level(&set, 100.0);
        assert!(far.abs() < 0.5, "100 Hz: {far} dB");
    }

    #[test]
    fn keeping_from_distorting_takes_the_boost_back() {
        let mut bands = vec![0.0; 10];
        bands[5] = 6.0;
        let set = EqSettings { on: true, bands, preamp: 0.0, limit: true };
        assert!(tone_level(&set, 1000.0).abs() < 0.5);
        assert!((tone_level(&set, 100.0) + 6.0).abs() < 0.5);
    }

    #[test]
    fn flat_or_off_changes_nothing() {
        assert!(Dsp::new(&EqSettings { on: true, bands: vec![0.0; 10], preamp: 0.0, limit: true }, 48_000, 2).is_none());
        assert!(Dsp::new(&EqSettings { on: false, bands: vec![6.0; 10], preamp: 3.0, limit: false }, 48_000, 2).is_none());
    }
}
