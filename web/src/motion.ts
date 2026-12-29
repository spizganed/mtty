// The motion of the page: the springs, parts that come and go, lists, the message box and the letters that rise. The numbers are those
// of the app (gen.mjs). Only transform and opacity move. ui.tsx gives the shared parts, marks.tsx the marks that draw themselves.
import { onCleanup } from "solid-js"
import { MOTION, RISE, SPRING } from "./gen"
import { look } from "./prefs"

const CALM = globalThis.matchMedia?.("(prefers-reduced-motion: reduce)")
/** Motion Off (Settings, Look) or Reduce Motion of the PC: nothing moves. */
export const still = () => look.motion === "Off" || !!CALM?.matches
/** Less: fades stay, nothing slides, grows or bounces. */
export const reduced = () => look.motion !== "Full" || still()
/** The chat has the speed of the user, all else 1 (LocalMotionSpeed). */
const speed = (el: Element) => (reduced() || !el.closest(".rows, .dock") ? 1 : look["chat.speed"])
type Spring = keyof typeof SPRING
type Time = Spring | KeyframeAnimationOptions | number
/** Moves an element with a spring of the app. */
export function move(el: Element, frames: Keyframe[], spring: Time, fill: FillMode = "none") {
  const time = typeof spring === "number" ? { duration: spring, easing: "ease" } : typeof spring === "string" ? SPRING[spring] : spring
  const calm = reduced() ? frames.map(({ transform: _, scale: __, ...rest }) => rest) : frames
  return el.animate(calm, { ...time, duration: still() || !Object.keys(calm[0]).length ? 0 : Number(time.duration) / speed(el), fill })
}
/** The same for a `ref`: it runs before the element is on the page, where an animation never starts. */
export const enter = (el: Element, frames: Keyframe[], spring: Time) => queueMicrotask(() => { if (el.isConnected) move(el, frames, spring) })

/** riseEase in UiMotion, 1 - (1 - t)^3, exactly. */
const RISE_EASE = "cubic-bezier(.3333, 1, .6667, 1)"
/** A row or a card that arrives: it rises and fades in (`rise` in UiMotion: full speed at first, a soft stop). */
export const rise = (el: Element) => enter(el, [{ opacity: 0, transform: `translateY(${RISE.y}px) scale(${RISE.scale})` }, { opacity: 1, transform: "none" }], { duration: RISE.ms, easing: RISE_EASE })
/** A part that comes: the fade of the app, and `from` on a spring. */
export function show(el: Element, from: string, spring: Spring = "settle") {
  move(el, [{ opacity: 0 }, { opacity: 1 }], MOTION.fade)
  return move(el, [{ transform: from }, { transform: "none" }], spring)
}
export function hide(el: Element, to: string, spring: Spring = "drawerClose") {
  move(el, [{ transform: "none" }, { transform: to }], spring, "forwards")
  return move(el, [{ opacity: 1 }, { opacity: 0 }], MOTION.fade, "forwards")
}

export type Place = { left: number; top: number; width: number; height: number }
export const placeOf = (el: HTMLElement): Place => ({ left: el.offsetLeft, top: el.offsetTop, width: el.offsetWidth, height: el.offsetHeight })
/** Puts an element that left the page back over it, where it was, until `out` ends. It takes no touch and no focus. */
export function ghost(el: HTMLElement, host: Element, at: Place | null, out: (el: HTMLElement) => Animation) {
  const box = at ? el : document.createElement("div")
  if (at) Object.assign(el.style, { position: "absolute", left: `${at.left}px`, top: `${at.top}px`, width: `${at.width}px`, height: `${at.height}px`, margin: "0" })
  else box.append(el)
  box.inert = true
  el.style.pointerEvents = "none"
  host.append(box)
  const done = () => box.remove()
  out(el).finished.then(done, done)
}
/** For a `ref`: the part has a way out too. Solid takes it off the page at once, so it comes back as a ghost and leaves with motion. */
export const leaving = (el: HTMLElement, out: (el: HTMLElement) => Animation) => onCleanup(() => {
  if (still()) return
  const host = el.isConnected ? el.offsetParent : null, at = host && getComputedStyle(el).position !== "fixed" ? placeOf(el) : null
  queueMicrotask(() => { if (!el.isConnected && (!at || host!.isConnected)) ghost(el, at ? host! : document.body, at, out) })
})

/** For the `ref` of a list: what moves to another place glides there (uiItem in Ui.kt). */
export function flow(list: HTMLElement) {
  let places = new Map<HTMLElement, { x: number; y: number }>()
  const read = () => new Map(([...list.children] as HTMLElement[]).map(c => [c, { x: c.offsetLeft, y: c.offsetTop }]))
  // A row that only grows moves the rest itself (a fold): its new places are no change of the order.
  const size = new ResizeObserver(() => { places = read() })
  const order = new MutationObserver(() => {
    const now = read()
    if (!reduced()) for (const [el, at] of now) {
      const was = places.get(el)
      if (was && (was.x !== at.x || was.y !== at.y)) el.animate([{ transform: `translate(${was.x - at.x}px, ${was.y - at.y}px)` }, { transform: "none" }], { ...SPRING.settle, composite: "add" })
    }
    places = now
  })
  queueMicrotask(() => { places = read(); order.observe(list, { childList: true }); size.observe(list) })
  onCleanup(() => { order.disconnect(); size.disconnect() })
}

/** One number that glides to its target and never swings past it (Glide.kt). */
class Glide {
  at = 0
  private pace = 0
  constructor(private speed: number) {}
  jump(to: number) { this.at = to; this.pace = 0 }
  step(to: number, dt: number) {
    const gap = this.at - to, k = (this.pace + this.speed * gap) * dt, fade = Math.exp(-this.speed * dt)
    this.at = to + (gap + k) * fade
    this.pace = (this.pace - this.speed * k) * fade
    if (Math.abs(this.at - to) > 0.3 || Math.abs(this.pace) > 8) return true
    this.jump(to)
    return false
  }
}

/** Scrolls to the end on the spring of a list scroll (glideToEnd in UiChatRows.kt). The end can move while it runs. A touch of the user ends it. */
const gliding = new WeakSet<Element>()
export const glides = (box: Element) => gliding.has(box)
export function glideToEnd(box: HTMLElement) {
  if (gliding.has(box)) return
  if (reduced()) return void (box.scrollTop = box.scrollHeight)
  gliding.add(box)
  const at = new Glide(Math.sqrt(1500) * look["chat.speed"]), ends = ["wheel", "touchstart", "pointerdown", "keydown"]
  at.jump(box.scrollTop)
  let last = 0, id = 0
  const stop = () => { gliding.delete(box); cancelAnimationFrame(id); for (const t of ends) box.removeEventListener(t, stop) }
  for (const t of ends) box.addEventListener(t, stop, { passive: true })
  const step = (now: number) => {
    const more = at.step(box.scrollHeight - box.clientHeight, last ? Math.min(0.05, (now - last) / 1000) : 0.008)
    last = now
    box.scrollTop = at.at
    if (!more || !box.isConnected) return stop()
    id = requestAnimationFrame(step)
  }
  id = requestAnimationFrame(step)
}

/** The pill of a segmented control glides to the new choice (UiSegmented). It is the ::before of the choice, so every `.segments` and `.efforts` has it. */
export function glideSegments() {
  new MutationObserver(all => {
    for (const m of all) {
      const to = m.target as HTMLElement, group = to.closest(".segments, .efforts")
      if (!group || to.getAttribute("aria-checked") !== "true" || m.oldValue === "true") continue
      const from = all.find(o => o.oldValue === "true" && o.target !== to && group.contains(o.target))?.target as HTMLElement | undefined
      if (!from || reduced()) continue
      to.animate([{ transform: `translate(${from.offsetLeft - to.offsetLeft}px, ${from.offsetTop - to.offsetTop}px) scaleX(${from.offsetWidth / Math.max(1, to.offsetWidth)})` }, { transform: "none" }], { ...SPRING.settle, pseudoElement: "::before" })
    }
  }).observe(document, { subtree: true, attributes: true, attributeFilter: ["aria-checked"], attributeOldValue: true })
}

// ---- text

/** The one place where two texts differ (textEdit in FluidText.kt): `[from, to)` of the old one went, and `[from, till)` of the new one came. */
export function textEdit(old: string, now: string): { from: number; to: number; till: number } {
  const most = Math.min(old.length, now.length)
  let head = 0, tail = 0
  while (head < most && old.charCodeAt(head) === now.charCodeAt(head)) head++
  while (tail < most - head && old.charCodeAt(old.length - 1 - tail) === now.charCodeAt(now.length - 1 - tail)) tail++
  return { from: head, to: old.length - tail, till: now.length - tail }
}
const SIGNS = "*_`~[](#>|"
/** Where the letters start that `now` has and `old` had not, for a text that grows at its end (grownFrom in FluidText.kt). */
export function grownFrom(old: string, now: string): number {
  if (now.startsWith(old)) return old.length
  let at = 0
  for (let i = 0; i < old.length; i++) {
    if (at < now.length && old[i] === now[at]) at++
    else if (!SIGNS.includes(old[i])) return Math.min(old.length, now.length)
  }
  return at
}

type Piece = Place & { text: string }
type Part = { from: number; to: number; boxes: HTMLElement[]; at: Piece[] }
/** MOST in FluidText.kt; and the longest text that moves as letters: a longer paste is there at once. */
const MOST = 12, LONGEST = 600
/** The text of a range, one piece for each line on screen. Rects are in pixels of the window, a style in ours: the UI scale is a zoom. */
function pieces(node: Text, from: number, to: number, zero: DOMRect, out: Piece[]) {
  const z = look.ui_scale, r = document.createRange(), text = node.data
  const put = (b: DOMRect, s: string) => { if (s.trim() && b.width) out.push({ left: (b.left - zero.left) / z, top: (b.top - zero.top) / z, width: b.width / z, height: b.height / z, text: s }) }
  r.setStart(node, from); r.setEnd(node, to)
  const all = r.getClientRects()
  if (all.length === 1) return put(all[0], text.slice(from, to))
  let line: DOMRect | null = null, start = from
  for (let i = from; i < to; i++) {
    r.setStart(node, i); r.setEnd(node, i + 1)
    const b = r.getBoundingClientRect()
    if (!b.width) continue
    if (line && Math.abs(b.top - line.top) < 2) line = new DOMRect(line.left, line.top, Math.max(line.right, b.right) - line.left, line.height)
    else { if (line) put(line, text.slice(start, i)); line = b; start = i }
  }
  if (line) put(line, text.slice(start, to))
}
/** Draws one piece over its text. `ground`: the color of the box behind it, so the text under it does not show twice. */
function drawn(p: Piece, ground: boolean): HTMLElement {
  const box = document.createElement("i"), word = document.createElement("b")
  box.className = ground ? "glyph on-ground" : "glyph"
  // The page shows a new line in a text as a space; the field keeps its lines apart.
  word.textContent = p.text.replace(/[\n\t]/g, " ")
  word.style.lineHeight = `${p.height}px`
  Object.assign(box.style, { left: `${p.left}px`, top: `${p.top}px`, width: `${p.width}px`, height: `${p.height}px` })
  box.append(word)
  return box
}
const lift = (el: Element, ms: number) => el.animate([{ opacity: 0, transform: `translateY(${MOTION.lettersRise}px)` }, { opacity: 1, transform: "none" }], { duration: ms / look["chat.speed"], easing: RISE_EASE })
const gone = (el: Element, ms: number, y: number) => el.animate([{ opacity: 1, transform: "none" }, { opacity: 0, transform: `translateY(${-y}px)` }], { duration: ms / look["chat.speed"], easing: RISE_EASE, fill: "forwards" })
/** Letters that still rise go with their word when it moves to another line. A part whose lines are others now ends. */
const follow = (parts: Part[], measure: (p: Part) => Piece[]) => parts.filter(p => {
  const at = measure(p), ok = at.length > 0 && at.length === p.boxes.length
  p.boxes.forEach((b, i) => { if (!ok) b.remove(); else if (at[i].left !== p.at[i].left || at[i].top !== p.at[i].top) Object.assign(b.style, { left: `${at[i].left}px`, top: `${at[i].top}px` }) })
  if (ok) p.at = at
  return ok
})
const removed = (p: Part) => p.boxes.forEach(b => b.remove())

const RTL = /[\u0590-\u08FF\uFB1D-\uFEFC]/
/**
 * The message box that moves (FluidText.kt): new letters rise, deleted ones fade, a sent message lifts off, the cursor glides and fades.
 * The textarea keeps its text, keyboard, selection and undo; all of this is drawn over it. `mirror` holds the same text in elements, one for
 * each line: it gives the box its height and the letters their places. Where the two do not agree the plain field shows.
 */
export function fluidField(field: HTMLTextAreaElement, mirror: HTMLElement, layer: HTMLElement, caret: HTMLElement) {
  let text = "", rows: string[] = [""], due = 0, fresh = true, composing = false, room = 0, parts: Part[] = []
  mirror.replaceChildren(document.createElement("div"))

  /** The line of the mirror with the letter `at`, and the place in it. */
  const spot = (at: number) => { let i = 0, n = at; while (i < rows.length - 1 && n > rows[i].length) n -= rows[i++].length + 1; return { i, n } }
  const measure = (from: number, to: number): Piece[] => {
    const out: Piece[] = [], zero = layer.getBoundingClientRect()
    if (to - from > LONGEST) return out
    for (let { i, n } = spot(from), left = to - from; left > 0 && i < rows.length; i++, n = 0) {
      const end = Math.min(rows[i].length, n + left), node = mirror.children[i].firstChild
      if (node && end > n) pieces(node as Text, n, end, zero, out)
      left -= end - n + 1
    }
    return out.filter(p => p.top + p.height > 0 && p.top < layer.offsetHeight)
  }
  const write = (now: string) => {
    const next = now.split("\n"), most = Math.min(rows.length, next.length)
    let head = 0, tail = 0
    while (head < most && rows[head] === next[head]) head++
    while (tail < most - head && rows[rows.length - 1 - tail] === next[next.length - 1 - tail]) tail++
    const old = rows.length - head - tail, add = next.length - head - tail
    for (let k = 0; k < Math.max(old, add); k++) {
      if (k >= add) mirror.children[head + add].remove()
      else if (k < old) mirror.children[head + k].textContent = next[head + k]
      else { const d = document.createElement("div"); d.textContent = next[head + k]; mirror.insertBefore(d, mirror.children[head + k] ?? null) }
    }
    rows = next
    text = now
  }
  const clear = () => { parts.forEach(removed); parts = [] }

  /** What left the box: a sent message goes up as a whole, deleted letters fade. */
  const away = (list: Piece[], sent: boolean) => {
    // The box shrinks at the same time, and its lower edge stays: the lifted text hangs on that edge.
    const host = sent ? field.closest<HTMLElement>(".composer")! : layer, z = look.ui_scale, a = layer.getBoundingClientRect(), b = host.getBoundingClientRect()
    for (const p of list) {
      const el = drawn(p, false)
      if (sent) Object.assign(el.style, { left: `${p.left + (a.left - b.left) / z}px`, top: "auto", bottom: `${(b.bottom - a.top) / z - p.top - p.height}px` })
      host.append(el)
      const end = () => el.remove()
      gone(el, sent ? RISE.ms : MOTION.gone, sent ? RISE.y : MOTION.lettersRise).finished.then(end, end)
    }
  }

  const frame = () => {
    due = 0
    const now = field.value, plain = fresh || composing || reduced() || document.hidden
    fresh = false
    if (now === text) sync()
    else {
      const old = text, e = textEdit(old, now), sent = !now && old.length > 1
      if (!plain && e.to > e.from) away(measure(sent ? Math.max(0, e.to - LONGEST) : e.from, e.to), sent)
      write(now)
      if (plain) clear()
      else {
        parts = parts.filter(p => (p.from < e.to && p.to > e.from ? (removed(p), false) : true))
        for (const p of parts) if (p.from >= e.from) { p.from += e.till - e.to; p.to += e.till - e.to }
      }
      sync()
      if (!plain && !agrees()) clear()
      else if (!plain) {
        parts = follow(parts, p => measure(p.from, p.to))
        const at = e.till > e.from ? measure(e.from, e.till) : []
        if (at.length) {
          const part: Part = { from: e.from, to: e.till, at, boxes: at.map(p => drawn(p, true)) }
          layer.append(...part.boxes)
          const end = () => { removed(part); parts = parts.filter(p => p !== part) }
          part.boxes.map(b => lift(b.firstElementChild!, MOTION.letters))[0].finished.then(end, end)
          parts.push(part)
          while (parts.length > MOST) removed(parts.shift()!)
        }
      }
    }
    cursor()
  }
  /** The mirror takes the room of the scroll bar and the scroll of the field. */
  const sync = () => {
    const tall = mirror.scrollHeight > mirror.clientHeight + 1
    field.classList.toggle("tall", tall)
    const bar = tall ? field.offsetWidth - field.clientWidth : 0
    if (bar !== room) { room = bar; mirror.style.borderRightWidth = `${bar}px` }
    mirror.scrollTop = field.scrollTop
  }
  const agrees = () => Math.abs(mirror.scrollHeight - field.scrollHeight) < 2

  // ---- the cursor
  const front = new Glide(MOTION.cursor.front), back = new Glide(MOTION.cursor.back), line = new Glide(MOTION.cursor.line)
  type Spot = { x: number; y: number; h: number }
  let blink: Animation | undefined, goal: Spot | null = null, loop = 0, last = 0, scroll = 0
  /** Null: the field shows its own cursor. So also at a soft wrap, where one place in the text has two places on screen. */
  const caretAt = (): Spot | null => {
    if (reduced() || composing || document.activeElement !== field || field.selectionStart !== field.selectionEnd || field.value !== text || !agrees()) return null
    const { i, n } = spot(field.selectionStart), row = mirror.children[i], node = row.firstChild as Text | null
    if (RTL.test(rows[i])) return null
    const z = look.ui_scale, zero = layer.getBoundingClientRect(), r = document.createRange()
    const side = (a: number) => { r.setStart(node!, a); r.setEnd(node!, a + 1); return [...r.getClientRects()].at(-1) }
    const at = (x: number, b: DOMRect): Spot => ({ x: Math.min((x - zero.left) / z, layer.offsetWidth - 2), y: (b.top - zero.top + b.height * 0.08) / z, h: (b.height * 0.84) / z })
    if (!node?.length) { const b = row.getBoundingClientRect(); return at(b.left, b) }
    const was = n > 0 ? side(n - 1) : undefined, next = n < node.length ? side(n) : undefined
    if ((n > 0 && !was) || (n < node.length && !next) || (was && next && Math.abs(was.top - next.top) > 2)) return null
    return next ? at(next.left, next) : at(was!.right, was!)
  }
  const paint = () => { caret.style.transform = `translate(${Math.min(front.at, back.at) - 1}px, ${line.at}px) scaleX(${1 + Math.abs(front.at - back.at) / 2})` }
  const glide = (now: number) => {
    loop = 0
    if (!goal) return
    const dt = Math.min(0.05, last ? (now - last) / 1000 : 0.008) * look["chat.speed"]
    const a = front.step(goal.x, dt), b = back.step(goal.x, dt), c = line.step(goal.y, dt), more = a || b || c
    last = more ? now : 0
    paint()
    if (more) loop = requestAnimationFrame(glide)
  }
  const cursor = () => {
    const was = goal
    goal = caretAt()
    field.style.caretColor = goal ? "transparent" : ""
    caret.style.display = goal ? "block" : "none"
    if (!goal) { blink?.cancel(); blink = undefined; return }
    if (was?.h !== goal.h) caret.style.height = `${goal.h}px`
    const moved = was?.x !== goal.x || was?.y !== goal.y
    if (!was || field.scrollTop !== scroll) { front.jump(goal.x); back.jump(goal.x); line.jump(goal.y); paint() }
    else if (moved) loop ||= requestAnimationFrame(glide)
    scroll = field.scrollTop
    if (!blink) {
      const { on, off, fade } = MOTION.blink, all = on + off + 2 * fade
      blink = caret.animate([{ opacity: 1, offset: 0 }, { opacity: 1, offset: on / all }, { opacity: 0, offset: (on + fade) / all }, { opacity: 0, offset: (on + fade + off) / all }, { opacity: 1, offset: 1 }], { duration: all, iterations: Infinity })
    } else if (moved) blink.currentTime = 0
  }

  const wake = () => { due ||= requestAnimationFrame(frame) }
  const on = (t: EventTarget, names: string[], f: (e: Event) => void) => names.forEach(n => { t.addEventListener(n, f); onCleanup(() => t.removeEventListener(n, f)) })
  on(field, ["input", "focus", "blur", "keydown", "pointerup", "selectionchange"], wake)
  on(document, ["selectionchange"], () => { if (document.activeElement === field) wake() })
  on(field, ["compositionstart", "compositionend"], e => { composing = e.type === "compositionstart"; clear(); wake() })
  on(field, ["scroll"], () => { if (Math.abs(mirror.scrollTop - field.scrollTop) > 1) clear(); wake() })
  onCleanup(() => { cancelAnimationFrame(due); cancelAnimationFrame(loop) })
  return {
    wake,
    /** Another text comes (another chat): it is there at once. */
    other() { fresh = true; clear(); wake() },
  }
}

/** The new letters are clear in the page and drawn over it while they rise: a highlight changes no element and no layout. */
const rising = typeof Highlight === "undefined" || !CSS.highlights ? null : new Highlight()
if (rising) CSS.highlights.set("rising", rising)
/** The letters of a reply that streams rise in (RisingText in FluidText.kt). Call the result after each change of the text in `root`. */
export function risingText(root: HTMLElement) {
  let place = -1, was = "", layer: HTMLElement | null = null, marked: Range[] = []
  type Of = Part & { block: Element }
  let parts: Of[] = []
  /** The part of a block that holds its text. A table comes as a whole. */
  const source = (b: Element) => (b.matches("figure") ? b.querySelector("pre") : b)
  /** The text nodes of `[from, to)`, looked for from the end back: the new letters are there. */
  const nodes = (b: Element, from: number, to: number) => {
    const walk = document.createTreeWalker(b, NodeFilter.SHOW_TEXT), out: { node: Text; from: number; to: number }[] = []
    let end = b.textContent!.length
    for (let t = walk.lastChild() as Text | null; t && end > from; t = walk.previousNode() as Text | null) {
      const start = end - t.length
      if (start < to) out.unshift({ node: t, from: Math.max(from, start) - start, to: Math.min(to, end) - start })
      end = start
    }
    return out
  }
  const mark = () => {
    marked.forEach(r => rising!.delete(r))
    marked = parts.flatMap(p => (p.block.isConnected ? nodes(p.block, p.from, p.to) : []).map(({ node, from, to }) => { const r = document.createRange(); r.setStart(node, from); r.setEnd(node, to); rising!.add(r); return r }))
    if (!parts.length) { layer?.remove(); layer = null }
  }
  const measure = (b: Element, from: number, to: number) => {
    const zero = layer!.getBoundingClientRect(), at: Piece[] = [], of: Element[] = []
    for (const n of nodes(b, from, to)) { pieces(n.node, n.from, n.to, zero, at); while (of.length < at.length) of.push(n.node.parentElement!) }
    return { at, of }
  }
  const end = () => { parts.forEach(removed); parts = []; mark() }
  onCleanup(() => marked.forEach(r => rising?.delete(r)))
  return () => {
    if (!rising) return
    const blocks = [...root.children].filter(b => b !== layer), before = place, old = was
    place = blocks.length - 1
    was = blocks[place] ? source(blocks[place])?.textContent ?? "" : ""
    // The text that is there first does not move, and a text with fewer blocks is another one.
    if (before < 0 || place < before || reduced() || document.hidden) return parts.length ? end() : undefined
    const come: { block: Element; from: number; to: number }[] = []
    for (let i = before; i <= place; i++) {
      const block = source(blocks[i])
      if (!block) continue
      const text = i === place ? was : block.textContent ?? "", from = i === before ? grownFrom(old, text) : 0
      if (i === before && from !== old.length) for (const p of parts) if (p.block === block) { p.from = Math.max(0, p.from + from - old.length); p.to = Math.max(0, p.to + from - old.length) }
      if (text.length > from && text.length - from <= LONGEST) come.push({ block, from, to: text.length })
    }
    if (!come.length && !parts.length) return
    if (!layer?.isConnected) { layer = document.createElement("div"); layer.className = "letters"; layer.ariaHidden = "true"; root.append(layer) }
    parts = follow(parts, p => ((p as Of).block.isConnected ? measure((p as Of).block, p.from, p.to).at : [])) as Of[]
    for (const c of come) {
      const { at, of } = measure(c.block, c.from, c.to)
      if (!at.length) continue
      const part: Of = { ...c, at, boxes: at.map((p, i) => { const el = drawn(p, false), s = getComputedStyle(of[i]); Object.assign(el.style, { font: s.font, color: s.color }); return el }) }
      layer.append(...part.boxes)
      const done = () => { if (!parts.includes(part)) return; removed(part); parts = parts.filter(p => p !== part); mark() }
      part.boxes.map(b => lift(b, MOTION.replyLetters))[0].finished.then(done, done)
      parts.push(part)
    }
    while (parts.length > MOST) removed(parts.shift()!)
    mark()
  }
}
