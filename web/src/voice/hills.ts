// The one line of voice mode, as VoiceWave and VoiceVisualEngine in VoicePanel.kt: a change there changes here too.
import { BANDS } from "./bands"
const ATTACK = 58, DECAY = 8.5, BLEND = 7, ACTIVE = 0.06, LEAN = 0.065
/** The nine hills from the left to the right: where each stands, how wide it is, its bands and its share. The lows are in the middle, and the two sides hear other bands. */
const PLACE = [-0.74, -0.55, -0.36, -0.17, 0, 0.18, 0.37, 0.56, 0.74], WIDE = [0.06, 0.072, 0.084, 0.098, 0.108, 0.096, 0.082, 0.07, 0.058]
const FROM = [17, 11, 5, 2, 0, 4, 9, 14, 20], TO = [21, 15, 9, 6, 4, 8, 13, 18, 24], GAIN = [0.74, 0.86, 0.96, 0.98, 0.94, 0.98, 0.94, 0.84, 0.72]
/** Every part of the clock goes round a whole number of times in it. Only thinking and loading use it. */
const CLOCK = 20 * Math.PI, INKS = 32
export type Shows = "loading" | "thinking" | "hearing" | "speaking" | "quiet"
export type Rgb = [number, number, number]
const bell = (x: number) => Math.exp(-x * x)
const unit = (x: number) => Math.min(1, Math.max(0, x))

export class Hills {
  private user = new Float32Array(BANDS)
  private voice = new Float32Array(BANDS)
  private now = new Float32Array(BANDS)
  /** A band that jumps up: the start of a "t" or a "k". */
  private burst = new Float32Array(BANDS)
  private place = [...PLACE]
  private wide = [...WIDE]
  private tall = PLACE.map(() => 0)
  private clock = 0
  private think = 0
  private load = 0
  /** 0 the ground is dim, 1 someone has it. */
  private live = 0
  /** 0 the color of the user, 1 the accent: it spreads from the middle to the ends. */
  private tint = 0
  /** `user` and `voice`: the bands of both (VoiceBands), null for silence. */
  step(dt: number, shows: Shows, user: Float32Array | null, voice: Float32Array | null, muted: boolean) {
    const fade = Math.exp(-dt * 22)
    let u = 0, v = 0
    for (let b = 0; b < BANDS; b++) {
      // Fast up, soft down; the highs are quicker than the lows.
      const high = b / (BANDS - 1), up = 1 - Math.exp(-dt * (ATTACK + 26 * high)), down = 1 - Math.exp(-dt * (DECAY + 7 * high))
      const to = (at: Float32Array, x: number) => { at[b] += (x - at[b]) * (x > at[b] ? up : down) }
      to(this.user, muted || !user ? 0 : user[b]); to(this.voice, voice ? voice[b] : 0)
      const now = Math.max(this.user[b], this.voice[b])
      this.burst[b] = Math.min(1, this.burst[b] * fade + Math.max(0, now - this.now[b]) * 1.4)
      this.now[b] = now
      u = Math.max(u, this.user[b]); v = Math.max(v, this.voice[b])
    }
    const mine = u >= ACTIVE, its = v >= ACTIVE, silent = !mine && !its, blend = 1 - Math.exp(-dt * BLEND), glide = 1 - Math.exp(-dt * 16)
    const thinks = silent && shows === "thinking", loads = silent && shows === "loading", accent = mine && its ? v >= u : its || (!mine && (shows === "speaking" || thinks))
    this.tint += ((accent ? 1 : 0) - this.tint) * blend
    this.live += ((!silent || thinks || shows === "speaking" || (shows === "hearing" && !muted) ? 1 : 0) - this.live) * blend
    this.think += ((thinks ? 1 : 0) - this.think) * blend
    this.load += ((loads ? 1 : 0) - this.load) * blend
    this.clock = (this.clock + dt) % CLOCK
    PLACE.forEach((at, i) => {
      const from = FROM[i], to = TO[i]
      let sum = 0, lean = 0, peak = 0, jump = 0
      for (let b = from; b < to; b++) {
        const w = this.now[b] ** 2
        sum += w; lean += w * (b - (from + to - 1) / 2) / Math.max(1, (to - from) / 2); peak = Math.max(peak, this.now[b]); jump = Math.max(jump, this.burst[b])
      }
      // It leans to where its part of the sound is, and a sharp sound makes it narrow.
      lean = sum > 1e-5 ? lean / sum : 0
      this.place[i] += (at + (at < 0 ? -LEAN : LEAN) * lean - this.place[i]) * glide
      this.wide[i] += (WIDE[i] * (1 - 0.18 * jump) - this.wide[i]) * glide
      this.tall[i] = (0.65 * peak + 0.35 * Math.sqrt(sum / (to - from)) + 0.16 * jump) * GAIN[i]
    })
  }
  /** Where the light of loading is: it runs to the right, again and again. */
  private glint() { return ((this.clock * 2 / Math.PI) % 1) * 3 - 1.5 }
  /** The height 0 to 1 at `x`, -1 to 1. */
  height(x: number) {
    // The root of the squares: two hills that meet make a round valley, no flat top.
    let sum = 0
    for (let i = 0; i < PLACE.length; i++) sum += (this.tall[i] * bell((x - this.place[i]) / this.wide[i])) ** 2
    let y = Math.tanh(Math.sqrt(sum) * 1.15) * unit((1 - x * x) * 5.5)
    // A hill that walks from side to side, with two smaller ones behind it: they meet where it turns.
    if (this.think > 0.01) for (let k = 0; k < 3; k++) y += this.think * (0.42 - 0.13 * k) * bell((x - 0.62 * Math.sin(2 * this.clock - 0.45 * k)) / 0.095)
    if (this.load > 0.01) y += this.load * 0.12 * bell((x - this.glint()) / 0.16)
    return unit(y)
  }
  /** How much of the ink of the accent is at `x`. */
  accent(x: number) { return Math.max(this.live * unit((this.tint * 1.4 - Math.abs(x)) / 0.4), this.load * bell((x - this.glint()) / 0.3)) }
  /** `by`: the pixels of the screen in one px of the page. */
  draw(g: CanvasRenderingContext2D, wide: number, high: number, by: number, ink: { ground: Rgb; voice: Rgb; user: Rgb }) {
    const line = 1.8 * by, ground = high - 6 * by, room = ground - 6 * by, step = 2 * by, colors = g.createLinearGradient(0, 0, wide, 0)
    for (let i = 0; i <= INKS; i++) {
      const a = this.accent(2 * i / INKS - 1)
      colors.addColorStop(i / INKS, `rgb(${ink.ground.map((c, k) => { const base = c + (ink.user[k] - c) * this.live; return Math.round(base + (ink.voice[k] - base) * a) }).join(" ")})`)
    }
    g.clearRect(0, 0, wide, high)
    g.strokeStyle = colors
    g.lineWidth = line
    g.lineJoin = "round"
    g.beginPath()
    for (let x = 0; x < wide + step; x += step) g.lineTo(x, ground - this.height(2 * x / wide - 1) * room)
    g.stroke()
  }
}
