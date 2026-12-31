// A second copy of the firmware, in a thread of its own. It goes on from where the one that plays is, tries every knob and
// key, and looks what changes on the screen (emu/src/touch.rs): that tells what a finger there means.
import { jitImports } from "./jit.js";

let x = null, trying = false, waiting = null, began = 0, knobs = 0, tried = 0, eased = false;
const post = (m) => self.postMessage(m);
const give = (bytes) => { const p = x.fm1_alloc(bytes.byteLength); new Uint8Array(x.memory.buffer, p, bytes.byteLength).set(new Uint8Array(bytes)); return p; };
let picture = 0;
const show = (lcd) => { picture ||= x.fm1_alloc(240 * 240 * 2); new Uint16Array(x.memory.buffer, picture, 240 * 240).set(lcd); return picture; };
// one control at a time, so questions are answered in between
const turn = new MessageChannel();
// the sound goes first: when it hardly keeps up, a moment's rest before each
const next = () => eased ? setTimeout(() => turn.port2.postMessage(0), 50) : turn.port2.postMessage(0);
turn.port1.onmessage = () => {
  if (waiting) { const m = waiting; waiting = null; begin(m); return; }
  if (++tried === 8) knobs = performance.now() - began;
  if (x.touch_step()) next(); else { trying = false; post({ type: "looked", ms: performance.now() - began, knobs }); }
};
function begin(m) {
  began = performance.now(); tried = 0;
  if (!x.touch_look(give(m.state), m.state.byteLength, m.soon ? 1 : 0)) { trying = false; post({ type: "looked" }); return; }
  trying = true; next();
}

self.onmessage = async ({ data: m }) => {
  try {
    if (m.type === "boot") {
      const made = (await WebAssembly.instantiate(m.wasm, { env: jitImports(() => made) })).instance.exports;
      made.fm1_jit(1, 0);
      made.fm1_cpu1_survives?.(1);
      made.fm1_flash_part?.(m.chip === "uc25hq80" ? 1 : 0);
      x = made;
      if (x.touch_boot(give(m.package), m.package.byteLength, m.mhz)) throw new Error("not a firmware");
      post({ type: "ready" });
    } else if (m.type === "ease") eased = m.on;
    else if (!x) return;
    else if (m.type === "look") { if (trying) waiting = m; else begin(m); }
    else if (m.type === "spot") {
      const p = x.touch_spot(m.x, m.y, show(m.lcd));
      post({ type: "spot", id: m.id, spot: new Float32Array(x.memory.buffer, p, 10).slice() });
    } else if (m.type === "stale") post({ type: "stale", stale: x.touch_stale(show(m.lcd)) });
    else if (m.type === "seek") { const r = x.touch_seek(m.x, m.y); if (r) post({ type: "found", knob: r >> 8, clicks: (r & 255) - 128 }); }
  } catch (e) { x = null; post({ type: "error", message: String(e) }); }
};
