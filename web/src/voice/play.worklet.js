// Plays the voice as it is made, and gives what is heard now (for the line) and tells when it has nothing more. The sound of an older generation is dropped.
const START = sampleRate * 0.16 // what is there before it starts
class Play extends AudioWorkletProcessor {
  constructor() {
    super()
    this.queue = []; this.size = 0; this.off = 0; this.gen = 0; this.on = false; this.last = false; this.hold = false; this.heard = new Float32Array(Math.round(sampleRate / 45)); this.n = 0; this.sent = false
    this.port.onmessage = ({ data: m }) => {
      if (m.t === "stop") { this.gen = m.gen; this.queue = []; this.size = 0; this.off = 0; this.on = false; this.last = false; this.hold = false }
      else if (m.t === "hold") this.hold = m.on
      else if (m.t === "pcm" && m.gen === this.gen) { this.queue.push(m.pcm); this.size += m.pcm.length; this.last = false }
      else if (m.t === "idle" && m.gen === this.gen) this.last = true
    }
  }
  process(_, [out]) {
    if (this.hold) return true
    const a = out[0]
    if (!this.on && this.size && (this.size >= START || this.last)) this.on = true
    let i = 0
    while (this.on && i < a.length && this.queue.length) {
      const x = this.queue[0]
      while (i < a.length && this.off < x.length) a[i++] = x[this.off++]
      if (this.off === x.length) { this.size -= x.length; this.queue.shift(); this.off = 0 }
    }
    for (let c = 1; c < out.length; c++) out[c].set(a)
    for (const v of a) {
      this.heard[this.n++] = v
      if (this.n < this.heard.length) continue
      // One slice of silence more, then nothing until it speaks again.
      if (this.on || this.sent) this.port.postMessage({ t: "heard", pcm: this.heard })
      this.sent = this.on; this.n = 0
    }
    if (!this.queue.length) {
      this.on = false
      if (this.last) { this.last = false; this.port.postMessage({ t: "end", gen: this.gen }) }
    }
    return true
  }
}
registerProcessor("mtty-play", Play)
