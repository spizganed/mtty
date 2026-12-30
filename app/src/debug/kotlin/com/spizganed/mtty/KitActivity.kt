package com.spizganed.mtty

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.spizganed.mtty.ui.kit.KitGallery
import com.spizganed.mtty.ui.kit.MeowTheme

/** mtty dev only: the gallery of the kit, from Settings, About. */
class KitActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContent { MeowTheme { KitGallery(::finish) } }
    }
}
