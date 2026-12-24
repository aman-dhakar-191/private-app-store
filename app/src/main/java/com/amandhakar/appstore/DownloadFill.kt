package com.amandhakar.appstore

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * The design guide's "Fill" download animation: the app's own icon is the progress bar and fills
 * like water, then shows a tick. Wraps [icon]; with no [state] it draws the icon as it is.
 *
 * [installedVersion] is how a finished install is told apart from a cancelled one (both clear
 * [state]): the tick is shown again for a moment once the version on the phone has changed.
 */
@Composable
fun DownloadFill(
    state: DownloadState?,
    installedVersion: String?,
    shape: Shape,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    val phase = Fill.phase(state)
    val fraction = state?.let { DownloadText.fraction(it) } ?: 0f
    val context = LocalContext.current
    // "Remove animations" in the phone's settings: 5% steps, no wave, pop or shake.
    val still = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }

    // A screen that opens half way through starts where the download is, not from empty.
    val level = remember { Animatable(Fill.startLevel(phase, fraction)) }
    val pop = remember { Animatable(1f) }
    val tick = remember { Animatable(1f) }
    val shake = remember { Animatable(0f) }
    var lastPhase by remember { mutableStateOf(phase) }

    var versionBefore by remember { mutableStateOf(installedVersion) }
    var installing by remember { mutableStateOf(phase == FillPhase.Installing || phase == FillPhase.Done) }
    var installed by remember { mutableStateOf(false) }

    LaunchedEffect(phase, installedVersion) {
        when (phase) {
            FillPhase.Waiting, FillPhase.Filling, FillPhase.Rocking -> {
                if (!installing) versionBefore = installedVersion
                installing = false
                installed = false
            }
            FillPhase.Installing, FillPhase.Done -> installing = true
            FillPhase.Failed -> installing = false
            FillPhase.Idle -> if (installing && installedVersion != null && installedVersion != versionBefore) {
                installed = true
                delay(TICK_STAYS_MS)
                installed = false
                installing = false
                versionBefore = installedVersion
            }
        }
    }

    val view = LocalView.current
    val ticked = phase == FillPhase.Done || installed
    var wasTicked by remember { mutableStateOf(ticked) }
    LaunchedEffect(ticked) {
        if (ticked && !wasTicked) {
            wasTicked = true
            view.confirmHaptic()
            if (!still) {
                tick.snapTo(0f)
                pop.snapTo(0.88f)
                tick.animateTo(1f, tween(TICK_MS))
                pop.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 800f))
            }
        } else if (!ticked) {
            wasTicked = false
        }
    }

    LaunchedEffect(phase) {
        val changed = phase != lastPhase
        lastPhase = phase
        if (phase == FillPhase.Failed && changed) {
            view.rejectHaptic()
            if (!still) {
                shake.snapTo(1f)
                shake.animateTo(0f, tween(SHAKE_MS, easing = LinearEasing))
            }
        }
    }

    LaunchedEffect(phase, fraction) {
        when (phase) {
            FillPhase.Idle, FillPhase.Waiting -> level.snapTo(0f)
            // Never backwards: a resumed download can report less than it had.
            FillPhase.Filling -> {
                val target = max(level.targetValue, fraction)
                if (still) level.snapTo(Fill.stepped(target))
                else level.animateTo(target, spring(dampingRatio = 1f, stiffness = 200f))
            }
            FillPhase.Rocking -> if (still) {
                level.snapTo(0.5f)
            } else {
                while (true) {
                    level.animateTo(0.55f, tween(ROCK_MS / 2))
                    level.animateTo(0.35f, tween(ROCK_MS / 2))
                }
            }
            FillPhase.Installing, FillPhase.Done -> level.animateTo(1f, tween(TICK_MS))
            FillPhase.Failed -> level.animateTo(0f, tween(DRAIN_MS))
        }
    }

    val moving = !still && (phase == FillPhase.Filling || phase == FillPhase.Rocking || phase == FillPhase.Failed)
    val wave = if (moving) loop(WAVE_MS) else null
    val waiting = !still && (phase == FillPhase.Waiting || phase == FillPhase.Installing)
    val breath = if (waiting) loop(BREATHE_MS) else null

    val active = phase != FillPhase.Idle || installed
    val errorColor = MaterialTheme.colorScheme.error

    Box(modifier) {
        Box(
            Modifier
                .graphicsLayer {
                    val breathe = breath?.let { 1f - 0.02f * (1f - cos(it.value * 2f * PI.toFloat())) } ?: 1f
                    val scale = breathe * pop.value
                    scaleX = scale
                    scaleY = scale
                    translationX = size.width * 0.05f * sin(shake.value * PI.toFloat() * 6f) * shake.value
                }
                .clip(shape)
                .drawWithContent {
                    when {
                        !active -> drawContent()
                        ticked -> {
                            drawContent()
                            drawTick(tick.value)
                        }
                        else -> {
                            val height = if (still) Fill.stepped(level.value) else level.value
                            drawFaded()
                            drawWater(height, wave?.value)
                            if (phase == FillPhase.Failed) {
                                drawRect(errorColor.copy(alpha = 0.18f))
                                drawRoundRect(
                                    errorColor,
                                    cornerRadius = CornerRadius(size.minDimension * 0.22f),
                                    style = Stroke(size.minDimension * 0.08f),
                                )
                            }
                        }
                    }
                },
        ) {
            icon()
        }
    }
}

/** The icon itself, barely there: the empty part of the tile. */
private fun ContentDrawScope.drawFaded() {
    drawIntoCanvas { canvas ->
        canvas.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = 0.25f })
        drawContent()
        canvas.restore()
    }
}

/** The icon in full colour below the water line. [wave] is where the wave is in its cycle, null for flat. */
private fun ContentDrawScope.drawWater(level: Float, wave: Float?) {
    if (level <= 0f) return
    val surface = size.height * (1f - level)
    val amplitude = if (wave == null) 0f else Fill.waveHeight(level, size.height * 0.04f)
    val water = Path().apply {
        moveTo(0f, size.height)
        val steps = 24
        for (i in 0..steps) {
            val x = size.width * i / steps
            val y = surface + amplitude * sin((i.toFloat() / steps + (wave ?: 0f)) * 2f * PI.toFloat())
            lineTo(x, y)
        }
        lineTo(size.width, size.height)
        close()
    }
    clipPath(water) { this@drawWater.drawContent() }
}

/** A dimmed tile with a white tick, drawn up to [progress]. */
private fun ContentDrawScope.drawTick(progress: Float) {
    drawRect(Color.Black.copy(alpha = 0.45f))
    val whole = Path().apply {
        moveTo(size.width * 0.29f, size.height * 0.52f)
        lineTo(size.width * 0.45f, size.height * 0.68f)
        lineTo(size.width * 0.73f, size.height * 0.35f)
    }
    val measure = PathMeasure().apply { setPath(whole, false) }
    val drawn = Path()
    measure.getSegment(0f, measure.length * progress, drawn, true)
    drawPath(
        drawn,
        Color.White,
        style = Stroke(width = size.minDimension * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

/** 0..1 again and again, every [periodMs]. */
@Composable
private fun loop(periodMs: Int): State<Float> =
    rememberInfiniteTransition(label = "fill").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(periodMs, easing = LinearEasing), RepeatMode.Restart),
        label = "fill",
    )

private fun View.confirmHaptic() {
    performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
    )
}

private fun View.rejectHaptic() {
    performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS,
    )
}

private const val WAVE_MS = 1400
private const val BREATHE_MS = 1200
private const val ROCK_MS = 1800
private const val TICK_MS = 250
private const val DRAIN_MS = 350
private const val SHAKE_MS = 300
private const val TICK_STAYS_MS = 1600L
