// Collects an audio input as 16-bit stereo, a second at a time.
class Tap extends AudioWorkletProcessor {
  constructor() {
    super();
    this.buf = new Int16Array(sampleRate * 2);
    this.n = 0;
    this.on = true;
    this.peak = 0;
    this.meterFrames = 0;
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
      this.peak = Math.max(this.peak, Math.abs(l[i]), Math.abs(r[i]));
      this.buf[this.n++] = Math.max(-1, Math.min(1, l[i])) * 32767;
      this.buf[this.n++] = Math.max(-1, Math.min(1, r[i])) * 32767;
      // 44,100 frames is not a multiple of the browser's 128-frame render quantum.
      if (this.n === this.buf.length) this.flush(false);
    }
    this.meterFrames += l.length;
    if (this.meterFrames >= sampleRate / 15) {
      this.port.postMessage({ peak: this.peak });
      this.peak = this.meterFrames = 0;
    }
    return true;
  }
}
registerProcessor("tap", Tap);
