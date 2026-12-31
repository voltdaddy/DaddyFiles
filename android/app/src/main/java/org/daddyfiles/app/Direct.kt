package org.daddyfiles.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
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
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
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

    val permissions: List<String> = listOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION)

    /** A new one each time the app starts, because everybody near can read it. */
    private val password = letters(10).lowercase()

    /** The network of another phone that this one is in now. */
    var into by mutableStateOf<String?>(null)
        private set
    var joining by mutableStateOf(false)
        private set

    /**
     * `sending`: this phone sends to a PC that already knows it. `targets`: whom the network is meant for.
     *
     * A hotspot gets a new name from some phones every time. So it is used only when a known device is near that can
     * be told the name. A Wi-Fi Direct group keeps its name, and a PC finds it again without anybody typing.
     */
    fun start(context: Context, sending: Boolean, forNow: Boolean = false, targets: List<String> = emptyList()) {
        meant = targets
        // It is there already. Others may be meant now.
        on?.let { return tellNear(context.applicationContext, it) }
        if (state is Starting) return
        if (forNow) endWhenIdle(5)
        state = Starting
        val app = context.applicationContext
        running = scope.launch {
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wifi.isWifiEnabled) return@launch fail("Turn on Wi-Fi first. It need not be connected to anything.")
            // The same every time, so that a PC that was here once finds its way back by itself.
            val kept = app.getSharedPreferences("direct", Context.MODE_PRIVATE)
            val network = kept.getString("network", null) ?: "DIRECT-DF-" + letters(4)
            kept.edit().putString("network", network).remove("password").apply()
            if (sending && (meant.isNotEmpty() || Model.devices.any { it.near && it.known }) && Build.VERSION.SDK_INT >= 36 && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 && ownHotspot(app, wifi, network, password)) return@launch

            val m = manager ?: app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return@launch fail("This phone cannot connect directly.")
            manager = m
            val ch = channel ?: m.initialize(app, Looper.getMainLooper()) { channel = null } ?: return@launch fail("Wi-Fi Direct does not answer. Turn Wi-Fi off and on.")
            channel = ch
            // Left over from another time, or from another app.
            act { m.removeGroup(ch, it) }
            fun config(band: Int, mhz: Int = 0) = WifiP2pConfig.Builder().setNetworkName(network).setPassphrase(password).apply { if (mhz > 0) setGroupOperatingFrequency(mhz) else setGroupOperatingBand(band) }.enablePersistentMode(false).build()
            // On the channel of the router first. Android chooses any, and a phone on two channels at once has to jump between them.
            val same = routerChannel(wifi)
            var error: Int? = if (same > 0) act { m.createGroup(ch, config(0, same), it) } else WifiP2pManager.ERROR
            Log.i("DaddyFiles", "own network at $same: ${error ?: "yes"}")
            if (error != null) error = act { m.createGroup(ch, config(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ), it) }
            if (error == WifiP2pManager.BUSY) {
                delay(1200)
                error = act { m.createGroup(ch, config(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ), it) }
            }
            // Slower, but better than nothing: some countries and phones do not allow 5 GHz here.
            if (error != null) error = act { m.createGroup(ch, config(WifiP2pConfig.GROUP_OWNER_BAND_AUTO), it) }
            blocked = error != null && phoneHotspot()
            if (blocked) return@launch fail("Mobile Hotspot is on, and this phone can make only one network at a time. Turn it off, then it goes on by itself.")
            if (error != null) return@launch fail(if (error == WifiP2pManager.P2P_UNSUPPORTED) "This phone cannot connect directly." else "Android could not make a connection. Turn Wi-Fi off and on, then try again.")
            var missed = 0
            while (missed < 8) {
                val group = withTimeoutOrNull(2000) { suspendCancellableCoroutine { c -> m.requestGroupInfo(ch) { g: WifiP2pGroup? -> if (c.isActive) c.resume(g) } } }
                if (group != null && group.isGroupOwner && group.networkName == network) {
                    missed = 0
                    val first = on == null
                    state = On(network, password, group.frequency, group.clientList.size)
                    if (first) announce(app)
                } else {
                    missed++
                }
                delay(if (state is On) 1000 else 250)
            }
            fail("The direct link ended.")
        }
    }

    /**
     * The channel of the router that this phone is connected to, in MHz, if it is one of those that our own network can use as well; else 0.
     * Measured with an S25: 81 to 87 MB/s when both are on one channel, 31 to 37 when they are not.
     */
    private fun routerChannel(wifi: WifiManager): Int {
        @Suppress("DEPRECATION") // The newer way tells it only a moment later.
        val mhz = runCatching { wifi.connectionInfo?.frequency }.getOrNull() ?: 0
        return if (mhz in 5170..5895) mhz else 0
    }

    private var ending: Job? = null

    /** It ends by itself when nothing has needed it for `times` five seconds. */
    fun endWhenIdle(times: Int) {
        ending?.cancel()
        ending = scope.launch { waitForTheEnd(times) }
    }

    private suspend fun waitForTheEnd(times: Int) {
        var idle = 0
        var alone = 0
        // Two radios' worth of work slows the router's Wi-Fi, so a link that nobody joins does not stay.
        while (idle < times && alone < 14) {
            delay(5000)
            if (state is Off || state is Failed) return
            val needed = Reach.open && Model.visible
            idle = if (!needed && Model.active.isEmpty() && Reach.step == null) idle + 1 else 0
            alone = if (!needed && on?.joined == 0) alone + 1 else 0
        }
        if (Reach.open && Model.visible) return
        stop()
    }

    private var meant: List<String> = emptyList()

    private fun announce(context: Context) {
        val s = on ?: return
        TransferService.start(context)
        // Known devices in the same network are told over their encrypted line, everybody near over Bluetooth.
        Model.tell("direct", "network" to s.network, "password" to s.password)
        tellNear(context, s)
    }

    private fun tellNear(context: Context, s: On) = Near.open(context, Model.id, Door(s.network, s.password, s.megahertz), meant)

    // ---- Into the network of another phone ------------------------------------------------

    /** Android lets an app into a network whose name and password it knows without asking anybody. */
    suspend fun join(context: Context, door: Door): Boolean {
        if (into == door.network) return true
        if (joining) return false
        joining = true
        try {
            if (state !is Off) {
                stop()
                delay(700)
            }
            state = Off
            val m = manager ?: context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return false
            manager = m
            val ch = channel ?: m.initialize(context.applicationContext, Looper.getMainLooper()) { channel = null } ?: return false
            channel = ch
            act { m.removeGroup(ch, it) }
            // First on the channel that it named, then wherever it may be.
            for (mhz in listOf(door.megahertz, 0).distinct()) {
                val config = runCatching { WifiP2pConfig.Builder().setNetworkName(door.network).setPassphrase(door.password).enablePersistentMode(false).apply { if (mhz > 0) setGroupOperatingFrequency(mhz) }.build() }.getOrNull() ?: continue
                val error = act { m.connect(ch, config, it) }
                val ok = error == null && withTimeoutOrNull(if (mhz > 0) 9_000 else 16_000) {
                    while (true) {
                        val info = withTimeoutOrNull(1500) { suspendCancellableCoroutine { c -> m.requestConnectionInfo(ch) { i -> if (c.isActive) c.resume(i) } } }
                        if (info != null && info.groupFormed && !info.isGroupOwner) break
                        delay(200)
                    }
                    true
                } == true
                Log.i("DaddyFiles", "into ${door.network} at $mhz: ${if (ok) "in" else "no, $error"}")
                if (ok) {
                    into = door.network
                    TransferService.start(context.applicationContext)
                    // So that both sides hear each other at once in the new network.
                    Model.tell("look_again")
                    stay(m, ch)
                    return true
                }
                act { m.cancelConnect(ch, it) }
                act { m.removeGroup(ch, it) }
            }
            return false
        } finally {
            joining = false
        }
    }

    /** In it for as long as there is something to do, and out again when the other has gone. */
    private fun stay(m: WifiP2pManager, ch: WifiP2pManager.Channel) = scope.launch {
        var idle = 0
        var gone = 0
        while (idle < 8 && gone < 3) {
            delay(2500)
            idle = if (Model.active.isEmpty() && Reach.step == null) idle + 1 else 0
            val info = withTimeoutOrNull(1500) { suspendCancellableCoroutine { c -> m.requestConnectionInfo(ch) { i -> if (c.isActive) c.resume(i) } } }
            gone = if (info?.groupFormed == true) 0 else gone + 1
        }
        act { m.removeGroup(ch, it) }
        into = null
        Model.tell("look_again")
    }

    /** `false` when Android does not want to; then there is still the older way. */
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private suspend fun ownHotspot(app: Context, wifi: WifiManager, network: String, password: String): Boolean {
        val same = routerChannel(wifi).let { if (it > 0) (it - 5000) / 5 else 0 }
        // Not every channel is allowed for a hotspot. Then any other.
        val got = (if (same > 0) openHotspot(app, wifi, network, password, same) else null) ?: openHotspot(app, wifi, network, password, 0) ?: return false
        // Android may have given it another name after all, and not every name can be told over Bluetooth.
        if (meant.isNotEmpty() && got.softApConfiguration.let { !Near.tellable(it.wifiSsid?.bytes?.toString(Charsets.UTF_8).orEmpty(), it.passphrase.orEmpty()) }) {
            Log.w("DaddyFiles", "the hotspot cannot be told over Bluetooth, password of ${got.softApConfiguration.passphrase?.length} letters")
            got.close()
            return false
        }
        hotspot = got
        // Android may have given it another name after all.
        val given = got.softApConfiguration
        val name = given.wifiSsid?.bytes?.toString(Charsets.UTF_8) ?: network
        state = On(name, given.passphrase ?: password, 5000, 0)
        announce(app)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private suspend fun openHotspot(app: Context, wifi: WifiManager, network: String, password: String, channel: Int): WifiManager.LocalOnlyHotspotReservation? {
        return runCatching {
            val config = SoftApConfiguration.Builder().setWifiSsid(WifiSsid.fromBytes(network.toByteArray())).setPassphrase(password, SoftApConfiguration.SECURITY_TYPE_WPA2_PSK)
                .setChannels(SparseIntArray().apply { put(SoftApConfiguration.BAND_5GHZ, channel) }).build()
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
        }.onFailure { Log.i("DaddyFiles", "own hotspot: $it") }.getOrNull()
    }

    /** A network that was left on when the app was ended by force. */
    fun tidy(context: Context) {
        if (state != Off || !permissions.all { granted(context, it) }) return
        val network = context.getSharedPreferences("direct", Context.MODE_PRIVATE).getString("network", null) ?: return
        val m = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return
        val ch = m.initialize(context, Looper.getMainLooper(), null) ?: return
        manager = m
        channel = ch
        m.requestGroupInfo(ch) { g: WifiP2pGroup? -> if (g?.isGroupOwner == true && g.networkName == network && state == Off) m.removeGroup(ch, null) }
    }

    fun stop() {
        running?.cancel()
        manager?.let { _ -> Model.shut() }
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
        Model.shut()
        state = Failed(why)
    }

    /** The hotspot in the settings of the phone was in the way. */
    private var blocked = false

    /** It is off now, so this can be tried again. */
    fun freed(): Boolean = (state is Failed && blocked && !phoneHotspot()).also { if (it) state = Off }

    /** Android does not tell apps whether it is on, but its network can be seen. */
    private fun phoneHotspot() = hotspot == null && runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().any { n -> Regex("(swlan|softap|ap|wlan[1-9]|ap_br_).*").matches(n.name) && n.isUp && n.inetAddresses.asSequence().any { it is Inet4Address } }
    }.getOrDefault(false)

    /** Whether this address is in the hotspot that this phone makes, and not in the Wi-Fi that it is in itself. */
    fun inHotspot(context: Context, address: String): Boolean {
        if (hotspot == null) return false
        val ip = runCatching { InetAddress.getByName(address.substringBeforeLast(':')) }.getOrNull() ?: return false
        val m = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return m.allNetworks.none { n -> m.getLinkProperties(n)?.let { l -> l.interfaceName?.startsWith("wlan") == true && l.routes.any { !it.isDefaultRoute && it.matches(ip) } } == true }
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
