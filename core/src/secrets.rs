//! Sign-ins kept out of plain sight. settings.json holds them sealed: encrypted with a key the
//! operating system keeps for this user and app (Windows' DPAPI on Windows, the Android Keystore
//! on Android, registered by the app at start-up). Copying the file elsewhere gives nothing.

use std::io;
use std::sync::OnceLock;

/// Encrypts and decrypts small secrets with a key that never leaves the operating system.
pub trait SecretBox: Send + Sync {
    fn seal(&self, plain: &[u8]) -> io::Result<Vec<u8>>;
    fn open(&self, sealed: &[u8]) -> io::Result<Vec<u8>>;
}

static BOX: OnceLock<Box<dyn SecretBox>> = OnceLock::new();

/// Set once at start-up, before settings are read (Android: the Keystore, through the app).
pub fn set_secret_box(b: Box<dyn SecretBox>) {
    let _ = BOX.set(b);
}

/// The registered box, or Windows' own; None where there's neither (sign-ins then stay in the
/// file as they always were).
pub fn secret_box() -> Option<&'static dyn SecretBox> {
    if let Some(b) = BOX.get() {
        return Some(b.as_ref());
    }
    #[cfg(windows)]
    {
        static DPAPI: dpapi::Dpapi = dpapi::Dpapi;
        return Some(&DPAPI);
    }
    #[allow(unreachable_code)]
    None
}

pub fn to_hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

pub fn from_hex(s: &str) -> Option<Vec<u8>> {
    if s.len() % 2 != 0 {
        return None;
    }
    (0..s.len()).step_by(2).map(|i| u8::from_str_radix(s.get(i..i + 2)?, 16).ok()).collect()
}

#[cfg(windows)]
mod dpapi {
    use std::io;
    use windows_sys::Win32::Foundation::LocalFree;
    use windows_sys::Win32::Security::Cryptography::{
        CryptProtectData, CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };

    /// Ties the data to Plexora as well as to the Windows user. Keeps the app's old name: changing
    /// it would make sign-ins sealed by earlier versions unreadable.
    const ENTROPY: &[u8] = b"Plex Hub sign-ins";

    pub struct Dpapi;

    fn blob(b: &[u8]) -> CRYPT_INTEGER_BLOB {
        CRYPT_INTEGER_BLOB { cbData: b.len() as u32, pbData: b.as_ptr() as *mut u8 }
    }

    fn run(input: &[u8], protect: bool) -> io::Result<Vec<u8>> {
        let inp = blob(input);
        let ent = blob(ENTROPY);
        let mut out = CRYPT_INTEGER_BLOB { cbData: 0, pbData: std::ptr::null_mut() };
        // SAFETY: the in-blobs point at live slices for the call; the out-blob is allocated by
        // Windows, copied, then freed with LocalFree as the API requires.
        unsafe {
            let ok = if protect {
                CryptProtectData(&inp, std::ptr::null(), &ent, std::ptr::null(), std::ptr::null(), CRYPTPROTECT_UI_FORBIDDEN, &mut out)
            } else {
                CryptUnprotectData(&inp, std::ptr::null_mut(), &ent, std::ptr::null(), std::ptr::null(), CRYPTPROTECT_UI_FORBIDDEN, &mut out)
            };
            if ok == 0 {
                return Err(io::Error::last_os_error());
            }
            let v = std::slice::from_raw_parts(out.pbData, out.cbData as usize).to_vec();
            LocalFree(out.pbData as _);
            Ok(v)
        }
    }

    impl super::SecretBox for Dpapi {
        fn seal(&self, plain: &[u8]) -> io::Result<Vec<u8>> {
            run(plain, true)
        }
        fn open(&self, sealed: &[u8]) -> io::Result<Vec<u8>> {
            run(sealed, false)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hex_round_trips() {
        let b = [0u8, 1, 0xab, 0xff, 0x10];
        assert_eq!(from_hex(&to_hex(&b)).unwrap(), b);
        assert!(from_hex("abc").is_none());
        assert!(from_hex("zz").is_none());
    }

    #[cfg(windows)]
    #[test]
    fn windows_seals_and_opens() {
        let b = secret_box().unwrap();
        let sealed = b.seal(b"a-plex-token").unwrap();
        assert!(!sealed.windows(12).any(|w| w == b"a-plex-token"));
        assert_eq!(b.open(&sealed).unwrap(), b"a-plex-token");
        let mut broken = sealed.clone();
        let last = broken.len() - 1;
        broken[last] ^= 1;
        assert!(b.open(&broken).is_err());
    }
}
