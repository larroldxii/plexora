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
  el.addEventListener('click', (e) => { if (!e.target.closest('#npLyr [data-li], .np-btns button, .sb-np button, .np-tabs, .np-top button')) npTuck(true); }, true);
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
    if (!BUILD.on && !localStorage.getItem('mh-viz-tip')) {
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
const npSide = () => NP_SIDE_MQ.matches && !LYR.on && VIZ.mode === 'off' && !BUILD.on;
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
// `t` can be a list of songs too; `done` is told once they're in.
async function npAddToPlaylist(anchor, t = curTrack(), done = null) {
  if (!t || (Array.isArray(t) && !t.length)) return;
  if (!S.plexPlaylists) await loadPlaylists();
  const lists = (S.plexPlaylists || []).filter((p) => !p.smart);
  const r = anchor.getBoundingClientRect();
  POP.kind = 'pl';
  contextMenu(r.left, r.bottom + 6, [ // below the button (or as high as fits, for a tab at the bottom)
    { icon: 'plus', label: 'New playlist…', run: () => npNewPlaylist(t, done) },
    ...(lists.length ? ['-'] : []),
    ...lists.map((p) => ({
      icon: 'playlist',
      pic: p.art_url || '',
      label: p.title,
      ...(popRich() && p.count ? { hint: plural(p.count, 'song') } : {}),
      run: async () => {
        if (Array.isArray(t)) {
          let n;
          try { n = await call('plex_playlist_add_many', { key: p.key, keys: t.map((x) => x.key) }); } catch { return; }
          const had = t.length - n;
          if (!n) toast(t.length === 1 ? `"${t[0].title}" is already in ${p.title}.` : `All ${t.length.toLocaleString()} songs are already in ${p.title}.`);
          else toast(`Added ${plural(n, 'song')} to ${p.title}.${had ? ` ${had.toLocaleString()} ${had === 1 ? 'was' : 'were'} already in it.` : ''}`, 'ok');
          if (n) loadPlaylists().then(renderNav).catch(() => {});
          done?.();
          return;
        }
        // (when that can't be found out, it's just added)
        if (await invoke('plex_playlist_has', { key: p.key, trackKey: t.key }).catch(() => false)) { npAlreadyIn(p, t); return; }
        try { await call('plex_playlist_add', { key: p.key, trackKey: t.key }); } catch { return; }
        toast(`Added "${t.title}" to ${p.title}.`, 'ok');
        loadPlaylists().then(renderNav).catch(() => {});
      },
    })),
  ]);
}
// The song is in that playlist already, so it isn't added: this says so, and goes by itself or with a
// tap. In a layout and look of its own (Customize › Pop-ups).
const DUP_MS = 4000;
function npAlreadyIn(p, t) {
  const lay = CUSTOM.popDup;
  const pic = t.art_url || '';
  const cover = `<span class="dup-pic">${pic ? `<img src="${esc(pic)}" alt="">` : ic('tracks')}</span>`;
  const song = esc([t.title, t.artist].filter(Boolean).join(' · '));
  const look = (el) => { el.classList.add('pop', `pop-${CUSTOM.popDupLook}`, 'dup', `dup-${lay}`); popTint(el, pic, CUSTOM.popDupLook); };
  $('.dup-note')?.remove();
  if (lay === 'note') {
    const el = document.createElement('div');
    el.setAttribute('role', 'status');
    el.innerHTML = `${cover}<div class="dup-txt"><b>Already in ${esc(p.title)}</b><small class="ellipsis">${esc(t.title)}</small></div>`;
    look(el);
    document.body.append(el);
    setTimeout(() => el.remove(), DUP_MS);
    el.onclick = () => el.remove();
    return;
  }
  const body = lay === 'plain' ? `<b>Already in this playlist</b><p>"${esc(t.title)}" is already in ${esc(p.title)}.</p>`
    : `${lay === 'sheet' ? '<i class="dup-grip"></i>' : ''}<div class="dup-song">${cover}<div class="dup-txt"><b>${lay === 'sheet' ? 'This song is already' : 'Already'} in ${esc(p.title)}</b><small>${song}</small></div></div>`;
  const m = modal('Already in this playlist', body);
  m.setAttribute('aria-label', 'Already in this playlist');
  look(m);
  S.modal[0].classList.add('dup-behind');
  if (lay === 'sheet') popDrag(m, $('.modal-body', m));
  const shut = () => { if (S.modal?.[1] === m) closeModal(); };
  m.onclick = shut;
  setTimeout(shut, DUP_MS);
}
function npNewPlaylist(t, done = null) {
  const list = Array.isArray(t) ? t : null;
  const m = modal(list ? 'Save as a playlist' : 'New playlist', `<p class="muted" style="margin-top:0">A new Plex playlist ${list ? `with ${list.length === 1 ? `"${esc(list[0].title)}"` : `these ${plural(list.length, 'song')}`}` : `starting with "${esc(t.title)}"`}.</p><input type="text" id="npNewPl" placeholder="Playlist name" style="width:100%">`,
    '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="npNewGo">Create playlist</button>');
  const input = $('#npNewPl', m);
  input.focus();
  const create = async () => {
    const title = input.value.trim();
    if (!title) { input.focus(); return; }
    const b = $('#npNewGo', m);
    if (b.disabled) return;
    b.disabled = true;
    try { await (list ? call('plex_playlist_from', { title, keys: list.map((x) => x.key) }) : call('plex_playlist_new', { title, trackKey: t.key })); } catch { b.disabled = false; return; }
    if (S.modal?.[1] === m) closeModal();
    toast(`Made the playlist "${title}" with ${list ? plural(list.length, 'song') : `"${t.title}"`} in it.`, 'ok');
    done?.();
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
  if (e.target.closest('[data-qsave]')) { npNewPlaylist(npQueueSongs()); return; }
  const row = e.target.closest('[data-qi]');
  if (row && +row.dataset.qi !== P.idx) pickTrack(+row.dataset.qi);
}
// Play order after the current track: with shuffle on, the shuffle order. (Casting, the other
// player shuffles, so then it's just the rest of the queue.) `wrap`: repeating, then from the start.
function npUpNext() {
  const next = [];
  const wrap = [];
  if (P.shuffle && !CAST.on && P.queue.length > 1) next.push(...shuffleUpcoming());
  else if (P.shuffle) P.queue.forEach((_, i) => { if (i !== P.idx) next.push(i); });
  else {
    for (let i = P.idx + 1; i < P.queue.length; i++) next.push(i);
    if (P.repeat === 'all') for (let i = 0; i < P.idx; i++) wrap.push(i);
  }
  return { next, wrap };
}
// The song playing and all that's to come, to save as a playlist (the ones Plex has).
const npQueueSongs = () => { const u = npUpNext(); return [P.idx, ...u.next, ...u.wrap].map((i) => P.queue[i]).filter((t) => /^\d+$/.test(t?.key || '')); };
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
  const { next, wrap } = npUpNext();
  const ours = P.shuffle && !CAST.on && P.queue.length > 1;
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
      ${total ? `<button class="np-qsave" data-qsave>${ic('playlistAdd')}Save as a playlist</button>` : ''}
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
    if (e.touches.length !== 1 || e.target.closest('.seek, input, .np-tabs, .sb-btns')) return;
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
      if (BUILD.on) BUILD.on.follow(dx / $('.np-art', el).clientWidth); // (it's added or skipped)
      else carouselMove(el, g, dx);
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
    } else if (BUILD.on) {
      const [t1, x1] = d.track[0] || [0, 0];
      const [t2, x2] = d.track.at(-1) || [0, 0];
      BUILD.on.letGo(t2 > t1 ? (x2 - x1) / (t2 - t1) / $('.np-art', el).clientWidth : 0, 0.3);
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
  setupPush();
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
/* Bars in the song's colours (Customize › Colours › Cover's colour on): the player bar, or every bar (top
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
   cover it's about. The layout, on a phone: a list; the song (or album…) on top, dragged down to close;
   a small bubble in the middle of the screen; two columns; a strip of icons; or the three used most on top. */
const POP_OWN = { dj: 'popDj', pl: 'popPl', cast: 'popCast' }; // which have a layout of their own (POP.kind, set by who opens one)
const popLayout = () => {
  if (!IS_ANDROID && !NARROW()) return 'list';
  if (POP.kind === 'pick') return CUSTOM.popLayout === 'bubble' ? 'bubble' : 'list'; // a dropdown's choices (pickMenu)
  const own = POP_OWN[POP.kind] && CUSTOM[POP_OWN[POP.kind]];
  return own && own !== 'same' ? own : CUSTOM.popLayout;
};
const popRich = () => popLayout() !== 'list' || ['popLook', 'popSize', 'popRound', 'popIcons', 'popBehind', 'popOpen'].some((k) => CUSTOM[k] !== CUSTOM_DEFAULTS[k]);
// What was tapped last, outside a pop-up (one opened from another's choice stays by the same button).
const POP = { el: null, kind: '', sample: false };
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
  POP.el = e.target.closest?.('button, [role=button]') || e.target;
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
// The cover's colour, for the look that takes it.
function popTint(el, pic, look = CUSTOM.popLook) {
  if (look !== 'color' || !pic) return;
  const tint = (c) => {
    if (!c || c.failed) return;
    const [h, s] = c.auto[1] < 25 && c.more[0] ? c.more[0] : c.auto;
    el.style.setProperty('--ph', String(h));
    el.style.setProperty('--ps', `${s}%`);
  };
  tint(npFound(pic, tint));
}
// A sheet with a layout of its own: only the look, corners and what's behind it.
function popPlain(m, pic) {
  m.classList.add('pop', `pop-${CUSTOM.popLook}`, `popr-${CUSTOM.popRound}`);
  S.modal[0].classList.toggle('clear', CUSTOM.popBehind === 'clear');
  S.modal[0].classList.toggle('pop-blur', CUSTOM.popBehind === 'blur');
  popTint(m, pic);
}
function popDress(el, items) {
  let lay = popLayout();
  // A strip of icons is for a short menu whose choices all have one: else two columns.
  if (lay === 'strip' && el.matches('.ctx-menu')) {
    const [first] = popGroups(el);
    if (first.length > 10 || first.length < 3 || first.some((b) => !$('svg.i:not(.pop-tick), .pop-pic', b))) lay = 'two';
  }
  if (lay === 'quick' && items && popGroups(el)[0].length < 3) lay = 'list';
  const about = popAbout();
  el.classList.add('pop', `pop-${CUSTOM.popLook}`, `popl-${lay}`, `pops-${CUSTOM.popSize}`, `popr-${CUSTOM.popRound}`, `popi-${CUSTOM.popIcons}`);
  // (how it opens: once it's in its place, which is measured first)
  const open = CUSTOM.popOpen === 'auto' ? (lay === 'bubble' ? 'pop' : '') : CUSTOM.popOpen;
  if (open) requestAnimationFrame(() => el.classList.add(`popo-${open}`));
  popTint(el, about?.pic || curTrack()?.art_url || '');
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
  // (the bubble is always one size, so what's chosen now may need scrolling to)
  if (lay === 'bubble') requestAnimationFrame(() => $('button.on', el)?.scrollIntoView({ block: 'nearest' }));
  if (lay === 'strip' && el.matches('.ctx-menu')) {
    // The first choices on the strip; any under a second heading below it.
    const [first, rest, head] = popGroups(el);
    popStrip(first);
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
// Icon strip: the choices as a row of their icons, slid sideways, with the name of the middle one (tapped
// to choose it) under them. Fewer than three: as they are.
function popStrip(btns) {
  if (btns.length < 3) return;
  const W = 62;
  const box = document.createElement('div');
  box.className = 'pop-strip';
  box.innerHTML = '<i></i><div class="pop-turn"></div>';
  const go = document.createElement('button');
  go.className = 'pop-name';
  go.type = 'button';
  btns[0].before(box);
  box.after(go);
  const turn = box.lastElementChild;
  btns.forEach((b) => { const w = document.createElement('div'); w.className = 'pop-w'; b.setAttribute('aria-label', b.textContent.trim()); w.append(b); turn.append(w); });
  const at = () => Math.max(0, Math.min(btns.length - 1, Math.round(turn.scrollLeft / W)));
  // (the name and the line under it, of the one in the middle)
  const name = (i) => { const b = btns[i]; const [n, sub] = [$('.ctx-two > span, .cast-two > b', b), $('small', b)]; go.innerHTML = `<b>${esc(n?.textContent || b.textContent)}</b><small>${esc(sub?.textContent || (b.classList.contains('on') ? 'Chosen now' : ''))}</small>`; };
  let last = btns.findIndex((b) => b.classList.contains('on')); // it starts on the one chosen now, or the middle
  if (last < 0) last = Math.floor((btns.length - 1) / 2);
  name(last);
  requestAnimationFrame(() => {
    turn.scrollLeft = last * W;
    // As tall as the longest name needs, so it holds still as they change.
    let h = 0;
    btns.forEach((b, i) => { name(i); h = Math.max(h, go.offsetHeight); });
    name(last);
    go.style.minHeight = `${h + 1}px`;
  });
  const to = (i) => turn.scrollTo({ left: i * W, behavior: 'smooth' });
  turn.onscroll = () => { const i = at(); if (i !== last) { last = i; name(i); navigator.vibrate?.(3); } };
  turn.addEventListener('wheel', (e) => { if (!e.deltaX) { e.preventDefault(); to(at() + Math.sign(e.deltaY)); } }, { passive: false });
  turn.addEventListener('click', (e) => {
    const i = btns.findIndex((b) => b.contains(e.target));
    if (i < 0 || i === at()) return;
    e.stopPropagation();
    to(i);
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
  const placed = npPlaced('menu').filter((id) => id !== 'format').map((id) => npMenuItem(id, t, anchor));
  if (BUILD.on && !npPlaced('menu').includes('lyrics')) placed.push(npMenuItem('lyrics', t, anchor)); // (its tab isn't there then)
  npMenuAt(anchor, [
    ...(placed.length ? [...placed, '-'] : []),
    ...likeItem(t),
    { icon: 'palette', label: 'Background colour', run: npColorPanel },
    ...((LYR.on || NP.tab === 'lyrics') && LYR.cache.get(lyrKey(t))?.l?.synced ? [{ icon: 'lyrics', label: 'Lyrics timing', hint: lyrShiftWords(lyrShift(t)), run: () => { lyrTiming(t); } }] : []),
    { icon: 'moon', label: 'Sleep timer', hint: sleep, run: () => sleepMenu(anchor) },
    { icon: 'eq', label: 'Equalizer', hint: EQ.on ? eqName() : 'Off', run: () => { closeNowPlaying(); go('eq'); } },
    { icon: 'pulse', label: 'Signal path', hint: P.fallback ? convName() : fmtFormat(t), run: signalPanel },
    ...dlSongItem(t),
    { icon: 'share', label: 'Share', run: () => shareSheet(t) },
    '-',
    ...(album ? [{ icon: 'album', label: 'Go to album', run: () => { closeNowPlaying(); openAlbum(album); } }] : []),
    ...(t.artist ? [{ icon: 'artist', label: 'Go to artist', run: () => { closeNowPlaying(); go(`artist:${t.artist}`); } }] : []),
  ].filter((x, i, a) => x !== '-' || i < a.length - 1));
  const vol = $('#npVol', S.menu?.el);
  if (vol) vol.oninput = (e) => setVolume(e.target.value);
}
// Share the song: its name, and its cover as a picture. Android's share sheet; on Windows, the
// system's share window where the web view has one, else the name is copied.
/* Share: the song's page on the streaming services, looked up while the sheet is open (share.rs);
   a tap sends its link. Where there's no sure match (or no way to ask) the link opens a search for it.
   Holding a service (or a right-click) keeps it at the top.
   The logos are from Simple Icons (simpleicons.org, CC0); the names and marks are their owners'. */
const SHARE_ON = [
  { id: 'spotify', name: 'Spotify', find: true, search: (q) => `https://open.spotify.com/search/${q}`, logo: 'M17.521 17.34c-.24.359-.66.48-1.021.24-2.82-1.74-6.36-2.101-10.561-1.141-.418.122-.779-.179-.899-.539-.12-.421.18-.78.54-.9 4.56-1.021 8.52-.6 11.64 1.32.42.18.479.659.301 1.02zm1.44-3.3c-.301.42-.841.6-1.262.3-3.239-1.98-8.159-2.58-11.939-1.38-.479.12-1.02-.12-1.14-.6-.12-.48.12-1.021.6-1.141C9.6 9.9 15 10.561 18.72 12.84c.361.181.54.78.241 1.2zm.12-3.36C15.24 8.4 8.82 8.16 5.16 9.301c-.6.179-1.2-.181-1.38-.721-.18-.601.18-1.2.72-1.381 4.26-1.26 11.28-1.02 15.721 1.621.539.3.719 1.02.419 1.56-.299.421-1.02.599-1.559.3z', box: '2.6 5.4 18 13.2', w: 24, h: 18 },
  { id: 'apple', name: 'Apple Music', find: true, search: (q) => `https://music.apple.com/us/search?term=${q}`, logo: 'M17.571 10.114v5.712c0 .417-.058.827-.244 1.206-.29.59-.76.962-1.388 1.14-.35.1-.706.157-1.07.173-.95.045-1.773-.6-1.943-1.536a1.88 1.88 0 011.038-2.022c.323-.16.67-.25 1.018-.324.378-.082.758-.153 1.134-.24.274-.063.457-.23.51-.516a.904.904 0 00.02-.193c0-1.815 0-3.63-.002-5.443a.725.725 0 00-.026-.185c-.04-.15-.15-.243-.304-.234-.16.01-.318.035-.475.066-.76.15-1.52.303-2.28.456l-2.325.47-1.374.278c-.016.003-.032.01-.048.013-.277.077-.377.203-.39.49-.002.042 0 .086 0 .13-.002 2.602 0 5.204-.003 7.805 0 .42-.047.836-.215 1.227-.278.64-.77 1.04-1.434 1.233-.35.1-.71.16-1.075.172-.96.036-1.755-.6-1.92-1.544-.14-.812.23-1.685 1.154-2.075.357-.15.73-.232 1.108-.31.287-.06.575-.116.86-.177.383-.083.583-.323.6-.714v-.15c0-2.96 0-5.922.002-8.882 0-.123.013-.25.042-.37.07-.285.273-.448.546-.518.255-.066.515-.112.774-.165.733-.15 1.466-.296 2.2-.444l2.27-.46c.67-.134 1.34-.27 2.01-.403.22-.043.442-.088.663-.106.31-.025.523.17.554.482.008.073.012.148.012.223.002 1.91.002 3.822 0 5.732z', box: '5.4 3.6 12.8 16.6', w: 17, h: 22 },
  { id: 'deezer', name: 'Deezer', find: true, search: (q) => `https://www.deezer.com/search/${q}`, logo: 'M.693 10.024c.381 0 .693-1.256.693-2.807 0-1.55-.312-2.807-.693-2.807C.312 4.41 0 5.666 0 7.217s.312 2.808.693 2.808ZM21.038 1.56c-.364 0-.684.805-.91 2.096C19.765 1.446 19.184 0 18.526 0c-.78 0-1.464 2.036-1.784 5-.312-2.158-.788-3.536-1.325-3.536-.745 0-1.386 2.704-1.62 6.472-.442-1.932-1.083-3.145-1.793-3.145s-1.35 1.213-1.793 3.145c-.242-3.76-.874-6.463-1.628-6.463-.537 0-1.013 1.378-1.325 3.535C6.938 2.036 6.262 0 5.474 0c-.658 0-1.247 1.447-1.602 3.665-.217-1.291-.546-2.105-.91-2.105-.675 0-1.221 2.807-1.221 6.272 0 3.466.546 6.273 1.221 6.273.277 0 .537-.476.736-1.273.32 2.928.996 4.938 1.776 4.938.606 0 1.143-1.204 1.507-3.11.251 3.622.875 6.195 1.602 6.195.46 0 .875-1.023 1.187-2.677C10.142 21.6 11 24 12.004 24c1.005 0 1.863-2.4 2.235-5.822.312 1.654.727 2.677 1.186 2.677.728 0 1.352-2.573 1.603-6.195.364 1.906.9 3.11 1.507 3.11.78 0 1.455-2.01 1.775-4.938.208.797.46 1.273.737 1.273.675 0 1.22-2.807 1.22-6.273-.008-3.457-.553-6.272-1.23-6.272ZM23.307 10.024c.381 0 .693-1.256.693-2.807 0-1.55-.312-2.807-.693-2.807-.381 0-.693 1.256-.693 2.807s.312 2.808.693 2.808Z', box: '0 0 24 24', w: 22, h: 22 },
  { id: 'youtube', name: 'YouTube Music', search: (q) => `https://music.youtube.com/search?q=${q}`, logo: 'M12 1.5A10.5 10.5 0 1 0 12 22.5 10.5 10.5 0 1 0 12 1.5zm0 1.9A8.6 8.6 0 1 1 12 20.6 8.6 8.6 0 1 1 12 3.4zM9.3 7.6v8.8L16.9 12z', box: '0 0 24 24', w: 24, h: 24 },
  { id: 'tidal', name: 'Tidal', search: (q) => `https://tidal.com/search?q=${q}`, logo: 'M12.012 3.992L8.008 7.996 4.004 3.992 0 7.996 4.004 12l4.004-4.004L12.012 12l-4.004 4.004 4.004 4.004 4.004-4.004L12.012 12l4.004-4.004-4.004-4.004zM16.042 7.996l3.979-3.979L24 7.996l-3.979 3.979z', box: '0 3.9 24 16.2', w: 24, h: 16 },
  { id: 'amazon', name: 'Amazon Music', search: (q) => `https://music.amazon.com/search/${q}`, logo: 'M14.8454 9.4083c-1.3907 1.0194-3.405 1.563-5.1424 1.563a9.333 9.333 0 0 1-6.2768-2.3835c-.1313-.117-.0143-.277.1415-.1846a12.693 12.693 0 0 0 6.285 1.6574c1.5384 0 3.2348-.318 4.7917-.9764.2359-.0985.4328.1538.203.324h-.002zm.5784-.6564c-.1784-.2257-1.1753-.1087-1.6225-.0554-.1374.0164-.158-.1026-.0349-.1867.796-.5558 2.0984-.3958 2.2502-.2092.1539.1867-.041 1.4872-.7856 2.1087-.1149.0964-.2236.0451-.1723-.082.1682-.4165.5436-1.3498.3651-1.5754zm-1.5917-4.1702v-.5394c0-.082.0615-.1375.1374-.1375h2.4348c.078 0 .1395.0554.1395.1354v.4636c0 .078-.0656.1805-.1846.3405L15.0997 6.635c.4677-.0102.9641.0595 1.3887.2974.0964.0534.123.1334.1292.2113v.5744c0 .082-.0882.1723-.1784.123a2.8163 2.8163 0 0 0-2.5723.0062c-.0861.0451-.1743-.0451-.1743-.1251v-.5477c0-.0882.002-.238.0902-.3713l1.4626-2.0881h-1.2718c-.078 0-.1415-.0534-.1436-.1354l.002.002zm4.808-.7466c1.0995 0 1.6944.9395 1.6944 2.1333 0 1.1528-.6564 2.0676-1.6943 2.0676-1.079 0-1.6656-.9395-1.6656-2.1087 0-1.1774.5948-2.0922 1.6656-2.0922zm.0062.7713c-.5456 0-.5805.7384-.5805 1.202 0 .4615-.0061 1.4481.5744 1.4481.5743 0 .601-.7958.601-1.282 0-.318-.0144-.6994-.1108-1.001-.082-.2625-.2482-.3671-.4841-.3671zm-6.008 3.3414c-.0493.041-.1395.0451-.1744.0164-.2543-.1949-.4246-.4923-.4246-.4923-.4061.4123-.6954.5374-1.2225.5374-.6215 0-1.1077-.3835-1.1077-1.1486a1.2512 1.2512 0 0 1 .7897-1.2041c.402-.1764.9641-.2072 1.3928-.2564 0 0 .0349-.4615-.0902-.6297a.521.521 0 0 0-.4164-.1908c-.2728 0-.5395.1477-.5928.4328-.0144.082-.0739.1518-.1395.1436L9.945 5.08a.1292.1292 0 0 1-.1108-.1537c.1641-.8657.9498-1.1282 1.6554-1.1282.361 0 .8307.0964 1.1158.3671.359.3344.3262.7795.3262 1.2677v1.1487c0 .3446.1436.4964.279.681.0471.0677.0574.1477-.002.197-.1519.125-.5703.4881-.5703.4881zm-.7467-1.7969v-.16c-.5353 0-1.1015.115-1.1015.7426 0 .318.1662.5333.4513.5333.2051 0 .3938-.1272.5128-.3344.1436-.2564.1374-.4943.1374-.7815zM2.9278 7.948c-.0472.041-.1375.045-.1723.0163-.2544-.1949-.4246-.4923-.4246-.4923-.4082.4123-.6954.5374-1.2226.5374-.6235 0-1.1076-.3835-1.1076-1.1486a1.2512 1.2512 0 0 1 .7897-1.2041c.402-.1764.964-.2072 1.3928-.2564 0 0 .0348-.4615-.0903-.6297a.521.521 0 0 0-.4164-.1908c-.2748 0-.5395.1477-.5928.4328-.0143.082-.0759.1518-.1395.1436L.2345 5.08a.1292.1292 0 0 1-.1087-.1537c.162-.8657.9497-1.1282 1.6553-1.1282.361 0 .8308.0964 1.1159.3671.359.3344.324.7795.324 1.2677v1.1487c0 .3446.1437.4964.279.681.0472.0677.0575.1477-.002.197-.1518.125-.5702.4881-.5702.4881zm-.7446-1.797v-.16c-.5354 0-1.1015.115-1.1015.7426 0 .318.164.5333.4512.5333.2052 0 .3939-.1272.5128-.3344.1436-.2564.1375-.4943.1375-.7815zm2.9127-.3343v2.002a.1379.1379 0 0 1-.1395.1374H4.218a.1374.1374 0 0 1-.1395-.1374v-3.766a.1379.1379 0 0 1 .1395-.1375h.6913a.1374.1374 0 0 1 .1374.1374v.482h.0143c.1805-.4758.519-.6994.9744-.6994.4636 0 .7528.2236.962.6995a1.0523 1.0523 0 0 1 1.0215-.6995c.3118 0 .6502.1272.8574.4143.236.318.1867.7795.1867 1.1857v2.3855c0 .076-.0636.1354-.1436.1354H8.181a.1374.1374 0 0 1-.1334-.1354v-2.004c0-.16.0144-.558-.0205-.7077-.0554-.2564-.2215-.3282-.4369-.3282a.4923.4923 0 0 0-.441.3118c-.076.1908-.0698.5087-.0698.724v2.0041c0 .076-.0635.1354-.1435.1354h-.7385a.1374.1374 0 0 1-.1333-.1354v-2.004c0-.4226.0677-1.042-.4574-1.042-.5334 0-.5128.603-.5128 1.042h.002zm16.8077 2.002a.1374.1374 0 0 1-.1374.1374h-.7405a.1374.1374 0 0 1-.1374-.1374v-3.766a.1374.1374 0 0 1 .1374-.1375h.683c.0821 0 .1396.0636.1396.1067v.5764h.0143c.2051-.517.4964-.7631 1.0092-.7631.3323 0 .6564.119.8636.4451.1928.3036.1928.8123.1928 1.1774V7.837a.1395.1395 0 0 1-.1415.119h-.7426a.1395.1395 0 0 1-.1313-.119V5.552c0-.763-.2933-.7856-.4635-.7856-.197 0-.357.1538-.4246.2953a1.7025 1.7025 0 0 0-.1231.722l.002 2.0349zM.1914 20.0582c-.1271 0-.1907-.0615-.1907-.1907v-4.4491c0-.1272.0636-.1908.1907-.1908H.616c.0616 0 .1129.0144.1477.039.0349.0246.0595.0738.0718.1436l.0575.3035c.6133-.4184 1.2102-.6276 1.7907-.6276.5948 0 .9969.2256 1.2081.6769.6318-.4513 1.2636-.677 1.8954-.677.441 0 .7794.1231 1.0153.3693.236.2502.3549.603.3549 1.0584v3.3538c0 .1271-.0656.1907-.1928.1907h-.5641c-.1272 0-.1928-.0615-.1928-.1907v-3.085c0-.318-.0616-.5539-.1805-.7057-.1231-.1538-.3139-.2297-.5744-.2297-.4677 0-.9353.1436-1.4092.4307a.997.997 0 0 1 .0103.1416v3.448c0 .1272-.0636.1908-.1908.1908H3.297c-.1272 0-.1908-.0615-.1908-.1907v-3.085c0-.318-.0615-.5539-.1825-.7057-.1231-.1538-.3139-.2297-.5744-.2297-.4861 0-.9517.1395-1.399.4205v3.5999c0 .1271-.0615.1907-.1907.1907H.1914zm9.731.1436c-.4533 0-.8-.1272-1.044-.3815-.242-.2544-.3631-.6133-.3631-1.0769v-3.321c0-.1292.0615-.1927.1908-.1927h.564c.1293 0 .1929.0635.1929.1907v3.0215c0 .3425.0656.5948.201.7569.1333.162.3487.242.642.242.4595 0 .923-.1518 1.3887-.4574v-3.565c0-.1272.0615-.1908.1908-.1908h.564c.1293 0 .1929.0636.1929.1908v4.4511c0 .1252-.0636.1887-.1928.1887h-.4103c-.0636 0-.1149-.0123-.1497-.0369-.0349-.0266-.0575-.0738-.0718-.1436l-.0657-.3323c-.5948.437-1.204.6564-1.8297.6564zm5.4399 0c-.5374 0-1.0195-.0882-1.4461-.2666a.3754.3754 0 0 1-.158-.1047c-.0287-.039-.043-.0984-.043-.1805v-.2687c0-.1148.0369-.1723.1148-.1723.0452 0 .1231.0205.238.0575.4225.1333.8615.199 1.3128.199.3138 0 .5517-.0616.7138-.1806.164-.121.244-.2954.244-.523a.4923.4923 0 0 0-.1476-.3734 1.606 1.606 0 0 0-.5415-.285l-.8144-.3037c-.7097-.2605-1.0625-.7056-1.0625-1.3333 0-.4143.16-.7487.484-1.001.3221-.2543.7447-.3815 1.2677-.3815a3.487 3.487 0 0 1 1.2164.2195c.076.0246.1313.0574.1641.0985.0308.041.0472.1025.0472.1846v.2584c0 .1149-.041.1723-.123.1723a.8615.8615 0 0 1-.2216-.0472 3.5495 3.5495 0 0 0-1.0359-.1538c-.6112 0-.919.2072-.919.6195 0 .164.0514.2953.154.3897.1025.0964.3035.201.603.3159l.7466.2872c.3774.1436.6482.318.8144.519.1661.1989.2482.4574.2482.7753 0 .4513-.1682.8102-.5067 1.0769-.3385.2666-.7877.4-1.3497.4v.002zm3.0645-.1436c-.1272 0-.1928-.0615-.1928-.1907v-4.4491c0-.1272.0656-.1908.1928-.1908h.5641c.1272 0 .1928.0636.1928.1908v4.4511c0 .1251-.0656.1887-.1928.1887h-.564zm.2872-5.688c-.1846 0-.3303-.0513-.437-.1559a.558.558 0 0 1-.1579-.4143c0-.1724.0534-.3098.158-.4144a.5907.5907 0 0 1 .4369-.158c.1846 0 .3282.0534.4349.158.1066.1026.1579.242.1579.4144 0 .1702-.0513.3076-.158.4143-.1046.1026-.2502.1559-.4348.1559zm4.002 5.7926c-.7529 0-1.3293-.2133-1.7272-.642-.4-.4307-.599-1.0502-.599-1.8625 0-.8061.2052-1.4318.6175-1.8728.4102-.441.9948-.6625 1.7476-.6625.3446 0 .683.0615 1.0154.1825.0697.0247.119.0554.1477.0944s.043.1026.043.1908v.2564c0 .1271-.041.1907-.123.1907-.0329 0-.082-.0082-.1539-.0287a2.8307 2.8307 0 0 0-.7959-.1128c-.5353 0-.923.1333-1.1589.404s-.3528.6996-.3528 1.2924v.123c0 .5764.119 1.001.359 1.2718.24.2687.6174.404 1.1343.404.2666 0 .5538-.043.8615-.1332.0718-.0206.119-.0288.1436-.0288.082 0 .1251.0636.1251.1908v.2585c0 .082-.0123.1435-.039.1805-.0246.0369-.0759.0718-.1518.1025-.3138.1354-.6769.201-1.0933.201z', box: '0 3.6 24 17', w: 29, h: 21 },
];
const SHARE_FOUND = new Map(); // song and service → its page, or '' when it surely isn't there
const shareFav = () => { const f = localStorage.getItem('mh-share-fav'); return SHARE_ON.some((s) => s.id === f) ? f : 'spotify'; };
// For the copy button: "Title - Artist".
const shareText = (t) => [t.title, t.artist].filter(Boolean).join(' - ');
// For a song's menu.
const shareItem = (t, friend = true) => (t?.title ? [{ icon: 'share', label: 'Share', run: () => shareSheet(t, { friend }) }] : []);

// sample: only to look at (Customize › Pop-ups › Try it): nothing is looked up or sent.
// friend: offer a friend in Plex too (shareSong), for a song in the Plex library.
// An album: { kind: 'album', title, artist, art_url, tracks (how many) }, friend: what shareWithFriend takes.
function shareSheet(t, { sample = false, friend = true } = {}) {
  const what = t.kind === 'album' ? 'album' : 'song';
  if (!sample && what === 'song' && !canShare(t)) friend = false;
  const song = { kind: what, tracks: t.tracks || 0, title: t.title, artist: t.artist || '', album: t.album || '', duration: t.duration || 0 };
  const q = encodeURIComponent(`${t.artist || ''} ${t.title}`.trim().replace(/[‘’]/g, "'").replace(/[“”"]/g, '')); // (plain quotes: a shorter link)
  const pic = t.art_url || S.art.get(t.album_id) || '';
  // Each service: page (undefined while it's looked up, '' not there, null couldn't ask).
  const page = {};
  const asked = {};
  const find = (s) => {
    if (sample) { page[s.id] = s.search(q); return null; }
    const key = JSON.stringify([s.id, what, song.artist, song.title, song.album]);
    if (SHARE_FOUND.has(key)) { page[s.id] = SHARE_FOUND.get(key); return null; }
    const ask = invoke('share_find', { service: s.id, song }).then((u) => {
      // (nothing from Spotify may only mean it isn't connected: ask again next time)
      if (u || s.id !== 'spotify') SHARE_FOUND.set(key, u || '');
      return u || (s.id === 'spotify' ? null : '');
    }, () => null);
    return Promise.race([ask, new Promise((r) => setTimeout(() => r(null), 12000))]).then((u) => { page[s.id] = u; draw(); });
  };
  for (const s of SHARE_ON) if (s.find) asked[s.id] = find(s);
  const looking = (s) => s.find && page[s.id] === undefined;

  const m = modal(`Share ${what}`, '<div class="shr-list"></div>');
  m.classList.add('cast-panel', 'shr', `shr-${CUSTOM.popShare}`); // (its icons: Customize › Pop-ups)
  if (popRich()) popPlain(m, pic);
  const list = $('.shr-list', m);
  let sending = '', copied = false;
  const row = (id, mark, name, hint, { cls = '', busy = false, fav = false } = {}) => `<button class="cast-row ${cls}" data-share="${id}">${mark}<span class="cast-two"><b>${esc(name)}</b><small>${esc(hint)}</small></span>${busy ? '<span class="spinner sm" aria-hidden="true"></span>' : fav ? `${ic('star', 'shr-star')}<span class="sr">Your favourite</span>` : ''}</button>`;
  function draw() {
    if (S.modal?.[1] !== m) return;
    const had = document.activeElement?.closest?.('[data-share]')?.dataset.share;
    const fav = shareFav();
    const order = [...SHARE_ON].sort((a, b) => (b.id === fav) - (a.id === fav));
    const none = !page.spotify && page.apple === '' && page.deezer === '';
    list.innerHTML = `<div class="shr-song">${pic ? `<img src="${esc(pic)}" alt="">` : ''}<span><b>${esc(t.title)}</b><small>${esc([t.artist, t.album].filter(Boolean).join(' · '))}</small></span><button class="iconbtn shr-copy" title="Copy the title and artist" aria-label="Copy the title and artist">${ic(copied ? 'check' : 'copy')}</button></div>
      ${friend ? row('friend', `<span class="shr-m">${ic('users')}</span>`, 'Friend on Plex', 'Adds it to their Plex', { cls: 'shr-top' }) : ''}
      ${order.map((s) => row(s.id, `<span class="shr-m shr-logo"><svg viewBox="${s.box}" width="${s.w}" height="${s.h}" aria-hidden="true"><path d="${s.logo}"/></svg></span>`, s.name, looking(s) ? 'Looking…' : page[s.id] ? `Straight to the ${what}` : 'Opens a search for it', { busy: sending === s.id, fav: s.id === fav })).join('')}
      <p class="muted small shr-note">${none ? 'Not found on Apple Music or Deezer. ' : ''}${matchMedia('(hover: none)').matches ? 'Hold' : 'Right-click'} a service to keep it at the top.</p>`;
    if (had) $(`[data-share="${had}"]`, list)?.focus();
  }
  const send = async (id) => {
    if (sample) { closeModal(); return; }
    if (sending) return;
    if (id === 'friend') { closeModal(); if (friend === true) shareSong(t); else shareWithFriend(friend); return; }
    sending = id;
    const s = SHARE_ON.find((x) => x.id === id);
    if (looking(s)) { draw(); await asked[id]; }
    if (S.modal?.[1] !== m) return; // closed meanwhile
    closeModal();
    shareSend(page[id] || s.search(q), `the ${s.name} link for “${t.title}”`);
  };
  const favour = (id) => {
    if (sample || !SHARE_ON.some((s) => s.id === id)) return;
    localStorage.setItem('mh-share-fav', id);
    navigator.vibrate?.(12);
    draw();
    list.closest('.modal-body').scrollTop = 0;
  };
  // A hold: the click that follows it isn't a choice.
  let timer = 0, held = false, from = null;
  const drop = () => { clearTimeout(timer); timer = 0; };
  list.onpointerdown = (e) => {
    held = false;
    drop();
    const b = e.target.closest('[data-share]');
    if (!b || e.button || b.dataset.share === 'friend') return;
    from = [e.clientX, e.clientY];
    timer = setTimeout(() => { timer = 0; held = true; favour(b.dataset.share); }, 500);
  };
  list.onpointermove = (e) => { if (timer && Math.hypot(e.clientX - from[0], e.clientY - from[1]) > 10) drop(); };
  list.onpointerup = list.onpointercancel = list.onpointerleave = drop;
  list.oncontextmenu = (e) => {
    e.preventDefault();
    const b = e.target.closest('[data-share]');
    if (b && !held && !timer) favour(b.dataset.share);
  };
  list.onclick = (e) => {
    if (held) { held = false; return; }
    if (e.target.closest('.shr-copy')) {
      copyText(shareText(t)).then((ok) => {
        if (!ok) { toast(`Couldn't copy the ${what}'s name.`, 'error'); return; }
        copied = true;
        draw();
        toast(`Copied ${shareText(t)}`, 'ok', 2500);
        setTimeout(() => { copied = false; draw(); }, 2000);
      });
      return;
    }
    const b = e.target.closest('[data-share]');
    if (b) send(b.dataset.share);
  };
  draw();
}
// A service's link, on its own (chats show it with a cover of their own), or a list, to another app.
// `name`: what it is, for the note when it's copied instead.
async function shareSend(text, name) {
  if (IS_ANDROID && window.PlexHubShare) { window.PlexHubShare.share(text, ''); return; }
  if (navigator.share) {
    try {
      await navigator.share({ text });
      return;
    } catch (e) {
      if (e?.name === 'AbortError') return; // closed without sharing
    }
  }
  if (await copyText(text)) toast(`Copied ${name}.`, 'ok', 4000);
  else toast("Couldn't share or copy that.", 'error');
}
// An album. songs: its songs (or a promise of them), for a friend on Plex.
function shareAlbum(a, songs) {
  shareSheet({ kind: 'album', title: a.album, artist: a.artist, art_url: S.art.get(a.id) || '', tracks: a.tracks || 0 },
    { friend: { title: a.album, keys: async () => ((await songs()) || []).map((t) => t.key) } });
}
// A playlist or a mix has no page on the services: its songs as a list of names, or for a friend on Plex.
const SHARE_LIST_MAX = 1000; // (more is too much for other apps to take)
// `keys`: the songs' Plex keys, for a friend on Plex (none: it isn't offered). `sub`: what's in it.
function shareList({ kind, title, pic = '', count = 0, sub = '', songs, keys }) {
  const m = modal(`Share ${kind}`, '<div class="shr-list"></div>');
  m.classList.add('cast-panel', 'shr');
  if (popRich()) popPlain(m, pic);
  const list = $('.shr-list', m);
  let copied = false, busy = false;
  const row = (id, icon, name, hint, cls = '') => `<button class="cast-row ${cls}" data-share="${id}"><span class="shr-m">${ic(icon)}</span><span class="cast-two"><b>${name}</b><small>${hint}</small></span>${busy && id === 'text' ? '<span class="spinner sm" aria-hidden="true"></span>' : ''}</button>`;
  const draw = () => {
    if (S.modal?.[1] !== m) return;
    list.innerHTML = `<div class="shr-song">${pic ? `<img src="${esc(pic)}" alt="">` : ''}<span><b>${esc(title)}</b><small>${esc(sub || (count ? plural(count, 'song') : ''))}</small></span><button class="iconbtn shr-copy" title="Copy the song list" aria-label="Copy the song list">${ic(copied ? 'check' : 'copy')}</button></div>
      ${keys ? row('friend', 'users', 'Friend on Plex', 'A new playlist in their Plex', 'shr-top') : ''}
      ${row('text', 'share', keys ? 'Send the song list' : 'Send the list', 'Titles and artists, as text', keys ? '' : 'shr-top')}`;
  };
  const text = async () => {
    if (busy) return '';
    busy = true;
    draw();
    const all = await Promise.resolve().then(songs).catch(() => null);
    busy = false;
    draw();
    if (S.modal?.[1] !== m) return ''; // closed meanwhile
    if (!all?.length) { toast(all ? 'There are no songs in it.' : "Couldn't get its songs. Try again in a moment.", 'warn'); return ''; }
    const more = all.length - SHARE_LIST_MAX;
    return [title, '', ...all.slice(0, SHARE_LIST_MAX).map((t, i) => `${i + 1}. ${shareText(t)}`), ...(more > 0 ? [`…and ${more} more`] : [])].join('\n');
  };
  list.onclick = async (e) => {
    if (e.target.closest('.shr-copy')) {
      const x = await text();
      if (!x) return;
      if (!(await copyText(x))) { toast("Couldn't copy the song list.", 'error'); return; }
      copied = true;
      draw();
      toast(`Copied the songs of “${title}”`, 'ok', 2500);
      setTimeout(() => { copied = false; draw(); }, 2000);
      return;
    }
    const id = e.target.closest('[data-share]')?.dataset.share;
    if (id === 'friend') { closeModal(); shareWithFriend({ title, keys }); }
    if (id === 'text') {
      const x = await text();
      if (!x) return;
      closeModal();
      shareSend(x, `the songs of “${title}”`);
    }
  };
  draw();
}

/* A link a friend sent: shared to Plexora from another app on the phone (MainActivity.kt), or pasted
   here on a computer (Ctrl+V anywhere, the Search page, or Open a link there), it's read and looked
   for in the library (share_open in core/src/share.rs), to play from there. */
window.plexHubShared = () => {
  if (!LINK.ready) return; // (still starting: init asks when the library's there)
  const text = window.PlexHubShare?.taken?.() || '';
  if (text) linkSheet(text);
};
const LINK = { ready: false };
// The first link of a music service in this text, or ''. (The services share.rs reads.)
const LINK_FROM = /^(open\.spotify\.com|spotify\.link|spotify\.app\.link|(geo\.)?music\.apple\.com|itunes\.apple\.com|deezer\.com|link\.deezer\.com|deezer\.page\.link|(music\.|m\.)?youtube\.com|youtu\.be|(listen\.)?tidal\.com|music\.amazon\..+)$/;
function musicLink(text) {
  for (const u of String(text || '').match(/https?:\/\/[^\s<>"]+/g) || []) {
    try { if (LINK_FROM.test(new URL(u).hostname.replace(/^www\./, ''))) return u; } catch { /* not one */ }
  }
  return '';
}
// Ctrl+V anywhere but in a box to type in: a music link that was copied opens.
document.addEventListener('paste', (e) => {
  if (!LINK.ready || S.modal || S.drawer || e.target.closest?.('input, textarea, [contenteditable]')) return;
  const link = musicLink(e.clipboardData?.getData('text'));
  if (!link) return;
  e.preventDefault();
  closeMenu();
  linkSheet(link);
});
// Open a link: a box to paste it in.
function linkAsk() {
  if (needLibrary()) return;
  const m = modal('Open a music link', `<input type="text" inputmode="url" id="lkUrl" placeholder="https://…" aria-label="Link" autocomplete="off" autocapitalize="off" spellcheck="false" style="width:100%">
    <p class="muted small" id="lkSay" role="status" style="margin:10px 0 0">Paste a link a friend sent, to a song, an album or a playlist, and play it from your own library. Ctrl+V anywhere in Plexora does the same.</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="lkGo">Open</button>');
  const input = $('#lkUrl', m);
  const open = () => {
    const link = musicLink(input.value);
    if (link) { closeModal(); linkSheet(link); return; }
    if (input.value.trim()) $('#lkSay', m).textContent = 'That isn\'t a link from Spotify, Apple Music, Deezer, YouTube Music or Tidal.';
    input.focus();
  };
  $('#lkGo', m).onclick = open;
  input.onkeydown = (e) => { if (e.key === 'Enter') open(); };
  input.addEventListener('paste', () => setTimeout(() => { if (musicLink(input.value)) open(); }));
  input.focus();
}
function linkSheet(text) {
  const url = (text.match(/https?:\/\/[^\s<>"]+/) || [''])[0].replace(/[).,!?]+$/, '');
  if (!url) { toast('There\'s no link in what was shared. Share a song, an album or a playlist from a music app.', 'warn', 7000); return; }
  if (needLibrary()) return;
  if (NP.open) closeNowPlaying();
  const m = modal('Find in your library', '<div class="shr-list"><p class="muted shr-wait"><span class="spinner sm"></span>Reading the link…</p></div>');
  m.classList.add('cast-panel', 'shr', 'lnk');
  if (popRich()) popPlain(m, '');
  const list = $('.shr-list', m);
  const here = () => S.modal?.[1] === m;
  const row = (go, icon, name, hint, cls = '') => `<button class="cast-row ${cls}" data-go="${go}"><span class="shr-m">${ic(icon)}</span><span class="cast-two"><b>${esc(name)}</b>${hint ? `<small>${esc(hint)}</small>` : ''}</span></button>`;
  invoke('share_open', { link: url }).then((x) => {
    if (!here()) return;
    if (x.kind === 'playlist') { linkList(m, list, x, url); return; }
    const album = x.kind === 'album';
    const wish = { kind: album ? 'album' : 'song', title: x.title, artist: x.artist, album: x.album, duration: x.duration, tracks: x.tracks, cover: x.cover, url };
    const own = album ? x.albums.map((id) => S.albumById.get(id)).filter(Boolean) : x.songs;
    const first = own[0];
    const pic = (first && S.art.get(album ? first.id : first.album_id)) || x.cover;
    const from = SHARE_ON.find((s) => s.id === x.service)?.name || '';
    const songHint = (t) => [t.album, t.duration ? fmtDur(t.duration) : ''].filter(Boolean).join(' · ');
    list.innerHTML = `<div class="shr-song">${pic ? `<img src="${esc(pic)}" alt="">` : ''}<span><b>${esc(first ? (album ? first.album : first.title) : x.title)}</b><small>${esc([first?.artist || x.artist, album ? '' : first?.album || x.album].filter(Boolean).join(' · '))}</small></span></div>
      <p class="shr-verdict" role="status">${first ? `You have this ${album ? 'album' : 'song'}` : `This ${album ? 'album' : 'song'} isn't in your library`}</p>
      ${first ? `${row('play', 'play', 'Play', '', 'shr-top')}${row('next', 'next', 'Play next')}${row('queue', 'queue', 'Add to queue')}${row('album', 'album', album ? 'Open album' : 'Go to album', album ? '' : first.album)}` : ''}
      ${!first && x.title ? (isWish(wish) ? row('wish', 'check', 'On your Wishlist', 'See the list', 'shr-top') : row('save', 'bookmark', 'Save for later', 'On your Wishlist, which tells you when you have it', 'shr-top')) : ''}
      ${!first && x.others?.length ? `<p class="shr-sub">Other versions you have</p>${x.others.map((t, i) => row(`o${i}`, 'play', t.title, songHint(t))).join('')}` : ''}
      ${!first && x.library_artist ? row('artist', 'artist', `More by ${x.library_artist}`, 'In your library') : ''}
      ${!first ? row('open', 'globe', from ? `Open in ${from}` : 'Open the link', '') : ''}`;
    const one = (t, mode) => playAlbum(t.album_id, mode, mode === 'play' ? { startPath: t.path } : { onlyPath: t.path });
    list.onclick = (e) => {
      const go2 = e.target.closest('[data-go]')?.dataset.go;
      if (!go2) return;
      closeModal();
      if (go2 === 'open') invoke('open_path', { path: url }).catch((e2) => toast(String(e2), 'error', 7000));
      else if (go2 === 'save') wishAdd([wish]);
      else if (go2 === 'wish') go('wishlist');
      else if (go2 === 'artist') go(`artist:${x.library_artist}`);
      else if (go2 === 'album') openAlbum(album ? first.id : first.album_id);
      else if (/^o\d/.test(go2)) one(x.others[+go2.slice(1)], 'play');
      else if (album) playAlbum(first.id, go2);
      else one(first, go2);
    };
  }, (e) => {
    if (!here()) return;
    const why = String(e).replace(/^Error: /, '');
    list.innerHTML = `<p class="shr-verdict" role="status">${esc(why)}${/[.?!]$/.test(why) ? '' : '.'}</p>${/your library/.test(why) ? '' : '<p class="muted small shr-note">Links to songs and albums on Spotify, Apple Music, Deezer, YouTube Music and Tidal work, and playlists on Spotify, Apple Music and Deezer.</p>'}`;
  });
}
// A friend's playlist: which of its songs you have (to play, or to keep as a Plex playlist), and the
// ones you don't (for the wishlist).
function linkList(m, list, x, url) {
  const have = x.items.filter((i) => i.song);
  const miss = x.items.filter((i) => !i.song);
  const from = SHARE_ON.find((s) => s.id === x.service)?.name || '';
  const wishOf = (i) => ({ kind: 'song', title: i.title, artist: i.artist, album: i.album, duration: i.duration, cover: i.cover, url: i.url || url });
  const cut = x.service === 'spotify' && x.items.length >= 100 ? 'Spotify shows other apps only the first 100 songs of a playlist.'
    : x.tracks > x.items.length ? `${from} showed only ${x.items.length} of its ${x.tracks.toLocaleString()} songs.` : '';
  const keys = have.map((i) => i.song.key).filter(Boolean);
  const btn = (go2, icon, name, hint, cls = '') => `<button class="cast-row ${cls}" data-go="${go2}"><span class="shr-m">${ic(icon)}</span><span class="cast-two"><b>${esc(name)}</b>${hint ? `<small>${esc(hint)}</small>` : ''}</span></button>`;
  const two = (i) => `<span class="cast-two"><b>${esc(i.title)}</b><small>${esc(i.artist)}</small></span>`;
  const paint = () => {
    const left = miss.filter((i) => !isWish(wishOf(i)));
    list.innerHTML = `<div class="shr-song">${x.cover ? `<img src="${esc(x.cover)}" alt="">` : ''}<span><b>${esc(x.title)}</b><small>${esc([x.artist, from, plural(x.items.length, 'song')].filter(Boolean).join(' · '))}</small></span></div>
      <p class="shr-verdict" role="status">${!have.length ? 'None of its songs are in your library' : !miss.length ? 'You have every song' : `You have ${have.length} of ${x.items.length} songs`}</p>
      ${cut ? `<p class="muted small shr-note lnk-cut">${esc(cut)}</p>` : ''}
      ${have.length ? btn('play', 'play', miss.length ? 'Play the ones you have' : 'Play', '', 'shr-top') : ''}
      ${keys.length ? btn('keep', 'playlistAdd', 'Make a Plex playlist', `With the ${plural(keys.length, 'song')} you have`) : ''}
      ${!miss.length ? '' : left.length ? btn('save', 'bookmark', miss.length === 1 ? 'Save the missing song' : 'Save the missing songs', `${left.length} for your Wishlist`) : btn('wish', 'check', 'The missing songs are on your Wishlist', 'See the list')}
      ${btn('open', 'globe', from ? `Open in ${from}` : 'Open the link', '')}
      ${miss.length ? `<p class="shr-sub">Not in your library (${miss.length})</p>${miss.map((i, n) => { const on = isWish(wishOf(i)); return `<div class="lnk-t">${two(i)}<button class="iconbtn ${on ? 'on' : ''}" data-w="${n}" aria-pressed="${on}" title="${on ? 'On your Wishlist' : 'Save for later'}" aria-label="${esc(`${on ? 'Take off your Wishlist' : 'Save for later'}: ${i.title}`)}">${ic(on ? 'check' : 'bookmark')}</button></div>`; }).join('')}` : ''}
      ${have.length ? `<p class="shr-sub">In your library (${have.length})</p>${have.map((i, n) => `<button class="lnk-t" data-p="${n}">${two(i)}${ic('play')}</button>`).join('')}` : ''}`;
  };
  paint();
  list.onclick = (e) => {
    const b = e.target.closest('[data-go], [data-w], [data-p]');
    if (!b) return;
    if (b.dataset.w) { // stays open: there may be more to pick
      const w = wishOf(miss[+b.dataset.w]);
      if (isWish(w)) wishDrop([wishId(w)]); else wishAdd([w], true);
      const body = $('.modal-body', m);
      const at = body?.scrollTop;
      paint();
      if (body) body.scrollTop = at;
      $(`[data-w="${b.dataset.w}"]`, list)?.focus({ preventScroll: true });
      return;
    }
    closeModal();
    const songs = have.map((i) => i.song);
    if (b.dataset.p) hsPlaySongs(songs, +b.dataset.p);
    else if (b.dataset.go === 'play') hsPlaySongs(songs, 0);
    else if (b.dataset.go === 'keep') listSave(x.title, keys, miss.length ? `The ${miss.length === 1 ? 'one' : miss.length} you don't have ${miss.length === 1 ? 'is' : 'are'} left out.` : '');
    else if (b.dataset.go === 'save') wishAdd(miss.map(wishOf));
    else if (b.dataset.go === 'wish') go('wishlist');
    else invoke('open_path', { path: url }).catch((e2) => toast(String(e2), 'error', 7000));
  };
}

/* ---------- the wishlist ----------
   Songs and albums from friends' links that aren't in the library, kept on this device: { id, kind,
   title, artist, album, duration, tracks, cover, url, at, on, have }. `at` orders them, `on` is when
   it was last put on, `have` is where the library has it
   now ({ song } or { album }), looked up at start, when the library changes and on the page. */
const wishId = (w) => [w.kind === 'album' ? 'album' : 'song', w.title, w.artist].map((x) => String(x || '').trim().toLowerCase()).join('|');
// sel: the ids picked while selecting (null: not selecting). drag: a row is being swiped.
const WISH = { list: [], busy: false, again: false, sel: null, drag: false, touchAt: 0, quiet: 0, q: '', hits: null, seq: 0, asked: false };
try {
  const p = JSON.parse(localStorage.getItem('mh-wish') || '[]');
  if (Array.isArray(p)) WISH.list = p.filter((w) => w && typeof w.title === 'string' && w.title).map((w) => ({ ...w, id: wishId(w) }));
} catch { /* none yet */ }
const isWish = (w) => { const id = wishId(w); return WISH.list.some((x) => x.id === id); };
function wishSave() {
  try { localStorage.setItem('mh-wish', JSON.stringify(WISH.list)); } catch { toast('There\'s no room left to keep your Wishlist on this device.', 'warn', 7000); }
  wishWatch();
  wishPush();
}
/* The same list on your other devices (off until turned on): kept in your Plex account too
   (core/src/wishbox.rs). Every device puts its own list and the kept one together, whichever was
   changed last counting for each thing on it, and writes back what that makes. What's taken off is
   remembered for a while (WSYNC.gone: id -> when), so it comes off the others as well. */
const WSYNC = { gone: {}, set: '', busy: false, again: false, last: '' };
try {
  WSYNC.set = localStorage.getItem('mh-wish-sync') || ''; // '1' on, '0' turned off here, '' not chosen
  WSYNC.gone = JSON.parse(localStorage.getItem('mh-wish-gone') || '{}') || {};
} catch { /* off */ }
const WISH_GONE_FOR = 180 * 864e5;
const wishOn = (w) => +w.on || +w.at || 0;
function wishSyncSet(v) {
  WSYNC.set = v;
  if (v !== '1') WSYNC.gone = {};
  WSYNC.last = '';
  try { localStorage.setItem('mh-wish-sync', v); localStorage.setItem('mh-wish-gone', JSON.stringify(WSYNC.gone)); } catch { /* this session */ }
  wishBell();
}
// This device's list as it's kept, always written the same way so two that match compare equal.
// `lean`: without covers and links, for a list too long to keep with them.
function wishPack(lean) {
  const w = [...WISH.list].sort((a, b) => (a.id < b.id ? -1 : 1)).map((x) => [x.kind === 'album' ? 1 : 0, x.title, x.artist || '', x.album || '', Math.round(+x.duration || 0), +x.tracks || 0, +x.at || 0, wishOn(x), ...(lean ? [] : [x.cover || '', x.url || ''])]);
  const g = Object.fromEntries(Object.entries(WSYNC.gone).sort(([a], [b]) => (a < b ? -1 : 1)));
  return JSON.stringify({ v: 1, lean: lean ? 1 : 0, w, g });
}
// Puts the kept list into this one. True when that changed anything here.
function wishMerge(kept) {
  const web = (u) => (/^https?:\/\//.test(u || '') ? String(u) : '');
  const now = Date.now();
  let changed = false;
  for (const [id, at] of Object.entries(kept?.g || {})) if (+at > (WSYNC.gone[id] || 0)) WSYNC.gone[id] = +at;
  const mine = new Map(WISH.list.map((w) => [w.id, w]));
  for (const x of Array.isArray(kept?.w) ? kept.w : []) {
    if (!Array.isArray(x) || typeof x[1] !== 'string' || !x[1]) continue;
    const w = { kind: x[0] ? 'album' : 'song', title: x[1], artist: String(x[2] || ''), album: String(x[3] || ''), duration: +x[4] || 0, tracks: +x[5] || 0, at: +x[6] || now, on: +x[7] || 0, cover: web(x[8]), url: web(x[9]), have: null };
    w.id = wishId(w);
    const had = mine.get(w.id);
    if (!had) { mine.set(w.id, w); changed = true; continue; }
    had.on = Math.max(wishOn(had), w.on);
    had.at = Math.max(had.at || 0, w.at);
    for (const k of ['cover', 'url', 'album', 'duration', 'tracks']) if (!had[k] && w[k]) { had[k] = w[k]; changed = true; }
  }
  for (const [id, at] of Object.entries(WSYNC.gone)) {
    const w = mine.get(id);
    if (w && wishOn(w) > at) delete WSYNC.gone[id];
    else if (w) { mine.delete(id); changed = true; }
    if (at < now - WISH_GONE_FOR) delete WSYNC.gone[id];
  }
  WISH.list = [...mine.values()].sort((a, b) => (b.at || 0) - (a.at || 0));
  return changed;
}
// Reads the kept list, puts them together and writes it back. `create`: starts keeping it. True when done.
async function wishSync(create = false) {
  if ((WSYNC.set !== '1' && !create) || !S.settings?.plex?.server_url) return false;
  if (WSYNC.busy) { WSYNC.again = true; return false; }
  WSYNC.busy = true;
  try {
    const got = await invoke('wish_box_read');
    if (WSYNC.set !== '1' && !create) return false; // turned off meanwhile
    if (got == null && !create) {
      wishSyncSet('');
      toast('Your Wishlist isn\'t shared between your devices any more: its playlist was deleted from Plex. The list stays here.', 'info', 9000);
      return false;
    }
    let kept = null;
    try { kept = got == null ? null : JSON.parse(got); } catch { /* unreadable: this device's list instead */ }
    if (kept?.v > 1) throw new Error('It was changed by a newer Plexora. Update this one.');
    if (WISH.drag) { WSYNC.again = true; return false; }
    const changed = wishMerge(kept);
    try {
      localStorage.setItem('mh-wish', JSON.stringify(WISH.list));
      localStorage.setItem('mh-wish-gone', JSON.stringify(WSYNC.gone));
    } catch { /* this session */ }
    if (changed) { wishWatch(); wishDraw(); wishCheck(); }
    const lean = !!kept?.lean;
    let mine = wishPack(lean);
    if (mine !== got) {
      const put = (list) => invoke('wish_box_write', { list, create });
      let there;
      try { there = await put(mine); } catch (e) {
        if (lean) throw e;
        mine = wishPack(true);
        there = await put(mine);
      }
      if (!there) { wishSyncSet(''); return false; }
    }
    WSYNC.last = mine;
    return true;
  } finally {
    WSYNC.busy = false;
    if (WSYNC.again) { WSYNC.again = false; setTimeout(wishSyncQuiet, 1500); }
  }
}
// (a server that doesn't answer: it's tried again at the next change, or when Plexora is next opened)
const wishSyncQuiet = () => wishSync().catch(() => false);
const wishPush = debounce(() => {
  if (WSYNC.set === '1' && wishPack(false) !== WSYNC.last && wishPack(true) !== WSYNC.last) wishSyncQuiet();
}, 1500);
document.addEventListener('visibilitychange', () => { if (!document.hidden) wishSyncQuiet(); });
// At start: another of your devices has turned it on, and nothing was chosen here yet.
async function wishSyncStart() {
  if (WSYNC.set === '1') { wishSyncQuiet(); return; }
  if (WSYNC.set || !S.settings?.plex?.server_url) return;
  try {
    if (await invoke('wish_box_read') == null) return;
    wishSyncSet('1');
    if (await wishSync()) toast('Your Wishlist is now the same here as on your other devices.', 'ok', 7000, { label: 'See', run: () => go('wishlist') });
  } catch { /* next start */ }
}
function wishSyncTap() {
  if (WSYNC.set === '1') {
    const m = modal('Same Wishlist everywhere', `<p style="margin-top:0">It's on. This Wishlist is kept the same on every device where you use Plexora with this Plex account.</p>
      <p class="muted" style="margin-bottom:0">Turning it off everywhere deletes the "Plexora Wishlist" playlist from Plex. Each device keeps the list it has now.</p>`,
    '<button class="btn ghost" id="wsyAll">Turn off everywhere</button><button class="btn ghost" id="wsyHere">Turn off here</button><button class="btn primary" data-close>Done</button>');
    $('#wsyHere', m).onclick = () => { wishSyncSet('0'); closeModal(); toast('This device keeps its own Wishlist now.', 'ok', 4000); };
    $('#wsyAll', m).onclick = async () => {
      try { await call('wish_box_end'); } catch { return; }
      wishSyncSet('');
      closeModal();
      toast('Every device keeps its own Wishlist now.', 'ok', 5000);
    };
    return;
  }
  const m = modal('Same Wishlist everywhere?', `<p style="margin-top:0">What you save or take off on one device changes on the others too. They join in by themselves the next time Plexora is opened there.</p>
    <p class="muted" style="margin-bottom:0">Your list is kept in your own Plex, in a playlist named "Plexora Wishlist". Plexora hides it, but you will see it in Plexamp and other Plex apps, with one song in it. Leave it there: deleting it turns this off.</p>`,
  '<button class="btn ghost" data-close>Not now</button><button class="btn primary" id="wsyOn">Turn on</button>');
  $('#wsyOn', m).onclick = async (e) => {
    const b = e.currentTarget;
    b.disabled = true;
    try {
      if (!await wishSync(true)) throw new Error('Try again in a moment.');
      wishSyncSet('1');
      closeModal();
      toast('Your Wishlist is kept the same on all your devices.', 'ok', 5000);
    } catch (err) {
      b.disabled = false;
      toast(`Couldn't share your Wishlist. ${String(err).replace(/^Error: /, '')}`, 'error', 9000);
    }
  };
}
/* Told by a notification when something turns up (Android, with Plexora closed too): WishJob.kt looks
   every few hours, by the list kept for it here. Off until the bell on the page is tapped. */
const canWishTell = () => IS_ANDROID && !!window.PlexHubNotify;
const wishTell = () => { try { return canWishTell() && localStorage.getItem('mh-wish-tell') === '1'; } catch { return false; } };
const wishTelling = () => wishTell() && window.PlexHubNotify.state() === 'granted';
function wishWatch() {
  if (!wishTell()) return;
  const wait = WISH.list.filter((w) => !w.have).map((w) => ({ id: w.id, kind: w.kind, title: w.title, artist: w.artist || '', album: w.album || '', duration: +w.duration || 0, tracks: +w.tracks || 0 }));
  invoke('wish_watch', { list: wait }).catch(() => {});
  window.PlexHubNotify.wish(wait.length > 0);
}
function wishTellSet(on) {
  try { localStorage.setItem('mh-wish-tell', on ? '1' : '0'); } catch { return; }
  if (!on) window.PlexHubNotify.wish(false);
  else wishWatch();
  wishBell();
}
function wishBellTap() {
  if (wishTelling()) { wishTellSet(false); toast('No more notifications about your Wishlist.', 'ok', 4000); return; }
  wishTellSet(true);
  if (window.PlexHubNotify.state() === 'granted') wishTold();
  else { WISH.asked = true; window.PlexHubNotify.ask(); }
}
const wishTold = () => toast('You get a notification when something on your Wishlist is in your library. Plexora looks every few hours.', 'ok', 6000);
// Android's answer, or notifications switched in the phone's settings (MainActivity.kt).
window.plexHubNotify = (state) => {
  if (WISH.asked) {
    WISH.asked = false;
    if (state === 'granted') wishTold();
    else { wishTellSet(false); toast('Android isn\'t letting Plexora show notifications. Tap the bell again to open its settings.', 'warn', 7000); }
  }
  wishBell();
};
function wishBell() {
  const y = $('#wfSync');
  if (y) {
    y.classList.toggle('on', WSYNC.set === '1');
    y.setAttribute('aria-pressed', WSYNC.set === '1');
    y.title = WSYNC.set === '1' ? 'The same on all your devices' : 'Keep it the same on all your devices';
  }
  const b = $('#wfBell');
  if (!b) return;
  const on = wishTelling();
  b.classList.toggle('on', on);
  b.setAttribute('aria-pressed', on);
  b.title = on ? 'Notifications are on' : 'Tell me when something turns up';
}
// When something is put on: now, and in any case after it was last taken off (clocks differ).
const wishStamp = (id) => Math.max(Date.now(), (WSYNC.gone[id] || 0) + 1);
function wishAdd(items, quiet = false) {
  const fresh = [];
  for (const w of items) if (!isWish(w) && !fresh.some((x) => x.id === wishId(w))) fresh.push({ ...w, id: wishId(w), at: Date.now(), on: wishStamp(wishId(w)), have: null });
  if (!fresh.length) return;
  WISH.list = [...fresh, ...WISH.list];
  wishSave();
  if (!quiet) toast(`${fresh.length === 1 ? `"${fresh[0].title}" is` : `${plural(fresh.length, 'song')} are`} on your Wishlist.`, 'ok', 5000, { label: 'See', run: () => go('wishlist') });
}
function wishDrop(ids, undo = false) {
  const before = WISH.list;
  const gone = before.filter((w) => ids.includes(w.id));
  WISH.list = before.filter((w) => !ids.includes(w.id));
  if (WSYNC.set === '1') {
    for (const w of gone) WSYNC.gone[w.id] = Math.max(Date.now(), wishOn(w) + 1);
    try { localStorage.setItem('mh-wish-gone', JSON.stringify(WSYNC.gone)); } catch { /* this session */ }
  }
  wishSave();
  if (undo && gone.length) {
    toast(gone.length === 1 ? `"${gone[0].title}" is off your Wishlist.` : `${gone.length} are off your Wishlist.`, 'ok', 6000, { label: 'Undo', run: () => {
      WISH.list = [...WISH.list, ...gone.filter((g) => !WISH.list.some((w) => w.id === g.id)).map((g) => ({ ...g, on: wishStamp(g.id) }))].sort((a, b) => b.at - a.at);
      wishSave();
      wishDraw();
    } });
  }
}
// Which of them the library has now. Says so when something has turned up.
async function wishCheck() {
  if (!WISH.list.length || S.source === 'none') return;
  if (WISH.busy) { WISH.again = true; return; }
  WISH.busy = true;
  try {
    const asked = WISH.list.slice();
    const got = await invoke('share_have', { items: asked.map((w) => ({ kind: w.kind, title: w.title, artist: w.artist || '', album: w.album || '', duration: +w.duration || 0, tracks: +w.tracks || 0 })) });
    if (!Array.isArray(got)) return;
    const found = [];
    asked.forEach((w, i) => {
      const g = got[i];
      const have = g?.album ? { album: g.album } : g?.song ? { song: g.song } : null;
      if (have && !w.have) found.push(w);
      w.have = have;
    });
    wishSave();
    wishDraw();
    const mine = found.filter((w) => WISH.list.includes(w));
    if (mine.length && S.route !== 'wishlist') {
      toast(mine.length === 1 ? `"${mine[0].title}" from your Wishlist is in your library now.` : `${mine.length} from your Wishlist are in your library now.`, 'ok', 9000, { label: 'See', run: () => go('wishlist') });
    }
  } catch { /* Plex isn't answering: next time */ } finally {
    WISH.busy = false;
    if (WISH.again) { WISH.again = false; wishCheck(); }
  }
}
function viewWish() {
  WISH.sel = null;
  WISH.drag = false;
  WISH.q = '';
  WISH.hits = null;
  WISH.seq++;
  view().innerHTML = `<div class="wish-find" id="wishFind"><label class="wf-box">${ic('search')}<input type="search" id="wfQ" placeholder="Find music to save" aria-label="Find music to save" autocomplete="off" autocapitalize="off" spellcheck="false" enterkeyhint="search"></label>
      ${S.settings?.plex?.server_url ? `<button class="iconbtn wf-bell" id="wfSync" aria-label="Same on all your devices">${ic('sync')}</button>` : ''}
      ${canWishTell() ? `<button class="iconbtn wf-bell" id="wfBell" aria-label="Notifications">${ic('bell')}</button>` : ''}</div>
    <div id="wishHits" aria-live="polite"></div><div id="wish"></div>`;
  let wait = 0;
  const q = $('#wfQ');
  q.oninput = () => { clearTimeout(wait); WISH.q = q.value.trim(); if (!WISH.q) wishFind(); else wait = setTimeout(wishFind, 450); };
  q.onkeydown = (e) => { if (e.key === 'Enter') { clearTimeout(wait); q.blur(); wishFind(); } };
  if ($('#wfBell')) $('#wfBell').onclick = wishBellTap;
  if ($('#wfSync')) $('#wfSync').onclick = wishSyncTap;
  wishSyncQuiet();
  wishBell();
  wishSwipe($('#wish'));
  wishDraw();
  wishCheck();
}
// Looks up what's typed in a music service's catalogue (share_search in core/src/share.rs), to save.
async function wishFind() {
  const q = WISH.q;
  const my = ++WISH.seq;
  if (/^https?:\/\//.test(q)) { wishFindEnd(); linkSheet(q); return; } // a link pasted there
  WISH.hits = q ? { q, busy: true, list: WISH.hits?.list || [] } : null;
  wishHits();
  if (!q) return;
  let next;
  try { next = { q, list: await invoke('share_search', { q }) || [] }; } catch (e) { next = { q, list: [], error: String(e).replace(/^Error: /, '') }; }
  if (my !== WISH.seq || S.route !== 'wishlist') return;
  WISH.hits = next;
  wishHits();
}
// Back to the list.
function wishFindEnd() {
  WISH.seq++;
  WISH.q = '';
  WISH.hits = null;
  if ($('#wfQ')) $('#wfQ').value = '';
  wishHits();
}
function wishHits() {
  const box = $('#wishHits');
  if (!box) return;
  const h = WISH.hits;
  $('#wish').hidden = !!h;
  if (!h) { box.innerHTML = ''; wishDraw(); return; }
  if (!h.list.length) {
    box.innerHTML = h.busy ? '<p class="muted wf-note"><span class="spinner sm"></span>Looking…</p>'
      : `<p class="muted wf-note">${h.error ? `Couldn't look that up. ${esc(h.error)}` : `Nothing found for "${esc(h.q)}".`}</p>`;
    return;
  }
  const row = (f, i) => {
    const have = f.have?.album || f.have?.song;
    const on = !have && isWish(f);
    const sub = [f.kind === 'song' ? f.album : f.tracks ? plural(f.tracks, 'song') : '', f.duration ? fmtDur(f.duration) : ''].filter(Boolean).join(' · ');
    return `<div class="sr-song" data-h="${i}" tabindex="0" role="button" aria-label="${esc(`${f.title}, ${f.artist}. ${have ? 'In your library' : on ? 'On your Wishlist' : 'Save'}`)}"><div class="cover">${f.cover ? `<img src="${esc(f.cover)}" alt="" loading="lazy">` : `<span class="ph">${ic('tracks')}</span>`}</div>
      <div class="sr-t"><b class="ellipsis">${esc(f.title)}</b><small class="ellipsis">${esc([f.artist, sub].filter(Boolean).join(' · '))}</small></div>
      ${have ? '<span class="wf-have">In your library</span>' : `<span class="wf-save ${on ? 'on' : ''}">${ic(on ? 'check' : 'plus')}</span>`}</div>`;
  };
  const part = (kind, name) => { const l = h.list.map((f, i) => [f, i]).filter(([f]) => f.kind === kind); return l.length ? `<div class="wish-h"><h2>${name}</h2></div><div class="sr-songs">${l.map(([f, i]) => row(f, i)).join('')}</div>` : ''; };
  box.innerHTML = part('album', 'Albums') + part('song', 'Songs');
  box.classList.toggle('busy', !!h.busy);
  $$('.cover img', box).forEach((i) => { i.onerror = () => { i.outerHTML = `<span class="ph">${ic('tracks')}</span>`; }; });
  box.onclick = (e) => {
    const f = h.list[+e.target.closest('[data-h]')?.dataset.h];
    if (!f) return;
    if (f.have?.album) { openAlbum(f.have.album); return; }
    if (f.have?.song) { openAlbum(f.have.song.album_id); return; }
    if (isWish(f)) wishDrop([wishId(f)]);
    else wishAdd([{ kind: f.kind, title: f.title, artist: f.artist, album: f.album, duration: f.duration, tracks: f.tracks, cover: f.cover, url: f.url }], true);
    const y = $('#main').scrollTop;
    wishTop();
    wishHits();
    $('#main').scrollTop = y;
    $(`[data-h="${h.list.indexOf(f)}"]`, box)?.focus({ preventScroll: true });
  };
  box.onkeydown = (e) => { if (e.key === 'Enter' && e.target.matches('.sr-song')) { e.preventDefault(); e.stopPropagation(); e.target.click(); } };
}
// The list as text: what isn't in the library yet (or all of it, when it all is).
function wishShare() {
  const wait = WISH.list.filter((w) => !w.have);
  const list = wait.length ? wait : WISH.list;
  const albums = list.filter((w) => w.kind === 'album').length;
  shareList({
    kind: 'Wishlist', title: 'My Wishlist', pic: list.find((w) => w.cover)?.cover || '',
    sub: [albums && plural(albums, 'album'), list.length - albums && plural(list.length - albums, 'song')].filter(Boolean).join(', '),
    songs: () => list.map((w) => ({ title: w.title, artist: `${w.artist || ''}${w.kind === 'album' ? ' (album)' : ''}`.trim() })),
  });
}
// The top bar: Select and Clear all, or what's picked and what to do with it.
function wishTop() {
  const n = WISH.sel?.size || 0;
  const all = n === WISH.list.length;
  const actions = !WISH.list.length ? ''
    : WISH.sel ? `<button class="btn ws-b" id="wsAll">${all ? 'None' : 'All'}</button><button class="btn primary" id="wsDrop" ${n ? '' : 'disabled'}>Remove${n ? ` ${n}` : ''}</button><button class="iconbtn" id="wsEnd" title="Stop selecting" aria-label="Stop selecting">${ic('x')}</button>`
      : `<button class="iconbtn" id="wsShare" title="Share your Wishlist" aria-label="Share your Wishlist">${ic('share')}</button><button class="btn ws-b" id="wsSel">Select</button><button class="btn ws-b" id="wsClear">Clear all</button>`;
  topbar({ icon: 'bookmark', title: WISH.sel ? `${n} selected` : 'Wishlist', actions }).classList.add('tb-big'); // (its name shows with the bottom bar too)
  const on = (id, f) => { const b = $(`#${id}`); if (b) b.onclick = f; };
  if ($('#wishFind')) $('#wishFind').hidden = !!WISH.sel;
  on('wsShare', wishShare);
  on('wsSel', () => { if (WISH.hits) wishFindEnd(); wishSelect([]); });
  on('wsEnd', () => wishSelect(null));
  on('wsAll', () => wishSelect(all ? [] : WISH.list.map((w) => w.id)));
  on('wsDrop', () => { const ids = [...WISH.sel]; WISH.sel = null; wishDrop(ids, true); wishDraw(); });
  on('wsClear', () => {
    const m = modal('Clear your Wishlist?', `<p class="muted" style="margin:0">${WISH.list.length === 1 ? 'The one thing on it comes' : `All ${WISH.list.length.toLocaleString()} come`} off. Nothing in your library changes.</p>`,
      '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="wsYes">Clear all</button>');
    $('#wsYes', m).onclick = () => { closeModal(); wishDrop(WISH.list.map((w) => w.id), true); wishDraw(); };
  });
}
// Starts selecting with these picked, or stops (null).
function wishSelect(ids) {
  WISH.sel = ids && new Set(ids);
  wishDraw();
}
// A row swiped sideways comes off the list, as in Up next. A mouse drags it.
function wishSwipe(box) {
  let g = null;
  const start = (x, y, target) => {
    const row = target.closest?.('.sr-song');
    if (g?.on) return;
    // (a touch before may have ended unheard: holding a row draws the list again under the finger)
    g = !row || WISH.sel ? null : { row, x0: x, y0: y, x, on: false, hist: [[performance.now(), x]] };
  };
  // True when the move is ours (the page mustn't scroll).
  const move = (x, y) => {
    if (!g) return false;
    const dx = x - g.x0;
    if (!g.on) {
      if (Math.abs(dx) < 10 && Math.abs(y - g.y0) < 10) return false;
      if (WISH.sel || Math.abs(dx) <= Math.abs(y - g.y0) * 1.2) { g = null; return false; }
      g.on = WISH.drag = true;
    }
    g.x = x;
    g.hist.push([performance.now(), x]);
    if (g.hist.length > 5) g.hist.shift();
    g.row.style.transform = `translateX(${dx}px)`;
    g.row.style.opacity = String(Math.max(0.25, 1 - Math.abs(dx) / Math.max(1, g.row.offsetWidth)));
    return true;
  };
  const end = (cancelled = false) => {
    const d = g;
    g = null;
    if (!d?.on) return;
    WISH.quiet = Date.now() + 400;
    const { row } = d;
    const dx = d.x - d.x0;
    const [t1, x1] = d.hist[0];
    const [t2, x2] = d.hist[d.hist.length - 1];
    const speed = t2 > t1 ? (x2 - x1) / (t2 - t1) : 0; // px per ms
    const out = !cancelled && (Math.abs(dx) > row.offsetWidth * 0.35 || (Math.abs(speed) > 0.6 && Math.abs(dx) > 50 && Math.sign(speed) === Math.sign(dx)));
    row.style.transition = 'transform .18s ease-out, opacity .18s ease-out';
    row.style.transform = out ? `translateX(${dx < 0 ? -110 : 110}%)` : '';
    row.style.opacity = out ? '0' : '';
    if (out) wishDrop([row.dataset.w], true);
    setTimeout(() => {
      if (out) {
        row.style.overflow = 'hidden';
        row.style.height = `${row.offsetHeight}px`;
        void row.offsetHeight;
        row.style.transition = 'height .16s ease, padding .16s ease';
        row.style.height = row.style.paddingTop = row.style.paddingBottom = '0px';
      }
      setTimeout(() => { if (!g?.on) { WISH.drag = false; wishDraw(); } }, out ? 170 : 0);
    }, 190);
  };
  box.addEventListener('touchstart', (e) => {
    WISH.touchAt = Date.now();
    if (e.touches.length !== 1) { end(true); return; }
    start(e.touches[0].clientX, e.touches[0].clientY, e.target);
  }, { passive: true });
  box.addEventListener('touchmove', (e) => { if (move(e.touches[0].clientX, e.touches[0].clientY) && e.cancelable) e.preventDefault(); }, { passive: false });
  box.addEventListener('touchend', () => { WISH.touchAt = Date.now(); end(); });
  box.addEventListener('touchcancel', () => end(true));
  box.addEventListener('mousedown', (e) => {
    if (e.button !== 0 || Date.now() - WISH.touchAt < 800) return;
    start(e.clientX, e.clientY, e.target);
    const mm = (ev) => { if (move(ev.clientX, ev.clientY)) ev.preventDefault(); };
    const mu = () => { window.removeEventListener('mousemove', mm); window.removeEventListener('mouseup', mu); end(); };
    window.addEventListener('mousemove', mm);
    window.addEventListener('mouseup', mu);
  });
  // No click (playing the song) after a swipe.
  box.addEventListener('click', (e) => { if (Date.now() < WISH.quiet) { e.stopPropagation(); e.preventDefault(); } }, true);
}
function wishDraw() {
  const box = $('#wish');
  if (!box || S.route !== 'wishlist' || WISH.drag) return; // (a swipe draws it when it ends)
  if (!WISH.list.length) WISH.sel = null;
  if (WISH.sel) WISH.sel = new Set([...WISH.sel].filter((id) => WISH.list.some((w) => w.id === id)));
  wishTop();
  if (!WISH.list.length) {
    box.innerHTML = `<div class="empty"><div class="art">${ic('bookmark')}</div><h2>Nothing on your Wishlist</h2><p>Look up a song or an album above and save it. ${IS_ANDROID ? 'You can also share a song, album or playlist from a music app to Plexora. If it isn\'t in your library, choose Save for later and it\'s kept here.' : 'Music saved for later from a friend\'s link is kept here.'}</p></div>`;
    return;
  }
  const have = WISH.list.filter((w) => w.have);
  const not = WISH.list.filter((w) => !w.have);
  const albumOf = (w) => w.have?.album || w.have?.song?.album_id || '';
  const row = (w) => {
    const id = albumOf(w);
    const pic = (id && S.art.get(id)) || w.cover;
    const on = WISH.sel?.has(w.id);
    return `<div class="sr-song ${on ? 'on' : ''}" data-w="${esc(w.id)}" tabindex="0" ${WISH.sel ? `role="checkbox" aria-checked="${!!on}"` : 'role="button"'}><div class="cover"${id ? ` data-al="${esc(id)}"` : ''}>${pic ? `<img src="${esc(pic)}" alt="" loading="lazy">` : `<span class="ph">${ic(w.kind === 'album' ? 'album' : 'tracks')}</span>`}</div>
      <div class="sr-t"><b class="ellipsis">${esc(w.title)}</b><small class="ellipsis">${esc([w.kind === 'album' ? 'Album' : '', w.artist].filter(Boolean).join(' · '))}</small></div>
      ${WISH.sel ? `<span class="wish-ck">${on ? ic('check') : ''}</span>` : `<button class="iconbtn" data-more title="More" aria-label="More for ${esc(w.title)}" aria-haspopup="menu">${ic('moreV')}</button>`}</div>`;
  };
  box.innerHTML = `${have.length ? `<div class="wish-h"><h2>In your library now</h2>${WISH.sel ? '' : `<button class="btn" id="wishClear">${have.length === 1 ? 'Take it off' : 'Take these off'}</button>`}</div><div class="sr-songs">${have.map(row).join('')}</div>` : ''}
    ${not.length ? `<div class="wish-h"><h2>Not in your library yet</h2></div><div class="sr-songs">${not.map(row).join('')}</div>` : ''}`;
  $$('.cover img', box).forEach((i) => { i.onerror = () => { i.outerHTML = `<span class="ph">${ic('tracks')}</span>`; }; });
  $$('[data-al]', box).forEach((c) => wantArt(c.dataset.al).then((u) => { if (u && c.isConnected) c.innerHTML = `<img src="${esc(u)}" alt="">`; }));
  if ($('#wishClear')) $('#wishClear').onclick = () => { wishDrop(have.map((w) => w.id), true); wishDraw(); };
  const open = (w) => { if (w.have?.album) openAlbum(w.have.album); else if (w.have?.song) hsPlaySongs([w.have.song]); else return false; return true; };
  const menu = (w, x, y) => {
    const from = SHARE_ON.find((s) => s.id === linkService(w.url))?.name;
    contextMenu(x, y, [
      { head: w.title },
      ...(w.have?.song ? [{ icon: 'play', label: 'Play', run: () => open(w) }] : []),
      ...(albumOf(w) ? [{ icon: 'album', label: w.have.album ? 'Open album' : 'Go to album', run: () => openAlbum(albumOf(w)) }] : []),
      ...(w.url ? [{ icon: 'globe', label: from ? `Open in ${from}` : 'Open the link', run: () => invoke('open_path', { path: w.url }).catch((e) => toast(String(e), 'error', 7000)) }] : []),
      { icon: 'copy', label: 'Copy the title and artist', run: () => navigator.clipboard.writeText([w.title, w.artist].filter(Boolean).join(' - ')).then(() => toast('Copied.', 'ok', 2500), () => toast('Couldn\'t copy it.', 'warn')) },
      '-',
      { icon: 'check', label: 'Select', run: () => wishSelect([w.id]) },
      { icon: 'trash', label: 'Take off the Wishlist', run: () => { wishDrop([w.id], true); wishDraw(); } },
    ]);
  };
  const at = (e) => WISH.list.find((w) => w.id === e.target.closest('[data-w]')?.dataset.w);
  const rowMenu = (e, w) => { const r = (e.target.closest('[data-more]') || e.target.closest('[data-w]')).getBoundingClientRect(); menu(w, r.right - 220, r.bottom); };
  box.onclick = (e) => {
    const w = at(e);
    if (w && WISH.sel) {
      const ids = new Set(WISH.sel);
      if (!ids.delete(w.id)) ids.add(w.id);
      wishSelect(ids);
      $$('.sr-song', box).find((r) => r.dataset.w === w.id)?.focus({ preventScroll: true });
      return;
    }
    if (w && (e.target.closest('[data-more]') || !open(w))) rowMenu(e, w);
  };
  box.onkeydown = (e) => { if ((e.key === 'Enter' || (WISH.sel && e.key === ' ')) && e.target.matches('.sr-song')) { e.preventDefault(); e.stopPropagation(); e.target.click(); } };
  // Held with a finger: starts selecting with that one. A right-click: its menu.
  box.oncontextmenu = (e) => {
    const w = at(e);
    if (!w) return;
    e.preventDefault();
    if (WISH.drag || WISH.sel) return;
    if (Date.now() - WISH.touchAt < 1500) { navigator.vibrate?.(12); wishSelect([w.id]); } else menu(w, e.clientX, e.clientY);
  };
}
// Which service a link is from (an id in SHARE_ON), by its address.
const linkService = (url) => { const h = (String(url || '').match(/^https?:\/\/([^/]+)/) || [])[1] || ''; return /spotify/.test(h) ? 'spotify' : /apple/.test(h) ? 'apple' : /deezer/.test(h) ? 'deezer' : /tidal/.test(h) ? 'tidal' : /youtu/.test(h) ? 'youtube' : ''; };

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
  // (In the ⋮ menu it's with the signal path, which is always there.)
  format: { label: 'Format', icon: 'tracks', bar: true,
    html: (t) => `<button class="np-pill np-fmt ${!P.fallback && isHires(t) ? 'hr' : ''}" id="npFmt" title="Signal path">${esc(P.fallback ? convName() : fmtFormat(t))}</button>`,
    corner: (t) => NP_ITEMS.format.html(t) },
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
  return x.at === at && it && !(BUILD.on && x.id === 'dj') && !(IS_ANDROID && it.desktop) && (at === 'menu' ? !it.noMenu : at === 'row' || at === 'top' || it[at]);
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
  // (Building a playlist song by song there's nothing up next, so nothing below.)
  const tabs = CUSTOM.npTabs && !BUILD.on ? npPlaced('tab') : [];
  const mid = npPlaced('bar').map((id) => npChipHtml(id, t)).join('');
  const corner = npPlaced('top').map((id) => npTopHtml(id, t)).join('');
  el.classList.toggle('notabs', !tabs.length);
  el.classList.toggle('np-build', !!BUILD.on);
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
      <div class="np-where"><b>${esc(t.title)}</b><span>${esc(t.artist)}</span></div>${BUILD.on ? BUILD.on.top() : ''}
      ${corner ? `<div class="np-corner">${corner}</div>` : '<span class="ctl np-spacer" aria-hidden="true"></span>'}
    </div>
    <div class="np-main">
      <div class="np-info">
        <div class="np-fold np-head"><div>
          <div class="np-meta">
            <h1 class="np-title" title="${esc(t.title)}">${esc(t.title)}</h1>
            ${BUILD.on ? `<div class="np-by"><div class="np-artist">${esc(t.artist)}</div>${BUILD.on.kept()}</div>` : `<div class="np-artist">${esc(t.artist)}</div>`}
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
        ${BUILD.on ? BUILD.on.html() : `<div class="np-btns">
          <button class="ctl dim ${shuffleOn() ? 'on' : ''}" id="npShuf" title="Shuffle" aria-label="Shuffle">${ic('shuffle')}</button>
          <div class="main">
            <button class="ctl solid" id="npPrev" title="Previous" aria-label="Previous">${ic('prev')}</button>
            <button class="round" id="npPlay" title="Play or pause (Space)" aria-label="Play or pause">${ic(P.audio.paused ? 'play' : 'pause')}</button>
            <button class="ctl solid" id="npNext" title="Next" aria-label="Next">${ic('next')}</button>
          </div>
          <button class="ctl dim ${P.repeat !== 'off' ? 'on' : ''}" id="npRep" title="Repeat: ${P.repeat}" aria-label="Repeat">${ic(P.repeat === 'one' ? 'repeat1' : 'repeat')}</button>
        </div>`}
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
  if (BUILD.on) BUILD.on.paint();
  else {
    holdSeek($('#npPrev', el), -1, () => prevTrack());
    holdSeek($('#npNext', el), 1, () => nextTrack(false));
    $('#npShuf', el).onclick = toggleShuffle;
    $('#npRep', el).onclick = cycleRepeat;
  }
  if ($('#npLike', el)) $('#npLike', el).onclick = toggleLike;
  if ($('#npFmt', el)) $('#npFmt', el).onclick = signalPanel;
  if ($('#npVol', el)) $('#npVol', el).oninput = (e) => setVolume(e.target.value);
  bindSeek($('#npSeek', el));
  updateProgress();
  vizColors();
  lyrPaint();
  sheetRepaint(); // redrawn while it opens or closes: back where it was, in the same frame
}

