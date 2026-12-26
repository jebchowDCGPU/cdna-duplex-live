package com.example.omnilive.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.omnilive.model.CallState
import com.example.omnilive.ui.theme.Mint
import com.example.omnilive.ui.theme.Sky
import com.example.omnilive.ui.theme.Violet
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun VoiceOrb(state: CallState, level: Float, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "voice orb")
    val phase by transition.animateFloat(0f, 360f, animationSpec = infiniteRepeatable(androidx.compose.animation.core.tween(5200, easing = LinearEasing), RepeatMode.Restart), label = "rotation")
    val pulse by transition.animateFloat(0f, 1f, animationSpec = infiniteRepeatable(androidx.compose.animation.core.tween(1800, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    val color = when (state) {
        CallState.SPEAKING -> Mint
        CallState.THINKING -> Violet
        CallState.CONNECTING, CallState.RECONNECTING -> Sky
        CallState.ERROR -> Color(0xFFFF8D96)
        else -> Sky
    }
    Box(modifier.aspectRatio(1f).semantics { contentDescription = "Voice visualizer: ${state.label}" }, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val center = Offset(size.width / 2, size.height / 2)
            val radius = size.minDimension * 0.28f
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = .24f + pulse * .08f), color.copy(alpha = .035f), Color.Transparent), center = center, radius = radius * 2.25f), radius = radius * 2.25f)
            rotate(phase) {
                drawArc(color.copy(alpha = .48f), 8f, 122f, false, style = Stroke(width = radius * .038f), topLeft = Offset(center.x - radius * 1.35f, center.y - radius * 1.35f), size = androidx.compose.ui.geometry.Size(radius * 2.7f, radius * 2.7f))
                drawArc(Violet.copy(alpha = .28f), 190f, 92f, false, style = Stroke(width = radius * .025f), topLeft = Offset(center.x - radius * 1.56f, center.y - radius * 1.56f), size = androidx.compose.ui.geometry.Size(radius * 3.12f, radius * 3.12f))
            }
            val breathing = radius * (.88f + pulse * .035f + level * .13f)
            drawCircle(Brush.radialGradient(listOf(color, color.copy(alpha = .7f), Color(0xFF101C30)), center = Offset(center.x - radius * .18f, center.y - radius * .2f), radius = breathing * 1.3f), radius = breathing)
            val bars = if (state == CallState.LISTENING || state == CallState.SPEAKING) 17 else 7
            for (i in 0 until bars) {
                val x = (i - (bars - 1) / 2f) * radius * .18f
                val wave = (.18f + .48f * (.5f + .5f * sin((phase / 57.3f) + i * .82f)) + level * .35f).coerceAtMost(1f)
                val barHeight = radius * wave
                drawLine(Color(0xFF07111A).copy(alpha = .86f), Offset(center.x + x, center.y - barHeight / 2), Offset(center.x + x, center.y + barHeight / 2), strokeWidth = radius * .07f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            }
        }
    }
}
