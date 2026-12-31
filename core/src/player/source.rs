//! A seekable byte stream over HTTP for the decoder. The file is fetched in blocks with Range
//! requests by a background thread that reads ahead, so playback starts as soon as the first
//! blocks arrive and a seek jumps straight to the right place instead of downloading up to it.
//!
//! When the server goes away part-way through a file, the thread keeps asking for the rest until
//! it's back; `Feed` tells the engine how things stand, so it can wait without reading.

use std::io::{self, Read, Seek, SeekFrom};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use anyhow::{anyhow, Context, Result};
use reqwest::blocking::{Client, Response};
use reqwest::header::{CONTENT_LENGTH, CONTENT_RANGE, RANGE};
use reqwest::StatusCode;

const BLOCK: usize = 256 * 1024;
/// Once a file holds more than this in memory, blocks far behind the reader are dropped (and
/// fetched again if it seeks back). Ordinary songs never get there; long hi-res mixes might.
const KEEP_BYTES: usize = 192 * 1024 * 1024;
/// How long a read waits for the network before giving up on the song.
const READ_TIMEOUT: Duration = Duration::from_secs(30);
/// How many times in a row the rest of a file is asked for before giving up: about an hour's worth.
const TRIES: u32 = 240;

/// How long to wait before asking a server that didn't answer again.
pub fn retry_wait(tries: u32) -> Duration {
    Duration::from_secs(if tries > 24 { 15 } else { u64::from(tries.clamp(1, 5)) })
}

/// Given a link, looks for the Plex server and returns the link at the address it answers at now.
pub type Relink = Arc<dyn Fn(&str) -> String + Send + Sync>;

/// How songs are fetched.
#[derive(Clone)]
pub struct Net {
    /// For Plex's conversions, which may pause for a while.
    pub http: Client,
    /// For files: gives up sooner on a connection that has gone quiet.
    pub quick: Client,
    pub relink: Relink,
}

impl Net {
    /// Just a client: links are used as they are.
    pub fn plain(http: &Client) -> Net {
        Net { http: http.clone(), quick: http.clone(), relink: Arc::new(|u| u.to_string()) }
    }
}

/// Why a song couldn't be opened.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Fail {
    /// It's the song: trying again won't help.
    Song,
    /// The server is there but not ready (it's starting, say).
    Busy,
    /// The server took too long over it.
    Slow,
    /// The server can't be reached.
    Away,
}

/// The server answered that it can't right now (502, 503 or 504).
fn not_ready(s: StatusCode) -> bool {
    matches!(s.as_u16(), 502..=504)
}

struct State {
    blocks: Vec<Option<Box<[u8]>>>,
    /// Total size, when the server says (it doesn't for a live conversion).
    len: Option<u64>,
    /// The server honours Range requests, so any block can be fetched on its own.
    ranged: bool,
    /// Where the reader is: the downloader works from here.
    want: u64,
    stored: usize,
    /// A live conversion reached its end (its length is known from then on).
    finished: bool,
    error: Option<String>,
    /// The server has stopped answering, and the rest is being asked for again and again.
    lost: bool,
    /// The reader wanted something that the server didn't send.
    cut: bool,
    closed: bool,
}

impl State {
    fn nblocks(&self) -> Option<usize> {
        self.len.map(|l| (l as usize).div_ceil(BLOCK))
    }
    fn has(&self, b: usize) -> bool {
        self.blocks.get(b).is_some_and(|x| x.is_some())
    }
    /// The first block still to fetch: at or after the reader, else anywhere before it.
    fn next_missing(&self) -> Option<usize> {
        let n = self.nblocks()?;
        let from = (self.want as usize / BLOCK).min(n);
        (from..n).chain(0..from).find(|&b| !self.has(b))
    }
    fn store(&mut self, b: usize, data: Vec<u8>) {
        if self.blocks.len() <= b {
            self.blocks.resize_with(b + 1, || None);
        }
        if self.blocks[b].is_none() {
            self.stored += data.len();
            self.blocks[b] = Some(data.into_boxed_slice());
        }
        if self.ranged && self.stored > KEEP_BYTES {
            // Drop what's well behind the reader, but keep the first and last blocks: decoders
            // reread headers, and some formats keep an index at the end.
            let keep_from = (self.want as usize / BLOCK).saturating_sub(16);
            let last = self.blocks.len().saturating_sub(2);
            for i in 2..keep_from.min(last) {
                if let Some(d) = self.blocks[i].take() {
                    self.stored -= d.len();
                }
                if self.stored <= KEEP_BYTES * 3 / 4 {
                    break;
                }
            }
        }
    }
}

struct Inner {
    st: Mutex<State>,
    cv: Condvar,
}

impl Inner {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.st.lock().unwrap_or_else(|e| e.into_inner())
    }
}

/// How a song's stream is doing, for the engine.
#[derive(Clone)]
pub struct Feed(Arc<Inner>);

impl Feed {
    /// Whether the next `margin` bytes can be read without waiting (or there's no use in waiting).
    pub fn ready(&self, margin: u64) -> bool {
        let st = self.0.lock();
        if st.error.is_some() || st.finished {
            return true;
        }
        let need = st.len.map_or(st.want + margin, |l| l.min(st.want + margin));
        let mut b = st.want as usize / BLOCK;
        while ((b * BLOCK) as u64) < need {
            if !st.has(b) {
                return false;
            }
            b += 1;
        }
        true
    }
    /// The server doesn't answer.
    pub fn lost(&self) -> bool {
        self.0.lock().lost
    }
    /// The song broke off because of the connection, rather than ending.
    pub fn cut(&self) -> bool {
        self.0.lock().cut
    }
    /// Any part of it can be asked for on its own, so it carries on by itself.
    pub fn ranged(&self) -> bool {
        self.0.lock().ranged
    }
    pub(super) fn mend(&self) {
        self.0.lock().cut = false;
    }
}

pub struct HttpSource {
    inner: Arc<Inner>,
    pos: u64,
}

/// What the server said about the file.
pub struct SourceInfo {
    pub content_type: String,
}

impl HttpSource {
    /// Starts fetching `url`. Returns once the server has answered (so a bad link fails here).
    /// `live`: it's a conversion, made as it's sent.
    pub fn open(net: &Net, url: &str, live: bool) -> Result<(HttpSource, SourceInfo), (Fail, anyhow::Error)> {
        let client = if live { &net.http } else { &net.quick };
        let resp = client
            .get(url)
            .header(RANGE, "bytes=0-")
            .send()
            .map_err(|e| {
                let why = if e.is_builder() { Fail::Song } else if e.is_timeout() && !e.is_connect() { Fail::Slow } else { Fail::Away };
                (why, anyhow::Error::new(e).context("Can't reach the Plex server"))
            })?;
        let status = resp.status();
        if !status.is_success() {
            return Err((if not_ready(status) { Fail::Busy } else { Fail::Song }, anyhow!("Plex answered {status} for this song")));
        }
        let ranged = status.as_u16() == 206;
        let len = if ranged {
            // "bytes 0-1234/1235"
            resp.headers()
                .get(CONTENT_RANGE)
                .and_then(|v| v.to_str().ok())
                .and_then(|s| s.rsplit('/').next())
                .and_then(|s| s.trim().parse::<u64>().ok())
        } else {
            resp.headers().get(CONTENT_LENGTH).and_then(|v| v.to_str().ok()).and_then(|s| s.parse::<u64>().ok())
        };
        let content_type = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_string();
        let st = State {
            blocks: Vec::new(),
            len,
            ranged: ranged && len.is_some(),
            want: 0,
            stored: 0,
            finished: false,
            error: None,
            lost: false,
            cut: false,
            closed: false,
        };
        let inner = Arc::new(Inner { st: Mutex::new(st), cv: Condvar::new() });
        let (i2, c2, r2, u2) = (inner.clone(), client.clone(), net.relink.clone(), url.to_string());
        std::thread::Builder::new()
            .name("player-fetch".into())
            .spawn(move || download(i2, c2, r2, u2, resp))
            .context("Couldn't start a download thread")
            .map_err(|e| (Fail::Song, e))?;
        Ok((HttpSource { inner, pos: 0 }, SourceInfo { content_type }))
    }

    pub fn feed(&self) -> Feed {
        Feed(self.inner.clone())
    }
}

/// Reads up to one block from the response. Returns fewer bytes only at the end of the body.
fn read_block(resp: &mut Response, buf: &mut Vec<u8>) -> io::Result<()> {
    buf.clear();
    let mut chunk = [0u8; 64 * 1024];
    while buf.len() < BLOCK {
        let want = (BLOCK - buf.len()).min(chunk.len());
        match resp.read(&mut chunk[..want]) {
            Ok(0) => break,
            Ok(n) => buf.extend_from_slice(&chunk[..n]),
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

fn download(inner: Arc<Inner>, client: Client, relink: Relink, mut url: String, first: Response) {
    let fail = |msg: String| {
        let mut st = inner.lock();
        st.error = Some(msg);
        inner.cv.notify_all();
    };
    let mut resp = Some(first);
    let mut b = 0usize;
    let mut failures = 0u32;
    let mut buf = Vec::with_capacity(BLOCK);
    loop {
        // Read the current response block by block until the reader wants something else.
        if let Some(r) = resp.as_mut() {
            let res = read_block(r, &mut buf);
            let mut st = inner.lock();
            if st.closed {
                return;
            }
            let more = match res {
                Err(e) => {
                    failures += 1;
                    st.lost = true;
                    inner.cv.notify_all();
                    if !st.ranged {
                        drop(st);
                        fail(format!("Lost the connection to Plex: {e}"));
                        return;
                    }
                    false
                }
                Ok(()) => {
                    failures = 0;
                    st.lost = false;
                    let got = buf.len();
                    if got > 0 {
                        st.store(b, std::mem::replace(&mut buf, Vec::with_capacity(BLOCK)));
                        b += 1;
                    }
                    inner.cv.notify_all();
                    if got < BLOCK {
                        // The end of this response.
                        if !st.ranged {
                            let total = (b.saturating_sub(1) * BLOCK + got) as u64;
                            st.len = Some(st.len.map_or(total, |l| l.min(total)));
                            st.finished = true;
                            inner.cv.notify_all();
                            return;
                        }
                        false
                    } else if st.ranged {
                        // Carry on unless the reader jumped elsewhere (a seek), or this reaches
                        // blocks that were fetched before.
                        let wb = st.want as usize / BLOCK;
                        let jumped = !st.has(wb) && (wb + 1 < b || wb > b + 1);
                        !jumped && !st.has(b)
                    } else {
                        true
                    }
                }
            };
            if more {
                continue;
            }
            resp = None;
        }
        // Wait for something to fetch, then ask for the file from there.
        let start = {
            let mut st = inner.lock();
            loop {
                if st.closed {
                    return;
                }
                if let Some(nb) = st.next_missing() {
                    break nb;
                }
                st = inner.cv.wait_timeout(st, Duration::from_millis(500)).map(|(g, _)| g).unwrap_or_else(|e| e.into_inner().0);
            }
        };
        if failures > 0 {
            let until = Instant::now() + retry_wait(failures);
            let mut st = inner.lock();
            while !st.closed && Instant::now() < until {
                let left = until.saturating_duration_since(Instant::now());
                st = inner.cv.wait_timeout(st, left).map(|(g, _)| g).unwrap_or_else(|e| e.into_inner().0);
            }
            if st.closed {
                return;
            }
        }
        if failures > 1 {
            url = relink(&url);
        }
        match client.get(&url).header(RANGE, format!("bytes={}-", start * BLOCK)).send() {
            Ok(r) if r.status().as_u16() == 206 => {
                resp = Some(r);
                b = start;
            }
            Ok(r) if !not_ready(r.status()) => {
                fail(format!("Plex answered {} when asked for part of the song", r.status()));
                return;
            }
            r => {
                failures += 1;
                inner.lock().lost = true;
                inner.cv.notify_all();
                if failures > TRIES {
                    fail(match r {
                        Ok(r) => format!("Plex answered {}", r.status()),
                        Err(e) => format!("Lost the connection to Plex: {e}"),
                    });
                    return;
                }
            }
        }
    }
}

impl Read for HttpSource {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        let deadline = Instant::now() + READ_TIMEOUT;
        let mut st = self.inner.lock();
        if st.want != self.pos {
            st.want = self.pos;
            self.inner.cv.notify_all();
        }
        loop {
            if let Some(len) = st.len {
                if self.pos >= len {
                    return Ok(0);
                }
            }
            let b = (self.pos / BLOCK as u64) as usize;
            let off = (self.pos % BLOCK as u64) as usize;
            if let Some(Some(block)) = st.blocks.get(b) {
                if off < block.len() {
                    let n = (block.len() - off).min(out.len());
                    out[..n].copy_from_slice(&block[off..off + n]);
                    self.pos += n as u64;
                    st.want = self.pos;
                    return Ok(n);
                }
                if st.finished {
                    return Ok(0);
                }
            }
            if st.finished && st.len.is_some_and(|l| self.pos >= l) {
                return Ok(0);
            }
            let now = Instant::now();
            if st.error.is_some() || st.lost || now >= deadline {
                st.cut = true;
            }
            if let Some(e) = &st.error {
                return Err(io::Error::new(io::ErrorKind::Other, e.clone()));
            }
            if st.lost {
                return Err(io::Error::new(io::ErrorKind::Other, "Lost the connection to Plex"));
            }
            if now >= deadline {
                return Err(io::Error::new(io::ErrorKind::TimedOut, "Plex stopped sending the song"));
            }
            st = self.inner.cv.wait_timeout(st, (deadline - now).min(Duration::from_millis(250))).map(|(g, _)| g).unwrap_or_else(|e| e.into_inner().0);
        }
    }
}

impl Seek for HttpSource {
    fn seek(&mut self, to: SeekFrom) -> io::Result<u64> {
        let len = self.inner.lock().len;
        let pos = match to {
            SeekFrom::Start(p) => p as i64,
            SeekFrom::Current(d) => self.pos as i64 + d,
            SeekFrom::End(d) => match len {
                Some(l) => l as i64 + d,
                None => return Err(io::Error::new(io::ErrorKind::Unsupported, "length not known yet")),
            },
        };
        if pos < 0 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "seek before the start"));
        }
        self.pos = pos as u64;
        let mut st = self.inner.lock();
        st.want = self.pos;
        self.inner.cv.notify_all();
        Ok(self.pos)
    }
}

impl symphonia::core::io::MediaSource for HttpSource {
    fn is_seekable(&self) -> bool {
        let st = self.inner.lock();
        st.ranged || st.finished
    }
    fn byte_len(&self) -> Option<u64> {
        self.inner.lock().len
    }
}

impl Drop for HttpSource {
    fn drop(&mut self) {
        let mut st = self.inner.lock();
        st.closed = true;
        st.blocks.clear();
        self.inner.cv.notify_all();
    }
}
