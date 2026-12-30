// Servers: the services of the phone, as in ServicesScreen.kt. The app on the phone runs them and writes services.toml; mttyd passes the commands on.
import { For, type JSX, Show, createEffect, createMemo, createSignal, on, onCleanup, onMount } from "solid-js"
import { createStore, unwrap } from "solid-js/store"
import { Page } from "./page"
import { askFirst, type Service, data, go, listServices, setBack, svc } from "./state"
import "./servers.css"
import { Button, CopyButton, Dialog, Fold, Icon, Switch, copy, enter } from "./ui"

/** The icons that the app takes from Material Icons, Round (Apache 2.0). They are filled, not lines. */
const SYMBOLS = {
  Play: "M8 6.82v10.36c0 .79.87 1.27 1.54.84l8.14-5.18a1 1 0 0 0 0-1.69L9.54 5.98A.998.998 0 0 0 8 6.82z",
  Stop: "M8 6h8c1.1 0 2 .9 2 2v8c0 1.1-.9 2-2 2H8c-1.1 0-2-.9-2-2V8c0-1.1.9-2 2-2z",
  Restart: "M12 5V3.21c0-.45-.54-.67-.85-.35l-2.8 2.79c-.2.2-.2.51 0 .71l2.79 2.79c.32.31.86.09.86-.36V7c3.31 0 6 2.69 6 6 0 2.72-1.83 5.02-4.31 5.75-.42.12-.69.52-.69.95 0 .65.62 1.16 1.25.97A7.991 7.991 0 0 0 20 13c0-4.42-3.58-8-8-8zm-6 8c0-1.34.44-2.58 1.19-3.59.3-.4.26-.95-.09-1.31-.42-.42-1.14-.38-1.5.1a7.991 7.991 0 0 0 4.15 12.47c.63.19 1.25-.32 1.25-.97 0-.43-.27-.83-.69-.95C7.83 18.02 6 15.72 6 13z",
  Delete: "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V9c0-1.1-.9-2-2-2H8c-1.1 0-2 .9-2 2v10zM18 4h-2.5l-.71-.71c-.18-.18-.44-.29-.7-.29H9.91c-.26 0-.52.11-.7.29L8.5 4H6c-.55 0-1 .45-1 1s.45 1 1 1h12c.55 0 1-.45 1-1s-.45-1-1-1z",
  Tune: "M3 18c0 .55.45 1 1 1h5v-2H4c-.55 0-1 .45-1 1zM3 6c0 .55.45 1 1 1h9V5H4c-.55 0-1 .45-1 1zm10 14v-1h7c.55 0 1-.45 1-1s-.45-1-1-1h-7v-1c0-.55-.45-1-1-1s-1 .45-1 1v4c0 .55.45 1 1 1s1-.45 1-1zM7 10v1H4c-.55 0-1 .45-1 1s.45 1 1 1h3v1c0 .55.45 1 1 1s1-.45 1-1v-4c0-.55-.45-1-1-1s-1 .45-1 1zm14 2c0-.55-.45-1-1-1h-9v2h9c.55 0 1-.45 1-1zm-5-3c.55 0 1-.45 1-1V7h3c.55 0 1-.45 1-1s-.45-1-1-1h-3V4c0-.55-.45-1-1-1s-1 .45-1 1v4c0 .55.45 1 1 1z",
  Rocket: "M9.19 6.35c-2.04 2.29-3.44 5.58-3.57 5.89l-2.26-.97c-.65-.28-.81-1.13-.31-1.63l3.01-3.01c.47-.47 1.15-.68 1.81-.55l1.32.27zm1.49 10.16c.3.3.74.38 1.12.2 1.16-.54 3.65-1.81 5.26-3.42 4.59-4.59 4.63-8.33 4.36-9.93a.979.979 0 0 0-.79-.79c-1.6-.27-5.34-.23-9.93 4.36-1.61 1.61-2.87 4.1-3.42 5.26-.18.38-.09.83.2 1.12l3.2 3.2zm6.97-1.7c-2.29 2.04-5.58 3.44-5.89 3.57l.97 2.26c.28.65 1.13.81 1.63.31l3.01-3.01c.47-.47.68-1.15.55-1.81l-.27-1.32zm-8.71 2.6a3 3 0 0 1-.82 2.71c-.77.77-3.16 1.34-4.71 1.64-.69.13-1.3-.48-1.17-1.17.3-1.55.86-3.94 1.64-4.71a3 3 0 0 1 2.71-.82c1.17.22 2.13 1.18 2.35 2.35zM13 9c0-1.1.9-2 2-2s2 .9 2 2-.9 2-2 2-2-.9-2-2z",
  Refresh: "M17.65 6.35a7.95 7.95 0 0 0-6.48-2.31c-3.67.37-6.69 3.35-7.1 7.02C3.52 15.91 7.27 20 12 20a7.98 7.98 0 0 0 7.21-4.56c.32-.67-.16-1.44-.9-1.44-.37 0-.72.2-.88.53a5.994 5.994 0 0 1-6.8 3.31c-2.22-.49-4.01-2.3-4.48-4.52A6.002 6.002 0 0 1 12 6c1.66 0 3.14.69 4.22 1.78l-1.51 1.51c-.63.63-.19 1.71.7 1.71H19c.55 0 1-.45 1-1V6.41c0-.89-1.08-1.34-1.71-.71l-.64.65z",
  Fix: "m19.46 8 .79-1.75L22 5.46a.5.5 0 0 0 0-.91l-1.75-.79L19.46 2a.5.5 0 0 0-.91 0l-.79 1.75-1.76.79a.5.5 0 0 0 0 .91l1.75.79.79 1.76c.18.39.74.39.92 0zM11.5 9.5 9.91 6c-.35-.78-1.47-.78-1.82 0L6.5 9.5 3 11.09c-.78.36-.78 1.47 0 1.82l3.5 1.59L8.09 18c.36.78 1.47.78 1.82 0l1.59-3.5 3.5-1.59c.78-.36.78-1.47 0-1.82L11.5 9.5zm7.04 6.5-.79 1.75-1.75.79a.5.5 0 0 0 0 .91l1.75.79.79 1.76a.5.5 0 0 0 .91 0l.79-1.75 1.76-.79a.5.5 0 0 0 0-.91l-1.75-.79-.79-1.76a.508.508 0 0 0-.92 0z",
  Open: "M19 4H5a2 2 0 0 0-2 2v12c0 1.1.9 2 2 2h3c.55 0 1-.45 1-1s-.45-1-1-1H5V8h14v10h-3c-.55 0-1 .45-1 1s.45 1 1 1h3c1.1 0 2-.9 2-2V6a2 2 0 0 0-2-2zm-7.35 6.35-2.79 2.79c-.32.32-.1.86.35.86H11v5c0 .55.45 1 1 1s1-.45 1-1v-5h1.79c.45 0 .67-.54.35-.85l-2.79-2.79c-.19-.2-.51-.2-.7-.01z",
  Web: "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-1 17.93c-3.95-.49-7-3.85-7-7.93 0-.62.08-1.21.21-1.79L9 15v1c0 1.1.9 2 2 2v1.93zm6.9-2.54c-.26-.81-1-1.39-1.9-1.39h-1v-3c0-.55-.45-1-1-1H8v-2h2c.55 0 1-.45 1-1V7h2c1.1 0 2-.9 2-2v-.41c2.93 1.19 5 4.06 5 7.41 0 2.08-.8 3.97-2.1 5.39z",
  Database: "M4 20h16c1.1 0 2-.9 2-2s-.9-2-2-2H4c-1.1 0-2 .9-2 2s.9 2 2 2zm0-3h2v2H4v-2zM2 6c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2s-.9-2-2-2H4c-1.1 0-2 .9-2 2zm4 1H4V5h2v2zm-2 7h16c1.1 0 2-.9 2-2s-.9-2-2-2H4c-1.1 0-2 .9-2 2s.9 2 2 2zm0-3h2v2H4v-2z",
  Game: "m21.58 16.09-1.09-7.66A3.996 3.996 0 0 0 16.53 5H7.47C5.48 5 3.79 6.46 3.51 8.43l-1.09 7.66a2.545 2.545 0 0 0 4.32 2.16L9 16h6l2.25 2.25c.48.48 1.13.75 1.8.75 1.56 0 2.75-1.37 2.53-2.91zM11 11H9v2H8v-2H6v-1h2V8h1v2h2v1zm4-1c-.55 0-1-.45-1-1s.45-1 1-1 1 .45 1 1-.45 1-1 1zm2 3c-.55 0-1-.45-1-1s.45-1 1-1 1 .45 1 1-.45 1-1 1z",
}
type SymbolName = keyof typeof SYMBOLS
const Sym = (p: { name: string; size?: number }) => <Show when={SYMBOLS[p.name as SymbolName]} fallback={<Icon name={p.name} size={p.size} />}>{d => <svg width={p.size ?? 24} height={p.size ?? 24} viewBox="0 0 24 24" aria-hidden="true"><path d={d()} fill="currentColor" /></svg>}</Show>

const PORT_INFO = "A number that tells programs on one device apart. A web server on port 8000 opens at 127.0.0.1:8000. Two servers cannot share one."
const AUTOSTART_INFO = "Starts this server by itself each time you open mtty."
const RESTART_INFO = "If the program crashes, mtty starts it again. After five quick crashes in a row it stays off."
const ENV_INFO = "Extra settings the program reads when it starts, one NAME=value per line. Its instructions say which ones it knows. Do not put passwords here."
const FOLDER_INFO = "The folder the command starts in. A file that the command names without a full path is looked for here."
const SITE_INFO = "The files in this folder are the website. A file named index.html is its first page."
const REACH_INFO = "Lets other devices on your Wi-Fi open this website. Anyone on that network can then read every file in the folder. Off keeps it on this phone."
const PHONE_ONLY = "Only apps on this phone can use this address. Another device needs a Wi-Fi or Tailscale address, when one is listed here."

const LIST_MS = 5000, LOG_MS = 3000, LINES = 200
const KINDS: Record<string, string> = { Web: "Web", Script: "Terminal", Database: "Database", Game: "Game" }
const WORDS: Record<string, string> = { running: "Running", starting: "Starting", failed: "Failed", stopped: "Stopped" }
const stateOf = (s: Service) => (s.error ? "failed" : s.state)
const live = (s: Service) => s.state === "running" || s.state === "starting"
const short = (path: string) => path.replace(/^\/root(?=\/|$)/, "~")
const siteCommand = (port: string, reach: boolean) => `python3 -m http.server ${Number(port) || 0} --bind ${reach ? "0.0.0.0" : "127.0.0.1"}`
/** defaultServerName in Services.kt. */
const defaultName = (cwd: string, command: string) => {
  const dir = cwd.replace(/\/+$/, "")
  return ["", "/root", "/sdcard"].includes(dir) ? command.trim().split(" ")[0].split("/").pop() || "My server" : dir.split("/").pop()!
}

/** How this PC reached the phone. Tailscale in the app passes its connections on, so there every server answers. */
const host = location.hostname
const here = /^(localhost|127\.|\[::1\])/.test(host), tail = host.endsWith(".ts.net") || /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(host)
/** False only for a website that listens on the phone alone: of any other command the page cannot know it. */
const reachable = (s: Service) => here || tail || s.reach !== false

/** Runs `f` now and again `ms` after its end, as long as the part is on the page. */
function poll(f: () => Promise<void>, ms: number) {
  let timer = 0, gone = false
  const run = async () => { if (!document.hidden) await f(); if (!gone) timer = window.setTimeout(run, ms) }
  void run()
  onCleanup(() => { gone = true; clearTimeout(timer) })
}

type Fields = { website: boolean; command: string; cwd: string; port: string; reach: boolean; label: string; autostart: boolean; restart: boolean; env: string }
/** A form: of the server `id`, or of a new one. */
interface Editing { id?: string; from: Fields }
const fieldsOf = (s: Service): Editing => ({ id: s.id, from: { website: s.reach !== null, command: s.command, cwd: s.cwd, port: s.port ? String(s.port) : "", reach: s.reach === true, label: s.label, autostart: s.autostart, restart: s.restart, env: s.env } })
const EMPTY: Fields = { website: false, command: "", cwd: "/root", port: "", reach: false, label: "", autostart: false, restart: false, env: "" }

export default function ServersPage(p: { menu: () => void }) {
  const [error, setError] = createSignal<string | null>(null)
  const [picked, setPicked] = createSignal<string | null>(null)
  const [form, setForm] = createSignal<Editing | null>(null)
  const [adding, setAdding] = createSignal(false)
  /** What waits for the answer to "Discard your changes?". */
  const [asking, setAsking] = createSignal<(() => void) | null>(null)
  let changed = () => false
  const leaveForm = (then: () => void) => (form() && changed() ? setAsking(() => then) : then())
  askFirst(leaveForm)
  onCleanup(() => askFirst(null))
  const [wide, setWide] = createSignal(false)
  let wrapEl: HTMLDivElement | undefined
  onMount(() => {
    poll(async () => { setError(await listServices()) }, LIST_MS)
    if (!wrapEl) return
    const ro = new ResizeObserver(([e]) => setWide(e.contentRect.width >= 820))
    ro.observe(wrapEl)
    setWide(wrapEl.clientWidth >= 820)
    onCleanup(() => ro.disconnect())
  })

  const order = (s: Service) => (stateOf(s) === "failed" ? 0 : live(s) ? 1 : 2)
  const list = () => (data.services ?? []).filter(s => !s.own).sort((a, b) => order(a) - order(b))
  const ids = createMemo(() => [...new Set(list().map(s => s.id))], undefined, { equals: (a, b) => a.join() === b.join() })
  const of = (id: string) => data.services?.find(s => s.id === id)
  const shown = createMemo(() => (picked() && ids().includes(picked()!) ? picked() : null))
  // Beside the list there is always a server: the first one, until the user picks.
  createEffect(() => { if (wide() && !shown() && ids().length) setPicked(ids()[0]) })
  const open = (id: string | null) => leaveForm(() => { setForm(null); setPicked(id) })
  const add = () => leaveForm(() => { setForm(null); setAdding(true) })
  return (
    <Page title="Servers" wide menu={p.menu} action={<Button class="sv-add-bar" onClick={add}><Icon name="Plus" size={18} />Add</Button>}>
      <div class="sv-wrap" ref={wrapEl}>
      <Show when={error()}><p class="note bad" role="alert">{error()}</p></Show>
      <Show when={data.services} fallback={<Show when={!error()}><p class="note"><span class="spin" /> Loading</p></Show>}>
        <Show when={ids().length || form()} fallback={
          <div class="sv-empty">
            <p class="note">No servers yet.</p>
            <div class="group"><Line icon="Plus" title="Add Server" chevron onClick={add} /></div>
          </div>
        }>
          <div class="sv" classList={{ "sv-in": !!(form() || (shown() && !wide())) }}>
            <div class="sv-list">
              <For each={ids()}>{id => <Show when={of(id)}>{s => <Card s={s()} on={!form() && shown() === id} onOpen={() => open(id)} />}</Show>}</For>
            </div>
            <div class="sv-side">
              <Show when={form()} keyed fallback={<Show when={shown()} keyed>{id => <Show when={of(id)}>{s => <Detail s={s()} onBack={() => setPicked(null)} onEdit={() => setForm(fieldsOf(s()))}/>}</Show>}</Show>}>
                {f => <Form editing={f} guard={c => (changed = c)} onBack={() => leaveForm(() => setForm(null))} onSaved={id => { setPicked(id); setForm(null) }} />}
              </Show>
            </div>
          </div>
        </Show>
      </Show>
      </div>
      <Show when={adding()}><Presets onClose={() => setAdding(false)} onPick={f => { setAdding(false); setForm({ from: f }) }} /></Show>
      <Show when={asking()}>
        <Dialog title="Discard your changes?" onClose={() => setAsking(null)} buttons={<><Button onClick={() => setAsking(null)}>Keep Editing</Button><Button kind="stop" onClick={() => { const then = asking()!; setAsking(null); then() }}>Discard</Button></>}><p>What you typed on this page is not saved.</p></Dialog>
      </Show>
    </Page>
  )
}

/** Start, stop and the like of one server. */
function runner(s: () => Service) {
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal<string | null>(null)
  const run = async (cmd: string, entry?: Partial<Fields>) => {
    setBusy(true)
    const r = await svc(cmd, s().id, undefined, entry)
    if (!r.ok) setError(r.error ?? "That did not work.")
    else { setError(null); await listServices() }
    setBusy(false)
    return r.ok
  }
  return { busy, error, run }
}

const Badge = (p: { kind: string; big?: boolean }) => <span class="sv-badge" classList={{ "sv-big": p.big }}><Sym name={KINDS[p.kind] ?? "Servers"} size={p.big ? 35 : 22} /></span>
const State = (p: { s: Service; facts?: string | null }) => <span class={`sv-state sv-${stateOf(p.s)}`}><i role="img" aria-label={WORDS[stateOf(p.s)] ?? stateOf(p.s)} title={WORDS[stateOf(p.s)]} /><Show when={p.facts}><small>{p.facts}</small></Show></span>

/** A round button in the color of its role, `caption`: the big one of a page. */
function Round(p: { icon: SymbolName; label: string; kind?: "main" | "stop" | "go"; caption?: string; disabled?: boolean; href?: string; why?: string; onClick?: () => void }) {
  const cls = () => `b sv-round ${p.kind ? `sv-r-${p.kind}` : ""} ${p.caption ? "sv-big" : ""}`
  const inner = () => <Sym name={p.icon} size={p.caption ? 26 : 22} />
  const button = () => (
    <Show when={p.href && !p.disabled} fallback={<button type="button" class={cls()} disabled={p.disabled} aria-label={p.label} title={p.why ?? p.label} onClick={p.onClick}>{inner()}</button>}>
      <a class={cls()} href={p.href} target="_blank" rel="noreferrer noopener" aria-label={p.label} title={p.label}>{inner()}</a>
    </Show>
  )
  return <Show when={p.caption} fallback={button()}><span class="sv-cap">{button()}<small>{p.caption}</small></span></Show>
}
const OpenButton = (p: { s: Service; caption?: string }) => (
  <Round icon="Open" label={`Open ${p.s.label}`} caption={p.caption} href={`http://${host}:${p.s.port}/`} disabled={p.s.state !== "running" || !reachable(p.s)} why={reachable(p.s) ? undefined : PHONE_ONLY} />
)
const PowerButton = (p: { s: Service; busy: boolean; caption?: boolean; run: (cmd: string) => void }) => (
  <Show when={live(p.s)} fallback={<Round icon="Play" kind="go" label={`Start ${p.s.label}`} caption={p.caption ? "Start" : undefined} disabled={p.busy || !!p.s.error} onClick={() => p.run("start")} />}>
    <Round icon="Stop" kind="stop" label={`Stop ${p.s.label}`} caption={p.caption ? "Stop" : undefined} disabled={p.busy} onClick={() => p.run("stop")} />
  </Show>
)

function Card(p: { s: Service; on: boolean; onOpen: () => void }) {
  const { busy, error, run } = runner(() => p.s)
  const reason = () => error() ?? p.s.reason
  return (
    <div class="group sv-card" classList={{ "sv-on": p.on }}>
      <button type="button" class="sv-main grow" aria-current={p.on ? "true" : undefined} onClick={p.onOpen}>
        <Badge kind={p.s.kind} />
        <span class="grow"><b>{p.s.label}</b><State s={p.s} facts={p.s.port ? `Port ${p.s.port}` : null} /><Show when={reason()}><small classList={{ bad: !!error() || stateOf(p.s) === "failed" }}>{reason()}</small></Show></span>
      </button>
      <Show when={p.s.port && p.s.state === "running"}><OpenButton s={p.s} /></Show>
      <PowerButton s={p.s} busy={busy()} run={run} />
    </div>
  )
}

/** The quiet "i" after the title of a row. */
function Info(p: { title: string; text: string }) {
  const [open, setOpen] = createSignal(false)
  return (
    <>
      <Button kind="bar" class="small sv-i" label={`About ${p.title}`} onClick={() => setOpen(true)}><Icon name="Info" size={18} /></Button>
      <Show when={open()}><Dialog title={p.title} onClose={() => setOpen(false)} buttons={<Button kind="main" onClick={() => setOpen(false)}>Got It</Button>}><p>{p.text}</p></Dialog></Show>
    </>
  )
}

/** A row: an icon, its title with an "i", a detail under it, and what stands at its end. With `onClick` it opens something. */
function Line(p: { icon?: string; title: string; detail?: string | null; mono?: boolean; info?: string; bad?: boolean; chevron?: boolean; onClick?: () => void; children?: JSX.Element }) {
  const words = () => <><b>{p.title}</b><Show when={p.detail}><small classList={{ "sv-mono": p.mono }}>{p.detail}</small></Show></>
  return (
    <div class="set-row sv-row" classList={{ "sv-tap": !!p.onClick, bad: p.bad }}>
      <Show when={p.icon}><Sym name={p.icon!} /></Show>
      <Show when={p.onClick} fallback={<span class="sv-words">{words()}</span>}><button type="button" class="sv-words" onClick={p.onClick}>{words()}</button></Show>
      <Show when={p.info}><Info title={p.title} text={p.info!} /></Show>
      <span class="grow" />
      {p.children}
      <Show when={p.chevron}><Icon name="Next" size={18} class="dim" /></Show>
    </div>
  )
}
const Toggle = (p: { icon?: string; title: string; info: string; on: boolean; disabled?: boolean; onChange: (on: boolean) => void }) => (
  <Line icon={p.icon} title={p.title} info={p.info}><Switch label={p.title} on={p.on} disabled={p.disabled} onChange={p.onChange} /></Line>
)

/** What opens slides in from the side, as a page of the app does. */
const slide = (el: Element) => enter(el, [{ opacity: 0, transform: "translateX(24px)" }, { opacity: 1, transform: "none" }], "push")
const Head = (p: { title: string; back: () => void; class?: string; children?: JSX.Element }) => (
  <div class={`sv-head ${p.class ?? ""}`}><Button kind="bar" label="Back" onClick={p.back}><Icon name="Back" /></Button><h2 class="grow">{p.title}</h2>{p.children}</div>
)

// plainLogLine in UiLogScreen.kt
const CODES = /\x1b(\[[0-9;?]*[ -/]*[@-~]|\][^\x07\x1b]*(\x07|\x1b\\)|[()][0-9A-Z]|[@-Z\\^_])/g
const plain = (line: string) => line.replace(CODES, "").replace(/\r+$/, "").split("\r").pop()!

/** The page of one server: its state and actions, where it is reached, its log and its settings. */
function Detail(p: { s: Service; onBack: () => void; onEdit: () => void }) {
  const { busy, error, run } = runner(() => p.s)
  const [log, setLog] = createSignal("")
  const [removing, setRemoving] = createSignal(false)
  let box: HTMLPreElement | undefined
  onMount(() => poll(async () => {
    const r = await svc("logs", p.s.id, LINES)
    if (!r.ok) return
    const end = !box || box.scrollHeight - box.scrollTop - box.clientHeight < 40
    setLog((r.lines ?? []).map(plain).join("\n"))
    if (end) box?.scrollTo(0, box.scrollHeight)
  }, LOG_MS))
  const reason = () => error() ?? p.s.reason
  const addresses = () => [["This Phone", `127.0.0.1:${p.s.port}`, PHONE_ONLY],
    ...(tail ? [["Tailscale", `${host}:${p.s.port}`, "Your own devices in your Tailscale network can open this address from anywhere."]]
      : !here && p.s.all ? [["Wi-Fi", `${host}:${p.s.port}`, "Devices on the same Wi-Fi can open this address. So can everyone else on that network."]] : [])]
  return (
    <div class="sv-page" ref={slide}>
      <Head title={p.s.label} back={p.onBack} class="sv-narrow" />
      <div class="group">
        <div class="sv-hero">
          <Badge kind={p.s.kind} big />
          <div class="sv-hero-info">
            <h3>{p.s.label}</h3>
            <State s={p.s} facts={p.s.up && `up ${p.s.up}`} />
            <Show when={reason()}><small classList={{ bad: !!error() }}>{reason()}</small></Show>
          </div>
          <div class="sv-actions">
            <Show when={p.s.port}><OpenButton s={p.s} caption="Open" /></Show>
            <PowerButton s={p.s} busy={busy()} caption run={run} />
            <Round icon="Restart" label={`Restart ${p.s.label}`} caption="Restart" disabled={busy() || !live(p.s)} onClick={() => run("restart")} />
          </div>
        </div>
        <Show when={p.s.fix}><Line icon="Fix" title="Fix With Agent" onClick={() => { setBack({ chat: "", text: p.s.fix! }); go(null) }} /></Show>
      </div>
      <div class="sv-grid" classList={{ "sv-has-log": !!log(), "sv-no-log": !log() }}>
        <Show when={p.s.port}>
          <div class="sv-addr-col">
            <h4>Address</h4>
            <div class="group"><For each={addresses()}>{([name, address, info]) => <Line title={name} detail={address} info={info} onClick={() => void copy(address)}><CopyButton label={`Copy ${name} address`} text={() => address} /></Line>}</For></div>
          </div>
        </Show>
        <Show when={log()}>
          <div class="sv-log-col">
            <h4>Log<CopyButton text={log} label="Copy log" /></h4>
            <pre ref={el => { box = el; queueMicrotask(() => el.scrollTo(0, el.scrollHeight)) }} class="result sv-log" tabindex="0">{log()}</pre>
          </div>
        </Show>
        <div class="sv-set-col">
          <h4>Settings</h4>
          <div class="group">
            <Show when={p.s.startedBy}><Line icon="Chats" title="Started By" detail={p.s.startedBy} /></Show>
            <Line icon="Terminal" title="Command" detail={p.s.command} mono chevron onClick={p.onEdit} />
            <Line icon="Folder" title="Folder" detail={short(p.s.cwd)} info={FOLDER_INFO} chevron onClick={p.onEdit} />
            <Toggle icon="Rocket" title="Start With App" info={AUTOSTART_INFO} on={p.s.autostart} disabled={busy()} onChange={autostart => run("save", { autostart })} />
            <Toggle icon="Refresh" title="Restart If It Crashes" info={RESTART_INFO} on={p.s.restart} disabled={busy()} onChange={restart => run("save", { restart })} />
            <Line icon="Tune" title="Edit Server" onClick={p.onEdit} />
          </div>
          <div class="group sv-gap"><Line icon="Delete" title="Remove Server" bad onClick={() => setRemoving(true)} /></div>
        </div>
      </div>
      <Show when={removing()}>
        <Dialog title={`Remove ${p.s.label}?`} onClose={() => setRemoving(false)} buttons={<><Button onClick={() => setRemoving(false)}>Cancel</Button><Button kind="stop" disabled={busy()} onClick={async () => { await run("remove"); setRemoving(false) }}>Remove</Button></>}><p>Stops the server and deletes its log.</p></Dialog>
      </Show>
    </div>
  )
}

/** What to run. A pick fills the form; nothing is saved until the user saves it. */
function Presets(p: { onPick: (f: Fields) => void; onClose: () => void }) {
  const [error, setError] = createSignal<string | null>(null)
  const site = async () => {
    const r = await svc("port")
    if (r.ok) p.onPick({ ...EMPTY, website: true, cwd: "", port: String(r.port), restart: true })
    else setError(r.error ?? "The phone did not answer.")
  }
  return (
    <Dialog title="Add Server" onClose={p.onClose} buttons={<Button onClick={p.onClose}>Cancel</Button>}>
      <div class="group">
        <Line icon="Web" title="Website From a Folder" info="Shows the files of a folder as a web page, in the browser of this phone." chevron onClick={site} />
        <Line icon="Terminal" title="Command or Script" info="Runs any program in the background, for example a bot, an API or a database. You type the command that starts it." chevron onClick={() => p.onPick({ ...EMPTY })} />
      </div>
      <Show when={error()}><p class="bad" role="alert">{error()}</p></Show>
    </Dialog>
  )
}

/** The form of one server: the fields of its kind, the rest folded. The app checks and saves it. Errors show at their field. */
function Form(p: { editing: Editing; guard: (changed: () => boolean) => void; onBack: () => void; onSaved: (id: string) => void }) {
  const from = p.editing.from, id = p.editing.id
  const [f, setF] = createStore<Fields>({ ...from })
  const [errors, setErrors] = createStore<Record<string, string | undefined>>({})
  const [failed, setFailed] = createSignal<string | null>(null)
  const [advanced, setAdvanced] = createSignal(false)
  const [picking, setPicking] = createSignal(false)
  const [busy, setBusy] = createSignal(false)
  const put = <K extends keyof Fields>(key: K, value: Fields[K]) => { setF(key as any, value as any); setErrors(key, undefined) }
  /** Only what changed goes to the app: a line that an agent changed meanwhile stays. */
  const changes = () => Object.fromEntries((Object.keys(from) as (keyof Fields)[]).filter(k => (k === "website" ? f.website !== from.website && !(id && !f.website && f.command === from.command) : k === "command" && f.website ? false : k === "reach" && !f.website ? false : f[k] !== from[k])).map(k => [k, f[k]]))
  const changed = () => Object.keys(changes()).length > 0
  p.guard(changed)
  // A wrong number shows at once; a missing one after Save.
  const portError = () => {
    if (!f.port || (id && f.port === from.port)) return errors.port
    const n = Number(f.port), other = data.services?.find(s => s.port === n && s.id !== id)
    return n < 1024 || n > 65535 ? "Port must be 1024–65535." : other ? `Used by ${other.label}.` : errors.port
  }
  const save = async () => {
    if (busy() || portError()) return
    setBusy(true)
    const r = await svc("save", id, undefined, id ? { ...changes(), website: f.website } : { ...unwrap(f) })
    if (r.ok) { await listServices(); return p.onSaved(r.id!) }
    setBusy(false)
    setErrors(r.errors ?? {})
    if (r.errors?.env) setAdvanced(true)
    setFailed(r.errors && Object.keys(r.errors).some(k => ["command", "cwd", "port", "label", "env"].includes(k)) ? null : r.error ?? "That did not work.")
  }
  const Err = (e: { text?: string }) => <Show when={e.text}><p class="sv-error bad" role="alert">{e.text}</p></Show>
  const running = () => { const s = data.services?.find(s => s.id === id); return !!s && live(s) }
  const name = () => (id ? "Name" : `Name: ${defaultName(f.cwd, f.website ? "" : f.command)}`)
  return (
    <form class="sv-page" ref={slide} onSubmit={e => { e.preventDefault(); void save() }}>
      <Head title={id ? "Edit Server" : "New Server"} back={p.onBack}><Button kind="main" type="submit" disabled={busy()}>Save</Button></Head>
      <Show when={failed()}><p class="note bad" role="alert">{failed()}</p></Show>
      <div class="group">
        <Show when={!f.website}>
          <div><Line icon="Terminal" title="Command" info="What you would type in a terminal to start the program, for example python3 bot.py." />
            <div class="sv-field"><textarea class="field sv-mono" rows="2" aria-label="Command" aria-invalid={!!errors.command} placeholder="python3 bot.py" spellcheck={false} autocapitalize="off" value={f.command} onInput={e => put("command", e.currentTarget.value)} /><Err text={errors.command} /></div></div>
        </Show>
        <div><Line icon="Folder" title="Folder" detail={f.cwd ? short(f.cwd) : "Pick a folder"} info={f.website ? SITE_INFO : FOLDER_INFO} chevron onClick={() => setPicking(true)} /><Show when={errors.cwd}><div class="sv-field"><Err text={errors.cwd} /></div></Show></div>
        <div><Line icon="Servers" title="Port" info={f.website ? PORT_INFO : "Optional. It only adds the Open button: your command must listen on this port itself."} />
          <div class="sv-field"><input class="field" inputmode="numeric" aria-label="Port" aria-invalid={!!portError()} placeholder={f.website ? "8000" : "None"} value={f.port} onInput={e => { const v = e.currentTarget.value.replace(/\D/g, "").slice(0, 5); e.currentTarget.value = v; put("port", v) }} /><Err text={portError()} /></div></div>
        <Show when={f.website}><Toggle title="Reach From Other Devices" info={REACH_INFO} on={f.reach} onChange={v => put("reach", v)} /></Show>
        <div class="sv-field sv-alone"><input class="field" aria-label="Name" placeholder={name()} value={f.label} onInput={e => put("label", e.currentTarget.value)} /><Err text={errors.label} /></div>
      </div>
      <div class="group sv-gap">
        <button type="button" class="set-row sv-more" aria-expanded={advanced()} onClick={() => setAdvanced(!advanced())}><Sym name="Tune" /><b class="grow">Advanced</b><Icon name="Next" size={18} class="dim" /></button>
        <Fold open={advanced()}>
          <Toggle icon="Rocket" title="Start With App" info={AUTOSTART_INFO} on={f.autostart} onChange={v => put("autostart", v)} />
          <Toggle icon="Refresh" title="Restart If It Crashes" info={RESTART_INFO} on={f.restart} onChange={v => put("restart", v)} />
          <Line icon="Layers" title="Environment" info={ENV_INFO} />
          <div class="sv-field"><textarea class="field sv-mono" rows="3" aria-label="Environment" aria-invalid={!!errors.env} placeholder="NAME=value" spellcheck={false} autocapitalize="off" value={f.env} onInput={e => put("env", e.currentTarget.value)} /><Err text={errors.env} /></div>
          <Show when={f.website}><Line icon="Terminal" title="Edit as Command" onClick={() => setF({ command: from.website && id && f.port === from.port && f.reach === from.reach ? from.command : siteCommand(f.port, f.reach), website: false })} /></Show>
        </Fold>
      </div>
      <Show when={!f.website && (f.command.includes("0.0.0.0") || f.env.includes("0.0.0.0"))}><p class="note bad">0.0.0.0 lets other devices reach it.</p></Show>
      <Show when={running() && changed()}><p class="note">Restart it to use the changes.</p></Show>
      <Show when={picking()}><Folders start={f.cwd || "/root"} onClose={() => setPicking(false)} onPick={path => { put("cwd", path); setPicking(false) }} /></Show>
    </form>
  )
}

/** Walks the folders of the phone and picks one, so no path is typed (FolderBrowser in Picker.kt). */
function Folders(p: { start: string; onPick: (path: string) => void; onClose: () => void }) {
  const [at, setAt] = createSignal(p.start)
  const [dirs, setDirs] = createSignal<string[] | null>(null)
  const [error, setError] = createSignal<string | null>(null)
  createEffect(on(at, async path => {
    setDirs(null)
    setError(null)
    const r = await svc("dirs", path)
    if (at() !== path) return
    if (r.ok) setDirs(r.dirs ?? [])
    else setError(r.error ?? "The phone did not answer.")
  }))
  return (
    <Dialog title="Choose Folder" onClose={p.onClose} buttons={<><Button onClick={p.onClose}>Cancel</Button><Button kind="main" disabled={!dirs()} onClick={() => p.onPick(at())}>Use This Folder</Button></>}>
      <small class="dim sv-mono">{short(at())}</small>
      <div class="group sv-dirs">
        <Show when={at() !== "/"}><Line icon="Back" title="Up" onClick={() => setAt(at().replace(/\/[^/]*\/*$/, "") || "/")} /></Show>
        <For each={dirs() ?? []}>{name => <Line icon="Folder" title={name} onClick={() => setAt(`${at().replace(/\/+$/, "")}/${name}`)} />}</For>
      </div>
      <Show when={error()}><p class="bad" role="alert">{error()}</p></Show>
    </Dialog>
  )
}
