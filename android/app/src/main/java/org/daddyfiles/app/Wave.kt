package org.daddyfiles.app

import android.graphics.BitmapFactory
import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** How large the hands are drawn, in dp for each dot of their picture, which is counted as 864 by 1152. */
private const val SIZE = 0.147f
private const val PALM_X = (864 - 236) * SIZE
private const val PALM_Y = 668 * SIZE
private const val LEFT = -15f
private const val HEIGHT = 130f
private const val MOUTH = PALM_X + LEFT

/** From the edge of the card to the middle of the other device. */
private const val OTHER = 52f

/**
 * The clockwork of the wave, without anything to draw with. The PC has the same (wave-clock.ts). All times in seconds.
 */
class WaveClock {
    /** What is gathered, up to 1. */
    var charge = 0f
    /** Since it was fired. Below 0: not yet. */
    var shot = -1f
    /** How far the end of the wave has run after its head, when it was cut off. */
    var cut = 0f
    /** Since it was over. */
    var end = -1f
    /** How much of it there is, and how strong it is. */
    var life = 1f
    var power = 0.5f
    var clock = 0f
    /** How far the hands are thrown forward, and how fast they move. */
    var push = 0f
    private var pace = 0f
    /** What lies between the palms, how much lightning there is around it, and how much it draws in. */
    var ball = 0f
    var arcs = 0f
    var pull = 0f
    var flash = 9f
    /** From 0 to 1, how fast the files go, and how far the current has run. A slow one creeps, a fast one shoots. */
    var rush = 0.3f
    var flow = 0f

    val half get() = 14 + 13 * power

    /** Nothing moves any more, until something new happens. */
    fun still(f: Force) = f == Force.Done && end > STEAM || f == Force.Lost && shot < 0 && ball < 0.1f

    fun step(dt: Float, f: Force, speed: Long) {
        fun ease(from: Float, to: Float, rate: Float) = from + (to - from) * (1 - exp(-dt * rate))
        clock += dt
        flash += dt
        val fast = min(1f, speed / 90e6f)
        power = ease(power, 0.35f + 0.65f * fast, 4f)
        rush = ease(rush, fast, 4f)
        flow += dt * (0.3f + 2.5f * rush.pow(1.25f))
        val flying = shot >= 0
        if (flying) shot += dt
        when {
            f == Force.Gather -> {
                charge = ease(charge, 0.72f, 1.7f)
                shot = -1f
                end = -1f
                life = 1f
                cut = 0f
            }
            f == Force.Lost -> {
                life *= exp(-dt * 6)
                if (life < 0.02f) {
                    shot = -1f
                    charge = 0f
                    cut = 0f
                }
            }
            f == Force.Rest -> {
                life = ease(life, 1f, 9f)
                // What is on its way still arrives. After that all the strength stays between the palms.
                if (flying && shot > FLIGHT) cutOff(dt / 0.3f)
                if (shot < 0) charge = ease(charge, 1f, 5f)
            }
            end < 0 -> {
                life = ease(life, 1f, 9f)
                if (shot < 0) {
                    charge = min(1f, charge + dt / 0.6f)
                    if (charge >= 1) {
                        shot = 0f
                        cut = 0f
                        flash = 0f
                        pace += 230
                    }
                } else if (cut > 0) cut = max(0f, cut - dt / 0.2f)
                // Even the smallest file is seen to arrive.
                if (f == Force.Done && shot > FLIGHT + 0.6f) end = 0f
            }
            else -> {
                end += dt
                charge = ease(charge, 0f, 7f)
                if (shot >= 0) cutOff(dt / 0.32f)
            }
        }
        val fired = shot >= 0 && cut == 0f
        val over = end >= 0
        ball = ease(ball, (if (over) 0f else if (fired) half * 1.16f else if (f == Force.Rest) 27f else 5 + 17 * charge) * life, if (f == Force.Rest) 9f else 16f)
        if (f == Force.Lost && shot < 0) ball = ease(ball, 0f, 14f)
        arcs = ease(arcs, if (f == Force.Rest) 1f else if (over || f == Force.Lost) 0f else if (fired) 0.34f else 0.65f * charge, 7f)
        pull = ease(pull, if (f == Force.Gather) 1f else if (f == Force.Rest) 0.4f else 0f, 6f)
        // The hands are drawn back while they gather, and thrown forward by the shot. A spring does the rest.
        val to = if (shot >= 0) 5f else if (over) 0f else if (f == Force.Rest) -8f else -13 * charge
        pace += ((to - push) * 210 - pace * 19) * dt
        push = min(13f, push + pace * dt)
    }

    private fun cutOff(by: Float) {
        cut += by
        if (cut >= 1) {
            shot = -1f
            cut = 0f
        }
    }

    /** How the hands tremble: hardly at all when the files crawl, and with all their might when they shoot. */
    private val much get() = live * if (shot >= 0) 0.25f + 4.6f * rush.pow(1.5f) else 0.7f
    val live get() = min(1f, ball / 20)
    val shake get() = much * (0.62f * sin(clock * 61) + 0.38f * sin(clock * 97 + 1))
    val jolt get() = much * (0.55f * sin(clock * 73 + 2) + 0.45f * sin(clock * 41)) * 0.55f

    /** Where the ball is now. */
    val x get() = MOUTH + push + jolt
    val y get() = HEIGHT + shake * 0.6f

    /** From where to where the wave reaches. It ends at the picture of the other device. */
    fun tip(wide: Float) = x + (goal(wide) - x) * (1 - (1 - min(1f, max(0f, shot) / FLIGHT)).pow(1.6f))
    fun tail(wide: Float) = if (cut > 0) x + (goal(wide) - x) * cut else -999f
    private fun goal(wide: Float) = wide - OTHER - 36 + 1.2f * sin(clock * 27)

    companion object {
        const val FLIGHT = 0.34f
        const val STEAM = 2.9f
    }
}

/** Files on their way over Wi-Fi to one device: two hands on the side they come from, and a wave of plasma from their palms to the other. */
@Composable
fun Wave(t: Transfer) {
    val clock = remember(t.key) { WaveClock() }
    val force = rememberForce(t)
    val speed by rememberUpdatedState(t.speed)
    var frame by remember { mutableLongStateOf(0L) }
    val context = LocalContext.current
    val calm = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    LaunchedEffect(t.key, force) {
        // Whoever has switched off movement sees where it stands, not how it gets there.
        if (calm) {
            repeat(120) { clock.step(1 / 60f, force, speed) }
            frame++
            return@LaunchedEffect
        }
        var last = 0L
        var late = 0
        while (!clock.still(force)) withFrameNanos { now ->
            // Sixty pictures a second are plenty, also on a screen that could show twice as many. The files need the phone more.
            if (now - last < 14_000_000) return@withFrameNanos
            if (last != 0L) {
                val took = (now - last) / 1e9f
                clock.step(took.coerceAtMost(0.05f), force, speed)
                // The files come first: a phone for which this is too much gets the plain one.
                late = if (took > 0.034f) late + 1 else max(0, late - 1)
                if (late > 45) weak = true
            }
            last = now
            frame = now
        }
    }
    val hands by produceState<List<ImageBitmap>>(emptyList()) { value = withContext(Dispatchers.IO) { runCatching { listOf("hands.webp", "hands-lit.webp").map { n -> context.assets.open(n).use { BitmapFactory.decodeStream(it)!!.asImageBitmap() } } }.getOrDefault(emptyList()) } }
    val plasma = remember { if (Build.VERSION.SDK_INT >= 33) runCatching { Plasma(context.assets.open("plasma.glsl").use { it.reader().readText() }) }.onFailure { Log.w("DaddyFiles", "plain wave: $it") }.getOrNull() else null }
    val density = LocalDensity.current.density
    val dark = c.dark
    // The side the files come from is always drawn on the left, and turned round when it is not.
    fun DrawScope.turned(draw: DrawScope.(Float) -> Unit) = withTransform({
        if (!t.sending) scale(-1f, 1f, Offset(size.width / 2, 0f))
        scale(density, density, Offset.Zero)
    }) { draw(size.width / density) }

    Box(Modifier.fillMaxWidth().height(212.dp).clip(RoundedCornerShape(20.dp)).background(c.card).clearAndSetSemantics {}) {
        val me: @Composable (Modifier, Boolean) -> Unit = { m, from -> Someone(Model.id, "You", from, m) }
        val other: @Composable (Modifier, Boolean) -> Unit = { m, from -> Someone(t.peer ?: t.name, nameLines(t.name).first(), from, m) }
        val sender = Modifier.align(if (t.sending) Alignment.TopStart else Alignment.TopEnd).padding(12.dp)
        val receiver = Modifier.align(if (t.sending) Alignment.TopEnd else Alignment.TopStart).offset(y = (HEIGHT - 36).dp)
        if (t.sending) me(sender, true) else other(sender, true)
        if (t.sending) other(receiver, false) else me(receiver, false)
        // Each layer reads `frame` while it draws and nowhere else, so that a new frame only draws again.
        Canvas(Modifier.fillMaxSize()) {
            frame
            if (hands.size == 2) turned { hands(clock, hands) }
        }
        if (plasma != null && !weak && Build.VERSION.SDK_INT >= 33) Canvas(Modifier.fillMaxSize().coarse(density)) {
            frame
            with(plasma) { draw(clock, !t.sending, dark) }
        }
        Canvas(Modifier.fillMaxSize()) {
            frame
            turned { wide ->
                if (plasma == null || weak) plain(clock, wide)
                sparks(clock, wide, dark)
            }
        }
    }
}

/** Once it was too much for this phone, it stays plain. */
private var weak by mutableStateOf(false)

/** The plasma is soft anyway, so it needs no more dots than this for each dp. That is a quarter of the work. */
private const val SOFT = 1.6f

/** Drawn with fewer dots, and then made as large as it should be. */
private fun Modifier.coarse(density: Float) = layout { m, room ->
    val part = min(1f, SOFT / density)
    val (w, h) = (room.maxWidth * part).roundToInt().coerceAtLeast(1) to (room.maxHeight * part).roundToInt().coerceAtLeast(1)
    val p = m.measure(Constraints.fixed(w, h))
    layout(room.maxWidth, room.maxHeight) {
        p.placeWithLayer(0, 0) {
            scaleX = room.maxWidth / w.toFloat()
            scaleY = room.maxHeight / h.toFloat()
            transformOrigin = TransformOrigin(0f, 0f)
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }
}

/** The plasma, dot by dot on the graphics chip. The text is the same as on the PC. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class Plasma(text: String) {
    private val shader = RuntimeShader("uniform float dots;\n$text\nhalf4 main(float2 c) { return half4(plasma(c / dots)); }")
    private val brush = ShaderBrush(shader)

    /** Wide and tall in dp come from the card, which is always as tall as in `Wave`. */
    fun DrawScope.draw(b: WaveClock, back: Boolean, night: Boolean) {
        val dots = size.height / 212f
        val wide = size.width / dots
        fun set(name: String, value: Float) = shader.setFloatUniform(name, value)
        set("dots", dots)
        shader.setFloatUniform("size", wide, 212f)
        shader.setFloatUniform("at", b.x, b.y)
        set("flip", if (back) 1f else 0f)
        set("T", b.clock % 600)
        set("F", b.flow % 600)
        set("tip", b.tip(wide))
        set("tail", b.tail(wide))
        set("half_", b.half)
        set("ball", b.ball)
        set("fired", if (b.shot >= 0) 1f else 0f)
        set("life", b.life)
        set("arcs", b.arcs * min(1f, b.ball / 9))
        set("pull", b.pull * min(1f, b.charge * 2))
        set("flash", max(0f, 1 - b.flash / 0.3f))
        set("night", if (night) 1f else 0f)
        drawRect(brush)
    }
}

private fun DrawScope.hands(b: WaveClock, pictures: List<ImageBitmap>) = withTransform({
    translate(LEFT, HEIGHT + 6)
    rotate(((if (b.shot >= 0) 0.02f else 0.0058f * b.push) + b.shake * 0.003f) * 57.29578f, Offset.Zero)
    translate(b.push + b.jolt, b.shake * 0.5f - PALM_Y - 6)
    scale(864 * SIZE / pictures[0].width, 1152 * SIZE / pictures[0].height, Offset.Zero)
}) {
    fun show(p: ImageBitmap, alpha: Float) = drawImage(p, dstSize = IntSize(p.width, p.height), alpha = alpha.coerceIn(0f, 1f), filterQuality = FilterQuality.Medium)
    show(pictures[0], 1f)
    // Over them the same hands in the light of what they hold.
    show(pictures[1], b.live * (0.84f + 0.1f * sin(b.clock * 37) + 0.12f * b.arcs * sin(b.clock * 83)))
}

/** Always the same number for the same question, from 0 to 1. */
private fun some(i: Int, k: Int): Float = (sin(i * 127.1 + k * 311.7) * 43758.5453).let { (it - floor(it)).toFloat() }

/** A soft spot of light or steam, without any edge. */
private fun DrawScope.puff(x: Float, y: Float, r: Float, color: Color, a: Float) {
    if (r <= 0.2f || a <= 0.01f) return
    drawCircle(Brush.radialGradient(0f to color.copy(alpha = a), 0.45f to color.copy(alpha = a * 0.5f), 1f to color.copy(alpha = 0f), center = Offset(x, y), radius = r), r, Offset(x, y))
}

private val Blue = Color(0xFF3D9BFF)
private val Sky = Color(0xFF7FD4FF)

private fun DrawScope.sparks(b: WaveClock, wide: Float, night: Boolean) {
    val tip = wide - OTHER - 36
    if (b.shot > WaveClock.FLIGHT) for (i in 0 until 12) {
        // Thrown off by the head, and left behind along its sides.
        val q = (b.flow / (0.6f + 0.4f * some(i, 6)) + some(i, 7)) % 1f
        val side = if (i % 2 == 1) 1 else -1
        puff(tip - 4 - q * (34 + 40 * some(i, 8)), HEIGHT + side * (b.half * (0.5f + 1.15f * sqrt(q)) + 6 * some(i, 9)), 2.3f * (1 - q) + 0.7f, if (night) Color(0xFF96DCFF) else Color(0xFF288CFF), 0.95f * (1 - q) * b.life * (1 - b.cut))
    }
    if (b.end < 0) return
    puff(wide - OTHER, HEIGHT, 40 + 75 * min(1f, b.end / 0.7f), Color(0xFF5AB9FF), 0.55f * max(0f, 1 - b.end / 0.7f) * min(1f, b.end * 9))
    // Steam from the palms.
    for (i in 0 until 18) {
        val s = b.end - 0.25f - i * 0.055f
        val q = s / 1.6f
        if (s < 0 || q > 1) continue
        puff(b.x - 24 + some(i, 1) * 36 + sin(i * 1.9f + s * 3) * (2 + 8 * q), b.y + (some(i, 2) - 0.5f) * 50 - s * 40, 7 + 17 * q, if (night) Color(0xFFC8D8D0) else Color(0xFF78867F), 0.5f * (1 - q) * min(1f, s * 6))
    }
    // And some stars where it arrived.
    val star = Path()
    for (i in 0 until 14) {
        val q = b.end - 0.15f - some(i, 3) * 0.6f
        if (q < 0 || q > 1) continue
        val a = some(i, 4) * 6.283f
        val r = 42 + 30 * q
        val z = 5.5f * sin(q * 3.1416f)
        val (x, y) = wide - OTHER + cos(a) * r to HEIGHT + sin(a) * r
        puff(x, y, z * 1.8f, Color(0xFF46A5FF), 0.5f)
        for (k in 0 until 8) {
            val d = if (k % 2 == 1) z * 0.24f else z
            val e = k * 0.7854f
            if (k == 0) star.moveTo(x + cos(e) * d, y + sin(e) * d) else star.lineTo(x + cos(e) * d, y + sin(e) * d)
        }
        star.close()
    }
    drawPath(star, if (night) Color(0xFFDFF5FF) else Blue)
}

private val Bands = listOf(1.35f to Blue.copy(alpha = 0.16f), 1.12f to Blue.copy(alpha = 0.3f), 0.94f to Color(0xFF1F6FE5), 0.8f to Blue, 0.6f to Sky, 0.38f to Color.White)

private fun smooth(a: Float, z: Float, x: Float) = ((x - a) / (z - a)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/** For phones before Android 13, and for slow ones: the same shapes, plain. */
private fun DrawScope.plain(b: WaveClock, wide: Float) {
    val (tip, tail) = b.tip(wide) to b.tail(wide)
    val (half, x0, y0) = Triple(b.half, b.x, b.y)
    val nose = half * 1.95f
    val path = Path()
    if (b.shot >= 0) for ((part, color) in Bands) {
        fun high(x: Float): Float {
            val back = tip - x
            val h = if (back < nose) half * 1.62f * (max(0f, back) / nose).pow(0.44f) else half * (1.62f - 0.64f * smooth(nose, nose * 3, back))
            return h * part * b.life * (if (tail > 0) smooth(tail, tail + half * 2.6f, x) else 1f) * (1 + 0.05f * sin(x * 0.07f - b.flow * 9) + 0.04f * sin(x * 0.16f - b.flow * 17))
        }
        path.rewind()
        val from = max(x0, tail)
        path.moveTo(from, y0)
        var x = from
        while (x < tip) { path.lineTo(x, y0 - high(x)); x += 3 }
        path.lineTo(tip, y0)
        x = tip
        while (x > from) { path.lineTo(x, y0 + high(x)); x -= 3 }
        path.close()
        drawPath(path, color)
    }
    if (b.ball < 0.6f) return
    puff(x0, y0, b.ball * 2.3f, Blue, 0.7f)
    drawCircle(Brush.radialGradient(0f to Color.White, 0.4f to Color(0xFFD8F5FF), 0.7f to Sky, 0.9f to Blue, 1f to Blue.copy(alpha = 0f), center = Offset(x0, y0), radius = b.ball), b.ball, Offset(x0, y0))
    val now = (b.clock * 12).toInt()
    path.rewind()
    for (i in 0 until 5) {
        if (some(now, i) > b.arcs) continue
        var a = some(now, i + 9) * 6.283f
        var r = b.ball * 0.9f
        for (k in 0 until 6) {
            if (k == 0) path.moveTo(x0 + cos(a) * r, y0 + sin(a) * r) else path.lineTo(x0 + cos(a) * r, y0 + sin(a) * r)
            r += 4 + 5 * some(now, i * 7 + k)
            a += (some(now, i * 5 + k + 20) - 0.5f) * 0.7f
        }
    }
    for ((w, color) in listOf(2.6f to Blue, 1.1f to Color.White)) drawPath(path, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
