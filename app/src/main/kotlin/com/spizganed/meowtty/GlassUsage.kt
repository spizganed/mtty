package com.spizganed.meowtty

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Ours: a limit at or above this percent shows in the error color. Color is not the only signal: the slice is near full too. */
private const val GLASS_USAGE_HIGH = 90f

/**
 * The usage button of the Glass chat: a glass circle with a dot for the first limit (the order of the Classic rings).
 * The circle fills like a clock: a slice from 12 o'clock, clockwise, inside a thin edge ring. 50 % fills half the circle.
 * Was: an arc with the number in it. Is: a filled slice with no number; the Usage screen has the numbers.
 */
@Composable
fun GlassUsageButton(usage: Usage?, onClick: () -> Unit) {
    val p = glassPaletteOf()
    val now by rememberNow(false)
    val first = usage?.let { UsageOrder.sort(usageBars(it, now), rememberUsageOrder()).firstOrNull() }
    val percent = first?.percent ?: 0f
    val color = if (percent >= GLASS_USAGE_HIGH) MaterialTheme.colorScheme.error else p.label
    val fill by androidx.compose.animation.core.animateFloatAsState((percent / 100f).coerceIn(0f, 1f), GlassMotion.settle(), label = "usageFill")
    Box(
        Modifier.size(GlassTokens.hit).glass(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Usage: ${first?.label ?: "none"} ${percent.toInt()} %" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(28.dp)) {
            val edge = 1.5.dp.toPx()
            val outer = size.minDimension / 2
            drawCircle(p.separator, outer - edge / 2, style = Stroke(edge))
            val r = outer - edge * 2
            val corner = androidx.compose.ui.geometry.Offset(center.x - r, center.y - r)
            if (fill > 0f) drawArc(color, -90f, 360f * fill, useCenter = true, topLeft = corner, size = androidx.compose.ui.geometry.Size(r * 2, r * 2))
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
