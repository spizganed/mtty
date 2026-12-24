package com.spizganed.mtty.ui.kit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The icons of mtty's own: round lines of one weight, as the cat of the app icon and the lines of the menu button. */
internal object UiIcons {
    /** A helper: the cat of the app, small, with two eyes. */
    val Helper: ImageVector by lazy { lines("Helper", "M5 17V5l4 3h6l4-3v12a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2z", "M9.5 12.5v1.5M14.5 12.5v1.5") }
    /** The servers: two slabs with a light each. */
    val Servers: ImageVector by lazy {
        lines("Servers", "M6 4h12a2 2 0 0 1 2 2v2.5a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M6 13.5h12a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-2.5a2 2 0 0 1 2-2z", "M8 7.25h.01M8 16.75h.01M12 7.25h4M12 16.75h4")
    }
    /** The usage: a gauge with its needle. */
    val Usage: ImageVector by lazy { lines("Usage", "M6 18.5a9 9 0 1 1 12 0", "M12 13l3.5-4") }

    private fun lines(name: String, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
    }.build()
}
