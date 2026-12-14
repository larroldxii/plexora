//! Volume levelling: playing songs at about the same loudness, from Plex's loudness analysis.
//!
//! Plex analyses each song and album (EBU R128) and keeps, on the song's audio stream, the change
//! in dB that brings it to its reference loudness of -18 LUFS: "gain" for the song alone and
//! "albumGain" for its album, with the loudest sample ("peak", "albumPeak", 1.0 = full scale).
//! Album gain keeps an album's quiet and loud songs as the artist meant them; song gain evens out
//! a shuffle or a playlist.
//!
//! -18 LUFS is quiet next to other apps, so songs are aimed `PREAMP_DB` higher (about -14 LUFS,
//! where Spotify and YouTube play), without raising a song past its own peak.

/// What the listener picked in Settings.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LevelMode {
    /// Songs play as they are.
    Off,
    /// Every song at the same loudness.
    Song,
    /// Each album at the same loudness, its songs as loud as each other on the album.
    Album,
    /// Album levels for songs played as part of their album, song levels otherwise (shuffle,
    /// playlists, a single song).
    Auto,
}

impl LevelMode {
    pub fn parse(s: &str) -> LevelMode {
        match s {
            "off" => LevelMode::Off,
            "song" | "track" => LevelMode::Song,
            "album" => LevelMode::Album,
            _ => LevelMode::Auto,
        }
    }
}

/// How far above Plex's -18 LUFS reference songs are aimed.
pub const PREAMP_DB: f32 = 4.0;
/// The most a song is turned up or down.
const MAX_BOOST_DB: f32 = 12.0;
const MAX_CUT_DB: f32 = -24.0;
/// A change of level (a new setting) glides over this many frames (about 90 ms at 44.1 kHz)
/// rather than jumping, which would click.
const GLIDE_FRAMES: f32 = 4096.0;

/// Plex's loudness analysis of a song, as its server keeps it. Fields are None when the song
/// hasn't been analysed (or Plex couldn't be reached).
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Loudness {
    /// The "startRamp" and "endRamp" that shape sweet fades (see fade.rs); empty when missing.
    pub start_ramp: String,
    pub end_ramp: String,
    /// dB to bring the song to -18 LUFS.
    pub gain: Option<f32>,
    pub album_gain: Option<f32>,
    /// The loudest sample, 1.0 = full scale.
    pub peak: Option<f32>,
    pub album_peak: Option<f32>,
}

/// The part of the analysis that sets a song's level.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Level {
    pub gain: Option<f32>,
    pub album_gain: Option<f32>,
    pub peak: Option<f32>,
    pub album_peak: Option<f32>,
}

impl From<&Loudness> for Level {
    fn from(l: &Loudness) -> Level {
        Level { gain: l.gain, album_gain: l.album_gain, peak: l.peak, album_peak: l.album_peak }
    }
}

impl Level {
    /// The factor to play the song at. 1.0 with levelling off, or when Plex hasn't analysed it.
    /// `in_album`: the song is being played as part of its album (for Auto).
    pub fn factor(&self, mode: LevelMode, in_album: bool) -> f32 {
        let album = match mode {
            LevelMode::Off => return 1.0,
            LevelMode::Song => false,
            LevelMode::Album => true,
            LevelMode::Auto => in_album,
        };
        // An album that hasn't been analysed as a whole falls back to the song's own level.
        let (gain, peak) = match (album, self.album_gain) {
            (true, Some(g)) => (Some(g), self.album_peak),
            _ => (self.gain, self.peak),
        };
        let Some(gain) = gain.filter(|g| g.is_finite()) else { return 1.0 };
        let db = (gain + PREAMP_DB).clamp(MAX_CUT_DB, MAX_BOOST_DB);
        let mut f = 10f32.powf(db / 20.0);
        // Turned up only as far as the loudest sample allows (a song already peaking at full scale
        // isn't raised at all).
        if let Some(p) = peak.filter(|p| p.is_finite() && *p > 0.0) {
            f = f.min((1.0 / p).max(1.0));
        }
        f
    }
}

/// Multiplies interleaved samples by a song's level, gliding from `now` to `target` when they
/// differ. `now` starts as NaN: the first block then plays at the target straight away.
pub fn apply(buf: &mut [f32], ch: usize, now: &mut f32, target: f32) {
    if now.is_nan() || (*now - target).abs() < 1e-4 {
        *now = target;
        if target != 1.0 {
            buf.iter_mut().for_each(|x| *x *= target);
        }
        return;
    }
    let step = (target - *now) / GLIDE_FRAMES;
    for frame in buf.chunks_mut(ch.max(1)) {
        *now = if (target - *now).abs() <= step.abs() { target } else { *now + step };
        frame.iter_mut().for_each(|x| *x *= *now);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn db(f: f32) -> f32 {
        20.0 * f.log10()
    }
    fn level(gain: f32, album: f32, peak: f32) -> Level {
        Level { gain: Some(gain), album_gain: Some(album), peak: Some(peak), album_peak: Some(peak) }
    }

    #[test]
    fn modes() {
        assert_eq!(LevelMode::parse("off"), LevelMode::Off);
        assert_eq!(LevelMode::parse("track"), LevelMode::Song);
        assert_eq!(LevelMode::parse("album"), LevelMode::Album);
        assert_eq!(LevelMode::parse(""), LevelMode::Auto);
        // A loud master (from a real Plex server: gain -14.32, peak 1.0) comes down by 10.32 dB.
        let l = level(-14.32, -12.0, 1.0);
        assert_eq!(l.factor(LevelMode::Off, true), 1.0);
        assert!((db(l.factor(LevelMode::Song, true)) - -10.32).abs() < 0.01);
        assert!((db(l.factor(LevelMode::Album, false)) - -8.0).abs() < 0.01);
        assert!((db(l.factor(LevelMode::Auto, true)) - -8.0).abs() < 0.01);
        assert!((db(l.factor(LevelMode::Auto, false)) - -10.32).abs() < 0.01);
    }

    #[test]
    fn quiet_songs_rise_only_to_their_peak() {
        // Wants +10 dB, but its peak (0.5) leaves room for only +6 dB.
        assert!((db(level(6.0, 6.0, 0.5).factor(LevelMode::Song, false)) - 6.02).abs() < 0.01);
        // Already peaking at full scale: not raised.
        assert_eq!(level(2.0, 2.0, 1.0).factor(LevelMode::Song, false), 1.0);
        // No peak known: raised by the gain, within the limit.
        let l = Level { gain: Some(20.0), ..Default::default() };
        assert!((db(l.factor(LevelMode::Song, false)) - MAX_BOOST_DB).abs() < 0.01);
    }

    #[test]
    fn unanalysed_songs_play_as_they_are() {
        assert_eq!(Level::default().factor(LevelMode::Auto, true), 1.0);
        // No album gain: the song's own.
        let l = Level { gain: Some(-6.0), peak: Some(1.0), ..Default::default() };
        assert!((db(l.factor(LevelMode::Album, true)) - -2.0).abs() < 0.01);
    }

    #[test]
    fn level_changes_glide() {
        let mut now = f32::NAN;
        let mut buf = vec![1.0f32; 8];
        apply(&mut buf, 2, &mut now, 0.5);
        assert!(buf.iter().all(|x| *x == 0.5), "the first block starts at the level");
        let mut buf = vec![1.0f32; 2 * 8192];
        apply(&mut buf, 2, &mut now, 1.0);
        assert!(buf[0] > 0.5 && buf[0] < 0.501, "then moves a little at a time");
        assert!(buf.windows(2).all(|w| w[1] >= w[0]));
        assert_eq!(*buf.last().unwrap(), 1.0);
        assert_eq!(now, 1.0);
    }
}
