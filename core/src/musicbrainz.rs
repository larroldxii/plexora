//! MusicBrainz release search + "apply this release to these files", with Cover Art Archive covers.

use crate::tags::{self, TagEdit};
use crate::{art, util, version, Core};
use anyhow::{bail, Context, Result};
use serde::Serialize;
use serde_json::Value;
use std::path::Path;
use std::time::{Duration, Instant};

#[derive(Serialize, Clone, Debug)]
pub struct MbRelease {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub date: String,
    pub country: String,
    pub tracks: u64,
    pub media: String,
    pub label: String,
    pub score: u64,
    /// The release group (all editions of the album), whose cover is a fallback.
    pub release_group: String,
}

fn credit(v: &Value) -> String {
    v.as_array()
        .map(|a| {
            a.iter()
                .map(|c| {
                    format!(
                        "{}{}",
                        c["name"].as_str().or_else(|| c["artist"]["name"].as_str()).unwrap_or(""),
                        c["joinphrase"].as_str().unwrap_or("")
                    )
                })
                .collect::<String>()
        })
        .unwrap_or_default()
}

fn quote(s: &str) -> String {
    format!("\"{}\"", s.replace('\\', "\\\\").replace('"', "\\\""))
}

impl Core {
    fn mb_get(&self, url: &str, query: &[(&str, String)]) -> Result<Value> {
        // MusicBrainz allows about one request per second.
        {
            let mut last = util::lock(&self.mb_gate);
            let wait = Duration::from_millis(1100).saturating_sub(last.elapsed());
            if !wait.is_zero() {
                std::thread::sleep(wait);
            }
            *last = Instant::now();
        }
        let contact = self.settings().mb_contact;
        let ua = if contact.trim().is_empty() {
            format!("Plexora/{}", version())
        } else {
            format!("Plexora/{} ( {} )", version(), contact.trim())
        };
        for attempt in 0..3 {
            let resp = self
                .http
                .get(url)
                .query(query)
                .header("User-Agent", ua.as_str())
                .header("Accept", "application/json")
                .send()
                .context("Couldn't reach MusicBrainz")?;
            if resp.status().as_u16() == 503 && attempt < 2 {
                std::thread::sleep(Duration::from_secs(2));
                continue;
            }
            return Ok(resp.error_for_status()?.json()?);
        }
        bail!("MusicBrainz is busy, try again in a minute")
    }

    pub fn mb_search(&self, artist: &str, album: &str) -> Result<Vec<MbRelease>> {
        let album = album.trim();
        let artist = artist.trim();
        if album.is_empty() && artist.is_empty() {
            bail!("Type an album and/or artist to search for.");
        }
        let mut q = Vec::new();
        if !album.is_empty() {
            q.push(format!("release:{}", quote(album)));
        }
        if !artist.is_empty() {
            q.push(format!("artist:{}", quote(artist)));
        }
        let v = self.mb_get(
            "https://musicbrainz.org/ws/2/release/",
            &[("query", q.join(" AND ")), ("fmt", "json".into()), ("limit", "20".into())],
        )?;
        let mut out = Vec::new();
        for r in v["releases"].as_array().cloned().unwrap_or_default() {
            let media: Vec<String> = r["media"]
                .as_array()
                .map(|m| {
                    m.iter()
                        .map(|x| {
                            let f = x["format"].as_str().unwrap_or("?");
                            let n = x["track-count"].as_u64().unwrap_or(0);
                            format!("{f} ({n})")
                        })
                        .collect()
                })
                .unwrap_or_default();
            out.push(MbRelease {
                id: r["id"].as_str().unwrap_or("").to_string(),
                title: r["title"].as_str().unwrap_or("").to_string(),
                artist: credit(&r["artist-credit"]),
                date: r["date"].as_str().unwrap_or("").to_string(),
                country: r["country"].as_str().unwrap_or("").to_string(),
                tracks: r["track-count"].as_u64().unwrap_or(0),
                media: media.join(" + "),
                label: r["label-info"][0]["label"]["name"].as_str().unwrap_or("").to_string(),
                score: r["score"].as_u64().unwrap_or(0),
                release_group: r["release-group"]["id"].as_str().unwrap_or("").to_string(),
            });
        }
        Ok(out)
    }

    /// Fetch the front cover for a release from the Cover Art Archive (None if there isn't one).
    pub fn mb_cover(&self, release_id: &str) -> Option<Vec<u8>> {
        self.caa_front("release", release_id).ok().flatten()
    }

    /// Front cover of a "release" or "release-group" from the Cover Art Archive, up to 1200 px.
    /// Ok(None) when it has no cover; Err when the archive couldn't be reached.
    pub fn caa_front(&self, kind: &str, id: &str) -> Result<Option<Vec<u8>>> {
        let resp = self
            .http
            .get(format!("https://coverartarchive.org/{kind}/{id}/front-1200"))
            .send()
            .context("Couldn't reach the Cover Art Archive")?;
        if matches!(resp.status().as_u16(), 400 | 404) {
            return Ok(None);
        }
        Ok(Some(resp.error_for_status()?.bytes()?.to_vec()))
    }

    /// The release group a release belongs to (empty if MusicBrainz doesn't say).
    pub fn mb_release_group(&self, release_id: &str) -> Result<String> {
        let v = self.mb_get(
            &format!("https://musicbrainz.org/ws/2/release/{release_id}"),
            &[("inc", "release-groups".into()), ("fmt", "json".into())],
        )?;
        Ok(v["release-group"]["id"].as_str().unwrap_or("").to_string())
    }

    /// Write titles, numbers, artists, year and MusicBrainz ids from a release onto files.
    /// Files are matched in disc/track/filename order. Returns how many files were updated.
    pub fn mb_apply(&self, paths: &[String], release_id: &str, with_cover: bool) -> Result<usize> {
        if paths.is_empty() {
            bail!("No files to tag.");
        }
        let rel = self.mb_get(
            &format!("https://musicbrainz.org/ws/2/release/{release_id}"),
            &[("inc", "recordings artist-credits".into()), ("fmt", "json".into())],
        )?;
        let album = rel["title"].as_str().unwrap_or("").to_string();
        let album_artist = credit(&rel["artist-credit"]);
        let year = rel["date"].as_str().unwrap_or("").get(0..4).and_then(|y| y.parse::<u32>().ok()).unwrap_or(0);
        let media = rel["media"].as_array().cloned().unwrap_or_default();
        let disc_total = media.len() as u32;

        struct MbTrack {
            disc: u32,
            pos: u32,
            total: u32,
            title: String,
            artist: String,
            recording: String,
        }
        let mut mb: Vec<MbTrack> = Vec::new();
        for (mi, m) in media.iter().enumerate() {
            let disc = m["position"].as_u64().map(|x| x as u32).unwrap_or(mi as u32 + 1);
            let tracks = m["tracks"].as_array().cloned().unwrap_or_default();
            let total = tracks.len() as u32;
            for (ti, t) in tracks.iter().enumerate() {
                let artist = credit(&t["artist-credit"]);
                mb.push(MbTrack {
                    disc,
                    pos: t["position"].as_u64().map(|x| x as u32).unwrap_or(ti as u32 + 1),
                    total,
                    title: t["title"].as_str().unwrap_or("").to_string(),
                    artist: if artist.is_empty() { album_artist.clone() } else { artist },
                    recording: t["recording"]["id"].as_str().unwrap_or("").to_string(),
                });
            }
        }
        if mb.is_empty() {
            bail!("That release has no track list on MusicBrainz.");
        }

        // Current order of the files.
        let mut files: Vec<(String, u32, u32, String)> = paths
            .iter()
            .map(|p| {
                let info = tags::read(Path::new(p)).unwrap_or_default();
                let name = Path::new(p).file_name().map(|n| n.to_string_lossy().to_lowercase()).unwrap_or_default();
                (p.clone(), info.disc.max(1), info.track, name)
            })
            .collect();
        files.sort_by(|a, b| (a.1, a.2, &a.3).cmp(&(b.1, b.2, &b.3)));
        let numbered = files.iter().all(|f| f.2 > 0);

        let mut pairs: Vec<(String, usize)> = Vec::new();
        if files.len() == mb.len() || !numbered {
            for (i, f) in files.iter().enumerate().take(mb.len()) {
                pairs.push((f.0.clone(), i));
            }
        } else {
            for f in &files {
                if let Some(i) = mb.iter().position(|t| t.disc == f.1 && t.pos == f.2) {
                    pairs.push((f.0.clone(), i));
                } else if disc_total == 1 {
                    if let Some(i) = mb.iter().position(|t| t.pos == f.2) {
                        pairs.push((f.0.clone(), i));
                    }
                }
            }
        }
        if pairs.is_empty() {
            bail!("Couldn't match these files to the release's tracks.");
        }

        let cover = if with_cover {
            self.mb_cover(release_id).and_then(|b| art::fit_jpeg(&b, 1000, 92).ok())
        } else {
            None
        };
        let mut n = 0;
        let mut errors = Vec::new();
        for (path, i) in &pairs {
            let t = &mb[*i];
            let edit = TagEdit {
                path: path.clone(),
                title: Some(t.title.clone()),
                artist: Some(t.artist.clone()),
                album_artist: Some(album_artist.clone()),
                album: Some(album.clone()),
                year: if year > 0 { Some(year) } else { None },
                track: Some(t.pos),
                track_total: Some(t.total),
                disc: Some(t.disc),
                disc_total: Some(disc_total),
                mb_album_id: Some(release_id.to_string()),
                mb_track_id: Some(t.recording.clone()),
                ..Default::default()
            };
            match tags::write(&edit, cover.as_deref()) {
                Ok(()) => n += 1,
                Err(e) => errors.push(format!("{path}: {e:#}")),
            }
        }
        self.refresh_paths(paths);
        if n == 0 && !errors.is_empty() {
            bail!("Tagging failed: {}", errors.join("; "));
        }
        Ok(n)
    }
}
