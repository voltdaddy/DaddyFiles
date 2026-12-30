package org.daddyfiles.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A page of cards that scrolls. `last` when no bar follows below it. */
@Composable
fun ColumnScope.Page(last: Boolean = false, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.weight(1f).fillMaxWidth().then(if (last) Modifier.aboveButtons() else Modifier), Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp).padding(bottom = if (last) lineRoom() else 0.dp), Arrangement.spacedBy(12.dp), content = content)
}

/** All transfers that are running or wait for something. */
@Composable
fun Transfers(onBack: () -> Unit, onDone: () -> Unit) {
    val live = Model.going
    LaunchedEffect(live.isEmpty()) { if (live.isEmpty()) onBack() }
    // While this screen goes away, it still shows what it showed.
    val last = remember { arrayOf(live) }
    if (live.isNotEmpty()) last[0] = live
    val all = last[0]
    if (all.isEmpty()) return Box(Modifier.fillMaxSize().background(c.body))
    val open = all.filter { !it.ended }
    Column(Modifier.fillMaxSize().background(c.body)) {
        TopBar(if (open.isEmpty()) (if (all.any { it.state == "stopped" }) "Not finished" else "Finished") else if (open.all { it.sending }) "Sending" else if (open.none { it.sending }) "Receiving" else "Transfers", Icons.Back, "Back", onBack)
        Page {
            Column {
                // At the top, where it is seen without scrolling, however many files there are.
                Way(open)
                AnimatedContent(all.size == 1, transitionSpec = { softly() }, label = "how many") { one -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { if (one) One(all[0]) else Several(all) } }
            }
        }
        BottomBar {
            val stopped = all.filter { it.canContinue }
            // “Accept” lay in the same place a moment ago. A second touch meant for it must not pause or stop anything.
            val came = remember { android.os.SystemClock.uptimeMillis() }
            fun meant() = android.os.SystemClock.uptimeMillis() - came > 700
            AnimatedContent(if (open.isNotEmpty()) 0 else if (stopped.isNotEmpty()) 1 else 2, Modifier.weight(1f), transitionSpec = { softly() }, label = "buttons") { kind -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { when (kind) {
                0 -> {
                    Pill(if (open.size > 1) "Stop all" else "Stop", Modifier.weight(1f)) { if (meant()) open.forEach(Model::cancel) }
                    val moving = open.filter { it.state == "moving" || it.state == "paused" }
                    // Always in its place, so that nothing moves when the files begin to.
                    val paused = moving.isNotEmpty() && moving.all { it.state == "paused" }
                    Pill((if (paused) "Resume" else "Pause") + if (moving.size > 1) " all" else "", Modifier.weight(1f), true, moving.isNotEmpty()) { if (meant()) moving.forEach { Model.pause(it, !paused) } }
                }
                1 -> {
                    Pill("Stop here", Modifier.weight(1f)) { Model.forget(all) }
                    Pill(if (stopped.size > 1) "Continue all" else "Continue", Modifier.weight(1f), true) { stopped.forEach(Model::carryOn) }
                }
                else -> Pill("Done", Modifier.weight(1f), true) {
                    Model.forget(all)
                    onDone()
                }
            } } }
        }
    }
}

@Composable
private fun One(t: Transfer) {
    // Steps that follow each other within a blink share one picture. Only what is really another picture changes over.
    val step = when (t.state) { "connecting", "waiting" -> "meet"; "compare", "done", "stopped" -> t.state; else -> "run" }
    // Above the pictures that change, so that it goes on from the first file to the smoke at the end.
    // One that had stopped long ago gets none before it goes on.
    val begun = remember(t.key) { booleanArrayOf(false) }
    if (t.cable && t.state != "compare" && t.state != "stopped") begun[0] = true
    if (begun[0] && t.cable) Beam(t)
    AnimatedContent(step, transitionSpec = { softly() }, label = "step") { s -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { when (s) {
        "meet" -> Notice(Icons.Swap, if (t.state == "connecting") "Connecting to ${t.name}" else "Waiting for ${t.name} to accept", "${plural(t.files, "file")}, ${size(t.total)}", t.peer)
        "compare" -> Compare(t)
        "done" -> Done(t)
        "stopped" -> Stopped(t)
        else -> {
            Card(pad = 18.dp, gap = 14.dp) {
                Box(Modifier.fillMaxWidth(), Alignment.Center) { Ring(t.part, t.speed, t.left()) }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Strong((if (t.sending) "To " else "From ") + t.name, Modifier.weight(1f), lines = 1)
                    Say("${size(t.done)} of ${size(t.total)}", color = c.dim, figures = true)
                }
            }
            AnimatedContent(t.state == "reconnecting", transitionSpec = { softly() }, label = "line") { broken -> if (broken) Card(pad = 16.dp, gap = 2.dp) {
                Strong("The connection broke")
                Say("What arrived is safe. It goes on from the same place as soon as ${t.name} can be reached.", size = 14.sp, color = c.dim)
            } else Say("Encrypted, straight from one device to the other.", size = 14.sp, color = c.dim, modifier = Modifier.padding(horizontal = 4.dp)) }
            Files(t)
        }
    } } }
}

@Composable
private fun Files(t: Transfer) {
    var files by remember(t.key) { mutableStateOf(emptyList<FileState>()) }
    LaunchedEffect(t.key, t.filesDone, t.files) { files = Model.files(t.key) }
    // The files go one after the other, so what is not in finished files belongs to the first unfinished one.
    val at = files.indexOfFirst { !it.finished }
    val inIt = t.done - files.filter { it.finished }.sumOf { it.size }
    Card(Modifier.animateContentSize(tween(240, easing = Settling))) {
        files.forEachIndexed { i, (name, bytes, finished) ->
            if (i > 0) Line()
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Strong(name, lines = 1)
                    Hint(size(bytes))
                }
                Strong(if (finished) "Checked" else if (i == at && inIt > 0 && bytes > 0) "${(inIt * 100 / bytes).coerceIn(0, 99)}%" else "Waiting", size = 14.sp, color = if (finished || i == at) c.green else c.dim)
            }
        }
        if (t.files > files.size && files.isNotEmpty()) {
            Line()
            Hint("and ${plural(t.files - files.size, "more file")}", Modifier.padding(16.dp))
        }
    }
}

@Composable
private fun Several(all: List<Transfer>) {
    val open = all.filter { !it.ended }
    // A question comes first: nothing moves to that device before it is answered.
    all.filter { it.state == "compare" }.forEach { Compare(it) }
    if (open.any { it.done > 0 || it.state == "moving" }) Card(pad = 18.dp, gap = 14.dp) {
        val (total, done, speed) = Triple(all.sumOf { it.total }, all.sumOf { it.done }, all.sumOf { it.speed })
        val part = if (total > 0) (done.toDouble() / total).toFloat() else 0f
        Box(Modifier.fillMaxWidth(), Alignment.Center) { Ring(part, speed, if (speed > 0) "${(part * 100).toInt()}%, ${duration((total - done) / speed.toDouble())} left" else "${(part * 100).toInt()}%") }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Strong("${all.size} devices")
            Say("${size(done)} of ${size(total)}", color = c.dim, figures = true)
        }
    }
    all.filter { it.state != "compare" }.forEach { t ->
        Card(Modifier.animateContentSize(tween(240, easing = Settling)), 16.dp, 8.dp) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Animal(t.peer ?: t.name, 44.dp)
                Column(Modifier.weight(1f)) {
                    Strong(t.name, size = 16.sp, lines = 1)
                    Hint(
                        when (t.state) {
                            "connecting" -> "Connecting"
                            "waiting" -> "Waiting for a yes"
                            "checking" -> "Checking what is there"
                            "done" -> if (t.failed.isEmpty()) "${size(t.total)}, every file checked" else "${plural(t.failed.size, "file")} not sent"
                            "stopped" -> t.why
                            else -> t.left()
                        },
                        lines = 2,
                    )
                }
                if (t.state == "moving") Strong("${size(t.speed)}/s", size = 14.sp, color = c.green)
                if (t.canContinue) Pill("Continue", tall = 44.dp) { Model.carryOn(t) }
                if (!t.ended) RoundButton(Icons.Close, "Stop ${t.name}", tint = c.dim) { Model.cancel(t) }
            }
            if (t.state != "connecting" && t.state != "waiting") Progress(t.part)
        }
    }
}

@Composable
private fun Notice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String, animal: String? = null, extra: @Composable ColumnScope.() -> Unit = {}) = Card(pad = 24.dp) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        if (animal != null) Animal(animal, 88.dp) else Disc(icon, 84.dp)
        Strong(title, size = 21.sp, align = TextAlign.Center)
        Say(text, color = c.dim, align = TextAlign.Center)
        extra()
    }
}

@Composable
private fun Compare(t: Transfer) = Notice(Icons.Pc, "Does ${t.name} show this number?", "You only do this the first time. If the numbers differ, someone else has answered.", t.peer) {
    Code(t.code.orEmpty())
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
        Pill("No", Modifier.weight(1f)) { Model.answer(t, false) }
        Pill("Yes, the same", Modifier.weight(2f), true) { Model.answer(t, true) }
    }
}

@Composable
private fun Done(t: Transfer) {
    Card(pad = 26.dp) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
            Box(Modifier.size(104.dp).clip(CircleShape).background(c.green), Alignment.Center) { Sign(Icons.Check, 56.dp, c.onGreen) }
            Say(if (t.seconds >= 1) "${size(t.total)} in ${duration(t.seconds)}" else size(t.total), Modifier.padding(top = 12.dp), 29.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            Say("${plural(t.filesDone, "file")} ${if (t.sending) "to" else "from"} ${t.name}", color = c.dim, align = TextAlign.Center)
        }
    }
    Card(pad = 16.dp, gap = 14.dp) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Say("Average speed")
            Strong(if (t.average > 0) "${size(t.average)}/s" else "Too short to measure", color = c.green)
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Say("Files checked")
            Strong(if (t.failed.isEmpty()) "All match" else "${t.filesDone} match")
        }
        if (!t.sending) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Say("Saved in")
            Strong("Download/DaddyFiles")
        }
    }
    if (t.failed.isNotEmpty()) Card(pad = 16.dp, gap = 8.dp) {
        Strong("${plural(t.failed.size, "file")} not sent", color = c.bad)
        t.failed.take(50).forEach { (name, why) -> Say("$name: $why", size = 14.sp) }
    }
}

@Composable
private fun Stopped(t: Transfer) = Card(pad = 24.dp) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Sign(when (t.refusal) { "declined" -> Icons.No; "no_space" -> Icons.NoSpace; else -> Icons.NoLink }, 60.dp, c.bad)
        Strong(
            when (t.refusal) {
                "declined" -> if (t.sending) "${t.name} declined" else "You declined"
                "no_space" -> if (t.sending) "${t.name} does not have enough space" else "Not enough space here"
                else -> t.why
            },
            size = 22.sp, align = TextAlign.Center,
        )
        Say(
            when {
                t.refusal == "no_space" -> "${size(t.needed)} needed, ${size(t.free)} free. Free some space, then continue."
                t.refusal == "declined" -> "Nothing was sent to ${t.name}."
                t.canContinue && t.done > 0 -> "What was sent is safe. It continues from the same place."
                t.canContinue -> "Check that the app is open on ${t.name} and that both are on the same Wi-Fi."
                else -> "Files that were complete are kept."
            },
            color = c.dim, align = TextAlign.Center,
        )
        if (t.done > 0) {
            Progress(t.part)
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Strong("${size(t.done)} sent", size = 14.sp)
                Strong("${size(t.total - t.done)} left", size = 14.sp)
            }
        }
    }
}

/** Someone wants to send something here. Lies over every other screen. */
@Composable
fun Asking(t: Transfer, onAnswer: (Boolean, Boolean) -> Unit) {
    var always by remember(t.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.body).clickable(enabled = false) {}) {
        TopBar("Receive", Icons.Close, "Decline", { onAnswer(false, false) })
        Page {
            Notice(Icons.Pc, "${t.name} wants to send you ${plural(t.files, "file")}", "", t.peer) {
                Say(size(t.total), size = 42.sp, color = c.green, weight = FontWeight.Bold)
            }
            if (t.code != null) Card(pad = 18.dp) {
                Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                    Strong("${t.name} must show the same number", align = TextAlign.Center)
                    Code(t.code)
                }
            }
            Card(pad = 16.dp, gap = 12.dp) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Say("Save in")
                    Say("Download/DaddyFiles", color = c.dim)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Say("Always accept from this device", Modifier.weight(1f))
                    Toggle(always) { always = it }
                }
            }
        }
        BottomBar {
            Pill("Decline", Modifier.weight(1f)) { onAnswer(false, false) }
            Pill("Accept", Modifier.weight(1f), true) { onAnswer(true, always) }
        }
    }
}

/** Which way the files take. The change to the faster one happens by itself, so this only tells. */
@Composable
private fun Way(open: List<Transfer>) {
    val context = LocalContext.current
    val address = open.firstOrNull { it.address != null }?.address
    val own = remember(address, Direct.on) { address != null && Direct.inHotspot(context, address) }
    val short = own || (Direct.on?.joined ?: 0) > 0 || open.any { Reach.direct(it.address) }
    val changing = !short && (Direct.joining || Direct.state is Direct.Starting || Direct.on != null || Direct.into != null)
    val running = open.any { it.state != "compare" && it.state != "waiting" && it.state != "asking" }
    val fast = remember { booleanArrayOf(false) }
    if (short || changing) fast[0] = short
    val cable = open.isNotEmpty() && open.all { it.cable }
    // Only after a while, and not for small files: those are never as fast as the cable.
    val slow = open.any { it.cable && it.state == "moving" && it.seconds > 4 && it.done / it.seconds < 50_000_000 && it.total / it.files > 20_000_000 }
    Coming(running && cable) {
        Row(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.soft).heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Sign(Icons.Check, 20.dp, c.softInk)
            Column {
                Strong("Through the USB cable", color = c.softInk)
                Coming(slow) { Say("This cable is slow. A USB 3 cable is several times faster.", size = 13.sp, color = c.softInk) }
            }
        }
    }
    Coming(running && !cable && (short || changing)) {
        Row(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.soft).heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (fast[0]) Sign(Icons.Check, 20.dp, c.softInk) else CircularProgressIndicator(Modifier.size(20.dp), c.softInk, 2.5.dp)
            Strong(if (fast[0]) "Direct link, full speed" else "Changing to the direct link", color = c.softInk)
        }
    }
}

/** What the camera app of every phone understands: the way into a Wi-Fi network. */
@Composable
private fun Code(s: Direct.On) {
    val rows by produceState(emptyList<String>(), s.network, s.password) {
        value = withContext(Dispatchers.IO) { runCatching { Core.ask("qr", "text" to "WIFI:T:WPA;S:${s.network};P:${s.password};;").getJSONArray("rows").let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList()) }
    }
    if (rows.isEmpty()) return
    Box(Modifier.fillMaxWidth(), Alignment.Center) {
        Canvas(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(16.dp).size(190.dp).semantics { contentDescription = "Code for joining ${s.network}" }) {
            val n = rows.size
            // Whole dots, so that no thin lines show between them.
            val dot = kotlin.math.floor(size.width / n)
            val edge = (size.width - dot * n) / 2
            rows.forEachIndexed { y, row -> row.forEachIndexed { x, on -> if (on == '#') drawRect(Color(0xFF0B2B19), Offset(edge + x * dot, edge + y * dot), Size(dot, dot)) } }
        }
    }
}

/** For the rare case that the two do not find each other. Closed, because nobody should have to think about it. */
@Composable
fun Trouble(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turned by animateFloatAsState(if (open) 90f else 0f, tween(200), label = "arrow")
    Card {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.semantics { selected = open }.heightIn(min = 54.dp).padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Say(title, Modifier.weight(1f), color = c.dim)
            Sign(Icons.Next, 18.dp, c.dim, modifier = Modifier.graphicsLayer { rotationZ = turned })
        }
        Coming(open) { Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp), Arrangement.spacedBy(10.dp), content = content) }
    }
}

/** Being open is all it takes: this phone makes the connection, and whoever sends comes to it. */
@Composable
fun Receive(onUsb: () -> Unit, onBack: () -> Unit) = Column(Modifier.fillMaxSize().background(c.body)) {
    val app = LocalContext.current.applicationContext as android.app.Application
    DisposableEffect(Unit) {
        Reach.receive(app, true)
        onDispose { Reach.receive(app, false) }
    }
    val need = rememberNeed()
    val s = Direct.state
    val ready = need == null && (s is Direct.On || Direct.into != null)
    TopBar("Receive", Icons.Back, "Back", onBack, { UsbButton(onUsb) })
    Page(last = true) {
        Column {
            Missing(need)
            Radar(emptyList(), emptySet()) {}
            Column(Modifier.fillMaxWidth().animateContentSize(tween(240, easing = Settling)), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Strong(if (need != null) "Not ready yet" else if (ready) "Ready to receive" else if (s is Direct.Failed) "Visible on the same Wi-Fi" else "Getting ready", size = 22.sp, align = TextAlign.Center)
                Say(if (s is Direct.Failed) s.why else "On the other device press Send and choose ${Model.name}.", color = c.dim, align = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
        Trouble("The other device does not find this one?") {
            Say("Both need DaddyFiles open, with Wi-Fi and Bluetooth on.", size = 14.sp, color = c.dim)
            (s as? Direct.On)?.let {
                Say("A phone without Bluetooth can point its camera at this code and join.", size = 14.sp, color = c.dim)
                Code(it)
            }
            if (Model.addresses.isNotEmpty()) Say("On the same Wi-Fi this address also works: ${Model.addresses.joinToString(" or ")}", size = 14.sp, color = c.dim)
        }
    }
}
