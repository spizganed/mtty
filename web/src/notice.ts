// A chat needs the user or is done while they look elsewhere: a mark on the tab, and a sound when Settings has it on. Alerts of the system
// need https with a known certificate, which this page does not have.
import { createEffect, createRoot, createSignal, on } from "solid-js"
import { current, data, listed } from "./state"

const KEY = "mtty.sound"
const [sound, setSound] = createSignal((() => { try { return localStorage.getItem(KEY) === "1" } catch { return false } })())
export { sound }
export function turnSound(on: boolean) {
  setSound(on)
  try { localStorage.setItem(KEY, on ? "1" : "") } catch { /* it holds until the page closes */ }
  if (on) ring("needs")
}

let audio: AudioContext | undefined
/** Two soft notes: up when a chat needs the user, down when it is done. */
function ring(why: "needs" | "done") {
  audio ??= new AudioContext()
  void audio.resume()
  const at = audio.currentTime + 0.02
  for (const [i, hz] of (why === "needs" ? [660, 880] : [660, 495]).entries()) {
    const tone = audio.createOscillator(), level = audio.createGain(), from = at + i * 0.13
    tone.frequency.value = hz
    level.gain.setValueAtTime(0, from)
    level.gain.linearRampToValueAtTime(0.12, from + 0.015)
    level.gain.exponentialRampToValueAtTime(0.0001, from + 0.32)
    tone.connect(level).connect(audio.destination)
    tone.start(from)
    tone.stop(from + 0.34)
  }
}

const icon = document.querySelector<HTMLLinkElement>('link[rel="icon"]'), plain = icon?.href ?? ""
const DOT = encodeURIComponent('<circle cx="84" cy="24" r="22" fill="#F0B454" stroke="#000" stroke-width="6"/>')

createRoot(() => {
  const needs = () => data.sessions.filter(s => s.prompt).map(s => s.name)
  const done = () => data.sessions.filter(s => data.unread[s.name] && !s.prompt && !s.busy).map(s => s.name)
  createEffect(() => { if (icon) icon.href = needs().length || done().length ? plain.replace(/%3C\/svg%3E$/i, `${DOT}%3C/svg%3E`) : plain })
  // Only what is new since the list came: a reload is silent.
  createEffect(on(() => (listed() ? { needs: needs(), done: done() } : null), (now, was) => {
    if (!now || !was || !sound()) return
    const seen = (name: string) => name === current() && !document.hidden
    if (now.needs.some(n => !was.needs.includes(n) && !seen(n))) ring("needs")
    else if (now.done.some(n => !was.done.includes(n) && !seen(n))) ring("done")
  }))
})
