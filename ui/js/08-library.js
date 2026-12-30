'use strict';
/* Plexora's page, part 8 of 16 (index.html loads them in order): the Library page, albums and artists. */
/* ---------- Library (the bottom bar's Library; "Browse" in the sidebar) ----------
   Every way into the music: artists, albums, tracks, the newest songs, genres, playlists, compilations, years, moods,
   styles and what's downloaded, as covers or as a list (the button at the top; CUSTOM.libView).
   Genres, moods, styles and release types come from Plex's own filters, so every genre an album
   has counts; a library folder (Windows) has each album's genre and year from its tags. */
const BROWSE = { values: {}, albums: {} }; // what Plex said, this session
// [id, icon, name, Plex only]
const LIB_CATS = [['artists', 'artist', 'Artists'], ['albums', 'album', 'Albums'], ['tracks', 'tracks', 'Tracks'], ['recent', 'clock', 'Recently added'], ['genres', 'tag', 'Genres'],
  ['playlists', 'playlist', 'Playlists'], ['compilations', 'stack', 'Compilations'], ['years', 'calendar', 'Years'], ['moods', 'smile', 'Moods', true],
  ['styles', 'layers', 'Styles', true], ['downloaded', 'download', 'Downloaded'], ['wishlist', 'bookmark', 'Wishlist'], ['duplicates', 'cleanup', 'Duplicates', true]];
// The Plex filter of each browsable list.
const BROWSE_FIELD = { genres: 'genre', moods: 'mood', styles: 'style' };
const BROWSE_NAME = { genres: 'Genres', moods: 'Moods', styles: 'Styles', years: 'Years', compilations: 'Compilations', downloaded: 'Downloaded', recent: 'Recently added', most: 'Most played', rated: 'Top rated' };
// A colour for a tile, the same every time for the same name.
const hueOf = (s) => [...String(s)].reduce((h, c) => (h * 31 + c.charCodeAt(0)) % 360, 17);
const isVarious = (a) => /^various( artists)?$|^va$/i.test((a.artist || '').trim());
// The Covers / List button at the top of the library pages.
function libViewBtn() {
  return `<button class="iconbtn lib-view" id="tbView"></button>`;
}
function bindLibView() {
  const b = $('#tbView');
  if (!b) return;
  const paint = () => {
    const list = CUSTOM.libView === 'list';
    b.innerHTML = ic(list ? 'grid' : 'list');
    b.title = list ? 'Show as covers' : 'Show as a list';
    b.setAttribute('aria-label', b.title);
  };
  paint();
  b.onclick = () => { setCustom((x) => { x.libView = x.libView === 'list' ? 'covers' : 'list'; }); paint(); };
}

/* ---------- the Library page: a banner and picture tiles ----------
   A banner across the top (how many songs; albums, artists and playlists under it; a tap opens
   Tracks), then a tile for each way into the music, in the order and with the ones shown that you
   choose (CUSTOM.lib). Each has a picture: an album cover from the library (a different one each
   day), or one of your own, kept in the app like Home's banner (LIB_IMG; 'hero' is the banner's).
   Hold a tile and drag it to move it; hold it and let go (or right-click it) to change its picture
   or hide it. The banner's ⋮ does the same for the banner. */
const LIB_IMG = { urls: new Map(), loaded: false };
async function libImgLoad() {
  if (LIB_IMG.loaded) return;
  LIB_IMG.loaded = true;
  try {
    const all = await mediaStore('readonly', (st) => st.getAll());
    for (const r of all || []) if (r?.key?.startsWith('lib:') && r.blob) LIB_IMG.urls.set(r.key.slice(4), URL.createObjectURL(r.blob));
  } catch { /* none of your own */ }
}
async function libImgSet(id, file) {
  if (bannerKind(file) !== 'image') { toast(`${file.name} isn't an image.`, 'warn'); return false; }
  if (file.size > 40 * 1024 * 1024) { toast(`${file.name} is ${fmtBytes(file.size)}: a picture can be up to 40 MB.`, 'warn'); return false; }
  const key = `lib:${id}`;
  try { await mediaStore('readwrite', (st) => st.put({ key, blob: file, type: file.type, name: file.name }, key)); } catch (e) {
    toast(`Couldn't keep ${file.name} (${e?.message || 'no room'}).`, 'error', 8000);
    return false;
  }
  const old = LIB_IMG.urls.get(id);
  if (old) URL.revokeObjectURL(old);
  LIB_IMG.urls.set(id, URL.createObjectURL(file));
  return true;
}
async function libImgClear(id) {
  try { await mediaStore('readwrite', (st) => st.delete(`lib:${id}`)); } catch { /* gone anyway below */ }
  const old = LIB_IMG.urls.get(id);
  if (old) URL.revokeObjectURL(old);
  LIB_IMG.urls.delete(id);
}
// An album's cover at a size for a tile or a banner (once a session; the small one if that fails).
const BIG_ART = new Map();
function bigArt(id, size) {
  const k = `${id}|${size}`;
  if (!BIG_ART.has(k)) BIG_ART.set(k, invoke('album_art', { id, size }).catch(() => null).then((u) => u || wantArt(id)));
  return BIG_ART.get(k);
}
// The pictures the tiles and the banner have when you haven't given them one: covers from the
// library, each a different album, changing day by day: the artists tile an album of the artist
// with the most, recently added the newest, compilations a compilation, years the newest year's, playlists and downloads a
// playlist's own picture. { id: { album } | { url } }
function libDefaultArt() {
  const day = Math.floor(Date.now() / 86400000);
  if (LIB_IMG.picks && LIB_IMG.picksFor === `${day}|${S.albums.length}`) return LIB_IMG.picks;
  const withArt = S.albums.filter((a) => a.has_art).sort((a, b) => hueOf(a.id) - hueOf(b.id) || (a.id < b.id ? -1 : 1));
  const n = withArt.length;
  const used = new Set();
  let at = n ? day % n : 0;
  const next = (want) => {
    for (let i = 0; i < n; i++) {
      const a = withArt[(at + i) % n];
      if (!used.has(a.id) && (!want || want(a))) { used.add(a.id); if (!want) at = (at + i + 1) % n; return { album: a.id }; }
    }
    return want ? next() : null;
  };
  const most = [...S.albums.reduce((m, a) => m.set(a.artist, (m.get(a.artist) || 0) + 1), new Map())].sort((a, b) => b[1] - a[1])[0]?.[0];
  const newest = Math.max(0, ...S.albums.map((a) => a.year || 0));
  const pl = (list) => list?.find((p) => p.art_url);
  const picks = { hero: next() };
  const latest = recentAlbums(40).find((a) => a.has_art)?.id;
  picks.recent = next((a) => a.id === latest);
  picks.artists = next((a) => a.artist === most);
  picks.compilations = next(isVarious);
  picks.years = next((a) => a.year === newest);
  for (const [id] of LIB_CATS) if (!picks[id]) picks[id] = next();
  const p = pl(S.plexPlaylists);
  if (p) picks.playlists = { url: p.art_url };
  const d = pl(OFF.all);
  if (d) picks.downloaded = { url: d.art_url };
  LIB_IMG.picks = picks;
  LIB_IMG.picksFor = `${day}|${S.albums.length}`;
  return picks;
}
// What's downloaded: "2 playlists", or "5 downloads" when there are albums or songs too.
const dlWords = () => (OFF.all.length === OFF.playlists.length ? plural(OFF.all.length, 'playlist') : plural(OFF.all.length, 'download'));
// A tile's (or the banner's) picture: yours, else its usual one. Resolves to an address or null.
function libArt(id, size) {
  const mine = LIB_IMG.urls.get(id);
  if (mine) return Promise.resolve(mine);
  const d = libDefaultArt()[id];
  return d?.url ? Promise.resolve(d.url) : d?.album ? bigArt(d.album, size) : Promise.resolve(null);
}
const libShown = (x) => { const c = LIB_CATS.find((y) => y[0] === x.id); return !!c && (S.source === 'plex' || !c[3] || (x.id === 'duplicates' && !!S.settings?.plex?.section_key)); };
const libRoute = (id) => (['artists', 'albums', 'tracks', 'playlists', 'wishlist', 'duplicates'].includes(id) ? id : `browse:${id}`);
// The library's wave, for the banner: lines rising and falling across its lower right.
const LIB_WAVE = `<svg class="lh-wave" viewBox="0 0 600 160" preserveAspectRatio="none" aria-hidden="true">${Array.from({ length: 9 }, (_, i) => {
  const y = 120 - i * 5;
  return `<path d="M0 ${150 - i * 2} C 120 ${140 - i * 3}, 200 ${y + 30}, 300 ${y + 10} S 470 ${40 + i * 6}, 600 ${70 - i * 4}" style="opacity:${(0.9 - i * 0.08).toFixed(2)}"/>`;
}).join('')}</svg>`;

async function viewLibrary() {
  // "Your Library" big in the top bar (even with the bottom bar, which leaves other pages' names out),
  // and your picture beside the Covers/List button.
  topbar({ icon: 'library', title: 'Your Library', actions: `${libViewBtn()}<button class="iconbtn lib-me" id="tbMe" title="Your picture" aria-label="Your picture">${mePicHtml()}</button>` }).classList.add('tb-big');
  bindLibView();
  const me = $('#tbMe');
  const mePaint = () => { if (me.isConnected) { me.innerHTML = mePicHtml(); picFallback(me); } };
  picFallback(me);
  me.onclick = () => meMenu(me, mePaint);
  if (needLibrary()) return;
  const route = S.route;
  await libImgLoad();
  if (S.route !== route) return;
  meLoad().then(mePaint);
  const artists = new Set(S.albums.map((a) => a.artist)).size;
  const years = new Set(S.albums.map((a) => a.year).filter(Boolean)).size;
  const pls = (S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists).length;
  const songs = S.albums.reduce((n, a) => n + (a.tracks || 0), 0);
  const count = {
    artists: plural(artists, 'artist'),
    albums: plural(S.albums.length, 'album'),
    tracks: plural(songs, 'track'),
    playlists: plural(pls, 'playlist'),
    years: plural(years, 'year'),
    wishlist: WISH.list.length ? `${WISH.list.length} saved` : 'Nothing yet',
    downloaded: OFF.all.length ? `${dlWords()} • ${fmtBytes(OFF.size)}` : 'Nothing yet',
  };
  const cats = CUSTOM.lib.filter((x) => x.on && libShown(x)).map((x) => LIB_CATS.find((c) => c[0] === x.id));
  const hero = !CUSTOM.libHero ? '' : `<div class="lib-hero" data-route="tracks" tabindex="0" role="link" aria-label="All ${plural(songs, 'track')}">
      <span class="lh-img" data-lib-img="hero"></span>${LIB_WAVE}
      <div class="lh-in"><span class="lh-chip">${ic('layers')}Your Library</span><h2>${songs.toLocaleString()} ${songs === 1 ? 'Track' : 'Tracks'}</h2>
        <p>${[plural(S.albums.length, 'album'), plural(artists, 'artist'), pls && plural(pls, 'playlist')].filter(Boolean).join(' • ')}</p></div>
      <button class="iconbtn lh-more" id="lhMore" title="Banner" aria-label="Banner options" aria-haspopup="menu">${ic('moreV')}</button>
    </div>`;
  view().innerHTML = `${hero}
    <div class="lib-cats" id="libCats">${cats.map(([id, icon, name], i) => `<button class="lib-cat" data-id="${id}" data-route="${libRoute(id)}" style="--h:${(i * 37 + 200) % 360}">
      <span class="lc-img" data-lib-img="${id}"></span>${ic(icon)}<span class="lc-t"><b>${name}</b>${count[id] ? `<span>${count[id]}</span>` : ''}</span></button>`).join('')}</div>
    ${cats.length ? '' : `<div class="empty"><p>Every tile is hidden.</p><button class="btn primary" data-route="customize:library">Choose the tiles</button></div>`}`;
  const v = view();
  bindRoutes(v);
  // The pictures, as they come.
  $$('[data-lib-img]', v).forEach((el) => {
    const id = el.dataset.libImg;
    libArt(id, id === 'hero' ? 1200 : 640).then((url) => { if (url && el.isConnected) { el.style.backgroundImage = `url(${JSON.stringify(url)})`; el.classList.add('on'); } });
  });
  const more = $('#lhMore', v);
  if (more) {
    more.onclick = (e) => { e.stopPropagation(); libPicMenu('hero', e.currentTarget); };
    $('.lib-hero', v).addEventListener('contextmenu', (e) => { e.preventDefault(); libPicMenu('hero', more); });
  }
  libDrag($('#libCats', v));
}
// A tile's or the banner's menu: its picture, or hiding it.
function libPicMenu(id, anchor) {
  const r = anchor.getBoundingClientRect();
  const name = id === 'hero' ? 'The banner' : LIB_CATS.find((c) => c[0] === id)?.[2] || '';
  const redo = () => { if (S.route === 'library') viewLibrary(); };
  const hide = () => {
    setCustom((x) => { if (id === 'hero') x.libHero = false; else x.lib.find((c) => c.id === id).on = false; });
    redo();
    toast(`${name} is hidden. Customize › Library brings ${id === 'hero' ? 'it' : 'tiles'} back.`, 'ok', 7000, {
      label: 'Undo', run: () => { setCustom((x) => { if (id === 'hero') x.libHero = true; else x.lib.find((c) => c.id === id).on = true; }); redo(); },
    });
  };
  const use = async (f) => { if (f && (await libImgSet(id, f))) redo(); };
  contextMenu(Math.max(8, r.left + r.width / 2 - 130), r.top + Math.min(r.height / 2, 60), [
    { head: name },
    { icon: 'image', label: 'Change the picture', hint: 'An image or GIF from this device', run: async () => use(await pickFile('image/*')) },
    { icon: 'link', label: 'Paste a link', hint: 'To an image or GIF online', run: () => pasteLink('Picture from a link', false, use) },
    ...(LIB_IMG.urls.has(id) ? [{ icon: 'album', label: 'Use the usual picture', hint: 'A cover from your library', run: async () => { await libImgClear(id); redo(); } }] : []),
    ...(id === 'hero' ? [] : [{ icon: 'up', label: 'Move it', hint: 'Hold it, then drag it where you want it', run: () => toast('Hold a tile, then drag it where you want it.', 'info') }]),
    { icon: 'x', label: id === 'hero' ? 'Hide the banner' : 'Hide this tile', run: hide },
    '-',
    { icon: 'palette', label: 'Show, hide and order them', hint: 'Customize › Library and artists', run: () => go('customize:library') },
  ]);
}
/* Holding a tile: it lifts. Let go without moving and its menu opens; drag it and the others step
   aside to show where it will go, and it drops into that place (the order is kept). Near the top or
   bottom of the page, the page scrolls. A mouse does the same (hold the button), and a right-click
   opens the menu. */
function libDrag(grid) {
  if (!grid) return;
  const G = { g: null, touchAt: 0, quiet: 0 };
  const main = $('#main');
  const start = (x, y, target) => {
    const tile = target.closest?.('.lib-cat');
    if (!tile || !grid.contains(tile) || G.g) return false;
    const g = { tile, x0: x, y0: y, x, y, mode: 'wait' };
    g.timer = setTimeout(() => lift(g), 420);
    G.g = g;
    return true;
  };
  const lift = (g) => {
    if (G.g !== g || g.mode !== 'wait' || !g.tile.isConnected) return;
    g.mode = 'held';
    g.tiles = [...grid.children].filter((t) => t.classList.contains('lib-cat'));
    g.rects = g.tiles.map((t) => t.getBoundingClientRect());
    g.from = g.to = g.tiles.indexOf(g.tile);
    g.top0 = main.scrollTop;
    grid.classList.add('dragging');
    g.tile.classList.add('lifted');
    navigator.vibrate?.(12);
    edge(g);
  };
  // The lifted tile under the finger; the others in the places the new order gives them.
  const place = (g) => {
    const sy = main.scrollTop - g.top0;
    g.tile.style.transform = `translate(${g.x - g.x0}px, ${g.y - g.y0 + sy}px) scale(1.05)`;
    const px = g.x;
    const py = g.y + sy;
    const over = g.rects.findIndex((r) => px >= r.left && px <= r.right && py >= r.top && py <= r.bottom);
    if (over >= 0) g.to = over;
    const order = g.tiles.map((_, i) => i);
    order.splice(g.from, 1);
    order.splice(g.to, 0, g.from);
    order.forEach((ti, slot) => {
      if (ti === g.from) return;
      const a = g.rects[ti];
      const b = g.rects[slot];
      g.tiles[ti].style.transform = slot === ti ? '' : `translate(${b.left - a.left}px, ${b.top - a.top}px)`;
    });
    g.order = order;
  };
  const edge = (g) => {
    if (G.g !== g || (g.mode !== 'drag' && g.mode !== 'held')) return;
    if (g.mode === 'drag') {
      const r = main.getBoundingClientRect();
      const top = r.top + 70;
      const bottom = r.bottom - 150; // (clear of the player and bottom bar)
      const v = g.y < top ? -Math.min(16, (top - g.y) / 4 + 2) : g.y > bottom ? Math.min(16, (g.y - bottom) / 4 + 2) : 0;
      if (v) { const before = main.scrollTop; main.scrollTop += v; if (main.scrollTop !== before) place(g); }
    }
    requestAnimationFrame(() => edge(g));
  };
  const move = (x, y) => {
    const g = G.g;
    if (!g) return false;
    g.x = x;
    g.y = y;
    if (g.mode === 'wait') {
      if (Math.abs(x - g.x0) > 10 || Math.abs(y - g.y0) > 10) { clearTimeout(g.timer); G.g = null; } // scrolling the page
      return false;
    }
    if (g.mode === 'held') {
      if (Math.abs(x - g.x0) < 6 && Math.abs(y - g.y0) < 6) return true;
      g.mode = 'drag';
    }
    place(g);
    return true;
  };
  const end = (cancelled = false) => {
    const g = G.g;
    if (!g) return;
    G.g = null;
    clearTimeout(g.timer);
    if (g.mode === 'wait') return; // a tap: it opens
    G.quiet = Date.now() + 450;
    const settle = () => {
      grid.classList.remove('dragging');
      g.tiles.forEach((t) => { t.style.transform = ''; t.style.transition = ''; });
      g.tile.classList.remove('lifted');
    };
    if (g.mode === 'held') { settle(); if (!cancelled) libPicMenu(g.tile.dataset.id, g.tile); return; }
    if (cancelled || g.to === g.from) {
      g.tile.style.transition = 'transform .18s ease';
      g.tile.style.transform = '';
      setTimeout(settle, 190);
      return;
    }
    const a = g.rects[g.from];
    const b = g.rects[g.to];
    g.tile.style.transition = 'transform .18s ease';
    g.tile.style.transform = `translate(${b.left - a.left}px, ${b.top - a.top}px)`;
    const ids = g.order.map((i) => g.tiles[i].dataset.id);
    setTimeout(() => {
      // Into the places the shown tiles had, so hidden ones (and Plex's own, away from Plex) keep theirs.
      setCustom((x) => {
        const slots = x.lib.map((c, i) => (ids.includes(c.id) ? i : -1)).filter((i) => i >= 0);
        const byId = new Map(x.lib.map((c) => [c.id, c]));
        slots.forEach((slot, k) => { x.lib[slot] = byId.get(ids[k]); });
      });
      if (S.route === 'library') viewLibrary(); else settle();
    }, 190);
  };
  grid.addEventListener('touchstart', (e) => {
    G.touchAt = Date.now();
    if (e.touches.length !== 1) { end(true); return; }
    start(e.touches[0].clientX, e.touches[0].clientY, e.target);
  }, { passive: true });
  grid.addEventListener('touchmove', (e) => { if (G.g && move(e.touches[0].clientX, e.touches[0].clientY) && e.cancelable) e.preventDefault(); }, { passive: false });
  grid.addEventListener('touchend', () => end());
  grid.addEventListener('touchcancel', () => end(true));
  grid.addEventListener('mousedown', (e) => {
    if (e.button !== 0 || Date.now() - G.touchAt < 800 || !start(e.clientX, e.clientY, e.target)) return;
    const mm = (ev) => { if (move(ev.clientX, ev.clientY)) ev.preventDefault(); };
    const mu = () => { window.removeEventListener('mousemove', mm); window.removeEventListener('mouseup', mu); end(); };
    window.addEventListener('mousemove', mm);
    window.addEventListener('mouseup', mu);
  });
  // Right-click: the menu. (A long press on a phone is ours, not the phone's menu.)
  grid.addEventListener('contextmenu', (e) => {
    const tile = e.target.closest('.lib-cat');
    if (!tile) return;
    e.preventDefault();
    if (Date.now() - G.touchAt > 800) libPicMenu(tile.dataset.id, tile);
  });
  grid.addEventListener('click', (e) => { if (Date.now() < G.quiet) { e.stopPropagation(); e.preventDefault(); } }, true);
}

// A list's values: [value, name, how many albums (when known)], or null while Plex hasn't sent them.
function browseVals(what) {
  if (what === 'years') {
    const by = new Map();
    S.albums.forEach((a) => { if (a.year) by.set(a.year, (by.get(a.year) || 0) + 1); });
    return [...by.entries()].sort((a, b) => b[0] - a[0]).map(([y, n]) => [String(y), String(y), n]);
  }
  if (S.source !== 'plex') {
    // A library folder: each album's genre from its tags (no moods or styles).
    const by = new Map();
    S.albums.forEach((a) => { if (a.genre) by.set(a.genre, (by.get(a.genre) || 0) + 1); });
    return [...by.entries()].sort((a, b) => a[0].localeCompare(b[0])).map(([g, n]) => [g, g, n]);
  }
  return BROWSE.values[BROWSE_FIELD[what]]?.map((v) => [v.key, v.title, 0]) || null;
}
const browseRoute = (what, [v, n]) => `browse:${what === 'years' ? 'year' : BROWSE_FIELD[what] || 'genre'}:${encodeURIComponent(v)}:${encodeURIComponent(n)}`;
// The albums (ids) on one value's page, or on Compilations; null while Plex hasn't sent them.
function browseIds(route) {
  const [, field, value] = route.split(':').map((x) => decodeURIComponent(x));
  if (field === 'compilations') {
    if (S.source === 'plex' && !BROWSE.albums.compilations) return null;
    return [...new Set([...S.albums.filter(isVarious).map((a) => a.id), ...(S.source === 'plex' ? BROWSE.albums.compilations : [])])];
  }
  if (field === 'year') return S.albums.filter((a) => String(a.year) === value).map((a) => a.id);
  if (S.source !== 'plex') return S.albums.filter((a) => a.genre === value).map((a) => a.id);
  return BROWSE.albums[`${field}:${value}`] || null;
}

// browse:<list> (genres, moods, styles, years, compilations, downloaded), browse:<songs> (recent, most,
// rated: TR_SETS), or browse:<field>:<value>:<name> for the albums with that genre, mood, style or year.
async function viewBrowse(arg) {
  const [what, key, name] = arg.split(':').map((x) => decodeURIComponent(x || ''));
  const field = BROWSE_FIELD[what];
  if (key !== undefined && key !== '' && name !== undefined) return browseAlbums(what, key, name);
  if (what === 'downloaded') { topbar({ icon: 'download', parent: 'Library', title: 'Downloads' }); browseDownloaded(); return; }
  if (TR_SETS[what]) return viewTracks('', what);
  topbar({ icon: LIB_CATS.find((c) => c[0] === what)?.[1] || 'library', parent: 'Library', title: BROWSE_NAME[what] || 'Library', actions: libViewBtn() });
  bindLibView();
  if (needLibrary()) return;
  if (what === 'compilations') { await browseCompilations(); return; }
  if (!browseVals(what)) {
    view().innerHTML = '<div class="spinner"></div>';
    try { BROWSE.values[field] = await invoke('plex_browse_values', { field }); } catch (e) {
      if (S.route === `browse:${arg}`) emptyState(LIB_CATS.find((c) => c[0] === what)[1], `No ${what} from Plex`, `Plex didn't list them. ${esc(String(e))}`, 'Try again', () => go(S.route, false));
      return;
    }
    if (S.route !== `browse:${arg}`) return;
  }
  const vals = browseVals(what);
  if (!vals.length) {
    emptyState(LIB_CATS.find((c) => c[0] === what)[1], `No ${what} yet`, what === 'moods' || what === 'styles' ? `Plex adds ${what} to albums it has matched online. Refresh the library's metadata in Plex to get them.` : 'Your albums don\'t say.', '', null);
    return;
  }
  view().innerHTML = `<div class="lib-vals">${vals.map(([v, n, c]) => `<button class="lib-val" data-route="${browseRoute(what, [v, n])}" style="--h:${hueOf(n)}"><span>${esc(n)}</span>${c ? `<small>${plural(c, 'album')}</small>` : ''}</button>`).join('')}</div>`;
  bindRoutes(view());
}

// The albums with a genre, mood, style or year, as covers or a list (the Albums page's grid).
async function browseAlbums(field, value, name) {
  const parent = { genre: 'Genres', mood: 'Moods', style: 'Styles', year: 'Years' }[field] || 'Library';
  const icon = { genre: 'tag', mood: 'smile', style: 'layers', year: 'calendar' }[field] || 'album';
  topbar({ icon, parent, title: name, actions: `<button class="iconbtn tb-pin" id="tbPin"></button>${libViewBtn()}` });
  bindLibView();
  pinButton($('#tbPin'), { t: 'browse', id: S.route, name, sub: { genre: 'Genre', mood: 'Mood', style: 'Style', year: 'Year' }[field] || '', icon });
  if (needLibrary()) return;
  const route = S.route;
  if (!browseIds(route)) {
    view().innerHTML = '<div class="spinner"></div>';
    try { BROWSE.albums[`${field}:${value}`] = await invoke('plex_browse_albums', { field, value }); } catch (e) {
      if (S.route === route) emptyState('album', 'Couldn\'t load them', esc(String(e)), 'Try again', () => go(route, false));
      return;
    }
    if (S.route !== route) return;
  }
  showAlbums(browseIds(route), `No albums with ${name} yet.`);
}
// A grid of these albums (by id), in the library's order (artist, then year).
function showAlbums(ids, none) {
  const want = new Set(ids);
  const list = S.albums.filter((a) => want.has(a.id));
  if (!list.length) { emptyState('album', 'No albums', esc(none), '', null); return; }
  view().innerHTML = `<p class="muted" style="margin:0 0 14px">${plural(list.length, 'album')} • <button class="linkbtn" id="brPlay">Play all</button> • <button class="linkbtn" id="brShuf">Shuffle</button></p><div id="selbar"></div><div class="albums" id="albumGrid"></div>`;
  S.gridSource = () => list;
  $('#brPlay').onclick = () => playAlbums(list.map((a) => a.id));
  $('#brShuf').onclick = () => playAlbums([...list].sort(() => Math.random() - 0.5).map((a) => a.id), true);
  bindAlbumCards($('#albumGrid'));
  renderGrid();
}
// Compilations: albums Plex calls compilations (their release type), and any by Various Artists.
async function browseCompilations() {
  if (!browseIds('browse:compilations')) {
    view().innerHTML = '<div class="spinner"></div>';
    const found = [];
    for (const field of ['subformat', 'format']) {
      const vals = await invoke('plex_browse_values', { field }).catch(() => []);
      const c = vals.find((v) => /compilation/i.test(v.title));
      if (c) { found.push(...await invoke('plex_browse_albums', { field, value: c.key }).catch(() => [])); break; }
    }
    BROWSE.albums.compilations = found;
    if (S.route !== 'browse:compilations') return;
  }
  showAlbums(browseIds('browse:compilations'), 'No compilations: albums by Various Artists, or ones Plex calls compilations, show here.');
}

/* =====================================================================
   ALBUMS / ARTISTS
   ===================================================================== */
const CHIPS = [['all', 'All'], ['lossless', 'Lossless'], ['hires', 'Hi-res'], ['lossy', 'Lossy'], ['noart', 'No cover'], ['nofolder', 'No folder.jpg']];
// Plex's album list says nothing about formats or folder.jpg, so a Plex library only has these.
const chips = () => (S.source === 'local' ? CHIPS : CHIPS.filter(([k]) => k === 'all' || k === 'noart'));
const isPlexId = (id) => String(id).startsWith('plex:');
// The album a song is on, in the library shown: Plex's album, or, with the library folder, the folder
// its file is in. '' when the library doesn't have it.
function albumIdOf(t) {
  const has = (id) => (id && S.albumById.has(id) ? id : '');
  const id = has(t.album_id) || has(t.album_key && `plex:${t.album_key}`);
  if (id || S.source !== 'local' || !t.local_path) return id;
  const rel = relToLib(t.local_path).replace(/\\/g, '/');
  S.albumByDir ||= new Map(S.albums.map((a) => [pathKey(a.id), a.id]));
  return S.albumByDir.get(pathKey(rel.includes('/') ? rel.slice(0, rel.lastIndexOf('/')) : '/')) || '';
}
function filteredAlbums() {
  if (!chips().some(([k]) => k === S.chip)) S.chip = 'all';
  return matching(S.albums, S.q, (a) => `${a.artist} ${a.album} ${a.genre} ${a.year}`).filter((a) => {
    switch (S.chip) {
      case 'lossless': return a.lossless;
      case 'hires': return a.hires;
      case 'lossy': return !a.lossless;
      case 'noart': return !a.has_art;
      case 'nofolder': return !a.has_folder_jpg;
      default: return true;
    }
  });
}

function albumCard(a) {
  const url = S.art.get(a.id);
  // On the artist's own page (and "More by" on one of their albums' pages), just the year.
  const theirs = S.route === `artist:${a.artist}` || (S.route.startsWith('album:') && S.albumById.get(S.route.slice(6))?.artist === a.artist);
  const meta = [theirs ? '' : a.artist, a.year || ''].filter(Boolean).map(esc).join(' • ');
  return `<div class="album ${S.sel.has(a.id) ? 'sel' : ''}" data-id="${esc(a.id)}" tabindex="0">
    <div class="cover" data-art="${esc(a.id)}"><div class="pick" data-pick title="Select"></div><button class="play-btn" data-play title="Play" aria-label="Play ${esc(a.album)}">${ic('play')}</button>
      ${url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${ic('album')}</div>`}
      ${a.hires ? '<span class="fmt hr hr-badge" style="background:#000a">Hi-Res</span>' : ''}
    </div>
    <div class="t ellipsis" title="${esc(a.album)}">${esc(a.album)}</div>
    <div class="a ellipsis">${meta}</div>
  </div>`;
}

function bindAlbumCards(root) {
  root.onclick = (e) => {
    const card = e.target.closest('.album');
    if (!card || !root.contains(card)) return;
    const id = card.dataset.id;
    if (e.target.closest('[data-play]')) { playAlbum(id); return; }
    const grid = card.closest('.albums');
    if (grid && !NARROW() && (e.target.closest('[data-pick]') || e.ctrlKey || e.metaKey || S.sel.size > 0)) {
      if (S.sel.has(id)) S.sel.delete(id); else S.sel.add(id);
      card.classList.toggle('sel', S.sel.has(id));
      grid.classList.toggle('selecting', S.sel.size > 0);
      renderSelbar();
      return;
    }
    openAlbum(id);
  };
  root.onkeydown = (e) => { if (e.key === 'Enter' && e.target.classList.contains('album')) openAlbum(e.target.dataset.id); };
  root.oncontextmenu = (e) => {
    const card = e.target.closest('.album');
    if (!card) return;
    e.preventDefault();
    albumMenu(e.clientX, e.clientY, card.dataset.id);
  };
}

function albumMenu(x, y, id) {
  const a = S.albumById.get(id);
  if (!a) return;
  const ids = S.sel.has(id) && S.sel.size > 1 ? [...S.sel] : [id];
  const many = ids.length > 1;
  // An album browsed in Plex has no files here to edit, sync or open.
  if (isPlexId(id)) {
    contextMenu(x, y, [
      { icon: 'play', label: many ? `Play ${ids.length} albums` : 'Play', run: () => (many ? playAlbums(ids) : playAlbum(id)) },
      { icon: 'shuffle', label: 'Shuffle', run: () => playAlbums(ids, true) },
      { icon: 'next', label: 'Play next', run: () => playAlbum(id, 'next') },
      { icon: 'queue', label: 'Add to queue', run: () => (many ? ids.forEach((i) => playAlbum(i, 'queue')) : playAlbum(id, 'queue')) },
      '-',
      { icon: 'playlist', label: 'New Plex playlist…', run: () => selAction('playlist', ids) },
      ...(many ? [] : [pinItem({ t: 'album', id, name: a.album, sub: a.artist }), dlItem(dlAlbum(a)), { icon: 'share', label: 'Share', run: () => shareAlbum(a, () => call('plex_album_tracks', { id })) }, artItem('album', a)]),
      '-',
      { icon: 'album', label: 'Open album', run: () => openAlbum(id) },
      { icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a.artist}`) },
    ]);
    return;
  }
  contextMenu(x, y, [
    { icon: 'play', label: many ? `Play ${ids.length} albums` : 'Play', run: () => (many ? playAlbums(ids) : playAlbum(id)) },
    { icon: 'next', label: 'Play next', run: () => playAlbum(id, 'next') },
    { icon: 'queue', label: 'Add to queue', run: () => (many ? ids.forEach((i) => playAlbum(i, 'queue')) : playAlbum(id, 'queue')) },
    '-',
    { icon: 'edit', label: many ? 'Edit first album' : 'Edit tags', run: () => editAlbum(id) },
    { icon: 'globe', label: 'Find on MusicBrainz', run: () => editAlbum(id, { mb: true }) },
    ...(many ? [] : [artItem('album', a)]),
    { icon: 'image', label: many ? `Write folder.jpg for ${ids.length} albums` : 'Write folder.jpg', run: () => selAction('folderjpg', ids) },
    '-',
    { icon: 'device', label: many ? `Put ${ids.length} albums on a device…` : 'Put on a device…', run: () => selAction('device', ids) },
    { icon: 'playlist', label: 'New Plex playlist…', run: () => selAction('playlist', ids) },
    ...(many ? [] : [pinItem({ t: 'album', id, name: a.album, sub: a.artist }), dlItem(dlAlbum(a)), { icon: 'share', label: 'Share', run: () => shareAlbum(a, () => call('plex_album_tracks', { id })) }]),
    '-',
    { icon: 'album', label: 'Open album', run: () => openAlbum(id) },
    { icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a.artist}`) },
    { icon: 'folder', label: 'Open folder', run: () => invoke('open_path', { path: a.dir }) },
  ]);
}

function viewAlbums() {
  topbar({ icon: 'album', parent: 'Library', title: 'Albums', search: true, actions: `${libViewBtn()}<button class="btn tb-squeeze" id="tbScan" title="${S.source === 'plex' ? 'Refresh from Plex' : 'Rescan the library'}">${ic('sync')}<span>${S.source === 'plex' ? 'Refresh' : 'Rescan'}</span></button>` });
  bindLibView();
  $('#tbScan').onclick = scanLibrary;
  if (needLibrary()) return;
  if (!S.albums.length) { emptyState('album', 'No albums yet', S.source === 'plex' ? 'Refresh to load your Plex library.' : 'Scan your library to load it.', S.source === 'plex' ? 'Refresh' : 'Scan library', scanLibrary); return; }
  view().innerHTML = `
    <div class="lib-bar"><div class="pills" role="group" aria-label="Filter">${chips().map(([k, l]) => `<button class="${S.chip === k ? 'on' : ''}" data-chip="${k}">${l}</button>`).join('')}</div><span class="muted small" id="libShown"></span></div>
    <div id="selbar"></div>
    <div class="albums" id="albumGrid"></div>`;
  S.gridSource = filteredAlbums;
  $('#tbSearch').oninput = debounce((e) => { S.q = e.target.value; renderGrid(); }, 150);
  $$('[data-chip]').forEach((b) => (b.onclick = () => { S.chip = b.dataset.chip; $$('[data-chip]').forEach((x) => x.classList.toggle('on', x === b)); renderGrid(); }));
  bindAlbumCards($('#albumGrid'));
  renderGrid();
}

function renderGrid() {
  const grid = $('#albumGrid');
  if (!grid) return;
  const list = (S.gridSource || filteredAlbums)();
  grid.innerHTML = list.map(albumCard).join('') || '<div class="empty" style="grid-column:1/-1"><p>No albums match.</p></div>';
  grid.classList.toggle('selecting', S.sel.size > 0);
  const shown = $('#libShown');
  if (shown) shown.textContent = list.length === S.albums.length ? '' : `${list.length.toLocaleString()} of ${S.albums.length.toLocaleString()}`;
  observeArt(grid);
  renderSelbar();
}

function renderSelbar() {
  const el = $('#selbar');
  if (!el) return;
  if (!S.sel.size) { el.innerHTML = ''; return; }
  const local = S.source === 'local';
  el.innerHTML = `<div class="selbar"><b>${plural(S.sel.size, 'album')} selected</b><div style="flex:1"></div>
    <button class="btn sm" data-act="play">${ic('play')}Play</button>
    ${local ? `<button class="btn sm" data-act="device">${ic('device')}Put on a device</button>` : ''}
    <button class="btn sm" data-act="playlist">${ic('playlist')}Create Plex playlist</button>
    ${local ? `<button class="btn sm" data-act="folderjpg">${ic('image')}Write folder.jpg</button>` : ''}
    <button class="btn sm ghost" data-act="clear">Clear</button></div>`;
  $$('[data-act]', el).forEach((b) => (b.onclick = () => selAction(b.dataset.act)));
}

/* The Artists page: round photos, or another look (CUSTOM.arView), or a list like the other library
   pages. The button beside the search opens arLookPanel, to change it with the page behind. */
const AR_VIEWS = [['grid', 'Round'], ['records', 'Records'], ['shelf', 'Shelf'], ['glass', 'Glass'], ['posters', 'Posters'], ['list', 'List']];
const AR = { hues: new Map(), out: new Map(), list: [], per: 0, tints: null, ro: null };
const arView = () => (CUSTOM.libView === 'list' ? 'list' : CUSTOM.arView);
const arKeys = () => (NARROW() ? ['arCols', 'arRows'] : ['arColsWide', 'arRowsWide']);
const arGridOwn = () => arKeys().some((k) => CUSTOM[k]); // the round photos in columns or rows of your own
const arPh = (id, icon = 'artist') => { const url = S.art.get(id); return url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${icon ? ic(icon) : ''}</div>`; };
// A cover's colour as --ah and --as (its hue and saturation), once it's known.
const arHue = (id) => { const h = AR.hues.get(id); return h ? `--ah:${h[0]};--as:${h[1]}%;` : ''; };
function viewArtists() {
  topbar({ icon: 'artist', parent: 'Library', title: 'Artists', search: true, actions: `<button class="iconbtn lib-view" id="tbArLook" title="Look and size" aria-label="Look and size">${ic('grid')}</button>` });
  $('#tbArLook').onclick = arLookPanel;
  if (needLibrary()) return;
  $('#tbSearch').oninput = debounce((e) => { S.q = e.target.value; arDraw(); }, 150);
  arDraw();
  // Sized again when the window (or the Fold) changes.
  AR.ro?.disconnect();
  AR.ro = new ResizeObserver(() => { if (S.route === 'artists' && $('#artistGrid')) arFit(); else AR.ro.disconnect(); });
  AR.ro.observe($('#main'));
}
function arDraw() {
  const by = new Map();
  for (const a of S.albums) {
    if (!by.has(a.artist)) by.set(a.artist, []);
    by.get(a.artist).push(a);
  }
  AR.list = matching([...by.entries()], S.q, (e) => e[0]).sort((a, b) => a[0].localeCompare(b[0]));
  const look = arView();
  view().innerHTML = `<div class="${['grid', 'list'].includes(look) ? 'albums' : `ar-look ar-${look}`}" id="artistGrid"></div>`;
  const grid = $('#artistGrid');
  AR.per = 0;
  if (!AR.list.length) { grid.innerHTML = '<div class="empty" style="grid-column:1/-1"><p>No artists match.</p></div>'; return; }
  if (look !== 'shelf') grid.innerHTML = AR.list.map(([name, als]) => arCard(look, name, als)).join('');
  arFit();
  grid.onclick = (e) => { const c = e.target.closest('[data-artist]'); if (c) arOpen(c); };
  grid.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.artist) arOpen(e.target); };
  grid.oncontextmenu = (e) => {
    const c = e.target.closest('[data-artist]');
    if (!c) return;
    e.preventDefault();
    const name = c.dataset.artist;
    const ids = S.albums.filter((a) => a.artist === name).sort((a, b) => (a.year || 0) - (b.year || 0)).map((a) => a.id);
    contextMenu(e.clientX, e.clientY, [
      { icon: 'play', label: 'Play', run: () => playAlbums(ids) },
      { icon: 'shuffle', label: 'Shuffle', run: () => playAlbums(ids, true) },
      '-',
      pinItem({ t: 'artist', id: name, name, sub: 'Artist' }),
      artItem('artist', { artist: name, id: ids[0] }),
      '-',
      { icon: 'artist', label: 'Open artist', run: () => go(`artist:${name}`) },
    ]);
  };
  if (look !== 'shelf') arWatch(grid);
}
function arCard(look, name, als, out = false) {
  const first = als.find((a) => a.has_art) || als[0];
  const id = esc(first.id);
  const n = plural(als.length, 'album');
  const more = als.length > 1 ? `<div class="a">${n}</div>` : '';
  const at = `data-artist="${esc(name)}" tabindex="0"`;
  if (look === 'records') {
    // Two more of their albums look out behind the first.
    const back = als.filter((a) => a !== first).slice(0, 2);
    return `<div class="ar-card" ${at}><div class="ar-sleeve" data-tint="${id}" style="${arHue(first.id)}">${back.map((a, i) => `<div class="ar-back b${i + 1}" data-art="${esc(a.id)}">${arPh(a.id, '')}</div>`).reverse().join('')}<div class="ar-disc"></div><div class="ar-pic" data-art="${id}">${arPh(first.id)}</div></div>
      <div class="t ellipsis">${esc(name)}</div>${more}</div>`;
  }
  if (look === 'shelf') return `<div class="ar-spine${out ? ' out' : ''}" ${at} role="button" aria-label="${esc(name)}" title="${esc(name)}" data-art="${id}" data-tint="${id}" style="--d:${(name.length * 7) % 4 * 6 + 4}px;${arHue(first.id)}"><div class="ar-pic">${arPh(first.id)}</div><div class="ar-name"><span class="ellipsis">${esc(name)}</span></div><div class="ar-cap"><div class="t ellipsis">${esc(name)}</div>${more}</div></div>`;
  if (look === 'glass') return `<div class="ar-card" ${at} data-art="${id}"><div class="ar-bg">${arPh(first.id, '')}</div><div class="ar-pic">${arPh(first.id)}</div><div class="t ellipsis">${esc(name)}</div><div class="a ellipsis">${als.length > 1 ? n : esc(first.genre || n)}</div></div>`;
  if (look === 'posters') {
    // The name as big as fits on two lines: by its longest word, and all of it.
    const long = Math.max(...name.split(/\s+/).map((w) => [...w].length));
    const paper = [...name].reduce((h, c) => (h * 31 + c.codePointAt(0)) % 997, 7) % 3 === 0;
    const size = Math.max(0.085, Math.min(0.2, 1 / (long * 0.86), 1.6 / ([...name].length * 0.68)));
    return `<div class="ar-card${paper ? ' paper' : ''}" ${at} data-art="${id}" data-tint="${id}" style="--fs:${size.toFixed(3)};${arHue(first.id)}"><div class="ar-pic">${arPh(first.id)}</div><div class="t">${esc(name)}</div><div class="a"><span class="ellipsis">${esc(first.genre || '')}</span><span>${als.length > 1 || !first.year ? n : first.year}</span></div></div>`;
  }
  return `<div class="album artist" ${at}><div class="cover" data-art="${id}">${arPh(first.id)}</div>
    <div class="t ellipsis">${esc(name)}</div><div class="a">${n}</div></div>`;
}
// A tap: their page. On the shelf, a spine comes out first (and the one that was out goes back).
function arOpen(c) {
  if (c.classList.contains('ar-spine') && !c.classList.contains('out')) {
    const row = c.parentElement;
    $('.out', row)?.classList.remove('out');
    c.classList.add('out');
    AR.out.set($('[data-artist]', row).dataset.artist, c.dataset.artist);
    return;
  }
  go(`artist:${c.dataset.artist}`);
}
// The covers near the screen are fetched, and their colours read.
function arWatch(grid) {
  observeArt(grid);
  AR.tints?.disconnect();
  AR.tints = new IntersectionObserver((entries) => {
    for (const en of entries) {
      if (!en.isIntersecting) continue;
      AR.tints.unobserve(en.target);
      const id = en.target.dataset.tint;
      const use = (f) => {
        if (!f || f.failed) return;
        const [h, s] = f.auto[1] < 16 && f.more[0] ? f.more[0] : f.auto; // (nearly grey: the cover's main colour)
        AR.hues.set(id, [h, s]);
        $$(`[data-tint="${CSS.escape(id)}"]`).forEach((el) => { el.style.setProperty('--ah', h); el.style.setProperty('--as', `${s}%`); });
      };
      wantArt(id).then((url) => { if (url) use(npFound(url, use)); });
    }
  }, { root: $('#main'), rootMargin: '500px' });
  $$('[data-tint]', grid).forEach((el) => { if (!AR.hues.has(el.dataset.tint)) AR.tints.observe(el); });
}
// How many go across, and how big they are: from the size, or the columns and rows picked.
function arFit() {
  const grid = $('#artistGrid');
  const look = arView();
  if (!grid || !AR.list.length) return;
  const narrow = NARROW();
  const main = $('#main'), css = getComputedStyle(main);
  const w = grid.clientWidth;
  const h = main.clientHeight - parseFloat(css.paddingTop) - parseFloat(css.paddingBottom) - parseFloat(getComputedStyle(view()).paddingTop);
  const size = CUSTOM.arSize / 100;
  const covers = { s: 0.78, m: 1, l: 1.35 }[CUSTOM.covers];
  const set = (o) => { for (const [k, v] of Object.entries(o)) grid.style.setProperty(k, v); };
  if (look === 'list') return;
  if (look === 'shelf') {
    const high = Math.round(Math.min(w * 0.7, (narrow ? 184 : 190) * covers * size));
    const spine = Math.max(26, Math.round(43 * Math.sqrt(covers * size)));
    const per = Math.max(2, 1 + Math.floor((w - high - 12) / (spine + 2)));
    set({ '--h': `${high}px`, '--sp': `${((w - high - 10) / (per - 1) - 2).toFixed(2)}px`, '--k': Math.min(1.35, Math.max(0.72, high / 184)).toFixed(2) });
    if (per === AR.per) return;
    AR.per = per;
    let html = '';
    for (let i = 0, row = 0; i < AR.list.length; i += per, row++) {
      const part = AR.list.slice(i, i + per);
      const was = part.findIndex(([n]) => n === AR.out.get(part[0][0]));
      const out = was >= 0 ? was : (row * 5 + 3) % part.length; // (one of each row is out from the start)
      html += `<div class="ar-row">${part.map(([n, als], j) => arCard('shelf', n, als, j === out)).join('')}</div>`;
    }
    grid.innerHTML = html;
    arWatch(grid);
    return;
  }
  if (look !== 'grid') {
    const gap = narrow ? 14 : look === 'records' ? 20 : 16;
    const least = { records: narrow ? 108 : 132, glass: 150, posters: 152 }[look] * covers * size;
    const cols = Math.max(1, Math.floor((w + gap) / (least + gap)));
    const cell = (w - gap * (cols - 1)) / cols;
    grid.classList.toggle('small', cell < 130); // (a small poster: a smaller name, and no genre)
    set({ '--pad': `${Math.min(12, Math.max(6, cell * 0.08)).toFixed(1)}px`, '--small': cell < 130 ? 0.84 : 1 });
    set({ 'grid-template-columns': `repeat(${cols}, minmax(0, 1fr))`, gap: look === 'records' ? `${narrow ? 28 : 34}px ${gap}px` : `${gap}px`, '--cw': `${cell.toFixed(1)}px` });
    return;
  }
  const [cols, rows] = arKeys().map((k) => CUSTOM[k]);
  grid.classList.toggle('ar-own', !!(cols || rows));
  grid.style.cssText = '';
  if (!cols && !rows) {
    const least = (narrow ? { s: 100, m: 140, l: 200 } : { s: 136, m: 176, l: 240 })[CUSTOM.covers];
    if (size !== 1) set({ 'grid-template-columns': `repeat(auto-fill, minmax(min(100%, ${Math.round(least * size)}px), 1fr))` });
    return;
  }
  const [gx, gy] = narrow ? [14, 18] : [22, 24];
  const words = narrow ? 48 : 50; // the name and how many albums
  const pic = rows ? Math.max(36, (h - gy * (rows - 1)) / rows - words) : 0;
  const n = cols || Math.max(1, Math.min(narrow ? 8 : 12, Math.floor((w + gx) / (pic + gx))));
  const cell = (w - gx * (n - 1)) / n;
  set({ 'grid-template-columns': `repeat(${n}, minmax(0, 1fr))`, gap: `${gy}px ${gx}px`, '--pic': `${Math.floor(rows ? Math.min(cell, pic) : cell)}px`, 'grid-auto-rows': rows ? `${Math.floor(pic + words)}px` : 'auto' });
}
// After a change of look: the page as it is now, from the same place.
function arRefresh() {
  if (S.route !== 'artists' || !$('#artistGrid')) return;
  const at = $('#main').scrollTop;
  arDraw();
  $('#main').scrollTop = at;
}

/* The look and size of the Artists page: here with the page behind, and in Customize › Library. */
function arLookHtml(row) {
  const v = arView();
  const seg = (key, opts, now) => `<div class="seg" role="group">${opts.map(([k, l]) => `<button class="${now === k ? 'on' : ''}" data-ar="${key}:${k}" aria-pressed="${now === k}">${l}</button>`).join('')}</div>`;
  const some = (key) => seg(key, [[0, 'Auto'], ...Array.from({ length: AR_MAX[key] }, (_, i) => [i + 1, i + 1])], CUSTOM[key]);
  const [cols, rows] = arKeys();
  const own = v === 'grid' && arGridOwn();
  return `${row('Look', seg('view', AR_VIEWS, v))}
    ${v === 'list' ? '' : row('Size', `<div class="cu-range"><input type="range" data-ar-size min="${AR_SIZE.min}" max="${AR_SIZE.max}" step="5" value="${CUSTOM.arSize}" aria-label="Size of the artists"><output>${own ? 'Auto' : `${CUSTOM.arSize}%`}</output></div>${own ? '<div class="hint">Your columns and rows set the size now. Move this to size them freely again.</div>' : ''}`)}
    ${v === 'grid' ? row('Columns', some(cols)) + row('Rows on the screen', `${some(rows)}<div class="hint">${NARROW() ? 'For a small screen or window. A wider one, such as an open Fold, has its own.' : 'For a wide screen or window. A small one, such as a closed Fold, has its own.'}</div>`) : ''}`;
}
// Its buttons and slider, in either place. `after` draws them again.
function arLookBind(el, after) {
  el.addEventListener('click', (e) => {
    const b = e.target.closest('[data-ar]');
    if (!b) return;
    const [key, val] = b.dataset.ar.split(':');
    setCustom((x) => {
      if (key !== 'view') { x[key] = +val; return; }
      x.libView = val === 'list' ? 'list' : 'covers';
      if (val !== 'list') x.arView = val;
    }, `[data-ar="${b.dataset.ar}"]`);
    after?.(`[data-ar="${b.dataset.ar}"]`);
  });
  // The size shows while it's dragged, and is kept when let go.
  const size = (x, v) => { x.arSize = v; if (x.arView === 'grid') for (const k of arKeys()) x[k] = 0; };
  el.addEventListener('input', (e) => {
    if (!e.target.matches('[data-ar-size]')) return;
    size(CUSTOM, +e.target.value);
    e.target.nextElementSibling.textContent = `${e.target.value}%`;
    if (S.route === 'artists') arFit();
  });
  el.addEventListener('change', (e) => {
    if (!e.target.matches('[data-ar-size]')) return;
    setCustom((x) => size(x, +e.target.value), '[data-ar-size]');
    after?.('[data-ar-size]');
  });
}
function arLookPanel() {
  const draw = () => `${arLookHtml((k, body) => `<div class="pl-look-row"><span class="k">${k}</span>${body}</div>`)}<p class="hint">It's also in Customize › Library.</p>`;
  const m = modal('Artists', draw(), '<button class="btn primary" data-close>Done</button>');
  m.classList.add('np-colpanel');
  S.modal[0].classList.add('clear'); // no dark scrim: the page shows behind
  const body = $('.modal-body', m);
  arLookBind(body, (focus) => { body.innerHTML = draw(); $(focus, body)?.focus(); });
}

/* An artist's page, as streaming apps lay them out: their photo big, on a backdrop in its colour,
   their name, Shuffle and Play, their biography, their five top songs, and their albums below,
   newest first. What Plex knows about them (plex_artist: photo, biography, genres, top songs)
   fills in when it arrives; until then, or without it, the newest album's cover stands in. */
const ARTISTS = new Map(); // name -> what Plex said about them, this session
function viewArtist(name) {
  topbar({ icon: 'artist', parent: 'Artists', title: name, actions: `${S.source === 'local' ? `<button class="btn desktop-only" id="arDev">${ic('device')}Put on a device</button>` : ''}${arTopActions(false)}${S.settings?.plex?.section_key ? `<button class="iconbtn tb-round" id="tbArt" title="Change photo" aria-label="Change photo">${ic('image')}</button>` : ''}` });
  bindArTop();
  if ($('#arDev')) $('#arDev').onclick = () => chooseDevice(`Put ${name} on a device`, `All of ${name}'s albums will be added to the device's sync list.`, (cfg) => {
    cfg.selection.artists = [...new Set([...(cfg.selection.artists || []), name])];
  });
  if (needLibrary()) return;
  const albums = () => S.albums.filter((a) => a.artist === name).sort((a, b) => (b.year || 0) - (a.year || 0) || a.album.localeCompare(b.album));
  const list = albums();
  const years = list.map((a) => a.year).filter(Boolean);
  const span = years.length ? (Math.min(...years) === Math.max(...years) ? `${years[0]}` : `${Math.min(...years)}–${Math.max(...years)}`) : '';
  const songs = list.reduce((n, a) => n + (a.tracks || 0), 0);
  const genre = (() => { const c = new Map(); list.forEach((a) => a.genre && c.set(a.genre, (c.get(a.genre) || 0) + 1)); return [...c].sort((a, b) => b[1] - a[1])[0]?.[0] || ''; })();
  const meta = (g, n) => [g, plural(list.length, 'album'), n ? plural(n, 'song') : '', span].filter(Boolean).map(esc).join(' · ');
  const cover = list.find((a) => a.has_art) || list[0];
  if ($('#tbArt')) $('#tbArt').onclick = () => artPicker('artist', { artist: name, id: cover?.id || '' });
  view().innerHTML = `
    <div class="ar-bg" aria-hidden="true"></div>
    <section class="ar-hero">
      <div class="ar-art" id="arArt">${ic('artist')}</div>
      <div class="ar-info">
        <h1 class="ar-name">${esc(name)}</h1>
        <div class="ar-meta" id="arMeta">${meta(genre, songs)}</div>
        <div class="ar-btns">
          <button class="ar-shuf" id="arShuf" title="Shuffle" aria-label="Shuffle ${esc(name)}">${ic('shuffle')}</button>
          <button class="ar-play" id="arPlay" aria-label="Play ${esc(name)}">${ic('play')}Play</button>
          <button class="ar-shuf ar-fav" id="arFav"></button>
          <button class="ar-shuf ar-pin" id="arPin"></button>
        </div>
        <div class="ar-bio" id="arBio" hidden><p></p><button class="ar-morebtn" id="arMore">More</button></div>
      </div>
    </section>
    <section class="ar-top" id="arTop">
      <h2 class="ar-h" id="arTopH">Top songs</h2>
      <div class="ar-songs" id="arSongs">${'<div class="ar-song wait"><span class="n"></span><span class="ar-sart"></span><span class="ar-st"><b></b><small></small></span></div>'.repeat(5)}</div>
    </section>
    <h2 class="ar-h">Albums</h2>
    <div id="selbar"></div>
    <div class="albums" id="albumGrid"></div>`;
  $('#arSongs').style.cssText = plGlassVars(); // its glass panel's colour (CUSTOM.songsGlass)
  // The top bar floats over the photo, and turns solid (with the artist's name) once the big name
  // has scrolled under it.
  S.onScroll = () => {
    const n = $('.ar-name');
    if (n) document.body.classList.toggle('ar-solid', n.getBoundingClientRect().bottom < $('#topbar').getBoundingClientRect().bottom);
  };
  document.body.classList.add('ar-on');
  document.body.classList.remove('ar-solid');
  // Play: the albums oldest first, as they came out. Shuffle: all their songs.
  const ids = () => albums().reverse().map((a) => a.id);
  $('#arPlay').onclick = () => playAlbums(ids(), false);
  $('#arShuf').onclick = () => playAlbums(ids(), true);
  favButton($('#arFav'), 'ar', name, name);
  pinButton($('#arPin'), { t: 'artist', id: name, name, sub: 'Artist' });
  S.gridSource = albums;
  bindAlbumCards($('#albumGrid'));
  renderGrid();

  const here = () => S.route === `artist:${name}` && $('#arSongs');
  // The picture, and the backdrop in its colour.
  const showArt = (url) => {
    const box = $('#arArt');
    if (!box || !url) return;
    box.innerHTML = `<img src="${esc(url)}" alt="">`;
    const tint = (f) => {
      if (!f || f.failed) return;
      const [h, s] = f.auto;
      document.documentElement.style.setProperty('--ar-h', String(h));
      document.documentElement.style.setProperty('--ar-s', `${Math.min(s, 55)}%`);
    };
    const f = npFound(url, (found) => { if (here()) tint(found); });
    if (f) tint(f);
  };
  document.documentElement.style.setProperty('--ar-s', '0%');
  if (cover) wantArt(cover.id).then((u) => { if (here() && !ARTISTS.get(name)?.photo_url) showArt(u); });

  const fill = (a) => {
    if (!here()) return;
    if (a.failed) { $('#arTop').hidden = true; return; }
    if (a.photo_url) showArt(a.photo_url);
    if (a.genres?.length || a.songs) $('#arMeta').innerHTML = meta(a.genres?.slice(0, 2).join(', ') || genre, a.songs || songs);
    if (a.summary) {
      const bio = $('#arBio');
      bio.hidden = false;
      $('p', bio).textContent = a.summary;
      // "More" only when it doesn't all fit.
      requestAnimationFrame(() => { const p = $('p', bio); $('#arMore').hidden = p.scrollHeight <= p.clientHeight + 2; });
      $('#arMore').onclick = () => { const open = bio.classList.toggle('open'); $('#arMore').textContent = open ? 'Less' : 'More'; };
    }
    if (!a.top?.length) { $('#arTop').hidden = true; return; }
    $('#arTopH').textContent = a.top_by === 'popular' ? 'Top songs' : a.top_by === 'played' ? 'Your top songs' : 'Songs';
    const box = $('#arSongs');
    box.innerHTML = a.top.map((t, i) => `<div class="ar-song" data-i="${i}" data-key="${esc(t.key)}" tabindex="0" title="Play">
      <span class="n">${i + 1}</span><span class="ar-sart"${bgArt(t.art_url)}>${t.art_url ? '' : ic('tracks')}</span>
      <span class="ar-st"><b>${esc(t.title)}</b><small>${esc([t.album, t.artist && t.artist !== name ? t.artist : ''].filter(Boolean).join(' · '))}</small></span>
      <span class="d">${fmtDur(t.duration)}</span>
      <button class="iconbtn ar-dots" data-more="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`).join('');
    const menu = (i, x, y) => {
      const t = a.top[i];
      const album = albumIdOf(t);
      contextMenu(x, y, [
        { icon: 'play', label: 'Play', run: () => playTracks(a.top, i, false) },
        { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
        { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
        ...likeItem(t),
        ...dlSongItem(t),
        ...shareItem(t),
        ...(album ? ['-', { icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
      ]);
    };
    box.onclick = (e) => {
      const more = e.target.closest('[data-more]');
      if (more) { const r = more.getBoundingClientRect(); menu(+more.dataset.more, r.left - 160, r.bottom + 4); return; }
      const row = e.target.closest('.ar-song[data-i]');
      if (row) playTracks(a.top, +row.dataset.i, false); // the top songs, from this one
    };
    box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.i) playTracks(a.top, +e.target.dataset.i, false); };
    songDrag(box, '.ar-song[data-i]', (row) => enqueue([{ ...a.top[+row.dataset.i] }], true), (row) => { const r = row.getBoundingClientRect(); menu(+row.dataset.i, r.left + 40, r.bottom - 6); });
    box.oncontextmenu = (e) => { const row = e.target.closest('.ar-song[data-i]'); if (!row) return; e.preventDefault(); menu(+row.dataset.i, e.clientX, e.clientY); };
    markPlaying();
  };
  const known = ARTISTS.get(name);
  if (known) { fill(known); return; }
  invoke('plex_artist', { name, albumId: cover?.id || null })
    .then((a) => { ARTISTS.set(name, a); fill(a); })
    .catch(() => fill({ failed: true })); // asked again next time (Plex may just be out of reach)
}

async function selAction(act, ids = [...S.sel]) {
  if (act === 'clear') { S.sel.clear(); renderGrid(); return; }
  if (act === 'play') { playAlbums(ids); return; }
  if (act === 'folderjpg') {
    const r = await runJob('folderart', () => call('write_folder_art', { ids, overwrite: true })).catch(() => null);
    if (r) toast(`folder.jpg written for ${plural(r.written, 'album')}${r.no_art ? `; ${r.no_art} had no cover` : ''}.`, 'ok');
    ids.forEach((i) => S.art.delete(i));
    return;
  }
  if (act === 'playlist') {
    const m = modal('New Plex playlist', `<p class="muted">A Plex playlist with ${plural(ids.length, 'album')}, in the order you picked them.</p>
      <input type="text" id="plName" placeholder="Playlist name" style="width:100%">`,
    '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="plGo">Create playlist</button>');
    $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
    $('#plName').focus();
    $('#plGo').onclick = async () => {
      const title = $('#plName').value.trim();
      if (!title) return;
      $('#plGo').disabled = true;
      try {
        const n = await call('plex_create_playlist', { title, ids });
        toast(`Created "${title}" with ${plural(n, 'track')}.`, 'ok');
        closeModal();
        await loadPlaylists();
        renderNav();
      } catch { $('#plGo').disabled = false; }
    };
    return;
  }
  if (act === 'device') {
    chooseDevice('Put on a device', `${plural(ids.length, 'album')} will be added to the device's sync list.`, (cfg) => {
      cfg.selection.albums = [...new Set([...(cfg.selection.albums || []), ...ids])];
    });
  }
}

/* Pick a device, apply a change to its selection, save. */
async function chooseDevice(title, text, apply) {
  await loadDevices();
  if (!S.devices.length) { toast('Plug in a device or add an export folder first.', 'warn'); return; }
  const m = modal(title, `<p class="muted" style="margin-top:0">${esc(text)}</p>
    <div class="list">${S.devices.map((d, i) => `<div class="li" data-i="${i}">${ic(d.folder_target ? 'folder' : 'device')}<b style="flex:1">${esc(deviceConfig(d).name)}</b><span class="dim small">${esc(d.root)}</span></div>`).join('')}</div>`);
  $$('.li', m).forEach((li) => (li.onclick = async () => {
    const d = S.devices[+li.dataset.i];
    const cfg = deviceConfig(d);
    cfg.selection.all = false;
    apply(cfg);
    await call('save_device', { key: d.key, config: cfg });
    closeModal();
    toast(`Added to ${cfg.name}. Open it under Devices to sync.`, 'ok');
  }));
}

