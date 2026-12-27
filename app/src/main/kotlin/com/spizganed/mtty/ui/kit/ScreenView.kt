package com.spizganed.mtty.ui.kit

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.spizganed.mtty.daemon.HiddenScreen
import com.spizganed.mtty.daemon.Mttyd
import com.spizganed.mtty.platform.ScreenSurfaces

/**
 * A peek at the hidden screen that the agent of this chat tests an app on (agentADB): a phone in the [SideDock], under the subagents.
 * A tap shows the screen live and full size; closed, nothing of it runs. It is only to watch: no touch reaches that screen.
 */
@Composable
internal fun ScreenButton(mttyd: Mttyd, session: String) {
    val screens by mttyd.screens.collectAsState()
    val screen = screens[session]
    var open by remember(session, screen?.id) { mutableStateOf(false) }
    // The words stay while the button leaves.
    var shown by remember { mutableStateOf("") }
    if (screen != null) shown = appName(screen.app)
    AnimatedVisibility(screen != null, enter = UiMotion.dockIn(), exit = UiMotion.dockOut()) {
        DockButton("Test screen: $shown", ChatStatus.Working, { open = true }) { Icon(UiIcons.Phone, null, Modifier.size(UiTokens.toolIcon), tint = uiPaletteOf().secondary) }
    }
    if (open && screen != null) LiveViewer("Live: ${appName(screen.app)}", screen.width / screen.height.toFloat(), { LiveScreen(mttyd, session, screen, Modifier.fillMaxSize()) }) { open = false }
}

/** The display draws right into this view, through the surface that [ScreenSurfaces] gives it. With no view, it draws nowhere. */
@Composable
private fun LiveScreen(mttyd: Mttyd, session: String, screen: HiddenScreen, modifier: Modifier) = key(screen.id) {
    AndroidView({ context ->
        TextureView(context).apply {
            isOpaque = false // nothing shows until the first frame
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                private var token: String? = null
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    texture.setDefaultBufferSize(screen.width, screen.height)
                    token = ScreenSurfaces.offer(Surface(texture))
                    mttyd.send("screen-view", "session" to session, "provider" to context.packageName + ".screen", "token" to token)
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { texture.setDefaultBufferSize(screen.width, screen.height) }
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    token?.let { mttyd.send("screen-view", "session" to session, "token" to "", "was" to it); ScreenSurfaces.drop(it) }
                    return true
                }
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
            }
        }
    }, modifier)
}

/** "com.example.shop" is example.shop. */
private fun appName(id: String) = id.split('.').takeLast(2).joinToString(".").ifBlank { "an app" }
