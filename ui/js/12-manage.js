'use strict';
/* Plexora's page, part 12 of 16 (index.html loads them in order): import, devices, the Plex page, duplicates, cleanup and covers. */
/* =====================================================================
   IMPORT
   ===================================================================== */
async function viewImport() {
  const s = S.settings;
  topbar({ icon: 'import', title: 'Import', actions: s.import_path ? `
    <label class="check muted" style="margin-right:6px" title="Check every 20 seconds and import finished, fully tagged albums"><input type="checkbox" id="impAuto" ${s.auto_import ? 'checked' : ''}> Auto-import</label>
    <button class="btn ghost" id="impOpen">${ic('folder')}Open folder</button>
    <button class="btn" id="impRefresh">${ic('sync')}Check again</button>
    <button class="btn primary" id="impAll">Import all ready</button>` : '' });
  if (!s.import_path) {
    emptyState('import', 'Set up an import folder', 'Drop new music here: Qobuz, Bandcamp or 7digital downloads, or CD rips. Plexora names the files, puts them in your library on the NAS, adds folder.jpg and tells Plex to scan.', 'Choose import folder', async () => {
      const p = await pickFolder('Choose an import folder on this PC');
      if (!p) return;
      await saveSettings((x) => (x.import_path = p));
      go('import', false);
    });
    return;
  }
  $('#impOpen').onclick = () => invoke('open_path', { path: s.import_path });
  $('#impRefresh').onclick = () => go('import', false);
  $('#impAuto').onchange = async (e) => { await saveSettings((x) => (x.auto_import = e.target.checked)); toast(e.target.checked ? 'Auto-import is on.' : 'Auto-import is off.'); };
  $('#impAll').onclick = () => doImport([]);
  view().innerHTML = '<div class="spinner"></div>';
  try { S.importGroups = await call('import_scan'); } catch { view().innerHTML = ''; return; }
  renderNav();
  if (!S.importGroups.length) {
    emptyState('import', 'Nothing waiting', `Drop album folders into ${esc(s.import_path)} and they show up here.`);
    return;
  }
  view().innerHTML = `
    <p class="muted" style="margin:0 0 18px">From ${esc(s.import_path)}. Albums are ${s.import_mode === 'copy' ? 'copied' : 'moved'} into your library as ${esc(s.organize_pattern)}.</p>
    <div class="panel">${S.importGroups.map((g, i) => {
      let pill = '<span class="pill ok">Ready</span>';
      if (g.duplicates && g.duplicates === g.files.length) pill = '<span class="pill">Already in library</span>';
      else if (!g.ready) pill = '<span class="pill warn">Needs tags</span>';
      else if (!g.settled) pill = '<span class="pill blue">Still copying</span>';
      const formats = [...new Set(g.files.map((f) => (f.codec || '').toUpperCase()))].join('/');
      return `<div class="irow">
        <div style="min-width:0">
          <h4>${esc(g.album || g.rel || 'Top of the import folder')}${pill}${g.has_art ? '' : '<span class="pill warn">No cover</span>'}</h4>
          <div class="muted">${[g.artist || 'Unknown artist', g.year || '', plural(g.files.length, 'file'), formats].filter(Boolean).map(esc).join(' • ')}</div>
          ${g.issues.length ? `<div class="small" style="color:var(--amber);margin-top:3px">${g.issues.map(esc).join(', ')}</div>` : ''}
          <div class="path" style="margin-top:3px">Goes to ${esc(g.dest_dir)}</div>
        </div>
        <div class="row">
          <button class="btn sm" data-fix="${i}">${ic('edit')}Fix tags</button>
          <button class="btn sm primary" data-imp="${i}" ${g.ready ? '' : 'disabled'}>Import</button>
        </div>
      </div>`;
    }).join('')}</div>`;
  $$('[data-imp]').forEach((b) => (b.onclick = () => doImport([S.importGroups[+b.dataset.imp].dir])));
  $$('[data-fix]').forEach((b) => (b.onclick = () => {
    const g = S.importGroups[+b.dataset.fix];
    openEditor({
      kind: 'import', album: g.album, artist: g.artist, year: g.year, genre: '', dir: g.dir, art: null,
      tracks: g.files.map((f) => ({ path: f.path, file: f.name, title: f.title, artist: f.artist, track: f.track, disc: f.disc, codec: f.codec })),
      onSaved: async () => { closeDrawer(); go('import', false); },
    });
  }));
}

async function doImport(dirs) {
  try {
    const r = await runJob('import', () => call('import_run', { dirs }));
    const bits = [`${plural(r.files, 'file')} imported`];
    if (r.duplicates) bits.push(`${r.duplicates} already there`);
    if (r.skipped.length) bits.push(`${plural(r.skipped.length, 'folder')} skipped`);
    if (r.plex_scanned) bits.push('Plex is scanning');
    toast(bits.join(', ') + (r.errors.length ? `\n${r.errors.slice(0, 4).join('\n')}` : ''), r.errors.length ? 'warn' : 'ok', 8000);
    await loadAlbums();
    if (!curTrack()) renderDock();
  } catch { /* shown */ }
  if (S.route === 'import') go('import', false);
}

/* =====================================================================
   DEVICES
   ===================================================================== */
function deviceConfig(d) {
  if (S.devCfg[d.key]) return S.devCfg[d.key];
  const c = structuredClone(d.config);
  if (!c.name) c.name = d.name;
  if (!c.profile_id) c.profile_id = d.profile_id;
  c.selection = c.selection || { all: true, artists: [], albums: [], playlists: [], playlist_names: {} };
  c.selection.playlist_names = c.selection.playlist_names || {};
  S.devCfg[d.key] = c;
  return c;
}
function profileOptions(sel) {
  return S.profiles.map((p) => `<option value="${esc(p.id)}" ${p.id === sel ? 'selected' : ''}>${esc(p.name)}${p.builtin ? '' : ' (custom)'}</option>`).join('');
}
function capHtml(d, p) {
  if (!d.total) return '';
  const used = (d.total - d.free) / d.total;
  const add = p ? p.bytes_needed / d.total : 0;
  const over = used + add > 1;
  return `<div class="capbar" role="img" aria-label="${Math.round(used * 100)}% used"><div class="used" style="width:${used * 100}%"></div><div class="add ${over ? 'over' : ''}" style="width:${Math.min(add, 1 - used) * 100}%"></div></div>
    <div class="legend"><span>${fmtBytes(d.total - d.free)} used</span>${p ? `<span class="add">${fmtBytes(p.bytes_needed)} this sync</span>` : ''}<span class="free">${fmtBytes(p ? Math.max(0, d.free - p.bytes_needed) : d.free)} free${p ? ' after' : ''}</span></div>`;
}

async function viewDevice(key) {
  await loadDevices();
  renderNav();
  const d = S.devices.find((x) => x.key === key);
  if (!d) {
    topbar({ icon: 'device', parent: 'Devices', title: 'Not connected' });
    emptyState('device', 'This device isn\'t connected', 'Plug it back in and it reappears in the sidebar.', 'Go home', () => go('home'));
    return;
  }
  const cfg = deviceConfig(d);
  const prof = () => S.profiles.find((p) => p.id === cfg.profile_id) || {};
  topbar({
    icon: d.folder_target ? 'folder' : 'device', parent: 'Devices', title: cfg.name,
    actions: d.folder_target
      ? `<button class="btn ghost" id="dvOpen">${ic('folder')}Open folder</button><button class="btn ghost danger" id="dvRemove">Remove</button>`
      : `<button class="btn ghost" id="dvEject">${ic('eject')}Eject</button>`,
  });
  const warnNote = /firmware|can't|switch|not found/i.test(d.note);
  view().innerHTML = `
    <div class="dev-head">
      <div class="tile">${ic(d.folder_target ? 'folder' : 'device')}</div>
      <div class="info">
        <div class="k">${d.folder_target ? 'Export folder' : 'Device'}</div>
        <input class="dev-name" data-f="name" value="${esc(cfg.name)}" aria-label="Device name">
        <div class="muted">${[d.root, d.label && d.label !== cfg.name ? d.label : '', `Last synced ${fmtAgo(d.config.last_sync)}`].filter(Boolean).map(esc).join(' • ')}</div>
        <div id="dvCap">${capHtml(d)}</div>
      </div>
    </div>
    <div class="dev-actions">
      <button class="btn primary lg" data-act="sync" ${d.connected ? '' : 'disabled'}>${ic('sync')}Sync now</button>
      <button class="btn lg" data-act="preview">Preview</button>
      <span class="muted small" id="dvSaved"></span>
    </div>
    ${d.note ? `<div class="note ${warnNote ? '' : 'info'}" style="margin-bottom:24px;max-width:980px">${esc(d.note)}</div>` : ''}
    <div id="dvPreview"></div>
    <div class="group"><h3>Device type</h3><p class="desc" data-profnote>${esc(prof().notes || '')}</p>
      <div class="panel pad"><select data-f="profile" style="width:100%;max-width:520px">${profileOptions(cfg.profile_id)}</select></div></div>
    <div class="group"><h3>What to sync</h3><p class="desc">Everything, or just the artists, albums and Plex playlists you pick.</p>
      <div class="panel pad">
        <div class="seg" role="group" aria-label="What to sync"><button data-mode="all" class="${cfg.selection.all ? 'on' : ''}">All music</button><button data-mode="pick" class="${cfg.selection.all ? '' : 'on'}">Choose music</button></div>
        <div data-picker class="${cfg.selection.all ? 'hidden' : ''}"></div>
      </div></div>
    <div class="group"><h3>Options</h3>
      <div class="panel pad stack">
        <label class="check"><input type="checkbox" data-f="delete_removed" ${cfg.delete_removed ? 'checked' : ''}> Remove music I've unselected (only files Plexora put there)</label>
        <label class="check"><input type="checkbox" data-f="write_playlists" ${cfg.write_playlists ? 'checked' : ''}> Write Plex playlists as playlist files</label>
      </div></div>`;
  const v = view();
  const readForm = () => {
    cfg.name = $('[data-f="name"]', v).value.trim() || d.name;
    cfg.profile_id = $('[data-f="profile"]', v).value;
    cfg.delete_removed = $('[data-f="delete_removed"]', v).checked;
    cfg.write_playlists = $('[data-f="write_playlists"]', v).checked;
    return cfg;
  };
  const save = async () => { await call('save_device', { key: d.key, config: readForm() }); };
  const resetPreview = () => { $('#dvPreview').innerHTML = ''; $('#dvCap').innerHTML = capHtml(d); };
  const autosave = debounce(async () => {
    try { await save(); $('#dvSaved').textContent = 'Saved'; setTimeout(() => { const e = $('#dvSaved'); if (e) e.textContent = ''; }, 1500); renderNav(); } catch { /* shown */ }
  }, 500);
  const changed = () => { resetPreview(); autosave(); };
  $('[data-f="name"]', v).oninput = () => { $('#topbar .title').textContent = $('[data-f="name"]', v).value || d.name; autosave(); };
  $('[data-f="profile"]', v).onchange = () => { readForm(); $('[data-profnote]', v).textContent = prof().notes || ''; changed(); };
  $$('[data-f="delete_removed"], [data-f="write_playlists"]', v).forEach((c) => (c.onchange = changed));
  $$('[data-mode]', v).forEach((b) => (b.onclick = () => {
    const all = b.dataset.mode === 'all';
    cfg.selection.all = all;
    $$('[data-mode]', v).forEach((x) => x.classList.toggle('on', x === b));
    $('[data-picker]', v).classList.toggle('hidden', all);
    if (!all) renderPicker(v, cfg, changed);
    changed();
  }));
  if (!cfg.selection.all) renderPicker(v, cfg, changed);

  const eject = $('#dvEject');
  if (eject) eject.onclick = async () => { try { await call('eject_device', { key: d.key }); toast(`${cfg.name} can be unplugged.`, 'ok'); setTimeout(async () => { await loadDevices(); go('home'); }, 1500); } catch { /* shown */ } };
  const open = $('#dvOpen');
  if (open) open.onclick = () => invoke('open_path', { path: d.root });
  const remove = $('#dvRemove');
  if (remove) remove.onclick = async () => { await call('remove_folder_target', { key: d.key }); delete S.devCfg[d.key]; await loadDevices(); go('home'); };

  $('[data-act="preview"]', v).onclick = async () => {
    try {
      await save();
      $('#dvPreview').innerHTML = '<div class="spinner" style="margin-bottom:24px"></div>';
      const p = await call('sync_preview', { key: d.key });
      $('#dvCap').innerHTML = capHtml(d, p);
      $('#dvPreview').innerHTML = `<div class="group"><h3>This sync</h3>
        ${p.fits ? '' : `<div class="note bad" style="margin-bottom:12px">Not enough space: it needs ${fmtBytes(p.bytes_needed)} and ${fmtBytes(p.free)} is free. Choose less music or a space-saver profile.</div>`}
        <div class="stats">
          <div class="stat"><b>${p.tracks.toLocaleString()}</b><span>tracks selected, ${plural(p.albums, 'album')}</span></div>
          <div class="stat blue"><b>${p.to_convert.toLocaleString()}</b><span>to convert</span></div>
          <div class="stat"><b>${p.to_copy.toLocaleString()}</b><span>to copy as-is</span></div>
          <div class="stat"><b>${p.unchanged.toLocaleString()}</b><span>already on the device</span></div>
          <div class="stat ${p.to_delete ? 'warn' : ''}"><b>${p.to_delete.toLocaleString()}</b><span>to remove</span></div>
        </div>
        ${p.warnings.map((w) => `<div class="note" style="margin-top:10px">${esc(w)}</div>`).join('')}</div>`;
    } catch { resetPreview(); }
  };
  $('[data-act="sync"]', v).onclick = async () => {
    try {
      await save();
      const r = await runJob('sync', () => call('sync_run', { key: d.key }), cfg.name);
      const bits = [];
      if (r.copied) bits.push(`${r.copied} copied`);
      if (r.converted) bits.push(`${r.converted} converted`);
      if (r.deleted) bits.push(`${r.deleted} removed`);
      if (r.art_written) bits.push(`${r.art_written} folder.jpg`);
      if (r.playlists) bits.push(plural(r.playlists, 'playlist'));
      if (!bits.length) bits.push('already up to date');
      toast(`${r.cancelled ? 'Sync stopped' : `Synced ${cfg.name}`}: ${bits.join(', ')} in ${fmtDur(r.seconds)}${r.errors.length ? `\n${r.errors.length} problem(s):\n${r.errors.slice(0, 5).join('\n')}` : ''}`, r.errors.length ? 'warn' : 'ok', 10000);
      if (S.route === `device:${key}`) go(S.route, false);
    } catch { /* shown */ }
  };
}

async function renderPicker(root, cfg, onChange) {
  const sel = cfg.selection;
  const box = $('[data-picker]', root);
  const artistCounts = new Map();
  S.albums.forEach((a) => artistCounts.set(a.artist, (artistCounts.get(a.artist) || 0) + 1));
  const artists = [...artistCounts.keys()].sort((a, b) => a.localeCompare(b));
  box.innerHTML = `<div class="picker">
    ${['artists', 'albums', 'playlists'].map((k) => `<div class="col"><b>${{ artists: 'Artists', albums: 'Albums', playlists: 'Plex playlists' }[k]} <span class="dim small" data-count="${k}"></span></b><div class="selected-chips" data-chips="${k}"></div><input type="search" placeholder="Filter ${k}" data-q="${k}"><div class="list" data-list="${k}"></div></div>`).join('')}
  </div>`;
  const sources = {
    artists: () => artists.map((a) => ({ v: a, label: a, extra: plural(artistCounts.get(a), 'album') })),
    albums: () => S.albums.map((a) => ({ v: a.id, label: a.album, extra: a.artist })),
    playlists: () => (S.plexPlaylists || []).map((p) => ({ v: p.key, label: p.title, extra: plural(p.count, 'track') })),
  };
  const arr = (k) => sel[k] || (sel[k] = []);
  const labelOf = (k, v) => {
    if (k === 'albums') { const a = S.albumById.get(v); return a ? a.album : v; }
    if (k === 'playlists') return sel.playlist_names[v] || v;
    return v;
  };
  const draw = (k) => {
    const q = ($(`[data-q="${k}"]`, box).value || '').toLowerCase();
    const chosen = new Set(arr(k));
    const items = sources[k]().filter((it) => !q || `${it.label} ${it.extra}`.toLowerCase().includes(q));
    const shown = items.slice(0, 250);
    $(`[data-list="${k}"]`, box).innerHTML = shown.map((it) => `<div class="li" data-v="${esc(it.v)}"><input type="checkbox" ${chosen.has(it.v) ? 'checked' : ''} tabindex="-1"><span class="ellipsis" style="flex:1">${esc(it.label)}</span><span class="dim small ellipsis" style="max-width:45%">${esc(it.extra)}</span></div>`).join('')
      + (items.length > shown.length ? `<div class="li dim small">${(items.length - shown.length).toLocaleString()} more. Type to filter.</div>` : '')
      + (!items.length ? `<div class="li dim small">${k === 'playlists' && !S.plexPlaylists ? 'Connect Plex to pick playlists' : 'Nothing here'}</div>` : '');
    $(`[data-chips="${k}"]`, box).innerHTML = [...chosen].map((v) => `<span class="pill blue" data-rm="${esc(v)}" title="Remove">${esc(labelOf(k, v))} ×</span>`).join('');
    $(`[data-count="${k}"]`, box).textContent = chosen.size ? `(${chosen.size})` : '';
  };
  for (const k of Object.keys(sources)) {
    $(`[data-q="${k}"]`, box).oninput = debounce(() => draw(k), 120);
    $(`[data-list="${k}"]`, box).onclick = (e) => {
      const li = e.target.closest('.li[data-v]');
      if (!li) return;
      const v = li.dataset.v;
      const a = arr(k);
      const i = a.indexOf(v);
      if (i >= 0) a.splice(i, 1);
      else {
        a.push(v);
        if (k === 'playlists') { const p = (S.plexPlaylists || []).find((x) => x.key === v); if (p) sel.playlist_names[v] = p.title; }
      }
      draw(k);
      onChange();
    };
    $(`[data-chips="${k}"]`, box).onclick = (e) => {
      const c = e.target.closest('[data-rm]');
      if (!c) return;
      const a = arr(k);
      const i = a.indexOf(c.dataset.rm);
      if (i >= 0) a.splice(i, 1);
      draw(k);
      onChange();
    };
    draw(k);
  }
  if (!S.plexPlaylists && S.settings.plex.server_url) {
    await loadPlaylists();
    draw('playlists');
  }
}

function addFolderTarget() {
  const m = modal('Add export folder', `
    <p class="muted" style="margin-top:0">A folder that gets a converted copy of your music, for software that does its own syncing: the Zune software, or iTunes and Apple Devices for iPods on Apple's firmware. It also works for an SD card or USB drive you want to treat like a player.</p>
    <div class="stack">
      <label class="stack" style="gap:4px"><span class="muted small">Name</span><input type="text" id="ftName" value="Zune export"></label>
      <label class="stack" style="gap:4px"><span class="muted small">Folder</span><div class="row"><input type="text" id="ftPath" style="flex:1" placeholder="C:\\Users\\you\\Music\\Zune export"><button class="btn" id="ftBrowse">Browse</button></div></label>
      <label class="stack" style="gap:4px"><span class="muted small">Device type</span><select id="ftProfile">${profileOptions('zune-export')}</select></label>
      <div class="muted small">Then in the Zune software open Settings > Software > Collection and add this folder. In iTunes use File > Add Folder to Library.</div>
    </div>`, '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="ftAdd">Add folder</button>');
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#ftProfile', m).onchange = (e) => {
    const n = $('#ftName', m);
    if (e.target.value === 'itunes-export' && n.value === 'Zune export') n.value = 'iTunes export';
    if (e.target.value === 'zune-export' && n.value === 'iTunes export') n.value = 'Zune export';
  };
  $('#ftBrowse', m).onclick = async () => { const p = await pickFolder('Choose the export folder'); if (p) $('#ftPath', m).value = p; };
  $('#ftAdd', m).onclick = async () => {
    try {
      const key = await call('add_folder_target', { name: $('#ftName', m).value, path: $('#ftPath', m).value, profile: $('#ftProfile', m).value });
      closeModal();
      S.settings = await call('get_settings');
      await loadDevices();
      go(`device:${key}`);
    } catch { /* shown */ }
  };
}

/* =====================================================================
   PLEX
   ===================================================================== */
async function viewPlex() {
  topbar({ icon: 'plex', title: 'Plex' });
  view().innerHTML = '<div class="spinner"></div>';
  const st = await call('plex_status', {}, { quiet: true }).catch(() => ({}));
  // After the status: checking it may have found the server at a new address.
  S.settings = await call('get_settings');
  const p = S.settings.plex;
  let html = '';
  if (!st.signed_in) {
    html += `<div class="group"><h3>Connect to Plex</h3><p class="desc">Sign in with your Plex account (opens your browser), or enter the server address and a token.</p>
      <div class="panel pad"><button class="btn primary lg" id="pxSignIn">Sign in with Plex</button></div></div>
      <div class="group"><h3>Connect manually</h3><div class="panel">
        <div class="prow"><label for="pxUrl">Server address</label><div class="ctl"><input type="text" id="pxUrl" placeholder="http://192.168.1.20:32400"></div></div>
        <div class="prow"><label for="pxToken">Token</label><div class="ctl"><input type="password" id="pxToken" placeholder="X-Plex-Token"><button class="btn" id="pxManual">Connect</button></div></div>
      </div></div>`;
  } else {
    const remoteMode = p.connect === 'remote';
    const tried = st.tried || [];
    const where = st.via === 'relay' ? ' • through Plex\'s relay' : st.via === 'outside' ? (remoteMode ? ' • remote address' : ' • from outside your home network') : '';
    const state = st.connected
      ? `<span class="pill ok">Connected</span> <span class="muted" style="word-break:break-all">${esc(p.server_url)} • Plex ${esc(st.version)}${where}</span>`
      : p.server_url ? `<span class="pill bad">Can't reach the server</span> <span class="muted" style="word-break:break-all">${esc(st.error || p.server_url)}</span>` : '<span class="pill warn">Signed in. Pick a server below.</span>';
    // Android 17 keeping the app off the home network (see lanState). Not needed when set to use
    // the remote address.
    const lan = remoteMode ? 'na' : lanState();
    if (lan === 'ask' || lan === 'blocked') {
      html += `<div class="group"><h3>Home network access</h3><div class="panel pad">
        <p style="margin-top:0">Android is keeping Plexora off your home network, so it can't reach your Plex server at its home address${st.via === 'relay' ? ' and goes through Plex\'s relay instead, where songs play as MP3s' : ''}. Allow local network access (Android may call it "Nearby devices").</p>
        <button class="btn primary" id="pxLan">${lan === 'blocked' ? 'Open settings' : 'Allow'}</button>
        ${lan === 'blocked' ? '<p class="muted small">Android won\'t ask again. In the settings, open Permissions, then Nearby devices, and choose Allow.</p>' : ''}</div></div>`;
    }
    html += `<div class="group"><h3>Server</h3><div class="panel pad">
      <div class="row between"><div><div style="font:700 20px var(--font-display)">${esc(st.server_name || 'Plex')}</div><div class="row" style="margin-top:4px;gap:8px">${state}</div></div>
        <div class="row"><button class="btn ghost" id="pxChange">Change server</button><button class="btn ghost danger" id="pxOut">Sign out</button></div></div>
      <div id="pxServers" class="${p.server_url && st.connected ? 'hidden' : ''}" style="margin-top:14px"></div></div></div>`;
    const triedText = tried.length ? ` Tried just now, with no answer: ${tried.map((u) => esc(u)).join(', ')}.` : '';
    const remoteHow = 'In Plex on the server, open Settings, then Remote Access: it should say "Fully accessible outside your network" (Enable Remote Access if it\'s off).';
    if (p.server_url) {
      const remoteNote = !st.connected ? ''
        : st.via === 'outside' ? 'Connected at the remote address.'
        : `The remote address isn't answering from here, so Plexora is using ${st.via === 'relay' ? 'Plex\'s relay (songs play as MP3s)' : 'the home address'} for now.${triedText} ${remoteHow}`;
      html += `<div class="group"><h3>Connection</h3><p class="desc">Which of the server's addresses Plexora uses when more than one answers.</p><div class="panel">
        <div class="prow"><label for="pxConnect">Connect using</label><div class="ctl"><select id="pxConnect" style="max-width:100%">
          <option value=""${remoteMode ? '' : ' selected'}>Automatic</option>
          <option value="remote"${remoteMode ? ' selected' : ''}>Remote address only</option>
        </select></div></div></div>
        <p class="desc" style="margin-top:10px;word-break:break-word">${remoteMode ? `${remoteNote}${remoteNote && st.via !== 'outside' ? ' <button class="btn sm" id="pxRetry">Try again</button>' : ''}` : 'Automatic uses the home address at home and the remote one away. Remote address only uses Remote Access everywhere: it needs Remote Access on the server, and at home a router that lets devices reach its own public address.'}</p></div>`;
    }
    if (st.connected && st.via === 'relay' && !remoteMode) {
      html += `<div class="group"><h3>Why songs play as MP3</h3><div class="panel pad" style="word-break:break-word">
        <p style="margin-top:0">Plexora can't reach your server directly from this network, so it goes through Plex's relay. The relay is slower, and Plex won't send the original files through it, so songs play as Plex's MP3 conversion (320 kbps).</p>
        <p><b>At home:</b> Plexora switches to the server's home address by itself once it answers.${lan === 'ask' || lan === 'blocked' ? ' Allow home network access above first.' : ''}${triedText} If the server has another address, type it under Change server, for example http://192.168.1.20:32400.</p>
        <p><b>Away from home:</b> turn on Remote Access. ${remoteHow} Plexora can then reach the server directly and play the original files.</p>
        <button class="btn" id="pxHome">Try again</button></div></div>`;
    }
  }
  if (st.connected) {
    html += `<div class="group"><h3>Music library</h3><p class="desc">${IS_ANDROID ? 'Which Plex library holds your music. Its albums, artists and songs fill the Library pages.' : 'Which Plex library holds this music, and how Plex sees its folder compared to this PC. The mapping lets playlists and folder scans find the right files.'}</p>
      <div class="panel">
        <div class="prow"><label for="pxSection">Plex library</label><div class="ctl"><select id="pxSection"><option>Loading…</option></select></div></div>
        <div class="prow desktop-only"><label for="pxSrv">Plex sees the folder as</label><div class="ctl"><input type="text" id="pxSrv" value="${esc(p.server_prefix)}" placeholder="/volume1/music"></div></div>
        <div class="prow desktop-only"><label for="pxLoc">This PC sees it as</label><div class="ctl"><input type="text" id="pxLoc" value="${esc(p.local_prefix)}" placeholder="${esc(S.settings?.library_path || '\\\\DS920\\music')}"><button class="btn" id="pxMapSave">Save</button></div></div>
        <div class="prow"><span class="k">Maintenance</span><div class="ctl"><button class="btn" id="pxScan">${ic('sync')}Scan library now</button><button class="btn" id="pxTrash">Empty trash</button><button class="btn" id="pxDups">Find duplicate songs</button></div></div>
      </div></div>
      <div class="group"><h3>Albums without artwork</h3><p class="desc">Albums Plex shows without a cover. Ask Plex to refresh them.</p>
        <div class="panel pad"><button class="btn" id="pxArt">${ic('image')}Find albums without artwork</button><div id="pxArtList" style="margin-top:12px"></div></div></div>`;
  }
  view().innerHTML = html;

  if (!st.signed_in) {
    $('#pxSignIn').onclick = plexSignIn;
    $('#pxManual').onclick = async () => {
      try {
        S.settings = await call('plex_use_server', { url: $('#pxUrl').value, token: $('#pxToken').value, name: '' });
        toast('Connected to Plex.', 'ok');
        await loadPlaylists();
        go('plex', false);
      } catch { /* shown */ }
    };
    return;
  }
  $('#pxOut').onclick = async () => { S.settings = await call('plex_sign_out'); S.plexPlaylists = null; await loadAlbums(); renderDock(); go('plex', false); };
  $('#pxChange').onclick = () => { $('#pxServers').classList.remove('hidden'); loadServers(); };
  if ($('#pxLan')) $('#pxLan').onclick = lanAsk;
  $$('#pxHome, #pxRetry').forEach((b) => (b.onclick = async () => {
    b.disabled = true;
    b.textContent = 'Trying…';
    await plexCheckAddress(true);
    if (S.route === 'plex') go('plex', false);
  }));
  if ($('#pxConnect')) {
    $('#pxConnect').onchange = async (e) => {
      e.target.disabled = true;
      try { await saveSettings((s) => (s.plex.connect = e.target.value)); } catch { e.target.disabled = false; return; }
      await plexCheckAddress(true);
      if (S.route === 'plex') go('plex', false);
    };
  }
  if (!(p.server_url && st.connected)) loadServers();
  if (!st.connected) return;
  call('plex_sections', {}, { quiet: true }).then((secs) => {
    const sel = $('#pxSection');
    if (!sel) return;
    sel.innerHTML = '<option value="">Choose a library</option>' + secs.map((s) => `<option value="${esc(s.key)}" ${s.key === p.section_key ? 'selected' : ''}>${esc(s.title)} (${esc(s.locations.join(', '))})</option>`).join('');
    sel.onchange = async () => {
      if (!sel.value) return;
      S.settings = await call('plex_select_section', { key: sel.value });
      $('#pxSrv').value = S.settings.plex.server_prefix;
      $('#pxLoc').value = S.settings.plex.local_prefix;
      toast(`Using "${S.settings.plex.section_title}".`, 'ok');
      // A library browsed in Plex is now this one.
      if (S.source !== 'local') {
        await loadAlbums();
        if (!curTrack()) renderDock();
        if (S.albums.length) toast(`${plural(S.albums.length, 'album')} ready in your Library.`, 'ok');
      }
    };
  }).catch(() => {});
  $('#pxMapSave').onclick = async () => {
    await saveSettings((s) => { s.plex.server_prefix = $('#pxSrv').value.trim(); s.plex.local_prefix = $('#pxLoc').value.trim(); });
    toast('Path mapping saved.', 'ok');
  };
  $('#pxScan').onclick = async () => { await call('plex_scan'); toast('Plex is scanning your music library.', 'ok'); };
  $('#pxTrash').onclick = async () => { await call('plex_empty_trash'); toast('Plex trash emptied.', 'ok'); };
  $('#pxDups').onclick = () => go('duplicates');
  $('#pxArt').onclick = loadMissingArt;
}

async function loadServers() {
  const box = $('#pxServers');
  if (!box) return;
  box.innerHTML = '<div class="spinner"></div>';
  try {
    const servers = await call('plex_servers');
    if (!servers.length) { box.innerHTML = '<p class="muted">No servers found on your Plex account.</p>'; return; }
    box.innerHTML = servers.map((s, i) => `<div class="result"><div class="grow"><b>${esc(s.name)}</b> ${s.owned ? '' : '<span class="pill">Shared</span>'}
        <div class="row" style="margin-top:6px">${s.connections.map((c, j) => `<button class="btn sm ${j === 0 ? 'primary' : ''}" data-s="${i}" data-c="${j}">${c.local ? 'Local' : c.relay ? 'Relay' : 'Remote'}: ${esc(c.uri.replace(/^https?:\/\//, '').slice(0, 46))}</button>`).join('')}</div></div></div>`).join('')
      + '<div class="row" style="margin-top:12px"><input type="text" id="pxUrl2" placeholder="Or type an address: http://192.168.1.20:32400" style="flex:1"><button class="btn" id="pxUse2">Connect</button></div>';
    $$('[data-s]', box).forEach((b) => (b.onclick = async () => {
      const s = servers[+b.dataset.s];
      const c = s.connections[+b.dataset.c];
      b.disabled = true;
      try {
        S.settings = await call('plex_use_server', { url: c.uri, token: s.token, name: s.name });
        toast(`Connected to ${s.name}.`, 'ok');
        await Promise.all([loadPlaylists(), loadAlbums()]);
        renderNav();
        go('plex', false);
      } catch { b.disabled = false; }
    }));
    $('#pxUse2').onclick = async () => {
      try { S.settings = await call('plex_use_server', { url: $('#pxUrl2').value, token: '', name: '' }); await loadPlaylists(); go('plex', false); } catch { /* shown */ }
    };
  } catch { box.innerHTML = ''; }
}

async function plexSignIn() {
  let pin;
  try { pin = await call('plex_pin_start'); } catch { return; }
  let stop = false;
  modal('Sign in with Plex', `<p>Your browser opened Plex's sign-in page. Approve Plexora there and come back; this closes by itself.</p>
    <p class="muted small">If the browser didn't open, <a href="#" id="pxLink">open the sign-in page</a>. Code: ${esc(pin.code)}</p><div class="spinner"></div>`);
  S.onModalClose = () => { stop = true; };
  $('#pxLink').onclick = (e) => { e.preventDefault(); invoke('open_path', { path: pin.url }); };
  for (let i = 0; i < 150 && !stop; i++) {
    await new Promise((r) => setTimeout(r, 2000));
    if (stop) return;
    const ok = await invoke('plex_pin_check', { id: pin.id }).catch(() => false);
    if (ok) {
      S.onModalClose = null;
      closeModal();
      toast('Signed in to Plex.', 'ok');
      go('plex', false);
      return;
    }
  }
}

async function loadMissingArt() {
  const box = $('#pxArtList');
  box.innerHTML = '<div class="spinner"></div>';
  try {
    const list = await call('plex_missing_art');
    if (!list.length) { box.innerHTML = '<p class="muted">Every album in Plex has artwork.</p>'; return; }
    box.innerHTML = `<div class="row between" style="margin-bottom:8px"><span class="muted">${plural(list.length, 'album')} without artwork</span><button class="btn sm" id="pxArtAll">Refresh all</button></div>
      <div class="list" style="max-height:340px">${list.map((a, i) => `<div class="li"><span style="flex:1"><b>${esc(a.title)}</b> <span class="muted">${esc(a.artist)}${a.year ? ` (${a.year})` : ''}</span></span><button class="btn sm" data-ref="${i}">Refresh</button></div>`).join('')}</div>`;
    const refresh = async (a, b) => { if (b) b.disabled = true; await call('plex_refresh_item', { key: a.key }, { quiet: true }).catch(() => {}); if (b) b.textContent = 'Asked'; };
    $$('[data-ref]', box).forEach((b) => (b.onclick = () => refresh(list[+b.dataset.ref], b)));
    $('#pxArtAll').onclick = async (e) => {
      e.target.disabled = true;
      for (const [i, a] of list.entries()) await refresh(a, $(`[data-ref="${i}"]`, box));
      toast('Plex is refreshing those albums. If covers still don\'t appear, embed one with the album editor and rescan.', 'ok', 8000);
    };
  } catch { box.innerHTML = ''; }
}

/* =====================================================================
   DUPLICATES: songs the Plex library has more than once
   =====================================================================
   Found by artist, title and length (core/src/duplicates.rs), the best sounding copy of each at the
   top. Every copy starts as Keep; the ones set to Delete go, file and all, once that's confirmed.
   Keep both keeps all the copies of a song and never brings it up again, on any device: that's a
   label on its songs in Plex. They're under Kept, to change one's mind.
   One copy of each song always stays: the page won't mark the last one, and the core looks again
   that it's there before deleting the others. */
const DUPS = { found: null, loading: false, error: '', show: 'all', most: 100, out: new Set(), busy: null, of: '' }; // of: the server and library they're in; out: the copies to delete; busy: { done, total, stop } while they go
const DUP_SHOWS = [['all', 'All'], ['same', 'On the same album'], ['other', 'On different albums'], ['kept', 'Kept']];
const dupId = (c) => `${c.id.key}/${c.id.media}`;
const dupList = () => (DUPS.show === 'kept' ? DUPS.found?.kept || [] : (DUPS.found?.songs || []).filter((d) => DUPS.show === 'all' || d.same_album === (DUPS.show === 'same')));
const dupMarked = () => (DUPS.found?.songs || []).flatMap((d) => d.copies.filter((c) => DUPS.out.has(dupId(c))));
const dupBytes = (l) => l.reduce((n, c) => n + c.size, 0);
const dupHere = () => S.route === 'duplicates';

async function viewDuplicates() {
  topbar({ icon: 'cleanup', parent: 'Library', title: 'Duplicates', actions: '<button class="btn" id="duAgain" hidden>Search again</button>' });
  if (!S.settings?.plex?.section_key) {
    emptyState('plex', 'Connect to Plex', 'Plexora looks for duplicates in your Plex library. Connect Plex and pick your music library first.', 'Connect Plex', () => go('plex'));
    return;
  }
  $('#duAgain').onclick = dupSearch;
  if ((!DUPS.found || DUPS.of !== dupOf()) && !DUPS.loading && !DUPS.busy) dupSearch(); else drawDups();
}
const dupOf = () => `${S.settings.plex.server_id}|${S.settings.plex.section_key}`;
async function dupSearch() {
  if (DUPS.loading || DUPS.busy) return;
  Object.assign(DUPS, { found: null, loading: true, error: '', most: 100, of: dupOf() });
  DUPS.out.clear();
  drawDups();
  try { DUPS.found = await invoke('duplicates'); } catch (e) { DUPS.error = String(e); }
  DUPS.loading = false;
  drawDups();
}
// (a song's versions have the same key: the address tells them apart)
const dupOn = (t) => { const now = curTrack(); return !!now && now.key === t.key && now.stream_url === t.stream_url; };
const dupPlayBtn = (t) => (dupOn(t) && !P.audio.paused ? `${ic('pause')}<span>Pause</span>` : `${ic('play')}<span>Play</span>`);
/** The Play buttons say what's playing now. */
function dupMark() {
  if (!dupHere() || !DUPS.found) return;
  const list = dupList();
  $$('[data-du] [data-du-play]').forEach((b) => { const d = list[+b.closest('[data-du]').dataset.du]; if (d) b.innerHTML = dupPlayBtn(d.copies[+b.closest('[data-copy]').dataset.copy].song); });
}
// Keeps all the copies of a song for good (it's not brought up again), or brings it up again.
async function dupKeep(d, keep) {
  const f = DUPS.found;
  const [from, to] = keep ? ['songs', 'kept'] : ['kept', 'songs'];
  if (DUPS.busy || !f[from].includes(d)) return;
  const move = (a, b) => {
    f[a] = f[a].filter((x) => x !== d);
    f[b] = [...f[b], d].sort((x, y) => x.artist.localeCompare(y.artist) || x.title.localeCompare(y.title));
    if (!f.kept.length && DUPS.show === 'kept') DUPS.show = 'all';
    if (DUPS.found === f) drawDups();
  };
  d.copies.forEach((c) => DUPS.out.delete(dupId(c)));
  move(from, to);
  try { await invoke('duplicates_keep', { keys: [...new Set(d.copies.map((c) => c.id.key))], keep }); } catch (e) { move(to, from); toast(`Couldn't save that. ${e}`, 'warn', 8000); return; }
  if (keep) toast(`Kept. "${d.title}" won't come up again.`, 'ok', 6000, { label: 'Undo', run: () => dupKeep(d, false) });
}
function dupCard(d, i) {
  const kept = DUPS.show === 'kept';
  const best = d.copies[0], next = d.copies[1];
  const better = best.lossless !== next.lossless || best.song.bitrate > next.song.bitrate;
  return `<section class="du-song" data-du="${i}">
    <div class="du-h"><span class="tr-t"><b>${esc(d.title)}</b><small><span>${esc(d.artist)}</span></small></span><span class="du-acts">${kept ? '<button class="btn sm" data-du-ask>Bring up again</button>'
    : `<button class="btn sm" data-du-both>${d.copies.length === 2 ? 'Keep both' : `Keep all ${d.copies.length}`}</button><button class="btn sm ghost" data-du-top>Keep only the top one</button>`}</span></div>
    ${d.copies.map((c, j) => {
    const t = c.song, out = DUPS.out.has(dupId(c));
    const about = [fmtFormat(t), fmtBytes(c.size), fmtDur(t.duration), c.plays && plural(c.plays, 'play'), t.rating && `★ ${t.rating / 2}`].filter(Boolean).join(' • ');
    return `<div class="du-copy${out ? ' out' : ''}" data-copy="${j}">
      <span class="du-art">${t.art_url ? `<img src="${esc(t.art_url)}" alt="" loading="lazy">` : ic('tracks')}</span>
      <div class="du-t"><b>${esc(t.album || 'No album')}${c.year ? ` <span>${c.year}</span>` : ''}${j === 0 && better ? ' <em class="pill ok">Best quality</em>' : ''}</b>
        ${t.title !== d.title ? `<small>${esc(t.title)}</small>` : ''}<small>${esc(about)}</small><small class="du-file" title="${esc(c.id.file)}">${esc(c.id.file)}</small></div>
      <button class="btn du-play" data-du-play>${dupPlayBtn(t)}</button>
      ${kept ? '' : `<div class="seg du-seg" role="group" aria-label="This copy"><button data-du-set="keep" class="${out ? '' : 'on'}" aria-pressed="${!out}">Keep</button><button data-du-set="out" class="${out ? 'on' : ''}" aria-pressed="${out}">Delete</button></div>`}
    </div>`;
  }).join('')}</section>`;
}
function dupBar() {
  const box = $('#duBar');
  if (!box) return;
  const marked = dupMarked();
  const b = DUPS.busy;
  $('#duAgain').hidden = !!b || DUPS.loading;
  $('#duPage').classList.toggle('busy', !!b);
  box.innerHTML = b ? `<div class="selbar"><b>Deleting ${b.done.toLocaleString()} of ${plural(b.total, 'file')}…</b><button class="btn sm" id="duStop"${b.stop ? ' disabled' : ''}>${b.stop ? 'Stopping…' : 'Stop'}</button></div>`
    : marked.length ? `<div class="selbar"><b>${plural(marked.length, 'file')} to delete • ${fmtBytes(dupBytes(marked))}</b><button class="btn sm ghost" id="duClear">Keep all</button><button class="btn sm danger" id="duGo"${DUPS.found.allowed ? '' : ' disabled'}>Delete…</button></div>` : '';
  if (b) $('#duStop').onclick = () => { b.stop = true; dupBar(); };
  else if (marked.length) {
    $('#duClear').onclick = () => { DUPS.out.clear(); drawDups(); };
    $('#duGo').onclick = dupSure;
  }
}
function drawDups() {
  if (!dupHere()) return;
  $('#duAgain').hidden = DUPS.loading || !!DUPS.busy;
  if (DUPS.loading) { view().innerHTML = '<div class="empty"><div class="spinner"></div><p>Looking through every song in your Plex library…</p></div>'; return; }
  if (DUPS.error) { emptyState('cleanup', "Couldn't look for duplicates", esc(DUPS.error), 'Try again', dupSearch); return; }
  const { songs, kept, allowed, checked } = DUPS.found;
  if (!songs.length && kept.length && DUPS.show !== 'kept') {
    emptyState('check', 'No duplicates left to go through', `You kept every copy of ${plural(kept.length, 'song')}. ${kept.length === 1 ? "It won't" : "They won't"} come up again.`, 'Show what you kept', () => { DUPS.show = 'kept'; drawDups(); });
    return;
  }
  if (!songs.length && !kept.length) { emptyState('check', 'No duplicates', `Plexora looked through ${plural(checked, 'song')} and none is in your library more than once.`); return; }
  const list = dupList();
  const count = { all: songs.length, same: songs.filter((d) => d.same_album).length, kept: kept.length };
  count.other = count.all - count.same;
  view().innerHTML = `<div class="du-page" id="duPage">
    <p class="muted du-about">${DUPS.show === 'kept' ? 'You kept every copy of these, so they don\'t come up any more, on any of your devices.' : `${songs.length === 1 ? '1 song is' : `${songs.length.toLocaleString()} songs are`} in your library more than once: same artist, same title and about the same length. The best sounding copy is at the top. Nothing is deleted until you confirm it.`}</p>
    ${allowed ? '' : '<div class="note du-about">Your Plex server doesn\'t let apps delete files. Its owner can change that in Plex: Settings, then Library, then "Allow media deletion". Then search again.</div>'}
    <div class="du-tools"><div class="pills" role="group" aria-label="Which duplicates">${DUP_SHOWS.filter(([k]) => k !== 'kept' || kept.length).map(([k, l]) => `<button data-du-show="${k}" class="${DUPS.show === k ? 'on' : ''}">${l} (${count[k].toLocaleString()})</button>`).join('')}</div>
      ${list.length > 1 && DUPS.show !== 'kept' ? `<button class="btn sm" id="duTop">Keep only the top one of all ${list.length.toLocaleString()}</button>` : ''}</div>
    ${DUPS.show === 'other' && list.length ? '<p class="muted small du-about">These are often on a single or a greatest hits as well as on the album. Deleting one leaves a gap on the album it was on.</p>' : ''}
    <div id="duBar"></div>
    ${list.slice(0, DUPS.most).map(dupCard).join('') || '<p class="muted">None of these.</p>'}
    ${list.length > DUPS.most ? `<button class="btn" id="duMore">Show more (${(list.length - DUPS.most).toLocaleString()} left)</button>` : ''}</div>`;
  dupBar();
  $$('[data-du-show]').forEach((b) => (b.onclick = () => { Object.assign(DUPS, { show: b.dataset.duShow, most: 100 }); drawDups(); }));
  if ($('#duMore')) $('#duMore').onclick = () => { DUPS.most += 100; drawDups(); };
  const topOnly = (d) => d.copies.forEach((c, j) => { if (j) DUPS.out.add(dupId(c)); else DUPS.out.delete(dupId(c)); });
  if ($('#duTop')) $('#duTop').onclick = () => { if (DUPS.busy) return; list.forEach(topOnly); drawDups(); };
  $('#duPage').onclick = (e) => {
    const card = e.target.closest('[data-du]');
    if (!card) return;
    const d = list[+card.dataset.du];
    const c = d.copies[+e.target.closest('[data-copy]')?.dataset.copy];
    if (e.target.closest('[data-du-play]')) { if (dupOn(c.song)) togglePlay(); else playTracks([{ ...c.song }], 0, false); dupMark(); return; }
    if (DUPS.busy) return;
    if (e.target.closest('[data-du-both], [data-du-ask]')) { dupKeep(d, !!e.target.closest('[data-du-both]')); return; }
    const set = e.target.closest('[data-du-set]')?.dataset.duSet;
    if (e.target.closest('[data-du-top]')) topOnly(d);
    else if (set === 'keep') DUPS.out.delete(dupId(c));
    else if (set === 'out' && !DUPS.out.has(dupId(c))) {
      const others = d.copies.filter((x) => x !== c);
      if (others.every((x) => DUPS.out.has(dupId(x)))) {
        // The last one kept: of two, the other stays instead.
        if (others.length > 1) { toast('One copy has to stay. Set another one to Keep first.', 'warn'); return; }
        DUPS.out.delete(dupId(others[0]));
      }
      DUPS.out.add(dupId(c));
    } else return;
    const at = [set && `[data-copy="${d.copies.indexOf(c)}"] [data-du-set="${set}"]`, '[data-du-top]'].find(Boolean);
    card.outerHTML = dupCard(d, +card.dataset.du);
    $(`[data-du="${card.dataset.du}"] ${at}`)?.focus({ preventScroll: true });
    dupBar();
  };
}
function dupSure() {
  const marked = dupMarked();
  const m = modal(`Delete ${plural(marked.length, 'file')}?`, `<p style="margin-top:0">${marked.length === 1 ? 'It goes' : 'They go'} from your Plex library and from the server's disk (${fmtBytes(dupBytes(marked))}), for every app and device. <b>This can't be undone.</b></p>
    <p class="muted">One copy of each song stays, and takes the deleted ones' place in your playlists. A deleted copy's rating and plays go with it.</p>
    <div class="list">${marked.slice(0, 500).map((c) => `<div class="li du-li"><span class="ellipsis"><b>${esc(c.song.title)}</b> <span class="muted">${esc([c.song.artist, c.song.album].filter(Boolean).join(' • '))}</span></span><span class="dim small">${esc(fmtFormat(c.song))}</span></div>`).join('')}${marked.length > 500 ? `<div class="li du-li dim">And ${(marked.length - 500).toLocaleString()} more.</div>` : ''}</div>`,
  `<button class="btn ghost" data-close>Cancel</button><button class="btn danger" id="duSure">Delete ${plural(marked.length, 'file')}</button>`);
  $('#duSure', m).onclick = () => { closeModal(); dupDelete(); };
}
// A song at a time, so that it can be stopped, and what's gone is off the page as it goes.
async function dupDelete() {
  const todo = DUPS.found.songs.map((d) => ({ d, out: d.copies.filter((c) => DUPS.out.has(dupId(c))) })).filter((x) => x.out.length && x.out.length < x.d.copies.length);
  const b = DUPS.busy = { done: 0, total: todo.reduce((n, x) => n + x.out.length, 0), stop: false };
  const gone = new Set();
  let bytes = 0, error = '', left = 0;
  dupBar();
  // (first, so that nothing goes when the playlists can't be read)
  let inLists = {}, lists = 0;
  try { inLists = await invoke('duplicates_playlists'); } catch (e) { error = String(e); }
  for (const { d, out } of todo) {
    if (b.stop || error && !b.done) break;
    let r;
    try { r = await invoke('duplicates_delete', { keep: d.copies.filter((c) => !out.includes(c)).map((c) => c.id), delete: out.map((c) => c.id), playlists: [...new Set(out.flatMap((c) => inLists[c.id.key] || []))] }); } catch (e) { r = { gone: [], error: String(e) }; }
    const ids = new Set(r.gone.map((x) => `${x.key}/${x.media}`));
    for (const c of out) if (ids.has(dupId(c))) { bytes += c.size; gone.add(dupId(c)); DUPS.out.delete(dupId(c)); }
    lists += r.playlists || 0;
    if (r.error) { error = error || r.error; left++; }
    b.done += out.length;
    dupBar();
    if (r.error && (left > 2 || /Allow media deletion/.test(r.error))) break; // (it won't go any better for the rest)
  }
  DUPS.busy = null;
  const songs = DUPS.found.songs.map((d) => ({ ...d, copies: d.copies.filter((c) => !gone.has(dupId(c))) })).filter((d) => d.copies.length > 1);
  for (const d of songs) d.same_album = new Set(d.copies.map((c) => c.song.album_key)).size < d.copies.length;
  DUPS.found.songs = songs;
  if (/Allow media deletion/.test(error)) DUPS.found.allowed = false; // (the page says why from then on)
  drawDups();
  const did = gone.size ? `Deleted ${plural(gone.size, 'file')} (${fmtBytes(bytes)}).${lists ? ' Your playlists have the copies you kept.' : ''}` : 'Nothing was deleted.';
  toast(error ? `${did} ${error}` : b.stop ? `${did} Stopped.` : did, error ? 'warn' : 'ok', error ? 12000 : 6000);
  if (!gone.size) return;
  // What else has them: the queue, the Tracks page, the albums, the playlists and Cleanup's report.
  // (A song with another version left still plays.)
  const kept = new Set(DUPS.found.songs.flatMap((d) => d.copies.map((c) => c.id.key)));
  const keys = new Set([...gone].map((x) => x.split('/')[0]).filter((k) => !kept.has(k)));
  for (let i = P.queue.length - 1; i >= 0; i--) if (keys.has(P.queue[i].key)) removeFromQueue(i);
  S.tracks = null;
  S.report = null;
  if (S.source === 'plex') invoke('scan_library').catch(() => {}); else loadAlbums();
  loadPlaylists().then(renderNav);
}

/* =====================================================================
   CLEANUP
   ===================================================================== */
function viewCleanup() {
  topbar({ icon: 'cleanup', title: 'Cleanup', actions: `<button class="btn primary" id="clRun">${S.report ? 'Check again' : 'Check my library'}</button>` });
  if (needLocalLibrary()) { $('#clRun').remove(); return; }
  $('#clRun').onclick = async () => {
    view().innerHTML = '<div class="spinner"></div>';
    try { S.report = await call('cleanup_report'); } catch { view().innerHTML = ''; return; }
    $('#clRun').textContent = 'Check again';
    drawReport();
  };
  if (needLibrary()) return;
  if (S.report) drawReport();
  else emptyState('cleanup', 'Check your library', 'Finds missing tags and artwork, duplicates, and files that don\'t follow your naming pattern. It uses the last scan, so rescan first if you changed files outside Plexora.');
}

function drawReport() {
  const r = S.report;
  const stat = (n, l, warn) => `<div class="stat ${warn && n ? 'warn' : ''}"><b>${n.toLocaleString()}</b><span>${l}</span></div>`;
  const grp = (title, desc, body) => `<div class="group"><h3>${title}</h3><p class="desc">${desc}</p>${body}</div>`;
  let html = `<div class="stats" style="margin-bottom:30px;max-width:980px">${stat(r.tracks, 'tracks')}${stat(r.albums, 'albums')}${stat(r.unorganized, 'files to rename', 1)}${stat(r.missing_folder_jpg, 'without folder.jpg', 1)}${stat(r.missing_art.length, 'albums without art', 1)}${stat(r.missing_tags_total, 'tracks missing tags', 1)}${stat(r.duplicates.length, 'possible duplicates', 1)}</div>`;
  html += grp('Organize files', `Rename and move files to match ${esc(S.settings.organize_pattern)}. Covers, booklets and logs move with their album.`,
    `<div class="panel pad"><button class="btn" id="clOrg" ${r.unorganized ? '' : 'disabled'}>${r.unorganized ? `Preview ${r.unorganized.toLocaleString()} renames` : 'Everything follows the pattern'}</button></div>`);
  html += grp('Rockbox album art', `Creates a ${S.settings.folder_art_size}×${S.settings.folder_art_size} baseline JPEG from each album's cover.`,
    `<div class="panel pad"><button class="btn" id="clFolder" ${r.missing_folder_jpg ? '' : 'disabled'}>${r.missing_folder_jpg ? `Write folder.jpg for ${plural(r.missing_folder_jpg, 'album')}` : 'Every album has folder.jpg'}</button></div>`);
  const cs = S.coverScan;
  html += grp('Sharper album art', 'Looks up bigger front covers for albums whose cover is small: on MusicBrainz (Cover Art Archive) first, then Apple Music and Deezer. You review every match before anything is saved.',
    `<div class="panel pad"><div class="cv-find"><span>Albums with covers smaller than</span>
      <select id="cvMin">${[800, 1000, 1200].map((v) => `<option value="${v}" ${v === (S.coverMin || 1000) ? 'selected' : ''}>${v} px</option>`).join('')}</select>
      <button class="btn" id="cvFind">${cs ? 'Search again' : 'Find bigger covers'}</button>
      ${cs?.candidates.length ? `<button class="btn primary" id="cvReview">Review ${plural(cs.candidates.length, 'cover')}</button>` : ''}</div>
      <div class="cv-hint">${cs ? esc(coverScanSummary(cs)) : 'Checking the whole library takes a while: MusicBrainz allows one search a second and Apple Music about 20 a minute, so roughly 15 to 30 minutes per 1,000 albums. It runs in the background, and if you stop it, what it found so far is kept.'}</div>
      ${S.settings.plex?.section_key ? `<div class="cv-find" style="margin-top:14px"><button class="btn" id="cvPlex">Send covers to Plex</button></div>
      <div class="cv-hint">Plex keeps its own copy of each cover, and when an album folder has a folder.jpg, Plex uses that small copy, so the covers in Plexora on your phone and in Plexamp are only ${S.settings.folder_art_size} px. This gives Plex each album's sharpest cover instead (the art in its songs, or its cover.jpg), wherever that's clearly bigger than what Plex has. Run it again after adding albums.</div>` : ''}</div>`);
  if (r.missing_art.length) html += grp('Albums without artwork', 'Open one, then use MusicBrainz or Change cover.',
    `<div class="list" style="max-height:300px">${r.missing_art.map((a) => `<div class="li" data-album="${esc(a.id)}"><b>${esc(a.album)}</b><span class="muted">${esc(a.artist)}</span></div>`).join('')}</div>`);
  if (r.missing_tags.length) html += grp('Missing tags', `${r.missing_tags_total > r.missing_tags.length ? `Showing ${r.missing_tags.length} of ${r.missing_tags_total.toLocaleString()}. ` : ''}Click a file to edit its album.`,
    `<div class="list" style="max-height:340px">${r.missing_tags.map((t) => `<div class="li" data-album="${esc(t.album_id)}"><span class="ellipsis" style="flex:1">${esc(relToLib(t.path))}</span>${t.missing.map((m) => `<span class="pill warn">${esc(m)}</span>`).join('')}</div>`).join('')}</div>`);
  if (r.duplicates.length) html += grp('Possible duplicates', 'Same artist and title with a similar length, in different folders.',
    (S.settings.plex?.section_key ? '<button class="btn" id="clDups" style="margin-bottom:14px">Choose which to keep</button>' : '') + r.duplicates.slice(0, 150).map((g) => `<div style="margin-bottom:14px"><b>${esc(g.title)}</b> <span class="muted">${esc(g.artist)}</span>
      <div class="list" style="margin-top:6px">${g.tracks.map((t) => `<div class="li" data-album="${esc(t.album_id)}"><span class="ellipsis" style="flex:1">${esc(relToLib(t.path))}</span><span class="fmt">${esc(fmtFormat(t))}</span><span class="dim small">${fmtBytes(t.size)}</span></div>`).join('')}</div></div>`).join(''));
  if (r.unreadable.length) html += grp('Unreadable files', "These couldn't be opened. They may be damaged or in a format without tag support.",
    `<div class="list">${r.unreadable.map((p) => `<div class="li small">${esc(relToLib(p))}</div>`).join('')}</div>`);
  view().innerHTML = html;
  $$('[data-album]').forEach((li) => (li.onclick = () => editAlbum(li.dataset.album)));
  $('#clFolder').onclick = async () => {
    const res = await runJob('folderart', () => call('write_folder_art', { ids: [], overwrite: false })).catch(() => null);
    if (res) toast(`folder.jpg written for ${plural(res.written, 'album')}${res.no_art ? `; ${res.no_art} have no cover` : ''}${res.failed.length ? `; ${res.failed.length} failed` : ''}.`, res.failed.length ? 'warn' : 'ok', 7000);
    S.report = await call('cleanup_report', {}, { quiet: true }).catch(() => S.report);
    if (S.route === 'cleanup') drawReport();
  };
  if ($('#clDups')) $('#clDups').onclick = () => go('duplicates');
  $('#clOrg').onclick = organizePreview;
  $('#cvFind').onclick = findBetterCovers;
  const review = $('#cvReview');
  if (review) review.onclick = reviewCovers;
  const toPlex = $('#cvPlex');
  if (toPlex) toPlex.onclick = sendCoversToPlex;
}

async function sendCoversToPlex() {
  let r;
  try { r = await runJob('coverplex', () => call('cover_push_plex')); } catch { return; }
  if (!r.albums && !r.cancelled && !r.error) { toast(`Plex already has every album's sharpest cover${r.not_found ? ` (${plural(r.not_found, 'album')} not found in Plex: check the path mapping on the Plex page)` : ''}.`, r.not_found ? 'warn' : 'info', 7000); return; }
  const bits = [`Sent ${plural(r.updated, 'sharper cover')} to Plex`];
  if (r.already) bits.push(`${plural(r.already, 'album')} already sharp there`);
  if (r.not_found) bits.push(`${plural(r.not_found, 'album')} not found in Plex (check the path mapping on the Plex page)`);
  if (r.cancelled) bits.push('stopped early');
  toast(`${bits.join('; ')}.${r.error ? `\n${r.error}` : ''}`, r.error || r.not_found ? 'warn' : 'ok', 9000);
}

/* ---------- sharper album art ---------- */
function coverScanSummary(r) {
  const bits = [
    `Checked ${r.checked.toLocaleString()} of ${plural(r.total, 'album')}`,
    r.candidates.length ? `${plural(r.candidates.length, 'bigger cover')} found` : 'no bigger covers found',
    r.already_sharp && `${r.already_sharp.toLocaleString()} already sharp enough`,
    r.not_bigger && `${r.not_bigger.toLocaleString()} only had the same size or smaller`,
    r.not_found && `${r.not_found.toLocaleString()} not found`,
    r.failed && `${r.failed.toLocaleString()} couldn't be looked up`,
  ].filter(Boolean);
  return `${bits.join(', ')}.${r.cancelled ? ' Stopped early.' : ''}${r.error ? ` (${r.error})` : ''}`;
}
async function findBetterCovers() {
  const minSize = +$('#cvMin').value;
  S.coverMin = minSize;
  let r;
  try { r = await runJob('covers', () => call('cover_scan', { minSize })); } catch { return; }
  S.coverScan = r;
  if (S.route === 'cleanup' && S.report) drawReport();
  if (r.candidates.length) reviewCovers();
  else toast(coverScanSummary(r), r.failed ? 'warn' : 'info', 9000);
}
// Before/after list of the covers found; nothing is saved until the user confirms.
function reviewCovers() {
  const r = S.coverScan;
  const list = r?.candidates || [];
  if (!list.length) return;
  const how = (c) => (c.matched_by === 'tag' ? 'Release ID in your tags'
    : `${c.matched_by === 'similar' ? 'Similar title' : 'Same artist and title'} on ${c.source || 'MusicBrainz'}${c.matched_by === 'similar' ? ', check it' : ''}`);
  const m = modal(`Review ${plural(list.length, 'bigger cover')}`, `
    <p class="muted" style="margin:0 0 14px">${esc(coverScanSummary(r))} Untick any cover that isn't right. Matches on a similar title start unticked.</p>
    <div class="cv-opts">
      ${S.settings.plex?.section_key ? `<label class="check"><input type="checkbox" id="cvPlexToo" checked> Update the covers in Plex too</label>
      <div class="cv-hint" style="margin-bottom:10px">Plex keeps its own copy of each cover and wouldn't notice the new files, so the new cover is sent to the album in Plex.</div>` : ''}
      <label class="check"><input type="checkbox" id="cvEmbed"> Also embed each cover in the album's music files</label>
      <div class="cv-hint">Each cover is saved as cover.jpg in its album folder, and an existing folder.jpg is remade from it at ${S.settings.folder_art_size} px. Your music files aren't changed unless you tick the box: embedding rewrites every track (slow over the network), and devices copy those albums again on their next sync.</div>
    </div>
    <div class="cv-bar"><button class="btn sm ghost" id="cvAll">Select all</button><button class="btn sm ghost" id="cvNone">Select none</button></div>
    <div class="cv-list">${list.map((c, i) => `
      <label class="cv-row">
        <input type="checkbox" data-cv="${i}" ${c.matched_by === 'similar' ? '' : 'checked'}>
        <span class="cv-img" data-cv-old="${esc(c.id)}"></span>
        <span class="cv-arrow">${ic('fwd')}</span>
        <span class="cv-img" data-cv-new="${esc(c.id)}"></span>
        <span class="cv-txt"><b>${esc(c.album)}</b><span>${esc(c.artist)}</span>
          <span class="cv-size">${c.old_w ? `${c.old_w} × ${c.old_h}` : 'No cover'} → <b>${c.new_w} × ${c.new_h}</b></span>
          <span class="cv-how ${c.matched_by === 'similar' ? 'warn' : ''}">${esc(how(c))}${c.release ? `: ${esc(c.release)}` : ''}</span></span>
      </label>`).join('')}</div>`,
  '<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="cvGo"></button>', true);
  const boxes = $$('[data-cv]', m);
  const count = () => {
    const n = boxes.filter((b) => b.checked).length;
    const go = $('#cvGo', m);
    go.textContent = n ? `Upgrade ${plural(n, 'cover')}` : 'Upgrade covers';
    go.disabled = !n;
  };
  boxes.forEach((b) => (b.onchange = count));
  $('#cvAll', m).onclick = () => { boxes.forEach((b) => { b.checked = true; }); count(); };
  $('#cvNone', m).onclick = () => { boxes.forEach((b) => { b.checked = false; }); count(); };
  count();
  // Load the before and after pictures as they scroll into view.
  const io = new IntersectionObserver((entries) => {
    for (const en of entries) {
      if (!en.isIntersecting) continue;
      io.unobserve(en.target);
      const el = en.target;
      const show = (url) => { if (url) el.style.backgroundImage = `url(${JSON.stringify(url)})`; else el.classList.add('none'); };
      if (el.dataset.cvOld) wantArt(el.dataset.cvOld).then(show);
      else invoke('cover_candidate_preview', { id: el.dataset.cvNew }).then(show).catch(() => show(null));
    }
  }, { root: $('.modal-body', m), rootMargin: '300px' });
  $$('[data-cv-old], [data-cv-new]', m).forEach((el) => io.observe(el));
  S.onModalClose = () => io.disconnect();
  $('#cvGo', m).onclick = async () => {
    const ids = boxes.filter((b) => b.checked).map((b) => list[+b.dataset.cv].id);
    if (!ids.length) return;
    const embed = $('#cvEmbed', m).checked;
    const plex = !!$('#cvPlexToo', m)?.checked;
    closeModal();
    let res;
    try { res = await runJob('coverapply', () => call('cover_apply', { ids, embed, plex })); } catch { return; }
    const done = new Set(ids);
    S.coverScan.candidates = S.coverScan.candidates.filter((c) => !done.has(c.id));
    S.art.clear();
    NP_ART.clear();
    const plexNote = !plex ? ''
      : res.plex_error ? `\nPlex wasn't updated${res.plex_updated ? ` after ${plural(res.plex_updated, 'album')}` : ''}: ${res.plex_error}`
      : `\nPlex: ${plural(res.plex_updated, 'cover')} updated${res.plex_not_found ? `, ${plural(res.plex_not_found, 'album')} not found in Plex (check the path mapping on the Plex page)` : ''}.`;
    const problems = res.errors.length ? `\n${res.errors.length} problem${res.errors.length === 1 ? '' : 's'}:\n${res.errors.slice(0, 5).join('\n')}` : '';
    toast(`Upgraded ${plural(res.albums, 'cover')}${res.files_embedded ? ` and embedded them in ${plural(res.files_embedded, 'file')}` : ''}.${plexNote}${problems}`, res.errors.length || res.plex_error || res.plex_not_found ? 'warn' : 'ok', 10000);
    await loadAlbums();
    if (!curTrack()) renderDock();
    S.report = await call('cleanup_report', {}, { quiet: true }).catch(() => S.report);
    if (S.route === 'cleanup') drawReport();
  };
}

async function organizePreview() {
  let moves;
  try { moves = await call('organize_preview'); } catch { return; }
  if (!moves.length) { toast('Everything already follows the pattern.', 'ok'); return; }
  const shown = moves.slice(0, 400);
  const m = modal(`Rename ${plural(moves.length, 'file')}`, `
    <div class="note" style="margin-bottom:12px">Plex sees moved files as new, so play counts and ratings on those tracks may reset. Files that would overwrite something are skipped.</div>
    <table><thead><tr><th>Now</th><th>After</th></tr></thead><tbody>${shown.map((mv) => `<tr><td class="small">${esc(relToLib(mv.from))}</td><td class="small" style="color:#9dbcff">${esc(relToLib(mv.to))}</td></tr>`).join('')}</tbody></table>
    ${moves.length > shown.length ? `<p class="muted small">And ${(moves.length - shown.length).toLocaleString()} more.</p>` : ''}`,
  `<button class="btn ghost" data-close>Cancel</button><button class="btn primary" id="orgGo">Rename ${moves.length.toLocaleString()} files</button>`, true);
  $$('[data-close]', m).forEach((b) => (b.onclick = closeModal));
  $('#orgGo', m).onclick = async () => {
    closeModal();
    try {
      const r = await runJob('organize', () => call('organize_apply', { moves }));
      toast(`Moved ${plural(r.moved, 'file')}${r.extras_moved ? ` and ${r.extras_moved} covers or extras` : ''}.${r.errors.length ? `\n${r.errors.length} skipped:\n${r.errors.slice(0, 5).join('\n')}` : ''}`, r.errors.length ? 'warn' : 'ok', 9000);
      S.art.clear();
      await loadAlbums();
      S.report = await call('cleanup_report', {}, { quiet: true }).catch(() => null);
      if (S.route === 'cleanup') go('cleanup', false);
    } catch { /* shown */ }
  };
}

