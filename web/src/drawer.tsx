// The list of chats: the connected side panel of the menu button (SideMenu in the app). On a wide page it stays beside the chat.
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import { type Past, type Session, current, data, found, go, newTerminal, page, send, session, setFound, show, start, terminal, wake } from "./state"
import { Button, Dialog, Icon, Mark, Swap, rise } from "./ui"
import { OUTSIDE, type Status, chatStatus, listWords, tokens, when } from "./words"

const SHORT = 20
const PAGES = [["usage", "Usage", "Usage"], ["servers", "Servers", "Servers"], ["look", "Look", "Look"]] as const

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
  const closed = () => past().filter(h => !h.external)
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
      <header><Button kind="bar" label="Close menu" onClick={p.close}><Icon name="Menu" /></Button><b class="grow">mtty Remote</b><Button kind="bar" label="New Terminal" onClick={() => { newTerminal(session()?.path ?? terminal()?.path ?? "/root"); p.onDone() }}><Icon name="Terminal" /></Button></header>
      <div class="list">
        <For each={open()}>{s => {
          const status = () => chatStatus(s, !!data.unread[s.name])
          const said = () => (s.external ? ([OUTSIDE, "idle"] as [string, Status]) : listWords(s, status()))
          return <ChatRow agent={s.window} title={s.title || s.name} words={said()[0]} said={said()[1]} status={status()} outside={!!s.external} folder={s.project ?? s.path} here={s.name === current()} onPick={() => { go(s.name); p.onDone() }} onClose={() => send("kill", { session: s.name })} />
        }}</For>
        <For each={past().filter(h => h.external)}>{h => <ChatRow agent={h.harness} title={h.title} words={OUTSIDE} status="idle" outside folder={h.project ?? h.cwd} onPick={() => pick(h)} />}</For>
        <Show when={terminals().length}><div class="terms"><For each={terminals()}>{s => <TermPill s={s} onPick={() => { go(s.name); p.onDone() }} />}</For></div></Show>
        <Show when={closed().length}>
          <Show when={open().length || terminals().length || past().length > closed().length}><h2 class="past-head"><Icon name="History" size={14} />History</h2></Show>
          <For each={all() || needle() ? closed() : closed().slice(0, SHORT)}>{h => (
            <button type="button" class="past" onClick={() => pick(h)}><span class="slot"><Mark agent={h.harness} size={15} /></span><span class="grow">{h.title}</span><small classList={{ today: new Date(h.modified).toDateString() === new Date().toDateString() }}>{when(h.modified)}</small></button>
          )}</For>
          <Show when={!needle() && closed().length > SHORT}><button type="button" class="past more" aria-expanded={all()} onClick={() => setAll(!all())}><span class="slot"><Icon name="Down" size={16} class="turn" /></span><span>{all() ? "Show Less" : `Show All ${closed().length}`}</span></button></Show>
        </Show>
        <Show when={needle() && !open().length && !past().length && !terminals().length}><p class="note">No chat matches.</p></Show>
        <Show when={!needle() && !open().length && !past().length && !terminals().length}><p class="note">No chats yet. Tap the pen below.</p></Show>
      </div>
      <footer>
        <label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} onKeyDown={e => { if (e.key === "Escape" && q()) { e.preventDefault(); setQ("") } }} placeholder="Search" aria-label="Search chats" /></label>
        <Button kind="main" class="round" label="New Chat" onClick={() => { go(null); p.onDone() }}><Icon name="NewChat" size={20} /></Button>
      </footer>
      <div class="places"><For each={PAGES}>{([id, text, icon]) => <button type="button" aria-current={page() === id ? "page" : undefined} onClick={() => { show(id); p.onDone() }}><Icon name={icon} size={20} />{text}</button>}</For></div>
      <Show when={big()}>{b => (
        <Dialog title="This chat went idle" onClose={() => setBig(null)} buttons={<><Button onClick={() => { start({ cwd: b().chat.cwd, harness: b().chat.harness }); setBig(null) }}>New Chat</Button><Button kind="main" onClick={() => { wake(b().chat, () => {}, true); setBig(null) }}>Continue Here</Button></>}>
          <p>~{tokens(b().tokens)} tokens: next message uses more of your plan.</p>
        </Dialog>
      )}</Show>
    </nav>
  )
}

/** An open chat, or one that runs outside mtty: the mark, the title, the state with the folder, and the state as a mark. */
function ChatRow(p: { agent: string; title: string; words: string; said?: Status; status: Status; folder: string; outside?: boolean; here?: boolean; onPick: () => void; onClose?: () => void }) {
  return (
    <div ref={rise} class="chat-row" classList={{ here: p.here, needs: p.status === "needs", outside: p.outside }}>
      <button type="button" class="open-main" aria-current={p.here ? "page" : undefined} onClick={p.onPick}>
        <span class="slot"><Mark agent={p.agent} size={18} /></span>
        <span class="grow"><b><Swap text={p.title} /></b><small><Show when={p.words}><Swap class={p.outside ? "" : `st st-${p.said ?? p.status}${p.status === "idle" ? " seen" : ""}`} text={p.words} /> · </Show>{p.folder}</small></span>
        <span class={`end st-${p.status}`}><Show when={!p.outside} fallback={<Icon name="Laptop" size={14} />}><i /></Show></span>
      </button>
      <Show when={p.onClose}><Button kind="bar" class="small no" label="Close Chat" onClick={p.onClose}><Icon name="Close" size={16} /></Button></Show>
    </div>
  )
}

function TermPill(p: { s: Session; onPick: () => void }) {
  return (
    <div class="term-pill" classList={{ here: p.s.name === current() }}>
      <button type="button" aria-current={p.s.name === current() ? "page" : undefined} title={p.s.path.replace("/root", "~")} onClick={p.onPick}><Show when={p.s.window !== "shell"} fallback={<Icon name="Terminal" size={14} />}><Mark agent={p.s.window} size={14} /></Show><span class="grow">{(p.s.title !== p.s.path && p.s.title) || (p.s.window === "shell" ? p.s.path.replace("/root", "~") || "Terminal" : p.s.name)}</span></button>
      <Button kind="bar" class="small no" label="Close Shell" onClick={() => send("kill", { session: p.s.name })}><Icon name="Close" size={16} /></Button>
    </div>
  )
}
