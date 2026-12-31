// The rules of a spoken turn, as in Ears.kt, TinyAsr.kt and VoiceMode.kt of the app: a change there changes here too. No sound and no page in here (web/test.mjs).

const OPEN_WORDS = new Set(("a an the and or but because cause so if then than to of in on at for with from by into about as like um uh uhm hmm mm ah er erm my your our " +
  "their his her its i we they he she is are was were be been am will would could should can may might must have has i'm it's that's there's he's she's we're they're " +
  "i'll i'd i've want wanna gonna gotta maybe also just really very which where when while who whose what how every each some any another other please hi hello hey").split(" "))
const NUMBER_WORDS = new Set(("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty " +
  "thirty forty fifty sixty seventy eighty ninety hundred thousand oh").split(" "))
/** The quiet time in ms after these words that ends the turn (turnWaitMs). */
export function turnWait(words: string): number {
  const t = words.trim(), end = t.at(-1) ?? ""
  const last = t.slice(t.lastIndexOf(" ") + 1).toLowerCase().replace(/^[^\p{L}\p{N}]+|[^\p{L}\p{N}]+$/gu, "")
  if (t.endsWith("...") || "…,-:".includes(end) || OPEN_WORDS.has(last)) return 2600
  if (NUMBER_WORDS.has(last) || /\d/.test(last) || last.length === 1 || /^(\w-)+\w$/.test(last)) return 1800
  if (!".!?。！？".includes(end)) return 1400
  return t.split(/[.!?]\s+/).at(-1)!.split(" ").length <= 2 ? 1500 : 1300
}

type Word = { text: string; join?: boolean }
type AsrEvent = { type: string; words?: Word[]; open?: Word[]; tail?: Word[]; p?: number }
const join = (to: string, words: Word[] = []) => words.reduce((s, w) => s + (s && !w.join ? " " : "") + w.text, to)
/** The events of TinyASR as lines (TinyAsrTranscript). */
export class Transcript {
  private done = ""
  private open = false
  private ended = false
  private goesOn = false
  inLine = false
  /** words: the line so far. line: the whole line, it is over. */
  take(list: AsrEvent[], end = false): { started: boolean; words?: string; line?: string } {
    let started = false, words: string | undefined, commit = false, empty = false
    const begin = () => { if (!this.inLine) this.inLine = started = true }
    for (const x of list) {
      if (x.type === "commit" && x.words?.length) { begin(); this.done = words = join(this.done, x.words); commit = true }
      else if (x.type === "partial") {
        this.open = !!(x.open?.length || x.tail?.length)
        if (this.open) { begin(); this.ended = this.goesOn = false; words = join(join(this.done, x.open), x.tail) } else empty = true
      } else if (x.type === "eou") { this.ended = (x.p ?? 0) > 0.5; this.goesOn = !this.ended }
    }
    if (end || (this.done && !this.open && (this.ended || (commit && empty && !this.goesOn)))) {
      const line = this.done.trim()
      this.done = ""
      this.inLine = this.open = this.ended = this.goesOn = false
      return { started, line }
    }
    return { started, words: words?.trim() || undefined }
  }
}

/** How loud this person is at this microphone (SpeechLevel). */
export class SpeechLevel {
  usual = 0.03
  private taught = false
  private line: number[] = []
  frame(rms: number) { if (this.line.length < 1000) this.line.push(rms) }
  lineEnd(words: boolean) {
    const l = this.line.sort((a, b) => a - b)
    this.line = []
    if (!words || l.length < 12) return
    this.usual = Math.min(0.2, Math.max(0.004, this.usual + (l[Math.floor(l.length * 0.8)] - this.usual) * (this.taught ? 0.4 : 0.85)))
    this.taught = true
  }
}
/** Says for each frame of 32 ms if somebody talks (VoiceGate). */
export class VoiceGate {
  private noise = 0.004
  private run = 0
  constructor(private level: SpeechLevel) {}
  feed(rms: number) {
    this.noise = rms > this.noise ? Math.min(rms, this.noise * 1.02 + 1e-6) : rms * 0.3 + this.noise * 0.7
    this.run = rms > Math.max(this.level.usual * 0.27, 3 * this.noise) ? this.run + 1 : 0
    return this.run >= 3
  }
}
/** Decides, while the voice speaks, if the user talks over it (TalkOver). easy: the user has headphones, the microphone hears nothing of the voice. */
export class TalkOver {
  private echo = 0.05
  private run = 0
  private hold = 0
  constructor(private level: SpeechLevel) {}
  reset() { this.echo = 0.05; this.run = this.hold = 0 }
  feed(rms: number, easy = false) {
    const limit = easy ? this.level.usual * 0.43 : Math.min(0.11, Math.max(Math.min(this.level.usual, 0.03), this.echo * 2.4))
    this.run = rms >= limit ? this.run + 1 : 0
    if (this.run >= (easy ? 3 : 5) || (this.hold && rms >= limit / 2)) this.hold = 19
    else if (this.hold) this.hold--
    if (!this.hold && !this.run) this.echo = Math.max(rms, this.echo * 0.965)
    return this.hold > 0
  }
}

/** Cuts a reply that still grows into what can be spoken now (VoicePlayer). */
export class Speech {
  private at = 0
  private any = false
  constructor(private say: (text: string) => void) {}
  next() { this.at = 0; this.any = false }
  private clean(raw: string, open: boolean) {
    let s = raw.replace(/```[\s\S]*?```/g, " ")
    if (open) s = s.replace(/```[\s\S]*$/, " ")
    return s.replace(/\[([^\]]+)]\([^)]+\)/g, "$1").replace(/(?:https?|file):\/\/\S+/g, " ").replace(/[`*_~#>]/g, "").replace(/\s+/g, " ").trim()
  }
  private out(text: string) { if (/[\p{L}\p{N}]/u.test(text)) { this.any = true; this.say(text.trim()) } }
  /** With a space after the sentence: a text that still grows can stop at "main." of "main.ts". */
  grow(raw: string) {
    const all = this.clean(raw, true)
    for (;;) {
      const tail = all.slice(this.at), m = /[.!?؟।]\s+|[。！？]\s*/.exec(tail)
      if (m) { this.at += m.index + m[0].length; this.out(tail.slice(0, m.index + 1)); continue }
      // The first sound comes sooner when a long first sentence starts at its comma.
      const comma = !this.any && tail.length >= 65 ? tail.indexOf(", ", 30) : -1
      if (comma > 0) { this.at += comma + 2; this.out(tail.slice(0, comma + 1)) }
      return
    }
  }
  /** Says a text of its own. The reply that comes now goes on from where it was. */
  aside(raw: string) { this.out(this.clean(raw, false)) }
  end(raw: string) {
    const all = this.clean(raw, false)
    if (all.length > this.at) { const t = all.slice(this.at); this.at = all.length; this.out(t) }
  }
}

/** What the agent knows of voice mode (VoiceNotes): the whole note with the first spoken message of a chat, then a tag at each change. */
export const HOW = "[Voice mode: on. The user speaks and hears your replies read aloud: reply in 1 to 3 short, natural sentences, a short one first. " +
  "Before you use tools, say in one short sentence what you do. Code, diffs, paths and links stay in the chat: say in words what they are. " +
  "Later messages start with the tag voice mode-on (spoken) or voice mode-off (typed: reply as usual). Speech to text can get words wrong.]\n"
export class Notes {
  private chats = new Map<string, { gender?: string | null; on: boolean; context: number }>()
  /** "female" or "male" for a voice that does not speak English: many languages say "I changed it" in two ways. */
  gender?: string | null
  before(key: string, text: string, spoken: boolean) {
    const told = this.chats.get(key)
    if (!spoken) {
      if (text.startsWith("/compact")) this.chats.delete(key)
      if (!told?.on || !text.trim() || text.startsWith("/")) return ""
      told.on = false
      return "[voice mode-off]\n"
    }
    if (told && (!this.gender || told.gender === this.gender)) { told.on = true; return "[voice mode-on]\n" }
    this.chats.set(key, { gender: this.gender, on: true, context: told?.context ?? 0 })
    return this.gender ? HOW.replace("]\n", ` Your voice is ${this.gender}: speak of yourself in the ${this.gender} form where the language has one.]\n`) : HOW
  }
  /** The message did not reach the agent: what its note said goes again. */
  lost(key: string) { this.chats.delete(key) }
  /** Much less context than before: the chat was compacted, and the note is gone. */
  context(key: string, percent: number) {
    const told = this.chats.get(key)
    if (told) { if (percent < told.context * 0.75) this.chats.delete(key); else told.context = Math.max(told.context, percent) }
  }
}

/** The text of the message box while the user dictates (DictatedText in Voice.kt): what the user types between two lines stays. */
export class Dictated {
  private line = ""
  constructor(private base: string) {}
  private joined() { return !this.base.trim() ? this.line : !this.line || /\s$/.test(this.base) ? this.base + this.line : `${this.base} ${this.line}` }
  put(now: string, words: string, done: boolean): string {
    if (now !== this.joined()) { const cut = !!this.line && now.endsWith(this.line); this.base = cut ? now.slice(0, -this.line.length) : now; if (!cut) this.line = "" }
    if (words.trim() || !done) this.line = words
    const all = this.joined()
    if (done) { this.base = all; this.line = "" }
    return all
  }
}
/** Cuts long pauses of the voice, made for each text (VoicePauses.kt): gives what is to be heard of the next samples at 24 kHz. */
export function pauses() {
  const STEP = 240, TAIL = 28 * STEP, HEAD = 14 * STEP
  let held = new Float32Array(0), quiet = 0
  return (pcm: Float32Array): Float32Array<ArrayBuffer> => {
    const out = new Float32Array(pcm.length + HEAD)
    let to = 0
    for (let at = 0; at < pcm.length; at += STEP) {
      const x = pcm.subarray(at, at + STEP)
      let sum = 0
      for (const v of x) sum += v * v
      if (sum / x.length >= 0.004 ** 2) { out.set(held, to); to += held.length; held = new Float32Array(0); quiet = 0 } else quiet += x.length
      if (quiet <= TAIL) { out.set(x, to); to += x.length }
      else { const all = new Float32Array(held.length + x.length); all.set(held); all.set(x, held.length); held = all.slice(-HEAD) }
    }
    return out.slice(0, to)
  }
}
