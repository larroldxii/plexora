'use strict';
/* Plex Hub's page, part 2 of 15 (index.html loads them in order): page routing, the top bar, the sidebar and the activity bar. */
/* ---------- router, top bar, sidebar ---------- */
// pos: how far each page of the history was scrolled, so Back returns to the same spot (e.g. the
// album opened from far down the Albums page); cur: the history entry showing.
const R = { hist: [], idx: -1, pos: [], cur: -1 };
function go(route, push = true) {
  if (R.cur >= 0 && R.hist[R.cur] === S.route) R.pos[R.cur] = $('#main').scrollTop;
  if (push && R.hist[R.idx] !== route) {
    R.hist = R.hist.slice(0, R.idx + 1);
    R.pos = R.pos.slice(0, R.idx + 1);
    R.hist.push(route);
    R.idx = R.hist.length - 1;
  }
  R.cur = R.idx;
  const pos = push ? 0 : R.pos[R.idx] || 0;
  S.route = route;
  S.onScroll = null;
  if (S.io) S.io.disconnect();
  closeMenu();
  closeDrawer();
  toggleNav(false);
  renderNav();
  $('#main').scrollTop = 0;
  document.body.classList.remove('ar-on', 'ar-solid', 'hb-on', 'hb-solid'); // artist and album pages, and Home's banner, float the top bar over their backdrop (viewArtist, viewAlbum, viewHome)
  bannerAdjustDone(); // the banner's height slider, if it's out: kept
  // Each page sets its own handlers on the page area: none of the last page's are left on it.
  const pv = view();
  pv.onclick = pv.onchange = pv.oninput = pv.onkeydown = pv.oncontextmenu = pv.onpointerdown = null;
  const i = route.indexOf(':');
  const name = i < 0 ? route : route.slice(0, i);
  const arg = i < 0 ? '' : route.slice(i + 1);
  const out = (VIEWS[name] || VIEWS.home)(arg);
  if (pos) {
    // Back to where it was (again once a page that loads its content has it).
    const restore = () => { if (S.route === route && R.cur === R.idx) $('#main').scrollTop = pos; };
    restore();
    if (out?.then) out.then(restore, () => {});
  }
  return out;
}
function back() { if (R.idx > 0) { R.idx--; go(R.hist[R.idx], false); } }
function fwd() { if (R.idx < R.hist.length - 1) { R.idx++; go(R.hist[R.idx], false); } }
document.addEventListener('mouseup', (e) => { if (e.button === 3) back(); if (e.button === 4) fwd(); });

function topbar({ icon, art = '', parent = '', title, actions = '', search = false }) {
  const tb = $('#topbar');
  tb.innerHTML = `
    <button class="iconbtn navtoggle" id="tbMenu" aria-label="Menu">${ic('menu')}</button>
    <div class="navbtns">
      <button class="iconbtn" id="tbBack" aria-label="Back" ${R.idx > 0 ? '' : 'aria-disabled="true"'}>${ic('back')}</button>
      <button class="iconbtn" id="tbFwd" aria-label="Forward" ${R.idx < R.hist.length - 1 ? '' : 'aria-disabled="true"'}>${ic('fwd')}</button>
    </div>
    <div class="crumb"><div class="tile"${bgArt(art)}>${art ? '' : ic(icon)}</div><div class="txt">${parent ? `<div class="parent">${esc(parent)}</div>` : ''}<div class="title">${esc(title)}</div></div></div>
    <div class="grow"></div>
    <div class="actions">${search ? `<label class="search">${ic('search')}<input class="qi" id="tbSearch" placeholder="Search" value="${esc(S.q)}" aria-label="Search"></label>` : ''}${actions}</div>`;
  $('#tbBack').onclick = back;
  $('#tbFwd').onclick = fwd;
  $('#tbMenu').onclick = () => toggleNav(true);
  // With the bottom bar, a page it has a button for doesn't repeat its name up here (the lit button
  // says where you are), and on a phone one with no buttons up here has no top bar at all. A page
  // within one (a playlist, an album, a genre) keeps its name.
  tb.classList.toggle('top-level', !!BAR_ITEMS[S.route]);
  tb.classList.toggle('no-actions', !search && !actions);
  tb.classList.remove('tb-big'); // (the Library page's big name; it adds it back)
  return tb;
}

function renderNav() {
  const r = S.route || 'home';
  const item = (route, icon, label, extra = '') => `<button class="nav-item ${r === route ? 'active' : ''}" data-route="${esc(route)}">${ic(icon)}<span class="lbl">${esc(label)}</span>${extra}</button>`;
  const ready = S.importGroups.filter((g) => g.ready).length;
  // Entries can be hidden on the Customize page; Home, Customize and Settings always show.
  const shown = (id) => !CUSTOM.nav.includes(id);
  let h = item('home', 'home', 'Home');
  const lib = [['library', 'library', 'Browse'], ['albums', 'album', 'Albums'], ['artists', 'artist', 'Artists'], ['tracks', 'tracks', 'Tracks']].filter(([id]) => shown(id));
  if (lib.length) h += `<div class="nav-label">Library</div>${lib.map(([id, icon, label]) => item(id, icon, label)).join('')}`;
  if (shown('playlists')) {
    h += `<div class="nav-label">Playlists<button id="navPlAdd" title="New Plex playlist from albums" aria-label="New playlist">${ic('plus')}</button></div>`;
    // No server: the downloaded ones.
    const pls = S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists;
    if (pls.length) {
      h += pls.slice(0, 40).map((p) => `<button class="nav-item ${r === `playlist:${p.key}` ? 'active' : ''}" data-route="playlist:${esc(p.key)}"><span class="thumb"${bgArt(p.art_url)}>${p.art_url ? '' : ic('playlist')}</span><span class="lbl">${esc(p.title)}</span></button>`).join('');
    } else {
      h += `<button class="nav-item" data-route="plex"><span class="thumb">${ic('plex')}</span><span class="lbl dim">${S.settings?.plex?.server_url ? 'No playlists yet' : 'Connect Plex'}</span></button>`;
    }
  }
  // Devices, Import and Cleanup work on files: Windows only.
  const devices = !IS_ANDROID && shown('devices');
  if (devices) h += `<div class="nav-label">Devices<button id="navDevAdd" title="Add export folder" aria-label="Add export folder">${ic('plus')}</button></div>`;
  if (!devices) { /* no players to plug in, or hidden */ } else if (S.devices.length) {
    h += S.devices.map((d) => {
      const name = deviceConfig(d).name;
      const used = d.total ? Math.round((100 * (d.total - d.free)) / d.total) : 0;
      const showCap = d.total && !d.folder_target;
      return `<div class="nav-dev"><button class="nav-item ${r === `device:${d.key}` ? 'active' : ''}" data-route="device:${esc(d.key)}" title="${esc(d.root)}"><span class="thumb">${ic(d.folder_target ? 'folder' : 'device')}</span><span class="lbl">${esc(name)}</span>${showCap ? `<span class="meta">${fmtBytes(d.free)}</span>` : ''}</button>${showCap ? `<div class="cap"><div style="width:${used}%"></div></div>` : ''}</div>`;
    }).join('');
  } else {
    h += '<div class="nav-item dim" style="cursor:default"><span class="lbl">Plug in a player</span></div>';
  }
  h += '<div class="side-spacer"></div>';
  if (!IS_ANDROID) {
    if (shown('import')) h += item('import', 'import', 'Import', ready ? `<span class="badge">${ready}</span>` : '');
    if (shown('cleanup')) h += item('cleanup', 'cleanup', 'Cleanup');
  }
  if (shown('friends')) h += item('friends', 'users', 'Friends');
  if (shown('stats')) h += item('stats', 'chart', 'Your stats');
  if (shown('plex')) h += item('plex', 'plex', 'Plex');
  h += item('customize', 'palette', 'Customize') + item('settings', 'settings', 'Settings');
  const nav = $('#nav');
  nav.innerHTML = h;
  $$('[data-route]', nav).forEach((b) => (b.onclick = () => go(b.dataset.route)));
  if ($('#navPlAdd')) $('#navPlAdd').onclick = newPlaylistHint;
  if ($('#navDevAdd')) $('#navDevAdd').onclick = addFolderTarget;
  renderBar();
}
function newPlaylistHint() {
  go('albums');
  toast(NARROW() ? 'Long-press an album, then choose New Plex playlist.' : 'Select albums with the circle on each cover, then choose Create Plex playlist.');
}

/* The bottom bar (the Customize page's Navigation: Bottom bar): the chosen pages as buttons, an icon
   with its name under it, floating above the player bar; the page's own button is lit. Its look
   follows the navigation's (solid, black or clear glass). [icon, name, Windows only, name on the
   Customize page] */
const BAR_ITEMS = {
  home: ['home', 'Home'], library: ['library', 'Library', false, 'Library (genres, years, moods, downloads...)'],
  albums: ['album', 'Albums'], artists: ['artist', 'Artists'], tracks: ['tracks', 'Tracks'],
  playlists: ['playlist', 'Playlists'], downloads: ['download', 'Downloads', false, 'Downloads (playlists kept on this device)'],
  friends: ['users', 'Friends', false, 'Friends (sharing and listening together)'],
  stats: ['chart', 'Stats', false, 'Your stats (and the year\'s recap)'],
  nowplaying: ['queue', 'Playing', false, 'Now playing (the full-screen player)'],
  plex: ['plex', 'Plex'], import: ['import', 'Import', true], cleanup: ['cleanup', 'Cleanup', true],
  customize: ['palette', 'Customize'], settings: ['settings', 'Settings'], menu: ['menu', 'Menu', false, 'Menu (everything in the sidebar)'],
};
const barShown = (x) => BAR_ITEMS[x.id] && !(IS_ANDROID && BAR_ITEMS[x.id][2]);
// Bar buttons whose page goes by another name.
const BAR_ROUTE = { downloads: 'browse:downloaded' };
function renderBar() {
  const el = $('#navbar');
  const items = CUSTOM.navStyle === 'bar' ? CUSTOM.bar.filter((x) => x.on && barShown(x)) : [];
  // The top bar's ☰ gives way to the bar: Menu stays on it unless Settings or Customize is, so the
  // rest (and the way back to these settings) is never out of reach.
  if (items.length && !items.some((x) => ['menu', 'settings', 'customize'].includes(x.id))) items.push({ id: 'menu', on: true });
  el.classList.toggle('hidden', !items.length);
  el.classList.toggle('nolabels', !CUSTOM.barLabels);
  el.classList.toggle('many', items.length > 6); // (a little closer together, to fit a phone)
  el.classList.remove('nb-s', 'nb-l');
  if (CUSTOM.barSize !== 'm') el.classList.add(`nb-${CUSTOM.barSize}`);
  const r = S.route || 'home';
  // An album, artist or playlist lights the button of the page it's from; a genre, year... Library's
  // (the downloads Downloads', when it's on the bar).
  const dl = items.some((x) => x.id === 'downloads');
  const lit = (id) => (id === 'downloads' ? r === BAR_ROUTE.downloads
    : r === id || r.startsWith(`${id.slice(0, -1)}:`) || (id === 'library' && r.startsWith('browse:') && !(dl && r === BAR_ROUTE.downloads)));
  el.innerHTML = items.map(({ id }) => {
    const [icon, label] = BAR_ITEMS[id];
    const on = lit(id);
    return `<button class="nb-item ${on ? 'on' : ''}" data-bar="${id}" title="${esc(label)}" aria-label="${esc(label)}"${on ? ' aria-current="page"' : ''}>${ic(icon)}<span>${esc(label)}</span></button>`;
  }).join('');
  $$('[data-bar]', el).forEach((b) => (b.onclick = () => {
    const id = b.dataset.bar;
    if (id === 'menu') toggleNav(true);
    else if (id === 'nowplaying') { if (curTrack()) openNowPlaying(); else toast('Nothing is playing yet.'); }
    else go(BAR_ROUTE[id] || id);
  }));
}

/* ---------- dock: background activity ---------- */
const JOB_TITLES = {
  scan: 'Scanning library', plexlib: 'Refreshing from Plex', sync: 'Syncing', import: 'Importing',
  folderart: 'Writing folder.jpg', organize: 'Organizing files',
  covers: 'Finding bigger covers', coverapply: 'Upgrading covers', coverplex: 'Sending covers to Plex',
  export: 'Exporting playlist', spotify: 'Copying to Spotify', spotifyauth: 'Waiting for Spotify sign-in',
};
function renderActivity() {
  const el = $('#activity');
  const p = S.job;
  if (!p) { el.classList.add('hidden'); el.innerHTML = ''; return; }
  const indet = !p.total;
  const pct = indet ? 0 : Math.min(100, (100 * p.done) / p.total);
  const title = p.job === 'sync' && S.jobLabel ? `Syncing ${S.jobLabel}` : JOB_TITLES[p.job] || 'Working';
  const file = p.current ? p.current.split(/[\\/]/).pop() : '';
  el.classList.remove('hidden');
  el.innerHTML = `<div class="spinner"></div><div class="lbl"><b>${esc(title)}</b><span title="${esc(p.current || '')}">${esc([p.phase, file].filter(Boolean).join(': '))}</span></div>
    <div class="bar ${indet ? 'indet' : ''}"><div style="width:${pct}%"></div></div>
    <span class="count">${indet ? (p.done ? p.done.toLocaleString() : '') : `${p.done.toLocaleString()} / ${p.total.toLocaleString()}`}</span>
    <button class="btn sm ghost" id="acStop">Stop</button>`;
  $('#acStop').onclick = () => { invoke('cancel_job'); toast('Stopping after the current file…'); };
}

function renderDock() {
  const d = $('#dock');
  const t = curTrack();
  if (t) {
    const fmt = P.fallback ? 'MP3 320 (converted by Plex)' : fmtFormat(t);
    const liked = ratingOf(t) >= 9;
    const stars = starsOn() && t.key;
    d.innerHTML = `
      <div class="now"><div class="tile open" id="pArt" title="Full screen" style="${t.art_url ? `background-image:url('${esc(t.art_url)}')` : ''}">${t.art_url ? '' : ic('tracks')}</div>
        <div style="min-width:0"><b>${esc(t.title)}${stars ? '' : `<button class="like ${liked ? 'on' : ''}" id="pLike" title="${liked ? 'Unlike' : 'Like'}" aria-label="Like">${ic('heart')}</button>`}</b><span>${CAST.on ? `<em class="dk-cast">${ic('cast')}${esc(CAST.player.name)}</em>` : ''}${esc(t.artist)}</span>
        <div class="dk-sub"><span class="fmt ${isHires(t) ? 'hr' : ''}">${esc(fmt)}</span>${stars ? starsHtml(t.key, ratingOf(t), true) : ''}${t.dj ? `<em class="djtag" title="Picked by the Guest DJ (${esc(djName(t.dj))})">DJ</em>` : ''}</div></div></div>
      <div class="mid">
        <div class="btns">
          <button class="ctl ${P.shuffle ? 'on' : ''}" id="pShuf" title="Shuffle" aria-label="Shuffle">${ic('shuffle')}</button>
          <button class="ctl" id="pPrev" title="Previous" aria-label="Previous">${ic('prev')}</button>
          <button class="round" id="pPlay" title="Play or pause (Space)" aria-label="Play or pause">${ic(P.audio.paused ? 'play' : 'pause')}</button>
          <button class="ctl" id="pNext" title="Next" aria-label="Next">${ic('next')}</button>
          <button class="ctl ${P.repeat !== 'off' ? 'on' : ''}" id="pRep" title="Repeat: ${P.repeat}" aria-label="Repeat">${ic(P.repeat === 'one' ? 'repeat1' : 'repeat')}</button>
        </div>
        <div class="prog"><span id="pCur">${fmtDur(P.audio.currentTime)}</span><div class="track seek" id="pSeek"><div id="pFill"></div></div><span id="pDur">${fmtDur(trackDuration())}</span></div>
      </div>
      <div class="right">
        <button class="ctl ${DJ.mode !== 'off' ? 'on' : ''}" id="pDj" title="Guest DJ: ${esc(djName())}" aria-label="Guest DJ">${ic('dj')}</button>
        <button class="ctl" id="pQueue" title="Queue" aria-label="Queue">${ic('queue')}</button>
        <button class="ctl ${CAST.on ? 'on' : ''}" id="pCast" title="${CAST.on ? `Playing on ${esc(CAST.player.name)}` : 'Play on another Plex player'}" aria-label="Play on another player">${ic('cast')}</button>
        <button class="ctl desktop-only ${OUT.id ? 'on' : ''}" id="pOut" title="Output: ${esc(OUT.label || 'System default')}" aria-label="Choose audio output">${ic('output')}</button>
        <span class="vol">${ic('volume')}<input type="range" id="pVol" min="0" max="1" step="0.01" value="${P.audio.volume}" aria-label="Volume"></span>
        <button class="ctl" id="pLyr" title="Lyrics (full screen)" aria-label="Lyrics">${ic('lyrics')}</button>
        <button class="ctl" id="pFull" title="Full screen" aria-label="Full screen">${ic('expand')}</button>
      </div>`;
    $('#pPlay').onclick = togglePlay;
    $('#pPrev').onclick = prevTrack;
    $('#pNext').onclick = () => nextTrack(false);
    $('#pShuf').onclick = toggleShuffle;
    $('#pRep').onclick = cycleRepeat;
    $('#pQueue').onclick = openQueue;
    $('#pDj').onclick = (e) => djMenu(e.currentTarget);
    $('#pOut').onclick = (e) => outputMenu(e.currentTarget);
    $('#pCast').onclick = castPanel;
    $('#pVol').oninput = (e) => setVolume(e.target.value);
    if ($('#pLike')) $('#pLike').onclick = toggleLike;
    $('#pFull').onclick = openNowPlaying;
    $('#pLyr').onclick = openLyrics;
    $('#pArt').onclick = openNowPlaying;
    // Mini player (phones, and above the bottom bar): a tap anywhere on the song opens the full-screen player.
    $('.now', d).onclick = (e) => { if ((NARROW() || CUSTOM.navStyle === 'bar') && !e.target.closest('button, .stars')) openNowPlaying(); };
    bindSeek($('#pSeek'));
    updateProgress();
    glassTint();
    if (NP.open) renderNowPlaying();
    else sheetRepaint(); // the full-screen player going into the bar: the bar's song stays hidden under it
    return;
  }
  glassTint();
  if (NP.open) closeNowPlaying();
  const tracks = S.albums.reduce((n, a) => n + a.tracks, 0);
  const size = S.albums.reduce((n, a) => n + a.size, 0);
  const recent = recentAlbums(40).find((a) => a.has_art);
  const art = recent && S.art.get(recent.id);
  const player = S.devices.find((x) => x.connected && !x.folder_target);
  const canPlay = !!S.settings?.plex?.section_key;
  d.innerHTML = `
    <div class="now"><div class="tile" style="${art ? `background-image:url('${esc(art)}')` : ''}">${art ? '' : ic('album')}</div>
      <div style="min-width:0"><b>${S.source !== 'none' ? 'Nothing playing' : 'No library yet'}</b><span>${S.albums.length ? `${plural(S.albums.length, 'album')} • ${plural(tracks, 'track')}${size ? ` • ${fmtBytes(size)}` : ''}` : S.source !== 'none' ? 'No albums yet' : IS_ANDROID ? 'Connect Plex to get started' : 'Choose your library folder to get started'}</span></div></div>
    <div class="mid">
      <div class="btns"><button class="ctl" disabled aria-hidden="true">${ic('shuffle')}</button><button class="ctl" disabled aria-hidden="true">${ic('prev')}</button>
        <button class="round" id="dkPlay" title="${canPlay ? 'Shuffle your library' : 'Connect Plex to play music'}" aria-label="Shuffle library" ${S.albums.length ? '' : 'disabled'}>${ic('play')}</button>
        <button class="ctl" disabled aria-hidden="true">${ic('next')}</button><button class="ctl" disabled aria-hidden="true">${ic('repeat')}</button></div>
      <div class="prog"><span>0:00</span><div class="track"><div></div></div><span>0:00</span></div>
    </div>
    <div class="right">${player ? `<button class="btn" id="dkSync">${ic('device')}Sync ${esc(deviceConfig(player).name)}</button>` : ''}</div>`;
  $('#dkPlay').onclick = shuffleLibrary;
  const sync = $('#dkSync');
  if (sync) sync.onclick = () => go(`device:${player.key}`);
}

async function runJob(job, fn, label = '') {
  S.running = true;
  S.jobLabel = label;
  S.job = { job, phase: 'Starting…', done: 0, total: 0, current: '' };
  renderActivity();
  try {
    return await fn();
  } finally {
    S.running = false;
    S.job = null;
    S.jobLabel = '';
    renderActivity();
    if (!curTrack()) renderDock();
  }
}

/* ---------- audio engine ----------
   Music plays in Plex Hub's own audio engine (core/src/player), not in this page: songs follow
   each other with no gap or with sweet fades, and surround plays on its own speakers. This object
   stands in for an <audio> element so the player code below reads as before. It mirrors the
   engine's status ("player" events, a few times a second) and fills in the time between them. */
class EngineAudio extends EventTarget {
  constructor() {
    super();
    this.s = { id: 0, state: 'idle', pos: 0, dur: 0 };
    this.at = performance.now();
    this.want = false; // play pressed (the button changes straight away)
    this.vol = 1;
    this.error = null;
    this.seeking = null; // { t, at }: a seek on its way to the engine
    listen('player', (e) => this.status(e.payload));
  }
  get paused() { return !this.want; }
  get duration() { return this.s.dur > 0 ? this.s.dur : NaN; }
  get currentTime() {
    if (this.seeking) return this.seeking.t;
    const s = this.s;
    const live = s.state === 'playing' ? (performance.now() - this.at) / 1000 : 0;
    return Math.max(0, Math.min(s.dur > 0 ? s.dur : Infinity, s.pos + live));
  }
  set currentTime(t) {
    t = Math.max(0, +t || 0);
    this.seeking = { t, at: performance.now() };
    invoke('player_seek', { pos: t }).catch(() => {});
    this.emit('timeupdate');
  }
  get volume() { return this.vol; }
  set volume(v) {
    this.vol = Math.max(0, Math.min(1, +v));
    invoke('player_volume', { volume: this.vol }).catch(() => {});
  }
  emit(type) { this.dispatchEvent(new Event(type)); }
  // A song, ready to play from `start` seconds (playing at once when `play`).
  load(req, start = 0, play = true, next = null) {
    this.error = null;
    this.want = play;
    this.seeking = null;
    this.s = { ...this.s, id: req.id, state: 'loading', pos: start, dur: req.duration || 0 };
    this.at = performance.now();
    invoke('player_load', { req, start, play, next }).catch(() => {});
    this.emit(play ? 'play' : 'pause');
    this.emit('timeupdate');
  }
  play() {
    this.want = true;
    invoke('player_play').catch(() => {});
    this.emit('play');
    return Promise.resolve();
  }
  pause() {
    this.want = false;
    invoke('player_pause').catch(() => {});
    this.emit('pause');
  }
  stop() {
    this.want = false;
    this.s = { id: 0, state: 'idle', pos: 0, dur: 0 };
    invoke('player_stop').catch(() => {});
    this.emit('pause');
  }
  status(s) {
    const prev = this.s;
    // Until the engine reports the seek, keep showing where it's going.
    if (this.seeking && (s.id !== prev.id || Math.abs(s.pos - this.seeking.t) < 1.5 || performance.now() - this.seeking.at > 1500)) this.seeking = null;
    this.s = s;
    this.at = performance.now();
    if (s.id !== prev.id && s.id) this.emit('advance');
    if (s.state === 'error' && (prev.state !== 'error' || s.id !== prev.id)) {
      this.error = { message: s.error };
      this.want = false;
      this.emit('error');
    }
    if (s.state === 'ended' && prev.state !== 'ended') { this.want = false; this.emit('ended'); }
    if (s.state === 'playing' && prev.state !== 'playing') this.emit('playing');
    if (s.converted !== prev.converted || s.format !== prev.format || s.dur !== prev.dur) this.emit('loadedmetadata');
    this.emit('timeupdate');
  }
}
/* While casting (see "casting" further down), this stands in for the engine instead: it shows what
   the other player says it's playing, filling in the time between its reports, and sends it play,
   pause, seeks and the volume. */
class CastAudio extends EventTarget {
  constructor() {
    super();
    this.s = { id: 0, state: 'idle', pos: 0, dur: 0 };
    this.at = performance.now();
    this.want = false;
    this.vol = 1;
    this.error = null;
    this.seeking = null;
    this.hold = 0; // until then, play/pause shows what was pressed (the player's next report may predate it)
    this.volAt = 0;
  }
  get paused() { return !this.want; }
  get duration() { return this.s.dur > 0 ? this.s.dur : NaN; }
  get currentTime() {
    if (this.seeking) return this.seeking.t;
    const s = this.s;
    const live = s.state === 'playing' ? (performance.now() - this.at) / 1000 : 0;
    return Math.max(0, Math.min(s.dur > 0 ? s.dur : Infinity, s.pos + live));
  }
  set currentTime(t) {
    t = Math.max(0, +t || 0);
    this.seeking = { t, at: performance.now() };
    castCmd('seekTo', { offset: String(Math.round(t * 1000)) });
    this.emit('timeupdate');
  }
  get volume() { return this.vol; }
  set volume(v) {
    this.vol = Math.max(0, Math.min(1, +v || 0));
    this.volAt = performance.now();
    castVolume(this.vol);
  }
  emit(type) { this.dispatchEvent(new Event(type)); }
  // A song just sent: what it should be doing, until the player says.
  reset(pos, dur, playing = true) {
    this.s = { id: CAST.session, state: playing ? 'loading' : 'paused', pos, dur };
    this.at = performance.now();
    this.seeking = null;
    this.want = playing;
    this.hold = performance.now() + 4000;
    this.emit(playing ? 'play' : 'pause');
    this.emit('timeupdate');
  }
  load() { /* songs go over as a play queue (castLoad) */ }
  play() {
    // Stopped there (the end of the queue, or stopped on the player itself): send the song again.
    if (this.s.state === 'stopped') castQueue(this.currentTime);
    else { this.press(true); castCmd('play'); }
    return Promise.resolve();
  }
  pause() { this.press(false); castCmd('pause'); }
  stop() { this.press(false); castCmd('stop'); }
  press(on) {
    this.want = on;
    this.hold = performance.now() + 2500;
    this.emit(on ? 'play' : 'pause');
  }
  // The player's report (a "cast" event).
  status(st) {
    const now = performance.now();
    const pos = (st.time || 0) / 1000;
    if (this.seeking && (Math.abs(pos - this.seeking.t) < 2 || now - this.seeking.at > 3000)) this.seeking = null;
    const state = st.state === 'buffering' ? 'loading' : st.state || 'stopped';
    this.s = { id: CAST.session, state, pos, dur: (st.duration || 0) / 1000 || this.s.dur };
    this.at = now;
    if (typeof st.volume === 'number' && now - this.volAt > 3000) {
      this.vol = st.volume / 100;
      $$('#pVol, #npVol, #castVol').forEach((i) => { if (document.activeElement !== i) i.value = this.vol; });
    }
    const playing = state === 'playing' || state === 'loading';
    if (now > this.hold && playing !== this.want) { this.want = playing; this.emit(playing ? 'play' : 'pause'); }
    this.emit('timeupdate');
  }
}

