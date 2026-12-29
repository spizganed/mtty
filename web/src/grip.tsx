// The edge of the list and of the panel beside a chat: drag it, or use the arrow keys. A double click gives the usual width back.
import { createSignal } from "solid-js"
import { look } from "./prefs"

const KEY = "mtty.widths"
const read = (): Record<string, number> => { try { return JSON.parse(localStorage.getItem(KEY) ?? "{}") ?? {} } catch { return {} } }
/** The widths that the user gave, by part. The limits are in the styles: a smaller window keeps the choice. */
const [widths, setWidths] = createSignal(read())
export const widthOf = (part: string) => (Number.isFinite(widths()[part]) ? `${widths()[part]}px` : undefined)
function keep(part: string, px?: number) {
  const { [part]: _, ...rest } = widths()
  setWidths(px === undefined ? rest : { ...rest, [part]: Math.round(px) })
}
const save = () => { try { localStorage.setItem(KEY, JSON.stringify(widths())) } catch { /* it holds until the page closes */ } }

/** `side`: where the part is, seen from its edge. `of`: the element that has the width. */
export function Grip(p: { part: string; label: string; side: "left" | "right"; of: () => Element | null | undefined }) {
  // A rect is in pixels of the window, a style in ours: the UI scale is a zoom.
  const now = () => (p.of()?.getBoundingClientRect().width ?? 0) / look.ui_scale
  const sign = () => (p.side === "left" ? 1 : -1)
  let from: { x: number; width: number } | null = null
  const end = () => { if (from) { from = null; save() } }
  return (
    <div class={`grip grip-${p.side}`} role="separator" aria-orientation="vertical" aria-label={p.label} aria-valuenow={widths()[p.part] ?? 0} tabindex="0"
      onPointerDown={e => { if (e.button) return; e.preventDefault(); e.currentTarget.setPointerCapture(e.pointerId); from = { x: e.clientX, width: now() } }}
      onPointerMove={e => { if (from && e.clientX !== from.x) keep(p.part, from.width + (sign() * (e.clientX - from.x)) / look.ui_scale) }}
      onPointerUp={end} onLostPointerCapture={end}
      onDblClick={() => { keep(p.part); save() }}
      onKeyDown={e => { const by = e.key === "ArrowRight" ? 16 : e.key === "ArrowLeft" ? -16 : 0; if (by) { e.preventDefault(); keep(p.part, now() + sign() * by); save() } }} />
  )
}
