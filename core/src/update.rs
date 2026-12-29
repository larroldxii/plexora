//! Is there a newer Plexora? The finished installers are published as releases of Plexora's own
//! (public) GitHub repository; this reads the newest one, and on Windows installs it.

use crate::Core;
use anyhow::{anyhow, bail, Context, Result};
use serde::Serialize;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

/// Where releases are published (tag "v0.3.73", with the APK and the Windows installer).
pub const RELEASES: &str = "larroldxii/plexora";

#[derive(Serialize, Clone, Debug, Default)]
pub struct UpdateInfo {
    pub current: String,
    pub latest: String,
    /// `latest` is newer than `current`.
    pub newer: bool,
    /// What's new, as written for the release.
    pub notes: String,
    /// The release's page.
    pub page_url: String,
    /// This platform's download ("" when the release has none: use the page).
    pub download_url: String,
    /// The download's size and SHA-256 as GitHub has them (0 and "" when it doesn't say).
    pub size: u64,
    pub sha256: String,
    /// Plexora can install it itself (`update_install`).
    pub installs: bool,
}

impl UpdateInfo {
    /// Only this repository's own files, that can be checked once they're here.
    fn checkable(&self) -> bool {
        self.download_url.starts_with(&format!("https://github.com/{RELEASES}/releases/download/"))
            && self.size > 0
            && self.sha256.len() == 64
            && self.sha256.bytes().all(|b| b.is_ascii_hexdigit())
    }
}

/// "v0.3.72" or "0.3.72" -> [0, 3, 72]; anything that isn't a number counts as 0.
fn parts(v: &str) -> Vec<u64> {
    v.trim().trim_start_matches(['v', 'V']).split(['.', '-', '+']).take(3).map(|p| p.parse().unwrap_or(0)).collect()
}

pub fn is_newer(latest: &str, current: &str) -> bool {
    let (mut a, mut b) = (parts(latest), parts(current));
    a.resize(3, 0);
    b.resize(3, 0);
    a > b
}

/// Reads GitHub's answer for a release. `suffix` picks the download, e.g. "-android.apk".
pub fn from_release(v: &Value, current: &str, suffix: &str) -> Result<UpdateInfo> {
    let tag = v["tag_name"].as_str().filter(|t| !t.is_empty()).ok_or_else(|| anyhow!("No release found"))?;
    let latest = tag.trim_start_matches(['v', 'V']).to_string();
    let file = v["assets"]
        .as_array()
        .into_iter()
        .flatten()
        .find(|a| a["name"].as_str().is_some_and(|n| n.to_ascii_lowercase().ends_with(suffix)))
        .unwrap_or(&Value::Null);
    let mut info = UpdateInfo {
        newer: is_newer(&latest, current),
        current: current.to_string(),
        latest,
        notes: v["body"].as_str().unwrap_or_default().trim().to_string(),
        page_url: v["html_url"].as_str().unwrap_or_default().to_string(),
        download_url: file["browser_download_url"].as_str().unwrap_or_default().to_string(),
        size: file["size"].as_u64().unwrap_or(0),
        sha256: file["digest"].as_str().and_then(|d| d.strip_prefix("sha256:")).unwrap_or_default().to_ascii_lowercase(),
        installs: false,
    };
    info.installs = cfg!(windows) && info.checkable();
    Ok(info)
}

/// Downloads `url` to `to`, telling `at` how many bytes are here. It's only kept when it has this
/// size and SHA-256.
fn fetch(http: &reqwest::blocking::Client, url: &str, size: u64, sha256: &str, to: &Path, at: &dyn Fn(u64)) -> Result<()> {
    let got = (|| -> Result<()> {
        // (a slow connection takes a while: no overall limit but an hour)
        let mut r = http.get(url).timeout(Duration::from_secs(3600)).send()?.error_for_status()?;
        let mut out = std::fs::File::create(to)?;
        let mut hash = Sha256::new();
        let mut buf = vec![0u8; 64 * 1024];
        let mut have = 0u64;
        loop {
            let n = r.read(&mut buf)?;
            if n == 0 {
                break;
            }
            have += n as u64;
            if have > size {
                break;
            }
            out.write_all(&buf[..n])?;
            hash.update(&buf[..n]);
            at(have);
        }
        out.sync_all()?;
        if have != size || format!("{:x}", hash.finalize()) != sha256 {
            bail!("The update didn't arrive whole. Try again.");
        }
        Ok(())
    })();
    if got.is_err() {
        let _ = std::fs::remove_file(to);
    }
    got
}

impl Core {
    /// The newest published release, compared with `current` (the app's version).
    pub fn update_check(&self, current: &str, suffix: &str) -> Result<UpdateInfo> {
        let r = self
            .http
            .get(format!("https://api.github.com/repos/{RELEASES}/releases/latest"))
            .header("Accept", "application/vnd.github+json")
            .timeout(Duration::from_secs(15))
            .send()
            .map_err(|e| anyhow!("Couldn't reach GitHub: {e}"))?;
        if r.status().as_u16() == 404 {
            return Err(anyhow!("No releases have been published yet"));
        }
        if !r.status().is_success() {
            return Err(anyhow!("GitHub answered {}", r.status()));
        }
        from_release(&r.json()?, current, suffix)
    }

    /// Downloads the newest version's installer, checks it, and hands it to `start`. Nothing else
    /// that changes files (an import, a sync, a download) runs meanwhile, as starting it closes Plexora.
    pub fn update_install(&self, current: &str, suffix: &str, emit: &crate::Emit, start: impl FnOnce(&Path) -> Result<()>) -> Result<()> {
        let _job = self.begin_job("Update")?;
        if self.offline_busy() {
            bail!("Songs are still being downloaded. Update once they're done.");
        }
        // (asked again, so that what's installed is never what a page said)
        let u = self.update_check(current, suffix)?;
        if !u.newer {
            bail!("This is the newest version.");
        }
        if !u.checkable() {
            bail!("This version can't be installed from here. Get it from its page on GitHub.");
        }
        let dir = self.update_dir();
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir)?;
        // (its version is part of a file's name: digits and dots only)
        let name: String = u.latest.chars().filter(|c| c.is_ascii_digit() || *c == '.').collect();
        let file = dir.join(format!("Plexora-{name}{suffix}"));
        let shown = std::cell::Cell::new(u64::MAX);
        fetch(&self.http, &u.download_url, u.size, &u.sha256, &file, &|have| {
            let percent = have * 100 / u.size;
            if shown.replace(percent) != percent {
                emit("update", serde_json::json!({ "version": u.latest, "percent": percent }));
            }
        })
        .context("Couldn't download the update")?;
        start(&file).context("Couldn't start the installer")
    }

    fn update_dir(&self) -> PathBuf {
        self.cache_dir("update")
    }

    /// Removes the installer of an update that's in place.
    pub fn update_tidy(&self) {
        let _ = std::fs::remove_dir_all(self.update_dir());
    }

    /// What's new in `version`: its release's notes ("" when it has none, or wasn't published).
    pub fn update_notes(&self, version: &str) -> Result<String> {
        let r = self
            .http
            .get(format!("https://api.github.com/repos/{RELEASES}/releases/tags/v{}", version.trim_start_matches(['v', 'V'])))
            .header("Accept", "application/vnd.github+json")
            .timeout(Duration::from_secs(15))
            .send()
            .map_err(|e| anyhow!("Couldn't reach GitHub: {e}"))?;
        if r.status().as_u16() == 404 {
            return Ok(String::new());
        }
        if !r.status().is_success() {
            return Err(anyhow!("GitHub answered {}", r.status()));
        }
        let v: Value = r.json()?;
        Ok(v["body"].as_str().unwrap_or_default().trim().to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn versions_compare_as_numbers() {
        assert!(is_newer("v0.3.73", "0.3.72"));
        assert!(is_newer("0.3.100", "0.3.99"));
        assert!(is_newer("0.4.0", "0.3.99"));
        assert!(!is_newer("0.3.72", "0.3.72"));
        assert!(!is_newer("v0.3.7", "0.3.72"));
        assert!(!is_newer("", "0.3.72"));
    }

    #[test]
    fn a_release_gives_this_platforms_download() {
        let v = json!({
            "tag_name": "v0.3.73",
            "html_url": "https://github.com/x/y/releases/tag/v0.3.73",
            "body": " Widget fixes \n",
            "assets": [
                { "name": "Plex.Hub_0.3.73_x64-setup.exe", "browser_download_url": "https://dl/setup.exe" },
                { "name": "Plexora-0.3.73-android.apk", "browser_download_url": "https://dl/app.apk" }
            ]
        });
        let a = from_release(&v, "0.3.72", "-android.apk").unwrap();
        assert!(a.newer);
        assert_eq!(a.latest, "0.3.73");
        assert_eq!(a.download_url, "https://dl/app.apk");
        assert_eq!(a.notes, "Widget fixes");
        assert_eq!(from_release(&v, "0.3.72", "-setup.exe").unwrap().download_url, "https://dl/setup.exe");
        assert!(!from_release(&v, "0.3.73", "-setup.exe").unwrap().newer);
        assert!(from_release(&json!({}), "0.3.72", ".apk").is_err());
    }

    #[test]
    fn only_a_file_that_can_be_checked_is_installed() {
        let sha = "b5b72d2b735d163625eeadfc084fb78c4bcf0b00f81d79e9b05f8b54c9aa995a";
        let read = |url: &str, digest: Value, size: u64| {
            let v = json!({ "tag_name": "v1.3.0", "assets": [{ "name": "Plexora-1.3.0-windows-setup.exe", "browser_download_url": url, "digest": digest, "size": size }] });
            from_release(&v, "1.2.1", "-setup.exe").unwrap()
        };
        let ours = "https://github.com/larroldxii/plexora/releases/download/v1.3.0/Plexora-1.3.0-windows-setup.exe";
        let u = read(ours, json!(format!("sha256:{sha}")), 9);
        assert!(u.checkable());
        assert_eq!((u.installs, u.sha256.as_str(), u.size), (cfg!(windows), sha, 9));
        assert!(!read(ours, Value::Null, 9).checkable());
        assert!(!read(ours, json!("sha256:12"), 9).checkable());
        assert!(!read(ours, json!(format!("sha256:{sha}")), 0).checkable());
        assert!(!read("https://github.com/other/plexora/releases/download/a-setup.exe", json!(format!("sha256:{sha}")), 9).checkable());
    }

    #[test]
    fn a_download_is_only_kept_when_its_the_right_one() {
        let (bx, _) = crate::testkit::plex("update", |a| (a.path == "/setup.exe").then(|| "the installer".to_string()));
        let core = bx.core();
        let url = |p: &str| format!("{}{p}", core.settings().plex.server_url);
        let sha = format!("{:x}", Sha256::digest(b"the installer"));
        let to = bx.dir("updates").join("setup.exe");
        let have = std::cell::Cell::new(0);
        fetch(&core.http, &url("/setup.exe"), 13, &sha, &to, &|n| have.set(n)).unwrap();
        assert_eq!((std::fs::read(&to).unwrap(), have.get()), (b"the installer".to_vec(), 13));
        // Something else, too long, cut short or not there: nothing stays behind.
        let other = format!("{:x}", Sha256::digest(b"another one!!"));
        for (path, size, sha) in [("/setup.exe", 13, &other), ("/setup.exe", 5, &sha), ("/setup.exe", 14, &sha), ("/gone.exe", 13, &sha)] {
            assert!(fetch(&core.http, &url(path), size, sha, &to, &|_| {}).is_err(), "{path} {size}");
            assert!(!to.exists());
        }
    }

    /// Downloads the newest release for real, without starting it.
    #[test]
    #[ignore = "asks GitHub"]
    fn the_newest_release_arrives() {
        let bx = crate::testkit::Sandbox::new("update-real");
        let core = bx.core();
        core.update_install("1.0.0", "-setup.exe", &crate::testkit::quiet(), |f| {
            assert!(std::fs::read(f)?.starts_with(b"MZ"), "{f:?}");
            Ok(())
        })
        .unwrap();
        core.update_tidy();
        assert!(!core.update_dir().exists());
    }

    #[test]
    fn an_update_waits_for_whats_running() {
        let bx = crate::testkit::Sandbox::new("update-busy");
        let _job = bx.core().begin_job("Sync").unwrap();
        let e = bx.core().update_install("1.0.0", "-setup.exe", &crate::testkit::quiet(), |_| panic!("started")).unwrap_err();
        assert!(e.to_string().contains("Sync"), "{e}");
    }
}
