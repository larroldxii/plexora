// Page check: loads Plexora's real page (ui/) in Edge with a stand-in for the Rust side, as on
// Windows and as on an Android phone, opens each page that needs no particular album or playlist,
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
    event: { listen: () => Promise.resolve(() => {}) },
  };`;

// Pages that open without an album, artist, playlist or device to show.
const ROUTES = ['home', 'albums', 'artists', 'tracks', 'playlists', 'search', 'plex', 'settings',
  ...['playback', 'songs', 'remote', 'spotify', 'updates', 'diagnostics'].map((x) => `settings:${x}`), 'customize',
  ...['colours', 'player', 'buttons', 'navigation', 'bars', 'banner', 'home', 'library', 'pages'].map((x) => `customize:${x}`), 'friends', 'stats', 'recap', 'eq'];
const DESKTOP_ONLY = ['library', 'import', 'cleanup', 'settings:library', 'settings:devices'];

const browser = await chromium.launch({ channel: 'msedge', headless: true });
for (const phone of [false, true]) {
  const name = phone ? 'phone' : 'desktop';
  const ctx = await browser.newContext(phone
    ? { viewport: { width: 412, height: 915 }, userAgent: 'Mozilla/5.0 (Linux; Android 16; SM-F966U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36', isMobile: true, hasTouch: true }
    : { viewport: { width: 1320, height: 860 } });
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
