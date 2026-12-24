package com.spizganed.mtty

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.ui.kit.SHELL

/**
 * The tap on a notification of a chat ([Notify.open]). It shows nothing. With chat bubbles on, the bubble of that chat opens; with
 * bubbles off, with the app on screen, or when Android refuses the bubble, the app opens on that chat.
 */
class OpenChat : Activity() {
    private var done = false

    override fun onResume() {
        super.onResume()
        if (done) return
        done = true
        val name = intent.getStringExtra(Notify.EXTRA_SESSION)
        val link = (application as App).mttyd
        val s = link.sessions.value.firstOrNull { it.name == name }
        if (Build.VERSION.SDK_INT < 30 || s == null || s.window == SHELL || link.visible || !Notify.bubblesOn(this)) return inApp(name)
        val posted = runCatching { Notify.openBubble(this, s) }.onFailure { Logs.e("Notify", "bubble failed", it) }.isSuccess
        if (!posted) return inApp(name)
        // Android decides about the bubble after the post, and only expands it while this activity is in front.
        Handler(Looper.getMainLooper()).postDelayed({ if (Notify.isBubble(this, s.name)) finish() else inApp(name) }, DECIDE_MS)
    }

    private fun inApp(session: String?) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(Notify.EXTRA_SESSION, session).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    /** Ours: the time that Android gets to take the bubble. */
    private companion object { const val DECIDE_MS = 400L }
}
