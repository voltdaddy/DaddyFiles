package org.daddyfiles.app

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/** At most two lines of 17 letters. Breaks at a space where there is a good one, and says so when something is missing. */
fun nameLines(name: String, wide: Int = 17): List<String> {
    val all = name.trim()
    if (all.length <= wide) return listOf(all)
    val space = all.lastIndexOf(' ', wide)
    val cut = if (space >= wide / 2) space else wide
    val rest = all.substring(cut).trim()
    return listOf(all.substring(0, cut).trim(), if (rest.length <= wide) rest else rest.take(wide - 3).trim() + "...")
}

/** A place for each device: the nearer it is, the nearer to the middle, and never one upon the other. In dp, from the middle. */
fun places(keys: List<String>, far: List<Float>, width: Float, height: Float, boxWidth: Float, boxHeight: Float, middle: Float): List<Pair<Float, Float>> {
    val (rx, ry) = (width - boxWidth) / 2 to (height - boxHeight) / 2
    val x = FloatArray(keys.size)
    val y = FloatArray(keys.size)
    keys.forEachIndexed { i, k ->
        // The direction means nothing, but it stays the same for the same device.
        val angle = (k.fold(17) { h, ch -> h * 31 + ch.code } and 0xFFFF) / 65536.0 * 2 * Math.PI
        val r = 0.45f + 0.55f * far[i]
        x[i] = (cos(angle) * rx * r).toFloat()
        y[i] = (sin(angle) * ry * r).toFloat()
    }
    repeat(120) { turn ->
        for (i in keys.indices) {
            for (j in -1 until i) {
                // -1 is this phone, in the middle. It does not move.
                val (dx, dy) = if (j < 0) x[i] to y[i] else x[i] - x[j] to y[i] - y[j]
                val needX = (if (j < 0) (boxWidth + middle) / 2 else boxWidth) - abs(dx)
                val needY = (if (j < 0) (boxHeight + middle) / 2 else boxHeight) - abs(dy)
                if (needX <= 0 || needY <= 0) continue
                val share = if (j < 0) 1f else 0.5f
                // The shorter way out, now and then the other one, or three in a corner would block each other.
                if ((needX < needY) == (turn % 5 != 4)) {
                    val push = needX * share * if (dx < 0) -1 else 1
                    x[i] += push
                    if (j >= 0) x[j] = (x[j] - push).coerceIn(-rx, rx)
                } else {
                    val push = needY * share * if (dy < 0) -1 else 1
                    y[i] += push
                    if (j >= 0) y[j] = (y[j] - push).coerceIn(-ry, ry)
                }
            }
            x[i] = x[i].coerceIn(-rx, rx)
            y[i] = y[i].coerceIn(-ry, ry)
        }
    }
    val at = keys.indices.map { x[it] to y[it] }
    // So much may lie upon each other: there is some room around every picture.
    fun laps(a: Pair<Float, Float>, b: Pair<Float, Float>, w: Float, h: Float) = w - abs(a.first - b.first) > LAP && h - abs(a.second - b.second) > LAP
    fun onMiddle(a: Pair<Float, Float>) = laps(a, 0f to 0f, (boxWidth + middle) / 2, (boxHeight + middle) / 2)
    if (at.indices.none { i -> onMiddle(at[i]) || (0 until i).any { laps(at[i], at[it], boxWidth, boxHeight) } }) return at
    // When pushing does not make room for all, everybody goes to the nearest free place of a tidy pattern.
    fun along(r: Float, box: Float): List<Float> {
        val n = (2 * r / (0.9f * box)).toInt() + 1
        return if (n < 2) listOf(0f) else List(n) { -r + 2 * r * it / (n - 1) }
    }
    val free = along(ry, boxHeight).flatMap { b -> along(rx, boxWidth).map { a -> a to b } }.filterNot(::onMiddle).toMutableList()
    if (free.size < at.size) return at
    return at.map { a -> free.minBy { hypot(it.first - a.first, it.second - a.second) }.also(free::remove) }
}

private const val LAP = 11f

/**
 * Known from before and not here now. Not one with the name of somebody who is here: an app that was installed anew has a new
 * identity, and the old one would stand beside it for ever, as if it were a second device.
 */
fun absent(devices: List<Device>) = devices.filter { d -> !d.here && devices.none { it.here && it.name == d.name } }

@Composable
fun Radar(devices: List<Device>, picked: Set<String>, onPick: (Device) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth().height(animateDpAsState(if (devices.size > 5) 470.dp else 410.dp, tween(260, easing = Settling), label = "tall").value), Alignment.Center) {
    val density = LocalDensity.current
    val beat by rememberInfiniteTransition(label = "radar").animateFloat(0f, 1f, infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart), label = "beat")
    val (green, soft) = c.green to c.soft
    // Only drawn again, never laid out again, so it stays smooth while everything else rests.
    Canvas(Modifier.fillMaxSize()) {
        val most = size.minDimension * 0.56f
        val least = 38.dp.toPx()
        for (i in 1..3) drawCircle(soft, least + (most - least) * i / 3f, style = Stroke(1.5.dp.toPx()))
        for (i in 0 until 3) {
            val t = (beat + i / 3f) % 1f
            val fade = (1 - t) * (1 - t)
            drawCircle(green.copy(alpha = 0.16f * fade), least + (most - least) * t)
            drawCircle(green.copy(alpha = 0.65f * fade), least + (most - least) * t, style = Stroke(2.dp.toPx()))
        }
    }
    Column(Modifier.semantics { contentDescription = "This phone, ${Model.name}" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Animal(Model.id, 66.dp, Modifier.border(3.dp, c.card, RoundedCornerShape(20.dp)))
        Say("You", size = 12.sp, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))
    }
    val (boxW, boxH) = 112f to 98f
    val far = devices.map { it.heard?.far ?: 0.55f }
    val at = remember(devices.map { it.key }, far, maxWidth, maxHeight) { places(devices.map { it.key }, far, maxWidth.value, maxHeight.value, boxW, boxH, 74f) }
    devices.forEachIndexed { i, d ->
        key(d.key) {
            val on = d.key in picked
            val target = with(density) { Offset(at[i].first.dp.toPx(), at[i].second.dp.toPx()) }
            val place by animateOffsetAsState(target, spring(0.82f, Spring.StiffnessVeryLow), label = "place")
            val own = remember { (d.key.hashCode() and 0xFF) / 255f }
            // It comes out of the middle, with the wave.
            val appear = remember { Animatable(0f) }
            LaunchedEffect(Unit) { appear.animateTo(1f, spring(0.55f, Spring.StiffnessLow)) }
            // Nearer looks a little larger as well.
            val scale by animateFloatAsState(1.06f - 0.2f * far[i], label = "scale")
            Column(
                Modifier.width(boxW.dp).graphicsLayer {
                    val s = appear.value
                    alpha = s.coerceIn(0f, 1f)
                    // A slow breath, each at its own time.
                    val float = sin((beat + own) * 2 * Math.PI).toFloat() * 3.dp.toPx()
                    translationX = place.x * s
                    translationY = place.y * s + float
                    // The wave lifts whoever it passes.
                    val way = place.getDistance()
                    val (least, most) = 38.dp.toPx() to (maxWidth.toPx() * 0.56f)
                    var lift = 0f
                    for (w in 0 until 3) {
                        val gap = (least + (most - least) * ((beat + w / 3f) % 1f) - way) / 26.dp.toPx()
                        lift += exp(-gap * gap)
                    }
                    scaleX = s * (1 + 0.075f * lift.coerceAtMost(1f))
                    scaleY = scaleX
                }.clickable(remember { MutableInteractionSource() }, null, role = Role.Checkbox) { onPick(d) }.clearAndSetSemantics {
                    selected = on
                    contentDescription = d.name + if (d.phone) ", phone" else ", PC"
                    onClick { onPick(d); true }
                },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
                    Animal(d.key, 60.dp, Modifier.border(if (on) 4.dp else 3.dp, if (on) c.green else c.card, RoundedCornerShape(18.dp)))
                    Box(Modifier.align(Alignment.BottomEnd).offset(6.dp, 5.dp).size(24.dp).clip(CircleShape).background(if (on) c.green else c.card), Alignment.Center) {
                        Sign(if (on) Icons.Check else if (d.phone) Icons.Phone else Icons.Pc, 15.dp, if (on) c.onGreen else c.dim)
                    }
                }
                Column(Modifier.padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    nameLines(d.name).forEach { Say(it, size = 11.5.sp, weight = FontWeight.SemiBold, lines = 1, align = TextAlign.Center) }
                }
            }
        }
    }
}

/** Right above the button that was pressed: what is happening, or why it did not work. */
@Composable
fun Steps() {
    val step = Reach.step
    val last = remember { arrayOfNulls<Reach.Step>(1) }
    if (step != null) last[0] = step
    Coming(step != null) {
        Row(Modifier.fillMaxWidth().background(c.soft).heightIn(min = 62.dp).padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            when (val s = last[0]) {
                is Reach.Going -> {
                    CircularProgressIndicator(Modifier.size(24.dp), c.softInk, 3.dp)
                    Column(Modifier.weight(1f)) {
                        Strong("Connecting to ${s.name}", color = c.softInk, lines = 1)
                        if (s.hint.isNotEmpty()) Say(s.hint, size = 14.sp, color = c.softInk)
                    }
                }
                is Reach.Failed -> Say(s.why, Modifier.weight(1f), color = c.bad)
                null -> {}
            }
        }
    }
}

@Composable
fun SendTo(onBack: () -> Unit, onScan: () -> Unit, onUsb: () -> Unit, onSent: () -> Unit) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf(setOf<String>()) }
    var address by rememberSaveable { mutableStateOf("") }
    val chosen = Model.chosen.values
    val devices = Model.devices + Model.typed
    val here = devices.filter { it.here }
    // More than fit around the middle go into a list below.
    val around = here.take(9)
    val others = here.drop(9) + absent(devices)
    val focus = LocalFocusManager.current
    val need = rememberNeed()
    DisposableEffect(Unit) {
        Near.listen(context)
        onDispose { Near.deaf(context) }
    }
    DisposableEffect(Unit) { onDispose { if (Reach.step is Reach.Failed) Reach.cancel() } }
    BackHandler(Reach.step is Reach.Going) { Reach.cancel() }
    fun pick(d: Device) {
        picked = if (d.key in picked) picked - d.key else picked + d.key
    }
    fun add() {
        focus.clearFocus()
        val clean = address.trim()
        if (clean.isEmpty()) return
        Model.addTyped(clean)
        picked = picked + clean
        address = ""
    }
    Column(Modifier.fillMaxSize().background(c.body)) {
        TopBar("Send to", Icons.Back, "Back", onBack, { ScanButton(onScan); UsbButton(onUsb) })
        Page {
            Say("${plural(chosen.size, "item")}${chosen.sumOf { it.size }.let { if (it > 0) ", " + size(it) else "" }}. Touch one or more devices.", color = c.dim, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Radar(around, picked, ::pick)
            Column {
            Missing(need)
            Coming(here.isEmpty()) { Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
                Strong("Looking for devices", size = 17.sp)
                Say("On the other phone press Receive. On a PC just open DaddyFiles.", size = 14.sp, color = c.dim, align = TextAlign.Center)
            } }
            Coming(others.isNotEmpty()) { Card(Modifier.animateContentSize(tween(240, easing = Settling))) {
                Strong(if (here.size > 9) "More devices" else "Seen before", Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp))
                others.forEach { d ->
                    val on = d.key in picked
                    Row(
                        Modifier.fillMaxWidth().background(if (on) c.soft else Color.Transparent).clickable(role = Role.Checkbox) { pick(d) }.semantics { selected = on }.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Animal(d.key, 44.dp)
                        Column(Modifier.weight(1f)) {
                            Strong(d.name, lines = 1)
                            Hint(if (d.here) "Nearby" else "Not here now", lines = 1)
                        }
                        Tick(on)
                    }
                }
            } }
            }
            Trouble("The device is not here?") {
                Say("Both need DaddyFiles open, with Wi-Fi and Bluetooth on. On the same Wi-Fi you can also type the address that the other one shows.", size = 14.sp, color = c.dim)
                Row(Modifier.padding(top = 2.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Entry(address, { address = it }, "192.168.0.10", Modifier.weight(1f), KeyboardType.Uri, ::add)
                    Pill("Add", enabled = address.isNotBlank(), tall = 48.dp, onClick = ::add)
                }
            }
        }
        val step = Reach.step
        val to = devices.filter { it.key in picked }
        Steps()
        if (step !is Reach.Going) MethodRow(to, chosen.sumOf { it.size })
        BottomBar {
            if (step is Reach.Going) Pill("Cancel", Modifier.weight(1f), tall = 54.dp) { Reach.cancel() }
            else Pill(if (to.size > 1) "Send to ${to.size} devices" else if (to.size == 1) "Send to ${to[0].name}" else "Choose a device", Modifier.weight(1f), true, to.isNotEmpty(), Icons.Send, 54.dp) { Model.send(to, onSent) }
        }
    }
}
