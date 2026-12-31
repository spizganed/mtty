// The link to mttyd (docs/PROTOCOL.md) and all that the page knows from it.
import { batch, createEffect, createRoot, createSignal } from "solid-js"
import { createStore, produce, reconcile } from "solid-js/store"
import { onPick, takeLook } from "./prefs"
import { handoff, agentName } from "./words"
import { Notes } from "./voice/turns"

export interface FormQuestion { question: string; header: string; multi: boolean; options: { label: string; description: string }[] }
export interface Prompt {
  question: string; detail: string; options: string[]; kind?: string; form?: FormQuestion[]
  id?: string | null; agent?: string | null; tool?: string | null; reason?: string | null; expiresAt?: number | null
}
export interface SubagentShell { task: string; tool: string; desc: string; parent?: string; parentTool?: string; startedAt?: number }
export interface Session {
  name: string; window: string; title: string | null; path: string; project: string | null; chat: string | null; busy: boolean; ready: boolean
  prompt: Prompt | null; login: unknown; limit: { resetsAt?: number } | null; mode: string | null; modes?: Mode[]; helpers?: number; failed?: boolean; replyAt?: number; startedAt?: number; paused?: number | null
  shells?: number; shellTools?: string[]; cronTools?: string[]; subagentShells?: SubagentShell[]; waitingHelpers?: string[]; runningHelpers?: string[]
  headless: boolean; external: unknown; caps: Record<string, boolean>
}
export interface Row {
  key: string; id: string; kind: "user" | "reply" | "thinking" | "tool" | "notice" | "error"; text?: string; ts?: number
  /** A message of the user: its id at sending, how far it got, and its pictures. */
  after?: string // of a message of this page: the row that was the last one
  cid?: string; sent?: "sending" | "sent" | "queued" | "failed"; why?: string; files?: string[]; images?: string[]
  /** Its id in the queue of mttyd, and true when another screen sent it. */
  qid?: string; other?: boolean
  /** A step. [live]: the result so far, or a helper that works on. [end]: when its result came. */
  end?: number; name?: string; input?: Record<string, unknown>; result?: string; error?: boolean; live?: boolean; subagent?: boolean; harness?: string; model?: string; effort?: string; delegateId?: string
  status?: string; task?: boolean; tool?: string; event?: string; pics?: Record<string, string>
}
export interface DelegateRun {
  id: string; harness: string; role: string; model?: string | null; effort?: string | null
  done: boolean; error?: string | null; startedAt: number; endedAt?: number | null
}
export interface Past { id: string; harness: string; cwd: string; title: string; modified: number; project: string | null; external?: boolean; failed?: string | null }
/** A permission mode of an agent, with its own id and name. `kind` is for the icon. */
export interface Mode { id: string; name: string; kind: string }
export interface Project { name: string; path: string }
export interface Model { id: string; name: string; group?: string; note?: string; usable?: boolean; efforts?: string[]; defaultEffort?: string }
export interface Models { list: Model[]; efforts: string[]; ready: boolean; defaultEffort?: string }
export interface Limit { used_percentage: number; resets_at: number }
export interface Account { harness: string; agent: string; name: string; signedIn: boolean; stale: boolean; oldSignIn?: boolean; fiveHour: Limit | null; sevenDay: Limit | null; windows: (Limit & { label: string })[]; at: number }
export interface Totals { input: number; output: number; cacheRead: number; cacheWrite: number; cost: number; turns: number; api?: number }
type ByKey = Record<string, Totals>
export interface History { days: { day: string; agents: ByKey }[]; models: ByKey; projects: ByKey; hours: ByKey }
/** `own`: it has a page of its own in the app. `reach`: a website, and if other devices reach it. `all`: its command listens on every network. `up`: how long it runs. `fix`: the request to an agent. */
export interface Service {
  id: string; label: string; state: string; port: number | null; error: string | null; own: boolean; kind: string; command: string; cwd: string; autostart: boolean; restart: boolean; env: string
  reach: boolean | null; all: boolean; reason: string | null; up: string | null; startedBy: string | null; fix: string | null
}
interface SvcAnswer { ok: boolean; error?: string; services?: Service[]; lines?: string[]; state?: string; id?: string; port?: number; dirs?: string[]; errors?: Record<string, string> }
export interface Usage { model: string | null; modelId: string | null; effort: string | null; efforts?: string[]; context: { used_percentage: number; total_input_tokens: number; context_window_size: number } | null; fiveHour: Limit | null; sevenDay: Limit | null; cost?: number | null }
export interface Look { id?: string; row: Row; now?: string; back?: Part; change?: Part; gone?: Part; error?: string }
interface Part { count: number; names: string[] }
export type Link = "checking" | "unpaired" | "connecting" | "open"
interface Item { id: string; kind: string; [k: string]: any }

const [link, setLink] = createSignal<Link>("checking")
const [current, setCurrent] = createSignal<string | null>(null)
const PAGES = ["usage", "servers", "keys", "look", "settings"] as const
export type PageName = (typeof PAGES)[number]
/** A page that is no chat. Its address has a slash, which no name of a session has. */
const [page, setPage] = createSignal<PageName | null>(null)
/** What stands beside the chat on a wide window (side.tsx). */
export type SideName = "agents" | "terminal" | "usage"
const [side, setSide] = createSignal<SideName | null>((localStorage.getItem("mtty.side") || null) as SideName | null)
export function openSide(name: SideName | null) {
  setSide(name)
  localStorage.setItem("mtty.side", name ?? "")
}
const ROOMY = matchMedia("(min-width: 1280px)")
/** The window has room for a chat and something beside it. */
const [roomy, setRoomy] = createSignal(ROOMY.matches)
ROOMY.addEventListener("change", e => setRoomy(e.matches))
/** The terminal beside each chat. */
export const [beside, setBeside] = createStore<Record<string, string>>({})
const [starting, setStarting] = createSignal<string | null>(null)
const [toast, setToast] = createSignal<{ text: string; error?: boolean; action?: string; run?: () => void } | null>(null)
const [look, setLook] = createSignal<Look | null>(null)
export type StepFile = { path: string; added: number; removed: number; binary?: boolean; deleted?: boolean }
export type TurnHunk = { before: string; after: string; state: "in" | "out" | "changed" }
export type TurnHunks = { list: TurnHunk[]; error?: string }
export type ReviewAt = { session: string; replyKey: string }
const [review, setReview] = createSignal<ReviewAt | null>(null)
export interface PeekMessage { role: string; text: string }
export interface ChatPeek { harness: string; id: string; messages: PeekMessage[] }
const [found, setFound] = createSignal<{ q: string; list: (Past & { text?: string })[]; more?: boolean } | null>(null)
const [peek, setPeek] = createSignal<ChatPeek | null>(null)
export const [historyLoaded, setHistoryLoaded] = createSignal(false)
const [data, set] = createStore({
  sessions: [] as Session[],
  /** The terminals: shells, and agents that run in their own screen. */
  terminals: [] as Session[],
  harness: [] as string[],
  /** The agents that are on the phone, by id. */
  installed: {} as Record<string, boolean>,
  history: [] as Past[],
  pins: [] as string[],
  projects: [] as Project[],
  models: {} as Record<string, Models>,
  agentModes: {} as Record<string, Mode[]>,
  rows: {} as Record<string, Row[]>,
  loaded: {} as Record<string, boolean>,
  /** The names that the user gave to chats, by the id of the chat. */
  names: {} as Record<string, string>,
  working: {} as Record<string, string | null>,
  /** The steps that Skip can end. */
  skippable: {} as Record<string, string[]>,
  usage: {} as Record<string, Usage | null>,
  commands: {} as Record<string, { name: string; description: string }[]>,
  marks: {} as Record<string, Record<string, string>>,
  /** The files each turn changed: session, user item id. */
  changes: {} as Record<string, Record<string, StepFile[]>>,
  /** The files that a command changed: session, tool call. */
  steps: {} as Record<string, Record<string, StepFile[]>>,
  /** The texts of those files, by stepText. */
  texts: {} as Record<string, { before?: string; after?: string; error?: string }>,
  /** The hunks of a changed file, by stepText. */
  hunks: {} as Record<string, TurnHunks>,
  /** The hunks kept in this browser, by hunkKey. */
  kept: {} as Record<string, boolean>,
  delegates: {} as Record<string, DelegateRun[]>,
  unread: {} as Record<string, boolean>,
  images: {} as Record<string, string>,
  accounts: null as Account[] | null,
  usageHistory: null as History | null,
  services: null as Service[] | null,
})
export { page, roomy, side, current, data, found, link, look, peek, review, setFound, setLook, setPeek, setToast, starting, toast }
export const markRead = (name: string) => set("unread", name, false)
export const togglePin = (key: string) => {
  set("pins", list => (list.includes(key) ? list.filter(k => k !== key) : [...list, key]))
  send("chat-pins", { toggle: key })
}

export const session = () => data.sessions.find(s => s.name === current())
export const terminal = () => data.terminals.find(s => s.name === current())
/** False until the first list: only then a name in the address says if it is a chat or a terminal. */
export const [listed, setListed] = createSignal(false)
/** The terminal on screen takes the bytes of the link, and attaches again after a break. */
let bytes: ((b: Uint8Array) => void) | undefined, reopen: (() => void) | undefined
export function screen(on?: { bytes: (b: Uint8Array) => void; attach: () => void }) { bytes = on?.bytes; reopen = on?.attach }
export const type = (b: Uint8Array<ArrayBuffer>) => { if (ws?.readyState === WebSocket.OPEN) ws.send(b) }

/** The keys of rows that came with a reload: they do not animate in. */
export const quiet = new Set<string>()

let ws: WebSocket | undefined
let wait = 500
let tries = 0
let retry: ReturnType<typeof setTimeout> | undefined
let seq = 0
/** The chat that voice mode runs in. */
export const [talking, setTalking] = createSignal<string | null>(null)
export const notes = new Notes()
const noteKey = (name: string) => data.sessions.find(s => s.name === name)?.chat ?? name
/** The https address of this page, when it has http: only https gets the microphone. */
export const [safeUrl, setSafeUrl] = createSignal<string | null>(null)
const waiting = new Map<string, string>() // cid -> session, until mttyd says what became of it

export const stepText = (session: string, id: string, path: string) => [session, id, path].join("\n")
export const hunkKey = (session: string, id: string, path: string, n: number) => `${session}\n${id}\n${path}\n${n}`

/** Review has a step of its own in the browser: Back closes it (popstate, to). */
export function openReview(session: string, replyKey: string) {
  if (!review()) history.pushState(null, "", location.href)
  setReview({ session, replyKey })
}
export function closeReview() { if (review()) { setReview(null); history.back() } }
export function askHunks(session: string, id: string, path: string) { send("turn-hunks", { session, id, path }) }
export function keepHunks(session: string, id: string, path: string, ns: number[]) {
  batch(() => { for (const n of ns) set("kept", hunkKey(session, id, path, n), true) })
}
export function setHunks(session: string, id: string, path: string, ns: number[], undo: boolean) {
  batch(() => { for (const n of ns) set("kept", hunkKey(session, id, path, n), undefined as never) })
  send("turn-hunk", { session, id, path, ns, undo })
}

export function send(t: string, fields: Record<string, unknown> = {}): boolean {
  if (ws?.readyState !== WebSocket.OPEN) return false
  ws.send(JSON.stringify({ t, ...fields }))
  return true
}

/** Picks of the look that did not go out: the link was down. */
let picks: object = {}
onPick(f => { if (!send("look", { set: f })) picks = { ...picks, ...f } })

/** Opens the link, and again after each break. A browser hides why a WebSocket was refused: `/me` says if this PC is paired.
 * direct: without that question. After a dead link it would go out over the other dead connections that the browser keeps; a WebSocket has a new one. */
export async function connect(direct = false): Promise<void> {
  const mine = ++tries
  clearTimeout(retry)
  checks ??= setInterval(() => checkLink(), 5000)
  if (!direct) {
    const me = await fetch("/me", { signal: AbortSignal.timeout(ME_MS) }).catch(() => null)
    if (mine !== tries) return // a later call has the link
    if (me?.status === 401) return void setLink("unpaired")
    if (!me?.ok) return again()
    setSafeUrl(me.headers.get("Mtty-Https"))
  }
  if (ws) { ws.onopen = ws.onmessage = ws.onclose = null; ws.close() }
  const s = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws`)
  ws = s
  heard = Date.now()
  probed = 0
  s.onopen = () => {
    heard = linkAt = Date.now()
    wait = 500
    setLink("open")
    if (Object.keys(picks).length) { send("look", { set: picks }); picks = {} }
    for (const src of asked) if (!data.images[src]) asked.delete(src)
    setWaits(n => n + 1)
    for (const t of ["look", "chat-pins", "chat-names", "list", "history", "projects", "agents"]) send(t)
    send("visible", { on: !document.hidden })
    if (current() && !terminal()) follow(current()!)
    reopen?.()
  }
  s.binaryType = "arraybuffer"
  s.onmessage = e => { heard = Date.now(); probed = 0; if (typeof e.data === "string") batch(() => handle(JSON.parse(e.data as string))); else bytes?.(new Uint8Array(e.data as ArrayBuffer)) }
  s.onclose = () => again()
}
function again(direct = false) {
  // What waited for an answer over the old link gets none.
  if (link() === "open") { setStarting(null); shell = false; forChat = null; answered?.({ ok: false, error: "The phone is not connected." }) }
  setLink("connecting")
  clearTimeout(retry)
  retry = setTimeout(() => connect(direct), wait)
  wait = Math.min(wait * 2, 8000)
}
/** A link can die with no word to the browser (sleep, another network), and it hides the pings of mttyd. So a silent link gets a question, and one that does not answer is opened again. */
const QUIET_MS = 20_000, DEAD_MS = 10_000, ME_MS = 6000
let heard = 0, probed = 0, linkAt = 0
function checkLink(now = false) {
  if (!ws || ws.readyState > WebSocket.OPEN) return // again() is at work
  if (ws.readyState === WebSocket.OPEN && ws.bufferedAmount) return // a large upload is on its way: the question would wait behind it
  const t = Date.now()
  if (ws.readyState === WebSocket.CONNECTING ? t - heard > DEAD_MS : probed && t - probed > DEAD_MS) {
    ws.onopen = ws.onmessage = ws.onclose = null
    ws.close()
    again(true)
  } else if (!probed && (now || t - heard > QUIET_MS) && send("list")) probed = t
}
let checks: ReturnType<typeof setInterval> | undefined
addEventListener("online", () => { wait = 500; checkLink(true) })

export async function pair(code: string): Promise<string | null> {
  const r = await fetch("/pair", { method: "POST", body: JSON.stringify({ code, name: pcName() }) }).catch(() => null)
  if (!r) return "The phone did not answer. Check that it is on and on the same network."
  if (!r.ok) return (await r.text()) || "That did not work."
  void connect()
  return null
}
/** Asks to pair with a scan: `id` goes into the QR code, `secret` stays on this page. */
export async function askPair(): Promise<{ id: string; secret: string } | null> {
  const r = await fetch("/pair-ask", { method: "POST", body: JSON.stringify({ name: pcName() }) }).catch(() => null)
  return r?.ok ? r.json() : null
}
/** True when the phone said yes: this PC is paired then. Null: the question is over. */
export async function askedPair(ask: { id: string; secret: string }): Promise<boolean | null> {
  const r = await fetch("/pair-wait", { method: "POST", body: JSON.stringify(ask) }).catch(() => null)
  if (r?.status === 204) void connect()
  return !r || r.status === 202 ? false : r.status === 204 ? true : null
}
/** What the phone calls this PC: "Firefox on Linux". */
function pcName() {
  const ua = navigator.userAgent
  const find = (list: [RegExp, string][], other: string) => list.find(([r]) => r.test(ua))?.[1] ?? other
  const browser = find([[/Edg\//, "Edge"], [/OPR\//, "Opera"], [/Firefox\//, "Firefox"], [/Chrome\//, "Chrome"], [/Safari\//, "Safari"]], "Browser")
  return `${browser} on ${find([[/Windows/, "Windows"], [/Android/, "Android"], [/iPhone|iPad/, "iOS"], [/Mac OS/, "Mac"], [/CrOS/, "ChromeOS"], [/Linux/, "Linux"]], "a PC")}`
}

/** A question that takes the place of another is a new object: a merge would leave the old words on the card with the new command. */
function newPrompt(x: Session) {
  const i = data.sessions.findIndex(o => o.name === x.name), old = data.sessions[i]?.prompt
  if (old && (old.id !== x.prompt?.id || old.detail !== x.prompt?.detail || old.question !== x.prompt?.question)) set("sessions", i, "prompt", null)
}

/** mttyd titles a new session with its session name: a chat has no title then, and reads "New Chat". A terminal keeps it. */
const titleOf = (x: Session) => data.names[x.chat ?? ""] ?? (x.window !== "shell" && x.title === x.name ? "" : x.title)

function handle(m: any) {
  const s: string = m.session
  switch (m.t) {
    case "sessions": {
      const here = current(), was = !!here && (!!session() || !!terminal())
      for (const x of m.list as Session[]) { x.title = titleOf(x); newPrompt(x) }
      const isTerm = (x: Session) => x.window === "shell" || (!x.headless && !x.external)
      set("terminals", reconcile(m.list.filter(isTerm), { key: "name" }))
      const before = new Map(data.sessions.map(x => [x.name, x.busy]))
      const gone = [...before.keys()].some(n => !m.list.some((x: Session) => x.name === n))
      setListed(true)
      set("sessions", reconcile(m.list.filter((x: Session) => !isTerm(x)), { key: "name" }))
      set("harness", m.harness)
      for (const x of data.sessions) if (before.get(x.name) && !x.busy && !seen(x.name)) set("unread", x.name, true)
      if (gone || data.sessions.length !== before.size) send("history")
      // `killed` goes only to the link that closed the chat. After a start the phone may still open its chats again: they get a moment.
      if (here && !session() && !terminal()) {
        if (was && Date.now() - linkAt > REOPEN_MS) left(here)
        else setTimeout(() => { if (link() === "open" && current() === here && !session() && !terminal()) left(here) }, REOPEN_MS)
      }
      break
    }
    case "status": {
      const i = data.sessions.findIndex(x => x.name === m.session?.name)
      if (i >= 0) {
        if (data.sessions[i].busy && !m.session.busy && !seen(m.session.name)) set("unread", m.session.name, true)
        m.session.title = titleOf(m.session)
        newPrompt(m.session)
        set("sessions", i, reconcile(m.session))
      }
      break
    }
    case "chat-names":
      set("names", reconcile(m.names ?? {}))
      send("list")
      send("history")
      break
    case "history":
      for (const x of m.list as Past[]) x.title = data.names[x.id] ?? x.title
      set("history", reconcile(m.list, { key: "id" })); setHistoryLoaded(true); break
    case "chat-pins": set("pins", Array.isArray(m.list) ? m.list : []); break
    case "look": takeLook(m.look); break
    case "history-search": setFound({ q: m.q, list: m.list, more: !!m.more }); break
    case "history-peek": setPeek({ harness: m.harness, id: m.id, messages: m.messages ?? [] }); break
    case "project-files": dispatchEvent(new CustomEvent("mtty:project-files", { detail: m })); break
    case "projects": set("projects", reconcile(m.list, { key: "path" })); break
    case "agents": set("agentModes", Object.fromEntries(m.list.map((a: { id: string; modes?: Mode[] }) => [a.id, a.modes ?? []]))); set("installed", Object.fromEntries(m.list.map((a: { id: string; installed: boolean }) => [a.id, a.installed]))); break
    case "models": set("models", m.harness, { list: m.list, efforts: m.efforts ?? [], ready: m.ready, defaultEffort: m.defaultEffort }); break
    case "commands": if (s) set("commands", s, m.list); break
    case "working":
      set("skippable", s, m.working?.skippable ?? [])
      set("working", s, m.working ? (m.working.detail ?? "") : null)
      if (!m.working) settle(s)
      break
    case "usage": set("usage", s, reconcile(m.usage)); if (m.usage?.context) notes.context(noteKey(s), m.usage.context.used_percentage); break
    case "delegates": set("delegates", s, reconcile(m.list ?? [], { key: "id" })); break
    case "checkpoints":
      set("marks", s, reconcile(m.items ?? {}))
      set("changes", s, reconcile(m.changes ?? {}))
      set("steps", s, reconcile(m.steps ?? {}))
      break
    case "turn-diff": set("texts", stepText(s, m.id, m.path), { before: m.before, after: m.after, error: m.error }); break
    case "turn-hunks": {
      const k = stepText(s, m.id, m.path)
      const list: TurnHunk[] = Array.isArray(m.hunks) ? m.hunks : (data.hunks[k]?.list ?? [])
      // Merged by place: a change that stays keeps its element, and how far it is open.
      set("hunks", k, reconcile({ list, error: m.error }, { merge: true }))
      break
    }
    case "chat": merge(s, m.items, !!m.reset); break
    case "queue":
      queue(s, m.list)
      break
    case "unqueued": {
      const r = taking.get(m.id)
      taking.delete(m.id)
      if (!r) break
      if (!m.ok) { setToast({ text: "The agent already has this message.", error: true }); break }
      set("rows", s, rows => rows.filter(x => x.key !== r.key))
      setBack({ chat: s, text: r.text ?? "", files: r.files })
      break
    }
    case "sent": waiting.delete(m.cid); mark(s, m.cid, m.queued ? "queued" : "sent"); break
    case "send-failed": waiting.delete(m.cid); notes.lost(noteKey(s)); mark(s, m.cid, "failed", m.error); break
    case "image": if (m.data) set("images", m.src, `data:${m.mime};base64,${m.data}`); break
    case "created": setStarting(null); if (shell) { shell = false; send("list"); set("terminals", t => [...t, { name: m.session, window: "shell", title: null, path: "", project: null } as Session]) } if (forChat) { setBeside(forChat, m.session); forChat = null } else open(m.session); break
    case "detached": case "killed": left(s); break
    case "chat-size": sized?.(m); break
    case "rewind-look": if (look()?.id === m.id) setLook({ ...m, row: look()!.row }); break
    case "rewind": case "rewound":
      setToast(m.error ? { text: m.error, error: true } : { text: `${m.count === 1 ? "1 file" : `${m.count} files`} set back`, action: "Undo", run: () => send("rewind", { session: s, id: m.undo }) })
      break
    case "rewound-chat": {
      const text = words.get(s)
      words.delete(s)
      if (!m.error && text) setBack({ chat: s, text })
      if (m.error || m.count) setToast({ text: m.error ?? `${m.count === 1 ? "1 file" : `${m.count} files`} set back`, error: !!m.error, ...(m.count ? { action: "Undo", run: () => send("rewind", { session: s, id: m.undo }) } : {}) })
      break
    }
    case "usage-all": set("accounts", reconcile(m.list, { key: "harness" })); break
    case "usage-history": set("usageHistory", { days: m.days, models: m.models ?? {}, projects: m.projects ?? {}, hours: m.hours ?? {} }); break
    case "svc-res": answered?.(m); break
    case "key-res": case "key-news": void import("./keys").then(k => k.take(m)); break
    case "settings": case "settings-res": void import("./settings").then(s => s.take(m)); break
    case "error": setStarting(null); shell = false; forChat = null; setToast({ text: m.error, error: true }); break
  }
}

const REOPEN_MS = 5000
/** A chat or a terminal ended: the page lets go of it. */
function left(s: string) {
  if (review()?.session === s) setReview(null)
  for (const r of data.rows[s] ?? []) quiet.delete(r.key)
  if (current() === s) to(null)
}

const seen = (name: string) => name === current() && !document.hidden

// ---- the rows of a chat (ChatMerge.kt)

/** The key that a final row took from its live one: a reload gives it the same row on screen. */
const keys = new Map<string, string>()
const keyOf = (id: string) => keys.get(id) ?? id
const isMine = (r: Row) => r.kind === "user" && r.id.startsWith("mine-")

function merge(s: string, items: Item[], reset: boolean) {
  /** The pictures of a message come right before it, in the same list. */
  const pictures: Pictures = []
  if (reset) {
    // Messages that mttyd does not know yet stay at the end.
    const mine = (data.rows[s] ?? []).filter(r => isMine(r) && r.sent !== "sent" && !items.some(i => i.cid === r.cid || i.cids?.includes(r.cid)))
    const rows: Row[] = []
    for (const i of items) put(rows, i, pictures)
    flush(rows, pictures)
    for (const r of rows) quiet.add(r.key)
    set("rows", s, reconcile([...rows, ...mine.map(r => ({ ...r }))], { key: "key" }))
    set("loaded", s, true)
    return
  }
  if (!data.rows[s]) set("rows", s, [])
  // A growing live row is the common case: only its text changes.
  if (items.length === 1 && (items[0].id === "live" || items[0].id === "live-think")) {
    const i = data.rows[s].findIndex(r => r.id === items[0].id)
    if (i >= 0 && !stale(data.rows[s], i, items[0].id === "live-think")) return set("rows", s, i, "text", items[0].text)
  }
  set("rows", s, produce(rows => { for (const i of items) put(rows, i, pictures); flush(rows, pictures) }))
}

/** A live row that a later message or step (or reply, for thinking) follows belongs to an older part of the turn. */
function stale(rows: Row[], at: number, think = false): boolean {
  for (let i = at + 1; i < rows.length; i++) {
    const r = rows[i]
    if ((r.kind === "user" && !isMine(r)) || r.kind === "tool" || (think && r.kind === "reply")) return true
  }
  return false
}

const NOTICE_LOOKBACK = 6
const VOICE_NOTE = "[Voice mode: "
const VOICE_TAGS = ["[voice mode-on]\n", "[voice mode-off]\n"]
const withoutVoiceNote = (text: string) => {
  for (const tag of VOICE_TAGS) if (text.startsWith(tag)) return text.slice(tag.length)
  if (!text.startsWith(VOICE_NOTE)) return text
  const end = text.indexOf("]\n")
  return end >= 0 ? text.slice(end + 2) : text
}
const HELPER_NOTE = /^\[Automated event from mtty-delegate[^\n]*\n\[mtty-delegate (\S+) (\S+) '(.*?)'] (finished|waiting)(?:: (\w+))?(?: after (\S+(?: \S+)?))?/

/** The note of mttyd that a helper ended or waits: a quiet line, not a message of the user. Null: any other text. */
function helperNote(id: string, text: string, ts?: number): Row | null {
  const m = text.match(HELPER_NOTE)
  if (!m) return null
  const [, , agent, role, event, state, time] = m
  const who = `${agentName(agent)} subagent${role.trim() ? ` “${role}”` : ""}`
  const words = event === "waiting" ? `${who} needs permission`
    : state === "ok" ? `${who} finished${time?.trim() ? ` in ${time}` : ""}`
    : state === "stopped" ? `${who} stopped`
    : `${who} failed`
  const status = event === "waiting" ? undefined : state === "ok" ? "completed" : state === "stopped" ? "stopped" : "failed"
  return { key: id, id, kind: "notice", text: words, ts, task: true, status }
}

type Pictures = { id: string; src: string }[]
/** Puts a row before the messages that mttyd does not know yet. */
function insert(rows: Row[], r: Row) {
  let at = rows.length
  while (at > 0 && isMine(rows[at - 1])) at--
  rows.splice(at, 0, r)
}
/** Pictures with no words after them are a message of their own. */
function flush(rows: Row[], pictures: Pictures) {
  if (!pictures.length) return
  const all = pictures.splice(0), id = all[0].id, images = all.map(p => p.src)
  if (rows.some(r => r.id === id)) return
  // The one sent from this page is there already.
  const mine = rows.findIndex(r => isMine(r) && !r.text?.trim() && (r.images?.length || r.files?.length))
  if (mine >= 0) { keys.set(id, rows[mine].key); rows[mine] = { ...rows[mine], id, images } }
  else insert(rows, { key: keyOf(id), id, kind: "user", text: "", images })
}
function put(rows: Row[], i: Item, pictures: Pictures) {
  if (i.kind !== "image" && i.kind !== "user") flush(rows, pictures)
  const add = (r: Row) => insert(rows, r)
  const addNotice = (n: Row) => {
    if (rows.some(r => r.id === n.id)) return
    if (n.task && rows.slice(-NOTICE_LOOKBACK).some(r => r.kind === "notice" && r.task && r.tool === n.tool && r.text === n.text && r.event === n.event && r.status === n.status)) return
    add(n)
  }
  const drop = (id: string) => { const at = rows.findIndex(r => r.id === id); if (at >= 0) rows.splice(at, 1) }
  const at = rows.findIndex(r => r.id === i.id)
  switch (i.kind) {
    case "image": pictures.push({ id: i.id, src: i.src }); break
    case "user": {
      const note = helperNote(i.id, i.text ?? "", i.ts)
      const images = pictures.splice(0).map(p => p.src)
      // The note of a helper names its run: its end shows as the card of that run.
      if (note) { addNotice({ ...note, delegateId: i.text!.match(/\[mtty-delegate (\S+)/)?.[1] }); break }
      const mine = i.cid ? rows.findIndex(r => r.cid === i.cid) : -1
      const row: Row = { key: keyOf(i.id), id: i.id, kind: "user", text: withoutVoiceNote(i.text ?? ""), ts: i.ts, cid: i.cid, images }
      if (at >= 0) Object.assign(rows[at], row, { key: rows[at].key, images: row.images!.length ? row.images : rows[at].images })
      else if (mine >= 0) {
        keys.set(i.id, rows[mine].key)
        rows[mine] = { ...row, key: rows[mine].key, images: row.images!.length ? row.images : rows[mine].images }
      } else add(row)
      // One line of two messages: the bubble of the second goes.
      if (i.cids) for (let n = rows.length - 1; n >= 0; n--) if (isMine(rows[n]) && i.cids.includes(rows[n].cid)) rows.splice(n, 1)
      break
    }
    case "text": case "thinking": {
      const kind = i.kind === "text" ? "reply" : "thinking", liveId = i.kind === "text" ? "live" : "live-think"
      const live = rows.findIndex(r => r.id === liveId), usable = live >= 0 && !stale(rows, live, i.kind === "thinking")
      const row: Row = { key: keyOf(i.id), id: i.id, kind, text: i.text, ts: i.ts, pics: i.pics }
      if (i.id === liveId) {
        if (usable) rows[live].text = i.text
        else { if (live >= 0) rows.splice(live, 1); add({ ...row, key: `${liveId}-${++seq}` }) }
        break
      }
      if (at >= 0) Object.assign(rows[at], row, { key: rows[at].key })
      else if (usable) { keys.set(i.id, rows[live].key); Object.assign(rows[live], row, { key: rows[live].key }) }
      else add(row)
      drop(liveId)
      if (i.kind === "text") drop("live-think")
      break
    }
    case "tool": {
      const row: Partial<Row> = { id: i.id, kind: "tool", name: i.name, input: i.input, ts: i.ts, subagent: i.subagent, harness: i.harness, model: i.model, effort: i.effort, delegateId: i.delegateId }
      if (at >= 0) Object.assign(rows[at], { ...row, harness: i.harness ?? rows[at].harness, model: i.model ?? rows[at].model, effort: i.effort ?? rows[at].effort, delegateId: i.delegateId ?? rows[at].delegateId })
      else add({ key: keyOf(i.id), ...row } as Row)
      break
    }
    case "result": {
      const t = rows.find(r => r.kind === "tool" && r.id === i.tool)
      if (t) Object.assign(t, { result: i.text ?? "", end: i.running ? undefined : i.ts, error: !!i.error, live: !!i.running, images: i.images ?? [], subagent: t.subagent || i.subagent, harness: i.harness ?? t.harness, delegateId: i.delegateId ?? t.delegateId })
      break
    }
    case "notice": {
      const t = i.tool && rows.find(r => r.kind === "tool" && r.id === i.tool)
      if (t) t.live = false
      addNotice({ key: i.id, id: i.id, kind: "notice", text: i.text, ts: i.ts, status: i.status, task: i.task, tool: i.tool, event: i.event })
      break
    }
    case "error": if (at < 0) add({ key: i.id, id: i.id, kind: "error", text: i.text, ts: i.ts })
  }
}

/** No turn runs. A message that the agent got and never wrote down goes to its place, not under each new reply. Its line can still come (put). */
function settle(s: string) {
  // The row before it can be gone: a live row gets another id when it ends. Then the time says the place.
  const place = (rows: Row[], r: Row) => { const i = rows.findIndex(x => x.id === r.after); return (i >= 0 || !r.after ? i : rows.findLastIndex(x => !isMine(x) && !!x.ts && x.ts <= (r.ts ?? Infinity))) + 1 }
  const lost = (rows: Row[], r: Row) => isMine(r) && r.sent === "sent" && rows.slice(place(rows, r)).some(x => x.kind === "reply" && x.id !== "live")
  if (!data.rows[s]?.some(r => lost(data.rows[s], r))) return
  set("rows", s, produce(rows => {
    for (const r of rows.filter(r => lost(rows, r))) {
      rows.splice(rows.indexOf(r), 1)
      let at = place(rows, r)
      while (rows[at]?.after && rows[at].after === r.after) at++ // sent before it
      rows.splice(at, 0, { ...r, id: `settled-${r.cid}` })
    }
  }))
}

function mark(s: string, cid: string, sent: Row["sent"], why?: string) {
  const i = (data.rows[s] ?? []).findIndex(r => r.cid === cid && isMine(r))
  if (i >= 0) set("rows", s, i, { sent, why })
}

/** The messages that wait in mttyd. One that the phone or another PC sent shows here too, until the agent takes it. */
function queue(s: string, list: { id: string; text: string; cid?: string; failed?: string }[]) {
  set("rows", s, rows => {
    const out = (rows ?? []).filter(r => !r.other || list.some(q => q.id === r.qid)).map(r => {
      const q = r.cid && isMine(r) && list.find(q => (q.cid ?? q.id) === r.cid)
      return q ? { ...r, qid: q.id, sent: q.failed ? "failed" as const : "queued" as const, why: q.failed } : r
    })
    for (const q of list) {
      const cid = q.cid ?? q.id
      if (!out.some(r => r.cid === cid)) out.push({ key: `mine-${cid}`, id: `mine-${cid}`, kind: "user", text: q.text, cid, qid: q.id, other: true, sent: q.failed ? "failed" : "queued", why: q.failed })
    }
    return out
  })
}

// ---- what the user does

const follow = (name: string) => { send("follow", { session: name }); send("commands", { session: name }) }

/** Shows a chat, or the home (null). The address keeps it, so Back and a reload work. */
/** A page with a form that is not saved asks first: it gets what the user wanted to do. The browser's own Back does not ask. */
let guard: ((then: () => void) => void) | null = null
export const askFirst = (f: typeof guard) => { guard = f }
export function go(name: string | null, push = true) {
  if (guard && push) return guard(() => { guard = null; go(name) })
  unwake()
  to(name, push)
}
/** go() with no pick of the user: a chat that still wakes goes on. */
function to(name: string | null, push = true) {
  setReview(null)
  if (name !== current()) setLook(null)
  if (name === current() && !page()) return
  if (push) history.pushState(null, "", name ? `#${encodeURIComponent(name)}` : "#")
  batch(() => { setPage(null); setCurrent(name); if (name) set("unread", name, false) })
  if (name && !terminal()) follow(name)
  else send("follow", { session: null })
}
/** The chat that a page covers: closing the page goes back to it. */
let under: string | null = null
export function show(name: PageName, push = true) {
  if (guard && push && name !== page()) return guard(() => { guard = null; show(name) })
  unwake()
  setLook(null)
  setReview(null)
  if (name === page()) return
  if (!page()) under = current()
  if (push) history.pushState(null, "", `#/${name}`)
  batch(() => { setCurrent(null); setPage(name) })
  send("follow", { session: null })
}
export const leave = () => go(under && [...data.sessions, ...data.terminals].some(s => s.name === under) ? under : null)
const open = (name: string) => to(name)
const fromAddress = () => { try { return decodeURIComponent(location.hash.slice(1)) || null } catch { return null } }
const pageOf = (address: string | null) => PAGES.find(p => address === `/${p}`)
addEventListener("popstate", () => { const a = fromAddress(), p = pageOf(a); if (p) show(p, false); else go(a, false) })
{ const a = fromAddress(), p = pageOf(a); if (p) setPage(p); else setCurrent(a) }

document.addEventListener("visibilitychange", () => {
  send("visible", { on: !document.hidden })
  if (!document.hidden && current()) set("unread", current()!, false)
  if (!document.hidden) checkLink(true)
})

/** crypto.randomUUID needs https, and the page has http on the tailnet. */
const id = () => Array.from(crypto.getRandomValues(new Uint8Array(12)), b => b.toString(16).padStart(2, "0")).join("")

/** spoken: the chat of a message from voice mode. */
export function say(text: string, files: string[] = [], cid = id(), spoken?: string) {
  const s = spoken ?? current()
  if (!s) return
  const row: Row = { key: `mine-${cid}`, id: `mine-${cid}`, kind: "user", text, cid, files, sent: "sending", ts: Date.now(), after: (data.rows[s] ?? []).findLast(r => !isMine(r))?.id }
  const at = (data.rows[s] ?? []).findIndex(r => r.cid === cid)
  if (at >= 0) set("rows", s, at, { sent: "sending", why: undefined })
  else set("rows", s, r => [...(r ?? []), row])
  waiting.set(cid, s)
  if (!send("send", { session: s, text: notes.before(noteKey(s), text, !!spoken) + text, files, cid })) { waiting.delete(cid); return mark(s, cid, "failed", "The phone is not connected.") }
  // The same cid is never sent twice, so a lost answer ends in a Try again that is safe.
  setTimeout(() => { if (waiting.delete(cid)) mark(s, cid, "failed", "The phone did not answer.") }, 30_000)
}
/** Takes back a message that waits or did not go in. */
/** The queued messages that go back into the message box, by their id in the queue: the phone says first if the agent has them already. */
const taking = new Map<string, Row>()
export function edit(r: Row) {
  taking.set(r.qid!, r)
  if (!send("unqueue", { session: current(), id: r.qid })) taking.delete(r.qid!)
}
export function forget(r: Row) {
  const s = current()!
  if (r.qid) send("unqueue", { session: s, id: r.qid })
  set("rows", s, rows => rows.filter(x => x.key !== r.key))
}

export function start(fields: Record<string, unknown>, title = "Starting"): boolean {
  unwake()
  setStarting(title)
  if (send("new", { headless: true, ...fields })) return true
  setStarting(null)
  shell = false
  forChat = null
  setToast({ text: "The phone is not connected.", error: true })
  return false
}

/** True while a new terminal starts: its name is a terminal before the list says so. */
let shell = false
/** The chat that the new terminal stands beside, else it opens as a page. */
let forChat: string | null = null
export function newTerminal(cwd: string, chat: string | null = null) { shell = true; forChat = chat; start({ cwd, harness: "shell", headless: false }, "Terminal") }

// ---- the services of the phone

let answered: ((m: SvcAnswer) => void) | undefined
let lane: Promise<unknown> = Promise.resolve()
/** One command at a time: an answer does not say what it is for. mttyd always answers, after 20 s at most. */
export function svc(cmd: string, id?: string, lines?: number, entry?: object): Promise<SvcAnswer> {
  const ask = () => new Promise<SvcAnswer>(done => {
    const end = (m: SvcAnswer) => { clearTimeout(late); answered = undefined; done(m) }
    const late = setTimeout(() => end({ ok: false, error: "The phone did not answer." }), 25_000)
    answered = end
    if (!send("svc", { cmd, id, lines, entry })) end({ ok: false, error: "The phone is not connected." })
  })
  const mine = lane.then(ask)
  lane = mine
  return mine
}
/** Reads the list again. Gives what went wrong, or null. */
export async function listServices(): Promise<string | null> {
  const r = await svc("details")
  if (r.ok) set("services", reconcile(r.services ?? [], { key: "id" }))
  return r.ok ? null : r.error ?? "The phone did not answer."
}

let sized: ((m: { id: string; tokens: number | null }) => void) | undefined, late: ReturnType<typeof setTimeout> | undefined
const BIG = 100_000, CACHE_MS = 300_000
/** The last pick wins: a chat that still waits for its size does not open over a later one. */
function unwake() {
  if (sized) { clearTimeout(late); sized = undefined; setStarting(null) }
}
/** Wakes an earlier chat. `ask`: a big one whose cache is cold sends all of its context again, so it asks first. */
export function wake(p: Past, ask: (tokens: number) => void, sure = false) {
  unwake()
  const open = data.sessions.find(s => s.chat === p.id)
  if (open) return go(open.name)
  const run = () => start({ cwd: p.cwd, harness: p.harness, resume: p.id }, `Opening ${p.title}`)
  if (sure || Date.now() - p.modified < CACHE_MS) return run()
  setStarting(p.title)
  late = setTimeout(() => { sized = undefined; run() }, 2000)
  sized = m => {
    if (m.id !== p.id) return
    clearTimeout(late)
    sized = undefined
    if ((m.tokens ?? 0) < BIG) return run()
    setStarting(null)
    ask(m.tokens!)
  }
  send("chat-size", { harness: p.harness, id: p.id })
}

/** A new chat with the same agent, model, effort and mode, and the messages up to `row`. */
export function startHere(row: Row) {
  const s = session(), rows = data.rows[current()!] ?? [], u = data.usage[current()!]
  if (!s) return
  const part = rows.slice(0, rows.findIndex(r => r.key === row.key) + 1)
  start({ cwd: s.path, harness: s.window, text: handoff(agentName(s.window), part), model: u?.modelId ?? undefined, effort: u?.effort ?? undefined, mode: s.mode ?? undefined, bypass: s.mode === "bypassPermissions" }, "New chat from here")
}

/** The words of the message that a chat goes back to: they go into its message box when it did. */
const words = new Map<string, string>()
const [back, setBack] = createSignal<{ chat: string; text: string; files?: string[] } | null>(null)
export { back, setBack }

/** The chat goes on from before a message, `files`: its files too. An agent that cannot go back itself gets the messages before it as words. */
export function rewindChat(l: Look, files: boolean) {
  const s = session(), rows = data.rows[current()!] ?? [], at = rows.findIndex(r => r.key === l.row.key)
  if (!s || at < 0) return
  words.set(s.name, l.row.text ?? "")
  send("rewind-chat", { session: s.name, item: l.row.id, text: handoff(agentName(s.window), rows.slice(0, at)), ...(files ? { id: l.id, now: l.now } : {}) })
}

export async function upload(file: File): Promise<string | null> {
  const r = await fetch(`/upload?name=${encodeURIComponent(file.name || "file")}`, { method: "POST", body: file }).catch(() => null)
  const j = await r?.json().catch(() => null)
  if (r?.ok && j?.path) return j.path
  setToast({ text: `${file.name}: ${j?.error ?? "could not be sent"}`, error: true })
  return null
}

const asked = new Set<string>()
/** Goes up with each new link: a picture that got no answer is asked for again. */
const [waits, setWaits] = createSignal(0)
export function image(src: string): string | undefined {
  waits()
  if (!asked.has(src)) { asked.add(src); send("image", { src, session: current() }) }
  return data.images[src]
}
export const needModels = (h: string) => { if (!data.models[h]?.ready) send("models", { harness: h }) }

createRoot(() => createEffect(() => {
  const n = data.sessions.filter(s => s.prompt).length, title = session()?.title
  document.title = `${n ? `(${n}) ` : ""}${title ? `${title} · ` : ""}mtty Remote`
}))
