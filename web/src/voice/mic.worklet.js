// The microphone as 16 kHz mono in frames of 512 samples (32 ms), as Ears.kt has it. The filter keeps what is over 7.5 kHz from folding back.
const RATE = 16000, FRAME = 512, HALF = 12
class Mic extends AudioWorkletProcessor {
  constructor() {
    super()
    this.step = sampleRate / RATE
    this.reach = Math.ceil(HALF * Math.max(1, this.step))
    this.cut = Math.min(0.47 / this.step, 0.47) * 2
    this.line = new Float32Array(this.reach * 2 + 4096)
    this.n = this.reach
    this.at = this.reach
    this.out = new Float32Array(FRAME)
    this.k = 0
  }
  process([input]) {
    if (!input.length) return true
    const x = input[0], line = this.line
    for (let i = 0; i < x.length; i++) { let s = 0; for (const c of input) s += c[i]; line[this.n++] = s / input.length }
    while (this.at + this.reach < this.n) {
      const mid = Math.floor(this.at)
      let sum = 0, all = 0
      for (let i = mid - this.reach + 1; i <= mid + this.reach; i++) {
        const d = i - this.at, a = Math.PI * d * this.cut
        const w = (a ? Math.sin(a) / a : 1) * (0.5 + 0.5 * Math.cos((Math.PI * d) / (this.reach + 1)))
        sum += line[i] * w
        all += w
      }
      this.out[this.k++] = sum / all
      this.at += this.step
      if (this.k === FRAME) { this.port.postMessage(this.out, [this.out.buffer]); this.out = new Float32Array(FRAME); this.k = 0 }
    }
    const drop = Math.floor(this.at) - this.reach
    if (drop > 2048) { line.copyWithin(0, drop, this.n); this.n -= drop; this.at -= drop }
    return true
  }
}
registerProcessor("mtty-mic", Mic)
