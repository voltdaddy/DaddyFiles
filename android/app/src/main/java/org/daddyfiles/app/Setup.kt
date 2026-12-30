package org.daddyfiles.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** Without these the phone can neither find others nor make a connection. Android asks for all of them in one or two questions. */
private fun connecting(): List<String> = Direct.permissions + Near.permissions + if (Build.VERSION.SDK_INT >= 37) listOf(Manifest.permission.ACCESS_LOCAL_NETWORK) else emptyList()

/** Good to have. Nothing waits for them. */
private fun besides(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    if (Build.VERSION.SDK_INT == 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

private fun wifiOff(context: Context) = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled == false

/** The one thing that is missing now, and what to press for it. */
class Need(val title: String, val text: String, val button: String, val fix: () -> Unit)

/** `null` when everything is there. Looks again by itself whenever something changes. */
@Composable
fun rememberNeed(): Need? {
    val context = LocalContext.current
    var turn by remember { mutableIntStateOf(0) }
    var refused by rememberSaveable { mutableStateOf(false) }
    fun again() {
        turn++
        Near.again(context)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        refused = connecting().any { got[it] == false }
        again()
    }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { again() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { turn++ }
    DisposableEffect(Unit) {
        val watch = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                turn++
            }
        }
        context.registerReceiver(watch, IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION).apply { addAction(BluetoothAdapter.ACTION_STATE_CHANGED) })
        onDispose { context.unregisterReceiver(watch) }
    }
    return remember(turn, refused) {
        val missing = connecting().filter { !granted(context, it) }
        when {
            missing.isNotEmpty() && refused -> Need("Nearby devices are not allowed", "Without that DaddyFiles cannot connect. Android lets you change it only in its settings, under Permissions.", "Open settings") {
                refused = false
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
            missing.isNotEmpty() -> Need("Allow nearby devices", "So that DaddyFiles can find others and connect by itself.", "Allow") { ask.launch((missing + besides().filter { !granted(context, it) }).toTypedArray()) }
            wifiOff(context) -> Need("Turn on Wi-Fi", "It need not be connected to anything. The files go straight from one device to the other.", "Turn on Wi-Fi") {
                runCatching { context.startActivity(Intent(Settings.Panel.ACTION_WIFI)) }.onFailure { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            }
            Near.off(context) -> Need("Turn on Bluetooth", "It finds the devices around you. The files themselves go over Wi-Fi.", "Turn on Bluetooth") { bluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            else -> null
        }
    }
}

/** On the pages for sending and receiving, only while something is missing. */
@Composable
fun Missing(need: Need?) {
    val last = remember { arrayOfNulls<Need>(1) }
    if (need != null) last[0] = need
    val n = last[0] ?: return
    Coming(need != null) {
        Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.soft).padding(18.dp), Arrangement.spacedBy(6.dp)) {
            Strong(n.title, size = 17.sp, color = c.softInk)
            Say(n.text, size = 14.sp, color = c.softInk)
            Pill(n.button, Modifier.fillMaxWidth().padding(top = 6.dp), true) { need?.fix?.invoke() }
        }
    }
}

/** The first page ever: everything that connecting needs, in one go, so that nothing asks later. */
@Composable
fun Setup(onDone: () -> Unit) {
    val context = LocalContext.current
    val need = rememberNeed()
    val missing = connecting().any { !granted(context, it) }
    // The signs of the phone at the top are white, as on every other page.
    Column(Modifier.fillMaxSize().background(c.bar).statusBarsPadding().background(c.body).navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // On a small screen this part scrolls, and the buttons below it stay where they can be reached. A little above the middle.
        Box(Modifier.weight(1f).fillMaxWidth(), BiasAlignment(0f, -0.18f)) { Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { listOf("a", "f", "k").forEach { Animal("setup-$it", 64.dp) } }
        Say("Connecting is one touch", Modifier.padding(top = 26.dp), 26.sp, weight = FontWeight.Bold, align = TextAlign.Center)
        Say("DaddyFiles finds the devices around you and makes the connection by itself. For that your phone asks you once.", Modifier.padding(top = 8.dp).widthIn(max = 420.dp), 16.sp, c.dim, align = TextAlign.Center)
        Column(Modifier.padding(top = 26.dp).widthIn(max = 460.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.card).padding(18.dp, 8.dp)) {
            Thing(Icons.Swap, "Wi-Fi and hotspot", "Full speed, without a router", !missing && !wifiOff(context))
            Line()
            Thing(Icons.Search, "Bluetooth", "Finds who is near you", !missing && !Near.off(context))
            Line()
            Thing(Icons.Info, "Notifications", "Show the progress when the app is closed", besides().all { granted(context, it) })
        }
        } }
        Pill(need?.button ?: "Start", Modifier.padding(top = 12.dp).widthIn(max = 460.dp).fillMaxWidth(), true, tall = 56.dp) { need?.fix?.invoke() ?: onDone() }
        // Never a dead end: choosing files and looking around works without it.
        Box(Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onDone).heightIn(min = 48.dp).padding(horizontal = 22.dp), Alignment.Center) { if (need != null) Say("Not now", color = c.dim) }
    }
}

@Composable
private fun Thing(icon: ImageVector, name: String, text: String, ok: Boolean) = Row(Modifier.fillMaxWidth().heightIn(min = 66.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    Disc(icon, 42.dp)
    Column(Modifier.weight(1f)) {
        Strong(name)
        Hint(text)
    }
    if (ok) Tick(true, 24.dp)
}
