// The message box of a chat and of the home, with the files, the / commands, the permission mode and the model pill.
import { For, Show, createEffect, createMemo, createSignal, on, onCleanup } from "solid-js"
import { createStore } from "solid-js/store"
import { MODES } from "./gen"
import { FolderPill, keep, newAgent, newAgents, newEffort, newMode, newModel, pick, startNew } from "./home"
import { look } from "./look"
import { current, data, needModels, say, send, session, upload } from "./state"
import { Button, Icon, Mark, MenuItem, Popup, Swap, enter } from "./ui"
import { agentName, effortsFor, modelName } from "./words"

const MODE_ICON: Record<string, string> = { manual: "Ask", auto: "Guard", acceptEdits: "Pen", plan: "Plan", bypassPermissions: "Free" }
export interface Attached { id: number; name: string; path?: string }
let attached = 0

/** The field, the files and Send. `left`: the pills of the caller. It takes files that are dropped anywhere on the page or pasted. */
export function Box(p: { draft: string; onDraft: (t: string) => void; files: Attached[]; onFiles: (f: (now: Attached[]) => Attached[]) => void; placeholder: string; left: any; onSend: () => void; stop?: boolean; onStop?: () => void; canSendEmpty?: boolean; commands?: { name: string; description: string }[] }) {
  let field!: HTMLTextAreaElement, pick!: HTMLInputElement
  const [over, setOver] = createSignal(false)
  const [at, setAt] = createSignal(0)
  const [hidden, setHidden] = createSignal(false)
  const sending = () => p.files.some(f => !f.path)
  const ready = () => !sending() && (!!p.draft.trim() || p.files.length > 0 || !!p.canSendEmpty)
  const hints = createMemo(() => {
    const q = p.draft.match(/^\/(\S*)$/)?.[1]?.toLowerCase()
    return q === undefined || hidden() ? [] : (p.commands ?? []).filter(c => c.name.toLowerCase().includes(q)).sort((a, b) => Number(b.name.startsWith(q)) - Number(a.name.startsWith(q))).slice(0, 8)
  })
  createEffect(on(() => p.draft, d => { setAt(0); if (!d.startsWith("/")) setHidden(false); field.style.height = "0"; field.style.height = `${Math.min(field.scrollHeight, 220)}px` }))
  const add = (list: Iterable<File>) => {
    for (const f of list) {
      // By id: the store gives a proxy back, which is never the object that went in.
      const item: Attached = { id: ++attached, name: f.name || "file" }
      p.onFiles(now => [...now, item])
      void upload(f).then(path => p.onFiles(now => (path ? now.map(x => (x.id === item.id ? { ...item, path } : x)) : now.filter(x => x.id !== item.id))))
    }
  }
  const go = () => { if (ready()) { p.onSend(); field.focus() } }
  const use = (name: string) => { p.onDraft(`/${name} `); field.focus() }
  const key = (e: KeyboardEvent) => {
    if (hints().length) {
      const n = hints().length
      if (e.key === "ArrowDown" || e.key === "ArrowUp") { e.preventDefault(); return void setAt((at() + (e.key === "ArrowDown" ? 1 : n - 1)) % n) }
      if (e.key === "Tab" || (e.key === "Enter" && p.draft !== `/${hints()[at()].name}`)) { e.preventDefault(); return use(hints()[at()].name) }
      if (e.key === "Escape") return void setHidden(true)
    }
    // Enter sends, Shift+Enter is a new line. Not while an input method builds a character.
    if (e.key === "Enter" && !e.shiftKey && !e.isComposing) { e.preventDefault(); go() }
  }
  const drag = (e: DragEvent) => { if (e.dataTransfer?.types.includes("Files")) { e.preventDefault(); setOver(e.type !== "drop" && !(e.type === "dragleave" && !e.relatedTarget)); if (e.type === "drop") add(e.dataTransfer.files) } }
  for (const t of ["dragover", "dragleave", "drop"] as const) { document.addEventListener(t, drag); onCleanup(() => document.removeEventListener(t, drag)) }
  return (
    <div class="composer" classList={{ over: over() }}>
      <Show when={hints().length}>
        <div class="hints" role="listbox" aria-label="Commands"><For each={hints()}>{(c, i) => <button type="button" role="option" aria-selected={i() === at()} onPointerDown={e => { e.preventDefault(); use(c.name) }}><b>/{c.name}</b><span>{c.description}</span></button>}</For></div>
      </Show>
      <Show when={p.files.length}>
        <div class="files"><For each={p.files}>{f => <span class="chip" ref={el => enter(el, [{ opacity: 0, scale: 0.8 }, { opacity: 1, scale: 1 }], "settle")}><Show when={f.path} fallback={<span class="spin" />}><Icon name="File" size={16} /></Show>{f.name}<button type="button" aria-label={`Remove ${f.name}`} onClick={() => p.onFiles(now => now.filter(x => x.id !== f.id))}><Icon name="Close" size={14} /></button></span>}</For></div>
      </Show>
      <textarea ref={field} rows="1" value={p.draft} placeholder={over() ? "Drop files here" : p.placeholder} aria-label="Message" autofocus onInput={e => p.onDraft(e.currentTarget.value)} onKeyDown={key}
        onPaste={e => { const f = e.clipboardData?.files; if (f?.length) { e.preventDefault(); add(f) } }} />
      <div class="composer-row">
        <input ref={pick} type="file" multiple hidden onChange={e => { add([...e.currentTarget.files!]); e.currentTarget.value = "" }} />
        <Button kind="bar" class="round" label="Attach files" onClick={() => pick.click()}><Icon name="Plus" size={22} /></Button>
        {p.left}
        <span class="grow" />
        <Button kind={p.stop && !p.draft.trim() && !p.files.length ? "stop" : "main"} class="round send" label={p.stop && !p.draft.trim() && !p.files.length ? "Stop" : "Send"} disabled={!(p.stop && !p.draft.trim() && !p.files.length) && !ready()}
          onClick={() => (p.stop && !p.draft.trim() && !p.files.length ? p.onStop?.() : go())}>
          <Show when={p.stop && !p.draft.trim() && !p.files.length} fallback={<Icon name="Send" size={20} />}><span class="stop-mark" /></Show>
        </Button>
      </div>
    </div>
  )
}

/** The draft of each chat stays while the page is open. */
const [drafts, setDrafts] = createStore<Record<string, string>>({})
const [files, setFiles] = createStore<Record<string, Attached[]>>({})

export function Composer() {
  const s = () => session()
  const name = () => current()
  const key = () => name() ?? ""
  const u = () => (name() ? data.usage[name()!] : null)
  const mode = () => MODES.find(m => m.id === s()?.mode)
  const ready = () => !!s() && !s()!.external
  return (
    <Box
      draft={drafts[key()] ?? ""} onDraft={t => setDrafts(key(), t)} files={files[key()] ?? []} onFiles={f => setFiles(key(), f(files[key()] ?? []))}
      placeholder={!name() ? "Ask an agent…" : !s() ? "This chat ended on the phone" : s()!.external ? "This chat runs outside mtty" : s()!.login ? "Sign in on the phone first" : "Type / for commands"}
      commands={name() ? data.commands[name()!] : undefined}
      canSendEmpty={!name()}
      stop={!!name() && !!s()?.busy} onStop={() => name() && send("stop", { session: name() })}
      onSend={() => {
        if (!name()) {
          startNew((drafts[""] ?? "").trim(), (files[""] ?? []).map(f => f.path!))
          setDrafts("", "")
          setFiles("", [])
          return
        }
        if (!ready()) return
        say((drafts[name()!] ?? "").trim(), (files[name()!] ?? []).map(f => f.path!))
        setDrafts(name()!, "")
        setFiles(name()!, [])
      }}
      left={
        <Show when={name()} fallback={<NewChatPills />}>
          <Show when={s()}>
            <Show when={mode()}><ModePill mode={s()!.mode!} agent={s()!.window} onPick={m => send("mode", { session: name(), mode: m })} /></Show>
            <ModelPill agent={s()!.window} model={u()?.modelId ?? null} name={u()?.model ? modelName(u()!.model!) : agentName(s()!.window)} effort={u()?.effort ?? null} levels={u()?.efforts}
              onModel={m => send("model", { session: name(), model: m })} onEffort={e => send("effort", { session: name(), level: e })} />
          </Show>
        </Show>
      }
    />
  )
}

function NewChatPills() {
  const agent = newAgent, model = newModel, mode = newMode
  return (
    <>
      <FolderPill />
      <ModePill mode={mode()} agent={agent()} onPick={m => keep({ mode: m })} />
      <ModelPill agent={agent()} model={model() ?? null} name={model() ? modelName(data.models[agent()]?.list.find(m => m.id === model())?.name ?? model()!) : agentName(agent())} effort={newEffort() ?? null}
        onModel={m => keep({ models: { ...pick.models, [agent()]: m } })} onEffort={e => keep({ efforts: { ...pick.efforts, [agent()]: e } })} agents={newAgents()} onAgent={h => keep({ agent: h })} />
    </>
  )
}

export function ModePill(p: { mode: string; agent: string; onPick: (id: string) => void }) {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const label = () => MODES.find(m => m.id === p.mode)?.label ?? p.mode
  return (
    <>
      <Button ref={at} kind="bar" class={`round ${p.mode === "bypassPermissions" ? "warm" : "dim"}`} label={`Permission mode: ${label()}`} onClick={() => setOpen(true)}><Icon name={MODE_ICON[p.mode] ?? "Ask"} size={20} /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Permission mode">
        <For each={MODES.filter(m => p.agent !== "antigravity" || m.id !== "auto")}>{m => <MenuItem icon={MODE_ICON[m.id]} text={m.label} on={m.id === p.mode} onPick={() => { setOpen(false); if (m.id !== p.mode) p.onPick(m.id) }} />}</For>
      </Popup>
    </>
  )
}

/** The bars show the place of the level among those of the model. */
function Effort(p: { level: string; levels: string[] }) {
  const n = () => { const all = p.levels.filter(l => l !== "default"); return Math.ceil((5 * (all.indexOf(p.level) + 1)) / all.length) || 0 }
  return <Show when={p.level !== "default" && look.effort !== "Hidden"}><Show when={look.effort === "Bars" && n() > 0} fallback={<small class="tag">{p.level}</small>}><svg class="effort" width="16" height="16" viewBox="0 0 16 16" aria-hidden="true"><For each={[1, 2, 3, 4, 5]}>{i => <rect x={(i - 1) * 3.2} y={16 - i * 3.2} width="2.2" height={i * 3.2} rx="1" classList={{ on: i <= n(), top: n() === 5 }} />}</For></svg></Show></Show>
}

export function ModelPill(p: { agent: string; model: string | null; name: string; effort: string | null; levels?: string[]; onModel: (id: string) => void; onEffort: (level: string) => void; agents?: string[]; onAgent?: (h: string) => void }) {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  let at!: HTMLButtonElement
  const list = () => data.models[p.agent]
  /** What the session itself says, else the list of its agent. */
  const levels = () => p.levels ?? effortsFor(list(), p.model)
  createEffect(() => { if (open()) setQ("") })
  createEffect(on(() => (open() || p.effort ? p.agent : null), agent => { if (agent) needModels(agent) }))
  const groups = createMemo(() => {
    const words = q().toLowerCase().split(/\s+/).filter(Boolean), out = new Map<string, NonNullable<ReturnType<typeof list>>["list"]>()
    for (const m of list()?.list ?? []) if (m.usable && words.every(w => `${m.name} ${m.id} ${m.group}`.toLowerCase().includes(w))) out.set(m.group ?? "", [...(out.get(m.group ?? "") ?? []), m])
    return [...out]
  })
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => setOpen(true)} aria-label={`Model: ${p.name}`}><Mark agent={p.agent} size={16} /><Swap text={p.name} /><Show when={p.effort}><Effort level={p.effort!} levels={levels()} /></Show></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Model and effort" width={340}>
        <Show when={p.agents}><div class="agents"><For each={p.agents}>{h => <button type="button" class="agent" aria-pressed={h === p.agent} onClick={() => p.onAgent!(h)}><Mark agent={h} size={16} />{agentName(h)}</button>}</For></div></Show>
        <Show when={(list()?.list.length ?? 0) > 8}><label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search models" autofocus /></label></Show>
        <div class="models">
          <Show when={list()} fallback={<p class="note"><span class="spin" /> Asking the phone…</p>}>
            <For each={groups()} fallback={<p class="note">{list()?.list.length ? "No such model." : `${agentName(p.agent)} shows its models after its first chat.`}</p>}>{([group, models]) => (
              <><Show when={group}><h3>{group}</h3></Show><For each={models}>{m => <MenuItem text={modelName(m.name)} detail={m.note} on={m.id === p.model} onPick={() => { setOpen(false); if (m.id !== p.model) p.onModel(m.id) }} />}</For></>
            )}</For>
          </Show>
        </div>
        <Show when={levels().length > 1}><div class="efforts" role="radiogroup" aria-label="Effort"><For each={levels()}>{e => <button type="button" role="radio" aria-checked={e === (p.effort ?? "default")} onClick={() => p.onEffort(e)}>{e}</button>}</For></div></Show>
      </Popup>
    </>
  )
}
