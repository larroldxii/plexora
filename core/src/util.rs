use std::ffi::OsStr;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Mutex, MutexGuard};
use std::time::{SystemTime, UNIX_EPOCH};

pub const AUDIO_EXTS: &[&str] = &[
    "flac", "mp3", "m4a", "mp4", "aac", "ogg", "oga", "opus", "wav", "aif", "aiff", "wma", "ape", "wv",
];
pub const IMAGE_EXTS: &[&str] = &["jpg", "jpeg", "png", "webp", "bmp"];

/// Lock a mutex even if another thread panicked while holding it.
pub fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn now_secs() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

pub fn mtime_secs(md: &fs::Metadata) -> u64 {
    md.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

/// When the file was created where it is (seconds), or 0 when the file system doesn't say. A copy
/// gets a new one even when it keeps the original's modified date.
pub fn ctime_secs(md: &fs::Metadata) -> u64 {
    md.created()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn sha1_hex(s: &str) -> String {
    sha1_smol::Sha1::from(s).digest().to_string()
}

pub fn new_id() -> String {
    let n = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0);
    let marker = 0u8;
    let addr = &marker as *const u8 as usize;
    let h = sha1_hex(&format!("{n}-{}-{addr}", std::process::id()));
    format!("{}-{}-{}-{}-{}", &h[0..8], &h[8..12], &h[12..16], &h[16..20], &h[20..32])
}

pub fn ext_lower(p: &Path) -> String {
    p.extension().and_then(|e| e.to_str()).map(|e| e.to_ascii_lowercase()).unwrap_or_default()
}

pub fn is_audio(p: &Path) -> bool {
    AUDIO_EXTS.contains(&ext_lower(p).as_str())
}

pub fn is_image(p: &Path) -> bool {
    IMAGE_EXTS.contains(&ext_lower(p).as_str())
}

/// Folders and files we never look inside: Synology's @eaDir thumbnails, recycle bins, hidden folders.
pub fn skip_name(name: &OsStr) -> bool {
    let n = name.to_string_lossy();
    n.starts_with('.')
        || n.starts_with('@')
        || n.eq_ignore_ascii_case("#recycle")
        || n.eq_ignore_ascii_case("$RECYCLE.BIN")
        || n.eq_ignore_ascii_case("System Volume Information")
}

pub fn junk_file(name: &str) -> bool {
    let l = name.to_ascii_lowercase();
    l == "thumbs.db" || l == "desktop.ini" || l == ".ds_store" || l.starts_with("._") || l.ends_with(".part")
}

/// File names (without extension) that mean "this is the front cover", best first.
const COVER_STEMS: &[&str] = &["cover", "folder", "front", "album", "albumart", "albumartlarge"];

fn stem_lower(name: &str) -> String {
    Path::new(name).file_stem().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase()
}

/// Pick the best cover image name from a folder listing.
pub fn pick_cover(names: &[String]) -> Option<&String> {
    for p in COVER_STEMS {
        for n in names {
            if stem_lower(n) == *p {
                return Some(n);
            }
        }
    }
    names.iter().find(|n| {
        let l = n.to_ascii_lowercase();
        !l.contains("back") && !l.contains("cd") && !l.contains("disc") && !l.starts_with("albumartsmall")
    })
}

/// Every image in a folder listing named like a front cover (cover.jpg, folder.jpg...), or the
/// single best guess when none is. Booklet pages and back covers are left out.
pub fn cover_files(names: &[String]) -> Vec<&String> {
    let named: Vec<&String> = names.iter().filter(|n| COVER_STEMS.contains(&stem_lower(n).as_str())).collect();
    if named.is_empty() {
        pick_cover(names).into_iter().collect()
    } else {
        named
    }
}

/// Library-relative folder path with '/' separators ("" for the root).
pub fn rel_string(root: &Path, p: &Path) -> String {
    match p.strip_prefix(root) {
        Ok(r) => r
            .components()
            .map(|c| c.as_os_str().to_string_lossy().into_owned())
            .collect::<Vec<_>>()
            .join("/"),
        Err(_) => p.to_string_lossy().replace('\\', "/"),
    }
}

/// `root` with a '/'-separated relative path under it. Only plain names are followed: "..", "."
/// and drive or root parts are dropped, so the result stays inside `root` whatever `rel` says (a
/// device's sync list is read back from the device, and is only trusted this far).
pub fn join_rel(root: &Path, rel: &str) -> PathBuf {
    let mut p = root.to_path_buf();
    for part in rel.split(['/', '\\']).filter(|s| !s.is_empty()) {
        for c in Path::new(part).components() {
            if let std::path::Component::Normal(name) = c {
                p.push(name);
            }
        }
    }
    p
}

/// Case-insensitive key for comparing paths from different sources.
pub fn path_key(p: &str) -> String {
    p.replace('\\', "/").trim_end_matches('/').to_lowercase()
}

/// `path` is `root` or somewhere inside it. Whole folder names are compared, so `M:\music2` isn't
/// inside `M:\music`.
pub fn within(path: &str, root: &str) -> bool {
    let (p, r) = (path_key(path), path_key(root));
    p == r || p.starts_with(&format!("{r}/"))
}

/// Lowercase letters and digits only, for fuzzy duplicate matching.
pub fn norm_key(s: &str) -> String {
    s.chars().filter(|c| c.is_alphanumeric()).flat_map(|c| c.to_lowercase()).collect()
}

fn with_suffix(p: &Path, suffix: &str) -> PathBuf {
    let mut s = p.as_os_str().to_owned();
    s.push(suffix);
    PathBuf::from(s)
}

/// Copy via a `.part` file and rename, so an interrupted copy never looks finished.
pub fn copy_atomic(src: &Path, dst: &Path) -> io::Result<u64> {
    if let Some(parent) = dst.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = with_suffix(dst, ".part");
    let n = match fs::copy(src, &tmp) {
        Ok(n) => n,
        Err(e) => {
            let _ = fs::remove_file(&tmp);
            return Err(e);
        }
    };
    if dst.exists() {
        let _ = fs::remove_file(dst);
    }
    fs::rename(&tmp, dst)?;
    Ok(n)
}

pub fn write_atomic(path: &Path, bytes: &[u8]) -> io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = with_suffix(path, ".tmp");
    {
        let mut f = fs::File::create(&tmp)?;
        io::Write::write_all(&mut f, bytes)?;
        // On the disk before it takes the old file's place, so a crash or a phone dying leaves the
        // old file or the new one, never an empty one (settings with the Plex sign-in, say).
        f.sync_all()?;
    }
    match fs::rename(&tmp, path) {
        Ok(()) => Ok(()),
        // Some network shares won't rename over an existing file.
        Err(_) if path.exists() => {
            let _ = fs::remove_file(path);
            fs::rename(&tmp, path)
        }
        Err(e) => Err(e),
    }
}

/// Move a file, falling back to copy + delete across drives/shares.
pub fn move_file(src: &Path, dst: &Path) -> io::Result<()> {
    if let Some(parent) = dst.parent() {
        fs::create_dir_all(parent)?;
    }
    let same_ignoring_case = src.to_string_lossy().to_lowercase() == dst.to_string_lossy().to_lowercase();
    if same_ignoring_case {
        // Case-only rename: go through a temporary name.
        let tmp = with_suffix(dst, ".mhtmp");
        fs::rename(src, &tmp)?;
        return fs::rename(&tmp, dst);
    }
    match fs::rename(src, dst) {
        Ok(()) => Ok(()),
        Err(_) => {
            copy_atomic(src, dst)?;
            fs::remove_file(src)
        }
    }
}

/// Remove `dir` and its parents while they're empty, stopping at `stop` (never removed).
/// Synology `@eaDir` thumbnail folders don't count as content.
pub fn remove_empty_dirs(dir: &Path, stop: &Path) {
    let stop_s = stop.to_string_lossy();
    let mut cur = dir.to_path_buf();
    loop {
        let cur_s = cur.to_string_lossy();
        if path_key(&cur_s) == path_key(&stop_s) || !within(&cur_s, &stop_s) {
            break;
        }
        let entries: Vec<_> = match fs::read_dir(&cur) {
            Ok(rd) => rd.filter_map(|e| e.ok()).collect(),
            Err(_) => break,
        };
        let mut only_meta = true;
        for e in &entries {
            let name = e.file_name();
            let n = name.to_string_lossy();
            let meta = n.eq_ignore_ascii_case("@eaDir") || junk_file(&n);
            if !meta {
                only_meta = false;
                break;
            }
        }
        if !only_meta {
            break;
        }
        for e in &entries {
            let p = e.path();
            if p.is_dir() {
                let _ = fs::remove_dir_all(&p);
            } else {
                let _ = fs::remove_file(&p);
            }
        }
        if fs::remove_dir(&cur).is_err() {
            break;
        }
        match cur.parent() {
            Some(p) => cur = p.to_path_buf(),
            None => break,
        }
    }
}

/// A Command that doesn't flash a console window on Windows.
pub fn command(program: impl AsRef<OsStr>) -> Command {
    #[allow(unused_mut)]
    let mut c = Command::new(program);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        c.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    c
}

/// How the app opens web pages where there's no command for it (Android hands them to the
/// phone's browser). Set once at start-up.
pub type UrlOpener = Box<dyn Fn(&str) -> io::Result<()> + Send + Sync>;
static URL_OPENER: std::sync::OnceLock<UrlOpener> = std::sync::OnceLock::new();

pub fn set_url_opener(f: UrlOpener) {
    let _ = URL_OPENER.set(f);
}

pub fn open_url(url: &str) -> io::Result<()> {
    if let Some(open) = URL_OPENER.get() {
        return open(url);
    }
    #[cfg(windows)]
    {
        command("rundll32").args(["url.dll,FileProtocolHandler", url]).spawn()?;
    }
    #[cfg(target_os = "macos")]
    {
        command("open").arg(url).spawn()?;
    }
    #[cfg(target_os = "android")]
    {
        return Err(io::Error::new(io::ErrorKind::Unsupported, format!("Can't open {url}")));
    }
    #[cfg(all(unix, not(target_os = "macos"), not(target_os = "android")))]
    {
        command("xdg-open").arg(url).spawn()?;
    }
    #[allow(unreachable_code)]
    Ok(())
}

pub fn dir_size(dir: &Path) -> u64 {
    walkdir::WalkDir::new(dir)
        .into_iter()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_type().is_file())
        .filter_map(|e| e.metadata().ok())
        .map(|m| m.len())
        .sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn write_atomic_creates_and_replaces() {
        let dir = std::env::temp_dir().join(format!("plexhub-atomic-{}", std::process::id()));
        let path = dir.join("sub").join("settings.json");
        write_atomic(&path, b"first").unwrap();
        assert_eq!(fs::read(&path).unwrap(), b"first");
        write_atomic(&path, b"second, longer").unwrap();
        assert_eq!(fs::read(&path).unwrap(), b"second, longer");
        assert!(!with_suffix(&path, ".tmp").exists(), "no temporary file left behind");
        let _ = fs::remove_dir_all(&dir);
    }

    fn sandbox(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("plexhub-util-{name}-{}", new_id()));
        fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn within_compares_whole_folder_names() {
        assert!(within(r"\\NAS\music\A\01.flac", r"\\NAS\music"));
        assert!(within(r"\\NAS\Music", r"\\nas\music\"));
        assert!(within("M:/music/a", "M:\\music"));
        assert!(!within(r"\\NAS\music2\A\01.flac", r"\\NAS\music"), "a sibling with a longer name");
        assert!(!within(r"\\NAS\mus", r"\\NAS\music"));
        assert!(!within(r"D:\music\a", r"M:\music"));
        assert!(within("/storage/emulated/0/Music/x", "/storage/emulated/0/Music"));
    }

    #[test]
    fn join_rel_stays_inside_its_folder() {
        let root = Path::new("root");
        assert_eq!(join_rel(root, "Artist/Album/01.flac"), root.join("Artist").join("Album").join("01.flac"));
        assert_eq!(join_rel(root, ""), root);
        assert_eq!(join_rel(root, "a//b/"), root.join("a").join("b"));
        // Climbing out, "here" and a back-slashed path.
        assert_eq!(join_rel(root, "../../Windows/x.dll"), root.join("Windows").join("x.dll"));
        assert_eq!(join_rel(root, "./a/../b"), root.join("a").join("b"));
        assert_eq!(join_rel(root, r"a\b"), root.join("a").join("b"));
        // A drive or an absolute path is taken as names under the root, never as a place of its own.
        let p = join_rel(root, "C:/Windows/x.dll");
        assert!(p.starts_with(root), "{p:?}");
        assert!(join_rel(root, "/etc/passwd").starts_with(root));
    }

    #[test]
    fn empty_folders_are_removed_up_to_the_stop_and_no_further() {
        let d = sandbox("empty");
        let music = d.join("music");
        // Empty but for Synology's thumbnails and Windows' Thumbs.db: removed, and so is its
        // parent once that's empty, but not the library folder itself.
        fs::create_dir_all(music.join("A/Old/@eaDir/x")).unwrap();
        fs::write(music.join("A/Old/@eaDir/x/thumb.jpg"), b"t").unwrap();
        fs::write(music.join("A/Old/Thumbs.db"), b"t").unwrap();
        remove_empty_dirs(&music.join("A/Old"), &music);
        assert!(!music.join("A").exists());
        assert!(music.is_dir(), "the stop folder stays");
        // A folder with music left in it stays, and so does everything above it.
        fs::create_dir_all(music.join("B/Album")).unwrap();
        fs::write(music.join("B/Album/01.flac"), b"x").unwrap();
        remove_empty_dirs(&music.join("B/Album"), &music);
        assert!(music.join("B/Album/01.flac").exists());
        // A folder beside the library whose name starts the same isn't inside it: left alone.
        let sibling = d.join("music2/Empty");
        fs::create_dir_all(&sibling).unwrap();
        remove_empty_dirs(&sibling, &music);
        assert!(sibling.is_dir());
        let _ = fs::remove_dir_all(&d);
    }

    #[test]
    fn copy_and_move_leave_no_half_files() {
        let d = sandbox("copy");
        let src = d.join("src.flac");
        fs::write(&src, b"music").unwrap();
        // Copy into a folder that doesn't exist yet, then over an older copy.
        let dst = d.join("out/dst.flac");
        assert_eq!(copy_atomic(&src, &dst).unwrap(), 5);
        fs::write(&src, b"newer music").unwrap();
        copy_atomic(&src, &dst).unwrap();
        assert_eq!(fs::read(&dst).unwrap(), b"newer music");
        assert!(!with_suffix(&dst, ".part").exists());
        // A copy that can't be made leaves nothing behind, and the old file as it was.
        assert!(copy_atomic(&d.join("missing.flac"), &dst).is_err());
        assert_eq!(fs::read(&dst).unwrap(), b"newer music");
        assert!(!with_suffix(&dst, ".part").exists());
        // Move to a new folder: gone from the old place, whole in the new.
        let moved = d.join("A/B/moved.flac");
        move_file(&src, &moved).unwrap();
        assert!(!src.exists());
        assert_eq!(fs::read(&moved).unwrap(), b"newer music");
        // A rename that only changes letter case (which Windows treats as the same name).
        let upper = d.join("A/B/MOVED.flac");
        move_file(&moved, &upper).unwrap();
        let names: Vec<String> = fs::read_dir(d.join("A/B")).unwrap().map(|e| e.unwrap().file_name().to_string_lossy().into_owned()).collect();
        assert_eq!(names, ["MOVED.flac"]);
        assert_eq!(fs::read(&upper).unwrap(), b"newer music");
        let _ = fs::remove_dir_all(&d);
    }
}
