//! Shared helpers for tests of the code that moves, copies and deletes files: a throwaway folder
//! with a Plex Hub inside it, and music files to work on.

use crate::library::Track;
use crate::{util, Core};
use std::fs;
use std::path::{Path, PathBuf};

/// A folder of its own under the system's temp folder, removed when the test ends (pass or fail).
/// Inside: `music` (the library), `data` (Plex Hub's settings and index), and anything else a test
/// makes.
pub struct Sandbox {
    pub base: PathBuf,
    pub music: PathBuf,
    pub core: Option<Core>,
}

impl Sandbox {
    pub fn new(name: &str) -> Sandbox {
        let base = std::env::temp_dir().join(format!("plexhub-{name}-{}", util::new_id()));
        let music = base.join("music");
        fs::create_dir_all(&music).unwrap();
        let core = Core::open(base.join("data")).unwrap();
        core.update_settings(|s| s.library_path = music.to_string_lossy().into_owned()).unwrap();
        Sandbox { base, music, core: Some(core) }
    }

    pub fn core(&self) -> &Core {
        self.core.as_ref().unwrap()
    }

    /// A folder in the sandbox (made if needed).
    pub fn dir(&self, rel: &str) -> PathBuf {
        let d = util::join_rel(&self.base, rel);
        fs::create_dir_all(&d).unwrap();
        d
    }

    /// Puts tracks in the library index as a scan would have found them (the files are made with
    /// `file`), without reading tags.
    pub fn index(&self, tracks: Vec<Track>) {
        let mut lib = self.core().library.write().unwrap();
        lib.root = self.music.to_string_lossy().into_owned();
        lib.upsert_many(tracks);
    }

    /// A library song at `rel` ("Artist/Album/01.flac") holding `body`, with these tags, as the
    /// index would describe it.
    pub fn song(&self, rel: &str, artist: &str, album: &str, title: &str, track: u32, body: &[u8]) -> Track {
        let path = util::join_rel(&self.music, rel);
        file(&path, body);
        let (dir, name) = rel.rsplit_once('/').unwrap_or(("", rel));
        let md = fs::metadata(&path).unwrap();
        Track {
            path: path.to_string_lossy().into_owned(),
            rel_dir: dir.to_string(),
            file: name.to_string(),
            size: md.len(),
            mtime: util::mtime_secs(&md),
            codec: "flac".into(),
            lossless: true,
            sample_rate: 44_100,
            bit_depth: 16,
            duration: 180.0,
            title: title.into(),
            artist: artist.into(),
            album_artist: artist.into(),
            album: album.into(),
            track,
            ..Default::default()
        }
    }
}

impl Drop for Sandbox {
    fn drop(&mut self) {
        drop(self.core.take());
        let _ = fs::remove_dir_all(&self.base);
    }
}

/// Writes a file, making its folder.
pub fn file(path: &Path, body: &[u8]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, body).unwrap();
}

/// What a file holds, or None when it isn't there.
pub fn read(path: &Path) -> Option<Vec<u8>> {
    fs::read(path).ok()
}

/// A short, real WAV file (silence) with these tags written into it, as a purchase or CD rip
/// would arrive. Tags go through the app's own tag writer.
pub fn tagged_wav(path: &Path, artist: &str, album: &str, title: &str, track: u32) {
    let frames = 4410u32;
    let data_len = frames * 4;
    let mut b = Vec::new();
    b.extend_from_slice(b"RIFF");
    b.extend_from_slice(&(36 + data_len).to_le_bytes());
    b.extend_from_slice(b"WAVEfmt ");
    b.extend_from_slice(&16u32.to_le_bytes());
    b.extend_from_slice(&1u16.to_le_bytes()); // PCM
    b.extend_from_slice(&2u16.to_le_bytes()); // stereo
    b.extend_from_slice(&44_100u32.to_le_bytes());
    b.extend_from_slice(&(44_100u32 * 4).to_le_bytes());
    b.extend_from_slice(&4u16.to_le_bytes());
    b.extend_from_slice(&16u16.to_le_bytes());
    b.extend_from_slice(b"data");
    b.extend_from_slice(&data_len.to_le_bytes());
    b.resize(b.len() + data_len as usize, 0);
    file(path, &b);
    let edit = crate::tags::TagEdit {
        path: path.to_string_lossy().into_owned(),
        title: Some(title.into()),
        artist: Some(artist.into()),
        album_artist: Some(artist.into()),
        album: Some(album.into()),
        track: Some(track),
        ..Default::default()
    };
    crate::tags::write(&edit, None).unwrap();
}

/// Every file under `dir`, as '/'-separated paths relative to it, sorted.
pub fn tree(dir: &Path) -> Vec<String> {
    let mut v: Vec<String> = walkdir::WalkDir::new(dir)
        .into_iter()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_type().is_file())
        .map(|e| util::rel_string(dir, e.path()))
        .collect();
    v.sort();
    v
}

/// An event sink that ignores everything.
pub fn quiet() -> impl Fn(&str, serde_json::Value) + Send + Sync {
    |_: &str, _: serde_json::Value| {}
}
