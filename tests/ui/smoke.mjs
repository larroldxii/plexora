// Page check: loads Plexora's real page (ui/) in Edge with a stand-in for the Rust side, as on
// Windows (in a small window and in a wide one) and as on an Android phone, opens each page that needs no particular album or playlist,
// and fails on any error. Also checks that every command the page calls exists in the app.
//
//   cd tests/ui; npm install; node smoke.mjs        (or: npm test)

import { chromium } from 'playwright-core';
import { readFileSync, existsSync } from 'node:fs';
import { join, extname, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const ui = join(root, 'ui');
const ORIGIN = 'http://plexora.test';
const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.woff2': 'font/woff2', '.json': 'application/json' };

// ---------- 1. every command the page calls is one the app has ----------
const lib = readFileSync(join(root, 'app', 'src', 'lib.rs'), 'utf8');
const handlerList = lib.slice(lib.indexOf('generate_handler!['), lib.indexOf('])', lib.indexOf('generate_handler![')));
const COMMANDS = new Set(handlerList.match(/[a-z_][a-z0-9_]*/g).filter((w) => w !== 'generate_handler'));
const problems = [];
const jsFiles = ['index.html', 'mini.html'].flatMap((f) => readFileSync(join(ui, f), 'utf8').match(/js\/[\w-]+\.js/g));
for (const f of jsFiles) {
  const src = readFileSync(join(ui, f), 'utf8');
  for (const m of src.matchAll(/\b(?:invoke|call)\(\s*'([a-z_0-9]+)'/g)) {
    if (!COMMANDS.has(m[1])) problems.push(`${f}: calls '${m[1]}', which the app doesn't have`);
  }
}

// ---------- 2. the page itself ----------
// What the stand-in answers; anything else gets null (as an app with nothing set up yet).
const ANSWERS = {
  get_settings: { plex: {}, spotify: {}, devices: {}, folder_targets: [], custom_profiles: [], organize_pattern: '{albumartist}/{album}/{track:02} - {title}' },
  app_info: { version: '0.0.0-test', data_dir: 'C:\\test', platform: 'windows' },
  profiles: [], list_devices: [], library_albums: [], library_tracks: [], library_source: 'plex',
  offline_state: { files: {}, playlists: [], size: 0, busy: '' }, plex_playlists: [], player_outputs: [],
  ffmpeg_status: { found: false }, plex_status: { signed_in: false }, remote_status: { linked: false }, spotify_status: { connected: false },
  plex_recent_albums: [], plex_history: [], plex_sessions: [], plex_friends: [], together_invites: [], cast_players: [],
  library_album: { album: { id: 'Artist/Album', artist: 'Artist', album: 'Album' }, art_file: '', tracks: [1, 2].map((n) => ({ path: `C:\\Music\\Artist\\Album\\0${n}.flac`, file: `0${n}.flac`, title: `Song ${n}`, artist: 'Artist', album: 'Album', track: n, disc: 1, duration: 200, codec: 'flac', sample_rate: 44100, bit_depth: 16 })) },
  update_notes: 'Sample notes:\n- one\n- two',
  diagnostics:'Plexora 0.0.0-test\nRecent log (newest last):\n(nothing logged)',
  update_check: { current: '0.0.0-test', latest: '0.0.0-test', newer: false, notes: '', page_url: '', download_url: '' },
};
const stub = `
  window.__errs = [];
  window.addEventListener('unhandledrejection', (e) => window.__errs.push('Unhandled promise rejection: ' + (e.reason && (e.reason.stack || e.reason.message) || e.reason)));
  window.__cmds = new Set();
  const answers = ${JSON.stringify(ANSWERS)};
  window.__TAURI__ = {
    core: { invoke: (cmd) => { window.__cmds.add(cmd); return Promise.resolve(cmd in answers ? structuredClone(answers[cmd]) : null); } },
    event: { listen: (name, fn) => { (window.__on ||= {})[name] = fn; return Promise.resolve(() => {}); } },
  };`;

// Pages that open without an album, artist, playlist or device to show.
const ROUTES = ['home', 'albums', 'artists', 'tracks', 'playlists', 'search', 'plex', 'settings',
  ...['playback', 'songs', 'remote', 'spotify', 'backup', 'updates', 'diagnostics'].map((x) => `settings:${x}`), 'customize',
  ...['colours', 'looks', 'popups', 'layout', 'navigation', 'mini', 'player', 'buttons', 'banner', 'home', 'library', 'pages'].map((x) => `customize:${x}`), 'friends', 'wishlist', 'duplicates', 'stats', 'recap', 'eq', ...['recent', 'most', 'rated'].map((x) => `browse:${x}`)];
const DESKTOP_ONLY = ['library', 'import', 'cleanup', 'settings:library', 'settings:devices'];

const browser = await chromium.launch({ channel: 'msedge', headless: true });
// A drive that never answers doesn't keep the page empty; found in the end, its player is added.
{
  const page = await browser.newPage({ viewport: { width: 1120, height: 800 } });
  await page.route(`${ORIGIN}/**`, (route) => {
    const path = new URL(route.request().url()).pathname;
    const file = join(ui, path === '/' ? 'index.html' : path);
    if (!existsSync(file)) return route.fulfill({ status: 404, body: 'not found' });
    route.fulfill({ status: 200, contentType: TYPES[extname(file)] || 'application/octet-stream', body: readFileSync(file) });
  });
  await page.addInitScript(stub);
  await page.addInitScript(() => {
    const { core } = window.__TAURI__;
    const was = core.invoke;
    core.invoke = (cmd, args) => (cmd === 'list_devices' ? new Promise((r) => { window.__drives = r; }) : was(cmd, args));
  });
  await page.goto(`${ORIGIN}/`);
  const drawn = await page.waitForFunction(() => document.querySelector('#nav')?.children.length > 0 && document.querySelector('#view')?.children.length > 0, null, { timeout: 8000 }).catch(() => null);
  if (!drawn) problems.push('A drive that does not answer keeps the page empty');
  else {
    await page.evaluate(() => window.__drives([{ key: 'vol-1', root: 'X:\\', label: 'LATE', name: 'Late player', guess: 'generic', profile_id: 'generic', note: '', removable: true, folder_target: false, connected: true, free: 1, total: 2, configured: false, config: {} }]));
    await page.waitForFunction(() => document.querySelector('#nav').textContent.includes('Late player'), null, { timeout: 5000 }).catch(() => problems.push('A player found late is not added to the menu'));
  }
  await page.close();
}
// Plex slow or away at the start: the page opens with the albums and playlists from last time, says so, and
// has Plex's own once it answers.
{
  const page = await browser.newPage({ viewport: { width: 1120, height: 800 } });
  const errs = [];
  page.on('pageerror', (e) => errs.push(e.stack || e.message));
  await page.route(`${ORIGIN}/**`, (route) => {
    const path = new URL(route.request().url()).pathname;
    const file = join(ui, path === '/' ? 'index.html' : path);
    if (!existsSync(file)) return route.fulfill({ status: 404, body: 'not found' });
    route.fulfill({ status: 200, contentType: TYPES[extname(file)] || 'application/octet-stream', body: readFileSync(file) });
  });
  await page.addInitScript(stub);
  await page.addInitScript(() => {
    const { core } = window.__TAURI__;
    const was = core.invoke;
    const list = (title) => [{ key: '7', title, count: 3, duration: 600, smart: false, art_url: '', summary: '', updated: 0 }];
    window.__plex = { kept: list('From last time') };
    window.__list = list;
    core.invoke = (cmd, args) => {
      if (cmd === 'get_settings') return was(cmd, args).then((s) => ({ ...s, plex: { server_url: 'http://x', server_id: 'one', token: 't', section_key: '1' } }));
      if (cmd === 'plex_playlists_kept') return Promise.resolve(window.__plex.kept);
      if (cmd === 'plex_playlists') return new Promise((ok, no) => { Object.assign(window.__plex, { ok, no }); });
      if (cmd === 'library_albums') return new Promise((r) => { window.__plex.albums = r; });
      if (cmd === 'plex_playlist_tracks') return Promise.reject("Can't reach Plex at http://x");
      return was(cmd, args);
    };
  });
  const has = (what, sel, text) => page.waitForFunction(([s, t]) => document.querySelector(s)?.textContent.includes(t), [sel, text], { timeout: 6000 }).catch(() => problems.push(`Plex away: ${what}`));
  const t0 = Date.now();
  await page.goto(`${ORIGIN}/`);
  await has('the page stays empty', '#nav', 'From last time');
  await has('it does not say that it waits for the albums', '#view', 'Waiting for Plex');
  if (Date.now() - t0 > 4000) problems.push('Plex away: the page takes long to open');
  await has('it does not say that Plex is slow', '#nav .nav-note', 'Waiting for Plex');
  await page.evaluate(() => { window.__plex.albums([{ id: 'plex:1', artist: 'Artist', album: 'Late album', year: 2001, genre: '', tracks: 2, duration: 400, formats: [], has_art: false, added: 1 }]); window.__plex.no("Can't reach Plex at http://x"); });
  await has('the albums do not show once they are there', '#view', 'Late album');
  await has('the menu does not say that Plex is away', '#nav .nav-note', "Plex can't be reached");
  await page.evaluate(() => go('playlists'));
  await has('the Playlists page does not say that it is an old list', '#view .pl-note', 'from last time');
  await page.evaluate(() => go('playlist:7'));
  await has('a playlist does not say why it has no songs', '#plSongs', "can't be reached");
  await page.evaluate(() => { go('playlists'); document.querySelector('#plAgain').click(); });
  await page.evaluate(() => window.__plex.ok(window.__list('From Plex')));
  await has('the new list does not show', '#view', 'From Plex');
  await has('the new list is not in the menu', '#nav', 'From Plex');
  if (await page.$('.nav-note, .pl-note')) problems.push('Plex away: it still says so when Plex is back');
  // Never read before, and not there now.
  await page.evaluate(() => { window.__plex.kept = null; S.plexPlaylists = null; loadPlaylists(); go('playlists'); });
  await has('it does not say that it waits for the playlists', '#nav', 'Waiting for Plex');
  await page.evaluate(() => window.__plex.no("Can't reach Plex at http://x"));
  await has('it says there are no playlists', '#nav', "Plex can't be reached");
  await has('the page does not say that Plex is away', '#view', "Plex can't be reached");
  for (const e of errs) problems.push(`Plex away: ${e}`);
  await page.close();
}
// Songs found by name with the ones from last time: before Plex has sent them, while it's away, and after.
{
  const page = await browser.newPage({ viewport: { width: 1120, height: 800 } });
  const errs = [];
  page.on('pageerror', (e) => errs.push(e.stack || e.message));
  await page.route(`${ORIGIN}/**`, (route) => {
    const path = new URL(route.request().url()).pathname;
    const file = join(ui, path === '/' ? 'index.html' : path);
    if (!existsSync(file)) return route.fulfill({ status: 404, body: 'not found' });
    route.fulfill({ status: 200, contentType: TYPES[extname(file)] || 'application/octet-stream', body: readFileSync(file) });
  });
  await page.addInitScript(stub);
  await page.addInitScript(() => {
    const { core } = window.__TAURI__;
    const was = core.invoke;
    const song = (key, title) => ({ key, title, path: `/m/${key}.flac`, album_id: 'plex:1', artist: 'Mara Quill', album: 'Kitchen Radio', year: 2001, track: +key, disc: 1, duration: 200, codec: 'flac', sample_rate: 0, bit_depth: 0, bitrate: 0, size: 1, rating: 0, plays: 1, added: 1 });
    window.__song = song;
    window.__sg = { kept: [song('1', 'Undertow'), song('2', 'Ferry')], asked: 0, played: [] };
    core.invoke = (cmd, args) => {
      if (cmd === 'get_settings') return was(cmd, args).then((s) => ({ ...s, plex: { server_url: 'http://x', server_id: 'one', token: 't', section_key: '1' } }));
      if (cmd === 'library_albums') return Promise.resolve([{ id: 'plex:1', artist: 'Mara Quill', album: 'Kitchen Radio', year: 2001, genre: '', tracks: 2, duration: 400, formats: [], has_art: false, added: 1 }]);
      if (cmd === 'plex_tracks_kept') return Promise.resolve(window.__sg.kept);
      if (cmd === 'library_tracks') { window.__sg.asked++; return new Promise((ok, no) => { Object.assign(window.__sg, { ok, no }); }); }
      if (cmd === 'plex_album_tracks') return Promise.reject("Can't reach Plex at http://x");
      if (cmd === 'offline_tracks') return Promise.resolve([{ key: '2', title: 'Ferry', artist: 'Mara Quill', duration: 200, art_url: '', stream_url: '', local_path: '' }]);
      return was(cmd, args);
    };
  });
  const wait = (what, fn, arg) => page.waitForFunction(fn, arg, { timeout: 6000 }).catch(() => problems.push(`Songs from last time: ${what}`));
  const shows = (what, text) => wait(what, (t) => document.querySelector('#view').textContent.includes(t), text);
  const find = (q) => page.evaluate((x) => { const i = document.querySelector('#tbSearch'); i.value = x; i.dispatchEvent(new Event('input')); }, q);
  await page.goto(`${ORIGIN}/`);
  await wait('the page does not start', () => typeof LINK !== 'undefined' && LINK.ready && S.albums.length === 1);
  await page.evaluate(() => { go('search'); });
  await find('under');
  await shows('a song is not found before Plex answers', 'Undertow');
  if (await page.$('#view .pl-note')) problems.push('Songs from last time: it says that Plex is away while it is only slow');
  // Away: still found, and it says so. A downloaded one plays all the same.
  await page.evaluate(() => window.__sg.no("Can't reach Plex at http://x"));
  await shows('it does not say that they are from last time', "Plex can't be reached: these are your songs from last time.");
  await shows('a song is not found with Plex away', 'Undertow');
  await page.evaluate(() => { OFF.files.set('2', 'C:\\x\\2.mp3'); OFF.all = [{ key: '7', title: 'Mix' }]; window.__was = playTracks; window.playTracks = (l) => window.__sg.played.push(...l.map((t) => t.key)); });
  await find('ferry');
  await shows('the other song is not found', 'Ferry');
  await page.evaluate(() => document.querySelector('#srSongs [data-si]').click());
  await wait('a downloaded song found does not play with Plex away', () => window.__sg.played.join() === '2');
  await page.evaluate(() => { go('tracks'); });
  await shows('the Tracks page does not show them', 'Ferry');
  await shows('the Tracks page does not say so', 'these are your songs from last time');
  // Back: Plex's own take their place, without anything being asked for, and a change in the library is picked up.
  await page.evaluate(() => { go('search'); S.q = ''; });
  await find('new');
  await page.evaluate(() => { window.__sg.ok([window.__song('1', 'Undertow'), window.__song('3', 'New tide')]); });
  await shows('a new song is not found once Plex is back', 'New tide');
  if (await page.$('#view .pl-note')) problems.push('Songs from last time: it still says so when Plex is back');
  const asked = await page.evaluate(() => { const n = window.__sg.asked; loadAlbums(); loadAlbums(); return n; });
  await wait('the songs are not read again when the library changes', (n) => window.__sg.asked === n + 1, asked);
  await shows('the songs go away while they are read again', 'New tide');
  await page.evaluate(() => window.__sg.ok([window.__song('4', 'New moon')]));
  await shows('the songs read again do not show', 'New moon');
  // Another library: not the old one's songs. Nothing kept, and Plex away.
  await page.evaluate(async () => { window.__sg.kept = null; S.settings.plex.section_key = '2'; await loadAlbums(); go('search'); });
  await wait("another library's songs are still there", () => S.tracks === null);
  await page.evaluate(() => window.__sg.no("Can't reach Plex at http://x"));
  await shows('it does not say why no songs are found', "so your songs can't be searched now");
  await page.evaluate(() => { go('tracks'); });
  await wait('the Tracks page does not ask again', (n) => window.__sg.asked > n + 2, asked);
  await page.evaluate(() => window.__sg.no("Can't reach Plex at http://x"));
  await shows('the Tracks page does not say that Plex is away', 'once your server answers');
  for (const e of errs) problems.push(`Songs from last time: ${e}`);
  await page.close();
}
for (const name of ['desktop', 'wide', 'phone']) {
  const phone = name === 'phone';
  const wide = name === 'wide'; // (the wide layout: ui/js/15-desk.js)
  const ctx = await browser.newContext(phone
    ? { viewport: { width: 412, height: 915 }, userAgent: 'Mozilla/5.0 (Linux; Android 16; SM-F966U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36', isMobile: true, hasTouch: true }
    : { viewport: wide ? { width: 2560, height: 1384 } : { width: 1120, height: 800 } });
  const page = await ctx.newPage();
  const errs = [];
  page.on('pageerror', (e) => errs.push(e.stack || e.message));
  page.on('console', (m) => { if (m.type() === 'error') errs.push(`console: ${m.text()}`); });
  await page.route(`${ORIGIN}/**`, (route) => {
    const path = new URL(route.request().url()).pathname;
    const file = join(ui, path === '/' ? 'index.html' : decodeURIComponent(path));
    if (!file.startsWith(ui) || !existsSync(file)) return route.fulfill({ status: 404, body: 'not found' });
    route.fulfill({ status: 200, contentType: TYPES[extname(file)] || 'application/octet-stream', body: readFileSync(file) });
  });
  await page.addInitScript(stub);
  await page.goto(`${ORIGIN}/`);
  await page.waitForFunction(() => document.querySelector('#nav')?.children.length > 0 && document.querySelector('#view')?.children.length > 0, null, { timeout: 15000 })
    .catch(() => errs.push('The page never drew its menu and first page'));
  for (const r of [...ROUTES, ...(phone ? [] : DESKTOP_ONLY)]) {
    const before = errs.length;
    await page.evaluate((route) => go(route), r).catch((e) => errs.push(`go('${r}'): ${e.message}`));
    await page.waitForTimeout(250);
    const drawn = await page.evaluate(() => document.querySelector('#view')?.innerHTML.length || 0);
    if (!drawn) errs.push(`'${r}' drew nothing`);
    for (const e of errs.splice(before)) problems.push(`${name}, page '${r}': ${e}`);
  }
  // An album of the library folder opens on its page, with its songs, and Edit has the tag editor.
  if (!phone) {
    const before = errs.length;
    await page.evaluate(() => {
      const a = { id: 'Artist/Album', artist: 'Artist', album: 'Album', year: 2001, genre: '', tracks: 2, duration: 400, formats: ['FLAC'], has_art: false, dir: 'C:\\Music\\Artist\\Album', added: 1 };
      S.source = 'local';
      S.albums = [a];
      S.albumById = new Map([[a.id, a]]);
      openAlbum(a.id);
    });
    await page.waitForTimeout(300);
    if (!(await page.evaluate(() => S.route === 'album:Artist/Album' && !S.drawer && document.querySelectorAll('#alSongs [data-i]').length === 2))) errs.push('its songs are not shown');
    await page.click('#alEdit', { timeout: 5000 }).catch((e) => errs.push(e.message.split('\n')[0]));
    await page.waitForTimeout(150);
    if (!(await page.evaluate(() => !!document.querySelector('.drawer #edSave')))) errs.push('Edit does not open the tag editor');
    await page.evaluate(() => { closeDrawer(); S.source = 'none'; S.albums = []; S.albumById = new Map(); });
    for (const e of errs.splice(before)) problems.push(`${name}, a folder album: ${e}`);
  }
  // The same setup on all devices: what's chosen here and on another device is put together, the newest
  // counting for each thing. (SetupTest.kt has the same for Android, with the same kept text.)
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      const { core } = window.__TAURI__;
      const was = core.invoke;
      let kept = null, writes = 0, down = false;
      core.invoke = (cmd, args) => {
        if (down && cmd.startsWith('setup_')) return Promise.reject('No answer.');
        if (cmd === 'setup_box_read') return Promise.resolve(kept);
        if (cmd === 'setup_box_write') { if (kept === null && !args.create) return Promise.resolve(false); kept = args.setup; writes++; return Promise.resolve(true); }
        if (cmd === 'setup_box_end') { kept = null; return Promise.resolve(); }
        if (cmd === 'setup_album_ids') return Promise.resolve({ 'A/One': 'plex:201', 'A/Two': 'plex:202' });
        return was(cmd, args);
      };
      const i = () => JSON.parse(kept).i;
      const other = (change) => { const k = JSON.parse(kept); const t = Math.max(...Object.values(k.i).map((e) => e[1])) + 5; for (const [key, v] of Object.entries(change)) k.i[key] = [v, t]; kept = JSON.stringify(k); };
      const all = [S.source, S.albumById, S.settings.plex, structuredClone(CUSTOM)];
      S.settings.plex = { server_url: 'http://x', server_id: 'one' };
      S.source = 'local';
      S.albumById = new Map([['A/One', {}], ['A/Two', {}]]);
      const colour = CUSTOM.accent;
      PINS.list = [{ t: 'album', id: 'A/One', name: 'One', sub: 'A', icon: '' }, { t: 'album', id: 'A/Lost', name: 'Lost', sub: '', icon: '' }, { t: 'playlist', id: 'new-1', name: 'Draft', sub: '', icon: '' }];
      FAVS.pl = ['7', '8'];
      MIX.lists = { 7: { on: true, own: { '1>2': { style: 'cut', beats: 0 } } } };
      LYR_SHIFT.clear(); LYR_SHIFT.set('5', 250);
      NP_PICK.clear();
      is('it is made unasked', await setupSync() === false && kept === null);
      // Turned on here first.
      is('it does not turn on', await setupSync(true) && SETUP.set === '1' && writes === 1);
      is('a folder album has no Plex number', JSON.stringify(i()['n:album:plex:201']?.[0]) === '["One","A",""]' && JSON.stringify(i().n[0]) === '["album:plex:201"]');
      is('what only this device has is shared', !Object.keys(i()).some((k) => /Lost|new-/.test(k)));
      await setupSync();
      is('it is written with nothing changed', writes === 1);
      // Another device's changes come here.
      other({ 'c:accent': '#ff0000', 'p:bg': '#101010', 'p:future': 'x', 'n:album:plex:202': ['Two', 'A', ''], 'n:artist:Björk': ['Björk', 'Björk', ''], n: ['artist:Björk', 'album:plex:202', 'album:plex:201'], 'a:k:9': 'black', 's:5': null, 's:6': -500, 'm:7': null, 'm:8': 1, 'f:pl:7': null, 'f:pl': ['8'], 'f:al:plex:202': 1, 'f:al': ['plex:202'] });
      const text = kept;
      await setupSync();
      is('colours do not come', CUSTOM.accent === '#ff0000' && CUSTOM.colors.bg === '#101010' && NP_PICK.get('k:9') === 'black' && document.documentElement.style.getPropertyValue('--blue') === '#ff0000');
      is(`pins: ${PINS.list.map((p) => p.id)}`, PINS.list.map((p) => p.id).join() === 'A/Lost,new-1,Björk,A/Two,A/One');
      is('favourites do not come', FAVS.pl.join() === '8' && FAVS.al.join() === 'A/Two');
      is('mixes do not come', !mixOn('7') && mixOn('8') && MIX.lists[7].own['1>2'].style === 'cut');
      is('lyrics timing does not come', !LYR_SHIFT.has('5') && LYR_SHIFT.get('6') === -500);
      is('what came is taken for a change made here', kept === text && !setupStamp() && writes === 1);
      is('it is not kept on the device', JSON.parse(localStorage.getItem('mh-pins')).length === 5 && JSON.parse(localStorage.getItem('mh-custom')).accent === '#ff0000');
      // Changed here with Plex away, and something else there: both count.
      down = true;
      pinToggle({ t: 'album', id: 'A/Two', name: 'Two' }, false);
      mixSet('9', (l) => { l.on = true; });
      is('it says it worked', await setupSync().then(() => false, () => true) && !!SETUP.error);
      down = false;
      other({ 'c:accent': '#00ff00' });
      SETUP.map = null;
      await setupSync();
      is('both sides are not put together', CUSTOM.accent === '#00ff00' && i()['n:album:plex:202'][0] === null && i()['m:9'][0] === 1 && i()['p:future'][0] === 'x' && writes === 2);
      // The library folder can't be matched with Plex for now: nothing is taken off elsewhere.
      SETUP.map = {};
      await setupSync();
      is('a folder album is lost', i()['n:album:plex:201'][0] !== null && writes === 2);
      // A device joining in: its colours go, the rest is put together.
      setupSet('');
      setCustom((x) => { x.accent = '#0000ff'; x.colors = { panel: '#222222' }; });
      PINS.list = [{ t: 'artist', id: 'Mine', name: 'Mine', sub: '', icon: '' }];
      await setupStart();
      is('it does not ask to join', !!document.querySelector('#suYes'));
      document.querySelector('#suYes')?.click();
      await new Promise((r) => setTimeout(r, 100));
      is('joining in keeps its colours', SETUP.set === '1' && CUSTOM.accent === '#00ff00' && !CUSTOM.colors.panel && CUSTOM.colors.bg === '#101010' && !S.modal);
      is(`joining in: ${PINS.list.map((p) => p.id)}`, PINS.list.map((p) => p.id).join() === 'Mine,Björk,A/One' && !!i()['n:artist:Mine'][0]);
      // Settings shows it; ended on another device, everything stays here.
      await go('settings:backup');
      await new Promise((r) => setTimeout(r, 200));
      is('Settings does not show it', document.querySelector('#stSetup')?.textContent === 'On' && /Matched/.test(document.querySelector('#stSetupNow').textContent));
      kept = null;
      S.settings.plex = { server_url: 'http://x', server_id: 'one' }; // (the page read the settings again)
      await setupSync();
      is('it goes on after it was ended', SETUP.set === '' && kept === null && PINS.list.length === 3 && document.querySelector('#stSetup')?.textContent === 'Turn on');
      core.invoke = was;
      [S.source, S.albumById, S.settings.plex] = all;
      setCustom(() => { CUSTOM = all[3]; });
      PINS.list = []; FAVS.pl = []; FAVS.al = []; MIX.lists = {}; LYR_SHIFT.clear(); NP_PICK.clear();
      is('the colours were not put back', CUSTOM.accent === colour);
      return out;
    }).catch((e) => [e.message]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, the same setup: ${e}`);
  }
  // Duplicates: copies are set to Delete, one always stays, and only those are deleted once it's confirmed.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      const wait = () => new Promise((r) => setTimeout(r, 60));
      const copy = (n, album, bitrate) => ({ id: { key: `${n}`, media: `${n}0`, file: `/m/${n}` }, year: 2001, size: 1e6 * n, plays: 0, lossless: false, song: { key: `${n}`, title: 'Song', artist: 'Artist', album, album_key: album, codec: 'mp3', bitrate, duration: 200, rating: 0, stream_url: `http://x/${n}` } });
      const songs = [{ title: 'Two', artist: 'A', same_album: true, copies: [copy(1, 'X', 320), copy(2, 'X', 128)] }, { title: 'Three', artist: 'B', same_album: false, copies: [copy(3, 'X', 320), copy(4, 'Y', 320), copy(5, 'Z', 128)] }];
      const asked = [], labels = [];
      const { core } = window.__TAURI__;
      const was = core.invoke;
      core.invoke = (cmd, args) => {
        if (cmd === 'duplicates') return Promise.resolve({ songs: structuredClone(songs), kept: [], allowed: true, checked: 9 });
        if (cmd === 'duplicates_keep') { labels.push(args); return labels.length === 3 ? Promise.reject('No.') : Promise.resolve(); }
        if (cmd === 'duplicates_playlists') return Promise.resolve({ 2: ['77'], 9: ['78'] });
        if (cmd === 'duplicates_delete') { asked.push(args); return args.keep[0].key === '3' ? Promise.reject('Not that one.') : Promise.resolve({ gone: args.delete, error: '' }); }
        return was(cmd, args);
      };
      const section = S.settings.plex.section_key;
      S.settings.plex.section_key = '1';
      go('duplicates');
      await wait();
      const set = (d, c, v) => document.querySelector(`[data-du="${d}"] [data-copy="${c}"] [data-du-set="${v}"]`).click();
      const marked = () => [...DUPS.out].sort().join();
      is('its songs are not shown', document.querySelectorAll('.du-song').length === 2 && document.querySelectorAll('.du-copy').length === 5);
      is('something is marked from the start', marked() === '' && !document.querySelector('#duGo'));
      const play = window.playTracks;
      const played = [];
      window.playTracks = (l) => played.push(l[0].key);
      document.querySelector('[data-du="0"] [data-copy="1"] [data-du-play]').click();
      window.playTracks = play;
      is('Play does not play that copy', played.join() === DUPS.found.songs[0].copies[1].song.key && marked() === '');
      const tap = async (q) => { document.querySelector(q).click(); await wait(); };
      const shown = () => `${DUPS.found.songs.map((d) => d.title)}|${DUPS.found.kept.map((d) => d.title)}`;
      set(0, 1, 'out');
      await tap('[data-du="0"] [data-du-both]');
      is('Keep both does not put the song away', shown() === 'Three|Two' && marked() === '' && document.querySelectorAll('.du-song').length === 1);
      await tap('[data-du-show="kept"]');
      is('what is kept is not shown', document.querySelectorAll('.du-copy').length === 2 && !document.querySelector('.du-seg'));
      await tap('[data-du-ask]');
      is('it does not come up again', shown() === 'Two,Three|' && DUPS.show === 'all');
      await tap('[data-du="0"] [data-du-both]');
      is('a song is put away though that was not saved', shown() === 'Two,Three|');
      is('it keeps the wrong ones', JSON.stringify(labels) === '[{"keys":["1","2"],"keep":true},{"keys":["1","2"],"keep":false},{"keys":["1","2"],"keep":true}]');
      set(0, 1, 'out');
      set(0, 0, 'out');
      is('of two, the other one does not stay', marked() === '1/10');
      set(1, 0, 'out'); set(1, 1, 'out'); set(1, 2, 'out');
      is('the last copy can be marked', marked() === '1/10,3/30,4/40');
      document.querySelector('#duTop').click();
      is('the top ones do not stay', marked() === '2/20,4/40,5/50');
      document.querySelector('#duGo').click();
      is('it deletes without asking', asked.length === 0 && !!document.querySelector('#duSure'));
      document.querySelector('#duSure').click();
      await wait();
      is('it asks for the wrong ones', JSON.stringify(asked.map((a) => [a.keep.map((x) => x.key), a.delete.map((x) => x.key)])) === '[[["1"],["2"]],[["3"],["4","5"]]]');
      is('the playlists of what goes are not sent along', JSON.stringify(asked.map((a) => a.playlists)) === '[["77"],[]]');
      is('what is gone is still shown, or what is not is not', document.querySelectorAll('.du-song').length === 1 && document.querySelectorAll('.du-copy').length === 3 && marked() === '4/40,5/50');
      core.invoke = was;
      S.settings.plex.section_key = section;
      Object.assign(DUPS, { found: null });
      DUPS.out.clear();
      document.querySelectorAll('.toast').forEach((t) => t.remove());
      return out;
    });
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, duplicates: ${e}`);
  }
  // Lyrics that run early or late are moved, for that song.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      const wait = () => new Promise((r) => setTimeout(r, 60));
      const was = [P.queue, P.idx, LYR.on];
      const t = { key: '77', title: 'Song', artist: 'Artist', album: 'Album', stream_url: 'http://x/77', codec: 'flac', duration: 200 };
      LYR.cache.set('77', { l: { synced: true, source: 'LRCLIB', lines: [0, 5, 10, 15].map((s) => ({ ms: s * 1000, text: `Line ${s}` })) }, done: true });
      P.queue = [t]; P.idx = 0;
      LYR.on = true;
      openNowPlaying();
      await wait();
      is('its lines are not shown', document.querySelectorAll('#npLyr .lyr-l').length === 4);
      document.querySelector('#npLyr [data-lyr-fix]')?.click();
      const bar = () => document.querySelector('#lyrTime');
      const tap = (v) => bar()?.querySelector(`[data-lt="${v}"]`).click();
      is('no bar', !!bar());
      tap(250); tap(250);
      is('Later does not move them', lyrShift(t) === 500 && bar().querySelector('b').textContent === '0.5 s later' && JSON.parse(localStorage.getItem('mh-lyr-shift'))['77'] === 500);
      document.querySelector('#npLyr [data-li="1"]').click();
      is('a line does not become the one sung now', lyrShift(t) === -5250);
      is('the line being sung is not lit', document.querySelector('#npLyr .lyr-l.on')?.dataset.li === '1');
      tap(0);
      is('Reset leaves them moved', lyrShift(t) === 0);
      tap('done');
      is('Done leaves the bar', !bar());
      closeNowPlaying();
      [P.queue, P.idx, LYR.on] = was;
      await wait();
      return out;
    });
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, moving lyrics: ${e}`);
  }
  // A downloaded song's lyrics are the ones saved with it: at once, and with no connection.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      const wait = () => new Promise((r) => setTimeout(r, 60));
      const was = [P.queue, P.idx, LYR.on];
      const real = TAURI.core.invoke;
      const lyr = (text, synced = true) => ({ synced, instrumental: false, source: 'Plex', lines: [{ ms: synced ? 0 : null, text }] });
      const saved = { 81: { lyrics: lyr('Kept words'), online: true }, 82: { lyrics: null, online: true }, 83: { lyrics: lyr('Old words'), online: false } };
      let asks = [], answer;
      TAURI.core.invoke = (cmd, args) => {
        if (cmd === 'saved_lyrics') return Promise.resolve(saved[args.key] || null);
        if (cmd === 'track_lyrics') { asks.push(args.online); return new Promise((ok, no) => { answer = { ok, no }; }); }
        return real(cmd, args);
      };
      const play = (key) => { asks = []; P.queue = [{ key, title: `Song ${key}`, artist: 'Artist', album: 'Album', stream_url: `http://x/${key}`, codec: 'flac', duration: 200 }]; P.idx = 0; openNowPlaying(); lyrPaint(); return wait(); };
      const text = () => document.querySelector('#npLyr')?.textContent || '';
      for (const k of ['81', '82', '83']) OFF.files.set(k, `C:\\${k}.flac`);
      LYR.on = true;
      await play('81');
      is('the saved ones do not show at once', text().includes('Kept words'));
      answer.no('Can\'t reach Plex'); await wait();
      is('they go when Plex is away', text().includes('Kept words') && asks.join() === 'false');
      await play('82');
      answer.no('Can\'t reach Plex'); await wait();
      answer.no('Couldn\'t reach LRCLIB'); await wait();
      is('a song known to have none shows an error', text().includes('No lyrics for this song'));
      await play('83');
      answer.ok(lyr('New words')); await wait();
      is('newer ones from Plex do not take their place', text().includes('New words') && !text().includes('Old words'));
      await play('84');
      answer.no('Can\'t reach Plex'); await wait();
      answer.no('Couldn\'t reach LRCLIB'); await wait();
      is('a song that is not downloaded shows no error', text().includes('Couldn\'t look for lyrics'));
      closeNowPlaying();
      for (const k of ['81', '82', '83']) OFF.files.delete(k);
      TAURI.core.invoke = real;
      [P.queue, P.idx, LYR.on] = was;
      await wait();
      return out;
    });
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, saved lyrics: ${e}`);
  }
  // New albums by the favourite artists: nothing is asked until it's turned on, and one goes on the Wishlist.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      const wait = () => new Promise((r) => setTimeout(r, 60));
      const was = [S.source, S.albums, S.albumById, FAVS.ar, WISH.list, structuredClone(CUSTOM.home), S.settings];
      const real = TAURI.core.invoke;
      const asks = [];
      TAURI.core.invoke = (cmd, args) => {
        if (cmd === 'save_settings') return Promise.resolve(structuredClone(args.settings));
        if (cmd !== 'new_music') return real(cmd, args);
        asks.push(args.look);
        return Promise.resolve(args.look ? { albums: [{ title: 'Small <One>', artist: 'Artist', date: '2999-01-30', cover: '', url: 'https://www.deezer.com/album/1' }], due: false, error: '' } : { albums: [], due: true, error: '' });
      };
      S.source = 'local';
      S.albums = [{ id: 'a', artist: 'Artist', album: 'Album', year: 2001, genre: '', tracks: 1, has_art: false }];
      S.albumById = new Map(S.albums.map((a) => [a.id, a]));
      FAVS.ar = ['Artist'];
      WISH.list = [];
      const sec = () => document.querySelector('.hs[data-sec="newMusic"]');
      is('it is on Home before it is turned on', !CUSTOM.home.find((s) => s.id === 'newMusic').on);
      setCustom((c) => { c.home.find((s) => s.id === 'newMusic').on = true; });
      go('home'); await wait();
      is('it does not say who is sent what', sec()?.textContent.includes('Deezer is sent the names'));
      is('it asks before it is turned on', !asks.length);
      sec()?.querySelector('[data-new-on]')?.click(); await wait();
      is('it does not look once', S.settings.new_music && asks.join() === 'false,true');
      is('the album is not shown', sec()?.textContent.includes('Small <One>') && sec().textContent.includes('Out '));
      sec()?.querySelector('[data-new-wish]')?.click(); await wait();
      is('it does not go on the Wishlist', WISH.list.length === 1 && WISH.list[0].kind === 'album' && sec()?.querySelector('[data-new-wish]').classList.contains('on'));
      sec()?.querySelector('[data-new-wish]')?.click(); await wait();
      is('it does not come off', !WISH.list.length);
      await newMusicSet(false); await wait();
      is('it stays when turned off', !S.settings.new_music && !sec() && asks.length === 3 && !asks[2]);
      TAURI.core.invoke = real;
      [S.source, S.albums, S.albumById, FAVS.ar, WISH.list] = was;
      S.settings = was[6];
      setCustom((c) => { c.home = was[5]; });
      wishSave();
      go('home'); await wait();
      return out;
    }).catch((e) => [e.message]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, new music: ${e}`);
  }
  // The signal path: each step of the song playing, and what it comes to.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const wait = () => new Promise((r) => setTimeout(r, 60));
      const was = [P.queue, P.idx, P.curId, P.audio.s, S.settings.plex, P.audio.vol];
      P.queue = [{ key: '78', title: 'Song', artist: 'Artist', stream_url: 'http://x/78', codec: 'flac', bitrate: 2900, sample_rate: 96000, bit_depth: 24, channels: 2, duration: 200 }];
      P.idx = 0; P.curId = 78; P.audio.vol = 1;
      S.settings.plex = { server_via: 'home' };
      const signal = { codec: 'FLAC', rate: 96000, bits: 24, channels: 2, local: false, level: 1, eq: false, out_bits: 24 };
      const path = (s, g) => { P.audio.s = { id: 78, state: 'paused', pos: 0, dur: 200, output: 'Speakers', out_rate: 96000, out_channels: 2, ...s, signal: { ...signal, ...g } }; return signalPath(); };
      const is = (what, p, title, steps) => { const has = `${p.quality}: ${p.steps.map((x) => `${x.part}=${x.effect}`).join(', ')}`; if (has !== `${title}: ${steps}`) out.push(`${what}: ${has}`); };
      is('as it is', path(), 'lossless', 'source=same, decoder=same, mixer=same, output=same');
      is('a download', path({}, { local: true }), 'lossless', 'source=same, decoder=same, mixer=same, output=same');
      is('a small download', path({}, { local: true, codec: 'MP3', bits: 0 }), 'high', 'source=same, plex=lossy, decoder=same, mixer=same, output=same');
      const all = path({ out_rate: 48000 }, { channels: 6, level: 0.5, eq: true, out_bits: 16, delay: 360 });
      is('changes', all, 'high', 'source=same, decoder=same, level=changed, eq=changed, mixer=changed, output=changed');
      const words = all.steps.map((x) => x.about).join('; ');
      if (words !== '2.9 Mbps · 96 kHz / 24-bit int / Stereo; 24-bit int › 32-bit float; -6.0 dB; On, as you set it; 96 kHz › 48 kHz · 5.1 › Stereo; 48 kHz / 16-bit / Stereo · 360 ms') out.push(`words: ${words}`);
      is('less data', path({ converted: true, kbps: 192 }, { codec: 'MP3', bits: 0 }), 'standard', 'source=same, plex=low, decoder=same, mixer=same, output=same');
      P.queue[0].codec = 'mp3'; P.queue[0].bitrate = 320;
      is('an MP3', path({}, { codec: 'MP3', bits: 0 }), 'high', 'source=lossy, decoder=same, mixer=same, output=same');
      P.audio.vol = 0.5;
      is('turned down', path({}, { codec: 'MP3', bits: 0 }), 'high', 'source=lossy, decoder=same, volume=changed, mixer=same, output=same');
      P.audio.vol = 1;
      const cast = [CAST.on, CAST.player];
      CAST.on = true;
      CAST.player = { id: 'x', name: 'Kitchen', platform: 'chromecast' };
      is('casting', path({ converted: false }), 'high', 'source=lossy, output=unknown');
      is('casting to a player', path({ converted: null }), 'unknown', 'source=lossy, output=unknown');
      [CAST.on, CAST.player] = cast;
      path({}, { level: 0.5 });
      renderDock();
      openNowPlaying();
      await wait();
      document.querySelector('#npFmt').click();
      await wait();
      if (document.querySelectorAll('.sig-panel .sig-steps li').length !== 5) out.push('the format does not open it');
      document.querySelector('.sig-panel [data-fix]').click();
      await wait();
      if (S.modal || NP.open || S.route !== 'settings:playback') out.push('Change does not go to the setting');
      closeNowPlaying();
      [P.queue, P.idx, P.curId, P.audio.s, S.settings.plex, P.audio.vol] = was;
      renderDock();
      await wait();
      return out;
    }).catch((e) => [e.message]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, signal path: ${e}`);
  }
  // Searching: accents and signs don't matter, words can be of several names, and typos count only when nothing else does.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const f = (q, name, typos) => finder(q, typos).finds(name);
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      for (const [q, name] of [['beyonce', 'Beyoncé'], ['Beyoncé', 'Beyonce'], ['mo', 'MØ'], ['dont stop', 'Don’t Stop'], ['acdc', 'AC/DC'], ['jayz', 'Jay-Z'], ['asap rocky', 'A$AP Rocky'], ['pink', 'P!nk'],
        ['simon and garfunkel', 'Simon & Garfunkel'], ['!!!', '!!!'], ['宇多田', '宇多田ヒカル'], ['drake one dance', 'One Dance Drake Views'], ['ance', 'One Dance']]) is(`'${q}' misses ${name}`, f(q, name));
      for (const [q, name] of [['beyonse', 'Beyoncé'], ['drake hotline', 'One Dance Drake'], ['thean', 'The Animals']]) is(`'${q}' finds ${name}`, !f(q, name));
      for (const [q, name] of [['beyonse', 'Beyoncé'], ['metalica', 'Metallica'], ['drkae one dance', 'One Dance Drake'], ['radiohaed', 'Radiohead'], ['fleetwod mac', 'Fleetwood Mac']]) is(`with typos, '${q}' misses ${name}`, f(q, name, true));
      for (const [q, name] of [['cat', 'Car'], ['drake', 'Blake']]) is(`with typos, '${q}' finds ${name}`, !f(q, name, true));
      is('the closest is not first', ['Shalom', 'Hello Halo', 'Halo Again', 'Halo'].sort((a, b) => finder('halo').rank(a) - finder('halo').rank(b)).join() === 'Halo,Halo Again,Hello Halo,Shalom');
      const was = [S.source, S.albums, S.albumById, S.tracks, S.q];
      const wait = () => new Promise((r) => setTimeout(r, 60));
      S.source = 'local';
      S.albums = [{ id: 'v', artist: 'Drake', album: 'Views', year: 2016, genre: '', tracks: 1, has_art: false }, { id: 'b', artist: 'Beyoncé', album: 'Lemonade', year: 2016, genre: '', tracks: 1, has_art: false }];
      S.albumById = new Map(S.albums.map((a) => [a.id, a]));
      S.tracks = [{ path: '1', title: 'One Dance', artist: 'Drake', album: 'Views', album_id: 'v', duration: 173 }, { path: '2', title: 'Formation', artist: 'Beyoncé', album: 'Lemonade', album_id: 'b', duration: 206 }];
      const found = async (q) => { S.q = q; go('home'); await wait(); S.q = q; go('search'); await wait(); return [...document.querySelectorAll('#srSongs .sr-t b')].map((x) => x.textContent).join(); };
      is('the page: artist and song', await found('drake one dance') === 'One Dance');
      is('the page: a typo', await found('beyonse') === 'Formation' && document.querySelector('#view').textContent.includes('These come close'));
      is('the page: no accent', await found('beyonce') === 'Formation' && !document.querySelector('#view').textContent.includes('These come close'));
      is('the page: nothing', await found('zzzzzz') === '' && document.querySelector('#view').textContent.includes('Nothing matches'));
      [S.source, S.albums, S.albumById, S.tracks, S.q] = was;
      go('home');
      await wait();
      return out;
    });
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, searching: ${e}`);
  }
  // Cover Flow starts in the middle of the list each time Home is opened, and Back finds it where it was moved to.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const was = [structuredClone(CUSTOM), S.source, S.albums, S.albumById], out = [];
      const wait = (ms = 60) => new Promise((r) => setTimeout(r, ms));
      const is = async (what, name) => { await wait(); const has = document.querySelector('.flow-cap b')?.textContent; if (has !== name) out.push(`${what}: ${has}, not ${name}`); };
      S.source = 'local';
      S.albums = Array.from({ length: 21 }, (_, i) => ({ id: `f${i}`, artist: 'Artist', album: `Album ${String(i).padStart(2, '0')}`, year: 2001, genre: '', tracks: 1, has_art: false }));
      S.albumById = new Map(S.albums.map((a) => [a.id, a]));
      setCustom((x) => { const c = x.home.find((s) => s.id === 'flow'); c.on = true; c.src = 'al'; c.pick = 'all'; });
      go('settings'); go('home');
      await is('opened', 'Album 10');
      document.querySelector('.flow').dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight' }));
      await wait(700);
      await is('moved', 'Album 11');
      go('home', false);
      await is('drawn again', 'Album 11');
      go('settings'); back();
      await is('back', 'Album 11');
      go('settings'); go('home');
      await is('opened again', 'Album 10');
      setCustom((x) => { for (const k of Object.keys(x)) delete x[k]; Object.assign(x, was[0]); });
      [, S.source, S.albums, S.albumById] = was;
      go('home');
      await wait();
      return out;
    }).catch((e) => [e.message]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, Cover Flow: ${e}`);
  }
  // The Artists page in each of its looks, with a size, and columns and rows, of your own.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const was = structuredClone(CUSTOM), out = [];
      const wait = () => new Promise((r) => setTimeout(r, 60));
      const across = () => getComputedStyle($('#artistGrid')).gridTemplateColumns.split(' ').length;
      const set = async (o) => { setCustom((x) => Object.assign(x, o)); await wait(); };
      S.source = 'local';
      S.albums = Array.from({ length: 40 }, (_, i) => ({ id: `a${i}`, artist: `Artist ${i >> 1}`, album: `Album ${i}`, year: 2001, genre: 'Rock', tracks: 1, has_art: false }));
      go('artists');
      await wait();
      for (const arView of ['grid', 'records', 'shelf', 'glass', 'posters']) {
        await set({ libView: 'covers', arView, arSize: 100 });
        if ($$('#artistGrid [data-artist]').length !== 20) out.push(`${arView}: not every artist is shown`);
        if (arView === 'shelf') continue;
        const n = across();
        await set({ arSize: 50 });
        if (across() <= n) out.push(`${arView}: a smaller size doesn't fit more across`);
      }
      await set({ arView: 'shelf', arSize: 100 });
      const spine = $('.ar-spine:not(.out)');
      spine.click();
      if (!spine.classList.contains('out') || S.route !== 'artists') out.push('shelf: a tap does not pull the artist out');
      spine.click();
      if (S.route !== `artist:${spine.dataset.artist}`) out.push('shelf: a second tap does not open the artist');
      go('artists');
      const [cols, rows] = arKeys();
      await set({ arView: 'grid', [cols]: 5, [rows]: 3 });
      if (across() !== 5) out.push(`5 columns drew ${across()}`);
      $('#tbArLook').click();
      await wait();
      const slider = $('[data-ar-size]');
      if (!slider) out.push('the look and size panel does not open');
      else {
        slider.value = 80;
        for (const t of ['input', 'change']) slider.dispatchEvent(new Event(t, { bubbles: true }));
        if (CUSTOM.arSize !== 80 || CUSTOM[cols] || CUSTOM[rows]) out.push('the size does not take over from the columns and rows');
      }
      $('[data-close]')?.click();
      setCustom((x) => Object.assign(x, was));
      S.source = 'none'; S.albums = [];
      return out;
    }).catch((e) => [e.message]);
    errs.push(...got);
    for (const e of errs.splice(before)) problems.push(`${name}, the artists' looks: ${e}`);
  }
  // Play songs like this: a queue from the song, and from the one playing without starting it again.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const was = S.settings.plex;
      S.settings.plex = { section_key: '1' };
      const song = (n) => ({ key: String(n), title: `Song ${n}`, artist: 'Artist', stream_url: `http://x/${n}`, codec: 'flac', duration: 200 });
      const real = window.__TAURI__.core.invoke;
      window.__TAURI__.core.invoke = (cmd, a) => (cmd === 'plex_songs_like' ? Promise.resolve({ songs: [Number(a.key), 11, 12].map(song), alike: true }) : real(cmd, a));
      const item = likeItem(song(1))[0];
      await playLike(song(1));
      const first = P.queue.map((t) => t.key).join();
      P.queue.push(song(5));
      P.idx = 1;
      const id = P.curId;
      const cur = curTrack();
      await playLike(cur);
      // A library folder's song, known by its file.
      const ratings = S.ratings;
      S.ratings = new Map([[pathKey('C:\\Music\\7.flac'), { key: '7', rating: 0 }]]);
      const file = { title: 'Song 7', local_path: 'C:\\Music\\7.flac' };
      const second = P.queue.map((t) => t.key).join();
      const same = curTrack() === cur && P.curId === id;
      if (likeItem(file).length) await playLike(file);
      S.ratings = ratings;
      const out = { label: item?.label, first, second, same, file: P.queue.map((t) => t.key).join() };
      window.__TAURI__.core.invoke = real;
      S.settings.plex = was;
      P.queue = [];
      P.idx = -1;
      renderDock();
      return out;
    }).catch((e) => ({ error: e.message }));
    if (got.label !== 'Play songs like this' || got.first !== '1,11,12' || got.second !== '11,11,12' || !got.same || got.file !== '7,11,12') errs.push(JSON.stringify(got));
    for (const e of errs.splice(before)) problems.push(`${name}, Play songs like this: ${e}`);
  }
  // The wide layout: only in a wide window on Windows, and everything in Edit layout: the parts moved
  // and hidden, colours, undo, and a look saved, used, and there after a restart.
  {
    const before = errs.length;
    const desk = await page.evaluate(() => document.documentElement.classList.contains('desk'));
    if (desk !== wide) errs.push(`the wide layout is ${desk ? 'on' : 'off'}`);
    if (wide) {
      const is = async (what, fn) => { if (!(await page.evaluate(fn))) errs.push(`Edit layout: ${what}`); };
      const tap = async (sel) => { await page.click(sel, { timeout: 5000 }).catch((e) => errs.push(`Edit layout: ${sel}: ${e.message.split('\n')[0]}`)); await page.waitForTimeout(80); };
      await page.evaluate(() => dkOpen());
      await page.waitForTimeout(300);
      await tap('[data-dkseg="panel"] [data-v="left"]');
      await tap('[data-dkseg="side"] [data-v="right"]');
      await tap('[data-dkseg="player"] [data-v="top"]');
      await is('the parts did not move', () => ['dk-side-r', 'dk-panel-l', 'dk-top'].every((c) => document.documentElement.classList.contains(c)));
      await tap('[data-dkseg="bar"] [data-v="black"]');
      await is('the player bar is not black', () => getComputedStyle(document.querySelector('#dock')).backgroundColor === 'rgb(0, 0, 0)');
      for (let i = 0; i < 4; i++) await tap('[data-dk="undo"]');
      await is('undo did not bring them back', () => !['dk-side-r', 'dk-panel-l', 'dk-top'].some((c) => document.documentElement.classList.contains(c)));
      await tap('[data-dktab="colours"]');
      await page.fill('[data-dkhex="bg"]', '#f0f0f0');
      await page.keyboard.press('Tab');
      await page.waitForTimeout(80);
      await is('the words do not read on the background picked', () => getComputedStyle(document.documentElement).getPropertyValue('--text').trim() === '#0b0b0c');
      await tap('[data-dktab="looks"]');
      await page.fill('.dk-name', 'Test');
      await tap('[data-dk="save"]');
      await page.evaluate(() => setCustom((c) => { c.colors = {}; }));
      await tap('[data-lkuse="0"]');
      await is('the saved look was not used', () => CUSTOM.colors.bg === '#f0f0f0');
      await page.evaluate(() => dkClose());
      await page.reload();
      await page.waitForTimeout(800);
      await is('the look was gone after a restart', () => LOOKS.length === 1 && CUSTOM.colors.bg === '#f0f0f0' && !document.querySelector('#dkEd'));
    }
    for (const e of errs.splice(before)) problems.push(`${name}, wide layout: ${e}`);
  }
  // Settings → Copy diagnostics (the clipboard may be refused here: it then shows them instead).
  {
    const before = errs.length;
    await page.evaluate(() => go('settings:diagnostics'));
    await page.waitForSelector('#stDiag');
    await page.click('#stDiag');
    await page.waitForTimeout(300);
    await page.evaluate(() => closeModal());
    await page.evaluate(() => go('settings:updates'));
    await page.waitForSelector('#stNotes');
    await page.click('#stNotes');
    await page.waitForSelector('.modal');
    await page.evaluate(() => closeModal());
    for (const e of errs.splice(before)) problems.push(`${name}, Copy diagnostics: ${e}`);
  }
  // Settings → Updates: a newer version is installed from here, or downloaded where that can't be done.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [], real = TAURI.core.invoke, asked = [];
      const wait = () => new Promise((r) => setTimeout(r, 50));
      let installs = true, fail = false;
      TAURI.core.invoke = (cmd, a) => {
        if (cmd === 'update_check') return Promise.resolve({ current: '1.0.0', latest: '9.9.9', newer: true, notes: 'New', page_url: 'p', download_url: 'https://d/setup.exe', installs });
        if (cmd === 'update_install') { asked.push(cmd); return fail ? Promise.reject('Songs are still being downloaded.') : new Promise((r) => { window.__done = r; }); }
        if (cmd === 'open_path') { asked.push(a.path); return Promise.resolve(); }
        return real(cmd, a);
      };
      const look = async () => { $('#stUpd').click(); await wait(); return $('#stUpdGet'); };
      const said = () => $('#toasts').textContent;
      try {
        let b = await look();
        if (b.textContent !== 'Install and restart') out.push(`the button says ${b.textContent}`);
        b.click(); b.click();
        await wait();
        window.__on.update({ payload: { version: '9.9.9', percent: 40 } });
        if (!said().includes('9.9.9: 40%')) out.push(`no progress: ${said()}`);
        window.__done(); await wait();
        if (!said().includes('Installing Plexora 9.9.9')) out.push(`not installing: ${said()}`);
        if (asked.join() !== 'update_install') out.push(`asked for ${asked}`);
        updAt.remove(); updAt = null; asked.length = 0;
        // The next start is still the old version (0.0.0-test): the installer is offered by hand, once.
        if (JSON.parse(localStorage.getItem('mh-update')).tried?.version !== '9.9.9') out.push('the try is not kept');
        $('#toasts').replaceChildren();
        await updCheckTried();
        if (!said().includes("9.9.9 wasn't installed")) out.push(`a failed update isn't told: ${said()}`);
        $('.toast-act').click(); await wait();
        if (asked.join() !== 'https://d/setup.exe') out.push(`by hand asked for ${asked}`);
        $('#toasts').replaceChildren(); asked.length = 0;
        await updCheckTried();
        if (said()) out.push(`told again: ${said()}`);
        // The new version is in: nothing to say.
        UPD.tried = { version: '0.0.0-test', url: 'x' };
        await updCheckTried();
        if (said() || UPD.tried) out.push(`told after an update that worked: ${said()}`);
        fail = true;
        (await look()).click(); await wait();
        if (!said().includes('still being downloaded')) out.push(`the failure isn't shown: ${said()}`);
        if (UPD.tried) out.push('a try that failed here is kept for the next start');
        $$('.toast-act').at(-1).click(); await wait();
        if (asked.join() !== 'update_install,https://d/setup.exe') out.push(`then asked for ${asked}`);
        installs = false; asked.length = 0;
        b = await look();
        if (b.textContent !== 'Download') out.push(`elsewhere the button says ${b.textContent}`);
        b.click(); await wait();
        if (asked.join() !== 'https://d/setup.exe') out.push(`elsewhere asked for ${asked}`);
      } finally { TAURI.core.invoke = real; $('#toasts').replaceChildren(); }
      return out;
    }).catch((e) => [e.message.split('\n')[0]]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, installing an update: ${e}`);
  }
  // Customize › Find a setting: every setting leads to its place, and Reset this section puts back only that section.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const wait = (ms) => new Promise((r) => setTimeout(r, ms));
      const out = [], was = structuredClone(CUSTOM);
      go('customize');
      if (!cuFind('accent').length) return ['accent finds nothing'];
      const box = document.querySelector('#secFind');
      box.value = 'share icons';
      box.dispatchEvent(new Event('input', { bubbles: true }));
      document.querySelector('#cuFound [data-found]')?.click();
      await wait(200);
      if (S.route !== 'customize:popups' || document.querySelector('.cu-here .k')?.textContent !== 'Share icons') out.push(`share icons led to ${S.route}, ${document.querySelector('.cu-here')?.textContent}`);
      if (cuAll().some((x) => !x.name)) out.push('a setting has no name');
      if (cuFind('no such setting').length) out.push('something was found for nothing');
      setCustom((x) => { x.accent = '#22c55e'; x.popSize = 'l'; });
      document.querySelector('#cuSecReset')?.click();
      if (CUSTOM.popSize !== 'm' || CUSTOM.accent !== '#22c55e') out.push('Reset this section put back the wrong things');
      if (document.querySelector('#cuSecReset')) out.push('Reset this section stays with nothing to put back');
      setCustom(() => { CUSTOM = was; });
      document.querySelector('#toasts').replaceChildren();
      return out;
    }).catch((e) => [e.message.split('\n')[0]]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, finding a setting: ${e}`);
  }
  // Customize › Home banner: which part shows is a slider, and the three places it was before still count.
  {
    const before = errs.length;
    await page.evaluate(() => { setCustom((x) => { x.banner = true; }); go('customize:banner'); });
    await page.fill('#cuBanPos', '20', { timeout: 5000 }).catch((e) => errs.push(e.message.split('\n')[0]));
    await page.waitForTimeout(150);
    if (!(await page.evaluate(() => CUSTOM.bannerPos === 20 && savedCustom().bannerPos === 20 && document.querySelector('#cuBanPv')?.textContent === '20%'))) errs.push('the slider is not kept');
    if (!(await page.evaluate(() => [['top', 0], ['center', 50], ['bottom', 100], [20, 20], [999, 100], [undefined, 50]].every(([was, is]) => loadCustom({ bannerPos: was }).bannerPos === is)))) errs.push('a place kept from before is read wrong');
    await page.evaluate(() => setCustom((x) => { x.banner = false; x.bannerPos = 50; }));
    for (const e of errs.splice(before)) problems.push(`${name}, the banner's place: ${e}`);
  }
  // Customize › Home banner › Paste a link: one that fails says so and can be tried again; one that
  // works is the banner.
  {
    const before = errs.length;
    await page.evaluate(() => {
      const png = Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=='), (c) => c.charCodeAt(0));
      const core = window.__TAURI__.core, was = core.invoke;
      core.invoke = (cmd, args) => (cmd !== 'link_media' ? was(cmd, args) : args.link.endsWith('.png')
        ? Promise.resolve(new Uint8Array([...new TextEncoder().encode('{"name":"a%20b.png","type":"image/png"}\n'), ...png]).buffer) : Promise.reject('Nothing there'));
      go('customize:banner');
    });
    await page.click('#cuBanLink', { timeout: 5000 }).catch((e) => errs.push(e.message.split('\n')[0]));
    await page.fill('#plkUrl', 'https://a.test/none').catch((e) => errs.push(e.message.split('\n')[0]));
    await page.click('#plkGo').catch((e) => errs.push(e.message.split('\n')[0]));
    await page.waitForTimeout(200);
    if (!(await page.evaluate(() => document.querySelector('.plk-say')?.textContent === 'Nothing there' && !document.querySelector('#plkGo').disabled))) errs.push('a link that fails does not say so');
    await page.fill('#plkUrl', 'https://a.test/a%20b.png').catch((e) => errs.push(e.message.split('\n')[0]));
    await page.keyboard.press('Enter');
    await page.waitForTimeout(500);
    if (!(await page.evaluate(() => !S.modal && CUSTOM.banner && BANNER.name === 'a b.png' && !!document.querySelector('.cu-ban-prev img')))) errs.push('the picture is not the banner');
    await page.evaluate(async () => { await bannerClear(); setCustom((x) => { x.banner = false; }); });
    for (const e of errs.splice(before)) problems.push(`${name}, a banner from a link: ${e}`);
  }
  // Cast to from a Plexora on a phone, which shuffles the queue itself: the button shows it, and the
  // songs play in the order they came. Pressed here, the phone hears of it and sends its order.
  {
    const before = errs.length;
    const is = async (what, fn) => { const r = await page.evaluate(fn); if (r !== true) errs.push(`${what} (${JSON.stringify(r)})`); };
    await page.evaluate(() => {
      window.__ctx = null;
      const core = window.__TAURI__.core, was = core.invoke;
      core.invoke = (cmd, args) => { if (cmd === 'remote_context') window.__ctx = args.ctx; return was(cmd, args); };
      window.__song = (n) => ({ key: String(n), title: `Song ${n}`, artist: 'A', album: 'B', duration: 200, stream_url: `http://a.test/${n}`, queue_item_id: String(900 + n) });
      window.__send = (payload) => window.__on.remote({ payload });
      __send({ cmd: 'playMedia', queue: { id: '7', version: 1 }, tracks: [1, 2, 3, 4].map(__song), start: 0, offset: 0, shuffle: false, repeat: 0 });
    });
    const lit = () => page.evaluate(() => document.querySelector('#pShuf')?.classList.contains('on'));
    if (await lit()) errs.push('shuffle is lit at first');
    await page.evaluate(() => __send({ cmd: 'queue', queue: { id: '7', version: 2 }, tracks: [1, 3, 4, 2].map(__song), shuffled: true }));
    if (!(await lit())) errs.push('shuffle turned on from the phone is not lit');
    await is('the phone\'s order is not kept', () => { const o = P.queue.map((t) => t.key).join(); return (o === '1,3,4,2' && !P.shuffle && __ctx.shuffle === true) || [o, P.shuffle, __ctx]; });
    await page.evaluate(() => toggleShuffle());
    if (await lit()) errs.push('shuffle turned off here is still lit');
    await is('the phone is not told it is off', () => __ctx.shuffle === false);
    await page.evaluate(() => toggleShuffle());
    if (!(await lit())) errs.push('shuffle turned on here is not lit');
    await page.evaluate(() => __send({ cmd: 'queue', queue: { id: '7', version: 3 }, tracks: [1, 4, 2, 3].map(__song), shuffled: true }));
    await is('the phone\'s order does not replace the one made here', () => shuffleOn() && !P.shuffle && P.queue[P.idx + 1].key === '4');
    await page.evaluate(() => __send({ cmd: 'setParameters', shuffle: '0' }));
    if (await lit()) errs.push('shuffle turned off by a controller is still lit');
    // Casting from here: shuffle and repeat changed on the player show here.
    await page.evaluate(() => { CAST.on = true; CAST.player = { id: 'x', name: 'X' }; CAST.session = 5; CAST.modes = null; CAST.modesUntil = 0; window.__on.cast({ payload: { session: 5, state: 'playing', shuffle: false, repeat: 0 } }); window.__on.cast({ payload: { session: 5, state: 'playing', shuffle: true, repeat: 2 } }); });
    await is('shuffle and repeat changed on the player do not show', () => P.shuffle && P.repeat === 'all');
    await page.evaluate(() => { CAST.on = false; CAST.player = null; CAST.session = 0; P.shuffle = false; P.repeat = 'off'; P.remote = null; renderDock(); });
    for (const e of errs.splice(before)) problems.push(`${name}, shuffle while casting: ${e}`);
  }
  // A smart playlist's rules are changed: the window opens with the ones it has, also ones that aren't among the choices.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [], core = window.__TAURI__.core, was = core.invoke, asked = [];
      const wait = (ms = 60) => new Promise((r) => setTimeout(r, ms));
      const is = (what, x) => { if (x !== true) out.push(`${what} (${JSON.stringify(x)})`); };
      const plexWas = S.settings.plex, genres = BROWSE.values.genre, lists = S.plexPlaylists;
      let title = 'Folk, 5 stars';
      const rules = { stars: 5, genre: '8', year_from: 0, year_to: 1999, played: 'idle', played_days: 60, plays: 0, added_days: 0, order: 'own', own_order: 'titleSort', limit: 75 };
      S.settings.plex = { server_url: 'http://x.test', section_key: '1' };
      BROWSE.values.genre = null;
      core.invoke = (cmd, a) => {
        if (cmd.startsWith('plex_smart') || cmd === 'plex_playlist_rename') asked.push([cmd, a]);
        if (cmd === 'plex_smart_rules') return a.key === '78' ? Promise.reject('It has other rules') : Promise.resolve({ ...rules });
        if (cmd === 'plex_smart_count') return Promise.resolve(12);
        if (cmd === 'plex_playlist_rename') { title = a.title; return Promise.resolve(null); }
        if (cmd === 'plex_browse_values') return Promise.resolve([{ key: '7', title: 'Pop' }, { key: '8', title: 'Folk' }]);
        if (cmd === 'plex_playlist_tracks') return Promise.resolve([]);
        if (cmd === 'plex_playlists') return Promise.resolve([{ key: '77', title, summary: '', count: 3, duration: 9, smart: true, art_url: '', updated: 0 }]);
        return was(cmd, a);
      };
      const now = () => ['smRate', 'smPlayed', 'smGenre', 'smFrom', 'smTo', 'smAdded', 'smLimit', 'smOrder'].map((id) => $(`#${id}`).value).join();
      const rate = async (v) => { $('#smRate').value = v; $('#smRate').dispatchEvent(new Event('input', { bubbles: true })); await wait(500); $('#smGo').click(); await wait(200); };
      try {
        await loadPlaylists();
        go('playlist:77'); await wait(200);
        $('#plMore').click(); await wait();
        [...$$('button')].find((b) => b.textContent.includes('Edit rules')).click(); await wait(200);
        is('the rules it has', now() === '5,idle:60,8,,1999,0,75,own' || now());
        is('said in words', $('#smPlayed').selectedOptions[0].textContent === 'Not in the last 60 days' && $('#smOrder').selectedOptions[0].textContent === 'As set in Plex');
        is('a name of its own stays', $('#smName').value === 'Folk, 5 stars');
        await rate('4');
        const sent = asked.find((x) => x[0] === 'plex_smart_change')?.[1];
        is('the new rules', !!sent && sent.key === '77' && Object.keys(rules).every((k) => sent.rules[k] === (k === 'stars' ? 4 : rules[k])) || sent);
        is('and only those', !asked.some((x) => x[0] === 'plex_playlist_rename' || x[0] === 'plex_smart_new') && !S.modal);
        // One named after its rules is named after the new ones.
        title = 'Folk, Up to 1999, 5 stars, Not played lately';
        await smartEdit({ key: '77', title }); await wait();
        is('no name of its own', $('#smName').value === '');
        await rate('0');
        is('named after the new rules', title === 'Folk, Up to 1999, Not played lately' || title);
        await smartEdit({ key: '78', title: 'Theirs' });
        is('one with other rules says so', !S.modal && $('#toasts').textContent.includes('It has other rules'));
        smartNew(); await wait();
        is('a new one starts with none', now() === '0,,,,,0,100,random' || now());
        closeModal();
      } catch (e) { out.push(String(e.stack || e)); }
      core.invoke = was; S.settings.plex = plexWas; BROWSE.values.genre = genres; S.plexPlaylists = lists;
      $('#toasts').innerHTML = '';
      go('home'); await wait();
      return out;
    });
    for (const x of got) problems.push(`${name}, smart playlist rules: ${x}`);
    for (const e of errs.splice(before)) problems.push(`${name}, smart playlist rules: ${e}`);
  }
  // A deleted playlist is brought back: from Undo and from the list of them, with its ♥, pin and mixing.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [];
      const is = (what, ok) => { if (!ok) out.push(what); };
      const wait = (ms) => new Promise((ok) => setTimeout(ok, ms));
      const { core } = window.__TAURI__;
      const was = core.invoke;
      const keep = [S.settings, MIX.lists, PINS.list, FAVS.pl, S.plexPlaylists];
      const pl = (key) => ({ key, title: 'Road', summary: '', count: 3, duration: 9, smart: false, art_url: '', updated: 0 });
      let key = '77', gone = null, missing = 0, fail = false, page = null;
      core.invoke = (cmd, a) => {
        if (cmd === 'plex_playlists') return Promise.resolve(gone ? [] : [pl(key)]);
        if (cmd === 'plex_playlist_delete') { page = a.page; gone = { id: 'x1', key: a.key, title: 'Road', count: 3, smart: false, at: 1, days_left: 30 }; return Promise.resolve(null); }
        if (cmd === 'plex_deleted_playlists') return Promise.resolve(gone ? [gone] : []);
        if (cmd === 'plex_playlist_bring_back') {
          if (fail || a.id !== 'x1') return Promise.reject('No');
          const old_key = key;
          key = String(+key + 1);
          gone = null;
          return Promise.resolve({ key, old_key, title: 'Road', missing, cover: true, page });
        }
        return was(cmd, a);
      };
      const toastOf = (s) => $$('#toasts .toast').find((t) => t.textContent.includes(s));
      try {
        S.settings = { ...S.settings, plex: { ...S.settings.plex, server_url: 'http://plex.test' } };
        FAVS.pl = ['5', '77', '6'];
        PINS.list = [{ t: 'playlist', id: '77', name: 'Road', sub: '', icon: '' }, { t: 'artist', id: 'A', name: 'A', sub: '', icon: '' }];
        MIX.lists = { 77: { on: true, own: { '1>2': { style: 'cut' } } } };
        await loadPlaylists();
        go('playlists');
        is('nothing deleted yet', !$('#plGone'));
        const del = async () => { deletePlaylist(S.plexPlaylists[0]); $('#plDelGo').click(); await wait(50); };
        await del();
        is('it goes', !S.plexPlaylists.length && FAVS.pl.join() === '5,6' && PINS.list.length === 1 && $('#plGone'));
        toastOf('Deleted "Road"').querySelector('button').click();
        await wait(50);
        is('Undo brings it back', S.plexPlaylists[0]?.key === '78' && !$('#plGone') && $('[data-pl="78"]'));
        is('with its favourite, pin and mixing', FAVS.pl.join() === '5,78,6' && PINS.list[0].id === '78' && mixOn('78') && !MIX.lists['77'] && MIX.lists['78'].own['1>2'].style === 'cut');
        await del();
        fail = true;
        $('#plGone').click();
        await wait(50);
        $('[data-back]').click();
        await wait(50);
        is('when Plex fails, it can be tried again', S.modal && !$('[data-back]').disabled && !S.plexPlaylists.length);
        fail = false;
        missing = 2;
        $('[data-back]').click();
        await wait(50);
        is('brought back from the list', S.plexPlaylists[0]?.key === '79' && !S.modal);
        is('it says what is missing', toastOf(`"Road" is back, but 2 songs aren't in your library any more.`));
      } catch (e) { out.push(e.stack || String(e)); }
      core.invoke = was;
      [S.settings, MIX.lists, PINS.list, FAVS.pl, S.plexPlaylists] = keep;
      DELETED.list = [];
      mixesKeep(); pinsSave(); favSave();
      closeModal();
      $$('#toasts .toast').forEach((t) => t.click());
      go('home');
      return out;
    });
    for (const x of got) problems.push(`${name}, deleted playlists: ${x}`);
    for (const e of errs.splice(before)) problems.push(`${name}, deleted playlists: ${e}`);
  }
  // A playlist built song by song: each song repeats until it's added or skipped, the playlist is made
  // with the first one added, and what was playing is back at the end.
  {
    const before = errs.length;
    const got = await page.evaluate(async () => {
      const out = [], core = window.__TAURI__.core, was = core.invoke, asked = [];
      const wait = (ms = 60) => new Promise((r) => setTimeout(r, ms));
      const is = (what, x) => { if (x !== true) out.push(`${what} (${JSON.stringify(x)})`); };
      const song = (n) => ({ key: String(n), title: `Song ${n}`, artist: `Artist ${n}`, album: 'B', duration: 200, stream_url: `http://a.test/${n}`, transcode_url: '', art_url: '' });
      const plexWas = S.settings.plex;
      let fail = false;
      S.settings.plex = { server_url: 'http://x.test', section_key: '1' };
      core.invoke = (cmd, a) => {
        if (cmd.startsWith('plex_playlist')) asked.push([cmd, a]);
        if (cmd === 'plex_songs_like') { asked.push([cmd, a]); return Promise.resolve({ alike: a.key === '1', songs: [song(+a.key), ...(a.key === '1' ? [2, 3, 4] : a.key === '9' ? [] : [5]).filter((n) => !a.not.includes(String(n))).map(song)] }); }
        if (cmd === 'plex_playlist_from') return fail ? Promise.reject('No') : Promise.resolve('77');
        if (cmd === 'plex_playlist_add') return Promise.resolve(null);
        if (cmd === 'plex_playlist_tracks') return Promise.resolve([]);
        if (cmd === 'plex_playlists') return Promise.resolve([{ key: '77', title: 'Songs like Song 1', summary: '', count: 3, duration: 9, smart: false, art_url: '', updated: 0 }]);
        return was(cmd, a);
      };
      try {
        playTracks([song(20), song(21)], 1, false);
        const kept = localStorage.getItem('mh-queue');
        S.tracks = [song(1)];
        buildPick(); await wait();
        $('[data-as="0"]').click(); await wait();
        is('the name', $('#sbName').value === 'Songs like Song 1');
        $('#sbGo').click(); await wait();
        const first = curTrack().key;
        is('a song like it repeats', ['2', '3', '4'].includes(first) && P.repeat === 'one' && P.queue.length === 1);
        is('in the full-screen player', NP.open && !S.modal && $('#sbnSay').textContent === 'Starts with “Song 1”');
        is('named at the top', $('#np .np-for').textContent === 'Songs like Song 1New playlist');
        is('the queue from before is still the one kept', localStorage.getItem('mh-queue') === kept);
        const id = P.curId;
        nextTrack(false); await wait();
        is('Next only starts it again', curTrack().key === first && P.curId !== id);
        $('#sbnNo').click(); await wait(400);
        const second = curTrack().key;
        is('skipped, and nothing made yet', second !== first && !asked.some((x) => x[0] === 'plex_playlist_from'));
        // Undone, it's back, and the one that was on comes after it.
        const likes = asked.length;
        $('#sbnUndo').click(); await wait();
        is('a skip undone', curTrack().key === first && P.repeat === 'one' && $('#sbnUndo').hidden && !$('#sbnYes').disabled);
        $('#sbnNo').click(); await wait(400);
        is('then the one that was on', curTrack().key === second && asked.length === likes);
        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'z', ctrlKey: true, bubbles: true })); await wait();
        is('undone with Ctrl+Z', curTrack().key === first);
        $('#sbnNo').click(); await wait(400);
        fail = true;
        $('#sbnYes').click(); await wait(400);
        is('one that could not be added stays', curTrack().key === second && !$('#sbnYes').disabled);
        fail = false;
        $('#sbnYes').click(); await wait(400);
        is('made with both songs', asked.findLast((x) => x[0] === 'plex_playlist_from')[1].keys.join() === `1,${second}` && $('#sbnSay').textContent === '2 songs in the playlist');
        const third = curTrack().key;
        is('the third is another', ![first, second].includes(third));
        modal('Another', ''); closeModal();
        is('a window over it does not end it', !!BUILD.on);
        is('nothing below the player', getComputedStyle($('#npQ')).display === 'none' && !$('.np-tabs')?.offsetHeight);
        is('no Guest DJ', !$('#npDj') && !$('#np [data-np="dj"]'));
        is('the two added', $$('#sbnKept span').length === 2);
        // The cover follows a drag: too short is nothing, to the right adds the song.
        const drag = async (el, by) => {
          const r = el.getBoundingClientRect(), x = r.left + r.width / 2, y = r.top + r.height / 3;
          const send = (type, dx) => el.dispatchEvent(new PointerEvent(type, { bubbles: true, pointerId: 7, pointerType: 'mouse', button: 0, clientX: x + dx, clientY: y }));
          send('pointerdown', 0);
          for (let i = 1; i <= 5; i++) { send('pointermove', (by * i) / 5); await wait(20); }
          await wait(120);
          send('pointermove', by);
          send('pointerup', by);
          await wait(400);
        };
        await drag($('#np .np-art'), $('#np .np-art').clientWidth * 0.2);
        is('a short drag did nothing', curTrack().key === third && !$('#np .np-art').style.transform);
        await drag($('#np .np-art'), $('#np .np-art').clientWidth * 0.5);
        is('added', asked.findLast((x) => x[0] === 'plex_playlist_add')[1].trackKey === third && $('#sbnSay').textContent === '3 songs in the playlist');
        is('then songs like those added', curTrack().key === '5');
        // And the play button, slid to the left, skips it.
        await drag($('#npPlay'), -$('#sbnTrack').clientWidth * 0.35);
        is('until there are none', $('#sbnSay').textContent.includes('no more songs') && $('#sbnNo').disabled && $('#sbnYes').disabled);
        // Of the two skipped, the last is back first; then the other, after a song was added in between.
        $('#sbnUndo').click(); await wait();
        is('back when there are no more', curTrack().key === '5' && !P.audio.paused && !$('#sbnYes').disabled && $('#sbnWhat').textContent === 'Adding to');
        $('#sbnUndo').click(); await wait();
        is('and the one before it', curTrack().key === first && $('#sbnUndo').hidden);
        $('#sbnNo').click(); await wait(400);
        is('the last one again', curTrack().key === '5');
        $('#sbnDone').click(); await wait(200);
        is('its page opens', S.route === 'playlist:77' && !NP.open);
        is('what was playing is back', P.queue.map((t) => t.key).join() === '20,21' && P.idx === 1 && P.repeat === 'off' && P.idle && !BUILD.on);
        // More for a playlist that's there already: like its songs, and none of those.
        asked.length = 0;
        buildStart(song(1), 'Mine', { key: '88', title: 'Mine', art_url: 'data:,mine' }, [song(1), song(2), song(9)]); await wait();
        const more = curTrack().key;
        is('its own songs are not tried', ['3', '4', '5'].includes(more) && $('#sbnSay').textContent === '3 songs in the playlist');
        is('with its cover', $('#sbnPic img')?.getAttribute('src') === 'data:,mine');
        is('that one named at the top', $('#np .np-for').textContent === 'MineAdding to');
        is('likes of all of them', asked.filter((x) => x[0] === 'plex_songs_like').map((x) => x[1].key).sort().join() === '1,2,9');
        $('#sbnYes').click(); await wait(400);
        is('added to that one', !asked.some((x) => x[0] === 'plex_playlist_from') && asked.findLast((x) => x[0] === 'plex_playlist_add')[1].key === '88' && $('#sbnSay').textContent === '4 songs in the playlist');
        // Put away, it goes on in the player bar, and it's there again when the player is.
        const last = curTrack().key;
        closeNowPlaying(); await wait(400);
        go('playlists'); await wait();
        is('it goes on in the bar', !!BUILD.on && !NP.open && curTrack().key === last && P.repeat === 'one');
        openNowPlaying(); await wait();
        is('and is back with the player', $('#sbnSay').textContent === '4 songs in the playlist' && !$('#sbnYes').disabled);
        $('#sbnDone').click(); await wait(200);
        is('and its page opens', S.route === 'playlist:88' && $('#toasts').textContent.includes('Added 1 song to Mine'));
        // Something else played meanwhile goes on, and nothing added is no playlist.
        asked.length = 0;
        buildStart(song(1), 'None'); await wait();
        playTracks([song(30), song(31)], 0, false);
        P.audio.dispatchEvent(new Event('timeupdate')); await wait();
        is('other music goes on', curTrack().key === '30' && P.repeat === 'off' && !BUILD.on && !S.modal && !asked.some((x) => x[0] === 'plex_playlist_from'));
      } finally { core.invoke = was; S.settings.plex = plexWas; S.tracks = null; closeModal(); stopAll(); $('#toasts').replaceChildren(); }
      return out;
    }).catch((e) => [e.message.split('\n')[0]]);
    for (const e of [...got, ...errs.splice(before)]) problems.push(`${name}, a playlist song by song: ${e}`);
  }
  // Downloads: an album from its page (the quality asked first), a song asked for meanwhile waits its
  // turn, and the Downloads page lists both. A music link pasted opens; another link doesn't. And the
  // mini player is told what's playing.
  if (!phone) {
    const before = errs.length;
    const is = async (what, fn) => { if (!(await page.evaluate(fn))) errs.push(what); };
    await page.evaluate(() => {
      const core = window.__TAURI__.core, was = core.invoke;
      const song = (n) => ({ key: String(n), title: `Song ${n}`, artist: 'Artist', album: 'Album', album_key: '50', track: n, disc: 1, duration: 200, codec: 'flac', art_url: '', stream_url: 'http://x.test/a', transcode_url: '' });
      window.__dl = []; window.__kept = []; window.__links = []; window.__told = [];
      core.invoke = (cmd, args) => {
        if (cmd === 'plex_album_tracks') return Promise.resolve([song(1), song(2)]);
        if (cmd === 'offline_state') return Promise.resolve({ files: window.__kept.length ? { 1: 'C:\\1.flac', 2: 'C:\\2.flac' } : {}, playlists: window.__kept, size: 5, busy: '' });
        if (cmd === 'offline_download') return new Promise((done) => window.__dl.push({ args, done: () => { window.__kept.push({ key: args.key, title: args.title, artist: args.artist, art_url: '', quality: args.quality, count: 1, saved: 1, size: 5, complete: true }); done({ downloaded: 1, kept: 0, failed: 0, gone: 0, error: '', cancelled: false, bytes: 5 }); } }));
        if (cmd === 'share_open') { window.__links.push(args.link); return Promise.reject('Nothing there'); }
        return was(cmd, args);
      };
      window.__TAURI__.event.emit = (n, p) => { window.__told.push([n, p]); return Promise.resolve(); };
      S.source = 'plex';
      S.settings.plex = { server_url: 'http://x.test', section_key: '1' };
      go('album:plex:50');
    });
    await page.waitForTimeout(200);
    const tap = async (sel) => { await page.click(sel, { timeout: 5000 }).catch((e) => errs.push(`${sel}: ${e.message.split('\n')[0]}`)); await page.waitForTimeout(80); };
    await tap('#plDl');
    await tap('.ctx-menu button:has-text("MP3 320")');
    await is('the album is not downloading', () => window.__dl.length === 1 && window.__dl[0].args.key === 'album:plex:50' && window.__dl[0].args.quality === 'mp3');
    await tap('#alSongs [data-more="1"]');
    await tap('.ctx-menu button:has-text("Download…")');
    await tap('.ctx-menu button:has-text("Original quality")');
    await is('the song does not wait for the album', () => window.__dl.length === 1 && OFF.queue.length === 1);
    await page.evaluate(() => window.__dl[0].done());
    await page.waitForTimeout(150);
    await is('the song does not download next', () => window.__dl[1]?.args.key === 'song:2' && !OFF.queue.length);
    await is('the songs on this device are not marked', () => document.querySelectorAll('#alSongs .dl-mark').length === 2);
    await page.evaluate(() => { window.__dl[1].done(); go('browse:downloaded'); });
    await page.waitForTimeout(200);
    await is('the Downloads page does not list both', () => !!document.querySelector('[data-route="album:plex:50"]') && !!document.querySelector('[data-dlplay="song:2"]'));
    const paste = (text) => page.evaluate((t) => { const d = new DataTransfer(); d.setData('text', t); document.body.dispatchEvent(new ClipboardEvent('paste', { clipboardData: d, bubbles: true, cancelable: true })); }, text);
    await paste('https://example.com/track/1');
    await is('a link that is not to music opened', () => !S.modal && !window.__links.length);
    await paste('Listen: https://open.spotify.com/track/abc?si=1');
    await is('a pasted music link did not open', () => !!S.modal && window.__links[0] === 'https://open.spotify.com/track/abc?si=1');
    await page.evaluate(() => { closeModal(); document.querySelector('#toasts').innerHTML = ''; go('search'); });
    await tap('#srLink');
    await page.fill('#lkUrl', 'https://youtu.be/abc', { timeout: 5000 }).catch((e) => errs.push(e.message.split('\n')[0]));
    await page.keyboard.press('Enter');
    await is('Open a link did not open it', () => window.__links[1] === 'https://youtu.be/abc');
    await page.evaluate(() => { closeModal(); MINIWIN.on = true; playTracks([{ key: '1', title: 'Song 1', artist: 'Artist', duration: 200, stream_url: 'http://x.test/a', codec: 'flac' }], 0, false); });
    await page.waitForTimeout(150);
    await is('the mini player is not told what is playing', () => window.__told.some(([n, p]) => n === 'mini-state' && p.title === 'Song 1' && p.playing));
    // Keeping Plexora by the clock: saved, and its icon is told what's playing, also without the mini player.
    await page.evaluate(() => {
      const core = window.__TAURI__.core, was = core.invoke;
      core.invoke = (cmd, args) => (cmd === 'save_settings' ? Promise.resolve(args.settings) : was(cmd, args));
      MINIWIN.on = false; window.__told.length = 0; miniTell(true); go('settings:playback');
    });
    await page.waitForTimeout(200);
    await is('the icon by the clock is told while it is off', () => !window.__told.length && !document.querySelector('#stTray').checked);
    await tap('#stTray');
    await is('the icon by the clock is not told what is playing', () => S.settings.close_to_tray === true && window.__told.some(([n, p]) => n === 'mini-state' && p.title === 'Song 1'));
    // The server stops answering: the song waits, says so once, and nothing is skipped; given up, Play picks it up.
    await page.evaluate(() => {
      document.querySelector('#toasts').innerHTML = '';
      playTracks([1, 2].map((n) => ({ key: `${n}`, title: `Song ${n}`, artist: 'Artist', duration: 200, stream_url: `http://x.test/${n}`, codec: 'flac' })), 0, false);
      window.__say = (state, more) => window.__on.player({ payload: { id: P.curId, state, pos: 42, dur: 200, lost: false, error: '', ...more } });
      window.__say('playing');
      window.__say('loading', { lost: true });
    });
    await page.waitForTimeout(3300);
    await is('a dropout is not said, or the song does not stay', () => document.querySelector('#toasts').textContent.includes('carries on when') && P.idx === 0 && !P.audio.paused && P.audio.currentTime === 42);
    await page.evaluate(() => { window.__say('playing'); window.__say('error', { lost: true, error: 'x' }); });
    await page.waitForTimeout(1200);
    await is('a song given up for want of the server is skipped', () => P.idx === 0 && P.audio.paused);
    await is('Play does not pick it up where it was', () => { togglePlay(); return P.idx === 0 && !P.audio.paused && P.audio.s.pos === 42; });
    // With downloaded songs to come, it goes on to those instead: 2, 4 and 5 are on this device.
    const on = (k) => `curTrack().key === '${k}' && !P.audio.paused`;
    await page.evaluate(() => {
      document.querySelector('#toasts').innerHTML = '';
      AWAY.since = 0; AWAY.said = AWAY.saidSkip = false;
      window.__files = OFF.files;
      OFF.files = new Map(['2', '4', '5'].map((k) => [k, `C:\\${k}.flac`]));
      window.__list = (shuffle) => playTracks([1, 2, 3, 4, 5, 6].map((n) => ({ key: `${n}`, title: `Song ${n}`, artist: 'Artist', duration: 200, stream_url: `http://x.test/${n}`, codec: 'flac' })), 0, shuffle);
      window.__list(false);
      window.__say('loading', { pos: 0, lost: true });
    });
    await is('a song is passed over at once', `${on(1)} && AWAY.since > 0`);
    await page.evaluate(() => { AWAY.since -= 9000; P.audio.play(); });
    await is('the next downloaded song does not play', `${on(2)} && !P.back.length && document.querySelector('#toasts').textContent.includes('Only downloaded songs')`);
    await page.evaluate(() => window.__say('playing', { pos: 100, next_lost: true }));
    await is('the song after it is given up too soon', () => P.next.track.key === '3');
    await page.evaluate(() => window.__say('playing', { pos: 175, next_lost: true }));
    await is('a downloaded song is not lined up', () => P.next.track.key === '4');
    await page.evaluate(() => window.__say('playing', { id: P.next.id, pos: 1, ready: true }));
    await is('it does not follow', `${on(4)} && P.back.map((t) => t.key).join() === '2' && P.next.track.key === '5' && AWAY.since > 0`);
    await page.evaluate(() => { window.__say('playing', { id: P.next.id, pos: 1, next_lost: true }); nextTrack(false); });
    await is('the last one is left though nothing after it is here', on(6));
    await page.evaluate(() => window.__say('loading', { pos: 0, lost: true }));
    await is('it does not wait at the end', `${on(6)} && AWAY.timer > 0`);
    await page.evaluate(() => window.__say('playing', { pos: 1 }));
    await is('the server is not seen to be back', () => !AWAY.since);
    // Shuffled, and with a song that repeats.
    await page.evaluate(() => { window.__list(true); P.idx = 0; P.order = [3, 5, 2, 4].map((n) => P.queue[n - 1]); window.__say('loading', { pos: 0, lost: true }); AWAY.since -= 9000; P.audio.play(); });
    await is('the shuffle order is not kept to', `${on(5)} && P.order.map((t) => t.key).join() === '2,4'`);
    await page.evaluate(() => { window.__list(false); P.shuffle = false; P.repeat = 'one'; window.__say('loading', { pos: 0, lost: true }); AWAY.since -= 9000; P.audio.play(); });
    await is('a song that repeats is passed over', on(1));
    await page.evaluate(() => { P.repeat = 'off'; OFF.files = window.__files; AWAY.since = 0; });
    await is('the player bar has no Mini player button', () => !!document.querySelector('#pMini'));
    for (const e of errs.splice(before)) problems.push(`${name}, downloads, links and the mini player: ${e}`);
  }
  for (const e of errs) problems.push(`${name}, at start: ${e}`);
  for (const e of await page.evaluate(() => window.__errs)) problems.push(`${name}: ${e}`);
  for (const c of await page.evaluate(() => [...window.__cmds])) {
    if (!COMMANDS.has(c)) problems.push(`${name}: the page called '${c}', which the app doesn't have`);
  }
  console.log(`${name}: ${ROUTES.length + (phone ? 0 : DESKTOP_ONLY.length)} pages opened`);
  await ctx.close();
}
// The mini player's own page (mini.html): shows what it's told, and sends what's pressed.
{
  const page = await browser.newPage({ viewport: { width: 400, height: 96 } });
  page.on('pageerror', (e) => problems.push(`mini player: ${e.stack || e.message}`));
  await page.route(`${ORIGIN}/**`, (route) => {
    const file = join(ui, new URL(route.request().url()).pathname);
    if (!existsSync(file)) return route.fulfill({ status: 404, body: 'not found' });
    route.fulfill({ status: 200, contentType: TYPES[extname(file)] || 'application/octet-stream', body: readFileSync(file) });
  });
  await page.addInitScript(() => {
    window.__sent = [];
    window.__TAURI__ = {
      core: { invoke: (cmd) => { window.__sent.push(cmd); return Promise.resolve(); } },
      event: { listen: (n, f) => { window.__state = f; return Promise.resolve(() => {}); }, emit: (n, p) => { window.__sent.push(p?.action || n); return Promise.resolve(); } },
      window: { getCurrentWindow: () => ({ startDragging: () => window.__sent.push('drag') }) },
    };
  });
  await page.goto(`${ORIGIN}/mini.html`);
  await page.evaluate(() => window.__state({ payload: { title: 'A song', artist: 'Someone', art: '', playing: true, canLike: true, liked: false, pos: 50, dur: 200 } }));
  for (const b of ['prev', 'play', 'next', 'like', 'open']) await page.click(`#${b}`, { timeout: 5000 }).catch((e) => problems.push(`mini player: ${e.message.split('\n')[0]}`));
  await page.click('#title');
  await page.click('#seek', { position: { x: 180, y: 5 } });
  const got = await page.evaluate(() => [document.querySelector('#title').textContent, window.__sent.join()]);
  if (got[0] !== 'A song' || got[1] !== 'mini-hello,previous,toggle,next,like,mini_close,drag,seek') problems.push(`mini player: ${got.join(' | ')}`);
}
await browser.close();

if (problems.length) {
  console.error(`\nPage check failed (${problems.length}):\n- ${problems.join('\n- ')}`);
  process.exit(1);
}
console.log('Page check passed.');
