'use strict';
/* Plexora's page, part 3 of 16 (index.html loads them in order): playback: the engine, the queue, casting, and fades between songs. */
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
// connected to; panel: the cast panel when open; modes: shuffle and repeat as the player last said
// (castModes), not listened to until modesUntil.
const CAST = { on: false, player: null, session: 0, queueId: '', version: 0, items: new WeakSet(), want: null, audio: new CastAudio(), players: null, listedAt: 0, finding: false, findError: '', busy: '', panel: null, refreshing: false, modes: null, modesUntil: 0 };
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
  P.from = opts.from || ''; // (what it was started from, when that's a playlist: 'pl:<key>', for Cover Flow's marker)
  P.idx = P.shuffle && shuffle ? Math.floor(Math.random() * list.length) : Math.min(start, list.length - 1);
  reshuffle();
  P.idle = false;
  loadTrack(!opts.paused, opts.offset || 0);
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
/* Play songs like this, in a song's menu: a queue made from that song (plex_songs_like), which comes
   first. When it's the one playing it isn't started again: the rest replaces what was to come. */
let LIKE_ASK = 0;
// A song's key in Plex. The library folder's songs have theirs once their ratings have come.
async function inPlexAs(t) {
  const its = () => t.key || libRating({ path: t.path || t.local_path })?.key;
  if (!its()) await loadRatings();
  return its();
}
async function playLike(t) {
  if (needPlex()) return;
  const ask = ++LIKE_ASK;
  toast(`Finding songs like “${t.title}”…`);
  const key = await inPlexAs(t);
  if (ask !== LIKE_ASK) return;
  if (!key) { toast(`“${t.title}” isn't in your Plex library.`, 'warn'); return; }
  let r;
  try { r = await call('plex_songs_like', { key }); } catch { return; }
  if (ask !== LIKE_ASK || !r) return;
  const n = r.songs.length - 1;
  if (n < 1) { toast(`Plex found no songs like “${t.title}”.`, 'warn'); return; }
  const cur = curTrack();
  if (cur?.key === key && !P.idle && !CAST.on && !TG.follow && !LIVE.follow) {
    P.queue = [cur, ...r.songs.slice(1)];
    P.idx = 0;
    P.shuffle = false;
    P.fwd = [];
    P.order = [];
    P.remote = null;
    P.from = '';
    saveQueue();
    renderDock();
    if (P.audio.paused) P.audio.play().catch(() => {});
  } else playTracks(r.songs, 0, false);
  toast(r.alike ? `Playing “${t.title}”, then ${plural(n, 'song')} like it.`
    : `Plex hasn't analysed how “${t.title}” sounds, so the ${plural(n, 'song')} after it share its artist or genre.`, 'ok', 6000);
}
// For a song's menu. `list`: the playlist it's in, for mixFinder (10-playlists.js).
const likeItem = (t, list) => (t?.title && (t.key || t.path || t.local_path) && S.settings?.plex?.section_key ? [
  { icon: 'related', label: 'Play songs like this', run: () => playLike(t) },
  { icon: 'mix', label: 'Find songs that mix well…', run: () => mixFindFor(t, list) },
  { icon: 'playlist', label: 'Build a playlist from this…', run: () => buildAsk(t) },
] : []);
// The song is being played as part of its album: not shuffled, with a song from the same album
// before or after it in the queue. Volume levelling's Auto then keeps the album's own balance
// between quiet and loud songs.
function inAlbumRun(t) {
  if (P.shuffle || !t?.album_key) return false;
  const i = P.queue.indexOf(t);
  const same = (q) => q?.album_key === t.album_key;
  return i >= 0 && (same(P.queue[i - 1]) || same(P.queue[i + 1]));
}
/* Streaming quality (Settings > Playback): the original, or Plex's MP3 conversion at a chosen kbps,
   apart for Wi-Fi and mobile data. A song that's already that small is sent as it is, and downloaded
   songs play from this device. It's settled as each song is asked for, so a change (or leaving
   Wi-Fi) counts from the next one. */
const STREAM_Q = [[0, 'Original'], [320, 'MP3 320'], [192, 'MP3 192'], [128, 'MP3 128']];
const onMobile = () => netKind() === 'metered';
const streamQ = () => +(onMobile() ? PLAYBACK.qMobile : PLAYBACK.qWifi) || 0;
const LOSSY = ['mp3', 'aac', 'vorbis', 'opus', 'wma', 'wmav2', 'ac3', 'eac3'];
function streamKbps(t) {
  const q = streamQ();
  if (!q || !t.transcode_url) return 0;
  return LOSSY.includes((t.codec || '').toLowerCase()) && t.bitrate > 0 && t.bitrate <= q * 1.1 ? 0 : q;
}
// What the format shows for Plex's conversion: the quality chosen, or that it's standing in.
const convName = () => (P.audio.s.kbps ? `MP3 ${P.audio.s.kbps}` : 'MP3 320 (converted by Plex)');
// What the engine needs to play a song.
function trackReq(t, id) {
  const own = t.stream_url && ENGINE_CODECS.includes((t.codec || '').toLowerCase());
  // A song of a downloaded playlist plays from its saved file, not streamed.
  const saved = t.key ? OFF.files.get(t.key) : '';
  const kbps = saved ? 0 : streamKbps(t);
  return {
    id,
    url: saved || (own ? t.stream_url : ''),
    fallback_url: kbps ? t.transcode_url.replace(/([?&]musicBitrate=)\d+/, `$1${kbps}`) : t.transcode_url || '',
    kbps,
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
  const key = `${P.awayFor === P.curId}|${P.idx}|${P.queue.length}|${P.shuffle}|${P.repeat}|${P.fwd.length}|${P.curId}|${streamQ()}|${JSON.stringify(mixInto(P.queue[upcoming(true)?.idx]))}`;
  if (P.next && P.next.key === key && (!P.next.track || P.queue[P.next.idx] === P.next.track)) return { changed: false, req: null };
  const u = (P.awayFor === P.curId && awayNext()) || upcoming(true);
  const t = u ? P.queue[u.idx] : null;
  if (!t) {
    P.next = { key, idx: -1, track: null, id: 0 };
    return { changed: had, req: null };
  }
  P.next = { ...u, key, track: t, id: ++P.seq };
  return { changed: true, req: { ...trackReq(t, P.next.id), mix: u.past ? null : mixInto(t) } };
}
function planNext() {
  if (CAST.on) return; // the other player knows its queue
  const r = computeNext();
  if (r.changed) invoke('player_next', { req: r.req }).catch(() => {});
}
// What's left of the songs to play once the one `u` names is on (see upcoming and awayNext).
function pathTo(u, t) {
  if (u.fwd !== undefined) P.fwd.length = u.fwd;
  if (!u.past || !P.shuffle) return;
  const k = P.order.indexOf(t);
  P.order.splice(0, k < 0 ? P.order.length : k); // (none: a new order starts)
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
  pathTo(n, n.track);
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
  if (P.audio.error) { loadTrack(true, P.audio.error.lost ? P.audio.error.at : 0); return; }
  if (P.audio.paused) P.audio.play().catch(() => {}); else P.audio.pause();
}
// Shuffled here, or by the one that sent the queue (which then is in the order to play).
const shuffleOn = () => !!(P.shuffle || P.remote?.shuffled);
// Shared by the dock and the full-screen view; renderDock() redraws both.
function toggleShuffle() {
  P.shuffle = !shuffleOn();
  if (P.remote) P.remote.shuffled = false; // (its order stays; a Plexora that sent it puts it back)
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
const DJ_ICONS = { twin: 'levels', bridge: 'shuffle', era: 'clock', artist: 'artist', favorites: 'star', rediscover: 'history' }; // (beside them in a pop-up look of your own)
function djMenu(anchor) {
  const r = anchor.getBoundingClientRect();
  const mark = (on) => (on ? 'check' : '');
  // Below the full-screen player's button; above and to the left of the player bar's.
  const inPlayer = !!anchor.closest('.np');
  POP.kind = 'dj';
  contextMenu(inPlayer ? r.left : r.left - 200, inPlayer ? r.bottom + 6 : r.top - 8, [
    { head: 'Guest DJ' },
    { icon: mark(DJ.mode === 'off'), alt: 'x', label: 'Off', current: DJ.mode === 'off', run: () => djSet('off') },
    ...DJ_MODES.map(([k, label, hint]) => ({ icon: mark(DJ.mode === k), alt: DJ_ICONS[k] || 'dj', label, hint, current: DJ.mode === k, run: () => djSet(k) })),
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
  // (the server is away, and that one is only there)
  const u = (P.audio.s.next_lost && P.audio.s.id === P.curId && awayLong() && awayNext()) || planned || upcoming(auto);
  // The end of the queue: back to the start of this song, paused. (Not while a playlist is being
  // built: the song plays until it's added or skipped.)
  if (!u) { loadTrack(!!BUILD.on); return; }
  pathTo(u, P.queue[u.idx]);
  goTo(u.idx);
}
// Previous: back to the start of the song if it's past 3 seconds, otherwise the song that played
// before it. With no history (e.g. the first song played after starting the app) it's the song
// before it in the queue, or with shuffle on, the start of this one.
// `always`: to the song before even well into this one (a swipe on the mini player), not back to its start.
function prevTrack(always = false) {
  if (CAST.on) { CAST.want = null; castCmd('skipPrevious'); return; }
  if (P.audio.currentTime > 3 && !always) { P.audio.currentTime = 0; return; }
  let i = popHistory(P.back);
  if (i < 0 && !P.shuffle && P.idx > 0) i = P.idx - 1;
  if (i < 0) { P.audio.currentTime = 0; return; }
  const cur = curTrack();
  if (cur) P.fwd.push(cur);
  P.idx = i;
  loadTrack(true);
}
/* Holding Next fast-forwards through the song, holding Previous rewinds: the time runs on, faster the
   longer it's held (on the progress bars and their times), the music following it a few times a
   second, and where it's let go it plays on from. A tap still skips. In the full-screen player and
   on the player bar (the mini player too). */
const HOLD = { quiet: 0 };
function holdSeek(btn, dir, tap) {
  if (!btn) return;
  btn.onclick = () => { if (Date.now() >= HOLD.quiet) tap(); };
  let timer = 0, run = 0, sent = 0, t0 = 0;
  const finish = () => {
    clearTimeout(timer);
    if (!run) return;
    clearInterval(run);
    run = 0;
    P.audio.currentTime = P.holdAt;
    P.holdAt = null;
    btn.classList.remove('seeking');
    HOLD.quiet = Date.now() + 400; // (the click the lifted finger makes isn't a skip)
    updateProgress();
  };
  btn.onpointerdown = (e) => {
    if (e.button > 0 || !curTrack()) return;
    clearTimeout(timer);
    timer = setTimeout(() => {
      const d = trackDuration();
      if (!d) return;
      P.holdAt = P.audio.currentTime || 0;
      t0 = performance.now();
      sent = t0;
      btn.classList.add('seeking');
      navigator.vibrate?.(10);
      run = setInterval(() => {
        const now = performance.now();
        const speed = Math.min(16, 4 + ((now - t0) / 1000) * 6); // 4× at first, up to 16×
        P.holdAt = Math.max(0, Math.min(d - 1, P.holdAt + dir * 0.06 * speed));
        updateProgress();
        if (now - sent > 300) { sent = now; P.audio.currentTime = P.holdAt; }
      }, 60);
    }, 380);
  };
  btn.onpointerup = btn.onpointercancel = btn.onpointerleave = finish;
  btn.oncontextmenu = (e) => e.preventDefault(); // (the phone's own long-press menu)
}
function updateProgress() {
  const d = trackDuration();
  const c = P.holdAt ?? (P.audio.currentTime || 0); // (where a held Next or Previous has got to)
  for (const id of ['p', 'np']) { // dock, full-screen view
    const fill = $(`#${id}Fill`);
    if (!fill) continue;
    if (!P.dragging) fill.style.width = `${d ? Math.min(100, (100 * c) / d) : 0}%`;
    $(`#${id}Cur`).textContent = fmtDur(c);
    $(`#${id}Dur`).textContent = fmtDur(d);
  }
  // (Plays are counted by the Plex server from the Now Playing reports, core/src/nowplaying.rs.)
  if (!P.audio.paused && Date.now() - SAVED.at > 5000) savePos();
  miniTell();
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
  if (typeof flowMark === 'function') flowMark();
  dupMark();
  $$('.trow[data-key], .ar-song[data-key], .tr-row[data-key], .hs-song[data-key], .hs-sc[data-key]').forEach((r) => r.classList.toggle('playing', !!t && r.dataset.key === t.key));
  $$('.trow[data-path], .tr-row[data-path]:not([data-key])').forEach((r) => r.classList.toggle('playing', !!t && r.dataset.path === pathKey(t.local_path)));
}

/* What was playing is kept in local storage, so the next start picks up where this one stopped
   (paused): the queue whenever it changes, the position every few seconds and on pause. */
const SAVED = { at: 0, time: 0 };
function saveQueue() {
  // (Songs tried while building a playlist aren't kept: the queue from before comes back.)
  if (!BUILD.on) try {
    // The shuffle order as queue positions (the songs themselves are in `queue`).
    const at = P.shuffle ? orderTidy() : null;
    const order = at ? P.order.map((t) => at.get(t)) : [];
    localStorage.setItem('mh-queue', JSON.stringify({ server: S.settings?.plex?.server_url || '', queue: P.queue, order, from: P.from || '' }));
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
  if (!BUILD.on) try {
    localStorage.setItem('mh-pos', JSON.stringify({ idx: P.idx, time, shuffle: P.shuffle, repeat: P.repeat, back: at(P.back), fwd: at(P.fwd) }));
  } catch { /* ignore */ }
  syncRemote();
  carryNote();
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
  const swap = via === 'home' && P.fallback && !P.audio.s.kbps && !P.idle && curTrack();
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
// On to mobile data, or back on Wi-Fi: the next song in the quality for it.
const streamRecheck = debounce(() => { if (curTrack() && !P.idle) planNext(); }, 1500);
window.addEventListener('online', streamRecheck);
try { navigator.connection?.addEventListener('change', streamRecheck); } catch { /* ignore */ }
document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') plexRecheck(); });

/* ---------- the home network on Android 17 ----------
   Android 17 keeps apps off the home network until the user allows it ("local network" access,
   under Nearby devices in the app's permissions; MainActivity.kt, LocalNetwork). Without it the
   Plex server's home address never answers, and Plexora can only reach it through Plex's relay,
   which won't send the original files: songs play as Plex's MP3 conversion. */
function lanState() {
  try { return window.PlexHubLan ? window.PlexHubLan.state() : 'na'; } catch { return 'na'; }
}
const lanNeeded = () => ['ask', 'blocked'].includes(lanState());
function lanAsk() { try { window.PlexHubLan.ask(); } catch { /* ignore */ } }
// player: the name of a player to cast to (it's on the home network too), else it's for the server.
function lanIntro(player = '') {
  const blocked = lanState() === 'blocked';
  const m = modal('Let Plexora reach your home network',
    `<p>Android now asks before an app can reach devices on your home network${player ? `, and ${esc(player)} is one of them. Plexora needs to reach it to play music there.` : ', and your Plex server is one of them.'}</p>
     ${player ? '<p>Once that\'s allowed, pick it again.</p>' : '<p>Without it, Plexora can only reach the server through Plex\'s relay, which is slower and won\'t send the original files: songs play as Plex\'s MP3 conversion.</p>'}
     <p class="muted small">${blocked ? 'Android won\'t ask again, so this opens Plexora\'s settings: Permissions → Nearby devices → Allow.' : 'Android asks next. It may call it "Nearby devices".'}</p>`,
    `<button class="btn ghost" data-close>Not now</button><button class="btn primary" id="lanGo">${blocked ? 'Open settings' : 'Continue'}</button>`);
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#lanGo', m).onclick = () => { closeModal(); lanAsk(); };
}
// Android's answer (MainActivity.kt), and changes made in the phone's settings.
window.plexHubLan = async (state) => {
  if (state === 'granted') {
    CAST.listedAt = 0; // (speakers can be found now)
    await plexCheckAddress(true);
    // Nothing could load while the home network was off limits: load it now.
    if (!S.albums?.length) {
      await Promise.all([loadAlbums(), loadPlaylists()].map((p) => p.catch(() => {})));
      renderNav();
      renderDock();
      if (!S.modal) go(S.route, false);
      return;
    }
  } else if (state !== 'na') toast('Without local network access, Plexora reaches your server through Plex\'s relay and songs play as MP3s. You can allow it on the Plex page.', 'warn', 8000);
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
  P.from = saved.from || '';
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
onAudio('play', () => { P.idle = false; planNext(); dupMark(); $$('#pPlay, #npPlay').forEach((b) => { b.innerHTML = ic('pause'); }); histNote(); if (NP.open) npTuck(); });
onAudio('pause', () => { dupMark(); $$('#pPlay, #npPlay').forEach((b) => { b.innerHTML = ic('play'); }); savePos(); if (NP.open) npTuck(); });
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
// On the mini player's button: minutes, or seconds in the last one.
const sleepShort = () => (SLEEP.end ? 'End' : !SLEEP.until ? '' : sleepLeft() > 60 ? `${Math.ceil(sleepLeft() / 60)}m` : `${sleepLeft()}s`);
function sleepDock() {
  const b = $('#pSleep');
  if (!b) return;
  b.classList.toggle('on', sleepOn());
  b.lastElementChild.textContent = sleepShort();
}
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
  sleepDock();
  if (NP.open) renderNowPlaying();
  try { SLEEP.id = await invoke('sleep_timer', { secs, fade: SLEEP.end ? 0 : SLEEP_FADE }); } catch { SLEEP.id = 0; }
}
function sleepClear() {
  SLEEP.until = 0;
  SLEEP.end = false;
  clearInterval(SLEEP.tick);
  SLEEP.tick = 0;
  sleepDock();
  if (NP.open) renderNowPlaying();
}
// The countdown in the full-screen player.
function sleepCount() {
  const el = $('#npSleepLeft');
  if (el) el.textContent = sleepLabel();
  sleepDock();
}
// Set for the end of the song, on another player: skipped, paused or moved along there, that's another time.
function sleepCastEnd() {
  const left = trackDuration() - (P.audio.currentTime || 0) - 1;
  if (SLEEP.end && SLEEP.until && trackDuration() > 0 && left > 1 && Math.abs(Date.now() + left * 1000 - SLEEP.until) > 4000) sleepSet('end');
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
  if (conv && !P.audio.s.kbps) convertedWhy(P.audio.s.converted_why || '');
});
// Playing Plex's MP3 conversion instead of the original: say why (once a session for each reason,
// and in the signal path any time), with the server address in use, so it can be put right.
const CONV_TOLD = new Set();
function convertedWhy(why) {
  if (CONV_TOLD.has(why)) return;
  CONV_TOLD.add(why);
  const url = S.settings?.plex?.server_url || '';
  if (S.settings?.plex?.server_via === 'relay' || /\.plex\.direct:8443$/.test(url)) {
    const remote = S.settings?.plex?.connect === 'remote';
    const lan = !remote && lanNeeded();
    toast(`Playing Plex's MP3 conversion: Plexora is reaching your server through Plex's relay, which won't send the original files.${lan ? ' Android is keeping it off your home network: allow local network access.' : remote ? ' Your server\'s remote address isn\'t answering: check Remote Access in Plex.' : ' At home it switches back by itself; away from home, turn on Remote Access in Plex.'}`,
      'warn', 12000, lan ? { label: 'Allow', run: lanIntro } : { label: 'Details', run: () => go('plex') });
    return;
  }
  toast(`Playing Plex's MP3 conversion: the original file couldn't be played.${why ? ` ${why}.` : ''}${url ? ` (Server: ${url})` : ''}`, 'warn', 12000);
}
/* ---------- signal path: how the song playing gets to the speakers ----------
   Each step from its file, as Plexamp shows it, and what that step does to the sound: 'same',
   'changed', 'lossy', 'low' (compressed so much that it can be heard) or 'unknown'. What the engine
   does comes with its status (signal, in core/src/player/mod.rs). The Android app's is in
   android/core/…/SignalPath.kt. */
const khz = (hz) => (hz ? `${+(hz / 1000).toFixed(1)} kHz` : '');
const isExact = (codec) => /^(flac|alac|wav|aiff|pcm.*)$/i.test(codec || '');
const sigLayout = (n) => (!n ? '' : n === 1 ? 'Mono' : n === 2 ? 'Stereo' : layoutName(n));
const sigList = (by, ...words) => words.filter(Boolean).join(by);
function signalPath() {
  const t = curTrack();
  if (!t) return null;
  const steps = [];
  const add = (part, name, about, effect, why = '', fix = '') => steps.push({ part, name, about, effect, why, fix });
  const s = P.audio.s, g = s.signal || {};
  const exact = isExact(t.codec), type = /^pcm/i.test(t.codec || '') ? 'WAV' : (t.codec || '').toUpperCase();
  const lossy = (kbps) => (kbps > 0 && kbps < 256 ? 'low' : 'lossy');
  const has = (e) => steps.some((x) => x.effect === e);
  const source = (local) => add('source', sigList(' · ', type, local && 'Downloaded'),
    sigList(' · ', t.bitrate >= 1000 ? `${+(t.bitrate / 1000).toFixed(1)} Mbps` : t.bitrate ? `${t.bitrate} kbps` : '', sigList(' / ', khz(t.sample_rate), exact && t.bit_depth ? `${t.bit_depth}-bit int` : '', sigLayout(t.channels))),
    exact ? 'same' : t.codec ? lossy(t.bitrate) : 'unknown');
  const plexStep = (kbps, why, fix) => add('plex', 'Plex', sigList(' › ', type, `MP3 ${kbps} kbps`), lossy(kbps), why, fix);
  if (CAST.on) {
    const { name, platform } = CAST.player;
    source(false);
    if (s.converted === true) plexStep(320, `${name} doesn't take the original file.`);
    add('output', name, ['speaker', 'chromecast'].includes(platform) ? 'Plays the song by itself' : 'Gets the song from Plex by itself', 'unknown');
    return { quality: has('low') ? 'standard' : s.converted == null || !t.codec ? 'unknown' : 'high', about: `${name} · ${s.converted ? 'Converted by Plex' : s.converted === false ? 'Gets the original file' : 'What it does with the sound can\'t be seen'}`, steps };
  }
  if (s.id !== P.curId || !g.rate) {
    source(false);
    add('output', s.output || HERE, '', 'unknown');
    return { quality: 'unknown', about: 'The rest shows once the song has loaded', steps };
  }
  source(g.local);
  const plex = S.settings?.plex || {};
  // A download can be the smaller MP3 Plex made of it.
  const small = g.local && exact && !isExact(g.codec), converted = small || !!s.converted;
  if (small) plexStep(320, 'That\'s how it was downloaded.');
  else if (converted) {
    const relay = plex.server_via === 'relay' || /\.plex\.direct:8443$/.test(plex.server_url || '');
    const why = (s.converted_why || '').replace(/\.$/, '');
    plexStep(s.kbps || 320, s.kbps ? 'To use less data, as set in Settings.' : relay ? 'Your server is reached through Plex\'s relay, which won\'t send the original file.'
      : `The original file can't be played here.${why ? ` ${why}.` : ''}`, s.kbps ? 'settings:playback' : relay ? 'plex' : '');
  }
  add('decoder', '', `${isExact(g.codec) && g.bits ? `${g.bits}-bit int` : g.codec} › 32-bit float`, 'same');
  const db = g.level > 0 ? 20 * Math.log10(g.level) : 0;
  if (Math.abs(db) >= 0.05) add('level', '', `${db > 0 ? '+' : '-'}${Math.abs(db).toFixed(1)} dB`, 'changed', '', 'settings:playback');
  if (g.eq) add('eq', eqName(), 'On, as you set it', 'changed', '', 'eq');
  if (P.audio.volume < 0.995) add('volume', '', `${Math.round(P.audio.volume * 100)}%`, 'changed');
  const mixed = sigList(' · ', g.rate !== s.out_rate && `${khz(g.rate)} › ${khz(s.out_rate)}`, g.channels > s.out_channels && `${sigLayout(g.channels)} › ${sigLayout(s.out_channels)}`);
  add('mixer', '', mixed, mixed ? 'changed' : 'same');
  add('output', s.output || HERE, sigList(' · ', sigList(' / ', khz(s.out_rate), g.out_bits && `${g.out_bits}-bit`, sigLayout(s.out_channels)), g.delay && `${g.delay} ms`), g.bits > g.out_bits ? 'changed' : 'same');
  const quality = has('low') ? 'standard' : !t.codec && !converted ? 'unknown' : steps.every((x) => x.effect === 'same') ? 'lossless' : 'high';
  // (what the device does after Windows, such as Bluetooth compressing it, can't be seen)
  return { quality, about: `This device · ${converted ? 'Converted by Plex' : has('changed') ? 'Adjusted by Plexora' : 'Untouched up to Windows'}`, steps };
}
const SIG_PART = { source: ['tracks', 'Source'], plex: ['plex', 'Converter'], decoder: ['pulse', 'Decoder'], level: ['volume', 'Volume Levelling'], eq: ['eq', 'Equalizer'], volume: ['volume', 'Volume'], mixer: ['levels', 'Mixer'], output: ['speaker', 'Output'] };
const SIG_QUALITY = { lossless: 'Lossless', high: 'High Quality', standard: 'Standard Quality', unknown: 'Can\'t Tell' };
function signalHtml(p) {
  return `<div class="sig-sum ${p.quality}"><b>${SIG_QUALITY[p.quality]}</b><span>${esc(p.about)}</span></div><ol class="sig-steps">${p.steps.map((x) => `<li class="${x.effect}"><i class="sig-ic">${ic(SIG_PART[x.part][0])}</i>
    <div><span class="sig-t"><b>${SIG_PART[x.part][1]}</b> ${esc(x.name)}</span>${x.about ? `<span>${esc(x.about)}</span>` : ''}${x.why ? `<small>${esc(x.why)}</small>` : ''}${x.fix ? `<button class="sig-fix" data-fix="${x.fix}">Change</button>` : ''}</div></li>`).join('')}</ol>`;
}
function signalPanel() {
  const first = signalPath();
  if (!first) return;
  const m = modal('Signal path', '<div id="sigBody"></div>');
  m.classList.add('sig-panel');
  const body = $('#sigBody', m);
  let shown = '';
  const draw = () => {
    const p = signalPath();
    if (!p) { closeModal(); return; }
    const html = signalHtml(p);
    if (html !== shown) body.innerHTML = shown = html;
  };
  draw();
  // (the next song, another output, the equalizer…)
  const timer = setInterval(() => { if (S.modal?.[1] === m) draw(); else clearInterval(timer); }, 500);
  body.onclick = (e) => {
    const to = e.target.closest('[data-fix]')?.dataset.fix;
    if (!to) return;
    closeModal();
    if (NP.open) closeNowPlaying();
    go(to);
  };
}
onAudio('error', () => {
  const t = curTrack();
  if (!t || P.audio.s.id !== P.curId) return;
  if (P.idle) return; // tried when Play is pressed, with the message then
  // The server has been away for so long that the engine gave up: the next song would do no better.
  if (P.audio.error?.lost) { AWAY.said = false; toast('Can\'t reach your Plex server. Press play to try again.', 'error', 8000); return; }
  const why = P.audio.error?.message ? ` ${P.audio.error.message}.` : ' Is the Plex server reachable?';
  toast(`Couldn't play "${t.title}".${why}`, 'error', 8000);
  setTimeout(() => (BUILD.on ? BUILD.on.skip(t) : nextTrack(false)), 1000);
});
/* The server stopped answering: the engine waits and carries on from the same spot by itself. When
   it's more than a hiccup and a downloaded song is to come, the queue goes on to that one instead,
   past the songs only the server has. Each is said once. (MusicPlayer.kt has the same for Android.) */
// since: when the server was first found away (0: it answers, as far as is known).
const AWAY = { since: 0, timer: 0, said: false, saidSkip: false };
const songHere = (t) => !!t?.key && OFF.files.has(t.key);
// How long it's waited for before songs are passed over: less with no network at all.
const awayLimit = () => (navigator.onLine === false ? 3000 : 9000);
const awayLong = () => AWAY.since > 0 && Date.now() - AWAY.since >= awayLimit();
// The next downloaded song, like upcoming(): { idx, fwd, past? }, or null when there's none, when this
// song is to be repeated, or when a friend says what plays.
function awayNext() {
  if (CAST.on || P.repeat === 'one' || SLEEP.end || BUILD.on || TG.follow || LIVE.follow) return null;
  for (let k = P.fwd.length - 1; k >= 0; k--) {
    const i = P.queue.indexOf(P.fwd[k]);
    if (i >= 0 && i !== P.idx && songHere(P.queue[i])) return { idx: i, fwd: k };
  }
  const here = (i) => i !== P.idx && songHere(P.queue[i]);
  const all = P.queue.map((_, i) => i);
  let i;
  if (P.shuffle && P.queue.length > 1) {
    i = shuffleOrder().find(here);
    if (i === undefined) { const a = all.filter(here); i = a[Math.floor(Math.random() * a.length)]; } // (shuffle plays on)
  } else i = [...all.slice(P.idx + 1), ...(P.repeat === 'all' ? all.slice(0, P.idx) : [])].find(here);
  return i === undefined ? null : { idx: i, fwd: 0, past: true };
}
function awaySaidSkip() {
  if (AWAY.saidSkip) return;
  AWAY.saidSkip = true;
  toast('Can\'t reach your Plex server. Only downloaded songs play until it\'s back.', 'warn', 8000);
}
// The music is stuck for want of the server: goes on to a downloaded song, or says that it waits.
function awayCheck() {
  clearTimeout(AWAY.timer);
  const s = P.audio.s;
  if (CAST.on || P.idle || P.audio.paused || !s.lost || s.state !== 'loading' || s.id !== P.curId) return;
  const u = songHere(curTrack()) ? null : awayNext();
  if (!u) {
    if (!AWAY.said) AWAY.timer = setTimeout(awayWaits, 3000);
    return;
  }
  const left = AWAY.since + awayLimit() - Date.now();
  if (left > 0) { AWAY.timer = setTimeout(awayCheck, left + 20); return; }
  awaySaidSkip();
  const t = P.queue[u.idx];
  pathTo(u, t);
  // (one that never got to play isn't what Previous goes back to)
  if (P.audio.currentTime > 0) goTo(u.idx); else { P.idx = u.idx; loadTrack(true); }
}
function awayWaits() {
  const s = P.audio.s;
  if (AWAY.said || P.audio.paused || !s.lost || s.state !== 'loading') return;
  AWAY.said = true;
  toast('Can\'t reach your Plex server. The music carries on when it\'s back.', 'warn', 8000);
}
// Follows what the engine says of the server.
function awayNote() {
  const s = P.audio.s;
  if (CAST.on || s.id !== P.curId) return;
  if (!s.lost && !s.next_lost) {
    if (AWAY.since && s.ready && P.next?.track && !songHere(P.next.track)) awayOver();
    return;
  }
  AWAY.since ||= Date.now();
  // The next song may still come in time. If not, near the end of this one a downloaded one takes its place.
  if (s.state !== 'playing' || !s.next_lost || P.awayFor === P.curId || !awayLong()) return;
  if (!(s.dur > 0) || s.dur - s.pos > 30 || !awayNext()) return;
  P.awayFor = P.curId;
  awaySaidSkip();
  planNext();
}
// It answers again.
function awayOver() {
  if (!AWAY.since) return;
  clearTimeout(AWAY.timer);
  Object.assign(AWAY, { since: 0, said: false, saidSkip: false });
  plexFollow(); // (it may be at another address now: the rest of the queue goes there too)
}
onAudio('timeupdate', awayNote);
onAudio('away', () => { awayNote(); awayCheck(); });
onAudio('play', awayCheck);
onAudio('playing', () => { if (!P.audio.s.next_lost && !songHere(curTrack())) awayOver(); });
/* ---------- remote control: Plexamp and the Plex apps drive Plexora (core/src/remote.rs) ----------
   Their commands arrive as "remote" events; what they show (the song, where it is, shuffle and
   repeat, the Plex play queue) is reported back from the engine plus syncRemote() below. */
let REMOTE_SENT = '';
function syncRemote() {
  const t = curTrack();
  const ctx = {
    queue_id: P.remote?.id || '',
    queue_version: P.remote?.version || 0,
    item_id: (P.remote && t?.queue_item_id) || '',
    shuffle: shuffleOn(),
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
      // A Plexora shuffles the queue itself: it's in the order to play, also when shuffle was turned on here.
      if (typeof m.shuffled === 'boolean') { P.shuffle = false; P.order = []; P.remote.shuffled = m.shuffled; }
      renderDock();
      markPlaying();
      saveQueue();
      break;
    }
    case 'play': if (P.audio.paused) togglePlay(); break;
    case 'pause': case 'stop':
      if (!P.audio.paused) P.audio.pause();
      if (m.message) toast(m.message, 'warn', 12000); // stopped from the Plex server's Dashboard (core/src/nowplaying.rs)
      break;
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
        if (on !== shuffleOn()) toggleShuffle();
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
// Settings > Playback: show Plexora in Plexamp's cast list. Plex asks to approve "Plexora" as a
// player on the account (in the browser, as when signing in); then it's found on the home network.
async function remoteSetup(onDone) {
  let pin;
  try { pin = await call('remote_link_start'); } catch { return; }
  const name = (S.settings?.plex?.device_name || '').trim() || 'Plexora';
  toast(`Approve "${name}" in the browser window that opened (sign in to Plex if it asks).`, 'info', 12000);
  const until = Date.now() + 5 * 60 * 1000;
  while (Date.now() < until) {
    await new Promise((r) => setTimeout(r, 2000));
    let ok = false;
    try { ok = await invoke('remote_link_check', { id: pin.id }); } catch { /* keep waiting */ }
    if (ok) {
      toast(IS_ANDROID ? `Done. "${name}" now shows up in Plexamp's cast list on your other devices.` : `Done. "${name}" now shows up in Plexamp's cast list on your phone and other devices. If Windows asks whether Plexora may use the network, allow it.`, 'ok', 12000);
      onDone?.();
      return;
    }
  }
  toast(`"${name}" wasn't approved in time. Try Set up again.`, 'warn', 8000);
}

/* ---------- casting: play on another Plex player, or a speaker (core/src/cast.rs, speakers.rs) ----------
   The cast button lists the Plex players on the account that answer (Plexamp, Plexora on a computer,
   Plex apps on TVs) and hands the queue to the one picked as a Plex play queue, so it plays through it by
   itself, also with this phone asleep. This app then shows what it plays and drives it: P.audio
   is CastAudio, which sends play, pause, seeks and the volume there; Next, Previous, picking a
   song in the queue, adding and removing songs go there too. "This phone" brings the music back.
   Speakers on the home network that aren't Plex players (WiiM, Google Nest, Chromecast...) are listed as well: this app
   walks those through the queue itself, so it has to stay running. */
const HERE = IS_ANDROID ? 'This phone' : 'This computer';
const castRepeat = () => ({ off: 0, one: 1, all: 2 }[P.repeat] || 0);
const plexKey = (t) => (/^\d+$/.test(t?.key || '') ? t.key : '');
function castCmd(cmd, params = null) {
  if (!CAST.on) return Promise.resolve();
  if (cmd === 'setParameters') CAST.modesUntil = performance.now() + 4000;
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
  CAST.modes = null;
  CAST.modesUntil = performance.now() + 4000;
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
// The phone's volume buttons while casting (Rust has told the player already). `show`: Android isn't
// showing its own slider.
listen('cast-volume', (e) => {
  const { volume, show } = e.payload || {};
  if (!CAST.on || typeof volume !== 'number') return;
  CAST.audio.vol = volume / 100;
  CAST.audio.volAt = performance.now();
  $$('#pVol, #npVol, #castVol').forEach((i) => { i.value = CAST.audio.vol; });
  if (!show || $('#castVol')) return;
  $$('#toasts .vol').forEach((x) => x.remove());
  toast(`${CAST.player?.name || 'Volume'}: ${volume}%`, 'info', 1500);
  $('#toasts').lastElementChild?.classList.add('vol');
});
listen('cast', (e) => {
  const st = e.payload || {};
  if (!CAST.on || st.session !== CAST.session) return;
  if (st.gone) {
    const name = CAST.player?.name || 'the player';
    // From where it was last heard of (the clock here ran on meanwhile).
    castEnd(false, false, CAST.audio.s.pos);
    if (st.error === 'taken') { toast(`${name} is playing something else now, so the music is back on ${HERE.toLowerCase()}, paused.`, 'info', 10000); return; }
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
  castModes(st);
  sleepCastEnd();
});
// Shuffle or repeat was changed on the player itself: shown here too. Only a change counts, and not
// just after one from here, when it may still say what was before.
function castModes(st) {
  if (performance.now() < CAST.modesUntil) return;
  const said = CAST.modes;
  CAST.modes = { shuffle: !!st.shuffle, repeat: REPEAT_OF[st.repeat] || 'off' };
  if (!said) return;
  let changed = false;
  for (const k of ['shuffle', 'repeat']) if (CAST.modes[k] !== said[k] && CAST.modes[k] !== P[k]) { P[k] = CAST.modes[k]; changed = true; }
  if (changed) { renderDock(); savePos(); }
}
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
// The music back here, and the player stopped.
function castHome() {
  if (!CAST.on) return;
  const name = CAST.player.name;
  castEnd(true, true);
  toast(`Playing on ${HERE.toLowerCase()}. ${name} stopped.`, 'ok', 4000);
}
/* Holding a cast button (the player bar's, the mini player's, the full-screen player's) while casting
   brings the music back here; a tap opens the list. Listened for on the page, as the buttons are
   drawn anew with every song. */
const CAST_HOLD = { timer: 0, from: null, held: false };
const castBtn = (e) => e.target.closest?.('#pCast, [data-np="cast"]');
document.addEventListener('pointerdown', (e) => {
  clearTimeout(CAST_HOLD.timer);
  CAST_HOLD.held = false;
  if (!CAST.on || e.button || !castBtn(e)) return;
  CAST_HOLD.from = [e.clientX, e.clientY];
  CAST_HOLD.timer = setTimeout(() => {
    CAST_HOLD.held = true;
    navigator.vibrate?.(20);
    castHome();
  }, 500);
}, true);
document.addEventListener('pointermove', (e) => {
  if (CAST_HOLD.from && Math.hypot(e.clientX - CAST_HOLD.from[0], e.clientY - CAST_HOLD.from[1]) > 12) clearTimeout(CAST_HOLD.timer);
}, true);
for (const up of ['pointerup', 'pointercancel']) document.addEventListener(up, () => {
  clearTimeout(CAST_HOLD.timer);
  CAST_HOLD.from = null;
  if (CAST_HOLD.held) setTimeout(() => { CAST_HOLD.held = false; }, 400);
}, true);
document.addEventListener('click', (e) => { if (CAST_HOLD.held) { CAST_HOLD.held = false; e.preventDefault(); e.stopPropagation(); } }, true); // (the lifted finger isn't a tap)
document.addEventListener('contextmenu', (e) => { if (CAST.on && castBtn(e)) e.preventDefault(); }, true);
// The cast button: where the music plays. The players come from plex.tv (asked again after a minute).
function castPanel() {
  const m = modal('Play on', '<div class="cast-list" id="castList"></div>', '<button class="btn ghost" id="castFind">Look again</button><button class="btn primary" data-close>Done</button>');
  m.classList.add('cast-panel');
  CAST.panel = m;
  POP.kind = 'cast';
  if (popRich()) {
    S.modal[0].classList.toggle('clear', CUSTOM.popBehind === 'clear');
    S.modal[0].classList.toggle('pop-blur', CUSTOM.popBehind === 'blur');
    popDress(m);
  }
  POP.kind = '';
  $('#castFind', m).onclick = () => castFind(true);
  const list = $('#castList', m);
  list.onclick = (e) => {
    if (e.target.closest('#castLan')) { lanIntro('your speaker'); return; }
    const b = e.target.closest('[data-cast]');
    if (!b) return;
    const id = b.dataset.cast;
    if (!id) {
      castHome();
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
  const row = (id, icon, name, hint, cur, busy) => `<button class="cast-row ${cur ? 'on' : ''}" data-cast="${esc(id)}" aria-pressed="${cur}">${ic(icon)}<span class="cast-two"><b>${esc(name)}</b>${hint ? `<small>${esc(hint)}</small>` : ''}</span>${busy ? '<span class="spinner sm" aria-label="Connecting"></span>' : cur ? ic('check', 'cast-check') : ''}</button>`;
  const players = (CAST.players || []).slice();
  if (CAST.on && !players.some(on)) players.unshift(CAST.player);
  const hint = (p) => [p.product, on(p) ? 'Playing now' : CAST.busy === p.id ? 'Connecting…' : ''].filter(Boolean).join(' · ');
  const none = !CAST.finding && !CAST.findError && CAST.players && !players.length;
  $('#castList', m).innerHTML = `
    ${row('', IS_ANDROID ? 'phone' : 'output', HERE, CAST.on ? 'Bring the music back here (or hold the cast button)' : '', !CAST.on, false)}
    ${players.map((p) => row(p.id, p.product === 'Plexamp' || p.platform === 'speaker' ? 'speaker' : 'cast', p.name || p.product || 'Plex player', hint(p), on(p), CAST.busy === p.id)).join('')}
    ${CAST.finding ? '<p class="muted small cast-note"><span class="spinner sm"></span>Looking for your Plex players…</p>' : ''}
    ${CAST.findError ? `<p class="small cast-note bad">Couldn't ask Plex for your players. ${esc(CAST.findError)}</p>` : ''}
    ${!CAST.finding && !players.some((p) => p.platform === 'speaker' || p.platform === 'chromecast') ? `<p class="muted small cast-note">${IS_ANDROID && lanNeeded() ? 'Android hasn\'t let Plexora reach your home network, so the Plex players, Chromecasts and speakers on it can\'t be found. <button class="btn sm" id="castLan">Allow it</button>' : `Chromecasts and speakers such as a Google Nest or a WiiM show up while ${HERE.toLowerCase()} is on the same home network.`}</p>` : ''}
    ${none ? '<p class="muted small cast-note">No other Plex players found. Plexamp, Plexora on a computer (Settings → Remote control) and Plex apps on TVs show up here while they\'re on and signed in to your Plex account.</p>' : ''}
    ${CAST.on ? `<label class="cast-vol">${ic('volume')}<span class="sr">Volume on ${esc(CAST.player.name)}</span><input type="range" id="castVol" min="0" max="1" step="0.01" value="${CAST.audio.volume}"></label>` : ''}`;
  if (m.matches('.popl-strip')) popStrip($$('.cast-row', m));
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
  else if (action === 'like') toggleLike();
});

/* ---------- the mini player ----------
   A small window that stays on top of the others (ui/mini.html, opened by mini_open in
   app/src/lib.rs), with Plexora's own put away in the taskbar meanwhile. This page still runs the
   music: it tells that window what's playing, and its buttons come back as "media-key" events. */
const MINIWIN = { on: false, sig: '', at: 0, pos: 0, playing: false }; // what it was told last, and when
function openMini() {
  if (NP.open) closeNowPlaying();
  call('mini_open').catch(() => {});
}
// What's playing, to the mini player and the icon by the clock (tray_tell in app/src/lib.rs): when
// that changes, and now and then for how far it is (the window counts on by itself between).
function miniTell(now = false) {
  if (!MINIWIN.on && !S.settings?.close_to_tray) return;
  const t = curTrack();
  const m = t ? { title: t.title, artist: t.artist, art: t.art_url || '', playing: !P.audio.paused, liked: ratingOf(t) >= 9, canLike: !!t.key, pos: P.audio.currentTime || 0, dur: trackDuration() || 0 } : {};
  const sig = [t ? P.curId : '', m.title, m.playing, m.liked, m.dur].join('|');
  const expect = MINIWIN.pos + (MINIWIN.playing ? (Date.now() - MINIWIN.at) / 1000 : 0);
  if (!now && sig === MINIWIN.sig && Date.now() - MINIWIN.at < 5000 && Math.abs((m.pos || 0) - expect) < 1) return;
  Object.assign(MINIWIN, { sig, at: Date.now(), pos: m.pos || 0, playing: !!m.playing });
  TAURI.event.emit('mini-state', { ...m, accent: CUSTOM.accent }).catch(() => {});
}
document.addEventListener('keydown', (e) => {
  if (IS_ANDROID || !e.ctrlKey || e.shiftKey || e.altKey || e.key.toLowerCase() !== 'm' || !curTrack()) return;
  e.preventDefault();
  openMini();
});
listen('mini-hello', () => { MINIWIN.on = true; miniTell(true); });
listen('mini-closed', () => { MINIWIN.on = false; });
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
const PLAYBACK = { transition: 'sweet', secs: 8, ratings: 'like', level: 'auto', qWifi: 0, qMobile: 0 };
try { Object.assign(PLAYBACK, JSON.parse(localStorage.getItem('mh-playback') || '{}')); } catch { /* ignore */ }
function applyPlayback(save = false) {
  invoke('player_options', { transition: PLAYBACK.transition, secs: +PLAYBACK.secs || 8 }).catch(() => {});
  invoke('player_level', { mode: PLAYBACK.level }).catch(() => {});
  if (save) {
    try { localStorage.setItem('mh-playback', JSON.stringify(PLAYBACK)); } catch { /* ignore */ }
  }
}

/* ---------- mixing a playlist's songs into each other (core/src/mix.rs) ----------
   Turned on for a playlist on its page. Plexora then picks how each song goes into the next, unless
   it's been chosen for those two. It counts for that playlist's songs in any order, and not while
   they play somewhere else. Kept on this computer, and on your other devices
   when they share their setup (13-settings.js). */
const MIX = { lists: {} }; // playlist key -> { on, own: { 'song>song': { style, beats, out, into, curves } } } (Ask in core/src/mix.rs)
try { MIX.lists = JSON.parse(localStorage.getItem('mh-mix') || '{}') || {}; } catch { /* none */ }
const MIX_STYLES = [
  ['auto', 'Auto', 'Plexora picks what suits the two songs.'],
  ['blend', 'Blend', 'Both songs play together, and the bass passes from one to the other halfway.'],
  ['fade', 'Fade', 'The first song fades out while the next fades in.'],
  ['rise', 'Rise', 'The first song thins out upwards, as if it lifts off, while the next comes in under it.'],
  ['melt', 'Melt', 'The first song gets duller and sinks away under the next.'],
  ['own', 'Own', 'As you draw it.'],
  ['cut', 'Cut', 'The next song starts at once, on the beat.'],
  ['off', 'No mix', 'The next song starts when this one ends.'],
];
const MIX_LENGTHS = [[0, 'Auto'], [8, 'Short'], [16, 'Medium'], [32, 'Long']];
const mixOn = (key) => !!MIX.lists[key]?.on;
const mixPair = (a, b) => `${a?.key}>${b?.key}`;
const mixOwn = (key, a, b) => MIX.lists[key]?.own?.[mixPair(a, b)];
function mixSet(key, fn) {
  const l = (MIX.lists[key] ||= { on: false, own: {} });
  l.own ||= {};
  fn(l);
  if (!l.on && !Object.keys(l.own).length) delete MIX.lists[key];
  mixesKeep();
}
function mixesKeep() {
  try { localStorage.setItem('mh-mix', JSON.stringify(MIX.lists)); } catch { /* this session only */ }
  setupPush();
  if (curTrack() && !P.idle) planNext();
}
// How the song playing goes into `next`; null when they aren't mixed.
function mixInto(next) {
  const list = (P.from || '').startsWith('pl:') ? P.from.slice(3) : '';
  const cur = curTrack();
  if (!list || !mixOn(list) || !next?.key || !cur?.key || cur === next) return null;
  return mixOwn(list, cur, next) || { style: 'auto', beats: 0 };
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
  // (no server, but downloaded: its songs as they were saved)
  const kept = offlineOf(`album:${id}`);
  try { return await call('plex_album_tracks', { id }, { quiet: quiet || !!kept }); } catch { return kept ? invoke('offline_tracks', { key: kept.key }).catch(() => null) : null; }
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
/* ---------- a song held and dragged onto the player: it plays next (touch screens) ----------
   On album, artist, playlist and mix pages and Search: hold a song (it lifts) and drag it onto the
   mini player, where "Drop here to play next" shows while one's held; let go there and it plays
   after the song playing now. Held and let go without moving: its menu, as before. Playlists you
   can edit keep holding and dragging up or down for moving it (plTouchDrag), with the same drop. */
const DROP = { el: null, hot: false };
// Where a held song can go: over the mini player (or along the bottom when there's none).
function dropShow() {
  dropHide();
  const el = document.createElement('div');
  el.className = 'song-drop';
  el.innerHTML = `${ic('queue')}<span>Drop here to play next</span>`;
  const d = $('#dock');
  const r = d && getComputedStyle(d).display !== 'none' ? d.getBoundingClientRect() : null;
  if (r && r.height) Object.assign(el.style, { left: `${r.left}px`, top: `${r.top}px`, width: `${r.width}px`, height: `${r.height}px` });
  else el.classList.add('bottom');
  document.body.append(el);
  DROP.el = el;
  DROP.hot = false;
}
function dropOver(x, y) {
  if (!DROP.el) return false;
  const r = DROP.el.getBoundingClientRect();
  const hot = x >= r.left - 12 && x <= r.right + 12 && y >= r.top - 24 && y <= r.bottom + 12;
  if (hot !== DROP.hot) { DROP.hot = hot; DROP.el.classList.toggle('hot', hot); if (hot) navigator.vibrate?.(8); }
  return hot;
}
// `done`: it was dropped there (a moment of "Plays next" first).
function dropHide(done = false) {
  const el = DROP.el;
  DROP.el = null;
  DROP.hot = false;
  if (!el) return;
  if (!done) { el.remove(); return; }
  el.classList.add('done');
  el.innerHTML = `${ic('check')}<span>Plays next</span>`;
  setTimeout(() => el.remove(), 700);
}
/* `sel`: the rows in `box`; `next(row)` queues its song next; `menu(row)` (may be null) opens its
   menu. Set again whenever the list is drawn (its listeners are added once). */
function songDrag(box, sel, next, menu) {
  box._sd = { sel, next, menu };
  if (box._sdOn) return;
  box._sdOn = true;
  let g = null;
  let quiet = 0, touchAt = 0;
  const ghostAt = () => { if (g?.ghost) g.ghost.style.transform = `translate(${g.x - g.gw / 2}px, ${g.y - 76}px)`; }; // (above the finger, clear of the drop area's words)
  const lift = () => {
    if (!g || g.mode !== 'wait' || !g.row.isConnected) return;
    g.mode = 'held';
    navigator.vibrate?.(12);
    g.row.classList.add('held');
    // A small copy of the song (its name) that follows the finger.
    const gh = document.createElement('div');
    gh.className = 'song-ghost';
    gh.textContent = (g.row.querySelector('b')?.textContent || '').trim();
    document.body.append(gh);
    g.ghost = gh;
    g.gw = gh.offsetWidth;
    ghostAt();
    dropShow();
  };
  const end = (cancelled) => {
    const x = g;
    g = null;
    if (!x) return;
    clearTimeout(x.timer);
    if (x.mode === 'wait') return;
    quiet = Date.now() + 450;
    x.row.classList.remove('held');
    x.ghost?.remove();
    const on = !cancelled && x.mode === 'drag' && DROP.hot;
    dropHide(on);
    if (on) box._sd.next(x.row);
    else if (!cancelled && x.mode === 'held') box._sd.menu?.(x.row);
  };
  box.addEventListener('touchstart', (e) => {
    touchAt = Date.now();
    if (e.touches.length !== 1) { end(true); return; }
    const row = e.target.closest(box._sd.sel);
    if (!row || e.target.closest('button, .stars, input') || g) return;
    const t = e.touches[0];
    g = { row, x0: t.clientX, y0: t.clientY, x: t.clientX, y: t.clientY, mode: 'wait' };
    g.timer = setTimeout(lift, 420);
  }, { passive: true });
  box.addEventListener('touchmove', (e) => {
    if (!g) return;
    const t = e.touches[0];
    g.x = t.clientX;
    g.y = t.clientY;
    if (g.mode === 'wait') { if (Math.abs(g.x - g.x0) > 10 || Math.abs(g.y - g.y0) > 10) { clearTimeout(g.timer); g = null; } return; } // scrolling
    if (e.cancelable) e.preventDefault();
    if (g.mode === 'held' && Math.hypot(g.x - g.x0, g.y - g.y0) > 8) g.mode = 'drag';
    ghostAt();
    dropOver(g.x, g.y);
  }, { passive: false });
  box.addEventListener('touchend', () => end(false));
  box.addEventListener('touchcancel', () => end(true));
  // A long press is ours here (it lifts the song), not the phone's menu; nor a tap after it.
  box.addEventListener('contextmenu', (e) => { if (Date.now() - touchAt < 900) { e.preventDefault(); e.stopImmediatePropagation(); } }, true);
  box.addEventListener('click', (e) => { if (Date.now() < quiet) { e.stopPropagation(); e.preventDefault(); } }, true);
}
// Stop the music and empty the queue (the queue's Clear; holding the mini player's play button).
function stopAll() {
  castEnd(true, false);
  P.audio.stop();
  P.queue = []; P.idx = -1; P.back = []; P.fwd = []; P.order = []; P.next = null;
  renderDock();
  markPlaying();
  saveQueue();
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
  $('#qClear', d).onclick = () => { closeDrawer(); stopAll(); };
  const playing = $('.li.playing', d);
  if (playing) playing.scrollIntoView({ block: 'center' });
}

