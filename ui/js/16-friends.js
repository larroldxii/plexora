'use strict';
/* Plexora's page, part 16 of 16 (index.html loads them in order): sharing and listening together. */
/* =====================================================================
   FRIENDS: sharing and listening together (core/src/together.rs)
   =====================================================================
   Friends are the people your Plex server is shared with (only its owner sees them). A song, album
   or playlist shared with one shows up in their Plex apps as a playlist ("From Sam: …").
   Listening together: the owner hosts. A playlist "Listening with Sam" in each listener's account
   carries what's playing in its description (TG.host writes it as the music changes, and every few
   seconds); a listener's Plexora, playing from the same server, reads it every two seconds and plays
   along (TG.follow), checking in now and then so the host sees who's there. */
const TOGETHER_PREFIX = 'Listening with ';
const FRIEND_HEARD = 45000; // a listener counts as there if they checked in this recently (ms)
const TG_STALE = 25000; // a session whose host hasn't written for this long has stopped (ms)

async function friendsLoad(force = false) {
  if (!force && FRIENDS.list && Date.now() - FRIENDS.at < 300000) return FRIENDS.list;
  if (!FRIENDS.loading) {
    FRIENDS.loading = invoke('plex_friends')
      .then((l) => { FRIENDS.list = l || []; FRIENDS.error = ''; FRIENDS.at = Date.now(); return FRIENDS.list; })
      .catch((e) => { FRIENDS.error = String(e); return FRIENDS.list; })
      .finally(() => { FRIENDS.loading = null; });
  }
  return FRIENDS.loading;
}
const friendAvatar = (f) => `<span class="fr-av">${f.thumb ? `<img src="${esc(f.thumb)}" alt="" loading="lazy">` : esc(((f.name || '?').trim()[0] || '?').toUpperCase())}</span>`;
const fromMe = () => `From ${meName()}`;

/* ---------- sharing ---------- */
// Share with a friend: { title, song (one song, added to their "From …" playlist), keys: () => keys }.
async function shareWithFriend(what) {
  const m = modal(`Share "${what.title}"`, '<div class="fr-pick" id="frPick"><p class="muted"><span class="spinner sm"></span> Finding your friends…</p></div>', '<button class="btn ghost" data-close>Cancel</button>');
  m.classList.add('fr-share');
  const list = await friendsLoad();
  const box = $('#frPick', m);
  if (!box || S.modal?.[1] !== m) return;
  if (!list) { box.innerHTML = `<p class="muted">${esc(FRIENDS.error || 'Couldn\'t get your friends from Plex.')}</p>`; return; }
  if (!list.length) { box.innerHTML = '<p class="muted">Your Plex server isn\'t shared with anyone yet. Share it from Plex (Settings › Manage Library Access) and they show up here.</p>'; return; }
  const title = what.song ? fromMe() : `${fromMe()}: ${what.title}`;
  box.innerHTML = `<p class="muted small fr-pick-note">${what.song ? `Added to their playlist "${esc(title)}"` : `A new playlist in their Plex, "${esc(title)}"`}, in all their Plex apps.</p>
    ${list.map((f) => `<button class="fr-row fr-pickrow" data-share="${esc(f.id)}">${friendAvatar(f)}<span class="fr-name"><b>${esc(f.name)}</b>${f.home ? '<small>Plex Home</small>' : ''}</span><span class="fr-go">${ic('share')}</span></button>`).join('')}`;
  box.onclick = async (e) => {
    const b = e.target.closest('[data-share]');
    if (!b || b.disabled) return;
    const f = list.find((x) => x.id === b.dataset.share);
    const go = $('.fr-go', b);
    const undo = () => { b.disabled = false; go.innerHTML = ic('share'); };
    b.disabled = true;
    go.innerHTML = '<span class="spinner sm"></span>';
    let keys = [];
    try { keys = ((await what.keys()) || []).filter((k) => /^\d+$/.test(k || '')); } catch { /* none */ }
    if (!keys.length) { toast('Only songs from your Plex library can be shared.', 'warn'); undo(); return; }
    try { await call('plex_share', { friend: f.id, title, keys, append: !!what.song }); } catch { undo(); return; }
    if (S.modal?.[1] === m) closeModal();
    toast(`Shared with ${f.name}: it's in their Plex as "${title}".`, 'ok', 7000);
  };
}
const shareSong = (t) => shareWithFriend({ title: t.title, song: true, keys: () => [t.key] });
const canShare = (t) => /^\d+$/.test(t?.key || '');

/* ---------- listening together: hosting ---------- */
function tgState(end = false) {
  const h = TG.host;
  const base = { plexhub: 1, host: meName(), n: ++h.n, at: Date.now() };
  if (end) return { ...base, end: true };
  const t = curTrack();
  const key = canShare(t) ? t.key : '';
  const nx = P.next?.track;
  return {
    ...base, key, title: t?.title || '', artist: t?.artist || '',
    pos: Math.round((P.audio.currentTime || 0) * 10) / 10, playing: !!key && !P.audio.paused, next: canShare(nx) ? nx.key : '',
  };
}
// The state to every listener (one write at a time; changes meanwhile go in the next one).
function tgPush() {
  const h = TG.host;
  if (!h) return;
  if (h.busy) { h.again = true; return; }
  h.busy = true;
  h.again = false;
  invoke('together_push', { targets: h.targets, stateJson: JSON.stringify(tgState()) })
    .then((heard) => { for (const [id, at] of heard || []) h.heard[id] = at; tgChip(); if (S.route === 'friends') drawFriends(); })
    .catch(() => {})
    .finally(() => { h.busy = false; if (h.again && TG.host === h) tgPush(); });
}
const tgSoon = debounce(() => tgPush(), 300);
// Starts a session with these friends (or adds them to the one running). True when it's on.
async function tgStart(ids) {
  const t = curTrack();
  if (!canShare(t)) { toast('Play a song from your Plex library first, then start listening together.', 'warn', 6000); return false; }
  if (TG.follow) tgLeave('');
  ids = ids.filter((id) => !TG.host?.targets.some(([f]) => f === id));
  if (!ids.length) return true;
  const fresh = !TG.host;
  // Counted from the time, so a session started again after a restart is newer than the last one.
  if (fresh) TG.host = { targets: [], n: Date.now(), heard: {}, timer: 0, busy: false, again: false };
  const h = TG.host;
  let got = [];
  try {
    got = await call('together_open', { friends: ids, title: `${TOGETHER_PREFIX}${meName()}`, key: t.key, stateJson: JSON.stringify(tgState()) });
  } catch { if (fresh) TG.host = null; tgChip(); return false; }
  if (TG.host !== h) return false;
  h.targets.push(...got);
  if (!h.targets.length) { TG.host = null; tgChip(); return false; }
  if (!h.timer) h.timer = setInterval(tgPush, 5000);
  tgSave();
  tgChip();
  const names = got.map(([id]) => FRIENDS.list?.find((f) => f.id === id)?.name).filter(Boolean);
  const missed = ids.length - got.length;
  toast(`${names.length ? names.join(', ') : 'Your friends'} can listen along now: Plexora on their phone invites them.${missed ? ` ${plural(missed, 'friend')} couldn't be reached.` : ''}`, 'ok', 8000);
  if (S.route === 'friends') drawFriends();
  return true;
}
function tgStop() {
  const h = TG.host;
  if (!h) return;
  clearInterval(h.timer);
  const end = JSON.stringify(tgState(true));
  TG.host = null;
  tgSave();
  invoke('together_close', { targets: h.targets, stateJson: end }).catch(() => {});
  tgChip();
  if (S.route === 'friends') drawFriends();
}
// The session's playlists, kept for the next start: if the app closed mid-session, they're tidied.
function tgSave() {
  try { localStorage.setItem('mh-together', JSON.stringify(TG.host ? TG.host.targets : [])); } catch { /* this session */ }
}
function tgTidy() {
  let left = [];
  try { left = JSON.parse(localStorage.getItem('mh-together') || '[]'); } catch { /* none */ }
  if (!Array.isArray(left) || !left.length || TG.host) return;
  try { localStorage.removeItem('mh-together'); } catch { /* ignore */ }
  invoke('together_close', { targets: left, stateJson: JSON.stringify({ plexhub: 1, n: Date.now(), at: Date.now(), end: true }) }).catch(() => {});
}
// Who to invite: everyone, to start with.
function tgPickStart() {
  const list = FRIENDS.list || [];
  const m = modal('Listen together', `<p class="muted small" style="margin-top:0">They get an invite in Plexora on their phone, and hear what you play as you play it.</p>
    <div class="fr-list">${list.map((x) => `<label class="fr-row fr-check"><input type="checkbox" value="${esc(x.id)}" checked>${friendAvatar(x)}<span class="fr-name"><b>${esc(x.name)}</b>${x.home ? '<small>Plex Home</small>' : ''}</span></label>`).join('')}</div>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="tgGo">Start</button>');
  $('#tgGo', m).onclick = async (e) => {
    const go = e.currentTarget;
    const ids = $$('input[type=checkbox]:checked', m).map((i) => i.value);
    if (!ids.length) { toast('Pick someone to invite.', 'warn'); return; }
    go.disabled = true;
    if (await tgStart(ids)) { if (S.modal?.[1] === m) closeModal(); } else go.disabled = false;
  };
}

/* ---------- listening together: listening along ---------- */
// The sessions you're invited to that are going now.
async function tgInvites() {
  if (!S.settings?.plex?.server_url) return TG.invites;
  const list = await invoke('together_invites').catch(() => null);
  if (!list) return TG.invites;
  const now = Date.now();
  TG.invites = list.map((i) => { let s = null; try { s = JSON.parse(i.state); } catch { /* not one */ } return { ...i, s }; })
    .filter((i) => i.s?.plexhub && !i.s.end && Math.abs(now - i.s.at) < TG_STALE);
  return TG.invites;
}
// Every half minute (and when the app comes back): a new invite is announced, once.
async function tgCheckInvites() {
  if (TG.follow || TG.host || document.hidden || !S.settings?.plex?.server_url) return;
  const list = await tgInvites();
  for (const i of list) {
    if (TG.told.has(i.playlist)) continue;
    TG.told.add(i.playlist);
    toast(`${i.s.host || 'A friend'} is playing music${i.s.title ? `: ${i.s.title}` : ''}. Listen along?`, 'info', 20000, { label: 'Listen', run: () => tgJoin(i) });
  }
  for (const p of [...TG.told]) if (!list.some((i) => i.playlist === p)) TG.told.delete(p); // over: the next one is announced
  if (S.route === 'friends') drawFriends();
}
function tgJoin(inv) {
  if (TG.host) tgStop();
  if (TG.follow) tgLeave('');
  const f = { playlist: inv.playlist, host: inv.s?.host || 'your friend', n: -1, state: inv.s, hold: false, applying: false, loading: '', seekAt: 0, heardAt: 0, busy: false, timer: 0 };
  TG.follow = f;
  TG.told.add(inv.playlist);
  tgChip();
  toast(`Listening along with ${f.host}.`, 'ok', 4000);
  f.timer = setInterval(tgTick, 2000);
  tgTick();
  if (S.route === 'friends') drawFriends();
}
function tgLeave(msg = 'You left the listening session.') {
  const f = TG.follow;
  if (!f) return;
  clearInterval(f.timer);
  TG.follow = null;
  tgChip();
  if (msg) toast(msg, 'info', 6000);
  if (S.route === 'friends') drawFriends();
}
async function tgTick() {
  const f = TG.follow;
  if (!f || f.busy) return;
  f.busy = true;
  try {
    const raw = await invoke('together_read', { playlist: f.playlist });
    if (TG.follow !== f) return;
    if (raw == null) { tgLeave(`${f.host} stopped sharing.`); return; }
    let s;
    try { s = JSON.parse(raw); } catch { return; }
    if (s.end) { tgLeave(`${f.host} stopped sharing.`); return; }
    if (typeof s.n !== 'number' || s.n < f.n) return; // an older state written back with a check-in: the next one is newer
    f.n = s.n;
    f.state = s;
    if (Math.abs(Date.now() - s.at) > TG_STALE) { tgLeave(`${f.host} isn't sharing any more.`); return; }
    if (Date.now() - f.heardAt > 15000) { f.heardAt = Date.now(); invoke('together_heard', { playlist: f.playlist }).catch(() => {}); }
    await tgApply(f, s);
  } catch { /* the server didn't answer: next time */ } finally { f.busy = false; }
}
const tgWant = (s) => Math.max(0, s.playing ? s.pos + (Date.now() - s.at) / 1000 : s.pos);
function tgDo(f, fn) { f.applying = true; try { fn(); } finally { f.applying = false; } }
// Plays along: the host's song (and the one after it, so it follows on without a gap), at their place.
async function tgApply(f, s) {
  if (f.hold) { tgChip(); return; }
  if (!s.key) { // the host is playing something that isn't on the server
    if (!P.audio.paused) tgDo(f, () => P.audio.pause());
    tgChip();
    return;
  }
  if (curTrack()?.key !== s.key) {
    if (f.loading === s.key) return;
    f.loading = s.key;
    let list = null;
    try { list = await invoke('plex_tracks', { keys: [s.key, s.next].filter(Boolean) }); } catch { /* next time */ }
    f.loading = '';
    const st = f.state; // (it may have moved on meanwhile)
    if (TG.follow !== f || f.hold || !list?.length || st.key !== s.key) return;
    tgDo(f, () => {
      playTracks(list, 0, undefined, { offset: tgWant(st), together: true });
      if (!st.playing) P.audio.pause();
    });
    f.seekAt = Date.now();
  } else {
    tgDo(f, () => {
      if (s.playing && P.audio.paused) P.audio.play().catch(() => {});
      else if (!s.playing && !P.audio.paused) P.audio.pause();
      const want = tgWant(s);
      if (Date.now() - f.seekAt > 5000 && Math.abs((P.audio.currentTime || 0) - want) > 2) { P.audio.currentTime = want; f.seekAt = Date.now(); }
    });
  }
  tgChip();
}
// A small pill at the top while listening together: who with, and Leave (or Catch up when paused).
function tgChip() {
  let el = $('#tgChip');
  const f = TG.follow;
  const h = TG.host;
  if (!f && !h) { el?.remove(); return; }
  if (!el) {
    el = document.createElement('div');
    el.id = 'tgChip';
    el.className = 'tg-chip';
    el.setAttribute('role', 'status');
    document.body.append(el);
    el.onclick = (e) => {
      const a = e.target.closest('[data-tg]')?.dataset.tg;
      if (a === 'leave') tgLeave('');
      else if (a === 'catch') { if (TG.follow) { TG.follow.hold = false; TG.follow.seekAt = 0; tgChip(); tgTick(); } }
      else go('friends');
    };
  }
  if (f) {
    el.innerHTML = `${ic('users')}<span class="tg-t">${f.hold ? 'Paused here' : `With ${esc(f.host)}`}</span>${f.hold ? '<button data-tg="catch">Catch up</button>' : ''}<button class="tg-x" data-tg="leave" title="Leave" aria-label="Leave the listening session">${ic('x')}</button>`;
  } else {
    const n = h.targets.filter(([id]) => Date.now() - (h.heard[id] || 0) < FRIEND_HEARD).length;
    el.innerHTML = `${ic('users')}<span class="tg-t">${n ? `${plural(n, 'friend')} listening` : 'Listening together'}</span>`;
  }
}

/* ---------- the Friends page ---------- */
function viewFriends() {
  topbar({ icon: 'users', title: 'Friends', actions: `<button class="btn" id="frAgain">${ic('sync')}Refresh</button>` });
  $('#frAgain').onclick = () => { friendsLoad(true).then(drawFriends); tgInvites().then(drawFriends); };
  drawFriends();
  friendsLoad().then(drawFriends);
  if (!TG.host && !TG.follow) tgInvites().then(drawFriends);
}
function drawFriends() {
  if (S.route !== 'friends') return;
  const list = FRIENDS.list;
  const h = TG.host;
  const f = TG.follow;
  const now = Date.now();
  const invited = (id) => !!h?.targets.some(([x]) => x === id);
  const here = (id) => invited(id) && now - (h.heard[id] || 0) < FRIEND_HEARD;
  const nameOf = (id) => list?.find((x) => x.id === id)?.name || 'A friend';
  const song = (s) => (s?.title ? `${esc(s.title)}${s.artist ? ` · ${esc(s.artist)}` : ''}` : '');
  const card = (title, sub, btn) => `<div class="fr-live"><span class="fr-live-i">${ic('users')}</span><div class="fr-live-t"><b>${title}</b><small>${sub}</small></div>${btn}</div>`;
  let live;
  if (f) live = card(`Listening along with ${esc(f.host)}`, f.hold ? 'Paused here: play to catch up' : song(f.state) || 'Waiting for the music', '<button class="btn" data-fr="leave">Leave</button>');
  else if (h) {
    const who = h.targets.map(([id]) => `${esc(nameOf(id))} <span class="pill ${here(id) ? 'ok' : ''}">${here(id) ? 'listening' : 'invited'}</span>`).join(' ');
    live = card('Listening together', `They hear what you play, as you play it. ${who}`, '<button class="btn" data-fr="stop">Stop</button>');
  } else if (TG.invites.length) {
    live = TG.invites.map((i) => card(`${esc(i.s.host || 'A friend')} is playing music`, song(i.s) || 'Now', `<button class="btn primary" data-join="${esc(i.playlist)}">Listen along</button>`)).join('');
  } else if (list?.length) {
    live = card('Listen together', 'Your friends hear what you play, as you play it, in Plexora on their phone.', '<button class="btn primary" data-fr="start">Start</button>');
  } else {
    live = '<p class="muted">When a friend starts listening together with you, it shows up here.</p>';
  }
  const rows = list == null
    ? (FRIENDS.error ? `<p class="muted">${esc(FRIENDS.error)}</p>` : '<p class="muted"><span class="spinner sm"></span> Finding your friends…</p>')
    : !list.length ? '<p class="muted">Your Plex server isn\'t shared with anyone yet. Share it from Plex (Settings › Manage Library Access) and they show up here.</p>'
      : list.map((x) => `<div class="fr-row">${friendAvatar(x)}<span class="fr-name"><b>${esc(x.name)}</b><small>${[x.home ? 'Plex Home' : '', here(x.id) ? 'Listening with you' : invited(x.id) ? 'Invited to listen' : ''].filter(Boolean).join(' · ') || esc(x.username || 'Has your server')}</small></span>${invited(x.id) || f ? '' : `<button class="btn sm" data-invite="${esc(x.id)}">${ic('users')}Listen together</button>`}</div>`).join('');
  view().innerHTML = `
    <section class="fr-sec">${live}</section>
    <section class="fr-sec"><h2 class="fr-h">Your friends</h2><div class="fr-list">${rows}</div></section>
    <p class="muted small fr-foot">Friends are the people your Plex server is shared with. Share a song, album or playlist with one from its ⋮ or share button: it shows up in their Plex apps as a playlist "${esc(fromMe())}". To listen together they need Plexora on their phone, signed in to their own Plex account with your server picked.</p>`;
  view().onclick = async (e) => {
    const b = e.target.closest('[data-fr], [data-join], [data-invite]');
    if (!b || b.disabled) return;
    if (b.dataset.fr === 'leave') tgLeave('');
    else if (b.dataset.fr === 'stop') tgStop();
    else if (b.dataset.fr === 'start') tgPickStart();
    else if (b.dataset.join) { const i = TG.invites.find((x) => x.playlist === b.dataset.join); if (i) tgJoin(i); }
    else if (b.dataset.invite) { b.disabled = true; await tgStart([b.dataset.invite]); b.disabled = false; drawFriends(); }
  };
}

/* ---------- the top bar of a playlist's, album's or artist's page ----------
   Back on the left (on a phone too), and on the right Share. (Casting is from the
   cast button in the full-screen player, and the player bar on Windows.) */
function arTopActions(share = true) {
  return share ? `<button class="iconbtn tb-round" id="tbShare" title="Share" aria-label="Share">${ic('share')}</button>` : '';
}
function bindArTop(onShare) {
  const s = $('#tbShare');
  if (s && onShare) s.onclick = onShare;
}

/* =====================================================================
   STARTUP
   ===================================================================== */
const VIEWS = {
  home: viewHome, albums: viewAlbums, artists: viewArtists, artist: viewArtist, album: viewAlbum, tracks: viewTracks,
  playlist: viewPlaylist, playlists: viewPlaylists, library: viewLibrary, browse: viewBrowse, device: viewDevice, import: viewImport, plex: viewPlex, cleanup: viewCleanup, settings: viewSettings,
  customize: viewCustomize, search: viewSearch, friends: viewFriends, stats: viewStats, recap: viewRecap, eq: viewEq, mix: viewMix, wishlist: viewWish, duplicates: viewDuplicates,
};

// A shortcut (holding the app's icon) or one of Plexora's notifications: the page it's for.
window.plexHubGo = () => {
  if (!LINK.ready) return; // (still starting: init asks)
  const page = window.PlexHubGo?.taken?.() || '';
  if (!page) return;
  closeMenu();
  closeModal();
  if (NP.open) closeNowPlaying();
  if (page === 'shuffle') shuffleLibrary();
  else if (page === 'search') { go('search'); setTimeout(() => $('#tbSearch')?.focus(), 60); }
  else if (page === 'downloads') go('browse:downloaded');
  else if (page === 'wishlist') go('wishlist');
};

async function init() {
  try {
    S.settings = await call('get_settings');
    S.profiles = await call('profiles');
  } catch { return; }
  // Read from the page's storage before the sign-in was known (see linkTokens).
  unmarkLinks(HIST.list);
  unmarkLinks(MIXES.list);
  unmarkLinks(PINS.list);
  $('#main').addEventListener('scroll', () => S.onScroll && S.onScroll(), { passive: true });
  restoreOutput();
  applyPlayback();
  if (EQ.on) eqApply();
  document.body.classList.toggle('stars-on', starsOn());
  // Last found from outside or through Plex's relay: back to the server's home address if it
  // answers now (checked alongside loading the library).
  HOME_AT = Date.now();
  const home = invoke('plex_prefer_best').catch(() => false);
  // What's kept on this device shows at once: the albums and playlists from last time. Plex, the drives
  // and the import folder only get a moment: one that doesn't answer would keep the whole page empty.
  // What comes later is added to what shows.
  S.source = await invoke('library_source').catch(() => 'none');
  if (S.settings?.plex?.server_url) S.plexPlaylists = await invoke('plex_playlists_kept').catch(() => null);
  const parts = [
    [loadAlbums(), () => { plexFollow(); if (!curTrack()) renderDock(); libShow(); }],
    [loadPlaylists(), plexFollow], // (it draws them itself)
    [loadOffline(), () => { renderNav(); if (['home', 'library', 'playlists', 'browse:downloaded'].includes(S.route)) go(S.route, false); }],
    [Promise.all([loadDevices(), loadImportBadge()]), () => { renderNav(); if (!curTrack()) renderDock(); if (S.route === 'home') go('home', false); }],
  ].map(([p, late]) => { const x = { p, late, done: false }; p.then(() => { x.done = true; }); return x; });
  await Promise.race([Promise.all(parts.map((x) => x.p)), new Promise((r) => setTimeout(r, 600))]);
  const albumsIn = parts[0].p;
  // Loading may have found the Plex server at a new address (its old one stopped answering).
  const was = S.settings?.plex?.server_url;
  S.settings = await call('get_settings').catch(() => S.settings);
  if (was && S.settings?.plex?.server_url && S.settings.plex.server_url !== was) toast(`Found your Plex server at a new address: ${S.settings.plex.server_url}`, 'ok', 5000);
  restorePlayer();
  home.then((moved) => { if (moved) plexFollow(); });
  renderDock();
  go(CUSTOM.start); // the start page picked on the Customize page (Home unless changed)
  // A link shared to Plexora that started it.
  LINK.ready = true;
  for (const x of parts) if (!x.done) x.p.then(x.late);
  window.plexHubShared();
  window.plexHubGo();
  wishWatch();
  // Android 17: ask once for the home network (the user can allow it later on the Plex page).
  if (S.settings?.plex?.token && S.settings.plex.connect !== 'remote' && lanState() === 'ask') {
    let shown = false;
    try { shown = localStorage.getItem('mh-lan-intro') === '1'; localStorage.setItem('mh-lan-intro', '1'); } catch { /* ignore */ }
    if (!shown) lanIntro();
  }
  if (starsOn()) loadRatings();
  // A library browsed in Plex opens with the album list from last time; this picks up what's new
  // in Plex since ("library-changed" below redraws when anything is).
  albumsIn.then(() => { if (S.source === 'plex') invoke('scan_library').catch(() => {}); });
  // Favourites kept downloaded: checked once things have settled.
  setTimeout(autoDlTick, 8000);
  // Something on the wishlist that has turned up.
  setTimeout(wishCheck, 6000);
  setTimeout(wishSyncStart, 4000);
  setTimeout(setupStart, 4500);
  // A newer Plexora (at most one look a day; Settings → Updates).
  setTimeout(updTick, 15000);
  // Just updated: what's new in this version (once).
  setTimeout(whatsNew, 2500);
  // An update that didn't go in.
  setTimeout(updCheckTried, 3000);

  listen('update', updShow);
  listen('progress', (e) => {
    const p = e.payload;
    if (p.phase === 'done') {
      setTimeout(() => { if (!S.running) { S.job = null; renderActivity(); } }, 600);
    } else {
      S.job = p;
      renderActivity();
    }
  });
  listen('devices-changed', debounce(async () => {
    const before = new Set(S.devices.filter((d) => !d.folder_target).map((d) => d.key));
    await loadDevices();
    renderNav();
    if (!curTrack()) renderDock();
    const added = S.devices.filter((d) => !d.folder_target && !before.has(d.key));
    if (added.length) toast(`${added.map((d) => deviceConfig(d).name).join(', ')} connected.`);
    if (S.route === 'home') go('home', false);
  }, 600));
  // Music copied into the library folder turned up by itself (library_check, below).
  listen('library-checked', (e) => {
    const r = e.payload || {};
    const what = [r.added && plural(r.added, 'new song'), r.removed && `${plural(r.removed, 'song')} gone`].filter(Boolean);
    if (what.length) toast(`Library updated: ${what.join(', ')}.`, 'ok', 5000);
  });
  // Back to the window: look for music copied into the library folder meanwhile (at most once a
  // minute; the app also looks every 5 minutes by itself). A library browsed in Plex: Plex's album
  // list read again, so what's been added there shows (at most every 5 minutes; also when the phone
  // app comes back to the front).
  // Listening together: a session left open when the app last closed is tidied away; invites are
  // looked for now and then, and when the app comes back.
  tgTidy();
  setTimeout(tgCheckInvites, 5000);
  setInterval(tgCheckInvites, 30000);
  document.addEventListener('visibilitychange', () => { if (!document.hidden) tgCheckInvites(); });
  let libCheckAt = Date.now();
  let plexCheckAt = Date.now();
  const back = () => {
    if (S.source === 'plex') {
      if (Date.now() - plexCheckAt < 300000 || S.running) return;
      plexCheckAt = Date.now();
      invoke('scan_library').catch(() => {});
      return;
    }
    if (IS_ANDROID || S.source !== 'local' || Date.now() - libCheckAt < 60000) return;
    libCheckAt = Date.now();
    invoke('library_check').catch(() => {});
  };
  window.addEventListener('focus', back);
  document.addEventListener('visibilitychange', () => { if (!document.hidden) back(); });
  listen('library-changed', debounce(async () => {
    NP_ART.clear(); // covers may have changed (e.g. upgraded): fetch them again
    if (NP.open && curTrack()) npPaintArt($('#np .np-art'), curTrack());
    const none = !S.albums.length;
    await loadAlbums();
    SETUP.map = null; // (asked again: setupSync)
    if (!curTrack()) renderDock();
    wishCheck();
    if (none && S.albums.length) libShow();
    else if ((S.route === 'albums' || S.route.startsWith('artist:') || S.route.startsWith('album:')) && !S.drawer) renderGrid();
    else if (['home', 'artists', RECENT_ROUTE].includes(S.route) && !S.drawer && !S.modal) go(S.route, false);
  }, 400));
  listen('import-finished', async (e) => {
    const r = e.payload || {};
    if (r.files) toast(`Auto-import: ${plural(r.files, 'file')} added to your library.`, 'ok', 6000);
    await loadImportBadge();
    renderNav();
    if (S.route === 'import') go('import', false);
  });
}

init();
