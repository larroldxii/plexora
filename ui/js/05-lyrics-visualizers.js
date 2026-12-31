'use strict';
/* Plexora's page, part 5 of 16 (index.html loads them in order): lyrics and the visualizers in the full-screen player. */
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
/* Synced lyrics that run early or late can be moved: how many milliseconds later a song's show than
   they say (earlier below 0), by song. The bar for it (lyrTiming) floats over the lyrics. */
const LYR_SHIFT = new Map();
try { for (const [k, v] of Object.entries(JSON.parse(localStorage.getItem('mh-lyr-shift') || '{}') || {})) if (Number.isFinite(v) && v) LYR_SHIFT.set(k, v); } catch { /* none */ }
const lyrShift = (t) => LYR_SHIFT.get(lyrKey(t)) || 0;
const lyrShiftWords = (ms) => (ms ? `${(Math.abs(ms) / 1000).toFixed(2).replace(/0$/, '')} s ${ms < 0 ? 'earlier' : 'later'}` : 'As they came');
function lyrMove(t, ms) {
  if (ms) LYR_SHIFT.set(lyrKey(t), ms); else LYR_SHIFT.delete(lyrKey(t));
  lyrShiftSave();
}
function lyrShiftSave() {
  try { localStorage.setItem('mh-lyr-shift', JSON.stringify(Object.fromEntries(LYR_SHIFT))); } catch { /* kept for this session */ }
  setupPush();
  LYR.cur = -2;
  lyrTick();
  lyrTimeDraw();
}
function lyrTiming(t) {
  LYR.timing = t ? lyrKey(t) : '';
  clearInterval(LYR.timer);
  if (t) LYR.timer = setInterval(lyrTimeDraw, 250); // (the lyrics come, move and go)
  lyrTimeDraw();
}
// Over the bottom of the lyrics in view; gone with them, and with the song.
function lyrTimeDraw() {
  let el = $('#lyrTime');
  const t = curTrack();
  if (!LYR.timing || !t || lyrKey(t) !== LYR.timing) { el?.remove(); LYR.timing = ''; clearInterval(LYR.timer); return; }
  const at = $$(NP.open ? '#npLyr, #npLyrPage' : '#nwLyr').map((b) => b.getBoundingClientRect()).find((r) => r.width && r.top < innerHeight - 80);
  if (!at) { el?.remove(); return; }
  if (!el) {
    el = document.createElement('div');
    el.id = 'lyrTime';
    el.setAttribute('role', 'group');
    el.setAttribute('aria-label', 'Lyrics timing');
    el.innerHTML = `<p>Click the line being sung now, or move the words:</p>
      <div><button class="btn sm" data-lt="-250">Earlier</button><b aria-live="polite"></b><button class="btn sm" data-lt="250">Later</button></div>
      <div><button class="btn sm ghost" data-lt="0">Reset</button><button class="btn sm primary" data-lt="done">Done</button></div>`;
    el.onclick = (e) => {
      const v = e.target.closest('[data-lt]')?.dataset.lt;
      const now = curTrack();
      if (!v || !now) return;
      if (v === 'done') lyrTiming(null); else lyrMove(now, v === '0' ? 0 : lyrShift(now) + +v);
    };
    document.body.append(el);
  }
  const words = lyrShiftWords(lyrShift(t));
  if ($('b', el).textContent !== words) $('b', el).textContent = words;
  const w = Math.min(400, at.width - 24);
  el.style.width = `${w}px`;
  el.style.left = `${at.left + (at.width - w) / 2}px`;
  el.style.top = `${Math.min(at.bottom, innerHeight) - el.offsetHeight - 20}px`;
}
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
  const show = () => { if (((NP.open && (LYR.on || NP.tab === 'lyrics')) || $('#nwLyr')) && curTrack() && lyrKey(curTrack()) === k) lyrPaint(); };
  let l = null, err = '', shown;
  // The ones saved with a download show at once, and stay until all is known.
  const kept = t.key && OFF.files.has(t.key) ? await invoke('saved_lyrics', { key: t.key }).catch(() => null) : null;
  const mine = kept?.lyrics || null;
  if (mine) { LYR.cache.set(k, { l: mine, done: false }); show(); shown = mine; }
  try { l = await ask(false); } catch (e) { err = String(e); }
  // Nothing synced in Plex or the song's file: LRCLIB may have some. What was found shows meanwhile.
  if (!l?.synced && !mine?.synced && !mine?.instrumental && S.settings?.lyrics_online !== false) {
    if (l && !mine) { LYR.cache.set(k, { l, done: false }); show(); shown = l; }
    try {
      const o = await ask(true);
      if (o && (!l || (o.synced && !l.synced))) l = o;
    } catch (e) { if (!err) err = String(e); }
  }
  if (mine && (!l || (mine.synced && !l.synced))) l = mine;
  if (l || kept || !err) LYR.cache.set(k, { l, done: true }); else LYR.errors.set(k, err);
  if (LYR.cache.size > 200) LYR.cache.delete(LYR.cache.keys().next().value);
  LYR.loading.delete(k);
  if (JSON.stringify(l) !== JSON.stringify(shown)) show(); // (the same words again don't jump)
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
  return `<div class="lyr-sync">${l.lines.map((x, i) => `<p class="lyr-l${x.text ? '' : ' brk'}" data-li="${i}">${x.text ? esc(x.text) : '♪'}</p>`).join('')}</div>${src}<button class="lyr-fix" data-lyr-fix>Fix the timing</button>`;
}
// Fill the lyrics boxes for the current song (after the view is drawn, and when lyrics arrive): over
// the cover (#npLyr, Lyrics on) and the Lyrics page below the player (#npLyrPage), when shown, and in
// the wide layout's panel (#nwLyr).
function lyrPaint() {
  const boxes = $$('#npLyr, #npLyrPage, #nwLyr');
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
      if (e.target.closest('[data-lyr-fix]')) { lyrTiming(t); return; }
      const row = e.target.closest('[data-li]');
      const l = LYR.cache.get(lyrKey(t))?.l;
      if (!row || !l?.synced) return;
      LYR.touched = 0;
      const ms = l.lines[+row.dataset.li].ms;
      // (it's clicked a moment after it's heard)
      if (LYR.timing === lyrKey(t)) { lyrMove(t, Math.round(((P.audio.currentTime || 0) * 1000 - 250 - ms) / 50) * 50); return; }
      P.audio.currentTime = Math.max(0, ms + lyrShift(t)) / 1000;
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
  const ms = (P.audio.currentTime || 0) * 1000 + 120 - lyrShift(t); // a touch early, as the line starts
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
    const at = box.id !== 'npLyr' ? 0.4 : matchMedia('(max-aspect-ratio: 4/5)').matches ? 0.5 : 0.42;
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
  setupPush();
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
    ...VIZ_MODES.flatMap(([k, label, head]) => [...(head ? [{ head }] : []), { icon: k === VIZ.mode ? 'check' : k === 'off' ? 'image' : 'viz', label: k === 'off' ? 'Cover' : label, run: () => vizSwap(k, 0) }]),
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
// The last visualizer picked: holding the cover (a click on Windows) brings it back.
VIZ.last = 'spectrum';
try { const s = localStorage.getItem('mh-viz-last'); if (VIZ_MODES.some(([k]) => k === s && k !== 'off')) VIZ.last = s; } catch { /* ignore */ }
// The visualizer in the cover's place, or the cover back.
function vizToggle() {
  setVizMode(VIZ.mode === 'off' ? VIZ.last : 'off');
}
// V and Shift+V, and a swipe: the next visualizer (dir 1) or the one before (-1).
function vizStep(dir) {
  const list = VIZ_MODES.filter(([k]) => k !== 'off').map(([k]) => k);
  const i = list.indexOf(VIZ.mode);
  vizSwap(list[i < 0 ? (dir > 0 ? 0 : list.length - 1) : (i + dir + list.length) % list.length], dir);
}
/* From one visualizer to another, not in a blink: a still of the one showing slides off and fades
   (to the left for the next, dir 1; to the right for the one before, -1; in place, 0, picked from
   the list) while the new one, already moving, comes in from the other side. Without animations,
   or with the cover on either side, it just changes. */
function vizSwap(mode, dir = 0) {
  const old = $('#npViz');
  const el = $('#np');
  const still = !matchMedia('(prefers-reduced-motion: reduce)').matches && old && el && VIZ.mode !== 'off' && mode !== 'off';
  let snap = null;
  if (still) {
    const r = old.getBoundingClientRect();
    snap = document.createElement('canvas');
    snap.className = 'np-vizsnap';
    snap.width = old.width;
    snap.height = old.height;
    try { snap.getContext('2d').drawImage(old, 0, 0); } catch { snap = null; }
    if (snap) {
      Object.assign(snap.style, { left: `${r.left}px`, top: `${r.top}px`, width: `${r.width}px`, height: `${r.height}px`, opacity: old.style.opacity || '1' });
      el.append(snap);
    }
  }
  setVizMode(mode);
  if (!snap) return;
  const cv = $('#npViz');
  const ease = 'transform .32s cubic-bezier(.2, .8, .2, 1), opacity .32s ease';
  if (cv) {
    cv.style.transition = 'none';
    cv.style.transform = `translateX(${dir * 30}%)${dir ? '' : ' scale(.96)'}`;
    cv.style.opacity = '0';
  }
  void snap.offsetWidth;
  requestAnimationFrame(() => {
    snap.style.transition = ease;
    snap.style.transform = `translateX(${-dir * 30}%)${dir ? '' : ' scale(1.04)'}`;
    snap.style.opacity = '0';
    if (cv) { cv.style.transition = ease; cv.style.transform = ''; cv.style.opacity = ''; }
  });
  setTimeout(() => { snap.remove(); if (cv) cv.style.transition = ''; }, 360);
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
  // ...down to the cover's place's foot: on tall screens that's just above the song's title.
  const bottom = a.bottom;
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
  // Where it starts fading (tall screens: just above the song's title), for the canvas's mask.
  const end = `${Math.round(box.end)}px`;
  if (cv.dataset.end !== end) { cv.dataset.end = end; cv.style.setProperty('--viz-end', end); }
  VIZ_DRAW[VIZ.mode]?.(g, w, h, dpr, now, box);
}
// The visualizers, after Plexamp's (whose code isn't public: these are Plexora's own, from what's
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
  // Ridge lines stacked like a mountain range, as in Plexamp: every step adds a line at the bottom and the older
  // ones glide up a row behind it, each hiding what's behind it. The mountain is there as long as something is
  // heard, from edge to edge. What bends a line is how far each part of the sound is from its usual
  // loudness, measured against how much it usually moves, so every song and every part of it moves the lines alike.
  pulsar(g, w, h, dpr, now, b) {
    const rows = 31;
    const half = 32;
    const step = 75;
    const lv = vizLevels(half);
    // Slot `half` of these is the sound as a whole.
    const st = vizState(() => ({ ridges: [], at: 0, usual: new Float32Array(half + 1), swing: new Float32Array(half + 1), heard: 0, loud: 0, rough: new Float32Array(half * 2 + 1) }));
    if (now - st.at >= step) {
      st.at = now - st.at > step * 3 ? now : st.at + step;
      const sound = lv.subarray(0, half).reduce((a, v) => a + v, 0) / half;
      const all = [...lv.subarray(0, half), sound];
      // How far each part is from its usual loudness, -1..1.
      const off = all.map((v, i) => Math.tanh((v - st.usual[i]) / Math.max(0.03, st.swing[i] * 1.8)));
      // What's usual is learnt quickly at first, and kept while it's paused: everything is "louder than usual" after silence.
      if (sound > 0.05) {
        const k = Math.max(0.06, 1 / ++st.heard);
        all.forEach((v, i) => {
          st.swing[i] += (Math.abs(v - st.usual[i]) - st.swing[i]) * Math.min(k, 0.3);
          st.usual[i] += (v - st.usual[i]) * k;
        });
      }
      st.loud += (Math.min(1, sound / 0.2) - st.loud) * 0.3; // (the mountain grows and sinks over a few lines)
      // (all parts together move the whole line; what's left of each one makes its peaks and dips)
      const together = off.slice(0, half).reduce((a, v) => a + v, 0) / half;
      const more = st.rough.map((rough, j) => {
        const band = (j < half ? half - j + 9 : j - half) % half; // (the two sides have the sound in another order, so they aren't mirrored)
        // (a little roughness that lasts a few lines, as a sound's finer parts would give)
        st.rough[j] = rough * 0.6 + (Math.random() - 0.5) * 0.25;
        return 0.2 * (off[band] - together) + st.rough[j];
      });
      const line = Array.from(more, (m, j) => {
        const soft = (more[Math.max(0, j - 1)] + 4 * m + more[Math.min(half * 2, j + 1)]) / 6;
        return (1 - Math.abs(j - half) / half) ** 1.85 * st.loud * (1 + 0.3 * Math.tanh((soft + 0.14 * off[half]) / 0.3)); // (at most 1.3, so the top one stays on the screen)
      });
      st.ridges = [...st.ridges, line].slice(-rows - 1);
    }
    const tall = b.ry * 1.8;
    const high = tall * 0.34;
    const gap = (tall * 1.06 - high * 1.14) / (rows - 1);
    const bottom = b.cy - tall / 2 + tall * 1.06;
    const wid = b.span * 2 > w * 0.9 ? w : b.span * 2; // (the whole width where there's next to nothing beside it)
    const x0 = b.cx - wid / 2;
    g.lineWidth = 1.4 * dpr;
    g.lineJoin = 'round';
    // How far it is towards the next line. The newest stays at the bottom and turns from the one before into its own.
    const on = Math.min(1, Math.max(0, (now - st.at) / step));
    const turned = on * (2 - on);
    st.ridges.forEach((line, r) => {
      const age = st.ridges.length - 1 - r;
      const up = age ? age - 1 + on : 0;
      const before = !age && r ? st.ridges[r - 1] : line;
      const y0 = bottom - up * gap;
      const path = new Path2D();
      line.forEach((v, j) => {
        const x = x0 + (j / (half * 2)) * wid;
        const y = y0 - (before[j] + (v - before[j]) * turned) * high;
        if (j) path.lineTo(x, y); else path.moveTo(x, y);
      });
      // Clear what's below this line (the older lines it stands in front of), then draw it.
      const under = new Path2D(path);
      under.lineTo(x0 + wid, y0 + high);
      under.lineTo(x0, y0 + high);
      under.closePath();
      g.globalCompositeOperation = 'destination-out';
      g.fill(under);
      g.globalCompositeOperation = 'source-over';
      const at = Math.max(0, 1 - up / rows);
      g.strokeStyle = vizMix(at, (0.25 + 0.7 * at) * Math.min(1, rows - up)); // (dimmer towards the top, where the oldest fades away)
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

