import { For, Match, Show, Suspense, Switch, createComputed, createEffect, createMemo, createSignal, lazy, on, onCleanup, onMount } from "solid-js"
import { Dynamic, render } from "solid-js/web"
import { Chat } from "./chat"
import { Drawer } from "./drawer"
import { Grip, widthOf } from "./grip"
import LookPage from "./look"
import { qr } from "./qr"
import "./notice"
import { RenameDialog } from "./rename"
import { Shortcuts } from "./shortcuts"
import { Side } from "./side"
import { askPair, askedPair, connect, current, data, link, listed, look, page, pair, review, rewindChat, roomy, side, send, setLook, setToast, starting, terminal, toast } from "./state"
import { MOTION } from "./gen"
import { type Place, ghost, glideSegments, placeOf } from "./motion"
import { Button, Dialog, Icon, Shimmer, TOUCH, Wave, enter, leaving, move, reduced, still } from "./ui"
import "./gen.css"
import "./style.css"

/** The terminal library is as large as the rest of the page: it loads with the first terminal. */
const Terminal = lazy(() => import("./term"))
const Review = lazy(() => import("./review"))
const PAGES = { usage: lazy(() => import("./usage")), servers: lazy(() => import("./servers")), keys: lazy(() => import("./keys")), look: LookPage, settings: lazy(() => import("./settings")) }

const ASK_MS = 1500
function Pair() {
  const [error, setError] = createSignal<string | null>(null)
  const [busy, setBusy] = createSignal(false)
  const [code, setCode] = createSignal<boolean[][] | null>(null)
  const [typing, setTyping] = createSignal(TOUCH) // a phone cannot scan its own screen
  let field!: HTMLInputElement
  // One question at a time. One that is over gives a new code, so the page can stay open.
  let ask: { id: string; secret: string } | null = null, timer = 0, gone = false
  const look = async () => {
    if (!document.hidden) {
      if (ask && (await askedPair(ask)) === null) ask = null
      if (!ask && !gone) { ask = await askPair(); setCode(ask && qr(`mtty:pair:${ask.id}`)) }
    }
    if (!gone) timer = window.setTimeout(look, ASK_MS)
  }
  onMount(look)
  onCleanup(() => { gone = true; clearTimeout(timer) })
  const check = async () => {
    setError(null)
    const code = field.value.replace(/\D/g, "")
    if (code.length !== 6 || busy()) return
    setBusy(true)
    const e = await pair(code)
    setBusy(false)
    setError(e)
    if (e) { move(field, [0, -8, 8, -5, 5, 0].map(x => ({ transform: `translateX(${x}px)` })), 300); field.select() }
  }
  return (
    <main class="alone">
      <div class="pair" ref={el => enter(el, [{ opacity: 0, transform: "translateY(16px)" }, { opacity: 1, transform: "none" }], "settle")}>
        <Icon name="Helper" size={56} class="cat" />
        <h1>Pair a Device</h1>
        <Show when={!typing()} fallback={<>
          <p>On your phone open <b>Settings, mtty Remote</b> and tap <b>Show Code</b>.</p>
          <input ref={field} class="code-field" inputmode="numeric" autocomplete="one-time-code" maxlength="7" placeholder="000 000" aria-label="Code from the phone" autofocus={!TOUCH} onInput={check} />
          <p class="bad" role="alert">{error()}</p>
        </>}>
          <p>On your phone open <b>Settings, mtty Remote</b>, tap <b>Scan QR Code</b> and point it here.</p>
          <Show when={code()} fallback={<span class="qr"><span class="spin" /></span>}>{rows => <svg class="qr" viewBox="-4 -4 37 37" role="img" aria-label="QR code for the phone" shape-rendering="crispEdges"><path d={rows().flatMap((r, y) => r.map((dark, x) => (dark ? `M${x} ${y}h1v1h-1z` : ""))).join("")} /></svg>}</Show>
        </Show>
        <Button onClick={() => { setError(null); setTyping(!typing()) }}>{typing() ? "Scan a QR Code" : "Type a Code"}</Button>
      </div>
    </main>
  )
}

const fadeOut = (el: Element) => move(el, [{ opacity: 1 }, { opacity: 0 }], MOTION.fade, "forwards")
/** The part of the page that turns with each change of the place, as it was before the change. */
type Shot = { kind: "home" | "chat" | "terminal" | "page"; name: string | null; el: HTMLElement | null; at: Place; scroll: [Element, number][] }
/**
 * One place turns into the next (Shell.kt, UiChat.kt): a page slides in over the old one and back out, one chat slides to the next one, a terminal
 * comes from under the chat, and the new chat turns into its chat in place. The old part is off the page then: it comes back as a ghost for the way out.
 */
function turns(root: () => HTMLElement, calm: () => boolean) {
  const kind = (): Shot["kind"] => (page() ? "page" : terminal() ? "terminal" : current() ? "chat" : "home")
  /** The whole page, or between two chats only what is over the message box. */
  const part = (whole: boolean) => { const page = root().querySelector<HTMLElement>(":scope > section:not(.side, .review):not([inert])"); return whole ? page : page?.querySelector<HTMLElement>(":scope > .rows-wrap, :scope > .hello") ?? null }
  const shot = (el: HTMLElement | null, was: Pick<Shot, "kind" | "name">): Shot =>
    ({ ...was, el, at: el ? placeOf(el) : { left: 0, top: 0, width: 0, height: 0 }, scroll: el ? [...el.querySelectorAll(".rows, .sheet-page, .drawer .list")].map(e => [e, e.scrollTop] as [Element, number]) : [] })
  let last: Pick<Shot, "kind" | "name"> | null = null, whole: Shot | null = null, inner: Shot | null = null
  // Before the page changes: a computation runs ahead of what draws.
  createComputed(on([current, page, terminal], () => {
    const now = { kind: kind(), name: current() }
    if (last && (last.kind !== now.kind || last.name !== now.name) && !whole) { whole = shot(part(true), last); inner = shot(part(false), last) }
    last = now
  }))
  createEffect(on([current, page, terminal], () => {
    const from = whole, to = kind(), body = inner
    whole = inner = null
    if (!from || still()) return
    const chats = [from.kind, to].every(k => k === "chat" || k === "home"), old = chats ? body! : from
    const next = part(!chats)
    const fade = calm() || reduced() || (from.kind === "page" && to === "page") || (chats && (from.kind === "home" || to === "home"))
    const order = data.sessions.map(s => s.name), forward = chats ? order.indexOf(current()!) >= order.indexOf(from.name!) : to === "page" || to === "terminal"
    // Over the old place, or under it on the way back. A terminal is always under the chat.
    const under = !chats && (to === "terminal" || (!forward && from.kind === "page"))
    const slide = (x: string, dim = false): Keyframe => ({ transform: `translateX(${x})`, opacity: dim ? 0.6 : 1 })
    const spring = "push"
    if (old.el && old.el !== next && !old.el.isConnected) {
      ghost(old.el, root(), old.at, el => {
        el.classList.toggle("on-top", under)
        if (fade) return move(el, [{ opacity: 1 }, { opacity: 0 }], spring, "forwards")
        const out = chats ? slide(forward ? "-100%" : "100%") : under ? slide(to === "terminal" ? "-100%" : "100%") : slide(from.kind === "terminal" ? "0" : "-30%", from.kind !== "terminal")
        return move(el, [slide("0"), out], spring, "forwards")
      })
      old.scroll.forEach(([e, y]) => { e.scrollTop = y })
    }
    const come = (el: HTMLElement) => {
      if (fade) return void move(el, [{ opacity: 0 }, { opacity: 1 }], spring)
      if (to === "terminal") return
      if (!chats && !under) { el.classList.add("on-top"); const end = () => el.classList.remove("on-top"); move(el, [slide(from.kind === "terminal" ? "-100%" : "100%"), slide("0")], spring).finished.then(end, end); return }
      move(el, [chats ? slide(forward ? "100%" : "-100%") : slide("-30%", true), slide("0")], spring)
    }
    if (next) return come(next)
    // The first look at a page loads its code.
    const wait = new MutationObserver(() => { const el = part(true); if (el) { wait.disconnect(); come(el) } })
    wait.observe(root(), { childList: true })
    setTimeout(() => wait.disconnect(), 3000)
  }, { defer: true }))
}

const WIDE = matchMedia("(min-width: 900px)")
function App() {
  const [wide, setWide] = createSignal(WIDE.matches)
  const [shown, setShown] = createSignal(WIDE.matches && localStorage.getItem("mtty.drawer") !== "0")
  WIDE.addEventListener("change", e => { setWide(e.matches); setShown(e.matches) })
  // The chat takes its new width once, then it slides to its place: a width that moves would lay out the whole chat for each frame.
  const show = (on: boolean) => { const by = (page_.parentElement!.querySelector(".drawer")?.clientWidth ?? 0) / 2; if (wide() && on !== shown()) move(page_, [{ transform: `translateX(${on ? -by : by}px)` }, { transform: "none" }], on ? "push" : "drawerClose"); setShown(on); if (wide()) localStorage.setItem("mtty.drawer", on ? "1" : "0") }
  let page_!: HTMLDivElement
  /** Each panel beside the chat has a width of its own. */
  const panel = () => (review() ? "review" : side() ?? "")
  /** Review, subagents or a terminal stand beside the chat. The chat takes its new width once and slides, as with the drawer. */
  const split = createMemo(() => roomy() && !page() && !!current() && !terminal() && (!!review() || !!side()))
  createEffect(on(split, on => {
    const by = (page_.querySelector(".side, .review")?.clientWidth ?? page_.clientWidth * 0.44) / 2, chat = page_.querySelector(".chat:not(.side, .review)")
    if (chat) move(chat, [{ transform: `translateX(${on ? by : -by}px)` }, { transform: "none" }], on ? "push" : "drawerClose")
  }, { defer: true }))
  // With the menu over the page it comes back with the new place on it: one motion, not two.
  turns(() => page_, () => !wide() && shown())
  // What stood beside the chat goes out the way it came.
  let beside_: Shot | null = null
  createComputed(on([side, review, split], () => { const el = page_?.querySelector<HTMLElement>(":scope > .side, :scope > .review"); beside_ = el ? { kind: "page", name: null, el, at: placeOf(el), scroll: [...el.querySelectorAll(".side-list, .review-main")].map(e => [e, e.scrollTop] as [Element, number]) } : null }))
  createEffect(on([side, review, split], () => {
    const b = beside_
    beside_ = null
    if (!b?.el || b.el.isConnected || reduced() || page_.querySelector(":scope > :is(.side, .review)")) return
    ghost(b.el, page_, b.at, el => { el.style.animation = "none"; return move(el, [{ transform: "none" }, { transform: "translateX(100%)" }], "drawerClose", "forwards") })
    b.scroll.forEach(([e, y]) => { e.scrollTop = y })
  }, { defer: true }))
  return (
    <div class="app" classList={{ open: shown() }} style={{ "--drawer-want": widthOf("drawer") }}>
      <Show when={!wide() && shown()}><div class="scrim behind" ref={el => { enter(el, [{ opacity: 0 }, { opacity: 1 }], "drawerClose"); leaving(el, x => move(x, [{ opacity: 1 }, { opacity: 0 }], "drawerClose", "forwards")) }} onPointerDown={() => show(false)} /></Show>
      <aside inert={!shown()}><Drawer close={() => show(false)} onDone={() => { if (!wide()) show(false) }} /><Show when={wide() && shown()}><Grip part="drawer" label="Width of the chat list" side="left" of={() => page_.parentElement!.querySelector(".drawer")} /></Show></aside>
      <main ref={page_} class="page" classList={{ split: split() }} style={{ "--side-want": widthOf(panel()) }}>
        <Show when={!page()} fallback={<Suspense><Dynamic component={PAGES[page()!]} menu={() => show(!shown())} /></Suspense>}>
          <Show when={listed() && terminal()?.name} keyed fallback={<Show when={!current() || listed()}><Chat menu={() => show(!shown())} /></Show>}>
            {name => <Suspense><Terminal name={name} menu={() => show(!shown())} /></Suspense>}
          </Show>
        </Show>
        <Show when={split() && side()}><Side /></Show>
        <Show when={review()}><Suspense><Review /></Suspense></Show>
        <Show when={split()}><Grip part={panel()} label="Width of the panel" side="right" of={() => page_.querySelector(":scope > :is(.review, .side)")} /></Show>
        <Show when={link() !== "open"}><div class="offline" role="status" ref={el => { enter(el, [{ opacity: 0, transform: "translateY(-12px)" }, { opacity: 1, transform: "none" }], "settle"); leaving(el, fadeOut) }}><span class="spin" />Looking for your phone…</div></Show>
      </main>
      <Show when={starting()}><div class="starting" ref={el => { enter(el, [{ opacity: 0 }, { opacity: 1 }], MOTION.fade); leaving(el, fadeOut) }} role="status"><Wave size={48} /><p><Shimmer text={starting()!} /></p></div></Show>
      <RewindDialog />
      <RenameDialog />
      <Shortcuts list={() => show(!shown())} search={() => { show(true); document.querySelector<HTMLInputElement>(".drawer .search input")?.focus() }} escape={() => { if (wide() || !shown()) return false; show(false); return true }} />
    </div>
  )
}

function RewindDialog() {
  const count = () => (look()?.back?.count ?? 0) + (look()?.change?.count ?? 0) + (look()?.gone?.count ?? 0)
  /** "2 files change", "1 file comes back" (rewindParts in Rewind.kt). */
  const parts = () => ([[["changes", "change"], look()?.change], [["comes back", "come back"], look()?.back], [["goes away", "go away"], look()?.gone]] as const)
    .flatMap(([[one, many], x]) => (x?.count ? [[x.count === 1 ? `1 file ${one}` : `${x.count} files ${many}`, x] as const] : []))
  const [what, setWhat] = createSignal("Files")
  createEffect(on(() => look()?.row, () => setWhat(look()?.id ? "Files" : "Chat")))
  /** canRewind in Rewind.kt. */
  const ready = () => what() === "Chat" || (!look()?.error && !!look()?.now && (what() === "Both" || count() > 0))
  const rewind = () => {
    const l = look()!
    if (what() === "Files") send("rewind", { session: current(), id: l.id, now: l.now })
    else rewindChat(l, what() === "Both")
    close()
  }
  const close = () => setLook(null)
  return (
    <Show when={look()}>
      <Dialog title="Rewind to Here" onClose={close} buttons={<><Button class="no" onClick={close}>Cancel</Button><Button kind="main" disabled={!ready()} onClick={rewind}>Rewind</Button></>}>
        <Show when={look()!.id}><div class="segments" role="radiogroup" aria-label="Rewind"><For each={["Files", "Chat", "Both"]}>{o => <button type="button" role="radio" aria-checked={o === what()} onClick={() => setWhat(o)}>{o}</button>}</For></div></Show>
        <Switch fallback={parts().map(([title, x]) => <div class="rewind-part"><b>{title}</b><p>{x.names.slice(0, 8).join("\n")}{x.count > 8 ? `\nand ${x.count - 8} more` : ""}</p></div>)}>
          <Match when={what() === "Chat"}><p>The chat until now stays in History.</p></Match>
          <Match when={look()!.error}><p>{look()!.error}</p></Match>
          <Match when={!look()!.now}><p>Looking at the files…</p></Match>
          <Match when={!count()}><p>The files are the same as before this message.</p></Match>
        </Switch>
      </Dialog>
    </Show>
  )
}

function Toast() {
  createEffect(on(toast, t => { if (t) { const id = setTimeout(() => setToast(now => (now === t ? null : now)), t.action ? 9000 : 5000); onCleanup(() => clearTimeout(id)) } }))
  return <Show when={toast()} keyed>{t => <div class="toast" classList={{ bad: t.error }} role="status" ref={el => { enter(el, [{ opacity: 0, transform: "translate(-50%, 24px)" }, { opacity: 1, transform: "translate(-50%, 0)" }], "settle"); leaving(el, fadeOut) }}><span>{t.text}</span><Show when={t.action}><Button class="link" onClick={() => { t.run?.(); setToast(null) }}>{t.action}</Button></Show></div>}</Show>
}

glideSegments()
render(() => (
  <>
    <Switch>
      <Match when={link() === "unpaired"}><Pair /></Match>
      <Match when={link() === "open" || data.sessions.length || data.harness.length}><App /></Match>
      <Match when={link() === "connecting"}><main class="alone"><Wave size={48} /><p class="note">Looking for your phone…</p></main></Match>
    </Switch>
    <Toast />
  </>
), document.getElementById("app")!)
void connect()
