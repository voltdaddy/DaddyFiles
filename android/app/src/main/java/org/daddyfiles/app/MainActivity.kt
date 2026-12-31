package org.daddyfiles.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How far in a screen lies. Going in comes from the right and over the old one, going back uncovers what was below. */
enum class Screen(val depth: Int) { Home(0), Received(0), History(0), Settings(0), SendTo(1), SendUsb(2), Transfers(3), Receive(1), ReceiveUsb(2), Setup(1), SendScan(2), ShowCode(2);

    /** Where the arrow at the top and the back button lead. */
    val back get() = when (this) { SendUsb, SendScan -> SendTo; ReceiveUsb, ShowCode -> Receive; else -> Home }
}

private val pages = Screen.entries.filter { it.depth == 0 }

/** What is in front: a screen, or the question whether something may come in. */
private data class Front(val screen: Screen, val question: Transfer?) {
    /** The four pages of the menu are one place here. Between them only what lies below changes. */
    val key: Any get() = question?.key ?: if (screen.depth == 0) Unit else screen
    val depth get() = if (question != null) 4 else screen.depth
    val base get() = question == null && screen.depth == 0
}

/** The old screen stays whole until the new one covers it, so nothing ever shines through. */
private fun change(from: Front, to: Front) = when {
    // The pages of the menu always lie below, ready made. Whatever is above them only has to go.
    to.base -> ContentTransform(EnterTransition.None, slideOutHorizontally(tween(220, easing = Settling)) { it / 7 } + fadeOut(tween(170)), -1f, null)
    to.depth > from.depth -> ContentTransform(slideInHorizontally(tween(240, easing = Settling)) { it / 7 } + fadeIn(tween(150)), fadeOut(snap(240)), to.depth.toFloat(), null)
    to.depth < from.depth -> ContentTransform(EnterTransition.None, slideOutHorizontally(tween(220, easing = Settling)) { it / 7 } + fadeOut(tween(170)), to.depth.toFloat(), null)
    else -> ContentTransform(fadeIn(tween(190)), fadeOut(snap(190)), to.depth.toFloat(), null)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Model.start(application)
        setContent {
            val dark = Model.dark ?: isSystemInDarkTheme()
            LaunchedEffect(dark) {
                val clear = Color.Transparent.value.toInt()
                enableEdgeToEdge(SystemBarStyle.dark(clear), if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear))
            }
            AppTheme(dark) { Root() }
        }
    }

    override fun onStart() {
        super.onStart()
        Model.setVisible(true, this)
    }

    override fun onStop() {
        super.onStop()
        Model.setVisible(false, this)
    }
}

@Composable
private fun Root() {
    var screen by rememberSaveable { mutableStateOf(if (Model.ready) Screen.Home else Screen.Setup) }
    val keep = rememberSaveableStateHolder()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val top = screen == Screen.Home || screen == Screen.Received || screen == Screen.History || screen == Screen.Settings
    fun menu() = scope.launch { drawer.open() }

    // An accepted transfer shows itself.
    val receiving = Model.going.filter { !it.sending && it.state in setOf("checking", "moving") }.map { it.key }
    val question = Model.asking
    // The keyboard of a search does not follow to the next page.
    val focus = LocalFocusManager.current
    LaunchedEffect(screen, question != null) { if (screen.depth > 0 || question != null) focus.clearFocus() }
    LaunchedEffect(question != null) { if (question != null && drawer.isOpen) drawer.close() }
    var shown by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(receiving) {
        if (receiving.any { it !in shown }) screen = Screen.Transfers
        shown = shown + receiving
    }

    Box(Modifier.fillMaxSize().background(c.card).imePadding().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); Touches.last = SystemClock.uptimeMillis() } }
    }) {
        Model.failure?.let {
            Say("DaddyFiles could not start: $it", Modifier.statusBarsPadding().padding(24.dp))
            return@Box
        }
        ModalNavigationDrawer({ Menu(screen) { screen = it; scope.launch { drawer.close() } } }, drawerState = drawer, gesturesEnabled = top && question == null) {
            val now = Front(screen, question)
            var covered by remember { mutableStateOf(false) }
            LaunchedEffect(now.base) {
                if (!now.base) delay(320)
                covered = !now.base
            }
            var below by rememberSaveable { mutableStateOf(Screen.Home) }
            if (screen.depth == 0) below = screen
            Box(Modifier.fillMaxSize().layout { m, limits ->
                val p = m.measure(limits)
                layout(p.width, p.height) { if (now.base || !covered) p.place(0, 0) }
            }) {
                Kept(pages, below, Modifier.fillMaxSize(), 2600, 0f, { now.base }) { s, front ->
                    when (s) {
                        Screen.Received -> Received(front && now.base, ::menu) { screen = Screen.SendTo }
                        Screen.History -> History(::menu)
                        Screen.Settings -> Settings(::menu)
                        else -> Home(front && now.base, ::menu, { screen = Screen.SendTo }, { screen = Screen.Receive }, { screen = Screen.Transfers })
                    }
                }
            }
            AnimatedContent(now, Modifier.fillMaxSize(), transitionSpec = { change(initialState, targetState) }, contentKey = { it.key }, label = "screen") { front ->
                front.question?.let { t ->
                    // With a yes the next screen lies ready below this one.
                    Asking(t) { yes, always ->
                        if (yes) {
                            shown = shown + t.key
                            screen = Screen.Transfers
                        }
                        Model.answer(t, yes, always)
                    }
                    return@AnimatedContent
                }
                keep.SaveableStateProvider(front.screen) {
                when (front.screen) {
                    Screen.SendTo -> SendTo({ screen = Screen.Home }, { screen = Screen.SendScan }, { screen = Screen.SendUsb }) { screen = Screen.Transfers }
                    Screen.SendScan -> Scan({ screen = Screen.SendTo }) { screen = Screen.Transfers }
                    Screen.ShowCode -> ShowCode { screen = Screen.Receive }
                    Screen.SendUsb -> UsbPage(true, { screen = Screen.SendTo }) { screen = Screen.Transfers }
                    Screen.ReceiveUsb -> UsbPage(false, { screen = Screen.Receive })
                    Screen.Transfers -> Transfers({ screen = Screen.Home }) { screen = Screen.Home }
                    Screen.Receive -> Receive({ screen = Screen.ShowCode }, { screen = Screen.ReceiveUsb }) { screen = Screen.Home }
                    Screen.Setup -> Setup {
                        Model.begin()
                        screen = Screen.Home
                    }
                    else -> Box(Modifier.fillMaxSize())
                }
                }
            }
        }
        BackHandler(screen != Screen.Home && screen != Screen.Setup && !drawer.isOpen) { screen = screen.back }
        BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }
        BackHandler(question != null) { question?.let { Model.answer(it, false) } }

        var last by remember { mutableStateOf("") }
        LaunchedEffect(Model.note) {
            last = Model.note ?: return@LaunchedEffect
            delay(2500L + 40L * last.length)
            Model.note = null
        }
        AnimatedVisibility(Model.note != null, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(20.dp, 90.dp), fadeIn(), fadeOut()) {
            Say(Model.note ?: last, Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xFF16211B)).padding(18.dp, 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, 14.sp, Color.White)
        }
    }
}

@Composable
private fun Menu(at: Screen, onPick: (Screen) -> Unit) = ModalDrawerSheet(Modifier.width(300.dp), RoundedCornerShape(0.dp, 24.dp, 24.dp, 0.dp), c.card, windowInsets = androidx.compose.foundation.layout.WindowInsets(0)) {
    Column(Modifier.fillMaxWidth().background(c.bar).statusBarsPadding().padding(22.dp, 20.dp)) {
        Say("DaddyFiles", size = 25.sp, color = Color.White, weight = FontWeight.Bold)
        Say("This device: ${Model.name}", size = 14.sp, color = Color.White, lines = 1)
    }
    Column(Modifier.padding(12.dp, 14.dp), Arrangement.spacedBy(4.dp)) {
        listOf(Triple(Screen.Home, "Transfer", Icons.Swap), Triple(Screen.Received, "Received", Icons.Receive), Triple(Screen.History, "History", Icons.Clock), Triple(Screen.Settings, "Settings", Icons.Dials)).forEach { (screen, name, icon) ->
            val on = at == screen
            Row(
                Modifier.fillMaxWidth().clip(CircleShape).background(if (on) c.soft else Color.Transparent).clickable(role = Role.Tab) { onPick(screen) }.semantics { selected = on }.heightIn(min = 54.dp).padding(horizontal = 18.dp),
                Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
            ) {
                Sign(icon, tint = if (on) c.softInk else c.text)
                Strong(name, size = 16.sp, color = if (on) c.softInk else c.text)
            }
        }
    }
    Spacer(Modifier.weight(1f))
    Column(Modifier.navigationBarsPadding().padding(22.dp, 20.dp), Arrangement.spacedBy(3.dp)) {
        Hint("Free and open source. No ads.")
        Strong("A VoltDaddy production", size = 13.sp, color = c.text)
    }
}
