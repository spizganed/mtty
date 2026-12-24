import { createSignal } from "solid-js"

/** One session as mttyd lists it (docs/PROTOCOL.md, `sessions`). */
export interface Session {
  name: string
  window: string
  title: string | null
  path: string
  busy: boolean
}

export type LinkState = "checking" | "unpaired" | "connecting" | "open"

const [state, setState] = createSignal<LinkState>("checking")
const [sessions, setSessions] = createSignal<Session[]>([])
export { sessions, state }

let ws: WebSocket | undefined
let wait = 500

export function send(t: string, fields: Record<string, unknown> = {}) {
  if (ws?.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ t, ...fields }))
}

/** Opens the link, and again after each break. A browser hides why a WebSocket was refused, so `/me` says first if this PC is paired. */
export async function connect(): Promise<void> {
  const me = await fetch("/me").catch(() => null)
  if (me?.status === 401) {
    setState("unpaired")
    return
  }
  if (!me?.ok) return again()
  const s = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws`)
  ws = s
  s.onopen = () => {
    wait = 500
    setState("open")
    send("list")
  }
  s.onmessage = e => {
    const m = JSON.parse(e.data as string)
    if (m.t === "sessions") setSessions(m.list)
  }
  s.onclose = again
}

function again() {
  setState("connecting")
  setTimeout(connect, wait)
  wait = Math.min(wait * 2, 10_000)
}

/** Pairs this PC. Resolves to null, or to what went wrong. */
export async function pair(code: string): Promise<string | null> {
  const r = await fetch("/pair", { method: "POST", body: JSON.stringify({ code, name: pcName() }) }).catch(() => null)
  if (!r) return "The phone does not answer. Is it on, and on the same network?"
  if (!r.ok) return (await r.text()) || "That did not work."
  void connect()
  return null
}

/** What the phone calls this PC: "Firefox on Linux". */
function pcName() {
  const ua = navigator.userAgent
  const find = (list: [RegExp, string][], other: string) => list.find(([r]) => r.test(ua))?.[1] ?? other
  const browser = find([[/Edg\//, "Edge"], [/OPR\//, "Opera"], [/Firefox\//, "Firefox"], [/Chrome\//, "Chrome"], [/Safari\//, "Safari"]], "Browser")
  return `${browser} on ${find([[/Windows/, "Windows"], [/Android/, "Android"], [/iPhone|iPad/, "iOS"], [/Mac OS/, "Mac"], [/CrOS/, "ChromeOS"], [/Linux/, "Linux"]], "a PC")}`
}
