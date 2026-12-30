// The list of chats: the connected side panel of the menu button (SideMenu in the app). On a wide page it stays beside the chat.
import { For, Show, createEffect, createMemo, createSignal, onCleanup, onMount } from "solid-js"
import { rename } from "./rename"
import { accountUsage, firstBar } from "./chatusage"
import { keep, newAgent, newAgents } from "./home"
import { type Past, type Row, type Session, current, data, found, go, historyLoaded, link, markRead, newTerminal, page, peek, send, session, setFound, setPeek, show, start, terminal, togglePin, wake } from "./state"
import { flow, Button, Dialog, Icon, Mark, MenuItem, Popup, Swap, TOUCH, rise } from "./ui"
import { type ChatUse, OUTSIDE, openClock, type Status, type UsageBar, agentName, chatStatus, handoff, listWords, tokens, usageBars, useNow, when } from "./words"
import "./drawer.css"

/** EARLIER and HISTORY_PAGE in UiHistory.kt. */
/** These agents have a store of their own that mtty does not write to (historydelete.go). */
const KEEPS_COPY = ["hermes", "antigravity", "cursor", "grok", "deepseek"]
const SHORT = 15, SEARCH_PAGE = 40, PEEK_WAIT_MS = 15_000, USAGE_HIGH = 90
const RANK: Status[] = ["needs", "working", "failed", "done", "limit", "idle"]
const statusOf = (s: Session) => chatStatus(s, !!data.unread[s.name])
/** The chats that need you come first (activeOrder in UiTerminal.kt). */
export const activeOrder = (list: Session[]) => [...list].sort((a, b) => RANK.indexOf(statusOf(a)) - RANK.indexOf(statusOf(b)))
/** folderName in MainActivity.kt. */
const folderName = (path: string) => (path === "/root" ? "~" : path.replace(/\/+$/, "").split("/").pop() || "/")
/** Pins.of in Pins.kt: chat id, else session name. */
const pinKey = (s: Session) => s.chat || s.name
/** usageWords in UiUsage.kt. */
const usageWords = (u: UsageBar | null) => (u ? `Usage: ${u.label} ${Math.floor(u.percent)}%` : "Usage")
type Hit = Past & { snippet?: string; count?: number }
type Menu = { at: HTMLElement; cwd: string; pin: { key: string; on: boolean }; name?: { chat: string; title: string }; unread?: string; past?: Past; close?: { words: string; session: string } }
const PAGES = [["usage", "Usage", "Usage"], ["servers", "Servers", "Servers"], ["keys", "Keys", "Key"], ["settings", "Settings", "Settings"]] as const

export function Drawer(p: { onDone: () => void; close: () => void }) {
  const [q, setQ] = createSignal("")
  const [all, setAll] = createSignal(false)
  const [limit, setLimit] = createSignal(SEARCH_PAGE)
  const [menu, setMenu] = createSignal<Menu | null>(null)
  const [big, setBig] = createSignal<{ chat: Past; tokens: number } | null>(null)
  const [continueOf, setContinueOf] = createSignal<Past | null>(null)
  const [gone, setGone] = createSignal<Past | null>(null), [deleted, setDeleted] = createSignal<string[]>([])
  const [keptUsage, setKeptUsage] = createSignal<ChatUse | null>(null)

  // rememberMenuUsage in SideMenu.kt: current chat usage, kept across terminal switches, else last new-chat account.
  const chatUsage = () => { const c = current(); return c ? (data.usage[c] as ChatUse | null | undefined) ?? null : null }
  createEffect(() => { const u = chatUsage(); if (u) setKeptUsage(u) })
  createEffect(() => { if (link() === "open" && !chatUsage() && !data.accounts) send("usage-all") })
  const now = useNow(() => !!(chatUsage() ?? keptUsage())?.cache)
  const menuUsage = createMemo<ChatUse | null>(() => {
    const u = chatUsage() ?? keptUsage()
    if (u) return u
    return accountUsage(data.accounts?.find(a => a.harness === newAgent()), now() / 1000)
  })
  const firstUsage = createMemo<UsageBar | null>(() => { const u = menuUsage(); return (u && firstBar(usageBars(u, now() / 1000))) ?? null })

  /** "codex: text" keeps one agent (chatQuery in UiHistory.kt). */
  const query = createMemo(() => {
    const m = q().trim().match(/^([\w .]+):\s*(.*)$/), name = m?.[1].trim().toLowerCase()
    return name && data.harness.some(h => h.startsWith(name) || agentName(h).toLowerCase().startsWith(name)) ? { agent: name, text: m![2].trim().toLowerCase() } : { agent: "", text: q().trim().toLowerCase() }
  })
  const agentOk = (agent: string) => {
    const a = query().agent
    return !a || agent.startsWith(a) || agentName(agent).toLowerCase().startsWith(a)
  }
  const hit = (agent: string, ...words: (string | null | undefined)[]) => {
    const { text } = query()
    return agentOk(agent) && (!text || [...words, agentName(agent)].some(w => w?.toLowerCase().includes(text)))
  }
  const pins = createMemo(() => new Set(data.pins))
  const open = createMemo(() => activeOrder(data.sessions.filter(s => hit(s.window, s.title, s.name, s.path, s.project))))
  const pinnedLive = createMemo(() => open().filter(s => pins().has(pinKey(s))))
  const liveOpen = createMemo(() => open().filter(s => !pins().has(pinKey(s))))
  const terminals = createMemo(() => {
    const list = data.terminals.filter(s => hit(s.window, s.title, s.name, s.path))
    return [...list.filter(s => pins().has(pinKey(s))), ...list.filter(s => !pins().has(pinKey(s)))]
  })
  const live = createMemo(() => new Set(data.sessions.map(s => s.chat)))
  const past = createMemo(() => data.history.filter(h => !live().has(h.id) && hit(h.harness, h.title, h.project, h.cwd)))
  const pinnedEarlier = createMemo(() => past().filter(h => pins().has(h.id)))
  const unpinnedPast = createMemo(() => past().filter(h => !pins().has(h.id)))
  const outside = createMemo(() => unpinnedPast().filter(h => h.external))
  const closed = createMemo(() => unpinnedPast().filter(h => !h.external))
  /** A search of the messages finds chats whose title says nothing of it. */
  const inText = createMemo(() => {
    const f = found(), text = query().text
    return f && text.length >= 2 && f.q === text
      ? (f.list as Hit[]).filter(x => !live().has(x.id) && !deleted().includes(x.id) && agentOk(x.harness) && !past().some(h => h.id === x.id && h.harness === x.harness))
      : []
  })
  const searchMore = () => { const f = found(), text = query().text; return !!f?.more && text.length >= 2 && f.q === text && inText().length > 0 }
  const shown = () => closed().slice(0, query().text ? limit() : all() ? undefined : SHORT)
  const above = () => pinnedLive().length + pinnedEarlier().length + liveOpen().length + outside().length + terminals().length > 0
  const none = () => !above() && !closed().length && !inText().length
  const continueAgents = (h: Past) => {
    const installed = Object.keys(data.installed).length ? newAgents() : data.harness.filter(x => x !== "shell" && x !== "openrouter")
    return installed.filter(a => a !== h.harness)
  }
  createEffect(() => {
    const text = query().text
    setLimit(SEARCH_PAGE)
    if (text.length < 2) return void setFound(null)
    const timer = window.setTimeout(() => send("history-search", { q: text }), 300)
    onCleanup(() => clearTimeout(timer))
  })
  const pick = (h: Past) => { wake(h, tokens => setBig({ chat: h, tokens })); p.onDone() }
  const unreadOf = (s: Session) => (data.unread[s.name] && s.name !== current() ? s.name : undefined)
  const sessionMenu = (s: Session, closeWords: string) => (at: HTMLElement) => {
    const key = pinKey(s)
    setMenu({ at, cwd: s.path, pin: { key, on: pins().has(key) }, name: s.chat ? { chat: s.chat, title: s.title ?? "" } : undefined, unread: unreadOf(s), close: { words: closeWords, session: s.name } })
  }
  const pastMenu = (h: Past) => (at: HTMLElement) => setMenu({ at, cwd: h.cwd, pin: { key: h.id, on: pins().has(h.id) }, name: { chat: h.id, title: h.title }, past: h })
  return (
    <nav class="drawer" aria-label="Chats">
      <header class="dr-head">
        <Button kind="bar" label="Close menu" onClick={p.close}><Icon name="Menu" /></Button>
        <CatMark size={22} />
        <b class="grow">mtty</b>
      </header>
      <div class="list" ref={flow}>
        <Show when={above()}><h2 class="past-head"><Icon name="Chats" size={14} />Active</h2></Show>
        <For each={pinnedLive()}>{s => <OpenRow s={s} here={s.name === current()} pinned onPick={() => { go(s.name); p.onDone() }} onClose={() => send("kill", { session: s.name })} onMenu={sessionMenu(s, "Close Chat")} />}</For>
        <For each={pinnedEarlier()}>{h => <PastRow h={h} pinned detail={query().text ? folderName(h.cwd) : undefined} onPick={() => pick(h)} onMenu={pastMenu(h)} />}</For>
        <For each={liveOpen()}>{s => <OpenRow s={s} here={s.name === current()} onPick={() => { go(s.name); p.onDone() }} onClose={() => send("kill", { session: s.name })} onMenu={sessionMenu(s, "Close Chat")} />}</For>
        <For each={outside()}>{h => <ChatRow agent={h.harness} title={h.title || "Chat"} words="" status="idle" outside folder={`${when(h.modified)} · ${folderName(h.cwd)}`} onPick={() => pick(h)} onMenu={pastMenu(h)} />}</For>
        <Show when={terminals().length}><div class="terms"><For each={terminals()}>{s => <TermPill s={s} pinned={pins().has(pinKey(s))} onPick={() => { go(s.name); p.onDone() }} onMenu={sessionMenu(s, "Close Shell")} />}</For></div></Show>
        <Show when={!historyLoaded()}><HistorySkeleton /></Show>
        <Show when={above() && closed().length + inText().length}><h2 class="past-head"><Icon name="History" size={14} />History</h2></Show>
        <For each={shown()}>{h => <PastRow h={h} detail={query().text ? folderName(h.cwd) : undefined} onPick={() => pick(h)} onMenu={pastMenu(h)} />}</For>
        <Show when={query().text && closed().length > shown().length}><button type="button" class="past more" onClick={() => setLimit(limit() + SEARCH_PAGE)}><span class="slot"><Icon name="Down" size={16} /></span><span>Show {Math.min(SEARCH_PAGE, closed().length - shown().length)} More</span></button></Show>
        <Show when={!query().text && closed().length > SHORT}><button type="button" class="past more" aria-expanded={all()} onClick={() => setAll(!all())}><span class="slot"><Icon name="Down" size={16} class="turn" /></span><span>{all() ? "Show Less" : `Show All ${closed().length}`}</span></button></Show>
        <For each={inText()}>{h => <PastRow h={h} pinned={pins().has(h.id)} detail={h.snippet || folderName(h.cwd)} note={(h.count ?? 0) > 1 ? `${h.count} hits` : undefined} onPick={() => pick(h)} onMenu={pastMenu(h)} />}</For>
        <Show when={searchMore()}><p class="dr-more-note">Only the newest chats were searched. Type more to narrow it.</p></Show>
        <Show when={historyLoaded() && none()}><p class="note">{!q().trim() ? `No chats yet. ${TOUCH ? "Tap" : "Click"} the pen below.` : query().text.length >= 2 ? `No chat matches "${query().text}".` : "No chat matches."}</p></Show>
      </div>
      <footer>
        <label class="search"><Icon name="Search" size={18} /><input value={q()} onInput={e => setQ(e.currentTarget.value)} onKeyDown={e => { if (e.key === "Escape" && q()) { e.preventDefault(); setQ("") } }} placeholder="Search" aria-label="Search chats" /></label>
        <Button kind="main" class="round" label="New Chat" onClick={() => { go(null); p.onDone() }}><Icon name="NewChat" size={20} /></Button>
      </footer>
      <div class="places">
        <button type="button" aria-label="Terminal" title="Terminal" onClick={() => { newTerminal(session()?.path ?? terminal()?.path ?? "/root"); p.onDone() }}><Icon name="Terminal" size={22} /></button>
        <For each={PAGES}>{([id, text, icon]) => (
          <button
            type="button"
            aria-current={page() === id || (id === "settings" && page() === "look") ? "page" : undefined}
            aria-label={id === "usage" ? usageWords(firstUsage()) : text}
            title={id === "usage" ? usageWords(firstUsage()) : text}
            onClick={() => { show(id); p.onDone() }}
          >
            <Show when={id === "usage" && firstUsage()} fallback={<Icon name={icon} size={22} />}>
              {u => <UsageDial bar={u()} />}
            </Show>
          </button>
        )}</For>
      </div>
      <Popup at={() => menu()?.at} open={!!menu()} onClose={() => setMenu(null)} label="Chat options" width={220}>
        <Show when={menu()?.pin}>{pin => (
          <Button kind="row" onClick={() => { togglePin(pin().key); setMenu(null) }}>
            <PinIcon size={20} />
            <span class="grow"><span>{pin().on ? "Unpin" : "Pin"}</span></span>
          </Button>
        )}</Show>
        <Show when={menu()?.name}>{n => <MenuItem icon="Pen" text="Rename" onPick={() => { rename(n()); setMenu(null) }} />}</Show>
        <Show when={menu()?.unread}>{name => <MenuItem icon="Check" text="Mark as Read" onPick={() => { markRead(name()); setMenu(null) }} />}</Show>
        <MenuItem icon="NewChat" text="New Chat Here" onPick={() => { keep({ cwd: menu()!.cwd }); setMenu(null); go(null); p.onDone() }} />
        <Show when={menu()?.past && continueAgents(menu()!.past!).length > 0}><MenuItem icon="Next" text="Continue with…" onPick={() => { setContinueOf(menu()!.past!); setMenu(null) }} /></Show>
        <Show when={menu()?.past && !menu()!.past!.external}><MenuItem icon="Close" text="Delete Chat" bad onPick={() => { setGone(menu()!.past!); setMenu(null) }} /></Show>
        <Show when={menu()?.close}>{c => <MenuItem icon="Close" text={c().words} bad onPick={() => { send("kill", { session: c().session }); setMenu(null) }} />}</Show>
      </Popup>
      <Show when={big()}>{b => (
        <Dialog title="This chat went idle" onClose={() => setBig(null)} buttons={<><Button onClick={() => { start({ cwd: b().chat.cwd, harness: b().chat.harness }); setBig(null) }}>New Chat</Button><Button kind="main" onClick={() => { wake(b().chat, () => {}, true); setBig(null) }}>Continue Here</Button></>}>
          <p>~{tokens(b().tokens)} tokens: next message uses more of your plan.</p>
        </Dialog>
      )}</Show>
      <Show when={gone()}>{h => (
        <Dialog title="Delete Chat?" onClose={() => setGone(null)} buttons={<><Button onClick={() => setGone(null)}>Cancel</Button><Button kind="main" class="no" onClick={() => {
          send("history-delete", { harness: h().harness, id: h().id })
          if (pins().has(h().id)) togglePin(h().id)
          setDeleted([...deleted(), h().id]); setGone(null)
        }}>Delete</Button></>}><p>{h().title || "Chat"}. {KEEPS_COPY.includes(h().harness) ? `${agentName(h().harness)} can keep its own copy.` : "You cannot undo this."}</p></Dialog>
      )}</Show>
      <Show when={continueOf()}>{chat => (
        <ContinueDialog chat={chat()} agents={continueAgents(chat())} onDone={started => { setContinueOf(null); if (started) p.onDone() }} />
      )}</Show>
    </nav>
  )
}

/** The cat-ear terminal mark of mtty (LogoHead / logo_head_cut.xml). */
function CatMark(p: { size?: number }) {
  const s = () => p.size ?? 22
  return (
    <svg class="dr-cat" width={s()} height={s()} viewBox="0 0 64 64" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <g transform="translate(-22 -22)">
        <path stroke-width="3.4" d="M25.8,43.6 C25.8,36.2 26.8,29.6 28.6,25.8 C29.0,25.0 29.8,24.8 30.6,25.3 C34.8,28.1 38.2,31.6 40.8,35.8 L67.2,35.8 C69.8,31.6 73.2,28.1 77.4,25.3 C78.2,24.8 79.0,25.0 79.4,25.8 C81.2,29.6 82.2,36.2 82.2,43.6 L82.2,76.0 Q82.2,82.0 76.2,82.0 L31.8,82.0 Q25.8,82.0 25.8,76.0 Z" />
        <path stroke-width="3.4" d="M25.8,43.6 L82.2,43.6" />
        <path stroke-width="3.6" d="M44.0,55.2 L51.0,62.2 L44.0,69.2" />
        <path stroke-width="3.6" d="M55.0,69.5 L64.0,69.5" />
      </g>
    </svg>
  )
}

function PinIcon(p: { size?: number; class?: string }) {
  return <svg class={`icon ${p.class ?? ""}`} width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" aria-hidden="true"><path d="M9 4h6l-1 6 3 3H7l3-3zM12 13v7" /></svg>
}

/** UsageDial in UiUsage.kt: 24 px ring in accent (or error near limit) with integer percent inside. */
function UsageDial(p: { bar: UsageBar }) {
  const size = 24, width = 2.5, r = (size - width) / 2
  const pct = () => Math.min(100, Math.max(0, p.bar.percent))
  const high = () => p.bar.warm === undefined && p.bar.percent >= USAGE_HIGH
  return (
    <span class="dr-dial" classList={{ "dr-dial-high": high() }} aria-hidden="true">
      <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
        <circle cx={size / 2} cy={size / 2} r={r} stroke-width={width} />
        <Show when={pct() > 0}>
          <circle class="dr-dial-fill" cx={size / 2} cy={size / 2} r={r} stroke-width={width} pathLength="100" stroke-dasharray={`${pct()} 100`} transform={`rotate(-90 ${size / 2} ${size / 2})`} />
        </Show>
      </svg>
      <b>{Math.floor(p.bar.percent)}</b>
    </span>
  )
}

/** Four placeholder rows while history loads (UiSkeletonRows in UiKit.kt). */
function HistorySkeleton() {
  return (
    <div class="dr-skel" aria-busy="true" aria-label="Loading history">
      <For each={[0, 1, 2, 3]}>{i => (
        <div class="dr-skel-row">
          <span class="dr-skel-icon" />
          <div class="dr-skel-lines">
            <span class="dr-skel-bar" style={{ width: i % 2 === 0 ? "55%" : "40%" }} />
            <span class="dr-skel-bar" style={{ width: i % 2 === 0 ? "30%" : "45%" }} />
          </div>
        </div>
      )}</For>
    </div>
  )
}

/** The agent picker of "Continue with…" (ContinueIn in UiChats.kt). */
function ContinueDialog(p: { chat: Past; agents: string[]; onDone: (started: boolean) => void }) {
  const [picked, setPicked] = createSignal<string | null>(null)
  const [failed, setFailed] = createSignal(false)
  const ask = () => send("history-peek", { harness: p.chat.harness, id: p.chat.id })
  onMount(() => { if (peek()?.id !== p.chat.id || peek()?.harness !== p.chat.harness) { setPeek(null); ask() } })
  const messages = () => {
    const pk = peek()
    return pk && pk.id === p.chat.id && pk.harness === p.chat.harness ? pk.messages : null
  }
  createEffect(() => {
    const to = picked()
    if (!to) return
    const list = messages()
    if (list) {
      const rows: Row[] = list.map((m, i) => ({ key: `p${i}`, id: `p${i}`, kind: m.role === "user" ? "user" : "reply", text: m.text }))
      start({ cwd: p.chat.cwd, harness: to, text: handoff(agentName(p.chat.harness), rows) }, p.chat.title || agentName(to))
      p.onDone(true)
      return
    }
    const t = window.setTimeout(() => { setPicked(null); setFailed(true) }, PEEK_WAIT_MS)
    onCleanup(() => clearTimeout(t))
  })
  return (
    <Dialog title="Continue with" onClose={() => p.onDone(false)} buttons={<Button onClick={() => p.onDone(false)}>Cancel</Button>}>
      <p>A new chat starts in {folderName(p.chat.cwd)} with the messages of this one. This one stays.</p>
      <div class="dr-agents">
        <For each={p.agents}>{a => (
          <Button kind="row" disabled={picked() !== null} onClick={() => { if (failed()) { setFailed(false); if (!messages()) ask() } setPicked(a) }}>
            <Mark agent={a} size={22} />
            <span class="grow">{agentName(a)}</span>
            <Show when={picked() === a}><span class="spin" /></Show>
          </Button>
        )}</For>
      </div>
      <Show when={failed()}><p class="bad">Could not load messages. No chat started. {TOUCH ? "Tap" : "Click"} an agent to try again.</p></Show>
    </Dialog>
  )
}

/** The right click, the menu key and a long press: the menu of a row. */
const menuOf = (open?: (at: HTMLElement) => void) => (e: MouseEvent & { currentTarget: HTMLElement }) => { if (open) { e.preventDefault(); open(e.currentTarget) } }

/** An open chat with what mttyd says of it. The new chat screen shows the same row. */
export function OpenRow(p: { s: Session; here?: boolean; pinned?: boolean; onPick: () => void; onClose?: () => void; onMenu?: (at: HTMLElement) => void }) {
  const status = () => statusOf(p.s)
  // The mark says what works and what is done. Words come only for what the user must do something about (rowWords in ChatStatus.kt).
  const said = () => (p.s.external ? ([OUTSIDE, "idle"] as [string, Status]) : ["idle", "working", "done"].includes(status()) ? (["", status()] as [string, Status]) : listWords(p.s, status()))
  const now = useNow(() => !!p.s.startedAt)
  const open = () => (p.s.startedAt ? openClock(now() - p.s.startedAt) : undefined)
  return <ChatRow agent={p.s.window} title={p.s.title || "New Chat"} words={said()[0]} said={said()[1]} status={status()} outside={!!p.s.external} folder={folderName(p.s.path)} open={open()} here={p.here} pinned={p.pinned} onPick={p.onPick} onClose={p.onClose} onMenu={p.onMenu} />
}

/** An open chat, or one that runs outside mtty: the mark, the title, the state with the folder, and the state as a mark. */
function ChatRow(p: { agent: string; title: string; words: string; said?: Status; status: Status; folder: string; open?: string; outside?: boolean; here?: boolean; pinned?: boolean; onPick: () => void; onClose?: () => void; onMenu?: (at: HTMLElement) => void }) {
  return (
    <div ref={rise} class="chat-row" classList={{ here: p.here, needs: p.status === "needs", outside: p.outside }} onContextMenu={menuOf(p.onMenu)}>
      <button type="button" class="open-main" aria-current={p.here ? "page" : undefined} onClick={p.onPick}>
        <span class="slot"><Mark agent={p.agent} size={18} /></span>
        <span class="grow">
          <b class="dr-row-title"><Show when={p.pinned}><PinIcon size={14} class="dr-pin" /></Show><Swap text={p.title} /></b>
          <small><Show when={p.words}><Swap class={p.outside ? "" : `st st-${p.said ?? p.status}${p.status === "idle" ? " seen" : ""}`} text={p.words} /> · </Show>{p.folder}</small>
        </span>
        <Show when={p.open}><small class={`dr-open${p.status === "idle" ? "" : ` st-${p.status}`}`}>{p.open}</small></Show>
        <span class={`end st-${p.status}`}><Show when={!p.outside} fallback={<Icon name="Laptop" size={14} />}><Show when={p.status === "done" || p.status === "failed"} fallback={<i role="img" aria-label={p.status} />}><Icon name={p.status === "done" ? "Check" : "Close"} size={14} /></Show></Show></span>
      </button>
      <Show when={p.onClose}><Button kind="bar" class="small no" label="Close Chat" onClick={p.onClose}><Icon name="Close" size={16} /></Button></Show>
    </div>
  )
}

/** A closed chat: its title and time. A search adds why it is there. */
function PastRow(p: { h: Past; pinned?: boolean; detail?: string; note?: string; onPick: () => void; onMenu: (at: HTMLElement) => void }) {
  return (
    <button type="button" class="past" onClick={p.onPick} onContextMenu={menuOf(p.onMenu)}>
      <span class="slot"><Mark agent={p.h.harness} size={15} /></span>
      <span class="grow dr-words">
        <span class="dr-row-title"><Show when={p.pinned}><PinIcon size={14} class="dr-pin" /></Show><span>{p.h.title || "Chat"}</span></span>
        <Show when={p.detail}><small>{p.detail}</small></Show>
      </span>
      <small classList={{ bad: !!p.h.failed }}>{p.note ?? when(p.h.modified)}</small>
    </button>
  )
}

function TermPill(p: { s: Session; pinned?: boolean; onPick: () => void; onMenu: (at: HTMLElement) => void }) {
  return (
    <div class="term-pill" classList={{ here: p.s.name === current() }} onContextMenu={menuOf(p.onMenu)}>
      <button type="button" aria-current={p.s.name === current() ? "page" : undefined} title={p.s.path.replace("/root", "~")} onClick={p.onPick}>
        <Show when={p.s.window !== "shell"} fallback={p.pinned ? <PinIcon size={14} /> : <Icon name="Terminal" size={14} />}><Mark agent={p.s.window} size={14} /></Show>
        <span class="grow">{(p.s.title !== p.s.path && !(p.s.window === "shell" && p.s.title === p.s.name) && p.s.title) || (p.s.window === "shell" ? p.s.path.replace("/root", "~") || "Terminal" : "New Chat")}</span>
      </button>
      <Button kind="bar" class="small no" label="Close Shell" onClick={() => send("kill", { session: p.s.name })}><Icon name="Close" size={16} /></Button>
    </div>
  )
}
