'use strict';
/* Plexora's page, part 11 of 16 (index.html loads them in order): the album page, the tag editor and MusicBrainz. */
/* =====================================================================
   ALBUM EDITOR
   ===================================================================== */
// An album's page: its songs, to play.
const openAlbum = (id) => go(`album:${id}`);
// Its files' tags and cover, for an album of the library folder (Edit tags; Cleanup's lists).
async function editAlbum(id, opts = {}) {
  let d;
  try { d = await call('library_album', { id }); } catch { return; }
  const art = await invoke('album_art', { id, size: 400 }).catch(() => null);
  const aa = d.tracks.map((t) => t.album_artist).find(Boolean);
  const ctx = {
    kind: 'album', id, album: d.album.album, artist: aa || d.album.artist, year: d.album.year, genre: d.album.genre,
    dir: d.album.dir, art, tracks: d.tracks,
    onSaved: async () => {
      S.art.delete(id);
      await loadAlbums();
      if (S.route === `album:${id}`) { go(S.route, false); return; } // its page, with the new tags (and the editor closed)
      if (S.route === 'albums' || S.route.startsWith('artist:')) renderGrid();
      if (S.albumById.has(id)) editAlbum(id); else closeDrawer();
    },
  };
  openEditor(ctx);
  if (opts.mb) openMB(ctx);
}

/* ---------- changing an album's cover or an artist's photo (core/src/artwork.rs) ----------
   What Plex has for it, what's found online (each place's pictures come in as it answers), or a
   picture of one's own. Tapping one shows it big at the top; Use this picture makes it Plex's. */
const artItem = (kind, a) => ({ icon: 'image', label: kind === 'artist' ? 'Change photo…' : 'Change cover…', run: () => artPicker(kind, a) });
const ART_FROM = { album: [['apple', 'Apple Music'], ['deezer', 'Deezer'], ['musicbrainz', 'MusicBrainz']], artist: [['deezer', 'Deezer'], ['wikimedia', 'Wikimedia']] };
async function artPicker(kind, a) {
  const person = kind === 'artist';
  const folder = !person && !isPlexId(a.id);
  if (!folder && needPlex()) return;
  const start = (person ? a.artist : `${a.artist || ''} ${a.album}`).trim();
  const now = person ? ARTISTS.get(a.artist)?.photo_url || S.art.get(a.id) || '' : S.art.get(a.id) || '';
  const m = modal(person ? 'Change photo' : 'Change cover', `
    <div class="ap-top"><div class="ap-now${person ? ' round' : ''}" id="apNow">${now ? `<img src="${esc(now)}" alt="">` : ic(person ? 'artist' : 'album')}</div>
      <div class="ap-what"><b class="ellipsis">${esc(person ? a.artist : a.album)}</b><span id="apSay" aria-live="polite">Now</span>
        <button class="btn sm" id="apOwn">${ic('image')}${IS_ANDROID ? 'From this phone' : 'Choose a file'}</button></div></div>
    <form class="wf-box ap-find" id="apFind" role="search">${ic('search')}<input type="search" id="apQ" value="${esc(start)}" aria-label="Look for pictures of" autocomplete="off" enterkeyhint="search"></form>
    <div id="apPlex"></div><div id="apWeb"></div>
    ${folder ? '<label class="check ap-embed"><input type="checkbox" id="apEmbed"> Also put it in the songs\' files</label>' : ''}`,
  `<span class="muted ap-note">${folder ? 'Replaces cover.jpg in the album\'s folder, and the cover in Plex.' : 'Changes it in Plex, for every Plex app.'}</span><button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="apGo" disabled>Use this picture</button>`, true);
  m.classList.add('ap');
  const open = () => S.modal?.[1] === m;
  let key = person || folder ? '' : a.id.slice(5);
  let known = !person && !folder;
  let pick = null; // { plex | url | data | path }
  let seq = 0;
  const show = (what, src, say) => {
    pick = what;
    $('#apNow', m).innerHTML = `<img src="${esc(src)}" alt="">`;
    $('#apSay', m).textContent = say;
    $('#apGo', m).disabled = !pick || !known;
  };
  const lists = new Map(); // data-l -> its pictures
  const tiles = (l, list) => {
    lists.set(l, list);
    return list.map((c, i) => `<button class="ap-pic${c.on ? ' now' : ''}" type="button" data-l="${l}" data-i="${i}" aria-label="${esc([c.name, c.sub, c.from, c.on ? 'in use now' : ''].filter(Boolean).join(', '))}"><span><img src="${esc(c.thumb)}" alt="" loading="lazy">${c.on ? `<i>${ic('check')}</i>` : ''}</span><b class="ellipsis">${esc(c.name || c.from)}</b><small class="ellipsis">${esc(c.on ? 'In use now' : c.sub || '')}</small></button>`).join('');
  };
  // (a picture that isn't there, such as an edition without a cover, goes)
  m.addEventListener('error', (e) => {
    const t = e.target.closest?.('.ap-pic');
    if (!t) return;
    const box = t.closest('.ap-grid');
    t.remove();
    if (box && !box.children.length) { box.previousElementSibling?.remove(); box.remove(); nothing(); }
  }, true);
  m.addEventListener('click', (e) => {
    const t = e.target.closest('.ap-pic');
    if (!t) return;
    const c = lists.get(t.dataset.l)[+t.dataset.i];
    $$('.ap-pic.on', m).forEach((x) => x.classList.remove('on'));
    if (c.on) { show(null, c.large, 'Now'); return; }
    t.classList.add('on');
    show(t.dataset.l === 'plex' ? { plex: c.id } : { url: c.id }, c.thumb, `From ${c.from === 'Added by you' ? 'your own pictures' : c.from === 'From your files' ? 'your files' : c.from}`);
    // (the small copy till the big one is in)
    const big = new Image();
    big.onload = () => { if (open() && t.classList.contains('on')) $('#apNow img', m).src = c.large; };
    big.src = c.large;
    $('.modal-body', m).scrollTo({ top: 0, behavior: 'smooth' });
  });
  let left = 0;
  const failed = [];
  const nothing = () => {
    if (left || $('#apWeb .ap-grid', m) || $('#apWeb .ap-none', m)) return;
    $('#apWeb', m).insertAdjacentHTML('beforeend', `<p class="muted ap-none">${failed.length ? `Couldn't reach ${esc(failed.join(' or '))}. Check the connection and search again.` : 'No pictures found. Try other words.'}</p>`);
  };
  const find = () => {
    const q = $('#apQ', m).value.trim();
    if (!q) return;
    const my = ++seq;
    const same = q === start;
    const from = ART_FROM[kind];
    left = from.length;
    failed.length = 0;
    $('#apWeb', m).innerHTML = `<div class="ap-wait"><span class="spinner sm"></span>Looking for pictures…</div>${from.map(([k]) => `<section data-from="${k}"></section>`).join('')}`;
    for (const [k, name] of from) {
      invoke('art_search', { kind, source: k, q, artist: same && !person ? a.artist || '' : '', album: same && !person ? a.album : '' })
        .then((list) => { if (open() && my === seq && list.length) $(`#apWeb [data-from="${k}"]`, m).innerHTML = `<h3>${name}</h3><div class="ap-grid">${tiles(k, list)}</div>`; })
        .catch(() => { if (my === seq) failed.push(name); })
        .finally(() => { if (!open() || my !== seq) return; left--; if (!left) $('.ap-wait', m)?.remove(); nothing(); });
    }
  };
  $('#apFind', m).onsubmit = (e) => { e.preventDefault(); $('#apQ', m).blur(); find(); };
  $('#apOwn', m).onclick = async () => {
    let what, src;
    try {
      if (IS_ANDROID) {
        const file = await pickFile('image/*');
        if (!file) return;
        src = await imageDataUrl(file, 2000);
        what = { data: src };
      } else {
        const path = await invoke('pick_file', { title: person ? 'Choose a photo' : 'Choose a cover', kind: 'image' });
        if (!path) return;
        src = await invoke('image_preview', { path });
        what = { path };
      }
    } catch { toast('That image couldn\'t be read. Try a JPEG or PNG.', 'warn'); return; }
    if (!open()) return;
    $$('.ap-pic.on', m).forEach((x) => x.classList.remove('on'));
    show(what, src, 'Your own picture');
  };
  $('#apGo', m).onclick = async () => {
    const b = $('#apGo', m);
    if (!pick || b.disabled) return;
    b.disabled = true;
    b.textContent = 'Saving…';
    let done;
    try { done = await call('art_set', { kind, id: a.id || '', key, pick, embed: !!$('#apEmbed', m)?.checked }); } catch { if (open()) { b.disabled = false; b.textContent = 'Use this picture'; } return; }
    if (open()) closeModal();
    if (done.plex_error) toast(`The cover is saved in the album's folder, but not in Plex: ${done.plex_error}`, 'warn', 9000);
    else toast(person ? 'Photo changed.' : 'Cover changed.', 'ok');
    artChanged(kind, a, key, done);
  };
  find();
  // What Plex has.
  try {
    const t = await invoke('art_target', { kind, id: a.id || '', name: a.artist || '' });
    if (!open()) return;
    key = t.key;
    known = folder || !!key;
    $('#apGo', m).disabled = !pick || !known;
    // (Plex's own is the one that counts, when nothing's been picked yet)
    const on = t.choices.find((c) => c.on);
    if (on && !pick && !folder && $('#apSay', m).textContent === 'Now') $('#apNow', m).innerHTML = `<img src="${esc(on.large)}" alt="">`;
    if (t.choices.length) $('#apPlex', m).innerHTML = `<h3>In Plex</h3><div class="ap-grid">${tiles('plex', t.choices)}</div>`;
  } catch (e) {
    if (!open()) return;
    if (!known) known = folder;
    $('#apPlex', m).innerHTML = `<p class="muted">${esc(String(e))}</p>`;
  }
}
// The new picture, wherever the old one shows: the page, and the songs playing and coming up.
function artChanged(kind, a, key, done) {
  if (kind === 'artist') {
    const known = ARTISTS.get(a.artist);
    if (known && done.photo_url) known.photo_url = done.photo_url;
  } else {
    S.art.delete(a.id);
    if (key) S.art.delete(`plex:${key}`);
    ARTISTS.delete(a.artist); // (its top songs' covers)
    NP_ART.clear();
    if (key && done.art_url) {
      let here = false;
      for (const t of P.queue) if (t.album_key === key) { t.art_url = done.art_url; t.art_hd_url = done.art_hd_url; here = true; }
      if (here) {
        saveQueue();
        renderDock();
        if (NP.open) renderNowPlaying();
        renderNow();
      }
    }
  }
  go(S.route, false);
}

/* An album's page: its cover, title and artist, Shuffle and Play, Plex's review of it, then its songs
   (under a heading per disc when there are several), when it came out and on what label, and the
   artist's other albums. On Android it's laid out like an artist's (viewArtist), on a backdrop in its
   colour (or the colour picked for it in the full-screen player); on Windows like a playlist's
   (viewPlaylist), with each song's artist, stars and format.
   An album of the library folder (Windows) shows its files straight away, and Plex's side of each
   (what plays, and its stars) as soon as Plex has answered; its tags are edited from here. */
// The folder album's songs: its files, as songs the player knows, with nothing to play yet.
const localSongs = (d) => d.tracks.map((t) => ({
  key: '', title: t.title || t.file.replace(/\.[^.]+$/, ''), artist: t.artist || t.album_artist || d.album.artist, album: t.album || d.album.album,
  track: t.track, disc: t.disc, duration: t.duration, codec: t.codec, sample_rate: t.sample_rate, bit_depth: t.bit_depth, bitrate: t.bitrate,
  local_path: t.path, in_library: true,
}));
// The same songs with Plex's side of each, matched by file (by its name alone where Plex's folder
// isn't mapped to this one: `list` is this album's anyway).
const fileName = (p) => pathKey(p).split('/').pop();
function withPlex(songs, list) {
  const by = new Map(list.flatMap((t) => [[fileName(t.local_path || t.server_path), t]]));
  for (const t of list) by.set(pathKey(t.local_path), t);
  return songs.map((t) => { const p = by.get(pathKey(t.local_path)) || by.get(fileName(t.local_path)); return p ? { ...p, sample_rate: p.sample_rate || t.sample_rate, bit_depth: p.bit_depth || t.bit_depth, bitrate: p.bitrate || t.bitrate, track: t.track || p.track, disc: t.disc || p.disc } : t; });
}
const playable = (t) => !!(t.stream_url || t.transcode_url);
const ALBUM_INFO = new Map(); // album id -> what Plex said about it (plex_album_info), this session
function viewAlbum(id) {
  const local = !isPlexId(id);
  const asPl = !IS_ANDROID; // laid out like a playlist's page
  const kept = offlineOf(`album:${id}`);
  const a = { ...(S.albumById.get(id) || { id, album: kept?.title || 'Album', artist: kept?.artist || '', year: 0, genre: '', tracks: 0 }) };
  const small = S.art.get(id);
  topbar({ icon: 'album', art: small || '', parent: a.artist || 'Albums', title: a.album, actions: arTopActions() });
  if (needLibrary()) return;
  const others = () => S.albums.filter((x) => x.artist === a.artist && x.id !== id)
    .sort((x, y) => (y.year || 0) - (x.year || 0) || x.album.localeCompare(y.album));
  const more = a.artist ? others() : [];
  const moreHtml = more.length ? `<h2 class="ar-h">More by ${esc(a.artist)}</h2><div id="selbar"></div><div class="albums" id="albumGrid"></div>` : '';
  const waiting = Math.max(1, Math.min(a.tracks || 6, 12));
  if (asPl) {
    view().innerHTML = `<div class="pl-page al-page" id="plPage" data-art="${a.has_art === false ? '' : '1'}">
    <div class="pl-bg" aria-hidden="true">${small ? `<img class="pl-bg-img" src="${esc(small)}" alt="">` : ''}</div>
    <section class="pl-head">
      <div class="pl-art" id="alArt">${small ? `<img src="${esc(small)}" alt="">` : ic('album')}</div>
      <div class="pl-info">
        <div>
          <p class="pl-kind">Album</p>
          <h1 class="pl-name" id="alName">${esc(a.album)}</h1>
          <button class="al-artist" id="alArtist" ${a.artist ? '' : 'hidden'}>${esc(a.artist)}</button>
          <p class="pl-meta" id="alMeta"></p>
        </div>
        <div class="ar-bio" id="alBio" hidden><p></p><button class="ar-morebtn" id="alBioMore">More</button></div>
      </div>
    </section>
    <div class="pl-btns">
      <button class="pl-gbtn" id="alShuf" title="Shuffle" aria-label="Shuffle ${esc(a.album)}" disabled>${ic('shuffle')}</button>
      <button class="ar-play pl-play" id="alPlay" aria-label="Play ${esc(a.album)}" disabled>${ic('play')}Play</button>
      <button class="pl-gbtn pl-fav" id="alFav"></button>
      <button class="pl-gbtn dl-btn" id="plDl" data-key="${esc(`album:${id}`)}" aria-haspopup="menu"></button>
      ${local ? `<button class="pl-gbtn" id="alEdit" title="Edit tags and cover" aria-label="Edit tags and cover">${ic('edit')}</button>` : ''}
      <button class="pl-gbtn" id="alMore" title="More" aria-label="More" aria-haspopup="menu">${ic('moreV')}</button>
    </div>
    <div class="ar-songs pl-songs al-songs" id="alSongs">${'<div class="ar-song pl-song wait"><span class="n"></span><span class="ar-st"><b></b><small></small></span></div>'.repeat(waiting)}</div>
    <div class="al-foot" id="alFoot"></div>
    ${moreHtml}
  </div>`;
    plPlaceBtns();
    plApplyLook();
  } else view().innerHTML = `
    <div class="ar-bg" aria-hidden="true"></div>
    <section class="ar-hero al-hero">
      <div class="ar-art al-art" id="alArt">${small ? `<img src="${esc(small)}" alt="">` : ic('album')}</div>
      <div class="ar-info al-info">
        <h1 class="ar-name al-name" id="alName">${esc(a.album)}</h1>
        <button class="al-artist" id="alArtist" ${a.artist ? '' : 'hidden'}>${esc(a.artist)}</button>
        <div class="ar-meta" id="alMeta"></div>
        <div class="ar-btns">
          <button class="ar-shuf" id="alShuf" title="Shuffle" aria-label="Shuffle ${esc(a.album)}" disabled>${ic('shuffle')}</button>
          <button class="ar-play" id="alPlay" aria-label="Play ${esc(a.album)}" disabled>${ic('play')}Play</button>
          <button class="ar-shuf ar-fav" id="alFav"></button>
          <button class="ar-shuf" id="alMore" title="More" aria-label="More" aria-haspopup="menu">${ic('moreV')}</button>
        </div>
        <div class="ar-bio" id="alBio" hidden><p></p><button class="ar-morebtn" id="alBioMore">More</button></div>
      </div>
    </section>
    <div class="ar-songs al-songs" id="alSongs">${'<div class="ar-song al-song wait"><span class="n"></span><span class="ar-st"><b></b></span></div>'.repeat(waiting)}</div>
    <div class="al-foot" id="alFoot"></div>
    ${moreHtml}`;
  if (!asPl) $('#alSongs').style.cssText = plGlassVars(); // its glass panel's colour (CUSTOM.songsGlass)
  // As on an artist's page: the top bar floats over the backdrop, and turns solid (with the
  // album's title) once the big title has scrolled under it.
  S.onScroll = () => {
    const n = $('#alName');
    if (n) document.body.classList.toggle('ar-solid', n.getBoundingClientRect().bottom < $('#topbar').getBoundingClientRect().bottom);
  };
  document.body.classList.add('ar-on');
  document.body.classList.remove('ar-solid');
  $('#alArtist').onclick = () => go(`artist:${a.artist}`);
  favButton($('#alFav'), 'al', id, a.album);
  paintDl();
  if ($('#plDl')) $('#plDl').onclick = (e) => { if (!needPlex()) dlMenu(e.currentTarget, { ...dlAlbum({ ...a, id }), count: tracks?.length || a.tracks || 0 }); };
  if (more.length) {
    S.gridSource = others;
    bindAlbumCards($('#albumGrid'));
    renderGrid();
  }

  const here = () => S.route === `album:${id}` && $('#alSongs');
  let tracks = null;
  // Plex's songs for this album: what plays. A folder album's page doesn't wait for them.
  let plexErr = '';
  // (No server, but downloaded: the songs as they were saved, played from this device.)
  const saved = (e) => (kept ? invoke('offline_tracks', { key: kept.key }).catch(() => { throw e; }) : Promise.reject(e));
  const fromPlex = local ? (S.settings?.plex?.section_key ? invoke('plex_album_tracks', { id }).catch(saved).catch((e) => { plexErr = String(e); return []; }) : Promise.resolve([])) : call('plex_album_tracks', { id }, { quiet: !!kept }).catch(saved);
  fromPlex.catch(() => {});
  // The songs that play, once Plex has answered; null (and why) when there are none.
  const ready = async () => {
    const all = local ? withPlex(tracks || [], await fromPlex) : tracks;
    const list = (all || []).filter(playable);
    if (list.length) return list;
    if (!needPlex()) toast(plexErr || `Plex doesn't have "${a.album}" yet. Try a Plex scan.`, 'warn', 8000);
    return null;
  };
  const same = (x, y) => (x.key && x.key === y.key) || (!!x.local_path && fileName(x.local_path) === fileName(y.local_path));
  const playFrom = async (i, shuffle = false) => {
    const list = await ready();
    if (!list) return;
    const at = i < 0 ? 0 : list.findIndex((t) => same(t, tracks[i]));
    if (at < 0) { toast(`Plex doesn't have "${tracks[i].title}" yet. Try a Plex scan.`, 'warn', 8000); return; }
    playTracks(list, at, shuffle);
  };
  const addAll = async (next) => { const list = await ready(); if (list) enqueue(list.map((t) => ({ ...t })), next); };
  const addOne = async (i, next) => {
    const list = await ready();
    const t = list?.find((x) => same(x, tracks[i]));
    if (t) enqueue([{ ...t }], next); else if (list) toast(`Plex doesn't have "${tracks[i].title}" yet. Try a Plex scan.`, 'warn', 8000);
  };
  bindArTop(() => shareAlbum({ ...a, id, tracks: tracks?.length || a.tracks }, async () => (local ? fromPlex : tracks || fromPlex)));
  let info = ALBUM_INFO.get(id) || null;
  const meta = () => {
    const genre = info?.genres?.slice(0, 2).join(', ') || a.genre;
    const n = tracks ? tracks.length : a.tracks;
    const secs = tracks ? tracks.reduce((s, t) => s + (t.duration || 0), 0) : a.duration;
    const codecs = new Set((tracks || []).map((t) => t.codec));
    $('#alMeta').innerHTML = [genre, a.year || '', n ? plural(n, 'song') : '', secs ? fmtLong(secs) : '',
      tracks?.length && codecs.size === 1 ? fmtFormat(tracks[0]) : ''].filter(Boolean).map(esc).join(' · ');
  };
  meta();

  // The backdrop: the colour picked for this album in the full-screen player, else the cover's.
  const tint = ([h, s]) => {
    document.documentElement.style.setProperty('--ar-h', String(h));
    document.documentElement.style.setProperty('--ar-s', `${Math.min(s, 55)}%`);
  };
  document.documentElement.style.setProperty('--ar-s', '0%');
  let pick = local ? '' : NP_PICK.get(`k:${id.slice(5)}`);
  const colourFrom = (url) => {
    if (pick || !url) return;
    const f = npFound(url, (found) => { if (here() && found && !found.failed) tint(found.auto); });
    if (f && !f.failed) tint(f.auto);
  };
  if (pick) tint(pick === 'black' ? [0, 0] : npFromHex(pick));
  // The cover: the small one already loaded shows at once, the big one when it's in.
  const showArt = (url) => {
    if (!url) return;
    const img = new Image();
    img.onload = () => { const box = $('#alArt'); if (here() && box) box.innerHTML = `<img src="${esc(url)}" alt="">`; };
    img.src = url;
    backdrop(url);
  };
  // Like a playlist's page: the cover, blurred, behind the top.
  const backdrop = (url) => { const bg = $('#plPage .pl-bg'); if (bg && url && !bg.firstElementChild) bg.innerHTML = `<img class="pl-bg-img" src="${esc(url)}" alt="">`; };
  // The small cover also goes in the top bar's tile (shown once it turns solid).
  const tile = (url) => {
    const el = $('#topbar .crumb .tile');
    if (!url || !el || small) return;
    el.style.backgroundImage = `url('${url.replace(/'/g, '%27')}')`;
    el.innerHTML = '';
  };
  wantArt(id).then((u) => { if (here()) { colourFrom(u); tile(u); } });
  invoke('album_art', { id, size: 800 }).then(showArt).catch(() => {});

  const fillInfo = () => {
    if (!info || !here()) return;
    meta();
    if (info.summary) {
      const bio = $('#alBio');
      bio.hidden = false;
      $('p', bio).textContent = info.summary;
      requestAnimationFrame(() => { const p = $('p', bio); $('#alBioMore').hidden = p.scrollHeight <= p.clientHeight + 2; });
      $('#alBioMore').onclick = () => { const open = bio.classList.toggle('open'); $('#alBioMore').textContent = open ? 'Less' : 'More'; };
    }
    foot();
  };
  // Under the songs: when it came out, and the label.
  const foot = () => {
    if (!tracks) return;
    const d = info?.released && new Date(`${info.released.slice(0, 10)}T12:00:00`);
    const when = d && !Number.isNaN(+d) ? d.toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' }) : '';
    $('#alFoot').innerHTML = [when && `Released ${esc(when)}`, info?.studio && esc(info.studio)].filter(Boolean).join('<br>');
  };
  const readInfo = (plexId) => invoke('plex_album_info', { id: plexId }).then((x) => { info = x; ALBUM_INFO.set(id, x); fillInfo(); }).catch(() => {});
  if (info) fillInfo();
  else if (!local) readInfo(id);

  const menuAt = (anchor, x, y, items) => (anchor ? npMenuAt(anchor, items) : contextMenu(x, y, items));
  const songMenu = (i, anchor, x, y) => {
    const t = tracks[i];
    menuAt(anchor, x, y, [
      { icon: 'play', label: 'Play from here', run: () => playFrom(i) },
      { icon: 'next', label: 'Play next', run: () => addOne(i, true) },
      { icon: 'queue', label: 'Add to queue', run: () => addOne(i, false) },
      ...likeItem(t),
      ...(t.key ? [{ icon: 'playlistAdd', label: 'Add to playlist…', run: () => npAddToPlaylist(anchor || $(`.ar-song[data-i="${i}"]`, $('#alSongs')), t) }] : []),
      ...dlSongItem(t),
      ...shareItem(t),
    ]);
  };
  $('#alMore').onclick = (e) => {
    const b = e.currentTarget;
    npMenuAt(b, [
      ...(tracks?.length ? [
        { icon: 'next', label: 'Play next', run: () => addAll(true) },
        { icon: 'queue', label: 'Add to queue', run: () => addAll(false) },
        '-',
      ] : []),
      { icon: 'playlist', label: 'New Plex playlist…', run: () => selAction('playlist', [id]) },
      pinItem({ t: 'album', id, name: a.album, sub: a.artist }),
      ...(a.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a.artist}`) }] : []),
      artItem('album', { ...a, id }),
      ...(local ? ['-',
        { icon: 'edit', label: 'Edit tags and cover', run: () => editAlbum(id) },
        { icon: 'globe', label: 'Find on MusicBrainz', run: () => editAlbum(id, { mb: true }) },
        { icon: 'image', label: 'Write folder.jpg', run: () => selAction('folderjpg', [id]) },
        { icon: 'device', label: 'Put on a device…', run: () => selAction('device', [id]) },
        ...(a.dir ? [{ icon: 'folder', label: 'Open folder', run: () => invoke('open_path', { path: a.dir }) }] : []),
      ] : []),
      ...(asPl ? ['-', { icon: 'palette', label: 'Background and glass…', hint: 'For every album and playlist', run: plLookPanel }] : []),
    ]);
  };
  if ($('#alEdit')) $('#alEdit').onclick = () => editAlbum(id);

  const draw = (list) => {
    if (!here()) return;
    tracks = list;
    // An album that isn't in the library list (opened from a song): its title and artist from Plex.
    if (!local && !S.albumById.has(id) && list[0]) {
      a.album = list[0].album || a.album;
      a.artist = a.artist || list[0].artist;
      $('#alName').textContent = a.album;
      $('#alArtist').textContent = a.artist;
      $('#alArtist').hidden = !a.artist;
      $('#topbar .crumb .title').textContent = a.album;
      if (!small) { colourFrom(list[0].art_url); showArt(list[0].art_hd_url || list[0].art_url); tile(list[0].art_url); }
    }
    meta();
    foot();
    const discs = new Set(list.map((t) => t.disc || 1)).size > 1;
    const stars = starsOn();
    let disc = null;
    $('#alSongs').innerHTML = list.map((t, i) => {
      const head = discs && (t.disc || 1) !== disc ? `<div class="al-disc">Disc ${(disc = t.disc || 1)}</div>` : '';
      if (asPl) {
        return `${head}<div class="ar-song pl-song" data-i="${i}" data-key="${esc(t.key)}" tabindex="0">
        <span class="n">${t.track || i + 1}</span>
        <span class="ar-st"><b>${dlMark(t.key)}${esc(t.title)}</b><small class="pl-sub"><span>${esc(t.artist || a.artist)}</span>${stars && t.key && ratingOf(t) ? starsHtml(t.key, ratingOf(t), true) : ''}</small></span>
        <span class="ar-al">${esc(fmtFormat(t))}</span>
        <span class="d">${fmtDur(t.duration)}</span>
        <button class="iconbtn ar-dots" data-more="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`;
      }
      return `${head}<div class="ar-song al-song" data-i="${i}" data-key="${esc(t.key)}" tabindex="0">
        <span class="n">${t.track || i + 1}</span>
        <span class="ar-st"><b>${esc(t.title)}</b>${t.artist && t.artist !== a.artist ? `<small>${esc(t.artist)}</small>` : ''}</span>
        ${stars && t.key ? `<span class="al-stars">${starsHtml(t.key, ratingOf(t), true)}</span>` : ''}
        <span class="d">${fmtDur(t.duration)}</span>
        <button class="iconbtn ar-dots" data-more="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`;
    }).join('') || `<p class="muted">${local ? 'There are no songs in this folder.' : 'Plex has no songs on this album.'}</p>`;
    const play = $('#alPlay'), shuf = $('#alShuf');
    play.disabled = shuf.disabled = !list.length;
    play.onclick = () => playFrom(-1);
    shuf.onclick = () => playFrom(-1, true);
    const box = $('#alSongs');
    box.onclick = (e) => {
      if (e.target.closest('.stars')) return;
      const dots = e.target.closest('[data-more]');
      if (dots) { songMenu(+dots.dataset.more, dots); return; }
      const row = e.target.closest('.ar-song[data-i]');
      if (row) playFrom(+row.dataset.i); // the album, from this song
    };
    box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.i) playFrom(+e.target.dataset.i); };
    songDrag(box, '.ar-song[data-i]', (row) => addOne(+row.dataset.i, true), (row) => songMenu(+row.dataset.i, $('[data-more]', row)));
    box.oncontextmenu = (e) => {
      const row = e.target.closest('.ar-song[data-i]');
      if (!row) return;
      e.preventDefault();
      songMenu(+row.dataset.i, null, e.clientX, e.clientY);
    };
    markPlaying();
  };
  if (!local) { fromPlex.then(draw).catch(() => { if (here()) $('#alSongs').innerHTML = ''; }); return; }
  call('library_album', { id }).then(async (d) => {
    draw(localSongs(d));
    const list = await fromPlex;
    if (!here() || !list.length) return;
    draw(withPlex(tracks, list));
    // Plex's album: the colour picked for it in the full-screen player, its review and release date.
    const own = tracks.find((t) => t.album_key);
    if (!own) return;
    pick = NP_PICK.get(npAlbumKey(own));
    if (pick) tint(pick === 'black' ? [0, 0] : npFromHex(pick));
    if (!info) readInfo(`plex:${own.album_key}`);
  }).catch(() => { if (here()) $('#alSongs').innerHTML = ''; });
}

function openEditor(ctx) {
  const rows = ctx.tracks.map((t, i) => `<tr data-i="${i}">
      <td class="num"><input type="number" min="0" data-f="disc" value="${t.disc || ''}" aria-label="Disc"></td>
      <td class="num"><input type="number" min="0" data-f="track" value="${t.track || ''}" aria-label="Track number"></td>
      <td><input type="text" data-f="title" value="${esc(t.title)}" placeholder="${esc(t.file || '')}" aria-label="Title"></td>
      <td><input type="text" data-f="artist" value="${esc(t.artist)}" aria-label="Artist"></td>
      <td><span class="fmt ${isHires(t) ? 'hr' : ''}">${esc(fmtFormat(t))}</span></td>
      <td class="dim small">${t.duration ? fmtDur(t.duration) : ''}</td>
    </tr>`).join('');
  const d = drawer(`
    <div class="drawer-head">
      <div class="art" id="edArt">${ctx.art ? `<img src="${esc(ctx.art)}" alt="">` : ic('album')}</div>
      <div class="info">
        <label class="wide">Album<input type="text" id="edAlbum" value="${esc(ctx.album)}"></label>
        <label>Album artist<input type="text" id="edAA" value="${esc(ctx.artist)}"></label>
        <label>Year<input type="number" id="edYear" value="${ctx.year || ''}"></label>
        <label>Genre<input type="text" id="edGenre" value="${esc(ctx.genre || '')}"></label>
        <label>&nbsp;<div class="row"><button class="btn sm" id="edCover">${ic('image')}Change cover</button><button class="btn sm" id="edMB">${ic('globe')}MusicBrainz</button></div></label>
        <div class="wide path ellipsis" title="${esc(ctx.dir || '')}">${esc(ctx.dir || '')}</div>
      </div>
      <button class="x" data-close aria-label="Close">×</button>
    </div>
    <div class="drawer-body">
      <table><thead><tr><th>Disc</th><th>#</th><th>Title</th><th>Artist</th><th>Format</th><th>Time</th></tr></thead><tbody>${rows}</tbody></table>
    </div>
    <div class="drawer-foot">
      ${ctx.kind === 'album' ? `<button class="btn primary" id="edPlay">${ic('play')}Play</button><button class="btn" id="edFolder">${ic('image')}Write folder.jpg</button>` : ''}
      ${ctx.dir ? `<button class="btn ghost" id="edOpen">${ic('folder')}Open folder</button>` : ''}
      <div class="grow"></div>
      <button class="btn ghost" data-close>Close</button>
      <button class="btn primary" id="edSave">Save tags</button>
    </div>`);
  let coverPath = null;
  $('#edCover', d).onclick = async () => {
    const p = await call('pick_file', { title: 'Choose a cover image', kind: 'image' });
    if (!p) return;
    coverPath = p;
    const url = await call('image_preview', { path: p }).catch(() => null);
    $('#edArt', d).innerHTML = url ? `<img src="${esc(url)}" alt="">` : 'New cover chosen';
    toast('The new cover is embedded when you save.');
  };
  $('#edMB', d).onclick = () => openMB(ctx);
  const open = $('#edOpen', d);
  if (open) open.onclick = () => invoke('open_path', { path: ctx.dir });
  const playBtn = $('#edPlay', d);
  if (playBtn) playBtn.onclick = () => playAlbum(ctx.id);
  const folder = $('#edFolder', d);
  if (folder) folder.onclick = async () => {
    const r = await runJob('folderart', () => call('write_folder_art', { ids: [ctx.id], overwrite: true })).catch(() => null);
    if (r?.written) toast(`folder.jpg written (${S.settings.folder_art_size}×${S.settings.folder_art_size}).`, 'ok');
    else if (r) toast('No cover found to make folder.jpg from.', 'warn');
  };
  $('#edSave', d).onclick = async () => {
    const A = {
      album: $('#edAlbum', d).value.trim(),
      aa: $('#edAA', d).value.trim(),
      year: parseInt($('#edYear', d).value, 10) || 0,
      genre: $('#edGenre', d).value.trim(),
    };
    const edits = [];
    ctx.tracks.forEach((t, i) => {
      const row = $(`tr[data-i="${i}"]`, d);
      const e = { path: t.path };
      if (A.album !== (ctx.album || '')) e.album = A.album;
      if (A.aa !== (ctx.artist || '')) e.album_artist = A.aa;
      if (A.year !== (ctx.year || 0)) e.year = A.year;
      if (A.genre !== (ctx.genre || '')) e.genre = A.genre;
      for (const f of ['title', 'artist']) {
        const v = $(`[data-f="${f}"]`, row).value.trim();
        if (v !== (t[f] || '')) e[f] = v;
      }
      for (const f of ['track', 'disc']) {
        const v = parseInt($(`[data-f="${f}"]`, row).value, 10) || 0;
        if (v !== (t[f] || 0)) e[f] = v;
      }
      if (Object.keys(e).length > 1 || coverPath) edits.push(e);
    });
    if (!edits.length) { toast('Nothing changed.'); return; }
    $('#edSave', d).disabled = true;
    try {
      const n = await call('save_tags', { edits, cover: coverPath });
      toast(`Saved tags on ${plural(n, 'file')}.`, 'ok');
      await ctx.onSaved();
    } catch {
      $('#edSave', d).disabled = false;
    }
  };
}

function openMB(ctx) {
  const m = modal('Find on MusicBrainz', `
    <div class="row">
      <input type="text" id="mbArtist" placeholder="Artist" value="${esc(ctx.artist || '')}" style="flex:1">
      <input type="text" id="mbAlbum" placeholder="Album" value="${esc(ctx.album || '')}" style="flex:1">
      <button class="btn primary" id="mbGo">${ic('search')}Search</button>
    </div>
    <label class="check" style="margin:12px 0"><input type="checkbox" id="mbCover" checked> Also embed the cover from the Cover Art Archive</label>
    <div class="muted small" style="margin-bottom:10px">This folder has ${plural(ctx.tracks.length, 'track')}. Releases with the same count are marked. Tracks are matched in disc and track order.</div>
    <div id="mbRes"></div>`, '', true);
  const go2 = async () => {
    const res = $('#mbRes', m);
    res.innerHTML = '<div class="spinner"></div>';
    try {
      const list = await call('mb_search', { artist: $('#mbArtist', m).value, album: $('#mbAlbum', m).value });
      if (!list.length) { res.innerHTML = '<p class="muted">No releases found. Try fewer words.</p>'; return; }
      res.innerHTML = list.map((r, i) => `<div class="result">
          <div class="grow"><b>${esc(r.title)}</b> <span class="muted">${esc(r.artist)}</span>
            <div class="small muted">${[r.date, r.country, r.label, r.media].filter(Boolean).map(esc).join(' • ')}</div></div>
          <span class="pill ${r.tracks === ctx.tracks.length ? 'ok' : ''}">${plural(r.tracks, 'track')}</span>
          <button class="btn sm" data-apply="${i}">Apply</button></div>`).join('');
      $$('[data-apply]', res).forEach((b) => (b.onclick = async () => {
        const r = list[+b.dataset.apply];
        b.disabled = true;
        b.textContent = 'Tagging…';
        try {
          const n = await call('mb_apply', { paths: ctx.tracks.map((t) => t.path), release: r.id, cover: $('#mbCover', m).checked });
          toast(`Tagged ${plural(n, 'file')} from "${r.title}".`, 'ok');
          closeModal();
          await ctx.onSaved();
        } catch { b.disabled = false; b.textContent = 'Apply'; }
      }));
    } catch { res.innerHTML = ''; }
  };
  $('#mbGo', m).onclick = go2;
  $$('input[type=text]', m).forEach((i) => (i.onkeydown = (e) => { if (e.key === 'Enter') go2(); }));
  if (ctx.album || ctx.artist) go2();
}

