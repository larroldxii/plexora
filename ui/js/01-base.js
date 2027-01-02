'use strict';
/* Plexora UI — plain JS talking to the Rust backend through Tauri commands. */

const TAURI = window.__TAURI__;
// (a new playlist with no songs yet is kept here, not in Plex: draftCall, 10-playlists.js)
const invoke = (cmd, args = {}) => (cmd.startsWith('plex_playlists') || String(args.key).startsWith('new-') ? draftCall(cmd, args) : TAURI.core.invoke(cmd, args));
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
const KEYBOARD = { up: false };
function setSystemBars(b) {
  // The keyboard closed (Back, or its own button) with a text box still focused: let go of it, so
  // what stepped aside while typing (the player, the bottom bar) comes back.
  if (b && typeof b.keyboard === 'boolean') {
    if (KEYBOARD.up && !b.keyboard && document.activeElement?.matches?.('input, textarea')) document.activeElement.blur();
    KEYBOARD.up = b.keyboard;
  }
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
    { id: 'playlists', on: true }, { id: 'downloads', on: false }, { id: 'wishlist', on: false }, { id: 'friends', on: false }, { id: 'stats', on: false }, { id: 'nowplaying', on: false }, { id: 'plex', on: false }, { id: 'import', on: false },
    { id: 'cleanup', on: false }, { id: 'customize', on: false }, { id: 'settings', on: true }, { id: 'menu', on: false },
  ],
  barSize: 'm',
  barLabels: true,
  // The mini player (a phone, or with the bottom bar): its buttons, 'next' (play and next), 'both'
  // (previous, play and next), 'play' (play alone) or 'none'; and a tap on it, 'open' (the full-screen player) or 'play'
  // (play or pause; then holding it puts it away, and swiping it up opens the full-screen player).
  miniBtns: 'next',
  miniTap: 'open',
  miniCast: false, // a cast button on it too
  miniSleep: false, // and a sleep timer button
  // Pop-ups (menus, and Play on): their look, 'dark', 'clear' or 'black' glass or 'color' (glass in the
  // cover's colour); and, on a phone, their layout: 'list', 'song' (what it's about on top),
  // 'bubble' (small, in the middle of the screen), 'two' (columns), 'strip' (a row of icons) or
  // 'quick' (the three used most on top), which Guest DJ, Add to playlist and Play on can have
  // of their own ('same': the others'). Their size, corners, icons ('plain', 'color' or 'none'), what
  // happens to what's behind, and how they open ('auto': at once, or the bubble's own pop).
  popLook: 'dark',
  popLayout: 'list',
  popDj: 'same',
  popPl: 'same',
  popCast: 'same',
  popSize: 'm',
  popRound: 'round',
  popIcons: 'plain',
  popBehind: 'clear',
  popOpen: 'auto',
  // "Already in this playlist" (npAlreadyIn): 'plain' (a box), 'card' (the cover on top), 'sheet' (from the
  // bottom) or 'note' (a small notice); in 'clear' or 'black' glass, or the cover's colour.
  popDup: 'card',
  popDupLook: 'color',
  // Share's services: 'grid' (big icons, three across), or a list with 'glass' circles, white 'tiles'
  // or 'plain' icons.
  popShare: 'grid',
  // The bottom bar and the player above it: 'round' (pill-shaped) or 'soft' (rounded squares).
  barShape: 'round',
  // The library pages (Library, Albums, Artists, genres...): 'covers' (a grid) or 'list' (rows).
  libView: 'covers',
  // The Artists page as covers: 'grid' (round photos), 'records', 'shelf', 'glass' or 'posters' (AR_VIEWS), and
  // how big (%). The round ones can have so many columns, and rows on the screen at once (0: as they
  // fit), kept apart for a phone-sized window and a wider one (a Fold closed and open).
  arView: 'grid',
  arSize: 100,
  arCols: 0, arRows: 0,
  arColsWide: 0, arRowsWide: 0,
  // The Library page: its banner (how many songs) and its tiles, shown or not, in order (LIB_CATS).
  libHero: true,
  lib: ['artists', 'albums', 'tracks', 'recent', 'genres', 'playlists', 'compilations', 'years', 'moods', 'styles', 'downloaded', 'wishlist', 'duplicates'].map((id) => ({ id, on: true })),
  // The player bar's play button: 'round' (white circle) or 'plain' (an outline, like Next).
  playBtn: 'round',
  lyrTuck: true, // full-screen player: tuck the title and buttons away while lyrics play (npTuck)
  npTabs: true, // full-screen player: the tabs along the bottom (off: the player takes their room)
  covers: 'm', // album cover size: 's', 'm' or 'l'
  start: 'home', // the page shown at start
  // The full-screen player's buttons in order, each beside the controls ('row'), a tab along the
  // bottom ('tab'), between the times under the progress bar ('bar', the format), in the top right
  // corner ('top'), in the ⋮ menu ('menu') or hidden ('off'). See NP_ITEMS.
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
  home: ['quick', 'flow', 'heroes', 'mixes', 'favorites', 'pinned', 'live', 'recent', 'played', 'playlists', 'favArtists', 'newMusic', 'again', 'most', 'rated', 'rediscover', 'downloaded', 'shortcuts']
    .map((id) => ({ id, on: ['flow', 'heroes', 'mixes', 'favorites', 'pinned', 'live', 'recent', 'played', 'playlists', 'shortcuts'].includes(id) || (id === 'quick' && !IS_ANDROID) })),
  // The bars in the colours of the cover of the song playing (glassTint): 'off', 'player' (the player
  // bar only) or 'all' (the top bar, menu and bottom bar too).
  glassTint: 'off',
  // Home's banner (an image, GIF or video of your own; BANNER): shown, its height, and which part
  // of it shows when it's cropped.
  banner: false,
  bannerH: 40, // its height, as a share of the screen's (%): BANNER_H's range
  bannerPos: 50, // the part of it that shows, from its top (0) to its bottom (100)
  // A playlist's page (viewPlaylist): behind it, 'blur' (its cover blurred across the top, fading
  // into the page), 'wash' (blurred behind the whole page), 'fade' (a colour from the cover, fading
  // down) or 'plain'; and the colour of its glass buttons and song list: 'art' (from the cover),
  // 'clear', 'dark' or a #rrggbb colour.
  plBg: 'blur',
  plGlass: 'art',
  // A glass panel (in the plGlass colour) behind the song list of an album's, artist's and playlist's page.
  songsGlass: true,
  // The wide layout (Windows, in a wide window: deskOn): the menu and the panel of the song playing,
  // each on the 'left', the 'right' or hidden ('off'), and how wide they are; the player along the
  // 'bottom' or the 'top', and its bar: 'art' (as Navigation has the bars: glass, the cover's colours)
  // or 'black'; and the menu's entries in order (DESK_NAV): the pages after the playlists
  // are small buttons at its foot.
  desk: {
    on: true, side: 'left', panel: 'right', player: 'bottom', bar: 'art', sideW: 264, panelW: 360,
    nav: ['home', 'search', 'library', 'albums', 'artists', 'tracks', 'downloads', 'wishlist', 'playlists', 'devices', 'import', 'cleanup', 'friends', 'stats', 'plex', 'customize', 'settings'],
  },
  // Colours of your own for parts of the window (DESK_PARTS): part -> #rrggbb. What isn't here keeps
  // the background's own shades.
  colors: {},
};
const DESK_W = { side: [200, 420], panel: [280, 560] }; // how narrow and wide the menu and panel go
const DESK_PARTS = ['bg', 'side', 'panel', 'dock', 'bar', 'card', 'text']; // (bar: the bottom bar)
const CUSTOM_CHOICES = { popLook: ['dark', 'clear', 'black', 'color'], popLayout: ['list', 'quick', 'two', 'song', 'bubble', 'strip'], popDj: ['same', 'list', 'quick', 'two', 'song', 'bubble', 'strip'], popPl: ['same', 'list', 'quick', 'two', 'song', 'bubble', 'strip'], popCast: ['same', 'list', 'quick', 'two', 'song', 'bubble', 'strip'],
  popSize: ['s', 'm', 'l'], popRound: ['soft', 'round', 'extra'], popIcons: ['plain', 'color', 'none'], popBehind: ['clear', 'dim', 'blur'], popOpen: ['auto', 'slide', 'pop', 'fade', 'unfold'], popDup: ['plain', 'card', 'sheet', 'note'], popDupLook: ['clear', 'black', 'color'], popShare: ['grid', 'glass', 'tiles', 'plain'], base: ['dark', 'black', 'dim', 'tint'], npColor: ['cover', 'accent', 'plain', 'black'], glass: ['off', 'black', 'clear'], navStyle: ['side', 'bar'], miniBtns: ['next', 'both', 'play', 'none'], miniTap: ['open', 'play'], barSize: ['s', 'm', 'l'], barShape: ['round', 'soft'], libView: ['covers', 'list'], arView: ['grid', 'records', 'shelf', 'glass', 'posters'], playBtn: ['round', 'plain'], covers: ['s', 'm', 'l'], start: ['home', 'library', 'albums', 'artists', 'tracks', 'plex'], glassTint: ['off', 'player', 'all'], plBg: ['blur', 'wash', 'fade', 'plain'] };
const AR_SIZE = { min: 50, max: 200 }; // the Artists page's size slider (%)
const AR_MAX = { arCols: 8, arRows: 6, arColsWide: 12, arRowsWide: 6 };
const BANNER_H = { min: 5, max: 90 }; // the banner's height slider, in % of the screen's height
function savedCustom() {
  try { return JSON.parse(localStorage.getItem('mh-custom') || '{}') || {}; } catch { return {}; }
}
// Settings as saved (here, or in a saved look), with anything missing or odd as it comes.
function loadCustom(saved = savedCustom()) {
  const d = structuredClone(CUSTOM_DEFAULTS);
  const c = { ...d };
  if (/^#[0-9a-f]{6}$/i.test(saved.accent || '')) c.accent = saved.accent.toLowerCase();
  for (const [k, ok] of Object.entries(CUSTOM_CHOICES)) if (ok.includes(saved[k])) c[k] = saved[k];
  if (typeof saved.lyrTuck === 'boolean') c.lyrTuck = saved.lyrTuck;
  if (typeof saved.npTabs === 'boolean') c.npTabs = saved.npTabs;
  if (typeof saved.barLabels === 'boolean') c.barLabels = saved.barLabels;
  if (typeof saved.miniCast === 'boolean') c.miniCast = saved.miniCast;
  if (typeof saved.miniSleep === 'boolean') c.miniSleep = saved.miniSleep;
  if (saved.glassTint === true) c.glassTint = 'all'; // (0.3.45 had it on or off, for every bar)
  if (typeof saved.banner === 'boolean') c.banner = saved.banner;
  if (Number.isFinite(saved.bannerH)) c.bannerH = Math.round(Math.min(BANNER_H.max, Math.max(BANNER_H.min, saved.bannerH)));
  else if (saved.bannerSize) c.bannerH = { s: 30, m: 40, l: 56 }[saved.bannerSize] || 40; // (0.3.47 and before: three sizes)
  if (Number.isFinite(saved.bannerPos)) c.bannerPos = Math.round(Math.min(100, Math.max(0, saved.bannerPos)));
  else c.bannerPos = { top: 0, center: 50, bottom: 100 }[saved.bannerPos] ?? 50; // (0.4.59 and before: three places)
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
  c.np = merge(saved.np, d.np, (x) => ['row', 'tab', 'bar', 'top', 'menu', 'off'].includes(x.at));
  c.home = merge(saved.home, d.home, (x) => typeof x.on === 'boolean').map(homeLookClean);
  // Quick picks (new with the wide layout) starts at the top of a Home set up before it.
  if (Array.isArray(saved.home) && !saved.home.some((x) => x?.id === 'quick')) c.home.sort((a, b) => (b.id === 'quick') - (a.id === 'quick'));
  c.bar = merge(saved.bar, d.bar, (x) => typeof x.on === 'boolean');
  // Downloads (new in 0.3.56) and Friends (0.3.58) start on the bar for a bar set up before them.
  for (const id of ['downloads', 'friends']) if (Array.isArray(saved.bar) && !saved.bar.some((x) => x?.id === id)) c.bar.find((x) => x.id === id).on = true;
  c.lib = merge(saved.lib, d.lib, (x) => typeof x.on === 'boolean');
  if (typeof saved.libHero === 'boolean') c.libHero = saved.libHero;
  if (Number.isFinite(saved.arSize)) c.arSize = Math.round(Math.min(AR_SIZE.max, Math.max(AR_SIZE.min, saved.arSize)));
  for (const [k, max] of Object.entries(AR_MAX)) if (Number.isInteger(saved[k])) c[k] = Math.min(max, Math.max(0, saved[k]));
  if (typeof saved.songsGlass === 'boolean') c.songsGlass = saved.songsGlass;
  if (['art', 'clear', 'dark'].includes(saved.plGlass) || /^#[0-9a-f]{6}$/i.test(saved.plGlass || '')) c.plGlass = saved.plGlass.toLowerCase();
  c.nav = Array.isArray(saved.nav) ? saved.nav.filter((x) => typeof x === 'string') : [];
  const k = saved.desk && typeof saved.desk === 'object' ? saved.desk : {};
  if (typeof k.on === 'boolean') c.desk.on = k.on;
  for (const p of ['side', 'panel']) {
    if (['left', 'right', 'off'].includes(k[p])) c.desk[p] = k[p];
    if (Number.isFinite(k[`${p}W`])) c.desk[`${p}W`] = Math.round(Math.min(DESK_W[p][1], Math.max(DESK_W[p][0], k[`${p}W`])));
  }
  if (['bottom', 'top'].includes(k.player)) c.desk.player = k.player;
  if (['art', 'black'].includes(k.bar)) c.desk.bar = k.bar;
  c.desk.nav = merge((Array.isArray(k.nav) ? k.nav : []).map((id) => ({ id })), d.desk.nav.map((id) => ({ id })), () => true).map((x) => x.id);
  c.colors = {};
  for (const p of DESK_PARTS) if (/^#[0-9a-f]{6}$/i.test(saved.colors?.[p] || '')) c.colors[p] = saved.colors[p].toLowerCase();
  return c;
}
// A Home section's saved layout, with anything that isn't a layout left out (so the usual one shows).
function homeLookClean(x) {
  // A Size (all but Cover Flow had one) is a Height and a Width now: its cards stay as they were.
  // (The big cards in a grid are as wide as their column: only their height.)
  if (x.id !== 'flow' && Number.isFinite(x.size)) {
    const by = (v, min, max) => Math.max(min, Math.min(max, x.size * (v || 1)));
    x = { ...x, size: undefined, tall: by(x.tall, 0.4, 2), wide: x.id === 'heroes' && x.look !== 'row' ? x.wide : by(x.wide, 0.6, 2.2) };
  }
  const o = { id: x.id, on: x.on };
  if (['row', 'grid'].includes(x.look)) o.look = x.look;
  if (['cover', 'list'].includes(x.card)) o.card = x.card;
  if (Number.isInteger(x.rows) && x.rows >= 1 && x.rows <= 6) o.rows = x.rows;
  if (Number.isInteger(x.cols) && x.cols >= 0 && x.cols <= 6) o.cols = x.cols;
  if (Number.isFinite(x.size) && x.size >= 0.3 && x.size <= 2 && Math.abs(x.size - 1) > 0.001) o.size = Math.round(x.size * 100) / 100;
  if (Number.isFinite(x.wide) && x.wide >= 0.5 && x.wide <= 2.5 && Math.abs(x.wide - 1) > 0.001) o.wide = Math.round(x.wide * 100) / 100;
  if (Number.isFinite(x.tall) && x.tall >= 0.3 && x.tall <= 3.5 && Math.abs(x.tall - 1) > 0.001) o.tall = Math.round(x.tall * 100) / 100; // (its cards' height alone)
  if (['spot', 'deck', 'curve', 'ferris', 'window', 'fold', 'wave', 'focus', 'rise', 'elastic', 'zip', 'vinyl'].includes(x.move)) o.move = x.move; // (a row's scroll style)
  if ([2, 3, 4].includes(x.span)) o.span = x.span;
  if (['pl', 'ar', 'al'].includes(x.src)) o.src = x.src; // (Cover Flow: what it shows)
  if (['fav', 'all'].includes(x.pick)) o.pick = x.pick; // (… favourites or all of them)
  if (['on', 'off'].includes(x.head)) o.head = x.head; // (… its heading row: shown, or hidden and its menu opened by holding it)
  if (['on', 'top', 'off'].includes(x.cap)) o.cap = x.cap;
  if (['on', 'off'].includes(x.sub)) o.sub = x.sub;
  if (['clear', 'black', 'color'].includes(x.glass)) o.glass = x.glass; // (… the glass of a flipped cover's card)
  if (['open', 'menu', 'play'].includes(x.tap)) o.tap = x.tap; // (… and what a tap on its middle cover does) // (… and the line under the name: songs, albums, artist) // (… and where the name shows: under it, as the section's title, or not at all) // (the wide layout: sixths of the page; 3 is half)
  if (typeof x.title === 'string' && x.title.trim()) o.title = x.title.trim().slice(0, 60);
  return o;
}
let CUSTOM = loadCustom();
function saveCustom() {
  try { localStorage.setItem('mh-custom', JSON.stringify(CUSTOM)); } catch { /* kept for this session */ }
  setupPush();
}
// [hue 0..360, saturation 0..100, lightness 0..100] of a #rrggbb colour.
// (Here rather than with the visualizers that also use it: the colours are set as the page loads,
// before the later files are read.)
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
function hexHsl(hex) {
  const n = parseInt(hex.slice(1), 16);
  const [h, s, l] = rgbToHsl((n >> 16) & 255, (n >> 8) & 255, n & 255);
  return [Math.round(h), Math.round(s * 100), Math.round(l * 100)];
}
/* ---------- colours of your own ----------
   Each picked colour brings its own shades: the cards, lines and words on it are steps from it
   towards white or black, whichever reads on it. */
const hexRgb = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
function mixHex(a, b, k) {
  const x = hexRgb(a), y = hexRgb(b);
  return `#${x.map((v, i) => Math.round(v + (y[i] - v) * k).toString(16).padStart(2, '0')).join('')}`;
}
// How well one colour reads on another (WCAG contrast, 1 to 21).
function hexContrast(a, b) {
  const lum = (hex) => { const [r, g, bl] = hexRgb(hex).map((v) => { v /= 255; return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }); return 0.2126 * r + 0.7152 * g + 0.0722 * bl; };
  const x = lum(a), y = lum(b);
  return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
}
const readsOn = (hex) => (hexContrast('#f5f5f7', hex) >= hexContrast('#0b0b0c', hex) ? '#f5f5f7' : '#0b0b0c');
const TEXT_MIN = 2.6; // words of your own colour that read worse than this on a colour take white or black there
function shadesOn(bg, wantText, card) {
  const text = wantText && hexContrast(wantText, bg) >= TEXT_MIN ? wantText : readsOn(bg);
  const surface = card || mixHex(bg, text, 0.045);
  return {
    '--text': text, '--text-2': mixHex(text, bg, 0.34), '--text-3': mixHex(text, bg, 0.55), '--text-hi': text === '#f5f5f7' ? '#ffffff' : text, '--on-text': readsOn(text),
    '--surface': surface, '--surface-2': mixHex(surface, text, 0.04), '--btn-hover': mixHex(surface, text, 0.12),
    '--hover': mixHex(bg, text, 0.06), '--active': mixHex(bg, text, 0.11), '--line': mixHex(bg, text, 0.1), '--line-2': mixHex(bg, text, 0.17), '--track': mixHex(bg, text, 0.15),
  };
}
// Any CSS colour as #rrggbb.
function cssHex(c) {
  if (/^#[0-9a-f]{6}$/i.test(c)) return c.toLowerCase();
  const g = document.createElement('canvas').getContext('2d');
  g.fillStyle = c;
  return /^#[0-9a-f]{6}$/i.test(g.fillStyle) ? g.fillStyle : '#0b0b0c';
}
const SHADE_KEYS = Object.keys(shadesOn('#000000'));
// The wide layout: on Windows, in a wide enough window, unless it's turned off.
const DESK_MQ = matchMedia('(min-width: 1200px)');
const deskOn = () => !IS_ANDROID && CUSTOM.desk.on && DESK_MQ.matches;
// The panel of the song playing gives way when it would leave the page too little room.
const deskPanelFits = () => innerWidth - (CUSTOM.desk.side === 'off' ? 0 : CUSTOM.desk.sideW) - CUSTOM.desk.panelW >= 760;
const deskPanelOn = () => deskOn() && CUSTOM.desk.panel !== 'off' && deskPanelFits();
// Where everything goes in the wide layout, as classes and the columns for the CSS (.desk).
function deskFrame() {
  const r = document.documentElement;
  const d = CUSTOM.desk;
  const on = deskOn();
  const panel = deskPanelOn();
  const put = (c, v) => r.classList.toggle(c, v);
  put('desk', on);
  put('dk-side', on && d.side !== 'off');
  put('dk-side-r', on && d.side === 'right');
  put('dk-panel', panel);
  put('dk-panel-l', panel && d.panel === 'left');
  put('dk-top', on && d.player === 'top');
  put('nav-bar', CUSTOM.navStyle === 'bar' && !on);
  // Left to right; the menu outermost when the panel is on its side.
  const cols = [d.side === 'left' && 'side', panel && d.panel === 'left' && 'panel', 'main', panel && d.panel === 'right' && 'panel', d.side === 'right' && 'side'].filter(Boolean);
  const w = { side: `${d.sideW}px`, main: 'minmax(0, 1fr)', panel: `${d.panelW}px` };
  r.style.setProperty('--dk-cols', cols.map((c) => w[c]).join(' '));
  for (const c of ['side', 'main', 'panel']) r.style.setProperty(`--dk-c-${c}`, String(Math.max(1, cols.indexOf(c) + 1)));
}
// The colours of your own on the window's parts, over the background's shades (`v`, from applyCustom).
function applyColors(bgNow) {
  const r = document.documentElement;
  const black = deskOn() && CUSTOM.desk.bar === 'black'; // the wide layout's player bar
  const own = { ...CUSTOM.colors, ...(black ? { dock: '#000000' } : {}) };
  // Cover's colour on (Customize › Colours): the cover's colour, not a colour of your own, on the bars
  // it covers (the wide layout's player bar has its own choice, in Edit layout).
  if (!deskOn() && CUSTOM.glassTint !== 'off') {
    delete own.dock;
    if (CUSTOM.glassTint === 'all') { delete own.side; delete own.bar; }
  }
  r.classList.toggle('dk-black', black);
  const put = (el, vars) => { for (const k of SHADE_KEYS) { if (vars) el.style.setProperty(k, vars[k]); else el.style.removeProperty(k); } };
  const bg = own.bg || bgNow;
  if (own.bg || own.card || own.text) {
    const sh = shadesOn(bg, own.text, own.card);
    put(r, sh);
    if (own.bg) {
      const set = (k, c) => r.style.setProperty(k, c);
      set('--bg', bg);
      set('--side', bg);
      set('--dock', mixHex(bg, sh['--text'], 0.01));
      set('--panel', mixHex(bg, sh['--text'], 0.025));
    }
    if (own.bg || own.card) {
      const up = own.card || mixHex(bg, sh['--text'], 0.05);
      r.style.setProperty('--modal', up);
      r.style.setProperty('--menu', `${mixHex(up, sh['--text'], 0.03)}f7`);
    }
  } else for (const k of ['--text', '--text-2', '--text-3', '--text-hi', '--on-text', '--track']) r.style.removeProperty(k);
  // The menu, the panel, the player bar and the bottom bar, each with the words and buttons that suit its colour.
  for (const [part, el, name] of [['side', '.side', '--side'], ['panel', '#now', '--now'], ['dock', '#dock', '--dock'], ['bar', '#navbar', '--navbar']].map(([p, sel, n]) => [p, document.querySelector(sel), n])) {
    put(el, own[part] ? shadesOn(own[part], own.text, own.card) : null);
    if (own[part]) el.style.setProperty(name, own[part]); else el.style.removeProperty(name);
    r.classList.toggle(`own-${part}`, !!own[part]);
  }
  r.classList.toggle('own-bg', !!own.bg);
  r.classList.toggle('light', readsOn(bg) !== '#f5f5f7');
  statusIcons();
}
/* Android's status bar and navigation bar: their clock, icons and gesture line dark over a light
   page, light over a dark one. What's under them: the full-screen player and the pages coloured by a
   cover are dark; the menu when it's open has its own colour; otherwise the background. */
const ICONS_AT = { dark: false, queued: false };
function statusIcons() {
  if (!window.PlexHubLook || ICONS_AT.queued) return;
  ICONS_AT.queued = true;
  requestAnimationFrame(() => {
    ICONS_AT.queued = false;
    const b = document.body;
    const own = CUSTOM.colors;
    const bg = own.bg || cssHex(getComputedStyle(document.documentElement).getPropertyValue('--bg').trim());
    const under = document.getElementById('np') || b.classList.contains('ar-on') ? '#000000' : b.classList.contains('nav-open') ? own.side || bg : bg;
    const dark = readsOn(under) !== '#f5f5f7';
    if (dark === ICONS_AT.dark) return;
    ICONS_AT.dark = dark;
    try { window.PlexHubLook.icons(dark); } catch { /* an older app */ }
  });
}
// Pages, the menu and the full-screen player coming and going.
if (window.PlexHubLook) new MutationObserver(statusIcons).observe(document.body, { attributes: true, attributeFilter: ['class'], childList: true });
// The background's shades, as set (`c.base`) and in the accent's colour when it's Tinted:
function baseShades(c) {
  const [h, s] = hexHsl(c.accent);
  // bg, side, surface, surface-2, hover, active, line, line-2, dock, panel, modal, menu, btn-hover
  const shades = {
    dark: ['#0b0b0c', '#0b0b0c', '#141416', '#1c1c1f', '#18181a', '#242427', '#222225', '#323236', '#0d0d0e', '#111113', '#161618', '#1c1c1ef5', '#2a2a2e'],
    black: ['#000000', '#000000', '#0f0f11', '#18181b', '#121214', '#1f1f22', '#1b1b1e', '#2b2b2f', '#040405', '#09090a', '#111113', '#151517f5', '#232327'],
    dim: ['#1a1a1d', '#161619', '#242428', '#2d2d32', '#27272b', '#34343a', '#303035', '#404046', '#1d1d20', '#202024', '#26262a', '#2a2a2ff5', '#38383e'],
  };
  const ts = Math.min(s, 28);
  const tint = (L, sat = ts, a = '') => `hsl(${h} ${sat}% ${L}%${a})`;
  return shades[c.base] || [tint(6), tint(6), tint(10), tint(14, ts * 0.85), tint(9), tint(17, ts * 0.8), tint(15, ts * 0.7), tint(22, ts * 0.6), tint(7), tint(8), tint(10), tint(13, ts, ' / .96'), tint(19, ts * 0.8)];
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
  set('--on-blue', hexContrast('#ffffff', CUSTOM.accent) >= TEXT_MIN ? '#ffffff' : '#0b0b0c'); // words on it
  const v = baseShades(CUSTOM);
  ['--bg', '--side', '--surface', '--surface-2', '--hover', '--active', '--line', '--line-2', '--dock', '--panel', '--modal', '--menu', '--btn-hover'].forEach((k, i) => set(k, v[i]));
  applyColors(cssHex(v[0]));
  r.classList.remove('cov-s', 'cov-l');
  if (CUSTOM.covers !== 'm') r.classList.add(`cov-${CUSTOM.covers}`);
  r.classList.remove('glass', 'glass-black', 'glass-clear');
  if (CUSTOM.glass !== 'off') r.classList.add('glass', `glass-${CUSTOM.glass}`);
  deskFrame();
  r.classList.toggle('songs-glass', CUSTOM.songsGlass);
  r.classList.toggle('lib-list', CUSTOM.libView === 'list');
  r.classList.toggle('play-plain', CUSTOM.playBtn === 'plain');
  r.classList.toggle('bars-soft', CUSTOM.barShape === 'soft');
  r.classList.toggle('mini-prev', CUSTOM.miniBtns === 'both');
  r.classList.toggle('mini-nobtns', CUSTOM.miniBtns === 'none');
  r.classList.toggle('mini-playonly', CUSTOM.miniBtns === 'play');
  r.classList.toggle('mini-cast', CUSTOM.miniCast);
  r.classList.toggle('mini-sleep', CUSTOM.miniSleep);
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
// What's downloaded to play offline (core/src/offline.rs): files: song key -> its saved file (the
// player plays that instead of streaming); all: what's kept, by its key (a playlist's own,
// "album:<id>" or "song:<key>"), and the playlists of it; busy: the one downloading now; progress:
// how far it is ({ key, done, total }); queue: the ones waiting for it ([{ p, quality }]); drained:
// the last of those is the one downloading.
const OFF = { files: new Map(), all: [], playlists: [], size: 0, busy: '', progress: null, queue: [], drained: false };

/* ---------- the Plex sign-in, kept out of the page's storage ----------
   Song and picture links carry it. What the page keeps (queue, history, mixes...) holds a stand-in
   instead, and reading it back puts today's sign-in in (core/src/lib.rs hide_tokens does the same
   for offline.json). Lists read before the settings are known get theirs from unmarkLinks. */
function linkTokens() {
  const p = S.settings?.plex || {};
  return [[p.server_token, '{plex-server-token}'], [p.token, '{plex-token}']].filter(([t]) => t && t.length >= 8);
}
{
  const set = Storage.prototype.setItem, get = Storage.prototype.getItem;
  Storage.prototype.setItem = function (k, v) {
    let s = String(v);
    for (const [t, m] of linkTokens()) s = s.split(t).join(m);
    return set.call(this, k, s);
  };
  Storage.prototype.getItem = function (k) {
    let s = get.call(this, k);
    if (s != null) for (const [t, m] of linkTokens()) s = s.split(m).join(t);
    return s;
  };
}
/** `v` with the stand-ins in its strings replaced by the sign-in (changed in place). */
function unmarkLinks(v) {
  const toks = linkTokens();
  if (!toks.length || !v || typeof v !== 'object') return v;
  const fix = (s) => { for (const [t, m] of toks) s = s.split(m).join(t); return s; };
  for (const k of Object.keys(v)) {
    if (typeof v[k] === 'string') { if (v[k].includes('{plex-')) v[k] = fix(v[k]); } else unmarkLinks(v[k]);
  }
  return v;
}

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
/* ---------- what's typed in a search box ----------
   Each of its words is looked for, in any order. Accents, capitals and punctuation don't matter
   ("beyonce", "acdc"). As on Android (android/core/…/Search.kt). */
const LETTERS = { ø: 'o', æ: 'ae', œ: 'oe', ß: 'ss', ł: 'l', đ: 'd', ð: 'd', þ: 'th', ı: 'i' }; // (not another letter with an accent on it)
// A name's words, small, without accents and signs: "Don't" is "dont" and "A$AP" is "asap".
function plainWords(s) {
  s = String(s || '');
  if (/[^\x00-\x7f]/.test(s)) s = s.normalize('NFD').replace(/\p{Mn}+/gu, '').toLowerCase().replace(/[øæœßłđðþı]/g, (c) => LETTERS[c]);
  return s.toLowerCase().replace(/['’‘`]/g, '')
    .replace(/(?<=[\p{L}\p{N}])[$!](?=[\p{L}\p{N}])/gu, (c) => (c === '$' ? 's' : 'i'))
    .replace(/&/g, ' and ').replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
}
// Whether `w` is two or more whole words of `text` written as one: "acdc" for "ac dc".
function joinedIn(w, text) {
  if (w.length < 3) return false;
  for (let from = 0; from >= 0 && from < text.length; from = text.indexOf(' ', from) + 1 || -1) {
    let at = from, n = 0;
    for (; at < text.length && n < w.length; at++) { if (text[at] === w[n]) n++; else if (text[at] !== ' ') break; }
    if (n === w.length && (at === text.length || text[at] === ' ')) return true;
  }
  return false;
}
// How many letters are wrong, missing, too many or swapped in `w`, as the start of `t`.
function offBy(w, t) {
  let older = [], old = Array.from({ length: t.length + 1 }, (_, i) => i);
  for (let i = 1; i <= w.length; i++) {
    const now = [i];
    for (let j = 1; j <= t.length; j++) {
      now[j] = Math.min(old[j] + 1, now[j - 1] + 1, old[j - 1] + (w[i - 1] === t[j - 1] ? 0 : 1));
      if (i > 1 && j > 1 && w[i - 1] === t[j - 2] && w[i - 2] === t[j - 1]) now[j] = Math.min(now[j], older[j - 2] + 1);
    }
    older = old;
    old = now;
  }
  return Math.min(...old);
}
// Looks for what's typed in names. With `typos`, a word may be a letter or two off.
//   finds(name)  whether all of it is in there (several names in one: a song's title, artist and album)
//   rank(name)   best first: 0 the very name, 1 starts with it, 2 has words that do, 3 has it all, 4 any other
function finder(typed, typos = false) {
  const raw = String(typed || '').trim().toLowerCase();
  const plain = plainWords(typed);
  const words = [...new Set(plain.split(' ').filter(Boolean))];
  const seen = words.map(() => new Map()); // (names share most of their words)
  const near = (w, i, t) => {
    let ok = seen[i].get(t);
    if (ok === undefined) seen[i].set(t, ok = t.length >= 3 && offBy(w, t) <= (w.length >= 8 ? 2 : 1));
    return ok;
  };
  const finds = (name) => {
    if (!words.length) return String(name || '').toLowerCase().includes(raw); // (nothing typed, or only signs: "!!!")
    const text = plainWords(name);
    return words.every((w, i) => text.includes(w) || joinedIn(w, text) || (typos && w.length >= 4 && text.split(' ').some((t) => near(w, i, t))));
  };
  const rank = (name) => {
    const text = plainWords(name) || String(name || '').trim().toLowerCase();
    const want = plain || raw;
    return text === want ? 0 : text.startsWith(want) ? 1 : !finds(name) ? 4 : words.every((w) => ` ${text}`.includes(` ${w}`)) ? 2 : 3;
  };
  return { typos, finds, rank };
}
// Finds as typed when that finds anything (as `any` tells), or else with typos.
const bestFinder = (typed, any) => { const f = finder(typed); return any(f) ? f : finder(typed, true); };
// Those with it in their name, in the order they're in: nearly so, when none has it as it's typed.
function matching(list, typed, name) {
  if (!String(typed || '').trim()) return list;
  const f = finder(typed);
  const exact = list.filter((x) => f.finds(name(x)));
  if (exact.length) return exact;
  const g = finder(typed, true);
  return list.filter((x) => g.finds(name(x)));
}
const songNames = (t) => `${t.title} ${t.artist} ${t.album}`;
// The one for the Search page and the list beside it: typos only when nothing at all has it as it's typed (once the songs are there to tell).
const searchFinder = () => bestFinder(S.q, (f) => !S.tracks || S.tracks.some((t) => f.finds(songNames(t)))
  || S.albums.some((a) => f.finds(`${a.album} ${a.artist}`)) || (S.plexPlaylists || []).some((p) => f.finds(p.title)));
function debounce(fn, ms) {
  let t;
  return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); };
}
// action: optional { label, run } shown as a button in the toast (e.g. Undo).
/* ---------- the log (Settings → Diagnostics, core/src/log.rs) ----------
   Errors in the page's own code, and errors it shows that didn't come from a command (the app logs
   those itself). */
function logPage(text) {
  try { invoke('log_page', { text: String(text) }).catch(() => {}); } catch { /* no app to tell */ }
}
window.addEventListener('error', (e) => logPage(`${e.message} (${String(e.filename || '').split('/').pop()}:${e.lineno})`));
window.addEventListener('unhandledrejection', (e) => logPage(`Unhandled: ${e.reason?.stack || e.reason?.message || e.reason}`));

/* `logged`: the error is in the log already (a command's, logged by the app). An error with nothing
   else to offer has Copy diagnostics, as in Settings (this error is in them: they have the log). */
function toast(msg, kind = 'info', ms = 4500, action = null, logged = false) {
  msg = String(msg).replace(/(X-Plex-Token=)[^&\s"')]+/g, '$1[sign-in]'); // (never a sign-in on the screen)
  if (kind === 'error') {
    if (!logged) logPage(`Shown: ${msg}`);
    if (!action) { action = { label: 'Copy diagnostics', run: copyDiagnostics }; ms = Math.max(ms, 9000); }
    const others = $$('.toast.error', $('#toasts')); // (a run of them, say songs that won't play: the last three)
    if (others.length >= 3) others[0].remove();
  }
  const el = document.createElement('div');
  el.className = `toast ${kind}`;
  el.textContent = msg;
  el.said = msg;
  $$('.toast', $('#toasts')).forEach((t) => { if (t.said === msg) t.remove(); }); // (the same again: once is enough)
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
    if (!opts.quiet) toast(String(e), 'error', 9000, null, true);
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
  link: '<path d="M10 14a4.5 4.5 0 0 0 6.4 0l3-3a4.5 4.5 0 0 0-6.4-6.4l-1.2 1.2"/><path d="M14 10a4.5 4.5 0 0 0-6.4 0l-3 3a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2"/>',
  image: '<rect x="3" y="4" width="18" height="16" rx="2"/><circle cx="9" cy="10" r="2"/><path d="m21 16-5-5-9 9"/>',
  video: '<rect x="2.5" y="6" width="13" height="12" rx="2"/><path d="m15.5 10.5 6-3.5v10l-6-3.5z"/>',
  pulse: '<path d="M3 12h4l2.5-7 5 14 2.5-7h4"/>',
  trash: '<path d="M4 7h16M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13"/>',
  eject: '<path d="M5 15h14L12 6z"/><path d="M5 19h14"/>',
  sync: '<path d="M4 12a8 8 0 0 1 14-5.3L20 9M20 4v5h-5"/><path d="M20 12a8 8 0 0 1-14 5.3L4 15M4 20v-5h5"/>',
  menu: '<path d="M4 7h16M4 12h16M4 17h16"/>',
  stop: '<rect x="7" y="7" width="10" height="10" rx="1.5"/>',
  bell: '<path d="M6 16.500V11a6 6 0 0 1 12 0v5.500l1.500 1.500h-15zM10 20.500a2.200 2.200 0 0 0 4 0"/>',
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
  bookmark: '<path d="M6.5 4h11v16.5L12 16.3l-5.5 4.2z"/>',
  chart: '<path d="M5 20v-8M10 20V5M15 20v-6M20 20V9"/>',
  sparkle: '<path d="M12 3.5l1.9 5.6 5.6 1.9-5.6 1.9-1.9 5.6-1.9-5.6-5.6-1.9 5.6-1.9z"/><path d="M19 15.5l.7 2 2 .7-2 .7-.7 2-.7-2-2-.7 2-.7z"/>',
  eq: '<path d="M4 7h9M17 7h3M4 12h3M11 12h9M4 17h11M19 17h1"/><circle cx="15" cy="7" r="2"/><circle cx="9" cy="12" r="2"/><circle cx="17" cy="17" r="2"/>',
  wifi: '<path d="M2.5 9a14 14 0 0 1 19 0M5.5 12.5a9.5 9.5 0 0 1 13 0M8.6 15.9a5 5 0 0 1 6.8 0"/><path d="M12 19.5h.01" stroke-width="2.6"/>',
  right: '<path d="m9 5 7 7-7 7"/>',
  levels: '<path d="M5 20v-6M10 20V6M15 20v-9M20 20V9"/>',
  dj: '<path d="M4 15v-3a8 8 0 0 1 16 0v3"/><rect x="3" y="14" width="4.5" height="7" rx="1.5"/><rect x="16.5" y="14" width="4.5" height="7" rx="1.5"/>',
  mix: '<path d="M3 7c5 0 5.5 10 9 10s4-10 9-10"/><path d="M3 17c5 0 5.5-10 9-10s4 10 9 10"/>',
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
  mini: '<rect x="3" y="4.5" width="18" height="15" rx="2.5"/><rect x="11.5" y="11.5" width="6.5" height="5" rx="1" fill="currentColor"/>',
  expand: '<path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>',
  collapse: '<path d="M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5"/>',
  viz: '<path d="M4 20v-5M8 20V9M12 20V4M16 20v-8M20 20v-3"/>',
  lyrics: '<path d="M5.5 4h13A1.5 1.5 0 0 1 20 5.5v9a1.5 1.5 0 0 1-1.5 1.5H10l-4.5 4v-4A1.5 1.5 0 0 1 4 14.5v-9A1.5 1.5 0 0 1 5.5 4z"/><path d="M8 8.5h8M8 12h5"/>',
  playlistAdd: '<path d="M4 6h12M4 11h12M4 16h7"/><path d="M18 13v8M14 17h8"/>',
  related: '<circle cx="9" cy="12" r="5.5"/><circle cx="15" cy="12" r="5.5"/>',
  history: '<path d="M3.5 12a8.5 8.5 0 1 0 2.5-6L3.5 8.5"/><path d="M3.5 4v4.5H8"/><path d="M12 7.5V12l3 2"/>',
  palette: '<path d="M12 3a9 9 0 1 0 0 18c1.2 0 2-.9 2-2 0-.5-.2-1-.5-1.3-.3-.4-.5-.8-.5-1.3 0-1.1.9-1.9 2-1.9h2a4 4 0 0 0 4-4C21 6.5 17 3 12 3z"/><circle cx="7.5" cy="11.5" r="1.2"/><circle cx="10" cy="7.5" r="1.2"/><circle cx="14.5" cy="7.5" r="1.2"/>',
  copy: '<rect x="9" y="9" width="11" height="12" rx="2"/><path d="M15 9V5a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h3"/>',
  share: '<path d="M12 15V3m0 0L7 8m5-5 5 5"/><path d="M5 14v5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5"/>',
  users: '<circle cx="9" cy="8" r="3.5"/><path d="M2.5 20a6.5 6.5 0 0 1 13 0"/><path d="M15.5 4.7a3.5 3.5 0 0 1 0 6.6M17.5 14.2A6.5 6.5 0 0 1 21.5 20"/>',
  layout: '<rect x="3" y="4" width="18" height="16" rx="2.5"/><path d="M9 4v16M9 14h12"/>',
  undo: '<path d="M4 9h10.5a5.5 5.5 0 0 1 0 11H8"/><path d="M8 5 4 9l4 4"/>',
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
  if (S.menu) { S.menu.el.remove(); S.menu.behind?.remove(); S.menu.onClose?.(); S.menu = null; }
}
/* items: [{icon, label, run}] or '-' for a divider */
function contextMenu(x, y, items, onClose) {
  closeMenu();
  const el = document.createElement('div');
  el.className = 'ctx-menu';
  el.setAttribute('role', 'menu');
  // Items: '-' a line, { head } a small heading, { icon, label, hint?, run } a choice (hint: a
  // second, smaller line saying what it does), { own } a line of its own making, such as a slider
  // (the menu stays open while it's used).
  // (Pop-ups in a look or layout of your own: a playlist's cover, or a picture of its own beside a
  // choice that's ticked (alt), and the tick at the end.)
  const rich = popRich();
  const kind = POP.kind, sample = POP.sample;
  POP.sample = false;
  const icon = (it) => (!rich ? ic(it.icon) : it.pic !== undefined ? `<span class="pop-pic">${it.pic ? `<img src="${esc(it.pic)}" alt="" loading="lazy">` : ic(it.icon)}</span>` : it.alt ? ic(it.alt) : it.icon && it.icon !== 'check' ? ic(it.icon) : '');
  el.innerHTML = items.map((it, i) => (it === '-' ? '<hr>' : it.own ? `<div class="ctx-own">${it.own}</div>` : it.head ? `<div class="ctx-head">${esc(it.head)}</div>`
    : `<button role="menuitem" data-i="${i}"${rich && it.icon === 'check' ? ' class="on"' : ''}>${icon(it)}${it.hint ? `<span class="ctx-two"><span>${esc(it.label)}</span><small>${esc(it.hint)}</small></span>` : rich ? `<span class="ctx-two"><span>${esc(it.label)}</span></span>` : esc(it.label)}${rich && it.icon === 'check' ? ic('check').replace('class="', 'class="pop-tick ') : ''}</button>`)).join('');
  document.body.append(el);
  if (rich) popDress(el, items);
  const r = el.getBoundingClientRect();
  el.style.left = `${Math.min(x, innerWidth - r.width - 8)}px`;
  el.style.top = `${Math.min(y, innerHeight - r.height - 8)}px`;
  POP.at = [x, y]; // (where a menu opened from this one goes: dlMenu)
  $$('button[data-i]', el).forEach((b) => (b.onclick = () => { const it = items[+b.dataset.i]; if (!sample && kind !== 'pick') popUsed(kind, it); closeMenu(); it.run(); }));
  S.menu = { el, onClose };
  if (rich) S.menu.behind = popBehind(el);
  POP.kind = '';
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
  else if ($('.ps-top [data-ps=end]')) $('.ps-top [data-ps=end]').click();
  else if (DK.on) dkClose();
});
window.addEventListener('blur', closeMenu);

/* Dropdowns (<select>) open the app's own menu instead of the system's list: every one, wherever it
   is. The element stays as it was (its value, its change events); an option's data-hint is a second
   line. */
const PICK = { el: null, was: null };
function pickMenu(s) {
  const opts = [...s.options].filter((o) => !o.disabled);
  if (s.disabled || !opts.length) return;
  const name = (s.labels?.[0]?.textContent || s.getAttribute('aria-label') || '').trim();
  const touch = matchMedia('(hover: none)').matches;
  POP.kind = 'pick';
  npMenuAt(s, [
    ...(name ? [{ head: name }] : []),
    ...opts.map((o) => ({
      icon: o.selected ? 'check' : '', label: o.textContent.trim(), hint: o.dataset.hint || '', current: o.selected,
      run: () => {
        if (!touch) s.focus({ preventScroll: true });
        if (o.selected) return;
        s.value = o.value;
        for (const t of ['input', 'change']) s.dispatchEvent(new Event(t, { bubbles: true }));
      },
    })),
  ]);
  const el = S.menu?.el;
  if (!el) return;
  el.classList.add('pick');
  PICK.el = s;
  S.menu.onClose = () => { PICK.el = null; };
  // Under the dropdown's left edge (or over it, where there's more room), as wide as it is at least,
  // a long list scrolling, with the choice made in view.
  const r = s.getBoundingClientRect();
  if (!NARROW()) {
    el.style.minWidth = `${Math.max(180, r.width)}px`;
    const bar = (v) => parseFloat(getComputedStyle(document.documentElement).getPropertyValue(v)) || 0;
    const under = innerHeight - 8 - bar('--sab') - r.bottom - 6, over = r.top - 6 - 8 - bar('--sat');
    const want = Math.min(440, el.offsetHeight);
    const down = want <= under || under >= over;
    el.style.maxHeight = `${Math.max(120, Math.min(440, down ? under : over))}px`;
    el.style.left = `${Math.max(8, Math.min(r.left, innerWidth - el.offsetWidth - 8))}px`;
    el.style.top = `${down ? r.bottom + 6 : r.top - 6 - el.offsetHeight}px`;
  }
  const at = $$('button[data-i]', el)[opts.findIndex((o) => o.selected)];
  if (at) el.scrollTop = at.offsetTop - (el.clientHeight - at.offsetHeight) / 2;
  // (one row lit at a time: the mouse moves the same mark the arrow keys do)
  if (!touch) el.addEventListener('mousemove', (e) => { if (e.movementX || e.movementY) e.target.closest('button[data-i]')?.focus({ preventScroll: true }); });
  el.addEventListener('keydown', (e) => {
    const all = $$('button[data-i]', el);
    const i = all.indexOf(document.activeElement);
    const to = { ArrowDown: i + 1, ArrowUp: i - 1, Home: 0, End: all.length - 1 }[e.key];
    if (to === undefined) return;
    e.preventDefault();
    e.stopPropagation();
    all[Math.max(0, Math.min(all.length - 1, to))]?.focus();
  });
}
// (pressing it is what would open the system's list; a second press on an open one closes it)
document.addEventListener('mousedown', (e) => {
  PICK.was = PICK.el;
  if (e.button === 0 && e.target.closest?.('select')) e.preventDefault();
}, true);
document.addEventListener('click', (e) => {
  const s = e.target.closest?.('select');
  if (s && PICK.was !== s) pickMenu(s);
  PICK.was = null;
});
document.addEventListener('keydown', (e) => {
  if (!e.target.matches?.('select') || !(e.key === 'Enter' || e.key === ' ' || e.key === 'F4' || (e.altKey && e.key === 'ArrowDown'))) return;
  e.preventDefault();
  e.stopPropagation();
  pickMenu(e.target);
}, true);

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
  else if ($('.ps-top [data-ps=end]')) $('.ps-top [data-ps=end]').click();
  else if (S.route === 'wishlist' && WISH.sel) wishSelect(null);
  else if (S.route === 'wishlist' && WISH.hits) wishFindEnd();
  else if (R.idx > 0) back();
  else return false;
  return true;
};

