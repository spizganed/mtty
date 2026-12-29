// The speech models on the PC: each file comes once from Hugging Face, is checked against its hash and stays in this browser (IndexedDB).
import catalog from "./voices.json"

const HF = "https://huggingface.co/"
export interface ModelFile { url: string; bytes: number; sha: string; gz?: boolean }
export const DOOSHA: ModelFile = { url: `${HF}spizganed/doosha/resolve/faf62ce76c52ef97680da201f5035eb9b28fb1ab/model_v45.bin`, bytes: 82_475_768, sha: "4597da356251efa9bfaa7bb920609116689254f654a5f1e2d5adc72a4b7d4f3c" }
const P31 = `${HF}gradium/phonon-31m-en/resolve/a924866d9e6e2ad91fc3c797d3ef28587f021026/`
/** Phonon 31m by Gradium: English, Apache-2.0. Their other models are not for commercial use and need a login, so the page cannot fetch them. */
export const PHONON = {
  weights: { url: `${P31}model.q8.gguf`, bytes: 64_512_352, sha: "a7d9aad2cd6dc66473f24a08bc6d2939030ef4d751ef82349361fbef3272dbae" },
  tokenizer: { url: `${P31}tokenizer.json`, bytes: 277_967, sha: "691a00068fa7b989f2f3e5ae5daa2d1a5bb319f2d5360deafcfb19a8bb6e7936" },
  config: { url: `${P31}config.json`, bytes: 4_634, sha: "b5d0f88353638370d94035b7d73d7d6577c0554d78f8d7ecfd40490aae39ae85" },
} satisfies Record<string, ModelFile>
/** Its voices (gradium/phonon-voices, Apache-2.0). `local/tools/dev/phonon-voices.py` wrote the list. */
export const VOICES = catalog.list
export const voiceFile = (id: string): ModelFile => { const v = VOICES.find(x => x.id === id) ?? VOICES[0]; return { url: `${HF}gradium/phonon-voices/resolve/${catalog.rev}/voices/${v.id}.safetensors`, bytes: v.bytes, sha: v.sha } }
const PACKS = `${HF}TelegramMessenger/TinyASR/resolve/fd84d0d9d53869464859e521b7e783ddae89f056/models/`
export const VAD: ModelFile = { url: `${PACKS}silero_vad.onnx.gz`, bytes: 1_936_861, sha: "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13", gz: true }
export const packFile = (p: { file: string; bytes: number; sha: string }): ModelFile => ({ url: PACKS + p.file, bytes: p.bytes, sha: p.sha, gz: true })

const wait = <T>(r: IDBRequest<T>) => new Promise<T>((ok, no) => { r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error) })
let db: Promise<IDBDatabase> | undefined
function store(mode: IDBTransactionMode) {
  db ??= new Promise((ok, no) => {
    const r = indexedDB.open("mtty-voice", 1)
    r.onupgradeneeded = () => r.result.createObjectStore("files")
    r.onsuccess = () => ok(r.result)
    r.onerror = () => { db = undefined; no(r.error) }
  })
  return db.then(d => d.transaction("files", mode).objectStore("files"))
}
/** The files that are not here yet. */
export async function missing(files: ModelFile[]): Promise<ModelFile[]> {
  const have = new Set(await wait((await store("readonly")).getAllKeys()))
  return files.filter(f => !have.has(f.sha))
}
export async function blob(f: ModelFile): Promise<Blob> {
  const b = await wait<Blob | undefined>((await store("readonly")).get(f.sha))
  if (!b) throw new Error("A speech model is missing.")
  return b
}
export async function read(f: ModelFile): Promise<ArrayBuffer> {
  const b = await blob(f)
  return (f.gz ? new Response(b.stream().pipeThrough(new DecompressionStream("gzip"))) : b).arrayBuffer()
}
/** What the models take on the disk of this PC. */
export async function stored(): Promise<number> { return (await wait<Blob[]>((await store("readonly")).getAll())).reduce((n, b) => n + b.size, 0) }
export async function removeAll() { await wait((await store("readwrite")).clear()) }
/** onPart: 0 to 1 over all files. */
export async function download(files: ModelFile[], onPart: (part: number) => void, signal: AbortSignal) {
  const all = files.reduce((n, f) => n + f.bytes, 0)
  let got = 0
  // Without this the browser may drop the models when the disk is full.
  void navigator.storage?.persist?.()
  for (const f of files) {
    const r = await fetch(f.url, { signal, referrerPolicy: "no-referrer", credentials: "omit" })
    if (!r.ok || !r.body) throw new Error(`The download failed (${r.status}).`)
    const parts: Uint8Array<ArrayBuffer>[] = [], reader = r.body.getReader()
    let size = 0
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      parts.push(value)
      size += value.length
      if (size > f.bytes) break
      onPart((got + size) / all)
    }
    const blob = new Blob(parts)
    const sum = size === f.bytes ? [...new Uint8Array(await crypto.subtle.digest("SHA-256", await blob.arrayBuffer()))].map(b => b.toString(16).padStart(2, "0")).join("") : ""
    if (sum !== f.sha) throw new Error("The download was damaged. Try again.")
    await wait((await store("readwrite")).put(blob, f.sha))
    got += size
  }
}
