// The page's only way to the desktop side. See main.js for what each one allows.
const { contextBridge, ipcRenderer } = require('electron');
const names = ['getText', 'getBytes', 'hub', 'secret', 'keepSecret', 'syncPath', 'pickSync', 'readSync', 'writeSync', 'dropSync', 'busy'];
const version = process.argv.find((a) => a.startsWith('--crate-version='))?.split('=')[1] ?? '';
contextBridge.exposeInMainWorld('crateDesktop', { version, ...Object.fromEntries(names.map((n) => [n, (...a) => ipcRenderer.invoke(n, ...a)])) });
