package com.termux.terminal

/** Receives the events that the [TerminalEmulator] sends while it parses input. */
abstract class TerminalOutput {

    /** Writes a string as UTF-8 to the terminal client. */
    fun write(data: String?) {
        if (data == null) return
        val bytes = data.toByteArray(Charsets.UTF_8)
        write(bytes, 0, bytes.size)
    }

    /** Writes bytes to the terminal client. */
    abstract fun write(data: ByteArray, offset: Int, count: Int)

    /** The terminal title changed. */
    abstract fun titleChanged(oldTitle: String?, newTitle: String?)

    /** The program asks to put the text on the clipboard. */
    abstract fun onCopyTextToClipboard(text: String)

    /** The program asks for the clipboard text. */
    abstract fun onPasteTextFromClipboard()

    /** The program sent a bell (BEL, 0x07). */
    abstract fun onBell()

    abstract fun onColorsChanged()
}
