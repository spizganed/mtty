// The shared parts: icons, marks, buttons, popups, folds, text that changes. Look and motion: docs/DESIGN.md and gen.css.
import { For, type JSX, Show, createEffect, createSignal, on, onCleanup, onMount, splitProps } from "solid-js"
import { Portal } from "solid-js/web"
import { ICONS, MARKS, RISE, SPRING } from "./gen"
import { look } from "./prefs"
import { ROUND } from "./round"

/** A phone or a tablet: a field that the page focuses by itself would open the keyboard, so only a tap on it does. */
export const TOUCH = matchMedia("(pointer: coarse)").matches
export const focusSelf = (el: { focus(): void } | null | undefined) => { if (!TOUCH) el?.focus() }

/** Icons that the app takes from the Material set, in the lines of our own. */
const EXTRA: Record<string, string[]> = {
  Menu: ["M4 9h16M4 15.5h9"], Back: ["M14.5 6.5L9 12l5.5 5.5"], Next: ["M9.5 6.5L15 12l-5.5 5.5"], Close: ["M6 6l12 12M18 6L6 18"], Plus: ["M12 5v14M5 12h14"], Search: ["M4.5 10.5a6 6 0 1 0 12 0a6 6 0 1 0-12 0z", "M15 15l4.5 4.5"],
  Send: ["M12 19V5.5", "M6 11l6-6 6 6"], Down: ["M6.5 9.5L12 15l5.5-5.5"], Check: ["M5 12.5l4.5 4.5L19 7.5"], Copy: ["M9.5 8h8a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5h-8A1.5 1.5 0 0 1 8 18.5v-9A1.5 1.5 0 0 1 9.5 8z", "M5 15.5v-10A1.5 1.5 0 0 1 6.5 4H14"],
  Calendar: ["M6 6h12a1.5 1.5 0 0 1 1.5 1.5v10.5a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 18V7.5A1.5 1.5 0 0 1 6 6z", "M4.5 10.5h15M8.5 4v4M15.5 4v4"], Chip: ["M8.5 7h7A1.5 1.5 0 0 1 17 8.5v7a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 15.5v-7A1.5 1.5 0 0 1 8.5 7z", "M10 4v3M14 4v3M10 17v3M14 17v3M4 10h3M4 14h3M17 10h3M17 14h3"],
  More: ["M6 12h.01M12 12h.01M18 12h.01"], File: ["M7 3.5h6.5L18 8v11a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5a1.5 1.5 0 0 1 1-1.5z", "M13 4v4.5h4.5"], Globe: ["M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z", "M4.5 12h15M12 4c3 3 3 13 0 16M12 4c-3 3-3 13 0 16"],
}
export type IconName = keyof typeof ICONS | (string & {})

export function Icon(p: { name: IconName; size?: number; class?: string }) {
  const paths = () => (ICONS as Record<string, string[]>)[p.name] ?? EXTRA[p.name] ?? []
  return (
    <svg class={`icon ${p.class ?? ""}`} width={p.size ?? 24} height={p.size ?? 24} viewBox="0 0 24 24" aria-hidden="true">
      <Show when={ROUND[p.name]} fallback={<For each={paths()}>{d => <path d={d} />}</For>}><path d={ROUND[p.name]} fill="currentColor" stroke="none" /></Show>
    </svg>
  )
}

/** The brand mark of an agent. White marks take the text color, so they show in the light theme too. */
export function Mark(p: { agent: string; size?: number }) {
  const m = () => (MARKS as Record<string, { viewBox: number; path: string; color: string; evenOdd?: boolean }>)[p.agent.startsWith("claude_") ? "claude" : p.agent]
  return (
    <Show when={m()} fallback={<Icon name="Terminal" size={p.size ?? 20} />}>
      {b => (
        <svg class="mark" width={p.size ?? 20} height={p.size ?? 20} viewBox={`0 0 ${b().viewBox} ${b().viewBox}`} aria-hidden="true" fill={b().color === "#ffffff" ? "currentColor" : b().color}>
          <path d={b().path} fill-rule={b().evenOdd ? "evenodd" : "nonzero"} />
        </svg>
      )}
    </Show>
  )
}

type ButtonProps = JSX.ButtonHTMLAttributes<HTMLButtonElement> & { kind?: "bar" | "main" | "plain" | "stop" | "row" | "pill"; label?: string }
/** `bar`: an icon with no ground. `main`: a tint of the accent. `label` names a button that shows only an icon. */
export function Button(props: ButtonProps) {
  const [p, rest] = splitProps(props, ["kind", "label", "class"])
  return <button type="button" class={`b b-${p.kind ?? "plain"} ${p.class ?? ""}`} aria-label={p.label} title={p.label} {...rest} />
}

/** Motion Off (Settings, Look) or Reduce Motion of the PC: nothing moves. */
export const still = () => look.motion === "Off" || matchMedia("(prefers-reduced-motion: reduce)").matches
/** Less: fades stay, nothing slides, grows or bounces. */
export const reduced = () => look.motion !== "Full" || still()
/** The chat has the speed of the user, all else 1 (LocalMotionSpeed). */
const speed = (el: Element) => (reduced() || !el.closest(".rows, .dock") ? 1 : look["chat.speed"])
type Spring = keyof typeof SPRING
/** Moves an element with a spring of the app. */
export function move(el: Element, frames: Keyframe[], spring: Spring | KeyframeAnimationOptions | number, fill: FillMode = "none") {
  const time = typeof spring === "number" ? { duration: spring, easing: "ease" } : typeof spring === "string" ? SPRING[spring] : spring
  const calm = reduced() ? frames.map(({ transform: _, scale: __, ...rest }) => rest) : frames
  return el.animate(calm, { ...time, duration: still() || !Object.keys(calm[0]).length ? 0 : Number(time.duration) / speed(el), fill })
}

/** The same for a `ref`: it runs before the element is on the page, where an animation never starts. */
export const enter = (el: Element, frames: Keyframe[], spring: Spring | KeyframeAnimationOptions | number) => queueMicrotask(() => { if (el.isConnected) move(el, frames, spring) })

/** A row or a card that arrives: it rises and fades in (`rise` in UiMotion: full speed at first, a soft stop). */
export const rise = (el: Element) => enter(el, [{ opacity: 0, transform: `translateY(${RISE.y}px) scale(${RISE.scale})` }, { opacity: 1, transform: "none" }], { duration: RISE.ms, easing: "cubic-bezier(.215, .61, .355, 1)" })

/** Shows and hides a part with a spring on its height. The content leaves the page when it is closed. */
export function Fold(p: { open: boolean; children: JSX.Element }) {
  const [there, setThere] = createSignal(p.open)
  let box!: HTMLDivElement
  createEffect(on(() => p.open, open => {
    if (open) {
      setThere(true)
      const h = box.scrollHeight
      move(box, [{ height: "0px", opacity: 0 }, { height: `${h}px`, opacity: 1 }], "settle")
    } else if (there()) move(box, [{ height: `${box.offsetHeight}px`, opacity: 1 }, { height: "0px", opacity: 0 }], 140, "forwards").finished.then(a => { if (!p.open) setThere(false); a.cancel() }, () => {})
  }, { defer: true }))
  return <div ref={box} class="fold">{<Show when={there()}>{p.children}</Show>}</div>
}

/** Words that change in place: the old rise and fade, the new follow from below. */
export function Swap(p: { text: string; class?: string }) {
  let box!: HTMLSpanElement, now!: HTMLSpanElement
  createEffect(on(() => p.text, (text, before) => {
    if (before === undefined || before === text || !box.isConnected) return
    const old = document.createElement("span")
    old.textContent = before
    old.className = "swap-old"
    old.ariaHidden = "true"
    box.append(old)
    move(old, [{ opacity: 1, transform: "none" }, { opacity: 0, transform: "translateY(-50%)" }], "settle", "forwards").finished.then(() => old.remove(), () => old.remove())
    move(now, [{ opacity: 0, transform: "translateY(50%)" }, { opacity: 1, transform: "none" }], "settle")
  }))
  return <span ref={box} class={`swap ${p.class ?? ""}`}><span ref={now}>{p.text}</span></span>
}

/** The working mark of the app: four bars with a calm crest (drawTokenWave in WorkingMark.kt). The browser moves them beside the main thread, so they stay smooth while it works. */
const WAVE_MS = 2400, WAVE_STEPS = 48
const wave = (i: number, turn: number) => {
  const u = 0.5 + 0.5 * Math.cos(6.2832 * (turn - i * 0.17 + 0.05))
  const energy = u * u
  const env = i === 0 || i === 3 ? 0.84 : 1
  return {
    transform: `scaleY(${((0.215 + 0.48 * energy * env) / 0.695).toFixed(3)})`,
    backgroundColor: `color-mix(in srgb, var(--accent) ${Math.round(energy * 100)}%, rgb(110 118 129 / 0.6))`,
  }
}
const WAVES = [0, 1, 2, 3].map(i => Array.from({ length: WAVE_STEPS + 1 }, (_, k) => wave(i, k / WAVE_STEPS)))
export function Wave(p: { size?: number }) {
  let box!: HTMLSpanElement
  onMount(() => [...box.children].forEach((b, i) => { if (still()) Object.assign((b as HTMLElement).style, wave(i, 0.16)); else b.animate(WAVES[i], { duration: WAVE_MS, iterations: Infinity }) }))
  return <span ref={box} class="wave" style={{ width: `${p.size ?? 20}px`, height: `${p.size ?? 20}px` }} aria-hidden="true"><i /><i /><i /><i /></span>
}

/** A part over the page beside `at`. It grows out of the corner that touches the button, and shrinks back into it. */
export function Popup(p: { at: () => HTMLElement | undefined; open: boolean; onClose: () => void; width?: number; label: string; children: JSX.Element }) {
  const [there, setThere] = createSignal(false)
  let box: HTMLDivElement | undefined, back: Element | null = null
  createEffect(() => {
    if (p.open) { back = document.activeElement; setThere(true); queueMicrotask(place) }
    else if (there() && box) {
      move(box, [{ opacity: 1 }, { opacity: 0, transform: "scale(.97)" }], 120, "forwards").finished.then(() => { if (!p.open) setThere(false) }, () => {})
      if (box.contains(document.activeElement)) focusSelf(back as HTMLElement | null)
    }
  })
  // The keyboard and a turned phone change the room: the popup stays and takes its new place.
  createEffect(() => {
    if (!there()) return
    const again = () => requestAnimationFrame(position)
    addEventListener("resize", again)
    visualViewport?.addEventListener("resize", again)
    onCleanup(() => { removeEventListener("resize", again); visualViewport?.removeEventListener("resize", again) })
  })
  function position() {
    const r = p.at()?.getBoundingClientRect(), z = look.ui_scale
    if (!box || !r) return
    // The UI scale is a zoom: a rect is in pixels of the window, a style in ours.
    const a = { left: r.left / z, right: r.right / z, top: r.top / z, bottom: r.bottom / z }, h = (visualViewport?.height ?? innerHeight) / z, wide = innerWidth / z
    const w = Math.min(p.width ?? 280, wide - 16), up = a.top > h - a.bottom, right = a.left + w > wide - 8
    Object.assign(box.style, {
      width: `${w}px`, left: `${right ? Math.max(8, a.right - w) : Math.max(8, a.left)}px`, maxHeight: `${(up ? a.top : h - a.bottom) - 20}px`,
      top: up ? "auto" : `${a.bottom + 8}px`, bottom: up ? `${h - a.top + 8}px` : "auto", transformOrigin: `${right ? "right" : "left"} ${up ? "bottom" : "top"}`,
    })
  }
  function place() {
    if (!box) return
    position()
    move(box, [{ opacity: 0, transform: "scale(.92)" }, { opacity: 1, transform: "none" }], "settle")
    ;(box.querySelector<HTMLElement>("[autofocus]") ?? box).focus({ preventScroll: true })
  }
  return (
    <Show when={there()}>
      <Portal>
        <div class="scrim clear" onClick={p.onClose} />
        <div ref={box} class="popup" role="dialog" aria-label={p.label} tabindex="-1" onKeyDown={e => { if (e.key === "Escape") { e.preventDefault(); p.onClose() } else arrows(e) }}>{p.children}</div>
      </Portal>
    </Show>
  )
}

export function Switch(p: { label: string; on: boolean; disabled?: boolean; onChange: (on: boolean) => void }) {
  return <button type="button" class="switch" role="switch" aria-checked={p.on} aria-label={p.label} disabled={p.disabled} onClick={() => p.onChange(!p.on)}><i /></button>
}

/** The arrow keys move between the rows of a popup. */
function arrows(e: KeyboardEvent & { currentTarget: HTMLElement }) {
  if (e.key !== "ArrowDown" && e.key !== "ArrowUp") return
  const all = [...e.currentTarget.querySelectorAll<HTMLElement>("button:not(:disabled)")], i = all.indexOf(document.activeElement as HTMLElement)
  all[(i + (e.key === "ArrowDown" ? 1 : -1) + all.length) % all.length]?.focus()
  e.preventDefault()
}

/** A question in the middle of the page. */
export function Dialog(p: { title: string; onClose: () => void; children: JSX.Element; buttons: JSX.Element }) {
  let box!: HTMLDivElement
  const back = document.activeElement as HTMLElement | null
  onMount(() => { move(box, [{ opacity: 0, transform: "scale(.94)" }, { opacity: 1, transform: "none" }], "settle"); (box.querySelector<HTMLElement>(".b-main") ?? box).focus() })
  onCleanup(() => focusSelf(back))
  return (
    <Portal>
      <div class="scrim" onPointerDown={e => e.target === e.currentTarget && p.onClose()} onKeyDown={e => { if (e.key === "Escape") { e.preventDefault(); p.onClose() } }}>
        <div ref={box} class="dialog" role="alertdialog" aria-label={p.title} tabindex="-1"><h2>{p.title}</h2>{p.children}<div class="dialog-buttons">{p.buttons}</div></div>
      </div>
    </Portal>
  )
}

export function MenuItem(p: { icon?: IconName; text: string; detail?: string; on?: boolean; bad?: boolean; onPick: () => void }) {
  return (
    <Button kind="row" class={p.bad ? "no" : ""} onClick={p.onPick} aria-pressed={p.on}>
      <Show when={p.icon}><Icon name={p.icon!} size={20} /></Show>
      <span class="grow"><span>{p.text}</span><Show when={p.detail}><small>{p.detail}</small></Show></span>
      <Show when={p.on}><Icon name="Check" size={18} class="on" /></Show>
    </Button>
  )
}

/** navigator.clipboard needs https. The old way works on http too. */
export async function copy(text: string): Promise<boolean> {
  if (navigator.clipboard) return navigator.clipboard.writeText(text).then(() => true, () => false)
  const t = document.createElement("textarea")
  t.value = text
  t.style.cssText = "position:fixed;opacity:0"
  t.readOnly = true // no keyboard on a phone
  document.body.append(t)
  t.select()
  const ok = document.execCommand("copy")
  t.remove()
  return ok
}
export function CopyButton(p: { text: () => string; label?: string }) {
  const [done, setDone] = createSignal(false)
  let timer = 0
  onCleanup(() => clearTimeout(timer))
  return (
    <Button kind="bar" class="small" label={p.label ?? "Copy"} onClick={async () => { if (await copy(p.text())) { setDone(true); timer = window.setTimeout(() => setDone(false), 1400) } }}>
      <Show when={done()} fallback={<Icon name="Copy" size={18} />}><Icon name="Check" size={18} class="draw good" /></Show>
    </Button>
  )
}
