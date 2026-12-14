//! Rename/move library files so they follow the naming pattern (Artist/Album/NN - Title).

use crate::library::{Library, Track};
use crate::{pathfmt, progress, util, Core, Emit};
use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Move {
    pub from: String,
    pub to: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct OrganizeResult {
    pub moved: usize,
    pub extras_moved: usize,
    pub errors: Vec<String>,
}

/// Library-relative destination (with extension) for a track under `pattern`.
pub fn dest_for(t: &Track, pattern: &str, max_component: usize) -> String {
    let stem = t.stem();
    let parts = pathfmt::render(pattern, &t.fields(&stem), max_component);
    let ext = Path::new(&t.file).extension().map(|e| e.to_string_lossy().to_lowercase()).unwrap_or_default();
    let mut rel = parts.join("/");
    if !ext.is_empty() {
        rel.push('.');
        rel.push_str(&ext);
    }
    rel
}

/// Give each track a destination, adding " (2)" etc. when two files would collide.
pub fn plan(lib: &Library, pattern: &str) -> Vec<Move> {
    let root = lib.root_path();
    let mut taken: HashSet<String> = HashSet::new();
    let mut out = Vec::new();
    let mut tracks: Vec<&Track> = lib.tracks.iter().collect();
    tracks.sort_by(|a, b| a.path.cmp(&b.path));
    // Files that already sit at their destination claim it first.
    let mut dests: Vec<(usize, String)> = Vec::new();
    for (i, t) in tracks.iter().enumerate() {
        let rel = dest_for(t, pattern, 150);
        let full = util::join_rel(&root, &rel);
        if full.to_string_lossy() == t.path {
            taken.insert(util::path_key(&rel));
        } else {
            dests.push((i, rel));
        }
    }
    for (i, rel) in dests {
        let t = tracks[i];
        let mut candidate = rel.clone();
        let mut n = 2;
        while taken.contains(&util::path_key(&candidate)) {
            let (stem, ext) = match rel.rsplit_once('.') {
                Some((s, e)) => (s.to_string(), format!(".{e}")),
                None => (rel.clone(), String::new()),
            };
            candidate = format!("{stem} ({n}){ext}");
            n += 1;
        }
        taken.insert(util::path_key(&candidate));
        let full = util::join_rel(&root, &candidate);
        out.push(Move { from: t.path.clone(), to: full.to_string_lossy().into_owned() });
    }
    out
}

impl Core {
    pub fn organize_preview(&self) -> Result<Vec<Move>> {
        self.library_root()?;
        let pattern = self.settings().organize_pattern;
        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        Ok(plan(&lib, &pattern))
    }

    pub fn organize_apply(&self, moves: &[Move], emit: &Emit) -> Result<OrganizeResult> {
        let _job = self.begin_job("Organizing files")?;
        let root = self.library_root()?;
        let mut res = OrganizeResult::default();
        // source folder -> set of destination folders its audio went to
        let mut dir_moves: BTreeMap<PathBuf, BTreeSet<PathBuf>> = BTreeMap::new();
        let mut moved_paths: Vec<(String, String)> = Vec::new();
        for (i, m) in moves.iter().enumerate() {
            if self.cancelled() {
                res.errors.push("Cancelled".into());
                break;
            }
            progress(emit, "organize", "Moving files", i, moves.len(), &m.to);
            let from = PathBuf::from(&m.from);
            let to = PathBuf::from(&m.to);
            if !util::path_key(&m.to).starts_with(&util::path_key(&root.to_string_lossy())) {
                res.errors.push(format!("Refusing to move outside the library: {}", m.to));
                continue;
            }
            let case_only = util::path_key(&m.from) == util::path_key(&m.to);
            if to.exists() && !case_only {
                res.errors.push(format!("Already exists, skipped: {}", m.to));
                continue;
            }
            match util::move_file(&from, &to) {
                Ok(()) => {
                    res.moved += 1;
                    if let (Some(fd), Some(td)) = (from.parent(), to.parent()) {
                        dir_moves.entry(fd.to_path_buf()).or_default().insert(td.to_path_buf());
                    }
                    moved_paths.push((m.from.clone(), m.to.clone()));
                }
                Err(e) => res.errors.push(format!("{}: {e}", m.from)),
            }
        }
        // Bring covers, booklets, cue/log files along when a whole folder moved to one place.
        let mut touched: BTreeSet<PathBuf> = BTreeSet::new();
        for (src_dir, dests) in &dir_moves {
            touched.insert(src_dir.clone());
            touched.extend(dests.iter().cloned());
            let audio_left = fs::read_dir(src_dir)
                .map(|rd| rd.filter_map(|e| e.ok()).any(|e| util::is_audio(&e.path())))
                .unwrap_or(false);
            if dests.len() == 1 && !audio_left {
                let dest = dests.iter().next().cloned().unwrap_or_default();
                if let Ok(rd) = fs::read_dir(src_dir) {
                    for e in rd.filter_map(|e| e.ok()) {
                        let p = e.path();
                        let name = e.file_name().to_string_lossy().into_owned();
                        if !p.is_file() || util::junk_file(&name) {
                            continue;
                        }
                        let target = dest.join(&name);
                        if !target.exists() && util::move_file(&p, &target).is_ok() {
                            res.extras_moved += 1;
                        }
                    }
                }
            }
            util::remove_empty_dirs(src_dir, &root);
        }
        // Update the index in place (no full rescan needed).
        {
            let mut lib = self.library.write().unwrap_or_else(|e| e.into_inner());
            let map: HashMap<String, String> =
                moved_paths.iter().map(|(f, t)| (util::path_key(f), t.clone())).collect();
            for t in lib.tracks.iter_mut() {
                if let Some(new) = map.get(&util::path_key(&t.path)) {
                    let np = PathBuf::from(new);
                    t.path = new.clone();
                    t.file = np.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
                    t.rel_dir = np.parent().map(|d| util::rel_string(&root, d)).unwrap_or_default();
                }
            }
            for d in &touched {
                let rel = util::rel_string(&root, d);
                lib.refresh_dir_images(&rel);
            }
        }
        self.save_library()?;
        progress(emit, "organize", "done", moves.len(), moves.len(), "");
        emit("library-changed", serde_json::json!({}));
        if self.settings().plex.section_key.is_empty() {
            return Ok(res);
        }
        let _ = self.plex_scan(None);
        Ok(res)
    }
}
