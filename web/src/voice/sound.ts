// The microphone with its recognizer, and the voice. Both engines run in workers of their own and stay loaded for a while after the last use.
import { VoiceBands } from "./bands"
import { VOICE_PACKS } from "../gen"
import micUrl from "./mic.worklet.js?url"
import playUrl from "./play.worklet.js?url"
import { DEFAULT_VOICE_HINTS } from "./hints"
import { VAD, VOICES, languageOf, modelFiles, packFile, read, voiceFile } from "./models"
import { Phonon } from "./phonon"
import { NONE, keep, prefs } from "./prefs"
import { SpeechLevel, TalkOver, Transcript, VoiceGate } from "./turns"

/** The app keeps its models as long (KEEP_MS). */
const KEEP_MS = 10 * 60_000
let hints = DEFAULT_VOICE_HINTS

export const LANGUAGES = VOICE_PACKS.flatMap(p => p.languages.map(([code, name]) => ({ code, name, pack: p }))).sort((a, b) => (a.code === "en" ? -1 : b.code === "en" ? 1 : a.name.localeCompare(b.name)))
const known = (code?: string | null) => LANGUAGES.find(l => l.code === code)
export const language = () => known(prefs.lang) ?? known(navigator.language.split("-")[0]) ?? known("en")!
export const lang = () => language().code
export const setLang = (code: string) => keep({ lang: code })
export const earFiles = () => [VAD, packFile(language().pack)]
export const voiceLanguage = () => languageOf(prefs.voice)
/** Null for English: it has no forms for it. */
export const voiceGender = () => { const v = VOICES.find(v => v.id === prefs.voice); return v && v.lang !== "en" ? v.gender : null }
/** Takes the first voice of a language. */
export const setVoiceLanguage = (code: string) => { if (code !== voiceLanguage().code) keep({ voice: code === "en" ? NONE.voice : VOICES.find(v => v.lang === code)!.id }) }
export const voiceFiles = () => [...modelFiles(voiceLanguage().code), voiceFile(prefs.voice)]
/** The voices of the language of the picked one: [id, name]. */
export const voiceNames = (): [string, string][] => VOICES.filter(v => v.lang === voiceLanguage().code).map(v => [v.id, v.gender ? `${v.name}, ${v.gender}` : v.name])
/** 100 plays the voice as it is. */
export function setVolume(v: number) { keep({ volume: v }); player?.loud() }

/** What Engine needs of a Worker: Phonon looks like one. */
type Works = Pick<Worker, "postMessage" | "terminate"> & { onmessage: any; onerror: any }
/** A worker with a model in it. `use` and `leave` count who needs it. */
class Engine {
  private worker?: Works
  private ready?: Promise<Works>
  private key = ""
  private users = 0
  private timer?: ReturnType<typeof setTimeout>
  onMessage?: (m: any) => void
  constructor(private make: () => Works, private load: () => Promise<{ message: any; move: Transferable[] }>) {}
  use(key = ""): Promise<Works> {
    this.users++
    clearTimeout(this.timer)
    if (this.ready && this.key === key) return this.ready
    this.drop()
    this.key = key
    const w = (this.worker = this.make())
    this.ready = new Promise<Works>((ok, no) => {
      const fail = (why: string) => { if (this.worker === w) this.drop(); no(new Error(why)); this.onMessage?.({ t: "error", error: why }) }
      w.onerror = (e: ErrorEvent) => { e.preventDefault(); fail(e.message || "The speech engine stopped.") }
      w.onmessage = ({ data: m }: { data: any }) => { if (m.t === "ready") ok(w); else if (m.t === "error") fail(m.error); else if (this.worker === w) this.onMessage?.(m) }
      this.load().then(x => w.postMessage(x.message, x.move)).catch(e => fail(e instanceof Error ? e.message : String(e)))
    })
    this.ready.catch(() => {})
    return this.ready
  }
  send(m: unknown) { this.worker?.postMessage(m) }
  leave() { this.users = Math.max(0, this.users - 1); clearTimeout(this.timer); if (!this.users) this.timer = setTimeout(() => this.drop(), KEEP_MS) }
  drop() { this.worker?.terminate(); this.worker = this.ready = undefined }
}
const asr = new Engine(() => new Worker(new URL("./asr.worker.ts", import.meta.url), { type: "module" }), async () => {
  const code = lang(), [vad, pack] = await Promise.all(earFiles().map(read))
  return { message: { t: "load", asr: pack, vad, lang: code, hints }, move: [pack, vad] }
})
const tts = new Engine(() => new Phonon(() => prefs.voice), async () => ({ message: { t: "load" }, move: [] }))

/** Sets hint words for the recognizer. Counts from the next session. */
export function setHints(names: string) { hints = names; asr.send({ t: "hints", hints: names }) }

/** Both engines go: their models were deleted. */
export const dropEngines = () => { asr.drop(); tts.drop() }

export interface Heard { onOpen(): void; onStart(): void; onWords(words: string): void; onTurn(words: string): void; onError(why: string): void; onOver?(over: boolean): void }
const FRAMES_BEFORE = 16
/** The recognizer sleeps while nobody talks. After this quiet time a line that is still open ends. */
const QUIET_MS = 1500
/** So long a word shows on over a soft sound in it. */
const SHOW_MS = 180
const level = new SpeechLevel()
const micError = (e: unknown) => {
  const name = e instanceof DOMException ? e.name : ""
  return name === "NotAllowedError" ? "The browser does not let this page use the microphone." : name === "NotFoundError" ? "No microphone found." : name === "NotReadableError" ? "Another program uses the microphone." : e instanceof Error ? e.message : String(e)
}

/** One open microphone (Ears.kt). */
export class Ears {
  muted = false
  /** When somebody talked last (performance.now). */
  voiceAt = 0
  /** The loudness now, 0 to 1 of a loud syllable of this user. */
  loud = 0
  /** What the user sounds like now, for the line. Null: no speech. */
  bands: Float32Array | null = null
  private live = true
  private spoke = false // the voice of the page plays: only clear speech gets through
  private over = new TalkOver(level)
  private stop_: (() => void)[] = []
  private worker?: Works
  private text = new Transcript()
  private feeding = false
  constructor(private to: Heard) {}

  async start() {
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: prefs.filter, autoGainControl: true, channelCount: 1, ...(prefs.mic ? { deviceId: { ideal: prefs.mic } } : {}) } })
      this.stop_.push(() => stream.getTracks().forEach(t => t.stop()))
      if (!this.live) return this.close()
      stream.getAudioTracks()[0].onended = () => this.fail("The microphone went away.")
      const ctx = new AudioContext({ latencyHint: "interactive" })
      this.stop_.push(() => void ctx.close())
      asr.onMessage = m => { if (!this.live) return; if (m.t === "events") this.heard(m.list, !!m.end); else if (m.t === "error") this.fail(m.error) }
      this.stop_.push(() => { asr.onMessage = undefined; this.worker?.postMessage({ t: "fresh" }); asr.leave() })
      const [worker] = await Promise.all([asr.use(lang()), ctx.audioWorklet.addModule(micUrl), ctx.resume()])
      if (!this.live) return this.close()
      this.worker = worker
      worker.postMessage({ t: "fresh" })
      const node = new AudioWorkletNode(ctx, "mtty-mic", { numberOfOutputs: 0 }), gate = new VoiceGate(level), look = new VoiceBands(16_000), silence = new Float32Array(512), before: Float32Array<ArrayBuffer>[] = []
      node.port.onmessage = ({ data }: { data: Float32Array<ArrayBuffer> }) => {
        if (!this.live) return
        let sq = 0
        for (const v of data) sq += v * v
        const rms = this.muted ? 0 : Math.sqrt(sq / data.length), now = performance.now()
        const talks = gate.feed(rms)
        if (this.text.inLine) level.frame(rms)
        const pass = !this.muted && (!this.spoke || this.text.inLine || this.over.feed(rms, prefs.headphones))
        if (this.spoke) this.to.onOver?.(pass)
        if (talks && pass) this.voiceAt = now
        // A clock is too short for the gate, and it gets used to the noise of a room.
        const shows = now - this.voiceAt < SHOW_MS, sound = look.feed(shows ? data : silence, 0.03 / level.usual)
        this.bands = shows ? sound : null
        this.loud = shows ? Math.min(1, Math.max(0, rms / level.usual - 0.12) ** 0.55) : 0
        if (talks && pass && !this.feeding) { this.feeding = true; for (const f of before.splice(0)) this.pcm(f) }
        if (this.feeding) {
          this.pcm(pass ? data : new Float32Array(data.length))
          if (now - this.voiceAt > QUIET_MS) { this.feeding = false; worker.postMessage({ t: this.text.inLine ? "end" : "fresh" }) }
        } else { if (before.length >= FRAMES_BEFORE) before.shift(); before.push(data) }
      }
      ctx.createMediaStreamSource(stream).connect(node)
      this.to.onOpen()
    } catch (e) { this.fail(micError(e)) }
  }
  private pcm(f: Float32Array<ArrayBuffer>) { this.worker!.postMessage({ t: "pcm", pcm: f }, [f.buffer]) }
  private heard(list: any[], end: boolean) {
    const u = this.text.take(list, end)
    if (u.started) this.to.onStart()
    if (u.line !== undefined) { level.lineEnd(/[\p{L}\p{N}]/u.test(u.line)); this.to.onTurn(u.line) } else if (u.words) this.to.onWords(u.words)
  }
  set guarded(on: boolean) { if (on && !this.spoke) this.over.reset(); this.spoke = on }
  /** Ends the line now: its words still come (onTurn). */
  finish() { if (this.worker) { this.feeding = false; this.worker.postMessage({ t: "end" }) } else this.to.onTurn("") }
  private fail(why: string) { if (!this.live) return; this.close(); this.to.onError(why) }
  close() { this.live = false; this.loud = 0; this.bands = null; for (const f of this.stop_.splice(0)) f() }
}

let player: Player | undefined
/** The voice (VoicePlayer). */
export class Player {
  speaking = false
  /** What is heard of it now, for the line. */
  bands: Float32Array | null = null
  private look = new VoiceBands(24_000)
  private gen = 0
  private live = true
  /** Phonon has 24 kHz. */
  private ctx = new AudioContext({ sampleRate: 24_000, latencyHint: "interactive" })
  private gain = this.ctx.createGain()
  private node?: AudioWorkletNode
  private worker?: Works
  private low = false
  constructor(private onSpeaking: (on: boolean) => void, private onError: (why: string) => void) { player = this }
  async start() {
    try {
      tts.onMessage = m => { if (!this.live) return; if (m.t === "error") this.onError(m.error); else if (m.t === "pcm") this.node?.port.postMessage(m, [m.pcm.buffer]); else this.node?.port.postMessage(m) }
      const [worker] = await Promise.all([tts.use(voiceLanguage().code), this.ctx.audioWorklet.addModule(playUrl), this.ctx.resume()])
      if (!this.live) return
      this.node = new AudioWorkletNode(this.ctx, "mtty-play", { numberOfInputs: 0, outputChannelCount: [1] })
      this.node.port.onmessage = ({ data: m }) => { if (m.t === "heard") this.bands = this.look.feed(m.pcm); else if (m.t === "end" && m.gen === this.gen) this.set(false) }
      this.node.connect(this.gain).connect(this.ctx.destination)
      this.loud()
      worker.postMessage({ t: "stop", gen: this.gen })
      this.worker = worker
    } catch (e) { if (this.live) this.onError(e instanceof Error ? e.message : String(e)) }
  }
  private set(on: boolean) { if (!on) this.bands = null; if (on !== this.speaking) { this.speaking = on; this.onSpeaking(on) } }
  say(text: string) { if (this.worker) { this.set(true); this.worker.postMessage({ t: "say", gen: this.gen, text }) } }
  /** The voice waits where it is: the user may be talking over it, or it was only a noise. stop() ends it. */
  hold(on: boolean) { this.node?.port.postMessage({ t: "hold", on }) }
  /** Quieter while it is not clear yet if the user talks over it. */
  duck(on: boolean) { if (on !== this.low) { this.low = on; this.loud() } }
  loud() { this.gain.gain.setTargetAtTime((prefs.volume / 100) ** 1.6 * (this.low ? 0.2 : 1), this.ctx.currentTime, 0.02) }
  stop() { this.gen++; this.worker?.postMessage({ t: "stop", gen: this.gen }); this.node?.port.postMessage({ t: "stop", gen: this.gen }); this.set(false) }
  close() { this.stop(); this.live = false; tts.onMessage = undefined; tts.leave(); void this.ctx.close(); if (player === this) player = undefined }
}
