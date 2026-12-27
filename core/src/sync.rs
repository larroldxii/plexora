//! Device sync: decide what goes on the player, convert what it can't play,
//! copy it over, write folder.jpg + playlists, and remember what we put there
//! (`.plexora-sync.json` on the device) so later syncs only copy changes.

use crate::codec::{self, Plan as CodecPlan, Rules, Source, Target};
use crate::library::{norm_id, Track};
use crate::profiles::Profile;
use crate::settings::DeviceConfig;
use crate::{art, devices, ffmpeg, pathfmt, progress, util, Core, Emit};
use anyhow::{bail, Result};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet, VecDeque};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{mpsc, Mutex};
use std::time::Instant;

const MANIFEST: &str = ".plexora-sync.json";
/// The list's name up to 0.5.0. Players synced before then still have it, so it is read when there is
/// no newer one, and replaced at the next sync.
const OLD_MANIFEST: &str = ".musichub-sync.json";

#[derive(Serialize, Deserialize, Default)]
#[serde(default)]
struct Manifest {
    version: u32,
    device: String,
    files: BTreeMap<String, MEntry>,
    art: BTreeSet<String>,
    playlists: BTreeSet<String>,
}

#[derive(Serialize, Deserialize, Default, Clone)]
#[serde(default)]
struct MEntry {
    src: String,
    size: u64,
    mtime: u64,
    sig: String,
}

impl Manifest {
    fn load(root: &Path) -> Manifest {
        let read = |name: &str| fs::read(root.join(name)).ok().and_then(|b| serde_json::from_slice(&b).ok());
        read(MANIFEST).or_else(|| read(OLD_MANIFEST)).unwrap_or_default()
    }
    fn save(&self, root: &Path) -> Result<()> {
        util::write_atomic(&root.join(MANIFEST), &serde_json::to_vec(self)?)?;
        // Only once the new list is safely written.
        let _ = fs::remove_file(root.join(OLD_MANIFEST));
        Ok(())
    }
}

#[derive(Clone)]
enum Action {
    Copy,
    Convert(Target),
}

#[derive(Clone)]
struct Item {
    track: Track,
    /// Path on the device, relative to its root, '/'-separated.
    dest: String,
    action: Action,
    sig: String,
    est: u64,
    /// Cover image file next to the source, used when it has no embedded art.
    art_file: Option<PathBuf>,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct SyncSummary {
    pub device: String,
    pub profile: String,
    pub tracks: usize,
    pub albums: usize,
    pub to_copy: usize,
    pub to_convert: usize,
    pub unchanged: usize,
    pub to_delete: usize,
    pub bytes_needed: u64,
    pub bytes_freed: u64,
    pub free: u64,
    pub fits: bool,
    pub needs_ffmpeg: bool,
    pub ffmpeg_found: bool,
    pub warnings: Vec<String>,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct SyncResult {
    pub copied: usize,
    pub converted: usize,
    pub deleted: usize,
    pub art_written: usize,
    pub playlists: usize,
    pub errors: Vec<String>,
    pub cancelled: bool,
    pub seconds: f64,
}

struct SyncPlan {
    root: PathBuf,
    profile: Profile,
    cfg: DeviceConfig,
    items: Vec<Item>,
    todo: Vec<usize>,
    delete: Vec<String>,
    playlists: Vec<(String, Vec<usize>)>,
    summary: SyncSummary,
    manifest: Manifest,
}

fn with_number(dest: &str, n: usize) -> String {
    match dest.rsplit_once('.') {
        Some((stem, ext)) if !stem.ends_with('/') => format!("{stem} ({n}).{ext}"),
        _ => format!("{dest} ({n})"),
    }
}

fn source_of(t: &Track) -> Source {
    Source { codec: t.codec.clone(), sample_rate: t.sample_rate, bit_depth: t.bit_depth, has_embedded_art: t.has_art }
}

/// Convert one item into `tmp_dir`; returns the converted file.
fn convert(ffmpeg_bin: &Path, tmp_dir: &Path, idx: usize, item: &Item, rules: &Rules) -> Result<PathBuf> {
    let Action::Convert(t) = &item.action else { bail!("not a conversion") };
    let out = tmp_dir.join(format!("{idx}.{}", codec::ext_for(&t.codec)));
    let src = source_of(&item.track);
    let art = item.art_file.as_ref().map(|p| p.to_string_lossy().into_owned());
    let out_s = out.to_string_lossy().into_owned();
    let args = codec::ffmpeg_args(&item.track.path, art.as_deref(), &src, t, rules, &out_s);
    if let Err(e) = ffmpeg::run(ffmpeg_bin, &args) {
        // Broken cover art is the usual culprit; try again without it.
        let no_art = Rules { embed_art: 0, ..rules.clone() };
        let args = codec::ffmpeg_args(&item.track.path, None, &src, t, &no_art, &out_s);
        if ffmpeg::run(ffmpeg_bin, &args).is_err() {
            let _ = fs::remove_file(&out);
            return Err(e);
        }
    }
    Ok(out)
}

/// Remove folder.jpg we wrote and then empty folders, walking up to `stop`.
fn tidy_dir(root: &Path, dir_rel: &str, stop: &Path, manifest: &mut Manifest) {
    let dir = util::join_rel(root, dir_rel);
    let only_art = fs::read_dir(&dir)
        .map(|rd| {
            rd.filter_map(|e| e.ok()).all(|e| {
                let n = e.file_name().to_string_lossy().to_string();
                n.eq_ignore_ascii_case("folder.jpg") || util::junk_file(&n)
            })
        })
        .unwrap_or(false);
    let art_key = format!("{dir_rel}/folder.jpg");
    if only_art && manifest.art.contains(&art_key) {
        let _ = fs::remove_file(dir.join("folder.jpg"));
        manifest.art.remove(&art_key);
    }
    util::remove_empty_dirs(&dir, stop);
}

impl Core {
    fn build_plan(&self, key: &str) -> Result<SyncPlan> {
        let dev = self.find_device(key)?;
        if !dev.connected {
            bail!("{} isn't connected.", dev.name);
        }
        let root = PathBuf::from(&dev.root);
        if devices::is_stock_ipod(&root) {
            bail!(
                "This iPod is running Apple's firmware, which ignores files copied straight onto it. \
                 Install Rockbox on it, or add an export folder for iTunes/Apple Devices instead."
            );
        }
        let profile = self.profile(&dev.profile_id);
        let cfg = dev.config.clone();
        self.library_root()?;
        let mut warnings: Vec<String> = Vec::new();

        // Plex playlists first (no library lock held during network calls).
        let mut playlist_paths: Vec<(String, Vec<String>)> = Vec::new();
        for pk in &cfg.selection.playlists {
            let name = cfg.selection.playlist_names.get(pk).cloned().unwrap_or_else(|| format!("Playlist {pk}"));
            match self.plex_playlist_tracks(pk) {
                Ok(ts) => {
                    let missing = ts.iter().filter(|t| !t.in_library).count();
                    if missing > 0 {
                        warnings.push(format!(
                            "{missing} track(s) in \"{name}\" weren't found in the library (rescan, or check the Plex path mapping)."
                        ));
                    }
                    playlist_paths.push((name, ts.into_iter().filter(|t| t.in_library).map(|t| t.local_path).collect()));
                }
                Err(e) => warnings.push(format!("Couldn't load playlist \"{name}\": {e:#}")),
            }
        }

        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        if lib.tracks.is_empty() {
            bail!("The library index is empty — scan your library first.");
        }
        let by_path: HashMap<String, usize> =
            lib.tracks.iter().enumerate().map(|(i, t)| (util::path_key(&t.path), i)).collect();
        let mut chosen: BTreeSet<usize> = BTreeSet::new();
        let sel = &cfg.selection;
        if sel.all {
            chosen.extend(0..lib.tracks.len());
        } else {
            let artists: HashSet<String> = sel.artists.iter().map(|a| a.to_lowercase()).collect();
            let albums: HashSet<&str> = sel.albums.iter().map(|a| norm_id(a)).collect();
            for (i, t) in lib.tracks.iter().enumerate() {
                if albums.contains(t.rel_dir.as_str()) || artists.contains(&t.display_artist().to_lowercase()) {
                    chosen.insert(i);
                }
            }
            if !artists.is_empty() {
                // An artist's albums are grouped by folder, so include whole folders.
                let artist_dirs: HashSet<String> = lib
                    .albums()
                    .into_iter()
                    .filter(|a| artists.contains(&a.artist.to_lowercase()))
                    .map(|a| norm_id(&a.id).to_string())
                    .collect();
                for (i, t) in lib.tracks.iter().enumerate() {
                    if artist_dirs.contains(&t.rel_dir) {
                        chosen.insert(i);
                    }
                }
            }
        }
        for (_, paths) in &playlist_paths {
            for p in paths {
                if let Some(&i) = by_path.get(&util::path_key(p)) {
                    chosen.insert(i);
                }
            }
        }
        if chosen.is_empty() {
            bail!("Nothing is selected for this device. Pick \"All music\", some artists/albums, or playlists.");
        }

        let rules = profile.rules();
        let music_dir = profile.music_dir.trim_matches(['/', '\\']).to_string();
        let mut items: Vec<Item> = Vec::new();
        let mut taken: HashSet<String> = HashSet::new();
        let mut item_of_track: HashMap<usize, usize> = HashMap::new();
        for &i in &chosen {
            let t = &lib.tracks[i];
            let stem = t.stem();
            let comps = pathfmt::render(&profile.layout, &t.fields(&stem), profile.max_component.max(16) as usize);
            let (action, ext, sig, est) = match codec::plan(&source_of(t), &rules) {
                CodecPlan::Copy => {
                    let ext = util::ext_lower(Path::new(&t.file));
                    (Action::Copy, ext, "copy".to_string(), t.size)
                }
                CodecPlan::Convert(tg) => {
                    let ext = codec::ext_for(&tg.codec).to_string();
                    let sig = codec::signature(&tg, &rules);
                    let est = codec::estimate_bytes(&tg, &rules, t.duration, t.size);
                    (Action::Convert(tg), ext, sig, est)
                }
            };
            let mut dest = comps.join("/");
            if !music_dir.is_empty() {
                dest = format!("{music_dir}/{dest}");
            }
            dest = format!("{dest}.{ext}");
            let mut candidate = dest.clone();
            let mut n = 2;
            while taken.contains(&candidate.to_lowercase()) {
                candidate = with_number(&dest, n);
                n += 1;
            }
            taken.insert(candidate.to_lowercase());
            let art_file = if t.has_art { None } else { lib.art_file(&t.rel_dir).map(|f| lib.dir_path(&t.rel_dir).join(f)) };
            item_of_track.insert(i, items.len());
            items.push(Item { track: t.clone(), dest: candidate, action, sig, est, art_file });
        }

        let playlists: Vec<(String, Vec<usize>)> = playlist_paths
            .iter()
            .map(|(name, paths)| {
                let idxs = paths
                    .iter()
                    .filter_map(|p| by_path.get(&util::path_key(p)))
                    .filter_map(|ti| item_of_track.get(ti).copied())
                    .collect();
                (name.clone(), idxs)
            })
            .collect();
        drop(lib);

        let manifest = Manifest::load(&root);
        let mkeys: HashMap<String, &String> = manifest.files.keys().map(|k| (k.to_lowercase(), k)).collect();
        let mut todo = Vec::new();
        let mut unchanged = 0;
        let mut bytes_needed: u64 = 0;
        let mut replaced: u64 = 0;
        for (i, it) in items.iter().enumerate() {
            let on_dev = util::join_rel(&root, &it.dest);
            let same = mkeys.get(&it.dest.to_lowercase()).and_then(|k| manifest.files.get(*k)).map_or(false, |e| {
                e.src == it.track.path && e.size == it.track.size && e.mtime == it.track.mtime && e.sig == it.sig
            });
            if same && on_dev.exists() {
                unchanged += 1;
            } else {
                bytes_needed += it.est;
                if let Ok(md) = fs::metadata(&on_dev) {
                    replaced += md.len();
                }
                todo.push(i);
            }
        }
        let planned: HashSet<String> = items.iter().map(|i| i.dest.to_lowercase()).collect();
        let mut delete = Vec::new();
        let mut bytes_freed = 0;
        let mut stale = 0;
        for k in manifest.files.keys() {
            if !planned.contains(&k.to_lowercase()) {
                stale += 1;
                if cfg.delete_removed {
                    if let Ok(md) = fs::metadata(util::join_rel(&root, k)) {
                        bytes_freed += md.len();
                    }
                    delete.push(k.clone());
                }
            }
        }
        if stale > 0 && !cfg.delete_removed {
            warnings.push(format!("{stale} file(s) synced earlier are no longer selected; turn on \"Remove unselected\" to delete them."));
        }
        let free = dev.free;
        let needed_net = bytes_needed.saturating_sub(replaced + bytes_freed);
        let needs_ffmpeg = todo.iter().any(|&i| matches!(items[i].action, Action::Convert(_)));
        let ffmpeg_found = ffmpeg::find(&self.settings().ffmpeg_path).is_some();
        if needs_ffmpeg && !ffmpeg_found {
            warnings.push("Some files need converting but ffmpeg isn't installed (see Settings).".into());
        }
        let albums = items.iter().map(|i| i.track.rel_dir.as_str()).collect::<HashSet<_>>().len();
        let summary = SyncSummary {
            device: dev.name.clone(),
            profile: profile.name.clone(),
            tracks: items.len(),
            albums,
            to_copy: todo.iter().filter(|&&i| matches!(items[i].action, Action::Copy)).count(),
            to_convert: todo.iter().filter(|&&i| matches!(items[i].action, Action::Convert(_))).count(),
            unchanged,
            to_delete: delete.len(),
            bytes_needed: needed_net,
            bytes_freed,
            free,
            fits: needed_net + 32 * 1024 * 1024 <= free || needed_net == 0,
            needs_ffmpeg,
            ffmpeg_found,
            warnings,
        };
        Ok(SyncPlan { root, profile, cfg, items, todo, delete, playlists, summary, manifest })
    }

    pub fn sync_preview(&self, key: &str) -> Result<SyncSummary> {
        Ok(self.build_plan(key)?.summary)
    }

    pub fn sync_run(&self, key: &str, emit: &Emit) -> Result<SyncResult> {
        let _job = self.begin_job("Device sync")?;
        let t0 = Instant::now();
        let job = "sync";
        progress(emit, job, "Planning", 0, 0, "");
        let mut plan = self.build_plan(key)?;
        if !plan.summary.fits {
            bail!(
                "Not enough space on {}: needs about {} MB more than the {} MB free. Deselect some music or use a space-saver profile.",
                plan.summary.device,
                plan.summary.bytes_needed / 1_048_576,
                plan.summary.free / 1_048_576
            );
        }
        let st = self.settings();
        let ff = if plan.summary.needs_ffmpeg { Some(ffmpeg::require(&st.ffmpeg_path)?) } else { None };
        let root = plan.root.clone();
        let music_root = if plan.profile.music_dir.trim().is_empty() {
            root.clone()
        } else {
            util::join_rel(&root, plan.profile.music_dir.trim_matches(['/', '\\']))
        };
        let mut manifest = std::mem::take(&mut plan.manifest);
        manifest.version = 1;
        manifest.device = key.to_string();
        let mut res = SyncResult::default();

        // 1. Remove what's no longer wanted.
        let mut emptied: BTreeSet<String> = BTreeSet::new();
        for (i, rel) in plan.delete.iter().enumerate() {
            if self.cancelled() {
                break;
            }
            progress(emit, job, "Removing old files", i, plan.delete.len(), rel);
            let p = util::join_rel(&root, rel);
            if !p.exists() || fs::remove_file(&p).is_ok() {
                res.deleted += 1;
                manifest.files.remove(rel);
                if let Some((d, _)) = rel.rsplit_once('/') {
                    emptied.insert(d.to_string());
                }
            }
        }
        for d in &emptied {
            tidy_dir(&root, d, &music_root, &mut manifest);
        }
        let _ = manifest.save(&root);

        // 2. Convert (in parallel) and copy (one at a time, which is fastest for flash storage).
        let tmp_dir = self.cache_dir("convert").join(format!("{}", std::process::id()));
        fs::create_dir_all(&tmp_dir)?;
        let copies: Vec<usize> = plan.todo.iter().copied().filter(|&i| matches!(plan.items[i].action, Action::Copy)).collect();
        let converts: Vec<usize> =
            plan.todo.iter().copied().filter(|&i| matches!(plan.items[i].action, Action::Convert(_))).collect();
        let threads = if st.convert_threads > 0 {
            st.convert_threads as usize
        } else {
            std::thread::available_parallelism().map(|n| n.get().saturating_sub(1)).unwrap_or(2).clamp(1, 8)
        };
        let total = plan.todo.len();
        let rules = plan.profile.rules();
        let items = &plan.items;
        let queue = Mutex::new(converts.iter().copied().collect::<VecDeque<usize>>());
        let (tx, rx) = mpsc::sync_channel::<(usize, Result<PathBuf>)>(threads * 2);
        let mut done = 0usize;
        let mut consecutive_errors = 0usize;
        std::thread::scope(|sc| {
            if let Some(ff) = ff.as_deref() {
                for _ in 0..threads.min(converts.len()) {
                    let tx = tx.clone();
                    let queue = &queue;
                    let tmp_dir = &tmp_dir;
                    let rules = &rules;
                    sc.spawn(move || loop {
                        if self.cancelled() {
                            break;
                        }
                        let next = util::lock(queue).pop_front();
                        let Some(i) = next else { break };
                        let r = convert(ff, tmp_dir, i, &items[i], rules);
                        if tx.send((i, r)).is_err() {
                            break;
                        }
                    });
                }
            }
            drop(tx);

            let mut handle = |i: usize, from: Result<&Path, String>, converted: bool, res: &mut SyncResult, manifest: &mut Manifest| {
                let it = &items[i];
                done += 1;
                progress(emit, job, if converted { "Converting & copying" } else { "Copying" }, done, total, &it.dest);
                let from = match from {
                    Ok(p) => p,
                    Err(msg) => {
                        res.errors.push(msg);
                        return;
                    }
                };
                let to = util::join_rel(&root, &it.dest);
                match util::copy_atomic(from, &to) {
                    Ok(_) => {
                        consecutive_errors = 0;
                        if converted {
                            res.converted += 1;
                        } else {
                            res.copied += 1;
                        }
                        manifest.files.insert(
                            it.dest.clone(),
                            MEntry { src: it.track.path.clone(), size: it.track.size, mtime: it.track.mtime, sig: it.sig.clone() },
                        );
                        if (res.copied + res.converted) % 25 == 0 {
                            let _ = manifest.save(&root);
                        }
                    }
                    Err(e) => {
                        consecutive_errors += 1;
                        res.errors.push(format!("{}: {e}", it.dest));
                        if !root.exists() {
                            res.errors.push("The device was disconnected.".into());
                            self.cancel();
                        } else if consecutive_errors >= 10 {
                            res.errors.push("Too many errors in a row — stopped.".into());
                            self.cancel();
                        }
                    }
                }
            };

            for &i in &copies {
                if self.cancelled() {
                    break;
                }
                let src = PathBuf::from(&items[i].track.path);
                handle(i, Ok(src.as_path()), false, &mut res, &mut manifest);
            }
            for (i, r) in rx {
                match r {
                    Ok(path) => {
                        if !self.cancelled() {
                            handle(i, Ok(path.as_path()), true, &mut res, &mut manifest);
                        }
                        let _ = fs::remove_file(&path);
                    }
                    Err(e) => handle(i, Err(format!("{}: {e:#}", items[i].track.file)), true, &mut res, &mut manifest),
                }
            }
        });
        let _ = fs::remove_dir_all(&tmp_dir);

        // 3. folder.jpg in each album folder on the device.
        if plan.profile.folder_art > 0 && !self.cancelled() {
            let mut dirs: BTreeMap<String, String> = BTreeMap::new(); // device dir -> library album id
            for it in &plan.items {
                if let Some((d, _)) = it.dest.rsplit_once('/') {
                    if manifest.files.contains_key(&it.dest) {
                        dirs.entry(d.to_string()).or_insert_with(|| it.track.rel_dir.clone());
                    }
                }
            }
            let n = dirs.len();
            for (k, (dev_dir, album)) in dirs.iter().enumerate() {
                if self.cancelled() {
                    break;
                }
                let target = util::join_rel(&root, dev_dir).join("folder.jpg");
                let art_key = format!("{dev_dir}/folder.jpg");
                if target.exists() {
                    continue;
                }
                progress(emit, job, "Album art", k, n, dev_dir);
                let src = {
                    let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
                    lib.art_source(album, true)
                };
                if let Some(bytes) = src.and_then(|s| s.bytes()) {
                    if let Ok(jpg) = art::square_jpeg(&bytes, plan.profile.folder_art, 90) {
                        if util::write_atomic(&target, &jpg).is_ok() {
                            manifest.art.insert(art_key);
                            res.art_written += 1;
                        }
                    }
                }
            }
        }

        // 4. Playlists.
        let fmt = plan.profile.playlist_format.trim().to_lowercase();
        let mut written: BTreeSet<String> = BTreeSet::new();
        if plan.cfg.write_playlists && !fmt.is_empty() && !self.cancelled() {
            let pl_dir = plan.profile.playlist_dir.trim_matches(['/', '\\']).to_string();
            let nl = if plan.profile.playlist_backslash { "\r\n" } else { "\n" };
            for (name, idxs) in &plan.playlists {
                let fname = format!("{}.{fmt}", pathfmt::sanitize_component(name, 100));
                let rel = if pl_dir.is_empty() { fname } else { format!("{pl_dir}/{fname}") };
                let mut body = format!("#EXTM3U{nl}");
                for &i in idxs {
                    let it = &plan.items[i];
                    if !manifest.files.contains_key(&it.dest) {
                        continue;
                    }
                    let mut p = pathfmt::relative_path(&pl_dir, &it.dest);
                    if plan.profile.playlist_backslash {
                        p = p.replace('/', "\\");
                    }
                    let artist = if it.track.artist.is_empty() { it.track.display_artist() } else { it.track.artist.as_str() };
                    body.push_str(&format!("#EXTINF:{},{} - {}{nl}{p}{nl}", it.track.duration.round() as i64, artist, it.track.title));
                }
                if util::write_atomic(&util::join_rel(&root, &rel), body.as_bytes()).is_ok() {
                    written.insert(rel);
                    res.playlists += 1;
                }
            }
        }
        if !self.cancelled() {
            for old in manifest.playlists.difference(&written) {
                let _ = fs::remove_file(util::join_rel(&root, old));
            }
            manifest.playlists = written;
        }

        manifest.save(&root)?;
        res.cancelled = self.cancelled();
        res.seconds = t0.elapsed().as_secs_f64();
        if !res.cancelled {
            let k = key.to_string();
            let _ = self.update_settings(|s| {
                let e = s.devices.entry(k).or_default();
                e.last_sync = util::now_secs();
            });
        }
        progress(emit, job, "done", total, total, "");
        emit("devices-changed", serde_json::json!({}));
        Ok(res)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::{file, quiet, read, tree, Sandbox};

    /// A library of two albums and an export folder ("the player", Rockbox profile) to sync to.
    fn setup(name: &str) -> (Sandbox, String, PathBuf) {
        let sb = Sandbox::new(name);
        sb.index(vec![
            sb.song("A/First/01.flac", "Ann", "First", "One", 1, b"one"),
            sb.song("A/First/02.flac", "Ann", "First", "Two", 2, b"two"),
            sb.song("B/Second/01.flac", "Bob", "Second", "Three", 1, b"three"),
        ]);
        let player = sb.dir("player");
        let key = sb.core().add_folder_target("Player", &player.to_string_lossy(), "rockbox").unwrap();
        (sb, key, player)
    }

    fn select(sb: &Sandbox, key: &str, albums: &[&str], delete_removed: bool) {
        let mut cfg = sb.core().find_device(key).unwrap().config;
        cfg.selection.all = albums.is_empty();
        cfg.selection.albums = albums.iter().map(|a| a.to_string()).collect();
        cfg.delete_removed = delete_removed;
        sb.core().save_device(key, cfg).unwrap();
    }

    const ALL: [&str; 3] = ["Music/Ann/First/01 - One.flac", "Music/Ann/First/02 - Two.flac", "Music/Bob/Second/01 - Three.flac"];

    #[test]
    fn copies_everything_once_then_only_what_changed() {
        let (sb, key, player) = setup("sync-first");
        let p = sb.core().sync_preview(&key).unwrap();
        assert_eq!((p.tracks, p.to_copy, p.to_convert, p.unchanged, p.to_delete), (3, 3, 0, 0, 0));
        assert!(p.fits);
        let r = sb.core().sync_run(&key, &quiet()).unwrap();
        assert_eq!((r.copied, r.deleted, r.errors.len()), (3, 0, 0), "{:?}", r.errors);
        let mut want: Vec<String> = ALL.iter().map(|s| s.to_string()).collect();
        want.insert(0, MANIFEST.to_string());
        assert_eq!(tree(&player), want);
        assert_eq!(read(&player.join("Music/Bob/Second/01 - Three.flac")).unwrap(), b"three");

        // Nothing changed: nothing to copy.
        let p = sb.core().sync_preview(&key).unwrap();
        assert_eq!((p.to_copy, p.unchanged), (0, 3));
        assert_eq!(sb.core().sync_run(&key, &quiet()).unwrap().copied, 0);

        // One song changed in the library (retagged, say): only it is copied again.
        sb.index(vec![sb.song("A/First/02.flac", "Ann", "First", "Two", 2, b"two, retagged")]);
        let r = sb.core().sync_run(&key, &quiet()).unwrap();
        assert_eq!(r.copied, 1);
        assert_eq!(read(&player.join("Music/Ann/First/02 - Two.flac")).unwrap(), b"two, retagged");

        // Deleted from the player by hand: put back.
        fs::remove_file(player.join("Music/Ann/First/01 - One.flac")).unwrap();
        assert_eq!(sb.core().sync_run(&key, &quiet()).unwrap().copied, 1);
        assert!(player.join("Music/Ann/First/01 - One.flac").exists());
    }

    #[test]
    fn takes_over_the_list_under_its_old_name() {
        let (sb, key, player) = setup("sync-old-list");
        sb.core().sync_run(&key, &quiet()).unwrap();
        fs::rename(player.join(MANIFEST), player.join(OLD_MANIFEST)).unwrap();
        file(&player.join("Music/Ann/First/my notes.txt"), b"mine");

        // It still knows which songs are its own: nothing is copied again, and unselected ones can go.
        select(&sb, &key, &["B/Second"], true);
        let p = sb.core().sync_preview(&key).unwrap();
        assert_eq!((p.to_copy, p.unchanged, p.to_delete), (0, 1, 2));
        assert!(player.join(OLD_MANIFEST).exists(), "a preview changes nothing on the player");
        sb.core().sync_run(&key, &quiet()).unwrap();
        assert_eq!(tree(&player), [MANIFEST, "Music/Ann/First/my notes.txt", "Music/Bob/Second/01 - Three.flac"]);
    }

    #[test]
    fn removes_only_what_it_put_on_the_player() {
        let (sb, key, player) = setup("sync-remove");
        sb.core().sync_run(&key, &quiet()).unwrap();
        // The listener's own files on the player, one beside the synced songs.
        file(&player.join("Music/Ann/First/my notes.txt"), b"mine");
        file(&player.join("Podcasts/ep1.mp3"), b"podcast");
        file(&player.join("Music/Carl/Own Rip/01.mp3"), b"rip");

        // Unselecting Ann's album, without "Remove unselected": nothing goes, and it says so.
        select(&sb, &key, &["B/Second"], false);
        let p = sb.core().sync_preview(&key).unwrap();
        assert_eq!(p.to_delete, 0);
        assert!(p.warnings.iter().any(|w| w.contains("no longer selected")), "{:?}", p.warnings);
        sb.core().sync_run(&key, &quiet()).unwrap();
        assert!(player.join("Music/Ann/First/01 - One.flac").exists());

        // With it: Ann's two songs go; everything the listener put there stays, and so does the
        // folder their note is in.
        select(&sb, &key, &["B/Second"], true);
        assert_eq!(sb.core().sync_preview(&key).unwrap().to_delete, 2);
        let r = sb.core().sync_run(&key, &quiet()).unwrap();
        assert_eq!((r.deleted, r.copied), (2, 0));
        assert_eq!(
            tree(&player),
            [MANIFEST, "Music/Ann/First/my notes.txt", "Music/Bob/Second/01 - Three.flac", "Music/Carl/Own Rip/01.mp3", "Podcasts/ep1.mp3"]
        );

        // The library's copies are never touched by a sync.
        assert_eq!(read(&sb.music.join("A/First/01.flac")).unwrap(), b"one");
    }

    #[test]
    fn removed_albums_leave_no_empty_folders() {
        let (sb, key, player) = setup("sync-tidy");
        sb.core().sync_run(&key, &quiet()).unwrap();
        select(&sb, &key, &["A/First"], true);
        let r = sb.core().sync_run(&key, &quiet()).unwrap();
        assert_eq!(r.deleted, 1);
        assert!(!player.join("Music/Bob").exists(), "Bob's emptied folders are gone");
        assert!(player.join("Music").is_dir(), "the music folder itself stays");
    }

    #[test]
    fn a_sync_list_naming_files_outside_the_player_is_not_followed() {
        let (sb, key, player) = setup("sync-escape");
        sb.core().sync_run(&key, &quiet()).unwrap();
        // Files beside the player folder, and a sync list on the player that names them (written
        // by something else, or damaged).
        let outside = sb.base.join("precious.flac");
        file(&outside, b"keep me");
        let list = player.join(MANIFEST);
        let mut m: serde_json::Value = serde_json::from_slice(&fs::read(&list).unwrap()).unwrap();
        for k in ["../precious.flac", "Music/../../precious.flac"] {
            m["files"][k] = serde_json::json!({ "src": "x", "size": 1, "mtime": 1, "sig": "copy" });
        }
        fs::write(&list, serde_json::to_vec(&m).unwrap()).unwrap();

        let r = sb.core().sync_run(&key, &quiet()).unwrap();
        assert!(r.errors.is_empty(), "{:?}", r.errors);
        assert_eq!(read(&outside).unwrap(), b"keep me");
        // The bad entries are dropped from the list, and the real songs are all still there.
        let m: serde_json::Value = serde_json::from_slice(&fs::read(&list).unwrap()).unwrap();
        assert_eq!(m["files"].as_object().unwrap().len(), 3);
        for f in ALL {
            assert!(player.join(f).exists(), "{f}");
        }
    }

    #[test]
    fn nothing_selected_or_no_scan_stops_before_touching_the_player() {
        let sb = Sandbox::new("sync-empty");
        let player = sb.dir("player");
        file(&player.join("mine.mp3"), b"mine");
        let key = sb.core().add_folder_target("Player", &player.to_string_lossy(), "rockbox").unwrap();
        let e = sb.core().sync_run(&key, &quiet()).unwrap_err();
        assert!(format!("{e}").contains("scan your library"), "{e}");
        sb.index(vec![sb.song("A/First/01.flac", "Ann", "First", "One", 1, b"one")]);
        select(&sb, &key, &["No/Such Album"], true);
        let e = sb.core().sync_run(&key, &quiet()).unwrap_err();
        assert!(format!("{e}").contains("Nothing is selected"), "{e}");
        assert_eq!(tree(&player), ["mine.mp3"]);
    }
}
