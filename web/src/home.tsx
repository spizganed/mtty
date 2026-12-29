// New-chat state, greeting, and folder picker (UiNewChat.kt).
import { For, Show, createSignal } from "solid-js"
import { createStore } from "solid-js/store"
import { FOLDERS, GREETINGS } from "./gen"
import { data, start } from "./state"
import { Button, Icon, Mark, MenuItem, Popup, TOUCH } from "./ui"
import { agentName, effortsFor } from "./words"

export interface Pick { cwd: string; agent: string; mode: string; models: Record<string, string | undefined>; efforts: Record<string, string | undefined> }
/** The last choices stay in the browser: a new chat starts as the last one did. */
const savedPick = (): Partial<Pick> => { try { const v = JSON.parse(localStorage.getItem("mtty.new") ?? "{}"); return v && typeof v === "object" ? v : {} } catch { return {} } }
export const [pick, setPick] = createStore<Pick>({ cwd: "/root", agent: "claude", mode: "auto", models: {}, efforts: {}, ...savedPick() })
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
/** The permission modes that an agent really has, as modesOf in Picker.kt. */
export const modesOf = (agent: string): string[] => agent === "codex" ? ["plan", "bypassPermissions"] : agent === "deepseek" ? ["bypassPermissions"]
  : ["manual", "acceptEdits", "plan", "auto", "bypassPermissions"].filter(m => m !== "auto" || !["antigravity", "opencode"].includes(agent))
export const newMode = () => (pick.mode === "auto" && !modesOf(newAgent()).includes("auto") ? "manual" : pick.mode)

export function startNew(text: string, files: string[]) {
  const agent = newAgent(), mode = newMode()
  start({ cwd: pick.cwd, harness: agent, text, files, model: newModel(), effort: newEffort(), mode, bypass: mode === "bypassPermissions" }, text.split("\n")[0] || agentName(agent))
}

function greeting() {
  const h = new Date().getHours(), time = h >= 5 && h < 12 ? GREETINGS.morning : h >= 12 && h < 18 ? GREETINGS.afternoon : h >= 18 && h < 23 ? GREETINGS.evening : GREETINGS.night
  const list = Math.random() < 0.05 ? GREETINGS.rare : [...time, ...GREETINGS.anytime]
  return list[Math.floor(Math.random() * list.length)]
}

export function Hello() {
  const hello = greeting()
  return <div class="hello"><Mark agent={newAgent()} size={44} /><h1>{hello}</h1><Show when={Object.keys(data.installed).length && !newAgents().length}><p class="note">Install an agent to start.</p></Show></div>
}

export function FolderPill() {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  let at!: HTMLButtonElement
  const name = (cwd: string) => FOLDERS[cwd] ?? cwd.split("/").pop()!
  const list = () => data.projects.filter(x => x.name.toLowerCase().includes(q().toLowerCase()))
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => { setQ(""); setOpen(true) }} aria-label={`Folder: ${name(pick.cwd)}`}><Icon name="Folder" size={16} /><span>{name(pick.cwd)}</span></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Folder">
        <Show when={data.projects.length > 8}><label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search" autofocus={!TOUCH} /></label></Show>
        <div class="models"><MenuItem icon="Folder" text="Home Folder" on={pick.cwd === "/root"} onPick={() => { setOpen(false); keep({ cwd: "/root" }) }} />
          <For each={list()}>{x => <MenuItem icon="Folder" text={x.name} on={pick.cwd === x.path} onPick={() => { setOpen(false); keep({ cwd: x.path }) }} />}</For></div>
      </Popup>
    </>
  )
}
