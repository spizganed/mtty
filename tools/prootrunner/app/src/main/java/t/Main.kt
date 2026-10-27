package t

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Starts the Run service and closes. */
class Main : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        startForegroundService(Intent(this, Run::class.java))
        finish()
    }
}
