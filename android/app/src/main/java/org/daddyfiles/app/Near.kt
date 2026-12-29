package org.daddyfiles.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The way into a network that a phone makes. `target` is empty for everybody, else the first letters of whom it is meant for. */
data class Door(val network: String, val password: String, val megahertz: Int, val target: String = "")

/** Somebody who was heard over Bluetooth. `short` is the first half of the device's id. */
data class Heard(val short: String, val name: String, val phone: Boolean, val far: Float, val door: Door?)

/**
 * Finds others without any network, and says how far away they are.
 *
 * Every open app calls out softly over Bluetooth who it is. A device that makes a Wi-Fi network also calls out how to
 * get in. Whoever is near can read that, so it opens nothing but the network: what is sent there is encrypted, and
 * strangers still compare their numbers.
 */
@SuppressLint("MissingPermission") // `allowed` is asked before anything happens.
object Near {
    /** Who is here, by `short`. Changed only on the main thread, and only when something is worth showing. */
    val around = mutableStateMapOf<String, Heard>()

    private class Voice(var name: String, var phone: Boolean, var strength: Float, var at: Long, var far: Float)
    private val voices = HashMap<String, Voice>()
    private val doors = HashMap<String, Pair<Door, Long>>()

    val permissions: List<String> = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT) else emptyList()

    /** Before Android 12 scanning needs the location, which is too much to ask for. */
    private fun allowed(context: Context) = permissions.isNotEmpty() && permissions.all { granted(context, it) }

    private fun adapter(context: Context) = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Bluetooth is there but switched off. */
    fun off(context: Context) = permissions.isNotEmpty() && adapter(context)?.isEnabled == false

    // ---- Calling ---------------------------------------------------------------

    private class Call : AdvertiseCallback()
    private val scope = MainScope()
    private var caller: BluetoothLeAdvertiser? = null
    private val me = Call()
    private var said: List<Byte> = emptyList()
    private val doorCalls = ArrayList<Call>()

    /** Who this is, for as long as the app is open. Asked again with every change of the name. */
    fun call(context: Context, id: String, name: String) {
        if (id.length < LETTERS || !allowed(context)) return
        val out = adapter(context)?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser ?: return
        val words = HELLO + bytes(id.take(LETTERS)) + byteArrayOf(PHONE) + cut(name, 15)
        if (caller != null && said == words.toList()) return
        quiet()
        runCatching {
            out.startAdvertising(settings(AdvertiseSettings.ADVERTISE_MODE_BALANCED), data(words), me)
            caller = out
            said = words.toList()
        }
    }

    fun quiet() {
        runCatching { caller?.stopAdvertising(me) }
        caller = null
        said = emptyList()
    }

    /** The name that Android gives to a hotspot of an app, with four digits behind it. */
    private const val SHARE = "AndroidShare_"

    /** Only so much fits into one call. */
    fun tellable(network: String, password: String) = password.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' } && (isShare(network) && password.length == 15 || network.startsWith(DIRECT) && network.length == DIRECT.length + 4 && password.length == 10)
    private fun isShare(network: String) = network.startsWith(SHARE) && network.length == SHARE.length + 4 && network.takeLast(4).all { it in '0'..'9' }

    /** Tells those near how to get into our network. An empty `targets` means everybody. */
    fun open(context: Context, id: String, door: Door, targets: List<String>) {
        shut(context)
        if (id.length < LETTERS || !allowed(context)) return
        if (!tellable(door.network, door.password)) return
        val network = door.network.takeLast(4)
        val out = adapter(context)?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser ?: return
        // A phone can say only a few things at a time.
        targets.ifEmpty { listOf("") }.take(3).forEach { t ->
            // The password of a hotspot is longer, so the rest is as short as it can be. Only PCs listen for this one: phones cannot go in without asking the user.
            val words = if (isShare(door.network)) SHARED + bytes(id.take(8)) + bytes(t.take(6).padEnd(6, '0')) + bytes(network) + door.password.toByteArray()
            else DOOR + bytes(id.take(8)) + bytes(t.take(8).padEnd(8, '0')) + network.toByteArray() + door.password.toByteArray() + byteArrayOf(channel(door.megahertz))
            val call = Call()
            runCatching { out.startAdvertising(settings(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY), data(words), call) }.onSuccess { doorCalls += call }
        }
    }

    fun shut(context: Context) {
        val out = runCatching { adapter(context)?.bluetoothLeAdvertiser }.getOrNull()
        doorCalls.forEach { runCatching { out?.stopAdvertising(it) } }
        doorCalls.clear()
    }

    private fun settings(mode: Int) = AdvertiseSettings.Builder().setAdvertiseMode(mode).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(false).build()
    private fun data(words: ByteArray) = AdvertiseData.Builder().addManufacturerData(COMPANY, words).build()

    // ---- Listening ---------------------------------------------------------------

    private var listener: BluetoothLeScanner? = null
    private var tidy: Job? = null
    private var wanted = 0

    /** The app is in front. Then it listens a little all the time, so that a known device can call it in. */
    var awake = false
        private set
    private var fully = false

    fun wake(context: Context, on: Boolean) {
        awake = on
        if (on) begin(context) else if (wanted == 0) end()
    }

    private val heard = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            take(result.scanRecord?.getManufacturerSpecificData(COMPANY) ?: return, result.rssi)
        }
    }

    private fun take(b: ByteArray, strength: Int) {
        val now = System.currentTimeMillis()
        if (b.starts(HELLO) && b.size >= HELLO.size + LETTERS / 2) {
            val short = hex(b, HELLO.size, LETTERS / 2)
            if (Model.id.startsWith(short)) return
            // Older versions say only who they are. Then the name comes over the network, if at all.
            val more = HELLO.size + LETTERS / 2
            val name = if (b.size > more + 1) String(b, more + 1, b.size - more - 1, Charsets.UTF_8).filter { !it.isISOControl() } else ""
            val v = voices.getOrPut(short) { Voice(name, false, strength.toFloat(), now, distance(strength.toFloat())) }
            if (b.size > more) v.phone = b[more].toInt() and 1 == 1
            if (name.isNotBlank()) v.name = name
            // One measurement jumps about a lot; many together do not. After a silence it starts anew.
            v.strength = if (now - v.at > 8000) strength.toFloat() else v.strength + (strength - v.strength) * 0.18f
            v.at = now
            // Small changes are not worth moving anything on the screen.
            if (kotlin.math.abs(v.far - distance(v.strength)) > 0.05f) v.far = distance(v.strength)
            show(short)
        } else if (b.starts(DOOR) && b.size == DOOR.size + 23) {
            val at = DOOR.size
            val target = hex(b, at + 4, 4).takeIf { it != "00000000" }.orEmpty()
            val door = Door(DIRECT + String(b, at + 8, 4, Charsets.US_ASCII), String(b, at + 12, 10, Charsets.US_ASCII), megahertz(b[at + 22]), target)
            if (!door.network.all { it.isLetterOrDigit() || it == '-' } || !door.password.all { it.isLetterOrDigit() }) return
            val whose = hex(b, at, 4)
            // What is meant for us counts more than what is meant for others.
            val before = doors[whose]
            if (before != null && now - before.second < 3000 && before.first.target.isNotEmpty() && Model.id.startsWith(before.first.target) && target != before.first.target) return
            doors[whose] = door to now
            voices.keys.filter { it.startsWith(whose) }.forEach(::show)
        }
    }

    /** From -45 (touching) to -88 (hardly heard). */
    private fun distance(strength: Float) = ((-45 - strength) / 43f).coerceIn(0f, 1f)

    private fun show(short: String) {
        val v = voices[short] ?: return
        val door = doors[short.take(8)]?.takeIf { System.currentTimeMillis() - it.second < DOOR_GONE }?.first
        // Without a name there is nobody to show, only a distance for whom the network has found.
        val next = Heard(short, v.name, v.phone, v.far, door)
        if (around[short] != next) around[short] = next
    }

    /** Several pages may want it at the same time. It costs battery, so it ends with the last of them. */
    fun listen(context: Context) {
        wanted++
        begin(context)
    }

    private fun begin(context: Context) {
        val full = wanted > 0
        if ((listener != null && fully == full) || (!full && !awake) || !allowed(context)) return
        if (listener != null) runCatching { listener?.stopScan(heard) }
        val ear = adapter(context)?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return
        val filters = listOf(HELLO, DOOR).map { m -> ScanFilter.Builder().setManufacturerData(COMPANY, m, ByteArray(m.size) { -1 }).build() }
        runCatching {
            ear.startScan(filters, ScanSettings.Builder().setScanMode(if (full) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER).build(), heard)
            listener = ear
            fully = full
        }
        tidy?.cancel()
        tidy = scope.launch {
            while (true) {
                delay(1000)
                val now = System.currentTimeMillis()
                voices.filterValues { now - it.at > GONE }.keys.toList().forEach { voices.remove(it); around.remove(it) }
                voices.keys.toList().forEach(::show)
            }
        }
    }

    fun deaf(context: Context) {
        wanted = (wanted - 1).coerceAtLeast(0)
        if (wanted == 0) if (awake) begin(context) else end()
    }

    private fun end() {
        runCatching { listener?.stopScan(heard) }
        listener = null
        tidy?.cancel()
        voices.clear()
        doors.clear()
        around.clear()
    }

    /** Bluetooth was switched on or off, or a permission came. */
    fun again(context: Context) {
        val on = !off(context)
        quiet()
        if (!on) end()
        call(context, Model.id, Model.name)
        begin(context)
    }

    // ---- Words ---------------------------------------------------------------------

    /** The number that Bluetooth keeps for those who have none of their own. */
    private const val COMPANY = 0xFFFF
    private val HELLO = byteArrayOf('D'.code.toByte(), 'F'.code.toByte(), 1)
    private val DOOR = byteArrayOf('D'.code.toByte(), 'F'.code.toByte(), 2)
    private val SHARED = byteArrayOf('D'.code.toByte(), 'F'.code.toByte(), 3)
    private const val PHONE: Byte = 1
    const val LETTERS = 16
    const val DIRECT = "DIRECT-DF-"
    private const val GONE = 9000L
    private const val DOOR_GONE = 4000L

    private fun ByteArray.starts(with: ByteArray) = size >= with.size && with.indices.all { this[it] == with[it] }
    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun hex(b: ByteArray, from: Int, n: Int) = (from until from + n).joinToString("") { "%02x".format(b[it]) }

    /** As much of a name as fits, without half a letter at the end. */
    private fun cut(name: String, most: Int): ByteArray {
        var s = name.trim()
        while (s.toByteArray().size > most) s = s.dropLast(if (s.length > 1 && s.last().isLowSurrogate()) 2 else 1)
        return s.toByteArray()
    }

    private fun channel(mhz: Int): Byte = (if (mhz >= 5000) (mhz - 5000) / 5 else if (mhz >= 2412) (mhz - 2407) / 5 else 0).toByte()
    private fun megahertz(b: Byte): Int = (b.toInt() and 0xFF).let { if (it == 0) 0 else if (it <= 14) 2407 + it * 5 else 5000 + it * 5 }
}
