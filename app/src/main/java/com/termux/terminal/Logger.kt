package com.termux.terminal

import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter

/** Sends a log line to the client, or to logcat when there is no client. */
object Logger {
    @JvmStatic fun logError(client: TerminalSessionClient?, tag: String, message: String) {
        if (client != null) client.logError(tag, message) else Log.e(tag, message)
    }

    @JvmStatic fun logWarn(client: TerminalSessionClient?, tag: String, message: String) {
        if (client != null) client.logWarn(tag, message) else Log.w(tag, message)
    }

    @JvmStatic fun logStackTraceWithMessage(client: TerminalSessionClient?, tag: String, message: String, throwable: Throwable) =
        logError(client, tag, "$message:\n${stackTrace(throwable)}")

    private fun stackTrace(throwable: Throwable): String {
        val s = StringWriter()
        PrintWriter(s).use { throwable.printStackTrace(it) }
        return s.toString()
    }
}
