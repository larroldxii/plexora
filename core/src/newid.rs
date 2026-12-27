//! Up to 0.5.0 the Windows app's id was com.musichub.desktop, and its folders have that name. This
//! gives them the new one, before anything in them is opened.

use std::path::Path;
use std::time::Duration;

pub const OLD: &str = "com.musichub.desktop";
pub const NEW: &str = "com.plexora.desktop";

/// Renames the folder in `local` (what the page keeps: looks, pins, favourites) and in `roaming` (the
/// settings, sign-ins, library index and offline playlists), both or neither. False when that doesn't
/// work, because something still has a file in them open: then the app goes on with the old ones, and
/// tries again at the next start.
pub fn take_over(local: &Path, roaming: &Path) -> bool {
    // An update can start the app while the last one's web view is still closing.
    for wait in [100, 200, 400, 800, 1500, 0] {
        if both(local, roaming) {
            return true;
        }
        std::thread::sleep(Duration::from_millis(wait));
    }
    false
}

fn both(local: &Path, roaming: &Path) -> bool {
    let Ok(moved) = one(local) else { return false };
    if one(roaming).is_ok() {
        return true;
    }
    if moved {
        let _ = std::fs::rename(local.join(NEW), local.join(OLD));
    }
    false
}

/// Whether there was a folder to rename. One that has the new name already is never touched.
fn one(dir: &Path) -> std::io::Result<bool> {
    let (old, new) = (dir.join(OLD), dir.join(NEW));
    if new.exists() || !old.is_dir() {
        return Ok(false);
    }
    std::fs::rename(old, new).map(|_| true)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::{file, read, tree, Sandbox};

    #[test]
    fn both_folders_get_the_new_name_once() {
        let sb = Sandbox::new("newid");
        let (local, roaming) = (sb.dir("local"), sb.dir("roaming"));
        assert!(take_over(&local, &roaming), "nothing to move is fine too");
        assert!(tree(&local).is_empty() && tree(&roaming).is_empty());

        file(&local.join(OLD).join("EBWebView/looks"), b"looks");
        file(&roaming.join(OLD).join("settings.json"), b"mine");
        assert!(take_over(&local, &roaming));
        assert_eq!(tree(&local), [format!("{NEW}/EBWebView/looks")]);
        assert_eq!(tree(&roaming), [format!("{NEW}/settings.json")]);

        // An older version that ran again since doesn't put its settings over these.
        file(&roaming.join(OLD).join("settings.json"), b"older");
        assert!(take_over(&local, &roaming));
        assert_eq!(read(&roaming.join(NEW).join("settings.json")).unwrap(), b"mine");
    }

    /// Windows doesn't rename a folder with an open file in it.
    #[cfg(windows)]
    #[test]
    fn neither_moves_while_one_is_in_use() {
        let sb = Sandbox::new("newid-busy");
        let (local, roaming) = (sb.dir("local"), sb.dir("roaming"));
        file(&local.join(OLD).join("looks"), b"looks");
        file(&roaming.join(OLD).join("settings.json"), b"mine");
        let open = std::fs::File::open(roaming.join(OLD).join("settings.json")).unwrap();
        assert!(!both(&local, &roaming));
        assert!(local.join(OLD).join("looks").exists() && roaming.join(OLD).join("settings.json").exists());
        assert!(!local.join(NEW).exists() && !roaming.join(NEW).exists());
        drop(open);
        assert!(both(&local, &roaming));
        assert!(local.join(NEW).join("looks").exists() && roaming.join(NEW).join("settings.json").exists());
    }
}
