package org.daddyfiles.app

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * How far a picture is enlarged, and which part of it is seen. Two fingers enlarge it at the place between them, one
 * finger moves it then, and touching twice goes there and back. `shift` is measured from the middle, in pixels.
 */
class Zoom(private val scope: CoroutineScope) {
    var scale by mutableFloatStateOf(1f)
        private set
    var shift by mutableStateOf(Offset.Zero)
        private set

    /** Something is really enlarged. Changes only twice in a whole gesture. */
    val on by derivedStateOf { scale > 1.02f }

    /** The place that it is shown in, and how wide the picture is compared to its height. */
    private var box = Size.Zero
    var shape = 0f

    private var job: Job? = null

    /** How far it can be moved until its edge comes to the edge of the place. */
    private fun room(at: Float): Offset {
        if (box.minDimension <= 0f) return Offset.Zero
        val a = if (shape > 0f) shape else box.width / box.height
        val wide = minOf(box.width, box.height * a)
        return Offset(((wide * at - box.width) / 2).coerceAtLeast(0f), ((wide / a * at - box.height) / 2).coerceAtLeast(0f))
    }

    private fun within(to: Offset, at: Float = scale): Offset = room(at).let { Offset(to.x.coerceIn(-it.x, it.x), to.y.coerceIn(-it.y, it.y)) }

    fun size(to: Size) {
        box = to
        if (scale > 1f) shift = within(shift)
    }

    fun stop() = job?.cancel()

    /** The place that was between the fingers stays between them. */
    fun by(factor: Float, around: Offset, pan: Offset) {
        val next = (scale * factor).coerceIn(LEAST, MOST * 1.25f)
        val to = around + pan - (around - shift) * (next / scale)
        shift = if (next > 1f) within(to, next) else to
        scale = next
    }

    /** At the side to which the finger goes there is nothing more, so this is meant for the next picture. */
    fun ends(way: Offset): Boolean {
        if (abs(way.x) < abs(way.y) * 1.5f) return false
        val r = room(scale).x
        return if (way.x < 0) shift.x <= -r + 1f else shift.x >= r - 1f
    }

    private fun glide(to: Float, then: Offset) {
        stop()
        job = scope.launch {
            val (s, o) = scale to shift
            animate(0f, 1f, animationSpec = spring(0.9f, 420f)) { v, _ ->
                scale = lerp(s, to, v)
                shift = lerp(o, then, v)
            }
        }
    }

    /** The fingers are gone. It goes on a little by itself, or back to where it may be. */
    fun release(speed: Offset) {
        if (scale <= 1.02f) return glide(1f, Offset.Zero)
        if (scale > MOST) return glide(MOST, within(shift * (MOST / scale), MOST))
        if (speed.getDistance() < 120f) return
        stop()
        job = scope.launch { AnimationState(Offset.VectorConverter, shift, speed).animateDecay(exponentialDecay(1.7f)) { shift = within(value) } }
    }

    fun twice(at: Offset) = if (on) glide(1f, Offset.Zero) else glide(TWICE, within(at * (1 - TWICE), TWICE))

    companion object {
        const val MOST = 8f
        private const val LEAST = 0.75f
        private const val TWICE = 2.8f
    }
}

/** Takes the gestures. What lies inside and should follow them has `follows`. */
fun Modifier.zooms(z: Zoom?, twice: Boolean): Modifier = if (z == null) this else clipToBounds().onSizeChanged { z.size(it.toSize()) }.pointerInput(z) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        z.stop()
        val track = VelocityTracker()
        var steps = 0
        var mine = false
        var moved = Offset.Zero
        while (true) {
            // Before everybody else, so that turning the pages and touching do not come in between.
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val fingers = e.changes.count { it.pressed }
            if (fingers == 0) {
                if (mine) e.changes.forEach { it.consume() }
                break
            }
            if (fingers > 1) {
                mine = true
                steps = 0
                track.resetTracking()
            } else if (!mine && z.on) {
                moved += e.calculatePan()
                if (moved.getDistance() > viewConfiguration.touchSlop) {
                    if (z.ends(moved)) return@awaitEachGesture
                    mine = true
                }
            }
            if (!mine) continue
            if (fingers == 1) {
                e.changes.first { it.pressed }.let { track.addPosition(it.uptimeMillis, it.position) }
                steps++
            }
            val around = e.calculateCentroid(useCurrent = false)
            if (around != Offset.Unspecified) z.by(if (fingers > 1) e.calculateZoom() else 1f, around - Offset(size.width / 2f, size.height / 2f), e.calculatePan())
            e.changes.forEach { it.consume() }
        }
        if (mine) z.release(if (steps > 3) track.calculateVelocity().let { Offset(it.x, it.y) } else Offset.Zero)
    }
}.then(if (twice) Modifier.pointerInput(z) { detectTapGestures(onDoubleTap = { z.twice(it - Offset(size.width / 2f, size.height / 2f)) }) } else Modifier)

/** Only the drawing changes, nothing is laid out again. */
fun Modifier.follows(z: Zoom?): Modifier = if (z == null) this else graphicsLayer {
    scaleX = z.scale
    scaleY = z.scale
    translationX = z.shift.x
    translationY = z.shift.y
}
