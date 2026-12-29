// A full page beside the drawer: Usage, Servers, Look.
import { type JSX } from "solid-js"
import { leave } from "./state"
import { Button, Icon } from "./ui"

export function Page(p: { title: string; wide?: boolean; menu: () => void; action?: JSX.Element; children: JSX.Element }) {
  return (
    <section class="chat" aria-label={p.title}>
      <header class="bar">
        <Button kind="bar" label="Open menu" onClick={p.menu}><Icon name="Menu" /></Button>
        <div class="bar-title"><h1>{p.title}</h1></div>
        {p.action}
        <Button kind="bar" label="Close" onClick={leave}><Icon name="Close" /></Button>
      </header>
      <div class="sheet-page"><div class="sheet-in" classList={{ wide: p.wide }}>{p.children}</div></div>
    </section>
  )
}
