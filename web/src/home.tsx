// New-chat state, greeting, and folder picker (UiNewChat.kt).
import { For, Show, createMemo, createRoot, createSignal } from "solid-js"
import { createStore } from "solid-js/store"
import { OpenRow, activeOrder } from "./drawer"
import { FOLDERS, GREETINGS } from "./gen"
import { look } from "./prefs"
import { type Project, data, go, start } from "./state"
import { Button, Icon, Mark, MenuItem, Popup, Swap, TOUCH } from "./ui"
import { agentName, ago, chatStatus, effortsFor } from "./words"

export interface Pick { cwd: string; agent: string; modes: Record<string, string | undefined>; models: Record<string, string | undefined>; efforts: Record<string, string | undefined> }
/** The last choices stay in the browser: a new chat starts as the last one did. */
const savedPick = (): Partial<Pick> => { try { const v = JSON.parse(localStorage.getItem("mtty.new") ?? "{}"); return v && typeof v === "object" ? v : {} } catch { return {} } }
export const [pick, setPick] = createStore<Pick>({ cwd: "", agent: "claude", modes: {}, models: {}, efforts: {}, ...savedPick() })
export const keep = (f: Partial<Pick>) => { setPick(f); localStorage.setItem("mtty.new", JSON.stringify(pick)) }
export const pickFolder = (cwd: string) => keep({ cwd })

export const newAgents = () => data.harness.filter(h => (h.startsWith("claude_") ? data.installed.claude : h === "openrouter" ? data.history.some(x => x.harness === h) : data.installed[h]))
/** An agent that is gone from the phone gives way to the first one that is there. */
export const newAgent = () => { const list = newAgents(); return list.length && !list.includes(pick.agent) ? list[0] : pick.agent }
export const newModel = () => pick.models[newAgent()]
/** The level of the last chat, when the model that is picked now has it. Before the list is here it stays: mttyd checks no level at the start. */
export const newEffort = () => { const e = pick.efforts[newAgent()], m = data.models[newAgent()]; return e && m && !effortsFor(m, newModel()).includes(e) ? undefined : e }
/** The level that the agent takes when none is picked, as far as mttyd knows it. */
export const ownEffort = () => { const m = data.models[newAgent()], id = newModel(), e = m?.defaultEffort ?? m?.list.find(x => x.id === id)?.defaultEffort; return e && effortsFor(m, id).includes(e) ? e : undefined }
export const newModes = () => data.agentModes[newAgent()] ?? []
/** The mode of a new chat: the last pick for this agent, else undefined, and the agent starts as it does by itself (Claude Code: Auto). */
export const newMode = () => { const m = pick.modes[newAgent()]; return newModes().some(x => x.id === m) ? m : newAgent() === "claude" ? "auto" : undefined }

/** False: it did not go out, so the message box keeps its text. */
export function startNew(text: string, files: string[]): boolean {
  const agent = newAgent(), mode = newMode()
  return start({ cwd: newCwd(), harness: agent, text, files, model: newModel(), effort: newEffort(), mode, bypass: mode === "bypassPermissions" }, text.split("\n")[0] || agentName(agent))
}

function greeting() {
  const h = new Date().getHours(), time = h >= 5 && h < 12 ? GREETINGS.morning : h >= 12 && h < 18 ? GREETINGS.afternoon : h >= 18 && h < 23 ? GREETINGS.evening : GREETINGS.night
  const list = look.detail === "Simple" ? GREETINGS.plain : Math.random() < 0.05 ? GREETINGS.rare : [...time, ...GREETINGS.anytime]
  return list[Math.floor(Math.random() * list.length)]
}

export function Hello() {
  const hello = greeting()
  // What waits for you or just happened comes first, three at most. Every other open chat is in the list.
  const news = () => activeOrder(data.sessions.filter(s => chatStatus(s, !!data.unread[s.name]) !== "idle")).slice(0, 3)
  return (
    <div class="hello">
      <Show when={news().length}><div class="co-news"><For each={news()}>{s => <OpenRow s={s} onPick={() => go(s.name)} />}</For></div></Show>
      <Mark agent={newAgent()} size={44} /><h1>{hello}</h1><Show when={Object.keys(data.installed).length && !newAgents().length}><p class="note">Install an agent to start.</p></Show>
    </div>
  )
}

/** A project as mttyd sends it (pgProjects): more than the name and the path that the other parts need. */
type Folder = Project & { branch?: string; changed?: number; repos?: Folder[] }
/** FOLDERS_SHORT in Picker.kt. */
const SHORT = 5
/** The projects with the ones of the newest chat first (sortByLastChat in UiNewChat.kt). */
const folders = createRoot(() => createMemo(() => {
  const at = new Map<string, number>()
  for (const h of data.history) if (h.modified > (at.get(h.cwd) ?? 0)) at.set(h.cwd, h.modified)
  return (data.projects as Folder[]).map(x => ({ x, last: Math.max(0, ...[x, ...(x.repos ?? [])].map(r => at.get(r.path) ?? 0)) })).sort((a, b) => b.last - a.last)
}))
/** The folder of the new chat: the last pick, else the project of the newest chat. */
export const newCwd = () => pick.cwd || folders()[0]?.x.path || "/root"

export function FolderPill() {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  const [all, setAll] = createSignal(false)
  const [repos, setRepos] = createSignal("")
  let at!: HTMLButtonElement
  const name = (cwd: string) => FOLDERS[cwd] ?? (cwd.replace(/\/+$/, "").split("/").pop() || "/")
  const icon = (cwd: string) => (cwd === "/" ? "Terminal" : cwd === "/sdcard" ? "Phone" : "Folder")
  const inside = (x: Folder) => x.path === newCwd() || !!x.repos?.some(r => r.path === newCwd())
  const list = () => {
    const words = q().trim().toLowerCase()
    if (words) return folders().filter(f => f.x.name.toLowerCase().includes(words) || f.x.path.toLowerCase().includes(words) || !!f.x.repos?.some(r => r.name.toLowerCase().includes(words) || r.path.toLowerCase().includes(words)))
    return all() || folders().length <= SHORT + 1 ? folders() : folders().filter((f, i) => i < SHORT || inside(f.x))
  }
  const take = (cwd: string) => { setOpen(false); keep({ cwd }) }
  const detail = (x: Folder, last = 0) => [x.branch, x.changed ? `${x.changed} changed` : "", last ? ago(last) : ""].filter(Boolean).join(" · ")
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => { setQ(""); setAll(false); setRepos(""); setOpen(true) }} aria-label={`Folder: ${name(newCwd())}`}><Icon name={icon(newCwd())} size={16} /><Swap text={name(newCwd())} /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Folder">
        <label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Find a project" autofocus={!TOUCH} /></label>
        <div class="models">
          <For each={list()}>{f => (<>
            <div class="co-folder">
              <MenuItem icon="Folder" text={f.x.name} detail={detail(f.x, f.last)} on={newCwd() === f.x.path} onPick={() => take(f.x.path)} />
              <Show when={f.x.repos?.length}><Button kind="pill" aria-label={`Other repos in ${f.x.name}`} aria-expanded={repos() === f.x.path || inside(f.x) && newCwd() !== f.x.path} onClick={() => setRepos(repos() === f.x.path ? "" : f.x.path)}><Icon name="Folder" size={14} />{f.x.repos!.length}</Button></Show>
            </div>
            <Show when={repos() === f.x.path || (inside(f.x) && newCwd() !== f.x.path)}><div class="co-repos"><For each={f.x.repos}>{r => <MenuItem icon="Folder" text={r.name} detail={detail(r)} on={newCwd() === r.path} onPick={() => take(r.path)} />}</For></div></Show>
          </>)}</For>
          <Show when={q().trim() && !list().length}><p class="note">No matching projects.</p></Show>
          <Show when={!q().trim() && folders().length > SHORT + 1}><Button kind="row" aria-expanded={all()} onClick={() => setAll(!all())}><Icon name="Down" size={20} class="turn" />{all() ? "Show Less" : `Show All ${folders().length} Folders`}</Button></Show>
          <Show when={!q().trim()}><For each={["/root", "/sdcard", "/"]}>{cwd => <MenuItem icon={icon(cwd)} text={name(cwd)} on={newCwd() === cwd} onPick={() => take(cwd)} />}</For></Show>
        </div>
      </Popup>
    </>
  )
}
