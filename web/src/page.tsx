// A full page beside the drawer: Usage, Servers, Look.
import { type JSX, Show } from "solid-js"
import { leave } from "./state"
import { Button, Icon } from "./ui"

export function Page(p: { title: string; detail?: string; menu: () => void; children: JSX.Element }) {
  return (
    <section class="chat" aria-label={p.title}>
      <header class="bar">
        <Button kind="bar" label="Menu" onClick={p.menu}><Icon name="Menu" /></Button>
        <div class="bar-title"><h1>{p.title}</h1><Show when={p.detail}><p>{p.detail}</p></Show></div>
        <Button kind="bar" label="Close" onClick={leave}><Icon name="Close" /></Button>
      </header>
      <div class="sheet-page"><div class="sheet-in">{p.children}</div></div>
    </section>
  )
}
