// The list of chats: the connected side panel of the menu button (SideMenu in the app). On a wide page it stays beside the chat.
import { For, Show, createEffect, createMemo, createSignal } from "solid-js"
import { keep } from "./home"
import { type Past, type Session, current, data, found, go, newTerminal, page, send, session, setFound, show, start, terminal, wake } from "./state"
import { Button, Dialog, Icon, Mark, MenuItem, Popup, Swap, TOUCH, rise } from "./ui"
import { OUTSIDE, type Status, agentName, chatStatus, listWords, tokens, when } from "./words"
import "./drawer.css"

/** EARLIER and HISTORY_PAGE in UiHistory.kt. */
const SHORT = 15, SEARCH_PAGE = 40
const RANK: Status[] = ["needs", "working", "failed", "done", "limit", "idle"]
const statusOf = (s: Session) => chatStatus(s, !!data.unread[s.name])
/** The chats that need you come first (activeOrder in UiTerminal.kt). */
export const activeOrder = (list: Session[]) => [...list].sort((a, b) => RANK.indexOf(statusOf(a)) - RANK.indexOf(statusOf(b)))
/** folderName in MainActivity.kt. */
const folderName = (path: string) => (path === "/root" ? "~" : path.replace(/\/+$/, "").split("/").pop() || "/")
type Hit = Past & { snippet?: string; count?: number }
type Menu = { at: HTMLElement; cwd: string; close?: { words: string; session: string } }
const PAGES = [["usage", "Usage", "Usage"], ["servers", "Servers", "Servers"], ["look", "Look", "Look"]] as const

export function Drawer(p: { onDone: () => void; close: () => void }) {
  const [q, setQ] = createSignal("")
  const [all, setAll] = createSignal(false)
  const [limit, setLimit] = createSignal(SEARCH_PAGE)
  const [menu, setMenu] = createSignal<Menu | null>(null)
  const [big, setBig] = createSignal<{ chat: Past; tokens: number } | null>(null)
  /** "codex: text" keeps one agent (chatQuery in UiHistory.kt). */
  const query = createMemo(() => {
    const m = q().trim().match(/^([\w .]+):\s*(.*)$/), name = m?.[1].trim().toLowerCase()
    return name && data.harness.some(h => h.startsWith(name) || agentName(h).toLowerCase().startsWith(name)) ? { agent: name, text: m![2].toLowerCase() } : { agent: "", text: q().trim().toLowerCase() }
  })
  const hit = (agent: string, ...words: (string | null | undefined)[]) => {
    const { agent: a, text } = query()
    return (!a || agent.startsWith(a) || agentName(agent).toLowerCase().startsWith(a)) && (!text || [...words, agentName(agent)].some(w => w?.toLowerCase().includes(text)))
  }
  const open = createMemo(() => activeOrder(data.sessions.filter(s => hit(s.window, s.title, s.name, s.path, s.project))))
  const terminals = createMemo(() => data.terminals.filter(s => hit(s.window, s.title, s.name, s.path)))
  const live = createMemo(() => new Set(data.sessions.map(s => s.chat)))
  const past = createMemo(() => data.history.filter(h => !live().has(h.id) && hit(h.harness, h.title, h.project, h.cwd)))
  const closed = () => past().filter(h => !h.external)
  /** A search of the messages finds chats whose title says nothing of it. */
  const inText = createMemo(() => (found()?.q === q().trim() ? (found()!.list as Hit[]).filter(f => !live().has(f.id) && !past().some(h => h.id === f.id)) : []))
  const shown = () => closed().slice(0, query().text ? limit() : all() ? undefined : SHORT)
  const none = () => !open().length && !past().length && !inText().length && !terminals().length
  let timer = 0
  createEffect(() => {
    const text = q().trim()
    clearTimeout(timer)
    setLimit(SEARCH_PAGE)
    if (query().text.length < 2) return void setFound(null)
    timer = window.setTimeout(() => send("history-search", { q: text }), 300)
  })
  const pick = (h: Past) => { wake(h, tokens => setBig({ chat: h, tokens })); p.onDone() }
  return (
    <nav class="drawer" aria-label="Chats">
      <header><Button kind="bar" label="Close menu" onClick={p.close}><Icon name="Menu" /></Button><b class="grow">mtty Remote</b></header>
      <div class="list">
        <For each={open()}>{s => <OpenRow s={s} here={s.name === current()} onPick={() => { go(s.name); p.onDone() }} onClose={() => send("kill", { session: s.name })}
          onMenu={at => setMenu({ at, cwd: s.path, close: { words: "Close Chat", session: s.name } })} />}</For>
        <For each={past().filter(h => h.external)}>{h => <ChatRow agent={h.harness} title={h.title || "Chat"} words="" status="idle" outside folder={`${when(h.modified)} · ${folderName(h.cwd)}`} onPick={() => pick(h)} onMenu={at => setMenu({ at, cwd: h.cwd })} />}</For>
        <Show when={terminals().length}><div class="terms"><For each={terminals()}>{s => <TermPill s={s} onPick={() => { go(s.name); p.onDone() }} onMenu={at => setMenu({ at, cwd: s.path, close: { words: "Close Shell", session: s.name } })} />}</For></div></Show>
        <Show when={closed().length + inText().length && open().length + terminals().length + past().length - closed().length}><h2 class="past-head"><Icon name="History" size={14} />History</h2></Show>
        <For each={shown()}>{h => <PastRow h={h} detail={query().text ? folderName(h.cwd) : undefined} onPick={() => pick(h)} onMenu={at => setMenu({ at, cwd: h.cwd })} />}</For>
        <Show when={query().text && closed().length > shown().length}><button type="button" class="past more" onClick={() => setLimit(limit() + SEARCH_PAGE)}><span class="slot"><Icon name="Down" size={16} /></span><span>Show {Math.min(SEARCH_PAGE, closed().length - shown().length)} More</span></button></Show>
        <Show when={!query().text && closed().length > SHORT}><button type="button" class="past more" aria-expanded={all()} onClick={() => setAll(!all())}><span class="slot"><Icon name="Down" size={16} class="turn" /></span><span>{all() ? "Show Less" : `Show All ${closed().length}`}</span></button></Show>
        <For each={inText()}>{h => <PastRow h={h} detail={h.snippet || folderName(h.cwd)} note={(h.count ?? 0) > 1 ? `${h.count} hits` : undefined} onPick={() => pick(h)} onMenu={at => setMenu({ at, cwd: h.cwd })} />}</For>
        <Show when={none()}><p class="note">{!q().trim() ? `No chats yet. ${TOUCH ? "Tap" : "Click"} the pen below.` : query().text.length >= 2 ? `No chat matches "${query().text}".` : "No chat matches."}</p></Show>
      </div>
      <footer>
        <label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} onKeyDown={e => { if (e.key === "Escape" && q()) { e.preventDefault(); setQ("") } }} placeholder="Search" aria-label="Search chats" /></label>
        <Button kind="main" class="round" label="New Chat" onClick={() => { go(null); p.onDone() }}><Icon name="NewChat" size={20} /></Button>
      </footer>
      <div class="places">
        <button type="button" onClick={() => { newTerminal(session()?.path ?? terminal()?.path ?? "/root"); p.onDone() }}><Icon name="Terminal" size={20} />Terminal</button>
        <For each={PAGES}>{([id, text, icon]) => <button type="button" aria-current={page() === id ? "page" : undefined} onClick={() => { show(id); p.onDone() }}><Icon name={icon} size={20} />{text}</button>}</For>
      </div>
      <Popup at={() => menu()?.at} open={!!menu()} onClose={() => setMenu(null)} label="Chat options" width={220}>
        <MenuItem icon="NewChat" text="New Chat Here" onPick={() => { keep({ cwd: menu()!.cwd }); setMenu(null); go(null); p.onDone() }} />
        <Show when={menu()?.close}>{c => <MenuItem icon="Close" text={c().words} bad onPick={() => { send("kill", { session: c().session }); setMenu(null) }} />}</Show>
      </Popup>
      <Show when={big()}>{b => (
        <Dialog title="This chat went idle" onClose={() => setBig(null)} buttons={<><Button onClick={() => { start({ cwd: b().chat.cwd, harness: b().chat.harness }); setBig(null) }}>New Chat</Button><Button kind="main" onClick={() => { wake(b().chat, () => {}, true); setBig(null) }}>Continue Here</Button></>}>
          <p>~{tokens(b().tokens)} tokens: next message uses more of your plan.</p>
        </Dialog>
      )}</Show>
    </nav>
  )
}

/** The right click, the menu key and a long press: the menu of a row. */
const menuOf = (open?: (at: HTMLElement) => void) => (e: MouseEvent & { currentTarget: HTMLElement }) => { if (open) { e.preventDefault(); open(e.currentTarget) } }

/** An open chat with what mttyd says of it. The new chat screen shows the same row. */
export function OpenRow(p: { s: Session; here?: boolean; onPick: () => void; onClose?: () => void; onMenu?: (at: HTMLElement) => void }) {
  const status = () => statusOf(p.s)
  const said = () => (p.s.external ? ([OUTSIDE, "idle"] as [string, Status]) : listWords(p.s, status()))
  const time = () => (p.s.replyAt && status() === "idle" && !p.s.external ? ` · ${when(p.s.replyAt)}` : "")
  return <ChatRow agent={p.s.window} title={p.s.title || "New Chat"} words={said()[0]} said={said()[1]} status={status()} outside={!!p.s.external} folder={folderName(p.s.path) + time()} here={p.here} onPick={p.onPick} onClose={p.onClose} onMenu={p.onMenu} />
}

/** An open chat, or one that runs outside mtty: the mark, the title, the state with the folder, and the state as a mark. */
function ChatRow(p: { agent: string; title: string; words: string; said?: Status; status: Status; folder: string; outside?: boolean; here?: boolean; onPick: () => void; onClose?: () => void; onMenu?: (at: HTMLElement) => void }) {
  return (
    <div ref={rise} class="chat-row" classList={{ here: p.here, needs: p.status === "needs", outside: p.outside }} onContextMenu={menuOf(p.onMenu)}>
      <button type="button" class="open-main" aria-current={p.here ? "page" : undefined} onClick={p.onPick}>
        <span class="slot"><Mark agent={p.agent} size={18} /></span>
        <span class="grow"><b><Swap text={p.title} /></b><small><Show when={p.words}><Swap class={p.outside ? "" : `st st-${p.said ?? p.status}${p.status === "idle" ? " seen" : ""}`} text={p.words} /> · </Show>{p.folder}</small></span>
        <span class={`end st-${p.status}`}><Show when={!p.outside} fallback={<Icon name="Laptop" size={14} />}><i /></Show></span>
      </button>
      <Show when={p.onClose}><Button kind="bar" class="small no" label="Close Chat" onClick={p.onClose}><Icon name="Close" size={16} /></Button></Show>
    </div>
  )
}

/** A closed chat: its title and time. A search adds why it is there. */
function PastRow(p: { h: Past; detail?: string; note?: string; onPick: () => void; onMenu: (at: HTMLElement) => void }) {
  return (
    <button type="button" class="past" onClick={p.onPick} onContextMenu={menuOf(p.onMenu)}>
      <span class="slot"><Mark agent={p.h.harness} size={15} /></span>
      <span class="grow dr-words"><span>{p.h.title || "Chat"}</span><Show when={p.detail}><small>{p.detail}</small></Show></span>
      <small classList={{ today: !p.note && !p.h.failed && new Date(p.h.modified).toDateString() === new Date().toDateString(), bad: !!p.h.failed }}>{p.note ?? when(p.h.modified)}</small>
    </button>
  )
}

function TermPill(p: { s: Session; onPick: () => void; onMenu: (at: HTMLElement) => void }) {
  return (
    <div class="term-pill" classList={{ here: p.s.name === current() }} onContextMenu={menuOf(p.onMenu)}>
      <button type="button" aria-current={p.s.name === current() ? "page" : undefined} title={p.s.path.replace("/root", "~")} onClick={p.onPick}><Show when={p.s.window !== "shell"} fallback={<Icon name="Terminal" size={14} />}><Mark agent={p.s.window} size={14} /></Show><span class="grow">{(p.s.title !== p.s.path && p.s.title) || (p.s.window === "shell" ? p.s.path.replace("/root", "~") || "Terminal" : p.s.name)}</span></button>
      <Button kind="bar" class="small no" label="Close Shell" onClick={() => send("kill", { session: p.s.name })}><Icon name="Close" size={16} /></Button>
    </div>
  )
}
