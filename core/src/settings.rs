use crate::profiles::Profile;
use crate::util;
use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::Path;

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Settings {
    /// Music library root, e.g. `\\DS920\music` or `M:\` (mapped drive).
    pub library_path: String,
    /// Naming template for organizing and importing, relative to the library root.
    pub organize_pattern: String,
    /// Folder on this PC where new purchases / CD rips are dropped.
    pub import_path: String,
    /// "move" or "copy"
    pub import_mode: String,
    pub auto_import: bool,
    pub scan_plex_after_import: bool,
    pub folder_art_on_import: bool,
    pub folder_art_size: u32,
    /// Empty = auto-detect (next to the app, WinGet, or PATH).
    pub ffmpeg_path: String,
    /// 0 = automatic
    pub convert_threads: u32,
    /// Optional email/URL included in the MusicBrainz User-Agent, as they request.
    pub mb_contact: String,
    /// Look up lyrics on LRCLIB (lrclib.net) when Plex and the song's file have none.
    pub lyrics_online: bool,
    pub plex: PlexSettings,
    pub spotify: SpotifySettings,
    pub devices: BTreeMap<String, DeviceConfig>,
    pub folder_targets: Vec<FolderTarget>,
    pub custom_profiles: Vec<Profile>,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            library_path: String::new(),
            organize_pattern: "{albumartist}/{album}/{disc-}{track:02} - {title}".into(),
            import_path: String::new(),
            import_mode: "move".into(),
            auto_import: false,
            scan_plex_after_import: true,
            folder_art_on_import: true,
            folder_art_size: 500,
            ffmpeg_path: String::new(),
            convert_threads: 0,
            mb_contact: String::new(),
            lyrics_online: true,
            plex: PlexSettings::default(),
            spotify: SpotifySettings::default(),
            devices: BTreeMap::new(),
            folder_targets: Vec::new(),
            custom_profiles: Vec::new(),
        }
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct PlexSettings {
    pub token: String,
    pub server_url: String,
    pub server_name: String,
    pub server_token: String,
    /// The server's own id (its "machine identifier"), so it can be found again on plex.tv when
    /// its address changes. Empty for servers picked before Plex Hub 0.3.5 (found by name then).
    pub server_id: String,
    /// The address the server had before Plex Hub last found it at a new one, so songs saved with
    /// the old address (the queue, history) can be moved over.
    pub server_url_before: String,
    /// Home-network addresses the server has answered at, newest first: tried before plex.tv's
    /// list, which can give a home address the phone can't reach (a server in Docker reports its
    /// container's address, say).
    pub home_urls: Vec<String>,
    /// How the saved address reaches the server: "home", "outside", "relay" (Plex's relay: slow,
    /// and it won't send the original files) or "" when not known.
    pub server_via: String,
    /// Which address to use when several answer: "" (automatic: the home address at home, the
    /// remote one away) or "remote" (the remote address everywhere, which needs Remote Access on
    /// the server; the home address and the relay only when it doesn't answer).
    pub connect: String,
    pub section_key: String,
    pub section_title: String,
    pub client_id: String,
    /// How Plex sees the library, e.g. `/volume1/music`.
    pub server_prefix: String,
    /// How this PC sees the same folder, e.g. `\\DS920\music`.
    pub local_prefix: String,
    /// Plex Hub as a player that Plexamp and Plex apps can control (see remote.rs): its own
    /// device on the Plex account, and that device's sign-in. Empty until it's set up.
    pub player_client_id: String,
    pub player_token: String,
}

/// Copying playlists to Spotify, through the user's own Spotify developer app.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct SpotifySettings {
    /// Client ID of the developer app the user registered at developer.spotify.com.
    pub client_id: String,
    /// Kept after signing in; renewed by Plex Hub, never edited on the settings page.
    pub refresh_token: String,
    pub user_name: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct Selection {
    pub all: bool,
    /// Album artist names
    pub artists: Vec<String>,
    /// Album ids (library-relative folder paths)
    pub albums: Vec<String>,
    /// Plex playlist ratingKeys
    pub playlists: Vec<String>,
    /// Plex playlist titles, for display and playlist file names
    pub playlist_names: BTreeMap<String, String>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct DeviceConfig {
    pub name: String,
    pub profile_id: String,
    pub selection: Selection,
    /// Remove files this app put on the device that are no longer selected.
    pub delete_removed: bool,
    pub write_playlists: bool,
    pub last_sync: u64,
}

impl Default for DeviceConfig {
    fn default() -> Self {
        DeviceConfig {
            name: String::new(),
            profile_id: String::new(),
            selection: Selection { all: true, ..Default::default() },
            delete_removed: true,
            write_playlists: true,
            last_sync: 0,
        }
    }
}

/// A folder treated like a device (Zune / iTunes export, SD card reader, etc.).
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct FolderTarget {
    pub key: String,
    pub name: String,
    pub path: String,
}

impl Settings {
    pub fn load(path: &Path) -> Settings {
        std::fs::read(path)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    pub fn save(&self, path: &Path) -> Result<()> {
        util::write_atomic(path, &serde_json::to_vec_pretty(self)?)?;
        Ok(())
    }

    pub fn plex_server_token(&self) -> &str {
        if self.plex.server_token.is_empty() {
            &self.plex.token
        } else {
            &self.plex.server_token
        }
    }
}
