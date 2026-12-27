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
// The page's sections (secHtml): [id, icon, name, what's in it].
const CU_SECTIONS = [
  ...(IS_ANDROID ? [] : [['layout', 'layout', 'Layout and saved looks', 'Where the menu, panel and player go, and looks you keep']]),
  ['colours', 'palette', 'Colours', 'Accent colour, background, and a colour for each part'],
  ...(IS_ANDROID ? [['layout', 'stack', 'Saved looks', 'Keep how everything looks under a name, and switch']] : []),
  ['player', 'expand', 'Full-screen player', 'Its colour, the tabs, and what lyrics tuck away'],
  ['buttons', 'play', 'Player buttons', 'Where each one goes, and their order'],
  ['navigation', 'menu', 'Navigation', 'Sidebar or bottom bar, glass, and the start page'],
  ['bars', 'grid', 'Bottom bar and menu', 'The pages in each, and their order'],
  ['popups', 'levels', 'Pop-ups', 'How menus, Guest DJ, Add to playlist and Play on look and open'],
  ['banner', 'image', 'Home banner', 'Your own picture or video, and its height'],
  ['home', 'home', 'Home sections', 'What shows on Home, its order and layout'],
  ['library', 'library', 'Library', 'Cover size, the Artists page, and the Library page\'s tiles'],
  ['pages', 'album', 'Album, artist and playlist pages', 'Background, and the glass behind the songs'],
];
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
  const grp = (title, desc, body) => `<div class="group"><h3>${title}</h3><p class="desc">${desc}</p><div class="panel">${body}</div></div>`;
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

  // Each section of the page (CU_SECTIONS), in groups.
  const sections = {
    layout: () => dkCustomizeHtml(grp, seg),
    colours: () => `
    ${grp('Colours', 'The colour of buttons, selections and highlights, and the background. Changes show straight away.', `
      <div class="prow"><span class="k">Accent colour</span><div>
        <div class="vc-swatches" style="margin:0 0 12px">${ACCENTS.map(([hex, name]) => `<button class="vc-sw ${c.accent === hex ? 'on' : ''}" data-accent="${hex}" style="background:${hex}" title="${name}" aria-label="${name}" aria-pressed="${c.accent === hex}"></button>`).join('')}</div>
        <label class="vc-any">Any colour <input type="color" id="cuAny" value="${c.accent}">${custom ? '<span class="pill blue">In use</span>' : ''}</label></div></div>
      <div class="prow"><span class="k">Background</span><div>${seg('base', [['dark', 'Dark'], ['black', 'Black'], ['dim', 'Dim'], ['tint', 'Tinted']], c.base)}
        <div class="hint">Black suits phones with OLED screens. Tinted takes a dark shade of your accent colour.</div></div></div>`)}
    ${grp('Colours of your own', `Any colour for each part of the ${IS_ANDROID ? 'app' : 'window'}. The words, lines and buttons on it follow, so they stay readable. ↺ gives a part its usual colour back.`, dkColorsHtml())}`,
    player: () => `
    ${grp('Look', 'The colour behind the full-screen player, and how it lays itself out.', `
      <div class="prow"><span class="k">Colour</span><div>${seg('npColor', [['cover', 'Cover'], ['accent', 'Accent'], ['plain', 'Plain'], ['black', 'Black']], c.npColor)}
        <div class="hint">The colour the cover fades into, and the Up next list below it. Cover takes a colour from each song's album cover, Accent is your accent colour (in Colours). To give one album its own colour, play it, tap ⋮ at the end of the full-screen player's buttons and choose Background colour.</div>
        ${NP_PICK.size ? `<div class="hint cu-own">${NP_PICK.size === 1 ? '1 album has its own colour.' : `${NP_PICK.size.toLocaleString()} albums have their own colour.`} <button class="btn sm" id="cuForgetCols">Give ${NP_PICK.size === 1 ? 'it' : 'them'} the usual colour</button></div>` : ''}</div></div>
      <div class="prow"><span class="k">Tabs</span><div><label class="check"><input type="checkbox" id="cuTabs" ${c.npTabs ? 'checked' : ''}> Show the tabs along the bottom</label>
        <div class="hint">Off, the player moves down into their room. Pull the player up (or tap the arrow at the bottom) for Up next, Lyrics, History and Related.${lost.length ? ` ${esc(lost.join(' and '))} ${lost.length > 1 ? 'are set to Tab, so they\'re out of reach: put them somewhere else' : 'is set to Tab, so it\'s out of reach: put it somewhere else'}.` : ''}</div></div></div>
      <div class="prow"><span class="k">With lyrics</span><div><label class="check"><input type="checkbox" id="cuTuck" ${c.lyrTuck ? 'checked' : ''}> Tuck the title, the buttons and the progress bar away while lyrics play</label>
        <div class="hint">As soon as the lyrics show, when the screen is taller than it's wide, so the lyrics get more room. The song's name moves to the top, and a tap brings everything back for a few seconds.</div></div></div>`)}`,
    buttons: () => `
    ${grp('Player buttons', 'Put each button beside the play controls (Button), in the top right corner (Top right) or in the player\'s ⋮ menu, or hide it. Some can also be a tab along the bottom (Tab), and the format can go under the progress bar, between the times (Progress bar). The arrows change the order.', `
      <div class="cu-list">${npList}</div>
      <p class="cu-sum">Beside the controls: <b>${names('row')}</b><br>Along the bottom: <b>${c.npTabs ? names('tab') : 'none (tabs are off)'}</b>${npPlaced('bar').length ? `<br>Under the progress bar: <b>${names('bar')}</b>` : ''}${npPlaced('top').length ? `<br>Top right: <b>${names('top')}</b>` : ''}${npPlaced('menu').length ? `<br>In the ⋮ menu: <b>${names('menu')}</b>` : ''}</p>`)}`,
    navigation: () => `
    ${grp('Getting around', 'The sidebar (on a phone, the menu behind ☰), or a bar of buttons along the bottom with the player above it. With the bar, ☰ and the name of the page leave the top bar: put Menu on the bar for everything in the sidebar, such as your playlists.', `
      <div class="prow"><span class="k">Style</span><div>${seg('navStyle', [['side', 'Sidebar'], ['bar', 'Bottom bar']], c.navStyle)}${IS_ANDROID || !c.desk.on ? '' : '<div class="hint">In a wide window the wide layout has the menu down the side instead (Layout and saved looks). This is for smaller windows.</div>'}</div></div>
      <div class="prow"><span class="k">Look</span><div>${seg('glass', [['off', 'Solid'], ['black', 'Black glass'], ['clear', 'Clear glass']], c.glass)}
        <div class="hint">The top bar, the menu, the player bar${c.navStyle === 'bar' ? ' and the bottom bar' : ''}. Glass lets the page show through, blurred, as it scrolls underneath: black glass darkens it, clear glass keeps its colours.</div></div></div>
      <div class="prow"><span class="k">Bar colour</span><div>${seg('glassTint', [['off', 'Plain'], ['player', 'Player bar'], ['all', 'All bars']], c.glassTint)}
        <div class="hint">From the cover of the song playing (or the colour you gave its album in the full-screen player), changing gently with each song: just the player bar, or the top bar, menu${c.navStyle === 'bar' ? ' and bottom bar' : ''} too. ${c.glass === 'off' ? 'Solid bars take a dark shade of it.' : 'The glass is tinted with it.'} It goes over a colour of your own on those bars.</div></div></div>
      <div class="prow"><span class="k">Mini player</span><div>${seg('miniBtns', [['next', 'Play, next'], ['both', 'Previous, play, next'], ['play', 'Play'], ['none', 'No buttons']], c.miniBtns)}
        <div style="margin-top:10px">${seg('miniTap', [['open', 'Tap opens the player'], ['play', 'Tap plays or pauses']], c.miniTap)}</div>
        <label class="check" style="margin-top:12px"><input type="checkbox" id="cuMiniCast" ${c.miniCast ? 'checked' : ''}> Cast button (play on another Plex player; hold it to bring the music back)</label>
        <label class="check" style="margin-top:12px"><input type="checkbox" id="cuMiniSleep" ${c.miniSleep ? 'checked' : ''}> Sleep timer button (shows the time left)</label>
        <div class="hint">The player above the bottom bar (and at the foot of a phone's screen). ${c.miniTap === 'play' ? 'A tap plays or pauses, holding it stops the music and puts it away, and swiping it up opens the full-screen player.' : 'A tap opens the full-screen player; holding the play button stops the music and puts it away.'} Swiping it sideways skips, and down puts it away.</div></div></div>
      <div class="prow"><span class="k">Play button</span><div>${seg('playBtn', [['round', 'Circle'], ['plain', 'Like Next']], c.playBtn)}
        <div class="hint">The player bar's play and pause button: a white circle, or an outline like the Next button beside it.</div></div></div>
      ${c.navStyle === 'bar' ? `
      <div class="prow"><span class="k">Shape</span><div>${seg('barShape', [['round', 'Rounded'], ['soft', 'Rounded square']], c.barShape)}
        <div class="hint">The bottom bar and the player above it: round ends, or squares with softly rounded corners.</div></div></div>
      <div class="prow"><span class="k">Button size</span><div>${seg('barSize', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.barSize)}</div></div>
      <div class="prow"><span class="k">Names</span><div><label class="check"><input type="checkbox" id="cuBarLabels" ${c.barLabels ? 'checked' : ''}> Show each button's name under its icon</label></div></div>` : ''}
      <div class="prow"><label for="cuStart">Start page</label><div class="ctl"><select id="cuStart">${[['home', 'Home'], ['library', 'Library'], ['albums', 'Albums'], ['artists', 'Artists'], ['tracks', 'Tracks'], ['plex', 'Plex']].map(([v, l]) => `<option value="${v}" ${c.start === v ? 'selected' : ''}>${l}</option>`).join('')}</select></div></div>`)}`,
    bars: () => `
    ${c.navStyle === 'bar' ? grp('Bottom bar buttons', `The pages on the bar, left to right. Now: ${barNames}.`, `<div class="cu-list">${barRows}</div>`) : ''}
    ${grp('Menu', 'The pages listed in the menu. Hidden ones are still there from Home and their buttons.', `<div class="cu-list">${nav}</div>`)}`,
    popups: () => {
      const lays = [['list', 'List'], ['quick', 'Quick row'], ['two', 'Two columns'], ['song', 'Song on top'], ['bubble', 'Bubble'], ['strip', 'Icon strip']];
      const own = (key, label) => `<div class="prow"><span class="k">${label}</span><div>${seg(key, [['same', 'Same'], ...lays], c[key])}</div></div>`;
      const row = (k, body, hint = '') => `<div class="prow"><span class="k">${k}</span><div>${body}${hint ? `<div class="hint">${hint}</div>` : ''}</div></div>`;
      return `
    ${grp('Pop-ups', 'The menus behind ⋮ and holding, Guest DJ, Add to playlist, Play on and Share. Mix these any way you like, and try them here.', `
      <div class="prow cu-try"><span class="k">Try it</span><div><button class="btn sm cu-pop">A menu</button> <button class="btn sm cu-pop" data-kind="dj">Guest DJ</button> <button class="btn sm cu-pop" data-kind="pl">Add to playlist</button> <button class="btn sm cu-pop" data-kind="share">Share</button></div></div>
      ${row('Look', seg('popLook', [['dark', 'Dark'], ['clear', 'Clear glass'], ['black', 'Black glass'], ['color', 'Album colour']], c.popLook), 'Album colour: from the cover of the song playing, or of what the menu is about.')}
      ${row('Layout', seg('popLayout', lays, c.popLayout), `Quick row: the three choices you use most on top, learnt as you go. Song on top: what it's about, which you can drag down to close. Bubble: small, in the middle of the screen. Icon strip: slide along the icons, then tap the name (long menus, such as many playlists, show in two columns).${IS_ANDROID ? '' : ' Layouts are for a phone or a narrow window; everything else here works in any window.'}`)}
      ${row('Size', seg('popSize', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.popSize))}
      ${row('Corners', seg('popRound', [['soft', 'Slight'], ['round', 'Round'], ['extra', 'Extra round']], c.popRound))}
      ${row('Icons', seg('popIcons', [['plain', 'Plain'], ['color', 'Coloured'], ['none', 'None']], c.popIcons))}
      ${row('Behind it', seg('popBehind', [['clear', 'As it is'], ['dim', 'Darker'], ['blur', 'Blurred']], c.popBehind))}
      ${row('Opens', seg('popOpen', [['auto', 'Usual'], ['slide', 'Slides up'], ['pop', 'Pops out'], ['fade', 'Fades in'], ['unfold', 'Unfolds']], c.popOpen))}
      ${row('Share icons', seg('popShare', [['grid', 'Big grid'], ['glass', 'Glass circles'], ['tiles', 'White tiles'], ['plain', 'Plain']], c.popShare), 'How the streaming services look when you share a song.')}`)}
    ${grp('A layout of its own', 'These can each have another layout than the rest, such as Quick row for your playlists.', `
      ${own('popDj', 'Guest DJ')}${own('popPl', 'Add to playlist')}${own('popCast', 'Play on')}`)}
    ${grp('Already in this playlist', 'What shows when you add a song to a playlist that has it already.', `
      <div class="prow cu-try"><span class="k">Try it</span><div><button class="btn sm cu-pop" data-kind="dup">Show it</button></div></div>
      ${row('Style', seg('popDup', [['plain', 'Plain'], ['card', 'Card with cover'], ['sheet', 'From the bottom'], ['note', 'Small notice']], c.popDup), 'The song isn\'t added a second time. Tap it to close it, or it goes away by itself after a few seconds.')}
      ${row('Look', seg('popDupLook', [['color', 'From the artwork'], ['black', 'Black glass'], ['clear', 'Clear glass']], c.popDupLook))}`)}
    <button class="btn ghost" id="cuPopReset">Usual pop-ups</button>`;
    },
    banner: () => `
    ${grp('Home banner', 'Across the top of Home, with your picture, your name and your server\'s highlights on it.', `
      <div class="prow"><span class="k">Banner</span><div>
        <label class="check"><input type="checkbox" id="cuBanner" ${c.banner ? 'checked' : ''}> Show a banner across the top of Home</label>
        <div class="cu-banner">
          <div class="cu-ban-prev">${BANNER.url ? bannerMedia() : cuBanNewest() ? `<img data-banner-art alt="" style="object-position:${bannerPos()}">` : ic('image')}</div>
          <div class="cu-ban-btns"><button class="btn sm" id="cuBanImg">${ic('image')}Image or GIF</button><button class="btn sm" id="cuBanVid">${ic('video')}Video</button><button class="btn sm" id="cuBanLink">${ic('link')}Paste a link</button>${BANNER.url ? `<button class="btn sm ghost" id="cuBanDel">${ic('trash')}Remove</button>` : ''}</div>
        </div>
        <input type="file" id="cuBanImgIn" accept="image/*" hidden><input type="file" id="cuBanVidIn" accept="video/*" hidden>
        <div class="hint">${BANNER.url ? `Yours: ${esc(BANNER.name)}${bannerIsVideo() ? ' (it plays silently, on a loop)' : ''}. A copy is kept in the app, so it stays if the file is moved or its link stops working.` : 'Pick an image, an animated GIF or a video of your own, or paste a link to one. Until then it shows the cover of the album you added last.'} It fades into the page, with your picture, your name and your server's highlights on it. On Home, ⋮ at its top right changes it, and a tap on your picture changes that.</div>
      </div></div>
      ${c.banner ? `<div class="prow"><span class="k">Banner height</span><div>
        <div class="cu-range"><input type="range" id="cuBanH" min="${BANNER_H.min}" max="${BANNER_H.max}" step="1" value="${c.bannerH}" aria-label="Banner height, as a share of the screen"><output id="cuBanHv">${c.bannerH}%</output></div>
        <div class="hint">How much of the screen's height it takes. Shorter, your picture, name and highlights move up, and it goes no shorter than they need. To see it as you go, use ⋮ › Height on Home.</div></div></div>
      <div class="prow"><span class="k">Banner shows</span><div>
        <div class="cu-range"><input type="range" id="cuBanPos" min="0" max="100" step="1" value="${c.bannerPos}" aria-label="The part of the banner that shows, from its top to its bottom"><output id="cuBanPv">${bannerPosName(c.bannerPos)}</output></div>
        <div class="hint">From its top to its bottom, when the picture or video is taller than the banner. The small picture above moves as you drag.</div></div></div>` : ''}`)}`,
    home: () => `
    ${grp('Home sections', `The sections of the Home page, top to bottom. ${ic('grid')} changes a section's layout: a row that scrolls sideways or a grid, covers or a list, how many rows and columns. On Home, ⋮ beside a section's name does the same.`, `
      <div class="prow"><span class="k">Favourites</span><div>
        <div class="hs-favs"><button class="btn sm" data-fav-pick="pl">${ic('heart')}Playlists${FAVS.pl.length ? ` (${FAVS.pl.length})` : ''}</button><button class="btn sm" data-fav-pick="ar">${ic('heart')}Artists${FAVS.ar.length ? ` (${FAVS.ar.length})` : ''}</button></div>
        <div class="hint">For the Favourite playlists and Favourite artists sections. ♥ on a playlist's or an artist's page adds one too.</div></div></div>
      <div class="cu-list">${homeRowsHtml()}</div>`)}`,
    library: () => `
    ${grp('Album covers', 'How big they are on the Albums page and wherever albums show.', `
      <div class="prow"><span class="k">Size</span><div>${seg('covers', [['s', 'Small'], ['m', 'Medium'], ['l', 'Large']], c.covers)}</div></div>`)}
    ${grp('Artists', 'How the Artists page looks. The button beside its search changes it with the page behind.', `<div class="cu-artists">${arLookHtml((k, body) => `<div class="prow"><span class="k">${k}</span><div>${body}</div></div>`)}</div>`)}
    ${grp('Library page', 'The banner and the tiles on the Library page, top to bottom. On the page itself, hold a tile and drag it to move it, or hold it and let go to give it a picture of your own.', `
      <div class="prow"><span class="k">Banner</span><div><label class="check"><input type="checkbox" id="cuLibHero" ${c.libHero ? 'checked' : ''}> Show the banner (how many songs you have)</label></div></div>
      <div class="cu-list">${libRows}</div>`)}`,
    pages: () => `
    ${grp('Album, artist and playlist pages', 'What\'s behind a playlist, the glass panel behind the songs, and the colour of the glass. On a playlist, ⋮ › Background and glass changes them while you see it.', `
      <div class="prow"><span class="k">Background</span><div>${seg('plBg', PL_BGS, c.plBg)}
        <div class="hint">Blurred top: the playlist's cover, blurred, behind its name, fading into the page. Blurred page: behind the whole page, staying as you scroll. Colour fade: a colour from the cover, fading down. Plain: none.</div></div></div>
      <div class="prow"><span class="k">Song list</span><div><label class="check"><input type="checkbox" id="cuSongsGlass" ${c.songsGlass ? 'checked' : ''}> Glass panel behind the songs</label>
        <div class="hint">On an album's, an artist's and a playlist's page. Off: the songs sit straight on the page.</div></div></div>
      <div class="prow"><span class="k">Glass</span><div>${plGlassSwatches('linear-gradient(135deg, #5b7bd5, #b15bd5 50%, #d5a15b)')}
        <div class="hint">Auto takes the colour of each cover (or artist's photo). Clear and Dark are white and black glass.</div></div></div>`)}`,
  };
  const sec = cuSection();
  view().innerHTML = secHtml('Customize', CU_SECTIONS, sec, sec ? sections[sec]() : '');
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
    if (e.target.closest('#cuPopReset')) { setCustom((x) => { for (const k of Object.keys(CUSTOM_DEFAULTS)) if (/^pop[A-Z]/.test(k)) x[k] = CUSTOM_DEFAULTS[k]; }); return; }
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
  v.oninput = dkInput;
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

