//! File/folder naming: templates like `{albumartist}/{album}/{track:02} - {title}`,
//! FAT32/Windows-safe sanitizing, and NAS <-> Plex path prefix mapping.
//! Std-only so it can be unit tested without any crates.

/// Tag values used when rendering a naming template.
#[derive(Debug, Clone, Default)]
pub struct Fields<'a> {
    pub artist: &'a str,
    pub album_artist: &'a str,
    pub album: &'a str,
    pub title: &'a str,
    pub genre: &'a str,
    pub year: u32,
    pub track: u32,
    pub disc: u32,
    pub disc_total: u32,
    /// Used when the title tag is empty (normally the file name without extension).
    pub fallback_title: &'a str,
}

const RESERVED: &[&str] = &[
    "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8",
    "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
];

/// Replace characters that Windows, FAT32 and most players can't store in a file name.
fn clean_value(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '/' | '\\' => out.push('-'),
            ':' => out.push_str(" -"),
            '"' => out.push('\''),
            '<' | '>' | '|' | '?' | '*' => out.push('_'),
            c if (c as u32) < 0x20 || c == '\u{7f}' => {}
            c => out.push(c),
        }
    }
    out
}

fn collapse_spaces(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut prev_space = false;
    for c in s.chars() {
        if c.is_whitespace() {
            if !prev_space {
                out.push(' ');
            }
            prev_space = true;
        } else {
            out.push(c);
            prev_space = false;
        }
    }
    out
}

/// Make one path component safe: no illegal characters, no trailing dots/spaces,
/// no reserved device names, limited length.
pub fn sanitize_component(s: &str, max_chars: usize) -> String {
    let mut v = collapse_spaces(&clean_value(s));
    v = v.trim().trim_end_matches(['.', ' ']).to_string();
    if max_chars > 0 && v.chars().count() > max_chars {
        v = v.chars().take(max_chars).collect::<String>();
        v = v.trim().trim_end_matches(['.', ' ']).to_string();
    }
    let base = v.split('.').next().unwrap_or("").to_ascii_uppercase();
    if RESERVED.contains(&base.as_str()) {
        v.push('_');
    }
    if v.is_empty() {
        v.push('_');
    }
    v
}

fn token_value(name: &str, width: usize, f: &Fields) -> Option<String> {
    let pad = |n: u32| -> String {
        if n == 0 {
            String::new()
        } else {
            format!("{:0width$}", n, width = width)
        }
    };
    let pick = |a: &str, b: &str, dflt: &str| -> String {
        let a = a.trim();
        let b = b.trim();
        if !a.is_empty() {
            a.to_string()
        } else if !b.is_empty() {
            b.to_string()
        } else {
            dflt.to_string()
        }
    };
    Some(match name {
        "artist" => pick(f.artist, f.album_artist, "Unknown Artist"),
        "albumartist" => pick(f.album_artist, f.artist, "Unknown Artist"),
        "album" => pick(f.album, "", "Unknown Album"),
        "title" => pick(f.title, f.fallback_title, "Untitled"),
        "genre" => f.genre.trim().to_string(),
        "year" => {
            if f.year == 0 {
                String::new()
            } else {
                f.year.to_string()
            }
        }
        "track" => pad(f.track),
        "disc" => pad(f.disc),
        // "1-" style prefix, only for multi-disc albums.
        "disc-" => {
            if f.disc > 0 && (f.disc_total > 1 || f.disc > 1) {
                format!("{}-", f.disc)
            } else {
                String::new()
            }
        }
        _ => return None,
    })
}

fn tidy_component(s: &str) -> String {
    let mut v = collapse_spaces(s);
    // Drop brackets left empty by missing values, e.g. "Album ()" when there's no year.
    for empty in ["()", "[]", "{}"] {
        while let Some(i) = v.find(empty) {
            v.replace_range(i..i + empty.len(), "");
        }
        v = collapse_spaces(&v);
    }
    let v = v.trim_start_matches([' ', '-', '_', '.', '–']);
    let v = v.trim_end_matches([' ', '-', '_', '–']);
    v.to_string()
}

/// Render a template into sanitized path components (no extension).
pub fn render(template: &str, f: &Fields, max_component: usize) -> Vec<String> {
    let mut parts = Vec::new();
    for raw in template.split(['/', '\\']) {
        if raw.trim().is_empty() {
            continue;
        }
        let mut out = String::new();
        let mut chars = raw.chars().peekable();
        while let Some(c) = chars.next() {
            if c != '{' {
                out.push(c);
                continue;
            }
            let mut tok = String::new();
            let mut closed = false;
            for d in chars.by_ref() {
                if d == '}' {
                    closed = true;
                    break;
                }
                tok.push(d);
            }
            if !closed {
                out.push('{');
                out.push_str(&tok);
                break;
            }
            let (name, width) = match tok.split_once(':') {
                Some((n, w)) => (n.trim().to_ascii_lowercase(), w.trim().parse::<usize>().unwrap_or(1)),
                None => (tok.trim().to_ascii_lowercase(), 1),
            };
            match token_value(&name, width, f) {
                Some(v) => out.push_str(&clean_value(&v)),
                None => {
                    out.push('{');
                    out.push_str(&tok);
                    out.push('}');
                }
            }
        }
        let tidy = tidy_component(&out);
        if tidy.is_empty() {
            continue;
        }
        parts.push(sanitize_component(&tidy, max_component));
    }
    if parts.is_empty() {
        parts.push(sanitize_component(
            token_value("title", 1, f).unwrap_or_default().as_str(),
            max_component,
        ));
    }
    parts
}

fn norm_slashes(s: &str) -> String {
    let s = s.replace('\\', "/");
    let t = s.trim_end_matches('/');
    if t.is_empty() && s.starts_with('/') {
        "/".to_string()
    } else {
        t.to_string()
    }
}

/// Map a path from one prefix to another, e.g. Plex's `/volume1/music/A/B.flac`
/// to `\\NAS\music\A\B.flac`. Matching is case-insensitive and on folder boundaries.
pub fn map_prefix(path: &str, from_prefix: &str, to_prefix: &str) -> Option<String> {
    if from_prefix.trim().is_empty() || to_prefix.trim().is_empty() {
        return None;
    }
    let p = norm_slashes(path);
    let from = norm_slashes(from_prefix.trim());
    let pl = p.to_lowercase();
    let fl = from.to_lowercase();
    let tail = p.get(from.len()..).unwrap_or("");
    let rest = if pl == fl {
        ""
    } else if pl.starts_with(&fl) && (fl.ends_with('/') || tail.starts_with('/')) {
        tail.trim_start_matches('/')
    } else {
        return None;
    };
    let to = to_prefix.trim();
    let backslash = to.contains('\\') || (to.len() >= 2 && to.as_bytes()[1] == b':');
    let sep = if backslash { '\\' } else { '/' };
    let mut out = to.trim_end_matches(['/', '\\']).to_string();
    if !rest.is_empty() {
        out.push(sep);
        out.push_str(&rest.replace('/', &sep.to_string()));
    }
    Some(out)
}

/// Relative path from directory `from_dir` to file `to_file`, both '/'-separated and relative
/// to the same root. Used for playlist entries on devices.
pub fn relative_path(from_dir: &str, to_file: &str) -> String {
    let a: Vec<&str> = from_dir.split('/').filter(|s| !s.is_empty()).collect();
    let b: Vec<&str> = to_file.split('/').filter(|s| !s.is_empty()).collect();
    let mut i = 0;
    while i < a.len() && i + 1 < b.len() && a[i].eq_ignore_ascii_case(b[i]) {
        i += 1;
    }
    let mut parts: Vec<&str> = Vec::new();
    for _ in i..a.len() {
        parts.push("..");
    }
    parts.extend_from_slice(&b[i..]);
    parts.join("/")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn f<'a>() -> Fields<'a> {
        Fields {
            artist: "AC/DC",
            album_artist: "",
            album: "Back in Black",
            title: "Hells Bells",
            year: 1980,
            track: 1,
            disc: 1,
            disc_total: 1,
            fallback_title: "01 hells bells",
            ..Default::default()
        }
    }

    #[test]
    fn renders_default_layout() {
        let p = render("{albumartist}/{album}/{disc-}{track:02} - {title}", &f(), 120);
        assert_eq!(p, vec!["AC-DC", "Back in Black", "01 - Hells Bells"]);
    }

    #[test]
    fn multi_disc_prefix() {
        let mut x = f();
        x.disc = 2;
        x.disc_total = 2;
        let p = render("{albumartist}/{album}/{disc-}{track:02} - {title}", &x, 120);
        assert_eq!(p[2], "2-01 - Hells Bells");
    }

    #[test]
    fn missing_values_are_tidied() {
        let x = Fields { title: "Song", ..Default::default() };
        let p = render("{albumartist}/{album} ({year})/{track:02} - {title}", &x, 120);
        assert_eq!(p, vec!["Unknown Artist", "Unknown Album", "Song"]);
    }

    #[test]
    fn sanitizes_illegal_and_reserved() {
        assert_eq!(sanitize_component("What? Why: \"Now\"...", 100), "What_ Why - 'Now'");
        assert_eq!(sanitize_component("CON", 100), "CON_");
        assert_eq!(sanitize_component("   ", 100), "_");
        assert_eq!(sanitize_component("abcdefghij", 4), "abcd");
    }

    #[test]
    fn fallback_title() {
        let x = Fields { fallback_title: "track05", ..Default::default() };
        let p = render("{artist}/{title}", &x, 100);
        assert_eq!(p, vec!["Unknown Artist", "track05"]);
    }

    #[test]
    fn maps_plex_to_unc_and_back() {
        let l = map_prefix("/volume1/music/A/B/01.flac", "/volume1/music", r"\\DS920\music").unwrap();
        assert_eq!(l, r"\\DS920\music\A\B\01.flac");
        let s = map_prefix(&l, r"\\DS920\music", "/volume1/music").unwrap();
        assert_eq!(s, "/volume1/music/A/B/01.flac");
        assert_eq!(map_prefix("/volume1/musicx/a", "/volume1/music", "M:\\"), None);
        assert_eq!(map_prefix("/Volume1/Music/a.mp3", "/volume1/music/", "M:\\").unwrap(), r"M:\a.mp3");
    }

    #[test]
    fn relative_paths() {
        assert_eq!(relative_path("Playlists", "Music/A/B/01.mp3"), "../Music/A/B/01.mp3");
        assert_eq!(relative_path("MUSIC", "MUSIC/A/01.mp3"), "A/01.mp3");
        assert_eq!(relative_path("", "Music/x.mp3"), "Music/x.mp3");
    }
}
