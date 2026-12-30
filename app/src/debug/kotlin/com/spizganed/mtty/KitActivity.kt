package com.spizganed.mtty

import android.appwidget.AppWidgetHostView
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.spizganed.mtty.platform.VoiceHear
import com.spizganed.mtty.platform.VoiceState
import com.spizganed.mtty.ui.kit.KitGallery
import com.spizganed.mtty.ui.kit.MeowTheme
import com.spizganed.mtty.ui.kit.UiGroup
import com.spizganed.mtty.ui.kit.UiSegmented
import com.spizganed.mtty.ui.kit.UiTokens
import com.spizganed.mtty.ui.kit.VoiceWave
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** mtty dev only: the gallery of the kit, from Settings, About, with the parts of mtty itself. */
class KitActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val app = application as App
        setContent {
            MeowTheme {
                KitGallery(::finish) {
                    VoiceLine()
                    if (Build.VERSION.SDK_INT >= 31) UiGroup(header = "Widgets") {
                        row {
                            Column(Modifier.padding(UiTokens.gap), verticalArrangement = Arrangement.spacedBy(UiTokens.gap)) {
                                listOf(320 to 340, 320 to 180, 170 to 170, 320 to 64).forEach { (w, h) -> Widget(w, h) { ServicesWidget.sized(app) } }
                                Widget(320, 170) { ScriptsWidget.grid(app) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A widget as a launcher shows it, at this size in dp. */
@Composable
private fun Widget(w: Int, h: Int, views: () -> RemoteViews) = AndroidView({ AppWidgetHostView(it).apply { setPadding(0, 0, 0, 0); updateAppWidget(views()) } }, Modifier.size(w.dp, h.dp))

/** The line of voice mode with made-up speech: a tone that wanders from the lows to the highs. */
@Composable
private fun VoiceLine() {
    val states = remember { listOf("You" to VoiceState.HEARING, "Voice" to VoiceState.SPEAKING, "Thinking" to VoiceState.THINKING, "Loading" to VoiceState.LOADING) }
    var pick by remember { mutableStateOf("You") }
    val hear = remember {
        VoiceHear { now, out ->
            val t = now % 100_000 / 1000f
            val loud = abs(sin(t * 7f)) * (0.6f + 0.4f * sin(t * 2.3f))
            for (b in out.user.indices) {
                fun near(at: Float) = ((b - at) / 2.6f).let { exp(-it * it) }
                val x = loud * maxOf(near(4f + 3f * sin(t * 3.1f)), 0.9f * near(11f + 6f * sin(t * 4.3f)))
                out.user[b] = if (pick == "You") x else 0f
                out.voice[b] = if (pick == "Voice") x else 0f
            }
        }
    }
    UiGroup(header = "Voice line") {
        row { VoiceWave(states.first { it.first == pick }.second, micOff = false, quiet = false, hear = hear) }
        row { Column(Modifier.padding(UiTokens.margin)) { UiSegmented(states.map { it.first }, pick) { pick = it } } }
    }
}
