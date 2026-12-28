// New-chat state, greeting, and folder picker (UiNewChat.kt).
import { For, Show, createSignal } from "solid-js"
import { createStore } from "solid-js/store"
import { GREETINGS } from "./gen"
import { data, start } from "./state"
import { Button, Icon, Mark, MenuItem, Popup } from "./ui"
import { agentName, effortsFor } from "./words"

export interface Pick { cwd: string; agent: string; mode: string; models: Record<string, string>; efforts: Record<string, string> }
/** The last choices stay in the browser: a new chat starts as the last one did. */
export const [pick, setPick] = createStore<Pick>({ cwd: "/root", agent: "claude", mode: "auto", models: {}, efforts: {}, ...JSON.parse(localStorage.getItem("mtty.new") ?? "{}") })
export const keep = (f: Partial<Pick>) => { setPick(f); localStorage.setItem("mtty.new", JSON.stringify(pick)) }
export const pickFolder = (cwd: string) => keep({ cwd })

export const newAgents = () => data.harness.filter(h => (h.startsWith("claude_") ? data.installed.claude : h === "openrouter" ? data.history.some(x => x.harness === h) : data.installed[h]))
/** An agent that is gone from the phone gives way to the first one that is there. */
export const newAgent = () => { const list = newAgents(); return list.length && !list.includes(pick.agent) ? list[0] : pick.agent }
export const newModel = () => pick.models[newAgent()]
/** The level of the last chat, when the model that is picked now has it. Before the list is here it stays: mttyd checks no level at the start. */
export const newEffort = () => { const e = pick.efforts[newAgent()], m = data.models[newAgent()]; return e && m && !effortsFor(m, newModel()).includes(e) ? undefined : e }
export const newMode = () => (newAgent() === "antigravity" && pick.mode === "auto" ? "manual" : pick.mode)

export function startNew(text: string, files: string[]) {
  const agent = newAgent(), mode = newMode()
  start({ cwd: pick.cwd, harness: agent, text, files, model: newModel(), effort: newEffort(), mode, bypass: mode === "bypassPermissions" }, text.split("\n")[0] || agentName(agent))
}

function greeting() {
  const h = new Date().getHours(), list = Math.random() < 0.05 ? GREETINGS.rare : h < 5 ? GREETINGS.night : h < 12 ? GREETINGS.morning : h < 18 ? GREETINGS.afternoon : GREETINGS.evening
  return list[Math.floor(Math.random() * list.length)]
}

export function Hello() {
  const hello = greeting()
  return <div class="hello"><Mark agent={newAgent()} size={44} /><h1>{hello}</h1></div>
}

export function FolderPill() {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  let at!: HTMLButtonElement
  const name = (cwd: string) => (cwd === "/root" ? "Home Folder" : cwd.split("/").pop()!)
  const list = () => data.projects.filter(x => x.name.toLowerCase().includes(q().toLowerCase()))
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => { setQ(""); setOpen(true) }} aria-label={`Folder: ${name(pick.cwd)}`}><Icon name="Folder" size={16} /><span>{name(pick.cwd)}</span></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Folder">
        <Show when={data.projects.length > 8}><label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search folders" autofocus /></label></Show>
        <div class="models"><MenuItem icon="Folder" text="Home Folder" on={pick.cwd === "/root"} onPick={() => { setOpen(false); keep({ cwd: "/root" }) }} />
          <For each={list()}>{x => <MenuItem icon="Folder" text={x.name} on={pick.cwd === x.path} onPick={() => { setOpen(false); keep({ cwd: x.path }) }} />}</For></div>
      </Popup>
    </>
  )
}
