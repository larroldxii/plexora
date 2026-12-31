//! The sound card side: a WASAPI stream (through cpal) that plays what the mixer has queued,
//! applies the volume, fades in and out over a few milliseconds on play/pause (no clicks), and
//! keeps the last few thousand samples for the visualizers.
//!
//! The stream uses the output's own format (its mixer's sample rate and channel count), with the
//! channels passed straight to the speakers, so a 5.1 or 7.1 output gets real surround.

use std::collections::VecDeque;
use std::sync::{Arc, Mutex, MutexGuard};

use anyhow::{anyhow, Context, Result};
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, SampleFormat, SizedSample};
use serde::Serialize;

/// Samples kept for the visualizers (the analyser's window).
pub const VIZ_LEN: usize = 4096;

/// The name of the tests' pretend sound card.
#[cfg(test)]
pub const TEST: &str = "test";

pub struct Shared {
    /// Interleaved samples waiting to be played.
    pub buf: VecDeque<f32>,
    pub channels: usize,
    pub rate: u32,
    /// Play or pause (the stream fades to silence and stops taking samples).
    pub playing: bool,
    gate: f32,
    pub volume: f32,
    vol: f32,
    /// Frames handed to the sound card so far, and frames queued so far.
    pub played: u64,
    pub pushed: u64,
    /// The most recent samples played (mono), a ring starting at `viz_pos`.
    pub viz: Vec<f32>,
    pub viz_pos: usize,
    /// The device went away or failed.
    pub failed: Option<String>,
    /// The equalizer, when it's on and changes anything.
    pub eq: Option<super::eq::Dsp>,
    /// How many seconds the sound card is behind: what it has been given but not played yet.
    pub lag: f64,
}

impl Shared {
    fn new(channels: usize, rate: u32, volume: f32) -> Shared {
        Shared {
            buf: VecDeque::with_capacity(rate as usize * channels),
            channels,
            rate,
            playing: false,
            gate: 0.0,
            volume,
            vol: volume,
            played: 0,
            pushed: 0,
            viz: vec![0.0; VIZ_LEN],
            viz_pos: 0,
            failed: None,
            eq: None,
            lag: 0.0,
        }
    }
    pub fn queued(&self) -> u64 {
        self.pushed.saturating_sub(self.played)
    }
    /// How many seconds a sample queued now takes to be heard.
    pub fn delay(&self) -> f64 {
        self.queued() as f64 / self.rate.max(1) as f64 + self.lag
    }
    /// Drops everything queued (a seek or a new song).
    pub fn flush(&mut self) {
        self.buf.clear();
        self.pushed = self.played;
    }
}

pub fn lock(s: &Mutex<Shared>) -> MutexGuard<'_, Shared> {
    s.lock().unwrap_or_else(|e| e.into_inner())
}

#[derive(Serialize, Clone, Debug)]
pub struct OutputInfo {
    pub name: String,
    pub channels: u16,
    pub rate: u32,
    pub default: bool,
}

pub struct Output {
    /// (None: the tests' pretend sound card)
    stream: Option<cpal::Stream>,
    pub shared: Arc<Mutex<Shared>>,
    pub name: String,
    pub channels: usize,
    pub rate: u32,
    /// How many bits of each sample it takes: 16, 24 (what 32-bit floats hold) or 32.
    pub bits: u16,
    running: bool,
}

/// The name of Windows' default output, if there is one.
pub fn default_name() -> Option<String> {
    cpal::default_host().default_output_device().and_then(|d| d.name().ok())
}

/// Every output, with its format.
pub fn list() -> Vec<OutputInfo> {
    let host = cpal::default_host();
    let def = default_name();
    let mut v = Vec::new();
    if let Ok(devs) = host.output_devices() {
        for d in devs {
            let Ok(name) = d.name() else { continue };
            let (channels, rate) = d.default_output_config().map(|c| (c.channels(), c.sample_rate().0)).unwrap_or((0, 0));
            v.push(OutputInfo { default: def.as_deref() == Some(name.as_str()), name, channels, rate });
        }
    }
    v
}

fn fill<T: SizedSample + FromSample<f32>>(data: &mut [T], shared: &Mutex<Shared>) {
    let mut guard = lock(shared);
    let s = &mut *guard;
    let ch = s.channels.max(1);
    let frames = data.len() / ch;
    // About 12 ms to fade in or out.
    let step = 1.0 / (s.rate as f32 * 0.012);
    for f in 0..frames {
        let frame = &mut data[f * ch..(f + 1) * ch];
        let target = if s.playing { 1.0 } else { 0.0 };
        if s.gate < target {
            s.gate = (s.gate + step).min(1.0);
        } else if s.gate > target {
            s.gate = (s.gate - step).max(0.0);
        }
        if s.gate <= 0.0 || s.buf.len() < ch {
            frame.iter_mut().for_each(|x| *x = T::EQUILIBRIUM);
            s.viz[s.viz_pos] = 0.0;
            s.viz_pos = (s.viz_pos + 1) % VIZ_LEN;
            continue;
        }
        // Volume changes glide over a few milliseconds.
        s.vol += (s.volume - s.vol) * 0.002;
        let g = s.vol * s.gate * s.gate;
        let mut mono = 0.0;
        for (c, x) in frame.iter_mut().enumerate() {
            let mut v = s.buf.pop_front().unwrap_or(0.0);
            if let Some(eq) = s.eq.as_mut() {
                v = eq.run(c, v);
            }
            if c < 2 {
                mono += v;
            }
            *x = T::from_sample(v * g);
        }
        s.viz[s.viz_pos] = if ch >= 2 { mono * 0.5 } else { mono };
        s.viz_pos = (s.viz_pos + 1) % VIZ_LEN;
        s.played += 1;
    }
}

fn build<T: SizedSample + FromSample<f32>>(
    device: &cpal::Device,
    config: &cpal::StreamConfig,
    shared: Arc<Mutex<Shared>>,
) -> Result<cpal::Stream> {
    let sh = shared.clone();
    let stream = device.build_output_stream(
        config,
        move |data: &mut [T], info: &cpal::OutputCallbackInfo| {
            fill(data, &sh);
            let at = info.timestamp();
            if let Some(d) = at.playback.duration_since(&at.callback) {
                lock(&sh).lag = d.as_secs_f64();
            }
        },
        move |e| {
            lock(&shared).failed = Some(e.to_string());
        },
        None,
    )?;
    Ok(stream)
}

impl Output {
    /// Opens the output called `name` (or Windows' default when it's None or gone).
    pub fn open(name: Option<&str>, volume: f32) -> Result<Output> {
        #[cfg(test)]
        if name == Some(TEST) {
            return Ok(Output::pretend(volume));
        }
        let host = cpal::default_host();
        let device = name
            .and_then(|n| host.output_devices().ok()?.find(|d| d.name().ok().as_deref() == Some(n)))
            .or_else(|| host.default_output_device())
            .context("No audio output found. Is a sound device connected and enabled?")?;
        let dev_name = device.name().unwrap_or_else(|_| "Audio output".into());
        let supported = device
            .default_output_config()
            .with_context(|| format!("Can't use {dev_name}"))?;
        let format = supported.sample_format();
        let bits = match format {
            SampleFormat::I16 | SampleFormat::U16 => 16,
            SampleFormat::F32 => 24,
            _ => 32,
        };
        let config: cpal::StreamConfig = supported.config();
        let channels = config.channels as usize;
        let rate = config.sample_rate.0;
        let shared = Arc::new(Mutex::new(Shared::new(channels, rate, volume)));
        let stream = match format {
            SampleFormat::F32 => build::<f32>(&device, &config, shared.clone()),
            SampleFormat::I16 => build::<i16>(&device, &config, shared.clone()),
            SampleFormat::I32 => build::<i32>(&device, &config, shared.clone()),
            SampleFormat::U16 => build::<u16>(&device, &config, shared.clone()),
            SampleFormat::F64 => build::<f64>(&device, &config, shared.clone()),
            other => Err(anyhow!("{dev_name} uses a sample format ({other}) Plexora can't send")),
        }
        .with_context(|| format!("Can't open {dev_name}"))?;
        stream.play().with_context(|| format!("Can't start {dev_name}"))?;
        Ok(Output { stream: Some(stream), shared, name: dev_name, channels, rate, bits, running: true })
    }

    /// Takes what's queued as a sound card would, ten times as fast.
    #[cfg(test)]
    fn pretend(volume: f32) -> Output {
        let shared = Arc::new(Mutex::new(Shared::new(2, 44_100, volume)));
        let card = Arc::downgrade(&shared);
        std::thread::spawn(move || {
            let mut data = vec![0.0f32; 882 * 2];
            while let Some(s) = card.upgrade() {
                fill(&mut data, &s);
                drop(s);
                std::thread::sleep(std::time::Duration::from_millis(2));
            }
        });
        Output { stream: None, shared, name: TEST.into(), channels: 2, rate: 44_100, bits: 16, running: true }
    }

    pub fn lock(&self) -> MutexGuard<'_, Shared> {
        lock(&self.shared)
    }

    /// Keeps the device busy only while there's something to play (an open stream would keep
    /// Windows from sleeping).
    pub fn set_running(&mut self, on: bool) {
        if on == self.running {
            return;
        }
        let ok = self.stream.as_ref().map_or(true, |s| if on { s.play().is_ok() } else { s.pause().is_ok() });
        if ok {
            self.running = on;
        }
    }

    pub fn running(&self) -> bool {
        self.running
    }
}
