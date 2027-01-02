'use strict';
/* Plexora's page, part 13 of 16 (index.html loads them in order): Settings. */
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

/* ---------- updates (core/src/update.rs) ----------
   Looked for once a day (unless turned off in Settings → Updates); a newer version shows a notice
   with Install, which downloads it, closes Plexora, installs and opens it again. Where Plexora can't
   do that itself it's Download instead, which opens the file in the browser. */
const UPD = { auto: true, last: 0, tried: null }; // (tried: the update being installed, { version, url }, until the next start)
try { Object.assign(UPD, JSON.parse(localStorage.getItem('mh-update') || '{}')); } catch { /* defaults */ }
function updSave() {
  try { localStorage.setItem('mh-update', JSON.stringify({ auto: UPD.auto, last: UPD.last, tried: UPD.tried })); } catch { /* this session */ }
}
const updLabel = (u) => (u.installs ? 'Install and restart' : 'Download');
let updAt = null; // the notice of how far it is, while an update is being installed
async function updInstall(u) {
  if (updAt) return;
  updAt = document.createElement('div');
  updAt.className = 'toast info';
  updAt.textContent = `Downloading Plexora ${u.latest}…`;
  $('#toasts').append(updAt);
  UPD.tried = { version: u.latest, url: u.download_url || u.page_url };
  updSave();
  try {
    await invoke('update_install');
    updAt.textContent = `Installing Plexora ${u.latest}. It opens again by itself.`;
  } catch (e) {
    updAt.remove();
    updAt = null;
    UPD.tried = null;
    updSave();
    toast(String(e), 'error', 15000, { label: 'Download it instead', run: () => updGet({ ...u, installs: false }) });
  }
}
/* At the next start: when it's still another version, the update didn't go in, so the installer is
   offered to run by hand. (Closed halfway through the download counts too.) */
async function updCheckTried() {
  const t = UPD.tried;
  if (!t) return;
  const v = (await invoke('app_info').catch(() => null))?.version;
  if (!v) return;
  UPD.tried = null;
  updSave();
  if (v !== t.version) toast(`Plexora ${t.version} wasn't installed. This is still ${v}.`, 'error', 30000, { label: 'Download it instead', run: () => updGet({ latest: t.version, download_url: t.url }) });
}
function updShow(e) {
  if (updAt) updAt.textContent = e.payload.percent < 100 ? `Downloading Plexora ${e.payload.version}: ${e.payload.percent}%` : `Installing Plexora ${e.payload.version}. It opens again by itself.`;
}
function updGet(u) {
  if (u.installs) { updInstall(u); return; }
  invoke('open_path', { path: u.download_url || u.page_url }).catch((e) => toast(String(e), 'error', 9000));
  if (IS_ANDROID) toast('Once it has downloaded, open it to install the update. Your settings are kept.', 'info', 9000);
}
/* What's new: the release notes of this version, shown once after an update (and from Settings →
   Updates). A new install isn't told; one that's offline is told at the next start. */
function showNotes(version, notes) {
  modal(`What's new in Plexora ${version}`, notes
    ? `<p style="white-space:pre-wrap;margin:0">${esc(notes)}</p>`
    : '<p class="muted" style="margin:0">This version has no notes.</p>', '<button class="btn primary" data-close>Got it</button>');
}
async function whatsNew() {
  const v = (await invoke('app_info').catch(() => null))?.version;
  if (!v) return;
  let seen = '';
  try { seen = localStorage.getItem('mh-seen-version') || ''; } catch { return; }
  const mark = () => { try { localStorage.setItem('mh-seen-version', v); } catch { /* asked again next time */ } };
  if (seen === v) return;
  // Never noted: a new install (nothing to tell), or one updated from before this existed (signed in).
  if (!seen && !S.settings?.plex?.token) { mark(); return; }
  let notes;
  try { notes = await invoke('update_notes', { version: v }); } catch { return; } // offline: next start
  mark();
  if (notes && !S.modal) showNotes(v, notes);
}

async function updTick() {
  if (!UPD.auto || Date.now() - UPD.last < 20 * 3600e3) return;
  let u;
  try { u = await invoke('update_check'); } catch { return; } // offline, or nothing published yet
  UPD.last = Date.now();
  updSave();
  if (u.newer) toast(`Plexora ${u.latest} is out.`, 'ok', 15000, { label: updLabel(u), run: () => updGet(u) });
}

/* ---------- back up and restore ----------
   What's kept on this device that you made or chose, in one JSON file: the page's own storage (by
   name: BACKUP_KEYS), a few of the settings kept by the core, and your own pictures. Never the
   sign-ins: links kept in the page's storage carry a stand-in (linkTokens), put back here too. */
const BACKUP_KEYS = ['mh-custom', 'mh-looks', 'mh-favs', 'mh-pins', 'mh-playback', 'mh-mix', 'mh-eq', 'mh-np-colors', 'mh-lyr-shift', 'mh-viz', 'mh-viz-color', 'mh-viz-last', 'mh-lyrics', 'mh-dj', 'mh-share-fav', 'mh-now-side', 'mh-now-tab', 'mh-np-tab'];
const BACKUP_SET = ['lyrics_online', 'organize_pattern', 'custom_profiles'];
const BACKUP_PIC = 8 * 1024 * 1024; // the biggest picture taken along, and all of them together:
const BACKUP_PICS = 16 * 1024 * 1024;
const hideTokens = (s) => { for (const [t, m] of linkTokens()) s = s.split(t).join(m); return s; };
async function backupMake() {
  const page = {};
  for (const k of BACKUP_KEYS) { const v = localStorage.getItem(k); if (v != null) page[k] = v; }
  const pics = [], left = [];
  let room = BACKUP_PICS;
  try {
    const keys = await mediaStore('readonly', (st) => st.getAllKeys());
    for (const k of keys || []) {
      const rec = await mediaStore('readonly', (st) => st.get(k));
      if (!rec?.blob) continue;
      const type = rec.type || rec.blob.type || '';
      if (!type.startsWith('image/') || rec.blob.size > BACKUP_PIC || rec.blob.size > room) { left.push(rec.name || 'a picture'); continue; }
      room -= rec.blob.size;
      const data = await new Promise((ok, no) => { const f = new FileReader(); f.onload = () => ok(f.result); f.onerror = () => no(f.error); f.readAsDataURL(rec.blob); });
      pics.push({ key: String(k), name: rec.name || '', type, data: String(data).split(',')[1] || '' });
    }
  } catch { /* the pictures can't be read: the rest */ }
  const version = await invoke('app_info').then((i) => i.version, () => '');
  const b = {
    app: 'Plexora', backup: 1, version, made: new Date().toISOString(), from: IS_ANDROID ? 'Android' : 'Windows',
    page, wish: WISH.list.map(({ have, ...w }) => w), settings: Object.fromEntries(BACKUP_SET.filter((k) => S.settings?.[k] !== undefined).map((k) => [k, S.settings[k]])), pics,
  };
  return { text: hideTokens(JSON.stringify(b)), left };
}
async function backupSave() {
  let b;
  try { b = await backupMake(); } catch (e) { toast(`Couldn't make the backup. ${e?.message || e}`, 'error', 8000); return; }
  const d = new Date();
  const name = `Plexora backup ${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}.json`;
  const note = b.left.length ? ` Not in it, as only pictures up to 8 MB are taken along: ${b.left.join(', ')}.` : '';
  if (IS_ANDROID && window.PlexHubFile) {
    // Android asks where to keep it, and answers here (MainActivity.kt).
    window.plexHubFile = (r) => {
      if (r === 'saved') toast(`Backup saved.${note}`, 'ok', note ? 9000 : 5000);
      else toast('Couldn\'t save the backup there. Try another place.', 'error', 8000);
    };
    window.PlexHubFile.save(name, b.text);
    return;
  }
  const url = URL.createObjectURL(new Blob([b.text], { type: 'application/json' }));
  saveAs(url, name);
  setTimeout(() => URL.revokeObjectURL(url), 60000);
  toast(`Saved the backup to your Downloads folder.${note}`, 'ok', note ? 9000 : 5000);
}
// What a backup file holds, or null when it isn't one.
function backupRead(text) {
  let b;
  try { b = JSON.parse(text); } catch { return null; }
  if (b?.app !== 'Plexora' || !(b.backup >= 1) || typeof b.page !== 'object' || !b.page) return null;
  return b;
}
async function backupOpen() {
  const f = await pickFile(IS_ANDROID ? '' : '.json');
  if (!f) return;
  const b = f.size < 64 * 1024 * 1024 ? backupRead(await f.text().catch(() => '')) : null;
  if (!b) { toast(`${f.name} isn't a Plexora backup.`, 'warn', 6000); return; }
  if (b.backup > 1) { toast('This backup is from a newer Plexora. Update this one first.', 'warn', 8000); return; }
  const wish = Array.isArray(b.wish) ? b.wish.length : 0;
  const pics = Array.isArray(b.pics) ? b.pics.length : 0;
  const made = new Date(b.made);
  const m = modal('Restore this backup?', `<p style="margin-top:0">Made ${isNaN(made) ? '' : `on ${esc(made.toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: 'numeric' }))} `}with Plexora ${esc(b.version || '')} on ${esc(b.from || 'another device')}.</p>
    <p>Your colours, layout, saved looks, pins, favourites and player settings here are replaced by the ones in it.${wish ? ` Its Wishlist (${wish.toLocaleString()}) is added to yours.` : ''}${pics ? ` ${plural(pics, 'picture')} of your own ${pics === 1 ? 'comes' : 'come'} too.` : ''}</p>
    <p class="muted" style="margin-bottom:0">You stay signed in. The music stops and Plexora opens again. Pins and favourite playlists need the same Plex server.</p>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="stBkGo">Restore</button>');
  $('#stBkGo', m).onclick = async (e) => {
    e.currentTarget.disabled = true;
    try { await backupApply(b); } catch (err) { closeModal(); toast(`Couldn't restore all of it. ${err?.message || err}`, 'error', 9000); return; }
    if (curTrack() && !CAST.on) P.audio.pause();
    location.reload();
  };
}
async function backupApply(b) {
  const like = (a, x) => typeof a === typeof x && Array.isArray(a) === Array.isArray(x);
  const keep = Object.fromEntries(BACKUP_SET.filter((k) => b.settings?.[k] != null && like(b.settings[k], S.settings[k])).map((k) => [k, b.settings[k]]));
  if (Object.keys(keep).length) await saveSettings((x) => Object.assign(x, keep));
  for (const p of Array.isArray(b.pics) ? b.pics : []) {
    if (typeof p?.key !== 'string' || !/^(banner|avatar|lib:[\w-]+)$/.test(p.key) || !/^image\//.test(p.type || '')) continue;
    const bytes = Uint8Array.from(atob(String(p.data || '')), (x) => x.charCodeAt(0));
    await mediaStore('readwrite', (st) => st.put({ key: p.key, blob: new Blob([bytes], { type: p.type }), type: p.type, name: String(p.name || '') }, p.key));
  }
  const web = (u) => (/^https?:\/\//.test(u || '') ? String(u) : '');
  wishAdd((Array.isArray(b.wish) ? b.wish : []).filter((w) => w && typeof w.title === 'string' && w.title).map((w) => ({ kind: w.kind === 'album' ? 'album' : 'song', title: w.title, artist: String(w.artist || ''), album: String(w.album || ''), duration: +w.duration || 0, tracks: +w.tracks || 0, cover: web(w.cover), url: web(w.url) })), true);
  // Last, with nothing after it that could write the old ones back.
  for (const k of BACKUP_KEYS) { if (typeof b.page[k] === 'string') localStorage.setItem(k, b.page[k]); else localStorage.removeItem(k); }
}

/* ---------- the same setup on your other devices ----------
   Pins, favourites, colours, how playlists are mixed and moved lyrics (off until turned on): kept in
   your Plex account, in the description of a playlist (SETUP in core/src/wishbox.rs), as single
   choices: key -> [value, when it was chosen (s)], null for one that was taken away. Each device
   finds what changed on it since it last looked (setupStamp), and the newest choice counts for each
   (setupMerge). The layout, Home, the player's buttons and the sound stay each device's own.
   Setup.kt in android/core does the same, with the same keys:
     c:… p:…   the accent, background and so on, and the parts' own colours ('' for none)
     a:…       the player's colour for an album (npAlbumKey)
     s:…       a song's lyrics moved, in ms
     m:7       playlist 7 is mixed; m:7:1>2 how song 1 goes into song 2 there
     n:t:id    a pin [name, sub, icon]; n their order        f:pl:id  a favourite; f:pl their order
   Albums go by Plex's number, also those of a library folder (setupId). */
const SETUP = { set: '', server: '', base: {}, ids: {}, map: null, busy: false, again: false, unsent: false, at: 0, tried: 0, error: '' };
try {
  const s = JSON.parse(localStorage.getItem('mh-setup') || '{}') || {};
  for (const k of ['set', 'server']) if (typeof s[k] === 'string') SETUP[k] = s[k]; // set: '1' on, '0' turned off here, '' not chosen
  for (const k of ['base', 'ids']) if (s[k] && typeof s[k] === 'object') SETUP[k] = s[k];
} catch { /* off */ }
const SETUP_GONE_FOR = 180 * 86400;
const SETUP_LOOK = ['accent', 'base', 'npColor', 'plGlass'];
const SETUP_FAVS = ['pl', 'ar', 'al'];
function setupSave() {
  try { localStorage.setItem('mh-setup', JSON.stringify({ set: SETUP.set, server: SETUP.server, base: SETUP.base, ids: SETUP.ids })); } catch { /* this session */ }
}
function setupSet(v) {
  SETUP.set = v;
  SETUP.error = '';
  if (v !== '1') SETUP.base = {};
  setupSave();
}
const setupSame = (a, b) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null);
// What an album, artist or playlist is called on every device; '' for what only this one has (a
// folder that isn't in Plex, a playlist with no songs yet).
function setupId(kind, id) {
  if (kind === 'playlist' || kind === 'pl') return id.startsWith('new-') ? '' : id;
  if ((kind !== 'album' && kind !== 'al') || id.startsWith('plex:')) return id;
  // (remembered, so that a folder Plex can't be asked about for now doesn't count as taken away)
  if (SETUP.map?.[id]) SETUP.ids[id] = SETUP.map[id];
  return SETUP.ids[id] || '';
}
const setupPinId = (p) => { const id = setupId(p.t, p.id); return id && `${p.t}:${id}`; };
// This device's choices, as they're kept.
function setupNow() {
  const o = {};
  for (const k of SETUP_LOOK) o[`c:${k}`] = CUSTOM[k];
  o['c:viz'] = VIZ.color;
  for (const k of DESK_PARTS) o[`p:${k}`] = CUSTOM.colors[k] || '';
  for (const [k, v] of NP_PICK) o[`a:${k}`] = v;
  for (const [k, v] of LYR_SHIFT) o[`s:${k}`] = v;
  for (const [key, l] of Object.entries(MIX.lists)) {
    if (!setupId('pl', key)) continue;
    if (l.on) o[`m:${key}`] = 1;
    for (const [pair, how] of Object.entries(l.own || {})) o[`m:${key}:${pair}`] = how;
  }
  const list = (order, ids) => { o[order] = [...new Set(ids.filter(Boolean))]; };
  for (const p of PINS.list) { const id = setupPinId(p); if (id) o[`n:${id}`] ??= [p.name || '', p.sub || '', p.icon || '']; }
  list('n', PINS.list.map(setupPinId));
  for (const k of SETUP_FAVS) {
    list(`f:${k}`, FAVS[k].map((id) => setupId(k, id)));
    for (const id of o[`f:${k}`]) o[`f:${k}:${id}`] = 1;
  }
  return o;
}
// Notes what was changed here since the last time. `at`: when that was (now, unless it's given).
// An entry's third part is what this device makes of a value it can't show as it is.
function setupStamp(at = 0) {
  const now = setupNow();
  let changed = false;
  for (const k of new Set([...Object.keys(now), ...Object.keys(SETUP.base)])) {
    const e = SETUP.base[k];
    if (setupSame(now[k], e && (e.length > 2 ? e[2] : e[0]))) continue;
    // (in any case after what it was before: clocks differ)
    SETUP.base[k] = [now[k] ?? null, at || Math.max(Math.floor(Date.now() / 1000), (e?.[1] || 0) + 1)];
    changed = true;
  }
  return changed;
}
// Takes what's newer in the kept choices. Gives the ones that changed here, and notes whether some of
// this device's are newer than those kept (SETUP.unsent).
function setupMerge(kept) {
  const changed = new Set();
  const old = Date.now() / 1000 - SETUP_GONE_FOR;
  for (const [k, e] of Object.entries(kept || {})) {
    if (!Array.isArray(e) || !Number.isFinite(e[1])) continue;
    const mine = SETUP.base[k];
    if (mine && mine[1] > e[1]) continue;
    if (!setupSame(mine?.[0], e[0])) changed.add(k);
    else if (mine) { mine[1] = e[1]; continue; }
    SETUP.base[k] = [e[0], e[1]];
  }
  SETUP.unsent = Object.entries(SETUP.base).some(([k, e]) => !(kept?.[k]?.[1] >= e[1]));
  for (const [k, e] of Object.entries(SETUP.base)) if (e[0] === null && e[1] < old) delete SETUP.base[k];
  return changed;
}
// Puts the choices that changed (their keys) to use here.
function setupUse(changed) {
  const hit = (...starts) => [...changed].some((k) => starts.some((s) => k.startsWith(s)));
  const val = (k) => SETUP.base[k]?.[0];
  // What there is under a key, the newest first: [the rest of the key, value].
  const under = (s) => Object.entries(SETUP.base).filter(([k, e]) => k.startsWith(s) && e[0] !== null).sort(([a, x], [b, y]) => y[1] - x[1] || (a < b ? -1 : 1)).map(([k, e]) => [k.slice(s.length), e[0]]);
  // In the kept order; what isn't in it comes first, or last.
  const inOrder = (ids, order, first) => {
    const at = new Map((Array.isArray(order) ? order : []).map((id, i) => [id, i]));
    const rest = ids.filter((id) => !at.has(id));
    const known = ids.filter((id) => at.has(id)).sort((a, b) => at.get(a) - at.get(b));
    return first ? [...rest, ...known] : [...known, ...rest.reverse()];
  };
  const here = new Map(Object.entries({ ...SETUP.ids, ...SETUP.map }).filter(([id]) => S.albumById?.has(id)).map(([id, plex]) => [plex, id]));
  const mine = (kind, id) => ((kind === 'album' || kind === 'al') && here.get(id)) || id;

  if (hit('c:', 'p:')) {
    const want = { ...CUSTOM, colors: { ...CUSTOM.colors } };
    for (const k of SETUP_LOOK) want[k] = val(`c:${k}`) ?? CUSTOM[k];
    for (const k of DESK_PARTS) if (val(`p:${k}`) !== undefined) want.colors[k] = val(`p:${k}`);
    const c = loadCustom(want); // (leaves out anything odd)
    setCustom((x) => { for (const k of [...SETUP_LOOK, 'colors']) x[k] = c[k]; });
    const viz = val('c:viz');
    if (viz !== VIZ.color && (viz === 'cover' || /^#[0-9a-f]{6}$/.test(viz || ''))) setVizColor(viz);
  }
  if (hit('a:')) {
    NP_PICK.clear();
    for (const [k, v] of under('a:')) if (v === 'black' || /^#[0-9a-f]{6}$/.test(v)) NP_PICK.set(k, v);
    npPickSave();
    if (curTrack()) npTint(curTrack());
  }
  if (hit('s:')) {
    LYR_SHIFT.clear();
    for (const [k, v] of under('s:')) if (Number.isFinite(v) && v) LYR_SHIFT.set(k, v);
    lyrShiftSave();
  }
  if (hit('m:')) {
    const lists = Object.fromEntries(Object.entries(MIX.lists).filter(([k]) => !setupId('pl', k)));
    for (const [k, v] of under('m:')) {
      const at = k.indexOf(':');
      const l = (lists[at < 0 ? k : k.slice(0, at)] ||= { on: false, own: {} });
      if (at < 0) l.on = !!v; else if (v && typeof v === 'object') l.own[k.slice(at + 1)] = v;
    }
    MIX.lists = lists;
    mixesKeep();
  }
  if (hit('n')) {
    const pins = new Map(under('n:').filter(([, v]) => Array.isArray(v)));
    const made = inOrder([...pins.keys()], val('n'), true).map((k) => {
      const [t, id] = [k.slice(0, k.indexOf(':')), k.slice(k.indexOf(':') + 1)];
      const [name, sub, icon] = pins.get(k).map((x) => String(x || ''));
      return { t, id: mine(t, id), name, sub: sub || '', icon: icon || '' };
    });
    PINS.list = [...PINS.list.filter((p) => !setupPinId(p)), ...made];
    pinsSave();
    hsRedraw('pinned');
  }
  for (const k of SETUP_FAVS) {
    if (!hit(`f:${k}`)) continue;
    FAVS[k] = [...inOrder(under(`f:${k}:`).map(([id]) => id), val(`f:${k}`), false).map((id) => mine(k, id)), ...FAVS[k].filter((id) => !setupId(k, id))];
    favSave();
    hsRedraw({ pl: 'favorites', ar: 'favArtists', al: 'flow' }[k]);
    if (k !== 'al') hsRedraw('flow');
    if (k === 'pl') { renderNav(); setTimeout(autoDlTick, 500); }
  }
}
// What this device made of them isn't a change of its own.
function setupSettle() {
  const now = setupNow();
  for (const [k, e] of Object.entries(SETUP.base)) SETUP.base[k] = setupSame(now[k], e[0]) ? [e[0], e[1]] : [e[0], e[1], now[k] ?? null];
}
const setupPack = () => JSON.stringify({ v: 1, i: Object.fromEntries(Object.entries(SETUP.base).sort(([a], [b]) => (a < b ? -1 : 1)).map(([k, e]) => [k, [e[0], e[1]]])) });
// Reads the kept choices, puts them together with this device's and writes back what that makes.
// `create`: turns it on here. True when done.
async function setupSync(create = false) {
  const plex = S.settings?.plex || {};
  if ((SETUP.set !== '1' && !create) || !plex.server_url) return false;
  if (SETUP.busy) { SETUP.again = true; return false; }
  SETUP.busy = true;
  SETUP.tried = Date.now();
  const joins = SETUP.set !== '1';
  try {
    // Another server: its albums and playlists have other numbers.
    if (!joins && SETUP.server && plex.server_id && SETUP.server !== plex.server_id) { setupSet(''); return false; }
    const got = await invoke('setup_box_read');
    let news = false;
    if (S.source === 'local' && !SETUP.map) { SETUP.map = await invoke('setup_album_ids') || {}; news = true; }
    if (SETUP.set !== '1' && !create) return false; // turned off meanwhile
    if (got == null && !create) {
      setupSet('');
      toast('Your setup isn\'t shared between your devices any more: its playlist was deleted from Plex. Everything stays as it is here.', 'info', 9000);
      return false;
    }
    let kept = null;
    try { kept = got == null ? null : JSON.parse(got); } catch { /* unreadable: this device's choices instead */ }
    if (kept?.v > 1) throw new Error('It was changed by a newer Plexora. Update this one.');
    if (joins) SETUP.base = {};
    setupStamp(joins && kept ? 1 : 0); // (what's kept counts over what a device that joins in has)
    const changed = setupMerge(kept?.i);
    // (an album pinned on another device that has come into the library folder since)
    if (news) {
      const come = new Set(Object.values(SETUP.map));
      if (PINS.list.some((p) => p.t === 'album' && come.has(p.id))) changed.add('n');
      if (FAVS.al.some((id) => come.has(id))) changed.add('f:al');
    }
    if (changed.size) { setupUse(changed); setupSettle(); }
    if (!joins) setupSave();
    if (SETUP.unsent && !await invoke('setup_box_write', { setup: setupPack(), create })) { setupSet(''); return false; }
    SETUP.unsent = false;
    if (plex.server_id) SETUP.server = plex.server_id;
    if (joins) setupSet('1');
    SETUP.at = Date.now();
    SETUP.error = '';
    setupSave();
    return true;
  } catch (e) {
    if (joins) SETUP.base = {};
    SETUP.error = String(e?.message || e).replace(/^Error: /, '');
    throw e;
  } finally {
    SETUP.busy = false;
    setupDraw();
    if (SETUP.again) { SETUP.again = false; setTimeout(setupSyncQuiet, 1500); }
  }
}
// (a server that doesn't answer: it's tried again at the next change, or when you're back at Plexora)
const setupSyncQuiet = () => setupSync().catch(() => false);
// Something was chosen here (called wherever one of these is saved).
const setupSoon = debounce(() => {
  if (SETUP.set !== '1' || !setupStamp()) return;
  setupSave();
  setupSyncQuiet();
}, 2000);
function setupPush() { if (SETUP.set === '1') setupSoon(); }
function setupBack() { if (!document.hidden && Date.now() - SETUP.tried > 60000) setupSyncQuiet(); }
document.addEventListener('visibilitychange', setupBack);
window.addEventListener('focus', setupBack);
// At start: another of your devices has turned it on, and nothing was chosen here yet. Colours would
// be replaced, so it asks.
async function setupStart() {
  if (SETUP.set === '1') { setupSyncQuiet(); return; }
  if (SETUP.set || !S.settings?.plex?.server_url) return;
  try { if (await invoke('setup_box_read') == null) return; } catch { return; } // next start
  if (S.modal || S.drawer) return;
  const m = modal('Use your setup here too?', `<p style="margin-top:0">Your other devices share their pins, favourites, colours, mixes and lyrics timing. This one can join in.</p>
    <p class="muted" style="margin-bottom:0">The colours here change to theirs. Pins, favourites, mixes and lyrics timing are put together. You can turn this on or off later in Settings › Sync and backup.</p>`,
  '<button class="btn ghost" id="suNo">Not now</button><button class="btn primary" id="suYes">Use it here</button>');
  $('#suNo', m).onclick = () => { setupSet('0'); closeModal(); };
  setupOnButton($('#suYes', m));
}
function setupOnButton(b) {
  b.onclick = async () => {
    b.disabled = true;
    try {
      if (!await setupSync(true)) throw new Error('Try again in a moment.');
      closeModal();
      toast('Your setup is kept the same on your devices.', 'ok', 5000);
    } catch (err) {
      b.disabled = false;
      toast(`Couldn't share your setup. ${String(err).replace(/^Error: /, '')}`, 'error', 9000);
    }
  };
}
function setupTap() {
  if (SETUP.set === '1') {
    const m = modal('Same setup everywhere', `<p style="margin-top:0">It's on. Your pins, favourites, colours, mixes and lyrics timing are kept the same on every device where you turned this on.</p>
      <p class="muted" style="margin-bottom:0">Turning it off everywhere deletes the "Plexora Setup" playlist from Plex. Each device keeps what it has now.</p>`,
    '<button class="btn ghost" id="suAll">Turn off everywhere</button><button class="btn ghost" id="suHere">Turn off here</button>');
    $('#suHere', m).onclick = () => { setupSet('0'); closeModal(); setupDraw(); toast('This device keeps its own setup now.', 'ok', 4000); };
    $('#suAll', m).onclick = async () => {
      try { await call('setup_box_end'); } catch { return; }
      setupSet('');
      closeModal();
      setupDraw();
      toast('Every device keeps its own setup now.', 'ok', 5000);
    };
    return;
  }
  const m = modal('Same setup everywhere?', `<p style="margin-top:0">Pin something, pick a colour or change a mix on one device, and it changes on the others too. Your other devices ask to join in the next time Plexora is opened there.</p>
    <p style="margin-top:0">If another device has this on already, the colours here change to its colours, and the rest is put together.</p>
    <p class="muted" style="margin-bottom:0">It's kept in your own Plex, in a playlist named "Plexora Setup". Plexora hides it, but you will see it in Plexamp and other Plex apps, with one song in it. Leave it there: deleting it turns this off.</p>`,
  '<button class="btn ghost" data-close>Not now</button><button class="btn primary" id="suOn">Turn on</button>');
  setupOnButton($('#suOn', m));
}
// Its row on the Settings page.
function setupDraw() {
  const b = $('#stSetup');
  if (!b) return;
  const on = SETUP.set === '1';
  b.innerHTML = `${ic('sync')}${on ? 'On' : 'Turn on'}`;
  b.classList.toggle('primary', !on);
  $('#stSetupNow').textContent = !on ? '' : SETUP.error ? `Couldn't be matched just now: ${SETUP.error}` : SETUP.at ? `Matched with your other devices at ${new Date(SETUP.at).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })}.` : '';
}

/* ---------- carrying on from another device ----------
   What plays here is kept in your Plex account, in the description of a playlist (QUEUE in
   core/src/wishbox.rs): the one thing played last, on whichever device. Opened or come back to on
   another device, Plexora offers to carry on with it there. CarryOn.kt in android/core does the same:
     v: 1, id: the device, by: 'phone', 'tablet' or 'computer', name: what it's called, if anything
     t: when it last played (seconds), on: 1 while it's playing, over: 1 when it's played out or cleared
     q: the songs' Plex keys in the order they play, i: the one that's on, p: how far into it (ms)
     r: 'off', 'all' or 'one', f: the playlist it's from
     u: with shuffle on, the places in q in the order from before */
const CARRY = { on: true, id: '', at: 0, unsent: false, no: 0, until: 0, seen: 0, sig: '', sent: 0, pos: 0, timer: 0, looked: 0, offer: null, busy: false };
try {
  const c = JSON.parse(localStorage.getItem('mh-carry') || '{}') || {};
  // at: when music last played here; no: what was turned down (its t), and until when nothing is offered
  for (const k of ['on', 'id', 'at', 'unsent', 'no', 'until']) if (typeof c[k] === typeof CARRY[k]) CARRY[k] = c[k];
} catch { /* defaults */ }
const CARRY_MOST = 2000; // songs kept
const CARRY_BEFORE = 200; // of those, at most this many that have played, in a longer queue
const CARRY_EVERY = 30000; // while it plays
const CARRY_OLD = 30 * 86400;
function carrySave() {
  CARRY.id ||= [...crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, '0')).join('');
  const { on, id, at, unsent, no, until } = CARRY;
  try { localStorage.setItem('mh-carry', JSON.stringify({ on, id, at, unsent, no, until })); } catch { /* this session */ }
}
// Somebody else says what plays, or songs are being tried out.
const carryRests = () => !!(BUILD.on || TG.follow || LIVE.follow);
// What plays here, as it's kept (without t).
function carryNow() {
  const me = { v: 1, id: CARRY.id, by: 'computer' };
  const name = (S.settings?.plex?.device_name || '').trim();
  if (name) me.name = name;
  const time = P.idle ? SAVED.time : P.audio.currentTime || 0;
  const paused = P.idle || P.audio.paused;
  // (at the end of the queue the last song waits at its start)
  if (!curTrack() || (paused && !P.idle && time < 1 && !upcoming(true))) return { ...me, over: 1 };
  let order = P.queue.map((_, i) => i);
  if (P.shuffle && !CAST.on && P.queue.length > 1) {
    const next = shuffleUpcoming();
    const later = new Set([P.idx, ...next]);
    order = [...order.filter((i) => !later.has(i)), P.idx, ...next];
  }
  const shuffled = P.shuffle && !CAST.on;
  // (one that Plex has no number for stays behind)
  order = order.filter((i) => plexKey(P.queue[i]));
  let i = order.indexOf(P.idx);
  if (i < 0) return null;
  const from = order.length > CARRY_MOST ? Math.max(0, Math.min(i - CARRY_BEFORE, order.length - CARRY_MOST)) : 0;
  order = order.slice(from, from + CARRY_MOST);
  i -= from;
  const o = { ...me, q: order.map((k) => +P.queue[k].key), i, p: Math.round(time * 1000), r: P.repeat };
  if (!paused) o.on = 1;
  if (shuffled) o.u = order.map((k, at) => [k, at]).sort(([a], [b]) => a - b).map(([, at]) => at);
  if ((P.from || '').startsWith('pl:')) o.f = P.from.slice(3);
  return o;
}
// Called whenever the queue or the place in it is kept here (savePos).
function carryNote() {
  // (a queue from last time that hasn't been played isn't news)
  if (!CARRY.on || P.idle || carryRests() || !S.settings?.plex?.section_key) return;
  if (!P.audio.paused && CARRY.offer) carryHide();
  const now = carryNow();
  if (!now) return;
  const sig = JSON.stringify([now.q, now.i, now.r, now.u, now.on, now.over]);
  const same = sig === CARRY.sig;
  if (same && Math.abs((now.p || 0) - CARRY.pos) < 1000) return;
  CARRY.sig = sig;
  CARRY.pos = now.p || 0;
  CARRY.at = Math.max(Math.floor(Date.now() / 1000), CARRY.seen + 1);
  CARRY.unsent = true;
  carrySave();
  const wait = now.on && same ? Math.max(0, CARRY.sent + CARRY_EVERY - Date.now()) : now.on ? 3000 : 500;
  const due = Date.now() + wait;
  if (CARRY.timer && CARRY.due <= due) return;
  clearTimeout(CARRY.timer);
  CARRY.due = due;
  CARRY.timer = setTimeout(carrySend, wait);
}
async function carrySend() {
  clearTimeout(CARRY.timer);
  CARRY.timer = 0;
  if (!CARRY.on || !CARRY.unsent || carryRests()) return;
  const now = carryNow();
  if (!now) return;
  const at = CARRY.at;
  CARRY.sent = Date.now();
  try { await invoke('queue_box_write', { queue: JSON.stringify({ ...now, t: at }) }); } catch { return; } // (with the next change, or when Plexora is come back to)
  if (CARRY.at === at) { CARRY.unsent = false; carrySave(); }
}
// What's kept, when this version can read it.
async function carryRead() {
  const s = await invoke('queue_box_read');
  let o = null;
  try { o = JSON.parse(s || 'null'); } catch { /* unreadable: as if there's none */ }
  if (!o || typeof o !== 'object' || o.v !== 1 || typeof o.id !== 'string' || !(o.t > 0)) return null;
  if (!o.over && !(Array.isArray(o.q) && o.q[o.i])) return null;
  CARRY.seen = Math.max(CARRY.seen, o.id === CARRY.id ? 0 : o.t);
  return o;
}
const carryBusy = () => !!(CAST.on || carryRests() || (!P.idle && curTrack() && !P.audio.paused));
// At start, and when Plexora is come back to: whether another device played something since this one did.
async function carryLook() {
  if (!CARRY.on || CARRY.busy || !S.settings?.plex?.section_key || Date.now() - CARRY.looked < 20000) return;
  CARRY.looked = Date.now();
  let o;
  try { o = await carryRead(); } catch { return; }
  const now = Date.now() / 1000;
  if (!o || o.id === CARRY.id || o.t <= CARRY.at) {
    carryHide();
    if (CARRY.unsent) carrySend(); // (played while Plex couldn't be told)
    return;
  }
  if (o.over || now - o.t > CARRY_OLD || o.t <= CARRY.no || now < CARRY.until) { carryHide(); return; }
  if (carryBusy()) return;
  let t;
  try { [t] = await invoke('plex_tracks', { keys: [String(o.q[o.i])] }) || []; } catch { return; }
  if (t && CARRY.on && !carryBusy()) carryShow(o, t);
}
const carryFrom = (o) => o.name || `your ${o.by === 'computer' ? 'other computer' : o.by === 'tablet' ? 'tablet' : 'phone'}`;
function carryHide() {
  CARRY.offer = null;
  $('#carry')?.remove();
}
function carryShow(o, t) {
  CARRY.offer = o;
  const left = o.q.length - o.i - 1;
  const playing = o.on && Date.now() / 1000 - o.t < 90;
  // (one that's there only changes its words: the click that brings the window back may be on its button)
  let el = $('#carry');
  if (!el) {
    el = document.createElement('div');
    el.id = 'carry';
    el.setAttribute('role', 'status');
    el.innerHTML = `<div class="art"></div><div class="what"><div class="of"></div>
      <div class="ctl"><button class="btn sm primary" id="carryYes">${ic('play')}Carry on</button><button class="btn sm ghost" id="carryNo">Not now</button></div></div>`;
    $('#toasts').prepend(el);
    $('#carryYes', el).onclick = (e) => { e.currentTarget.disabled = true; carryTake(CARRY.offer); };
    $('#carryNo', el).onclick = () => { CARRY.no = CARRY.offer.t; CARRY.until = Math.floor(Date.now() / 1000) + 3600; carrySave(); carryHide(); };
  }
  $('.art', el).style.backgroundImage = t.art_url ? `url("${t.art_url.replace(/["\\]/g, '')}")` : '';
  $('.of', el).innerHTML = `<span class="muted small">${playing ? `Playing on ${esc(carryFrom(o))}. Carry on here?` : `Carry on from ${esc(carryFrom(o))}?`}</span><b class="ellipsis">${esc(t.title)}</b>
    <span class="muted small ellipsis">${esc(t.artist)}</span><span class="dim small">At ${fmtDur(Math.floor((o.p || 0) / 1000))}${left > 0 ? `, then ${plural(left, 'more song')}` : ''}</span>`;
}
// The songs by key, those still in Plex.
async function carrySongs(keys) {
  const all = [...new Set(keys.map(String))];
  const found = new Map();
  let failed = null;
  for (let i = 0; i < all.length; i += 100) {
    // (Plex answers with an error when none of them are there)
    try { for (const t of await invoke('plex_tracks', { keys: all.slice(i, i + 100) }) || []) found.set(t.key, t); } catch (e) { failed = e; }
  }
  if (!found.size && failed) throw failed;
  return found;
}
async function carryTake(o) {
  CARRY.busy = true;
  try {
    // It may have played on since it was offered.
    const now = await carryRead().catch(() => null);
    if (now && now.id === o.id && !now.over) o = now;
    const found = await carrySongs(o.q);
    const songs = o.q.map((k) => (found.has(String(k)) ? { ...found.get(String(k)) } : null));
    let on = o.i;
    while (on < songs.length && !songs[on]) on++;
    if (on >= songs.length) { toast('Those songs aren\'t in your Plex library any more.', 'warn'); carryHide(); return; }
    const was = { queue: P.queue, idx: P.idx, back: P.back, fwd: P.fwd, order: P.order, shuffle: P.shuffle, repeat: P.repeat, from: P.from, remote: P.remote, time: P.idle ? SAVED.time : P.audio.currentTime || 0 };
    const cur = songs[on];
    const shuffled = Array.isArray(o.u) && o.u.length === songs.length && new Set(o.u).size === songs.length && o.u.every((i) => i in songs);
    P.queue = (shuffled ? o.u.map((i) => songs[i]) : songs).filter(Boolean);
    P.idx = P.queue.indexOf(cur);
    P.shuffle = shuffled;
    P.repeat = ['off', 'all', 'one'].includes(o.r) ? o.r : 'off';
    P.back = songs.slice(0, on).filter(Boolean).slice(-HISTORY_MAX);
    P.fwd = [];
    P.order = shuffled ? songs.slice(on + 1).filter(Boolean) : [];
    P.remote = null;
    P.from = o.f ? `pl:${o.f}` : '';
    carryHide();
    loadTrack(true, on === o.i ? Math.max(0, (o.p || 0) / 1000) : 0);
    const mine = P.queue;
    toast(`Carrying on from ${carryFrom(o)}.`, 'ok', 8000, was.queue.length ? { label: 'Undo', run: () => {
      if (P.queue !== mine || CAST.on) return; // (something else was picked since)
      const { time, ...had } = was;
      Object.assign(P, had, { idle: true });
      SAVED.time = time;
      loadTrack(false, time);
    } } : null);
  } catch (e) {
    toast(`Couldn't carry on from ${carryFrom(o)}. ${String(e?.message || e).replace(/^Error: /, '')}`, 'error', 9000);
    const b = $('#carryYes');
    if (b) b.disabled = false;
  } finally { CARRY.busy = false; }
}
// Settings: on or off, on this device.
function carrySet(on) {
  CARRY.on = on;
  CARRY.sig = '';
  CARRY.looked = 0;
  clearTimeout(CARRY.timer);
  CARRY.timer = 0;
  carrySave();
  if (on) { carryNote(); carryLook(); return; }
  carryHide();
  // (what's kept goes too when it's from here)
  carryRead().then((o) => { if (o?.id === CARRY.id && !CARRY.on) return invoke('queue_box_end'); }).catch(() => {});
}
document.addEventListener('visibilitychange', () => { if (!document.hidden) carryLook(); });
window.addEventListener('focus', () => carryLook());

// The page's sections (secHtml): [id, icon, name, what's in it, Windows only].
const ST_SECTIONS = [
  ['@customize', 'palette', 'Customize', 'Colours, the player\'s buttons, Home, the menu and more'],
  ['playback', 'speaker', 'Playback', IS_ANDROID ? 'Fades, volume levelling and the equalizer' : 'Fades, volume levelling, the equalizer and the output'],
  ['songs', 'heart', 'Ratings and lyrics', 'Stars or Like, and looking up lyrics online'],
  ['remote', 'cast', 'Remote control', 'Let Plexamp on your other devices control this one'],
  ['spotify', 'share', 'Spotify', 'For copying Plex playlists to your Spotify'],
  ['library', 'folder', 'Library folder and imports', 'Where your music lives, file names and new albums', true],
  ['devices', 'device', 'Devices and conversion', 'What each kind of player can play, and ffmpeg', true],
  ['backup', 'sync', 'Sync and backup', 'The same setup on all your devices, and everything in one file'],
  ['updates', 'download', 'Updates', 'This version, what\'s new, and new versions'],
  ['diagnostics', 'pulse', 'Diagnostics and storage', 'For when something goes wrong, and stored pictures'],
];
/* Most settings apply as they're changed. These (text, mostly) wait for Save settings: what's been
   changed is kept in ST.draft (id -> value) while you go from section to section, and one Save does
   them all. */
const ST = { draft: {} };
const ST_FIELDS = {
  stLib: (x, v) => { x.library_path = v.trim(); },
  stPattern: (x, v) => { x.organize_pattern = v.trim() || x.organize_pattern; },
  stImport: (x, v) => { x.import_path = v.trim(); },
  stMode: (x, v) => { x.import_mode = v; },
  stAuto: (x, v) => { x.auto_import = v; },
  stPlexScan: (x, v) => { x.scan_plex_after_import = v; },
  stFolderArt: (x, v) => { x.folder_art_on_import = v; },
  stArtSize: (x, v) => { x.folder_art_size = Math.max(100, Math.min(1500, parseInt(v, 10) || 500)); },
  stFf: (x, v) => { x.ffmpeg_path = v.trim(); },
  stThreads: (x, v) => { x.convert_threads = Math.max(0, parseInt(v, 10) || 0); },
  stMb: (x, v) => { x.mb_contact = v.trim(); },
  stSpId: (x, v) => { x.spotify = { ...(x.spotify || {}), client_id: v.trim() }; },
  stDevName: (x, v) => { x.plex = { ...(x.plex || {}), device_name: v.trim().slice(0, 40) }; },
};
const ST_SAVED = ['spotify', 'library', 'devices', 'remote']; // the sections with any of them
const stDirty = () => Object.keys(ST.draft).length > 0;
// A field changed (or put back as it was: the page's own markup has the saved value).
function stNote(el) {
  if (!ST_FIELDS[el?.id]) return;
  const tick = el.type === 'checkbox';
  const was = tick ? el.defaultChecked : el.tagName === 'SELECT' ? [...el.options].find((o) => o.defaultSelected)?.value : el.defaultValue;
  const now = tick ? el.checked : el.value;
  if (now === was) delete ST.draft[el.id]; else ST.draft[el.id] = now;
  const b = $('#stSave');
  if (b) b.disabled = !stDirty();
}
async function stSave() {
  const draft = ST.draft;
  if (!Object.keys(draft).length) return;
  try { await saveSettings((x) => { for (const [id, v] of Object.entries(draft)) ST_FIELDS[id](x, v); }); } catch { ST.draft = draft; return; }
  ST.draft = {};
  toast('Settings saved.', 'ok');
  // A library folder set or cleared switches the Library pages between it and Plex.
  const before = S.source;
  await loadAlbums();
  if (S.source !== before) renderNav();
  if (!curTrack()) renderDock();
  if (routeHead(S.route) === 'settings') go(S.route, false);
}
// Leaving Settings (go) with changes that weren't saved: they're dropped, with a way to keep them.
function stLeave() {
  if (!stDirty()) return;
  const draft = ST.draft;
  ST.draft = {};
  toast('Your changes in Settings weren\'t saved.', 'warn', 10000, { label: 'Save them', run: () => { ST.draft = draft; stSave(); } });
}
// What's needed to look into a problem, to the clipboard (from here, or from an error: toast).
async function copyDiagnostics() {
  let text;
  try { text = await invoke('diagnostics'); } catch (e) { toast(`Couldn't read the diagnostics. ${e}`, 'warn', 9000); return; }
  if (await copyText(text)) { toast('Diagnostics copied. Paste them into a message.', 'ok'); return; }
  // No clipboard here: show them to select and copy by hand.
  const m = modal('Diagnostics', `<p class="desc">Select all of it and copy.</p><textarea readonly style="width:100%;height:50vh;font:12px/1.4 ui-monospace,Consolas,monospace">${esc(text)}</textarea>`, '', true);
  $('textarea', m).select();
}

async function viewSettings() {
  const route = S.route;
  const at = ST_SECTIONS.find(([id]) => route === `settings:${id}`);
  const cur = secNow('settings', ST_SECTIONS);
  // Save shows in the sections it's for, and in the others while something waits for it.
  const save = ST_SAVED.includes(cur) || stDirty();
  topbar({ icon: at ? at[1] : 'settings', parent: at ? 'Settings' : '', title: at ? at[2] : 'Settings',
    actions: save ? `<button class="btn primary" id="stSave" ${stDirty() ? '' : 'disabled'}>Save settings</button>` : '' });
  $('#topbar').classList.toggle('tb-back', !!at);
  if (save) $('#stSave').onclick = stSave;
  S.settings = await call('get_settings');
  const s = S.settings;
  const ff = cur === 'devices' ? await invoke('ffmpeg_status').catch(() => ({ found: false })) : {};
  const info = ['updates', 'diagnostics'].includes(cur) ? await invoke('app_info').catch(() => ({})) : {};
  if (S.route !== route) return; // gone on to another page meanwhile
  // cls 'desktop-only': settings for the files themselves, hidden on Android (still saved as they are).
  const grp = (title, desc, rows, cls = '') => `<div class="group ${cls}"><h3>${title}</h3><p class="desc">${desc}</p><div class="panel">${rows}</div></div>`;
  const sections = {
    playback: () => `
    ${grp('Streaming quality', 'What Plex sends for songs that aren\'t downloaded. Changes apply from the next song.', `
      ${(IS_ANDROID ? [['stQWifi', 'On Wi-Fi', PLAYBACK.qWifi], ['stQMobile', 'On mobile data', PLAYBACK.qMobile]] : [['stQWifi', 'Quality', PLAYBACK.qWifi]]).map(([id, name, now]) => `<div class="prow"><label for="${id}">${name}</label><div class="ctl"><select id="${id}">${STREAM_Q.map(([k, l]) => `<option value="${k}" data-hint="About ${{ 0: '30 MB a song when lossless', 320: '10 MB a song', 192: '6 MB a song', 128: '4 MB a song' }[k]}" ${k === (+now || 0) ? 'selected' : ''}>${l}</option>`).join('')}</select></div></div>`).join('')}
      <div class="prow"><span class="k"></span><div class="hint" style="margin:0">A lossless original is about 30 MB a song. For MP3, your Plex server makes a smaller copy as you listen; songs that are already that small are sent as they are. ${IS_ANDROID ? 'A hotspot counts as mobile data when Android knows it is one. ' : ''}Downloads and playing on another player aren't changed.</div></div>`)}
    ${grp('Playback', 'How songs follow each other and how loud they play. Changes apply straight away.', `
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
      <div class="prow desktop-only"><label for="stOut">Output</label><div><div class="ctl"><select id="stOut"><option value="">System default</option></select></div>
        <div class="hint">Pick a Voicemeeter input to give music its own fader without changing your Windows default: with Banana or Potato, "Voicemeeter AUX Input" keeps music on its own strip. For hi-res, set Voicemeeter's Preferred Main SampleRate (Menu > System Settings) to 96 or 192 kHz and give the input the same rate in Windows Sound settings; music is converted to the output's rate.<br>Surround music (5.1, 7.1) plays on its own speakers when the output is set up for them (Windows Sound settings > the output > Speaker setup); on a stereo output it's folded down to two speakers.</div></div></div>`)}
    ${IS_ANDROID ? '' : grp('Closing the window', 'What the X in the corner does. Changes apply straight away.', `
      <div class="prow"><span class="k">Keep playing</span><div><label class="check"><input type="checkbox" id="stTray" ${s.close_to_tray ? 'checked' : ''}> Keep Plexora running by the clock when I close it</label>
        <div class="hint">The music goes on, and an icon by the clock has Play, Next and Previous. Click it to open Plexora again, or right-click it and choose Quit to close Plexora for good. Windows may keep the icon behind the small arrow there: drag it out to always see it.</div></div></div>`)}`,
    songs: () => `
    ${grp('Ratings and lyrics', 'Changes apply straight away.', `
      <div class="prow"><label for="stRatings">Song ratings</label><div><div class="ctl"><select id="stRatings">
          <option value="stars" ${starsOn() ? 'selected' : ''}>Stars</option>
          <option value="like" ${starsOn() ? '' : 'selected'}>Like button</option></select></div>
        <div class="hint">Stars show each song's Plex rating, half stars too, in the player, the full-screen view and its queue, playlists and the Tracks list (which can be sorted by it). Click a star to rate a song, the left half for half a star, or click its rating again to clear it. Ratings are kept in Plex, so Plexamp shows the same ones. Like sets 5 stars.</div></div></div>
      <div class="prow"><span class="k">Lyrics</span><div><label class="check"><input type="checkbox" id="stLyrOnline" ${s.lyrics_online !== false ? 'checked' : ''}> Look up lyrics online when Plex has none</label>
        <div class="hint">The Lyrics button in the full-screen player shows the words of the song playing, lit line by line when they're synced. They come from Plex first: .lrc or .txt lyrics files beside your songs, or LyricFind with Plex Pass.${IS_ANDROID ? '' : ' Lyrics saved in a song\'s tags are used too.'} Otherwise Plexora looks on LRCLIB (lrclib.net), a free lyrics library, which is sent the song's title, artist, album and length.</div></div></div>`)}`,
    remote: () => `
    ${grp('Remote control', 'Music on this device, chosen and controlled from another one.', `
      <div class="prow"><label for="stDevName">Name</label><div><div class="ctl"><input type="text" id="stDevName" maxlength="40" value="${esc(s.plex?.device_name || '')}" placeholder="Plexora" spellcheck="false" autocomplete="off"></div>
        <div class="hint">What this ${IS_ANDROID ? 'phone' : 'computer'} is called in Plexamp's cast list, in Plex's Now Playing, and in the cast list of Plexora on your other devices. Give each device its own, such as "Fold" and "Desktop". Plexamp has the new name within a minute: close its cast list and open it again.</div></div></div>
      <div class="prow"><span class="k">Remote control</span><div><div class="ctl" id="stRemote"><span class="muted">Checking…</span></div>
        <div class="hint">${IS_ANDROID ? 'Shows this phone in the cast list of Plexamp (and the Plex apps) on your other devices, so they can choose what it plays and control it. Set it up once: Plex asks you to approve this phone as a player on your account. Both need to be on the same Wi-Fi.' : 'Shows Plexora in the cast list of Plexamp (and the Plex apps) on your phone, tablet or another computer, so they can choose what it plays and control it. Set it up once: Plex asks you to approve this computer as a player on your account. If Windows then asks whether Plexora may use the network, allow it on private networks, or your phone can\'t reach it.'}</div></div></div>`)}`,
    spotify: () => `
    ${grp('Spotify', 'Copy Plex playlists to your Spotify with the Export button on a playlist. Uses a free Spotify developer app of your own, which needs Spotify Premium.', `
      <div class="prow"><span class="k">Account</span><div><div class="ctl" id="stSpStatus"><span class="muted">Checking…</span></div></div></div>
      <div class="prow"><label for="stSpId">App Client ID</label><div><div class="ctl"><input type="text" id="stSpId" value="${esc(s.spotify?.client_id || '')}" spellcheck="false"></div><div class="hint" id="stSpHint">From your app at developer.spotify.com.</div></div></div>`)}`,
    library: () => `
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
    ${grp('MusicBrainz', 'Where tags and covers are looked up.', `
      <div class="prow"><label for="stMb">MusicBrainz contact</label><div><div class="ctl"><input type="text" id="stMb" value="${esc(s.mb_contact)}" placeholder="Optional email or website"></div><div class="hint">MusicBrainz asks apps to include a contact with their requests.</div></div></div>`)}`,
    devices: () => `
    ${grp('Conversion', 'Used when a player can\'t play a file, such as FLAC on an MP3-only player.', `
      <div class="prow"><span class="k">ffmpeg</span><div>${ff.found ? `<span class="pill ok">Found</span> <span class="muted small">${esc(ff.version)}</span><div class="path">${esc(ff.path)}</div>` : '<span class="pill bad">Not found</span><div class="hint">Install it with winget install Gyan.FFmpeg, then reopen this page.</div>'}</div></div>
      <div class="prow"><label for="stFf">ffmpeg location</label><div class="ctl"><input type="text" id="stFf" value="${esc(s.ffmpeg_path)}" placeholder="Found automatically"><button class="btn" id="stFfBrowse">Browse</button></div></div>
      <div class="prow"><label for="stThreads">Conversions at once</label><div class="ctl"><input type="number" class="narrow" id="stThreads" value="${s.convert_threads}" min="0" max="32" style="width:90px"><span class="muted">0 picks automatically (CPU cores minus one)</span></div></div>`, 'desktop-only')}
    <div class="group desktop-only"><h3>Device profiles</h3><p class="desc">What each kind of player can play and how files are laid out on it. Duplicate one to make your own.</p>
      <div class="panel pad"><table><thead><tr><th>Profile</th><th>Plays</th><th>Converts to</th><th></th></tr></thead><tbody>${S.profiles.map((p, i) => `
        <tr><td><b>${esc(p.name)}</b>${p.builtin ? '' : ' <span class="pill blue">Custom</span>'}</td><td class="small muted">${esc(p.formats.join(', ').toUpperCase())}</td><td class="small">${esc(p.target.toUpperCase())} ${esc(p.quality)}</td>
        <td style="text-align:right;white-space:nowrap"><button class="btn sm ghost" data-dup="${i}">Duplicate</button>${p.builtin ? '' : ` <button class="btn sm" data-edit="${i}">Edit</button> <button class="btn sm ghost danger" data-del="${i}">Delete</button>`}</td></tr>`).join('')}</tbody></table></div></div>`,
    backup: () => `
    ${grp('Same on all your devices', 'Between your phone and your computer, through your own Plex.', `
      <div class="prow"><span class="k">Your setup</span><div><div class="ctl"><button class="btn" id="stSetup"></button></div>
        <div class="hint">Pins, favourites, colours, mixed playlists and lyrics timing: change one on a device and it changes on the others. The layout, Home, the player's buttons and the sound stay as they are on each. <span id="stSetupNow"></span></div></div></div>
      <div class="prow"><span class="k">Your queue</span><div><label class="check"><input type="checkbox" id="stCarry" ${CARRY.on ? 'checked' : ''}> Carry on from my other devices</label>
        <div class="hint">Stop on your phone, open Plexora here, and it offers the same queue at the same spot. For that, what you played last is kept in your own Plex, in a playlist named "Plexora Queue". Plexora hides it, but other Plex apps show it.</div></div></div>
      <div class="prow"><span class="k">Your Wishlist</span><div><div class="ctl"><button class="btn" id="stWish">Open the Wishlist</button></div>
        <div class="hint">It's shared with the button at the top of its page.</div></div></div>`)}
    ${grp('Back up and restore', 'One file to keep, or to set up another device the same way. It works between Android and Windows.', `
      <div class="prow"><span class="k">Back up</span><div><div class="ctl"><button class="btn primary" id="stBkSave">${ic('download')}Save a backup</button></div>
        <div class="hint">Colours, layout, saved looks, Home, the menu, pins, favourites, player settings, the equalizer, your Wishlist and your own pictures. Your Plex and Spotify sign-ins, downloads and queue aren't in it.</div></div></div>
      <div class="prow"><span class="k">Restore</span><div><div class="ctl"><button class="btn" id="stBkOpen">${ic('folder')}Open a backup</button></div>
        <div class="hint">You see what's in it before anything changes.</div></div></div>`)}`,
    updates: () => `
    ${grp('Updates', 'New versions of Plexora, from its releases page on GitHub.', `
      <div class="prow"><span class="k">This version</span><div><div class="ctl"><span>${esc(info.version || '')}</span><button class="btn sm" id="stUpd">Check for updates</button><button class="btn sm ghost" id="stNotes">What's new</button></div><div class="hint" id="stUpdHint"></div></div></div>
      <div class="prow"><span class="k">Automatically</span><div><label class="check"><input type="checkbox" id="stUpdAuto" ${UPD.auto ? 'checked' : ''}> Tell me when a new version is out</label>
        <div class="hint">Plexora asks GitHub once a day for the newest version. Nothing about you or your music is sent.</div></div></div>`)}`,
    diagnostics: () => `
    ${grp('Diagnostics', 'When something goes wrong.', `
      <div class="prow"><span class="k">Diagnostics</span><div><div class="ctl"><button class="btn" id="stDiag">Copy diagnostics</button></div>
        <div class="hint">Copies what's needed to look into a problem: this version, how Plexora is set up (yes or no answers, no addresses or sign-ins) and its recent errors. Paste it into a message.</div></div></div>`)}
    ${grp('Storage', 'Small copies of covers, kept so pages open quickly. They\'re made again as they\'re needed.', `
      <div class="prow"><span class="k">Thumbnail cache</span><div><div class="ctl"><button class="btn" id="stCache">Clear thumbnail cache</button></div><div class="path" style="margin-top:6px">${esc(info.data_dir || '')}</div></div></div>`)}
    ${IS_ANDROID ? '<div class="group"><h3>On your phone</h3><p class="desc">Plexora for Android plays and manages the music on your Plex server: albums, artists, songs, playlists, ratings and Spotify copies. Library folders, imports, cleanup and syncing to players work on files, so they\'re in Plexora on Windows.</p></div>' : ''}`,
  };
  // What works each section's controls.
  const wire = {
    playback: () => {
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
      for (const [id, k] of [['stQWifi', 'qWifi'], ['stQMobile', 'qMobile']]) {
        const el = $(`#${id}`);
        if (el) el.onchange = () => { PLAYBACK[k] = +el.value; applyPlayback(true); planNext(); };
      }
      $('#stEq').onclick = () => go('eq');
      if ($('#stTray')) {
        $('#stTray').onchange = async (e) => {
          try { await saveSettings((x) => { x.close_to_tray = e.target.checked; }); miniTell(true); } catch { e.target.checked = !e.target.checked; }
        };
      }
      $('#stFade').oninput = showTrans;
      $('#stFade').onchange = () => { PLAYBACK.secs = +$('#stFade').value; applyPlayback(true); };
    },
    songs: () => {
      $('#stRatings').onchange = () => {
        PLAYBACK.ratings = $('#stRatings').value;
        try { localStorage.setItem('mh-playback', JSON.stringify(PLAYBACK)); } catch { /* ignore */ }
        applyRatings();
      };
      $('#stLyrOnline').onchange = async (e) => {
        try {
          await saveSettings((x) => { x.lyrics_online = e.target.checked; });
          // Songs found to have none may have some now (or the reverse): look again.
          LYR.cache.clear();
          LYR.errors.clear();
        } catch { e.target.checked = !e.target.checked; }
      };
    },
    remote: () => {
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
        const note = r.error ? r.error : `Shows up as "${(S.settings?.plex?.device_name || '').trim() || 'Plexora'}"${r.address ? ` · ${r.address}` : ''}`;
        box.innerHTML = `<span class="pill ${r.error ? 'bad' : 'ok'}">${r.error ? 'Problem' : 'On'}</span><span class="muted small">${esc(note)}</span><button class="btn sm ghost" id="stRemoteOff">Turn off</button>`;
        $('#stRemoteOff').onclick = async () => {
          try { await call('remote_unlink'); toast(`${(S.settings?.plex?.device_name || '').trim() || 'Plexora'} no longer shows up in Plexamp.`, 'ok'); } catch { /* shown */ }
          showRemote();
        };
      };
      showRemote();
    },
    spotify: () => {
      invoke('spotify_status').then((sp) => {
        const box = $('#stSpStatus');
        if (!box) return;
        $('#stSpHint').textContent = `From your app at developer.spotify.com. The app's Redirect URI must be ${sp.redirect_uri}`;
        box.innerHTML = sp.connected
          ? `<span class="pill ok">Connected</span>${sp.user ? ` <span class="muted">as ${esc(sp.user)}</span>` : ''}<button class="btn sm ghost" id="stSpOut">Disconnect</button>`
          : `<span class="pill">Not connected</span><button class="btn sm" id="stSpIn">Connect…</button>`;
        const out = $('#stSpOut');
        if (out) out.onclick = async () => { try { await call('spotify_disconnect'); go(S.route, false); } catch { /* shown */ } };
        const conn = $('#stSpIn');
        if (conn) conn.onclick = () => spotifySetup(() => go(S.route, false));
      }).catch(() => {});
    },
    library: () => {
      const ex = () => ($('#stPatternEx').textContent = patternExample($('#stPattern').value));
      ex();
      $('#stPattern').oninput = ex;
      $$('[data-browse]').forEach((b) => (b.onclick = async () => { const p = await pickFolder('Choose a folder'); const el = $(`#${b.dataset.browse}`); if (p && el) { el.value = p; stNote(el); } }));
    },
    devices: () => {
      $('#stFfBrowse').onclick = async () => { const p = await call('pick_file', { title: 'Find ffmpeg.exe', kind: 'exe' }); const el = $('#stFf'); if (p && el) { el.value = p; stNote(el); } };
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
        go(S.route, false);
      }));
    },
    backup: () => {
      setupDraw();
      $('#stSetup').onclick = setupTap;
      $('#stCarry').onchange = (e) => carrySet(e.currentTarget.checked);
      $('#stWish').onclick = () => go('wishlist');
      $('#stBkSave').onclick = async (e) => { const b = e.currentTarget; b.disabled = true; await backupSave(); b.disabled = false; };
      $('#stBkOpen').onclick = backupOpen;
    },
    updates: () => {
      $('#stNotes').onclick = async () => {
        let notes;
        try { notes = await call('update_notes', {}); } catch { return; }
        showNotes(info.version || '', notes);
      };
      $('#stUpdAuto').onchange = (e) => { UPD.auto = e.target.checked; updSave(); };
      $('#stUpd').onclick = async () => {
        const hint = $('#stUpdHint');
        hint.textContent = 'Checking…';
        let u;
        try { u = await invoke('update_check'); } catch (e) { hint.textContent = String(e); return; }
        UPD.last = Date.now();
        updSave();
        if (!u.newer) { hint.textContent = 'This is the newest version.'; return; }
        hint.innerHTML = `<b>${esc(u.latest)}</b> is out.${u.notes ? ` ${esc(u.notes)}` : ''} <button class="btn sm primary" id="stUpdGet">${updLabel(u)}</button>${u.installs ? ' Plexora closes for a moment, and your settings are kept.' : ''}`;
        $('#stUpdGet').onclick = () => updGet(u);
      };
    },
    diagnostics: () => {
      $('#stDiag').onclick = copyDiagnostics;
      $('#stCache').onclick = async () => { const n = await call('clear_cache'); S.art.clear(); toast(`Cleared ${fmtBytes(n)}.`, 'ok'); };
    },
  };
  const v = view();
  v.innerHTML = secHtml('Settings', ST_SECTIONS, cur, cur ? sections[cur]() : '');
  v.onclick = (e) => { const to = e.target.closest('[data-sec]'); if (to) secOpen('settings', to.dataset.sec); };
  // Changes that wait for Save: back in their fields, and noted as they're made.
  for (const [id, val] of Object.entries(ST.draft)) { const el = $(`#${id}`); if (el) { if (el.type === 'checkbox') el.checked = val; else el.value = val; } }
  v.oninput = v.onchange = (e) => stNote(e.target);
  wire[cur]?.();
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
    go(S.route, false);
  };
}

