package com.example.omnilive.ui.components

import android.animation.ValueAnimator
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.omnilive.R
import com.example.omnilive.audio.VoiceFrame
import com.example.omnilive.avatar.Expression
import com.example.omnilive.avatar.PortraitRig
import com.example.omnilive.model.CallState
import com.example.omnilive.ui.theme.Ink
import com.example.omnilive.ui.theme.Sakura
import kotlin.math.sin
import kotlinx.coroutines.delay

internal data class PreviewBeat(val status: CallState, val line: String)
internal val previewScript = listOf(
    PreviewBeat(CallState.SPEAKING, "Hi, I’m Misaki."),
    PreviewBeat(CallState.THINKING, "Let me think…"),
    PreviewBeat(CallState.SPEAKING, "Wow, really?"),
    PreviewBeat(CallState.SPEAKING, "That’s amazing! You did it!"),
    PreviewBeat(CallState.SPEAKING, "Haha, that was close."),
    PreviewBeat(CallState.LISTENING, "It broke again?"),
    PreviewBeat(CallState.SPEAKING, "I’m sorry. Let’s try again."),
    PreviewBeat(CallState.SPEAKING, "I’m glad we figured it out.")
)

@Composable
internal fun rememberVoice(active: Boolean, sample: () -> VoiceFrame?): State<VoiceFrame?> {
    val current by rememberUpdatedState(sample)
    val owner = LocalLifecycleOwner.current
    return produceState<VoiceFrame?>(null, active, owner) {
        value = null
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (true) {
                    value = current()
                    delay(32)
                }
            } finally {
                value = null
            }
        }
    }
}

@Composable
internal fun AvatarStage(
    height: Dp,
    status: CallState,
    mood: Expression,
    attention: Float,
    voice: State<VoiceFrame?>,
    preview: Boolean,
    reduced: Boolean
) {
    val resources = LocalContext.current.resources
    val rig = remember(resources) {
        BitmapFactory.decodeResource(resources, R.drawable.companion)?.let(::PortraitRig)
    }
    if (rig == null) {
        VoiceOrb(status, attention, Modifier.height(height))
        return
    }
    val still = reduced || !ValueAnimator.areAnimatorsEnabled()
    val owner = LocalLifecycleOwner.current
    val started = remember { SystemClock.uptimeMillis() }
    var time by remember { mutableFloatStateOf(0f) }
    val thinkingSince = remember(status) { SystemClock.uptimeMillis() }
    val slow = status == CallState.IDLE && !preview
    LaunchedEffect(owner, slow) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                time = (SystemClock.uptimeMillis() - started) / 1000f
                delay(if (slow) 62 else 32)
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(height)) {
        Image(painterResource(R.drawable.sakura_dusk), null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.matchParentSize().semantics {
            contentDescription = "Voice visualizer: ${status.label}"
        }) {
            val t = time
            val w = size.width
            val h = size.height
            drawRect(Brush.verticalGradient(listOf(Ink.copy(alpha = .66f), Color.Transparent), endY = h * .28f))
            if (!still) {
                for (i in 0..11) {
                    val progress = (t * (.038f + i * .002f) + i * .371f) % 1f
                    val x = (.06f + ((i * 41) % 97) / 106f) * w + sin(t * .91f + i) * w * .053f
                    val y = progress * h
                    val a = (.52f + sin(t * 1.9f + i) * .23f) * sin(progress * 3.14159f)
                    val r = h * (.003f + .005f * a)
                    val dx = sin(t * 1.7f + i) * r
                    drawLine(Sakura.copy(alpha = a), Offset(x - dx, y + r), Offset(x + dx, y - r),
                        r * 1.1f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            val energy = if (!preview) voice.value?.opening else if (status == CallState.SPEAKING)
                (.38f + .34f * sin(t * 21f) + .26f * sin(t * 13f)).coerceIn(0f, 1f) else null
            val scale = minOf(w * .94f, h * .84f, h - 58.dp.toPx()) / 1254f
            val canvas = drawContext.canvas.nativeCanvas
            canvas.save()
            canvas.translate(w / 2 - 627f * scale, h - 1254f * scale)
            canvas.scale(scale, scale)
            rig.draw(canvas, t, mood, energy, attention,
                status == CallState.THINKING && SystemClock.uptimeMillis() - thinkingSince > 350, still)
            canvas.restore()
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Ink), startY = h * .79f, endY = h * .985f))
        }
    }
}
