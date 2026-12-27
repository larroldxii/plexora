'use strict';
/* The mini player's window (mini.html). It keeps nothing of its own: "mini-state" events say what's
   playing, and what's pressed here goes to Plexora's page as "media-key" events (the ones Windows'
   media keys send), both in js/03-player.js. */
const { core, event, window: win } = window.__TAURI__;
const $ = (id) => document.getElementById(id);
const ICONS = { // (as in js/01-base.js)
  tracks: '<path d="M9 18V5l11-2v13"/><circle cx="6.5" cy="18" r="2.5"/><circle cx="17.5" cy="16" r="2.5"/>',
  play: '<path d="M7 4.5v15l12.5-7.5z" fill="currentColor"/>',
  pause: '<rect x="6.5" y="4.5" width="4" height="15" rx="1.2" fill="currentColor"/><rect x="13.5" y="4.5" width="4" height="15" rx="1.2" fill="currentColor"/>',
  prev: '<path d="M18 6v12l-9-6z"/><path d="M6 6v12"/>',
  next: '<path d="M6 6v12l9-6z"/><path d="M18 6v12"/>',
  like: '<path d="M12 20s-7.5-4.6-7.5-10.2A4.2 4.2 0 0 1 12 7.3a4.2 4.2 0 0 1 7.5 2.5C19.5 15.4 12 20 12 20z"/>',
  open: '<path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>',
};
const icon = (name) => `<svg viewBox="0 0 24 24" aria-hidden="true">${ICONS[name]}</svg>`;
for (const b of ['like', 'prev', 'play', 'next', 'open']) $(b).innerHTML = icon(b);

let now = {}; // the last "mini-state"
let at = 0; // when it came
let art = null;
const place = () => Math.max(0, Math.min(now.dur || 0, (now.pos || 0) + (now.playing ? (performance.now() - at) / 1000 : 0)));
const drawBar = () => { $('fill').style.width = `${now.dur ? (100 * place()) / now.dur : 0}%`; };
function draw() {
  $('title').textContent = now.title || 'Nothing playing';
  $('title').title = now.title || '';
  $('artist').textContent = now.artist || '';
  $('play').innerHTML = icon(now.playing ? 'pause' : 'play');
  for (const b of ['prev', 'play', 'next']) $(b).disabled = !now.title;
  $('like').hidden = !now.canLike;
  $('like').classList.toggle('on', !!now.liked);
  $('like').title = now.liked ? 'Unlike' : 'Like';
  $('like').setAttribute('aria-pressed', String(!!now.liked));
  if (now.accent) document.documentElement.style.setProperty('--blue', now.accent);
  if (art !== (now.art || '')) {
    art = now.art || '';
    const pic = art ? `url("${art.replace(/["\\\n]/g, encodeURIComponent)}")` : '';
    $('art').style.backgroundImage = $('bg').style.backgroundImage = pic;
    $('art').innerHTML = art ? '' : icon('tracks');
  }
  drawBar();
}
draw();
event.listen('mini-state', (e) => { now = e.payload || {}; at = performance.now(); draw(); }).then(() => event.emit('mini-hello'));
setInterval(() => { if (now.playing) drawBar(); }, 500);

const press = (action, more = {}) => event.emit('media-key', { action, ...more });
const back = () => core.invoke('mini_close');
$('play').onclick = () => press('toggle');
$('prev').onclick = () => press('previous');
$('next').onclick = () => press('next');
$('like').onclick = () => press('like');
$('open').onclick = back;
$('seek').onclick = (e) => {
  if (!now.dur) return;
  now.pos = (now.dur * e.clientX) / innerWidth;
  at = performance.now();
  drawBar();
  press('seek', { pos: now.pos });
};
// Anywhere else moves the window.
document.addEventListener('mousedown', (e) => { if (e.button === 0 && !e.target.closest('button, .seek')) win.getCurrentWindow().startDragging(); });
document.addEventListener('contextmenu', (e) => e.preventDefault());
document.addEventListener('keydown', (e) => {
  const go = { Escape: back, ArrowRight: () => press('next'), ArrowLeft: () => press('previous') }[e.key]
    || (e.code === 'Space' && !e.target.closest('button') ? () => press('toggle') : null)
    || (e.ctrlKey && e.key.toLowerCase() === 'm' ? back : null);
  if (!go) return;
  e.preventDefault();
  if (!e.repeat) go();
});
