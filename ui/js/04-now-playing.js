'use strict';
/* Plexora's page, part 4 of 16 (index.html loads them in order): the full-screen player, Up next, History and its colours. */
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
  el._fly = { f, s, full, a, r0: parseFloat(cs.borderTopLeftRadius) || 0 };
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
    const { f, s, full, a, r0 } = fly;
    const T = g.thumb;
    const w = lerp(a.width, T.w, q);
    f.style.transform = `translate(${lerp(a.left, T.x, q).toFixed(1)}px, ${lerp(a.top, T.y, q).toFixed(1)}px)`;
    f.style.width = `${w.toFixed(1)}px`;
    f.style.height = `${lerp(a.height, T.h, q).toFixed(1)}px`;
    f.style.borderRadius = `${lerp(lerp(r0, Math.max(r0, 16), Math.min(1, q / 0.3)), T.rad, q).toFixed(1)}px`;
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
// What's inside the mini player (the song, the buttons, the progress line), for fading it.
// (A part laid out as its children alone, display: contents, can't fade itself: its children do.)
function miniInner(dock, fn) {
  const each = (box) => { for (const el of box.children) { if (getComputedStyle(el).display === 'contents') each(el); else fn(el); } };
  each(dock);
}
/* Pulling the mini player into the bottom bar: where it is and where the bar is (as it was when the
   pull began), and how far it is between their middles. With no bar, the bottom of the screen. */
function mergeGeom(dock) {
  const dr = dock.getBoundingClientRect();
  const bar = $('#navbar');
  const br = bar && !bar.classList.contains('hidden') ? bar.getBoundingClientRect() : null;
  if (!br?.height) return { dist: Math.max(80, innerHeight - dr.top), sx: 1, sy: 1, bar: false };
  return { dist: Math.max(40, br.top + br.height / 2 - (dr.top + dr.height / 2)), sx: br.width / dr.width, sy: br.height / dr.height, bar: true };
}
// The player `p` of the way into the bar (0: where it was, 1: one with it), under it, taking its
// shape; `how`: a transition, or false to follow the finger. The song, its cover and buttons fade.
function mergeTo(dock, g, p, how) {
  p = Math.max(0, Math.min(1, p));
  const k = 1 - Math.pow(1 - p, 2); // (the shape changes more at the start of the pull)
  dock.style.zIndex = '8';
  dock.style.transition = how || 'none';
  dock.style.translate = `0 ${p * g.dist}px`;
  dock.style.scale = g.bar ? `${1 + (g.sx - 1) * k} ${1 + (g.sy - 1) * k}` : '';
  if (!g.bar) dock.style.opacity = String(1 - p);
  miniInner(dock, (el) => { if (!how) el.style.transition = 'none'; el.style.opacity = String(Math.max(0, 1 - p * 2.4)); });
}
function dockDrag(dock) {
  let d = null;
  dock.addEventListener('touchstart', (e) => {
    d = null;
    if (e.touches.length !== 1 || NP.open || !curTrack() || e.target.closest('button, input, .seek, .stars')) return;
    d = { x0: e.touches[0].clientX, y0: e.touches[0].clientY, on: false, track: [] };
    // With a tap set to play or pause, holding the player still puts it away.
    if (CUSTOM.miniTap === 'play' && miniOn()) {
      const held = d;
      held.hold = setTimeout(() => {
        if (d !== held || held.on) return;
        d = null;
        MINI.quiet = Date.now() + 700; // (the tap the lifted finger makes isn't one)
        navigator.vibrate?.(20);
        miniAway();
      }, 600);
    }
  }, { passive: true });
  dock.addEventListener('touchmove', (e) => {
    if (!d) return;
    const t = e.touches[0];
    const dx = t.clientX - d.x0;
    const dy = t.clientY - d.y0;
    if (!d.on) {
      if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
      clearTimeout(d.hold); // (moving: a swipe, not a hold)
      // Sideways, on the mini player: the song follows the finger, to skip.
      if (Math.abs(dx) > Math.abs(dy) && miniOn()) { d.side = dock; d.on = 'side'; }
      // Down, on the mini player: it follows the finger down, to put it away.
      else if (dy >= 8 && miniOn()) d.on = 'down';
      else if (dy > -8 || Math.abs(dx) > Math.abs(dy)) { d = null; return; } // only up
    }
    if (d.on === 'down') {
      if (e.cancelable) e.preventDefault();
      d.dy = Math.max(0, dy);
      // It flows into the bottom bar with the finger: the two glass pills become one, the song,
      // its cover and buttons fading where they are.
      if (!d.merge) d.merge = mergeGeom(dock);
      mergeTo(dock, d.merge, d.dy / d.merge.dist, false);
      return;
    }
    if (d.on === 'side') {
      if (e.cancelable) e.preventDefault();
      d.dx = dx;
      // The player stays where it is, giving a little with the finger (held back, the further the
      // less), the song in it as it is.
      const give = Math.sign(dx) * Math.min(28, Math.abs(dx) * 0.22);
      dock.style.transition = 'none';
      dock.style.translate = `${give}px 0`;
      dock.classList.add('swiping');
      d.track.push([e.timeStamp, t.clientX]);
      if (d.track.length > 5) d.track.shift();
      return;
    }
    if (!d.on) {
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
    if (x) clearTimeout(x.hold);
    if (!x?.on) return;
    DOCK_DRAG.quiet = Date.now() + 400; // not a tap
    if (x.on === 'down') {
      const g = x.merge || mergeGeom(dock);
      const p = (x.dy || 0) / g.dist;
      const reset = () => {
        dock.style.transition = dock.style.translate = dock.style.scale = dock.style.opacity = dock.style.zIndex = '';
        miniInner(dock, (el) => { el.style.transition = el.style.opacity = ''; });
      };
      if (p < 0.45) {
        // Not far enough: back up, smoothly (no bounce), the song fading back in.
        mergeTo(dock, g, 0, 'translate .24s cubic-bezier(.2, .7, .3, 1), scale .24s cubic-bezier(.2, .7, .3, 1)');
        miniInner(dock, (el) => { el.style.transition = 'opacity .2s ease'; });
        setTimeout(reset, 260);
        return;
      }
      // Far enough: on into the bar until they're one, then it's gone (the bar stays).
      mergeTo(dock, g, 1, 'translate .18s cubic-bezier(.2, .7, .3, 1), scale .18s cubic-bezier(.2, .7, .3, 1)');
      setTimeout(() => { dock.style.transition = 'opacity .12s ease'; dock.style.opacity = '0'; }, 170);
      setTimeout(() => { reset(); navigator.vibrate?.(12); miniAway(); }, 300);
      return;
    }
    if (x.on === 'side') {
      const [t1, x1] = x.track[0] || [0, 0];
      const [t2, x2] = x.track[x.track.length - 1] || [0, 0];
      const v = t2 > t1 ? (x2 - x1) / (t2 - t1) : 0;
      const go = Math.abs(x.dx || 0) > 90 || (Math.abs(v) > 0.5 && Math.abs(x.dx || 0) > 30 && Math.sign(v) === Math.sign(x.dx));
      // A tight spring: a quick, small bounce past where it settles.
      const SPRING = 'cubic-bezier(.3, 1.9, .55, 1)';
      const settle = () => {
        dock.style.transition = `translate .38s ${SPRING}`;
        dock.style.translate = '';
        setTimeout(() => { dock.style.transition = ''; dock.classList.remove('swiping'); }, 400);
      };
      if (!go) { settle(); return; }
      const left = x.dx < 0;
      navigator.vibrate?.(8);
      // The new song in the player at once; the player springs back into place with it.
      if (left) nextTrack(false); else prevTrack(true);
      settle();
      return;
    }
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
  // The cover. On a phone: hold it for a visualizer in its place, hold that for the list of them
  // (the cover's at the top); a swipe sideways skips the song (npSwipe). On Windows: a click shows a
  // visualizer (or the cover again), a right-click lists them. With lyrics on, a tap there is for
  // the lyrics instead.
  el.addEventListener('click', (e) => { if (!IS_ANDROID && !LYR.on && npOnCover(e)) vizToggle(); });
  el.addEventListener('contextmenu', (e) => {
    if (!npOnCover(e) || e.target.closest('.lyr-plain')) return;
    e.preventDefault();
    if (IS_ANDROID && VIZ.mode === 'off' && !LYR.on) { navigator.vibrate?.(12); vizToggle(); return; }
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
      setTimeout(() => toast(IS_ANDROID ? 'Tip: swipe the cover sideways to skip a song. Hold it for a visualizer: then a swipe picks another one, and holding it again lists them.'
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
// A nearly square screen on its side (a Fold open in landscape), with the cover showing (no lyrics
// over it, no visualizer): Up next sits in a panel beside the player instead of below it.
const NP_SIDE_MQ = matchMedia('(min-aspect-ratio: 4/5) and (max-aspect-ratio: 3/2) and (min-height: 521px)');
const npSide = () => NP_SIDE_MQ.matches && !LYR.on && VIZ.mode === 'off';
NP_SIDE_MQ.addEventListener('change', () => { if (NP.open && $('#np')) renderNowPlaying(); });
// What scrolls the queue: its own panel beside the player, or the page it's at the foot of.
const npQueueScroller = () => ($('#np.np-side') ? $('#npQ') : $('#npScroll'));
function npShowQueue(show) {
  if ($('#np.np-side')) return; // always in view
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
function npQueueGestures(box, sc = npQueueScroller) {
  if (!box) return;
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
      const top = r.top + ($('.np-qhead', s)?.offsetHeight || 0) + 30;
      const bottom = r.bottom - 50;
      const v = g.y < top ? -Math.min(18, (top - g.y) / 3 + 2) : g.y > bottom ? Math.min(18, (g.y - bottom) / 3 + 2) : 0;
      if (v) {
        const before = s.scrollTop;
        s.scrollTop = Math.max(s.id === 'npScroll' ? $('#npQ')?.offsetTop || 0 : 0, s.scrollTop + v);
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
const npPageIds = (cur) => CUSTOM.np.filter((x) => NP_PAGES.includes(x.id) && (x.at !== 'off' || x.id === 'queue' || x.id === cur)).map((x) => x.id);
function npLowerHtml() {
  const ids = npPageIds(NP.tab);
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
  if (NW.tab === 'history') renderNow();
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
  if (NW.tab === 'related') renderNow();
}
// "Add to playlist" at the bottom of the player (and an album page's songs): the Plex playlists to
// add the song (the current one) to.
async function npAddToPlaylist(anchor, t = curTrack()) {
  if (!t) return;
  if (!S.plexPlaylists) await loadPlaylists();
  const lists = (S.plexPlaylists || []).filter((p) => !p.smart);
  const r = anchor.getBoundingClientRect();
  POP.kind = 'pl';
  contextMenu(r.left, r.bottom + 6, [ // below the button (or as high as fits, for a tab at the bottom)
    { icon: 'plus', label: 'New playlist…', run: () => npNewPlaylist(t) },
    ...(lists.length ? ['-'] : []),
    ...lists.map((p) => ({
      icon: 'playlist',
      pic: p.art_url || '',
      label: p.title,
      ...(popRich() && p.count ? { hint: plural(p.count, 'song') } : {}),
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
// A tap on a song of the lists (Up next, History, Related), below the full-screen player or in the
// wide layout's panel. `redraw`: the history was cleared.
function npRowClick(e, redraw) {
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
    redraw();
    toast('History cleared.', 'ok', 8000, { label: 'Undo', run: () => { Object.assign(HIST, before); histSave(); redraw(); } });
    return;
  }
  const row = e.target.closest('[data-qi]');
  if (row && +row.dataset.qi !== P.idx) pickTrack(+row.dataset.qi);
}
// The queue below the full-screen player: the current track, then what plays after it. Each song:
// its title, then the artist with its rating, and its length. Swiped sideways it comes out of the
// queue; pressed and held it can be moved (npQueueGestures).
// `beside`: for the wide layout's panel, which has the song playing above it already.
function npQueueHtml(beside = false) {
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
      ${hint ? `<p class="np-qnote">${CAST.on ? 'Swipe a song sideways to take it out.' : beside ? 'Drag a song sideways to take it out, or hold it and drag up or down to move it.' : 'Swipe a song sideways to take it out, or press and hold one to move it.'}</p>` : ''}
      ${beside ? '' : `<div class="np-qlabel">Now playing</div>${row(P.idx)}`}
      ${note ? `<p class="np-qnote">${note}</p>` : ''}
      ${shownNext.length ? `${beside ? '' : '<div class="np-qlabel">Next</div>'}<div class="np-qsec" data-sec="next">${shownNext.map(row).join('')}</div>` : ''}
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
    if (g.side) {
      // The cover and the next song's (or the one before's) beside it follow the finger together.
      if (e.cancelable) e.preventDefault();
      if (g.viz) {
        // A visualizer showing: it follows the finger a little, fading, and steps on when it's let go.
        const cv = $('#npViz', el);
        if (cv) { cv.style.transition = 'none'; cv.style.transform = `translateX(${dx * 0.45}px)`; cv.style.opacity = String(Math.max(0.3, 1 - Math.abs(dx) / 420)); }
        return;
      }
      g.track.push([e.timeStamp, p.clientX]);
      if (g.track.length > 5) g.track.shift();
      carouselMove(el, g, dx);
      return;
    }
    if (!g.on) {
      // Not sure of the direction yet: hold back the page's own pull-down, let anything else be.
      if (Math.abs(dx) < 10 && Math.abs(dy) < 10) { if (dy > 0 && g.down && e.cancelable) e.preventDefault(); return; }
      if (Math.abs(dx) > Math.abs(dy)) { if (g.cover) { g.side = true; g.viz = VIZ.mode !== 'off'; } else g = null; return; }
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
    // The album cover showing: a swipe skips songs. A visualizer showing: it goes to the next one
    // (to the left) or the one before.
    if (d?.side) { if (d.viz) {
      if (Math.abs(d.dx) > 50) vizStep(d.dx < 0 ? 1 : -1);
      else { const cv = $('#npViz', el); if (cv) { cv.style.transition = 'transform .24s ease, opacity .24s ease'; cv.style.transform = ''; cv.style.opacity = ''; } }
    } else carouselEnd(el, d); return; }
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
/* Swiping the cover sideways: a carousel. The cover moves with the finger and the song it's heading
   for (the next one to the left, the one before to the right) comes in beside it, its cover already
   showing, with the title and artist sliding and fading along. Let go far enough (or with a flick)
   and both carry on to the new song; otherwise they spring back. Where there's no song that way,
   the cover only gives a little. */
// The covers of the songs either side, fetched ahead (and kept decoded), so a swipe shows them at once.
const NP_AHEAD = new Map(); // url -> Image
function carouselPreload() {
  if (!curTrack()) return;
  for (const t of [carouselSong(1), carouselSong(-1)]) {
    for (const u of [t?.art_url, t?.art_hd_url]) {
      if (!u || NP_AHEAD.has(u)) continue;
      const im = new Image();
      im.decoding = 'async';
      im.src = u;
      im.decode?.().catch(() => {});
      NP_AHEAD.set(u, im);
      if (NP_AHEAD.size > 12) NP_AHEAD.delete(NP_AHEAD.keys().next().value);
    }
  }
}
// The song a swipe heads for: dir 1 the next, -1 the one before (as prevTrack(true) picks it).
function carouselSong(dir) {
  if (dir > 0) return upNext();
  for (let k = P.back.length - 1; k >= 0; k--) { const i = P.queue.indexOf(P.back[k]); if (i >= 0 && i !== P.idx) return P.queue[i]; }
  return !P.shuffle && P.idx > 0 ? P.queue[P.idx - 1] : null;
}
function carouselMove(el, g, dx) {
  const art = $('.np-art', el);
  if (!art) return;
  const dir = dx < 0 ? 1 : -1;
  if (g.dir !== dir) {
    g.ghost?.remove();
    g.dir = dir;
    g.song = carouselSong(dir);
    g.ghost = null;
    if (g.song) {
      // A copy of the cover's place, beside it, with the other song's cover.
      const r = art.getBoundingClientRect();
      const cs = getComputedStyle(art);
      g.gap = r.width >= innerWidth - 2 ? 0 : 24; // edge to edge on a phone: no gap
      g.w = r.width + g.gap;
      const gh = document.createElement('div');
      gh.className = 'np-ghost';
      const urls = [g.song.art_hd_url, g.song.art_url].filter(Boolean); // (the big one over the small one until it's in)
      Object.assign(gh.style, {
        left: `${r.left + dir * g.w}px`, top: `${r.top}px`, width: `${r.width}px`, height: `${r.height}px`,
        borderRadius: cs.borderTopLeftRadius, backgroundImage: urls.length ? urls.map((u) => `url(${JSON.stringify(u)})`).join(', ') : 'none', backgroundPosition: cs.backgroundPosition,
        webkitMaskImage: cs.webkitMaskImage, maskImage: cs.maskImage, boxShadow: cs.boxShadow,
      });
      el.append(gh);
      g.ghost = gh;
    }
  }
  const w = g.w || art.getBoundingClientRect().width;
  const pull = g.song ? Math.max(-w, Math.min(w, dx)) : dx * 0.25; // (nowhere to go: a little give)
  g.pull = pull;
  for (const x of [art, g.ghost]) if (x) { x.style.transition = 'none'; x.style.transform = `translateX(${pull}px)`; }
  carouselClip(el, art, g, pull);
  const meta = $('.np-meta', el);
  if (meta) { meta.style.transition = 'none'; meta.style.transform = `translateX(${pull * 0.35}px)`; meta.style.opacity = String(Math.max(0, 1 - Math.abs(pull) / (w * 0.5))); }
}
// Unfolded, with Up next beside the player: the covers stay in their own column, not over it.
function carouselClip(el, art, g, pull) {
  const q = $('#npQ', el);
  const edge = el.classList.contains('np-side') && q ? q.getBoundingClientRect().left - 8 : innerWidth;
  g.edge = edge;
  for (const x of [art, g.ghost]) {
    if (!x) continue;
    const r = x.getBoundingClientRect(); // (with the move: it's drawn where it is now)
    const cut = Math.max(0, r.right - edge);
    x.style.clipPath = cut > 0 ? `inset(0 ${Math.min(r.width, cut)}px 0 0)` : '';
  }
}
function carouselEnd(el, d) {
  const art = $('.np-art', el);
  const meta = $('.np-meta', el);
  const [t1, x1] = d.track[0] || [0, 0];
  const [t2, x2] = d.track[d.track.length - 1] || [0, 0];
  const v = t2 > t1 ? (x2 - x1) / (t2 - t1) : 0; // px per ms
  const pull = d.pull || 0;
  const go = !!d.song && (Math.abs(pull) > (d.w || 300) * 0.3 || (Math.abs(v) > 0.5 && Math.abs(pull) > 40 && Math.sign(v) === Math.sign(pull)));
  const ease = 'transform .26s cubic-bezier(.2, .8, .2, 1)';
  if (art) { const t0 = performance.now(); const tick = () => { if (performance.now() - t0 > 300 || !art.isConnected) { art.style.clipPath = ''; return; } carouselClip(el, art, d, 0); requestAnimationFrame(tick); }; requestAnimationFrame(tick); }
  if (!go) {
    for (const x of [art, d.ghost]) if (x) { x.style.transition = ease; x.style.transform = ''; }
    if (d.ghost) d.ghost.style.transform = '';
    if (meta) { meta.style.transition = 'transform .26s ease, opacity .26s ease'; meta.style.transform = ''; meta.style.opacity = ''; }
    setTimeout(() => d.ghost?.remove(), 280);
    return;
  }
  navigator.vibrate?.(8);
  const to = -d.dir * d.w;
  for (const x of [art, d.ghost]) if (x) { x.style.transition = ease; x.style.transform = `translateX(${to}px)`; }
  setTimeout(() => {
    if (d.dir > 0) nextTrack(false); else prevTrack(true);
    // The player is drawn again for the new song, its cover where the copy is: the copy goes, and
    // the new title slides in from the side it came from.
    requestAnimationFrame(() => {
      d.ghost?.remove();
      const m2 = $('#np .np-meta');
      if (!m2) return;
      m2.style.transition = 'none';
      m2.style.transform = `translateX(${d.dir * 40}px)`;
      m2.style.opacity = '0';
      void m2.offsetWidth;
      m2.style.transition = 'transform .28s cubic-bezier(.2, .8, .2, 1), opacity .28s ease';
      m2.style.transform = '';
      m2.style.opacity = '';
    });
  }, 260);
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
      // (the view may have been redrawn while this loaded)
      if (curTrack() === t) $$('#np .np-art, #now .nw-art').forEach((a) => paint(a, u));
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
// When the server won't let the page read a cover's pixels (Plex lets only some sites read them,
// so on a phone the bar and the player stayed plain), the app fetches a small copy instead.
const NP_WAIT = new Map(); // cover url -> the `then`s waiting for it (one read for them all)
function npFound(url, then) {
  if (!url) return null;
  if (NP_TINT.has(url)) return NP_TINT.get(url);
  if (NP_WAIT.has(url)) { NP_WAIT.get(url).push(then); return null; }
  NP_WAIT.set(url, [then]);
  const done = (found) => {
    if (!found.failed) { // (a cover that couldn't be read is tried again next time)
      NP_TINT.set(url, found);
      if (NP_TINT.size > 300) NP_TINT.delete(NP_TINT.keys().next().value);
    }
    const waiting = NP_WAIT.get(url) || [];
    NP_WAIT.delete(url);
    for (const f of waiting) f(found);
  };
  const read = (src, next) => {
    const img = new Image();
    img.crossOrigin = 'anonymous';
    img.onload = () => {
      let found = null;
      try { found = npCoverColors(img); } catch { /* the pixels couldn't be read */ }
      if (found) done(found); else next();
    };
    img.onerror = next;
    img.src = src;
  };
  const failed = () => done({ auto: NP_NEUTRAL.slice(0, 2), more: [], failed: true });
  const viaApp = () => {
    if (!/^https?:/i.test(url)) { failed(); return; }
    invoke('cover_sample', { url }).then((d) => (d ? read(d, failed) : failed()), failed);
  };
  read(corsUrl(url), viaApp);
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
    if (onCustomize()) drawCustomize();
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
      if (onCustomize()) drawCustomize();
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
/* ---------- pop-ups in a look and layout of your own (Customize › Pop-ups) ----------
   contextMenu's menus and Play on. The look: clear or black glass, or glass in the colour of the
   cover it's about. The layout, on a phone: a list; the song (or album…) on top, dragged down to close; tiles;
   a small bubble by what was tapped; or a wheel turned to a choice. */
const POP_OWN = { dj: 'popDj', pl: 'popPl', cast: 'popCast' }; // which have a layout of their own (POP.kind, set by who opens one)
const popLayout = () => {
  if (!IS_ANDROID && !NARROW()) return 'list';
  const own = POP_OWN[POP.kind] && CUSTOM[POP_OWN[POP.kind]];
  return own && own !== 'same' ? own : CUSTOM.popLayout;
};
const popRich = () => popLayout() !== 'list' || ['popLook', 'popSize', 'popRound', 'popIcons', 'popBehind', 'popOpen'].some((k) => CUSTOM[k] !== CUSTOM_DEFAULTS[k]);
// What was tapped last, outside a pop-up (one opened from another's choice stays by the same button).
const POP = { el: null, x: 0, y: 0, r: null, kind: '', sample: false };
// How often each choice has been picked (Quick row shows the ones used most): by its name, apart for
// Guest DJ and Add to playlist. Kept on this device. (Counted in every layout, so it's known already.)
const POP_USES = (() => { try { return JSON.parse(localStorage.getItem('mh-pop-uses') || '{}') || {}; } catch { return {}; } })();
const popUses = (kind, it) => POP_USES[kind || 'menu']?.[it.label] || 0;
function popUsed(kind, it) {
  if (!it?.label) return;
  const of = (POP_USES[kind || 'menu'] ||= {});
  of[it.label] = (of[it.label] || 0) + 1;
  // Halved now and then, so what's used lately counts for more (and what isn't any more goes).
  if (of[it.label] > 30) for (const k of Object.keys(of)) { of[k] = Math.floor(of[k] / 2); if (!of[k]) delete of[k]; }
  try { localStorage.setItem('mh-pop-uses', JSON.stringify(POP_USES)); } catch { /* for this session */ }
}
document.addEventListener('pointerdown', (e) => {
  if (e.target.closest?.('.ctx-menu, .modal, .scrim')) return;
  const el = e.target.closest?.('button, [role=button]') || e.target;
  Object.assign(POP, { el, x: e.clientX, y: e.clientY, r: el.matches?.('button, [role=button]') ? el.getBoundingClientRect() : null });
}, true);
// What the pop-up is about: the song playing, or the row, card or page it was opened from.
function popAbout() {
  const el = POP.el;
  const song = () => { const t = curTrack(); return t && { pic: t.art_url || '', title: t.title, sub: t.artist || '' }; };
  if (NP.open || el?.closest?.('.dock')) return song();
  const row = el?.closest?.('.trow, .tr-row, .ar-song, .hs-song, .album, .hcard, .mx-card, .li');
  const text = (q, r = row) => $(q, r)?.textContent.trim() || '';
  if (row) return { pic: $('img', row)?.src || '', title: text('.t, .mx-name, b'), sub: text('.a, small, .mx-artists, span.ellipsis') };
  const page = $('.pl-page, .ar-hero', view());
  if (page) return { pic: $('.pl-art img, .al-art img, .ar-art img, img', page)?.src || '', title: text('h1', page), sub: text('.al-artist, .pl-meta', page) };
  return null;
}
// A menu's choices: [the first ones, those under a second heading (how often, for the DJ), that heading].
function popGroups(el) {
  const kids = [...el.children];
  const second = kids.findIndex((k, i) => i > 0 && k.matches('.ctx-head') && kids.slice(0, i).some((x) => x.matches('button')));
  const btns = (l) => l.filter((k) => k.matches('button'));
  return second < 0 ? [btns(kids), [], null] : [btns(kids.slice(0, second)), btns(kids.slice(second)), kids[second]];
}
function popDress(el, items) {
  let lay = popLayout();
  // A strip of icons is for a short menu whose choices all have one: else two columns, or tiles.
  if (lay === 'strip' && el.matches('.ctx-menu')) {
    const [first] = popGroups(el);
    if (first.length > 10) lay = 'tiles';
    else if (first.length < 3 || first.some((b) => !$('svg.i:not(.pop-tick), .pop-pic', b))) lay = 'two';
  }
  if (lay === 'quick' && items && popGroups(el)[0].length < 3) lay = 'list';
  const about = popAbout();
  el.classList.add('pop', `pop-${CUSTOM.popLook}`, `popl-${lay}`, `pops-${CUSTOM.popSize}`, `popr-${CUSTOM.popRound}`, `popi-${CUSTOM.popIcons}`);
  // (how it opens: once it's in its place, which is measured first)
  const open = CUSTOM.popOpen === 'auto' ? (lay === 'bubble' ? 'pop' : '') : CUSTOM.popOpen;
  if (open) requestAnimationFrame(() => el.classList.add(`popo-${open}`));
  if (CUSTOM.popLook === 'color') {
    const pic = about?.pic || curTrack()?.art_url || '';
    const tint = (c) => {
      if (!c || c.failed) return;
      const [h, s] = c.auto[1] < 25 && c.more[0] ? c.more[0] : c.auto;
      el.style.setProperty('--ph', String(h));
      el.style.setProperty('--ps', `${s}%`);
    };
    if (pic) tint(npFound(pic, tint));
  }
  if (lay === 'song') {
    const head = document.createElement('div');
    head.className = 'pop-song';
    const title = about?.title || '';
    const first = $('.ctx-head', el); // (Play on keeps its own title, under this)
    const say = first && first.textContent !== title ? first.textContent : about?.sub || '';
    head.innerHTML = `<u></u>${title ? `<div>${about.pic ? `<img src="${esc(about.pic)}" alt="">` : ''}<span><b class="ellipsis">${esc(title)}</b><small class="ellipsis">${esc(say)}</small></span></div>` : ''}`;
    if (title && el.matches('.ctx-menu') && first === el.firstElementChild) first.remove();
    el.prepend(head);
    popDrag(el, head);
  }
  if (lay === 'quick' && items) popQuick(el, items);
  if ((lay === 'wheel' || lay === 'strip') && el.matches('.ctx-menu')) {
    // The first choices on the wheel or strip; any under a second heading below it.
    const [first, rest, head] = popGroups(el);
    popWheel(first, lay === 'strip');
    if (head) { const more = document.createElement('div'); more.className = 'pop-more'; head.after(more); more.append(...rest); }
    $$(':scope > hr', el).forEach((h) => h.remove());
  }
}
// What's behind a menu: darkened or blurred, till it closes. (A tap there only closes it.)
function popBehind(el) {
  if (CUSTOM.popBehind === 'clear') return null;
  const b = document.createElement('div');
  b.className = `pop-behind ${CUSTOM.popBehind}`;
  el.before(b);
  return b;
}
// Quick row: the three choices used most, big on top (in the menu's own order, so they stay put); the
// first few until it's known. Not what's chosen already, or anything that deletes.
function popQuick(el, items) {
  const [first] = popGroups(el);
  const of = (b) => items[+b.dataset.i];
  const fit = (b) => !b.classList.contains('on') && !['trash', 'x'].includes(of(b).icon);
  const kind = POP.kind;
  const rank = first.map((b, i) => ({ b, i, n: popUses(kind, of(b)) - (of(b).icon === 'plus' ? 0.5 : 0) })).filter((x) => fit(x.b));
  const top = first.length === 3 ? first : rank.sort((x, y) => y.n - x.n || x.i - y.i).slice(0, 3).sort((x, y) => x.i - y.i).map((x) => x.b);
  const row = document.createElement('div');
  row.className = 'pop-quick';
  first[0].before(row);
  row.append(...top);
  if (first.length > top.length) row.after(document.createElement('hr'));
  // (a line left with nothing between it and another, or at the end, goes)
  [...el.children].forEach((k) => { if (k.matches('hr') && (!k.nextElementSibling || k.nextElementSibling.matches('hr'))) k.remove(); });
}
// Choices put on a wheel: turn it, then tap the one in the middle (or Choose). Fewer than three: as they
// are. strip: a row of their icons instead, slid sideways, with the name of the middle one (tapped to
// choose it) under them.
function popWheel(btns, strip = false) {
  if (btns.length < 3) return;
  const H = strip ? 62 : 58;
  const pos = strip ? 'scrollLeft' : 'scrollTop';
  const box = document.createElement('div');
  box.className = strip ? 'pop-strip' : 'pop-wheel';
  box.innerHTML = '<i></i><div class="pop-turn"></div>';
  const go = document.createElement('button');
  go.className = strip ? 'pop-name' : 'pop-go';
  go.type = 'button';
  if (!strip) go.textContent = 'Choose';
  // (the name and the line under it, of the one in the middle)
  const name = (i) => { if (!strip) return; const b = btns[i]; const [n, sub] = [$('.ctx-two > span, .cast-two > b', b), $('small', b)]; go.innerHTML = `<b>${esc(n?.textContent || b.textContent)}</b><small>${esc(sub?.textContent || (b.classList.contains('on') ? 'Chosen now' : ''))}</small>`; };
  if (strip) btns.forEach((b) => b.setAttribute('aria-label', b.textContent.trim()));
  // (as tall as the longest of them needs, so it holds still as they change)
  if (strip) requestAnimationFrame(() => { let h = 0; btns.forEach((b, i) => { name(i); h = Math.max(h, go.offsetHeight); }); name(at()); go.style.minHeight = `${h + 1}px`; });
  btns[0].before(box);
  box.after(go);
  const turn = box.lastElementChild;
  btns.forEach((b) => { const w = document.createElement('div'); w.className = 'pop-w'; w.append(b); turn.append(w); });
  const at = () => Math.max(0, Math.min(btns.length - 1, Math.round(turn[pos] / H)));
  let last = btns.findIndex((b) => b.classList.contains('on')); // it starts on the one chosen now (or a little way in, with some either side)
  if (last < 0) last = strip ? Math.floor((btns.length - 1) / 2) : Math.min(2, btns.length - 2);
  name(last);
  requestAnimationFrame(() => { turn[pos] = last * H; });
  turn.onscroll = () => { const i = at(); if (i !== last) { last = i; name(i); navigator.vibrate?.(3); } };
  if (strip) turn.addEventListener('wheel', (e) => { if (!e.deltaX) { e.preventDefault(); turn.scrollTo({ left: (at() + Math.sign(e.deltaY)) * H, behavior: 'smooth' }); } }, { passive: false });
  turn.addEventListener('click', (e) => {
    const i = btns.findIndex((b) => b.contains(e.target));
    if (i < 0 || i === at()) return;
    e.stopPropagation();
    turn.scrollTo({ [strip ? 'left' : 'top']: i * H, behavior: 'smooth' });
  }, true);
  go.onclick = (e) => { e.stopPropagation(); btns[at()].click(); };
}
// Dragged down by its top: it follows, and closes when let go far enough down (or flicked).
function popDrag(el, grip) {
  let y0 = 0, t0 = 0, dy = 0;
  grip.onpointerdown = (e) => {
    y0 = e.clientY; t0 = e.timeStamp; dy = 0;
    grip.setPointerCapture(e.pointerId);
    el.style.transition = 'none';
    grip.onpointermove = (m) => { dy = Math.max(0, m.clientY - y0); el.style.translate = `0 ${dy}px`; };
    grip.onpointerup = grip.onpointercancel = (u) => {
      grip.onpointermove = grip.onpointerup = grip.onpointercancel = null;
      el.style.transition = 'translate .2s ease-out';
      const away = u.type === 'pointerup' && (dy > 90 || (dy > 24 && dy / Math.max(1, u.timeStamp - t0) > 0.5));
      if (!away) { el.style.translate = ''; return; }
      el.style.translate = '0 110%';
      setTimeout(() => { if (S.menu?.el === el) closeMenu(); else if (S.modal?.[1] === el) closeModal(); }, 190);
    };
  };
}
// The bubble's place: above what was tapped, or below it where there's more room, its point at it.
function popPlace(el) {
  if (popLayout() !== 'bubble') return;
  const bar = (v) => parseFloat(getComputedStyle(document.documentElement).getPropertyValue(v)) || 0;
  const top = 8 + bar('--sat'), bottom = innerHeight - 8 - bar('--sab');
  const r = POP.r || { left: POP.x, right: POP.x, top: POP.y - 8, bottom: POP.y + 8 };
  const cx = Math.max(24, Math.min(innerWidth - 24, (r.left + r.right) / 2));
  const up = r.top - top > bottom - r.bottom;
  const w = Math.min(280, innerWidth - 24);
  const x = Math.max(12, Math.min(innerWidth - 12 - w, cx - w / 2));
  const set = (k, v) => el.style.setProperty(k, v);
  set('--bw', `${w}px`);
  set('--bx', `${x}px`);
  set('--bt', up ? 'auto' : `${Math.max(top, r.bottom + 12)}px`);
  set('--bb', up ? `${Math.max(8, innerHeight - r.top + 12)}px` : 'auto');
  set('--bh', `${Math.max(160, up ? r.top - 12 - top : bottom - r.bottom - 12)}px`);
  set('--bo', `${Math.max(18, Math.min(w - 18, cx - x))}px ${up ? '100%' : '0'}`);
}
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
  const album = albumIdOf(t) || (t.album_key ? `plex:${t.album_key}` : '');
  const placed = npPlaced('menu').map((id) => npMenuItem(id, t, anchor));
  npMenuAt(anchor, [
    ...(placed.length ? [...placed, '-'] : []),
    { icon: 'palette', label: 'Background colour', run: npColorPanel },
    { icon: 'moon', label: 'Sleep timer', hint: sleep, run: () => sleepMenu(anchor) },
    { icon: 'eq', label: 'Equalizer', hint: EQ.on ? eqName() : 'Off', run: () => { closeNowPlaying(); go('eq'); } },
    { icon: 'share', label: 'Share', run: () => npShare(t) },
    ...(canShare(t) ? [{ icon: 'users', label: 'Share with a friend…', hint: 'In their Plex', run: () => shareSong(t) }] : []),
    '-',
    ...(album ? [{ icon: 'album', label: 'Go to album', run: () => { closeNowPlaying(); openAlbum(album); } }] : []),
    ...(t.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => { closeNowPlaying(); go(`artist:${t.artist}`); } }] : []),
  ].filter((x, i, a) => x !== '-' || i < a.length - 1));
  const vol = $('#npVol', S.menu?.el);
  if (vol) vol.oninput = (e) => setVolume(e.target.value);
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
   aren't in the Android app; `bar` ones can also go between the times under the progress bar. Any of
   them can go in the top right corner (as many as you like, opposite the shrink button) or, but for
   `noMenu` ones (Up next and History: pulling the player up shows them), in the ⋮ menu. Like, format
   and volume have their own look (`html`), there too (`corner` and `menu`); `hint` is the second line
   of the others in the ⋮ menu. */
const NP_ITEMS = {
  like: {
    label: 'Like or rating', icon: 'heart',
    html: (t) => (starsOn() && t.key ? `<span class="np-pill np-stars">${starsHtml(t.key, ratingOf(t))}</span>`
      : `<button class="np-pill ${ratingOf(t) >= 9 ? 'on' : ''}" id="npLike" title="${ratingOf(t) >= 9 ? 'Unlike' : 'Like'}" aria-label="Like">${ic('heart')}<span>${ratingOf(t) >= 9 ? 'Liked' : 'Like'}</span></button>`),
    corner: (t) => (starsOn() && t.key ? NP_ITEMS.like.html(t)
      : `<button class="ctl ${ratingOf(t) >= 9 ? 'solid' : 'dim'}" id="npLike" title="${ratingOf(t) >= 9 ? 'Unlike' : 'Like'}" aria-label="Like" aria-pressed="${ratingOf(t) >= 9}">${ic('heart')}</button>`),
    menu: (t) => (starsOn() && t.key ? { own: `${ic('heart')}<span>Rating</span>${starsHtml(t.key, ratingOf(t))}` }
      : { icon: 'heart', label: ratingOf(t) >= 9 ? 'Unlike' : 'Like', run: toggleLike }),
  },
  format: { label: 'Format', icon: 'tracks', bar: true, html: (t) => (P.fallback
    ? `<button class="np-pill np-fmt" id="npFmtWhy" title="Why it's converted">MP3 320 (converted by Plex)</button>`
    : `<span class="np-pill np-fmt ${isHires(t) ? 'hr' : ''}" title="Format">${esc(fmtFormat(t))}</span>`),
    corner: (t) => NP_ITEMS.format.html(t),
    menu: (t) => (P.fallback ? { icon: 'tracks', label: 'Format', hint: 'MP3 320 (converted by Plex)', run: () => convertedWhy(P.audio.s.converted_why || '', true) }
      : { own: `${ic('tracks')}<span>Format</span><b>${esc(fmtFormat(t))}</b>` }) },
  // Playing elsewhere: the player's name on the button.
  cast: {
    label: 'Play on another player', icon: 'cast', on: () => CAST.on, title: () => (CAST.on ? `Playing on ${CAST.player.name}` : 'Play on another Plex player'), hint: () => (CAST.on ? `Playing on ${CAST.player.name}` : ''), run: () => castPanel(),
    html: () => (CAST.on ? `<button class="np-pill on" data-np="cast" title="Playing on ${esc(CAST.player.name)}" aria-label="Playing on ${esc(CAST.player.name)}">${ic('cast')}<span>${esc(CAST.player.name)}</span></button>` : ''),
  },
  output: { label: 'Audio output', icon: 'output', desktop: true, on: () => !!OUT.id, title: () => `Output: ${OUT.label || 'System default'}`, hint: () => OUT.label || 'System default', id: 'npOut', run: (b) => outputMenu(b) },
  volume: { label: 'Volume', icon: 'volume', desktop: true, html: () => `<span class="np-pill np-vol">${ic('volume')}<input type="range" id="npVol" min="0" max="1" step="0.01" value="${P.audio.volume}" aria-label="Volume"></span>`,
    corner: () => NP_ITEMS.volume.html(),
    menu: () => ({ own: `${ic('volume')}<span>Volume</span><input type="range" id="npVol" min="0" max="1" step="0.01" value="${P.audio.volume}" aria-label="Volume">` }) },
  lyrics: { label: 'Lyrics', tab: 'Lyrics', icon: 'lyrics', hint: () => (LYR.on ? 'On' : 'Off'), on: () => LYR.on, title: () => `${LYR.on ? 'Hide lyrics' : 'Lyrics'} (L)`, run: () => setLyrics(!LYR.on) },
  dj: { label: 'Guest DJ', tab: 'Guest DJ', icon: 'dj', id: 'npDj', on: () => DJ.mode !== 'off', title: () => `Guest DJ: ${djName()}`, hint: () => djName(), run: (b) => djMenu(b) },
  playlist: { label: 'Add to playlist', tab: 'Add to playlist', icon: 'playlistAdd', title: () => 'Add this song to a Plex playlist', run: (b) => npAddToPlaylist(b) },
  history: { label: 'History', tab: 'History', icon: 'history', noMenu: true, title: () => 'The songs played before this one', run: () => npShowTab('history') },
  queue: { label: 'Up next', tab: 'Up next', icon: 'queue', noMenu: true, title: () => `Up next: ${npHint()}`, run: () => npShowTab('queue') },
  related: { label: 'Related songs', tab: 'Related', icon: 'related', title: () => 'Songs that sound like this one', run: () => npShowTab('related') },
};
// The buttons placed in the row ('row'), along the bottom ('tab'), under the progress bar ('bar'), in
// the top right corner ('top') or in the ⋮ menu ('menu'), in the chosen order.
const npPlaced = (at) => CUSTOM.np.filter((x) => {
  const it = NP_ITEMS[x.id];
  return x.at === at && it && !(IS_ANDROID && it.desktop) && (at === 'menu' ? !it.noMenu : at === 'row' || at === 'top' || it[at]);
}).map((x) => x.id);
function npChipHtml(id, t) {
  const it = NP_ITEMS[id];
  const own = it.html?.(t);
  if (own) return own;
  const on = it.on?.();
  return `<button class="np-chip ${on ? 'on' : ''}" data-np="${id}" ${it.id ? `id="${it.id}"` : ''} title="${esc(it.title())}" aria-label="${esc(it.label)}"${it.on ? ` aria-pressed="${!!on}"` : ''}>${ic(it.icon)}</button>`;
}
// In the top right corner: lit like shuffle and repeat (white, with a dot under it) while it's on.
function npTopHtml(id, t) {
  const it = NP_ITEMS[id];
  if (it.corner) return it.corner(t);
  const on = it.on?.();
  return `<button class="ctl dim ${on ? 'on' : ''}" data-np="${id}" title="${esc(it.title())}" aria-label="${esc(it.label)}"${it.on ? ` aria-pressed="${!!on}"` : ''}>${ic(it.icon)}</button>`;
}
// In the ⋮ menu. What it opens (a menu, say) opens from the ⋮ button.
function npMenuItem(id, t, anchor) {
  const it = NP_ITEMS[id];
  return it.menu?.(t) || { icon: it.icon, label: it.label, hint: it.hint?.(), run: () => it.run($('#npMore') || anchor) };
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
  carouselPreload(); // (the covers a swipe would bring in)
  const row = npPlaced('row');
  // Tabs turned off on the Customize page: the player moves down into their room.
  const tabs = CUSTOM.npTabs ? npPlaced('tab') : [];
  const mid = npPlaced('bar').map((id) => npChipHtml(id, t)).join('');
  const corner = npPlaced('top').map((id) => npTopHtml(id, t)).join('');
  el.classList.toggle('notabs', !tabs.length);
  npTint(t);
  const panel = S.modal?.[1];
  if (panel?.classList.contains('np-colpanel') && panel.dataset.album !== npAlbumKey(t)) npColorPanel();
  el.classList.toggle('lyr', LYR.on);
  const viz = VIZ.mode !== 'off';
  el.classList.toggle('viz', viz);
  el.classList.toggle('np-side', npSide());
  const sc = $('#npScroll', el);
  const top = sc.scrollTop;
  const qTop = $('#npQ', el)?.scrollTop || 0; // the queue's own panel beside the player (.np-side)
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
      ${corner ? `<div class="np-corner">${corner}</div>` : '<span class="ctl np-spacer" aria-hidden="true"></span>'}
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
  $('#npQ', el).scrollTop = qTop;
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
    npRowClick(e, () => { if (NP.open && NP.tab === 'history') npShowTab('history'); });
  };
  npQueueGestures($('#npQ', el));
  $('#npPlay', el).onclick = togglePlay;
  holdSeek($('#npPrev', el), -1, () => prevTrack());
  holdSeek($('#npNext', el), 1, () => nextTrack(false));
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

