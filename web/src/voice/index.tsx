// Voice mode and dictation on the PC (VoiceMode.kt, VoicePanel.kt, Voice.kt): the microphone, the models and the voice are here, the phone gets text.
import "./voice.css"
import { For, Show, createEffect, createRoot, createSignal, on, onCleanup, onMount, untrack } from "solid-js"
import { current, data, notes, say, send, setTalking, setToast } from "../state"
import { Button, Dialog, Icon, Popup, reduced } from "../ui"
import { look } from "../prefs"
import { agentName, spokenPrompt } from "../words"
import { glideToEnd } from "../motion"
import { Hills, type Rgb, type Shows } from "./hills"
import { voiceHints } from "./hints"
import { PATIENCE, prefs } from "./prefs"
import { Listening, Speaking } from "./rows"
import { type ModelFile, download, missing } from "./models"
import { type Heard, Ears, LANGUAGES, Player, earFiles, lang, setHints, setLang, voiceFiles, voiceGender, voiceLanguage } from "./sound"
import { Dictated, Speech, turnWait } from "./turns"

export type VoiceState = "loading" | "listening" | "hearing" | "thinking" | "speaking"
/** A loud room holds a turn this much longer at the most (NOISE_MAX_MS). */
const NOISE_MAX_MS = 2500
/** A microphone that the user forgot does not stay open. */
const DICTATION_MS = 60_000

// ---- the models

const ASK_BYTES = 1e6
const [setup, setSetup] = createSignal<{ voice: boolean; then: () => void } | null>(null)
export { setup }
const needs = (voice: boolean): ModelFile[] => [...earFiles(), ...(voice ? voiceFiles() : [])]
/** Runs `then` when the models are here: the first time it asks for the download. */
export async function withModels(voice: boolean, then: () => void) {
  try {
    const files = await missing(needs(voice))
    // One more voice is small: it comes at once.
    if (files.reduce((n, f) => n + f.bytes, 0) > ASK_BYTES) return void setSetup({ voice, then })
    if (files.length) try { await download(files, () => {}, AbortSignal.timeout(20_000)) } catch { return setToast({ text: "The voice could not be downloaded.", error: true }) }
    then()
  }
  catch { setToast({ text: "This browser keeps no files for the page (a private window?).", error: true }) }
}
/** The language, and the download of what is missing for it. */
export function Setup() {
  const s = setup()!
  const [part, setPart] = createSignal<number | null>(null)
  const [error, setError] = createSignal<string | null>(null)
  const [todo, setTodo] = createSignal<ModelFile[]>([])
  const was = lang(), stop = new AbortController()
  createEffect(on(lang, () => void missing(needs(s.voice)).then(setTodo, () => {})))
  onCleanup(() => stop.abort())
  const close = () => { setLang(was); setSetup(null) }
  const go = async () => {
    setError(null)
    setPart(0)
    try { await download(await missing(needs(s.voice)), setPart, stop.signal); setSetup(null); s.then() }
    catch (e) { if (!stop.signal.aborted) { setPart(null); setError(e instanceof Error ? e.message : "The download failed.") } }
  }
  const mb = () => Math.round(todo().reduce((n, f) => n + f.bytes, 0) / 1e6)
  return (
    <Dialog title="Speech on This PC" onClose={close} buttons={<><Button onClick={close}>Cancel</Button><Button kind="main" disabled={part() !== null} onClick={go}>{mb() ? `Download ${mb()} MB` : "Done"}</Button></>}>
      <label class="vo-lang"><span>You speak</span><select value={lang()} disabled={part() !== null} onChange={e => setLang(e.currentTarget.value)}><For each={LANGUAGES}>{l => <option value={l.code}>{l.name}</option>}</For></select></label>
      <Show when={part() !== null}><div class="vo-bar" role="progressbar" aria-valuenow={Math.round(part()! * 100)}><i style={{ width: `${part()! * 100}%` }} /></div></Show>
      <Show when={error()}><p class="bad" role="alert">{error()}</p></Show>
    </Dialog>
  )
}

// ---- voice mode

const [state, setState] = createSignal<VoiceState>("loading")
const [words, setWords] = createSignal("")
const [error, setError] = createSignal<string | null>(null)
const [micOff, setMicOff] = createSignal(false)
let end: (() => void) | undefined, again: (() => void) | undefined, other: (() => void) | undefined, ears: Ears | undefined, voice: Player | undefined

export function startVoice(session: string) { void withModels(true, () => { if (current() === session) begin(session) }) }
export const stopVoice = () => end?.()

/** The recognizer hears the names of the project and of the files that the agent touched last. */
const hint = (session: string | null) => {
  const paths = (session ? data.rows[session] ?? [] : []).flatMap(r => { const p = r.input?.file_path ?? r.input?.notebook_path; return typeof p === "string" ? [p] : [] })
  setHints(voiceHints(data.sessions.find(s => s.name === session)?.project, null, paths.reverse()))
}

function begin(session: string) {
  stopVoice()
  stopDictation()
  setError(null); setWords(""); setMicOff(false); setState("loading")
  let open = false, hearing = false, sent = false, cut = false, silent = false, held = "", timer: ReturnType<typeof setTimeout> | undefined
  const row = () => data.sessions.find(s => s.name === session)
  const show = () => {
    setState(!open ? "loading" : hearing ? "hearing" : player.speaking ? "speaking" : row()?.prompt?.kind === "form" ? "listening" : sent || row()?.busy ? "thinking" : "listening")
    if (state() === "thinking" || state() === "speaking") setWords("")
  }
  const newPlayer = () => (voice = new Player(on => { mic.guarded = on; if (!on) player.duck(false); show() }, () => setError("The voice did not load. Replies stay silent.")))
  let player = newPlayer()
  /** Another voice was picked. */
  other = () => withModels(true, () => { if (!end) return; player.close(); player = newPlayer(); setError(null); show(); void player.start() })
  const speech = new Speech(t => player.say(t))
  /** Sends the held lines when the microphone heard no voice for `quiet` ms. */
  const endTurn = (quiet: number) => {
    clearTimeout(timer)
    const latest = performance.now() + quiet + NOISE_MAX_MS
    const look = () => {
      const wait = Math.min(mic.voiceAt + quiet, latest) - performance.now()
      if (quiet && wait > 0) { timer = setTimeout(look, wait); return }
      hearing = false
      const text = held
      held = ""
      if (text) { sent = silent = true; setWords(""); 
        hint(session)
        notes.gender = voiceGender()
        const ask = row()?.prompt, q = ask?.kind === "form" && ask.form?.length === 1 && ask.form[0]
        if (q) send("answer", { session, index: -1, id: ask!.id ?? undefined, answers: { [q.question]: text } })
        else say(text, [], undefined, session)
      }
      show()
    }
    look()
  }
  const heard: Heard = {
    onOpen: () => { open = true; mic.guarded = player.speaking; show() },
    onStart: () => { clearTimeout(timer); hearing = true; setWords(held); setError(null); player.hold(true); show() },
    onWords: w => setWords(`${held} ${w}`.trim()),
    onTurn: w => {
      // Only words end the reply: after a noise the voice goes on.
      if (/[\p{L}\p{N}]/u.test(w)) { held = `${held} ${w}`.trim(); cut = true; player.stop() } else player.hold(false)
      setWords(held)
      endTurn(held ? turnWait(held) * PATIENCE[prefs.patience] : 0)
    },
    onOver: over => player.duck(over),
    onError: why => { stopVoice(); setToast({ text: why, error: true }) },
  }
  let mic = (ears = new Ears(heard))
  /** Another microphone, filter or language: it opens again and voice mode goes on. */
  again = () => withModels(true, () => {
    if (!end) return
    mic.close()
    player.hold(false)
    open = false
    if (hearing) endTurn(0)
    mic = ears = new Ears(heard)
    mic.muted = micOff()
    show()
    void mic.start()
  })
  const off = createRoot(done => {
    // Each reply from now on is spoken while it comes, also those between the steps (follow in VoiceMode.kt).
    const replies = () => (data.rows[session] ?? []).filter(r => r.kind === "reply")
    const old = new Set(untrack(replies).filter(r => r.id !== "live").map(r => r.id))
    let streaming = false
    createEffect(() => {
      const all = replies().map(r => ({ id: r.id, text: r.text ?? "" }))
      const rows = data.rows[session] ?? [], tool = rows.slice(rows.findLastIndex(r => r.kind === "user") + 1).some(r => r.kind === "tool")
      untrack(() => {
        for (const r of all) {
          if (r.id === "live" || old.has(r.id)) continue
          old.add(r.id)
          if (!streaming) { cut = !!held; speech.next() }
          if (!cut) speech.end(r.text)
          streaming = silent = false
        }
        const live = all.findLast(r => r.id === "live")
        if (live) {
          if (!streaming) { streaming = true; cut = !!held; speech.next() }
          if (!cut) speech.grow(live.text)
          silent = false
        }
        // The agent went to its tools without a word.
        if (silent && !hearing && tool && !sent && prefs.filler) { silent = false; speech.next(); const { fillers } = voiceLanguage(); speech.end(fillers[Math.floor(Math.random() * fillers.length)]) }
        show()
      })
    })
    // What the agent asks now: the user may not look at the screen. An approval is a click, a question can be answered by voice.
    let reads = false
    createEffect(on(() => { const p = row()?.prompt; return p ? `${p.id} ${p.question}` : "" }, key => {
      if (reads) player.stop() // it was answered
      const s = row()
      show()
      reads = !!key && !held
      if (!reads || !s?.prompt) return
      silent = false
      const l = voiceLanguage()
      speech.aside(spokenPrompt(s.prompt, agentName(s.window ?? ""), l.code === "en" ? null : l.ask))
    }))
    createEffect(on(() => row()?.busy, busy => { if (busy) sent = false; show() }))
    // It belongs to one chat: another place on screen ends it.
    createEffect(on(current, name => { if (name !== session) stopVoice() }))
    return done
  })
  end = () => { end = again = other = undefined; clearTimeout(timer); off(); mic.close(); player.close(); ears = voice = undefined; setTalking(null) }
  setTalking(session)
  hint(session)
  void mic.start()
  void player.start()
}

/** The line shows it. These words are for a screen reader. */
const WORDS: Record<VoiceState, string> = { loading: "Getting ready", listening: "Listening", hearing: "Listening", thinking: "Thinking", speaking: "Talk to interrupt" }
/** It stands in the place of the message box (VoicePanel.kt). */
export function Panel() {
  const [tune, setTune] = createSignal(false)
  let at!: HTMLButtonElement, canvas!: HTMLCanvasElement, end_!: HTMLButtonElement, lines: HTMLParagraphElement | undefined
  // The newest line stays in sight.
  createEffect(on(words, () => { if (lines?.isConnected) glideToEnd(lines) }, { defer: true }))
  onMount(() => {
    end_.focus({ preventScroll: true })
    const g = canvas.getContext("2d")!, hills = new Hills()
    // The canvas gives every color back as #rrggbb.
    const rgb = (color: string): Rgb => { g.fillStyle = color; const n = parseInt(String(g.fillStyle).slice(1, 7), 16); return [n >> 16, (n >> 8) & 255, n & 255] }
    let frame = 0, last = performance.now()
    const draw = (now: number) => {
      frame = requestAnimationFrame(draw)
      if (now - last < (reduced() ? 200 : 30)) return
      const dt = Math.min(0.05, (now - last) / 1000), by = devicePixelRatio * look.ui_scale, wide = Math.round(canvas.clientWidth * by), high = Math.round(canvas.clientHeight * by)
      last = now
      const shows: Shows = state() === "listening" ? "quiet" : state() as Shows
      hills.step(reduced() ? 0.05 : dt, shows, ears?.bands ?? null, voice?.speaking ? voice.bands : null, micOff())
      if (canvas.width !== wide || canvas.height !== high) { canvas.width = wide; canvas.height = high }
      const css = getComputedStyle(canvas), ink = (name: string) => rgb(css.getPropertyValue(name).trim()), black = ink("--content"), gray = ink("--secondary"), part = micOff() ? 0.25 : 0.5
      hills.draw(g, wide, high, by, { ground: black.map((c, k) => c + (gray[k] - c) * part) as Rgb, voice: ink("--accent"), user: ink("--label") })
    }
    frame = requestAnimationFrame(draw)
    onCleanup(() => cancelAnimationFrame(frame))
  })
  return (
    <div class="composer vo" role="group" aria-label="Voice mode" onKeyDown={e => { if (e.key === "Escape" && !e.defaultPrevented) { e.preventDefault(); stopVoice() } }}>
      <div class="co-ground"><span><i /></span><i /></div>
      <Show when={words()}><p ref={lines} class="vo-words" aria-live="polite">{words()}</p></Show>
      <canvas ref={canvas} class="vo-wave" aria-hidden="true" />
      <Show when={error()}><p class="bad" role="alert">{error()}</p></Show>
      <div class="composer-row">
        <Button ref={at} kind="bar" class="round" label="Voice settings" onClick={() => setTune(true)}><Icon name="Settings" size={20} /></Button>
        <Popup at={() => at} open={tune()} onClose={() => setTune(false)} label="Voice settings" width={420}><div class="vo-tune"><Speaking onChange={() => other?.()} /><Listening onChange={() => again?.()} /></div></Popup>
        <span class="grow" />
        <span class="vo-state" role="status">{micOff() && state() === "listening" ? "Microphone off" : WORDS[state()]}</span>
        <Button kind="bar" class="round" label={micOff() ? "Unmute microphone" : "Mute microphone"} aria-pressed={micOff()} onClick={() => { setMicOff(!micOff()); if (ears) ears.muted = micOff() }}><Icon name={micOff() ? "MicOff" : "Mic"} size={20} /></Button>
        <Button ref={end_} kind="bar" class="round vo-end" label="End voice mode" onClick={stopVoice}><Icon name="Close" size={20} /></Button>
      </div>
    </div>
  )
}

// ---- dictation

const [dictating, setDictating] = createSignal<"loading" | "on" | null>(null)
export { dictating }
let dictation: { ears: Ears; done: () => void; stopping: boolean } | undefined
const stopDictation = () => dictation?.done()
/** The microphone button of the message box: `get` and `put` are its text. A second call ends it, with the words so far. */
export function dictate(get: () => string, put: (text: string) => void) {
  if (dictation) { if (dictation.stopping) return stopDictation(); dictation.stopping = true; return dictation.ears.finish() }
  void withModels(false, () => {
    stopDictation()
    const text = new Dictated(get())
    let timer: ReturnType<typeof setTimeout>
    const wait = () => { clearTimeout(timer); timer = setTimeout(done, DICTATION_MS) }
    const done = () => { clearTimeout(timer); mic.close(); dictation = undefined; setDictating(null) }
    const mic = new Ears({
      onOpen: () => { setDictating("on"); wait() },
      onStart: wait,
      onWords: w => { wait(); put(text.put(get(), w, false)) },
      onTurn: w => { put(text.put(get(), w, true)); if (dictation?.stopping) done() },
      onError: why => { done(); setToast({ text: why, error: true }) },
    })
    dictation = { ears: mic, done, stopping: false }
    setDictating("loading")
    hint(current())
    void mic.start()
  })
}
export { stopDictation }
