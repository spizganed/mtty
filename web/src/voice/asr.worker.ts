// TinyASR in the browser: 16 kHz sound in, its events out (words, ends of sentences). Its C API is in packages/tinyasr.
import plain from "./tinyasr.wasm?url"
import relaxed from "./tinyasr-relaxed.wasm?url"

type Fn = (...a: number[]) => number
let e: Record<string, Fn> & { memory: WebAssembly.Memory }
let model = 0, session = 0, chunk = 0, buf = 0, lang = 0, hints = 0, hintsLen = 0, err = 0
let line: Float32Array[] = [], held = 0, used = false
const post = (m: unknown) => (self as unknown as Worker).postMessage(m)
const put = (b: Uint8Array) => { const p = e.tinyasr_alloc(b.length); if (!p) throw new Error("Out of memory."); new Uint8Array(e.memory.buffer, p, b.length).set(b); return p }
const text = (s: string) => put(new TextEncoder().encode(`${s}\0`))
const setHints = (s: string) => {
  if (hints) { e.tinyasr_dealloc(hints, hintsLen); hints = hintsLen = 0 }
  const b = new TextEncoder().encode(`${s}\0`)
  hints = put(b)
  hintsLen = b.length
}
const read = (p: number) => { if (!p) return ""; const m = new Uint8Array(e.memory.buffer, p); return new TextDecoder().decode(m.slice(0, m.indexOf(0))) }

async function load(asr: ArrayBuffer, vad: ArrayBuffer, code: string, names: string) {
  const get = (u: string) => fetch(u).then(r => { if (!r.ok) throw new Error("The speech engine did not load."); return r.arrayBuffer() })
  let bytes = await get(relaxed)
  if (!WebAssembly.validate(bytes)) bytes = await get(plain)
  e = (await WebAssembly.instantiate(bytes, { env: { now: () => performance.now() / 1000 } })).instance.exports as typeof e
  err = e.tinyasr_alloc(512)
  const give = (b: ArrayBuffer) => [put(new Uint8Array(b)), b.byteLength] as const
  const [a, an] = give(asr), [v, vn] = give(vad)
  model = e.tinyasr_load(a, an, v, vn, err, 512)
  e.tinyasr_dealloc(a, an)
  e.tinyasr_dealloc(v, vn)
  if (!model) throw new Error(read(err) || "The speech model did not load.")
  chunk = e.tinyasr_chunk_ms(model) * 16
  buf = e.tinyasr_alloc(chunk * 4)
  lang = text(code)
  setHints(names)
  fresh()
}
function fresh() {
  if (session) e.tinyasr_session_free(session)
  // beam 0: the default. low_cpu 1 doubled the wrong words in our recordings.
  session = e.tinyasr_session_new(model, lang, e.tinyasr_clock(), 0, 0, err, 512)
  if (!session) throw new Error(read(err))
  e.tinyasr_session_set_context(session, hints, 0, 0, 0)
  used = false
}
function run(n: number) {
  const f = new Float32Array(e.memory.buffer, buf, n)
  let at = 0
  while (at < n) {
    const x = line[0], take = Math.min(n - at, x.length)
    f.set(x.subarray(0, take), at)
    at += take
    if (take === x.length) line.shift(); else line[0] = x.subarray(take)
  }
  held -= n
  used = true
  const out = read(e.tinyasr_session_push(session, buf, n))
  if (out && out !== "[]") post({ t: "events", list: JSON.parse(out) })
}
onmessage = async ({ data: m }) => {
  try {
    if (m.t === "load") { await load(m.asr, m.vad, m.lang, m.hints); post({ t: "ready" }) }
    else if (m.t === "pcm") { line.push(m.pcm); held += m.pcm.length; while (held >= chunk) run(chunk) }
    // The line is over: what is left comes out, and the next one starts with a clean session.
    else if (m.t === "end") {
      if (held) run(held)
      const out = used ? read(e.tinyasr_session_finish(session)) : ""
      post({ t: "events", list: out ? JSON.parse(out) : [], end: true })
      fresh()
    } else if (m.t === "hints") { if (model) setHints(m.hints) }
    else if (m.t === "fresh") { line = []; held = 0; if (used) fresh() }
  } catch (x) { post({ t: "error", error: x instanceof Error ? x.message : String(x) }) }
}
