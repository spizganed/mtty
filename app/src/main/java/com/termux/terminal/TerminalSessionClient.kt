package com.termux.terminal

/** The callbacks from a [TerminalSession] to the app, and the log calls of the emulator. */
interface TerminalSessionClient {
    fun onTextChanged(changedSession: TerminalSession)
    fun onTitleChanged(changedSession: TerminalSession)
    fun onSessionFinished(finishedSession: TerminalSession)
    fun onCopyTextToClipboard(session: TerminalSession, text: String)
    fun onPasteTextFromClipboard(session: TerminalSession?)
    fun onBell(session: TerminalSession)
    fun onColorsChanged(session: TerminalSession)
    fun onTerminalCursorStateChange(state: Boolean)
    fun getTerminalCursorStyle(): Int?

    fun logError(tag: String, message: String)
    fun logWarn(tag: String, message: String)
    fun logInfo(tag: String, message: String)
    fun logDebug(tag: String, message: String)
    fun logVerbose(tag: String, message: String)
    fun logStackTraceWithMessage(tag: String, message: String, e: Exception)
    fun logStackTrace(tag: String, e: Exception)
}
