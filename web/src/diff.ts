/** The lines of two texts: " " stays, "-" went, "+" came. */
export function diff(a: string[], b: string[], most = 250_000): [string, string][] {
  const n = a.length, m = b.length
  if (n * m > most) return [...a.map(l => ["-", l] as [string, string]), ...b.map(l => ["+", l] as [string, string])]
  const t = Array.from({ length: n + 1 }, () => new Uint16Array(m + 1))
  for (let i = n - 1; i >= 0; i--) for (let j = m - 1; j >= 0; j--) t[i][j] = a[i] === b[j] ? t[i + 1][j + 1] + 1 : Math.max(t[i + 1][j], t[i][j + 1])
  const out: [string, string][] = []
  for (let i = 0, j = 0; i < n || j < m; ) {
    if (i < n && j < m && a[i] === b[j]) out.push([" ", a[i]]), i++, j++
    else if (j >= m || (i < n && t[i + 1][j] >= t[i][j + 1])) out.push(["-", a[i++]])
    else out.push(["+", b[j++]])
  }
  return out
}

const CONTEXT = 3
/** The changes of a whole file, each with the lines around it. "~": lines left out. */
export function hunks(before: string, after: string): [string, string][] {
  const lines = (s: string) => (s ? s.replace(/\n$/, "").split("\n") : []), a = lines(before), b = lines(after)
  let top = 0, end = 0
  while (top < a.length && top < b.length && a[top] === b[top]) top++
  while (end < a.length - top && end < b.length - top && a[a.length - 1 - end] === b[b.length - 1 - end]) end++
  const from = Math.max(0, top - CONTEXT), rest = Math.max(0, end - CONTEXT)
  const all = diff(a.slice(from, a.length - rest), b.slice(from, b.length - rest), 9_000_000)
  const near = new Set(all.flatMap(([k], i) => (k === " " ? [] : Array.from({ length: 2 * CONTEXT + 1 }, (_, n) => i + n - CONTEXT))))
  const out: [string, string][] = from ? [["~", "⋯"]] : []
  all.forEach((l, i) => { if (near.has(i)) out.push(l); else if (out.at(-1)?.[0] !== "~") out.push(["~", "⋯"]) })
  if (rest && out.at(-1)?.[0] !== "~") out.push(["~", "⋯"])
  return out
}
