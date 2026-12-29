package org.daddyfiles.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** What can be tested without a phone. */
class PureTest {
    @Test
    fun namesTakeAtMostTwoLines() {
        assertEquals(listOf("ALIF"), nameLines("ALIF"))
        assertEquals(listOf("Living room", "computer"), nameLines("Living room computer"))
        val long = nameLines("A very long name of a device that nobody can read")
        assertTrue(long.size == 2 && long.all { it.length <= 17 } && long[1].endsWith("..."))
    }

    @Test
    fun nobodyStandsUponAnother() {
        for (w in listOf(292f, 332f, 384f)) for (round in 0L until 200L) for (n in 1..9) {
            val keys = List(n) { "%016x".format((it * 7919L + n) * (round * 104729 + 1)) }
            val h = if (n > 5) 470f else 410f
            val at = places(keys, List(n) { it / n.toFloat() }, w, h, 112f, 98f, 74f)
            for (i in at.indices) {
                assertTrue("$n: $i is outside", abs(at[i].first) <= (w - 112) / 2 + 0.5 && abs(at[i].second) <= (h - 98) / 2 + 0.5)
                for (j in 0 until i) assertTrue("$n: $i upon $j", abs(at[i].first - at[j].first) > 100 || abs(at[i].second - at[j].second) > 86)
            }
        }
    }

    @Test
    fun onlyWhatFitsIsToldOverBluetooth() {
        assertTrue(Near.tellable("DIRECT-DF-AB2C", "abcdefghjk"))
        assertTrue(Near.tellable("AndroidShare_4784", "abcdefghjkmnpq2"))
        for ((network, password) in listOf("DIRECT-DF-AB2C" to "short", "AndroidShare_47x4" to "abcdefghjkmnpq2", "Galaxy" to "abcdefghjk", "DIRECT-DF-AB2C" to "abc\"efghjk")) assertFalse(network, Near.tellable(network, password))
    }

    private fun state(usb: String = """{"on":false,"megabits":0,"found":[]}""", transfers: String = "[]") = JSONObject(
        """{"id":"aa11","name":"Me","target":"/x","addresses":["192.168.0.2"],"offers":[],"usb":$usb,"transfers":$transfers,
        "peers":[{"id":"bb22","name":"PC","auto_accept":true,"address":"192.168.0.3:47820"},{"id":"cc33","name":"Old","auto_accept":false,"address":"192.168.0.4:47820"},{"id":"dd44","name":"Cable only","auto_accept":false,"address":null}],
        "found":[{"id":"bb22","name":"PC","kind":"pc","address":"192.168.0.3:47820"}]}""",
    )

    @Test
    fun devicesAreThoseHereThenThoseFromBefore() {
        val s = Snapshot(state())
        assertEquals(listOf("PC" to true, "Old" to false), s.devices.map { it.name to it.near })
        assertTrue(s.devices.all { it.known } && !s.usbOn && s.cabled.isEmpty())
    }

    @Test
    fun aCableIsKeptApart() {
        val s = Snapshot(state("""{"on":true,"megabits":426,"found":[{"id":"dd44","name":"Cable only","kind":"pc","address":"10.0.0.2:47820"}]}"""))
        assertEquals(listOf("Cable only"), s.cabled.map { it.name })
        assertTrue(s.usbOn && s.cabled[0].known && s.devices.none { it.id == "dd44" })
    }

    @Test
    fun transfersAreRead() {
        val t = Snapshot(state(transfers = """[{"key":"k","sending":true,"peer":null,"name":"PC","address":null,"cable":true,"state":{"is":"stopped","why":"no","can_continue":true,"refusal":{"is":"no_space","needed":9,"free":4}},"code":null,"total":100,"done":25,"files":2,"files_done":1,"speed":0,"seconds":2.0,"failed":[["a","gone"]],"started":1,"something_new":[1]}]""")).transfers.single()
        assertTrue(t.ended && t.canContinue && t.cable)
        assertEquals(0.25f, t.part)
        assertEquals(listOf("a" to "gone"), t.failed)
        assertEquals("no_space" to 9L, t.refusal to t.needed)
        assertNull(t.peer)
    }

    @Test
    fun historySurvivesBeingWritten() {
        val p = Past(true, "PC", 3, 1_000, 50, 1_700_000_000_000, 1)
        assertEquals(p, Past.of(JSONObject(p.json().toString())))
    }

    @Test
    fun anUpdateIsRead() {
        val f = Update.read(JSONObject("""{"version":"1.2.3","notes":["One","Two"],"android":{"name":"a.apk","size":7,"sha256":"ff"},"windows":{}}"""))
        assertEquals(Update.Found("1.2.3", listOf("One", "Two"), 7, "a.apk", "ff"), f)
    }

    @Test
    fun aReportSaysNothingAboutFiles() {
        assertEquals("open failed: (a path): denied\n at org.x.Y", Report.plain("open failed: /storage/emulated/0/Download/my tax.pdf: denied\n at org.x.Y"))
    }
}
