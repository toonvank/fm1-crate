// Collects the preview's sound for a recording: 16-bit stereo, a second at a time.
class Tap extends AudioWorkletProcessor {
  constructor() {
    super();
    this.buf = new Int16Array(sampleRate * 2);
    this.n = 0;
    this.on = true;
    this.port.onmessage = () => { this.flush(true); this.on = false; };
  }
  flush(last) {
    const part = this.buf.slice(0, this.n);
    this.port.postMessage({ part, last }, [part.buffer]);
    this.n = 0;
  }
  process([input]) {
    if (!this.on) return false;
    const l = input[0], r = input[1] ?? l;
    if (!l) return true;
    for (let i = 0; i < l.length; i++) {
      this.buf[this.n++] = Math.max(-1, Math.min(1, l[i])) * 32767;
      this.buf[this.n++] = Math.max(-1, Math.min(1, r[i])) * 32767;
    }
    if (this.n >= this.buf.length) this.flush(false);
    return true;
  }
}
registerProcessor("tap", Tap);
