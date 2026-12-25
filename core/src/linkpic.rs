//! A picture or video from a link, for Home's banner and the Library page's pictures. The page can't
//! read other sites' files itself, so it's fetched here and handed over whole. A link to a web page
//! gives the picture that page shows when it's shared.

use crate::Core;
use anyhow::{anyhow, bail, Result};
use reqwest::blocking::Response;
use reqwest::Url;
use serde::Serialize;
use std::io::Read;
use std::time::Duration;

/// The most a link may bring: it's all in memory at once, on a phone too.
const MAX: u64 = 60 * 1024 * 1024;
/// How much of a web page is read, looking for its picture (it's named near the top).
const PAGE_MAX: u64 = 2 * 1024 * 1024;
const TIMEOUT: Duration = Duration::from_secs(180);

#[derive(Serialize, Clone, Debug, PartialEq)]
pub struct LinkMedia {
    /// Its file name, as in the link (or "Picture from example.com" when the link has none).
    pub name: String,
    /// "image/png", "video/mp4"...
    #[serde(rename = "type")]
    pub mime: String,
    #[serde(skip)]
    pub bytes: Vec<u8>,
}

impl LinkMedia {
    /// For the page: a line of JSON (name and type), then the file as it is.
    pub fn packed(self) -> Vec<u8> {
        let mut out = serde_json::to_vec(&self).unwrap_or_default();
        out.push(b'\n');
        out.extend_from_slice(&self.bytes);
        out
    }
}

/// The link as typed or pasted: "example.com/a.jpg" works too.
fn parse(link: &str) -> Result<Url> {
    let link = link.trim();
    let full = if link.contains("://") { link.to_string() } else { format!("https://{link}") };
    let url = Url::parse(&full).ok().filter(|u| matches!(u.scheme(), "http" | "https"));
    url.ok_or_else(|| anyhow!("That isn't a link to a picture or video. It should start with https://"))
}

/// What a file is, from its first bytes (servers often name the type wrong, or not at all).
fn sniff(b: &[u8]) -> Option<&'static str> {
    if b.starts_with(b"\x89PNG") {
        return Some("image/png");
    }
    if b.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return Some("image/jpeg");
    }
    if b.starts_with(b"GIF8") {
        return Some("image/gif");
    }
    if b.starts_with(b"RIFF") && b.get(8..12) == Some(b"WEBP") {
        return Some("image/webp");
    }
    if b.starts_with(&[0x1A, 0x45, 0xDF, 0xA3]) {
        return Some("video/webm");
    }
    if b.get(4..8) == Some(b"ftyp") {
        return Some(match b.get(8..12) {
            Some(b"avif" | b"avis") => "image/avif",
            Some(b"heic" | b"heix" | b"mif1") => "image/heic",
            _ => "video/mp4",
        });
    }
    None
}

/// The file's name in the link, still as it's written there (%20 and all).
fn name_of(url: &Url, mime: &str) -> String {
    let last = url.path_segments().and_then(|mut s| s.next_back()).unwrap_or_default();
    if last.contains('.') {
        return last.to_string();
    }
    let what = if mime.starts_with("video/") { "Video" } else { "Picture" };
    format!("{what} from {}", url.host_str().unwrap_or("a link"))
}

/// An attribute's value in a tag, quoted either way.
fn attr<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let low = tag.to_ascii_lowercase();
    ['"', '\''].into_iter().find_map(|q| {
        let key = format!("{name}={q}");
        let at = low.match_indices(&key).find(|(i, _)| tag[..*i].ends_with(char::is_whitespace))?.0 + key.len();
        let end = tag[at..].find(q)?;
        Some(&tag[at..at + end])
    })
}

/// The picture (or, with `video`, a video file) a web page gives for itself.
fn page_media(page: &str, base: &Url, video: bool) -> Option<Url> {
    let metas: Vec<(String, &str)> = page
        .split('<')
        .filter(|t| t.get(..5).is_some_and(|s| s.eq_ignore_ascii_case("meta ")))
        .filter_map(|t| {
            let key = attr(t, "property").or_else(|| attr(t, "name"))?;
            Some((key.to_ascii_lowercase(), attr(t, "content").filter(|c| !c.is_empty())?))
        })
        .collect();
    let link = |c: &str| base.join(&c.replace("&amp;", "&")).ok().filter(|u| matches!(u.scheme(), "http" | "https"));
    let is_file = |u: &Url| [".mp4", ".webm"].iter().any(|e| u.path().to_ascii_lowercase().ends_with(e));
    let all = |keys: &[&str]| -> Vec<Url> {
        keys.iter().flat_map(|k| metas.iter().filter(move |(m, _)| m == k)).filter_map(|(_, c)| link(c)).collect()
    };
    // (og:video is often a player's page, not a video)
    let clip = video.then(|| all(&["og:video:secure_url", "og:video:url", "og:video"]).into_iter().find(is_file)).flatten();
    clip.or_else(|| all(&["og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src"]).into_iter().next())
}

impl Core {
    /// The picture (or video) at `link`. `video`: a video will do too.
    pub fn link_media(&self, link: &str, video: bool) -> Result<LinkMedia> {
        let resp = self.link_get(parse(link)?)?;
        let base = resp.url().clone();
        match read_media(resp)? {
            Got::Media(m) => Ok(m),
            Got::Page(page) => {
                let url = page_media(&page, &base, video).ok_or_else(|| anyhow!("That's a web page without a picture to use. Open the picture itself and copy its link."))?;
                match read_media(self.link_get(url)?)? {
                    Got::Media(m) => Ok(m),
                    Got::Page(_) => bail!("That web page's picture couldn't be read. Open the picture itself and copy its link."),
                }
            }
        }
    }

    fn link_get(&self, url: Url) -> Result<Response> {
        let host = url.host_str().unwrap_or("the site").to_string();
        let resp = self
            .http
            .get(url)
            .header("Accept", "image/avif,image/webp,image/*,video/*,*/*;q=0.8")
            .timeout(TIMEOUT)
            .send()
            .map_err(|e| if e.is_timeout() { anyhow!("{host} took too long to answer") } else { anyhow!("Couldn't reach {host}") })?;
        match resp.status().as_u16() {
            200..=299 => Ok(resp),
            401 | 403 => bail!("{host} doesn't let other apps open that link"),
            404 | 410 => bail!("There's nothing at that link any more"),
            n => bail!("{host} couldn't send it (error {n})"),
        }
    }
}

enum Got {
    Media(LinkMedia),
    Page(String),
}

fn read_media(mut resp: Response) -> Result<Got> {
    let too_big = || anyhow!("That file is over {} MB. Save it to this device and pick it from there.", MAX / 1024 / 1024);
    let broke = |_| anyhow!("The download stopped partway. Try again.");
    let url = resp.url().clone();
    let said = resp.headers().get("content-type").and_then(|v| v.to_str().ok()).unwrap_or_default();
    let said = said.split(';').next().unwrap_or_default().trim().to_ascii_lowercase();
    let size = resp.content_length().unwrap_or(0);

    let mut bytes = Vec::new();
    resp.by_ref().take(64).read_to_end(&mut bytes).map_err(broke)?;
    let mime = match sniff(&bytes) {
        Some(m) => m.to_string(),
        None if said.starts_with("image/") || said.starts_with("video/") => said,
        None if said.contains("html") => {
            resp.take(PAGE_MAX).read_to_end(&mut bytes).map_err(broke)?;
            return Ok(Got::Page(String::from_utf8_lossy(&bytes).into_owned()));
        }
        None => bail!("That link isn't a picture or video"),
    };
    if size > MAX {
        return Err(too_big());
    }
    resp.take(MAX + 1).read_to_end(&mut bytes).map_err(broke)?;
    if bytes.len() as u64 > MAX {
        return Err(too_big());
    }
    Ok(Got::Media(LinkMedia { name: name_of(&url, &mime), mime, bytes }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::Sandbox;
    use std::io::Write;
    use std::net::TcpListener;

    const PNG: &[u8] = b"\x89PNG\r\n\x1a\nthe rest of it";

    /// A little web site: each path's status, type and body.
    fn site(pages: Vec<(&'static str, u16, &'static str, Vec<u8>)>) -> String {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let at = format!("http://{}", l.local_addr().unwrap());
        std::thread::spawn(move || {
            for s in l.incoming() {
                let mut s = s.unwrap();
                let mut head = Vec::new();
                let mut b = [0u8; 1];
                while !head.ends_with(b"\r\n\r\n") && s.read(&mut b).unwrap_or(0) == 1 {
                    head.push(b[0]);
                }
                let head = String::from_utf8_lossy(&head).into_owned();
                let path = head.split(' ').nth(1).unwrap_or_default();
                let (status, kind, body) = pages.iter().find(|p| p.0 == path).map_or((404, "text/plain", &[][..]), |p| (p.1, p.2, &p.3[..]));
                let _ = write!(s, "HTTP/1.1 {status} x\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len());
                let _ = s.write_all(body);
            }
        });
        at
    }

    #[test]
    fn links_as_people_paste_them() {
        assert_eq!(parse(" https://a.com/b.jpg ").unwrap().as_str(), "https://a.com/b.jpg");
        assert_eq!(parse("a.com/b.jpg").unwrap().as_str(), "https://a.com/b.jpg");
        assert!(parse("file:///etc/passwd").is_err());
        assert!(parse("").is_err());
        assert!(parse("just some words").is_err());
    }

    #[test]
    fn a_file_says_what_it_is() {
        assert_eq!(sniff(PNG), Some("image/png"));
        assert_eq!(sniff(b"RIFF\0\0\0\0WEBPVP8 "), Some("image/webp"));
        assert_eq!(sniff(b"\0\0\0\x20ftypavif"), Some("image/avif"));
        assert_eq!(sniff(b"\0\0\0\x20ftypisom"), Some("video/mp4"));
        assert_eq!(sniff(b"<!doctype html>"), None);
        assert_eq!(sniff(b""), None);
    }

    #[test]
    fn a_pages_own_picture() {
        let base = Url::parse("https://a.com/x/page").unwrap();
        let page = r#"<META content='/pic.jpg?a=1&amp;b=2' property="og:image"><meta property="og:video" content="https://a.com/embed/1"><meta property="og:video" content="/clip.mp4">"#;
        assert_eq!(page_media(page, &base, false).unwrap().as_str(), "https://a.com/pic.jpg?a=1&b=2");
        assert_eq!(page_media(page, &base, true).unwrap().as_str(), "https://a.com/clip.mp4");
        assert!(page_media("<p>nothing</p><meta property=\"og:image\" content=\"\">", &base, true).is_none());
    }

    #[test]
    fn pictures_from_links() {
        let sb = Sandbox::new("linkpic");
        let at = site(vec![
            ("/a%20b.png", 200, "application/octet-stream", PNG.to_vec()),
            ("/pic", 200, "image/png", PNG.to_vec()),
            ("/page", 200, "text/html; charset=utf-8", format!("<html><head>{}<meta property=\"og:image\" content=\"/pic\">", " ".repeat(200)).into_bytes()),
            ("/loop", 200, "text/html", b"<meta property=\"og:image\" content=\"/loop\">".to_vec()),
            ("/bare", 200, "text/html", b"<p>hello</p>".to_vec()),
            ("/song", 200, "audio/mpeg", b"ID3".to_vec()),
            ("/no", 403, "text/html", vec![]),
        ]);
        let get = |p: &str| sb.core().link_media(&format!("{at}{p}"), true);
        let err = |p: &str| get(p).unwrap_err().to_string();

        let m = get("/a%20b.png").unwrap();
        assert_eq!((m.name.as_str(), m.mime.as_str(), &m.bytes[..]), ("a%20b.png", "image/png", PNG));
        let packed = m.packed();
        let cut = packed.iter().position(|b| *b == b'\n').unwrap();
        assert_eq!(&packed[..cut], br#"{"name":"a%20b.png","type":"image/png"}"#);
        assert_eq!(&packed[cut + 1..], PNG);

        let m = get("/page").unwrap();
        assert_eq!((m.name.as_str(), &m.bytes[..]), ("Picture from 127.0.0.1", PNG));
        assert!(err("/loop").contains("couldn't be read"));
        assert!(err("/bare").contains("without a picture"));
        assert!(err("/song").contains("isn't a picture"));
        assert!(err("/no").contains("doesn't let"));
        assert!(err("/gone").contains("nothing at that link"));
    }
}
