//! Android glue. The Kotlin side lives in the Android project (android-src/, copied into
//! gen/android by scripts/build-android.ps1): `PlaybackBridge` and `PlaybackService`.
//!
//! - What's playing goes to `PlaybackBridge.update`, which runs a media-playback foreground
//!   service with a media notification. That gives lock-screen, notification and headset
//!   controls, and keeps Android from pausing the app while music plays with the screen off.
//! - Buttons pressed there come back through `nativeMediaAction` and reach the page as the same
//!   "media-key" events Windows' media keys send.
//! - Links (Plex and Spotify sign-in) open in the phone's browser through `PlaybackBridge.openUrl`.
//! - The sign-ins in settings.json are sealed with a Keystore key through `SecretBox`.

use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE};
use jni::{JNIEnv, JavaVM};
use musichub_core::cast::Cast;
use musichub_core::player::Player;
use tauri::{AppHandle, Emitter};

/// Must match the Kotlin package (the app identifier in tauri.android.conf.json).
const BRIDGE: &str = "com.musichub.app.PlaybackBridge";

static APP: OnceLock<AppHandle> = OnceLock::new();
/// Java's side for work Android starts itself, maybe with the app closed (see [`aside`]).
static ASIDE: OnceLock<(JavaVM, GlobalRef)> = OnceLock::new();
/// The engine, for ducking (`nativeDuck`), which goes straight to it rather than through the UI.
static PLAYER: OnceLock<Arc<Player>> = OnceLock::new();
/// Volumes for the player being cast to, from the phone's volume buttons (`nativeCastVolume`).
static VOLUME: OnceLock<std::sync::mpsc::Sender<u32>> = OnceLock::new();

pub fn init(app: &AppHandle) {
    let _ = APP.set(app.clone());
    musichub_core::util::set_url_opener(Box::new(open_url));
    musichub_core::secrets::set_secret_box(Box::new(Keystore));
}

/// The Android Keystore, through `SecretBox` (Kotlin).
struct Keystore;

impl Keystore {
    fn call(&self, method: &str, input: &[u8]) -> std::io::Result<Vec<u8>> {
        with_class(SECRET_BOX, |env, cls, _ctx| {
            let arr = env.byte_array_from_slice(input)?;
            let out = env.call_static_method(cls, method, "([B)[B", &[JValue::Object(&arr)])?.l()?;
            env.delete_local_ref(arr)?;
            if out.is_null() {
                return Ok(None);
            }
            let out = jni::objects::JByteArray::from(out);
            let v = env.convert_byte_array(&out)?;
            env.delete_local_ref(out)?;
            Ok(Some(v))
        })
        .flatten()
        .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::Other, "The Android Keystore said no"))
    }
}

impl musichub_core::secrets::SecretBox for Keystore {
    fn seal(&self, plain: &[u8]) -> std::io::Result<Vec<u8>> {
        self.call("seal", plain)
    }
    fn open(&self, sealed: &[u8]) -> std::io::Result<Vec<u8>> {
        self.call("open", sealed)
    }
}

/// Seals the sign-ins in settings.json (core/src/secrets.rs).
const SECRET_BOX: &str = "com.musichub.app.SecretBox";

fn with_bridge<R>(f: impl FnOnce(&mut JNIEnv, &JClass, &JObject) -> jni::errors::Result<R>) -> Option<R> {
    with_class(BRIDGE, f)
}

/// Runs `f` with a JNI environment, the Kotlin class `class` and the app's Context. The class is
/// looked up through the app's class loader: threads Rust starts only see Android's own classes.
fn with_class<R>(class: &str, f: impl FnOnce(&mut JNIEnv, &JClass, &JObject) -> jni::errors::Result<R>) -> Option<R> {
    // Asked by Android with the app closed ([`aside`]), or in the app (Tauri's activity sets it up;
    // the Application object, a global reference, never freed).
    let (vm, app) = match ASIDE.get() {
        Some((vm, app)) => (unsafe { JavaVM::from_raw(vm.get_java_vm_pointer()) }.ok()?, app.as_raw()),
        None => {
            let ctx = ndk_context::android_context();
            (unsafe { JavaVM::from_raw(ctx.vm().cast()) }.ok()?, ctx.context().cast())
        }
    };
    let mut env = vm.attach_current_thread_permanently().ok()?;
    let app = unsafe { JObject::from_raw(app) };
    let result = (|| {
        let loader = env.call_method(&app, "getClassLoader", "()Ljava/lang/ClassLoader;", &[])?.l()?;
        let name = env.new_string(class)?;
        let cls = env
            .call_method(&loader, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;", &[JValue::Object(&name)])?
            .l()?;
        let cls = JClass::from(cls);
        let r = f(&mut env, &cls, &app);
        let _ = env.delete_local_ref(cls);
        let _ = env.delete_local_ref(name);
        let _ = env.delete_local_ref(loader);
        r
    })();
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_describe();
        let _ = env.exception_clear();
    }
    result.ok()
}

pub fn open_url(url: &str) -> std::io::Result<()> {
    with_bridge(|env, cls, ctx| {
        let u = env.new_string(url)?;
        env.call_static_method(
            cls,
            "openUrl",
            "(Landroid/content/Context;Ljava/lang/String;)V",
            &[JValue::Object(ctx), JValue::Object(&u)],
        )?;
        env.delete_local_ref(u)?;
        Ok(())
    })
    .ok_or_else(|| std::io::Error::new(std::io::ErrorKind::Other, "Couldn't open the browser"))
}

/// A playlist is downloading: `done` of `total` songs. No title: it ended. Kotlin keeps the phone
/// awake for it, with a notification (DownloadService).
pub fn downloading(title: &str, done: u64, total: u64) {
    with_bridge(|env, cls, ctx| {
        let t = env.new_string(title)?;
        env.call_static_method(
            cls,
            "download",
            "(Landroid/content/Context;Ljava/lang/String;II)V",
            &[JValue::Object(ctx), JValue::Object(&t), JValue::Int(done as i32), JValue::Int(total as i32)],
        )?;
        env.delete_local_ref(t)?;
        Ok(())
    });
}

struct NowPlaying<'a> {
    title: &'a str,
    artist: &'a str,
    album: &'a str,
    art_url: &'a str,
    /// "playing", "paused" or "stopped" (no notification).
    state: &'a str,
    pos: f64,
    dur: f64,
}

fn send(np: &NowPlaying) {
    with_bridge(|env, cls, ctx| {
        let strings = [np.title, np.artist, np.album, np.art_url, np.state].map(|s| env.new_string(s));
        let [title, artist, album, art, state] = strings;
        let (title, artist, album, art, state) = (title?, artist?, album?, art?, state?);
        env.call_static_method(
            cls,
            "update",
            "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;JJ)V",
            &[
                JValue::Object(ctx),
                JValue::Object(&title),
                JValue::Object(&artist),
                JValue::Object(&album),
                JValue::Object(&art),
                JValue::Object(&state),
                JValue::Long((np.pos.max(0.0) * 1000.0) as jlong),
                JValue::Long((np.dur.max(0.0) * 1000.0) as jlong),
            ],
        )?;
        for s in [title, artist, album, art, state] {
            env.delete_local_ref(s)?;
        }
        Ok(())
    });
}

/// Mirrors the engine into the media notification (like the Windows media controls in lib.rs):
/// on a new song, a play/pause change, or a jump in position (a seek).
///
/// While another player plays instead, it mirrors that: this app walks a speaker (a WiiM, say)
/// through the queue, so it has to stay awake, which the notification's service sees to, and with
/// it the volume buttons work on the player with the screen off. The phone isn't the one playing then, so calls and headphones don't pause it.
pub fn start_media_controls(player: Arc<Player>, cast: Arc<Cast>) {
    let _ = PLAYER.set(player.clone());
    let (tx, rx) = std::sync::mpsc::channel::<u32>();
    let _ = VOLUME.set(tx);
    let to = cast.clone();
    std::thread::spawn(move || {
        // One at a time: held down, the button asks faster than the speaker answers, so only the
        // newest is sent.
        while let Ok(v) = rx.recv() {
            let v = rx.try_iter().last().unwrap_or(v);
            let _ = to.command("setParameters", &[("volume".into(), v.to_string())]);
        }
    });
    std::thread::spawn(move || {
        let mut shown: (u64, String) = (u64::MAX, String::new());
        let mut shown_state = String::new();
        // Where the notification thinks the song is, and since when.
        let mut anchor = (0.0f64, Instant::now());
        let mut away = false;
        let mut volume: jint = -1;
        loop {
            std::thread::sleep(Duration::from_millis(500));
            // For the volume buttons, while casting.
            let v = cast.volume_now().map_or(-1, |v| v as jint);
            if v != volume {
                volume = v;
                with_bridge(|env, cls, _| {
                    env.call_static_method(cls, "setCastVolume", "(I)V", &[JValue::Int(v)])?;
                    Ok(())
                });
            }
            let speaker = cast.now();
            if speaker.is_some() != away {
                away = speaker.is_some();
                with_bridge(|env, cls, _| {
                    env.call_static_method(cls, "setAway", "(Z)V", &[JValue::Bool(away.into())])?;
                    Ok(())
                });
                shown = (u64::MAX, String::new());
            }
            if let Some(n) = speaker {
                let expected = if shown_state == "playing" { anchor.0 + anchor.1.elapsed().as_secs_f64() } else { anchor.0 };
                let song = (0, format!("{}\n{}", n.title, n.album));
                if song != shown || n.state != shown_state || (n.pos - expected).abs() > 2.0 {
                    shown = song;
                    shown_state = n.state.clone();
                    anchor = (n.pos, Instant::now());
                    send(&NowPlaying { title: &n.title, artist: &n.artist, album: &n.album, art_url: &n.art_url, state: &n.state, pos: n.pos, dur: n.dur });
                }
                continue;
            }
            let s = player.status();
            let state = match s.state.as_str() {
                "playing" => "playing",
                "idle" => "stopped",
                _ => "paused", // loading, paused, ended, error: keep the controls up
            };
            let expected = if shown_state == "playing" { anchor.0 + anchor.1.elapsed().as_secs_f64() } else { anchor.0 };
            let moved = (s.pos - expected).abs() > 2.0;
            let song = (s.id, s.title.clone());
            if song == shown && state == shown_state && !moved {
                continue;
            }
            shown = song;
            shown_state = state.to_string();
            anchor = (s.pos, Instant::now());
            send(&NowPlaying {
                title: &s.title,
                artist: &s.artist,
                album: &s.album,
                art_url: &s.art_url,
                state,
                pos: s.pos,
                dur: s.dur,
            });
        }
    });
}

/// A button on the notification, lock screen or headset: "play", "pause", "toggle", "next",
/// "previous", "stop" or "seek" (to `pos_ms`).
#[no_mangle]
pub extern "system" fn Java_com_musichub_app_PlaybackBridge_nativeMediaAction(
    mut env: JNIEnv,
    _class: JClass,
    action: JString,
    pos_ms: jlong,
) {
    let action: String = match env.get_string(&action) {
        Ok(s) => s.into(),
        Err(_) => return,
    };
    let Some(app) = APP.get() else { return };
    let payload = match action.as_str() {
        "seek" => serde_json::json!({ "action": "seek", "pos": pos_ms as f64 / 1000.0 }),
        "stop" => serde_json::json!({ "action": "pause" }),
        other => serde_json::json!({ "action": other }),
    };
    let _ = app.emit("media-key", payload);
}

/// Another app's short sound (a notification, a navigation prompt) wants the music quieter for a
/// moment (true), or is done (false). The music keeps playing either way.
#[no_mangle]
pub extern "system" fn Java_com_musichub_app_PlaybackBridge_nativeDuck(_env: JNIEnv, _class: JClass, on: jboolean) {
    if let Some(player) = PLAYER.get() {
        player.set_ducked(on != JNI_FALSE);
    }
}

/// The phone's volume buttons while casting: the player's new volume (0 to 100). Sent from here, not
/// by the page, which may be asleep with the screen off. `show`: the page is to show it.
#[no_mangle]
pub extern "system" fn Java_com_musichub_app_PlaybackBridge_nativeCastVolume(_env: JNIEnv, _class: JClass, volume: jint, show: jboolean) {
    let v = volume.clamp(0, 100) as u32;
    if let Some(tx) = VOLUME.get() {
        let _ = tx.send(v);
    }
    if let Some(app) = APP.get() {
        let _ = app.emit("cast-volume", serde_json::json!({ "volume": v, "show": show != JNI_FALSE }));
    }
}

// ---------- with the app closed: the wishlist check (WishJob.kt) ----------

/// A core of its own, on the app's settings (`dir`, its data folder). The app may be running or not.
fn aside(env: &mut JNIEnv, ctx: &JObject, dir: &str, name: &str) -> anyhow::Result<musichub_core::Core> {
    if ASIDE.get().is_none() {
        let _ = ASIDE.set((env.get_java_vm()?, env.new_global_ref(ctx)?));
    }
    musichub_core::secrets::set_secret_box(Box::new(Keystore));
    let dir = std::path::Path::new(dir);
    musichub_core::Core::open_aside(dir, dir.join("cache").join(name))
}

fn string(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

fn give(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn note(what: &str, e: &anyhow::Error) {
    musichub_core::log::add("note", &format!("{what}: {e:#}"));
}

/// The titles of what's new in the library from the wishlist (a JSON list), each told once. "" when
/// the library couldn't be asked.
#[no_mangle]
pub extern "system" fn Java_com_musichub_app_Aside_wishCheck(mut env: JNIEnv, _class: JClass, ctx: JObject, dir: JString) -> jstring {
    let dir = string(&mut env, &dir);
    let r = aside(&mut env, &ctx, &dir, "wish").and_then(|c| wish_check(&c, std::path::Path::new(&dir)));
    match r {
        Ok(v) => give(&mut env, &serde_json::to_string(&v).unwrap_or_default()),
        Err(e) => {
            note("Wishlist check", &e);
            give(&mut env, "")
        }
    }
}

fn wish_check(core: &musichub_core::Core, dir: &std::path::Path) -> anyhow::Result<Vec<String>> {
    let read = |name: &str| std::fs::read(dir.join(name)).ok().and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok()).unwrap_or_default();
    let list = read("wish.json");
    let items = list.as_array().cloned().unwrap_or_default();
    if items.is_empty() {
        return Ok(Vec::new());
    }
    let ids: Vec<String> = items.iter().map(|i| i["id"].as_str().unwrap_or("").to_string()).collect();
    let mut state = read("wish-told.json");
    // (a changed list is looked through whole)
    let mark = if state["ids"] == serde_json::json!(ids) { state["mark"].as_str().unwrap_or("").to_string() } else { String::new() };
    let mut told: Vec<String> = state["told"].as_array().into_iter().flatten().filter_map(|t| t.as_str().map(str::to_string)).filter(|t| ids.contains(t)).collect();
    let songs: Vec<musichub_core::share::ShareSong> = items.iter().map(|i| serde_json::from_value(i.clone()).unwrap_or_default()).collect();
    let Some((mark, have)) = core.wish_news(&songs, &mark).or_else(|e| if core.plex_prefer_best().unwrap_or(false) { core.wish_news(&songs, &mark) } else { Err(e) })? else {
        return Ok(Vec::new());
    };
    let mut news = Vec::new();
    for ((h, song), id) in have.iter().zip(&songs).zip(&ids) {
        if (h.song.is_some() || !h.album.is_empty()) && !told.contains(id) {
            told.push(id.clone());
            news.push(song.title.clone());
        }
    }
    state = serde_json::json!({ "ids": ids, "mark": mark, "told": told });
    std::fs::write(dir.join("wish-told.json"), serde_json::to_vec(&state)?)?;
    Ok(news)
}
