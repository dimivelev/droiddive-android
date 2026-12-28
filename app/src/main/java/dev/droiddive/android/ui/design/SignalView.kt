package dev.droiddive.android.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp

/**
 * A signal that morphs when [signal] changes. It has no content description on purpose: the state word beside it is
 * what a screen reader says. Set [idles] to false for signals in a list that are not selected.
 */
@Composable
fun SignalView(
    signal: Signal,
    modifier: Modifier = Modifier,
    ground: Ground = signal.ground,
    size: Dp = DiveSize.SignalBar,
    idles: Boolean = true,
) {
    val calm = LocalCalmMotion.current
    val motion = remember(idles) { SignalMotion(signal, idles) }
    val stones = remember { FloatArray(StoneValue.COUNT * 3) }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(signal, calm, motion) {
        var first = true
        do {
            val moving = withFrameNanos { now ->
                val seconds = now / 1e9
                if (first) motion.to(signal, seconds, calm)
                first = false
                motion.frame(seconds, calm, stones).also { frame = now }
            }
        } while (moving)
    }
    val colors = ground.colors
    Canvas(modifier.size(size)) {
        if (frame == 0L) motion.signal.stones().copyInto(stones)
        val unit = this.size.minDimension / 64f
        for (i in 0..2) {
            val s = i * StoneValue.COUNT
            val w = stones[s + StoneValue.WIDTH] * unit
            val h = stones[s + StoneValue.HEIGHT] * unit
            if (w <= 0f || h <= 0f) continue
            val center = Offset(stones[s + StoneValue.X] * unit, stones[s + StoneValue.Y] * unit)
            rotate(stones[s + StoneValue.DEGREES], center) {
                drawRoundRect(
                    color = lerp(colors.stones, colors.fill, stones[s + StoneValue.HOLE]),
                    topLeft = center - Offset(w / 2, h / 2),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(stones[s + StoneValue.RADIUS] * unit),
                )
            }
        }
    }
}

/**
 * Fills a surface with [ground]. When it changes, the new color grows as a circle from [origin], the point that was
 * pressed or the middle of the signal, in the surface's own pixels. Clip the surface to its shape before this modifier.
 */
@Composable
fun Modifier.flood(ground: Ground, origin: Offset = Offset.Unspecified): Modifier {
    val calm = LocalCalmMotion.current
    val motion = remember { FloodMotion(ground) }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(ground, calm) {
        // Not a number stands for the middle of the signal, which is known only when the size is.
        val x = if (origin.isSpecified) origin.x else Float.NaN
        val y = if (origin.isSpecified) origin.y else Float.NaN
        var first = true
        do {
            val moving = withFrameNanos { now ->
                val seconds = now / 1e9
                if (first) motion.to(ground, x, y, seconds, calm)
                first = false
                motion.frame(seconds, calm).also { frame = now }
            }
        } while (moving)
    }
    return drawWithContent {
        // Reading it here redraws the surface for every frame.
        frame
        clipRect {
            motion.forEach { fill, x, y, reach ->
                if (reach >= 1f) {
                    drawRect(fill.colors.fill)
                } else {
                    val atX = if (x.isNaN()) minOf(size.height, 39f * density) else x
                    val atY = if (y.isNaN()) minOf(size.height / 2, 38f * density) else y
                    drawCircle(fill.colors.fill, FloodMotion.fullRadius(atX, atY, size.width, size.height) * reach, Offset(atX, atY))
                }
            }
        }
        drawContent()
    }
}
