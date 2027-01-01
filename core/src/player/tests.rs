//! The engine's decoding and mixing, checked offline with small WAV files (no sound card needed).

use super::*;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

/// A 16-bit stereo WAV of `frames` frames, each sample from `f(frame, channel)`.
fn wav(path: &Path, rate: u32, frames: usize, f: impl Fn(usize, usize) -> f32) {
    let ch = 2u16;
    let data_len = (frames * ch as usize * 2) as u32;
    let mut b = Vec::with_capacity(44 + data_len as usize);
    b.extend_from_slice(b"RIFF");
    b.extend_from_slice(&(36 + data_len).to_le_bytes());
    b.extend_from_slice(b"WAVEfmt ");
    b.extend_from_slice(&16u32.to_le_bytes());
    b.extend_from_slice(&1u16.to_le_bytes());
    b.extend_from_slice(&ch.to_le_bytes());
    b.extend_from_slice(&rate.to_le_bytes());
    b.extend_from_slice(&(rate * ch as u32 * 2).to_le_bytes());
    b.extend_from_slice(&(ch * 2).to_le_bytes());
    b.extend_from_slice(&16u16.to_le_bytes());
    b.extend_from_slice(b"data");
    b.extend_from_slice(&data_len.to_le_bytes());
    for i in 0..frames {
        for c in 0..ch as usize {
            let v = (f(i, c).clamp(-1.0, 1.0) * 32767.0).round() as i16;
            b.extend_from_slice(&v.to_le_bytes());
        }
    }
    std::fs::write(path, b).unwrap();
}

fn tmp(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("plexhub-player-test-{}", std::process::id()));
    std::fs::create_dir_all(&d).unwrap();
    d.join(name)
}

fn track(path: &Path, id: u64, album: &str, rate: u32, ch: usize, edges: Edges) -> Track {
    let file = std::fs::File::open(path).unwrap();
    let voice = Voice::open(Box::new(file), "wav", 0.0, 0.0, rate, ch).unwrap();
    let req = TrackReq { id, url: path.to_string_lossy().into(), album_key: album.into(), ..Default::default() };
    let len_secs = voice.len.unwrap() as f64 / rate as f64;
    let info = Arc::new(Info::new(&req, &voice, Level::default(), None, len_secs));
    Track::new(req, voice, edges, Level::default(), info)
}

/// Runs the mixer to the end, returning every frame (interleaved) and the marks.
fn run(mix: &mut Mixer) -> (Vec<f32>, Vec<Mark>) {
    let mut all = Vec::new();
    let mut chunk = Vec::new();
    let mut pushed = 0u64;
    loop {
        let got = mix.produce(1000, pushed, &mut chunk);
        all.extend_from_slice(&chunk[..got * mix.ch]);
        pushed += got as u64;
        if got == 0 {
            break;
        }
    }
    (all, mix.marks.iter().cloned().collect())
}

#[test]
fn songs_join_with_no_gap() {
    let (a, b) = (tmp("gap-a.wav"), tmp("gap-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.25);
    wav(&b, 44_100, 22_050, |_, _| -0.25);
    let mut mix = Mixer::new(44_100, 2);
    mix.mode = Mode::Crossfade;
    mix.cur = Some(track(&a, 1, "album", 44_100, 2, Edges::default()));
    mix.next = Some(track(&b, 2, "album", 44_100, 2, Edges::default()));
    mix.replan();
    let (out, marks) = run(&mut mix);
    assert_eq!(out.len(), (44_100 + 22_050) * 2, "every frame of both songs, nothing more");
    assert!(out[..44_100 * 2].iter().all(|&x| (x - 0.25).abs() < 1e-3));
    assert!(out[44_100 * 2..].iter().all(|&x| (x + 0.25).abs() < 1e-3));
    // The second song starts exactly where the first ends; then nothing more.
    assert_eq!(marks[0].at, 44_100);
    assert_eq!(marks[0].info.as_ref().unwrap().req.id, 2);
    assert_eq!(marks[1].kind, MarkKind::End);
    assert_eq!(marks[1].at, 44_100 + 22_050);
}

#[test]
fn songs_join_with_no_gap_when_the_rate_is_converted() {
    let (a, b) = (tmp("rate-a.wav"), tmp("rate-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.25);
    wav(&b, 44_100, 30_000, |_, _| 0.25);
    let mut mix = Mixer::new(48_000, 2);
    mix.mode = Mode::Gapless;
    mix.cur = Some(track(&a, 1, "", 48_000, 2, Edges::default()));
    mix.next = Some(track(&b, 2, "", 48_000, 2, Edges::default()));
    mix.replan();
    let (out, marks) = run(&mut mix);
    let la = (44_100u64 * 48_000 + 22_050) / 44_100;
    let lb = (30_000u64 * 48_000 + 22_050) / 44_100;
    assert_eq!(out.len() as u64, (la + lb) * 2);
    // The second song takes over the converter with the first one's last moments still in it
    // (up to a chunk and a half, ~35 ms), so "now playing" switches that much early.
    assert!(marks[0].at <= la && marks[0].at + 2400 > la, "{} vs {la}", marks[0].at);
    // A steady level straight through the join: no dip, no click.
    let left: Vec<f32> = out.iter().step_by(2).copied().collect();
    let join = la as usize;
    for (i, &x) in left[join - 3000..join + 3000].iter().enumerate() {
        assert!((x - 0.25).abs() < 0.01, "frame {} = {x}", join - 3000 + i);
    }
    // And it still ends cleanly.
    assert!((left[left.len() - 3000] - 0.25).abs() < 0.01);
}

#[test]
fn a_held_tail_still_plays_when_nothing_follows() {
    let (a, b) = (tmp("tail-a.wav"), tmp("tail-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.25);
    wav(&b, 44_100, 44_100, |_, _| 0.25);
    let mut mix = Mixer::new(48_000, 2);
    mix.mode = Mode::Gapless;
    mix.cur = Some(track(&a, 1, "", 48_000, 2, Edges::default()));
    mix.next = Some(track(&b, 2, "", 48_000, 2, Edges::default()));
    mix.replan();
    // The UI changes its mind: nothing next after all.
    mix.next = None;
    mix.replan();
    let (out, marks) = run(&mut mix);
    assert_eq!(out.len() as u64, ((44_100u64 * 48_000 + 22_050) / 44_100) * 2);
    assert_eq!(marks[0].kind, MarkKind::End);
}

#[test]
fn crossfade_overlaps_by_the_planned_length() {
    let (a, b) = (tmp("xf-a.wav"), tmp("xf-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.5);
    wav(&b, 44_100, 44_100, |_, _| -0.5);
    let mut mix = Mixer::new(44_100, 2);
    mix.mode = Mode::Crossfade;
    mix.max_secs = 0.2;
    mix.cur = Some(track(&a, 1, "one", 44_100, 2, Edges::default()));
    mix.next = Some(track(&b, 2, "two", 44_100, 2, Edges::default()));
    mix.replan();
    let overlap = (0.2 * 44_100.0) as usize;
    let (out, marks) = run(&mut mix);
    assert_eq!(out.len(), (44_100 * 2 - overlap) * 2);
    // "Now playing" switches when the overlap starts.
    assert_eq!(marks[0].at as usize, 44_100 - overlap);
    // Halfway through, both play at about 0.707 (equal power).
    let mid = (44_100 - overlap / 2) * 2;
    let expect = 0.5 * std::f32::consts::FRAC_1_SQRT_2 - 0.5 * std::f32::consts::FRAC_1_SQRT_2;
    assert!((out[mid] - expect).abs() < 0.01, "{}", out[mid]);
    // Just after the overlap it's the second song alone.
    assert!((out[(44_100 + 10) * 2] + 0.5).abs() < 1e-3);
}

#[test]
fn sweet_fade_starts_as_the_song_fades_out() {
    let (a, b) = (tmp("sw-a.wav"), tmp("sw-b.wav"));
    wav(&a, 44_100, 44_100 * 4, |_, _| 0.3);
    wav(&b, 44_100, 44_100 * 4, |_, _| -0.3);
    // The first song goes quiet over its last 1.5 seconds; the second starts loud.
    let fading = Edges::from_plex("-50 0;5 0.1;", "-50 0.1;-30 1.0;-15 1.4;-2 1.6;5 3.0;");
    let loud = Edges::from_plex("-50 0;5 0.05;", "-50 0.1;5 0.2;");
    let mut mix = Mixer::new(44_100, 2);
    mix.mode = Mode::Sweet;
    mix.max_secs = 8.0;
    mix.cur = Some(track(&a, 1, "x", 44_100, 2, fading));
    mix.next = Some(track(&b, 2, "y", 44_100, 2, loud));
    mix.replan();
    let start = mix.fade_start.expect("a planned overlap");
    let overlap = (44_100 * 4 - start as usize) as f64 / 44_100.0;
    assert!(overlap > 1.3 && overlap < 1.7, "{overlap}");
    let (_, marks) = run(&mut mix);
    assert_eq!(marks[0].at, start);
}

#[test]
fn same_album_never_fades() {
    let (a, b) = (tmp("al-a.wav"), tmp("al-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.1);
    wav(&b, 44_100, 44_100, |_, _| 0.1);
    let mut mix = Mixer::new(44_100, 2);
    mix.mode = Mode::Crossfade;
    mix.cur = Some(track(&a, 1, "live", 44_100, 2, Edges::default()));
    mix.next = Some(track(&b, 2, "live", 44_100, 2, Edges::default()));
    mix.replan();
    assert!(mix.fade_start.is_none());
    let (out, _) = run(&mut mix);
    assert_eq!(out.len(), 44_100 * 2 * 2);
}

#[test]
fn seeking_lands_on_the_exact_sample() {
    let a = tmp("seek.wav");
    wav(&a, 44_100, 44_100 * 3, |i, _| (i % 1000) as f32 / 1000.0 * 0.5);
    let file = std::fs::File::open(&a).unwrap();
    let mut v = Voice::open(Box::new(file), "wav", 0.0, 0.0, 44_100, 2).unwrap();
    v.seek(1.5).unwrap();
    let mut buf = vec![0.0f32; 20];
    assert_eq!(v.read(&mut buf), 10);
    let i = 66_150usize;
    let want = (i % 1000) as f32 / 1000.0 * 0.5;
    assert!((buf[0] - want).abs() < 1e-3, "{} vs {want}", buf[0]);
    assert_eq!(v.pos, 66_160);
    // Opening part-way through does the same.
    let file = std::fs::File::open(&a).unwrap();
    let mut w = Voice::open(Box::new(file), "wav", 2.0, 0.0, 44_100, 2).unwrap();
    w.read(&mut buf);
    let want = (88_200 % 1000) as f32 / 1000.0 * 0.5;
    assert!((buf[0] - want).abs() < 1e-3);
}

#[test]
fn stereo_plays_on_the_front_pair_of_a_surround_output() {
    let a = tmp("surround.wav");
    wav(&a, 48_000, 4800, |_, c| if c == 0 { 0.4 } else { -0.2 });
    let file = std::fs::File::open(&a).unwrap();
    let mut v = Voice::open(Box::new(file), "wav", 0.0, 0.0, 48_000, 8).unwrap();
    let mut buf = vec![0.0f32; 8 * 100];
    assert_eq!(v.read(&mut buf), 100);
    let f = &buf[8 * 50..8 * 51];
    assert!((f[0] - 0.4).abs() < 1e-3 && (f[1] + 0.2).abs() < 1e-3);
    assert!(f[2..].iter().all(|&x| x == 0.0));
}

#[test]
fn the_visualizer_sees_a_tone_where_it_is() {
    let mut viz = Viz::new();
    // 1 kHz at 48 kHz: bin 1000 / (48000 / 4096) ≈ 85.
    let s: Vec<f32> = (0..VIZ_LEN).map(|i| (i as f32 * 2.0 * std::f32::consts::PI * 1000.0 / 48_000.0).sin() * 0.5).collect();
    let mut f = Vec::new();
    for _ in 0..20 {
        f = viz.frame(&s);
    }
    let peak = (0..2048).max_by_key(|&k| f[k]).unwrap();
    assert!((84..=86).contains(&peak), "{peak}");
    assert!(f[peak] > 200 && f[600] < 40);
    assert_eq!(f.len(), 2048 + 4096);
}

#[test]
fn soft_clip_leaves_normal_levels_alone() {
    assert_eq!(soft_clip(0.5), 0.5);
    assert_eq!(soft_clip(-0.9), -0.9);
    assert!(soft_clip(1.8) <= 1.0 && soft_clip(1.8) > 0.95);
    assert!(soft_clip(0.97) < 0.97 && soft_clip(0.97) > 0.95);
    assert!(soft_clip(-3.0) >= -1.0);
}

#[test]
fn songs_play_at_their_level() {
    let (a, b) = (tmp("lvl-a.wav"), tmp("lvl-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.25);
    wav(&b, 44_100, 44_100, |_, _| 0.25);
    // Plex says: song a 10 dB too loud (so -6 dB with the 4 dB preamp), album 4 dB too loud (0 dB).
    let level = Level { gain: Some(-10.0), album_gain: Some(-4.0), peak: Some(1.0), album_peak: Some(1.0) };
    let with = |path: &Path, id: u64, in_album: bool| {
        let mut t = track(path, id, "x", 44_100, 2, Edges::default());
        t.level = level;
        t.req.in_album = in_album;
        t
    };
    let half = 0.25 * 10f32.powf(-6.0 / 20.0);
    let mut mix = Mixer::new(44_100, 2);
    mix.mode = Mode::Gapless;
    mix.cur = Some(with(&a, 1, false));
    mix.next = Some(with(&b, 2, true));
    mix.replan();
    let (out, _) = run(&mut mix);
    assert_eq!(out.len(), 2 * 44_100 * 2);
    // Auto: song a alone at its own level, song b (part of its album) at the album's.
    assert!(out[..44_100 * 2].iter().all(|&x| (x - half).abs() < 1e-3), "{}", out[0]);
    assert!(out[44_100 * 2..].iter().all(|&x| (x - 0.25).abs() < 1e-3), "{}", out[44_100 * 2]);

    // Off: as they are.
    let mut mix = Mixer::new(44_100, 2);
    mix.level_mode = LevelMode::Off;
    mix.cur = Some(with(&a, 1, false));
    let (out, _) = run(&mut mix);
    assert!(out.iter().all(|&x| (x - 0.25).abs() < 1e-3));
}

#[test]
fn a_smaller_copy_is_played_when_wanted() {
    let (orig, small) = (tmp("q-orig.wav"), tmp("q-small.wav"));
    wav(&orig, 44_100, 44_100, |_, _| 0.25);
    wav(&small, 44_100, 22_050, |_, _| 0.25);
    let path = |p: &Path| p.to_string_lossy().into_owned();
    let client = Client::new();
    let half = |v: &Voice| v.len.unwrap() == 22_050;
    let mut req = TrackReq { url: path(&orig), fallback_url: path(&small), ..Default::default() };
    let (v, why) = open_track(&Net::plain(&client), &req, 0.0, 44_100, 2).unwrap();
    assert!(!half(&v) && why.is_none(), "the original unless asked");
    req.kbps = 192;
    let (v, why) = open_track(&Net::plain(&client), &req, 0.0, 44_100, 2).unwrap();
    assert!(half(&v) && v.desc == "MP3 192" && why.as_deref() == Some(""));
    // Plex can't make it: the original.
    req.fallback_url = path(&tmp("q-none.wav"));
    let (v, why) = open_track(&Net::plain(&client), &req, 0.0, 44_100, 2).unwrap();
    assert!(!half(&v) && why.is_none());
    req.url.clear();
    assert!(open_track(&Net::plain(&client), &req, 0.0, 44_100, 2).is_err());
}

#[test]
fn a_song_played_as_it_is_keeps_its_loudest_samples() {
    let p = tmp("full.wav");
    let f = |i: usize, _: usize| if i % 100 < 50 { 1.0 } else { -0.99 };
    wav(&p, 44_100, 4410, f);
    let play = |rate: u32, ch: usize, level: Level| {
        let mut mix = Mixer::new(rate, ch);
        mix.level_mode = LevelMode::Song;
        let mut t = track(&p, 1, "", rate, ch, Edges::default());
        t.level = level;
        mix.cur = Some(t);
        run(&mut mix).0
    };
    let file: Vec<f32> = (0..4410 * 2).map(|i| (f(i / 2, 0) * 32767.0f32).round() / 32768.0).collect();
    assert_eq!(play(44_100, 2, Level::default()), file, "every sample as in the file");
    // Turned down it stays clear of full scale too; turned up, or at another rate, it's limited.
    let half = play(44_100, 2, Level { gain: Some(-10.02), ..Default::default() });
    assert!(half.iter().zip(&file).all(|(a, b)| (a - b * 0.5).abs() < 1e-3));
    assert!(play(44_100, 2, Level { gain: Some(6.0), ..Default::default() }).iter().all(|x| x.abs() <= 1.0));
    assert!(play(48_000, 2, Level::default()).iter().all(|x| x.abs() <= 1.0));
}

#[test]
fn the_signal_is_what_the_file_is() {
    let p = tmp("signal.wav");
    wav(&p, 96_000, 960, |_, _| 0.1);
    let t = track(&p, 1, "", 48_000, 2, Edges::default());
    let s = &t.info.signal;
    assert_eq!((s.codec.as_str(), s.rate, s.bits, s.channels, s.local), ("PCM", 96_000, 16, 2, true));
    let far = TrackReq { url: "https://x/1.wav".into(), ..Default::default() };
    assert!(!Info::new(&far, &t.voice, Level::default(), None, 1.0).signal.local);
    // A conversion always comes from the server.
    assert!(!Info::new(&t.req, &t.voice, Level::default(), Some(String::new()), 1.0).signal.local);
}

/// A made-up song in both ears, in a file.
fn beat_song(name: &str, bpm: f64, first: f64) -> PathBuf {
    let p = tmp(name);
    let x = mix::tests::song(44_100, 60.0, bpm, first, &[220.0, 261.63, 329.63]);
    wav(&p, 44_100, x.len(), |i, _| x[i]);
    p
}

/// When the kicks fall: in seconds, by the loudness of the lowest notes.
fn kicks(x: &[f32], rate: f64) -> Vec<f64> {
    let (mut low, mut env, mut was, mut last) = (0.0f64, 0.0f64, 0.0f64, -1.0f64);
    let mut out = Vec::new();
    for (i, v) in x.iter().enumerate() {
        low += (*v as f64 - low) * 0.02;
        env = low.abs().max(env * 0.9995);
        let t = i as f64 / rate;
        if env > 0.1 && was <= 0.1 && t - last > 0.3 {
            out.push(t);
            last = t;
        }
        was = env;
    }
    out
}

#[test]
fn a_mixed_song_keeps_time_with_the_next() {
    let (a, b) = (beat_song("mix-a.wav", 124.0, 0.5), beat_song("mix-b.wav", 120.0, 0.25));
    let client = Client::new();
    let hear = |p: &Path| mix::facts_of(&listen(&client, &TrackReq { url: p.to_string_lossy().into(), ..Default::default() }).unwrap()).unwrap();
    let (fa, fb) = (hear(&a), hear(&b));
    assert!((fa.len - 60.0).abs() < 0.01 && fa.tail.sure && fb.head.sure, "{fa:?} {fb:?}");
    let h = mix::handover(&fa, &fb, mix::Ask::default()).unwrap();
    let mut mix = Mixer::new(48_000, 2);
    mix.cur = Some(track(&a, 1, "same", 48_000, 2, Edges::default()));
    let mut next = track(&b, 2, "same", 48_000, 2, Edges::default());
    next.voice.seek(h.in_at).unwrap();
    next.handover = Some(h);
    mix.next = Some(next);
    mix.replan();
    let (out, marks) = run(&mut mix);
    let r = 48_000.0;
    assert_eq!(marks[0].info.as_ref().unwrap().req.id, 2);
    assert!((marks[0].at as f64 / r - h.out_at).abs() < 0.001 && (marks[0].pos as f64 / r - h.in_at).abs() < 0.001);
    // As long as the first up to there and the second from there.
    let secs = out.len() as f64 / 2.0 / r;
    assert!((secs - (h.out_at + 60.0 - h.in_at)).abs() < 0.01, "{secs}");
    // Through the mix and after it, the beats fall where the second song's do.
    let left: Vec<f32> = out.iter().step_by(2).copied().collect();
    let k = kicks(&left[(h.out_at * r) as usize..], r);
    let heavy: Vec<f64> = k.into_iter().filter(|t| *t < h.secs + 8.0).collect();
    assert!(heavy.len() > 20, "{heavy:?}");
    for t in &heavy {
        let into = (t + h.in_at - 0.25).rem_euclid(0.5);
        assert!(into < 0.05 || into > 0.45, "a beat at {t} is {into} into one: {heavy:?}");
    }
    assert!(out.iter().all(|x| x.abs() <= 1.0));
}

#[test]
fn songs_to_be_mixed_that_are_unknown_fade_and_off_just_follows() {
    let (a, b) = (tmp("unk-a.wav"), tmp("unk-b.wav"));
    wav(&a, 44_100, 44_100, |_, _| 0.5);
    wav(&b, 44_100, 44_100, |_, _| -0.5);
    for (style, frames) in [(mix::Style::Auto, 88_200 - 8820), (mix::Style::Off, 88_200)] {
        let mut m = Mixer::new(44_100, 2);
        m.mode = Mode::Gapless;
        m.max_secs = 0.2;
        m.cur = Some(track(&a, 1, "one", 44_100, 2, Edges::default()));
        let mut next = track(&b, 2, "one", 44_100, 2, Edges::default());
        next.req.mix = Some(mix::Ask { style, ..Default::default() });
        m.next = Some(next);
        m.replan();
        assert_eq!(run(&mut m).0.len() / 2, frames, "{style:?}");
    }
}

/// A Plex server with one 60-second song at every address, that can go away and come back: files
/// at /file/, and conversions at /live/ (sent without a length, from a second when asked).
struct FakePlex {
    addr: String,
    st: Arc<Mutex<FakeState>>,
}

#[derive(Default)]
struct FakeState {
    down: bool,
    /// Answers "503" instead.
    starting: bool,
    /// Goes away this many bytes into song 1.
    break_at: Option<usize>,
    asked: Vec<String>,
}

const SONG_SECS: usize = 60;

impl FakePlex {
    fn new() -> FakePlex {
        let path = tmp(&format!("dropout-{}.wav", FAKES.fetch_add(1, Ordering::SeqCst)));
        wav(&path, 44_100, 44_100 * SONG_SECS, |i, _| (i / 44_100) as f32 / 100.0);
        let song = Arc::new(std::fs::read(&path).unwrap());
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = format!("http://{}", l.local_addr().unwrap());
        let st = Arc::new(Mutex::new(FakeState::default()));
        let s2 = st.clone();
        std::thread::spawn(move || {
            for c in l.incoming().flatten() {
                let (st, song) = (s2.clone(), song.clone());
                std::thread::spawn(move || {
                    let _ = FakePlex::answer(c, &st, &song);
                });
            }
        });
        FakePlex { addr, st }
    }

    fn answer(mut c: std::net::TcpStream, st: &Mutex<FakeState>, song: &[u8]) -> std::io::Result<()> {
        use std::io::{Read, Write};
        let mut head = Vec::new();
        let mut b = [0u8; 1];
        while !head.ends_with(b"\r\n\r\n") {
            if c.read(&mut b)? == 0 {
                return Ok(());
            }
            head.push(b[0]);
        }
        let head = String::from_utf8_lossy(&head).to_lowercase();
        let path = head.split(' ').nth(1).unwrap_or("").to_string();
        {
            let mut s = st.lock().unwrap();
            if s.down {
                return Ok(()); // (hangs up)
            }
            s.asked.push(path.clone());
            if s.starting {
                return c.write_all(b"HTTP/1.1 503 Starting\r\ncontent-length: 0\r\nconnection: close\r\n\r\n");
            }
        }
        if path.contains("gone") {
            return c.write_all(b"HTTP/1.1 404 Not Found\r\ncontent-length: 0\r\nconnection: close\r\n\r\n");
        }
        let live = path.starts_with("/live/");
        let mut body = song.to_vec();
        let mut from = 0;
        if live {
            let secs: usize = path.split("offset=").nth(1).and_then(|s| s.parse().ok()).unwrap_or(0);
            body.drain(44..44 + secs * 44_100 * 4);
            write!(c, "HTTP/1.1 200 OK\r\ncontent-type: audio/wav\r\ntransfer-encoding: chunked\r\nconnection: close\r\n\r\n")?;
        } else {
            from = head.split("bytes=").nth(1).and_then(|s| s.split('-').next()?.parse().ok()).unwrap_or(0);
            let n = body.len();
            write!(c, "HTTP/1.1 206 Partial\r\ncontent-range: bytes {from}-{}/{n}\r\ncontent-length: {}\r\nconnection: close\r\n\r\n", n - 1, n - from)?;
        }
        for (i, part) in body[from..].chunks(32 * 1024).enumerate() {
            {
                let mut s = st.lock().unwrap();
                if path.contains("/1.") && s.break_at.is_some_and(|b| from + i * 32 * 1024 >= b) {
                    s.break_at = None;
                    s.down = true;
                }
                if s.down {
                    return Ok(());
                }
            }
            if live {
                write!(c, "{:x}\r\n", part.len())?;
            }
            c.write_all(part)?;
            if live {
                c.write_all(b"\r\n")?;
            }
        }
        if live {
            c.write_all(b"0\r\n\r\n")?;
        }
        Ok(())
    }

    fn set(&self, f: impl FnOnce(&mut FakeState)) {
        f(&mut self.st.lock().unwrap());
    }

    fn song(&self, id: u64, kind: &str) -> TrackReq {
        let url = format!("{}/{kind}/{id}.wav", self.addr);
        let (url, fallback_url) = if kind == "live" { (String::new(), url) } else { (url, String::new()) };
        TrackReq { id, url, fallback_url, duration: SONG_SECS as f64, ..Default::default() }
    }
}

static FAKES: AtomicU64 = AtomicU64::new(0);

/// A player with the pretend sound card, and every state it told the page: (song, state, lost).
fn pretend_player(relink: source::Relink) -> (Player, Arc<Mutex<Vec<(u64, String, bool)>>>) {
    let told = Arc::new(Mutex::new(Vec::new()));
    let t2 = told.clone();
    let emit: EmitFn = Arc::new(move |_, v| {
        let now = (v["id"].as_u64().unwrap(), v["state"].as_str().unwrap().to_string(), v["lost"].as_bool().unwrap());
        let mut t = t2.lock().unwrap();
        if t.last() != Some(&now) {
            t.push(now);
        }
    });
    let p = Player::start(Net { relink, ..Net::plain(&Client::new()) }, Arc::new(|_| None), Arc::new(|_, _| None), emit);
    p.set_output(Some(output::TEST.into()));
    p.set_options("gapless", 0.0);
    (p, told)
}

fn wait_for(p: &Player, what: &str, ok: impl Fn(&Status) -> bool) -> Status {
    let end = Instant::now() + Duration::from_secs(40);
    loop {
        let s = p.status();
        if ok(&s) {
            return s;
        }
        assert!(Instant::now() < end, "{what}: {s:?}");
        std::thread::sleep(Duration::from_millis(2));
    }
}

fn as_is() -> source::Relink {
    Arc::new(|u| u.to_string())
}

/// Plays into a break, waits there, and has the server come back.
fn breaks_and_carries_on(kind: &str) {
    let plex = FakePlex::new();
    plex.set(|s| s.break_at = Some(3_000_000)); // 17 seconds in
    let (p, told) = pretend_player(as_is());
    p.load(plex.song(1, kind), 0.0, true, Some(plex.song(2, kind)));
    let at = wait_for(&p, "it waits", |s| s.state == "loading" && s.lost && s.pos > 5.0).pos;
    assert!(at > 13.0 && at < 17.1, "what had arrived has played: {at}");
    std::thread::sleep(Duration::from_millis(2500));
    let s = p.status();
    assert!(s.id == 1 && s.state == "loading" && s.lost && (s.pos - at).abs() < 0.01, "it stays there: {s:?}");
    // It still does as it's told.
    p.pause();
    p.play();
    plex.set(|s| s.down = false);
    let s = wait_for(&p, "it goes on", |s| s.state == "playing");
    assert!(s.id == 1 && s.pos > at - 1.1 && s.pos < at + 1.5, "from {at}: {s:?}");
    wait_for(&p, "and on to the next", |s| s.id == 2 && s.state == "playing");
    let told = told.lock().unwrap();
    assert!(told.iter().all(|t| t.1 != "error" && t.1 != "ended"), "{told:?}");
}

#[test]
fn a_song_carries_on_where_it_was_when_the_server_is_back() {
    breaks_and_carries_on("file");
}

#[test]
fn so_does_one_plex_converts() {
    breaks_and_carries_on("live");
}

#[test]
fn a_song_started_with_the_server_away_waits_for_it() {
    let plex = FakePlex::new();
    plex.set(|s| s.down = true);
    let (p, told) = pretend_player(as_is());
    p.load(plex.song(1, "file"), 20.0, true, Some(plex.song(2, "file")));
    wait_for(&p, "it waits", |s| s.state == "loading" && s.lost);
    // Jumping elsewhere meanwhile is fine; and while the server starts, it isn't ready.
    p.seek(30.0);
    plex.set(|s| (s.down, s.starting) = (false, true));
    std::thread::sleep(Duration::from_millis(2500));
    assert_eq!(p.status().state, "loading");
    plex.set(|s| s.starting = false);
    let s = wait_for(&p, "it plays", |s| s.state == "playing");
    assert!(s.id == 1 && s.pos >= 30.0 && s.pos < 32.0, "{s:?}");
    wait_for(&p, "the next is ready after all", |s| s.ready || s.id == 2);
    assert!(told.lock().unwrap().iter().all(|t| t.1 != "error"));
    // A song that isn't there is still an error, at once.
    p.load(TrackReq { id: 3, url: format!("{}/file/gone.wav", plex.addr), ..Default::default() }, 0.0, true, None);
    let s = wait_for(&p, "it says so", |s| s.id == 3 && s.state == "error");
    assert!(!s.lost && s.error.contains("404"), "{s:?}");
}

#[test]
fn says_when_the_next_song_cannot_be_had() {
    let plex = FakePlex::new();
    plex.set(|s| s.down = true);
    let file = tmp("here.wav");
    wav(&file, 44_100, 44_100 * 5, |_, _| 0.1);
    let here = |id| TrackReq { id, url: file.to_string_lossy().into_owned(), duration: 5.0, ..Default::default() };
    let (p, _) = pretend_player(as_is());
    p.load(here(1), 0.0, true, Some(plex.song(2, "file")));
    wait_for(&p, "the next is out of reach", |s| s.id == 1 && s.state == "playing" && s.next_lost && !s.lost);
    // Another one is, instead.
    p.set_next(Some(here(3)));
    wait_for(&p, "that one is ready", |s| s.ready && !s.next_lost);
    wait_for(&p, "and follows", |s| s.id == 3 && s.state == "playing");
    // It's tried until the server is back.
    p.set_next(Some(plex.song(4, "file")));
    wait_for(&p, "out of reach", |s| s.next_lost);
    plex.set(|s| s.down = false);
    wait_for(&p, "there after all", |s| s.ready && !s.next_lost);
}

#[test]
fn a_song_follows_the_server_to_another_address() {
    let (old, new) = (FakePlex::new(), FakePlex::new());
    old.set(|s| s.break_at = Some(3_000_000));
    let (from, to) = (old.addr.clone(), new.addr.clone());
    let (p, _) = pretend_player(Arc::new(move |u| u.replace(&from, &to)));
    p.load(old.song(1, "file"), 0.0, true, None);
    let at = wait_for(&p, "it waits", |s| s.state == "loading" && s.lost && s.pos > 5.0).pos;
    let s = wait_for(&p, "it goes on", |s| s.state == "playing" && s.pos > at + 0.5);
    assert!(s.id == 1 && s.pos < at + 2.0, "{s:?}");
    assert!(!new.st.lock().unwrap().asked.is_empty());
    // Jumping past what's here with nobody there: it waits at the new spot.
    new.set(|s| s.down = true);
    p.seek(1.0);
    wait_for(&p, "it's back at the start", |s| s.pos < 5.0);
}
