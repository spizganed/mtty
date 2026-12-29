// The one line of voice mode, as VoiceWave and VoiceVisualEngine in VoicePanel.kt: a change there changes here too.
const TRAIL = 20, TRAIL_STEP = 0.0125, ATTACK = 36, USER_ATTACK = 42, DECAY = 11, BLEND = 7, ACTIVE = 0.06
/** How much of the loudness each hill gets, from the left to the right. Only the sound moves them. */
const SHARE = [0.5, 0.35, 0.6, 0.8, 1, 0.7, 0.85, 0.4, 0.55], SIDE = 4, SPACING = 0.2, WIDTH = 0.075
/** Every part of the clock goes round a whole number of times in it. */
const CLOCK = 20 * Math.PI, INKS = 32
export type Shows = "loading" | "thinking" | "hearing" | "speaking" | "quiet"
export type Rgb = [number, number, number]

class Voice {
  level = 0
  private trail = new Float32Array(TRAIL)
  constructor(private attack: number) {}
  step(dt: number, to: number) { this.level += (to - this.level) * (1 - Math.exp(-dt * (to > this.level ? this.attack : DECAY))) }
  push() { this.trail.copyWithin(1, 0, TRAIL - 1); this.trail[0] = this.level }
  private at(far: number) { const x = Math.min(1, far) * (TRAIL - 1), i = Math.floor(x), next = Math.min(i + 1, TRAIL - 1); return this.trail[i] + (this.trail[next] - this.trail[i]) * (x - i) }
  /** The hill `k` from the middle follows the sound a little later the farther out it is, up to 0.25 s. */
  hill(k: number) { const far = Math.abs(k) / SIDE, own = SHARE[k + SIDE]; return Math.tanh((0.4 * this.level + 0.6 * this.at(0.6 * far + 0.4 * (1 - own))) * (1 - 0.6 * far * far) * own * 2.3) }
}
const bell = (x: number) => Math.exp(-x * x)
const unit = (x: number) => Math.min(1, Math.max(0, x))

export class Hills {
  private user = new Voice(USER_ATTACK)
  private voice = new Voice(ATTACK)
  private tall = new Float32Array(2 * SIDE + 1)
  private shift = 0
  private clock = 0
  private think = 0
  private load = 0
  /** 0 the ground is dim, 1 someone has it. */
  private live = 0
  /** 0 the color of the user, 1 the accent: it spreads from the middle to the ends. */
  private tint = 0
  step(dt: number, shows: Shows, user: number, voice: number, muted: boolean) {
    this.user.step(dt, muted ? 0 : user)
    this.voice.step(dt, voice)
    for (this.shift += dt; this.shift >= TRAIL_STEP; this.shift -= TRAIL_STEP) { this.user.push(); this.voice.push() }
    const u = this.user.level, v = this.voice.level, mine = u >= ACTIVE, its = v >= ACTIVE, silent = !mine && !its, blend = 1 - Math.exp(-dt * BLEND)
    const thinks = silent && shows === "thinking", loads = silent && shows === "loading", accent = mine && its ? v >= u : its || (!mine && (shows === "speaking" || thinks))
    this.tint += ((accent ? 1 : 0) - this.tint) * blend
    this.live += ((!silent || thinks || shows === "speaking" || (shows === "hearing" && !muted) ? 1 : 0) - this.live) * blend
    this.think += ((thinks ? 1 : 0) - this.think) * blend
    this.load += ((loads ? 1 : 0) - this.load) * blend
    this.clock = (this.clock + dt) % CLOCK
    for (let k = -SIDE; k <= SIDE; k++) this.tall[k + SIDE] = Math.max(this.user.hill(k), this.voice.hill(k))
  }
  /** Where the light of loading is: it runs to the right, again and again. */
  private glint() { return ((this.clock * 2 / Math.PI) % 1) * 3 - 1.5 }
  /** The height 0 to 1 at `x`, -1 to 1. */
  height(x: number) {
    let y = 0
    for (let k = -SIDE; k <= SIDE; k++) y += this.tall[k + SIDE] * bell((x - k * SPACING) / WIDTH)
    // A hill that walks from side to side, with two smaller ones behind it: they meet where it turns.
    if (this.think > 0.01) for (let k = 0; k < 3; k++) y += this.think * (0.42 - 0.13 * k) * bell((x - 0.62 * Math.sin(2 * this.clock - 0.45 * k)) / (WIDTH * 1.25))
    if (this.load > 0.01) y += this.load * 0.12 * bell((x - this.glint()) / 0.16)
    return Math.min(1, y)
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
