package com.spizganed.mtty

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.spizganed.mtty.platform.Logs
import kotlinx.coroutines.flow.MutableStateFlow

/** What another app shared: [text] and [files] wait here until the home screen takes them into its message box. */
class Shared(val text: String, val files: List<Uri>) {
    companion object { val waiting = MutableStateFlow<Shared?>(null) }
}

/** The target of "Share" in other apps. It hands the content to the task of the app, so no second copy of mtty opens in the other app. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val to = Intent(this, MainActivity::class.java).setAction(intent.action).putExtras(intent.extras ?: Bundle.EMPTY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // The right to read the files ends with this activity, so it goes along. A sender that gave none makes Android refuse: the text still goes.
        val from = intent.clipData
        @Suppress("DEPRECATION")
        val count = (intent.extras?.get(Intent.EXTRA_STREAM) as? List<*>)?.size ?: 0
        if (count > SHARE_FILES) say("mtty takes the first $SHARE_FILES files.")
        runCatching { startActivity(Intent(to).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = from }) }.onFailure {
            Logs.w("Share", "files without the right to read them", it)
            say("The app did not let mtty read the files.")
            startActivity(Intent(to).apply { removeExtra(Intent.EXTRA_STREAM) })
        }
        finish()
    }

    private fun say(text: String) = android.widget.Toast.makeText(applicationContext, text, android.widget.Toast.LENGTH_LONG).show()
}

/** The shared content of [intent], or null. Only content links of other apps: a link to our own files must not leave them through an agent. */
internal fun sharedFrom(intent: Intent, ownPackage: String): Shared? {
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    @Suppress("DEPRECATION")
    val uris = if (intent.action == Intent.ACTION_SEND) listOfNotNull(if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM))
        else (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
    // Android takes the user part off an authority ("0@com.x"): so does the check.
    val files = uris.filter { it.scheme == "content" && it.authority?.substringAfterLast('@')?.startsWith(ownPackage) == false }.take(SHARE_FILES)
    val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()).distinct().joinToString("\n").take(SHARE_TEXT)
    return if (text.isBlank() && files.isEmpty()) null else Shared(text, files)
}

private const val SHARE_FILES = 20
private const val SHARE_TEXT = 100_000
