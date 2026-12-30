package com.spizganed.mtty

import android.content.Context
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.spizganed.mtty.ui.kit.AppTheme
import com.spizganed.mtty.ui.kit.LaunchPrefs
import com.spizganed.mtty.ui.kit.ThemeMode
import com.spizganed.mtty.ui.kit.UiTokens

/** The prefs that a widget shows: a change of one draws the widgets again (App.lookChanged). */
internal val WIDGET_PREFS = setOf("theme.accent", "theme.mode", "theme.softBlack", LaunchPrefs.VOICE_MODE)

/**
 * The look that the user picked, for the home screen widgets: a widget draws with no UI, so there is no theme to ask. A widget holds the colors
 * of a light and of a dark phone, and the launcher takes one. They differ only when the look follows the system.
 */
@RequiresApi(31)
internal class WidgetLook(context: Context) {
    private val failedDark = Color(context.getColor(R.color.widget_failed))
    private val failedLight = Color(context.getColor(R.color.widget_failed_light))
    private val day: UiTokens.Palette
    private val night: UiTokens.Palette

    init {
        AppTheme.load(context.applicationContext, "mtty")
        val oled = if (AppTheme.softBlack) UiTokens.soft else UiTokens.dark
        val mode = AppTheme.mode
        fun of(dark: Boolean) = when (mode) {
            ThemeMode.Oled -> oled
            ThemeMode.Dark -> UiTokens.grey
            ThemeMode.Light -> UiTokens.light
            ThemeMode.System -> if (dark) oled else UiTokens.light
        }.accented(AppTheme.accent)
        day = of(false)
        night = of(true)
    }

    fun failed(p: UiTokens.Palette) = if (p.isDark) failedDark else failedLight

    /** A dot that says "off": the quiet color, more quiet. */
    fun off(p: UiTokens.Palette) = p.secondary.copy(alpha = OFF).compositeOver(ground(p))

    /** The ground of a widget: that of the app, and in light mode the white of a card. */
    fun ground(p: UiTokens.Palette) = if (p.isDark) p.content else p.group

    /** The line of a button in the color [c], quieter than its icon. */
    fun line(p: UiTokens.Palette, c: Color) = c.copy(alpha = UiTokens.BUTTON_LINE).compositeOver(ground(p))

    /** The color of a text. */
    fun ink(v: RemoteViews, id: Int, color: (UiTokens.Palette) -> Color) = v.setColorInt(id, "setTextColor", color(day).toArgb(), color(night).toArgb())

    /** The color of an icon, a fill or a line (an ImageView). */
    fun tint(v: RemoteViews, id: Int, color: (UiTokens.Palette) -> Color) = v.setColorInt(id, "setColorFilter", color(day).toArgb(), color(night).toArgb())

    /** The ground and the line of a widget (widget_box.xml). */
    fun box(v: RemoteViews) {
        tint(v, R.id.widget_fill, ::ground)
        tint(v, R.id.widget_line) { it.edge }
    }

    companion object {
        private const val OFF = 0.4f
    }
}
