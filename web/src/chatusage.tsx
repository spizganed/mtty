// The usage of one chat (UiUsage.kt): the ring in the bar of the chat, and the view that it opens. What the user hid, moved or
// turned to bars is kept in this browser (UsageLook and UsageOrder of the app). RAM is not here: mttyd sends it to no PC.
import "./chatusage.css"
import { For, type JSX, Show, createMemo, createRoot, createSignal, onCleanup, onMount } from "solid-js"
import { type Account, type Limit, closeReview, current, data, openSide, review, roomy, send, session, show, side } from "./state"
import { Button, Icon, Popup, Switch as Toggle, reduced } from "./ui"
import { type ChatUse, type UsageBar, forecastClock, paceWords, tokens, uiTitle, usageBars, useNow } from "./words"

/** A limit at or above this percent shows in the error color (GLASS_USAGE_HIGH). */
const HIGH = 90
/** The sections under the limits, as USAGE_PARTS. */
const PARTS = [["s:cost", "Cost of this chat"]] as const

type Kept = { hidden: string[]; order: string[]; bars: boolean; number: boolean }
const KEY = "mtty.usage"
const read = (): Kept => {
  // The number is on by default here: the user wants it in the button.
  const none = { hidden: [], order: [], bars: false, number: true }
  try { return { ...none, ...JSON.parse(localStorage.getItem(KEY) ?? "{}") } } catch { return none }
}
const [kept, setKept] = createSignal<Kept>(read())
function keep(part: Partial<Kept>) {
  setKept({ ...kept(), ...part })
  try { localStorage.setItem(KEY, JSON.stringify(kept())) } catch { /* it holds until the page closes */ }
}
const toggle = (key: string) => keep({ hidden: kept().hidden.includes(key) ? kept().hidden.filter(k => k !== key) : [...kept().hidden, key] })
/** A bar that has no place yet keeps its usual place after the ones that have one. */
const sorted = (bars: UsageBar[]) => { const at = (b: UsageBar) => { const i = kept().order.indexOf(b.key); return i < 0 ? 999 : i }; return [...bars].sort((a, b) => at(a) - at(b)) }

/** The bar on the usage buttons, of the chat and of the list of chats: the first one that is not hidden. */
export const firstBar = (bars: UsageBar[]) => sorted(bars).find(b => !kept().hidden.includes(b.key))

const liveLimit = (l: Limit | null | undefined, now: number) => (l && (!l.resets_at || l.resets_at > now) ? l : null)
/** The limits of an account as the usage of a chat. */
export function accountUsage(a: Account | undefined, now: number): ChatUse | null {
  if (!a) return null
  const fiveHour = liveLimit(a.fiveHour, now), sevenDay = liveLimit(a.sevenDay, now)
  const windows = a.windows.filter(w => !w.resets_at || w.resets_at > now)
  if (!fiveHour && !sevenDay && !windows.length) return null
  return { model: a.agent, modelId: null, effort: null, context: null, fiveHour, sevenDay, windows }
}

/** The usage of the chat on screen. The limits belong to its account: they are there before the chat says any, after a restart too. */
const use = createRoot(() => createMemo((): ChatUse | null | undefined => {
  const u = data.usage[current()!] as ChatUse | null | undefined
  if (u?.fiveHour || u?.sevenDay || u?.windows?.length) return u
  const own = accountUsage(data.accounts?.find(a => a.harness === session()?.window), Date.now() / 1000)
  return own ? { ...own, ...u, fiveHour: own.fiveHour, sevenDay: own.sevenDay, windows: own.windows, model: u?.model ?? own.model } : u
}))
const high = (b: UsageBar) => b.warm === undefined && b.percent >= HIGH
const value = (b: UsageBar) => b.value ?? `${Math.floor(b.percent)}%`

const GLYPHS: Record<string, string> = {
  stats: "M5 20v-7M12 20V4M19 20v-10", accounts: "M12 4a8 8 0 1 0 8 8h-8z M15 3.5a6.5 6.5 0 0 1 5.5 5.5h-5.5z", pin: "M9 4h6l-1 6 3 3H7l3-3z M12 13v7",
  money: "M3.5 7h17v10h-17z M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z", week: "M6 6h12v13.5H6z M6 10.5h12M9 4v4M15 4v4", bolt: "M13 3L5 13.5h6L10 21l8-10.5h-6z",
  drag: "M5 9h14M5 15h14", eye: "M3 12s3.5-6 9-6 9 6 9 6-3.5 6-9 6-9-6-9-6z M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z", eyeOff: "M3 12s3.5-6 9-6 9 6 9 6-3.5 6-9 6-9-6-9-6z M4 4l16 16",
}
const Glyph = (p: { name: string; size?: number }) => <svg class="icon" width={p.size ?? 22} height={p.size ?? 22} viewBox="0 0 24 24" aria-hidden="true"><path d={GLYPHS[p.name]} /></svg>
/** usageIcon of the app. */
function BarIcon(p: { k: string }) {
  const own = () => (p.k === "5h" || p.k.endsWith(" 5 hours") ? "Clock" : p.k === "context" ? "Usage" : "")
  const glyph = () => (p.k === "7d" || p.k.endsWith(" 7 days") || p.k.startsWith("w:") ? "week" : "bolt")
  return <Show when={own()} fallback={<Glyph name={glyph()} />}><Icon name={own()} size={22} /></Show>
}

/** A ring that fills clockwise from the top. `mark`: a dot where an even rate would be now. */
function Ring(p: { size: number; width: number; fill: number; mark?: number; high?: boolean; children?: JSX.Element }) {
  const r = () => (p.size - p.width) / 2
  const at = (f: number) => { const a = 2 * Math.PI * f - Math.PI / 2; return [p.size / 2 + r() * Math.cos(a), p.size / 2 + r() * Math.sin(a)] }
  return (
    <span class="cu-ring" classList={{ "cu-high": p.high }} style={{ width: `${p.size}px`, height: `${p.size}px` }}>
      <svg width={p.size} height={p.size} aria-hidden="true">
        <circle cx={p.size / 2} cy={p.size / 2} r={r()} stroke-width={p.width} />
        <Show when={p.fill > 0}><circle class="cu-fill" cx={p.size / 2} cy={p.size / 2} r={r()} stroke-width={p.width} pathLength="100" stroke-dasharray={`${Math.min(100, p.fill)} 100`} transform={`rotate(-90 ${p.size / 2} ${p.size / 2})`} /></Show>
        <Show when={p.mark !== undefined}><circle class="cu-mark" cx={at(p.mark! / 100)[0]} cy={at(p.mark! / 100)[1]} r={p.width * 0.6} stroke-width={p.width * 0.25} /></Show>
      </svg>
      <b>{p.children}</b>
    </span>
  )
}

/**
 * The usage button of a chat: a ring for the first limit that is not hidden (UiUsageButton). On a wide window it opens the view
 * beside the chat, else in a popup.
 */
export function UsageButton() {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const now = useNow(() => !!use()?.cache)
  const first = () => (use() ? sorted(usageBars(use(), now() / 1000)).find(b => !kept().hidden.includes(b.key)) : undefined)
  const beside = () => side() === "usage" && !review()
  const press = () => {
    if (!roomy()) return void setOpen(true)
    const on = !beside()
    closeReview()
    openSide(on ? "usage" : null)
  }
  return (<>
    <Button ref={at} kind="bar" label={first() ? `Usage: ${first()!.label} ${Math.floor(first()!.percent)}%` : "Usage"} aria-pressed={roomy() ? beside() : undefined} onClick={press}>
      <Ring size={kept().number ? 28 : 22} width={2.5} fill={first()?.percent ?? 0} high={!!first() && high(first()!)}>{kept().number && first() ? Math.floor(first()!.percent) : ""}</Ring>
    </Button>
    <Popup at={() => at} open={open() && !roomy()} onClose={() => setOpen(false)} label="Usage" width={360}>
      <ChatUsage bare onLeave={() => setOpen(false)} />
    </Popup>
  </>)
}

/** The view of UiUsage: the first limit as a big ring, the others as tiles, or all with bars. Then the pages, and the cost. */
export function ChatUsage(p: { bare?: boolean; onLeave?: () => void }) {
  onMount(() => { send("usage-refresh"); send("usage-all") })
  const now = useNow()
  const [editing, setEditing] = createSignal(false)
  const agent = () => session()?.window ?? ""
  const known = () => agent().startsWith("claude") || agent() === "codex" || agent() === "antigravity"
  const state = createMemo(() => {
    const u = use(), reported = usageBars(u, now() / 1000).filter(b => b.key !== "context" || !!u?.context)
    // The agent reports its limits and its context only after a while: the bars that it will report show until then.
    const expected = [...(known() ? [["5h", "5 hours"], ["7d", "7 days"]] : []), ...(agent() && agent() !== "shell" && (!u || known()) ? [["context", "Context"]] : [])]
    const waiting = expected.filter(([k]) => !reported.some(b => b.key === k)).map(([key, label]): UsageBar => ({ key, label, percent: 0, detail: "Waiting for the agent", value: "–" }))
    return sorted([...reported, ...waiting])
  })
  const by = createMemo(() => new Map(state().map(b => [b.key, b])))
  const keys = createMemo(() => state().map(b => b.key), [], { equals: (a, b) => a.join("\n") === b.join("\n") })
  const shown = createMemo(() => (editing() ? keys() : keys().filter(k => !kept().hidden.includes(k))))
  const bar = (k: string) => createMemo<UsageBar>(old => by().get(k) ?? old!)
  const cost = () => (kept().hidden.includes("s:cost") ? undefined : use()?.cost ?? undefined)

  const move = (key: string, to: number) => {
    const list = [...keys()], from = list.indexOf(key)
    if (to < 0 || to >= list.length || from === to) return
    list.splice(to, 0, ...list.splice(from, 1))
    keep({ order: list })
  }
  let box!: HTMLDivElement, stop: (() => void) | undefined
  onCleanup(() => stop?.())
  const drag = (key: string, e: PointerEvent) => {
    e.preventDefault()
    const over = (m: PointerEvent) => {
      const rows = [...box.querySelectorAll<HTMLElement>("[data-key]")]
      const to = rows.findIndex(r => { const c = r.getBoundingClientRect(); return m.clientY >= c.top && m.clientY < c.bottom })
      if (to >= 0) move(key, to)
    }
    stop = () => { removeEventListener("pointermove", over); removeEventListener("pointerup", stop!); removeEventListener("pointercancel", stop!) }
    addEventListener("pointermove", over)
    addEventListener("pointerup", stop)
    addEventListener("pointercancel", stop)
  }
  const stats = () => {
    p.onLeave?.()
    show("usage")
    // The page comes with its own code: wait for its heading.
    let tries = 0
    const find = () => { const h = document.querySelector(".us-stats-head"); if (h) h.scrollIntoView(); else if (tries++ < 120) requestAnimationFrame(find) }
    requestAnimationFrame(find)
  }

  return (
    <div ref={box} class="cu-view" classList={{ "cu-bare": p.bare }}>
      <Show when={!keys().length}><p class="note">This agent reports no limits.</p></Show>
      <Show when={editing()}>
        <div class="segments cu-segments" role="radiogroup" aria-label="Limits as">
          <For each={["Rings", "Bars"]}>{o => <button type="button" role="radio" aria-checked={(o === "Bars") === kept().bars} onClick={() => keep({ bars: o === "Bars" })}>{o}</button>}</For>
        </div>
      </Show>
      <Show when={!editing() && !kept().bars} fallback={
        <Show when={shown().length}>
          <div class="group">
            <For each={shown()}>{k => {
              const b = bar(k)
              return (
                <div class="cu-row" classList={{ "cu-edit": editing() && !reduced(), "cu-high": high(b()) }} data-key={k}>
                  <div class="cu-line">
                    <Show when={editing()} fallback={<BarIcon k={k} />}>
                      <button type="button" class="cu-handle" aria-label={`Move ${b().label}`} onPointerDown={e => drag(k, e)}
                        onKeyDown={e => { if (e.key === "ArrowUp" || e.key === "ArrowDown") { e.preventDefault(); e.stopPropagation(); const at = e.currentTarget; move(k, keys().indexOf(k) + (e.key === "ArrowUp" ? -1 : 1)); at.focus() } }}><Glyph name="drag" /></button>
                    </Show>
                    <span class="grow">
                      <span>{uiTitle(b().label)}<Show when={editing() && k === keys().find(x => !kept().hidden.includes(x))}><em class="cu-pill"><Glyph name="pin" size={12} />On the button</em></Show></span>
                      <small>{b().detail}</small>
                    </span>
                    <Show when={editing()} fallback={<b class="cu-value">{value(b())}</b>}>
                      <Button kind="bar" class="cu-eye" label={`${kept().hidden.includes(k) ? "Show" : "Hide"} ${b().label}`} onClick={() => { toggle(k) }}><Glyph name={kept().hidden.includes(k) ? "eyeOff" : "eye"} /></Button>
                    </Show>
                  </div>
                  <Show when={!editing()}>
                    <div class="cu-bar"><span><i style={{ transform: `translateX(${Math.min(100, Math.max(0, b().percent)) - 100}%)` }} /></span><Show when={b().pace !== undefined}><em style={{ left: `${b().pace}%` }} title="Even rate" /></Show></div>
                    <Show when={paceWords(b(), now() / 1000)}>{w => <small class="cu-pace">{w()}</small>}</Show>
                  </Show>
                </div>
              )
            }}</For>
          </div>
        </Show>
      }>
        <Show when={shown()[0]} keyed>{k => {
          const b = bar(k)
          return (
            <div class="cu-first" role="group" aria-label={`${b().label} ${value(b())}`}>
              <Ring size={148} width={12} fill={b().percent} mark={b().pace} high={high(b())}>{value(b())}</Ring>
              <strong>{uiTitle(b().label)}</strong>
              <small>{b().detail}</small>
              <Show when={paceWords(b(), now() / 1000)}>{w => <small classList={{ "cu-out": !!b().runsOut }}>{w()}</small>}</Show>
            </div>
          )
        }}</Show>
        <div class="cu-tiles">
          <For each={shown().slice(1)}>{k => {
            const b = bar(k)
            return (
              <div class="cu-tile">
                <Ring size={48} width={4} fill={b().percent} mark={b().pace} high={high(b())}>{value(b())}</Ring>
                <span><strong>{uiTitle(b().label)}</strong><small>{b().detail}{b().runsOut ? ` · runs out ${forecastClock(b().runsOut!, now() / 1000)}` : ""}</small></span>
              </div>
            )
          }}</For>
        </div>
      </Show>
      <Show when={editing()} fallback={<>
        <div class="group">
          <button type="button" class="set-row cu-go" onClick={stats}><Glyph name="stats" /><span class="grow">Usage Stats</span><Icon name="Next" size={18} /></button>
          <button type="button" class="set-row cu-go" onClick={() => { p.onLeave?.(); show("usage") }}><Glyph name="accounts" /><span class="grow">All Agents and Accounts</span><Icon name="Next" size={18} /></button>
          <button type="button" class="set-row cu-go" onClick={() => setEditing(true)}><Icon name="Pen" size={22} /><span class="grow">Customize</span></button>
        </div>
        <Show when={cost() !== undefined}>
          <div class="group">
            <div class="set-row"><Glyph name="money" /><span class="grow"><b>Cost of this chat</b><Show when={use()?.tokens}>{t => <small>{tokens(t())} tokens</small>}</Show></span><span class="cu-value">${cost()!.toFixed(cost()! >= 0.01 || cost() === 0 ? 2 : 4)}</span></div>
          </div>
        </Show>
      </>}>
        <h3 class="cu-head">Sections</h3>
        <div class="group">
          <For each={PARTS}>{([k, label]) => <div class="set-row"><span class="grow">{label}</span><Toggle label={label} on={!kept().hidden.includes(k)} onChange={() => toggle(k)} /></div>}</For>
        </div>
        <div class="group"><div class="set-row"><span class="grow">Number in the usage button</span><Toggle label="Number in the usage button" on={kept().number} onChange={on => keep({ number: on })} /></div></div>
        <Button kind="main" onClick={() => setEditing(false)}>Done</Button>
      </Show>
    </div>
  )
}
