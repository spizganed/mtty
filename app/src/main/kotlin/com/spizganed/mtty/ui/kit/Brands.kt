package com.spizganed.mtty.ui.kit
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.userland.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/**
 * Brand marks for the harness, model, key and provider rows (`assets/brands.json`). The paths come from Simple Icons 16.42.0 (CC0 1.0) and Lobe Icons (MIT), 24 x 24 viewport.
 * Each mark draws in the colour of its brand. The brands belong to their owners: check each brand's logo rules
 * before the public release. A brand with no mark here shows no icon.
 */
/** One mark of brands.json: the parsed path nodes, the Android path (null when it does not parse), the colour and the fill rule. */
internal class Brand(val nodes: List<PathNode>, val androidPath: android.graphics.Path?, val color: Long?, val evenOdd: Boolean)

/**
 * The marks, parsed once from `assets/brands.json` ("name": viewBox, path, color, evenOdd) on first use. Each mark draws in the
 * colour of its brand, on the black of the app: a white mark is a brand whose logo is black or white.
 */
internal object Brands {
    /** Set by [App.onCreate]. */
    lateinit var context: Context

    private val raw: JSONObject by lazy {
        JSONObject(context.assets.open("brands.json").bufferedReader().use { it.readText() })
    }

    private val parsed = java.util.concurrent.ConcurrentHashMap<String, Brand>()

    fun has(name: String): Boolean = raw.has(name)

    fun color(name: String): Long? {
        val o = raw.optJSONObject(name) ?: return null
        return if (o.has("color")) o.getLong("color") else null
    }

    operator fun get(name: String?): Brand? {
        if (name == null) return null
        parsed[name]?.let { return it }
        val o = raw.optJSONObject(name) ?: return null
        return parsed.getOrPut(name) {
            val parser = PathParser().parsePathString(o.getString("path"))
            val evenOdd = o.optBoolean("evenOdd")
            // Compose's parser reads the compact arc flags of these paths ("0 00-1.4"); the Android one does not.
            // A mark that fails to parse is left out of the bitmaps: an alert must never crash the app.
            val androidPath = runCatching { parser.toPath().asAndroidPath() }.getOrNull()?.also {
                it.fillType = if (evenOdd) android.graphics.Path.FillType.EVEN_ODD else android.graphics.Path.FillType.WINDING
            }
            Brand(parser.toNodes(), androidPath, if (o.has("color")) o.getLong("color") else null, evenOdd)
        }
    }
}

/** Loads the marks of the app. Call once from [App]. */
internal fun initBrands(context: Context) { Brands.context = context.applicationContext }

private val cache = java.util.concurrent.ConcurrentHashMap<String, ImageVector>()

private fun vector(brand: String): ImageVector? = Brands[brand]?.let { b ->
    cache.getOrPut(brand) {
        ImageVector.Builder("brand-$brand", 24.dp, 24.dp, 24f, 24f)
            .addPath(b.nodes, fill = SolidColor(Color.Black), pathFillType = if (b.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero)
            .build()
    }
}

/** True when [brand] has a mark to draw. */
fun hasBrandIcon(brand: String?) = brand != null && (Brands.has(brand) || brand == "shell")

/**
 * The mark of a brand in its own colour. "shell" is the terminal symbol. [tint] is not used.
 * No mark sits on a disc: every row and chip has a neutral ground, so the brand colour always reads.
 */
@Composable
fun BrandIcon(brand: String, tint: Color, size: Dp = 16.dp, useTint: Boolean = false) {
    // The shell and the white marks take the text colour, so they show on a light theme too.
    // [useTint]: the mark takes [tint], as the icons of the app do (links of the About screen).
    val own = Brands.color(brand)?.let { Color(it) }?.takeIf { it.luminance() < 0.8f }
    val color = if (useTint) tint else own ?: MaterialTheme.colorScheme.onSurface
    val mark: @Composable (Dp) -> Unit = { s ->
        when (brand) {
            "shell" -> Icon(UiIcons.Terminal, null, Modifier.size(s), tint = color)
            else -> vector(brand)?.let { Icon(it, null, Modifier.size(s), tint = color) }
        }
    }
    mark(size)
}

/** The brand of a harness chip. Claude Code (every account) has the mark of the agent, not of the Claude models. */
fun brandOfHarness(id: String): String? = if (id.startsWith("claude_")) "claudecode" else when (id) {
    "claude" -> "claudecode"
    "codex" -> "codex"
    "opencode" -> "opencode"
    "hermes" -> "hermes"
    "antigravity" -> "antigravity"
    "cursor" -> "cursor"
    "grok" -> "grok"
    "deepseek" -> "deepseek"
    "openrouter" -> "openrouter"
    "pi" -> "omp"
    "pimono" -> "pimono"
    "shell" -> "shell"
    else -> null
}

private val CLAUDE_MODEL = Regex("\\b(opus|sonnet|haiku|fable)\\b")
private val OPENAI_MODEL = Regex("\\bo[134]\\b")
private val HUNYUAN_MODEL = Regex("\\bhy[0-9]")

/** Provider classifier for a model id or name. Used only for OpenRouter curated filtering (not for rendering icons in the UI). */
fun brandOfModel(text: String): String? {
    val t = text.lowercase()
    return when {
        "claude" in t || "anthropic" in t || CLAUDE_MODEL.containsMatchIn(t) -> "claude"
        "gemini" in t || "gemma" in t || "google" in t -> "gemini"
        "deepseek" in t -> "deepseek"
        "qwen" in t -> "qwen"
        "kimi" in t || "moonshot" in t -> "kimi"
        "minimax" in t -> "minimax"
        "mistral" in t || "devstral" in t || "codestral" in t -> "mistral"
        "llama" in t || "meta-" in t || "meta/" in t -> "meta"
        "gpt" in t || "openai" in t || OPENAI_MODEL.containsMatchIn(t) -> "openai"
        "codex" in t -> "codex"
        "cohere" in t || "command-" in t || "north-" in t -> "cohere"
        "liquid" in t || "lfm" in t -> "liquid"
        "poolside" in t || "laguna" in t -> "poolside"
        "glm" in t || "zhipu" in t || "z-ai" in t -> "zhipu"
        "grok" in t || "x-ai" in t -> "xai"
        "granite" in t || "ibm" in t -> "ibm"
        "nemotron" in t || "nvidia" in t -> "nvidia"
        "hunyuan" in t || HUNYUAN_MODEL.containsMatchIn(t) -> "hunyuan"
        "mimo" in t -> "xiaomimimo"
        "stepfun" in t || "step-" in t -> "stepfun"
        "longcat" in t -> "longcat"
        "baidu" in t || "ernie" in t || "cobuddy" in t -> "baidu"
        else -> null
    }
}

/** The bubble icon of a harness: its mark in its own colour on a dark disc. */
fun brandBitmap(brand: String?, size: Int): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.color = 0xFF111111.toInt()
    canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
    val b = Brands[brand]
    paint.color = (b?.color ?: 0xFFE8E8E8).toInt()
    val path = b?.androidPath
    if (path != null) {
        canvas.save()
        canvas.translate(size * 0.22f, size * 0.22f)
        canvas.scale(size * 0.56f / 24f, size * 0.56f / 24f)
        canvas.drawPath(path, paint)
        canvas.restore()
    } else {
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.textSize = size * 0.5f
        canvas.drawText(if (brand == "shell") ">_" else "\u03c0", size / 2f, size / 2f + size * 0.17f, paint)
    }
    return bmp
}

/** The ring colours of a project bubble, one picked by the folder name, so each project keeps its colour. */
private val PROJECT_RINGS = longArrayOf(0xFFFF9F0A, 0xFF30D158, 0xFF0A84FF, 0xFFBF5AF2, 0xFFFF375F, 0xFF64D2FF, 0xFFFFD60A, 0xFFAC8E68)

/** The color of a project, by the name of its [folder]. */
internal fun projectColor(folder: String) = Color(PROJECT_RINGS[Math.floorMod(folder.hashCode(), PROJECT_RINGS.size)])

private val WORD_ENDS = Regex("[-_ .]+|(?<=[a-z])(?=[A-Z])")

/** Up to 2 letters for a folder: the first letter of its first 2 words ("QuickBuds" "QB", "mtty-sync" "ms"), or its first 2 letters ("mtty" "mt"). */
internal fun folderInitials(name: String): String {
    val words = name.split(WORD_ENDS).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2)
        else -> words.take(2).joinToString("") { it.take(1) }
    }
}

/** The face of a bubble from a project icon: [pic] fills the inner two thirds of an adaptive icon (Android masks the rest) on dark. */
fun iconBitmap(pic: android.graphics.Bitmap, size: Int): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    canvas.drawColor(0xFF111111.toInt())
    val inset = size / 6
    val src = minOf(pic.width, pic.height).let { s -> android.graphics.Rect((pic.width - s) / 2, (pic.height - s) / 2, (pic.width + s) / 2, (pic.height + s) / 2) }
    canvas.drawBitmap(pic, src, android.graphics.Rect(inset, inset, size - inset, size - inset), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    return bmp
}

/**
 * The face of a bubble: a dark circle with a ring in the colour of the folder (the user tells the projects apart by it) and the
 * mark of the agent in the middle. No text (the user asked). An agent with no mark shows the initials of the folder instead.
 * Everything stays in the inner part of an adaptive icon, which Android masks.
 */
fun projectBitmap(brand: String?, folder: String?, size: Int): android.graphics.Bitmap {
    if (folder.isNullOrBlank()) return brandBitmap(brand, size)
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    val c = size / 2f
    paint.color = 0xFF111111.toInt()
    canvas.drawCircle(c, c, c, paint)
    paint.color = projectColor(folder).toArgb()
    paint.style = android.graphics.Paint.Style.STROKE
    paint.strokeWidth = size * 0.035f
    canvas.drawCircle(c, c, size * 0.31f, paint)
    paint.style = android.graphics.Paint.Style.FILL
    val b = Brands[brand]
    val path = b?.androidPath
    if (path != null) {
        paint.color = (b.color ?: 0xFFE8E8E8).toInt()
        val mark = size * 0.28f
        canvas.save()
        canvas.translate(c - mark / 2, c - mark / 2)
        canvas.scale(mark / 24f, mark / 24f)
        canvas.drawPath(path, paint)
        canvas.restore()
    } else {
        paint.color = 0xFFFFFFFF.toInt()
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.textSize = size * 0.2f
        canvas.drawText(folderInitials(folder), c, c + size * 0.07f, paint)
    }
    return bmp
}

/**
 * The face [face] of a bubble with the status of its chat as a ring at the edge of what Android shows, the same colours as [ChatFace].
 * [open]: its window is unfolded. Then the ring is thick and solid, in the accent.
 */
internal fun statusFace(face: android.graphics.Bitmap, status: ChatStatus, open: Boolean = false): android.graphics.Bitmap {
    val color = if (open) UiTokens.dark.accented(AppTheme.accent).accent else when (status) {
        ChatStatus.NeedsYou -> UiTokens.dark.accent
        ChatStatus.Done -> UiTokens.dark.green
        ChatStatus.Failed -> Color(0xFFFF8A80)
        ChatStatus.Working -> UiTokens.dark.accent.copy(alpha = 0.5f) // half as loud as "needs you"
        ChatStatus.Limit -> UiTokens.dark.secondary
        ChatStatus.Idle -> return face
    }
    val out = face.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
    val size = out.width.toFloat()
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color.toArgb(); style = android.graphics.Paint.Style.STROKE; strokeWidth = size * if (open) 0.09f else 0.045f; strokeCap = android.graphics.Paint.Cap.ROUND
        // Work in progress is a dashed ring: a bubble icon cannot turn.
        if (status == ChatStatus.Working && !open) pathEffect = android.graphics.DashPathEffect(floatArrayOf(size * 0.05f, size * 0.09f), 0f)
    }
    android.graphics.Canvas(out).drawCircle(size / 2, size / 2, size * if (open) 0.3f else 0.325f, paint)
    return out
}

/** The brand key for the display name of a service ("Anthropic (API key)", "GitHub Copilot", "Google Gemini"), or null. */
internal fun brandOfName(name: String): String? {
    val n = name.lowercase()
    return listOf(
        "opencode" to "opencode", "openrouter" to "openrouter", "deepseek" to "deepseek", "anthropic" to "claude", "claude" to "claude",
        "openai" to "openai", "chatgpt" to "openai", "gemini" to "gemini", "google" to "gemini", "copilot" to "github", "github" to "github", "gitlab" to "gitlab",
        "ubuntu" to "ubuntu", "debian" to "debian", "fedora" to "fedora", "arch" to "arch", "kde" to "kde", "plasma" to "kde", "xfce" to "xfce",
        "mistral" to "mistral", "qwen" to "qwen", "kimi" to "kimi", "xai" to "xai", "grok" to "xai", "nvidia" to "nvidia", "cohere" to "cohere",
    ).firstOrNull { it.first in n }?.second?.takeIf { hasBrandIcon(it) }
}

/** The mark of the service [name] for the leading slot of a row (24 dp), or null when the app has no mark for it. */
internal fun brandMark(name: String): (@Composable () -> Unit)? = brandOfName(name)?.let { b -> { BrandIcon(b, uiPaletteOf().label, 24.dp) } }
