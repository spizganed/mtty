// The usage of every account, then the tokens of all chats (UsageAll.kt and UsageStats in UiUsage.kt are the model).
import { For, Index, Show, createEffect, createMemo, createSignal, on, onCleanup, onMount } from "solid-js"
import { Choice } from "./look"
import { Page } from "./page"
import { type Account, type Limit, type Totals, data, send } from "./state"
import { Button, Icon, Mark } from "./ui"
import { ago, agentName, limitWords, modelName, tokens } from "./words"

const POLL_MS = 60_000, DAYS = 56, CHART_DAYS = 14, TOP = 5
/** Longer than mttyd waits for the answers of the accounts (8 s). */
const LOADING_MS = 15_000
const FIVE_HOURS = 5 * 3600, SEVEN_DAYS = 7 * 86400
const fresh = (t: Totals) => t.input + t.output + t.cacheWrite
const sum = (l: Totals[]): Totals => l.reduce((a, t) => ({ input: a.input + t.input, output: a.output + t.output, cacheRead: a.cacheRead + t.cacheRead, cacheWrite: a.cacheWrite + t.cacheWrite, cost: a.cost + (t.cost || 0), api: (a.api || 0) + (t.api || t.cost || 0), turns: a.turns + t.turns }), { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0, turns: 0 })

/** What the tokens cost at the public API prices. */
const dollars = (t: Totals) => (t.api || t.cost ? ` · $${(t.api || t.cost).toFixed(2)} at API prices` : "")

export default function UsagePage(p: { menu: () => void }) {
  const [now, setNow] = createSignal(Date.now() / 1000)
  const ask = () => { if (!document.hidden) send("usage-all") }
  onMount(() => {
    ask()
    send("usage-history", { days: DAYS })
    const poll = setInterval(ask, POLL_MS), tick = setInterval(() => setNow(Date.now() / 1000), 15_000)
    onCleanup(() => { clearInterval(poll); clearInterval(tick) })
  })
  // A limit whose window ended: ask for the new numbers at that moment, once for each such end.
  const ended = createMemo(() => (data.accounts ?? []).flatMap(a => [a.fiveHour, a.sevenDay, ...a.windows].filter(l => l?.resets_at && l.resets_at <= now()).map(l => `${a.harness} ${l!.resets_at}`)).join())
  createEffect(on(ended, e => { if (e) ask() }, { defer: true }))
  return (
    <Page title="Usage" detail="All agents and accounts" menu={p.menu}>
      <Show when={data.accounts} fallback={<p class="note"><span class="spin" /> Loading</p>}>
        <div class="accounts"><For each={data.accounts!} fallback={<p class="note">No limits reported yet.</p>}>{a => <AccountCard a={a} now={now()} />}</For></div>
      </Show>
      <Show when={data.usageHistory}><Stats /></Show>
      <Show when={(data.accounts ?? []).filter(a => a.agent === "claude").length > 1}><p class="note">Your Claude Code accounts share their chats, so the tokens of all of them count for the first one.</p></Show>
    </Page>
  )
}

function AccountCard(p: { a: Account; now: number }) {
  const all = () => [...(p.a.fiveHour ? [{ ...p.a.fiveHour, label: "5 hours", length: FIVE_HOURS }] : []), ...(p.a.sevenDay ? [{ ...p.a.sevenDay, label: "7 days", length: SEVEN_DAYS }] : []), ...p.a.windows.map(w => ({ ...w, length: undefined }))]
  const ended = (l: Limit) => !!l.resets_at && l.resets_at <= p.now
  // A signed-out account gets no new numbers, so its ended limits go.
  const shown = () => all().filter(l => p.a.signedIn || !ended(l))
  const name = () => { const agent = agentName(p.a.agent); return !p.a.name || p.a.name.toLowerCase() === agent.toLowerCase() ? agent : p.a.name }
  const foot = () => !p.a.signedIn ? "Not signed in."
    : !p.a.at ? "No data until first chat."
    : p.a.agent === "codex" ? `From latest chat, ${ago(p.a.at)}.`
    : p.a.stale ? `Cached from ${ago(p.a.at)}.` : `Updated ${ago(p.a.at)}.`
  return (
    <div class="card account">
      <p class="account-head"><Mark agent={p.a.agent} size={22} /><b class="grow">{name()}</b><Show when={name() !== agentName(p.a.agent)}><small>{agentName(p.a.agent)}</small></Show></p>
      <Index each={shown()} fallback={<p class="account-none">No limits reported</p>}>{l => <Show when={!ended(l())} fallback={<LoadingRow l={l()} />}><LimitRow l={l()} now={p.now} /></Show>}</Index>
      <small>{foot()}</small>
    </div>
  )
}

const limitIcon = (length?: number) => (length === FIVE_HOURS ? "Clock" : length === SEVEN_DAYS ? "Calendar" : "Chip")

/** A limit whose window ended, until its new numbers come. */
function LoadingRow(p: { l: { label: string; length?: number } }) {
  const [late, setLate] = createSignal(false)
  const timer = setTimeout(() => setLate(true), LOADING_MS)
  onCleanup(() => clearTimeout(timer))
  return (
    <div class="limit"><p><Icon name={limitIcon(p.l.length)} size={18} /><b>{p.l.label}</b><Show when={!late()}><span class="spin" /></Show></p>
      <small>{late() ? "No new numbers yet" : "Loading"}</small></div>
  )
}

function LimitRow(p: { l: Limit & { label: string; length?: number }; now: number }) {
  const pace = () => (p.l.length && p.l.resets_at ? Math.min(100, Math.max(0, (100 * (p.l.length - (p.l.resets_at - p.now))) / p.l.length)) : null)
  return (
    <div class="limit"><p><Icon name={limitIcon(p.l.length)} size={18} /><b>{p.l.label}</b><span classList={{ bad: p.l.used_percentage >= 90 }}>{Math.floor(p.l.used_percentage)}%</span></p>
      <div class="meter"><i style={{ width: `${Math.min(100, p.l.used_percentage)}%` }} classList={{ high: p.l.used_percentage >= 90 }} /><Show when={pace() !== null}><em style={{ left: `${pace()}%` }} title="An even rate would be here" /></Show></div>
      <small>{limitWords(p.l, p.now, p.l.length)}</small></div>
  )
}

const EFFORT = /^(.+?)(?:-|\s*\()(none|minimal|low|medium|high|xhigh|max)\)?$/i
function Stats() {
  const h = () => data.usageHistory!
  const [chart, setChart] = createSignal("Days")
  const [by, setBy] = createSignal("Agents")
  const [all, setAll] = createSignal(false)
  const day = (d: string) => new Date(`${d}T12:00`).toLocaleDateString("en", { weekday: "short", day: "numeric" })
  const total = (d: { agents: Record<string, Totals> }) => sum(Object.values(d.agents))
  const bars = createMemo(() => {
    if (chart() === "Hours") return Array.from({ length: 24 }, (_, i) => { const t = h().hours[i], n = t?.turns ?? 0; return { label: `${String(i).padStart(2, "0")}:00`, value: n, title: `${String(i).padStart(2, "0")}:00: ${n} replies`, detail: `${tokens(t ? fresh(t) : 0)} new tokens` } })
    const row = (label: string, t: Totals) => ({ label, value: fresh(t), title: `${label}: ${tokens(fresh(t))}`, detail: `${t.turns} replies${dollars(t)}` })
    if (chart() === "Days") return h().days.slice(-CHART_DAYS).map(d => row(day(d.day), total(d)))
    const out = []
    for (let end = h().days.length; end > 0; end -= 7) { const w = h().days.slice(Math.max(0, end - 7), end); out.unshift(row(`From ${day(w[0].day)}`, sum(w.map(total)))) }
    return out
  })
  const rows = createMemo(() => {
    const groups = new Map<string, { agent?: string; list: Totals[] }>()
    const put = (key: string, t: Totals, agent?: string) => { const g = groups.get(key) ?? { agent, list: [] }; g.list.push(t); groups.set(key, g) }
    if (by() === "Agents") for (const d of h().days) for (const [k, t] of Object.entries(d.agents)) put(agentName(k), t, k)
    if (by() === "Models") for (const [k, t] of Object.entries(h().models)) put(modelName(k.match(EFFORT)?.[1] ?? k), t)
    if (by() === "Folders") for (const [k, t] of Object.entries(h().projects)) put(k, t)
    return [...groups].map(([key, g]) => ({ key, agent: g.agent, t: sum(g.list) })).sort((a, b) => fresh(b.t) - fresh(a.t))
  })
  const cached = () => { const t = sum(h().days.map(total)), read = t.input + t.cacheRead + t.cacheWrite; return read ? Math.floor((100 * t.cacheRead) / read) : 0 }
  return (
    <Show when={h().days.some(d => fresh(total(d)) > 0)}>
      <h2>New tokens, all chats</h2>
      <div class="group">
        <Choice title="Show" list={["Days", "Weeks", "Hours"]} now={chart()} onPick={setChart} />
        <Show when={bars()} keyed>{b => <Bars list={b} first={chart() === "Hours" ? b.reduce((m, x, i) => (x.value > b[m].value ? i : m), 0) : b.length - 1} />}</Show>
        <div class="set-row"><span class="grow"><b>From the cache</b><small>Cheap and fast input, last {h().days.length} days</small></span><span>{cached()}%</span></div>
      </div>
      <h2>Where they went</h2>
      <div class="group">
        <Choice title="By" list={["Agents", "Models", "Folders"]} now={by()} onPick={v => { setBy(v); setAll(false) }} />
        <For each={all() ? rows() : rows().slice(0, TOP)}>{r => <div class="set-row"><Show when={r.agent}><Mark agent={r.agent!} size={20} /></Show><span class="grow"><b title={r.key}>{by() === "Folders" ? r.key.replace(/\/+$/, "").split("/").pop() || r.key : r.key}</b><small>{r.t.turns} replies{dollars(r.t)}</small></span><span>{tokens(fresh(r.t))}</span></div>}</For>
        <Show when={rows().length > TOP}><Button kind="row" onClick={() => setAll(!all())}>{all() ? "Show Less" : `Show All ${rows().length}`}</Button></Show>
      </div>
    </Show>
  )
}

function Bars(p: { list: { label: string; value: number; title: string; detail: string }[]; first: number }) {
  const [at, setAt] = createSignal(p.first)
  const top = Math.max(1, ...p.list.map(b => b.value))
  return (
    <div class="chart"><b>{p.list[at()]?.title}</b><small>{p.list[at()]?.detail}</small>
      <div class="bars" style={{ "touch-action": "pan-y" }} onPointerMove={e => { const r = e.currentTarget.getBoundingClientRect(); setAt(Math.max(0, Math.min(p.list.length - 1, Math.floor((p.list.length * (e.clientX - r.left)) / r.width)))) }}><For each={p.list}>{(b, i) => <button type="button" aria-label={b.title} aria-pressed={i() === at()} onFocus={() => setAt(i())} onClick={() => setAt(i())}><i style={{ height: `${Math.max(2, (100 * b.value) / top)}%` }} /></button>}</For></div>
      <p><small>{p.list[0]?.label}</small><small>{p.list.at(-1)?.label}</small></p>
    </div>
  )
}
