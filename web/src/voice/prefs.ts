// What the user picked for voice in this browser (VoicePrefs.kt). The message box reads it before the voice part loads.
import { createStore } from "solid-js/store"

export type Patience = "fast" | "normal" | "calm"
/** The share of the normal wait (Patience in VoicePrefs.kt). */
export const PATIENCE: Record<Patience, number> = { fast: 0.8, normal: 1, calm: 1.4 }
/** The voice of the page that is not from Phonon. */
export const DOOSHA_ID = "doosha"
const NONE = { voice: "NbpkqMVS3CJeq2j8", micButton: true, modeButton: true, mic: null as string | null, filter: false, patience: "normal" as Patience, filler: true, headphones: false, volume: 100, lang: null as string | null }
export type VoicePrefs = typeof NONE
const KEY = "mtty.voice"
const read = (): VoicePrefs => { try { return { ...NONE, ...JSON.parse(localStorage.getItem(KEY) ?? "{}") } } catch { return { ...NONE } } }
const [prefs, setPrefs] = createStore(read())
export { prefs }
export function keep(part: Partial<VoicePrefs>) {
  setPrefs(part)
  try { localStorage.setItem(KEY, JSON.stringify(prefs)) } catch { /* it holds until the page closes */ }
}
