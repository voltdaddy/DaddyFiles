package org.daddyfiles.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.height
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

/** A page of cards that scrolls. */
@Composable
fun ColumnScope.Page(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.weight(1f).fillMaxWidth(), Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp), Arrangement.spacedBy(12.dp), content = content)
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
                GoFaster(open)
                AnimatedContent(all.size == 1, transitionSpec = { softly() }, label = "how many") { one -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { if (one) One(all[0]) else Several(all) } }
            }
        }
        BottomBar {
            val stopped = all.filter { it.canContinue }
            AnimatedContent(if (open.isNotEmpty()) 0 else if (stopped.isNotEmpty()) 1 else 2, Modifier.weight(1f), transitionSpec = { softly() }, label = "buttons") { kind -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { when (kind) {
                0 -> {
                    Pill(if (open.size > 1) "Stop all" else "Stop", Modifier.weight(1f)) { open.forEach(Model::cancel) }
                    val moving = open.filter { it.state == "moving" || it.state == "paused" }
                    // Always in its place, so that nothing moves when the files begin to.
                    val paused = moving.isNotEmpty() && moving.all { it.state == "paused" }
                    Pill((if (paused) "Resume" else "Pause") + if (moving.size > 1) " all" else "", Modifier.weight(1f), true, moving.isNotEmpty()) { moving.forEach { Model.pause(it, !paused) } }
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
    AnimatedContent(step, transitionSpec = { softly() }, label = "step") { s -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { when (s) {
        "meet" -> Notice(Icons.Pc, if (t.state == "connecting") "Connecting to ${t.name}" else "Waiting for ${t.name} to accept", "${plural(t.files, "file")}, ${size(t.total)}", t.peer)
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

/** Below this the router is most likely what holds the files up. */
private const val SLOW = 40_000_000L

/** Tells that there is a faster way, when there is one and it is worth it, and what to press. */
@Composable
private fun GoFaster(open: List<Transfer>) {
    val context = LocalContext.current
    val now by rememberUpdatedState(open)
    var worth by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        var slow = 0
        // Three seconds in a row, and more than ten to go. What was said once stays, so it does not flicker.
        while (!worth) {
            delay(500)
            val speed = now.sumOf { it.speed }
            val left = now.sumOf { it.total - it.done }
            slow = if (speed in 1 until SLOW && left / speed > 10) slow + 1 else 0
            if (slow >= 6) worth = true
        }
    }
    val s = Direct.state
    val known = remember { arrayOfNulls<Transfer>(1) }
    (open.firstOrNull { t -> Model.devices.any { it.id == t.peer } } ?: open.firstOrNull())?.let { known[0] = it }
    val other = known[0] ?: return
    val show = when {
        open.none { it.state != "compare" && it.state != "waiting" } -> false
        s is Direct.On || s is Direct.Starting -> true
        // In the network that another phone makes, it is the short way already.
        else -> worth && Model.addresses.none { it.startsWith("192.168.49.") }
    }
    val phone = Model.devices.firstOrNull { it.id == other.peer }?.phone == true
    fun go() = Direct.start(context, other.sending, forNow = true)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> if (yes) go() else Model.note = "Without this permission Android does not let the app make its own network." }
    Coming(show) { Column(Modifier.padding(bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.soft).animateContentSize(tween(240, easing = Settling)).padding(18.dp), Arrangement.spacedBy(10.dp)) {
        when {
            s is Direct.On && s.joined > 0 -> Strong("On the direct link: the fast way", color = c.softInk)
            s is Direct.On -> {
                Strong("This phone is ready", size = 17.sp, color = c.softInk)
                Say(if (phone) "Point the camera of ${other.name} at this code and join. The files go on by themselves." else "Now press Switch now on ${other.name}. The files go on by themselves.", color = c.softInk)
                if (phone) Code(s)
            }
            else -> {
                Strong("This can go faster", size = 17.sp, color = c.softInk)
                Say(if (s is Direct.Failed) s.why else "The Wi-Fi of the router is the limit here. A direct link between the two is usually several times faster.", color = if (s is Direct.Failed) c.bad else c.softInk)
                Pill(if (s is Direct.Starting) "Getting ready" else "Go faster", Modifier.fillMaxWidth(), true, s !is Direct.Starting) { if (granted(context, Direct.permission())) go() else ask.launch(Direct.permission()) }
            }
        }
    } }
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

/** The network that this phone makes itself. */
@Composable
fun DirectLink(sending: Boolean) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) Direct.start(context, sending) else Model.note = "Without this permission Android does not let the app make its own network."
    }
    Card(Modifier.animateContentSize(tween(240, easing = Settling)), 18.dp, 8.dp) {
        Strong("Direct link, without a router", size = 17.sp)
        when (val s = Direct.state) {
            is Direct.On -> {
                Say(
                    if (s.joined > 0) "${plural(s.joined, "device")} connected. Transfers now take the short way."
                    else "On a PC, open DaddyFiles and connect to this phone. On another phone, point the camera at the code and join the network. Then open DaddyFiles there.",
                    color = c.dim,
                )
                if (s.joined == 0) Code(s)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Say("Network", color = c.dim)
                    Strong(s.network, size = 18.sp, color = c.green)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Say("Password", color = c.dim)
                    Strong(s.password, size = 18.sp, color = c.green)
                }
                Hint(if (s.megahertz >= 5000) "On 5 GHz, the fast band" else "On 2.4 GHz only. This phone does not allow more here.")
                Pill("Stop direct link", Modifier.fillMaxWidth(), tall = 48.dp) { Direct.stop() }
            }
            else -> {
                Say(if (s is Direct.Failed) s.why else "Many times faster than a 2.4 GHz router. The PC leaves its own Wi-Fi meanwhile.", color = if (s is Direct.Failed) c.bad else c.dim)
                Pill(if (s is Direct.Starting) "Starting" else "Start direct link", Modifier.fillMaxWidth(), enabled = s !is Direct.Starting, tall = 48.dp) {
                    if (granted(context, Direct.permission())) Direct.start(context, sending) else ask.launch(Direct.permission())
                }
            }
        }
    }
}

@Composable
fun Receive(onBack: () -> Unit) = Column(Modifier.fillMaxSize().background(c.body)) {
    TopBar("Receive", Icons.Back, "Back", onBack)
    Page {
        Notice(Icons.Phone, "Visible as ${Model.name}", "On the other device, choose what to send, then pick ${Model.name} from the list. You are asked before anything is saved.")
        DirectLink(false)
        Card(pad = 18.dp, gap = 4.dp) {
            Strong("If it does not find this phone")
            Say("Type this address there:", color = c.dim)
            if (Model.addresses.isEmpty()) Strong("Not connected. Turn on Wi-Fi first.", color = c.bad)
            Model.addresses.forEach { Say(it, size = 24.sp, color = c.green, weight = FontWeight.Bold, figures = true) }
        }
    }
}
