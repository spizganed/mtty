// The chat: its bar, the rows, the approval card. UiChatRows.kt and UiToolCards.kt are the model.
import { Portal } from "solid-js/web"
import { For, Match, Show, Switch, createEffect, createMemo, createSignal, on, onCleanup, onMount, untrack } from "solid-js"
import { createStore } from "solid-js/store"
import { type FileChange, turnChanges } from "./changes"
import { Composer } from "./composer"
import { REVEAL } from "./gen"
import { Hello } from "./home"
import { look } from "./prefs"
import { Code, Diff, Markdown } from "./md"
import { type FormQuestion, type Prompt, type Row, current, data, edit, forget, image, openReview, openSide, closeReview, quiet, review, roomy, side, say, send, session, stepText, type StepFile, setLook, show, startHere } from "./state"
import { Button, CopyButton, Fold, Icon, Mark, MenuItem, Popup, Swap, Wave, move, reduced, rise, enter, TOUCH } from "./ui"
import { agentName, askLabel, askPhrase, chatStatus, clock, command, editTexts, filePath, isEdit, isHelper, isService, lineFacts, runFacts, runNames, runTitle, running, statusWords, modelName, stepHead, stepNews, workTime, limitWords, tokens, type Fact } from "./words"

export function Chat(p: { menu: () => void }) {
  const rows = () => (current() ? data.rows[current()!] ?? [] : [])
  return (
    <section class="chat" classList={{ home: !current() }} aria-label="Chat" inert={!!review() && !roomy()}>
      <Bar menu={p.menu} />
      <Show when={current()} keyed fallback={<Hello />}>{name => <Rows name={name} rows={rows()} />}</Show>
      <div class="dock">
        <Show when={session()?.prompt} keyed>{prompt => <Ask prompt={prompt} />}</Show>
        <Composer />
      </div>
    </section>
  )
}

function Bar(p: { menu: () => void }) {
  const s = session
  const status = () => (s() ? chatStatus(s()!, false) : "idle")
  return (
    <header class="bar">
      <Button kind="bar" label="Open menu" onClick={p.menu}><Icon name="Menu" /></Button>
      <Show when={current()}>
        <div class="bar-title">
          <h1><Swap text={s()?.title || s()?.name || current() || ""} /></h1>
          <Show when={s()}>
            <p><Mark agent={s()!.window} size={14} /><span>{agentName(s()!.window)} · {s()!.project ?? s()!.path}</span><Show when={status() !== "idle"}><span class={`st st-${status()}`}> · <Swap text={statusWords(s()!, status())} /></span></Show></p>
          </Show>
        </div>
        <Show when={roomy() && s()}><SideButtons /></Show>
        <UsageRing />
        <SessionMenu />
      </Show>
    </header>
  )
}

/** What can stand beside the chat: only what this chat has. */
function SideButtons() {
  const rows = () => data.rows[current()!] ?? []
  const changed = createMemo(() => rows().some(r => r.kind === "tool" && (isEdit(r) || !!changedBy(r).length)) || Object.values(data.changes[current()!] ?? {}).some(l => l.length))
  const agents = createMemo(() => rows().some(isHelper))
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

function UsageRing() {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  const u = () => data.usage[current()!]
  const used = () => u()?.context?.used_percentage ?? 0
  const limits = () => {
    const c = u()?.context, free = c && c.context_window_size - c.total_input_tokens
    return [
      ...(c ? [{ name: "Context", percent: c.used_percentage, words: `${tokens(c.total_input_tokens)} of ${tokens(c.context_window_size)}${free! > 0 && c.context_window_size ? ` · ${tokens(free!)} free` : ""}` }] : []),
      ...([["5 hours", u()?.fiveHour, 5 * 3600], ["7 days", u()?.sevenDay, 7 * 86400]] as const).flatMap(([name, l, length]) => (l ? [{ name, percent: l.used_percentage, words: limitWords(l, Date.now() / 1000, length) }] : [])),
    ]
  }
  return (
    <Show when={limits().length}>
      <Button ref={at} kind="bar" label={`Usage: Context ${Math.round(used())}%`} onClick={() => setOpen(true)}>
        <svg class="ring" width="24" height="24" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="9" /><circle cx="12" cy="12" r="9" pathLength="100" stroke-dasharray={`${Math.max(2, used())} 100`} classList={{ high: used() > 80 }} /></svg>
      </Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Usage" width={260}>
        <div class="usage">
          <For each={limits()}>{l => (
            <div><p><b>{l.name}</b><span>{Math.round(l.percent)}%</span></p><div class="meter"><i style={{ width: `${Math.min(100, l.percent)}%` }} classList={{ high: l.percent > 80 }} /></div><small>{l.words}</small></div>
          )}</For>
          <Show when={u()?.cost}><p><b>Cost of this chat</b><span>${u()!.cost!.toFixed(2)}</span></p></Show>
          <Button onClick={() => { setOpen(false); show("usage") }}>All Agents and Accounts</Button>
        </div>
      </Popup>
    </Show>
  )
}

function SessionMenu() {
  const [open, setOpen] = createSignal(false)
  let at!: HTMLButtonElement
  return (
    <>
      <Button ref={at} kind="bar" label="More" onClick={() => setOpen(true)}><Icon name="More" /></Button>
      <Popup at={() => at} open={open()} onClose={() => setOpen(false)} label="Chat" width={220}>
        <MenuItem icon="Close" text="Close Chat" bad onPick={() => { setOpen(false); send("kill", { session: current() }) }} />
      </Popup>
    </>
  )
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
  const last = () => p.rows[p.rows.length - 1]
  const silent = () => busy() && !(last()?.id === "live") && !(last()?.kind === "tool" && running(last()!) && !last()!.subagent)

  const down = (smooth = false) => box.scrollTo({ top: box.scrollHeight, behavior: smooth && !reduced() ? "smooth" : "instant" })
  onMount(() => {
    down()
    let grow = 0
    const o = new ResizeObserver(() => { if (!away()) { cancelAnimationFrame(grow); grow = requestAnimationFrame(() => down()) } })
    o.observe(inner)
    o.observe(box)
    onCleanup(() => o.disconnect())
    move(box, [{ opacity: 0 }, { opacity: 1 }], "push")
  })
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
      <div ref={box} class="rows" onScroll={scrolled} tabindex="-1">
        <div ref={inner} class="rows-in" role="log" aria-live="polite" aria-busy={busy()}>
          <Show when={data.loaded[p.name] || p.rows.length} fallback={<p class="note">Loading</p>}>
            <For each={keys()}>{key => <RowView key={key} block={() => blocks().get(key)} files={changes().get(key)} />}</For>
          </Show>
          <Show when={silent()}><div ref={rise} class="working"><Wave size={22} /><Swap text={data.working[p.name] || "Thinking"} /></div></Show>
        </div>
      </div>
      <Show when={away()}><button type="button" ref={el => enter(el, [{ opacity: 0, scale: 0.8 }, { opacity: 1, scale: 1 }], "settle")} class="b b-latest" onClick={() => { setAway(false); down(true) }}><Icon name="Down" size={18} />Latest</button></Show>
    </div>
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
      <div class="bubble" classList={{ waits: p.r.sent === "sending" || p.r.sent === "queued", failed: p.r.sent === "failed" }}>
        <Show when={said().text}><span>{said().text}</span></Show>
        <For each={names()}>{n => <span class="chip"><Icon name="File" size={16} />{n}</span>}</For>
      </div>
      <div class="meta mine">
        <Show when={reaction()}><span ref={el => enter(el, [{ scale: 0 }, { scale: 1 }], "press")} class="reaction">{reaction()}</span></Show>
        <Switch>
          <Match when={p.r.sent === "failed"}><span class="bad">Not sent{p.r.why ? ` · ${p.r.why}` : ""}</span><Button class="link" onClick={() => say(p.r.text!, p.r.files, p.r.cid)}>Try Again</Button><Button class="link no" onClick={() => forget(p.r)}>Remove</Button></Match>
          <Match when={p.r.sent === "queued"}><Icon name="Clock" size={14} /><span>Queued</span><Button class="link" onClick={() => edit(p.r)}>Edit</Button><Button class="link no" onClick={() => forget(p.r)}>Remove</Button></Match>
          <Match when={true}><CopyButton text={() => said().text} /><RowMenu r={p.r} /><Show when={p.r.sent !== "sending"} fallback={<Icon name="Clock" size={14} />}><Icon name="Check" size={14} class="draw" /></Show><time>{p.r.ts ? clock(p.r.ts) : ""}</time></Match>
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
    let id = 0, last = performance.now(), at = from
    const step = (now: number) => {
      at += ((now - last) / 1000) * look["chat.speed"] * Math.max(REVEAL.cps, (goal - at) / (REVEAL.lag / 1000))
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
  const [open, setOpen] = createSignal(!look.collapse_thinking)
  const live = () => p.r.id === "live-think"
  const lines = createMemo(() => (p.r.text ?? "").trim().split("\n").filter(l => l.trim()))
  return (
    <div class="strip" classList={{ live: live() }}>
      <button type="button" class="strip-head" aria-expanded={open()} onClick={() => setOpen(!open())}>
        <span class="tag" classList={{ warm: live() }}>Thinking</span>
        <span class="peek">{open() ? "" : live() ? lines().slice(-2).join("\n") : lines()[0]}</span>
        <small>{lines().length === 1 ? "1 line" : `${lines().length} lines`}</small><Icon name="Down" size={16} class="turn" />
      </button>
      <Fold open={open()}><p class="thinking-text">{p.r.text?.trim()}</p></Fold>
    </div>
  )
}

/** The state of a step: it works, it is done (the check draws itself), or it failed (the cross shakes). */
function State(p: { on: boolean; bad: boolean; held?: boolean }) {
  return (
    <Switch fallback={<Icon name="Check" size={18} class="draw good" />}>
      <Match when={p.held}><Icon name="Ask" size={18} class="held" /></Match>
      <Match when={p.on}><span class="spin" /></Match>
      <Match when={p.bad}><Icon name="Close" size={16} class="shake bad" /></Match>
    </Switch>
  )
}

const held = (t: Row) => running(t) && session()?.prompt?.kind === "permission" && t === (data.rows[current()!] ?? []).findLast(r => r.kind === "tool")

const changedBy = (t: Row): StepFile[] => data.steps[current()!]?.[t.id] ?? []

/** The head of a step: its kind, what it worked on over all the room that is left, and the facts at the end. */
function StepLine(p: { t: Row }) {
  const head = createMemo(() => stepHead(p.t, look["chat.stepWords"] !== "Tools"))
  return (
    <span class="step-line">
      <span class="tag" classList={{ warm: running(p.t), bad: !running(p.t) && !!p.t.error }}><Swap text={held(p.t) ? "Needs you" : head().tag} /></span>
      <span class="subject"><span classList={{ mono: head().code }}>{head().subject}</span><Show when={head().more}><small>{head().more}</small></Show></span>
      <Facts list={stepNews(p.t, changedBy(p.t)).facts} />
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
      <button type="button" class="strip-head" aria-expanded={open()} onClick={() => setOpen(!open())}><StepLine t={p.t} /><State on={running(p.t)} bad={!!p.t.error} held={held(p.t)} /></button>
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
        <button type="button" class="strip-head" aria-expanded={open()} onClick={() => setOpen(!open())}>
          <span class="run-lines"><Show when={now()} fallback={<b>{runTitle(p.tools)}</b>}>{t => <StepLine t={t()} />}</Show><Facts list={facts()} /></span>
          <State on={!!now()} bad={p.tools.some(t => t.error)} held={p.tools.some(held)} /><Icon name="Down" size={16} class="turn" />
        </button>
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
      <For each={changedBy(p.t)}>{f => <ChangedFile id={`step:${p.t.id}`} f={f} open={changedBy(p.t).length === 1} />}</For>
    </div>
  )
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
  const list = () => (Array.isArray(p.t.input?.todos) ? (p.t.input.todos as { content: string; status: string }[]) : [])
  return (
    <div class="card todos">
      <p><Icon name="Plan" size={20} /><b>Plan</b><small>{list().filter(t => t.status === "completed").length} of {list().length}</small></p>
      <ul><For each={list()}>{t => <li class={t.status}><span class="box" classList={{ on: t.status === "completed", now: t.status === "in_progress" }} />{t.content}</li>}</For></ul>
    </div>
  )
}

/** Work that the agent handed over: the mark, the task, the answer, Stop, and inline reply while it runs. */
export function Helper(p: { t: Row }) {
  const [open, setOpen] = createSignal(false)
  const [reply, setReply] = createSignal("")
  const [sent, setSent] = createSignal(false)
  let sentTimer = 0
  onCleanup(() => clearTimeout(sentTimer))
  const delegate = () => {
    const list = data.delegates[current()!] ?? []
    if (!list.length) return undefined
    if (p.t.delegateId) return list.find(d => d.id === p.t.delegateId)
    if (!(p.t.name === "Bash" || p.t.name?.endsWith("delegate"))) return undefined
    const claimed = new Set((data.rows[current()!] ?? []).filter(r => r.kind === "tool" && r.delegateId).map(r => r.delegateId!))
    return list.filter(d => !claimed.has(d.id) && d.harness === p.t.harness && (!p.t.ts || d.startedAt >= p.t.ts - 10_000)).sort((a, b) => a.startedAt - b.startedAt)[0]
  }
  const waiting = () => !!session()?.waitingHelpers?.includes(p.t.id)
  const liveHelper = () => !!session()?.runningHelpers?.includes(p.t.id)
  const active = () => waiting() || liveHelper() || (delegate() ? !delegate()!.done : running(p.t))
  const stopped = () => !active() && !!delegate()?.done && delegate()!.error === "Stopped by user"
  const failed = () => (delegate() ? delegate()!.done && !!delegate()!.error && !stopped() : !active() && !!p.t.error)
  const delegateId = () => delegate()?.id ?? p.t.delegateId
  const isClaude = () => { const h = p.t.harness ?? session()?.window ?? ""; return !h || h === "claude" || h.startsWith("claude_") }
  const stopId = () => delegateId() ?? (isClaude() ? p.t.id : undefined)
  const task = () => String(p.t.input?.description || p.t.input?.role || p.t.input?.prompt || p.t.input?.task || "Subagent")
  /** Its model, effort and run time, only what is known. */
  const facts = () => {
    const d = delegate(), model = d?.model ?? p.t.model
    return [model && modelName(model), d?.effort ?? p.t.effort, ...workTime(d ? [{ ts: d.startedAt, end: d.endedAt ?? undefined }] : p.t.live ? [] : [p.t]).map(f => f.text)].filter(Boolean).join(" · ")
  }
  const preview = () => p.t.result?.split("\n").map(l => l.trim()).find(l => l && !l.startsWith("[mtty-delegate:") && !l.startsWith("Async agent launched"))
  return (
    <div class="card helper" classList={{ open: open() }}>
      <div class="helper-bar">
        <button type="button" class="helper-head" aria-expanded={open()} onClick={() => setOpen(!open())}>
          <span class="face" classList={{ on: active() }}><Mark agent={p.t.harness ?? session()?.window ?? ""} size={20} /></span>
          <span class="grow"><b>{task().split("\n")[0]}</b><small>{stopped() ? "Stopped" : waiting() ? "Waiting for a job" : failed() ? delegate()?.error || preview() || "Failed" : facts() || (active() ? "Working" : preview() || "Done")}</small></span>
          <Show when={!stopped()} fallback={<span class="stop-mark dim" />}><State on={active()} bad={failed()} /></Show><Icon name="Down" size={16} class="turn" />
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
      <Fold open={open()}><div class="details"><Show when={p.t.input?.prompt}><p class="thinking-text">{String(p.t.input!.prompt)}</p></Show><Show when={p.t.result?.trim()}><Markdown text={p.t.result!.trim()} /></Show></div></Fold>
    </div>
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
        <div class="notice"><Switch fallback={<Icon name="Clock" size={18} />}><Match when={p.r.status === "completed"}><Icon name="Check" size={18} class="good" /></Match><Match when={p.r.status === "stopped"}><span class="stop-mark" /></Match><Match when={p.r.status === "failed"}><Icon name="Warning" size={18} class="bad" /></Match></Switch><span>{p.r.text}</span></div>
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
  return (
    <div ref={rise} class="ask" role="group" aria-label={form ? "Question" : "Approval"}>
      <p class="ask-tag"><Icon name={form ? "Chat" : "Ask"} size={14} />{p.prompt.agent ? `${p.prompt.agent} subagent` : form ? "Question" : "Approval needed"}</p>
      <Show when={title}><h2>{title}</h2></Show>
      <Show when={p.prompt.reason}><p class="reason">{p.prompt.reason}</p></Show>
      <Show when={p.prompt.detail}><Show when={whole()} fallback={<button type="button" class="ask-detail mono cut" onClick={() => setWhole(true)}>{p.prompt.detail.trim().replace(/\s*\n\s*/g, " ")}</button>}><pre class="ask-detail" tabindex="0">{p.prompt.detail}</pre></Show></Show>
      <Show when={!form} fallback={<Form questions={p.prompt.form ?? []} armed={armed()} answer={a => answer(-1, a ? { answers: a } : {})} />}>
        <div class="ask-rules"><For each={p.prompt.options.slice(1, last)}>{(o, i) => <Button kind="row" onClick={() => pick(i() + 1)}>{askLabel(o)}</Button>}</For></div>
        <Show when={typing() !== null}><form class="ask-own" onSubmit={e => { e.preventDefault(); const v = new FormData(e.currentTarget).get("own"); if (v) answer(typing()!, { text: v }) }}><input name="own" class="field" placeholder="Your answer" autofocus={!TOUCH} /><Button kind="main" type="submit">Send</Button></form></Show>
        <div class="ask-buttons">
          <Show when={last > 0}><Button kind="stop" disabled={!armed()} onClick={() => pick(last)}>{askLabel(p.prompt.options[last])}</Button></Show>
          <Button kind="main" disabled={!armed()} onClick={() => pick(0)}>{askLabel(p.prompt.options[0] ?? "OK")}</Button>
        </div>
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
