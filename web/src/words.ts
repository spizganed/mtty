// The words of the app for steps, approvals, agents and states: ToolWords.kt, ChatStatus.kt, ModelName.kt, Handoff.kt.
import { createEffect, createSignal, onCleanup } from "solid-js"
import type { DelegateRun, Limit, Models, Row, Session, StepFile, Usage } from "./state"
import { diff } from "./diff"
import { AGENTS, EFFORT_HUES, EFFORT_STEPS, EFFORT_TAGS, EFFORT_TEXT } from "./gen"

export type Tool = Row

const START = String.raw`(?:^|[\n;&|(]\s*|\bsudo\s+|\bxargs\s+)`
const APP_TEST = new RegExp(String.raw`${START}(?:PP_\w+=\S+\s+)*pp\s+(?:run|open|launch|tap|hold|type|key|texts|ui|shot|find|wait|scroll|fling|swipe|display|audit)\b`)
const TESTS = /\b(?:(?:npm|pnpm|yarn|bun|deno)\s+(?:run\s+)?test|pytest|(?:cargo|go|mvn|flutter|dotnet|swift)\s+test|jest|vitest|rspec|phpunit|node\s+--test|gradlew?\b[^\n;&|]*test)/i
const BUILDS = new RegExp(String.raw`\b(?:(?:npm|pnpm|yarn|bun)\s+(?:run\s+)?build|cargo\s+build|go\s+build|gradlew?\b[^\n;&|]*(?:assemble|build)|tsc)\b|${START}make\b`)
const RISKS: [RegExp, string][] = [
  [new RegExp(String.raw`${START}(?:/bin/)?(?:rm|rmdir|shred|unlink)\s|\bfind\b[^\n;|]*\s-delete\b`), "delete files"],
  [/\bgit\s+(?:reset\s+--hard|clean\b|checkout\s+--|restore\b|branch\s+-D)/, "throw away changes"],
  [/\bgit\s+push\b/, "upload your changes"],
  [/\b(?:vercel|netlify|wrangler|firebase)\b[^\n;&|]*(?:deploy|publish|--prod)|\b(?:npm|cargo)\s+publish\b/, "put something online"],
  [/\b(?:apt|apt-get|npm|pnpm|yarn|bun|pip3?|pipx|uv|cargo|gem|brew)\s+(?:-\S+\s+)*(?:install|add|i)\b/, "install something"],
  [new RegExp(String.raw`${START}(?:kill|pkill|killall)\s`), "stop a program"],
  [new RegExp(String.raw`${START}(?:curl|wget)\s`), "use the internet"],
]
const SERVICE = new RegExp(String.raw`${START}(?:mtty-svc\s+(start|stop|restart)|systemctl\s+(?:(start|stop|restart)|(enable|disable)\s+--now))\s+([\w@.-]+)`, "g")

const input = (t: Tool, k: string) => { const v = t.input?.[k]; return typeof v === "string" ? v : undefined }
export const command = (t: Tool) => input(t, "command") ?? ""
export const filePath = (t: Tool) => input(t, "file_path") ?? input(t, "notebook_path")
const base = (p?: string) => p?.replace(/\/+$/, "").split("/").pop() || undefined
const host = (u?: string) => u?.split("://").pop()?.split("/")[0]?.replace(/^www\./, "") || undefined
const SEARCHES = ["Grep", "Glob", "ToolSearch"]
const EDITS = ["Edit", "MultiEdit", "NotebookEdit", "Write"]
export const isEdit = (t: Tool) => EDITS.includes(t.name!)
export const isHelper = (t: Tool) => t.name === "Task" || t.name === "Agent" || !!t.subagent
const isTests = (t: Tool) => t.name === "Bash" && TESTS.test(command(t))
const isBuild = (t: Tool) => t.name === "Bash" && !isTests(t) && BUILDS.test(command(t))
/** A step runs until its result is there, or while the result says that it still runs. */
export const running = (t: Tool) => t.result === undefined || !!t.live

const MTTY_TOOL = /^(?:mcp__(?:mtty|phone)__|(?:mtty|phone)[_.])?(help|notify|ask_user|clipboard(?:_get|_set)?|device|battery|network|location|open|share|speak|toast|vibrate|delegate(?:_status|_result|_wait)?|app|service)$/
const mttyTool = (name: string) => name.match(MTTY_TOOL)?.[1]
const firstLine = (s?: string) => s?.split("\n").map(l => l.trim()).find(Boolean)
const firstStep = (steps?: string) => {
  if (!steps?.startsWith("[")) return firstLine(steps)
  try { const a = JSON.parse(steps); return firstLine(typeof a?.[0] === "string" ? a[0] : undefined) } catch { return firstLine(steps) }
}
function mttyWords(t: Tool, tool: string): [string, string, string] {
  const arg = (k: string) => firstLine(input(t, k))
  const share = (): [string, string, string] => ["Sharing", "Shared", base(arg("path")) ?? arg("text") ?? "a text"]
  if (tool.startsWith("delegate")) {
    const action = tool.includes("_") ? tool.slice(tool.indexOf("_") + 1) : (input(t, "action") ?? "start")
    if (action === "status") return ["Checking", "Checked", arg("id") ?? "the subagents"]
    if (action === "result") return ["Reading", "Read", arg("id") ?? "the answer"]
    if (action === "wait") return ["Waiting", "Waited", arg("id") ?? "a subagent"]
    return ["Handing over", "Handed over", arg("role") ?? arg("prompt") ?? arg("agent") ?? "a task"]
  }
  switch (tool) {
    case "help": return ["Reading", "Read", arg("topic") ? `help on ${arg("topic")}` : "the help of mtty"]
    case "notify": return ["Notifying", "Notified", arg("title") ?? arg("text") ?? "you"]
    case "ask_user": return ["Asking", "Asked", arg("question") ?? "a question"]
    case "clipboard": case "clipboard_get": case "clipboard_set":
      return tool !== "clipboard_get" && t.input?.text !== undefined ? ["Copying", "Copied", arg("text") ?? "to the clipboard"] : ["Reading", "Read", "the clipboard"]
    case "device": case "battery": case "network": case "location": return ["Reading", "Read", `the ${tool === "device" ? arg("what") ?? "phone" : tool}`]
    case "open": return arg("url") ? ["Opening", "Opened", host(arg("url")) ?? "a link"] : share()
    case "share": return share()
    case "speak": return ["Speaking", "Said", arg("text") ?? "a text"]
    case "toast": return ["Showing", "Showed", arg("text") ?? "a message"]
    case "vibrate": return ["Vibrating", "Vibrated", "the phone"]
    case "app": return ["Testing", "Tested", firstStep(input(t, "steps")) ?? "an app"]
    default: return ["Checking", "Checked", [arg("id") ?? "the servers", arg("action") === "logs" ? "logs" : ""].filter(Boolean).join(" ")]
  }
}

function service(t: Tool): [string, string] | null {
  if (mttyTool(t.name ?? "") === "service") {
    const action = input(t, "action"), id = input(t, "id")
    return (action === "start" || action === "stop" || action === "restart") && id ? [action, id] : null
  }
  if (t.name !== "Bash") return null
  const g = [...command(t).matchAll(SERVICE)].pop()
  if (!g) return null
  const action = g[1] ?? g[2] ?? (g[3] === "enable" ? "start" : "stop")
  return [action, g[4].replace(/\.service$/, "")]
}

export const isService = (t: Tool) => !!service(t)
const mcp = (name: string) => name.replace(/^mcp__/, "").split("__")[0].replaceAll("_", " ")

/** The head of a step: its kind, what it worked on, and more about that in quiet ink. code: the subject is a command or a pattern. */
export type Head = { tag: string; subject: string; more?: string; code?: boolean }
const names = (t: Tool) => (filePath(t) ?? "").split(", ").map(base).filter(Boolean) as string[]
const summary = (t: Tool) => String(input(t, "description") ?? input(t, "command") ?? input(t, "pattern") ?? input(t, "query") ?? input(t, "url") ?? Object.values(t.input ?? {}).find(v => typeof v === "string") ?? "").split("\n")[0]
const WAIT = /^(?:cd\s+\S+\s*(?:;|&&)\s*)?(?:timeout\s+\S+\s+)?(?:sleep\s+[^\s;&|]+\s*$|wait(?=[\s;&|]|$)|until\b[\s\S]*\bsleep\b)/

export function stepHead(t: Tool, plain: boolean): Head {
  const now = running(t), s = service(t)
  if (s) {
    const tunnel = s[1] === "tailscale", name = tunnel ? "the tunnel" : s[1]
    const [a, b] = s[0] === "restart" ? ["Restarting", "Restarted"] : s[0] === "start" ? (tunnel ? ["Turning on", "Turned on"] : ["Starting", "Started"]) : tunnel ? ["Turning off", "Turned off"] : ["Stopping", "Stopped"]
    return now ? { tag: a, subject: name } : t.error ? { tag: "Failed", subject: `${s[0]} ${name}` } : { tag: b, subject: name }
  }
  const name = t.name ?? "Step", tool = name.split("__").pop()!
  const head = (a: string, b: string, subject: string, more = "", code = false): Head => ({ tag: !plain ? tool : now ? a : t.error ? "Failed" : b, subject, more, code })
  const file = (a: string, b: string) => {
    const list = names(t)
    return head(a, b, list.join(", ") || "a file", list.length === 1 ? filePath(t)!.replace(/\/+$/, "").split("/").slice(0, -1).slice(-2).join("/") : "")
  }
  const mt = mttyTool(name)
  if (mt) { const [a, b, subject] = mttyWords(t, mt); return head(a, b, subject) }
  switch (name) {
    case "Read": return file("Reading", "Read")
    case "Edit": case "MultiEdit": case "NotebookEdit": return file("Editing", "Edited")
    case "Write": return file("Writing", "Wrote")
    case "Grep": case "Glob": return head("Searching", "Searched", input(t, "pattern") ?? "", base(input(t, "path")), true)
    case "ToolSearch": case "WebSearch": return head("Searching", "Searched", summary(t))
    case "WebFetch": return head("Reading", "Read", host(input(t, "url")) ?? "a web page", input(t, "url")?.replace(/^\w+:\/\/[^/]*\/?/, ""))
    case "Skill": return head("Using", "Used", input(t, "skill") ?? "a skill")
    case "Bash": {
      const run = command(t).replace(/^\s*cd\s+("[^"]+"|'[^']+'|[^\s;&]+)\s*(?:;|&&)\s*/, ""), lines = run.split("\n").filter(l => l.trim() && !l.trim().startsWith("#"))
      const about = lines.length === 1 ? undefined : input(t, "description")?.split("\n")[0]
      const [a, b] = APP_TEST.test(run) ? ["Testing", "Tested"] : WAIT.test(run) ? ["Waiting", "Waited"] : ["Running", "Ran"]
      return head(a, b, about || lines[0]?.trim() || "a command", "", !about && !!lines.length)
    }
    default:
      if (!plain) return head("", "", summary(t))
      return name.startsWith("mcp__") ? head("Using", "Used", mcp(name), [tool.replaceAll("_", " "), summary(t)].filter(Boolean).join(" · ")) : head("Using", "Used", name, summary(t))
  }
}

/** A fact at the end of a step or in the line of a run. kind: + and - are changed lines, ! is a failure. */
export type Fact = { text: string; kind?: "+" | "-" | "!" }
export type Line = [kind: string, text: string]

const CUT = "\n…\n", EXIT = /^(?:Exit code:?|Process exited with code|Exited \(status) (\d+)/m
const times = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`
/** The two texts of an edit, as DiffText.editTexts gives them. */
export function editTexts(t: Tool): [string, string] {
  const edits = t.input?.edits
  const list = (Array.isArray(edits) ? edits : [t.input]) as Record<string, unknown>[]
  const all = (k: string) => list.map(e => e?.[k]).filter(v => typeof v === "string").join("\n")
  return [all("old_string"), all("new_string") || (input(t, "content") ?? "")]
}
/** A closed step asks for this several times in one render, and a run once more: one diff for the same two texts. */
const diffs = new WeakMap<Tool, { a: string; b: string; lines: Line[] }>()
export const changed = (t: Tool): Line[] => {
  const lines = (s: string) => (s ? s.replace(/\n$/, "").split("\n") : []), [a, b] = editTexts(t), old = diffs.get(t)
  if (old?.a === a && old.b === b) return old.lines
  const next = { a, b, lines: diff(lines(a), lines(b)).filter(([k]) => k !== " ") }
  diffs.set(t, next)
  return next.lines
}
export function lineFacts(edits: Tool[], files: StepFile[] = []): Fact[] {
  const sum = (k: "added" | "removed") => files.reduce((n, f) => n + f[k], 0)
  const all = edits.flatMap(changed), plus = all.filter(([k]) => k === "+").length, added = plus + sum("added"), removed = all.length - plus + sum("removed"), cut = edits.some(t => editTexts(t).some(s => s.endsWith("\n…")))
  return [...(added ? [{ text: `+${added}${cut ? " or more" : ""}`, kind: "+" as const }] : []), ...(removed ? [{ text: `−${removed}`, kind: "-" as const }] : [])]
}

// ---- run times (TaskClock.kt)

/** A step that runs this long shows its time. */
export const LONG_TOOL_MS = 10_000
const two = (n: number) => String(n).padStart(2, "0")
/** "42 s", "12:05", "1 h 05 min". */
export function taskElapsed(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000))
  return s < 60 ? `${s} s` : s < 3600 ? `${Math.floor(s / 60)}:${two(s % 60)}` : `${Math.floor(s / 3600)} h ${two(Math.floor((s % 3600) / 60))} min`
}
/** The total of a subagent: "18 s", "2 min 5 s". */
export const runTime = (s: number) => (s >= 60 ? `${Math.floor(s / 60)} min ${s % 60} s` : `${s} s`)

/** How long the steps worked. Steps side by side count once. Under a second says nothing. */
export function workTime(tools: Pick<Tool, "ts" | "end">[]): Fact[] {
  let at = 0, sum = 0
  for (const t of tools.filter(t => t.ts && t.end).sort((a, b) => a.ts! - b.ts!)) {
    sum += Math.max(0, t.end! - Math.max(t.ts!, at))
    at = Math.max(at, t.end!)
  }
  return sum < 1000 ? [] : [{ text: taskElapsed(sum) }]
}

const LEADING_CD = /^\s*cd\s+("[^"]+"|'[^']+'|[^\s;&]+)\s*(?:;|&&)\s*/
const SLEEP = /(?:^|[;&|(\n]\s*)sleep\s+(\d+(?:\.\d+)?)\s*([smhd]?)(?=\s|[;&|)]|$)/
const TIMEOUT = /(?:^|[;&|(\n]\s*)timeout\s+(?:-[a-zA-Z]+\s+)*(\d+(?:\.\d+)?)\s*([smhd]?)(?=\s|[;&|)]|$)/
/** How long a command that starts with a wait takes, in ms. */
export function sleepMs(run: string): number | undefined {
  const c = run.replace(LEADING_CD, "").trim()
  if (!/^(?:(?:sleep|timeout)\b|python[0-9.]*\s+-c\b)|^time\.sleep/.test(c)) return
  const m = c.match(SLEEP) ?? c.match(TIMEOUT)
  if (m) {
    const ms = Number(m[1]) * { "": 1e3, s: 1e3, m: 6e4, h: 36e5, d: 864e5 }[m[2] as "" | "s" | "m" | "h" | "d"]
    // "sleep 5; make": a short pause before the work, not a wait.
    return ms > 0 && !(ms < LONG_TOOL_MS && /^sleep\s+\S+?\s*(?:;|&&|\|\||\n)\s*\S/.test(c)) ? ms : undefined
  }
  const py = c.match(/time\.sleep\(\s*(\d+(?:\.\d+)?)\s*\)/)
  return py ? Number(py[1]) * 1000 || undefined : undefined
}
export const isMonitor = (t: Tool) => t.name === "Monitor" || t.name === "ScheduleWakeup" || (t.name === "Bash" && sleepMs(command(t)) !== undefined)

/** One field of a cron line, or null when it does not read. */
function cronField(s: string, lo: number, hi: number): Set<number> | null {
  const out = new Set<number>()
  for (const part of s.split(",")) {
    const [range, by] = part.split("/"), step = by === undefined ? 1 : Number(by)
    const [from, to] = range === "*" ? [lo, hi] : range.includes("-") ? range.split("-").map(Number) : [Number(range), by === undefined ? Number(range) : hi]
    if (!range || !(step >= 1) || !(from >= lo && to <= hi && from <= to)) return null
    for (let n = from; n <= to; n += step) out.add(n)
  }
  return out
}
/** The next time after `from` that a 5-field cron line fires, within a year. When both day fields are set, either one matches. */
export function cronNext(expr: string, from: number): number | undefined {
  const f = expr.trim().split(/\s+/)
  if (f.length !== 5) return
  const [min, hour, dom, month, dow] = ([[0, 59], [0, 23], [1, 31], [1, 12], [0, 7]] as const).map(([lo, hi], i) => cronField(f[i], lo, hi))
  if (!min || !hour || !dom || !month || !dow) return
  if (dow.has(7)) dow.add(0)
  const t = new Date(from)
  t.setSeconds(0, 0)
  t.setMinutes(t.getMinutes() + 1)
  while (t.getTime() < from + 366 * 864e5) {
    const day = f[2] === "*" ? dow.has(t.getDay()) || f[4] === "*" : f[4] === "*" ? dom.has(t.getDate()) : dom.has(t.getDate()) || dow.has(t.getDay())
    if (!month.has(t.getMonth() + 1)) { t.setMonth(t.getMonth() + 1, 1); t.setHours(0, 0) }
    else if (!day) { t.setDate(t.getDate() + 1); t.setHours(0, 0) }
    else if (!hour.has(t.getHours())) t.setHours(t.getHours() + 1, 0)
    else if (!min.has(t.getMinutes())) t.setMinutes(t.getMinutes() + 1)
    else return t.getTime()
  }
}

/** When a task ends by its arguments, in ms. */
export function taskExpiry(t: Tool, now: number): number | undefined {
  const num = (k: string) => { const n = Number(t.input?.[k]); return n > 0 ? n : undefined }
  const after = (ms?: number) => (t.ts && ms ? t.ts + ms : undefined)
  switch (t.name) {
    case "Monitor": return after(num("timeout_ms"))
    case "ScheduleWakeup": return after((num("delaySeconds") ?? num("delay_seconds") ?? 0) * 1000)
    case "Bash": return after(sleepMs(command(t)) ?? num("timeout"))
    case "CronCreate": { const c = input(t, "cron"); return num("next") ?? (c ? cronNext(c, now) : undefined) }
  }
}

const shortTime = (s: number) => (s < 60 ? `${s}s` : s < 3600 ? (s % 60 ? `${Math.floor(s / 60)}m${s % 60}s` : `${s / 60}m`) : s % 3600 ? `${Math.floor(s / 3600)}h${Math.floor((s % 3600) / 60)}m` : `${s / 3600}h`)
function compactPair(elapsed: number, total: number): string {
  const e = Math.max(0, Math.floor(elapsed / 1000)), t = Math.max(0, Math.floor(total / 1000))
  return e < 60 && t < 60 ? `${e}/${t}s` : `${shortTime(e)}/${shortTime(t)}`
}
const hm = (d: Date) => `${two(d.getHours())}:${two(d.getMinutes())}`
const weekday = (d: Date) => d.toLocaleDateString("en", { weekday: "short" })
/** The time of a running task: elapsed, or "20/30s" when its end is known. A scheduled job that repeats shows its next run. */
export function taskClock(t: Tool, now: number): string | null {
  const end = taskExpiry(t, now)
  if (t.name === "CronCreate") {
    if (!end) return null
    const repeats = String(t.input?.recurring) === "true" || (String(t.input?.recurring) !== "false" && !!input(t, "cron")?.trim())
    if (t.ts && !repeats && end > t.ts) return compactPair(now - t.ts, end - t.ts)
    const min = Math.floor((end - now + 59_999) / 60_000), at = new Date(end)
    return min <= 1 ? "in 1 min" : min < 60 ? `in ${min} min` : at.toDateString() === new Date(now).toDateString() ? `at ${hm(at)}` : `${weekday(at)} ${hm(at)}`
  }
  if (!t.ts) return null
  // Past its stated end it does something else ("sleep 60; make"): only the time so far is true then.
  return end && end > t.ts && now <= end ? compactPair(now - t.ts, end - t.ts) : taskElapsed(now - t.ts)
}
/** "ends 14:05:09" within an hour, "ends 17:00" today, else "Mon 09:00". */
export function expiryWords(end: number, now: number): string {
  const at = new Date(end)
  return at.toDateString() !== new Date(now).toDateString() ? `${weekday(at)} ${hm(at)}` : end - now < 36e5 ? `ends ${hm(at)}:${two(at.getSeconds())}` : `ends ${hm(at)}`
}

/** One clock for the page: it ticks only while something asks for it and the page is on screen. */
const [time, setTime] = createSignal(Date.now())
let users = 0, ticking: ReturnType<typeof setInterval> | undefined, watched = false
function beat() {
  clearInterval(ticking)
  ticking = undefined
  if (!users || document.hidden) return
  setTime(Date.now())
  ticking = setInterval(() => setTime(Date.now()), 1000)
}
export function holdClock(): () => void {
  if (!watched) { watched = true; document.addEventListener("visibilitychange", beat) }
  if (!users++) beat()
  return () => { if (!--users) beat() }
}
/** The time now, which changes each second while `on`. */
export function useNow(on: () => boolean = () => true): () => number {
  createEffect(() => { if (on()) onCleanup(holdClock()) })
  return () => (on() ? time() : Date.now())
}

// ---- subagents and background tasks (Subagent.kt, UiToolCards.kt)

const DELEGATE_TASK = /^mtty-delegate\s+\S+\s+(?:--\w+(?:\s+(?!["'])\S+)?\s+)*["'](.+?)["']?$/
/** The name of a subagent: its role or description, else the task of the hand-over. */
export function subagentTitle(t: Tool): string {
  const named = ["role", "label", "title", "description", "prompt", "task"].map(k => input(t, k)?.split("\n")[0].trim()).find(Boolean)
  const line = summary(t).trim(), text = named ?? line.match(DELEGATE_TASK)?.[1].trim() ?? line
  return text.startsWith("/") ? base(text) ?? "Subagent" : text || "Subagent"
}

/**
 * The run of each hand-over, by the id of its call. A call learns the id of its run only when the run ends: until then it takes
 * the oldest run of the same agent that no other call has and that started after it.
 */
export function pairDelegates(rows: Row[], delegates: DelegateRun[]): Map<string, DelegateRun> {
  const out = new Map<string, DelegateRun>(), calls = rows.filter(r => r.kind === "tool" && isHelper(r))
  const seen = new Set(calls.flatMap(t => (t.delegateId ? [t.delegateId] : [])))
  for (const t of calls) {
    let d = t.delegateId ? delegates.find(d => d.id === t.delegateId) : undefined
    if (!t.delegateId && (t.name === "Bash" || t.name?.endsWith("delegate"))) {
      d = delegates.filter(d => !seen.has(d.id) && d.harness === t.harness && (!t.ts || d.startedAt >= t.ts - 10_000)).sort((a, b) => a.startedAt - b.startedAt)[0]
      if (d) seen.add(d.id)
    }
    if (d) out.set(t.id, d)
  }
  return out
}

/** The row of a run with no call. One object for each run: a new one each time would make its card, and the text in it, again. */
const madeRows = new Map<string, Row>()
function rowOf(d: DelegateRun): Row {
  let t = madeRows.get(d.id)
  if (!t) madeRows.set(d.id, t = { key: d.id, id: d.id, kind: "tool", name: "Task", input: { description: d.role || agentName(d.harness) }, subagent: true, harness: d.harness, delegateId: d.id, ts: d.startedAt })
  return t
}
export const STOPPED_BY_USER = "Stopped by user"
/** `took`: the run time in ms, once it ended and when it is known. */
export type Sub = { t: Row; d?: DelegateRun; working: boolean; failed: boolean; stopped: boolean; waiting: boolean; took?: number }
/** All subagents of a chat, in the order of its rows. A run with no call (started elsewhere) comes last. */
export function subagents(rows: Row[], delegates: DelegateRun[], s?: Pick<Session, "waitingHelpers" | "runningHelpers">): Sub[] {
  const notices = rows.filter(r => r.kind === "notice")
  const ended = new Set(notices.map(n => n.tool)), killed = new Set(notices.filter(n => n.status === "killed" || n.status === "stopped").map(n => n.tool))
  const paired = pairDelegates(rows, delegates)
  const ofRun = (t: Row, d: DelegateRun): Sub => {
    const stopped = d.error === STOPPED_BY_USER
    return { t, d, working: !d.done, failed: d.done && !!d.error && !stopped, stopped, waiting: false, took: d.endedAt ? d.endedAt - d.startedAt : undefined }
  }
  const out = rows.filter(r => r.kind === "tool" && isHelper(r)).map((t): Sub => {
    const d = paired.get(t.id)
    if (d) return ofRun(t, d)
    const waiting = !!s?.waitingHelpers?.includes(t.id)
    const working = waiting || !!s?.runningHelpers?.includes(t.id) || t.result === undefined || (!!t.live && !ended.has(t.id))
    const stopped = !working && killed.has(t.id)
    // The answer to the call of a background subagent only says that it started.
    return { t, working, failed: !working && !!t.error && !stopped, stopped, waiting, took: !t.live && !working && t.ts && t.end ? t.end - t.ts : undefined }
  })
  const used = new Set([...[...paired.values()].map(d => d.id), ...out.map(x => x.t.delegateId)])
  for (const d of delegates) if (!used.has(d.id)) out.push(ofRun(rowOf(d), d))
  return out
}
/** "Sonnet 5.5 · medium", only what is known. */
export const modelLine = (model?: string | null, effort?: string | null) => [model && modelName(model), effort !== "default" && effort].filter(Boolean).join(" · ")
/** The grey line of a subagent card: model, effort and the total time. While it runs, its clock follows. */
export const subagentLine = (x: Sub) => (x.waiting ? "Waiting for a job" : [modelLine(x.d?.model ?? x.t.model, x.d?.effort ?? x.t.effort), !x.working && x.took && x.took >= 1000 ? runTime(Math.floor(x.took / 1000)) : ""].filter(Boolean).join(" · "))

/** Tools that wait for the user: their card says it, they are no task that runs. */
const asksUser = (t: Tool) => t.name === "AskUserQuestion" || !!t.name?.startsWith("mcp__mtty__ask_")
export const OWNER = "_subagent"
/** What runs for long beside the turn: background shells, monitors, scheduled jobs, and a step that runs over 10 s. */
export function backgroundTasks(rows: Row[], s: Session, now: number): Row[] {
  const ids = new Set([...(s.shellTools ?? []), ...(s.cronTools ?? [])])
  const said = (r: Row) => r.kind === "reply" && !!r.text?.trim()
  const lastTurn = rows.findLastIndex(r => r.kind === "user" || said(r))
  // A message that still waits does not end a call that runs.
  const lastCall = rows.findLastIndex(r => (r.kind === "user" && !r.id.startsWith("mine-")) || said(r))
  const out = rows.filter((t, i) => {
    if (t.kind !== "tool") return false
    const fg = s.busy && !s.prompt && !t.subagent && !asksUser(t) && running(t) && String(t.input?.run_in_background) !== "true"
    return ids.has(t.id) || (fg && isMonitor(t)) || (fg && i > lastCall && !!t.ts && now - t.ts >= LONG_TOOL_MS)
      || (t.name === "ScheduleWakeup" && i > lastTurn && (taskExpiry(t, now) ?? 0) > now)
  })
  const seen = new Set(out.map(t => t.id))
  for (const sh of s.subagentShells ?? []) {
    const id = sh.tool || sh.task
    if (!id || seen.has(id)) continue
    seen.add(id)
    const parent = rows.find(r => r.kind === "tool" && r.id === sh.parentTool)
    const owner = sh.parent?.trim() || (parent ? subagentTitle(parent) : "Subagent")
    out.push({ key: id, id, kind: "tool", name: "Bash", input: { ...(sh.desc ? { description: sh.desc } : {}), run_in_background: true, [OWNER]: owner }, ts: sh.startedAt })
  }
  return out
}
const firstOf = (s?: string) => s?.split("\n")[0].trim() || undefined
/** The name of a background task in one line. */
export function taskTitle(t: Tool): string {
  switch (t.name) {
    case "Monitor": return firstOf(input(t, "description")) ?? "Monitor"
    case "ScheduleWakeup": return firstOf(input(t, "reason")) ?? "Monitor"
    case "CronCreate": return (t.result?.match(/job \w+ \(([^)]*)\)/)?.[1] ?? input(t, "cron")) || "Scheduled job"
    case "Bash": return firstOf(input(t, "description") ?? command(t).replace(LEADING_CD, "")) ?? "Bash"
    default: return upper((t.name?.split("__").pop() ?? "Tool").replaceAll("_", " "))
  }
}
/** A shell command split into the folder of a leading `cd DIR &&` and the rest. */
export function shellParts(run: string): [string | undefined, string] {
  const m = run.match(LEADING_CD)
  return m ? [m[1].replace(/^["']|["']$/g, ""), run.slice(m[0].length).trim()] : [undefined, run.trim()]
}

/** The folder of a chat in its bar (folderName in MainActivity.kt). */
export const folderName = (p?: string) => (!p ? "" : p === "/root" ? "~" : base(p) ?? "/")

/** What a search found, when its answer says it. */
function hits(t: Tool): string | undefined {
  if (!["Grep", "Glob"].includes(t.name!) || t.error) return
  const text = t.result?.trim() ?? "", found = text.match(/^Found (\d+) ([^\n]*)/)
  if (/^No \w+ found/.test(text)) return "no hits"
  if (found) return found[2].startsWith("file") ? times(+found[1], "file", "files") : times(+found[1], "hit", "hits")
  if (text.includes(CUT)) return
  const n = text.split("\n").filter(l => (t.name === "Glob" ? /^[^([`\s]/ : /^(?:[^:\n]+:)?\d+:/).test(l)).length
  return n ? (t.name === "Glob" ? times(n, "file", "files") : times(n, "hit", "hits")) : undefined
}

function errorLine(t: Tool): string | undefined {
  const lines = (t.result ?? "").replace(/<\/?tool_use_error>/g, "").split("\n").map(l => l.trim()).filter(l => l && !EXIT.test(l)), last = lines.at(-1)
  if (t.name !== "Bash") return lines[0]
  return last === STOPPED_RESULT ? last : lines.find(l => /error|fail|fatal|exception|cannot|can't|not found|denied|no such/i.test(l) && !/\b0 (?:errors?|fail)/i.test(l)) ?? last
}

/** What a closed step shows besides its head: the facts at its end, and at most two lines under it. files: what a command changed. */
export function stepNews(t: Tool, files: StepFile[] = []): { facts: Fact[]; peek: Line[] } {
  const edit = isEdit(t) && !t.error
  const exit = t.name === "Bash" || t.error ? [...(t.result ?? "").matchAll(new RegExp(EXIT.source, "mg"))].at(-1)?.[1] : undefined
  const found = hits(t)
  const facts: Fact[] = [...(exit && exit !== "0" ? [{ text: `exit ${exit}`, ...(t.error ? {} : { kind: "-" as const }) }] : []), ...(edit ? lineFacts([t]) : lineFacts([], files)), ...(found ? [{ text: found }] : []), ...(t.name === "Read" || isEdit(t) || running(t) ? [] : workTime([t]))]
  let peek: Line[] = []
  if (t.error) { const l = errorLine(t); if (l) peek = [["!", l]] }
  else if (edit) {
    const lines = changed(t).filter(([, l]) => l.trim()), pair = [lines.find(([k]) => k === "-"), lines.find(([k]) => k === "+")].filter(l => !!l)
    const shown = pair.length === 2 ? pair : lines.slice(0, 2), indent = Math.min(...shown.map(([, l]) => l.search(/\S/)))
    peek = shown.map(([k, l]) => [k, l.slice(indent)])
  } else if (t.name === "Bash" && t.result && !t.result.includes("Output is being written to: ")) peek = t.result.slice(-2400).split("\n").filter(l => l.trim() && !/^\(.*no output\)$/i.test(l.trim())).slice(-2).map(l => [" ", l.trimEnd()])
  return { facts, peek: peek.map(([k, l]) => [k, l.slice(0, 300)]) }
}

const upper = (s: string) => s.charAt(0).toUpperCase() + s.slice(1)

export const runTitle = (tools: Tool[]) => [times(tools.length, "step", "steps"), ...workTime(tools).map(f => f.text)].join(" · ")

/** The tests that passed, as the runner says it: its line "Tests", the sum of the parts of Cargo, else its last count. */
function passed(t: Tool): number | undefined {
  if (t.result?.includes(CUT)) return
  const found = (t.result ?? "").split("\n").flatMap(l => { const m = l.match(/\b(\d+) (?:tests? )?pass(?:ed|ing)\b/); return m ? [[l.trim(), +m[1]] as const] : [] })
  const parts = found.filter(([l]) => l.startsWith("test result:"))
  return parts.length ? parts.reduce((n, [, c]) => n + c, 0) : (found.findLast(([l]) => l.startsWith("Tests")) ?? found.at(-1))?.[1]
}

/** What the finished steps of a run did: "3 read · Timer.kt +12 −3 · 42 tests passed". */
export function runFacts(tools: Tool[], steps: Record<string, StepFile[]> = {}): Fact[] {
  const done = tools.filter(t => !running(t)), good = done.filter(t => !t.error), out: Fact[] = []
  const shell = good.filter(t => t.name === "Bash"), rest = good.filter(t => t.name !== "Bash")
  const say = (n: number, one: string, many: string) => n && out.push({ text: times(n, one, many) })
  if (good.length < done.length) out.push({ text: `${done.length - good.length} failed`, kind: "!" })
  const reads = rest.filter(t => t.name === "Read"), read = [...new Set(reads.flatMap(names))]
  if (read.length === 1 || (read.length && reads.length === good.length)) out.push({ text: `read ${read.join(", ")}` })
  else say(read.length, "read", "read")
  // A command can change a file that an edit changed too: the path of the edit ends in the one of the command.
  const edits = rest.filter(isEdit), made = done.flatMap(t => steps[t.id] ?? []), paths = [...new Set(edits.map(t => filePath(t) ?? t.id))]
  const more = [...new Set(made.map(f => f.path))].filter(f => !paths.some(e => e === f || e.endsWith("/" + f))), files = paths.length + more.length
  if (files) out.push({ text: (files === 1 && (edits.length ? names(edits[0]).join(", ") : base(more[0]))) || times(files, "file", "files") }, ...lineFacts(edits, made))
  const tests = shell.filter(isTests), builds = shell.filter(isBuild).length, n = tests.length ? passed(tests.at(-1)!) : undefined
  if (tests.length) out.push({ text: n === undefined ? "ran the tests" : times(n, "test passed", "tests passed") })
  if (builds) out.push({ text: "ran the build" })
  say(shell.length - tests.length - builds, "command", "commands")
  const searches = rest.filter(t => SEARCHES.includes(t.name!)).length, web = rest.filter(t => t.name === "WebSearch" || t.name === "WebFetch").length
  say(searches, "search", "searches")
  if (web) out.push({ text: "looked on the web" })
  say(rest.length - reads.length - edits.length - searches - web, "other step", "other steps")
  return out
}

/** What an approval asks for: "Claude Code wants to delete files". */
export function askPhrase(who: string, tool: string, detail: string) {
  const last = detail.trim().split("\n").pop() ?? "", file = base(last.trim()) ?? "a file"
  const what =
    tool === "Bash" ? RISKS.filter(([r]) => r.test(detail)).map(([, w]) => w).slice(0, 2).join(" and ") || "run a command"
    : tool === "Write" ? `write ${file}` : EDITS.includes(tool) ? `change ${file}` : tool === "Read" ? `read ${file}`
    : tool === "WebFetch" ? `open ${host(last) ?? "a web page"}` : tool === "WebSearch" ? "search the web"
    : `use ${tool.startsWith("mcp__") ? mcp(tool) : tool}`
  return `${who} wants to ${what}`
}
export const askLabel = (o: string) => (o === "Yes" ? "Allow once" : o.startsWith("Yes, ") ? upper(o.slice(5)) : o)

export const agentName = (h: string) => (h.startsWith("claude_") ? `Claude Code · ${h.slice(7)}` : AGENTS[h] ?? h)

export function modelName(id: string): string {
  const bare = id.replace(/^claude-subscription[\w-]*:/, "claude-").replace(/^openrouter:/, "").replace(/^[\w.-]+\//, "").replace(/\[.*]$/, "").replace(/^(claude|gemini)\s+(?=\S)/i, "")
  const tier = bare.match(/^gemini-(\d+(?:\.\d+)?)-([a-z]+)-tiered(?:-[a-z]+)?$/i)
  if (tier) return `${upper(tier[2])} ${tier[1]}`
  if (/^gemini-/i.test(bare)) return bare.replace(/^gemini-/i, "").split("-").map(upper).join(" ")
  if (!/^claude-|^(opus|sonnet|haiku|fable)\b/i.test(bare)) return bare
  return upper(bare.replace(/^claude-/i, "").replace(/-(\d+)-(\d+)(?:-\d{8})?(?:-(low|medium|high|xhigh))?$/, (_, a, b, e) => ` ${a}.${b}${e ? ` ${upper(e)}` : ""}`))
}

/** The effort levels that the agent offers for a model, in its order (effortsFor in NewSessionRules.kt). With no model: those of its settings. */
export function effortsFor(models: Models | undefined, id: string | null | undefined): string[] {
  if (!id) return models?.efforts ?? []
  const bare = id.replace(/\[1m]$/i, "").replace(/-\d{8}$/, ""), list = models?.list ?? []
  return (list.find(m => m.id === id) ?? list.find(m => m.id === bare || m.id.endsWith(`/${id}`) || id.startsWith(`claude-${m.id}-`)))?.efforts ?? []
}

/** The short tag of a level (effortTag in UiKit.kt). Undefined: no level, or the agent's own default. */
export function effortTag(level: string | null | undefined): string | undefined {
  const l = level?.trim().toLowerCase()
  return l && l !== "default" ? EFFORT_TAGS[l] ?? l : undefined
}
export const effortText = (level: string) => EFFORT_TEXT[level.trim().toLowerCase()] ?? upper(level.trim())
/** How many parts of the ring are full, and how many it has (effortParts in UiKit.kt). Null: the level has no place. */
export function effortParts(level: string, levels: string[]): [number, number] | null {
  const tag = effortTag(level)
  if (!tag) return null
  const off = (l: string) => ["off", "none", "default"].includes(l.trim().toLowerCase())
  const list = levels.filter(l => !off(l)), all = list.length ? list : ["low", "medium", "high", "xhigh", "max"]
  if (off(level)) return [0, all.length]
  let at = all.findIndex(l => l.toLowerCase() === level.trim().toLowerCase())
  if (at < 0) at = all.findIndex(l => effortTag(l) === tag)
  if (at >= 0) return [at + 1, all.length]
  const rank = EFFORT_STEPS.indexOf(tag)
  return rank < 0 ? null : [Math.max(1, all.filter(l => { const i = EFFORT_STEPS.indexOf(effortTag(l) ?? ""); return i >= 0 && i <= rank }).length), all.length]
}
/** The colour of the part `index` of `count` of the effort ring, from cool to hot (`effortColor` in UiKit.kt). */
export function effortColor(index: number, count: number): string {
  const at = count < 2 ? 0 : (index * (EFFORT_HUES - 1)) / (count - 1)
  const low = Math.floor(at)
  return `color-mix(in srgb, var(--effort${Math.min(low + 1, EFFORT_HUES - 1)}) ${Math.round((at - low) * 100)}%, var(--effort${low}))`
}

export type Status = "needs" | "working" | "failed" | "done" | "limit" | "idle"
export function chatStatus(s: Session, unread: boolean): Status {
  if (s.prompt || s.login || ((s.paused ?? 0) > 0 && !s.busy)) return "needs"
  if (s.busy || (s.helpers ?? 0) > 0) return "working"
  if (s.limit) return "limit"
  return unread ? (s.failed ? "failed" : "done") : "idle"
}
export const OUTSIDE = "Running outside mtty"
export function statusWords(s: Session, status: Status): string {
  switch (status) {
    case "needs": return s.prompt ? "Needs you" : s.login ? "Sign in" : "Paused"
    case "working": return s.busy ? "Working" : s.helpers === 1 ? "1 subagent" : `${s.helpers} subagents`
    case "failed": return "Failed"
    case "done": return "Done"
    case "limit": return "At the limit"
    default: return ""
  }
}

/** The word of an open chat in the list, with the status that colors it (listWords in ChatStatus.kt). */
export function listWords(s: Session, status: Status): [string, Status] {
  const words = statusWords(s, status)
  return words ? [words, status] : s.failed ? ["Failed", "failed"] : s.replyAt ? ["Done", "done"] : ["Ready", "idle"]
}

/** The first message of a chat that goes on from another one: its newest messages, up to 24,000 characters. */
export function handoff(from: string, rows: Row[]): string {
  const budget = 24_000, each = budget / 4, cut = (t: string) => (t.length <= each ? t : `${t.slice(0, each)} […]`)
  const lines = rows.filter(r => (r.kind === "user" || r.kind === "reply") && r.text?.trim()).map(r => `${r.kind === "user" ? "User" : from}: ${cut(r.text!.trim())}`)
  const kept: string[] = []
  let size = 0
  for (const l of lines.toReversed()) {
    if (size + l.length > budget && kept.length) break
    kept.unshift(l)
    size += l.length + 2
  }
  return `This chat goes on from a chat with ${from} in this folder. ${kept.length < lines.length ? "Here are its last messages (the older ones are left out):" : "Here is that chat:"}\n\n<previous-chat>\n${kept.join("\n\n")}\n</previous-chat>\n\nGo on from where it stopped. First say in one line what the task is and where it stands.`
}

/** "13:18" today, "30/12" this year, else "30/12/25". */
export function when(ms: number, now = Date.now()): string {
  const d = new Date(ms), n = new Date(now)
  if (d.getFullYear() === n.getFullYear() && d.getMonth() === n.getMonth() && d.getDate() === n.getDate()) return clock(ms)
  const dm = `${two(d.getDate())}/${two(d.getMonth() + 1)}`
  return d.getFullYear() === n.getFullYear() ? dm : `${dm}/${two(d.getFullYear() % 100)}`
}
/** A running clock from 00:00: "00:42", "12:05", "1:02:05", "2d 04:10" (openClock in ChatStatus.kt). */
export function openClock(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000)), h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60)
  return s < 3600 ? `${two(m)}:${two(s % 60)}` : s < 86400 ? `${h}:${two(m)}:${two(s % 60)}` : `${Math.floor(s / 86400)}d ${two(h % 24)}:${two(m)}`
}
/** How long something is open: "42 s", "12 min", "3 h 5 min", "2 d 4 h" (uptime in ServicesScreen.kt). */
export function uptime(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000)), h = Math.floor(s / 3600)
  return s < 60 ? `${s} s` : s < 3600 ? `${Math.floor(s / 60)} min` : s < 86400 ? `${h} h ${Math.floor(s % 3600 / 60)} min` : `${Math.floor(s / 86400)} d ${h % 24} h`
}
export const clock = (ms: number) => new Date(ms).toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" })

/** "3 min ago", "2 h ago", else the day. */
export function ago(ms: number): string {
  const min = Math.floor((Date.now() - ms) / 60_000)
  return min < 1 ? "just now" : min < 60 ? `${min} min ago` : min < 1440 ? `${Math.floor(min / 60)} h ago` : when(ms)
}
export const tokens = (n: number) => (n >= 1e6 ? `${(n / 1e6).toFixed(1)}M` : n >= 1000 ? `${Math.floor(n / 1000)}k` : String(n))
const left = (s: number) => { const d = Math.floor(s / 86400), h = Math.floor((s % 86400) / 3600), m = Math.floor((s % 3600) / 60); return d ? `${d} d ${h} h` : h ? `${h} h ${m} min` : `${m} min` }
const resetClock = (at: number, now: number) => (at - now < 86400 ? `at ${clock(at * 1000)}` : `${new Date(at * 1000).toLocaleDateString("en", { weekday: "short" })} ${clock(at * 1000)}`)
/** When a limit starts again, and when it runs out at the rate so far (runsOutAt in Chat.kt). All in seconds. */
export function limitWords(l: { used_percentage: number; resets_at: number }, now: number, length?: number): string {
  if (!l.resets_at) return l.used_percentage > 0 ? "No reset time" : "Not used yet"
  const words = `resets in ${left(Math.max(0, l.resets_at - now))} · ${resetClock(l.resets_at, now)}`, over = length ? length - (l.resets_at - now) : 0
  if (over < 600 || l.used_percentage <= 0) return words
  const out = l.used_percentage >= 100 ? now : now + ((100 - l.used_percentage) * over) / l.used_percentage
  return out < l.resets_at ? `resets ${resetClock(l.resets_at, now)} · runs out ${resetClock(out, now)}` : words
}
/** A bar of the Usage view of one chat (UsageBar in Chat.kt). `runsOut`: when a limit is used up before its reset, in seconds. */
export type UsageBar = { key: string; label: string; percent: number; detail: string; value?: string; warm?: boolean; pace?: number; runsOut?: number }
export type ChatUse = Usage & { windows?: (Limit & { label: string })[]; cache?: { ttl: string; expiresAt: number; hitRatio: number | null; coldTokens: number | null } | null; tokens?: number | null }
/** usageBars in Chat.kt, with no RAM: mttyd sends that to no PC. `now` in seconds. */
export function usageBars(u: ChatUse | null | undefined, now: number): UsageBar[] {
  const out: UsageBar[] = []
  const limit = (key: string, label: string, l: Limit, length?: number) => {
    if (!(l.resets_at > 0)) return out.push({ key, label, percent: l.used_percentage, detail: l.used_percentage > 0 ? "No reset time" : "Not used yet" })
    const over = length ? length - (l.resets_at - now) : 0
    const at = over >= 600 && l.used_percentage > 0 ? (l.used_percentage >= 100 ? now : now + ((100 - l.used_percentage) * over) / l.used_percentage) : undefined
    const runsOut = at !== undefined && at < l.resets_at ? at : undefined
    out.push({ key, label, percent: l.used_percentage, runsOut, pace: length ? Math.min(100, Math.max(0, (100 * over) / length)) : undefined,
      detail: runsOut ? `resets ${resetClock(l.resets_at, now)}` : `resets in ${left(Math.max(0, l.resets_at - now))} · ${resetClock(l.resets_at, now)}` })
  }
  if (u?.fiveHour) limit("5h", "5 hours", u.fiveHour, 5 * 3600)
  if (u?.sevenDay) limit("7d", "7 days", u.sevenDay, 7 * 86400)
  for (const w of u?.windows ?? []) limit(`w:${w.label}`, w.label, w)
  const c = u?.context
  if (c || !u?.model) {
    const size = c?.context_window_size ?? 0, used = c?.total_input_tokens ?? 0
    out.push({ key: "context", label: "Context", percent: c?.used_percentage ?? 0, detail: `${tokens(used)} of ${tokens(size)}${size > 0 ? ` · ${tokens(Math.max(0, size - used))} free` : ""}` })
  }
  const k = u?.cache
  if (k && !k.expiresAt) out.push({ key: "cache", label: "Cache", percent: 100 * (k.hitRatio ?? 0), detail: "of the context came from the cache", warm: true })
  else if (k) {
    const rest = Math.max(0, Math.floor(k.expiresAt - now)), warm = rest > 0
    out.push({ key: "cache", label: warm ? "Cache warm" : "Cache cold", percent: Math.min(100, (100 * rest) / (k.ttl === "1h" ? 3600 : 300)), warm, value: `${Math.floor(rest / 60)}:${String(rest % 60).padStart(2, "0")}`,
      detail: warm ? `cached rate${k.hitRatio != null ? ` · ${Math.floor(k.hitRatio * 100)}% cached` : ""}` : k.coldTokens != null ? `next message re-caches ${tokens(k.coldTokens)}` : "next message re-caches" })
  }
  return out
}
/** The pace of a limit in words, with the forecast (paceWords in UiUsage.kt). */
export function paceWords(b: UsageBar, now: number): string {
  if (b.pace === undefined) return ""
  const ahead = b.percent - b.pace
  const words = [ahead > 5 ? `${Math.floor(ahead)}% ahead of an even rate` : "", b.runsOut ? `runs out ${resetClock(b.runsOut, now)}` : ""].filter(Boolean).join(" · ")
  return words ? words[0].toUpperCase() + words.slice(1) : ""
}
export const forecastClock = (at: number, now: number) => resetClock(at, now)

/** The result of a call whose process ended first. */
export const STOPPED_RESULT = "Stopped before it ended."
/** A chat is idle, and a call with no result is old, only after this time: the state and the rows come in separate messages. */
export const IDLE_AFTER_MS = 3000
/** One copy for each stopped call: a new one would make its card again, closed. */
const stopped = new WeakMap<Row, { from?: string; copy: Row }>()
/** The rows where each call that gets no result any more is stopped (stoppedCalls in UiToolCards.kt). The same list when there is none. */
export function stoppedCalls(rows: Row[], idle: boolean, helpers: number, now = Date.now()): Row[] {
  const ended = new Set(rows.filter(r => r.kind === "notice").map(r => r.tool))
  const lastUser = rows.findLastIndex(r => r.kind === "user" && !r.id.startsWith("mine-"))
  const over = (t: Row, i: number) => {
    if (t.kind !== "tool" || !(t.subagent ? helpers === 0 && (t.result === undefined || (!!t.live && !ended.has(t.id))) : running(t))) return false
    return (idle && now - (t.ts ?? 0) >= IDLE_AFTER_MS) || (i < lastUser && (t.result === undefined || !t.subagent))
  }
  let some = false
  // The live output of a command stays; the first answer of a background helper ("launched") says nothing.
  const out = rows.map((t, i) => {
    if (!over(t, i)) return t
    some = true
    const from = t.result, old = stopped.get(t)
    if (old && old.from === from) return old.copy
    const copy: Row = { ...t, result: [t.subagent ? "" : from, STOPPED_RESULT].filter(Boolean).join("\n"), live: false, error: true }
    stopped.set(t, { from, copy })
    return copy
  })
  return some ? out : rows
}

const BROKEN_SHELL = /Unable to execute|\bENOENT\b/
/** The last two commands of the chat did not start at all: the agent needs a restart. */
export function shellBroken(rows: Row[]): boolean {
  const last = rows.filter(t => t.kind === "tool" && t.name === "Bash" && t.result !== undefined).slice(-2)
  return last.length === 2 && last.every(t => t.error && BROKEN_SHELL.test(t.result!))
}

/** The message that "Run Again" on a command step sends to the agent (runAgainPrompt in ChatFileActions.kt). */
export function runAgainPrompt(cmd: string): string {
  const clean = cmd.trim(), fence = clean.includes("```") ? "````" : "```"
  return `Run this command again:\n${fence}sh\n${clean}\n${fence}`
}

/** A run of steps by its tools: "Edit ×2, Bash". */
export function runNames(tools: Tool[]): string {
  const n = new Map<string, number>()
  for (const t of tools) n.set(t.name ?? "Step", (n.get(t.name ?? "Step") ?? 0) + 1)
  return [...n].slice(0, 3).map(([k, c]) => (c > 1 ? `${k} ×${c}` : k)).join(", ")
}

const SMALL = new Set("a an the and but or nor for so yet as at by in of on to up via per vs".split(" "))
const OWN = new Set("mtty sidepod mttyd gh glab tmux ssh npm fish bash zsh".split(" "))
/** Title Case for a title, a row or a button (uiTitle in UiKit.kt). A word with a digit, a dot, a slash or a later capital keeps its spelling. */
export const uiTitle = (text: string) => text.split(" ").map((w, i, all) => {
  const core = w.replace(/^[("]+|[)":,.]+$/g, ""), lower = core.toLowerCase()
  if (!core || OWN.has(lower) || /[\d/.~@]/.test(core) || /\p{Lu}/u.test(core.slice(1))) return w
  return w.replace(core, i && i < all.length - 1 && SMALL.has(lower) ? lower : core.split("-").map(p => p.charAt(0).toUpperCase() + p.slice(1)).join("-"))
}).join(" ")
