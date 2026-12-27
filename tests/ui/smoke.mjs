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
const jsFiles = readFileSync(join(ui, 'index.html'), 'utf8').match(/js\/[\w-]+\.js/g);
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
  ...['playback', 'songs', 'remote', 'spotify', 'updates', 'diagnostics'].map((x) => `settings:${x}`), 'customize',
  ...['layout', 'colours', 'player', 'buttons', 'navigation', 'bars', 'banner', 'home', 'library', 'pages'].map((x) => `customize:${x}`), 'friends', 'wishlist', 'stats', 'recap', 'eq', ...['recent', 'most', 'rated'].map((x) => `browse:${x}`)];
const DESKTOP_ONLY = ['library', 'import', 'cleanup', 'settings:library', 'settings:devices'];

const browser = await chromium.launch({ channel: 'msedge', headless: true });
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
  for (const e of errs) problems.push(`${name}, at start: ${e}`);
  for (const e of await page.evaluate(() => window.__errs)) problems.push(`${name}: ${e}`);
  for (const c of await page.evaluate(() => [...window.__cmds])) {
    if (!COMMANDS.has(c)) problems.push(`${name}: the page called '${c}', which the app doesn't have`);
  }
  console.log(`${name}: ${ROUTES.length + (phone ? 0 : DESKTOP_ONLY.length)} pages opened`);
  await ctx.close();
}
await browser.close();

if (problems.length) {
  console.error(`\nPage check failed (${problems.length}):\n- ${problems.join('\n- ')}`);
  process.exit(1);
}
console.log('Page check passed.');
