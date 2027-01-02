//! Plexora engine: NAS library management, import pipeline, MusicBrainz tagging,
//! Plex control, and device sync with on-the-fly conversion.
//! Everything here is plain blocking Rust; the Tauri app calls it from worker threads.

pub mod art;
pub mod artwork;
pub mod cast;
pub mod cleanup;
pub mod codec;
pub mod covers;
pub mod deleted;
pub mod devices;
pub mod duplicates;
pub mod export;
pub mod ffmpeg;
mod googlecast;
pub mod importer;
pub mod library;
pub mod linkpic;
pub mod listening;
pub mod log;
pub mod lyrics;
mod missedplays;
pub mod mix;
pub mod musicbrainz;
pub mod newid;
pub mod newmusic;
pub mod nowplaying;
pub mod offline;
pub mod organize;
pub mod pathfmt;
pub mod player;
pub mod plex;
pub mod plexlib;
pub mod profiles;
pub mod remote;
pub mod secrets;
pub mod settings;
pub mod share;
pub mod sleep;
pub mod smart;
pub mod speakers;
pub mod spotify;
pub mod sync;
pub mod tags;
pub mod together;
pub mod update;
pub mod util;
pub mod wishbox;
#[cfg(test)]
mod testkit;

use anyhow::{bail, Result};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, RwLock};
use std::time::{Duration, Instant};

pub use settings::Settings;

static APP_VERSION: std::sync::OnceLock<String> = std::sync::OnceLock::new();

/// Set once at start-up by the app, before Core::open: its own version (this crate's is not the
/// app's). Sent to Plex (shown in the server's Dashboard), and in the user agent.
pub fn set_version(v: &str) {
    let _ = APP_VERSION.set(v.to_string());
}

/// The app's version (this crate's own until the app sets it).
pub fn version() -> &'static str {
    APP_VERSION.get().map(String::as_str).unwrap_or(env!("CARGO_PKG_VERSION"))
}

/// Event sink: (event name, JSON payload). The app forwards these to the UI.
pub type Emit = dyn Fn(&str, serde_json::Value) + Send + Sync;

pub fn progress(emit: &Emit, job: &str, phase: &str, done: usize, total: usize, current: &str) {
    emit(
        "progress",
        serde_json::json!({ "job": job, "phase": phase, "done": done, "total": total, "current": current }),
    );
}

pub struct Core {
    pub data_dir: PathBuf,
    settings: Mutex<Settings>,
    pub library: RwLock<library::Library>,
    cancel: AtomicBool,
    job: Mutex<Option<String>>,
    pub http: reqwest::blocking::Client,
    pub(crate) mb_gate: Mutex<Instant>,
    /// File sizes seen on the previous import-folder check (to tell when copying has finished).
    pub(crate) import_seen: Mutex<HashMap<String, u64>>,
    /// Plex album for each local album folder, and when that was worked out (see plex.rs).
    pub(crate) plex_folders: Mutex<Option<(Instant, HashMap<String, String>)>>,
    /// Spotify access token and when it stops working; time of the last Spotify request.
    pub(crate) spotify_access: Mutex<Option<(String, Instant)>>,
    pub(crate) spotify_gate: Mutex<Instant>,
    /// When the next Apple Music / Deezer search may be made (see covers.rs).
    pub(crate) itunes_gate: Mutex<Instant>,
    pub(crate) deezer_gate: Mutex<Instant>,
    /// The library as Plex has it, when the pages browse Plex (see plexlib.rs).
    pub(crate) plex_lib: Mutex<Option<plexlib::PlexLibrary>>,
    /// Lyrics found this session (None: the song has none), by song (see lyrics.rs).
    pub(crate) lyrics_cache: Mutex<HashMap<String, Option<lyrics::Lyrics>>>,
    /// When Plexora last looked for the server at a new address (see plex_find_server).
    pub(crate) plex_found_at: Mutex<Option<Instant>>,
    /// The better addresses tried last time that didn't answer (shown on the Plex page).
    pub(crate) plex_tried: Mutex<Vec<String>>,
    /// What's known of songs for mixing them (see mix.rs).
    pub(crate) mixing: mix::Store,
    /// plex.tv's address (a stand-in server's in tests).
    pub(crate) plextv: String,
    /// LRCLIB's address (a stand-in's in tests).
    pub(crate) lrclib: String,
    /// A check of the library folder for new music is running (see library_check).
    pub(crate) lib_checking: AtomicBool,
    /// Album folders just imported, and when Plex was asked to scan them: once Plex has added
    /// them they get their sharpest cover there (see plex_cover_followup in covers.rs).
    pub(crate) plex_cover_wait: Mutex<Vec<(String, Instant)>>,
    /// Playlists kept on this device: the download running, and offline.json's lock (offline.rs).
    pub(crate) offline: offline::OfflineCtl,
    /// Each friend's token for the server (plex.tv user id → token), from plex_friends: kept here,
    /// never sent to the page (see together.rs).
    pub(crate) friend_tokens: Mutex<HashMap<String, String>>,
}

pub struct JobGuard<'a> {
    core: &'a Core,
}

impl Drop for JobGuard<'_> {
    fn drop(&mut self) {
        *util::lock(&self.core.job) = None;
    }
}

impl Core {
    pub fn open(data_dir: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(&data_dir)?;
        log::init(&data_dir);
        let settings_path = data_dir.join("settings.json");
        let mut s = Settings::load(&settings_path);
        if s.plex.client_id.is_empty() {
            s.plex.client_id = util::new_id();
        }
        s.save(&settings_path)?;
        log::set_secrets(s.sign_ins());
        Core::with(data_dir, s)
    }

    /// The same settings, for a short job beside the app or without it (Android's wishlist
    /// check): nothing in the app's own folder is written, what it saves goes to `aside`.
    pub fn open_aside(data_dir: &std::path::Path, aside: PathBuf) -> Result<Self> {
        std::fs::create_dir_all(&aside)?;
        // The library as it is now, not as the last such job saw it.
        let _ = std::fs::remove_file(aside.join(plexlib::CACHE_FILE));
        let s = Settings::load(&data_dir.join("settings.json"));
        if s.plex.token.is_empty() {
            anyhow::bail!("Not signed in to Plex");
        }
        Core::with(aside, s)
    }

    fn with(data_dir: PathBuf, s: Settings) -> Result<Self> {
        let lib = library::Library::load(&data_dir.join("library.json"));
        let http = reqwest::blocking::Client::builder()
            .user_agent(format!("Plexora/{}", version()))
            .connect_timeout(Duration::from_secs(10))
            .timeout(Duration::from_secs(60))
            .build()?;
        Ok(Core {
            mixing: mix::Store::open(&data_dir),
            data_dir,
            settings: Mutex::new(s),
            library: RwLock::new(lib),
            cancel: AtomicBool::new(false),
            job: Mutex::new(None),
            http,
            mb_gate: Mutex::new(Instant::now().checked_sub(Duration::from_secs(5)).unwrap_or_else(Instant::now)),
            import_seen: Mutex::new(HashMap::new()),
            plex_folders: Mutex::new(None),
            spotify_access: Mutex::new(None),
            spotify_gate: Mutex::new(Instant::now()),
            itunes_gate: Mutex::new(Instant::now()),
            deezer_gate: Mutex::new(Instant::now()),
            plex_lib: Mutex::new(None),
            lyrics_cache: Mutex::new(HashMap::new()),
            plex_found_at: Mutex::new(None),
            plex_tried: Mutex::new(Vec::new()),
            plextv: "https://plex.tv".to_string(),
            lrclib: lyrics::LRCLIB.to_string(),
            lib_checking: AtomicBool::new(false),
            plex_cover_wait: Mutex::new(Vec::new()),
            offline: offline::OfflineCtl::default(),
            friend_tokens: Mutex::new(HashMap::new()),
        })
    }

    pub fn settings(&self) -> Settings {
        util::lock(&self.settings).clone()
    }

    /// The Plex sign-ins that song and picture links carry, with what stands for them in saved
    /// files: links are kept with the stand-in, and get today's sign-in back when read.
    fn link_tokens(&self) -> Vec<(String, &'static str)> {
        let s = util::lock(&self.settings);
        let mut v = vec![(s.plex.server_token.clone(), "{plex-server-token}"), (s.plex.token.clone(), "{plex-token}")];
        // Too short to be a real token: leave the text alone.
        v.retain(|(t, _)| t.len() >= 8);
        v
    }

    /// `text` with the Plex sign-ins replaced by their stand-ins, for writing to a file.
    pub(crate) fn hide_tokens(&self, text: &str) -> String {
        self.link_tokens().iter().fold(text.to_string(), |t, (tok, mark)| t.replace(tok.as_str(), mark))
    }

    /// The reverse of hide_tokens, for text read from a file.
    pub(crate) fn show_tokens(&self, text: &str) -> String {
        self.link_tokens().iter().fold(text.to_string(), |t, (tok, mark)| t.replace(mark, tok))
    }

    pub fn update_settings(&self, f: impl FnOnce(&mut Settings)) -> Result<Settings> {
        let mut g = util::lock(&self.settings);
        f(&mut g);
        g.save(&self.data_dir.join("settings.json"))?;
        log::set_secrets(g.sign_ins());
        Ok(g.clone())
    }

    /// What Settings → Diagnostics copies: the version, how things are set up (yes/no answers,
    /// no addresses or sign-ins), `extra` lines from the app, and the newest lines of the log.
    pub fn diagnostics(&self, app_version: &str, extra: &[String]) -> String {
        let s = self.settings();
        let yes = |b: bool| if b { "yes" } else { "no" };
        let via = |v: &str| if v.is_empty() { "unknown".to_string() } else { v.to_string() };
        let off = self.offline_state();
        let mut t = vec![
            format!("Plexora {app_version} on {} ({})", std::env::consts::OS, std::env::consts::ARCH),
            format!("Copied {} UTC", log::stamp(util::now_secs())),
            format!(
                "Plex: signed in {}, server picked {}, reached via {}, connection {}, music library picked {}",
                yes(!s.plex.token.is_empty()),
                yes(!s.plex.server_url.is_empty()),
                via(&s.plex.server_via),
                if s.plex.connect == "remote" { "remote address" } else { "automatic" },
                yes(!s.plex.section_key.is_empty()),
            ),
            format!("Remote control set up: {}", yes(!s.plex.player_token.is_empty())),
            format!("Spotify connected: {}", yes(!s.spotify.refresh_token.is_empty())),
            format!("Library folder set: {}", yes(!s.library_path.is_empty())),
            format!("Offline: {} playlists, {} songs, {} MB", off.playlists.len(), off.files.len(), off.size / 1_048_576),
        ];
        t.extend(extra.iter().cloned());
        t.push(String::new());
        t.push("Recent log (newest last):".into());
        let recent = log::recent(150);
        t.push(if recent.is_empty() { "(nothing logged)".into() } else { recent });
        log::scrub(&t.join("\n"), &s.sign_ins())
    }

    /// Replace user-editable settings while keeping things the UI doesn't manage.
    pub fn save_settings(&self, new: Settings) -> Result<Settings> {
        let mut new_spotify_app = false;
        let saved = self.update_settings(|s| {
            let client_id = s.plex.client_id.clone();
            // The Spotify sign-in is renewed here in the background, so the page's copy may be
            // out of date: keep ours, unless the page switched to a different Spotify app.
            let spotify = s.spotify.clone();
            // Likewise the remote-control player's sign-in, which is set up outside the page.
            let (player_id, player_token) = (s.plex.player_client_id.clone(), s.plex.player_token.clone());
            // And the server's address, which Plexora moves by itself when the server turns up at
            // a new one (plex_find_server): the page's copy may still have the old address.
            let server = (s.plex.server_url.clone(), s.plex.server_id.clone(), s.plex.server_url_before.clone(), s.plex.server_token.clone());
            let found = (s.plex.home_urls.clone(), s.plex.server_via.clone());
            let same_sign_in = !new.plex.token.is_empty() && new.plex.token == s.plex.token;
            *s = new;
            if same_sign_in {
                (s.plex.server_url, s.plex.server_id, s.plex.server_url_before, s.plex.server_token) = server;
                (s.plex.home_urls, s.plex.server_via) = found;
            }
            if s.plex.client_id.is_empty() {
                s.plex.client_id = client_id;
            }
            if s.plex.token.is_empty() {
                // Signed out of Plex: the player's sign-in goes too.
                s.plex.player_token.clear();
            } else {
                s.plex.player_client_id = player_id;
                s.plex.player_token = player_token;
            }
            new_spotify_app = s.spotify.client_id.trim() != spotify.client_id.trim();
            if new_spotify_app {
                s.spotify.refresh_token.clear();
                s.spotify.user_name.clear();
            } else {
                s.spotify.refresh_token = spotify.refresh_token;
                s.spotify.user_name = spotify.user_name;
            }
        })?;
        if new_spotify_app {
            *util::lock(&self.spotify_access) = None;
        }
        Ok(saved)
    }

    pub fn begin_job(&self, name: &str) -> Result<JobGuard<'_>> {
        let mut j = util::lock(&self.job);
        if let Some(cur) = j.as_ref() {
            bail!("Busy: \"{cur}\" is still running. Wait for it to finish or cancel it.");
        }
        *j = Some(name.to_string());
        self.cancel.store(false, Ordering::SeqCst);
        Ok(JobGuard { core: self })
    }

    pub fn current_job(&self) -> Option<String> {
        util::lock(&self.job).clone()
    }

    pub fn cancel(&self) {
        self.cancel.store(true, Ordering::SeqCst);
    }

    pub fn cancelled(&self) -> bool {
        self.cancel.load(Ordering::SeqCst)
    }

    pub fn library_root(&self) -> Result<PathBuf> {
        let s = self.settings();
        let p = s.library_path.trim();
        if p.is_empty() {
            bail!("Set your music library folder in Settings first.");
        }
        let p = PathBuf::from(p);
        if !p.is_dir() {
            bail!("Can't reach the library folder {}. Is the NAS on and the share connected?", p.display());
        }
        Ok(p)
    }

    pub fn save_library(&self) -> Result<()> {
        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        lib.save(&self.data_dir.join("library.json"))
    }

    pub fn cache_dir(&self, sub: &str) -> PathBuf {
        self.data_dir.join("cache").join(sub)
    }

    pub fn clear_cache(&self) -> Result<u64> {
        let dir = self.data_dir.join("cache");
        let size = util::dir_size(&dir);
        if dir.exists() {
            std::fs::remove_dir_all(&dir)?;
        }
        Ok(size)
    }

    pub fn all_profiles(&self) -> Vec<profiles::Profile> {
        let mut v = profiles::builtin();
        v.extend(self.settings().custom_profiles);
        v
    }

    pub fn profile(&self, id: &str) -> profiles::Profile {
        let all = self.all_profiles();
        all.iter()
            .find(|p| p.id == id)
            .or_else(|| all.iter().find(|p| p.id == "generic-mp3"))
            .cloned()
            .unwrap_or_default()
    }
}
