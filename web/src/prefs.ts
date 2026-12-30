// The look: the choices of Settings, Look in the app, by the names of its prefs (AppTheme.look in Theme.kt). The phone and the page share
// them, until this browser gets its own.
import { createSignal } from "solid-js"
import { createStore } from "solid-js/store"

/** The defaults of the app, until the phone says more. */
const START = {
  detail: "Simple", "theme.mode": "Oled", "theme.softBlack": false, "theme.outlines": true, "theme.accent": 0, "chat.text": "Compact", ui_scale: 1, "chat.replyStyle": "Plain", "chat.ownBubble": true, "chat.toolSteps": "Compact", "chat.stepWords": "Plain",
  collapse_thinking: false, effort_style: "bars", effort_colors: "Parts", "chat.diffSummary": true, "chat.reviewChanges": false, "chat.speed": 1.4, motion: "Full",
}
export type Look = typeof START
const KEY = "mtty.look"
/** `shared`: the look of the phone, as it was last. `own`: the one of this browser, when it has one. */
let saved: { shared?: Partial<Look>; own?: Partial<Look> } = {}
try { saved = JSON.parse(localStorage.getItem(KEY) ?? "{}") ?? {} } catch { /* the defaults */ }
const known = (f: object = {}) => Object.fromEntries(Object.entries(f).filter(([k, v]) => k in START && typeof v === typeof START[k as keyof Look])) as Partial<Look>
const save = () => { try { localStorage.setItem(KEY, JSON.stringify(saved)) } catch { /* it holds until the page closes */ } }

export const [look, set] = createStore<Look>({ ...START, ...known(saved.own ?? saved.shared) })
export const [own, setOwn] = createSignal(!!saved.own)
let tell: (f: Partial<Look>) => void = () => {}
export const onPick = (f: typeof tell) => { tell = f }

export function takeLook(f: object) {
  saved.shared = { ...saved.shared, ...known(f) }
  save()
  if (!own()) set(saved.shared)
}
export function pick(f: Partial<Look>) {
  set(f)
  if (own()) saved.own = { ...look }
  else { saved.shared = { ...saved.shared, ...f }; tell(f) }
  save()
}
/** A look for this browser alone starts as the shared one. Off: the shared one is back. */
export function separate(on: boolean) {
  setOwn(on)
  if (on) saved.own = { ...look }
  else { delete saved.own; set({ ...START, ...saved.shared }) }
  save()
}
