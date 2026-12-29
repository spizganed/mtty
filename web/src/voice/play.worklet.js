// Plays the voice as it is made, and says how loud it is now and when it has nothing more. The sound of an older generation is dropped.
const START = sampleRate * 0.16 // what is there before it starts
class Play extends AudioWorkletProcessor {
  constructor() {
    super()
    this.queue = []; this.size = 0; this.off = 0; this.gen = 0; this.on = false; this.last = false; this.sum = 0; this.n = 0; this.wait = 0
    this.port.onmessage = ({ data: m }) => {
      if (m.t === "stop") { this.gen = m.gen; this.queue = []; this.size = 0; this.off = 0; this.on = false; this.last = false }
      else if (m.t === "pcm" && m.gen === this.gen) { this.queue.push(m.pcm); this.size += m.pcm.length; this.last = false }
      else if (m.t === "idle" && m.gen === this.gen) this.last = true
    }
  }
  process(_, [out]) {
    const a = out[0]
    if (!this.on && this.size && (this.size >= START || this.last)) this.on = true
    let i = 0
    while (this.on && i < a.length && this.queue.length) {
      const x = this.queue[0], by = x instanceof Float32Array ? 1 : 1 / 32768
      while (i < a.length && this.off < x.length) { const v = x[this.off++] * by; a[i++] = v; this.sum += v * v }
      if (this.off === x.length) { this.size -= x.length; this.queue.shift(); this.off = 0 }
    }
    for (let c = 1; c < out.length; c++) out[c].set(a)
    this.n += a.length
    if (this.n >= sampleRate / 45) { if (this.on || this.sum) this.port.postMessage({ t: "loud", rms: Math.sqrt(this.sum / this.n) }); this.sum = 0; this.n = 0 }
    if (!this.queue.length) {
      this.on = false
      if (this.last) { this.last = false; this.port.postMessage({ t: "end", gen: this.gen }) }
    }
    return true
  }
}
registerProcessor("mtty-play", Play)
