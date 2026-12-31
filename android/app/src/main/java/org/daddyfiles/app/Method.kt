package org.daddyfiles.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** How the files go. `Direct` is Wi-Fi Direct or a hotspot, whichever is faster that way: a wrong choice there costs three quarters of the speed. */
enum class Method { Auto, Direct, Router }

/** Which way it will really be. `Either`: it begins over the router and changes to the direct link when that is faster. */
enum class Route { Direct, Router, Either }

/** The names of several devices as one says them. */
private fun List<Device>.names() = joinToString(" and ") { it.name }

/** The same that `Reach` will do, so that it can be said before. */
fun routeOf(method: Method, to: List<Device>, bytes: Long): Route? = when {
    to.isEmpty() -> null
    method == Method.Router -> Route.Router
    method == Method.Direct || to.any { !it.near } -> Route.Direct
    bytes < Reach.WORTH -> Route.Router
    to.size == 1 && to[0].heard?.door != null -> Route.Direct
    else -> Route.Either
}

/** Who loses the internet, and for how long. Phones keep theirs: they can be in two networks at once, a PC cannot. */
fun internetOf(route: Route, to: List<Device>): String {
    val pcs = to.filter { !it.phone }
    val has = if (pcs.size > 1) "have" else "has"
    return when {
        route == Route.Router || pcs.isEmpty() -> "Everybody keeps the internet."
        route == Route.Direct -> "${pcs.names()} $has no internet until the files are done. With a network cable it stays."
        else -> "${pcs.names()} may change to the direct link. Then ${if (pcs.size > 1) "they have" else "it has"} no internet until the files are done."
    }
}

/** Why this way is not possible now, or `null`. */
fun obstacle(method: Method, to: List<Device>): String? = to.filter { !it.near }.takeIf { method == Method.Router && it.isNotEmpty() }?.let { "${it.names()} ${if (it.size > 1) "are" else "is"} not on the same Wi-Fi." }

/** From what was measured the last time that way. Without that nothing is promised. */
private fun timeOf(route: Route?, bytes: Long): String {
    val pace = Model.pace(route != Route.Router)
    return if (route == null || pace <= 0 || bytes < 5_000_000) "" else "about ${duration(bytes.toDouble() / pace)}"
}

/** Above the button for sending: how the files go, how long that takes, and who has no internet meanwhile. */
@Composable
fun MethodRow(to: List<Device>, bytes: Long) {
    var open by remember { mutableStateOf(false) }
    val route = routeOf(Model.method, to, bytes)
    Column(Modifier.fillMaxWidth().background(c.card)) {
        Line()
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = true }.semantics { contentDescription = "Method: ${Model.method}" }.heightIn(min = 50.dp).padding(horizontal = 18.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Say("Method", color = c.dim)
            Strong(Model.method.name)
            Say(timeOf(route, bytes), Modifier.weight(1f), 14.sp, c.dim, lines = 1, align = androidx.compose.ui.text.style.TextAlign.End)
            Sign(Icons.Next, 16.dp, c.green, modifier = Modifier.graphicsLayer { rotationZ = -90f })
        }
        val last = remember { arrayOf("") }
        if (route != null) last[0] = obstacle(Model.method, to) ?: internetOf(route, to)
        Coming(route != null) { Say(last[0], Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 10.dp), 13.sp, if (route == Route.Router || to.all { it.phone }) c.dim else c.text) }
    }
    if (open) Methods(to, bytes) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Methods(to: List<Device>, bytes: Long, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onClose, sheetState = sheet, containerColor = c.card, contentColor = c.text) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 22.dp), Arrangement.spacedBy(9.dp)) {
            Strong("How should the files go?", Modifier.padding(start = 6.dp, bottom = 5.dp), 19.sp)
            for (m in Method.entries) {
                val on = m == Model.method
                val why = obstacle(m, to)
                val shape = RoundedCornerShape(18.dp)
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(if (on) c.soft else c.card).border(if (on) 2.dp else 1.dp, if (on) c.green else c.line, shape)
                        .clickable(why == null, role = Role.RadioButton) {
                            Model.choose(m)
                            scope.launch { sheet.hide() }.invokeOnCompletion { onClose() }
                        }.semantics { selected = on }.alpha(if (why == null) 1f else 0.6f).padding(horizontal = 16.dp, vertical = 13.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Strong(m.name, size = 17.sp, color = if (on) c.softInk else c.text)
                            Say(timeOf(routeOf(m, to, bytes), bytes), size = 13.sp, color = c.dim)
                        }
                        Say(
                            why ?: when (m) {
                                Method.Auto -> "Always takes the fastest way."
                                Method.Direct -> "From one device to the other, without a router. Usually the fastest."
                                Method.Router -> "Over the Wi-Fi that all of them are in. Usually slower."
                            },
                            size = 14.sp, color = if (on) c.softInk else c.dim,
                        )
                        if (why == null) routeOf(m, to, bytes)?.let { Say(internetOf(it, to), size = 14.sp, color = if (on) c.softInk else c.text) }
                    }
                    Tick(on)
                }
            }
        }
    }
}
