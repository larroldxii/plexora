//! Is there a newer Plexora? The finished installers are published as releases of Plexora's own
//! (public) GitHub repository; this reads the newest one.

use crate::Core;
use anyhow::{anyhow, Result};
use serde::Serialize;
use serde_json::Value;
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
    let download_url = v["assets"]
        .as_array()
        .into_iter()
        .flatten()
        .find(|a| a["name"].as_str().is_some_and(|n| n.to_ascii_lowercase().ends_with(suffix)))
        .and_then(|a| a["browser_download_url"].as_str())
        .unwrap_or_default()
        .to_string();
    Ok(UpdateInfo {
        newer: is_newer(&latest, current),
        current: current.to_string(),
        latest,
        notes: v["body"].as_str().unwrap_or_default().trim().to_string(),
        page_url: v["html_url"].as_str().unwrap_or_default().to_string(),
        download_url,
    })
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
}
