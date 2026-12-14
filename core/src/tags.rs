//! Reading and writing tags + embedded cover art with lofty (pure Rust).

use crate::codec;
use anyhow::{anyhow, Result};
use lofty::config::WriteOptions;
use lofty::file::FileType;
use lofty::picture::{Picture, PictureType};
use lofty::prelude::*;
use lofty::probe::Probe;
use lofty::tag::{ItemKey, Tag};
use serde::{Deserialize, Serialize};
use std::io::Cursor;
use std::path::Path;

#[derive(Debug, Clone, Default)]
pub struct TagInfo {
    pub codec: String,
    pub sample_rate: u32,
    pub bit_depth: u32,
    pub bitrate: u32,
    pub duration: f64,
    pub title: String,
    pub artist: String,
    pub album_artist: String,
    pub album: String,
    pub genre: String,
    pub year: u32,
    pub track: u32,
    pub track_total: u32,
    pub disc: u32,
    pub disc_total: u32,
    pub has_art: bool,
    pub mb_album_id: String,
}

/// A tag change. `None` = leave alone, `Some("")` / `Some(0)` = clear, otherwise set.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct TagEdit {
    pub path: String,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album_artist: Option<String>,
    pub album: Option<String>,
    pub genre: Option<String>,
    pub year: Option<u32>,
    pub track: Option<u32>,
    pub track_total: Option<u32>,
    pub disc: Option<u32>,
    pub disc_total: Option<u32>,
    pub mb_album_id: Option<String>,
    pub mb_track_id: Option<String>,
}

fn codec_of(ft: FileType, path: &Path, bit_depth: u32) -> String {
    match ft {
        FileType::Flac => "flac".into(),
        FileType::Mpeg => "mp3".into(),
        FileType::Mp4 => {
            if bit_depth > 0 {
                "alac".into()
            } else {
                "aac".into()
            }
        }
        FileType::Aac => "aac".into(),
        FileType::Vorbis => "vorbis".into(),
        FileType::Opus => "opus".into(),
        FileType::Wav => "wav".into(),
        FileType::Aiff => "aiff".into(),
        FileType::Ape => "ape".into(),
        FileType::WavPack => "wavpack".into(),
        _ => codec::codec_from_ext(&crate::util::ext_lower(path)),
    }
}

fn year_from(s: &str) -> u32 {
    let digits: String = s.chars().take_while(|c| c.is_ascii_digit()).take(4).collect();
    if digits.len() == 4 {
        digits.parse().unwrap_or(0)
    } else {
        0
    }
}

fn text(tag: &Tag, key: ItemKey) -> String {
    tag.get_string(&key).unwrap_or("").trim().to_string()
}

pub fn read(path: &Path) -> Result<TagInfo> {
    let tf = Probe::open(path)?.guess_file_type()?.read()?;
    let props = tf.properties();
    let mut r = TagInfo {
        sample_rate: props.sample_rate().unwrap_or(0),
        bit_depth: props.bit_depth().map(u32::from).unwrap_or(0),
        bitrate: props.audio_bitrate().unwrap_or(0),
        duration: props.duration().as_secs_f64(),
        ..Default::default()
    };
    r.codec = codec_of(tf.file_type(), path, r.bit_depth);
    if !codec::is_lossless(&r.codec) {
        r.bit_depth = 0;
    }
    if let Some(tag) = tf.primary_tag().or_else(|| tf.first_tag()) {
        r.title = tag.title().map(|s| s.trim().to_string()).unwrap_or_default();
        r.artist = tag.artist().map(|s| s.trim().to_string()).unwrap_or_default();
        r.album = tag.album().map(|s| s.trim().to_string()).unwrap_or_default();
        r.genre = tag.genre().map(|s| s.trim().to_string()).unwrap_or_default();
        r.album_artist = text(tag, ItemKey::AlbumArtist);
        r.track = tag.track().unwrap_or(0);
        r.track_total = tag.track_total().unwrap_or(0);
        r.disc = tag.disk().unwrap_or(0);
        r.disc_total = tag.disk_total().unwrap_or(0);
        r.year = year_from(&text(tag, ItemKey::RecordingDate));
        if r.year == 0 {
            r.year = year_from(&text(tag, ItemKey::Year));
        }
        r.mb_album_id = text(tag, ItemKey::MusicBrainzReleaseId);
        r.has_art = !tag.pictures().is_empty();
    }
    Ok(r)
}

/// The ISRC (the recording's industry-wide ID) in a file's tags, if it has a valid one.
pub fn read_isrc(path: &Path) -> Option<String> {
    let tf = Probe::open(path).ok()?.guess_file_type().ok()?.read().ok()?;
    let tag = tf.primary_tag().or_else(|| tf.first_tag())?;
    let v = text(tag, ItemKey::Isrc).replace(['-', ' '], "").to_ascii_uppercase();
    (v.len() == 12 && v.chars().all(|c| c.is_ascii_alphanumeric())).then_some(v)
}

/// Front cover (or first picture) embedded in a file.
pub fn first_picture(path: &Path) -> Option<Vec<u8>> {
    let tf = Probe::open(path).ok()?.guess_file_type().ok()?.read().ok()?;
    let tag = tf.primary_tag().or_else(|| tf.first_tag())?;
    let pics = tag.pictures();
    let pic = pics
        .iter()
        .find(|p| p.pic_type() == PictureType::CoverFront)
        .or_else(|| pics.first())?;
    Some(pic.data().to_vec())
}

fn set_text(tag: &mut Tag, key: ItemKey, value: &Option<String>) {
    if let Some(v) = value {
        let v = v.trim();
        tag.remove_key(&key);
        if !v.is_empty() {
            tag.insert_text(key, v.to_string());
        }
    }
}

/// Apply an edit (and optionally a new front cover, as JPEG/PNG bytes) to a file.
pub fn write(edit: &TagEdit, cover: Option<&[u8]>) -> Result<()> {
    let path = Path::new(&edit.path);
    let mut tf = Probe::open(path)?.guess_file_type()?.read()?;
    if tf.primary_tag().is_none() {
        let tt = tf.primary_tag_type();
        let _ = tf.insert_tag(Tag::new(tt));
    }
    let tag = tf.primary_tag_mut().ok_or_else(|| anyhow!("This file type can't hold tags"))?;

    set_text(tag, ItemKey::TrackTitle, &edit.title);
    set_text(tag, ItemKey::TrackArtist, &edit.artist);
    set_text(tag, ItemKey::AlbumArtist, &edit.album_artist);
    set_text(tag, ItemKey::AlbumTitle, &edit.album);
    set_text(tag, ItemKey::Genre, &edit.genre);
    set_text(tag, ItemKey::MusicBrainzReleaseId, &edit.mb_album_id);
    set_text(tag, ItemKey::MusicBrainzRecordingId, &edit.mb_track_id);
    if let Some(y) = edit.year {
        tag.remove_key(&ItemKey::Year);
        tag.remove_key(&ItemKey::RecordingDate);
        if y > 0 {
            tag.insert_text(ItemKey::RecordingDate, y.to_string());
        }
    }
    match edit.track {
        Some(0) => tag.remove_track(),
        Some(n) => tag.set_track(n),
        None => {}
    }
    match edit.track_total {
        Some(0) => tag.remove_track_total(),
        Some(n) => tag.set_track_total(n),
        None => {}
    }
    match edit.disc {
        Some(0) => tag.remove_disk(),
        Some(n) => tag.set_disk(n),
        None => {}
    }
    match edit.disc_total {
        Some(0) => tag.remove_disk_total(),
        Some(n) => tag.set_disk_total(n),
        None => {}
    }
    if let Some(bytes) = cover {
        let mut pic = Picture::from_reader(&mut Cursor::new(bytes))?;
        pic.set_pic_type(PictureType::CoverFront);
        if tag.tag_type() == lofty::tag::TagType::Mp4Ilst {
            // MP4 pictures have no type (they read back as "other"), and every one is a cover.
            while tag.picture_count() > 0 {
                tag.remove_picture(0);
            }
        } else {
            tag.remove_picture_type(PictureType::CoverFront);
        }
        tag.push_picture(pic);
    }
    tf.save_to_path(path, WriteOptions::default())?;
    Ok(())
}
