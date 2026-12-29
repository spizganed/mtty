// Settings (Screens.kt, AgentTools.kt, McpSettings.kt): PC split board with Look, Chats, Voice (of this browser alone), Agent Tools, Claude Code, Antigravity.
import { sound, turnSound } from "./notice"
import { For, type JSX, Show, Suspense, createEffect, createMemo, createSignal, lazy, on } from "solid-js"
import { createStore, reconcile } from "solid-js/store"
import { LOOKS, MOTION } from "./gen"
import { LookSection } from "./look"
import { Page } from "./page"
import { look } from "./prefs"
import { MatIcon, type Pending, PickListRow, SegmentRow, ToggleRow } from "./rows"
import { data, link, needModels, send, setToast } from "./state"
import { Button, Dialog, Icon, Mark, enter, move } from "./ui"
import { modelName, uiTitle } from "./words"
import "./settings.css"

/** The voice part is large: it loads with its first use. */
const VoiceSection = lazy(() => import("./voice/rows"))

type SectionId = "look" | "chats" | "voice" | "tools" | "claude" | "antigravity"
type What = "chat" | "tool" | "agent"

export interface ChatPrefs { checkpoints: boolean; stepLimit: number; guard: boolean; askMinutes: number }
export interface ToolPref { id: string; on: boolean }
export interface AgentCfg { supported: boolean; values?: Record<string, string | boolean | null | undefined>; options?: Record<string, string[]> }
export interface SettingsState { chat: ChatPrefs; tools: ToolPref[]; agents: { claude?: AgentCfg; antigravity?: AgentCfg } }


const WAIT_MS = 25_000
const CONFIRM_MS = 120_000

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
      { id: "voice", title: "Voice", icon: "Voice" },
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
          <Show when={current().id === "voice"}><Suspense><VoiceSection /></Suspense></Show>
          <Show when={current().id === "tools"}><ToolsSection /></Show>
          <Show when={current().id === "claude"}><AgentSection harness="claude" /></Show>
          <Show when={current().id === "antigravity"}><AgentSection harness="antigravity" /></Show>
        </div>
      </div>
    </Page>
  )
}
