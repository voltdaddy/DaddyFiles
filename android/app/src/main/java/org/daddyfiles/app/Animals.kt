package org.daddyfiles.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp

private val grounds = listOf(0xFFBFE6CF, 0xFFFFE08A, 0xFFBFDDF5, 0xFFF9C6CF, 0xFFD9CCF5, 0xFFFFCFA3, 0xFFB9E5E3, 0xFFE3E8A8).map { Color(it) }

/** Which animal belongs to which device. */
object Zoo {
    private var kept: SharedPreferences? = null
    private val given = HashMap<String, Int>()

    fun open(context: Context) {
        val p = context.getSharedPreferences("animals", Context.MODE_PRIVATE)
        // Devices are known by the first half of their id, which is also what Bluetooth carries.
        p.all.forEach { (k, v) -> if (v is Int) given.putIfAbsent(k.take(Near.LETTERS), v) }
        kept = p
    }

    /** A number that looks like chance, but is the same for the same device on every phone. */
    private fun chance(key: String): Int {
        var h = -0x7ee3623b
        for (ch in key) h = (h xor ch.code) * 0x01000193
        h = (h xor (h ushr 15)) * -0x7a143589
        h = (h xor (h ushr 13)) * -0x3d4d51cb
        return (h xor (h ushr 16)) and Int.MAX_VALUE
    }

    /** The animal, and the colour behind it. An animal that another device has already is not given again, as long as there are others. */
    fun of(key: String, animals: Int, colours: Int): Pair<Int, Int> {
        val n = chance(key)
        val animal = synchronized(given) {
            given[key]?.takeIf { it < animals } ?: run {
                val first = n % animals
                val taken = given.values.toSet()
                val free = (0 until animals).map { (first + it) % animals }.firstOrNull { it !in taken } ?: first
                given[key] = free
                kept?.edit()?.putInt(key, free)?.apply()
                free
            }
        }
        return animal to (n / 251) % colours
    }
}

/** The animal of a device, so that people find theirs at a glance. Nobody has to choose one. */
@Composable
fun Animal(key: String, size: Dp, modifier: Modifier = Modifier) {
    val (animal, ground) = remember(key) { Zoo.of(if (key.length == 64) key.take(Near.LETTERS) else key, faces.size, grounds.size) }
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(grounds[ground])) {
        Canvas(Modifier.fillMaxSize()) { scale(this.size.width / 100f, Offset.Zero) { faces[animal](Pen(this)) } }
    }
}

/** Draws on a square of 100 by 100. */
private class Pen(private val s: DrawScope) {
    fun dot(c: Long, x: Float, y: Float, r: Float) = s.drawCircle(Color(c), r, Offset(x, y))
    fun oval(c: Long, x: Float, y: Float, w: Float, h: Float, turn: Float = 0f) = s.rotate(turn, Offset(x, y)) { drawOval(Color(c), Offset(x - w / 2, y - h / 2), Size(w, h)) }
    fun shape(c: Long, build: Path.() -> Unit) = s.drawPath(Path().apply(build), Color(c))
    fun line(c: Long, w: Float, build: Path.() -> Unit) = s.drawPath(Path().apply(build), Color(c), style = Stroke(w, cap = StrokeCap.Round))

    /** Something on the left and the same on the right. */
    fun both(draw: Pen.() -> Unit) {
        draw()
        s.scale(-1f, 1f, Offset(50f, 50f)) { Pen(this).draw() }
    }

    fun eyes(y: Float = 55f, x: Float = 37f, r: Float = 4.6f) = both {
        dot(INK, x, y, r)
        dot(0xFFFFFFFF, 50 - (50 - x) + r * 0.3f, y - r * 0.35f, r * 0.34f)
    }
    fun cheeks(c: Long = 0x55F2706F, y: Float = 66f) = both { oval(c, 28f, y, 11f, 7f) }
    fun smile(y: Float = 69f, w: Float = 7f) = both {
        line(INK, 2.4f) {
            moveTo(50f, y)
            quadraticTo(50 - w / 2, y + 5.5f, 50 - w, y + 1f)
        }
    }
    fun ear(c: Long, inner: Long, x: Float = 26f) = both {
        shape(c) { moveTo(x - 7, 52f); lineTo(x - 3, 17f); quadraticTo(x - 1, 14f, x + 3, 17f); lineTo(x + 24, 34f); close() }
        shape(inner) { moveTo(x, 42f); lineTo(x + 1.500f, 24f); lineTo(x + 13, 34f); close() }
    }
}

private const val INK = 0xFF2A2420

private val faces: List<Pen.() -> Unit> = listOf(
    { // Cat
        ear(0xFF8D99A6, 0xFFF3B7BD); oval(0xFF9FABB8, 50f, 58f, 66f, 56f)
        oval(0xFFF4F6F8, 50f, 70f, 30f, 20f); eyes(); cheeks()
        shape(0xFFE88C93) { moveTo(46f, 63f); lineTo(54f, 63f); lineTo(50f, 67.500f); close() }; smile(67.5f)
        both { line(0xFF6E7A87, 1.6f) { moveTo(24f, 66f); lineTo(11f, 63f); moveTo(24f, 70f); lineTo(11f, 72f) } }
    },
    { // Fox
        ear(0xFFE8792E, 0xFF5B3423); oval(0xFFF08A3C, 50f, 57f, 66f, 54f)
        both { shape(0xFFFFF6EA) { moveTo(50f, 64f); quadraticTo(34f, 54f, 18f, 60f); quadraticTo(24f, 84f, 50f, 84f); close() } }
        eyes(56f, 36f); oval(INK, 50f, 68f, 10f, 7.5f); smile(72f, 6f)
    },
    { // Bear
        both { dot(0xFF8A5A3B, 26f, 32f, 13f); dot(0xFFE0B48F, 26f, 32f, 7f) }
        oval(0xFF9C6946, 50f, 57f, 66f, 58f); oval(0xFFF0D3B5, 50f, 69f, 32f, 24f); eyes(53f, 36f); oval(INK, 50f, 63f, 11f, 8f); smile(68f, 6f); cheeks(0x55F2706F, 65f)
    },
    { // Panda
        both { dot(0xFF2F3036, 26f, 30f, 13f) }; oval(0xFFFFFFFF, 50f, 57f, 68f, 58f)
        both { oval(0xFF2F3036, 35f, 54f, 17f, 21f, 28f); dot(0xFFFFFFFF, 37f, 53f, 5.2f); dot(INK, 37.5f, 53.5f, 3.4f) }
        oval(INK, 50f, 66f, 9f, 6.5f); smile(70f, 6f); cheeks(0x66F48A92, 70f)
    },
    { // Rabbit
        both { oval(0xFFFFFFFF, 36f, 26f, 17f, 46f, -8f); oval(0xFFF7B9C4, 36f, 27f, 8f, 33f, -8f) }
        oval(0xFFFFFFFF, 50f, 63f, 60f, 50f); eyes(60f, 37f); cheeks(0x88F7A5B2, 69f)
        shape(0xFFEF8395) { moveTo(46f, 67f); lineTo(54f, 67f); lineTo(50f, 71f); close() }; smile(71f, 6f)
    },
    { // Koala
        both { dot(0xFF8E99A8, 20f, 42f, 17f); dot(0xFFF0C6D0, 20f, 42f, 10f) }
        oval(0xFFA6B1BF, 50f, 57f, 60f, 56f); eyes(53f, 35f); oval(0xFF3B3F48, 50f, 61f, 14f, 21f); oval(0x55FFFFFF, 47.5f, 55f, 4f, 7f); smile(74f, 6f); cheeks()
    },
    { // Frog
        both { dot(0xFF5DB75A, 31f, 35f, 14.5f); dot(0xFFFFFFFF, 31f, 34f, 9.5f); dot(INK, 32f, 35f, 5.4f); dot(0xFFFFFFFF, 30.5f, 33f, 1.9f) }
        oval(0xFF6BC767, 50f, 62f, 72f, 48f); oval(0xFFC8EFA8, 50f, 75f, 44f, 18f)
        line(INK, 2.6f) { moveTo(31f, 65f); quadraticTo(50f, 79f, 69f, 65f) }; cheeks(0x77F58E8E, 63f)
    },
    { // Penguin
        oval(0xFF3A4A63, 50f, 56f, 68f, 64f)
        both { oval(0xFFFFFFFF, 39f, 58f, 28f, 36f) }; oval(0xFFFFFFFF, 50f, 69f, 44f, 28f); eyes(56f, 38f); cheeks(0x88F7A5B2, 67f)
        shape(0xFFF6A32B) { moveTo(42f, 63f); quadraticTo(50f, 58f, 58f, 63f); quadraticTo(50f, 74f, 42f, 63f); close() }
    },
    { // Chick
        line(0xFFF2B51D, 4.5f) { moveTo(50f, 28f); quadraticTo(46f, 18f, 39f, 18f); moveTo(50f, 28f); quadraticTo(52f, 17f, 59f, 15f) }
        oval(0xFFFFD447, 50f, 58f, 66f, 60f); eyes(54f, 35f, 5f); cheeks(0x88F58E5E, 65f)
        shape(0xFFF08A2B) { moveTo(42f, 61f); quadraticTo(50f, 55f, 58f, 61f); quadraticTo(50f, 72f, 42f, 61f); close() }
    },
    { // Pig
        ear(0xFFF08FA4, 0xFFF7BAC6, 25f); oval(0xFFF9A9BA, 50f, 58f, 66f, 58f); eyes(52f, 34f)
        oval(0xFFF07F98, 50f, 66f, 27f, 19f); both { oval(0xFFB9485F, 45f, 66f, 5f, 8f) }; smile(79f, 5f); cheeks(0x66EE5F7D, 64f)
    },
    { // Owl
        both { shape(0xFF7A5438) { moveTo(20f, 50f); lineTo(20f, 20f); lineTo(46f, 34f); close() } }
        oval(0xFF93694A, 50f, 58f, 64f, 60f); oval(0xFFE9CFAE, 50f, 78f, 36f, 18f)
        both { dot(0xFFFFF7E8, 36f, 52f, 15f); dot(INK, 38f, 52f, 8f); dot(0xFFFFFFFF, 35.5f, 49f, 2.8f) }
        shape(0xFFF6A32B) { moveTo(45f, 60f); lineTo(55f, 60f); lineTo(50f, 71f); close() }
    },
    { // Lion
        for (i in 0 until 12) { val a = Math.toRadians(i * 30.0); dot(0xFFC96A24, 50 + 30 * kotlin.math.cos(a).toFloat(), 53 + 29 * kotlin.math.sin(a).toFloat(), 11.5f) }
        oval(0xFFF6BE62, 50f, 56f, 54f, 50f); oval(0xFFFDE8C4, 50f, 68f, 28f, 19f); eyes(53f, 38f); oval(0xFF7A4326, 50f, 62f, 10f, 7f); smile(66f, 6f); cheeks(0x55F2706F, 63f)
    },
    { // Mouse
        both { dot(0xFFA9ADB8, 23f, 33f, 18f); dot(0xFFF7BFCB, 23f, 33f, 11f) }
        oval(0xFFBFC3CD, 50f, 60f, 56f, 50f); eyes(57f, 38f); dot(0xFFEE7C92, 50f, 67f, 4.6f); smile(71f, 5f); cheeks(0x77F58EA0, 67f)
    },
    { // Tiger
        both { dot(0xFFE98A2D, 27f, 32f, 12f); dot(0xFFFFE6C9, 27f, 32f, 6.5f) }
        oval(0xFFF59B3A, 50f, 57f, 66f, 58f)
        line(0xFF43291B, 4f) { moveTo(50f, 30f); lineTo(50f, 41f); moveTo(41f, 32f); lineTo(43f, 40f); moveTo(59f, 32f); lineTo(57f, 40f) }
        both { line(0xFF43291B, 4f) { moveTo(18.5f, 53f); lineTo(26f, 55f); moveTo(19f, 63f); lineTo(26f, 63f) } }
        oval(0xFFFFF3E2, 50f, 70f, 34f, 23f); eyes(54f, 37f); shape(0xFFE0717A) { moveTo(45f, 63f); lineTo(55f, 63f); lineTo(50f, 68f); close() }; smile(68f, 6f)
    },
    { // Elephant
        both { oval(0xFF7F9BB8, 20f, 51f, 32f, 42f); oval(0xFFF0C2CF, 21f, 52f, 19f, 28f) }
        oval(0xFF97B1CB, 50f, 52f, 50f, 50f); eyes(50f, 38f); cheeks(0x66F58EA0, 60f)
        line(0xFF97B1CB, 14f) { moveTo(50f, 58f); quadraticTo(49f, 80f, 60f, 82f) }
        line(0xFF7F9BB8, 1.8f) { moveTo(45f, 66f); lineTo(54f, 66f); moveTo(46f, 72f); lineTo(55f, 71f) }
    },
    { // Dog
        oval(0xFFE9B978, 50f, 57f, 62f, 58f); both { oval(0xFF8C5A34, 21f, 52f, 18f, 40f, 12f) }
        oval(0xFF8C5A34, 63f, 51f, 18f, 21f); oval(0xFFFFF1DE, 50f, 70f, 32f, 25f); eyes(53f, 37f); oval(INK, 50f, 64f, 12f, 8.5f)
        oval(0xFFF07F8E, 50f, 79f, 9f, 11f); smile(70f, 8f)
    },
)
