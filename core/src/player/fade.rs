//! How one song hands over to the next: gapless, a fixed crossfade, or a "sweet fade" shaped by
//! Plex's loudness analysis of where each song goes quiet.
//!
//! Plex keeps, per track, a loudness ramp for its first and last half minute or so ("startRamp" /
//! "endRamp"): `dB seconds;` pairs, seconds counted from the start (or back from the end). The dB
//! figures are relative, so they're compared with the loudest point of the same ramp.

/// What the listener picked in Settings.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    /// Songs follow each other with no gap and no overlap.
    Gapless,
    /// Overlap only where it sounds right: as the song fades out, and over silence at the start
    /// of the next one. Songs that end abruptly just play gaplessly.
    Sweet,
    /// Always overlap by the set length, fading one out as the other fades in.
    Crossfade,
}

impl Mode {
    pub fn parse(s: &str) -> Mode {
        match s {
            "gapless" | "off" => Mode::Gapless,
            "crossfade" | "always" => Mode::Crossfade,
            _ => Mode::Sweet,
        }
    }
}

/// A song's edges, from Plex's loudness ramps. Empty when the track hasn't been analysed.
#[derive(Clone, Debug, Default)]
pub struct Edges {
    /// (dB, seconds from the start)
    pub start: Vec<(f32, f32)>,
    /// (dB, seconds before the end)
    pub end: Vec<(f32, f32)>,
}

impl Edges {
    pub fn from_plex(start: &str, end: &str) -> Edges {
        Edges { start: parse_ramp(start), end: parse_ramp(end) }
    }
    pub fn known(&self) -> bool {
        self.start.len() >= 2 && self.end.len() >= 2
    }
}

/// "dB seconds;dB seconds;..." (as Plex writes it), sorted by seconds.
pub fn parse_ramp(s: &str) -> Vec<(f32, f32)> {
    let mut v: Vec<(f32, f32)> = s
        .split(';')
        .filter_map(|p| {
            let mut it = p.split_whitespace();
            let db = it.next()?.parse::<f32>().ok()?;
            let t = it.next()?.parse::<f32>().ok()?;
            (db.is_finite() && t.is_finite() && t >= 0.0).then_some((db, t))
        })
        .collect();
    v.sort_by(|a, b| a.1.total_cmp(&b.1));
    v
}

/// How long the ramp stays more than `drop_db` below its loudest point, counted from the edge
/// (the start of the song for a start ramp, the end for an end ramp). 0 if it starts loud.
pub fn quiet_secs(ramp: &[(f32, f32)], drop_db: f32) -> f32 {
    let Some(top) = ramp.iter().map(|p| p.0).reduce(f32::max) else { return 0.0 };
    let limit = top - drop_db;
    let mut prev: Option<(f32, f32)> = None;
    for &(db, t) in ramp {
        if db >= limit {
            // Where the level crosses the limit, between the previous point and this one.
            return match prev {
                None => 0.0,
                Some((pdb, pt)) => {
                    let f = if db > pdb { ((limit - pdb) / (db - pdb)).clamp(0.0, 1.0) } else { 0.0 };
                    pt + (t - pt) * f
                }
            };
        }
        prev = Some((db, t));
    }
    // Quiet all the way through the ramp.
    ramp.last().map_or(0.0, |p| p.1)
}

/// A song's tail counts as "fading out" below this many dB under its loudest point...
const QUIET_DB: f32 = 12.0;
/// ...and a song's start counts as silence below this.
const SILENT_DB: f32 = 30.0;

/// How a handover is played. All times in seconds.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Plan {
    /// How long both songs play at once (0: gapless).
    pub overlap: f64,
    /// The outgoing song fades to silence over its last `out_fade` seconds (≤ overlap).
    pub out_fade: f64,
    /// The incoming song fades in over its first `in_fade` seconds (0: starts at full level).
    pub in_fade: f64,
}

impl Plan {
    pub const GAPLESS: Plan = Plan { overlap: 0.0, out_fade: 0.0, in_fade: 0.0 };

    /// Gains (outgoing, incoming) `u` seconds into the overlap. Equal-power curves, so the
    /// combined loudness stays even through a crossfade.
    pub fn gains(&self, u: f64) -> (f32, f32) {
        let half_pi = std::f64::consts::FRAC_PI_2;
        let out_start = self.overlap - self.out_fade;
        let g_out = if self.out_fade <= 0.0 || u <= out_start {
            1.0
        } else {
            (((u - out_start) / self.out_fade).clamp(0.0, 1.0) * half_pi).cos()
        };
        let g_in = if self.in_fade <= 0.0 || u >= self.in_fade {
            1.0
        } else {
            ((u / self.in_fade).clamp(0.0, 1.0) * half_pi).sin()
        };
        (g_out as f32, g_in as f32)
    }
}

/// The handover from `cur` (length `cur_len`) to `next` (length `next_len`).
/// `same_album`: consecutive songs of one album always play gaplessly (live albums, DJ mixes and
/// concept albums are meant to run straight on), as in Plexamp.
pub fn plan(mode: Mode, max_secs: f64, cur: &Edges, next: &Edges, same_album: bool, cur_len: f64, next_len: f64) -> Plan {
    if mode == Mode::Gapless || same_album || max_secs <= 0.0 {
        return Plan::GAPLESS;
    }
    // Never overlap more than half of either song (short interludes, jingles).
    let cap = max_secs.min(cur_len * 0.5).min(next_len * 0.5).max(0.0);
    match mode {
        Mode::Crossfade => Plan { overlap: cap, out_fade: cap, in_fade: cap },
        Mode::Sweet => {
            // Without Plex's analysis there's no telling where the song goes quiet: play it gaplessly.
            if !cur.known() || !next.known() {
                return Plan::GAPLESS;
            }
            let tail = quiet_secs(&cur.end, QUIET_DB) as f64;
            let intro = quiet_secs(&next.start, SILENT_DB) as f64;
            let overlap = (tail + intro).min(cap);
            if overlap < 0.05 {
                return Plan::GAPLESS;
            }
            // The outgoing song is let go over its quiet tail; the next one starts at full level
            // (its own opening is never faded, so its first note keeps its attack).
            Plan { overlap, out_fade: tail.min(overlap), in_fade: 0.0 }
        }
        Mode::Gapless => Plan::GAPLESS,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Real ramps from a Plex server (see the module docs).
    const ABRUPT_END: &str = "-49.30 0.17;-36.54 0.27;-9.10 0.37;-7.65 0.47;-3.89 0.57;-1.23 0.67;0.49 4.67;3.32 4.97;6.09 29.17;";
    const FADE_OUT_END: &str = "-51.00 0.11;-33.97 1.91;-28.50 2.01;-23.71 2.31;-20.98 2.71;-17.84 3.31;-14.50 3.71;-11.12 3.91;-8.60 4.11;-4.85 4.21;-2.45 4.31;0.38 4.51;3.24 6.21;6.45 14.51;";
    const LOUD_START: &str = "-51.00 0.00;4.41 0.10;6.14 0.20;";
    const SLOW_START: &str = "-51.00 0.00;-31.99 0.30;-25.52 0.40;-19.49 0.50;-13.73 0.60;-6.34 0.70;-2.75 0.80;1.18 6.90;4.03 7.00;7.33 7.20;";

    #[test]
    fn ramps_are_read_and_sorted() {
        let r = parse_ramp("1.5 2.0;-3 0.5; junk;4 1;");
        assert_eq!(r, vec![(-3.0, 0.5), (4.0, 1.0), (1.5, 2.0)]);
        assert!(parse_ramp("").is_empty());
    }

    #[test]
    fn finds_how_long_a_song_takes_to_fade_out() {
        let abrupt = quiet_secs(&parse_ramp(ABRUPT_END), QUIET_DB);
        assert!(abrupt > 0.4 && abrupt < 0.6, "{abrupt}");
        let fade = quiet_secs(&parse_ramp(FADE_OUT_END), QUIET_DB);
        assert!(fade > 4.0 && fade < 4.3, "{fade}");
        let loud = quiet_secs(&parse_ramp(LOUD_START), SILENT_DB);
        assert!(loud < 0.06, "{loud}");
        let slow = quiet_secs(&parse_ramp(SLOW_START), SILENT_DB);
        assert!(slow > 0.4 && slow < 0.5, "{slow}");
    }

    #[test]
    fn sweet_fade_overlaps_a_fade_out_but_not_an_abrupt_ending() {
        let fading = Edges::from_plex(LOUD_START, FADE_OUT_END);
        let abrupt = Edges::from_plex(LOUD_START, ABRUPT_END);
        let next = Edges::from_plex(LOUD_START, ABRUPT_END);
        let p = plan(Mode::Sweet, 10.0, &fading, &next, false, 200.0, 200.0);
        assert!(p.overlap > 4.0 && p.overlap < 4.5, "{p:?}");
        assert_eq!(p.in_fade, 0.0);
        let q = plan(Mode::Sweet, 10.0, &abrupt, &next, false, 200.0, 200.0);
        assert!(q.overlap < 0.7, "{q:?}");
    }

    #[test]
    fn same_album_and_unanalysed_songs_play_gaplessly() {
        let fading = Edges::from_plex(LOUD_START, FADE_OUT_END);
        assert_eq!(plan(Mode::Sweet, 10.0, &fading, &fading, true, 200.0, 200.0), Plan::GAPLESS);
        assert_eq!(plan(Mode::Crossfade, 6.0, &fading, &fading, true, 200.0, 200.0), Plan::GAPLESS);
        assert_eq!(plan(Mode::Sweet, 10.0, &Edges::default(), &fading, false, 200.0, 200.0), Plan::GAPLESS);
        assert_eq!(plan(Mode::Gapless, 10.0, &fading, &fading, false, 200.0, 200.0), Plan::GAPLESS);
    }

    #[test]
    fn crossfade_is_capped_by_short_songs_and_keeps_power_even() {
        let p = plan(Mode::Crossfade, 8.0, &Edges::default(), &Edges::default(), false, 6.0, 200.0);
        assert_eq!(p.overlap, 3.0);
        for i in 0..=10 {
            let (a, b) = p.gains(p.overlap * i as f64 / 10.0);
            let power = a * a + b * b;
            assert!((power - 1.0).abs() < 1e-3, "{power}");
        }
        assert_eq!(p.gains(0.0), (1.0, 0.0));
        let (a, b) = p.gains(p.overlap);
        assert!(a.abs() < 1e-6 && (b - 1.0).abs() < 1e-6);
    }
}
