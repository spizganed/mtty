package com.spizganed.mtty.ui.kit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The icons of mtty's own: round lines of one weight, as the cat of the app icon and the lines of the menu button. */
object UiIcons {
    /** A helper: the cat of the app, small, with two eyes. */
    val Helper: ImageVector by lazy { lines("Helper", "M5 17V5l4 3h6l4-3v12a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2z", "M9.5 12.5v1.5M14.5 12.5v1.5") }
    /** The servers: two slabs with a light each. */
    val Servers: ImageVector by lazy { lines("Servers", "M6 4h12a2 2 0 0 1 2 2v2.5a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", "M6 13.5h12a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-2.5a2 2 0 0 1 2-2z", "M8 7.25h.01M8 16.75h.01M12 7.25h4M12 16.75h4") }
    /** The usage: a gauge with its needle. */
    val Usage: ImageVector by lazy { lines("Usage", "M6 18.5a9 9 0 1 1 12 0", "M12 13l3.5-4") }
    /** A terminal: the window of the cat, with no ears. */
    val Terminal: ImageVector by lazy { lines("Terminal", "M6 5h12a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z", "M8 9.5l2.5 2.5L8 14.5M13 14.5h3") }
    /** The PC of the user, with mtty in its browser. */
    val Laptop: ImageVector by lazy { lines("Laptop", "M7 5h10a2 2 0 0 1 2 2v8H5V7a2 2 0 0 1 2-2z", "M2.5 18.5h19") }
    /** The hidden screen that an agent tests an app on: a phone. */
    val Phone: ImageVector by lazy { lines("Phone", "M9 3h6a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M11 17.8h2") }
    /** Settings: a gear, the sign that everyone knows. */
    val Settings: ImageVector by lazy { lines("Settings", "M10.3 5.5L10.6 3.1L13.4 3.1L13.7 5.5L15.4 6.2L17.3 4.7L19.3 6.7L17.8 8.6L18.5 10.3L20.9 10.6L20.9 13.4L18.5 13.7L17.8 15.4L19.3 17.3L17.3 19.3L15.4 17.8L13.7 18.5L13.4 20.9L10.6 20.9L10.3 18.5L8.6 17.8L6.7 19.3L4.7 17.3L6.2 15.4L5.5 13.7L3.1 13.4L3.1 10.6L5.5 10.3L6.2 8.6L4.7 6.7L6.7 4.7L8.6 6.2z", "M9.3 12a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0-5.4 0z") }
    /** A new chat: a sheet and a pen, as in other chat apps. */
    val NewChat: ImageVector by lazy { lines("NewChat", "M11 5H7a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-4", "M10 14l.6-3.1 7.1-7.1a1.75 1.75 0 0 1 2.5 2.5L13.1 13.4z") }
    /** The microphone, open and off. */
    val Mic: ImageVector by lazy { lines("Mic", "M12 3.5a3 3 0 0 0-3 3V11a3 3 0 0 0 6 0V6.5a3 3 0 0 0-3-3z", "M5.5 11a6.5 6.5 0 0 0 13 0M12 17.5v3") }
    /** A microphone in headphones or a headset. */
    val Headset: ImageVector by lazy { lines("Headset", "M4 15v-3a8 8 0 0 1 16 0v3", "M4 14h3v6H5.5A1.5 1.5 0 0 1 4 18.5zM20 14h-3v6h1.5a1.5 1.5 0 0 0 1.5-1.5z") }
    /** Voice mode: the bars of the voice, in the line of the microphone beside it. */
    val Voice: ImageVector by lazy { lines("Voice", "M4 10.5v3M8 7.5v9M12 4v16M16 7.5v9M20 10.5v3") }
    val MicOff: ImageVector by lazy { lines("MicOff", "M15 10V6.5a3 3 0 0 0-5.7-1.3M9 9v2a3 3 0 0 0 4.6 2.5", "M5.5 11a6.5 6.5 0 0 0 10.6 5M18.5 11a6.5 6.5 0 0 1-.4 2.2M12 17.5v3", "M4 4l16 16") }
    /** The sound: loud, low and off. */
    val Volume: ImageVector by lazy { lines("Volume", "M4 9.5v5h3.5l4.5 4v-13l-4.5 4z", "M15.5 9.2a4 4 0 0 1 0 5.6M18 6.7a7.5 7.5 0 0 1 0 10.6") }
    val VolumeLow: ImageVector by lazy { lines("VolumeLow", "M4 9.5v5h3.5l4.5 4v-13l-4.5 4z", "M15.5 9.2a4 4 0 0 1 0 5.6") }
    val VolumeOff: ImageVector by lazy { lines("VolumeOff", "M4 9.5v5h3.5l4.5 4v-13l-4.5 4z", "M16 9.7l4.6 4.6M20.6 9.7L16 14.3") }
    /** Close, end, take away. */
    val Close: ImageVector by lazy { lines("Close", "M6 6l12 12M18 6L6 18") }
    /** Edit. */
    val Pen: ImageVector by lazy { lines("Pen", "M5 19l1-4.5L16 4.5l3.5 3.5L9.5 18z", "M13.5 7l3.5 3.5") }
    /** One chat. */
    val Chat: ImageVector by lazy { lines("Chat", "M6 5h12a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-6.5L7 19.5V16H6a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z") }
    /** The list of chats. */
    val Chats: ImageVector by lazy { lines("Chats", "M5.5 4h8a2 2 0 0 1 2 2v4.5a2 2 0 0 1-2 2H7.5L3.5 15.5V6a2 2 0 0 1 2-2z", "M19 9a2 2 0 0 1 1.5 2v9.5l-4-3.5H11a2 2 0 0 1-1.7-1") }
    /** The Linux desktop. */
    val Desktop: ImageVector by lazy { lines("Desktop", "M6 4.5h12a2 2 0 0 1 2 2V14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6.5a2 2 0 0 1 2-2z", "M12 16v3.5M8.5 19.5h7") }
    /** A time, a schedule. */
    val History: ImageVector by lazy { lines("History", "M4.9 8.2A8 8 0 1 1 4 12", "M4.5 4.2V8.4H8.7", "M12 7.8V12l2.8 1.8") }
    val Clock: ImageVector by lazy { lines("Clock", "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z", "M12 7.5V12l3 2") }
    /** The way to other devices. */
    val Tunnel: ImageVector by lazy { lines("Tunnel", "M4 19v-6a8 8 0 0 1 16 0v6z", "M9 19v-5a3 3 0 0 1 6 0v5") }
    /** Quit. */
    val Quit: ImageVector by lazy { lines("Quit", "M12 4v7.5", "M7.5 6.5a8 8 0 1 0 9 0") }
    /** Colours and look. */
    val Look: ImageVector by lazy { lines("Look", "M12 4a8 8 0 1 0 0 16c1.4 0 2-.9 2-1.9 0-1.5-1-1.6-1-2.7 0-.9.7-1.4 1.6-1.4H17a3 3 0 0 0 3-3C20 7 16.4 4 12 4z", "M8 11h.01M10.5 7.8h.01M14.5 7.8h.01") }
    /** A folder. */
    val Folder: ImageVector by lazy { lines("Folder", "M4 17.5v-11a2 2 0 0 1 2-2h3.5l2 2.5H18a2 2 0 0 1 2 2v8.5a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z") }
    /** A right, a key. */
    val Lock: ImageVector by lazy { lines("Lock", "M7 11h10a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-5a2 2 0 0 1 2-2z", "M8 11V8a4 4 0 0 1 8 0v3M12 15v1.5") }
    /** The Linux system. */
    val Layers: ImageVector by lazy { lines("Layers", "M12 4l8 4.5-8 4.5-8-4.5z", "M4 13.5l8 4.5 8-4.5") }
    /** Developer tools, a build. */
    val Tools: ImageVector by lazy { lines("Tools", "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.3-3.3a5.5 5.5 0 0 1-7.3 7.3l-6.2 6.2a2.1 2.1 0 0 1-3-3l6.2-6.2a5.5 5.5 0 0 1 7.3-7.3z") }
    /** Something is wrong. */
    val Warning: ImageVector by lazy { lines("Warning", "M12 4.5l8.5 14.5h-17z", "M12 10v4M12 16.7h.01") }
    /** About. */
    val Info: ImageVector by lazy { lines("Info", "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0z", "M12 11.5V16M12 8.2h.01") }

    /** Back in time: files as they were. */
    val Rewind: ImageVector by lazy { lines("Rewind", "M5 12a7.5 7.5 0 1 0 2.5-5.6", "M7 2.8V7h4.2", "M12.5 8.5V12l2.5 1.8") }
    /** A new way from here: a chat that starts at a message. */
    val Branch: ImageVector by lazy { lines("Branch", "M7 20V4", "M7 15c0-4 10-2.5 10-8", "M13.5 9L17 5.5 20.5 9") }

    /** The permission modes: a shield that asks, one that passes what is safe, and one that is off. The first also says "waits for you". */
    val Ask: ImageVector by lazy { lines("Ask", "M12 3.5l7 2.5v5.5c0 4.3-2.9 7.4-7 9-4.1-1.6-7-4.7-7-9V6z", "M9.9 9.8a2.1 2.1 0 1 1 3.1 1.9c-.7.4-1 .8-1 1.4M12 15.8h.01") }
    val Guard: ImageVector by lazy { lines("Guard", "M12 3.5l7 2.5v5.5c0 4.3-2.9 7.4-7 9-4.1-1.6-7-4.7-7-9V6z", "M9 11.8l2.2 2.2 3.8-4.2") }
    val Free: ImageVector by lazy { lines("Free", "M8.5 4.8L12 3.5l7 2.5v5.5c0 1.5-.3 2.8-.9 4M15.6 18.6a14 14 0 0 1-3.6 1.9c-4.1-1.6-7-4.7-7-9V6.6", "M4 4l16 16") }
    /** A plan: its points, line by line. */
    val Plan: ImageVector by lazy { lines("Plan", "M10 7h9.5M10 12h9.5M10 17h6", "M5 7h.01M5 12h.01M5 17h.01") }

    private fun lines(name: String, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
    }.build()
}
