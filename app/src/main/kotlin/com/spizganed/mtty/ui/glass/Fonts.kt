package com.spizganed.mtty.ui.glass
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.sync.*
import com.spizganed.mtty.platform.*

import android.content.Context
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The fonts of the terminal. All are free fonts (SIL Open Font License, or the Ubuntu Font Licence for Ubuntu Sans
 * Mono) from the Google Fonts repository, at one fixed commit. A font downloads when the user picks it, so the APK
 * stays small. [regular] is a variable font ("[wght]" in the name) when [bold] is null: the app makes the bold from
 * the same file. The terminal draws italic by a slant of the regular face.
 */
enum class TermFont(val label: String, val dir: String, val regular: String, val bold: String? = null, val asset: String? = null) {
    // The default ships in the APK (assets/fonts, with its license), so the terminal has it with no download.
    CascadiaMono("Cascadia Mono", "ofl/cascadiamono", "CascadiaMono[wght].ttf", asset = "fonts/CascadiaMono.ttf"),
    System("System monospace", "", ""),
    JetBrainsMono("JetBrains Mono", "ofl/jetbrainsmono", "JetBrainsMono[wght].ttf"),
    FiraMono("Fira Mono", "ofl/firamono", "FiraMono-Regular.ttf", "FiraMono-Bold.ttf"),
    RobotoMono("Roboto Mono", "ofl/robotomono", "RobotoMono[wght].ttf"),
    SourceCodePro("Source Code Pro", "ofl/sourcecodepro", "SourceCodePro[wght].ttf"),
    IbmPlexMono("IBM Plex Mono", "ofl/ibmplexmono", "IBMPlexMono-Regular.ttf", "IBMPlexMono-Bold.ttf"),
    GeistMono("Geist Mono", "ofl/geistmono", "GeistMono[wght].ttf"),
    UbuntuSansMono("Ubuntu Sans Mono", "ufl/ubuntusansmono", "UbuntuSansMono[wght].ttf"),
    Inconsolata("Inconsolata", "ofl/inconsolata", "Inconsolata[wdth,wght].ttf"),
    RedHatMono("Red Hat Mono", "ofl/redhatmono", "RedHatMono[wght].ttf");

    val files get() = listOfNotNull(regular.ifEmpty { null }, bold)
}

/** The regular and the bold face of a terminal font. */
data class FontFaces(val regular: Typeface, val bold: Typeface)

object Fonts {
    /** The commit of github.com/google/fonts that the downloads come from. A fixed commit gives the same files each time. */
    private const val COMMIT = "2fe1e8c6b137fb13041a7cfca6fdcd8a910ea4dc"

    /** The font that the terminal uses. */
    var picked by mutableStateOf(Defaults.termFont)
        private set

    /** The fonts that download now. */
    val loading = mutableStateMapOf<TermFont, Boolean>()

    private fun dir(context: Context) = File(context.filesDir, "fonts")
    private fun file(context: Context, f: TermFont, name: String) = File(dir(context), "${f.name}-$name")

    fun load(context: Context) {
        val p = context.getSharedPreferences("mtty", Context.MODE_PRIVATE)
        picked = TermFont.entries.firstOrNull { it.name == p.getString(PREF, null) } ?: Defaults.termFont
    }

    fun pick(context: Context, f: TermFont) {
        picked = f
        context.getSharedPreferences("mtty", Context.MODE_PRIVATE).edit().putString(PREF, f.name).apply()
    }

    fun has(context: Context, f: TermFont) = f == TermFont.System || f.asset != null || f.files.all { file(context, f, it).length() > 0 }

    /** Downloads the files of [f]. Call it off the main thread. A part file becomes the font file only when it is complete. */
    fun download(context: Context, f: TermFont) {
        dir(context).mkdirs()
        for (name in f.files) {
            val target = file(context, f, name)
            if (target.length() > 0) continue
            val part = File(target.path + ".part")
            val c = URL("https://raw.githubusercontent.com/google/fonts/$COMMIT/${f.dir}/${name.replace("[", "%5B").replace("]", "%5D")}")
                .openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            try {
                if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
                if (!part.renameTo(target)) error("Cannot save $name")
            } finally {
                c.disconnect()
                part.delete()
            }
        }
    }

    /** The faces of [f], or null when its files are not here or do not load. */
    fun faces(context: Context, f: TermFont): FontFaces? {
        if (f == TermFont.System) return FontFaces(Typeface.MONOSPACE, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD))
        if (!has(context, f)) return null
        f.asset?.let { path ->
            return Logs.tryLog("Fonts", "load of ${f.name}") { FontFaces(assetWeight(context, path, 400), assetWeight(context, path, 700)) }
        }
        return Logs.tryLog("Fonts", "load of ${f.name}") {
            val regular = file(context, f, f.regular)
            if (f.bold != null) FontFaces(Typeface.createFromFile(regular), Typeface.createFromFile(file(context, f, f.bold)))
            else FontFaces(weight(regular, 400), weight(regular, 700))
        }
    }

    private fun assetWeight(context: Context, path: String, w: Int): Typeface =
        Typeface.Builder(context.assets, path).setFontVariationSettings("'wght' $w").setWeight(w).build()

    private fun weight(file: File, w: Int): Typeface =
        Typeface.Builder(file).setFontVariationSettings("'wght' $w").setWeight(w).build()

    private const val PREF = "term.font"
}
