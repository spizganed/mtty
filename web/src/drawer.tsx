// The list of chats: the connected side panel of the menu button (SideMenu in the app). On a wide page it stays beside the chat.
import { For, Show, createEffect, createMemo, createRoot, createSignal } from "solid-js"
import { type Past, type Session, current, data, found, go, newTerminal, send, session, setFound, terminal, wake } from "./state"
import { Button, Dialog, Icon, Mark, MenuItem, Popup, Swap, rise } from "./ui"
import { chatStatus, statusWords, when } from "./words"

const SHORT = 20
export const THEMES = [{ id: "oled", label: "OLED" }, { id: "dark", label: "Dark" }, { id: "light", label: "Light" }]
const [theme, setTheme] = createSignal(localStorage.getItem("mtty.theme") ?? "oled")
createRoot(() => createEffect(() => { document.documentElement.dataset.theme = theme(); localStorage.setItem("mtty.theme", theme()) }))

export function Drawer(p: { onDone: () => void; close: () => void }) {
  const [q, setQ] = createSignal("")
  const [all, setAll] = createSignal(false)
  const [big, setBig] = createSignal<{ chat: Past; tokens: number } | null>(null)
  const needle = () => q().trim().toLowerCase()
  const open = createMemo(() => data.sessions.filter(s => (s.title ?? s.name).toLowerCase().includes(needle()) || (s.project ?? "").toLowerCase().includes(needle())))
  const terminals = createMemo(() => data.terminals.filter(s => `${s.title ?? ""} ${s.name} ${s.path}`.toLowerCase().includes(needle())))
  const past = createMemo(() => {
    const live = new Set(data.sessions.map(s => s.chat))
    const list = data.history.filter(h => !live.has(h.id) && (h.title.toLowerCase().includes(needle()) || (h.project ?? "").toLowerCase().includes(needle())))
    // A search of the messages finds chats whose title says nothing of it.
    const more = found()?.q === q().trim() ? found()!.list.filter(f => !live.has(f.id) && !list.some(h => h.id === f.id)) : []
    return [...list, ...more]
  })
  let timer = 0
  createEffect(() => {
    const text = q().trim()
    clearTimeout(timer)
    if (text.length < 2) return void setFound(null)
    timer = window.setTimeout(() => send("history-search", { q: text }), 300)
  })
  const pick = (h: Past) => { wake(h, tokens => setBig({ chat: h, tokens })); p.onDone() }
  return (
    <nav class="drawer" aria-label="Chats">
      <header><Button kind="bar" label="Close the menu" onClick={p.close}><Icon name="Menu" /></Button><b class="grow">mtty</b><Button kind="bar" label="New terminal" onClick={() => { newTerminal(session()?.path ?? terminal()?.path ?? "/root"); p.onDone() }}><Icon name="Terminal" /></Button></header>
      <div class="list">
        <Show when={open().length}><h2>Open <span>{open().length}</span></h2><For each={open()}>{s => <OpenCard s={s} onPick={() => { go(s.name); p.onDone() }} />}</For></Show>
        <Show when={terminals().length}><h2 class="quiet">Terminals</h2><For each={terminals()}>{s => <TermRow s={s} onPick={() => { go(s.name); p.onDone() }} />}</For></Show>
        <Show when={past().length}><h2 class="quiet">Earlier</h2>
          <For each={all() || needle() ? past() : past().slice(0, SHORT)}>{h => (
            <button type="button" class="past" onClick={() => pick(h)}><Mark agent={h.harness} size={18} quiet /><span class="grow">{h.title}</span><small>{h.project ? `${h.project} · ` : ""}{when(h.modified)}</small></button>
          )}</For>
          <Show when={!all() && !needle() && past().length > SHORT}><button type="button" class="past more" onClick={() => setAll(true)}><Icon name="Down" size={16} /><span>Show all</span></button></Show>
        </Show>
        <Show when={needle() && !open().length && !past().length && !terminals().length}><p class="note">Nothing found.</p></Show>
      </div>
      <footer>
        <Look />
        <label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} onKeyDown={e => e.key === "Escape" && setQ("")} placeholder="Search chats" /></label>
        <Button kind="main" class="square" label="New chat" onClick={() => { go(null); p.onDone() }}><Icon name="Pen" size={20} /></Button>
      </footer>
      <Show when={big()}>{b => (
        <Dialog title="Wake this big chat?" onClose={() => setBig(null)} buttons={<><Button onClick={() => setBig(null)}>Cancel</Button><Button kind="main" onClick={() => { wake(b().chat, () => {}, true); setBig(null) }}>Wake It</Button></>}>
          <p>It has about {Math.round(b().tokens / 1000)}K tokens. Your first message sends all of them again at the full price.</p>
        </Dialog>
      )}</Show>
    </nav>
  )
}

function OpenCard(p: { s: Session; onPick: () => void }) {
  const status = () => chatStatus(p.s, !!data.unread[p.s.name])
  return (
    <div ref={rise} class="chat-card" classList={{ here: p.s.name === current() }}>
      <button type="button" class="open-main" aria-current={p.s.name === current() ? "page" : undefined} onClick={p.onPick}>
        <span class={`face st-${status()}`} classList={{ on: status() === "working" }}><Mark agent={p.s.window} size={22} /></span>
        <span class="grow"><b><Swap text={p.s.title || p.s.name} /></b><small><Swap class={`st st-${status()}`} text={statusWords(p.s, status())} /> · {p.s.project ?? p.s.path}</small></span>
      </button>
      <Button kind="bar" class="small" label="Put to sleep" onClick={() => send("kill", { session: p.s.name })}><Icon name="Sleep" size={18} /></Button>
    </div>
  )
}

function TermRow(p: { s: Session; onPick: () => void }) {
  return (
    <div class="term-row" classList={{ here: p.s.name === current() }}>
      <button type="button" class="past" aria-current={p.s.name === current() ? "page" : undefined} onClick={p.onPick}><Show when={p.s.window !== "shell"} fallback={<Icon name="Terminal" size={18} />}><Mark agent={p.s.window} size={18} /></Show><span class="grow">{(p.s.title !== p.s.path && p.s.title) || (p.s.window === "shell" ? "Terminal" : p.s.name)}</span><small>{p.s.path.replace("/root", "~")}</small></button>
      <Button kind="bar" class="small" label="Close the terminal" onClick={() => send("kill", { session: p.s.name })}><Icon name="Close" size={16} /></Button>
    </div>
  )
}

function Look() {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  return (
    <>
      <Button ref={at} kind="bar" label="Look" onClick={() => setOpen(true)}><Icon name="Settings" /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Look" width={200}><For each={THEMES}>{t => <MenuItem text={t.label} on={t.id === theme()} onPick={() => setTheme(t.id)} />}</For></Popup>
    </>
  )
}
