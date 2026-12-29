// The keyboard shortcuts of the page, and the dialog that lists them ("?"). Which key does what: keymap.ts.
import { For, Show, createSignal, onCleanup } from "solid-js"
import { activeOrder } from "./drawer"
import { type Action, action } from "./keymap"
import { beside, closeReview, current, data, go, newTerminal, openReview, openSide, review, roomy, session, show, side } from "./state"
import { Button, Dialog } from "./ui"
import "./shortcuts.css"

const MAC = /Mac|iPhone|iPad/.test(navigator.platform)
const TABS = !MAC && /Linux/.test(navigator.platform)
const ALT = MAC ? "⌥" : "Alt"

const HELP: [string, ...string[][]][] = [
  ["Search chats", [MAC ? "⌘" : "Ctrl", "K"]],
  ["New chat", [ALT, "N"]],
  ["Chat before or after", [ALT, "↑"], [ALT, "↓"]],
  ...(TABS ? [] : [["Open chat by number", [ALT, "1…9"]] as [string, string[]]]),
  ["List of chats", [ALT, "B"]],
  ["Terminal", [ALT, "T"]],
  ["Changed files", [ALT, "C"]],
  ["Usage", [ALT, "U"]],
  ["Message box", ["/"]],
  ["Close", ["Esc"]],
  ["This list", ["?"]],
]

/** The open chats as the list shows them: the pinned ones first. */
function chats() {
  const all = activeOrder(data.sessions), pinned = (s: (typeof all)[number]) => data.pins.includes(s.chat || s.name)
  return [...all.filter(pinned), ...all.filter(s => !pinned(s))]
}

export function Shortcuts(p: { search: () => void; list: () => void; escape: () => boolean }) {
  const [help, setHelp] = createSignal(false)
  /** False: there is nothing to do here, so the key stays with the browser. */
  const run = (a: Action): boolean => {
    switch (a.do) {
      case "search": p.search(); break
      case "new": go(null); break
      case "list": p.list(); break
      case "escape": return p.escape()
      case "help": setHelp(true); break
      case "step": {
        const all = chats(), i = all.findIndex(s => s.name === current())
        if (!all.length) return false
        go(all[i < 0 ? (a.by > 0 ? 0 : all.length - 1) : (i + a.by + all.length) % all.length].name)
        break
      }
      case "pick": {
        const s = chats()[a.n - 1]
        if (!s) return false
        go(s.name)
        break
      }
      case "box": {
        const box = document.querySelector<HTMLElement>("section.chat:not([inert]) .composer textarea")
        box?.focus()
        return !!box
      }
      case "usage": {
        // The button of the chat knows where its usage goes. With no chat on screen: the page.
        const button = document.querySelector<HTMLElement>(".chat > header.bar > [aria-label^='Usage']")
        if (button) button.click()
        else show("usage")
        break
      }
      case "changes": {
        if (!session()) return false
        if (review()) closeReview()
        else openReview(current()!, "")
        break
      }
      case "terminal": {
        const s = session()
        if (!s) return false
        if (roomy()) {
          const on = side() !== "terminal" || !!review()
          closeReview()
          openSide(on ? "terminal" : null)
        } else {
          // Terminal Here of the chat menu: no room beside the chat.
          if (!s.path || !(s.caps?.terminal ?? s.window !== "deepseek")) return false
          const shell = data.terminals.find(t => t.name === beside[s.name]) ?? data.terminals.find(t => t.window === "shell" && t.path === s.path)
          if (shell) go(shell.name)
          else newTerminal(s.path)
        }
        break
      }
    }
    return true
  }
  // A terminal keeps its keys from the page, so its few come on the way down. The rest after the part with the focus had them.
  const listen = (down: boolean) => {
    const on = (e: KeyboardEvent) => {
      const el = e.target as Element, terminal = !!el.closest?.(".xterm")
      if (terminal !== down) return
      const a = action(e, {
        mac: MAC, tabs: TABS, terminal, field: !!el.closest?.("input, textarea, select, [contenteditable]"),
        // A part that is on its way out is inert.
        dialog: [...document.querySelectorAll(".dialog, .popup, .viewer")].some(x => !x.closest("[inert]")),
      })
      if (!a || !run(a)) return
      e.preventDefault()
      if (down) e.stopPropagation()
    }
    document.addEventListener("keydown", on, down)
    onCleanup(() => document.removeEventListener("keydown", on, down))
  }
  listen(true)
  listen(false)
  return (
    <Show when={help()}>
      <Dialog title="Keyboard Shortcuts" onClose={() => setHelp(false)} buttons={<Button kind="main" onClick={() => setHelp(false)}>Done</Button>}>
        <dl class="sc-list">
          <For each={HELP}>{([what, ...combos]) => (
            <div class="sc-row">
              <dt>{what}</dt>
              <dd><For each={combos}>{keys => <span class="sc-keys"><For each={keys}>{k => <kbd class="sc-key">{k}</kbd>}</For></span>}</For></dd>
            </div>
          )}</For>
        </dl>
        <p class="sc-note">In a terminal, add {MAC ? "⇧" : "Shift"} to the {ALT} shortcuts.</p>
      </Dialog>
    </Show>
  )
}
