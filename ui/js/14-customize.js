'use strict';
/* Plexora's page, part 14 of 16 (index.html loads them in order): Customize. */
/* =====================================================================
   CUSTOMIZE: the look and layout (CUSTOM, near the top), changed live
   ===================================================================== */
const ACCENTS = [['#2f6fed', 'Blue'], ['#8b5cf6', 'Purple'], ['#d946ef', 'Magenta'], ['#ec4899', 'Pink'], ['#ef4444', 'Red'], ['#f97316', 'Orange'],
  ['#eab308', 'Yellow'], ['#22c55e', 'Green'], ['#14b8a6', 'Teal'], ['#06b6d4', 'Cyan'], ['#64748b', 'Slate']];
// [id, icon, label, Windows only]
const NAV_ENTRIES = [['library', 'library', 'Browse (genres, years, moods, downloads...)'], ['albums', 'album', 'Albums'], ['artists', 'artist', 'Artists'], ['tracks', 'tracks', 'Tracks'], ['wishlist', 'bookmark', 'Wishlist'], ['playlists', 'playlist', 'Playlists'],
  ['devices', 'device', 'Devices', true], ['import', 'import', 'Import', true], ['cleanup', 'cleanup', 'Cleanup', true], ['friends', 'users', 'Friends'], ['stats', 'chart', 'Your stats'], ['plex', 'plex', 'Plex']];
const npShown = (x) => NP_ITEMS[x.id] && !(IS_ANDROID && NP_ITEMS[x.id].desktop);
// Change the customizations, save them and show the result everywhere. `focus`: a button to focus
// once the page is redrawn (so the arrow keys' place isn't lost).
function setCustom(mutate, focus = '') {
  dkNote(); // (Undo, while the layout's being edited)
  mutate(CUSTOM);
  saveCustom();
  applyCustom();
  glassTint();
  renderNav();
  renderNow();
  dkRefresh();
  arRefresh();
  if (NP.open) renderNowPlaying();
  if (onCustomize()) {
    drawCustomize();
    if (focus) $(focus)?.focus();
  }
}
// Move an entry of a list one place up (-1) or down (1), past entries that aren't shown here.
function moveEntry(list, id, dir, shown = () => true) {
  const i = list.findIndex((x) => x.id === id);
  let j = i + dir;
  while (j >= 0 && j < list.length && !shown(list[j])) j += dir;
  if (i >= 0 && j >= 0 && j < list.length) [list[i], list[j]] = [list[j], list[i]];
}
// The page's sections (secHtml): [id, icon, name, what's in it, Windows only, the heading it's under].
const CU_SECTIONS = [
  ['colours', 'palette', 'Colours', 'Accent, background, glass bars, and a colour for each part', false, 'Look'],
  ['looks', 'stack', 'Saved looks', 'Keep how everything looks under a name, and switch', false, 'Look'],
  ['popups', 'levels', 'Pop-ups', 'How menus, Add to playlist and Share look and open', false, 'Look'],
  ['layout', 'layout', 'Wide layout', 'Where the menu, panel and player go in a wide window', true, 'Getting around'],
  ['navigation', 'menu', 'Menu and bottom bar', 'Which one, the pages in each, and the start page', false, 'Getting around'],
  ['mini', 'play', 'Mini player', 'Its buttons, and what a tap does', false, 'Player'],
  ['player', 'expand', 'Full-screen player', 'Its colour, the tabs, and more room for lyrics', false, 'Player'],
  ['buttons', 'grid', 'Player buttons', 'Where each one goes, and their order', false, 'Player'],
  ['banner', 'image', 'Home banner', 'Your own picture or video, and its height', false, 'Pages'],
  ['home', 'home', 'Home sections', 'What shows on Home, its order and layout', false, 'Pages'],
  ['library', 'library', 'Library and artists', 'Cover size, the Artists page, and the Library tiles', false, 'Pages'],
  ['pages', 'album', 'Albums and playlists', 'Their background, and the glass behind the songs', false, 'Pages'],
];
// What each section sets in CUSTOM, for Reset this section.
const CU_KEYS = {
  colours: ['accent', 'base', 'colors', 'glass', 'glassTint'],
  popups: Object.keys(CUSTOM_DEFAULTS).filter((k) => /^pop[A-Z]/.test(k)),
  navigation: ['navStyle', 'barShape', 'barSize', 'barLabels', 'bar', 'nav', 'start'],
  mini: ['miniBtns', 'miniTap', 'miniCast', 'miniSleep', 'playBtn'],
  player: ['npColor', 'npTabs', 'lyrTuck'],
  buttons: ['np'],
  banner: ['banner', 'bannerH', 'bannerPos'],
  home: ['home'],
  library: ['covers', 'libView', 'arView', 'arSize', ...Object.keys(AR_MAX), 'libHero', 'lib'],
  pages: ['plBg', 'songsGlass', 'plGlass'],
};
// (black, for the wide layout's player bar, is one of its colours)
const cuChanged = (sec) => (CU_KEYS[sec] || []).some((k) => JSON.stringify(CUSTOM[k]) !== JSON.stringify(CUSTOM_DEFAULTS[k])) || (sec === 'colours' && CUSTOM.desk.bar !== 'art');
function cuReset(sec) {
  const before = structuredClone(CUSTOM);
  setCustom((x) => {
    for (const k of CU_KEYS[sec]) x[k] = structuredClone(CUSTOM_DEFAULTS[k]);
    if (sec === 'colours') x.desk.bar = 'art';
  });
  toast(`${CU_SECTIONS.find(([id]) => id === sec)[2]}: back to how it came.`, 'ok', 8000, { label: 'Undo', run: () => setCustom(() => { CUSTOM = before; }) });
}
const MINI_BTNS = [['next', 'Play, next'], ['both', 'Previous, play, next'], ['play', 'Play'], ['none', 'No buttons']];
const NP_COLOURS = [['cover', 'Cover'], ['accent', 'Accent'], ['plain', 'Plain'], ['black', 'Black']];
const BASES = [['dark', 'Dark'], ['black', 'Black'], ['dim', 'Dim'], ['tint', 'Tinted']];
const POP_LAYOUTS = [['list', 'List'], ['quick', 'Quick row'], ['two', 'Two columns'], ['song', 'Song on top'], ['bubble', 'Bubble'], ['strip', 'Icon strip']];
// How a section is set now, beside its name in the list.
function cuNow(sec) {
  const c = CUSTOM;
  const named = (opts, v) => opts.find(([k]) => k === v)?.[1] || '';
  switch (sec) {
    case 'colours': return `<i class="sec-dot" style="background:${c.accent}"></i>${c.colors.bg ? 'Yours' : named(BASES, c.base)}`;
    case 'looks': { const now = lookSig(c); return esc(LOOKS.find((x) => lookSig(x.custom) === now)?.name || (LOOKS.length ? `${LOOKS.length}` : '')); }
    case 'popups': return named(POP_LAYOUTS, c.popLayout);
    case 'layout': return c.desk.on ? 'On' : 'Off';
    case 'navigation': return c.navStyle === 'bar' ? 'Bottom bar' : 'Sidebar';
    case 'player': return named(NP_COLOURS, c.npColor);
    case 'banner': return c.banner ? 'On' : 'Off';
    case 'home': return `${c.home.filter((x) => x.on).length} shown`;
    case 'pages': return named(PL_BGS, c.plBg);
    default: return '';
  }
}

/* ---------- finding a setting ---------- */
const CU = { html: null, all: null }; // each section's page, as drawCustomize makes it; and every setting there is
const CU_ROWS = '.prow:not(.cu-try), .cu-item, .dk-row, .dk-col';
// Every setting, read off the sections themselves: its name, its section, and the words on it.
function cuAll() {
  return CU_SECTIONS.filter((x) => !(IS_ANDROID && x[4])).flatMap(([sec, icon, name, sub]) => {
    const t = document.createElement('template');
    t.innerHTML = CU.html[sec]();
    const words = (el) => el.textContent.replace(/\s+/g, ' ').trim();
    // (some settings only show with the bottom bar)
    return [{ sec, icon, name, at: '', words: sub + (sec === 'navigation' ? ' navigation shape button size names' : ''), n: -1 }, ...[...t.content.querySelectorAll(CU_ROWS)].map((row, n) => {
      const head = row.closest('.group')?.querySelector('h3');
      return { sec, icon, name: words(row.querySelector('.k, .lbl, label, span')), at: name + (head ? ` › ${words(head)}` : ''), words: words(row), n };
    })];
  });
}
function cuFind(q) {
  const want = q.toLowerCase().replace(/color/g, 'colour').replace(/gray/g, 'grey').split(/\s+/).filter(Boolean);
  const has = (text) => want.every((w) => text.toLowerCase().includes(w));
  const rank = (x) => (has(x.name) ? 0 : has(`${x.name} ${x.at}`) ? 1 : has(`${x.name} ${x.at} ${x.words}`) ? 2 : 9);
  return (CU.all ||= cuAll()).map((x) => [rank(x), x]).filter(([r]) => r < 9).sort((a, b) => a[0] - b[0]).slice(0, 14).map(([, x]) => x);
}
// What's typed in the box: what it finds takes the place of the list of sections.
function cuFindShow(q) {
  const on = !!q.trim();
  $('nav.sec-nav').hidden = on;
  const el = $('#cuFound');
  el.hidden = !on;
  if (!on) { CU.all = null; return; }
  const found = cuFind(q);
  el.innerHTML = found.length ? found.map((x) => `<button class="sec-item" data-found="${x.sec}:${x.n}">${ic(x.icon)}<span><b>${esc(x.name)}</b>${x.at ? `<small>${esc(x.at)}</small>` : ''}</span>${ic('fwd')}</button>`).join('') : '<p class="cu-none">No setting has that in its name.</p>';
}
// Open what was found, and point at it.
function cuFoundOpen(at) {
  const [sec, n] = at.split(':');
  CU.all = null;
  if (cuSection() === sec) drawCustomize(); // (it's beside the list already)
  secOpen('customize', sec);
  if (+n < 0) return;
  setTimeout(() => {
    const row = $$('.sec-body :is(.prow:not(.cu-try), .cu-item, .dk-row, .dk-col)')[+n];
    if (!row) return;
    row.scrollIntoView({ block: 'center' });
    row.classList.add('cu-here');
    row.querySelector('button, input, select')?.focus({ preventScroll: true });
  }, 80);
}
const onCustomize = () => routeHead(S.route) === 'customize';
const cuSection = () => secNow('customize', CU_SECTIONS);
// A pop-up to look at (Pop-ups › Try it): its choices do nothing.
const cuPopShow = (b) => {
  if (b.dataset.kind === 'share') { const t = curTrack(); shareSheet(t?.title ? t : { title: 'A song', artist: 'Its artist', album: 'Its album' }, { sample: true }); return; }
  const none = () => {};
  if (b.dataset.kind === 'dup') { npAlreadyIn({ title: S.plexPlaylists?.[0]?.title || 'My playlist' }, curTrack() || { title: 'A song', artist: 'Its artist' }); return; }
  POP.kind = b.dataset.kind || '';
  POP.sample = true; // (not counted as used)
  if (POP.kind === 'dj') { npMenuAt(b, [{ head: 'Guest DJ' }, { icon: 'check', alt: 'x', label: 'Off', current: true, run: none }, ...DJ_MODES.map(([k, label, hint]) => ({ icon: '', alt: DJ_ICONS[k] || 'dj', label, hint, run: none }))]); return; }
  if (POP.kind === 'pl') { npMenuAt(b, [{ icon: 'plus', label: 'New playlist…', run: none }, '-', ...(S.plexPlaylists || []).slice(0, 12).map((p) => ({ icon: 'playlist', pic: p.art_url || '', label: p.title, ...(popRich() && p.count ? { hint: plural(p.count, 'song') } : {}), run: none }))]); return; }
  npMenuAt(b, [
  { head: 'A menu' },
  { icon: 'next', label: 'Play next', run: () => {} }, { icon: 'queue', label: 'Add to queue', run: () => {} }, { icon: 'moon', label: 'Sleep timer', hint: 'Off', run: () => {} },
  { icon: 'check', alt: 'dj', label: 'Guest DJ', hint: 'On', run: () => {} }, { icon: 'share', label: 'Share', run: () => {} }, { icon: 'album', label: 'Go to album', run: () => {} },
  ]);
};
function viewCustomize() {
  const at = CU_SECTIONS.find(([id]) => S.route === `customize:${id}`);
  topbar({ icon: at ? at[1] : 'palette', parent: at ? 'Customize' : '', title: at ? at[2] : 'Customize',
    actions: `${['player', 'buttons'].includes(cuSection()) ? `<button class="btn tb-squeeze" id="cuSee" title="See the player" aria-label="See the player">${ic('expand')}<span>See the player</span></button>` : ''}${SEC_WIDE.matches || !at ? '<button class="btn ghost" id="cuReset">Reset all</button>' : ''}` });
  // Back to the list, up here on a phone too (where pages usually leave it to the phone's own Back).
  $('#topbar').classList.toggle('tb-back', !!at);
  drawCustomize();
  if (!BANNER.loaded) bannerLoad().then(() => { if (onCustomize()) drawCustomize(); }); // the banner of your own, for its preview
  if ($('#cuSee')) $('#cuSee').onclick = () => (curTrack() ? openNowPlaying() : toast('Play a song first; the full-screen player shows what it plays.'));
  if ($('#cuReset')) $('#cuReset').onclick = () => {
    const before = structuredClone(CUSTOM);
    setCustom(() => { CUSTOM = structuredClone(CUSTOM_DEFAULTS); });
    toast('Everything is back to how it came.', 'ok', 8000, { label: 'Undo', run: () => setCustom(() => { CUSTOM = before; }) });
  };
}
const bannerPosName = (at) => ({ 0: 'Top', 50: 'Middle', 100: 'Bottom' }[at] || `${at}%`);
// The album whose cover is the banner when there's none of your own (as on Home).
const cuBanNewest = () => recentAlbums(16).find((a) => a.has_art);
function drawCustomize() {
  const c = CUSTOM;
  const main = $('#main');
  const keep = main.scrollTop;
  const seg = (key, opts, val) => `<div class="seg" data-seg="${key}" role="group">${opts.map(([v, l]) => `<button class="${val === v ? 'on' : ''}" data-v="${v}" aria-pressed="${val === v}">${l}</button>`).join('')}</div>`;
  const grp = (title, desc, body) => `<div class="group">${title ? `<h3>${title}</h3>` : ''}${desc ? `<p class="desc">${desc}</p>` : ''}<div class="panel">${body}</div></div>`;
  const arrows = cuArrows;

  // The full-screen player: where each button goes, in order.
  const np = c.np.filter(npShown);
  const npList = np.map((x, i) => {
    const it = NP_ITEMS[x.id];
    const opts = [['row', 'Button'], ...(it.tab ? [['tab', 'Tab']] : []), ...(it.bar ? [['bar', 'Progress bar']] : []), ['top', 'Top right'], ...(it.noMenu ? [] : [['menu', '⋮ Menu']]), ['off', 'Hidden']];
    return `<div class="cu-item ${x.at === 'off' ? 'off' : ''}">${ic(it.icon)}<span class="lbl">${esc(it.label)}</span>${seg(`np:${x.id}`, opts, x.at)}${arrows('np', x.id, i === 0, i === np.length - 1, it.label)}</div>`;
  }).join('');
  const names = (at) => npPlaced(at).map((id) => esc(NP_ITEMS[id][at === 'tab' ? 'tab' : 'label'])).join(' · ') || 'none';
  // With the tabs off, buttons set to Tab that aren't pages below the player can't be reached.
  const lost = c.npTabs ? [] : npPlaced('tab').filter((id) => !NP_PAGES.includes(id)).map((id) => NP_ITEMS[id].label);
  // The bottom bar's buttons: shown or not, in order.
  const bar = c.bar.filter(barShown);
  const barRows = bar.map((x, i) => {
    const [icon, label, , long] = BAR_ITEMS[x.id];
    return `<div class="cu-item ${x.on ? '' : 'off'}">${ic(icon)}<span class="lbl">${esc(long || label)}</span><label class="check"><input type="checkbox" data-bar-item="${x.id}" ${x.on ? 'checked' : ''}> Show</label>${arrows('bar', x.id, i === 0, i === bar.length - 1, label)}</div>`;
  }).join('');
  const barNames = esc(bar.filter((x) => x.on).map((x) => BAR_ITEMS[x.id][1]).join(' · ')) || 'nothing (use ☰ for the menu)';
  // The Library page's tiles: shown or not, in order.
  const lib = c.lib.filter(libShown);
  const libRows = lib.map((x, i) => {
    const [, icon, label] = LIB_CATS.find((y) => y[0] === x.id);
    return `<div class="cu-item ${x.on ? '' : 'off'}">${ic(icon)}<span class="lbl">${esc(label)}</span><label class="check"><input type="checkbox" data-lib-item="${x.id}" ${x.on ? 'checked' : ''}> Show</label>${arrows('lib', x.id, i === 0, i === lib.length - 1, label)}</div>`;
  }).join('');
  const nav = NAV_ENTRIES.filter((n) => !(IS_ANDROID && n[3])).map(([id, icon, label]) => {
    const on = !c.nav.includes(id);
    return `<div class="cu-item ${on ? '' : 'off'}">${ic(icon)}<span class="lbl">${label}</span><label class="check"><input type="checkbox" data-nav="${id}" ${on ? 'checked' : ''}> Show</label></div>`;
  }).join('');
  const custom = !ACCENTS.some(([hex]) => hex === c.accent);

  const bottom = c.navStyle === 'bar';

  // Each section of the page (CU_SECTIONS), in groups.
  const sections = {
    layout: () => dkCustomizeHtml(grp),
    looks: () => grp('', 'Keep how everything looks now under a name, and switch between them.', dkLooksHtml()),
    colours: () => `
    ${grp('Accent and background', '', `
      <div class="prow"><span class="k">Accent colour</span><div>
        <div class="vc-swatches" style="margin:0 0 12px">${ACCENTS.map(([hex, name]) => `<button class="vc-sw ${c.accent === hex ? 'on' : ''}" data-accent="${hex}" style="background:${hex}" title="${name}" aria-label="${name}" aria-pressed="${c.accent === hex}"></button>`).join('')}</div>
        <label class="vc-any">Any colour <input type="color" id="cuAny" value="${c.accent}">${custom ? '<span class="pill blue">In use</span>' : ''}</label></div></div>
      <div class="prow"><span class="k">Background</span><div>${seg('base', BASES, c.base)}
        <div class="hint">Black suits OLED screens. Tinted is a dark shade of your accent colour.</div></div></div>`)}
    ${grp('Bars', `The top bar, the menu${bottom ? ', the bottom bar' : ''} and the player bar.`, `
      <div class="prow"><span class="k">Glass</span><div>${seg('glass', [['off', 'Solid'], ['black', 'Black glass'], ['clear', 'Clear glass']], c.glass)}
        <div class="hint">Glass lets the page show through, blurred, as it scrolls underneath.</div></div></div>
      <div class="prow"><span class="k">Cover's colour on</span><div>${seg('glassTint', [['off', 'None'], ['player', 'Player bar'], ['all', 'All bars']], c.glassTint)}
        <div class="hint">A colour from the cover of the song playing, changing with each song. It goes over a bar colour of your own.</div></div></div>`)}
    ${grp('Colours of your own', 'The words and buttons on each part follow, so they stay readable. ↺ gives a part its usual colour back.', dkColorsHtml())}`,
    player: () => `
    ${grp('', '', `
      <div class="prow"><span class="k">Colour</span><div>${seg('npColor', NP_COLOURS, c.npColor)}
        <div class="hint">What the cover fades into. For one album's own colour, play it and choose ⋮ › Background colour in the player.</div>
        ${NP_PICK.size ? `<div class="hint cu-own">${NP_PICK.size === 1 ? '1 album has its own colour.' : `${NP_PICK.size.toLocaleString()} albums have their own colour.`} <button class="btn sm" id="cuForgetCols">Give ${NP_PICK.size === 1 ? 'it' : 'them'} the usual colour</button></div>` : ''}</div></div>
      <div class="prow"><span class="k">Tabs</span><div><label class="check"><input type="checkbox" id="cuTabs" ${c.npTabs ? 'checked' : ''}> Show the tabs along the bottom</label>
        <div class="hint">Off, pull the player up for Up next, Lyrics, History and Related.${lost.length ? ` ${esc(lost.join(' and '))} ${lost.length > 1 ? 'are set to Tab, so they\'re out of reach: put them somewhere else' : 'is set to Tab, so it\'s out of reach: put it somewhere else'}.` : ''}</div></div></div>
      <div class="prow"><span class="k">With lyrics</span><div><label class="check"><input type="checkbox" id="cuTuck" ${c.lyrTuck ? 'checked' : ''}> Hide the title, buttons and progress bar</label>
        <div class="hint">For more room on an upright screen. A tap brings them back for a few seconds.</div></div></div>`)}`,
    buttons: () => `
    ${grp('', 'Where each button goes in the full-screen player. Button is beside the play controls, and Tab is along the bottom.', `
      <p class="cu-sum">Beside the controls: <b>${names('row')}</b><br>Along the bottom: <b>${c.npTabs ? names('tab') : 'none (tabs are off)'}</b>${npPlaced('bar').length ? `<br>Under the progress bar: <b>${names('bar')}</b>` : ''}${npPlaced('top').length ? `<br>Top right: <b>${names('top')}</b>` : ''}${npPlaced('menu').length ? `<br>In the ⋮ menu: <b>${names('menu')}</b>` : ''}</p>
      <div class="cu-list">${npList}</div>`)}`,
    navigation: () => `
    ${grp('Style', '', `
      <div class="prow"><span class="k">Get around with</span><div>${seg('navStyle', [['side', 'Sidebar'], ['bar', 'Bottom bar']], c.navStyle)}
        <div class="hint">${bottom ? 'Put Menu on the bar to reach everything in the sidebar, such as your playlists.' : IS_ANDROID ? 'The sidebar opens with ☰.' : 'In a small window the sidebar opens with ☰.'}${IS_ANDROID || !c.desk.on ? '' : ' A wide window uses the wide layout instead.'}</div></div></div>
      ${bottom ? `
      <div class="prow"><span class="k">Shape</span><div>${seg('barShape', [['round', 'Rounded'], ['soft', 'Rounded square']], c.barShape)}</div></div>
      <div class="prow"><span class="k">Button size</span><div>${seg('barSize', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.barSize)}</div></div>
      <div class="prow"><span class="k">Names</span><div><label class="check"><input type="checkbox" id="cuBarLabels" ${c.barLabels ? 'checked' : ''}> Show each button's name under its icon</label></div></div>` : ''}
      <div class="prow"><label for="cuStart">Start page</label><div class="ctl"><select id="cuStart">${[['home', 'Home'], ['library', 'Library'], ['albums', 'Albums'], ['artists', 'Artists'], ['tracks', 'Tracks'], ['plex', 'Plex']].map(([v, l]) => `<option value="${v}" ${c.start === v ? 'selected' : ''}>${l}</option>`).join('')}</select></div></div>`)}
    ${bottom ? grp('Pages on the bottom bar', `Left to right. Now: ${barNames}.`, `<div class="cu-list">${barRows}</div>`) : ''}
    ${grp('Pages in the menu', 'Hidden ones can still be opened from Home and their buttons.', `<div class="cu-list">${nav}</div>`)}`,
    mini: () => `
    ${grp('', `The small player ${IS_ANDROID ? 'at the foot of the screen' : 'above the bottom bar'}. Swipe it sideways to skip, or down to put it away.`, `
      <div class="prow"><span class="k">Buttons</span><div>${seg('miniBtns', MINI_BTNS, c.miniBtns)}</div></div>
      <div class="prow"><span class="k">Extra buttons</span><div>
        <label class="check"><input type="checkbox" id="cuMiniCast" ${c.miniCast ? 'checked' : ''}> Cast (hold it to bring the music back)</label>
        <label class="check" style="margin-top:10px"><input type="checkbox" id="cuMiniSleep" ${c.miniSleep ? 'checked' : ''}> Sleep timer (shows the time left)</label></div></div>
      <div class="prow"><span class="k">A tap</span><div>${seg('miniTap', [['open', 'Opens the player'], ['play', 'Plays or pauses']], c.miniTap)}
        <div class="hint">${c.miniTap === 'play' ? 'Hold it to stop the music, and swipe it up for the full-screen player.' : 'Hold the play button to stop the music.'}</div></div></div>
      <div class="prow"><span class="k">Play button</span><div>${seg('playBtn', [['round', 'Circle'], ['plain', 'Outline']], c.playBtn)}${IS_ANDROID ? '' : '<div class="hint">On the player bar of a wide window too.</div>'}</div></div>`)}`,
    popups: () => {
      const own = (key, label) => `<div class="prow"><span class="k">${label}</span><div>${seg(key, [['same', 'Same'], ...POP_LAYOUTS], c[key])}</div></div>`;
      const row = (k, body, hint = '') => `<div class="prow"><span class="k">${k}</span><div>${body}${hint ? `<div class="hint">${hint}</div>` : ''}</div></div>`;
      return `
    ${grp('All pop-ups', 'The menus behind ⋮, Guest DJ, Add to playlist, Play on and Share.', `
      <div class="prow cu-try"><span class="k">Try it</span><div><button class="btn sm cu-pop">A menu</button> <button class="btn sm cu-pop" data-kind="dj">Guest DJ</button> <button class="btn sm cu-pop" data-kind="pl">Add to playlist</button> <button class="btn sm cu-pop" data-kind="share">Share</button></div></div>
      ${row('Look', seg('popLook', [['dark', 'Dark'], ['clear', 'Clear glass'], ['black', 'Black glass'], ['color', 'Album colour']], c.popLook), 'Album colour comes from the cover of the song playing, or of what the menu is about.')}
      ${row('Layout', seg('popLayout', POP_LAYOUTS, c.popLayout), { list: 'One under the other.', quick: 'The three choices you use most on top, learnt as you go.', two: 'Side by side, for less scrolling.', song: 'What it\'s about on top. Drag it down to close.', bubble: 'Small, in the middle of the screen.', strip: 'Slide along the icons, then tap the name. Long menus show in two columns.' }[c.popLayout] + (IS_ANDROID ? '' : ' Layouts are for a narrow window.'))}
      ${row('Size', seg('popSize', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.popSize))}
      ${row('Corners', seg('popRound', [['soft', 'Slight'], ['round', 'Round'], ['extra', 'Extra round']], c.popRound))}
      ${row('Icons', seg('popIcons', [['plain', 'Plain'], ['color', 'Coloured'], ['none', 'None']], c.popIcons))}
      ${row('Behind it', seg('popBehind', [['clear', 'As it is'], ['dim', 'Darker'], ['blur', 'Blurred']], c.popBehind))}
      ${row('Opens', seg('popOpen', [['auto', 'Usual'], ['slide', 'Slides up'], ['pop', 'Pops out'], ['fade', 'Fades in'], ['unfold', 'Unfolds']], c.popOpen))}
      ${row('Share icons', seg('popShare', [['grid', 'Big grid'], ['glass', 'Glass circles'], ['tiles', 'White tiles'], ['plain', 'Plain']], c.popShare), 'The streaming services when you share a song.')}`)}
    ${grp('A different layout for', '', `
      ${own('popDj', 'Guest DJ')}${own('popPl', 'Add to playlist')}${own('popCast', 'Play on')}`)}
    ${grp('Already in this playlist', 'Shows when you add a song to a playlist that has it. The song isn\'t added twice.', `
      <div class="prow cu-try"><span class="k">Try it</span><div><button class="btn sm cu-pop" data-kind="dup">Show it</button></div></div>
      ${row('Style', seg('popDup', [['plain', 'Plain'], ['card', 'Card with cover'], ['sheet', 'From the bottom'], ['note', 'Small notice']], c.popDup))}
      ${row('Colour', seg('popDupLook', [['color', 'From the artwork'], ['black', 'Black glass'], ['clear', 'Clear glass']], c.popDupLook))}`)}`;
    },
    banner: () => `
    ${grp('', 'Across the top of Home, behind your picture, your name and your server\'s highlights.', `
      <div class="prow"><span class="k">Banner</span><div>
        <label class="check"><input type="checkbox" id="cuBanner" ${c.banner ? 'checked' : ''}> Show a banner across the top of Home</label>
        <div class="cu-banner">
          <div class="cu-ban-prev">${BANNER.url ? bannerMedia() : cuBanNewest() ? `<img data-banner-art alt="" style="object-position:${bannerPos()}">` : ic('image')}</div>
          <div class="cu-ban-btns"><button class="btn sm" id="cuBanImg">${ic('image')}Image or GIF</button><button class="btn sm" id="cuBanVid">${ic('video')}Video</button><button class="btn sm" id="cuBanLink">${ic('link')}Paste a link</button>${BANNER.url ? `<button class="btn sm ghost" id="cuBanDel">${ic('trash')}Remove</button>` : ''}</div>
        </div>
        <input type="file" id="cuBanImgIn" accept="image/*" hidden><input type="file" id="cuBanVidIn" accept="video/*" hidden>
        <div class="hint">${BANNER.url ? `Yours: ${esc(BANNER.name)}${bannerIsVideo() ? ' (it plays silently, on a loop)' : ''}. The app keeps its own copy.` : 'Until you pick your own, it shows the cover of the album you added last.'} You can also change it with ⋮ on the banner itself.</div>
      </div></div>
      ${c.banner ? `<div class="prow"><span class="k">Height</span><div>
        <div class="cu-range"><input type="range" id="cuBanH" min="${BANNER_H.min}" max="${BANNER_H.max}" step="1" value="${c.bannerH}" aria-label="Banner height, as a share of the screen"><output id="cuBanHv">${c.bannerH}%</output></div>
        <div class="hint">To see it as you change it, use ⋮ › Height on the banner.</div></div></div>
      <div class="prow"><span class="k">Part that shows</span><div>
        <div class="cu-range"><input type="range" id="cuBanPos" min="0" max="100" step="1" value="${c.bannerPos}" aria-label="The part of the banner that shows, from its top to its bottom"><output id="cuBanPv">${bannerPosName(c.bannerPos)}</output></div>
        <div class="hint">For a picture taller than the banner. The small picture above moves as you drag.</div></div></div>` : ''}`)}`,
    home: () => `
    ${grp('Sections', `Top to bottom. ${ic('grid')} changes a section's layout, as ⋮ beside its name on Home does.`, `<div class="cu-list">${homeRowsHtml()}</div>`)}
    ${grp('Favourites', 'For the Favourite playlists and Favourite artists sections.', `
      <div class="prow"><span class="k">Choose them</span><div>
        <div class="hs-favs"><button class="btn sm" data-fav-pick="pl">${ic('heart')}Playlists${FAVS.pl.length ? ` (${FAVS.pl.length})` : ''}</button><button class="btn sm" data-fav-pick="ar">${ic('heart')}Artists${FAVS.ar.length ? ` (${FAVS.ar.length})` : ''}</button></div>
        <div class="hint">♥ on a playlist's or an artist's page adds one too.</div></div></div>`)}`,
    library: () => `
    ${grp('Album covers', '', `
      <div class="prow"><span class="k">Size</span><div>${seg('covers', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.covers)}</div></div>`)}
    ${grp('Artists page', 'The button beside the search on the Artists page changes these too.', `<div class="cu-artists">${arLookHtml((k, body) => `<div class="prow"><span class="k">${k}</span><div>${body}</div></div>`)}</div>`)}
    ${grp('Library page', 'On the page itself, hold a tile to move it or to give it your own picture.', `
      <div class="prow"><span class="k">Banner</span><div><label class="check"><input type="checkbox" id="cuLibHero" ${c.libHero ? 'checked' : ''}> Show the banner (how many songs you have)</label></div></div>
      <div class="cu-list">${libRows}</div>`)}`,
    pages: () => `
    ${grp('', 'On a playlist, ⋮ › Background and glass changes these while you see them.', `
      <div class="prow"><span class="k">Playlist background</span><div>${seg('plBg', PL_BGS, c.plBg)}
        <div class="hint">${{ blur: 'The cover, blurred, behind the playlist\'s name.', wash: 'The cover, blurred, behind the whole page.', fade: 'A colour from the cover, fading down.', plain: 'Nothing behind it.' }[c.plBg]}</div></div></div>
      <div class="prow"><span class="k">Song list</span><div><label class="check"><input type="checkbox" id="cuSongsGlass" ${c.songsGlass ? 'checked' : ''}> Glass panel behind the songs</label>
        <div class="hint">On album, artist and playlist pages.</div></div></div>
      <div class="prow"><span class="k">Glass colour</span><div>${plGlassSwatches('linear-gradient(135deg, #5b7bd5, #b15bd5 50%, #d5a15b)')}
        <div class="hint">Auto takes it from each cover or artist's photo.</div></div></div>`)}`,
  };
  const sec = cuSection();
  CU.html = sections;
  const back = cuChanged(sec) ? `<button class="btn ghost" id="cuSecReset">${ic('undo')}Reset this section</button>` : '';
  view().innerHTML = secHtml('Customize', CU_SECTIONS, sec, sec ? sections[sec]() + back : '', { now: cuNow, find: 'Find a setting' });
  main.scrollTop = keep;

  const v = view();
  const useBanner = async (file) => {
    if (!(await bannerSet(file))) return;
    setCustom((x) => { x.banner = true; }, '#cuBanner');
    toast(`${file.name} is Home's banner now.`, 'ok', 6000, { label: 'See it', run: () => go('home') });
  };
  v.onclick = (e) => {
    const to = e.target.closest('.sec-nav [data-sec]');
    if (to) { secOpen('customize', to.dataset.sec); return; }
    if (dkClick(e)) return;
    const pop = e.target.closest('.cu-pop');
    if (pop) { cuPopShow(pop); return; }
    if (e.target.closest('#cuSecReset')) { cuReset(cuSection()); return; }
    const hit = e.target.closest('[data-found]');
    if (hit) { cuFoundOpen(hit.dataset.found); return; }
    const sw = e.target.closest('[data-accent]');
    if (sw) { setCustom((x) => { x.accent = sw.dataset.accent; }, `[data-accent="${sw.dataset.accent}"]`); return; }
    const pg = e.target.closest('[data-plglass]');
    if (pg) { setCustom((x) => { x.plGlass = pg.dataset.plglass; }, `[data-plglass="${pg.dataset.plglass}"]`); return; }
    const b = e.target.closest('[data-seg] [data-v]');
    if (b) {
      const key = b.parentElement.dataset.seg;
      const val = b.dataset.v;
      setCustom((x) => { if (key.startsWith('np:')) x.np.find((y) => y.id === key.slice(3)).at = val; else x[key] = val; if (key === 'base') delete x.colors.bg; }, `[data-seg="${key}"] [data-v="${val}"]`);
      return;
    }
    if (e.target.closest('#cuForgetCols')) {
      const before = new Map(NP_PICK);
      const undo = () => { NP_PICK.clear(); before.forEach((v, k) => NP_PICK.set(k, v)); npPickSave(); setCustom(() => {}); };
      NP_PICK.clear();
      npPickSave();
      setCustom(() => {});
      toast(`${before.size === 1 ? 'The album' : `All ${before.size.toLocaleString()} albums`} now ${before.size === 1 ? 'uses' : 'use'} the usual colour.`, 'ok', 8000, { label: 'Undo', run: undo });
      return;
    }
    const hse = e.target.closest('[data-hs-edit]');
    if (hse) { hsEdit(hse.dataset.hsEdit); return; }
    const fav = e.target.closest('[data-fav-pick]');
    if (fav) { favPick(fav.dataset.favPick); return; }
    if (e.target.closest('#cuBanImg')) { $('#cuBanImgIn').click(); return; }
    if (e.target.closest('#cuBanVid')) { $('#cuBanVidIn').click(); return; }
    if (e.target.closest('#cuBanLink')) { pasteLink('Banner from a link', true, useBanner); return; }
    if (e.target.closest('#cuBanDel')) {
      // Kept until the undo is gone, so it can come back.
      const name = BANNER.name;
      fetch(BANNER.url).then((r) => r.blob()).catch(() => null).then(async (blob) => {
        await bannerClear();
        setCustom(() => {}, '#cuBanImg');
        toast(`Banner removed${CUSTOM.banner ? ': Home shows the cover of the album you added last' : ''}.`, 'ok', 8000, blob && {
          label: 'Undo', run: async () => { if (await bannerSet(new File([blob], name, { type: blob.type }))) setCustom(() => {}); },
        });
      });
      return;
    }
    const mv = e.target.closest('[data-move]');
    if (mv && mv.getAttribute('aria-disabled') !== 'true') {
      const [list, id, dir] = mv.dataset.move.split(':');
      setCustom((x) => moveEntry(x[list], id, +dir, list === 'np' ? npShown : list === 'bar' ? barShown : list === 'lib' ? libShown : undefined), `[data-move="${mv.dataset.move}"]`);
    }
  };
  v.onchange = (e) => {
    const t = e.target;
    if (dkChange(e)) return;
    if (t.dataset.nav) setCustom((x) => { x.nav = x.nav.filter((n) => n !== t.dataset.nav); if (!t.checked) x.nav.push(t.dataset.nav); }, `[data-nav="${t.dataset.nav}"]`);
    else if (t.dataset.home) setCustom((x) => { x.home.find((s) => s.id === t.dataset.home).on = t.checked; }, `[data-home="${t.dataset.home}"]`);
    else if (t.id === 'cuStart') setCustom((x) => { x.start = t.value; }, '#cuStart');
    else if (t.id === 'cuTuck') setCustom((x) => { x.lyrTuck = t.checked; }, '#cuTuck');
    else if (t.id === 'cuTabs') setCustom((x) => { x.npTabs = t.checked; }, '#cuTabs');
    else if (t.dataset.barItem) setCustom((x) => { x.bar.find((s) => s.id === t.dataset.barItem).on = t.checked; }, `[data-bar-item="${t.dataset.barItem}"]`);
    else if (t.id === 'cuBarLabels') setCustom((x) => { x.barLabels = t.checked; }, '#cuBarLabels');
    else if (t.id === 'cuMiniSleep') setCustom((x) => { x.miniSleep = t.checked; }, '#cuMiniSleep');
    else if (t.id === 'cuMiniCast') setCustom((x) => { x.miniCast = t.checked; }, '#cuMiniCast');
    else if (t.id === 'cuBanner') setCustom((x) => { x.banner = t.checked; }, '#cuBanner');
    else if (t.id === 'cuBanPos') setCustom((x) => { x.bannerPos = +t.value; }, '#cuBanPos');
    else if (t.id === 'cuBanH') setCustom((x) => { x.bannerH = +t.value; }, '#cuBanH');
    else if (t.id === 'cuLibHero') setCustom((x) => { x.libHero = t.checked; }, '#cuLibHero');
    else if (t.id === 'cuSongsGlass') setCustom((x) => { x.songsGlass = t.checked; }, '#cuSongsGlass');
    else if (t.dataset.libItem) setCustom((x) => { x.lib.find((s) => s.id === t.dataset.libItem).on = t.checked; }, `[data-lib-item="${t.dataset.libItem}"]`);
    else if (t.id === 'cuBanImgIn' || t.id === 'cuBanVidIn') {
      const file = t.files?.[0];
      if (file) useBanner(file);
    }
    else if (t.id === 'cuAny') setCustom((x) => { x.accent = t.value.toLowerCase(); });
    else if (t.matches('[data-plglass-any]')) setCustom((x) => { x.plGlass = t.value.toLowerCase(); });
  };
  v.oninput = (e) => { if (e.target.id === 'secFind') cuFindShow(e.target.value); else dkInput(e); };
  if ($('#secFind')) $('#secFind').onkeydown = (e) => {
    if (e.key === 'Enter') $('#cuFound [data-found]')?.click();
    else if (e.key === 'Escape' && e.target.value) { e.stopPropagation(); e.target.value = ''; cuFindShow(''); }
  };
  if ($('.cu-artists')) arLookBind($('.cu-artists'));
  // The colour picker shows its colour while it's being dragged (and saves it when let go).
  if ($('#cuAny')) $('#cuAny').oninput = (e) => { CUSTOM.accent = e.target.value.toLowerCase(); applyCustom(); };
  // The banner's height: its number follows the slider (saved when it's let go).
  if ($('#cuBanH')) $('#cuBanH').oninput = (e) => { $('#cuBanHv').textContent = `${e.target.value}%`; };
  // The part of it that shows: the preview moves along.
  if ($('#cuBanPos')) $('#cuBanPos').oninput = (e) => {
    $('#cuBanPv').textContent = bannerPosName(+e.target.value);
    const pic = $('.cu-ban-prev img, .cu-ban-prev video');
    if (pic) pic.style.objectPosition = bannerPos(e.target.value);
  };
  const art = $('.cu-ban-prev [data-banner-art]');
  if (art) bannerArt(cuBanNewest().id).then((url) => { if (url) art.src = url; });
}

