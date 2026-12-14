'use strict';
/* Plex Hub UI — plain JS talking to the Rust backend through Tauri commands. */

const TAURI = window.__TAURI__;
const invoke = (cmd, args = {}) => TAURI.core.invoke(cmd, args);
const listen = (ev, cb) => TAURI.event.listen(ev, cb);

/* The same page runs in the Windows app and the Android app. On Android there's no library folder,
   import, devices, cleanup or ffmpeg (a phone can't reach the NAS share): the library is browsed in
   Plex, and those pages and buttons are hidden (class "desktop-only", or left out of menus). */
const IS_ANDROID = /\bAndroid\b/i.test(navigator.userAgent);
document.documentElement.classList.toggle('android', IS_ANDROID);
/* Android draws the page edge to edge, under see-through status and navigation bars (and a camera
   cutout), so each screen's own colours run beneath them. The app (MainActivity.kt) gives how far
   they reach in, read here at start and sent again when that changes (turning the phone, the
   keyboard). The page keeps its controls clear of them with --sat, --sab, --sal and --sar (top,
   bottom, left, right), which are 0 on Windows. */
function setSystemBars(b) {
  const r = document.documentElement.style;
  for (const [v, side] of [['--sat', 'top'], ['--sab', 'bottom'], ['--sal', 'left'], ['--sar', 'right']]) {
    r.setProperty(v, `${Math.max(0, Number(b?.[side]) || 0)}px`);
  }
}
window.plexHubInsets = setSystemBars;
try { if (window.PlexHubBars) setSystemBars(JSON.parse(window.PlexHubBars.insets())); } catch { /* not in the Android app */ }

/* ---------- customizing (the Customize page) ----------
   The look and layout the user picks: colours, the full-screen player's buttons, the menu, Home, the
   start page and the size of album covers. Kept on this device and applied at start and on change. */
const CUSTOM_DEFAULTS = {
  accent: '#2f6fed', // buttons, selections and highlights
  base: 'dark', // background: 'dark', 'black' (OLED), 'dim' (softer) or 'tint' (tinted with the accent)
  npColor: 'cover', // full-screen player: 'cover' (colour from each cover), 'accent', 'plain' or 'black'
  glass: 'off', // the top bar, menu and player bar: 'off' (solid), or 'black' or 'clear' glass the page scrolls under
  // Getting around: 'side' (the sidebar; on a phone the menu behind ☰) or 'bar' (a bar of buttons
  // floating along the bottom, ☰ still opening the menu). The bar's buttons in order, each shown or
  // not (see BAR_ITEMS), their size and whether their names show under them.
  navStyle: 'side',
  bar: [
    { id: 'home', on: true }, { id: 'library', on: true }, { id: 'albums', on: true }, { id: 'artists', on: true }, { id: 'tracks', on: false },
    { id: 'playlists', on: true }, { id: 'downloads', on: false }, { id: 'friends', on: false }, { id: 'stats', on: false }, { id: 'nowplaying', on: false }, { id: 'plex', on: false }, { id: 'import', on: false },
    { id: 'cleanup', on: false }, { id: 'customize', on: false }, { id: 'settings', on: true }, { id: 'menu', on: false },
  ],
  barSize: 'm',
  barLabels: true,
  // The bottom bar and the player above it: 'round' (pill-shaped) or 'soft' (rounded squares).
  barShape: 'round',
  // The library pages (Library, Albums, Artists, genres...): 'covers' (a grid) or 'list' (rows).
  libView: 'covers',
  // The Library page: its banner (how many songs) and its tiles, shown or not, in order (LIB_CATS).
  libHero: true,
  lib: ['artists', 'albums', 'tracks', 'genres', 'playlists', 'compilations', 'years', 'moods', 'styles', 'downloaded'].map((id) => ({ id, on: true })),
  // The player bar's play button: 'round' (white circle) or 'plain' (an outline, like Next).
  playBtn: 'round',
  lyrTuck: true, // full-screen player: tuck the title and buttons away while lyrics play (npTuck)
  npTabs: true, // full-screen player: the tabs along the bottom (off: the player takes their room)
  covers: 'm', // album cover size: 's', 'm' or 'l'
  start: 'home', // the page shown at start
  // The full-screen player's buttons in order, each beside the controls ('row'), a tab along the
  // bottom ('tab'), between the times under the progress bar ('bar', the format), in the top right
  // corner ('top', Lyrics) or hidden ('off'). See NP_ITEMS.
  np: [
    { id: 'like', at: 'row' }, { id: 'format', at: 'row' }, { id: 'cast', at: 'row' }, { id: 'output', at: 'row' },
    { id: 'playlist', at: 'row' }, { id: 'dj', at: 'row' }, { id: 'volume', at: 'row' },
    { id: 'history', at: 'tab' }, { id: 'queue', at: 'tab' }, { id: 'lyrics', at: 'tab' }, { id: 'related', at: 'tab' },
  ],
  nav: [], // menu entries hidden from the sidebar
  // Home's sections, top to bottom (HOME_SECTIONS), each shown or not, and each with its own layout
  // if it's been changed (HOME_LOOK has the usual one): look 'row' (scrolls sideways) or 'grid';
  // card 'cover' (big pictures) or 'list' (a small picture beside the name); rows; cols (0: as many
  // as fit); and title, a name of your own ('' for the usual one).
  home: ['heroes', 'mixes', 'favorites', 'pinned', 'live', 'recent', 'played', 'playlists', 'favArtists', 'again', 'most', 'rated', 'rediscover', 'downloaded', 'shortcuts']
    .map((id) => ({ id, on: ['heroes', 'mixes', 'favorites', 'pinned', 'live', 'recent', 'played', 'playlists', 'shortcuts'].includes(id) })),
  // The bars in the colours of the cover of the song playing (glassTint): 'off', 'player' (the player
  // bar only) or 'all' (the top bar, menu and bottom bar too).
  glassTint: 'off',
  // Home's banner (an image, GIF or video of your own; BANNER): shown, its height, and which part
  // of it shows when it's cropped.
  banner: false,
  bannerH: 40, // its height, as a share of the screen's (%): BANNER_H's range
  bannerPos: 'center',
  // A playlist's page (viewPlaylist): behind it, 'blur' (its cover blurred across the top, fading
  // into the page), 'wash' (blurred behind the whole page), 'fade' (a colour from the cover, fading
  // down) or 'plain'; and the colour of its glass buttons and song list: 'art' (from the cover),
  // 'clear', 'dark' or a #rrggbb colour.
  plBg: 'blur',
  plGlass: 'art',
};
const CUSTOM_CHOICES = { base: ['dark', 'black', 'dim', 'tint'], npColor: ['cover', 'accent', 'plain', 'black'], glass: ['off', 'black', 'clear'], navStyle: ['side', 'bar'], barSize: ['s', 'm', 'l'], barShape: ['round', 'soft'], libView: ['covers', 'list'], playBtn: ['round', 'plain'], covers: ['s', 'm', 'l'], start: ['home', 'library', 'albums', 'artists', 'tracks', 'plex'], bannerPos: ['top', 'center', 'bottom'], glassTint: ['off', 'player', 'all'], plBg: ['blur', 'wash', 'fade', 'plain'] };
const BANNER_H = { min: 5, max: 90 }; // the banner's height slider, in % of the screen's height
function loadCustom() {
  let saved = {};
  try { saved = JSON.parse(localStorage.getItem('mh-custom') || '{}') || {}; } catch { /* defaults */ }
  const d = structuredClone(CUSTOM_DEFAULTS);
  const c = { ...d };
  if (/^#[0-9a-f]{6}$/i.test(saved.accent || '')) c.accent = saved.accent.toLowerCase();
  for (const [k, ok] of Object.entries(CUSTOM_CHOICES)) if (ok.includes(saved[k])) c[k] = saved[k];
  if (typeof saved.lyrTuck === 'boolean') c.lyrTuck = saved.lyrTuck;
  if (typeof saved.npTabs === 'boolean') c.npTabs = saved.npTabs;
  if (typeof saved.barLabels === 'boolean') c.barLabels = saved.barLabels;
  if (saved.glassTint === true) c.glassTint = 'all'; // (0.3.45 had it on or off, for every bar)
  if (typeof saved.banner === 'boolean') c.banner = saved.banner;
  if (Number.isFinite(saved.bannerH)) c.bannerH = Math.round(Math.min(BANNER_H.max, Math.max(BANNER_H.min, saved.bannerH)));
  else if (saved.bannerSize) c.bannerH = { s: 30, m: 40, l: 56 }[saved.bannerSize] || 40; // (0.3.47 and before: three sizes)
  // Lists keep their saved order; entries that no longer exist go, new ones (added in an update) join
  // just before the entry they come before by default (History before Up next), or at the end.
  const merge = (list, def, check) => {
    const out = (Array.isArray(list) ? list : []).filter((x) => x && def.some((y) => y.id === x.id) && check(x));
    for (let i = def.length - 1; i >= 0; i--) {
      if (out.some((x) => x.id === def[i].id)) continue;
      const at = i + 1 < def.length ? out.findIndex((x) => x.id === def[i + 1].id) : -1;
      if (at >= 0) out.splice(at, 0, def[i]); else out.push(def[i]);
    }
    return out.map((x) => ({ ...x }));
  };
  c.np = merge(saved.np, d.np, (x) => ['row', 'tab', 'bar', 'top', 'off'].includes(x.at));
  c.home = merge(saved.home, d.home, (x) => typeof x.on === 'boolean').map(homeLookClean);
  c.bar = merge(saved.bar, d.bar, (x) => typeof x.on === 'boolean');
  // Downloads (new in 0.3.56) and Friends (0.3.58) start on the bar for a bar set up before them.
  for (const id of ['downloads', 'friends']) if (Array.isArray(saved.bar) && !saved.bar.some((x) => x?.id === id)) c.bar.find((x) => x.id === id).on = true;
  c.lib = merge(saved.lib, d.lib, (x) => typeof x.on === 'boolean');
  if (typeof saved.libHero === 'boolean') c.libHero = saved.libHero;
  if (['art', 'clear', 'dark'].includes(saved.plGlass) || /^#[0-9a-f]{6}$/i.test(saved.plGlass || '')) c.plGlass = saved.plGlass.toLowerCase();
  c.nav = Array.isArray(saved.nav) ? saved.nav.filter((x) => typeof x === 'string') : [];
  return c;
}
// A Home section's saved layout, with anything that isn't a layout left out (so the usual one shows).
function homeLookClean(x) {
  const o = { id: x.id, on: x.on };
  if (['row', 'grid'].includes(x.look)) o.look = x.look;
  if (['cover', 'list'].includes(x.card)) o.card = x.card;
  if (Number.isInteger(x.rows) && x.rows >= 1 && x.rows <= 6) o.rows = x.rows;
  if (Number.isInteger(x.cols) && x.cols >= 0 && x.cols <= 6) o.cols = x.cols;
  if (Number.isFinite(x.size) && x.size >= 0.5 && x.size <= 2 && Math.abs(x.size - 1) > 0.001) o.size = Math.round(x.size * 100) / 100;
  if (Number.isFinite(x.wide) && x.wide >= 0.5 && x.wide <= 2.5 && Math.abs(x.wide - 1) > 0.001) o.wide = Math.round(x.wide * 100) / 100;
  if (typeof x.title === 'string' && x.title.trim()) o.title = x.title.trim().slice(0, 60);
  return o;
}
let CUSTOM = loadCustom();
function saveCustom() {
  try { localStorage.setItem('mh-custom', JSON.stringify(CUSTOM)); } catch { /* kept for this session */ }
}
// [hue 0..360, saturation 0..100, lightness 0..100] of a #rrggbb colour.
function hexHsl(hex) {
  const n = parseInt(hex.slice(1), 16);
  const [h, s, l] = rgbToHsl((n >> 16) & 255, (n >> 8) & 255, n & 255);
  return [Math.round(h), Math.round(s * 100), Math.round(l * 100)];
}
// The accent and background colours as CSS variables (styles.css uses --blue for the accent).
function applyCustom() {
  const r = document.documentElement;
  const [h, s, l] = hexHsl(CUSTOM.accent);
  const set = (k, v) => r.style.setProperty(k, v);
  set('--blue', CUSTOM.accent);
  set('--blue-hi', `hsl(${h} ${s}% ${Math.min(l + 9, 88)}%)`);
  set('--blue-soft', `hsl(${h} ${s}% ${l}% / .2)`);
  set('--blue-text', `hsl(${h} ${Math.min(s, 100)}% ${Math.max(l + 26, 80)}%)`);
  // bg, side, surface, surface-2, hover, active, line, line-2, dock, panel, modal, menu, btn-hover
  const shades = {
    dark: ['#0b0b0c', '#0b0b0c', '#141416', '#1c1c1f', '#18181a', '#242427', '#222225', '#323236', '#0d0d0e', '#111113', '#161618', '#1c1c1ef5', '#2a2a2e'],
    black: ['#000000', '#000000', '#0f0f11', '#18181b', '#121214', '#1f1f22', '#1b1b1e', '#2b2b2f', '#040405', '#09090a', '#111113', '#151517f5', '#232327'],
    dim: ['#1a1a1d', '#161619', '#242428', '#2d2d32', '#27272b', '#34343a', '#303035', '#404046', '#1d1d20', '#202024', '#26262a', '#2a2a2ff5', '#38383e'],
  };
  const ts = Math.min(s, 28);
  const tint = (L, sat = ts, a = '') => `hsl(${h} ${sat}% ${L}%${a})`;
  const v = shades[CUSTOM.base] || [tint(6), tint(6), tint(10), tint(14, ts * 0.85), tint(9), tint(17, ts * 0.8), tint(15, ts * 0.7), tint(22, ts * 0.6), tint(7), tint(8), tint(10), tint(13, ts, ' / .96'), tint(19, ts * 0.8)];
  ['--bg', '--side', '--surface', '--surface-2', '--hover', '--active', '--line', '--line-2', '--dock', '--panel', '--modal', '--menu', '--btn-hover'].forEach((k, i) => set(k, v[i]));
  r.classList.remove('cov-s', 'cov-l');
  if (CUSTOM.covers !== 'm') r.classList.add(`cov-${CUSTOM.covers}`);
  r.classList.remove('glass', 'glass-black', 'glass-clear');
  if (CUSTOM.glass !== 'off') r.classList.add('glass', `glass-${CUSTOM.glass}`);
  r.classList.toggle('nav-bar', CUSTOM.navStyle === 'bar');
  r.classList.toggle('lib-list', CUSTOM.libView === 'list');
  r.classList.toggle('play-plain', CUSTOM.playBtn === 'plain');
  r.classList.toggle('bars-soft', CUSTOM.barShape === 'soft');
}
applyCustom();
// The top bar's, player bar's and bottom bar's heights (--tb-h, --dock-h, --bar-h): with glass the
// page runs on under the first two, and the bottom bar floats over it; it starts and ends clear of
// them. And the bottom bar's width (--bar-w), which the player above it takes.
if (window.ResizeObserver) {
  const tb = document.getElementById('topbar');
  const dock = document.getElementById('dock');
  const bar = document.getElementById('navbar');
  const ro = new ResizeObserver(() => {
    const r = document.documentElement.style;
    r.setProperty('--tb-h', `${tb.offsetHeight}px`);
    r.setProperty('--dock-h', `${dock.offsetHeight}px`);
    r.setProperty('--bar-h', `${bar.offsetHeight}px`);
    if (bar.offsetWidth) r.setProperty('--bar-w', `${bar.offsetWidth}px`); else r.removeProperty('--bar-w');
  });
  ro.observe(tb);
  ro.observe(dock);
  ro.observe(bar);
}
// Phone-sized window: the sidebar slides in, the player bar is a mini player, tables lose columns.
const NARROW_MQ = matchMedia('(max-width: 760px)');
const NARROW = () => NARROW_MQ.matches;

const S = {
  // source: where the library pages come from: 'local' (the scanned folder), 'plex', or 'none'.
  source: 'none',
  settings: null, profiles: [], albums: [], albumById: new Map(), tracks: null,
  art: new Map(), q: '', chip: 'all', sel: new Set(), devices: [], devCfg: {},
  importGroups: [], plexPlaylists: null, report: null, route: 'home',
  modal: null, drawer: null, menu: null, io: null, job: null, jobLabel: '', running: false,
  gridSource: null, tsort: { key: 'title', dir: 1 }, onScroll: null,
};
// Playlists downloaded to play offline (core/src/offline.rs): files: song key -> its saved file (the
// player plays that instead of streaming); playlists: what's kept; busy: the playlist downloading
// now; progress: how far it is ({ key, done, total }).
const OFF = { files: new Map(), playlists: [], size: 0, busy: '', progress: null };

/* ---------- helpers ---------- */
const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];
const esc = (v) => String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const plural = (n, w) => `${n.toLocaleString()} ${w}${n === 1 ? '' : 's'}`;
const view = () => $('#view');

function fmtBytes(n) {
  if (!n) return '0 B';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return `${n.toFixed(n >= 100 || i === 0 ? 0 : 1)} ${u[i]}`;
}
function fmtDur(s) {
  s = Math.round(s || 0);
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
  return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
}
function fmtLong(s) {
  const h = Math.floor(s / 3600), m = Math.round((s % 3600) / 60);
  return h ? `${h} h ${m} min` : `${m} min`;
}
function fmtAgo(ts) {
  if (!ts) return 'never';
  const d = Date.now() / 1000 - ts;
  if (d < 90) return 'just now';
  if (d < 3600) return `${Math.round(d / 60)} min ago`;
  if (d < 86400) return `${Math.round(d / 3600)} h ago`;
  return new Date(ts * 1000).toLocaleDateString();
}
// Surround layouts by channel count ('' for stereo).
const layoutName = (n) => ({ 1: 'mono', 3: '2.1', 4: '4.0', 5: '5.0', 6: '5.1', 7: '6.1', 8: '7.1' })[n] || (n > 8 ? `${n} ch` : '');
function fmtFormat(t) {
  const c = (t.codec || '?').toUpperCase();
  const lay = t.channels > 2 ? ` ${layoutName(t.channels)}` : '';
  if (t.sample_rate && ['FLAC', 'ALAC', 'WAV', 'AIFF'].includes(c)) {
    const k = t.sample_rate / 1000;
    return `${c} ${Number.isInteger(k) ? k : k.toFixed(1)}/${t.bit_depth || 16}${lay}`;
  }
  if (t.bitrate) return `${c} ${t.bitrate} kbps${lay}`;
  return c + lay;
}
const isHires = (t) => ['flac', 'alac', 'wav', 'aiff'].includes((t.codec || '').toLowerCase()) && ((t.bit_depth || 0) > 16 || (t.sample_rate || 0) > 48000);
function relToLib(p) {
  const root = (S.settings?.library_path || '').replace(/[\\/]+$/, '');
  if (root && p.toLowerCase().startsWith(root.toLowerCase())) return p.slice(root.length).replace(/^[\\/]/, '');
  return p;
}
function debounce(fn, ms) {
  let t;
  return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); };
}
// action: optional { label, run } shown as a button in the toast (e.g. Undo).
function toast(msg, kind = 'info', ms = 4500, action = null) {
  const el = document.createElement('div');
  el.className = `toast ${kind}`;
  el.textContent = msg;
  if (action) {
    const b = document.createElement('button');
    b.className = 'toast-act';
    b.textContent = action.label;
    b.onclick = (e) => { e.stopPropagation(); el.remove(); action.run(); };
    el.append(b);
  }
  $('#toasts').append(el);
  setTimeout(() => el.remove(), ms);
  el.onclick = () => el.remove();
}
async function call(cmd, args = {}, opts = {}) {
  try {
    return await invoke(cmd, args);
  } catch (e) {
    if (!opts.quiet) toast(String(e), 'error', 9000);
    throw e;
  }
}
async function saveSettings(mutate) {
  const s = structuredClone(S.settings);
  mutate(s);
  S.settings = await call('save_settings', { settings: s });
  return S.settings;
}
const pickFolder = (title) => call('pick_folder', { title });

/* ---------- icons ---------- */
const ICONS = {
  home: '<path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"/>',
  library: '<path d="M5 4v16M9.5 4v16"/><path d="m14 4.6 5 14.8"/>',
  tag: '<path d="M3.5 12V4.5a1 1 0 0 1 1-1H12l8.5 8.5-8.5 8.5z"/><circle cx="8" cy="8" r="1.5"/>',
  layers: '<path d="m12 3.5 8.5 4.5-8.5 4.5L3.5 8z"/><path d="m3.5 12.5 8.5 4.5 8.5-4.5"/><path d="m3.5 16.5 8.5 4.5 8.5-4.5"/>',
  smile: '<circle cx="12" cy="12" r="8.5"/><path d="M8.5 14.2a4.5 4.5 0 0 0 7 0"/><path d="M9.2 9.6h.01M14.8 9.6h.01" stroke-width="2.4"/>',
  calendar: '<rect x="3.5" y="5" width="17" height="15.5" rx="2"/><path d="M3.5 10h17M8 3v4M16 3v4"/>',
  stack: '<rect x="7.5" y="7.5" width="13" height="13" rx="1.5"/><path d="M4 16.5V5.5A1.5 1.5 0 0 1 5.5 4h11"/>',
  download: '<path d="M12 4v11m0 0-4.5-4.5M12 15l4.5-4.5"/><path d="M5 19.5h14"/>',
  grid: '<rect x="4" y="4" width="7" height="7" rx="1.5"/><rect x="13" y="4" width="7" height="7" rx="1.5"/><rect x="4" y="13" width="7" height="7" rx="1.5"/><rect x="13" y="13" width="7" height="7" rx="1.5"/>',
  list: '<path d="M9 6h11M9 12h11M9 18h11"/><path d="M4.5 6h.01M4.5 12h.01M4.5 18h.01" stroke-width="2.6"/>',
  album: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="2.5"/><path d="M12 6.5A5.5 5.5 0 0 0 6.5 12"/>',
  artist: '<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3M8.5 21h7"/>',
  tracks: '<path d="M9 18V5l11-2v13"/><circle cx="6.5" cy="18" r="2.5"/><circle cx="17.5" cy="16" r="2.5"/>',
  playlist: '<path d="M4 6h11M4 11h11M4 16h6"/><path d="M19 9v8"/><circle cx="17" cy="17.5" r="2"/>',
  device: '<rect x="6" y="2.5" width="12" height="19" rx="2.5"/><circle cx="12" cy="15" r="3"/><path d="M9.5 6.5h5"/>',
  folder: '<path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>',
  import: '<path d="M12 3v12m0 0-4-4m4 4 4-4"/><path d="M4 15v3a3 3 0 0 0 3 3h10a3 3 0 0 0 3-3v-3"/>',
  cleanup: '<path d="M12 3l1.8 4.2L18 9l-4.2 1.8L12 15l-1.8-4.2L6 9l4.2-1.8z"/><path d="M19 15l.8 1.7 1.7.8-1.7.8L19 20l-.8-1.7-1.7-.8 1.7-.8z"/>',
  plex: '<path d="M8 4h4l5 8-5 8H8l5-8z"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>',
  search: '<circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/>',
  back: '<path d="m15 18-6-6 6-6"/>',
  fwd: '<path d="m9 18 6-6-6-6"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  edit: '<path d="M4 20h4L19 9l-4-4L4 16z"/>',
  globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
  image: '<rect x="3" y="4" width="18" height="16" rx="2"/><circle cx="9" cy="10" r="2"/><path d="m21 16-5-5-9 9"/>',
  video: '<rect x="2.5" y="6" width="13" height="12" rx="2"/><path d="m15.5 10.5 6-3.5v10l-6-3.5z"/>',
  trash: '<path d="M4 7h16M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13"/>',
  eject: '<path d="M5 15h14L12 6z"/><path d="M5 19h14"/>',
  sync: '<path d="M4 12a8 8 0 0 1 14-5.3L20 9M20 4v5h-5"/><path d="M20 12a8 8 0 0 1-14 5.3L4 15M4 20v-5h5"/>',
  menu: '<path d="M4 7h16M4 12h16M4 17h16"/>',
  stop: '<rect x="7" y="7" width="10" height="10" rx="1.5"/>',
  clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  up: '<path d="m6 15 6-6 6 6"/>',
  play: '<path d="M7 4.5v15l12.5-7.5z" fill="currentColor"/>',
  pause: '<rect x="6.5" y="4.5" width="4" height="15" rx="1.2" fill="currentColor"/><rect x="13.5" y="4.5" width="4" height="15" rx="1.2" fill="currentColor"/>',
  prev: '<path d="M18 6v12l-9-6z"/><path d="M6 6v12"/>',
  next: '<path d="M6 6v12l9-6z"/><path d="M18 6v12"/>',
  shuffle: '<path d="M3 7h3.5a4 4 0 0 1 3.3 1.7l4.4 6.6a4 4 0 0 0 3.3 1.7H21"/><path d="M3 17h3.5a4 4 0 0 0 3.3-1.7M14.2 8.7A4 4 0 0 1 17.5 7H21"/><path d="m18 4 3 3-3 3M18 14l3 3-3 3"/>',
  repeat: '<path d="M4 11V9a3 3 0 0 1 3-3h13"/><path d="m17 3 3 3-3 3"/><path d="M20 13v2a3 3 0 0 1-3 3H4"/><path d="m7 21-3-3 3-3"/>',
  repeat1: '<path d="M4 11V9a3 3 0 0 1 3-3h13"/><path d="m17 3 3 3-3 3"/><path d="M20 13v2a3 3 0 0 1-3 3H4"/><path d="m7 21-3-3 3-3"/><path d="M11 10.5l1.5-1v5"/>',
  heart: '<path d="M12 20s-7.5-4.6-7.5-10.2A4.2 4.2 0 0 1 12 7.3a4.2 4.2 0 0 1 7.5 2.5C19.5 15.4 12 20 12 20z"/>',
  star: '<path d="M12 3.6l2.6 5.3 5.8.85-4.2 4.1 1 5.8L12 16.9l-5.2 2.75 1-5.8-4.2-4.1 5.8-.85z"/>',
  pin: '<path d="M9 3.5h6l-1 5.5 3.5 3v2h-11v-2L10 9z"/><path d="M12 14v6.5"/>',
  minus: '<path d="M5 12h14"/>',
  chart: '<path d="M5 20v-8M10 20V5M15 20v-6M20 20V9"/>',
  sparkle: '<path d="M12 3.5l1.9 5.6 5.6 1.9-5.6 1.9-1.9 5.6-1.9-5.6-5.6-1.9 5.6-1.9z"/><path d="M19 15.5l.7 2 2 .7-2 .7-.7 2-.7-2-2-.7 2-.7z"/>',
  eq: '<path d="M4 7h9M17 7h3M4 12h3M11 12h9M4 17h11M19 17h1"/><circle cx="15" cy="7" r="2"/><circle cx="9" cy="12" r="2"/><circle cx="17" cy="17" r="2"/>',
  wifi: '<path d="M2.5 9a14 14 0 0 1 19 0M5.5 12.5a9.5 9.5 0 0 1 13 0M8.6 15.9a5 5 0 0 1 6.8 0"/><path d="M12 19.5h.01" stroke-width="2.6"/>',
  right: '<path d="m9 5 7 7-7 7"/>',
  levels: '<path d="M5 20v-6M10 20V6M15 20v-9M20 20V9"/>',
  dj: '<path d="M4 15v-3a8 8 0 0 1 16 0v3"/><rect x="3" y="14" width="4.5" height="7" rx="1.5"/><rect x="16.5" y="14" width="4.5" height="7" rx="1.5"/>',
  queue: '<path d="M4 6h12M4 11h12M4 16h7"/><path d="M15 14.5v6l4.5-3z"/>',
  output: '<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M8 20h8M12 16v4"/>',
  cast: '<path d="M3 8.5V6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-6"/><path d="M3 12a8 8 0 0 1 8 8M3 16a4 4 0 0 1 4 4"/><path d="M3.2 19.8h.1"/>',
  phone: '<rect x="7" y="2.5" width="10" height="19" rx="2.5"/><path d="M11 18.5h2"/>',
  more: '<path d="M5 12h.01M12 12h.01M19 12h.01" stroke-width="3.2"/>',
  moreV: '<path d="M12 5h.01M12 12h.01M12 19h.01" stroke-width="3.2"/>',
  moon: '<path d="M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5z"/>',
  x: '<path d="M6 6l12 12M18 6 6 18"/>',
  check: '<path d="m5 12.5 4.5 4.5L19 7"/>',
  speaker: '<rect x="6" y="3" width="12" height="18" rx="2"/><circle cx="12" cy="14" r="3"/><circle cx="12" cy="7.5" r="1"/>',
  volume: '<path d="M4 10v4h4l5 4V6L8 10z"/><path d="M16.5 9a4 4 0 0 1 0 6M19 6.5a7.5 7.5 0 0 1 0 11"/>',
  down: '<path d="m6 9 6 6 6-6"/>',
  expand: '<path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>',
  collapse: '<path d="M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5"/>',
  viz: '<path d="M4 20v-5M8 20V9M12 20V4M16 20v-8M20 20v-3"/>',
  lyrics: '<path d="M5.5 4h13A1.5 1.5 0 0 1 20 5.5v9a1.5 1.5 0 0 1-1.5 1.5H10l-4.5 4v-4A1.5 1.5 0 0 1 4 14.5v-9A1.5 1.5 0 0 1 5.5 4z"/><path d="M8 8.5h8M8 12h5"/>',
  playlistAdd: '<path d="M4 6h12M4 11h12M4 16h7"/><path d="M18 13v8M14 17h8"/>',
  related: '<circle cx="9" cy="12" r="5.5"/><circle cx="15" cy="12" r="5.5"/>',
  history: '<path d="M3.5 12a8.5 8.5 0 1 0 2.5-6L3.5 8.5"/><path d="M3.5 4v4.5H8"/><path d="M12 7.5V12l3 2"/>',
  palette: '<path d="M12 3a9 9 0 1 0 0 18c1.2 0 2-.9 2-2 0-.5-.2-1-.5-1.3-.3-.4-.5-.8-.5-1.3 0-1.1.9-1.9 2-1.9h2a4 4 0 0 0 4-4C21 6.5 17 3 12 3z"/><circle cx="7.5" cy="11.5" r="1.2"/><circle cx="10" cy="7.5" r="1.2"/><circle cx="14.5" cy="7.5" r="1.2"/>',
  share: '<path d="M12 15V3m0 0L7 8m5-5 5 5"/><path d="M5 14v5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5"/>',
  users: '<circle cx="9" cy="8" r="3.5"/><path d="M2.5 20a6.5 6.5 0 0 1 13 0"/><path d="M15.5 4.7a3.5 3.5 0 0 1 0 6.6M17.5 14.2A6.5 6.5 0 0 1 21.5 20"/>',
  grip: '<path d="M9 6h.01M9 12h.01M9 18h.01M15 6h.01M15 12h.01M15 18h.01"/>',
};
const ic = (name, cls = '') => `<svg class="i ${cls}" viewBox="0 0 24 24" aria-hidden="true">${ICONS[name] || ''}</svg>`;
// Style attribute showing an image as a tile's cover ('' when there's no image).
const bgArt = (url) => (url ? ` style="background-image:url('${esc(url)}')"` : '');

/* ---------- overlays ---------- */
function closeModal() {
  if (S.modal) { S.modal.forEach((e) => e.remove()); S.modal = null; }
  if (S.onModalClose) { const f = S.onModalClose; S.onModalClose = null; f(); }
}
function modal(title, body, foot = '', wide = false) {
  closeModal();
  const scrim = document.createElement('div');
  scrim.className = 'scrim modal-scrim';
  scrim.onclick = closeModal;
  const m = document.createElement('div');
  m.className = `modal${wide ? ' wide' : ''}`;
  m.setAttribute('role', 'dialog');
  m.innerHTML = `<div class="modal-head"><h2>${esc(title)}</h2><button class="x" data-close aria-label="Close">×</button></div>
    <div class="modal-body">${body}</div>${foot ? `<div class="modal-foot">${foot}</div>` : ''}`;
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  document.body.append(scrim, m);
  S.modal = [scrim, m];
  return m;
}
function closeDrawer() {
  if (S.drawer) { S.drawer.forEach((e) => e.remove()); S.drawer = null; }
}
function drawer(html) {
  closeDrawer();
  const scrim = document.createElement('div');
  scrim.className = 'scrim';
  scrim.onclick = closeDrawer;
  const d = document.createElement('div');
  d.className = 'drawer';
  d.setAttribute('role', 'dialog');
  d.innerHTML = html;
  $$('[data-close]', d).forEach((b) => (b.onclick = closeDrawer));
  document.body.append(scrim, d);
  S.drawer = [scrim, d];
  return d;
}
function closeMenu() {
  if (S.menu) { S.menu.el.remove(); S.menu.onClose?.(); S.menu = null; }
}
/* items: [{icon, label, run}] or '-' for a divider */
function contextMenu(x, y, items, onClose) {
  closeMenu();
  const el = document.createElement('div');
  el.className = 'ctx-menu';
  el.setAttribute('role', 'menu');
  // Items: '-' a line, { head } a small heading, { icon, label, hint?, run } a choice (hint: a
  // second, smaller line saying what it does).
  el.innerHTML = items.map((it, i) => (it === '-' ? '<hr>' : it.head ? `<div class="ctx-head">${esc(it.head)}</div>`
    : `<button role="menuitem" data-i="${i}">${ic(it.icon)}${it.hint ? `<span class="ctx-two"><span>${esc(it.label)}</span><small>${esc(it.hint)}</small></span>` : esc(it.label)}</button>`)).join('');
  document.body.append(el);
  const r = el.getBoundingClientRect();
  el.style.left = `${Math.min(x, innerWidth - r.width - 8)}px`;
  el.style.top = `${Math.min(y, innerHeight - r.height - 8)}px`;
  $$('button', el).forEach((b) => (b.onclick = () => { const it = items[+b.dataset.i]; closeMenu(); it.run(); }));
  S.menu = { el, onClose };
  // Focus starts on the item marked current (e.g. the chosen setting), else the first. (Not on a
  // touch screen, where the focused item would look already chosen.)
  const cur = items.findIndex((it) => it.current);
  if (!matchMedia('(hover: none)').matches) (cur >= 0 ? $(`button[data-i="${cur}"]`, el) : $('button', el))?.focus();
}
document.addEventListener('mousedown', (e) => { if (S.menu && !S.menu.el.contains(e.target)) closeMenu(); });
document.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape') return;
  if (S.menu) closeMenu();
  else if (S.modal) closeModal();
  else if (S.drawer) closeDrawer();
  else if (NP.open) { if ($('#npScroll')?.scrollTop > 40) npShowQueue(false); else closeNowPlaying(); }
});
window.addEventListener('blur', closeMenu);

// Phones: the sidebar slides in over the page (the ☰ button in the top bar).
function toggleNav(open = !document.body.classList.contains('nav-open')) {
  document.body.classList.toggle('nav-open', open);
}
$('#navScrim').onclick = () => toggleNav(false);
// Android's back button or gesture (MainActivity.kt asks this first): close whatever is on top, else
// go back a page. False when there's nothing left, and the app then goes to the background.
window.plexHubBack = () => {
  if (S.menu) closeMenu();
  else if (S.modal) closeModal();
  else if ($('.hb-adjust')) bannerAdjustDone();
  else if (document.body.classList.contains('nav-open')) toggleNav(false);
  else if (S.drawer) closeDrawer();
  else if (NP.open) { if ($('#npScroll')?.scrollTop > 40) npShowQueue(false); else closeNowPlaying(); }
  else if (R.idx > 0) back();
  else return false;
  return true;
};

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

/* ---------- player: streams from Plex ---------- */
// What the engine can decode itself; anything else plays as Plex's MP3 conversion.
const ENGINE_CODECS = ['flac', 'mp3', 'aac', 'alac', 'vorbis', 'pcm', 'wav', 'aiff'];
// idle: a queue restored at start-up that hasn't been played yet (it must not start by itself).
// back / fwd: play history. back is the songs played before this one (most recent last), so Previous
// goes to the song that really played before it (with shuffle on, that isn't the one before it in
// the queue); fwd is the songs Previous went back past, so Next retraces them. Songs, not positions,
// are kept, since the queue can change in between.
// curId / next: the engine's ids for the song playing and the one it's been told comes next
// ({ idx, track, id, fwd?, key }), which it opens ahead of time and moves on to by itself.
// remote: the Plex play queue the songs came from, when Plexamp sent them ({ id, version, shuffled }).
// order: with shuffle on, the songs still to play, in the order they'll play (songs too, like back
// and fwd), so the queue can show what's coming.
const P = { queue: [], idx: -1, audio: new EngineAudio(), shuffle: false, repeat: 'off', fallback: false, scrobbled: false, dragging: false, idle: false, back: [], fwd: [], order: [], seq: 0, curId: 0, next: null, remote: null };
const ENGINE_AUDIO = P.audio;
// Casting (see "casting" further down). on: playing on another player (P.audio is then `audio`);
// player: that player; session: the engine's for it; queueId/version: the Plex play queue it plays;
// items: the songs of that queue (P.queue holds them); want: a song just skipped to, until the
// player reports it; players: the cast list (listedAt: when it was read); busy: a player being
// connected to; panel: the cast panel when open.
const CAST = { on: false, player: null, session: 0, queueId: '', version: 0, items: new WeakSet(), want: null, audio: new CastAudio(), players: null, listedAt: 0, finding: false, findError: '', busy: '', panel: null, refreshing: false };
// The sleep timer (see "sleep timer" further down). until: when it pauses the music (ms, 0: off);
// end: it stops at the end of the song instead; id: the app's number for its timer; tick: the
// countdown's interval.
const SLEEP = { until: 0, end: false, id: 0, tick: 0 };
// Friends (see "friends" further down). list: the people the server is shared with (null until
// read; at: when), error: why they couldn't be. TG: listening together: host (this app hosting:
// the listeners' playlists, the count it last wrote, when each checked in), follow (listening along
// with someone), invites (sessions you're invited to), told (ones already announced).
const FRIENDS = { list: null, at: 0, error: '', loading: null };
const TG = { host: null, follow: null, invites: [], told: new Set(), seenSeek: null };
try { const v = parseFloat(localStorage.getItem('mh-volume')); if (v >= 0 && v <= 1) P.audio.volume = v; } catch { /* ignore */ }
const curTrack = () => P.queue[P.idx];
const trackDuration = () => (Number.isFinite(P.audio.duration) && P.audio.duration > 0 ? P.audio.duration : curTrack()?.duration || 0);
const pathKey = (p) => (p || '').replace(/\\/g, '/').toLowerCase();

function needPlex() {
  if (S.settings?.plex?.section_key) return false;
  toast('To play music, connect Plex and pick your music library on the Plex page.', 'warn', 6000);
  return true;
}
// opts: { offset } seconds into the first song; { remote } the Plex play queue it came from.
function playTracks(list, start = 0, shuffle, opts = {}) {
  list = (list || []).filter((t) => t.stream_url || t.transcode_url);
  if (!list.length) { toast('Nothing here can be played from Plex.', 'warn'); return; }
  // Music of your own while listening along with someone: you leave their session.
  if (TG.follow && !opts.together) tgLeave(`You left ${TG.follow.host}'s session to play your own music.`);
  if (LIVE.follow && !opts.follow) liveLeave(false, `You're no longer listening along with ${LIVE.follow.user}.`);
  if (shuffle !== undefined) P.shuffle = shuffle;
  P.queue = list.slice();
  P.back = [];
  P.fwd = [];
  P.remote = opts.remote || null;
  P.idx = P.shuffle && shuffle ? Math.floor(Math.random() * list.length) : Math.min(start, list.length - 1);
  reshuffle();
  loadTrack(true, opts.offset || 0);
}
function enqueue(list, playNext = false, quiet = false) {
  list = (list || []).filter((t) => t.stream_url || t.transcode_url);
  if (!list.length) return;
  if (!P.queue.length) { playTracks(list, 0); return; }
  if (playNext) { P.queue.splice(P.idx + 1, 0, ...list); P.fwd = []; } else P.queue.push(...list);
  if (P.shuffle) {
    // Play next: straight after this song with shuffle on too. Added: mixed in among the songs to
    // come, though not before the next one (the engine has it ready).
    orderTidy();
    if (playNext) P.order.unshift(...list);
    else for (const t of list) P.order.splice(P.order.length ? 1 + Math.floor(Math.random() * P.order.length) : 0, 0, t);
  }
  saveQueue();
  if (CAST.on) castAddSongs(list, playNext);
  if (!quiet) toast(playNext ? `Playing next: ${list.length === 1 ? list[0].title : plural(list.length, 'track')}` : `Added ${list.length === 1 ? `"${list[0].title}"` : plural(list.length, 'track')} to the queue.`);
}
// The song is being played as part of its album: not shuffled, with a song from the same album
// before or after it in the queue. Volume levelling's Auto then keeps the album's own balance
// between quiet and loud songs.
function inAlbumRun(t) {
  if (P.shuffle || !t?.album_key) return false;
  const i = P.queue.indexOf(t);
  const same = (q) => q?.album_key === t.album_key;
  return i >= 0 && (same(P.queue[i - 1]) || same(P.queue[i + 1]));
}
// What the engine needs to play a song.
function trackReq(t, id) {
  const own = t.stream_url && ENGINE_CODECS.includes((t.codec || '').toLowerCase());
  // A song of a downloaded playlist plays from its saved file, not streamed.
  const saved = t.key ? OFF.files.get(t.key) : '';
  return {
    id,
    url: saved || (own ? t.stream_url : ''),
    fallback_url: t.transcode_url || '',
    key: t.key || '',
    album_key: t.album_key || '',
    in_album: inAlbumRun(t),
    duration: t.duration || 0,
    title: t.title || '',
    artist: t.artist || '',
    album: t.album || '',
    art_url: t.art_url || '',
  };
}
function loadTrack(autoplay, start = 0) {
  const t = curTrack();
  if (!t) return;
  orderDrop(t);
  if (CAST.on) { castLoad(t, start); return; }
  P.fallback = false;
  P.scrobbled = false;
  P.curId = ++P.seq;
  P.next = null;
  if (autoplay) P.idle = false;
  // The song after it goes along, so the engine can open it early.
  P.audio.load(trackReq(t, P.curId), start, autoplay, computeNext().req);
  renderDock();
  markPlaying();
  saveQueue();
  trackDetails(t);
  if (autoplay) djAfterStart();
}
/* Plex's lists of an album's or playlist's songs leave out the sample rate and bit depth, so a
   lossless song would read "FLAC 1097 kbps". The song playing is asked for in full (once), and its
   format then reads "FLAC 44.1/16" (in blue when it's hi-res), in the player bar and full screen. */
const DETAILS_ASKED = new Set();
function trackDetails(t) {
  const lossless = ['flac', 'alac', 'wav', 'aiff'].includes((t?.codec || '').toLowerCase());
  // Songs carry Plex's rating key (a number); Plex asks for the path.
  const path = /^\d+$/.test(t?.key || '') ? `/library/metadata/${t.key}` : '';
  if (!lossless || t.sample_rate || !path || DETAILS_ASKED.has(t.key)) return;
  DETAILS_ASKED.add(t.key);
  invoke('plex_track', { key: path }).then((d) => {
    if (!d?.sample_rate) return;
    for (const q of [...P.queue, ...P.back]) {
      if (q.key !== t.key) continue;
      q.sample_rate = d.sample_rate;
      q.bit_depth = d.bit_depth || q.bit_depth;
      if (d.channels) q.channels = d.channels;
    }
    const cur = curTrack();
    if (cur?.key !== t.key || P.fallback) return;
    // Just the format labels (redrawing the player would jump the lyrics).
    $$('#dock .now .fmt, #np .np-fmt').forEach((e) => { e.textContent = fmtFormat(cur); e.classList.toggle('hr', isHires(cur)); });
  }).catch(() => { /* the bitrate stays */ });
}
// The song that follows this one: with `auto`, when this one ends by itself (repeat-one plays it
// again); otherwise for the Next button. { idx, fwd? } or null at the end of the queue.
function upcoming(auto) {
  if (!P.queue.length || P.idx < 0) return null;
  if (auto && P.repeat === 'one') return { idx: P.idx };
  // After going back with Previous, Next first retraces the songs it went back past.
  for (let k = P.fwd.length - 1; k >= 0; k--) {
    const i = P.queue.indexOf(P.fwd[k]);
    if (i >= 0 && i !== P.idx) return { idx: i, fwd: k };
  }
  if (P.shuffle && P.queue.length > 1) {
    const o = shuffleOrder();
    if (o.length) return { idx: o[0] };
  }
  if (P.idx + 1 < P.queue.length) return { idx: P.idx + 1 };
  return P.repeat === 'all' ? { idx: 0 } : null;
}
// Tells the engine which song comes next, so it can open it early and join it without a gap (or
// fade into it). Called whenever the queue, the song or shuffle/repeat change; with shuffle the
// pick is kept until something changes, so "up next" stays put.
function computeNext() {
  const had = !!P.next?.track;
  // The sleep timer stops at the end of this song: nothing comes next.
  if (!curTrack() || P.idle || SLEEP.end) {
    P.next = null;
    return { changed: had, req: null };
  }
  const key = `${P.idx}|${P.queue.length}|${P.shuffle}|${P.repeat}|${P.fwd.length}|${P.curId}`;
  if (P.next && P.next.key === key && (!P.next.track || P.queue[P.next.idx] === P.next.track)) return { changed: false, req: null };
  const u = upcoming(true);
  const t = u ? P.queue[u.idx] : null;
  if (!t) {
    P.next = { key, idx: -1, track: null, id: 0 };
    return { changed: had, req: null };
  }
  P.next = { ...u, key, track: t, id: ++P.seq };
  return { changed: true, req: trackReq(t, P.next.id) };
}
function planNext() {
  if (CAST.on) return; // the other player knows its queue
  const r = computeNext();
  if (r.changed) invoke('player_next', { req: r.req }).catch(() => {});
}
// The engine moved on to the song it was told comes next (gaplessly, or fading into it).
function advanced() {
  const n = P.next;
  if (!n || !n.track || P.audio.s.id !== n.id) return;
  const cur = curTrack();
  if (cur && n.idx !== P.idx) {
    P.back.push(cur);
    if (P.back.length > HISTORY_MAX) P.back.shift();
  }
  if (n.fwd !== undefined) P.fwd.length = n.fwd;
  P.idx = P.queue[n.idx] === n.track ? n.idx : Math.max(0, P.queue.indexOf(n.track));
  orderDrop(curTrack());
  P.curId = n.id;
  P.next = null;
  P.scrobbled = false;
  renderDock();
  markPlaying();
  saveQueue();
  histNote();
  trackDetails(curTrack());
  djAfterStart();
}
function togglePlay() {
  if (!curTrack()) { shuffleLibrary(); return; }
  // A song that failed to load (e.g. one restored from last time): try it again, properly.
  if (P.audio.error) { loadTrack(true); return; }
  if (P.audio.paused) P.audio.play().catch(() => {}); else P.audio.pause();
}
// Shared by the dock and the full-screen view; renderDock() redraws both.
function toggleShuffle() {
  P.shuffle = !P.shuffle;
  reshuffle();
  renderDock(); saveQueue();
  castCmd('setParameters', { shuffle: P.shuffle ? '1' : '0' });
}
function cycleRepeat() {
  P.repeat = { off: 'all', all: 'one', one: 'off' }[P.repeat];
  renderDock(); savePos(); planNext();
  castCmd('setParameters', { repeat: String(castRepeat()) });
}
function setVolume(v) {
  P.audio.volume = +v;
  $$('#pVol, #npVol').forEach((i) => { i.value = v; });
  if (CAST.on) return; // the other player's volume, not this one's
  try { localStorage.setItem('mh-volume', String(v)); } catch { /* ignore */ }
}
async function toggleLike() {
  const tr = curTrack();
  if (!tr?.key) return;
  rateSong(tr.key, ratingOf(tr) >= 9 ? 0 : 10);
}

/* ---------- song ratings ----------
   Plex keeps a song's rating as 0 to 10 in half stars (7 is 3½ stars, 0 is none), and Like sets
   10. With "Stars" picked in Settings they show, and can be set, in the player, the full-screen
   view, its queue, playlists and the Tracks list; otherwise the player has a Like button. */
const starsOn = () => PLAYBACK.ratings === 'stars';
const RATED = new Map(); // Plex key -> rating set here this session (newer than what was loaded)
const RATE_SEND = new Map(); // Plex key -> { timer, before }: a change waiting to go to Plex
function ratingOf(t) {
  if (!t) return 0;
  if (RATED.has(t.key)) return RATED.get(t.key);
  return typeof t.rating === 'number' ? t.rating : t.liked ? 10 : 0;
}
const STAR_SVG = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3.4l2.65 5.38 5.93.86-4.29 4.18 1.01 5.91L12 16.94l-5.3 2.79 1.01-5.91-4.29-4.18 5.93-.86z"/></svg>';
const starWords = (r) => (r ? `${r / 2} star${r === 2 ? '' : 's'}` : 'Not rated');
// Five stars for a song with this Plex key; '' when the song isn't in Plex. Ratings are set in the
// full-screen player only: everywhere else (lists, the queue, the player bar) they're `ro`, shown
// but not changed, and a tap on them goes to the row they're in.
function starsHtml(key, r, ro = false) {
  if (!key) return '';
  r = Math.round(r || 0);
  let h = '';
  for (let i = 1; i <= 5; i++) h += `<i class="${r >= 2 * i ? 'full' : r === 2 * i - 1 ? 'half' : ''}">${STAR_SVG}${STAR_SVG}</i>`;
  if (ro) return `<div class="stars ro" data-rkey="${esc(key)}" data-r="${r}" role="img" aria-label="${starWords(r)}" title="${starWords(r)}">${h}</div>`;
  return `<div class="stars" data-rkey="${esc(key)}" data-r="${r}" role="slider" tabindex="0" aria-label="Rating" aria-valuemin="0" aria-valuemax="5" aria-valuenow="${r / 2}" aria-valuetext="${starWords(r)}" title="${starWords(r)}">${h}</div>`;
}
function paintStars(el, r) {
  [...el.children].forEach((s, i) => { s.className = r >= 2 * i + 2 ? 'full' : r === 2 * i + 1 ? 'half' : ''; });
}
// The rating under the pointer: the left half of a star is half a star.
function starAt(el, x) {
  const b = el.getBoundingClientRect();
  return Math.min(10, Math.max(1, Math.ceil(((x - b.left) / Math.max(1, b.width)) * 10)));
}
// The rating shows everywhere at once; Plex gets it a moment later, so a few quick changes (e.g.
// with the arrow keys) send just the last. If Plex refuses, it goes back to what it was.
function rateSong(key, r) {
  if (!key) return;
  const pending = RATE_SEND.get(key);
  const before = pending ? pending.before : RATED.has(key) ? RATED.get(key) : ratingOf(findRated(key));
  if (pending) clearTimeout(pending.timer);
  showRating(key, r);
  RATE_SEND.set(key, {
    before,
    timer: setTimeout(async () => {
      RATE_SEND.delete(key);
      try { await call('plex_rate', { key, rating: r }); } catch { showRating(key, before); }
    }, 400),
  });
}
// A song with this key that's loaded somewhere (for what its rating was).
function findRated(key) {
  if (curTrack()?.key === key) return curTrack();
  const q = P.queue.find((t) => t.key === key);
  if (q) return q;
  for (const e of S.ratings?.values() || []) if (e.key === key) return e;
  return null;
}
function showRating(key, r) {
  RATED.set(key, r);
  // Songs kept in the queue (and saved with it) carry the new rating.
  for (const t of [...P.queue, ...P.back]) if (t.key === key) { t.rating = r; t.liked = r >= 9; }
  $$('.stars').forEach((el) => {
    if (el.dataset.rkey !== key) return;
    el.dataset.r = r;
    el.setAttribute('aria-valuenow', r / 2);
    el.setAttribute('aria-valuetext', starWords(r));
    el.title = starWords(r);
    if (el !== STAR_HOVER.el) paintStars(el, r);
  });
  if (!starsOn() && curTrack()?.key === key) renderDock();
}
// Pointer and keys on any stars that can be changed, wherever they are.
const STAR_HOVER = { el: null };
document.addEventListener('pointermove', (e) => {
  const el = e.target.closest?.('.stars:not(.ro)') || null;
  if (STAR_HOVER.el && STAR_HOVER.el !== el) paintStars(STAR_HOVER.el, +STAR_HOVER.el.dataset.r);
  STAR_HOVER.el = el;
  if (el) paintStars(el, starAt(el, e.clientX));
});
// Caught on the way down, so a click on the stars doesn't also play the row they're in.
document.addEventListener('click', (e) => {
  const el = e.target.closest?.('.stars:not(.ro)');
  if (!el) return;
  e.stopPropagation();
  e.preventDefault();
  const v = starAt(el, e.clientX);
  rateSong(el.dataset.rkey, v === +el.dataset.r ? 0 : v); // clicking the rating it has clears it
  paintStars(el, +el.dataset.r);
}, true);
document.addEventListener('dblclick', (e) => { if (e.target.closest?.('.stars:not(.ro)')) e.stopPropagation(); }, true);
document.addEventListener('keydown', (e) => {
  const el = e.target.closest?.('.stars:not(.ro)');
  if (!el || e.ctrlKey || e.altKey || e.metaKey) return;
  const r = +el.dataset.r;
  const v = { ArrowRight: r + 1, ArrowUp: r + 1, ArrowLeft: r - 1, ArrowDown: r - 1, Home: 0, End: 10, Delete: 0, Backspace: 0 }[e.key]
    ?? (/^[0-5]$/.test(e.key) ? 2 * +e.key : undefined);
  if (v === undefined) return;
  e.preventDefault();
  e.stopPropagation();
  rateSong(el.dataset.rkey, Math.max(0, Math.min(10, v)));
}, true);
// Every library song's Plex key and rating (by file), for the Tracks list. Fetched again when it's
// over a minute old, so ratings made in Plexamp show up. The queue (kept from last time, perhaps
// from before ratings were saved with it) takes the fresh ratings too.
async function loadRatings() {
  if (!S.settings?.plex?.section_key || S.ratingsBusy) return false;
  if (S.ratings && Date.now() - S.ratingsAt < 60000) return false;
  S.ratingsBusy = true;
  try {
    S.ratings = new Map(Object.entries(await invoke('plex_ratings')));
    S.ratingsAt = Date.now();
  } catch { return false; } finally { S.ratingsBusy = false; }
  const byKey = new Map();
  for (const e of S.ratings.values()) byKey.set(e.key, e.rating);
  let changed = false;
  for (const t of [...P.queue, ...P.back]) {
    if (!byKey.has(t.key) || t.rating === byKey.get(t.key)) continue;
    t.rating = byKey.get(t.key);
    t.liked = t.rating >= 9;
    changed = true;
  }
  if (changed && curTrack()) renderDock();
  return true;
}
function applyRatings() {
  document.body.classList.toggle('stars-on', starsOn());
  if (curTrack()) renderDock();
  if (starsOn()) loadRatings();
}
/* ---------- Guest DJ ----------
   A DJ slips a song of its own choosing in after the songs you queued (after each one, or every
   2nd or 3rd), picked from your Plex library by how it relates to what's playing (plex_dj_pick).
   Its songs are marked in the queue, and skip or remove like any other. Not while Plexamp is in
   control (it has its own DJs), and not with repeat-one. */
const DJ_MODES = [
  ['twin', 'Sound-alike', 'The song that sounds most like the one playing'],
  ['bridge', 'Bridge', 'A song that sounds halfway between this one and your next, to smooth the change'],
  ['era', 'Same era', 'A song from the same few years that sounds like this one'],
  ['artist', 'Same artist', 'Another song by this artist, from a different album when there is one (or one that sounds alike)'],
  ['favorites', 'Favourites', 'One of your 4-star-and-up songs that sounds like this one'],
  ['rediscover', 'Rediscover', "A song you rated well but haven't played in six months"],
];
const DJ = { mode: 'off', every: 1, count: 0 };
try { const d = JSON.parse(localStorage.getItem('mh-dj') || '{}'); DJ.mode = DJ_MODES.some(([k]) => k === d.mode) ? d.mode : 'off'; DJ.every = [1, 2, 3].includes(d.every) ? d.every : 1; } catch { /* ignore */ }
const djName = (mode = DJ.mode) => (DJ_MODES.find(([k]) => k === mode) || [, 'Off'])[1];
function djSave() {
  try { localStorage.setItem('mh-dj', JSON.stringify({ mode: DJ.mode, every: DJ.every })); } catch { /* ignore */ }
}
// A song has just started: the DJ adds one after it when it's the DJ's turn.
async function djAfterStart() {
  const t = curTrack();
  if (DJ.mode === 'off' || !t?.key || t.dj || P.idle || P.remote || CAST.on || P.repeat === 'one') return;
  if (P.queue[P.idx + 1]?.dj) return; // one is lined up already (e.g. after going back)
  if (++DJ.count < DJ.every) return;
  DJ.count = 0;
  const mode = DJ.mode;
  const next = P.next?.track || P.queue[P.idx + 1] || null;
  // Not songs played lately or already queued.
  const avoid = [...new Set([...P.back.slice(-150), ...P.queue].map((q) => q.key).filter(Boolean))].slice(-2000);
  let pick = null;
  try { pick = await invoke('plex_dj_pick', { mode, key: t.key, nextKey: next?.key || null, avoid }); } catch { /* none this time */ }
  if (!pick || curTrack() !== t || DJ.mode !== mode || P.queue[P.idx + 1]?.dj) return;
  const song = { ...pick, dj: mode };
  P.queue.splice(P.idx + 1, 0, song);
  P.fwd.push(song); // plays next, with shuffle on too
  saveQueue();
  djRefresh();
}
// Songs the DJ lined up that haven't played yet go when it's turned off or changed.
function djDropUpcoming() {
  const gone = new Set(P.queue.filter((q, i) => q.dj && i > P.idx));
  if (!gone.size) return;
  P.queue = P.queue.filter((q) => !gone.has(q)); // all after the current song, so P.idx holds
  P.fwd = P.fwd.filter((q) => !gone.has(q));
  saveQueue();
}
function djSet(mode, every = DJ.every) {
  const changed = mode !== DJ.mode;
  DJ.mode = mode;
  DJ.every = every;
  djSave();
  if (changed) {
    djDropUpcoming();
    DJ.count = DJ.every - 1; // the new DJ picks one straight away
    if (mode !== 'off') {
      toast(`Guest DJ: ${djName()}. ${DJ_MODES.find(([k]) => k === mode)[2]}, ${DJ.every === 1 ? 'after each of your songs' : `every ${DJ.every} songs`}.`, 'ok', 6000);
      djAfterStart();
    } else toast('Guest DJ is off.');
  }
  djRefresh();
}
function djMenu(anchor) {
  const r = anchor.getBoundingClientRect();
  const mark = (on) => (on ? 'check' : '');
  // Below the full-screen player's button; above and to the left of the player bar's.
  const inPlayer = !!anchor.closest('.np');
  contextMenu(inPlayer ? r.left : r.left - 200, inPlayer ? r.bottom + 6 : r.top - 8, [
    { head: 'Guest DJ' },
    { icon: mark(DJ.mode === 'off'), label: 'Off', current: DJ.mode === 'off', run: () => djSet('off') },
    ...DJ_MODES.map(([k, label, hint]) => ({ icon: mark(DJ.mode === k), label, hint, current: DJ.mode === k, run: () => djSet(k) })),
    '-',
    { head: 'How often' },
    ...[[1, 'After each of your songs'], [2, 'Every 2 songs'], [3, 'Every 3 songs']].map(([n, label]) => ({ icon: mark(DJ.every === n), label, run: () => djSet(DJ.mode, n) })),
  ]);
}
// The DJ buttons and the full-screen queue show what the DJ's doing.
function djRefresh() {
  $$('#pDj, #npDj').forEach((b) => { b.classList.toggle('on', DJ.mode !== 'off'); b.title = `Guest DJ: ${djName()}`; });
  if (NP.open && curTrack()) renderNowPlaying();
}

const HISTORY_MAX = 200;
// Make queue position i the current song, remembering the one it replaces for Previous.
function goTo(i) {
  const cur = curTrack();
  if (cur && i !== P.idx) {
    P.back.push(cur);
    if (P.back.length > HISTORY_MAX) P.back.shift();
  }
  P.idx = i;
  loadTrack(true);
}
// A song picked by hand (from the queue, or Related): it starts a new path, so Next doesn't retrace.
// With shuffle on, the songs shuffled before it are skipped, as the queue's are with it off.
function pickTrack(i) {
  P.fwd = [];
  if (P.shuffle) {
    const k = P.order.indexOf(P.queue[i]);
    if (k > 0) P.order.splice(0, k);
  }
  goTo(i);
}
// The queue position of the most recent song in a history list that's still queued (-1: none).
function popHistory(list) {
  while (list.length) {
    const i = P.queue.indexOf(list.pop());
    if (i >= 0 && i !== P.idx) return i;
  }
  return -1;
}
/* Shuffle: the queue's other songs in a random order (P.order), made when shuffle goes on or a new
   queue starts. Each song leaves it as it plays, so nothing repeats until the rest have played; then
   a new order starts (shuffle plays on until it's turned off). The queue shows this order. */
function reshuffle() {
  const cur = curTrack();
  const a = P.shuffle ? P.queue.filter((t) => t !== cur) : [];
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [a[i], a[j]] = [a[j], a[i]];
  }
  P.order = a;
}
function orderDrop(t) {
  const k = P.order.indexOf(t);
  if (k >= 0) P.order.splice(k, 1);
}
// Takes out of the order the song playing and songs no longer queued. Returns where each queued song is.
function orderTidy() {
  const at = new Map();
  P.queue.forEach((t, i) => { if (!at.has(t)) at.set(t, i); });
  const cur = curTrack();
  P.order = P.order.filter((t) => t !== cur && at.has(t));
  return at;
}
// The shuffle order, as queue positions (a new one once every song has played).
function shuffleOrder() {
  let at = orderTidy();
  if (!P.order.length && P.queue.length > 1) { reshuffle(); at = orderTidy(); }
  return P.order.map((t) => at.get(t));
}
// With shuffle on, what plays after this song, in order (queue positions): songs Previous went back
// past first (Next retraces them, a Guest DJ pick among them), then the shuffle order.
function shuffleUpcoming() {
  const seen = new Set([P.idx]);
  const out = [];
  const add = (i) => { if (i >= 0 && !seen.has(i)) { seen.add(i); out.push(i); } };
  for (let k = P.fwd.length - 1; k >= 0; k--) add(P.queue.indexOf(P.fwd[k]));
  shuffleOrder().forEach(add);
  return out;
}
// Next, by hand (`auto` false) or because the song ended without the engine moving on by itself
// (the end of the queue, or a next song that wouldn't open). The song the engine was told comes
// next is the one played, so what "Up next" shows is what you get (with shuffle too).
function nextTrack(auto) {
  if (!P.queue.length) return;
  if (CAST.on) { if (!auto) { CAST.want = null; castCmd('skipNext'); } return; }
  const planned = P.next?.track && P.queue[P.next.idx] === P.next.track && (auto || P.repeat !== 'one') ? P.next : null;
  const u = planned || upcoming(auto);
  // The end of the queue: back to the start of this song, paused.
  if (!u) { loadTrack(false); return; }
  if (u.fwd !== undefined) P.fwd.length = u.fwd;
  goTo(u.idx);
}
// Previous: back to the start of the song if it's past 3 seconds, otherwise the song that played
// before it. With no history (e.g. the first song played after starting the app) it's the song
// before it in the queue, or with shuffle on, the start of this one.
function prevTrack() {
  if (CAST.on) { CAST.want = null; castCmd('skipPrevious'); return; }
  if (P.audio.currentTime > 3) { P.audio.currentTime = 0; return; }
  let i = popHistory(P.back);
  if (i < 0 && !P.shuffle && P.idx > 0) i = P.idx - 1;
  if (i < 0) { P.audio.currentTime = 0; return; }
  const cur = curTrack();
  if (cur) P.fwd.push(cur);
  P.idx = i;
  loadTrack(true);
}
function updateProgress() {
  const d = trackDuration();
  const c = P.audio.currentTime || 0;
  for (const id of ['p', 'np']) { // dock, full-screen view
    const fill = $(`#${id}Fill`);
    if (!fill) continue;
    if (!P.dragging) fill.style.width = `${d ? Math.min(100, (100 * c) / d) : 0}%`;
    $(`#${id}Cur`).textContent = fmtDur(c);
    $(`#${id}Dur`).textContent = fmtDur(d);
  }
  const t = curTrack();
  if (t && !P.scrobbled && !CAST.on && d > 30 && c / d > 0.9) {
    P.scrobbled = true;
    invoke('plex_scrobble', { key: t.key }).catch(() => {});
  }
  if (!P.audio.paused && Date.now() - SAVED.at > 5000) savePos();
}
function bindSeek(el) {
  const fill = el.firstElementChild;
  const at = (e) => { const r = el.getBoundingClientRect(); return Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)); };
  el.onpointerdown = (e) => {
    P.dragging = true;
    el.setPointerCapture(e.pointerId);
    fill.style.width = `${at(e) * 100}%`;
  };
  el.onpointermove = (e) => { if (P.dragging) fill.style.width = `${at(e) * 100}%`; };
  el.onpointerup = (e) => {
    if (!P.dragging) return;
    P.dragging = false;
    const d = trackDuration();
    if (d) P.audio.currentTime = at(e) * d;
  };
}
function markPlaying() {
  const t = curTrack();
  $$('.trow[data-key], .ar-song[data-key], .tr-row[data-key], .hs-song[data-key], .hs-sc[data-key]').forEach((r) => r.classList.toggle('playing', !!t && r.dataset.key === t.key));
  $$('.trow[data-path], .tr-row[data-path]:not([data-key])').forEach((r) => r.classList.toggle('playing', !!t && r.dataset.path === pathKey(t.local_path)));
}

/* What was playing is kept in local storage, so the next start picks up where this one stopped
   (paused): the queue whenever it changes, the position every few seconds and on pause. */
const SAVED = { at: 0, time: 0 };
function saveQueue() {
  try {
    // The shuffle order as queue positions (the songs themselves are in `queue`).
    const at = P.shuffle ? orderTidy() : null;
    const order = at ? P.order.map((t) => at.get(t)) : [];
    localStorage.setItem('mh-queue', JSON.stringify({ server: S.settings?.plex?.server_url || '', queue: P.queue, order }));
  } catch { /* storage full or unavailable: it just won't resume */ }
  savePos();
  // The queue changed (or the song did): make sure the engine knows what comes next.
  planNext();
}
function savePos() {
  SAVED.at = Date.now();
  // Until a restored song is played, keep its saved spot (it isn't loaded, so it reads 0:00).
  const time = P.idle ? SAVED.time : Math.floor(P.audio.currentTime || 0);
  // The play history, as queue positions (the queue is saved alongside).
  const at = (list) => list.slice(-50).map((t) => P.queue.indexOf(t)).filter((i) => i >= 0);
  try {
    localStorage.setItem('mh-pos', JSON.stringify({ idx: P.idx, time, shuffle: P.shuffle, repeat: P.repeat, back: at(P.back), fwd: at(P.fwd) }));
  } catch { /* ignore */ }
  syncRemote();
}
// The server moved to another address after the queue was restored (plex_prefer_best, or found
// elsewhere after leaving home): move the queue's and History's songs over, and the song waiting.
async function plexFollow() {
  const before = S.settings?.plex?.server_url;
  S.settings = await call('get_settings').catch(() => S.settings);
  const now = S.settings?.plex?.server_url;
  if (!before || !now || before === now) return;
  for (const t of [...P.queue, ...P.back]) Object.assign(t, plexRebase(t, before, now));
  histFollowServer();
  P.next = null;
  const via = S.settings.plex.server_via;
  // A converted song playing as the server comes back home: it can switch to the original.
  const swap = via === 'home' && P.fallback && !P.idle && curTrack();
  if (P.idle && curTrack()) loadTrack(false, SAVED.time); else saveQueue();
  if (via === 'home') toast('Back on your Plex server\'s home address: songs play the original files.', 'ok', 6000, swap ? { label: 'Play original', run: () => loadTrack(!P.audio.paused, P.audio.currentTime || 0) } : null);
  else if (via === 'relay') toast('Away from home: reaching your Plex server through Plex\'s relay, so songs play as Plex\'s MP3 conversion.', 'warn', 6000, { label: 'Details', run: () => go('plex') });
  else if (S.settings.plex.connect === 'remote') toast('Using your Plex server\'s remote address.', 'ok', 4000);
  else toast('Away from home: reaching your Plex server from outside.', 'info', 4000);
}
// Whether a better address answers now: the phone changed networks, the app came back to the
// front, local network access was just allowed, or the Connection setting changed. Switches to
// the best that answers (the home address at home, or the remote one when set to use it); else
// checks the saved one still answers (plex_status finds the server elsewhere if not).
let HOME_AT = 0;
async function plexCheckAddress(now = false) {
  const plex = S.settings?.plex;
  if (!plex?.token || !plex.server_url) return;
  if (!now && Date.now() - HOME_AT < 15000) return;
  HOME_AT = Date.now();
  const moved = await invoke('plex_prefer_best').catch(() => false);
  if (!moved) await invoke('plex_status').catch(() => null);
  await plexFollow();
}
const plexRecheck = debounce(() => plexCheckAddress(), 2500);
window.addEventListener('online', plexRecheck);
try { navigator.connection?.addEventListener('change', plexRecheck); } catch { /* ignore */ }
document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') plexRecheck(); });

/* ---------- the home network on Android 17 ----------
   Android 17 keeps apps off the home network until the user allows it ("local network" access,
   under Nearby devices in the app's permissions; MainActivity.kt, LocalNetwork). Without it the
   Plex server's home address never answers, and Plex Hub can only reach it through Plex's relay,
   which won't send the original files: songs play as Plex's MP3 conversion. */
function lanState() {
  try { return window.PlexHubLan ? window.PlexHubLan.state() : 'na'; } catch { return 'na'; }
}
const lanNeeded = () => ['ask', 'blocked'].includes(lanState());
function lanAsk() { try { window.PlexHubLan.ask(); } catch { /* ignore */ } }
// player: the name of a player to cast to (it's on the home network too), else it's for the server.
function lanIntro(player = '') {
  const blocked = lanState() === 'blocked';
  const m = modal('Let Plex Hub reach your home network',
    `<p>Android now asks before an app can reach devices on your home network${player ? `, and ${esc(player)} is one of them. Plex Hub needs to reach it to play music there.` : ', and your Plex server is one of them.'}</p>
     ${player ? '<p>Once that\'s allowed, pick it again.</p>' : '<p>Without it, Plex Hub can only reach the server through Plex\'s relay, which is slower and won\'t send the original files: songs play as Plex\'s MP3 conversion.</p>'}
     <p class="muted small">${blocked ? 'Android won\'t ask again, so this opens Plex Hub\'s settings: Permissions → Nearby devices → Allow.' : 'Android asks next. It may call it "Nearby devices".'}</p>`,
    `<button class="btn ghost" data-close>Not now</button><button class="btn primary" id="lanGo">${blocked ? 'Open settings' : 'Continue'}</button>`);
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#lanGo', m).onclick = () => { closeModal(); lanAsk(); };
}
// Android's answer (MainActivity.kt), and changes made in the phone's settings.
window.plexHubLan = async (state) => {
  if (state === 'granted') {
    await plexCheckAddress(true);
    // Nothing could load while the home network was off limits: load it now.
    if (!S.albums?.length) {
      await Promise.all([loadAlbums(), loadPlaylists()].map((p) => p.catch(() => {})));
      renderNav();
      renderDock();
      if (!S.modal) go(S.route, false);
      return;
    }
  } else if (state !== 'na') toast('Without local network access, Plex Hub reaches your server through Plex\'s relay and songs play as MP3s. You can allow it on the Plex page.', 'warn', 8000);
  if (S.route === 'plex' && !S.modal) go('plex', false);
};
// A song saved with the Plex server's old address, with its links moved to the new one.
function plexRebase(t, from, to) {
  const move = (u) => (typeof u === 'string' && from && u.startsWith(from) ? to + u.slice(from.length) : u);
  return { ...t, stream_url: move(t.stream_url), transcode_url: move(t.transcode_url), art_url: move(t.art_url), art_hd_url: move(t.art_hd_url) };
}
function restorePlayer() {
  let saved;
  let pos;
  try {
    saved = JSON.parse(localStorage.getItem('mh-queue') || 'null');
    pos = JSON.parse(localStorage.getItem('mh-pos') || 'null');
  } catch { return; }
  const plex = S.settings?.plex || {};
  // Saved while the server had the address it's since moved from: move the songs over too.
  if (saved?.queue?.length && saved.server && saved.server === plex.server_url_before && plex.server_url) {
    saved.queue = saved.queue.map((t) => plexRebase(t, saved.server, plex.server_url));
    saved.server = plex.server_url;
  }
  if (!saved?.queue?.length || !pos || saved.server !== plex.server_url) return;
  // The saved links carry the Plex sign-in; after signing in again they won't play.
  const token = plex.server_token || plex.token;
  const first = saved.queue[0];
  if (token && !`${first.stream_url || ''} ${first.transcode_url || ''}`.includes(token)) return;
  P.queue = saved.queue;
  P.idx = Math.min(Math.max(0, pos.idx | 0), P.queue.length - 1);
  P.shuffle = !!pos.shuffle;
  P.repeat = ['off', 'all', 'one'].includes(pos.repeat) ? pos.repeat : 'off';
  const songs = (list) => (Array.isArray(list) ? list : []).map((i) => P.queue[i]).filter(Boolean);
  P.back = songs(pos.back);
  P.fwd = songs(pos.fwd);
  P.order = P.shuffle ? songs(saved.order) : [];
  if (P.shuffle && !P.order.length) reshuffle(); // saved by an earlier version
  P.idle = true;
  SAVED.time = Math.max(0, pos.time | 0);
  const dur = P.queue[P.idx]?.duration || 0;
  loadTrack(false, dur ? Math.min(SAVED.time, Math.max(0, dur - 2)) : SAVED.time);
}

// The player's events, from the engine or (while casting) CastAudio: whichever is P.audio.
function onAudio(type, fn) {
  for (const a of [ENGINE_AUDIO, CAST.audio]) a.addEventListener(type, (e) => { if (P.audio === a) fn(e); });
}
onAudio('timeupdate', updateProgress);
onAudio('play', () => { P.idle = false; planNext(); $$('#pPlay, #npPlay').forEach((b) => { b.innerHTML = ic('pause'); }); histNote(); if (NP.open) npTuck(); });
onAudio('pause', () => { $$('#pPlay, #npPlay').forEach((b) => { b.innerHTML = ic('play'); }); savePos(); if (NP.open) npTuck(); });
onAudio('ended', () => { if (SLEEP.end && !CAST.on) sleepSongEnded(); else nextTrack(true); });
onAudio('advance', advanced);
// Listening together: the host's changes go to the listeners at once; a listener pausing here stops
// following until they play again (or Catch up).
onAudio('play', () => {
  if (TG.host) tgSoon();
  const f = TG.follow;
  if (f && !f.applying && f.hold) { f.hold = false; f.seekAt = 0; tgChip(); tgTick(); }
});
onAudio('pause', () => {
  if (TG.host) tgSoon();
  const f = TG.follow;
  if (f && !f.applying && !f.hold) { f.hold = true; tgChip(); }
});
onAudio('advance', () => { if (TG.host) tgSoon(); });
onAudio('timeupdate', () => {
  const sk = P.audio.seeking;
  if (TG.host && sk && sk !== TG.seenSeek) { TG.seenSeek = sk; tgSoon(); }
});

/* ---------- sleep timer ----------
   After a while the music fades out and pauses. The timer runs in the app (core/src/sleep.rs),
   which pauses the engine, or the player being cast to, even while this page is asleep (a phone
   with its screen off), then says so with a "sleep" event. "End of this song" tells the engine
   that nothing comes next (computeNext), so it stops by itself; on another player, which plays
   its queue by itself, the timer pauses it as the song ends. */
const SLEEP_FADE = 10; // seconds of fading out
const SLEEP_TIMES = [[15, '15 minutes'], [30, '30 minutes'], [45, '45 minutes'], [60, '1 hour'], [120, '2 hours']];
const sleepOn = () => SLEEP.end || SLEEP.until > 0;
const sleepLeft = () => Math.max(0, Math.ceil((SLEEP.until - Date.now()) / 1000));
const sleepLabel = () => (SLEEP.end ? 'End of song' : fmtDur(sleepLeft()));
// `how`: minutes, 'end' (the end of the song playing) or 0 (off).
async function sleepSet(how) {
  const wasEnd = SLEEP.end;
  SLEEP.end = how === 'end';
  SLEEP.until = 0;
  let secs = null;
  if (typeof how === 'number' && how > 0) secs = how * 60;
  else if (SLEEP.end && CAST.on) secs = Math.max(1, trackDuration() - (P.audio.currentTime || 0) - 1);
  if (secs) SLEEP.until = Date.now() + secs * 1000;
  clearInterval(SLEEP.tick);
  SLEEP.tick = SLEEP.until ? setInterval(sleepCount, 1000) : 0;
  if (SLEEP.end !== wasEnd) planNext();
  if (NP.open) renderNowPlaying();
  try { SLEEP.id = await invoke('sleep_timer', { secs, fade: SLEEP.end ? 0 : SLEEP_FADE }); } catch { SLEEP.id = 0; }
}
function sleepClear() {
  SLEEP.until = 0;
  SLEEP.end = false;
  clearInterval(SLEEP.tick);
  SLEEP.tick = 0;
  if (NP.open) renderNowPlaying();
}
// The countdown in the full-screen player.
function sleepCount() {
  const el = $('#npSleepLeft');
  if (el) el.textContent = sleepLabel();
}
// The song ended with the timer set for its end: the next one waits, paused.
function sleepSongEnded() {
  const u = upcoming(true);
  SLEEP.end = false;
  if (u && u.idx !== P.idx) {
    if (u.fwd !== undefined) P.fwd.length = u.fwd;
    const cur = curTrack();
    if (cur) { P.back.push(cur); if (P.back.length > HISTORY_MAX) P.back.shift(); }
    P.idx = u.idx;
  }
  sleepClear();
  invoke('sleep_timer', { secs: null }).catch(() => {});
  loadTrack(false);
  toast('The sleep timer stopped the music at the end of the song.', 'ok', 8000);
}
// The app paused the music (and turned it back up): show it here.
listen('sleep', (e) => {
  if (!SLEEP.id || e.payload?.id !== SLEEP.id) return;
  sleepClear();
  if (!P.audio.paused) P.audio.pause();
  toast('The sleep timer paused the music.', 'ok', 8000);
});
function sleepMenu(anchor) {
  const head = !sleepOn() ? 'Sleep timer' : SLEEP.end ? 'Sleep timer: at the end of this song' : `Sleep timer: ${fmtDur(sleepLeft())} left`;
  npMenuAt(anchor, [
    { head },
    ...SLEEP_TIMES.map(([m, label]) => ({ icon: '', label, run: () => { sleepSet(m); toast(`The music will fade out and pause in ${label}.`, 'ok', 4000); } })),
    { icon: SLEEP.end ? 'check' : '', label: 'End of this song', current: SLEEP.end, run: () => { sleepSet('end'); toast('The music will stop at the end of this song.', 'ok', 4000); } },
    ...(sleepOn() ? ['-', { icon: 'x', label: 'Turn off the sleep timer', run: () => { sleepSet(0); toast('The sleep timer is off.'); } }] : []),
  ]);
}
// Plex's MP3 conversion standing in for a file the engine couldn't play (shown in the format pill).
onAudio('loadedmetadata', () => {
  const conv = !!P.audio.s.converted && P.audio.s.id === P.curId;
  if (conv !== P.fallback) { P.fallback = conv; renderDock(); }
  if (conv) convertedWhy(P.audio.s.converted_why || '');
});
// Playing Plex's MP3 conversion instead of the original: say why (once a session for each reason,
// and again on a tap on the format), with the server address in use, so it can be put right.
const CONV_TOLD = new Set();
function convertedWhy(why, always = false) {
  if (!always && CONV_TOLD.has(why)) return;
  CONV_TOLD.add(why);
  const url = S.settings?.plex?.server_url || '';
  if (S.settings?.plex?.server_via === 'relay' || /\.plex\.direct:8443$/.test(url)) {
    const remote = S.settings?.plex?.connect === 'remote';
    const lan = !remote && lanNeeded();
    toast(`Playing Plex's MP3 conversion: Plex Hub is reaching your server through Plex's relay, which won't send the original files.${lan ? ' Android is keeping it off your home network: allow local network access.' : remote ? ' Your server\'s remote address isn\'t answering: check Remote Access in Plex.' : ' At home it switches back by itself; away from home, turn on Remote Access in Plex.'}`,
      'warn', 12000, lan ? { label: 'Allow', run: lanIntro } : { label: 'Details', run: () => go('plex') });
    return;
  }
  toast(`Playing Plex's MP3 conversion: the original file couldn't be played.${why ? ` ${why}.` : ''}${url ? ` (Server: ${url})` : ''}`, 'warn', 12000);
}
onAudio('error', () => {
  const t = curTrack();
  if (!t || P.audio.s.id !== P.curId) return;
  if (P.idle) return; // tried when Play is pressed, with the message then
  const why = P.audio.error?.message ? ` ${P.audio.error.message}.` : ' Is the Plex server reachable?';
  toast(`Couldn't play "${t.title}".${why}`, 'error', 8000);
  setTimeout(() => nextTrack(false), 1000);
});
/* ---------- remote control: Plexamp and the Plex apps drive Plex Hub (core/src/remote.rs) ----------
   Their commands arrive as "remote" events; what they show (the song, where it is, shuffle and
   repeat, the Plex play queue) is reported back from the engine plus syncRemote() below. */
let REMOTE_SENT = '';
function syncRemote() {
  const t = curTrack();
  const ctx = {
    queue_id: P.remote?.id || '',
    queue_version: P.remote?.version || 0,
    item_id: (P.remote && t?.queue_item_id) || '',
    shuffle: !!(P.shuffle || P.remote?.shuffled),
    repeat: { off: 0, one: 1, all: 2 }[P.repeat] || 0,
  };
  const k = JSON.stringify(ctx);
  if (k === REMOTE_SENT) return;
  REMOTE_SENT = k;
  invoke('remote_context', { ctx }).catch(() => {});
}
const REPEAT_OF = ['off', 'one', 'all'];
listen('remote', (e) => {
  const m = e.payload || {};
  const num = (v) => Number(v) || 0;
  const playable = (list) => (list || []).filter((t) => t.stream_url || t.transcode_url);
  switch (m.cmd) {
    case 'playMedia': {
      const list = playable(m.tracks);
      if (!list.length) return;
      castEnd(true, false); // cast to from elsewhere: it plays here, not on the player this was casting to
      if (m.repeat !== null && m.repeat !== undefined) P.repeat = REPEAT_OF[num(m.repeat)] || 'off';
      // A Plex play queue is already in the order to play (shuffled by Plex when asked for).
      playTracks(list, Math.min(num(m.start), list.length - 1), false, {
        offset: num(m.offset),
        remote: { id: String(m.queue?.id || ''), version: num(m.queue?.version), shuffled: !!m.shuffle },
      });
      if (NP.open) renderNowPlaying();
      break;
    }
    case 'queue': {
      // The controller changed the play queue (added, removed or moved songs).
      if (!P.remote || String(m.queue?.id) !== P.remote.id) return;
      const list = playable(m.tracks);
      if (!list.length) return;
      const cur = curTrack();
      let i = cur ? list.findIndex((t) => (cur.queue_item_id && t.queue_item_id === cur.queue_item_id) || t.key === cur.key) : 0;
      if (i < 0 && cur) { list.unshift(cur); i = 0; } // the song playing was taken out: it finishes first
      P.queue = list;
      P.idx = Math.max(0, i);
      P.remote.version = num(m.queue.version);
      renderDock();
      markPlaying();
      saveQueue();
      break;
    }
    case 'play': if (P.audio.paused) togglePlay(); break;
    case 'pause': case 'stop': if (!P.audio.paused) P.audio.pause(); break;
    case 'skipNext': nextTrack(false); break;
    case 'skipPrevious': prevTrack(); break;
    case 'stepForward': P.audio.currentTime = Math.min(trackDuration() || Infinity, P.audio.currentTime + 30); break;
    case 'stepBack': P.audio.currentTime = Math.max(0, P.audio.currentTime - 15); break;
    case 'seekTo': if (curTrack()) P.audio.currentTime = num(m.offset) / 1000; break;
    case 'skipTo': {
      const k = String(m.key || '');
      const item = String(m.playQueueItemID || '');
      // The song's entry in the play queue when given (the same song can be in it twice), else its key.
      let i = item ? P.queue.findIndex((t) => t.queue_item_id === item) : -1;
      if (i < 0) i = /^\d+$/.test(k) ? P.queue.findIndex((t) => t.queue_item_id === k) : P.queue.findIndex((t) => `/library/metadata/${t.key}` === k);
      if (i >= 0) pickTrack(i);
      break;
    }
    case 'setParameters': {
      if (m.volume !== undefined) setVolume(Math.max(0, Math.min(1, num(m.volume) / 100)));
      if (m.shuffle !== undefined) {
        const on = String(m.shuffle) === '1';
        if (P.remote) P.remote.shuffled = on;
        if (on !== P.shuffle) toggleShuffle();
      }
      if (m.repeat !== undefined) {
        P.repeat = REPEAT_OF[num(m.repeat)] || 'off';
        renderDock();
        savePos();
        planNext();
      }
      break;
    }
    default: return;
  }
  syncRemote();
});
// Settings > Playback: show Plex Hub in Plexamp's cast list. Plex asks to approve "Plex Hub" as a
// player on the account (in the browser, as when signing in); then it's found on the home network.
async function remoteSetup(onDone) {
  let pin;
  try { pin = await call('remote_link_start'); } catch { return; }
  toast('Approve "Plex Hub" in the browser window that opened (sign in to Plex if it asks).', 'info', 12000);
  const until = Date.now() + 5 * 60 * 1000;
  while (Date.now() < until) {
    await new Promise((r) => setTimeout(r, 2000));
    let ok = false;
    try { ok = await invoke('remote_link_check', { id: pin.id }); } catch { /* keep waiting */ }
    if (ok) {
      toast('Done. Plex Hub now shows up in Plexamp\'s cast list on your phone and other devices. If Windows asks whether Plex Hub may use the network, allow it.', 'ok', 12000);
      onDone?.();
      return;
    }
  }
  toast('Plex Hub wasn\'t approved in time. Try Set up again.', 'warn', 8000);
}

/* ---------- casting: play on another Plex player (core/src/cast.rs) ----------
   The cast button lists the Plex players on the account (Plexamp, Plex Hub on a computer, Plex apps
   on TVs) and hands the queue to the one picked as a Plex play queue, so it plays through it by
   itself, also with this phone asleep. This app then shows what it plays and drives it: P.audio
   is CastAudio, which sends play, pause, seeks and the volume there; Next, Previous, picking a
   song in the queue, adding and removing songs go there too. "This phone" brings the music back. */
const HERE = IS_ANDROID ? 'This phone' : 'This computer';
const castRepeat = () => ({ off: 0, one: 1, all: 2 }[P.repeat] || 0);
const plexKey = (t) => (/^\d+$/.test(t?.key || '') ? t.key : '');
function castCmd(cmd, params = null) {
  if (!CAST.on) return Promise.resolve();
  return invoke('cast_command', { cmd, params }).catch((e) => toast(`${CAST.player?.name || 'The player'} didn't take that. ${e}`, 'error', 6000));
}
const castVolume = debounce((v) => castCmd('setParameters', { volume: String(Math.round(v * 100)) }), 250);
// Sends the song playing and up to 249 after it (with shuffle on, the player shuffles them) to `p`,
// `offset` seconds into the first. The session, or null (and the problem shown).
async function castSend(p, offset) {
  const keys = P.queue.slice(Math.max(0, P.idx), Math.max(0, P.idx) + 250).map(plexKey).filter(Boolean);
  if (!keys.length) { toast('Only songs from your Plex library can play on another player.', 'warn'); return null; }
  try {
    return await invoke('cast_start', { player: p, keys, start: 0, offset: Math.round(offset * 1000), shuffle: P.shuffle, repeat: castRepeat() });
  } catch (e) {
    toast(`Couldn't play on ${p.name}. ${e}`, 'error', 10000);
    return null;
  }
}
// The play queue the player plays becomes the queue here.
function castAdopt(r) {
  CAST.session = r.session;
  castSetQueue(r.queue, true);
  P.fwd = []; P.next = null; P.remote = null; P.idle = false; P.scrobbled = true;
  P.curId = ++P.seq;
  renderDock(); markPlaying(); saveQueue(); histNote(); trackDetails(curTrack());
}
function castSetQueue(pq, fresh = false) {
  const cur = curTrack();
  CAST.queueId = pq.id;
  CAST.version = pq.version;
  CAST.items = new WeakSet(pq.tracks);
  P.queue = pq.tracks;
  const i = !fresh && cur?.queue_item_id ? P.queue.findIndex((t) => t.queue_item_id === cur.queue_item_id) : -1;
  P.idx = i >= 0 ? i : Math.max(0, Math.min(pq.selected, P.queue.length - 1));
  if (!fresh) { renderDock(); markPlaying(); saveQueue(); }
}
async function castTo(p) {
  if (CAST.busy || (CAST.on && CAST.player?.id === p.id)) return;
  if (!p.uris?.length) { toast(`${p.name} can't be reached from here: Plex doesn't know where it is. Is it on, and signed in to your Plex account?`, 'warn', 9000); return; }
  if (IS_ANDROID && p.local && lanNeeded()) { lanIntro(p.name); return; }
  if (!curTrack()) { toast('Play something first, then pick where it plays.', 'info'); return; }
  const before = CAST.on ? CAST.player : null;
  CAST.busy = p.id;
  castPanelRedraw();
  const offset = P.audio.currentTime || 0;
  const r = await castSend(p, offset);
  CAST.busy = '';
  if (!r) { castPanelRedraw(); return; }
  if (!before) ENGINE_AUDIO.stop(); // the music stops here (a player played on before stops by itself, cast.rs)
  CAST.on = true;
  CAST.player = p;
  P.audio = CAST.audio;
  castAdopt(r);
  CAST.audio.reset(offset, curTrack()?.duration || 0);
  toast(`Playing on ${p.name}.`, 'ok', 3000);
  castPanelRedraw();
  if (SLEEP.end) sleepSet('end'); // that player is to stop at the end of the song now
}
// Something else to play while casting (a new album, or a song not in the player's queue): it
// goes over as a new play queue. Also after the player stopped.
async function castQueue(offset = 0) {
  const p = CAST.player;
  const r = await castSend(p, offset);
  if (!r || !CAST.on || CAST.player !== p) return;
  castAdopt(r);
  CAST.audio.reset(offset, curTrack()?.duration || 0);
}
// loadTrack while casting: a song of the player's queue is skipped to, anything else sent over.
function castLoad(t, start) {
  P.curId = ++P.seq;
  P.scrobbled = true;
  renderDock(); markPlaying(); saveQueue(); histNote(); trackDetails(t);
  if (!CAST.items.has(t) || !t.queue_item_id) { castQueue(start); return; }
  CAST.want = { item: t.queue_item_id, until: performance.now() + 5000 };
  castCmd('skipTo', { key: `/library/metadata/${t.key}`, playQueueItemID: t.queue_item_id });
  CAST.audio.reset(start, t.duration || 0);
  if (start > 1) setTimeout(() => { if (CAST.on && curTrack() === t) P.audio.currentTime = start; }, 1500);
}
async function castAddSongs(list, next) {
  const keys = list.map(plexKey).filter(Boolean);
  if (!keys.length) return;
  try {
    const pq = await invoke('cast_add', { keys, after: next ? curTrack()?.queue_item_id || null : null });
    if (CAST.on) castSetQueue(pq);
  } catch (e) { toast(`Couldn't add that on ${CAST.player?.name || 'the player'}. ${e}`, 'error', 7000); }
}
async function castRemove(t) {
  if (!CAST.items.has(t) || !t.queue_item_id) return;
  try {
    const pq = await invoke('cast_remove', { item: t.queue_item_id });
    if (CAST.on) castSetQueue(pq);
  } catch (e) { toast(`Couldn't take that out on ${CAST.player?.name || 'the player'}. ${e}`, 'error', 7000); }
}
// The player changed its play queue (shuffled it, songs added from elsewhere) or took another one.
async function castRefresh(id) {
  if (CAST.refreshing) return;
  CAST.refreshing = true;
  try {
    const pq = await invoke('cast_queue', { id });
    if (CAST.on) castSetQueue(pq);
  } catch { /* again on its next report */ } finally { CAST.refreshing = false; }
}
// What the player says it's playing.
listen('cast', (e) => {
  const st = e.payload || {};
  if (!CAST.on || st.session !== CAST.session) return;
  if (st.gone) {
    const name = CAST.player?.name || 'the player';
    // From where it was last heard of (the clock here ran on meanwhile).
    castEnd(false, false, CAST.audio.s.pos);
    toast(`Lost touch with ${name}, so the music is back on ${HERE.toLowerCase()}, paused.`, 'warn', 10000);
    return;
  }
  // Just skipped to a song: until the player's on it, its reports are about the one before.
  if (CAST.want && st.item_id !== CAST.want.item && performance.now() < CAST.want.until) return;
  CAST.want = null;
  if (st.queue_id && (st.queue_id !== CAST.queueId || st.queue_version > CAST.version)) castRefresh(st.queue_id);
  const i = st.item_id ? P.queue.findIndex((t) => t.queue_item_id === st.item_id) : st.key ? P.queue.findIndex((t) => t.key === st.key) : -1;
  if (i >= 0 && i !== P.idx) {
    const cur = curTrack();
    if (cur) { P.back.push(cur); if (P.back.length > HISTORY_MAX) P.back.shift(); }
    P.idx = i;
    P.curId = ++P.seq;
    renderDock(); markPlaying(); saveQueue(); histNote(); trackDetails(curTrack());
  }
  CAST.audio.status(st);
});
// Stops casting. stopPlayer: the player stops too (else it carries on by itself); resume: the music
// carries on here, from where it was (else it waits here, paused); at: from there instead.
function castEnd(stopPlayer, resume, at = null) {
  if (!CAST.on) return;
  const t = curTrack();
  const time = at ?? (CAST.audio.currentTime || 0);
  const playing = resume && !CAST.audio.paused;
  CAST.on = false;
  CAST.session = 0;
  CAST.want = null;
  invoke('cast_stop', { stopPlayer }).catch(() => {});
  P.audio = ENGINE_AUDIO;
  P.idle = false;
  if (t) loadTrack(playing, time); else renderDock();
  castPanelRedraw();
  if (SLEEP.end) sleepSet('end'); // the engine stops at the end of the song by itself
}
// The cast button: where the music plays. The players come from plex.tv (asked again after a minute).
function castPanel() {
  const m = modal('Play on', '<div class="cast-list" id="castList"></div>', '<button class="btn ghost" id="castFind">Look again</button><button class="btn primary" data-close>Done</button>');
  m.classList.add('cast-panel');
  CAST.panel = m;
  $('#castFind', m).onclick = () => castFind(true);
  const list = $('#castList', m);
  list.onclick = (e) => {
    const b = e.target.closest('[data-cast]');
    if (!b) return;
    const id = b.dataset.cast;
    if (!id) {
      if (CAST.on) { const name = CAST.player.name; castEnd(true, true); toast(`Playing on ${HERE.toLowerCase()}. ${name} stopped.`, 'ok', 4000); }
      return;
    }
    const p = (CAST.players || []).find((x) => x.id === id) || (CAST.player?.id === id ? CAST.player : null);
    if (p) castTo(p);
  };
  list.oninput = (e) => { if (e.target.id === 'castVol' && CAST.on) P.audio.volume = +e.target.value; };
  castFind(false);
}
async function castFind(again) {
  if (!again && CAST.players && Date.now() - CAST.listedAt < 60000) { castPanelRedraw(); return; }
  CAST.finding = true;
  CAST.findError = '';
  castPanelRedraw();
  try {
    CAST.players = await invoke('cast_players');
    CAST.listedAt = Date.now();
  } catch (e) { CAST.findError = String(e); }
  CAST.finding = false;
  castPanelRedraw();
}
function castPanelRedraw() {
  const m = CAST.panel;
  if (!m || S.modal?.[1] !== m) { CAST.panel = null; return; }
  const on = (p) => CAST.on && CAST.player?.id === p.id;
  const row = (id, icon, name, hint, cur, busy, off) => `<button class="cast-row ${cur ? 'on' : ''} ${off ? 'off' : ''}" data-cast="${esc(id)}" aria-pressed="${cur}">${ic(icon)}<span class="cast-two"><b>${esc(name)}</b>${hint ? `<small>${esc(hint)}</small>` : ''}</span>${busy ? '<span class="spinner sm" aria-label="Connecting"></span>' : cur ? ic('check', 'cast-check') : ''}</button>`;
  const players = (CAST.players || []).slice();
  if (CAST.on && !players.some(on)) players.unshift(CAST.player);
  const hint = (p) => [p.product, on(p) ? 'Playing now' : CAST.busy === p.id ? 'Connecting…' : !p.uris?.length ? 'Can\'t be reached from here' : !p.online ? 'May be off' : ''].filter(Boolean).join(' · ');
  const none = !CAST.finding && !CAST.findError && CAST.players && !players.length;
  $('#castList', m).innerHTML = `
    ${row('', IS_ANDROID ? 'phone' : 'output', HERE, CAST.on ? 'Bring the music back here' : '', !CAST.on, false, false)}
    ${players.map((p) => row(p.id, p.product === 'Plexamp' ? 'speaker' : 'cast', p.name || p.product || 'Plex player', hint(p), on(p), CAST.busy === p.id, !p.uris?.length)).join('')}
    ${CAST.finding ? '<p class="muted small cast-note"><span class="spinner sm"></span>Looking for your Plex players…</p>' : ''}
    ${CAST.findError ? `<p class="small cast-note bad">Couldn't ask Plex for your players. ${esc(CAST.findError)}</p>` : ''}
    ${none ? '<p class="muted small cast-note">No other Plex players found. Plexamp, Plex Hub on a computer (Settings → Remote control) and Plex apps on TVs show up here while they\'re on and signed in to your Plex account.</p>' : ''}
    ${CAST.on ? `<label class="cast-vol">${ic('volume')}<span class="sr">Volume on ${esc(CAST.player.name)}</span><input type="range" id="castVol" min="0" max="1" step="0.01" value="${CAST.audio.volume}"></label>` : ''}`;
}

// The keyboard's media keys and Windows' media controls (handled by the app, see main.rs).
listen('media-key', (e) => {
  const { action, pos } = e.payload || {};
  if (action === 'next') nextTrack(false);
  else if (action === 'previous') prevTrack();
  else if (action === 'seek') { if (curTrack()) P.audio.currentTime = pos; }
  else if (action === 'pause') { if (!P.audio.paused) P.audio.pause(); }
  else if (action === 'play') { if (P.audio.paused) togglePlay(); }
  else if (action === 'toggle') togglePlay();
});
document.addEventListener('keydown', (e) => {
  if (e.code !== 'Space' || e.target.closest('input, textarea, select, [contenteditable], .modal, .drawer, .ctx-menu')) return;
  if (!curTrack()) return;
  e.preventDefault();
  togglePlay();
});

/* ---------- audio output (e.g. a Voicemeeter input) ----------
   Outputs are picked by name ('' is Windows' default, followed when it changes). The engine opens
   each one in its own format, so one set up for 5.1 or 7.1 gets real surround. */
const OUT = { devices: [], id: '', label: '' };
try { const o = JSON.parse(localStorage.getItem('mh-output') || '{}'); OUT.id = o.label || ''; OUT.label = OUT.id; } catch { /* ignore */ }
async function listOutputs() {
  OUT.devices = await invoke('player_outputs').catch(() => []);
  return OUT.devices;
}
// "Speakers (Realtek) · 7.1" for surround outputs.
const outLabel = (d) => `${d.name}${d.channels > 2 ? ` · ${layoutName(d.channels) || `${d.channels} ch`}` : ''}`;
async function setOutput(name, quiet = false) {
  name = name || '';
  try { await invoke('player_output', { name: name || null }); } catch { return false; }
  OUT.id = name;
  OUT.label = name;
  try { localStorage.setItem('mh-output', JSON.stringify({ label: name })); } catch { /* ignore */ }
  if (!quiet) toast(`Music now plays through ${name || 'the system default output'}.`, 'ok');
  $$('#pOut, #npOut').forEach((b) => { b.classList.toggle('on', !!OUT.id); b.title = `Output: ${OUT.label || 'System default'}`; });
  return true;
}
function restoreOutput() {
  if (OUT.id) invoke('player_output', { name: OUT.id }).catch(() => {});
}

/* ---------- between songs: sweet fades, crossfade or gapless (Settings > Playback) ---------- */
const PLAYBACK = { transition: 'sweet', secs: 8, ratings: 'like', level: 'auto' };
try { Object.assign(PLAYBACK, JSON.parse(localStorage.getItem('mh-playback') || '{}')); } catch { /* ignore */ }
function applyPlayback(save = false) {
  invoke('player_options', { transition: PLAYBACK.transition, secs: +PLAYBACK.secs || 8 }).catch(() => {});
  invoke('player_level', { mode: PLAYBACK.level }).catch(() => {});
  if (save) {
    try { localStorage.setItem('mh-playback', JSON.stringify(PLAYBACK)); } catch { /* ignore */ }
  }
}
async function outputMenu(anchor) {
  await listOutputs();
  const r = anchor.getBoundingClientRect();
  const items = [{ icon: OUT.id ? 'speaker' : 'check', label: 'System default', run: () => setOutput('') }, '-',
    ...OUT.devices.map((d) => ({ icon: d.name === OUT.id ? 'check' : 'speaker', label: outLabel(d), run: () => setOutput(d.name) }))];
  contextMenu(r.left - 180, r.top - 8, items);
}

async function albumFromPlex(id, quiet = false) {
  if (needPlex()) return null;
  try { return await call('plex_album_tracks', { id }, { quiet }); } catch { return null; }
}
/* mode: 'play' | 'next' | 'queue'. onlyPath limits it to one track; startPath starts there. */
async function playAlbum(id, mode = 'play', { startPath = '', onlyPath = '' } = {}) {
  let list = await albumFromPlex(id);
  if (!list) return;
  if (onlyPath) list = list.filter((t) => pathKey(t.local_path) === pathKey(onlyPath));
  if (mode === 'play') {
    const start = startPath ? Math.max(0, list.findIndex((t) => pathKey(t.local_path) === pathKey(startPath))) : 0;
    playTracks(list, start, false);
  } else enqueue(list, mode === 'next');
}
async function playAlbums(ids, shuffle = false) {
  if (needPlex() || !ids.length) return;
  let started = false;
  // With several albums, one Plex can't find is skipped rather than stopping everything.
  const quiet = ids.length > 1;
  for (const id of ids.slice(0, 25)) {
    const list = await albumFromPlex(id, quiet);
    if (!list) continue;
    if (!started) { playTracks(list, 0, shuffle); started = true; } else enqueue(list, false, true);
  }
  if (!started && quiet) toast("Plex couldn't find any of these albums. Check the path mapping on the Plex page, or run a Plex scan.", 'warn', 8000);
}
async function shuffleLibrary() {
  if (needPlex() || !S.albums.length) return;
  const ids = [...S.albums].sort(() => Math.random() - 0.5).map((a) => a.id);
  await playAlbums(ids.slice(0, 12), true);
}
function openQueue() {
  // In the order they play: with shuffle on, the songs played already, this one, then the shuffle order.
  let rows = P.queue.map((_, i) => i);
  if (P.shuffle && !CAST.on && P.queue.length > 1 && P.idx >= 0) {
    const next = shuffleUpcoming();
    const later = new Set(next);
    rows = [...rows.filter((i) => i !== P.idx && !later.has(i)), P.idx, ...next];
  }
  const d = drawer(`
    <div class="drawer-head" style="align-items:center"><div style="flex:1"><div class="muted small">Queue</div><div style="font:700 22px var(--font-display)">${plural(P.queue.length, 'track')}</div></div>
      <button class="btn ghost" id="qClear">Clear</button><button class="x" data-close aria-label="Close">×</button></div>
    <div class="drawer-body"><div class="list queue-list" style="max-height:none;background:none">${rows.map((i) => [P.queue[i], i]).map(([t, i]) => `<div class="li ${i === P.idx ? 'playing' : ''}" data-q="${i}"><div class="art" style="${t.art_url ? `background-image:url('${esc(t.art_url)}')` : ''}"></div><div style="flex:1;min-width:0"><b class="ellipsis" style="display:block">${t.dj ? `<em class="djtag" title="Picked by the Guest DJ (${esc(djName(t.dj))})">DJ</em>` : ''}${esc(t.title)}</b><span class="muted small ellipsis" style="display:block">${esc(t.artist)} • ${esc(t.album)}</span></div><span class="dim small">${fmtDur(t.duration)}</span></div>`).join('')}</div></div>`);
  $$('[data-q]', d).forEach((li) => (li.onclick = () => { pickTrack(+li.dataset.q); openQueue(); }));
  $('#qClear', d).onclick = () => { castEnd(true, false); P.audio.stop(); P.queue = []; P.idx = -1; P.back = []; P.fwd = []; P.order = []; P.next = null; closeDrawer(); renderDock(); markPlaying(); saveQueue(); };
  const playing = $('.li.playing', d);
  if (playing) playing.scrollIntoView({ block: 'center' });
}

/* ---------- full-screen now playing ----------
   Covers the whole app and makes the window full screen. The layout follows the screen's shape:
   artwork beside the controls on landscape screens, stacked above them on portrait screens. */
// tab: what the section below the player shows ('queue' or 'related'); related: songs that sound
// like the current one (loaded when first shown); bar*: the progress bar's drawing loop.
const NP = { open: false, idleTimer: 0, tuckTimer: 0, peek: false, recentre: 0, tab: 'queue', hist: [], related: { key: '', items: [], error: '', loading: '' }, barRaf: 0, barKey: '' };
// The page below the player that was showing last ('history', 'queue', 'lyrics' or 'related').
const NP_PAGES = ['history', 'queue', 'lyrics', 'related'];
try { const t = localStorage.getItem('mh-np-tab'); if (NP_PAGES.includes(t)) NP.tab = t; } catch { /* Up next */ }
// Same as app.windows[0].minWidth/minHeight in tauri.conf.json. Lifted while full screen, so the
// window can fill a monitor narrower than that (a portrait screen with display scaling).
const MIN_WINDOW = [1000, 640];
async function windowFullscreen(on) {
  let w;
  try { w = TAURI.window.getCurrentWindow(); } catch { return; }
  try {
    if (on) { await w.setMinSize(null); await w.setFullscreen(true); }
    else { await w.setFullscreen(false); await w.setMinSize(new TAURI.window.LogicalSize(...MIN_WINDOW)); }
  } catch { /* the view still fills the window */ }
}
// Once `p` (going full screen, or back) is done and the window has stopped changing size: the same
// size three frames running (or after a moment, if it never changes).
async function windowSettled(p) {
  await p;
  const t0 = performance.now();
  let last = '';
  let same = 0;
  while (performance.now() - t0 < 700) {
    await new Promise((r) => requestAnimationFrame(r));
    const size = `${innerWidth}x${innerHeight}`;
    same = size === last ? same + 1 : 0;
    last = size;
    if (same >= 2) return;
  }
}
/* ---------- the full-screen player's sheet, as Deezer's ----------
   The full-screen player is a sheet that collapses into the player bar and rises back out of it,
   drawn at `p`: how far into the bar it is (0: open, 1: the bar). Its top edge runs from the top of
   the screen to the bar's top and its bottom edge from the bottom of the screen to the bar's bottom,
   in step. It comes in from the sides a little and its corners round a little as it goes (as far as
   Deezer's, 3px and 14px), then near the bar it takes the bar's own width and corners. What the two
   share flies between its place in the player and its twin in the bar, shrinking as it goes: the
   cover to the thumbnail (its corners rounding, its fade into the background filling in: sheetFly),
   the title and artist to the bar's, the play and next buttons (and any others the bar shows) to
   its buttons, the progress bar to its line (sheetParts). Each stays as it is the whole way, and
   only at the very end gives way to its twin. The rest of the player rides down with the top edge,
   the bottom edge cutting it off, and fades by halfway, its top bar first. Near the bar the sheet is
   the bar: its ground is the bar's own (its glass, or its colour), giving way to the player's colours
   as it grows, and the bar itself lies on it along the bottom edge (dockRide), so the one turns into
   the other with nothing showing through. A tap sweeps
   it open or shut (Deezer's timings: about a quarter and a third of a second); a finger drags it, up
   from the player bar or down from the top of the full-screen player, and when let go it finishes the
   way it was going (sheetSettle). Without animations (the phone's setting) it just opens and closes. */
function sheetGeom() {
  const dock = $('#dock');
  const r0 = dock?.getBoundingClientRect();
  if (!r0?.width || !r0.height || matchMedia('(prefers-reduced-motion: reduce)').matches) return null;
  // Where the bar sits when it isn't riding on a sheet (dockRide), and how it looks then.
  const ty = parseFloat((dock.style.translate || '').split(' ')[1]) || 0;
  const r = new DOMRect(r0.x, r0.y - ty, r0.width, r0.height);
  if (r.top < 40) return null;
  const cs = getComputedStyle(dock);
  const look = dock._look || { color: cs.backgroundColor, image: cs.backgroundImage, blur: cs.backdropFilter || cs.webkitBackdropFilter || 'none' };
  // The bar's thumbnail, where the cover lands.
  const tile = dock.querySelector('.now .tile');
  const tr = tile?.getBoundingClientRect();
  const thumb = tr?.width ? { x: tr.x, y: tr.y - ty, w: tr.width, h: tr.height, rad: parseFloat(getComputedStyle(tile).borderTopLeftRadius) || 0 } : null;
  return { r, W: innerWidth, H: innerHeight, look, thumb, round: Math.min(parseFloat(cs.borderTopLeftRadius) || 0, r.height / 2) };
}
const lerp = (a, b, k) => a + (b - a) * k;
const clamp01 = (v) => Math.min(1, Math.max(0, v));
const smooth = (v) => v * v * (3 - 2 * v);
// The player bar while a sheet is coming out of it or going into it: above the sheet, moved down
// `y` with the sheet's bottom edge, at `a` (its song and buttons; the sheet under it has the bar's
// ground), its thumbnail hidden while the cover flies to it (`fly`). Null `g`: back to itself.
function dockRide(g, y, a, fly) {
  const dock = $('#dock');
  if (!dock) return;
  const tile = dock.querySelector('.now .tile');
  if (!g) {
    if (!dock._look) return;
    dock._look = null;
    for (const k of ['translate', 'opacity', 'visibility', 'zIndex', 'position', 'background', 'backdropFilter', 'webkitBackdropFilter', 'willChange', 'transition']) dock.style[k] = '';
    if (tile) tile.style.visibility = '';
    return;
  }
  if (tile) tile.style.visibility = fly ? 'hidden' : '';
  if (!dock._look) {
    dock._look = g.look;
    if (getComputedStyle(dock).position === 'static') dock.style.position = 'relative';
    Object.assign(dock.style, { zIndex: '16', background: 'none', backdropFilter: 'none', webkitBackdropFilter: 'none', willChange: 'translate, opacity', transition: 'none' });
  }
  dock.style.translate = `0 ${y.toFixed(1)}px`;
  dock.style.opacity = a < 1 ? a.toFixed(3) : '';
  dock.style.visibility = a > 0 ? '' : 'hidden';
}
const SHEET_GROUND = ['backgroundColor', 'backgroundImage', 'backgroundRepeat', 'backgroundPosition', 'backgroundSize', 'backdropFilter', 'webkitBackdropFilter'];
// The cover that flies between the player and the bar's thumbnail: a copy of it, made when the sheet
// starts moving, from where the cover is then. None (the cover goes with the rest) when lyrics or a
// visualizer have its place, the song has no cover, or it's scrolled out of view.
// It's drawn once, at the cover's full size, and only scaled from then on (a phone redrawing a big
// cover every frame stutters): a clip moves and takes the flying cover's size and corners, and in it
// the cover as the player shows it (fading into the background), with the cover as the thumbnail
// shows it (all there) over it, coming in towards the end.
function sheetFly(el, g) {
  if (el._fly !== undefined) return el._fly;
  el._fly = null;
  const art = el.querySelector('.np-art');
  if (!art || !g.thumb || LYR.on || VIZ.mode !== 'off') return null;
  const cs = getComputedStyle(art);
  const a = art.getBoundingClientRect();
  if (!a.width || !a.height || a.bottom < 40 || a.top > g.H - 40 || cs.backgroundImage === 'none') return null;
  const f = document.createElement('div');
  f.className = 'np-fly';
  f.setAttribute('aria-hidden', 'true');
  f.innerHTML = '<div><i></i><i></i></div>';
  const s = f.firstChild;
  s.style.width = `${a.width}px`;
  s.style.height = `${a.height}px`;
  const [faded, full] = s.children;
  for (const i of [faded, full]) Object.assign(i.style, { backgroundImage: cs.backgroundImage, backgroundColor: cs.backgroundColor, backgroundPosition: cs.backgroundPosition });
  faded.style.maskImage = faded.style.webkitMaskImage = cs.maskImage || cs.webkitMaskImage || 'none';
  full.style.opacity = '0';
  el.insertBefore(f, el.querySelector('.np-scroll')); // under the player, as the cover is: its top bar stays over it
  el._fly = { f, s, full, a };
  return el._fly;
}
// The player's parts and their twins in the bar (a twin the bar doesn't show: the part fades with
// the rest). Texts take the bar's text size, buttons its button size, the progress bar its line.
const SHEET_TWINS = [
  ['.np-title', '.now b', 'text'],
  ['.np-artist', '.now > div > span', 'text'],
  ['.np-btns .main .round', '#pPlay', 'btn'],
  ['.np-btns .main > :last-child', '#pNext', 'btn'],
  ['.np-btns .main > :first-child', '#pPrev', 'btn'],
  ['.np-btns > :first-child', '#pShuf', 'btn'],
  ['.np-btns > :last-child', '#pRep', 'btn'],
];
// What goes with a flying part as one piece (shrinking with it, keeping its place beside it) while it
// fades: the rest of the controls with the play button, the title's buttons with the title.
const SHEET_FOLLOW = [
  ['.np-btns button, .np-prog', '.np-btns .main .round'],
  ['.np-actions', '.np-title'],
];
// Which parts fly to a twin and which fade, with where each is; found when the sheet starts moving
// (again if the player is redrawn meanwhile). Everything in the player holding no flying part fades
// as one piece; what holds one is opened up down to it.
function sheetParts(el, g) {
  const was = el._parts;
  if (was && (was.twins[0]?.a.isConnected ?? true) && (was.fade[0]?.isConnected ?? true)) return was;
  const sc = el.querySelector('.np-scroll');
  const dock = $('#dock');
  const twins = [];
  if (sc && dock) {
    const dy = dock.getBoundingClientRect().top - g.r.top; // the bar riding on the sheet
    const sy = el._scY || 0; // the player riding with the top edge
    for (const [mine, theirs, kind] of SHEET_TWINS) {
      const a = sc.querySelector(mine);
      const b = dock.querySelector(theirs);
      if (!a || !b || twins.some((t) => t.a === a)) continue;
      const ra0 = a.getBoundingClientRect();
      const rb0 = b.getBoundingClientRect();
      if (!ra0.width || !ra0.height || !rb0.width || !rb0.height || getComputedStyle(a).visibility !== 'visible') continue;
      const ra = new DOMRect(ra0.x, ra0.y - sy, ra0.width, ra0.height);
      if (ra.bottom < 0 || ra.top > g.H) continue; // scrolled away (to the queue)
      const rb = new DOMRect(rb0.x, rb0.y - dy, rb0.width, rb0.height);
      const s = kind === 'text' ? (parseFloat(getComputedStyle(b).fontSize) || 14) / (parseFloat(getComputedStyle(a).fontSize) || 14) : rb.width / ra.width;
      twins.push({ a, ra, rb, kind, s });
    }
  }
  const follow = [];
  if (sc) {
    const sy = el._scY || 0;
    for (const [sel, leadSel] of SHEET_FOLLOW) {
      const lead = twins.find((t) => t.a === sc.querySelector(leadSel));
      if (!lead) continue;
      for (const a of sc.querySelectorAll(sel)) {
        if (twins.some((t) => a === t.a || a.contains(t.a)) || follow.some((f) => f.a === a)) continue;
        const r0 = a.getBoundingClientRect();
        if (r0.width && r0.height) follow.push({ a, ra: new DOMRect(r0.x, r0.y - sy, r0.width, r0.height), lead });
      }
    }
  }
  const keep = new Set();
  for (const t of twins) for (let n = t.a.parentElement; n && n !== sc; n = n.parentElement) keep.add(n);
  const fade = [];
  const walk = (n) => {
    for (const c of n.children) {
      if (twins.some((t) => t.a === c)) continue;
      if (keep.has(c)) walk(c);
      else fade.push(c);
    }
  };
  if (sc) walk(sc);
  // Each on a layer of its own while it moves, so moving it doesn't redraw the player.
  for (const t of [...twins, ...follow]) { t.a.classList.add('sheet-fly'); t.a.style.transformOrigin = '0 0'; }
  for (const n of fade) n.classList.add('sheet-fade');
  el._parts = { twins, follow, fade };
  el.classList.add('sheet-on');
  return el._parts;
}
// Draws a moving sheet again where it is, after the player or the bar was redrawn under it.
function sheetRepaint() {
  for (const el of $$('.np.sheet-on')) if (el._g) sheetPaint(el, el._g, el._p);
}
function sheetPaint(el, g, p) {
  const q = clamp01(p);
  el._p = q;
  el._g = g;
  const late = 0.75;
  const k = q < late ? 0 : (q - late) / (1 - late); // taking the bar's width and corners
  const early = Math.min(1, q / late);
  const side = (bar) => lerp(lerp(0, 3, early), bar, k);
  const top = q * g.r.top;
  const bottom = q * Math.max(0, g.H - g.r.bottom);
  const left = side(g.r.left);
  const right = side(Math.max(0, g.W - g.r.right));
  const rad = lerp(lerp(0, 14, early), g.round, k).toFixed(1);
  if (el.style.animation !== 'none') el.style.animation = 'none';
  el.style.clipPath = `inset(${top.toFixed(1)}px ${right.toFixed(1)}px ${bottom.toFixed(1)}px ${left.toFixed(1)}px round ${rad}px)`;
  // The ground: the bar's own at the bar (its glass, drawn where the bar is), the player's colours
  // over it within the first sixth of the way (the glass is costly to keep up over a whole sheet).
  const own = q >= 0.97 ? 0 : clamp01((0.97 - q) / 0.15);
  const bg = el.querySelector('.np-bg');
  if (bg) bg.style.opacity = own < 1 ? own.toFixed(3) : '';
  if (own < 1 && !el._ground) {
    el._ground = true;
    Object.assign(el.style, {
      backgroundColor: g.look.color, backgroundImage: g.look.image, backgroundRepeat: 'no-repeat',
      backgroundPosition: `${g.r.left.toFixed(1)}px ${g.r.top.toFixed(1)}px`, backgroundSize: `${g.r.width.toFixed(1)}px ${g.r.height.toFixed(1)}px`,
    });
    el.style.backdropFilter = el.style.webkitBackdropFilter = g.look.blur;
  } else if (own >= 1 && el._ground) {
    el._ground = false;
    SHEET_GROUND.forEach((n) => { el.style[n] = ''; });
  }
  // The cover, on a straight line from its place to the thumbnail, its corners rounding from the
  // start; it keeps its fade into the background (the title lies on it, as in the player) until past
  // halfway, then fills in to the thumbnail.
  const fly = sheetFly(el, g);
  if (fly) {
    const { f, s, full, a } = fly;
    const T = g.thumb;
    const w = lerp(a.width, T.w, q);
    f.style.transform = `translate(${lerp(a.left, T.x, q).toFixed(1)}px, ${lerp(a.top, T.y, q).toFixed(1)}px)`;
    f.style.width = `${w.toFixed(1)}px`;
    f.style.height = `${lerp(a.height, T.h, q).toFixed(1)}px`;
    f.style.borderRadius = `${lerp(lerp(0, 16, Math.min(1, q / 0.3)), T.rad, q).toFixed(1)}px`;
    s.style.transform = `scale(${(w / a.width).toFixed(4)})`;
    full.style.opacity = smooth(clamp01((q - 0.55) / 0.4)).toFixed(3);
    const art = el.querySelector('.np-art'); // (a fresh one if the player was redrawn meanwhile)
    if (art && art.style.visibility !== 'hidden') art.style.visibility = 'hidden';
  }
  // The bar on it: its song and buttons only in the last stretch, as the parts land on them.
  const twin = clamp01((q - 0.86) / 0.14) ** 2;
  dockRide(g, (1 - q) * Math.max(0, g.H - g.r.bottom), twin, !!fly);
  const sc = el.querySelector('.np-scroll');
  if (!sc) return;
  // The player rides down with the top edge; its parts with a twin fly from there to it.
  const parts = sheetParts(el, g);
  el._scY = q ? top : 0;
  sc.style.transform = q ? `translateY(${top.toFixed(1)}px)` : '';
  // Puts a part's box (`r`, where it is open) with its top-left at x, y, at scale s.
  const place = (a, r, x, y, s) => {
    a.style.transform = q ? `translate(${(x - r.left).toFixed(1)}px, ${(y - r.top - top).toFixed(1)}px) scale(${s.toFixed(4)})` : '';
  };
  for (const t of parts.twins) {
    const { ra, rb } = t;
    const s = lerp(1, t.s, q);
    // Texts keep to the left, buttons are centred; both centred up and down.
    t.cx = lerp(ra.left + ra.width / 2, rb.left + rb.width / 2, q);
    t.cy = lerp(ra.top + ra.height / 2, rb.top + rb.height / 2, q);
    t.sc = s;
    const x = t.kind === 'btn' ? t.cx - (ra.width * s) / 2 : lerp(ra.left, rb.left, q);
    if (t.kind !== 'btn') t.cx = x + (ra.width * s) / 2;
    place(t.a, ra, x, t.cy - (ra.height * s) / 2, s);
    t.a.style.opacity = twin > 0 ? (1 - twin).toFixed(3) : '';
  }
  // Its followers keep their place beside it, scaled with it.
  for (const f of parts.follow) {
    const { ra, lead } = f;
    const L = lead.ra;
    const cx = lead.cx + (ra.left + ra.width / 2 - (L.left + L.width / 2)) * lead.sc;
    const cy = lead.cy + (ra.top + ra.height / 2 - (L.top + L.height / 2)) * lead.sc;
    place(f.a, ra, cx - (ra.width * lead.sc) / 2, cy - (ra.height * lead.sc) / 2, lead.sc);
  }
  // The rest: all there at first, gone by halfway; the top bar sooner.
  const fade = 1 - smooth(clamp01((q - 0.1) / 0.45));
  for (const n of parts.fade) n.style.opacity = fade < 1 ? fade.toFixed(3) : '';
  const bar = el.querySelector('.np-top');
  if (bar) bar.style.opacity = q ? String(Math.max(0, Math.min(fade, 1 - q / 0.2))) : '';
}
function sheetClear(el) {
  cancelAnimationFrame(el._raf); // a finger's last move, not drawn yet
  el._raf = 0;
  el._want = null;
  el._p = 0;
  el.style.clipPath = '';
  SHEET_GROUND.forEach((n) => { el.style[n] = ''; });
  const bg = el.querySelector('.np-bg');
  if (bg) bg.style.opacity = '';
  const sc = el.querySelector('.np-scroll');
  if (sc) { sc.style.transform = ''; sc.style.opacity = ''; }
  const bar = el.querySelector('.np-top');
  if (bar) bar.style.opacity = '';
  for (const t of [...(el._parts?.twins || []), ...(el._parts?.follow || [])]) {
    t.a.style.transform = '';
    t.a.style.transformOrigin = '';
    t.a.style.opacity = '';
    t.a.classList.remove('sheet-fly');
  }
  for (const n of el._parts?.fade || []) { n.style.opacity = ''; n.classList.remove('sheet-fade'); }
  el._ground = false;
  el._g = null;
  el._parts = undefined;
  el._scY = 0;
  el.classList.remove('sheet-on');
  el._fly?.f.remove();
  el._fly = undefined;
  const art = el.querySelector('.np-art');
  if (art) art.style.visibility = '';
  dockRide(null);
}
// An easing curve as CSS's cubic-bezier(), as a function of time (0..1).
function bezier(x1, y1, x2, y2) {
  const cx = 3 * x1, bx = 3 * (x2 - x1) - cx, ax = 1 - cx - bx;
  const cy = 3 * y1, by = 3 * (y2 - y1) - cy, ay = 1 - cy - by;
  const sx = (t) => ((ax * t + bx) * t + cx) * t;
  const sy = (t) => ((ay * t + by) * t + cy) * t;
  return (x) => {
    if (x <= 0) return 0;
    if (x >= 1) return 1;
    let lo = 0, hi = 1, t = x;
    for (let i = 0; i < 24; i++) {
      const v = sx(t);
      if (Math.abs(v - x) < 1e-4) break;
      if (v < x) lo = t; else hi = t;
      t = (lo + hi) / 2;
    }
    return sy(t);
  };
}
// Deezer's, fitted to a 20 fps recording of it: opening, slow off the bar, a fast sweep up, a soft
// stop (270ms); closing, a slow start, a steady middle, a soft landing (300ms). Let go of a drag, it
// carries on from the finger's speed.
const EASE_OPEN = bezier(0.6, 0.05, 0.55, 1);
const EASE_CLOSE = bezier(0.45, 0.1, 0.6, 1);
const EASE_FLING = bezier(0.2, 0.6, 0.3, 1);
// Moves the sheet from `from` to `to` over `ms`. True when it got there, false when something else
// took it over (another sweep, or a finger).
// The clock starts once the first frame is up: setting it up (the player drawn, its pieces given
// layers) can take a phone a frame or two, and a clock started before would skip the start.
function sheetTo(el, g, from, to, ms, ease) {
  sheetHold(el);
  return new Promise((done) => {
    let t0 = 0;
    el._cancel = () => done(false);
    const step = (now) => {
      if (!t0) { // the first frame: where it starts (this is where it's set up)
        t0 = -1;
        sheetPaint(el, g, from);
        el._tween = requestAnimationFrame(step);
        return;
      }
      if (t0 < 0) t0 = now;
      const k = Math.min(1, (now - t0) / ms);
      sheetPaint(el, g, from + (to - from) * ease(k));
      if (k < 1) { el._tween = requestAnimationFrame(step); return; }
      el._tween = 0;
      el._cancel = null;
      done(true);
    };
    el._tween = requestAnimationFrame(step);
  });
}
// Under a finger: a phone reports touches faster than it draws (up to twice a frame), so the sheet is
// drawn once a frame, where the finger last was. sheetAt: where it is, or is about to be drawn.
function sheetFollow(el, g, p) {
  el._want = p;
  if (!el._raf) el._raf = requestAnimationFrame(() => { el._raf = 0; if (el._want != null) sheetPaint(el, g, el._want); });
}
const sheetAt = (el) => el._want ?? el._p ?? 0;
// Stops a sweep where it is (a finger took the sheet).
function sheetHold(el) {
  cancelAnimationFrame(el._raf);
  el._raf = 0;
  el._want = null;
  cancelAnimationFrame(el._tween);
  el._tween = 0;
  const cancel = el._cancel;
  el._cancel = null;
  cancel?.();
}
// A drag let go at `p`: on to `to`, quicker the less is left.
function sheetSettle(el, g, p, to) {
  return sheetTo(el, g, p, to, Math.max(140, 320 * Math.abs(to - p)), EASE_FLING);
}
/* Up from the player bar (touch and hold the song, then pull): the full-screen player's sheet rises
   under the finger, its top edge following it, down again too. Let go high enough, or with a flick
   up, and it opens; otherwise it drops back into the bar. A plain tap still opens it with a sweep. */
const DOCK_DRAG = { quiet: 0 };
function dockDrag(dock) {
  let d = null;
  dock.addEventListener('touchstart', (e) => {
    d = null;
    if (e.touches.length !== 1 || NP.open || !curTrack() || e.target.closest('button, input, .seek, .stars')) return;
    d = { x0: e.touches[0].clientX, y0: e.touches[0].clientY, on: false, track: [] };
  }, { passive: true });
  dock.addEventListener('touchmove', (e) => {
    if (!d) return;
    const t = e.touches[0];
    const dx = t.clientX - d.x0;
    const dy = t.clientY - d.y0;
    if (!d.on) {
      if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
      if (dy > -8 || Math.abs(dx) > Math.abs(dy)) { d = null; return; } // only up
      d.geo = sheetGeom();
      d.el = d.geo ? openNowPlaying({ drag: true }) : null;
      if (!d.el) { d = null; return; }
      d.on = true;
      d.grab = d.y0 - d.geo.r.top; // where on the bar the finger holds it
    }
    if (e.cancelable) e.preventDefault();
    sheetFollow(d.el, d.geo, (t.clientY - d.grab) / d.geo.r.top);
    d.track.push([e.timeStamp, t.clientY]);
    if (d.track.length > 5) d.track.shift();
  }, { passive: false });
  const end = () => {
    const x = d;
    d = null;
    if (!x?.on) return;
    DOCK_DRAG.quiet = Date.now() + 400; // not a tap
    const [t1, y1] = x.track[0] || [0, 0];
    const [t2, y2] = x.track[x.track.length - 1] || [0, 0];
    const speed = t2 > t1 ? (y2 - y1) / (t2 - t1) : 0; // px per ms, downwards
    const p = sheetAt(x.el);
    if (!NP.open || $('#np') !== x.el) return;
    if (speed < -0.4 || (p < 0.7 && speed < 0.3)) sheetSettle(x.el, x.geo, p, 0).then((done) => { if (done) { sheetClear(x.el); if (!IS_ANDROID) windowFullscreen(true); } });
    else closeNowPlaying(p);
  };
  dock.addEventListener('touchend', end);
  dock.addEventListener('touchcancel', end);
  dock.addEventListener('click', (e) => { if (Date.now() < DOCK_DRAG.quiet) { e.stopPropagation(); e.preventDefault(); } }, true);
}
dockDrag($('#dock'));
// `opts.drag`: a finger is pulling it up from the player bar, and moves it itself. Returns it.
function openNowPlaying(opts = {}) {
  if (NP.open || !curTrack()) return null;
  NP.open = true;
  bannerPlay(false);
  closeMenu();
  $$('.np-closing').forEach((x) => { sheetHold(x); x.remove(); }); // one still going back into the bar
  dockRide(null);
  const el = document.createElement('div');
  el.className = 'np';
  el.id = 'np';
  el.setAttribute('role', 'dialog');
  el.setAttribute('aria-label', 'Now playing');
  // The backdrop stays put; only the scrolling page is redrawn on changes. (The visualizer draws in
  // the cover's place, inside the page.)
  el.innerHTML = '<div class="np-bg"></div><div class="np-scroll" id="npScroll" tabindex="-1"></div>';
  el.onmousemove = npWake;
  el.onwheel = npWake;
  // A tap brings back the title and buttons tucked away for the lyrics (npTuck); not a tap on a
  // lyric line (it plays from there), nor on what stays in view (play controls, tabs, top bar).
  el.addEventListener('click', (e) => { if (!e.target.closest('#npLyr [data-li], .np-btns button, .np-tabs, .np-top button')) npTuck(true); }, true);
  el.addEventListener('keydown', () => npTuck(true));
  npSwipe(el);
  // The cover: a tap shows a visualizer in its place (or the cover again), a long-press or
  // right-click lists them all. With lyrics on, a tap there is for the lyrics instead.
  el.addEventListener('click', (e) => { if (!LYR.on && npOnCover(e)) vizToggle(); });
  el.addEventListener('contextmenu', (e) => {
    if (!npOnCover(e) || e.target.closest('.lyr-plain')) return;
    e.preventDefault();
    vizMenu(e.clientX, e.clientY);
  });
  document.body.append(el);
  const sc = $('#npScroll', el);
  renderNowPlaying();
  // It rises out of the player bar. On Windows the window goes full screen too: first (the bar moves
  // to the foot of the screen with it), the sheet out of sight until the window has its new size and
  // then rising from where the bar is now. (Dragged up on a touch screen, once it's all the way open.)
  const rise = () => {
    if ($('#np') !== el) return; // closed meanwhile
    el.style.visibility = '';
    sc.focus({ preventScroll: true });
    const g = sheetGeom();
    if (!g) return;
    sheetPaint(el, g, 1);
    if (!opts.drag) sheetTo(el, g, 1, 0, 270, EASE_OPEN).then((done) => { if (done) sheetClear(el); });
  };
  if (IS_ANDROID || opts.drag) rise();
  else {
    el.style.visibility = 'hidden';
    windowSettled(windowFullscreen(true)).then(rise);
  }
  if (IS_ANDROID) windowFullscreen(true);
  npWake();
  vizStart();
  NP.barRaf = requestAnimationFrame(npDrawBar);
  // Once: where the visualizers are now (they used to have a button).
  try {
    if (!localStorage.getItem('mh-viz-tip')) {
      localStorage.setItem('mh-viz-tip', '1');
      setTimeout(() => toast(IS_ANDROID ? 'Tip: tap the cover for a visualizer, swipe it sideways for another, or long-press it for the list.'
        : 'Tip: click the cover for a visualizer, press V (Shift+V) for another, or right-click it for the list.', 'info', 7000), 900);
    }
  } catch { /* no tip */ }
  return el;
}
// `from`: where a finger let go of the sheet (sheetPaint's p), so it carries on from there.
function closeNowPlaying(from) {
  if (!NP.open) return;
  NP.open = false;
  clearTimeout(NP.idleTimer);
  clearTimeout(NP.tuckTimer);
  cancelAnimationFrame(NP.barRaf);
  NP.barRaf = 0;
  vizStop();
  if (S.modal?.[1]?.classList.contains('np-colpanel')) closeModal(); // its colour panel goes with it
  const el = $('#np');
  if (!el) { windowFullscreen(false); return; }
  // While it goes into the bar it's no longer the player: nothing finds it by id, nothing taps it.
  el.removeAttribute('id');
  el.querySelectorAll('[id]').forEach((n) => n.removeAttribute('id'));
  el.classList.add('np-closing');
  const finish = () => {
    el.remove();
    if (NP.open) return; // opened again meanwhile: the new sheet has the bar
    dockRide(null);
    windowFullscreen(false);
    bannerPlay(true);
  };
  const g = sheetGeom();
  if (!g) { finish(); return; }
  const dragged = typeof from === 'number';
  const p = dragged ? from : el._p || 0;
  (dragged ? sheetSettle(el, g, p, 1) : sheetTo(el, g, p, 1, Math.max(120, 300 * (1 - p)), EASE_CLOSE)).then(finish);
}
// Scroll the full-screen view down to the queue, or back up to the player.
function npShowQueue(show) {
  const sc = $('#npScroll');
  const q = $('#npQ');
  if (sc && q) sc.scrollTo({ top: show ? q.offsetTop : 0, behavior: 'smooth' });
}
function removeFromQueue(i) {
  if (i === P.idx || i < 0 || i >= P.queue.length) return;
  if (CAST.on) castRemove(P.queue[i]);
  P.queue.splice(i, 1);
  if (i < P.idx) P.idx--;
  renderDock();
  saveQueue();
}
// A song swiped out of Up next, with Undo (not while casting: the other player has taken it out).
function npQueueRemove(t) {
  const i = P.queue.indexOf(t);
  if (i < 0 || i === P.idx) { renderDock(); return; }
  const k = P.order.indexOf(t);
  removeFromQueue(i);
  try { localStorage.setItem('mh-qhint', '1'); } catch { /* the hint stays */ }
  const msg = `Took "${t.title}" out of the queue.`;
  if (CAST.on) { toast(msg); return; }
  toast(msg, 'ok', 6000, {
    label: 'Undo',
    run: () => {
      if (P.queue.includes(t) || !P.queue.length) return;
      const at = Math.min(i, P.queue.length);
      P.queue.splice(at, 0, t);
      if (at <= P.idx) P.idx++;
      if (P.shuffle && k >= 0) P.order.splice(Math.min(k, P.order.length), 0, t);
      renderDock();
      saveQueue();
    },
  });
}
// A song of Up next moved from place `from` to `to` in its part of the list (`sec`: 'next', or 'wrap'
// for "Then from the start"), whose songs were `tracks` at queue places `slots`. With shuffle on the
// shuffle order is what's shown, so it takes the new order; otherwise the songs swap places in the queue.
function npQueueMove(sec, tracks, slots, from, to) {
  if (CAST.on || from === to) return;
  const moved = tracks.slice();
  moved.splice(to, 0, moved.splice(from, 1)[0]);
  if (sec === 'next' && P.shuffle && P.queue.length > 1) {
    // Songs Previous went back past are in it too, now just part of the order.
    const set = new Set(moved);
    P.order = [...moved, ...P.order.filter((x) => !set.has(x))];
    P.fwd = [];
  } else {
    if (slots.some((qi, k) => P.queue[qi] !== tracks[k])) return; // the queue changed meanwhile
    slots.forEach((qi, k) => { P.queue[qi] = moved[k]; });
  }
  try { localStorage.setItem('mh-qhint', '1'); } catch { /* the hint stays */ }
  // The engine is told again if the song after this one is another now.
  const u = upcoming(true);
  if (P.next && (!u || P.queue[u.idx] !== P.next.track)) P.next.key = '';
  renderDock();
  saveQueue();
}
/* Up next by touch (or mouse): a song swiped sideways comes out of the queue; pressed and held, it
   lifts and follows the finger up or down its part of the list (the list scrolls at the edges), the
   others making room. Not the song playing, and no moving while casting (the player keeps its own
   order). Rows let the page scroll up and down (touch-action: pan-y), so a sideways swipe is ours. */
const QG = { g: null, quiet: 0, touchAt: 0 };
function npQueueGestures(box) {
  if (!box) return;
  const sc = () => $('#npScroll');
  const start = (x, y, target) => {
    const row = target.closest?.('.np-qsec > .np-qrow.q');
    if (!row || target.closest('.stars') || QG.g) return false;
    const g = { row, sec: row.parentElement, x0: x, y0: y, x, y, mode: 'wait', hist: [[performance.now(), x]] };
    if (!CAST.on) g.timer = setTimeout(() => lift(g), 450);
    QG.g = g;
    return true;
  };
  const lift = (g) => {
    if (QG.g !== g || g.mode !== 'wait' || !g.row.isConnected) return;
    g.mode = 'drag';
    g.rows = [...g.sec.children].filter((r) => r.classList.contains('np-qrow'));
    g.tracks = g.rows.map((r) => P.queue[+r.dataset.qi]);
    g.slots = g.rows.map((r) => +r.dataset.qi);
    g.from = g.to = g.rows.indexOf(g.row);
    g.step = g.rows.length > 1 ? g.rows[1].offsetTop - g.rows[0].offsetTop : g.row.offsetHeight;
    g.mids = g.rows.map((r) => r.offsetTop + r.offsetHeight / 2);
    g.top0 = sc()?.scrollTop || 0;
    g.sec.classList.add('dragging');
    g.row.classList.add('lifted');
    navigator.vibrate?.(12);
    dragTo(g);
    edgeScroll(g);
  };
  // The lifted row under the finger; the rows it has passed step aside.
  const dragTo = (g) => {
    const dy = g.y - g.y0 + ((sc()?.scrollTop || 0) - g.top0);
    g.row.style.transform = `translateY(${dy}px) scale(1.02)`;
    const mid = g.mids[g.from] + dy;
    let to = g.from;
    g.rows.forEach((r, j) => {
      if (j === g.from) return;
      const passed = j < g.from ? mid < g.mids[j] : mid > g.mids[j];
      r.style.transform = passed ? `translateY(${j < g.from ? g.step : -g.step}px)` : '';
      if (passed) to = j < g.from ? Math.min(to, j) : Math.max(to, j);
    });
    g.to = to;
  };
  // Near the top or bottom edge, the list scrolls (not past the top of the queue).
  const edgeScroll = (g) => {
    if (QG.g !== g || g.mode !== 'drag') return;
    const s = sc();
    if (s) {
      const r = s.getBoundingClientRect();
      const top = r.top + ($('.np-qhead')?.offsetHeight || 0) + 30;
      const bottom = r.bottom - 50;
      const v = g.y < top ? -Math.min(18, (top - g.y) / 3 + 2) : g.y > bottom ? Math.min(18, (g.y - bottom) / 3 + 2) : 0;
      if (v) {
        const before = s.scrollTop;
        s.scrollTop = Math.max($('#npQ')?.offsetTop || 0, s.scrollTop + v);
        if (s.scrollTop !== before) dragTo(g);
      }
    }
    requestAnimationFrame(() => edgeScroll(g));
  };
  // True when the move is ours (the page mustn't scroll).
  const move = (x, y) => {
    const g = QG.g;
    if (!g) return false;
    g.x = x;
    g.y = y;
    const dx = x - g.x0;
    const dy = y - g.y0;
    if (g.mode === 'wait') {
      if (Math.abs(dx) < 10 && Math.abs(dy) < 10) return false;
      clearTimeout(g.timer);
      if (Math.abs(dx) <= Math.abs(dy) * 1.2) { QG.g = null; return false; } // scrolling the list
      g.mode = 'swipe';
      g.row.classList.add('swiping');
    }
    if (g.mode === 'swipe') {
      g.hist.push([performance.now(), x]);
      if (g.hist.length > 5) g.hist.shift();
      g.row.style.transform = `translateX(${dx}px)`;
      g.row.style.opacity = String(Math.max(0.25, 1 - Math.abs(dx) / Math.max(1, g.row.offsetWidth)));
      return true;
    }
    dragTo(g);
    return true;
  };
  const end = (cancelled = false) => {
    const g = QG.g;
    if (!g) return;
    QG.g = null;
    clearTimeout(g.timer);
    if (g.mode === 'wait') return; // a tap: the row's click plays it
    QG.quiet = Date.now() + 400; // and not after a swipe or a move
    const row = g.row;
    if (g.mode === 'swipe') {
      const dx = g.x - g.x0;
      const [t1, x1] = g.hist[0];
      const [t2, x2] = g.hist[g.hist.length - 1];
      const speed = t2 > t1 ? (x2 - x1) / (t2 - t1) : 0; // px per ms
      const w = row.offsetWidth || 300;
      const out = !cancelled && (Math.abs(dx) > w * 0.35 || (Math.abs(speed) > 0.6 && Math.abs(dx) > 50 && Math.sign(speed) === Math.sign(dx)));
      if (!out) {
        row.style.transition = 'transform .2s ease, opacity .2s ease';
        row.style.transform = '';
        row.style.opacity = '';
        setTimeout(() => { row.style.transition = ''; row.classList.remove('swiping'); }, 220);
        return;
      }
      // Off the side, the gap closes, and it's out of the queue.
      const t = P.queue[+row.dataset.qi];
      row.style.transition = 'transform .18s ease-out, opacity .18s ease-out';
      row.style.transform = `translateX(${dx < 0 ? -110 : 110}%)`;
      row.style.opacity = '0';
      setTimeout(() => {
        row.style.overflow = 'hidden';
        row.style.height = `${row.offsetHeight}px`;
        void row.offsetHeight;
        row.style.transition = 'height .16s ease, padding .16s ease';
        row.style.height = '0px';
        row.style.paddingTop = row.style.paddingBottom = '0px';
        setTimeout(() => { if (t) npQueueRemove(t); }, 170);
      }, 180);
      return;
    }
    // Dropped: it glides into its new place, then the list is drawn in the new order.
    const settle = () => {
      g.sec.classList.remove('dragging');
      g.rows.forEach((r) => { r.style.transform = ''; r.style.transition = ''; });
      row.classList.remove('lifted');
    };
    if (cancelled || !row.isConnected || g.to === g.from) { settle(); return; }
    row.style.transition = 'transform .16s ease';
    row.style.transform = `translateY(${(g.to - g.from) * g.step}px)`;
    setTimeout(() => {
      settle();
      npQueueMove(g.sec.dataset.sec, g.tracks, g.slots, g.from, g.to);
    }, 170);
  };
  box.addEventListener('touchstart', (e) => {
    QG.touchAt = Date.now();
    if (e.touches.length !== 1) { end(true); return; }
    start(e.touches[0].clientX, e.touches[0].clientY, e.target);
  }, { passive: true });
  box.addEventListener('touchmove', (e) => {
    if (QG.g && move(e.touches[0].clientX, e.touches[0].clientY) && e.cancelable) e.preventDefault();
  }, { passive: false });
  box.addEventListener('touchend', () => end());
  box.addEventListener('touchcancel', () => end(true));
  // A mouse does the same: drag sideways, or hold the button down to pick a song up.
  box.addEventListener('mousedown', (e) => {
    if (e.button !== 0 || Date.now() - QG.touchAt < 800 || !start(e.clientX, e.clientY, e.target)) return;
    const mm = (ev) => { if (move(ev.clientX, ev.clientY)) ev.preventDefault(); };
    const mu = () => { window.removeEventListener('mousemove', mm); window.removeEventListener('mouseup', mu); end(); };
    window.addEventListener('mousemove', mm);
    window.addEventListener('mouseup', mu);
  });
  // No phone menu on a long press, and no click (playing the song) after a swipe or a move.
  box.addEventListener('contextmenu', (e) => { if (e.target.closest('.np-qsec > .np-qrow.q')) e.preventDefault(); });
  box.addEventListener('click', (e) => { if (Date.now() < QG.quiet) { e.stopPropagation(); e.preventDefault(); } }, true);
}
// The section below the full-screen player (pull the player up): tabs for the songs played before,
// the queue, the lyrics and related songs, in the Customize page's order (Up next always; the others
// unless hidden there). The lyrics box is filled by lyrPaint().
function npLowerHtml() {
  const ids = CUSTOM.np.filter((x) => NP_PAGES.includes(x.id) && (x.at !== 'off' || x.id === 'queue' || x.id === NP.tab)).map((x) => x.id);
  const tab = (id) => `<button class="np-qtab ${NP.tab === id ? 'on' : ''}" data-tab="${id}">${NP_ITEMS[id].tab}</button>`;
  const body = NP.tab === 'related' ? npRelatedHtml() : NP.tab === 'history' ? npHistoryHtml()
    : NP.tab === 'lyrics' ? '<div class="lyr-page" id="npLyrPage"></div>' : npQueueHtml();
  return `
    <div class="np-qhead">
      <div class="np-qtitle"><div class="np-qtabs">${ids.map(tab).join('')}</div></div>
      <button class="ctl" data-act="up" title="Back to now playing (Esc)" aria-label="Back to now playing">${ic('up')}</button>
    </div>
    <div class="np-qlist">${body}</div>`;
}
/* ---------- play history ----------
   The songs played lately on this device, newest first (the History tab below the full-screen
   player). A song counts once it starts playing; the same song again straight after (repeat one)
   only moves its time. Kept for the Plex server they came from, since their links only work there. */
const HIST_MAX = 100;
const HIST = { server: '', list: [], lastId: 0 }; // list: [{ t: song, at: seconds }]
try {
  const h = JSON.parse(localStorage.getItem('mh-history') || 'null');
  if (h && Array.isArray(h.list)) { HIST.server = String(h.server || ''); HIST.list = h.list.filter((x) => x?.t && x.at); }
} catch { /* starts empty */ }
function histSave() {
  try { localStorage.setItem('mh-history', JSON.stringify({ server: HIST.server, list: HIST.list })); } catch { /* kept for this session */ }
}
// The songs that still play: from this server, with links made after the last Plex sign-in.
// Songs played while the server had the address it's since moved from: move them over.
function histFollowServer() {
  const plex = S.settings?.plex || {};
  if (!HIST.server || HIST.server !== plex.server_url_before || !plex.server_url) return;
  HIST.list = HIST.list.map((x) => ({ ...x, t: plexRebase(x.t, HIST.server, plex.server_url) }));
  HIST.server = plex.server_url;
  histSave();
}
function histEntries() {
  const plex = S.settings?.plex || {};
  histFollowServer();
  if (HIST.server !== (plex.server_url || '')) return [];
  const token = plex.server_token || plex.token;
  return HIST.list.filter((x) => !token || `${x.t.stream_url || ''} ${x.t.transcode_url || ''}`.includes(token));
}
// The song playing now has started: note it (once per play).
function histNote() {
  const t = curTrack();
  if (!t || P.idle || P.curId === HIST.lastId) return;
  HIST.lastId = P.curId;
  const server = S.settings?.plex?.server_url || '';
  histFollowServer();
  if (HIST.server !== server) { HIST.server = server; HIST.list = []; }
  const at = Math.floor(Date.now() / 1000);
  const { dj, ...song } = t;
  if (HIST.list[0] && HIST.list[0].t.key === t.key && t.key) HIST.list[0].at = at;
  else HIST.list.unshift({ t: song, at });
  if (HIST.list.length > HIST_MAX) HIST.list.length = HIST_MAX;
  histSave();
  if (S.route === 'home' && !S.modal) { hsRedraw('played'); hsRedraw('again'); }
  if (NP.open && NP.tab === 'history') { const q = $('#npQ'); if (q) q.innerHTML = npLowerHtml(); }
}
function npHistoryHtml() {
  // The newest entry is the song playing now, once it's been noted.
  const list = histEntries().filter((x, i) => !(i === 0 && HIST.lastId === P.curId && x.t.key === curTrack()?.key));
  if (!list.length) return '<p class="np-qnote">Songs you play show here, newest first.</p>';
  NP.hist = list.map((x) => x.t);
  return `<p class="np-qnote">${plural(list.length, 'song')} played before this one. Tap one to play it now, or + to play it next.</p>
    ${list.map((x, i) => `<div class="np-qrow qp" data-hist="${i}" title="Play this now">
      <span class="qa">${x.t.art_url ? `<img src="${esc(x.t.art_url)}" alt="" loading="lazy" decoding="async">` : ic('tracks')}</span>
      ${npSongText(x.t)}
      <span class="qd" title="${esc(new Date(x.at * 1000).toLocaleString())}">${fmtAgo(x.at)}</span>
      <button class="qx" data-histnext="${i}" title="Play next" aria-label="Play next">${ic('plus')}</button></div>`).join('')}
    <button class="np-qclear" data-histclear>Clear history</button>`;
}
function npShowTab(tab) {
  NP.tab = tab;
  try { localStorage.setItem('mh-np-tab', tab); } catch { /* this session only */ }
  const q = $('#npQ');
  if (q) q.innerHTML = npLowerHtml();
  if (tab === 'lyrics') lyrPaint();
  npShowQueue(true);
}
// Songs that sound like the current one (Plex's sonic analysis), loaded the first time they're shown.
function npRelatedHtml() {
  const t = curTrack();
  const R = NP.related;
  if (!t) return '';
  if (R.key !== t.key) {
    npLoadRelated(t);
    return '<p class="np-qnote">Finding songs that sound like this one…</p>';
  }
  if (R.error) return `<p class="np-qnote">${esc(R.error)}</p>`;
  if (!R.items.length) return '<p class="np-qnote">Plex didn\'t find songs that sound like this one. Its sonic analysis may not have reached this song yet.</p>';
  return `<p class="np-qnote">${plural(R.items.length, 'song')} that sound like "${esc(t.title)}". Click one to play it now, or + to play it next.</p>
    ${R.items.map((q, i) => `<div class="np-qrow qp" data-rel="${i}" title="Play this now">
      <span class="qa">${q.art_url ? `<img src="${esc(q.art_url)}" alt="" loading="lazy" decoding="async">` : ic('tracks')}</span>
      ${npSongText(q)}
      <span class="qd">${fmtDur(q.duration)}</span>
      <button class="qx" data-relnext="${i}" title="Play next" aria-label="Play next">${ic('plus')}</button></div>`).join('')}`;
}
async function npLoadRelated(t) {
  if (NP.related.loading === t.key) return;
  NP.related.loading = t.key;
  try {
    const items = await call('plex_related', { key: t.key }, { quiet: true });
    NP.related = { key: t.key, items: items.filter((x) => x.stream_url || x.transcode_url), error: '', loading: '' };
  } catch (e) {
    NP.related = { key: t.key, items: [], error: `Couldn't get related songs from Plex: ${e}`, loading: '' };
  }
  const q = $('#npQ');
  if (q && NP.open && NP.tab === 'related' && curTrack() === t) q.innerHTML = npLowerHtml();
}
// "Add to playlist" at the bottom of the player (and an album page's songs): the Plex playlists to
// add the song (the current one) to.
async function npAddToPlaylist(anchor, t = curTrack()) {
  if (!t) return;
  if (!S.plexPlaylists) await loadPlaylists();
  const lists = (S.plexPlaylists || []).filter((p) => !p.smart);
  const r = anchor.getBoundingClientRect();
  contextMenu(r.left, r.bottom + 6, [ // below the button (or as high as fits, for a tab at the bottom)
    { icon: 'plus', label: 'New playlist…', run: () => npNewPlaylist(t) },
    ...(lists.length ? ['-'] : []),
    ...lists.map((p) => ({
      icon: 'playlist',
      label: p.title,
      run: async () => {
        try { await call('plex_playlist_add', { key: p.key, trackKey: t.key }); } catch { return; }
        toast(`Added "${t.title}" to ${p.title}.`, 'ok');
        loadPlaylists().then(renderNav).catch(() => {});
      },
    })),
  ]);
}
function npNewPlaylist(t) {
  const m = modal('New playlist', `<p class="muted" style="margin-top:0">A new Plex playlist starting with "${esc(t.title)}".</p><input type="text" id="npNewPl" placeholder="Playlist name" style="width:100%">`,
    '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="npNewGo">Create playlist</button>');
  const input = $('#npNewPl', m);
  input.focus();
  const create = async () => {
    const title = input.value.trim();
    if (!title) { input.focus(); return; }
    try { await call('plex_playlist_new', { title, trackKey: t.key }); } catch { return; }
    closeModal();
    toast(`Made the playlist "${title}" with "${t.title}" in it.`, 'ok');
    loadPlaylists().then(renderNav).catch(() => {});
  };
  $('#npNewGo', m).onclick = create;
  input.onkeydown = (e) => { if (e.key === 'Enter') create(); };
}
// The progress bar: a thick line whose played part swells into a soft hill that moves with the song.
// The bass lifts the middle of the hill, so it swells on the beat, and the higher sounds move its
// sides. Paused (or when the audio can't be read) it settles into a still, gentle hill. The hidden #npFill keeps the position (updateProgress and dragging set
// its width); this draws it.
const BAR_BANDS = 8;
const BAR_REST = [0.62, 0.62, 0.16, 0.16, 0.16, 0.16, 0.06, 0.06]; // a plain bell
// How high each part of the hill wants to be right now (0..1), bass first.
function npBarTargets(now, moving) {
  const out = NP.barTarget || (NP.barTarget = new Float32Array(BAR_BANDS));
  if (!moving || !vizSample(now)) {
    // Nothing to follow: the resting hill, breathing slowly while the song plays.
    for (let i = 0; i < BAR_BANDS; i++) out[i] = BAR_REST[i] * (moving ? 1 + 0.2 * Math.sin(now / 800 + i * 0.9) : 1);
    return out;
  }
  const e = barEdges();
  const f = VIZ.freq;
  let top = 0;
  for (let i = 0; i < BAR_BANDS; i++) {
    let sum = 0;
    for (let b = e[i]; b < e[i + 1]; b++) sum += f[b];
    const v = Math.pow(sum / Math.max(1, e[i + 1] - e[i]) / 255, 2.5) * (1 + 0.35 * i); // lift the quieter highs
    out[i] = v;
    top = Math.max(top, v);
  }
  // Level it to the song, so quiet songs move as much as loud ones.
  NP.barPeak = Math.max(0.12, top, (NP.barPeak || 0) * 0.998);
  for (let i = 0; i < BAR_BANDS; i++) out[i] = Math.min(1, out[i] / NP.barPeak);
  return out;
}
// The analyser bins for each part of the hill: log-spaced from 40 Hz to 10 kHz.
function barEdges() {
  const key = `${VIZ.ctx.sampleRate}/${VIZ.analyser.fftSize}`;
  if (VIZ.barEdgesFor !== key) {
    const nyq = VIZ.ctx.sampleRate / 2;
    const bins = VIZ.analyser.frequencyBinCount;
    VIZ.barEdges = Array.from({ length: BAR_BANDS + 1 }, (_, i) => Math.max(1, Math.min(bins - 1, Math.round(((40 * Math.pow(10000 / 40, i / BAR_BANDS)) / nyq) * bins))));
    VIZ.barEdgesFor = key;
  }
  return VIZ.barEdges;
}
function npDrawBar(now) {
  NP.barRaf = requestAnimationFrame(npDrawBar);
  // Opening or being dragged: the sheet's frames first (the bar is drawn once, then holds still).
  if (NP.barKey && $('#np')?.classList.contains('sheet-on')) { NP.barLast = now; return; }
  if (LYR.on || NP.tab === 'lyrics') lyrTick();
  const dt = Math.min(100, Math.max(0, now - (NP.barLast || now)));
  NP.barLast = now;
  const cv = $('#npBar');
  const fill = $('#npFill');
  if (!cv || !fill) return;
  const dpr = Math.min(2, window.devicePixelRatio || 1);
  const W = Math.round(cv.clientWidth * dpr);
  const H = Math.round(cv.clientHeight * dpr);
  if (!W || !H) return;
  const frac = Math.min(1, Math.max(0, (parseFloat(fill.style.width) || 0) / 100));
  const moving = !P.audio.paused;
  // Move the hill towards its target: up quickly on a beat, down smoothly after it.
  const target = npBarTargets(now, moving);
  const lv = NP.barLv || (NP.barLv = Float32Array.from(BAR_REST));
  const rise = 1 - Math.pow(1 - 0.5, dt / 16.7);
  const fall = 1 - Math.pow(1 - 0.1, dt / 16.7);
  let settling = false;
  for (let i = 0; i < BAR_BANDS; i++) {
    lv[i] += (target[i] - lv[i]) * (target[i] > lv[i] ? rise : fall);
    if (Math.abs(target[i] - lv[i]) > 0.002) settling = true;
  }
  if (moving) NP.barPhase = (NP.barPhase || 0) + dt; // the hill drifts slowly while the song plays
  const key = `${W}x${H}:${frac.toFixed(4)}`;
  if (!moving && !settling && key === NP.barKey) return; // nothing changed: don't redraw
  NP.barKey = key;
  if (cv.width !== W || cv.height !== H) { cv.width = W; cv.height = H; }
  const g = cv.getContext('2d');
  g.clearRect(0, 0, W, H);
  const np = $('#np');
  const hue = np?.style.getPropertyValue('--np-h') || '240';
  const sv = parseFloat(np?.style.getPropertyValue('--np-s'));
  const sat = Math.min(30, Number.isFinite(sv) ? sv : 30); // grey with a black background
  const pad = 14 * dpr; // the canvas reaches past the ends of the bar (see the CSS)
  const x0 = pad;
  const x1 = W - pad;
  const xp = x0 + (x1 - x0) * frac;
  const th = Math.max(6 * dpr, Math.min(12 * dpr, H * 0.2)); // line thickness
  const y0 = H - th / 2 - 3 * dpr; // the line's centre
  const room = y0 - th / 2 - 2 * dpr; // how high the hill may rise
  // The rest of the song: a faint line.
  g.lineCap = 'round';
  g.lineWidth = th;
  g.strokeStyle = 'rgba(255, 255, 255, 0.28)';
  g.beginPath();
  g.moveTo(x0, y0);
  g.lineTo(x1, y0);
  g.stroke();
  if (xp <= x0) return;
  // The part already played, with its hill.
  const played = `hsl(${hue}, ${sat}%, 90%)`;
  g.strokeStyle = played;
  g.beginPath();
  g.moveTo(x0, y0);
  g.lineTo(xp, y0);
  g.stroke();
  const amp = room * Math.min(1, (xp - x0) / (90 * dpr));
  const centre = 0.5 + 0.08 * Math.sin((NP.barPhase || 0) / 2300);
  const smooth = (a, b, v) => { const t = Math.min(1, Math.max(0, (v - a) / (b - a))); return t * t * (3 - 2 * t); };
  // Soft bumps added together: the bass in the middle, the mids on its shoulders, the treble further out.
  const bumps = [
    [0, 0.17, 1.0, (lv[0] + lv[1]) / 2],
    [-0.2, 0.11, 0.7, (lv[2] + lv[3]) / 2],
    [0.2, 0.11, 0.7, (lv[4] + lv[5]) / 2],
    [-0.37, 0.08, 0.5, lv[6]],
    [0.37, 0.08, 0.5, lv[7]],
  ];
  const soft = 1 - Math.exp(-1.5); // a soft limit, so loud moments round off instead of flattening
  g.fillStyle = played;
  g.beginPath();
  g.moveTo(x0, y0);
  const steps = Math.max(8, Math.round((xp - x0) / (3 * dpr)));
  for (let s = 0; s <= steps; s++) {
    const u = s / steps;
    let sum = 0;
    for (const [off, width, weight, level] of bumps) sum += weight * level * Math.exp(-((u - centre - off) ** 2) / (2 * width * width));
    const h = Math.min(1, (1 - Math.exp(-1.5 * sum)) / soft) * smooth(0, 0.1, u) * smooth(1, 0.9, u);
    g.lineTo(x0 + (xp - x0) * u, y0 - th / 2 - amp * h);
  }
  g.lineTo(xp, y0);
  g.closePath();
  g.fill();
}
// A song in the lists below the full-screen player (Up next, History, Related): its title, then the
// artist with the song's rating after it.
function npSongText(q) {
  return `<span class="qt"><b>${q.dj ? `<em class="djtag" title="Picked by the Guest DJ (${esc(djName(q.dj))})">DJ</em>` : ''}${esc(q.title)}</b><span class="qs"><span class="qar">${esc(q.artist || '')}</span>${starsOn() ? starsHtml(q.key, ratingOf(q), true) : ''}</span></span>`;
}
// The queue below the full-screen player: the current track, then what plays after it. Each song:
// its title, then the artist with its rating, and its length. Swiped sideways it comes out of the
// queue; pressed and held it can be moved (npQueueGestures).
function npQueueHtml() {
  const row = (i) => {
    const q = P.queue[i];
    const cur = i === P.idx;
    return `<div class="np-qrow q ${cur ? 'current' : ''}" data-qi="${i}" title="${cur ? 'Playing now' : 'Play this'}">
      <span class="qa">${q.art_url ? `<img src="${esc(q.art_url)}" alt="" loading="lazy" decoding="async" draggable="false">` : ic('tracks')}</span>
      ${npSongText(q)}
      <span class="qd">${fmtDur(q.duration)}</span></div>`;
  };
  // Play order after the current track: with shuffle on, the shuffle order. (Casting, the other
  // player shuffles, so then it's just the rest of the queue.)
  const next = [];
  const wrap = [];
  const ours = P.shuffle && !CAST.on && P.queue.length > 1;
  if (ours) next.push(...shuffleUpcoming());
  else if (P.shuffle) P.queue.forEach((_, i) => { if (i !== P.idx) next.push(i); });
  else {
    for (let i = P.idx + 1; i < P.queue.length; i++) next.push(i);
    if (P.repeat === 'all') for (let i = 0; i < P.idx; i++) wrap.push(i);
  }
  const total = next.length + wrap.length;
  const secs = [...next, ...wrap].reduce((n, i) => n + (P.queue[i].duration || 0), 0);
  const LIMIT = 300; // long playlists: enough to see what's coming without building thousands of rows
  const shownNext = next.slice(0, LIMIT);
  const shownWrap = wrap.slice(0, Math.max(0, LIMIT - shownNext.length));
  const note = P.repeat === 'one' ? 'Repeat one is on, so this track plays again.'
    : ours && total ? 'Shuffle is on: they play in this order.' : P.shuffle && total ? 'Shuffle is on, so these play in random order.' : '';
  // How to take songs out and move them, until it's been done once.
  let hint = false;
  try { hint = total > 0 && !localStorage.getItem('mh-qhint'); } catch { /* no hint */ }
  return `
      <p class="np-qnote">${total ? `${plural(total, 'track')} after this one • ${fmtLong(secs)}` : 'Nothing queued after this track'}</p>
      ${hint ? `<p class="np-qnote">${CAST.on ? 'Swipe a song sideways to take it out.' : 'Swipe a song sideways to take it out, or press and hold one to move it.'}</p>` : ''}
      <div class="np-qlabel">Now playing</div>${row(P.idx)}
      ${note ? `<p class="np-qnote">${note}</p>` : ''}
      ${shownNext.length ? `<div class="np-qlabel">Next</div><div class="np-qsec" data-sec="next">${shownNext.map(row).join('')}</div>` : ''}
      ${shownWrap.length ? `<div class="np-qlabel">Then from the start</div><div class="np-qsec" data-sec="wrap">${shownWrap.map(row).join('')}</div>` : ''}
      ${total > LIMIT ? `<div class="np-qmore">and ${plural(total - LIMIT, 'more track')}</div>` : ''}`;
}
/* Touch screens: drag the full-screen player down and its sheet collapses toward the player bar
   under the finger, its top edge following it (sheetPaint), back up too; let go far enough down (or
   with a flick) and it goes on into the bar, otherwise it springs back open. Not when what's under
   the finger can scroll back up first (the queue below, lyrics scrolled down), nor on the seek bar,
   the volume or the tabs (which scroll sideways). A swipe sideways on the cover's place picks the
   next visualizer (to the left) or the one before (to the right). */
function npSwipe(el) {
  let g = null; // the drag: start point, how far down, recent [time, distance] for the speed
  const scrolled = (n) => { for (; n && n !== el; n = n.parentElement) if (n.scrollTop > 2) return true; return false; };
  el.addEventListener('touchstart', (e) => {
    g = null;
    const p = e.touches[0];
    if (e.touches.length !== 1 || e.target.closest('.seek, input, .np-tabs')) return;
    g = { x0: p.clientX, y0: p.clientY, dx: 0, dy: 0, on: false, side: false, track: [], down: !scrolled(e.target), cover: npOnCover({ target: e.target, clientX: p.clientX, clientY: p.clientY }) };
  }, { passive: true });
  el.addEventListener('touchmove', (e) => {
    if (!g) return;
    const p = e.touches[0];
    const dx = p.clientX - g.x0;
    const dy = p.clientY - g.y0;
    g.dx = dx;
    if (g.side) return;
    if (!g.on) {
      // Not sure of the direction yet: hold back the page's own pull-down, let anything else be.
      if (Math.abs(dx) < 10 && Math.abs(dy) < 10) { if (dy > 0 && g.down && e.cancelable) e.preventDefault(); return; }
      if (Math.abs(dx) > Math.abs(dy)) { if (g.cover) g.side = true; else g = null; return; }
      if (dy <= 0 || !g.down) { g = null; return; }
      g.geo = sheetGeom();
      if (!g.geo) { g = null; return; } // no animations: ⌄ or Back closes it
      g.on = true;
      g.y0 = p.clientY; // follows from here, without a jump
      sheetHold(el);
    }
    if (e.cancelable) e.preventDefault();
    g.dy = Math.max(0, p.clientY - g.y0);
    g.track.push([e.timeStamp, g.dy]);
    if (g.track.length > 5) g.track.shift();
    sheetFollow(el, g.geo, g.dy / g.geo.r.top);
  }, { passive: false });
  const end = () => {
    const d = g;
    g = null;
    if (d?.side && Math.abs(d.dx) > 50) { vizStep(d.dx < 0 ? 1 : -1); return; }
    if (!d?.on) return;
    const [t1, y1] = d.track[0] || [0, 0];
    const [t2, y2] = d.track[d.track.length - 1] || [0, 0];
    const speed = t2 > t1 ? (y2 - y1) / (t2 - t1) : 0; // px per ms, downwards
    const p = sheetAt(el);
    // Far enough down (and not heading back up), or flicked down: on into the bar. Else back open.
    if ((p > 0.3 && speed > -0.2) || (speed > 0.45 && d.dy > 40)) { if ($('#np') === el) closeNowPlaying(p); return; }
    sheetSettle(el, d.geo, p, 0).then((done) => { if (done) sheetClear(el); });
  };
  el.addEventListener('touchend', end);
  el.addEventListener('touchcancel', end);
}
// Hide the pointer while the mouse rests, so it doesn't sit on the artwork.
function npWake() {
  const el = $('#np');
  if (!el) return;
  el.classList.remove('idle');
  clearTimeout(NP.idleTimer);
  NP.idleTimer = setTimeout(() => el.classList.add('idle'), 3000);
}
function upNext() {
  if (P.repeat === 'one') return null;
  if (P.shuffle) {
    if (CAST.on) return null; // the other player shuffles: the next track isn't known here
    const u = upcoming(false);
    return u ? P.queue[u.idx] : null;
  }
  return P.queue[P.idx + 1] || (P.repeat === 'all' && P.queue.length > 1 ? P.queue[0] : null);
}
// The full-screen cover, sharpest source on top: the original art from the file on the NAS (when
// the track is in the library), then Plex's full-size cover, then the 300px one that's already
// loaded, so something shows straight away and sharpens as the bigger images arrive.
const NP_ART = new Map(); // library file path -> data URL of its best cover ('' = none), this session
function npPaintArt(artEl, t) {
  const paint = (el, local) => {
    const urls = [local, t.art_hd_url, t.art_url].filter(Boolean);
    el.style.backgroundImage = urls.map((u) => `url(${JSON.stringify(u)})`).join(', ');
    if (urls.length) el.querySelector(':scope > svg.i')?.remove(); // the no-cover icon (lyrics stay)
  };
  paint(artEl, NP_ART.get(t.local_path));
  if (!t.in_library || !t.local_path || NP_ART.has(t.local_path)) return;
  NP_ART.set(t.local_path, ''); // asked for; filled in when it arrives
  invoke('track_art_hd', { path: t.local_path })
    .then((u) => {
      if (!u) return;
      NP_ART.set(t.local_path, u);
      if (NP_ART.size > 40) NP_ART.delete(NP_ART.keys().next().value); // keep memory in check
      const a = $('#np .np-art'); // the view may have been redrawn while this loaded
      if (a && curTrack() === t) paint(a, u);
    })
    .catch(() => {});
}
// The address to use when the cover's pixels are read. The player bar shows the same cover as a plain
// image first, and Plex only sends its CORS header when asked (with no "Vary"), so the browser's
// cached copy has none and a read of the same address fails. A slightly different address (Plex
// ignores the extra parameter) gets its own copy with the header.
const corsUrl = (u) => (/^https?:/i.test(u || '') ? `${u}${u.includes('?') ? '&' : '?'}cors=1` : u);
/* Background colour of the full-screen view: the colour the cover fades into, and the Up next list
   below. A colour is [hue, saturation %, shade]; styles.css makes its shades from it, and `shade`
   scales how light they are (1 as taken from a cover, 0 black). The Customize page picks it for
   every album (CUSTOM.npColor); Background colour in the player's ⋮ menu picks it for one album (NP_PICK).
   Taken from a cover: the lower part of it (where it fades into the background), kept dark and not
   too saturated so white text stays readable. */
const NP_TINT = new Map(); // cover url -> { auto: [h, s], more: [[h, s]...] } (more: the cover's other colours)
const NP_NEUTRAL = [240, 6, 1];
const NP_BLACK = [0, 0, 0];
// Colours picked for single albums, by album (npAlbumKey): 'black' or '#rrggbb'.
const NP_PICK = new Map();
try {
  const saved = JSON.parse(localStorage.getItem('mh-np-colors') || '{}') || {};
  for (const [k, v] of Object.entries(saved)) if (v === 'black' || /^#[0-9a-f]{6}$/i.test(v)) NP_PICK.set(k, v.toLowerCase());
} catch { /* none */ }
function npPickSave() {
  try { localStorage.setItem('mh-np-colors', JSON.stringify(Object.fromEntries(NP_PICK))); } catch { /* kept for this session */ }
}
// Plex's album (every song played comes from Plex), else its title and artist.
const npAlbumKey = (t) => (t.album_key ? `k:${t.album_key}` : `a:${(t.artist || '').toLowerCase()}|${(t.album || '').toLowerCase()}`);
// A picked colour as the player uses it: very light colours are darkened so white text stays readable.
function npFromHex(hex) {
  if (hex === 'black') return NP_BLACK;
  const [h, s, l] = hexHsl(hex);
  return [h, s, Math.min(l, 36) / 26];
}
// #rrggbb of the background a colour gives (the swatches, and what a swatch saves).
function npHex([h, s, k = 1]) {
  const L = Math.min(1, (26 * k) / 100), S = s / 100;
  const f = (n) => { const a = (n + h / 30) % 12; return Math.round(255 * (L - S * Math.min(L, 1 - L) * Math.max(-1, Math.min(a - 3, 9 - a, 1)))); };
  return `#${[f(0), f(8), f(4)].map((v) => v.toString(16).padStart(2, '0')).join('')}`;
}
function npSetTint([h, s, k = 1]) {
  const el = $('#np');
  if (!el) return;
  el.style.setProperty('--np-h', String(h));
  el.style.setProperty('--np-s', `${s}%`);
  el.style.setProperty('--np-k', String(Math.round(k * 1000) / 1000));
  el.classList.toggle('np-dark', k < 0.4); // nearly black: the buttons' dark shade wouldn't show
}
// The colour every album gets (Customize page), for a song whose cover's colours are `found`.
function npDefaultTint(found) {
  if (CUSTOM.npColor === 'black') return NP_BLACK;
  if (CUSTOM.npColor === 'plain') return [240, 4, 1];
  if (CUSTOM.npColor === 'accent') { const [h, s] = hexHsl(CUSTOM.accent); return [h, Math.min(60, s), 1]; }
  return found ? [...found.auto, 1] : NP_NEUTRAL;
}
// The cover's colours: the one the cover fades into (auto) and up to five others, most used first.
function npCoverColors(img) {
  const c = document.createElement('canvas');
  c.width = c.height = 32;
  const g = c.getContext('2d', { willReadFrequently: true });
  g.drawImage(img, 0, 0, 32, 32);
  // The lower half: an average, leaning towards coloured pixels so a little colour isn't lost in grey.
  const low = g.getImageData(0, 16, 32, 16).data;
  let r = 0, gr = 0, b = 0, w = 0;
  for (let i = 0; i < low.length; i += 4) {
    const wt = 0.25 + rgbToHsl(low[i], low[i + 1], low[i + 2])[1];
    r += low[i] * wt; gr += low[i + 1] * wt; b += low[i + 2] * wt; w += wt;
  }
  const [ah, as] = rgbToHsl(r / w, gr / w, b / w);
  const auto = [Math.round(ah), Math.round(Math.min(0.6, as) * 100)];
  // The whole cover, in 24 bands of hue: each band's average colour, weighted by how vivid its pixels are.
  const all = g.getImageData(0, 0, 32, 32).data;
  const bands = Array.from({ length: 24 }, () => ({ r: 0, g: 0, b: 0, w: 0 }));
  let total = 0;
  for (let i = 0; i < all.length; i += 4) {
    const [h, s, l] = rgbToHsl(all[i], all[i + 1], all[i + 2]);
    if (s < 0.12 || l < 0.08 || l > 0.92) continue;
    const wt = s * (1 - Math.abs(l - 0.5));
    const x = bands[Math.floor(h / 15) % 24];
    x.r += all[i] * wt; x.g += all[i + 1] * wt; x.b += all[i + 2] * wt; x.w += wt;
    total += wt;
  }
  const gap = (p, q) => { const x = Math.abs(p - q) % 360; return Math.min(x, 360 - x); };
  const more = [];
  for (const x of bands.filter((y) => y.w > total * 0.03).sort((p, q) => q.w - p.w)) {
    const [h, s] = rgbToHsl(x.r / x.w, x.g / x.w, x.b / x.w);
    const hs = [Math.round(h), Math.round(Math.min(0.75, Math.max(0.2, s)) * 100)];
    if (more.length < 5 && ![auto, ...more].some((y) => gap(y[0], hs[0]) < 20 && Math.abs(y[1] - hs[1]) < 25)) more.push(hs);
  }
  return { auto, more };
}
// The cover's colours (null until known), read once per cover; `then` runs when they're found.
function npFound(url, then) {
  if (!url) return null;
  if (NP_TINT.has(url)) return NP_TINT.get(url);
  const img = new Image();
  img.crossOrigin = 'anonymous'; // Plex allows it, so the pixels can be read
  img.onload = () => {
    let found = { auto: NP_NEUTRAL.slice(0, 2), more: [], failed: true };
    try { found = npCoverColors(img); } catch { /* keep the neutral colour (the pixels couldn't be read) */ }
    NP_TINT.set(url, found);
    if (NP_TINT.size > 300) NP_TINT.delete(NP_TINT.keys().next().value);
    then(found);
  };
  img.onerror = () => then(null);
  img.src = corsUrl(url);
  return null;
}
function npTint(t) {
  glassTint(); // (the album may just have been given its own colour)
  const pick = NP_PICK.get(npAlbumKey(t));
  if (pick) { npSetTint(npFromHex(pick)); return; }
  if (CUSTOM.npColor !== 'cover' || !t.art_url) { npSetTint(npDefaultTint(null)); return; }
  const found = npFound(t.art_url, (f) => { if (curTrack()?.art_url === t.art_url && !NP_PICK.has(npAlbumKey(t))) npSetTint(npDefaultTint(f)); });
  if (found) npSetTint(npDefaultTint(found));
}
/* Bars in the song's colours (Customize › Navigation › Bar colour): the player bar, or every bar (top
   bar, menu, player bar and bottom bar), takes a colour from the cover of the song playing (the
   album's own colour, if it was given one in the full-screen player), and changes with the songs,
   gently. Glass is tinted with it; solid bars take a dark shade of it. The colour the cover fades
   into in the full-screen player, or, when that's nearly grey, the cover's main colour. Until a new
   cover's colours are read the bars keep the last one; with nothing playing they're plain. */
const GLASS = { key: '' };
function glassTint() {
  const r = document.documentElement;
  const t = curTrack();
  const off = () => { r.classList.remove('tint-dock', 'tint-all'); GLASS.key = ''; };
  if (CUSTOM.glassTint === 'off' || !t) { off(); return; }
  if (GLASS.key) r.classList.toggle('tint-all', CUSTOM.glassTint === 'all'); // (the setting changed: which bars)
  const put = ([h, s]) => {
    const key = `${Math.round(h)},${Math.round(s)}`;
    if (key === GLASS.key) return;
    // From one song's colour to the next: eased (not when the glass first takes a colour).
    if (GLASS.key) {
      r.classList.add('glass-shift');
      clearTimeout(GLASS.timer);
      GLASS.timer = setTimeout(() => r.classList.remove('glass-shift'), 900);
    }
    GLASS.key = key;
    r.style.setProperty('--gl-h', String(Math.round(h)));
    r.style.setProperty('--gl-s', `${Math.round(Math.min(s, 62))}%`);
    r.classList.add('tint-dock');
    r.classList.toggle('tint-all', CUSTOM.glassTint === 'all');
  };
  const pick = NP_PICK.get(npAlbumKey(t));
  if (pick && pick !== 'black') { put(hexHsl(pick)); return; }
  if (pick === 'black' || !t.art_url) { off(); return; }
  const use = (f) => {
    if (!f || f.failed) { off(); return; }
    put(f.auto[1] < 16 && f.more[0] ? f.more[0] : f.auto);
  };
  const found = npFound(t.art_url, (f) => { if (curTrack()?.art_url === t.art_url && CUSTOM.glassTint !== 'off') use(f); });
  if (found) use(found);
}
/* The palette button: the background colour for the album playing. A tap on a colour shows it straight
   away (the panel leaves the player in view), and it's kept for every song of the album. */
function npColorPanel() {
  const t = curTrack();
  if (!t) return;
  const key = npAlbumKey(t);
  const DEF_NAMES = { cover: 'from the cover', accent: 'your accent colour', plain: 'plain grey', black: 'black' };
  let failed = false; // the cover's colours couldn't be read
  const draw = () => {
    const found = t.art_url ? NP_TINT.get(t.art_url) : null;
    const pick = NP_PICK.get(key) || '';
    const def = npDefaultTint(found);
    // The cover's colours (the one it fades into is Auto's already, when Auto is from the cover).
    const cover = found && !found.failed ? [...(CUSTOM.npColor === 'cover' ? [] : [found.auto]), ...found.more].map((hs) => npHex([...hs, 1])) : [];
    const sw = (val, bg, label, extra = '', inner = '') => `<button class="vc-sw ${extra} ${pick === val ? 'on' : ''}" data-pick="${val}" style="background:${bg}" title="${esc(label)}" aria-label="${esc(label)}" aria-pressed="${pick === val}">${inner}</button>`;
    const custom = pick && pick !== 'black' && !cover.includes(pick);
    const now = !pick ? `This album: the usual colour (${DEF_NAMES[CUSTOM.npColor]}).` : pick === 'black' ? 'This album: black.' : custom ? 'This album: your own colour.' : 'This album: a colour from its cover.';
    const reading = !t.art_url ? '' : failed || found?.failed ? ' Couldn\'t read the colours of this cover.' : found ? '' : ' Reading the colours of the cover…';
    return `
      <p class="muted np-col-album">${esc(t.album || t.title)}${t.artist ? ` • ${esc(t.artist)}` : ''}</p>
      <div class="vc-swatches np-col-sw">
        ${sw('', npHex(def), `The usual colour (${DEF_NAMES[CUSTOM.npColor]})`, 'auto', 'Auto')}
        ${cover.map((c) => sw(c, c, 'A colour from the cover')).join('')}
        ${sw('black', '#000', 'Black')}
      </div>
      <label class="vc-any">Any colour <input type="color" id="npColAny" value="${pick === 'black' ? '#000000' : pick || npHex(def)}">${custom ? '<span class="pill blue">In use</span>' : ''}</label>
      <p class="hint np-col-now">${now}${reading}</p>
      <div class="np-col-every"><span class="k">Usual colour, for every album</span>
        <div class="seg" role="group">${[['cover', 'Cover'], ['accent', 'Accent'], ['plain', 'Plain'], ['black', 'Black']].map(([v, l]) => `<button class="${CUSTOM.npColor === v ? 'on' : ''}" data-every="${v}" aria-pressed="${CUSTOM.npColor === v}">${l}</button>`).join('')}</div>
        <p class="hint">Albums given their own colour above keep it.</p></div>`;
  };
  const m = modal('Background colour', draw(), '<button class="btn primary" data-close>Done</button>');
  m.classList.add('np-colpanel');
  m.dataset.album = key; // another album starts playing: the panel moves to it (renderNowPlaying)
  S.modal[0].classList.add('clear'); // no dark scrim: the colour shows on the player behind
  const body = $('.modal-body', m);
  // Shown on the player only while it's still this album playing.
  const here = () => { const c = curTrack(); return c && npAlbumKey(c) === key ? c : null; };
  const bind = () => {
    const any = $('#npColAny', body);
    any.oninput = () => { if (here()) npSetTint(npFromHex(any.value.toLowerCase())); }; // shows while it's dragged
    any.onchange = () => choose(any.value.toLowerCase());
  };
  const redraw = () => { if (S.modal?.[1] === m) { body.innerHTML = draw(); bind(); } };
  const choose = (val) => {
    if (val) NP_PICK.set(key, val); else NP_PICK.delete(key);
    npPickSave();
    const c = here();
    if (c) npTint(c);
    redraw();
    if (S.route === 'customize') drawCustomize();
  };
  body.onclick = (e) => {
    const b = e.target.closest('[data-pick]');
    if (b) { choose(b.dataset.pick); return; }
    const ev = e.target.closest('[data-every]');
    if (ev) {
      CUSTOM.npColor = ev.dataset.every;
      saveCustom();
      if (curTrack()) npTint(curTrack());
      redraw();
      if (S.route === 'customize') drawCustomize();
    }
  };
  bind();
  // The cover's colours, when they weren't read yet (with another usual colour they aren't needed).
  if (t.art_url && !NP_TINT.has(t.art_url)) npFound(t.art_url, (f) => { failed = !f; redraw(); });
}
// What "Up next" will play, for its button's tooltip.
function npHint() {
  const nx = upNext();
  return nx ? `${nx.title}${nx.artist ? ` • ${nx.artist}` : ''}`
    : P.repeat === 'one' ? 'This track again (repeat one)' : P.shuffle && P.queue.length > 1 ? 'Shuffle is on' : 'Nothing after this';
}
// A menu opening from a full-screen player button: below it, its right edge at the button's (it's
// the last in the row), or above it when there's no room below.
function npMenuAt(anchor, items) {
  const r = anchor.getBoundingClientRect();
  contextMenu(r.right, r.bottom + 6, items);
  const el = S.menu?.el;
  if (!el) return;
  const m = el.getBoundingClientRect();
  const bar = (v) => parseFloat(getComputedStyle(document.documentElement).getPropertyValue(v)) || 0; // the phone's status and navigation bars
  const bottom = innerHeight - 8 - bar('--sab');
  el.style.left = `${Math.max(8, Math.min(r.right - m.width, innerWidth - m.width - 8))}px`;
  el.style.top = `${r.bottom + 6 + m.height <= bottom ? r.bottom + 6 : Math.max(8 + bar('--sat'), r.top - 6 - m.height)}px`;
}
// The ⋮ button at the end of the row.
function npMoreMenu(anchor) {
  const t = curTrack();
  if (!t) return;
  const sleep = !sleepOn() ? 'Off' : SLEEP.end ? 'At the end of this song' : `Pauses in ${fmtDur(sleepLeft())}`;
  const album = t.album_key ? `plex:${t.album_key}` : '';
  npMenuAt(anchor, [
    { icon: 'palette', label: 'Background colour', run: npColorPanel },
    { icon: 'moon', label: 'Sleep timer', hint: sleep, run: () => sleepMenu(anchor) },
    { icon: 'eq', label: 'Equalizer', hint: EQ.on ? eqName() : 'Off', run: () => { closeNowPlaying(); go('eq'); } },
    { icon: 'share', label: 'Share', run: () => npShare(t) },
    ...(canShare(t) ? [{ icon: 'users', label: 'Share with a friend…', hint: 'In their Plex', run: () => shareSong(t) }] : []),
    '-',
    ...(album ? [{ icon: 'album', label: 'Go to album', run: () => { closeNowPlaying(); openAlbum(album); } }] : []),
    ...(t.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => { closeNowPlaying(); go(`artist:${t.artist}`); } }] : []),
  ].filter((x, i, a) => x !== '-' || i < a.length - 1));
}
// Share the song: its name, and its cover as a picture. Android's share sheet; on Windows, the
// system's share window where the web view has one, else the name is copied.
async function npShare(t) {
  const text = `“${t.title}”${t.artist ? ` by ${t.artist}` : ''}${t.album && t.album !== t.title ? `, from ${t.album}` : ''}`;
  const jpeg = await coverJpeg(t.art_url);
  if (IS_ANDROID && window.PlexHubShare) {
    window.PlexHubShare.share(text, jpeg ? jpeg.split(',')[1] : '');
    return;
  }
  if (navigator.share) {
    try {
      const data = { text };
      if (jpeg) {
        const file = new File([await (await fetch(jpeg)).blob()], 'cover.jpg', { type: 'image/jpeg' });
        if (navigator.canShare?.({ files: [file] })) data.files = [file];
      }
      await navigator.share(data);
      return;
    } catch (e) {
      if (e?.name === 'AbortError') return; // closed without sharing
    }
  }
  if (await copyText(text)) toast(`Copied ${text} to the clipboard.`, 'ok', 4000);
  else toast("Couldn't share or copy the song's name.", 'error');
}
// A cover as a JPEG data URL (at most 1000 pixels across), or '' when it can't be read.
function coverJpeg(url) {
  if (!url) return Promise.resolve('');
  return new Promise((done) => {
    const img = new Image();
    img.crossOrigin = 'anonymous'; // Plex allows it, so the pixels can be read
    img.onload = () => {
      try {
        const k = Math.min(1, 1000 / Math.max(img.naturalWidth, img.naturalHeight));
        const c = document.createElement('canvas');
        c.width = Math.max(1, Math.round(img.naturalWidth * k));
        c.height = Math.max(1, Math.round(img.naturalHeight * k));
        c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
        done(c.toDataURL('image/jpeg', 0.9));
      } catch { done(''); }
    };
    img.onerror = () => done('');
    setTimeout(() => done(''), 8000);
    img.src = url;
  });
}
/* The full-screen player's buttons. The Customize page puts each one in the row beside the controls,
   as a tab along the bottom (those with a `tab` name), or hides it (CUSTOM.np). `run` is what a tap
   does (given the button, for menus that open from it); `on` lights the button; `desktop` ones
   aren't in the Android app; `bar` ones can also go between the times under the progress bar, and
   `top` ones in the top right corner (one fits, opposite the shrink button). Like, format and volume
   have their own look (`html`). */
const NP_ITEMS = {
  like: {
    label: 'Like or rating', icon: 'heart',
    html: (t) => (starsOn() && t.key ? `<span class="np-pill np-stars">${starsHtml(t.key, ratingOf(t))}</span>`
      : `<button class="np-pill ${ratingOf(t) >= 9 ? 'on' : ''}" id="npLike" title="${ratingOf(t) >= 9 ? 'Unlike' : 'Like'}" aria-label="Like">${ic('heart')}<span>${ratingOf(t) >= 9 ? 'Liked' : 'Like'}</span></button>`),
  },
  format: { label: 'Format', icon: 'tracks', bar: true, html: (t) => (P.fallback
    ? `<button class="np-pill np-fmt" id="npFmtWhy" title="Why it's converted">MP3 320 (converted by Plex)</button>`
    : `<span class="np-pill np-fmt ${isHires(t) ? 'hr' : ''}" title="Format">${esc(fmtFormat(t))}</span>`) },
  // Playing elsewhere: the player's name on the button.
  cast: {
    label: 'Play on another player', icon: 'cast', on: () => CAST.on, title: () => (CAST.on ? `Playing on ${CAST.player.name}` : 'Play on another Plex player'), run: () => castPanel(),
    html: () => (CAST.on ? `<button class="np-pill on" data-np="cast" title="Playing on ${esc(CAST.player.name)}" aria-label="Playing on ${esc(CAST.player.name)}">${ic('cast')}<span>${esc(CAST.player.name)}</span></button>` : ''),
  },
  output: { label: 'Audio output', icon: 'output', desktop: true, on: () => !!OUT.id, title: () => `Output: ${OUT.label || 'System default'}`, id: 'npOut', run: (b) => outputMenu(b) },
  volume: { label: 'Volume', icon: 'volume', desktop: true, html: () => `<span class="np-pill np-vol">${ic('volume')}<input type="range" id="npVol" min="0" max="1" step="0.01" value="${P.audio.volume}" aria-label="Volume"></span>` },
  lyrics: { label: 'Lyrics', tab: 'Lyrics', top: true, icon: 'lyrics', on: () => LYR.on, title: () => `${LYR.on ? 'Hide lyrics' : 'Lyrics'} (L)`, run: () => setLyrics(!LYR.on) },
  dj: { label: 'Guest DJ', tab: 'Guest DJ', icon: 'dj', id: 'npDj', on: () => DJ.mode !== 'off', title: () => `Guest DJ: ${djName()}`, run: (b) => djMenu(b) },
  playlist: { label: 'Add to playlist', tab: 'Add to playlist', icon: 'playlistAdd', title: () => 'Add this song to a Plex playlist', run: (b) => npAddToPlaylist(b) },
  history: { label: 'History', tab: 'History', icon: 'history', title: () => 'The songs played before this one', run: () => npShowTab('history') },
  queue: { label: 'Up next', tab: 'Up next', icon: 'queue', title: () => `Up next: ${npHint()}`, run: () => npShowTab('queue') },
  related: { label: 'Related songs', tab: 'Related', icon: 'related', title: () => 'Songs that sound like this one', run: () => npShowTab('related') },
};
// The buttons placed in the row ('row'), along the bottom ('tab'), under the progress bar ('bar') or
// in the top right corner ('top'), in the chosen order.
const npPlaced = (at) => CUSTOM.np.filter((x) => {
  const it = NP_ITEMS[x.id];
  return x.at === at && it && !(IS_ANDROID && it.desktop) && (at === 'row' || it[at]);
}).map((x) => x.id);
function npChipHtml(id, t) {
  const it = NP_ITEMS[id];
  const own = it.html?.(t);
  if (own) return own;
  const on = it.on?.();
  return `<button class="np-chip ${on ? 'on' : ''}" data-np="${id}" ${it.id ? `id="${it.id}"` : ''} title="${esc(it.title())}" aria-label="${esc(it.label)}"${it.on ? ` aria-pressed="${!!on}"` : ''}>${ic(it.icon)}</button>`;
}
// In the top right corner: lit like shuffle and repeat (white, with a dot under it) while it's on.
function npTopHtml(id) {
  const it = NP_ITEMS[id];
  const on = it.on?.();
  return `<button class="ctl dim ${on ? 'on' : ''}" data-np="${id}" title="${esc(it.title())}" aria-label="${esc(it.label)}"${it.on ? ` aria-pressed="${!!on}"` : ''}>${ic(it.icon)}</button>`;
}
function npTabHtml(id) {
  const it = NP_ITEMS[id];
  const on = it.on?.();
  return `<button class="${on ? 'on' : ''}" data-np="${id}" title="${esc(it.title())}"${it.on ? ` aria-pressed="${!!on}"` : ''}>${esc(it.tab)}</button>`;
}
function renderNowPlaying() {
  const el = $('#np');
  if (!el) return;
  const t = curTrack();
  if (!t) { closeNowPlaying(); return; }
  const row = npPlaced('row');
  // Tabs turned off on the Customize page: the player moves down into their room.
  const tabs = CUSTOM.npTabs ? npPlaced('tab') : [];
  const mid = npPlaced('bar').map((id) => npChipHtml(id, t)).join('');
  const corner = npPlaced('top')[0];
  el.classList.toggle('notabs', !tabs.length);
  npTint(t);
  const panel = S.modal?.[1];
  if (panel?.classList.contains('np-colpanel') && panel.dataset.album !== npAlbumKey(t)) npColorPanel();
  el.classList.toggle('lyr', LYR.on);
  const viz = VIZ.mode !== 'off';
  el.classList.toggle('viz', viz);
  const sc = $('#npScroll', el);
  const top = sc.scrollTop;
  // The cover runs edge to edge and fades into a colour taken from it; title and controls sit
  // below it (portrait) or beside it (landscape). A visualizer, when on, takes the cover's place;
  // lyrics, when on, are shown over either.
  sc.innerHTML = `
    <section class="np-stage">
    ${viz ? '<canvas class="np-viz" id="npViz" aria-hidden="true"></canvas>' : ''}
    <div class="np-art">${t.art_url || viz ? '' : ic('tracks')}${LYR.on ? '<div class="np-lyr" id="npLyr"></div>' : ''}</div>
    <div class="np-top">
      <button class="ctl" id="npClose" title="Exit full screen (Esc)" aria-label="Exit full screen">${ic('collapse')}</button>
      <div class="np-where"><b>${esc(t.title)}</b><span>${esc(t.artist)}</span></div>
      ${corner ? npTopHtml(corner) : '<span class="ctl np-spacer" aria-hidden="true"></span>'}
    </div>
    <div class="np-main">
      <div class="np-info">
        <div class="np-fold np-head"><div>
          <div class="np-meta">
            <h1 class="np-title" title="${esc(t.title)}">${esc(t.title)}</h1>
            <div class="np-artist">${esc(t.artist)}</div>
          </div>
          <div class="np-actions"><div class="np-items">${row.map((id) => npChipHtml(id, t)).join('')}${sleepOn()
            ? `<button class="np-pill np-sleep" id="npSleep" title="Sleep timer" aria-label="Sleep timer">${ic('moon')}<span id="npSleepLeft">${sleepLabel()}</span></button>` : ''}</div>
            <button class="np-chip" id="npMore" title="More: background colour, sleep timer, share" aria-label="More options" aria-haspopup="menu">${ic('moreV')}</button>
          </div>
        </div></div>
        <div class="np-fold"><div><div class="np-prog">
          <div class="track seek" id="npSeek"><div id="npFill"></div><canvas id="npBar" aria-hidden="true"></canvas></div>
          <div class="np-times ${mid ? 'mid' : ''}"><span id="npCur">${fmtDur(P.audio.currentTime)}</span>${mid ? `<span class="np-mid">${mid}</span>` : ''}<span id="npDur">${fmtDur(trackDuration())}</span></div>
        </div></div></div>
        <div class="np-btns">
          <button class="ctl dim ${P.shuffle ? 'on' : ''}" id="npShuf" title="Shuffle" aria-label="Shuffle">${ic('shuffle')}</button>
          <div class="main">
            <button class="ctl solid" id="npPrev" title="Previous" aria-label="Previous">${ic('prev')}</button>
            <button class="round" id="npPlay" title="Play or pause (Space)" aria-label="Play or pause">${ic(P.audio.paused ? 'play' : 'pause')}</button>
            <button class="ctl solid" id="npNext" title="Next" aria-label="Next">${ic('next')}</button>
          </div>
          <button class="ctl dim ${P.repeat !== 'off' ? 'on' : ''}" id="npRep" title="Repeat: ${P.repeat}" aria-label="Repeat">${ic(P.repeat === 'one' ? 'repeat1' : 'repeat')}</button>
        </div>
      </div>
    </div>
    ${tabs.length ? `<nav class="np-tabs" aria-label="More">
      <span class="np-cue" aria-hidden="true">${ic('up')}</span>${tabs.map(npTabHtml).join('')}
    </nav>` : `<nav class="np-tabs cue-only" aria-label="More">
      <button class="np-cue" data-act="pull" title="Up next, lyrics, history and related songs" aria-label="Up next, lyrics, history and related songs">${ic('up')}</button>
    </nav>`}
    </section>
    <section class="np-queue" id="npQ">${npLowerHtml()}</section>`;
  sc.scrollTop = top;
  NP.barKey = ''; // new progress-bar canvas: draw it again
  npPaintArt($('.np-art', el), t);
  $('#npClose', el).onclick = () => closeNowPlaying();
  $('#npMore', el).onclick = (e) => npMoreMenu(e.currentTarget);
  if ($('#npSleep', el)) $('#npSleep', el).onclick = (e) => sleepMenu(e.currentTarget);
  // The placeable buttons, in the row or along the bottom.
  $$('[data-np]', sc).forEach((b) => (b.onclick = () => NP_ITEMS[b.dataset.np].run(b)));
  const pull = $('[data-act="pull"]', sc);
  if (pull) pull.onclick = () => npShowQueue(true);
  $('#npQ', el).onclick = (e) => {
    const tabBtn = e.target.closest('[data-tab]');
    if (tabBtn) { npShowTab(tabBtn.dataset.tab); return; }
    if (e.target.closest('[data-act="up"]')) { npShowQueue(false); return; }
    const relNext = e.target.closest('[data-relnext]');
    if (relNext) { const s = NP.related.items[+relNext.dataset.relnext]; if (s) enqueue([s], true); return; }
    const rel = e.target.closest('[data-rel]');
    if (rel) {
      // Play it now: it goes in right after the current song.
      const s = NP.related.items[+rel.dataset.rel];
      if (s) { P.queue.splice(P.idx + 1, 0, { ...s }); pickTrack(P.idx + 1); }
      return;
    }
    // History: the same, for a song played before.
    const histNext = e.target.closest('[data-histnext]');
    if (histNext) { const s = NP.hist[+histNext.dataset.histnext]; if (s) enqueue([{ ...s }], true); return; }
    const hist = e.target.closest('[data-hist]');
    if (hist) {
      const s = NP.hist[+hist.dataset.hist];
      if (s) { P.queue.splice(P.idx + 1, 0, { ...s }); pickTrack(P.idx + 1); }
      return;
    }
    if (e.target.closest('[data-histclear]')) {
      const before = { server: HIST.server, list: HIST.list.slice() };
      HIST.list = [];
      histSave();
      npShowTab('history');
      toast('History cleared.', 'ok', 8000, { label: 'Undo', run: () => { Object.assign(HIST, before); histSave(); if (NP.open && NP.tab === 'history') npShowTab('history'); } });
      return;
    }
    const row = e.target.closest('[data-qi]');
    if (row && +row.dataset.qi !== P.idx) pickTrack(+row.dataset.qi);
  };
  npQueueGestures($('#npQ', el));
  $('#npPlay', el).onclick = togglePlay;
  $('#npPrev', el).onclick = prevTrack;
  $('#npNext', el).onclick = () => nextTrack(false);
  $('#npShuf', el).onclick = toggleShuffle;
  $('#npRep', el).onclick = cycleRepeat;
  if ($('#npLike', el)) $('#npLike', el).onclick = toggleLike;
  if ($('#npFmtWhy', el)) $('#npFmtWhy', el).onclick = () => convertedWhy(P.audio.s.converted_why || '', true);
  if ($('#npVol', el)) $('#npVol', el).oninput = (e) => setVolume(e.target.value);
  bindSeek($('#npSeek', el));
  updateProgress();
  vizColors();
  lyrPaint();
  sheetRepaint(); // redrawn while it opens or closes: back where it was, in the same frame
}

/* ---------- lyrics (full-screen player) ----------
   The Lyrics button shows them over the cover, and they stay on for the songs that follow. Synced
   lyrics follow the song: the line being sung is lit and kept in view (unless you've just scrolled
   them yourself), and a tap on a line plays from there. The engine finds them (core/src/lyrics.rs):
   in Plex, in the song's file, or on LRCLIB. */
// cache: song -> { l: lyrics or null for none, done: false while LRCLIB is still being asked };
// cur: the lit line; touched: when they were last scrolled by hand.
// boxes: the boxes showing them, with their synced lines ({ box, rows }).
const LYR = { on: false, cache: new Map(), errors: new Map(), loading: new Set(), cur: -2, touched: 0, boxes: [], shown: '' };
try { LYR.on = localStorage.getItem('mh-lyrics') === '1'; } catch { /* ignore */ }
const lyrKey = (t) => t.key || `${t.artist}|${t.album}|${t.title}`;
function setLyrics(on) {
  LYR.on = on;
  try { localStorage.setItem('mh-lyrics', on ? '1' : '0'); } catch { /* ignore */ }
  renderNowPlaying();
}
// The full-screen player, showing the lyrics (the player bar's Lyrics button).
function openLyrics() {
  if (!LYR.on) setLyrics(true);
  openNowPlaying();
}
async function lyrLoad(t) {
  const k = lyrKey(t);
  if (LYR.loading.has(k)) return;
  LYR.loading.add(k);
  LYR.errors.delete(k);
  const q = { key: t.key || '', title: t.title || '', artist: t.artist || '', album: t.album || '', duration: t.duration || 0, local_path: t.local_path || '', in_library: !!t.in_library };
  const ask = (online) => invoke('track_lyrics', { q, online }).then((l) => l || null);
  const show = () => { if (NP.open && (LYR.on || NP.tab === 'lyrics') && curTrack() && lyrKey(curTrack()) === k) lyrPaint(); };
  let l = null, err = '', shown;
  try { l = await ask(false); } catch (e) { err = String(e); }
  // Nothing synced in Plex or the song's file: LRCLIB may have some. What was found shows meanwhile.
  if (!l?.synced && S.settings?.lyrics_online !== false) {
    if (l) { LYR.cache.set(k, { l, done: false }); show(); shown = l; }
    try {
      const o = await ask(true);
      if (o && (!l || (o.synced && !l.synced))) l = o;
    } catch (e) { if (!err) err = String(e); }
  }
  if (l || !err) LYR.cache.set(k, { l, done: true }); else LYR.errors.set(k, err);
  if (LYR.cache.size > 200) LYR.cache.delete(LYR.cache.keys().next().value);
  LYR.loading.delete(k);
  if (l !== shown) show();
}
function lyrHtml(t) {
  const k = lyrKey(t);
  const c = LYR.cache.get(k);
  if (!c) {
    if (LYR.errors.has(k)) return `<p class="lyr-note">Couldn't look for lyrics.<small>${esc(LYR.errors.get(k))}</small><button class="btn sm" data-lyr-retry>Try again</button></p>`;
    lyrLoad(t);
    return '<p class="lyr-note wait">Looking for lyrics…</p>';
  }
  const l = c.l;
  if (!l) return `<p class="lyr-note">No lyrics for this song.<small>${S.settings?.lyrics_online === false ? 'Plex has none. Looking them up online is off in Settings.' : 'Plex and LRCLIB have none.'}</small></p>`;
  if (l.instrumental) return '<p class="lyr-note">Instrumental</p>';
  const src = l.source ? `<p class="lyr-src">Lyrics from ${esc(l.source)}</p>` : '';
  if (!l.synced) return `<div class="lyr-plain">${l.lines.map((x) => (x.text ? `<p>${esc(x.text)}</p>` : '<p class="gap"></p>')).join('')}</div>${src}`;
  return `<div class="lyr-sync">${l.lines.map((x, i) => `<p class="lyr-l${x.text ? '' : ' brk'}" data-li="${i}">${x.text ? esc(x.text) : '♪'}</p>`).join('')}</div>${src}`;
}
// Fill the lyrics boxes for the current song (after the view is drawn, and when lyrics arrive): over
// the cover (#npLyr, Lyrics on) and the Lyrics page below the player (#npLyrPage), when shown.
function lyrPaint() {
  const boxes = $$('#npLyr, #npLyrPage');
  const t = curTrack();
  LYR.boxes = [];
  if (!boxes.length || !t) { npTuck(); return; }
  const html = lyrHtml(t);
  const note = html.includes('lyr-note');
  // New lyrics (another song, or they've just arrived) fade in; the same ones drawn again don't.
  const shown = `${lyrKey(t)}|${!note ? 'lines' : html.includes('lyr-note wait') ? 'wait' : 'none'}`;
  const fresh = shown !== LYR.shown;
  LYR.shown = shown;
  LYR.cur = -2;
  LYR.touched = 0;
  for (const box of boxes) {
    box.innerHTML = html;
    box.classList.toggle('lyr-msg', note);
    box.classList.toggle('lyr-in', fresh);
    LYR.boxes.push({ box, rows: $$('.lyr-l', box) });
    box.scrollTop = 0;
    // Scrolling them by hand pauses the following for a few seconds.
    box.onwheel = box.ontouchmove = () => { LYR.touched = Date.now(); };
    box.onclick = (e) => {
      if (e.target.closest('[data-lyr-retry]')) { LYR.errors.delete(lyrKey(t)); lyrPaint(); return; }
      const row = e.target.closest('[data-li]');
      const l = LYR.cache.get(lyrKey(t))?.l;
      if (!row || !l?.synced) return;
      LYR.touched = 0;
      P.audio.currentTime = l.lines[+row.dataset.li].ms / 1000;
      if (P.audio.paused) togglePlay();
    };
  }
  lyrTick(true);
  npTuck();
}
/* While lyrics play, the title, artist, the buttons beside them and the progress bar (.np-fold) fade
   and fold away straight away, giving the lyrics their room, and the top bar names the song instead
   (the CSS does this on tall screens only: side by side, the lyrics have the cover's half to
   themselves anyway), playing or paused. A tap anywhere but on a lyric line or the controls left in
   view brings them back for a few seconds (a "peek"); a song with no lyrics brings them back to
   stay. The Customize page can turn it off. show: a tap, so peek. */
const NP_PEEK_MS = 4000;
// What the lyrics box shows: 'off' (no box), 'wait' (looking), 'none' (a note: none, instrumental,
// an error) or 'lines'.
function npLyrState() {
  const b = $('#npLyr');
  if (!b) return 'off';
  const note = $('.lyr-note', b);
  return !note ? 'lines' : note.classList.contains('wait') ? 'wait' : 'none';
}
function npTuck(show = false) {
  const el = $('#np');
  if (!el) return;
  const st = npLyrState();
  if (!CUSTOM.lyrTuck || !LYR.on || st === 'off' || st === 'none') {
    clearTimeout(NP.tuckTimer);
    NP.peek = false;
    npSetTucked(el, false);
    return;
  }
  if (show) NP.peek = true;
  if (!NP.peek) { npSetTucked(el, true); return; }
  npSetTucked(el, false);
  clearTimeout(NP.tuckTimer);
  NP.tuckTimer = setTimeout(() => {
    // Not while a menu or window opened from those buttons is up, or one of them has the keyboard focus.
    if (S.menu || S.modal || document.activeElement?.closest('.np-fold')) { npTuck(); return; }
    NP.peek = false;
    npTuck();
  }, NP_PEEK_MS);
}
function npSetTucked(el, on) {
  if (el.classList.contains('tuck') === on) return;
  // Freshly drawn parts take their untucked look first, so they fade and fold rather than vanish.
  void el.offsetHeight;
  el.classList.toggle('tuck', on);
  // The lyrics box changes height: bring the line being sung back to its place once it has.
  clearTimeout(NP.recentre);
  NP.recentre = setTimeout(() => { LYR.cur = -2; lyrTick(); }, 800);
}
// Light the line being sung and keep it in view. Runs every frame while the full-screen view is open.
function lyrTick(jump = false) {
  const sets = (LYR.boxes || []).filter((s) => s.rows.length && s.box.isConnected);
  const t = curTrack();
  if (!sets.length || !t) return;
  const l = LYR.cache.get(lyrKey(t))?.l;
  if (!l?.synced) return;
  const ms = (P.audio.currentTime || 0) * 1000 + 120; // a touch early, as the line starts
  let lo = 0, hi = l.lines.length - 1, i = -1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (l.lines[mid].ms <= ms) { i = mid; lo = mid + 1; } else hi = mid - 1;
  }
  if (i === LYR.cur && !jump) return;
  LYR.cur = i;
  const follow = jump || Date.now() - LYR.touched >= 4000;
  for (const { box, rows } of sets) {
    rows.forEach((r, j) => { r.classList.toggle('on', j === i); r.classList.toggle('past', j < i); });
    if (!follow) continue;
    const row = rows[Math.max(0, i)];
    // Over the cover in portrait the box is shorter and the top bar covers more of it: the line sits lower.
    const at = box.id === 'npLyrPage' ? 0.4 : matchMedia('(max-aspect-ratio: 4/5)').matches ? 0.5 : 0.42;
    box.scrollTo({ top: row.offsetTop - box.clientHeight * at + row.offsetHeight / 2, behavior: jump ? 'auto' : 'smooth' });
  }
}
document.addEventListener('keydown', (e) => {
  if (!NP.open || e.key.toLowerCase() !== 'l' || e.ctrlKey || e.altKey || e.metaKey || e.target.closest('input, textarea, select')) return;
  setLyrics(!LYR.on);
});

/* ---------- visualizers (full-screen view) ----------
   The audio engine keeps the last moments of what it played and works out the spectrum and the
   waveform on request (ENGINE_ANALYSER below); only the drawing reads them. */
// [id, name, heading of the menu section it starts]. See VIZ_DRAW.
const VIZ_MODES = [
  ['off', 'Off'],
  ['spectrum', 'Spectrum', 'Bars and lines'], ['dots', 'Dot Matrix'], ['strings', 'Strings'], ['pulsar', 'Pulsar'], ['print', 'Soundprint'],
  ['freaqy', 'Freaqy'], ['spiderweb', 'Spiderweb'], ['waffles', 'Waffles'], ['tralis', 'Tralis'],
  ['neutrona', 'Neutrona', 'Shapes'], ['shuriken', 'Shuriken'], ['amoeba', 'Amoeba'], ['amnesiac', 'Amnesiac'], ['pearls', 'Tahitian Pearls'],
  ['disco', 'Disco Ball'], ['scratch', 'Scratch'], ['retrospect', 'Retrospect'], ['galaxy', 'Galaxy'],
  ['lava', 'Lava Lamp', 'Colour and light'], ['aurora', 'Aurora'], ['rothko', 'Rothko'], ['bloodstream', 'Bloodstream'], ['trails', 'Trails'],
  ['vape', 'Sick Vape'], ['hyperpaint', 'Hyper Paint'],
];
// The visualizers before 0.2.8, and the new ones nearest them.
const VIZ_RENAMED = { bars: 'spectrum', wave: 'strings', halo: 'print', glow: 'pulsar' };
const VIZ = {
  mode: 'off', ctx: null, analyser: null, src: null, stream: null, trackId: '',
  freq: null, wave: null, edges: null, levels: null, trace: null, gain: 1, bass: 0, raf: 0,
  colors: [[220, 89, 63], [221, 100, 81]], artFor: '', // [hue, saturation %, lightness %] from the cover
};
try { const s = localStorage.getItem('mh-viz'); const m = VIZ_RENAMED[s] || s; if (VIZ_MODES.some(([k]) => k === m)) VIZ.mode = m; } catch { /* ignore */ }
// Visualizer colour: 'cover' (taken from the album cover) or a colour the user picked ('#rrggbb').
VIZ.color = 'cover';
try { const c = localStorage.getItem('mh-viz-color'); if (/^#[0-9a-f]{6}$/i.test(c || '')) VIZ.color = c; } catch { /* ignore */ }
function setVizColor(c) {
  VIZ.color = c;
  try { localStorage.setItem('mh-viz-color', c); } catch { /* ignore */ }
  vizColors();
}
function vizColorPicker() {
  const presets = ['#4a84f5', '#8b5cf6', '#ec4899', '#ef4444', '#f97316', '#facc15', '#22c55e', '#06b6d4', '#ffffff'];
  const hex = (h, s, l) => {
    // HSL to #rrggbb (for the picker's starting colour).
    s /= 100; l /= 100;
    const k = (n) => (n + h / 30) % 12;
    const f = (n) => Math.round(255 * (l - s * Math.min(l, 1 - l) * Math.max(-1, Math.min(k(n) - 3, 9 - k(n), 1))));
    return `#${[f(0), f(8), f(4)].map((v) => v.toString(16).padStart(2, '0')).join('')}`;
  };
  const start = VIZ.color !== 'cover' ? VIZ.color : hex(...VIZ.colors[0]);
  const m = modal('Visualizer colour', `
    <p class="muted" style="margin-top:0">Pick a colour for the visualizers, or let them take their colour from each album cover.</p>
    <div class="vc-swatches">${presets.map((c) => `<button class="vc-sw" data-c="${c}" style="background:${c}" title="${c}" aria-label="${c}"></button>`).join('')}</div>
    <label class="vc-any">Any colour <input type="color" id="vcPick" value="${start}"></label>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn" id="vcCover">Match the cover</button><button class="btn primary" id="vcUse">Use this colour</button>');
  const pick = $('#vcPick', m);
  const mark = () => $$('.vc-sw', m).forEach((b) => b.classList.toggle('on', b.dataset.c.toLowerCase() === pick.value.toLowerCase()));
  $$('.vc-sw', m).forEach((b) => (b.onclick = () => { pick.value = b.dataset.c; mark(); }));
  pick.oninput = mark;
  mark();
  $('#vcUse', m).onclick = () => { setVizColor(pick.value.toLowerCase()); closeModal(); toast('Visualizer colour set.', 'ok', 2000); };
  $('#vcCover', m).onclick = () => { setVizColor('cover'); closeModal(); toast('Visualizers now match each album cover.', 'ok', 2500); };
}
const vizCol = (i, a) => { const [h, s, l] = VIZ.colors[i]; return `hsla(${h}, ${s}%, ${l}%, ${a})`; };

// Every visualizer by name, and their colour (a long-press or right-click on the cover).
function vizMenu(x, y) {
  contextMenu(x, y, [
    ...VIZ_MODES.flatMap(([k, label, head]) => [...(head ? [{ head }] : []), { icon: k === VIZ.mode ? 'check' : k === 'off' ? 'stop' : 'viz', label, run: () => setVizMode(k) }]),
    '-',
    { icon: VIZ.color === 'cover' ? 'check' : 'image', label: 'Colour from the cover', run: () => setVizColor('cover') },
    { icon: VIZ.color !== 'cover' ? 'check' : 'edit', label: VIZ.color !== 'cover' ? 'Your colour (change…)' : 'Choose a colour…', run: vizColorPicker },
  ]);
}
function setVizMode(m) {
  VIZ.mode = m;
  if (m !== 'off') VIZ.last = m;
  try { localStorage.setItem('mh-viz', m); if (m !== 'off') localStorage.setItem('mh-viz-last', m); } catch { /* ignore */ }
  vizStop();
  vizStart();
  renderNowPlaying();
  vizAnnounce(m === 'off' ? 'Cover' : VIZ_MODES.find(([k]) => k === m)[1]);
}
// The last visualizer picked: a tap on the cover brings it back.
VIZ.last = 'spectrum';
try { const s = localStorage.getItem('mh-viz-last'); if (VIZ_MODES.some(([k]) => k === s && k !== 'off')) VIZ.last = s; } catch { /* ignore */ }
// A tap on the cover: the visualizer in its place, or the cover back.
function vizToggle() {
  setVizMode(VIZ.mode === 'off' ? VIZ.last : 'off');
}
// A swipe on the cover: the next visualizer (dir 1) or the one before (-1).
function vizStep(dir) {
  const list = VIZ_MODES.filter(([k]) => k !== 'off').map(([k]) => k);
  const i = list.indexOf(VIZ.mode);
  setVizMode(list[i < 0 ? (dir > 0 ? 0 : list.length - 1) : (i + dir + list.length) % list.length]);
}
// The visualizer's name, shown briefly over the cover's place when it changes.
function vizAnnounce(label) {
  const el = $('#np');
  if (!el) return;
  let n = $('#npVizName', el);
  if (!n) {
    n = document.createElement('div');
    n.id = 'npVizName';
    n.className = 'np-vizname';
    n.setAttribute('aria-live', 'polite');
    el.append(n);
  }
  n.textContent = label;
  n.classList.remove('show');
  void n.offsetWidth; // restart the fade
  n.classList.add('show');
}
// Whether a point on the screen is on the cover's place (not on the controls drawn over it).
function npOnCover(e) {
  const a = $('#np .np-art')?.getBoundingClientRect();
  if (!a || e.target.closest('button, input, a, select, .np-info, .np-tabs, .np-top button, .np-queue, .ctx-menu')) return false;
  return e.clientX >= a.left && e.clientX <= a.right && e.clientY >= a.top && e.clientY <= a.bottom;
}
// V: the next visualizer; Shift+V: the one before.
document.addEventListener('keydown', (e) => {
  if (!NP.open || e.key.toLowerCase() !== 'v' || e.ctrlKey || e.altKey || e.metaKey || e.target.closest('input, textarea, select')) return;
  vizStep(e.shiftKey ? -1 : 1);
});
// The audio is read whenever the full-screen view is open (the progress bar moves with it), and the
// visualizer drawing runs only when one is picked.
// The engine's analysis of what's playing (Viz in core/src/player), shaped like a Web Audio
// analyser (4096-sample window, smoothing 0.7) so the drawings read it as before. It's fetched
// once a frame and lags it by one.
const ENGINE_ANALYSER = {
  fftSize: 4096,
  frequencyBinCount: 2048,
  data: null,
  busy: false,
  pull() {
    if (this.busy) return;
    this.busy = true;
    invoke('player_viz').then((b) => { this.data = new Uint8Array(b); }).catch(() => {}).finally(() => { this.busy = false; });
  },
  getByteFrequencyData(a) {
    this.pull();
    if (this.data) a.set(this.data.subarray(0, 2048)); else a.fill(0);
  },
  getByteTimeDomainData(a) {
    if (this.data) a.set(this.data.subarray(2048, 2048 + a.length)); else a.fill(128);
  },
};
function vizStart() {
  if (!NP.open) return;
  if (!VIZ.ctx) {
    VIZ.ctx = { get sampleRate() { return P.audio.s.out_rate || 48000; } };
    VIZ.analyser = ENGINE_ANALYSER;
    VIZ.freq = new Uint8Array(VIZ.analyser.frequencyBinCount);
    VIZ.wave = new Uint8Array(VIZ.analyser.fftSize);
  }
  vizColors();
  if (VIZ.mode !== 'off' && !VIZ.raf) VIZ.raf = requestAnimationFrame(vizFrame);
}
function vizStop() {
  cancelAnimationFrame(VIZ.raf);
  VIZ.raf = 0;
  const cv = $('#npViz');
  if (cv) cv.getContext('2d').clearRect(0, 0, cv.width, cv.height);
  const art = $('#np .np-art');
  if (art) art.style.transform = '';
  const play = $('#npPlay');
  if (play) play.style.transform = '';
}
// Two colours from the cover: the most vivid one and a second of a different hue.
function vizColors() {
  if (VIZ.color !== 'cover') {
    // A colour the user picked: that colour, and a lighter one for the faint parts.
    const n = parseInt(VIZ.color.slice(1), 16);
    const [h, s, l] = rgbToHsl((n >> 16) & 255, (n >> 8) & 255, n & 255);
    VIZ.colors = [[Math.round(h), Math.round(s * 100), Math.round(l * 100)], [Math.round(h), Math.round(s * 100), Math.round(Math.min(92, l * 100 + 16))]];
    VIZ.artFor = '#picked';
    return;
  }
  const url = curTrack()?.art_url || '';
  if (url === VIZ.artFor) return;
  VIZ.artFor = url;
  VIZ.colors = [[220, 89, 63], [221, 100, 81]];
  if (!url) return;
  const img = new Image();
  img.crossOrigin = 'anonymous'; // Plex allows it, so the pixels can be read
  img.onload = () => {
    if (VIZ.artFor !== url) return;
    try {
      const c = document.createElement('canvas');
      c.width = c.height = 32;
      const g = c.getContext('2d', { willReadFrequently: true });
      g.drawImage(img, 0, 0, 32, 32);
      const d = g.getImageData(0, 0, 32, 32).data;
      const px = [];
      for (let i = 0; i < d.length; i += 4) {
        const [h, s, l] = rgbToHsl(d[i], d[i + 1], d[i + 2]);
        px.push({ h, s, score: s * (1 - Math.min(1, Math.abs(l - 0.55) * 1.8)) });
      }
      px.sort((x, y) => y.score - x.score);
      const a = px[0];
      const hueGap = (p) => { const x = Math.abs(p.h - a.h) % 360; return Math.min(x, 360 - x); };
      const b = px.find((p) => p.score > a.score * 0.4 && hueGap(p) > 35) || a;
      const tone = (p, l) => [Math.round(p.h), Math.round(Math.max(60, p.s * 100)), l];
      VIZ.colors = a.s < 0.18 ? [[0, 0, 92], [0, 0, 70]] : [tone(a, 62), tone(b, b === a ? 78 : 66)];
    } catch { /* keep the default colours */ }
  };
  img.src = corsUrl(url);
}
function rgbToHsl(r, g, b) {
  r /= 255; g /= 255; b /= 255;
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;
  const d = max - min;
  if (!d) return [0, 0, l];
  const s = d / (1 - Math.abs(2 * l - 1));
  const h = max === r ? ((g - b) / d) % 6 : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
  return [(h * 60 + 360) % 360, s, l];
}
// Where a visualizer draws on its canvas (which fills the cover's place, fading out towards the
// controls like the cover does): its centre, a radius that fits, and how far a row reaches either
// side. Canvas pixels.
// The canvas covers the whole player; the visualizer centres on the open space where the cover was
// (from the status bar down to the title on tall screens; left of the controls side by side) and is
// sized to fill it. rx, ry: half its width and height; R: the radius of a circle that fits it;
// span: how far a row reaches either side (= rx). Round things use R; the rest stretch to rx, ry.
function vizBox(w, h, dpr) {
  const c = $('#npViz')?.getBoundingClientRect();
  const a = $('#np .np-art')?.getBoundingClientRect();
  if (!c || !a?.width || !a.height) return { cx: w / 2, cy: h / 2, R: Math.min(w, h) * 0.45, rx: w * 0.47, ry: h * 0.45, span: w * 0.47, end: h / dpr / 2 };
  // From just under the status bar (the page runs under it on Android; --sat is its height)...
  const sat = parseFloat(getComputedStyle(document.documentElement).getPropertyValue('--sat')) || 0;
  const top = a.top + sat + 8;
  // ...down to the cover's place's foot, or on tall screens on behind the song's title (unless it's
  // tucked away for the lyrics). The artist below it stays clear.
  let bottom = a.bottom;
  if (matchMedia('(max-aspect-ratio: 4/5)').matches && !$('#np')?.classList.contains('tuck')) {
    const title = $('#np .np-title')?.getBoundingClientRect();
    if (title?.height) bottom = Math.max(bottom, title.bottom);
  }
  const l = (a.left - c.left) * dpr;
  const r = (a.right - c.left) * dpr;
  const t = (top - c.top) * dpr;
  const btm = (bottom - c.top) * dpr;
  const rx = Math.max(40 * dpr, (r - l) * 0.48);
  const ry = Math.max(40 * dpr, (btm - t) * 0.48);
  return { cx: (l + r) / 2, cy: (t + btm) / 2, R: Math.min(rx, ry), rx, ry, span: rx, end: btm / dpr };
}
// `n` bands, log-spaced from 35 Hz to 16 kHz, as analyser bin ranges.
function vizBands(n) {
  if (VIZ.edges?.length === n + 1) return VIZ.edges;
  const nyq = VIZ.ctx.sampleRate / 2;
  const bins = VIZ.analyser.frequencyBinCount;
  const lo = 35;
  const hi = Math.min(16000, nyq);
  VIZ.edges = Array.from({ length: n + 1 }, (_, i) => Math.min(bins - 1, Math.round(((lo * Math.pow(hi / lo, i / n)) / nyq) * bins)));
  VIZ.levels = new Float32Array(n);
  return VIZ.edges;
}
// Band levels 0..1 that rise quickly and fall smoothly.
function vizLevels(n) {
  const e = vizBands(n);
  const f = VIZ.freq;
  const lv = VIZ.levels;
  for (let i = 0; i < n; i++) {
    let m = 0;
    for (let b = e[i]; b <= Math.max(e[i], e[i + 1] - 1); b++) m = Math.max(m, f[b]);
    const v = Math.pow(m / 255, 1.6);
    lv[i] = v > lv[i] ? v : lv[i] * 0.86 + v * 0.14;
  }
  return lv;
}
// Read the analyser once a frame (the visualizers and the progress bar share it). Returns whether the
// song can be heard: false while it's paused or silent.
function vizSample(now) {
  if (!VIZ.analyser || !VIZ.freq || !VIZ.ctx) return false;
  if (VIZ.sampledAt !== now) {
    VIZ.sampledAt = now;
    VIZ.analyser.getByteFrequencyData(VIZ.freq);
    // Bass (about 30-150 Hz), smoothed.
    const hz = VIZ.ctx.sampleRate / VIZ.analyser.fftSize;
    let sum = 0;
    let cnt = 0;
    for (let i = Math.max(1, Math.floor(30 / hz)); i <= Math.ceil(150 / hz); i++) { sum += VIZ.freq[i]; cnt++; }
    const bass = Math.pow(sum / Math.max(1, cnt) / 255, 2);
    VIZ.bass = bass > VIZ.bass ? bass : VIZ.bass * 0.9 + bass * 0.1;
    for (let i = 0; i < 600 && i < VIZ.freq.length; i++) {
      if (VIZ.freq[i]) { VIZ.heardAt = now; break; }
    }
  }
  return now - (VIZ.heardAt ?? -1e9) < 1500;
}
function vizFrame(now) {
  VIZ.raf = requestAnimationFrame(vizFrame);
  const cv = $('#npViz');
  if (!cv || !VIZ.analyser) return;
  const dpr = Math.min(2, window.devicePixelRatio || 1);
  const w = Math.round(cv.clientWidth * dpr);
  const h = Math.round(cv.clientHeight * dpr);
  if (cv.width !== w || cv.height !== h) { cv.width = w; cv.height = h; }
  const g = cv.getContext('2d');
  g.clearRect(0, 0, w, h);
  if (!w || !h) return;
  // Seconds since the last frame, for things that move at a steady speed.
  VIZ.dt = Math.min(0.1, Math.max(0, (now - (VIZ.prevAt || now)) / 1000));
  VIZ.prevAt = now;
  vizSample(now);
  const box = vizBox(w, h, dpr);
  // Where it starts fading (tall screens: below the title and artist), for the canvas's mask.
  const end = `${Math.round(box.end)}px`;
  if (cv.dataset.end !== end) { cv.dataset.end = end; cv.style.setProperty('--viz-end', end); }
  VIZ_DRAW[VIZ.mode]?.(g, w, h, dpr, now, box);
}
// The visualizers, after Plexamp's (whose code isn't public: these are Plex Hub's own, from what's
// known of Plexamp's and from their names). Each draws on the canvas in the cover's place (see
// vizBox), in two colours taken from the cover (or one the user picked).
const VIZ_DRAW = {
  /* ----- bars and lines ----- */
  // A spectrum analyser: 64 bars, bass to treble, each topped by a peak mark that holds a moment
  // and then falls.
  spectrum(g, w, h, dpr, now, b) {
    const n = 64;
    const lv = vizLevels(n);
    const st = vizState(() => ({ peaks: new Float32Array(n), hold: new Float32Array(n) }));
    vizPeaks(st, lv);
    const x0 = b.cx - b.span;
    const step = (b.span * 2) / n;
    const bw = Math.max(1.5 * dpr, step * 0.72);
    const tall = b.ry * 1.8;
    const base = b.cy + tall / 2;
    const grad = g.createLinearGradient(0, base - tall, 0, base);
    grad.addColorStop(0, vizCol(1, 1));
    grad.addColorStop(1, vizCol(0, 1));
    g.fillStyle = grad;
    g.beginPath();
    for (let i = 0; i < n; i++) g.rect(x0 + i * step + (step - bw) / 2, base - Math.max(dpr, lv[i] * tall), bw, Math.max(dpr, lv[i] * tall));
    g.fill();
    g.fillStyle = 'rgba(255, 255, 255, 0.9)';
    g.beginPath();
    for (let i = 0; i < n; i++) g.rect(x0 + i * step + (step - bw) / 2, base - st.peaks[i] * tall - 4 * dpr, bw, 2 * dpr);
    g.fill();
  },
  // An LED display: columns of dots lit up to each band's level, with a peak dot that falls.
  dots(g, w, h, dpr, now, b) {
    const cols = 32;
    const rows = 18;
    const lv = vizLevels(cols);
    const st = vizState(() => ({ peaks: new Float32Array(cols), hold: new Float32Array(cols) }));
    vizPeaks(st, lv);
    const sx = (b.span * 2) / cols;
    const tall = b.ry * 1.8;
    const sy = tall / rows;
    const r = Math.min(sx, sy) * 0.36;
    const at = (c, row) => [b.cx - b.span + (c + 0.5) * sx, b.cy + tall / 2 - (row + 0.5) * sy];
    g.fillStyle = 'rgba(255, 255, 255, 0.07)';
    g.beginPath();
    for (let c = 0; c < cols; c++) for (let row = 0; row < rows; row++) { const [x, y] = at(c, row); g.moveTo(x + r, y); g.arc(x, y, r, 0, Math.PI * 2); }
    g.fill();
    for (let row = 0; row < rows; row++) {
      g.fillStyle = vizMix(row / (rows - 1), 0.95);
      g.beginPath();
      for (let c = 0; c < cols; c++) {
        if (lv[c] * rows <= row + 0.5) continue;
        const [x, y] = at(c, row);
        g.moveTo(x + r, y);
        g.arc(x, y, r, 0, Math.PI * 2);
      }
      g.fill();
    }
    g.fillStyle = '#fff';
    g.beginPath();
    for (let c = 0; c < cols; c++) {
      if (st.peaks[c] < 0.03) continue;
      const [x, y] = at(c, Math.min(rows - 1, Math.floor(st.peaks[c] * rows)));
      g.moveTo(x + r, y);
      g.arc(x, y, r, 0, Math.PI * 2);
    }
    g.fill();
  },
  // Twenty sine waves, one for each slice of the spectrum from bass to treble, each swelling with
  // its slice: long slow waves for the bass, short quick ones for the treble.
  strings(g, w, h, dpr, now, b) {
    const n = 20;
    const lv = vizLevels(n);
    const x0 = b.cx - b.span;
    const wid = b.span * 2;
    const pts = 120;
    g.globalCompositeOperation = 'lighter';
    g.lineWidth = 1.6 * dpr;
    g.lineCap = 'round';
    for (let i = 0; i < n; i++) {
      const amp = b.ry * (0.04 + lv[i] * 0.95);
      const cycles = 1 + i * 0.45;
      const phase = now * (0.0007 + i * 0.00012) * (i % 2 ? -1 : 1);
      g.strokeStyle = vizMix(i / (n - 1), 0.35 + lv[i] * 0.55);
      g.beginPath();
      for (let p = 0; p <= pts; p++) {
        const u = p / pts;
        const y = b.cy + Math.sin(u * cycles * Math.PI * 2 + phase) * amp * Math.sin(u * Math.PI);
        if (p) g.lineTo(x0 + u * wid, y); else g.moveTo(x0 + u * wid, y);
      }
      g.stroke();
    }
    g.globalCompositeOperation = 'source-over';
  },
  // Ridge lines stacked like a mountain range: every moment the spectrum (bass in the middle) adds
  // a line at the bottom and the older ones move up behind it, each hiding what's behind it.
  pulsar(g, w, h, dpr, now, b) {
    const rows = 30;
    const m = 72;
    const lv = vizLevels(32);
    const st = vizState(() => ({ ridges: [], at: 0 }));
    if (now - st.at > 65) {
      st.at = now;
      const line = new Float32Array(m);
      for (let j = 0; j < m; j++) {
        const d = Math.abs(j / (m - 1) - 0.5) * 2; // 0 in the middle, 1 at the edges
        const win = Math.exp(-(d * d) / (2 * 0.28 * 0.28));
        const v = lv[Math.min(31, Math.floor(d * 32))];
        line[j] = win * (v * 0.9 + 0.05 + Math.random() * 0.06 * (0.3 + v));
      }
      st.ridges = [...st.ridges, line].slice(-rows);
    }
    const tall = b.ry * 1.8;
    const gap = tall / rows;
    const amp = gap * 5.5;
    const wid = b.span * 2;
    const x0 = b.cx - wid / 2;
    const top = b.cy - tall / 2 + amp * 0.5;
    g.lineWidth = 1.4 * dpr;
    g.lineJoin = 'round';
    st.ridges.forEach((line, r) => {
      const y0 = top + (r + rows - st.ridges.length) * gap;
      const path = new Path2D();
      line.forEach((v, j) => {
        const x = x0 + (j / (m - 1)) * wid;
        if (j) path.lineTo(x, y0 - v * amp); else path.moveTo(x, y0 - v * amp);
      });
      // Clear what's below this line (the older lines it stands in front of), then draw it.
      const under = new Path2D(path);
      under.lineTo(x0 + wid, y0 + amp);
      under.lineTo(x0, y0 + amp);
      under.closePath();
      g.globalCompositeOperation = 'destination-out';
      g.fill(under);
      g.globalCompositeOperation = 'source-over';
      g.strokeStyle = vizMix(r / rows, 0.35 + 0.6 * (r / rows));
      g.stroke(path);
    });
  },
  // The song's loudness drawn round a ring as it plays, from the top clockwise: a print of the
  // whole song by the time it ends. The dot is where it's playing now.
  print(g, w, h, dpr, now, b) {
    const slots = 240;
    const t = curTrack();
    const key = `${t?.key || t?.title || ''}|${P.curId}`;
    if (VIZ.print?.key !== key) VIZ.print = { key, vals: new Float32Array(slots) };
    const d = trackDuration();
    const pos = d ? Math.min(0.9999, Math.max(0, (P.audio.currentTime || 0) / d)) : 0;
    const lv = vizLevels(24);
    let loud = 0;
    for (let i = 0; i < 24; i++) loud += lv[i] * (i < 8 ? 1.3 : 0.85);
    loud = Math.min(1, (loud / 24) * 1.6);
    const at = Math.floor(pos * slots);
    if (!P.audio.paused) VIZ.print.vals[at] = Math.max(VIZ.print.vals[at], loud);
    const r0 = b.R * 0.66;
    const out = b.R * 0.44;
    const inn = b.R * 0.22;
    g.strokeStyle = 'rgba(255, 255, 255, 0.14)';
    g.lineWidth = 1.5 * dpr;
    g.beginPath();
    g.arc(b.cx, b.cy, r0, 0, Math.PI * 2);
    g.stroke();
    g.lineCap = 'round';
    g.lineWidth = Math.max(1.5 * dpr, ((Math.PI * 2 * r0) / slots) * 0.62);
    const grad = g.createRadialGradient(b.cx, b.cy, r0 - inn, b.cx, b.cy, r0 + out);
    grad.addColorStop(0, vizCol(1, 0.9));
    grad.addColorStop(1, vizCol(0, 0.95));
    g.strokeStyle = grad;
    g.beginPath();
    for (let i = 0; i < slots; i++) {
      const v = VIZ.print.vals[i];
      if (!v) continue;
      const a = (i / slots) * Math.PI * 2 - Math.PI / 2;
      g.moveTo(b.cx + Math.cos(a) * (r0 - v * inn), b.cy + Math.sin(a) * (r0 - v * inn));
      g.lineTo(b.cx + Math.cos(a) * (r0 + v * out), b.cy + Math.sin(a) * (r0 + v * out));
    }
    g.stroke();
    const a = pos * Math.PI * 2 - Math.PI / 2;
    g.fillStyle = '#fff';
    g.beginPath();
    g.arc(b.cx + Math.cos(a) * r0, b.cy + Math.sin(a) * r0, 3.5 * dpr, 0, Math.PI * 2);
    g.fill();
  },
  // The spectrum bent round into a flower: three layers (the spectrum mirrored round each), turning
  // different ways.
  freaqy(g, w, h, dpr, now, b) {
    const n = 48;
    const lv = vizLevels(n);
    const pts = n * 2;
    const kx = Math.min(1.6, b.rx / b.R);
    const ky = Math.min(1.6, b.ry / b.R);
    g.globalCompositeOperation = 'lighter';
    g.lineJoin = 'round';
    g.lineWidth = 1.6 * dpr;
    for (let layer = 0; layer < 3; layer++) {
      const rot = now * 0.00025 * (layer + 1) * (layer === 1 ? -1 : 1);
      const sc = 1 - layer * 0.22;
      g.beginPath();
      for (let i = 0; i <= pts; i++) {
        const k = i % pts;
        const a = (k / pts) * Math.PI * 2 + rot;
        const r = b.R * sc * (0.45 + lv[k < n ? k : pts - 1 - k] * 0.6);
        if (i) g.lineTo(b.cx + Math.cos(a) * r * kx, b.cy + Math.sin(a) * r * ky); else g.moveTo(b.cx + Math.cos(a) * r * kx, b.cy + Math.sin(a) * r * ky);
      }
      g.closePath();
      g.fillStyle = vizMix(layer / 2, 0.14);
      g.fill();
      g.strokeStyle = vizMix(layer / 2, 0.8);
      g.stroke();
    }
    g.globalCompositeOperation = 'source-over';
  },
  // A web of twelve spokes and seven rings whose threads tremble with their part of the spectrum.
  spiderweb(g, w, h, dpr, now, b) {
    const spokes = 12;
    const rings = 7;
    const lv = vizLevels(spokes);
    const sway = Math.sin(now * 0.0003) * 0.05;
    const pt = (s, ring) => {
      const a = (s / spokes) * Math.PI * 2 - Math.PI / 2 + sway;
      const r = 0.97 * (ring / rings) * (1 + lv[s] * 0.28 * Math.sin(now * 0.006 + ring * 0.9 + s));
      return [b.cx + Math.cos(a) * r * b.rx, b.cy + Math.sin(a) * r * b.ry];
    };
    g.lineWidth = 1.2 * dpr;
    g.strokeStyle = vizMix(0, 0.35);
    g.beginPath();
    for (let s = 0; s < spokes; s++) { const [x, y] = pt(s, rings); g.moveTo(b.cx, b.cy); g.lineTo(x, y); }
    g.stroke();
    const all = vizAvg(lv, 0, spokes);
    for (let ring = 1; ring <= rings; ring++) {
      g.strokeStyle = vizMix(ring / rings, 0.35 + all * 0.6);
      g.lineWidth = (1 + ring * 0.12) * dpr;
      g.beginPath();
      let [px, py] = pt(0, ring);
      g.moveTo(px, py);
      for (let s = 1; s <= spokes; s++) {
        const [x, y] = pt(s % spokes, ring);
        // Threads sag a little towards the middle.
        g.quadraticCurveTo(b.cx + ((px + x) / 2 - b.cx) * 0.9, b.cy + ((py + y) / 2 - b.cy) * 0.9, x, y);
        [px, py] = [x, y];
      }
      g.stroke();
    }
  },
  // A grid of squares like a waffle, pulsing out from the middle: bass at the centre, treble at the
  // corners.
  waffles(g, w, h, dpr, now, b) {
    const n = 9;
    const lv = vizLevels(n);
    // Square cells, as many as fill the space (an odd number each way, so one sits in the middle).
    const step = (Math.min(b.rx, b.ry) * 2) / n;
    const odd = (k) => Math.max(1, Math.floor(k) - (Math.floor(k) % 2 ? 0 : 1));
    const cols = odd((b.rx * 2) / step);
    const rows = odd((b.ry * 2) / step);
    const ci = (cols - 1) / 2;
    const cj = (rows - 1) / 2;
    const far = ci + cj || 1;
    const x0 = b.cx - (cols * step) / 2;
    const y0 = b.cy - (rows * step) / 2;
    for (let i = 0; i < cols; i++) {
      for (let j = 0; j < rows; j++) {
        const d = Math.min(n - 1, Math.round(((Math.abs(i - ci) + Math.abs(j - cj)) / far) * (n - 1)));
        const v = lv[d];
        const s = step * (0.3 + v * 0.62);
        g.fillStyle = vizMix(d / (n - 1), 0.25 + v * 0.7);
        g.beginPath();
        g.roundRect(x0 + i * step + (step - s) / 2, y0 + j * step + (step - s) / 2, s, s, s * 0.22);
        g.fill();
      }
    }
  },
  // A trellis: two sets of crossing diagonal lines, each one bowing with its band.
  tralis(g, w, h, dpr, now, b) {
    const n = 10;
    const lv = vizLevels(n);
    // Drawn as a square turned 45° (a diamond), then stretched to fill the space.
    const side = Math.SQRT2 * 0.98;
    const step = side / n;
    const pts = 40;
    const at = (x, y, dir) => [b.cx + (x - y * dir) * Math.SQRT1_2 * b.rx, b.cy + (x * dir + y) * Math.SQRT1_2 * b.ry];
    g.globalCompositeOperation = 'lighter';
    g.lineWidth = 1.5 * dpr;
    for (const dir of [1, -1]) {
      for (let k = 0; k < n; k++) {
        const x = (-0.5 + (k + 0.5) / n) * side;
        g.strokeStyle = vizMix(k / (n - 1), 0.3 + lv[k] * 0.6);
        g.beginPath();
        for (let p = 0; p <= pts; p++) {
          const u = p / pts;
          const dx = Math.sin(u * Math.PI * 3 + now * 0.003 * dir + k) * lv[k] * step * 0.9 * Math.sin(u * Math.PI);
          const [px, py] = at(x + dx, (u - 0.5) * side, dir);
          if (p) g.lineTo(px, py); else g.moveTo(px, py);
        }
        g.stroke();
      }
    }
    g.globalCompositeOperation = 'source-over';
  },

  /* ----- shapes ----- */
  // Neon rings sent out from a glowing core on each beat, fading as they spread.
  neutrona(g, w, h, dpr, now, b) {
    const [bass] = vizThree();
    const st = vizState(() => ({ rings: [], last: 0 }));
    if (vizBeat(now) || now - st.last > 900) { st.rings.push({ at: now, t: Math.random() }); st.last = now; }
    st.rings = st.rings.filter((r) => now - r.at < 1800);
    g.globalCompositeOperation = 'lighter';
    for (const r of st.rings) {
      const age = (now - r.at) / 1800;
      const fade = (1 - age) ** 1.5;
      for (const [lw, al] of [[14, 0.12], [5, 0.35], [2, 0.9]]) {
        g.lineWidth = lw * dpr;
        g.strokeStyle = vizMix(r.t, fade * al);
        g.beginPath();
        g.ellipse(b.cx, b.cy, b.rx * (0.12 + age * 1.5), b.ry * (0.12 + age * 1.5), 0, 0, Math.PI * 2);
        g.stroke();
      }
    }
    const cr = b.R * (0.17 + bass * 0.22) * 2.2;
    const gr = g.createRadialGradient(b.cx, b.cy, 0, b.cx, b.cy, cr);
    gr.addColorStop(0, vizCol(1, 0.9));
    gr.addColorStop(0.4, vizCol(0, 0.5));
    gr.addColorStop(1, vizCol(0, 0));
    g.fillStyle = gr;
    g.fillRect(b.cx - cr, b.cy - cr, cr * 2, cr * 2);
    g.globalCompositeOperation = 'source-over';
  },
  // Three throwing stars, one inside another, spinning faster as the music gets busier; their
  // points reach out with the bass, mids and treble.
  shuriken(g, w, h, dpr, now, b) {
    const three = vizThree();
    const st = vizState(() => ({ rot: [0, 0, 0] }));
    const busy = (three[0] + three[1] + three[2]) / 3;
    [[4, 1], [6, 0.66], [8, 0.38]].forEach(([pts, size], i) => {
      st.rot[i] += VIZ.dt * (0.4 + busy * 5) * (i % 2 ? -1 : 1);
      const outer = b.R * size * (1 + three[i] * 0.4);
      const inner = outer * 0.32;
      g.beginPath();
      for (let k = 0; k < pts * 2; k++) {
        const r = k % 2 ? inner : outer;
        const a = (k / (pts * 2)) * Math.PI * 2 + st.rot[i];
        if (k) g.lineTo(b.cx + Math.cos(a) * r, b.cy + Math.sin(a) * r); else g.moveTo(b.cx + Math.cos(a) * r, b.cy + Math.sin(a) * r);
      }
      g.closePath();
      const gr = g.createRadialGradient(b.cx, b.cy, inner * 0.3, b.cx, b.cy, outer);
      gr.addColorStop(0, vizMix(i / 2, 0.85));
      gr.addColorStop(1, vizMix(i / 2, 0.25));
      g.fillStyle = gr;
      g.fill();
      g.strokeStyle = vizMix(i / 2, 0.95);
      g.lineWidth = 1.4 * dpr;
      g.stroke();
    });
    g.globalCompositeOperation = 'destination-out';
    g.beginPath();
    g.arc(b.cx, b.cy, b.R * 0.07, 0, Math.PI * 2);
    g.fill();
    g.globalCompositeOperation = 'source-over';
  },
  // A blob that wobbles and stretches with the music, its nucleus drifting inside it.
  amoeba(g, w, h, dpr, now, b) {
    const lv = vizLevels(12);
    const pts = 120;
    g.beginPath();
    for (let i = 0; i <= pts; i++) {
      const a = (i / pts) * Math.PI * 2;
      let r = 1;
      for (let k = 2; k <= 7; k++) r += ((0.05 + lv[k + (k > 5 ? 4 : 0)] * 0.22) / (k * 0.6)) * Math.sin(k * a + now * 0.0006 * (k % 2 ? 1 : -1) * (1 + k * 0.2) + k);
      r *= 0.84;
      if (i) g.lineTo(b.cx + Math.cos(a) * r * b.rx, b.cy + Math.sin(a) * r * b.ry); else g.moveTo(b.cx + Math.cos(a) * r * b.rx, b.cy + Math.sin(a) * r * b.ry);
    }
    g.closePath();
    const gr = g.createRadialGradient(b.cx, b.cy, 0, b.cx, b.cy, Math.max(b.rx, b.ry));
    gr.addColorStop(0, vizCol(1, 0.5));
    gr.addColorStop(1, vizCol(0, 0.3));
    g.fillStyle = gr;
    g.fill();
    g.strokeStyle = vizCol(0, 0.9);
    g.lineWidth = 2.5 * dpr;
    g.stroke();
    const nr = b.R * (0.15 + VIZ.bass * 0.12);
    const nx = b.cx + Math.sin(now * 0.0005) * b.R * 0.15;
    const ny = b.cy + Math.cos(now * 0.0004) * b.R * 0.12;
    const ng = g.createRadialGradient(nx, ny, 0, nx, ny, nr);
    ng.addColorStop(0, vizCol(1, 0.9));
    ng.addColorStop(1, vizCol(0, 0.15));
    g.fillStyle = ng;
    g.beginPath();
    g.arc(nx, ny, nr, 0, Math.PI * 2);
    g.fill();
  },
  // The waveform drawn round a circle, and each moment's drawing drifting outwards and fading, so
  // the past spreads away like something being forgotten.
  amnesiac(g, w, h, dpr, now, b) {
    const k = vizBuf(w, h);
    if (!VIZ.tmp || VIZ.tmp.width !== w || VIZ.tmp.height !== h) VIZ.tmp = Object.assign(document.createElement('canvas'), { width: w, height: h });
    const tg = VIZ.tmp.getContext('2d');
    tg.clearRect(0, 0, w, h);
    tg.drawImage(k.c, 0, 0);
    k.g.clearRect(0, 0, w, h);
    const z = 1.035;
    k.g.globalAlpha = 0.9;
    k.g.drawImage(VIZ.tmp, b.cx - b.cx * z, b.cy - b.cy * z, w * z, h * z);
    k.g.globalAlpha = 1;
    VIZ.analyser.getByteTimeDomainData(VIZ.wave);
    const d = VIZ.wave;
    const pts = 128;
    const at = (i) => (d[Math.floor(((i % pts) / pts) * (d.length - 1))] - 128) / 128;
    let peak = 0.05;
    for (let i = 0; i < pts; i++) peak = Math.max(peak, Math.abs(at(i)));
    VIZ.gain = VIZ.gain * 0.95 + Math.min(4, 0.8 / peak) * 0.05;
    k.g.beginPath();
    for (let i = 0; i <= pts; i++) {
      const a = (i / pts) * Math.PI * 2 - Math.PI / 2;
      const r = 0.42 + at(i) * 0.24 * VIZ.gain;
      if (i) k.g.lineTo(b.cx + Math.cos(a) * r * b.rx, b.cy + Math.sin(a) * r * b.ry); else k.g.moveTo(b.cx + Math.cos(a) * r * b.rx, b.cy + Math.sin(a) * r * b.ry);
    }
    k.g.strokeStyle = vizMix((Math.sin(now * 0.0004) + 1) / 2, 0.95);
    k.g.lineWidth = 2 * dpr;
    k.g.stroke();
    g.drawImage(k.c, 0, 0);
  },
  // A string of dark, glossy pearls (and a smaller one inside it, turning the other way), each
  // swelling with its band.
  pearls(g, w, h, dpr, now, b) {
    const n = 18;
    const lv = vizLevels(n);
    const [h0, s0] = VIZ.colors[0];
    g.strokeStyle = 'rgba(255, 255, 255, 0.14)';
    g.lineWidth = dpr;
    g.beginPath();
    g.ellipse(b.cx, b.cy, b.rx * 0.86, b.ry * 0.86, 0, 0, Math.PI * 2);
    g.stroke();
    for (const [inner, dir, ring, count] of [[false, 1, 0.86, n], [true, -1, 0.5, 9]]) {
      for (let i = 0; i < count; i++) {
        const v = lv[inner ? i * 2 : i];
        const a = (i / count) * Math.PI * 2 + now * 0.00012 * dir;
        const x = b.cx + Math.cos(a) * b.rx * ring;
        const y = b.cy + Math.sin(a) * b.ry * ring;
        const r = b.R * (inner ? 0.085 : 0.1) * (0.75 + v * 0.8);
        const gr = g.createRadialGradient(x - r * 0.35, y - r * 0.4, r * 0.05, x, y, r);
        gr.addColorStop(0, 'rgba(255, 255, 255, 0.95)');
        gr.addColorStop(0.25, `hsla(${(h0 + i * 9) % 360}, ${Math.min(70, s0)}%, ${Math.round(40 + v * 25)}%, 0.95)`);
        gr.addColorStop(1, `hsla(${h0}, ${Math.min(50, s0)}%, 10%, 0.95)`);
        g.fillStyle = gr;
        g.beginPath();
        g.arc(x, y, r, 0, Math.PI * 2);
        g.fill();
      }
    }
  },
  // A mirror ball turning on its string, its facets flashing with the treble and throwing spots
  // of light around.
  disco(g, w, h, dpr, now, b) {
    const [, mid, treb] = vizThree();
    const st = vizState(() => ({ rot: 0 }));
    st.rot += VIZ.dt * (0.35 + mid * 1.2);
    const R = b.R * 0.8;
    const { cx, cy } = b;
    const hue = VIZ.colors[0][0];
    g.strokeStyle = 'rgba(255, 255, 255, 0.35)';
    g.lineWidth = 1.5 * dpr;
    g.beginPath();
    g.moveTo(cx, 0);
    g.lineTo(cx, cy - R);
    g.stroke();
    g.globalCompositeOperation = 'lighter';
    for (let i = 0; i < 26; i++) {
      const lon = i * 2.39996 + st.rot;
      const vis = Math.cos(lon);
      if (vis < 0) continue;
      const lat = Math.sin(i * 12.9898) * 1.2;
      g.fillStyle = vizMix((i % 5) / 4, (0.25 + treb * 0.6) * vis);
      g.beginPath();
      g.arc(cx + Math.sin(lon) * b.rx * 1.05, cy + lat * b.ry * 0.85, (2.5 + vis * 4 + treb * 5) * dpr, 0, Math.PI * 2);
      g.fill();
    }
    g.globalCompositeOperation = 'source-over';
    g.fillStyle = `hsl(${hue}, 12%, 14%)`;
    g.beginPath();
    g.arc(cx, cy, R, 0, Math.PI * 2);
    g.fill();
    const rows = 12;
    const cols = 24;
    const fs = ((Math.PI * R) / rows) * 0.86;
    for (let r = 0; r < rows; r++) {
      const lat = -Math.PI / 2 + ((r + 0.5) / rows) * Math.PI;
      const cl = Math.cos(lat);
      const y = cy + Math.sin(lat) * R;
      for (let c = 0; c < cols; c++) {
        const lon = (c / cols) * Math.PI * 2 + st.rot;
        const z = Math.cos(lon) * cl;
        if (z <= 0.02) continue;
        const light = Math.max(0, -Math.sin(lon) * 0.4 * cl - Math.sin(lat) * 0.5 + z * 0.5);
        const flash = Math.sin(c * 7.1 + r * 3.7 + now * 0.004) > 0.93 - treb * 0.2 ? 0.6 + treb * 0.4 : 0;
        g.fillStyle = `hsl(${hue}, 22%, ${Math.round(Math.min(95, 22 + light * 55 + flash * 45))}%)`;
        const fw = ((Math.PI * 2 * R * cl) / cols) * Math.max(0.12, Math.cos(lon)) * 0.86;
        const fh = fs * Math.max(0.25, cl);
        g.fillRect(cx + Math.sin(lon) * cl * R - fw / 2, y - fh / 2, fw, fh);
      }
    }
  },
  // A record turning on a turntable, nudged by the bass like a DJ's hand; the tonearm moves in
  // towards the label as the song goes on.
  scratch(g, w, h, dpr, now, b) {
    const [bass, , treb] = vizThree();
    const st = vizState(() => ({ a: 0 }));
    const playing = !P.audio.paused;
    if (playing) st.a += VIZ.dt * (33.3 / 60) * Math.PI * 2 + Math.sin(now * 0.025) * bass * bass * 0.12;
    const R = b.R * 0.95;
    const { cx, cy } = b;
    g.fillStyle = 'rgba(8, 8, 10, 0.92)';
    g.beginPath();
    g.arc(cx, cy, R, 0, Math.PI * 2);
    g.fill();
    g.strokeStyle = 'rgba(255, 255, 255, 0.06)';
    g.lineWidth = dpr;
    g.beginPath();
    for (let r = R * 0.38; r < R * 0.97; r += R * 0.025) { g.moveTo(cx + r, cy); g.arc(cx, cy, r, 0, Math.PI * 2); }
    g.stroke();
    // Light catching the grooves, turning with the record.
    g.save();
    g.beginPath();
    g.arc(cx, cy, R * 0.97, 0, Math.PI * 2);
    g.arc(cx, cy, R * 0.36, 0, Math.PI * 2, true);
    g.clip();
    for (const off of [0, Math.PI]) {
      g.fillStyle = `rgba(255, 255, 255, ${0.07 + treb * 0.08})`;
      g.beginPath();
      g.moveTo(cx, cy);
      g.arc(cx, cy, R, st.a + off - 0.18, st.a + off + 0.18);
      g.closePath();
      g.fill();
    }
    g.restore();
    g.fillStyle = vizCol(0, 1);
    g.beginPath();
    g.arc(cx, cy, R * 0.33, 0, Math.PI * 2);
    g.fill();
    g.strokeStyle = vizCol(1, 0.9);
    g.lineWidth = 2 * dpr;
    g.beginPath();
    g.arc(cx, cy, R * 0.25, 0, Math.PI * 2);
    g.stroke();
    g.strokeStyle = 'rgba(255, 255, 255, 0.55)';
    g.beginPath();
    g.moveTo(cx + Math.cos(st.a) * R * 0.06, cy + Math.sin(st.a) * R * 0.06);
    g.lineTo(cx + Math.cos(st.a) * R * 0.3, cy + Math.sin(st.a) * R * 0.3);
    g.stroke();
    g.fillStyle = '#ddd';
    g.beginPath();
    g.arc(cx, cy, R * 0.025, 0, Math.PI * 2);
    g.fill();
    const d = trackDuration();
    const pos = d ? Math.min(1, (P.audio.currentTime || 0) / d) : 0;
    const nr = R * (0.92 - pos * 0.52);
    const nx = cx + Math.cos(-0.35) * nr;
    const ny = cy + Math.sin(-0.35) * nr;
    const px = cx + R * 0.95;
    const py = cy - R * 0.9;
    g.strokeStyle = 'rgba(225, 225, 230, 0.92)';
    g.lineWidth = 4 * dpr;
    g.lineCap = 'round';
    g.beginPath();
    g.moveTo(px, py);
    g.lineTo(nx, ny);
    g.stroke();
    g.fillStyle = 'rgba(225, 225, 230, 0.95)';
    g.beginPath();
    g.arc(px, py, 7 * dpr, 0, Math.PI * 2);
    g.fill();
  },
  // A retro horizon: a striped sun sinking behind mountains drawn by the spectrum, and a grid
  // rushing towards you faster as the music gets busier.
  retrospect(g, w, h, dpr, now, b) {
    const n = 32;
    const lv = vizLevels(n);
    const st = vizState(() => ({ z: 0 }));
    st.z = (st.z + VIZ.dt * (0.25 + vizAvg(lv, 0, n) * 2.2)) % 1;
    const hor = b.cy + b.R * 0.15;
    const x0 = b.cx - b.span;
    const wid = b.span * 2;
    const sr = b.R * 0.62;
    const sy = hor - sr * 0.35;
    const sg = g.createLinearGradient(0, sy - sr, 0, sy + sr);
    sg.addColorStop(0, vizCol(1, 1));
    sg.addColorStop(1, vizCol(0, 1));
    g.fillStyle = sg;
    g.beginPath();
    g.arc(b.cx, sy, sr * (0.95 + VIZ.bass * 0.08), 0, Math.PI * 2);
    g.fill();
    g.globalCompositeOperation = 'destination-out';
    for (let i = 0; i < 6; i++) g.fillRect(b.cx - sr * 1.1, sy + sr * (0.05 + i * 0.16), sr * 2.2, sr * (0.03 + i * 0.012));
    g.fillRect(0, hor, w, h - hor);
    g.globalCompositeOperation = 'source-over';
    const bottom = Math.min(h, b.cy + b.R * 1.3);
    g.strokeStyle = vizCol(0, 0.75);
    g.lineWidth = 1.2 * dpr;
    g.beginPath();
    for (let k = -10; k <= 10; k++) {
      g.moveTo(b.cx + k * (wid / 20) * 0.15, hor);
      g.lineTo(b.cx + k * (wid / 20) * 1.6, bottom);
    }
    g.stroke();
    for (let i = 0; i < 10; i++) {
      const zz = (i + st.z) / 10;
      g.strokeStyle = vizCol(0, 0.15 + zz * 0.7);
      g.beginPath();
      const y = hor + (bottom - hor) * zz * zz;
      g.moveTo(x0, y);
      g.lineTo(x0 + wid, y);
      g.stroke();
    }
    const [h0, s0] = VIZ.colors[0];
    g.beginPath();
    g.moveTo(x0, hor);
    for (let i = 0; i <= 64; i++) {
      const u = i / 64;
      const d = Math.abs(u - 0.5) * 2;
      const v = lv[Math.min(n - 1, Math.floor(d * (n - 1)))];
      g.lineTo(x0 + u * wid, hor - (0.12 + v * 0.6) * b.R * 0.6 * (0.35 + d));
    }
    g.lineTo(x0 + wid, hor);
    g.closePath();
    g.fillStyle = `hsla(${h0}, ${Math.min(60, s0)}%, 8%, 0.94)`;
    g.fill();
    g.strokeStyle = vizCol(0, 0.9);
    g.lineWidth = 1.3 * dpr;
    g.stroke();
  },
  // A spiral galaxy of stars turning round a glowing core, faster with the bass, twinkling with the
  // treble.
  galaxy(g, w, h, dpr, now, b) {
    const [bass, mid, treb] = vizThree();
    const groups = 4;
    const st = vizState(() => ({
      rot: 0,
      stars: Array.from({ length: 500 }, (_, i) => {
        const d = Math.pow(Math.random(), 0.7);
        return { arm: i % 2, d, off: (Math.random() - 0.5) * (0.9 - d * 0.5), s: Math.random(), tw: Math.random() * 6.28, grp: Math.min(groups - 1, Math.floor(d * groups)) };
      }),
    }));
    st.rot += VIZ.dt * (0.12 + (bass + mid) * 0.9);
    const cr = b.R * (0.32 + bass * 0.22);
    const gr = g.createRadialGradient(b.cx, b.cy, 0, b.cx, b.cy, cr);
    gr.addColorStop(0, vizCol(1, 0.85));
    gr.addColorStop(1, vizCol(0, 0));
    g.fillStyle = gr;
    g.fillRect(b.cx - cr, b.cy - cr, cr * 2, cr * 2);
    for (let grp = 0; grp < groups; grp++) {
      g.fillStyle = vizMix(1 - grp / (groups - 1), 1);
      for (const s of st.stars) {
        if (s.grp !== grp) continue;
        const a = s.arm * Math.PI + s.d * 4.2 + s.off + st.rot;
        g.globalAlpha = Math.min(1, 0.3 + 0.7 * (0.5 + 0.5 * Math.sin(now * 0.004 + s.tw)) * (0.3 + treb));
        const sz = dpr * (1.4 + s.s * 2.2 + treb * 1.5);
        g.fillRect(b.cx + Math.cos(a) * s.d * b.rx * 1.1 - sz / 2, b.cy + Math.sin(a) * s.d * b.ry * 0.85 - sz / 2, sz, sz);
      }
    }
    g.globalAlpha = 1;
  },

  /* ----- colour and light ----- */
  // Soft blobs rising and sinking like a lava lamp, swelling with the bass, mids and treble.
  lava(g, w, h, dpr, now, b) {
    const three = vizThree();
    const blobs = 7;
    g.globalCompositeOperation = 'lighter';
    for (let i = 0; i < blobs; i++) {
      const t = now * (0.00009 + i * 0.000013) + i * 1.7;
      const x = b.cx + Math.sin(t * 1.3 + i) * b.rx * 0.72;
      const y = b.cy + Math.sin(t) * b.ry * 0.9;
      const r = b.R * (0.42 + 0.12 * Math.sin(t * 2.1 + i) + three[i % 3] * 0.4);
      const gr = g.createRadialGradient(x, y, 0, x, y, r);
      gr.addColorStop(0, vizMix(i / (blobs - 1), 0.75));
      gr.addColorStop(0.5, vizMix(i / (blobs - 1), 0.45));
      gr.addColorStop(1, vizMix(i / (blobs - 1), 0));
      g.fillStyle = gr;
      g.fillRect(x - r, y - r, r * 2, r * 2);
    }
    g.globalCompositeOperation = 'source-over';
  },
  // Curtains of northern lights, rising and rippling with the spectrum.
  aurora(g, w, h, dpr, now, b) {
    const n = 24;
    const lv = vizLevels(n);
    const x0 = b.cx - b.span * 1.1;
    const wid = b.span * 2.2;
    const pts = 60;
    g.globalCompositeOperation = 'lighter';
    for (let k = 0; k < 3; k++) {
      const base = b.cy + b.ry * (0.45 - k * 0.14);
      const yAt = (u) => base + Math.sin(u * 5 + now * 0.0005 * (k + 1) + k * 2) * b.ry * 0.12 + Math.sin(u * 11 - now * 0.0009) * b.ry * 0.04;
      const grad = g.createLinearGradient(0, base + b.ry * 0.1, 0, base - b.ry * 1.8);
      grad.addColorStop(0, vizMix(k / 2, 0));
      grad.addColorStop(0.1, vizMix(k / 2, 0.55));
      grad.addColorStop(0.45, vizMix(1 - k / 2, 0.25));
      grad.addColorStop(1, vizMix(1 - k / 2, 0));
      g.fillStyle = grad;
      g.beginPath();
      for (let p = 0; p <= pts; p++) {
        const u = p / pts;
        const top = yAt(u) - b.ry * (0.55 + lv[Math.min(n - 1, Math.floor(u * n))] * 1.1) * Math.sin(u * Math.PI);
        if (p) g.lineTo(x0 + u * wid, top); else g.moveTo(x0 + u * wid, top);
      }
      for (let p = pts; p >= 0; p--) g.lineTo(x0 + (p / pts) * wid, yAt(p / pts));
      g.closePath();
      g.fill();
    }
    g.globalCompositeOperation = 'source-over';
  },
  // Three soft-edged fields of colour stacked like a Rothko painting, breathing with the bass, mids
  // and treble.
  rothko(g, w, h, dpr, now, b) {
    const [bass, mid, treb] = vizThree();
    const x0 = b.cx - b.span * 0.88;
    const wid = b.span * 1.76;
    const tall = b.ry * 1.9;
    const parts = [[0.42 + bass * 0.12, 0, bass], [0.18 + mid * 0.05, 0.5, mid], [0.4 - bass * 0.12, 1, treb]];
    const sum = parts.reduce((s, p) => s + p[0], 0);
    let y = b.cy - tall / 2;
    for (const [part, t, v] of parts) {
      const hh = (tall * part) / sum;
      // Painted a few times, each a little smaller, for soft edges.
      for (let layer = 0; layer < 5; layer++) {
        const ins = (4 - layer) * 3 * dpr + 2 * dpr;
        g.fillStyle = vizMix(t, 0.12 + v * 0.1);
        g.fillRect(x0 + ins, y + ins + 3 * dpr, wid - ins * 2, hh - ins * 2 - 6 * dpr);
      }
      y += hh;
    }
  },
  // Cells flowing along winding vessels, faster with the bass.
  bloodstream(g, w, h, dpr, now, b) {
    const [bass, mid] = vizThree();
    const lanes = 5;
    const st = vizState(() => ({ cells: Array.from({ length: 46 }, (_, i) => ({ lane: i % lanes, x: Math.random(), sp: 0.7 + Math.random() * 0.6, sz: 0.8 + Math.random() * 0.5, t: Math.random() })) }));
    const x0 = b.cx - b.span * 1.05;
    const wid = b.span * 2.1;
    const yAt = (lane, u) => b.cy + (lane - (lanes - 1) / 2) * b.ry * 0.36 + Math.sin(u * Math.PI * 2.4 + now * 0.0007 + lane * 0.8) * b.ry * 0.2;
    g.strokeStyle = vizCol(0, 0.18);
    g.lineWidth = 6 * dpr;
    for (const wall of [-0.6, lanes - 0.4]) {
      g.beginPath();
      for (let p = 0; p <= 50; p++) { const u = p / 50; if (p) g.lineTo(x0 + u * wid, yAt(wall, u)); else g.moveTo(x0 + u * wid, yAt(wall, u)); }
      g.stroke();
    }
    const speed = 0.05 + bass * 0.9 + mid * 0.3;
    for (const c of st.cells) {
      c.x += VIZ.dt * speed * c.sp * 0.5;
      if (c.x > 1.05) c.x -= 1.1;
      const x = x0 + c.x * wid;
      const y = yAt(c.lane, c.x);
      const r = b.R * 0.075 * c.sz * (1 + bass * 0.35);
      g.save();
      g.translate(x, y);
      g.rotate(Math.atan2(yAt(c.lane, c.x + 0.01) - y, wid * 0.01));
      g.fillStyle = vizMix(c.t, 0.85);
      g.beginPath();
      g.ellipse(0, 0, r * 1.25, r, 0, 0, Math.PI * 2);
      g.fill();
      g.fillStyle = 'rgba(0, 0, 0, 0.22)';
      g.beginPath();
      g.ellipse(0, 0, r * 0.55, r * 0.42, 0, 0, Math.PI * 2);
      g.fill();
      g.restore();
    }
  },
  // Points of light circling at the speed of their band, leaving fading trails.
  trails(g, w, h, dpr, now, b) {
    const n = 16;
    const lv = vizLevels(n);
    const k = vizBuf(w, h, 0.07);
    const st = vizState(() => ({ ps: Array.from({ length: 64 }, (_, i) => ({ band: i % n, a: Math.random() * 6.28, r: 0.25 + Math.random() * 0.75, dir: i % 2 ? 1 : -1 })) }));
    for (const p of st.ps) {
      const v = lv[p.band];
      p.a += VIZ.dt * (0.3 + v * 3.2) * p.dir;
      const rr = p.r * (0.85 + v * 0.3);
      k.g.fillStyle = vizMix(p.band / (n - 1), 0.85);
      k.g.beginPath();
      k.g.arc(b.cx + Math.cos(p.a) * rr * b.rx, b.cy + Math.sin(p.a) * rr * b.ry, dpr * (1.5 + v * 3.5), 0, Math.PI * 2);
      k.g.fill();
    }
    g.drawImage(k.c, 0, 0);
  },
  // Clouds of vapour puffed out from below, more and faster with the bass, swaying as they rise.
  vape(g, w, h, dpr, now, b) {
    const [bass] = vizThree();
    const st = vizState(() => ({ puffs: [], due: 0 }));
    st.due = Math.min(3, st.due + VIZ.dt * (8 + bass * 30));
    while (st.due >= 1 && st.puffs.length < 90) {
      st.due -= 1;
      st.puffs.push({ at: now, x: (Math.random() - 0.5) * 0.25, vx: (Math.random() - 0.5) * 0.18, vy: 0.22 + Math.random() * 0.2, t: Math.random(), life: 2600 + Math.random() * 1600 });
    }
    st.puffs = st.puffs.filter((p) => now - p.at < p.life);
    g.globalCompositeOperation = 'lighter';
    for (const p of st.puffs) {
      const age = (now - p.at) / 1000;
      const f = (now - p.at) / p.life;
      const x = b.cx + (p.x + p.vx * age + Math.sin(age * 1.4 + p.t * 6) * 0.06) * b.rx * 1.6;
      const y = b.cy + b.ry * 1.05 - p.vy * age * b.ry * 1.2;
      const r = b.R * (0.12 + f * 0.8);
      const a = 0.32 * Math.sin(Math.PI * Math.min(1, f * 1.4));
      const gr = g.createRadialGradient(x, y, 0, x, y, r);
      gr.addColorStop(0, vizMix(p.t, a));
      gr.addColorStop(1, vizMix(p.t, 0));
      g.fillStyle = gr;
      g.fillRect(x - r, y - r, r * 2, r * 2);
    }
    g.globalCompositeOperation = 'source-over';
  },
  // Brushes painting thick strokes that wander about, broader and quicker with the music; the
  // painting slowly fades.
  hyperpaint(g, w, h, dpr, now, b) {
    const k = vizBuf(w, h, 0.012);
    const [bass, mid, treb] = vizThree();
    const st = vizState(() => ({ br: Array.from({ length: 5 }, (_, i) => ({ x: b.cx, y: b.cy, a: i * 1.26, t: i / 4 })) }));
    const busy = (bass + mid + treb) / 3;
    k.g.lineCap = 'round';
    for (const p of st.br) {
      p.a += VIZ.dt * Math.sin(now * 0.0007 + p.t * 9) * 2.4;
      const sp = b.R * VIZ.dt * (0.35 + busy * 2.2);
      const nx = p.x + Math.cos(p.a) * sp;
      const ny = p.y + Math.sin(p.a) * sp;
      // Near the edge, turn back towards the middle.
      if (Math.hypot((nx - b.cx) / b.rx, (ny - b.cy) / b.ry) > 1.1) p.a = Math.atan2(b.cy - ny, b.cx - nx) + (Math.random() - 0.5);
      k.g.strokeStyle = vizMix(p.t, 0.55);
      k.g.lineWidth = dpr * (3 + busy * 26 + bass * 10);
      k.g.beginPath();
      k.g.moveTo(p.x, p.y);
      k.g.lineTo(nx, ny);
      k.g.stroke();
      p.x = nx;
      p.y = ny;
    }
    if (vizBeat(now)) {
      // A splash of paint on the beat.
      const p = st.br[Math.floor(Math.random() * st.br.length)];
      k.g.fillStyle = vizMix(p.t, 0.7);
      for (let i = 0; i < 6; i++) {
        k.g.beginPath();
        k.g.arc(p.x + (Math.random() - 0.5) * b.R * 0.4, p.y + (Math.random() - 0.5) * b.R * 0.4, dpr * (2 + Math.random() * 6), 0, Math.PI * 2);
        k.g.fill();
      }
    }
    g.drawImage(k.c, 0, 0);
  },
};
// The two visualizer colours mixed: 0 the first, 1 the second.
function vizMix(t, alpha) {
  const [h1, s1, l1] = VIZ.colors[0];
  const [h2, s2, l2] = VIZ.colors[1];
  let dh = h2 - h1;
  if (dh > 180) dh -= 360;
  if (dh < -180) dh += 360;
  return `hsla(${Math.round((h1 + dh * t + 360) % 360)}, ${Math.round(s1 + (s2 - s1) * t)}%, ${Math.round(l1 + (l2 - l1) * t)}%, ${alpha})`;
}
const vizAvg = (lv, a, z) => { let s = 0; for (let i = a; i < z; i++) s += lv[i]; return s / Math.max(1, z - a); };
// Bass, mids and treble (0..1). (A visualizer that uses this reads no other number of bands.)
function vizThree() {
  const lv = vizLevels(24);
  return [vizAvg(lv, 0, 6), vizAvg(lv, 6, 15), vizAvg(lv, 15, 24)];
}
// What a visualizer keeps between frames (particles, rotation...): made afresh when it's picked.
function vizState(make) {
  if (VIZ.stateFor !== VIZ.mode) { VIZ.state = make(); VIZ.stateFor = VIZ.mode; }
  return VIZ.state;
}
// A canvas that keeps its drawing from frame to frame (for trails), fading it by `fade` each time;
// started afresh when the size or the visualizer changes.
function vizBuf(w, h, fade = 0) {
  let k = VIZ.buf;
  if (!k || k.c.width !== w || k.c.height !== h || k.mode !== VIZ.mode) {
    const c = Object.assign(document.createElement('canvas'), { width: w, height: h });
    k = VIZ.buf = { c, g: c.getContext('2d'), mode: VIZ.mode };
  }
  if (fade) {
    k.g.globalCompositeOperation = 'destination-out';
    k.g.fillStyle = `rgba(0, 0, 0, ${fade})`;
    k.g.fillRect(0, 0, w, h);
    k.g.globalCompositeOperation = 'source-over';
  }
  return k;
}
// Peak marks over bars: pushed up by the bar, held a third of a second, then falling faster and
// faster (the hold time runs on below zero as the time spent falling).
function vizPeaks(st, lv) {
  for (let i = 0; i < lv.length; i++) {
    if (lv[i] >= st.peaks[i]) { st.peaks[i] = lv[i]; st.hold[i] = 0.33; continue; }
    st.hold[i] -= VIZ.dt;
    if (st.hold[i] < 0) st.peaks[i] = Math.max(0, st.peaks[i] - VIZ.dt * Math.min(2.5, 0.2 - st.hold[i] * 3));
  }
}
// A beat: the bass jumping clearly above its recent average (at most every 180 ms).
function vizBeat(now) {
  VIZ.bassAvg = (VIZ.bassAvg ?? 0) * 0.95 + VIZ.bass * 0.05;
  if (VIZ.bass > VIZ.bassAvg * 1.3 + 0.04 && now - (VIZ.beatAt || 0) > 180) { VIZ.beatAt = now; return true; }
  return false;
}

/* ---------- data ---------- */
async function loadAlbums() {
  S.source = await invoke('library_source').catch(() => 'none');
  S.albums = S.source === 'none' ? [] : await call('library_albums', {}, { quiet: true }).catch(() => []);
  S.albumById = new Map(S.albums.map((a) => [a.id, a]));
  for (const id of [...S.sel]) if (!S.albumById.has(id)) S.sel.delete(id);
  S.tracks = null;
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
function plexRecent() {
  const plex = S.settings?.plex || {};
  if (S.source !== 'local' || !plex.section_key || !plex.server_url) return null;
  if (!PLEX_RECENT.busy && Date.now() - PLEX_RECENT.at > 5 * 60000) {
    PLEX_RECENT.busy = true;
    invoke('plex_recent_albums')
      .then((list) => {
        const changed = JSON.stringify(list) !== JSON.stringify(PLEX_RECENT.list);
        PLEX_RECENT.list = list;
        if (changed && S.route === 'home' && !S.drawer && !S.modal) go('home', false);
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
async function loadPlaylists() {
  if (!S.settings?.plex?.server_url) { S.plexPlaylists = null; return; }
  S.plexPlaylists = await invoke('plex_playlists').catch(() => null);
}

/* ---------- downloaded playlists (offline) ----------
   A playlist's Download saves its songs on this device (the original files, or MP3 320 to save
   room); they then play from there, never streamed, and the playlist's page and the player work
   with no connection. Download again to bring it up to date. */
async function loadOffline() {
  try {
    const s = await invoke('offline_state');
    OFF.files = new Map(Object.entries(s.files || {}));
    OFF.playlists = s.playlists || [];
    OFF.size = s.size || 0;
    if (!OFF.busy) OFF.busy = s.busy || '';
  } catch { /* nothing kept */ }
}
const offlineOf = (key) => OFF.playlists.find((x) => x.key === key);
listen('offline', (e) => {
  const m = e.payload || {};
  if (m.finished) return;
  OFF.busy = m.key;
  OFF.progress = m;
  paintDl();
  if (S.route === BAR_ROUTE.downloads && !S.menu) browseDownloaded();
});
// The playlist page's Download button: what it shows now.
function dlState(key) {
  const k = offlineOf(key);
  if (OFF.busy === key) {
    const pr = OFF.progress?.key === key ? OFF.progress : null;
    return { icon: 'download', busy: true, text: pr?.total ? `Downloading ${pr.done} of ${pr.total}` : 'Downloading…', short: pr?.total ? `${pr.done}/${pr.total}` : '…' };
  }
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
function dlMenu(anchor, p) {
  const r = anchor.getBoundingClientRect();
  const k = offlineOf(p.key);
  const items = OFF.busy === p.key ? [{ icon: 'stop', label: 'Stop downloading', hint: 'The songs saved so far stay', run: () => invoke('offline_cancel') }]
    : k ? [
      { head: k.complete ? `On this device: ${fmtBytes(k.size)}` : `${k.saved} of ${k.count} songs on this device`, },
      { icon: 'sync', label: k.complete ? 'Update the download' : 'Finish the download', hint: 'Fetches songs added since, and drops ones taken out', run: () => downloadPlaylist(p, k.quality) },
      { icon: 'x', label: 'Remove the download', hint: `Frees ${fmtBytes(k.size)}; it streams again`, run: () => removeDownload(p) },
    ] : [
      { head: 'Download to play offline' },
      { icon: 'download', label: 'Original quality', hint: 'The files as they are in Plex; lossless ones are big (about 30 MB a song)', run: () => downloadPlaylist(p, 'original') },
      { icon: 'download', label: 'MP3 320', hint: 'Smaller (about 10 MB a song)', run: () => downloadPlaylist(p, 'mp3') },
    ];
  contextMenu(Math.max(8, r.right - 280), r.bottom + 6, items);
}
// quiet: a favourite kept downloaded by itself (no word unless something goes wrong).
async function downloadPlaylist(p, quality, { quiet = false } = {}) {
  if (OFF.busy) { if (!quiet) toast('Another playlist is downloading. Wait for it to finish, or stop it.', 'warn'); return; }
  OFF.busy = p.key;
  OFF.progress = { key: p.key, done: 0, total: p.count || 0 };
  paintDl();
  if (S.route === BAR_ROUTE.downloads) browseDownloaded();
  if (IS_ANDROID && !quiet) toast(`Downloading "${p.title}". Keep Plex Hub open, or music playing, until it's done.`, 'info', 6000);
  try {
    const r = await invoke('offline_download', { key: p.key, title: p.title, artUrl: p.art_url || '', quality });
    if (r.cancelled) toast(`Stopped downloading "${p.title}". The songs saved so far play offline.`);
    else if (r.failed) toast(`"${p.title}": ${plural(r.failed, 'song')} couldn't be downloaded (the rest play offline). ${r.error}`, 'warn', 10000, { label: 'Try again', run: () => downloadPlaylist(p, quality) });
    else if (!quiet) toast(r.downloaded ? `"${p.title}" is downloaded (${fmtBytes(r.bytes)}): it plays without streaming, even with no connection.` : `"${p.title}" is up to date.`, 'ok', 7000);
  } catch (e) {
    toast(`Couldn't download "${p.title}". ${e}`, 'error', 9000);
  }
  OFF.busy = '';
  OFF.progress = null;
  await loadOffline();
  paintDl();
  renderNav();
  if (S.route === 'browse:downloaded' || S.route === 'playlists') go(S.route, false);
}
async function removeDownload(p) {
  try { await call('offline_remove', { key: p.key }); } catch { return; }
  await loadOffline();
  paintDl();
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
  if (S.source === 'none') { go(IS_ANDROID ? 'plex' : 'settings'); return; }
  try {
    const r = await runJob('scan', () => call('scan_library'));
    if (S.source === 'plex') toast(`Library refreshed: ${plural(r.albums, 'album')}${r.added ? `, ${r.added} new` : ''}${r.removed ? `, ${r.removed} gone` : ''}.`, 'ok', 5000);
    else toast(`Scan finished: ${plural(r.tracks, 'track')} in ${plural(r.albums, 'album')}, ${r.added} new, ${r.removed} removed${r.unreadable ? `, ${r.unreadable} unreadable` : ''}.`, 'ok', 7000);
    await loadAlbums();
    if (!curTrack()) renderDock();
    if (['home', 'albums', 'artists', 'tracks'].includes(S.route) || /^(artist|album):/.test(S.route)) go(S.route, false);
  } catch { /* shown */ }
}

function emptyState(icon, title, text, btnLabel, onClick) {
  view().innerHTML = `<div class="empty"><div class="art">${ic(icon)}</div><h2>${esc(title)}</h2><p>${text}</p>${btnLabel ? `<button class="btn primary lg" id="emptyBtn">${esc(btnLabel)}</button>` : ''}</div>`;
  if (btnLabel) $('#emptyBtn').onclick = onClick;
}
// The library pages need a library: the folder (Windows) or Plex's (Android, or Windows without a
// folder). Shows how to set one up when there's none.
function needLibrary() {
  if (S.source !== 'none') return false;
  if (IS_ANDROID) {
    emptyState('plex', 'Connect to Plex', 'Plex Hub on your phone plays and manages the music on your Plex server. Sign in with Plex and pick your music library to get started.', 'Connect Plex', () => go('plex'));
    return true;
  }
  return needLocalLibrary();
}
// Pages that work on the files themselves (Cleanup) need the library folder, even when the albums
// are browsed in Plex.
function needLocalLibrary() {
  if (S.source === 'local') return false;
  emptyState('folder', 'Point Plex Hub at your library', 'Choose the music folder on your Synology: a mapped drive like M:\\ or a network path like \\\\DS920\\music.<br><span class="muted small">Away from home? Connect Plex instead, and the Albums, Artists and Tracks pages show your Plex library.</span>', 'Choose library folder', async () => {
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
/* ---------- the banner across the top (Customize › Home) ----------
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
function bannerMedia(cls = '') {
  const pos = { top: '50% 0%', center: '50% 50%', bottom: '50% 100%' }[CUSTOM.bannerPos] || '50% 50%';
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
const meName = () => ME.account?.name || S.settings?.plex?.server_name || 'Plex Hub';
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
    OFF.playlists.length && ['download', `${OFF.playlists.length.toLocaleString()} downloaded`, 'browse:downloaded'],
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
    <div class="hb-stats">${homeStats().map(([icon, label, route]) => `<button class="hb-stat" data-route="${esc(route)}">${ic(icon)}${esc(label)}</button>`).join('')}</div>`;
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
  const pick = async (accept) => {
    const f = await pickFile(accept);
    if (f && (await bannerSet(f))) { redo(); toast(`${f.name} is the banner now.`, 'ok'); }
  };
  contextMenu(r.right - 250, r.bottom + 6, [
    { head: 'Banner' },
    { icon: 'image', label: 'Image or GIF', hint: 'From this device', run: () => pick('image/*') },
    { icon: 'video', label: 'Video', hint: 'Plays silently, on a loop', run: () => pick('video/*') },
    ...(BANNER.url ? [{ icon: 'album', label: 'Use the newest album cover', hint: 'Instead of yours', run: async () => { await bannerClear(); redo(); } }] : []),
    { icon: 'image', label: 'Your picture', hint: 'The round one beside your name', run: async () => { const f = await pickFile('image/*'); if (f && (await meSetPic(f))) homeMe(); } },
    { icon: 'expand', label: 'Height', hint: 'Drag a slider and watch it change', run: bannerAdjust },
    '-',
    { icon: 'palette', label: 'More banner settings', hint: 'Customize › Home', run: () => go('customize') },
    { icon: 'x', label: 'Hide the banner', run: () => { setCustom((x) => { x.banner = false; }); redo(); toast('The banner is off. Customize › Home brings it back.', 'ok', 6000, { label: 'Undo', run: () => { setCustom((x) => { x.banner = true; }); redo(); } }); } },
  ]);
}
async function viewHome() {
  bannerAdjustDone(); // (Home redrawn with the height slider out: its height kept)
  // With the banner: search and its ⋮ in the top right, over it.
  topbar({ icon: 'home', title: 'Home', actions: CUSTOM.banner ? `<button class="iconbtn hb-tool" id="hbSearch" title="Search" aria-label="Search">${ic('search')}</button><button class="iconbtn hb-tool" id="hbMore" title="Banner" aria-label="Banner options" aria-haspopup="menu">${ic('moreV')}</button>` : '' });
  if (CUSTOM.banner) {
    $('#hbSearch').onclick = () => { S.q = ''; go('search'); };
    $('#hbMore').onclick = (e) => bannerMenu(e.currentTarget);
  }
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
    : newest ? `<img data-banner-art="${esc(newest.id)}" alt="" style="object-position:${{ top: '50% 0%', center: '50% 50%', bottom: '50% 100%' }[CUSTOM.bannerPos]}">` : ''}</div>
    <div class="hb-zone"><div class="hb-over">${homeMeHtml()}</div></div></div>`;
  // The sections, in the order and with the layout set for each (⋮ beside a section's name, Edit Home
  // at the bottom, or the Customize page).
  HS.lists = {};
  HS.w = hsWidth();
  const secs = CUSTOM.home.filter((s) => s.on && HOME_SECTIONS[s.id]).map(hsHtml).join('');
  view().innerHTML = banner + (secs || (banner ? '' : `<div class="empty"><div class="art">${ic('home')}</div><h2>Home is empty</h2><p>Every section of Home is turned off.</p><button class="btn primary" id="hsEmptyEdit">Choose what Home shows</button></div>`))
    + (secs || banner ? `<div class="hs-foot"><button class="btn ghost" id="hsEdit">${ic('grid')}Edit Home</button></div>` : '');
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
  for (const id of ['hsEdit', 'hsEmptyEdit']) { const b = $(`#${id}`, v); if (b) b.onclick = () => hsSections(); }
  observeArt(v);
  $$('.hs', v).forEach(hsAfter);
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
  heroes: { icon: 'image', name: 'Highlights', long: 'Highlights (the big cards)', kind: 'hero' },
  mixes: { icon: 'stack', name: 'Mixes for you', long: 'Mixes for you (new every day)', kind: 'mix' },
  favorites: { icon: 'heart', name: 'Favourite playlists', kind: 'playlist' },
  pinned: { icon: 'pin', name: 'Pinned', long: 'Pinned (albums, artists, playlists, genres…)', kind: 'pin' },
  live: { icon: 'levels', name: 'Friends listening now', kind: 'friend', all: 'friends' },
  recent: { icon: 'album', name: 'Recently added', kind: 'album', all: 'albums' },
  played: { icon: 'history', name: 'Recently played', kind: 'song' },
  playlists: { icon: 'playlist', name: 'Playlists', kind: 'playlist', all: 'playlists' },
  favArtists: { icon: 'artist', name: 'Favourite artists', kind: 'artist' },
  again: { icon: 'clock', name: 'Albums you played lately', kind: 'album' },
  most: { icon: 'tracks', name: 'Most played', long: 'Most played songs', kind: 'song', all: 'tracks' },
  rated: { icon: 'star', name: 'Top rated', long: 'Top rated songs', kind: 'song', all: 'tracks' },
  rediscover: { icon: 'stack', name: 'Rediscover', long: 'Rediscover (other albums every day)', kind: 'album' },
  downloaded: { icon: 'download', name: 'Downloaded', long: 'Downloaded playlists', kind: 'playlist', all: 'browse:downloaded' },
  shortcuts: { icon: 'shuffle', name: 'Jump back in', kind: 'short' },
};
const HOME_LOOK = {
  hero: { look: 'grid', card: 'cover', rows: 1, cols: 0 },
  album: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  artist: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  playlist: { look: 'grid', card: 'list', rows: 4, cols: 0 },
  song: { look: 'row', card: 'list', rows: 4, cols: 0 },
  short: { look: 'grid', card: 'list', rows: 6, cols: 0 },
  mix: { look: 'row', card: 'cover', rows: 1, cols: 0 },
  friend: { look: 'grid', card: 'list', rows: 4, cols: 0 },
  pin: { look: 'grid', card: 'cover', rows: 2, cols: 0 },
};
// What can be changed for each kind of section.
const hsCan = (kind) => (kind === 'hero' ? ['look', 'cols'] : kind === 'short' || kind === 'friend' ? ['look', 'rows', 'cols'] : ['look', 'card', 'rows', 'cols']);
const hsLook = (s) => ({ ...HOME_LOOK[HOME_SECTIONS[s.id].kind], ...s });
// lists: what each section shows now (for its taps); reroll: Rediscover's "Pick other albums";
// loading / failed: the library's songs (Most played, Top rated); w: the width laid out for.
const HS = { lists: {}, reroll: 0, loading: null, failed: false, w: 0 };

/* ---------- favourites ---------- */
const FAVS = { pl: [], ar: [] }; // playlist keys, artist names: in the order they were picked
try {
  const f = JSON.parse(localStorage.getItem('mh-favs') || 'null');
  if (f) for (const k of ['pl', 'ar']) if (Array.isArray(f[k])) FAVS[k] = f[k].filter((x) => typeof x === 'string');
} catch { /* none yet */ }
function favSave() {
  try { localStorage.setItem('mh-favs', JSON.stringify(FAVS)); } catch { /* kept for this session */ }
}
const isFav = (kind, id) => FAVS[kind].includes(id);
// Add (or take away) a favourite; its section on Home comes on if it was off. Returns whether it's one now.
function favToggle(kind, id, on = !isFav(kind, id)) {
  FAVS[kind] = FAVS[kind].filter((x) => x !== id);
  if (on) FAVS[kind].push(id);
  favSave();
  const sec = kind === 'pl' ? 'favorites' : 'favArtists';
  if (on && !CUSTOM.home.find((x) => x.id === sec)?.on) setCustom((x) => { x.home.find((s) => s.id === sec).on = true; });
  hsRedraw(sec);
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
    b.title = on ? 'In your favourites on Home (tap to take it out)' : 'Add to your favourites on Home';
    b.setAttribute('aria-label', on ? `Take ${name} out of your favourites` : `Add ${name} to your favourites`);
  };
  paint();
  b.onclick = () => {
    const on = favToggle(kind, id);
    paint();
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
  S.onModalClose = () => { if (S.route === 'customize') drawCustomize(); }; // (its counts)
}

/* ---------- what each section shows ---------- */
// The width the sections have (the page's, less its sides).
function hsWidth() {
  const v = view();
  const cs = getComputedStyle(v);
  return Math.max(200, v.clientWidth - parseFloat(cs.paddingLeft || 0) - parseFloat(cs.paddingRight || 0));
}
// A grid's columns: as set, or as many as fit at the usual size.
function hsCols(L) {
  if (L.cols) return L.cols;
  const narrow = NARROW();
  const k = ({ s: 0.8, m: 1, l: 1.35 }[CUSTOM.covers] || 1) * (L.size || 1) * (L.wide || 1);
  const min = (L.card === 'list' ? (narrow ? 280 : 320) * (L.size || 1) * (L.wide || 1) : (narrow ? 130 : 170) * k);
  const gap = L.card === 'list' ? 12 : narrow ? 14 : 22;
  return Math.max(1, Math.floor((hsWidth() + gap) / (min + gap)));
}
// How many things a section shows: a grid what fills it, a row enough to scroll through.
function hsCount(L) {
  if (L.look === 'grid') return L.rows * hsCols(L);
  return Math.min(60, L.rows * (L.card === 'list' ? 5 : 16));
}
function hsBodyAttrs(L, extra = '') {
  const cls = ['hs-body', `hs-${L.look}`, `hs-${L.card}`];
  let style = `--rows:${L.rows};--k:${L.size || 1};--w:${L.wide || 1}`;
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
// What each section shows (n at most). null: still loading.
const HS_DATA = {
  favorites: () => { const all = S.plexPlaylists?.length ? S.plexPlaylists : OFF.playlists; return FAVS.pl.map((k) => all.find((p) => p.key === k)).filter(Boolean); },
  recent: (n) => recentAlbums(n),
  played: (n) => hsPlayed(n),
  playlists: (n) => (S.plexPlaylists || []).slice(0, n),
  favArtists: () => FAVS.ar.map((name) => [name, S.albums.filter((a) => a.artist === name)]).filter(([, als]) => als.length),
  again: (n) => {
    const seen = new Set();
    const out = [];
    for (const { t } of histEntries()) {
      const id = t.album_key ? `plex:${t.album_key}` : '';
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
  mixes: () => mixesNow(),
  pinned: () => pinsNow(),
  live: () => { liveLoad(); return LIVE.list || []; },
};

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
    case 'song': return list.map((t, i) => {
      const key = t.key ? ` data-key="${esc(t.key)}"` : '';
      const on = t.key && t.key === playing ? ' playing' : '';
      return L.card === 'cover'
        ? `<div class="album hs-sc${on}" data-si="${i}"${key} tabindex="0">${hsSongPic(t, 'cover')}<div class="t ellipsis">${esc(t.title)}</div><div class="a ellipsis">${esc(t.artist || '')}</div></div>`
        : `<div class="hs-song${on}" data-si="${i}"${key} tabindex="0">${hsSongPic(t, 'hs-sart')}<span class="hs-st"><b>${esc(t.title)}</b><small>${hsSongSub(id, t)}</small></span><button class="iconbtn hs-dots" data-smore="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`;
    });
    case 'short': return list.map((c, i) => `<div class="hcard" data-short="${i}" tabindex="0"><div class="tile">${ic(c.icon)}</div><div style="min-width:0"><b>${esc(c.b)}</b><span>${esc(c.s)}</span></div></div>`);
    case 'mix': return list.map((m, i) => (L.card === 'cover' ? mixCard(m)
      : `<div class="hcard" data-route="mix:${esc(m.id)}" tabindex="0">${m.photo ? `<div class="tile"><img src="${esc(m.photo)}" alt="" loading="lazy"></div>` : mixCollage(m, i, 'tile')}<div style="min-width:0"><b class="ellipsis">${esc(m.title)}</b><span class="ellipsis">${esc(m.sub)}</span></div></div>`));
    case 'pin': return list.map((p) => pinCard(p, L));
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
  let style = `--k:${L.size || 1};--w:${L.wide || 1};`;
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
  return `<div class="${cls}" style="${style}">${heroes.slice(0, count).map((h, i) => `<div class="hero ${i % 3 === 1 ? 'tint' : ''}" data-route="${esc(h.route)}" data-hero-art="${esc(pickArt(i))}" tabindex="0"><div class="bg"></div><div class="k">${esc(h.k)}</div><h3>${esc(h.title)}</h3><div class="s">${esc(h.sub)}</div></div>`).join('')}</div>`;
}
// A section: its name (with See all and ⋮) and what it shows; '' when it has nothing to show.
function hsHtml(s) {
  const def = HOME_SECTIONS[s.id];
  const L = hsLook(s);
  const title = s.title || def.name;
  let body;
  if (def.kind === 'hero') body = hsHeroBody(L);
  else if (def.kind === 'short') {
    const list = hsShortcuts();
    HS.lists.shortcuts = list;
    body = `<div ${hsBodyAttrs(L)}>${hsItems(s.id, 'short', L, list.slice(0, hsCount(L))).join('')}</div>`;
  } else {
    const n = hsCount(L);
    const list = HS_DATA[s.id](n);
    if (list === null) body = `<div class="hs-wait"><span class="spinner sm"></span>${s.id === 'mixes' ? 'Making your mixes…' : 'Reading your songs…'}</div>`;
    else if (!list.length) {
      if (s.id === 'favorites' && (S.plexPlaylists?.length || OFF.playlists.length)) body = `<div class="hs-empty">${ic('heart')}<p>Tap ♥ on a playlist to keep it here.</p><button class="btn sm" data-fav-pick="pl">Choose</button></div>`;
      else if (s.id === 'favArtists') body = `<div class="hs-empty">${ic('heart')}<p>Tap ♥ on an artist's page to keep them here.</p><button class="btn sm" data-fav-pick="ar">Choose</button></div>`;
      else if (s.id === 'pinned') body = `<div class="hs-empty">${ic('pin')}<p>Pin albums, artists, playlists, genres and moods here: Pin to Home in their ⋮ menu, or the pin on their page.</p></div>`;
      else return '';
    } else {
      HS.lists[s.id] = list.slice(0, n);
      body = `<div ${hsBodyAttrs(L, def.kind === 'mix' ? ' hs-mixes' : '')}>${hsItems(s.id, def.kind, L, HS.lists[s.id]).join('')}</div>`;
    }
  }
  const head = def.kind === 'hero' && !s.title ? ''
    : `<div class="hs-head"><h2 class="sec-title">${esc(title)}</h2>${def.all ? `<button class="hs-all" data-route="${def.all}">See all</button>` : ''}<button class="iconbtn hs-more" data-hs-more title="Layout and more" aria-label="${esc(title)}: layout and more" aria-haspopup="menu">${ic('moreV')}</button></div>`;
  return `<section class="hs" data-sec="${s.id}">${head}${body}</section>`;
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
  sec.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('[data-si], [data-al], [data-artist], [data-short]')) e.target.click(); };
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
  if ($('.hs-wait', sec) && id !== 'mixes') libSongs();
  if (id === 'mixes') mixTint(sec);
  if (id === 'favArtists' || id === 'pinned') hsArtistPhotos(sec);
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
}
// Unfolding the phone (or a wider window): grids fit their columns again.
window.addEventListener('resize', debounce(() => {
  if (S.route !== 'home' || S.modal || !$('.hs', view())) return;
  if (Math.abs(hsWidth() - HS.w) > 40) VIEWS.home();
}, 250));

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
  const album = t.album_id || (t.album_key ? `plex:${t.album_key}` : '');
  const a = album && S.albumById.get(album);
  const items = [
    { icon: 'play', label: 'Play', run: () => hsPlaySongs(list, i) },
    { icon: 'next', label: 'Play next', run: () => add(true) },
    { icon: 'queue', label: 'Add to queue', run: () => add(false) },
    ...(canShare(t) ? [{ icon: 'users', label: 'Share with a friend…', run: () => shareSong(t) }] : []),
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
    ...(id === 'favArtists' ? [{ icon: 'heart', label: 'Choose artists…', run: () => favPick('ar') }] : []),
    ...(id === 'rediscover' ? [{ icon: 'shuffle', label: 'Pick other albums', run: () => { HS.reroll++; hsRedraw(id); } }] : []),
    ...(id === 'mixes' ? [{ icon: 'sync', label: 'Make new mixes', hint: 'Other songs, around the same artists', run: () => { MIXES.reroll++; MIXES.day = 0; MIXES.tried = 0; MIXES.list = null; hsRedraw(id); } }] : []),
    { icon: 'grid', label: 'Size and layout…', hint: 'Bigger or smaller, row or grid, rows, columns', run: () => hsEdit(id) },
    ...(at > 0 ? [{ icon: 'up', label: 'Move up', run: () => hsMove(id, -1) }] : []),
    ...(at >= 0 && at < shown.length - 1 ? [{ icon: 'down', label: 'Move down', run: () => hsMove(id, 1) }] : []),
    { icon: 'x', label: 'Hide this section', run: () => hsHide(id) },
    '-',
    { icon: 'plus', label: 'Add or change sections…', run: () => hsSections() },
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
// A section's Size (60% to 180% of the usual) and Width (its cards 60% to 220% as wide, as tall as before).
const HS_DIMS = { size: { min: 0.6, max: 1.8 }, wide: { min: 0.6, max: 2.2 } };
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
    const hint = def.kind === 'hero' ? (L.look === 'row' ? 'The cards scroll sideways. Across the screen: how many show at once (Auto: one, peeking at the next).' : 'Columns: how many cards side by side (Auto: as many as suit the screen).')
      : L.look === 'row' ? 'A row scrolls sideways. Rows: how many rows it has. Across the screen: how many show before the rest scrolls on (Auto: the usual size).'
        : `A grid: ${plural(L.rows, 'row')}, ${L.cols ? `${plural(L.cols, 'column')}` : 'as many columns as fit'}, with nothing to scroll sideways.`;
    // A slider (with − and +) for Size or Width.
    const slide = (key, label, less, more) => {
      const v = L[key] || 1;
      const r = HS_DIMS[key];
      return row(label, `<div class="hs-size"><button class="iconbtn" data-step="${key}:-0.1" aria-label="${less}" title="${less}">${ic('minus')}</button>
        <input type="range" data-dim="${key}" min="${r.min}" max="${r.max}" step="0.05" value="${v}" aria-label="${label}">
        <button class="iconbtn" data-step="${key}:0.1" aria-label="${more}" title="${more}">${ic('plus')}</button><output data-dimv="${key}">${Math.round(v * 100)}%</output></div>`);
    };
    return `
      ${row('Name', `<input type="text" id="hsName" maxlength="60" value="${esc(s.title || '')}" placeholder="${esc(def.name)}" autocomplete="off">`)}
      ${slide('size', 'Size', 'Smaller', 'Bigger')}
      ${slide('wide', 'Width', 'Narrower', 'Wider')}
      ${can.includes('look') ? row('Style', seg('look', [['row', 'Row'], ['grid', 'Grid']], L.look)) : ''}
      ${can.includes('card') ? row('Show as', seg('card', [['cover', 'Covers'], ['list', 'List']], L.card)) : ''}
      ${can.includes('rows') ? row('Rows', seg('rows', HS_ROWS.map((n) => [n, String(n)]), L.rows)) : ''}
      ${can.includes('cols') ? row(L.look === 'row' ? 'Across the screen' : 'Columns', seg('cols', [[0, 'Auto'], ...(def.kind === 'hero' ? [1, 2, 3] : HS_ROWS).map((n) => [n, String(n)])], L.cols)) : ''}
      <p class="hint">${hint} Size makes its cards bigger or smaller; Width makes them wider or narrower, as tall as before${L.cols ? `. Changing either sets ${L.look === 'row' ? 'Across the screen' : 'Columns'} back to Auto` : ''}.</p>`;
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
  const setDim = (key, v) => set((x) => { x[key] = Math.max(HS_DIMS[key].min, Math.min(HS_DIMS[key].max, Math.round(v * 100) / 100)); x.cols = 0; });
  body.onclick = (e) => {
    const st = e.target.closest('[data-step]');
    if (st) { const [key, d] = st.dataset.step.split(':'); setDim(key, (hsLook(entry())[key] || 1) + +d); return; }
    const b = e.target.closest('[data-hsk] [data-v]');
    if (!b) return;
    const key = b.parentElement.dataset.hsk;
    const val = key === 'rows' || key === 'cols' ? +b.dataset.v : b.dataset.v;
    set((x) => { x[key] = val; });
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
    const box = sec && $('.hs-body, .heroes', sec);
    if (box && !box.classList.contains('hs-fix') && !box.classList.contains('hs-grid')) box.style.setProperty(key === 'size' ? '--k' : '--w', String(v));
  };
  body.onchange = (e) => { const key = e.target.dataset.dim; if (key) setDim(key, +e.target.value); };
  $('#hsReset', m).onclick = () => set((x) => { for (const k of ['look', 'card', 'rows', 'cols', 'title', 'size', 'wide']) delete x[k]; });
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
// The library's songs (read once, as the Tracks page does): plays, ratings and lengths.
function libSongs() {
  if (S.tracks) return Promise.resolve(S.tracks);
  if (!HS.loading) {
    HS.loading = invoke('library_tracks')
      .then((l) => { S.tracks = l || []; HS.failed = false; return S.tracks; })
      .catch(() => { HS.failed = true; return null; })
      .finally(() => { HS.loading = null; hsRedraw('most'); hsRedraw('rated'); });
  }
  return HS.loading;
}

/* ---------- Mixes for you ----------
   Up to three mixes a day, each around a few of the artists you play most that share a genre:
   their songs you play most, mixed with songs that sound like them (Plex's sonic analysis), many
   of which you've hardly heard. Made once a day, or again with New mix; kept on this device. */
const MIX_BANDS = ['#2f6fed', '#a834be', '#c2410c', '#0f766e', '#be123c', '#b45309'];
const MIXES = { list: null, day: 0, server: '', busy: null, reroll: 0, tried: 0 };
const MIXES_V = 2; // (mixes kept from an older version are made again)
try {
  const m = JSON.parse(localStorage.getItem('mh-mixes') || 'null');
  if (m && m.v === MIXES_V && Array.isArray(m.list)) Object.assign(MIXES, { list: m.list, day: m.day || 0, server: m.server || '', reroll: m.reroll || 0 });
} catch { /* made again */ }
function mixesSave() {
  try { localStorage.setItem('mh-mixes', JSON.stringify({ v: MIXES_V, list: MIXES.list, day: MIXES.day, server: MIXES.server, reroll: MIXES.reroll })); } catch { /* this session only */ }
}
// A mix's card: its artist's photo, its name on it, and a wave into a panel in the photo's colour
// with the other artists in it.
function mixCard(m) {
  const pic = m.photo ? `<img src="${esc(m.photo)}" alt="" loading="lazy" decoding="async">` : hsPic('mx-fill', m.covers[0] || '', '', 'album');
  const col = m.hue != null ? ` style="--mh:${m.hue};--ms:${m.sat}%"` : '';
  return `<div class="mx-card" data-route="mix:${esc(m.id)}" data-mix="${esc(m.id)}" tabindex="0"${col}>
    <div class="mx-pic">${pic}
      <svg class="mx-wave" viewBox="0 0 200 40" preserveAspectRatio="none" aria-hidden="true"><path class="w1" d="M0 14 C45 0 95 30 140 18 S190 4 200 8 L200 40 L0 40Z"></path><path class="w2" d="M0 26 C50 12 110 40 160 24 S195 16 200 18 L200 40 L0 40Z"></path></svg>
      <b class="mx-name">${esc(m.title)}</b></div>
    <div class="mx-artists">${esc(m.sub)}</div></div>`;
}
// The cards' colours, from their pictures (kept with the mix once found). An artist photo Plex
// can't send (it has none): an album cover instead, from then on.
function mixTint(root) {
  $$('.mx-card[data-mix]', root).forEach((card) => {
    const m = (MIXES.list || []).find((x) => x.id === card.dataset.mix);
    if (!m) return;
    const img = $('.mx-pic > img', card);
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
  bindArTop(() => shareWithFriend({ title: m.title, keys: async () => m.keys }));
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
      <span class="d">${fmtDur(t.duration)}</span>
      <button class="iconbtn ar-dots" data-more="${k}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`).join('') || '<p class="muted">This mix has no songs.</p>';
  markPlaying();
  ['plPlay', 'plShuf', 'mxSave'].forEach((b) => { $(`#${b}`).disabled = !tracks.length; });
  $('#plPlay').onclick = () => playTracks(tracks, 0, false);
  $('#plShuf').onclick = () => playTracks(tracks, 0, true);
  $('#mxSave').onclick = () => mixSave(m, tracks);
  const songMenu = (k, anchor) => {
    const t = tracks[k];
    const album = t.album_key ? `plex:${t.album_key}` : '';
    npMenuAt(anchor, [
      { icon: 'play', label: 'Play', run: () => playTracks(tracks, k, false) },
      { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
      ...(canShare(t) ? [{ icon: 'users', label: 'Share with a friend…', run: () => shareSong(t) }] : []),
      '-',
      ...(album && S.albumById.has(album) ? [{ icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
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
}
// Save as a playlist: a Plex playlist of the mix's songs, kept when the mix changes.
function mixSave(m, tracks) {
  const name = `${m.title} · ${new Date().toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}`;
  const md = modal('Save as a playlist', `<label class="fld">Name<input type="text" id="mxName" value="${esc(name)}" maxlength="120" style="width:100%"></label>
    <p class="muted small" style="margin-bottom:0">A playlist in Plex with these ${plural(tracks.length, 'song')}. It stays as it is when the mix changes tomorrow.</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="mxGo">Save</button>');
  const input = $('#mxName', md);
  input.focus();
  input.select();
  $('#mxGo', md).onclick = async () => {
    const title = input.value.trim();
    if (!title) { input.focus(); return; }
    let key;
    try { key = await call('plex_playlist_from', { title, keys: tracks.map((t) => t.key) }); } catch { return; }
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
   ⋮ menu, or the pin on their page), newest first; kept on this device. */
const PINS = { list: [] };
try {
  const p = JSON.parse(localStorage.getItem('mh-pins') || '[]');
  if (Array.isArray(p)) PINS.list = p.filter((x) => x && typeof x.t === 'string' && typeof x.id === 'string');
} catch { /* none yet */ }
function pinsSave() {
  try { localStorage.setItem('mh-pins', JSON.stringify(PINS.list)); } catch { /* this session only */ }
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
   From Plex's play history: what was played under your account on this server, by Plex Hub,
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
  topbar({ icon: 'chart', title: 'Your stats', actions: `<button class="iconbtn tb-round" id="tbRecap" title="Your ${YEAR()} recap" aria-label="Your ${YEAR()} recap">${ic('sparkle')}</button>` });
  $('#tbRecap').onclick = () => go('recap');
  if (S.source !== 'plex') { emptyState('chart', 'Stats come from Plex', 'Your stats are read from your Plex server\'s play history. Connect Plex to see them.', 'Connect Plex', () => go('plex')); return; }
  const route = S.route;
  const draw = async () => {
    const period = STATS.period;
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
    $('#stRecap').onclick = (e) => { e.preventDefault(); go('recap'); };
    body.onclick = (e) => {
      const ar = e.target.closest('[data-artist]');
      if (ar) { go(`artist:${ar.dataset.artist}`); return; }
      const al = e.target.closest('[data-alkey]');
      if (al) { const id = `plex:${al.dataset.alkey}`; if (S.albumById.has(id)) openAlbum(id); return; }
      const sg = e.target.closest('[data-song]');
      if (sg) statsPlay(songs.map((x) => x.p.key), +sg.dataset.song);
    };
    body.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('[data-song]')) e.target.click(); };
  };
  draw();
  // Listening time needs the songs' lengths: again once they're in.
  if (!S.tracks) libSongs().then(() => { if (S.route === route) draw(); });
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
      <div class="rc-foot">${ic('tracks')}Plex Hub</div>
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
      const text = `My ${y} in music: ${fmtHours(r.secs)}, and ${r.artist.p.artist} most of all.`;
      if (IS_ANDROID && window.PlexHubShare) window.PlexHubShare.share(text, jpeg.split(',')[1]);
      else {
        const a = document.createElement('a');
        a.href = jpeg;
        a.download = `My ${y} in music.jpg`;
        document.body.append(a);
        a.click();
        a.remove();
        toast('Saved the picture to your Downloads folder.', 'ok');
      }
    } catch { toast('Couldn\'t make the picture.', 'error'); }
    b.disabled = false;
  };
}
// The recap card as a picture (1080 px wide), drawn the way the page shows it.
async function recapImage(r) {
  const W = 1080;
  const k = W / 404;
  const H = Math.round(690 * k);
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
    text(`MY YEAR IN MUSIC${so}`, 24, 44, 13, 800, '#c4d6ff');
    text(String(r.y), 22, 118, 76, 900, '#ffffff');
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
    text('♪ Plex Hub', 24, 674, 12, 700, 'rgba(255,255,255,.75)');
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
    <p class="muted small">It shapes everything Plex Hub plays on this ${IS_ANDROID ? 'phone' : 'computer'}. Music cast to another player isn't changed. Hold a preset of your own to delete it.</p>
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
// A favourite's download: 'ok' (up to date), 'busy', 'missing' (never downloaded) or 'changed'.
function favDlState(p) {
  if (OFF.busy === p.key) return 'busy';
  const k = offlineOf(p.key);
  if (!k) return 'missing';
  if (!k.complete || k.count !== (p.count || k.count) || (p.updated && p.updated > k.saved_at)) return 'changed';
  return 'ok';
}
const favPlaylists = () => FAVS.pl.map((k) => (S.plexPlaylists || []).find((p) => p.key === k)).filter(Boolean);
async function autoDlTick() {
  if (!AUTODL.on || AUTODL.running || OFF.busy || !S.plexPlaylists?.length) return;
  AUTODL.running = true;
  try {
    AUTODL.checked = Date.now();
    for (;;) {
      const p = favPlaylists().find((x) => favDlState(x) !== 'ok');
      if (!p || !AUTODL.on || !netOk() || OFF.busy) break;
      const k = offlineOf(p.key);
      const before = JSON.stringify(k || null);
      await downloadPlaylist(p, k?.quality || AUTODL.quality, { quiet: true });
      // Nothing changed (it failed, or Plex's count is off): don't go round again now.
      if (JSON.stringify(offlineOf(p.key) || null) === before) break;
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
  const favs = favPlaylists();
  const favKeys = new Set(favs.map((p) => p.key));
  const others = OFF.playlists.filter((p) => !favKeys.has(p.key));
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
    const what = st === 'missing' ? 'Not downloaded yet' : k && k.count !== p.count ? `${plural(Math.abs((p.count || 0) - k.count), 'song')} ${p.count > k.count ? 'new' : 'fewer'}` : 'Changed in Plex';
    if (!AUTODL.on) return { icon: st === 'missing' ? 'download' : 'sync', tone: '', text: `${what} · ⋮ to ${st === 'missing' ? 'download' : 'update'}` };
    if (!net) return { icon: 'wifi', tone: 'wait', text: `${what} · waiting for ${AUTODL.net === 'any' ? 'a connection' : 'Wi-Fi'}` };
    return { icon: 'clock', tone: 'busy', text: `${what} · next in line` };
  };
  const row = (p, st) => `<div class="dl-row" data-dl="${esc(p.key)}">
      <span class="dl-art" data-route="playlist:${esc(p.key)}"${bgArt(p.art_url)}>${p.art_url ? '' : ic('playlist')}</span>
      <span class="dl-t" data-route="playlist:${esc(p.key)}"><b class="ellipsis">${esc(p.title)}</b><small class="${st.tone}">${ic(st.icon)}<span class="ellipsis">${esc(st.text)}</span></small>${st.tone === 'busy' && st.done !== undefined ? `<span class="dl-bar"><span style="width:${st.done}%"></span></span>` : ''}</span>
      <button class="iconbtn" data-dlmore="${esc(p.key)}" title="More" aria-label="More for ${esc(p.title)}">${ic('moreV')}</button></div>`;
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
    ${others.length ? `<h2 class="sec-title">Other downloads</h2><div class="dl-list">${others.map((k) => row({ key: k.key, title: k.title, art_url: k.art_url, count: k.count }, OFF.busy === k.key ? status({ key: k.key }) : { icon: k.complete ? 'check' : 'download', tone: '', text: `${k.complete ? plural(k.count, 'song') : `${k.saved} of ${k.count} songs`} · ${fmtBytes(k.size)}${k.quality === 'mp3' ? ' · MP3' : ''}` })).join('')}</div>` : ''}
    ${!favs.length && !others.length ? '<p class="muted">Nothing is downloaded yet. Open a playlist and tap Download: its songs are saved here and play without streaming, even with no connection.</p>' : ''}
  </div>`;
  bindRoutes(v);
  v.onclick = (e) => {
    const fav = e.target.closest('[data-fav-pick]');
    if (fav) { favPick('pl'); return; }
    const more = e.target.closest('[data-dlmore]');
    if (more) {
      const key = more.dataset.dlmore;
      const p = (S.plexPlaylists || []).find((x) => x.key === key) || offlineOf(key);
      if (p) dlMenu(more, { key, title: p.title, art_url: p.art_url, count: p.count });
      return;
    }
    if (e.target.closest('#adCheck')) { autoDlTick(); toast(netOk() ? 'Checking your favourites…' : `They'll download once you're on ${AUTODL.net === 'any' ? 'a connection' : 'Wi-Fi'}.`); return; }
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
async function viewSearch() {
  topbar({ icon: 'search', title: 'Search', search: true });
  if (needLibrary()) return;
  const input = $('#tbSearch');
  input.placeholder = 'Artists, albums, songs, playlists';
  const draw = () => {
    const q = S.q.trim().toLowerCase();
    if (!q) {
      view().innerHTML = `<div class="empty"><div class="art">${ic('search')}</div><h2>Search your music</h2><p>Artists, albums, songs and playlists${S.source === 'plex' ? ' in your Plex library' : ''}.</p></div>`;
      return;
    }
    const has = (s) => (s || '').toLowerCase().includes(q);
    const first = (s) => ((s || '').toLowerCase().startsWith(q) ? 0 : 1);
    const byName = (f) => (x, y) => first(f(x)) - first(f(y)) || String(f(x)).localeCompare(String(f(y)));
    const by = new Map();
    for (const a of S.albums) if (has(a.artist)) { if (!by.has(a.artist)) by.set(a.artist, []); by.get(a.artist).push(a); }
    const artists = [...by.entries()].sort(byName((e) => e[0])).slice(0, 12);
    const albums = S.albums.filter((a) => has(a.album) || has(a.artist)).sort(byName((a) => (has(a.album) ? a.album : a.artist))).slice(0, 24);
    const pls = (S.plexPlaylists || []).filter((p) => has(p.title)).sort(byName((p) => p.title)).slice(0, 8);
    const songs = S.tracks ? S.tracks.filter((t) => has(t.title) || has(t.artist) || has(t.album)).sort(byName((t) => t.title)).slice(0, 60) : null;
    const artCell = (id, icon, tag = 'span') => { const url = id && S.art.get(id); return `<${tag} class="cover"${id ? ` data-art="${esc(id)}"` : ''}>${url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${ic(icon)}</div>`}</${tag}>`; };
    const none = !artists.length && !albums.length && !pls.length && songs && !songs.length;
    view().innerHTML = none ? `<div class="empty"><div class="art">${ic('search')}</div><h2>Nothing matches</h2><p>No artist, album, song or playlist has “${esc(S.q.trim())}” in its name.</p></div>` : `
      ${artists.length ? `<h2 class="sec-title">Artists</h2><div class="shelf" id="srArtists">${artists.map(([name, als]) => {
        const a = als.find((x) => x.has_art) || als[0];
        return `<div class="album artist" data-artist="${esc(name)}" tabindex="0">${artCell(a.id, 'artist', 'div')}<div class="t ellipsis">${esc(name)}</div><div class="a">${plural(als.length, 'album')}</div></div>`;
      }).join('')}</div>` : ''}
      ${albums.length ? `<h2 class="sec-title">Albums</h2><div class="shelf" id="srAlbums">${albums.map(albumCard).join('')}</div>` : ''}
      ${pls.length ? `<h2 class="sec-title">Playlists</h2>${playlistCards(pls)}` : ''}
      <h2 class="sec-title">Songs</h2>${songs === null ? '<div class="spinner"></div>' : songs.length
        ? `<div class="sr-songs" id="srSongs">${songs.map((t, i) => `<div class="sr-song" data-si="${i}" tabindex="0">${artCell(t.album_id, 'tracks')}<span class="sr-t"><b class="ellipsis">${esc(t.title)}</b><small class="ellipsis">${esc([t.artist, t.album].filter(Boolean).join(' • '))}</small></span><span class="sr-d">${fmtDur(t.duration)}</span></div>`).join('')}</div>`
        : '<p class="muted">No songs match.</p>'}`;
    const v = view();
    const ar = $('#srArtists', v);
    if (ar) {
      ar.onclick = (e) => { const c = e.target.closest('[data-artist]'); if (c) go(`artist:${c.dataset.artist}`); };
      ar.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.artist) go(`artist:${e.target.dataset.artist}`); };
    }
    if ($('#srAlbums', v)) bindAlbumCards($('#srAlbums', v));
    bindRoutes(v);
    const sg = $('#srSongs', v);
    if (sg) {
      const play = (e) => { const r = e.target.closest('[data-si]'); if (!r) return; const t = songs[+r.dataset.si]; playAlbum(t.album_id, 'play', { startPath: t.path }); };
      sg.onclick = play;
      sg.onkeydown = (e) => { if (e.key === 'Enter') play(e); };
    }
    observeArt(v);
  };
  input.oninput = debounce((e) => { S.q = e.target.value; draw(); }, 150);
  draw();
  input.focus();
  if (!S.tracks) {
    call('library_tracks').then((list) => { S.tracks = list; }).catch(() => { S.tracks = []; }).then(() => { if (S.route === 'search') draw(); });
  }
}

// Every Plex playlist (the bottom bar's Playlists; the sidebar lists them itself).
function viewPlaylists() {
  topbar({ icon: 'playlist', title: 'Playlists', actions: `<button class="btn" id="plNew">${ic('plus')}New playlist</button>` });
  $('#plNew').onclick = newPlaylistHint;
  // No server: the downloaded ones.
  const offline = !S.plexPlaylists?.length && OFF.playlists.length > 0;
  const pls = offline ? OFF.playlists : S.plexPlaylists || [];
  if (!pls.length) {
    if (S.settings?.plex?.server_url) emptyState('playlist', 'No playlists yet', 'Playlists you make in Plex, or here from albums, show up here.', 'New playlist', newPlaylistHint);
    else emptyState('plex', 'Connect Plex', 'Your playlists come from your Plex server.', 'Connect Plex', () => go('plex'));
    return;
  }
  view().innerHTML = `${offline ? '<p class="muted" style="margin:0 0 16px">Plex can\'t be reached: these are your downloaded playlists, which play from this device.</p>' : ''}
    ${playlistCards(pls)}`;
  bindRoutes(view());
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

/* ---------- Library (the bottom bar's Library; "Browse" in the sidebar) ----------
   Every way into the music: artists, albums, tracks, genres, playlists, compilations, years, moods,
   styles and what's downloaded, as covers or as a list (the button at the top; CUSTOM.libView).
   Genres, moods, styles and release types come from Plex's own filters, so every genre an album
   has counts; a library folder (Windows) has each album's genre and year from its tags. */
const BROWSE = { values: {}, albums: {} }; // what Plex said, this session
// [id, icon, name, Plex only]
const LIB_CATS = [['artists', 'artist', 'Artists'], ['albums', 'album', 'Albums'], ['tracks', 'tracks', 'Tracks'], ['genres', 'tag', 'Genres'],
  ['playlists', 'playlist', 'Playlists'], ['compilations', 'stack', 'Compilations'], ['years', 'calendar', 'Years'], ['moods', 'smile', 'Moods', true],
  ['styles', 'layers', 'Styles', true], ['downloaded', 'download', 'Downloaded']];
// The Plex filter of each browsable list.
const BROWSE_FIELD = { genres: 'genre', moods: 'mood', styles: 'style' };
const BROWSE_NAME = { genres: 'Genres', moods: 'Moods', styles: 'Styles', years: 'Years', compilations: 'Compilations', downloaded: 'Downloaded' };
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
// with the most, compilations a compilation, years the newest year's, playlists and downloads a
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
  picks.artists = next((a) => a.artist === most);
  picks.compilations = next(isVarious);
  picks.years = next((a) => a.year === newest);
  for (const [id] of LIB_CATS) if (!picks[id]) picks[id] = next();
  const p = pl(S.plexPlaylists);
  if (p) picks.playlists = { url: p.art_url };
  const d = pl(OFF.playlists);
  if (d) picks.downloaded = { url: d.art_url };
  LIB_IMG.picks = picks;
  LIB_IMG.picksFor = `${day}|${S.albums.length}`;
  return picks;
}
// A tile's (or the banner's) picture: yours, else its usual one. Resolves to an address or null.
function libArt(id, size) {
  const mine = LIB_IMG.urls.get(id);
  if (mine) return Promise.resolve(mine);
  const d = libDefaultArt()[id];
  return d?.url ? Promise.resolve(d.url) : d?.album ? bigArt(d.album, size) : Promise.resolve(null);
}
const libShown = (x) => { const c = LIB_CATS.find((y) => y[0] === x.id); return !!c && (S.source === 'plex' || !c[3]); };
const libRoute = (id) => (['artists', 'albums', 'tracks', 'playlists'].includes(id) ? id : `browse:${id}`);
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
    downloaded: OFF.playlists.length ? `${plural(OFF.playlists.length, 'playlist')} • ${fmtBytes(OFF.size)}` : 'Nothing yet',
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
    ${cats.length ? '' : `<div class="empty"><p>Every tile is hidden.</p><button class="btn primary" data-route="customize">Choose the tiles</button></div>`}`;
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
  contextMenu(Math.max(8, r.left + r.width / 2 - 130), r.top + Math.min(r.height / 2, 60), [
    { head: name },
    { icon: 'image', label: 'Change the picture', hint: 'An image or GIF from this device', run: async () => { const f = await pickFile('image/*'); if (f && (await libImgSet(id, f))) redo(); } },
    ...(LIB_IMG.urls.has(id) ? [{ icon: 'album', label: 'Use the usual picture', hint: 'A cover from your library', run: async () => { await libImgClear(id); redo(); } }] : []),
    ...(id === 'hero' ? [] : [{ icon: 'up', label: 'Move it', hint: 'Hold it, then drag it where you want it', run: () => toast('Hold a tile, then drag it where you want it.', 'info') }]),
    { icon: 'x', label: id === 'hero' ? 'Hide the banner' : 'Hide this tile', run: hide },
    '-',
    { icon: 'palette', label: 'Show, hide and order them', hint: 'Customize › Library', run: () => go('customize') },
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

// browse:<list> (genres, moods, styles, years, compilations, downloaded), or browse:<field>:<value>:<name>
// for the albums with that genre, mood, style or year.
async function viewBrowse(arg) {
  const [what, key, name] = arg.split(':').map((x) => decodeURIComponent(x || ''));
  const field = BROWSE_FIELD[what];
  if (key !== undefined && key !== '' && name !== undefined) return browseAlbums(what, key, name);
  if (what === 'downloaded') { topbar({ icon: 'download', parent: 'Library', title: 'Downloads' }); browseDownloaded(); return; }
  topbar({ icon: LIB_CATS.find((c) => c[0] === what)?.[1] || 'library', parent: 'Library', title: BROWSE_NAME[what] || 'Library', actions: libViewBtn() });
  bindLibView();
  if (needLibrary()) return;
  if (what === 'compilations') { await browseCompilations(); return; }
  // [value, name, how many albums (when known)]
  let vals;
  if (what === 'years') {
    const by = new Map();
    S.albums.forEach((a) => { if (a.year) by.set(a.year, (by.get(a.year) || 0) + 1); });
    vals = [...by.entries()].sort((a, b) => b[0] - a[0]).map(([y, n]) => [String(y), String(y), n]);
  } else if (S.source !== 'plex') {
    // A library folder: each album's genre from its tags (no moods or styles).
    const by = new Map();
    S.albums.forEach((a) => { if (a.genre) by.set(a.genre, (by.get(a.genre) || 0) + 1); });
    vals = [...by.entries()].sort((a, b) => a[0].localeCompare(b[0])).map(([g, n]) => [g, g, n]);
  } else {
    if (!BROWSE.values[field]) {
      view().innerHTML = '<div class="spinner"></div>';
      try { BROWSE.values[field] = await invoke('plex_browse_values', { field }); } catch (e) {
        if (S.route === `browse:${arg}`) emptyState(LIB_CATS.find((c) => c[0] === what)[1], `No ${what} from Plex`, `Plex didn't list them. ${esc(String(e))}`, 'Try again', () => go(S.route, false));
        return;
      }
      if (S.route !== `browse:${arg}`) return;
    }
    vals = BROWSE.values[field].map((v) => [v.key, v.title, 0]);
  }
  if (!vals.length) {
    emptyState(LIB_CATS.find((c) => c[0] === what)[1], `No ${what} yet`, what === 'moods' || what === 'styles' ? `Plex adds ${what} to albums it has matched online. Refresh the library's metadata in Plex to get them.` : 'Your albums don\'t say.', '', null);
    return;
  }
  view().innerHTML = `<div class="lib-vals">${vals.map(([v, n, c]) => `<button class="lib-val" data-route="browse:${what === 'years' ? 'year' : field || 'genre'}:${encodeURIComponent(v)}:${encodeURIComponent(n)}" style="--h:${hueOf(n)}"><span>${esc(n)}</span>${c ? `<small>${plural(c, 'album')}</small>` : ''}</button>`).join('')}</div>`;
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
  let ids;
  if (field === 'year') ids = S.albums.filter((a) => String(a.year) === value).map((a) => a.id);
  else if (S.source !== 'plex') ids = S.albums.filter((a) => a.genre === value).map((a) => a.id);
  else {
    const k = `${field}:${value}`;
    if (!BROWSE.albums[k]) {
      view().innerHTML = '<div class="spinner"></div>';
      const route = S.route;
      try { BROWSE.albums[k] = await invoke('plex_browse_albums', { field, value }); } catch (e) {
        if (S.route === route) emptyState('album', 'Couldn\'t load them', esc(String(e)), 'Try again', () => go(route, false));
        return;
      }
      if (S.route !== route) return;
    }
    ids = BROWSE.albums[k];
  }
  showAlbums(ids, `No albums with ${name} yet.`);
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
  const ids = new Set(S.albums.filter(isVarious).map((a) => a.id));
  if (S.source === 'plex') {
    if (!BROWSE.albums.compilations) {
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
    BROWSE.albums.compilations.forEach((id) => ids.add(id));
  }
  showAlbums([...ids], 'No compilations: albums by Various Artists, or ones Plex calls compilations, show here.');
}

/* =====================================================================
   ALBUMS / ARTISTS
   ===================================================================== */
const CHIPS = [['all', 'All'], ['lossless', 'Lossless'], ['hires', 'Hi-res'], ['lossy', 'Lossy'], ['noart', 'No cover'], ['nofolder', 'No folder.jpg']];
// Plex's album list says nothing about formats or folder.jpg, so a Plex library only has these.
const chips = () => (S.source === 'local' ? CHIPS : CHIPS.filter(([k]) => k === 'all' || k === 'noart'));
const isPlexId = (id) => String(id).startsWith('plex:');
function filteredAlbums() {
  if (!chips().some(([k]) => k === S.chip)) S.chip = 'all';
  const q = S.q.trim().toLowerCase();
  return S.albums.filter((a) => {
    if (q && !`${a.artist} ${a.album} ${a.genre} ${a.year}`.toLowerCase().includes(q)) return false;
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
      ...(many ? [] : [pinItem({ t: 'album', id, name: a.album, sub: a.artist })]),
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
    { icon: 'edit', label: many ? 'Edit first album' : 'Edit tags', run: () => openAlbum(id) },
    { icon: 'globe', label: 'Find on MusicBrainz', run: () => openAlbum(id, { mb: true }) },
    { icon: 'image', label: many ? `Write folder.jpg for ${ids.length} albums` : 'Write folder.jpg', run: () => selAction('folderjpg', ids) },
    '-',
    { icon: 'device', label: many ? `Put ${ids.length} albums on a device…` : 'Put on a device…', run: () => selAction('device', ids) },
    { icon: 'playlist', label: 'New Plex playlist…', run: () => selAction('playlist', ids) },
    '-',
    { icon: 'artist', label: 'Go to artist', run: () => go(`artist:${a.artist}`) },
    { icon: 'folder', label: 'Open folder', run: () => invoke('open_path', { path: a.dir }) },
  ]);
}

function viewAlbums() {
  topbar({ icon: 'album', parent: 'Library', title: 'Albums', search: true, actions: `${libViewBtn()}<button class="btn" id="tbScan">${ic('sync')}${S.source === 'plex' ? 'Refresh' : 'Rescan'}</button>` });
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

function viewArtists() {
  topbar({ icon: 'artist', parent: 'Library', title: 'Artists', search: true, actions: libViewBtn() });
  bindLibView();
  if (needLibrary()) return;
  const draw = () => {
    const q = S.q.trim().toLowerCase();
    const by = new Map();
    for (const a of S.albums) {
      if (!by.has(a.artist)) by.set(a.artist, []);
      by.get(a.artist).push(a);
    }
    const list = [...by.entries()].filter(([n]) => !q || n.toLowerCase().includes(q)).sort((a, b) => a[0].localeCompare(b[0]));
    view().innerHTML = `<div class="albums" id="artistGrid">${list.map(([name, als]) => {
      const withArt = als.find((a) => a.has_art) || als[0];
      const url = S.art.get(withArt.id);
      return `<div class="album artist" data-artist="${esc(name)}" tabindex="0"><div class="cover" data-art="${esc(withArt.id)}">${url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${ic('artist')}</div>`}</div>
        <div class="t ellipsis">${esc(name)}</div><div class="a">${plural(als.length, 'album')}</div></div>`;
    }).join('') || '<div class="empty" style="grid-column:1/-1"><p>No artists match.</p></div>'}</div>`;
    const grid = $('#artistGrid');
    grid.onclick = (e) => { const c = e.target.closest('[data-artist]'); if (c) go(`artist:${c.dataset.artist}`); };
    grid.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.artist) go(`artist:${e.target.dataset.artist}`); };
    observeArt(grid);
  };
  $('#tbSearch').oninput = debounce((e) => { S.q = e.target.value; draw(); }, 150);
  draw();
}

/* An artist's page, as streaming apps lay them out: their photo big, on a backdrop in its colour,
   their name, Shuffle and Play, their biography, their five top songs, and their albums below,
   newest first. What Plex knows about them (plex_artist: photo, biography, genres, top songs)
   fills in when it arrives; until then, or without it, the newest album's cover stands in. */
const ARTISTS = new Map(); // name -> what Plex said about them, this session
function viewArtist(name) {
  topbar({ icon: 'artist', parent: 'Artists', title: name, actions: `${S.source === 'local' ? `<button class="btn desktop-only" id="arDev">${ic('device')}Put on a device</button>` : ''}${arTopActions(false)}` });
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
      const album = t.album_key ? `plex:${t.album_key}` : '';
      contextMenu(x, y, [
        { icon: 'play', label: 'Play', run: () => playTracks(a.top, i, false) },
        { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
        { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
        ...(album && S.albumById.has(album) ? ['-', { icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
      ]);
    };
    box.onclick = (e) => {
      const more = e.target.closest('[data-more]');
      if (more) { const r = more.getBoundingClientRect(); menu(+more.dataset.more, r.left - 160, r.bottom + 4); return; }
      const row = e.target.closest('.ar-song[data-i]');
      if (row) playTracks(a.top, +row.dataset.i, false); // the top songs, from this one
    };
    box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.i) playTracks(a.top, +e.target.dataset.i, false); };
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

/* =====================================================================
   TRACKS: every song, with search, sorting, filters and an A–Z index
   =====================================================================
   One list of every song: its cover, title, artist and rating (shown, not changed: ratings are
   set in the full-screen player), length and ⋮. Sorted by title, artist, album, plays or rating
   (the same one again: the other way round); filtered to lossless, rated or never-played songs;
   searched by title, artist and album. Sorted by a name, it's in letter sections with an A–Z index
   down the right edge to jump with. Only the rows on screen are drawn (a big library has tens of
   thousands). Shuffle and Play play the list as it is, filtered and sorted. */
const TR_ROW = 64;
const TR_HEAD = 34;
const TR_SORTS = [['title', 'Title'], ['artist', 'Artist'], ['album', 'Album'], ['plays', 'Plays'], ['rating', 'Rating']];
const TR_FILTERS = [['lossless', 'Lossless'], ['rated', 'Rated'], ['unplayed', 'Never played']];
const TR_LOSSLESS = ['flac', 'alac', 'wav', 'aiff', 'pcm', 'ape', 'wavpack'];
const TR_LETTERS = '#ABCDEFGHIJKLMNOPQRSTUVWXYZ'.split('');
const TR_WORDS = { title: ['A to Z', 'Z to A'], artist: ['by artist, A to Z', 'by artist, Z to A'], album: ['by album, A to Z', 'by album, Z to A'], plays: ['most played first', 'least played first'], rating: ['best rated first', 'lowest rated first'] };
const TR = { list: [], layout: null };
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

async function viewTracks() {
  topbar({ icon: 'tracks', parent: 'Library', title: 'Tracks' });
  if (needLibrary()) return;
  if (!S.tracks) {
    view().innerHTML = '<div class="spinner"></div>';
    S.tracks = await call('library_tracks').catch(() => []);
    if (!S.route.startsWith('tracks')) return;
  }
  if (!TR_SORTS.some(([k]) => k === S.tsort.key)) S.tsort = { key: 'title', dir: 1 };
  if (!S.tfilter) S.tfilter = new Set();
  view().innerHTML = `<div class="tr-page" id="trPage">
    <div class="tr-top">
      <button class="iconbtn tr-back" id="trBack" title="Back" aria-label="Back">${ic('back')}</button>
      <div class="tr-name"><h1>Tracks</h1><p id="trCount"></p></div>
      <button class="tr-round" id="trShuf" title="Shuffle" aria-label="Shuffle these songs">${ic('shuffle')}</button>
      <button class="tr-round" id="trPlay" title="Play" aria-label="Play these songs">${ic('play')}</button>
    </div>
    <label class="tr-search">${ic('search')}<input type="search" id="trQ" placeholder="Search songs, artists and albums" aria-label="Search songs" value="${esc(S.q)}" autocomplete="off"></label>
    <div class="tr-chips" id="trChips"></div>
    <div class="tr-list" id="trList"></div>
    <nav class="tr-index" id="trIndex" aria-label="Jump to a letter" hidden></nav>
  </div>`;
  $('#trBack').onclick = () => (R.idx > 0 ? back() : go('library'));
  $('#trShuf').onclick = () => trPlay(true);
  $('#trPlay').onclick = () => trPlay(false);
  $('#trQ').oninput = debounce((e) => { S.q = e.target.value; drawTracks(); }, 150);
  $('#trChips').onclick = (e) => {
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
  if (starsOn() && S.tracks.some((t) => !t.key)) loadRatings().then((got) => { if (got && S.route.startsWith('tracks')) drawTracks(true); });
}

// The songs shown: searched, filtered and sorted.
function trList() {
  const q = S.q.trim().toLowerCase();
  const f = S.tfilter;
  const list = S.tracks.filter((t) => (!q || `${t.title} ${t.artist} ${t.album}`.toLowerCase().includes(q))
    && (!f.has('lossless') || TR_LOSSLESS.includes((t.codec || '').toLowerCase()))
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
  const named = ['title', 'artist', 'album'].includes(S.tsort.key);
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
  const all = S.tracks.length;
  $('#trCount').textContent = `${n === all ? plural(n, 'song') : `${n.toLocaleString()} of ${plural(all, 'song')}`} · ${TR_WORDS[S.tsort.key][S.tsort.dir > 0 ? 0 : 1]}`;
  // Sort (the one in use lit), then the filters.
  $('#trChips').innerHTML = `<div class="tr-sort" role="group" aria-label="Sort by">${TR_SORTS.map(([k, l]) => `<button data-tsort="${k}" class="${S.tsort.key === k ? 'on' : ''}" aria-pressed="${S.tsort.key === k}">${l}</button>`).join('')}</div>
    <span class="tr-sep" aria-hidden="true"></span>
    ${TR_FILTERS.map(([k, l]) => `<button class="tr-chip ${S.tfilter.has(k) ? 'on' : ''}" data-tfilter="${k}" aria-pressed="${S.tfilter.has(k)}">${l}</button>`).join('')}`;
  $('#trPage').classList.toggle('indexed', L.named && n > 0);
  const idx = $('#trIndex');
  idx.hidden = !L.named || !n;
  idx.innerHTML = L.named ? TR_LETTERS.map((c) => `<button data-letter="${c}" class="${L.heads.has(c) ? '' : 'off'}" tabindex="-1" aria-label="${c === '#' ? 'Numbers and symbols' : c}">${c}</button>`).join('') : '';
  box.style.height = n ? `${L.height}px` : '';
  box.innerHTML = n ? '' : '<div class="empty"><p>No songs match.</p></div>';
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
// A tap plays the song (its album, from there); ⋮, a right-click or a long-press opens its menu.
function trBindList() {
  const box = $('#trList');
  box.onclick = (e) => {
    const more = e.target.closest('[data-more]');
    if (more) { trMenu(+more.dataset.more, more); return; }
    const r = e.target.closest('.tr-row');
    if (!r) return;
    const t = TR.list[+r.dataset.i];
    if (t) playAlbum(t.album_id, 'play', { startPath: t.path });
  };
  box.oncontextmenu = (e) => {
    const r = e.target.closest('.tr-row');
    if (!r) return;
    e.preventDefault();
    trMenu(+r.dataset.i, null, e.clientX, e.clientY, r);
  };
}
function trMenu(i, anchor, x, y, row) {
  const t = TR.list[i];
  if (!t) return;
  const a = S.albumById.get(t.album_id);
  row?.classList.add('ctx');
  const items = [
    { icon: 'play', label: 'Play', run: () => playAlbum(t.album_id, 'play', { startPath: t.path }) },
    { icon: 'next', label: 'Play next', run: () => playAlbum(t.album_id, 'next', { onlyPath: t.path }) },
    { icon: 'queue', label: 'Add to queue', run: () => playAlbum(t.album_id, 'queue', { onlyPath: t.path }) },
    ...(canShare(t) ? [{ icon: 'users', label: 'Share with a friend…', run: () => shareSong(t) }] : []),
    '-',
    ...(isPlexId(t.album_id) ? [] : [
      { icon: 'edit', label: 'Edit album tags', run: () => openAlbum(t.album_id) },
      { icon: 'globe', label: 'Find album on MusicBrainz', run: () => openAlbum(t.album_id, { mb: true }) },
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
  const keyed = list.filter((t) => t.key);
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

/* =====================================================================
   PLAYLIST
   ===================================================================== */
/* A playlist's page: its cover, and beside it its name, how many songs and how long, and its
   description (from Plex), over its cover blurred (or another background: CUSTOM.plBg); then
   Shuffle, Play, Download and a ⋮ menu in glass, and its songs, each with its own cover, on a glass
   panel (the glass in the cover's colour, or another: CUSTOM.plGlass). */
// A Plex picture at a bigger size (Plex's transcoder makes it at whatever width and height it's asked).
const plexBigger = (url, size) => (url ? url.replace(/([?&](?:width|height)=)\d+/g, `$1${size}`) : '');
const PL_BGS = [['blur', 'Blurred top'], ['wash', 'Blurred page'], ['fade', 'Colour fade'], ['plain', 'Plain']];
// The glass's colours, as CSS variables: its panel, its buttons and their edges.
function plGlassVars(g = CUSTOM.plGlass) {
  if (g === 'clear') return '--plg:rgb(255 255 255 / .07);--plg-btn:rgb(255 255 255 / .12);--plg-line:rgb(255 255 255 / .15)';
  if (g === 'dark') return '--plg:rgb(0 0 0 / .32);--plg-btn:rgb(0 0 0 / .4);--plg-line:rgb(255 255 255 / .09)';
  if (/^#[0-9a-f]{6}$/i.test(g)) {
    const [h, s, l] = hexHsl(g);
    const L = Math.max(42, Math.min(l, 62));
    return `--plg:hsl(${h} ${s}% ${L}% / .17);--plg-btn:hsl(${h} ${s}% ${L}% / .3);--plg-line:hsl(${h} ${s}% ${Math.min(L + 22, 90)}% / .3)`;
  }
  // From the cover: its colour (--ar-h, --ar-s, set as the page opens), light and see-through.
  return '--plg:hsl(var(--ar-h) var(--ar-s) 62% / .13);--plg-btn:hsl(var(--ar-h) var(--ar-s) 62% / .2);--plg-line:hsl(var(--ar-h) var(--ar-s) 82% / .17)';
}
// The page's background and glass as they're set now (again whenever they're changed).
function plApplyLook() {
  const page = $('#plPage');
  if (!page) return;
  // With no cover there's nothing to blur: the colour fade instead.
  page.dataset.bg = !page.dataset.art && (CUSTOM.plBg === 'blur' || CUSTOM.plBg === 'wash') ? 'fade' : CUSTOM.plBg;
  page.style.cssText = plGlassVars();
}
// The glass colours to pick from: the cover's, clear, dark, the accent colours or any other.
function plGlassSwatches(autoBg) {
  const cur = CUSTOM.plGlass;
  const sw = (val, bg, label, inner = '') => `<button class="vc-sw ${inner ? 'auto' : ''} ${cur === val ? 'on' : ''}" data-plglass="${val}" style="background:${bg}" title="${esc(label)}" aria-label="${esc(label)}" aria-pressed="${cur === val}">${inner}</button>`;
  const own = /^#/.test(cur) && !ACCENTS.some(([hex]) => hex === cur);
  return `<div class="vc-swatches">${sw('art', autoBg, 'From the cover', 'Auto')}${sw('clear', 'linear-gradient(135deg, #ffffff66, #ffffff12)', 'Clear')}${sw('dark', '#000', 'Dark')}${ACCENTS.map(([hex, name]) => sw(hex, hex, name)).join('')}</div>
    <label class="vc-any">Any colour <input type="color" data-plglass-any value="${/^#/.test(cur) ? cur : '#7a8aa6'}">${own ? '<span class="pill blue">In use</span>' : ''}</label>`;
}
// ⋮ › Background and glass: picked here, seen on the page behind straight away. For every playlist.
function plLookPanel() {
  const draw = () => `
    <div class="pl-look-row"><span class="k">Background</span>
      <div class="seg" role="group">${PL_BGS.map(([v, l]) => `<button class="${CUSTOM.plBg === v ? 'on' : ''}" data-plbg="${v}" aria-pressed="${CUSTOM.plBg === v}">${l}</button>`).join('')}</div></div>
    <div class="pl-look-row"><span class="k">Glass</span>${plGlassSwatches('hsl(var(--ar-h) var(--ar-s) 40%)')}</div>
    <p class="hint">For every playlist. It's also in Customize › Playlist page.</p>`;
  const m = modal('Background and glass', draw(), '<button class="btn primary" data-close>Done</button>');
  m.classList.add('np-colpanel', 'pl-lookpanel');
  S.modal[0].classList.add('clear'); // no dark scrim: the page shows behind
  const body = $('.modal-body', m);
  const set = (fn) => { setCustom(fn); plApplyLook(); body.innerHTML = draw(); };
  body.onclick = (e) => {
    const b = e.target.closest('[data-plbg]');
    if (b) { set((x) => { x.plBg = b.dataset.plbg; }); return; }
    const g = e.target.closest('[data-plglass]');
    if (g) set((x) => { x.plGlass = g.dataset.plglass; });
  };
  // Any colour: shows while it's dragged, kept when let go.
  body.oninput = (e) => { if (e.target.matches('[data-plglass-any]') && $('#plPage')) $('#plPage').style.cssText = plGlassVars(e.target.value.toLowerCase()); };
  body.onchange = (e) => { if (e.target.matches('[data-plglass-any]')) set((x) => { x.plGlass = e.target.value.toLowerCase(); }); };
}
// ⋮ › Edit description: kept in Plex (its "summary"), so Plex's own apps show it too.
function describePlaylist(p) {
  const m = modal('Description', `<textarea id="plDescIn" rows="4" maxlength="2000" placeholder="What's in this playlist" style="width:100%;box-sizing:border-box;resize:vertical">${esc(p.summary || '')}</textarea>
    <p class="muted small" style="margin-bottom:0">Saved in Plex, so its other apps show it too. Leave it empty for none.</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="plDescGo">Save</button>');
  const input = $('#plDescIn', m);
  input.focus();
  $('#plDescGo', m).onclick = async () => {
    const summary = input.value.trim();
    if (summary === (p.summary || '')) { closeModal(); return; }
    try { await call('plex_playlist_summary', { key: p.key, summary }); } catch { return; }
    closeModal();
    await loadPlaylists();
    renderNav();
    toast(summary ? 'Description saved.' : 'Description removed.', 'ok');
    if (S.route === `playlist:${p.key}`) go(S.route, false);
  };
}
async function viewPlaylist(key) {
  const kept = offlineOf(key);
  const p = (S.plexPlaylists || []).find((x) => x.key === key)
    || (kept ? { key, title: kept.title, art_url: kept.art_url, count: kept.count, duration: kept.duration } : { key, title: 'Playlist', count: 0, duration: 0 });
  topbar({ icon: 'playlist', art: p.art_url, parent: 'Playlists', title: p.title, actions: arTopActions(!!(S.plexPlaylists || []).find((x) => x.key === key)) });
  const metaOf = (n, secs) => [n ? plural(n, 'song') : '', secs ? fmtLong(secs) : ''].filter(Boolean).map(esc).join(' · ');
  view().innerHTML = `<div class="pl-page" id="plPage" data-art="${p.art_url ? '1' : ''}">
    <div class="pl-bg" aria-hidden="true">${p.art_url ? `<img class="pl-bg-img" src="${esc(p.art_url)}" alt="">` : ''}</div>
    <section class="pl-head">
      <div class="pl-art" id="plArt">${p.art_url ? `<img src="${esc(p.art_url)}" alt="">` : ic('playlist')}</div>
      <div class="pl-info">
        <div>
          <p class="pl-kind" id="plKind">${p.smart ? 'Smart playlist' : 'Playlist'}</p>
          <h1 class="pl-name">${esc(p.title)}</h1>
          <p class="pl-meta" id="plMeta">${metaOf(p.count, p.duration)}</p>
        </div>
        <p class="pl-desc" id="plDesc" ${p.summary ? '' : 'hidden'}>${esc(p.summary || '')}</p>
      </div>
    </section>
    <div class="pl-btns">
      <button class="pl-gbtn" id="plShuf" title="Shuffle" aria-label="Shuffle ${esc(p.title)}" disabled>${ic('shuffle')}</button>
      <button class="ar-play pl-play" id="plPlay" aria-label="Play ${esc(p.title)}" disabled>${ic('play')}Play</button>
      <button class="pl-gbtn pl-fav" id="plFav"></button>
      <button class="pl-gbtn dl-btn" id="plDl" data-key="${esc(key)}" aria-haspopup="menu"></button>
      <button class="pl-gbtn" id="plMore" title="More" aria-label="More" aria-haspopup="menu">${ic('moreV')}</button>
    </div>
    <div class="pl-notes" id="plNotes"></div>
    <div class="ar-songs pl-songs" id="plSongs">${'<div class="ar-song pl-song wait"><span class="ar-sart"></span><span class="ar-st"><b></b><small></small></span></div>'.repeat(Math.max(1, Math.min(p.count || 6, 12)))}</div>
  </div>`;
  plApplyLook();
  // A description longer than two lines: a tap shows all of it.
  requestAnimationFrame(() => {
    const d = $('#plDesc');
    if (!d || d.hidden || d.scrollHeight <= d.clientHeight + 2) return;
    d.classList.add('more');
    d.tabIndex = 0;
    d.title = 'Show all';
    d.onclick = () => d.classList.toggle('open');
    d.onkeydown = (e) => { if (e.key === 'Enter') d.classList.toggle('open'); };
  });
  // As on an album's page: the top bar floats over the backdrop, and turns solid (with the
  // playlist's name) once the big name has scrolled under it.
  S.onScroll = () => {
    const n = $('.pl-name');
    if (n) document.body.classList.toggle('ar-solid', n.getBoundingClientRect().bottom < $('#topbar').getBoundingClientRect().bottom);
  };
  document.body.classList.add('ar-on');
  document.body.classList.remove('ar-solid');
  const stillHere = () => S.route === `playlist:${key}` && $('#plSongs');
  // The backdrop in the cover's colour; the cover sharper once a bigger one is in.
  document.documentElement.style.setProperty('--ar-s', '0%');
  const tint = (f) => {
    if (!f || f.failed) return;
    const [h, s] = f.auto;
    document.documentElement.style.setProperty('--ar-h', String(h));
    document.documentElement.style.setProperty('--ar-s', `${Math.min(s, 55)}%`);
  };
  const found = npFound(p.art_url, (f) => { if (stillHere()) tint(f); });
  if (found) tint(found);
  const big = plexBigger(p.art_url, 800);
  if (big && big !== p.art_url) {
    const img = new Image();
    img.onload = () => { const box = $('#plArt'); if (stillHere() && box) box.innerHTML = `<img src="${esc(big)}" alt="">`; };
    img.src = big;
  }
  paintDl();
  $('#plDl').onclick = (e) => dlMenu(e.currentTarget, p);
  favButton($('#plFav'), 'pl', key, p.title);
  let tracks = null;
  // No server, but downloaded: the songs as they were saved, played from this device.
  let offline = false;
  bindArTop(() => shareWithFriend({ title: p.title, keys: async () => (tracks || await call('plex_playlist_tracks', { key })).map((t) => t.key) }));
  // CSVs go to a file and devices are synced from Windows: Windows only.
  $('#plMore').onclick = (e) => npMenuAt(e.currentTarget, [
    ...(tracks?.length ? [
      { icon: 'next', label: 'Play next', run: () => enqueue(tracks.map((t) => ({ ...t })), true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue(tracks.map((t) => ({ ...t }))) },
      '-',
    ] : []),
    pinItem({ t: 'playlist', id: key, name: p.title }),
    { icon: 'palette', label: 'Background and glass…', hint: 'For every playlist', run: plLookPanel },
    ...(offline ? [] : [
      { icon: 'edit', label: 'Rename…', run: () => renamePlaylist(p) },
      { icon: 'edit', label: p.summary ? 'Edit description…' : 'Add a description…', run: () => describePlaylist(p) },
    ]),
    ...(offline ? [] : [{ icon: 'image', label: 'Change cover…', run: () => changePlaylistCover(p) }]),
    { icon: 'share', label: 'Copy to Spotify…', run: () => copyToSpotify(p) },
    ...(IS_ANDROID ? [] : [
      { icon: 'import', label: 'Save as CSV file…', run: () => exportPlaylistCsv(p) },
      { icon: 'device', label: 'Put on a device…', run: () => chooseDevice(`Put "${p.title}" on a device`, 'Its tracks are copied (and converted if needed), and a playlist file is written when the device supports it. Changes in Plex are picked up on every sync.', (cfg) => {
        cfg.selection.playlists = [...new Set([...(cfg.selection.playlists || []), key])];
        cfg.selection.playlist_names = { ...(cfg.selection.playlist_names || {}), [key]: p.title };
      }) },
    ]),
  ]);
  try {
    tracks = await call('plex_playlist_tracks', { key }, { quiet: !!kept });
  } catch {
    tracks = kept ? await invoke('offline_tracks', { key }).catch(() => null) : null;
    if (!tracks) { if (stillHere()) $('#plSongs').innerHTML = ''; return; }
    offline = true;
  }
  if (!stillHere()) return;
  const play = $('#plPlay');
  const shuf = $('#plShuf');
  play.onclick = () => playTracks(tracks, 0, false);
  shuf.onclick = () => playTracks(tracks, 0, true);
  // Songs can be reordered and removed, except in smart playlists (Plex fills those from rules).
  // Each change shows at once and is sent to Plex in order; if Plex refuses, it's put back.
  const editable = !p.smart && !offline;
  let chain = Promise.resolve();
  const send = (fn) => (chain = chain.then(fn, fn));
  const refreshMeta = () => loadPlaylists().then(renderNav).catch(() => {});
  const stars = starsOn();
  // On a computer, songs are dragged to reorder them; on a phone, moved from their ⋮ menu (or a long-press).
  // (By touch, on the phone: hold a song, then drag it up or down; plTouchDrag.)
  const drag = editable && !NARROW() && !IS_ANDROID;
  // Songs Plex has that the scanned library doesn't only matter for syncing to devices (Windows).
  const local = S.source === 'local';
  const box = $('#plSongs');
  const draw = () => {
    if (!stillHere()) return;
    $('#plMeta').innerHTML = metaOf(tracks.length, tracks.reduce((n, t) => n + (t.duration || 0), 0));
    $('#plKind').textContent = offline ? 'Downloaded playlist' : p.smart ? 'Smart playlist' : 'Playlist';
    play.disabled = shuf.disabled = !tracks.length;
    const missing = local ? tracks.filter((t) => !t.in_library).length : 0;
    const hint = offline ? 'Offline: the downloaded songs, played from this device.'
      : p.smart ? 'Plex picks a smart playlist\'s songs, so they can\'t be moved or removed here.' : !editable || tracks.length < 2 ? '' : drag ? 'Drag songs to reorder them.' : 'Hold a song, then drag it up or down to move it.';
    $('#plNotes').innerHTML = `${hint ? `<p class="pl-hint">${hint}</p>` : ''}${missing ? `<div class="note">${missing === 1 ? "1 song isn't in your scanned library, so it won't sync to devices (it still plays)" : `${missing.toLocaleString()} songs aren't in your scanned library, so they won't sync to devices (they still play)`}. Rescan the library, or check the path mapping on the Plex page.</div>` : ''}`;
    box.innerHTML = tracks.slice(0, 3000).map((t, i) => {
      const gone = local && !t.in_library;
      return `<div class="ar-song pl-song${gone ? ' missing' : ''}" data-i="${i}" data-key="${esc(t.key)}" tabindex="0"${drag ? ' draggable="true"' : ''}${gone ? ' title="Not in your scanned library, so it won\'t sync. It can still play."' : ''}>
        <span class="ar-sart">${t.art_url ? `<img src="${esc(t.art_url)}" alt="" loading="lazy" decoding="async" draggable="false">` : ic('tracks')}</span>
        <span class="ar-st"><b>${OFF.files.has(t.key) ? `<span class="dl-mark" title="On this device">${ic('download')}</span>` : ''}${esc(t.title)}</b><small class="pl-sub"><span>${esc(t.artist)}</span>${stars && t.key && ratingOf(t) ? starsHtml(t.key, ratingOf(t), true) : ''}</small></span>
        <span class="d">${fmtDur(t.duration)}</span>
        <button class="iconbtn ar-dots" data-more="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>`;
    }).join('') || '<p class="muted">This playlist has no songs.</p>';
    markPlaying();
  };
  const moveTo = (from, to) => {
    if (from === to || to < 0 || to >= tracks.length) return;
    const [t] = tracks.splice(from, 1);
    tracks.splice(to, 0, t);
    const after = to > 0 ? tracks[to - 1].item_id : null;
    draw();
    send(() => call('plex_playlist_move', { key, itemId: t.item_id, after }).catch(() => {
      // Put it back where it was.
      const at = tracks.indexOf(t);
      if (at >= 0) { tracks.splice(at, 1); tracks.splice(Math.min(from, tracks.length), 0, t); draw(); }
    }));
  };
  const removeAt = (i) => {
    const t = tracks[i];
    const after = i > 0 ? tracks[i - 1].item_id : null;
    tracks.splice(i, 1);
    draw();
    send(() => call('plex_playlist_remove', { key, itemId: t.item_id }).then(() => {
      refreshMeta();
      toast(`Removed "${t.title}" from ${p.title}.`, 'ok', 8000, { label: 'Undo', run: () => send(() => call('plex_playlist_restore', { key, trackKey: t.key, after }).then((itemId) => {
        t.item_id = itemId;
        const at = after ? tracks.findIndex((x) => x.item_id === after) + 1 : 0;
        tracks.splice(at, 0, t);
        draw();
        refreshMeta();
      }).catch(() => {})) });
    }).catch(() => { tracks.splice(i, 0, t); draw(); }));
  };
  // A song's menu: from its ⋮ (under it), or a right-click or long-press (where it was).
  const songMenu = (i, anchor, x, y) => {
    const t = tracks[i];
    if (!t) return;
    const album = t.album_key ? `plex:${t.album_key}` : '';
    const items = [
      { icon: 'play', label: 'Play from here', run: () => playTracks(tracks, i, false) },
      { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
      ...(offline ? [] : [{ icon: 'playlistAdd', label: 'Add to playlist…', run: () => npAddToPlaylist(anchor || $(`.pl-song[data-i="${i}"]`, box), t) }]),
      ...(offline || !canShare(t) ? [] : [{ icon: 'share', label: 'Share with a friend…', run: () => shareSong(t) }]),
      ...(album && S.albumById.has(album) ? [{ icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
      ...(editable ? ['-',
        { icon: 'up', label: 'Move to top', run: () => moveTo(i, 0) },
        { icon: 'down', label: 'Move to bottom', run: () => moveTo(i, tracks.length - 1) },
        { icon: 'stop', label: 'Remove from playlist', run: () => removeAt(i) },
      ] : []),
    ];
    if (anchor) npMenuAt(anchor, items); else contextMenu(x, y, items);
  };
  // Covers that can't be had (no connection, for a downloaded playlist): the plain square instead.
  box.addEventListener('error', (e) => { if (e.target.tagName === 'IMG') e.target.remove(); }, true);
  box.onclick = (e) => {
    if (e.target.closest('.stars')) return;
    const dots = e.target.closest('[data-more]');
    if (dots) { songMenu(+dots.dataset.more, dots); return; }
    const row = e.target.closest('.pl-song[data-i]');
    if (row) playTracks(tracks, +row.dataset.i, false); // the playlist, from this song
  };
  box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.dataset.i) playTracks(tracks, +e.target.dataset.i, false); };
  box.oncontextmenu = (e) => {
    const row = e.target.closest('.pl-song[data-i]');
    if (!row) return;
    e.preventDefault();
    songMenu(+row.dataset.i, null, e.clientX, e.clientY);
  };
  if (drag) {
    // Drag and drop: a line shows where the song will land.
    let from = -1;
    const clear = () => $$('.drop-above, .drop-below', box).forEach((x) => x.classList.remove('drop-above', 'drop-below'));
    const target = (e) => {
      const r = e.target.closest('.pl-song[data-i]');
      if (!r) return null;
      const rect = r.getBoundingClientRect();
      return { r, below: e.clientY > rect.top + rect.height / 2 };
    };
    box.ondragstart = (e) => {
      const r = e.target.closest('.pl-song[data-i]');
      if (!r) return;
      from = +r.dataset.i;
      e.dataTransfer.effectAllowed = 'move';
      e.dataTransfer.setData('text/plain', tracks[from].title);
      r.classList.add('dragging');
    };
    box.ondragover = (e) => {
      const at = from >= 0 && target(e);
      if (!at) return;
      e.preventDefault();
      e.dataTransfer.dropEffect = 'move';
      clear();
      at.r.classList.add(at.below ? 'drop-below' : 'drop-above');
    };
    box.ondrop = (e) => {
      const at = from >= 0 && target(e);
      clear();
      if (!at) return;
      e.preventDefault();
      let to = +at.r.dataset.i + (at.below ? 1 : 0);
      if (to > from) to--;
      const f = from;
      from = -1;
      moveTo(f, to);
    };
    box.ondragend = () => { from = -1; clear(); $$('.dragging', box).forEach((x) => x.classList.remove('dragging')); };
  }
  if (editable) plTouchDrag(box, moveTo, (i, row) => songMenu(i, $('[data-more]', row)));
  draw();
}

/* Moving a playlist's songs by touch: hold one (it lifts), then drag it up or down; the others step
   aside to show where it'll go, and it drops into that place when let go. Let go without moving and
   its menu opens instead. Near the top or bottom of the screen the page scrolls. (As the Library
   page's tiles move: libDrag.) */
function plTouchDrag(box, onMove, onMenu) {
  const G = { g: null, touchAt: 0, quiet: 0 };
  const main = $('#main');
  const start = (x, y, target) => {
    if (G.g || target.closest('[data-more]')) return;
    const row = target.closest('.pl-song[data-i]');
    if (!row) return;
    const g = { row, x0: x, y0: y, x, y, mode: 'wait' };
    g.timer = setTimeout(() => lift(g), 420);
    G.g = g;
  };
  const lift = (g) => {
    if (G.g !== g || g.mode !== 'wait' || !g.row.isConnected) return;
    g.mode = 'held';
    g.rows = $$('.pl-song[data-i]', box);
    g.mids = g.rows.map((r) => r.offsetTop + r.offsetHeight / 2);
    g.h = g.row.offsetHeight;
    g.from = g.to = g.rows.indexOf(g.row);
    g.top0 = main.scrollTop;
    box.classList.add('dragging');
    g.row.classList.add('lifted');
    navigator.vibrate?.(12);
    edge(g);
  };
  // The lifted song under the finger; the ones between where it was and where it'd go, a place over.
  const place = (g) => {
    const dy = g.y - g.y0 + (main.scrollTop - g.top0);
    g.row.style.transform = `translateY(${dy}px) scale(1.02)`;
    const mid = g.mids[g.from] + dy;
    let to = g.from;
    while (to + 1 < g.mids.length && mid > g.mids[to + 1]) to++;
    while (to - 1 >= 0 && mid < g.mids[to - 1]) to--;
    if (to === g.to) return;
    const lo = Math.min(g.from, g.to, to);
    const hi = Math.max(g.from, g.to, to);
    for (let k = lo; k <= hi; k++) {
      if (k === g.from) continue;
      const shift = g.from < to && k > g.from && k <= to ? -g.h : to < g.from && k >= to && k < g.from ? g.h : 0;
      g.rows[k].style.transform = shift ? `translateY(${shift}px)` : '';
    }
    g.to = to;
  };
  const edge = (g) => {
    if (G.g !== g || (g.mode !== 'drag' && g.mode !== 'held')) return;
    if (g.mode === 'drag') {
      const r = main.getBoundingClientRect();
      const top = r.top + 90;
      const bottom = r.bottom - 170; // (clear of the player and bottom bar)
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
      if (Math.abs(y - g.y0) < 6) return true;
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
    if (g.mode === 'wait') return; // a tap: it plays
    G.quiet = Date.now() + 450;
    box.classList.remove('dragging');
    g.rows.forEach((r) => { r.style.transform = ''; });
    g.row.classList.remove('lifted');
    if (g.mode === 'held') { if (!cancelled) onMenu(+g.row.dataset.i, g.row); return; }
    if (!cancelled && g.to !== g.from) onMove(+g.rows[g.from].dataset.i, +g.rows[g.to].dataset.i);
  };
  box.addEventListener('touchstart', (e) => {
    G.touchAt = Date.now();
    if (e.touches.length !== 1) { end(true); return; }
    start(e.touches[0].clientX, e.touches[0].clientY, e.target);
  }, { passive: true });
  box.addEventListener('touchmove', (e) => { if (G.g && move(e.touches[0].clientX, e.touches[0].clientY) && e.cancelable) e.preventDefault(); }, { passive: false });
  box.addEventListener('touchend', () => end());
  box.addEventListener('touchcancel', () => end(true));
  // A long press is ours here (it lifts the song), not the phone's menu.
  box.addEventListener('contextmenu', (e) => { if (Date.now() - G.touchAt < 800) { e.preventDefault(); e.stopImmediatePropagation(); } }, true);
  box.addEventListener('click', (e) => { if (Date.now() < G.quiet) { e.stopPropagation(); e.preventDefault(); } }, true);
}

// An image picked on the page (Android has no file path to give), at most `max` pixels across, as a
// JPEG data URL; as it is when it can't be drawn here (the app then reads it itself).
async function imageDataUrl(file, max = 1500) {
  let blob = file;
  try {
    const bmp = await createImageBitmap(file);
    const k = Math.min(1, max / Math.max(bmp.width, bmp.height));
    const c = document.createElement('canvas');
    c.width = Math.max(1, Math.round(bmp.width * k));
    c.height = Math.max(1, Math.round(bmp.height * k));
    c.getContext('2d').drawImage(bmp, 0, 0, c.width, c.height);
    bmp.close?.();
    blob = (await new Promise((done) => c.toBlob(done, 'image/jpeg', 0.92))) || file;
  } catch { /* sent as it is */ }
  return new Promise((done, fail) => {
    const r = new FileReader();
    r.onload = () => done(r.result);
    r.onerror = () => fail(r.error);
    r.readAsDataURL(blob);
  });
}
async function changePlaylistCover(p) {
  if (IS_ANDROID) {
    // The phone's own picker (photos, files); the image goes to the app as data.
    const file = await pickFile('image/*');
    if (!file) return;
    let data;
    try { data = await imageDataUrl(file); } catch { toast('That image couldn\'t be read. Try a JPEG or PNG.', 'warn'); return; }
    toast(`Sending the cover to Plex…`, 'info', 3000);
    try { await call('plex_playlist_cover_data', { key: p.key, data }); } catch { return; }
  } else {
    let path;
    try { path = await call('pick_file', { title: `Choose a cover for "${p.title}"`, kind: 'image' }); } catch { return; }
    if (!path) return;
    try { await call('plex_playlist_cover', { key: p.key, path }); } catch { return; }
  }
  await loadPlaylists();
  renderNav();
  toast('Cover updated in Plex.', 'ok');
  if (S.route === `playlist:${p.key}`) go(S.route, false);
}
function renamePlaylist(p) {
  const m = modal('Rename playlist', `<input type="text" id="plNewName" value="${esc(p.title)}" style="width:100%">`,
    '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="plRenGo">Rename</button>');
  const input = $('#plNewName', m);
  input.focus();
  input.select();
  const save = async () => {
    const title = input.value.trim();
    if (!title || title === p.title) { closeModal(); return; }
    try { await call('plex_playlist_rename', { key: p.key, title }); } catch { return; }
    closeModal();
    await loadPlaylists();
    renderNav();
    toast(`Renamed to "${title}".`, 'ok');
    if (S.route === `playlist:${p.key}`) go(S.route, false);
  };
  $('#plRenGo', m).onclick = save;
  input.onkeydown = (e) => { if (e.key === 'Enter') save(); };
}

/* ---------- playlists out: CSV file (any service) and Spotify ---------- */
async function copyText(text) {
  try { await navigator.clipboard.writeText(text); return true; } catch { /* fall back below */ }
  const ta = document.createElement('textarea');
  ta.value = text;
  document.body.append(ta);
  ta.select();
  const ok = document.execCommand('copy');
  ta.remove();
  return ok;
}
async function exportPlaylistCsv(p) {
  const safe = p.title.replace(/[\\/:*?"<>|]+/g, ' ').trim() || 'Playlist';
  let path;
  try { path = await call('pick_save_file', { title: `Save "${p.title}" as a CSV file`, name: `${safe}.csv`, ext: 'csv' }); } catch { return; }
  if (!path) return;
  let r;
  try { r = await runJob('export', () => call('playlist_export_csv', { key: p.key, name: p.title, path })); } catch { return; }
  toast(`Saved ${plural(r.tracks, 'song')} to ${r.path.split(/[\\/]/).pop()}${r.with_isrc ? ` (${r.with_isrc.toLocaleString()} with exact song IDs)` : ''}.\nTo add it to Deezer, Apple Music or another service, upload the file to TuneMyMusic or Soundiiz.`, 'ok', 12000);
}
// Spotify's explanations can be long (what its rules allow), so show them in a window, not a toast.
function spotifyProblem(title, err, retry) {
  const m = modal(title, `<p style="margin:0;white-space:pre-wrap">${esc(String(err))}</p>`,
    `<button class="btn ghost" data-close>Close</button>${retry ? '<button class="btn primary" id="spRetry">Try again</button>' : ''}`);
  const again = $('#spRetry', m);
  if (again) again.onclick = () => { closeModal(); retry(); };
}
// Make sure Plex Hub is connected to Spotify (walking through the one-time setup if not), then go on.
async function spotifySetup(onConnected) {
  const st = await call('spotify_status').catch(() => null);
  if (!st) return;
  if (st.connected) { onConnected?.(st); return; }
  const m = modal('Connect to Spotify', `
    <p class="muted" style="margin-top:0">Spotify only lets apps add playlists through a developer app that you own. Setting one up is free, takes a few minutes and is done once. The account that owns it needs Spotify Premium.</p>
    <ol class="sp-steps">
      <li>Open the <a href="#" id="spDash">Spotify developer dashboard</a> and sign in with the Spotify account you listen with (the one with Premium). Choose <b>Create app</b>, or open the app you already have there.</li>
      <li>Give it any name and description. Under <b>Redirect URIs</b>, add exactly this address:<br><span class="sp-uri"><code>${esc(st.redirect_uri)}</code><button class="btn sm ghost" id="spCopy">Copy</button></span></li>
      <li>If it asks which APIs you'll use, choose <b>Web API</b>. Accept the terms and save.</li>
      <li>In the app's <b>Settings</b>, copy the <b>Client ID</b> and paste it here:</li>
    </ol>
    <input type="text" id="spId" placeholder="Client ID" value="${esc(st.client_id)}" spellcheck="false" style="width:100%">
    <p class="muted small" style="margin-bottom:0">Then choose Connect. Your browser asks you to allow Plex Hub on your Spotify account: approve it with the same account that owns the developer app (or one added under the app's User Management), and come back here.</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="spGo">Connect</button>');
  $('#spDash', m).onclick = (e) => { e.preventDefault(); invoke('open_path', { path: 'https://developer.spotify.com/dashboard' }); };
  $('#spCopy', m).onclick = async () => { if (await copyText(st.redirect_uri)) toast('Copied.', 'ok', 1500); };
  $('#spGo', m).onclick = async () => {
    const id = $('#spId', m).value.trim();
    if (!/^[0-9a-f]{32}$/i.test(id)) { toast("That doesn't look like a Client ID. It's 32 letters and numbers, on your app's Settings page at Spotify.", 'warn', 7000); return; }
    try { await saveSettings((s) => { s.spotify.client_id = id; }); } catch { return; }
    closeModal();
    let res;
    try { res = await runJob('spotifyauth', () => call('spotify_connect', {}, { quiet: true })); } catch (e) {
      if (String(e) !== 'Cancelled') spotifyProblem("Couldn't connect to Spotify", e, () => spotifySetup(onConnected));
      return;
    }
    S.settings = await call('get_settings', {}, { quiet: true }).catch(() => S.settings);
    toast(`Connected to Spotify${res.user ? ` as ${res.user}` : ''}.`, 'ok');
    if (S.route === 'settings') go('settings', false);
    onConnected?.(res);
  };
}
function copyToSpotify(p) {
  spotifySetup(async () => {
    let r;
    try { r = await runJob('spotify', () => call('spotify_copy_playlist', { key: p.key, name: p.title }, { quiet: true })); } catch (e) {
      if (String(e) !== 'Cancelled') spotifyProblem(`Couldn't copy "${p.title}" to Spotify`, e, () => copyToSpotify(p));
      return;
    }
    if (r.cancelled) { toast('Stopped. Nothing was added to Spotify.', 'info'); return; }
    const m = modal('Copied to Spotify', `
      <p style="margin-top:0"><b>${r.added.toLocaleString()} of ${plural(r.total, 'song')}</b> from "${esc(r.name)}" are in a new private playlist on your Spotify${r.by_isrc ? `, ${r.by_isrc.toLocaleString()} of them matched exactly by song ID` : ''}.</p>
      ${r.missing.length ? `<p class="muted">${plural(r.missing.length, 'song')} couldn't be found on Spotify. Edits, remixes and uploads often aren't on streaming services.</p>
        <div class="list" style="max-height:300px">${r.missing.map((t) => `<div class="li small"><b>${esc(t.title)}</b><span class="muted">${esc(t.artist)}</span></div>`).join('')}</div>` : ''}`,
    `<button class="btn ghost" data-close>Close</button>${r.url ? '<button class="btn primary" id="spOpen">Open in Spotify</button>' : ''}`);
    const open = $('#spOpen', m);
    if (open) open.onclick = () => invoke('open_path', { path: r.url });
  });
}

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

/* =====================================================================
   IMPORT
   ===================================================================== */
async function viewImport() {
  const s = S.settings;
  topbar({ icon: 'import', title: 'Import', actions: s.import_path ? `
    <label class="check muted" style="margin-right:6px" title="Check every 20 seconds and import finished, fully tagged albums"><input type="checkbox" id="impAuto" ${s.auto_import ? 'checked' : ''}> Auto-import</label>
    <button class="btn ghost" id="impOpen">${ic('folder')}Open folder</button>
    <button class="btn" id="impRefresh">${ic('sync')}Check again</button>
    <button class="btn primary" id="impAll">Import all ready</button>` : '' });
  if (!s.import_path) {
    emptyState('import', 'Set up an import folder', 'Drop new music here: Qobuz, Bandcamp or 7digital downloads, or CD rips. Plex Hub names the files, puts them in your library on the NAS, adds folder.jpg and tells Plex to scan.', 'Choose import folder', async () => {
      const p = await pickFolder('Choose an import folder on this PC');
      if (!p) return;
      await saveSettings((x) => (x.import_path = p));
      go('import', false);
    });
    return;
  }
  $('#impOpen').onclick = () => invoke('open_path', { path: s.import_path });
  $('#impRefresh').onclick = () => go('import', false);
  $('#impAuto').onchange = async (e) => { await saveSettings((x) => (x.auto_import = e.target.checked)); toast(e.target.checked ? 'Auto-import is on.' : 'Auto-import is off.'); };
  $('#impAll').onclick = () => doImport([]);
  view().innerHTML = '<div class="spinner"></div>';
  try { S.importGroups = await call('import_scan'); } catch { view().innerHTML = ''; return; }
  renderNav();
  if (!S.importGroups.length) {
    emptyState('import', 'Nothing waiting', `Drop album folders into ${esc(s.import_path)} and they show up here.`);
    return;
  }
  view().innerHTML = `
    <p class="muted" style="margin:0 0 18px">From ${esc(s.import_path)}. Albums are ${s.import_mode === 'copy' ? 'copied' : 'moved'} into your library as ${esc(s.organize_pattern)}.</p>
    <div class="panel">${S.importGroups.map((g, i) => {
      let pill = '<span class="pill ok">Ready</span>';
      if (g.duplicates && g.duplicates === g.files.length) pill = '<span class="pill">Already in library</span>';
      else if (!g.ready) pill = '<span class="pill warn">Needs tags</span>';
      else if (!g.settled) pill = '<span class="pill blue">Still copying</span>';
      const formats = [...new Set(g.files.map((f) => (f.codec || '').toUpperCase()))].join('/');
      return `<div class="irow">
        <div style="min-width:0">
          <h4>${esc(g.album || g.rel || 'Top of the import folder')}${pill}${g.has_art ? '' : '<span class="pill warn">No cover</span>'}</h4>
          <div class="muted">${[g.artist || 'Unknown artist', g.year || '', plural(g.files.length, 'file'), formats].filter(Boolean).map(esc).join(' • ')}</div>
          ${g.issues.length ? `<div class="small" style="color:var(--amber);margin-top:3px">${g.issues.map(esc).join(', ')}</div>` : ''}
          <div class="path" style="margin-top:3px">Goes to ${esc(g.dest_dir)}</div>
        </div>
        <div class="row">
          <button class="btn sm" data-fix="${i}">${ic('edit')}Fix tags</button>
          <button class="btn sm primary" data-imp="${i}" ${g.ready ? '' : 'disabled'}>Import</button>
        </div>
      </div>`;
    }).join('')}</div>`;
  $$('[data-imp]').forEach((b) => (b.onclick = () => doImport([S.importGroups[+b.dataset.imp].dir])));
  $$('[data-fix]').forEach((b) => (b.onclick = () => {
    const g = S.importGroups[+b.dataset.fix];
    openEditor({
      kind: 'import', album: g.album, artist: g.artist, year: g.year, genre: '', dir: g.dir, art: null,
      tracks: g.files.map((f) => ({ path: f.path, file: f.name, title: f.title, artist: f.artist, track: f.track, disc: f.disc, codec: f.codec })),
      onSaved: async () => { closeDrawer(); go('import', false); },
    });
  }));
}

async function doImport(dirs) {
  try {
    const r = await runJob('import', () => call('import_run', { dirs }));
    const bits = [`${plural(r.files, 'file')} imported`];
    if (r.duplicates) bits.push(`${r.duplicates} already there`);
    if (r.skipped.length) bits.push(`${plural(r.skipped.length, 'folder')} skipped`);
    if (r.plex_scanned) bits.push('Plex is scanning');
    toast(bits.join(', ') + (r.errors.length ? `\n${r.errors.slice(0, 4).join('\n')}` : ''), r.errors.length ? 'warn' : 'ok', 8000);
    await loadAlbums();
    if (!curTrack()) renderDock();
  } catch { /* shown */ }
  if (S.route === 'import') go('import', false);
}

/* =====================================================================
   DEVICES
   ===================================================================== */
function deviceConfig(d) {
  if (S.devCfg[d.key]) return S.devCfg[d.key];
  const c = structuredClone(d.config);
  if (!c.name) c.name = d.name;
  if (!c.profile_id) c.profile_id = d.profile_id;
  c.selection = c.selection || { all: true, artists: [], albums: [], playlists: [], playlist_names: {} };
  c.selection.playlist_names = c.selection.playlist_names || {};
  S.devCfg[d.key] = c;
  return c;
}
function profileOptions(sel) {
  return S.profiles.map((p) => `<option value="${esc(p.id)}" ${p.id === sel ? 'selected' : ''}>${esc(p.name)}${p.builtin ? '' : ' (custom)'}</option>`).join('');
}
function capHtml(d, p) {
  if (!d.total) return '';
  const used = (d.total - d.free) / d.total;
  const add = p ? p.bytes_needed / d.total : 0;
  const over = used + add > 1;
  return `<div class="capbar" role="img" aria-label="${Math.round(used * 100)}% used"><div class="used" style="width:${used * 100}%"></div><div class="add ${over ? 'over' : ''}" style="width:${Math.min(add, 1 - used) * 100}%"></div></div>
    <div class="legend"><span>${fmtBytes(d.total - d.free)} used</span>${p ? `<span class="add">${fmtBytes(p.bytes_needed)} this sync</span>` : ''}<span class="free">${fmtBytes(p ? Math.max(0, d.free - p.bytes_needed) : d.free)} free${p ? ' after' : ''}</span></div>`;
}

async function viewDevice(key) {
  await loadDevices();
  renderNav();
  const d = S.devices.find((x) => x.key === key);
  if (!d) {
    topbar({ icon: 'device', parent: 'Devices', title: 'Not connected' });
    emptyState('device', 'This device isn\'t connected', 'Plug it back in and it reappears in the sidebar.', 'Go home', () => go('home'));
    return;
  }
  const cfg = deviceConfig(d);
  const prof = () => S.profiles.find((p) => p.id === cfg.profile_id) || {};
  topbar({
    icon: d.folder_target ? 'folder' : 'device', parent: 'Devices', title: cfg.name,
    actions: d.folder_target
      ? `<button class="btn ghost" id="dvOpen">${ic('folder')}Open folder</button><button class="btn ghost danger" id="dvRemove">Remove</button>`
      : `<button class="btn ghost" id="dvEject">${ic('eject')}Eject</button>`,
  });
  const warnNote = /firmware|can't|switch|not found/i.test(d.note);
  view().innerHTML = `
    <div class="dev-head">
      <div class="tile">${ic(d.folder_target ? 'folder' : 'device')}</div>
      <div class="info">
        <div class="k">${d.folder_target ? 'Export folder' : 'Device'}</div>
        <input class="dev-name" data-f="name" value="${esc(cfg.name)}" aria-label="Device name">
        <div class="muted">${[d.root, d.label && d.label !== cfg.name ? d.label : '', `Last synced ${fmtAgo(d.config.last_sync)}`].filter(Boolean).map(esc).join(' • ')}</div>
        <div id="dvCap">${capHtml(d)}</div>
      </div>
    </div>
    <div class="dev-actions">
      <button class="btn primary lg" data-act="sync" ${d.connected ? '' : 'disabled'}>${ic('sync')}Sync now</button>
      <button class="btn lg" data-act="preview">Preview</button>
      <span class="muted small" id="dvSaved"></span>
    </div>
    ${d.note ? `<div class="note ${warnNote ? '' : 'info'}" style="margin-bottom:24px;max-width:980px">${esc(d.note)}</div>` : ''}
    <div id="dvPreview"></div>
    <div class="group"><h3>Device type</h3><p class="desc" data-profnote>${esc(prof().notes || '')}</p>
      <div class="panel pad"><select data-f="profile" style="width:100%;max-width:520px">${profileOptions(cfg.profile_id)}</select></div></div>
    <div class="group"><h3>What to sync</h3><p class="desc">Everything, or just the artists, albums and Plex playlists you pick.</p>
      <div class="panel pad">
        <div class="seg" role="group" aria-label="What to sync"><button data-mode="all" class="${cfg.selection.all ? 'on' : ''}">All music</button><button data-mode="pick" class="${cfg.selection.all ? '' : 'on'}">Choose music</button></div>
        <div data-picker class="${cfg.selection.all ? 'hidden' : ''}"></div>
      </div></div>
    <div class="group"><h3>Options</h3>
      <div class="panel pad stack">
        <label class="check"><input type="checkbox" data-f="delete_removed" ${cfg.delete_removed ? 'checked' : ''}> Remove music I've unselected (only files Plex Hub put there)</label>
        <label class="check"><input type="checkbox" data-f="write_playlists" ${cfg.write_playlists ? 'checked' : ''}> Write Plex playlists as playlist files</label>
      </div></div>`;
  const v = view();
  const readForm = () => {
    cfg.name = $('[data-f="name"]', v).value.trim() || d.name;
    cfg.profile_id = $('[data-f="profile"]', v).value;
    cfg.delete_removed = $('[data-f="delete_removed"]', v).checked;
    cfg.write_playlists = $('[data-f="write_playlists"]', v).checked;
    return cfg;
  };
  const save = async () => { await call('save_device', { key: d.key, config: readForm() }); };
  const resetPreview = () => { $('#dvPreview').innerHTML = ''; $('#dvCap').innerHTML = capHtml(d); };
  const autosave = debounce(async () => {
    try { await save(); $('#dvSaved').textContent = 'Saved'; setTimeout(() => { const e = $('#dvSaved'); if (e) e.textContent = ''; }, 1500); renderNav(); } catch { /* shown */ }
  }, 500);
  const changed = () => { resetPreview(); autosave(); };
  $('[data-f="name"]', v).oninput = () => { $('#topbar .title').textContent = $('[data-f="name"]', v).value || d.name; autosave(); };
  $('[data-f="profile"]', v).onchange = () => { readForm(); $('[data-profnote]', v).textContent = prof().notes || ''; changed(); };
  $$('[data-f="delete_removed"], [data-f="write_playlists"]', v).forEach((c) => (c.onchange = changed));
  $$('[data-mode]', v).forEach((b) => (b.onclick = () => {
    const all = b.dataset.mode === 'all';
    cfg.selection.all = all;
    $$('[data-mode]', v).forEach((x) => x.classList.toggle('on', x === b));
    $('[data-picker]', v).classList.toggle('hidden', all);
    if (!all) renderPicker(v, cfg, changed);
    changed();
  }));
  if (!cfg.selection.all) renderPicker(v, cfg, changed);

  const eject = $('#dvEject');
  if (eject) eject.onclick = async () => { try { await call('eject_device', { key: d.key }); toast(`${cfg.name} can be unplugged.`, 'ok'); setTimeout(async () => { await loadDevices(); go('home'); }, 1500); } catch { /* shown */ } };
  const open = $('#dvOpen');
  if (open) open.onclick = () => invoke('open_path', { path: d.root });
  const remove = $('#dvRemove');
  if (remove) remove.onclick = async () => { await call('remove_folder_target', { key: d.key }); delete S.devCfg[d.key]; await loadDevices(); go('home'); };

  $('[data-act="preview"]', v).onclick = async () => {
    try {
      await save();
      $('#dvPreview').innerHTML = '<div class="spinner" style="margin-bottom:24px"></div>';
      const p = await call('sync_preview', { key: d.key });
      $('#dvCap').innerHTML = capHtml(d, p);
      $('#dvPreview').innerHTML = `<div class="group"><h3>This sync</h3>
        ${p.fits ? '' : `<div class="note bad" style="margin-bottom:12px">Not enough space: it needs ${fmtBytes(p.bytes_needed)} and ${fmtBytes(p.free)} is free. Choose less music or a space-saver profile.</div>`}
        <div class="stats">
          <div class="stat"><b>${p.tracks.toLocaleString()}</b><span>tracks selected, ${plural(p.albums, 'album')}</span></div>
          <div class="stat blue"><b>${p.to_convert.toLocaleString()}</b><span>to convert</span></div>
          <div class="stat"><b>${p.to_copy.toLocaleString()}</b><span>to copy as-is</span></div>
          <div class="stat"><b>${p.unchanged.toLocaleString()}</b><span>already on the device</span></div>
          <div class="stat ${p.to_delete ? 'warn' : ''}"><b>${p.to_delete.toLocaleString()}</b><span>to remove</span></div>
        </div>
        ${p.warnings.map((w) => `<div class="note" style="margin-top:10px">${esc(w)}</div>`).join('')}</div>`;
    } catch { resetPreview(); }
  };
  $('[data-act="sync"]', v).onclick = async () => {
    try {
      await save();
      const r = await runJob('sync', () => call('sync_run', { key: d.key }), cfg.name);
      const bits = [];
      if (r.copied) bits.push(`${r.copied} copied`);
      if (r.converted) bits.push(`${r.converted} converted`);
      if (r.deleted) bits.push(`${r.deleted} removed`);
      if (r.art_written) bits.push(`${r.art_written} folder.jpg`);
      if (r.playlists) bits.push(plural(r.playlists, 'playlist'));
      if (!bits.length) bits.push('already up to date');
      toast(`${r.cancelled ? 'Sync stopped' : `Synced ${cfg.name}`}: ${bits.join(', ')} in ${fmtDur(r.seconds)}${r.errors.length ? `\n${r.errors.length} problem(s):\n${r.errors.slice(0, 5).join('\n')}` : ''}`, r.errors.length ? 'warn' : 'ok', 10000);
      if (S.route === `device:${key}`) go(S.route, false);
    } catch { /* shown */ }
  };
}

async function renderPicker(root, cfg, onChange) {
  const sel = cfg.selection;
  const box = $('[data-picker]', root);
  const artistCounts = new Map();
  S.albums.forEach((a) => artistCounts.set(a.artist, (artistCounts.get(a.artist) || 0) + 1));
  const artists = [...artistCounts.keys()].sort((a, b) => a.localeCompare(b));
  box.innerHTML = `<div class="picker">
    ${['artists', 'albums', 'playlists'].map((k) => `<div class="col"><b>${{ artists: 'Artists', albums: 'Albums', playlists: 'Plex playlists' }[k]} <span class="dim small" data-count="${k}"></span></b><div class="selected-chips" data-chips="${k}"></div><input type="search" placeholder="Filter ${k}" data-q="${k}"><div class="list" data-list="${k}"></div></div>`).join('')}
  </div>`;
  const sources = {
    artists: () => artists.map((a) => ({ v: a, label: a, extra: plural(artistCounts.get(a), 'album') })),
    albums: () => S.albums.map((a) => ({ v: a.id, label: a.album, extra: a.artist })),
    playlists: () => (S.plexPlaylists || []).map((p) => ({ v: p.key, label: p.title, extra: plural(p.count, 'track') })),
  };
  const arr = (k) => sel[k] || (sel[k] = []);
  const labelOf = (k, v) => {
    if (k === 'albums') { const a = S.albumById.get(v); return a ? a.album : v; }
    if (k === 'playlists') return sel.playlist_names[v] || v;
    return v;
  };
  const draw = (k) => {
    const q = ($(`[data-q="${k}"]`, box).value || '').toLowerCase();
    const chosen = new Set(arr(k));
    const items = sources[k]().filter((it) => !q || `${it.label} ${it.extra}`.toLowerCase().includes(q));
    const shown = items.slice(0, 250);
    $(`[data-list="${k}"]`, box).innerHTML = shown.map((it) => `<div class="li" data-v="${esc(it.v)}"><input type="checkbox" ${chosen.has(it.v) ? 'checked' : ''} tabindex="-1"><span class="ellipsis" style="flex:1">${esc(it.label)}</span><span class="dim small ellipsis" style="max-width:45%">${esc(it.extra)}</span></div>`).join('')
      + (items.length > shown.length ? `<div class="li dim small">${(items.length - shown.length).toLocaleString()} more. Type to filter.</div>` : '')
      + (!items.length ? `<div class="li dim small">${k === 'playlists' && !S.plexPlaylists ? 'Connect Plex to pick playlists' : 'Nothing here'}</div>` : '');
    $(`[data-chips="${k}"]`, box).innerHTML = [...chosen].map((v) => `<span class="pill blue" data-rm="${esc(v)}" title="Remove">${esc(labelOf(k, v))} ×</span>`).join('');
    $(`[data-count="${k}"]`, box).textContent = chosen.size ? `(${chosen.size})` : '';
  };
  for (const k of Object.keys(sources)) {
    $(`[data-q="${k}"]`, box).oninput = debounce(() => draw(k), 120);
    $(`[data-list="${k}"]`, box).onclick = (e) => {
      const li = e.target.closest('.li[data-v]');
      if (!li) return;
      const v = li.dataset.v;
      const a = arr(k);
      const i = a.indexOf(v);
      if (i >= 0) a.splice(i, 1);
      else {
        a.push(v);
        if (k === 'playlists') { const p = (S.plexPlaylists || []).find((x) => x.key === v); if (p) sel.playlist_names[v] = p.title; }
      }
      draw(k);
      onChange();
    };
    $(`[data-chips="${k}"]`, box).onclick = (e) => {
      const c = e.target.closest('[data-rm]');
      if (!c) return;
      const a = arr(k);
      const i = a.indexOf(c.dataset.rm);
      if (i >= 0) a.splice(i, 1);
      draw(k);
      onChange();
    };
    draw(k);
  }
  if (!S.plexPlaylists && S.settings.plex.server_url) {
    await loadPlaylists();
    draw('playlists');
  }
}

function addFolderTarget() {
  const m = modal('Add export folder', `
    <p class="muted" style="margin-top:0">A folder that gets a converted copy of your music, for software that does its own syncing: the Zune software, or iTunes and Apple Devices for iPods on Apple's firmware. It also works for an SD card or USB drive you want to treat like a player.</p>
    <div class="stack">
      <label class="stack" style="gap:4px"><span class="muted small">Name</span><input type="text" id="ftName" value="Zune export"></label>
      <label class="stack" style="gap:4px"><span class="muted small">Folder</span><div class="row"><input type="text" id="ftPath" style="flex:1" placeholder="C:\\Users\\you\\Music\\Zune export"><button class="btn" id="ftBrowse">Browse</button></div></label>
      <label class="stack" style="gap:4px"><span class="muted small">Device type</span><select id="ftProfile">${profileOptions('zune-export')}</select></label>
      <div class="muted small">Then in the Zune software open Settings > Software > Collection and add this folder. In iTunes use File > Add Folder to Library.</div>
    </div>`, '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="ftAdd">Add folder</button>');
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#ftProfile', m).onchange = (e) => {
    const n = $('#ftName', m);
    if (e.target.value === 'itunes-export' && n.value === 'Zune export') n.value = 'iTunes export';
    if (e.target.value === 'zune-export' && n.value === 'iTunes export') n.value = 'Zune export';
  };
  $('#ftBrowse', m).onclick = async () => { const p = await pickFolder('Choose the export folder'); if (p) $('#ftPath', m).value = p; };
  $('#ftAdd', m).onclick = async () => {
    try {
      const key = await call('add_folder_target', { name: $('#ftName', m).value, path: $('#ftPath', m).value, profile: $('#ftProfile', m).value });
      closeModal();
      S.settings = await call('get_settings');
      await loadDevices();
      go(`device:${key}`);
    } catch { /* shown */ }
  };
}

/* =====================================================================
   PLEX
   ===================================================================== */
async function viewPlex() {
  topbar({ icon: 'plex', title: 'Plex' });
  view().innerHTML = '<div class="spinner"></div>';
  const st = await call('plex_status', {}, { quiet: true }).catch(() => ({}));
  // After the status: checking it may have found the server at a new address.
  S.settings = await call('get_settings');
  const p = S.settings.plex;
  let html = '';
  if (!st.signed_in) {
    html += `<div class="group"><h3>Connect to Plex</h3><p class="desc">Sign in with your Plex account (opens your browser), or enter the server address and a token.</p>
      <div class="panel pad"><button class="btn primary lg" id="pxSignIn">Sign in with Plex</button></div></div>
      <div class="group"><h3>Connect manually</h3><div class="panel">
        <div class="prow"><label for="pxUrl">Server address</label><div class="ctl"><input type="text" id="pxUrl" placeholder="http://192.168.1.20:32400"></div></div>
        <div class="prow"><label for="pxToken">Token</label><div class="ctl"><input type="password" id="pxToken" placeholder="X-Plex-Token"><button class="btn" id="pxManual">Connect</button></div></div>
      </div></div>`;
  } else {
    const remoteMode = p.connect === 'remote';
    const tried = st.tried || [];
    const where = st.via === 'relay' ? ' • through Plex\'s relay' : st.via === 'outside' ? (remoteMode ? ' • remote address' : ' • from outside your home network') : '';
    const state = st.connected
      ? `<span class="pill ok">Connected</span> <span class="muted" style="word-break:break-all">${esc(p.server_url)} • Plex ${esc(st.version)}${where}</span>`
      : p.server_url ? `<span class="pill bad">Can't reach the server</span> <span class="muted" style="word-break:break-all">${esc(st.error || p.server_url)}</span>` : '<span class="pill warn">Signed in. Pick a server below.</span>';
    // Android 17 keeping the app off the home network (see lanState). Not needed when set to use
    // the remote address.
    const lan = remoteMode ? 'na' : lanState();
    if (lan === 'ask' || lan === 'blocked') {
      html += `<div class="group"><h3>Home network access</h3><div class="panel pad">
        <p style="margin-top:0">Android is keeping Plex Hub off your home network, so it can't reach your Plex server at its home address${st.via === 'relay' ? ' and goes through Plex\'s relay instead, where songs play as MP3s' : ''}. Allow local network access (Android may call it "Nearby devices").</p>
        <button class="btn primary" id="pxLan">${lan === 'blocked' ? 'Open settings' : 'Allow'}</button>
        ${lan === 'blocked' ? '<p class="muted small">Android won\'t ask again. In the settings, open Permissions, then Nearby devices, and choose Allow.</p>' : ''}</div></div>`;
    }
    html += `<div class="group"><h3>Server</h3><div class="panel pad">
      <div class="row between"><div><div style="font:700 20px var(--font-display)">${esc(st.server_name || 'Plex')}</div><div class="row" style="margin-top:4px;gap:8px">${state}</div></div>
        <div class="row"><button class="btn ghost" id="pxChange">Change server</button><button class="btn ghost danger" id="pxOut">Sign out</button></div></div>
      <div id="pxServers" class="${p.server_url && st.connected ? 'hidden' : ''}" style="margin-top:14px"></div></div></div>`;
    const triedText = tried.length ? ` Tried just now, with no answer: ${tried.map((u) => esc(u)).join(', ')}.` : '';
    const remoteHow = 'In Plex on the server, open Settings, then Remote Access: it should say "Fully accessible outside your network" (Enable Remote Access if it\'s off).';
    if (p.server_url) {
      const remoteNote = !st.connected ? ''
        : st.via === 'outside' ? 'Connected at the remote address.'
        : `The remote address isn't answering from here, so Plex Hub is using ${st.via === 'relay' ? 'Plex\'s relay (songs play as MP3s)' : 'the home address'} for now.${triedText} ${remoteHow}`;
      html += `<div class="group"><h3>Connection</h3><p class="desc">Which of the server's addresses Plex Hub uses when more than one answers.</p><div class="panel">
        <div class="prow"><label for="pxConnect">Connect using</label><div class="ctl"><select id="pxConnect" style="max-width:100%">
          <option value=""${remoteMode ? '' : ' selected'}>Automatic</option>
          <option value="remote"${remoteMode ? ' selected' : ''}>Remote address only</option>
        </select></div></div></div>
        <p class="desc" style="margin-top:10px;word-break:break-word">${remoteMode ? `${remoteNote}${remoteNote && st.via !== 'outside' ? ' <button class="btn sm" id="pxRetry">Try again</button>' : ''}` : 'Automatic uses the home address at home and the remote one away. Remote address only uses Remote Access everywhere: it needs Remote Access on the server, and at home a router that lets devices reach its own public address.'}</p></div>`;
    }
    if (st.connected && st.via === 'relay' && !remoteMode) {
      html += `<div class="group"><h3>Why songs play as MP3</h3><div class="panel pad" style="word-break:break-word">
        <p style="margin-top:0">Plex Hub can't reach your server directly from this network, so it goes through Plex's relay. The relay is slower, and Plex won't send the original files through it, so songs play as Plex's MP3 conversion (320 kbps).</p>
        <p><b>At home:</b> Plex Hub switches to the server's home address by itself once it answers.${lan === 'ask' || lan === 'blocked' ? ' Allow home network access above first.' : ''}${triedText} If the server has another address, type it under Change server, for example http://192.168.1.20:32400.</p>
        <p><b>Away from home:</b> turn on Remote Access. ${remoteHow} Plex Hub can then reach the server directly and play the original files.</p>
        <button class="btn" id="pxHome">Try again</button></div></div>`;
    }
  }
  if (st.connected) {
    html += `<div class="group"><h3>Music library</h3><p class="desc">${IS_ANDROID ? 'Which Plex library holds your music. Its albums, artists and songs fill the Library pages.' : 'Which Plex library holds this music, and how Plex sees its folder compared to this PC. The mapping lets playlists and folder scans find the right files.'}</p>
      <div class="panel">
        <div class="prow"><label for="pxSection">Plex library</label><div class="ctl"><select id="pxSection"><option>Loading…</option></select></div></div>
        <div class="prow desktop-only"><label for="pxSrv">Plex sees the folder as</label><div class="ctl"><input type="text" id="pxSrv" value="${esc(p.server_prefix)}" placeholder="/volume1/music"></div></div>
        <div class="prow desktop-only"><label for="pxLoc">This PC sees it as</label><div class="ctl"><input type="text" id="pxLoc" value="${esc(p.local_prefix)}" placeholder="\\\\DS920\\music"><button class="btn" id="pxMapSave">Save</button></div></div>
        <div class="prow"><span class="k">Maintenance</span><div class="ctl"><button class="btn" id="pxScan">${ic('sync')}Scan library now</button><button class="btn" id="pxTrash">Empty trash</button></div></div>
      </div></div>
      <div class="group"><h3>Albums without artwork</h3><p class="desc">Albums Plex shows without a cover. Ask Plex to refresh them.</p>
        <div class="panel pad"><button class="btn" id="pxArt">${ic('image')}Find albums without artwork</button><div id="pxArtList" style="margin-top:12px"></div></div></div>`;
  }
  view().innerHTML = html;

  if (!st.signed_in) {
    $('#pxSignIn').onclick = plexSignIn;
    $('#pxManual').onclick = async () => {
      try {
        S.settings = await call('plex_use_server', { url: $('#pxUrl').value, token: $('#pxToken').value, name: '' });
        toast('Connected to Plex.', 'ok');
        await loadPlaylists();
        go('plex', false);
      } catch { /* shown */ }
    };
    return;
  }
  $('#pxOut').onclick = async () => { S.settings = await call('plex_sign_out'); S.plexPlaylists = null; await loadAlbums(); renderDock(); go('plex', false); };
  $('#pxChange').onclick = () => { $('#pxServers').classList.remove('hidden'); loadServers(); };
  if ($('#pxLan')) $('#pxLan').onclick = lanAsk;
  $$('#pxHome, #pxRetry').forEach((b) => (b.onclick = async () => {
    b.disabled = true;
    b.textContent = 'Trying…';
    await plexCheckAddress(true);
    if (S.route === 'plex') go('plex', false);
  }));
  if ($('#pxConnect')) {
    $('#pxConnect').onchange = async (e) => {
      e.target.disabled = true;
      try { await saveSettings((s) => (s.plex.connect = e.target.value)); } catch { e.target.disabled = false; return; }
      await plexCheckAddress(true);
      if (S.route === 'plex') go('plex', false);
    };
  }
  if (!(p.server_url && st.connected)) loadServers();
  if (!st.connected) return;
  call('plex_sections', {}, { quiet: true }).then((secs) => {
    const sel = $('#pxSection');
    if (!sel) return;
    sel.innerHTML = '<option value="">Choose a library</option>' + secs.map((s) => `<option value="${esc(s.key)}" ${s.key === p.section_key ? 'selected' : ''}>${esc(s.title)} (${esc(s.locations.join(', '))})</option>`).join('');
    sel.onchange = async () => {
      if (!sel.value) return;
      S.settings = await call('plex_select_section', { key: sel.value });
      $('#pxSrv').value = S.settings.plex.server_prefix;
      $('#pxLoc').value = S.settings.plex.local_prefix;
      toast(`Using "${S.settings.plex.section_title}".`, 'ok');
      // A library browsed in Plex is now this one.
      if (S.source !== 'local') {
        await loadAlbums();
        if (!curTrack()) renderDock();
        if (S.albums.length) toast(`${plural(S.albums.length, 'album')} ready in your Library.`, 'ok');
      }
    };
  }).catch(() => {});
  $('#pxMapSave').onclick = async () => {
    await saveSettings((s) => { s.plex.server_prefix = $('#pxSrv').value.trim(); s.plex.local_prefix = $('#pxLoc').value.trim(); });
    toast('Path mapping saved.', 'ok');
  };
  $('#pxScan').onclick = async () => { await call('plex_scan'); toast('Plex is scanning your music library.', 'ok'); };
  $('#pxTrash').onclick = async () => { await call('plex_empty_trash'); toast('Plex trash emptied.', 'ok'); };
  $('#pxArt').onclick = loadMissingArt;
}

async function loadServers() {
  const box = $('#pxServers');
  if (!box) return;
  box.innerHTML = '<div class="spinner"></div>';
  try {
    const servers = await call('plex_servers');
    if (!servers.length) { box.innerHTML = '<p class="muted">No servers found on your Plex account.</p>'; return; }
    box.innerHTML = servers.map((s, i) => `<div class="result"><div class="grow"><b>${esc(s.name)}</b> ${s.owned ? '' : '<span class="pill">Shared</span>'}
        <div class="row" style="margin-top:6px">${s.connections.map((c, j) => `<button class="btn sm ${j === 0 ? 'primary' : ''}" data-s="${i}" data-c="${j}">${c.local ? 'Local' : c.relay ? 'Relay' : 'Remote'}: ${esc(c.uri.replace(/^https?:\/\//, '').slice(0, 46))}</button>`).join('')}</div></div></div>`).join('')
      + '<div class="row" style="margin-top:12px"><input type="text" id="pxUrl2" placeholder="Or type an address: http://192.168.1.20:32400" style="flex:1"><button class="btn" id="pxUse2">Connect</button></div>';
    $$('[data-s]', box).forEach((b) => (b.onclick = async () => {
      const s = servers[+b.dataset.s];
      const c = s.connections[+b.dataset.c];
      b.disabled = true;
      try {
        S.settings = await call('plex_use_server', { url: c.uri, token: s.token, name: s.name });
        toast(`Connected to ${s.name}.`, 'ok');
        await Promise.all([loadPlaylists(), loadAlbums()]);
        renderNav();
        go('plex', false);
      } catch { b.disabled = false; }
    }));
    $('#pxUse2').onclick = async () => {
      try { S.settings = await call('plex_use_server', { url: $('#pxUrl2').value, token: '', name: '' }); await loadPlaylists(); go('plex', false); } catch { /* shown */ }
    };
  } catch { box.innerHTML = ''; }
}

async function plexSignIn() {
  let pin;
  try { pin = await call('plex_pin_start'); } catch { return; }
  let stop = false;
  modal('Sign in with Plex', `<p>Your browser opened Plex's sign-in page. Approve Plex Hub there and come back; this closes by itself.</p>
    <p class="muted small">If the browser didn't open, <a href="#" id="pxLink">open the sign-in page</a>. Code: ${esc(pin.code)}</p><div class="spinner"></div>`);
  S.onModalClose = () => { stop = true; };
  $('#pxLink').onclick = (e) => { e.preventDefault(); invoke('open_path', { path: pin.url }); };
  for (let i = 0; i < 150 && !stop; i++) {
    await new Promise((r) => setTimeout(r, 2000));
    if (stop) return;
    const ok = await invoke('plex_pin_check', { id: pin.id }).catch(() => false);
    if (ok) {
      S.onModalClose = null;
      closeModal();
      toast('Signed in to Plex.', 'ok');
      go('plex', false);
      return;
    }
  }
}

async function loadMissingArt() {
  const box = $('#pxArtList');
  box.innerHTML = '<div class="spinner"></div>';
  try {
    const list = await call('plex_missing_art');
    if (!list.length) { box.innerHTML = '<p class="muted">Every album in Plex has artwork.</p>'; return; }
    box.innerHTML = `<div class="row between" style="margin-bottom:8px"><span class="muted">${plural(list.length, 'album')} without artwork</span><button class="btn sm" id="pxArtAll">Refresh all</button></div>
      <div class="list" style="max-height:340px">${list.map((a, i) => `<div class="li"><span style="flex:1"><b>${esc(a.title)}</b> <span class="muted">${esc(a.artist)}${a.year ? ` (${a.year})` : ''}</span></span><button class="btn sm" data-ref="${i}">Refresh</button></div>`).join('')}</div>`;
    const refresh = async (a, b) => { if (b) b.disabled = true; await call('plex_refresh_item', { key: a.key }, { quiet: true }).catch(() => {}); if (b) b.textContent = 'Asked'; };
    $$('[data-ref]', box).forEach((b) => (b.onclick = () => refresh(list[+b.dataset.ref], b)));
    $('#pxArtAll').onclick = async (e) => {
      e.target.disabled = true;
      for (const [i, a] of list.entries()) await refresh(a, $(`[data-ref="${i}"]`, box));
      toast('Plex is refreshing those albums. If covers still don\'t appear, embed one with the album editor and rescan.', 'ok', 8000);
    };
  } catch { box.innerHTML = ''; }
}

/* =====================================================================
   CLEANUP
   ===================================================================== */
function viewCleanup() {
  topbar({ icon: 'cleanup', title: 'Cleanup', actions: `<button class="btn primary" id="clRun">${S.report ? 'Check again' : 'Check my library'}</button>` });
  if (needLocalLibrary()) { $('#clRun').remove(); return; }
  $('#clRun').onclick = async () => {
    view().innerHTML = '<div class="spinner"></div>';
    try { S.report = await call('cleanup_report'); } catch { view().innerHTML = ''; return; }
    $('#clRun').textContent = 'Check again';
    drawReport();
  };
  if (needLibrary()) return;
  if (S.report) drawReport();
  else emptyState('cleanup', 'Check your library', 'Finds missing tags and artwork, duplicates, and files that don\'t follow your naming pattern. It uses the last scan, so rescan first if you changed files outside Plex Hub.');
}

function drawReport() {
  const r = S.report;
  const stat = (n, l, warn) => `<div class="stat ${warn && n ? 'warn' : ''}"><b>${n.toLocaleString()}</b><span>${l}</span></div>`;
  const grp = (title, desc, body) => `<div class="group"><h3>${title}</h3><p class="desc">${desc}</p>${body}</div>`;
  let html = `<div class="stats" style="margin-bottom:30px;max-width:980px">${stat(r.tracks, 'tracks')}${stat(r.albums, 'albums')}${stat(r.unorganized, 'files to rename', 1)}${stat(r.missing_folder_jpg, 'without folder.jpg', 1)}${stat(r.missing_art.length, 'albums without art', 1)}${stat(r.missing_tags_total, 'tracks missing tags', 1)}${stat(r.duplicates.length, 'possible duplicates', 1)}</div>`;
  html += grp('Organize files', `Rename and move files to match ${esc(S.settings.organize_pattern)}. Covers, booklets and logs move with their album.`,
    `<div class="panel pad"><button class="btn" id="clOrg" ${r.unorganized ? '' : 'disabled'}>${r.unorganized ? `Preview ${r.unorganized.toLocaleString()} renames` : 'Everything follows the pattern'}</button></div>`);
  html += grp('Rockbox album art', `Creates a ${S.settings.folder_art_size}×${S.settings.folder_art_size} baseline JPEG from each album's cover.`,
    `<div class="panel pad"><button class="btn" id="clFolder" ${r.missing_folder_jpg ? '' : 'disabled'}>${r.missing_folder_jpg ? `Write folder.jpg for ${plural(r.missing_folder_jpg, 'album')}` : 'Every album has folder.jpg'}</button></div>`);
  const cs = S.coverScan;
  html += grp('Sharper album art', 'Looks up bigger front covers for albums whose cover is small: on MusicBrainz (Cover Art Archive) first, then Apple Music and Deezer. You review every match before anything is saved.',
    `<div class="panel pad"><div class="cv-find"><span>Albums with covers smaller than</span>
      <select id="cvMin">${[800, 1000, 1200].map((v) => `<option value="${v}" ${v === (S.coverMin || 1000) ? 'selected' : ''}>${v} px</option>`).join('')}</select>
      <button class="btn" id="cvFind">${cs ? 'Search again' : 'Find bigger covers'}</button>
      ${cs?.candidates.length ? `<button class="btn primary" id="cvReview">Review ${plural(cs.candidates.length, 'cover')}</button>` : ''}</div>
      <div class="cv-hint">${cs ? esc(coverScanSummary(cs)) : 'Checking the whole library takes a while: MusicBrainz allows one search a second and Apple Music about 20 a minute, so roughly 15 to 30 minutes per 1,000 albums. It runs in the background, and if you stop it, what it found so far is kept.'}</div>
      ${S.settings.plex?.section_key ? `<div class="cv-find" style="margin-top:14px"><button class="btn" id="cvPlex">Send covers to Plex</button></div>
      <div class="cv-hint">Plex keeps its own copy of each cover, and when an album folder has a folder.jpg, Plex uses that small copy, so the covers in Plex Hub on your phone and in Plexamp are only ${S.settings.folder_art_size} px. This gives Plex each album's sharpest cover instead (the art in its songs, or its cover.jpg), wherever that's clearly bigger than what Plex has. Run it again after adding albums.</div>` : ''}</div>`);
  if (r.missing_art.length) html += grp('Albums without artwork', 'Open one, then use MusicBrainz or Change cover.',
    `<div class="list" style="max-height:300px">${r.missing_art.map((a) => `<div class="li" data-album="${esc(a.id)}"><b>${esc(a.album)}</b><span class="muted">${esc(a.artist)}</span></div>`).join('')}</div>`);
  if (r.missing_tags.length) html += grp('Missing tags', `${r.missing_tags_total > r.missing_tags.length ? `Showing ${r.missing_tags.length} of ${r.missing_tags_total.toLocaleString()}. ` : ''}Click a file to edit its album.`,
    `<div class="list" style="max-height:340px">${r.missing_tags.map((t) => `<div class="li" data-album="${esc(t.album_id)}"><span class="ellipsis" style="flex:1">${esc(relToLib(t.path))}</span>${t.missing.map((m) => `<span class="pill warn">${esc(m)}</span>`).join('')}</div>`).join('')}</div>`);
  if (r.duplicates.length) html += grp('Possible duplicates', 'Same artist and title with a similar length, in different folders.',
    r.duplicates.slice(0, 150).map((g) => `<div style="margin-bottom:14px"><b>${esc(g.title)}</b> <span class="muted">${esc(g.artist)}</span>
      <div class="list" style="margin-top:6px">${g.tracks.map((t) => `<div class="li" data-album="${esc(t.album_id)}"><span class="ellipsis" style="flex:1">${esc(relToLib(t.path))}</span><span class="fmt">${esc(fmtFormat(t))}</span><span class="dim small">${fmtBytes(t.size)}</span></div>`).join('')}</div></div>`).join(''));
  if (r.unreadable.length) html += grp('Unreadable files', "These couldn't be opened. They may be damaged or in a format without tag support.",
    `<div class="list">${r.unreadable.map((p) => `<div class="li small">${esc(relToLib(p))}</div>`).join('')}</div>`);
  view().innerHTML = html;
  $$('[data-album]').forEach((li) => (li.onclick = () => openAlbum(li.dataset.album)));
  $('#clFolder').onclick = async () => {
    const res = await runJob('folderart', () => call('write_folder_art', { ids: [], overwrite: false })).catch(() => null);
    if (res) toast(`folder.jpg written for ${plural(res.written, 'album')}${res.no_art ? `; ${res.no_art} have no cover` : ''}${res.failed.length ? `; ${res.failed.length} failed` : ''}.`, res.failed.length ? 'warn' : 'ok', 7000);
    S.report = await call('cleanup_report', {}, { quiet: true }).catch(() => S.report);
    if (S.route === 'cleanup') drawReport();
  };
  $('#clOrg').onclick = organizePreview;
  $('#cvFind').onclick = findBetterCovers;
  const review = $('#cvReview');
  if (review) review.onclick = reviewCovers;
  const toPlex = $('#cvPlex');
  if (toPlex) toPlex.onclick = sendCoversToPlex;
}

async function sendCoversToPlex() {
  let r;
  try { r = await runJob('coverplex', () => call('cover_push_plex')); } catch { return; }
  if (!r.albums && !r.cancelled && !r.error) { toast(`Plex already has every album's sharpest cover${r.not_found ? ` (${plural(r.not_found, 'album')} not found in Plex: check the path mapping on the Plex page)` : ''}.`, r.not_found ? 'warn' : 'info', 7000); return; }
  const bits = [`Sent ${plural(r.updated, 'sharper cover')} to Plex`];
  if (r.already) bits.push(`${plural(r.already, 'album')} already sharp there`);
  if (r.not_found) bits.push(`${plural(r.not_found, 'album')} not found in Plex (check the path mapping on the Plex page)`);
  if (r.cancelled) bits.push('stopped early');
  toast(`${bits.join('; ')}.${r.error ? `\n${r.error}` : ''}`, r.error || r.not_found ? 'warn' : 'ok', 9000);
}

/* ---------- sharper album art ---------- */
function coverScanSummary(r) {
  const bits = [
    `Checked ${r.checked.toLocaleString()} of ${plural(r.total, 'album')}`,
    r.candidates.length ? `${plural(r.candidates.length, 'bigger cover')} found` : 'no bigger covers found',
    r.already_sharp && `${r.already_sharp.toLocaleString()} already sharp enough`,
    r.not_bigger && `${r.not_bigger.toLocaleString()} only had the same size or smaller`,
    r.not_found && `${r.not_found.toLocaleString()} not found`,
    r.failed && `${r.failed.toLocaleString()} couldn't be looked up`,
  ].filter(Boolean);
  return `${bits.join(', ')}.${r.cancelled ? ' Stopped early.' : ''}${r.error ? ` (${r.error})` : ''}`;
}
async function findBetterCovers() {
  const minSize = +$('#cvMin').value;
  S.coverMin = minSize;
  let r;
  try { r = await runJob('covers', () => call('cover_scan', { minSize })); } catch { return; }
  S.coverScan = r;
  if (S.route === 'cleanup' && S.report) drawReport();
  if (r.candidates.length) reviewCovers();
  else toast(coverScanSummary(r), r.failed ? 'warn' : 'info', 9000);
}
// Before/after list of the covers found; nothing is saved until the user confirms.
function reviewCovers() {
  const r = S.coverScan;
  const list = r?.candidates || [];
  if (!list.length) return;
  const how = (c) => (c.matched_by === 'tag' ? 'Release ID in your tags'
    : `${c.matched_by === 'similar' ? 'Similar title' : 'Same artist and title'} on ${c.source || 'MusicBrainz'}${c.matched_by === 'similar' ? ', check it' : ''}`);
  const m = modal(`Review ${plural(list.length, 'bigger cover')}`, `
    <p class="muted" style="margin:0 0 14px">${esc(coverScanSummary(r))} Untick any cover that isn't right. Matches on a similar title start unticked.</p>
    <div class="cv-opts">
      ${S.settings.plex?.section_key ? `<label class="check"><input type="checkbox" id="cvPlexToo" checked> Update the covers in Plex too</label>
      <div class="cv-hint" style="margin-bottom:10px">Plex keeps its own copy of each cover and wouldn't notice the new files, so the new cover is sent to the album in Plex.</div>` : ''}
      <label class="check"><input type="checkbox" id="cvEmbed"> Also embed each cover in the album's music files</label>
      <div class="cv-hint">Each cover is saved as cover.jpg in its album folder, and an existing folder.jpg is remade from it at ${S.settings.folder_art_size} px. Your music files aren't changed unless you tick the box: embedding rewrites every track (slow over the network), and devices copy those albums again on their next sync.</div>
    </div>
    <div class="cv-bar"><button class="btn sm ghost" id="cvAll">Select all</button><button class="btn sm ghost" id="cvNone">Select none</button></div>
    <div class="cv-list">${list.map((c, i) => `
      <label class="cv-row">
        <input type="checkbox" data-cv="${i}" ${c.matched_by === 'similar' ? '' : 'checked'}>
        <span class="cv-img" data-cv-old="${esc(c.id)}"></span>
        <span class="cv-arrow">${ic('fwd')}</span>
        <span class="cv-img" data-cv-new="${esc(c.id)}"></span>
        <span class="cv-txt"><b>${esc(c.album)}</b><span>${esc(c.artist)}</span>
          <span class="cv-size">${c.old_w ? `${c.old_w} × ${c.old_h}` : 'No cover'} → <b>${c.new_w} × ${c.new_h}</b></span>
          <span class="cv-how ${c.matched_by === 'similar' ? 'warn' : ''}">${esc(how(c))}${c.release ? `: ${esc(c.release)}` : ''}</span></span>
      </label>`).join('')}</div>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="cvGo"></button>', true);
  const boxes = $$('[data-cv]', m);
  const count = () => {
    const n = boxes.filter((b) => b.checked).length;
    const go = $('#cvGo', m);
    go.textContent = n ? `Upgrade ${plural(n, 'cover')}` : 'Upgrade covers';
    go.disabled = !n;
  };
  boxes.forEach((b) => (b.onchange = count));
  $('#cvAll', m).onclick = () => { boxes.forEach((b) => { b.checked = true; }); count(); };
  $('#cvNone', m).onclick = () => { boxes.forEach((b) => { b.checked = false; }); count(); };
  count();
  // Load the before and after pictures as they scroll into view.
  const io = new IntersectionObserver((entries) => {
    for (const en of entries) {
      if (!en.isIntersecting) continue;
      io.unobserve(en.target);
      const el = en.target;
      const show = (url) => { if (url) el.style.backgroundImage = `url(${JSON.stringify(url)})`; else el.classList.add('none'); };
      if (el.dataset.cvOld) wantArt(el.dataset.cvOld).then(show);
      else invoke('cover_candidate_preview', { id: el.dataset.cvNew }).then(show).catch(() => show(null));
    }
  }, { root: $('.modal-body', m), rootMargin: '300px' });
  $$('[data-cv-old], [data-cv-new]', m).forEach((el) => io.observe(el));
  S.onModalClose = () => io.disconnect();
  $('#cvGo', m).onclick = async () => {
    const ids = boxes.filter((b) => b.checked).map((b) => list[+b.dataset.cv].id);
    if (!ids.length) return;
    const embed = $('#cvEmbed', m).checked;
    const plex = !!$('#cvPlexToo', m)?.checked;
    closeModal();
    let res;
    try { res = await runJob('coverapply', () => call('cover_apply', { ids, embed, plex })); } catch { return; }
    const done = new Set(ids);
    S.coverScan.candidates = S.coverScan.candidates.filter((c) => !done.has(c.id));
    S.art.clear();
    NP_ART.clear();
    const plexNote = !plex ? ''
      : res.plex_error ? `\nPlex wasn't updated${res.plex_updated ? ` after ${plural(res.plex_updated, 'album')}` : ''}: ${res.plex_error}`
      : `\nPlex: ${plural(res.plex_updated, 'cover')} updated${res.plex_not_found ? `, ${plural(res.plex_not_found, 'album')} not found in Plex (check the path mapping on the Plex page)` : ''}.`;
    const problems = res.errors.length ? `\n${res.errors.length} problem${res.errors.length === 1 ? '' : 's'}:\n${res.errors.slice(0, 5).join('\n')}` : '';
    toast(`Upgraded ${plural(res.albums, 'cover')}${res.files_embedded ? ` and embedded them in ${plural(res.files_embedded, 'file')}` : ''}.${plexNote}${problems}`, res.errors.length || res.plex_error || res.plex_not_found ? 'warn' : 'ok', 10000);
    await loadAlbums();
    if (!curTrack()) renderDock();
    S.report = await call('cleanup_report', {}, { quiet: true }).catch(() => S.report);
    if (S.route === 'cleanup') drawReport();
  };
}

async function organizePreview() {
  let moves;
  try { moves = await call('organize_preview'); } catch { return; }
  if (!moves.length) { toast('Everything already follows the pattern.', 'ok'); return; }
  const shown = moves.slice(0, 400);
  const m = modal(`Rename ${plural(moves.length, 'file')}`, `
    <div class="note" style="margin-bottom:12px">Plex sees moved files as new, so play counts and ratings on those tracks may reset. Files that would overwrite something are skipped.</div>
    <table><thead><tr><th>Now</th><th>After</th></tr></thead><tbody>${shown.map((mv) => `<tr><td class="small">${esc(relToLib(mv.from))}</td><td class="small" style="color:#9dbcff">${esc(relToLib(mv.to))}</td></tr>`).join('')}</tbody></table>
    ${moves.length > shown.length ? `<p class="muted small">And ${(moves.length - shown.length).toLocaleString()} more.</p>` : ''}`,
  `<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="orgGo">Rename ${moves.length.toLocaleString()} files</button>`, true);
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#orgGo', m).onclick = async () => {
    closeModal();
    try {
      const r = await runJob('organize', () => call('organize_apply', { moves }));
      toast(`Moved ${plural(r.moved, 'file')}${r.extras_moved ? ` and ${r.extras_moved} covers or extras` : ''}.${r.errors.length ? `\n${r.errors.length} skipped:\n${r.errors.slice(0, 5).join('\n')}` : ''}`, r.errors.length ? 'warn' : 'ok', 9000);
      S.art.clear();
      await loadAlbums();
      S.report = await call('cleanup_report', {}, { quiet: true }).catch(() => null);
      if (S.route === 'cleanup') go('cleanup', false);
    } catch { /* shown */ }
  };
}

/* =====================================================================
   SETTINGS
   ===================================================================== */
function patternExample(pattern) {
  const vals = { artist: 'Daft Punk', albumartist: 'Daft Punk', album: 'Discovery', title: 'One More Time', year: '2001', genre: 'Electronic', track: '1', disc: '1', 'disc-': '' };
  return pattern.replace(/\{([a-z-]+)(?::(\d+))?\}/gi, (_, n, w) => {
    const v = vals[n.toLowerCase()];
    if (v === undefined) return `{${n}}`;
    return w && /^\d+$/.test(v) ? v.padStart(+w, '0') : v;
  }) + '.flac';
}

async function viewSettings() {
  topbar({ icon: 'settings', title: 'Settings', actions: '<button class="btn primary" id="stSave">Save settings</button>' });
  S.settings = await call('get_settings');
  const s = S.settings;
  const [ff, info] = await Promise.all([invoke('ffmpeg_status').catch(() => ({ found: false })), invoke('app_info').catch(() => ({}))]);
  // cls 'desktop-only': settings for the files themselves, hidden on Android (still saved as they are).
  const grp = (title, desc, rows, cls = '') => `<div class="group ${cls}"><h3>${title}</h3><p class="desc">${desc}</p><div class="panel">${rows}</div></div>`;
  view().innerHTML = `
    ${IS_ANDROID ? `<div class="group"><h3>On your phone</h3><p class="desc">Plex Hub for Android plays and manages the music on your Plex server: albums, artists, songs, playlists, ratings and Spotify copies. Library folders, imports, cleanup and syncing to players work on files, so they're in Plex Hub on Windows.</p></div>` : ''}
    ${grp('Look and layout', 'Colours, the full-screen player\'s buttons, Home, the menu, cover size and the start page.', `
      <div class="prow"><span class="k">Customize</span><div class="ctl"><button class="btn" data-route-btn="customize">${ic('palette')}Open Customize</button></div></div>`)}
    ${grp('Library', 'Where your music lives and how files are named.', `
      <div class="prow"><label for="stLib">Music library folder</label><div><div class="ctl"><input type="text" id="stLib" value="${esc(s.library_path)}" placeholder="\\\\DS920\\music or M:\\"><button class="btn" data-browse="stLib">Browse</button></div><div class="hint">Your Synology music share. A mapped drive or a \\\\NAS\\share path both work.</div></div></div>
      <div class="prow"><label for="stPattern">File naming</label><div><div class="ctl"><input type="text" id="stPattern" value="${esc(s.organize_pattern)}"></div><div class="hint">Example: <span style="color:var(--text)" id="stPatternEx"></span><br>Use {albumartist} {artist} {album} {title} {year} {genre} {track:02} {disc}, and {disc-} for a "2-" prefix on multi-disc albums only.</div></div></div>`, 'desktop-only')}
    ${grp('Import', 'New music dropped into a folder on this PC.', `
      <div class="prow"><label for="stImport">Import folder</label><div class="ctl"><input type="text" id="stImport" value="${esc(s.import_path)}"><button class="btn" data-browse="stImport">Browse</button></div></div>
      <div class="prow"><label for="stMode">When importing</label><div class="ctl"><select id="stMode"><option value="move" ${s.import_mode !== 'copy' ? 'selected' : ''}>Move files into the library</option><option value="copy" ${s.import_mode === 'copy' ? 'selected' : ''}>Copy files and keep the originals</option></select></div></div>
      <div class="prow"><span class="k">Automatically</span><div class="stack" style="gap:9px">
        <label class="check"><input type="checkbox" id="stAuto" ${s.auto_import ? 'checked' : ''}> Import finished, fully tagged albums</label>
        <label class="check"><input type="checkbox" id="stPlexScan" ${s.scan_plex_after_import ? 'checked' : ''}> Ask Plex to scan new albums</label>
        <label class="check"><input type="checkbox" id="stFolderArt" ${s.folder_art_on_import ? 'checked' : ''}> Write folder.jpg into new albums</label></div></div>
      <div class="prow"><label for="stArtSize">folder.jpg size</label><div class="ctl"><input type="number" class="narrow" id="stArtSize" value="${s.folder_art_size}" min="100" max="1500" style="width:110px"><span class="muted">pixels square. 500 suits Rockbox on an iPod Classic.</span></div></div>`, 'desktop-only')}
    ${grp('Conversion', 'Used when a player can\'t play a file, such as FLAC on an MP3-only player.', `
      <div class="prow"><span class="k">ffmpeg</span><div>${ff.found ? `<span class="pill ok">Found</span> <span class="muted small">${esc(ff.version)}</span><div class="path">${esc(ff.path)}</div>` : '<span class="pill bad">Not found</span><div class="hint">Install it with winget install Gyan.FFmpeg, then reopen this page.</div>'}</div></div>
      <div class="prow"><label for="stFf">ffmpeg location</label><div class="ctl"><input type="text" id="stFf" value="${esc(s.ffmpeg_path)}" placeholder="Found automatically"><button class="btn" id="stFfBrowse">Browse</button></div></div>
      <div class="prow"><label for="stThreads">Conversions at once</label><div class="ctl"><input type="number" class="narrow" id="stThreads" value="${s.convert_threads}" min="0" max="32" style="width:90px"><span class="muted">0 picks automatically (CPU cores minus one)</span></div></div>`, 'desktop-only')}
    ${grp('Playback', 'How songs follow each other, how they\'re rated, and where music from Plex plays. Changes apply straight away.', `
      <div class="prow"><label for="stTrans">Between songs</label><div><div class="ctl"><select id="stTrans">
          <option value="sweet" ${PLAYBACK.transition === 'sweet' ? 'selected' : ''}>Sweet fades</option>
          <option value="crossfade" ${PLAYBACK.transition === 'crossfade' ? 'selected' : ''}>Crossfade</option>
          <option value="gapless" ${PLAYBACK.transition === 'gapless' ? 'selected' : ''}>Gapless, no fades</option></select></div>
        <div class="hint" id="stTransHint"></div></div></div>
      <div class="prow"><label for="stFade" id="stFadeK">Longest fade</label><div class="ctl"><input type="range" id="stFade" min="1" max="12" step="1" value="${PLAYBACK.secs}" style="width:220px" aria-describedby="stFadeV"><span class="muted" id="stFadeV"></span></div></div>
      <div class="prow"><label for="stLevel">Volume levelling</label><div><div class="ctl"><select id="stLevel">
          <option value="auto" ${PLAYBACK.level === 'auto' ? 'selected' : ''}>Automatic</option>
          <option value="song" ${PLAYBACK.level === 'song' ? 'selected' : ''}>Every song alike</option>
          <option value="album" ${PLAYBACK.level === 'album' ? 'selected' : ''}>Every album alike</option>
          <option value="off" ${PLAYBACK.level === 'off' ? 'selected' : ''}>Off</option></select></div>
        <div class="hint" id="stLevelHint"></div></div></div>
      <div class="prow"><span class="k">Equalizer</span><div><div class="ctl"><button class="btn" id="stEq">${ic('eq')}${EQ.on ? esc(eqName()) : 'Off'}</button></div>
        <div class="hint">Ten bands from deep bass to the highest treble, with presets and presets of your own.</div></div></div>
      <div class="prow"><label for="stRatings">Song ratings</label><div><div class="ctl"><select id="stRatings">
          <option value="stars" ${starsOn() ? 'selected' : ''}>Stars</option>
          <option value="like" ${starsOn() ? '' : 'selected'}>Like button</option></select></div>
        <div class="hint">Stars show each song's Plex rating, half stars too, in the player, the full-screen view and its queue, playlists and the Tracks list (which can be sorted by it). Click a star to rate a song, the left half for half a star, or click its rating again to clear it. Ratings are kept in Plex, so Plexamp shows the same ones. Like sets 5 stars.</div></div></div>
      <div class="prow"><span class="k">Lyrics</span><div><label class="check"><input type="checkbox" id="stLyrOnline" ${s.lyrics_online !== false ? 'checked' : ''}> Look up lyrics online when Plex has none</label>
        <div class="hint">The Lyrics button in the full-screen player shows the words of the song playing, lit line by line when they're synced. They come from Plex first: .lrc or .txt lyrics files beside your songs, or LyricFind with Plex Pass.${IS_ANDROID ? '' : ' Lyrics saved in a song\'s tags are used too.'} Otherwise Plex Hub looks on LRCLIB (lrclib.net), a free lyrics library, which is sent the song's title, artist, album and length.</div></div></div>
      <div class="prow"><span class="k">Remote control</span><div><div class="ctl" id="stRemote"><span class="muted">Checking…</span></div>
        <div class="hint">${IS_ANDROID ? 'Shows this phone in the cast list of Plexamp (and the Plex apps) on your other devices, so they can choose what it plays and control it. Set it up once: Plex asks you to approve "Plex Hub" as a player on your account. Both need to be on the same Wi-Fi.' : 'Shows Plex Hub in the cast list of Plexamp (and the Plex apps) on your phone, tablet or another computer, so they can choose what it plays and control it. Set it up once: Plex asks you to approve "Plex Hub" as a player on your account. If Windows then asks whether Plex Hub may use the network, allow it on private networks, or your phone can\'t reach it.'}</div></div></div>
      <div class="prow desktop-only"><label for="stOut">Output</label><div><div class="ctl"><select id="stOut"><option value="">System default</option></select></div>
        <div class="hint">Pick a Voicemeeter input to give music its own fader without changing your Windows default: with Banana or Potato, "Voicemeeter AUX Input" keeps music on its own strip. For hi-res, set Voicemeeter's Preferred Main SampleRate (Menu > System Settings) to 96 or 192 kHz and give the input the same rate in Windows Sound settings; music is converted to the output's rate.<br>Surround music (5.1, 7.1) plays on its own speakers when the output is set up for them (Windows Sound settings > the output > Speaker setup); on a stereo output it's folded down to two speakers.</div></div></div>`)}
    ${grp('Spotify', 'Copy Plex playlists to your Spotify with the Export button on a playlist. Uses a free Spotify developer app of your own, which needs Spotify Premium.', `
      <div class="prow"><span class="k">Account</span><div><div class="ctl" id="stSpStatus"><span class="muted">Checking…</span></div></div></div>
      <div class="prow"><label for="stSpId">App Client ID</label><div><div class="ctl"><input type="text" id="stSpId" value="${esc(s.spotify?.client_id || '')}" spellcheck="false"></div><div class="hint" id="stSpHint">From your app at developer.spotify.com.</div></div></div>`)}
    <div class="group desktop-only"><h3>Device profiles</h3><p class="desc">What each kind of player can play and how files are laid out on it. Duplicate one to make your own.</p>
      <div class="panel pad"><table><thead><tr><th>Profile</th><th>Plays</th><th>Converts to</th><th></th></tr></thead><tbody>${S.profiles.map((p, i) => `
        <tr><td><b>${esc(p.name)}</b>${p.builtin ? '' : ' <span class="pill blue">Custom</span>'}</td><td class="small muted">${esc(p.formats.join(', ').toUpperCase())}</td><td class="small">${esc(p.target.toUpperCase())} ${esc(p.quality)}</td>
        <td style="text-align:right;white-space:nowrap"><button class="btn sm ghost" data-dup="${i}">Duplicate</button>${p.builtin ? '' : ` <button class="btn sm" data-edit="${i}">Edit</button> <button class="btn sm ghost danger" data-del="${i}">Delete</button>`}</td></tr>`).join('')}</tbody></table></div></div>
    ${grp('Other', 'MusicBrainz lookups and stored data.', `
      <div class="prow"><label for="stMb">MusicBrainz contact</label><div><div class="ctl"><input type="text" id="stMb" value="${esc(s.mb_contact)}" placeholder="Optional email or website"></div><div class="hint">MusicBrainz asks apps to include a contact with their requests.</div></div></div>
      <div class="prow"><span class="k">Thumbnail cache</span><div><div class="ctl"><button class="btn" id="stCache">Clear thumbnail cache</button></div><div class="path" style="margin-top:6px">${esc(info.data_dir || '')}</div></div></div>`)}`;
  const fillOutputs = () => {
    const sel = $('#stOut');
    if (!sel) return;
    // A saved output that isn't connected right now stays listed (music goes to the default meanwhile).
    const missing = OUT.id && !OUT.devices.some((d) => d.name === OUT.id) ? `<option value="${esc(OUT.id)}" selected>${esc(OUT.id)} (not connected)</option>` : '';
    sel.innerHTML = `<option value="">System default</option>${missing}` + OUT.devices.map((d) => `<option value="${esc(d.name)}" ${d.name === OUT.id ? 'selected' : ''}>${esc(outLabel(d))}</option>`).join('');
  };
  listOutputs().then(fillOutputs);
  $('#stOut').onchange = async (e) => {
    if (!(await setOutput(e.target.value))) fillOutputs();
  };
  // Between songs: what each choice does, and the slider that goes with it.
  const showTrans = () => {
    const t = $('#stTrans').value;
    $('#stTransHint').textContent = {
      sweet: "A song that fades out overlaps the next one as it fades, using Plex's loudness analysis of each song. Songs that end abruptly, and songs from the same album, follow on with no gap. Songs Plex hasn't analysed yet play gaplessly.",
      crossfade: 'Every song overlaps the next by the length below, one fading out as the other fades in. Songs from the same album still follow on with no gap.',
      gapless: 'Each song starts the instant the one before ends, with no gap and no fade.',
    }[t];
    $('#stFadeK').textContent = t === 'crossfade' ? 'Crossfade length' : 'Longest fade';
    $('#stFade').disabled = t === 'gapless';
    $('#stFadeV').textContent = `${$('#stFade').value} seconds`;
  };
  showTrans();
  // Remote control: set up, or on (with where it answers), or a problem to show.
  const showRemote = async () => {
    const box = $('#stRemote');
    if (!box) return;
    const r = await invoke('remote_status').catch(() => null);
    if (!r || !$('#stRemote')) return;
    if (!r.linked) {
      box.innerHTML = '<span class="pill">Off</span><button class="btn sm" id="stRemoteOn">Set up…</button>';
      $('#stRemoteOn').onclick = () => remoteSetup(showRemote);
      return;
    }
    const note = r.error ? r.error : `Shows up as "Plex Hub"${r.address ? ` · ${r.address}` : ''}`;
    box.innerHTML = `<span class="pill ${r.error ? 'bad' : 'ok'}">${r.error ? 'Problem' : 'On'}</span><span class="muted small">${esc(note)}</span><button class="btn sm ghost" id="stRemoteOff">Turn off</button>`;
    $('#stRemoteOff').onclick = async () => {
      try { await call('remote_unlink'); toast('Plex Hub no longer shows up in Plexamp.', 'ok'); } catch { /* shown */ }
      showRemote();
    };
  };
  showRemote();
  $('#stTrans').onchange = () => { PLAYBACK.transition = $('#stTrans').value; applyPlayback(true); showTrans(); };
  const showLevel = () => {
    $('#stLevelHint').textContent = {
      auto: 'Plays songs at about the same loudness, from Plex\'s analysis of them. An album played in order keeps its own quiet and loud songs; shuffles and playlists are evened out song by song.',
      song: 'Every song at about the same loudness, from Plex\'s analysis of them, even within an album.',
      album: 'Every album at about the same loudness, from Plex\'s analysis, with its quiet and loud songs as the artist made them.',
      off: 'Songs play as loud as they were made.',
    }[PLAYBACK.level] + (PLAYBACK.level === 'off' ? '' : ' Songs Plex hasn\'t analysed yet play as they are.');
  };
  showLevel();
  $('#stLevel').onchange = () => { PLAYBACK.level = $('#stLevel').value; applyPlayback(true); showLevel(); };
  $('#stEq').onclick = () => go('eq');
  $('#stRatings').onchange = () => {
    PLAYBACK.ratings = $('#stRatings').value;
    try { localStorage.setItem('mh-playback', JSON.stringify(PLAYBACK)); } catch { /* ignore */ }
    applyRatings();
  };
  $$('[data-route-btn]').forEach((b) => (b.onclick = () => go(b.dataset.routeBtn)));
  $('#stLyrOnline').onchange = async (e) => {
    try {
      await saveSettings((x) => { x.lyrics_online = e.target.checked; });
      // Songs found to have none may have some now (or the reverse): look again.
      LYR.cache.clear();
      LYR.errors.clear();
    } catch { e.target.checked = !e.target.checked; }
  };
  $('#stFade').oninput = showTrans;
  $('#stFade').onchange = () => { PLAYBACK.secs = +$('#stFade').value; applyPlayback(true); };
  const ex = () => ($('#stPatternEx').textContent = patternExample($('#stPattern').value));
  ex();
  $('#stPattern').oninput = ex;
  $$('[data-browse]').forEach((b) => (b.onclick = async () => { const p = await pickFolder('Choose a folder'); if (p) $(`#${b.dataset.browse}`).value = p; }));
  $('#stFfBrowse').onclick = async () => { const p = await call('pick_file', { title: 'Find ffmpeg.exe', kind: 'exe' }); if (p) $('#stFf').value = p; };
  $('#stCache').onclick = async () => { const n = await call('clear_cache'); S.art.clear(); toast(`Cleared ${fmtBytes(n)}.`, 'ok'); };
  invoke('spotify_status').then((sp) => {
    const box = $('#stSpStatus');
    if (!box) return;
    $('#stSpHint').textContent = `From your app at developer.spotify.com. The app's Redirect URI must be ${sp.redirect_uri}`;
    box.innerHTML = sp.connected
      ? `<span class="pill ok">Connected</span>${sp.user ? ` <span class="muted">as ${esc(sp.user)}</span>` : ''}<button class="btn sm ghost" id="stSpOut">Disconnect</button>`
      : `<span class="pill">Not connected</span><button class="btn sm" id="stSpIn">Connect…</button>`;
    const out = $('#stSpOut');
    if (out) out.onclick = async () => { try { await call('spotify_disconnect'); go('settings', false); } catch { /* shown */ } };
    const conn = $('#stSpIn');
    if (conn) conn.onclick = () => spotifySetup(() => go('settings', false));
  }).catch(() => {});
  $('#stSave').onclick = async () => {
    try {
      await saveSettings((x) => {
        x.library_path = $('#stLib').value.trim();
        x.organize_pattern = $('#stPattern').value.trim() || x.organize_pattern;
        x.import_path = $('#stImport').value.trim();
        x.import_mode = $('#stMode').value;
        x.auto_import = $('#stAuto').checked;
        x.scan_plex_after_import = $('#stPlexScan').checked;
        x.folder_art_on_import = $('#stFolderArt').checked;
        x.folder_art_size = Math.max(100, Math.min(1500, parseInt($('#stArtSize').value, 10) || 500));
        x.ffmpeg_path = $('#stFf').value.trim();
        x.convert_threads = Math.max(0, parseInt($('#stThreads').value, 10) || 0);
        x.mb_contact = $('#stMb').value.trim();
        x.spotify = { ...(x.spotify || {}), client_id: $('#stSpId').value.trim() };
      });
      toast('Settings saved.', 'ok');
      // A library folder set or cleared switches the Library pages between it and Plex.
      const before = S.source;
      await loadAlbums();
      if (S.source !== before && S.route === 'settings') renderNav();
      if (!curTrack()) renderDock();
      go('settings', false);
    } catch { /* shown */ }
  };
  $$('[data-dup]').forEach((b) => (b.onclick = () => {
    const p = structuredClone(S.profiles[+b.dataset.dup]);
    p.id = `custom-${Date.now().toString(36)}`;
    p.name = `${p.name} (copy)`;
    p.builtin = false;
    editProfile(p);
  }));
  $$('[data-edit]').forEach((b) => (b.onclick = () => editProfile(structuredClone(S.profiles[+b.dataset.edit]))));
  $$('[data-del]').forEach((b) => (b.onclick = async () => {
    const p = S.profiles[+b.dataset.del];
    await saveSettings((x) => { x.custom_profiles = x.custom_profiles.filter((c) => c.id !== p.id); });
    S.profiles = await call('profiles');
    go('settings', false);
  }));
}

const ALL_FORMATS = ['mp3', 'aac', 'alac', 'flac', 'vorbis', 'opus', 'wav', 'aiff', 'wma'];
function editProfile(p) {
  const opt = (v, cur, label) => `<option value="${v}" ${String(v) === String(cur) ? 'selected' : ''}>${label}</option>`;
  const m = modal(p.name, `
    <div class="prow"><label>Name</label><div class="ctl"><input type="text" id="pfName" value="${esc(p.name)}"></div></div>
    <div class="prow"><label>Plays natively</label><div class="row">${ALL_FORMATS.map((f) => `<label class="check"><input type="checkbox" data-fmt="${f}" ${p.formats.includes(f) ? 'checked' : ''}> ${f.toUpperCase()}</label>`).join('')}</div></div>
    <div class="prow"><label>Convert others to</label><div class="ctl"><select id="pfTarget">${['mp3', 'aac', 'alac', 'flac', 'opus', 'vorbis'].map((t) => opt(t, p.target, t.toUpperCase())).join('')}</select>
      <input type="text" class="narrow" id="pfQuality" value="${esc(p.quality)}" style="width:90px" title="MP3: v0 to v9, or kbps like 320. AAC and Opus: kbps. Vorbis: 0 to 10."><span class="muted small">MP3: V0 or 320. AAC: 256.</span></div></div>
    <div class="prow"><label>Highest sample rate</label><div class="ctl"><select id="pfRate">${[[0, 'No limit'], [44100, '44.1 kHz'], [48000, '48 kHz'], [96000, '96 kHz'], [192000, '192 kHz']].map(([v, l]) => opt(v, p.max_sample_rate, l)).join('')}</select>
      <select id="pfBits">${[[0, 'Any bit depth'], [16, '16-bit max'], [24, '24-bit max']].map(([v, l]) => opt(v, p.max_bit_depth, l)).join('')}</select></div></div>
    <div class="prow"><label>Space saver</label><label class="check"><input type="checkbox" id="pfLossy" ${p.convert_lossless ? 'checked' : ''}> Convert lossless files even if the device can play them</label></div>
    <div class="prow"><label>Music folder on device</label><div class="ctl"><input type="text" id="pfDir" value="${esc(p.music_dir)}" placeholder="Music"></div></div>
    <div class="prow"><label>Layout on device</label><div class="ctl"><input type="text" id="pfLayout" value="${esc(p.layout)}"></div></div>
    <div class="prow"><label>Album art</label><div class="ctl">folder.jpg <input type="number" class="narrow" id="pfFolderArt" value="${p.folder_art}" style="width:80px"> px, embedded <input type="number" class="narrow" id="pfEmbed" value="${p.embed_art}" style="width:80px"> px <span class="muted small">(0 for none)</span></div></div>
    <div class="prow"><label>Tags</label><label class="check"><input type="checkbox" id="pfId3" ${p.id3v23 ? 'checked' : ''}> ID3v2.3 for MP3 (best for older players)</label></div>
    <div class="prow"><label>Playlists</label><div class="ctl"><select id="pfPl">${[['', 'None'], ['m3u8', 'M3U8 (UTF-8)'], ['m3u', 'M3U']].map(([v, l]) => opt(v, p.playlist_format, l)).join('')}</select>
      in <input type="text" class="narrow" id="pfPlDir" value="${esc(p.playlist_dir)}" style="width:130px"><label class="check"><input type="checkbox" id="pfBs" ${p.playlist_backslash ? 'checked' : ''}> Windows-style paths</label></div></div>
    <div class="prow"><label>Max name length</label><div class="ctl"><input type="number" class="narrow" id="pfMax" value="${p.max_component}" style="width:90px"> characters</div></div>
    <div class="prow"><label>Notes</label><div class="ctl"><input type="text" id="pfNotes" value="${esc(p.notes)}"></div></div>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="pfSave">Save profile</button>', true);
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#pfSave', m).onclick = async () => {
    const np = {
      ...p,
      name: $('#pfName', m).value.trim() || p.name,
      formats: $$('[data-fmt]', m).filter((c) => c.checked).map((c) => c.dataset.fmt),
      target: $('#pfTarget', m).value,
      quality: $('#pfQuality', m).value.trim(),
      max_sample_rate: +$('#pfRate', m).value,
      max_bit_depth: +$('#pfBits', m).value,
      convert_lossless: $('#pfLossy', m).checked,
      music_dir: $('#pfDir', m).value.trim(),
      layout: $('#pfLayout', m).value.trim() || p.layout,
      folder_art: Math.max(0, parseInt($('#pfFolderArt', m).value, 10) || 0),
      embed_art: Math.max(0, parseInt($('#pfEmbed', m).value, 10) || 0),
      id3v23: $('#pfId3', m).checked,
      playlist_format: $('#pfPl', m).value,
      playlist_dir: $('#pfPlDir', m).value.trim(),
      playlist_backslash: $('#pfBs', m).checked,
      max_component: Math.max(16, parseInt($('#pfMax', m).value, 10) || 100),
      notes: $('#pfNotes', m).value.trim(),
      builtin: false,
    };
    if (!np.formats.length) { toast('Pick at least one format the device plays.', 'warn'); return; }
    await saveSettings((x) => {
      x.custom_profiles = (x.custom_profiles || []).filter((c) => c.id !== np.id);
      x.custom_profiles.push(np);
    });
    S.profiles = await call('profiles');
    closeModal();
    toast('Profile saved.', 'ok');
    go('settings', false);
  };
}

/* =====================================================================
   CUSTOMIZE: the look and layout (CUSTOM, near the top), changed live
   ===================================================================== */
const ACCENTS = [['#2f6fed', 'Blue'], ['#8b5cf6', 'Purple'], ['#d946ef', 'Magenta'], ['#ec4899', 'Pink'], ['#ef4444', 'Red'], ['#f97316', 'Orange'],
  ['#eab308', 'Yellow'], ['#22c55e', 'Green'], ['#14b8a6', 'Teal'], ['#06b6d4', 'Cyan'], ['#64748b', 'Slate']];
// [id, icon, label, Windows only]
const NAV_ENTRIES = [['library', 'library', 'Browse (genres, years, moods, downloads...)'], ['albums', 'album', 'Albums'], ['artists', 'artist', 'Artists'], ['tracks', 'tracks', 'Tracks'], ['playlists', 'playlist', 'Playlists'],
  ['devices', 'device', 'Devices', true], ['import', 'import', 'Import', true], ['cleanup', 'cleanup', 'Cleanup', true], ['friends', 'users', 'Friends'], ['stats', 'chart', 'Your stats'], ['plex', 'plex', 'Plex']];
const npShown = (x) => NP_ITEMS[x.id] && !(IS_ANDROID && NP_ITEMS[x.id].desktop);
// Change the customizations, save them and show the result everywhere. `focus`: a button to focus
// once the page is redrawn (so the arrow keys' place isn't lost).
function setCustom(mutate, focus = '') {
  mutate(CUSTOM);
  saveCustom();
  applyCustom();
  glassTint();
  renderNav();
  if (NP.open) renderNowPlaying();
  if (S.route === 'customize') {
    drawCustomize();
    if (focus) $(focus)?.focus();
  }
}
// Move an entry of a list one place up (-1) or down (1), past entries that aren't shown here.
function moveEntry(list, id, dir, shown = () => true) {
  const i = list.findIndex((x) => x.id === id);
  let j = i + dir;
  while (j >= 0 && j < list.length && !shown(list[j])) j += dir;
  if (i >= 0 && j >= 0 && j < list.length) [list[i], list[j]] = [list[j], list[i]];
}
function viewCustomize() {
  topbar({ icon: 'palette', title: 'Customize', actions: `<button class="btn" id="cuSee">${ic('expand')}See the player</button><button class="btn ghost" id="cuReset">Reset all</button>` });
  drawCustomize();
  if (!BANNER.loaded) bannerLoad().then(() => { if (S.route === 'customize') drawCustomize(); }); // the banner of your own, for its preview
  $('#cuSee').onclick = () => (curTrack() ? openNowPlaying() : toast('Play a song first; the full-screen player shows what it plays.'));
  $('#cuReset').onclick = () => {
    const before = structuredClone(CUSTOM);
    setCustom(() => { CUSTOM = structuredClone(CUSTOM_DEFAULTS); });
    toast('Everything is back to how it came.', 'ok', 8000, { label: 'Undo', run: () => setCustom(() => { CUSTOM = before; }) });
  };
}
function drawCustomize() {
  const c = CUSTOM;
  const main = $('#main');
  const keep = main.scrollTop;
  const seg = (key, opts, val) => `<div class="seg" data-seg="${key}" role="group">${opts.map(([v, l]) => `<button class="${val === v ? 'on' : ''}" data-v="${v}" aria-pressed="${val === v}">${l}</button>`).join('')}</div>`;
  const grp = (title, desc, body) => `<div class="group"><h3>${title}</h3><p class="desc">${desc}</p><div class="panel">${body}</div></div>`;
  const arrows = cuArrows;

  // The full-screen player: where each button goes, in order.
  const np = c.np.filter(npShown);
  const npList = np.map((x, i) => {
    const it = NP_ITEMS[x.id];
    const opts = [['row', 'Button'], ...(it.tab ? [['tab', 'Tab']] : []), ...(it.bar ? [['bar', 'Progress bar']] : []), ...(it.top ? [['top', 'Top right']] : []), ['off', 'Hidden']];
    return `<div class="cu-item ${x.at === 'off' ? 'off' : ''}">${ic(it.icon)}<span class="lbl">${esc(it.label)}</span>${seg(`np:${x.id}`, opts, x.at)}${arrows('np', x.id, i === 0, i === np.length - 1, it.label)}</div>`;
  }).join('');
  const names = (at) => npPlaced(at).map((id) => esc(NP_ITEMS[id][at === 'tab' ? 'tab' : 'label'])).join(' · ') || 'none';
  // With the tabs off, buttons set to Tab that aren't pages below the player can't be reached.
  const lost = c.npTabs ? [] : npPlaced('tab').filter((id) => !NP_PAGES.includes(id)).map((id) => NP_ITEMS[id].label);
  // The bottom bar's buttons: shown or not, in order.
  const bar = c.bar.filter(barShown);
  const barRows = bar.map((x, i) => {
    const [icon, label, , long] = BAR_ITEMS[x.id];
    return `<div class="cu-item ${x.on ? '' : 'off'}">${ic(icon)}<span class="lbl">${esc(long || label)}</span><label class="check"><input type="checkbox" data-bar-item="${x.id}" ${x.on ? 'checked' : ''}> Show</label>${arrows('bar', x.id, i === 0, i === bar.length - 1, label)}</div>`;
  }).join('');
  const barNames = esc(bar.filter((x) => x.on).map((x) => BAR_ITEMS[x.id][1]).join(' · ')) || 'nothing (use ☰ for the menu)';
  // The Library page's tiles: shown or not, in order.
  const lib = c.lib.filter(libShown);
  const libRows = lib.map((x, i) => {
    const [, icon, label] = LIB_CATS.find((y) => y[0] === x.id);
    return `<div class="cu-item ${x.on ? '' : 'off'}">${ic(icon)}<span class="lbl">${esc(label)}</span><label class="check"><input type="checkbox" data-lib-item="${x.id}" ${x.on ? 'checked' : ''}> Show</label>${arrows('lib', x.id, i === 0, i === lib.length - 1, label)}</div>`;
  }).join('');
  const nav = NAV_ENTRIES.filter((n) => !(IS_ANDROID && n[3])).map(([id, icon, label]) => {
    const on = !c.nav.includes(id);
    return `<div class="cu-item ${on ? '' : 'off'}">${ic(icon)}<span class="lbl">${label}</span><label class="check"><input type="checkbox" data-nav="${id}" ${on ? 'checked' : ''}> Show</label></div>`;
  }).join('');
  const custom = !ACCENTS.some(([hex]) => hex === c.accent);

  view().innerHTML = `
    ${grp('Colours', 'The colour of buttons, selections and highlights, the background, and the full-screen player. Changes show straight away.', `
      <div class="prow"><span class="k">Accent colour</span><div>
        <div class="vc-swatches" style="margin:0 0 12px">${ACCENTS.map(([hex, name]) => `<button class="vc-sw ${c.accent === hex ? 'on' : ''}" data-accent="${hex}" style="background:${hex}" title="${name}" aria-label="${name}" aria-pressed="${c.accent === hex}"></button>`).join('')}</div>
        <label class="vc-any">Any colour <input type="color" id="cuAny" value="${c.accent}">${custom ? '<span class="pill blue">In use</span>' : ''}</label></div></div>
      <div class="prow"><span class="k">Background</span><div>${seg('base', [['dark', 'Dark'], ['black', 'Black'], ['dim', 'Dim'], ['tint', 'Tinted']], c.base)}
        <div class="hint">Black suits phones with OLED screens. Tinted takes a dark shade of your accent colour.</div></div></div>      <div class="prow"><span class="k">Full-screen player</span><div>${seg('npColor', [['cover', 'Cover'], ['accent', 'Accent'], ['plain', 'Plain'], ['black', 'Black']], c.npColor)}
        <div class="hint">The colour the cover fades into, and the Up next list below it. Cover takes a colour from each song's album cover, Accent is your accent colour above. To give one album its own colour, play it, tap ⋮ at the end of the full-screen player's buttons and choose Background colour.</div>
        ${NP_PICK.size ? `<div class="hint cu-own">${NP_PICK.size === 1 ? '1 album has its own colour.' : `${NP_PICK.size.toLocaleString()} albums have their own colour.`} <button class="btn sm" id="cuForgetCols">Give ${NP_PICK.size === 1 ? 'it' : 'them'} the usual colour</button></div>` : ''}</div></div>`)}
    ${grp('Full-screen player buttons', 'Put each button beside the play controls (Button), along the bottom (Tab), or hide it. The format can also go under the progress bar, between the times (Progress bar), and Lyrics in the top right corner (Top right). The arrows change the order.', `
      <div class="cu-list">${npList}</div>
      <p class="cu-sum">Beside the controls: <b>${names('row')}</b><br>Along the bottom: <b>${c.npTabs ? names('tab') : 'none (tabs are off)'}</b>${npPlaced('bar').length ? `<br>Under the progress bar: <b>${names('bar')}</b>` : ''}${npPlaced('top').length ? `<br>Top right: <b>${names('top')}</b>` : ''}</p>
      <div class="prow"><span class="k">Tabs</span><div><label class="check"><input type="checkbox" id="cuTabs" ${c.npTabs ? 'checked' : ''}> Show the tabs along the bottom</label>
        <div class="hint">Off, the player moves down into their room. Pull the player up (or tap the arrow at the bottom) for Up next, Lyrics, History and Related.${lost.length ? ` ${esc(lost.join(' and '))} ${lost.length > 1 ? 'are set to Tab, so they\'re out of reach: make them Buttons' : 'is set to Tab, so it\'s out of reach: make it a Button'}.` : ''}</div></div></div>
      <div class="prow"><span class="k">With lyrics</span><div><label class="check"><input type="checkbox" id="cuTuck" ${c.lyrTuck ? 'checked' : ''}> Tuck the title, these buttons and the progress bar away while lyrics play</label>
        <div class="hint">As soon as the lyrics show, when the screen is taller than it's wide, so the lyrics get more room. The song's name moves to the top, and a tap brings everything back for a few seconds.</div></div></div>`)}
    ${grp('Navigation', 'How you get around: the sidebar (on a phone, the menu behind ☰), or a bar of buttons along the bottom with the player above it. With the bar, ☰ and the name of the page leave the top bar: put Menu on the bar for everything in the sidebar, such as your playlists.', `
      <div class="prow"><span class="k">Style</span><div>${seg('navStyle', [['side', 'Sidebar'], ['bar', 'Bottom bar']], c.navStyle)}</div></div>
      <div class="prow"><span class="k">Look</span><div>${seg('glass', [['off', 'Solid'], ['black', 'Black glass'], ['clear', 'Clear glass']], c.glass)}
        <div class="hint">The top bar, the menu, the player bar${c.navStyle === 'bar' ? ' and the bottom bar' : ''}. Glass lets the page show through, blurred, as it scrolls underneath: black glass darkens it, clear glass keeps its colours.</div></div></div>
      <div class="prow"><span class="k">Bar colour</span><div>${seg('glassTint', [['off', 'Plain'], ['player', 'Player bar'], ['all', 'All bars']], c.glassTint)}
        <div class="hint">From the cover of the song playing (or the colour you gave its album in the full-screen player), changing gently with each song: just the player bar, or the top bar, menu${c.navStyle === 'bar' ? ' and bottom bar' : ''} too. ${c.glass === 'off' ? 'Solid bars take a dark shade of it.' : 'The glass is tinted with it.'}</div></div></div>
      <div class="prow"><span class="k">Play button</span><div>${seg('playBtn', [['round', 'Circle'], ['plain', 'Like Next']], c.playBtn)}
        <div class="hint">The player bar's play and pause button: a white circle, or an outline like the Next button beside it.</div></div></div>
      ${c.navStyle === 'bar' ? `
      <div class="prow"><span class="k">Shape</span><div>${seg('barShape', [['round', 'Rounded'], ['soft', 'Rounded square']], c.barShape)}
        <div class="hint">The bottom bar and the player above it: round ends, or squares with softly rounded corners.</div></div></div>
      <div class="prow"><span class="k">Button size</span><div>${seg('barSize', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.barSize)}</div></div>
      <div class="prow"><span class="k">Names</span><div><label class="check"><input type="checkbox" id="cuBarLabels" ${c.barLabels ? 'checked' : ''}> Show each button's name under its icon</label></div></div>
      <div class="cu-list">${barRows}</div>
      <p class="cu-sum">On the bar, left to right: <b>${barNames}</b></p>` : ''}`)}
    ${grp('Home', `A banner across the top, and the sections of the Home page, top to bottom. ${ic('grid')} changes a section's layout: a row that scrolls sideways or a grid, covers or a list, how many rows and columns. On Home, ⋮ beside a section's name does the same.`, `
      <div class="prow"><span class="k">Banner</span><div>
        <label class="check"><input type="checkbox" id="cuBanner" ${c.banner ? 'checked' : ''}> Show a banner across the top of Home</label>
        <div class="cu-banner">
          <div class="cu-ban-prev">${BANNER.url ? bannerMedia() : ic('image')}</div>
          <div class="cu-ban-btns"><button class="btn sm" id="cuBanImg">${ic('image')}Image or GIF</button><button class="btn sm" id="cuBanVid">${ic('video')}Video</button>${BANNER.url ? `<button class="btn sm ghost" id="cuBanDel">${ic('trash')}Remove</button>` : ''}</div>
        </div>
        <input type="file" id="cuBanImgIn" accept="image/*" hidden><input type="file" id="cuBanVidIn" accept="video/*" hidden>
        <div class="hint">${BANNER.url ? `Yours: ${esc(BANNER.name)}${bannerIsVideo() ? ' (it plays silently, on a loop)' : ''}. A copy is kept in the app, so it stays if the file is moved.` : 'Pick an image, an animated GIF or a video of your own. Until then it shows the cover of the album you added last.'} It fades into the page, with your picture, your name and your server's highlights on it. On Home, ⋮ at its top right changes it, and a tap on your picture changes that.</div>
      </div></div>
      ${c.banner ? `<div class="prow"><span class="k">Banner height</span><div>
        <div class="cu-range"><input type="range" id="cuBanH" min="${BANNER_H.min}" max="${BANNER_H.max}" step="1" value="${c.bannerH}" aria-label="Banner height, as a share of the screen"><output id="cuBanHv">${c.bannerH}%</output></div>
        <div class="hint">How much of the screen's height it takes. Shorter, your picture, name and highlights move up, and it goes no shorter than they need. To see it as you go, use ⋮ › Height on Home.</div></div></div>
      <div class="prow"><span class="k">Banner shows</span><div>${seg('bannerPos', [['top', 'Top'], ['center', 'Middle'], ['bottom', 'Bottom']], c.bannerPos)}
        <div class="hint">The part of the picture or video that shows when it doesn't fit the banner's shape.</div></div></div>` : ''}
      <div class="prow"><span class="k">Favourites</span><div>
        <div class="hs-favs"><button class="btn sm" data-fav-pick="pl">${ic('heart')}Playlists${FAVS.pl.length ? ` (${FAVS.pl.length})` : ''}</button><button class="btn sm" data-fav-pick="ar">${ic('heart')}Artists${FAVS.ar.length ? ` (${FAVS.ar.length})` : ''}</button></div>
        <div class="hint">For the Favourite playlists and Favourite artists sections. ♥ on a playlist's or an artist's page adds one too.</div></div></div>
      <div class="cu-list">${homeRowsHtml()}</div>`)}
    ${grp('Menu', 'The pages listed in the menu. Hidden ones are still there from Home and their buttons.', `<div class="cu-list">${nav}</div>`)}
    ${grp('Library page', 'The banner and the tiles on the Library page, top to bottom. On the page itself, hold a tile and drag it to move it, or hold it and let go to give it a picture of your own.', `
      <div class="prow"><span class="k">Banner</span><div><label class="check"><input type="checkbox" id="cuLibHero" ${c.libHero ? 'checked' : ''}> Show the banner (how many songs you have)</label></div></div>
      <div class="cu-list">${libRows}</div>`)}
    ${grp('Playlist page', 'What\'s behind a playlist, and the colour of its glass buttons and song list. On a playlist, ⋮ › Background and glass changes them while you see it.', `
      <div class="prow"><span class="k">Background</span><div>${seg('plBg', PL_BGS, c.plBg)}
        <div class="hint">Blurred top: the playlist's cover, blurred, behind its name, fading into the page. Blurred page: behind the whole page, staying as you scroll. Colour fade: a colour from the cover, fading down. Plain: none.</div></div></div>
      <div class="prow"><span class="k">Glass</span><div>${plGlassSwatches('linear-gradient(135deg, #5b7bd5, #b15bd5 50%, #d5a15b)')}
        <div class="hint">Auto takes the colour of each playlist's cover. Clear and Dark are white and black glass.</div></div></div>`)}
    ${grp('Library', 'How albums show, and where the app opens.', `
      <div class="prow"><span class="k">Album covers</span><div>${seg('covers', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.covers)}</div></div>
      <div class="prow"><label for="cuStart">Start page</label><div class="ctl"><select id="cuStart">${[['home', 'Home'], ['library', 'Library'], ['albums', 'Albums'], ['artists', 'Artists'], ['tracks', 'Tracks'], ['plex', 'Plex']].map(([v, l]) => `<option value="${v}" ${c.start === v ? 'selected' : ''}>${l}</option>`).join('')}</select></div></div>`)}`;
  main.scrollTop = keep;

  const v = view();
  v.onclick = (e) => {
    const sw = e.target.closest('[data-accent]');
    if (sw) { setCustom((x) => { x.accent = sw.dataset.accent; }, `[data-accent="${sw.dataset.accent}"]`); return; }
    const pg = e.target.closest('[data-plglass]');
    if (pg) { setCustom((x) => { x.plGlass = pg.dataset.plglass; }, `[data-plglass="${pg.dataset.plglass}"]`); return; }
    const b = e.target.closest('[data-seg] [data-v]');
    if (b) {
      const key = b.parentElement.dataset.seg;
      const val = b.dataset.v;
      setCustom((x) => { if (key.startsWith('np:')) x.np.find((y) => y.id === key.slice(3)).at = val; else x[key] = val; }, `[data-seg="${key}"] [data-v="${val}"]`);
      return;
    }
    if (e.target.closest('#cuForgetCols')) {
      const before = new Map(NP_PICK);
      const undo = () => { NP_PICK.clear(); before.forEach((v, k) => NP_PICK.set(k, v)); npPickSave(); setCustom(() => {}); };
      NP_PICK.clear();
      npPickSave();
      setCustom(() => {});
      toast(`${before.size === 1 ? 'The album' : `All ${before.size.toLocaleString()} albums`} now ${before.size === 1 ? 'uses' : 'use'} the usual colour.`, 'ok', 8000, { label: 'Undo', run: undo });
      return;
    }
    const hse = e.target.closest('[data-hs-edit]');
    if (hse) { hsEdit(hse.dataset.hsEdit); return; }
    const fav = e.target.closest('[data-fav-pick]');
    if (fav) { favPick(fav.dataset.favPick); return; }
    if (e.target.closest('#cuBanImg')) { $('#cuBanImgIn').click(); return; }
    if (e.target.closest('#cuBanVid')) { $('#cuBanVidIn').click(); return; }
    if (e.target.closest('#cuBanDel')) {
      // Kept until the undo is gone, so it can come back.
      const name = BANNER.name;
      fetch(BANNER.url).then((r) => r.blob()).catch(() => null).then(async (blob) => {
        await bannerClear();
        setCustom(() => {}, '#cuBanImg');
        toast(`Banner removed${CUSTOM.banner ? ': Home shows the cover of the album you added last' : ''}.`, 'ok', 8000, blob && {
          label: 'Undo', run: async () => { if (await bannerSet(new File([blob], name, { type: blob.type }))) setCustom(() => {}); },
        });
      });
      return;
    }
    const mv = e.target.closest('[data-move]');
    if (mv && mv.getAttribute('aria-disabled') !== 'true') {
      const [list, id, dir] = mv.dataset.move.split(':');
      setCustom((x) => moveEntry(x[list], id, +dir, list === 'np' ? npShown : list === 'bar' ? barShown : list === 'lib' ? libShown : undefined), `[data-move="${mv.dataset.move}"]`);
    }
  };
  v.onchange = (e) => {
    const t = e.target;
    if (t.dataset.nav) setCustom((x) => { x.nav = x.nav.filter((n) => n !== t.dataset.nav); if (!t.checked) x.nav.push(t.dataset.nav); }, `[data-nav="${t.dataset.nav}"]`);
    else if (t.dataset.home) setCustom((x) => { x.home.find((s) => s.id === t.dataset.home).on = t.checked; }, `[data-home="${t.dataset.home}"]`);
    else if (t.id === 'cuStart') setCustom((x) => { x.start = t.value; }, '#cuStart');
    else if (t.id === 'cuTuck') setCustom((x) => { x.lyrTuck = t.checked; }, '#cuTuck');
    else if (t.id === 'cuTabs') setCustom((x) => { x.npTabs = t.checked; }, '#cuTabs');
    else if (t.dataset.barItem) setCustom((x) => { x.bar.find((s) => s.id === t.dataset.barItem).on = t.checked; }, `[data-bar-item="${t.dataset.barItem}"]`);
    else if (t.id === 'cuBarLabels') setCustom((x) => { x.barLabels = t.checked; }, '#cuBarLabels');
    else if (t.id === 'cuBanner') setCustom((x) => { x.banner = t.checked; }, '#cuBanner');
    else if (t.id === 'cuBanH') setCustom((x) => { x.bannerH = +t.value; }, '#cuBanH');
    else if (t.id === 'cuLibHero') setCustom((x) => { x.libHero = t.checked; }, '#cuLibHero');
    else if (t.dataset.libItem) setCustom((x) => { x.lib.find((s) => s.id === t.dataset.libItem).on = t.checked; }, `[data-lib-item="${t.dataset.libItem}"]`);
    else if (t.id === 'cuBanImgIn' || t.id === 'cuBanVidIn') {
      const file = t.files?.[0];
      if (!file) return;
      bannerSet(file).then((ok) => {
        if (!ok) return;
        setCustom((x) => { x.banner = true; }, '#cuBanner');
        toast(`${file.name} is Home's banner now.`, 'ok', 6000, { label: 'See it', run: () => go('home') });
      });
    }
    else if (t.id === 'cuAny') setCustom((x) => { x.accent = t.value.toLowerCase(); });
    else if (t.matches('[data-plglass-any]')) setCustom((x) => { x.plGlass = t.value.toLowerCase(); });
  };
  // The colour picker shows its colour while it's being dragged (and saves it when let go).
  $('#cuAny').oninput = (e) => { CUSTOM.accent = e.target.value.toLowerCase(); applyCustom(); };
  // The banner's height: its number follows the slider (saved when it's let go).
  if ($('#cuBanH')) $('#cuBanH').oninput = (e) => { $('#cuBanHv').textContent = `${e.target.value}%`; };
}

/* =====================================================================
   FRIENDS: sharing and listening together (core/src/together.rs)
   =====================================================================
   Friends are the people your Plex server is shared with (only its owner sees them). A song, album
   or playlist shared with one shows up in their Plex apps as a playlist ("From Sam: …").
   Listening together: the owner hosts. A playlist "Listening with Sam" in each listener's account
   carries what's playing in its description (TG.host writes it as the music changes, and every few
   seconds); a listener's Plex Hub, playing from the same server, reads it every two seconds and plays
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
  toast(`${names.length ? names.join(', ') : 'Your friends'} can listen along now: Plex Hub on their phone invites them.${missed ? ` ${plural(missed, 'friend')} couldn't be reached.` : ''}`, 'ok', 8000);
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
  const m = modal('Listen together', `<p class="muted small" style="margin-top:0">They get an invite in Plex Hub on their phone, and hear what you play as you play it.</p>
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
    live = card('Listen together', 'Your friends hear what you play, as you play it, in Plex Hub on their phone.', '<button class="btn primary" data-fr="start">Start</button>');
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
    <p class="muted small fr-foot">Friends are the people your Plex server is shared with. Share a song, album or playlist with one from its ⋮ or share button: it shows up in their Plex apps as a playlist "${esc(fromMe())}". To listen together they need Plex Hub on their phone, signed in to their own Plex account with your server picked.</p>`;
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
   Back on the left (on a phone too), and on the right Share (with a friend) and Play on (casting). */
function arTopActions(share = true) {
  return `${share ? `<button class="iconbtn tb-round" id="tbShare" title="Share with a friend" aria-label="Share with a friend">${ic('share')}</button>` : ''}<button class="iconbtn tb-round" id="tbCast" title="Play on…" aria-label="Play on another player">${ic('cast')}</button>`;
}
function bindArTop(onShare) {
  const c = $('#tbCast');
  if (c) c.onclick = castPanel;
  const s = $('#tbShare');
  if (s && onShare) s.onclick = onShare;
}

/* =====================================================================
   STARTUP
   ===================================================================== */
const VIEWS = {
  home: viewHome, albums: viewAlbums, artists: viewArtists, artist: viewArtist, album: viewAlbum, tracks: viewTracks,
  playlist: viewPlaylist, playlists: viewPlaylists, library: viewLibrary, browse: viewBrowse, device: viewDevice, import: viewImport, plex: viewPlex, cleanup: viewCleanup, settings: viewSettings,
  customize: viewCustomize, search: viewSearch, friends: viewFriends, stats: viewStats, recap: viewRecap, eq: viewEq, mix: viewMix,
};

async function init() {
  try {
    S.settings = await call('get_settings');
    S.profiles = await call('profiles');
  } catch { return; }
  $('#main').addEventListener('scroll', () => S.onScroll && S.onScroll(), { passive: true });
  restoreOutput();
  applyPlayback();
  if (EQ.on) eqApply();
  document.body.classList.toggle('stars-on', starsOn());
  // Last found from outside or through Plex's relay: back to the server's home address if it
  // answers now (checked alongside loading the library).
  HOME_AT = Date.now();
  const home = invoke('plex_prefer_best').catch(() => false);
  await Promise.all([loadAlbums(), loadDevices(), loadImportBadge(), loadPlaylists(), loadOffline()]);
  // Loading may have found the Plex server at a new address (its old one stopped answering).
  const was = S.settings?.plex?.server_url;
  S.settings = await call('get_settings').catch(() => S.settings);
  if (was && S.settings?.plex?.server_url && S.settings.plex.server_url !== was) toast(`Found your Plex server at a new address: ${S.settings.plex.server_url}`, 'ok', 5000);
  restorePlayer();
  home.then((moved) => { if (moved) plexFollow(); });
  renderDock();
  go(CUSTOM.start); // the start page picked on the Customize page (Home unless changed)
  // Android 17: ask once for the home network (the user can allow it later on the Plex page).
  if (S.settings?.plex?.token && S.settings.plex.connect !== 'remote' && lanState() === 'ask') {
    let shown = false;
    try { shown = localStorage.getItem('mh-lan-intro') === '1'; localStorage.setItem('mh-lan-intro', '1'); } catch { /* ignore */ }
    if (!shown) lanIntro();
  }
  if (starsOn()) loadRatings();
  const recent = recentAlbums(40).find((a) => a.has_art);
  if (recent) wantArt(recent.id).then(() => { if (!curTrack()) renderDock(); });
  // A library browsed in Plex opens with the album list from last time; this picks up what's new
  // in Plex since ("library-changed" below redraws when anything is).
  if (S.source === 'plex') invoke('scan_library').catch(() => {});
  // Favourites kept downloaded: checked once things have settled.
  setTimeout(autoDlTick, 8000);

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
    await loadAlbums();
    if (!curTrack()) renderDock();
    if ((S.route === 'albums' || S.route.startsWith('artist:') || S.route.startsWith('album:')) && !S.drawer) renderGrid();
    else if ((S.route === 'home' || S.route === 'artists') && !S.drawer && !S.modal) go(S.route, false);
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
