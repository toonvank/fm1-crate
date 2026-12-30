// Run with node --test scripts/tap-test.mjs. AudioWorklet renders in 128-frame quanta.
import { strict as assert } from 'node:assert';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const source = readFileSync(new URL('../web/src/jsMain/resources/emu/tap.js', import.meta.url), 'utf8');

test('stereo recording keeps both channels across every one-second boundary and the final short block', () => {
  const parts = [];
  let Tap;
  runInNewContext(source, {
    sampleRate: 44100,
    AudioWorkletProcessor: class {
      port = { postMessage: (event) => { if (event.part) parts.push(event); } };
    },
    registerProcessor: (name, ctor) => { assert.equal(name, 'tap'); Tap = ctor; },
  });
  const tap = new Tap();
  const input = [new Float32Array(128), new Float32Array(128)];
  const blocks = 5000;
  for (let b = 0; b < blocks; b++) {
    input[0].fill((b % 8) / 8);
    input[1].fill(-0.5);
    tap.process([input]);
  }
  tap.port.onmessage();
  assert.equal(parts.at(-1).last, true);
  assert.equal(tap.process([input]), false);
  let frames = 0;
  for (const { part, last } of parts) {
    if (!last) assert.equal(part.length, 44100 * 2);
    for (let i = 0; i < part.length; i += 2, frames++) {
      assert.equal(part[i], Math.trunc((Math.floor(frames / 128) % 8) / 8 * 32767));
      assert.equal(part[i + 1], -16383);
    }
  }
  assert.equal(frames, blocks * 128);
});
