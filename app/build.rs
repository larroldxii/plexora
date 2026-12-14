fn main() {
    // Android: the audio output (cpal -> oboe) is C++, linked statically against libc++. Current
    // NDKs keep the C++ runtime's ABI part (__cxa_pure_virtual, __cxa_guard_*, ...) in a separate
    // libc++abi.a that oboe-sys doesn't ask for; without it the app's library links (shared
    // libraries may leave symbols undefined) but fails to load on the phone.
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        println!("cargo:rustc-link-lib=c++abi");
    }
    tauri_build::build()
}
