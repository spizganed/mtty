package com.termux.terminal

/**
 * A terminal session whose process runs in agentd. Terminal bytes come in through [feed].
 * Keys and size changes go out through the [Sink]. All calls happen on the main thread.
 */
class TerminalSession(
    private val transcriptRows: Int?,
    private val client: TerminalSessionClient,
    private val sink: Sink,
) : TerminalOutput() {

    interface Sink {
        fun keys(data: ByteArray)
        fun resize(columns: Int, rows: Int)
    }

    /** Null until the view reports its first size. */
    var emulator: TerminalEmulator? = null
        private set

    /** Holds one code point as UTF-8, with an optional escape before it. */
    private val utf8 = ByteArray(5)

    /** Starts the emulator on the first call, then resizes it. Both tell agentd the new size. */
    fun updateSize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        val e = emulator
        if (e == null) {
            emulator = TerminalEmulator(this, columns, rows, cellWidthPixels, cellHeightPixels, transcriptRows, client)
        } else {
            e.resize(columns, rows, cellWidthPixels, cellHeightPixels)
        }
        sink.resize(columns, rows)
    }

    /** Parses bytes from agentd and redraws. */
    fun feed(data: ByteArray) {
        val e = emulator ?: return
        val t0 = if (TermPerf.enabled) System.nanoTime() else 0
        e.append(data, data.size)
        client.onTextChanged(this)
        if (TermPerf.enabled) TermPerf.parse(System.nanoTime() - t0, data.size)
    }

    override fun write(data: ByteArray, offset: Int, count: Int) = sink.keys(data.copyOfRange(offset, offset + count))

    /** Writes the code point as UTF-8. */
    fun writeCodePoint(prependEscape: Boolean, codePoint: Int) {
        // 1114111 is the highest code point. 0xD800 to 0xDFFF is the surrogate range.
        require(codePoint <= 1114111 && (codePoint < 0xD800 || codePoint > 0xDFFF)) { "Invalid code point: $codePoint" }
        var n = 0
        if (prependEscape) utf8[n++] = 27
        when {
            codePoint <= 0x7F -> utf8[n++] = codePoint.toByte()
            codePoint <= 0x7FF -> {
                utf8[n++] = (0xC0 or (codePoint shr 6)).toByte()
                utf8[n++] = (0x80 or (codePoint and 0x3F)).toByte()
            }
            codePoint <= 0xFFFF -> {
                utf8[n++] = (0xE0 or (codePoint shr 12)).toByte()
                utf8[n++] = (0x80 or ((codePoint shr 6) and 0x3F)).toByte()
                utf8[n++] = (0x80 or (codePoint and 0x3F)).toByte()
            }
            else -> {
                utf8[n++] = (0xF0 or (codePoint shr 18)).toByte()
                utf8[n++] = (0x80 or ((codePoint shr 12) and 0x3F)).toByte()
                utf8[n++] = (0x80 or ((codePoint shr 6) and 0x3F)).toByte()
                utf8[n++] = (0x80 or (codePoint and 0x3F)).toByte()
            }
        }
        write(utf8, 0, n)
    }

    override fun titleChanged(oldTitle: String?, newTitle: String?) = client.onTitleChanged(this)
    override fun onCopyTextToClipboard(text: String) = client.onCopyTextToClipboard(this, text)
    override fun onPasteTextFromClipboard() = client.onPasteTextFromClipboard(this)
    override fun onBell() = client.onBell(this)
    override fun onColorsChanged() = client.onColorsChanged(this)
}
