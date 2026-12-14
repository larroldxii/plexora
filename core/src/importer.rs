//! Import folder: anything dropped here (purchases, CD rips) is checked, named by the
//! organize pattern, copied/moved onto the NAS, given folder.jpg, and Plex is told to scan.

use crate::library::Track;
use crate::{art, organize, progress, util, Core, Emit};
use anyhow::{bail, Result};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};
use walkdir::WalkDir;

#[derive(Serialize, Clone, Debug)]
pub struct ImportFile {
    pub path: String,
    pub name: String,
    pub title: String,
    pub artist: String,
    pub track: u32,
    pub disc: u32,
    pub codec: String,
    pub dest: String,
    pub exists: bool,
}

#[derive(Serialize, Clone, Debug)]
pub struct ImportGroup {
    pub dir: String,
    pub rel: String,
    pub artist: String,
    pub album: String,
    pub year: u32,
    pub files: Vec<ImportFile>,
    pub issues: Vec<String>,
    pub dest_dir: String,
    pub ready: bool,
    pub settled: bool,
    pub has_art: bool,
    pub duplicates: usize,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct ImportResult {
    pub albums: usize,
    pub files: usize,
    pub duplicates: usize,
    pub skipped: Vec<String>,
    pub errors: Vec<String>,
    pub plex_scanned: bool,
}

impl Core {
    fn import_root(&self) -> Result<PathBuf> {
        let s = self.settings();
        let p = s.import_path.trim();
        if p.is_empty() {
            bail!("Choose an import folder in Settings first.");
        }
        let p = PathBuf::from(p);
        if !p.is_dir() {
            fs::create_dir_all(&p)?;
        }
        Ok(p)
    }

    /// Look at what's waiting in the import folder.
    pub fn import_scan(&self) -> Result<Vec<ImportGroup>> {
        let import_root = self.import_root()?;
        let lib_root = self.library_root()?;
        let pattern = self.settings().organize_pattern;

        let mut by_dir: BTreeMap<PathBuf, Vec<(PathBuf, u64, u64)>> = BTreeMap::new();
        for e in WalkDir::new(&import_root)
            .into_iter()
            .filter_entry(|e| e.depth() == 0 || !util::skip_name(e.file_name()))
            .filter_map(|e| e.ok())
        {
            let p = e.path();
            if e.file_type().is_file() && util::is_audio(p) {
                if let Ok(md) = e.metadata() {
                    let dir = p.parent().unwrap_or(import_root.as_path()).to_path_buf();
                    by_dir.entry(dir).or_default().push((p.to_path_buf(), md.len(), util::mtime_secs(&md)));
                }
            }
        }

        let now = util::now_secs();
        let mut seen = util::lock(&self.import_seen);
        let prev = std::mem::take(&mut *seen);
        let mut groups = Vec::new();
        for (dir, files) in by_dir {
            let mut tracks: Vec<Track> = files
                .iter()
                .map(|(p, size, mtime)| Track::from_file(p, util::rel_string(&import_root, &dir), *size, *mtime))
                .collect();
            crate::library::sort_tracks(&mut tracks);
            // "Settled" = sizes unchanged since the last check, or untouched for a minute.
            let settled = files.iter().all(|(p, size, mtime)| {
                let k = p.to_string_lossy().into_owned();
                match prev.get(&k) {
                    Some(old) => old == size,
                    None => now.saturating_sub(*mtime) > 60,
                }
            });
            for (p, size, _) in &files {
                seen.insert(p.to_string_lossy().into_owned(), *size);
            }
            let mut issues = Vec::new();
            let no_title = tracks.iter().filter(|t| t.title.is_empty()).count();
            let no_artist = tracks.iter().filter(|t| t.artist.is_empty() && t.album_artist.is_empty()).count();
            let no_album = tracks.iter().filter(|t| t.album.is_empty()).count();
            let no_num = tracks.iter().filter(|t| t.track == 0).count();
            let unreadable = tracks.iter().filter(|t| !t.error.is_empty()).count();
            if unreadable > 0 {
                issues.push(format!("{unreadable} file(s) can't be read"));
            }
            if no_artist > 0 {
                issues.push(format!("{no_artist} missing artist"));
            }
            if no_album > 0 {
                issues.push(format!("{no_album} missing album"));
            }
            if no_title > 0 {
                issues.push(format!("{no_title} missing title"));
            }
            let blocking = !issues.is_empty();
            if no_num > 0 && tracks.len() > 1 {
                issues.push(format!("{no_num} missing track number"));
            }
            let mut ifiles = Vec::new();
            let mut dest_dirs: BTreeSet<String> = BTreeSet::new();
            let mut dups = 0;
            for t in &tracks {
                let rel = organize::dest_for(t, &pattern, 150);
                let dest = util::join_rel(&lib_root, &rel);
                let exists = dest.exists();
                if exists {
                    dups += 1;
                }
                if let Some(d) = dest.parent() {
                    dest_dirs.insert(d.to_string_lossy().into_owned());
                }
                ifiles.push(ImportFile {
                    path: t.path.clone(),
                    name: t.file.clone(),
                    title: t.title.clone(),
                    artist: t.artist.clone(),
                    track: t.track,
                    disc: t.disc,
                    codec: t.codec.clone(),
                    dest: dest.to_string_lossy().into_owned(),
                    exists,
                });
            }
            if dups > 0 {
                issues.push(format!("{dups} already in your library"));
            }
            let first = tracks.first();
            let has_art = tracks.iter().any(|t| t.has_art) || find_image(&dir).is_some();
            groups.push(ImportGroup {
                rel: util::rel_string(&import_root, &dir),
                dir: dir.to_string_lossy().into_owned(),
                artist: first.map(|t| t.display_artist().to_string()).unwrap_or_default(),
                album: first.map(|t| t.album.clone()).unwrap_or_default(),
                year: first.map(|t| t.year).unwrap_or(0),
                dest_dir: dest_dirs.into_iter().next().unwrap_or_default(),
                ready: !blocking && dups < tracks.len(),
                settled,
                has_art,
                duplicates: dups,
                files: ifiles,
                issues,
            });
        }
        Ok(groups)
    }

    /// Import the given folders (empty = everything that's ready and finished copying).
    pub fn import_run(&self, dirs: &[String], emit: &Emit) -> Result<ImportResult> {
        let groups = self.import_scan()?;
        let _job = self.begin_job("Import")?;
        let s = self.settings();
        let import_root = self.import_root()?;
        let lib_root = self.library_root()?;
        let wanted: BTreeSet<String> = dirs.iter().map(|d| util::path_key(d)).collect();
        let todo: Vec<&ImportGroup> = groups
            .iter()
            .filter(|g| if wanted.is_empty() { g.ready && g.settled } else { wanted.contains(&util::path_key(&g.dir)) })
            .collect();
        let mut res = ImportResult::default();
        let total_files: usize = todo.iter().map(|g| g.files.len()).sum();
        let mut done_files = 0;
        let mut new_paths: Vec<String> = Vec::new();
        let mut dest_dirs: BTreeSet<String> = BTreeSet::new();

        for g in todo {
            if self.cancelled() {
                res.errors.push("Cancelled".into());
                break;
            }
            if !g.ready {
                res.skipped.push(format!("{} — {}", g.rel, g.issues.join(", ")));
                continue;
            }
            let mut copied: Vec<PathBuf> = Vec::new();
            let mut failed = false;
            for f in &g.files {
                done_files += 1;
                progress(emit, "import", "Copying to library", done_files, total_files, &f.name);
                if f.exists {
                    res.duplicates += 1;
                    continue;
                }
                let dest = PathBuf::from(&f.dest);
                match util::copy_atomic(Path::new(&f.path), &dest) {
                    Ok(_) => {
                        copied.push(PathBuf::from(&f.path));
                        new_paths.push(f.dest.clone());
                        res.files += 1;
                    }
                    Err(e) => {
                        failed = true;
                        res.errors.push(format!("{}: {e}", f.name));
                    }
                }
            }
            let src_dir = PathBuf::from(&g.dir);
            let dest_dir = PathBuf::from(&g.dest_dir);
            // Covers, booklets, logs, cue sheets.
            let mut extras: Vec<PathBuf> = Vec::new();
            if let Ok(rd) = fs::read_dir(&src_dir) {
                for e in rd.filter_map(|e| e.ok()) {
                    let p = e.path();
                    let name = e.file_name().to_string_lossy().into_owned();
                    if !p.is_file() || util::is_audio(&p) || util::junk_file(&name) || name.starts_with('.') {
                        continue;
                    }
                    let target = dest_dir.join(&name);
                    if target.exists() || util::copy_atomic(&p, &target).is_ok() {
                        extras.push(p);
                    }
                }
            }
            if s.folder_art_on_import && !dest_dir.join("folder.jpg").exists() {
                let bytes = g
                    .files
                    .iter()
                    .find_map(|f| crate::tags::first_picture(Path::new(&f.path)))
                    .or_else(|| find_image(&src_dir).and_then(|p| fs::read(p).ok()));
                if let Some(b) = bytes {
                    if let Ok(jpg) = art::square_jpeg(&b, s.folder_art_size.clamp(100, 1500), 90) {
                        let _ = util::write_atomic(&dest_dir.join("folder.jpg"), &jpg);
                    }
                }
            }
            if !failed {
                res.albums += 1;
            }
            if s.import_mode != "copy" && !failed {
                for p in copied.iter().chain(extras.iter()) {
                    let _ = fs::remove_file(p);
                }
                util::remove_empty_dirs(&src_dir, &import_root);
            }
            dest_dirs.insert(g.dest_dir.clone());
        }

        // Add the new files to the library index.
        let fresh: Vec<Track> = new_paths
            .iter()
            .filter_map(|p| {
                let path = PathBuf::from(p);
                let rel = path.parent().map(|d| util::rel_string(&lib_root, d)).unwrap_or_default();
                Track::load(&path, rel)
            })
            .collect();
        {
            let mut lib = self.library.write().unwrap_or_else(|e| e.into_inner());
            if lib.root.is_empty() {
                lib.root = lib_root.to_string_lossy().into_owned();
            }
            lib.upsert_many(fresh);
            for d in &dest_dirs {
                let rel = util::rel_string(&lib_root, Path::new(d));
                lib.refresh_dir_images(&rel);
            }
        }
        self.save_library()?;

        if s.scan_plex_after_import && !s.plex.section_key.is_empty() && res.files > 0 {
            let mut ok = true;
            for d in &dest_dirs {
                if self.plex_scan(Some(d)).is_err() {
                    ok = false;
                } else {
                    // Plex will take the small folder.jpg as the cover: send it the sharp one once
                    // the album is in.
                    util::lock(&self.plex_cover_wait).push((d.clone(), std::time::Instant::now()));
                }
            }
            res.plex_scanned = ok;
        }
        progress(emit, "import", "done", total_files, total_files, "");
        emit("library-changed", serde_json::json!({}));
        emit("import-finished", serde_json::to_value(&res).unwrap_or_default());
        Ok(res)
    }

    /// Called every few seconds by the app when auto-import is on.
    pub fn auto_import_tick(&self, emit: &Emit) -> Result<Option<ImportResult>> {
        let s = self.settings();
        if !s.auto_import || s.import_path.trim().is_empty() || self.current_job().is_some() {
            return Ok(None);
        }
        let groups = self.import_scan()?;
        if !groups.iter().any(|g| g.ready && g.settled) {
            return Ok(None);
        }
        self.import_run(&[], emit).map(Some)
    }
}

fn find_image(dir: &Path) -> Option<PathBuf> {
    let names: Vec<String> = fs::read_dir(dir)
        .ok()?
        .filter_map(|e| e.ok())
        .filter(|e| e.path().is_file() && util::is_image(&e.path()))
        .map(|e| e.file_name().to_string_lossy().into_owned())
        .collect();
    util::pick_cover(&names).map(|n| dir.join(n))
}
