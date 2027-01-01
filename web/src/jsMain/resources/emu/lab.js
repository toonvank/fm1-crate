// Makes a live screen for a firmware nobody tried, and tries it out: emu/web (emu/src/screen.rs, as on a phone), in a thread of its own.
// One piece of work for each worker:
//   { type: "recipe", pkg, size, newChip }             where the live screen goes
//   { type: "check", original, patched, newChip }      whether the patched one is as good: everything, one after the other
//   { type: "piece", original, patched, newChip, which }   a third of that (0 to 2), for three workers at the same time; then
//   { type: "judge", original, newChip, parts }        with what the three found
// It answers { at } on the way, 0 to 1, and { done, ok, text } in the end ({ done, ok, bytes } for a piece); { done, failed } when the emulator
// itself gave up.
import { jitImports } from "./jit.js";

self.onmessage = async ({ data: m }) => {
  let x;
  try {
    const wasm = await (await fetch(new URL("lab.wasm", import.meta.url))).arrayBuffer();
    const env = { ...jitImports(() => x), lab_at: (t) => self.postMessage({ at: t / 1000 }) };
    x = (await WebAssembly.instantiate(wasm, { env })).instance.exports;
    const put = (b) => { const p = x.lab_alloc(b.byteLength); new Uint8Array(x.memory.buffer, p, b.byteLength).set(new Uint8Array(b.buffer, b.byteOffset, b.byteLength)); return p; };
    const chip = m.newChip ? 1 : 0;
    const ok = m.type === "recipe" ? x.lab_recipe(put(m.pkg), m.pkg.byteLength, chip, m.size)
      : m.type === "check" ? x.lab_check(put(m.original), m.original.byteLength, put(m.patched), m.patched.byteLength, chip)
      : m.type === "piece" ? x.lab_piece(put(m.original), m.original.byteLength, put(m.patched), m.patched.byteLength, chip, m.which)
      : x.lab_judge(put(m.original), m.original.byteLength, chip, ...m.parts.flatMap((b) => [put(b), b.byteLength]));
    const out = new Uint8Array(x.memory.buffer, x.lab_out(), x.lab_out_len()).slice();
    if (ok && m.type === "piece") self.postMessage({ done: true, ok: true, bytes: out }, [out.buffer]);
    else self.postMessage({ done: true, ok: !!ok, text: new TextDecoder().decode(out) });
  } catch (e) {
    self.postMessage({ done: true, failed: String((e && e.message) || e) });
  }
};
