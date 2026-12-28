/** The lines of two texts: " " stays, "-" went, "+" came. */
export function diff(a: string[], b: string[]): [string, string][] {
  const n = a.length, m = b.length
  if (n * m > 250_000) return [...a.map(l => ["-", l] as [string, string]), ...b.map(l => ["+", l] as [string, string])]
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
