'use strict';
/* Plexora's page, part 6 of 16 (index.html loads them in order): library data, album art, favourites and Home. */
/* ---------- data ---------- */
// Whether the albums are being asked for (`on`), which one that is counting from the start (`n`). A
// library browsed in Plex for the first time has none kept: they only come once Plex answers.
const LIB_WAIT = { on: false, n: 0 };
async function loadAlbums() {
  S.source = await invoke('library_source').catch(() => 'none');
  const n = ++LIB_WAIT.n;
  LIB_WAIT.on = S.source !== 'none';
  const albums = S.source === 'none' ? [] : await call('library_albums', {}, { quiet: true }).catch(() => []);
  if (n !== LIB_WAIT.n) return; // (asked again meanwhile)
  LIB_WAIT.on = false;
  S.albums = albums;
  S.albumById = new Map(S.albums.map((a) => [a.id, a]));
  S.albumByDir = null; // (made again when it's needed: albumIdOf)
  for (const id of [...S.sel]) if (!S.albumById.has(id)) S.sel.delete(id);
  songsStale();
}
async function loadDevices() {
  S.devices = await call('list_devices', {}, { quiet: true }).catch(() => []);
}
/* ---------- the newest albums ("Recently added") ----------
   A library browsed in Plex: Plex's own dates. A library folder (Windows) with Plex set up too: as
   Plex added them, like Plex (its order fetched now and then: plex_recent_albums), and above them
   any album newer than anything Plex has (copied in, not scanned by Plex yet). Without Plex: when
   each came into the folder (library.rs, Track::added_at). */
const PLEX_RECENT = { list: null, at: 0, busy: false };
const RECENT_ROUTE = 'browse:recent'; // its See all: the newest songs, on a page of their own (TR_SETS)
function plexRecent() {
  const plex = S.settings?.plex || {};
  if (S.source !== 'local' || !plex.section_key || !plex.server_url) return null;
  if (!PLEX_RECENT.busy && Date.now() - PLEX_RECENT.at > 5 * 60000) {
    PLEX_RECENT.busy = true;
    invoke('plex_recent_albums')
      .then((list) => {
        const changed = JSON.stringify(list) !== JSON.stringify(PLEX_RECENT.list);
        PLEX_RECENT.list = list;
        if (changed && ['home', RECENT_ROUTE].includes(S.route) && !S.drawer && !S.modal) go(S.route, false);
      })
      .catch(() => {}) // (Plex not reached: the folder's own order meanwhile)
      .finally(() => { PLEX_RECENT.at = Date.now(); PLEX_RECENT.busy = false; });
  }
  return PLEX_RECENT.list;
}
function recentAlbums(n) {
  const byFolder = [...S.albums].sort((a, b) => b.added - a.added);
  const plex = plexRecent();
  if (!plex?.length) return byFolder.slice(0, n);
  const top = plex[0].added;
  const inPlex = new Set(plex.map((r) => r.id));
  const fresh = byFolder.filter((a) => !inPlex.has(a.id) && a.added > top);
  const ordered = plex.map((r) => S.albumById.get(r.id)).filter(Boolean);
  const rest = byFolder.filter((a) => !inPlex.has(a.id) && a.added <= top);
  return [...fresh, ...ordered, ...rest].slice(0, n);
}
/* The newest songs. Songs of an album that came together (within a day of each other) stay together,
   in the album's order; songs added to an album later come on their own. In a Plex library, by when
   Plex added them; in a library folder, the albums go in the order recentAlbums has them. */
function recentSongs(n) {
  const by = new Map();
  for (const t of S.tracks || []) { if (!by.has(t.album_id)) by.set(t.album_id, []); by.get(t.album_id).push(t); }
  const pos = S.source === 'local' ? new Map(recentAlbums(Infinity).map((a, i) => [a.id, i])) : null;
  const lots = [];
  for (const [id, songs] of by) {
    songs.sort((a, b) => b.added - a.added);
    let lot = null;
    for (const t of songs) {
      if (!lot || lot.last - t.added > 86400) {
        lots.push(lot = { at: t.added, pos: pos ? (lot ? Infinity : pos.get(id) ?? Infinity) : 0, songs: [] });
      }
      lot.last = t.added;
      lot.songs.push(t);
    }
  }
  const order = (a, b) => (a === b ? 0 : a - b); // (Infinity too)
  lots.sort((a, b) => order(a.pos, b.pos) || b.at - a.at);
  const out = [];
  for (const { songs } of lots) {
    if (out.length >= n) break;
    out.push(...songs.sort((a, b) => (a.disc || 0) - (b.disc || 0) || (a.track || 0) - (b.track || 0) || trCmp(a.title, b.title)));
  }
  return out.slice(0, n);
}
async function loadPlaylists() {
  await loadDeleted(); // (kept here: no waiting for Plex)
  const n = ++PL.n;
  clearTimeout(PL.timer);
  if (!S.settings?.plex?.server_url) { S.plexPlaylists = null; PL.is = ''; return; }
  const slow = setTimeout(() => { if (n === PL.n && !PL.is) { PL.is = 'slow'; plShow(); } }, 4000);
  try {
    const list = await invoke('plex_playlists');
    if (n !== PL.n) return;
    const changed = JSON.stringify(list) !== JSON.stringify(S.plexPlaylists);
    S.plexPlaylists = list;
    const { is, tries } = PL;
    PL.is = '';
    PL.tries = 0;
    if (tries) plexBack();
    if (is || tries || n === 1) plShow(changed);
  } catch (e) {
    const kept = await invoke('plex_playlists_kept').catch(() => null);
    if (n !== PL.n) return;
    const changed = JSON.stringify(kept) !== JSON.stringify(S.plexPlaylists);
    S.plexPlaylists = kept;
    const { is } = PL;
    PL.is = 'away';
    PL.why = /^Can't reach/.test(String(e)) ? '' : String(e);
    PL.timer = setTimeout(loadPlaylists, Math.min(300, 20 * 2 ** PL.tries++) * 1000);
    if (is !== 'away' || changed) plShow(changed);
  } finally { clearTimeout(slow); }
}
/* ---------- Plex slow or away ----------
   The playlists from last time are shown (kept by the app: plex_playlists_kept) until Plex sends them,
   with a word about it once it's slow or can't be reached. `is`: '', 'slow' or 'away'; `why`: what Plex
   said, when it did answer; `n`: which asking is the newest. It's asked again by itself, less and less
   often, and when the window comes back to the front. */
const PL = { is: '', why: '', n: 0, tries: 0, timer: 0 };
// In the menu, above the playlists.
const plNavNote = () => (!PL.is || !(S.plexPlaylists?.length || OFF.playlists.length) ? ''
  : `<p class="nav-note" role="status">${PL.is === 'slow' ? 'Waiting for Plex.' : PL.why ? 'Plex didn\'t send the list.' : 'Plex can\'t be reached.'} ${S.plexPlaylists?.length ? 'Your list from last time:' : 'Your downloads:'}</p>`);
// In the menu, when there are none to show.
const plNavNone = () => (!S.settings?.plex?.server_url ? 'Connect Plex' : PL.is === 'away' ? (PL.why ? 'Plex didn\'t send the list' : 'Plex can\'t be reached') : !S.plexPlaylists ? 'Waiting for Plex…' : 'No playlists yet');
// What shows the playlists, drawn again: the page too when it's about them, or when the list `changed`.
function plShow(changed = false) {
  if (!LINK.ready) return; // (still starting: init draws)
  renderNav();
  if (S.drawer || S.menu) { setTimeout(plShow, 1500, changed); return; } // (drawing the page would close it)
  if (S.route === 'playlists' || (changed && ['home', 'library'].includes(S.route)) || (!PL.is && $('#plSongs .pl-away'))) go(S.route, false);
}
// Plex answers again after it was away: what it couldn't be asked for meanwhile.
function plexBack() {
  if (SONGS.why) songsRead();
  plexFollow();
  if (S.source === 'plex') invoke('scan_library').catch(() => {}); // ("library-changed" draws what's new)
  if (starsOn()) loadRatings();
}
window.addEventListener('focus', () => { if (PL.is === 'away') loadPlaylists(); });
// The pages made from the albums, once they're there.
function libShow() {
  if (S.drawer || S.menu) { setTimeout(libShow, 1500); return; }
  if (['home', 'library', 'albums', 'artists', 'tracks', 'search'].includes(S.route) || /^(browse|album|artist):/.test(S.route)) go(S.route, false);
}

/* ---------- downloads (offline) ----------
   Download on a playlist, an album or a song saves its songs on this device (the original files, or
   MP3 320 to save room); they then play from there, never streamed, and a downloaded playlist's or
   album's page and the player work with no connection. Download again to bring it up to date. One is
   fetched at a time; others asked for meanwhile wait for it (OFF.queue).
   What's downloaded, as these take it: { key, title, artist?, art_url, count }, the key as in OFF. */
async function loadOffline() {
  try {
    const s = await invoke('offline_state');
    OFF.files = new Map(Object.entries(s.files || {}));
    OFF.all = s.playlists || [];
    OFF.playlists = OFF.all.filter((x) => dlKind(x.key) === 'playlist');
    OFF.size = s.size || 0;
    if (!OFF.busy) OFF.busy = s.busy || '';
  } catch { /* nothing kept */ }
}
const dlKind = (key) => (key.startsWith('album:') ? 'album' : key.startsWith('song:') ? 'song' : 'playlist');
const offlineOf = (key) => OFF.all.find((x) => x.key === key);
const dlWaits = (key) => OFF.queue.some((x) => x.p.key === key);
const dlAlbum = (a) => ({ key: `album:${a.id}`, title: a.album, artist: a.artist || '', art_url: S.art.get(a.id) || '', count: a.tracks || 0 });
const dlSong = (t) => ({ key: `song:${t.key}`, title: t.title, artist: t.artist || '', art_url: t.art_url || '', count: 1 });
listen('offline', (e) => {
  const m = e.payload || {};
  if (m.finished) return;
  OFF.busy = m.key;
  OFF.progress = m;
  paintDl();
  if (S.route === BAR_ROUTE.downloads && !S.menu) browseDownloaded();
});
// The Download button of a playlist's or an album's page: what it shows now.
function dlState(key) {
  const k = offlineOf(key);
  if (OFF.busy === key) {
    const pr = OFF.progress?.key === key ? OFF.progress : null;
    return { icon: 'download', busy: true, text: pr?.total ? `Downloading ${pr.done} of ${pr.total}` : 'Downloading…', short: pr?.total ? `${pr.done}/${pr.total}` : '…' };
  }
  if (dlWaits(key)) return { icon: 'clock', text: 'Waiting to download' };
  if (k) return { icon: 'check', text: k.complete ? 'Downloaded' : `Downloaded ${k.saved} of ${k.count}` };
  return { icon: 'download', text: 'Download' };
}
// A round button beside Play: the icon (and the count while it downloads), the words as its name.
function paintDl() {
  const b = $('#plDl');
  if (!b) return;
  const st = dlState(b.dataset.key);
  b.innerHTML = `${ic(st.icon)}${st.busy ? `<span>${st.short}</span>` : ''}`;
  b.title = st.text;
  b.setAttribute('aria-label', st.text);
  b.classList.toggle('busy', !!st.busy);
  b.classList.toggle('on', !!offlineOf(b.dataset.key));
}
// The mark before the name of a song that's on this device.
const dlMark = (key) => (key && OFF.files.has(key) ? `<span class="dl-mark" title="On this device">${ic('download')}</span>` : '');
// The songs listed on a playlist's or an album's page, once what's here has changed.
function paintDlMarks() {
  $$('.pl-song[data-key] .ar-st > b').forEach((b) => {
    $('.dl-mark', b)?.remove();
    b.insertAdjacentHTML('afterbegin', dlMark(b.closest('[data-key]').dataset.key));
  });
}
// `anchor`: the button it's opened from (none: it goes where the menu it's a choice of was).
function dlMenu(anchor, p) {
  const r = anchor?.getBoundingClientRect();
  const k = offlineOf(p.key);
  const kind = dlKind(p.key);
  const items = OFF.busy === p.key ? [{ icon: 'stop', label: 'Stop downloading', hint: kind === 'song' ? '' : 'The songs saved so far stay', run: () => invoke('offline_cancel') }]
    : dlWaits(p.key) ? [
      { head: 'Waiting for another download' },
      { icon: 'x', label: 'Don\'t download it', run: () => { OFF.queue = OFF.queue.filter((x) => x.p.key !== p.key); dlChanged(); } },
    ]
    : k ? [
      { head: k.complete ? `On this device: ${fmtBytes(k.size)}` : `${k.saved} of ${plural(k.count, 'song')} on this device` },
      ...(kind === 'song' && k.complete ? [] : [{ icon: 'sync', label: k.complete ? 'Update the download' : 'Finish the download', hint: kind === 'song' ? '' : 'Fetches songs added since, and drops ones taken out', run: () => downloadPlaylist(p, k.quality) }]),
      { icon: 'x', label: 'Remove the download', hint: `Frees ${kind === 'playlist' ? '' : 'up to '}${fmtBytes(k.size)}; it streams again`, run: () => removeDownload(p) },
    ] : [
      { head: 'Download to play offline' },
      { icon: 'download', label: 'Original quality', hint: kind === 'song' ? 'The file as it is in Plex; a lossless one is about 30 MB' : 'The files as they are in Plex; lossless ones are big (about 30 MB a song)', run: () => downloadPlaylist(p, 'original') },
      { icon: 'download', label: 'MP3 320', hint: kind === 'song' ? 'Smaller (about 10 MB)' : 'Smaller (about 10 MB a song)', run: () => downloadPlaylist(p, 'mp3') },
    ];
  if (r) contextMenu(Math.max(8, r.right - 280), r.bottom + 6, items);
  else contextMenu(...(POP.at || [8, 8]), items);
}
// Download, as a choice in a song's or an album's menu.
const dlItem = (p) => ({ icon: offlineOf(p.key) ? 'check' : 'download', label: OFF.busy === p.key ? 'Downloading…' : dlWaits(p.key) ? 'Waiting to download…' : offlineOf(p.key) ? 'Downloaded…' : 'Download…', run: () => dlMenu(null, p) });
// (a song that isn't in Plex can't be downloaded)
const dlSongItem = (t) => (t?.key && t.title ? [dlItem(dlSong(t))] : []);
// Something was asked for, finished or taken off the list: everywhere that shows it.
function dlChanged() {
  paintDl();
  if (S.route === BAR_ROUTE.downloads) browseDownloaded();
}
// The next one waiting.
function dlNext() {
  const n = OFF.queue.shift();
  if (n) { OFF.drained = !OFF.queue.length; downloadPlaylist(n.p, n.quality); }
  else if (OFF.drained) { OFF.drained = false; setTimeout(autoDlTick, 1000); } // (favourites stood aside for them)
}
// quiet: a favourite kept downloaded by itself (no word unless something goes wrong, and only once
// for the same thing: DL_TOLD). Returns how it went (null: it couldn't be tried, or it waits).
const DL_TOLD = new Map();
async function downloadPlaylist(p, quality, { quiet = false } = {}) {
  if (OFF.busy) {
    if (quiet || OFF.busy === p.key) return null;
    if (!dlWaits(p.key)) OFF.queue.push({ p, quality });
    toast(`"${p.title}" downloads next, after what's downloading now.`);
    dlChanged();
    return null;
  }
  let res = null;
  const song = dlKind(p.key) === 'song';
  const news = (text) => { const old = DL_TOLD.get(p.key) === text; DL_TOLD.set(p.key, text); return !quiet || !old; };
  OFF.busy = p.key;
  OFF.progress = { key: p.key, done: 0, total: p.count || 0 };
  dlChanged();
  if (IS_ANDROID && !quiet) toast(`Downloading "${p.title}". It goes on with the screen off, or in another app.`, 'info', 6000);
  try {
    const r = await invoke('offline_download', { key: p.key, title: p.title, artist: p.artist || '', artUrl: p.art_url || '', quality, count: dlKind(p.key) === 'playlist' ? p.count || 0 : 0 });
    res = r;
    if (!r.failed && !r.cancelled) DL_TOLD.delete(p.key);
    const again = { label: 'Try again', run: () => downloadPlaylist(p, quality) };
    if (r.cancelled) toast(`Stopped downloading "${p.title}".${song ? '' : ' The songs saved so far play offline.'}`);
    else if (r.failed) {
      if (news(`${r.failed} ${r.error}`)) toast(song ? `Couldn't download ${r.error}` : `"${p.title}": ${plural(r.failed, 'song')} couldn't be downloaded (the rest play offline). ${r.error}`, 'warn', 10000, again);
    }
    else if (!quiet) toast(r.downloaded ? `"${p.title}" is downloaded (${fmtBytes(r.bytes)}): it plays without streaming, even with no connection.` : dlKind(p.key) === 'playlist' ? `"${p.title}" is up to date.` : `"${p.title}" is on this device.`, 'ok', 7000);
  } catch (e) {
    if (news(String(e))) toast(`Couldn't download "${p.title}". ${e}`, 'error', 9000);
  }
  OFF.busy = '';
  OFF.progress = null;
  await loadOffline();
  paintDl();
  paintDlMarks();
  renderNav();
  if (S.route === 'browse:downloaded' || S.route === 'playlists') go(S.route, false);
  dlNext();
  return res;
}
async function removeDownload(p) {
  try { await call('offline_remove', { key: p.key }); } catch { return; }
  await loadOffline();
  paintDl();
  paintDlMarks();
  renderNav();
  toast(`Removed the download of "${p.title}": it streams again.`);
  if (S.route === 'browse:downloaded' || S.route === 'playlists') go(S.route, false);
}
async function loadImportBadge() {
  if (!S.settings.import_path) { S.importGroups = []; return; }
  S.importGroups = await invoke('import_scan').catch(() => []);
}
// Reads the library again: the folder (a scan), or Plex's albums (a refresh).
async function scanLibrary() {
  if (S.source === 'none') { go(IS_ANDROID ? 'plex' : 'settings:library'); return; }
  try {
    const r = await runJob('scan', () => call('scan_library'));
    if (S.source === 'plex') toast(`Library refreshed: ${plural(r.albums, 'album')}${r.added ? `, ${r.added} new` : ''}${r.removed ? `, ${r.removed} gone` : ''}.`, 'ok', 5000);
    else toast(`Scan finished: ${plural(r.tracks, 'track')} in ${plural(r.albums, 'album')}, ${r.added} new, ${r.removed} removed${r.unreadable ? `, ${r.unreadable} unreadable` : ''}.`, 'ok', 7000);
    await loadAlbums();
    if (!curTrack()) renderDock();
    if (['home', 'albums', 'artists', 'tracks', RECENT_ROUTE].includes(S.route) || /^(artist|album):/.test(S.route)) go(S.route, false);
  } catch { /* shown */ }
}

function emptyState(icon, title, text, btnLabel, onClick) {
  view().innerHTML = `<div class="empty"><div class="art">${ic(icon)}</div><h2>${esc(title)}</h2><p>${text}</p>${btnLabel ? `<button class="btn primary lg" id="emptyBtn">${esc(btnLabel)}</button>` : ''}</div>`;
  if (btnLabel) $('#emptyBtn').onclick = onClick;
}
// The library pages need a library: the folder (Windows) or Plex's (Android, or Windows without a
// folder). Shows how to set one up when there's none.
function needLibrary() {
  if (LIB_WAIT.on && !S.albums.length && S.source !== 'none') {
    view().innerHTML = `<div class="empty" role="status"><div class="spinner"></div><h2>${S.source === 'plex' ? 'Waiting for Plex' : 'Opening your library'}</h2><p>${S.source === 'plex' ? 'Your albums show up here as soon as your server answers.' : 'Your albums show up here in a moment.'}</p></div>`;
    return true;
  }
  if (S.source !== 'none') return false;
  if (IS_ANDROID) {
    emptyState('plex', 'Connect to Plex', 'Plexora on your phone plays and manages the music on your Plex server. Sign in with Plex and pick your music library to get started.', 'Connect Plex', () => go('plex'));
    return true;
  }
  return needLocalLibrary();
}
// Pages that work on the files themselves (Cleanup) need the library folder, even when the albums
// are browsed in Plex.
function needLocalLibrary() {
  if (S.source === 'local') return false;
  emptyState('folder', 'Point Plexora at your library', 'Choose the music folder on your Synology: a mapped drive like M:\\ or a network path like \\\\DS920\\music.<br><span class="muted small">Away from home? Connect Plex instead, and the Albums, Artists and Tracks pages show your Plex library.</span>', 'Choose library folder', async () => {
    const p = await pickFolder('Choose your music library folder');
    if (!p) return;
    await saveSettings((s) => (s.library_path = p));
    await loadAlbums();
    await scanLibrary();
  });
  return true;
}

/* ---------- album art loading ---------- */
const artQueue = [];
let artBusy = 0;
function wantArt(id, size = 320) {
  return new Promise((resolve) => {
    if (S.art.has(id)) { resolve(S.art.get(id)); return; }
    artQueue.push({ id, size, resolve });
    pumpArt();
  });
}
function pumpArt() {
  while (artBusy < 4 && artQueue.length) {
    const job = artQueue.shift();
    if (S.art.has(job.id)) { job.resolve(S.art.get(job.id)); continue; }
    artBusy++;
    invoke('album_art', { id: job.id, size: job.size })
      .then((url) => { S.art.set(job.id, url || null); job.resolve(url || null); paintArt(job.id); })
      .catch(() => { S.art.set(job.id, null); job.resolve(null); })
      .finally(() => { artBusy--; pumpArt(); });
  }
}
function paintArt(id) {
  const url = S.art.get(id);
  if (!url) return;
  $$(`[data-art="${CSS.escape(id)}"] .ph`).forEach((ph) => {
    const img = document.createElement('img');
    img.src = url;
    img.alt = '';
    ph.replaceWith(img);
  });
}
function observeArt(root) {
  if (S.io) S.io.disconnect();
  S.io = new IntersectionObserver((entries) => {
    for (const en of entries) {
      if (!en.isIntersecting) continue;
      S.io.unobserve(en.target);
      wantArt(en.target.dataset.art);
    }
  }, { root: $('#main'), rootMargin: '500px' });
  $$('[data-art]', root).forEach((el) => { if (!S.art.has(el.dataset.art)) S.io.observe(el); });
}

/* =====================================================================
   HOME
   ===================================================================== */
/* ---------- the banner across the top (Customize › Home banner) ----------
   An image, an animated GIF or a video of your own, full width across the top of Home and fading
   into the page, the first section starting over its faded end. With glass it runs up under the top
   bar, which stays clear over it (a soft shade for the status bar) until it has scrolled away. A
   video plays silently, on a loop, and rests while the full-screen player covers it. The file is
   kept in the app's own storage (IndexedDB), so it stays when the original is moved or deleted.
   Without one, the cover of the album added last. On it: search and ⋮ (bannerMenu) in the top bar's
   top right, and at its foot you (picture, greeting, name, server) and the server's highlights. */
const BANNER = { url: '', type: '', name: '', loaded: false };
const BANNER_MAX = 300 * 1024 * 1024;
function mediaStore(mode, run) {
  return new Promise((ok, fail) => {
    const open = indexedDB.open('mh-media', 1);
    open.onupgradeneeded = () => open.result.createObjectStore('files');
    open.onerror = () => fail(open.error);
    open.onsuccess = () => {
      const tx = open.result.transaction('files', mode);
      const rq = run(tx.objectStore('files'));
      tx.oncomplete = () => { open.result.close(); ok(rq?.result); };
      tx.onerror = () => { open.result.close(); fail(tx.error); };
    };
  });
}
async function bannerLoad() {
  if (BANNER.loaded) return;
  BANNER.loaded = true;
  try {
    const rec = await mediaStore('readonly', (st) => st.get('banner'));
    if (rec?.blob) { BANNER.url = URL.createObjectURL(rec.blob); BANNER.type = rec.type || rec.blob.type || ''; BANNER.name = rec.name || ''; }
  } catch { /* none kept */ }
}
// What kind a picked file is: 'video', 'image' (a GIF too), or '' (neither).
function bannerKind(file) {
  const t = file.type || '';
  if (t.startsWith('video/') || /\.(mp4|webm|mov|m4v|mkv|3gp)$/i.test(file.name)) return 'video';
  if (t.startsWith('image/') || /\.(gif|png|jpe?g|webp|avif|bmp)$/i.test(file.name)) return 'image';
  return '';
}
async function bannerSet(file) {
  const kind = bannerKind(file);
  if (!kind) { toast(`${file.name} isn't an image, GIF or video.`, 'warn'); return false; }
  if (file.size > BANNER_MAX) { toast(`${file.name} is ${fmtBytes(file.size)}: a banner can be up to ${fmtBytes(BANNER_MAX)}. A shorter or smaller video will do.`, 'warn', 8000); return false; }
  const type = file.type || (kind === 'video' ? 'video/mp4' : 'image/*');
  if (file.size > 20 * 1024 * 1024) toast(`Keeping a copy of ${file.name} (${fmtBytes(file.size)})…`, 'info', 6000);
  try {
    await mediaStore('readwrite', (st) => st.put({ blob: file, type, name: file.name }, 'banner'));
  } catch (e) {
    toast(`Couldn't keep ${file.name} (${e?.message || 'no room'}).`, 'error', 8000);
    return false;
  }
  if (BANNER.url) URL.revokeObjectURL(BANNER.url);
  Object.assign(BANNER, { url: URL.createObjectURL(file), type, name: file.name, loaded: true });
  return true;
}
async function bannerClear() {
  try { await mediaStore('readwrite', (st) => st.delete('banner')); } catch { /* gone anyway below */ }
  if (BANNER.url) URL.revokeObjectURL(BANNER.url);
  Object.assign(BANNER, { url: '', type: '', name: '', loaded: true });
}
const bannerIsVideo = () => BANNER.type.startsWith('video/');
const bannerPos = (at = CUSTOM.bannerPos) => `50% ${at}%`;
function bannerMedia(cls = '') {
  const pos = bannerPos();
  if (!BANNER.url) return '';
  return bannerIsVideo()
    ? `<video class="${cls}" src="${BANNER.url}" style="object-position:${pos}" autoplay muted loop playsinline disablepictureinpicture disableremoteplayback></video>`
    : `<img class="${cls}" src="${BANNER.url}" style="object-position:${pos}" alt="">`;
}
// Without a banner of your own: the cover of the album added last, big enough for the screen's
// width (fetched once a session; the small one if that fails).
async function bannerArt(id) {
  if (BANNER.art?.id === id) return BANNER.art.url;
  let url = null;
  try { url = await invoke('album_art', { id, size: 1280 }); } catch { /* the small one below */ }
  url = url || (await wantArt(id));
  BANNER.art = { id, url };
  return url;
}
// A video banner rests while the full-screen player covers it or the app is away, and plays again after.
function bannerPlay(on) {
  const v = $('.hbanner video');
  if (v) { if (on && !NP.open && !document.hidden) v.play().catch(() => {}); else v.pause(); }
}
document.addEventListener('visibilitychange', () => bannerPlay(!document.hidden));
/* ---------- you, on the banner: picture, name, and your server's highlights ----------
   The picture is your Plex account's, or one of your own (kept like the banner, in the app); the
   name your Plex account's (else the server's). Both come from plex.tv once a session and are kept
   for the next start, so they show straight away. */
const ME = { pic: '', picLoaded: false, account: null };
try { ME.account = JSON.parse(localStorage.getItem('mh-account') || 'null'); } catch { /* asked for below */ }
async function meLoad() {
  if (!ME.picLoaded) {
    ME.picLoaded = true;
    try {
      const rec = await mediaStore('readonly', (st) => st.get('avatar'));
      if (rec?.blob) ME.pic = URL.createObjectURL(rec.blob);
    } catch { /* none of your own */ }
  }
  if (ME.asked || !S.settings?.plex?.token) return;
  ME.asked = true;
  invoke('plex_account').then((a) => {
    const same = JSON.stringify(a) === JSON.stringify(ME.account);
    ME.account = a;
    try { localStorage.setItem('mh-account', JSON.stringify(a)); } catch { /* this session */ }
    if (!same && S.route === 'home') homeMe();
  }).catch(() => { ME.asked = false; }); // (asked again next time Home shows)
}
async function meSetPic(file) {
  if (bannerKind(file) !== 'image') { toast(`${file.name} isn't an image.`, 'warn'); return false; }
  if (file.size > 25 * 1024 * 1024) { toast(`${file.name} is ${fmtBytes(file.size)}: a picture can be up to 25 MB.`, 'warn'); return false; }
  try { await mediaStore('readwrite', (st) => st.put({ blob: file, type: file.type, name: file.name }, 'avatar')); } catch (e) {
    toast(`Couldn't keep ${file.name} (${e?.message || 'no room'}).`, 'error', 8000);
    return false;
  }
  if (ME.pic) URL.revokeObjectURL(ME.pic);
  ME.pic = URL.createObjectURL(file);
  return true;
}
async function meClearPic() {
  try { await mediaStore('readwrite', (st) => st.delete('avatar')); } catch { /* gone anyway below */ }
  if (ME.pic) URL.revokeObjectURL(ME.pic);
  ME.pic = '';
}
// A file picked from the phone or PC (null if none was): a tap on one of the app's own buttons opens
// the picker, which is what the system asks for.
function pickFile(accept) {
  return new Promise((done) => {
    const inp = document.createElement('input');
    inp.type = 'file';
    inp.accept = accept;
    inp.hidden = true;
    document.body.append(inp);
    inp.onchange = () => { done(inp.files?.[0] || null); inp.remove(); };
    inp.addEventListener('cancel', () => { done(null); inp.remove(); });
    inp.click();
  });
}
// Whether this device can show a file (a broken one, or a kind it doesn't know, can't be a banner).
function mediaShows(file) {
  return new Promise((done) => {
    const url = URL.createObjectURL(file);
    const video = bannerKind(file) === 'video';
    const el = video ? document.createElement('video') : new Image();
    const end = (ok) => { clearTimeout(late); el.onerror = null; el.removeAttribute('src'); URL.revokeObjectURL(url); done(ok); };
    const late = setTimeout(() => end(true), 8000); // (slow, not broken)
    el.onerror = () => end(false);
    if (video) { el.muted = true; el.preload = 'metadata'; el.onloadedmetadata = () => end(el.videoWidth > 0); } else el.onload = () => end(true);
    el.src = url;
  });
}
// A picture (with `video`, a video too) from a link: asks for the link, and hands the file to `use`
// (which keeps it, and says whether it could). What goes wrong is said under the link, to try another.
function pasteLink(title, video, use) {
  const m = modal(title, `<input type="text" inputmode="url" id="plkUrl" placeholder="https://…" aria-label="Link" autocomplete="off" autocapitalize="off" spellcheck="false" style="width:100%">
    <p class="muted small plk-say" role="status" style="margin:10px 0 0"></p>`,
    '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="plkGo">Use it</button>');
  const input = $('#plkUrl', m), btn = $('#plkGo', m), say = $('.plk-say', m);
  const here = () => S.modal?.[1] === m;
  say.textContent = `Paste a link to ${video ? 'an image, a GIF or a video' : 'an image or a GIF'}. A copy is kept in the app.`;
  input.focus();
  const go = async () => {
    const link = input.value.trim();
    if (!link || btn.disabled) { input.focus(); return; }
    btn.disabled = input.disabled = true;
    say.innerHTML = '<span class="spinner sm"></span> Getting it…';
    let file, bad = '';
    try {
      const all = new Uint8Array(await invoke('link_media', { link, video }));
      const cut = all.indexOf(10); // (a line saying what it is, then the file)
      const is = JSON.parse(new TextDecoder().decode(all.subarray(0, cut)));
      let name = is.name;
      try { name = decodeURIComponent(name); } catch { /* as it is */ }
      file = new File([all.subarray(cut + 1)], name, { type: is.type });
      if (!video && bannerKind(file) !== 'image') bad = 'That\'s a video. Only an image or a GIF works here.';
      else if (!(await mediaShows(file))) bad = 'This device can\'t show that file. Try a JPG, PNG, GIF, WebP or MP4.';
    } catch (e) { bad = String(e?.message || e); }
    if (!here()) return; // (closed meanwhile)
    if (!bad) { closeModal(); use(file); return; }
    btn.disabled = input.disabled = false;
    say.textContent = bad;
    input.focus();
    input.select();
  };
  btn.onclick = go;
  input.onkeydown = (e) => { if (e.key === 'Enter') go(); };
}
const meName = () => ME.account?.name || S.settings?.plex?.server_name || 'Plexora';
function mePicHtml() {
  const src = ME.pic || ME.account?.thumb || '';
  const letter = esc((meName().trim()[0] || '?').toUpperCase());
  return src ? `<img src="${esc(src)}" alt="" data-letter="${letter}">` : `<span>${letter}</span>`;
}
function greeting() {
  const h = new Date().getHours();
  return h < 5 ? 'Up late' : h < 12 ? 'Good morning' : h < 18 ? 'Good afternoon' : 'Good evening';
}
// The server's highlights: what's in the library, each opening its page.
function homeStats() {
  const artists = new Set(S.albums.map((a) => a.artist)).size;
  const songs = S.albums.reduce((n, a) => n + (a.tracks || 0), 0);
  const hires = S.source === 'local' ? S.albums.filter((a) => a.hires).length : 0;
  return [
    ['album', plural(S.albums.length, 'album'), 'albums'],
    ['artist', plural(artists, 'artist'), 'artists'],
    songs && ['tracks', plural(songs, 'song'), 'tracks'],
    S.plexPlaylists?.length && ['playlist', plural(S.plexPlaylists.length, 'playlist'), 'playlists'],
    OFF.all.length && ['download', `${OFF.all.length.toLocaleString()} downloaded`, 'browse:downloaded'],
    hires && ['tracks', `${hires.toLocaleString()} hi-res`, 'albums'],
  ].filter(Boolean);
}
function homeMeHtml() {
  const plex = S.settings?.plex || {};
  const via = { home: 'At home', outside: 'Away from home', relay: 'Through Plex\'s relay' }[plex.server_via] || '';
  const server = S.source === 'plex' ? plex.server_name || 'Plex' : S.source === 'local' ? 'Your library folder' : '';
  return `<div class="hb-me">
      <button class="hb-pfp" id="hbPfp" title="Your picture" aria-label="Your picture: change it">${mePicHtml()}</button>
      <div class="hb-who"><div class="hb-k">${greeting()}</div><h2 class="hb-name ellipsis">${esc(meName())}</h2>
        ${server ? `<div class="hb-sub ellipsis">${S.source === 'plex' ? `<i class="hb-dot ${plex.server_via === 'relay' ? 'slow' : ''}"></i>` : ''}${esc(server)}${via ? ` • ${via}` : ''}</div>` : ''}</div>
    </div>
    <div class="hb-stats">${homeStats().map(([icon, label]) => `<span class="hb-stat">${ic(icon)}${esc(label)}</span>`).join('')}</div>`;
}
// Redraws just you on the banner (the account or picture arrived or changed).
function homeMe() {
  const box = $('.hbanner .hb-over');
  if (!box) return;
  box.innerHTML = homeMeHtml();
  bindHomeMe(box);
}
function bindHomeMe(box) {
  bindRoutes(box);
  picFallback(box);
  $('#hbPfp', box).onclick = (e) => meMenu(e.currentTarget, homeMe);
}
// Your picture, when it doesn't load (offline, say): the first letter of the name instead.
function picFallback(root) {
  $$('img[data-letter]', root).forEach((im) => im.addEventListener('error', () => { const s = document.createElement('span'); s.textContent = im.dataset.letter; im.replaceWith(s); }, { once: true }));
}
// Your picture's menu (on Home's banner, and at the top of the Library page); `after` redraws it.
function meMenu(anchor, after) {
  const r = anchor.getBoundingClientRect();
  contextMenu(r.left, r.bottom + 6, [
    { head: meName() },
    { icon: 'chart', label: 'Your stats', hint: 'What you play most, and your year\'s recap', run: () => go('stats') },
    { icon: 'image', label: 'Change your picture', hint: 'An image or GIF from this device', run: async () => { const f = await pickFile('image/*'); if (f && (await meSetPic(f))) after(); } },
    ...(ME.pic ? [{ icon: 'plex', label: ME.account?.thumb ? 'Use your Plex picture' : 'Remove your picture', run: async () => { await meClearPic(); after(); } }] : []),
  ]);
}
// The banner's height, set on Home itself: a slider floating under the top bar, the banner taller or
// shorter as it's dragged. Kept when Done is tapped, or when Home is left.
function bannerAdjust() {
  bannerAdjustDone();
  const hb = $('.hbanner');
  if (!hb) return;
  const el = document.createElement('div');
  el.className = 'hb-adjust';
  el.setAttribute('role', 'group');
  el.setAttribute('aria-label', 'Banner height');
  el.innerHTML = `<span class="k">Height</span><input type="range" min="${BANNER_H.min}" max="${BANNER_H.max}" step="1" value="${CUSTOM.bannerH}" aria-label="Banner height, as a share of the screen"><output>${CUSTOM.bannerH}%</output><button class="btn sm primary">Done</button>`;
  document.body.append(el);
  const range = $('input', el);
  range.oninput = () => {
    hb.style.setProperty('--hb-v', range.value);
    // Below what you and the highlights need, it stays at its shortest.
    const floor = $('.hb-zone', hb).offsetHeight > (innerHeight * range.value) / 100 + 2;
    $('output', el).textContent = floor ? 'Shortest' : `${range.value}%`;
    S.onScroll?.(); // (the top bar turns to glass where the banner ends)
  };
  range.oninput();
  $('button', el).onclick = bannerAdjustDone;
  range.focus();
}
function bannerAdjustDone() {
  const el = $('.hb-adjust');
  if (!el) return;
  const v = +$('input', el).value;
  el.remove();
  if (v !== CUSTOM.bannerH) { CUSTOM.bannerH = v; saveCustom(); }
}
// The banner's ⋮: what it shows and how.
function bannerMenu(anchor) {
  const r = anchor.getBoundingClientRect();
  const redo = () => { if (S.route === 'home') VIEWS.home(); };
  const use = async (f) => { if (f && (await bannerSet(f))) { redo(); toast(`${f.name} is the banner now.`, 'ok'); } };
  const pick = async (accept) => use(await pickFile(accept));
  contextMenu(r.right - 250, r.bottom + 6, [
    { head: 'Banner' },
    { icon: 'image', label: 'Image or GIF', hint: 'From this device', run: () => pick('image/*') },
    { icon: 'video', label: 'Video', hint: 'Plays silently, on a loop', run: () => pick('video/*') },
    { icon: 'link', label: 'Paste a link', hint: 'To an image, GIF or video online', run: () => pasteLink('Banner from a link', true, use) },
    ...(BANNER.url ? [{ icon: 'album', label: 'Use the newest album cover', hint: 'Instead of yours', run: async () => { await bannerClear(); redo(); } }] : []),
    { icon: 'image', label: 'Your picture', hint: 'The round one beside your name', run: async () => { const f = await pickFile('image/*'); if (f && (await meSetPic(f))) homeMe(); } },
    { icon: 'expand', label: 'Height', hint: 'Drag a slider and watch it change', run: bannerAdjust },
    '-',
    { icon: 'palette', label: 'More banner settings', hint: 'Customize › Home banner', run: () => go('customize:banner') },
    { icon: 'x', label: 'Hide the banner', run: () => { setCustom((x) => { x.banner = false; }); redo(); toast('The banner is off. Customize › Home banner brings it back.', 'ok', 6000, { label: 'Undo', run: () => { setCustom((x) => { x.banner = true; }); redo(); } }); } },
  ]);
}
async function viewHome() {
  bannerAdjustDone(); // (Home redrawn with the height slider out: its height kept)
  // With the banner: search and its ⋮ in the top right, over it.
  // (In the wide layout a search box, and Edit layout.)
  const desk = deskOn();
  topbar({ icon: 'home', title: 'Home', actions: `${desk ? `<button class="search hb-tool dk-find" id="hbSearch">${ic('search')}<span>Artists, albums, songs, playlists</span></button><button class="iconbtn hb-tool" id="hbEdit" title="Edit layout: move things, change colours, save looks" aria-label="Edit layout">${ic('layout')}</button>` : CUSTOM.banner ? `<button class="iconbtn hb-tool" id="hbSearch" title="Search" aria-label="Search">${ic('search')}</button>` : ''}${CUSTOM.banner ? `<button class="iconbtn hb-tool" id="hbMore" title="Banner" aria-label="Banner options" aria-haspopup="menu">${ic('moreV')}</button>` : ''}` });
  if ($('#hbSearch')) $('#hbSearch').onclick = () => { S.q = ''; go('search'); };
  if ($('#hbEdit')) $('#hbEdit').onclick = () => dkToggle();
  if ($('#hbMore')) $('#hbMore').onclick = (e) => bannerMenu(e.currentTarget);
  if (needLibrary()) return;
  const route = S.route;
  await Promise.all([bannerLoad(), CUSTOM.banner ? meLoad() : null]);
  if (S.route !== route) return; // somewhere else meanwhile
  if (!S.albums.length) {
    if (S.source === 'plex') emptyState('plex', 'No albums from Plex', "Plex didn't send any albums. Check that the server is on and reachable, and that the right music library is picked on the Plex page.", 'Try again', scanLibrary);
    else emptyState('album', 'Scan your library', 'The first scan of a big NAS library can take a few minutes. After that only changes are read.', 'Scan library', scanLibrary);
    return;
  }
  // The banner: yours, or the cover of the album added last; you and your server's highlights over it.
  const newest = recentAlbums(16).find((a) => a.has_art);
  const banner = !CUSTOM.banner ? '' : `<div class="hbanner" style="--hb-v:${CUSTOM.bannerH}"><div class="hb-media" aria-hidden="true">${BANNER.url ? bannerMedia()
    : newest ? `<img data-banner-art="${esc(newest.id)}" alt="" style="object-position:${bannerPos()}">` : ''}</div>
    <div class="hb-zone"><div class="hb-over">${homeMeHtml()}</div></div></div>`;
  // The sections, in the order and with the layout set for each (⋮ beside a section's name, Edit Home
  // at the bottom, or the Customize page).
  HS.lists = {};
  HS.w = hsWidth();
  let secs = CUSTOM.home.filter((s) => s.on && HOME_SECTIONS[s.id]).map(hsHtml).join('');
  if (secs && desk) secs = `<div class="hs-wrap">${secs}</div>`; // (sections side by side: a section's span)
  view().innerHTML = banner + (secs || (banner ? '' : `<div class="empty"><div class="art">${ic('home')}</div><h2>Home is empty</h2><p>Every section of Home is turned off.</p><button class="btn primary" id="hsEmptyEdit">Choose what Home shows</button></div>`))
    + (secs || banner ? `<div class="hs-foot"><button class="btn ghost" id="hsEdit">${ic(desk ? 'layout' : 'grid')}${desk ? 'Edit layout' : 'Edit Home'}</button></div>` : '');
  const v = view();
  const hb = $('.hbanner', v);
  if (hb) {
    const art = $('[data-banner-art]', hb);
    if (art) bannerArt(art.dataset.bannerArt).then((url) => { if (url) art.src = url; });
    if (NP.open) bannerPlay(false);
    bindHomeMe($('.hb-over', hb));
    // The glass top bar stays clear over the banner, and turns to glass once it has scrolled away.
    const solid = () => {
      const r = hb.getBoundingClientRect();
      document.body.classList.toggle('hb-solid', r.bottom - Math.min(70, r.height * 0.2) < $('#topbar').getBoundingClientRect().bottom);
    };
    S.onScroll = solid;
    document.body.classList.add('hb-on');
    solid();
  }
  $$('.hs', v).forEach(hsBind);
  for (const id of ['hsEdit', 'hsEmptyEdit']) { const b = $(`#${id}`, v); if (b) b.onclick = () => (deskOn() ? dkOpen() : hsSections()); }
  observeArt(v);
  $$('.hs', v).forEach(hsAfter);
  dkHome();
}

/* ---------- Home's sections ----------
   Each shows one thing (HOME_SECTIONS) in a layout of its own (CUSTOM.home; HOME_LOOK has the usual
   ones): a row that scrolls sideways (one row or several) or a grid; big covers or a list beside
   small pictures; how many rows, and how many columns (or how many across the screen, in a row).
   ⋮ beside a section's name changes its layout, moves it or hides it; Edit Home at the bottom of
   the page turns sections on and off. Favourites (♥ on a playlist's or an artist's page) are kept
   on this device (FAVS). */
// kind: what it shows (its layout choices go with it); all: the page "See all" opens.
const HOME_SECTIONS = {
  flow: { icon: 'album', name: 'Cover Flow', long: 'Cover Flow (favourite playlists, artists or albums)', kind: 'flow' },
  quick: { icon: 'grid', name: 'Quick picks', long: 'Quick picks (what you played lately, and what\'s new)', kind: 'quick' },
  heroes: { icon: 'image', name: 'Highlights', long: 'Highlights (the big cards)', kind: 'hero' },
  mixes: { icon: 'stack', name: 'Mixes for you', long: 'Mixes for you (new every day)', kind: 'mix' },
  favorites: { icon: 'heart', name: 'Favourite playlists', kind: 'playlist' },
  pinned: { icon: 'pin', name: 'Pinned', long: 'Pinned (albums, artists, playlists, genres…)', kind: 'pin' },
  live: { icon: 'levels', name: 'Friends listening now', kind: 'friend', all: 'friends' },
  recent: { icon: 'clock', name: 'Recently added', long: 'Recently added songs', kind: 'song', all: RECENT_ROUTE },
  played: { icon: 'history', name: 'Recently played', kind: 'song' },
  playlists: { icon: 'playlist', name: 'Playlists', kind: 'playlist', all: 'playlists' },
  favArtists: { icon: 'artist', name: 'Favourite artists', kind: 'artist' },
  newMusic: { icon: 'bell', name: 'New from your favourite artists', long: 'New from your favourite artists (albums you don\'t have yet)', kind: 'new' },
  again: { icon: 'clock', name: 'Albums you played lately', kind: 'album' },
  most: { icon: 'tracks', name: 'Most played', long: 'Most played songs', kind: 'song', all: 'browse:most' },
  rated: { icon: 'star', name: 'Top rated', long: 'Top rated songs', kind: 'song', all: 'browse:rated' },
  rediscover: { icon: 'stack', name: 'Rediscover', long: 'Rediscover (other albums every day)', kind: 'album' },
  downloaded: { icon: 'download', name: 'Downloaded', long: 'Downloaded playlists', kind: 'playlist', all: 'browse:downloaded' },
  shortcuts: { icon: 'shuffle', name: 'Jump back in', kind: 'short' },
};
const HOME_LOOK = {
  quick: { look: 'grid', card: 'list', rows: 2, cols: 0 },
  flow: { look: 'row', card: 'cover', rows: 1, cols: 0, src: 'pl', pick: 'fav', cap: 'on', head: 'on', sub: 'on', tap: 'open', glass: 'clear' },
  hero: { look: 'grid', card: 'cover', rows: 1, cols: 0 },
  album: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  artist: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  new: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  playlist: { look: 'grid', card: 'list', rows: 4, cols: 0 },
  song: { look: 'row', card: 'list', rows: 4, cols: 0 },
  short: { look: 'grid', card: 'list', rows: 6, cols: 0 },
  mix: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  friend: { look: 'grid', card: 'list', rows: 4, cols: 0 },
  pin: { look: 'grid', card: 'cover', rows: 2, cols: 0 },
};
// What can be changed for each kind of section.
const hsCan = (kind) => (kind === 'flow' ? [] : kind === 'hero' ? ['look', 'cols'] : kind === 'short' || kind === 'friend' || kind === 'quick' ? ['look', 'rows', 'cols'] : ['look', 'card', 'rows', 'cols']);
// (Quick picks on a phone: two columns, so four rows unless set.)
const hsLook = (s) => ({ ...HOME_LOOK[HOME_SECTIONS[s.id].kind], ...(s.id === 'quick' && NARROW() ? { rows: 4 } : {}), ...s });
// lists: what each section shows now (for its taps); reroll: Rediscover's "Pick other albums";
// loading / failed: the library's songs (Most played, Top rated); w: the width laid out for.
const HS = { lists: {}, reroll: 0, failed: false, w: 0 };

/* ---------- favourites ---------- */
const FAVS = { pl: [], ar: [], al: [] }; // playlist keys, artist names, album ids: in the order they were picked
try {
  const f = JSON.parse(localStorage.getItem('mh-favs') || 'null');
  if (f) for (const k of ['pl', 'ar', 'al']) if (Array.isArray(f[k])) FAVS[k] = f[k].filter((x) => typeof x === 'string');
} catch { /* none yet */ }
function favSave() {
  try { localStorage.setItem('mh-favs', JSON.stringify(FAVS)); } catch { /* kept for this session */ }
  setupPush();
}
const isFav = (kind, id) => FAVS[kind].includes(id);
// Add (or take away) a favourite; its section on Home comes on if it was off. Returns whether it's one now.
function favToggle(kind, id, on = !isFav(kind, id)) {
  FAVS[kind] = FAVS[kind].filter((x) => x !== id);
  if (on) FAVS[kind].push(id);
  favSave();
  const sec = kind === 'pl' ? 'favorites' : kind === 'ar' ? 'favArtists' : 'flow'; // (favourite albums: in Cover Flow)
  if (kind !== 'al' && on && !CUSTOM.home.find((x) => x.id === sec)?.on) setCustom((x) => { x.home.find((s) => s.id === sec).on = true; });
  hsRedraw(sec);
  if (kind === 'ar') hsRedraw('newMusic');
  if (kind === 'pl' && on) setTimeout(autoDlTick, 500); // (kept downloaded, when that's on)
  return on;
}
// The ♥ on a playlist's or an artist's page.
function favButton(b, kind, id, name) {
  if (!b) return;
  const paint = () => {
    const on = isFav(kind, id);
    b.innerHTML = ic('heart');
    b.classList.toggle('on', on);
    b.setAttribute('aria-pressed', String(on));
    b.title = kind === 'al' ? (on ? 'A favourite album (tap to take it out)' : 'Add to your favourite albums') : on ? 'In your favourites on Home (tap to take it out)' : 'Add to your favourites on Home';
    b.setAttribute('aria-label', on ? `Take ${name} out of your favourites` : `Add ${name} to your favourites`);
  };
  paint();
  b.onclick = () => {
    const on = favToggle(kind, id);
    paint();
    if (kind === 'al') {
      // Favourite albums show in Cover Flow on Home, when it's set to them: offer to set it.
      const fl = CUSTOM.home.find((x) => x.id === 'flow');
      const shown = fl?.on && fl.src === 'al' && (fl.pick || 'fav') === 'fav';
      toast(on ? `${name} is in your favourite albums.` : `${name} is out of your favourite albums.`, 'ok', 4000,
        on ? (shown ? { label: 'See Home', run: () => go('home') } : { label: 'Show in Cover Flow', run: () => { setCustom((x) => { const c = x.home.find((s) => s.id === 'flow'); c.on = true; c.src = 'al'; c.pick = 'fav'; }); go('home'); } })
          : { label: 'Undo', run: () => { favToggle(kind, id, true); paint(); } });
      return;
    }
    toast(on ? `${name} is in your favourites on Home.` : `${name} is out of your favourites.`, 'ok', 4000,
      { label: on ? 'See Home' : 'Undo', run: () => { if (on) go('home'); else { favToggle(kind, id, true); paint(); } } });
  };
}
// Pick favourites from a list (with a search box when it's long). Their order on Home is the order picked.
function favPick(kind) {
  const pl = kind === 'pl';
  let all;
  if (pl) all = (S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists).map((p) => ({ id: p.key, name: p.title, sub: plural(p.count || 0, 'song'), art: p.art_url }));
  else {
    const by = new Map();
    for (const a of S.albums) by.set(a.artist, (by.get(a.artist) || 0) + 1);
    all = [...by].map(([name, n]) => ({ id: name, name, sub: plural(n, 'album'), art: ARTISTS.get(name)?.photo_url || '' }));
  }
  if (!all.length) { toast(pl ? 'There are no playlists yet.' : 'There are no artists yet.', 'info'); return; }
  const m = modal(pl ? 'Favourite playlists' : 'Favourite artists', `
    ${all.length > 10 ? `<input type="search" id="favQ" class="fav-q" placeholder="${pl ? 'Find a playlist' : 'Find an artist'}" autocomplete="off">` : ''}
    <div class="fav-list" id="favList"></div>
    <p class="hint">Tap ♥ to keep ${pl ? 'a playlist' : 'an artist'} on Home. They show in the order you pick them.</p>`, '<button class="btn primary" data-close>Done</button>');
  m.classList.add('fav-sheet');
  const list = $('#favList', m);
  let q = '';
  // Favourites first, in their order; then the rest by name.
  const draw = () => {
    const ql = q.trim().toLowerCase();
    const favs = FAVS[kind];
    const rows = all.filter((x) => !ql || x.name.toLowerCase().includes(ql))
      .sort((a, b) => { const ia = favs.indexOf(a.id), ib = favs.indexOf(b.id); return (ia < 0) - (ib < 0) || (ia >= 0 ? ia - ib : a.name.localeCompare(b.name)); })
      .slice(0, 300);
    list.innerHTML = rows.map((x) => { const on = favs.includes(x.id); return `<button class="fav-row ${on ? 'on' : ''}" data-fav="${esc(x.id)}" aria-pressed="${on}">
      <span class="fav-tile ${pl ? '' : 'round'}"${bgArt(x.art)}>${x.art ? '' : pl ? ic('playlist') : esc((x.name.trim()[0] || '?').toUpperCase())}</span>
      <span class="fav-nm"><b>${esc(x.name)}</b><small>${esc(x.sub)}</small></span><span class="fav-h">${ic('heart')}</span></button>`; }).join('') || '<p class="muted">Nothing matches.</p>';
  };
  draw();
  list.onclick = (e) => {
    const b = e.target.closest('[data-fav]');
    if (!b) return;
    const on = favToggle(kind, b.dataset.fav);
    b.classList.toggle('on', on);
    b.setAttribute('aria-pressed', String(on));
  };
  const qi = $('#favQ', m);
  if (qi) qi.oninput = debounce((e) => { q = e.target.value; draw(); }, 120);
  S.onModalClose = () => { if (onCustomize()) drawCustomize(); }; // (its counts)
}

/* ---------- what each section shows ---------- */
// The width the sections have (the page's, less its sides).
const HS_GAP = 32; // between sections side by side (.hs-wrap)
// With `span` (the wide layout), a section's share of it: so many sixths.
function hsWidth(span) {
  const v = view();
  const cs = getComputedStyle(v);
  const w = Math.max(200, v.clientWidth - parseFloat(cs.paddingLeft || 0) - parseFloat(cs.paddingRight || 0));
  return span && deskOn() ? ((w + HS_GAP) * span) / 6 - HS_GAP : w;
}
// A grid's columns: as set, or as many as fit at the usual size.
function hsCols(L) {
  if (L.cols) return L.cols;
  const narrow = NARROW();
  const k = ({ s: 0.8, m: 1, l: 1.35 }[CUSTOM.covers] || 1) * (L.size || 1) * (L.wide || 1);
  const min = (L.card === 'list' ? (L.id === 'quick' ? (narrow ? 150 : deskOn() ? 300 : 240) : narrow ? 280 : 320) * (L.size || 1) * (L.wide || 1) : (narrow ? 130 : 170) * k);
  const gap = L.card === 'list' ? 12 : narrow ? 14 : 22;
  return Math.max(1, Math.floor((hsWidth(L.span) + gap) / (min + gap)));
}
// How many things a section shows: a grid what fills it, a row enough to scroll through.
function hsCount(L) {
  if (L.look === 'grid') return L.rows * hsCols(L);
  return Math.min(60, L.rows * (L.card === 'list' ? Math.max(5, Math.ceil(hsWidth(L.span) / 300) + 1) : 16));
}
function hsBodyAttrs(L, extra = '') {
  const cls = ['hs-body', `hs-${L.look}`, `hs-${L.card}`];
  let style = `--rows:${L.rows};--k:${L.size || 1};--w:${L.wide || 1};--h:${L.tall || 1}`;
  if (L.look === 'grid') style += `;--c:${hsCols(L)}`;
  else if (L.cols) { cls.push('hs-fix'); style += `;--c:${L.cols};--peek:${L.card === 'list' ? 0.12 : 0.3}`; }
  return `class="${cls.join(' ')}${extra}" style="${style}"`;
}
// The highlights: devices plugged in, imports ready, the library, the Plex server.
function hsHeroes() {
  const heroes = [];
  S.devices.filter((d) => d.connected && !d.folder_target).forEach((d) => {
    const prof = S.profiles.find((p) => p.id === deviceConfig(d).profile_id);
    heroes.push({ k: 'DEVICE', title: deviceConfig(d).name, sub: `${fmtBytes(d.free)} free of ${fmtBytes(d.total)} • ${prof ? prof.name : ''}`, route: `device:${d.key}` });
  });
  const ready = S.importGroups.filter((g) => g.ready);
  if (ready.length) heroes.push({ k: 'IMPORT', title: `${plural(ready.length, 'album')} ready`, sub: ready.map((g) => g.album || g.rel).join(', '), route: 'import' });
  const artists = [...new Set(S.albums.map((a) => a.artist))];
  heroes.push({ k: 'LIBRARY', title: plural(S.albums.length, 'album'), sub: artists.slice(0, 8).join(', '), route: 'albums' });
  if (S.plexPlaylists?.length) heroes.push({ k: 'PLEX', title: S.settings.plex.server_name || 'Plex', sub: S.plexPlaylists.map((p) => p.title).join(', '), route: 'plex' });
  else heroes.push({ k: 'ARTISTS', title: plural(artists.length, 'artist'), sub: artists.slice(8, 16).join(', ') || 'Browse by artist', route: 'artists' });
  if (S.plexPlaylists?.length) heroes.push({ k: 'ARTISTS', title: plural(artists.length, 'artist'), sub: artists.slice(8, 16).join(', ') || 'Browse by artist', route: 'artists' });
  return heroes;
}
// Jump back in: shuffle everything, and the library's loose ends.
function hsShortcuts() {
  const local = S.source === 'local';
  const artists = new Set(S.albums.map((a) => a.artist)).size;
  const noArt = S.albums.filter((a) => !a.has_art).length;
  const noFolder = S.albums.filter((a) => !a.has_folder_jpg).length;
  const hires = S.albums.filter((a) => a.hires).length;
  // (A Plex library has no file details: no hi-res or folder.jpg shortcuts, and no Cleanup.)
  return [
    { icon: 'shuffle', b: 'Shuffle my library', s: `${plural(artists, 'artist')}, ${plural(S.albums.length, 'album')}`, run: shuffleLibrary },
    local && hires && { icon: 'tracks', b: 'Hi-res albums', s: plural(hires, 'album'), run: () => { S.chip = 'hires'; go('albums'); } },
    noArt && { icon: 'image', b: 'Albums without a cover', s: plural(noArt, 'album'), run: () => { S.chip = 'noart'; go('albums'); } },
    local && noFolder && { icon: 'image', b: 'Missing folder.jpg', s: `${plural(noFolder, 'album')} for Rockbox`, run: () => { S.chip = 'nofolder'; go('albums'); } },
    local && { icon: 'cleanup', b: 'Library check', s: 'Tags, duplicates, file names', run: () => go('cleanup') },
    !local && { icon: 'tracks', b: 'All songs', s: 'Every track in your Plex library', run: () => go('tracks') },
  ].filter(Boolean);
}
// Albums picked at random, the same all day (and others with ⋮ › Pick other albums); not the newest.
function hsRediscover(n) {
  let seed = ((Math.floor(Date.now() / 864e5) + HS.reroll * 7919) * 2654435761) >>> 0;
  const rnd = () => { seed = (seed * 1664525 + 1013904223) >>> 0; return seed / 4294967296; };
  const newest = new Set(recentAlbums(24).map((a) => a.id));
  let pool = S.albums.filter((a) => a.has_art && !newest.has(a.id));
  if (pool.length < n) pool = S.albums.slice();
  for (let i = 0; i < Math.min(n, pool.length); i++) {
    const j = i + Math.floor(rnd() * (pool.length - i));
    [pool[i], pool[j]] = [pool[j], pool[i]];
  }
  return pool.slice(0, n);
}
// The songs played lately on this device, each once, newest first.
function hsPlayed(n) {
  const seen = new Set();
  const out = [];
  for (const { t } of histEntries()) {
    const k = t.key || t.stream_url || t.title;
    if (seen.has(k)) continue;
    seen.add(k);
    out.push(t);
    if (out.length >= n) break;
  }
  return out;
}
// Quick picks: the albums played lately on this device and the newest ones, a playlist after every
// two (not the ones in Favourite playlists when that's on Home too).
function hsQuick(n) {
  const albums = [...new Set([...HS_DATA.again(n), ...recentAlbums(n)])];
  const favs = CUSTOM.home.some((s) => s.id === 'favorites' && s.on) ? FAVS.pl : [];
  const pls = (S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists).filter((p) => !favs.includes(p.key));
  const out = [];
  while (out.length < n && (albums.length || pls.length)) {
    const p = (out.length % 3 === 2 || !albums.length) && pls.shift();
    if (p) out.push({ p }); else if (albums.length) out.push({ a: albums.shift() }); else break;
  }
  return out;
}
// What each section shows (n at most). null: still loading.
const HS_DATA = {
  favorites: () => { const all = S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists; return FAVS.pl.map((k) => all.find((p) => p.key === k)).filter(Boolean); },
  recent: (n) => (S.tracks ? recentSongs(n) : HS.failed ? [] : null),
  played: (n) => hsPlayed(n),
  playlists: (n) => (S.plexPlaylists || []).slice(0, n),
  favArtists: () => FAVS.ar.map((name) => [name, S.albums.filter((a) => a.artist === name)]).filter(([, als]) => als.length),
  again: (n) => {
    const seen = new Set();
    const out = [];
    for (const { t } of histEntries()) {
      const id = albumIdOf(t);
      const a = id && !seen.has(id) && S.albumById.get(id);
      if (!a) continue;
      seen.add(id);
      out.push(a);
      if (out.length >= n) break;
    }
    return out;
  },
  most: (n) => (S.tracks ? S.tracks.filter((t) => t.plays > 0).sort((a, b) => b.plays - a.plays).slice(0, n) : HS.failed ? [] : null),
  rated: (n) => (S.tracks ? S.tracks.map((t) => [t, trRated(t).r]).filter(([, r]) => r > 0).sort((a, b) => b[1] - a[1] || (b[0].plays || 0) - (a[0].plays || 0)).slice(0, n).map(([t]) => t) : HS.failed ? [] : null),
  rediscover: (n) => hsRediscover(n),
  downloaded: (n) => OFF.playlists.slice(0, n),
  quick: (n) => hsQuick(n),
  mixes: () => mixesNow(),
  pinned: () => pinsNow(),
  live: () => { liveLoad(); return LIVE.list || []; },
  newMusic: () => newMusicNow(),
};

/* ---------- new from your favourite artists ----------
   Albums by the ♥ artists that came out in the last year and aren't in the library (newmusic.rs).
   They come from Deezer, which is sent the artists' names: off until it's turned on, in the section
   itself or in Settings, and only asked while the section is on Home. `who`: whose the list is. */
const NEWM = { list: null, who: '', at: 0, busy: false, error: '' };
const newMusicOn = () => !!S.settings?.new_music && !!CUSTOM.home.find((s) => s.id === 'newMusic')?.on;
function newMusicNow() {
  if (!S.settings?.new_music || !FAVS.ar.length) return [];
  const who = JSON.stringify(FAVS.ar);
  if (who !== NEWM.who || Date.now() - NEWM.at > 3600e3) newMusicLoad(who);
  return NEWM.list;
}
async function newMusicLoad(who) {
  if (NEWM.busy) return; // (drawn again when it's done, which asks again if the artists changed)
  NEWM.busy = true;
  const show = (r) => { NEWM.list = r.albums || []; NEWM.error = r.error || ''; hsRedraw('newMusic'); };
  const artists = JSON.parse(who);
  try {
    // What's known straight away, then what's found now.
    let r = await invoke('new_music', { artists, look: false });
    if (r?.due && newMusicOn()) {
      if (r.albums.length) show(r);
      r = await invoke('new_music', { artists, look: true });
    }
    Object.assign(NEWM, { who, at: Date.now() });
    show(r || {});
  } catch (e) {
    Object.assign(NEWM, { who, at: Date.now() });
    show({ albums: NEWM.list, error: String(e).replace(/^Error: /, '') });
  } finally {
    NEWM.busy = false;
  }
  if (JSON.stringify(FAVS.ar) !== who) hsRedraw('newMusic');
}
// Turns it on or off, its section on Home with it. Off, what was found is forgotten.
async function newMusicSet(on) {
  await saveSettings((x) => { x.new_music = on; });
  Object.assign(NEWM, { list: null, who: '', at: 0, error: '' });
  setCustom((x) => { x.home.find((s) => s.id === 'newMusic').on = on; });
  if (!on) invoke('new_music', { artists: [], look: false }).catch(() => {});
  hsRedraw('newMusic');
}
const NEWM_SENT = 'Plexora asks Deezer, a music service, about once a day. Deezer is sent the names of your favourite (♥) artists, and nothing about you or your library.';
const newMusicWish = (a) => ({ kind: 'album', title: a.title, artist: a.artist, album: '', duration: 0, tracks: 0, cover: a.cover, url: a.url });
// "4 Dec", or "Out 30 Jan" when it's still to come. (No year: they're all from the last one.)
function newMusicDate(date) {
  const d = new Date(`${date}T00:00:00`);
  if (Number.isNaN(+d)) return '';
  const text = d.toLocaleDateString(undefined, { day: 'numeric', month: 'short' });
  return d > new Date() ? `Out ${text}` : text;
}
// What the section says when it has no albums to show.
function newMusicEmpty() {
  const note = (icon, text, btn = '') => `<div class="hs-empty">${ic(icon)}<p>${text}</p>${btn}</div>`;
  if (!S.settings?.new_music) return note('bell', `See new albums by your ♥ artists that you don't have yet. ${NEWM_SENT}`, '<button class="btn sm" data-new-on>Turn on</button>');
  if (!FAVS.ar.length) return note('heart', 'No favourite artists yet: tap ♥ on their page.', '<button class="btn sm" data-fav-pick="ar">Choose</button>');
  if (NEWM.error) return note('bell', `Couldn't look for new albums. ${esc(NEWM.error)}${/[.?!]$/.test(NEWM.error) ? '' : '.'}`);
  return note('bell', 'Nothing new in the last year that you don\'t have.');
}

/* ---------- drawing them ---------- */
// A small picture: a link of its own, an album's cover (data-art: it's fetched once in view), or an icon.
function hsPic(cls, artId, url, icon, extra = '') {
  const have = url || (artId && S.art.get(artId));
  return `<div class="${cls}"${artId && !url ? ` data-art="${esc(artId)}"` : ''}>${have ? `<img src="${esc(have)}" alt="" loading="lazy" decoding="async">` : `<div class="ph">${ic(icon)}</div>`}${extra}</div>`;
}
const hsSongPic = (t, cls) => hsPic(cls, t.art_url ? '' : t.album_id || '', t.art_url || '', 'tracks');
// Under a song's name: its artist, and how many plays or its stars where that's what the section is about.
function hsSongSub(id, t) {
  const who = `<span>${esc(t.artist || '')}${id === 'most' ? ` · ${plural(t.plays || 0, 'play')}` : ''}</span>`;
  if (id !== 'rated') return who;
  const { key, r } = trRated(t);
  return who + starsHtml(key, r, true);
}
function hsItems(id, kind, L, list) {
  const playing = curTrack()?.key;
  switch (kind) {
    case 'album': return list.map((a) => (L.card === 'cover' ? albumCard(a)
      : `<div class="hcard" data-al="${esc(a.id)}" tabindex="0">${hsPic('tile', a.id, '', 'album')}<div style="min-width:0"><b class="ellipsis">${esc(a.album)}</b><span class="ellipsis">${esc([a.artist, a.year || ''].filter(Boolean).join(' • '))}</span></div></div>`));
    case 'playlist': return list.map((p) => {
      const dl = offlineOf(p.key) ? `<span class="dl-badge" title="Downloaded">${ic('download')}</span>` : '';
      return L.card === 'cover'
        ? `<div class="album hs-pc" data-route="playlist:${esc(p.key)}" tabindex="0">${hsPic('cover', '', p.art_url, 'playlist', dl)}<div class="t ellipsis">${esc(p.title)}</div><div class="a ellipsis">${plural(p.count || 0, 'song')}</div></div>`
        : `<div class="hcard" data-route="playlist:${esc(p.key)}" tabindex="0">${hsPic('tile', '', p.art_url, 'playlist', dl)}<div style="min-width:0"><b class="ellipsis">${esc(p.title)}</b><span class="ellipsis">${[plural(p.count || 0, 'song'), p.duration ? fmtLong(p.duration) : ''].filter(Boolean).join(' • ')}</span></div></div>`;
    });
    case 'artist': return list.map(([name, als]) => {
      const a = als.find((x) => x.has_art) || als[0];
      const photo = ARTISTS.get(name)?.photo_url || '';
      return L.card === 'cover'
        ? `<div class="album artist" data-artist="${esc(name)}" tabindex="0">${hsPic('cover', photo ? '' : a.id, photo, 'artist')}<div class="t ellipsis">${esc(name)}</div><div class="a">${plural(als.length, 'album')}</div></div>`
        : `<div class="hcard round" data-artist="${esc(name)}" tabindex="0">${hsPic('tile', photo ? '' : a.id, photo, 'artist')}<div style="min-width:0"><b class="ellipsis">${esc(name)}</b><span>${plural(als.length, 'album')}</span></div></div>`;
    });
    case 'new': return list.map((a, i) => {
      const on = isWish(newMusicWish(a));
      const wish = `<button class="wf-save nm-wish ${on ? 'on' : ''}" data-new-wish="${i}" aria-pressed="${on}" title="${on ? 'On your Wishlist' : 'Add to your Wishlist'}" aria-label="${esc(`${on ? 'Take off your Wishlist' : 'Add to your Wishlist'}: ${a.title}`)}">${ic(on ? 'check' : 'bookmark')}</button>`;
      const by = esc([newMusicDate(a.date), a.artist].filter(Boolean).join(' • ')); // (the date first: a long name is cut)
      return L.card === 'cover'
        ? `<div class="album nm" data-new="${i}" tabindex="0">${hsPic('cover', '', a.cover, 'album', wish)}<div class="t ellipsis">${esc(a.title)}</div><div class="a ellipsis">${by}</div></div>`
        : `<div class="hcard nm" data-new="${i}" tabindex="0">${hsPic('tile', '', a.cover, 'album')}<div style="min-width:0;flex:1"><b class="ellipsis">${esc(a.title)}</b><span class="ellipsis">${by}</span></div>${wish}</div>`;
    });
    case 'song': return list.map((t, i) => {
      const key = t.key ? ` data-key="${esc(t.key)}"` : '';
      const on = t.key && t.key === playing ? ' playing' : '';
      return L.card === 'cover'
        ? `<div class="album hs-sc${on}" data-si="${i}"${key} tabindex="0">${hsSongPic(t, 'cover')}<div class="t ellipsis">${esc(t.title)}</div><div class="a ellipsis">${esc(t.artist || '')}</div></div>`
        : `<div class="hs-song${on}" data-si="${i}"${key} tabindex="0">${hsSongPic(t, 'hs-sart')}<span class="hs-sl"><span class="hs-st"><b>${esc(t.title)}</b><small>${hsSongSub(id, t)}</small></span><button class="iconbtn hs-dots" data-smore="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></span></div>`;
    });
    case 'short': return list.map((c, i) => `<div class="hcard" data-short="${i}" tabindex="0"><div class="tile">${ic(c.icon)}</div><div style="min-width:0"><b>${esc(c.b)}</b><span>${esc(c.s)}</span></div></div>`);
    case 'mix': return list.map((m, i) => (L.card === 'cover' ? mixCard(m)
      : `<div class="hcard" data-route="mix:${esc(m.id)}" tabindex="0">${m.photo ? `<div class="tile"><img src="${esc(m.photo)}" alt="" loading="lazy"></div>` : mixCollage(m, i, 'tile')}<div style="min-width:0"><b class="ellipsis">${esc(m.title)}</b><span class="ellipsis">${esc(m.sub)}</span></div></div>`));
    case 'pin': return list.map((p) => pinCard(p, L));
    case 'quick': return list.map(({ a, p }) => (a
      ? `<div class="hcard" data-al="${esc(a.id)}" title="${esc(`${a.album} • ${a.artist}`)}" tabindex="0">${hsPic('tile', a.id, '', 'album')}<div style="min-width:0"><b class="ellipsis">${esc(a.album)}</b></div></div>`
      : `<div class="hcard" data-route="playlist:${esc(p.key)}" title="${esc(`${p.title} • ${plural(p.count || 0, 'song')}`)}" tabindex="0">${hsPic('tile', '', p.art_url, 'playlist')}<div style="min-width:0"><b class="ellipsis">${esc(p.title)}</b></div></div>`));
    case 'friend': return list.map((l) => {
      const along = LIVE.follow?.user_id === l.user_id;
      const playing = l.state === 'playing';
      return `<div class="hs-live">
        <span class="hs-av">${l.user_thumb ? `<img src="${esc(l.user_thumb)}" alt="" loading="lazy">` : esc(((l.user || '?').trim()[0] || '?').toUpperCase())}<i class="${playing ? 'on' : ''}" title="${playing ? 'Playing now' : 'Paused'}"></i></span>
        <span class="hs-lt"><b class="ellipsis">${esc(l.user)}</b><small>${ic(playing ? 'levels' : 'pause')}<span class="ellipsis">${esc([l.title, l.artist].filter(Boolean).join(' · '))}</span></small></span>
        ${l.art_url ? `<img class="hs-lart" src="${esc(l.art_url)}" alt="" loading="lazy">` : ''}
        <button class="btn sm ${along ? '' : 'primary'}" data-join="${esc(l.user_id)}" aria-label="${along ? `Stop listening along with ${esc(l.user)}` : `Listen along with ${esc(l.user)}`}">${along ? 'Leave' : 'Join'}</button></div>`;
    });
    default: return [];
  }
}
function hsHeroBody(L) {
  const heroes = hsHeroes();
  const withArt = S.albums.filter((a) => a.has_art);
  const pickArt = (i) => (withArt.length ? withArt[(i * 7 + 3) % withArt.length].id : '');
  let cls = 'heroes';
  let style = `--k:${L.size || 1};--w:${L.wide || 1};--h:${L.tall || 1};`;
  let count = 3;
  if (L.look === 'row') {
    cls += ' hs-hrow';
    count = 6;
    if (L.cols) { cls += ' hs-fix'; style += `--c:${L.cols};--peek:${L.cols === 1 ? 0.12 : 0.2}`; }
  } else if (L.cols) {
    cls += ' hs-hfix';
    style += `grid-template-columns:repeat(${L.cols},minmax(0,1fr))`;
    count = L.cols * Math.ceil(3 / L.cols);
  }
  if (L.cols >= 2 && NARROW()) cls += ' hs-hsmall';
  // On a phone, with no layout picked on the Customize page: two small cards side by side, so the
  // music starts on the first screen (stacked, they'd fill it).
  if (!L.cols && L.look !== 'row' && NARROW()) {
    // (made bigger or wider: one across)
    const one = (L.size || 1) * (L.wide || 1) >= 1.3;
    cls += one ? ' hs-hfix' : ' hs-hfix hs-hsmall';
    style += `grid-template-columns:repeat(${one ? 1 : 2},minmax(0,1fr))`;
    count = 2;
  }
  return `<div class="${cls}" style="${style}">${heroes.slice(0, count).map((h, i) => `<div class="hero ${i % 3 === 1 ? 'tint' : ''}" data-route="${esc(h.route)}" data-hero-art="${esc(pickArt(i))}" tabindex="0"><div class="bg"></div><div class="k">${esc(h.k)}</div><h3>${esc(h.title)}</h3><div class="s">${esc(h.sub)}</div></div>`).join('')}</div>`;
}
// A section: its name (with See all and ⋮) and what it shows; '' when it has nothing to show.
function hsHtml(s) {
  const def = HOME_SECTIONS[s.id];
  const L = hsLook(s);
  const title = s.title || def.name;
  let body;
  if (def.kind === 'hero') body = hsHeroBody(L);
  else if (def.kind === 'flow') { body = flowHtml(L); if (!body) return ''; }
  else if (def.kind === 'short') {
    const list = hsShortcuts();
    HS.lists.shortcuts = list;
    body = `<div ${hsBodyAttrs(L)}>${hsItems(s.id, 'short', L, list.slice(0, hsCount(L))).join('')}</div>`;
  } else {
    const n = hsCount(L);
    const list = HS_DATA[s.id](n);
    if (list === null) body = `<div class="hs-wait"><span class="spinner sm"></span>${s.id === 'mixes' ? 'Making your mixes…' : s.id === 'newMusic' ? 'Looking for new albums…' : 'Reading your songs…'}</div>`;
    else if (!list.length) {
      if (s.id === 'favorites' && (S.plexPlaylists?.length || OFF.playlists.length)) body = `<div class="hs-empty">${ic('heart')}<p>No favourite playlists yet: tap ♥ on one.</p><button class="btn sm" data-fav-pick="pl">Choose</button></div>`;
      else if (s.id === 'favArtists') body = `<div class="hs-empty">${ic('heart')}<p>No favourite artists yet: tap ♥ on their page.</p><button class="btn sm" data-fav-pick="ar">Choose</button></div>`;
      else if (s.id === 'newMusic') body = newMusicEmpty();
      else if (s.id === 'pinned') body = `<div class="hs-empty">${ic('pin')}<p>Nothing pinned yet: use Pin to Home in any ⋮ menu.</p></div>`;
      else return '';
    } else {
      HS.lists[s.id] = list.slice(0, n);
      body = `<div ${hsBodyAttrs(L, def.kind === 'mix' ? ' hs-mixes' : '')}>${hsItems(s.id, def.kind, L, HS.lists[s.id]).join('')}</div>`;
    }
  }
  const head = (def.kind === 'hero' && !s.title) || (def.kind === 'flow' && L.head === 'off') ? ''
    : `<div class="hs-head"><h2 class="sec-title">${esc(title)}</h2>${def.all ? `<button class="hs-all" data-route="${def.all}">See all</button>` : ''}<button class="iconbtn hs-more" data-hs-more title="Layout and more" aria-label="${esc(title)}: layout and more" aria-haspopup="menu">${ic('moreV')}</button></div>`;
  return `<section class="hs${def.kind === 'quick' ? ' hs-quick' : ''}" data-sec="${s.id}"${L.span ? ` style="--span:${L.span}"` : ''}>${head}${body}</section>`;
}
// Taps in a section.
function hsBind(sec) {
  const id = sec.dataset.sec;
  const kind = HOME_SECTIONS[id]?.kind;
  bindRoutes(sec);
  if (kind === 'album') { const body = $('.hs-body', sec); if (body) bindAlbumCards(body); }
  const more = $('[data-hs-more]', sec);
  if (more) more.onclick = (e) => { e.stopPropagation(); hsMenu(id, more); };
  sec.onclick = (e) => {
    const t = e.target;
    const fav = t.closest('[data-fav-pick]');
    if (fav) { favPick(fav.dataset.favPick); return; }
    if (t.closest('[data-new-on]')) { newMusicSet(true).catch(() => {}); return; }
    const nw = t.closest('[data-new-wish]');
    if (nw) {
      const w = newMusicWish(HS.lists[id][+nw.dataset.newWish]);
      if (isWish(w)) wishDrop([wishId(w)]); else wishAdd([w]);
      hsRedraw(id);
      $(`.hs[data-sec="${id}"] [data-new-wish="${nw.dataset.newWish}"]`)?.focus({ preventScroll: true });
      return;
    }
    const nm = t.closest('[data-new]');
    if (nm) { const a = HS.lists[id][+nm.dataset.new]; if (a.url) linkSheet(a.url); return; }
    const join = t.closest('[data-join]');
    if (join) { if (LIVE.follow?.user_id === join.dataset.join) liveLeave(); else liveJoin(join.dataset.join); return; }
    const sm = t.closest('[data-smore]');
    if (sm) { e.stopPropagation(); hsSongMenu(id, +sm.dataset.smore, sm); return; }
    const si = t.closest('[data-si]');
    if (si) { hsPlaySongs(HS.lists[id], +si.dataset.si); return; }
    const al = t.closest('[data-al]');
    if (al) { openAlbum(al.dataset.al); return; }
    const ar = t.closest('[data-artist]');
    if (ar) { go(`artist:${ar.dataset.artist}`); return; }
    const sh = t.closest('[data-short]');
    if (sh) HS.lists.shortcuts?.[+sh.dataset.short]?.run();
  };
  sec.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('[data-si], [data-al], [data-artist], [data-short], [data-new]')) e.target.click(); };
  // Hold a song (or right-click it): its menu. A pinned thing: unpin it.
  sec.oncontextmenu = (e) => {
    const pin = e.target.closest('[data-pin]');
    if (pin) {
      e.preventDefault();
      const [t, ...rest] = pin.dataset.pin.split('|');
      const p = PINS.list.find((x) => x.t === t && x.id === rest.join('|'));
      if (p) contextMenu(e.clientX, e.clientY, [{ head: p.name }, pinItem(p), { icon: 'grid', label: 'Layout…', run: () => hsEdit(id) }]);
      return;
    }
    const si = e.target.closest('[data-si]');
    if (!si) return;
    e.preventDefault();
    hsSongMenu(id, +si.dataset.si, null, e.clientX, e.clientY);
  };
}
// Once a section is on the page: the pictures that come separately, and what's still to load.
function hsAfter(sec) {
  const id = sec.dataset.sec;
  $$('[data-hero-art]', sec).forEach(async (el) => {
    if (!el.dataset.heroArt) return;
    const url = await wantArt(el.dataset.heroArt);
    if (url) el.style.backgroundImage = `url('${url}')`;
  });
  if ($('.hs-wait', sec) && id !== 'mixes' && id !== 'newMusic') libSongs();
  if (id === 'mixes') mixTint(sec);
  if (id === 'favArtists' || id === 'pinned') hsArtistPhotos(sec);
  if (id === 'flow') flowInit(sec);
  else moveInit(sec);
}
// Favourite artists: their photos from Plex, one at a time (an album cover until then).
async function hsArtistPhotos(sec) {
  if (S.source !== 'plex') return;
  for (const el of $$('[data-artist]', sec)) {
    const name = el.dataset.artist;
    if (ARTISTS.has(name)) continue;
    const box = $('.cover, .tile', el);
    const a = await invoke('plex_artist', { name, albumId: box?.dataset.art || null }).catch(() => null);
    if (!a) continue;
    ARTISTS.set(name, a);
    if (a.photo_url && el.isConnected && box) { box.removeAttribute('data-art'); box.innerHTML = `<img src="${esc(a.photo_url)}" alt="">`; }
  }
}
// Draw one section again (after its layout or what it shows changed), if Home is showing.
function hsRedraw(id) {
  if (S.route !== 'home') return;
  const v = view();
  const old = $(`.hs[data-sec="${id}"]`, v);
  const s = CUSTOM.home.find((x) => x.id === id);
  HS.w = hsWidth();
  const html = s?.on && HOME_SECTIONS[id] ? hsHtml(s) : '';
  if (!old) { if (html) VIEWS.home(); return; } // (it had nothing to show: its place is found again)
  if (!html) { old.remove(); return; }
  const box = document.createElement('div');
  box.innerHTML = html;
  const sec = box.firstElementChild;
  const across = $('.hs-body, .heroes', old)?.scrollLeft || 0; // (a row stays scrolled where it was)
  old.replaceWith(sec);
  const body = $('.hs-body, .heroes', sec);
  if (body && across) body.scrollLeft = across;
  hsBind(sec);
  observeArt(v);
  hsAfter(sec);
  dkHome();
}
// Unfolding the phone (or a wider window, or other columns beside the page): grids fit their columns again.
const hsRefit = debounce(() => {
  if (S.route !== 'home' || S.modal || !$('.hs', view())) return;
  if (Math.abs(hsWidth() - HS.w) > 40) VIEWS.home();
}, 250);
window.addEventListener('resize', hsRefit);

/* ---------- playing a section's songs ---------- */
// From this one on; songs from the library's list are fetched from Plex first (the first 200).
async function hsPlaySongs(list, i = 0, shuffle = false) {
  if (!list?.length) return;
  const t = list[i] || list[0];
  if (t.stream_url || t.transcode_url) { playTracks(list, shuffle ? 0 : i, shuffle); return; }
  if (!t.key) { playAlbum(t.album_id, 'play', { startPath: t.path }); return; }
  const keyed = list.filter((x) => x.key).slice(0, 200);
  let tracks;
  try { tracks = await call('plex_tracks', { keys: keyed.map((x) => x.key) }); } catch { return; }
  playTracks(tracks, shuffle ? 0 : Math.max(0, tracks.findIndex((x) => x.key === t.key)), shuffle);
}
async function hsSongMenu(id, i, anchor, x, y) {
  const list = HS.lists[id];
  const t = list?.[i];
  if (!t) return;
  const playable = async () => {
    if (t.stream_url || t.transcode_url) return [{ ...t }];
    if (t.key) return call('plex_tracks', { keys: [t.key] }).catch(() => []);
    return null;
  };
  const add = async (next) => {
    const p = await playable();
    if (p) enqueue(p, next);
    else playAlbum(t.album_id, next ? 'next' : 'queue', { onlyPath: t.path });
  };
  const album = albumIdOf(t);
  const a = album && S.albumById.get(album);
  const items = [
    { icon: 'play', label: 'Play', run: () => hsPlaySongs(list, i) },
    { icon: 'next', label: 'Play next', run: () => add(true) },
    { icon: 'queue', label: 'Add to queue', run: () => add(false) },
    ...likeItem(t),
    ...dlSongItem(t),
    ...shareItem(t),
    '-',
    ...(a ? [{ icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
    ...(a || t.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a ? a.artist : t.artist}`) }] : []),
  ];
  if (anchor) npMenuAt(anchor, items);
  else contextMenu(x, y, items);
}

/* ---------- changing them ---------- */
// A section's ⋮.
function hsMenu(id, anchor) {
  const s = CUSTOM.home.find((x) => x.id === id);
  const def = HOME_SECTIONS[id];
  if (!s || !def) return;
  const shown = CUSTOM.home.filter((x) => x.on);
  const at = shown.indexOf(s);
  const songs = def.kind === 'song' && HS.lists[id]?.length;
  npMenuAt(anchor, [
    { head: s.title || def.name },
    ...(songs ? [
      { icon: 'play', label: 'Play all', run: () => hsPlaySongs(HS.lists[id], 0) },
      { icon: 'shuffle', label: 'Shuffle', run: () => hsPlaySongs(HS.lists[id], 0, true) },
      '-',
    ] : []),
    ...(id === 'favorites' ? [{ icon: 'heart', label: 'Choose playlists…', run: () => favPick('pl') }] : []),
    ...(id === 'favArtists' || id === 'newMusic' ? [{ icon: 'heart', label: 'Choose artists…', run: () => favPick('ar') }] : []),
    ...(id === 'rediscover' ? [{ icon: 'shuffle', label: 'Pick other albums', run: () => { HS.reroll++; hsRedraw(id); } }] : []),
    ...(id === 'mixes' ? [{ icon: 'sync', label: 'Make new mixes', hint: 'Around other artists you play', run: () => { MIXES.reroll++; MIXES.day = 0; MIXES.tried = 0; MIXES.list = null; hsRedraw(id); } }] : []),
    { icon: 'grid', label: 'Size and layout…', hint: def.kind === 'flow' ? 'Size, what it shows, heading and names' : 'Bigger or smaller, row or grid, rows, columns', run: () => hsEdit(id) },
    ...(deskOn() ? [{ icon: 'layout', label: 'Width on the page…', hint: 'The full width, or beside other sections', run: () => { const r = anchor.getBoundingClientRect(); contextMenu(r.right - 200, r.bottom + 4, dkSpanItems(id)); } }] : []),
    ...(at > 0 ? [{ icon: 'up', label: 'Move up', run: () => hsMove(id, -1) }] : []),
    ...(at >= 0 && at < shown.length - 1 ? [{ icon: 'down', label: 'Move down', run: () => hsMove(id, 1) }] : []),
    { icon: 'x', label: 'Hide this section', run: () => hsHide(id) },
    '-',
    { icon: 'plus', label: 'Add or change sections…', run: () => (deskOn() ? dkOpen() : hsSections()) },
  ]);
}
function hsMove(id, dir) {
  setCustom((x) => moveEntry(x.home, id, dir, (e) => e.on));
  if (S.route !== 'home') return;
  VIEWS.home();
  requestAnimationFrame(() => hsShow(id));
}
function hsHide(id) {
  const name = CUSTOM.home.find((x) => x.id === id)?.title || HOME_SECTIONS[id].name;
  const set = (on) => { setCustom((x) => { x.home.find((s) => s.id === id).on = on; }); hsRedraw(id); };
  set(false);
  toast(`${name} is hidden. Edit Home at the bottom brings it back.`, 'ok', 7000, { label: 'Undo', run: () => set(true) });
}
// Scroll Home so a section starts just under the top bar.
function hsShow(id) {
  const sec = $(`.hs[data-sec="${id}"]`, view());
  if (!sec) return;
  const main = $('#main');
  const top = $('#topbar').getBoundingClientRect().bottom;
  main.scrollTo({ top: main.scrollTop + sec.getBoundingClientRect().top - top - 8, behavior: 'smooth' });
}
const HS_ROWS = [1, 2, 3, 4, 5, 6];
// A section's Width (its cards 60% to 220% as wide as usual, as tall as before) and Height (40% to
// 200% as tall, as wide as before). Cover Flow has a Size instead.
const HS_DIMS = { size: { min: 0.6, max: 1.8 }, wide: { min: 0.6, max: 2.2 }, tall: { min: 0.4, max: 2 } };
// Cover Flow can go much smaller (a strip of little covers).
// A list's small pictures can grow as big as the mixes' (and bigger).
const hsDim = (key, s) => (key === 'size' && s.id === 'flow' ? { min: 0.3, max: 1.8 }
  : key === 'tall' && hsLook(s).card === 'list' && hsCan(HOME_SECTIONS[s.id].kind).includes('card') ? { min: 0.4, max: 3.5 } : HS_DIMS[key]);
// A section's layout, changed while it's seen on Home behind (on a phone, from the bottom of the
// screen). back: what Done returns to (the list of sections, when it came from there).
function hsEdit(id, back) {
  const def = HOME_SECTIONS[id];
  if (!def) return;
  const can = hsCan(def.kind);
  const entry = () => CUSTOM.home.find((x) => x.id === id);
  const seg = (key, opts, val) => `<div class="seg" data-hsk="${key}" role="group">${opts.map(([v, l]) => `<button class="${val === v ? 'on' : ''}" data-v="${v}" aria-pressed="${val === v}">${l}</button>`).join('')}</div>`;
  const draw = () => {
    const s = entry();
    const L = hsLook(s);
    const row = (label, body) => `<div class="pl-look-row"><span class="k">${label}</span>${body}</div>`;
    const hint = def.kind === 'flow' ? (L.src === 'al' && L.pick === 'fav' ? 'Favourite albums: the ones with ♥ on their page. ' : '') + 'Size makes the covers bigger or smaller. Shows and Which: what it flips through (All: A to Z). Heading: the row with its name and ⋮ (hidden: hold the covers for its menu). Names: the middle cover’s name under it, in place of the section’s title, or not at all. Details: the line under the name (how many songs or albums, or the artist). Swipe to flip, tap a side cover to bring it to the middle, tap the middle one to open it, play it, or flip it over (its first songs, with Play, Shuffle and Open); hold for the section’s menu. What’s playing has a marker, and Cover Flow starts on it.' : def.kind === 'hero' ? (L.look === 'row' ? 'The cards scroll sideways. Across the screen: how many show at once (Auto: one, peeking at the next).' : 'Columns: how many cards side by side (Auto: as many as suit the screen).')
      : L.look === 'row' ? 'A row scrolls sideways. Rows: how many rows it has. Across the screen: how many show before the rest scrolls on (Auto: the usual size).'
        : `A grid: ${plural(L.rows, 'row')}, ${L.cols ? `${plural(L.cols, 'column')}` : 'as many columns as fit'}, with nothing to scroll sideways.`;
    // A slider (with − and +) for Height, Width or (Cover Flow) Size.
    const slide = (key, label, less, more) => {
      const v = L[key] || 1;
      const r = hsDim(key, s);
      return row(label, `<div class="hs-size"><button class="iconbtn" data-step="${key}:-0.1" aria-label="${less}" title="${less}">${ic('minus')}</button>
        <input type="range" data-dim="${key}" min="${r.min}" max="${r.max}" step="0.05" value="${v}" aria-label="${label}">
        <button class="iconbtn" data-step="${key}:0.1" aria-label="${more}" title="${more}">${ic('plus')}</button><output data-dimv="${key}">${Math.round(v * 100)}%</output></div>`);
    };
    return `
      ${row('Name', `<input type="text" id="hsName" maxlength="60" value="${esc(s.title || '')}" placeholder="${esc(def.name)}" autocomplete="off">`)}
      ${def.kind === 'flow' ? slide('size', 'Size', 'Smaller', 'Bigger') : slide('tall', 'Height', 'Shorter', 'Taller')}
      ${def.kind === 'flow' ? row('Shows', seg('src', [['pl', 'Playlists'], ['ar', 'Artists'], ['al', 'Albums']], L.src)) + row('Tap the middle cover', seg('tap', [['open', 'Opens it'], ['menu', 'Flips it over'], ['play', 'Plays it']], L.tap)) + (L.tap === 'menu' ? row('Pop-up', seg('glass', [['clear', 'Glass'], ['black', 'Black glass'], ['color', 'Cover’s colour']], L.glass)) : '') + row('Which', seg('pick', [['fav', 'Favourites'], ['all', 'All']], L.pick)) + row('Heading', seg('head', [['on', 'Show'], ['off', 'Hide']], L.head)) + row('Names', seg('cap', [['on', 'Under'], ...(L.head === 'off' ? [] : [['top', 'In the title']]), ['off', 'Hide']], L.cap === 'top' && L.head === 'off' ? 'on' : L.cap)) + (L.cap === 'on' || (L.cap === 'top' && L.head === 'off') ? row('Details', seg('sub', [['on', 'Show'], ['off', 'Hide']], L.sub)) : '') : slide('wide', 'Width', 'Narrower', 'Wider')}
      ${can.includes('look') ? row('Style', seg('look', [['row', 'Row'], ['grid', 'Grid']], L.look)) : ''}
      ${can.includes('card') ? row('Show as', seg('card', [['cover', 'Covers'], ['list', 'List']], L.card)) : ''}
      ${can.includes('rows') ? row('Rows', seg('rows', HS_ROWS.map((n) => [n, String(n)]), L.rows)) : ''}
      ${can.includes('cols') ? row(L.look === 'row' ? 'Across the screen' : 'Columns', seg('cols', [[0, 'Auto'], ...(def.kind === 'hero' ? [1, 2, 3] : HS_ROWS).map((n) => [n, String(n)])], L.cols)) : ''}
      ${def.kind === 'flow' ? '' : row('Scroll style', seg('move', MOVES, (L.look === 'row' && L.move) || 'none'))}
      <p class="hint">${def.kind === 'flow' ? '' : `Scroll style: how the cards move as the row is scrolled${L.look === 'row' ? '' : ' (choosing one makes this a Row, as a Grid doesn’t scroll sideways)'}. `}${hint}${def.kind === 'flow' ? '' : ` ${L.card === 'list' && can.includes('card') ? 'Height makes the pictures bigger or smaller, up to as wide as their card (then make it wider); names go under them when there’s no room beside. Width makes the cards wider or narrower' : 'Height makes its cards taller or shorter; Width makes them wider or narrower'}${L.cols ? `, and sets ${L.look === 'row' ? 'Across the screen' : 'Columns'} back to Auto` : ''}.`}</p>`;
  };
  const m = modal(entry().title || def.name, draw(), `<button class="btn ghost" id="hsReset">Usual layout</button><button class="btn primary" id="hsDone">Done</button>`);
  m.classList.add('np-colpanel', 'hs-sheet');
  if (S.route === 'home') { S.modal[0].classList.add('clear'); hsShow(id); }
  const body = $('.modal-body', m);
  const set = (fn) => {
    setCustom((x) => { const e = x.home.find((s) => s.id === id); fn(e); Object.assign(e, homeLookClean(e)); });
    hsRedraw(id);
    const name = $('#hsName', body);
    const keep = name && document.activeElement === name;
    body.innerHTML = draw();
    if (keep) $('#hsName', body).focus();
  };
  // Size or Width: kept, and Auto columns again (the cards' size decides how many fit).
  const setDim = (key, v) => set((x) => { x[key] = Math.max(hsDim(key, x).min, Math.min(hsDim(key, x).max, Math.round(v * 100) / 100)); if (key !== 'tall') x.cols = 0; });
  body.onclick = (e) => {
    const st = e.target.closest('[data-step]');
    if (st) { const [key, d] = st.dataset.step.split(':'); setDim(key, (hsLook(entry())[key] || 1) + +d); return; }
    const b = e.target.closest('[data-hsk] [data-v]');
    if (!b) return;
    const key = b.parentElement.dataset.hsk;
    const val = key === 'rows' || key === 'cols' ? +b.dataset.v : b.dataset.v;
    set((x) => { x[key] = val; if (key === 'card' && x.tall) x.tall = Math.min(x.tall, hsDim('tall', x).max); if (key === 'move') { if (val === 'none') delete x.move; else x.look = 'row'; } });
    if (key === 'move' && val !== 'none') moveShow(id);
  };
  // The name: shown on Home as it's typed ('' for the usual one).
  const named = debounce((e) => {
    const v = e.target.value.trim();
    setCustom((x) => { const s = x.home.find((y) => y.id === id); if (v) s.title = v.slice(0, 60); else delete s.title; });
    $('.modal-head h2', m).textContent = v || def.name;
    hsRedraw(id);
  }, 300);
  body.oninput = (e) => {
    if (e.target.id === 'hsName') { named(e); return; }
    const key = e.target.dataset.dim;
    if (!key) return;
    // Size or Width as it's dragged: the cards on Home follow (kept when it's let go).
    const v = +e.target.value;
    $(`[data-dimv="${key}"]`, body).textContent = `${Math.round(v * 100)}%`;
    const sec = $(`.hs[data-sec="${id}"]`, view());
    const box = sec && $('.hs-body, .heroes, .flow', sec);
    if (box && key === 'tall') box.style.setProperty('--h', String(v));
    else if (box) {
      // (as when it's let go: Auto columns)
      box.style.setProperty(key === 'size' ? '--k' : '--w', String(v));
      box.classList.remove('hs-fix');
      if (box.classList.contains('hs-grid')) box.style.setProperty('--c', String(hsCols({ ...hsLook(entry()), [key]: v, cols: 0 })));
    }
    box?.moveFit?.();
  };
  body.onchange = (e) => { const key = e.target.dataset.dim; if (key) setDim(key, +e.target.value); };
  $('#hsReset', m).onclick = () => set((x) => { for (const k of ['look', 'card', 'rows', 'cols', 'title', 'size', 'wide', 'tall', 'move', 'src', 'pick', 'cap', 'head', 'sub', 'tap', 'glass']) delete x[k]; });
  $('#hsDone', m).onclick = () => { closeModal(); back?.(); };
}
// The sections and their layouts (Customize › Home, and Edit Home at the bottom of Home).
function cuArrows(list, id, first, last, label) {
  return `<span class="cu-move">
    <button class="iconbtn" data-move="${list}:${id}:-1" ${first ? 'aria-disabled="true"' : ''} aria-label="Move ${esc(label)} up" title="Move up">${ic('up')}</button>
    <button class="iconbtn" data-move="${list}:${id}:1" ${last ? 'aria-disabled="true"' : ''} aria-label="Move ${esc(label)} down" title="Move down">${ic('down')}</button></span>`;
}
function homeRowsHtml() {
  const c = CUSTOM.home;
  return c.map((s, i) => {
    const d = HOME_SECTIONS[s.id];
    const label = s.title || d.long || d.name;
    return `<div class="cu-item ${s.on ? '' : 'off'}">${ic(d.icon)}<span class="lbl">${esc(label)}</span><label class="check"><input type="checkbox" data-home="${s.id}" ${s.on ? 'checked' : ''}> Show</label>
      <button class="iconbtn cu-look" data-hs-edit="${s.id}" title="Layout" aria-label="Layout of ${esc(label)}">${ic('grid')}</button>${cuArrows('home', s.id, i === 0, i === c.length - 1, label)}</div>`;
  }).join('');
}
// Edit Home: every section, on or off, in order, and each one's layout.
function hsSections() {
  const m = modal('Edit Home', `<p class="muted small" style="margin-top:0">Turn sections on or off and put them in order. ${ic('grid')} changes a section's layout: a row or a grid, covers or a list, its rows and columns.</p>
    <div class="cu-list" id="hsList">${homeRowsHtml()}</div>
    <div class="hs-favs"><button class="btn sm" data-fav-pick="pl">${ic('heart')}Favourite playlists</button><button class="btn sm" data-fav-pick="ar">${ic('heart')}Favourite artists</button></div>`, '<button class="btn primary" data-close>Done</button>');
  m.classList.add('hs-edit');
  const list = $('#hsList', m);
  const redo = (focus) => {
    list.innerHTML = homeRowsHtml();
    if (focus) $(focus, list)?.focus();
    if (S.route === 'home') VIEWS.home();
  };
  list.onchange = (e) => {
    const t = e.target;
    if (!t.dataset.home) return;
    setCustom((x) => { x.home.find((s) => s.id === t.dataset.home).on = t.checked; });
    redo(`[data-home="${t.dataset.home}"]`);
  };
  m.onclick = (e) => {
    const fav = e.target.closest('[data-fav-pick]');
    if (fav) { favPick(fav.dataset.favPick); return; }
    const ed = e.target.closest('[data-hs-edit]');
    if (ed) { hsEdit(ed.dataset.hsEdit, hsSections); return; }
    const mv = e.target.closest('[data-move]');
    if (mv && mv.getAttribute('aria-disabled') !== 'true') {
      const [, id, dir] = mv.dataset.move.split(':');
      setCustom((x) => moveEntry(x.home, id, +dir));
      redo(`[data-move="${mv.dataset.move}"]`);
    }
  };
}

