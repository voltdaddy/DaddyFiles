package org.daddyfiles.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** What is in the USB socket: nothing (or only a charger), a computer, or a computer that this phone is a network for. */
private enum class Plug { None, Computer, Network }

private const val USB_STATE = "android.hardware.usb.action.USB_STATE"

private fun plug(state: Intent?): Plug = when {
    state == null || !state.getBooleanExtra("connected", false) -> Plug.None
    state.getBooleanExtra("rndis", false) || state.getBooleanExtra("ncm", false) -> Plug.Network
    else -> Plug.Computer
}

@Composable
private fun rememberPlug(): Plug {
    val context = LocalContext.current
    // Android keeps the last news of this kind, so the first look already knows it.
    var now by remember { mutableStateOf(plug(context.registerReceiver(null, IntentFilter(USB_STATE)))) }
    DisposableEffect(Unit) {
        val watch = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                now = plug(intent)
            }
        }
        context.registerReceiver(watch, IntentFilter(USB_STATE))
        onDispose { context.unregisterReceiver(watch) }
    }
    return if (Model.usbOn) Plug.Network else now
}

/** Android lets no app switch USB tethering on by itself, so this opens the page with the switch. */
private fun openTethering(context: Context) {
    val ways = listOf(Intent("android.settings.TETHER_SETTINGS"), Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.TetherSettings")), Intent(Settings.ACTION_WIRELESS_SETTINGS))
    if (ways.none { runCatching { context.startActivity(it) }.isSuccess }) Model.note = "Search for “USB tethering” in the settings of this phone"
}

/** The word at the top right of the pages for sending and receiving. */
@Composable
fun UsbButton(onClick: () -> Unit) = Box(Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 6.dp), Alignment.Center) {
    Box(Modifier.clip(CircleShape).background(Color(0x2EFFFFFF)).padding(horizontal = 16.dp, vertical = 7.dp)) { Say("USB", size = 15.sp, color = Color.White, weight = FontWeight.SemiBold) }
}

/** Only the PC at the other end of the cable. Whoever comes here has chosen the cable, so nothing here looks for another way. */
@Composable
fun UsbPage(sending: Boolean, onBack: () -> Unit, onSent: () -> Unit = {}) {
    val context = LocalContext.current
    val plug = rememberPlug()
    val pc = Model.cabled.firstOrNull()
    LaunchedEffect(plug, pc == null) {
        while (plug == Plug.Network && pc == null) {
            Model.tell("look_again")
            delay(1500)
        }
    }
    Column(Modifier.fillMaxSize().background(c.body)) {
        TopBar(if (sending) "Send via USB" else "Receive via USB", Icons.Back, "Back", onBack)
        Page(last = !sending) {
            if (sending) Model.chosen.values.let { chosen -> Say("${plural(chosen.size, "item")}${chosen.sumOf { it.size }.let { if (it > 0) ", " + size(it) else "" }}", color = c.dim, align = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
            Wire(pc.takeIf { plug == Plug.Network }, sending)
            AnimatedContent(if (plug != Plug.Network) plug.ordinal else if (pc == null) 2 else 3, Modifier.fillMaxWidth(), transitionSpec = { softly() }, label = "usb") { step ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                    val (title, text) = when (step) {
                        0 -> "Connect the USB cable" to "Connect this phone to a PC. A USB 3 cable is several times faster than the usual one for charging."
                        1 -> "Turn on USB tethering" to "Android lets only you switch it on. While it is on, the PC also uses the internet of this phone, which can be mobile data."
                        2 -> "Looking for the PC" to "Open DaddyFiles on the PC."
                        else -> "USB connected" to if (sending) "The files go through the cable." else "On the PC choose USB, then ${Model.name}."
                    }
                    Strong(title, size = 21.sp, align = TextAlign.Center)
                    Say(text, color = c.dim, align = TextAlign.Center)
                    if (step == 1) Pill("Open settings", Modifier.padding(top = 10.dp).fillMaxWidth(), true) { openTethering(context) }
                    if (step == 3) Box(Modifier.clip(CircleShape).clickable(role = Role.Button) { openTethering(context) }.heightIn(min = 48.dp).padding(horizontal = 18.dp), Alignment.Center) { Strong("Turn tethering off afterwards", size = 14.sp, color = c.green) }
                }
            }
        }
        if (sending) BottomBar { Pill(if (pc != null) "Send to ${pc.name}" else "No PC yet", Modifier.weight(1f), true, pc != null, Icons.Send, 54.dp) { pc?.let { Model.sendByCable(it, onSent) } } }
    }
}

/** This phone and the PC with the cable between them. Dots run along it in the direction of the files. */
@Composable
private fun Wire(pc: Device?, sending: Boolean) {
    val beat by rememberInfiniteTransition(label = "wire").animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart), label = "beat")
    val (green, line) = c.green to c.line
    Row(Modifier.fillMaxWidth().height(230.dp).semantics(mergeDescendants = true) { contentDescription = if (pc != null) "Connected to ${pc.name}" else "Not connected" }, Arrangement.Center, Alignment.CenterVertically) {
        End("You") { Animal(Model.id, 76.dp) }
        // Only drawn again, never laid out again.
        Canvas(Modifier.width(96.dp).height(110.dp)) {
            val y = 38.dp.toPx()
            if (pc == null) drawLine(line, Offset(4.dp.toPx(), y), Offset(size.width - 4.dp.toPx(), y), 4.dp.toPx(), StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 11.dp.toPx())))
            else {
                drawLine(green.copy(alpha = 0.28f), Offset(0f, y), Offset(size.width, y), 6.dp.toPx())
                for (i in 0 until 3) {
                    val at = ((beat + i / 3f) % 1f).let { if (sending) it else 1 - it }
                    drawCircle(green, 5.dp.toPx() * (1 - 4 * (at - 0.5f) * (at - 0.5f)).coerceIn(0f, 1f), Offset(size.width * at, y))
                }
            }
        }
        End(pc?.let { nameLines(it.name).first() } ?: "PC") { if (pc != null) Animal(pc.key, 76.dp) else Disc(Icons.Pc, 76.dp) }
    }
}

@Composable
private fun End(name: String, picture: @Composable () -> Unit) = Column(Modifier.width(116.dp).height(110.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
    picture()
    Say(name, size = 13.sp, weight = FontWeight.SemiBold, lines = 1, align = TextAlign.Center)
}
