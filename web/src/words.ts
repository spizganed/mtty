// The words of the app for steps, approvals, agents and states: ToolWords.kt, ChatStatus.kt, ModelName.kt, Handoff.kt.
import type { Row, Session } from "./state"

export type Tool = Row

const START = String.raw`(?:^|[\n;&|(]\s*|\bsudo\s+|\bxargs\s+)`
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

function service(t: Tool): [string, string] | null {
  if (t.name !== "Bash") return null
  const g = [...command(t).matchAll(SERVICE)].pop()
  if (!g) return null
  const action = g[1] ?? g[2] ?? (g[3] === "enable" ? "start" : "stop")
  return [action, g[4].replace(/\.service$/, "")]
}

function servicePhrase(action: string, id: string, now: boolean, failed: boolean) {
  const tunnel = id === "tailscale", name = tunnel ? "the tunnel" : id
  if (failed) return `Could not ${action} ${name}`
  if (action === "start") return `${tunnel ? (now ? "Turning on" : "Turned on") : now ? "Starting" : "Started"} ${name}`
  if (action === "stop") return `${tunnel ? (now ? "Turning off" : "Turned off") : now ? "Stopping" : "Stopped"} ${name}`
  return `${now ? "Restarting" : "Restarted"} ${name}`
}

export const isService = (t: Tool) => !!service(t)
const mcp = (name: string) => name.replace(/^mcp__/, "").split("__")[0].replaceAll("_", " ")

/** One step: "Reading Theme.kt" while it runs, "Read Theme.kt" after. */
export function toolPhrase(t: Tool, now = running(t)): string {
  const say = (a: string, b: string, c: string) => (now ? a : t.error ? c : b)
  const s = service(t)
  if (s) return servicePhrase(s[0], s[1], now, !!t.error)
  const name = t.name ?? "Step", file = base(filePath(t)) ?? "a file"
  switch (name) {
    case "Read": return `${say("Reading", "Read", "Could not read")} ${file}`
    case "Edit": case "MultiEdit": case "NotebookEdit": return `${say("Editing", "Edited", "Could not edit")} ${file}`
    case "Write": return `${say("Writing", "Wrote", "Could not write")} ${file}`
    case "Grep": case "Glob": case "ToolSearch": return say("Searching the files", "Searched the files", "Could not search the files")
    case "WebSearch": return say("Searching the web", "Searched the web", "Could not search the web")
    case "WebFetch": return `${say("Reading", "Read", "Could not read")} ${host(input(t, "url")) ?? "a web page"}`
    case "Task": case "Agent": return say("A helper works", "A helper worked", "A helper failed")
    case "Skill": return `${say("Using", "Used", "Could not use")} ${input(t, "skill") ?? "a skill"}`
    case "TodoWrite": return say("Planning", "Updated the plan", "Could not plan")
    case "Bash":
      if (isTests(t)) return say("Running the tests", "Ran the tests", "Tests failed")
      if (isBuild(t)) return say("Building", "Ran the build", "Build failed")
      return say("Running a command", "Ran a command", "A command failed")
    default: return name.startsWith("mcp__") ? `${say("Using", "Used", "Could not use")} ${mcp(name)}` : t.error ? `${name} failed` : name
  }
}

const upper = (s: string) => s.charAt(0).toUpperCase() + s.slice(1)
const lower = (s: string) => s.charAt(0).toLowerCase() + s.slice(1)

/** A run of steps: what it did, the most important first. While a step runs, that step leads. */
export function runPhrase(tools: Tool[]): [string, string] {
  const done = tools.filter(t => !running(t)), bad = done.filter(t => t.error), good = done.filter(t => !t.error)
  const shell = good.filter(t => t.name === "Bash"), rest = good.filter(t => t.name !== "Bash")
  const tests = shell.filter(isTests).length, builds = shell.filter(isBuild).length, commands = shell.length - tests - builds
  const files = (l: Tool[]) => new Set(l.map(t => filePath(t) ?? t.id)).size
  const count = (n: number, one: string, many: string) => (n === 1 ? one : `${n} ${many}`)
  const edits = rest.filter(isEdit), reads = rest.filter(t => t.name === "Read"), helpers = rest.filter(isHelper).length
  const searches = rest.filter(t => SEARCHES.includes(t.name!)).length, web = rest.filter(t => t.name === "WebSearch" || t.name === "WebFetch").length
  const known = shell.length + edits.length + reads.length + searches + web + helpers
  const parts: string[] = []
  if (edits.length) parts.push(files(edits) === 1 ? `edited ${base(filePath(edits[0])) ?? "a file"}` : `edited ${files(edits)} files`)
  if (helpers) parts.push(count(helpers, "asked a helper", "helpers worked"))
  if (tests) parts.push("ran the tests")
  if (builds) parts.push("ran the build")
  if (commands) parts.push(`ran ${count(commands, "a command", "commands")}`)
  if (reads.length) parts.push(files(reads) === 1 ? `read ${base(filePath(reads[0])) ?? "a file"}` : `read ${files(reads)} files`)
  if (searches) parts.push("searched the files")
  if (web) parts.push("looked on the web")
  if (good.length > known) parts.push(count(good.length - known, "used a tool", "other steps"))
  if (bad.length) parts.splice(Math.min(1, parts.length), 0, bad.length === 1 ? lower(toolPhrase(bad[0], false)) : `${bad.length} steps failed`)
  const now = tools.filter(running).pop()
  if (now) parts.unshift(toolPhrase(now, true))
  return [upper(parts[0] ?? "Worked"), parts.slice(1, 3).join(" · ")]
}

/** The icon of a step, by its name in gen.ts or in EXTRA of ui.tsx. */
export function toolIcon(t: Tool): string {
  const s = service(t)
  if (s) return s[1] === "tailscale" ? "Tunnel" : "Servers"
  if (isBuild(t)) return "Tools"
  if (isHelper(t)) return "Helper"
  if (isEdit(t)) return "Pen"
  if (t.name === "Bash") return "Terminal"
  if (t.name === "Read") return "File"
  if (t.name === "TodoWrite") return "Plan"
  if (SEARCHES.includes(t.name!)) return "Search"
  if (t.name === "WebSearch" || t.name === "WebFetch") return "Globe"
  return "Tools"
}

export const leadStep = (tools: Tool[]) =>
  tools.filter(running).pop() ?? [isEdit, isHelper, isTests, isBuild, (t: Tool) => t.name === "Bash", (t: Tool) => t.name === "Read"].map(f => tools.find(f)).find(Boolean) ?? tools[0]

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

const AGENTS: Record<string, string> = {
  claude: "Claude Code", opencode: "OpenCode", openrouter: "Claude Code · OpenRouter", pi: "Oh My Pi", pimono: "pi", codex: "Codex",
  hermes: "Hermes", antigravity: "Antigravity", cursor: "Cursor", grok: "Grok", deepseek: "DeepSeek", shell: "Shell",
}
export const agentName = (h: string) => (h.startsWith("claude_") ? `Claude Code · ${h.slice(7)}` : AGENTS[h] ?? h)

export function modelName(id: string): string {
  const bare = id.replace(/^claude-subscription[\w-]*:/, "claude-").replace(/^openrouter:/, "").replace(/^[\w.-]+\//, "").replace(/\[.*]$/, "").replace(/^(claude|gemini)\s+(?=\S)/i, "")
  const tier = bare.match(/^gemini-(\d+(?:\.\d+)?)-([a-z]+)-tiered(?:-[a-z]+)?$/i)
  if (tier) return `${upper(tier[2])} ${tier[1]}`
  if (/^gemini-/i.test(bare)) return bare.replace(/^gemini-/i, "").split("-").map(upper).join(" ")
  if (!/^claude-|^(opus|sonnet|haiku|fable)\b/i.test(bare)) return bare
  return upper(bare.replace(/^claude-/i, "").replace(/-(\d+)-(\d+)(?:-\d{8})?(?:-(low|medium|high|xhigh))?$/, (_, a, b, e) => ` ${a}.${b}${e ? ` ${upper(e)}` : ""}`))
}

export type Status = "needs" | "working" | "failed" | "done" | "limit" | "idle"
export function chatStatus(s: Session, unread: boolean): Status {
  if (s.prompt || s.login || ((s.paused ?? 0) > 0 && !s.busy)) return "needs"
  if (s.busy || (s.helpers ?? 0) > 0) return "working"
  if (s.limit) return "limit"
  return unread ? (s.failed ? "failed" : "done") : "idle"
}
export function statusWords(s: Session, status: Status): string {
  switch (status) {
    case "needs": return s.prompt ? "Needs you" : s.login ? "Sign in on the phone" : "Paused"
    case "working": return s.busy ? "Working" : s.helpers === 1 ? "1 helper works" : `${s.helpers} helpers work`
    case "failed": return "Stopped with an error"
    case "done": return "Done"
    case "limit": return "At the limit"
    default: return "Ready"
  }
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
  if (!l.resets_at) return "Quota available"
  const words = `resets in ${left(Math.max(0, l.resets_at - now))} · ${resetClock(l.resets_at, now)}`, over = length ? length - (l.resets_at - now) : 0
  if (over < 600 || l.used_percentage <= 0) return words
  const out = l.used_percentage >= 100 ? now : now + ((100 - l.used_percentage) * over) / l.used_percentage
  return out < l.resets_at ? `${words} · runs out ${resetClock(out, now)}` : words
}
/** A run of steps by its tools: "3 steps", "Edit ×2 · Bash". */
export function runTools(tools: Tool[]): [string, string] {
  const n = new Map<string, number>()
  for (const t of tools) { const name = t.name?.startsWith("mcp__") ? mcp(t.name) : t.name ?? "Step"; n.set(name, (n.get(name) ?? 0) + 1) }
  const names = [...n].map(([k, c]) => (c > 1 ? `${k} ×${c}` : k)).join(" · ")
  return tools.length === 1 ? [names, ""] : [`${tools.length} steps`, names]
}
