// The voices of Phonon (Gradium, npm `phonon-tts`) as something like a Worker: `load`, `say` and `stop` go in, `pcm` and `idle` come out. The package runs in a worker of its own.
import { type Lang, PhononTTS } from "phonon-tts"
import wasm from "phonon-tts/wasm/phonon_tts_simd_bg.wasm?url"
import pieces from "../../../app/src/main/assets/doosha/tokens.txt?url"
import units from "../../../app/src/main/assets/doosha/units.txt?url"
import { type ModelFile, blob, languageOf, modelFiles, voiceFile } from "./models"
import * as text from "./text.js"
import { pauses } from "./turns"

export class Phonon {
  onmessage: ((e: { data: any }) => void) | null = null
  onerror: ((e: ErrorEvent) => void) | null = null
  private tts?: PhononTTS
  private gen = 0
  private stop = new AbortController()
  private queue: { gen: number; text: string }[] = []
  private busy = false
  private ended = false
  private known = new Set<string>()
  private lang = "en"
  constructor(private voice: () => string) {}
  private tell(data: unknown) { if (!this.ended) this.onmessage?.({ data }) }

  postMessage(m: any) {
    if (m.t === "load") void this.load().then(() => this.tell({ t: "ready" }), e => this.fail(e))
    else if (m.t === "say") { this.queue.push(m); void this.work().catch(e => { this.busy = false; this.fail(e) }) }
    else if (m.t === "stop") { this.gen = m.gen; this.queue = []; this.stop.abort(); this.stop = new AbortController() }
  }
  terminate() { this.ended = true; this.stop.abort(); this.tts?.dispose() }
  private fail(e: unknown) { this.tell({ t: "error", error: e instanceof Error ? e.message : String(e) }) }

  private async load() {
    this.lang = languageOf(this.voice()).code
    const [config, tokenizer, weights] = modelFiles(this.lang)
    // The rules of Doosha read file names, versions and commands as a developer says them.
    const get = async (u: string) => { const r = await fetch(u); if (!r.ok) throw new Error("The voice did not load."); return r.text() }
    if (this.lang === "en") text.init(await get(pieces), await get(units))
    const urls: string[] = [], url = async (f: ModelFile, type = "") => { const u = URL.createObjectURL(new Blob([await blob(f)], { type })); urls.push(u); return u }
    try {
      const tts = await PhononTTS.load({
        lang: this.lang as Lang, quant: "q8", cache: false, threads: 1, wasmUrl: wasm, simdWasmUrl: wasm,
        model: { weights: { q8: await url(weights) }, tokenizer: await url(tokenizer, "application/json"), config: await url(config, "application/json"), voices: {} },
      })
      if (this.ended) return tts.dispose()
      this.tts = tts
      await this.use()
    } finally { urls.forEach(u => URL.revokeObjectURL(u)) }
  }
  private async use() {
    const id = this.voice()
    if (!this.known.has(id)) { await this.tts!.addVoice(id, await blob(voiceFile(id))); this.known.add(id) }
    return id
  }
  private async work() {
    if (this.busy) return
    this.busy = true
    for (let x; (x = this.queue.shift());) {
      if (x.gen !== this.gen) continue
      const voice = await this.use(), words = this.lang === "en" ? text.sentences(x.text).join(" ") : x.text.trim(), { signal } = this.stop, cut = pauses()
      if (!words || x.gen !== this.gen) continue
      try { for await (const pcm of this.tts!.stream(words, { voice, signal })) { if (x.gen !== this.gen) break; const heard = cut(pcm); if (heard.length) this.tell({ t: "pcm", gen: x.gen, pcm: heard }) } }
      catch (e) { if (!signal.aborted) throw e }
    }
    this.busy = false
    this.tell({ t: "idle", gen: this.gen })
  }
}
