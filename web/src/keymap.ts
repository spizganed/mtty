// The keyboard shortcuts as data: which key event does what (shortcuts.tsx does it). No DOM here, so npm test sees it.
export type Action = { do: "search" | "new" | "escape" | "terminal" | "changes" | "usage" | "list" | "box" | "help" } | { do: "step"; by: 1 | -1 } | { do: "pick"; n: number }
/** Where the key was pressed. `tabs`: the browser has Alt+1…9 for its tabs, as on Linux. */
export type At = { mac: boolean; tabs?: boolean; terminal: boolean; field: boolean; dialog: boolean }
type Key = Pick<KeyboardEvent, "key" | "code" | "altKey" | "ctrlKey" | "metaKey" | "shiftKey" | "isComposing" | "keyCode" | "repeat" | "defaultPrevented" | "getModifierState">

const LETTERS: Record<string, "new" | "terminal" | "changes" | "usage" | "list"> = { KeyN: "new", KeyT: "terminal", KeyC: "changes", KeyU: "usage", KeyB: "list" }

/** Null: the key is not ours, it stays with the browser, the program or the field. */
export function action(e: Key, at: At): Action | null {
  // AltGr types letters (Windows gives it as Ctrl+Alt), an input method owns its keys.
  if (e.defaultPrevented || e.isComposing || e.keyCode === 229 || at.dialog || e.getModifierState("AltGraph") || (e.ctrlKey && e.altKey)) return null
  // Ctrl+K in a terminal or in a field of a Mac cuts the line: there the search is Cmd+K.
  if ((at.mac ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey && !at.terminal) && !e.altKey && !e.shiftKey && e.key.toLowerCase() === "k") return e.repeat ? null : { do: "search" }
  if (e.ctrlKey || e.metaKey) return null
  if (e.altKey) {
    // A terminal gives its program every key: only with Shift it is ours. Option of a Mac types characters in a field.
    if (at.terminal ? !e.shiftKey : at.mac && at.field) return null
    if (e.code === "ArrowUp" || e.code === "ArrowDown") return { do: "step", by: e.code === "ArrowUp" ? -1 : 1 }
    if (e.repeat) return null
    const digit = /^Digit([1-9])$/.exec(e.code)
    if (digit) return at.tabs ? null : { do: "pick", n: Number(digit[1]) }
    return LETTERS[e.code] ? { do: LETTERS[e.code] } : null
  }
  if (at.terminal || e.repeat) return null
  if (e.key === "Escape") return { do: "escape" }
  if (at.field) return null
  return e.key === "/" ? { do: "box" } : e.key === "?" ? { do: "help" } : null
}
