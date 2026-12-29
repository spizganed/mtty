// Rename a chat, as in the app: the name goes with the chat to the phone, and an empty one gives the title of the agent back.
import { Show, createSignal } from "solid-js"
import { data, send, setToast } from "./state"
import { Button, Dialog } from "./ui"

const [renaming, rename] = createSignal<{ chat: string; title: string } | null>(null)
export { rename }

export function RenameDialog() {
  let field!: HTMLInputElement
  const close = () => rename(null)
  const save = () => {
    if (send("chat-names", { chat: renaming()!.chat, name: field.value })) close()
    else setToast({ text: "The phone is not connected.", error: true })
  }
  return (
    <Show when={renaming()} keyed>{r => (
      <Dialog title="Rename Chat" onClose={close} buttons={<><Button class="no" onClick={close}>Cancel</Button><Button kind="main" onClick={save}>Save</Button></>}>
        <input class="field" maxlength="200" value={data.names[r.chat] ?? r.title} aria-label="Name" ref={el => { field = el; setTimeout(() => el.select(), 50) }} onKeyDown={e => { if (e.key === "Enter" && !e.isComposing) { e.preventDefault(); save() } }} />
      </Dialog>
    )}</Show>
  )
}
