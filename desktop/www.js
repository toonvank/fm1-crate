// Copies the built web version (./gradlew :web:jsBrowserDistribution) into www/.
const fs = require('node:fs'), path = require('node:path');
const from = path.join(__dirname, '../web/build/dist/js/productionExecutable'), to = path.join(__dirname, 'www');
if (!fs.existsSync(path.join(from, 'crate.js')) || !fs.existsSync(path.join(from, 'emu/fm1_web.wasm')) || !fs.existsSync(path.join(from, 'emu/lab.wasm'))) { console.error('Build the web version first: ./build-web-emu.sh && ./gradlew :web:jsBrowserDistribution'); process.exit(1); }
fs.rmSync(to, { recursive: true, force: true });
fs.cpSync(from, to, { recursive: true, filter: (f) => !f.endsWith('.map') });
