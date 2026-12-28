package org.daddyfiles.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiSsid
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import android.util.SparseIntArray
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import kotlin.coroutines.resume

/**
 * A Wi-Fi network that this phone makes itself, on 5 GHz, without a router.
 * A PC joins it like any other network. The phone stays on its own Wi-Fi at the same time.
 *
 * There are two ways, and each is fast in one direction only. Measured between an S25 and a PC with an Intel AX200,
 * in megabytes a second: a hotspot without internet sends 75 and receives 50, a Wi-Fi Direct group sends 24 and
 * receives 80. Apps can choose the band of a hotspot from Android 16 (36.1) on.
 */
@SuppressLint("MissingPermission") // Asked for by the button that starts this.
object Direct {
    sealed interface State
    data object Off : State
    data object Starting : State
    data class On(val network: String, val password: String, val megahertz: Int, val joined: Int) : State
    data class Failed(val why: String) : State

    var state by mutableStateOf<State>(Off)
        private set
    val on get() = state as? On

    private val scope = MainScope()
    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var running: Job? = null
    private var hotspot: WifiManager.LocalOnlyHotspotReservation? = null

    fun permission(): String = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

    /**
     * `sending`: this phone is about to send.
     *
     * A hotspot gets a new name from some phones every time. So it is used only when a known device is near that can
     * be told the name. A Wi-Fi Direct group keeps its name, and a PC finds it again without anybody typing.
     */
    fun start(context: Context, sending: Boolean, forNow: Boolean = false) {
        if (state is Starting || state is On) return
        if (forNow) endAfterwards()
        state = Starting
        val app = context.applicationContext
        running = scope.launch {
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wifi.isWifiEnabled) return@launch fail("Turn on Wi-Fi first. It need not be connected to anything.")
            // The same every time, so that a PC that was here once finds its way back by itself.
            val kept = app.getSharedPreferences("direct", Context.MODE_PRIVATE)
            val network = kept.getString("network", null) ?: "DIRECT-DF-" + letters(4)
            val password = kept.getString("password", null) ?: letters(10).lowercase()
            kept.edit().putString("network", network).putString("password", password).apply()
            if (sending && Model.devices.any { it.near && it.known } && Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 && ownHotspot(app, wifi, network, password)) return@launch

            val m = manager ?: app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return@launch fail("This phone cannot make a direct link.")
            manager = m
            val ch = channel ?: m.initialize(app, Looper.getMainLooper()) { channel = null } ?: return@launch fail("Wi-Fi Direct does not answer. Turn Wi-Fi off and on.")
            channel = ch
            // Left over from another time, or from another app.
            act { m.removeGroup(ch, it) }
            fun config(band: Int) = WifiP2pConfig.Builder().setNetworkName(network).setPassphrase(password).setGroupOperatingBand(band).enablePersistentMode(false).build()
            var error = act { m.createGroup(ch, config(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ), it) }
            if (error == WifiP2pManager.BUSY) {
                delay(1200)
                error = act { m.createGroup(ch, config(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ), it) }
            }
            // Slower, but better than nothing: some countries and phones do not allow 5 GHz here.
            if (error != null) error = act { m.createGroup(ch, config(WifiP2pConfig.GROUP_OWNER_BAND_AUTO), it) }
            if (error != null) return@launch fail(if (error == WifiP2pManager.P2P_UNSUPPORTED) "This phone cannot make a direct link." else "Android could not make the direct link. Turn Wi-Fi off and on, then try again.")
            var missed = 0
            while (missed < 8) {
                val group = withTimeoutOrNull(2000) { suspendCancellableCoroutine { c -> m.requestGroupInfo(ch) { g: WifiP2pGroup? -> if (c.isActive) c.resume(g) } } }
                if (group != null && group.isGroupOwner && group.networkName == network) {
                    missed = 0
                    val first = on == null
                    state = On(network, password, group.frequency, group.clientList.size)
                    if (first) announce(app, network, password)
                } else {
                    missed++
                }
                delay(if (state is On) 1000 else 250)
            }
            fail("The direct link ended.")
        }
    }

    /** Made only for the files that are on their way: it ends by itself when they are over. */
    private fun endAfterwards() = scope.launch {
        var idle = 0
        var alone = 0
        // Two radios' worth of work slows the router's Wi-Fi, so a link that nobody joins does not stay.
        while (idle < 5 && alone < 24) {
            delay(5000)
            if (state is Off || state is Failed) return@launch
            idle = if (Model.active.isEmpty()) idle + 1 else 0
            alone = if (on?.joined == 0) alone + 1 else 0
        }
        stop()
    }

    private fun announce(context: Context, network: String, password: String) {
        TransferService.start(context)
        // Known devices nearby are told how to get in. Nobody else is.
        Model.tell("direct", "network" to network, "password" to password)
    }

    /** `false` when Android does not want to; then there is still the older way. */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private suspend fun ownHotspot(app: Context, wifi: WifiManager, network: String, password: String): Boolean {
        val got = runCatching {
            val config = SoftApConfiguration.Builder().setWifiSsid(WifiSsid.fromBytes(network.toByteArray())).setPassphrase(password, SoftApConfiguration.SECURITY_TYPE_WPA2_PSK)
                .setChannels(SparseIntArray().apply { put(SoftApConfiguration.BAND_5GHZ, 0) }).build()
            withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine { c ->
                    wifi.startLocalOnlyHotspotWithConfiguration(config, app.mainExecutor, object : WifiManager.LocalOnlyHotspotCallback() {
                        override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) = if (c.isActive) c.resume(reservation) else reservation.close()
                        override fun onFailed(reason: Int) {
                            Log.i("DaddyFiles", "own hotspot refused: $reason")
                            if (c.isActive) c.resume(null)
                        }
                        override fun onStopped() {
                            if (hotspot == null) return
                            hotspot = null
                            fail("The direct link ended.")
                        }
                    })
                }
            }
        }.onFailure { Log.i("DaddyFiles", "own hotspot: $it") }.getOrNull() ?: return false
        hotspot = got
        // Android may have given it another name after all.
        val given = got.softApConfiguration
        val name = given.wifiSsid?.bytes?.toString(Charsets.UTF_8) ?: network
        state = On(name, given.passphrase ?: password, 5000, 0)
        announce(app, name, given.passphrase ?: password)
        return true
    }

    /** A network that was left on when the app was ended by force. */
    fun tidy(context: Context) {
        if (state != Off || !granted(context, permission())) return
        val network = context.getSharedPreferences("direct", Context.MODE_PRIVATE).getString("network", null) ?: return
        val m = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return
        val ch = m.initialize(context, Looper.getMainLooper(), null) ?: return
        manager = m
        channel = ch
        m.requestGroupInfo(ch) { g: WifiP2pGroup? -> if (g?.isGroupOwner == true && g.networkName == network && state == Off) m.removeGroup(ch, null) }
    }

    fun stop() {
        running?.cancel()
        hotspot?.let { h ->
            hotspot = null
            Model.tell("direct")
            state = Off
            scope.launch {
                delay(500)
                h.close()
            }
            return
        }
        val (m, ch) = (manager ?: return) to (channel ?: return)
        Model.tell("direct")
        state = Off
        scope.launch {
            // The goodbye still goes over the network that is about to end.
            delay(500)
            if (state != Off) return@launch
            m.removeGroup(ch, null)
        }
    }

    private fun fail(why: String) {
        if (on != null) Model.tell("direct")
        state = Failed(why)
    }

    /** `null` when it worked, else the reason that Android gives. */
    private suspend fun act(what: (WifiP2pManager.ActionListener) -> Unit): Int? = withTimeoutOrNull(8000) {
        suspendCancellableCoroutine { c ->
            what(object : WifiP2pManager.ActionListener {
                override fun onSuccess() = c.resume(-1)
                override fun onFailure(reason: Int) = c.resume(reason)
            })
        }
    }.let { if (it == -1) null else it ?: WifiP2pManager.ERROR }

    /** Without letters and digits that look alike, because someone may have to type them. */
    private fun letters(n: Int): String {
        val from = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val random = SecureRandom()
        return String(CharArray(n) { from[random.nextInt(from.length)] })
    }
}
