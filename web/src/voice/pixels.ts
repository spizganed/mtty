// The pixels of voice mode, as VoiceWave and VoiceVisualEngine in VoicePanel.kt: a change there changes here too.
const TRAIL = 20, TRAIL_STEP = 0.0125, ATTACK = 36, USER_ATTACK = 42, DECAY = 11, BLEND = 9, GRAIN_RATE = 9, LIFT = 0.65
/** The size of a pixel and the room between two, in px of the page. */
export const PIXEL = 5, GAP = 2
export type Shows = "loading" | "thinking" | "voice"

export function pixelTone(h: number, row: number, mid: number, grain: number): number {
  if (h < 0.05) return 0
  const off = Math.abs(row - mid), v = (h * (mid + 0.9) - off + 0.45) / 1.1 + (grain - 0.5) * 0.3 * Math.min(1, h * 3)
  return v >= 0.55 ? (off < 0.8 && h >= 0.42 ? 3 : 2) : v >= 0.15 ? 1 : 0
}
function pixelHash(x: number, y: number, t: number) {
  let n = Math.imul(x, 73856093) ^ Math.imul(y, 19349663) ^ Math.imul(t, 83492791)
  n = Math.imul(n ^ (n >>> 15), 668265263)
  return ((n ^ (n >>> 13)) & 0xffff) / 65535
}
class Voice {
  level = 0
  private trail = new Float32Array(TRAIL)
  constructor(private attack: number) {}
  step(dt: number, to: number) { this.level += (to - this.level) * (1 - Math.exp(-dt * (to > this.level ? this.attack : DECAY))) }
  push() { this.trail.copyWithin(1, 0, TRAIL - 1); this.trail[0] = this.level }
  at(far: number) { const x = Math.min(1, far) * (TRAIL - 1), i = Math.floor(x), next = Math.min(i + 1, TRAIL - 1); return this.trail[i] + (this.trail[next] - this.trail[i]) * (x - i) }
}
export class Pixels {
  private user = new Voice(USER_ATTACK)
  private voice = new Voice(ATTACK)
  private shift = 0
  private think = 0
  private load = 0
  private mute = 0
  private clock = 0
  step(dt: number, shows: Shows, user: number, voice: number, muted: boolean) {
    this.user.step(dt, muted ? 0 : user)
    this.voice.step(dt, voice)
    for (this.shift += dt; this.shift >= TRAIL_STEP; this.shift -= TRAIL_STEP) { this.user.push(); this.voice.push() }
    const quiet = this.user.level < 0.06 && this.voice.level < 0.06, blend = 1 - Math.exp(-dt * BLEND)
    this.think += ((quiet && shows === "thinking" ? 1 : 0) - this.think) * blend
    this.load += ((quiet && shows === "loading" ? 1 : 0) - this.load) * blend
    this.mute += ((muted ? 1 : 0) - this.mute) * blend
    this.clock = (this.clock + dt) % 60
  }
  voiceBar(i: number, half: number) {
    const far = Math.abs(i) / half, t = this.clock, energy = 0.52 * this.voice.level + 0.48 * this.voice.at(far)
    const spoken = Math.tanh(energy * (1 - 0.5 * far * far) * (0.84 + 0.16 * Math.sin(i * 2.3)) * (0.68 + 0.32 * Math.sin(t * 14 - far * 7 + i * 0.35)) * 2.7)
    const u = 1 - Math.min(1, Math.abs((i + half) / (2 * half) - (0.14 + 0.72 * (0.5 - 0.5 * Math.cos(t * 3.4)))) / 0.22)
    const thinks = this.think * (0.06 + 0.56 * u * u * (3 - 2 * u)), loads = this.load * (0.04 + 0.28 * (1 - 0.7 * far * far) * (0.5 + 0.5 * Math.sin(t * 3 - far * 2.4)))
    return Math.max(spoken, thinks, loads)
  }
  userBar(i: number, half: number) {
    const far = Math.abs(i) / half, energy = 0.58 * this.user.level + 0.42 * this.user.at(far)
    return Math.tanh(energy * (1 - 0.5 * far * far) * (0.85 + 0.15 * Math.sin(i * 2.7 + 0.9)) * (0.7 + 0.3 * Math.sin(this.clock * 16 - far * 6.2 - i * 0.42)) * 2.8) * (1 - this.mute)
  }
  /** `by`: the pixels of the screen in one px of the page. */
  draw(g: CanvasRenderingContext2D, wide: number, high: number, by: number, ink: { label: string; accent: string }) {
    const dot = Math.max(1, Math.round(PIXEL * by)), step = Math.max(2, Math.round((PIXEL + GAP) * by)), half = Math.max(1, Math.floor((wide / step - 1) / 2)), rows = Math.floor((Math.max(3, Math.floor(high / step)) - 1) / 2) * 2 + 1 // odd: one row is the middle
    const mid = (rows - 1) / 2, left = Math.round((wide - (2 * half * step + dot)) / 2), top = Math.round((high - ((rows - 1) * step + dot)) / 2), grain = Math.floor(this.clock * GRAIN_RATE)
    const inks: [string, number][] = [[ink.label, 0.16 - 0.08 * this.mute], [ink.accent, 0.22], [ink.accent, 0.55], [ink.accent, 1], [ink.label, 0.18], [ink.label, 0.45], [ink.label, 0.9]]
    const paths = inks.map(() => new Path2D())
    for (let i = -half; i <= half; i++) {
      const far = Math.abs(i) / half, taper = 1 - 0.6 * far ** 4, d = this.voiceBar(i, half) * taper, u = this.userBar(i, half) * taper, h = Math.max(0, d, u) ** LIFT // a normal voice fills the box, not only a loud one
      for (let row = 0; row < rows; row++) {
        const tone = pixelTone(h, row, mid, pixelHash(i, row, grain))
        if (!tone && row !== mid) continue
        paths[tone && u > d ? tone + 3 : tone].rect(left + (i + half) * step, top + row * step, dot, dot)
      }
    }
    g.clearRect(0, 0, wide, high)
    paths.forEach((p, k) => { [g.fillStyle, g.globalAlpha] = inks[k]; g.fill(p) })
  }
}
