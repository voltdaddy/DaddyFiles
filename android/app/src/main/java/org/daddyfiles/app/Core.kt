package org.daddyfiles.app

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

class CoreError(message: String) : Exception(message)

/** The Rust side. Every call may take a moment, so never on the thread that draws. */
object Core {
    init {
        System.loadLibrary("bridge")
    }

    private external fun call(request: String): String

    /** What a code in this picture says. `light` holds the brightness of every dot, `wide` bytes for each row. */
    external fun scan(light: ByteBuffer, width: Int, height: Int, wide: Int): String?

    fun ask(action: String, vararg args: Pair<String, Any?>): JSONObject {
        val request = JSONObject().put("do", action)
        args.forEach { (k, v) -> request.put(k, v ?: JSONObject.NULL) }
        val answer = JSONObject(call(request.toString()))
        if (answer.has("error")) throw CoreError(answer.getString("error"))
        return answer
    }
}

fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length()) { getJSONObject(it) }

fun JSONObject.text(name: String): String? = if (isNull(name)) null else getString(name)

/** `near`: it can be reached at its address now. `heard`: it is close by, over Bluetooth, perhaps in no common network yet. */
data class Device(val id: String?, val name: String, val phone: Boolean, val address: String, val near: Boolean, val known: Boolean, val heard: Heard? = null) {
    /** The same whether it was found over the network or over Bluetooth, which carries only half of the id. */
    val key get() = (id ?: heard?.short)?.take(Near.LETTERS) ?: address
    val here get() = near || heard != null
}

/** A known device makes a network, and tells how to get in. */
data class Offer(val id: String, val network: String, val password: String)

data class Peer(val id: String, val name: String, val autoAccept: Boolean, val address: String?)

data class Past(val sending: Boolean, val name: String, val files: Int, val total: Long, val speed: Long, val time: Long, val failed: Int) {
    fun json(): JSONObject = JSONObject().put("sending", sending).put("name", name).put("files", files).put("total", total).put("speed", speed).put("time", time).put("failed", failed)

    companion object {
        fun of(j: JSONObject) = Past(j.getBoolean("sending"), j.getString("name"), j.getInt("files"), j.getLong("total"), j.getLong("speed"), j.getLong("time"), j.optInt("failed"))
        fun of(t: Transfer) = Past(t.sending, t.name, t.files, t.total, t.average, System.currentTimeMillis(), t.failed.size)
    }
}

/** What the core knows at one moment. */
class Snapshot(state: JSONObject) {
    val id: String = state.getString("id")
    val name: String = state.getString("name")
    val target: String = state.getString("target")
    val addresses: List<String> = state.getJSONArray("addresses").let { a -> List(a.length()) { a.getString(it) } }
    val peers = state.getJSONArray("peers").objects().map { Peer(it.getString("id"), it.getString("name"), it.getBoolean("auto_accept"), it.text("address")) }
    val transfers = state.getJSONArray("transfers").objects().map(Transfer::of)
    val offers = state.getJSONArray("offers").objects().map { Offer(it.getString("id"), it.getString("network"), it.getString("password")) }

    /** Those seen now, then those that were confirmed before. */
    val devices: List<Device> = run {
        val known = peers.mapTo(HashSet()) { it.id }
        val near = state.getJSONArray("found").objects().map { Device(it.getString("id"), it.getString("name"), it.getString("kind") == "phone", it.getString("address"), true, it.getString("id") in known) }
        val seen = near.mapTo(HashSet()) { it.id }
        near + peers.filter { it.id !in seen && it.address != null }.map { Device(it.id, it.name, false, it.address!!, false, true) }
    }

    /** USB tethering is on, and who is at the other end of the cable. Those are not among the devices: that way is only taken by choice. */
    val usbOn: Boolean = state.getJSONObject("usb").getBoolean("on")
    val cabled: List<Device> = state.getJSONObject("usb").getJSONArray("found").objects().map { f -> Device(f.getString("id"), f.getString("name"), f.getString("kind") == "phone", f.getString("address"), true, peers.any { it.id == f.getString("id") }) }
}

data class Transfer(
    val key: String, val sending: Boolean, val peer: String?, val name: String, val state: String, val why: String, val canContinue: Boolean, val refusal: String,
    val needed: Long, val free: Long, val code: String?, val total: Long, val done: Long, val files: Int, val filesDone: Int, val speed: Long,
    val seconds: Double, val failed: List<Pair<String, String>>, val started: Long, val address: String?, val cable: Boolean, val stay: Boolean = false,
) {
    val ended get() = state == "done" || state == "stopped"
    val part get() = if (total == 0L) (if (state == "done") 1f else 0f) else (done.toDouble() / total).toFloat()
    val average get() = if (seconds > 0.3) (done / seconds).toLong() else 0L

    companion object {
        fun of(j: JSONObject): Transfer {
            val state = j.getJSONObject("state")
            val refusal = state.optJSONObject("refusal")
            return Transfer(
                j.getString("key"), j.getBoolean("sending"), j.text("peer"), j.getString("name"), state.getString("is"), state.optString("why"), state.optBoolean("can_continue"),
                refusal?.optString("is").orEmpty(), refusal?.optLong("needed") ?: 0, refusal?.optLong("free") ?: 0, j.text("code"), j.getLong("total"), j.getLong("done"),
                j.getInt("files"), j.getInt("files_done"), j.getLong("speed"), j.getDouble("seconds"),
                j.getJSONArray("failed").let { a -> List(a.length()) { i -> a.getJSONArray(i).let { it.getString(0) to it.getString(1) } } }, j.getLong("started"), j.text("address"), j.optBoolean("cable"), j.optBoolean("stay"),
            )
        }
    }
}

data class FileState(val name: String, val size: Long, val finished: Boolean)

/** Where the files of a finished transfer lie, inside the folder for received files. Handed over in parts, because there can be very many. */
fun savedFiles(key: String, part: (List<String>) -> Unit) {
    var from = 0
    while (true) {
        val files = Core.ask("files", "key" to key, "from" to from, "count" to 500).getJSONArray("files").objects()
        part(files.filter { it.getBoolean("finished") }.map { it.text("saved") ?: it.getString("name") })
        if (files.size < 500) return
        from += files.size
    }
}

/** The first files of a transfer. The list can have hundreds of thousands. */
fun filesOf(key: String): List<FileState> =
    runCatching { Core.ask("files", "key" to key, "from" to 0, "count" to 300).getJSONArray("files").objects().map { FileState(it.getString("name"), it.getLong("size"), it.getBoolean("finished")) } }.getOrDefault(emptyList())
