// The desktop version: the web version in its own window, with what a web page may not do.
// The page gets no Node and no free network: only the few functions below, each checked here.
const { app, BrowserWindow, Menu, dialog, ipcMain, net, powerSaveBlocker, protocol, safeStorage, session, shell } = require('electron');
const fs = require('node:fs'), fsp = require('node:fs/promises'), path = require('node:path');
const { pathToFileURL } = require('node:url');

const HOME = 'app://crate', WWW = path.join(__dirname, 'www');
const AGENT = 'FM-1-Crate (+https://github.com/toonvank/fm1-crate)';
let win = null, blocker = null;
// For smoke.js: start without a window or sound, look whether everything is there, and end with 0 or 1.
const SMOKE = process.argv.includes('--smoke-test');
if (SMOKE) app.commandLine.appendSwitch('mute-audio');

protocol.registerSchemesAsPrivileged([{ scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } }]);
// Two programs on one FM-1 would spoil an install.
if (!app.requestSingleInstanceLock()) app.quit();
app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });

// ---- settings of this side: where the collection's file is, and the hub's session ----
const file = (n) => path.join(app.getPath('userData'), n);
const config = () => { try { return JSON.parse(fs.readFileSync(file('crate.json'), 'utf8')); } catch { return {}; } };
const keep = (c) => fs.writeFileSync(file('crate.json'), JSON.stringify({ ...config(), ...c }));

// ---- network: makers' releases on GitHub, and the hub's accounts ----
const isGithub = (u) => u.protocol === 'https:' && (['github.com', 'api.github.com'].includes(u.hostname) || u.hostname.endsWith('.githubusercontent.com'));
async function get(address, max) {
  let u = new URL(address);
  for (let hop = 0; hop < 6; hop++) {
    if (!isGithub(u)) throw new Error('Blocked link: ' + u.hostname);
    const headers = { 'User-Agent': AGENT };
    if (u.pathname.includes('/releases/assets/')) headers.Accept = 'application/octet-stream';
    const r = await fetch(u, { headers, redirect: 'manual', signal: AbortSignal.timeout(60_000) });
    if (r.status >= 300 && r.status < 400) { u = new URL(r.headers.get('location'), u); continue; }
    if (r.status === 403 || r.status === 429) throw new Error('GitHub is limiting downloads from this network. Try again within an hour');
    if (!r.ok) throw new Error('Download failed: HTTP ' + r.status);
    const parts = []; let n = 0;
    for await (const p of r.body) { n += p.length; if (n > max) throw new Error('The file is too large'); parts.push(p); }
    return Buffer.concat(parts);
  }
  throw new Error('Too many redirects');
}
async function hub(p, body, cookie) {
  if (!['me', 'login', 'code', 'logout', 'merge', 'fav', 'rate', 'note'].includes(p)) throw new Error('Unknown request');
  const headers = { 'User-Agent': AGENT, Accept: 'application/json' };
  if (cookie) headers.Cookie = String(cookie);
  if (body != null) { headers['Content-Type'] = 'application/json'; headers['X-Hub'] = '1'; }
  const r = await fetch('https://thefirmwarehub.com/api/' + p, { method: body != null ? 'POST' : 'GET', body: body ?? undefined, headers, redirect: 'manual', signal: AbortSignal.timeout(20_000) });
  return { status: r.status, text: await r.text(), cookies: r.headers.getSetCookie() };
}

// ---- what the page can ask, and only our own page ----
function answer(name, f) {
  ipcMain.handle(name, (e, ...a) => { if (!e.senderFrame || !e.senderFrame.url.startsWith(HOME + '/')) throw new Error('Not allowed'); return f(...a); });
}
answer('getText', async (u) => (await get(u, 16 << 20)).toString('utf8'));
answer('getBytes', async (u) => { const b = await get(u, 4 << 20); return b.buffer.slice(b.byteOffset, b.byteOffset + b.length); });
answer('hub', hub);
answer('secret', () => { try { return safeStorage.decryptString(fs.readFileSync(file('hub'))); } catch { return null; } });
answer('keepSecret', (v) => { if (v == null) fs.rmSync(file('hub'), { force: true }); else fs.writeFileSync(file('hub'), safeStorage.encryptString(String(v)), { mode: 0o600 }); });
answer('syncPath', () => config().sync ?? null);
answer('pickSync', async (create) => {
  const filters = [{ name: 'FM-1 Crate collection', extensions: ['json'] }];
  const p = create ? (await dialog.showSaveDialog(win, { title: 'Where to keep your collection', defaultPath: 'fm1-crate.json', filters })).filePath
    : (await dialog.showOpenDialog(win, { title: 'Open your collection', properties: ['openFile'], filters })).filePaths[0];
  if (!p) return null;
  if (create && !fs.existsSync(p)) await fsp.writeFile(p, '');      // one that is there already is joined, not replaced
  keep({ sync: p }); return p;
});
const syncFile = () => { const p = config().sync; if (!p) throw new Error('No sync file chosen'); return p; };
answer('readSync', () => fsp.readFile(syncFile(), 'utf8').catch(() => { throw new Error('The sync file cannot be opened'); }));
answer('writeSync', async (t) => { const p = syncFile(), part = p + '.part'; try { await fsp.writeFile(part, String(t)); await fsp.rename(part, p); } catch { await fsp.rm(part, { force: true }).catch(() => {}); throw new Error('The sync file cannot be written'); } });
answer('dropSync', () => keep({ sync: null }));
answer('busy', (on) => {
  if (on && blocker === null) blocker = powerSaveBlocker.start('prevent-app-suspension');
  if (!on && blocker !== null) { powerSaveBlocker.stop(blocker); blocker = null; }
});

function open() {
  const b = config().window ?? {};
  win = new BrowserWindow({
    width: b.width ?? 1320, height: b.height ?? 880, minWidth: 400, minHeight: 560, title: 'FM-1 Crate', backgroundColor: '#121410', autoHideMenuBar: true,
    icon: path.join(WWW, 'icon-512.png'), show: !SMOKE,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), sandbox: true, contextIsolation: true, nodeIntegration: false, backgroundThrottling: false, autoplayPolicy: 'no-user-gesture-required', additionalArguments: ['--crate-version=' + app.getVersion()] },
  });
  win.on('close', (e) => {
    if (blocker !== null) {
      e.preventDefault();
      const n = dialog.showMessageBoxSync(win, { type: 'warning', message: 'Your FM-1 is being written', detail: 'Closing Crate now can leave it without working firmware until you finish the install.', buttons: ['Keep going', 'Close anyway'], defaultId: 0, cancelId: 0 });
      if (n === 1) win.destroy();
      return;
    }
    const { width, height } = win.getNormalBounds(); keep({ window: { width, height } });
  });
  win.on('closed', () => { win = null; });
  // Links open in the browser; the window itself never leaves Crate.
  win.webContents.setWindowOpenHandler(({ url }) => { if (url.startsWith('https://')) shell.openExternal(url); return { action: 'deny' }; });
  win.webContents.on('will-navigate', (e) => { if (!e.url.startsWith(HOME + '/')) e.preventDefault(); });
  win.loadURL(HOME + '/index.html');
  if (SMOKE) smoke();
}

async function smoke() {
  setTimeout(() => app.exit(1), 60_000);
  win.webContents.on('render-process-gone', () => app.exit(1));
  win.webContents.once('did-finish-load', async () => {
    try {
      const got = await win.webContents.executeJavaScript(`(async () => {
        for (let i = 0; i < 50 && !document.querySelector('main h1, .searchbar'); i++) await new Promise((r) => setTimeout(r, 200));
        const bytes = await (await fetch('emu/fm1_web.wasm')).arrayBuffer(), wasm = await WebAssembly.compile(bytes);
        // The search behind touch, in its worker: without a firmware it starts, and says that this is none.
        const touch = await new Promise((done) => {
          const w = new Worker('emu/finger.js', { type: 'module' });
          w.onmessage = (e) => done(e.data.message); w.onerror = (e) => done('worker: ' + e.message); setTimeout(() => done('no answer'), 20000);
          w.postMessage({ type: 'boot', wasm: bytes, package: new ArrayBuffer(64), mhz: 120 });
        });
        // What makes a live screen for a firmware nobody tried: the same.
        const lab = await new Promise((done) => {
          const w = new Worker('emu/lab.js', { type: 'module' });
          w.onmessage = (e) => e.data.done && done(e.data.failed ? 'failed: ' + e.data.failed : e.data.ok + ' ' + e.data.text); w.onerror = (e) => done('worker: ' + e.message);
          setTimeout(() => done('no answer'), 20000);
          w.postMessage({ type: 'recipe', pkg: new Uint8Array(64), size: 1076, newChip: false });
        });
        return { page: !!document.querySelector('.searchbar'), version: crateDesktop.version, touch, lab, sync: (await crateDesktop.syncPath()) === null,
          emulator: WebAssembly.Module.exports(wasm).some((x) => x.name === 'fm1_boot_fwsc'), midi: !!(await navigator.requestMIDIAccess({ sysex: true }).catch(() => null)) };
      })()`);
      console.log('smoke test', JSON.stringify(got));
      // A build machine may have no MIDI at all; that is said, but is not a fault of the program.
      app.exit(got.page && got.version === app.getVersion() && got.sync && got.emulator && /not a firmware/.test(got.touch) && /^false /.test(got.lab) ? 0 : 1);
    } catch (e) { console.error(e); app.exit(1); }
  });
}

app.whenReady().then(() => {
  // Without a keyring (some Linux desktops) the session is kept as browsers do there: in a file only this user can read.
  if (process.platform === 'linux' && !safeStorage.isEncryptionAvailable()) safeStorage.setUsePlainTextEncryption(true);
  protocol.handle('app', (r) => {
    const p = path.normalize(path.join(WWW, decodeURIComponent(new URL(r.url).pathname)));
    if (!p.startsWith(WWW + path.sep)) return new Response('', { status: 404 });
    return net.fetch(pathToFileURL(p).href);
  });
  const may = new Set(['midi', 'midiSysex', 'fullscreen', 'screen-wake-lock', 'clipboard-sanitized-write']);
  const ours = (u) => { try { const url = new URL(u); return url.protocol === 'app:' && url.host === 'crate'; } catch { return false; } };
  let listens = false; // asked once each time the program runs
  session.defaultSession.setPermissionRequestHandler((wc, p, done, d) => {
    if (!ours(d.requestingUrl ?? wc.getURL())) return done(false);
    if (p !== 'media') return done(may.has(p));
    if (d.mediaTypes?.length !== 1 || d.mediaTypes[0] !== 'audio') return done(false);
    if (listens) return done(true);
    dialog.showMessageBox(win, { type: 'question', message: 'Allow audio input for USB recording?',
      detail: 'Crate may open the default microphone briefly to list inputs. It records from the FM-1 or asks you to choose an input.',
      buttons: ['Cancel', 'Allow'], defaultId: 0, cancelId: 0 }).then(({ response }) => { listens = response === 1; done(listens); }, () => done(false));
  });
  session.defaultSession.setPermissionCheckHandler((_, p, origin, d) =>
    ours(origin) && (may.has(p) || (p === 'media' && d.mediaType === 'audio')));
  Menu.setApplicationMenu(Menu.buildFromTemplate([
    ...(process.platform === 'darwin' ? [{ role: 'appMenu' }] : []), { role: 'editMenu' },
    { label: 'View', submenu: [{ role: 'resetZoom' }, { role: 'zoomIn' }, { role: 'zoomOut' }, { type: 'separator' }, { role: 'togglefullscreen' }] }, { role: 'windowMenu' },
  ]));
  open();
  app.on('activate', () => { if (!win) open(); });
});
app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
