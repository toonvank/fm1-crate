// Starts the packed program once, without a window or sound: node smoke.js
const { spawnSync } = require('node:child_process'), fs = require('node:fs'), os = require('node:os'), path = require('node:path');
const dist = path.join(__dirname, 'dist');
const program = {
  linux: () => 'linux-unpacked/fm1-crate',
  win32: () => 'win-unpacked/FM-1 Crate.exe',
  darwin: () => (process.arch === 'arm64' ? 'mac-arm64' : 'mac') + '/FM-1 Crate.app/Contents/MacOS/FM-1 Crate',
}[process.platform]();
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'crate-smoke-'));
// Build machines do not allow Chromium's sandbox for programs that are not installed.
const args = ['--smoke-test', '--user-data-dir=' + profile, ...(process.platform === 'linux' && process.env.CI ? ['--no-sandbox'] : [])];
const r = spawnSync(path.join(dist, program), args, { stdio: 'inherit', timeout: 120_000 });
fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5 });
console.log(program, r.error ?? 'exit ' + r.status);
process.exit(r.status === 0 ? 0 : 1);
