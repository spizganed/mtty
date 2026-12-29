// The QR code of the pairing page: version 3, level M, bytes, mask 0. It holds up to 42 characters, and the text of a pairing has 26.
const SIZE = 29, DATA = 44, EC = 26

/** The error correction bytes of `data` (Reed-Solomon over GF(256)). */
function correction(data: number[]): number[] {
  const exp: number[] = [], log: number[] = []
  for (let i = 0, x = 1; i < 255; i++) { exp[i] = x; log[x] = i; x = x << 1 ^ (x & 128 ? 0x11d : 0) }
  const mul = (a: number, b: number) => (a && b ? exp[(log[a] + log[b]) % 255] : 0)
  let poly = [1]
  for (let i = 0; i < EC; i++) poly = [...poly, 0].map((c, k) => c ^ mul(poly[k - 1] ?? 0, exp[i]))
  const rest = [...data, ...Array<number>(EC).fill(0)]
  for (let i = 0; i < data.length; i++) { const f = rest[i]; poly.forEach((c, k) => { rest[i + k] ^= mul(c, f) }) }
  return rest.slice(data.length)
}

/** The rows of the code: true is dark. */
export function qr(text: string): boolean[][] {
  const bytes = [...new TextEncoder().encode(text)]
  if (bytes.length > DATA - 2) throw new Error("too long for the QR code")
  const bits: number[] = []
  const put = (v: number, n: number) => { for (let i = n - 1; i >= 0; i--) bits.push(v >> i & 1) }
  put(4, 4); put(bytes.length, 8); bytes.forEach(b => put(b, 8)); put(0, 4)
  const data = Array.from({ length: bits.length / 8 }, (_, i) => parseInt(bits.slice(i * 8, i * 8 + 8).join(""), 2))
  for (let pad = 0xec; data.length < DATA; pad ^= 0xec ^ 0x11) data.push(pad)

  const grid: (boolean | null)[][] = Array.from({ length: SIZE }, () => Array<boolean | null>(SIZE).fill(null))
  const square = (row: number, col: number, r: number, dark: (d: number) => boolean) => {
    for (let y = -r; y <= r; y++) for (let x = -r; x <= r; x++) if (grid[row + y]?.[col + x] !== undefined) grid[row + y][col + x] = dark(Math.max(Math.abs(x), Math.abs(y)))
  }
  for (const [row, col] of [[3, 3], [3, SIZE - 4], [SIZE - 4, 3]]) square(row, col, 4, d => d !== 2 && d !== 4)
  square(22, 22, 2, d => d !== 1)
  for (let i = 8; i < SIZE - 8; i++) grid[6][i] = grid[i][6] = i % 2 === 0
  // Level M with mask 0, with its own correction: 101010000010010.
  const format = 0b101010000010010, bit = (i: number) => !!(format >> i & 1)
  for (let i = 0; i < 15; i++) {
    grid[i < 6 ? i : i < 8 ? i + 1 : SIZE - 15 + i][8] = bit(i)
    grid[8][i < 8 ? SIZE - 1 - i : i === 8 ? 7 : 14 - i] = bit(i)
  }
  grid[SIZE - 8][8] = true

  const all = [...data, ...correction(data)].flatMap(b => [7, 6, 5, 4, 3, 2, 1, 0].map(i => b >> i & 1))
  let at = 0
  for (let col = SIZE - 1, up = true; col > 0; col -= 2, up = !up) {
    if (col === 6) col--
    for (let i = 0; i < SIZE; i++) for (const x of [col, col - 1]) {
      const y = up ? SIZE - 1 - i : i
      if (grid[y][x] === null) grid[y][x] = !!(all[at++] ?? 0) !== ((x + y) % 2 === 0)
    }
  }
  return grid as boolean[][]
}
