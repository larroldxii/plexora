'use strict';
/* Plexora's page, part 15 of 16 (index.html loads them in order): the wide layout on Windows, editing it, and saved looks. */
/* =====================================================================
   THE WIDE LAYOUT (Windows, in a window at least 1200px wide: deskOn)
   The menu with the playlists down one side, the page across all the room between, a panel with
   the song playing and what's next down the other, and the player right across. Where each goes
   is CUSTOM.desk (deskFrame in 01-base.js turns it into columns). Smaller windows, and Android,
   keep the sidebar or the bottom bar.
   ===================================================================== */

/* ---------- the menu ---------- */
// The pages: [icon, name, route]. 'playlists' and 'devices' are lists of their own.
const DESK_NAV = {
  home: ['home', 'Home', 'home'], search: ['search', 'Search', 'search'], library: ['library', 'Library', 'library'],
  albums: ['album', 'Albums', 'albums'], artists: ['artist', 'Artists', 'artists'], tracks: ['tracks', 'Tracks', 'tracks'],
  downloads: ['download', 'Downloads', 'browse:downloaded'], wishlist: ['bookmark', 'Wishlist', 'wishlist'], playlists: ['playlist', 'Playlists', 'playlists'], devices: ['device', 'Devices', ''],
  import: ['import', 'Import', 'import'], cleanup: ['cleanup', 'Cleanup', 'cleanup'], friends: ['users', 'Friends', 'friends'],
  stats: ['chart', 'Your stats', 'stats'], plex: ['plex', 'Plex', 'plex'], customize: ['palette', 'Customize', 'customize'], settings: ['settings', 'Settings', 'settings'],
};
const DESK_KEEP = ['home', 'customize', 'settings']; // always in the menu
const deskNavShown = (id) => DESK_KEEP.includes(id) || !CUSTOM.nav.includes(id);
// The page you're on lights its entry; an album, artist or genre the one it's from.
function deskLit(id) {
  const r = S.route || 'home';
  const route = DESK_NAV[id][2];
  if (r === route) return true;
  if (id === 'library') return r.startsWith('browse:') && !(r === 'browse:downloaded' && deskNavShown('downloads'));
  return r.startsWith(`${id}:`) || (id !== 'playlists' && r.startsWith(`${id.slice(0, -1)}:`));
}
function deskNav() {
  const nav = $('#nav');
  const at = $('.dk-pls', nav)?.scrollTop || 0;
  const r = S.route || 'home';
  const ids = CUSTOM.desk.nav.filter((id) => DESK_NAV[id] && deskNavShown(id));
  const cut = ids.indexOf('playlists');
  const ready = S.importGroups.filter((g) => g.ready).length;
  const x = (id) => (DK.on && !DESK_KEEP.includes(id) ? `<span class="dk-x" data-nvx="${id}" title="Take ${esc(DESK_NAV[id][1])} out of the menu">${ic('x')}</span>` : '');
  const entry = (id, small) => {
    const [icon, label, route] = DESK_NAV[id];
    const badge = id === 'import' && ready ? `<span class="badge">${ready}</span>` : '';
    const on = deskLit(id);
    return small
      ? `<button class="dk-tool ${on ? 'on' : ''}" data-nv="${id}" data-route="${route}" title="${esc(label)}" aria-label="${esc(label)}"${on ? ' aria-current="page"' : ''}>${ic(icon)}${badge}${x(id)}</button>`
      : `<button class="nav-item ${on ? 'active' : ''}" data-nv="${id}" data-route="${route}"${on ? ' aria-current="page"' : ''}>${ic(icon)}<span class="lbl">${esc(label)}</span>${badge}${x(id)}</button>`;
  };
  // Favourites first, then the rest as Plex has them. (No server: the downloaded ones.)
  const playlists = () => {
    const all = S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists;
    const favs = FAVS.pl.map((k) => all.find((p) => p.key === k)).filter(Boolean);
    const list = [...favs, ...all.filter((p) => !favs.includes(p))].slice(0, 300);
    const rows = list.map((p) => `<button class="dk-pl ${r === `playlist:${p.key}` ? 'on' : ''}" data-route="playlist:${esc(p.key)}" title="${esc(p.title)}"><span class="thumb"${bgArt(p.art_url)}>${p.art_url ? '' : ic('playlist')}</span><span class="lbl"><b>${esc(p.title)}</b><small>${plural(p.count || 0, 'song')}</small></span></button>`).join('')
      || `<button class="dk-pl" data-route="plex"><span class="thumb">${ic('plex')}</span><span class="lbl"><b>${S.settings?.plex?.server_url ? 'No playlists yet' : 'Connect Plex'}</b></span></button>`;
    return `<div class="dk-lists" data-nv="playlists"><div class="nav-label"><button class="dk-all" data-route="playlists">Your playlists</button><button id="navPlAdd" title="New Plex playlist from albums" aria-label="New playlist">${ic('plus')}</button>${x('playlists')}</div><div class="dk-pls">${rows}</div></div>`;
  };
  const devices = () => `<div class="dk-devs" data-nv="devices"><div class="nav-label">Devices<button id="navDevAdd" title="Add export folder" aria-label="Add export folder">${ic('plus')}</button>${x('devices')}</div>${S.devices.map((d) => {
    const used = d.total ? Math.round((100 * (d.total - d.free)) / d.total) : 0;
    const cap = d.total && !d.folder_target;
    return `<div class="nav-dev"><button class="nav-item ${r === `device:${d.key}` ? 'active' : ''}" data-route="device:${esc(d.key)}" title="${esc(d.root)}"><span class="thumb">${ic(d.folder_target ? 'folder' : 'device')}</span><span class="lbl">${esc(deviceConfig(d).name)}</span>${cap ? `<span class="meta">${fmtBytes(d.free)}</span>` : ''}</button>${cap ? `<div class="cap"><div style="width:${used}%"></div></div>` : ''}</div>`;
  }).join('')}</div>`;
  // Above the playlists: rows. Below them: small buttons, side by side.
  const top = cut < 0 ? ids.filter((id) => !['import', 'cleanup', 'friends', 'stats', 'plex', 'customize', 'settings'].includes(id)) : ids.slice(0, cut);
  const foot = ids.filter((id) => !top.includes(id) && id !== 'playlists');
  const put = (id, small) => (id === 'devices' ? devices() : entry(id, small));
  nav.innerHTML = `${DK.on ? dkPart('side') : ''}${top.map((id) => put(id)).join('')}${cut < 0 ? '<div class="side-spacer"></div>' : playlists()}${foot.includes('devices') ? devices() : ''}
    ${foot.length ? `<div class="dk-tools">${foot.filter((id) => id !== 'devices').map((id) => put(id, true)).join('')}</div>` : ''}`;
  $$('[data-route]', nav).forEach((b) => (b.onclick = () => { if (Date.now() > DK.quiet) go(b.dataset.route); }));
  $$('[data-nvx]', nav).forEach((b) => (b.onclick = (e) => { e.stopPropagation(); dkSet((c) => { c.nav = [...c.nav.filter((n) => n !== b.dataset.nvx), b.dataset.nvx]; }); }));
  if ($('#navPlAdd')) $('#navPlAdd').onclick = newPlaylistHint;
  if ($('#navDevAdd')) $('#navDevAdd').onclick = addFolderTarget;
  if ($('.dk-pls', nav)) $('.dk-pls', nav).scrollTop = at;
}

/* ---------- the panel of the song playing ----------
   Its cover, name, artist and album, and under them Up next, Lyrics, Related and History (those the
   Customize page has anywhere in the full-screen player). The lists are the full-screen player's. */
const NW = { tab: 'queue', head: '', body: '', frame: '' };
try { NW.tab = localStorage.getItem('mh-now-tab') || 'queue'; } catch { /* Up next */ }
function renderNow() {
  const el = $('#now');
  if (!el) return;
  if (!deskPanelOn()) { if (el.firstChild) el.innerHTML = ''; NW.head = NW.body = ''; nwLit(); return; }
  const t = curTrack();
  const ids = ['queue', 'lyrics', 'related', 'history'].filter((id) => npPageIds('').includes(id));
  if (!ids.includes(NW.tab)) NW.tab = 'queue';
  const album = t && nwAlbum(t);
  const head = `${DK.on ? dkPart('panel') : `<div class="nw-top"><span>Now playing</span><button class="iconbtn" data-nw="hide" title="Hide this panel (the Queue button in the player brings it back)" aria-label="Hide this panel">${ic('x')}</button></div>`}${t ? `
    <button class="nw-art" data-nw="full" title="Full screen" aria-label="Full-screen player">${ic('tracks')}</button>
    <div class="nw-t"><b class="ellipsis" title="${esc(t.title)}">${esc(t.title)}</b>
      <span class="ellipsis">${t.artist ? `<button data-nw="artist">${esc(t.artist)}</button>` : ''}${t.artist && t.album ? ' • ' : ''}${t.album ? (album ? `<button data-nw="album">${esc(t.album)}</button>` : esc(t.album)) : ''}</span></div>
    <div class="nw-tabs" role="tablist">${ids.map((id) => `<button role="tab" data-nwt="${id}" class="${NW.tab === id ? 'on' : ''}" aria-selected="${NW.tab === id}">${NP_ITEMS[id].tab}</button>`).join('')}</div>`
    : `<div class="nw-none">${ic('tracks')}<b>Nothing playing</b><p>Play something and it shows here, with what comes next and its lyrics.</p>${S.albums.length ? `<button class="btn sm" data-nw="shuffle">${ic('shuffle')}Shuffle my library</button>` : ''}</div>`}`;
  const key = `${head}|${t ? lyrKey(t) : ''}`;
  if (key !== NW.head) {
    const body = $('#nwBody');
    const top = body && NW.song === (t && lyrKey(t)) ? body.scrollTop : 0;
    NW.head = key;
    NW.body = '';
    NW.song = t && lyrKey(t);
    el.innerHTML = `${head}${t ? '<div class="nw-body" id="nwBody"></div>' : ''}`;
    if (t) { npPaintArt($('.nw-art', el), t); NW.top = top; }
  }
  nwLit();
  if (!t) return;
  const body = $('#nwBody');
  const html = NW.tab === 'lyrics' ? '<div class="lyr-page" id="nwLyr"></div>' : NW.tab === 'related' ? npRelatedHtml() : NW.tab === 'history' ? npHistoryHtml() : npQueueHtml(true);
  if (html === NW.body) return;
  const top = NW.top ?? body.scrollTop;
  NW.top = undefined;
  NW.body = html;
  body.innerHTML = html;
  body.scrollTop = top;
  if (NW.tab === 'lyrics') lyrPaint();
}
// The song's album, if its page can be opened.
const nwAlbum = (t) => albumIdOf(t) || (t.album_key ? `plex:${t.album_key}` : '');
function nwShow(tab) {
  NW.tab = tab;
  try { localStorage.setItem('mh-now-tab', tab); } catch { /* this session only */ }
  NW.top = 0;
  renderNow();
}
// The player bar's Queue and Lyrics buttons are lit while the panel shows theirs.
function nwLit() {
  const on = deskPanelOn();
  for (const [id, tab] of [['#pQueue', 'queue'], ['#pLyr', 'lyrics']]) $(id)?.classList.toggle('on', on && NW.tab === tab && !!curTrack());
}
// Those buttons: to their tab, or the panel away when it's showing already. False where there's no
// panel to show it in (then the queue's window or the full-screen player opens).
function deskTab(tab) {
  if (!deskOn()) return false;
  if (deskPanelOn()) {
    if (NW.tab === tab) deskPanel('off'); else nwShow(tab);
    return true;
  }
  if (CUSTOM.desk.panel !== 'off' || !deskPanelFits()) return false;
  deskPanel(localStorage.getItem('mh-now-side') === 'left' ? 'left' : 'right');
  nwShow(tab);
  return true;
}
function deskPanel(at) {
  if (at === 'off') { try { localStorage.setItem('mh-now-side', CUSTOM.desk.panel); } catch { /* the right, next time */ } }
  setCustom((c) => { c.desk.panel = at; });
}
{
  const el = $('#now');
  el.onclick = (e) => {
    if (dkPartClick(e)) return;
    const tab = e.target.closest('[data-nwt]');
    if (tab) { nwShow(tab.dataset.nwt); return; }
    const act = e.target.closest('[data-nw]')?.dataset.nw;
    const t = curTrack();
    if (act === 'hide') deskPanel('off');
    else if (act === 'full') openNowPlaying();
    else if (act === 'artist') go(`artist:${t.artist}`);
    else if (act === 'album') openAlbum(nwAlbum(t));
    else if (act === 'shuffle') shuffleLibrary();
    else if (t) npRowClick(e, renderNow);
  };
  npQueueGestures(el, () => $('#nwBody'));
  // The lyrics follow the song (the full-screen player's do so by themselves, every frame).
  setInterval(() => { if (!document.hidden && !NP.open && $('#nwLyr')) lyrTick(); }, 250);
}
// A window made wider or narrower: into the wide layout or out of it, and the panel coming or going.
function deskResize() {
  const now = `${deskOn()}|${deskPanelOn()}`;
  if (now === NW.frame) { dkPlace(); return; }
  const was = NW.frame;
  NW.frame = now;
  if (!deskOn()) dkClose();
  applyCustom();
  if (!S.settings) return; // (still starting)
  renderNav();
  renderDock();
  if (was && S.route === 'home' && was.split('|')[0] !== String(deskOn())) VIEWS.home();
  hsRefit();
}
NW.frame = `${deskOn()}|${deskPanelOn()}`;
window.addEventListener('resize', deskResize);
// The edges of the menu and the panel: dragged, they're wider or narrower.
$$('.dk-size').forEach((h) => {
  const part = h.dataset.size;
  const key = `${part}W`;
  const done = () => { saveCustom(); renderNow(); hsRefit(); dkPlace(); };
  h.onpointerdown = (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    h.setPointerCapture(e.pointerId);
    h.classList.add('on');
    const x0 = e.clientX, w0 = CUSTOM.desk[key], dir = CUSTOM.desk[part] === 'left' ? 1 : -1;
    const other = part === 'side' ? (deskPanelOn() ? CUSTOM.desk.panelW : 0) : CUSTOM.desk.side === 'off' ? 0 : CUSTOM.desk.sideW;
    dkNote();
    h.onpointermove = (ev) => {
      const [lo, hi] = DESK_W[part];
      CUSTOM.desk[key] = Math.round(Math.max(lo, Math.min(hi, innerWidth - other - (deskPanelOn() ? 760 : 620), w0 + (ev.clientX - x0) * dir)));
      deskFrame();
      dkPlace();
    };
    h.onpointerup = h.onpointercancel = () => { h.onpointermove = h.onpointerup = h.onpointercancel = null; h.classList.remove('on'); done(); };
  };
  h.ondblclick = () => { CUSTOM.desk[key] = CUSTOM_DEFAULTS.desk[key]; deskFrame(); done(); };
});

/* =====================================================================
   EDITING THE LAYOUT
   A small window over the page (Layout, Colours, Saved looks) while the page itself turns into
   something to take hold of: the menu, the panel and the player by the bar on each, the menu's
   pages, and Home's sections, all dragged where they should go. Everything shows straight away and
   is kept as it's changed; Undo goes back a step at a time.
   ===================================================================== */
const DK = { on: false, tab: 'layout', undo: [], mute: false, live: false, quiet: 0, pos: null, name: '' };
const dkToggle = () => (DK.on ? dkClose() : dkOpen());
function dkOpen(tab = 'layout') {
  if (!deskOn()) { go('customize:layout'); return; }
  if (S.route !== 'home') go('home');
  DK.on = true;
  DK.tab = tab;
  DK.undo = [];
  document.body.classList.add('dk-edit');
  const el = document.createElement('div');
  el.className = 'dk-ed';
  el.id = 'dkEd';
  el.setAttribute('role', 'dialog');
  el.setAttribute('aria-label', 'Edit layout');
  $('#dkEd')?.remove();
  document.body.append(el);
  el.onclick = (e) => {
    if (e.target.closest('[data-dk="close"]')) { dkClose(); return; }
    if (e.target.closest('[data-dk="undo"]')) { dkUndo(); return; }
    const tb = e.target.closest('[data-dktab]');
    if (tb) { DK.tab = tb.dataset.dktab; dkDraw(); return; }
    dkClick(e);
  };
  el.oninput = dkInput;
  el.onchange = dkChange;
  el.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('.dk-name')) { e.preventDefault(); dkSave(); } e.stopPropagation(); if (e.key === 'Escape') dkClose(); };
  // Moved by its top.
  el.onpointerdown = (e) => {
    if (!e.target.closest('.dk-head') || e.target.closest('button')) return;
    const r = el.getBoundingClientRect();
    const dx = e.clientX - r.left, dy = e.clientY - r.top;
    el.setPointerCapture(e.pointerId);
    el.onpointermove = (ev) => { DK.pos = [ev.clientX - dx, ev.clientY - dy]; dkPlace(); };
    el.onpointerup = el.onpointercancel = () => { el.onpointermove = el.onpointerup = el.onpointercancel = null; };
  };
  renderNav();
  renderNow();
  dkHome();
  dkRefresh();
}
function dkClose() {
  if (!DK.on) return;
  DK.on = false;
  document.body.classList.remove('dk-edit');
  $$('#dkEd, .dk-sec, .dk-float').forEach((x) => x.remove());
  renderNav();
  renderNow();
}
// Remember how things are, to come back to (called before each change).
function dkNote() {
  if (!DK.on || DK.mute) return;
  const now = JSON.stringify(CUSTOM);
  if (DK.undo[DK.undo.length - 1] !== now) DK.undo.push(now);
  if (DK.undo.length > 100) DK.undo.shift();
}
function dkUndo() {
  const was = DK.undo.pop();
  if (!was) return;
  DK.mute = true;
  dkSet(() => { CUSTOM = loadCustom(JSON.parse(was)); });
  DK.mute = false;
}
// Change the customizations, and Home with them where it's showing.
function dkSet(fn) {
  setCustom(fn);
  if (S.route === 'home') VIEWS.home();
}
// After any change (setCustom): the window, the handles and the room Home has.
function dkRefresh() {
  hsRefit();
  if (!DK.on) return;
  if (!deskOn()) { dkClose(); return; }
  let f = $('.dk-float');
  if (!f) { f = document.createElement('div'); f.className = 'dk-float'; document.body.append(f); f.onclick = dkPartClick; f.onpointerdown = dkPartDown; }
  f.innerHTML = dkPart('dock');
  dkDraw();
  dkPlace();
}
// Where the floating parts go: the player's handle on its edge, and the window (kept on the screen).
function dkPlace() {
  if (!DK.on) return;
  const f = $('.dk-float');
  const d = $('#dock').getBoundingClientRect();
  const top = CUSTOM.desk.player === 'top';
  if (f) { f.style.left = `${d.left + d.width / 2}px`; f.style.top = `${top ? d.bottom : d.top}px`; }
  const el = $('#dkEd');
  if (!el) return;
  // Over the panel, under its handle, so Home stays clear (over Home's corner when there's no panel).
  const m = $(deskPanelOn() ? '#now' : '#main').getBoundingClientRect();
  const [x, y] = DK.pos || (deskPanelOn() ? [m.left + (m.width - el.offsetWidth) / 2, m.top + 56] : [m.right - el.offsetWidth - 24, m.top + 76]);
  el.style.left = `${Math.max(8, Math.min(innerWidth - el.offsetWidth - 8, x))}px`;
  el.style.top = `${Math.max(8, Math.min(innerHeight - 120, y))}px`;
  el.style.maxHeight = `${Math.max(240, innerHeight - parseFloat(el.style.top) - (top ? 24 : d.height + 24))}px`;
}

/* ---------- the window ---------- */
const dkSeg = (key, opts, val) => `<div class="seg" data-dkseg="${key}" role="group">${opts.map(([v, l]) => `<button class="${val === v ? 'on' : ''}" data-v="${v}" aria-pressed="${val === v}">${l}</button>`).join('')}</div>`;
const DK_SIDES = [['left', 'Left'], ['right', 'Right'], ['off', 'Hidden']];
function dkLayoutRows() {
  const d = CUSTOM.desk;
  const row = (label, body) => `<div class="dk-row"><span>${label}</span>${body}</div>`;
  // The player bar: the cover's colours (or plain, as Navigation has the bars), black, or a colour of your own.
  const own = CUSTOM.colors.dock;
  const bars = [['art', CUSTOM.glass === 'off' && CUSTOM.glassTint === 'off' ? 'Plain' : 'Album colours'], ['black', 'Black'], ...(own ? [['own', 'Yours']] : [])];
  return row('Menu', dkSeg('side', DK_SIDES, d.side)) + row('Playing panel', dkSeg('panel', DK_SIDES, d.panel))
    + row('Player', dkSeg('player', [['bottom', 'Bottom'], ['top', 'Top']], d.player)) + row('Player bar', dkSeg('bar', bars, d.bar === 'black' ? 'black' : own ? 'own' : 'art')) + row('Covers', dkSeg('covers', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], CUSTOM.covers));
}
// What's been taken off Home and out of the menu, to put back.
function dkAdds() {
  const home = CUSTOM.home.filter((s) => !s.on && HOME_SECTIONS[s.id]);
  const nav = CUSTOM.desk.nav.filter((id) => DESK_NAV[id] && !deskNavShown(id));
  const chip = (attr, id, icon, name) => `<button class="dk-add" data-${attr}="${id}">${ic('plus')}${esc(name)}</button>`;
  return `${home.length ? `<h4>Add to Home</h4><div class="dk-adds">${home.map((s) => chip('dkhome', s.id, HOME_SECTIONS[s.id].icon, s.title || HOME_SECTIONS[s.id].name)).join('')}</div>` : ''}
    ${nav.length ? `<h4>Add to the menu</h4><div class="dk-adds">${nav.map((id) => chip('dknav', id, DESK_NAV[id][0], DESK_NAV[id][1])).join('')}</div>` : ''}`;
}
function dkDraw() {
  const el = $('#dkEd');
  if (!el) return;
  const body = DK.tab === 'colours' ? dkColorsHtml()
    : DK.tab === 'looks' ? dkLooksHtml()
      : `<p class="dk-hint">Drag anything on the page where you want it: the menu, the panel and the player by their handles, Home's sections, and the pages in the menu. Drag the edges to make the sides wider.</p>${dkLayoutRows()}${dkAdds()}`;
  const keep = $('.dk-body', el)?.scrollTop || 0;
  el.innerHTML = `<div class="dk-head"><b>Edit layout</b><button class="iconbtn" data-dk="undo" title="Undo" aria-label="Undo" ${DK.undo.length ? '' : 'aria-disabled="true"'}>${ic('undo')}</button><button class="iconbtn" data-dk="close" title="Close (Esc)" aria-label="Close">${ic('x')}</button></div>
    <div class="dk-tabs" role="tablist">${[['layout', 'Layout'], ['colours', 'Colours'], ['looks', 'Saved looks']].map(([id, l]) => `<button role="tab" data-dktab="${id}" class="${DK.tab === id ? 'on' : ''}" aria-selected="${DK.tab === id}">${l}</button>`).join('')}</div>
    <div class="dk-body">${body}</div>
    <div class="dk-foot">${DK.tab === 'layout' ? '<button class="btn ghost sm" data-dk="reset-layout">Usual layout</button>' : DK.tab === 'colours' ? '<button class="btn ghost sm" data-dk="reset-colors">Usual colours</button>' : '<span></span>'}<button class="btn primary sm" data-dk="close">Done</button></div>`;
  $('.dk-body', el).scrollTop = keep;
}

/* ---------- colours ---------- */
const DK_COLORS = [['bg', 'Background', '--bg'], ['side', 'Menu', '--side'], ['panel', 'Playing panel', '--side'], ['dock', 'Player bar', '--dock'], ['bar', 'Bottom bar', '--surface-2'], ['card', 'Cards and buttons', '--surface'], ['text', 'Text', '--text'], ['accent', 'Accent', '--blue']];
// The parts there are here: the panel is the wide layout's (Windows), the bottom bar is there when it's in use.
const dkParts = () => DK_COLORS.filter(([p]) => (p !== 'panel' || !IS_ANDROID) && (p !== 'bar' || CUSTOM.navStyle === 'bar' || !!CUSTOM.colors.bar));
const dkBlack = (part) => part === 'dock' && CUSTOM.desk.bar === 'black';
const dkOwn = (part) => (part === 'accent' ? CUSTOM.accent !== CUSTOM_DEFAULTS.accent : dkBlack(part) || !!CUSTOM.colors[part]);
function dkColor(part) {
  if (part === 'accent') return CUSTOM.accent;
  if (dkBlack(part)) return '#000000';
  return CUSTOM.colors[part] || cssHex(getComputedStyle(document.documentElement).getPropertyValue(DK_COLORS.find(([p]) => p === part)[2]).trim());
}
function dkColorsHtml() {
  const { text } = CUSTOM.colors;
  const faint = text ? dkParts().filter(([p]) => ['bg', 'side', 'panel', 'dock', 'bar'].includes(p) && hexContrast(text, dkColor(p)) < TEXT_MIN).map(([, l]) => l.toLowerCase()) : [];
  return `<div class="dk-cols">${dkParts().map(([part, label]) => {
    const v = dkColor(part);
    const own = dkOwn(part);
    return `<div class="dk-col ${own ? 'own' : ''}"><input type="color" data-dkcolor="${part}" value="${v}" aria-label="${label}"><span>${label}</span>
      <input type="text" class="dk-hex" data-dkhex="${part}" value="${v}" maxlength="7" spellcheck="false" autocomplete="off" aria-label="${label}, as a code">
      <button class="iconbtn" data-dkunset="${part}" title="Back to the usual colour" aria-label="${label}: back to the usual colour" ${own ? '' : 'aria-disabled="true"'}>${ic('undo')}</button></div>`;
  }).join('')}</div>${faint.length ? `<p class="dk-hint">That text colour can't be read on the ${esc(faint.join(', '))}, so black or white is used there.</p>` : ''}`;
}
function dkPaintColor(part, hex) {
  if (part === 'accent') CUSTOM.accent = hex || CUSTOM_DEFAULTS.accent;
  else if (hex) CUSTOM.colors[part] = hex; else delete CUSTOM.colors[part];
  if (part === 'dock') CUSTOM.desk.bar = 'art'; // (a colour picked for it, or its usual one, over Black)
}
// A colour as it's picked: the window takes it straight away (and keeps it once the picker closes).
function dkInput(e) {
  const t = e.target;
  if (t.matches('.dk-name')) { DK.name = t.value; return; }
  const part = t.dataset.dkcolor;
  if (!part) return;
  if (!DK.live) { dkNote(); DK.live = true; }
  dkPaintColor(part, t.value.toLowerCase());
  applyCustom();
  const hex = t.parentElement.querySelector('.dk-hex');
  if (hex) hex.value = t.value;
}
// True when the change was one of these.
function dkChange(e) {
  const t = e.target;
  const part = t.dataset.dkcolor || t.dataset.dkhex;
  if (t.id === 'dkUse') { setCustom((c) => { c.desk.on = t.checked; }, '#dkUse'); return true; }
  if (!part) return t.matches('.dk-name');
  let v = t.value.trim().toLowerCase();
  if (/^[0-9a-f]{6}$/.test(v)) v = `#${v}`;
  if (/^#[0-9a-f]{3}$/.test(v)) v = `#${[...v.slice(1)].map((x) => x + x).join('')}`;
  if (!/^#[0-9a-f]{6}$/.test(v)) { t.value = dkColor(part); toast('A colour code is # and six letters or numbers, like #1db954.'); return true; }
  if (DK.live) { DK.live = false; DK.mute = true; }
  setCustom(() => dkPaintColor(part, v));
  DK.mute = false;
  return true;
}

/* ---------- saved looks ----------
   Everything on the Customize page as it was, under a name: use one, save over it, rename it or
   delete it. Kept on this device (mh-looks). */
let LOOKS = [];
try { LOOKS = (JSON.parse(localStorage.getItem('mh-looks') || '[]') || []).filter((x) => x && typeof x.name === 'string' && x.custom && typeof x.custom === 'object'); } catch { /* none yet */ }
function looksSave() {
  try { localStorage.setItem('mh-looks', JSON.stringify(LOOKS)); } catch { toast("Couldn't save the look: the page's storage is full.", 'error'); }
}
const lookSig = (c) => JSON.stringify(loadCustom(c));
// A look in small: its columns and player, in its colours.
function lookThumb(custom) {
  const c = loadCustom(custom);
  const base = cssHex(baseShades(c)[0]);
  const bg = c.colors.bg || base;
  const text = c.colors.text && hexContrast(c.colors.text, bg) >= TEXT_MIN ? c.colors.text : readsOn(bg);
  const card = c.colors.card || mixHex(bg, text, 0.14);
  const part = (p) => (p === 'dock' && c.desk.bar === 'black' ? '#000000' : c.colors[p] || mixHex(bg, text, 0.05));
  const side = (p, w) => `<i style="flex:0 0 ${w}px;background:${part(p)}"></i>`;
  const row = `${c.desk.side === 'left' ? side('side', 13) : ''}${c.desk.panel === 'left' ? side('panel', 15) : ''}<i class="m"><s style="background:${text};width:40%"></s><s style="background:${card}"></s><s style="background:${card}"></s></i>${c.desk.panel === 'right' ? side('panel', 15) : ''}${c.desk.side === 'right' ? side('side', 13) : ''}`;
  const dock = `<i class="d" style="background:${part('dock')}"><s style="background:${c.accent}"></s></i>`;
  // A phone: the page, the player above the bottom bar (or the sidebar's menu).
  if (IS_ANDROID) {
    const bar = c.navStyle === 'bar' ? `<i class="nb" style="background:${c.colors.bar || mixHex(bg, text, 0.12)}"></i>` : '';
    return `<span class="lk-thumb ph" style="background:${bg}" aria-hidden="true"><i class="m"><s style="background:${text};width:45%"></s><s style="background:${card}"></s><s style="background:${card}"></s></i><i class="pd" style="background:${c.colors.dock || mixHex(bg, text, 0.05)}"><s style="background:${c.accent}"></s></i>${bar}</span>`;
  }
  return `<span class="lk-thumb" style="background:${bg}" aria-hidden="true">${c.desk.player === 'top' ? dock : ''}<i class="r">${row}</i>${c.desk.player === 'top' ? '' : dock}</span>`;
}
function dkLooksHtml() {
  const now = lookSig(CUSTOM);
  return `<div class="dk-save"><input type="text" class="dk-name" placeholder="Name this look" maxlength="40" value="${esc(DK.name)}" autocomplete="off" aria-label="Name of the look"><button class="btn primary sm" data-dk="save">Save</button></div>
    <div class="lk-list">${LOOKS.map((x, i) => { const on = lookSig(x.custom) === now; return `<div class="lk ${on ? 'on' : ''}">${lookThumb(x.custom)}<span class="lk-n"><b class="ellipsis">${esc(x.name)}</b><small>${on ? 'In use' : fmtAgo(x.at)}</small></span>${on ? '' : `<button class="btn sm" data-lkuse="${i}">Use</button>`}<button class="iconbtn" data-lkmore="${i}" title="More" aria-label="More for ${esc(x.name)}" aria-haspopup="menu">${ic('moreV')}</button></div>`; }).join('')}</div>
    <p class="dk-hint">A look keeps your colours, the layout, Home's sections and everything else on the Customize page.</p>`;
}
function looksRedraw() { dkDraw(); dkPlace(); if (onCustomize()) drawCustomize(); }
function dkSave() {
  let name = DK.name.trim().slice(0, 40);
  if (!name) { let n = LOOKS.length + 1; while (LOOKS.some((x) => x.name === `Look ${n}`)) n++; name = `Look ${n}`; }
  const before = LOOKS.slice();
  const same = LOOKS.findIndex((x) => x.name.toLowerCase() === name.toLowerCase());
  const look = { name, at: Math.floor(Date.now() / 1000), custom: structuredClone(CUSTOM) };
  LOOKS = same >= 0 ? LOOKS.map((x, i) => (i === same ? look : x)) : [...LOOKS, look];
  DK.name = '';
  looksSave();
  looksRedraw();
  toast(same >= 0 ? `Saved over "${name}".` : `Saved "${name}".`, 'ok', 6000, same >= 0 ? { label: 'Undo', run: () => { LOOKS = before; looksSave(); looksRedraw(); } } : null);
}
function lookUse(i) {
  const x = LOOKS[i];
  if (!x) return;
  const before = structuredClone(CUSTOM);
  dkSet(() => { CUSTOM = loadCustom(structuredClone(x.custom)); });
  toast(`Using "${x.name}".`, 'ok', 8000, { label: 'Undo', run: () => dkSet(() => { CUSTOM = before; }) });
}
function lookMenu(i, b) {
  const x = LOOKS[i];
  const r = b.getBoundingClientRect();
  contextMenu(r.right - 230, r.bottom + 4, [
    { head: x.name },
    { icon: 'check', label: 'Save over it', hint: 'With how things are now', run: () => { DK.name = x.name; dkSave(); } },
    { icon: 'edit', label: 'Rename…', run: () => {
      const m = modal('Rename the look', `<input type="text" id="lkName" maxlength="40" value="${esc(x.name)}" autocomplete="off" style="width:100%" aria-label="Name">`, '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="lkOk">Rename</button>');
      const inp = $('#lkName', m);
      const ok = () => {
        const name = inp.value.trim();
        if (!name) return;
        if (LOOKS.some((y, j) => j !== i && y.name.toLowerCase() === name.toLowerCase())) { toast(`There's a look called "${name}" already.`); return; }
        LOOKS[i] = { ...x, name };
        looksSave();
        closeModal();
        looksRedraw();
      };
      $('#lkOk', m).onclick = ok;
      inp.onkeydown = (e) => { if (e.key === 'Enter') ok(); };
      inp.focus();
      inp.select();
    } },
    { icon: 'trash', label: 'Delete', run: () => {
      const before = LOOKS.slice();
      LOOKS = LOOKS.filter((_, j) => j !== i);
      looksSave();
      looksRedraw();
      toast(`Deleted "${x.name}".`, 'ok', 8000, { label: 'Undo', run: () => { LOOKS = before; looksSave(); looksRedraw(); } });
    } },
  ]);
}

/* ---------- taps in the window, and on the Customize page ---------- */
// True when the tap was one of these.
function dkClick(e) {
  const hit = (a) => e.target.closest(`[data-${a}]`);
  let b = hit('dkunset');
  if (b) { if (b.getAttribute('aria-disabled') !== 'true') setCustom(() => dkPaintColor(b.dataset.dkunset, '')); return true; }
  b = e.target.closest('[data-dkseg] [data-v]');
  if (b) {
    const key = b.parentElement.dataset.dkseg;
    if (key === 'covers') dkSet((c) => { c.covers = b.dataset.v; });
    else if (key === 'bar') setCustom((c) => { c.desk.bar = b.dataset.v === 'black' ? 'black' : 'art'; if (b.dataset.v === 'art') delete c.colors.dock; });
    else if (key === 'panel' && b.dataset.v === 'off') deskPanel('off');
    else setCustom((c) => { c.desk[key] = b.dataset.v; });
    if (key === 'panel' && b.dataset.v !== 'off' && deskOn() && !deskPanelFits()) toast('The window is too narrow for the panel just now. It shows when there\'s room.');
    return true;
  }
  b = hit('dkhome');
  if (b) { dkSet((c) => { c.home.find((s) => s.id === b.dataset.dkhome).on = true; }); setTimeout(() => dkReveal(b.dataset.dkhome), 120); return true; }
  b = hit('dknav');
  if (b) { dkSet((c) => { c.nav = c.nav.filter((n) => n !== b.dataset.dknav); }); return true; }
  b = hit('lkuse');
  if (b) { lookUse(+b.dataset.lkuse); return true; }
  b = hit('lkmore');
  if (b) { lookMenu(+b.dataset.lkmore, b); return true; }
  const act = hit('dk')?.dataset.dk;
  if (act === 'save') dkSave();
  else if (act === 'edit') dkOpen();
  else if (act === 'reset-layout') dkSet((c) => { const on = c.desk.on; c.desk = structuredClone(CUSTOM_DEFAULTS.desk); c.desk.on = on; c.nav = []; c.home.forEach((s) => { delete s.span; }); });
  else if (act === 'reset-colors') setCustom((c) => { c.colors = {}; c.accent = CUSTOM_DEFAULTS.accent; c.desk.bar = 'art'; });
  else return false;
  return true;
}
// Customize › Layout and saved looks.
function dkCustomizeHtml(grp) {
  const wide = DESK_MQ.matches;
  if (IS_ANDROID) return grp('Saved looks', 'Keep how everything looks now under a name, and switch between them.', dkLooksHtml());
  return `
    ${grp('Wide layout', 'For a wide window on this PC: the menu with your playlists down the side, the song playing and what\'s next in a panel, and the page across everything between.', `
      <div class="prow"><span class="k">Wide windows</span><div><label class="check"><input type="checkbox" id="dkUse" ${CUSTOM.desk.on ? 'checked' : ''}> Use the wide layout</label>
        <div class="hint">${wide ? 'Off: the sidebar or the bottom bar, as in a smaller window.' : 'This window is narrow now: make it wider (or maximize it) to see it.'}</div></div></div>
      ${CUSTOM.desk.on ? `<div class="prow"><span class="k">Move things</span><div><button class="btn" data-dk="edit" ${wide ? '' : 'disabled'}>${ic('layout')}Edit layout</button><div class="hint">On Home: drag the menu, the panel, the player and Home's sections where you want them.</div></div></div>
      <div class="dk-rows">${dkLayoutRows()}</div>` : ''}`)}
    ${grp('Saved looks', 'Keep how everything looks now under a name, and switch between them.', dkLooksHtml())}`;
}

/* ---------- taking hold of things ---------- */
const DK_PARTS = { side: ['Menu', [['left', 'Left'], ['right', 'Right']]], panel: ['Playing panel', [['left', 'Left'], ['right', 'Right']]], dock: ['Player', [['bottom', 'Bottom'], ['top', 'Top']]] };
// The bar on the menu, the panel and the player: dragged to the other side, or its buttons.
function dkPart(part) {
  const [name] = DK_PARTS[part];
  const at = part === 'dock' ? CUSTOM.desk.player : CUSTOM.desk[part];
  const to = { left: ['right', 'fwd', 'Move to the right'], right: ['left', 'back', 'Move to the left'], bottom: ['top', 'up', 'Move to the top'], top: ['bottom', 'down', 'Move to the bottom'] }[at];
  return `<div class="dk-part" data-part="${part}">${ic('grip')}<b>${name}</b>${to ? `<button class="iconbtn" data-partto="${to[0]}" title="${to[2]}" aria-label="${name}: ${to[2].toLowerCase()}">${ic(to[1])}</button>` : ''}${part === 'dock' ? '' : `<button class="iconbtn" data-partto="off" title="Hide it" aria-label="Hide the ${name.toLowerCase()}">${ic('x')}</button>`}</div>`;
}
function dkPartGo(part, to) {
  if (part === 'panel' && to === 'off') deskPanel('off');
  else setCustom((c) => { c.desk[part === 'dock' ? 'player' : part] = to; });
}
function dkPartClick(e) {
  const b = e.target.closest('[data-partto]');
  if (!b) return false;
  e.stopPropagation();
  dkPartGo(b.closest('[data-part]').dataset.part, b.dataset.partto);
  return true;
}
function dkPartDown(e) {
  const h = e.target.closest('.dk-part');
  if (!h || e.target.closest('button')) return;
  const part = h.dataset.part;
  const dock = part === 'dock';
  dkDrag(e, DK_PARTS[part][0], (x, y) => {
    const to = dock ? (y < innerHeight / 2 ? 'top' : 'bottom') : x < innerWidth / 2 ? 'left' : 'right';
    const d = $('#dock').getBoundingClientRect();
    const a = $('.app').getBoundingClientRect();
    const w = dock ? a.width : CUSTOM.desk[`${part}W`];
    const top = CUSTOM.desk.player === 'top' ? d.bottom : a.top;
    const mark = dock ? { left: a.left, top: to === 'top' ? a.top : a.bottom - d.height, width: w, height: d.height }
      : { left: to === 'left' ? a.left : a.right - w, top, width: w, height: a.height - d.height };
    return { mark, zone: true, run: () => dkPartGo(part, to) };
  });
}
/* Drag something from where the mouse went down: its name follows the mouse, and a line (or the
   zone it would fill) shows where it would go. `find` says where that is: { mark, zone, run }. */
function dkDrag(e, name, find, scroller) {
  if (e.button !== 0) return;
  const x0 = e.clientX, y0 = e.clientY;
  let x = x0, y = y0, ghost = null, mark = null, to = null;
  const paint = () => {
    ghost.style.transform = `translate(${x + 14}px, ${y + 10}px)`;
    to = find(x, y);
    mark.classList.toggle('zone', !!to?.zone);
    mark.style.display = to ? '' : 'none';
    if (to) for (const k of ['left', 'top', 'width', 'height']) mark.style[k] = `${to.mark[k]}px`;
  };
  // Near the top or bottom of the page, it scrolls.
  const roll = () => {
    if (!ghost) return;
    const s = scroller?.();
    if (s) {
      const r = s.getBoundingClientRect();
      const v = y < r.top + 90 ? -Math.min(22, (r.top + 90 - y) / 4) : y > r.bottom - 90 ? Math.min(22, (y - r.bottom + 90) / 4) : 0;
      if (v) { const was = s.scrollTop; s.scrollTop += v; if (s.scrollTop !== was) paint(); }
    }
    requestAnimationFrame(roll);
  };
  const move = (ev) => {
    x = ev.clientX;
    y = ev.clientY;
    if (!ghost) {
      if (Math.hypot(x - x0, y - y0) < 6) return;
      ghost = document.createElement('div');
      ghost.className = 'dk-ghost';
      ghost.innerHTML = `${ic('grip')}${esc(name)}`;
      mark = document.createElement('div');
      mark.className = 'dk-mark';
      document.body.append(mark, ghost);
      document.body.classList.add('dk-dragging');
      roll();
    }
    ev.preventDefault();
    paint();
  };
  const end = (ok) => {
    window.removeEventListener('pointermove', move);
    window.removeEventListener('pointerup', up);
    window.removeEventListener('pointercancel', stop);
    window.removeEventListener('keydown', esc1, true);
    if (!ghost) return;
    ghost.remove();
    mark.remove();
    ghost = null;
    document.body.classList.remove('dk-dragging');
    DK.quiet = Date.now() + 300; // the click that comes after isn't one
    if (ok && to) to.run();
  };
  const up = () => end(true);
  const stop = () => end(false);
  const esc1 = (ev) => { if (ev.key === 'Escape' && ghost) { ev.stopPropagation(); end(false); } };
  window.addEventListener('pointermove', move);
  window.addEventListener('pointerup', up);
  window.addEventListener('pointercancel', stop);
  window.addEventListener('keydown', esc1, true);
}
// Where among `items` a point falls: before or after the nearest one (beside it when it isn't the
// full width of `box`, above or below it when it is).
function dkBetween(items, box, gap, run) {
  return (x, y) => {
    let el = null, near = Infinity, r = null;
    for (const it of items()) {
      const q = it.getBoundingClientRect();
      if (!q.width || !q.height) continue;
      const dx = Math.max(q.left - x, 0, x - q.right), dy = Math.max(q.top - y, 0, y - q.bottom);
      if (dx * dx + dy * dy < near) { near = dx * dx + dy * dy; el = it; r = q; }
    }
    if (!el) return null;
    const across = r.width < box().getBoundingClientRect().width * 0.8;
    const after = across ? x > r.left + r.width / 2 : y > r.top + r.height / 2;
    const mark = across ? { left: (after ? r.right + gap / 2 : r.left - gap / 2) - 2, top: r.top, width: 4, height: r.height }
      : { left: r.left, top: (after ? r.bottom + gap / 2 : r.top - gap / 2) - 2, width: r.width, height: 4 };
    return { mark, run: () => run(el, after) };
  };
}
// Put `id` before or after `at` in a list.
function dkPut(list, id, at, after, key = (x) => x) {
  const i = list.findIndex((x) => key(x) === id);
  if (i < 0 || id === at) return;
  const [it] = list.splice(i, 1);
  const j = list.findIndex((x) => key(x) === at);
  list.splice(j < 0 ? i : j + (after ? 1 : 0), 0, it);
}
// The menu: its bar, and its pages.
$('#nav').addEventListener('click', (e) => { if (DK.on) dkPartClick(e); });
$('#nav').addEventListener('pointerdown', (e) => {
  if (!DK.on || !deskOn()) return;
  if (e.target.closest('.dk-part')) { dkPartDown(e); return; }
  const it = e.target.closest('[data-nv]');
  if (!it || e.target.closest('.dk-x')) return;
  const id = it.dataset.nv;
  dkDrag(e, DESK_NAV[id][1], dkBetween(() => $$('#nav [data-nv]').filter((x) => x !== it), () => $('#nav'), 2, (el, after) => setCustom((c) => dkPut(c.desk.nav, id, el.dataset.nv, after))));
});
$('#now').addEventListener('pointerdown', (e) => { if (DK.on) dkPartDown(e); });

/* ---------- Home's sections ---------- */
const DK_SPANS = [[6, 'Full', 'Full width'], [4, '⅔', 'Two thirds'], [3, '½', 'Half'], [2, '⅓', 'A third']];
const dkSpan = (id, v) => dkSet((c) => { const s = c.home.find((x) => x.id === id); if (v === 6) delete s.span; else s.span = v; });
function dkSpanItems(id) {
  const cur = CUSTOM.home.find((x) => x.id === id)?.span || 6;
  return [{ head: 'Width on the page' }, ...DK_SPANS.map(([v, , label]) => ({ icon: v === cur ? 'check' : '', label, current: v === cur, run: () => dkSpan(id, v) }))];
}
// While the layout's being edited, each section has a cover over it to drag it by, with its width,
// its layout and × on it.
function dkHome() {
  if (!DK.on || S.route !== 'home') return;
  $$('.hs-wrap > .hs', view()).forEach((sec) => {
    if ($('.dk-sec', sec)) return;
    const id = sec.dataset.sec;
    const s = CUSTOM.home.find((x) => x.id === id);
    const name = s.title || HOME_SECTIONS[id].name;
    const c = document.createElement('div');
    c.className = 'dk-sec';
    c.innerHTML = `<div class="dk-bar">${ic('grip')}<b class="ellipsis">${esc(name)}</b><div class="seg">${DK_SPANS.map(([v, l, full]) => `<button data-span="${v}" class="${(s.span || 6) === v ? 'on' : ''}" title="${full}" aria-label="${esc(name)}: ${full.toLowerCase()}">${l}</button>`).join('')}</div><button class="iconbtn" data-lay title="Size and layout" aria-label="${esc(name)}: size and layout">${ic('grid')}</button><button class="iconbtn" data-off title="Take it off Home" aria-label="Take ${esc(name)} off Home">${ic('x')}</button></div>`;
    c.onclick = (e) => {
      e.stopPropagation();
      const sp = e.target.closest('[data-span]');
      if (sp) dkSpan(id, +sp.dataset.span);
      else if (e.target.closest('[data-lay]')) hsEdit(id);
      else if (e.target.closest('[data-off]')) dkSet((x) => { x.home.find((y) => y.id === id).on = false; });
    };
    c.onpointerdown = (e) => {
      if (e.target.closest('button')) return;
      const wrap = sec.parentElement;
      dkDrag(e, name, dkBetween(() => [...wrap.children].filter((x) => x !== sec), () => wrap, HS_GAP, (el, after) => dkSet((x) => dkPut(x.home, id, el.dataset.sec, after, (y) => y.id))), () => $('#main'));
    };
    sec.append(c);
  });
}
// A section just put back: into view.
function dkReveal(id) {
  const sec = $(`.hs[data-sec="${id}"]`, view());
  if (sec) sec.scrollIntoView({ block: 'center', behavior: 'smooth' });
  else if (S.route === 'home') toast(`${HOME_SECTIONS[id].name} is on Home, but there's nothing to show in it yet.`);
}
