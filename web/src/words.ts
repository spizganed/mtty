// The words of the app for steps, approvals, agents and states: ToolWords.kt, ChatStatus.kt, ModelName.kt, Handoff.kt.
import type { Models, Row, Session, StepFile } from "./state"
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

/** How long the steps worked. Steps side by side count once. Under a second says nothing. */
export function workTime(tools: Pick<Tool, "ts" | "end">[]): Fact[] {
  let at = 0, sum = 0
  for (const t of tools.filter(t => t.ts && t.end).sort((a, b) => a.ts! - b.ts!)) {
    sum += Math.max(0, t.end! - Math.max(t.ts!, at))
    at = Math.max(at, t.end!)
  }
  const s = Math.floor(sum / 1000)
  return s < 1 ? [] : [{ text: s < 60 ? `${s} s` : s < 3600 ? `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}` : `${Math.floor(s / 3600)} h ${String(Math.floor((s % 3600) / 60)).padStart(2, "0")} min` }]
}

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
  return last === "Stopped before it ended." ? last : lines.find(l => /error|fail|fatal|exception|cannot|can't|not found|denied|no such/i.test(l) && !/\b0 (?:errors?|fail)/i.test(l)) ?? last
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

/** "15:38" today, "Yesterday", else "Nov 21". */
export function when(ms: number): string {
  const d = new Date(ms), now = new Date()
  if (d.toDateString() === now.toDateString()) return clock(ms)
  now.setDate(now.getDate() - 1)
  if (d.toDateString() === now.toDateString()) return "Yesterday"
  return d.toLocaleDateString("en", { month: "short", day: "numeric" })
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
/** A run of steps by its tools: "Edit ×2, Bash". */
export function runNames(tools: Tool[]): string {
  const n = new Map<string, number>()
  for (const t of tools) n.set(t.name ?? "Step", (n.get(t.name ?? "Step") ?? 0) + 1)
  return [...n].slice(0, 3).map(([k, c]) => (c > 1 ? `${k} ×${c}` : k)).join(", ")
}
