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

/**
 * How far away other devices are. Wi-Fi cannot tell: through a router everybody is equally near.
 * So every open app also calls out softly over Bluetooth, and the strength in which that arrives gives the distance.
 * It is an estimate. Walls and pockets count as distance too.
 */
@SuppressLint("MissingPermission") // `allowed` is asked before anything happens.
object Near {
    /** From 0 (side by side) to 1 (other end of the house), by the first letters of the device's id. */
    private val far = mutableStateMapOf<String, Float>()
    private val strength = HashMap<String, Pair<Float, Long>>()

    fun of(d: Device): Float? = d.id?.let { far[it.take(LETTERS)] }

    val permissions: List<String> = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE) else emptyList()

    /** Before Android 12 scanning needs the location, which is too much to ask for a small picture. */
    private fun allowed(context: Context) = permissions.isNotEmpty() && permissions.all { granted(context, it) }

    /** Bluetooth is there but switched off, so nobody can be placed by distance. */
    fun off(context: Context) = permissions.isNotEmpty() && context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == false

    private var caller: BluetoothLeAdvertiser? = null
    private var listener: BluetoothLeScanner? = null

    private val called = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            caller = null
        }
    }

    private val heard = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(COMPANY) ?: return
            if (data.size < MAGIC.size + BYTES) return
            val id = data.drop(MAGIC.size).take(BYTES).joinToString("") { "%02x".format(it) }
            val now = System.currentTimeMillis()
            val before = strength[id]?.takeIf { now - it.second < 8000 }?.first
            // One measurement jumps about a lot; many together do not.
            val smooth = if (before == null) result.rssi.toFloat() else before + (result.rssi - before) * 0.18f
            strength[id] = smooth to now
            // From -45 (touching) to -88 (hardly heard).
            val next = ((-45 - smooth) / 43f).coerceIn(0f, 1f)
            // Small changes are not worth moving anything on the screen.
            if (far[id].let { it == null || kotlin.math.abs(it - next) > 0.05f }) far[id] = next
        }
    }

    /** While the app is open. */
    fun call(context: Context, id: String) {
        if (caller != null || id.length < LETTERS || !allowed(context)) return
        val out = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser ?: return
        val bytes = MAGIC + ByteArray(BYTES) { id.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val how = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(false).build()
        runCatching {
            out.startAdvertising(how, AdvertiseData.Builder().addManufacturerData(COMPANY, bytes).build(), called)
            caller = out
        }
    }

    fun quiet() {
        runCatching { caller?.stopAdvertising(called) }
        caller = null
    }

    /** Only while the radar is on the screen: listening costs battery. */
    fun listen(context: Context) {
        if (listener != null || !allowed(context)) return
        val ear = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setManufacturerData(COMPANY, MAGIC, ByteArray(MAGIC.size) { -1 }).build()
        runCatching {
            ear.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), heard)
            listener = ear
        }
    }

    fun deaf() {
        runCatching { listener?.stopScan(heard) }
        listener = null
    }

    /** The number that Bluetooth keeps for those who have none of their own. */
    private const val COMPANY = 0xFFFF
    private val MAGIC = byteArrayOf('D'.code.toByte(), 'F'.code.toByte(), 1)
    private const val BYTES = 8
    private const val LETTERS = BYTES * 2
}
