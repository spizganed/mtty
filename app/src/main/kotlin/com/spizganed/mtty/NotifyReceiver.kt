package com.spizganed.mtty
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.app.NotificationManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The buttons of an alert: a typed reply, and an answer to the question that the agent asks. Mttyd gets the same messages as from the chat. */
class NotifyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // A question of mtty-api dialog: a button gives its word, a reply its text, a swipe away gives null.
        if (intent.action == Notify.ACTION_DIALOG) {
            val id = intent.getIntExtra(Notify.EXTRA_DIALOG, -1)
            val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_REPLY)?.toString()
            ApiCommand.answer(id, typed ?: intent.getStringExtra(Notify.EXTRA_PICK))
            context.getSystemService(NotificationManager::class.java).cancel(Notify.SCRIPT_TAG, id)
            return
        }
        // The pairing code of Wireless debugging (AdbSetup).
        if (intent.action == Notify.ACTION_ADB_CODE) {
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_REPLY)?.toString()?.let { (context.applicationContext as App).adb.onCode(it) }
            return
        }
        val session = intent.getStringExtra(Notify.EXTRA_SESSION) ?: return
        val app = context.applicationContext as App
        val mttyd = app.mttyd
        val text = if (intent.action == Notify.ACTION_REPLY)
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_REPLY)?.toString()?.trim().orEmpty() else ""
        val index = intent.getIntExtra(Notify.EXTRA_INDEX, 0)
        val requestId = intent.getStringExtra(Notify.EXTRA_REQUEST_ID)
        val action = intent.action
        if (action == Notify.ACTION_REPLY && text.isEmpty()) return
        // The process can be new (Android ended the old one): the link is down then. Open it, wait for it, then send.
        // goAsync keeps the receiver alive for the wait. If the link does not come up, the alert stays so the user can try again.
        val pending = goAsync()
        app.scope.launch {
            try {
                val sent = withTimeoutOrNull(8_000) {
                    if (!mttyd.connected.value) {
                        app.connectLink(mttyd)
                        mttyd.connected.first { it }
                    }
                    when (action) {
                        Notify.ACTION_REPLY -> mttyd.send("send", "session" to session, "text" to text)
                        Notify.ACTION_ANSWER -> if (requestId != null) {
                            mttyd.send("answer", "session" to session, "index" to index, "id" to requestId)
                        } else {
                            mttyd.send("answer", "session" to session, "index" to index)
                        }
                    }
                    delay(300) // The socket sends from its own thread: let the message go out.
                    true
                }
                if (sent == true) {
                    // The alert has done its job: the next alert of the session comes as a new one. A background alert has a tag.
                    val nm = context.getSystemService(NotificationManager::class.java)
                    nm.cancel(session.hashCode())
                    nm.cancel(Notify.BACKGROUND, session.hashCode())
                }
            } finally {
                pending.finish()
            }
        }
    }
}
