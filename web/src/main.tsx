import { For, Match, Show, Switch, createSignal } from "solid-js"
import { render } from "solid-js/web"
import { connect, pair, sessions, state } from "./link"

function Pair() {
  const [error, setError] = createSignal<string | null>(null)
  const [busy, setBusy] = createSignal(false)
  let field!: HTMLInputElement
  const go = async () => {
    const code = field.value.replace(/\D/g, "")
    if (code.length !== 6 || busy()) return
    setBusy(true)
    const e = await pair(code)
    setBusy(false)
    setError(e)
    if (e) field.select()
  }
  return (
    <main class="card">
      <h1>Pair this PC</h1>
      <p>
        On your phone open <b>Settings, Servers and remote access, mtty on your PC</b> and tap <b>Show a code</b>.
      </p>
      <input
        ref={field} class="code" inputmode="numeric" autocomplete="one-time-code" maxlength="7" placeholder="000 000"
        aria-label="Code from the phone" autofocus onInput={() => { setError(null); void go() }}
      />
      <p class="error" role="alert">{error()}</p>
    </main>
  )
}

function Chats() {
  return (
    <main class="card">
      <h1>Connected</h1>
      <Show when={sessions().length} fallback={<p>No open chats on the phone.</p>}>
        <ul>
          <For each={sessions()}>{s => <li><span class="dot" classList={{ busy: s.busy }} />{s.title || s.name}</li>}</For>
        </ul>
      </Show>
    </main>
  )
}

render(
  () => (
    <Switch>
      <Match when={state() === "unpaired"}><Pair /></Match>
      <Match when={state() === "open"}><Chats /></Match>
      <Match when={state() === "connecting"}><main class="card"><h1>Looking for your phone…</h1></main></Match>
    </Switch>
  ),
  document.getElementById("app")!,
)
void connect()
