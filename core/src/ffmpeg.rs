//! Finding and running ffmpeg (used only for audio conversion).

use crate::util;
use anyhow::{bail, Context, Result};
use serde::Serialize;
use std::path::{Path, PathBuf};

#[derive(Serialize, Clone, Debug, Default)]
pub struct FfmpegStatus {
    pub found: bool,
    pub path: String,
    pub version: String,
}

fn exe_name() -> &'static str {
    if cfg!(windows) {
        "ffmpeg.exe"
    } else {
        "ffmpeg"
    }
}

fn candidates(configured: &str) -> Vec<PathBuf> {
    let mut c = Vec::new();
    if !configured.trim().is_empty() {
        let p = PathBuf::from(configured.trim());
        if p.is_dir() {
            c.push(p.join(exe_name()));
            c.push(p.join("bin").join(exe_name()));
        } else {
            c.push(p);
        }
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            c.push(dir.join(exe_name()));
            c.push(dir.join("ffmpeg").join(exe_name()));
            c.push(dir.join("resources").join(exe_name()));
        }
    }
    if let Ok(local) = std::env::var("LOCALAPPDATA") {
        c.push(Path::new(&local).join("Microsoft").join("WinGet").join("Links").join(exe_name()));
    }
    if let Ok(path) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path) {
            c.push(dir.join(exe_name()));
        }
    }
    if cfg!(windows) {
        c.push(PathBuf::from(r"C:\ffmpeg\bin\ffmpeg.exe"));
        c.push(PathBuf::from(r"C:\Program Files\ffmpeg\bin\ffmpeg.exe"));
    }
    c
}

pub fn find(configured: &str) -> Option<PathBuf> {
    candidates(configured).into_iter().find(|p| p.is_file())
}

pub fn status(configured: &str) -> FfmpegStatus {
    let Some(p) = find(configured) else {
        return FfmpegStatus::default();
    };
    let version = util::command(&p)
        .arg("-version")
        .output()
        .ok()
        .map(|o| String::from_utf8_lossy(&o.stdout).lines().next().unwrap_or("").to_string())
        .unwrap_or_default();
    FfmpegStatus { found: !version.is_empty(), path: p.to_string_lossy().into_owned(), version }
}

pub fn require(configured: &str) -> Result<PathBuf> {
    find(configured).context(
        "ffmpeg wasn't found, so files that need converting can't be synced. Install it with \
         `winget install Gyan.FFmpeg` (or put ffmpeg.exe next to Plex Hub, or set its path in Settings).",
    )
}

/// Run ffmpeg with the given args; returns a readable error with ffmpeg's own message on failure.
pub fn run(ffmpeg: &Path, args: &[String]) -> Result<()> {
    let out = util::command(ffmpeg).args(args).output().context("Couldn't start ffmpeg")?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr);
        let msg: Vec<&str> = err.lines().filter(|l| !l.trim().is_empty()).rev().take(3).collect();
        let msg: Vec<&str> = msg.into_iter().rev().collect();
        bail!("ffmpeg failed: {}", msg.join(" | "));
    }
    Ok(())
}
