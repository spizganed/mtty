// The chat: its bar, the rows, the approval card. UiChatRows.kt and UiToolCards.kt are the model.
import "./chat.css"
import "./pc.css"
import { KeyNeeded } from "./keys"
import { rename } from "./rename"
import { UsageButton } from "./chatusage"
import { Portal } from "solid-js/web"
import { For, Index, type JSX, Match, Show, Switch, createEffect, createMemo, createRoot, createSignal, on, onCleanup, onMount, untrack } from "solid-js"
import { createStore } from "solid-js/store"
import { type FileChange, turnChanges } from "./changes"
import { Composer } from "./composer"
import { REVEAL } from "./gen"
import { Hello } from "./home"
import { look } from "./prefs"
import { Code, Diff, Markdown } from "./md"
import { type FormQuestion, type Prompt, type Row, current, data, edit, forget, image, openReview, openSide, closeReview, quiet, review, roomy, side, say, send, session, stepText, type StepFile, setLook, startHere, beside, go, newTerminal, start } from "./state"
import { CHAT_SPEED, hide, show } from "./motion"
import { Button, CheckMark, CopyButton, CrossMark, Fold, Icon, Mark, MenuItem, Popup, Shimmer, Swap, Wave, copy, glideToEnd, glides, leaving, reduced, rise, enter, TOUCH } from "./ui"
import { contextWords, LONG_TOOL_MS, OWNER, type Status, type Sub, openClock, agentName, askLabel, askPhrase, backgroundTasks, chatStatus, clock, command, editTexts, expiryWords, filePath, folderName, isEdit, isHelper, isMonitor, isService, lineFacts, runFacts, runNames, runTitle, running, shellParts, statusWords, stepHead, stepNews, subagentLine, subagentTitle, subagents, taskClock, taskElapsed, taskExpiry, taskTitle, useNow, IDLE_AFTER_MS, handoff, runAgainPrompt, shellBroken, stoppedCalls, type Fact } from "./words"

/** The rows of the chat on screen, with the calls that get no result any more marked as stopped. */
const chatRows = createRoot(() => {
  const idleNow = () => { const s = session(); return !!s && !s.busy && !s.prompt }
  const [idle, setIdle] = createSignal(false)
  // Idle counts after a moment, and at once when the chat opens idle.
  createEffect(on(() => [current(), idleNow()] as const, ([name, now], before) => {
    if (!now || before?.[0] !== name) return void setIdle(now)
    const t = setTimeout(setIdle, IDLE_AFTER_MS, true)
    onCleanup(() => clearTimeout(t))
  }))
  return createMemo(() => (current() ? stoppedCalls(data.rows[current()!] ?? [], idle() && idleNow(), session()?.helpers ?? 0) : []))
})

export function Chat(p: { menu: () => void }) {
  return (
    <section class="chat" classList={{ home: !current() }} aria-label="Chat" inert={!!review() && !roomy()}>
      <Bar menu={p.menu} />
      <Show when={current()} keyed fallback={<Hello />}>{name => <Rows name={name} rows={chatRows()} />}</Show>
      <div class="dock">
        <Show when={current()}><KeyNeeded session={current()!} /></Show>
        <Show when={session()?.prompt} keyed>{prompt => <Ask prompt={prompt} />}</Show>
        <Composer />
      </div>
    </section>
  )
}

/** The subagents of the chat on screen. */
export const helpers = () => subagents(chatRows(), data.delegates[current()!] ?? [], session())

function Bar(p: { menu: () => void }) {
  const s = session
  const status = () => (s() ? chatStatus(s()!, false) : "idle")
  const [menu, setMenu] = createSignal(false)
  let title!: HTMLDivElement
  return (
    <header class="bar">
      <Button kind="bar" label="Open menu" onClick={p.menu}><Icon name="Menu" /></Button>
      <Show when={current()}>
        {/* The title opens the menu of the chat (DESIGN.md). */}
        <div ref={title} class="bar-title ch-title" role="button" tabindex="0" aria-label="Chat options" aria-haspopup="dialog" aria-expanded={menu()}
          onClick={() => setMenu(true)} onKeyDown={e => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); setMenu(true) } }}>
          <h1><Swap text={s() ? s()!.title || "New Chat" : current() ?? ""} /><Icon name="Down" size={16} /></h1>
          <Show when={s()}>
            <p><span class={status() === "idle" ? "" : `st-${status()}`}><Swap text={[statusWords(s()!, status()), folderName(s()!.path)].filter(Boolean).join(" · ")} /></span><Show when={s()!.startedAt}>{at => <OpenFor at={at()} status={status()} />}</Show><Show when={contextWords(data.usage[current()!])}>{w => <span class="ch-context"> · {w()}</span>}</Show></p>
          </Show>
        </div>
        <Popup at={() => title} open={menu()} onClose={() => setMenu(false)} label="Chat" width={300}><ChatMenu close={() => setMenu(false)} /></Popup>
        <Show when={roomy() && s()}><SideButtons /></Show>
        <UsageButton />
      </Show>
    </header>
  )
}

/** What the menu of the app has and a PC may do, in its order (UiChat.kt). Pin and Rename are kept on the phone only. */
function ChatMenu(p: { close: () => void }) {
  const s = session
  const pick = (f: () => void) => () => { p.close(); f() }
  const canTerminal = () => { const x = s(); return !!x?.path && (x.caps?.terminal ?? x.window !== "deepseek") }
  const canSummarize = () => chatRows().some(r => r.kind === "user" || (r.kind === "reply" && !!r.text?.trim()))
  /** The commands of the agent no longer start: a restart fixes that and keeps the chat and its mode. */
  const restart = () => {
    const x = s()!
    send("kill", { session: x.name })
    start({ cwd: x.path, harness: x.window, resume: x.chat, name: x.name, headless: x.headless, ...(x.mode ? { mode: x.mode, bypass: x.mode === "bypassPermissions" } : {}) }, "Restarting")
  }
  /** The shell that is in the folder of the chat, else a new one: beside the chat on a wide window, else a page of its own. */
  const terminalHere = () => {
    const x = s()!, shell = data.terminals.find(t => t.name === beside[x.name]) ?? data.terminals.find(t => t.window === "shell" && t.path === x.path)
    if (roomy()) { closeReview(); openSide("terminal") }
    if (!shell) newTerminal(x.path, roomy() ? x.name : null)
    else if (!roomy()) go(shell.name)
  }
  return (<>
    <Show when={s() && !s()!.external && s()!.chat && shellBroken(chatRows())}><Item glyph="again" text="Restart Agent" onPick={pick(restart)} /></Show>
    <Show when={s()?.chat}>{chat => <MenuItem icon="Pen" text="Rename" onPick={pick(() => rename({ chat: chat(), title: s()!.title ?? "" }))} />}</Show>
    <Show when={canTerminal()}><MenuItem icon="Terminal" text="Terminal Here" onPick={pick(terminalHere)} /></Show>
    <Show when={s() && canSummarize()}><Item glyph="spark" text="Summarize into New Chat" onPick={pick(() => start({ cwd: s()!.path, harness: s()!.window, text: handoff(agentName(s()!.window), chatRows()) }, "New chat from this one"))} /></Show>
    <Show when={canTerminal() || canSummarize()}><hr class="ch-line" /></Show>
    <MenuItem icon="Close" text="Close Chat" bad onPick={pick(() => send("kill", { session: current() }))} />
  </>)
}

/** MenuItem for an icon that only the chat has. */
const Item = (p: { glyph: keyof typeof GLYPHS; text: string; onPick: () => void }) => (
  <Button kind="row" onClick={p.onPick}><Glyph name={p.glyph} size={20} /><span class="grow"><span>{p.text}</span></span></Button>
)

/** What can stand beside the chat: only what this chat has. */
function SideButtons() {
  const rows = chatRows
  const changed = createMemo(() => rows().some(r => r.kind === "tool" && (isEdit(r) || !!changedBy(r).length)) || Object.values(data.changes[current()!] ?? {}).some(l => l.length))
  const agents = createMemo(() => rows().some(isHelper) || !!data.delegates[current()!]?.length)
  const pick = (name: "agents" | "terminal") => () => {
    const on = side() !== name || !!review()
    closeReview()
    openSide(on ? name : null)
  }
  const at = (name: string) => !review() && side() === name
  return (<>
    <Show when={changed()}><Button kind="bar" label="Changed Files" aria-pressed={!!review()} onClick={() => (review() ? closeReview() : openReview(current()!, ""))}><Icon name="Difference" size={22} /></Button></Show>
    <Show when={agents()}><Button kind="bar" label="Subagents" aria-pressed={at("agents")} onClick={pick("agents")}><Icon name="Helper" size={22} /></Button></Show>
    <Button kind="bar" label="Terminal" aria-pressed={at("terminal")} onClick={pick("terminal")}><Icon name="Terminal" size={22} /></Button>
  </>)
}

// ---- rows

/** Steps in a row are one card. The words of the agent, a helper and a service stand alone. */
type Block = { key: string; rows: Row[]; run: boolean }
const alone = (r: Row) => isHelper(r) || isService(r) || r.name === "TodoWrite"

export function blocksOf(rows: Row[]) {
  const out = new Map<string, Block>()
  let run: Block | undefined
  for (const r of rows) {
    const step = r.kind === "tool" && !alone(r)
    if (step && run && look["chat.toolSteps"] === "Compact") run.rows.push(r)
    else { const b = { key: r.key, rows: [r], run: step }; out.set(r.key, b); run = step ? b : undefined }
  }
  return out
}

/** How many rows a chat opens with, and how many more each time. */
const ROWS = 40
function Rows(p: { name: string; rows: Row[] }) {
  let box!: HTMLDivElement, inner!: HTMLDivElement
  const [away, setAway] = createSignal(false)
  const blocks = createMemo(() => blocksOf(p.rows))
  // Strings keep the element of a row when the list is made again.
  // A long chat opens with its end: all rows at once would hold the page for a second. The older ones come while the user scrolls up.
  let first: string | undefined
  const [older, more] = createSignal(0)
  const keys = createMemo(() => {
    older()
    const all = [...blocks().keys()], at = first === undefined ? -1 : all.indexOf(first), end = Math.max(0, all.length - ROWS)
    const from = at < 0 ? end : Math.min(at, end)
    first = all[from]
    return from ? all.slice(from) : all
  })
  const loadOlder = () => {
    const all = [...blocks().keys()], at = all.indexOf(first!)
    if (at <= 0) return
    first = all[Math.max(0, at - ROWS)]
    const below = box.scrollHeight - box.scrollTop
    more(n => n + 1)
    box.scrollTop = before = box.scrollHeight - below
  }
  const busy = () => { const s = session(); return !!s?.busy && !s.prompt }
  const changes = createMemo(() => !look["chat.diffSummary"] ? new Map<string, FileChange[]>() : turnChanges(p.rows, busy(), data.changes[p.name], data.marks[p.name], data.steps[p.name]))

  const down = (smooth = false) => { if (smooth) glideToEnd(box); else box.scrollTop = box.scrollHeight }
  onMount(() => {
    down()
    // In the frame that grew, before it is drawn.
    const o = new ResizeObserver(() => { if (!away() && !glides(box)) down() })
    o.observe(inner)
    o.observe(box)
    onCleanup(() => o.disconnect())
  })
  // A new row glides into view; many at once (a history) are there at once.
  createEffect(on(() => p.rows.length, (n, was = n) => { if (!away() && was && n > was && n - was <= 3) down(true) }, { defer: true }))
  // The user sent something: the end of the chat comes back.
  createEffect(on(() => p.rows.filter(r => r.sent === "sending").length, n => { if (n) { setAway(false); down(true) } }, { defer: true }))
  let before = 0
  const scrolled = () => {
    const gap = box.scrollHeight - box.scrollTop - box.clientHeight
    if (box.scrollTop < before - 1 && gap > 60) setAway(true)
    else if (gap < 40) setAway(false)
    before = box.scrollTop
    if (box.scrollTop < box.clientHeight) loadOlder()
  }
  return (
    <div class="rows-wrap">
      <Tasks name={p.name} rows={p.rows} />
      <div ref={box} class="rows" onScroll={scrolled} tabindex="-1">
        <div ref={inner} class="rows-in" role="log" aria-live="polite" aria-busy={busy()}>
          <Show when={data.loaded[p.name] || p.rows.length} fallback={<p class="note">Loading</p>}>
            <For each={keys()}>{key => <RowView key={key} block={() => blocks().get(key)} files={changes().get(key)} />}</For>
          </Show>
          <Working name={p.name} rows={p.rows} />
        </div>
      </div>
      <Show when={away()}><button type="button" ref={el => { queueMicrotask(() => show(el, "scale(.6)")); leaving(el, x => hide(x, "scale(.6)")) }} class="b b-latest" onClick={() => { setAway(false); down(true) }}><Icon name="Down" size={18} />Latest</button></Show>
    </div>
  )
}

/** Seconds of a turn before the working row shows its time, and seconds with no sign before it says so. */
const TIME_AFTER_S = 10, QUIET_S = 60

/** What the chat does while no card says it: the mark, the words and the time of the turn (UiWorkingRow). */
function Working(p: { name: string; rows: Row[] }) {
  const s = session
  const turn = () => p.rows.findLastIndex(r => r.kind === "user" && !r.id.startsWith("mine-"))
  const since = () => p.rows.slice(Math.max(0, turn()))
  const spins = () => since().some(r => r.kind === "tool" && r.result === undefined)
  const agents = createMemo(() => helpers().filter(x => x.working).length)
  const detail = () => data.working[p.name] || null
  const asks = () => !!s()?.prompt
  const shown = () => !asks() && ((agents() > 0 && !spins()) || ((typeof data.working[p.name] === "string" || !!s()?.busy) && (!spins() || !!detail())))
  const many = () => !asks() && agents() > 0 && !spins()
  const waiting = () => !detail() && !many() && since().some(r => r.kind === "tool" && isMonitor(r))
  // The last sign of life: a new row, more text or another state.
  const sign = createMemo(() => { p.rows.length; p.rows[p.rows.length - 1]?.text; data.working[p.name]; return Date.now() })
  const now = useNow(() => shown() && !detail() && !many())
  const words = () => {
    if (detail()) return detail()!
    if (many()) return agents() === 1 ? "1 subagent working" : `${agents()} subagents working`
    if (waiting()) return "Waiting"
    const quiet = Math.floor((now() - sign()) / 1000)
    return quiet >= QUIET_S ? `Still working, last sign ${Math.floor(quiet / 60)} min ago` : "Thinking"
  }
  const took = () => {
    const ts = p.rows[turn()]?.ts, sec = ts ? Math.floor((now() - ts) / 1000) : 0
    return !detail() && !many() && !waiting() && sec >= TIME_AFTER_S && sec < 86_400 ? (sec < 60 ? `${sec} s` : `${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, "0")}`) : ""
  }
  return (
    <Show when={shown()}>
      <div ref={rise} class="working">
        <Show when={waiting()} fallback={<Wave size={22} />}><Spinner /></Show>
        <span class="grow" classList={{ bad: !!detail(), "ch-many": many() }}><For each={[words()]}>{w => <span class="ch-words" ref={el => enter(el, [{ opacity: 0 }, { opacity: 1 }], 140)}><Show when={!detail()} fallback={w}><Shimmer text={w} /></Show></span>}</For></span>
        <Show when={took()}><small class="ch-clock">{took()}</small></Show>
      </div>
    </Show>
  )
}

/** Icons of the Material set that only the chat has. */
const GLYPHS = {
  again: ["M19 12a7 7 0 1 1-2.3-5.2", "M17.5 3.5v4h-4"],
  spark: ["M11 4l1.8 5.2L18 11l-5.2 1.8L11 18l-1.8-5.2L4 11l5.2-1.8z", "M18 15v5M15.5 17.5h5"],
  shield: ["M12 3.5l7 2.5v5.5c0 4.3-2.9 7.4-7 9-4.1-1.6-7-4.7-7-9V6z"],
  bell: ["M6 17v-6a6 6 0 0 1 12 0v6z", "M4.5 17h15M10.5 20h3"],
  done: ["M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z", "M8.5 12.2l2.4 2.4 4.6-4.8"],
  now: ["M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z", "M12 10.5a1.5 1.5 0 1 0 0 3a1.5 1.5 0 1 0 0-3z"],
  todo: ["M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z"],
  failed: ["M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z", "M12 8v5M12 16h.01"],
  eye: ["M3 12s3.5-6 9-6 9 6 9 6-3.5 6-9 6-9-6-9-6z", "M12 9.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0-5z"],
}
const Glyph = (p: { name: keyof typeof GLYPHS; size?: number; class?: string }) => (
  <svg class={`icon ${p.class ?? ""}`} width={p.size ?? 18} height={p.size ?? 18} viewBox="0 0 24 24" aria-hidden="true"><For each={GLYPHS[p.name]}>{d => <path d={d} />}</For></svg>
)

/** How long a chat is open. */
function OpenFor(p: { at: number; status: Status }) {
  const now = useNow()
  return <span class={`ch-open${p.status === "idle" ? "" : ` st-${p.status}`}`}> · {openClock(now() - p.at)}</span>
}

/** The mark of a step that runs: it turns into the check or the cross. */
const Spinner = () => <span class="ch-spin" role="img" aria-label="Running step" />

/** The time of a step or a task that runs. Only this text changes each second. */
function Clock(p: { t: Row }) {
  const now = useNow()
  return <small class="ch-clock">{taskClock(p.t, now())}</small>
}

/** What runs for long, over the start of the chat (RunningPill), and the list of it (UiShells). */
function Tasks(p: { name: string; rows: Row[] }) {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const s = session
  const may = () => { const x = s(); return !!x && (x.busy || !!x.shellTools?.length || !!x.cronTools?.length || !!x.subagentShells?.length || p.rows.some(r => r.name === "ScheduleWakeup" && (taskExpiry(r, Date.now()) ?? 0) > Date.now())) }
  const now = useNow(may)
  const list = createMemo<Row[]>(old => {
    const next = may() ? backgroundTasks(p.rows, s()!, now()) : []
    return next.length === old.length && next.every((t, i) => t === old[i] || (t.id === old[i].id && !!t.input?.[OWNER])) ? old : next
  }, [])
  const label = () => (list().length === 1 ? taskTitle(list()[0]) : list().every(isMonitor) ? `${list().length} monitors` : `${list().length} tasks`)
  const oldest = () => [...list()].filter(t => t.ts).sort((a, b) => a.ts! - b.ts!)[0] ?? list()[0]
  createEffect(() => { if (!list().length) setOpen(false) })
  return (
    <Show when={list().length}>
      <button ref={el => { at = el; queueMicrotask(() => show(el, "scale(.8)")); leaving(el, x => hide(x, "scale(.8)")) }} type="button" class="ch-pill" aria-label="Running tasks" onClick={() => setOpen(true)}>
        <TaskMark t={list()[0]} /><b>{label()}</b><Clock t={oldest()} />
      </button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Running tasks" width={420}>
        <div class="ch-tasks"><For each={list()}>{t => <Task t={t} />}</For></div>
      </Popup>
    </Show>
  )
}

const TaskMark = (p: { t: Row }) => (
  <span class="ch-mark" classList={{ blue: p.t.name === "CronCreate" || p.t.name === "ScheduleWakeup", violet: p.t.name !== "ScheduleWakeup" && isMonitor(p.t), still: p.t.name === "CronCreate" }}>
    <Show when={p.t.name === "CronCreate" || p.t.name === "ScheduleWakeup"} fallback={<Show when={isMonitor(p.t)} fallback={<Icon name="Terminal" size={16} />}><Glyph name="eye" size={16} /></Show>}><Icon name="Clock" size={16} /></Show>
  </span>
)

function Task(p: { t: Row }) {
  const [open, setOpen] = createSignal(false)
  const now = useNow()
  const cron = () => p.t.name === "CronCreate"
  const parts = () => (cron() ? [undefined, String(p.t.input?.prompt ?? "")] as const : shellParts(command(p.t)))
  const file = () => (cron() ? undefined : p.t.result?.match(/Output is being written to: (\S+?)\.?(?:\s|$)/)?.[1])
  const output = () => (p.t.name === "Bash" && !file() && p.t.result?.trim()) || ""
  const job = () => p.t.result?.match(/Scheduled (recurring |one-shot )?job (\w+)/)
  const what = () => {
    const owner = p.t.input?.[OWNER], [dir] = parts()
    if (owner) return `${owner} · running`
    if (p.t.name === "Monitor") return "Monitor · watches the output"
    if (p.t.name === "ScheduleWakeup") return "Monitor · scheduled wakeup"
    if (isMonitor(p.t)) return "Monitor · waiting"
    if (cron()) return job()?.[1] === "one-shot " ? "Scheduled once" : "Scheduled job · repeats"
    if (p.t.name === "Bash") return [dir && (folderName(dir) || dir), "Shell · running"].filter(Boolean).join(" · ")
    return "Tool · running"
  }
  const facts = () => [["Folder", parts()[0]], ["Expires", open() ? (end => end && expiryWords(end, now()))(taskExpiry(p.t, now())) : undefined], ["Output file", file()], ["Job", job()?.[2]], ["Output", output() && output().split("\n").slice(-12).join("\n")]] as const
  return (
    <button type="button" class="ch-task" aria-expanded={open()} onClick={() => setOpen(!open())}>
      <span class="ch-task-head"><TaskMark t={p.t} /><span class="grow"><b>{taskTitle(p.t)}</b><small>{what()}</small></span><Clock t={p.t} /><Spinner /></span>
      <Show when={parts()[1].trim()}><Show when={open()}><small>{cron() ? "Prompt" : "Command"}</small></Show><pre classList={{ cut: !open() }}>{parts()[1]}</pre></Show>
      <Show when={open()} fallback={<Show when={output()}><pre class="cut">{output().trim().split("\n").at(-1)}</pre></Show>}>
        <For each={facts()}>{([k, v]) => <Show when={v}><small>{k}</small><pre>{v}</pre></Show>}</For>
      </Show>
    </button>
  )
}

export function RowView(p: { key: string; block: () => Block | undefined; files?: FileChange[] }) {
  let el!: HTMLDivElement
  onMount(() => { if (!quiet.has(p.key)) rise(el) })
  // The block goes a moment before its row does: keep the last one.
  const b = createMemo<Block>(old => p.block() ?? old!)
  const r = () => b().rows[0]
  const kind = createMemo(() => (b().run ? "run" : r().kind))
  return (
    <div ref={el} class={`row row-${kind()}`}>
      <Switch>
        <Match when={kind() === "user"}><Mine r={r()} /></Match>
        <Match when={kind() === "reply"}><Reply r={r()} /></Match>
        <Match when={kind() === "thinking"}><Thinking r={r()} /></Match>
        <Match when={kind() === "run"}><Run tools={b().rows} /></Match>
        <Match when={kind() === "tool"}><Alone t={r()} /></Match>
        <Match when={kind() === "error"}><div class="error-row"><Icon name="Warning" size={20} /><span>{r().text}</span></div></Match>
        <Match when={kind() === "notice"}><Notice r={r()} /></Match>
      </Switch>
      <Show when={p.files}>{files => <TurnFiles files={files()} onOpen={() => openReview(current()!, p.key)} />}</Show>
    </div>
  )
}

/** What a finished turn changed, under its last reply (UiTurnChanges). */
function TurnFiles(p: { files: FileChange[]; onOpen: () => void }) {
  return (
    <div class="strip">
      <button type="button" class="strip-head" onClick={p.onOpen}>
        <b class="subject">{p.files.length === 1 ? `${p.files[0].name} changed` : `${p.files.length} files changed`}</b>
        <Facts list={lineFacts([], p.files)} />
        <span class="held">{look["chat.reviewChanges"] ? "Review" : "View"}</span>
      </button>
    </div>
  )
}

const REACTION = /^\s*\[react:([^\]]{1,16})]\s*/

const ATTACHED = /@\S*\/mtty-attach\/(\S+)\s*/g
/** A message as the user wrote it, and its files by name. The agent's copy holds a path for each file, and some agents add the whole text. */
function split(text: string): { text: string; files: string[] } {
  const own = text.replace(/\n\[\S*\/mtty-attach\/\S+\]\n[\s\S]*$/, "")
  const files = [...own.matchAll(ATTACHED)].map(m => m[1].replace(/^[0-9a-f]{6}-/, "")).filter(n => !/\.(png|jpe?g|gif|webp)$/i.test(n))
  return { text: own.replace(ATTACHED, "").trim(), files }
}

function Mine(p: { r: Row }) {
  const said = createMemo(() => split(p.r.text ?? ""))
  /** The agent may think or work first: the reaction is the first reply before the next message. */
  const reaction = () => {
    const rows = data.rows[current()!] ?? [], from = rows.findLastIndex(r => r.key === p.r.key) + 1
    for (let i = from; from > 0 && i < rows.length && rows[i].kind !== "user"; i++) if (rows[i].kind === "reply") return rows[i].text?.match(REACTION)?.[1].trim()
  }
  const names = () => (said().files.length ? said().files : (p.r.sent ? p.r.files ?? [] : []).map(f => f.split("/").pop()!.replace(/^[0-9a-f]{6}-/, "")))
  return (
    <>
      <Show when={p.r.images?.length}><div class="pics mine"><For each={p.r.images}>{src => <Picture src={src} />}</For></div></Show>
      <div class="bubble" classList={{ plain: !look["chat.ownBubble"], waits: p.r.sent === "sending" || p.r.sent === "queued", failed: p.r.sent === "failed" }}>
        <Show when={said().text}><Show when={look["chat.ownBubble"]} fallback={<Markdown text={said().text} />}><span>{said().text}</span></Show></Show>
        <For each={names()}>{n => <span class="chip"><Icon name="File" size={16} />{n}</span>}</For>
      </div>
      <div class="meta mine">
        <Show when={reaction()}><span ref={el => enter(el, [{ scale: 0 }, { scale: 1 }], "press")} class="reaction">{reaction()}</span></Show>
        <Switch>
          <Match when={p.r.sent === "failed"}><span class="bad">Not sent{p.r.why ? ` · ${p.r.why}` : ""}</span><Button class="link" onClick={() => say(p.r.text!, p.r.files, p.r.cid)}>Try Again</Button><Button class="link no" onClick={() => forget(p.r)}>Remove</Button></Match>
          <Match when={p.r.sent === "queued"}><Icon name="Clock" size={14} /><span>Queued</span><Button class="link" onClick={() => edit(p.r)}>Edit</Button><Button class="link no" onClick={() => forget(p.r)}>Remove</Button></Match>
          <Match when={true}><CopyButton text={() => said().text} /><RowMenu r={p.r} /><Show when={p.r.sent === "sending"}><Icon name="Clock" size={14} /></Show><time>{p.r.sent === "sending" ? "Sending" : p.r.ts ? clock(p.r.ts) : ""}</time></Match>
        </Switch>
      </div>
    </>
  )
}

function RowMenu(p: { r: Row }) {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const point = () => (p.r.kind === "user" ? data.marks[current()!]?.[p.r.id] : undefined)
  const pick = (f: () => void) => () => { setOpen(false); f() }
  return (
    <>
      <Button ref={at} kind="bar" class="small" label="More" onClick={() => setOpen(true)}><Icon name="More" size={18} /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Message" width={250}>
        <MenuItem icon="Branch" text="New Chat from Here" onPick={pick(() => startHere(p.r))} />
        <Show when={p.r.kind === "user"}><MenuItem icon="Rewind" text="Rewind to Here" onPick={pick(() => { setLook({ id: point(), row: p.r }); if (point()) send("rewind-look", { session: current(), id: point() }) })} /></Show>
      </Popup>
    </>
  )
}

/** A streaming reply appears at a steady pace and is never more than a moment behind (REVEAL_CPS, REVEAL_LAG in the app). */
function smooth(text: () => string, live: () => boolean) {
  const [n, setN] = createSignal(live() && !reduced() ? 0 : Infinity)
  createEffect(() => {
    const goal = text().length
    // Untracked: its own steps must not start the effect again, or each frame adds one more loop.
    const from = untrack(n)
    if (from >= goal || reduced()) return
    let id = 0, last = 0, at = from
    const step = (now: number) => {
      at += ((now - (last || now)) / 1000) * CHAT_SPEED * Math.max(REVEAL.cps, (goal - at) / (REVEAL.lag / 1000))
      last = now
      if (at >= goal) return void setN(live() ? goal : Infinity)
      setN(at)
      id = requestAnimationFrame(step)
    }
    id = requestAnimationFrame(step)
    onCleanup(() => cancelAnimationFrame(id))
  })
  // Never half of a character pair.
  return () => { const t = text(), i = Math.floor(n()); return i >= t.length ? t : t.slice(0, /[\uD800-\uDBFF]/.test(t[i - 1] ?? "") ? i - 1 : i) }
}

function Reply(p: { r: Row }) {
  const live = () => p.r.id === "live"
  const body = () => (p.r.text ?? "").replace(REACTION, "")
  const shown = smooth(body, live)
  const picture = (href: string) => { const src = p.r.pics?.[href] ?? p.r.pics?.[href.split("/").pop()!] ?? href; return <Picture src={src} alt={href} /> }
  return (
    <Show when={body().trim()}>
      <div class="reply"><Markdown text={shown()} picture={picture} /></div>
      <Show when={!live()}><div class="meta"><CopyButton text={body} label="Copy" /><RowMenu r={p.r} /><time>{p.r.ts ? clock(p.r.ts) : ""}</time></div></Show>
    </Show>
  )
}

function Thinking(p: { r: Row }) {
  const [open, setOpen] = createSignal(false)
  const live = () => p.r.id === "live-think"
  const lines = createMemo(() => (p.r.text ?? "").trim().split("\n").filter(l => l.trim()))
  return (
    <Show when={look.collapse_thinking} fallback={<p class="thinking-text ch-thought">{p.r.text?.replaceAll("**", "").trim()}</p>}>
    <div class="strip" classList={{ live: live() }}>
      <button type="button" class="strip-head" aria-expanded={open()} onClick={() => setOpen(!open())}>
        <span class="kind">Thinking</span>
        <span class="peek">{open() ? "" : live() ? lines().slice(-2).join("\n") : lines()[0]}</span>
        <small>{lines().length === 1 ? "1 line" : `${lines().length} lines`}</small><Icon name="Down" size={16} class="turn" />
      </button>
      <Fold open={open()}><p class="thinking-text">{p.r.text?.trim()}</p></Fold>
    </div>
    </Show>
  )
}

/** The state of a step or a subagent: the spinner while it runs, then the check, the cross or, stopped, a square. */
function State(p: { on: boolean; bad: boolean; held?: boolean; stopped?: boolean }) {
  // Only what ends while it is on screen draws its mark: a step of the history has it.
  let ran = false
  createEffect(() => { if (p.on) ran = true })
  return (
    <Switch fallback={<span class="ch-done good"><CheckMark size={16} play={ran} /></span>}>
      <Match when={p.held}><Icon name="Ask" size={18} class="held" /></Match>
      <Match when={p.on}><Spinner /></Match>
      <Match when={p.stopped}><span class="stop-mark dim" role="img" aria-label="Stopped" /></Match>
      <Match when={p.bad}><span class="ch-done bad"><CrossMark size={16} play={ran} /></span></Match>
    </Switch>
  )
}

const held = (t: Row) => running(t) && session()?.prompt?.kind === "permission" && t.id === chatRows().findLast(r => r.kind === "tool")?.id

/** A command that has run for long can be ended: mttyd names these steps in `working`. */
const canSkip = (t: Row) => running(t) && !held(t) && !!(data as { skippable?: Record<string, string[]> }).skippable?.[current()!]?.includes(t.id)

/** The menu at the head of a step: Skip Step while it can be ended (in a menu, so no click beside the row does it), Run Again after a command. */
function StepTools(p: { t?: Row }) {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const cmd = () => (p.t && p.t.name === "Bash" ? command(p.t).trim() : "")
  const skips = () => !!p.t && canSkip(p.t)
  return (
    <Show when={skips() || (p.t && !running(p.t) && cmd())}>
      <Button ref={at} kind="bar" class="small" label="Step actions" onClick={() => setOpen(true)}><Icon name="More" size={16} /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Step" width={220}>
        <Show when={skips()} fallback={<Item glyph="again" text="Run Again" onPick={() => { setOpen(false); say(runAgainPrompt(cmd())) }} />}>
          <MenuItem icon="Close" text="Skip Step" onPick={() => { setOpen(false); send("skip-step", { session: current(), tool: p.t!.id }) }} />
        </Show>
        <Show when={cmd()}><MenuItem icon="Copy" text="Copy Command" onPick={() => { setOpen(false); void copy(cmd()) }} /></Show>
      </Popup>
    </Show>
  )
}

const changedBy = (t: Row): StepFile[] => data.steps[current()!]?.[t.id] ?? []

/** The words that only say the state, which the mark at the end shows. */
const STATE_WORDS = ["Running", "Ran", "Failed"]

/** The head of a step: its kind, what it worked on over all the room that is left, and the facts at the end. */
function StepLine(p: { t: Row }) {
  const head = createMemo(() => stepHead(p.t, look["chat.stepWords"] !== "Tools"))
  const timed = () => isMonitor(p.t) || p.t.name === "CronCreate"
  // A call that lost its agent has no result: with no turn and no job there is no time to count.
  const alive = () => { const s = session(); return !!s && (s.busy || !!s.helpers || !!s.shells) }
  const now = useNow(() => running(p.t) && !!p.t.ts && alive())
  const clocked = () => !held(p.t) && running(p.t) && !!p.t.ts && alive() && (timed() || now() - p.t.ts! >= LONG_TOOL_MS)
  return (
    <span class="step-line">
      <Show when={held(p.t) || !STATE_WORDS.includes(head().tag) || !head().subject}><span class="kind" classList={{ held: held(p.t) }}><Swap text={held(p.t) ? "Needs you" : head().tag} /></span></Show>
      <span class="subject"><span classList={{ mono: head().code }}>{head().subject}</span><Show when={head().more}><small>{head().more}</small></Show></span>
      <Facts list={stepNews(p.t, changedBy(p.t)).facts} />
      <Show when={clocked()}><small class="ch-clock">{taskClock(p.t, now())}</small></Show>
    </span>
  )
}
function Facts(p: { list: Fact[] }) {
  return <Show when={p.list.length}><small class="facts"><For each={p.list}>{(f, i) => <>{i() ? (f.kind === "+" || f.kind === "-" ? " " : " · ") : ""}<span class={f.kind === "+" ? "good" : f.kind ? "bad" : ""}>{f.text}</span></>}</For></small></Show>
}

/** One step: a strip, with the lines under it that help before a click. flat: a row of an open run. */
function Step(p: { t: Row; flat?: boolean }) {
  const [open, setOpen] = createSignal(false)
  const peek = createMemo(() => stepNews(p.t).peek)
  return (
    <div class="strip" classList={{ flat: p.flat, bad: !running(p.t) && !!p.t.error, held: held(p.t) }}>
      <div class="ch-head">
        <button type="button" class="strip-head" aria-expanded={open()} onClick={() => setOpen(!open())}><StepLine t={p.t} /></button>
        <StepTools t={p.t} />
        <button type="button" class="ch-end" tabindex="-1" aria-hidden="true" onClick={() => setOpen(!open())}><State on={running(p.t)} bad={!!p.t.error} held={held(p.t)} /></button>
      </div>
      <Show when={!open() && peek().length}><div class="peeks mono" classList={{ live: running(p.t) && peek()[0][0] === " " }}><For each={peek()}>{([k, l]) => <div class={k === "+" ? "add" : k === "-" ? "del" : k === "!" ? "why" : ""}>{k === "+" ? "+ " : k === "-" ? "− " : ""}{l}</div>}</For></div></Show>
      <Fold open={open()}><Details t={p.t} /></Fold>
    </div>
  )
}

/** A run of steps: how much it was and what happened. While a step works, that step is the first line. */
function Run(p: { tools: Row[] }) {
  const [open, setOpen] = createSignal(false)
  const now = () => p.tools.findLast(running)
  const facts = (): Fact[] => [...(now() ? [{ text: `${p.tools.length} steps` }] : []), ...(look["chat.stepWords"] === "Tools" ? [{ text: runNames(p.tools) }] : runFacts(p.tools, data.steps[current()!]))]
  // The pictures that the steps read are under the strip, as the pictures of a message.
  const pics = () => p.tools.flatMap(t => t.images ?? [])
  return (<>
    <Show when={p.tools.length > 1} fallback={<Step t={p.tools[0]} />}>
      <div class="strip" classList={{ held: p.tools.some(held) }}>
        <div class="ch-head">
          <button type="button" class="strip-head" aria-expanded={open()} onClick={() => setOpen(!open())}>
            <span class="run-lines"><Show when={now()} fallback={<b>{runTitle(p.tools)}</b>}>{t => <StepLine t={t()} />}</Show><Facts list={facts()} /></span>
          </button>
          <StepTools t={now()} />
          <button type="button" class="ch-end" tabindex="-1" aria-hidden="true" aria-expanded={open()} onClick={() => setOpen(!open())}><State on={!!now()} bad={p.tools.some(t => t.error)} held={p.tools.some(held)} /><Icon name="Down" size={16} class="turn" /></button>
        </div>
        <Fold open={open()}><For each={p.tools}>{t => <Step t={t} flat />}</For></Fold>
      </div>
    </Show>
    <Show when={pics().length}><div class="pics"><For each={pics()}>{src => <Picture src={src} />}</For></div></Show>
  </>)
}

/** What ran and what came back, in one block. */
function Details(p: { t: Row }) {
  const rest = () => Object.entries(p.t.input ?? {}).filter(([k]) => !["command", "description"].includes(k)).map(([k, v]) => `${k}: ${typeof v === "string" ? v : JSON.stringify(v)}`).join("\n")
  return (
    <div class="details">
      <Switch fallback={<Show when={rest()}><Code text={rest()} lang={p.t.name} /></Show>}>
        <Match when={command(p.t)}><Code text={command(p.t)} lang="bash" /></Match>
        <Match when={isEdit(p.t) && editTexts(p.t)[1]}><p class="path-line">{filePath(p.t)}</p><Diff before={editTexts(p.t)[0]} after={editTexts(p.t)[1]} /></Match>
      </Switch>
      <Show when={p.t.result?.trim()}><pre class="result" classList={{ bad: p.t.error }} tabindex="0">{p.t.result!.trim()}</pre></Show>
      <Show when={toolFacts(p.t)}>{f => <small class="ch-facts">{f()}</small>}</Show>
      <For each={changedBy(p.t)}>{f => <ChangedFile id={`step:${p.t.id}`} f={f} open={changedBy(p.t).length === 1} />}</For>
    </div>
  )
}

/** The facts under an open step, the most useful first. */
function toolFacts(t: Row): string {
  const lines = isEdit(t) ? 0 : t.result?.replace(/^\n+|\n+$/g, "").split("\n").length ?? 0
  return [t.error && "Failed", t.ts && clock(t.ts), t.ts && t.end && t.end - t.ts >= 1000 && `took ${taskElapsed(t.end - t.ts)}`, lines > 1 && `${lines} lines`].filter(Boolean).join(" · ")
}

/** A file that a command changed. Its text comes when it opens. */
function ChangedFile(p: { id: string; f: StepFile; open: boolean }) {
  const [open, setOpen] = createSignal(p.open)
  const name = current()!, text = () => data.texts[stepText(name, p.id, p.f.path)]
  createEffect(() => { if (open() && !text()) send("turn-diff", { session: name, id: p.id, path: p.f.path }) })
  return (<>
    <button type="button" class="path-line" aria-expanded={open()} onClick={() => setOpen(!open())}>{p.f.path} <Facts list={lineFacts([], [p.f])} /></button>
    <Show when={open() && text()}>{t => <Show when={!t().error} fallback={<p class="path-line">{t().error}</p>}><Diff whole before={t().before ?? ""} after={t().after ?? ""} /></Show>}</Show>
  </>)
}

function Alone(p: { t: Row }) {
  return (
    <Switch>
      <Match when={p.t.name === "TodoWrite"}><Todos t={p.t} /></Match>
      <Match when={isHelper(p.t)}><Helper t={p.t} /></Match>
      <Match when={true}><Run tools={[p.t]} /></Match>
    </Switch>
  )
}

function Todos(p: { t: Row }) {
  const list = () => (Array.isArray(p.t.input?.todos) ? (p.t.input.todos as { content?: string; status?: string }[]) : []).filter(t => t.content?.trim())
  const done = () => list().filter(t => t.status === "completed").length
  // Index: the rows stay, so what changed moves.
  return (
    <div class="card todos ch-plan">
      <p><b>Plan</b><small>{done()} of {list().length} done</small></p>
      <i class="ch-bar"><i style={{ width: `${list().length ? 100 * done() / list().length : 0}%` }} /></i>
      <ul><Index each={list()}>{t => {
        const works = () => t().status === "in_progress" && !!session()?.busy
        return <li class={t().status}><span role="img" aria-label={t().status === "completed" ? "Done" : t().status === "in_progress" ? "Running" : "To do"}>
          <Show when={works() || t().status === "completed"} fallback={<Glyph name={t().status === "in_progress" ? "now" : "todo"} class={t().status === "in_progress" ? "held" : "dim"} />}><State on={works()} bad={false} /></Show>
        </span>{t().content}</li>
      }}</Index></ul>
    </div>
  )
}

/** Work that the agent handed over: the mark, the task, its model and time, Stop, and inline reply while it runs. */
export function Helper(p: { t: Row }) {
  const [open, setOpen] = createSignal(false)
  const [reply, setReply] = createSignal("")
  const [sent, setSent] = createSignal(false)
  let sentTimer = 0
  onCleanup(() => clearTimeout(sentTimer))
  const all = createMemo(helpers)
  const x = createMemo<Sub>(() => all().find(x => x.t.id === p.t.id) ?? { t: p.t, working: running(p.t), failed: !running(p.t) && !!p.t.error, stopped: false, waiting: false })
  const active = () => x().working
  const delegateId = () => x().d?.id ?? p.t.delegateId
  const harness = () => x().d?.harness ?? p.t.harness ?? session()?.window ?? ""
  const isClaude = () => !harness() || harness() === "claude" || harness().startsWith("claude_")
  const stopId = () => delegateId() ?? (isClaude() ? p.t.id : undefined)
  const line = () => subagentLine(x())
  return (
    <div class="card helper" classList={{ open: open(), "ch-failed": x().failed }}>
      <div class="helper-bar">
        <button type="button" class="helper-head" aria-expanded={open()} onClick={() => setOpen(!open())}>
          <span class="face" classList={{ on: active() }}><SubMark agent={harness()} /></span>
          <span class="grow"><b>{subagentTitle(p.t)}</b><Show when={line() || (active() && p.t.ts)}><small>{line()}<Show when={active() && p.t.ts}>{line() ? " · " : ""}<Clock t={p.t} /></Show></small></Show></span>
          <State on={active()} bad={x().failed} stopped={x().stopped} /><Icon name="Down" size={16} class="turn" />
        </button>
        <Show when={active() && stopId()}>
          <Button kind="stop" class="round helper-stop" label="Stop subagent" onClick={() => send("subagent-stop", { session: current(), id: stopId() })}><span class="stop-mark" /></Button>
        </Show>
      </div>
      <Show when={active() && delegateId()}>
        <form class="helper-say" onSubmit={e => {
          e.preventDefault()
          const text = reply().trim()
          if (!text) return
          send("subagent-say", { session: current(), id: delegateId(), text })
          setReply("")
          setSent(true)
          clearTimeout(sentTimer)
          sentTimer = window.setTimeout(() => setSent(false), 12_000)
        }}>
          <input class="field" value={reply()} onInput={e => setReply(e.currentTarget.value)} placeholder="Message subagent…" aria-label="Message subagent" />
          <Button kind="main" class="round" type="submit" label="Send" disabled={!reply().trim()}><Icon name="Send" size={18} /></Button>
        </form>
        <Show when={sent()}><small class="helper-sent">Sent. It will read this after its current step.</small></Show>
      </Show>
      <Fold open={open()}><div class="details"><Show when={p.t.input?.prompt}><p class="thinking-text">{String(p.t.input!.prompt)}</p></Show><Show when={p.t.result?.trim()}><Markdown text={p.t.result!.trim()} /></Show><Show when={x().failed && x().d?.error}><p class="bad">{x().d!.error}</p></Show></div></Fold>
    </div>
  )
}

const SubMark = (p: { agent: string }) => <Show when={p.agent} fallback={<Icon name="Helper" size={20} />}><Mark agent={p.agent} size={20} /></Show>

/** The note of Claude Code itself for one of its subagents: `Agent "Look around" failed: <why>`. */
const AGENT_SUMMARY = /^Agent "(.*)" (?:finished|completed|was stopped|failed)(?:[^:]*: (.+))?/

/** The end of a helper as the card that started it (HelperEndCard). Any other notice draws as `children`. */
function HelperEnd(p: { r: Row; children: JSX.Element }) {
  const all = createMemo(helpers)
  const entry = () => (!p.r.status ? undefined : p.r.tool ? all().find(x => x.t.id === p.r.tool) : all().find(x => x.d && x.d.id === p.r.delegateId))
  const own = () => (p.r.status && !p.r.delegateId ? p.r.text?.match(AGENT_SUMMARY) : null)
  const line = () => {
    const x = entry()
    if (!x) return ""
    const ms = x.d ? x.took : x.t.ts && p.r.ts ? p.r.ts - x.t.ts : undefined
    return subagentLine({ ...x, waiting: false, working: false, took: ms })
  }
  return (
    <Show when={entry() || own()} fallback={p.children}>
      <div class="card helper ch-end" classList={{ "ch-failed": p.r.status === "failed" }}>
        <div class="helper-head">
          <span class="face"><SubMark agent={entry()?.d?.harness ?? entry()?.t.harness ?? session()?.window ?? ""} /></span>
          <span class="grow"><b>{entry() ? subagentTitle(entry()!.t) : own()![1]}</b><Show when={own()?.[2] || line()}><small>{own()?.[2] || line()}</small></Show></span>
          <State on={false} bad={p.r.status === "failed"} stopped={p.r.status !== "failed" && p.r.status !== "completed"} />
        </div>
      </div>
    </Show>
  )
}

function Notice(p: { r: Row }) {
  const interim = () => {
    if (!p.r.task || !p.r.tool || !p.r.status) return false
    const s = session()
    if (s?.waitingHelpers?.includes(p.r.tool) || s?.runningHelpers?.includes(p.r.tool)) return true
    const rows = data.rows[current()!] ?? []
    const last = rows.findLast(x => x.kind === "notice" && x.task && x.tool === p.r.tool && !!x.status)
    return !!last && last.id !== p.r.id
  }
  return (
    <Show when={!interim()}>
      <Show when={p.r.task} fallback={<p class="note">{p.r.text}</p>}>
        <HelperEnd r={p.r}>
          <div class="notice ch-notice">
            <span role="img" aria-label={!p.r.status ? "Event" : p.r.status === "completed" ? "Done" : p.r.status === "failed" ? "Failed" : "Stopped"}>
              <Switch fallback={<span class="stop-mark dim" />}><Match when={!p.r.status}><Glyph name="bell" size={16} class="held" /></Match><Match when={p.r.status === "completed"}><Glyph name="done" size={16} class="good" /></Match><Match when={p.r.status === "failed"}><Glyph name="failed" size={16} class="bad" /></Match></Switch>
            </span>
            <div><p>{p.r.text}</p><Show when={p.r.event}><pre>{p.r.event}</pre></Show></div>
          </div>
        </HelperEnd>
      </Show>
    </Show>
  )
}

function Picture(p: { src: string; alt?: string }) {
  const [big, setBig] = createSignal(false)
  const url = () => image(p.src)
  return (
    <Show when={url()} fallback={<span class="pic empty" />}>
      <button type="button" class="pic" aria-label="Open image" onClick={() => setBig(true)}><img src={url()} alt={p.alt ?? ""} /></button>
      <Show when={big()}>
        {/* Not inside the rows: they hold a fixed box in their own, so it opened at the top of the chat, and the focus scrolled there. */}
        <Portal><button type="button" class="viewer" aria-label="Close" ref={el => { enter(el, [{ opacity: 0 }, { opacity: 1 }], 140); queueMicrotask(() => el.focus({ preventScroll: true })) }} onClick={() => setBig(false)} onKeyDown={e => e.key === "Escape" && (e.preventDefault(), setBig(false))}><img src={url()} alt={p.alt ?? ""} /></button></Portal>
      </Show>
    </Show>
  )
}

// ---- the approval card and the question form

function Ask(p: { prompt: Prompt }) {
  const agent = agentName(session()?.window ?? "")
  const form = p.prompt.kind === "form"
  const title = p.prompt.kind === "permission" && p.prompt.tool && p.prompt.question.endsWith(`Allow ${p.prompt.tool}?`)
    ? askPhrase(p.prompt.agent ? `${p.prompt.agent}, a subagent of ${agent},` : agent, p.prompt.tool, p.prompt.detail) : p.prompt.question
  // The card can land under a click that was meant for something else: its buttons wait half a second.
  const [armed, setArmed] = createSignal(false)
  const [typing, setTyping] = createSignal<number | null>(null)
  // Simple: one line of the command, a click shows it all.
  const [whole, setWhole] = createSignal(look.detail !== "Simple")
  const t = setTimeout(() => setArmed(true), 500)
  onCleanup(() => clearTimeout(t))
  const answer = (index: number, more: object = {}) => { if (armed()) { setArmed(false); send("answer", { session: current(), index, id: p.prompt.id ?? undefined, ...more }) } }
  const typed = (o: string) => /^type something/i.test(o)
  const pick = (i: number) => (typed(p.prompt.options[i]) ? setTyping(i) : answer(i))
  const last = p.prompt.options.length - 1
  const permission = p.prompt.kind === "permission" || p.prompt.agent != null || p.prompt.tool != null || p.prompt.expiresAt != null
  const now = useNow(() => p.prompt.expiresAt != null)
  const left = () => {
    const at = p.prompt.expiresAt
    if (at == null) return ""
    const sec = Math.max(0, (at < 1e10 ? at : Math.floor(at / 1000)) - Math.floor(now() / 1000))
    return sec >= 60 ? `${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, "0")}` : `${sec}s`
  }
  return (
    <div ref={el => { queueMicrotask(() => show(el, "translateY(50%)")); leaving(el, x => hide(x, "translateY(50%)", "settle")) }} class="ask" role="group" aria-label={form ? "Question" : "Approval"}>
      <Show when={permission}>
        <div class="ch-ask-head">
          <p class="ask-tag"><Show when={p.prompt.agent} fallback={<Glyph name="shield" size={13} />}><Icon name="Helper" size={13} /></Show>{p.prompt.agent ? `${p.prompt.agent} subagent` : form ? "Question" : "Approval needed"}</p>
          <Show when={look.detail !== "Simple" && p.prompt.tool}><span class="ch-tool">{p.prompt.tool}</span></Show>
          <Show when={left()}><span class="ch-clock ch-left"><Icon name="Clock" size={13} />{left()}</span></Show>
        </div>
      </Show>
      <Show when={title}><h2>{title}</h2></Show>
      <Show when={p.prompt.reason}><p class="reason">{p.prompt.reason}</p></Show>
      <Show when={p.prompt.detail}><Show when={whole()} fallback={<button type="button" class="ask-detail mono cut" onClick={() => setWhole(true)}>{p.prompt.detail.trim().replace(/\s*\n\s*/g, " ")}</button>}><pre class="ask-detail" tabindex="0">{p.prompt.detail}</pre></Show></Show>
      <Show when={!form} fallback={<Form questions={p.prompt.form ?? []} armed={armed()} answer={a => answer(-1, a ? { answers: a } : {})} />}>
        <div class="ask-act">
        <div class="ask-rules"><For each={p.prompt.options.slice(1, last)}>{(o, i) => <Button kind="row" onClick={() => pick(i() + 1)}><Icon name="Guard" size={18} class="good" />{askLabel(o)}</Button>}</For></div>
        <Show when={typing() !== null}><form class="ask-own" onSubmit={e => { e.preventDefault(); const v = new FormData(e.currentTarget).get("own"); if (v) answer(typing()!, { text: v }) }}><input name="own" class="field" placeholder="Your answer" autofocus={!TOUCH} /><Button kind="main" type="submit">Send</Button></form></Show>
        <div class="ask-buttons">
          <Show when={last > 0}><Button kind="stop" disabled={!armed()} onClick={() => pick(last)}>{askLabel(p.prompt.options[last])}</Button></Show>
          <Button kind="main" disabled={!armed()} onClick={() => pick(0)}>{askLabel(p.prompt.options[0] ?? "OK")}</Button>
        </div></div>
      </Show>
    </div>
  )
}

const OWN = "\0own"
function Form(p: { questions: FormQuestion[]; armed: boolean; answer: (a: Record<string, string> | null) => void }) {
  const [picks, setPicks] = createStore<Record<string, string[]>>({})
  const [own, setOwn] = createStore<Record<string, string>>({})
  const toggle = (q: FormQuestion, label: string) => setPicks(q.question, now => (now?.includes(label) ? now.filter(l => l !== label) : q.multi ? [...(now ?? []), label] : [label]))
  const answers = () => {
    const out: Record<string, string> = {}
    for (const q of p.questions) {
      const mine = picks[q.question] ?? [], typed = own[q.question]?.trim() ?? ""
      if (!mine.length || (mine.includes(OWN) && !typed)) return null
      out[q.question] = mine.map(l => (l === OWN ? typed : l)).join(", ")
    }
    return out
  }
  return (
    <>
      <div class="form">
        <For each={p.questions}>{q => (
          <fieldset><legend>{q.question}</legend>
            <For each={[...q.options, { label: OWN, description: "" }]}>{o => (
              <button type="button" class="option" role={q.multi ? "checkbox" : "radio"} aria-checked={!!picks[q.question]?.includes(o.label)} onClick={() => toggle(q, o.label)}>
                <span class="grow">{o.label === OWN ? "Something else" : o.label}<Show when={o.description}><small>{o.description}</small></Show></span><Show when={picks[q.question]?.includes(o.label)}><Icon name="Check" size={18} class="draw" /></Show>
              </button>
            )}</For>
            <Show when={picks[q.question]?.includes(OWN)}><input class="field" placeholder="Your answer" autofocus={!TOUCH} onInput={e => setOwn(q.question, e.currentTarget.value)} /></Show>
          </fieldset>
        )}</For>
      </div>
      <div class="ask-buttons"><Button class="no" disabled={!p.armed} onClick={() => p.answer(null)}>Skip</Button><Button kind="main" disabled={!p.armed || !answers()} onClick={() => p.answer(answers())}>Send</Button></div>
    </>
  )
}
