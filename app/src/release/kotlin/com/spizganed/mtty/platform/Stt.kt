package com.spizganed.mtty.platform

import android.content.Context

/** The recognizer of this build and its files. The debug build has its own copy of this object, with Parakeet. */
internal object Stt {
    const val NAME = "Moonshine"
    const val FOLDER = "moonshine-streaming-small-en"
    val parts = moonshineParts

    /** Loads the model when it is not loaded: call it off the main thread. */
    fun open(context: Context, heard: Heard): Recognizer = Moonshine(context, heard)
    fun releaseIfIdle() = Moonshine.model.drop()
}
