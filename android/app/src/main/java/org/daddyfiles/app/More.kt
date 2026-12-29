package org.daddyfiles.app

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun History(onMenu: () -> Unit) = Column(Modifier.fillMaxSize().background(c.body)) {
    TopBar("History", Icons.Menu, "Menu", onMenu)
    if (Model.history.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Say("What you send and receive is listed here.", color = c.dim, align = TextAlign.Center) }
        return@Column
    }
    LazyColumn(Modifier.weight(1f).aboveButtons(), contentPadding = PaddingValues(14.dp, 14.dp, 14.dp, 14.dp + lineRoom()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(Model.history) { h ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card).heightIn(min = 72.dp).padding(16.dp, 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Disc(if (h.sending) Icons.Up else Icons.Down, 42.dp)
                Column(Modifier.weight(1f)) {
                    Strong("${plural(h.files, "file")}, ${size(h.total)}", lines = 1)
                    Hint("${if (h.sending) "To" else "From"} ${h.name}, ${dayName(h.time).lowercase()}${if (h.failed > 0) ", ${h.failed} not sent" else ""}", lines = 1)
                }
                Strong(if (h.speed > 0) "${size(h.speed)}/s" else "Instant", size = 14.sp, color = c.green)
            }
        }
        item { Pill("Clear history", Modifier.fillMaxWidth().padding(top = 8.dp)) { Model.clearHistory() } }
    }
}

@Composable
fun Settings(onMenu: () -> Unit) {
    val focus = LocalFocusManager.current
    var name by remember(Model.name) { mutableStateOf(Model.name) }
    Column(Modifier.fillMaxSize().background(c.body)) {
        TopBar("Settings", Icons.Menu, "Menu", onMenu)
        Page(last = true) {
            Card(pad = 16.dp, gap = 8.dp) {
                Strong("Name of this device")
                Hint("Others see it when they look for you")
                fun save() {
                    Model.rename(name)
                    focus.clearFocus()
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Entry(name, { name = it.take(40) }, "Name", Modifier.weight(1f), onDone = ::save)
                    Pill("Save", enabled = name.isNotBlank() && name.trim() != Model.name, tall = 48.dp, onClick = ::save)
                }
            }
            Card(pad = 16.dp, gap = 16.dp) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Strong("Dark colours")
                        Hint("Easier on the eyes at night")
                    }
                    Toggle(Model.dark ?: isSystemInDarkTheme()) { Model.setDark(it) }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Strong("Save in")
                    Say("Download/DaddyFiles", color = c.dim)
                }
            }
            if (Model.peers.isNotEmpty()) Card(pad = 16.dp, gap = 12.dp) {
                Column {
                    Strong("Confirmed devices")
                    Hint("Switched on: takes files from it without asking")
                }
                Model.peers.forEach { p ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                        Say(p.name, Modifier.weight(1f), lines = 1)
                        RoundButton(Icons.Close, "Forget ${p.name}", tint = c.dim) { Model.forgetPeer(p) }
                        Toggle(p.autoAccept) { Model.autoAccept(p, it) }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.soft).padding(18.dp), Arrangement.spacedBy(4.dp)) {
                Strong("Free and open source", size = 18.sp, color = c.softInk)
                Say("No ads, no account, no tracking. Your files go straight from one device to the other and never touch a server.", color = c.softInk)
            }
        }
    }
}
