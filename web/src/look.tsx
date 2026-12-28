// How the page looks and how much a chat shows: the choices of Settings, Look in the app (Appearance.kt). They stay in this browser.
import { For, type JSX, createEffect, createRoot, createSignal } from "solid-js"
import { createStore } from "solid-js/store"
import { ACCENTS, CHAT_TEXT, GROUNDS } from "./gen"
import { Page } from "./page"

const START = { theme: "OLED", outlines: "On", accent: "", text: "Normal", replies: "Plain", steps: "Compact", words: "Plain words", thinking: "One row", effort: "Bars", width: "Normal", motion: "Normal" }
type Look = typeof START
const saved = () => { try { return JSON.parse(localStorage.getItem("mtty.look") ?? "{}") as Partial<Look> } catch { return {} } }
export const [look, set] = createStore<Look>({ ...START, ...saved() })
const pick = (f: Partial<Look>) => { set(f); localStorage.setItem("mtty.look", JSON.stringify(look)) }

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

const DARK = matchMedia("(prefers-color-scheme: dark)")
createRoot(() => {
  const [dark, setDark] = createSignal(DARK.matches)
  DARK.addEventListener("change", e => setDark(e.matches))
  createEffect(() => {
    const root = document.documentElement, theme = (look.theme === "System" ? (dark() ? "OLED" : "Light") : look.theme).toLowerCase() as keyof typeof GROUNDS
    root.dataset.theme = theme
    root.toggleAttribute("data-outlines", theme === "oled" && look.outlines === "On")
    for (const [name, ratio] of [["--accent", 3], ["--accent-text", 4.5]] as const) {
      if (look.accent) root.style.setProperty(name, readable(look.accent, GROUNDS[theme], ratio))
      else root.style.removeProperty(name)
    }
    root.style.setProperty("--chat-scale", String(CHAT_TEXT.find(([n]) => n === look.text)?.[1] ?? 1))
    root.toggleAttribute("data-bubbles", look.replies === "Bubble")
    root.toggleAttribute("data-wide", look.width === "Wide")
    root.toggleAttribute("data-calm", look.motion === "Calm")
  })
})

export function Choice(p: { title: string; list: readonly string[]; now: string; onPick: (v: string) => void }) {
  return (
    <div class="set-row"><span class="grow"><b>{p.title}</b></span>
      <div class="segments" role="radiogroup" aria-label={p.title}><For each={p.list}>{o => <button type="button" role="radio" aria-checked={o === p.now} onClick={() => p.onPick(o)}>{o}</button>}</For></div>
    </div>
  )
}

export default function LookPage(p: { menu: () => void }) {
  const row = (key: keyof Look, title: string, list: readonly string[]): JSX.Element => <Choice title={title} list={list} now={look[key]} onPick={v => pick({ [key]: v })} />
  /** A choice that the app names otherwise than it is stored: [stored, shown]. */
  const named = (key: keyof Look, title: string, list: [string, string][]): JSX.Element => <Choice title={title} list={list.map(x => x[1])} now={list.find(x => x[0] === look[key])?.[1] ?? list[0][1]} onPick={v => pick({ [key]: list.find(x => x[1] === v)![0] })} />
  return (
    <Page title="Look" menu={p.menu}>
      <h2>Colors</h2>
      <div class="group">
        {row("theme", "Theme", ["OLED", "Dark", "Light", "System"])}
        {(look.theme === "OLED" || look.theme === "System") && row("outlines", "Outlines", ["On", "Off"])}
        <div class="set-row"><span class="grow"><b>Accent</b></span>
          <div class="accents" role="radiogroup" aria-label="Accent"><For each={ACCENTS}>{([name, hex]) => <button type="button" role="radio" aria-label={name} title={name} aria-checked={look.accent === hex} style={hex ? { "--swatch": hex } : undefined} onClick={() => pick({ accent: hex })} />}</For></div>
        </div>
      </div>
      <h2>Text</h2>
      <div class="group">
        {row("text", "Chat text", CHAT_TEXT.map(([n]) => n))}
        {row("width", "Chat width", ["Normal", "Wide"])}
      </div>
      <h2>Chat</h2>
      <div class="group">
        {row("replies", "Replies", ["Plain", "Bubble"])}
        {row("steps", "Steps", ["Compact", "Full"])}
        {row("words", "Step names", ["Plain words", "Tool names"])}
        {named("thinking", "Collapse thinking", [["One row", "On"], ["Full", "Off"]])}
        {named("effort", "Effort style", [["Bars", "Ring"], ["Tag", "Tag"], ["Hidden", "Hidden"]])}
      </div>
      <div class="group apart">
        {named("motion", "Motion", [["Normal", "Full"], ["Calm", "Off"]])}
      </div>
    </Page>
  )
}
