// Settings (Screens.kt, AgentTools.kt, McpSettings.kt): PC split board with Look, Chats, Agent Tools, Claude Code, Antigravity.
import { sound, turnSound } from "./notice"
import { For, type JSX, Show, createEffect, createMemo, createSignal, on } from "solid-js"
import { createStore, reconcile } from "solid-js/store"
import { LOOKS, MOTION } from "./gen"
import { LookSection } from "./look"
import { Page } from "./page"
import { look } from "./prefs"
import { data, link, needModels, send, setToast } from "./state"
import { Button, Dialog, Fold, Icon, Mark, Switch, enter, move } from "./ui"
import { modelName, uiTitle } from "./words"
import "./settings.css"

type SectionId = "look" | "chats" | "tools" | "claude" | "antigravity"
type What = "chat" | "tool" | "agent"

export interface ChatPrefs { checkpoints: boolean; stepLimit: number; guard: boolean; askMinutes: number }
export interface ToolPref { id: string; on: boolean }
export interface AgentCfg { supported: boolean; values?: Record<string, string | boolean | null | undefined>; options?: Record<string, string[]> }
export interface SettingsState { chat: ChatPrefs; tools: ToolPref[]; agents: { claude?: AgentCfg; antigravity?: AgentCfg } }

interface Pending { id: number; value: unknown; wait: boolean; timer: number }

const WAIT_MS = 25_000
const CONFIRM_MS = 120_000
const MODELS_SHORT = 12

const STEP_LIMITS: [number, string][] = [[0, "Off"], [50, "50"], [100, "100"], [200, "200"]]
const SUBAGENT_TIMEOUTS: [number, string][] = [[0, "Off"], [2, "2 min"], [5, "5 min"], [10, "10 min"]]
const CLAUDE_THEMES = ["auto", "dark", "light", "dark-daltonized", "light-daltonized", "dark-ansi", "light-ansi"]
const CLAUDE_EFFORTS = ["low", "medium", "high", "xhigh"]
const AGY_QUEUED = ["queue", "send-immediately"]

/** Allowed keys only (REMOTE-SETTINGS.md). Nothing else is shown or sent. */
const AGENT_KEYS = {
  claude: ["autoMemoryEnabled", "theme", "effortLevel", "model"] as const,
  antigravity: ["model", "queuedMessages", "showTips"] as const,
}
const CONFIG_TITLES: Record<string, string> = {
  autoMemoryEnabled: "Auto memory",
  theme: "Theme",
  effortLevel: "Effort level",
  model: "Model in the terminal",
  queuedMessages: "Queued messages",
  showTips: "Show tips",
}

/** Material Icons Round (Apache 2.0) used in AgentTools.kt and Screens.kt that are not in gen.ts. */
const MAT_ROUND: Record<string, string> = {
  Extension: "M20.5 11H19V7c0-1.1-.9-2-2-2h-4V3.5C13 2.12 11.88 1 10.5 1S8 2.12 8 3.5V5H4c-1.1 0-1.99.9-1.99 2v3.8H3.5c1.49 0 2.7 1.21 2.7 2.7s-1.21 2.7-2.7 2.7H2V20c0 1.1.9 2 2 2h3.8v-1.5c0-1.49 1.21-2.7 2.7-2.7s2.7 1.21 2.7 2.7V22H17c1.1 0 2-.9 2-2v-4h1.5c1.38 0 2.5-1.12 2.5-2.5S21.88 11 20.5 11z",
  Notifications: "M12 22c1.1 0 2-.9 2-2h-4c0 1.1.9 2 2 2zm6-6v-5c0-3.07-1.63-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.64 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z",
  ContentPaste: "M19 2h-4.18C14.4.84 13.3 0 12 0S9.6.84 9.18 2H5c-1.1 0-2 .9-2 2v16c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-7 0c.55 0 1 .45 1 1s-.45 1-1 1-1-.45-1-1 .45-1 1-1zm6 18H6c-.55 0-1-.45-1-1V5c0-.55.45-1 1-1h1v1c0 1.1.9 2 2 2h6c1.1 0 2-.9 2-2V4h1c.55 0 1 .45 1 1v14c0 .55-.45 1-1 1z",
  BatteryFull: "M15.67 4H14V3c0-.55-.45-1-1-1h-2c-.55 0-1 .45-1 1v1H8.33C7.6 4 7 4.6 7 5.33v15.33C7 21.4 7.6 22 8.33 22h7.33c.74 0 1.34-.6 1.34-1.33V5.33C17 4.6 16.4 4 15.67 4z",
  LocationOn: "M12 2C8.13 2 5 5.13 5 9c0 4.17 4.42 9.92 6.24 12.11.4.48 1.13.48 1.53 0C14.58 18.92 19 13.17 19 9c0-3.87-3.13-7-7-7zm0 9.5c-1.38 0-2.5-1.12-2.5-2.5s1.12-2.5 2.5-2.5 2.5 1.12 2.5 2.5-1.12 2.5-2.5 2.5z",
  Share: "M18 16.08c-.76 0-1.44.3-1.96.77L8.91 12.7c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.05-4.11c.54.5 1.25.81 2.04.81 1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3c0 .24.04.47.09.7L8.04 9.81C7.5 9.31 6.79 9 6 9c-1.66 0-3 1.34-3 3s1.34 3 3 3c.79 0 1.5-.31 2.04-.81l7.12 4.16c-.05.21-.08.43-.08.65 0 1.61 1.31 2.92 2.92 2.92s2.92-1.31 2.92-2.92-1.31-2.92-2.92-2.92z",
  TouchApp: "M8.79 9.24V5.5c0-1.38 1.12-2.5 2.5-2.5s2.5 1.12 2.5 2.5v3.74c1.21-.81 2-2.18 2-3.74 0-2.49-2.01-4.5-4.5-4.5s-4.5 2.01-4.5 4.5c0 1.56.79 2.93 2 3.74zm5.5 2.47c-.28-.14-.58-.21-.89-.21h-.61v-6c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v10.74l-3.44-.72c-.37-.08-.76.04-1.03.31-.43.44-.43 1.14 0 1.58l4.01 4.01c.38.37.89.58 1.42.58h6.1c1 0 1.84-.73 1.98-1.72l.63-4.47c.12-.85-.32-1.69-1.09-2.07l-4.08-2.03z",
}

function MatIcon(p: { name: string; size?: number; class?: string }) {
  const s = () => p.size ?? 22
  return (
    <Show when={MAT_ROUND[p.name]} fallback={<Icon name={p.name} size={s()} class={p.class} />}>
      {d => <svg class={`icon ${p.class ?? ""}`} width={s()} height={s()} viewBox="0 0 24 24" aria-hidden="true"><path d={d()} fill="currentColor" stroke="none" /></svg>}
    </Show>
  )
}

/** groupLook in AgentTools.kt. */
function toolLook(id: string): { title: string; icon: string; info?: string } {
  switch (id) {
    case "alerts": return { title: "Alerts & questions", icon: "Notifications" }
    case "clipboard": return { title: "Clipboard", icon: "ContentPaste" }
    case "device": return { title: "Battery & network", icon: "BatteryFull" }
    case "location": return { title: "Location", icon: "LocationOn" }
    case "share": return { title: "Open, share, speak", icon: "Share" }
    case "agents": return { title: "Other agents", icon: "Helper", info: "An agent can hand part of its work to another agent. That work counts against the plan of the other agent." }
    case "delegate-subagents": return { title: "Subagents in Delegates", icon: "Helper", info: "Allow a delegated agent to start its own subagents or further delegates. Off by default." }
    case "apps": return { title: "Control apps", icon: "TouchApp", info: "Agents can open, tap and read apps on this phone, to test what they build. It needs Always-on ADB." }
    case "servers": return { title: "Servers", icon: "Servers" }
    case "browser": return { title: "Browser", icon: "Globe" }
    case "keys": return { title: "Keys", icon: "Key" }
    default: return { title: id, icon: "Extension" }
  }
}

// ---- state shared across mounts (fed by handle() in state.ts)

let seq = 0
const [loaded, setLoaded] = createSignal(false)
const [state, setState] = createStore<SettingsState>({
  chat: { checkpoints: true, stepLimit: 0, guard: true, askMinutes: 0 },
  tools: [],
  agents: {},
})
const [pending, setPending] = createStore<Record<string, Pending | undefined>>({})
const byId = new Map<number, { slot: string; what: What; key: string; harness?: "claude" | "antigravity"; value: unknown }>()

const slotOf = (what: What, key: string, harness?: string) => (what === "agent" ? `agent:${harness}:${key}` : `${what}:${key}`)

function clearSlot(slot: string) {
  const p = pending[slot]
  if (!p) return
  clearTimeout(p.timer)
  byId.delete(p.id)
  setPending(slot, undefined)
}

function clearAllPending(why?: string) {
  let hadWait = false
  for (const [id, meta] of [...byId.entries()]) {
    const p = pending[meta.slot]
    if (p?.wait) hadWait = true
    if (p) clearTimeout(p.timer)
    byId.delete(id)
    setPending(meta.slot, undefined)
  }
  if (why && hadWait) setToast({ text: why, error: true })
}

function commitValue(what: What, key: string, value: unknown, harness?: "claude" | "antigravity") {
  if (what === "chat") {
    setState("chat", key as keyof ChatPrefs, value as never)
  } else if (what === "tool") {
    const i = state.tools.findIndex(t => t.id === key)
    if (i >= 0) setState("tools", i, "on", !!value)
  } else if (harness && state.agents[harness]) {
    if (!state.agents[harness]!.values) setState("agents", harness, "values", {})
    setState("agents", harness, "values", key, value as string | boolean | null)
  }
}

export function take(m: any) {
  if (m.t === "settings") {
    const next: SettingsState = {
      chat: {
        checkpoints: m.chat?.checkpoints === true,
        stepLimit: Number(m.chat?.stepLimit) || 0,
        guard: m.chat?.guard === true,
        askMinutes: Number(m.chat?.askMinutes) || 0,
      },
      tools: Array.isArray(m.tools) ? m.tools.map((x: any) => ({ id: String(x.id), on: !!x.on })) : [],
      agents: {},
    }
    for (const h of ["claude", "antigravity"] as const) {
      const a = m.agents?.[h]
      if (!a) continue
      const values: Record<string, string | boolean | null | undefined> = {}
      for (const k of AGENT_KEYS[h]) {
        if (a.values && k in a.values) values[k] = a.values[k]
      }
      const options: Record<string, string[]> = {}
      if (a.options) {
        for (const k of AGENT_KEYS[h]) {
          if (Array.isArray(a.options[k])) options[k] = a.options[k].map(String)
        }
      }
      next.agents[h] = { supported: !!a.supported, values, options }
    }
    setState(reconcile(next))
    setLoaded(true)
    return
  }
  if (m.t === "settings-res") {
    const meta = byId.get(m.id)
    if (!meta) return
    const p = pending[meta.slot]
    if (!p || p.id !== m.id) return
    if (m.wait) {
      clearTimeout(p.timer)
      const timer = window.setTimeout(() => { clearSlot(meta.slot); setToast({ text: "The phone did not answer.", error: true }) }, CONFIRM_MS)
      setPending(meta.slot, { ...p, wait: true, timer })
      return
    }
    clearSlot(meta.slot)
    if (m.ok) commitValue(meta.what, meta.key, meta.value, meta.harness)
    else setToast({ text: m.error || "Could not change that setting.", error: true })
  }
}

function sendSet(what: What, key: string, value: unknown, harness?: "claude" | "antigravity") {
  const slot = slotOf(what, key, harness)
  clearSlot(slot)
  const id = ++seq
  const timer = window.setTimeout(() => { clearSlot(slot); setToast({ text: "The phone did not answer.", error: true }) }, WAIT_MS)
  byId.set(id, { slot, what, key, harness, value })
  setPending(slot, { id, value, wait: false, timer })
  const payload: Record<string, unknown> = { id, what, key, value }
  if (what === "agent" && harness) payload.harness = harness
  if (!send("settings-set", payload)) {
    clearSlot(slot)
    setToast({ text: "The phone is not connected.", error: true })
  }
}

// ---- shared UI pieces

function InfoButton(p: { title: string; info: string }) {
  const [open, setOpen] = createSignal(false)
  return (
    <>
      <button type="button" class="st-info-btn" aria-label={`About ${uiTitle(p.title)}`} title={`About ${uiTitle(p.title)}`} onClick={e => { e.stopPropagation(); setOpen(true) }}>
        <Icon name="Info" size={18} />
      </button>
      <Show when={open()}>
        <Dialog title={uiTitle(p.title)} onClose={() => setOpen(false)} buttons={<Button kind="main" onClick={() => setOpen(false)}>Got It</Button>}>
          <p>{p.info}</p>
        </Dialog>
      </Show>
    </>
  )
}

function ToggleRow(p: {
  icon?: string
  title: string
  info?: string
  detail?: string
  on: boolean
  pending?: Pending
  onChange: (on: boolean) => void
}) {
  const shown = () => (p.pending ? !!p.pending.value : p.on)
  return (
    <div class="set-row">
      <Show when={p.icon}><MatIcon name={p.icon!} size={22} class="dim" /></Show>
      <span class="grow">
        <span class="st-title-line">
          <b>{uiTitle(p.title)}</b>
          <Show when={p.info}><InfoButton title={p.title} info={p.info!} /></Show>
        </span>
        <Show when={p.pending?.wait} fallback={<Show when={p.detail}><small class="st-detail">{p.detail}</small></Show>}>
          <small class="st-wait"><span class="spin" />Confirm on your phone</small>
        </Show>
      </span>
      <Switch label={uiTitle(p.title)} on={shown()} disabled={!!p.pending} onChange={p.onChange} />
    </div>
  )
}

function SegmentRow<T extends string | number>(p: {
  icon?: string
  title: string
  detail?: string
  options: [T, string][]
  value: T
  pending?: Pending
  onPick: (v: T) => void
}) {
  const shown = () => (p.pending ? (p.pending.value as T) : p.value)
  return (
    <div class="set-row">
      <Show when={p.icon}><MatIcon name={p.icon!} size={22} class="dim" /></Show>
      <span class="grow">
        <b>{uiTitle(p.title)}</b>
        <Show when={p.pending?.wait} fallback={<Show when={p.detail}><small class="st-detail">{p.detail}</small></Show>}>
          <small class="st-wait"><span class="spin" />Confirm on your phone</small>
        </Show>
      </span>
      <div class="segments" role="radiogroup" aria-label={uiTitle(p.title)}>
        <For each={p.options}>{([val, label]) => (
          <button type="button" role="radio" aria-checked={val === shown()} disabled={!!p.pending} onClick={() => { if (val !== p.value) p.onPick(val) }}>{label}</button>
        )}</For>
      </div>
    </div>
  )
}

/** PickListRow in McpSettings.kt: expandable choice row with check mark, search when >10, Show All when >12. */
function PickListRow(p: {
  icon?: string
  title: string
  options: [string | null, string][]
  picked: string | null
  pending?: Pending
  onPick: (v: string | null) => void
}) {
  const [open, setOpen] = createSignal(false)
  const [all, setAll] = createSignal(false)
  const [q, setQ] = createSignal("")
  const shown = () => (p.pending ? ((p.pending.value as string | null) ?? null) : p.picked)
  const currentLabel = () => p.options.find(([v]) => v === shown())?.[1] ?? "Default"
  const filtered = createMemo(() => {
    const query = q().trim().toLowerCase()
    return p.options.filter(([, label]) => !query || label.toLowerCase().includes(query))
  })
  const visible = createMemo(() => {
    const list = filtered()
    if (all() || q().trim() || list.length <= MODELS_SHORT + 1) return list
    return list.filter(([v], i) => i < MODELS_SHORT || v === shown())
  })
  return (
    <div>
      <button type="button" class="st-row-btn" aria-expanded={open()} disabled={!!p.pending} onClick={() => setOpen(!open())}>
        <Show when={p.icon}><MatIcon name={p.icon!} size={22} class="dim" /></Show>
        <span class="grow">
          <b>{uiTitle(p.title)}</b>
          <Show when={p.pending?.wait}><small class="st-wait"><span class="spin" />Confirm on your phone</small></Show>
        </span>
        <span class="st-row-val">{currentLabel()}</span>
        <Icon name="Down" size={18} class="turn" />
      </button>
      <Fold open={open()}>
        <div class="st-pick-body">
          <Show when={p.options.length > 10}>
            <div class="st-pick-search">
              <label class="search"><Icon name="Search" size={16} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} placeholder="Search" aria-label={`Search ${uiTitle(p.title)}`} /></label>
            </div>
          </Show>
          <div role="radiogroup" aria-label={uiTitle(p.title)}>
            <For each={visible()}>{([val, label]) => (
              <button type="button" class="st-pick-opt" role="radio" aria-checked={val === shown()} onClick={() => { if (val !== p.picked) p.onPick(val); setOpen(false) }}>
                <span class="grow">{label}</span>
                <Show when={val === shown()}><Icon name="Check" size={18} class="st-check" /></Show>
              </button>
            )}</For>
          </div>
          <Show when={visible().length < filtered().length}>
            <button type="button" class="st-pick-more" onClick={() => setAll(true)}>
              <Icon name="Down" size={16} />
              <span>Show All {filtered().length}</span>
            </button>
          </Show>
        </div>
      </Fold>
    </div>
  )
}

function TextRow(p: { title: string; value: string | null; pending?: Pending; onSave: (v: string | null) => void }) {
  const [open, setOpen] = createSignal(false)
  const [draft, setDraft] = createSignal("")
  const shown = () => (p.pending ? ((p.pending.value as string | null) ?? null) : p.value)
  const start = () => { setDraft(shown() ?? ""); setOpen(true) }
  const save = () => { const clean = draft().trim(); setOpen(false); const next = clean || null; if (next !== p.value) p.onSave(next) }
  return (
    <>
      <button type="button" class="st-row-btn" disabled={!!p.pending} onClick={start}>
        <span class="grow">
          <b>{uiTitle(p.title)}</b>
          <Show when={p.pending?.wait}><small class="st-wait"><span class="spin" />Confirm on your phone</small></Show>
        </span>
        <span class="st-row-val">{shown()?.trim() || "Default"}</span>
        <Icon name="Next" size={18} class="dim" />
      </button>
      <Show when={open()}>
        <Dialog
          title={uiTitle(p.title)}
          onClose={() => setOpen(false)}
          buttons={<><Button onClick={() => setOpen(false)}>Cancel</Button><Button kind="main" onClick={save}>Save</Button></>}
        >
          <input class="field" value={draft()} onInput={e => setDraft(e.currentTarget.value)} onKeyDown={e => { if (e.key === "Enter") save() }} placeholder="Empty uses the default" autofocus />
        </Dialog>
      </Show>
    </>
  )
}

function Skeleton(p: { rows: number }) {
  return (
    <div class="group st-card st-skel" aria-busy="true" aria-label="Loading settings">
      <For each={Array.from({ length: p.rows })}>{() => (
        <div class="st-skel-row"><span class="st-skel-icon" /><span class="st-skel-line" /><span class="st-skel-pill" /></div>
      )}</For>
    </div>
  )
}

// ---- section views

function ChatsSection() {
  return (
    <Show when={loaded()} fallback={<Skeleton rows={4} />}>
      <div class="group st-card">
        <ToggleRow
          icon="Lock"
          title="Protect other folders"
          info="In new chats the agent can change its own project, but not your other folders or phone storage. It stops accidents, not a program that tries to get out."
          on={state.chat.guard}
          pending={pending[slotOf("chat", "guard")]}
          onChange={v => sendSet("chat", "guard", v)}
        />
        <ToggleRow
          icon="Rewind"
          title="File checkpoints"
          info="mtty keeps copies of your files during a chat, so a rewind can bring them back. It works only in git folders, and copies stay for 14 days. When it is off, only the files that a command changed are kept, to show what changed."
          on={state.chat.checkpoints}
          pending={pending[slotOf("chat", "checkpoints")]}
          onChange={v => sendSet("chat", "checkpoints", v)}
        />
        <SegmentRow
          icon="Clock"
          title="Step limit"
          detail={(pending[slotOf("chat", "stepLimit")]?.value ?? state.chat.stepLimit) as number > 0 ? "Not in terminal chats." : undefined}
          options={STEP_LIMITS}
          value={state.chat.stepLimit}
          pending={pending[slotOf("chat", "stepLimit")]}
          onPick={v => sendSet("chat", "stepLimit", v)}
        />
        <SegmentRow
          icon="Clock"
          title="Auto-deny subagent requests"
          options={SUBAGENT_TIMEOUTS}
          value={state.chat.askMinutes}
          pending={pending[slotOf("chat", "askMinutes")]}
          onPick={v => sendSet("chat", "askMinutes", v)}
        />
      </div>
      {/* Of this browser alone: the phone has alerts of its own. */}
      <div class="group st-card st-apart"><ToggleRow icon="Volume" title="Sound in this browser" info="Two soft notes when a chat needs you or is done and you are not looking at it." on={sound()} onChange={turnSound} /></div>
    </Show>
  )
}

function ToolsSection() {
  return (
    <Show when={loaded()} fallback={<Skeleton rows={6} />}>
      <Show when={state.tools.length} fallback={<div class="group st-card"><p class="st-empty">No agent tools reported.</p></div>}>
        <div class="group st-card st-card-wide st-tools-grid">
          <For each={state.tools}>{t => {
            const meta = () => toolLook(t.id)
            return (
              <ToggleRow
                icon={meta().icon}
                title={meta().title}
                info={meta().info}
                on={t.on}
                pending={pending[slotOf("tool", t.id)]}
                onChange={v => sendSet("tool", t.id, v)}
              />
            )
          }}</For>
        </div>
      </Show>
    </Show>
  )
}

/** labelOf in AgentConfigPage (McpSettings.kt). */
function optionLabel(harness: "claude" | "antigravity", key: string, v: string): string {
  if (key !== "model") return v.replace(/-/g, " ").replace(/^./, c => c.toUpperCase())
  if (harness === "claude" && !v.includes("-")) return `${v.charAt(0).toUpperCase()}${v.slice(1)} (latest)`
  const found = data.models[harness]?.list.find(m => m.id === v)
  return found?.name || modelName(v) || v
}

function AgentSection(p: { harness: "claude" | "antigravity" }) {
  createEffect(() => { if (link() === "open") needModels(p.harness) })
  const cfg = () => state.agents[p.harness]
  const valueOf = (key: string) => cfg()?.values?.[key]
  const optionsFor = (key: string): string[] => {
    const fromServer = cfg()?.options?.[key]
    if (fromServer?.length) return fromServer
    if (key === "theme" && p.harness === "claude") return CLAUDE_THEMES
    if (key === "effortLevel" && p.harness === "claude") return CLAUDE_EFFORTS
    if (key === "queuedMessages" && p.harness === "antigravity") return AGY_QUEUED
    return []
  }
  const choiceList = (key: string): [string | null, string][] => {
    const raw = optionsFor(key)
    const cur = typeof valueOf(key) === "string" ? (valueOf(key) as string) : null
    const extra = cur && !raw.includes(cur) ? [cur] : []
    return [[null, "Default"], ...[...extra, ...raw].map(v => [v, optionLabel(p.harness, key, v)] as [string | null, string])]
  }
  const renderKey = (key: string): JSX.Element => {
    const title = CONFIG_TITLES[key] ?? key
    const slot = slotOf("agent", key, p.harness)
    if (key === "autoMemoryEnabled" || key === "showTips") {
      const raw = valueOf(key)
      const val = typeof raw === "boolean" ? raw : key === "autoMemoryEnabled"
      return (
        <ToggleRow
          title={title}
          detail={raw == null ? "Default" : undefined}
          on={val}
          pending={pending[slot]}
          onChange={v => sendSet("agent", key, v, p.harness)}
        />
      )
    }
    const cur = typeof valueOf(key) === "string" ? (valueOf(key) as string) : null
    const opts = optionsFor(key)
    if (opts.length) {
      return (
        <PickListRow
          title={title}
          options={choiceList(key)}
          picked={cur}
          pending={pending[slot]}
          onPick={v => sendSet("agent", key, v, p.harness)}
        />
      )
    }
    return (
      <TextRow
        title={title}
        value={cur}
        pending={pending[slot]}
        onSave={v => sendSet("agent", key, v, p.harness)}
      />
    )
  }
  return (
    <Show when={loaded() && cfg()} fallback={<Skeleton rows={AGENT_KEYS[p.harness].length} />}>
      <div class="group st-card">
        <For each={AGENT_KEYS[p.harness]}>{renderKey}</For>
      </div>
    </Show>
  )
}

// ---- page

function agentShown(h: "claude" | "antigravity"): boolean {
  if (!state.agents[h]?.supported) return false
  // When mttyd has sent the installed map, require the agent to be installed.
  if (Object.keys(data.installed).length > 0 && !data.installed[h]) return false
  return true
}

export default function SettingsPage(p: { menu: () => void; start?: SectionId }) {
  const [section, setSection] = createSignal<SectionId>(p.start ?? "look")
  let pane!: HTMLDivElement

  const ask = () => { if (link() === "open") send("settings") }
  createEffect(on(link, l => {
    if (l === "open") ask()
    else clearAllPending("The phone is not connected.")
  }))

  const sections = createMemo<{ id: SectionId; title: string; icon?: string; agent?: "claude" | "antigravity"; value?: string }[]>(() => {
    const themeLabel = LOOKS.theme.find(([k]) => k === look["theme.mode"])?.[1] ?? ""
    const list: { id: SectionId; title: string; icon?: string; agent?: "claude" | "antigravity"; value?: string }[] = [
      { id: "look", title: "Look", icon: "Look", value: themeLabel },
      { id: "chats", title: "Chats", icon: "Ask" },
      { id: "tools", title: uiTitle("Agent tools"), icon: "Extension" },
    ]
    if (agentShown("claude")) list.push({ id: "claude", title: "Claude Code", agent: "claude" })
    if (agentShown("antigravity")) list.push({ id: "antigravity", title: "Antigravity", agent: "antigravity" })
    return list
  })

  // Fall back to Look if an active agent section disappears (unsupported or removed).
  createEffect(() => {
    if (!sections().some(s => s.id === section())) setSection("look")
  })

  const current = createMemo(() => sections().find(s => s.id === section()) ?? sections()[0])

  const pickSection = (id: SectionId) => {
    if (id === section()) return
    setSection(id)
    if (pane) move(pane, [{ opacity: 0, transform: "translateY(6px)" }, { opacity: 1, transform: "none" }], MOTION.fade)
    if (window.innerWidth < 900) pane?.scrollIntoView({ behavior: "smooth", block: "start" })
  }

  return (
    <Page title="Settings" menu={p.menu} wide>
      <div class="st-page">
        <nav class="st-nav" aria-label="Settings sections">
          <div class="group">
            <For each={sections()}>{s => (
              <button type="button" class="st-nav-item" aria-current={s.id === current().id ? "page" : undefined} onClick={() => pickSection(s.id)}>
                <Show when={s.agent} fallback={<MatIcon name={s.icon!} size={22} />}>
                  <span class="st-mark"><Mark agent={s.agent!} size={20} /></span>
                </Show>
                <span class="grow">{s.title}</span>
                <Show when={s.value}><span class="st-nav-val">{s.value}</span></Show>
                <Icon name="Next" size={16} class="st-nav-chev" />
              </button>
            )}</For>
          </div>
        </nav>
        <div class="st-pane" ref={el => { pane = el; enter(el, [{ opacity: 0, transform: "translateY(6px)" }, { opacity: 1, transform: "none" }], "settle") }}>
          <Show when={current().id !== "look"}>
            <div class="st-head">
              <Show when={current().agent} fallback={<MatIcon name={current().icon!} size={20} />}>
                <span class="st-mark"><Mark agent={current().agent!} size={18} /></span>
              </Show>
              <h2>{current().title}</h2>
            </div>
          </Show>
          <Show when={current().id === "look"}><LookSection /></Show>
          <Show when={current().id === "chats"}><ChatsSection /></Show>
          <Show when={current().id === "tools"}><ToolsSection /></Show>
          <Show when={current().id === "claude"}><AgentSection harness="claude" /></Show>
          <Show when={current().id === "antigravity"}><AgentSection harness="antigravity" /></Show>
        </div>
      </div>
    </Page>
  )
}
