// The voice Doosha in the browser: text in, 48 kHz sound out while it is made (Engine.java, DooshaStreamPlayer in VoiceMode.kt).
import wasm from "./doosha.wasm?url"
import pieces from "../../../app/src/main/assets/doosha/tokens.txt?url"
import units from "../../../app/src/main/assets/doosha/units.txt?url"
import * as text from "./text.js"

type Fn = (...a: number[]) => number
let e: Record<string, Fn> & { memory: WebAssembly.Memory }
let gen = 0, busy = false
const queue: { gen: number; text: string }[] = []
const post = (m: unknown, move: Transferable[] = []) => (self as unknown as Worker).postMessage(m, move)
/** The pause between two sentences: 240 ms. */
const GAP = 11_520

async function load(model: ArrayBuffer) {
  const get = async (u: string) => { const r = await fetch(u); if (!r.ok) throw new Error("The voice did not load."); return r }
  const [bytes, p, u] = await Promise.all([get(wasm).then(r => r.arrayBuffer()), get(pieces).then(r => r.text()), get(units).then(r => r.text())])
  const wasi = new Proxy({}, { get: (_, k) => (k === "proc_exit" ? (c: number) => { throw new Error(`exit ${c}`) } : () => 0) })
  e = (await WebAssembly.instantiate(bytes, { wasi_snapshot_preview1: wasi as WebAssembly.ModuleImports })).instance.exports as typeof e
  e._initialize?.()
  text.init(p, u)
  const at = e.alloc(model.byteLength)
  if (!at) throw new Error("Not enough memory for the voice.")
  new Uint8Array(e.memory.buffer, at, model.byteLength).set(new Uint8Array(model))
  if (!e.load(at, model.byteLength)) throw new Error("The voice did not load.")
}
async function speak(g: number, words: string) {
  const parts = text.sentences(words)
  const send = (pcm: Int16Array) => post({ t: "pcm", gen: g, pcm }, [pcm.buffer])
  e.reset()
  for (let i = 0; i < parts.length && g === gen; i++) {
    const ids = text.encode(parts[i])
    if (!ids.length || ids.length > 1024) continue
    if (i) send(new Int16Array(GAP))
    new Int32Array(e.memory.buffer, e.ids(), ids.length).set(ids)
    if (!e.start(ids.length, parts[i].split(" ").length <= 4 ? 3 : 2, Math.random() * 0x7fffffff | 0)) continue
    while (g === gen) {
      const n = e.next()
      if (n <= 0) break
      send(new Int16Array(e.memory.buffer, e.pcm(), n).slice())
      await new Promise(r => setTimeout(r)) // a stop can come in
    }
  }
}
async function work() {
  if (busy) return
  busy = true
  for (let x; (x = queue.shift());) if (x.gen === gen) await speak(x.gen, x.text)
  busy = false
  post({ t: "idle", gen })
}
onmessage = async ({ data: m }) => {
  try {
    if (m.t === "load") { await load(m.model); post({ t: "ready" }) }
    else if (m.t === "say") { queue.push({ gen: m.gen, text: m.text }); await work() }
    else if (m.t === "stop") { gen = m.gen; queue.length = 0 }
  } catch (x) { busy = false; post({ t: "error", error: x instanceof Error ? x.message : String(x) }) }
}
