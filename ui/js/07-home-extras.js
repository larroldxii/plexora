'use strict';
/* Plexora's page, part 7 of 16 (index.html loads them in order): mixes, friends listening, pins, stats and recap, the equalizer, downloads, search. */
/* =====================================================================
   MIXES, FRIENDS LISTENING NOW, PINNED (Home), STATS, RECAP, EQUALIZER
   ===================================================================== */
// A random number generator that gives the same numbers for the same seed (the day's mixes).
function mixRandom(seed) {
  let s = ((seed * 2654435761) >>> 0) || 1;
  return () => { s = (s * 1664525 + 1013904223) >>> 0; return s / 4294967296; };
}
function mixShuffle(arr, rnd = Math.random) {
  const a = arr.slice();
  for (let i = a.length - 1; i > 0; i--) { const j = Math.floor(rnd() * (i + 1)); [a[i], a[j]] = [a[j], a[i]]; }
  return a;
}
// Today, as a number that changes at local midnight.
const dayNum = () => Math.floor((Date.now() - new Date().getTimezoneOffset() * 60000) / 864e5);
/* ---------- the library's songs (S.tracks) ----------
   Read once, when something first needs them. A library browsed in Plex: the ones from last time
   come at once (kept by the app: plex_tracks_kept) and stay until Plex has sent them as they are now,
   which takes a while in a big library, or for as long as it can't be reached. `n`: which reading is
   the newest; `busy`: it's still going; `first`: it has nothing to show yet; `from`: the library
   they're from; `why`: what went wrong the last time (the ones shown, if any, are from last time). */
const SONGS = { n: 0, busy: false, first: null, from: '', why: '', timer: 0 };
const songsFrom = () => { const p = S.settings?.plex || {}; return `${S.source}|${p.server_id || p.server_url || ''}|${p.section_key || ''}`; };
// As soon as there are any; null when they can't be had. (songsShow draws the pages again when newer ones come.)
function libSongs() {
  if (S.tracks) {
    if (SONGS.why && !SONGS.busy) songsRead();
    return Promise.resolve(S.tracks);
  }
  return SONGS.first || songsRead();
}
function songsRead() {
  const n = ++SONGS.n;
  const mine = () => n === SONGS.n;
  clearTimeout(SONGS.timer);
  SONGS.busy = true;
  SONGS.from = songsFrom();
  const kept = S.tracks || S.source !== 'plex' ? Promise.resolve(null)
    : invoke('plex_tracks_kept').catch(() => null).then((l) => { if (mine() && !S.tracks && l?.length) { S.tracks = l; songsShow(); } return S.tracks; });
  const now = invoke('library_tracks').then((l) => { if (mine()) { S.tracks = l || []; SONGS.why = ''; HS.failed = false; } }, async (e) => {
    await kept;
    if (!mine()) return;
    HS.failed = !S.tracks;
    SONGS.why = String(e) || 'Plex didn\'t answer.';
  }).then(() => {
    if (!mine()) return S.tracks;
    SONGS.busy = false;
    SONGS.first = null;
    songsShow();
    return S.tracks;
  });
  SONGS.first = kept.then((l) => l || now);
  return SONGS.first;
}
// The albums were read again: the songs are too, if they're in use. Another library's make way at once.
function songsStale() {
  if (S.source === 'plex' && SONGS.from === songsFrom()) {
    if (!S.tracks) return;
    clearTimeout(SONGS.timer);
    SONGS.timer = setTimeout(() => (SONGS.busy ? songsStale() : songsRead()), 1000);
  } else songsForget();
}
function songsForget() {
  clearTimeout(SONGS.timer);
  Object.assign(SONGS, { n: SONGS.n + 1, busy: false, first: null, why: '' });
  S.tracks = null;
}
// What shows songs, drawn again with the ones there are now.
function songsShow() {
  for (const id of ['recent', 'most', 'rated']) hsRedraw(id);
  if (S.route === 'search') SR.redraw?.();
  if ($('#asList')) $('#asList').redraw?.();
  if ($('#trPage')) drawTracks(true);
  else if ($('#trNone') && S.tracks) go(S.route, false);
}
// What's said where the songs can't be had, and above ones from last time.
const songsAway = (why) => (/^Can't reach/.test(why) ? 'Plex can\'t be reached' : 'Plex didn\'t send the songs');
const songsNote = () => (SONGS.why && S.tracks ? `${songsAway(SONGS.why)}: these are your songs from last time.${OFF.files.size ? ' Downloaded ones still play.' : ''}` : '');

/* ---------- Mixes for you ----------
   Up to three mixes a day, each around a few of the artists you play most that share a genre:
   their songs you play most, mixed with songs that sound like them (Plex's sonic analysis), many
   of which you've hardly heard. Made once a day, or again with New mix; kept on this device. */
const MIX_BANDS = ['#2f6fed', '#a834be', '#c2410c', '#0f766e', '#be123c', '#b45309'];
const MIXES = { list: null, day: 0, server: '', busy: null, reroll: 0, tried: 0, leads: [] }; // leads: the artists the last mixes were made around, newest first
const MIXES_V = 2; // (mixes kept from an older version are made again)
try {
  const m = JSON.parse(localStorage.getItem('mh-mixes') || 'null');
  if (m && m.v === MIXES_V && Array.isArray(m.list)) Object.assign(MIXES, { list: m.list, day: m.day || 0, server: m.server || '', reroll: m.reroll || 0, leads: Array.isArray(m.leads) ? m.leads : m.list.map((x) => x.lead).filter(Boolean) });
} catch { /* made again */ }
function mixesSave() {
  try { localStorage.setItem('mh-mixes', JSON.stringify({ v: MIXES_V, list: MIXES.list, day: MIXES.day, server: MIXES.server, reroll: MIXES.reroll, leads: MIXES.leads })); } catch { /* this session only */ }
}
// A mix's card: its artist's photo, its name on it, and over the bottom of it a pane of glass with a
// wavy edge, in the photo's colour, with the other artists on it.
function mixCard(m) {
  const pic = m.photo ? `<img src="${esc(m.photo)}" alt="" loading="lazy" decoding="async">` : hsPic('mx-fill', m.covers[0] || '', '', 'album');
  const col = m.hue != null ? ` style="--mh:${m.hue};--ms:${m.sat}%"` : '';
  return `<div class="mx-card" data-route="mix:${esc(m.id)}" data-mix="${esc(m.id)}" tabindex="0"${col}>
    <div class="mx-photo">${pic}</div>
    <div class="mx-pic"><b class="mx-name">${esc(m.title)}</b></div>
    <div class="mx-foot"><i class="mx-glass" aria-hidden="true"></i>
      <svg class="mx-wave" viewBox="0 0 200 40" preserveAspectRatio="none" aria-hidden="true"><path class="w1" d="M0 14 C45 0 95 30 140 18 C162 12 185 6 200 8 L200 15 C190 15 176 18 160 24 C110 40 50 12 0 26Z"></path><path class="w2" d="M0 26 C50 12 110 40 160 24 C176 18 190 15 200 15"></path></svg>
      <div class="mx-artists">${esc(m.sub)}</div></div></div>`;
}
// The cards' colours, from their pictures (kept with the mix once found). An artist photo Plex
// can't send (it has none): an album cover instead, from then on.
function mixTint(root) {
  $$('.mx-card[data-mix]', root).forEach((card) => {
    const m = (MIXES.list || []).find((x) => x.id === card.dataset.mix);
    if (!m) return;
    const img = $('.mx-photo > img', card);
    if (img && m.photo) {
      const fail = () => {
        if (!img.isConnected || !m.photo) return;
        m.photo = '';
        m.hue = null;
        mixesSave();
        const t = document.createElement('template');
        t.innerHTML = hsPic('mx-fill', m.covers[0] || '', '', 'album');
        img.replaceWith(t.content);
        if (m.covers[0]) wantArt(m.covers[0]);
        mixTint(root);
      };
      if (img.complete && !img.naturalWidth) { fail(); return; }
      img.addEventListener('error', fail, { once: true });
    }
    if (m.hue != null) return;
    const apply = (f) => {
      if (!f || f.failed || !f.auto) return;
      m.hue = Math.round(f.auto[0]);
      m.sat = Math.round(Math.min(f.auto[1], 48));
      card.style.setProperty('--mh', String(m.hue));
      card.style.setProperty('--ms', `${m.sat}%`);
      mixesSave();
    };
    const found = (url) => { if (!url) return; const f = npFound(url, apply); if (f) apply(f); };
    if (m.photo) found(m.photo);
    else if (m.covers[0]) wantArt(m.covers[0]).then(found);
  });
}
// Today's mixes; yesterday's while today's are made (null when there are none yet).
function mixesNow() {
  const server = S.settings?.plex?.server_url || '';
  const fresh = MIXES.list && MIXES.day === dayNum() && MIXES.server === server;
  if (!fresh && MIXES.tried !== dayNum()) mixesMake();
  return MIXES.list && MIXES.server === server ? MIXES.list : MIXES.tried === dayNum() && !MIXES.busy ? [] : null;
}
async function mixesMake() {
  if (MIXES.busy) return MIXES.busy;
  MIXES.tried = dayNum();
  if (S.source !== 'plex') { MIXES.list = []; return []; }
  const server = S.settings?.plex?.server_url || '';
  MIXES.busy = (async () => {
    const songs = await libSongs();
    if (!songs?.length) return [];
    const rnd = mixRandom(dayNum() * 31 + MIXES.reroll * 977 + 7);
    const keyed = songs.filter((t) => t.key);
    const byKey = new Map(keyed.map((t) => [t.key, t]));
    // The artists played most (Plex's play counts, and what this device played lately).
    const plays = new Map();
    for (const t of keyed) if (t.plays && t.artist) plays.set(t.artist, (plays.get(t.artist) || 0) + t.plays);
    for (const { t } of histEntries()) if (t.artist) plays.set(t.artist, (plays.get(t.artist) || 0) + 1);
    let artists = [...plays].sort((a, b) => b[1] - a[1]).map(([a]) => a);
    if (artists.length < 9) artists = artists.concat(mixShuffle([...new Set(keyed.map((t) => t.artist).filter(Boolean))], rnd).filter((a) => !artists.includes(a)));
    artists = artists.slice(0, 24);
    // Other artists each time: drawn by chance, the more played the likelier; those the last mixes
    // were made around go to the back.
    artists = artists.map((a, i) => [a, rnd() ** (1 + i * 0.12)]).sort((x, y) => y[1] - x[1]).map(([a]) => a);
    const lately = MIXES.leads.slice(0, Math.max(0, Math.min(12, artists.length - 3)));
    artists = [...artists.filter((a) => !lately.includes(a)), ...lately.slice().reverse().filter((a) => artists.includes(a))];
    // Each artist's genre: the one most of their albums have.
    const genreOf = new Map();
    for (const name of artists) {
      const c = new Map();
      for (const a of S.albums) if (a.artist === name && a.genre) c.set(a.genre, (c.get(a.genre) || 0) + 1);
      genreOf.set(name, [...c].sort((x, y) => y[1] - x[1])[0]?.[0] || '');
    }
    // Up to three groups, played most first: artists sharing a genre (else the next ones along).
    const groups = [];
    const used = new Set();
    for (const name of artists) {
      if (used.has(name) || groups.length >= 3) continue;
      const g = genreOf.get(name);
      let grp = g ? artists.filter((x) => !used.has(x) && genreOf.get(x) === g).slice(0, 4) : [name];
      if (grp.length < 2) grp = [name, ...artists.filter((x) => !used.has(x) && x !== name && !genreOf.get(x)).slice(0, 2)];
      grp.forEach((x) => used.add(x));
      groups.push({ genre: g, artists: grp });
    }
    const mixes = [];
    for (const grp of groups) {
      const mine = [];
      const seeds = [];
      for (const name of grp.artists) {
        const theirs = keyed.filter((t) => t.artist === name).sort((a, b) => (b.plays || 0) - (a.plays || 0));
        const top = theirs.slice(0, 12);
        mine.push(...mixShuffle(top, rnd).slice(0, 6));
        seeds.push(...mixShuffle(top.slice(0, 6), rnd).slice(0, 2).map((t) => t.key));
      }
      let like = [];
      try { like = (await invoke('plex_similar', { keys: seeds, per: 12 })) || []; } catch { /* no sonic analysis */ }
      const seen = new Set();
      const pick = [];
      const add = (key) => { if (key && !seen.has(key)) { seen.add(key); pick.push(key); } };
      // Mostly songs like theirs, theirs in among them.
      const a = mixShuffle(mine, rnd).map((t) => t.key);
      const b = mixShuffle(like.filter((t) => t.key), rnd).map((t) => t.key);
      while ((a.length || b.length) && pick.length < 50) {
        if (a.length) add(a.shift());
        if (b.length) add(b.shift());
        if (b.length) add(b.shift());
      }
      // Too few (no sonic analysis): more of theirs, then others of the same genre.
      if (pick.length < 25) {
        const more = mixShuffle(keyed.filter((t) => grp.artists.includes(t.artist) || (grp.genre && S.albumById.get(t.album_id)?.genre === grp.genre)), rnd);
        for (const t of more) { if (pick.length >= 40) break; add(t.key); }
      }
      if (pick.length < 8) continue;
      // Its picture: four covers, of the artists it's made around first.
      const covers = [];
      const cover = (id) => { if (id && !covers.includes(id) && S.albumById.get(id)?.has_art) covers.push(id); };
      for (const name of grp.artists) cover(keyed.filter((t) => t.artist === name).sort((x, y) => (y.plays || 0) - (x.plays || 0))[0]?.album_id);
      for (const k of pick) { if (covers.length >= 4) break; cover(byKey.get(k)?.album_id); }
      for (const t of like) { if (covers.length >= 4) break; cover(t.album_key ? `plex:${t.album_key}` : ''); }
      // Named after the artist it's made around; the others in it listed under that, most first.
      const lead = grp.artists[0];
      const likeArtist = new Map(like.map((t) => [t.key, t.artist]));
      const count = new Map();
      for (const k of pick) {
        const a = byKey.get(k)?.artist || likeArtist.get(k);
        if (a && a !== lead) count.set(a, (count.get(a) || 0) + 1);
      }
      const others = [...count].sort((x, y) => y[1] - x[1]).map(([a]) => a).slice(0, 6);
      // Its picture: the artist's photo from Plex (an album cover without one).
      let photo = ARTISTS.get(lead)?.photo_url || '';
      if (!photo && !ARTISTS.has(lead)) {
        const a = await invoke('plex_artist', { name: lead, albumId: covers[0] || null }).catch(() => null);
        if (a) { ARTISTS.set(lead, a); photo = a.photo_url || ''; }
      }
      const n = mixes.length + 1;
      mixes.push({
        id: String(n),
        title: `${lead} Mix`,
        sub: others.length ? others.join(', ') : grp.artists.slice(1).join(', ') || grp.genre || '',
        lead,
        photo,
        covers,
        keys: pick,
        fresh: pick.filter((k) => !byKey.get(k)?.plays),
      });
    }
    MIXES.list = mixes;
    MIXES.leads = [...new Set([...mixes.map((m) => m.lead), ...MIXES.leads])].slice(0, 12);
    MIXES.day = dayNum();
    MIXES.server = server;
    mixesSave();
    return mixes;
  })().catch(() => (MIXES.list = MIXES.list || [])).finally(() => { MIXES.busy = null; hsRedraw('mixes'); });
  return MIXES.busy;
}
// A mix's picture: four covers, and its number on a band of colour.
function mixCollage(m, i, cls = 'cover') {
  const ids = m.covers.length ? m.covers : [''];
  return `<div class="${cls} mx-col">${[0, 1, 2, 3].map((k) => hsPic('', ids[k % ids.length], '', 'album')).join('')}<span class="mx-band" style="background:${MIX_BANDS[i % MIX_BANDS.length]}">Mix ${i + 1}</span></div>`;
}
// A mix's page: like a playlist's, with Save as a playlist and New mix.
async function viewMix(id) {
  const list = MIXES.list || [];
  const i = list.findIndex((x) => x.id === id);
  const m = list[i];
  if (!m) {
    topbar({ icon: 'stack', parent: 'Home', title: 'Mix' });
    emptyState('stack', 'This mix has gone', 'Mixes are made again every day. Today\'s are on Home.', 'Go to Home', () => go('home'));
    return;
  }
  topbar({ icon: 'stack', parent: 'Home', title: m.title, actions: arTopActions() });
  const who = [m.lead, m.sub].filter(Boolean).join(', ');
  view().innerHTML = `<div class="pl-page mx-page" id="plPage" data-art="${m.photo || m.covers.length ? '1' : ''}">
    <div class="pl-bg" aria-hidden="true"><img class="pl-bg-img" id="mxBg" alt="" hidden></div>
    <section class="pl-head">
      <div class="pl-art">${m.photo ? `<img src="${esc(plexBigger(m.photo, 600))}" alt="">` : mixCollage(m, i, 'mx-big')}</div>
      <div class="pl-info">
        <div><p class="pl-kind">Mix for you</p><h1 class="pl-name">${esc(m.title)}</h1><p class="pl-meta" id="plMeta">${plural(m.keys.length, 'song')}</p></div>
        <p class="pl-desc">${esc(who)}, and songs that sound like them${m.fresh.length ? ' that you\'ve hardly played' : ''}. A new mix every day.</p>
      </div>
    </section>
    <div class="pl-btns">
      <button class="pl-gbtn" id="plShuf" title="Shuffle" aria-label="Shuffle ${esc(m.title)}" disabled>${ic('shuffle')}</button>
      <button class="ar-play pl-play" id="plPlay" aria-label="Play ${esc(m.title)}" disabled>${ic('play')}Play</button>
      <button class="pl-gbtn" id="mxSave" title="Save as a playlist" aria-label="Save as a playlist" disabled>${ic('playlistAdd')}</button>
      <button class="pl-gbtn" id="mxNew" title="Make new mixes" aria-label="Make new mixes">${ic('sync')}</button>
      <button class="pl-gbtn" id="plMore" title="More" aria-label="More" aria-haspopup="menu">${ic('moreV')}</button>
    </div>
    <div class="ar-songs pl-songs" id="plSongs">${'<div class="ar-song pl-song wait"><span class="ar-sart"></span><span class="ar-st"><b></b><small></small></span></div>'.repeat(10)}</div>
  </div>`;
  plApplyLook();
  S.onScroll = () => {
    const n = $('.pl-name');
    if (n) document.body.classList.toggle('ar-solid', n.getBoundingClientRect().bottom < $('#topbar').getBoundingClientRect().bottom);
  };
  document.body.classList.add('ar-on');
  document.body.classList.remove('ar-solid');
  const here = () => S.route === `mix:${id}` && $('#plSongs');
  // The backdrop: the first cover, blurred, and the page in its colour.
  document.documentElement.style.setProperty('--ar-s', '0%');
  if (m.photo || m.covers[0]) {
    (m.photo ? Promise.resolve(plexBigger(m.photo, 600)) : wantArt(m.covers[0], 600)).then((url) => {
      if (!url || !here()) return;
      const bg = $('#mxBg');
      bg.src = url;
      bg.hidden = false;
      const tint = (f) => {
        if (!f || f.failed || !here()) return;
        document.documentElement.style.setProperty('--ar-h', String(f.auto[0]));
        document.documentElement.style.setProperty('--ar-s', `${Math.min(f.auto[1], 55)}%`);
      };
      const f = npFound(url, tint);
      if (f) tint(f);
    });
  }
  observeArt(view());
  // The artist's photo, when Plex can't send it: the mix's covers instead.
  const art = $('.pl-art > img', view());
  if (art) {
    art.onerror = () => {
      m.photo = '';
      mixesSave();
      art.parentElement.innerHTML = mixCollage(m, i, 'mx-big');
      observeArt(view());
    };
  }
  $('#mxNew').onclick = async () => {
    const b = $('#mxNew');
    b.disabled = true;
    b.innerHTML = '<span class="spinner sm"></span>';
    MIXES.reroll++;
    MIXES.day = 0;
    MIXES.tried = 0;
    await mixesMake();
    if (S.route === `mix:${id}`) go(`mix:${id}`, false);
    toast('New mixes are ready.', 'ok');
  };
  let tracks = null;
  bindArTop(() => shareList({ kind: 'mix', title: m.title, pic: m.photo || S.art.get(m.covers[0]) || '', count: m.keys.length, songs: () => tracks, keys: async () => m.keys }));
  $('#plMore').onclick = (e) => npMenuAt(e.currentTarget, [
    ...(tracks?.length ? [
      { icon: 'next', label: 'Play next', run: () => enqueue(tracks.map((t) => ({ ...t })), true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue(tracks.map((t) => ({ ...t }))) },
      '-',
    ] : []),
    { icon: 'playlistAdd', label: 'Save as a playlist…', run: () => $('#mxSave').click() },
    { icon: 'users', label: 'Share with a friend…', run: () => shareWithFriend({ title: m.title, keys: async () => m.keys }) },
  ]);
  try { tracks = await call('plex_tracks', { keys: m.keys }); } catch { if (here()) $('#plSongs').innerHTML = '<p class="muted">Plex couldn\'t be reached for this mix\'s songs.</p>'; return; }
  if (!here()) return;
  const fresh = new Set(m.fresh);
  const secs = tracks.reduce((n, t) => n + (t.duration || 0), 0);
  $('#plMeta').textContent = [plural(tracks.length, 'song'), secs ? fmtLong(secs) : ''].filter(Boolean).join(' · ');
  const box = $('#plSongs');
  box.innerHTML = tracks.map((t, k) => `<div class="ar-song pl-song" data-i="${k}" data-key="${esc(t.key)}" tabindex="0">
      <span class="ar-sart">${t.art_url ? `<img src="${esc(t.art_url)}" alt="" loading="lazy" decoding="async">` : ic('tracks')}</span>
      <span class="ar-st"><b>${esc(t.title)}</b><small class="pl-sub"><span>${esc(t.artist)}</span>${fresh.has(t.key) ? '<em class="mx-new">New to you</em>' : ''}</small></span>
      <span class="ar-al">${esc(t.album || '')}</span>
      <span class="d">${fmtDur(t.duration)}</span>
      <button class="iconbtn ar-dots" data-more="${k}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`).join('') || '<p class="muted">This mix has no songs.</p>';
  markPlaying();
  ['plPlay', 'plShuf', 'mxSave'].forEach((b) => { $(`#${b}`).disabled = !tracks.length; });
  $('#plPlay').onclick = () => playTracks(tracks, 0, false);
  $('#plShuf').onclick = () => playTracks(tracks, 0, true);
  $('#mxSave').onclick = () => mixSave(m, tracks);
  const songMenu = (k, anchor) => {
    const t = tracks[k];
    const album = albumIdOf(t);
    npMenuAt(anchor, [
      { icon: 'play', label: 'Play', run: () => playTracks(tracks, k, false) },
      { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
      ...likeItem(t),
      ...dlSongItem(t),
      ...shareItem(t),
      '-',
      ...(album ? [{ icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
      ...(t.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => go(`artist:${t.artist}`) }] : []),
    ]);
  };
  box.onclick = (e) => {
    const more = e.target.closest('[data-more]');
    if (more) { songMenu(+more.dataset.more, more); return; }
    const row = e.target.closest('.ar-song[data-i]');
    if (row) playTracks(tracks, +row.dataset.i, false);
  };
  box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('.ar-song[data-i]')) playTracks(tracks, +e.target.dataset.i, false); };
  songDrag(box, '.ar-song[data-i]', (row) => enqueue([{ ...tracks[+row.dataset.i] }], true), (row) => songMenu(+row.dataset.i, $('[data-more]', row)));
}
// Save as a playlist: a Plex playlist of the mix's songs, kept when the mix changes.
function mixSave(m, tracks) {
  const name = `${m.title} · ${new Date().toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}`;
  listSave(name, tracks.map((t) => t.key), 'It stays as it is when the mix changes tomorrow.');
}
// Asks for a name and makes a Plex playlist of these songs (their keys). `made` is told its key.
function listSave(name, keys, note = '', made = null) {
  const md = modal('Save as a playlist', `<label class="fld">Name<input type="text" id="mxName" value="${esc(name)}" maxlength="120" style="width:100%"></label>
    <p class="muted small" style="margin-bottom:0">A playlist in Plex with ${keys.length === 1 ? 'this song' : `these ${plural(keys.length, 'song')}`}. ${esc(note)}</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="mxGo">Save</button>');
  const input = $('#mxName', md);
  input.focus();
  input.select();
  $('#mxGo', md).onclick = async () => {
    const title = input.value.trim();
    if (!title) { input.focus(); return; }
    const b = $('#mxGo', md);
    b.disabled = true; // (a second tap would make a second one)
    let key;
    try { key = await call('plex_playlist_from', { title, keys }); } catch { b.disabled = false; return; }
    if (key) made?.(key);
    closeModal();
    await loadPlaylists();
    renderNav();
    toast(`Saved "${title}" as a playlist.`, 'ok', 6000, key ? { label: 'Open', run: () => go(`playlist:${key}`) } : undefined);
  };
}

/* ---------- Friends listening now ----------
   Who's playing music from this server right now (the server's own list of what's streaming, which
   its owner can read): Join plays the same song from the same spot, and keeps following theirs
   until you leave or play something else. */
const LIVE = { list: null, at: 0, busy: null, follow: null };
function liveLoad(force = false) {
  if (S.source !== 'plex' || !S.settings?.plex?.server_url) return Promise.resolve([]);
  if (!force && LIVE.list && Date.now() - LIVE.at < 15000) return Promise.resolve(LIVE.list);
  if (!LIVE.busy) {
    const sig = (l) => JSON.stringify((l || []).map((x) => [x.user_id, x.key, x.state]));
    LIVE.busy = invoke('plex_sessions')
      .then((l) => (l || []).filter((x) => x.key))
      .catch(() => [])
      .then((l) => {
        const changed = sig(l) !== sig(LIVE.list);
        LIVE.list = l;
        LIVE.at = Date.now();
        if (changed) hsRedraw('live');
        return l;
      })
      .finally(() => { LIVE.busy = null; });
  }
  return LIVE.busy;
}
async function liveJoin(userId) {
  const l = (LIVE.list || []).find((x) => x.user_id === userId);
  if (!l) return;
  let tracks;
  try { tracks = await call('plex_tracks', { keys: [l.key] }); } catch { return; }
  if (!tracks?.length) { toast(`"${l.title}" isn't in your library.`, 'warn'); return; }
  const at = l.state === 'playing' ? l.offset + (Date.now() - LIVE.at) / 1000 + 0.6 : l.offset;
  liveLeave(true);
  playTracks(tracks, 0, false, { offset: Math.max(0, Math.min(at, (l.duration || at + 1) - 1)), follow: true });
  LIVE.follow = { user_id: l.user_id, user: l.user, key: l.key, timer: setInterval(liveTick, 5000) };
  toast(`Listening along with ${l.user}: what they play plays here too.`, 'ok', 6000, { label: 'Leave', run: () => liveLeave() });
  hsRedraw('live');
}
async function liveTick() {
  const f = LIVE.follow;
  if (!f) return;
  const l = (await liveLoad(true)).find((x) => x.user_id === f.user_id);
  if (LIVE.follow !== f) return;
  if (!l) { liveLeave(false, `${f.user} stopped playing, so you're no longer listening along.`); return; }
  if (l.key === f.key) return;
  f.key = l.key;
  let tracks;
  try { tracks = await invoke('plex_tracks', { keys: [l.key] }); } catch { return; }
  if (LIVE.follow !== f || !tracks?.length) return;
  playTracks(tracks, 0, false, { offset: l.state === 'playing' ? l.offset + 0.6 : l.offset, follow: true });
}
function liveLeave(quiet = false, msg = '') {
  const f = LIVE.follow;
  if (!f) return;
  clearInterval(f.timer);
  LIVE.follow = null;
  if (!quiet) toast(msg || `You're no longer listening along with ${f.user}.`);
  hsRedraw('live');
}
// Kept up to date while Home shows them.
setInterval(() => {
  if (S.route === 'home' && document.visibilityState === 'visible' && CUSTOM.home.find((x) => x.id === 'live')?.on) liveLoad(true);
}, 30000);

/* ---------- Pinned ----------
   Albums, artists, playlists, genres, moods, styles and years pinned to Home (Pin to Home in their
   ⋮ menu, or the pin on their page), newest first; kept on this device, and on your others when they
   share their setup (13-settings.js). */
const PINS = { list: [] };
try {
  const p = JSON.parse(localStorage.getItem('mh-pins') || '[]');
  if (Array.isArray(p)) PINS.list = p.filter((x) => x && typeof x.t === 'string' && typeof x.id === 'string');
} catch { /* none yet */ }
function pinsSave() {
  try { localStorage.setItem('mh-pins', JSON.stringify(PINS.list)); } catch { /* this session only */ }
  setupPush();
}
const isPinned = (t, id) => PINS.list.some((x) => x.t === t && x.id === id);
// Pin or unpin { t, id, name, sub?, icon? }; Pinned comes on on Home if it was off.
function pinToggle(item, on = !isPinned(item.t, item.id)) {
  PINS.list = PINS.list.filter((x) => !(x.t === item.t && x.id === item.id));
  if (on) PINS.list.unshift({ t: item.t, id: item.id, name: item.name || '', sub: item.sub || '', icon: item.icon || '' });
  pinsSave();
  if (on && !CUSTOM.home.find((x) => x.id === 'pinned')?.on) setCustom((x) => { x.home.find((s) => s.id === 'pinned').on = true; });
  hsRedraw('pinned');
  toast(on ? `${item.name} is pinned to Home.` : `${item.name} is unpinned.`, 'ok', 4000,
    { label: on ? 'See Home' : 'Undo', run: () => { if (on) go('home'); else pinToggle(item, true); } });
  return on;
}
// The menu choice that pins (or unpins) something.
function pinItem(item) {
  const on = isPinned(item.t, item.id);
  return { icon: 'pin', label: on ? 'Unpin from Home' : 'Pin to Home', hint: on ? '' : 'Keep it in Pinned on Home', run: () => pinToggle(item, !on) };
}
// A pin button on a page (an artist's, a genre's).
function pinButton(b, item) {
  if (!b) return;
  const paint = () => {
    const on = isPinned(item.t, item.id);
    b.innerHTML = ic('pin');
    b.classList.toggle('on', on);
    b.setAttribute('aria-pressed', String(on));
    b.title = on ? 'Pinned to Home (tap to unpin)' : 'Pin to Home';
    b.setAttribute('aria-label', on ? `Unpin ${item.name} from Home` : `Pin ${item.name} to Home`);
  };
  paint();
  b.onclick = () => { pinToggle(item); paint(); };
}
// What's pinned that's still there.
function pinsNow() {
  const pls = S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists;
  return PINS.list.map((p) => {
    if (p.t === 'album') { const a = S.albumById.get(p.id); return a && { ...p, a }; }
    if (p.t === 'artist') { const als = S.albums.filter((a) => a.artist === p.id); return als.length && { ...p, als }; }
    if (p.t === 'playlist') { const pl = pls.find((x) => x.key === p.id); return pl && { ...p, pl }; }
    return p.t === 'browse' ? p : null;
  }).filter(Boolean);
}
function pinCard(p, L) {
  const data = `data-pin="${esc(`${p.t}|${p.id}`)}" tabindex="0"`;
  const cover = L.card === 'cover';
  let pic, name, sub, attr;
  if (p.t === 'album') {
    pic = hsPic(cover ? 'cover' : 'tile', p.a.id, '', 'album');
    name = p.a.album;
    sub = `Album · ${p.a.artist}`;
    attr = `data-al="${esc(p.a.id)}"`;
  } else if (p.t === 'artist') {
    const a = p.als.find((x) => x.has_art) || p.als[0];
    const photo = ARTISTS.get(p.id)?.photo_url || '';
    pic = hsPic(cover ? 'cover' : 'tile', photo ? '' : a.id, photo, 'artist');
    name = p.id;
    sub = 'Artist';
    attr = `data-artist="${esc(p.id)}"`;
  } else if (p.t === 'playlist') {
    pic = hsPic(cover ? 'cover' : 'tile', '', p.pl.art_url, 'playlist');
    name = p.pl.title;
    sub = `Playlist · ${plural(p.pl.count || 0, 'song')}`;
    attr = `data-route="playlist:${esc(p.pl.key)}"`;
  } else {
    pic = `<div class="${cover ? 'cover' : 'tile'} hs-tilec" style="--h:${hueOf(p.name)}">${ic(p.icon || 'tag')}</div>`;
    name = p.name;
    sub = p.sub || '';
    attr = `data-route="${esc(p.id)}"`;
  }
  const round = p.t === 'artist';
  return cover
    ? `<div class="album hs-pin${round ? ' artist' : ''}" ${attr} ${data}>${pic}<div class="t ellipsis">${esc(name)}</div><div class="a ellipsis">${esc(sub)}</div></div>`
    : `<div class="hcard${round ? ' round' : ''}" ${attr} ${data}>${pic}<div style="min-width:0"><b class="ellipsis">${esc(name)}</b><span class="ellipsis">${esc(sub)}</span></div></div>`;
}

/* ---------- Your stats and the year's recap ----------
   From Plex's play history: what was played under your account on this server, by Plexora,
   Plexamp or any other Plex app. Listening time adds up the songs' lengths (the library's list
   has them; a song that's gone counts 3½ minutes). */
const STATS = { plays: null, since: -1, at: 0, busy: null, err: '', period: 'year' };
const YEAR = () => new Date().getFullYear();
const jan1 = (y) => Math.floor(new Date(y, 0, 1).getTime() / 1000);
function statsSince(period) {
  const now = Math.floor(Date.now() / 1000);
  return { week: now - 7 * 86400, month: now - 30 * 86400, year: jan1(YEAR()), all: 0 }[period] ?? 0;
}
// Plays since then (null when Plex couldn't say). Read again after ten minutes.
async function statsLoad(since) {
  const covers = () => STATS.plays && (STATS.since === 0 || (since !== 0 && STATS.since <= since)) && Date.now() - STATS.at < 600000;
  if (STATS.busy) await STATS.busy;
  if (!covers()) {
    STATS.busy = invoke('plex_history', { since })
      .then((l) => { STATS.plays = l || []; STATS.since = since; STATS.at = Date.now(); STATS.err = ''; })
      .catch((e) => { STATS.err = String(e); })
      .finally(() => { STATS.busy = null; });
    await STATS.busy;
    if (STATS.err) return null;
  }
  return STATS.plays.filter((p) => !since || p.at >= since);
}
// Totals, the busiest artists, songs and albums, and listening time over the period in bars.
function statsOf(plays, period, year = YEAR()) {
  const dur = new Map((S.tracks || []).map((t) => [t.key, t.duration]));
  const len = (p) => dur.get(p.key) || 210;
  const rank = (f) => {
    const m = new Map();
    for (const p of plays) {
      const k = f(p);
      if (!k) continue;
      const e = m.get(k) || { n: 0, p };
      e.n++;
      m.set(k, e);
    }
    return [...m.values()].sort((a, b) => b.n - a.n);
  };
  const secs = plays.reduce((n, p) => n + len(p), 0);
  // Bars: months of the year, years (all time), or days.
  let bars;
  const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
  if (period === 'year') {
    bars = MONTHS.map((name) => ({ name, l: name[0], s: 0 }));
    for (const p of plays) { const d = new Date(p.at * 1000); if (d.getFullYear() === year) bars[d.getMonth()].s += len(p); }
  } else if (period === 'all') {
    const first = plays.reduce((y, p) => Math.min(y, new Date(p.at * 1000).getFullYear()), YEAR());
    const from = Math.max(first, YEAR() - 9);
    bars = [];
    for (let y = from; y <= YEAR(); y++) bars.push({ name: String(y), l: `’${String(y).slice(2)}`, s: 0, y });
    for (const p of plays) { const b = bars.find((x) => x.y === new Date(p.at * 1000).getFullYear()); if (b) b.s += len(p); }
  } else {
    const n = period === 'week' ? 7 : 30;
    const start = new Date();
    start.setHours(0, 0, 0, 0);
    start.setDate(start.getDate() - (n - 1));
    bars = Array.from({ length: n }, (_, i) => {
      const d = new Date(start);
      d.setDate(d.getDate() + i);
      return { name: d.toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long' }), l: n === 7 ? d.toLocaleDateString(undefined, { weekday: 'narrow' }) : (i % 5 === 4 ? String(d.getDate()) : ''), s: 0, t: d.getTime() };
    });
    for (const p of plays) { const i = Math.floor((p.at * 1000 - start.getTime()) / 864e5); if (i >= 0 && i < n) bars[i].s += len(p); }
  }
  return { secs, plays: plays.length, songs: rank((p) => p.key), artists: rank((p) => p.artist), albums: rank((p) => p.album_key), bars };
}
const fmtHours = (s) => (s >= 36000 ? `${Math.round(s / 3600).toLocaleString()} h` : s >= 3600 ? `${(s / 3600).toFixed(1).replace(/\.0$/, '')} h` : `${Math.round(s / 60)} min`);
// The songs of a list, playable (Plex's own), from one of them.
async function statsPlay(keys, at = 0) {
  let tracks;
  try { tracks = await call('plex_tracks', { keys: keys.slice(0, 200) }); } catch { return; }
  playTracks(tracks, Math.max(0, tracks.findIndex((t) => t.key === keys[at])), false);
}
function viewStats() {
  topbar({ icon: 'chart', title: 'Your stats', actions: `<button class="iconbtn tb-round" id="tbStShare" title="Share these as a picture" aria-label="Share these as a picture" hidden>${ic('share')}</button><button class="iconbtn tb-round" id="tbRecap" title="Your ${YEAR()} recap" aria-label="Your ${YEAR()} recap">${ic('sparkle')}</button>` });
  $('#tbRecap').onclick = () => go('recap');
  if (S.source !== 'plex') { emptyState('chart', 'Stats come from Plex', 'Your stats are read from your Plex server\'s play history. Connect Plex to see them.', 'Connect Plex', () => go('plex')); return; }
  const route = S.route;
  const draw = async () => {
    const period = STATS.period;
    $('#tbStShare').hidden = true;
    const seg = `<div class="st-seg" role="group" aria-label="Period">${[['week', 'Week'], ['month', 'Month'], ['year', String(YEAR())], ['all', 'All time']].map(([v, l]) => `<button data-period="${v}" class="${v === period ? 'on' : ''}" aria-pressed="${v === period}">${l}</button>`).join('')}</div>`;
    view().innerHTML = `${seg}<div class="st-body"><div class="spinner"></div></div>`;
    view().onclick = (e) => {
      const b = e.target.closest('[data-period]');
      if (b && b.dataset.period !== STATS.period) { STATS.period = b.dataset.period; draw(); }
    };
    const plays = await statsLoad(statsSince(period));
    if (S.route !== route || STATS.period !== period) return;
    const body = $('.st-body', view());
    if (!plays) {
      body.innerHTML = `<div class="empty"><div class="art">${ic('chart')}</div><h2>No play history</h2><p>Plex didn't send its play history. Stats need the server's owner account. ${esc(STATS.err)}</p><button class="btn" id="stAgain">Try again</button></div>`;
      $('#stAgain').onclick = () => { STATS.at = 0; draw(); };
      return;
    }
    if (!plays.length) {
      body.innerHTML = `<div class="empty"><div class="art">${ic('chart')}</div><h2>Nothing played ${{ week: 'this week', month: 'this month', year: 'this year', all: 'yet' }[period]}</h2><p>Songs you play from Plex, here or in Plexamp, show up here.</p></div>`;
      return;
    }
    const st = statsOf(plays, period);
    const top = Math.max(1, ...st.bars.map((b) => b.s));
    const best = st.bars.reduce((a, b) => (b.s > a.s ? b : a), st.bars[0]);
    const songs = st.songs.slice(0, 10);
    const most = songs[0]?.n || 1;
    body.innerHTML = `
      <section class="st-hero">
        <div class="st-big"><b>${fmtHours(st.secs)}</b><span>of music ${{ week: 'in the last 7 days', month: 'in the last 30 days', year: 'this year', all: 'in all' }[period]}</span></div>
        <div class="st-nums"><div><b>${st.plays.toLocaleString()}</b><span>plays</span></div><div><b>${st.songs.length.toLocaleString()}</b><span>different songs</span></div><div><b>${st.artists.length.toLocaleString()}</b><span>artists</span></div></div>
      </section>
      <a class="st-recap" href="#" id="stRecap">
        <span class="st-rpics">${st.songs.slice(0, 2).map((e) => (e.p.art_url ? `<img src="${esc(e.p.art_url)}" alt="">` : '')).join('')}</span>
        <span class="st-rt"><b>Your ${YEAR()} recap</b><small>Your year in music, ready to share</small></span>${ic('right')}</a>
      <section class="st-card"><div class="st-ch"><b>${{ year: 'Each month', all: 'Each year' }[period] || 'Each day'}</b><span>Most ${period === 'year' || period === 'all' ? 'in' : 'on'} ${esc(best.name)}: ${fmtHours(best.s)}</span></div>
        <div class="st-bars" style="--n:${st.bars.length}">${st.bars.map((b) => `<span title="${esc(`${b.name}: ${fmtHours(b.s)}`)}" style="height:${Math.max(2, Math.round((b.s / top) * 100))}%" class="${b === best ? 'on' : ''}"></span>`).join('')}</div>
        <div class="st-blabels" style="--n:${st.bars.length}">${st.bars.map((b) => `<span>${esc(b.l)}</span>`).join('')}</div></section>
      <h2 class="sec-title">Top artists</h2>
      <div class="st-artists">${st.artists.slice(0, 5).map((e, i) => `<button class="st-artist" data-artist="${esc(e.p.artist)}"><span class="st-apic">${e.p.art_url ? `<img src="${esc(e.p.art_url)}" alt="" loading="lazy">` : ic('artist')}<i>${i + 1}</i></span><b>${esc(e.p.artist)}</b><small>${plural(e.n, 'play')}</small></button>`).join('')}</div>
      <h2 class="sec-title">Top songs</h2>
      <div class="st-songs">${songs.map((e, i) => `<div class="st-song" data-song="${i}" tabindex="0"><span class="n">${i + 1}</span><span class="st-sart">${e.p.art_url ? `<img src="${esc(e.p.art_url)}" alt="" loading="lazy">` : ic('tracks')}</span>
        <span class="st-st"><span class="st-l1"><b>${esc(e.p.title)}</b><span>${plural(e.n, 'play')}</span></span><small>${esc(e.p.artist)}</small><span class="st-meter"><span style="width:${Math.round((e.n / most) * 100)}%"></span></span></span></div>`).join('')}</div>
      <h2 class="sec-title">Top albums</h2>
      <div class="st-albums">${st.albums.slice(0, 6).map((e) => `<button class="st-album" data-alkey="${esc(e.p.album_key)}"><span class="st-cov">${e.p.art_url ? `<img src="${esc(e.p.art_url)}" alt="" loading="lazy">` : ic('album')}</span><b>${esc(e.p.album)}</b><small>${esc(e.p.artist)} · ${plural(e.n, 'play')}</small></button>`).join('')}</div>`;
    const sh = $('#tbStShare');
    sh.hidden = !st.artists.length;
    sh.onclick = () => statsShare(period, st);
    $('#stRecap').onclick = (e) => { e.preventDefault(); go('recap'); };
    body.onclick = (e) => {
      const ar = e.target.closest('[data-artist]');
      if (ar) { go(`artist:${ar.dataset.artist}`); return; }
      const al = e.target.closest('[data-alkey]');
      if (al) { if (al.dataset.alkey) openAlbum(`plex:${al.dataset.alkey}`); return; }
      const sg = e.target.closest('[data-song]');
      if (sg) statsPlay(songs.map((x) => x.p.key), +sg.dataset.song);
    };
    body.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('[data-song]')) e.target.click(); };
  };
  draw();
  // Listening time needs the songs' lengths: again once they're in.
  if (!S.tracks) libSongs().then(() => { if (S.route === route) draw(); });
}

// The page's numbers as a picture, in the recap's look: shown first, then shared (or saved).
async function statsShare(period, st) {
  const y = YEAR();
  const [kicker, big, words] = {
    week: ['MY MUSIC IN THE LAST', '7 days', 'My last 7 days'], month: ['MY MUSIC IN THE LAST', '30 days', 'My last 30 days'],
    year: ['', String(y), `My ${y}`], all: ['MY MUSIC', 'All time', 'All my listening'],
  }[period];
  const r = { y, kicker, big, secs: st.secs, songsN: st.songs.length, artist: st.artists[0], songs: st.songs.slice(0, 4).map((e) => e.p) };
  const m = modal('Share your stats', '<div class="st-shot"><div class="spinner"></div></div>',
    `<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="stShot" disabled>${ic(IS_ANDROID ? 'share' : 'download')}${IS_ANDROID ? 'Share picture' : 'Save picture'}</button>`);
  let jpeg;
  try { jpeg = await recapImage(r); } catch { if (m.isConnected) closeModal(); toast('Couldn\'t make the picture.', 'error'); return; }
  if (!m.isConnected) return;
  const text = `${words} in music: ${fmtHours(r.secs)}, and ${r.artist.p.artist} most of all.`;
  $('.st-shot', m).innerHTML = `<img src="${jpeg}" alt="${esc(text)}">`;
  const b = $('#stShot', m);
  b.disabled = false;
  b.onclick = () => { closeModal(); pictureOut(jpeg, text, `${words} in music`); };
}
// A picture (a JPEG data: link) to Android's share sheet, or the PC's Downloads.
function pictureOut(jpeg, text, name) {
  if (IS_ANDROID && window.PlexHubShare) { window.PlexHubShare.share(text, jpeg.split(',')[1]); return; }
  saveAs(jpeg, `${name}.jpg`);
  toast('Saved the picture to your Downloads folder.', 'ok');
}
function saveAs(url, name) {
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.append(a);
  a.click();
  a.remove();
}

// The recap's year: this one, or last year's in the first fortnight of January.
function recapYear() {
  const d = new Date();
  return d.getMonth() === 0 && d.getDate() < 15 ? d.getFullYear() - 1 : d.getFullYear();
}
async function viewRecap() {
  const y = recapYear();
  topbar({ icon: 'sparkle', parent: 'Your stats', title: `Your ${y} recap` });
  if (S.source !== 'plex') { emptyState('chart', 'The recap comes from Plex', 'It\'s made from your Plex server\'s play history. Connect Plex to see it.', 'Connect Plex', () => go('plex')); return; }
  view().innerHTML = '<div class="spinner"></div>';
  const route = S.route;
  const [all] = await Promise.all([statsLoad(jan1(y)), libSongs()]);
  if (S.route !== route) return;
  const plays = (all || []).filter((p) => p.at < jan1(y + 1));
  if (!plays.length) {
    emptyState('sparkle', all ? `Nothing played in ${y} yet` : 'No play history', all ? 'Your recap fills up as you listen.' : `Plex didn't send its play history. ${esc(STATS.err)}`, 'Your stats', () => go('stats'));
    return;
  }
  const st = statsOf(plays, 'year', y);
  const r = {
    y,
    secs: st.secs,
    songsN: st.songs.length,
    artist: st.artists[0],
    songs: st.songs.slice(0, 4).map((e) => e.p),
    keys: st.songs.slice(0, 25).map((e) => e.p.key),
  };
  const so = y === YEAR() && new Date().getMonth() < 11 ? ' so far' : '';
  view().innerHTML = `<div class="rc-wrap">
    <article class="rc-card" aria-label="My ${y} in music">
      ${r.artist.p.art_url ? `<img class="rc-cover" src="${esc(plexBigger(r.artist.p.art_url, 600))}" alt="">` : ''}
      <div class="rc-k">My year in music${so}</div>
      <div class="rc-year">${y}</div>
      <div class="rc-top"><span class="rc-k">Top artist</span><b>${esc(r.artist.p.artist)}</b><span>${plural(r.artist.n, 'play')}</span></div>
      <div class="rc-tiles"><div><b>${fmtHours(r.secs)}</b><span>of music</span></div><div><b>${r.songsN.toLocaleString()}</b><span>different songs</span></div></div>
      <div class="rc-songs"><span class="rc-k">Top songs</span>${r.songs.map((p, i) => `<div class="rc-song"><b>${i + 1}</b>${p.art_url ? `<img src="${esc(p.art_url)}" alt="">` : '<span></span>'}<span class="ellipsis"><b>${esc(p.title)}</b> · ${esc(p.artist)}</span></div>`).join('')}</div>
      <div class="rc-foot">${ic('tracks')}Plexora</div>
    </article>
    <div class="rc-btns">
      <button class="btn primary" id="rcSend">${ic('users')}Send to friends</button>
      <button class="btn" id="rcImg">${ic(IS_ANDROID ? 'share' : 'download')}${IS_ANDROID ? 'Share image' : 'Save image'}</button>
    </div>
    <p class="muted small rc-note">Send to friends puts your ${r.keys.length} top songs in their Plex as a playlist.</p>
  </div>`;
  $('#rcSend').onclick = () => shareWithFriend({ title: `My ${y} top songs`, keys: async () => r.keys });
  $('#rcImg').onclick = async (e) => {
    const b = e.currentTarget;
    b.disabled = true;
    try {
      const jpeg = await recapImage(r);
      pictureOut(jpeg, `My ${y} in music: ${fmtHours(r.secs)}, and ${r.artist.p.artist} most of all.`, `My ${y} in music`);
    } catch { toast('Couldn\'t make the picture.', 'error'); }
    b.disabled = false;
  };
}
// The recap card as a picture (1080 px wide), drawn the way the page shows it. For other times than
// a year (statsShare): `big` in the year's place, and `kicker` over it.
async function recapImage(r) {
  const W = 1080;
  const k = W / 404;
  const H = Math.round(716 * k);
  const font = getComputedStyle(document.body).fontFamily;
  const img = (url) => new Promise((done) => {
    if (!url) { done(null); return; }
    const i = new Image();
    i.crossOrigin = 'anonymous'; // Plex allows it, so the picture can be saved
    i.onload = () => done(i);
    i.onerror = () => done(null);
    setTimeout(() => done(null), 8000);
    i.src = url;
  });
  const [cover, ...pics] = await Promise.all([img(plexBigger(r.artist.p.art_url, 900)), ...r.songs.map((p) => img(p.art_url))]);
  const draw = (withPics) => {
    const c = document.createElement('canvas');
    c.width = W;
    c.height = H;
    const g = c.getContext('2d');
    const rr = (x, y, w, h, rad) => { g.beginPath(); g.roundRect(x * k, y * k, w * k, h * k, rad * k); };
    const fit = (im, x, y, w, h) => { const s = Math.max(w / im.width, h / im.height); const iw = w / s, ih = h / s; g.drawImage(im, (im.width - iw) / 2, (im.height - ih) / 2, iw, ih, x, y, w, h); };
    const text = (t, x, y, size, weight, color, maxW) => {
      g.font = `${weight} ${size * k}px ${font}`;
      g.fillStyle = color;
      let s = t;
      if (maxW) while (s.length > 1 && g.measureText(s).width > maxW * k) s = `${s.slice(0, -2)}…`;
      g.fillText(s, x * k, y * k);
    };
    g.fillStyle = '#16224f';
    g.fillRect(0, 0, W, H);
    if (withPics && cover) {
      g.save();
      g.translate(304 * k, 220 * k);
      g.rotate((8 * Math.PI) / 180);
      g.shadowColor = 'rgba(0,0,0,.5)';
      g.shadowBlur = 50 * k;
      g.shadowOffsetY = 20 * k;
      rr(-150, -150, 300, 300, 22);
      g.fillStyle = '#000';
      g.fill();
      g.shadowColor = 'transparent';
      g.clip();
      fit(cover, -150 * k, -150 * k, 300 * k, 300 * k);
      g.restore();
    }
    const so = r.y === YEAR() && new Date().getMonth() < 11 ? ' SO FAR' : '';
    text(r.kicker || `MY YEAR IN MUSIC${so}`, 24, 44, 13, 800, '#c4d6ff');
    text(r.big || String(r.y), 22, 118, 76, 900, '#ffffff', 370);
    text('TOP ARTIST', 24, 314, 12.5, 800, '#c4d6ff');
    text(r.artist.p.artist, 24, 350, 30, 900, '#ffffff', 356);
    text(plural(r.artist.n, 'play'), 24, 374, 14, 400, 'rgba(255,255,255,.85)');
    [[fmtHours(r.secs), 'of music'], [r.songsN.toLocaleString(), 'different songs']].forEach(([a, b], i) => {
      const x = 24 + i * 183;
      rr(x, 400, 173, 74, 16);
      g.fillStyle = 'rgba(255,255,255,.1)';
      g.fill();
      text(a, x + 14, 438, 26, 900, '#ffffff', 150);
      text(b, x + 14, 460, 12.5, 400, 'rgba(255,255,255,.8)');
    });
    text('TOP SONGS', 24, 508, 12.5, 800, '#c4d6ff');
    r.songs.forEach((p, i) => {
      const y = 520 + i * 40;
      text(String(i + 1), 24, y + 23, 14, 900, '#ffffff');
      if (withPics && pics[i]) { g.save(); rr(52, y + 3, 34, 34, 6); g.clip(); fit(pics[i], 52 * k, (y + 3) * k, 34 * k, 34 * k); g.restore(); }
      text(`${p.title} · ${p.artist}`, 96, y + 25, 14, 700, '#ffffff', 284);
    });
    text('♪ Plexora', 24, 698, 12, 700, 'rgba(255,255,255,.75)');
    return c.toDataURL('image/jpeg', 0.92);
  };
  try { return draw(true); } catch { return draw(false); } // (a cover that couldn't be read: none)
}

/* ---------- the equalizer (Settings › Playback › Equalizer; core/src/player/eq.rs) ----------
   Ten bands from 31 Hz to 16 kHz, each up to 12 dB up or down, a preamp, presets and presets of
   your own. It shapes what plays on this device (not casting, which plays elsewhere). */
const EQ_HZ = ['31', '62', '125', '250', '500', '1k', '2k', '4k', '8k', '16k'];
const EQ_PRESETS = [
  ['flat', 'Flat', [0, 0, 0, 0, 0, 0, 0, 0, 0, 0]],
  ['bass', 'Bass boost', [6, 5, 4, 2, 0, 0, 0, 0, 0, 0]],
  ['vocal', 'Vocal', [-2, -1, 0, 2, 4, 4, 3, 1, 0, -1]],
  ['treble', 'Treble', [0, 0, 0, 0, 0, 1, 2, 4, 5, 6]],
  ['rock', 'Rock', [4, 3, 1, -1, -2, -1, 1, 3, 4, 4]],
  ['electronic', 'Electronic', [5, 4, 1, 0, -2, 1, 0, 2, 4, 5]],
  ['acoustic', 'Acoustic', [3, 2, 1, 1, 2, 2, 3, 3, 2, 1]],
  ['night', 'Late night', [-4, -3, -1, 0, 1, 2, 2, 1, -1, -3]],
];
const EQ = { on: false, preset: 'flat', bands: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0], preamp: 0, limit: true, mine: [] };
try {
  const e = JSON.parse(localStorage.getItem('mh-eq') || 'null');
  if (e) {
    if (typeof e.on === 'boolean') EQ.on = e.on;
    if (typeof e.limit === 'boolean') EQ.limit = e.limit;
    if (typeof e.preset === 'string') EQ.preset = e.preset;
    if (Array.isArray(e.bands) && e.bands.length === 10) EQ.bands = e.bands.map((v) => Math.max(-12, Math.min(12, +v || 0)));
    if (Number.isFinite(e.preamp)) EQ.preamp = Math.max(-12, Math.min(12, e.preamp));
    if (Array.isArray(e.mine)) EQ.mine = e.mine.filter((m) => m && typeof m.name === 'string' && Array.isArray(m.bands) && m.bands.length === 10);
  }
} catch { /* flat */ }
function eqSave() {
  try { localStorage.setItem('mh-eq', JSON.stringify(EQ)); } catch { /* this session only */ }
}
function eqApply() {
  invoke('player_eq', { eq: { on: EQ.on, bands: EQ.bands, preamp: EQ.preamp, limit: EQ.limit } }).catch(() => {});
}
const eqName = () => (EQ.preset.startsWith('mine:') ? EQ.mine[+EQ.preset.slice(5)]?.name : EQ_PRESETS.find((p) => p[0] === EQ.preset)?.[1]) || 'Custom';
const fmtDb = (v) => `${v > 0 ? '+' : v < 0 ? '−' : ''}${Math.abs(v).toFixed(Math.round(v) === v ? 0 : 1)}`;
// The curve through the bands' knobs (a smooth line, the area under it filled down to 0 dB).
function eqCurve() {
  const pts = EQ.bands.map((v, i) => [((i + 0.5) / 10) * 1000, 100 - v * (100 / 12)]);
  let d = `M${pts[0][0]},${pts[0][1]}`;
  for (let i = 0; i < pts.length - 1; i++) {
    const [p0, p1, p2, p3] = [pts[i - 1] || pts[i], pts[i], pts[i + 1], pts[i + 2] || pts[i + 1]];
    d += ` C${p1[0] + (p2[0] - p0[0]) / 6},${p1[1] + (p2[1] - p0[1]) / 6} ${p2[0] - (p3[0] - p1[0]) / 6},${p2[1] - (p3[1] - p1[1]) / 6} ${p2[0]},${p2[1]}`;
  }
  return { line: d, fill: `${d} L${pts[9][0]},100 L${pts[0][0]},100 Z` };
}
function viewEq() {
  topbar({ icon: 'eq', parent: 'Settings', title: 'Equalizer' });
  const chips = () => [...EQ_PRESETS.map(([id, name]) => [id, name]), ...EQ.mine.map((m, i) => [`mine:${i}`, m.name])]
    .map(([id, name]) => `<button class="eq-chip ${EQ.preset === id ? 'on' : ''}" data-preset="${esc(id)}" aria-pressed="${EQ.preset === id}">${esc(name)}</button>`).join('')
    + (EQ.preset === 'custom' ? '<button class="eq-chip on" aria-pressed="true">Custom</button>' : '');
  view().innerHTML = `<div class="eq-page ${EQ.on ? '' : 'off'}" id="eqPage">
    <div class="eq-top"><div><b>Equalizer</b><span>${EQ.on ? esc(eqName()) : 'Off'}</span></div>
      <label class="tgl"><input type="checkbox" role="switch" id="eqOn" ${EQ.on ? 'checked' : ''} aria-label="Equalizer"><span></span></label></div>
    <div class="eq-chips" id="eqChips" role="group" aria-label="Presets">${chips()}</div>
    <section class="eq-graph" aria-label="Bands">
      <div class="eq-axis" aria-hidden="true"><span>+12</span><span>0 dB</span><span>−12</span></div>
      <div class="eq-bands" id="eqBands">
        <svg class="eq-curve" viewBox="0 0 1000 200" preserveAspectRatio="none" aria-hidden="true"><line x1="0" y1="100" x2="1000" y2="100"></line><path class="f" id="eqFill"></path><path class="l" id="eqLine"></path></svg>
        ${EQ_HZ.map((hz, i) => `<div class="eq-band"><output id="eqV${i}"></output><div class="eq-track" data-band="${i}" role="slider" tabindex="0" aria-label="${hz}${hz.endsWith('k') ? 'Hz' : ' Hz'}" aria-valuemin="-12" aria-valuemax="12"><span class="eq-knob" id="eqK${i}"></span></div><small>${hz}</small></div>`).join('')}
      </div>
    </section>
    <div class="eq-panel"><div class="eq-pre"><label for="eqPre">Preamp</label><output id="eqPreV"></output></div>
      <input type="range" id="eqPre" min="-12" max="12" step="0.5" value="${EQ.preamp}"></div>
    <div class="eq-panel"><div class="eq-row"><span><b>Keep it from distorting</b><small>Turns everything down by as much as the biggest boost, so loud songs don't crackle</small></span>
      <label class="tgl"><input type="checkbox" role="switch" id="eqLimit" ${EQ.limit ? 'checked' : ''} aria-label="Keep it from distorting"><span></span></label></div></div>
    <div class="eq-acts"><button class="btn" id="eqMine">${ic('plus')}Save as a preset</button><button class="btn ghost" id="eqFlat">Back to flat</button></div>
    <p class="muted small">It shapes everything Plexora plays on this ${IS_ANDROID ? 'phone' : 'computer'}. Music cast to another player isn't changed. Hold a preset of your own to delete it.</p>
  </div>`;
  const page = $('#eqPage');
  let sendT = 0;
  // Shown at once; sent to the player a few times a second while dragging, and saved when let go.
  const send = () => { clearTimeout(sendT); sendT = setTimeout(eqApply, 40); };
  const paint = () => {
    EQ.bands.forEach((v, i) => {
      $(`#eqK${i}`).style.top = `${50 - (v / 12) * 50}%`;
      $(`#eqV${i}`).textContent = fmtDb(v);
      const t = $(`.eq-track[data-band="${i}"]`);
      t.setAttribute('aria-valuenow', String(v));
      t.setAttribute('aria-valuetext', `${fmtDb(v)} dB`);
    });
    const c = eqCurve();
    $('#eqFill').setAttribute('d', c.fill);
    $('#eqLine').setAttribute('d', c.line);
    $('#eqPreV').textContent = `${fmtDb(EQ.preamp)} dB`;
    $('.eq-top span', page).textContent = EQ.on ? eqName() : 'Off';
    page.classList.toggle('off', !EQ.on);
  };
  const chipsPaint = () => { $('#eqChips').innerHTML = chips(); };
  paint();
  const setBand = (i, v) => {
    v = Math.max(-12, Math.min(12, Math.round(v * 2) / 2));
    if (EQ.bands[i] === v && EQ.on) return;
    EQ.bands[i] = v;
    if (EQ.preset !== 'custom') { EQ.preset = 'custom'; chipsPaint(); }
    if (!EQ.on) { EQ.on = true; $('#eqOn').checked = true; }
    paint();
    send();
  };
  // Dragging a band's knob (or anywhere on its track).
  $('#eqBands').onpointerdown = (e) => {
    const t = e.target.closest('.eq-track');
    if (!t) return;
    e.preventDefault();
    const i = +t.dataset.band;
    const at = (y) => { const r = t.getBoundingClientRect(); setBand(i, (0.5 - (y - r.top) / r.height) * 24); };
    try { t.setPointerCapture(e.pointerId); } catch { /* ignore */ }
    t.focus();
    at(e.clientY);
    t.onpointermove = (m) => at(m.clientY);
    t.onpointerup = t.onpointercancel = () => { t.onpointermove = null; eqSave(); };
  };
  $('#eqBands').onkeydown = (e) => {
    const t = e.target.closest('.eq-track');
    if (!t) return;
    const i = +t.dataset.band;
    const step = { ArrowUp: 0.5, ArrowRight: 0.5, ArrowDown: -0.5, ArrowLeft: -0.5, PageUp: 3, PageDown: -3 }[e.key];
    if (step === undefined && e.key !== 'Home' && e.key !== 'End') return;
    e.preventDefault();
    setBand(i, e.key === 'Home' ? 12 : e.key === 'End' ? -12 : EQ.bands[i] + step);
    eqSave();
  };
  $('#eqChips').onclick = (e) => {
    const b = e.target.closest('[data-preset]');
    if (!b) return;
    const id = b.dataset.preset;
    const mine = id.startsWith('mine:') ? EQ.mine[+id.slice(5)] : null;
    const bands = mine ? mine.bands : EQ_PRESETS.find((p) => p[0] === id)?.[2];
    if (!bands) return;
    EQ.bands = bands.slice();
    if (mine && Number.isFinite(mine.preamp)) EQ.preamp = mine.preamp;
    EQ.preset = id;
    EQ.on = true;
    $('#eqOn').checked = true;
    $('#eqPre').value = EQ.preamp;
    chipsPaint();
    paint();
    eqSave();
    eqApply();
  };
  // Hold (or right-click) a preset of your own: delete it.
  $('#eqChips').oncontextmenu = (e) => {
    const b = e.target.closest('[data-preset^="mine:"]');
    if (!b) return;
    e.preventDefault();
    const i = +b.dataset.preset.slice(5);
    const m = EQ.mine[i];
    contextMenu(e.clientX, e.clientY, [{ head: m.name }, { icon: 'trash', label: 'Delete this preset', run: () => {
      EQ.mine.splice(i, 1);
      if (EQ.preset === `mine:${i}`) EQ.preset = 'custom';
      else if (EQ.preset.startsWith('mine:') && +EQ.preset.slice(5) > i) EQ.preset = `mine:${+EQ.preset.slice(5) - 1}`;
      eqSave();
      chipsPaint();
      paint();
      toast(`Deleted the preset "${m.name}".`, 'ok');
    } }]);
  };
  $('#eqOn').onchange = (e) => { EQ.on = e.target.checked; paint(); eqSave(); eqApply(); };
  $('#eqLimit').onchange = (e) => { EQ.limit = e.target.checked; eqSave(); eqApply(); };
  $('#eqPre').oninput = (e) => { EQ.preamp = +e.target.value; if (!EQ.on) { EQ.on = true; $('#eqOn').checked = true; } paint(); send(); };
  $('#eqPre').onchange = () => eqSave();
  $('#eqFlat').onclick = () => {
    EQ.bands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    EQ.preamp = 0;
    EQ.preset = 'flat';
    $('#eqPre').value = 0;
    chipsPaint();
    paint();
    eqSave();
    eqApply();
  };
  $('#eqMine').onclick = () => {
    const m = modal('Save as a preset', `<input type="text" id="eqName" placeholder="Name" maxlength="30" style="width:100%">`,
      '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="eqNameGo">Save</button>');
    const input = $('#eqName', m);
    input.focus();
    const go_ = () => {
      const name = input.value.trim();
      if (!name) { input.focus(); return; }
      EQ.mine.push({ name, bands: EQ.bands.slice(), preamp: EQ.preamp });
      EQ.preset = `mine:${EQ.mine.length - 1}`;
      eqSave();
      closeModal();
      chipsPaint();
      paint();
      toast(`Saved the preset "${name}".`, 'ok');
    };
    $('#eqNameGo', m).onclick = go_;
    input.onkeydown = (e) => { if (e.key === 'Enter') go_(); };
  };
}

/* ---------- Downloads, and favourites kept downloaded ----------
   Keep favourites downloaded: every ♥ playlist is downloaded, and downloaded again whenever it
   changes in Plex, over Wi-Fi only unless you say otherwise. Checked as the app starts, every
   quarter of an hour, when the connection changes and when a favourite is added. */
const AUTODL = { on: false, net: 'wifi', quality: 'original', checked: 0, running: false };
try {
  const a = JSON.parse(localStorage.getItem('mh-autodl') || 'null');
  if (a) {
    if (typeof a.on === 'boolean') AUTODL.on = a.on;
    if (['wifi', 'any'].includes(a.net)) AUTODL.net = a.net;
    if (['original', 'mp3'].includes(a.quality)) AUTODL.quality = a.quality;
  }
} catch { /* off */ }
function autoDlSave() {
  try { localStorage.setItem('mh-autodl', JSON.stringify({ on: AUTODL.on, net: AUTODL.net, quality: AUTODL.quality })); } catch { /* this session only */ }
}
// The connection: 'wifi' (Wi-Fi, or another one that isn't charged by the megabyte), 'metered'
// (mobile data) or 'none'. Windows counts as Wi-Fi.
function netKind() {
  try { if (window.PlexHubNet) return window.PlexHubNet.kind(); } catch { /* ask the browser */ }
  if (navigator.onLine === false) return 'none';
  const t = navigator.connection?.type;
  if (!IS_ANDROID) return 'wifi';
  return t === 'cellular' ? 'metered' : t === 'wifi' || t === 'ethernet' ? 'wifi' : 'metered';
}
const netOk = () => { const n = netKind(); return n !== 'none' && (AUTODL.net === 'any' || n === 'wifi'); };
// How many songs Plex said a download has. It goes on counting songs it has lost, so that can be more
// than it gave (k.count): only when Plex's own number changes are there songs to fetch.
const dlCount = (k) => k.listed || k.count;
// A favourite's download: 'ok' (up to date), 'busy', 'missing' (never downloaded) or 'changed'.
function favDlState(p) {
  if (OFF.busy === p.key) return 'busy';
  const k = offlineOf(p.key);
  if (!k) return 'missing';
  if (!k.complete || dlCount(k) !== (p.count || dlCount(k)) || (p.updated && p.updated > k.saved_at)) return 'changed';
  return 'ok';
}
// (one with no songs yet has nothing to download)
const dlFavs = () => favPlaylists().filter((p) => !isDraft(p.key));
const favPlaylists = () => FAVS.pl.map((k) => (S.plexPlaylists || []).find((p) => p.key === k)).filter(Boolean);

// Favourites with songs Plex has no file for: left alone for half a day, unless they change in Plex
// (or Check now). key -> { at, sig }.
const DL_HOLD = new Map();
const dlSig = (p) => `${p.count}|${p.updated}`;
const dlHeld = (p) => { const h = DL_HOLD.get(p.key); return !!h && h.sig === dlSig(p) && Date.now() - h.at < 12 * 3600e3; };
async function autoDlTick() {
  if (!AUTODL.on || AUTODL.running || OFF.busy || !S.plexPlaylists?.length) return;
  AUTODL.running = true;
  try {
    // (the playlists as they are in Plex now: they were read as the app started)
    if (netKind() !== 'none') await loadPlaylists();
    if (PL.is) return; // (Plex is away: that list is from last time)
    AUTODL.checked = Date.now();
    const tried = new Set(); // (each once: what failed waits for the next check, and the others get their turn)
    for (;;) {
      const p = dlFavs().find((x) => !tried.has(x.key) && !dlHeld(x) && favDlState(x) !== 'ok');
      if (!p || !AUTODL.on || !netOk() || OFF.busy) break;
      const k = offlineOf(p.key);
      tried.add(p.key);
      const r = await downloadPlaylist(p, k?.quality || AUTODL.quality, { quiet: true });
      if (r?.gone && r.gone === r.failed) DL_HOLD.set(p.key, { at: Date.now(), sig: dlSig(p) }); else DL_HOLD.delete(p.key);
    }
  } finally {
    AUTODL.running = false;
    if (S.route === BAR_ROUTE.downloads) browseDownloaded();
  }
}
setInterval(autoDlTick, 15 * 60000);
window.addEventListener('online', () => setTimeout(autoDlTick, 3000));
navigator.connection?.addEventListener?.('change', () => setTimeout(autoDlTick, 3000));
function browseDownloaded() {
  const v = view();
  const favs = dlFavs();
  const favKeys = new Set(favs.map((p) => p.key));
  const rest = OFF.all.filter((p) => !favKeys.has(p.key));
  const others = rest.filter((p) => dlKind(p.key) === 'playlist');
  const albums = rest.filter((p) => dlKind(p.key) === 'album');
  const songs = rest.filter((p) => dlKind(p.key) === 'song');
  const favSize = OFF.playlists.filter((p) => favKeys.has(p.key)).reduce((n, p) => n + (p.size || 0), 0);
  const otherSize = OFF.size - favSize;
  const free = AUTODL.free || 0;
  const total = OFF.size + free;
  const pct = (n) => (total ? Math.max(n ? 0.6 : 0, (100 * n) / total) : 0);
  const net = netOk();
  const status = (p) => {
    const st = favDlState(p);
    const k = offlineOf(p.key);
    if (st === 'busy') { const pr = OFF.progress?.key === p.key ? OFF.progress : null; return { icon: 'download', tone: 'busy', text: pr?.total ? `Downloading ${pr.done} of ${pr.total}` : 'Downloading…', done: pr?.total ? Math.round((100 * pr.done) / pr.total) : 0 }; }
    if (st === 'ok') return { icon: 'check', tone: '', text: `${plural(k.count, 'song')} · up to date` };
    const what = st === 'missing' ? 'Not downloaded yet' : k && dlCount(k) !== p.count ? `${plural(Math.abs((p.count || 0) - dlCount(k)), 'song')} ${p.count > dlCount(k) ? 'new' : 'fewer'}` : k && !k.complete && k.saved < k.count ? `${k.saved} of ${plural(k.count, 'song')} saved` : 'Changed in Plex';
    if (AUTODL.on && dlHeld(p)) return { icon: 'x', tone: 'wait', text: `${what} · Plex can't find the rest` };
    if (!AUTODL.on) return { icon: st === 'missing' ? 'download' : 'sync', tone: '', text: `${what} · ⋮ to ${st === 'missing' ? 'download' : 'update'}` };
    if (!net) return { icon: 'wifi', tone: 'wait', text: `${what} · waiting for ${AUTODL.net === 'any' ? 'a connection' : 'Wi-Fi'}` };
    return { icon: 'clock', tone: 'busy', text: `${what} · ${AUTODL.running || !AUTODL.checked ? 'next in line' : 'tries again soon'}` };
  };
  // (a tap opens the playlist or album, and plays a song)
  const row = (p, st) => {
    const kind = dlKind(p.key);
    const tap = kind === 'song' ? `data-dlplay="${esc(p.key)}"` : `data-route="${kind === 'album' ? '' : 'playlist:'}${esc(p.key)}"`;
    return `<div class="dl-row" data-dl="${esc(p.key)}">
      <span class="dl-art" ${tap}${bgArt(p.art_url)}>${p.art_url ? '' : ic(kind === 'song' ? 'tracks' : kind)}</span>
      <span class="dl-t" ${tap}><b class="ellipsis">${esc(p.title)}</b><small class="${st.tone}">${ic(st.icon)}<span class="ellipsis">${esc(st.text)}</span></small>${st.tone === 'busy' && st.done !== undefined ? `<span class="dl-bar"><span style="width:${st.done}%"></span></span>` : ''}</span>
      <button class="iconbtn" data-dlmore="${esc(p.key)}" title="More" aria-label="More for ${esc(p.title)}">${ic('moreV')}</button></div>`;
  };
  const kept = (k) => row(k, OFF.busy === k.key ? status(k) : dlWaits(k.key) ? { icon: 'clock', tone: 'busy', text: 'Next in line' }
    : { icon: k.complete ? 'check' : 'download', tone: '', text: [k.artist, dlKind(k.key) === 'song' ? (k.complete ? '' : 'not saved yet') : k.complete ? plural(k.count, 'song') : `${k.saved} of ${k.count} songs`, fmtBytes(k.size), k.quality === 'mp3' ? 'MP3' : ''].filter(Boolean).join(' · ') });
  const list = (title, all) => (all.length ? `<h2 class="sec-title">${title}</h2><div class="dl-list">${all.map(kept).join('')}</div>` : '');
  // Asked for, and not listed below yet.
  const soon = OFF.queue.map((x) => x.p).filter((p) => !favKeys.has(p.key) && !offlineOf(p.key));
  v.innerHTML = `<div class="dl-page">
    <div class="dl-store"><div class="dl-meter"><span class="fav" style="width:${pct(favSize)}%"></span><span class="oth" style="width:${pct(otherSize)}%"></span></div>
      <div class="dl-keys"><span><i class="fav"></i>Favourites ${fmtBytes(favSize)}</span><span><i class="oth"></i>Other ${fmtBytes(Math.max(0, otherSize))}</span>${free ? `<span>${fmtBytes(free)} free</span>` : ''}</div></div>
    <section class="dl-auto">
      <div class="dl-arow"><span class="dl-aicon">${ic('heart')}</span><span class="dl-at"><b>Keep favourites downloaded</b><small>Every ♥ playlist stays on this ${IS_ANDROID ? 'phone' : 'computer'} and picks up its new songs by itself</small></span>
        <label class="tgl"><input type="checkbox" role="switch" id="adOn" ${AUTODL.on ? 'checked' : ''} aria-label="Keep favourites downloaded"><span></span></label></div>
      ${AUTODL.on ? `
      <div class="dl-opt"><span>Download over</span><div class="seg" data-ad="net">${[['wifi', 'Wi-Fi only'], ['any', 'Any network']].map(([x, l]) => `<button class="${AUTODL.net === x ? 'on' : ''}" data-v="${x}" aria-pressed="${AUTODL.net === x}">${l}</button>`).join('')}</div></div>
      <div class="dl-opt"><span>Quality</span><div class="seg" data-ad="quality">${[['original', 'Original'], ['mp3', 'MP3 320']].map(([x, l]) => `<button class="${AUTODL.quality === x ? 'on' : ''}" data-v="${x}" aria-pressed="${AUTODL.quality === x}">${l}</button>`).join('')}</div></div>` : ''}
    </section>
    <div class="dl-head"><h2 class="sec-title">Favourites</h2>${AUTODL.on && AUTODL.checked ? `<span>Checked ${esc(fmtAgo(Math.floor(AUTODL.checked / 1000)))}</span>` : ''}${AUTODL.on ? '<button class="btn sm ghost" id="adCheck">Check now</button>' : ''}</div>
    ${favs.length ? `<div class="dl-list">${favs.map((p) => row(p, status(p))).join('')}</div>`
      : `<div class="hs-empty">${ic('heart')}<p>Tap ♥ on a playlist to make it a favourite${AUTODL.on ? ': it downloads by itself' : ''}.</p><button class="btn sm" data-fav-pick="pl">Choose</button></div>`}
    ${list('Next in line', soon)}${list('Other playlists', others)}${list('Albums', albums)}${list('Songs', songs)}
    ${!favs.length && !rest.length ? '<p class="muted">Nothing is downloaded yet. Open a playlist or an album and tap Download, or pick Download in a song\'s menu: it\'s saved here and plays without streaming, even with no connection.</p>' : ''}
  </div>`;
  bindRoutes(v);
  v.onclick = (e) => {
    const fav = e.target.closest('[data-fav-pick]');
    if (fav) { favPick('pl'); return; }
    const more = e.target.closest('[data-dlmore]');
    if (more) {
      const key = more.dataset.dlmore;
      const p = (S.plexPlaylists || []).find((x) => x.key === key) || offlineOf(key) || OFF.queue.find((x) => x.p.key === key)?.p;
      if (p) dlMenu(more, { key, title: p.title, artist: p.artist || '', art_url: p.art_url, count: p.count });
      return;
    }
    const song = e.target.closest('[data-dlplay]')?.dataset.dlplay;
    if (song) { invoke('offline_tracks', { key: song }).then((l) => playTracks(l, 0, false)).catch((e2) => toast(String(e2), 'warn')); return; }
    if (e.target.closest('#adCheck')) { DL_HOLD.clear(); DL_TOLD.clear(); autoDlTick(); toast(netOk() ? 'Checking your favourites…' : `They'll download once you're on ${AUTODL.net === 'any' ? 'a connection' : 'Wi-Fi'}.`); return; }
    const b = e.target.closest('[data-ad] [data-v]');
    if (b) { AUTODL[b.parentElement.dataset.ad] = b.dataset.v; autoDlSave(); browseDownloaded(); autoDlTick(); }
  };
  v.onchange = (e) => {
    if (e.target.id !== 'adOn') return;
    AUTODL.on = e.target.checked;
    autoDlSave();
    browseDownloaded();
    if (AUTODL.on) { if (!FAVS.pl.length) toast('Tap ♥ on a playlist to make it a favourite: it downloads by itself.', 'info', 6000); autoDlTick(); }
  };
  v.oncontextmenu = (e) => {
    const r = e.target.closest('[data-dl]');
    if (!r) return;
    e.preventDefault();
    $(`[data-dlmore="${CSS.escape(r.dataset.dl)}"]`, r)?.click();
  };
  if (!AUTODL.freeAt || Date.now() - AUTODL.freeAt > 60000) {
    AUTODL.freeAt = Date.now();
    invoke('offline_free').then((n) => { AUTODL.free = n || 0; if (S.route === BAR_ROUTE.downloads && n) browseDownloaded(); }).catch(() => {});
  }
}

/* ---------- Search (the banner's search button) ----------
   The whole library at once, as you type: artists, albums, playlists and songs, the ones whose name
   starts with what's typed first. The songs come from the library's full list, read once (as the
   Tracks page does). */
/* ---------- recent searches ----------
   What was searched for (Enter, or a result opened) and the results opened, newest first, kept on
   this device: the Search page lists them before anything is typed. */
const RECENT = { list: [] }; // { k: 'q' | 'artist' | 'album' | 'playlist' | 'song', id, name, sub, art?, path? }
try { RECENT.list = (JSON.parse(localStorage.getItem('mh-searches') || '[]') || []).filter((x) => x && x.k && x.id); } catch { /* none yet */ }
function recentSave() {
  try { localStorage.setItem('mh-searches', JSON.stringify(RECENT.list)); } catch { /* this session only */ }
}
function recentAdd(item) {
  RECENT.list = [item, ...RECENT.list.filter((x) => !(x.k === item.k && x.id === item.id))].slice(0, 12);
  recentSave();
}
// A search's result opened: kept in the recent ones, and the search with it.
const SR = { pls: [], songs: [], asked: new Set(), redraw: null, shown: '' }; // what the results are now
document.addEventListener('click', (e) => {
  if (S.route !== 'search' || !S.q.trim() || !view().contains(e.target)) return;
  const it = e.target.closest('[data-artist], .album[data-id], [data-pl], [data-si]');
  if (!it) return;
  recentAdd({ k: 'q', id: S.q.trim().toLowerCase(), name: S.q.trim() });
  if (it.dataset.artist) recentAdd({ k: 'artist', id: it.dataset.artist, name: it.dataset.artist, sub: 'Artist', art: (S.albums.find((a) => a.artist === it.dataset.artist && a.has_art) || {}).id || '' });
  else if (it.dataset.pl) { const p = SR.pls.find((x) => x.key === it.dataset.pl); if (p) recentAdd({ k: 'playlist', id: p.key, name: p.title, sub: 'Playlist', art: p.art_url || '' }); }
  else if (it.dataset.si) { const t = SR.songs[+it.dataset.si]; if (t) recentAdd({ k: 'song', id: t.path || t.key, name: t.title, sub: `Song · ${t.artist}`, art: t.album_id, album: t.album_id, path: t.path || '' }); }
  else { const a = S.albumById.get(it.dataset.id); if (a && !e.target.closest('[data-pick]')) recentAdd({ k: 'album', id: a.id, name: a.album, sub: `Album · ${a.artist}`, art: a.id }); }
}, true);
const SR_ORDER = new Intl.Collator();
async function viewSearch() {
  SR.redraw = null;
  topbar({ icon: 'search', title: 'Search', search: true, actions: IS_ANDROID ? '' : `<button class="btn" id="srLink" title="Open a link to a song, an album or a playlist">${ic('link')}<span>Open a link</span></button>` });
  if ($('#srLink')) $('#srLink').onclick = linkAsk;
  if (needLibrary()) return;
  const input = $('#tbSearch');
  input.placeholder = 'Artists, albums, songs, playlists';
  // `again`: not for what was typed, but because there are other songs now.
  const draw = (again = false) => {
    if (!S.q.trim()) { if (!again) searchStart(input, draw); return; }
    const f = searchFinder();
    const has = f.finds;
    const best = (list, n, name) => list.map((x) => [x, f.rank(name(x)), String(name(x))]).sort((x, y) => x[1] - y[1] || SR_ORDER.compare(x[2], y[2])).slice(0, n).map((x) => x[0]);
    const by = new Map();
    for (const a of S.albums) if (has(a.artist)) { if (!by.has(a.artist)) by.set(a.artist, []); by.get(a.artist).push(a); }
    const artists = best([...by.entries()], 12, (e) => e[0]);
    const albums = best(S.albums.filter((a) => has(`${a.album} ${a.artist}`)), 24, (a) => (has(a.album) || !has(a.artist) ? a.album : a.artist));
    const pls = best((S.plexPlaylists || []).filter((p) => has(p.title)), 8, (p) => p.title);
    const songs = S.tracks ? best(S.tracks.filter((t) => has(songNames(t))), 60, (t) => t.title) : null;
    const artCell = (id, icon, tag = 'span') => { const url = id && S.art.get(id); return `<${tag} class="cover"${id ? ` data-art="${esc(id)}"` : ''}>${url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${ic(icon)}</div>`}</${tag}>`; };
    const none = !artists.length && !albums.length && !pls.length && songs && !songs.length;
    const note = songsNote();
    // (the same results stay as they are: the page isn't drawn under the pointer for nothing)
    const shown = JSON.stringify([S.q, note, HS.failed, artists.map((e) => [e[0], e[1].length]), albums.map((a) => a.id), pls.map((p) => p.key), songs && songs.map((t) => [t.path, t.title, t.artist, t.album, t.album_id])]);
    if (again && shown === SR.shown) return;
    SR.shown = shown;
    view().innerHTML = none ? `<div class="empty"><div class="art">${ic('search')}</div><h2>Nothing matches</h2><p>No artist, album, song or playlist has “${esc(S.q.trim())}” in its name.</p>${note ? `<p>${note}</p>` : ''}</div>` : `
      ${f.typos ? `<p class="muted">Nothing is called exactly “${esc(S.q.trim())}”. These come close.</p>` : ''}
      ${artists.length ? `<h2 class="sec-title">Artists</h2><div class="shelf" id="srArtists">${artists.map(([name, als]) => {
        const a = als.find((x) => x.has_art) || als[0];
        return `<div class="album artist" data-artist="${esc(name)}" tabindex="0">${artCell(a.id, 'artist', 'div')}<div class="t ellipsis">${esc(name)}</div><div class="a">${plural(als.length, 'album')}</div></div>`;
      }).join('')}</div>` : ''}
      ${albums.length ? `<h2 class="sec-title">Albums</h2><div class="shelf" id="srAlbums">${albums.map(albumCard).join('')}</div>` : ''}
      ${pls.length ? `<h2 class="sec-title">Playlists</h2>${playlistCards(pls)}` : ''}
      <h2 class="sec-title">Songs</h2>${note ? `<p class="muted pl-note" role="status">${note}</p>` : ''}${songs === null ? (HS.failed ? `<p class="muted">${songsAway(SONGS.why)}, so your songs can't be searched now.</p>` : '<div class="spinner"></div>') : songs.length
        ? `<div class="sr-songs" id="srSongs">${songs.map((t, i) => `<div class="sr-song" data-si="${i}" tabindex="0">${artCell(t.album_id, 'tracks')}<span class="sr-t"><b class="ellipsis">${esc(t.title)}</b><small class="ellipsis">${esc([t.artist, t.album].filter(Boolean).join(' • '))}</small></span><span class="sr-d">${fmtDur(t.duration)}</span></div>`).join('')}</div>`
        : '<p class="muted">No songs match.</p>'}`;
    const v = view();
    const ar = $('#srArtists', v);
    SR.pls = pls;
    SR.songs = songs || [];
    if (ar) {
      ar.onclick = (e) => { const c = e.target.closest('[data-artist]'); if (c) go(`artist:${c.dataset.artist}`); };
      ar.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.artist) go(`artist:${e.target.dataset.artist}`); };
    }
    if ($('#srAlbums', v)) bindAlbumCards($('#srAlbums', v));
    bindRoutes(v);
    const sg = $('#srSongs', v);
    if (sg) {
      const play = (e) => { const r = e.target.closest('[data-si]'); if (!r) return; const t = songs[+r.dataset.si]; playFound(t); };
      sg.onclick = play;
      sg.onkeydown = (e) => { if (e.key === 'Enter') play(e); };
      songDrag(sg, '.sr-song[data-si]', (row) => { const t = songs[+row.dataset.si]; if (t) playAlbum(t.album_id, 'next', { onlyPath: t.path }); }, null);
    }
    observeArt(v);
  };
  input.oninput = debounce((e) => {
    const link = musicLink(e.target.value); // (pasted there)
    S.q = link ? '' : e.target.value;
    if (link) { input.value = ''; linkSheet(link); }
    draw();
  }, 150);
  input.onkeydown = (e) => { if (e.key === 'Enter' && input.value.trim()) { recentAdd({ k: 'q', id: input.value.trim().toLowerCase(), name: input.value.trim() }); input.blur(); } };
  draw();
  input.focus();
  SR.redraw = () => draw(true);
  libSongs();
}
// A song found: its album from there on. With Plex away and the album not downloaded, just the song, if that is.
async function playFound(t) {
  if (SONGS.why && OFF.files.has(t.key) && !offlineOf(`album:${t.album_id}`)) {
    for (const x of OFF.all) {
      const s = (await invoke('offline_tracks', { key: x.key }).catch(() => null))?.find((y) => y.key === t.key);
      if (s) { playTracks([s], 0, false); return; }
    }
  }
  playAlbum(t.album_id, 'play', { startPath: t.path });
}

// Search with nothing typed: the recent searches and what was opened from them, then the genres
// and moods to browse.
function searchStart(input, draw) {
  const v = view();
  const cover = (x) => {
    const round = x.k === 'artist';
    if (x.k === 'q') return `<span class="sr-ri">${ic('search')}</span>`;
    const url = x.k === 'playlist' ? x.art : x.art && S.art.get(x.art);
    return `<span class="cover${round ? ' round' : ''}"${!url && x.art && x.k !== 'playlist' ? ` data-art="${esc(x.art)}"` : ''}>${url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${ic({ artist: 'artist', album: 'album', playlist: 'playlist', song: 'tracks' }[x.k])}</div>`}</span>`;
  };
  const recent = RECENT.list.length ? `<div class="hs-head sr-head"><h2 class="sec-title">Recent searches</h2><button class="hs-all" data-rclear>Clear</button></div>
    <div class="sr-recent">${RECENT.list.map((x, i) => `<div class="sr-r" data-ri="${i}" tabindex="0">${cover(x)}<span class="sr-t"><b class="ellipsis">${esc(x.name)}</b>${x.sub ? `<small class="ellipsis">${esc(x.sub)}</small>` : ''}</span><button class="iconbtn" data-rx="${i}" title="Remove" aria-label="Remove ${esc(x.name)}">${ic('x')}</button></div>`).join('')}</div>` : '';
  const tiles = (what, title) => {
    const vals = browseVals(what);
    if (!vals?.length) return '';
    const top = what === 'genres' && S.source !== 'plex' ? [...vals].sort((a, b) => b[2] - a[2]).slice(0, 12) : vals.slice(0, 12);
    return `<div class="hs-head sr-head"><h2 class="sec-title">${title}</h2>${vals.length > top.length ? `<button class="hs-all" data-route="browse:${what}">See all</button>` : ''}</div>
      <div class="lib-vals sr-vals">${top.map(([val, n]) => `<button class="lib-val" data-route="${browseRoute(what, [val, n])}" style="--h:${hueOf(n)}"><span>${esc(n)}</span></button>`).join('')}</div>`;
  };
  const browse = tiles('genres', 'Browse genres') + (S.source === 'plex' ? tiles('moods', 'Moods') : '');
  v.innerHTML = recent || browse ? `<div class="sr-start">${recent}${browse}</div>`
    : `<div class="empty"><div class="art">${ic('search')}</div><h2>Search your music</h2><p>Artists, albums, songs and playlists${S.source === 'plex' ? ' in your Plex library' : ''}.</p></div>`;
  bindRoutes(v);
  observeArt(v);
  const open = (x) => {
    if (x.k === 'q') { S.q = x.name; input.value = x.name; draw(); return; }
    recentAdd(x);
    if (x.k === 'artist') go(`artist:${x.id}`);
    else if (x.k === 'album') openAlbum(x.id);
    else if (x.k === 'playlist') go(`playlist:${x.id}`);
    else if (x.k === 'song') playAlbum(x.album, 'play', { startPath: x.path });
  };
  const box = $('.sr-recent', v);
  if (box) {
    box.onclick = (e) => {
      const rx = e.target.closest('[data-rx]');
      if (rx) { RECENT.list.splice(+rx.dataset.rx, 1); recentSave(); searchStart(input, draw); return; }
      const r = e.target.closest('[data-ri]');
      if (r) open(RECENT.list[+r.dataset.ri]);
    };
    box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.ri) open(RECENT.list[+e.target.dataset.ri]); };
  }
  const clear = $('[data-rclear]', v);
  if (clear) clear.onclick = () => {
    const before = RECENT.list;
    RECENT.list = [];
    recentSave();
    searchStart(input, draw);
    toast('Recent searches cleared.', 'ok', 6000, { label: 'Undo', run: () => { RECENT.list = before; recentSave(); if (S.route === 'search' && !S.q.trim()) searchStart(input, draw); } });
  };
  // Plex's genres and moods, the first time.
  if (S.source === 'plex') {
    for (const field of ['genre', 'mood']) {
      if (BROWSE.values[field] || SR.asked.has(field)) continue;
      SR.asked.add(field); // (once a session, whatever Plex answers)
      invoke('plex_browse_values', { field }).then((x) => { if (!Array.isArray(x) || !x.length) return; BROWSE.values[field] = x; if (S.route === 'search' && !S.q.trim()) searchStart(input, draw); }).catch(() => {});
    }
  }
}

/* ---------- Cover Flow (a section of Home) ----------
   Like the iPod classic's: the cover in the middle faces you, the others stand turned away on either
   side, packed close, each with its reflection below; its name under it. Swipe (or drag) to flip
   through, flick to fly through several; tap one at the side to bring it to the middle, the one in
   the middle to open it. What it shows: favourite playlists, favourite artists or albums (the
   newest), set in the section's ⋮ › Size and layout. */
// The covers: [{ name, sub, art (a link), artId (an album's, fetched), round, open() }]. Favourites, in
// the order they were picked, or all of them, A to Z; no
// favourites yet: all of them.
function flowItems(src, pick) {
  const az = (x, y) => x.localeCompare(y, undefined, { sensitivity: 'base' });
  if (src === 'ar') {
    const by = new Map();
    for (const a of S.albums) { if (!a.artist) continue; if (!by.has(a.artist)) by.set(a.artist, []); by.get(a.artist).push(a); }
    let names = pick === 'all' ? [] : FAVS.ar.filter((n) => by.has(n));
    if (!names.length) names = [...by.keys()].sort(az);
    return names.map((name) => {
      const als = by.get(name), a = als.find((x) => x.has_art) || als[0];
      const photo = ARTISTS.get(name)?.photo_url || '';
      const ids = () => [...als].sort((x, y) => (x.year || 0) - (y.year || 0)).map((x) => x.id);
      return { name, sub: plural(als.length, 'album'), art: photo, artId: photo ? '' : a.id, round: true, open: () => go(`artist:${name}`),
        play: () => playAlbums(ids(), false), shuffle: () => playAlbums(ids(), true), kind: 'artist',
        lines: async () => [...als].sort((x, y) => (y.year || 0) - (x.year || 0)).map((x) => [x.year || '', x.album]), playing: (t) => (t.album_artist || t.artist) === name };
    });
  }
  if (src === 'al') {
    const favs = pick === 'all' ? [] : FAVS.al.map((id) => S.albums.find((a) => a.id === id)).filter(Boolean);
    const list = favs.length ? favs : [...S.albums].sort((x, y) => az(x.artist || '', y.artist || '') || az(x.album || '', y.album || ''));
    return list.map((a) => ({ name: a.album, sub: a.artist, art: '', artId: a.id, open: () => openAlbum(a.id), play: () => playAlbum(a.id), shuffle: () => playAlbums([a.id], true), kind: 'album',
      lines: async () => ((await albumFromPlex(a.id, true)) || []).map((t, k) => [t.track || k + 1, t.title]), playing: (t) => albumIdOf(t) === a.id }));
  }
  const pls = S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists;
  const favs = pick === 'all' ? [] : FAVS.pl.map((k) => pls.find((p) => p.key === k)).filter(Boolean);
  return (favs.length ? favs : [...pls].sort((x, y) => az(x.title, y.title))).map((p) => ({ name: p.title, sub: plural(p.count || 0, 'song'), art: p.art_url || '', artId: '', open: () => go(`playlist:${p.key}`),
    play: () => flowPlayList(p), shuffle: () => flowPlayList(p, true), kind: 'playlist',
    lines: async () => ((await call('plex_playlist_tracks', { key: p.key }, { quiet: true }).catch(() => null)) || []).map((t, k) => [k + 1, `${t.title}${t.artist ? ` · ${t.artist}` : ''}`]), playing: () => P.from === `pl:${p.key}` }));
}
// Play a playlist from Cover Flow: its songs from Plex (or the copy kept on the phone).
async function flowPlayList(p, shuffle = false) {
  let tracks = await call('plex_playlist_tracks', { key: p.key }, { quiet: true }).catch(() => null);
  if (!tracks?.length && offlineOf(p.key)) tracks = await invoke('offline_tracks', { key: p.key }).catch(() => null);
  if (tracks?.length) playTracks(tracks, 0, shuffle, { from: `pl:${p.key}` });
  else toast(`Couldn't get the songs of ${p.title}.`, 'warn');
}
/* ---------- Scroll styles (a row's cards move as it's scrolled: its Size and layout) ----------
   Each card goes in a wrapper (.mv-i), which scrolls and snaps; the card in it moves by where the
   wrapper is across the row. That's CSS alone (styles.css: view timelines, so it keeps up with the
   finger), but for Elastic, which goes by how fast it's scrolled. */
const MOVES = [['none', 'None'], ['spot', 'Spotlight'], ['deck', 'Deck'], ['curve', 'Curved wall'], ['ferris', 'Ferris wheel'], ['window', 'Window'], ['fold', 'Folding doors'],
  ['wave', 'Wave'], ['focus', 'Focus'], ['rise', 'Rise'], ['elastic', 'Elastic'], ['zip', 'Zipper'], ['vinyl', 'Vinyl']];
const MOVE_MID = ['spot', 'focus', 'vinyl']; // the card in the middle stands out: every card can get there
function moveInit(sec) {
  const L = hsLook(CUSTOM.home.find((x) => x.id === sec.dataset.sec) || {});
  const box = $('.hs-row, .hs-hrow', sec);
  if (!box || L.look !== 'row' || !L.move || box.children.length < 2) return;
  const was = box.scrollLeft;
  const rows = L.rows && box.classList.contains('hs-row') ? L.rows : 1;
  const cards = [...box.children];
  cards.forEach((card, i) => {
    const w = document.createElement('div');
    const col = Math.floor(i / rows);
    w.className = 'mv-i';
    w.style.setProperty('--zs', col % 2 ? '1' : '-1');
    if (L.move === 'vinyl') w.style.zIndex = String(cards.length - i); // (its record slides out over the next card)
    card.classList.add('mv-c');
    card.before(w);
    w.append(card);
  });
  box.classList.add('mv', `mv-${L.move}`);
  if (L.move === 'vinyl') moveVinyl(box);
  if (L.move === 'elastic') moveElastic(box);
  if (!MOVE_MID.includes(L.move)) return;
  // Room at both ends, so the first and last cards reach the middle too. (The columns are set in px
  // meanwhile: some are a share of the row, which the room would make narrower.)
  const fit = box.moveFit = () => {
    if (!box.isConnected) return;
    const at = box.scrollLeft;
    box.style.paddingInline = '';
    box.style.gridAutoColumns = '';
    const w = box.firstElementChild.getBoundingClientRect().width;
    if (!w || box.scrollWidth <= box.clientWidth + 1) return; // (they all fit: nothing scrolls)
    box.style.gridAutoColumns = `${w}px`;
    box.style.paddingInline = `${Math.max(0, (box.clientWidth - w) / 2)}px`;
    box.scrollLeft = at;
  };
  fit();
  // It starts with cards on both sides of the middle one: on the second, or further along a wide row.
  const by = (box.children[rows]?.offsetLeft || 0) - box.children[0].offsetLeft;
  if (by > 0) box.scrollLeft = was || by * Math.max(1, Math.floor(box.clientWidth / 2 / by));
}
// Vinyl: a record behind each card's picture, with the picture on its label.
function moveVinyl(box) {
  const pic = (card) => $('.cover, .tile, .hs-sart, .mx-photo, .bg', card);
  const place = () => box.childNodes.forEach((w) => {
    const p = pic(w);
    if (!p) return;
    let d = $('.mv-disc', w);
    if (!d) { d = document.createElement('i'); d.className = 'mv-disc'; d.setAttribute('aria-hidden', 'true'); d.innerHTML = '<i></i>'; w.prepend(d); }
    // (offsets, not getBoundingClientRect: they don't count how the card is moved)
    let x = 0, y = 0;
    for (let e = p; e && e !== w; e = e.offsetParent) { x += e.offsetLeft; y += e.offsetTop; }
    const s = Math.min(p.offsetWidth, p.offsetHeight);
    d.style.cssText = `width:${s * 0.94}px;height:${s * 0.94}px;left:${x + p.offsetWidth - s * 0.97}px;top:${y + p.offsetHeight / 2 - s * 0.47}px`;
    const src = $('img', p)?.currentSrc || $('img', p)?.src;
    if (src) d.firstElementChild.style.backgroundImage = `url("${src.replace(/"/g, '%22')}")`;
  });
  place();
  box.addEventListener('load', debounce(place, 60), true); // (pictures fetched as they come into view)
  const ro = new ResizeObserver(() => { if (box.isConnected) place(); else ro.disconnect(); });
  ro.observe(box.firstElementChild);
}
// Elastic: the cards lean by how fast the row goes, and spring back.
function moveElastic(box) {
  if (matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  let x = box.scrollLeft, t = 0, lean = 0, speed = 0, on = 0; // (x: where it was at the last frame)
  const step = (now) => {
    const dt = Math.max(1, now - t);
    const nx = box.scrollLeft;
    const v = (nx - x) / dt; // px per ms
    x = nx; t = now;
    // A spring towards the lean this speed gives.
    const k = Math.min(2, dt / 16.7);
    speed = (speed + (Math.max(-11, Math.min(11, v * 7)) - lean) * 0.16 * k) * 0.74 ** k;
    lean += speed * k;
    const rest = Math.abs(v) < 0.005 && Math.abs(lean) < 0.05 && Math.abs(speed) < 0.05;
    if (rest) lean = speed = 0;
    box.style.setProperty('--lean', lean.toFixed(2));
    on = !rest && box.isConnected ? requestAnimationFrame(step) : 0;
  };
  box.addEventListener('scroll', () => { if (!on) { t = performance.now() - 16; on = requestAnimationFrame(step); } }, { passive: true });
}
// A style just chosen: the row scrolls along and back, to show it.
function moveShow(id) {
  const box = $(`.hs[data-sec="${id}"] .mv`, view());
  if (!box || box.scrollWidth <= box.clientWidth + 4) return;
  const at = box.scrollLeft;
  const far = Math.min(box.scrollWidth - box.clientWidth, at + box.clientWidth * 0.9);
  const t0 = performance.now();
  let stop = false;
  box.addEventListener('pointerdown', () => { stop = true; box.style.scrollSnapType = ''; }, { once: true });
  box.style.scrollSnapType = 'none';
  const step = (now) => {
    if (stop || !box.isConnected) return;
    const k = Math.min(1, Math.max(0, now - t0 - 250) / 2200);
    box.scrollLeft = at + (far - at) * (1 - Math.cos(k * 2 * Math.PI)) / 2;
    if (k < 1) requestAnimationFrame(step); else box.style.scrollSnapType = '';
  };
  requestAnimationFrame(step);
}
// Where Cover Flow was moved to, since Home was opened (go() in 02-shell.js forgets it).
const FLOW = { at: new Map(), mark: null };
// The playing marker, on whichever cover is playing now (markPlaying calls this on every song).
function flowMark() { FLOW.mark?.(); }
function flowHtml(L) {
  const items = flowItems(L.src, L.pick);
  const cap = L.cap === 'top' && L.head === 'off' ? 'on' : L.cap; // (no heading to put the name in: under the covers)
  if (!items.length) return '';
  HS.lists.flow = items;
  return `<div class="flow${cap === 'off' || cap === 'top' ? ' nocap' : ''}${cap === 'top' ? ' captop' : ''}${L.head === 'off' ? ' nohead' : ''}${L.sub === 'off' ? ' nosub' : ''}${L.glass === 'black' ? ' blackglass' : L.glass === 'color' ? ' colorglass' : ''}" style="--k:${L.size || 1}" tabindex="0" role="listbox" aria-label="Cover Flow"><div class="flow-stage">${items.map((x, i) => `<div class="flow-item${x.round ? ' round' : ''}" data-fi="${i}" role="option"><div class="flow-card"><span class="flow-now" aria-label="Playing"><i></i><i></i><i></i></span><div class="flow-cover"${x.artId && !S.art.get(x.artId) ? ` data-art="${esc(x.artId)}"` : ''}>${x.art || S.art.get(x.artId) ? `<img src="${esc(x.art || S.art.get(x.artId))}" alt="" draggable="false">` : `<div class="ph">${ic(x.round ? 'artist' : 'album')}</div>`}</div></div></div>`).join('')}</div>
    <div class="flow-cap"><b class="ellipsis"></b><span class="ellipsis"></span></div></div>`;
}
function flowInit(sec) {
  const box = $('.flow', sec);
  if (!box) return;
  const items = HS.lists.flow || [];
  const els = $$('.flow-item', box);
  const L = hsLook(CUSTOM.home.find((x) => x.id === 'flow') || {});
  const where = `${L.src}:${L.pick}`;
  const playingAt = () => { const t = curTrack(); return t ? items.findIndex((x) => x.playing?.(t)) : -1; };
  // It starts in the middle of the list, or where it was moved to since Home was opened.
  const F = { pos: Math.min(items.length - 1, FLOW.at.get(where) ?? Math.floor(items.length / 2)), anim: 0 };
  let marked = -2;
  FLOW.mark = () => {
    if (!box.isConnected) { FLOW.mark = null; return; }
    const i = playingAt();
    if (i === marked) return;
    marked = i;
    els.forEach((el, k) => el.classList.toggle('playing', k === i));
  };
  FLOW.mark();
  // A cover's size (one that's drawn: those far from the middle aren't, and measure 0).
  const size = () => els.find((e) => !e.hidden && e.offsetWidth)?.offsetWidth || 200;
  // Each cover where `pos` puts it: the middle one flat and forward, the rest turned and packed.
  const layout = () => {
    const w = size();
    const gap = w * 0.98, step = w * 0.22; // (a clear gap beside the middle one, the rest packed close)
    els.forEach((el, i) => {
      const d = i - F.pos;
      const a = Math.min(1, Math.abs(d));
      const x = Math.abs(d) <= 1 ? d * gap : Math.sign(d) * (gap + (Math.abs(d) - 1) * step);
      el.style.transform = `translateX(${x}px) translateZ(${-a * w * 0.42}px) rotateY(${-Math.sign(d) * a * 68}deg) scale(${1 + 0.14 * (1 - a)})`; // (the middle one a little bigger)
      el.style.zIndex = String(1000 - Math.round(Math.abs(d) * 10));
      const far = Math.abs(d) > 9;
      if (el.hidden !== far) el.hidden = far;
      if (!far) { const c = el.querySelector('.flow-cover'); if (c.dataset.art && !c.dataset.asked) { c.dataset.asked = '1'; wantArt(c.dataset.art).then((u) => { if (u && c.isConnected) { c.innerHTML = `<img src="${esc(u)}" alt="" draggable="false">`; c.removeAttribute('data-art'); } }); } }
    });
    const cur = items[Math.round(F.pos)];
    if (cur) {
      $('.flow-cap b', box).textContent = cur.name; $('.flow-cap span', box).textContent = cur.sub || '';
      const h = box.classList.contains('captop') && $('.sec-title', sec); // (Names: In the title)
      if (h && h.textContent !== cur.name) { h.textContent = cur.name; h.title = cur.sub ? `${cur.name} · ${cur.sub}` : cur.name; }
    }
  };
  // Tap the middle cover › Flips it over: it turns round to show its back, with its first songs
  // (an artist's: albums) and Play, Shuffle and Open. A tap on the back, a swipe, or a tap anywhere
  // else turns it face up again. (Small covers have no room on their back: a menu instead.)
  F.flip = -1;
  const flip = (i) => {
    if (F.flip === i) return;
    if (F.flip >= 0) els[F.flip]?.classList.remove('flipped');
    box.classList.toggle('has-flip', i >= 0);
    // The card turns above the fade at the sides (.lift), until it's face up again.
    clearTimeout(F.fade);
    if (i >= 0) { box.classList.add('nomask'); els.forEach((x, k) => x.classList.toggle('lift', k === i)); }
    else F.fade = setTimeout(() => { box.classList.remove('nomask'); els.forEach((x) => x.classList.remove('lift')); }, 640);
    F.flip = i;
    document.removeEventListener('pointerdown', F.away, true);
    if (i < 0) return;
    const it = items[i], el = els[i];
    let back = el.querySelector('.flow-back');
    if (!back) {
      const img = el.querySelector('.flow-cover img')?.src || '';
      const x0 = { round: el.classList.contains('round') };
      back = document.createElement('div');
      back.className = 'flow-back';
      back.innerHTML = `<div class="fb-art${x0.round ? ' round' : ''}">${img ? `<img src="${esc(img)}" alt="">` : ic(it.kind === 'artist' ? 'artist' : 'album')}</div>
        <div class="fb-main"><div class="fb-top"><div class="fb-t"><b class="ellipsis">${esc(it.name)}</b><span class="ellipsis">${esc(it.sub || '')}</span></div><button class="fb-r" data-fb="open" title="${it.kind === 'artist' ? 'Go to artist' : it.kind === 'album' ? 'Open album' : 'Open playlist'}" aria-label="${it.kind === 'artist' ? 'Go to artist' : it.kind === 'album' ? 'Open album' : 'Open playlist'}">${ic(it.kind === 'artist' ? 'artist' : it.kind === 'album' ? 'album' : 'playlist')}</button></div>
        <ol class="fb-list"><li class="wait"></li><li class="wait"></li><li class="wait"></li></ol>
        <div class="fb-btns"><button class="fb-play" data-fb="play">${ic('play')}Play</button><button class="fb-shuf" data-fb="shuffle">${ic('shuffle')}Shuffle</button></div></div>`;
      el.querySelector('.flow-card').append(back);
      back.onclick = (e) => {
        const b = e.target.closest('[data-fb]');
        flip(-1);
        if (!b) return;
        if (b.dataset.fb === 'open') it.open(); else it[b.dataset.fb]();
      };
      it.lines?.().then((rows) => {
        const ol = back.querySelector('.fb-list');
        ol.innerHTML = rows.length ? rows.slice(0, 4).map(([n, t]) => `<li><span class="n">${esc(String(n))}</span><span class="ellipsis">${esc(t)}</span></li>`).join('') : '<li class="none">Nothing here yet.</li>';
        // Only whole rows: those that don't fit are left off.
        const bottom = ol.offsetTop + ol.clientHeight; // (layout sizes: the card may be mid-turn)
        [...ol.children].forEach((li) => { if (li.offsetTop + li.offsetHeight > bottom + 1) li.remove(); });
      }).catch(() => { back.querySelector('.fb-list').innerHTML = ''; });
    }
    // Pop-up › Cover's colour: its glass takes the cover's colour (a duller cover: its most used vivid one).
    if (L.glass === 'color') {
      const tint = (c) => {
        if (!c || c.failed) return;
        const [h, s] = c.auto[1] < 25 && c.more[0] ? c.more[0] : c.auto;
        back.style.setProperty('--fh', String(h));
        back.style.setProperty('--fs', `${s}%`);
      };
      tint(npFound(el.querySelector('.flow-cover img')?.src || '', tint));
    }
    void el.offsetWidth;
    el.classList.add('flipped');
    navigator.vibrate?.(8);
    // A tap anywhere outside Cover Flow turns it back.
    F.away = (e) => { if (!box.contains(e.target)) flip(-1); };
    setTimeout(() => { if (F.flip === i) document.addEventListener('pointerdown', F.away, true); }, 0);
  };
  const go2 = (to) => {
    to = Math.max(0, Math.min(items.length - 1, to));
    cancelAnimationFrame(F.anim);
    const from = F.pos, t0 = performance.now(), ms = 260 + Math.min(700, Math.abs(to - from) * 70);
    const step = (t) => {
      const k = Math.min(1, (t - t0) / ms);
      F.pos = from + (to - from) * (1 - Math.pow(1 - k, 3));
      layout();
      if (k < 1) F.anim = requestAnimationFrame(step);
      else FLOW.at.set(where, Math.round(F.pos));
    };
    F.anim = requestAnimationFrame(step);
  };
  // Dragging: the covers follow; let go and it settles on one (a flick carries it on).
  let g = null;
  box.onpointerdown = (e) => {
    if (e.button > 0) return;
    cancelAnimationFrame(F.anim);
    g = { x0: e.clientX, y0: e.clientY, p0: F.pos, moved: false, track: [[e.timeStamp, e.clientX]], id: e.pointerId };
    clearTimeout(F.hold);
    F.hold = setTimeout(() => {
      if (!g || g.moved) return;
      g = null;
      navigator.vibrate?.(12);
      hsMenu('flow', els[Math.round(F.pos)] || box);
    }, 520);
  };
  box.onpointermove = (e) => {
    if (!g) return;
    const dx = e.clientX - g.x0;
    if (!g.moved) {
      if (Math.abs(dx) < 8 && Math.abs(e.clientY - g.y0) < 8) return;
      clearTimeout(F.hold);
      if (Math.abs(e.clientY - g.y0) > Math.abs(dx)) { g = null; return; } // (scrolling the page)
      g.moved = true;
      flip(-1);
      box.setPointerCapture?.(g.id);
    }
    F.pos = Math.max(-0.4, Math.min(items.length - 0.6, g.p0 - dx / (size() * 0.32)));
    g.track.push([e.timeStamp, e.clientX]);
    if (g.track.length > 5) g.track.shift();
    layout();
  };
  const up = (e) => {
    clearTimeout(F.hold);
    const x = g;
    g = null;
    if (!x) return;
    if (!x.moved) {
      // A tap: the cover at the middle opens; one at the side comes to the middle.
      if (e.target.closest?.('.flow-back')) return; // (its buttons, and a tap on it to turn it back: flip())
      const it = e.target.closest?.('[data-fi]');
      if (!it) { flip(-1); return; }
      const i = +it.dataset.fi;
      if (i !== Math.round(F.pos)) { flip(-1); go2(i); }
      else if (L.tap === 'menu' && items[i]?.play) flip(i);
      else if (L.tap === 'play' && items[i]?.play) { items[i].play(); els[i].classList.remove('bump'); void els[i].offsetWidth; els[i].classList.add('bump'); }
      else items[i]?.open();
      return;
    }
    const [t1, x1] = x.track[0], [t2, x2] = x.track[x.track.length - 1];
    const v = t2 > t1 ? (x2 - x1) / (t2 - t1) : 0; // px per ms
    go2(Math.round(F.pos - v * 2.2));
  };
  box.onpointerup = up;
  box.onpointercancel = () => { clearTimeout(F.hold); if (g?.moved) go2(Math.round(F.pos)); g = null; };
  box.oncontextmenu = (e) => e.preventDefault(); // (a hold is the menu above, not the page's)
  box.onkeydown = (e) => {
    if (e.key === 'ArrowRight') { e.preventDefault(); go2(Math.round(F.pos) + 1); }
    else if (e.key === 'ArrowLeft') { e.preventDefault(); go2(Math.round(F.pos) - 1); }
    else if (e.key === 'Escape') flip(-1);
    else if (e.key === 'Enter') { const it = items[Math.round(F.pos)]; if (L.tap === 'menu' && it?.play) flip(F.flip === Math.round(F.pos) ? -1 : Math.round(F.pos)); else if (L.tap === 'play' && it?.play) it.play(); else it?.open(); }
  };
  box.addEventListener('wheel', (e) => { if (Math.abs(e.deltaX) > Math.abs(e.deltaY) || e.shiftKey) { e.preventDefault(); go2(Math.round(F.pos) + Math.sign(e.deltaX || e.deltaY)); } }, { passive: false });
  // Covers of albums, as they're fetched.
  layout();
  requestAnimationFrame(layout); // (once its size is known)
}

// Every Plex playlist (the bottom bar's Playlists; the sidebar lists them itself).
function viewPlaylists() {
  topbar({ icon: 'playlist', title: 'Playlists', actions: `${DELETED.list.length ? `<button class="btn ghost" id="plGone">${ic('undo')}Recently deleted</button>` : ''}<button class="btn" id="plNew">${ic('plus')}New playlist</button>` });
  $('#plNew').onclick = newPlaylist;
  if ($('#plGone')) $('#plGone').onclick = showDeleted;
  // No server: the downloaded ones.
  const offline = !S.plexPlaylists?.length && OFF.playlists.length > 0;
  const pls = offline ? OFF.playlists : S.plexPlaylists || [];
  const again = () => { PL.is = ''; loadPlaylists(); go('playlists', false); };
  if (!pls.length) {
    if (S.settings?.plex?.server_url && PL.is === 'away') emptyState('plex', PL.why ? 'Plex didn\'t send your playlists' : 'Plex can\'t be reached', PL.why ? esc(PL.why) : 'Your playlists show up here once your server answers. Plexora keeps trying.', 'Try again', again);
    else if (S.settings?.plex?.server_url && !S.plexPlaylists) view().innerHTML = '<div class="empty" role="status"><div class="spinner"></div><h2>Waiting for Plex</h2><p>Your playlists show up here as soon as your server answers.</p></div>';
    else if (S.settings?.plex?.server_url) emptyState('playlist', 'No playlists yet', 'Playlists you make here or in Plex show up here.', 'New playlist', newPlaylist);
    else emptyState('plex', 'Connect Plex', 'Your playlists come from your Plex server.', 'Connect Plex', () => go('plex'));
    return;
  }
  const why = PL.is === 'slow' ? 'Plex hasn\'t answered yet' : PL.why ? 'Plex didn\'t send your playlists' : 'Plex can\'t be reached';
  const note = offline ? `${why}: these are your downloaded playlists, which play from this device.` : PL.is ? `${why}: this is your list from last time.${OFF.playlists.length ? ' Downloaded playlists still play.' : ''}` : '';
  view().innerHTML = `${note ? `<p class="muted pl-note" role="status">${note}${PL.is === 'away' ? ' <button class="btn sm" id="plAgain">Try again</button>' : ''}</p>` : ''}
    ${playlistCards(pls)}`;
  bindRoutes(view());
  if ($('#plAgain')) $('#plAgain').onclick = again;
  // Hold a playlist (or right-click it): its menu.
  view().oncontextmenu = (e) => {
    const key = e.target.closest('[data-pl]')?.dataset.pl;
    const p = key && pls.find((x) => x.key === key);
    if (!p) return;
    e.preventDefault();
    contextMenu(e.clientX, e.clientY, [{ head: p.title },
      { icon: 'playlist', label: 'Open', run: () => go(`playlist:${key}`) },
      pinItem({ t: 'playlist', id: key, name: p.title }),
      ...(offline || PL.is === 'away' ? [] : [{ icon: 'edit', label: 'Rename…', run: () => renamePlaylist(p) }, '-', { icon: 'trash', label: 'Delete playlist…', run: () => deletePlaylist(p) }]),
    ]);
  };
}
// Playlist cards (Playlists, Library's Downloaded); a downloaded one has a mark on its cover.
function playlistCards(pls, sub = (p) => `${plural(p.count, 'track')} • ${fmtLong(p.duration)}`) {
  return `<div class="hcards">${pls.map((p) => `<div class="hcard" data-route="playlist:${esc(p.key)}" data-pl="${esc(p.key)}" tabindex="0"><div class="tile"${bgArt(p.art_url)}>${p.art_url ? '' : ic('playlist')}${offlineOf(p.key) ? `<span class="dl-badge" title="Downloaded">${ic('download')}</span>` : ''}</div><div style="min-width:0"><b class="ellipsis">${esc(p.title)}</b><span>${sub(p)}</span></div></div>`).join('')}</div>`;
}
function bindRoutes(root) {
  $$('[data-route]', root).forEach((el) => {
    el.onclick = () => go(el.dataset.route);
    el.onkeydown = (e) => { if (e.key === 'Enter') go(el.dataset.route); };
  });
}

