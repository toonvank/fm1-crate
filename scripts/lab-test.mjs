// The live screen patch-maker as the browser runs it (emu/web), from a shell: its answers must be those of `cargo run --example screen` in emu/.
//   node scripts/lab-test.mjs LAB.wasm recipe SENDER_SIZE FILE.fwsc..        node scripts/lab-test.mjs LAB.wasm check|pieces ORIGINAL PATCHED
import { readFileSync } from 'node:fs';
const [, , wasm, what, ...rest] = process.argv;
const module = new WebAssembly.Module(readFileSync(wasm));
// (as upstream's web/jit.js)
function jit(exports) {
  let next;
  return { fm1_jit_compile(ptr, len, hRead, hWrite, hOp) {
    try {
      const x = exports(), table = x.__indirect_function_table;
      const env = { memory: x.memory, h_read: table.get(hRead), h_write: table.get(hWrite), h_op: table.get(hOp) };
      const run = new WebAssembly.Instance(new WebAssembly.Module(new Uint8Array(x.memory.buffer, ptr, len).slice()), { env }).exports.run;
      if (next === undefined || next >= table.length) { next = table.length; table.grow(256); }
      table.set(next, run);
      return next++;
    } catch (e) { return 0; }
  } };
}
function lab() {
  let x, at = 0;
  x = new WebAssembly.Instance(module, { env: { ...(process.env.NOJIT ? { fm1_jit_compile: () => 0 } : jit(() => x)), lab_at(t) { at = t; if (process.env.TALK) process.stderr.write(`\r${t} `); } } }).exports;
  const put = (b) => { const p = x.lab_alloc(b.length); new Uint8Array(x.memory.buffer, p, b.length).set(b); return p; };
  const text = () => new TextDecoder().decode(new Uint8Array(x.memory.buffer, x.lab_out(), x.lab_out_len()).slice());
  return { x, put, text, at: () => at };
}
const secs = (t) => ((performance.now() - t) / 1000).toFixed(1);
if (what === 'recipe') {
  for (const f of rest.slice(1)) {
    const l = lab(), b = readFileSync(f), t = performance.now();
    let line;
    try { const ok = l.x.lab_recipe(l.put(b), b.length, 0, +rest[0]); line = (ok ? '' : 'NO ') + l.text(); } catch (e) { line = 'TRAP ' + e.message; }
    console.log(f.split('/').pop().slice(0, 12), secs(t), line);
  }
} else if (what === 'pieces') {
  // as three workers and a fourth do it in the page: a piece each, each in an emulator of its own, then the answer from what they found
  const a = readFileSync(rest[0]), b = readFileSync(rest[1]), t = performance.now();
  let line;
  try {
    const parts = [0, 1, 2].map((k) => { const l = lab(); return l.x.lab_piece(l.put(a), a.length, l.put(b), b.length, 0, k) ? { bytes: new Uint8Array(l.x.memory.buffer, l.x.lab_out(), l.x.lab_out_len()).slice(), at: l.at() } : { no: l.text() }; });
    const no = [1, 0, 2].map((k) => parts[k].no).find((e) => e !== undefined);
    if (no !== undefined) line = `Err(${JSON.stringify(no)})`;
    else {
      const l = lab(), ok = l.x.lab_judge(l.put(a), a.length, 0, ...parts.flatMap((p) => [l.put(p.bytes), p.bytes.length]));
      line = (ok ? `Ok(${JSON.stringify(l.text())})` : `Err(${JSON.stringify(l.text())})`) + ' told ' + parts.map((p) => p.at).join(',');
    }
  } catch (e) { line = 'TRAP ' + e.message; }
  console.log(line, secs(t) + 's');
} else {
  const l = lab(), a = readFileSync(rest[0]), b = readFileSync(rest[1]), t = performance.now();
  let line;
  try { const ok = l.x.lab_check(l.put(a), a.length, l.put(b), b.length, 0); line = ok ? `Ok(${JSON.stringify(l.text())})` : `Err(${JSON.stringify(l.text())})`; } catch (e) { line = 'TRAP ' + e.message; }
  console.log(line, secs(t) + 's', 'told', l.at());
}
