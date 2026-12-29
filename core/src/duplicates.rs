//! Songs that are in the Plex library more than once, for the Duplicates page: found by artist,
//! title and length, and the copies that aren't wanted deleted, file and all. Plex deletes them, so
//! it works the same whether or not Plexora can see the music files, and it can't be undone: every
//! copy is looked at again right before, and none goes unless one that stays is really there.
//! (The Android app has the same in Duplicates.kt.)

use crate::plex::{s, PlexTrack};
use crate::{util, Core};
use anyhow::{bail, Result};
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{HashMap, HashSet};

/// Copies of one recording differ this much in length at most (milliseconds).
const APART: u64 = 3000;

/// The label in Plex of the songs whose copies are all wanted ("Keep both"). It's there, and not on
/// this device, so that none of the user's devices asks about them again.
const KEPT: &str = "Plexora kept";

const LOSSLESS: &[&str] = &["flac", "alac", "wav", "aiff", "pcm", "ape", "wavpack"];

/// One file of a song.
#[derive(Serialize, Clone, Debug, Default)]
pub struct Copy {
    /// Which file it is, for deleting it: the song's Plex key, the number of this version of it
    /// (a song can have several) and the file on the server.
    pub id: CopyId,
    pub song: PlexTrack,
    pub year: u64,
    pub size: u64,
    pub plays: u64,
    pub lossless: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq, Eq, Hash)]
pub struct CopyId {
    pub key: String,
    pub media: String,
    pub file: String,
}

/// A song there's more than one copy of, the best sounding first.
#[derive(Serialize, Clone, Debug, Default)]
pub struct Duplicate {
    pub title: String,
    pub artist: String,
    /// Two of them are on the same album (not, say, on a single and on the album).
    pub same_album: bool,
    pub copies: Vec<Copy>,
}

#[derive(Serialize, Clone, Debug, Default)]
pub struct Duplicates {
    pub songs: Vec<Duplicate>,
    /// The ones of which every copy is to be kept. A copy that's new since then brings its song back.
    pub kept: Vec<Duplicate>,
    /// The server lets apps delete files (Plex's "Allow media deletion").
    pub allowed: bool,
    /// How many songs were looked through.
    pub checked: usize,
}

/// What came of deleting copies of a song.
#[derive(Serialize, Clone, Debug, Default)]
pub struct Deleted {
    pub gone: Vec<CopyId>,
    /// Why the others are still there, or "".
    pub error: String,
    /// How many playlists have the copy that's kept in place of a deleted one.
    pub playlists: usize,
}

/// Whether a note in a title ("Remastered 2011", "feat. X", "Explicit") says nothing about which
/// recording it is.
fn idle_note(note: &str) -> bool {
    let note = note.to_lowercase();
    let words: Vec<&str> = note.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).collect();
    if matches!(words.first(), Some(&("feat" | "ft" | "featuring"))) {
        return true;
    }
    words.iter().any(|w| matches!(*w, "remaster" | "remastered" | "explicit" | "album"))
        && words.iter().all(|w| {
            matches!(*w, "remaster" | "remastered" | "explicit" | "album" | "version" | "digital" | "digitally") || (w.len() == 4 && w.bytes().all(|b| b.is_ascii_digit()))
        })
}

/// A title to compare by. Everything that may tell two recordings apart stays in it ("(Live)",
/// "(Part 2)"): it decides what's offered for deleting, so it's stricter than sharing a song.
fn title_key(title: &str) -> String {
    let mut rest = String::new();
    let mut note = String::new();
    let mut depth = 0;
    for c in title.chars() {
        match c {
            '(' | '[' => {
                depth += 1;
                note.push(' ');
            }
            ')' | ']' if depth > 0 => {
                depth -= 1;
                note.push(' ');
                if depth == 0 {
                    if !idle_note(&note) {
                        rest.push_str(&note);
                    }
                    note.clear();
                }
            }
            _ if depth > 0 => note.push(c),
            _ => rest.push(c),
        }
    }
    rest.push_str(&note); // (a bracket never closed)
    let mut parts = rest.split(" - ");
    let mut t = parts.next().unwrap_or("").to_string();
    for p in parts.filter(|p| !idle_note(p)) {
        t.push(' ');
        t.push_str(p);
    }
    let t = t.to_lowercase();
    let end = [" feat. ", " feat ", " ft. ", " featuring "].iter().filter_map(|c| t.find(c)).min().unwrap_or(t.len());
    let key = util::norm_key(&t[..end]);
    if key.is_empty() { title.trim().to_lowercase() } else { key }
}

/// The first artist credited, to compare by.
fn artist_key(artist: &str) -> String {
    let all = crate::share::credits(artist);
    all.get(1).or(all.first()).cloned().unwrap_or_default()
}

/// The songs among `copies` that are there more than once.
fn group(copies: Vec<Copy>, length: impl Fn(&Copy) -> u64) -> Vec<Duplicate> {
    let mut by: HashMap<(String, String), Vec<(u64, Copy)>> = HashMap::new();
    let mut files = HashSet::new();
    for c in copies {
        let (artist, title, ms) = (artist_key(&c.song.artist), title_key(&c.song.title), length(&c));
        // One file listed twice isn't two copies: deleting one would delete both.
        if artist.is_empty() || title.is_empty() || ms == 0 || c.id.file.is_empty() || !files.insert(c.id.file.clone()) {
            continue;
        }
        by.entry((artist, title)).or_default().push((ms, c));
    }
    let mut out = Vec::new();
    for mut list in by.into_values() {
        list.sort_by_key(|(ms, _)| *ms);
        while !list.is_empty() {
            let first = list[0].0;
            let rest = list.split_off(list.iter().position(|(ms, _)| ms - first > APART).unwrap_or(list.len()));
            let mut same: Vec<Copy> = std::mem::replace(&mut list, rest).into_iter().map(|(_, c)| c).collect();
            if same.len() < 2 {
                continue;
            }
            same.sort_by(|a, b| {
                (b.lossless, b.song.bitrate).cmp(&(a.lossless, a.song.bitrate)).then(b.song.rating.total_cmp(&a.song.rating)).then(b.plays.cmp(&a.plays)).then(a.id.file.cmp(&b.id.file))
            });
            let mut albums = HashSet::new();
            let same_album = same.iter().any(|c| !albums.insert(c.song.album_key.clone()));
            out.push(Duplicate { title: same[0].song.title.clone(), artist: same[0].song.artist.clone(), same_album, copies: same });
        }
    }
    out.sort_by_cached_key(|d| (d.artist.to_lowercase(), d.title.to_lowercase(), d.copies[0].id.file.clone()));
    out
}

fn list(v: &Value) -> &[Value] {
    v.as_array().map_or(&[], |a| a.as_slice())
}

impl Core {
    /// Reads every song from Plex and finds the ones that are there more than once.
    pub fn duplicates(&self) -> Result<Duplicates> {
        let section = self.section_key()?;
        let songs = self.plex_paged(&format!("/library/sections/{section}/all"), &[("type", "10".into())])?;
        let allowed = self.plex_get("/", &[])?["MediaContainer"]["allowMediaDeletion"].as_bool().unwrap_or(false);
        let ctx = self.stream_ctx();
        let paths = self.library_path_set();
        let mut lengths = HashMap::new();
        let mut copies = Vec::new();
        for t in &songs {
            for m in list(&t["Media"]) {
                let mut one = t.clone();
                one["Media"] = Value::Array(vec![m.clone()]);
                let song = self.to_track(&one, &ctx, &paths);
                let id = CopyId { key: song.key.clone(), media: s(&m["id"]), file: song.server_path.clone() };
                lengths.insert(id.clone(), m["duration"].as_u64().or(t["duration"].as_u64()).unwrap_or(0));
                copies.push(Copy {
                    id,
                    year: t["parentYear"].as_u64().unwrap_or(0),
                    size: list(&m["Part"]).iter().filter_map(|p| p["size"].as_u64()).sum(),
                    plays: t["viewCount"].as_u64().unwrap_or(0),
                    lossless: LOSSLESS.contains(&song.codec.as_str()),
                    song,
                });
            }
        }
        let keep: HashSet<String> = self.duplicates_labelled()?.iter().map(|t| s(&t["ratingKey"])).collect();
        let (kept, found) = group(copies, |c| lengths[&c.id]).into_iter().partition(|d| d.copies.iter().all(|c| keep.contains(&c.id.key)));
        Ok(Duplicates { songs: found, kept, allowed, checked: songs.len() })
    }

    fn duplicates_labelled(&self) -> Result<Vec<Value>> {
        let section = self.section_key()?;
        self.plex_paged(&format!("/library/sections/{section}/all"), &[("type", "10".into()), ("label", KEPT.into())])
    }

    /// The files here of the songs whose copies are all to be kept (as `util::path_key` has them).
    pub(crate) fn duplicates_kept_files(&self) -> Result<HashSet<String>> {
        let songs = self.duplicates_labelled()?;
        let files = songs.iter().flat_map(|t| list(&t["Media"])).flat_map(|m| list(&m["Part"]));
        Ok(files.map(|p| util::path_key(&self.plex_to_local(&s(&p["file"])))).collect())
    }

    /// Keeps all the copies of a song (their Plex keys) and doesn't bring them up again, or does again.
    pub fn duplicates_keep(&self, keys: &[String], keep: bool) -> Result<()> {
        if keys.is_empty() {
            return Ok(());
        }
        let section = self.section_key()?;
        // (this adds to the labels a song has, or takes only this one off)
        let label = if keep { "label[0].tag.tag" } else { "label[].tag.tag-" };
        let q = [("type", "10".into()), ("id", keys.join(",")), (label, KEPT.into())];
        match self.plex_call(Method::PUT, &format!("/library/sections/{section}/all"), &q) {
            Err(e) if [" 401 ", " 403 "].iter().any(|c| e.to_string().contains(c)) => bail!("Only the Plex server's owner can do that."),
            r => r.map(|_| ()),
        }
    }

    /// Where each of these files is now, as Plex finds it on the disk: (song, version) -> the file
    /// and whether it's there; and how many versions each song has.
    fn copies_now(&self, ids: &[&CopyId]) -> Result<(HashMap<(String, String), (String, bool)>, HashMap<String, usize>)> {
        let mut keys: Vec<&str> = ids.iter().map(|c| c.key.as_str()).collect();
        keys.sort_unstable();
        keys.dedup();
        let (mut files, mut versions) = (HashMap::new(), HashMap::new());
        let v = match self.plex_get(&format!("/library/metadata/{}", keys.join(",")), &[("checkFiles", "1".into())]) {
            Err(e) if e.to_string().contains(" 404 ") => return Ok((files, versions)), // (none of them are there)
            v => v?,
        };
        if v["MediaContainer"].is_null() {
            bail!("Something other than your Plex server answered.");
        }
        for t in list(&v["MediaContainer"]["Metadata"]) {
            let media = list(&t["Media"]);
            versions.insert(s(&t["ratingKey"]), media.len());
            for m in media {
                let parts = list(&m["Part"]);
                let there = !parts.is_empty() && parts.iter().all(|p| p["exists"].as_bool() == Some(true));
                files.insert((s(&t["ratingKey"]), s(&m["id"])), (s(&m["Part"][0]["file"]), there));
            }
        }
        Ok((files, versions))
    }

    /// The playlists each song is in, by their keys. (Not the smart ones: Plex fills those itself.)
    pub fn duplicates_playlists(&self) -> Result<HashMap<String, Vec<String>>> {
        let v = self.plex_get("/playlists", &[("playlistType", "audio".into())])?;
        if v["MediaContainer"].is_null() {
            bail!("Something other than your Plex server answered.");
        }
        let mut out: HashMap<String, Vec<String>> = HashMap::new();
        for p in list(&v["MediaContainer"]["Metadata"]).iter().filter(|p| !p["smart"].as_bool().unwrap_or(false)) {
            let key = s(&p["ratingKey"]);
            for t in self.list_items(&key)? {
                let of = out.entry(s(&t["ratingKey"])).or_default();
                if of.last() != Some(&key) {
                    of.push(key.clone());
                }
            }
        }
        Ok(out)
    }

    /// The songs of a playlist; none when it's gone.
    fn list_items(&self, playlist: &str) -> Result<Vec<Value>> {
        match self.plex_paged(&format!("/playlists/{playlist}/items"), &[]) {
            Err(e) if e.to_string().contains(" 404 ") => Ok(Vec::new()),
            r => r,
        }
    }

    /// Puts the song `kept` into a playlist right after the first of the songs `going`, unless one of
    /// `keep` is in it already. Gives the new entry's number and the song it's there for.
    fn stand_in(&self, playlist: &str, going: &HashSet<&str>, keep: &HashSet<&str>, kept: &str) -> Result<Option<(String, String)>> {
        let items = self.list_items(playlist)?;
        let Some(old) = items.iter().find(|t| going.contains(s(&t["ratingKey"]).as_str())) else { return Ok(None) };
        if items.iter().any(|t| keep.contains(s(&t["ratingKey"]).as_str())) {
            return Ok(None);
        }
        let uri = format!("server://{}/com.plexapp.plugins.library/library/metadata/{kept}", self.plex_machine_id()?);
        self.plex_call(Method::PUT, &format!("/playlists/{playlist}/items"), &[("uri", uri)])?;
        let new = self.list_items(playlist)?.iter().find(|t| s(&t["ratingKey"]) == kept).map(|t| s(&t["playlistItemID"])).unwrap_or_default();
        if new.is_empty() {
            bail!("Plex didn't add the song.");
        }
        if let Err(e) = self.plex_playlist_move(playlist, &new, Some(&s(&old["playlistItemID"]))) {
            let _ = self.plex_playlist_remove(playlist, &new);
            return Err(e);
        }
        Ok(Some((new, s(&old["ratingKey"]))))
    }

    /// Deletes copies of a song from Plex and from the server's disk, once it's sure that one of
    /// `keep` is there to stay. Before that, the first of those that's there takes their place in
    /// `playlists` (the ones they're in): Plex takes a deleted song out of them.
    pub fn duplicates_delete(&self, keep: &[CopyId], delete: &[CopyId], playlists: &[String]) -> Result<Deleted> {
        if keep.is_empty() || delete.iter().any(|d| keep.iter().any(|k| k == d || k.file == d.file)) {
            bail!("One copy of the song has to stay.");
        }
        let (now, versions) = self.copies_now(&keep.iter().chain(delete).collect::<Vec<_>>())?;
        let at = |c: &CopyId| now.get(&(c.key.clone(), c.media.clone()));
        let Some(kept) = keep.iter().find(|k| at(k).is_some_and(|(file, there)| *there && *file == k.file)) else {
            bail!("The copy to keep isn't on the server any more, so nothing was deleted. Search again.");
        };
        // A song goes as a whole when all its versions do; otherwise only that version of it.
        let whole = |key: &str| {
            let going: HashSet<&CopyId> = delete.iter().filter(|x| x.key == key && at(x).is_some_and(|(f, _)| *f == x.file)).collect();
            versions.get(key).is_some_and(|n| *n == going.len())
        };
        let mut out = Deleted::default();
        let going: HashSet<&str> = delete.iter().map(|d| d.key.as_str()).filter(|k| whole(k)).collect();
        let stays: HashSet<&str> = keep.iter().map(|k| k.key.as_str()).collect();
        let mut stand_ins = Vec::new(); // (playlist, entry, the song it's there for)
        for p in playlists.iter().filter(|_| !going.is_empty()) {
            match self.stand_in(p, &going, &stays, &kept.key) {
                Ok(new) => stand_ins.extend(new.map(|(entry, of)| (p, entry, of))),
                Err(e) => {
                    for (p, entry, _) in &stand_ins {
                        let _ = self.plex_playlist_remove(p, entry);
                    }
                    bail!("The copy you keep couldn't be put into a playlist, so this song's copies were left alone. ({e:#})");
                }
            }
        }
        let mut done = HashSet::new();
        for d in delete {
            let Some((file, _)) = at(d) else {
                out.gone.push(d.clone()); // (deleted by someone else meanwhile)
                continue;
            };
            if *file != d.file {
                out.error = "Some copies have changed since the search, so they were left alone. Search again.".into();
                continue;
            }
            let path = if whole(&d.key) { format!("/library/metadata/{}", d.key) } else { format!("/library/metadata/{}/media/{}", d.key, d.media) };
            if done.insert(path.clone()) {
                if let Err(e) = self.plex_call(Method::DELETE, &path, &[]) {
                    if e.to_string().contains(" 403 ") {
                        out.error = "Your Plex server doesn't let apps delete files. The server's owner can change that in Plex: Settings, then Library, then \"Allow media deletion\".".into();
                        break;
                    }
                    // (it may have gone all the same)
                    match self.copies_now(&[d]) {
                        Ok((left, _)) if !left.contains_key(&(d.key.clone(), d.media.clone())) => {}
                        _ => {
                            out.error = format!("{e:#}");
                            break;
                        }
                    }
                }
            }
            out.gone.push(d.clone());
        }
        for (p, entry, of) in stand_ins {
            if out.gone.iter().any(|g| g.key == of) {
                out.playlists += 1;
            } else {
                let _ = self.plex_playlist_remove(p, &entry); // (the song it's there for stayed)
            }
        }
        self.forget_songs(&out.gone);
        Ok(out)
    }

    /// Deleted files leave the lists kept here: the Tracks page's songs, and the library folder's index.
    fn forget_songs(&self, gone: &[CopyId]) {
        if gone.is_empty() {
            return;
        }
        self.plex_lib_forget_tracks();
        if self.library_source() == crate::plexlib::LibrarySource::Local {
            self.refresh_paths(&gone.iter().map(|c| self.plex_to_local(&c.file)).collect::<Vec<_>>());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;
    use std::sync::{Arc, Mutex};

    fn copy(n: usize, title: &str, artist: &str, album: &str, codec: &str, bitrate: u64) -> Copy {
        let file = format!("/m/{n}.{codec}");
        Copy {
            id: CopyId { key: n.to_string(), media: n.to_string(), file: file.clone() },
            song: PlexTrack { key: n.to_string(), title: title.into(), artist: artist.into(), album_key: album.into(), codec: codec.into(), bitrate, server_path: file, ..Default::default() },
            lossless: LOSSLESS.contains(&codec),
            ..Default::default()
        }
    }

    #[test]
    fn titles_that_are_the_same_recording() {
        let same = |a: &str, b: &str| title_key(a) == title_key(b);
        for (a, b) in [
            ("Love", "LOVE!"), ("Love", "Love (feat. Someone)"), ("Love", "Love [Remastered 2011]"), ("Love", "Love - 2011 Remaster"), ("Love", "Love feat. Someone"),
            ("Love", "Love (Explicit)"), ("Love", "Love (Album Version)"), ("Love (Live)", "Love - Live"), ("Love (Live) (2009 Remaster)", "Love [Live]"),
        ] {
            assert!(same(a, b), "{a} / {b}");
        }
        for (a, b) in [
            ("Love", "Love (Live)"), ("Love", "Love (Live, Remastered)"), ("Love, Pt. 1", "Love, Pt. 2"), ("Love (Part 1)", "Love (Part 2)"), ("Love", "Love (Acoustic)"), ("Love", "Love (Clean)"),
            ("Love", "Love (Taylor's Version)"), ("1999", "Love (1999)"), ("Love", "Love (1999)"), ("???", "!!!"), ("Love", "Love - Someone Remix"),
        ] {
            assert!(!same(a, b), "{a} / {b}");
        }
    }

    #[test]
    fn finds_copies_by_artist_title_and_length() {
        let ms: HashMap<&str, u64> = [("1", 200_000), ("2", 201_500), ("3", 260_000), ("4", 200_000), ("5", 180_000), ("6", 180_000), ("7", 203_500), ("8", 0), ("9", 0)].into();
        let mut twice = copy(10, "Listed Twice", "Nova", "a", "flac", 900);
        twice.id.file = "/m/5.mp3".into();
        let songs = group(
            vec![
                copy(1, "River", "Nova", "a", "mp3", 320),
                copy(2, "River (Remastered)", "Nova feat. Echo", "b", "flac", 900),
                copy(3, "River", "Nova", "c", "flac", 900), // another length
                copy(4, "River", "Someone Else", "d", "flac", 900),
                copy(5, "Alone", "The Nova", "a", "mp3", 128),
                copy(6, "Alone", "Nova", "a", "mp3", 256),
                copy(7, "River", "Nova", "e", "mp3", 320), // near 2, but not near 1
                copy(8, "Unknown length", "Nova", "a", "mp3", 320),
                copy(9, "Unknown length", "Nova", "a", "mp3", 320),
                twice,
            ],
            |c| *ms.get(c.id.key.as_str()).unwrap_or(&180_000),
        );
        let got: Vec<(&str, bool, Vec<&str>)> = songs.iter().map(|d| (d.title.as_str(), d.same_album, d.copies.iter().map(|c| c.id.key.as_str()).collect())).collect();
        assert_eq!(got, [("Alone", true, vec!["6", "5"]), ("River (Remastered)", false, vec!["2", "1"])]);
    }

    /// A pretend server with these songs (key, versions of it: number, file, whether it's on the
    /// disk), that deletes them. Returns its address and what it was asked to delete.
    type Songs = Vec<(&'static str, Vec<(&'static str, &'static str, bool)>)>;
    fn server(songs: Songs, allowed: bool) -> (String, Arc<Mutex<Vec<String>>>) {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = format!("http://{}", l.local_addr().unwrap());
        let asked = Arc::new(Mutex::new(Vec::new()));
        let told = asked.clone();
        std::thread::spawn(move || {
            for stream in l.incoming().flatten() {
                let mut r = BufReader::new(stream.try_clone().unwrap());
                let mut line = String::new();
                if r.read_line(&mut line).is_err() {
                    continue;
                }
                loop {
                    let mut h = String::new();
                    if r.read_line(&mut h).unwrap_or(0) <= 2 {
                        break;
                    }
                }
                let mut it = line.split_whitespace();
                let (method, target) = (it.next().unwrap_or(""), it.next().unwrap_or(""));
                let path = target.split('?').next().unwrap();
                let (status, text) = if method == "DELETE" {
                    told.lock().unwrap().push(path.to_string());
                    (if allowed { "200 OK" } else { "403 Forbidden" }, String::new())
                } else {
                    let keys: Vec<&str> = path.rsplit('/').next().unwrap().split(',').collect();
                    let found: Vec<Value> = songs.iter().filter(|(k, _)| keys.contains(k)).map(|(k, m)| {
                        json!({ "ratingKey": k, "Media": m.iter().map(|(id, f, there)| json!({ "id": id.parse::<u64>().unwrap(), "Part": [{ "file": f, "exists": there }] })).collect::<Vec<_>>() })
                    }).collect();
                    if found.is_empty() { ("404 Not Found", String::new()) } else { ("200 OK", json!({ "MediaContainer": { "Metadata": found } }).to_string()) }
                };
                let mut out = stream;
                let _ = write!(out, "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{text}", text.len());
            }
        });
        (addr, asked)
    }

    fn id(key: &str, media: &str, file: &str) -> CopyId {
        CopyId { key: key.into(), media: media.into(), file: file.into() }
    }

    fn with(songs: Songs, allowed: bool, test: impl Fn(&Core, &dyn Fn() -> Vec<String>)) {
        let (addr, asked) = server(songs, allowed);
        let dir = std::env::temp_dir().join(format!("plexhub-dups-{}", util::new_id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| {
            s.plex.token = "tok".into();
            s.plex.server_url = addr.clone();
            s.plex.section_key = "1".into();
        })
        .unwrap();
        test(&core, &|| std::mem::take(&mut *asked.lock().unwrap()));
        drop(core);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn deletes_only_what_it_is_told_to() {
        let songs = vec![("1", vec![("11", "/a.flac", true)]), ("2", vec![("21", "/b.mp3", true)]), ("3", vec![("31", "/c.flac", true), ("32", "/c.mp3", true)])];
        with(songs, true, |core, deleted| {
            let (a, b, c1, c2) = (id("1", "11", "/a.flac"), id("2", "21", "/b.mp3"), id("3", "31", "/c.flac"), id("3", "32", "/c.mp3"));
            // A song goes whole; one of the versions of a song goes by itself.
            let r = core.duplicates_delete(&[a.clone(), c1.clone()], &[b.clone(), c2.clone(), c2.clone()], &[]).unwrap();
            assert_eq!((r.gone, r.error.as_str()), (vec![b.clone(), c2.clone(), c2.clone()], ""));
            assert_eq!(deleted(), ["/library/metadata/2", "/library/metadata/3/media/32"]);
            // All the versions of a song: the song, once.
            core.duplicates_delete(&[a.clone()], &[c1.clone(), c2.clone()], &[]).unwrap();
            assert_eq!(deleted(), ["/library/metadata/3"]);
            // One that's gone already is done; one that's another file now stays.
            let r = core.duplicates_delete(&[a.clone()], &[id("9", "91", "/x"), id("2", "21", "/old name.mp3")], &[]).unwrap();
            assert_eq!(r.gone, [id("9", "91", "/x")]);
            assert!(r.error.contains("changed"));
            assert!(deleted().is_empty());
            // One has to stay.
            assert!(core.duplicates_delete(&[], &[b.clone()], &[]).is_err());
            assert!(core.duplicates_delete(&[id("8", "81", "/b.mp3")], &[b], &[]).is_err());
            assert!(deleted().is_empty());
        });
    }

    #[test]
    fn songs_whose_copies_are_all_kept_are_not_brought_up_again() {
        let kept: Arc<Mutex<HashSet<String>>> = Arc::default();
        let labels = kept.clone();
        // 1 to 3 are one song, 4 and 5 another.
        let (bx, asked) = crate::testkit::plex("dupkeep", move |a| {
            let mut kept = labels.lock().unwrap();
            if a.method == "PUT" {
                let ids = a.get("id")?;
                let mut ids = ids.split(',').map(String::from);
                if a.get("label[0].tag.tag").as_deref() == Some(KEPT) {
                    kept.extend(ids);
                } else if a.get("label[].tag.tag-").as_deref() == Some(KEPT) {
                    ids.all(|k| kept.remove(&k));
                }
                return Some(String::new());
            }
            if a.path != "/library/sections/1/all" {
                return Some(json!({ "MediaContainer": { "allowMediaDeletion": true } }).to_string());
            }
            let songs: Vec<Value> = (1..6).filter(|n: &i32| a.get("label").is_none_or(|l| l == KEPT && kept.contains(&n.to_string()))).map(|n| {
                let title = if n < 4 { "River" } else { "Alone" };
                json!({ "ratingKey": n.to_string(), "title": title, "grandparentTitle": "Nova", "duration": 200_000, "Media": [{ "id": n, "duration": 200_000, "Part": [{ "file": format!("/m/{n}.mp3") }] }] })
            }).collect();
            Some(json!({ "MediaContainer": { "totalSize": songs.len(), "Metadata": songs } }).to_string())
        });
        let core = bx.core();
        let find = || {
            let f = core.duplicates().unwrap();
            let titles = |l: &[Duplicate]| l.iter().map(|d| d.title.clone()).collect::<Vec<_>>().join(",");
            (titles(&f.songs), titles(&f.kept))
        };
        let keys = |l: &[&str]| l.iter().map(|k| k.to_string()).collect::<Vec<_>>();
        assert_eq!(find(), ("Alone,River".into(), "".into()));
        core.duplicates_keep(&keys(&["4", "5"]), true).unwrap();
        assert_eq!(find(), ("River".into(), "Alone".into()));
        // One that has a copy that's new since then is brought up again.
        core.duplicates_keep(&keys(&["1", "2"]), true).unwrap();
        assert_eq!(find(), ("River".into(), "Alone".into()));
        assert_eq!(core.duplicates_kept_files().unwrap().len(), 4);
        core.duplicates_keep(&keys(&["4", "5"]), false).unwrap();
        assert_eq!(find(), ("Alone,River".into(), "".into()));
        assert!(asked.lock().unwrap().iter().all(|a| a.method != "DELETE"));
    }

    #[test]
    fn the_copy_kept_takes_the_place_of_the_others_in_playlists() {
        use crate::testkit::{plex, Asked};
        // (entry, song) of each playlist; 8 has the kept one already, 9 is smart.
        let lists = Arc::new(Mutex::new(std::collections::BTreeMap::from([("7".to_string(), vec![(70, 5), (71, 2), (72, 3), (73, 6)]), ("8".to_string(), vec![(80, 2), (81, 1)]), ("9".to_string(), vec![(90, 2)])])));
        let refuse = Arc::new(Mutex::new(false));
        let (l, no) = (lists.clone(), refuse.clone());
        let (bx, _) = plex("dups", move |a: &Asked| {
            let mut l = l.lock().unwrap();
            let parts: Vec<&str> = a.path.trim_matches('/').split('/').collect();
            let all = |v: Vec<Value>| Some(json!({ "MediaContainer": { "totalSize": v.len(), "Metadata": v } }).to_string());
            match (a.method.as_str(), parts.as_slice()) {
                ("GET", ["identity"]) => Some(r#"{"MediaContainer":{"machineIdentifier":"abc"}}"#.into()),
                ("GET", ["playlists"]) => all(l.keys().map(|k| json!({ "ratingKey": k, "smart": k == "9" })).collect()),
                ("GET", ["playlists", k, "items"]) => all(l.get(*k)?.iter().map(|(i, t)| json!({ "playlistItemID": i, "ratingKey": t.to_string() })).collect()),
                ("PUT", ["playlists", k, "items"]) => {
                    let song = a.get("uri")?.rsplit('/').next()?.parse().ok()?;
                    l.get_mut(*k)?.push((99, song));
                    Some(String::new())
                }
                ("PUT", ["playlists", k, "items", i, "move"]) => {
                    let list = l.get_mut(*k)?;
                    let e = list.remove(list.iter().position(|x| x.0.to_string() == *i)?);
                    let after = a.get("after")?;
                    let at = list.iter().position(|x| x.0.to_string() == after)?;
                    list.insert(at + 1, e);
                    Some(String::new())
                }
                ("DELETE", ["playlists", k, "items", i]) => {
                    l.get_mut(*k)?.retain(|x| x.0.to_string() != *i);
                    Some(String::new())
                }
                ("GET", ["library", "metadata", keys]) => all(keys.split(',').map(|k| json!({ "ratingKey": k, "Media": [{ "id": k.parse::<u64>().unwrap() * 10, "Part": [{ "file": format!("/{k}"), "exists": true }] }] })).collect()),
                ("DELETE", ["library", "metadata", k]) if !*no.lock().unwrap() => {
                    l.values_mut().for_each(|v| v.retain(|x| x.1.to_string() != *k));
                    Some(String::new())
                }
                _ => None,
            }
        });
        let c = |k: &str| id(k, &format!("{k}0"), &format!("/{k}"));
        let of = bx.core().duplicates_playlists().unwrap();
        assert_eq!((of["2"].clone(), of["5"].clone()), (vec!["7".to_string(), "8".to_string()], vec!["7".to_string()]));
        // It can't be deleted: the playlists are as they were.
        *refuse.lock().unwrap() = true;
        let was = lists.lock().unwrap().clone();
        let r = bx.core().duplicates_delete(&[c("1")], &[c("2"), c("3")], &of["2"]).unwrap();
        assert!(r.gone.is_empty() && !r.error.is_empty() && r.playlists == 0);
        assert_eq!(*lists.lock().unwrap(), was);
        *refuse.lock().unwrap() = false;
        let r = bx.core().duplicates_delete(&[c("1")], &[c("2"), c("3")], &of["2"]).unwrap();
        assert_eq!((r.gone.len(), r.error.as_str(), r.playlists), (2, "", 1));
        let l = lists.lock().unwrap();
        assert_eq!((l["7"].clone(), l["8"].clone()), (vec![(70, 5), (99, 1), (73, 6)], vec![(81, 1)]));
    }

    #[test]
    fn keeps_everything_when_the_copy_to_keep_is_missing() {
        with(vec![("1", vec![("11", "/a.flac", false)]), ("2", vec![("21", "/b.mp3", true)])], true, |core, deleted| {
            let b = id("2", "21", "/b.mp3");
            for keep in [id("1", "11", "/a.flac"), id("7", "71", "/gone.flac")] {
                assert!(core.duplicates_delete(&[keep], &[b.clone()], &[]).unwrap_err().to_string().contains("nothing was deleted"));
            }
            assert!(deleted().is_empty());
        });
    }

    #[test]
    fn says_so_when_the_server_does_not_allow_it() {
        with(vec![("1", vec![("11", "/a.flac", true)]), ("2", vec![("21", "/b.mp3", true)])], false, |core, _| {
            let r = core.duplicates_delete(&[id("1", "11", "/a.flac")], &[id("2", "21", "/b.mp3")], &[]).unwrap();
            assert!(r.gone.is_empty() && r.error.contains("Allow media deletion"), "{r:?}");
        });
    }

    /// On a real server (PLEXORA_TEST_PLEX, its address) whose library 1 holds only made-up music:
    /// deletes every copy but the best. `cargo test real_server -- --ignored`
    #[test]
    #[ignore]
    fn on_a_real_server() {
        let Ok(addr) = std::env::var("PLEXORA_TEST_PLEX") else { return };
        let dir = std::env::temp_dir().join(format!("plexhub-dups-{}", util::new_id()));
        let core = Core::open(dir.clone()).unwrap();
        core.update_settings(|s| {
            s.plex.token = "none".into();
            s.plex.server_url = addr;
            s.plex.section_key = "1".into();
        })
        .unwrap();
        let found = core.duplicates().unwrap();
        assert!(found.allowed && !found.songs.is_empty());
        let lists = core.duplicates_playlists().unwrap();
        for d in &found.songs {
            let keys: Vec<String> = d.copies.iter().map(|c| c.id.key.clone()).collect();
            core.duplicates_keep(&keys, true).unwrap();
            let now = core.duplicates().unwrap();
            assert!(now.kept.iter().any(|x| x.title == d.title) && now.songs.iter().all(|x| x.title != d.title));
            core.duplicates_keep(&keys, false).unwrap();
            assert!(core.duplicates().unwrap().kept.is_empty());
            println!("{} / {} same album {}: {:?}", d.artist, d.title, d.same_album, d.copies.iter().map(|c| (&c.id.file, c.size)).collect::<Vec<_>>());
            let ids: Vec<CopyId> = d.copies.iter().map(|c| c.id.clone()).collect();
            let r = core.duplicates_delete(&ids[..1], &ids[1..], &ids[1..].iter().flat_map(|c| lists.get(&c.key).cloned().unwrap_or_default()).collect::<Vec<_>>()).unwrap();
            println!("playlists: {}", r.playlists);
            assert_eq!((r.gone.len(), r.error.as_str()), (ids.len() - 1, ""));
        }
        assert!(core.duplicates().unwrap().songs.is_empty());
        let _ = std::fs::remove_dir_all(dir);
    }
}
