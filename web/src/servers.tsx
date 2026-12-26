// Servers: the services of the phone, as in ServicesScreen.kt. The app on the phone runs them; mttyd passes the commands on.
import { For, Show, createSignal, onCleanup, onMount } from "solid-js"
import { Page } from "./page"
import { type Service, data, listServices, svc } from "./state"
import { Button, CopyButton, Fold, Icon } from "./ui"

const POLL_MS = 5000, LINES = 200
export default function ServersPage(p: { menu: () => void }) {
  const [error, setError] = createSignal<string | null>(null)
  const look = async () => { if (!document.hidden) setError(await listServices()) }
  onMount(() => { void look(); const t = setInterval(look, POLL_MS); onCleanup(() => clearInterval(t)) })
  const groups = () => {
    const all = data.services ?? [], bad = (s: Service) => s.state === "failed" || !!s.error, on = (s: Service) => s.state === "running" || s.state === "starting"
    return [["Needs a look", all.filter(bad)], ["Running", all.filter(s => !bad(s) && on(s))], ["Off", all.filter(s => !bad(s) && !on(s))]] as const
  }
  return (
    <Page title="Servers" detail="Servers and scripts on the phone" menu={p.menu}>
      <Show when={error()}><p class="note bad" role="alert">{error()}</p></Show>
      <Show when={data.services} fallback={<Show when={!error()}><p class="note"><span class="spin" /> Asking the phone…</p></Show>}>
        <For each={groups()}>{([title, list]) => <Show when={list.length}><h2>{title} <span>{list.length}</span></h2><div class="group"><For each={list.map(s => s.id)}>{id => <Row s={() => data.services!.find(s => s.id === id)} />}</For></div></Show>}</For>
        <Show when={!data.services!.length}><p class="note">No servers yet.</p></Show>
        <p class="note">Add or edit one on the phone, or ask an agent to do it.</p>
      </Show>
    </Page>
  )
}

function Row(p: { s: () => Service | undefined }) {
  const [open, setOpen] = createSignal(false)
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal<string | null>(null)
  const [log, setLog] = createSignal<string[] | null>(null)
  let box: HTMLPreElement | undefined
  const s = () => p.s()
  const on = () => s()?.state === "running" || s()?.state === "starting"
  const run = async (cmd: string) => {
    setBusy(true)
    const r = await svc(cmd, s()!.id)
    setError(r.ok ? null : r.error ?? "That did not work.")
    await listServices()
    setBusy(false)
  }
  const read = async () => {
    if (!open() || document.hidden || !s()) return
    const r = await svc("logs", s()!.id, LINES)
    const end = !box || box.scrollHeight - box.scrollTop - box.clientHeight < 40
    setLog(r.ok ? r.lines ?? [] : [r.error ?? "No log."])
    if (end) box?.scrollTo(0, box.scrollHeight)
  }
  const poll = setInterval(read, POLL_MS)
  onCleanup(() => clearInterval(poll))
  const words = () => ({ running: "Running", starting: "Starting", failed: "Failed", stopped: "Off" })[s()?.state ?? ""] ?? s()?.state
  return (
    <Show when={s()}>
      <div class="server">
        <div class="set-row">
          <button type="button" class="server-main grow" aria-expanded={open()} onClick={() => { setOpen(!open()); void read() }}>
            <span class={`server-mark s-${s()!.state}`}><Icon name={s()!.id === "tailscale" ? "Tunnel" : s()!.port ? "Servers" : "Terminal"} size={22} /></span>
            <span class="grow"><b>{s()!.label}</b><small>{words()}{s()!.port ? ` · Port ${s()!.port}` : ""}</small></span>
          </button>
          <Show when={s()!.state === "running" && s()!.port}><a class="b" href={`http://${location.hostname}:${s()!.port}`} target="_blank" rel="noreferrer noopener">Open</a></Show>
          <button type="button" class="switch" role="switch" aria-checked={on()} aria-label={s()!.label} disabled={busy()} onClick={() => run(on() ? "stop" : "start")}><i /></button>
        </div>
        <Show when={error() || s()!.error}><p class="server-error bad">{error() || s()!.error}</p></Show>
        <Fold open={open()}><div class="details"><div class="server-tools"><b class="grow">Log</b><CopyButton text={() => (log() ?? []).join("\n")} label="Copy the log" /><Show when={on()}><Button disabled={busy()} onClick={() => run("restart")}>Restart</Button></Show></div><pre ref={box} class="result" tabindex="0">{log() ? log()!.join("\n") || "The log is empty." : "Reading…"}</pre></div></Fold>
      </div>
    </Show>
  )
}
