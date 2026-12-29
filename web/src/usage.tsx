// The usage of every account (UsageAll.kt), then the statistics of all chats (UsageStats.kt). The app opens the statistics as a page of
// its own; a wide window has room for both, the charts beside the list.
import { For, Index, type JSX, Show, createEffect, createMemo, createSignal, on, onCleanup, onMount } from "solid-js"
import { MARKS } from "./gen"
import { Page } from "./page"
import { type Account, type Limit, type Totals, data, send } from "./state"
import { Button, Icon, Mark } from "./ui"
import { agentName, limitWords, modelName, tokens } from "./words"
import "./usage.css"

const POLL_MS = 60_000, TOP = 6, HIGH = 90
/** Longer than mttyd waits for the answers of the accounts (8 s). */
const LOADING_MS = 15_000
const FIVE_HOURS = 5 * 3600, SEVEN_DAYS = 7 * 86400
/** The time that the statistics cover, in days. */
const RANGES = [["7 Days", 7], ["30 Days", 30], ["8 Weeks", 56], ["1 Year", 365]] as const

/** `ago` of the app (Storage.kt). */
const ago = (ms: number) => { const m = Math.floor((Date.now() - ms) / 60_000); return m < 1 ? "now" : m < 60 ? `${m} min ago` : m < 1440 ? `${Math.floor(m / 60)} h ago` : `${Math.floor(m / 1440)} d ago` }
/** Title Case for the words of a header or a row (uiTitle). */
const title = (s: string) => s.replace(/(^| )([a-z])(?=[a-z-]*( |$))/g, (_, space, c) => space + c.toUpperCase())

export default function UsagePage(p: { menu: () => void }) {
  const [now, setNow] = createSignal(Date.now() / 1000)
  const [range, setRange] = createSignal<(typeof RANGES)[number][0]>("30 Days")
  const ask = () => { if (!document.hidden) send("usage-all") }
  onMount(() => {
    ask()
    const poll = setInterval(ask, POLL_MS), tick = setInterval(() => setNow(Date.now() / 1000), 15_000)
    document.addEventListener("visibilitychange", ask)
    onCleanup(() => { clearInterval(poll); clearInterval(tick); document.removeEventListener("visibilitychange", ask) })
  })
  createEffect(() => send("usage-history", { days: RANGES.find(r => r[0] === range())![1] }))
  // A limit whose window ended: ask for the new numbers at that moment, once for each such end.
  const ended = createMemo(() => (data.accounts ?? []).flatMap(a => [a.fiveHour, a.sevenDay, ...a.windows].filter(l => l?.resets_at && l.resets_at <= now()).map(l => `${a.harness} ${l!.resets_at}`)).join())
  createEffect(on(ended, e => { if (e) ask() }, { defer: true }))
  return (
    <Page title="Usage" menu={p.menu} wide>
      <div class="us-page">
        <Show when={data.accounts} fallback={<p class="note"><span class="spin" /> Checking accounts</p>}>
          <div class="us-accounts"><For each={data.accounts!} fallback={<p class="note">No limits reported yet.</p>}>{a => <AccountCard a={a} now={now()} />}</For></div>
        </Show>
        <div class="us-stats-head"><h2>Usage Stats</h2><Segments label="Time" list={RANGES.map(r => r[0])} now={range()} onPick={setRange} /></div>
        {/* Until this range has an answer, the one before stays. */}
        <Show when={data.usageHistory} fallback={<p class="note"><span class="spin" /> Counting the tokens</p>}>
          <Show when={data.usageHistory!.days.some(d => Object.values(d.agents).some(t => t.turns > 0))} fallback={<p class="note">No chats in this time.</p>}><Stats /></Show>
        </Show>
      </div>
    </Page>
  )
}

function Segments<T extends string>(p: { label: string; list: readonly T[]; now: T; onPick: (v: T) => void }) {
  return <div class="segments us-segments" role="radiogroup" aria-label={p.label}><For each={p.list}>{o => <button type="button" role="radio" aria-checked={o === p.now} onClick={() => p.onPick(o)}>{o}</button>}</For></div>
}

type Bar = Limit & { label: string; length?: number }

function AccountCard(p: { a: Account; now: number }) {
  const all = (): Bar[] => [...(p.a.fiveHour ? [{ ...p.a.fiveHour, label: "5 hours", length: FIVE_HOURS }] : []), ...(p.a.sevenDay ? [{ ...p.a.sevenDay, label: "7 days", length: SEVEN_DAYS }] : []), ...p.a.windows]
  const ended = (l: Limit) => !!l.resets_at && l.resets_at <= p.now
  // A signed-out account gets no new numbers, so its ended limits go.
  const shown = () => all().filter(l => p.a.signedIn || !ended(l))
  const head = () => { const agent = agentName(p.a.harness.startsWith("claude_") ? "claude" : p.a.harness); return !p.a.name || p.a.name.toLowerCase() === agent.toLowerCase() ? agent : `${agent} · ${p.a.name}` }
  const foot = () => !p.a.signedIn ? "Not signed in."
    : !p.a.at ? "No data until first chat."
    : p.a.agent === "codex" ? `From latest chat, ${ago(p.a.at)}.`
    : p.a.oldSignIn ? `From ${ago(p.a.at)}. A chat with this account updates it.`
    : p.a.stale ? `Cached from ${ago(p.a.at)}.` : `Updated ${ago(p.a.at)}.`
  return (
    <div class="us-account">
      <p class="us-account-head"><Mark agent={p.a.agent} size={16} /><span>{title(head())}</span></p>
      <div class="group">
        <Index each={shown()} fallback={<div class="set-row">No limits reported</div>}>{l => <Show when={!ended(l())} fallback={<LoadingRow l={l()} oldSignIn={p.a.oldSignIn} />}><LimitRow l={l()} now={p.now} /></Show>}</Index>
      </div>
      <small>{foot()}</small>
    </div>
  )
}

/** usageIcon of the app: a window of one model or group has the icon of its length, else the one of an event. */
function LimitIcon(p: { l: Bar }) {
  const kind = () => (p.l.length === FIVE_HOURS || p.l.label.endsWith(" 5 hours") ? "Clock" : p.l.length === SEVEN_DAYS || p.l.label.endsWith(" 7 days") ? "Calendar" : "")
  return (
    <Show when={kind()} fallback={<svg class="icon" width="24" height="24" viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6h12a1.5 1.5 0 0 1 1.5 1.5v10.5a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 18V7.5A1.5 1.5 0 0 1 6 6zM4.5 10.5h15M8.5 4v4M15.5 4v4" /><path d="M13 13.5h3.5V17H13z" fill="currentColor" /></svg>}>
      <Icon name={kind()} />
    </Show>
  )
}

/** A limit whose window ended, until its new numbers come. oldSignIn: none come before a chat renews the login. */
function LoadingRow(p: { l: Bar; oldSignIn?: boolean }) {
  const [late, setLate] = createSignal(false)
  const timer = setTimeout(() => setLate(true), LOADING_MS)
  onCleanup(() => clearTimeout(timer))
  const waits = () => !late() && !p.oldSignIn
  return (
    <div class="set-row"><LimitIcon l={p.l} /><span class="grow"><b>{title(p.l.label)}</b><small>{waits() ? "Loading" : p.oldSignIn ? "Has reset" : "No new numbers yet"}</small></span><Show when={waits()}><span class="spin" /></Show></div>
  )
}

function LimitRow(p: { l: Bar; now: number }) {
  const high = () => p.l.used_percentage >= HIGH
  /** The part of the window that is over: at an even rate the bar is at this mark. */
  const pace = () => (p.l.length && p.l.resets_at ? Math.min(100, Math.max(0, (100 * (p.l.length - (p.l.resets_at - p.now))) / p.l.length)) : null)
  return (
    <div class="us-limit" classList={{ "us-high": high() }}>
      <div class="set-row"><LimitIcon l={p.l} /><span class="grow"><b>{title(p.l.label)}</b><small>{limitWords(p.l, p.now, p.l.length)}</small></span><span class="us-percent">{Math.floor(p.l.used_percentage)}%</span></div>
      <Track value={p.l.used_percentage / 100}><Show when={pace() !== null}><em style={{ left: `${Math.max(1, pace()!)}%` }} title="Even rate" /></Show></Track>
    </div>
  )
}

/** UiBar: the fill moves by transform. */
function Track(p: { value: number; color?: string; children?: JSX.Element }) {
  return <div class="us-track"><span><i style={{ transform: `translateX(${100 * Math.min(1, Math.max(0, p.value)) - 100}%)`, background: p.color }} /></span>{p.children}</div>
}

// The statistics.

type Sum = Totals & { saved?: number; unpriced?: number }
const fresh = (t: Totals) => t.input + t.output + t.cacheWrite
/** The API price, else what the agent recorded. */
const cost = (t: Sum) => t.api || t.cost || 0
const sum = (l: Sum[]) => l.reduce<Required<Sum>>((a, t) => ({ input: a.input + t.input, output: a.output + t.output, cacheRead: a.cacheRead + t.cacheRead, cacheWrite: a.cacheWrite + t.cacheWrite, cost: a.cost + (t.cost || 0), api: a.api + (t.api || 0), saved: a.saved + (t.saved || 0), unpriced: a.unpriced + (t.unpriced || 0), turns: a.turns + t.turns }), { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0, api: 0, saved: 0, unpriced: 0, turns: 0 })
const dollars = (v: number) => (v >= 1000 ? `$${Math.round(v).toLocaleString("en-US")}` : v > 0 && v < 0.01 ? "<$0.01" : `$${v.toFixed(2)}`)
const count = (n: number) => n.toLocaleString("en-US")
/** "Mon 3 Nov". */
const dayName = (day: string) => { const d = new Date(`${day}T12:00`); return `${d.toLocaleDateString("en", { weekday: "short" })} ${d.getDate()} ${d.toLocaleDateString("en", { month: "short" })}` }
/** Two accounts of one agent are one. */
const label = (k: string) => agentName(k.startsWith("claude_") ? "claude" : k)
/** The colour of an agent in a chart. A white or black mark takes the grey of the text. */
function ink(k: string) {
  const c = (MARKS as Record<string, { color: string }>)[k.startsWith("claude_") ? "claude" : k]?.color
  return !c || c === "#ffffff" || c === "#000000" ? "var(--secondary)" : c
}
const EFFORT_END = /^(.+?)(?:-|\s*\()(none|minimal|low|medium|high|xhigh|max)\)?$/i
/** A model id as a name, with no effort at its end. An id of only words ("big-pickle") gets capitals, as in the app. */
const model = (id: string) => { const n = modelName(id.trim().match(EFFORT_END)?.[1].trim() ?? id); return /^[a-z]+(-[a-z]+)+$/.test(n) ? title(n.replaceAll("-", " ")) : n }
/** The days in a row up to the last one with a reply. The day that runs now does not break it. */
function streak(turns: number[]) {
  const l = turns.at(-1) === 0 ? turns.slice(0, -1) : turns
  return l.length - 1 - l.findLastIndex(t => !t)
}

function Stats() {
  const h = () => data.usageHistory!
  const days = createMemo(() => h().days.map(d => sum(Object.values(d.agents))))
  const all = createMemo(() => sum(days()))
  const facts = createMemo(() => {
    const a = all(), l = days(), read = a.input + a.cacheRead + a.cacheWrite, score = (t: Sum) => cost(t) * 1e6 + fresh(t)
    const best = l.reduce((b, t, i) => (score(t) > score(l[b]) ? i : b), 0)
    return [
      ["Replies", count(a.turns)], ["New tokens", tokens(fresh(a))],
      ...(read > 0 ? [["From the cache", `${Math.floor((100 * a.cacheRead) / read)}%`]] : []),
      ...(a.saved > 0 ? [["Saved by the cache", dollars(a.saved)]] : []),
      ["Biggest day", dayName(h().days[best].day)], ["Days in a row", String(streak(l.map(t => t.turns)))],
    ]
  })
  // A mean from the first day with a chat.
  const mean = () => cost(all()) / (days().length - Math.max(0, days().findIndex(t => t.turns > 0)))
  return (
    <>
      <div class="us-stats">
        <div>
          <div class="us-hero"><small>At API prices</small><b>{dollars(cost(all()))}</b><small>{dollars(mean())}/day (API rate estimate)</small></div>
          <DayChart />
          <div class="us-tiles"><Index each={facts()}>{f => <div class="us-tile"><b>{f()[1]}</b><small>{f()[0]}</small></div>}</Index></div>
          <Show when={Object.keys(h().hours).length}><Hours /></Show>
        </div>
        <Places />
      </div>
      <Show when={all().unpriced > 0}><p class="us-foot">{tokens(all().unpriced)} tokens have no public price.</p></Show>
    </>
  )
}

const WHAT = ["Cost", "Tokens", "Replies"] as const

/** One bar for each day, in the colours of the agents. The pointer or the arrow keys pick a day. */
function DayChart() {
  const h = () => data.usageHistory!
  const [what, setWhat] = createSignal<(typeof WHAT)[number]>("Cost")
  const value = (t: Sum) => (what() === "Cost" ? cost(t) : what() === "Tokens" ? fresh(t) : t.turns)
  const words = (v: number) => (what() === "Cost" ? dollars(v) : what() === "Tokens" ? tokens(v) : String(v))
  const byAgent = createMemo(() => h().days.map(d => {
    const groups = new Map<string, { key: string; list: Sum[] }>()
    for (const [k, t] of Object.entries(d.agents)) { const g = groups.get(label(k)) ?? { key: k, list: [] }; g.list.push(t); groups.set(label(k), g) }
    return [...groups].map(([name, g]) => ({ name, key: g.key, t: sum(g.list) }))
  }))
  /** The agent with the most is at the bottom of each bar. */
  const order = createMemo(() => {
    const total = new Map<string, number>()
    for (const d of byAgent()) for (const a of d) total.set(a.name, (total.get(a.name) ?? 0) + value(a.t))
    return [...total].sort((a, b) => b[1] - a[1]).map(x => x[0])
  })
  const top = () => Math.max(0, ...byAgent().map(d => d.reduce((n, a) => n + value(a.t), 0))) || 1
  const n = () => byAgent().length
  const [picked, setPicked] = createSignal(0)
  createEffect(on(n, v => setPicked(v - 1)))
  const at = () => Math.min(picked(), n() - 1)
  const pick = (i: number) => setPicked(Math.max(0, Math.min(n() - 1, i)))
  const point = (e: PointerEvent & { currentTarget: HTMLElement }) => { const r = e.currentTarget.getBoundingClientRect(); pick(Math.floor((n() * (e.clientX - r.left)) / r.width)) }
  const day = () => byAgent()[at()] ?? []
  const total = () => words(day().reduce((s, a) => s + value(a.t), 0))
  return (
    <div class="group us-chart">
      <Segments label="Show" list={WHAT} now={what()} onPick={setWhat} />
      <p class="us-picked"><b>{total()}</b><span>{dayName(h().days[at()].day)}</span></p>
      <p class="us-legend"><For each={day().filter(a => value(a.t) > 0).sort((a, b) => value(b.t) - value(a.t))}>{a => <span><i style={{ background: ink(a.key) }} />{a.name} {words(value(a.t))}</span>}</For></p>
      <Show when={`${what()} ${n()}`} keyed>{_ =>
        <div class="us-bars" role="slider" tabindex="0" aria-label={what()} aria-valuemin={1} aria-valuemax={n()} aria-valuenow={at() + 1} aria-valuetext={`${dayName(h().days[at()].day)}: ${total()}`}
          onPointerDown={point} onPointerMove={point} onKeyDown={e => { const step = e.key === "ArrowLeft" ? -1 : e.key === "ArrowRight" ? 1 : 0; if (step) { e.preventDefault(); pick(at() + step) } }}>
          <Index each={byAgent()}>{(list, i) =>
            <div classList={{ on: i === at() }}><div style={{ "animation-delay": `${(150 * i) / n()}ms` }}>
              <For each={order().flatMap(name => list().filter(a => a.name === name && value(a.t) > 0))} fallback={<i class="us-none" />}>{a => <i style={{ height: `${(100 * value(a.t)) / top()}%`, background: ink(a.key) }} />}</For>
            </div></div>
          }</Index>
        </div>
      }</Show>
      <p class="us-axis"><small>{dayName(h().days[0].day)}</small><small>Today</small></p>
    </div>
  )
}

/** The hours of the day: the more replies, the brighter. */
function Hours() {
  const turns = () => Array.from({ length: 24 }, (_, i) => data.usageHistory!.hours[i]?.turns ?? 0)
  const top = () => Math.max(1, ...turns())
  return (
    <div class="group us-hours">
      <p class="us-picked"><span>When you work</span><small>Most at {String(turns().indexOf(Math.max(...turns()))).padStart(2, "0")}:00</small></p>
      <div><Index each={turns()}>{t => <i classList={{ "us-none": !t() }} style={{ opacity: t() ? 0.2 + (0.8 * t()) / top() : 1 }} />}</Index></div>
      <p class="us-axis"><For each={["00", "06", "12", "18", "24"]}>{x => <small>{x}</small>}</For></p>
    </div>
  )
}

const BY = ["Models", "Agents", "Folders"] as const

/** The models, agents or folders, the most expensive first, each with its share as a bar. */
function Places() {
  const h = () => data.usageHistory!
  const [by, setBy] = createSignal<(typeof BY)[number]>("Models")
  const [open, setOpen] = createSignal(false)
  const rows = createMemo(() => {
    const groups = new Map<string, { name: string; key: string; list: Sum[] }>()
    const put = (id: string, name: string, key: string, t: Sum) => { const g = groups.get(id) ?? { name, key, list: [] }; g.list.push(t); groups.set(id, g) }
    if (by() === "Models") for (const [k, t] of Object.entries(h().models)) put(model(k), model(k), k, t)
    if (by() === "Agents") for (const d of h().days) for (const [k, t] of Object.entries(d.agents)) put(label(k), label(k), k, t)
    if (by() === "Folders") for (const [k, t] of Object.entries(h().projects)) put(k, k.replace(/\/+$/, "").split("/").pop() || k, k, t)
    return [...groups.values()].map(g => ({ ...g, t: sum(g.list) })).sort((a, b) => cost(b.t) - cost(a.t) || fresh(b.t) - fresh(a.t))
  })
  // With no price at all the bars show the tokens.
  const share = (t: Sum) => (rows().some(r => cost(r.t) > 0) ? cost(t) : fresh(t))
  const top = () => Math.max(0, ...rows().map(r => share(r.t))) || 1
  return (
    <div class="us-places">
      <Segments label="By" list={BY} now={by()} onPick={v => { setBy(v); setOpen(false) }} />
      <div class="group">
        <For each={open() ? rows() : rows().slice(0, TOP)}>{r =>
          <div class="us-place">
            <div class="set-row">
              <Show when={by() === "Agents"}><Mark agent={r.key} size={24} /></Show>
              <Show when={by() === "Folders"}><Icon name="Folder" /></Show>
              <span class="grow"><b title={by() === "Folders" ? r.key : r.name}>{r.name}</b><small>{tokens(fresh(r.t))} new tokens · {count(r.t.turns)} replies</small></span>
              <span class="us-price" classList={{ dim: !cost(r.t) }}>{cost(r.t) > 0 ? dollars(cost(r.t)) : r.t.unpriced > 0 ? "No price" : "Free"}</span>
            </div>
            <Track value={share(r.t) / top()} color={by() === "Agents" ? ink(r.key) : "var(--accent)"} />
          </div>
        }</For>
        <Show when={rows().length > TOP}><Button kind="row" onClick={() => setOpen(!open())}>{open() ? "Show Less" : `Show All ${rows().length}`}</Button></Show>
      </div>
    </div>
  )
}
