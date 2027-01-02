//! Finding plugged-in players (USB mass storage) and export folders, and guessing what they are.

use crate::settings::DeviceConfig;
use crate::{util, Core};
use anyhow::{bail, Result};
use serde::Serialize;
use std::path::{Path, PathBuf};

#[derive(Serialize, Clone, Debug)]
pub struct Device {
    pub key: String,
    pub root: String,
    pub label: String,
    pub name: String,
    /// Profile id we'd pick from what's on the drive.
    pub guess: String,
    pub profile_id: String,
    pub note: String,
    pub removable: bool,
    pub folder_target: bool,
    pub connected: bool,
    pub free: u64,
    pub total: u64,
    pub configured: bool,
    pub config: DeviceConfig,
}

struct Mount {
    root: PathBuf,
    label: String,
    serial: String,
    removable: bool,
}

/// Questions to drives that may never answer: a failing disk, or one that went away without Windows
/// noticing, holds whoever asks for minutes. Each is asked on a thread of its own, and only waited
/// for so long.
#[cfg(any(windows, test))]
struct Patient {
    /// Drives (a bit for each letter) still being waited for. They aren't asked again meanwhile.
    asked: std::sync::Mutex<u32>,
    /// How many answered after all, too late.
    late: std::sync::atomic::AtomicU32,
}

#[cfg(any(windows, test))]
impl Patient {
    const fn new() -> Self {
        Patient { asked: std::sync::Mutex::new(0), late: std::sync::atomic::AtomicU32::new(0) }
    }

    fn ask<T: Send + 'static>(&'static self, drive: u32, wait: std::time::Duration, f: impl FnOnce() -> T + Send + 'static) -> Option<T> {
        {
            let mut asked = util::lock(&self.asked);
            if *asked & (1 << drive) != 0 {
                return None;
            }
            *asked |= 1 << drive;
        }
        let (tx, rx) = std::sync::mpsc::sync_channel(0);
        std::thread::spawn(move || {
            let answer = f();
            *util::lock(&self.asked) &= !(1 << drive);
            // (nobody takes it any more: it came too late)
            if tx.send(answer).is_err() {
                self.late.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
        });
        rx.recv_timeout(wait).ok()
    }
}

#[cfg(windows)]
mod sys {
    use super::{Mount, Patient};
    use std::path::{Path, PathBuf};

    #[link(name = "kernel32")]
    extern "system" {
        fn GetLogicalDrives() -> u32;
        fn GetDriveTypeW(root: *const u16) -> u32;
        fn GetVolumeInformationW(
            root: *const u16,
            name: *mut u16,
            name_len: u32,
            serial: *mut u32,
            max_component: *mut u32,
            flags: *mut u32,
            fs_name: *mut u16,
            fs_name_len: u32,
        ) -> i32;
        fn GetDiskFreeSpaceExW(dir: *const u16, free_to_caller: *mut u64, total: *mut u64, total_free: *mut u64) -> i32;
    }

    static DRIVES: Patient = Patient::new();
    /// Long enough for most disks that were asleep.
    const WAIT: std::time::Duration = std::time::Duration::from_secs(3);

    const DRIVE_REMOVABLE: u32 = 2;
    const DRIVE_FIXED: u32 = 3;

    fn wide(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    pub fn signature() -> u64 {
        // A drive that answered too late counts as a change too, so that it's looked at again.
        let late = DRIVES.late.load(std::sync::atomic::Ordering::Relaxed);
        unsafe { GetLogicalDrives() as u64 | (late as u64) << 32 }
    }

    /// None for network shares, CD drives and empty card reader slots.
    fn mount(letter: char) -> Option<Mount> {
        let root = format!("{letter}:\\");
        let w = wide(&root);
        let kind = unsafe { GetDriveTypeW(w.as_ptr()) };
        if kind != DRIVE_REMOVABLE && kind != DRIVE_FIXED {
            return None;
        }
        let mut name = [0u16; 261];
        let mut fs = [0u16; 261];
        let mut serial = 0u32;
        let mut max_comp = 0u32;
        let mut flags = 0u32;
        let ok = unsafe {
            GetVolumeInformationW(
                w.as_ptr(),
                name.as_mut_ptr(),
                name.len() as u32,
                &mut serial,
                &mut max_comp,
                &mut flags,
                fs.as_mut_ptr(),
                fs.len() as u32,
            )
        };
        if ok == 0 {
            return None;
        }
        let end = name.iter().position(|&c| c == 0).unwrap_or(name.len());
        Some(Mount {
            root: PathBuf::from(&root),
            label: String::from_utf16_lossy(&name[..end]),
            serial: format!("{serial:08X}"),
            removable: kind == DRIVE_REMOVABLE,
        })
    }

    pub fn mounts() -> Vec<Mount> {
        let mask = unsafe { GetLogicalDrives() };
        let system = std::env::var("SystemDrive").unwrap_or_else(|_| "C:".into()).to_ascii_uppercase();
        let mut out = Vec::new();
        for i in 0..26u32 {
            if mask & (1 << i) == 0 {
                continue;
            }
            let letter = (b'A' + i as u8) as char;
            if format!("{letter}:") == system {
                continue;
            }
            if let Some(Some(m)) = DRIVES.ask(i, WAIT, move || mount(letter)) {
                out.push(m);
            }
        }
        out
    }

    pub fn space(root: &Path) -> (u64, u64) {
        let mut s = root.to_string_lossy().into_owned();
        if !s.ends_with('\\') {
            s.push('\\');
        }
        let w = wide(&s);
        let (mut free, mut total, mut tfree) = (0u64, 0u64, 0u64);
        let ok = unsafe { GetDiskFreeSpaceExW(w.as_ptr(), &mut free, &mut total, &mut tfree) };
        if ok == 0 {
            (0, 0)
        } else {
            (free, total)
        }
    }

    pub fn eject(root: &Path) -> anyhow::Result<()> {
        let drive: String = root.to_string_lossy().chars().take(2).collect();
        let script = format!(
            "$d=(New-Object -ComObject Shell.Application).Namespace(17).ParseName('{drive}'); if ($d) {{ $d.InvokeVerb('Eject') }}"
        );
        let out = crate::util::command("powershell").args(["-NoProfile", "-NonInteractive", "-Command", &script]).output()?;
        if !out.status.success() {
            anyhow::bail!("Windows couldn't eject {drive}. Close anything using it and try again.");
        }
        Ok(())
    }
}

#[cfg(unix)]
mod sys {
    use super::Mount;
    use std::path::{Path, PathBuf};

    fn unescape(s: &str) -> String {
        s.replace("\\040", " ").replace("\\011", "\t").replace("\\134", "\\")
    }

    pub fn mounts() -> Vec<Mount> {
        // A phone's /mnt is Android's own storage plumbing, not players: devices are Windows-only.
        if cfg!(target_os = "android") {
            return Vec::new();
        }
        let mut roots: Vec<PathBuf> = Vec::new();
        if let Ok(text) = std::fs::read_to_string("/proc/mounts") {
            for line in text.lines() {
                if let Some(mp) = line.split_whitespace().nth(1) {
                    let mp = unescape(mp);
                    if mp.starts_with("/media/") || mp.starts_with("/run/media/") || mp.starts_with("/mnt/") {
                        roots.push(PathBuf::from(mp));
                    }
                }
            }
        }
        if let Ok(rd) = std::fs::read_dir("/Volumes") {
            for e in rd.filter_map(|e| e.ok()) {
                let p = e.path();
                if p.is_dir() && !std::fs::read_link(&p).is_ok() {
                    roots.push(p);
                }
            }
        }
        roots
            .into_iter()
            .map(|r| Mount {
                label: r.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(),
                serial: crate::util::sha1_hex(&r.to_string_lossy())[..8].to_uppercase(),
                root: r,
                removable: true,
            })
            .collect()
    }

    pub fn signature() -> u64 {
        let mut h: u64 = 1469598103934665603;
        for m in mounts() {
            for b in m.root.to_string_lossy().bytes() {
                h = (h ^ b as u64).wrapping_mul(1099511628211);
            }
        }
        h
    }

    pub fn space(root: &Path) -> (u64, u64) {
        (fs2::available_space(root).unwrap_or(0), fs2::total_space(root).unwrap_or(0))
    }

    pub fn eject(root: &Path) -> anyhow::Result<()> {
        let prog = if cfg!(target_os = "macos") { "diskutil" } else { "umount" };
        let mut c = crate::util::command(prog);
        if cfg!(target_os = "macos") {
            c.arg("eject");
        }
        let out = c.arg(root).output()?;
        if !out.status.success() {
            anyhow::bail!("Couldn't eject {}", root.display());
        }
        Ok(())
    }
}

/// Changes whenever a drive is plugged in or removed (cheap; polled by the app).
pub fn signature() -> u64 {
    sys::signature()
}

pub fn is_stock_ipod(root: &Path) -> bool {
    root.join("iPod_Control").is_dir() && !root.join(".rockbox").is_dir()
}

fn looks_like_player(root: &Path) -> bool {
    [".rockbox", "iPod_Control", "PSP", "MUSIC", "Music", "MP_ROOT"].iter().any(|n| root.join(n).exists())
}

fn guess(root: &Path, label: &str) -> (String, String) {
    let has = |n: &str| root.join(n).exists();
    let up = label.to_ascii_uppercase();
    if has(".rockbox") {
        ("rockbox".into(), "Rockbox detected.".into())
    } else if has("iPod_Control") {
        (
            "itunes-export".into(),
            "This iPod runs Apple's firmware, which only shows music added through iTunes/Apple Devices. \
             Install Rockbox to sync directly, or add an iTunes export folder instead."
                .into(),
        )
    } else if has("PSP") {
        ("psp".into(), "PSP memory stick detected.".into())
    } else if up.contains("WALKMAN") || has("MP_ROOT") || has("OMGAUDIO") {
        (
            "walkman-mp3".into(),
            "Walkman detected. If yours plays FLAC (NW-A / NW-ZX), switch to the FLAC Walkman profile.".into(),
        )
    } else if up.contains("ZUNE") {
        ("zune-export".into(), "Zunes can't be written to directly — use a Zune export folder.".into())
    } else {
        ("generic-mp3".into(), String::new())
    }
}

impl Core {
    pub fn list_devices(&self) -> Vec<Device> {
        let s = self.settings();
        let lib = PathBuf::from(s.library_path.trim());
        let mut out = Vec::new();
        for m in sys::mounts() {
            if !m.removable && !looks_like_player(&m.root) {
                continue;
            }
            if !s.library_path.trim().is_empty() && lib.starts_with(&m.root) {
                continue; // that's where the library lives, not a player
            }
            let key = format!("vol-{}", m.serial);
            let (g, note) = guess(&m.root, &m.label);
            let cfg = s.devices.get(&key).cloned();
            let (free, total) = sys::space(&m.root);
            let name = cfg
                .as_ref()
                .map(|c| c.name.clone())
                .filter(|n| !n.is_empty())
                .unwrap_or_else(|| if m.label.is_empty() { "Removable drive".into() } else { m.label.clone() });
            out.push(Device {
                profile_id: cfg.as_ref().map(|c| c.profile_id.clone()).filter(|p| !p.is_empty()).unwrap_or_else(|| g.clone()),
                configured: cfg.is_some(),
                config: cfg.unwrap_or_default(),
                key,
                root: m.root.to_string_lossy().into_owned(),
                label: m.label,
                name,
                guess: g,
                note,
                removable: m.removable,
                folder_target: false,
                connected: true,
                free,
                total,
            });
        }
        for ft in &s.folder_targets {
            let root = PathBuf::from(&ft.path);
            let connected = root.is_dir();
            let cfg = s.devices.get(&ft.key).cloned();
            let (free, total) = if connected { sys::space(&root) } else { (0, 0) };
            out.push(Device {
                key: ft.key.clone(),
                root: ft.path.clone(),
                label: String::new(),
                name: if ft.name.is_empty() { ft.path.clone() } else { ft.name.clone() },
                guess: "zune-export".into(),
                profile_id: cfg.as_ref().map(|c| c.profile_id.clone()).filter(|p| !p.is_empty()).unwrap_or_else(|| "zune-export".into()),
                note: if connected { String::new() } else { "Folder not found — is that drive connected?".into() },
                removable: false,
                folder_target: true,
                connected,
                free,
                total,
                configured: cfg.is_some(),
                config: cfg.unwrap_or_default(),
            });
        }
        out
    }

    pub fn find_device(&self, key: &str) -> Result<Device> {
        match self.list_devices().into_iter().find(|d| d.key == key) {
            Some(d) => Ok(d),
            None => bail!("That device isn't connected."),
        }
    }

    pub fn save_device(&self, key: &str, cfg: DeviceConfig) -> Result<()> {
        self.update_settings(|s| {
            s.devices.insert(key.to_string(), cfg);
        })?;
        Ok(())
    }

    pub fn add_folder_target(&self, name: &str, path: &str, profile_id: &str) -> Result<String> {
        if path.trim().is_empty() {
            bail!("Choose a folder.");
        }
        std::fs::create_dir_all(path.trim())?;
        let key = format!("folder-{}", &util::sha1_hex(&util::path_key(path))[..10]);
        let name = if name.trim().is_empty() { "Export folder".to_string() } else { name.trim().to_string() };
        let k = key.clone();
        self.update_settings(|s| {
            s.folder_targets.retain(|f| f.key != k);
            s.folder_targets.push(crate::settings::FolderTarget { key: k.clone(), name: name.clone(), path: path.trim().to_string() });
            let e = s.devices.entry(k.clone()).or_default();
            e.name = name.clone();
            e.profile_id = profile_id.to_string();
        })?;
        Ok(key)
    }

    pub fn remove_folder_target(&self, key: &str) -> Result<()> {
        self.update_settings(|s| {
            s.folder_targets.retain(|f| f.key != key);
            s.devices.remove(key);
        })?;
        Ok(())
    }

    pub fn eject_device(&self, key: &str) -> Result<()> {
        let d = self.find_device(key)?;
        if d.folder_target {
            bail!("Export folders don't need ejecting.");
        }
        sys::eject(Path::new(&d.root))
    }
}

#[cfg(test)]
mod tests {
    use super::Patient;
    use std::sync::{atomic::Ordering::Relaxed, mpsc};
    use std::time::{Duration, Instant};

    /// (the answer is held back by the test, so nothing here depends on how fast the PC is)
    #[test]
    fn a_drive_that_does_not_answer_holds_nobody_up() {
        static DRIVES: Patient = Patient::new();
        let (short, long) = (Duration::from_millis(50), Duration::from_secs(20));
        let (answer, held) = mpsc::channel::<()>();
        assert_eq!(DRIVES.ask(3, short, move || held.recv().is_ok()), None, "it isn't waited for");
        assert_eq!(DRIVES.ask(4, long, || "music"), Some("music"), "the others still answer");
        assert_eq!(DRIVES.ask(3, long, || panic!("asked twice")), None::<()>, "nor asked again while it's silent");
        assert_eq!(DRIVES.late.load(Relaxed), 0);

        answer.send(()).unwrap();
        let t = Instant::now();
        while DRIVES.late.load(Relaxed) == 0 && t.elapsed() < long {
            std::thread::sleep(Duration::from_millis(5));
        }
        assert_eq!(DRIVES.late.load(Relaxed), 1, "its late answer is noticed");
        assert_eq!(DRIVES.ask(3, long, || "back"), Some("back"), "and it's asked again");
    }
}
