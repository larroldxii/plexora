//! Decides whether a track can be copied to a device as-is or must be converted,
//! and builds the ffmpeg command line for conversions. Std-only (unit tested).

/// What we know about a source file.
#[derive(Debug, Clone, Default)]
pub struct Source {
    /// Normalized codec: mp3, aac, alac, flac, vorbis, opus, wav, aiff, wma, ape, wavpack
    pub codec: String,
    pub sample_rate: u32,
    pub bit_depth: u32,
    pub has_embedded_art: bool,
}

/// The parts of a device profile that matter for conversion.
#[derive(Debug, Clone)]
pub struct Rules<'a> {
    /// Codecs the device plays natively.
    pub formats: &'a [String],
    /// Codec to convert to when the source isn't supported.
    pub target: &'a str,
    /// mp3: "v0".."v9" or kbps ("320"); aac/opus: kbps; vorbis: quality 0-10.
    pub quality: &'a str,
    /// 0 = no limit
    pub max_sample_rate: u32,
    /// 0 = no limit
    pub max_bit_depth: u32,
    /// Convert lossless sources to the (lossy) target even if the device could play them.
    pub convert_lossless: bool,
    /// Max embedded cover size in converted files; 0 = no embedded art.
    pub embed_art: u32,
    /// Write ID3v2.3 (older players) instead of ID3v2.4.
    pub id3v23: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Target {
    pub codec: String,
    pub sample_rate: Option<u32>,
    pub to16: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub enum Plan {
    Copy,
    Convert(Target),
}

pub fn is_lossless(codec: &str) -> bool {
    matches!(codec, "flac" | "alac" | "wav" | "aiff" | "ape" | "wavpack")
}

/// Best guess of codec from a file extension (used when tags can't be read).
pub fn codec_from_ext(ext: &str) -> String {
    match ext.to_ascii_lowercase().as_str() {
        "flac" => "flac",
        "mp3" => "mp3",
        "m4a" | "mp4" | "aac" => "aac",
        "alac" => "alac",
        "ogg" | "oga" => "vorbis",
        "opus" => "opus",
        "wav" => "wav",
        "aif" | "aiff" => "aiff",
        "wma" => "wma",
        "ape" => "ape",
        "wv" => "wavpack",
        _ => "unknown",
    }
    .to_string()
}

pub fn ext_for(codec: &str) -> &'static str {
    match codec {
        "mp3" => "mp3",
        "aac" | "alac" => "m4a",
        "flac" => "flac",
        "opus" => "opus",
        "vorbis" => "ogg",
        "wav" => "wav",
        _ => "mp3",
    }
}

fn is_lossy_target(codec: &str) -> bool {
    matches!(codec, "mp3" | "aac" | "opus" | "vorbis")
}

/// Pick a sample rate that is <= limit, staying in the same family (44.1k vs 48k) when possible.
fn pick_rate(src: u32, limit: u32) -> u32 {
    let fam = if src % 44_100 == 0 { 44_100 } else { 48_000 };
    if fam <= limit {
        let mut r = fam;
        while r * 2 <= limit && r * 2 <= src {
            r *= 2;
        }
        r
    } else {
        44_100.min(limit.max(8_000))
    }
}

pub fn plan(src: &Source, r: &Rules) -> Plan {
    let supported = r.formats.iter().any(|f| f.eq_ignore_ascii_case(&src.codec));
    let over_rate = r.max_sample_rate > 0 && src.sample_rate > r.max_sample_rate;
    let over_depth = r.max_bit_depth > 0 && src.bit_depth > r.max_bit_depth;
    let force = r.convert_lossless && is_lossless(&src.codec) && is_lossy_target(r.target);
    if supported && !over_rate && !over_depth && !force {
        return Plan::Copy;
    }
    let flac_ok = r.formats.iter().any(|f| f == "flac");
    let codec = if !force && is_lossless(&src.codec) && (supported || flac_ok) && !is_lossy_target_only(r) {
        // Keep it lossless, just fix format / sample rate / bit depth.
        if supported && matches!(src.codec.as_str(), "flac" | "alac") {
            src.codec.clone()
        } else if flac_ok {
            "flac".to_string()
        } else {
            r.target.to_string()
        }
    } else {
        r.target.to_string()
    };
    // Lossy encoders top out at 48 kHz; Opus is always 48 kHz.
    let mut limit = if r.max_sample_rate > 0 { r.max_sample_rate } else { u32::MAX };
    if is_lossy_target(&codec) {
        limit = limit.min(48_000);
    }
    let sample_rate = if codec == "opus" {
        if src.sample_rate == 48_000 { None } else { Some(48_000) }
    } else if src.sample_rate > limit {
        Some(pick_rate(src.sample_rate, limit))
    } else {
        None
    };
    let to16 = matches!(codec.as_str(), "flac" | "alac")
        && src.bit_depth > 16
        && (r.max_bit_depth > 0 && src.bit_depth > r.max_bit_depth);
    Plan::Convert(Target { codec, sample_rate, to16 })
}

/// True when the device accepts no lossless format at all.
fn is_lossy_target_only(r: &Rules) -> bool {
    !r.formats.iter().any(|f| is_lossless(f))
}

/// Short string describing conversion settings; changes when re-conversion is needed.
pub fn signature(t: &Target, r: &Rules) -> String {
    format!(
        "{}|q{}|sr{}|b{}|art{}|id3{}",
        t.codec,
        r.quality,
        t.sample_rate.unwrap_or(0),
        if t.to16 { 16 } else { 0 },
        r.embed_art,
        if r.id3v23 { 3 } else { 4 }
    )
}

/// Rough output size in bytes, used for the free-space check.
pub fn estimate_bytes(t: &Target, r: &Rules, duration_secs: f64, src_size: u64) -> u64 {
    let kbps: f64 = match t.codec.as_str() {
        "mp3" => {
            let q = r.quality.to_ascii_lowercase();
            if let Some(v) = q.strip_prefix('v') {
                match v.parse::<u32>().unwrap_or(0) {
                    0 => 260.0,
                    1 => 230.0,
                    2 => 200.0,
                    3 => 175.0,
                    4 => 165.0,
                    _ => 130.0,
                }
            } else {
                q.parse::<f64>().unwrap_or(320.0)
            }
        }
        "aac" | "opus" => r.quality.parse::<f64>().unwrap_or(256.0),
        "vorbis" => 220.0,
        _ => {
            // Lossless: scale the source size.
            let s = src_size as f64 * if t.to16 { 0.7 } else { 1.0 };
            return s as u64;
        }
    };
    let art = if r.embed_art > 0 { 120_000.0 } else { 0.0 };
    (duration_secs.max(1.0) * kbps * 1000.0 / 8.0 + art) as u64
}

/// ffmpeg arguments to convert `input` into `out` (a temp path, so the format is always given with -f).
/// `ext_art` is a cover image file used when the source has no embedded art.
pub fn ffmpeg_args(input: &str, ext_art: Option<&str>, src: &Source, t: &Target, r: &Rules, out: &str) -> Vec<String> {
    let mut a: Vec<String> = Vec::new();
    let mut push = |xs: &[&str]| {
        for x in xs {
            a.push((*x).to_string());
        }
    };
    push(&["-hide_banner", "-nostdin", "-loglevel", "error", "-y", "-i", input]);

    let art_capable = matches!(t.codec.as_str(), "mp3" | "aac" | "alac" | "flac");
    let mut art_map: Option<&str> = None;
    if r.embed_art > 0 && art_capable {
        if src.has_embedded_art {
            art_map = Some("0:v:0");
        } else if let Some(p) = ext_art {
            push(&["-i", p]);
            art_map = Some("1:v:0");
        }
    }
    push(&["-map", "0:a:0"]);
    if let Some(m) = art_map {
        push(&["-map", m]);
    }
    push(&["-map_metadata", "0"]);

    let q = r.quality.trim().to_ascii_lowercase();
    let kbps = |dflt: u32| -> String {
        let n = q.trim_end_matches('k').parse::<u32>().unwrap_or(dflt);
        format!("{}k", n.clamp(32, 512))
    };
    match t.codec.as_str() {
        "mp3" => {
            push(&["-c:a", "libmp3lame"]);
            if let Some(v) = q.strip_prefix('v') {
                let n = v.parse::<u32>().unwrap_or(0).min(9).to_string();
                push(&["-q:a", &n]);
            } else {
                let b = kbps(320);
                push(&["-b:a", &b]);
            }
        }
        "aac" => {
            let b = kbps(256);
            push(&["-c:a", "aac", "-b:a", &b]);
        }
        "alac" => push(&["-c:a", "alac"]),
        "flac" => push(&["-c:a", "flac", "-compression_level", "5"]),
        "opus" => {
            let b = kbps(160);
            push(&["-c:a", "libopus", "-b:a", &b]);
        }
        "vorbis" => {
            let n = q.parse::<u32>().unwrap_or(6).min(10).to_string();
            push(&["-c:a", "libvorbis", "-q:a", &n]);
        }
        "wav" => push(&["-c:a", "pcm_s16le"]),
        other => {
            let c = other.to_string();
            push(&["-c:a", &c]);
        }
    }
    if let Some(sr) = t.sample_rate {
        let s = sr.to_string();
        push(&["-ar", &s]);
    }
    if t.to16 {
        let fmt = if t.codec == "alac" { "s16p" } else { "s16" };
        push(&["-sample_fmt", fmt, "-af", "aresample=dither_method=triangular"]);
    }
    if art_map.is_some() {
        let n = r.embed_art.to_string();
        let scale = format!(
            "scale=w='min({n},iw)':h='min({n},ih)':force_original_aspect_ratio=decrease,format=yuvj420p"
        );
        push(&["-c:v", "mjpeg", "-q:v", "3", "-filter:v", &scale, "-disposition:v:0", "attached_pic"]);
        if matches!(t.codec.as_str(), "mp3" | "flac") {
            push(&["-metadata:s:v:0", "title=Album cover", "-metadata:s:v:0", "comment=Cover (front)"]);
        }
    }
    match t.codec.as_str() {
        "mp3" => {
            if r.id3v23 {
                push(&["-id3v2_version", "3"]);
            }
            push(&["-write_id3v1", "1", "-f", "mp3"]);
        }
        "aac" | "alac" => push(&["-f", "ipod"]),
        "flac" => push(&["-f", "flac"]),
        "opus" => push(&["-f", "opus"]),
        "vorbis" => push(&["-f", "ogg"]),
        "wav" => push(&["-f", "wav"]),
        _ => {}
    }
    push(&[out]);
    a
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fmts(xs: &[&str]) -> Vec<String> {
        xs.iter().map(|s| s.to_string()).collect()
    }

    fn rules<'a>(formats: &'a [String]) -> Rules<'a> {
        Rules {
            formats,
            target: "mp3",
            quality: "v0",
            max_sample_rate: 0,
            max_bit_depth: 0,
            convert_lossless: false,
            embed_art: 500,
            id3v23: true,
        }
    }

    fn src(codec: &str, sr: u32, bits: u32) -> Source {
        Source { codec: codec.into(), sample_rate: sr, bit_depth: bits, has_embedded_art: true }
    }

    #[test]
    fn copies_supported() {
        let f = fmts(&["mp3", "flac"]);
        assert_eq!(plan(&src("flac", 44_100, 16), &rules(&f)), Plan::Copy);
        assert_eq!(plan(&src("mp3", 44_100, 0), &rules(&f)), Plan::Copy);
    }

    #[test]
    fn flac_to_mp3_on_mp3_player() {
        let f = fmts(&["mp3"]);
        let p = plan(&src("flac", 96_000, 24), &rules(&f));
        assert_eq!(p, Plan::Convert(Target { codec: "mp3".into(), sample_rate: Some(48_000), to16: false }));
        let p = plan(&src("flac", 88_200, 24), &rules(&f));
        assert_eq!(p, Plan::Convert(Target { codec: "mp3".into(), sample_rate: Some(44_100), to16: false }));
        let p = plan(&src("flac", 44_100, 16), &rules(&f));
        assert_eq!(p, Plan::Convert(Target { codec: "mp3".into(), sample_rate: None, to16: false }));
    }

    #[test]
    fn hires_flac_downsampled_but_stays_flac() {
        let f = fmts(&["mp3", "flac"]);
        let mut r = rules(&f);
        r.max_sample_rate = 48_000;
        r.max_bit_depth = 16;
        let p = plan(&src("flac", 192_000, 24), &r);
        assert_eq!(p, Plan::Convert(Target { codec: "flac".into(), sample_rate: Some(48_000), to16: true }));
        let p = plan(&src("flac", 176_400, 24), &r);
        assert_eq!(p, Plan::Convert(Target { codec: "flac".into(), sample_rate: Some(44_100), to16: true }));
    }

    #[test]
    fn force_lossy_space_saver() {
        let f = fmts(&["mp3", "flac", "aac"]);
        let mut r = rules(&f);
        r.convert_lossless = true;
        assert!(matches!(plan(&src("flac", 44_100, 16), &r), Plan::Convert(t) if t.codec == "mp3"));
        assert_eq!(plan(&src("mp3", 44_100, 0), &r), Plan::Copy);
    }

    #[test]
    fn wav_becomes_flac_when_flac_supported() {
        let f = fmts(&["mp3", "flac"]);
        assert!(matches!(plan(&src("wav", 44_100, 16), &rules(&f)), Plan::Convert(t) if t.codec == "flac"));
    }

    #[test]
    fn alac_kept_when_device_supports_alac() {
        let f = fmts(&["aac", "alac", "mp3"]);
        let mut r = rules(&f);
        r.target = "aac";
        r.max_sample_rate = 48_000;
        r.max_bit_depth = 16;
        let p = plan(&src("alac", 96_000, 24), &r);
        assert_eq!(p, Plan::Convert(Target { codec: "alac".into(), sample_rate: Some(48_000), to16: true }));
        // flac on an ALAC/AAC-only device goes to the lossy target (no flac support)
        assert!(matches!(plan(&src("flac", 44_100, 16), &r), Plan::Convert(t) if t.codec == "aac"));
    }

    #[test]
    fn args_contain_expected_bits() {
        let f = fmts(&["mp3"]);
        let r = rules(&f);
        let t = Target { codec: "mp3".into(), sample_rate: Some(44_100), to16: false };
        let a = ffmpeg_args("in.flac", None, &src("flac", 88_200, 24), &t, &r, "out.part");
        let s = a.join(" ");
        assert!(s.contains("-map 0:a:0 -map 0:v:0"));
        assert!(s.contains("-c:a libmp3lame -q:a 0"));
        assert!(s.contains("-ar 44100"));
        assert!(s.contains("-id3v2_version 3"));
        assert!(s.ends_with("-f mp3 out.part"));
    }
}
