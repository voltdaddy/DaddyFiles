package org.daddyfiles.app

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** What the beam is about to do. */
enum class Force { Gather, Fire, Rest, Lost, Done }

fun forceOf(state: String) = when (state) {
    "moving" -> Force.Fire
    "paused" -> Force.Rest
    "done" -> Force.Done
    "stopped", "reconnecting" -> Force.Lost
    else -> Force.Gather
}

/**
 * After the yes here the other one may still be comparing the numbers. Nothing comes before that is done, so nothing is fired:
 * it goes off with the first data.
 */
@Composable
fun rememberForce(t: Transfer): Force {
    val flowed = remember(t.key) { booleanArrayOf(false) }
    when (t.state) {
        "moving" -> if (t.speed > 0) flowed[0] = true
        "paused", "done" -> {}
        else -> flowed[0] = false
    }
    return if (t.state == "moving" && !flowed[0]) Force.Gather else forceOf(t.state)
}

/** The clockwork of the beam, without anything to draw with. The PC has the same (beam.tsx). All times in seconds. */
class BeamClock {
    /** Strength gathered at the fingertips, up to 1. */
    var charge = 0f
    /** Since it was fired. Below 0: not yet. */
    var shot = -1f
    /** Since it was over. */
    var end = -1f
    /** How much of the beam there is, and how strong it is. */
    var life = 1f
    var power = 0.5f
    var turn = 0f
    var clock = 0f

    /** Nothing moves any more, until something new happens. */
    fun still(f: Force) = f == Force.Done && end > SMOKE || f == Force.Lost && life < 0.01f

    fun step(dt: Float, f: Force, speed: Long) {
        clock += dt
        // A slow cable is to be seen as well, so it never gets really thin while something moves.
        val strong = if (f == Force.Rest) 0.05f else 0.45f + 0.55f * min(1f, speed / 200e6f)
        power += (strong - power) * (1 - exp(-dt * 4))
        turn += dt * (if (f == Force.Rest) 3f else 16 + 34 * power)
        when (f) {
            Force.Gather -> {
                charge += (0.5f - charge) * (1 - exp(-dt * 3))
                shot = -1f
                life = 1f
            }
            Force.Lost -> {
                life *= exp(-dt * 9)
                if (life < 0.02f) {
                    shot = -1f
                    charge = 0f
                }
            }
            else -> {
                if (end < 0) life += (1 - life) * (1 - exp(-dt * 9))
                if (shot < 0) {
                    charge += dt / 0.7f
                    if (charge >= 1) {
                        charge = 1f
                        shot = 0f
                        life = 1f
                    }
                } else shot += dt
                // Even the smallest file is seen to arrive.
                if (f == Force.Done && shot > FLIGHT + 0.5f) {
                    end = if (end < 0) 0f else end + dt
                    life = (1 - end / 0.42f).coerceAtLeast(0f)
                }
            }
        }
    }

    companion object {
        const val FLIGHT = 0.28f
        const val SMOKE = 4.4f
    }
}

private val Gold = Color(0xFFFFC21A)
private val Heart = Color(0xFFFFFBE6)
private val Coil = Color(0xFF8B3FE0)
private val CoilBack = Color(0xFFC9A2F5)
private val Skin = Color(0xFFF4C49E)
private val Shade = Color(0xFFE3A87D)
private val Ink = Color(0xFF6B3F26)
private val Shine = Color(0xFFFBE6D6)
private val Smoke = Color(0xFF8D9891)

private const val HAND = 0.7f
private const val TIP = 133 * HAND
private const val MIDDLE = 108f

/** Files on their way through the cable: a hand on the side they come from, and a beam from its two fingers to the other. */
@Composable
fun Beam(t: Transfer) {
    val clock = remember(t.key) { BeamClock() }
    val force = rememberForce(t)
    val speed by rememberUpdatedState(t.speed)
    var frame by remember { mutableLongStateOf(0L) }
    val context = LocalContext.current
    val calm = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    LaunchedEffect(t.key, force) {
        // Whoever has switched off movement sees where it stands, not how it gets there.
        if (calm) {
            repeat(120) { clock.step(0.05f, force, speed) }
            frame++
            return@LaunchedEffect
        }
        var last = 0L
        while (!clock.still(force)) withFrameNanos { now ->
            // Sixty pictures a second are plenty, also on a screen that could show twice as many. The files need the phone more.
            if (now - last < 14_000_000) return@withFrameNanos
            if (last != 0L) clock.step(((now - last) / 1e9f).coerceAtMost(0.05f), force, speed)
            last = now
            frame = now
        }
    }
    val density = LocalDensity.current.density
    val wide = LocalConfiguration.current.screenWidthDp.toFloat()
    val art = remember(density, wide) { BeamArt(density, wide) }
    Box(Modifier.fillMaxWidth().height(196.dp).clip(RoundedCornerShape(20.dp)).background(c.card).clearAndSetSemantics {}) {
        val me: @Composable (Modifier, Boolean) -> Unit = { m, from -> Someone(Model.id, "You", from, m) }
        val other: @Composable (Modifier, Boolean) -> Unit = { m, from -> Someone(t.peer ?: t.name, nameLines(t.name).first(), from, m) }
        val sender = Modifier.align(if (t.sending) Alignment.TopStart else Alignment.TopEnd).padding(12.dp)
        val receiver = Modifier.align(if (t.sending) Alignment.TopEnd else Alignment.TopStart).offset(y = (MIDDLE - 36).dp)
        if (t.sending) me(sender, true) else other(sender, true)
        if (t.sending) other(receiver, false) else me(receiver, false)
        Canvas(Modifier.fillMaxSize()) {
            // Read here and nowhere else, so that a new frame only draws again.
            frame
            val d = density
            withTransform({
                // The side the files come from is always drawn on the left, and turned round when it is not.
                if (!t.sending) scale(-1f, 1f, Offset(size.width / 2, 0f))
                scale(d, d, Offset.Zero)
            }) { beam(clock, size.width / d, art) }
        }
    }
}

@Composable
fun Someone(key: String, name: String, small: Boolean, modifier: Modifier) =
    if (small) Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Animal(key, 38.dp)
        Say(name, size = 13.sp, weight = FontWeight.SemiBold, lines = 1)
    } else Column(modifier.width(104.dp), Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally) {
        Animal(key, 72.dp)
        Say(name, size = 13.sp, weight = FontWeight.SemiBold, lines = 1)
    }

/** What never changes is drawn once and then only moved: that is a small part of the work, and the files need the rest. */
private class BeamArt(private val dots: Float, wide: Float) {
    val front = Path()
    val back = Path()
    private val coils = listOf(true, false).map { before ->
        picture(wide + PITCH, 2 * HIGH) {
            val path = Path()
            coil(if (before) path else Path(), if (before) Path() else path, 0f, wide + PITCH, TALL, 0f, HIGH, false)
            thread(path, before)
        }
    }
    private val hand = picture(168 * HAND, 60 * HAND) {
        withTransform({
            scale(HAND, HAND, Offset.Zero)
            translate(30f, 21f - MIDDLE)
        }) { hand() }
    }

    private fun picture(w: Float, h: Float, draw: DrawScope.() -> Unit) = ImageBitmap((w * dots).toInt() + 1, (h * dots).toInt() + 1).also {
        CanvasDrawScope().draw(Density(dots), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(it), Size(it.width.toFloat(), it.height.toFloat())) { scale(dots, dots, Offset.Zero) { draw() } }
    }

    fun DrawScope.hand(x: Float, y: Float) = withTransform({
        translate(x - 30 * HAND, y - 21 * HAND)
        scale(1 / dots, 1 / dots, Offset.Zero)
    }) { drawImage(hand) }

    /** The spiral wanders along the beam, which is the same as turning. */
    fun DrawScope.coil(before: Boolean, from: Float, to: Float, high: Float, turn: Float) {
        // Where it leaves the fingers it is still narrow. This little piece is drawn anew each time.
        val cone = minOf(from + CONE, to)
        coil(front, back, from, cone, high, turn, MIDDLE, true)
        thread(if (before) front else back, before)
        if (to - cone < 1) return
        val phase = (cone - from - turn / (2 * PI.toFloat()) * PITCH).mod(PITCH)
        val image = coils[if (before) 0 else 1]
        withTransform({
            translate(cone, MIDDLE - HIGH * high / TALL)
            scale(1 / dots, high / TALL / dots, Offset.Zero)
        }) {
            val from = IntOffset((phase * dots).toInt(), 0)
            drawImage(image, from, IntSize(((to - cone) * dots).toInt().coerceIn(1, image.width - from.x), image.height), IntOffset.Zero)
        }
    }

    private fun DrawScope.thread(path: Path, before: Boolean) = drawPath(path, if (before) Coil else CoilBack, style = Stroke(if (before) 3.2f else 2.3f, cap = StrokeCap.Round, join = StrokeJoin.Round))

    private companion object {
        const val TALL = 23f
        const val HIGH = 26f
        const val CONE = 14f
    }
}

private const val PITCH = 23.8f

/** Everything in dp. `wide` is the width of the card. */
private fun DrawScope.beam(b: BeamClock, wide: Float, art: BeamArt) {
    val fired = b.shot >= 0
    val kick = if (fired) 7 * exp(-b.shot * 7) else -3 * b.charge
    val shake = (if (fired) 1.1f * b.power * b.life else 0.9f * b.charge) * sin(b.clock * 59)
    val from = TIP - kick
    val to = wide - 88
    if (fired && b.life > 0.01f) {
        val head = from + (to - from) * min(1f, b.shot / BeamClock.FLIGHT)
        val high = (14 + 9 * b.power) * b.life
        with(art) { coil(false, from, head, high, b.turn) }
        band(from, head, (18 + 8 * b.power) * b.life, Gold.copy(alpha = 0.3f))
        band(from, head, (11 + 5 * b.power) * b.life, Gold)
        band(from, head, (5 + 3 * b.power) * b.life, Heart)
        with(art) { coil(true, from, head, high, b.turn) }
        if (head >= to) for (i in 0 until 11) {
            val h = (b.clock / 0.36f + i * 0.37f) % 1f
            val angle = 1.7f + (i * 2.1f) % 2.9f
            drawCircle((if (i % 2 == 1) Gold else Coil).copy(alpha = (1 - h) * b.life), 2.8f * (1 - h) + 0.8f, Offset(to + cos(angle) * h * 34, MIDDLE + sin(angle) * h * 40 * if (i % 2 == 1) 1 else -1))
        }
        drawCircle(Gold.copy(alpha = b.life), (9 + 3 * b.power) * b.life, Offset(from - 3, MIDDLE + shake))
        drawCircle(Heart.copy(alpha = b.life), (5 + 2 * b.power) * b.life, Offset(from - 3, MIDDLE + shake))
    }
    with(art) { hand(-kick, MIDDLE + shake) }
    if (!fired && b.charge > 0.02f) {
        for (i in 0 until 16) {
            val angle = i * 2.4f + b.clock * 6
            val r = (1 - (b.clock * 1.6f + i / 16f) % 1f) * 44
            drawCircle((if (i % 2 == 1) Gold else Coil).copy(alpha = 0.85f * min(1f, b.charge * 2)), 2.2f, Offset(from + cos(angle) * r, MIDDLE + sin(angle) * r))
        }
        drawCircle(Gold, 3 + 9 * b.charge + sin(b.clock * 40), Offset(from, MIDDLE))
        drawCircle(Heart, 1.5f + 5.5f * b.charge, Offset(from, MIDDLE))
    }
    if (b.end >= 0) {
        for (i in 0 until 20) {
            val s = b.end - 0.25f - i * 0.13f
            if (s < 0 || s > 1.5f) continue
            val q = s / 1.5f
            val side = i % 2 == 1
            drawCircle(Smoke.copy(alpha = 0.42f * (1 - q) * min(1f, s * 8)), 2.2f + 9 * q, Offset(from - (if (side) 9 else 4) + sin(i * 1.9f + s * 3.2f) * (2 + 9 * q), MIDDLE + (if (side) -3 else 3) - s * 46))
        }
        val h = b.end / 0.75f
        if (h < 1) for (part in listOf(1f, 0.6f)) drawCircle((if (part == 1f) Gold else Coil).copy(alpha = 1 - h), 38 + 64 * h * part, Offset(wide - 52, MIDDLE), style = Stroke(6 * (1 - h) + 1))
    }
}

/** The spiral, in the half that is before the beam and the half behind it. */
private fun coil(front: Path, back: Path, from: Float, to: Float, high: Float, turn: Float, middle: Float, cone: Boolean) {
    front.rewind()
    back.rewind()
    var was = 0
    var x = from
    while (x <= to) {
        val p = (x - from) * (2 * PI.toFloat() / PITCH) - turn
        val y = middle + sin(p) * high * if (cone) minOf(1f, 0.3f + (x - from) / 20) else 1f
        val side = if (cos(p) > 0) 1 else 2
        val path = if (side == 1) front else back
        if (side == was) path.lineTo(x, y) else path.moveTo(x, y)
        was = side
        x += 0.8f
    }
}

private fun DrawScope.band(from: Float, to: Float, high: Float, color: Color) = drawLine(color, Offset(from, MIDDLE), Offset(to, MIDDLE), high, StrokeCap.Round)

private val Arm = Path().apply {
    moveTo(-30f, MIDDLE - 13); lineTo(44f, MIDDLE - 13); lineTo(44f, MIDDLE + 21); lineTo(-30f, MIDDLE + 25); close()
}
private val Palm = Path().apply {
    moveTo(42f, MIDDLE - 14)
    quadraticTo(58f, MIDDLE - 20, 76f, MIDDLE - 12)
    quadraticTo(84f, MIDDLE + 4, 80f, MIDDLE + 24)
    quadraticTo(64f, MIDDLE + 34, 46f, MIDDLE + 26)
    quadraticTo(38f, MIDDLE + 8, 42f, MIDDLE - 14)
    close()
}

/** Seen from the side, pointing to the right: forefinger and middle finger out, the others closed. */
private fun DrawScope.hand() {
    val edge = Stroke(2.2f, join = StrokeJoin.Round)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, color: Color) = drawLine(color, Offset(x1, MIDDLE + y1), Offset(x2, MIDDLE + y2), w, StrokeCap.Round)
    fun finger(x1: Float, y1: Float, x2: Float, y2: Float, w: Float, color: Color = Skin) {
        line(x1, y1, x2, y2, w + 4.4f, Ink)
        line(x1, y1, x2, y2, w, color)
    }
    drawPath(Arm, Skin)
    drawPath(Arm, Ink, style = edge)
    // The middle finger is the longer one, and lies behind.
    finger(74f, 7f, 125f, 7f, 12f, Shade)
    finger(72f, -5f, 115f, -5f, 12f)
    drawPath(Palm, Skin)
    drawPath(Palm, Ink, style = edge)
    drawRect(Skin, Offset(70f, MIDDLE - 10.9f), Size(13f, 11.6f))
    finger(74f, 27f, 82f, 27f, 8f)
    finger(72f, 17.5f, 86f, 17.5f, 10f)
    finger(54f, 3f, 76f, 13f, 11f)
    line(112f, -8.4f, 117f, -7.6f, 2f, Shine)
    line(122f, 3.6f, 127f, 4.4f, 2f, Shine)
    line(73f, 10.2f, 77f, 12f, 2f, Shine)
    drawRoundRect(Coil, Offset(18f, MIDDLE - 18), Size(18f, 45f), CornerRadius(6f))
    drawRoundRect(Ink, Offset(18f, MIDDLE - 18), Size(18f, 45f), CornerRadius(6f), edge)
}
