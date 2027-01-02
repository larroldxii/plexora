use crate::profiles::Profile;
use crate::secrets::{self, SecretBox};
use crate::util;
use anyhow::Result;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
use std::path::Path;

fn open_secrets(hex: &str, sb: Option<&dyn SecretBox>) -> Option<Secrets> {
    let plain = sb?.open(&secrets::from_hex(hex)?).ok()?;
    serde_json::from_slice(&plain).ok()
}

/// The file's sealed sign-ins, when there are some and they can't be opened here.
fn unreadable_sealed(path: &Path, sb: Option<&dyn SecretBox>) -> Option<String> {
    let v: Value = serde_json::from_slice(&std::fs::read(path).ok()?).ok()?;
    let hex = v.get(SEALED)?.as_str()?;
    match open_secrets(hex, sb) {
        Some(_) => None, // readable, so emptied on purpose (signed out)
        None => Some(hex.to_string()),
    }
}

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
    /// Ask Deezer for new albums by the favourite artists (see newmusic.rs). Off until turned on:
    /// it's sent their names.
    pub new_music: bool,
    /// Windows: closing the window puts Plexora by the clock, where the music goes on.
    pub close_to_tray: bool,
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
            new_music: false,
            close_to_tray: false,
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
    /// its address changes. Empty for servers picked before Plexora 0.3.5 (found by name then).
    pub server_id: String,
    /// The address the server had before Plexora last found it at a new one, so songs saved with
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
    /// Plexora as a player that Plexamp and Plex apps can control (see remote.rs): its own
    /// device on the Plex account, and that device's sign-in. Empty until it's set up.
    pub player_client_id: String,
    pub player_token: String,
    /// What this device is called in Plex (Plexamp's cast list, Plex's Now Playing, other
    /// Plexoras' cast lists). Empty: "Plexora". See Core::device_name.
    pub device_name: String,
}

/// Copying playlists to Spotify, through the user's own Spotify developer app.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct SpotifySettings {
    /// Client ID of the developer app the user registered at developer.spotify.com.
    pub client_id: String,
    /// Kept after signing in; renewed by Plexora, never edited on the settings page.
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

/// The sign-ins, sealed together into settings.json's "sealed" (see secrets.rs).
#[derive(Serialize, Deserialize, Default, PartialEq)]
#[serde(default)]
struct Secrets {
    plex_token: String,
    plex_server_token: String,
    plex_player_token: String,
    spotify_refresh_token: String,
}

/// settings.json's key for the sealed sign-ins.
const SEALED: &str = "sealed";

impl Settings {
    pub fn load(path: &Path) -> Settings {
        Self::load_with(path, secrets::secret_box())
    }

    pub fn save(&self, path: &Path) -> Result<()> {
        self.save_with(path, secrets::secret_box())
    }

    /// Every sign-in kept here, to keep out of the log (log.rs).
    pub fn sign_ins(&self) -> Vec<String> {
        [&self.plex.token, &self.plex.server_token, &self.plex.player_token, &self.spotify.refresh_token]
            .into_iter()
            .filter(|t| !t.is_empty())
            .cloned()
            .collect()
    }

    fn secrets(&self) -> Secrets {
        Secrets {
            plex_token: self.plex.token.clone(),
            plex_server_token: self.plex.server_token.clone(),
            plex_player_token: self.plex.player_token.clone(),
            spotify_refresh_token: self.spotify.refresh_token.clone(),
        }
    }

    fn put_secrets(&mut self, s: Secrets) {
        self.plex.token = s.plex_token;
        self.plex.server_token = s.plex_server_token;
        self.plex.player_token = s.plex_player_token;
        self.spotify.refresh_token = s.spotify_refresh_token;
    }

    /// Reads settings.json. Sign-ins from files written before they were sealed are read as they
    /// are (and sealed at the next save). Sealed ones that can't be opened (the file came from
    /// another PC or phone, or the app was reinstalled) are left empty: sign in again.
    fn load_with(path: &Path, sb: Option<&dyn SecretBox>) -> Settings {
        let Some(mut v) = std::fs::read(path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else {
            return Settings::default();
        };
        let sealed = v.as_object_mut().and_then(|o| o.remove(SEALED));
        let mut s: Settings = serde_json::from_value(v).unwrap_or_default();
        if let Some(open) = sealed.as_ref().and_then(|x| x.as_str()).and_then(|h| open_secrets(h, sb)) {
            s.put_secrets(open);
        }
        s
    }

    fn save_with(&self, path: &Path, sb: Option<&dyn SecretBox>) -> Result<()> {
        let mut v = serde_json::to_value(self)?;
        let secrets = self.secrets();
        let sealed = if secrets == Secrets::default() {
            // Nothing to keep, unless the file holds sign-ins this device couldn't open: keep
            // those as they are rather than lose them (a Keystore that was briefly unavailable).
            unreadable_sealed(path, sb)
        } else {
            let json = serde_json::to_vec(&secrets)?;
            sb.and_then(|b| b.seal(&json).ok()).map(|x| secrets::to_hex(&x))
        };
        if let (Some(sealed), Some(o)) = (sealed, v.as_object_mut()) {
            o["plex"]["token"] = Value::String(String::new());
            o["plex"]["server_token"] = Value::String(String::new());
            o["plex"]["player_token"] = Value::String(String::new());
            o["spotify"]["refresh_token"] = Value::String(String::new());
            o.insert(SEALED.into(), Value::String(sealed));
        }
        // No box (or it failed): the sign-ins stay in the file as before, rather than be lost.
        util::write_atomic(path, &serde_json::to_vec_pretty(&v)?)?;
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

#[cfg(test)]
mod tests {
    use super::*;
    use std::io;

    /// Stands in for DPAPI or the Keystore: reversible, and different per "device".
    struct FakeBox(u8);
    impl SecretBox for FakeBox {
        fn seal(&self, plain: &[u8]) -> io::Result<Vec<u8>> {
            Ok(std::iter::once(self.0).chain(plain.iter().map(|b| b ^ 0x5a)).collect())
        }
        fn open(&self, sealed: &[u8]) -> io::Result<Vec<u8>> {
            match sealed.split_first() {
                Some((&id, rest)) if id == self.0 => Ok(rest.iter().map(|b| b ^ 0x5a).collect()),
                _ => Err(io::Error::new(io::ErrorKind::InvalidData, "another device's key")),
            }
        }
    }

    fn signed_in() -> Settings {
        let mut s = Settings::default();
        s.library_path = "M:\\".into();
        s.plex.server_url = "http://192.168.1.5:32400".into();
        s.plex.token = "accountTOKEN1".into();
        s.plex.server_token = "serverTOKEN2".into();
        s.plex.player_token = "playerTOKEN3".into();
        s.spotify.refresh_token = "spotifyTOKEN4".into();
        s
    }

    fn temp(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("plexhub-settings-{name}-{}", util::new_id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir.join("settings.json")
    }

    fn text(p: &Path) -> String {
        std::fs::read_to_string(p).unwrap()
    }

    #[test]
    fn sign_ins_are_sealed_in_the_file_and_come_back() {
        let p = temp("sealed");
        let b = FakeBox(1);
        signed_in().save_with(&p, Some(&b)).unwrap();
        let file = text(&p);
        for t in ["accountTOKEN1", "serverTOKEN2", "playerTOKEN3", "spotifyTOKEN4"] {
            assert!(!file.contains(t), "{t} is in the file");
        }
        assert!(file.contains("192.168.1.5"), "the rest stays readable");
        let back = Settings::load_with(&p, Some(&b));
        assert_eq!(back.plex.token, "accountTOKEN1");
        assert_eq!(back.plex.server_token, "serverTOKEN2");
        assert_eq!(back.plex.player_token, "playerTOKEN3");
        assert_eq!(back.spotify.refresh_token, "spotifyTOKEN4");
        assert_eq!(back.library_path, "M:\\");
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }

    #[test]
    fn an_older_plain_file_is_read_then_sealed() {
        let p = temp("plain");
        signed_in().save_with(&p, None).unwrap();
        assert!(text(&p).contains("accountTOKEN1"));
        let b = FakeBox(1);
        let s = Settings::load_with(&p, Some(&b));
        assert_eq!(s.plex.token, "accountTOKEN1");
        s.save_with(&p, Some(&b)).unwrap();
        assert!(!text(&p).contains("accountTOKEN1"));
        assert_eq!(Settings::load_with(&p, Some(&b)).plex.token, "accountTOKEN1");
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }

    #[test]
    fn another_devices_file_loses_only_the_sign_ins_and_keeps_them_sealed() {
        let p = temp("other");
        signed_in().save_with(&p, Some(&FakeBox(1))).unwrap();
        let here = FakeBox(2);
        let s = Settings::load_with(&p, Some(&here));
        assert_eq!(s.plex.token, "");
        assert_eq!(s.plex.server_url, "http://192.168.1.5:32400");
        // Saving without signing in again keeps the sealed sign-ins as they were...
        s.save_with(&p, Some(&here)).unwrap();
        assert_eq!(Settings::load_with(&p, Some(&FakeBox(1))).plex.token, "accountTOKEN1");
        // ...and signing in replaces them.
        let mut s = s;
        s.plex.token = "newTOKEN".into();
        s.save_with(&p, Some(&here)).unwrap();
        assert_eq!(Settings::load_with(&p, Some(&here)).plex.token, "newTOKEN");
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }

    #[test]
    fn signing_out_clears_the_sealed_sign_ins() {
        let p = temp("signout");
        let b = FakeBox(1);
        signed_in().save_with(&p, Some(&b)).unwrap();
        let mut s = Settings::load_with(&p, Some(&b));
        s.put_secrets(Secrets::default());
        s.save_with(&p, Some(&b)).unwrap();
        assert!(!text(&p).contains(SEALED));
        assert_eq!(Settings::load_with(&p, Some(&b)).plex.token, "");
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }

    #[test]
    fn without_a_box_nothing_is_lost() {
        let p = temp("nobox");
        signed_in().save_with(&p, None).unwrap();
        assert_eq!(Settings::load_with(&p, None).spotify.refresh_token, "spotifyTOKEN4");
        // A sealed file read where nothing can open it keeps its sealed sign-ins.
        signed_in().save_with(&p, Some(&FakeBox(1))).unwrap();
        let s = Settings::load_with(&p, None);
        s.save_with(&p, None).unwrap();
        assert_eq!(Settings::load_with(&p, Some(&FakeBox(1))).plex.token, "accountTOKEN1");
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }
}
