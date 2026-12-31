package org.daddyfiles.app

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Makes the way to another device, so that nobody has to think about networks.
 *
 * Between two phones the one that receives makes the network and the other goes in: Wi-Fi Direct is much faster towards
 * the phone that made it. With a PC it is always the phone that makes the network. Several at once come to the sender.
 * On the same Wi-Fi the files start at once, and change over to the direct link while they are moving.
 */
object Reach {
    sealed interface Step
    data class Going(val name: String, val hint: String = "") : Step
    data class Failed(val why: String) : Step

    /** What the page for sending shows while the way is being made. */
    var step by mutableStateOf<Step?>(null)
        private set

    private val scope = MainScope()
    private var job: Job? = null

    /** The first phone in a Wi-Fi Direct network always has this address. */
    private const val HOST = "192.168.49.1"
    fun direct(address: String?) = address != null && address.startsWith("192.168.49.")

    /** Below this the change costs more time than it saves. */
    const val WORTH = 30_000_000L

    private fun may(context: Context) = Direct.permissions.all { granted(context, it) }

    // ---- Sending ------------------------------------------------------------------

    fun send(app: Application, to: List<Device>, bytes: Long, method: Method, ready: (List<Device>) -> Unit) {
        job?.cancel()
        step = null
        if (method == Method.Router) {
            obstacle(method, to)?.let { step = Failed("$it Choose Auto or Direct.") } ?: ready(to)
            return
        }
        // The usual case on one Wi-Fi needs no preparation at all.
        val door = to.singleOrNull()?.heard?.door?.takeIf { it.target.isEmpty() || Model.id.startsWith(it.target) }
        if (method == Method.Auto && to.all { it.near } && (door == null || bytes < WORTH || !may(app))) return ready(to)
        job = scope.launch {
            try {
                step = Going(to.joinToString(" and ") { it.name })
                val found = way(app, to, door, method == Method.Direct)
                step = null
                if (found.isNotEmpty()) ready(found)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                step = Failed(e.message ?: "The connection did not work")
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        step = null
        Direct.endWhenIdle(0)
    }

    /** `only`: the user wants the direct link and nothing else. */
    private suspend fun way(app: Application, to: List<Device>, door: Door?, only: Boolean): List<Device> {
        if (!may(app)) throw CoreError("Allow nearby devices first. Then DaddyFiles connects by itself.")
        val one = to.singleOrNull()
        if (one != null && door != null) {
            if (Direct.join(app, door)) return listOf(one.copy(address = "$HOST:47820"))
            if (only) throw CoreError("The direct link to ${one.name} did not work. Come closer and try again, or choose Auto.")
            // On the same Wi-Fi there is still the slower way.
            if (one.near) return to
        }
        fun here(d: Device) = d.near && (!only || direct(d.address) || Direct.inHotspot(app, d.address))
        val missing = to.filter { !here(it) }
        if (missing.isEmpty()) return to
        val pc = missing.any { !it.phone }
        // Android has two kinds of networks, and only one of them is fast in this direction. Phones can go only into the other.
        Direct.start(app, missing.none { it.phone }, forNow = true, targets = missing.map { it.key })
        val on = withTimeoutOrNull(20_000) { snapshotFlow { Direct.state }.first { it is Direct.On || it is Direct.Failed } }
        if (on !is Direct.On) throw CoreError((on as? Direct.Failed)?.why ?: "This phone could not make a connection. Turn Wi-Fi off and on.")
        fun there(d: Device) = Model.devices.firstOrNull { it.key == d.key && here(it) }
        val began = System.currentTimeMillis()
        val names = missing.joinToString(" and ") { it.name }
        while (missing.any { there(it) == null }) {
            val waited = System.currentTimeMillis() - began
            if (waited > 5000 && (step as? Going)?.hint == "") step = Going(names, if (pc) (if (only) "On $names, press Connect if it asks." else "On $names, open DaddyFiles.") else "On $names, press Receive.")
            // Those who came do not wait for ever for those who do not.
            if (waited > 60_000 || (waited > 20_000 && missing.any { there(it) != null })) break
            delay(200)
        }
        val came = to.mapNotNull { if (here(it)) it else there(it) }
        if (came.isEmpty()) {
            Direct.stop()
            throw CoreError(if (pc) "$names did not come in. Is DaddyFiles open there, with Bluetooth on?" else "$names did not come in. Press Receive there, then try again.")
        }
        if (came.size < to.size) Model.note = "${to.filter { d -> came.none { it.key == d.key } }.joinToString(" and ") { it.name }} did not come in"
        return came
    }

    // ---- Receiving -----------------------------------------------------------------

    /** The page for receiving is open: this phone makes a network and tells those near how to get in. */
    var open = false
        private set
    private var watch: Job? = null
    private var pages = 0

    /** Two pages want it. One of them comes before the other has gone, so they are counted. */
    fun receive(app: Application, on: Boolean) {
        pages = (pages + if (on) 1 else -1).coerceAtLeast(0)
        if (open == pages > 0) return
        open = on
        watch?.cancel()
        if (!on) {
            Near.deaf(app)
            return Direct.endWhenIdle(2)
        }
        Near.listen(app)
        watch = scope.launch {
            while (true) {
                Direct.freed()
                if (may(app) && !answer(app) && Direct.into == null && !Direct.joining && Direct.state is Direct.Off) Direct.start(app, false)
                delay(400)
            }
        }
    }

    private var refused = ""

    /**
     * Someone who sends to several at once, or whose own network it has to be, calls us in. On the page for receiving
     * anybody may; otherwise only a device whose number was compared before.
     */
    private suspend fun answer(app: Context): Boolean {
        if (Direct.into != null || Direct.joining || step != null) return false
        val from = Near.around.values.firstOrNull { h -> h.door?.target?.let { it.isNotEmpty() && Model.id.startsWith(it) } == true && (open || Model.peers.any { it.id.startsWith(h.short) }) } ?: return false
        val door = from.door ?: return false
        if (door.password == refused) return false
        // Once is enough for one that does not let us in.
        if (!Direct.join(app, door)) refused = door.password
        return true
    }

    private var ears: Job? = null

    /** The app came to the front, or went away. */
    fun awake(app: Application, on: Boolean) {
        Near.wake(app, on)
        ears?.cancel()
        if (on) ears = scope.launch {
            while (true) {
                delay(700)
                if (!open && may(app)) answer(app)
            }
        }
    }

    // ---- Better while it runs ----------------------------------------------------------

    private val slow = HashMap<String, Int>()
    private val tried = HashSet<String>()

    /** Looked at with every news of the core. A transfer through the router goes over to the direct link by itself. */
    fun improve(app: Application, transfers: List<Transfer>, offers: List<Offer>) {
        if (transfers.none { it.state == "moving" } || !may(app)) return
        for (t in transfers) {
            if (t.state != "moving" || t.cable || t.stay || t.key in tried || direct(t.address) || (Direct.on?.joined ?: 0) > 0 || Direct.into != null) continue
            val long = t.speed in 1 until 60_000_000 && (t.total - t.done) / t.speed > 12
            val n = if (long) (slow[t.key] ?: 0) + 1 else 0
            slow[t.key] = n
            if (n < 8) continue
            val other = Model.devices.firstOrNull { it.id == t.peer && it.near } ?: continue
            // Only one of the two makes the network: the phone, and between phones the one that receives.
            if (other.phone && t.sending) continue
            tried += t.key
            if (Direct.on == null) Direct.start(app, t.sending, forNow = true)
        }
        val offer = offers.firstOrNull { o -> o.network.startsWith(Near.DIRECT) && (o.network + o.password) !in tried && transfers.any { it.peer == o.id && !it.ended && it.state != "asking" && !it.cable && !it.stay && !direct(it.address) } } ?: return
        if (Direct.into != null || Direct.joining || Direct.on != null) return
        tried += offer.network + offer.password
        scope.launch {
            // A busy radio does not find a new network, so the files rest for that moment.
            val moving = transfers.filter { it.state == "moving" }
            moving.forEach { Model.tell("pause", "key" to it.key, "on" to true) }
            Direct.join(app, Door(offer.network, offer.password, 0))
            moving.forEach { Model.tell("pause", "key" to it.key, "on" to false) }
        }
    }
}
