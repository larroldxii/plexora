'use strict';
/* Plexora's page, part 11 of 16 (index.html loads them in order): the album page, the tag editor and MusicBrainz. */
/* =====================================================================
   ALBUM EDITOR
   ===================================================================== */
async function openAlbum(id, opts = {}) {
  if (isPlexId(id)) { go(`album:${id}`); return; }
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
      if (S.route === 'albums' || S.route.startsWith('artist:')) renderGrid();
      if (S.albumById.has(id)) openAlbum(id); else closeDrawer();
    },
  };
  openEditor(ctx);
  if (opts.mb) openMB(ctx);
}

/* An album's page, laid out like an artist's (viewArtist): its cover on a backdrop in its colour
   (or the colour picked for it in the full-screen player), the title and artist, Shuffle and Play,
   Plex's review of it, then its songs (under a heading per disc when there are several), when it
   came out and on what label, and the artist's other albums. Albums of the library browsed in
   Plex; an album of the library folder (Windows) opens in the tag editor instead (openAlbum). */
const ALBUM_INFO = new Map(); // album id -> what Plex said about it (plex_album_info), this session
function viewAlbum(id) {
  const a = { ...(S.albumById.get(id) || { id, album: 'Album', artist: '', year: 0, genre: '', tracks: 0 }) };
  const small = S.art.get(id);
  topbar({ icon: 'album', art: small || '', parent: a.artist || 'Albums', title: a.album, actions: arTopActions() });
  if (needLibrary()) return;
  const others = () => S.albums.filter((x) => x.artist === a.artist && x.id !== id)
    .sort((x, y) => (y.year || 0) - (x.year || 0) || x.album.localeCompare(y.album));
  const more = a.artist ? others() : [];
  view().innerHTML = `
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
          <button class="ar-shuf" id="alMore" title="More" aria-label="More" aria-haspopup="menu">${ic('moreV')}</button>
        </div>
        <div class="ar-bio" id="alBio" hidden><p></p><button class="ar-morebtn" id="alBioMore">More</button></div>
      </div>
    </section>
    <div class="ar-songs al-songs" id="alSongs">${'<div class="ar-song al-song wait"><span class="n"></span><span class="ar-st"><b></b></span></div>'.repeat(Math.max(1, Math.min(a.tracks || 6, 12)))}</div>
    <div class="al-foot" id="alFoot"></div>
    ${more.length ? `<h2 class="ar-h">More by ${esc(a.artist)}</h2><div id="selbar"></div><div class="albums" id="albumGrid"></div>` : ''}`;
  $('#alSongs').style.cssText = plGlassVars(); // its glass panel's colour (CUSTOM.songsGlass)
  // As on an artist's page: the top bar floats over the backdrop, and turns solid (with the
  // album's title) once the big title has scrolled under it.
  S.onScroll = () => {
    const n = $('.ar-name');
    if (n) document.body.classList.toggle('ar-solid', n.getBoundingClientRect().bottom < $('#topbar').getBoundingClientRect().bottom);
  };
  document.body.classList.add('ar-on');
  document.body.classList.remove('ar-solid');
  $('#alArtist').onclick = () => go(`artist:${a.artist}`);
  if (more.length) {
    S.gridSource = others;
    bindAlbumCards($('#albumGrid'));
    renderGrid();
  }

  const here = () => S.route === `album:${id}` && $('#alSongs');
  let tracks = null;
  bindArTop(() => shareWithFriend({ title: a.album, keys: async () => (tracks || await call('plex_album_tracks', { id })).map((t) => t.key) }));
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
  const pick = NP_PICK.get(`k:${id.slice(5)}`);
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
  };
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
  if (info) fillInfo();
  else invoke('plex_album_info', { id }).then((x) => { info = x; ALBUM_INFO.set(id, x); fillInfo(); }).catch(() => {});

  const menuAt = (anchor, x, y, items) => (anchor ? npMenuAt(anchor, items) : contextMenu(x, y, items));
  const songMenu = (i, anchor, x, y) => {
    const t = tracks[i];
    menuAt(anchor, x, y, [
      { icon: 'play', label: 'Play from here', run: () => playTracks(tracks, i, false) },
      { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
      { icon: 'playlistAdd', label: 'Add to playlist…', run: () => npAddToPlaylist(anchor || $(`.al-song[data-i="${i}"]`), t) },
      ...(canShare(t) ? [{ icon: 'share', label: 'Share with a friend…', run: () => shareSong(t) }] : []),
    ]);
  };
  $('#alMore').onclick = (e) => {
    const b = e.currentTarget;
    npMenuAt(b, [
      ...(tracks?.length ? [
        { icon: 'next', label: 'Play next', run: () => enqueue(tracks.map((t) => ({ ...t })), true) },
        { icon: 'queue', label: 'Add to queue', run: () => enqueue(tracks.map((t) => ({ ...t }))) },
        '-',
      ] : []),
      { icon: 'playlist', label: 'New Plex playlist…', run: () => selAction('playlist', [id]) },
      pinItem({ t: 'album', id, name: a.album, sub: a.artist }),
      ...(a.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a.artist}`) }] : []),
    ]);
  };

  call('plex_album_tracks', { id }).then((list) => {
    if (!here()) return;
    tracks = list;
    // An album that isn't in the library list (opened from a song): its title and artist from Plex.
    if (!S.albumById.has(id) && list[0]) {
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
      return `${head}<div class="ar-song al-song" data-i="${i}" data-key="${esc(t.key)}" tabindex="0">
        <span class="n">${t.track || i + 1}</span>
        <span class="ar-st"><b>${esc(t.title)}</b>${t.artist && t.artist !== a.artist ? `<small>${esc(t.artist)}</small>` : ''}</span>
        ${stars && t.key ? `<span class="al-stars">${starsHtml(t.key, ratingOf(t), true)}</span>` : ''}
        <span class="d">${fmtDur(t.duration)}</span>
        <button class="iconbtn ar-dots" data-more="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`;
    }).join('') || '<p class="muted">Plex has no songs on this album.</p>';
    const play = $('#alPlay'), shuf = $('#alShuf');
    play.disabled = shuf.disabled = !list.length;
    play.onclick = () => playTracks(list, 0, false);
    shuf.onclick = () => playTracks(list, 0, true);
    const box = $('#alSongs');
    box.onclick = (e) => {
      if (e.target.closest('.stars')) return;
      const dots = e.target.closest('[data-more]');
      if (dots) { songMenu(+dots.dataset.more, dots); return; }
      const row = e.target.closest('.al-song[data-i]');
      if (row) playTracks(list, +row.dataset.i, false); // the album, from this song
    };
    box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.i) playTracks(list, +e.target.dataset.i, false); };
    box.oncontextmenu = (e) => {
      const row = e.target.closest('.al-song[data-i]');
      if (!row) return;
      e.preventDefault();
      songMenu(+row.dataset.i, null, e.clientX, e.clientY);
    };
    markPlaying();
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

