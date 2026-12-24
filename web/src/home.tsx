// The home: a greeting and the message box of a new chat (UiNewChat.kt).
import { For, Show, createMemo, createSignal } from "solid-js"
import { createStore } from "solid-js/store"
import { type Attached, Box, ModePill, ModelPill } from "./composer"
import { GREETINGS } from "./gen"
import { data, start } from "./state"
import { Button, Icon, Mark, MenuItem, Popup } from "./ui"
import { agentName, modelName } from "./words"

interface Pick { cwd: string; agent: string; mode: string; models: Record<string, string>; efforts: Record<string, string> }
/** The last choices stay in the browser: a new chat starts as the last one did. */
const [pick, setPick] = createStore<Pick>({ cwd: "/root", agent: "claude", mode: "auto", models: {}, efforts: {}, ...JSON.parse(localStorage.getItem("mtty.new") ?? "{}") })
const keep = (f: Partial<Pick>) => { setPick(f); localStorage.setItem("mtty.new", JSON.stringify(pick)) }
export const pickFolder = (cwd: string) => keep({ cwd })

function greeting() {
  const h = new Date().getHours(), list = Math.random() < 0.05 ? GREETINGS.rare : h < 5 ? GREETINGS.night : h < 12 ? GREETINGS.morning : h < 18 ? GREETINGS.afternoon : GREETINGS.evening
  return list[Math.floor(Math.random() * list.length)]
}

export function Home(p: { menu: () => void }) {
  const [draft, setDraft] = createSignal("")
  const [files, setFiles] = createSignal<Attached[]>([])
  const hello = greeting()
  const agents = createMemo(() => data.harness.filter(h => (h.startsWith("claude_") ? data.installed.claude : h === "openrouter" ? data.history.some(x => x.harness === h) : data.installed[h])))
  // An agent that is gone from the phone gives way to the first one that is there.
  const agent = () => (agents().length && !agents().includes(pick.agent) ? agents()[0] : pick.agent)
  const model = () => pick.models[agent()]
  const mode = () => (agent() === "antigravity" && pick.mode === "auto" ? "manual" : pick.mode)
  const go = () => {
    start({ cwd: pick.cwd, harness: agent(), text: draft().trim(), files: files().map(f => f.path!), model: model(), effort: pick.efforts[agent()], mode: mode(), bypass: mode() === "bypassPermissions" }, draft().trim().split("\n")[0] || agentName(agent()))
    setDraft("")
    setFiles([])
  }
  return (
    <section class="home">
      <header class="bar"><Button kind="bar" label="Menu" onClick={p.menu}><Icon name="Menu" /></Button></header>
      <div class="hello"><Mark agent={agent()} size={44} /><h1>{hello}</h1></div>
      <div class="dock">
        <Box draft={draft()} onDraft={setDraft} files={files()} onFiles={setFiles} placeholder="Ask an agent…" onSend={go} canSendEmpty left={
          <>
            <FolderPill />
            <ModePill mode={mode()} agent={agent()} onPick={m => keep({ mode: m })} />
            <ModelPill agent={agent()} model={model() ?? null} name={model() ? modelName(data.models[agent()]?.list.find(m => m.id === model())?.name ?? model()!) : agentName(agent())} effort={pick.efforts[agent()] ?? null}
              onModel={m => keep({ models: { ...pick.models, [agent()]: m } })} onEffort={e => keep({ efforts: { ...pick.efforts, [agent()]: e } })} agents={agents()} onAgent={h => keep({ agent: h })} />
          </>
        } />
      </div>
    </section>
  )
}

function FolderPill() {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  let at!: HTMLButtonElement
  const name = (cwd: string) => (cwd === "/root" ? "Home folder" : cwd.split("/").pop()!)
  const list = () => data.projects.filter(x => x.name.toLowerCase().includes(q().toLowerCase()))
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => { setQ(""); setOpen(true) }} aria-label={`Folder: ${name(pick.cwd)}. Change it`}><Icon name="Folder" size={16} /><span>{name(pick.cwd)}</span></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Folder">
        <Show when={data.projects.length > 8}><label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search projects" autofocus /></label></Show>
        <div class="models"><MenuItem icon="Folder" text="Home folder" on={pick.cwd === "/root"} onPick={() => { setOpen(false); keep({ cwd: "/root" }) }} />
          <For each={list()}>{x => <MenuItem icon="Folder" text={x.name} on={pick.cwd === x.path} onPick={() => { setOpen(false); keep({ cwd: x.path }) }} />}</For></div>
      </Popup>
    </>
  )
}
