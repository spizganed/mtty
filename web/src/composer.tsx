// The message box of a chat and of the home, with the files, the / commands, the permission mode and the model pill.
import { For, Show, Suspense, createEffect, lazy, createMemo, createSignal, on, onCleanup, onMount } from "solid-js"
import { createStore } from "solid-js/store"
import { FolderPill, keep, newAgent, newAgents, newCwd, newEffort, newMode, newModel, newModes, ownEffort, pick, startNew } from "./home"
import { look } from "./prefs"
import { back, current, data, image, needModels, say, send, session, setBack, start, talking, safeUrl, upload, type Mode, type Usage } from "./state"
import { MOTION, SPRING } from "./gen"
import { prefs as voicePrefs } from "./voice/prefs"
import { fluidField, hide, show } from "./motion"
import { Button, Dialog, Icon, Mark, MenuItem, Popup, Swap, TOUCH, Turn, flow, focusSelf, glides, leaving, move, reduced } from "./ui"
import { agentName, effortColor, effortParts, effortTag, effortText, effortsFor, modelName, OUTSIDE, tokens } from "./words"
import "./composer.css"

/** The voice part is large: it loads with the first use. */
const speech = () => import("./voice")
const VoicePanel = lazy(() => speech().then(v => ({ default: v.Panel })))
const VoiceSetup = lazy(() => speech().then(v => ({ default: v.Setup })))
type Speech = Awaited<ReturnType<typeof speech>>

const MODE_ICON: Record<string, string> = { ask: "Ask", read: "Ask", edits: "Pen", plan: "Plan", full: "Free" }
export interface Attached { id: number; name: string; path?: string }
const IMAGE = /\.(png|jpe?g|gif|webp|bmp)$/i
/** The agents that can help with a message after "@" (HELPER_AGENTS in UiComposer.kt). */
const HELPERS = ["claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"]
/** MODELS_SHORT in UiNewChat.kt. */
const MODELS_SHORT = 30
/** BIG_CHAT_TOKENS in Shell.kt, DRAFT_SAVE_MS in SessionScreen.kt. */
const BIG_CHAT_TOKENS = 100_000
const DRAFT_SAVE_MS = 500
const DRAFTS_KEY = "mtty.drafts"
/** A model of the list is the one in use also under a longer id (`selected` in Picker.kt). */
const selected = (id: string, now: string | null) => !!now && (now === id || now.startsWith(`claude-${id}-`) || id.endsWith(`/${now}`))
let attached = 0

type ProjectFilesMsg = { cwd: string; query: string; files: string[] }
type UsageWithCache = Usage & { cache?: { ttl?: string; expiresAt?: number; hitRatio?: number | null; coldTokens?: number | null } | null }
type HintItem = { kind: "cmd" | "agent" | "file"; id?: string; name: string; about: string; text: string }

/** Returns the trailing `@...` token of draft, or null if draft does not end with one (`atTokenOf` in ChatFileActions.kt). */
const atToken = (d: string): string | null => {
  const typed = d.slice(Math.max(d.lastIndexOf(" "), d.lastIndexOf("\n")) + 1)
  return typed.startsWith("@") ? typed : null
}
/** Replaces the trailing `@...` token of draft with path followed by a space (`replaceAtToken` in ChatFileActions.kt). */
const replaceAtToken = (d: string, path: string): string => {
  const typed = atToken(d)
  if (typed === null) return d
  const inserted = /\s/.test(path) ? `"${path}" ` : `${path} `
  return d.slice(0, d.length - typed.length) + inserted
}
/** Client-side refinement of cached project files while a fresh `project-files` response is in flight (`filterProjectFiles` in ChatFileActions.kt). */
const filterProjectFiles = (files: string[], query: string): string[] => {
  const q = query.trim().toLowerCase()
  return q ? files.filter(f => f.toLowerCase().includes(q)) : files
}
/** The context a send re-sends at full rate when the prompt cache expired and the chat is large (`coldCacheTokens` in UiUsage.kt). */
const coldCacheTokens = (u: Usage | null | undefined, now: number): number | null => {
  const c = (u as UsageWithCache | null | undefined)?.cache
  if (!c || !c.expiresAt || c.expiresAt > now) return null
  const n = c.coldTokens ?? u?.context?.total_input_tokens ?? 0
  return n >= BIG_CHAT_TOKENS ? n : null
}

/** Saved drafts in localStorage (text only, never files). */
const readDrafts = (): Record<string, string> => {
  try {
    const raw = localStorage.getItem(DRAFTS_KEY)
    const parsed = raw ? JSON.parse(raw) : {}
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {}
    const out: Record<string, string> = {}
    for (const [k, v] of Object.entries(parsed)) if (typeof v === "string" && v) out[k] = v
    return out
  } catch { return {} }
}
const writeDrafts = (map: Record<string, string>) => {
  try {
    if (Object.keys(map).length) localStorage.setItem(DRAFTS_KEY, JSON.stringify(map))
    else localStorage.removeItem(DRAFTS_KEY)
  } catch {}
}

/** The width of Send while it is not there (composerButton). */
const SEND = 36
/**
 * The box grows and shrinks with motion (animateContentSize in UiComposer.kt): it has its new size at once, and its upper edge, what is in it
 * and what stands over it glide there from their old places. So a line more costs one layout, not one for each frame.
 */
function grows(box: HTMLElement, chat: () => string | undefined) {
  const dock = box.closest<HTMLElement>(".dock")
  if (!dock) return
  const read = () => { const top = dock.offsetTop + box.offsetTop, hello = dock.parentElement!.querySelector<HTMLElement>(".hello"); return { top, low: top + box.offsetHeight, dock: dock.offsetTop, wide: innerWidth, high: innerHeight, zoom: look.ui_scale, hello, at: hello?.offsetTop ?? 0 } }
  const slide = (el: Element | null | undefined, by: number) => { if (el && by) el.animate([{ transform: `translateY(${by}px)` }, { transform: "none" }], { ...SPRING.drawerClose, composite: "add" }) }
  let was = read(), scroller: HTMLElement | null = null, end = true
  const place = () => {
    const now = read(), top = was.top - now.top, low = was.low - now.low, chat = was.dock - now.dock, old = was
    was = now
    if ((!top && !low && !chat) || old.wide !== now.wide || old.high !== now.high || old.zoom !== now.zoom) return
    const rows = dock.parentElement!.querySelector<HTMLElement>(".rows")
    // The chat stands on the box: its end stays in view, also in the frame before it sees its new size.
    if (rows && rows === scroller && end && !glides(rows)) { rows.scrollTop = rows.scrollHeight; if (!reduced()) slide(rows.parentElement, chat) }
    if (reduced()) return
    if (now.hello && now.hello === old.hello) slide(now.hello, old.at - now.at)
    for (const el of dock.children) if (el !== box && el.compareDocumentPosition(box) & Node.DOCUMENT_POSITION_FOLLOWING) slide(el, top)
    const ground = box.querySelector(".co-ground")!, row = box.querySelector(".composer-row")
    slide(ground, low)
    slide(row, low)
    slide(ground.querySelector("span > i"), top - low)
    for (const el of box.children) if (el !== ground && el !== row) slide(el.matches(".co-clip") ? el.firstElementChild : el, top)
  }
  const size = new ResizeObserver(place)
  size.observe(box)
  size.observe(dock)
  // Whether the end of the chat is in view, as it was before the box took its room.
  const scrolled = (e: Event) => { const el = e.target as HTMLElement; if (el.classList?.contains("rows")) { scroller = el; end = el.scrollHeight - el.scrollTop - el.clientHeight < 40 } }
  document.addEventListener("scroll", scrolled, { capture: true, passive: true })
  // The new chat turns into its chat: the box goes from the middle to the end of the page.
  createEffect(on(chat, () => queueMicrotask(place), { defer: true }))
  onCleanup(() => { size.disconnect(); document.removeEventListener("scroll", scrolled, true) })
}

/** The field, the files and Send. `left` and `right`: the pills of the caller. `agent`: the one that gets the message, for "@". It takes files that are dropped anywhere on the page or pasted. */
export function Box(p: { draft: string; onDraft: (t: string) => void; files: Attached[]; onFiles: (f: (now: Attached[]) => Attached[], chat?: string) => void; chat?: string; cwd?: string; agent?: string; placeholder: string; left: any; right?: any; onSend: () => void; stop?: boolean; onStop?: () => void; canSendEmpty?: boolean; commands?: { name: string; description: string }[] }) {
  let field!: HTMLTextAreaElement, pick!: HTMLInputElement, box!: HTMLDivElement, mirror!: HTMLDivElement, layer!: HTMLDivElement, caret!: HTMLElement
  const [over, setOver] = createSignal(false)
  const [at, setAt] = createSignal(0)
  const [hidden, setHidden] = createSignal(false)
  const [composing, setComposing] = createSignal(false)
  const [foundFiles, setFoundFiles] = createSignal<ProjectFilesMsg | null>(null)
  const sending = () => p.files.some(f => !f.path)
  const ready = () => !sending() && (!!p.draft.trim() || p.files.length > 0 || !!p.canSendEmpty)
  const [menu, setMenu] = createSignal(false)
  let plus!: HTMLButtonElement, list: HTMLDivElement | undefined

  const slashQuery = () => p.draft.match(/^\/(\S*)$/)?.[1]?.toLowerCase()
  const typedAt = () => (p.agent === "shell" ? null : atToken(p.draft))
  const atQuery = () => { const t = typedAt(); return t === null ? null : t.slice(1) }

  // Receive `project-files` responses dispatched by state.ts (see report for the 1-line hook).
  let fluid: ReturnType<typeof fluidField> | undefined
  onMount(() => {
    fluid = fluidField(field, mirror, layer, caret)
    grows(box, () => p.chat)
    focusSelf(field)
    const onFilesMsg = (e: Event) => {
      const m = (e as CustomEvent<ProjectFilesMsg>).detail
      if (m && typeof m.cwd === "string" && typeof m.query === "string" && Array.isArray(m.files)) setFoundFiles(m)
    }
    window.addEventListener("mtty:project-files", onFilesMsg)
    onCleanup(() => window.removeEventListener("mtty:project-files", onFilesMsg))
  })

  // Ask mttyd for project files matching the trailing `@...` token (80ms debounce when typing).
  createEffect(() => {
    const cwd = p.cwd, q = atQuery()
    if (!cwd || q === null || hidden()) return
    const ask = () => send("project-files", { cwd, query: q, limit: 15 })
    if (!q) { ask(); return }
    const timer = window.setTimeout(ask, 80)
    onCleanup(() => clearTimeout(timer))
  })

  const agentHints = createMemo<HintItem[]>(() => {
    if (hidden()) return []
    const q = atQuery()
    const typed = typedAt()
    if (q === null || typed === null) return []
    const ql = q.toLowerCase()
    return HELPERS
      .filter(a => a !== p.agent && data.installed[a] && agentName(a).replaceAll(" ", "").toLowerCase().startsWith(ql))
      .map(a => ({ kind: "agent" as const, id: a, name: agentName(a), about: "", text: `${p.draft.slice(0, p.draft.length - typed.length)}@${agentName(a).replaceAll(" ", "")} ` }))
  })

  const fileHints = createMemo<HintItem[]>(() => {
    if (hidden() || !p.cwd) return []
    const q = atQuery()
    if (q === null) return []
    const pf = foundFiles()
    if (!pf || pf.cwd !== p.cwd) return []
    const files = pf.query === q ? pf.files : filterProjectFiles(pf.files, q)
    return files.map(rel => {
      const cut = rel.lastIndexOf("/")
      return { kind: "file" as const, name: cut >= 0 ? rel.slice(cut + 1) : rel, about: cut >= 0 ? rel.slice(0, cut) : "", text: replaceAtToken(p.draft, rel) }
    })
  })

  const cmdHints = createMemo<HintItem[]>(() => {
    if (hidden()) return []
    const q = slashQuery()
    if (q === undefined) return []
    return (p.commands ?? [])
      .filter(c => c.name.toLowerCase().includes(q))
      .sort((a, b) => Number(b.name.toLowerCase().startsWith(q)) - Number(a.name.toLowerCase().startsWith(q)))
      .map(c => ({ kind: "cmd" as const, name: `/${c.name}`, about: c.description, text: `/${c.name} ` }))
  })

  /** Unified hint order for keyboard navigation: slash commands, or agents followed by project files. */
  const hints = createMemo<HintItem[]>(() => {
    const cmds = cmdHints()
    if (cmds.length) return cmds
    return [...agentHints(), ...fileHints()]
  })

  createEffect(on(at, i => {
    const el = list?.querySelectorAll<HTMLElement>("[role='option']")[i]
    el?.scrollIntoView({ block: "nearest" })
  }))
  createEffect(on(() => p.draft, d => {
    setAt(0)
    if (slashQuery() === undefined && atToken(d) === null) setHidden(false)
    fluid?.wake()
  }))
  createEffect(on(() => p.chat, () => fluid?.other(), { defer: true }))
  // Keep `at` inside bounds if async project-files results shrink the list.
  createEffect(() => {
    const n = hints().length
    if (n && at() >= n) setAt(n - 1)
  })

  const add = (items: Iterable<File>) => {
    // The chat of the upload: another one can be on screen when it ends.
    const chat = p.chat
    for (const f of items) {
      // By id: the store gives a proxy back, which is never the object that went in.
      const item: Attached = { id: ++attached, name: f.name || "file" }
      p.onFiles(now => [...now, item], chat)
      void upload(f).then(path => p.onFiles(now => (path ? now.map(x => (x.id === item.id ? { ...item, path } : x)) : now.filter(x => x.id !== item.id)), chat))
    }
  }
  const go = () => { if (ready()) { p.onSend(); focusSelf(field) } }
  const use = (text: string) => {
    p.onDraft(text)
    focusSelf(field)
    queueMicrotask(() => {
      if (field && field.value === text) field.setSelectionRange(text.length, text.length)
    })
  }
  const stops = () => !!p.stop && !p.draft.trim() && !p.files.length
  /** Send shows when there is something to send or to stop (sendShown in UiComposer.kt). */
  const shown = createMemo(() => stops() || !!p.draft.trim() || p.files.length > 0 || !!p.canSendEmpty)
  // What stands beside Send makes room for it, or takes its room.
  let send_!: HTMLButtonElement
  createEffect(on(shown, on => {
    const by = (send_.offsetWidth || SEND) + 6
    for (let el = send_.previousElementSibling; el && !el.classList.contains("grow"); el = el.previousElementSibling) move(el, [{ transform: `translateX(${on ? by : -by}px)` }, { transform: "none" }], "settle")
  }, { defer: true }))
  const key = (e: KeyboardEvent) => {
    // Never intercept keys while an input method is composing a character.
    if (composing() || e.isComposing || e.keyCode === 229) return
    const listNow = hints()
    if (listNow.length) {
      const n = listNow.length
      const idx = Math.min(at(), n - 1)
      const picked = listNow[idx]
      if (e.key === "ArrowDown" || e.key === "ArrowUp") { e.preventDefault(); return void setAt((idx + (e.key === "ArrowDown" ? 1 : n - 1)) % n) }
      if (picked && (e.key === "Tab" || (e.key === "Enter" && !e.shiftKey && p.draft !== picked.text.trim()))) { e.preventDefault(); return use(picked.text) }
      if (e.key === "Escape") { e.preventDefault(); e.stopPropagation(); return void setHidden(true) }
    }
    // Enter sends, Shift+Enter is a new line.
    if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); go() }
  }
  const paste = (e: ClipboardEvent) => {
    const cd = e.clipboardData
    if (!cd) return
    const files: File[] = cd.files.length ? [...cd.files] : []
    if (!files.length && cd.items) {
      for (const item of cd.items) {
        if (item.kind === "file") {
          const f = item.getAsFile()
          if (f) files.push(f)
        }
      }
    }
    if (!files.length) return
    // Prefer plain text when a source (e.g. a spreadsheet) puts both text and a bitmap preview on the clipboard.
    const hasText = !!cd.getData("text/plain")
    if (hasText && files.every(f => f.type.startsWith("image/"))) return
    e.preventDefault()
    add(files)
  }
  const drag = (e: DragEvent) => {
    if (e.type === "dragend") return void setOver(false)
    if (!e.dataTransfer?.types.includes("Files")) return
    e.preventDefault()
    if (e.type === "dragover") {
      e.dataTransfer.dropEffect = "copy"
      setOver(true)
    } else if (e.type === "dragleave") {
      const rt = e.relatedTarget as Node | null
      if (!rt || !document.documentElement.contains(rt)) setOver(false)
    } else if (e.type === "drop") {
      setOver(false)
      if (!e.defaultPrevented && e.dataTransfer.files?.length) {
        add(e.dataTransfer.files)
        focusSelf(field)
      }
    }
  }
  for (const t of ["dragover", "dragleave", "drop", "dragend"] as const) { document.addEventListener(t, drag); onCleanup(() => document.removeEventListener(t, drag)) }
  const hintPointerDown = (e: PointerEvent) => { if (e.button === 0) e.preventDefault() }
  const hintHover = (i: number) => (e: PointerEvent) => { if (e.pointerType === "mouse") setAt(i) }
  const hintLabel = () => (cmdHints().length ? "Commands" : agentHints().length && fileHints().length ? "Agents and files" : agentHints().length ? "Agents" : "Files")
  return (
    <div ref={box} class="composer" classList={{ over: over() }}>
      <div class="co-ground"><span><i /></span><i /></div>
      <Show when={hints().length}>
        <div ref={el => { list = el; queueMicrotask(() => move(el, [{ opacity: 0 }, { opacity: 1 }], MOTION.fade)); leaving(el, x => move(x, [{ opacity: 1 }, { opacity: 0 }], MOTION.fade, "forwards")) }} class="hints co-hints" role="listbox" aria-label={hintLabel()}>
          <Show when={cmdHints().length} fallback={
            <>
              <Show when={agentHints().length}>
                <div class="co-helpers">
                  <For each={agentHints()}>{(c, i) => (
                    <button type="button" class="co-helper" role="option" aria-selected={i() === at()} onPointerDown={hintPointerDown} onPointerEnter={hintHover(i())} onClick={() => use(c.text)}>
                      <Mark agent={c.id!} size={16} />{c.name}
                    </button>
                  )}</For>
                </div>
              </Show>
              <Show when={fileHints().length}>
                <div class="co-hints-files">
                  <For each={fileHints()}>{(c, i) => {
                    const idx = () => agentHints().length + i()
                    return (
                      <button type="button" role="option" aria-selected={idx() === at()} onPointerDown={hintPointerDown} onPointerEnter={hintHover(idx())} onClick={() => use(c.text)}>
                        <span class="co-file-name">{c.name}</span>
                        <Show when={c.about}><span class="co-file-dir">{c.about}</span></Show>
                      </button>
                    )
                  }}</For>
                </div>
              </Show>
            </>
          }>
            <For each={cmdHints()}>{(c, i) => (
              <button type="button" role="option" aria-selected={i() === at()} onPointerDown={hintPointerDown} onPointerEnter={hintHover(i())} onClick={() => use(c.text)}>
                <b>{c.name}</b><span>{c.about}</span>
              </button>
            )}</For>
          </Show>
        </div>
      </Show>
      <Show when={p.files.length}>
        <div class="files" ref={flow}><For each={p.files}>{f => <span class="chip" classList={{ "co-image": !!f.path && IMAGE.test(f.path) }} title={f.name} ref={el => { queueMicrotask(() => show(el, "scale(.8)")); leaving(el, x => hide(x, "scale(.8)")) }}><Show when={f.path} fallback={<span class="spin" />}><Show when={IMAGE.test(f.path!)} fallback={<><Icon name="File" size={16} />{f.name}</>}><img src={image(f.path!)} alt={f.name} /></Show></Show><Show when={!f.path}>{f.name}</Show><button type="button" aria-label={IMAGE.test(f.path ?? "") ? "Remove image" : `Remove ${f.name}`} onClick={() => p.onFiles(now => now.filter(x => x.id !== f.id))}><Icon name="Close" size={14} /></button></span>}</For></div>
      </Show>
      <div class="co-clip"><div class="co-field">
        <div ref={mirror} class="co-mirror" aria-hidden="true" />
        <textarea ref={field} rows="1" value={p.draft} placeholder={over() ? "Drop files here" : p.placeholder} aria-label="Message"
          onCompositionStart={() => setComposing(true)}
          onCompositionEnd={() => setComposing(false)}
          onInput={e => p.onDraft(e.currentTarget.value)}
          onKeyDown={key}
          onPaste={paste} />
        <div ref={layer} class="co-letters" aria-hidden="true"><i ref={caret} class="co-caret" /></div>
      </div></div>
      <div class="composer-row">
        <input ref={pick} type="file" multiple hidden onChange={e => { add([...e.currentTarget.files!]); e.currentTarget.value = "" }} />
        <Button ref={plus} kind="bar" class="round dim" label={sending() ? "Attaching files" : "Attach"} onClick={() => (p.commands?.length ? setMenu(true) : pick.click())}><Turn on={sending()} other={<span class="spin" />}><Icon name="Plus" size={22} /></Turn></Button>
        <Popup at={() => plus} open={menu()} onClose={() => setMenu(false)} label="Attach" width={200}>
          <MenuItem icon="File" text="Files" onPick={() => { setMenu(false); pick.click() }} />
          <MenuItem icon="Tools" text="Commands" onPick={() => { setMenu(false); setHidden(false); use("/") }} />
        </Popup>
        {p.left}
        <span class="grow" />
        {p.right}
        {/* The tap leaves the focus where it is: the keyboard of a phone stays up. */}
        <Button ref={send_} onPointerDown={e => e.preventDefault()} kind={stops() ? "stop" : "main"} class={`round send co-send${shown() ? "" : " co-off"}`} label={stops() ? "Stop" : "Send"} disabled={!stops() && !ready()}
          onClick={() => (stops() ? p.onStop?.() : go())}>
          <Turn on={stops()} other={<span class="stop-mark" />}><Icon name="Send" size={20} /></Turn>
        </Button>
      </div>
    </div>
  )
}

/** The draft text of each chat stays in localStorage (files do not). */
const [drafts, setDrafts] = createStore<Record<string, string>>({})
const [files, setFiles] = createStore<Record<string, Attached[]>>({})
const savedDrafts = readDrafts()
const hydrated = new Set<string>()
let draftTimer: number | undefined

const flushDrafts = () => {
  if (draftTimer !== undefined) { clearTimeout(draftTimer); draftTimer = undefined }
  writeDrafts(savedDrafts)
}
const persistDraft = (storageKey: string, text: string, now = false) => {
  if (text) savedDrafts[storageKey] = text
  else delete savedDrafts[storageKey]
  if (now) { flushDrafts(); return }
  if (draftTimer !== undefined) clearTimeout(draftTimer)
  draftTimer = window.setTimeout(flushDrafts, DRAFT_SAVE_MS)
}

export function Composer() {
  const s = () => session()
  const name = () => current()
  const key = () => name() ?? ""
  const storageKey = () => (name() ? s()?.chat || name()! : "new")
  const u = () => (name() ? data.usage[name()!] : null)
  const mode = () => s()?.modes?.find(m => m.id === s()?.mode)
  const ready = () => !!s() && !s()!.external
  const [cold, setCold] = createSignal<{ tokens: number; expiresAt: number; send: () => void; text: string; files: string[] } | null>(null)
  const [coldAsked, setColdAsked] = createSignal<Record<string, number>>({})

  onMount(() => {
    const onHide = () => flushDrafts()
    addEventListener("pagehide", onHide)
    addEventListener("beforeunload", onHide)
    onCleanup(() => { removeEventListener("pagehide", onHide); removeEventListener("beforeunload", onHide); flushDrafts() })
  })

  // Hydrate each chat's saved draft text once from localStorage.
  createEffect(() => {
    const k = key(), sk = storageKey()
    if (hydrated.has(sk)) return
    hydrated.add(sk)
    const saved = savedDrafts[sk]
    if (!saved) return
    const now = drafts[k] ?? ""
    setDrafts(k, now.trim() ? `${saved}\n${now}` : saved)
  })

  const setDraft = (k: string, t: string, sk = k ? (data.sessions.find(x => x.name === k)?.chat || k) : "new", now = false) => {
    setDrafts(k, t)
    persistDraft(sk, t, now)
  }

  createEffect(on(back, b => {
    if (!b) return
    const prev = drafts[b.chat] ?? ""
    const next = prev.trim() ? `${prev}\n${b.text}` : b.text
    setDraft(b.chat, next)
    setFiles(b.chat, f => [...(f ?? []), ...(b.files ?? []).map(path => ({ id: ++attached, name: path.split("/").pop()!.replace(/^[0-9a-f]{6}-/, ""), path }))])
    setBack(null)
  }))

  const [voice, setVoice] = createSignal<Speech>()
  const [unsafe, setUnsafe] = createSignal(false)
  /** Only a page with https gets the microphone. */
  const speak = async (run: (v: Speech) => void) => {
    if (!navigator.mediaDevices?.getUserMedia) return void setUnsafe(true)
    const v = voice() ?? await speech()
    setVoice(() => v)
    run(v)
  }
  const dictates = () => voice()?.dictating() ?? null
  // The words belong to the box that they started in.
  createEffect(on(key, () => voice()?.stopDictation(), { defer: true }))
  onCleanup(() => { voice()?.stopDictation(); voice()?.stopVoice() })

  const sendNow = (n: string, text: string, paths: string[]) => {
    say(text, paths)
    setDraft(n, "", storageKey(), true)
    setFiles(n, [])
  }

  return (
    <>
    <Show when={!name()}><div class="pills"><FolderPill /></div></Show>
    <Show when={voice()?.setup()}><Suspense><VoiceSetup /></Suspense></Show>
    <Show when={unsafe()}>
      <Dialog title="The microphone needs https" onClose={() => setUnsafe(false)} buttons={<><Button onClick={() => setUnsafe(false)}>Cancel</Button><Show when={safeUrl()}><Button kind="main" onClick={() => { location.href = `${safeUrl()}/${location.hash}` }}>Open with https</Button></Show></>}>
        <p>{safeUrl() ? "The browser warns once about the certificate of your phone: continue to the page." : "Open mtty Remote with the https address of your home network."}</p>
      </Dialog>
    </Show>
    <Show when={!talking() || talking() !== name()} fallback={<Suspense><VoicePanel /></Suspense>}>
    <Box
      draft={drafts[key()] ?? ""} onDraft={t => setDraft(key(), t, storageKey())} files={files[key()] ?? []} chat={key()} cwd={name() ? s()?.path : newCwd()} agent={name() ? s()?.window : newAgent()} onFiles={(f, chat = key()) => setFiles(chat, f(files[chat] ?? []))}
      placeholder={!name() ? "Ask an agent…" : !s() ? "This chat ended on the phone" : s()!.external ? OUTSIDE : s()!.login ? "Sign in on the phone first" : data.commands[name()!]?.length ? "Type / for commands" : "Message…"}
      commands={name() ? data.commands[name()!] : undefined}
      canSendEmpty={!name()}
      stop={!!name() && !!s()?.busy} onStop={() => name() && send("stop", { session: name() })}
      onSend={() => {
        voice()?.stopDictation()
        if (!name()) {
          // Not connected: the message stays in the box.
          if (!startNew((drafts[""] ?? "").trim(), (files[""] ?? []).map(f => f.path!))) return
          setDraft("", "", "new", true)
          setFiles("", [])
          return
        }
        if (!ready()) return
        const n = name()!, text = (drafts[n] ?? "").trim(), paths = (files[n] ?? []).map(f => f.path!)
        const coldTokens = coldCacheTokens(u(), Math.floor(Date.now() / 1000))
        const expiresAt = (u() as UsageWithCache | null | undefined)?.cache?.expiresAt ?? 0
        if (coldTokens !== null && coldAsked()[n] !== expiresAt) {
          setCold({ tokens: coldTokens, expiresAt, text, files: paths, send: () => sendNow(n, text, paths) })
          return
        }
        sendNow(n, text, paths)
      }}
      left={
        <Show when={name()} fallback={<ModelPill agent={newAgent()} model={newModel() ?? null} name={newModel() ? modelName(data.models[newAgent()]?.list.find(m => m.id === newModel())?.name ?? newModel()!) : agentName(newAgent())} effort={newEffort() ?? ownEffort() ?? null} own={ownEffort()}
          onModel={m => keep({ models: { ...pick.models, [newAgent()]: m } })} onEffort={e => keep({ efforts: { ...pick.efforts, [newAgent()]: e } })} agents={newAgents()} onAgent={h => keep({ agent: h })} />}>
          <Show when={s()}>
            <ModelPill agent={s()!.window} model={u()?.modelId ?? null} name={u()?.model ? modelName(u()!.model!) : agentName(s()!.window)} effort={u()?.effort ?? null} levels={u()?.efforts}
              onModel={m => send("model", { session: name(), model: m })} onEffort={e => send("effort", { session: name(), level: e })} />
          </Show>
        </Show>
      }
      right={<>
        <Show when={name()} fallback={<Show when={newModes().length}><ModePill mode={newMode() ?? newModes()[0].id} modes={newModes()} onPick={m => keep({ modes: { ...pick.modes, [newAgent()]: m } })} /></Show>}>
          <Show when={s() && mode()}><ModePill mode={s()!.mode!} modes={s()!.modes!} onPick={m => send("mode", { session: name(), mode: m })} /></Show>
        </Show>
        <Show when={!name() || ready()}>
          <Show when={voicePrefs.micButton}><Button kind="bar" class={`round${dictates() ? " vo-on" : ""}`} label={dictates() ? "Stop listening" : "Dictate"} aria-pressed={!!dictates()} onClick={() => { const k = key(); void speak(v => v.dictate(() => drafts[k] ?? "", t => setDraft(k, t))) }}>
            <Turn on={dictates() === "loading"} other={<span class="spin" />}><Icon name="Mic" size={20} /></Turn>
          </Button></Show>
          <Show when={voicePrefs.modeButton && name() && !(drafts[key()] ?? "").trim() && !files[key()]?.length}>
            <Button kind="bar" class="round" label="Voice mode" onClick={() => { const n = name()!; void speak(v => v.startVoice(n)) }}><Icon name="Voice" size={20} /></Button>
          </Show>
        </Show>
      </>}
    />
    </Show>
    <Show when={cold()}>{c => (
      <Dialog title="This chat went idle" onClose={() => setCold(null)} buttons={
        <>
          <Button onClick={() => {
            const cur = s(), n = name()
            setCold(null)
            if (!cur || !n) return
            const text = [c().text, ...c().files.map(f => `@${f}`)].filter(Boolean).join(" ")
            start({ cwd: cur.path, harness: cur.window, text }, cur.title || agentName(cur.window))
            setDraft(n, "", storageKey(), true)
            setFiles(n, [])
          }}>New Chat</Button>
          <Button kind="main" onClick={() => {
            const n = name()
            if (n) setColdAsked(prev => ({ ...prev, [n]: c().expiresAt }))
            const go = c().send
            setCold(null)
            go()
          }}>Continue Here</Button>
        </>
      }>
        <p>~{tokens(c().tokens)} tokens: next message uses more of your plan.</p>
      </Dialog>
    )}</Show>
    </>
  )
}

export function ModePill(p: { mode: string; modes: Mode[]; onPick: (id: string) => void }) {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const now = () => p.modes.find(m => m.id === p.mode)
  const label = () => now()?.name ?? p.mode
  return (
    <>
      <Button ref={at} kind="bar" class={`round co-mode co-${now()?.kind}`} label={`Permission mode: ${label()}`} onClick={() => setOpen(true)}><Icon name={MODE_ICON[now()?.kind ?? ""] ?? "Guard"} size={20} /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Permission mode">
        <For each={p.modes}>{m => <div class={`co-mode co-${m.kind}`}><MenuItem icon={MODE_ICON[m.kind] ?? "Guard"} text={m.name} on={m.id === p.mode} onPick={() => { setOpen(false); if (m.id !== p.mode) p.onPick(m.id) }} /></div>}</For>
      </Popup>
    </>
  )
}

/** The effort on the model button, as Settings, Look says: the words, or a ring with a part for each level of the model. */
function Effort(p: { level: string; levels: string[] }) {
  const ring = () => (look.effort_style === "bars" ? effortParts(p.level, p.levels) : null)
  return (
    <Show when={effortTag(p.level) && look.effort_style !== "hidden"}>
      <Show when={ring()} fallback={<small class="effort-text">{effortText(p.level)}</small>}>{r => <Ring full={r()[0]} parts={r()[1]} label={effortText(p.level)} />}</Show>
    </Show>
  )
}
/** effortColors in AgentParts.kt: the highest level is a rainbow. */
const effortStroke = (i: number, full: number, parts: number) => look.effort_colors === "Parts" || (full === parts && parts > 1) ? effortColor(i, parts)
  : look.effort_colors === "Level" ? effortColor(full - 1, parts) : `color-mix(in srgb, var(--accent) ${Math.round(45 + (55 * full) / parts)}%, transparent)`
/** EffortRing in UiKit.kt: the line of the icons, round ends, full from the top on. */
export function Ring(p: { full: number; parts: number; label: string }) {
  const W = 2.3, R = (24 - W) / 2, cap = (W / R) * (180 / Math.PI)
  const arc = (i: number) => {
    const gap = p.parts === 1 ? 0 : cap + 360 * 0.035, sweep = Math.min(359.9, Math.max(1, 360 / p.parts - gap))
    const from = -90 + gap / 2 + (i * 360) / p.parts
    const at = (deg: number) => `${12 + R * Math.cos((deg * Math.PI) / 180)} ${12 + R * Math.sin((deg * Math.PI) / 180)}`
    return `M${at(from)}A${R} ${R} 0 ${sweep > 180 ? 1 : 0} 1 ${at(from + sweep)}`
  }
  return (
    <svg class="effort" viewBox="0 0 24 24" role="img" aria-label={`Effort ${p.label}`} stroke-width={W}>
      <For each={Array.from({ length: p.parts }, (_, i) => i)}>{i => <path d={arc(i)} style={i < p.full ? { stroke: effortStroke(i, p.full, p.parts) } : undefined} />}</For>
    </svg>
  )
}

export function ModelPill(p: { agent: string; model: string | null; name: string; effort: string | null; levels?: string[]; own?: string; onModel: (id?: string) => void; onEffort: (level?: string) => void; agents?: string[]; onAgent?: (h: string) => void }) {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  const [all, setAll] = createSignal(false)
  let at!: HTMLButtonElement
  const list = () => data.models[p.agent]
  /** What the session itself says, else the list of its agent. */
  const levels = () => p.levels ?? effortsFor(list(), p.model)
  // New chat: "Default" only when nobody can tell which level that is. A running chat: the pick waits for Apply.
  const choices = () => (p.agents ? [...(p.own ? [] : ["Default"]), ...levels().filter(l => l !== "default")] : levels())
  const [want, setWant] = createSignal<string | null>(null)
  const now = () => (p.agents ? p.effort ?? "Default" : want() ?? p.effort ?? "default")
  const changed = () => !p.agents && now() !== (p.effort ?? "default")
  const title = () => (p.agent === "pi" || p.agent === "pimono" ? "Thinking" : p.agent === "opencode" || p.agent === "codex" ? "Reasoning" : "Effort")
  const pickLevel = (l: string) => (p.agents ? p.onEffort(l === "Default" || l === p.own ? undefined : l) : setWant(l))
  createEffect(() => { if (open()) { setQ(""); setWant(null); setAll(false) } })
  createEffect(on(() => (open() || p.effort ? p.agent : null), agent => { if (agent) needModels(agent) }))
  const hits = createMemo(() => {
    const words = q().toLowerCase().split(/\s+/).filter(Boolean)
    return (list()?.list ?? []).filter(m => m.usable !== false && words.every(w => `${m.name} ${m.id} ${m.group}`.toLowerCase().includes(w)))
  })
  /** Hundreds of models open slowly: the first ones and the picked one, all on a click or a search. */
  const cut = () => !all() && !q() && hits().length > MODELS_SHORT + 1
  const groups = createMemo(() => {
    const out = new Map<string, NonNullable<ReturnType<typeof list>>["list"]>()
    for (const m of cut() ? hits().filter((m, i) => i < MODELS_SHORT || selected(m.id, p.model)) : hits()) out.set(m.group ?? "", [...(out.get(m.group ?? "") ?? []), m])
    return [...out]
  })
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => setOpen(true)} aria-label={`Model: ${p.name}`}><Mark agent={p.agent} size={16} /><Swap text={p.name} /><Show when={p.effort}><Effort level={p.effort!} levels={levels()} /></Show></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Model and agent" width={340}>
        <Show when={p.agents}><h3>Agent</h3><div class="agents"><For each={p.agents}>{h => <button type="button" class="agent" aria-pressed={h === p.agent} onClick={() => p.onAgent!(h)}><Mark agent={h} size={16} />{agentName(h)}</button>}</For></div></Show>
        <Show when={(list()?.list.length ?? 0) > 10}><label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search models" autofocus={!TOUCH} /></label></Show>
        <h3>Model</h3>
        <div class="models">
          <Show when={list()} fallback={<p class="note"><span class="spin" /> Loading</p>}>
            <Show when={p.agents && list()!.list.length && !q()}><MenuItem text="Default" detail="The model the agent picks" on={!p.model} onPick={() => { setOpen(false); p.onModel(undefined) }} /></Show>
            <For each={groups()} fallback={<Show when={!list()!.list.length}><p class="note">No model yet. Add a provider key in Settings.</p></Show>}>{([group, models]) => (
              <><Show when={group}><h3>{group}</h3></Show><For each={models}>{m => <MenuItem text={modelName(m.name)} detail={m.note} on={selected(m.id, p.model)} onPick={() => { setOpen(false); if (!selected(m.id, p.model)) p.onModel(m.id) }} />}</For></>
            )}</For>
            <Show when={cut()}><Button kind="row" onClick={() => setAll(true)}><Icon name="Down" size={20} />Show All {hits().length} Models</Button></Show>
          </Show>
        </div>
        <Show when={levels().length}>
          <h3>{title()}</h3>
          <div class="efforts" role="radiogroup" aria-label={title()}><For each={choices()}>{e => <button type="button" role="radio" aria-checked={e === now()} onClick={() => pickLevel(e)}>{e}</button>}</For></div>
          <Show when={changed()}>
            <Show when={p.agent === "claude" || p.agent.startsWith("claude_")}><p class="note">Next message re-reads the chat (uses more limit).</p></Show>
            <Button kind="row" onClick={() => { p.onEffort(now()); setOpen(false) }}><Icon name="Check" size={20} />Apply</Button>
          </Show>
        </Show>
      </Popup>
    </>
  )
}
