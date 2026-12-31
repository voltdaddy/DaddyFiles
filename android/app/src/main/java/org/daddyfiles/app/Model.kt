package org.daddyfiles.app

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address

enum class Mode { Grid, List, Compact }
/** `Default` is only for apps: a plain list of names and sizes. */
enum class SortBy { Default, Name, Duration, Size, Date }

data class ViewOptions(val mode: Mode, val columns: Int, val by: SortBy, val down: Boolean)

/** Everything the screens show. Changed only on the main thread. */
object Model {
    private lateinit var app: Application
    private val scope: CoroutineScope = MainScope()
    private val prefs by lazy { app.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    val target: File get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DaddyFiles")

    var failure by mutableStateOf<String?>(null)
        private set
    var id by mutableStateOf("")
        private set
    var name by mutableStateOf("")
        private set
    var addresses by mutableStateOf<List<String>>(emptyList())
        private set
    private var found by mutableStateOf<List<Device>>(emptyList())

    /** Everybody: those in the same network, those heard over Bluetooth, and those known from before. */
    val devices: List<Device> by derivedStateOf {
        val around = Near.around.toMap()
        val seen = found.mapNotNull { it.id?.take(Near.LETTERS) }.toSet()
        found.map { d -> around[d.id?.take(Near.LETTERS)]?.let { d.copy(heard = it, phone = it.phone) } ?: d } +
            around.values.filter { it.short !in seen && it.name.isNotBlank() }.sortedBy { it.short }.map { Device(null, it.name, it.phone, "", false, false, it) }
    }
    var peers by mutableStateOf<List<Peer>>(emptyList())
        private set
    var transfers by mutableStateOf<List<Transfer>>(emptyList())
        private set
    var usbOn by mutableStateOf(false)
        private set
    var cabled by mutableStateOf<List<Device>>(emptyList())
        private set
    var history by mutableStateOf<List<Past>>(emptyList())
        private set

    /** A short message at the bottom. */
    var note by mutableStateOf<String?>(null)

    /** `null` follows the phone. */
    var dark by mutableStateOf<Boolean?>(null)
        private set

    val chosen = mutableStateMapOf<String, Item>()
    val views = mutableStateMapOf<Category, ViewOptions>()

    /** How the received files are listed. */
    /** The first page has been seen. */
    var ready by mutableStateOf(true)
        private set

    fun begin() {
        ready = true
        prefs.edit().putBoolean("ready", true).apply()
    }

    var receivedView by mutableStateOf(ViewOptions(Mode.List, 3, SortBy.Date, true))
        private set

    fun choose(items: List<Item>) = items.forEach { i ->
        chosen[i.id] = i
        // What is in a folder is counted meanwhile.
        if (i.folder) scope.launch {
            val bytes = withContext(Dispatchers.IO) { File(i.path).walkTopDown().filter { it.isFile }.sumOf { it.length() } }
            if (chosen.containsKey(i.id)) chosen[i.id] = i.copy(size = bytes)
        }
    }

    fun toggle(i: Item) {
        if (chosen.remove(i.id) == null) choose(listOf(i))
    }

    /** Typed in by hand, while nobody was found. */
    val typed = mutableStateListOf<Device>()

    /** Those that got a yes. The core says so itself a moment later; the screen does not wait for that. */
    private val accepted = mutableStateListOf<String>()
    val asking get() = transfers.firstOrNull { it.state == "asking" && it.key !in accepted }

    /** What the transfers screen is about. */
    val going get() = transfers.filter { (it.state != "asking" || it.key in accepted) && it.key !in dropped }
    val active get() = transfers.filter { !it.ended }

    var visible = false
    private var multicast: WifiManager.MulticastLock? = null

    /**
     * Called when the app is opened, and not when Android starts its process for some reason of its own:
     * a phone that nobody opened the app on must not show itself to others.
     */
    fun start(application: Application) {
        if (this::app.isInitialized) return
        app = application
        if (Report.watch(app)) note = "DaddyFiles ended by itself last time. In the settings you can report it."
        Zoo.open(app)
        ready = prefs.getBoolean("ready", false)
        dark = if (prefs.contains("dark")) prefs.getBoolean("dark", false) else null
        Category.entries.forEach { c ->
            views[c] = kept("$c") ?: usual(c)
        }
        kept("Received")?.let { receivedView = it }
        method = runCatching { Method.valueOf(prefs.getString("method", null)!!) }.getOrDefault(Method.Auto)
        for (direct in listOf(true, false)) prefs.getLong("pace-$direct", 0).let { if (it > 0) paces[direct] = it }
        history = runCatching { JSONArray(historyFile.readText()).objects().map(Past::of) }.getOrDefault(emptyList())
        val given = prefs.getString("name", null) ?: Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
        name = given
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    Core.ask("start", "folder" to File(app.filesDir, "core").path, "target" to target.path, "name" to given, "kind" to "phone")
                    Library.tidyOutbox(app)
                }
                stayInDirectNetworks()
                app.registerReceiver(object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) = if (visible) Near.again(app) else Unit
                }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
                Direct.tidy(app)
                while (true) {
                    look(withContext(Dispatchers.IO) { Snapshot(Core.ask("state")) })
                    delay(if (active.isNotEmpty()) 200 else if (visible) 300 else 2000)
                }
            } catch (e: Exception) {
                failure = e.message ?: "DaddyFiles could not start"
            }
        }
    }

    private fun kept(name: String): ViewOptions? = runCatching {
        val old = prefs.getString("view-$name", null)!!.split(" ")
        ViewOptions(Mode.valueOf(old[0]), old[1].toInt(), SortBy.valueOf(old[2]), old[3] == "true")
    }.getOrNull()

    private fun keep(name: String, v: ViewOptions) = prefs.edit().putString("view-$name", "${v.mode} ${v.columns} ${v.by} ${v.down}").apply()

    private fun usual(c: Category) = when (c) {
        Category.Apps -> ViewOptions(Mode.List, 4, SortBy.Default, false)
        Category.Photos -> ViewOptions(Mode.Grid, 3, SortBy.Date, true)
        Category.Videos -> ViewOptions(Mode.Grid, 2, SortBy.Date, true)
        else -> ViewOptions(Mode.List, 3, SortBy.Date, true)
    }

    private fun look(s: Snapshot) {
        val other = id != s.id || name != s.name
        id = s.id
        name = s.name
        if (other && visible) Near.call(app, id, name)
        addresses = s.addresses
        peers = s.peers
        found = s.devices
        usbOn = s.usbOn
        cabled = s.cabled
        transfers = s.transfers
        s.transfers.forEach(::measure)
        s.transfers.forEach { if (it.state == "done" && noted.add(it.key)) remember(it) }
        Reach.improve(app, s.transfers, s.offers)
        if (active.any { it.state != "asking" }) TransferService.start(app)
    }

    // ---- What the buttons do -------------------------------------------

    private fun run(then: () -> Unit = {}, work: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { work() }
                look(withContext(Dispatchers.IO) { Snapshot(Core.ask("state")) })
                then()
            } catch (e: Exception) {
                note = e.message
            }
        }
    }

    /** First the way there, if there is none yet, then the files. */
    fun send(to: List<Device>, then: () -> Unit) {
        val how = method
        Reach.send(app, to, chosen.values.sumOf { it.size }, how) { ready -> deliver(ready, then, stay = how == Method.Router) }
    }

    /** How the files go. Kept, and always written above the button for sending. */
    var method by mutableStateOf(Method.Auto)
        private set

    fun choose(m: Method) {
        method = m
        prefs.edit().putString("method", m.name).apply()
    }

    /** Bytes a second, as measured the last time over the direct link or over the router; 0 when that has not been yet. */
    fun pace(direct: Boolean): Long = paces[direct] ?: 0
    private val paces = mutableStateMapOf<Boolean, Long>()

    /** Which ways each transfer has taken. One that changed on the way says nothing about either. */
    private val ways = HashMap<String, MutableSet<Boolean>>()

    private fun measure(t: Transfer) {
        if (t.cable || t.address == null) return
        if (t.state == "moving" && t.speed > 0) ways.getOrPut(t.key) { HashSet() } += Reach.direct(t.address) || Direct.inHotspot(app, t.address)
        if (t.state != "done" || t.total < 100_000_000 || t.average <= 0) return
        val direct = ways.remove(t.key)?.singleOrNull() ?: return
        // A single bad day does not count for everything.
        val next = paces[direct]?.let { (it + t.average) / 2 } ?: t.average
        paces[direct] = next
        prefs.edit().putLong("pace-$direct", next).apply()
    }

    fun sendByCable(to: Device, then: () -> Unit) = deliver(listOf(to), then, true)

    /** To a phone whose code the camera has just read. It is certainly that one, so no numbers have to be compared. */
    fun sendScanned(to: Invite, then: () -> Unit) {
        val here = devices.firstOrNull { it.id == to.id && it.near }
        val door = if (to.network.isEmpty()) null else Door(to.network, to.password, to.megahertz)
        val device = Device(to.id, to.name, true, here?.address ?: to.address, here != null || door == null, peers.any { it.id == to.id }, Heard(to.id.take(Near.LETTERS), to.name, true, 0f, door))
        // Whoever scans wants to be connected. The router only when both are in it already.
        val how = if (method == Method.Router && here != null) Method.Router else Method.Auto
        Reach.send(app, listOf(device), chosen.values.sumOf { it.size }, how) { ready -> deliver(ready, then, scanned = true, stay = how == Method.Router) }
    }

    private fun deliver(to: List<Device>, then: () -> Unit, cable: Boolean = false, scanned: Boolean = false, stay: Boolean = false) {
        val items = chosen.values.toList()
        val over = finished()
        run(then = {
            chosen.clear()
            then()
        }) {
            val picks = JSONArray()
            fun add(path: String, name: String? = null) = picks.put(JSONObject().put("path", path).put("name", name ?: JSONObject.NULL))
            items.filter { it.category != Category.Contacts }.forEach { i ->
                if (i.category == Category.Apps) {
                    val app = i.name.map { if (it in "/\\:*?\"<>|") '_' else it }.joinToString("")
                    if (i.parts.size == 1) add(i.parts[0], "$app.apk") else i.parts.forEach { add(it, "$app/${File(it).name}") }
                } else {
                    add(i.path, i.name)
                }
            }
            items.filter { it.category == Category.Contacts }.takeIf { it.isNotEmpty() }?.let { add(Library.cards(app, it).path) }
            val targets = JSONArray()
            to.forEach { targets.put(JSONObject().put("name", it.name).put("address", it.address).put("id", it.id ?: JSONObject.NULL).put("cable", cable).put("scanned", scanned).put("stay", stay)) }
            over.forEach { Core.ask("forget", "key" to it) }
            val answer = Core.ask("send", "picks" to picks, "targets" to targets)
            val left = answer.getJSONArray("left_out")
            if (left.length() > 0) scope.launch { note = "Left out: " + left.getString(0) + if (left.length() > 1) ", and ${left.length() - 1} more" else "" }
        }
    }

    /** Those that ended well and were left without “Done”. When something new begins they go, or the page would count them as well. */
    private fun finished() = transfers.filter { it.state == "done" && it.failed.isEmpty() }.map { it.key }.also { dropped += it }
    private val dropped = mutableStateListOf<String>()

    fun answer(t: Transfer, yes: Boolean, always: Boolean = false) {
        if (yes && t.key !in accepted) accepted += t.key
        if (yes) finished().forEach { tell("forget", "key" to it) }
        tellAnswer(t, yes, always)
    }

    private fun tellAnswer(t: Transfer, yes: Boolean, always: Boolean) = run {
        try {
            Core.ask("answer", "key" to t.key, "yes" to yes)
        } catch (e: Exception) {
            accepted -= t.key
            throw e
        }
        if (yes && always) {
            // The device becomes known a moment after the answer.
            repeat(20) {
                Thread.sleep(50)
                val peer = Core.ask("state").getJSONArray("transfers").objects().firstOrNull { it.getString("key") == t.key }?.text("peer")
                if (peer != null && runCatching { Core.ask("auto_accept", "id" to peer, "on" to true) }.isSuccess) return@run
            }
        }
    }

    /** Our own network has ended, so nobody is told about it any more. */
    fun shut() = Near.shut(app)

    /** For things that nobody waits for. */
    fun tell(what: String, vararg args: Pair<String, Any?>) {
        scope.launch(Dispatchers.IO) { runCatching { Core.ask(what, *args) } }
    }

    fun pause(t: Transfer, on: Boolean) = run { Core.ask("pause", "key" to t.key, "on" to on) }
    fun cancel(t: Transfer) = run { Core.ask("cancel", "key" to t.key) }
    fun carryOn(t: Transfer) = run { Core.ask("carry_on", "key" to t.key) }
    fun forget(all: List<Transfer>) = run { all.forEach { Core.ask("forget", "key" to it.key) } }
    fun autoAccept(p: Peer, on: Boolean) = run { Core.ask("auto_accept", "id" to p.id, "on" to on) }
    fun forgetPeer(p: Peer) = run { Core.ask("forget_peer", "id" to p.id) }

    suspend fun files(key: String): List<FileState> = withContext(Dispatchers.IO) { filesOf(key) }

    fun rename(to: String) {
        val clean = to.trim().take(40).ifEmpty { return }
        prefs.edit().putString("name", clean).apply()
        run { Core.ask("name", "name" to clean) }
    }

    fun setDark(on: Boolean) {
        dark = on
        prefs.edit().putBoolean("dark", on).apply()
    }

    fun setView(c: Category, v: ViewOptions) {
        views[c] = v
        keep("$c", v)
    }

    fun showReceived(v: ViewOptions) {
        receivedView = v
        keep("Received", v)
    }

    fun addTyped(address: String) {
        val clean = address.trim().ifEmpty { return }
        if (typed.none { it.address == clean }) typed += Device(null, clean, false, clean, true, false)
    }

    /**
     * In the network of another phone there is no internet, so Android would send everything over mobile data instead.
     * This keeps the app in that network for as long as the phone is in it.
     */
    private fun stayInDirectNetworks() {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        manager.registerNetworkCallback(wifi, object : ConnectivityManager.NetworkCallback() {
            private var bound: Network? = null
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                // Not when Android uses this Wi-Fi anyway, and not on the phone that makes the network: it would lose sight of its guests.
                val usual = manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                if (bound == network || usual || Direct.on != null || link.linkAddresses.none { it.address is Inet4Address }) return
                bound = network
                manager.bindProcessToNetwork(network)
                tell("network_changed")
            }
            override fun onLost(network: Network) {
                if (bound != network) return
                bound = null
                manager.bindProcessToNetwork(null)
                tell("network_changed")
            }
        })
    }

    /** Finding others needs messages that Android normally holds back to save the battery. */
    fun setVisible(on: Boolean, context: Context) {
        visible = on
        if (on) Near.call(app, id, name) else if (active.isEmpty()) Near.quiet()
        Reach.awake(app, on)
        if (on) Update.back(app)
        if (multicast == null) multicast = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("daddyfiles")?.apply { setReferenceCounted(false) }
        runCatching { if (on) multicast?.acquire() else if (active.isEmpty()) multicast?.release() }
    }

    // ---- History -------------------------------------------------------

    private val historyFile by lazy { File(app.filesDir, "history.json") }

    /** Small files begin and end between two looks at the core, so it counts only whether a transfer is in the history already. */
    private val noted = HashSet<String>()

    private fun remember(t: Transfer) {
        history = (listOf(Past.of(t)) + history).take(300)
        saveHistory()
        // So that received pictures appear in the gallery. Only these files, never the whole folder: when Android comes upon
        // a file there that is just arriving, it takes it for somebody else's and hides it from this app.
        if (!t.sending) scope.launch(Dispatchers.IO) {
            runCatching { savedFiles(t.key) { some -> if (some.isNotEmpty()) MediaScannerConnection.scanFile(app, some.map { File(target, it).path }.toTypedArray(), null, null) } }
        }
    }

    fun clearHistory() {
        history = emptyList()
        saveHistory()
    }

    private fun saveHistory() {
        val all = JSONArray()
        history.forEach { all.put(it.json()) }
        val text = all.toString()
        scope.launch(Dispatchers.IO) { runCatching { historyFile.writeText(text) } }
    }
}
