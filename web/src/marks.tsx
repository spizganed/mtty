// The marks that draw themselves, with the lines and times of WorkingMark.kt.
import { type JSX } from "solid-js"
import { still } from "./motion"

/** A line of these marks: 0.14 of the size, as in the app. */
const line = (size: number) => Math.max(1.8, size * 0.14) / size
const box = (size: number, name: string, play: boolean | undefined, children: JSX.Element) =>
  <svg class={`stroke ${name}`} classList={{ play: !!play && !still() }} width={size} height={size} viewBox="0 0 1 1" stroke-width={line(size)} role="img" aria-label={name === "check" ? "Done" : "Failed"}>{children}</svg>

/** The check draws itself from left to right. `play`: only for what gets done now, not for what was done before (AnimatedCheckMark). */
export const CheckMark = (p: { size?: number; play?: boolean }) => box(p.size ?? 16, "check", p.play, <path pathLength={1} d="M.2 .53L.42 .74L.82 .29" />)
/** The cross draws its two lines, and the end of it is a short shake (AnimatedErrorXMark). */
export const CrossMark = (p: { size?: number; play?: boolean }) => box(p.size ?? 16, "cross", p.play, <><path pathLength={1} d="M.26 .26L.74 .74" /><path pathLength={1} d="M.74 .26L.26 .74" /></>)

/** Words of a state in progress ("Thinking"): a light band moves across them (ShimmerText). The band is a window over the same words in the color of the text: it goes one way, and they the other. */
export function Shimmer(p: { text: string; class?: string }) {
  return <span class={`shimmer ${p.class ?? ""}`}>{p.text}{!still() && <span class="band" aria-hidden="true"><span>{p.text}</span></span>}</span>
}
