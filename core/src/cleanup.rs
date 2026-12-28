//! Library health report: missing tags, missing art, duplicates, unorganized files.

use crate::library::Track;
use crate::{organize, util, Core};
use anyhow::Result;
use serde::Serialize;
use std::collections::BTreeMap;

#[derive(Serialize, Clone, Debug)]
pub struct TagProblem {
    pub path: String,
    pub album_id: String,
    pub missing: Vec<String>,
}

#[derive(Serialize, Clone, Debug)]
pub struct AlbumRef {
    pub id: String,
    pub artist: String,
    pub album: String,
}

#[derive(Serialize, Clone, Debug)]
pub struct DupTrack {
    pub path: String,
    pub album_id: String,
    pub codec: String,
    pub bitrate: u32,
    pub sample_rate: u32,
    pub bit_depth: u32,
    pub duration: f64,
    pub size: u64,
}

#[derive(Serialize, Clone, Debug)]
pub struct DupGroup {
    pub artist: String,
    pub title: String,
    pub tracks: Vec<DupTrack>,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct CleanupReport {
    pub tracks: usize,
    pub albums: usize,
    pub missing_tags: Vec<TagProblem>,
    pub missing_tags_total: usize,
    pub unreadable: Vec<String>,
    pub missing_art: Vec<AlbumRef>,
    pub missing_folder_jpg: usize,
    pub duplicates: Vec<DupGroup>,
    pub unorganized: usize,
}

fn missing_fields(t: &Track) -> Vec<String> {
    let mut m = Vec::new();
    if t.title.is_empty() {
        m.push("title".into());
    }
    if t.artist.is_empty() && t.album_artist.is_empty() {
        m.push("artist".into());
    }
    if t.album.is_empty() {
        m.push("album".into());
    }
    if t.track == 0 {
        m.push("track #".into());
    }
    m
}

/// Emit a duplicate group if the cluster spans more than one folder, then reset it.
fn flush(cluster: &mut Vec<&Track>, out: &mut Vec<DupGroup>) {
    let dirs: std::collections::HashSet<&str> = cluster.iter().map(|t| t.rel_dir.as_str()).collect();
    if cluster.len() > 1 && dirs.len() > 1 {
        out.push(DupGroup {
            artist: cluster[0].display_artist().to_string(),
            title: cluster[0].title.clone(),
            tracks: cluster
                .iter()
                .map(|t| DupTrack {
                    path: t.path.clone(),
                    album_id: if t.rel_dir.is_empty() { "/".into() } else { t.rel_dir.clone() },
                    codec: t.codec.clone(),
                    bitrate: t.bitrate,
                    sample_rate: t.sample_rate,
                    bit_depth: t.bit_depth,
                    duration: t.duration,
                    size: t.size,
                })
                .collect(),
        });
    }
    cluster.clear();
}

impl Core {
    pub fn cleanup_report(&self) -> Result<CleanupReport> {
        let pattern = self.settings().organize_pattern;
        // Songs whose copies are all to be kept (the Duplicates page) aren't brought up here either.
        let kept = if self.settings().plex.section_key.is_empty() { Default::default() } else { self.duplicates_kept_files().unwrap_or_default() };
        let lib = self.library.read().unwrap_or_else(|e| e.into_inner());
        let albums = lib.albums();
        let mut r = CleanupReport { tracks: lib.tracks.len(), albums: albums.len(), ..Default::default() };

        for t in &lib.tracks {
            if !t.error.is_empty() {
                if r.unreadable.len() < 300 {
                    r.unreadable.push(t.path.clone());
                }
                continue;
            }
            let m = missing_fields(t);
            if !m.is_empty() {
                r.missing_tags_total += 1;
                if r.missing_tags.len() < 500 {
                    r.missing_tags.push(TagProblem {
                        path: t.path.clone(),
                        album_id: if t.rel_dir.is_empty() { "/".into() } else { t.rel_dir.clone() },
                        missing: m,
                    });
                }
            }
        }
        for a in &albums {
            if !a.has_art {
                r.missing_art.push(AlbumRef { id: a.id.clone(), artist: a.artist.clone(), album: a.album.clone() });
            }
            if !a.has_folder_jpg {
                r.missing_folder_jpg += 1;
            }
        }
        // Same artist + title, similar length, in different folders.
        let mut groups: BTreeMap<(String, String), Vec<&Track>> = BTreeMap::new();
        for t in &lib.tracks {
            if t.title.is_empty() {
                continue;
            }
            let a = util::norm_key(t.display_artist());
            let ti = util::norm_key(&t.title);
            if a.is_empty() || ti.is_empty() {
                continue;
            }
            groups.entry((a, ti)).or_default().push(t);
        }
        for ts in groups.values() {
            if ts.len() < 2 {
                continue;
            }
            let mut sorted = ts.clone();
            sorted.sort_by(|a, b| a.duration.partial_cmp(&b.duration).unwrap_or(std::cmp::Ordering::Equal));
            // Split into clusters of tracks whose lengths are within 3 seconds.
            let mut cluster: Vec<&Track> = Vec::new();
            for t in sorted {
                if let Some(last) = cluster.last() {
                    if (t.duration - last.duration).abs() > 3.0 {
                        flush(&mut cluster, &mut r.duplicates);
                    }
                }
                cluster.push(t);
            }
            flush(&mut cluster, &mut r.duplicates);
            if r.duplicates.len() >= 400 {
                break;
            }
        }
        r.duplicates.retain(|g| !g.tracks.iter().all(|t| kept.contains(&util::path_key(&t.path))));
        r.unorganized = organize::plan(&lib, &pattern).len();
        Ok(r)
    }
}
