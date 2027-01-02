'use strict';
/* Plexora's page, part 9 of 16 (index.html loads them in order): the Tracks page. */
/* =====================================================================
   TRACKS: every song, with search, sorting, filters and an A–Z index
   =====================================================================
   One list of every song: its cover, title, artist and rating (shown, not changed: ratings are
   set in the full-screen player), length and ⋮. Sorted by title, artist, album, plays or rating
   (the same one again: the other way round); filtered to lossless, rated or never-played songs;
   searched by title, artist and album. Sorted by a name, it's in letter sections with an A–Z index
   down the right edge to jump with. Only the rows on screen are drawn (a big library has tens of
   thousands). Shuffle and Play play the list as it is, filtered and sorted.
   Recently added, Most played and Top rated (See all on Home, and the Library page's Recently added)
   are the same page with only their songs, in their own order (TR_SETS): no sorting or filters, and
   a tap plays the list from that song on. */
const TR_ROW = 64;
const TR_HEAD = 34;
const TR_SORTS = [['title', 'Title'], ['artist', 'Artist'], ['album', 'Album'], ['plays', 'Plays'], ['rating', 'Rating']];
const TR_FILTERS = [['lossless', 'Lossless'], ['rated', 'Rated'], ['unplayed', 'Never played']];
const TR_LOSSLESS = ['flac', 'alac', 'wav', 'aiff', 'pcm', 'ape', 'wavpack'];
const TR_LETTERS = '#ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('');
const TR_WORDS = { title: ['A to Z', 'Z to A'], artist: ['by artist, A to Z', 'by artist, Z to A'], album: ['by album, A to Z', 'by album, Z to A'], plays: ['most played first', 'least played first'], rating: ['best rated first', 'lowest rated first'] };
const TR = { list: [], layout: null, set: '', q: '' }; // set: which of TR_SETS shows ('': every song); q: what's searched for in it
const TR_SETS = {
  recent: { icon: 'clock', name: 'Recently added', words: 'newest first', none: 'Songs you add to your library show here.', list: () => recentSongs(1000) },
  most: { icon: 'tracks', name: 'Most played', words: 'most played first', none: 'Songs you play show here.', list: () => HS_DATA.most(Infinity) || [] },
  rated: { icon: 'star', name: 'Top rated', words: 'best rated first', none: 'Songs you rate show here.', list: () => HS_DATA.rated(Infinity) || [] },
};
// A library song's Plex key and rating, once they've been fetched (null until then, or when the
// song isn't in Plex). For the library folder's songs: Plex's carry their own.
const libRating = (t) => S.ratings?.get(pathKey(t.path)) || null;
// A song's Plex key and rating (0 to 10), wherever they come from.
function trRated(t) {
  if (t.key) return { key: t.key, r: ratingOf({ key: t.key, rating: t.rating }) };
  const e = libRating(t);
  return e ? { key: e.key, r: ratingOf(e) } : { key: '', r: 0 };
}
// The letter a name is filed under: # for numbers and symbols.
function trLetter(s) {
  const c = (s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').trim().charAt(0).toUpperCase();
  return c >= 'A' && c <= 'Z' ? c : '#';
}
const trCmp = (a, b) => String(a || '').localeCompare(String(b || ''), undefined, { numeric: true, sensitivity: 'base' });

async function viewTracks(arg = '', set = '') {
  const def = TR_SETS[set];
  const name = def?.name || 'Tracks';
  const tb = topbar({ icon: def?.icon || 'tracks', parent: 'Library', title: name });
  if (def) tb.classList.add('top-level'); // (its name is on the page, as Tracks' is)
  if (TR.set !== set) TR.q = '';
  TR.set = set;
  const route = S.route;
  if (needLibrary()) return;
  if (!S.tracks) view().innerHTML = '<div class="spinner"></div>';
  await libSongs();
  if (S.route !== route) return;
  if (!S.tracks) {
    emptyState('plex', songsAway(SONGS.why), 'Your songs show up here once your server answers.', 'Try again', () => go(route, false));
    $('.empty', view()).id = 'trNone';
    return;
  }
  if (!TR_SORTS.some(([k]) => k === S.tsort.key)) S.tsort = { key: 'title', dir: 1 };
  if (!S.tfilter) S.tfilter = new Set();
  view().innerHTML = `<div class="tr-page" id="trPage">
    <div class="tr-top">
      <button class="iconbtn tr-back" id="trBack" title="Back" aria-label="Back">${ic('back')}</button>
      <div class="tr-name"><h1>${name}</h1><p id="trCount"></p></div>
      <button class="tr-round" id="trShuf" title="Shuffle" aria-label="Shuffle these songs">${ic('shuffle')}</button>
      <button class="tr-round" id="trPlay" title="Play" aria-label="Play these songs">${ic('play')}</button>
    </div>
    <label class="tr-search">${ic('search')}<input type="search" id="trQ" placeholder="Search songs, artists and albums" aria-label="Search songs" value="${esc(def ? TR.q : S.q)}" autocomplete="off"></label>
    ${def ? '<div class="tr-gap"></div>' : '<div class="tr-chips" id="trChips"></div>'}
    <p class="muted pl-note" id="trNote" role="status" hidden></p>
    <div class="tr-list" id="trList"></div>
    <nav class="tr-index" id="trIndex" aria-label="Jump to a letter" hidden></nav>
  </div>`;
  $('#trBack').onclick = () => (R.idx > 0 ? back() : go('library'));
  $('#trShuf').onclick = () => trPlay(true);
  $('#trPlay').onclick = () => trPlay(false);
  $('#trQ').oninput = debounce((e) => { if (def) TR.q = e.target.value; else S.q = e.target.value; drawTracks(); }, 150);
  if (!def) $('#trChips').onclick = (e) => {
    const s = e.target.closest('[data-tsort]');
    const f = e.target.closest('[data-tfilter]');
    if (s) {
      const k = s.dataset.tsort;
      S.tsort = { key: k, dir: S.tsort.key === k ? -S.tsort.dir : 1 };
    } else if (f) {
      const k = f.dataset.tfilter;
      if (S.tfilter.has(k)) S.tfilter.delete(k); else S.tfilter.add(k);
    } else return;
    drawTracks();
    trToList();
  };
  trBindList();
  trBindIndex();
  drawTracks();
  // The library folder's songs: their ratings come from Plex, and fill in when they arrive.
  // (Their Plex keys too, which playing one of the lists needs.)
  if ((def || starsOn()) && S.tracks.some((t) => !t.key)) loadRatings().then((got) => { if (got && S.route === route) drawTracks(true); });
}

// The songs shown: searched, filtered and sorted.
function trList() {
  if (TR.set) {
    const all = TR_SETS[TR.set].list();
    TR.all = all.length;
    return matching(all, TR.q, songNames);
  }
  TR.all = S.tracks.length;
  const f = S.tfilter;
  const list = matching(S.tracks, S.q, songNames).filter((t) => (!f.has('lossless') || TR_LOSSLESS.includes((t.codec || '').toLowerCase()))
    && (!f.has('rated') || trRated(t).r > 0)
    && (!f.has('unplayed') || !t.plays));
  const { key, dir } = S.tsort;
  const byTitle = (a, b) => trCmp(a.title, b.title) || trCmp(a.artist, b.artist);
  const inAlbum = (a, b) => (a.disc || 0) - (b.disc || 0) || (a.track || 0) - (b.track || 0) || byTitle(a, b);
  const sorts = {
    title: (a, b) => byTitle(a, b) * dir,
    artist: (a, b) => trCmp(a.artist, b.artist) * dir || trCmp(a.album, b.album) || inAlbum(a, b),
    album: (a, b) => trCmp(a.album, b.album) * dir || inAlbum(a, b),
    plays: (a, b) => ((b.plays || 0) - (a.plays || 0)) * dir || byTitle(a, b),
    rating: (a, b) => (trRated(b).r - trRated(a).r) * dir || byTitle(a, b),
  };
  return list.sort(sorts[key] || sorts.title);
}
// Where each row (and, sorted by a name, each letter's heading) goes.
function trLayout(list) {
  const named = !TR.set && ['title', 'artist', 'album'].includes(S.tsort.key);
  const items = [];
  const tops = [];
  const heads = new Map(); // letter -> its heading's item
  let y = 0;
  let last = null;
  list.forEach((t, i) => {
    if (named) {
      const L = trLetter(t[S.tsort.key]);
      if (L !== last) {
        last = L;
        heads.set(L, items.length);
        items.push({ head: L });
        tops.push(y);
        y += TR_HEAD;
      }
    }
    items.push({ i });
    tops.push(y);
    y += TR_ROW;
  });
  return { items, tops, height: y, heads, named };
}
function drawTracks(keepScroll = false) {
  const box = $('#trList');
  if (!box) return;
  const list = trList();
  const L = trLayout(list);
  TR.list = list;
  TR.layout = L;
  const n = list.length;
  const all = TR.all;
  const def = TR_SETS[TR.set];
  $('#trCount').textContent = `${n === all ? plural(n, 'song') : `${n.toLocaleString()} of ${plural(all, 'song')}`} · ${def?.words || TR_WORDS[S.tsort.key][S.tsort.dir > 0 ? 0 : 1]}`;
  $('#trNote').textContent = songsNote();
  $('#trNote').hidden = !songsNote();
  // Sort (the one in use lit), then the filters.
  if (!def) $('#trChips').innerHTML = `<div class="tr-sort" role="group" aria-label="Sort by">${TR_SORTS.map(([k, l]) => `<button data-tsort="${k}" class="${S.tsort.key === k ? 'on' : ''}" aria-pressed="${S.tsort.key === k}">${l}</button>`).join('')}</div>
    <span class="tr-sep" aria-hidden="true"></span>
    ${TR_FILTERS.map(([k, l]) => `<button class="tr-chip ${S.tfilter.has(k) ? 'on' : ''}" data-tfilter="${k}" aria-pressed="${S.tfilter.has(k)}">${l}</button>`).join('')}`;
  $('#trPage').classList.toggle('indexed', L.named && n > 0);
  const idx = $('#trIndex');
  idx.hidden = !L.named || !n;
  idx.innerHTML = L.named ? TR_LETTERS.map((c) => `<button data-letter="${c}" class="${L.heads.has(c) ? '' : 'off'}" tabindex="-1" aria-label="${c === '#' ? 'Numbers and symbols' : c}">${c}</button>`).join('') : '';
  box.style.height = n ? `${L.height}px` : '';
  box.innerHTML = n ? '' : `<div class="empty"><p>${def && !all ? def.none : 'No songs match.'}</p></div>`;
  TR.letter = '';
  let queued = false;
  S.onScroll = () => { if (!queued) { queued = true; requestAnimationFrame(() => { queued = false; trPaint(); }); } };
  trPaint();
}
// The rows on screen (and a few either side), with their covers as they come.
function trPaint() {
  const box = $('#trList');
  const L = TR.layout;
  if (!box || !L || !L.items.length) return;
  const main = $('#main');
  const offset = box.getBoundingClientRect().top - main.getBoundingClientRect().top + main.scrollTop;
  const top = main.scrollTop - offset;
  const bottom = top + main.clientHeight;
  // The first item at or above the top of the screen (binary search: the items are in order).
  let lo = 0;
  let hi = L.tops.length - 1;
  while (lo < hi) { const mid = (lo + hi + 1) >> 1; if (L.tops[mid] <= top) lo = mid; else hi = mid - 1; }
  const start = Math.max(0, lo - 6);
  let end = lo;
  while (end < L.items.length && L.tops[end] < bottom) end++;
  end = Math.min(L.items.length, end + 6);
  const stars = starsOn();
  const cur = curTrack();
  let h = '';
  for (let k = start; k < end; k++) {
    const it = L.items[k];
    if (it.head) { h += `<div class="tr-head" style="top:${L.tops[k]}px">${it.head}</div>`; continue; }
    const t = TR.list[it.i];
    const playing = !!cur && (t.key ? cur.key === t.key : pathKey(cur.local_path) === pathKey(t.path));
    const rt = stars ? trRated(t) : null;
    const art = S.art.get(t.album_id);
    h += `<div class="tr-row ${playing ? 'playing' : ''}" data-i="${it.i}" data-path="${esc(pathKey(t.path))}"${t.key ? ` data-key="${esc(t.key)}"` : ''} style="top:${L.tops[k]}px">
      <span class="tr-art" data-tart="${esc(t.album_id)}"${art ? bgArt(art) : ''}>${art ? '' : ic('tracks')}</span>
      <span class="tr-t"><b>${esc(t.title)}</b><small><span>${esc(t.artist)}</span>${rt?.key && rt.r ? starsHtml(rt.key, rt.r, true) : ''}</small></span>
      <span class="tr-d">${fmtDur(t.duration)}</span>
      <button class="iconbtn tr-more" data-more="${it.i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`;
  }
  box.innerHTML = h;
  // Covers not loaded yet.
  for (const el of $$('.tr-art:not([style])', box)) {
    const id = el.dataset.tart;
    if (S.art.has(id)) continue;
    wantArt(id).then((u) => {
      if (!u) return;
      for (const a of $$(`.tr-art[data-tart="${CSS.escape(id)}"]`, box)) { a.style.backgroundImage = `url('${u.replace(/'/g, '%27')}')`; a.innerHTML = ''; }
    });
  }
  // The letter of the section at the top, lit in the index.
  if (L.named) {
    let k = lo;
    while (k > 0 && !L.items[k].head) k--;
    const c = L.items[k]?.head;
    if (c && c !== TR.letter) { TR.letter = c; $$('#trIndex button').forEach((b) => b.classList.toggle('on', b.dataset.letter === c)); }
  }
}
// Back to the top of the list (a new sort or filter).
function trToList() {
  const main = $('#main');
  const box = $('#trList');
  if (!main || !box) return;
  const offset = box.getBoundingClientRect().top - main.getBoundingClientRect().top + main.scrollTop;
  if (main.scrollTop > offset - 160) main.scrollTop = Math.max(0, offset - 160);
}
// A tap plays the song (its album, from there; in Recently added and the like, the list from there); ⋮, a right-click or a long-press opens its menu.
function trBindList() {
  const box = $('#trList');
  box.onclick = (e) => {
    const more = e.target.closest('[data-more]');
    if (more) { trMenu(+more.dataset.more, more); return; }
    const r = e.target.closest('.tr-row');
    if (!r) return;
    trPlayAt(+r.dataset.i);
  };
  box.oncontextmenu = (e) => {
    const r = e.target.closest('.tr-row');
    if (!r) return;
    e.preventDefault();
    trMenu(+r.dataset.i, null, e.clientX, e.clientY, r);
  };
}
function trPlayAt(i) {
  const t = TR.list[i];
  if (!t) return;
  if (!TR.set) { playFound(t); return; }
  const from = i < 200 ? 0 : i; // (hsPlaySongs takes the first 200)
  hsPlaySongs(trKeyed(TR.list.slice(from, from + 200)), i - from);
}
// Songs with their Plex keys (the library folder's have them once their ratings have come).
const trKeyed = (list) => list.map((t) => (t.key ? t : { ...t, key: libRating(t)?.key || '' }));
function trMenu(i, anchor, x, y, row) {
  const t = TR.list[i];
  if (!t) return;
  const a = S.albumById.get(t.album_id);
  row?.classList.add('ctx');
  const items = [
    { icon: 'play', label: 'Play', run: () => trPlayAt(i) },
    { icon: 'next', label: 'Play next', run: () => playAlbum(t.album_id, 'next', { onlyPath: t.path }) },
    { icon: 'queue', label: 'Add to queue', run: () => playAlbum(t.album_id, 'queue', { onlyPath: t.path }) },
    ...likeItem(t),
    ...dlSongItem({ ...t, key: t.key || libRating(t)?.key || '' }),
    ...shareItem(t),
    '-',
    ...(isPlexId(t.album_id) ? [] : [
      { icon: 'edit', label: 'Edit album tags', run: () => editAlbum(t.album_id) },
      { icon: 'globe', label: 'Find album on MusicBrainz', run: () => editAlbum(t.album_id, { mb: true }) },
      '-',
      { icon: 'device', label: 'Put album on a device…', run: () => selAction('device', [t.album_id]) },
    ]),
    { icon: 'playlist', label: 'New Plex playlist from album…', run: () => selAction('playlist', [t.album_id]) },
    '-',
    { icon: 'album', label: 'Go to album', run: () => openAlbum(t.album_id) },
    { icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a ? a.artist : t.artist}`) },
    ...(isPlexId(t.album_id) || !a ? [] : [{ icon: 'folder', label: 'Open folder', run: () => invoke('open_path', { path: a.dir }) }]),
  ];
  if (anchor) npMenuAt(anchor, items);
  else contextMenu(x, y, items, () => row?.classList.remove('ctx'));
}
// Shuffle and Play: the songs shown, as they're sorted (the first 200: a queue that long is plenty).
async function trPlay(shuffle) {
  const list = TR.list;
  if (!list.length) return;
  const keyed = (TR.set ? trKeyed(list) : list).filter((t) => t.key);
  if (!keyed.length) { // the library folder's songs: from the first song's album
    const t = shuffle ? list[Math.floor(Math.random() * list.length)] : list[0];
    playAlbum(t.album_id, 'play', { startPath: t.path });
    return;
  }
  let pick = keyed.slice();
  if (shuffle) for (let i = pick.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [pick[i], pick[j]] = [pick[j], pick[i]]; }
  pick = pick.slice(0, 200);
  let tracks;
  try { tracks = await call('plex_tracks', { keys: pick.map((t) => t.key) }); } catch { return; }
  playTracks(tracks, 0, shuffle);
}
// The A–Z index: touch a letter (or slide along them) to jump to its section; a letter with no
// songs jumps to the nearest one that has some.
function trBindIndex() {
  const idx = $('#trIndex');
  const jump = (y) => {
    const L = TR.layout;
    if (!L?.named) return;
    const r = idx.getBoundingClientRect();
    const n = TR_LETTERS.length;
    const i = Math.min(n - 1, Math.max(0, Math.floor(((y - r.top) / Math.max(1, r.height)) * n)));
    let at = L.heads.get(TR_LETTERS[i]);
    for (let k = i + 1; at == null && k < n; k++) at = L.heads.get(TR_LETTERS[k]);
    for (let k = i - 1; at == null && k >= 0; k--) at = L.heads.get(TR_LETTERS[k]);
    if (at == null) return;
    const main = $('#main');
    const box = $('#trList');
    const offset = box.getBoundingClientRect().top - main.getBoundingClientRect().top + main.scrollTop;
    main.scrollTop = offset + L.tops[at];
  };
  idx.onpointerdown = (e) => {
    e.preventDefault();
    try { idx.setPointerCapture(e.pointerId); } catch { /* ignore */ }
    idx.classList.add('held');
    jump(e.clientY);
    idx.onpointermove = (m) => jump(m.clientY);
  };
  idx.onpointerup = idx.onpointercancel = () => { idx.onpointermove = null; idx.classList.remove('held'); };
}

