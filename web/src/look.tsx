// Settings, Look: the page of the app (Appearance.kt) with the same choices, and what they do to this page.
import { For, type JSX, Show, Suspense, createEffect, createMemo, createRoot, createSignal, lazy, onCleanup } from "solid-js"
import { createStore } from "solid-js/store"
import { RowView, blocksOf } from "./chat"
import { ModelPill, Ring } from "./composer"
import "./wide.css"
import { ACCENTS, CHAT_TEXT, GROUNDS, LOOKS, PREVIEW } from "./gen"
import { type Look, look, own, pick, separate } from "./prefs"
import type { Row } from "./state"
import { uiTitle } from "./words"
import { Fold, Icon, Swap, Switch, Wave, reduced, still } from "./ui"
import { InfoButton } from "./rows"

const SettingsPage = lazy(() => import("./settings"))

const rgb = (hex: string) => [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16))
const light = (c: number[]) => c.map(v => v / 255).map(v => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)).reduce((n, v, i) => n + v * [0.2126, 0.7152, 0.0722][i], 0)
/** The accent, moved toward white or black until it reads on the ground (`readable` in Theme.kt). */
function readable(accent: string, ground: string, ratio: number) {
  const from = rgb(accent), under = light(rgb(ground)), to = under < 0.5 ? 255 : 0
  let c = from
  for (let t = 0.05; t < 1.001; t += 0.05) {
    const l = light(c)
    if ((Math.max(l, under) + 0.05) / (Math.min(l, under) + 0.05) >= ratio) break
    c = from.map(v => v + (to - v) * t)
  }
  return `rgb(${c.map(Math.round).join(" ")})`
}


/** The accent is a color of Android: a signed number. 0 is the one of the theme. */
const hex = (argb: number) => `#${(argb & 0xffffff).toString(16).padStart(6, "0").toUpperCase()}`
const argb = (hex: string) => (hex ? (0xff000000 | parseInt(hex.slice(1), 16)) | 0 : 0)
/** The custom accent: a hue with the saturation and the lightness of the others (AccentRow). */
const HUE_S = 0.8, HUE_L = 0.7
const ofHue = (h: number) => `#${[0, 8, 4].map(n => { const k = (n + h / 30) % 12; return Math.round(255 * (HUE_L - HUE_S * Math.min(HUE_L, 1 - HUE_L) * Math.max(-1, Math.min(k - 3, 9 - k, 1)))).toString(16).padStart(2, "0") }).join("")}`
function hueOf(hex: string) {
  const [r, g, b] = rgb(hex), max = Math.max(r, g, b), d = max - Math.min(r, g, b)
  return d ? Math.round(60 * (max === r ? ((g - b) / d + 6) % 6 : max === g ? (b - r) / d + 2 : (r - g) / d + 4)) % 360 : 0
}

const DARK = matchMedia("(prefers-color-scheme: dark)")
createRoot(() => {
  const [dark, setDark] = createSignal(DARK.matches)
  DARK.addEventListener("change", e => setDark(e.matches))
  createEffect(() => {
    const root = document.documentElement, mode = look["theme.mode"], black = look["theme.softBlack"] ? "soft" : "oled"
    const theme: keyof typeof GROUNDS = mode === "Light" || (mode === "System" && !dark()) ? "light" : mode === "Dark" ? "dark" : black
    root.dataset.theme = theme
    root.toggleAttribute("data-outlines", theme === black && look["theme.outlines"])
    for (const [name, ratio] of [["--accent", 3], ["--accent-text", 4.5]] as const) {
      if (look["theme.accent"]) root.style.setProperty(name, readable(hex(look["theme.accent"]), GROUNDS[theme], ratio))
      else root.style.removeProperty(name)
    }
    root.style.setProperty("--chat-scale", String(CHAT_TEXT.find(([n]) => n === look["chat.text"])?.[1] ?? 1))
    // Also without a zoom of its own, a window of the PC keeps its height: 100dvh would grow with the zoom.
    root.style.setProperty("--zoom", String(look.ui_scale))
    root.style.zoom = String(look.ui_scale)
    root.toggleAttribute("data-bubbles", look["chat.replyStyle"] === "Bubble")
    root.toggleAttribute("data-less", reduced())
    root.toggleAttribute("data-still", still())
  })
})

export function Choice(p: { icon?: string; title: string; info?: string; list: readonly string[]; now: string; onPick: (v: string) => void }) {
  return (
    <div class="set-row"><Show when={p.icon}><Icon name={p.icon!} size={22} class="dim" /></Show><span class="grow"><span class="st-title-line"><b>{uiTitle(p.title)}</b><Show when={p.info}><InfoButton title={p.title} info={p.info!} /></Show></span></span>
      <div class="segments" role="radiogroup" aria-label={p.title}><For each={p.list}>{o => <button type="button" role="radio" aria-checked={o === p.now} onClick={() => p.onPick(o)}>{uiTitle(o)}</button>}</For></div>
    </div>
  )
}

type Of<T> = { [K in keyof Look]: Look[K] extends T ? K : never }[keyof Look]
export default function LookPage(p: { menu: () => void }) {
  return <Suspense><SettingsPage menu={p.menu} start="look" /></Suspense>
}

export function LookSection() {
  /** [stored, shown] of gen.ts, as an enum of the app. */
  const choice = (key: Of<string>, icon: string, title: string, list: [string, string][], more: (v: string) => Partial<Look> = () => ({}), info?: string): JSX.Element =>
    <Choice icon={icon} title={title} info={info} list={list.map(x => x[1])} now={list.find(x => x[0] === look[key])?.[1] ?? ""} onPick={v => { const id = list.find(x => x[1] === v)![0]; pick({ [key]: id, ...more(id) }) }} />
  const toggle = (key: Of<boolean>, icon: string, title: string, info?: string): JSX.Element =>
    <div class="set-row"><Icon name={icon} size={22} class="dim" /><span class="grow"><span class="st-title-line"><b>{uiTitle(title)}</b><Show when={info}><InfoButton title={title} info={info!} /></Show></span></span><Switch label={title} on={look[key]} onChange={on => pick({ [key]: on })} /></div>
  const black = () => look["theme.mode"] === "Oled" || look["theme.mode"] === "System"
  const scale = () => LOOKS.scale.find(([k]) => Math.abs(Number(k) - look.ui_scale) < 0.005)?.[1] ?? ""
  return (
    <div class="look-wrap">
      <div class="look">
        <Preview />
        <div class="look-rows">
          <div class="group"><div class="set-row"><Icon name="Globe" size={22} class="dim" /><span class="grow"><b>Separate Look for This Browser</b></span><Switch label="Separate look for this browser" on={own()} onChange={separate} /></div></div>
          <div class="group apart">
            {choice("detail", "Detail", "Chat detail", LOOKS.detail, d => ({ collapse_thinking: d === "Simple", "chat.toolSteps": d === "Simple" ? "Compact" : "Full", "chat.stepWords": d === "Simple" ? "Plain" : "Tools" }), "Simple hides thinking and describes steps in plain words. Detailed shows each step and tool name. You can still change each option below.")}
          </div>
          <div class="look-sec">
            <h2>Colors</h2>
            <div class="group">
              {choice("theme.mode", "Contrast", "Theme", LOOKS.theme)}
              <Fold open={black()}>{toggle("theme.softBlack", "SoftBlack", "Soft black", "Uses near-black instead of pure black so text does not smear while scrolling on OLED screens.")}{toggle("theme.outlines", "Outlines", "Outline-only cards", "Removes the gray fill behind cards and menus, leaving only their border on the black background.")}</Fold>
              <Accent />
            </div>
          </div>
          <div class="look-sec">
            <h2>Text</h2>
            <div class="group">
              {choice("chat.text", "TextSize", "Chat text size", LOOKS.text)}
              <Choice icon="Zoom" title="App size" info="Scales buttons, icons, and text across the whole app." list={LOOKS.scale.map(x => x[1])} now={scale()} onPick={v => pick({ ui_scale: Number(LOOKS.scale.find(x => x[1] === v)![0]) })} />
            </div>
          </div>
          <div class="look-sec look-sec-chat">
            <h2>Chat</h2>
            <div class="group">
              {toggle("chat.ownBubble", "Chat", "Bubbles for my messages", "Puts your messages in an outlined bubble. Turn off for plain text in your accent color.")}
              <div class="set-row"><Icon name="Chat" size={22} class="dim" /><span class="grow"><span class="st-title-line"><b>{uiTitle("Bubbles for agent replies")}</b><InfoButton title="Bubbles for agent replies" info="Puts the agent's replies in an outlined card. Turn off for plain text." /></span></span><Switch label="Bubbles for agent replies" on={look["chat.replyStyle"] === "Bubble"} onChange={on => pick({ "chat.replyStyle": on ? "Bubble" : "Plain" })} /></div>
              {choice("chat.toolSteps", "Steps", "Agent steps", LOOKS.steps, undefined, "Grouped combines a run of steps into one summary card. Every step shows each action on its own row.")}
              {choice("chat.stepWords", "TextFields", "Step labels", LOOKS.words, undefined, "Plain words describe what happened, like \"Edited 2 files\". Tool names show the raw commands the agent called.")}
              {toggle("collapse_thinking", "Mind", "Hide thinking", "Folds the agent's thinking behind one row. Tap the row whenever you want to read it.")}
              {choice("effort_style", "Effort", "Effort badge", [...LOOKS.effort].sort((a, b) => Number(b[0] === "bars") - Number(a[0] === "bars")), undefined, "How the model button shows the agent's thinking effort: a ring, a word like High, or nothing.")}
              {toggle("chat.diffSummary", "Difference", "Changed files", "Shows a summary of edited files at the end of each turn.")}
              <Fold open={look.effort_style === "bars"}>
                {choice("effort_colors", "Palette", "Ring colors", LOOKS.effortColors, undefined, "Colors each slice of the effort ring on its own, the whole ring by level, or in your accent color.")}
                <div class="rings"><For each={[1, 2, 3, 4, 5, 6]}>{n => <Ring full={n} parts={6} label={String(n)} />}</For></div>
              </Fold>
              <Fold open={look["chat.diffSummary"]}>{toggle("chat.reviewChanges", "Checklist", "Review changes", "Adds Keep and Undo buttons to each change so you can review edits one by one.")}</Fold>
              <div class="look-chat-wide"><Speed /></div>
            </div>
          </div>
          <div class="group apart look-sec-motion">{choice("motion", "Motion", "Motion", LOOKS.motion, undefined, "Full plays all animations. Less keeps only simple fades. Off turns animations off.")}</div>
        </div>
      </div>
    </div>
  )
}

/** A slider shows its value while it moves, and gives it to the phone when it is let go. */
function Speed() {
  const [now, setNow] = createSignal<number | null>(null)
  const at = () => now() ?? look["chat.speed"]
  return (
    <div class="set-row slide"><Icon name="Speed" size={22} class="dim" /><span class="grow"><b>Reply Speed</b></span><small>{at().toFixed(1)}x</small>
      <input type="range" min="0.8" max="2.5" step="0.1" aria-label="Reply speed" value={at()} onInput={e => setNow(e.currentTarget.valueAsNumber)} onChange={e => { pick({ "chat.speed": e.currentTarget.valueAsNumber }); setNow(null) }} />
    </div>
  )
}

function Accent() {
  const custom = () => !ACCENTS.some(([, h]) => argb(h) === look["theme.accent"])
  const [now, setNow] = createSignal<number | null>(null)
  const hue = () => now() ?? hueOf(custom() ? hex(look["theme.accent"]) : ACCENTS[1][1])
  return (
    <div>
      <div class="set-row accent-row"><Icon name="Look" size={22} class="dim" /><span class="grow"><b>Accent Color</b></span><small><Swap text={custom() ? "Custom" : ACCENTS.find(([, h]) => argb(h) === look["theme.accent"])![0]} /></small>
        <div class="accents" role="radiogroup" aria-label="Accent color">
          <For each={ACCENTS}>{([name, hex]) => <button type="button" role="radio" aria-label={name} title={name} aria-checked={look["theme.accent"] === argb(hex)} style={hex ? { "--swatch": hex } : undefined} onClick={() => pick({ "theme.accent": argb(hex) })} />}</For>
          <button type="button" role="radio" class="rainbow" aria-label="Custom color" title="Custom color" aria-checked={custom()} onClick={() => pick({ "theme.accent": argb(ofHue(hue())) })} />
        </div>
      </div>
      <Fold open={custom()}><div class="set-row slide"><input type="range" class="hue" min="0" max="359" aria-label="Hue" value={hue()} style={{ "--swatch": ofHue(hue()) }} onInput={e => setNow(e.currentTarget.valueAsNumber)} onChange={e => { pick({ "theme.accent": argb(ofHue(e.currentTarget.valueAsNumber)) }); setNow(null) }} /></div></Fold>
    </div>
  )
}

/** The chat of the page itself with the made-up turn of the app (LookPreview): it plays once, then the agent stays at work. */
function Preview() {
  const last = 2 + 2 * PREVIEW.calls.length + 2
  const [rows, set] = createStore<Row[]>([])
  const row = (id: string, f: Partial<Row>) => ({ key: `look-${id}`, id: `look-${id}`, ...f }) as Row
  let at = 0
  const step = () => {
    at++
    const call = Math.floor((at - 3) / 2), i = 2 + call
    if (at === 1) set(0, row("u1", { kind: "user", text: PREVIEW.user }))
    else if (at === 2) set(1, row("t1", { kind: "thinking", text: PREVIEW.thinking }))
    else if (call < PREVIEW.calls.length) { if (at % 2) set(i, row(`c${call}`, { kind: "tool", name: PREVIEW.calls[call].name, input: PREVIEW.calls[call].input })); else set(i, { result: PREVIEW.calls[call].result, end: 1 }) }
    else if (at === last) set(2 + PREVIEW.calls.length, row("r1", { kind: "reply", text: PREVIEW.reply }))
  }
  step()
  if (still()) while (at < last) step()
  const timer = setInterval(() => (at < last ? step() : clearInterval(timer)), PREVIEW.pace)
  onCleanup(() => clearInterval(timer))
  const blocks = createMemo(() => blocksOf([...rows]))
  return (
    <div class="group look-chat" inert aria-hidden="true">
      <div class="rows"><div class="rows-in"><For each={[...blocks().keys()]}>{key => <RowView key={key} block={() => blocks().get(key)} />}</For><div class="working"><Wave size={22} /><span>Thinking</span></div></div></div>
      <div class="composer-row"><ModelPill agent="claude" model="Opus" name="Opus" effort="high" levels={["low", "medium", "high", "xhigh", "max"]} onModel={() => {}} onEffort={() => {}} /></div>
    </div>
  )
}
