//! Song lyrics for the full-screen player: synced (a time for each line) whenever possible.
//!
//! Looked for in this order, stopping at the first synced lyrics (the player asks for steps 1 and 2
//! first, so what they find shows at once, then for step 3):
//! 1. Plex: the lyrics it has for the song, from an .lrc or .txt file beside it or from LyricFind
//!    (Plex Pass). Plex lists them as streams of type 4 on the song's file.
//! 2. The song's file, when it's in the library folder on this PC (Windows): an .lrc or .txt file
//!    with the same name beside it, or lyrics saved in its tags.
//! 3. LRCLIB (lrclib.net), a free, open lyrics library, unless that's turned off in Settings. It's
//!    sent the song's title, artist, album and length.
//!
//! Plain lyrics found on the way are kept in case nothing synced turns up.
//!
//! Downloaded songs keep theirs beside their files (see offline.rs), for when there's no connection.

use crate::plex::{s, PlexTrack};
use crate::{util, Core};
use anyhow::{bail, Context, Result};
use lofty::config::ParseOptions;
use lofty::prelude::*;
use lofty::probe::Probe;
use lofty::tag::ItemKey;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::path::Path;
use std::time::Duration;

pub(crate) const LRCLIB: &str = "https://lrclib.net/api";
/// A lookup that takes longer than this isn't worth waiting for: the song is already playing.
const TIMEOUT: Duration = Duration::from_secs(12);
/// Songs whose lyrics are remembered for this session.
const CACHE_MAX: usize = 300;
/// Lyrics files bigger than this aren't lyrics.
const MAX_FILE: u64 = 512 * 1024;

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
pub struct LyricLine {
    /// When the line starts, in milliseconds from the start of the song (synced lyrics only).
    pub ms: Option<u64>,
    /// Empty for a break between verses in synced lyrics, or a blank line in plain ones.
    pub text: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(default)]
pub struct Lyrics {
    pub lines: Vec<LyricLine>,
    pub synced: bool,
    /// A song with no words (LRCLIB marks these).
    pub instrumental: bool,
    /// Where they came from, for the credit under them ("Lyrics from …").
    pub source: String,
}

/// The song to find lyrics for, as the player has it.
#[derive(Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct LyricsQuery {
    /// Plex ratingKey.
    pub key: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    /// Seconds.
    pub duration: f64,
    pub local_path: String,
    pub in_library: bool,
}

impl From<&PlexTrack> for LyricsQuery {
    fn from(t: &PlexTrack) -> Self {
        LyricsQuery {
            key: t.key.clone(),
            title: t.title.clone(),
            artist: t.artist.clone(),
            album: t.album.clone(),
            duration: t.duration as f64,
            local_path: t.local_path.clone(),
            in_library: t.in_library,
        }
    }
}

/// What answers at the server's address isn't Plex (a Wi-Fi sign-in page, say).
#[derive(Debug)]
struct NotPlex;
impl std::fmt::Display for NotPlex {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str("Plex sent something unexpected")
    }
}
impl std::error::Error for NotPlex {}

/// The server couldn't be reached at all, so the next song can't be asked about either.
pub(crate) fn out_of_reach(e: &anyhow::Error) -> bool {
    e.chain().any(|c| c.is::<reqwest::Error>() || c.is::<NotPlex>())
}

impl Core {
    /// The song's lyrics, or None if none were found. Two steps, so what's at hand shows at once:
    /// `online` false looks in Plex and the song's file; `online` true asks LRCLIB (None when
    /// that's turned off in Settings). The player asks LRCLIB when the first step found nothing
    /// synced, and keeps the better of the two. An error when a lookup couldn't be made (Plex or
    /// LRCLIB out of reach) and nothing was found.
    pub fn track_lyrics(&self, q: &LyricsQuery, online: bool) -> Result<Option<Lyrics>> {
        if online && (!self.settings().lyrics_online || q.title.trim().is_empty() || q.artist.trim().is_empty()) {
            return Ok(None);
        }
        let id = if q.key.is_empty() { format!("{}|{}|{}", q.artist, q.album, q.title).to_lowercase() } else { q.key.clone() };
        let cache_key = format!("{}|{id}", if online { "lrclib" } else { "plex" });
        if let Some(hit) = util::lock(&self.lyrics_cache).get(&cache_key) {
            return Ok(hit.clone());
        }
        let found = if online {
            self.lrclib_lyrics(q)?
        } else {
            let (best, error) = self.lyrics_at_hand(q, false);
            if let Some(e) = error {
                if let Some(l) = &best {
                    self.offline_lyrics_found(q, l, false);
                }
                // Plex out of reach: not remembered, so the next look asks it again.
                return if best.is_some() { Ok(best) } else { Err(e) };
            }
            best
        };
        if let Some(l) = &found {
            self.offline_lyrics_found(q, l, online);
        }
        let mut c = util::lock(&self.lyrics_cache);
        if c.len() >= CACHE_MAX {
            c.clear();
        }
        c.insert(cache_key, found.clone());
        Ok(found)
    }

    /// The lyrics Plex or the song's file has, and why Plex couldn't be asked, if it couldn't.
    /// `check_title`: see plex_lyrics.
    pub(crate) fn lyrics_at_hand(&self, q: &LyricsQuery, check_title: bool) -> (Option<Lyrics>, Option<anyhow::Error>) {
        let mut best: Option<Lyrics> = None;
        let mut error = None;
        if !q.key.is_empty() {
            match self.plex_lyrics(&q.key, check_title.then_some(q.title.as_str())) {
                Ok(l) => keep(&mut best, l),
                Err(e) => error = Some(e),
            }
        }
        if !synced(&best) && q.in_library && !q.local_path.is_empty() && !cfg!(target_os = "android") {
            keep(&mut best, file_lyrics(Path::new(&q.local_path)));
        }
        (best, error)
    }

    /// Plex's lyrics for the song (key = ratingKey), synced ones first. With `title`, only if that's
    /// what Plex calls it: another server has other songs under the same numbers.
    fn plex_lyrics(&self, key: &str, title: Option<&str>) -> Result<Option<Lyrics>> {
        let v = self.plex_get(&format!("/library/metadata/{key}"), &[("includeLyrics", "1".into())])?;
        if !v["MediaContainer"].is_object() {
            return Err(NotPlex.into());
        }
        let meta = &v["MediaContainer"]["Metadata"][0];
        if title.is_some_and(|t| t != s(&meta["title"])) {
            bail!("Plex has another song under that number");
        }
        let mut streams: Vec<&Value> = meta["Media"]
            .as_array()
            .into_iter()
            .flatten()
            .flat_map(|m| m["Part"].as_array().into_iter().flatten())
            .flat_map(|p| p["Stream"].as_array().into_iter().flatten())
            .filter(|x| s(&x["streamType"]) == "4")
            .collect();
        streams.sort_by_key(|x| !stream_timed(x));
        let mut best = None;
        let mut failed = None;
        for st in streams {
            let path = match s(&st["key"]) {
                k if !k.is_empty() => k,
                _ => match s(&st["id"]) {
                    id if !id.is_empty() => format!("/library/streams/{id}"),
                    _ => continue,
                },
            };
            let body = match self.plex_text(&path, TIMEOUT) {
                Ok(b) => b,
                Err(e) => {
                    failed = Some(e);
                    continue;
                }
            };
            let mut l = parse_any(&body);
            if l.lines.is_empty() {
                continue;
            }
            l.source = if s(&st["provider"]).to_lowercase().contains("lyricfind") { "LyricFind, through Plex".into() } else { "Plex".into() };
            keep(&mut best, Some(l));
            if synced(&best) {
                break;
            }
        }
        // Lyrics that couldn't be read aren't the same as none.
        match failed {
            Some(e) if best.is_none() => Err(e),
            _ => Ok(best),
        }
    }

    /// LRCLIB: the exact song (title, artist, album and length) first, then a search by title
    /// and artist for the closest in length.
    pub(crate) fn lrclib_lyrics(&self, q: &LyricsQuery) -> Result<Option<Lyrics>> {
        let mut best = None;
        let secs = q.duration.round() as u64;
        if secs > 0 && !q.album.trim().is_empty() {
            let secs = secs.to_string();
            let resp = self
                .http
                .get(format!("{}/get", self.lrclib))
                .timeout(TIMEOUT)
                .query(&[
                    ("track_name", q.title.trim()),
                    ("artist_name", q.artist.trim()),
                    ("album_name", q.album.trim()),
                    ("duration", secs.as_str()),
                ])
                .send()
                .context("Couldn't reach LRCLIB for lyrics")?;
            match resp.status().as_u16() {
                200 => {
                    let v: Value = resp.json().context("LRCLIB sent something unexpected")?;
                    keep(&mut best, lrclib_entry(&v));
                    if best.as_ref().is_some_and(|l| l.synced || l.instrumental) {
                        return Ok(best);
                    }
                }
                404 => {}
                code => bail!("LRCLIB answered {code}"),
            }
        }
        let resp = self
            .http
            .get(format!("{}/search", self.lrclib))
            .timeout(TIMEOUT)
            .query(&[("track_name", clean_title(&q.title).as_str()), ("artist_name", q.artist.trim())])
            .send()
            .context("Couldn't reach LRCLIB for lyrics")?;
        if !resp.status().is_success() {
            bail!("LRCLIB answered {}", resp.status().as_u16());
        }
        let v: Value = resp.json().context("LRCLIB sent something unexpected")?;
        // Within 4 seconds of the song's length (when it's known), synced first, then the closest.
        let mut found: Vec<(bool, f64, &Value)> = v
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|x| {
                let d = x["duration"].as_f64().unwrap_or(0.0);
                let off = if q.duration > 0.0 && d > 0.0 { (d - q.duration).abs() } else { 0.0 };
                let has_sync = x["syncedLyrics"].as_str().is_some_and(|t| !t.trim().is_empty());
                (off <= 4.0).then_some((has_sync, off, x))
            })
            .collect();
        found.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.total_cmp(&b.1)));
        for (_, _, x) in found.into_iter().take(5) {
            keep(&mut best, lrclib_entry(x));
            if synced(&best) {
                break;
            }
        }
        Ok(best)
    }
}

pub(crate) fn synced(l: &Option<Lyrics>) -> bool {
    l.as_ref().is_some_and(|l| l.synced)
}

/// Keep `found` if it's the first lyrics, or synced where the ones so far aren't.
pub(crate) fn keep(best: &mut Option<Lyrics>, found: Option<Lyrics>) {
    let Some(l) = found else { return };
    if l.lines.is_empty() && !l.instrumental {
        return;
    }
    let better = match best {
        None => true,
        Some(b) => l.synced && !b.synced,
    };
    if better {
        *best = Some(l);
    }
}

/// Plex marks synced lyrics as timed (LyricFind) or by their format (an .lrc file).
fn stream_timed(x: &Value) -> bool {
    x["timed"].as_bool() == Some(true)
        || s(&x["timed"]) == "1"
        || s(&x["codec"]).eq_ignore_ascii_case("lrc")
        || s(&x["format"]).eq_ignore_ascii_case("lrc")
}

/// One LRCLIB entry as lyrics.
fn lrclib_entry(v: &Value) -> Option<Lyrics> {
    let source = "LRCLIB".to_string();
    if v["instrumental"].as_bool() == Some(true) {
        return Some(Lyrics { instrumental: true, source, ..Default::default() });
    }
    if let Some(t) = v["syncedLyrics"].as_str().filter(|t| !t.trim().is_empty()) {
        let l = parse_lrc(t);
        if l.synced {
            return Some(Lyrics { source, ..l });
        }
    }
    let t = v["plainLyrics"].as_str().filter(|t| !t.trim().is_empty())?;
    let l = parse_lrc(t);
    let lines = l.lines.into_iter().map(|x| LyricLine { ms: None, ..x }).collect();
    Some(finish(lines, false)).map(|l| Lyrics { source, ..l })
}

/// The title without what a lyrics search trips over: "(Remastered 2011)", " - 2009 Remaster",
/// "[Bonus Track]", "(feat. …)".
fn clean_title(title: &str) -> String {
    const NOISE: &[&str] = &["remaster", "feat.", "feat ", "ft.", "bonus", "version", "deluxe", "mono", "stereo", "explicit", "edit)"];
    let noisy = |s: &str| {
        let l = s.to_lowercase();
        NOISE.iter().any(|n| l.contains(n))
    };
    let mut t = title.trim().to_string();
    if let Some(i) = t.rfind(" - ") {
        if noisy(&t[i..]) {
            t.truncate(i);
        }
    }
    for (open, close) in [('(', ')'), ('[', ']')] {
        while let Some(a) = t.rfind(open) {
            let Some(b) = t[a..].find(close).map(|b| a + b) else { break };
            if !noisy(&format!("{})", &t[a + 1..b])) {
                break;
            }
            t.replace_range(a..=b, "");
        }
    }
    let t = t.split_whitespace().collect::<Vec<_>>().join(" ");
    if t.is_empty() { title.trim().to_string() } else { t }
}

/// Lyrics from the song's own file: an .lrc or .txt beside it with the same name, or its tags.
fn file_lyrics(song: &Path) -> Option<Lyrics> {
    let mut best = None;
    for ext in ["lrc", "txt"] {
        let p = song.with_extension(ext);
        let Ok(md) = std::fs::metadata(&p) else { continue };
        if !md.is_file() || md.len() > MAX_FILE {
            continue;
        }
        if let Ok(b) = std::fs::read(&p) {
            let l = parse_lrc(&decode_text(&b));
            keep(&mut best, Some(Lyrics { source: format!("{} beside the song", if ext == "lrc" { "an .lrc file" } else { "a .txt file" }), ..l }));
            if synced(&best) {
                return best;
            }
        }
    }
    let opts = ParseOptions::new().read_properties(false).read_cover_art(false);
    if let Ok(file) = Probe::open(song).and_then(|p| p.options(opts).read()) {
        for tag in file.tags() {
            if let Some(t) = tag.get_string(&ItemKey::Lyrics) {
                keep(&mut best, Some(Lyrics { source: "the song's tags".into(), ..parse_lrc(t) }));
            }
        }
    }
    best
}

/// A text file's contents: UTF-8 or UTF-16 (with a BOM), else Windows-1252 if it isn't UTF-8.
pub(crate) fn decode_text(b: &[u8]) -> String {
    let utf16 = |r: &[u8], be: bool| {
        let u: Vec<u16> = r.chunks_exact(2).map(|c| if be { u16::from_be_bytes([c[0], c[1]]) } else { u16::from_le_bytes([c[0], c[1]]) }).collect();
        String::from_utf16_lossy(&u)
    };
    if let Some(r) = b.strip_prefix(&[0xEF, 0xBB, 0xBF]) {
        return String::from_utf8_lossy(r).into_owned();
    }
    if let Some(r) = b.strip_prefix(&[0xFF, 0xFE]) {
        return utf16(r, false);
    }
    if let Some(r) = b.strip_prefix(&[0xFE, 0xFF]) {
        return utf16(r, true);
    }
    match std::str::from_utf8(b) {
        Ok(s) => s.to_string(),
        Err(_) => {
            // Windows-1252: Latin-1 plus curly quotes, dashes and the like in 0x80..0x9F.
            const HI: [char; 32] = [
                '€', '\u{81}', '‚', 'ƒ', '„', '…', '†', '‡', 'ˆ', '‰', 'Š', '‹', 'Œ', '\u{8d}', 'Ž', '\u{8f}',
                '\u{90}', '‘', '’', '“', '”', '•', '–', '—', '˜', '™', 'š', '›', 'œ', '\u{9d}', 'ž', 'Ÿ',
            ];
            b.iter().map(|&c| if (0x80..0xA0).contains(&c) { HI[(c - 0x80) as usize] } else { c as char }).collect()
        }
    }
}

/// Lyrics in any of the shapes Plex serves them: its JSON or XML (lines with their times), or the
/// lyrics file itself (LRC or plain text).
pub(crate) fn parse_any(body: &str) -> Lyrics {
    let t = body.trim_start_matches('\u{feff}').trim_start();
    if t.starts_with('{') {
        if let Some(l) = serde_json::from_str::<Value>(t).ok().and_then(|v| plex_json(&v)) {
            return l;
        }
    }
    if t.starts_with('<') {
        if let Some(l) = plex_xml(t) {
            return l;
        }
    }
    parse_lrc(t)
}

/// Adds a span of a line's words, with a space between spans unless one is there already.
fn join_span(line: &mut String, span: &str) {
    if !line.is_empty() && !span.is_empty() && !line.ends_with(char::is_whitespace) && !span.starts_with(char::is_whitespace) {
        line.push(' ');
    }
    line.push_str(span);
}

/// `{"MediaContainer": {"Lyrics": [{"Line": [{"startOffset": 1234, "Span": [{"text": "…"}]}]}]}}`
fn plex_json(v: &Value) -> Option<Lyrics> {
    let mc = &v["MediaContainer"];
    let ly = if mc["Lyrics"].is_array() { &mc["Lyrics"][0] } else { &mc["Lyrics"] };
    let lines = ly["Line"].as_array()?;
    let mut out = Vec::with_capacity(lines.len());
    let mut timed = false;
    for ln in lines {
        let mut text = String::new();
        match ln["Span"].as_array() {
            Some(spans) => spans.iter().for_each(|x| join_span(&mut text, &s(&x["text"]))),
            None => text = s(&ln["text"]),
        }
        let ms = ln["startOffset"].as_u64().or_else(|| s(&ln["startOffset"]).parse().ok());
        timed |= ms.is_some();
        out.push(LyricLine { ms, text: text.trim().to_string() });
    }
    Some(finish(out, timed))
}

/// `<Lyrics><Line startOffset="1234"><Span text="…"/></Line>…</Lyrics>`
fn plex_xml(x: &str) -> Option<Lyrics> {
    let mut out = Vec::new();
    let mut timed = false;
    for chunk in x.split("<Line").skip(1) {
        if !chunk.starts_with(|c: char| c.is_whitespace() || c == '>' || c == '/') {
            continue; // <Lines…> or another element whose name starts with "Line"
        }
        let head_end = chunk.find('>').unwrap_or(chunk.len());
        let head = &chunk[..head_end];
        let mut text = String::new();
        if !head.trim_end().ends_with('/') {
            let body = chunk.get(head_end + 1..).unwrap_or("").split("</Line>").next().unwrap_or("");
            for sp in body.split("<Span").skip(1) {
                join_span(&mut text, &xml_unescape(&xml_attr(&sp[..sp.find('>').unwrap_or(sp.len())], "text")));
            }
        }
        if text.is_empty() {
            text = xml_unescape(&xml_attr(head, "text"));
        }
        let ms = xml_attr(head, "startOffset").parse::<u64>().ok();
        timed |= ms.is_some();
        out.push(LyricLine { ms, text: text.trim().to_string() });
    }
    (!out.is_empty()).then(|| finish(out, timed))
}

/// An attribute's value in an XML start tag ("" if it isn't there).
fn xml_attr(head: &str, name: &str) -> String {
    let mut rest = head;
    while let Some(i) = rest.find(name) {
        let before = rest[..i].chars().last();
        let after = rest[i + name.len()..].trim_start();
        if before.is_some_and(char::is_whitespace) {
            if let Some(v) = after.strip_prefix('=') {
                let v = v.trim_start();
                if let Some(q) = v.chars().next().filter(|c| *c == '"' || *c == '\'') {
                    return v[1..].split(q).next().unwrap_or("").to_string();
                }
            }
        }
        rest = &rest[i + name.len()..];
    }
    String::new()
}

fn xml_unescape(v: &str) -> String {
    if !v.contains('&') {
        return v.to_string();
    }
    let mut out = String::with_capacity(v.len());
    let mut rest = v;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        rest = &rest[i..];
        let Some(end) = rest.find(';').filter(|e| *e <= 10) else {
            out.push('&');
            rest = &rest[1..];
            continue;
        };
        let ent = &rest[1..end];
        let ch = match ent {
            "amp" => Some('&'),
            "lt" => Some('<'),
            "gt" => Some('>'),
            "quot" => Some('"'),
            "apos" => Some('\''),
            _ => ent
                .strip_prefix("#x")
                .or_else(|| ent.strip_prefix("#X"))
                .and_then(|h| u32::from_str_radix(h, 16).ok())
                .or_else(|| ent.strip_prefix('#').and_then(|d| d.parse().ok()))
                .and_then(char::from_u32),
        };
        match ch {
            Some(c) => {
                out.push(c);
                rest = &rest[end + 1..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

/// A time tag's milliseconds: `mm:ss`, `mm:ss.xx`, `mm:ss.xxx`, `mm:ss:xx` or `h:mm:ss.xx`.
fn lrc_time(tag: &str) -> Option<u64> {
    let tag = tag.trim();
    if tag.is_empty() || !tag.starts_with(|c: char| c.is_ascii_digit()) || !tag.chars().all(|c| c.is_ascii_digit() || c == ':' || c == '.') {
        return None;
    }
    let parts: Vec<&str> = tag.split(':').collect();
    let (h, m, sec, frac) = match parts.as_slice() {
        [m, sec] => {
            let (sec, f) = sec.split_once('.').unwrap_or((sec, ""));
            (0, *m, sec, f)
        }
        [m, sec, f] if !sec.contains('.') && !f.contains('.') => (0, *m, *sec, *f),
        [h, m, sec] => {
            let (sec, f) = sec.split_once('.').unwrap_or((sec, ""));
            (h.parse::<u64>().ok()?, *m, sec, f)
        }
        _ => return None,
    };
    let m: u64 = m.parse().ok()?;
    let sec: u64 = sec.parse().ok()?;
    let frac: String = frac.chars().take(3).collect();
    let ms = if frac.is_empty() { 0 } else { frac.parse::<u64>().ok()? * 10u64.pow(3 - frac.len() as u32) };
    Some(((h * 60 + m) * 60 + sec) * 1000 + ms)
}

/// Removes enhanced LRC's word times (`<mm:ss.xx>`) from a line.
fn strip_word_times(line: &str) -> String {
    let mut out = String::with_capacity(line.len());
    let mut rest = line;
    while let Some(i) = rest.find('<') {
        out.push_str(&rest[..i]);
        match rest[i..].find('>') {
            Some(j) if lrc_time(&rest[i + 1..i + j]).is_some() => rest = &rest[i + j + 1..],
            _ => {
                out.push('<');
                rest = &rest[i + 1..];
            }
        }
    }
    out.push_str(rest);
    out
}

/// LRC lyrics (`[mm:ss.xx]words`, ID tags like `[ar:…]` and `[offset:…]`), or plain text when no
/// line has a time.
pub(crate) fn parse_lrc(text: &str) -> Lyrics {
    let mut timed_lines = Vec::new();
    let mut plain = Vec::new();
    let mut offset: i64 = 0;
    for raw in text.trim_start_matches('\u{feff}').lines() {
        let mut rest = raw.trim();
        let mut times = Vec::new();
        let mut tagged = false;
        // Leading [..] tags: times, or ID tags. A line like "[Chorus]" is words, not a tag.
        while let Some(end) = rest.strip_prefix('[').and_then(|r| r.find(']')) {
            let tag = &rest[1..=end];
            if let Some(ms) = lrc_time(tag) {
                times.push(ms);
            } else if let Some((k, v)) = tag.split_once(':').filter(|(k, _)| !k.is_empty() && k.chars().all(|c| c.is_ascii_alphabetic())) {
                if k.eq_ignore_ascii_case("offset") {
                    offset = v.trim().trim_start_matches('+').parse().unwrap_or(0);
                }
                tagged = true;
            } else {
                break;
            }
            rest = rest[end + 2..].trim_start();
        }
        let words = strip_word_times(rest).trim().to_string();
        if !times.is_empty() {
            timed_lines.extend(times.into_iter().map(|ms| LyricLine { ms: Some(ms), text: words.clone() }));
        } else if !(tagged && words.is_empty()) {
            plain.push(LyricLine { ms: None, text: words });
        }
    }
    if timed_lines.is_empty() {
        return finish(plain, false);
    }
    // [offset:+n] shows every line n ms sooner.
    for l in &mut timed_lines {
        l.ms = l.ms.map(|m| (m as i64 - offset).max(0) as u64);
    }
    finish(timed_lines, true)
}

/// Tidies lines: synced ones in time order, with no break at the start and no two breaks in a
/// row; plain ones without blank lines at either end or more than one in a row. Times that are
/// all zero make plain lyrics.
fn finish(mut lines: Vec<LyricLine>, timed: bool) -> Lyrics {
    let synced = timed && lines.iter().any(|l| l.ms.unwrap_or(0) > 0);
    if synced {
        lines.retain(|l| l.ms.is_some());
        lines.sort_by_key(|l| l.ms);
    } else {
        lines.iter_mut().for_each(|l| l.ms = None);
    }
    let mut out: Vec<LyricLine> = Vec::with_capacity(lines.len());
    for l in lines {
        if l.text.is_empty() && out.last().is_none_or(|p| p.text.is_empty()) {
            continue;
        }
        out.push(l);
    }
    if !synced {
        while out.last().is_some_and(|l| l.text.is_empty()) {
            out.pop();
        }
    }
    if out.iter().all(|l| l.text.is_empty()) {
        out.clear();
    }
    Lyrics { lines: out, synced, ..Default::default() }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn texts(l: &Lyrics) -> Vec<&str> {
        l.lines.iter().map(|x| x.text.as_str()).collect()
    }

    #[test]
    fn lrc_with_tags_offsets_and_repeats() {
        let l = parse_lrc("\u{feff}[ar:Someone]\n[ti:A Song]\n[offset:+200]\n[00:01.00]\n[00:12.50]First line\n[00:15.123][01:02.00]Chorus <00:16.00>words\n[00:20:50]Third\n");
        assert!(l.synced);
        assert_eq!(texts(&l), ["First line", "Chorus words", "Third", "Chorus words"]);
        let ms: Vec<u64> = l.lines.iter().map(|x| x.ms.unwrap()).collect();
        assert_eq!(ms, [12_300, 14_923, 20_300, 61_800]);
    }

    #[test]
    fn plain_text_keeps_section_names_and_one_blank_line() {
        let l = parse_lrc("\n[Chorus]\nLa la\n\n\n\nVerse: two\n\n");
        assert!(!l.synced);
        assert_eq!(texts(&l), ["[Chorus]", "La la", "", "Verse: two"]);
        assert!(l.lines.iter().all(|x| x.ms.is_none()));
    }

    #[test]
    fn breaks_in_synced_lyrics() {
        let l = parse_lrc("[00:05.00]One\n[00:09.00]\n[00:10.00]\n[00:12.00]Two\n[00:30.00]");
        assert_eq!(texts(&l), ["One", "", "Two", ""]);
    }

    #[test]
    fn all_zero_times_are_plain() {
        let l = parse_lrc("[00:00.00]One\n[00:00.00]Two");
        assert!(!l.synced);
        assert_eq!(texts(&l), ["One", "Two"]);
    }

    #[test]
    fn times() {
        assert_eq!(lrc_time("01:02"), Some(62_000));
        assert_eq!(lrc_time("01:02.5"), Some(62_500));
        assert_eq!(lrc_time("01:02.05"), Some(62_050));
        assert_eq!(lrc_time("1:01:02.25"), Some(3_662_250));
        assert_eq!(lrc_time("ar:x"), None);
        assert_eq!(lrc_time(""), None);
    }

    #[test]
    fn plex_json_and_xml() {
        let j = r#"{"MediaContainer":{"size":1,"Lyrics":[{"timed":"1","Line":[
            {"startOffset":1500,"Span":[{"startOffset":1500,"text":"Hello"},{"text":"there"}]},
            {"startOffset":4000,"Span":[{"text":"Again "},{"text":"and again"}]}]}]}}"#;
        let l = parse_any(j);
        assert!(l.synced);
        assert_eq!(texts(&l), ["Hello there", "Again and again"]);
        assert_eq!(l.lines[1].ms, Some(4000));

        let x = "<?xml version=\"1.0\"?><MediaContainer size=\"1\"><Lyrics timed=\"1\">\n<Line startOffset=\"2000\" endOffset=\"3000\">\n<Span startOffset=\"2000\" text=\"Rock &amp; roll\" /></Line>\n<Line\tstartOffset='5000'><Span text=\"It&#39;s &#x2014; fine\"/></Line></Lyrics></MediaContainer>";
        let l = parse_any(x);
        assert!(l.synced);
        assert_eq!(texts(&l), ["Rock & roll", "It's \u{2014} fine"]);
        assert_eq!(l.lines[1].ms, Some(5000));

        let raw = parse_any("[00:03.00]From a file\n[00:06.00]Next");
        assert!(raw.synced);
        assert_eq!(raw.lines.len(), 2);
    }

    #[test]
    fn lrclib_entries() {
        let v: Value = serde_json::json!({"instrumental": false, "plainLyrics": "A\nB", "syncedLyrics": "[00:01.00]A\n[00:02.00]B"});
        let l = lrclib_entry(&v).unwrap();
        assert!(l.synced);
        assert_eq!(l.source, "LRCLIB");
        let v: Value = serde_json::json!({"instrumental": false, "plainLyrics": "A\n\nB", "syncedLyrics": null});
        let l = lrclib_entry(&v).unwrap();
        assert!(!l.synced);
        assert_eq!(texts(&l), ["A", "", "B"]);
        let v: Value = serde_json::json!({"instrumental": true, "plainLyrics": null, "syncedLyrics": null});
        assert!(lrclib_entry(&v).unwrap().instrumental);
        assert!(lrclib_entry(&serde_json::json!({"plainLyrics": "", "syncedLyrics": ""})).is_none());
    }

    #[test]
    fn synced_beats_plain() {
        let mut best = None;
        keep(&mut best, Some(parse_lrc("Plain words")));
        keep(&mut best, Some(parse_lrc("[00:01.00]Synced words")));
        keep(&mut best, Some(parse_lrc("Other plain words")));
        assert!(synced(&best));
        assert_eq!(texts(best.as_ref().unwrap()), ["Synced words"]);
    }

    #[test]
    fn titles_for_searching() {
        assert_eq!(clean_title("Song (Remastered 2011)"), "Song");
        assert_eq!(clean_title("Song - 2009 Remaster"), "Song");
        assert_eq!(clean_title("Song [Bonus Track] (feat. Someone)"), "Song");
        assert_eq!(clean_title("Song (Part 2)"), "Song (Part 2)");
        assert_eq!(clean_title("Rock - Paper"), "Rock - Paper");
    }

    #[test]
    fn text_encodings() {
        assert_eq!(decode_text(b"\xEF\xBB\xBFhi"), "hi");
        assert_eq!(decode_text(&[0xFF, 0xFE, b'h', 0, b'i', 0]), "hi");
        assert_eq!(decode_text(b"caf\xE9 \x93q\x94"), "caf\u{e9} \u{201c}q\u{201d}");
    }

    #[test]
    fn lyrics_files_beside_songs() {
        let dir = std::env::temp_dir().join(format!("plexhub-lyrics-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let song = dir.join("01 - Song.flac");
        std::fs::write(&song, b"not really audio").unwrap();
        std::fs::write(dir.join("01 - Song.txt"), "Plain one").unwrap();
        let l = file_lyrics(&song).unwrap();
        assert!(!l.synced);
        std::fs::write(dir.join("01 - Song.lrc"), "[00:02.00]Synced one").unwrap();
        let l = file_lyrics(&song).unwrap();
        assert!(l.synced);
        assert_eq!(l.source, "an .lrc file beside the song");
        // Lyrics in an MP3's tags (USLT), when a real MP3 is at hand.
        if let Ok(mp3) = std::env::var("PLEXHUB_TEST_MP3") {
            use lofty::config::WriteOptions;
            use lofty::tag::{Tag, TagType};
            let p = dir.join("tagged.mp3");
            std::fs::copy(mp3, &p).unwrap();
            let mut tag = Tag::new(TagType::Id3v2);
            tag.insert_text(ItemKey::Lyrics, "[00:01.00]Tagged words".into());
            tag.save_to_path(&p, WriteOptions::default()).unwrap();
            let l = file_lyrics(&p).unwrap();
            assert!(l.synced);
            assert_eq!(l.source, "the song's tags");
            assert_eq!(texts(&l), ["Tagged words"]);
        }
        let _ = std::fs::remove_dir_all(&dir);
    }
}
