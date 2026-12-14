//! Device profiles: what each kind of player can play, where music goes on it,
//! and how files are named and converted.

use crate::codec;
use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Profile {
    pub id: String,
    pub name: String,
    pub notes: String,
    /// Codecs played natively: mp3, aac, alac, flac, vorbis, opus, wav, aiff, wma
    pub formats: Vec<String>,
    /// Codec used when a file must be converted.
    pub target: String,
    pub quality: String,
    pub max_sample_rate: u32,
    pub max_bit_depth: u32,
    /// Convert lossless files to the target even when the device can play them (saves space).
    pub convert_lossless: bool,
    /// Folder on the device that holds music, relative to its root.
    pub music_dir: String,
    /// Naming template inside music_dir (no extension).
    pub layout: String,
    /// Write folder.jpg of this size into each album folder (0 = don't).
    pub folder_art: u32,
    /// Max embedded cover size in converted files (0 = none).
    pub embed_art: u32,
    pub id3v23: bool,
    /// "", "m3u8" or "m3u"
    pub playlist_format: String,
    pub playlist_dir: String,
    pub playlist_backslash: bool,
    /// Max characters per file/folder name.
    pub max_component: u32,
    pub builtin: bool,
}

impl Default for Profile {
    fn default() -> Self {
        Profile {
            id: "custom".into(),
            name: "Custom".into(),
            notes: String::new(),
            formats: vec!["mp3".into()],
            target: "mp3".into(),
            quality: "320".into(),
            max_sample_rate: 48_000,
            max_bit_depth: 16,
            convert_lossless: false,
            music_dir: "Music".into(),
            layout: "{albumartist}/{album}/{disc-}{track:02} - {title}".into(),
            folder_art: 0,
            embed_art: 300,
            id3v23: true,
            playlist_format: "m3u".into(),
            playlist_dir: "Playlists".into(),
            playlist_backslash: true,
            max_component: 100,
            builtin: false,
        }
    }
}

impl Profile {
    pub fn rules(&self) -> codec::Rules<'_> {
        codec::Rules {
            formats: &self.formats,
            target: &self.target,
            quality: &self.quality,
            max_sample_rate: self.max_sample_rate,
            max_bit_depth: self.max_bit_depth,
            convert_lossless: self.convert_lossless,
            embed_art: self.embed_art,
            id3v23: self.id3v23,
        }
    }
}

fn v(xs: &[&str]) -> Vec<String> {
    xs.iter().map(|s| s.to_string()).collect()
}

pub fn builtin() -> Vec<Profile> {
    let base = Profile { builtin: true, ..Default::default() };
    vec![
        Profile {
            id: "rockbox".into(),
            name: "Rockbox (iPod, Sansa, etc.)".into(),
            notes: "Plays FLAC natively. Writes folder.jpg (500×500) for album art and .m3u8 playlists.".into(),
            formats: v(&["mp3", "aac", "alac", "flac", "vorbis", "opus", "wav", "aiff", "wma", "wavpack", "ape"]),
            target: "mp3".into(),
            quality: "v0".into(),
            max_sample_rate: 0,
            max_bit_depth: 0,
            music_dir: "Music".into(),
            folder_art: 500,
            embed_art: 0,
            playlist_format: "m3u8".into(),
            playlist_dir: "Playlists".into(),
            playlist_backslash: false,
            max_component: 120,
            ..base.clone()
        },
        Profile {
            id: "rockbox-lossy".into(),
            name: "Rockbox – space saver (MP3 V0)".into(),
            notes: "Same as Rockbox but converts lossless files to MP3 V0 so more fits.".into(),
            formats: v(&["mp3", "aac", "alac", "flac", "vorbis", "opus", "wav", "aiff", "wma"]),
            target: "mp3".into(),
            quality: "v0".into(),
            max_sample_rate: 0,
            max_bit_depth: 0,
            convert_lossless: true,
            music_dir: "Music".into(),
            folder_art: 500,
            embed_art: 500,
            playlist_format: "m3u8".into(),
            playlist_dir: "Playlists".into(),
            playlist_backslash: false,
            max_component: 120,
            ..base.clone()
        },
        Profile {
            id: "psp".into(),
            name: "Sony PSP".into(),
            notes: "MP3/AAC only, one folder level inside MUSIC. Album art embedded at 300×300.".into(),
            formats: v(&["mp3", "aac"]),
            target: "mp3".into(),
            quality: "320".into(),
            max_sample_rate: 48_000,
            max_bit_depth: 16,
            music_dir: "MUSIC".into(),
            layout: "{albumartist} - {album}/{disc-}{track:02} {title}".into(),
            folder_art: 0,
            embed_art: 300,
            playlist_format: String::new(),
            max_component: 64,
            ..base.clone()
        },
        Profile {
            id: "walkman-flac".into(),
            name: "Sony Walkman (FLAC models: NW-A, NW-ZX, newer NW-E)".into(),
            notes: "Plays FLAC/ALAC up to hi-res. Set the Walkman's USB mode to Mass Storage (MSC).".into(),
            formats: v(&["mp3", "aac", "alac", "flac", "wav", "aiff"]),
            target: "aac".into(),
            quality: "256".into(),
            max_sample_rate: 192_000,
            max_bit_depth: 24,
            music_dir: "MUSIC".into(),
            layout: "{albumartist}/{album}/{disc-}{track:02} {title}".into(),
            folder_art: 0,
            embed_art: 600,
            playlist_format: "m3u".into(),
            playlist_dir: "MUSIC".into(),
            playlist_backslash: true,
            ..base.clone()
        },
        Profile {
            id: "walkman-mp3".into(),
            name: "Sony Walkman (MP3/AAC models: NWZ-E/B/S)".into(),
            notes: "Converts FLAC to MP3 320. Set USB mode to Mass Storage (MSC) if the player offers it.".into(),
            formats: v(&["mp3", "aac", "wma"]),
            target: "mp3".into(),
            quality: "320".into(),
            max_sample_rate: 48_000,
            max_bit_depth: 16,
            music_dir: "MUSIC".into(),
            layout: "{albumartist}/{album}/{disc-}{track:02} {title}".into(),
            embed_art: 500,
            playlist_format: "m3u".into(),
            playlist_dir: "MUSIC".into(),
            playlist_backslash: true,
            ..base.clone()
        },
        Profile {
            id: "generic-mp3".into(),
            name: "Generic MP3 player".into(),
            notes: "Everything becomes MP3 320 with ID3v2.3 tags and small embedded art — works on almost anything.".into(),
            formats: v(&["mp3"]),
            target: "mp3".into(),
            quality: "320".into(),
            max_sample_rate: 48_000,
            max_bit_depth: 16,
            music_dir: "Music".into(),
            embed_art: 300,
            playlist_format: "m3u".into(),
            playlist_dir: "Music".into(),
            playlist_backslash: true,
            max_component: 64,
            ..base.clone()
        },
        Profile {
            id: "generic-lossless".into(),
            name: "Generic FLAC player / DAP".into(),
            notes: "Copies FLAC, MP3, AAC and Ogg as-is; hi-res files are kept.".into(),
            formats: v(&["mp3", "aac", "alac", "flac", "vorbis", "opus", "wav"]),
            target: "flac".into(),
            quality: "v0".into(),
            max_sample_rate: 0,
            max_bit_depth: 0,
            music_dir: "Music".into(),
            folder_art: 500,
            embed_art: 600,
            playlist_format: "m3u8".into(),
            playlist_dir: "Playlists".into(),
            playlist_backslash: false,
            max_component: 120,
            ..base.clone()
        },
        Profile {
            id: "zune-export".into(),
            name: "Zune (export folder for the Zune software)".into(),
            notes: "Zunes only sync through Microsoft's Zune software. Point the Zune software at this export folder and it syncs from there.".into(),
            formats: v(&["mp3", "aac", "wma"]),
            target: "mp3".into(),
            quality: "320".into(),
            max_sample_rate: 48_000,
            max_bit_depth: 16,
            music_dir: String::new(),
            embed_art: 500,
            playlist_format: String::new(),
            ..base.clone()
        },
        Profile {
            id: "itunes-export".into(),
            name: "Stock iPod / iTunes (export folder)".into(),
            notes: "Apple's iPod firmware needs iTunes/Apple Devices to build its database. Add this export folder to iTunes. FLAC becomes ALAC (make a custom copy with AAC 256 to save space).".into(),
            formats: v(&["mp3", "aac", "alac"]),
            target: "alac".into(),
            quality: "256".into(),
            max_sample_rate: 48_000,
            max_bit_depth: 16,
            music_dir: String::new(),
            embed_art: 600,
            playlist_format: String::new(),
            ..base
        },
    ]
}
