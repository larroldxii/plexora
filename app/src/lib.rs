// Plexora — Tauri shell of the Windows app. All real work lives in the
// `plexora-core` crate; this file exposes it to the UI as commands and forwards progress events.

use plexora_core as mh;
use mh::cleanup::CleanupReport;
use mh::duplicates::{CopyId, Deleted, Duplicates};
use mh::covers::{CoverApplyResult, CoverPushResult, CoverScan};
use mh::export::CsvExportResult;
use mh::spotify::{SpotifyCopyResult, SpotifyStatus};
use mh::devices::Device;
use mh::ffmpeg::FfmpegStatus;
use mh::importer::{ImportGroup, ImportResult};
use mh::library::{AlbumDetail, AlbumSummary, FolderArtResult, ScanSummary, TrackRow};
use mh::lyrics::{Lyrics, LyricsQuery};
use mh::musicbrainz::MbRelease;
use mh::offline::{DownloadResult, OfflineAsk, OfflineState, SavedLyrics};
use mh::organize::{Move, OrganizeResult};
use mh::plexlib::{BrowseValue, RecentAlbum};
use mh::player::{output::OutputInfo, Player, Status as PlayerStatus, TrackReq};
use mh::cast::{Cast, CastPlayer, CastSession};
use mh::plex::PlexPlayQueue;
use mh::remote::{Ctx as RemoteCtx, Remote, RemoteStatus};
use mh::sleep::{Hooks as SleepHooks, SleepTimer};
use mh::plex::{PlexAccount, PlexAlbum, PlexPin, PlexPlaylist, PlexSection, PlexServer, PlexStatus, PlexTrack, TrackRating};
use mh::profiles::Profile;
use mh::settings::{DeviceConfig, Settings};
use mh::sync::{SyncResult, SyncSummary};
use mh::tags::TagEdit;
use mh::wishbox::{SETUP, WISHLIST};
use mh::Core;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Listener, Manager, State};

struct AppState {
    core: Arc<Core>,
    player: Arc<Player>,
    remote: Arc<Remote>,
    cast: Arc<Cast>,
    sleep: SleepTimer,
}

type Res<T> = Result<T, String>;

fn emitter(app: &AppHandle) -> impl Fn(&str, serde_json::Value) + Send + Sync + 'static {
    let app = app.clone();
    move |event: &str, payload: serde_json::Value| {
        let _ = app.emit(event, payload);
    }
}

/// Run blocking core work on a worker thread so the UI stays responsive.
async fn work<T, F>(state: &State<'_, AppState>, f: F) -> Res<T>
where
    T: Send + 'static,
    F: FnOnce(Arc<Core>) -> anyhow::Result<T> + Send + 'static,
{
    let core = state.core.clone();
    tauri::async_runtime::spawn_blocking(move || f(core))
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| {
            let msg = format!("{e:#}");
            mh::log::error(&format!("{}: {msg}", command_name::<F>()));
            mh::log::shown(&msg)
        })
}

/// The command a `work` closure belongs to, from its type's name ("plexora_lib::plex_servers::{{closure}}").
fn command_name<F>() -> &'static str {
    let t = std::any::type_name::<F>();
    t.split("::").take_while(|p| !p.starts_with("{{")).last().unwrap_or(t)
}

// ---------- audio engine (core/src/player) ----------

#[tauri::command]
fn player_load(state: State<'_, AppState>, req: TrackReq, start: f64, play: bool, next: Option<TrackReq>) -> Res<()> {
    state.player.load(req, start, play, next);
    Ok(())
}

#[tauri::command]
fn player_next(state: State<'_, AppState>, req: Option<TrackReq>) -> Res<()> {
    state.player.set_next(req);
    Ok(())
}

#[tauri::command]
fn player_play(state: State<'_, AppState>) -> Res<()> {
    state.player.play();
    Ok(())
}

#[tauri::command]
fn player_pause(state: State<'_, AppState>) -> Res<()> {
    state.player.pause();
    Ok(())
}

#[tauri::command]
fn player_stop(state: State<'_, AppState>) -> Res<()> {
    state.player.stop();
    Ok(())
}

#[tauri::command]
fn player_seek(state: State<'_, AppState>, pos: f64) -> Res<()> {
    state.player.seek(pos);
    Ok(())
}

#[tauri::command]
fn player_volume(state: State<'_, AppState>, volume: f32) -> Res<()> {
    state.player.set_volume(volume);
    Ok(())
}

#[tauri::command]
fn player_output(state: State<'_, AppState>, name: Option<String>) -> Res<()> {
    state.player.set_output(name);
    Ok(())
}

#[tauri::command]
fn player_options(state: State<'_, AppState>, transition: String, secs: f64) -> Res<()> {
    state.player.set_options(&transition, secs);
    Ok(())
}

/// Volume levelling: "off", "song", "album" or "auto".
#[tauri::command]
fn player_level(state: State<'_, AppState>, mode: String) -> Res<()> {
    state.player.set_level(&mode);
    Ok(())
}

/// The tempo and key of those of these songs that have been listened to (core/src/mix.rs).
#[tauri::command]
async fn mix_known(state: State<'_, AppState>, keys: Vec<String>) -> Res<std::collections::HashMap<String, mh::mix::Shown>> {
    work(&state, move |c| Ok(c.mix_known(&keys))).await
}

/// Listens to a song for its tempo and key, which takes a few seconds. null: it couldn't be heard.
#[tauri::command]
async fn mix_listen(state: State<'_, AppState>, req: TrackReq) -> Res<Option<mh::mix::Shown>> {
    work(&state, move |c| Ok(c.mix_facts(&req, true).as_ref().map(mh::mix::Shown::from))).await
}

/// The songs listened to so far that go well after one of `seeds`, the best first, without those in `not`.
#[tauri::command]
async fn mix_fits(state: State<'_, AppState>, seeds: Vec<String>, alike: Vec<String>, not: Vec<String>) -> Res<Vec<mh::mix::Fit>> {
    work(&state, move |c| Ok(c.mix_fits(&seeds, &alike, &not))).await
}

/// Which songs to listen to, to find some that mix well with these.
#[tauri::command]
async fn mix_near(state: State<'_, AppState>, keys: Vec<String>) -> Res<mh::listening::Near> {
    work(&state, move |c| c.mix_near(&keys)).await
}

/// How loud a song is through its first and last seconds, to draw it; null when it hasn't been listened to.
#[tauri::command]
async fn mix_wave(state: State<'_, AppState>, key: String) -> Res<Option<mh::mix::Wave>> {
    work(&state, move |c| Ok(c.mix_wave(&key))).await
}

/// What a transition from song `a` to song `b` comes to; null when it isn't known yet.
#[tauri::command]
async fn mix_plan(state: State<'_, AppState>, a: String, b: String, ask: mh::mix::Ask) -> Res<Option<mh::mix::Planned>> {
    work(&state, move |c| Ok(c.mix_plan(&a, &b, ask))).await
}

/// The equalizer: { on, bands (ten, dB), preamp (dB), limit }.
#[tauri::command]
fn player_eq(state: State<'_, AppState>, eq: mh::player::eq::EqSettings) -> Res<()> {
    state.player.set_eq(eq);
    Ok(())
}

#[tauri::command]
async fn player_status(state: State<'_, AppState>) -> Res<PlayerStatus> {
    Ok(state.player.status())
}

#[tauri::command]
async fn player_outputs() -> Res<Vec<OutputInfo>> {
    tauri::async_runtime::spawn_blocking(Player::outputs).await.map_err(|e| e.to_string())
}

/// The visualizers' numbers for this moment: 2048 frequency bytes, then 4096 waveform bytes.
#[tauri::command]
async fn player_viz(state: State<'_, AppState>) -> Res<tauri::ipc::Response> {
    Ok(tauri::ipc::Response::new(state.player.viz()))
}

// ---------- remote control: Plexamp and Plex apps drive Plexora (core/src/remote.rs) ----------

#[tauri::command]
async fn remote_status(state: State<'_, AppState>) -> Res<RemoteStatus> {
    Ok(state.remote.status())
}

/// Opens Plex's page to approve Plexora as a player on the account.
#[tauri::command]
async fn remote_link_start(state: State<'_, AppState>) -> Res<PlexPin> {
    work(&state, |c| c.remote_link_start()).await
}

/// True once approved; the player then starts answering on the home network.
#[tauri::command]
async fn remote_link_check(state: State<'_, AppState>, id: u64) -> Res<bool> {
    let remote = state.remote.clone();
    work(&state, move |c| {
        let done = c.remote_link_check(id)?;
        if done {
            remote.start()?;
        }
        Ok(done)
    })
    .await
}

#[tauri::command]
async fn remote_unlink(state: State<'_, AppState>) -> Res<()> {
    state.remote.stop();
    work(&state, |c| c.remote_unlink()).await
}

#[tauri::command]
fn remote_context(state: State<'_, AppState>, ctx: RemoteCtx) -> Res<()> {
    state.remote.set_context(ctx);
    Ok(())
}

// ---------- casting: Plexora plays on another Plex player (core/src/cast.rs) ----------

#[tauri::command]
async fn cast_players(state: State<'_, AppState>) -> Res<Vec<CastPlayer>> {
    work(&state, |c| c.cast_players()).await
}

/// Plays these songs on the player; what it plays then comes as "cast" events.
#[tauri::command]
async fn cast_start(state: State<'_, AppState>, player: CastPlayer, keys: Vec<String>, start: usize, offset: u64, shuffle: bool, repeat: u8) -> Res<CastSession> {
    let cast = state.cast.clone();
    work(&state, move |_| cast.start(player, keys, start, offset, shuffle, repeat)).await
}

#[tauri::command]
async fn cast_command(state: State<'_, AppState>, cmd: String, params: Option<std::collections::HashMap<String, String>>) -> Res<()> {
    let cast = state.cast.clone();
    let params: Vec<(String, String)> = params.unwrap_or_default().into_iter().collect();
    work(&state, move |_| cast.command(&cmd, &params)).await
}

#[tauri::command]
async fn cast_queue(state: State<'_, AppState>, id: Option<String>) -> Res<PlexPlayQueue> {
    let cast = state.cast.clone();
    work(&state, move |_| cast.queue(id.as_deref())).await
}

#[tauri::command]
async fn cast_add(state: State<'_, AppState>, keys: Vec<String>, after: Option<String>) -> Res<PlexPlayQueue> {
    let cast = state.cast.clone();
    work(&state, move |_| cast.add(&keys, after.as_deref())).await
}

#[tauri::command]
async fn cast_remove(state: State<'_, AppState>, item: String) -> Res<PlexPlayQueue> {
    let cast = state.cast.clone();
    work(&state, move |_| cast.remove(&item)).await
}

#[tauri::command]
async fn cast_stop(state: State<'_, AppState>, stop_player: bool) -> Res<()> {
    let cast = state.cast.clone();
    work(&state, move |_| {
        cast.stop(stop_player);
        Ok(())
    })
    .await
}

/// The sleep timer (core/src/sleep.rs): in `secs` seconds the music here, or on the player being
/// cast to, pauses, fading out over the last `fade` seconds. No `secs`: the timer goes off. The
/// timer's number comes back, and with it a "sleep" event once it has paused the music.
#[tauri::command]
fn sleep_timer(app: AppHandle, state: State<'_, AppState>, secs: Option<f64>, fade: Option<f64>) -> u64 {
    let Some(secs) = secs else { return state.sleep.cancel() };
    let (p1, p2, p3) = (state.player.clone(), state.player.clone(), state.player.clone());
    let cast = state.cast.clone();
    state.sleep.start(
        secs,
        fade.unwrap_or(0.0),
        SleepHooks {
            volume: Box::new(move || p1.status().volume),
            set_volume: Box::new(move |v| p2.set_volume(v)),
            pause: Box::new(move || {
                p3.pause();
                // Not casting: there's no player to tell.
                let _ = cast.command("pause", &[]);
            }),
            done: Box::new(move |id| {
                let _ = app.emit("sleep", serde_json::json!({ "id": id }));
            }),
        },
    )
}

/// Windows' media keys and the "now playing" card in the volume flyout. (The web view used to
/// provide these, but the music no longer plays there.) Button presses go to the UI as
/// "media-key" events; what's playing is read from the engine.
#[cfg(windows)]
fn start_media_controls(app: &AppHandle, window: &tauri::WebviewWindow, player: Arc<Player>) {
    use souvlaki::{MediaControlEvent, MediaControls, MediaMetadata, MediaPlayback, MediaPosition, PlatformConfig};
    let Ok(hwnd) = window.hwnd() else { return };
    let config = PlatformConfig { dbus_name: "plexhub", display_name: "Plexora", hwnd: Some(hwnd.0 as *mut std::ffi::c_void) };
    let Ok(mut controls) = MediaControls::new(config) else { return };
    let a = app.clone();
    let attached = controls.attach(move |e: MediaControlEvent| {
        let payload = match e {
            MediaControlEvent::Play => serde_json::json!({ "action": "play" }),
            MediaControlEvent::Pause | MediaControlEvent::Stop => serde_json::json!({ "action": "pause" }),
            MediaControlEvent::Toggle => serde_json::json!({ "action": "toggle" }),
            MediaControlEvent::Next => serde_json::json!({ "action": "next" }),
            MediaControlEvent::Previous => serde_json::json!({ "action": "previous" }),
            MediaControlEvent::SetPosition(MediaPosition(d)) => serde_json::json!({ "action": "seek", "pos": d.as_secs_f64() }),
            _ => return,
        };
        let _ = a.emit("media-key", payload);
    });
    if attached.is_err() {
        return;
    }
    std::thread::spawn(move || {
        let mut shown: (u64, String) = (u64::MAX, String::new());
        let mut state = String::new();
        loop {
            std::thread::sleep(Duration::from_millis(400));
            let s = player.status();
            if (s.id, s.title.clone()) != shown {
                shown = (s.id, s.title.clone());
                let _ = controls.set_metadata(MediaMetadata {
                    title: Some(&s.title),
                    artist: Some(&s.artist),
                    album: Some(&s.album),
                    cover_url: (!s.art_url.is_empty()).then_some(s.art_url.as_str()),
                    duration: (s.dur > 0.0).then(|| Duration::from_secs_f64(s.dur)),
                });
                state.clear();
            }
            if s.state != state {
                state = s.state.clone();
                let progress = Some(MediaPosition(Duration::from_secs_f64(s.pos.max(0.0))));
                let _ = controls.set_playback(match s.state.as_str() {
                    "playing" => MediaPlayback::Playing { progress },
                    "paused" | "loading" => MediaPlayback::Paused { progress },
                    _ => MediaPlayback::Stopped,
                });
            }
        }
    });
}

// ---------- settings & misc ----------

#[tauri::command]
async fn get_settings(state: State<'_, AppState>) -> Res<Settings> {
    Ok(state.core.settings())
}

#[tauri::command]
async fn save_settings(app: AppHandle, state: State<'_, AppState>, settings: Settings) -> Res<Settings> {
    let saved = work(&state, move |c| c.save_settings(settings)).await?;
    if let Err(e) = tray_set(&app, saved.close_to_tray) {
        mh::log::error(&format!("The icon by the clock: {e}"));
    }
    Ok(saved)
}

#[tauri::command]
async fn pick_folder(title: Option<String>) -> Res<Option<String>> {
    tauri::async_runtime::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_title(title.unwrap_or_else(|| "Choose a folder".into()))
            .pick_folder()
            .map(|p| p.to_string_lossy().into_owned())
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn pick_file(title: Option<String>, kind: Option<String>) -> Res<Option<String>> {
    tauri::async_runtime::spawn_blocking(move || {
        let mut d = rfd::FileDialog::new().set_title(title.unwrap_or_else(|| "Choose a file".into()));
        d = match kind.as_deref() {
            Some("image") => d.add_filter("Images", &["jpg", "jpeg", "png", "webp", "bmp"]),
            Some("exe") => d.add_filter("Programs", &["exe"]),
            _ => d,
        };
        d.pick_file().map(|p| p.to_string_lossy().into_owned())
    })
    .await
    .map_err(|e| e.to_string())
}

/// "Save as" dialog; `name` is the suggested file name, `ext` its extension (e.g. "csv").
#[tauri::command]
async fn pick_save_file(title: String, name: String, ext: String) -> Res<Option<String>> {
    tauri::async_runtime::spawn_blocking(move || {
        rfd::FileDialog::new()
            .set_title(title)
            .set_file_name(name)
            .add_filter(ext.to_uppercase(), &[ext.as_str()])
            .save_file()
            .map(|p| p.to_string_lossy().into_owned())
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn open_path(path: String) -> Res<()> {
    mh::util::open_url(&path).map_err(|e| e.to_string())
}

#[tauri::command]
async fn ffmpeg_status(state: State<'_, AppState>) -> Res<FfmpegStatus> {
    work(&state, |c| Ok(mh::ffmpeg::status(&c.settings().ffmpeg_path))).await
}

#[tauri::command]
fn cancel_job(state: State<'_, AppState>) {
    state.core.cancel();
}

#[tauri::command]
fn job_status(state: State<'_, AppState>) -> Option<String> {
    state.core.current_job()
}

#[tauri::command]
async fn clear_cache(state: State<'_, AppState>) -> Res<u64> {
    work(&state, |c| c.clear_cache()).await
}

/// `platform` is "windows" or "android" (the page hides what a platform can't do).
#[tauri::command]
fn app_info(state: State<'_, AppState>) -> serde_json::Value {
    serde_json::json!({
        "version": APP_VERSION,
        "data_dir": state.core.data_dir.to_string_lossy(),
        "platform": std::env::consts::OS,
    })
}

/// The app's own version (the one in tauri.conf.json and app/Cargo.toml).
const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

/// What's new in `version` (this one when not given), from its release's notes.
#[tauri::command]
async fn update_notes(state: State<'_, AppState>, version: Option<String>) -> Res<String> {
    let v = version.unwrap_or_else(|| APP_VERSION.to_string());
    work(&state, move |c| c.update_notes(&v)).await
}

/// Something that went wrong in the page (an error in its code, or one it showed), for the log.
#[tauri::command]
fn log_page(text: String) {
    mh::log::add("page", &text.chars().take(2000).collect::<String>());
}

/// The text Settings → Diagnostics copies (core/src/lib.rs `diagnostics`).
#[tauri::command]
async fn diagnostics(state: State<'_, AppState>) -> Res<String> {
    let p = state.player.status();
    let extra = vec![format!(
        "Player: {}, output {}{}",
        p.state,
        if p.output.is_empty() { "default" } else { p.output.as_str() },
        if p.error.is_empty() { String::new() } else { format!(", error: {}", p.error) }
    )];
    work(&state, move |c| Ok(c.diagnostics(APP_VERSION, &extra))).await
}

/// Is a newer Plexora published? (core/src/update.rs)
#[tauri::command]
async fn update_check(state: State<'_, AppState>) -> Res<mh::update::UpdateInfo> {
    work(&state, move |c| c.update_check(APP_VERSION, "-setup.exe")).await
}

/// Downloads the newest version, checks it and starts its installer, which shows only its progress
/// and opens Plexora again (core/src/update.rs). Plexora closes for it.
#[tauri::command]
async fn update_install(app: AppHandle, state: State<'_, AppState>) -> Res<()> {
    let emit = emitter(&app);
    work(&state, move |c| {
        c.update_install(APP_VERSION, "-setup.exe", &emit, |file| {
            // Tauri's installer: /P only shows progress, /UPDATE keeps shortcuts as they are, /R opens the app after.
            let mut setup = std::process::Command::new(file).args(["/P", "/R", "/UPDATE"]).spawn()?;
            // One that gives up at once (blocked, say) leaves Plexora open to tell so.
            for _ in 0..8 {
                std::thread::sleep(Duration::from_millis(50));
                if let Some(end) = setup.try_wait()? {
                    anyhow::bail!("It closed right away ({end})");
                }
            }
            app.exit(0);
            Ok(())
        })
    })
    .await
}

/// Where the Albums, Artists and Tracks pages come from: "local" (the scanned library folder),
/// "plex" (browsed straight from the Plex server: always on Android, and on Windows when no
/// library folder is set), or "none" (neither is set up yet).
#[tauri::command]
fn library_source(state: State<'_, AppState>) -> &'static str {
    state.core.library_source().as_str()
}

// ---------- library ----------

#[tauri::command]
async fn scan_library(app: AppHandle, state: State<'_, AppState>) -> Res<ScanSummary> {
    let emit = emitter(&app);
    work(&state, move |c| c.scan_library(&emit)).await
}

/// Look for music added to the library folder since the last scan (see Core::library_check):
/// when the window comes back to the front, and every few minutes (start_background).
#[tauri::command]
async fn library_check(app: AppHandle, state: State<'_, AppState>) -> Res<()> {
    let emit = emitter(&app);
    work(&state, move |c| {
        tell_library_checked(&app, c.library_check(&emit));
        Ok(())
    })
    .await
}

/// After a check found and scanned changes, tell the page what came in (for a short message).
fn tell_library_checked(app: &AppHandle, r: anyhow::Result<Option<ScanSummary>>) {
    if let Ok(Some(s)) = r {
        if s.added > 0 || s.removed > 0 {
            let _ = app.emit("library-checked", &s);
        }
    }
}

#[tauri::command]
async fn library_albums(state: State<'_, AppState>) -> Res<Vec<AlbumSummary>> {
    work(&state, |c| c.library_albums()).await
}

#[tauri::command]
async fn library_tracks(state: State<'_, AppState>) -> Res<Vec<TrackRow>> {
    work(&state, |c| c.library_track_rows()).await
}

/// A Plex library's songs as they were last time, without asking Plex.
#[tauri::command]
async fn plex_tracks_kept(state: State<'_, AppState>) -> Res<Option<Vec<TrackRow>>> {
    work(&state, |c| Ok(c.plex_tracks_kept())).await
}

#[tauri::command]
async fn library_album(state: State<'_, AppState>, id: String) -> Res<AlbumDetail> {
    work(&state, move |c| c.album_detail(&id)).await
}

#[tauri::command]
async fn album_art(state: State<'_, AppState>, id: String, size: u32) -> Res<Option<String>> {
    work(&state, move |c| c.album_art(&id, size)).await
}

#[tauri::command]
async fn track_art_hd(state: State<'_, AppState>, path: String) -> Res<Option<String>> {
    work(&state, move |c| c.track_art_hd(&path, 2000)).await
}

/// Changing an album's cover or an artist's photo (core/src/artwork.rs).
#[tauri::command]
async fn art_target(state: State<'_, AppState>, kind: String, id: String, name: String) -> Res<mh::artwork::ArtTarget> {
    work(&state, move |c| c.art_target(&kind, &id, &name)).await
}

#[tauri::command]
async fn art_search(state: State<'_, AppState>, kind: String, source: String, q: String, artist: String, album: String) -> Res<Vec<mh::artwork::ArtChoice>> {
    work(&state, move |c| c.art_search(&kind, &source, &q, &artist, &album)).await
}

#[tauri::command]
async fn art_set(app: AppHandle, state: State<'_, AppState>, kind: String, id: String, key: String, pick: mh::artwork::ArtPick, embed: bool) -> Res<mh::artwork::ArtDone> {
    let emit = emitter(&app);
    work(&state, move |c| c.art_set(&kind, &id, &key, &pick, embed, &emit)).await
}

#[tauri::command]
async fn cover_sample(state: State<'_, AppState>, url: String) -> Res<String> {
    work(&state, move |c| c.cover_sample(&url)).await
}

#[tauri::command]
async fn image_preview(state: State<'_, AppState>, path: String) -> Res<String> {
    work(&state, move |c| c.image_preview(&path)).await
}

#[tauri::command]
async fn save_tags(state: State<'_, AppState>, edits: Vec<TagEdit>, cover: Option<String>) -> Res<usize> {
    work(&state, move |c| c.save_tags(&edits, cover.as_deref())).await
}

#[tauri::command]
async fn write_folder_art(app: AppHandle, state: State<'_, AppState>, ids: Vec<String>, overwrite: bool) -> Res<FolderArtResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.write_folder_art(&ids, overwrite, &emit)).await
}

#[tauri::command]
async fn organize_preview(state: State<'_, AppState>) -> Res<Vec<Move>> {
    work(&state, |c| c.organize_preview()).await
}

#[tauri::command]
async fn organize_apply(app: AppHandle, state: State<'_, AppState>, moves: Vec<Move>) -> Res<OrganizeResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.organize_apply(&moves, &emit)).await
}

#[tauri::command]
async fn cleanup_report(state: State<'_, AppState>) -> Res<CleanupReport> {
    work(&state, |c| c.cleanup_report()).await
}

#[tauri::command]
async fn duplicates(state: State<'_, AppState>) -> Res<Duplicates> {
    work(&state, |c| c.duplicates()).await
}

#[tauri::command]
async fn duplicates_delete(state: State<'_, AppState>, keep: Vec<CopyId>, delete: Vec<CopyId>, playlists: Vec<String>) -> Res<Deleted> {
    work(&state, move |c| c.duplicates_delete(&keep, &delete, &playlists)).await
}

#[tauri::command]
async fn duplicates_keep(state: State<'_, AppState>, keys: Vec<String>, keep: bool) -> Res<()> {
    work(&state, move |c| c.duplicates_keep(&keys, keep)).await
}

#[tauri::command]
async fn duplicates_playlists(state: State<'_, AppState>) -> Res<std::collections::HashMap<String, Vec<String>>> {
    work(&state, |c| c.duplicates_playlists()).await
}

// ---------- sharper album art ----------

#[tauri::command]
async fn cover_scan(app: AppHandle, state: State<'_, AppState>, min_size: u32) -> Res<CoverScan> {
    let emit = emitter(&app);
    work(&state, move |c| c.cover_scan(min_size, &emit)).await
}

#[tauri::command]
async fn cover_candidate_preview(state: State<'_, AppState>, id: String) -> Res<Option<String>> {
    work(&state, move |c| c.cover_candidate_preview(&id)).await
}

#[tauri::command]
async fn cover_apply(app: AppHandle, state: State<'_, AppState>, ids: Vec<String>, embed: bool, plex: bool) -> Res<CoverApplyResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.cover_apply(&ids, embed, plex, &emit)).await
}

#[tauri::command]
async fn cover_push_plex(app: AppHandle, state: State<'_, AppState>) -> Res<CoverPushResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.cover_push_plex(&emit)).await
}

// ---------- MusicBrainz ----------

#[tauri::command]
async fn mb_search(state: State<'_, AppState>, artist: String, album: String) -> Res<Vec<MbRelease>> {
    work(&state, move |c| c.mb_search(&artist, &album)).await
}

#[tauri::command]
async fn mb_apply(state: State<'_, AppState>, paths: Vec<String>, release: String, cover: bool) -> Res<usize> {
    work(&state, move |c| c.mb_apply(&paths, &release, cover)).await
}

// ---------- import ----------

#[tauri::command]
async fn import_scan(state: State<'_, AppState>) -> Res<Vec<ImportGroup>> {
    work(&state, |c| c.import_scan()).await
}

#[tauri::command]
async fn import_run(app: AppHandle, state: State<'_, AppState>, dirs: Vec<String>) -> Res<ImportResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.import_run(&dirs, &emit)).await
}

// ---------- Plex ----------

#[tauri::command]
async fn plex_pin_start(state: State<'_, AppState>) -> Res<PlexPin> {
    work(&state, |c| c.plex_pin_start()).await
}

#[tauri::command]
async fn plex_pin_check(state: State<'_, AppState>, id: u64) -> Res<bool> {
    work(&state, move |c| c.plex_pin_check(id)).await
}

#[tauri::command]
async fn plex_servers(state: State<'_, AppState>) -> Res<Vec<PlexServer>> {
    work(&state, |c| c.plex_servers()).await
}

#[tauri::command]
async fn plex_use_server(state: State<'_, AppState>, url: String, token: String, name: String) -> Res<Settings> {
    work(&state, move |c| c.plex_use_server(&url, &token, &name)).await
}

#[tauri::command]
async fn plex_sections(state: State<'_, AppState>) -> Res<Vec<PlexSection>> {
    work(&state, |c| c.plex_sections()).await
}

#[tauri::command]
async fn plex_select_section(state: State<'_, AppState>, key: String) -> Res<Settings> {
    work(&state, move |c| c.plex_select_section(&key)).await
}

#[tauri::command]
async fn plex_status(state: State<'_, AppState>) -> Res<PlexStatus> {
    work(&state, |c| Ok(c.plex_status())).await
}

#[tauri::command]
async fn plex_scan(state: State<'_, AppState>) -> Res<()> {
    work(&state, |c| c.plex_scan(None)).await
}

#[tauri::command]
async fn plex_empty_trash(state: State<'_, AppState>) -> Res<()> {
    work(&state, |c| c.plex_empty_trash()).await
}

#[tauri::command]
async fn plex_playlists(state: State<'_, AppState>) -> Res<Vec<PlexPlaylist>> {
    work(&state, |c| c.plex_playlists()).await
}

/// The list from last time, without asking Plex.
#[tauri::command]
async fn plex_playlists_kept(state: State<'_, AppState>) -> Res<Option<Vec<PlexPlaylist>>> {
    work(&state, |c| Ok(c.plex_playlists_kept())).await
}

#[tauri::command]
async fn plex_playlist_tracks(state: State<'_, AppState>, key: String) -> Res<Vec<PlexTrack>> {
    work(&state, move |c| c.plex_playlist_tracks(&key)).await
}

// ---------- the Library page's genres, styles, moods and release types (core/src/plexlib.rs) ----------

#[tauri::command]
async fn plex_browse_values(state: State<'_, AppState>, field: String) -> Res<Vec<BrowseValue>> {
    work(&state, move |c| c.plex_browse_values(&field)).await
}

#[tauri::command]
async fn plex_recent_albums(state: State<'_, AppState>) -> Res<Vec<RecentAlbum>> {
    work(&state, |c| c.plex_recent_albums()).await
}

#[tauri::command]
async fn plex_browse_albums(state: State<'_, AppState>, field: String, value: String) -> Res<Vec<String>> {
    work(&state, move |c| c.plex_browse_albums(&field, &value)).await
}

// ---------- playlists, albums and songs kept on this device to play offline (core/src/offline.rs) ----------

#[tauri::command]
async fn offline_state(state: State<'_, AppState>) -> Res<OfflineState> {
    work(&state, |c| Ok(c.offline_state())).await
}

/// Saves a playlist's, an album's or one song's files (or brings them up to date); progress comes as "offline" events.
#[tauri::command]
async fn offline_download(app: AppHandle, state: State<'_, AppState>, key: String, title: String, artist: Option<String>, art_url: String, quality: String, count: Option<u64>) -> Res<DownloadResult> {
    let emit = emitter(&app);
    let ask = OfflineAsk { key, title, artist: artist.unwrap_or_default(), art_url, quality, listed: count.unwrap_or(0) };
    work(&state, move |c| c.offline_download(&ask, &emit)).await
}

#[tauri::command]
fn offline_cancel(state: State<'_, AppState>) {
    state.core.offline_cancel();
}

#[tauri::command]
async fn offline_remove(state: State<'_, AppState>, key: String) -> Res<()> {
    work(&state, move |c| c.offline_remove(&key)).await
}

/// A download's songs, for its page when the server can't be reached.
#[tauri::command]
async fn offline_tracks(state: State<'_, AppState>, key: String) -> Res<Vec<PlexTrack>> {
    work(&state, move |c| c.offline_tracks(&key).ok_or_else(|| anyhow::anyhow!("That isn't downloaded."))).await
}

#[tauri::command]
async fn plex_playlist_remove(state: State<'_, AppState>, key: String, item_id: String) -> Res<()> {
    work(&state, move |c| c.plex_playlist_remove(&key, &item_id)).await
}

#[tauri::command]
async fn plex_playlist_move(state: State<'_, AppState>, key: String, item_id: String, after: Option<String>) -> Res<()> {
    work(&state, move |c| c.plex_playlist_move(&key, &item_id, after.as_deref())).await
}

#[tauri::command]
async fn plex_playlist_add_many(state: State<'_, AppState>, key: String, keys: Vec<String>) -> Res<usize> {
    work(&state, move |c| c.plex_playlist_add_many(&key, &keys)).await
}

#[tauri::command]
async fn plex_playlist_remove_many(state: State<'_, AppState>, key: String, item_ids: Vec<String>) -> Res<Vec<String>> {
    work(&state, move |c| c.plex_playlist_remove_many(&key, &item_ids)).await
}

#[tauri::command]
async fn plex_playlist_put_back(state: State<'_, AppState>, key: String, songs: Vec<mh::plex::PlaylistEntry>) -> Res<()> {
    work(&state, move |c| c.plex_playlist_put_back(&key, &songs)).await
}

#[tauri::command]
async fn plex_playlist_restore(state: State<'_, AppState>, key: String, track_key: String, after: Option<String>) -> Res<String> {
    work(&state, move |c| c.plex_playlist_restore(&key, &track_key, after.as_deref())).await
}

#[tauri::command]
async fn plex_playlist_has(state: State<'_, AppState>, key: String, track_key: String) -> Res<bool> {
    work(&state, move |c| c.plex_playlist_has(&key, &track_key)).await
}

#[tauri::command]
async fn plex_playlist_add(state: State<'_, AppState>, key: String, track_key: String) -> Res<()> {
    work(&state, move |c| c.plex_playlist_add(&key, &track_key)).await
}

#[tauri::command]
async fn plex_playlist_new(state: State<'_, AppState>, title: String, track_key: String) -> Res<String> {
    work(&state, move |c| c.plex_playlist_new(&title, &track_key)).await
}

#[tauri::command]
async fn plex_smart_count(state: State<'_, AppState>, rules: mh::smart::SmartRules) -> Res<u64> {
    work(&state, move |c| c.plex_smart_count(&rules)).await
}

#[tauri::command]
async fn plex_smart_new(state: State<'_, AppState>, title: String, rules: mh::smart::SmartRules) -> Res<String> {
    work(&state, move |c| c.plex_smart_new(&title, &rules)).await
}

#[tauri::command]
async fn plex_smart_rules(state: State<'_, AppState>, key: String) -> Res<mh::smart::SmartRules> {
    work(&state, move |c| c.plex_smart_rules(&key)).await
}

#[tauri::command]
async fn plex_smart_change(state: State<'_, AppState>, key: String, rules: mh::smart::SmartRules) -> Res<()> {
    work(&state, move |c| c.plex_smart_change(&key, &rules)).await
}

#[tauri::command]
async fn wish_box_read(state: State<'_, AppState>) -> Res<Option<String>> {
    work(&state, |c| c.kept_read(&WISHLIST)).await
}

#[tauri::command]
async fn wish_box_write(state: State<'_, AppState>, list: String, create: bool) -> Res<bool> {
    work(&state, move |c| c.kept_write(&WISHLIST, &list, create)).await
}

#[tauri::command]
async fn wish_box_end(state: State<'_, AppState>) -> Res<()> {
    work(&state, |c| c.kept_end(&WISHLIST)).await
}

#[tauri::command]
async fn setup_box_read(state: State<'_, AppState>) -> Res<Option<String>> {
    work(&state, |c| c.kept_read(&SETUP)).await
}

#[tauri::command]
async fn setup_box_write(state: State<'_, AppState>, setup: String, create: bool) -> Res<bool> {
    work(&state, move |c| c.kept_write(&SETUP, &setup, create)).await
}

#[tauri::command]
async fn setup_box_end(state: State<'_, AppState>) -> Res<()> {
    work(&state, |c| c.kept_end(&SETUP)).await
}

#[tauri::command]
async fn setup_album_ids(state: State<'_, AppState>) -> Res<HashMap<String, String>> {
    work(&state, |c| c.setup_album_ids()).await
}

#[tauri::command]
async fn plex_related(state: State<'_, AppState>, key: String) -> Res<Vec<PlexTrack>> {
    work(&state, move |c| c.plex_related(&key)).await
}

/// An artist's page: their photo, biography and top songs (album_id: one of their albums).
#[tauri::command]
async fn plex_artist(state: State<'_, AppState>, name: String, album_id: Option<String>) -> Res<mh::plexlib::PlexArtist> {
    work(&state, move |c| c.plex_artist(&name, album_id.as_deref())).await
}

/// An album's page: its review, genres, label and release date (its songs: plex_album_tracks).
#[tauri::command]
async fn plex_album_info(state: State<'_, AppState>, id: String) -> Res<mh::plexlib::PlexAlbumInfo> {
    work(&state, move |c| c.plex_album_info(&id)).await
}

/// Over to a better address for the server when one answers now (the home one at home, or the
/// remote one when set to use it; see Core::plex_prefer_best). True when it switched.
#[tauri::command]
async fn plex_prefer_best(state: State<'_, AppState>) -> Res<bool> {
    work(&state, move |c| c.plex_prefer_best()).await
}

/// One song with all its details (Plex's lists of an album's or playlist's songs leave out the
/// sample rate and bit depth; the player asks for them for the song playing).
#[tauri::command]
async fn plex_track(state: State<'_, AppState>, key: String) -> Res<PlexTrack> {
    work(&state, move |c| c.plex_track(&key)).await
}

/// The lyrics saved with a downloaded song (null when it isn't one, or they haven't been looked for).
#[tauri::command]
async fn saved_lyrics(state: State<'_, AppState>, key: String) -> Res<Option<SavedLyrics>> {
    work(&state, move |c| Ok(c.offline_lyrics(&key))).await
}

/// The lyrics of a song (null when there are none): from Plex and the song's file, or with
/// `online` from LRCLIB.
#[tauri::command]
async fn track_lyrics(state: State<'_, AppState>, q: LyricsQuery, online: bool) -> Res<Option<Lyrics>> {
    work(&state, move |c| c.track_lyrics(&q, online)).await
}

#[tauri::command]
async fn plex_dj_pick(state: State<'_, AppState>, mode: String, key: String, next_key: Option<String>, avoid: Vec<String>) -> Res<Option<PlexTrack>> {
    work(&state, move |c| c.plex_dj_pick(&mode, &key, next_key.as_deref(), &avoid)).await
}

#[tauri::command]
async fn plex_playlist_delete(state: State<'_, AppState>, key: String, page: Option<serde_json::Value>) -> Res<()> {
    work(&state, move |c| c.plex_playlist_bin(&key, page.unwrap_or_default())).await
}

#[tauri::command]
async fn plex_deleted_playlists(state: State<'_, AppState>) -> Res<Vec<mh::deleted::DeletedPlaylist>> {
    work(&state, move |c| c.plex_deleted_playlists()).await
}

#[tauri::command]
async fn plex_playlist_bring_back(state: State<'_, AppState>, id: String) -> Res<mh::deleted::Restored> {
    work(&state, move |c| c.plex_playlist_bring_back(&id)).await
}

#[tauri::command]
async fn plex_playlist_rename(state: State<'_, AppState>, key: String, title: String) -> Res<()> {
    work(&state, move |c| c.plex_playlist_rename(&key, &title)).await
}

// ---------- friends: sharing and listening together (core/src/together.rs) ----------

#[tauri::command]
async fn plex_friends(state: State<'_, AppState>) -> Res<Vec<mh::together::Friend>> {
    work(&state, move |c| c.plex_friends()).await
}

#[tauri::command]
async fn plex_share(state: State<'_, AppState>, friend: String, title: String, keys: Vec<String>, append: bool) -> Res<String> {
    work(&state, move |c| c.plex_share(&friend, &title, &keys, append)).await
}

#[tauri::command]
async fn together_open(state: State<'_, AppState>, friends: Vec<String>, title: String, key: String, state_json: String) -> Res<Vec<(String, String)>> {
    work(&state, move |c| c.together_open(&friends, &title, &key, &state_json)).await
}

#[tauri::command]
async fn together_push(state: State<'_, AppState>, targets: Vec<(String, String)>, state_json: String) -> Res<Vec<(String, u64)>> {
    work(&state, move |c| Ok(c.together_push(&targets, &state_json))).await
}

#[tauri::command]
async fn together_close(state: State<'_, AppState>, targets: Vec<(String, String)>, state_json: String) -> Res<()> {
    work(&state, move |c| {
        c.together_close(&targets, &state_json);
        Ok(())
    })
    .await
}

#[tauri::command]
async fn together_invites(state: State<'_, AppState>) -> Res<Vec<mh::together::TogetherInvite>> {
    work(&state, move |c| c.together_invites()).await
}

#[tauri::command]
async fn together_read(state: State<'_, AppState>, playlist: String) -> Res<Option<String>> {
    work(&state, move |c| c.together_read(&playlist)).await
}

#[tauri::command]
async fn together_heard(state: State<'_, AppState>, playlist: String) -> Res<()> {
    work(&state, move |c| c.together_heard(&playlist)).await
}

#[tauri::command]
async fn plex_tracks(state: State<'_, AppState>, keys: Vec<String>) -> Res<Vec<mh::plex::PlexTrack>> {
    work(&state, move |c| c.plex_tracks(&keys)).await
}

/// Plex's play history since `since` (seconds since 1970; 0: all), newest first.
#[tauri::command]
async fn plex_history(state: State<'_, AppState>, since: i64) -> Res<Vec<mh::listening::Play>> {
    work(&state, move |c| c.plex_history(since)).await
}

/// What friends are playing from this server now.
#[tauri::command]
async fn plex_sessions(state: State<'_, AppState>) -> Res<Vec<mh::listening::Listening>> {
    work(&state, |c| c.plex_sessions()).await
}

/// Songs that sound like these (up to `per` for each).
#[tauri::command]
async fn plex_similar(state: State<'_, AppState>, keys: Vec<String>, per: u32) -> Res<Vec<mh::plex::PlexTrack>> {
    work(&state, move |c| c.plex_similar(&keys, per)).await
}

/// A queue of songs that sound like this one, after it, without those in `not`.
#[tauri::command]
async fn plex_songs_like(state: State<'_, AppState>, key: String, not: Option<Vec<String>>) -> Res<mh::listening::Likes> {
    work(&state, move |c| c.plex_songs_like(&key, &not.unwrap_or_default())).await
}

/// A new playlist of these songs; its key.
#[tauri::command]
async fn plex_playlist_from(state: State<'_, AppState>, title: String, keys: Vec<String>) -> Res<String> {
    work(&state, move |c| c.plex_playlist_from(&title, &keys)).await
}

/// Room left for downloads (bytes; 0 if unknown).
#[tauri::command]
async fn offline_free(state: State<'_, AppState>) -> Res<u64> {
    work(&state, |c| Ok(c.offline_free())).await
}

#[tauri::command]
async fn plex_playlist_cover_data(state: State<'_, AppState>, key: String, data: String) -> Res<()> {
    work(&state, move |c| c.plex_playlist_cover_data(&key, &data)).await
}

#[tauri::command]
async fn plex_playlist_summary(state: State<'_, AppState>, key: String, summary: String) -> Res<()> {
    work(&state, move |c| c.plex_playlist_summary(&key, &summary)).await
}

#[tauri::command]
async fn plex_playlist_cover(state: State<'_, AppState>, key: String, path: String) -> Res<()> {
    work(&state, move |c| c.plex_playlist_cover(&key, &path)).await
}

#[tauri::command]
async fn plex_album_tracks(state: State<'_, AppState>, id: String) -> Res<Vec<PlexTrack>> {
    work(&state, move |c| c.plex_album_tracks(&id)).await
}

#[tauri::command]
async fn plex_scrobble(state: State<'_, AppState>, key: String) -> Res<()> {
    work(&state, move |c| c.plex_scrobble(&key)).await
}

#[tauri::command]
async fn plex_rate(state: State<'_, AppState>, key: String, rating: f64) -> Res<()> {
    work(&state, move |c| c.plex_rate(&key, rating)).await
}

#[tauri::command]
async fn plex_ratings(state: State<'_, AppState>) -> Res<std::collections::HashMap<String, TrackRating>> {
    work(&state, move |c| c.plex_ratings()).await
}

#[tauri::command]
async fn plex_missing_art(state: State<'_, AppState>) -> Res<Vec<PlexAlbum>> {
    work(&state, |c| c.plex_missing_art()).await
}

#[tauri::command]
async fn plex_refresh_item(state: State<'_, AppState>, key: String) -> Res<()> {
    work(&state, move |c| c.plex_refresh_item(&key)).await
}

#[tauri::command]
async fn plex_create_playlist(state: State<'_, AppState>, title: String, ids: Vec<String>) -> Res<usize> {
    work(&state, move |c| c.plex_create_playlist(&title, &ids)).await
}

#[tauri::command]
async fn plex_sign_out(state: State<'_, AppState>) -> Res<Settings> {
    work(&state, |c| c.plex_sign_out()).await
}

#[tauri::command]
async fn plex_account(state: State<'_, AppState>) -> Res<PlexAccount> {
    work(&state, |c| c.plex_account()).await
}

// ---------- playlists out: CSV and Spotify ----------

#[tauri::command]
async fn playlist_export_csv(app: AppHandle, state: State<'_, AppState>, key: String, name: String, path: String) -> Res<CsvExportResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.playlist_export_csv(&key, &name, &path, &emit)).await
}

/// A song's or album's page on a streaming service, for Share (None: no sure match there).
#[tauri::command]
async fn share_find(state: State<'_, AppState>, service: String, song: mh::share::ShareSong) -> Res<Option<String>> {
    work(&state, move |c| c.share_find(&service, &song)).await
}

/// What a link from a streaming service is of, and the library's copies of it.
/// A picture or video from a link, for a banner (packed: LinkMedia::packed).
#[tauri::command]
async fn link_media(state: State<'_, AppState>, link: String, video: bool) -> Res<tauri::ipc::Response> {
    work(&state, move |c| Ok(c.link_media(&link, video)?.packed())).await.map(tauri::ipc::Response::new)
}

#[tauri::command]
async fn share_open(state: State<'_, AppState>, link: String) -> Res<mh::share::Linked> {
    work(&state, move |c| c.share_open(&link)).await
}

/// Which of the wishlist's songs and albums are in the library now.
#[tauri::command]
async fn share_have(state: State<'_, AppState>, items: Vec<mh::share::ShareSong>) -> Res<Vec<mh::share::Have>> {
    work(&state, move |c| c.share_have(&items)).await
}

/// Songs and albums by name, for the wishlist.
#[tauri::command]
async fn share_search(state: State<'_, AppState>, q: String) -> Res<Vec<mh::share::Found>> {
    work(&state, move |c| c.share_search(&q)).await
}

/// New albums by these artists (the favourites) that aren't in the library. `look`: asks Deezer about
/// the ones it wasn't asked about lately.
#[tauri::command]
async fn new_music(state: State<'_, AppState>, artists: Vec<String>, look: bool) -> Res<mh::newmusic::NewMusic> {
    work(&state, move |c| c.new_music(&artists, look)).await
}

/// The wishlist as the page has it, kept in wish.json.
#[tauri::command]
async fn wish_watch(state: State<'_, AppState>, list: serde_json::Value) -> Res<()> {
    work(&state, move |c| Ok(std::fs::write(c.data_dir.join("wish.json"), serde_json::to_vec(&list)?)?)).await
}

#[tauri::command]
async fn spotify_status(state: State<'_, AppState>) -> Res<SpotifyStatus> {
    work(&state, |c| Ok(c.spotify_status())).await
}

#[tauri::command]
async fn spotify_connect(app: AppHandle, state: State<'_, AppState>) -> Res<SpotifyStatus> {
    let emit = emitter(&app);
    work(&state, move |c| c.spotify_connect(&emit)).await
}

#[tauri::command]
async fn spotify_disconnect(state: State<'_, AppState>) -> Res<SpotifyStatus> {
    work(&state, |c| c.spotify_disconnect()).await
}

#[tauri::command]
async fn spotify_copy_playlist(app: AppHandle, state: State<'_, AppState>, key: String, name: String) -> Res<SpotifyCopyResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.spotify_copy_playlist(&key, &name, &emit)).await
}

// ---------- devices ----------

#[tauri::command]
async fn list_devices(state: State<'_, AppState>) -> Res<Vec<Device>> {
    work(&state, |c| Ok(c.list_devices())).await
}

#[tauri::command]
fn profiles(state: State<'_, AppState>) -> Vec<Profile> {
    state.core.all_profiles()
}

#[tauri::command]
async fn save_device(state: State<'_, AppState>, key: String, config: DeviceConfig) -> Res<()> {
    work(&state, move |c| c.save_device(&key, config)).await
}

#[tauri::command]
async fn add_folder_target(state: State<'_, AppState>, name: String, path: String, profile: String) -> Res<String> {
    work(&state, move |c| c.add_folder_target(&name, &path, &profile)).await
}

#[tauri::command]
async fn remove_folder_target(state: State<'_, AppState>, key: String) -> Res<()> {
    work(&state, move |c| c.remove_folder_target(&key)).await
}

#[tauri::command]
async fn sync_preview(state: State<'_, AppState>, key: String) -> Res<SyncSummary> {
    work(&state, move |c| c.sync_preview(&key)).await
}

#[tauri::command]
async fn sync_run(app: AppHandle, state: State<'_, AppState>, key: String) -> Res<SyncResult> {
    let emit = emitter(&app);
    work(&state, move |c| c.sync_run(&key, &emit)).await
}

#[tauri::command]
async fn eject_device(state: State<'_, AppState>, key: String) -> Res<()> {
    work(&state, move |c| c.eject_device(&key)).await
}

// ---------- the mini player: a small window that stays on top (ui/mini.html) ----------

const MINI: &str = "mini";
/// Its size, before the screen's scaling.
const MINI_SIZE: (f64, f64) = (400.0, 96.0);
/// Where it was last (its top left corner), kept in mini.json for the next time.
const MINI_FILE: &str = "mini.json";

/// The place to open the mini player in: where it was left, while that's still on a screen, or the
/// bottom right corner of the screen Plexora is on. `screens`: each one's work area (x, y, width,
/// height), Plexora's own first; `size`: the mini player's.
fn mini_place(last: Option<(i32, i32)>, screens: &[(i32, i32, i32, i32)], size: (i32, i32), gap: i32) -> Option<(i32, i32)> {
    let on = |&(x, y): &(i32, i32)| screens.iter().any(|&(sx, sy, sw, sh)| x >= sx && y >= sy && x + size.0 <= sx + sw && y + size.1 <= sy + sh);
    last.filter(on).or_else(|| screens.first().map(|&(x, y, w, h)| (x + w - size.0 - gap, y + h - size.1 - gap)))
}

/// Opens the mini player and puts Plexora's own window away (it stays in the taskbar). What's
/// playing comes from the page as "mini-state" events; its buttons send "media-key" ones back.
#[tauri::command]
async fn mini_open(app: AppHandle, state: State<'_, AppState>) -> Res<()> {
    let show = |w: tauri::WebviewWindow| -> tauri::Result<()> {
        w.show()?;
        w.set_focus()?;
        if let Some(main) = app.get_webview_window("main") {
            main.minimize()?;
        }
        Ok(())
    };
    if let Some(w) = app.get_webview_window(MINI) {
        return show(w).map_err(|e| e.to_string());
    }
    let last = std::fs::read(state.core.data_dir.join(MINI_FILE)).ok().and_then(|b| serde_json::from_slice(&b).ok());
    let open = || -> tauri::Result<()> {
        let w = tauri::WebviewWindowBuilder::new(&app, MINI, tauri::WebviewUrl::App("mini.html".into()))
            .title("Plexora mini player")
            .inner_size(MINI_SIZE.0, MINI_SIZE.1)
            .resizable(false)
            .maximizable(false)
            .minimizable(false)
            .decorations(false)
            .always_on_top(true)
            .skip_taskbar(true)
            .theme(Some(tauri::Theme::Dark))
            .background_color(tauri::window::Color(0x0B, 0x0B, 0x0C, 0xFF))
            .visible(false)
            .build()?;
        let main = app.get_webview_window("main");
        let home = main.as_ref().and_then(|m| m.current_monitor().ok().flatten());
        let scale = home.as_ref().map_or(1.0, |m| m.scale_factor());
        let screens: Vec<_> = home
            .into_iter()
            .chain(w.available_monitors()?)
            .map(|m| {
                let a = m.work_area();
                (a.position.x, a.position.y, a.size.width as i32, a.size.height as i32)
            })
            .collect();
        let size = ((MINI_SIZE.0 * scale).round() as i32, (MINI_SIZE.1 * scale).round() as i32);
        if let Some((x, y)) = mini_place(last, &screens, size, (16.0 * scale) as i32) {
            w.set_position(tauri::PhysicalPosition::new(x, y))?;
        }
        show(w)
    };
    open().map_err(|e| e.to_string())
}

/// Back from the mini player to Plexora's own window.
#[tauri::command]
async fn mini_close(app: AppHandle) -> Res<()> {
    match app.get_webview_window(MINI) {
        Some(w) => w.close().map_err(|e| e.to_string()),
        None => Ok(()),
    }
}

/// However the mini player is closed, Plexora's window comes back; and closing that one closes both,
/// or puts both away by the clock.
fn window_event(w: &tauri::Window, e: &tauri::WindowEvent) {
    use tauri::WindowEvent::{CloseRequested, Destroyed};
    let app = w.app_handle();
    match (w.label(), e) {
        ("main", CloseRequested { api, .. }) if tray_on(app) => {
            if w.hide().is_ok() {
                api.prevent_close();
                if let Some(mini) = app.get_webview_window(MINI) {
                    let _ = mini.close();
                }
            }
        }
        (MINI, CloseRequested { .. }) => {
            if let (Ok(p), Some(state)) = (w.outer_position(), app.try_state::<AppState>()) {
                let _ = std::fs::write(state.core.data_dir.join(MINI_FILE), serde_json::json!([p.x, p.y]).to_string());
            }
        }
        (MINI, Destroyed) => {
            let _ = app.emit("mini-closed", ());
            // (not when it closed because that one was put away)
            if let Some(main) = app.get_webview_window("main").filter(|m| m.is_visible().unwrap_or(true)) {
                let _ = main.unminimize();
                let _ = main.set_focus();
            }
        }
        ("main", Destroyed) => {
            if let Some(mini) = app.get_webview_window(MINI) {
                let _ = mini.close();
            }
        }
        _ => {}
    }
}

/// Brings Plexora's window up, from wherever it is: by the clock, in the taskbar, or put away for the mini player.
fn show_main(app: &AppHandle) {
    if let Some(main) = app.get_webview_window("main") {
        let _ = main.show();
        let _ = main.unminimize();
        let _ = main.set_focus();
    }
    if let Some(mini) = app.get_webview_window(MINI) {
        let _ = mini.close();
    }
}

// ---------- the icon by the clock (Settings → Playback → Closing the window) ----------

const TRAY: &str = "plexora";

/// The icon's menu. The icon itself is kept by Tauri (`tray_by_id`), which takes it away at the end:
/// held here too, it would stay behind by the clock.
struct Tray {
    /// It shows. Once made, it's only hidden and shown: made again, its menu would do everything twice.
    on: bool,
    song: MenuItem<tauri::Wry>,
    play: MenuItem<tauri::Wry>,
    previous: MenuItem<tauri::Wry>,
    next: MenuItem<tauri::Wry>,
    /// What they say now.
    says: Option<TraySays>,
}

/// None until the icon is first wanted.
#[derive(Default)]
struct TrayState(Mutex<Option<Tray>>);

/// What the page says is playing ("mini-state", also sent to the mini player).
#[derive(serde::Deserialize, Default)]
#[serde(default)]
struct Playing {
    title: String,
    artist: String,
    playing: bool,
}

#[derive(PartialEq, Clone, Debug)]
struct TraySays {
    song: String,
    play: &'static str,
    tip: String,
    /// There's a song to play, pause or skip.
    any: bool,
}

fn tray_says(p: &Playing) -> TraySays {
    let any = !p.title.is_empty();
    let mut song = [p.title.as_str(), p.artist.as_str()].into_iter().filter(|x| !x.is_empty()).collect::<Vec<_>>().join(" · ");
    if song.chars().count() > 60 {
        song = song.chars().take(59).collect::<String>().trim_end().to_string() + "…";
    }
    TraySays {
        tip: if any { format!("Plexora: {song}") } else { "Plexora".into() },
        // (a menu underlines the letter after a single &)
        song: if any { song.replace('&', "&&") } else { "Nothing playing".into() },
        play: if p.playing { "Pause" } else { "Play" },
        any,
    }
}

fn tray_on(app: &AppHandle) -> bool {
    app.try_state::<TrayState>().is_some_and(|t| mh::util::lock(&t.0).as_ref().is_some_and(|t| t.on))
}

/// Shows the icon by the clock, or takes it away.
fn tray_set(app: &AppHandle, on: bool) -> tauri::Result<()> {
    let state = app.state::<TrayState>();
    if on == tray_on(app) {
        return Ok(());
    }
    if let Some(icon) = app.tray_by_id(TRAY) {
        icon.set_visible(on)?;
        if let Some(t) = mh::util::lock(&state.0).as_mut() {
            t.on = on;
        }
        return Ok(());
    }
    let says = tray_says(&Playing::default());
    let item = |id: &str, text: &str, on: bool| MenuItem::with_id(app, id, text, on, None::<&str>);
    let song = item("song", &says.song, false)?;
    let play = item("toggle", says.play, false)?;
    let next = item("next", "Next", false)?;
    let previous = item("previous", "Previous", false)?;
    let line = || PredefinedMenuItem::separator(app);
    let menu = Menu::with_items(
        app,
        &[&song, &line()?, &play, &next, &previous, &line()?, &item("open", "Open Plexora", true)?, &item("quit", "Quit", true)?],
    )?;
    let mut icon = TrayIconBuilder::with_id(TRAY)
        .tooltip(&says.tip)
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, e| match e.id().as_ref() {
            "open" => show_main(app),
            // The same as closing the window without the icon.
            "quit" => {
                if let Some(main) = app.get_webview_window("main") {
                    let _ = main.destroy();
                }
            }
            action @ ("toggle" | "next" | "previous") => {
                let _ = app.emit("media-key", serde_json::json!({ "action": action }));
            }
            _ => {}
        })
        .on_tray_icon_event(|icon, e| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = e {
                show_main(icon.app_handle());
            }
        });
    if let Some(i) = app.default_window_icon() {
        icon = icon.icon(i.clone());
    }
    icon.build(app)?;
    *mh::util::lock(&state.0) = Some(Tray { on: true, song, play, previous, next, says: None });
    Ok(())
}

/// What's playing, to the icon's menu and the words shown over it.
fn tray_tell(app: &AppHandle, p: &Playing) {
    let says = tray_says(p);
    let state = app.state::<TrayState>();
    // (the lock isn't held while the menu changes: that waits for the window's own thread, which takes it too)
    let (song, play, previous, next) = {
        let mut t = mh::util::lock(&state.0);
        let Some(t) = t.as_mut().filter(|t| t.says.as_ref() != Some(&says)) else { return };
        t.says = Some(says.clone());
        (t.song.clone(), t.play.clone(), t.previous.clone(), t.next.clone())
    };
    let _ = song.set_text(&says.song);
    let _ = play.set_text(says.play);
    for i in [&play, &previous, &next] {
        let _ = i.set_enabled(says.any);
    }
    if let Some(icon) = app.tray_by_id(TRAY) {
        let _ = icon.set_tooltip(Some(&says.tip));
    }
}

// ---------- window ----------

/// Paint the Windows title bar like the app (the sidebar's near-black, light title, subtle edge)
/// instead of the system's white. Windows 11 takes exact colours; older Windows ignores these and
/// just uses the dark title bar from the window's "Dark" theme in tauri.conf.json.
#[cfg(windows)]
fn style_title_bar(window: &tauri::WebviewWindow) {
    use std::ffi::c_void;
    #[link(name = "dwmapi")]
    extern "system" {
        fn DwmSetWindowAttribute(hwnd: *mut c_void, attr: u32, value: *const c_void, size: u32) -> i32;
    }
    const DWMWA_BORDER_COLOR: u32 = 34;
    const DWMWA_CAPTION_COLOR: u32 = 35;
    const DWMWA_TEXT_COLOR: u32 = 36;
    // 0xRRGGBB (as in styles.css) to a Windows COLORREF, 0x00BBGGRR.
    let colorref = |rgb: u32| ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
    let Ok(hwnd) = window.hwnd() else { return };
    let hwnd = hwnd.0 as *mut c_void;
    // --side, --text and --line in styles.css.
    for (attr, rgb) in [(DWMWA_CAPTION_COLOR, 0x0B0B0C), (DWMWA_TEXT_COLOR, 0xF5F5F7), (DWMWA_BORDER_COLOR, 0x222225)] {
        let value = colorref(rgb);
        // Fails harmlessly before Windows 11.
        unsafe { DwmSetWindowAttribute(hwnd, attr, (&value as *const u32).cast(), 4) };
    }
}

/// Give the window its large icon too, the one the taskbar and Alt+Tab show. Tauri only sets the
/// small title-bar icon, so the taskbar would fall back to the exe's icon from Windows' icon cache,
/// which keeps showing an old icon after it changes.
#[cfg(windows)]
fn set_taskbar_icon(window: &tauri::WebviewWindow) {
    use std::ffi::c_void;
    #[link(name = "kernel32")]
    extern "system" {
        fn GetModuleHandleW(name: *const u16) -> *mut c_void;
    }
    #[link(name = "user32")]
    extern "system" {
        fn GetDpiForWindow(hwnd: *mut c_void) -> u32;
        fn GetSystemMetricsForDpi(index: i32, dpi: u32) -> i32;
        fn LoadImageW(inst: *mut c_void, name: *const u16, kind: u32, cx: i32, cy: i32, flags: u32) -> *mut c_void;
        fn SendMessageW(hwnd: *mut c_void, msg: u32, wparam: usize, lparam: isize) -> isize;
    }
    // tauri-build embeds icons/icon.ico in the exe as icon resource 32512.
    const APP_ICON: usize = 32512;
    const IMAGE_ICON: u32 = 1;
    const SM_CXICON: i32 = 11;
    const SM_CYICON: i32 = 12;
    const WM_SETICON: u32 = 0x0080;
    const ICON_BIG: usize = 1;
    let Ok(hwnd) = window.hwnd() else { return };
    let hwnd = hwnd.0 as *mut c_void;
    unsafe {
        // Sized for the screen's scaling, so it stays sharp at 125% / 150%.
        let dpi = GetDpiForWindow(hwnd).max(96);
        let (w, h) = (GetSystemMetricsForDpi(SM_CXICON, dpi), GetSystemMetricsForDpi(SM_CYICON, dpi));
        let icon = LoadImageW(GetModuleHandleW(std::ptr::null()), APP_ICON as *const u16, IMAGE_ICON, w, h, 0);
        if !icon.is_null() {
            SendMessageW(hwnd, WM_SETICON, ICON_BIG, icon as isize);
        }
    }
}

// ---------- background loops ----------

fn start_background(app: AppHandle, core: Arc<Core>) {
    // Tell the UI when drives come and go.
    let a = app.clone();
    std::thread::spawn(move || {
        let mut last = mh::devices::signature();
        loop {
            std::thread::sleep(Duration::from_secs(2));
            let now = mh::devices::signature();
            if now != last {
                last = now;
                // Give Windows a moment to mount the volume before the UI asks about it.
                std::thread::sleep(Duration::from_millis(800));
                let _ = a.emit("devices-changed", serde_json::json!({}));
            }
        }
    });
    // Pick up music copied into the library folder: soon after starting, then every 5 minutes.
    let (a, c) = (app.clone(), core.clone());
    std::thread::spawn(move || {
        let emit = emitter(&a);
        std::thread::sleep(Duration::from_secs(3));
        loop {
            tell_library_checked(&a, c.library_check(&emit));
            std::thread::sleep(Duration::from_secs(300));
        }
    });
    let c = core.clone();
    std::thread::spawn(move || c.update_tidy());
    // Albums just imported: give Plex their sharp covers once it has added them.
    let c = core.clone();
    std::thread::spawn(move || loop {
        std::thread::sleep(Duration::from_secs(30));
        c.plex_cover_followup();
    });
    // Lyrics for downloaded songs that have none yet: soon after starting, after each download, and
    // now and then (the connection may be back).
    let c = core.clone();
    std::thread::spawn(move || loop {
        std::thread::sleep(Duration::from_secs(20));
        c.offline_lyrics_tick();
    });
    // Watch the import folder when auto-import is on.
    std::thread::spawn(move || {
        let emit = emitter(&app);
        loop {
            std::thread::sleep(Duration::from_secs(20));
            if let Err(e) = core.auto_import_tick(&emit) {
                let _ = app.emit("import-error", serde_json::json!({ "message": format!("{e:#}") }));
            }
        }
    });
}

pub fn run() {
    #[allow(unused_mut)]
    let mut context: tauri::Context = tauri::generate_context!();
    // Before the window is made, as its web view opens the folder.
    #[cfg(windows)]
    if let (Some(local), Some(roaming)) = (std::env::var_os("LOCALAPPDATA"), std::env::var_os("APPDATA")) {
        if !mh::newid::take_over(local.as_ref(), roaming.as_ref()) {
            context.config_mut().identifier = mh::newid::OLD.into();
        }
    }
    tauri::Builder::default()
        // First, so that a second Plexora ends before it opens anything: it shows the first one's window.
        .plugin(tauri_plugin_single_instance::init(|app, _, _| show_main(app)))
        .setup(|app| {
            let dir = app.path().app_data_dir()?;
            mh::set_version(APP_VERSION);
            let core = Arc::new(Core::open(dir)?);
            // A crash is written to the log (Settings → Diagnostics) before the usual report.
            let default_hook = std::panic::take_hook();
            std::panic::set_hook(Box::new(move |info| {
                mh::log::add("crash", &format!("{info}"));
                default_hook(info);
            }));
            mh::log::add("note", &format!("Plexora {APP_VERSION} started"));
            let (c2, c3) = (core.clone(), core.clone());
            let player = Arc::new(Player::start(
                core.song_net()?,
                Arc::new(move |key: &str| c2.plex_loudness(key)),
                Arc::new(move |req: &TrackReq, listen: bool| c3.mix_facts(req, listen)),
                Arc::new(emitter(app.handle())),
            ));
            // What's playing shows in the Plex server's Dashboard.
            mh::nowplaying::start(core.clone(), player.clone(), Arc::new(emitter(app.handle())));
            let remote = Remote::new(core.clone(), player.clone(), Arc::new(emitter(app.handle())));
            if remote.linked() {
                let r = remote.clone();
                std::thread::spawn(move || {
                    let _ = r.start();
                });
            }
            let cast = Cast::new(core.clone(), Arc::new(emitter(app.handle())));
            app.manage(AppState { core: core.clone(), player: player.clone(), remote, cast, sleep: SleepTimer::default() });
            app.manage(TrayState::default());
            if let Err(e) = tray_set(app.handle(), core.settings().close_to_tray) {
                mh::log::error(&format!("The icon by the clock: {e}"));
            }
            let a = app.handle().clone();
            app.listen_any("mini-state", move |e| tray_tell(&a, &serde_json::from_str(e.payload()).unwrap_or_default()));
            #[cfg(windows)]
            if let Some(w) = app.get_webview_window("main") {
                style_title_bar(&w);
                set_taskbar_icon(&w);
                start_media_controls(app.handle(), &w, player);
            }
            start_background(app.handle().clone(), core);
            Ok(())
        })
        .on_window_event(window_event)
        .invoke_handler(tauri::generate_handler![
            mini_open,
            mini_close,
            player_load,
            player_next,
            player_play,
            player_pause,
            player_stop,
            player_seek,
            player_volume,
            player_output,
            player_options,
            player_level,
            update_check,
            update_install,
            update_notes,
            log_page,
            diagnostics,
            player_eq,
            mix_fits,
            mix_known,
            mix_listen,
            mix_near,
            mix_plan,
            mix_wave,
            player_status,
            player_outputs,
            player_viz,
            remote_status,
            remote_link_start,
            remote_link_check,
            remote_unlink,
            remote_context,
            sleep_timer,
            cast_players,
            cast_start,
            cast_command,
            cast_queue,
            cast_add,
            cast_remove,
            cast_stop,
            get_settings,
            save_settings,
            pick_folder,
            pick_file,
            pick_save_file,
            open_path,
            ffmpeg_status,
            cancel_job,
            job_status,
            clear_cache,
            app_info,
            library_source,
            scan_library,
            library_check,
            library_albums,
            library_tracks,
            plex_tracks_kept,
            library_album,
            album_art,
            track_art_hd,
            image_preview,
            cover_sample,
            art_target,
            art_search,
            art_set,
            save_tags,
            write_folder_art,
            organize_preview,
            organize_apply,
            cleanup_report,
            duplicates,
            duplicates_delete,
            duplicates_keep,
            duplicates_playlists,
            cover_scan,
            cover_candidate_preview,
            cover_apply,
            cover_push_plex,
            mb_search,
            mb_apply,
            import_scan,
            import_run,
            plex_pin_start,
            plex_pin_check,
            plex_servers,
            plex_use_server,
            plex_sections,
            plex_select_section,
            plex_status,
            plex_scan,
            plex_empty_trash,
            plex_playlists,
            plex_playlists_kept,
            plex_playlist_tracks,
            plex_browse_values,
            plex_browse_albums,
            plex_recent_albums,
            offline_state,
            offline_download,
            offline_cancel,
            offline_remove,
            offline_tracks,
            plex_playlist_remove,
            plex_playlist_move,
            plex_playlist_restore,
            plex_playlist_has,
            plex_playlist_add_many,
            plex_playlist_remove_many,
            plex_playlist_put_back,
            plex_playlist_add,
            plex_playlist_new,
            plex_smart_count,
            plex_smart_new,
            plex_smart_rules,
            plex_smart_change,
            wish_box_read,
            wish_box_write,
            wish_box_end,
            setup_box_read,
            setup_box_write,
            setup_box_end,
            setup_album_ids,
            plex_related,
            plex_artist,
            plex_album_info,
            plex_track,
            plex_prefer_best,
            track_lyrics,
            saved_lyrics,
            plex_dj_pick,
            plex_playlist_rename,
            plex_playlist_delete,
            plex_deleted_playlists,
            plex_playlist_bring_back,
            plex_playlist_summary,
            plex_playlist_cover_data,
            plex_friends,
            plex_share,
            together_open,
            together_push,
            together_close,
            together_invites,
            together_read,
            together_heard,
            plex_tracks,
            plex_history,
            plex_sessions,
            plex_similar,
            plex_songs_like,
            plex_playlist_from,
            offline_free,
            plex_playlist_cover,
            plex_missing_art,
            plex_album_tracks,
            plex_scrobble,
            plex_rate,
            plex_ratings,
            plex_refresh_item,
            plex_create_playlist,
            plex_sign_out,
            plex_account,
            playlist_export_csv,
            share_find,
            link_media,
            share_open,
            share_search,
            new_music,
            wish_watch,
            share_have,
            spotify_status,
            spotify_connect,
            spotify_disconnect,
            spotify_copy_playlist,
            list_devices,
            profiles,
            save_device,
            add_folder_target,
            remove_folder_target,
            sync_preview,
            sync_run,
            eject_device,
        ])
        .run(context)
        .expect("error while running Plexora");
}

#[cfg(test)]
mod tests {
    use super::{mini_place, tray_says, Playing};

    #[test]
    fn the_icon_by_the_clock_says_whats_playing() {
        let says = |title: &str, artist: &str, playing| tray_says(&Playing { title: title.into(), artist: artist.into(), playing });
        let s = says("Me & You", "Cassie", true);
        assert_eq!((s.song.as_str(), s.tip.as_str(), s.play, s.any), ("Me && You · Cassie", "Plexora: Me & You · Cassie", "Pause", true));
        assert_eq!(says("Song", "", false).tip, "Plexora: Song");
        assert_eq!(says("Song", "", false).play, "Play");
        let long = says(&"é".repeat(80), "Someone", true);
        assert_eq!((long.song.chars().count(), long.song.ends_with('…')), (60, true));
        let none = says("", "", false);
        assert_eq!((none.song.as_str(), none.tip.as_str(), none.any), ("Nothing playing", "Plexora", false));
    }

    #[test]
    fn the_mini_player_opens_on_a_screen() {
        let two = [(0, 0, 1920, 1040), (1920, 0, 2560, 1400)];
        assert_eq!(mini_place(None, &two, (360, 96), 16), Some((1544, 928)));
        assert_eq!(mini_place(Some((2000, 30)), &two, (360, 96), 16), Some((2000, 30)));
        // The second screen isn't there any more, or it would hang over an edge.
        assert_eq!(mini_place(Some((2000, 30)), &two[..1], (360, 96), 16), Some((1544, 928)));
        assert_eq!(mini_place(Some((1800, 30)), &two[..1], (360, 96), 16), Some((1544, 928)));
        assert_eq!(mini_place(None, &[], (360, 96), 16), None);
    }
}
