//! Plexora's own log: what went wrong, kept in plexora.log in the app's data folder (two files of at
//! most 256 KB, the older one as plexora.log.1), for Settings → Diagnostics. Sign-ins never get
//! into it: the saved ones are replaced by "[sign-in]", and so is any X-Plex-Token in a link.

use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::PathBuf;
use std::sync::Mutex;

const MAX: u64 = 256 * 1024;

#[derive(Default)]
struct State {
    path: Option<PathBuf>,
    secrets: Vec<String>,
    /// The last line written, and how many times it came again since (written once it changes).
    last: String,
    repeats: u32,
}

static STATE: Mutex<State> = Mutex::new(State { path: None, secrets: Vec::new(), last: String::new(), repeats: 0 });

fn state() -> std::sync::MutexGuard<'static, State> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

/// Where the log goes (the app's data folder). Nothing is written before this.
pub fn init(dir: &std::path::Path) {
    state().path = Some(dir.join("plexora.log"));
}

/// The sign-ins to keep out of the log (called whenever the settings change).
pub fn set_secrets(secrets: Vec<String>) {
    state().secrets = secrets.into_iter().filter(|s| s.len() >= 8).collect();
}

/// `text` with the sign-ins taken out.
pub fn scrub(text: &str, secrets: &[String]) -> String {
    let mut t = text.to_string();
    for s in secrets {
        t = t.replace(s.as_str(), "[sign-in]");
    }
    // Any other token in a link (a friend's, an old one).
    let mut out = String::with_capacity(t.len());
    let mut rest = t.as_str();
    while let Some(i) = rest.find("X-Plex-Token=") {
        let start = i + "X-Plex-Token=".len();
        out.push_str(&rest[..start]);
        let end = rest[start..].find(|c: char| c == '&' || c == '"' || c == '\'' || c == ')' || c.is_whitespace()).map_or(rest.len(), |e| start + e);
        if end > start {
            out.push_str("[sign-in]");
        }
        rest = &rest[end..];
    }
    out.push_str(rest);
    out
}

/// An error as it's shown to people: no sign-ins, and without the link it was about
/// ("... for url (https://...)", which says nothing to them and may hold a sign-in).
pub fn shown(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(i) = rest.find(" for url (") {
        out.push_str(&rest[..i]);
        let link = &rest[i + " for url (".len()..];
        // (a link has no spaces: its own brackets, if any, come before the last one of the word)
        let word = link.find(char::is_whitespace).unwrap_or(link.len());
        rest = match link[..word].rfind(')') {
            Some(e) => &link[e + 1..],
            None => &link[word..],
        };
    }
    out.push_str(rest);
    let secrets = state().secrets.clone();
    scrub(&out, &secrets)
}

/// "2026-12-14 17:52:01" (UTC) for a Unix time.
pub fn stamp(secs: u64) -> String {
    let days = (secs / 86_400) as i64;
    let rem = secs % 86_400;
    // Civil date from days since 1970-01-01 (Howard Hinnant's algorithm).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}-{m:02}-{d:02} {:02}:{:02}:{:02}", rem / 3600, rem % 3600 / 60, rem % 60)
}

fn write_line(path: &PathBuf, line: &str) {
    if fs::metadata(path).map(|m| m.len() > MAX).unwrap_or(false) {
        let _ = fs::rename(path, path.with_extension("log.1"));
    }
    if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(path) {
        let _ = writeln!(f, "{line}");
    }
}

/// Adds a line ("what" is "error", "page" or "note"). The same line again straight after is
/// counted rather than written each time (a check that keeps failing while offline).
pub fn add(what: &str, text: &str) {
    let mut st = state();
    let Some(path) = st.path.clone() else { return };
    let text = scrub(text.trim(), &st.secrets).replace('\n', " | ");
    let body = format!("{what}: {text}");
    if body == st.last {
        st.repeats += 1;
        return;
    }
    let now = stamp(crate::util::now_secs());
    if st.repeats > 0 {
        write_line(&path, &format!("{now} (the line above came {} more times)", st.repeats));
    }
    write_line(&path, &format!("{now} {body}"));
    st.last = body;
    st.repeats = 0;
}

pub fn error(text: &str) {
    add("error", text);
}

/// The newest `max_lines` lines, oldest first.
pub fn recent(max_lines: usize) -> String {
    let st = state();
    let Some(path) = st.path.clone() else { return String::new() };
    drop(st);
    let mut text = fs::read_to_string(path.with_extension("log.1")).unwrap_or_default();
    text.push_str(&fs::read_to_string(&path).unwrap_or_default());
    let lines: Vec<&str> = text.lines().collect();
    lines[lines.len().saturating_sub(max_lines)..].join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sign_ins_are_taken_out() {
        let secrets = vec!["accountTOKEN1".to_string()];
        let t = scrub(
            "GET http://10.0.0.5:32400/a?X-Plex-Token=friendTOKEN9&x=1 failed; token accountTOKEN1; end X-Plex-Token=zzz",
            &secrets,
        );
        assert!(!t.contains("friendTOKEN9") && !t.contains("accountTOKEN1") && !t.contains("zzz"), "{t}");
        assert!(t.contains("X-Plex-Token=[sign-in]&x=1"), "{t}");
        assert_eq!(scrub("X-Plex-Token=", &[]), "X-Plex-Token=");
        assert_eq!(
            shown("Song: HTTP status client error (404 Not Found) for url (https://a.plex.direct:32400/library/parts/1/(x).flac?a=1&X-Plex-Token=friendTOKEN9)"),
            "Song: HTTP status client error (404 Not Found)"
        );
        assert_eq!(shown("error sending request for url (http://10.0.0.5/a?X-Plex-Token=t): timed out"), "error sending request: timed out");
        assert_eq!(shown("open http://x/?X-Plex-Token=friendTOKEN9 failed"), "open http://x/?X-Plex-Token=[sign-in] failed");
        assert_eq!(shown("Nothing to hide"), "Nothing to hide");
    }

    #[test]
    fn diagnostics_hold_no_sign_ins() {
        let sb = crate::testkit::Sandbox::new("diag");
        let core = sb.core();
        core.update_settings(|s| {
            s.plex.token = "accountTOKEN1".into();
            s.plex.server_url = "http://192.168.1.5:32400".into();
            s.plex.server_via = "home".into();
        })
        .unwrap();
        error("plex_servers: GET https://plex.tv/x?X-Plex-Token=accountTOKEN1 failed (accountTOKEN1)");
        let d = core.diagnostics("9.9.9", &["Player: idle".into()]);
        assert!(!d.contains("accountTOKEN1"), "{d}");
        assert!(!d.contains("192.168.1.5"), "{d}");
        assert!(d.contains("Plexora 9.9.9") && d.contains("signed in yes") && d.contains("reached via home") && d.contains("Player: idle"), "{d}");
    }

    #[test]
    fn times_read_as_dates() {
        assert_eq!(stamp(0), "1970-01-01 00:00:00");
        assert_eq!(stamp(1_765_734_721), "2025-12-14 17:52:01");
        assert_eq!(stamp(951_782_400), "2000-02-29 00:00:00");
    }
}
