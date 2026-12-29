// The message box of a chat and of the home, with the files, the / commands, the permission mode and the model pill.
import { For, Show, createEffect, createMemo, createSignal, on, onCleanup, onMount } from "solid-js"
import { createStore } from "solid-js/store"
import { FolderPill, keep, newAgent, newAgents, newEffort, newMode, newModel, newModes, ownEffort, pick, startNew } from "./home"
import { look } from "./prefs"
import { back, current, data, image, needModels, say, send, session, setBack, upload, type Mode } from "./state"
import { Button, Icon, Mark, MenuItem, Popup, Swap, TOUCH, enter, focusSelf } from "./ui"
import { agentName, effortColor, effortParts, effortTag, effortText, effortsFor, modelName, OUTSIDE } from "./words"
import "./composer.css"

const MODE_ICON: Record<string, string> = { ask: "Ask", read: "Ask", edits: "Pen", plan: "Plan", full: "Free" }
export interface Attached { id: number; name: string; path?: string }
const IMAGE = /\.(png|jpe?g|gif|webp|bmp)$/i
/** The agents that can help with a message after "@" (HELPER_AGENTS in UiComposer.kt). */
const HELPERS = ["claude", "codex", "opencode", "antigravity", "pi", "pimono", "hermes"]
/** MODELS_SHORT in UiNewChat.kt. */
const MODELS_SHORT = 30
/** A model of the list is the one in use also under a longer id (`selected` in Picker.kt). */
const selected = (id: string, now: string | null) => !!now && (now === id || now.startsWith(`claude-${id}-`) || id.endsWith(`/${now}`))
let attached = 0

/** The field, the files and Send. `left` and `right`: the pills of the caller. `agent`: the one that gets the message, for "@". It takes files that are dropped anywhere on the page or pasted. */
export function Box(p: { draft: string; onDraft: (t: string) => void; files: Attached[]; onFiles: (f: (now: Attached[]) => Attached[], chat?: string) => void; chat?: string; agent?: string; placeholder: string; left: any; right?: any; onSend: () => void; stop?: boolean; onStop?: () => void; canSendEmpty?: boolean; commands?: { name: string; description: string }[] }) {
  let field!: HTMLTextAreaElement, pick!: HTMLInputElement
  const [over, setOver] = createSignal(false)
  const [at, setAt] = createSignal(0)
  const [hidden, setHidden] = createSignal(false)
  const sending = () => p.files.some(f => !f.path)
  const ready = () => !sending() && (!!p.draft.trim() || p.files.length > 0 || !!p.canSendEmpty)
  const [menu, setMenu] = createSignal(false)
  let plus!: HTMLButtonElement, list: HTMLDivElement | undefined
  /** The / commands of the chat, or the agents after "@": what the field shows, and what a pick makes of the draft. */
  const hints = createMemo(() => {
    if (hidden()) return []
    const q = p.draft.match(/^\/(\S*)$/)?.[1]?.toLowerCase()
    if (q !== undefined) return (p.commands ?? []).filter(c => c.name.toLowerCase().includes(q)).sort((a, b) => Number(b.name.startsWith(q)) - Number(a.name.startsWith(q))).map(c => ({ name: `/${c.name}`, about: c.description, text: `/${c.name} ` }))
    const at = p.draft.match(/(?:^|\s)@(\S*)$/)?.[1]
    return at === undefined ? [] : HELPERS.filter(a => a !== p.agent && data.installed[a] && agentName(a).replaceAll(" ", "").toLowerCase().startsWith(at.toLowerCase()))
      .map(a => ({ name: `@${agentName(a)}`, about: "", text: `${p.draft.slice(0, p.draft.length - at.length)}${agentName(a).replaceAll(" ", "")} ` }))
  })
  createEffect(on(at, i => list?.children[i]?.scrollIntoView({ block: "nearest" })))
  onMount(() => focusSelf(field))
  createEffect(on(() => p.draft, d => { setAt(0); if (!d.startsWith("/") && !d.includes("@")) setHidden(false); field.style.height = "0"; field.style.height = `${Math.min(field.scrollHeight, 220)}px` }))
  const add = (list: Iterable<File>) => {
    // The chat of the upload: another one can be on screen when it ends.
    const chat = p.chat
    for (const f of list) {
      // By id: the store gives a proxy back, which is never the object that went in.
      const item: Attached = { id: ++attached, name: f.name || "file" }
      p.onFiles(now => [...now, item], chat)
      void upload(f).then(path => p.onFiles(now => (path ? now.map(x => (x.id === item.id ? { ...item, path } : x)) : now.filter(x => x.id !== item.id)), chat))
    }
  }
  const go = () => { if (ready()) { p.onSend(); focusSelf(field) } }
  const use = (text: string) => { p.onDraft(text); focusSelf(field) }
  const stops = () => !!p.stop && !p.draft.trim() && !p.files.length
  /** Send shows when there is something to send or to stop (sendShown in UiComposer.kt). */
  const shown = () => stops() || !!p.draft.trim() || p.files.length > 0 || !!p.canSendEmpty
  const key = (e: KeyboardEvent) => {
    if (hints().length) {
      const n = hints().length
      if (e.key === "ArrowDown" || e.key === "ArrowUp") { e.preventDefault(); return void setAt((at() + (e.key === "ArrowDown" ? 1 : n - 1)) % n) }
      if (e.key === "Tab" || (e.key === "Enter" && !e.shiftKey && p.draft !== hints()[at()].text.trim())) { e.preventDefault(); return use(hints()[at()].text) }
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
        <div ref={list} class="hints co-hints" role="listbox" aria-label={p.draft.startsWith("/") ? "Commands" : "Agents"}><For each={hints()}>{(c, i) => <button type="button" role="option" aria-selected={i() === at()} onPointerDown={e => { e.preventDefault(); use(c.text) }}><b>{c.name}</b><span>{c.about}</span></button>}</For></div>
      </Show>
      <Show when={p.files.length}>
        <div class="files"><For each={p.files}>{f => <span class="chip" classList={{ "co-image": !!f.path && IMAGE.test(f.path) }} title={f.name} ref={el => enter(el, [{ opacity: 0, scale: 0.8 }, { opacity: 1, scale: 1 }], "settle")}><Show when={f.path} fallback={<span class="spin" />}><Show when={IMAGE.test(f.path!)} fallback={<><Icon name="File" size={16} />{f.name}</>}><img src={image(f.path!)} alt={f.name} /></Show></Show><Show when={!f.path}>{f.name}</Show><button type="button" aria-label={IMAGE.test(f.path ?? "") ? "Remove image" : `Remove ${f.name}`} onClick={() => p.onFiles(now => now.filter(x => x.id !== f.id))}><Icon name="Close" size={14} /></button></span>}</For></div>
      </Show>
      <textarea ref={field} rows="1" value={p.draft} placeholder={over() ? "Drop files here" : p.placeholder} aria-label="Message" onInput={e => p.onDraft(e.currentTarget.value)} onKeyDown={key}
        onPaste={e => { const f = e.clipboardData?.files; if (f?.length) { e.preventDefault(); add(f) } }} />
      <div class="composer-row">
        <input ref={pick} type="file" multiple hidden onChange={e => { add([...e.currentTarget.files!]); e.currentTarget.value = "" }} />
        <Button ref={plus} kind="bar" class="round dim" label={sending() ? "Attaching files" : "Attach"} onClick={() => (p.commands?.length ? setMenu(true) : pick.click())}><Icon name="Plus" size={22} /></Button>
        <Popup at={() => plus} open={menu()} onClose={() => setMenu(false)} label="Attach" width={200}>
          <MenuItem icon="File" text="Files" onPick={() => { setMenu(false); pick.click() }} />
          <MenuItem icon="Tools" text="Commands" onPick={() => { setMenu(false); setHidden(false); use("/") }} />
        </Popup>
        {p.left}
        <span class="grow" />
        {p.right}
        {/* The tap leaves the focus where it is: the keyboard of a phone stays up. */}
        <Button onPointerDown={e => e.preventDefault()} kind={stops() ? "stop" : "main"} class={`round send co-send${shown() ? "" : " co-off"}`} label={stops() ? "Stop" : "Send"} disabled={!stops() && !ready()}
          onClick={() => (stops() ? p.onStop?.() : go())}>
          <Show when={stops()} fallback={<Icon name="Send" size={20} />}><span class="stop-mark" /></Show>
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
  const mode = () => s()?.modes?.find(m => m.id === s()?.mode)
  const ready = () => !!s() && !s()!.external
  createEffect(on(back, b => { if (b) { setDrafts(b.chat, d => (d?.trim() ? `${d}\n${b.text}` : b.text)); setFiles(b.chat, f => [...(f ?? []), ...(b.files ?? []).map(path => ({ id: ++attached, name: path.split("/").pop()!.replace(/^[0-9a-f]{6}-/, ""), path }))]); setBack(null) } }))
  return (
    <>
    <Show when={!name()}><div class="pills"><FolderPill /></div></Show>
    <Box
      draft={drafts[key()] ?? ""} onDraft={t => setDrafts(key(), t)} files={files[key()] ?? []} chat={key()} agent={name() ? s()?.window : newAgent()} onFiles={(f, chat = key()) => setFiles(chat, f(files[chat] ?? []))}
      placeholder={!name() ? "Ask an agent…" : !s() ? "This chat ended on the phone" : s()!.external ? OUTSIDE : s()!.login ? "Sign in on the phone first" : data.commands[name()!]?.length ? "Type / for commands" : "Message…"}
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
        <Show when={name()} fallback={<ModelPill agent={newAgent()} model={newModel() ?? null} name={newModel() ? modelName(data.models[newAgent()]?.list.find(m => m.id === newModel())?.name ?? newModel()!) : agentName(newAgent())} effort={newEffort() ?? ownEffort() ?? null} own={ownEffort()}
          onModel={m => keep({ models: { ...pick.models, [newAgent()]: m } })} onEffort={e => keep({ efforts: { ...pick.efforts, [newAgent()]: e } })} agents={newAgents()} onAgent={h => keep({ agent: h })} />}>
          <Show when={s()}>
            <ModelPill agent={s()!.window} model={u()?.modelId ?? null} name={u()?.model ? modelName(u()!.model!) : agentName(s()!.window)} effort={u()?.effort ?? null} levels={u()?.efforts}
              onModel={m => send("model", { session: name(), model: m })} onEffort={e => send("effort", { session: name(), level: e })} />
          </Show>
        </Show>
      }
      right={
        <Show when={name()} fallback={<Show when={newModes().length}><ModePill mode={newMode() ?? newModes()[0].id} modes={newModes()} onPick={m => keep({ modes: { ...pick.modes, [newAgent()]: m } })} /></Show>}>
          <Show when={s() && mode()}><ModePill mode={s()!.mode!} modes={s()!.modes!} onPick={m => send("mode", { session: name(), mode: m })} /></Show>
        </Show>
      }
    />
    </>
  )
}

export function ModePill(p: { mode: string; modes: Mode[]; onPick: (id: string) => void }) {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const now = () => p.modes.find(m => m.id === p.mode)
  const label = () => now()?.name ?? p.mode
  return (
    <>
      <Button ref={at} kind="bar" class={`round co-mode co-${now()?.kind}`} label={`Permission mode: ${label()}`} onClick={() => setOpen(true)}><Icon name={MODE_ICON[now()?.kind ?? ""] ?? "Guard"} size={20} /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Permission mode">
        <For each={p.modes}>{m => <div class={`co-mode co-${m.kind}`}><MenuItem icon={MODE_ICON[m.kind] ?? "Guard"} text={m.name} on={m.id === p.mode} onPick={() => { setOpen(false); if (m.id !== p.mode) p.onPick(m.id) }} /></div>}</For>
      </Popup>
    </>
  )
}

/** The effort on the model button, as Settings, Look says: the words, or a ring with a part for each level of the model. */
function Effort(p: { level: string; levels: string[] }) {
  const ring = () => (look.effort_style === "bars" ? effortParts(p.level, p.levels) : null)
  return (
    <Show when={effortTag(p.level) && look.effort_style !== "hidden"}>
      <Show when={ring()} fallback={<small class="effort-text">{effortText(p.level)}</small>}>{r => <Ring full={r()[0]} parts={r()[1]} label={effortText(p.level)} />}</Show>
    </Show>
  )
}
/** effortColors in AgentParts.kt: the highest level is a rainbow. */
const effortStroke = (i: number, full: number, parts: number) => look.effort_colors === "Parts" || (full === parts && parts > 1) ? effortColor(i, parts)
  : look.effort_colors === "Level" ? effortColor(full - 1, parts) : `color-mix(in srgb, var(--accent) ${Math.round(45 + (55 * full) / parts)}%, transparent)`
/** EffortRing in UiKit.kt: the line of the icons, round ends, full from the top on. */
export function Ring(p: { full: number; parts: number; label: string }) {
  const W = 2.3, R = (24 - W) / 2, cap = (W / R) * (180 / Math.PI)
  const arc = (i: number) => {
    const gap = p.parts === 1 ? 0 : cap + 360 * 0.035, sweep = Math.min(359.9, Math.max(1, 360 / p.parts - gap))
    const from = -90 + gap / 2 + (i * 360) / p.parts
    const at = (deg: number) => `${12 + R * Math.cos((deg * Math.PI) / 180)} ${12 + R * Math.sin((deg * Math.PI) / 180)}`
    return `M${at(from)}A${R} ${R} 0 ${sweep > 180 ? 1 : 0} 1 ${at(from + sweep)}`
  }
  return (
    <svg class="effort" viewBox="0 0 24 24" role="img" aria-label={`Effort ${p.label}`} stroke-width={W}>
      <For each={Array.from({ length: p.parts }, (_, i) => i)}>{i => <path d={arc(i)} style={i < p.full ? { stroke: effortStroke(i, p.full, p.parts) } : undefined} />}</For>
    </svg>
  )
}

export function ModelPill(p: { agent: string; model: string | null; name: string; effort: string | null; levels?: string[]; own?: string; onModel: (id?: string) => void; onEffort: (level?: string) => void; agents?: string[]; onAgent?: (h: string) => void }) {
  const [open, setOpen] = createSignal(false)
  const [q, setQ] = createSignal("")
  const [all, setAll] = createSignal(false)
  let at!: HTMLButtonElement
  const list = () => data.models[p.agent]
  /** What the session itself says, else the list of its agent. */
  const levels = () => p.levels ?? effortsFor(list(), p.model)
  // New chat: "Default" only when nobody can tell which level that is. A running chat: the pick waits for Apply.
  const choices = () => (p.agents ? [...(p.own ? [] : ["Default"]), ...levels().filter(l => l !== "default")] : levels())
  const [want, setWant] = createSignal<string | null>(null)
  const now = () => (p.agents ? p.effort ?? "Default" : want() ?? p.effort ?? "default")
  const changed = () => !p.agents && now() !== (p.effort ?? "default")
  const title = () => (p.agent === "pi" || p.agent === "pimono" ? "Thinking" : p.agent === "opencode" || p.agent === "codex" ? "Reasoning" : "Effort")
  const pickLevel = (l: string) => (p.agents ? p.onEffort(l === "Default" || l === p.own ? undefined : l) : setWant(l))
  createEffect(() => { if (open()) { setQ(""); setWant(null); setAll(false) } })
  createEffect(on(() => (open() || p.effort ? p.agent : null), agent => { if (agent) needModels(agent) }))
  const hits = createMemo(() => {
    const words = q().toLowerCase().split(/\s+/).filter(Boolean)
    return (list()?.list ?? []).filter(m => m.usable !== false && words.every(w => `${m.name} ${m.id} ${m.group}`.toLowerCase().includes(w)))
  })
  /** Hundreds of models open slowly: the first ones and the picked one, all on a click or a search. */
  const cut = () => !all() && !q() && hits().length > MODELS_SHORT + 1
  const groups = createMemo(() => {
    const out = new Map<string, NonNullable<ReturnType<typeof list>>["list"]>()
    for (const m of cut() ? hits().filter((m, i) => i < MODELS_SHORT || selected(m.id, p.model)) : hits()) out.set(m.group ?? "", [...(out.get(m.group ?? "") ?? []), m])
    return [...out]
  })
  return (
    <>
      <Button ref={at} kind="pill" onClick={() => setOpen(true)} aria-label={`Model: ${p.name}`}><Mark agent={p.agent} size={16} /><Swap text={p.name} /><Show when={p.effort}><Effort level={p.effort!} levels={levels()} /></Show></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Model and agent" width={340}>
        <Show when={p.agents}><h3>Agent</h3><div class="agents"><For each={p.agents}>{h => <button type="button" class="agent" aria-pressed={h === p.agent} onClick={() => p.onAgent!(h)}><Mark agent={h} size={16} />{agentName(h)}</button>}</For></div></Show>
        <Show when={(list()?.list.length ?? 0) > 10}><label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search models" autofocus={!TOUCH} /></label></Show>
        <h3>Model</h3>
        <div class="models">
          <Show when={list()} fallback={<p class="note"><span class="spin" /> Loading</p>}>
            <Show when={p.agents && list()!.list.length && !q()}><MenuItem text="Default" detail="The model the agent picks" on={!p.model} onPick={() => { setOpen(false); p.onModel(undefined) }} /></Show>
            <For each={groups()} fallback={<Show when={!list()!.list.length}><p class="note">No model yet. Add a provider key in Settings.</p></Show>}>{([group, models]) => (
              <><Show when={group}><h3>{group}</h3></Show><For each={models}>{m => <MenuItem text={modelName(m.name)} detail={m.note} on={selected(m.id, p.model)} onPick={() => { setOpen(false); if (!selected(m.id, p.model)) p.onModel(m.id) }} />}</For></>
            )}</For>
            <Show when={cut()}><Button kind="row" onClick={() => setAll(true)}><Icon name="Down" size={20} />Show All {hits().length} Models</Button></Show>
          </Show>
        </div>
        <Show when={levels().length}>
          <h3>{title()}</h3>
          <div class="efforts" role="radiogroup" aria-label={title()}><For each={choices()}>{e => <button type="button" role="radio" aria-checked={e === now()} onClick={() => pickLevel(e)}>{e}</button>}</For></div>
          <Show when={changed()}>
            <Show when={p.agent === "claude" || p.agent.startsWith("claude_")}><p class="note">Next message re-reads the chat (uses more limit).</p></Show>
            <Button kind="row" onClick={() => { p.onEffort(now()); setOpen(false) }}><Icon name="Check" size={20} />Apply</Button>
          </Show>
        </Show>
      </Popup>
    </>
  )
}
