// The waves of voice mode in boxes, as VoiceWave and VoiceVisualEngine in VoicePanel.kt: a change there changes here too.
const TRAIL = 20, TRAIL_STEP = 0.0125, ATTACK = 36, USER_ATTACK = 42, DECAY = 11, BLEND = 9, HORIZON_RATE = 7.5, HORIZON = 0.82, ACTIVE = 0.06
/** The size of a box and the room between two, in px of the page. */
const BOX = 5, GAP = 2
export type Shows = "loading" | "thinking" | "voice"

class Voice {
  level = 0
  private trail = new Float32Array(TRAIL)
  constructor(private attack: number) {}
  step(dt: number, to: number) { this.level += (to - this.level) * (1 - Math.exp(-dt * (to > this.level ? this.attack : DECAY))) }
  push() { this.trail.copyWithin(1, 0, TRAIL - 1); this.trail[0] = this.level }
  private at(far: number) { const x = Math.min(1, far) * (TRAIL - 1), i = Math.floor(x), next = Math.min(i + 1, TRAIL - 1); return this.trail[i] + (this.trail[next] - this.trail[i]) * (x - i) }
  /** A column grows and shrinks in its place. Only the sound moves it: each one follows it a little later, up to 0.25 s, and with a share of its own. */
  column(i: number, far: number) {
    const own = 0.5 + 0.3 * Math.sin(Math.abs(i) * 0.47 + 1.1) + 0.2 * Math.sin(Math.abs(i) * 0.21 + 2), energy = 0.4 * this.level + 0.6 * this.at(0.55 * far + 0.45 * own)
    return Math.tanh(energy * (1 - 0.6 * far * far) * (0.35 + 0.65 * own) * 2.3)
  }
}
const hump = (x: number) => { const u = Math.min(1, Math.max(0, 1 - x)); return u * u * (3 - 2 * u) }

export class Pixels {
  private user = new Voice(USER_ATTACK)
  private voice = new Voice(ATTACK)
  private shift = 0
  private horizon = 0.5
  private think = 0
  private load = 0
  private mute = 0
  private clock = 0
  step(dt: number, shows: Shows, user: number, voice: number, muted: boolean) {
    this.user.step(dt, muted ? 0 : user)
    this.voice.step(dt, voice)
    for (this.shift += dt; this.shift >= TRAIL_STEP; this.shift -= TRAIL_STEP) { this.user.push(); this.voice.push() }
    const u = this.user.level, v = this.voice.level, mine = u >= ACTIVE, its = v >= ACTIVE, blend = 1 - Math.exp(-dt * BLEND)
    const to = mine && its ? Math.min(0.62, Math.max(0.38, 0.5 + (v - u) * 0.14)) : mine ? 1 - HORIZON : its ? HORIZON : 0.5
    this.horizon += (to - this.horizon) * (1 - Math.exp(-dt * HORIZON_RATE))
    this.think += ((!mine && !its && shows === "thinking" ? 1 : 0) - this.think) * blend
    this.load += ((!mine && !its && shows === "loading" ? 1 : 0) - this.load) * blend
    this.mute += ((muted ? 1 : 0) - this.mute) * blend
    this.clock = (this.clock + dt) % 60
  }
  private voiceBar(i: number, half: number) {
    const far = Math.abs(i) / half
    // Both breathe in the middle: nothing in here runs sideways.
    const thinks = this.think * (0.46 + 0.2 * Math.sin(this.clock * 2.6)) * hump(far / 0.55), loads = this.load * (0.2 + 0.1 * Math.sin(this.clock * 3)) * hump(far)
    return Math.max(this.voice.column(i, far), thinks, loads)
  }
  /** `by`: the pixels of the screen in one px of the page. */
  draw(g: CanvasRenderingContext2D, wide: number, high: number, by: number, ink: { line: string; voice: string; user: string }) {
    const box = Math.max(1, Math.round(BOX * by)), step = Math.max(2, Math.round((BOX + GAP) * by)), half = Math.max(1, Math.floor((wide / step - 1) / 2)), rows = Math.max(5, Math.floor(high / step))
    const left = Math.round((wide - (2 * half * step + box)) / 2), top = Math.round((high - ((rows - 1) * step + box)) / 2), line = Math.round(this.horizon * (rows - 1))
    const fill = (color: string, alpha: number, count: (i: number) => [number, number]) => {
      g.fillStyle = color
      g.globalAlpha = alpha
      for (let i = -half; i <= half; i++) { const [from, to] = count(i); for (let row = from; row <= to; row++) g.fillRect(left + (i + half) * step, top + row * step, box, box) }
    }
    g.clearRect(0, 0, wide, high)
    fill(ink.line, 0.35 - 0.2 * this.mute, () => [line, line])
    fill(ink.voice, 1, i => [line - Math.round(this.voiceBar(i, half) * line), line - 1])
    fill(ink.user, 1, i => [line + 1, line + Math.round(this.user.column(i, Math.abs(i) / half) * (1 - this.mute) * (rows - 1 - line))])
  }
}
