package com.spektra.latent.ui.newsroom

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.LocalReducedMotion
import kotlinx.coroutines.delay
import kotlin.math.round

// Five-bit rows, drawn on an integer pixel grid rather than rasterizing a typeface.
private val letters = listOf(
    intArrayOf(17, 25, 25, 21, 19, 19, 17),
    intArrayOf(31, 16, 16, 30, 16, 16, 31),
    intArrayOf(17, 17, 17, 21, 21, 21, 10),
    intArrayOf(15, 16, 16, 14, 1, 1, 30),
)
private val confetti = listOf(Color(0xFFFF526C), Color(0xFF2BDAD2), Color(0xFFFFBE22), Color(0xFFAC80FF))
private val shake = intArrayOf(0, -1, 1, -1, 1, 0, -1, 1, 0)

/** One burst when the drawer opens. No frame clock running behind the closed sidebar. */
@Composable
internal fun NewsButton(open: Boolean, onClick: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val burst = remember { Animatable(1f) }
    LaunchedEffect(open, reduced) {
        burst.snapTo(1f)
        if (open && !reduced) {
            delay(480)
            burst.snapTo(0f)
            burst.animateTo(1f, tween(1250, easing = LinearEasing))
        }
    }
    val light = Ink.light
    Canvas(Modifier.size(90.dp, 52.dp).clickable(enabled = open, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "NEWS" }) {
        val t = burst.value
        val px = round(size.width / 35).coerceAtLeast(1f)
        val dx = shake.getOrElse((t * 24).toInt()) { 0 } * px
        val dy = if (t in 0.075f..0.21f) -px else 0f
        if (t < 1f) repeat(24) { i ->
            val p = ((t - (i % 4) * .031f) * 1.15f).coerceIn(0f, 1f)
            val side = if (i % 2 == 0) 1 else -1
            val x = center.x + side * (6f + (i * 5 % 11 + 2) * p) * px
            val y = center.y + (2f - (12 + i * 7 % 24) * p + 39f * p * p) * px
            val pos = Offset(round(x), round(y))
            rotate(side * (i * 37 + 360 * p), pos) {
                drawRect(confetti[(i + i / 4) % confetti.size].copy(alpha = ((1f - p) * 4).coerceAtMost(1f)),
                    pos, Size(px, px * (1 + i % 3)))
            }
        }
        translate(round(center.x - 11.5f * px) + dx, round(center.y - 4f * px) + dy) {
            val front = if (light) Color(0xFF251750) else Color(0xFFFFD942)
            val shadow = if (light) Color(0xFFFF9252) else Color(0xFFC52D59)
            for (pass in 1 downTo 0) letters.forEachIndexed { index, letter ->
                letter.forEachIndexed { y, row ->
                    for (x in 0..4) if (row and (16 shr x) != 0) {
                        drawRect(if (pass == 0) front else shadow,
                            Offset((index * 6 + x) * px, (y + pass) * px), Size(px, px))
                    }
                }
            }
            // Two glints keep the button distinctive with reduced motion enabled.
            for (i in 0..1) {
                val x = if (i == 0) -3f else 25f
                val y = if (i == 0) 6f else 0f
                val color = if (i == 0) confetti[0] else confetti[1]
                drawRect(color, Offset((x - 1) * px, y * px), Size(3 * px, px))
                drawRect(color, Offset(x * px, (y - 1) * px), Size(px, 3 * px))
            }
        }
    }
}
