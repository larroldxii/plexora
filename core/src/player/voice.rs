//! One song being decoded: symphonia reads the file, the channels are routed to the output's
//! speakers (5.1 and 7.1 go to their own speakers; surround is folded down for stereo outputs),
//! and the sample rate is converted to the output's when they differ.

use anyhow::{bail, Context, Result};
use rubato::{FftFixedInOut, Resampler};
use super::source::Feed;
use symphonia::core::audio::{Channels, SampleBuffer, SignalSpec};
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream, MediaSourceStreamOptions};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::{Time, TimeBase};

/// A speaker position.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Pos {
    FL,
    FR,
    FC,
    Lfe,
    BL,
    BR,
    Flc,
    Frc,
    BC,
    SL,
    SR,
    Other,
}

fn pos_of(c: Channels) -> Pos {
    match c {
        Channels::FRONT_LEFT => Pos::FL,
        Channels::FRONT_RIGHT => Pos::FR,
        Channels::FRONT_CENTRE => Pos::FC,
        Channels::LFE1 | Channels::LFE2 => Pos::Lfe,
        Channels::REAR_LEFT => Pos::BL,
        Channels::REAR_RIGHT => Pos::BR,
        Channels::FRONT_LEFT_CENTRE => Pos::Flc,
        Channels::FRONT_RIGHT_CENTRE => Pos::Frc,
        Channels::REAR_CENTRE => Pos::BC,
        Channels::SIDE_LEFT => Pos::SL,
        Channels::SIDE_RIGHT => Pos::SR,
        _ => Pos::Other,
    }
}

/// The usual layout for a channel count (WAVE/FLAC order), for files that don't say.
pub fn default_layout(n: usize) -> Vec<Pos> {
    use Pos::*;
    match n {
        1 => vec![FC],
        2 => vec![FL, FR],
        3 => vec![FL, FR, FC],
        4 => vec![FL, FR, BL, BR],
        5 => vec![FL, FR, FC, BL, BR],
        6 => vec![FL, FR, FC, Lfe, BL, BR],
        7 => vec![FL, FR, FC, Lfe, BC, SL, SR],
        8 => vec![FL, FR, FC, Lfe, BL, BR, SL, SR],
        _ => {
            let mut v = vec![FL, FR, FC, Lfe, BL, BR, SL, SR];
            v.resize(n, Other);
            v.truncate(n);
            v
        }
    }
}

/// The speakers of an output with `n` channels, in Windows' order (a 5.1 output's surround pair
/// is "back" or "side" depending on the driver; either way it's the 5th and 6th channel).
pub fn device_layout(n: usize) -> Vec<Pos> {
    default_layout(n)
}

/// Where one source channel goes on the output: (output channel, gain) pairs.
fn route(p: Pos, mono_source: bool, outs: &[Pos]) -> Vec<(usize, f32)> {
    use Pos::*;
    const H: f32 = std::f32::consts::FRAC_1_SQRT_2;
    let at = |q: Pos| outs.iter().position(|&o| o == q);
    let pair = |a: Pos, b: Pos, g: f32| -> Option<Vec<(usize, f32)>> { Some(vec![(at(a)?, g), (at(b)?, g)]) };
    // A mono output takes everything (but the subwoofer channel), evenly.
    if outs.len() == 1 {
        return if p == Lfe { vec![] } else { vec![(0, if mono_source || p == FC { 1.0 } else { 0.5 })] };
    }
    // Mono plays on both front speakers at full level, as a browser would.
    if mono_source {
        return pair(FL, FR, 1.0).unwrap_or_else(|| vec![(0, 1.0)]);
    }
    if let Some(o) = at(p) {
        return vec![(o, 1.0)];
    }
    let alt = match p {
        // The subwoofer channel is only for a subwoofer.
        Lfe => return vec![],
        FC => pair(FL, FR, H),
        BL => at(SL).map(|o| vec![(o, 1.0)]),
        BR => at(SR).map(|o| vec![(o, 1.0)]),
        SL => at(BL).map(|o| vec![(o, 1.0)]),
        SR => at(BR).map(|o| vec![(o, 1.0)]),
        BC => pair(BL, BR, H).or_else(|| pair(SL, SR, H)),
        Flc => at(FL).map(|o| vec![(o, 1.0)]),
        Frc => at(FR).map(|o| vec![(o, 1.0)]),
        _ => None,
    };
    if let Some(v) = alt {
        return v;
    }
    // Anything else with no speaker of its own folds into the front pair.
    match p {
        BL | SL => at(FL).map(|o| vec![(o, H)]).unwrap_or_default(),
        BR | SR => at(FR).map(|o| vec![(o, H)]).unwrap_or_default(),
        BC => pair(FL, FR, 0.5).unwrap_or_default(),
        _ => pair(FL, FR, 0.5).unwrap_or_default(),
    }
}

/// The routing as a matrix: `m[o * ins.len() + i]` is how much of source channel i goes to output o.
pub fn mix_matrix(ins: &[Pos], outs: &[Pos]) -> Vec<f32> {
    let n_in = ins.len();
    let mut m = vec![0.0f32; outs.len() * n_in];
    let mono = n_in == 1;
    for (i, &p) in ins.iter().enumerate() {
        for (o, g) in route(p, mono, outs) {
            m[o * n_in + i] += g;
        }
    }
    m
}

/// Sample-rate conversion that keeps a song's exact length: the converter's start-up delay is
/// trimmed and its tail flushed, so songs still join without a gap.
struct Rs {
    r: FftFixedInOut<f32>,
    chunk_in: usize,
    inbuf: Vec<Vec<f32>>,
    outbuf: Vec<Vec<f32>>,
    delay_left: usize,
    in_total: u64,
    out_total: u64,
    in_rate: u64,
    out_rate: u64,
    /// Frames of the previous song still inside, when it was handed over from that song.
    carry: u64,
}

impl Rs {
    fn new(in_rate: u32, out_rate: u32, channels: usize) -> Result<Rs> {
        let r = FftFixedInOut::<f32>::new(in_rate as usize, out_rate as usize, 1024, channels)
            .map_err(|e| anyhow::anyhow!("Can't convert {in_rate} Hz to {out_rate} Hz: {e}"))?;
        let chunk_in = r.input_frames_next();
        let outbuf = r.output_buffer_allocate(true);
        let delay_left = r.output_delay();
        Ok(Rs {
            r,
            chunk_in,
            inbuf: vec![Vec::with_capacity(chunk_in * 2); channels],
            outbuf,
            delay_left,
            in_total: 0,
            out_total: 0,
            in_rate: in_rate as u64,
            out_rate: out_rate as u64,
            carry: 0,
        })
    }

    fn reset(&mut self) {
        self.r.reset();
        self.inbuf.iter_mut().for_each(Vec::clear);
        self.delay_left = self.r.output_delay();
        self.in_total = 0;
        self.out_total = 0;
        self.carry = 0;
    }

    /// How many frames this song should come to in all.
    fn target(&self) -> u64 {
        self.carry + (self.in_total * self.out_rate + self.in_rate / 2) / self.in_rate
    }

    /// Hands the converter on to the next song (same rate and channels) without flushing it: the
    /// end of this song still inside comes out at the start of the next, so the join is seamless.
    fn hand_over(mut self) -> Rs {
        self.carry = self.target().saturating_sub(self.out_total);
        self.in_total = 0;
        self.out_total = 0;
        self.delay_left = 0;
        self
    }

    fn run_chunk(&mut self, out: &mut [Vec<f32>]) {
        let Ok((_, n)) = self.r.process_into_buffer(&self.inbuf, &mut self.outbuf, None) else {
            self.inbuf.iter_mut().for_each(Vec::clear);
            return;
        };
        for ch in self.inbuf.iter_mut() {
            ch.drain(..self.chunk_in.min(ch.len()));
        }
        let skip = self.delay_left.min(n);
        self.delay_left -= skip;
        for (o, b) in out.iter_mut().zip(&self.outbuf) {
            o.extend_from_slice(&b[skip..n]);
        }
        self.out_total += (n - skip) as u64;
    }

    /// Adds `input` (one Vec per channel) and appends whatever is ready to `out`.
    fn push(&mut self, input: &[Vec<f32>], out: &mut [Vec<f32>]) {
        let frames = input.first().map_or(0, Vec::len);
        for (b, i) in self.inbuf.iter_mut().zip(input) {
            b.extend_from_slice(i);
        }
        self.in_total += frames as u64;
        while self.inbuf[0].len() >= self.chunk_in {
            self.run_chunk(out);
        }
    }

    /// The end of the song: flushes the rest, to exactly the converted length.
    fn finish(&mut self, out: &mut [Vec<f32>]) {
        let target = self.target();
        let before: Vec<usize> = out.iter().map(Vec::len).collect();
        let mut guard = 0;
        while self.out_total < target && guard < 64 {
            for b in self.inbuf.iter_mut() {
                b.resize(self.chunk_in, 0.0);
            }
            self.run_chunk(out);
            guard += 1;
        }
        if self.out_total > target {
            let excess = (self.out_total - target) as usize;
            for (o, b) in out.iter_mut().zip(before) {
                let keep = o.len().saturating_sub(excess).max(b);
                o.truncate(keep);
            }
            self.out_total = target;
        }
    }
}

pub struct Voice {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    time_base: Option<TimeBase>,
    /// The file's sample rate.
    pub in_rate: u32,
    out_rate: u32,
    out_ch: usize,
    in_ch: usize,
    matrix: Vec<f32>,
    rs: Option<Rs>,
    sbuf: Option<SampleBuffer<f32>>,
    planar: Vec<Vec<f32>>,
    converted: Vec<Vec<f32>>,
    pending: Vec<f32>,
    pend_off: usize,
    skip_to_ts: Option<u64>,
    eof: bool,
    /// At the end, keep the converter's last few milliseconds for the next song (set when it
    /// follows gaplessly at the same rate) instead of flushing them.
    pub hold_tail: bool,
    tail_held: bool,
    /// A converter handed over by the previous song.
    chained: Option<Rs>,
    /// Output frames into the song so far (counting from its start, including any seek).
    pub pos: u64,
    /// The song's length in output frames, when the file says.
    pub len: Option<u64>,
    /// Set when decoding stopped on an error rather than at the end.
    pub failed: Option<String>,
    /// e.g. "FLAC 24/96 5.1"
    pub desc: String,
    /// The file's channel count.
    pub channels: usize,
    /// Its bit depth; 0 when it has none (MP3 and the like).
    pub bits: u32,
    /// "FLAC", "MP3"…
    pub codec: String,
    /// Where it comes from, when that's the server.
    pub feed: Option<Feed>,
}

fn codec_name(params: &symphonia::core::codecs::CodecParameters) -> String {
    let short = symphonia::default::get_codecs().get_codec(params.codec).map(|d| d.short_name).unwrap_or("audio");
    match short {
        s if s.starts_with("pcm") => "PCM".into(),
        "vorbis" => "Vorbis".into(),
        "alac" => "ALAC".into(),
        s => s.to_uppercase(),
    }
}

pub fn layout_name(n: usize) -> String {
    match n {
        0 | 2 => String::new(),
        1 => "mono".into(),
        3 => "2.1".into(),
        4 => "4.0".into(),
        5 => "5.0".into(),
        6 => "5.1".into(),
        7 => "6.1".into(),
        8 => "7.1".into(),
        n => format!("{n} ch"),
    }
}

impl Voice {
    /// Opens a song. `ext` helps the format guess (e.g. "flac"). With `seek_to` the decoder
    /// starts there; `starts_at` says where in the song the stream itself begins (a conversion
    /// started part-way through).
    pub fn open(
        source: Box<dyn MediaSource>,
        ext: &str,
        seek_to: f64,
        starts_at: f64,
        out_rate: u32,
        out_ch: usize,
    ) -> Result<Voice> {
        let mut hint = Hint::new();
        if !ext.is_empty() {
            hint.with_extension(ext);
        }
        let mss = MediaSourceStream::new(source, MediaSourceStreamOptions::default());
        let fmt_opts = FormatOptions { enable_gapless: true, ..Default::default() };
        let probed = symphonia::default::get_probe()
            .format(&hint, mss, &fmt_opts, &MetadataOptions::default())
            .context("This file's format can't be played")?;
        let format = probed.format;
        let track = format
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .context("No audio in this file")?;
        let params = track.codec_params.clone();
        let track_id = track.id;
        let decoder = symphonia::default::get_codecs()
            .make(&params, &DecoderOptions::default())
            .context("This file's audio codec can't be played")?;
        let in_rate = params.sample_rate.unwrap_or(44_100);
        if in_rate == 0 {
            bail!("The file has no sample rate");
        }
        let channels = params.channels.map(|c| c.count()).unwrap_or(0);
        let bits = params.bits_per_sample.unwrap_or(0);
        let rate_txt = {
            let k = in_rate as f64 / 1000.0;
            if (k - k.round()).abs() < 1e-9 { format!("{}", k.round()) } else { format!("{k:.1}") }
        };
        let codec = codec_name(&params);
        let mut desc = if bits > 0 { format!("{codec} {bits}/{rate_txt}") } else { format!("{codec} {rate_txt} kHz") };
        let lay = layout_name(channels);
        if !lay.is_empty() {
            desc.push(' ');
            desc.push_str(&lay);
        }
        let len = params
            .n_frames
            .map(|n| ((n as u128 * out_rate as u128 + in_rate as u128 / 2) / in_rate as u128) as u64);
        let mut v = Voice {
            format,
            decoder,
            track_id,
            time_base: params.time_base,
            in_rate,
            out_rate,
            out_ch,
            in_ch: 0,
            matrix: Vec::new(),
            rs: None,
            sbuf: None,
            planar: Vec::new(),
            converted: Vec::new(),
            pending: Vec::new(),
            pend_off: 0,
            skip_to_ts: None,
            eof: false,
            hold_tail: false,
            tail_held: false,
            chained: None,
            pos: (starts_at.max(0.0) * out_rate as f64) as u64,
            len,
            failed: None,
            desc,
            channels,
            bits,
            codec,
            feed: None,
        };
        if seek_to > 0.05 {
            v.seek(seek_to)?;
        }
        Ok(v)
    }

    pub fn rate(&self) -> u32 {
        self.out_rate
    }

    /// Its samples go on as they are in the file: no other rate, no channels added together that
    /// could come out over full scale, and none that's there already (as decoding MP3 can give).
    pub fn untouched(&self) -> bool {
        self.bits > 0 && self.in_rate == self.out_rate && self.in_ch > 0 && self.matrix.chunks(self.in_ch).all(|m| m.iter().map(|g| g.abs()).sum::<f32>() <= 1.0)
    }

    /// Whether a short read won't have to wait for the server: there's enough of the file here for
    /// it, with what the decoder reads ahead (or it's as far as it goes).
    pub fn ready(&self) -> bool {
        let Some(feed) = self.feed.as_ref().filter(|_| !self.eof) else { return true };
        // 0.15 s of it uncompressed.
        let bytes = self.in_rate as u64 * self.channels.max(1) as u64 * u64::from(self.bits.max(16) / 8) * 3 / 20;
        feed.ready((bytes + 32 * 1024).clamp(48 * 1024, 256 * 1024))
    }

    /// The song broke off because the server went away, rather than ending.
    pub fn cut(&self) -> bool {
        self.eof && self.feed.as_ref().is_some_and(Feed::cut)
    }

    /// Finished: decoded to the end and everything handed out.
    pub fn done(&self) -> bool {
        self.eof && self.pend_off >= self.pending.len()
    }

    /// Whether `next` can carry on through this song's rate converter (same rate and channels).
    pub fn can_chain_into(&self, next: &Voice) -> bool {
        self.in_rate != self.out_rate
            && self.in_rate == next.in_rate
            && self.out_rate == next.out_rate
            && self.channels > 0
            && self.channels == next.channels
    }

    /// At the end of a gapless join: passes the converter (with this song's last moments still in
    /// it) to `next`. False if there's nothing to pass on.
    pub fn hand_over_to(&mut self, next: &mut Voice) -> bool {
        if !self.tail_held || !self.can_chain_into(next) {
            return false;
        }
        let Some(rs) = self.rs.take() else { return false };
        self.tail_held = false;
        next.chained = Some(rs.hand_over());
        true
    }

    /// The song ended holding its converter's tail but nothing took it: play it out after all.
    /// True if that added more to read.
    pub fn release_tail(&mut self) -> bool {
        if !self.tail_held {
            return false;
        }
        self.tail_held = false;
        if let Some(mut rs) = self.rs.take() {
            rs.finish(&mut self.converted);
            self.map_converted();
            self.rs = Some(rs);
        }
        self.pend_off < self.pending.len()
    }

    /// Fills `out` (interleaved, output channels) and returns how many frames it wrote; fewer
    /// than asked means the song has ended.
    pub fn read(&mut self, out: &mut [f32]) -> usize {
        let oc = self.out_ch;
        let want = out.len() / oc;
        let mut done = 0;
        while done < want {
            let avail = (self.pending.len() - self.pend_off) / oc;
            if avail > 0 {
                let n = avail.min(want - done);
                out[done * oc..(done + n) * oc].copy_from_slice(&self.pending[self.pend_off..self.pend_off + n * oc]);
                self.pend_off += n * oc;
                done += n;
                continue;
            }
            self.pending.clear();
            self.pend_off = 0;
            if self.eof {
                break;
            }
            self.decode_next();
        }
        self.pos += done as u64;
        done
    }

    /// Jumps to `secs` into the song.
    pub fn seek(&mut self, secs: f64) -> Result<()> {
        if let Some(f) = &self.feed {
            f.mend();
        }
        let to = SeekTo::Time { time: Time::from(secs.max(0.0)), track_id: Some(self.track_id) };
        let s = self.format.seek(SeekMode::Accurate, to).context("Can't jump to that point in this song")?;
        self.decoder.reset();
        self.skip_to_ts = (s.required_ts > s.actual_ts).then_some(s.required_ts);
        if let Some(rs) = self.rs.as_mut() {
            rs.reset();
        }
        self.pending.clear();
        self.pend_off = 0;
        self.eof = false;
        self.tail_held = false;
        self.failed = None;
        self.pos = (secs.max(0.0) * self.out_rate as f64) as u64;
        Ok(())
    }

    fn setup(&mut self, spec: SignalSpec) {
        let n = spec.channels.count().max(1);
        let ins: Vec<Pos> = if spec.channels.count() > 0 { spec.channels.iter().map(pos_of).collect() } else { default_layout(n) };
        self.matrix = mix_matrix(&ins, &device_layout(self.out_ch));
        self.in_ch = n;
        if self.channels == 0 {
            self.channels = n;
        }
        self.planar = vec![Vec::new(); n];
        self.converted = vec![Vec::new(); n];
        let handed = self.chained.take().filter(|r| r.in_rate == self.in_rate as u64 && r.out_rate == self.out_rate as u64 && r.inbuf.len() == n);
        self.rs = if let Some(r) = handed {
            Some(r)
        } else if self.in_rate != self.out_rate {
            match Rs::new(self.in_rate, self.out_rate, n) {
                Ok(r) => Some(r),
                Err(e) => {
                    self.failed = Some(e.to_string());
                    self.eof = true;
                    None
                }
            }
        } else {
            None
        };
    }

    fn ts_frames(&self, ts: u64) -> u64 {
        match self.time_base {
            Some(tb) => {
                let t = tb.calc_time(ts);
                ((t.seconds as f64 + t.frac) * self.in_rate as f64).round() as u64
            }
            None => ts,
        }
    }

    /// Routes interleaved source frames to the output channels, onto `pending`.
    fn map_interleaved(&mut self, src: &[f32]) {
        let (ic, oc) = (self.in_ch, self.out_ch);
        let frames = src.len() / ic;
        self.pending.reserve(frames * oc);
        for f in 0..frames {
            let s = &src[f * ic..(f + 1) * ic];
            for o in 0..oc {
                let row = &self.matrix[o * ic..(o + 1) * ic];
                let mut acc = 0.0;
                for (g, x) in row.iter().zip(s) {
                    acc += g * x;
                }
                self.pending.push(acc);
            }
        }
    }

    /// Same, from one Vec per source channel (the converter's output), which it then empties.
    fn map_converted(&mut self) {
        let (ic, oc) = (self.in_ch, self.out_ch);
        let frames = self.converted.first().map_or(0, Vec::len);
        self.pending.reserve(frames * oc);
        for f in 0..frames {
            for o in 0..oc {
                let row = &self.matrix[o * ic..(o + 1) * ic];
                let mut acc = 0.0;
                for (i, g) in row.iter().enumerate() {
                    acc += g * self.converted[i][f];
                }
                self.pending.push(acc);
            }
        }
        self.converted.iter_mut().for_each(Vec::clear);
    }

    fn finish(&mut self) {
        self.eof = true;
        if self.hold_tail && self.rs.is_some() && self.failed.is_none() {
            self.tail_held = true;
            return;
        }
        if let Some(mut rs) = self.rs.take() {
            rs.finish(&mut self.converted);
            self.map_converted();
            self.rs = Some(rs);
        }
    }

    fn decode_next(&mut self) {
        let packet = match self.format.next_packet() {
            Ok(p) => p,
            Err(SymError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => return self.finish(),
            Err(SymError::ResetRequired) => return self.finish(),
            Err(e) => {
                self.failed = Some(e.to_string());
                return self.finish();
            }
        };
        if packet.track_id() != self.track_id {
            return;
        }
        let decoded = match self.decoder.decode(&packet) {
            Ok(d) => d,
            // A damaged frame: skip it, as players do.
            Err(SymError::DecodeError(_)) => return,
            Err(SymError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => return self.finish(),
            Err(e) => {
                self.failed = Some(e.to_string());
                return self.finish();
            }
        };
        let spec = *decoded.spec();
        let frames = decoded.frames();
        if frames == 0 {
            return;
        }
        let need_setup = self.in_ch != spec.channels.count().max(1) || self.matrix.is_empty();
        let mut sbuf = match self.sbuf.take() {
            Some(b) if b.capacity() >= decoded.capacity() => b,
            _ => SampleBuffer::<f32>::new(decoded.capacity() as u64, spec),
        };
        sbuf.copy_interleaved_ref(decoded);
        if need_setup {
            self.setup(spec);
            if self.eof {
                return;
            }
        }
        // After a seek, drop what comes before the exact point asked for.
        let mut start = 0usize;
        if let Some(target) = self.skip_to_ts {
            let ts = packet.ts();
            if ts >= target {
                self.skip_to_ts = None;
            } else {
                let skip = self.ts_frames(target - ts).min(frames as u64) as usize;
                start = skip;
                if skip < frames {
                    self.skip_to_ts = None;
                }
            }
        }
        let ic = self.in_ch;
        let samples = &sbuf.samples()[start * ic..frames * ic];
        if self.rs.is_some() {
            let n = samples.len() / ic;
            for (c, p) in self.planar.iter_mut().enumerate() {
                p.clear();
                p.extend((0..n).map(|f| samples[f * ic + c]));
            }
            let mut rs = self.rs.take().expect("converter");
            rs.push(&self.planar, &mut self.converted);
            self.rs = Some(rs);
            self.map_converted();
        } else {
            self.map_interleaved(samples);
        }
        self.sbuf = Some(sbuf);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Pos::*;

    fn gain(m: &[f32], ins: usize, o: usize, i: usize) -> f32 {
        m[o * ins + i]
    }

    #[test]
    fn surround_plays_on_its_own_speakers() {
        let m = mix_matrix(&default_layout(6), &device_layout(8));
        for i in 0..6 {
            for o in 0..8 {
                assert_eq!(gain(&m, 6, o, i), if i == o { 1.0 } else { 0.0 }, "in {i} out {o}");
            }
        }
        // 7.1 on a 7.1 output: straight through.
        let m = mix_matrix(&default_layout(8), &device_layout(8));
        assert!((0..8).all(|c| gain(&m, 8, c, c) == 1.0));
    }

    #[test]
    fn surround_folds_down_for_stereo() {
        let m = mix_matrix(&default_layout(6), &device_layout(2));
        let h = std::f32::consts::FRAC_1_SQRT_2;
        // FL FR FC LFE BL BR -> L: FL + .707 FC + .707 BL; the subwoofer channel is left out.
        assert_eq!([gain(&m, 6, 0, 0), gain(&m, 6, 0, 1)], [1.0, 0.0]);
        assert!((gain(&m, 6, 0, 2) - h).abs() < 1e-6 && (gain(&m, 6, 1, 2) - h).abs() < 1e-6);
        assert_eq!(gain(&m, 6, 0, 3) + gain(&m, 6, 1, 3), 0.0);
        assert!((gain(&m, 6, 0, 4) - h).abs() < 1e-6 && gain(&m, 6, 1, 4) == 0.0);
        assert!((gain(&m, 6, 1, 5) - h).abs() < 1e-6);
    }

    #[test]
    fn stereo_and_mono_on_bigger_outputs() {
        let m = mix_matrix(&[FL, FR], &device_layout(8));
        assert_eq!(gain(&m, 2, 0, 0), 1.0);
        assert_eq!(gain(&m, 2, 1, 1), 1.0);
        assert!((2..8).all(|o| gain(&m, 2, o, 0) == 0.0 && gain(&m, 2, o, 1) == 0.0));
        let m = mix_matrix(&[FC], &device_layout(2));
        assert_eq!((gain(&m, 1, 0, 0), gain(&m, 1, 1, 0)), (1.0, 1.0));
        // 5.1 "side" files on a 5.1 output whose surround pair is "back".
        let m = mix_matrix(&[FL, FR, FC, Lfe, SL, SR], &device_layout(6));
        assert_eq!(gain(&m, 6, 4, 4), 1.0);
        assert_eq!(gain(&m, 6, 5, 5), 1.0);
    }

    #[test]
    fn rate_conversion_keeps_the_exact_length() {
        for (a, b, frames) in [(44_100u32, 48_000u32, 100_000usize), (96_000, 48_000, 77_777), (48_000, 44_100, 12_345)] {
            let mut rs = Rs::new(a, b, 2).unwrap();
            let mut out = vec![Vec::new(), Vec::new()];
            let mut fed = 0;
            while fed < frames {
                let n = (frames - fed).min(3000);
                let chunk: Vec<f32> = (fed..fed + n).map(|i| ((i as f32) * 0.01).sin() * 0.5).collect();
                rs.push(&[chunk.clone(), chunk], &mut out);
                fed += n;
            }
            rs.finish(&mut out);
            let want = (frames as u64 * b as u64 + a as u64 / 2) / a as u64;
            assert_eq!(out[0].len() as u64, want, "{a}->{b}");
            // No start-up silence: the first frames already carry the signal's slope.
            assert!(out[0][50].abs() > 0.1 || out[0][100].abs() > 0.1);
        }
    }
}
