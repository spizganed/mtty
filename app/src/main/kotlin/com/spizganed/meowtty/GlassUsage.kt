package com.spizganed.meowtty

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Ours: a limit at or above this percent shows in the error color. Color is not the only signal: the number shows too. */
private const val GLASS_USAGE_HIGH = 90f

/** The usage button of the Glass chat: a glass circle with a ring for the first limit (the order of the Classic rings). */
@Composable
fun GlassUsageButton(usage: Usage?, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val now by rememberNow(false)
    val first = usage?.let { UsageOrder.sort(usageBars(it, now), rememberUsageOrder()).firstOrNull() }
    val percent = first?.percent ?: 0f
    val color = if (percent >= GLASS_USAGE_HIGH) MaterialTheme.colorScheme.error else p.label
    Box(
        Modifier.size(GlassTokens.hit).glass(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Usage: ${first?.label ?: "none"} ${percent.toInt()} %" },
        contentAlignment = Alignment.Center,
    ) {
        // The number sits in the ring: a bare arc reads as a spinner.
        Text("${percent.toInt()}", style = GlassTokens.caption2, color = color, maxLines = 1)
        Canvas(Modifier.size(32.dp)) {
            val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2
            val box = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(p.separator, 0f, 360f, false, topLeft = Offset(inset, inset), size = box, style = stroke)
            drawArc(color, -90f, 360f * (percent / 100f).coerceIn(0f, 1f), false, topLeft = Offset(inset, inset), size = box, style = stroke)
        }
    }
}

/**
 * The usage of the chat as a screen: a large title, then one grouped list. Each limit is a row with its number, when it resets,
 * and a bar. The cost and the tokens follow when the harness reports them. Back is the system Back.
 */
@Composable
fun GlassUsage(usage: Usage?, chat: String) {
    val p = glassPaletteOf()
    val now by rememberNow(true)
    val bars = usage?.let { UsageOrder.sort(usageBars(it, now), rememberUsageOrder()) }.orEmpty()
    GlassPage("Usage", subtitle = listOfNotNull(chat, usage?.model).joinToString(" · ")) {
        if (bars.isEmpty()) GlassNote("This harness reports no usage yet.")
        GlassGroup {
            bars.forEach { b ->
                row {
                    val high = b.warm == null && b.key != "memory" && b.percent >= GLASS_USAGE_HIGH
                    val fill = if (high) MaterialTheme.colorScheme.error else p.label
                    Column(Modifier.fillMaxWidth().heightIn(min = GlassTokens.rowHeight).padding(horizontal = GlassTokens.margin, vertical = GlassTokens.gap)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(glassTitle(b.label), style = GlassTokens.body, color = p.label)
                                Text(b.detail, style = GlassTokens.footnote, color = p.secondary, maxLines = 2)
                            }
                            Text(b.value ?: "${b.percent.toInt()} %", style = GlassTokens.headline, color = fill)
                        }
                        Spacer(Modifier.height(8.dp))
                        GlassBar(b.percent / 100f, color = fill)
                    }
                }
            }
        }
        usage?.cost?.let { cost ->
            GlassGroup(header = "This chat") {
                row {
                    GlassRow(
                        "Cost", detail = usage.tokens?.let { "${tokens(it)} tokens" },
                        value = if (cost >= 0.01 || cost == 0.0) "$${"%.2f".format(cost)}" else "$${"%.4f".format(cost)}",
                    )
                }
            }
        }
    }
}
