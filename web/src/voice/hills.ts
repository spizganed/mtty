// The one line of voice mode, as VoiceWave and VoiceVisualEngine in VoicePanel.kt: a change there changes here too.
import { BANDS } from "./bands"
const ATTACK = 22, DECAY = 5.5, BLEND = 7, ACTIVE = 0.06, LEAN = 0.07
const HILL_RISE = 16, HILL_FALL = 7.5, GLIDE = 8, MAX_RISE = 3.2, MAX_FALL = 2.4, COUPLE = 0.08
/** Five wide overlapping hills from left to right: lows in the middle, mids on the inner flanks, highs on the ends. Interleaved bands keep both sides balanced without mirroring. */
const PLACE = [-0.66, -0.33, 0, 0.33, 0.66], WIDE = [0.135, 0.15, 0.165, 0.15, 0.135]
const FROM = [14, 5, 0, 7, 16], TO = [21, 13, 6, 15, 24], GAIN = [0.8, 0.94, 0.98, 0.94, 0.78]
/** Every part of the clock goes round a whole number of times in it. Only thinking and loading use it. */
const CLOCK = 20 * Math.PI, INKS = 32, SEGMENTS = 64
export type Shows = "loading" | "thinking" | "hearing" | "speaking" | "quiet"
export type Rgb = [number, number, number]
const bell = (x: number) => Math.exp(-x * x)
const unit = (x: number) => Math.min(1, Math.max(0, x))

export class Hills {
  private user = new Float32Array(BANDS)
  private voice = new Float32Array(BANDS)
  private now = new Float32Array(BANDS)
  private raw = new Float32Array(PLACE.length)
  private place = new Float32Array(PLACE)
  private wide = new Float32Array(WIDE)
  private tall = new Float32Array(PLACE.length)
  private clock = 0
  private think = 0
  private load = 0
  /** 0 the ground is dim, 1 someone has it. */
  private live = 0
  /** 0 the color of the user, 1 the accent: it spreads from the middle to the ends. */
  private tint = 0
  /** `user` and `voice`: the bands of both (VoiceBands), null for silence. */
  step(dt: number, shows: Shows, user: Float32Array | null, voice: Float32Array | null, muted: boolean) {
    const t = Math.min(0.05, Math.max(0, dt))
    let u = 0, v = 0
    for (let b = 0; b < BANDS; b++) {
      // Soft rise, long soft fall; the highs move a little quicker than the lows.
      const high = b / (BANDS - 1), up = 1 - Math.exp(-t * (ATTACK + 6 * high)), down = 1 - Math.exp(-t * (DECAY + 2.5 * high))
      const ux = muted || !user ? 0 : user[b], vx = voice ? voice[b] : 0
      this.user[b] += (ux - this.user[b]) * (ux > this.user[b] ? up : down)
      this.voice[b] += (vx - this.voice[b]) * (vx > this.voice[b] ? up : down)
      this.now[b] = Math.max(this.user[b], this.voice[b])
      u = Math.max(u, this.user[b]); v = Math.max(v, this.voice[b])
    }
    const mine = u >= ACTIVE, its = v >= ACTIVE, silent = !mine && !its, blend = 1 - Math.exp(-t * BLEND)
    const glide = 1 - Math.exp(-t * GLIDE), rise = 1 - Math.exp(-t * HILL_RISE), fall = 1 - Math.exp(-t * HILL_FALL)
    const maxUp = MAX_RISE * t, maxDn = MAX_FALL * t
    const thinks = silent && shows === "thinking", loads = silent && shows === "loading", accent = mine && its ? v >= u : its || (!mine && (shows === "speaking" || thinks))
    this.tint += ((accent ? 1 : 0) - this.tint) * blend
    this.live += ((!silent || thinks || shows === "speaking" || (shows === "hearing" && !muted) ? 1 : 0) - this.live) * blend
    this.think += ((thinks ? 1 : 0) - this.think) * blend
    this.load += ((loads ? 1 : 0) - this.load) * blend
    this.clock = (this.clock + t) % CLOCK
    for (let i = 0; i < PLACE.length; i++) {
      const from = FROM[i], to = TO[i]
      let sum = 0, lean = 0, peak = 0
      for (let b = from; b < to; b++) {
        const x = this.now[b], w = x * x
        sum += w; lean += w * (b - (from + to - 1) / 2) / Math.max(1, (to - from) / 2); if (x > peak) peak = x
      }
      lean = sum > 1e-5 ? lean / sum : 0
      this.place[i] += (PLACE[i] + (PLACE[i] < 0 ? -LEAN : LEAN) * lean - this.place[i]) * glide
      this.raw[i] = (0.62 * peak + 0.38 * Math.sqrt(sum / (to - from))) * GAIN[i]
    }
    for (let i = 0; i < PLACE.length; i++) {
      const left = i > 0 ? this.raw[i - 1] : 0, right = i + 1 < PLACE.length ? this.raw[i + 1] : 0
      const target = Math.max(this.raw[i], COUPLE * Math.max(left, right))
      const diff = target - this.tall[i]
      const delta = Math.max(-maxDn, Math.min(maxUp, diff * (diff > 0 ? rise : fall)))
      this.tall[i] = Math.max(0, this.tall[i] + delta)
      this.wide[i] += (WIDE[i] * (1 + 0.06 * this.tall[i]) - this.wide[i]) * glide
    }
  }
  /** Where the light of loading is: it runs to the right, again and again. */
  private glint() { return ((this.clock * 2 / Math.PI) % 1) * 3 - 1.5 }
  /** The height 0 to 1 at `x`, -1 to 1. */
  height(x: number) {
    // The root of the squares: two hills that meet make a round valley, no flat top.
    let sum = 0
    for (let i = 0; i < PLACE.length; i++) sum += (this.tall[i] * bell((x - this.place[i]) / this.wide[i])) ** 2
    const edge = unit((1 - x * x) * 3)
    let y = Math.tanh(Math.sqrt(sum) * 1.15) * edge * edge * (3 - 2 * edge)
    // A hill that walks from side to side, with two smaller ones behind it: they meet where it turns.
    if (this.think > 0.01) for (let k = 0; k < 3; k++) y += this.think * (0.42 - 0.13 * k) * bell((x - 0.62 * Math.sin(2 * this.clock - 0.45 * k)) / 0.095)
    if (this.load > 0.01) y += this.load * 0.12 * bell((x - this.glint()) / 0.16)
    return unit(y)
  }
  /** How much of the ink of the accent is at `x`. */
  accent(x: number) { return Math.max(this.live * unit((this.tint * 1.4 - Math.abs(x)) / 0.4), this.load * bell((x - this.glint()) / 0.3)) }
  /** `by`: the pixels of the screen in one px of the page. */
  draw(g: CanvasRenderingContext2D, wide: number, high: number, by: number, ink: { ground: Rgb; voice: Rgb; user: Rgb }) {
    const line = 1.8 * by, ground = high - 6 * by, room = Math.max(0, ground - 6 * by), colors = g.createLinearGradient(0, 0, wide, 0)
    for (let i = 0; i <= INKS; i++) {
      const a = this.accent(2 * i / INKS - 1)
      colors.addColorStop(i / INKS, `rgb(${ink.ground.map((c, k) => { const base = c + (ink.user[k] - c) * this.live; return Math.round(base + (ink.voice[k] - base) * a) }).join(" ")})`)
    }
    g.clearRect(0, 0, wide, high)
    g.strokeStyle = colors
    g.lineWidth = line
    g.lineJoin = "round"
    g.lineCap = "round"
    g.beginPath()
    let px = 0, py = ground - this.height(-1) * room
    g.moveTo(px, py)
    for (let i = 1; i <= SEGMENTS; i++) {
      const x = wide * i / SEGMENTS, y = ground - this.height(2 * i / SEGMENTS - 1) * room
      g.quadraticCurveTo(px, py, (px + x) * 0.5, (py + y) * 0.5)
      px = x; py = y
    }
    g.lineTo(px, py)
    g.stroke()
  }
}
