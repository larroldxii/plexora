'use strict';
/* Plexora's page, part 10 of 16 (index.html loads them in order): playlists, and copying them out (CSV, Spotify). */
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
    <div class="pl-look-row"><label class="check"><input type="checkbox" data-songs-glass ${CUSTOM.songsGlass ? 'checked' : ''}> Glass panel behind the songs</label></div>
    <p class="hint">For every playlist (the song panel and its colour for albums and artists too). It's also in Customize › Album, artist and playlist pages.</p>`;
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
  body.onchange = (e) => {
    if (e.target.matches('[data-plglass-any]')) set((x) => { x.plGlass = e.target.value.toLowerCase(); });
    if (e.target.matches('[data-songs-glass]')) set((x) => { x.songsGlass = e.target.checked; });
  };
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
/* Shuffle, Play and the rest: on a phone, a centred row under the cover (there's no room beside it);
   wider (landscape, an unfolded Fold, a PC), beside the cover under the name, as on an album's page,
   so the songs start higher. Moved again when the window changes width (folding, turning). */
function plPlaceBtns() {
  const btns = $('#plPage .pl-btns');
  const info = $('#plPage .pl-info');
  if (!btns || !info) return;
  if (NARROW()) { if (btns.parentElement !== $('#plPage')) $('#plPage .pl-head').after(btns); }
  else if (btns.parentElement !== info) info.querySelector(':scope > div').after(btns);
}
NARROW_MQ.addEventListener('change', plPlaceBtns);

// How each playlist's songs are listed, while the app is open: only here, Plex keeps its own order.
const PL_SORT = new Map();
const PL_SORTS = [['', 'My order', 'playlist'], ['title', 'Title', 'tracks'], ['artist', 'Artist', 'artist'], ['album', 'Album', 'album'], ['new', 'Newest added', 'plus']];
const plSortFn = (by) => {
  const name = (x) => String(x || '').replace(/^(the|an|a) /i, '');
  const album = (a, b) => trCmp(a.album, b.album) || (a.disc || 0) - (b.disc || 0) || (a.track || 0) - (b.track || 0);
  return {
    title: (a, b) => trCmp(a.title, b.title),
    artist: (a, b) => trCmp(name(a.artist), name(b.artist)) || album(a, b),
    album,
    new: (a, b) => (+b.item_id || 0) - (+a.item_id || 0), // (Plex numbers a playlist's entries as they're added)
  }[by];
};
const plPlain = (x) => String(x || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();

/* ---------- mixing, on a playlist's page ----------
   What playing them mixed needs is in 03-player.js; how it's worked out and sounds is in the app
   (core/src/mix.rs, core/src/player/blend.rs). */
const MIX_FACTS = new Map(); // Plex key -> { bpm, key, name }, or null when it couldn't be heard
const plSorts = (key) => (mixOn(key) ? [...PL_SORTS, ['mix', 'Smoothest mix', 'mix']] : PL_SORTS);
function mixTag(k) {
  const f = MIX_FACTS.get(k);
  const parts = f ? [f.bpm ? `<i title="${f.bpm} beats a minute">${f.bpm}</i>` : '', f.key ? `<i title="${esc(f.name)}">${esc(f.key)}</i>` : ''].filter(Boolean) : [];
  return `<span class="pl-mk" data-mixkey="${esc(k || '')}">${parts.join('')}</span>`;
}
// One of the songs of a transition: its tempo, key and length at its end.
function mixSong(t) {
  const f = MIX_FACTS.get(t.key);
  const at = f?.key ? (parseInt(f.key, 10) * 30 + 140) % 360 : 0; // (each place on the wheel has a colour, neighbours nearly the same)
  return `<div class="mxt-song" data-song="${esc(t.key)}"><span class="ar-sart">${t.art_url ? `<img src="${esc(t.art_url)}" alt="">` : ic('tracks')}</span><span class="ar-st"><b>${esc(t.title)}</b><small>${esc(t.artist)}</small></span>
      <span class="mxt-f">${f?.bpm ? `<b>${f.bpm} BPM</b>` : ''}<small>${f?.key ? `<i title="${esc(f.name)}" style="background:hsl(${at} 80% 68%)">${esc(f.key)}</i>` : ''}${t.duration ? fmtDur(t.duration) : ''}</small></span></div>`;
}
const mixPlain = (style) => style === 'cut' || style === 'off'; // it has no length
const mixMoved = (s) => s.style !== 'off' && (s.out != null || s.into != null);
function mixName(own) {
  const s = own || { style: 'auto', beats: 0 };
  return [MIX_STYLES.find(([v]) => v === s.style)?.[1] || 'Auto', s.beats && !mixPlain(s.style) ? MIX_LENGTHS.find(([v]) => v === s.beats)?.[1].toLowerCase() || `${s.beats} beats` : '', mixMoved(s) ? 'moved' : ''].filter(Boolean).join(' · ');
}
function mixChip(key, a, b, n) {
  const own = mixOwn(key, a, b);
  return `<div class="pl-tr"><button data-mixat="${n}" class="${own ? 'own' : ''}" aria-label="From ${esc(a.title)} to ${esc(b.title)}: ${esc(mixName(own))}. Change">${ic('mix')}${esc(mixName(own))}</button></div>`;
}
// The songs in the order in which each goes best into the next, from the first on: a tempo close by
// (half or double counts as the same), and a key beside it on the Camelot wheel. Songs without
// either come last, in their own order. (Mixing.kt has the same.)
function mixFar(a, b) {
  const r = [1, 2, 0.5].map((k) => Math.abs(Math.log2((b.bpm * k) / a.bpm))).sort((x, y) => x - y)[0];
  const na = parseInt(a.key, 10);
  const nb = parseInt(b.key, 10);
  if (!na || !nb) return r * 12 + 1.5;
  const d = Math.abs(na - nb);
  return r * 12 + Math.min(d, 12 - d) * 0.5 + (a.key.slice(-1) === b.key.slice(-1) ? 0 : 0.5);
}
function mixOrder(tracks) {
  const known = (t) => MIX_FACTS.get(t.key)?.bpm;
  const left = tracks.filter(known);
  const out = left.splice(0, 1);
  while (left.length) {
    const from = MIX_FACTS.get(out.at(-1).key);
    let best = 0;
    left.forEach((t, i) => { if (mixFar(from, MIX_FACTS.get(t.key)) < mixFar(from, MIX_FACTS.get(left[best].key))) best = i; });
    out.push(...left.splice(best, 1));
  }
  return [...out, ...tracks.filter((t) => !known(t))];
}
/* Songs from the whole library that go well after a song, or after one of a playlist's (seeds): the
   beats fall together, and best of all the keys go together too. It knows that of the songs it has
   listened to, so while the window is open it listens to more, those that sound most like them first.
   list: { title, not, add } when it's for a playlist: the keys it has, and what puts a song in it
   after one of the seeds (not for a smart one). (MixFindSheet.kt has the same.) */
async function mixFindFor(t, list) {
  if (needPlex()) return;
  const key = await inPlexAs(t);
  if (!key) { toast(`“${t.title}” isn't in your Plex library.`, 'warn'); return; }
  mixFinder([{ ...t, key }], list);
}
const MIX_FIND_SEEDS = 8; // of a playlist, at least so many are listened to before others are looked for
async function mixFinder(seeds, list = null) {
  const one = seeds.length === 1 ? seeds[0] : null;
  const into = list?.add ? list : null;
  const m = modal('Songs that mix well', `${one ? '<div id="mfSong"></div>' : ''}<p class="hint" id="mfSay" role="status"></p><div id="mfList"></div>`,
    `${list ? '' : '<button class="btn ghost" id="mfSave" hidden>Save as a playlist…</button>'}<button class="btn primary" data-close>Done</button>`);
  m.classList.add('mf-modal');
  const open = () => m.isConnected;
  const songs = new Map(); // key -> the song, or null when Plex doesn't have it any more
  const rows = []; // what was found, each staying where it is: { t, fit }
  const added = new Set();
  const nameOf = (t) => plPlain(`${t.artist}|${t.title}`);
  const names = new Set(seeds.map(nameOf));
  const say = (text) => { if (open()) $('#mfSay', m).textContent = text; };
  const head = () => { if (one) $('#mfSong', m).innerHTML = mixSong(one); };
  const fetchSongs = async (keys) => {
    const want = keys.filter((k) => !songs.has(k));
    for (let i = 0; i < want.length; i += 100) {
      const part = want.slice(i, i + 100);
      const got = await invoke('plex_tracks', { keys: part }).catch(() => []);
      part.forEach((k) => songs.set(k, got.find((t) => t.key === k) || null));
    }
  };
  const listen = async (t) => {
    if (!MIX_FACTS.has(t.key)) MIX_FACTS.set(t.key, await invoke('mix_listen', { req: trackReq(t, 0) }).catch(() => null));
    document.dispatchEvent(new CustomEvent('mh-heard', { detail: t.key }));
  };
  const known = async (keys) => { for (const [k, f] of Object.entries(await invoke('mix_known', { keys }).catch(() => null) || {})) MIX_FACTS.set(k, f); };
  const row = ({ t, fit }, i) => {
    const to = one ? '' : seeds.find((x) => x.key === fit.to)?.title;
    const how = to ? `After “${to}” · ${fit.how}` : fit.how[0].toUpperCase() + fit.how.slice(1);
    const has = added.has(t.key);
    return `<div class="mf-row"><span class="ar-sart">${t.art_url ? `<img src="${esc(t.art_url)}" alt="" loading="lazy">` : ic('tracks')}</span>
      <span class="ar-st"><b>${esc(t.title)}</b><small>${esc(t.artist)}</small><small class="mf-how">${esc(how)}</small></span>${mixTag(t.key)}
      <button class="iconbtn" data-mf-next="${i}" title="Play next" aria-label="Play ${esc(t.title)} next">${ic('next')}</button>
      <button class="iconbtn" data-mf-add="${i}" ${has ? 'disabled' : ''} title="${into ? (has ? 'Added' : `Add to ${esc(into.title)}`) : 'Add to playlist…'}" aria-label="${has ? 'Added' : 'Add'} ${esc(t.title)}${has ? '' : into ? ` to ${esc(into.title)}` : ' to a playlist'}">${ic(has ? 'check' : into ? 'plus' : 'playlistAdd')}</button></div>`;
  };
  const draw = () => {
    if (!open()) return;
    const group = (title, keys) => { const l = rows.map((r, i) => (r.fit.keys === keys ? row(r, i) : '')).join(''); return l && `<h3 class="mf-head">${title}</h3>${l}`; };
    $('#mfList', m).innerHTML = group('Beats and keys go together', true) + group('Only the beats go together', false);
    if ($('#mfSave', m)) $('#mfSave', m).hidden = !one || !rows.length;
  };
  // What's known by now; new finds come under the ones that are there.
  let near = { keys: [], alike: false };
  const look = async () => {
    const got = await invoke('mix_fits', { seeds: seeds.map((t) => t.key), alike: near.alike ? near.keys : [], not: list?.not() || [] }).catch(() => null) || [];
    const there = new Set(rows.map((r) => r.t.key));
    const fresh = [true, false].flatMap((k) => got.filter((f) => f.keys === k).slice(0, 60)).filter((f) => !there.has(f.key));
    await fetchSongs(fresh.map((f) => f.key));
    for (const fit of fresh) {
      const t = songs.get(fit.key);
      // (not one rated low, nor another version of a song that's here)
      if (!t || (!t.stream_url && !t.transcode_url) || (t.rating > 0 && t.rating < 5) || names.has(nameOf(t))) continue;
      names.add(nameOf(t));
      MIX_FACTS.set(t.key, fit.shown);
      rows.push({ t, fit });
    }
    draw();
  };
  m.onclick = async (e) => {
    const next = e.target.closest('[data-mf-next]');
    if (next) { enqueue([{ ...rows[+next.dataset.mfNext].t }], true); return; }
    const add = e.target.closest('[data-mf-add]');
    if (!add) return;
    const { t, fit } = rows[+add.dataset.mfAdd];
    if (!into) { npAddToPlaylist(add, t); return; }
    if (added.has(t.key)) return;
    added.add(t.key);
    draw();
    if (!(await into.add(t, fit.to))) { added.delete(t.key); draw(); }
  };
  if ($('#mfSave', m)) {
    $('#mfSave', m).onclick = () => {
      const best = rows.filter((r) => r.fit.keys);
      const l = mixOrder([one, ...(best.length ? best : rows).map((r) => r.t)]);
      listSave(`${one.title} mix`, l.map((t) => t.key), 'They run into each other when you play it: Mix is on for it.', (key) => mixSet(key, (x) => { x.on = true; }));
    };
  }

  head();
  say('Looking through your library…');
  await known(seeds.map((t) => t.key));
  await fetchSongs((one ? seeds : seeds.filter((t) => !MIX_FACTS.has(t.key)).slice(0, MIX_FIND_SEEDS)).map((t) => t.key));
  const beat = (t) => MIX_FACTS.get(t.key)?.bpm;
  head();
  for (const t of seeds) {
    if (!open()) return;
    if (seeds.filter(beat).length >= Math.min(seeds.length, MIX_FIND_SEEDS)) break;
    const s = songs.get(t.key);
    if (MIX_FACTS.has(t.key) || !s || onMobile()) continue;
    say(`Listening to “${t.title}” for its tempo and key…`);
    await listen(s);
    head();
  }
  if (!open()) return;
  const from = seeds.filter(beat);
  if (!from.length) {
    const wait = onMobile() && seeds.some((t) => !MIX_FACTS.has(t.key));
    say(wait ? `Plexora has to listen to ${one ? `“${one.title}”` : 'these songs'} first. It waits for Wi-Fi with that, as this connection counts as mobile data.`
      : one && !MIX_FACTS.get(one.key) ? `Plexora couldn't listen to “${one.title}”, so it can't tell what mixes well with it.`
      : `Plexora hears no steady beat in ${one ? `“${one.title}”` : 'these songs'}, so it can't tell what mixes well with ${one ? 'it' : 'them'}.`);
    return;
  }
  near = await invoke('mix_near', { keys: from.map((t) => t.key) }).catch(() => null) || near;
  await known(near.keys);
  await look();
  const like = near.alike ? `songs that sound like ${one ? 'it' : 'them'}` : `songs by the same artist or of the same genre`;
  const left = () => near.keys.filter((k) => !MIX_FACTS.has(k) && songs.get(k) !== null);
  let keys = left();
  while (open() && keys.length && !onMobile()) {
    say(`Listening to ${like}: ${(near.keys.length - keys.length).toLocaleString()} of ${near.keys.length.toLocaleString()}. What fits shows up here.`);
    if (!songs.has(keys[0])) await fetchSongs(keys.slice(0, 40));
    const t = songs.get(keys[0]);
    if (t && open()) { await listen(t); if (open() && MIX_FACTS.get(t.key)?.bpm) await look(); }
    keys = left();
  }
  say(keys.length ? 'These are from the songs Plexora has listened to. It listens to more once you\'re on Wi-Fi.'
    : rows.length ? 'Plexora picks from every song it has listened to, so it finds more as you mix more playlists.'
    : 'None of the songs Plexora has listened to go well with this. It finds more as you mix more playlists.');
}
// Between two songs: how the one goes into the other. What's picked counts straight away. The songs
// are drawn as they're heard, one above the other: dragged sideways, the mix falls somewhere else in
// them, and its end can be dragged too. On them, what's heard of each during the mix, as lines to
// draw; and as it plays, a line that goes along. (MixEditor.kt has the same.)
const MIX_LINES = [['Volume', 'all of it', 'silent', '#6fd6ff'], ['Bass', 'all of it', 'none', '#ffd84d'], ['Treble', 'all of it', 'none', '#b6f27a'], ['Filter', 'only the high notes', 'only the low notes', '#e9a2ff']];
const MIX_BLEND = { a: [[1, 0.87, 0.82, 0.62, 0], [1, 1, 0.5, 0, 0], [1, 1, 1, 1, 1], [0, 0, 0, 0, 0]], b: [[0, 0.62, 0.82, 0.87, 1], [0, 0, 0.5, 1, 1], [1, 1, 1, 1, 1], [0, 0, 0, 0, 0]] };
let MIX_FIRST = []; // the two songs whose transition is open: listened to before the others
// The mix takes this much of the width, after this much of the song before it; a shorter one than
// `least` seconds isn't drawn any wider. Then heights: above a song, a song, between the two.
const MIX_VIEW = { part: 0.7, ahead: 0.17, least: 4, soon: 2.5, top: 14, row: 112, gap: 34 };
const mixBars = (beats) => (beats % 4 ? plural(beats, 'beat') : plural(beats / 4, 'bar'));
// Where these lines start and end, a jump would be heard otherwise (Curves in core/src/mix.rs).
const mixFixed = (first, line, i) => (first ? i === 0 || (line === 0 && i === 4) : i === 4);
function mixPanel(key, a, b, changed, hear) {
  const V = MIX_VIEW;
  const now = () => mixOwn(key, a, b) || { style: 'auto', beats: 0 };
  const song = mixSong;
  const seg = (name, list, cur) => `<div class="seg" role="group" aria-label="${name}">${list.map(([v, l]) => `<button class="${cur === v ? 'on' : ''}" data-mx-${name.toLowerCase()}="${v}" aria-pressed="${cur === v}">${l}</button>`).join('')}</div>`;
  const m = modal('Transition', `${song(a)}
    <div class="mxt" id="mxTime">
      <canvas aria-hidden="true"></canvas>
      <div class="mxt-w" data-w="a" tabindex="0" role="slider" aria-label="Where the mix starts in ${esc(a.title)}" style="top:${V.top}px;height:${V.row}px"></div>
      <div class="mxt-w" data-w="b" tabindex="0" role="slider" aria-label="Where ${esc(b.title)} starts from" style="top:${V.top + V.row + V.gap}px;height:${V.row}px"></div>
      <div class="mxt-len" data-w="len" tabindex="0" role="slider" aria-label="How long the mix is" style="top:${V.top + V.row + V.gap / 2 - 20}px"></div>
      <div id="mxPts"></div>
      <span class="mxt-now" id="mxNow" hidden></span>
      <button class="mxt-play" id="mxHear" style="top:${V.top + V.row + V.gap / 2 - 18}px;left:${(V.ahead + V.part / 2) * 100}%"></button>
      <button class="mxt-bars" id="mxLen" aria-haspopup="menu" style="left:${(V.ahead + V.part / 2) * 100}%"></button>
    </div>
    ${song(b)}
    <div class="pl-look-row" id="mxDraw"><div class="seg" role="group" aria-label="What you hear">${MIX_LINES.map(([l], i) => `<button data-line="${i}">${l}</button>`).join('')}</div><p class="hint" id="mxTip"></p></div>
    <div id="mxSet"></div>`, '<button class="btn ghost" id="mxAgain" hidden>Start over</button><button class="btn primary" data-close>Done</button>', true);
  const time = $('#mxTime', m);
  let plan = null;
  let waves = [null, null];
  let line = 0;
  let held = null; // what's being dragged: { w, dx } sideways, or { curves } for a point
  let secs = 12; // how many seconds the mix is and how many are drawn, on their way to what they should be
  let shown = 12 / V.part;
  let still = true;
  const lines = () => held?.curves || now().curves || plan?.curves || MIX_BLEND;
  const set = (s) => {
    const auto = s.style === 'auto' && !s.beats && s.out == null && s.into == null;
    mixSet(key, (l) => { if (auto) delete l.own[mixPair(a, b)]; else l.own[mixPair(a, b)] = s; });
    changed();
    return draw();
  };
  const loud = (w, from, to) => {
    if (!w) return from >= 0 ? 0.3 : 0;
    const [x, at] = from >= w.tail_at ? [w.tail, w.tail_at] : [w.head, 0];
    const i = (from - at) * 10;
    const k = Math.floor(i);
    // (drawn finer than it's known, it goes evenly from one to the next)
    if (to - from < 0.1) return ((x[k] || 0) + ((x[k + 1] || 0) - (x[k] || 0)) * (i - k)) / 255;
    let v = 0;
    for (let n = Math.max(0, k); n <= (to - at) * 10 && n < x.length; n++) v = Math.max(v, x[n]);
    return v / 255;
  };
  const scale = () => time.clientWidth / shown;
  const lengthNow = () => (held?.w === 'len' ? Math.max(plan.beat, Math.min(plan.secs + held.dx / scale(), Math.max(1, Math.floor(plan.most)) * plan.beat, shown * (1 - V.ahead - 0.02))) : secs);
  const topOf = (row) => V.top + row * (V.row + V.gap);
  const yOf = (l, v) => V.row * (l === 3 ? (1 - v) / 2 : 1 - v);
  // All of it, as far as it's been dragged.
  const drawTime = () => {
    const [w, h, r] = [time.clientWidth, time.clientHeight, devicePixelRatio || 1];
    if (!w) return;
    const c = $('canvas', time);
    if (c.width !== Math.round(w * r) || c.height !== Math.round(h * r)) { c.width = Math.round(w * r); c.height = Math.round(h * r); }
    const g = c.getContext('2d');
    g.setTransform(r, 0, 0, r, 0, 0);
    g.clearRect(0, 0, w, h);
    const css = getComputedStyle(time);
    const plain = mixPlain(now().style);
    const len = plain ? 0 : lengthNow();
    const pps = scale();
    const x0 = w * V.ahead;
    const wide = len * pps;
    const foot = h - 14;
    // The mix, with its beats.
    if (!plain) {
      g.fillStyle = css.getPropertyValue('--mxt-in');
      g.beginPath(); g.roundRect(x0, 0, wide, foot, 10); g.fill();
      g.fillStyle = 'rgb(255 255 255 / .045)';
      if (plan) for (let k = 1; k < Math.floor(len / plan.beat + 0.01); k += 2) g.fillRect(x0 + k * plan.beat * pps, 0, plan.beat * pps, foot);
    }
    if (plan) [['a', waves[0]], ['b', waves[1]]].forEach(([n, wave], row) => {
      const mid = topOf(row) + V.row / 2;
      g.fillStyle = css.getPropertyValue(`--mxt-${n}`);
      // Each bar is always of the same moment of its song, and moves along with it.
      const start = (row ? plan.into : plan.at) - (held?.w === n ? held.dx / pps : 0);
      const bar = 3 / pps;
      for (let k = Math.max(0, Math.floor((start - shown * V.ahead) / bar)); ; k++) {
        const u = k * bar - start;
        const t = !row && u > 0 ? u / plan.rate : u;
        const x = x0 + t * pps;
        if (x > w) break;
        g.globalAlpha = (row ? t >= 0 : t < len) ? 0.85 : 0.25;
        const y = Math.max(1, loud(wave, k * bar, (k + 1) * bar) * V.row * 0.4);
        g.fillRect(x, mid - y, 2, y * 2);
      }
      g.globalAlpha = 1;
    });
    const curves = lines();
    if (plain) {
      g.fillStyle = '#ffffffb0';
      g.fillRect(x0 - 1, 0, 2, foot);
    } else {
      // The lines: the one being drawn over the others.
      g.lineJoin = 'round';
      MIX_LINES.map((l, i) => i).sort((p, q) => (p === line) - (q === line)).forEach((l) => ['a', 'b'].forEach((n, row) => {
        const v = curves[n][l];
        if (l !== line && v.every((x) => x === (l === 3 ? 0 : 1))) return;
        g.beginPath();
        v.forEach((x, i) => g.lineTo(x0 + (wide * i) / 4, topOf(row) + yOf(l, x)));
        if (l === line) { g.strokeStyle = 'rgb(0 0 0 / .55)'; g.lineWidth = 6; g.stroke(); }
        g.globalAlpha = l === line ? 1 : 0.45;
        g.strokeStyle = MIX_LINES[l][3];
        g.lineWidth = l === line ? 2.5 : 1.5;
        g.stroke();
        g.globalAlpha = 1;
      }));
    }
    $('.mxt-len', time).style.left = `${x0 + wide}px`;
    const pts = $('#mxPts', time);
    pts.hidden = plain;
    ['a', 'b'].forEach((n, row) => curves[n][line].forEach((v, i) => {
      const e = pts.children[row * 5 + i];
      if (!e) return;
      e.style.left = `${x0 + (wide * i) / 4}px`;
      e.style.top = `${topOf(row) + yOf(line, v)}px`;
      e.setAttribute('aria-valuenow', Math.round(v * 100));
    }));
    if (!plain && plan) $('#mxLen', time).innerHTML = `${mixBars(Math.round(len / plan.beat))}${ic('down')}`;
  };
  const drawPoints = () => {
    $$('[data-line]', m).forEach((x) => { x.classList.toggle('on', +x.dataset.line === line); x.setAttribute('aria-pressed', +x.dataset.line === line); });
    const [name, top, low, color] = MIX_LINES[line];
    $('#mxTip', m).textContent = `Drag the points: at the top ${top}, at the bottom ${low}.${plan ? ' Drag a song sideways to choose where they meet, and the grip at the mix\'s end for its length.' : ''}`;
    $('#mxPts', time).innerHTML = [a, b].map((t, row) => [0, 1, 2, 3, 4].map((i) => (mixFixed(!row, line, i) ? `<span class="mxt-pt fix" style="--c:${color}"></span>`
      : `<span class="mxt-pt" data-pt="${row}${i}" tabindex="0" role="slider" aria-orientation="vertical" aria-label="${name} of ${esc(t.title)}, ${['at the start', 'a quarter in', 'halfway', 'three quarters in', 'at the end'][i]}" aria-valuemin="${line === 3 ? -100 : 0}" aria-valuemax="100" style="--c:${color}"></span>`)).join('')).join('');
    drawTime();
  };
  // Lets the length and what's drawn go to what they should be.
  const settle = () => {
    if (!still || !plan) return;
    still = false;
    let last = performance.now();
    const step = (t) => {
      const [s, w] = [plan ? plan.secs : secs, Math.max(plan ? plan.secs : secs, V.least) / V.part];
      const by = 1 - Math.exp(-Math.max(1, t - last) / 45);
      last = t;
      if (held?.w !== 'len') { secs += (s - secs) * by; shown += (w - shown) * by; }
      still = held?.w === 'len' || Math.abs(s - secs) + Math.abs(w - shown) < 0.01;
      if (still && held?.w !== 'len') { secs = s; shown = w; }
      drawTime();
      if (!still && m.isConnected) requestAnimationFrame(step);
    };
    requestAnimationFrame(step);
  };
  // How far into the mix it's playing, in seconds; null when it isn't.
  const playing = () => {
    if (!plan || CAST.on || P.audio.paused) return null;
    const cur = curTrack()?.key;
    const at = P.audio.currentTime || 0;
    const t = cur === a.key ? (at > plan.at ? (at - plan.at) / plan.rate : at - plan.at) : cur === b.key && P.back.at(-1)?.key === a.key ? at - plan.into : null;
    return t;
  };
  let was;
  let trying = false; // started here: it stops where what's drawn ends
  let waiting = 0; // since when the next song is being fetched, for the mix to be on time
  let at = null;
  let said = null;
  let last = performance.now();
  const follow = () => {
    if (!m.isConnected) return;
    const clock = performance.now();
    const by = (clock - last) / 1000;
    last = clock;
    if (waiting) {
      const s = P.audio.s;
      if (curTrack()?.key !== a.key || !P.audio.paused) waiting = 0;
      else if (P.audio.error) { waiting = 0; trying = false; }
      else if ((s.id === P.curId && s.ready && s.state !== 'loading') || clock - waiting > 12000) { waiting = 0; P.audio.play(); }
    } else if (P.audio.paused) trying = false;
    // Led to where the player says it is, which comes a little unevenly.
    const p = playing();
    at = p == null || at == null || Math.abs(p - at) > 1 ? p : p === said ? at : Math.max(at, at + by + (p - at - by) * 0.1);
    said = p;
    const end = shown * (1 - V.ahead);
    if (trying && at != null && at > end) { trying = false; P.audio.pause(); }
    const t = at != null && at < end && at > -shown * V.ahead - (trying ? 5 : 0) ? at : null;
    const mark = $('#mxNow', time);
    mark.hidden = t == null;
    // (until it comes to what's drawn, it waits at the side)
    if (t != null) mark.style.transform = `translateX(${Math.max(0, (V.ahead + t / shown) * time.clientWidth - 1)}px)`;
    const does = waiting ? 'wait' : t != null || trying ? 'stop' : 'play';
    if (was !== does) {
      was = does;
      const hearIt = $('#mxHear', time);
      hearIt.innerHTML = was === 'wait' ? '<span class="mxt-wait"></span>' : ic(was);
      hearIt.title = was === 'play' ? 'Hear it' : 'Stop';
      hearIt.setAttribute('aria-label', hearIt.title);
    }
    requestAnimationFrame(follow);
  };
  const draw = async () => {
    const s = now();
    const plain = mixPlain(s.style);
    $('#mxSet', m).innerHTML = `<div class="pl-look-row"><span class="k">Style</span>${seg('Style', MIX_STYLES, s.style)}<p class="hint">${MIX_STYLES.find(([v]) => v === s.style)[2]}</p><p class="hint" id="mxPlan"></p></div>`;
    $('#mxAgain', m).hidden = !mixOwn(key, a, b);
    const next = await invoke('mix_plan', { a: a.key, b: b.key, ask: s }).catch(() => null);
    const say = $('#mxPlan', m);
    if (!say || JSON.stringify(now()) !== JSON.stringify(s)) return;
    const first = !plan && next;
    plan = next;
    const heard = MIX_FACTS.get(a.key) && MIX_FACTS.get(b.key);
    const not = [a, b].find((t) => MIX_FACTS.get(t.key) === null);
    say.textContent = s.style === 'off' ? '' : !plan ? (heard ? 'These songs are too short to mix.' : not ? `Plexora couldn't listen to “${not.title}”, so one song just fades into the other.` : onMobile() ? 'Plexora listens to both songs once you\'re on Wi-Fi. Until then, one just fades into the other.' : 'Plexora is listening to these songs. Their waveforms show here in a moment. Until then, one just fades into the other.')
      : s.style === 'cut' ? '' : [`${MIX_STYLES.find(([v]) => v === plan.style)[1]}, ${Math.max(1, Math.round(plan.secs))} seconds.`, plan.in_time ? 'Their beats fall together.' : 'Their tempos are too far apart to match the beats.', plan.keys_fit ? 'Their keys go together.' : ''].filter(Boolean).join(' ');
    time.hidden = s.style === 'off';
    $('#mxHear', m).hidden = !plan;
    $('#mxDraw', m).hidden = plain;
    $('.mxt-len', time).hidden = $('#mxLen', time).hidden = plain || !plan;
    if (plan) {
      $('[data-w="a"]', time).setAttribute('aria-valuetext', fmtDur(plan.at));
      $('[data-w="b"]', time).setAttribute('aria-valuetext', fmtDur(plan.into));
      $('[data-w="len"]', time).setAttribute('aria-valuetext', mixBars(Math.round(plan.secs / plan.beat)));
      if (first) { secs = plan.secs; shown = Math.max(secs, V.least) / V.part; $('#mxPts', time).innerHTML = ''; }
    }
    if (!$('#mxPts', time).children.length) drawPoints(); else drawTime();
    settle();
  };
  $('#mxSet', m).onclick = (e) => {
    const x = e.target.closest('[data-mx-style]');
    if (!x) return;
    const s = { ...now(), style: x.dataset.mxStyle };
    const curves = lines(); // (what's heard now, to go on from)
    if (s.style === 'own') s.curves = curves; else delete s.curves;
    set(s).then(() => { if (s.style === 'own') time.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); });
  };
  $('#mxAgain', m).onclick = () => set({ style: 'auto', beats: 0 });
  $('#mxLen', m).onclick = (e) => {
    const r = e.currentTarget.getBoundingClientRect();
    contextMenu(r.left, r.top, MIX_LENGTHS.map(([beats, l]) => ({ icon: now().beats === beats ? 'check' : 'mix', label: l, hint: beats ? mixBars(beats) : 'What suits the two songs', run: () => set({ ...now(), beats }) })));
  };
  // By so many seconds; the core has them meet on the beat nearest to it.
  const move = (w, by) => {
    const s = { ...now() };
    const to = (v) => Math.max(0, Math.round(v * 1000) / 1000);
    if (w !== 'len') {
      // (the other song and the length stay as they are now, rather than being worked out anew)
      s.out = to(w === 'a' ? plan.at - by : s.out ?? plan.at);
      s.into = to(w === 'b' ? plan.into - by : s.into ?? plan.into);
      if (!s.beats && !mixPlain(s.style)) s.beats = Math.max(1, Math.round(plan.secs / plan.beat));
    } else s.beats = Math.min(Math.max(1, Math.round((plan.secs + by) / plan.beat)), Math.max(1, Math.floor(plan.most)));
    return set(s);
  };
  const point = (n, i, v) => {
    const c = lines();
    return { ...c, [n]: c[n].map((x, k) => (k === line ? x.map((o, j) => (j === i ? Math.round(v * 100) / 100 : o)) : x)) };
  };
  const own = (curves) => set({ ...now(), style: 'own', curves });
  time.onpointerdown = (e) => {
    const at = e.target.closest('[data-w], [data-pt]');
    if (!at || e.button || held) return;
    const { w, pt } = at.dataset;
    if (w && !plan) return;
    const [x, y] = [e.clientX, e.clientY];
    const [n, i] = pt ? [pt[0] === '1' ? 'b' : 'a', +pt[1]] : [];
    const from = pt ? lines()[n][line][i] : 0;
    held = pt ? {} : { w, dx: 0 };
    time.setPointerCapture(e.pointerId);
    at.classList.add('held');
    time.onpointermove = (ev) => {
      if (w) held.dx = ev.clientX - x;
      else if (held.curves || Math.abs(ev.clientY - y) > 2) {
        const low = line === 3 ? -1 : 0;
        const v = Math.min(1, Math.max(low, from - ((ev.clientY - y) / V.row) * (1 - low)));
        // (easy to find again: the filter's middle lets everything through)
        held.curves = point(n, i, line === 3 && Math.abs(v) < 0.08 ? 0 : v);
      }
      drawTime();
    };
    const over = async (keep) => {
      time.onpointermove = time.onpointerup = time.onpointercancel = null;
      at.classList.remove('held');
      const { dx, curves } = held;
      if (w === 'len') { secs = lengthNow(); }
      // (it stays where it was let go until it's known which beat that is)
      if (keep && curves) await own(curves);
      else if (keep && w && Math.abs(dx) > 2) await move(w, w === 'len' ? secs - plan.secs : dx / scale());
      held = null;
      still = true;
      drawTime();
      settle();
    };
    time.onpointerup = () => over(true);
    time.onpointercancel = () => over(false);
  };
  time.onkeydown = (e) => {
    const { w, pt } = e.target.dataset;
    const across = { ArrowLeft: -1, ArrowRight: 1 }[e.key];
    const up = { ArrowDown: -1, ArrowUp: 1 }[e.key];
    if (w && across && plan) { e.preventDefault(); move(w, across * plan.beat); }
    if (pt && up) {
      e.preventDefault();
      const n = pt[0] === '1' ? 'b' : 'a';
      own(point(n, +pt[1], Math.min(1, Math.max(line === 3 ? -1 : 0, lines()[n][line][+pt[1]] + up * 0.05))));
    }
  };
  $('#mxDraw', m).onclick = (e) => {
    const x = e.target.closest('[data-line]');
    if (!x) return;
    line = +x.dataset.line;
    drawPoints();
  };
  const sized = new ResizeObserver(() => { if (m.isConnected) drawTime(); else sized.disconnect(); });
  sized.observe(time);
  // From right before the next song comes in, once that's ready.
  $('#mxHear', m).onclick = () => {
    if (was !== 'play') { waiting = 0; trying = false; P.audio.pause(); return; }
    if (!plan) return;
    hear(Math.max(0, plan.at - Math.max(shown * V.ahead, V.soon)));
    if (!CAST.on) { trying = true; waiting = performance.now(); }
  };
  draw();
  follow();
  const look = () => Promise.all([a, b].map((t) => invoke('mix_wave', { key: t.key }).catch(() => null))).then((w) => { waves = w; drawTime(); });
  look();
  MIX_FIRST = [a.key, b.key];
  // One of them has been listened to since.
  const heardOne = (e) => {
    if (!m.isConnected) return document.removeEventListener('mh-heard', heardOne);
    [a, b].forEach((t, i) => { if (t.key === e.detail) $$('.mxt-song', m)[i].outerHTML = song(t); });
    if (e.detail === a.key || e.detail === b.key) { draw(); look(); }
  };
  document.addEventListener('mh-heard', heardOne);
}

async function viewPlaylist(key) {
  key = realKey(key);
  const draft = isDraft(key);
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
      <button class="pl-gbtn pl-mix" id="plMix" hidden></button>
      <button class="pl-gbtn" id="plShuf" title="Shuffle" aria-label="Shuffle ${esc(p.title)}" disabled>${ic('shuffle')}</button>
      <button class="ar-play pl-play" id="plPlay" aria-label="Play ${esc(p.title)}" disabled>${ic('play')}Play</button>
      <button class="pl-gbtn pl-fav" id="plFav"></button>
      <button class="pl-gbtn dl-btn" id="plDl" data-key="${esc(key)}" aria-haspopup="menu"></button>
      <button class="pl-gbtn" id="plMore" title="More" aria-label="More" aria-haspopup="menu">${ic('moreV')}</button>
    </div>
    <div class="pl-notes" id="plNotes"></div>
    <div class="pl-tools" id="plTools" hidden>
      <label class="pl-find">${ic('search')}<input type="search" id="plFind" placeholder="Find in this playlist" aria-label="Find in this playlist" autocomplete="off" enterkeyhint="search"></label>
      <button class="pl-sort" id="plSort" aria-haspopup="menu"></button>
    </div>
    <div class="ar-songs pl-songs" id="plSongs">${'<div class="ar-song pl-song wait"><span class="ar-sart"></span><span class="ar-st"><b></b><small></small></span></div>'.repeat(Math.max(1, Math.min(p.count || 6, 12)))}</div>
  </div>`;
  plPlaceBtns();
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
  $('#plDl').hidden = draft;
  favButton($('#plFav'), 'pl', key, p.title);
  let tracks = null;
  // No server, but downloaded: the songs as they were saved, played from this device.
  let offline = false;
  const songs = async () => tracks || call('plex_playlist_tracks', { key });
  bindArTop(() => shareList({ kind: 'playlist', title: p.title, pic: p.art_url || '', count: tracks?.length || p.count || 0, songs, keys: async () => (await songs()).map((t) => t.key) }));
  // CSVs go to a file and devices are synced from Windows: Windows only.
  $('#plMore').onclick = (e) => npMenuAt(e.currentTarget, [
    ...(tracks && !p.smart && !offline ? [{ icon: 'plus', label: 'Add songs…', run: () => addSongs(p) }] : []),
    ...(tracks?.some((t) => t.key) && !p.smart && !offline ? [{ icon: 'related', label: 'Add song by song…', hint: 'Add or skip songs like these as they play', run: () => { const l = tracks.filter((t) => t.key); buildStart(l[Math.floor(Math.random() * l.length)], p.title, p, l); } }] : []),
    ...(tracks?.length ? [
      { icon: 'next', label: 'Play next', run: () => enqueue(tracks.map((t) => ({ ...t })), true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue(tracks.map((t) => ({ ...t }))) },
      { icon: 'check', label: 'Select songs', run: () => pick([]) },
      ...(!offline ? [{ icon: 'mix', label: 'Find songs that mix well…', run: () => mixFinder([...new Map(tracks.filter((t) => t.key).map((t) => [t.key, t])).values()], p.smart ? { title: p.title, not: () => tracks.map((t) => t.key) } : finding()) }] : []),
      ...(!p.smart && !offline ? [{ icon: 'cleanup', label: 'Find duplicates…', run: () => findDups() }] : []),
      '-',
    ] : []),
    pinItem({ t: 'playlist', id: key, name: p.title }),
    { icon: 'palette', label: 'Background and glass…', hint: 'For every playlist', run: plLookPanel },
    ...(offline ? [] : [
      ...(p.smart ? [{ icon: 'sparkle', label: 'Edit rules…', run: () => smartEdit(p) }] : []),
      { icon: 'edit', label: 'Rename…', run: () => renamePlaylist(p) },
      { icon: 'edit', label: p.summary ? 'Edit description…' : 'Add a description…', run: () => describePlaylist(p) },
    ]),
    ...(offline || draft ? [] : [{ icon: 'image', label: 'Change cover…', run: () => changePlaylistCover(p) }]),
    ...(draft ? [] : [{ icon: 'share', label: 'Copy to Spotify…', run: () => copyToSpotify(p) }]),
    ...(IS_ANDROID || draft ? [] : [
      { icon: 'import', label: 'Save as CSV file…', run: () => exportPlaylistCsv(p) },
      { icon: 'device', label: 'Put on a device…', run: () => chooseDevice(`Put "${p.title}" on a device`, 'Its tracks are copied (and converted if needed), and a playlist file is written when the device supports it. Changes in Plex are picked up on every sync.', (cfg) => {
        cfg.selection.playlists = [...new Set([...(cfg.selection.playlists || []), key])];
        cfg.selection.playlist_names = { ...(cfg.selection.playlist_names || {}), [key]: p.title };
      }) },
    ]),
    ...(offline || !(S.plexPlaylists || []).some((x) => x.key === key) ? [] : ['-', { icon: 'trash', label: 'Delete playlist…', run: () => deletePlaylist(p) }]),
  ]);
  try {
    tracks = await call('plex_playlist_tracks', { key }, { quiet: !!kept });
  } catch (e) {
    tracks = kept ? await invoke('offline_tracks', { key }).catch(() => null) : null;
    if (!tracks) { if (stillHere()) $('#plSongs').innerHTML = /^Can't reach/.test(String(e)) ? '<p class="muted pl-away">Plex can\'t be reached, so the songs can\'t be listed now.</p>' : ''; return; }
    offline = true;
  }
  if (!stillHere()) return;
  const play = $('#plPlay');
  const shuf = $('#plShuf');
  play.onclick = () => playTracks(sorted(), 0, false, { from: `pl:${key}` });
  shuf.onclick = () => playTracks(tracks, 0, true, { from: `pl:${key}` });
  // Songs can be reordered and removed, except in smart playlists (Plex fills those from rules).
  // Each change shows at once and is sent to Plex in order; if Plex refuses, it's put back.
  const editable = !p.smart && !offline;
  // The songs as they're listed: sorted, and only the ones looked for. Playing one goes on through
  // the whole playlist from there, in the order listed.
  let find = '';
  let sel = null; // the songs picked, while picking
  const sortBy = () => PL_SORT.get(key) || '';
  const plain = () => !sortBy() && !find.trim(); // (only then can they be moved)
  const sorted = () => (sortBy() === 'mix' ? smooth() : sortBy() ? [...tracks].sort(plSortFn(sortBy())) : tracks);
  // Mixing: the order in which the songs go together best stays as it is while more are listened to.
  let smoothed = null;
  const smooth = () => {
    if (smoothed?.of !== tracks || smoothed.n !== tracks.length) smoothed = { of: tracks, n: tracks.length, list: mixOrder(tracks) };
    return smoothed.list;
  };
  const shown = () => {
    const words = plPlain(find).split(/\s+/).filter(Boolean);
    return words.length ? sorted().filter((t) => { const s = plPlain(`${t.title} ${t.artist} ${t.album}`); return words.every((w) => s.includes(w)); }) : sorted();
  };
  const playFrom = (t) => { const l = sorted(); playTracks(l, l.indexOf(t), false, { from: `pl:${key}` }); };
  let chain = Promise.resolve();
  const send = (fn) => (chain = chain.then(fn, fn));
  const refreshMeta = () => loadPlaylists().then(renderNav).catch(() => {});
  const stars = starsOn();
  // On a computer, songs are dragged to reorder them; on a phone, moved from their ⋮ menu (or a long-press).
  // (By touch, on the phone: hold a song, then drag it up or down; plTouchDrag.)
  const drag = editable && !NARROW() && !IS_ANDROID;
  // Songs Plex has that the scanned library doesn't only matter for syncing to devices (Windows), so
  // they're only pointed out when there is one.
  const local = S.source === 'local' && (S.devices.length > 0 || Object.keys(S.settings?.devices || {}).length > 0);
  const box = $('#plSongs');
  const draw = () => {
    if (!stillHere()) return;
    $('#plMeta').innerHTML = metaOf(tracks.length, tracks.reduce((n, t) => n + (t.duration || 0), 0));
    $('#plKind').textContent = offline ? 'Downloaded playlist' : p.smart ? 'Smart playlist' : 'Playlist';
    play.disabled = shuf.disabled = !tracks.length;
    $('#plTools').hidden = tracks.length < 2;
    $('#plSort').innerHTML = `${ic('down')}<span>${plSorts(key).find(([v]) => v === sortBy())[1]}</span>`;
    const missing = local ? tracks.filter((t) => !t.in_library).length : 0;
    const hint = offline ? 'Offline: the downloaded songs, played from this device.'
      : p.smart ? 'Plex picks a smart playlist\'s songs, so they can\'t be moved or removed here.' : !editable || tracks.length < 2 || !plain() || sel ? '' : drag ? 'Drag songs to reorder them.' : 'Hold a song, then drag it up or down to move it.';
    const mixing = mixOn(key) && !sel;
    const listed = shown();
    $('#plNotes').innerHTML = `${mixing ? '<p class="pl-hint" id="plMixHint"></p>' : ''}${hint ? `<p class="pl-hint">${hint}</p>` : ''}${missing ? `<div class="note">${missing === 1 ? "1 song isn't in your scanned library, so it won't sync to devices (it still plays)" : `${missing.toLocaleString()} songs aren't in your scanned library, so they won't sync to devices (they still play)`}. Rescan the library, or check the path mapping on the Plex page.</div>` : ''}`;
    box.classList.toggle('picking', !!sel);
    const at = new Map(tracks.map((t, i) => [t, i]));
    box.innerHTML = listed.slice(0, 3000).map((t, n) => {
      const i = at.get(t);
      const gone = local && !t.in_library;
      return `<div class="ar-song pl-song${gone ? ' missing' : ''}" data-i="${i}" data-key="${esc(t.key)}" tabindex="0"${sel ? ` role="checkbox" aria-checked="${sel.has(t)}"` : ''}${drag && plain() && !sel ? ' draggable="true"' : ''}${gone ? ' title="Not in your scanned library, so it won\'t sync. It can still play."' : ''}>
        ${sel ? `<span class="pl-ck">${ic('check')}</span>` : ''}<span class="ar-sart">${t.art_url ? `<img src="${esc(t.art_url)}" alt="" loading="lazy" decoding="async" draggable="false">` : ic('tracks')}</span>
        <span class="ar-st"><b>${dlMark(t.key)}${esc(t.title)}</b><small class="pl-sub"><span>${esc(t.artist)}</span>${stars && t.key && ratingOf(t) ? starsHtml(t.key, ratingOf(t), true) : ''}</small></span>
        <span class="ar-al">${esc(t.album || '')}</span>
        ${mixing ? mixTag(t.key) : ''}<span class="d">${fmtDur(t.duration)}</span>
        <button class="iconbtn ar-dots" data-more="${i}" title="More" aria-label="More for ${esc(t.title)}">${ic('moreV')}</button></div>${mixing && !find.trim() && listed[n + 1] ? mixChip(key, t, listed[n + 1], n) : ''}`;
    }).join('') || (tracks.length ? `<p class="muted pl-none">No songs here match "${esc(find.trim())}".</p>` : `<div class="pl-empty"><p class="muted">This playlist has no songs${editable ? ' yet' : ''}.</p>${editable ? `<button class="btn primary" id="plAddSongs">${ic('plus')}Add songs</button>${draft ? '<p class="muted small">Your other Plex apps show it once it has a song.</p>' : ''}` : ''}</div>`);
    paintMix();
    if ($('#plAddSongs', box)) $('#plAddSongs', box).onclick = () => addSongs(p);
    markPlaying();
    pickBar();
  };
  /* Mixing: its button, and what's known of each song. The ones that aren't yet are listened to one
     after another while this page is open. */
  const paintMix = () => {
    const b = $('#plMix');
    const on = mixOn(key);
    b.hidden = tracks.length < 2;
    b.classList.toggle('on', on);
    b.setAttribute('aria-pressed', String(on));
    b.title = on ? 'Songs mix into each other. Turn off' : 'Mix songs into each other';
    b.innerHTML = `${ic('mix')}<span>Mix</span>`;
    const h = $('#plMixHint');
    if (!h) return;
    const all = new Set(tracks.map((t) => t.key).filter(Boolean));
    const done = [...all].filter((k) => MIX_FACTS.has(k)).length;
    h.textContent = CAST.on ? 'Songs only mix when they play on this computer.'
      : done >= all.size ? 'Songs mix into each other. Click between two songs to choose how.'
      : onMobile() ? 'Songs mix into each other. The rest are listened to for their tempo and key once you\'re on Wi-Fi.'
      : `Listening for each song's tempo and key: ${done.toLocaleString()} of ${all.size.toLocaleString()}. You can play it meanwhile.`;
  };
  let listening = false;
  const listenAll = async () => {
    if (listening) return;
    listening = true;
    const missing = () => tracks.find((t) => MIX_FIRST.includes(t.key) && !MIX_FACTS.has(t.key)) || tracks.find((t) => t.key && !MIX_FACTS.has(t.key));
    const go = () => stillHere() && mixOn(key);
    let more = false;
    try {
      const known = await invoke('mix_known', { keys: [...new Set(tracks.map((t) => t.key).filter(Boolean))] }).catch(() => null);
      for (const [k, f] of Object.entries(known || {})) MIX_FACTS.set(k, f);
      if (go()) { smoothed = null; draw(); }
      while (go() && !onMobile() && missing()) {
        const t = missing();
        MIX_FACTS.set(t.key, await invoke('mix_listen', { req: trackReq(t, 0) }).catch(() => null));
        more = true;
        document.dispatchEvent(new CustomEvent('mh-heard', { detail: t.key }));
        if (!go()) break;
        $$('[data-mixkey]', box).forEach((e) => { if (e.dataset.mixkey === t.key) e.outerHTML = mixTag(t.key); });
        paintMix();
      }
    } finally { listening = false; }
    if (more && go() && sortBy() === 'mix' && !sel) { smoothed = null; draw(); }
  };
  $('#plMix').onclick = () => {
    mixSet(key, (l) => { l.on = !l.on; });
    if (!mixOn(key) && sortBy() === 'mix') PL_SORT.set(key, '');
    draw();
    if (mixOn(key)) {
      if (P.shuffle || P.from !== `pl:${key}`) toast('Mix is on. Press Play to hear it.', 'ok');
      listenAll();
    }
  };
  // The songs again, as Plex has them now.
  const reload = async () => {
    const l = await call('plex_playlist_tracks', { key }, { quiet: true }).catch(() => null);
    if (l) { tracks = l; sel = null; draw(); }
    refreshMeta();
  };
  /* Picking several songs: ticks beside them, how many over the top bar, and what to do with them
     along the bottom (where the player is). */
  const pick = (list) => { sel = list && new Set(list); draw(); };
  const picked = () => sorted().filter((t) => sel?.has(t)); // (in the order listed)
  const pickBar = () => {
    $('.ps-top')?.remove();
    $('.ps-bar')?.remove();
    if (!sel) return;
    const n = sel.size;
    const all = shown();
    const every = all.length > 0 && all.every((t) => sel.has(t));
    const top = document.createElement('div');
    top.className = 'ps-top';
    top.innerHTML = `<button class="iconbtn" data-ps="end" title="Done" aria-label="Done picking">${ic('x')}</button><b aria-live="polite">${n.toLocaleString()} selected</b><button class="ps-all" data-ps="all">${every ? 'Select none' : 'Select all'}</button>`;
    $('#topbar').append(top);
    const bar = document.createElement('div');
    bar.className = 'ps-bar';
    bar.setAttribute('role', 'toolbar');
    bar.innerHTML = [...(offline ? [] : [['list', 'playlistAdd', 'Playlist', 'Add to playlist']]), ['next', 'next', 'Play next'], ['queue', 'queue', 'Queue', 'Add to queue'], ...(editable ? [['drop', 'trash', 'Remove', 'Remove from playlist']] : [])]
      .map(([k, icon, label, title]) => `<button data-ps="${k}" title="${title || label}" aria-label="${title || label}" ${n ? '' : 'disabled'}>${ic(icon)}<span>${label}</span></button>`).join('');
    $('#plPage').append(bar);
    top.onclick = bar.onclick = (e) => {
      const b = e.target.closest('[data-ps]');
      if (!b) return;
      const songs = picked();
      const copies = () => songs.map((t) => ({ ...t }));
      const does = {
        end: () => pick(null),
        all: () => { const s = new Set(sel); all.forEach((t) => (every ? s.delete(t) : s.add(t))); pick(s); },
        list: () => npAddToPlaylist(b, songs, () => { if (stillHere()) pick(null); }),
        next: () => { enqueue(copies(), true); pick(null); },
        queue: () => { enqueue(copies()); pick(null); },
        drop: () => { if (songs.length > 20) sureDrop(songs); else dropMany(songs); },
      };
      does[b.dataset.ps]();
    };
  };
  const toggle = (t, row) => {
    if (!sel.delete(t)) sel.add(t);
    row.setAttribute('aria-checked', String(sel.has(t)));
    pickBar();
  };
  const sureDrop = (songs) => {
    const m = modal(`Remove ${plural(songs.length, 'song')}?`, `<p style="margin:0">They come out of ${esc(p.title)}. They stay in your library.</p>`, `<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="psSure">Remove ${songs.length.toLocaleString()}</button>`);
    $('#psSure', m).onclick = () => { closeModal(); dropMany(songs); };
  };
  // Songs (entries of `tracks`) out of the playlist: at once here, then in Plex; Undo puts them back.
  const dropMany = (songs, what = plural(songs.length, 'song')) => {
    const out = new Set(songs);
    const back = tracks.flatMap((t, i) => (out.has(t) ? [{ track_key: t.key, item_id: t.item_id, after: tracks[i - 1]?.item_id || null }] : []));
    if (!back.length) return;
    tracks = tracks.filter((t) => !out.has(t));
    sel = null;
    draw();
    send(async () => {
      let gone;
      try { gone = new Set(await call('plex_playlist_remove_many', { key, itemIds: back.map((x) => x.item_id) })); } catch { await reload(); return; }
      const did = back.filter((x) => gone.has(x.item_id));
      const undo = { label: 'Undo', run: () => send(async () => { try { await call('plex_playlist_put_back', { key, songs: did }); } catch { /* it's been said */ } await reload(); }) };
      if (did.length < back.length) {
        await reload();
        toast(`Plex removed only ${did.length.toLocaleString()} of the ${back.length.toLocaleString()} songs. Try the rest again.`, 'warn', 10000, undo);
      } else {
        refreshMeta();
        toast(`Removed ${what} from ${p.title}.`, 'ok', 10000, undo);
      }
    });
  };
  // Songs that are in the playlist more than once: the first of each stays.
  const findDups = () => {
    const by = new Map();
    for (const t of tracks) if (t.key) by.set(t.key, [...(by.get(t.key) || []), t]);
    const twice = [...by.values()].filter((l) => l.length > 1);
    if (!twice.length) { toast(`No song is in ${p.title} more than once.`, 'ok'); return; }
    const extras = twice.flatMap((l) => l.slice(1));
    const m = modal('In here more than once', `<div class="pl-dups">${twice.slice(0, 200).map((l) => `<div class="pl-dup"><span class="ar-sart">${l[0].art_url ? `<img src="${esc(l[0].art_url)}" alt="" loading="lazy">` : ic('tracks')}</span><span class="ar-st"><b>${esc(l[0].title)}</b><small>${esc(l[0].artist)}</small></span><em>${l.length === 2 ? 'Twice' : `${l.length} times`}</em></div>`).join('')}</div>
      <p class="muted" style="margin:12px 0 0">Keeps the first of each and removes the ${extras.length === 1 ? 'other' : `other ${extras.length.toLocaleString()}`}. You can undo it.</p>`,
    `<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="plDupGo">Remove ${extras.length === 1 ? 'the extra' : `${extras.length.toLocaleString()} extras`}</button>`);
    if (popRich()) popPlain(m, '');
    $('#plDupGo', m).onclick = () => { closeModal(); dropMany(extras, extras.length === 1 ? 'the extra' : `${extras.length.toLocaleString()} extras`); };
  };
  const finder = $('#plFind');
  finder.oninput = () => { find = finder.value; draw(); };
  finder.onkeydown = (e) => { if (e.key === 'Enter') finder.blur(); };
  $('#plSort').onclick = (e) => npMenuAt(e.currentTarget, [{ head: 'Sort by' }, ...plSorts(key).map(([v, label, icon]) => ({ icon, label, current: v === sortBy(), run: () => { PL_SORT.set(key, v); draw(); } }))]);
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
  // For mixFinder: a song found goes in right after the one it mixes well with.
  const finding = () => ({
    title: p.title,
    not: () => tracks.map((t) => t.key),
    add: (t, to) => new Promise((done) => send(async () => {
      const after = tracks.find((x) => x.key === to)?.item_id || tracks.at(-1)?.item_id || null;
      let id;
      try { id = await call('plex_playlist_restore', { key, trackKey: t.key, after }); } catch { done(false); return; }
      tracks.splice(tracks.findIndex((x) => x.item_id === after) + 1, 0, { ...t, item_id: id });
      draw();
      refreshMeta();
      if (mixOn(key)) listenAll();
      done(true);
    })),
  });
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
    const album = albumIdOf(t);
    const items = [
      { icon: 'play', label: 'Play from here', run: () => playFrom(t) },
      { icon: 'next', label: 'Play next', run: () => enqueue([{ ...t }], true) },
      { icon: 'queue', label: 'Add to queue', run: () => enqueue([{ ...t }]) },
      ...(offline ? [] : likeItem(t, editable ? finding() : null)),
      ...(offline ? [] : [{ icon: 'playlistAdd', label: 'Add to playlist…', run: () => npAddToPlaylist(anchor || $(`.pl-song[data-i="${i}"]`, box), t) }]),
      ...(offline ? [] : dlSongItem(t)),
      ...shareItem(t, !offline),
      ...(album ? [{ icon: 'album', label: 'Go to album', run: () => openAlbum(album) }] : []),
      { icon: 'check', label: 'Select', run: () => pick([t]) },
      ...(editable ? ['-',
        ...(!plain() ? [] : [{ icon: 'up', label: 'Move to top', run: () => moveTo(i, 0) },
        { icon: 'down', label: 'Move to bottom', run: () => moveTo(i, tracks.length - 1) }]),
        { icon: 'stop', label: 'Remove from playlist', run: () => removeAt(i) },
      ] : []),
    ];
    if (anchor) npMenuAt(anchor, items); else contextMenu(x, y, items);
  };
  // Covers that can't be had (no connection, for a downloaded playlist): the plain square instead.
  box.addEventListener('error', (e) => { if (e.target.tagName === 'IMG') e.target.remove(); }, true);
  box.onclick = (e) => {
    if (e.target.closest('.stars')) return;
    const chip = e.target.closest('[data-mixat]');
    if (chip) {
      const l = shown();
      const n = +chip.dataset.mixat;
      mixPanel(key, l[n], l[n + 1], () => { if (stillHere()) draw(); }, (at) => playTracks(sorted(), sorted().indexOf(l[n]), false, { from: `pl:${key}`, offset: at, paused: true }));
      return;
    }
    const dots = e.target.closest('[data-more]');
    if (dots) { songMenu(+dots.dataset.more, dots); return; }
    const row = e.target.closest('.pl-song[data-i]');
    if (row && sel) toggle(tracks[+row.dataset.i], row);
    else if (row) playFrom(tracks[+row.dataset.i]); // the playlist, from this song
  };
  box.onkeydown = (e) => { if ((e.key === 'Enter' || (sel && e.key === ' ')) && e.target.dataset.i) { e.preventDefault(); e.stopPropagation(); e.target.click(); } };
  box.oncontextmenu = (e) => {
    const row = e.target.closest('.pl-song[data-i]');
    if (!row) return;
    e.preventDefault();
    if (!sel) songMenu(+row.dataset.i, null, e.clientX, e.clientY);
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
  const playNext = (i) => { const t = tracks[i]; if (t) enqueue([{ ...t }], true); };
  if (editable) plTouchDrag(box, moveTo, (i, row) => songMenu(i, $('[data-more]', row)), playNext, plain);
  else songDrag(box, '.pl-songs:not(.picking) > .pl-song[data-i]', (row) => playNext(+row.dataset.i), (row) => songMenu(+row.dataset.i, $('[data-more]', row)));
  draw();
  if (mixOn(key)) listenAll();
}

/* Moving a playlist's songs by touch: hold one (it lifts), then drag it up or down; the others step
   aside to show where it'll go, and it drops into that place when let go. Let go without moving and
   its menu opens instead. Near the top or bottom of the screen the page scrolls. (As the Library
   page's tiles move: libDrag.) */
// `onNext(i)`: the song held was dropped on the player (songDrag's drop), to play next.
// `movable()`: false while the list is sorted or searched (it can still be dropped on the player).
function plTouchDrag(box, onMove, onMenu, onNext, movable = () => true) {
  const G = { g: null, touchAt: 0, quiet: 0 };
  const main = $('#main');
  const start = (x, y, target) => {
    if (G.g || target.closest('[data-more]') || box.classList.contains('picking')) return;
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
    if (onNext) dropShow();
    edge(g);
  };
  // The lifted song under the finger; the ones between where it was and where it'd go, a place over.
  const place = (g) => {
    const dy = g.y - g.y0 + (main.scrollTop - g.top0);
    g.row.style.transform = `translateY(${dy}px) scale(1.02)`;
    if (!movable()) return;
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
      const v = DROP.hot ? 0 : g.y < top ? -Math.min(16, (top - g.y) / 4 + 2) : g.y > bottom ? Math.min(16, (g.y - bottom) / 4 + 2) : 0;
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
    // Over the player: it'd play next (the list stays as it was).
    if (dropOver(x, y)) { g.row.style.transform = `translateY(${y - g.y0 + (main.scrollTop - g.top0)}px) scale(.96)`; g.row.style.opacity = '.7'; return true; }
    g.row.style.opacity = '';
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
    g.row.style.opacity = '';
    const next = !cancelled && g.mode === 'drag' && DROP.hot;
    dropHide(next);
    if (next) { onNext(+g.row.dataset.i); return; }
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
/* ---------- a new playlist, and adding songs to one ----------
   Only a name: it opens empty, with Add songs. Plex won't make a playlist with no songs, so until
   the first one is added it's kept here ("new-…" for its key), listed with Plex's own. Every call
   about it goes through draftCall, which makes it in Plex when a song is put in. */
const DRAFTS = { list: [], became: new Map(), making: new Map() }; // { key, title, summary }; became: its key in Plex, once made
try { DRAFTS.list = (JSON.parse(localStorage.getItem('mh-new-playlists') || '[]') || []).filter((x) => x?.key && x.title); } catch { /* none */ }
const isDraft = (key) => DRAFTS.list.some((x) => x.key === key);
const realKey = (key) => DRAFTS.became.get(key) || key;
function draftsSave() {
  try { localStorage.setItem('mh-new-playlists', JSON.stringify(DRAFTS.list)); } catch { /* this session only */ }
}
const draftEntry = (d) => ({ key: d.key, title: d.title, summary: d.summary || '', count: 0, duration: 0, smart: false, art_url: '', updated: 0 });
async function draftCall(cmd, args) {
  const plex = TAURI.core.invoke;
  if (cmd.startsWith('plex_playlists')) {
    const l = await plex(cmd, args);
    return Array.isArray(l) ? [...DRAFTS.list.map(draftEntry), ...l] : l;
  }
  await DRAFTS.making.get(args.key)?.catch(() => {});
  const d = DRAFTS.list.find((x) => x.key === args.key);
  if (!d) return plex(cmd, { ...args, key: realKey(args.key) });
  const make = async (keys) => {
    const p = draftMake(d, keys);
    DRAFTS.making.set(d.key, p);
    try { await p; } finally { DRAFTS.making.delete(d.key); }
    return keys.length;
  };
  switch (cmd) {
    case 'plex_playlist_tracks': return [];
    case 'plex_playlist_has': return false;
    case 'plex_playlist_add': await make([args.trackKey]); return null;
    case 'plex_playlist_add_many': return make([...new Set(args.keys)]);
    case 'plex_playlist_rename': d.title = args.title; draftsSave(); return null;
    case 'plex_playlist_summary': d.summary = args.summary; draftsSave(); return null;
    case 'plex_playlist_delete': DRAFTS.list = DRAFTS.list.filter((x) => x !== d); draftsSave(); return null;
    case 'offline_remove': return null;
    default: throw 'Add a song to this playlist first.';
  }
}
// Its first songs: it's made in Plex, and everything here that knew it by its old key gets the new one.
async function draftMake(d, keys) {
  const key = await TAURI.core.invoke('plex_playlist_from', { title: d.title, keys });
  if (!key) throw "Plex didn't make the playlist. Try again.";
  if (d.summary) await TAURI.core.invoke('plex_playlist_summary', { key, summary: d.summary }).catch(() => {});
  DRAFTS.became.set(d.key, key);
  DRAFTS.list = DRAFTS.list.filter((x) => x !== d);
  draftsSave();
  const p = (S.plexPlaylists || []).find((x) => x.key === d.key);
  if (p) Object.assign(p, { key, count: keys.length });
  if (FAVS.pl.includes(d.key)) { FAVS.pl = FAVS.pl.map((x) => (x === d.key ? key : x)); favSave(); }
  for (const x of PINS.list) if (x.t === 'playlist' && x.id === d.key) { x.id = key; pinsSave(); }
  for (const x of RECENT.list) if (x.k === 'playlist' && x.id === d.key) { x.id = key; recentSave(); }
  const was = `playlist:${d.key}`;
  R.hist = R.hist.map((x) => (x === was ? `playlist:${key}` : x));
  if (S.route === was) {
    S.route = `playlist:${key}`;
    loadPlaylists().then(() => { if (S.route === `playlist:${key}`) go(S.route, false); });
  }
}
function plainNew() {
  const m = modal('New playlist', `<input type="text" id="pnName" placeholder="Name" aria-label="Name" maxlength="100" autocomplete="off" style="width:100%">`,
    '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="pnGo">Create playlist</button>');
  const input = $('#pnName', m);
  input.focus();
  const create = () => {
    const title = input.value.trim();
    if (!title) { input.focus(); return; }
    const d = { key: `new-${Date.now()}`, title };
    DRAFTS.list.unshift(d);
    draftsSave();
    S.plexPlaylists = [draftEntry(d), ...(S.plexPlaylists || [])];
    closeModal();
    go(`playlist:${d.key}`);
  };
  $('#pnGo', m).onclick = create;
  input.onkeydown = (e) => { if (e.key === 'Enter') create(); };
}
// Songs from the library, looked for and ticked, put at the end of a playlist. Or just one, for `one`.
function addSongs(p, one = null) {
  const picked = new Map();
  const m = modal(one ? 'Pick a song to start from' : 'Add songs', `<label class="pl-find">${ic('search')}<input type="search" id="asFind" placeholder="Songs, artists, albums" aria-label="Find songs" autocomplete="off" enterkeyhint="search"></label>
    <p class="muted small as-head" id="asHead"></p><div class="sr-songs as-list" id="asList"></div>`,
  `<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="asGo" disabled ${one ? 'hidden' : ''}>Add songs</button>`);
  m.classList.add('as-modal');
  const list = $('#asList', m);
  const go_ = $('#asGo', m);
  const id = (t) => t.key || t.path;
  let shown = [];
  const draw = () => {
    const words = plPlain($('#asFind', m).value).split(/\s+/).filter(Boolean);
    if (!S.tracks) { list.innerHTML = HS.failed ? `<p class="muted">${songsAway(SONGS.why)}, so your songs can't be listed now.</p>` : '<div class="spinner"></div>'; return; }
    if (words.length) {
      const first = (t) => (plPlain(t.title).startsWith(words[0]) ? 0 : 1);
      shown = S.tracks.filter((t) => { const s = plPlain(`${t.title} ${t.artist} ${t.album}`); return words.every((w) => s.includes(w)); })
        .sort((a, b) => first(a) - first(b) || trCmp(a.title, b.title)).slice(0, 80);
    } else shown = [...S.tracks].sort((a, b) => (b.added || 0) - (a.added || 0)).slice(0, 40);
    $('#asHead', m).textContent = words.length ? (shown.length ? '' : 'No songs match.') : shown.length ? 'Newest in your library' : 'Your library has no songs yet.';
    list.innerHTML = shown.map((t, i) => {
      const url = t.album_id && S.art.get(t.album_id);
      if (!url && t.album_id) wantArt(t.album_id);
      const on = picked.has(id(t));
      return `<div class="sr-song as-song${on ? ' on' : ''}" data-as="${i}" tabindex="0" ${one ? 'role="button"' : `role="checkbox" aria-checked="${on}"`}><span class="cover"${t.album_id ? ` data-art="${esc(t.album_id)}"` : ''}>${url ? `<img src="${esc(url)}" alt="">` : `<div class="ph">${ic('tracks')}</div>`}</span><span class="sr-t"><b class="ellipsis">${esc(t.title)}</b><small class="ellipsis">${esc([t.artist, t.album].filter(Boolean).join(' • '))}</small></span>${one ? '' : `<span class="as-ck">${ic(on ? 'check' : 'plus')}</span>`}</div>`;
    }).join('');
  };
  const toggle = (row) => {
    const t = shown[+row.dataset.as];
    if (one) { closeModal(); one(t); return; }
    const on = !picked.has(id(t));
    if (on) picked.set(id(t), t); else picked.delete(id(t));
    row.classList.toggle('on', on);
    row.setAttribute('aria-checked', on);
    $('.as-ck', row).innerHTML = ic(on ? 'check' : 'plus');
    go_.disabled = !picked.size;
    go_.textContent = picked.size ? `Add ${plural(picked.size, 'song')}` : 'Add songs';
  };
  list.onclick = (e) => { const r = e.target.closest('[data-as]'); if (r) toggle(r); };
  list.onkeydown = (e) => { const r = e.target.closest('[data-as]'); if (r && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); toggle(r); } };
  $('#asFind', m).oninput = debounce(() => { draw(); list.scrollTop = 0; }, 150);
  $('#asFind', m).onkeydown = (e) => { if (e.key === 'Enter') e.target.blur(); };
  go_.onclick = async () => {
    go_.disabled = true;
    go_.textContent = 'Adding…';
    // Songs of a library folder have no Plex key: they're found through their album in Plex.
    const keys = [];
    let lost = 0;
    const albums = new Map();
    for (const t of picked.values()) {
      if (t.key) { keys.push(t.key); continue; }
      if (!albums.has(t.album_id)) albums.set(t.album_id, await invoke('plex_album_tracks', { id: t.album_id }).catch(() => []));
      const l = albums.get(t.album_id);
      const x = l.find((y) => y.path && y.path === t.path) || l.find((y) => plPlain(y.title) === plPlain(t.title));
      if (x?.key) keys.push(x.key); else lost++;
    }
    const again = () => { go_.disabled = false; go_.textContent = `Add ${plural(picked.size, 'song')}`; };
    const not = lost ? ` ${plural(lost, 'song')} couldn't be found in Plex.` : '';
    if (!keys.length) { toast(`Nothing was added.${not}`, 'warn'); again(); return; }
    let n;
    try { n = await call('plex_playlist_add_many', { key: p.key, keys }); } catch { again(); return; }
    const key = realKey(p.key); // (a new playlist has only now got its own)
    const had = keys.length - n;
    toast(`${n ? `Added ${plural(n, 'song')} to ${p.title}.` : 'Nothing was added.'}${had ? ` ${had.toLocaleString()} ${had === 1 ? 'was' : 'were'} already in it.` : ''}${not}`, n ? 'ok' : 'info');
    if (S.modal?.[1] === m) closeModal();
    await loadPlaylists();
    renderNav();
    if (S.route === `playlist:${key}`) go(S.route, false);
    if (isFav('pl', key)) autoDlTick();
  };
  draw();
  $('#asFind', m).focus();
  list.redraw = () => { if (!picked.size) draw(); }; // (newer songs: not under ones being picked)
  libSongs();
}
/* ---------- a playlist built song by song ----------
   From a song: others like it play one at a time, in no particular order, each over and over until
   it's added or skipped. The playlist is made in Plex with the first one added (the song it began
   with goes in too). What was playing before comes back, paused, at the end. (SongBySong.kt and
   SongPicker.kt in the Android app have the same.) */
const BUILD = { on: null };
// Asks which song to start from.
function buildPick() {
  if (needPlex()) return;
  addSongs(null, buildAsk);
}
async function buildAsk(t) {
  if (needPlex()) return;
  const key = await inPlexAs(t);
  if (!key) { toast(`“${t.title}” isn't in your Plex library.`, 'warn'); return; }
  const m = modal('Build a playlist song by song', `<label class="fld">Name<input type="text" id="sbName" value="${esc(`Songs like ${t.title}`)}" maxlength="100" autocomplete="off" style="width:100%"></label>
    <p class="muted small" style="margin-bottom:0">“${esc(t.title)}” goes in first. Then songs like it play one at a time. Each one repeats until you add it or skip it.</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="sbGo">Start</button>');
  const input = $('#sbName', m);
  input.focus();
  input.select();
  const start = () => {
    const title = input.value.trim();
    if (title) buildStart({ ...t, key }, title); else input.focus();
  };
  $('#sbGo', m).onclick = start;
  input.onkeydown = (e) => { if (e.key === 'Enter') start(); };
}
// `to`: a playlist that's there already, and `have` its songs. Then more are found like all of those.
function buildStart(seed, title, to = null, have = [seed]) {
  BUILD.on?.end(false); // (one still going in the player bar)
  const nameOf = (t) => plPlain(`${t.artist}|${t.title}`);
  const seen = new Set(have.map((t) => t.key));
  const names = new Set(have.map(nameOf));
  const added = [...have];
  const tries = to ? [...have].sort(() => Math.random() - 0.5) : [seed]; // whose likes are looked for, the last first
  const together = to ? 4 : 1; // (several of a playlist's songs, or it would be all like one of them)
  const asked = new Set(); // the songs whose likes were looked for
  const skipped = []; // (Undo skip brings them back, the last one first)
  const ahead = []; // the songs that were on when that happened: they come next, the last one first
  let pool = [], now = null, key = to?.key || '', busy = true, over = false, problem = '', saving = null;
  const was = { queue: P.queue, idx: P.idx, back: P.back, fwd: P.fwd, order: P.order, shuffle: P.shuffle, repeat: P.repeat, from: P.from, time: P.idle ? SAVED.time : P.audio.currentTime || 0 };
  // It's all in the full-screen player, opened with the first song. Put away, it goes on in the player
  // bar until End. (Before the first song a small window says it's looking.)
  let mine = null;
  let opened = NP.open;
  const me = BUILD.on = {};
  const on = () => BUILD.on === me;
  const count = () => (key ? `${plural(added.length, 'song')} in the playlist` : `Starts with “${seed.title}”`);
  // Its cover: Plex makes a new one's from its first songs. (Until then it's the first song's.)
  let pic = to?.art_url || have.find((t) => t.art_url)?.art_url || '';
  const repic = async () => {
    const p = (await invoke('plex_playlists').catch(() => null))?.find((x) => x.key === key);
    if (p?.art_url && on()) { pic = p.art_url; if (NP.open) me.paint(); }
  };
  const saying = () => problem || (over ? `Plex has no more songs like ${added.length > 1 ? 'these' : `“${seed.title}”`}.` : !now || busy && !saving ? 'Finding a song like it…' : '');
  // In the full-screen player: its buttons are in the place of those there (renderNowPlaying).
  // The play button on a track: slid to the right it adds the song, to the
  // left it skips it. The cover goes along, and can be swiped too (npSwipe).
  me.html = () => `<div class="np-btns sb-btns" id="sbnTrack"><button class="sb-side" id="sbnNo"></button><div class="main"><i></i>
      <button class="round" id="npPlay" title="Play or pause (Space)" aria-label="Play or pause">${ic(P.audio.paused ? 'play' : 'pause')}</button><i></i></div>
      <button class="sb-side" id="sbnYes" title="Add" aria-label="Add">${ic('plus')}<em>Add</em></button>
      <button class="sb-undo" id="sbnUndo" hidden>${ic('undo')}Undo skip</button></div>`;
  // At the top left, over the cover: which playlist it is, with its cover, and End. The songs added so far are beside
  // the artist's name (me.kept).
  me.top = () => `<div class="sb-np"><div class="np-for"><i class="sb-pic" id="sbnPic" aria-hidden="true"></i><div><b>${esc(title)}</b><span id="sbnWhat">${key ? 'Adding to' : 'New playlist'}</span></div></div>
    <span id="sbnSay" class="sr" role="status"></span><button class="np-pill" id="sbnDone">End</button></div>`;
  me.kept = () => '<div class="sb-kept" id="sbnKept" aria-hidden="true"></div>';
  const canAdd = () => !busy && !!now && !over && !problem;
  const canSkip = () => !busy && !over;
  const canUndo = () => !busy && skipped.length > 0;
  let pick = 0; // from skipped (-1) to added (1): where the cover and the play button are
  let choosing = false;
  let shown = 0;
  const place = (f, ms = 0) => {
    pick = f;
    const el = $('#np');
    const main = $('.sb-btns .main', el);
    if (!main) return;
    const wide = innerWidth / innerHeight > 0.8; // (beside the controls the cover fades out on its way under them)
    const move = (x, css, fade = 1) => { if (x) Object.assign(x.style, { transition: ms ? `transform ${ms}ms cubic-bezier(.2, .8, .2, 1), opacity ${ms}ms ease` : 'none', transform: f ? css : '', opacity: f ? String(fade) : '' }); };
    move(main, `translateX(${(f * (main.parentElement.clientWidth - main.offsetWidth - 12)) / 2}px)`);
    const art = $('.np-art', el);
    art.style.transformOrigin = '50% 130%';
    move(VIZ.mode === 'off' ? art : null, `translateX(${f * (wide ? 60 : 115)}%) rotate(${f * 9}deg)`, wide ? 1 - Math.abs(f) * 0.9 : 1);
    for (const c of ['.np-title', '.np-artist']) move($(c, el), `translateX(${f * $('.np-meta', el).clientWidth * 0.25}px)`, 1 - Math.abs(f));
    // (the play button slides onto them: the one it's on its way to grows, the other fades)
    for (const [id, to] of [['#sbnNo', -1], ['#sbnYes', 1]]) {
      $(id, el).style.setProperty('--gone', Math.max(0, Math.min(0.85, -f * to * 1.5)));
      $(id, el).style.setProperty('--near', Math.max(0, f * to));
    }
    $$('.sb-tag', el).forEach((x) => { x.style.opacity = Math.max(0, Math.min(1, (f * +x.dataset.to - 0.06) / 0.2)); });
  };
  me.follow = (f) => {
    if (choosing) return;
    place((f > 0 ? canAdd() : canSkip()) ? Math.max(-1, Math.min(1, f)) : Math.max(-0.2, Math.min(0.2, f * 0.2)));
  };
  // Let go of: past `far`, or flicked that way (v: of the whole way, per ms), it's chosen.
  me.letGo = (v, far) => {
    if (choosing) return;
    const to = Math.sign(pick);
    if (to && v * to > -0.001 && (Math.abs(pick) > far || (Math.abs(pick) > 0.15 && v * to > 0.0025))) { navigator.vibrate?.(8); choose(to); } else place(0, 260);
  };
  const choose = async (to) => {
    if (choosing || !(to > 0 ? canAdd() : canSkip())) return;
    choosing = true;
    const tried = now?.key;
    place(to, 240);
    await new Promise((r) => { setTimeout(r, 240); });
    if (on()) await (to > 0 ? add() : skip());
    choosing = false;
    if (!on()) return;
    if (!now || now.key === tried) { place(0, 260); return; }
    place(0);
    $('#np .np-art')?.animate([{ opacity: 0 }, { opacity: 1 }], 320);
  };
  // The song skipped last is back, from the side it went to.
  me.undo = () => {
    if (choosing || !canUndo()) return;
    const t = skipped.pop();
    if (now && !added.some((x) => x.key === now.key)) ahead.push(now);
    over = false;
    problem = '';
    tryOut(t);
    place(-1);
    void $('#np')?.offsetWidth; // (it starts from there)
    place(0, 320);
  };
  // A mouse or a finger drags it: `span` is the whole way.
  const slide = (e, span, far) => {
    const el = $('#np');
    const x0 = e.clientX;
    const track = [];
    let moved = false;
    const mv = (ev) => {
      if (ev.pointerId !== e.pointerId) return;
      const dx = ev.clientX - x0;
      if (!moved && Math.abs(dx) < 7) return;
      if (!moved) { moved = true; try { el.setPointerCapture(e.pointerId); } catch { /* it's gone */ } }
      track.push([ev.timeStamp, ev.clientX]);
      if (track.length > 5) track.shift();
      me.follow(dx / span);
    };
    const up = (ev) => {
      if (ev.pointerId !== e.pointerId) return;
      removeEventListener('pointermove', mv);
      removeEventListener('pointerup', up);
      removeEventListener('pointercancel', up);
      if (!moved) return;
      // (it's not a click on what's under it)
      const not = (c) => { c.stopPropagation(); c.preventDefault(); };
      addEventListener('click', not, { capture: true, once: true });
      setTimeout(() => removeEventListener('click', not, true), 60);
      const [[t1, x1], [t2, x2]] = [track[0], track.at(-1)];
      if (ev.type === 'pointercancel') place(0, 260); else me.letGo(t2 > t1 ? (x2 - x1) / (t2 - t1) / span : 0, far);
    };
    addEventListener('pointermove', mv);
    addEventListener('pointerup', up);
    addEventListener('pointercancel', up);
  };
  me.paint = () => {
    const no = $('#sbnNo');
    if (!no || !on()) return;
    const say = saying();
    $('#sbnSay').textContent = say || count();
    if ($('#sbnPic').dataset.pic !== pic) { $('#sbnPic').dataset.pic = pic; $('#sbnPic').innerHTML = pic ? `<img src="${esc(pic)}" alt="">` : ic('playlist'); }
    // The last ones, where they don't all fit, and an empty place for the next.
    const kept = $('#sbnKept');
    const fits = Math.floor((Math.min(280, $('#np .np-meta').clientWidth * 0.55) + 6) / 36) - 1;
    const some = added.length <= Math.min(fits, 3) ? added : added.slice(-Math.max(1, Math.min(3, fits - 1))); // (three at most)
    kept.innerHTML = `${some.length < added.length ? `<b>+${added.length - some.length}</b>` : ''}${some.map((t) => `<span>${t.art_url ? `<img src="${esc(t.art_url)}" alt="">` : ic('tracks')}</span>`).join('')}<i>${ic('plus')}</i>`;
    if (shown && added.length > shown) $('span:last-of-type', kept)?.animate([{ transform: 'scale(.4)' }, { transform: 'none' }], { duration: 320, easing: 'cubic-bezier(.3, 1.5, .5, 1)' });
    shown = added.length;
    no.title = problem ? 'Try again' : 'Skip';
    no.innerHTML = `${ic(problem ? 'repeat' : 'x')}<em>${no.title}</em>`;
    no.setAttribute('aria-label', no.title);
    $('#sbnWhat').textContent = say || (key ? 'Adding to' : 'New playlist');
    no.disabled = !canSkip();
    $('#sbnYes').disabled = !canAdd();
    const undo = $('#sbnUndo');
    undo.hidden = !skipped.length;
    undo.disabled = !canUndo();
    undo.title = skipped.length ? `Bring back “${skipped.at(-1).title}” (Ctrl+Z)` : '';
    undo.onclick = me.undo;
    no.onclick = () => choose(-1);
    $('#sbnYes').onclick = () => choose(1);
    $('#sbnDone').onclick = () => me.end(true);
    const bar = $('#sbnTrack');
    bar.onpointerdown = (e) => { if (!e.button) slide(e, (bar.clientWidth - $('.main', bar).offsetWidth - 12) / 2, 0.5); };
    const el = $('#np');
    const art = $('.np-art', el);
    // (fingers on the cover: npSwipe)
    el.onpointerdown = (e) => { if (on() && e.pointerType === 'mouse' && !e.button && VIZ.mode === 'off' && !LYR.on && npOnCover(e)) slide(e, art.clientWidth, 0.3); };
    let tags = $('.sb-tags', el);
    if (!tags) {
      art.insertAdjacentHTML('afterend', `<div class="sb-tags" aria-hidden="true"><b class="sb-tag" data-to="1">${ic('plus')}Add</b><b class="sb-tag no" data-to="-1">${ic('x')}Skip</b></div>`);
      tags = $('.sb-tags', el);
    }
    Object.assign(tags.style, { left: `${art.offsetLeft}px`, top: `${art.offsetTop}px`, width: `${art.offsetWidth}px`, height: `${art.offsetHeight}px` });
    if (!choosing || !pick) place(pick);
  };
  me.end = (done) => { if (mine && S.modal === mine) closeModal(); else ended(done); };
  const draw = () => {
    if (!on()) return;
    if (NP.open) me.paint();
    if (opened) return;
    if (now) {
      if (mine) S.onModalClose = null;
      if (mine && S.modal === mine) closeModal();
      mine = null;
      opened = true;
      openNowPlaying();
      return;
    }
    const box = $('.sb-say', mine[1]);
    box.innerHTML = `${!problem && !over ? '<div class="spinner"></div>' : ''}<p>${esc(saying())}</p>${problem ? '<button class="btn">Try again</button>' : ''}`;
    if (problem) $('button', box).onclick = next;
  };
  // More songs like the ones added last, whose likes weren't looked for yet, or like the first one.
  const refill = async () => {
    const from = [...new Map(tries.filter((t) => !asked.has(t.key)).reverse().map((t) => [t.key, t])).values()].slice(0, 4 * together);
    if (asked.has(seed.key)) from.push(seed);
    for (let i = 0; i < from.length; i += together) {
      const some = from.slice(i, i + together);
      const rs = await Promise.all(some.map((s) => invoke('plex_songs_like', { key: s.key, not: [...seen] })));
      if (!on()) return;
      some.forEach((s) => asked.add(s.key));
      const found = new Map(rs.flatMap((r) => (r?.songs || []).slice(1)).map((t) => [t.key, t]));
      pool = [...found.values()].filter((t) => (t.stream_url || t.transcode_url) && !seen.has(t.key) && !names.has(nameOf(t)));
      if (pool.length) return;
    }
  };
  const skip = () => {
    if (now) skipped.push(now);
    return next();
  };
  async function next() {
    busy = true;
    problem = '';
    if (ahead.length) { busy = false; tryOut(ahead.pop()); return; }
    if (!pool.length) {
      draw();
      try { await refill(); } catch (e) { problem = String(e); }
      if (!on()) return;
    }
    busy = false;
    if (!pool.length) {
      over = !problem;
      now = null;
      if (me.now) P.audio.pause();
      draw();
      return;
    }
    const t = pool.splice(Math.floor(Math.random() * pool.length), 1)[0];
    seen.add(t.key);
    names.add(nameOf(t));
    pool = pool.filter((x) => !names.has(nameOf(x)));
    tryOut(t);
  }
  function tryOut(t) {
    now = t;
    P.repeat = 'one';
    me.now = now;
    playTracks([now], 0, false);
    draw();
  }
  const add = async () => {
    const t = now;
    busy = true;
    me.paint();
    try {
      saving = key ? call('plex_playlist_add', { key, trackKey: t.key }) : call('plex_playlist_from', { title, keys: [seed.key, t.key] }).then((k) => { if (!k) throw 0; key = k; });
      await saving;
      added.push(t);
      tries.push(t);
      if (!to && added.length < 6) repic();
    } catch { // (it's said; the song plays on, to try again)
      saving = null;
      busy = false;
      draw();
      return;
    }
    saving = null;
    if (on()) await next();
  };
  // A song that won't play is skipped. (Undo doesn't bring it back: it still wouldn't.)
  me.skip = (t) => { if (on() && !busy && t.key === now?.key) next(); };
  // Something else was played meanwhile, from Plexamp for one: that goes on.
  me.check = () => { if (me.now && curTrack()?.key !== me.now.key) me.end(false); };
  // `done`: End was pressed, so the playlist opens; if not, other music goes on, wherever they are.
  async function ended(done) {
    if (!on()) return;
    const tried = me.now && curTrack()?.key === me.now.key;
    BUILD.on = null;
    if ($('#np')) $('#np').onpointerdown = null;
    if (!tried) {
      if (me.now && P.repeat === 'one') { P.repeat = was.repeat; renderDock(); saveQueue(); }
    } else if (CAST.on) {
      P.audio.pause();
      P.repeat = was.repeat;
      castCmd('setParameters', { repeat: String(castRepeat()) });
      renderDock(); saveQueue();
    } else if (!was.queue.length) {
      P.repeat = was.repeat;
      stopAll();
    } else {
      Object.assign(P, { queue: was.queue, idx: was.idx, back: was.back, fwd: was.fwd, order: was.order, shuffle: was.shuffle, repeat: was.repeat, from: was.from, idle: true });
      SAVED.time = was.time;
      loadTrack(false, was.time);
    }
    if (NP.open && done) closeNowPlaying(); else if (NP.open) renderNowPlaying();
    await saving?.catch(() => {});
    if (to && added.length === have.length) return;
    if (!key) { toast('No songs were added, so no playlist was made.'); return; }
    await Promise.resolve(); // (the last one added is counted)
    await loadPlaylists();
    renderNav();
    if (done || S.route === `playlist:${key}`) go(`playlist:${key}`, S.route !== `playlist:${key}`);
    toast(to ? `Added ${plural(added.length - have.length, 'song')} to ${title}.` : `Saved "${title}" with ${plural(added.length, 'song')}.`, 'ok');
    if (to && isFav('pl', key)) autoDlTick();
  }
  if (NP.open) { closeModal(); renderNowPlaying(); } else {
    modal(title, '<div class="sb-say" role="status"></div>');
    mine = S.modal;
    S.onModalClose = () => ended(false);
  }
  next();
}
for (const e of ['play', 'timeupdate']) onAudio(e, () => BUILD.on?.check());
addEventListener('resize', () => { if (NP.open) BUILD.on?.paint(); });
document.addEventListener('keydown', (e) => {
  if (!BUILD.on || !NP.open || S.modal || !(e.ctrlKey || e.metaKey) || e.shiftKey || e.altKey || e.key.toLowerCase() !== 'z' || e.target.closest?.('input, textarea, [contenteditable]')) return;
  e.preventDefault();
  BUILD.on.undo();
});
/* ---------- smart playlists ----------
   Rules, with how many songs fit them as they're set (core/src/smart.rs). Plex keeps the playlist
   filled by itself, in every Plex app. */
async function smartEdit(p) {
  let rules;
  try { rules = await call('plex_smart_rules', { key: p.key }); } catch { return; }
  // (the name of its genre)
  if (rules.genre && !BROWSE.values.genre?.length) BROWSE.values.genre = await invoke('plex_browse_values', { field: 'genre' }).catch(() => null) || [];
  smartNew(p, rules);
}
/* A new one, or other rules for `p`, which has the rules `was`. */
function smartNew(p = null, was = null) {
  const sel = (id, opts) => `<select id="${id}">${opts.map(([v, l]) => `<option value="${v}">${l}</option>`).join('')}</select>`;
  const row = (id, name, html) => `<div class="prow"><label for="${id}">${name}</label><div class="ctl">${html}</div></div>`;
  const m = modal(p ? 'Edit rules' : 'New smart playlist', `<p class="desc" style="margin-top:0">Set the rules. Plex puts in every song that fits and keeps it up to date.</p>
    ${row('smRate', 'Rating', sel('smRate', [[0, 'Any'], [5, '5 stars'], [4, '4 stars and up'], [3, '3 stars and up']]))}
    ${row('smPlayed', 'Played', sel('smPlayed', [['', 'Any'], ['never', 'Never'], ['idle:30', 'Not in the last month'], ['idle:90', 'Not in the last 3 months'], ['idle:180', 'Not in the last 6 months'], ['idle:365', 'Not in the last year'], ['lately:7', 'In the last week'], ['lately:30', 'In the last month'], ['often:5', '5 times or more'], ['often:10', '10 times or more'], ['often:25', '25 times or more']]))}
    ${row('smGenre', 'Genre', sel('smGenre', [['', 'Any']]))}
    ${row('smFrom', 'Years', '<input type="number" class="narrow" id="smFrom" placeholder="From" min="1900" max="2100" inputmode="numeric" aria-label="From year"><span class="muted">to</span><input type="number" class="narrow" id="smTo" placeholder="To" min="1900" max="2100" inputmode="numeric" aria-label="To year">')}
    ${row('smAdded', 'Added', sel('smAdded', [[0, 'Any time'], [30, 'In the last month'], [90, 'In the last 3 months'], [365, 'In the last year']]))}
    ${row('smLimit', 'Songs', `${sel('smLimit', [[25, '25'], [50, '50'], [100, '100'], [200, '200'], [0, 'All of them']])}${sel('smOrder', [['random', 'Shuffled'], ['rating', 'Highest rated first'], ['plays', 'Most played first'], ['oldest', 'Longest since played first'], ['added', 'Newest first']])}`)}
    ${row('smName', 'Name', '<input type="text" id="smName" maxlength="100" autocomplete="off">')}`,
  `<span class="muted sm-count" id="smCount" aria-live="polite"></span><button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="smGo" disabled>${p ? 'Save' : 'Create playlist'}</button>`);
  const g = (id) => $(`#${id}`, m);
  g('smLimit').value = '100';
  g('smOrder').setAttribute('aria-label', 'Order');
  // Picks what a playlist has now, also when it isn't among the choices (set in another Plex app).
  const pick = (id, value, name) => {
    const el = g(id);
    if (![...el.options].some((o) => o.value === String(value))) el.add(new Option(name, value));
    el.value = String(value);
  };
  if (was) {
    const days = plural(was.played_days, 'day');
    pick('smRate', was.stars, `${plural(was.stars, 'star')} and up`);
    if (was.played === 'often') pick('smPlayed', `often:${was.plays}`, `${plural(was.plays, 'time')} or more`);
    else if (was.played_days) pick('smPlayed', `${was.played}:${was.played_days}`, was.played === 'idle' ? `Not in the last ${days}` : `In the last ${days}`);
    else pick('smPlayed', was.played);
    if (was.genre) pick('smGenre', was.genre, (BROWSE.values.genre || []).find((x) => x.key === was.genre)?.title || 'The one it has now');
    g('smFrom').value = was.year_from || '';
    g('smTo').value = was.year_to || '';
    pick('smAdded', was.added_days, `In the last ${plural(was.added_days, 'day')}`);
    pick('smLimit', was.limit, was.limit);
    pick('smOrder', was.order, 'As set in Plex');
  }
  const year = (id) => { const y = parseInt(g(id).value, 10); return y >= 1900 && y <= 2100 ? y : 0; };
  const rules = () => {
    const [played, n] = g('smPlayed').value.split(':');
    return {
      stars: +g('smRate').value, genre: g('smGenre').value, year_from: year('smFrom'), year_to: year('smTo'),
      played, played_days: played === 'often' ? 0 : +n || 0, plays: played === 'often' ? +n : 0,
      added_days: +g('smAdded').value, order: g('smOrder').value, own_order: was?.own_order || '', limit: +g('smLimit').value,
    };
  };
  // A name from the rules, until one is typed.
  const named = (r) => [
    r.genre ? g('smGenre').selectedOptions[0].textContent : '',
    r.year_from && r.year_to ? (r.year_from === r.year_to ? String(r.year_from) : `${r.year_from} to ${r.year_to}`) : r.year_from ? `${r.year_from} on` : r.year_to ? `Up to ${r.year_to}` : '',
    r.stars ? (r.stars === 5 ? '5 stars' : `${plural(r.stars, 'star')} and up`) : '',
    { never: 'Never played', idle: 'Not played lately', lately: 'Played lately', often: 'Most played' }[r.played] || '',
    r.added_days ? 'Added lately' : '',
  ].filter(Boolean).join(', ') || 'Shuffled library';
  // (one named after its rules goes on being; any other name stays)
  if (p && p.title !== named(was)) g('smName').value = p.title;
  let seq = 0;
  const count = async () => {
    const my = ++seq;
    const r = rules();
    g('smName').placeholder = named(r);
    let n;
    try { n = await invoke('plex_smart_count', { rules: r }); } catch (e) { n = String(e).replace(/^Error: /, ''); }
    if (my !== seq || !m.isConnected) return;
    const good = typeof n === 'number';
    g('smCount').textContent = !good ? n : !n ? 'No songs fit these rules right now.' : `${plural(n, 'song')} ${n === 1 ? 'fits' : 'fit'}${r.limit && n > r.limit ? `; the playlist holds ${r.limit}` : ''}.`;
    g('smGo').disabled = !good || !n;
  };
  const recount = debounce(count, 350);
  $('.modal-body', m).addEventListener('input', (e) => {
    if (e.target.id === 'smName') return;
    // (nothing is made from rules that haven't been counted)
    seq++;
    g('smGo').disabled = true;
    g('smCount').textContent = 'Counting…';
    recount();
  });
  g('smCount').textContent = 'Counting…';
  count();
  (async () => {
    if (!BROWSE.values.genre?.length) {
      try { BROWSE.values.genre = await invoke('plex_browse_values', { field: 'genre' }); } catch { return; }
    }
    if (!m.isConnected) return;
    const el = g('smGenre'), now = el.value;
    el.length = 1;
    el.insertAdjacentHTML('beforeend', BROWSE.values.genre.map((x) => `<option value="${esc(x.key)}">${esc(x.title)}</option>`).join(''));
    pick('smGenre', now, 'The one it has now');
    g('smName').placeholder = named(rules());
  })();
  g('smGo').onclick = async () => {
    const r = rules();
    const title = g('smName').value.trim() || named(r);
    g('smGo').disabled = true;
    if (p) {
      try {
        await call('plex_smart_change', { key: p.key, rules: r });
        if (title !== p.title) await call('plex_playlist_rename', { key: p.key, title });
      } catch { g('smGo').disabled = false; return; }
      closeModal();
      toast(`Changed the rules of "${title}".`, 'ok');
      await loadPlaylists();
      renderNav();
      if ([`playlist:${p.key}`, 'playlists'].includes(S.route)) go(S.route, false);
      return;
    }
    let key;
    try { key = await call('plex_smart_new', { title, rules: r }); } catch { g('smGo').disabled = false; return; }
    closeModal();
    toast(`Made the smart playlist "${title}".`, 'ok');
    await loadPlaylists();
    renderNav();
    go(`playlist:${key}`);
  };
}
// Deletes a playlist from Plex, once that's been confirmed, and what's kept of it here: its download,
// its ♥, its pin and its place in the recent searches. The app keeps what it takes to make it again
// (core/src/deleted.rs), with its ♥ and pin.
function deletePlaylist(p) {
  const draft = isDraft(p.key); // (nothing in it yet, and not in Plex)
  const m = modal('Delete playlist?', draft ? `<p style="margin:0"><b>${esc(p.title)}</b> has no songs yet. It can't be brought back.</p>` : `<p style="margin-top:0"><b>${esc(p.title)}</b>${p.count ? ` (${plural(p.count, 'song')})` : ''} will be deleted from Plex, on all your devices. You can bring it back on this device for ${DELETED.days} days.</p>
    <p class="muted" style="margin-bottom:0">The songs stay in your library.${offlineOf(p.key) ? ' Its download on this device is removed too.' : ''}</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn danger" id="plDelGo">Delete</button>');
  const b = $('#plDelGo', m);
  $('.modal-foot [data-close]', m).focus();
  b.onclick = async () => {
    b.disabled = true;
    const pin = PINS.list.findIndex((x) => x.t === 'playlist' && x.id === p.key);
    const page = { fav: FAVS.pl.indexOf(p.key), pin, pinned: PINS.list[pin] || null };
    try { await call('plex_playlist_delete', { key: p.key, page }); } catch { b.disabled = false; return; }
    closeModal();
    await loadDeleted();
    S.plexPlaylists = (S.plexPlaylists || []).filter((x) => x.key !== p.key);
    if (offlineOf(p.key) || OFF.busy === p.key) { await invoke('offline_remove', { key: p.key }).catch(() => {}); await loadOffline(); }
    if (isFav('pl', p.key)) { FAVS.pl = FAVS.pl.filter((x) => x !== p.key); favSave(); }
    if (isPinned('playlist', p.key)) { PINS.list = PINS.list.filter((x) => !(x.t === 'playlist' && x.id === p.key)); pinsSave(); }
    RECENT.list = RECENT.list.filter((x) => !(x.k === 'playlist' && x.id === p.key));
    recentSave();
    histDrop(`playlist:${p.key}`);
    if (['playlists', 'browse:downloaded'].includes(S.route)) go(S.route, false); else renderNav();
    const kept = !draft && DELETED.list.find((x) => x.key === p.key);
    toast(`Deleted "${p.title}".`, 'ok', kept ? 10000 : 4500, kept ? { label: 'Undo', run: () => bringBack(kept) } : null);
  };
}
/* ---------- deleted playlists, kept for a while to bring back ---------- */
const DELETED = { list: [], days: 30, busy: false }; // { id, key, title, count, smart, at, days_left }, the last deleted first (days: DAYS in core/src/deleted.rs)
async function loadDeleted() {
  DELETED.list = (S.settings?.plex?.server_url && await invoke('plex_deleted_playlists').catch(() => null)) || [];
}
// Makes it again. Plex gives it another key, so what's kept by key here (its ♥, its pin, how it's
// mixed) moves over to that one.
async function bringBack(d) {
  if (DELETED.busy) return false;
  DELETED.busy = true;
  let r;
  try { r = await call('plex_playlist_bring_back', { id: d.id }); } catch { return false; } finally { DELETED.busy = false; }
  const { key, old_key: old, page } = r;
  if (page?.fav >= 0 && !isFav('pl', key)) { FAVS.pl.splice(page.fav, 0, key); favSave(); }
  if (page?.pinned && !isPinned('playlist', key)) { PINS.list.splice(Math.max(0, page.pin), 0, { ...page.pinned, id: key }); pinsSave(); }
  const { [old]: mix, ...others } = MIX.lists;
  if (mix) { MIX.lists = { ...others, [key]: mix }; mixesKeep(); }
  await loadPlaylists();
  if (['playlists', 'home'].includes(S.route)) go(S.route, false); else renderNav();
  const but = [
    r.missing && `${plural(r.missing, 'song')} ${r.missing === 1 ? "isn't" : "aren't"} in your library any more`,
    !r.cover && "Plex didn't take its cover",
  ].filter(Boolean).join(', and ');
  toast(`"${r.title}" is back${but ? `, but ${but}` : ''}.`, but ? 'warn' : 'ok', 8000, { label: 'Open', run: () => go(`playlist:${key}`) });
  return true;
}
async function showDeleted() {
  await loadDeleted();
  const m = modal('Recently deleted', DELETED.list.length ? `<p class="muted" style="margin-top:0">Playlists deleted in Plexora on this device. Each can be brought back for ${DELETED.days} days.</p>
    <div class="del-list">${DELETED.list.map((d) => `<div class="del-row">${ic(d.smart ? 'sparkle' : 'playlist')}<div><b class="ellipsis">${esc(d.title)}</b><span>${d.smart ? 'Smart playlist' : plural(d.count, 'song')} • ${plural(d.days_left, 'day')} left</span></div><button class="btn sm" data-back="${esc(d.id)}" aria-label="Bring back ${esc(d.title)}">Bring back</button></div>`).join('')}</div>`
    : '<p class="muted" style="margin:0">There are no deleted playlists to bring back.</p>');
  $$('[data-back]', m).forEach((b) => (b.onclick = async () => {
    const all = $$('[data-back]', m);
    all.forEach((x) => (x.disabled = true));
    b.textContent = 'Bringing back…';
    if (await bringBack(DELETED.list.find((d) => d.id === b.dataset.back))) { if (m.isConnected) closeModal(); return; }
    all.forEach((x) => (x.disabled = false));
    b.textContent = 'Bring back';
  }));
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
    if ([`playlist:${p.key}`, 'playlists'].includes(S.route)) go(S.route, false);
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
// Make sure Plexora is connected to Spotify (walking through the one-time setup if not), then go on.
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
    <p class="muted small" style="margin-bottom:0">Then choose Connect. Your browser asks you to allow Plexora on your Spotify account: approve it with the same account that owns the developer app (or one added under the app's User Management), and come back here.</p>`,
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
    if (routeHead(S.route) === 'settings') go(S.route, false);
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

