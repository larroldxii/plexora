//! Playlists out of Plex Hub: a Plex playlist's songs with what other services need to find them
//! (title, artist, album, length, and the ISRC when the file has one), saved as a CSV file that
//! playlist-transfer tools such as TuneMyMusic and Soundiiz can import into Spotify, Deezer,
//! Apple Music and others. Also the starting point for copying straight to Spotify (spotify.rs).

use crate::{progress, tags, util, Core, Emit};
use anyhow::{bail, Result};
use rayon::prelude::*;
use serde::Serialize;
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};

#[derive(Serialize, Clone, Debug, Default)]
pub struct ExportTrack {
    pub title: String,
    pub artist: String,
    pub album: String,
    /// Seconds.
    pub duration: u64,
    /// The recording's industry ID from the file's tags (empty when it has none or isn't in the
    /// library). Lets other services find the exact recording.
    pub isrc: String,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct CsvExportResult {
    pub tracks: usize,
    pub with_isrc: usize,
    pub path: String,
}

fn csv_field(s: &str) -> String {
    if s.contains([',', '"', '\n', '\r']) {
        format!("\"{}\"", s.replace('"', "\"\""))
    } else {
        s.to_string()
    }
}

/// The CSV text: one row per song, with headings transfer tools recognise.
pub fn to_csv(playlist: &str, tracks: &[ExportTrack]) -> String {
    let mut out = String::from("Track name,Artist name,Album,Playlist name,ISRC,Duration\r\n");
    for t in tracks {
        let length = format!("{}:{:02}", t.duration / 60, t.duration % 60);
        let row: Vec<String> = [t.title.as_str(), &t.artist, &t.album, playlist, &t.isrc, &length].iter().map(|f| csv_field(f)).collect();
        out.push_str(&row.join(","));
        out.push_str("\r\n");
    }
    out
}

impl Core {
    /// A Plex playlist's songs for exporting, with ISRCs read from the files in the library.
    /// `job` names the progress events.
    pub fn playlist_export_tracks(&self, key: &str, job: &str, emit: &Emit) -> Result<Vec<ExportTrack>> {
        progress(emit, job, "Loading the playlist from Plex", 0, 0, "");
        let tracks = self.plex_playlist_tracks(key)?;
        if tracks.is_empty() {
            bail!("That playlist is empty.");
        }
        let total = tracks.len();
        let done = AtomicUsize::new(0);
        let isrcs: Vec<String> = tracks
            .par_iter()
            .map(|t| {
                let n = done.fetch_add(1, Ordering::Relaxed) + 1;
                if n % 20 == 0 || n == total {
                    progress(emit, job, "Reading song IDs from your files", n, total, &t.title);
                }
                if t.in_library && !t.local_path.is_empty() {
                    tags::read_isrc(Path::new(&t.local_path)).unwrap_or_default()
                } else {
                    String::new()
                }
            })
            .collect();
        Ok(tracks
            .into_iter()
            .zip(isrcs)
            .map(|(t, isrc)| ExportTrack { title: t.title, artist: t.artist, album: t.album, duration: t.duration, isrc })
            .collect())
    }

    /// Save a Plex playlist as a CSV file at `path`.
    pub fn playlist_export_csv(&self, key: &str, name: &str, path: &str, emit: &Emit) -> Result<CsvExportResult> {
        let _job = self.begin_job("Exporting a playlist")?;
        let tracks = self.playlist_export_tracks(key, "export", emit)?;
        util::write_atomic(Path::new(path), to_csv(name, &tracks).as_bytes())?;
        progress(emit, "export", "done", tracks.len(), tracks.len(), "");
        Ok(CsvExportResult {
            tracks: tracks.len(),
            with_isrc: tracks.iter().filter(|t| !t.isrc.is_empty()).count(),
            path: path.to_string(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn csv_quotes_only_what_needs_it() {
        let t = ExportTrack { title: "Hello, \"World\"".into(), artist: "A & B".into(), album: "X".into(), duration: 125, isrc: "USRC17607839".into() };
        let csv = to_csv("My list", &[t]);
        let mut lines = csv.lines();
        assert_eq!(lines.next(), Some("Track name,Artist name,Album,Playlist name,ISRC,Duration"));
        assert_eq!(lines.next(), Some("\"Hello, \"\"World\"\"\",A & B,X,My list,USRC17607839,2:05"));
    }
}
