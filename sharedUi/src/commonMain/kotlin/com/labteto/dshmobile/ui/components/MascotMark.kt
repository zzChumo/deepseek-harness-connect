package com.labteto.dshmobile.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.shared.resources.Res
import com.labteto.dshmobile.shared.resources.mascot_mark
import com.labteto.dshmobile.ui.theme.DsTheme
import org.jetbrains.compose.resources.painterResource

/**
 * What the mascot is doing, mirroring the design kit's `.s-idle .s-connecting .s-thinking
 * .s-streaming .s-needs .s-done .s-offline` states.
 *
 * The mascot is the app's only expressive surface: it floats while idle, pulses while working,
 * nudges when the agent needs a person, and goes flat when the harness is gone. Each state is a
 * different tint of the same mark, so it stays recognisable in every condition.
 */
enum class MascotState {
    /** Nothing running. A slow float, accent tinted. */
    Idle,

    /** A connection attempt is in flight. Dashed ring spinning, neutral tint. */
    Connecting,

    /** The agent is working (streaming, thinking). Accent tint, slow sway. */
    Working,

    /** Approval, question or plan review waiting: amber tint with an attention nudge. */
    NeedsYou,

    /** A turn finished: green tint with a short badge pop. */
    Done,

    /** Harness unreachable: desaturated, still. */
    Offline,
}

/**
 * The DSH mascot mark, tinted and animated for [state].
 *
 * Kept as one composable so the splash, connect, sessions, chat and empty states all draw the same
 * character at different sizes; the asset is a mask-like silhouette, so tinting it with the accent
 * (rather than shipping five PNGs) keeps it correct under every theme preset.
 */
@Composable
fun MascotMark(
    modifier: Modifier = Modifier,
    state: MascotState = MascotState.Idle,
    size: Dp = 48.dp,
    animate: Boolean = true,
) {
    val colors = DsTheme.colors
    val tint = when (state) {
        MascotState.Idle, MascotState.Working -> colors.accent
        MascotState.Connecting -> colors.labelTertiary
        MascotState.NeedsYou -> colors.warn
        MascotState.Done -> colors.success
        MascotState.Offline -> colors.labelDimmed
    }
    val floatState: State<Float>?
    val breatheState: State<Float>?
    val swayState: State<Float>?
    val ringRotationState: State<Float>?
    if (animate && (state == MascotState.Idle || state == MascotState.Working || state == MascotState.Connecting)) {
        val transition = rememberInfiniteTransition(label = "mascot")
        // 3.6s float, 1.4s breathe, 3.0s sway, 3.2s ring — instantiate only the animations
        // used by [state] so settled/list marks do not spin unused 60fps transitions.
        floatState = if (state == MascotState.Idle) {
            transition.animateFloat(
                initialValue = 0f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(3600, easing = LinearEasing), RepeatMode.Reverse),
                label = "float",
            )
        } else null
        breatheState = if (state == MascotState.Connecting) {
            transition.animateFloat(
                initialValue = 0.55f, targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse),
                label = "breathe",
            )
        } else null
        swayState = if (state == MascotState.Working) {
            transition.animateFloat(
                initialValue = -2f, targetValue = 2f,
                animationSpec = infiniteRepeatable(tween(3000, easing = LinearEasing), RepeatMode.Reverse),
                label = "sway",
            )
        } else null
        ringRotationState = if (state == MascotState.Connecting) {
            transition.animateFloat(
                initialValue = 0f, targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing), RepeatMode.Restart),
                label = "ring",
            )
        } else null
    } else {
        floatState = null
        breatheState = null
        swayState = null
        ringRotationState = null
    }
    val staticAlpha = if (state == MascotState.Offline) 0.55f else 1f
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        if (state == MascotState.Connecting) {
            // Dashed ring around the mark: the kit's "still reaching the harness" state.
            Canvas(Modifier.matchParentSize()) {
                val stroke = Stroke(width = 2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))
                drawArc(
                    color = tint.copy(alpha = 0.55f),
                    startAngle = ringRotationState?.value ?: 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(stroke.width / 2f, stroke.width / 2f),
                    size = Size(this.size.width - stroke.width, this.size.height - stroke.width),
                    style = stroke,
                )
            }
        }
        // Read animated states inside graphicsLayer so frames update on the layer without
        // recomposing MascotMark on every display tick.
        Image(
            painter = mascotPainter(),
            contentDescription = null,
            colorFilter = ColorFilter.tint(tint),
            modifier = Modifier
                .size(size * 0.82f)
                .graphicsLayer {
                    alpha = breatheState?.value ?: staticAlpha
                    rotationZ = swayState?.value ?: 0f
                    translationY = floatState?.let { ((it.value - 0.5f) * 3f).dp.toPx() } ?: 0f
                },
        )
    }
}

/**
 * The mascot's silhouette, untinted. For the places that draw it at their own size instead of through
 * [MascotMark]; the file is a shared resource (`composeResources/drawable/mascot_mark.png`), so both apps
 * draw the same pixels.
 */
@Composable
fun mascotPainter(): Painter = painterResource(Res.drawable.mascot_mark)
