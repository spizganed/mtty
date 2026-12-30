// What a voice sounds like, for the eye: BANDS parts from the low to the high sounds, 0 to 1. The same as VoiceBands in VoiceMeter.kt: a change there changes here too.
export const BANDS = 24
const LOW = 80, HIGH = 6000
const share = (rate: number, dt: number) => 1 - Math.exp(-dt * rate)
const clamp = (x: number, low: number, high: number) => Math.min(high, Math.max(low, x))

export class VoiceBands {
  readonly out = new Float32Array(BANDS)
  private size: number
  private ring: Float32Array
  private at = 0
  private re: Float32Array
  private im: Float32Array
  private window: Float32Array
  private turned: Uint16Array
  private first: number[] = []
  private weights: Float32Array[] = []
  private lift: number[] = []
  private noise = new Float32Array(BANDS).fill(-64)
  private peak = -26
  constructor(private rate: number) {
    const size = this.size = rate >= 20_000 ? 1024 : 512, bits = Math.log2(size), bin = rate / size
    this.ring = new Float32Array(size); this.re = new Float32Array(size); this.im = new Float32Array(size)
    this.window = Float32Array.from({ length: size }, (_, i) => 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (size - 1)))
    this.turned = Uint16Array.from({ length: size }, (_, i) => { let r = 0; for (let b = 0; b < bits; b++) r = (r << 1) | ((i >> b) & 1); return r })
    const mel = (hz: number) => 2595 * Math.log10(1 + hz / 700), hz = (k: number) => 700 * (10 ** ((mel(LOW) + (mel(HIGH) - mel(LOW)) * k / (BANDS + 1)) / 2595) - 1)
    for (let b = 0; b < BANDS; b++) {
      const low = hz(b), mid = hz(b + 1), high = hz(b + 2), first = Math.max(1, Math.floor(low / bin))
      const w = Float32Array.from({ length: Math.min(size / 2, Math.ceil(high / bin)) - first + 1 }, (_, i) => { const f = (i + first) * bin; return Math.max(0, f <= mid ? (f - low) / (mid - low) : (high - f) / (high - mid)) })
      let sum = w.reduce((n, x) => n + x, 0)
      if (sum < 1e-3) { w[clamp(Math.round(mid / bin) - first, 0, w.length - 1)] = 1; sum = 1 }
      this.first.push(first); this.weights.push(w); this.lift.push(Math.max(0.75, (mid / 220) ** 0.65) / Math.sqrt(sum))
    }
  }
  /** The bands after these samples. `gain` brings a quiet microphone to the usual level. */
  feed(pcm: Float32Array, gain = 1) {
    for (const v of pcm) { this.ring[this.at] = v * gain; if (++this.at === this.size) this.at = 0 }
    const { size, re, im, out, noise } = this, dt = pcm.length / this.rate
    for (let i = 0; i < size; i++) { const to = this.turned[i]; re[to] = this.ring[(this.at + i) % size] * this.window[i]; im[to] = 0 }
    for (let part = 2; part <= size; part *= 2) for (let j = 0, half = part / 2; j < half; j++) {
      const c = Math.cos(-2 * Math.PI * j / part), s = Math.sin(-2 * Math.PI * j / part)
      for (let u = j; u < size; u += part) {
        const v = u + half, r = c * re[v] - s * im[v], m = c * im[v] + s * re[v]
        re[v] = re[u] - r; im[v] = im[u] - m; re[u] += r; im[u] += m
      }
    }
    let top = -120
    for (let b = 0; b < BANDS; b++) {
      let e = 0
      this.weights[b].forEach((w, j) => { const k = this.first[b] + j; e += (re[k] ** 2 + im[k] ** 2) * w })
      out[b] = 20 * Math.log10(Math.sqrt(e) * 2 / size * this.lift[b] + 1e-7)
      top = Math.max(top, out[b])
    }
    if (top > this.peak) this.peak += (top - this.peak) * share(12, dt); else if (top > -60) this.peak += (top - this.peak) * share(0.35, dt)
    this.peak = clamp(this.peak, -38, -6)
    for (let b = 0; b < BANDS; b++) {
      const db = out[b]
      if (db < noise[b]) noise[b] += (db - noise[b]) * share(8, dt); else if (db < noise[b] + 10) noise[b] += (db - noise[b]) * share(0.6, dt)
      noise[b] = clamp(noise[b], -74, -42)
      const low = Math.max(noise[b] + 8, this.peak - 34)
      out[b] = clamp((db - low) / (Math.max(low + 16, this.peak) - low), 0, 1) ** 1.35
    }
    return out
  }
}
