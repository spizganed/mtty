import { For, Match, Show, Suspense, Switch, createEffect, createMemo, createSignal, lazy, on, onCleanup, onMount } from "solid-js"
import { Dynamic, render } from "solid-js/web"
import { Chat } from "./chat"
import { Drawer } from "./drawer"
import LookPage from "./look"
import { qr } from "./qr"
import { Side } from "./side"
import { askPair, askedPair, connect, current, data, go, link, listed, look, page, pair, review, rewindChat, roomy, side, send, setLook, setToast, starting, terminal, toast } from "./state"
import { Button, Dialog, Icon, TOUCH, Wave, move, enter } from "./ui"
import "./gen.css"
import "./style.css"

/** The terminal library is as large as the rest of the page: it loads with the first terminal. */
const Terminal = lazy(() => import("./term"))
const Review = lazy(() => import("./review"))
const PAGES = { usage: lazy(() => import("./usage")), servers: lazy(() => import("./servers")), look: LookPage }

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

const WIDE = matchMedia("(min-width: 900px)"), DRAWER = 332
function App() {
  const [wide, setWide] = createSignal(WIDE.matches)
  const [shown, setShown] = createSignal(WIDE.matches && localStorage.getItem("mtty.drawer") !== "0")
  WIDE.addEventListener("change", e => { setWide(e.matches); setShown(e.matches) })
  // The chat takes its new width once, then it slides to its place: a width that moves would lay out the whole chat for each frame.
  const show = (on: boolean) => { if (wide() && on !== shown()) move(page_, [{ transform: `translateX(${on ? -DRAWER / 2 : DRAWER / 2}px)` }, { transform: "none" }], on ? "push" : "drawerClose"); setShown(on); if (wide()) localStorage.setItem("mtty.drawer", on ? "1" : "0") }
  document.addEventListener("keydown", e => {
    if ((e.ctrlKey || e.metaKey) && e.key === "k") { e.preventDefault(); show(true); document.querySelector<HTMLInputElement>(".drawer .search input")?.focus() }
    else if (e.altKey && e.key === "n") { e.preventDefault(); go(null) }
    else if (e.key === "Escape" && !e.defaultPrevented && !wide() && shown()) { e.preventDefault(); show(false) }
  })
  let page_!: HTMLDivElement
  /** Review, subagents or a terminal stand beside the chat. The chat takes its new width once and slides, as with the drawer. */
  const split = createMemo(() => roomy() && !page() && !!current() && !terminal() && (!!review() || !!side()))
  createEffect(on(split, on => {
    const by = (page_.querySelector(".side, .review")?.clientWidth ?? page_.clientWidth * 0.44) / 2, chat = page_.querySelector(".chat:not(.side, .review)")
    if (chat) move(chat, [{ transform: `translateX(${on ? by : -by}px)` }, { transform: "none" }], on ? "push" : "drawerClose")
  }, { defer: true }))
  // One page turns into the next in place, on the push spring.
  createEffect(on([current, page], () => move(page_, [{ opacity: 0.3 }, { opacity: 1 }], "push"), { defer: true }))
  return (
    <div class="app" classList={{ open: shown() }}>
      <Show when={!wide() && shown()}><div class="scrim" ref={el => enter(el, [{ opacity: 0 }, { opacity: 1 }], 140)} onPointerDown={() => show(false)} /></Show>
      <aside inert={!shown()}><Drawer close={() => show(false)} onDone={() => { if (!wide()) show(false) }} /></aside>
      <main ref={page_} class="page" classList={{ split: split() }}>
        <Show when={!page()} fallback={<Suspense><Dynamic component={PAGES[page()!]} menu={() => show(!shown())} /></Suspense>}>
          <Show when={listed() && terminal()?.name} keyed fallback={<Show when={!current() || listed()}><Chat menu={() => show(!shown())} /></Show>}>
            {name => <Suspense><Terminal name={name} menu={() => show(!shown())} /></Suspense>}
          </Show>
        </Show>
        <Show when={split() && side()}><Side /></Show>
        <Show when={review()}><Suspense><Review /></Suspense></Show>
        <Show when={link() !== "open"}><div class="offline" role="status"><span class="spin" />Looking for your phone…</div></Show>
      </main>
      <Show when={starting()}><div class="starting" ref={el => enter(el, [{ opacity: 0 }, { opacity: 1 }], 140)} role="status"><Wave size={48} /><p>{starting()}</p></div></Show>
      <RewindDialog />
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
  return <Show when={toast()} keyed>{t => <div class="toast" classList={{ bad: t.error }} role="status" ref={el => enter(el, [{ opacity: 0, transform: "translate(-50%, 24px)" }, { opacity: 1, transform: "translate(-50%, 0)" }], "settle")}><span>{t.text}</span><Show when={t.action}><Button class="link" onClick={() => { t.run?.(); setToast(null) }}>{t.action}</Button></Show></div>}</Show>
}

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
