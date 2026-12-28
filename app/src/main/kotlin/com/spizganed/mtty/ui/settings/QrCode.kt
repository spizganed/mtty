package com.spizganed.mtty.ui.settings

/**
 * Minimal ISO/IEC 18004 QR Code encoder: byte mode, error correction level M, versions 1–8 (up to 152 UTF-8 bytes).
 * [get] returns true for a dark module at column [x], row [y] (without quiet zone).
 */
internal class QrCode internal constructor(val size: Int, private val modules: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]

    internal companion object {
        private data class Spec(
            val version: Int,
            val totalData: Int,
            val ecPerBlock: Int,
            val g1Blocks: Int,
            val g1Data: Int,
            val g2Blocks: Int,
            val g2Data: Int,
            val alignment: IntArray,
        ) {
            val size: Int get() = 17 + 4 * version
            val capacity: Int get() = totalData - 2 // 4-bit mode + 8-bit length (versions 1–9)
        }

        // ISO/IEC 18004 Table 9 & Table E.1, EC level M.
        private val SPECS = arrayOf(
            Spec(1, 16, 10, 1, 16, 0, 0, intArrayOf()),
            Spec(2, 28, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
            Spec(3, 44, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
            Spec(4, 64, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
            Spec(5, 86, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
            Spec(6, 108, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
            Spec(7, 124, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
            Spec(8, 154, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        )

        private val GF_EXP = IntArray(512)
        private val GF_LOG = IntArray(256)

        init {
            var x = 1
            for (i in 0 until 255) {
                GF_EXP[i] = x
                GF_LOG[x] = i
                x = x shl 1
                if (x and 0x100 != 0) x = x xor 0x11D
            }
            for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
        }

        private fun gfMul(a: Int, b: Int): Int =
            if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

        internal fun reedSolomon(data: ByteArray, ecLen: Int): ByteArray {
            var gen = intArrayOf(1)
            for (i in 0 until ecLen) {
                val next = IntArray(gen.size + 1)
                val root = GF_EXP[i]
                for (j in gen.indices) {
                    next[j] = next[j] xor gen[j]
                    next[j + 1] = next[j + 1] xor gfMul(gen[j], root)
                }
                gen = next
            }
            val rem = IntArray(ecLen)
            for (b in data) {
                val factor = (b.toInt() and 0xFF) xor rem[0]
                System.arraycopy(rem, 1, rem, 0, ecLen - 1)
                rem[ecLen - 1] = 0
                for (j in 0 until ecLen) rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
            }
            return ByteArray(ecLen) { rem[it].toByte() }
        }

        internal fun formatBits(mask: Int): Int {
            // EC level M is 0b00, followed by 3-bit mask.
            val data = mask and 0x7
            var rem = data shl 10
            for (i in 4 downTo 0) {
                if ((rem and (1 shl (i + 10))) != 0) rem = rem xor (0x537 shl i)
            }
            return ((data shl 10) or rem) xor 0x5412
        }

        internal fun versionBits(version: Int): Int {
            var rem = version shl 12
            for (i in 5 downTo 0) {
                if ((rem and (1 shl (i + 12))) != 0) rem = rem xor (0x1F25 shl i)
            }
            return (version shl 12) or rem
        }

        internal fun encodeData(bytes: ByteArray, totalData: Int): ByteArray {
            val out = ByteArray(totalData)
            var bitPos = 0
            fun putBits(value: Int, count: Int) {
                for (i in count - 1 downTo 0) {
                    if (((value ushr i) and 1) != 0) {
                        out[bitPos ushr 3] = (out[bitPos ushr 3].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
                    }
                    bitPos++
                }
            }
            putBits(0b0100, 4) // byte mode
            putBits(bytes.size, 8)
            for (b in bytes) putBits(b.toInt() and 0xFF, 8)
            val totalBits = totalData * 8
            val term = minOf(4, totalBits - bitPos)
            putBits(0, term)
            val rem = bitPos and 7
            if (rem != 0) putBits(0, 8 - rem)
            var idx = bitPos ushr 3
            var pad = 0
            while (idx < totalData) {
                out[idx++] = if (pad % 2 == 0) 0xEC.toByte() else 0x11.toByte()
                pad++
            }
            return out
        }

        private fun interleave(spec: Spec, data: ByteArray): ByteArray {
            val dataBlocks = ArrayList<ByteArray>(spec.g1Blocks + spec.g2Blocks)
            val ecBlocks = ArrayList<ByteArray>(spec.g1Blocks + spec.g2Blocks)
            var pos = 0
            repeat(spec.g1Blocks) {
                val block = data.copyOfRange(pos, pos + spec.g1Data)
                pos += spec.g1Data
                dataBlocks.add(block)
                ecBlocks.add(reedSolomon(block, spec.ecPerBlock))
            }
            repeat(spec.g2Blocks) {
                val block = data.copyOfRange(pos, pos + spec.g2Data)
                pos += spec.g2Data
                dataBlocks.add(block)
                ecBlocks.add(reedSolomon(block, spec.ecPerBlock))
            }
            val total = spec.totalData + spec.ecPerBlock * dataBlocks.size
            val out = ByteArray(total)
            var outIdx = 0
            val maxData = maxOf(spec.g1Data, spec.g2Data)
            for (i in 0 until maxData) {
                for (b in dataBlocks) if (i < b.size) out[outIdx++] = b[i]
            }
            for (i in 0 until spec.ecPerBlock) {
                for (b in ecBlocks) out[outIdx++] = b[i]
            }
            return out
        }

        fun encode(text: String): QrCode {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val spec = SPECS.firstOrNull { bytes.size <= it.capacity }
                ?: throw IllegalArgumentException("Text too long for QR code: ${bytes.size} bytes")
            val data = encodeData(bytes, spec.totalData)
            val codewords = interleave(spec, data)
            val size = spec.size
            val base = BooleanArray(size * size)
            val isFunc = BooleanArray(size * size)

            fun setFunc(x: Int, y: Int, dark: Boolean) {
                base[y * size + x] = dark
                isFunc[y * size + x] = true
            }

            fun drawFinder(cx: Int, cy: Int) {
                for (dy in -4..4) {
                    for (dx in -4..4) {
                        val x = cx + dx
                        val y = cy + dy
                        if (x in 0 until size && y in 0 until size) {
                            val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                            setFunc(x, y, d != 2 && d != 4)
                        }
                    }
                }
            }

            // Finder patterns + separators.
            drawFinder(3, 3)
            drawFinder(size - 4, 3)
            drawFinder(3, size - 4)

            // Timing patterns.
            for (i in 0 until size) {
                if (!isFunc[6 * size + i]) setFunc(i, 6, i % 2 == 0)
                if (!isFunc[i * size + 6]) setFunc(6, i, i % 2 == 0)
            }

            // Alignment patterns.
            for (ay in spec.alignment) {
                for (ax in spec.alignment) {
                    if (isFunc[ay * size + ax]) continue
                    for (dy in -2..2) {
                        for (dx in -2..2) {
                            val d = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                            setFunc(ax + dx, ay + dy, d != 1)
                        }
                    }
                }
            }

            // Reserve format info areas and dark module.
            for (i in 0..8) {
                if (!isFunc[8 * size + i]) setFunc(i, 8, false)
                if (!isFunc[i * size + 8]) setFunc(8, i, false)
            }
            for (i in 0..7) {
                setFunc(size - 1 - i, 8, false)
                if (i < 7) setFunc(8, size - 1 - i, false)
            }
            setFunc(8, 4 * spec.version + 9, true)

            // Version info (version >= 7).
            if (spec.version >= 7) {
                val bits = versionBits(spec.version)
                for (i in 0 until 18) {
                    val dark = ((bits ushr i) and 1) != 0
                    val a = size - 11 + (i % 3)
                    val b = i / 3
                    setFunc(a, b, dark)
                    setFunc(b, a, dark)
                }
            }

            // Place codewords in zigzag order.
            var bitIdx = 0
            val totalBits = codewords.size * 8
            var upward = true
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (step in 0 until size) {
                    val y = if (upward) size - 1 - step else step
                    for (dx in 0..1) {
                        val x = right - dx
                        val idx = y * size + x
                        if (!isFunc[idx]) {
                            val dark = if (bitIdx < totalBits) {
                                ((codewords[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                            } else {
                                false
                            }
                            base[idx] = dark
                            bitIdx++
                        }
                    }
                }
                upward = !upward
                right -= 2
            }

            // Try all 8 masks and pick the lowest penalty score.
            var bestScore = Int.MAX_VALUE
            var best = base
            for (mask in 0..7) {
                val candidate = base.copyOf()
                for (y in 0 until size) {
                    for (x in 0 until size) {
                        val idx = y * size + x
                        if (!isFunc[idx] && maskBit(mask, x, y)) candidate[idx] = !candidate[idx]
                    }
                }
                applyFormat(candidate, size, formatBits(mask))
                val score = penalty(candidate, size)
                if (score < bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
            return QrCode(size, best)
        }

        private fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
            0 -> (y + x) % 2 == 0
            1 -> y % 2 == 0
            2 -> x % 3 == 0
            3 -> (y + x) % 3 == 0
            4 -> (y / 2 + x / 3) % 2 == 0
            5 -> (y * x) % 2 + (y * x) % 3 == 0
            6 -> ((y * x) % 2 + (y * x) % 3) % 2 == 0
            else -> ((y + x) % 2 + (y * x) % 3) % 2 == 0
        }

        private fun applyFormat(grid: BooleanArray, size: Int, bits: Int) {
            fun bit(i: Int) = ((bits ushr i) and 1) != 0
            // Top-left copy (MSB at 14 down to 0).
            for (i in 0..5) grid[8 * size + i] = bit(14 - i)
            grid[8 * size + 7] = bit(8)
            grid[8 * size + 8] = bit(7)
            grid[7 * size + 8] = bit(6)
            for (i in 0..5) grid[(5 - i) * size + 8] = bit(5 - i)
            // Split copy.
            for (i in 0..6) grid[(size - 1 - i) * size + 8] = bit(14 - i)
            for (i in 0..7) grid[8 * size + (size - 8 + i)] = bit(7 - i)
        }

        private fun penalty(grid: BooleanArray, size: Int): Int {
            var score = 0
            // Rule 1: 5+ consecutive modules of same color in rows and columns.
            for (y in 0 until size) {
                var run = 1
                for (x in 1 until size) {
                    if (grid[y * size + x] == grid[y * size + x - 1]) run++
                    else { if (run >= 5) score += 3 + (run - 5); run = 1 }
                }
                if (run >= 5) score += 3 + (run - 5)
            }
            for (x in 0 until size) {
                var run = 1
                for (y in 1 until size) {
                    if (grid[y * size + x] == grid[(y - 1) * size + x]) run++
                    else { if (run >= 5) score += 3 + (run - 5); run = 1 }
                }
                if (run >= 5) score += 3 + (run - 5)
            }
            // Rule 2: 2x2 blocks of same color.
            for (y in 0 until size - 1) {
                for (x in 0 until size - 1) {
                    val c = grid[y * size + x]
                    if (c == grid[y * size + x + 1] && c == grid[(y + 1) * size + x] && c == grid[(y + 1) * size + x + 1]) {
                        score += 3
                    }
                }
            }
            // Rule 3: finder-like patterns in rows and columns.
            fun checkRun(line: BooleanArray): Int {
                var s = 0
                for (i in 0..size - 11) {
                    val p1 = line[i] && !line[i + 1] && line[i + 2] && line[i + 3] && line[i + 4] && !line[i + 5] && line[i + 6] && !line[i + 7] && !line[i + 8] && !line[i + 9] && !line[i + 10]
                    val p2 = !line[i] && !line[i + 1] && !line[i + 2] && !line[i + 3] && line[i + 4] && !line[i + 5] && line[i + 6] && line[i + 7] && line[i + 8] && !line[i + 9] && line[i + 10]
                    if (p1 || p2) s += 40
                }
                return s
            }
            val buf = BooleanArray(size)
            for (y in 0 until size) {
                for (x in 0 until size) buf[x] = grid[y * size + x]
                score += checkRun(buf)
            }
            for (x in 0 until size) {
                for (y in 0 until size) buf[y] = grid[y * size + x]
                score += checkRun(buf)
            }
            // Rule 4: balance of dark modules.
            var dark = 0
            for (m in grid) if (m) dark++
            val k = kotlin.math.abs(dark * 20 - grid.size * 10) / grid.size
            score += k * 10
            return score
        }
    }
}
