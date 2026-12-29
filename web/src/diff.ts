/** The lines of two texts: " " stays, "-" went, "+" came. */
export function diff(a: string[], b: string[], most = 400_000): [string, string][] {
  let top = 0, end = 0
  while (top < a.length && top < b.length && a[top] === b[top]) top++
  while (end < a.length - top && end < b.length - top && a[a.length - 1 - end] === b[b.length - 1 - end]) end++
  const n = a.length - top - end, m = b.length - top - end
  const out: [string, string][] = []
  for (let i = 0; i < top; i++) out.push([" ", a[i]])
  if (n === 0) {
    for (let j = 0; j < m; j++) out.push(["+", b[top + j]])
  } else if (m === 0) {
    for (let i = 0; i < n; i++) out.push(["-", a[top + i]])
  } else if (n * m > most) {
    for (let i = 0; i < n; i++) out.push(["-", a[top + i]])
    for (let j = 0; j < m; j++) out.push(["+", b[top + j]])
  } else {
    const stride = m + 1
    const t = new Uint16Array((n + 1) * stride) // an LCS is at most the shorter side: under 3000 here
    for (let i = n - 1; i >= 0; i--) {
      const row = i * stride, next = row + stride, ai = a[top + i]
      for (let j = m - 1; j >= 0; j--) {
        t[row + j] = ai === b[top + j] ? t[next + j + 1] + 1 : Math.max(t[next + j], t[row + j + 1])
      }
    }
    for (let i = 0, j = 0; i < n || j < m; ) {
      if (i < n && j < m && a[top + i] === b[top + j]) out.push([" ", a[top + i]]), i++, j++
      else if (j >= m || (i < n && t[(i + 1) * stride + j] >= t[i * stride + j + 1])) out.push(["-", a[top + i++]])
      else out.push(["+", b[top + j++]])
    }
  }
  for (let i = a.length - end; i < a.length; i++) out.push([" ", a[i]])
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
  const near = new Uint8Array(all.length)
  for (let i = 0; i < all.length; i++) {
    if (all[i][0] === " ") continue
    const lo = Math.max(0, i - CONTEXT), hi = Math.min(all.length - 1, i + CONTEXT)
    for (let k = lo; k <= hi; k++) near[k] = 1
  }
  const out: [string, string][] = from ? [["~", "⋯"]] : []
  for (let i = 0; i < all.length; i++) {
    if (near[i]) out.push(all[i])
    else if (out.at(-1)?.[0] !== "~") out.push(["~", "⋯"])
  }
  if (rest && out.at(-1)?.[0] !== "~") out.push(["~", "⋯"])
  return out
}
