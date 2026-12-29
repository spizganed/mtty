// The panel beside a chat on a wide window: its subagents, its usage, or a terminal in its folder. Review docks in the same place.
import { For, Match, Show, Suspense, Switch, createMemo, lazy } from "solid-js"
import { Helper, helpers } from "./chat"
import { ChatUsage } from "./chatusage"
import { beside, current, data, newTerminal, openSide, session, side } from "./state"
import { Button, Icon, flow } from "./ui"

const Terminal = lazy(() => import("./term"))

export function Side() {
  return (
    <section class="side chat" aria-label={side() === "agents" ? "Subagents" : side() === "usage" ? "Usage" : "Terminal"}>
      <Switch fallback={<Shell />}>
        <Match when={side() === "agents"}><Agents /></Match>
        <Match when={side() === "usage"}><Head title="Usage" /><Show when={current()} keyed>{_ => <div class="side-list cu-side"><ChatUsage /></div>}</Show></Match>
      </Switch>
    </section>
  )
}

const Head = (p: { title: string }) => (
  <header class="bar"><div class="bar-title"><h1>{p.title}</h1></div><Button kind="bar" label="Close panel" onClick={() => openSide(null)}><Icon name="Close" /></Button></header>
)

function Agents() {
  /** The ones that work are on top, the newest first in each part. */
  const list = createMemo(() => { const all = helpers().reverse(); return [...all.filter(x => x.working), ...all.filter(x => !x.working)].map(x => x.t) })
  return (<>
    <Head title="Subagents" />
    <div class="side-list" ref={flow}><For each={list()} fallback={<p class="note">No subagents in this chat.</p>}>{t => <Helper t={t} />}</For></div>
  </>)
}

/** The terminal that the user opened here, else a shell that is in the folder of the chat already. */
function Shell() {
  const name = createMemo(() => (data.terminals.find(t => t.name === beside[current()!]) ?? data.terminals.find(t => t.window === "shell" && t.path === session()?.path))?.name)
  return (
    <Show when={name()} keyed fallback={<><Head title="Terminal" /><div class="side-empty"><Button onClick={() => newTerminal(session()?.path ?? "/root", current())}><Icon name="Plus" size={18} />New Terminal</Button></div></>}>
      {n => <Suspense><Terminal name={n} /></Suspense>}
    </Show>
  )
}
