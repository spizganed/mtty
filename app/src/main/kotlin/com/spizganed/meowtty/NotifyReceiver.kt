package com.spizganed.meowtty

import android.app.NotificationManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The buttons of an alert: a typed reply, and an answer to the question that the agent asks. Meowttyd gets the same messages as from the chat. */
class NotifyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // A question of meowtty-api dialog: a button gives its word, a reply its text, a swipe away gives null.
        if (intent.action == Notify.ACTION_DIALOG) {
            val id = intent.getIntExtra(Notify.EXTRA_DIALOG, -1)
            val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_REPLY)?.toString()
            ApiCommand.answer(id, typed ?: intent.getStringExtra(Notify.EXTRA_PICK))
            context.getSystemService(NotificationManager::class.java).cancel(id)
            return
        }
        val session = intent.getStringExtra(Notify.EXTRA_SESSION) ?: return
        val meowttyd = (context.applicationContext as App).meowttyd
        when (intent.action) {
            Notify.ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_REPLY)?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) meowttyd.send("send", "session" to session, "text" to text)
            }
            Notify.ACTION_ANSWER -> meowttyd.send("answer", "session" to session, "index" to intent.getIntExtra(Notify.EXTRA_INDEX, 0))
        }
        // The alert has done its job: the next alert of the session comes as a new one.
        context.getSystemService(NotificationManager::class.java).cancel(session.hashCode())
    }
}
