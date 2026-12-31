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

    @Test
    fun aListKnowsWhereItsRowsAre() {
        for (headed in listOf(true, false)) for (columns in 1..6) {
            val sizes = listOf(1, 7, 12, 30, 5)
            val rows = Rows(sizes, headed, columns)
            // The same, counted one after the other.
            var (y, index) = 0f to 0
            for (n in sizes) {
                if (headed) {
                    assertEquals(y, rows.place(index, 50f, 100f), 0.01f)
                    assertEquals(index to 20f, rows.find(y + 20, 50f, 100f))
                    assertTrue(rows.isHead(index))
                    index++
                    y += 50
                }
                for (i in 0 until n) {
                    val row = y + i / columns * 100
                    assertEquals(row, rows.place(index + i, 50f, 100f), 0.01f)
                    if (i % columns == 0) assertEquals(index + i to 30f, rows.find(row + 30, 50f, 100f))
                    assertFalse(rows.isHead(index + i))
                }
                index += n
                y += (n + columns - 1) / columns * 100
            }
            assertEquals(y, rows.long(50f, 100f), 0.01f)
        }
        assertEquals(0 to 0f, Rows(emptyList(), true, 3).find(80f, 50f, 100f))
        assertEquals(0f, Rows(emptyList(), true, 3).place(4, 50f, 100f), 0f)
    }

    @Test
    fun aCodeSaysWhoAndWhere() {
        val id = "0123456789abcdef".repeat(4)
        val a = Invite(id, "Rafi's \"phone\"; a:b, c\\d", "DIRECT-DF-AB2C", "abcdefghjk", 5180)
        assertTrue(a.text().startsWith("WIFI:T:WPA;S:DIRECT-DF-AB2C;P:abcdefghjk;DF:"))
        assertEquals(a, Invite.read(a.text()))
        val b = Invite(id, "S25", address = "192.168.0.7:47820")
        assertEquals(b, Invite.read(b.text()))
        for (other in listOf(
            "", "https://example.com/x;y:z", "WIFI:T:WPA;S:Home;P:12345678;;", "WIFI:T:WPA;S:Home;P:12345678;DF:$id,5180,X;;", "WIFI:T:WPA;S:DIRECT-DF-AB2C;P:short;DF:$id,5180,X;;",
            "DF:$id,example.com,X;;", "DF:12,192.168.0.7,X;;", "DF:$id,192.168.0.7, ;;", "DF:$id",
        )) assertNull(other, Invite.read(other))
    }

    private fun WaveClock.run(f: Force, seconds: Float, speed: Long = 70_000_000) = repeat((seconds * 60).toInt()) { step(1 / 60f, f, speed) }

    @Test
    fun theWaveGathersFiresRestsAndEnds() {
        val b = WaveClock()
        b.run(Force.Gather, 5f)
        assertTrue(b.shot < 0 && b.ball > 12 && b.push < -5)
        b.run(Force.Fire, 2f)
        assertTrue(b.shot > 0 && abs(b.tip(360f) - (360 - 88)) < 2)
        // While it rests nothing flies, and the strength stays in the hands.
        b.run(Force.Rest, 30f)
        assertTrue(b.shot < 0 && b.ball > 25 && b.arcs > 0.9f && !b.still(Force.Rest))
        b.run(Force.Fire, 2f)
        b.run(Force.Done, 5f)
        assertTrue(b.still(Force.Done) && b.ball < 0.1f)
        val c = WaveClock()
        c.run(Force.Fire, 2f)
        c.run(Force.Lost, 1.5f)
        assertTrue(c.still(Force.Lost))
    }

    @Test
    fun aFastWaveRunsFasterAndShakesMore() {
        val (slow, fast) = listOf(5_000_000L, 90_000_000L).map { speed ->
            val b = WaveClock()
            b.run(Force.Fire, 3f, speed)
            val from = b.flow
            var shake = 0f
            repeat(60) { b.step(1 / 60f, Force.Fire, speed); shake = maxOf(shake, abs(b.shake)) }
            b.flow - from to shake
        }
        assertTrue("$slow $fast", fast.first > slow.first * 6 && fast.second > slow.second * 8 && slow.second < 0.6f)
    }

    @Test
    fun theWayIsSaidBeforeItIsTaken() {
        val door = Door("DIRECT-DF-AB2C", "abcdefghjk", 5180)
        fun one(phone: Boolean, near: Boolean, open: Boolean = false) = Device("a", if (phone) "S25" else "Work PC", phone, "192.168.0.3:47820", near, true, Heard("a", "x", phone, 0f, door.takeIf { open }))
        val big = 2_000_000_000L
        assertNull(routeOf(Method.Auto, emptyList(), big))
        assertEquals(Route.Direct, routeOf(Method.Auto, listOf(one(true, true, true)), big))
        assertEquals(Route.Router, routeOf(Method.Auto, listOf(one(true, true, true)), 1_000_000))
        assertEquals(Route.Direct, routeOf(Method.Auto, listOf(one(false, false)), 1_000_000))
        assertEquals(Route.Either, routeOf(Method.Auto, listOf(one(false, true)), big))
        assertEquals(Route.Router, routeOf(Method.Router, listOf(one(false, true)), big))
        // Only a PC loses the internet, and only on the direct link.
        assertTrue(internetOf(Route.Direct, listOf(one(false, true))).startsWith("Work PC has no internet until"))
        for ((r, p) in listOf(Route.Direct to true, Route.Router to false, Route.Either to true)) assertEquals("Everybody keeps the internet.", internetOf(r, listOf(one(p, true))))
        assertEquals("S25 is not on the same Wi-Fi.", obstacle(Method.Router, listOf(one(true, false))))
        assertNull(obstacle(Method.Router, listOf(one(true, true))))
        assertNull(obstacle(Method.Direct, listOf(one(true, false))))
    }

    @Test
    fun oneDeviceIsCountedOnce() {
        val t = Snapshot(state(transfers = """[{"key":"a","sending":true,"peer":"bb22","name":"PC","address":null,"cable":false,"state":{"is":"moving"},"code":null,"total":100,"done":25,"files":2,"files_done":1,"speed":0,"seconds":2.0,"failed":[],"started":1}]""")).transfers.single()
        assertEquals("2 transfers", howMany(listOf(t, t.copy(key = "b", sending = false, state = "done"))))
        assertEquals("2 devices", howMany(listOf(t, t.copy(key = "b", peer = "cc33"))))
        // An app that was installed anew has another identity, but it is the same phone.
        fun d(id: String, name: String, near: Boolean) = Device(id, name, true, "192.168.0.3:47820", near, true)
        assertEquals(listOf("Tablet"), absent(listOf(d("1", "S25", true), d("2", "S25", false), d("3", "Tablet", false))).map { it.name })
        assertEquals(listOf("2"), absent(listOf(d("2", "S25", false))).map { it.id })
    }
}
