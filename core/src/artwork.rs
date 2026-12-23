//! Changing an album's cover or an artist's photo: the pictures Plex already has for it, new ones
//! looked up online, or one of the user's own. The one picked becomes Plex's (so every Plex app shows
//! it) and is kept when Plex refreshes the details. An album of the library folder (Windows) also
//! gets it as the cover.jpg in its folder.

use crate::covers::{base_title, itunes_full_art, same_artist};
use crate::plex::{photo_url, s};
use crate::{art, library, util, Core, Emit};
use anyhow::{bail, Context, Result};
use base64::Engine;
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;

/// Pictures bigger than this are shrunk to it before they're sent to Plex.
const MAX_SENT: u32 = 2000;
/// The biggest picture read (bytes).
const MAX_BYTES: usize = 40 * 1024 * 1024;

/// A picture to pick from.
#[derive(Serialize, Clone, Debug, Default, PartialEq)]
pub struct ArtChoice {
    /// What `art_set` takes to use it: Plex's name for one it has, or a web address.
    pub id: String,
    /// A small copy to show, and a bigger one.
    pub thumb: String,
    pub large: String,
    /// Where it's from, and what it's of.
    pub from: String,
    pub name: String,
    /// More about it: an album's artist, an edition's year and country.
    pub sub: String,
    /// It's the one in use.
    pub on: bool,
}

/// What's being changed, as Plex knows it, and the pictures Plex has for it.
#[derive(Serialize, Clone, Debug, Default)]
pub struct ArtTarget {
    /// Plex's number for the album or artist; empty for a folder album Plex doesn't have (yet).
    pub key: String,
    pub choices: Vec<ArtChoice>,
}

/// The picture picked: exactly one of these.
#[derive(Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct ArtPick {
    /// One Plex has (ArtChoice::id).
    pub plex: String,
    /// A web address (ArtChoice::id of a picture found online).
    pub url: String,
    /// The picture itself, as base64 or a data: URL.
    pub data: String,
    /// A picture file.
    pub path: String,
}

/// The new picture's addresses in Plex, for what's on screen.
#[derive(Serialize, Clone, Debug, Default)]
pub struct ArtDone {
    pub art_url: String,
    pub art_hd_url: String,
    pub photo_url: String,
    /// Saved in the folder, but Plex couldn't be given it: why.
    pub plex_error: String,
}

fn is_key(key: &str) -> bool {
    !key.is_empty() && key.bytes().all(|b| b.is_ascii_digit())
}

/// Where Plex got a picture, in words.
fn plex_source(m: &Value) -> &'static str {
    let id = s(&m["ratingKey"]);
    match s(&m["provider"]).as_str() {
        _ if id.starts_with("upload:") => "Added by you",
        "local" => "From your files",
        _ if id.starts_with("media:") => "From your files",
        _ => "Plex",
    }
}

fn plex_choices(v: &Value, small: impl Fn(&str) -> String, large: impl Fn(&str) -> String) -> Vec<ArtChoice> {
    let list = v["MediaContainer"]["Metadata"].as_array().or_else(|| v["MediaContainer"]["Photo"].as_array());
    list.into_iter()
        .flatten()
        .filter_map(|m| {
            let id = s(&m["ratingKey"]);
            let thumb = [s(&m["thumb"]), s(&m["key"])].into_iter().find(|t| !t.is_empty())?;
            (!id.is_empty()).then(|| ArtChoice {
                id,
                thumb: small(&thumb),
                large: large(&thumb),
                from: plex_source(m).into(),
                name: String::new(),
                sub: String::new(),
                on: m["selected"].as_bool().unwrap_or_else(|| s(&m["selected"]) == "1"),
            })
        })
        .collect()
}

/// Deezer's artists with a photo: only the ones of that name when there are any.
fn deezer_artists(v: &Value, q: &str) -> Vec<ArtChoice> {
    let all: Vec<ArtChoice> = v["data"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|r| {
            let big = s(&r["picture_xl"]);
            (!big.is_empty() && !big.contains("/artist//")).then(|| ArtChoice { thumb: s(&r["picture_medium"]), large: big.clone(), id: big, from: "Deezer".into(), name: s(&r["name"]), sub: String::new(), on: false })
        })
        .collect();
    let same: Vec<ArtChoice> = all.iter().filter(|c| same_artist(q, &c.name)).cloned().collect();
    if same.is_empty() { all } else { same }
}

/// Photos on Wikimedia Commons (JPEG or PNG, not tiny), the best match first.
fn commons_photos(v: &Value) -> Vec<ArtChoice> {
    let mut list: Vec<(u64, ArtChoice)> = v["query"]["pages"]
        .as_object()
        .into_iter()
        .flat_map(|o| o.values())
        .filter_map(|p| {
            let i = &p["imageinfo"][0];
            let (w, h) = (i["width"].as_u64()?, i["height"].as_u64()?);
            let thumb = s(&i["thumburl"]);
            if w.min(h) < 400 || thumb.is_empty() || !matches!(s(&i["mime"]).as_str(), "image/jpeg" | "image/png") {
                return None;
            }
            // The originals can be tens of megabytes: a ready-made smaller copy where there is one.
            let sized = |px: u32| thumb.replacen("/330px-", &format!("/{px}px-"), 1);
            let can = thumb.contains("/330px-");
            let id = if can && w > 1920 { sized(1920) } else { s(&i["url"]) };
            let large = if can && w > 960 { sized(960) } else { id.clone() };
            let title = s(&p["title"]);
            let name = title.strip_prefix("File:").unwrap_or(&title);
            let name = name.rsplit_once('.').map_or(name, |(n, _)| n).replace('_', " ");
            Some((p["index"].as_u64().unwrap_or(999), ArtChoice { id, thumb, large, from: "Wikimedia".into(), name, sub: String::new(), on: false }))
        })
        .collect();
    list.sort_by_key(|(i, _)| *i);
    list.into_iter().map(|(_, c)| c).collect()
}

impl Core {
    /// Plex's number for what's being changed, and the pictures it has. `id` is an album ("plex:…" or
    /// a folder of the library), or for an artist one of their albums.
    pub fn art_target(&self, kind: &str, id: &str, name: &str) -> Result<ArtTarget> {
        let key = match kind {
            "artist" => self.plex_artist_key(name, Some(id))?,
            "album" => match id.strip_prefix(crate::plexlib::PREFIX) {
                Some(rk) => rk.to_string(),
                None if self.settings().plex.section_key.is_empty() => String::new(),
                None => {
                    let dir = self.library.read().unwrap_or_else(|e| e.into_inner()).dir_path(library::norm_id(id));
                    // (Plex out of reach: the folder's cover can still be changed)
                    self.plex_album_for_dir(&dir).ok().flatten().unwrap_or_default()
                }
            },
            _ => bail!("Only albums and artists have artwork to change."),
        };
        if key.is_empty() {
            return Ok(ArtTarget::default());
        }
        if !is_key(&key) {
            bail!("Plex doesn't have that any more. Refresh the library.");
        }
        let v = self.plex_get(&format!("/library/metadata/{key}/posters"), &[])?;
        let ctx = self.stream_ctx();
        // (a picture Plex only knows the address of is shown from there)
        let at = |t: &str, size: u32| if t.starts_with("http") { t.to_string() } else { photo_url(&ctx, t, size, false) };
        Ok(ArtTarget { choices: plex_choices(&v, |t| at(t, 300), |t| at(t, 800)), key })
    }

    /// Pictures found online at one `source`: "deezer", "apple" or "musicbrainz" for albums, "deezer"
    /// or "wikimedia" for artists. `artist` and `album` are given while the search is still for the
    /// album itself; `q` is what was typed.
    pub fn art_search(&self, kind: &str, source: &str, q: &str, artist: &str, album: &str) -> Result<Vec<ArtChoice>> {
        let q = q.trim();
        if q.is_empty() {
            bail!("Type what to look for.");
        }
        let mut out = match (kind, source) {
            ("artist", "deezer") => deezer_artists(&self.deezer("search/artist", &[("q", q), ("limit", "25")])?, q),
            ("artist", "wikimedia") => {
                let v: Value = self
                    .http
                    .get("https://commons.wikimedia.org/w/api.php")
                    .query(&[
                        ("action", "query"),
                        ("format", "json"),
                        ("generator", "search"),
                        ("gsrnamespace", "6"),
                        ("gsrlimit", "30"),
                        ("gsrsearch", &format!("filetype:bitmap intitle:\"{}\"", q.replace('"', " "))),
                        ("prop", "imageinfo"),
                        ("iiprop", "url|size|mime"),
                        ("iiurlwidth", "330"),
                    ])
                    .timeout(Duration::from_secs(20))
                    .send()
                    .context("Couldn't reach Wikimedia")?
                    .error_for_status()?
                    .json()?;
                commons_photos(&v)
            }
            ("album", "deezer") => self.deezer("search/album", &[("q", q), ("limit", "25")])?["data"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(|r| {
                    let big = s(&r["cover_xl"]);
                    (!big.is_empty() && !big.contains("/cover//")).then(|| ArtChoice {
                        thumb: s(&r["cover_medium"]),
                        large: big.clone(),
                        id: big,
                        from: "Deezer".into(),
                        name: s(&r["title"]),
                        sub: s(&r["artist"]["name"]),
                        on: false,
                    })
                })
                .collect(),
            ("album", "apple") => self
                .itunes("search", &[("term", q), ("media", "music"), ("entity", "album"), ("limit", "25")])?
                .iter()
                .filter_map(|r| {
                    let small = s(&r["artworkUrl100"]);
                    Some(ArtChoice {
                        id: itunes_full_art(&small)?,
                        thumb: small.replace("100x100bb", "300x300bb"),
                        large: small.replace("100x100bb", "800x800bb"),
                        from: "Apple Music".into(),
                        name: s(&r["collectionName"]),
                        sub: s(&r["artistName"]),
                        on: false,
                    })
                })
                .collect(),
            ("album", "musicbrainz") => {
                let title = if album.is_empty() { q.to_string() } else { base_title(album) };
                // Every edition can have a cover of its own (one without is left out by the page).
                self.mb_search(artist, &title)?
                    .into_iter()
                    .filter(|r| r.score >= 80 && !r.id.is_empty())
                    .take(15)
                    .map(|r| {
                        let at = |size: u32| format!("https://coverartarchive.org/release/{}/front-{size}", r.id);
                        let note = [r.date.get(..4).unwrap_or(""), r.country.as_str()].into_iter().filter(|x| !x.is_empty()).collect::<Vec<_>>().join(", ");
                        ArtChoice {
                            id: at(1200),
                            thumb: at(250),
                            large: at(500),
                            from: "MusicBrainz".into(),
                            name: r.title,
                            sub: note,
                            on: false,
                        }
                    })
                    .collect()
            }
            _ => bail!("Plexora can't look for pictures there."),
        };
        let mut seen = std::collections::HashSet::new();
        out.retain(|c| seen.insert(c.id.clone()));
        Ok(out)
    }

    /// The picture picked, read and made sure it's one: a JPEG of at most MAX_SENT pixels.
    fn art_bytes(&self, key: &str, pick: &ArtPick) -> Result<Vec<u8>> {
        let bytes = if !pick.path.is_empty() {
            std::fs::read(&pick.path).with_context(|| format!("Couldn't read {}", pick.path))?
        } else if !pick.data.is_empty() {
            let b64 = pick.data.rsplit_once(',').map_or(pick.data.as_str(), |(_, d)| d);
            base64::engine::general_purpose::STANDARD.decode(b64.trim()).context("That image couldn't be read.")?
        } else if !pick.plex.is_empty() {
            let v = self.plex_get(&format!("/library/metadata/{key}/posters"), &[])?;
            let at = plex_choices(&v, str::to_string, str::to_string).into_iter().find(|c| c.id == pick.plex).context("Plex doesn't have that picture any more.")?.thumb;
            if at.starts_with("http") { self.web_picture(&at)? } else { self.plex_bytes(&at, Duration::from_secs(30))? }
        } else {
            self.web_picture(&pick.url)?
        };
        let (w, h) = library::image_dims(&bytes).context("That image couldn't be read. Try a JPEG or PNG.")?;
        if w.max(h) <= MAX_SENT && matches!(image::guess_format(&bytes), Ok(image::ImageFormat::Jpeg)) {
            return Ok(bytes);
        }
        art::fit_jpeg(&bytes, MAX_SENT, 92).context("That image couldn't be read. Try a JPEG or PNG.")
    }

    fn web_picture(&self, url: &str) -> Result<Vec<u8>> {
        if !(url.starts_with("https://") || url.starts_with("http://")) {
            bail!("That isn't a picture's web address.");
        }
        let resp = self.http.get(url).timeout(Duration::from_secs(60)).send().context("Couldn't download the picture")?;
        if !resp.status().is_success() {
            bail!("Couldn't download the picture ({}).", resp.status());
        }
        if resp.content_length().map_or(false, |n| n > MAX_BYTES as u64) {
            bail!("That picture is too big.");
        }
        Ok(resp.bytes()?.to_vec())
    }

    /// Use a picture: in Plex for `key`, and for an album of the library folder also as its cover.jpg
    /// (with `embed` in its songs too).
    pub fn art_set(&self, kind: &str, id: &str, key: &str, pick: &ArtPick, embed: bool, emit: &Emit) -> Result<ArtDone> {
        if !matches!(kind, "album" | "artist") {
            bail!("Only albums and artists have artwork to change.");
        }
        let mut done = ArtDone::default();
        let folder = kind == "album" && !id.starts_with(crate::plexlib::PREFIX);
        if !is_key(key) && !(folder && key.is_empty()) {
            bail!("Plex doesn't have that any more. Refresh the library.");
        }
        let before = if key.is_empty() { None } else { self.plex_album_thumb(key).ok().flatten() };
        if folder {
            let jpeg = self.art_bytes(key, pick)?;
            util::write_atomic(&self.cover_cache_path(id), &jpeg)?;
            let r = self.cover_apply(&[id.to_string()], embed, !key.is_empty(), emit)?;
            if r.albums == 0 {
                bail!("{}", r.errors.first().cloned().unwrap_or_else(|| "The cover couldn't be saved.".into()));
            }
            done.plex_error = r.plex_error;
        } else {
            let sent = if pick.plex.is_empty() {
                let jpeg = self.art_bytes(key, pick)?;
                self.plex_upload_poster(key, &jpeg)
            } else {
                self.plex_call(Method::PUT, &format!("/library/metadata/{key}/poster"), &[("url", pick.plex.clone())]).map(|_| ())
            };
            sent.map_err(|e| {
                let why = format!("{e:#}");
                if why.contains("403") || why.contains("401") { anyhow::anyhow!("Plex didn't allow it. Only the server's owner can change artwork.") } else { e }
            })?;
            // (kept as it is when Plex refreshes the details)
            let _ = self.plex_lock_art(key, if kind == "artist" { "8" } else { "9" });
        }
        if key.is_empty() {
            return Ok(done);
        }
        // Its new address: Plex can take a moment.
        let mut thumb = String::new();
        for wait in [0, 300, 700, 1500] {
            std::thread::sleep(Duration::from_millis(wait));
            thumb = self.plex_album_thumb(key).ok().flatten().unwrap_or_default();
            if !thumb.is_empty() && Some(&thumb) != before.as_ref() {
                break;
            }
        }
        if !thumb.is_empty() {
            if kind == "album" {
                self.plex_lib_set_thumb(key, &thumb);
            }
            let ctx = self.stream_ctx();
            done.art_url = photo_url(&ctx, &thumb, 300, false);
            done.art_hd_url = photo_url(&ctx, &thumb, 2000, true);
            done.photo_url = photo_url(&ctx, &thumb, 800, false);
        }
        Ok(done)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit;
    use serde_json::json;

    fn jpeg_b64() -> String {
        let mut b = Vec::new();
        image::DynamicImage::new_rgb8(8, 8).write_to(&mut std::io::Cursor::new(&mut b), image::ImageFormat::Png).unwrap();
        format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(b))
    }

    #[test]
    fn lists_plexs_pictures_and_uses_one() {
        let (bx, asked) = testkit::plex("art-pick", |a| match (a.method.as_str(), a.path.as_str()) {
            ("GET", "/library/metadata/201/posters") => Some(
                json!({"MediaContainer": {"Metadata": [
                    {"key": "/library/metadata/201/file?url=upload%3A%2F%2Fposters%2Fab", "ratingKey": "upload://posters/ab", "thumb": "/library/metadata/201/file?url=upload%3A%2F%2Fposters%2Fab", "selected": true},
                    {"key": "https://example.com/a.jpg", "ratingKey": "https://example.com/a.jpg", "thumb": "https://example.com/a.jpg", "selected": false, "provider": "x"},
                    {"ratingKey": "", "thumb": "/x"}
                ]}})
                .to_string(),
            ),
            ("GET", "/library/metadata/201") => Some(json!({"MediaContainer": {"Metadata": [{"ratingKey": "201", "thumb": "/library/metadata/201/thumb/9"}]}}).to_string()),
            ("PUT", _) => Some(String::new()),
            _ => None,
        });
        let core = bx.core();
        let t = core.art_target("album", "plex:201", "").unwrap();
        assert_eq!((t.key.as_str(), t.choices.len()), ("201", 2));
        assert!(t.choices[0].on && !t.choices[1].on);
        assert_eq!((t.choices[0].from.as_str(), t.choices[1].from.as_str()), ("Added by you", "Plex"));
        assert!(t.choices[0].thumb.contains("/photo/:/transcode"));
        assert_eq!(t.choices[1].thumb, "https://example.com/a.jpg");
        let pick = ArtPick { plex: "https://example.com/a.jpg".into(), ..Default::default() };
        let done = core.art_set("album", "plex:201", "201", &pick, false, &testkit::quiet()).unwrap();
        assert!(done.art_url.contains("thumb%2F9"), "{}", done.art_url);
        let log = asked.lock().unwrap();
        let put: Vec<_> = log.iter().filter(|a| a.method == "PUT").collect();
        assert_eq!((put[0].path.as_str(), put[0].get("url").as_deref()), ("/library/metadata/201/poster", Some("https://example.com/a.jpg")));
        assert_eq!((put[1].get("thumb.locked").as_deref(), put[1].get("type").as_deref(), put[1].get("id").as_deref()), (Some("1"), Some("9"), Some("201")));
    }

    #[test]
    fn sends_a_picture_of_ones_own_for_an_artist() {
        let (bx, asked) = testkit::plex("art-own", |a| match (a.method.as_str(), a.path.as_str()) {
            ("POST", "/library/metadata/77/posters") | ("PUT", _) => Some(String::new()),
            ("GET", "/library/metadata/77") => Some(json!({"MediaContainer": {"Metadata": [{"thumb": "/library/metadata/77/thumb/3"}]}}).to_string()),
            _ => None,
        });
        let core = bx.core();
        let own = ArtPick { data: jpeg_b64(), ..Default::default() };
        assert!(core.art_set("artist", "", "77", &own, false, &testkit::quiet()).unwrap().photo_url.contains("thumb%2F3"));
        {
            let log = asked.lock().unwrap();
            assert!(log.iter().any(|a| a.method == "POST"));
            assert!(log.iter().any(|a| a.get("type").as_deref() == Some("8")));
        }
        // Not a picture, or not a key of Plex's: nothing is sent.
        let sent = || asked.lock().unwrap().iter().filter(|a| a.method != "GET").count();
        let n = sent();
        let bad = ArtPick { data: "bm90IGFuIGltYWdl".into(), ..Default::default() };
        assert!(core.art_set("artist", "", "77", &bad, false, &testkit::quiet()).is_err());
        assert!(core.art_set("artist", "", "77/../1", &own, false, &testkit::quiet()).is_err());
        assert!(core.art_set("artist", "", "", &own, false, &testkit::quiet()).is_err());
        assert_eq!(sent(), n);
    }

    #[test]
    fn reads_what_the_searches_find() {
        let d = json!({"data": [
            {"name": "Daft Punk", "picture_medium": "m", "picture_xl": "https://x/artist/1/1000.jpg"},
            {"name": "Justice", "picture_medium": "m", "picture_xl": "https://x/artist/2/1000.jpg"},
            {"name": "Daft Punk Tribute", "picture_medium": "m", "picture_xl": "https://x/artist//1000.jpg"}
        ]});
        assert_eq!(deezer_artists(&d, "daft punk").len(), 1);
        assert_eq!(deezer_artists(&d, "somebody else").len(), 2);
        let c = json!({"query": {"pages": {
            "1": {"index": 2, "title": "File:Daft_Punk_live.jpg", "imageinfo": [{"width": 5000, "height": 3000, "mime": "image/jpeg", "url": "https://u/o.jpg", "thumburl": "https://t/a.jpg/330px-a.jpg"}]},
            "2": {"index": 1, "title": "File:Small.png", "imageinfo": [{"width": 800, "height": 800, "mime": "image/png", "url": "https://u/s.png", "thumburl": "https://t/s.png/330px-s.png"}]},
            "3": {"index": 3, "title": "File:Tiny.jpg", "imageinfo": [{"width": 90, "height": 90, "mime": "image/jpeg", "url": "u", "thumburl": "t"}]}
        }}});
        let got = commons_photos(&c);
        assert_eq!(got.iter().map(|c| (c.name.as_str(), c.id.as_str())).collect::<Vec<_>>(), [("Small", "https://u/s.png"), ("Daft Punk live", "https://t/a.jpg/1920px-a.jpg")]);
    }
}
