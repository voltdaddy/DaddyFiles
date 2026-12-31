package org.daddyfiles.app

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

private val limited = Dispatchers.IO.limitedParallelism(4)

@Composable
fun Home(front: Boolean, onMenu: () -> Unit, onSend: () -> Unit, onReceive: () -> Unit, onTransfers: () -> Unit) {
    val context = LocalContext.current
    var category by rememberSaveable { mutableStateOf(Category.Photos) }
    var folder by rememberSaveable { mutableStateOf(Library.root.path) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var word by rememberSaveable { mutableStateOf("") }
    // Every category and folder that was seen stays ready, so going back to it is instant. Read again quietly meanwhile.
    val (lists, sheets) = Seen.lists to Seen.sheets
    val keep = rememberSaveableStateHolder()
    // Among the files a word is looked for in all folders at once.
    val finding = category == Category.Files && word.isNotBlank()
    val home = Spot(category, folder)
    val spot = if (finding) Spot(category, FOUND) else home
    var allowed by remember { mutableStateOf(category.allowed(context)) }
    var turn by remember { mutableIntStateOf(0) }
    // Coming back from the settings, or from another app that made new files.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { turn++ }
    // The apps that came with the phone: only counted at first, and read when someone wants to see them.
    var systemOpen by rememberSaveable { mutableStateOf(false) }
    var systemCount by rememberSaveable { mutableIntStateOf(0) }
    var system by remember { mutableStateOf<List<Item>?>(null) }
    var looking by remember { mutableStateOf<Item?>(null) }
    // Where the last touch was: the preview grows out of there.
    val touched = remember { floatArrayOf(0f, 0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(category, folder, turn) {
        val old = lists[home.place]
        // What is known already is shown at once, and looked through again only when the movement is over.
        if (old != null) delay(450)
        allowed = category.allowed(context)
        if (!allowed) return@LaunchedEffect
        withContext(limited) { runCatching { Library.load(context, category, File(folder)) }.getOrDefault(emptyList()).takeIf { it != old } }?.let { lists[home.place] = it }
        if (category == Category.Apps) systemCount = withContext(limited) { Library.countSystemApps(context) }
    }
    LaunchedEffect(category, systemOpen) {
        if (category == Category.Apps && systemOpen && system == null) system = withContext(limited) { runCatching { Library.apps(context, true) }.getOrDefault(emptyList()) }
    }
    val view = Model.views.getValue(category)
    val chosen = Model.chosen

    fun open(c: Category) {
        // What was found with a word is not the whole list, so that is made again behind the scenes.
        if (word.isNotBlank() && !finding) lists[home.place]?.let { all ->
            val (place, v) = home.place to view
            scope.launch { sheets[place] = withContext(Dispatchers.Default) { arrange(all, null, v, "", emptyList()) } }
        }
        category = c
        searching = false
        word = ""
        allowed = c.allowed(context)
    }
    // It stays below the other screens, where the back button is not meant for it.
    LaunchedEffect(front) { if (!front) looking = null }
    // The preview has the whole screen, without the keyboard of the search.
    val focus = LocalFocusManager.current
    LaunchedEffect(looking != null) { if (looking != null) focus.clearFocus() }
    BackHandler(front && chosen.isNotEmpty() && !searching) { chosen.clear() }
    BackHandler(front && searching) {
        searching = false
        word = ""
    }
    BackHandler(front && !searching && category == Category.Files && folder != Library.root.path) { folder = File(folder).parent ?: Library.root.path }

    // Sorting ten thousand pictures takes longer than a frame, so it never happens on the thread that draws.
    val list = lists[home.place]
    val more = system.takeIf { category == Category.Apps && systemOpen }
    val own = if (category == Category.Files) "" else word
    LaunchedEffect(home.place, list, more, view.by, view.down, own) {
        if (list == null) return@LaunchedEffect
        val made = listOf(System.identityHashCode(list), System.identityHashCode(more), view.by, view.down, own, LocalDate.now())
        if (sheets[home.place]?.made == made) return@LaunchedEffect
        val sheet = withContext(Dispatchers.Default) { arrange(list, more, view, own, made) }
        if (sheets.size > 40) sheets.keys.filter { it != home.place }.forEach { sheets.remove(it); lists.remove(it) }
        sheets[home.place] = sheet
    }
    // The names of all files are read while somebody looks at the first folder, and again whenever a search begins.
    var names by remember { mutableIntStateOf(0) }
    LaunchedEffect(category == Category.Files, searching, allowed) {
        if (category != Category.Files || !allowed || (!searching && names > 0)) return@LaunchedEffect
        if (searching) sheets.remove(FOUND) else {
            delay(700)
            while (!Touches.calm) delay(120)
        }
        withContext(limited) { runCatching { Library.lookThrough() } }
        names++
    }
    LaunchedEffect(finding, word, names) {
        if (!finding) return@LaunchedEffect
        // Letters that follow each other quickly are looked for together.
        delay(35)
        val (items, count) = withContext(Dispatchers.IO) { runCatching { Library.search(word) }.getOrDefault(emptyList<Item>() to 0) }
        if (sheets[FOUND]?.all != items) sheets[FOUND] = Sheet(listOf(word), listOf((if (count > items.size) "The best ${items.size} of $count" else "$count found") to items), emptyList(), items)
    }
    val shown = sheets[spot.place]?.all.orEmpty()
    // The same ones every time, so that the pages see that nothing is new for them.
    val look = remember { { i: Item -> looking = i } }
    val into = remember {
        { f: String ->
            folder = f
            searching = false
            word = ""
        }
    }
    val again = remember { { turn++; Unit } }
    val systemApps = remember(systemCount, systemOpen, system == null) { SystemApps(systemCount, systemOpen, systemOpen && system == null) { systemOpen = !systemOpen } }
    // The other categories get ready while nobody waits for them.
    LaunchedEffect(Unit) {
        delay(600)
        for (k in Category.entries) {
            val place = Spot(k, folder).place
            if (place in lists || !k.allowed(context)) continue
            val items = withContext(limited) { runCatching { Library.load(context, k, File(folder)) }.getOrDefault(emptyList()) }
            if (k == Category.Apps && systemCount == 0) systemCount = withContext(limited) { Library.countSystemApps(context) }
            if (place in lists) continue
            val v = Model.views.getValue(k)
            val sheet = withContext(Dispatchers.Default) { arrange(items, null, v, "", listOf(System.identityHashCode(items), System.identityHashCode(null), v.by, v.down, "", LocalDate.now())) }
            if (place in lists) continue
            lists[place] = items
            sheets[place] = sheet
        }
    }

    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (looking == null) {
                    touched[0] = down.position.x
                    touched[1] = down.position.y
                }
            }
        },
    ) {
    Column(Modifier.fillMaxSize().background(c.body)) {
        TopBar(
            "Transfer", Icons.Menu, "Menu", onMenu,
            actions = {
                val count = remember { intArrayOf(0) }
                if (chosen.isNotEmpty()) count[0] = chosen.size
                AnimatedVisibility(chosen.isNotEmpty(), enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) { Row(
                    Modifier.clip(CircleShape).clickable(role = Role.Button) { chosen.clear() }.heightIn(min = 44.dp).padding(horizontal = 14.dp).semantics { contentDescription = "Clear ${count[0]} selected" },
                    Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
                ) {
                    Sign(Icons.Close, 17.dp, Color.White)
                    Strong("${count[0]} selected", size = 14.sp, color = Color.White)
                } }
            },
        ) { Categories(category, ::open) }
        RunningStrip(onTransfers)
        Tools(category.one, category.many, category.timed, category != Category.Contacts, category == Category.Apps, view, { Model.setView(category, it) }, if (allowed && sheets[spot.place] == null) -1 else shown.size, searching, word, { word = it }, { searching = it; if (!it) word = "" }, if (category == Category.Files) "Search all files" else "Search ${category.many}") {
            val all by remember(shown) { derivedStateOf { shown.isNotEmpty() && shown.all { it.id in Model.chosen } } }
            Row(
                Modifier.clip(CircleShape).clickable(role = Role.Checkbox) { if (all) shown.forEach { Model.chosen.remove(it.id) } else Model.choose(shown.filter { it.id !in Model.chosen }) }
                    .semantics { selected = all; contentDescription = "Select all" }.heightIn(min = 44.dp).padding(horizontal = 8.dp),
                Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
            ) {
                Tick(all, 22.dp, 7.dp)
                Strong("All", size = 14.sp)
            }
        }
        Kept(Category.entries, category, Modifier.weight(1f).fillMaxWidth(), 700, 0.2f, { it.name in sheets || Spot(it, folder).place in sheets || !it.allowed(context) }) { k, front ->
            val open = if (front) allowed else remember(turn) { k.allowed(context) }
            val said = if (front) word else ""
            if (k != Category.Files) keep.SaveableStateProvider(k.name) { Shelf(Spot(k, ""), front, open, said, systemApps.takeIf { k == Category.Apps }, look, into, again) }
            // Among the files, a folder comes out of the one it lies in.
            else AnimatedContent(
                if (finding) FOUND else folder, Modifier.fillMaxSize(), label = "folder",
                transitionSpec = {
                    if (targetState == FOUND || initialState == FOUND) return@AnimatedContent fadeIn(tween(160)) togetherWith fadeOut(tween(110))
                    val way = if (targetState.length > initialState.length) 1 else -1
                    (slideInHorizontally(tween(230, easing = Settling)) { it / 5 * way } + fadeIn(tween(160))) togetherWith (slideOutHorizontally(tween(230, easing = Settling)) { -it / 5 * way } + fadeOut(tween(140)))
                },
            ) { f -> keep.SaveableStateProvider(f) { Shelf(Spot(k, f), front, open, said, null, look, into, again) } }
        }
        BottomBar {
            Pill("Receive", Modifier.weight(2f), icon = Icons.Receive, tall = 54.dp, onClick = onReceive)
            val bytes = chosen.values.sumOf { it.size }
            Pill(if (bytes > 0) "Send ${size(bytes)}" else "Send", Modifier.weight(3f), true, chosen.isNotEmpty(), Icons.Send, 54.dp, onSend)
        }
    }
    looking?.let { Preview(shown, it, Offset(touched[0], touched[1])) { looking = null } }
    }
}

/** One category, or one folder of the files. `front` is false while it waits out of sight. */
@Composable
private fun Shelf(s: Spot, front: Boolean, open: Boolean, word: String, system: SystemApps?, onLook: (Item) -> Unit, onFolder: (String) -> Unit, onAgain: () -> Unit) {
    val k = s.category
    val sheet = Seen.sheets[s.place]
    val there by animateFloatAsState(if (open && sheet == null) 0f else 1f, tween(160), label = "there")
    Column(Modifier.fillMaxSize()) {
        if (k == Category.Files && open && s.folder != Library.root.path && s.folder != FOUND) Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { onFolder(File(s.folder).parent ?: Library.root.path) }.heightIn(min = 44.dp).padding(horizontal = 16.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            Sign(Icons.Back, 20.dp, c.green)
            Strong(File(s.folder).relativeTo(Library.root).path, size = 14.sp, lines = 1)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (open && sheet == null) Waiting(Modifier.align(Alignment.Center))
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = there }) {
                when {
                    !open -> Permission(k, onAgain)
                    sheet == null -> {}
                    sheet.all.isEmpty() && k != Category.Apps -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Strong(if (word.isBlank()) "No ${k.many} here" else "Nothing called “$word”", size = 18.sp, align = TextAlign.Center)
                        if (word.isNotBlank()) Say(if (s.folder == FOUND) "No file or folder on this phone has it in its name." else "Try a shorter word, or another category.", color = c.dim, align = TextAlign.Center)
                    }
                    else -> Things(k, front, Model.views.getValue(k).let { if (s.folder == FOUND) it.copy(mode = Mode.List) else it }, sheet, system, onLook, onFolder, s.folder == FOUND)
                }
            }
        }
    }
}

/** Outlives the screen, so that coming back from a transfer finds everything as it was. */
private object Seen {
    val lists = mutableStateMapOf<String, List<Item>>()
    val sheets = mutableStateMapOf<String, Sheet>()
}

/** In the place of a folder: what a search among the files has found. No folder can be called like this. */
private const val FOUND = "?"

/** Where somebody is: a category, and among the files a folder. */
private data class Spot(val category: Category, val folder: String) {
    val place get() = if (category == Category.Files) folder else category.name
}

/** A list in the order in which it is shown, made ready in the background. `made` tells from what. */
private class Sheet(val made: List<Any?>, val groups: List<Pair<String, List<Item>>>, val system: List<Item>, val all: List<Item>)

private class SystemApps(val count: Int, val open: Boolean, val loading: Boolean, val onToggle: () -> Unit)

fun ViewOptions.order(): Comparator<Item> {
    val order: Comparator<Item> = when (by) {
        SortBy.Default, SortBy.Name -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        SortBy.Duration -> compareBy { it.seconds }
        SortBy.Size -> compareBy { it.size }
        SortBy.Date -> compareBy { it.modified }
    }
    return if (down) order.reversed() else order
}

private fun arrange(list: List<Item>, system: List<Item>?, view: ViewOptions, word: String, made: List<Any?>): Sheet {
    val by = compareBy<Item> { !it.folder }.then(view.order())
    fun List<Item>.sorted() = filter { word.isBlank() || it.name.contains(word.trim(), true) }.sortedWith(by)
    val (mine, theirs) = list.sorted() to system.orEmpty().sorted()
    // The name of a day is made once for the day, not once for each picture.
    val (folders, rest) = mine.partition { it.folder }
    val groups = if (view.by == SortBy.Date) listOf("Folders" to folders).filter { folders.isNotEmpty() } + rest.groupBy { day(it.modified) }.map { (_, items) -> dayName(items[0].modified) to items } else listOf("" to mine)
    return Sheet(made, groups, theirs, mine + theirs)
}

/** Shows that something is still moving, and leads back to it. */
@Composable
private fun RunningStrip(onClick: () -> Unit) {
    val now = Model.going.filter { !it.ended || it.canContinue }
    val last = remember { arrayOf(now) }
    if (now.isNotEmpty()) last[0] = now
    val active = last[0]
    if (active.isEmpty()) return
    val moving = active.filter { !it.ended }
    Coming(now.isNotEmpty()) { Row(Modifier.fillMaxWidth().background(c.soft).clickable(role = Role.Button, onClick = onClick).heightIn(min = 46.dp).padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Strong(if (moving.isEmpty()) "${plural(active.size, "transfer")} not finished" else if (moving.size == 1) (if (moving[0].sending) "Sending to " else "Receiving from ") + moving[0].name else "${moving.size} transfers running", Modifier.weight(1f), 14.sp, c.softInk, 1)
        Strong(if (moving.isEmpty()) "Continue" else "${size(moving.sumOf { it.speed })}/s", size = 14.sp, color = c.softInk)
    } }
}

@Composable
private fun Categories(at: Category, onPick: (Category) -> Unit) {
    // One white pill that slides under the chosen tab. Read only while drawing.
    val slid = animateFloatAsState(at.ordinal.toFloat(), spring(0.85f, 420f), label = "tab")
    val tab = c.tab
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 10.dp).drawBehind {
        val pill = Size(50.dp.toPx(), 34.dp.toPx())
        val middle = size.width / Category.entries.size * (slid.value + 0.5f)
        drawRoundRect(tab, Offset((if (layoutDirection == LayoutDirection.Rtl) size.width - middle else middle) - pill.width / 2, 4.dp.toPx()), pill, CornerRadius(pill.height / 2))
    }) {
    for (k in Category.entries) {
        val on = k == at
        val ink by animateColorAsState(if (on) c.tabInk else Color.White, tween(180), label = "ink")
        val count = Model.chosen.values.count { it.category == k }
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Tab) { onPick(k) }.semantics { selected = on }.padding(vertical = 4.dp),
            Arrangement.spacedBy(5.dp), Alignment.CenterHorizontally,
        ) {
            Box {
                Box(Modifier.size(50.dp, 34.dp), Alignment.Center) { Sign(Icons[k], 22.dp, ink) }
                if (count > 0) Box(Modifier.align(Alignment.TopEnd).offset(4.dp, (-4).dp).heightIn(min = 19.dp).widthIn(min = 19.dp).clip(CircleShape).background(Color(0xFFFFD75E)).padding(horizontal = 5.dp), Alignment.Center) {
                    Say("$count", size = 12.sp, color = Color(0xFF2B2200), weight = FontWeight.Bold)
                }
            }
            Say(k.name, size = 12.sp, color = Color.White, weight = if (on) FontWeight.Bold else FontWeight.Medium, lines = 1)
        }
    }
    }
}

/** Search, sort and view, and at the end what else a list needs. */
@Composable
fun Tools(
    one: String, many: String, timed: Boolean, sized: Boolean, plain: Boolean, view: ViewOptions, onView: (ViewOptions) -> Unit, count: Int,
    searching: Boolean, word: String, onWord: (String) -> Unit, onSearch: (Boolean) -> Unit, hint: String = "Search $many", end: @Composable () -> Unit = {},
) = Column(Modifier.background(c.card)) {
    Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Box(Modifier.size(44.dp), Alignment.Center) { Sign(Icons.Search, 21.dp, c.dim) }
            BasicTextField(word, onWord, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = hint }, singleLine = true, textStyle = TextStyle(c.text, 16.sp), cursorBrush = SolidColor(c.green)) { inner ->
                if (word.isEmpty()) Say(hint, size = 16.sp, color = c.dim)
                inner()
            }
            RoundButton(Icons.Close, "Close search") { onSearch(false) }
            return@Row
        }
        RoundButton(Icons.Search, "Search") { onSearch(true) }
        Say(if (count < 0) "Loading" else plural(count, one, many), Modifier.weight(1f), 14.sp, c.dim, lines = 1)
        SortMenu(timed, sized, plain, view, onView)
        ViewMenu(view, onView)
        end()
    }
    Line()
}

@Composable
private fun SortMenu(timed: Boolean, sized: Boolean, plain: Boolean, view: ViewOptions, onView: (ViewOptions) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.clip(CircleShape).background(if (open) c.soft else Color.Transparent).clickable(role = Role.DropdownList) { open = true }.semantics { contentDescription = "Sort by ${view.by}" }.heightIn(min = 44.dp).padding(horizontal = 10.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        Sign(if (view.by == SortBy.Default) Icons.List else if (view.down) Icons.Down else Icons.Up, 19.dp, c.green)
        Strong(view.by.name, size = 14.sp)
    }
    DropdownMenu(open, { open = false }, shape = RoundedCornerShape(18.dp), containerColor = c.card) {
        for (by in SortBy.entries) {
            if (by == SortBy.Default && !plain) continue
            val on = by == view.by
            val off = (by == SortBy.Duration && !timed) || (by == SortBy.Size && !sized)
            val down = if (on) view.down else by != SortBy.Name
            val note = when {
                off && by == SortBy.Duration -> "Only for videos and music"
                off -> "Not for contacts"
                else -> when (by) {
                    SortBy.Default -> "Names and sizes"
                    SortBy.Name -> if (down) "Z to A" else "A to Z"
                    SortBy.Duration -> if (down) "Longest first" else "Shortest first"
                    SortBy.Size -> if (down) "Largest first" else "Smallest first"
                    SortBy.Date -> if (down) "Newest first" else "Oldest first"
                }
            }
            Row(
                Modifier.padding(horizontal = 8.dp).width(220.dp).clip(RoundedCornerShape(12.dp)).background(if (on) c.soft else Color.Transparent)
                    .clickable(!off, role = Role.RadioButton) { onView(if (by == SortBy.Default) view.copy(by = by, down = false, mode = Mode.List) else view.copy(by = by, down = if (on) !view.down else by != SortBy.Name)) }.semantics { selected = on }.heightIn(min = 52.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ink = (if (on) c.softInk else c.text).copy(alpha = if (off) 0.45f else 1f)
                Column(Modifier.weight(1f)) {
                    Strong(by.name, color = ink)
                    Say(note, size = 13.sp, color = ink)
                }
                if (on) Sign(if (by == SortBy.Default) Icons.Check else if (view.down) Icons.Down else Icons.Up, 20.dp, ink)
            }
        }
    }
}

private val sizeNames = mapOf(2 to "Extra large", 3 to "Large", 4 to "Medium", 5 to "Small", 6 to "Very small")

@Composable
private fun ViewMenu(view: ViewOptions, onView: (ViewOptions) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    val icons = mapOf(Mode.Grid to Icons.Grid, Mode.List to Icons.List, Mode.Compact to Icons.Compact)
    RoundButton(icons.getValue(view.mode), "View options", tint = c.green, fill = if (open) c.soft else Color.Transparent) { open = true }
    DropdownMenu(open, { open = false }, shape = RoundedCornerShape(18.dp), containerColor = c.card) {
        Column(Modifier.width(312.dp).padding(horizontal = 14.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                for (m in Mode.entries) {
                    val on = m == view.mode
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (on) c.soft else Color.Transparent).border(if (on) 2.dp else 1.dp, if (on) c.green else c.line, RoundedCornerShape(14.dp))
                            .clickable(role = Role.RadioButton) { onView(view.copy(mode = m)) }.semantics { selected = on }.padding(vertical = 11.dp),
                        Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
                    ) {
                        Sign(icons.getValue(m), 28.dp, if (on) c.softInk else c.text)
                        Strong(m.name, size = 14.sp, color = if (on) c.softInk else c.text)
                    }
                }
            }
            if (view.mode == Mode.Grid) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Strong("Items in a row", size = 14.sp)
                    Say(sizeNames[view.columns].orEmpty(), size = 14.sp, color = c.dim)
                }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.body).padding(3.dp)) {
                    for (n in 2..6) {
                        val on = n == view.columns
                        Box(
                            Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(11.dp)).background(if (on) c.green else Color.Transparent)
                                .clickable(role = Role.RadioButton) { onView(view.copy(columns = n)) }.semantics { selected = on; contentDescription = "$n in a row" },
                            Alignment.Center,
                        ) { Strong("$n", size = 16.sp, color = if (on) c.onGreen else c.text) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Permission(category: Category, onDone: () -> Unit) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        onDone()
        // Android asks only twice. After that only the settings help.
        if (got.isNotEmpty() && got.values.none { it }) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
    Column(Modifier.fillMaxSize().padding(28.dp), Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Disc(Icons[category], 84.dp)
        Strong(if (category == Category.Files) "Allow access to your files" else "Allow access to your ${category.many}", size = 21.sp, align = TextAlign.Center)
        Say(
            if (category == Category.Files) "Android opens a page where you can switch it on for DaddyFiles. It is needed to show and send any kind of file."
            else "It is needed to show them here. Only what you choose is sent, and only to the devices you choose.",
            color = c.dim, align = TextAlign.Center,
        )
        Pill("Allow", Modifier.padding(top = 10.dp).widthIn(min = 180.dp), true) {
            if (category == Category.Files && Build.VERSION.SDK_INT >= 30) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
            } else {
                ask.launch(category.permissions().ifEmpty { listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE) }.toTypedArray())
            }
        }
    }
}

@Composable
private fun Things(category: Category, front: Boolean, view: ViewOptions, sheet: Sheet, system: SystemApps?, onLook: (Item) -> Unit, onFolder: (String) -> Unit, found: Boolean = false) {
    val groups = sheet.groups
    val dated = groups.firstOrNull()?.first?.isNotEmpty() == true
    // Holding a finger on something starts choosing. Until nothing is chosen any more, a touch chooses; before, it shows.
    // While choosing it is the other way round for pictures and videos: a touch chooses, holding shows. See `pulling`.
    val chosenNow by remember { derivedStateOf { Model.chosen.isNotEmpty() } }
    // Out of sight it follows a little later, so that the first choice does not redraw all six pages in one frame.
    var chosenThen by remember { mutableStateOf(chosenNow) }
    LaunchedEffect(chosenNow, front) {
        if (!front) delay(500)
        chosenThen = chosenNow
    }
    val choosing = if (front) chosenNow else chosenThen
    val grid = view.mode == Mode.Grid
    val gap = if (!grid) 0.dp else if (view.columns > 4) 5.dp else if (category == Category.Photos) 6.dp else 10.dp
    val toggle = Model::toggle
    val plain = view.by == SortBy.Default
    fun touch(i: Item) = if (i.folder) onFolder(i.path) else if (choosing) toggle(i) else onLook(i)
    val state = rememberSaveable(category, view.by, view.down, saver = LazyGridState.Saver) { LazyGridState() }
    if (found) {
        // Another word brings another list, which begins at its top. Scrolling needs no keyboard.
        val focus = LocalFocusManager.current
        val seen = remember { arrayOf(sheet) }
        LaunchedEffect(sheet) {
            if (seen[0] !== sheet) state.scrollToItem(0)
            seen[0] = sheet
        }
        LaunchedEffect(state) { snapshotFlow { state.isScrollInProgress }.collect { if (it) focus.clearFocus() } }
    }
    val columns = if (grid) view.columns else 1
    val sizes = remember(sheet, system?.open, system == null) {
        val theirs = if (system?.open == true) sheet.system.size else 0
        groups.map { it.second.size }.let { all -> if (system == null) all else if (dated) all + theirs else listOf(all.sum() + 1 + theirs) }
    }
    Railed(rememberRail(state, sizes, dated, columns, 44.dp, gap, 20.dp), Modifier.fillMaxSize()) { LazyVerticalGrid(
        GridCells.Fixed(columns), Modifier.fillMaxSize().pulling(state, sheet.all, 14.dp, onLook), state,
        PaddingValues(14.dp, if (dated) 0.dp else 14.dp, 14.dp, 20.dp), horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        fun rows(items: List<Item>) = items(items, { it.id }, contentType = { view.mode }) { i ->
            val on by remember(i.id) { derivedStateOf { i.id in Model.chosen } }
            val first = i === items.first()
            val last = i === items.last()
            val shape = if (grid) RoundedCornerShape(14.dp) else RoundedCornerShape(if (first) 18.dp else 0.dp, if (first) 18.dp else 0.dp, if (last) 18.dp else 0.dp, if (last) 18.dp else 0.dp)
            val row = Modifier.fillMaxWidth().clip(shape).background(if (on) c.soft else c.card).clickable(role = Role.Button) { touch(i) }.semantics { selected = on; onLongClick("Select") { toggle(i); true } }
            when (view.mode) {
                Mode.Grid -> Tile(i, on, choosing, view.columns, i.category != Category.Photos, Modifier.clickable(role = Role.Button) { touch(i) }.semantics { onLongClick("Select") { toggle(i); true } }) { toggle(i) }
                Mode.List -> Row(row.heightIn(min = 66.dp).padding(start = 12.dp, end = if (choosing) 0.dp else 12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                    Thumbnail(i, Modifier.size(48.dp), if (i.category == Category.Contacts) 24.dp else 13.dp, 21)
                    Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
                        Strong(if (plain) brief(i.name) else i.name, lines = 1)
                        Hint(if (plain) size(i.size) else listOfNotNull(i.place.ifEmpty { null }, clock(i.seconds).takeIf { i.seconds > 0 }, size(i.size).takeIf { i.size > 0 }, i.note.ifEmpty { null }, dayName(i.modified).takeIf { i.modified > 0 && i.category != Category.Contacts }).joinToString(" · "), lines = 1)
                    }
                    if (choosing) Mark(on, 24.dp, 12.dp) { toggle(i) }
                }
                Mode.Compact -> Column {
                    Row(row.heightIn(min = 44.dp).padding(start = if (choosing) 0.dp else 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        if (choosing) Mark(on, 18.dp, 5.dp) { toggle(i) }
                        if (i.folder) Sign(Icons.Folder, 18.dp, c.green)
                        Say(if (plain) brief(i.name) else i.name, Modifier.weight(1f), 14.sp, weight = FontWeight.Medium, lines = 1)
                        if (category.timed) Column1(clock(i.seconds), 44.dp)
                        if (category != Category.Contacts) Column1(if (i.folder) i.note else size(i.size), 66.dp)
                        if (category != Category.Contacts) Column1(dayShort(i.modified), 58.dp)
                    }
                    if (!last) Line()
                }
            }
        }
        groups.forEach { (label, items) ->
            if (label.isNotEmpty()) item("day $label", { GridItemSpan(maxLineSpan) }, "day") { Heading(label, items, choosing) }
            rows(items)
        }
        if (system != null) {
            item("system", { GridItemSpan(maxLineSpan) }, "system") {
                val turned by animateFloatAsState(if (system.open) 90f else 0f, label = "arrow")
                Row(
                    Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp).clip(RoundedCornerShape(16.dp)).background(c.card).clickable(role = Role.Button, onClick = system.onToggle).semantics { selected = system.open }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Sign(Icons.Next, 20.dp, c.green, modifier = Modifier.graphicsLayer { rotationZ = turned })
                    Strong("System apps", Modifier.weight(1f))
                    if (system.loading) CircularProgressIndicator(Modifier.size(20.dp), c.green, 2.5.dp) else if (system.count > 0) Say("${system.count}", color = c.dim)
                    if (choosing && system.open && sheet.system.isNotEmpty()) ChooseAll("System apps", sheet.system)
                }
            }
            if (system.open) rows(sheet.system)
        }
    } }
}

/** At most 16 letters of a name. */
private fun brief(name: String) = if (name.length > 16) name.take(16).trimEnd() + "..." else name

/** The day, and while choosing a box at its right end for everything of that day. As tall without the box, so nothing jumps. */
@Composable
private fun Heading(label: String, items: List<Item>, choosing: Boolean) = Row(Modifier.fillMaxWidth().height(44.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Strong(label, Modifier.weight(1f).semantics { heading() }, 14.sp)
    if (choosing) ChooseAll(label, items)
}

@Composable
private fun ChooseAll(label: String, items: List<Item>) {
    val all by remember(items) { derivedStateOf { items.all { it.id in Model.chosen } } }
    Box(
        Modifier.size(56.dp, 44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Checkbox) { if (all) items.forEach { Model.chosen.remove(it.id) } else Model.choose(items.filter { it.id !in Model.chosen }) }
            .semantics { selected = all; contentDescription = "Select all of $label" }.padding(end = 5.dp),
        Alignment.CenterEnd,
    ) { Tick(all, 22.dp, 7.dp) }
}

/** How long a picture is held after choosing could have begun, until it is shown without letting go. */
private const val LOOK = 300L

/**
 * Holding, and pulling on from there: everything on the way is chosen, and let go again when the finger comes back.
 * Near the upper and lower end the list moves on by itself.
 */
@Composable
private fun Modifier.pulling(state: LazyGridState, all: List<Item>, side: Dp, onLook: (Item) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    val items by rememberUpdatedState(all)
    val places by rememberUpdatedState(remember(all) { HashMap<String, Int>(all.size * 2).also { m -> all.forEachIndexed { i, it -> m[it.id] = i } } })
    val look by rememberUpdatedState(onLook)
    return pointerInput(state) {
        val (edge, left, far) = Triple(84.dp.toPx(), side.toPx(), 24.dp.toPx())
        val speed = 1500.dp.toPx()
        fun under(p: Offset): Int? {
            val x = p.x - left
            val y = p.y.coerceIn(0f, size.height - 1f) + state.layoutInfo.viewportStartOffset
            return state.layoutInfo.visibleItemsInfo.firstOrNull { x >= it.offset.x && x < it.offset.x + it.size.width && y >= it.offset.y && y < it.offset.y + it.size.height }?.let { places[it.key] }
        }
        // Between two things, or behind the last one: whatever comes before that place.
        fun before(p: Offset): Int? {
            val x = p.x - left
            val y = p.y.coerceIn(0f, size.height - 1f) + state.layoutInfo.viewportStartOffset
            return state.layoutInfo.visibleItemsInfo.lastOrNull { it.key in places && (y >= it.offset.y + it.size.height || (y >= it.offset.y && x >= it.offset.x)) }?.let { places[it.key] }
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // The bar at the side has taken it.
            if (down.isConsumed) return@awaitEachGesture
            val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Final)
                    val c = e.changes.firstOrNull { it.id == down.id }
                    // Let go, a second finger, or the list is being scrolled.
                    if (c == null || !c.pressed || e.changes.size > 1 || (c.previousPressed && c.isConsumed) || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }
                true
            }
            if (early != null) return@awaitEachGesture
            val from = under(down.position) ?: return@awaitEachGesture
            val item = items[from]
            val before = Model.chosen.keys.toSet()
            val was = item.id in before
            val shows = before.isNotEmpty() && item.pictured
            touch.performHapticFeedback(HapticFeedbackType.LongPress)
            if (!shows && !was) Model.choose(listOf(item))

            var finger = down.position
            var last = from
            var pulled = false
            var looked = false
            fun reach() {
                val to = under(finger) ?: before(finger) ?: return
                if (to == last) return
                val (old, new) = minOf(from, last)..maxOf(from, last) to minOf(from, to)..maxOf(from, to)
                old.forEach { i -> if (i !in new) items.getOrNull(i)?.let { if (it.id !in before) Model.chosen.remove(it.id) } }
                Model.choose(new.filter { it !in old }.mapNotNull { i -> items.getOrNull(i)?.takeIf { it.id !in Model.chosen } })
                last = to
            }
            var moving: Job? = null
            try {
                val until = SystemClock.uptimeMillis() + LOOK
                while (true) {
                    val e = if (shows && !pulled && !looked) withTimeoutOrNull((until - SystemClock.uptimeMillis()).coerceAtLeast(1)) { awaitPointerEvent(PointerEventPass.Initial) } else awaitPointerEvent(PointerEventPass.Initial)
                    if (e == null) {
                        looked = true
                        look(item)
                        continue
                    }
                    // Nothing below may take this for a touch or for scrolling.
                    e.changes.forEach { it.consume() }
                    val c = e.changes.firstOrNull { it.id == down.id }
                    if (c == null || !c.pressed) break
                    if (looked) continue
                    finger = c.position
                    if (!pulled && (under(finger).let { it != null && it != from } || (finger - down.position).getDistance() > far)) {
                        pulled = true
                        if (item.id !in Model.chosen) Model.choose(listOf(item))
                        moving = scope.launch {
                            state.scroll(MutatePriority.UserInput) {
                                var time = withFrameNanos { it }
                                while (true) {
                                    val now = withFrameNanos { it }
                                    val over = if (finger.y < edge) finger.y - edge else if (finger.y > size.height - edge) finger.y - size.height + edge else 0f
                                    if (over != 0f) {
                                        scrollBy((over / edge).coerceIn(-1.8f, 1.8f) * speed * (now - time) / 1e9f)
                                        reach()
                                    }
                                    time = now
                                }
                            }
                        }
                    }
                    if (pulled) reach()
                }
                if (!pulled && !looked) if (shows) look(item) else if (was) Model.toggle(item)
            } finally {
                moving?.cancel()
            }
        }
    }
}

@Composable
fun RowScope.Column1(text: String, width: Dp) = Say(text, Modifier.width(width).padding(end = 6.dp), 13.sp, c.dim, lines = 1, align = TextAlign.End, figures = true)

@Composable
private fun Mark(on: Boolean, size: Dp, round: Dp, onClick: () -> Unit) =
    Box(Modifier.clip(CircleShape).clickable(role = Role.Checkbox, onClick = onClick).size(44.dp).semantics { selected = on; contentDescription = "Select" }, Alignment.Center) { Tick(on, size, round) }

@Composable
fun Tile(i: Item, on: Boolean, choosing: Boolean, columns: Int, named: Boolean, press: Modifier, onMark: () -> Unit = {}) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).then(press).semantics { selected = on; contentDescription = i.name }, Arrangement.spacedBy(5.dp),
) {
    val round = if (i.category == Category.Contacts) 200.dp else if (columns > 4) 9.dp else 14.dp
    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
        Thumbnail(i, Modifier.fillMaxSize(), round, when (columns) { 2 -> 64; 3 -> 46; 4 -> 34; 5 -> 27; else -> 22 })
        if (i.seconds > 0 && columns < 5) Box(Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xA8000000)).padding(horizontal = 6.dp, vertical = 1.dp)) { Say(clock(i.seconds), size = 12.sp, color = Color.White, weight = FontWeight.SemiBold) }
        if (on) Box(Modifier.fillMaxSize().border(4.dp, c.green, RoundedCornerShape(round)))
        if (on) Tick(true, 22.dp, modifier = Modifier.align(Alignment.TopEnd).padding(5.dp))
        // A folder opens when it is touched, so it needs its own place to choose it.
        else if (choosing && i.folder) Box(Modifier.align(Alignment.TopEnd)) { Mark(false, 22.dp, 11.dp, onMark) }
        else if (choosing) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(22.dp).clip(CircleShape).background(Color(0x40000000)).border(2.dp, Color.White, CircleShape))
    }
    if (named && columns < 6) Say(i.name, Modifier.fillMaxWidth().padding(bottom = 2.dp), 13.sp, lines = 1, align = TextAlign.Center)
}

private val inks = listOf(0xFF1F6FB2, 0xFFC2542D, 0xFF6C4AB6, 0xFF0E7C7B, 0xFFB03A66, 0xFF2F4858).map { Color(it) }

/** A picture of the thing itself where there is one, else its kind or its first letter. */
@Composable
fun Thumbnail(i: Item, modifier: Modifier, round: Dp, letter: Int) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(round)
    val pictured = i.category != Category.Files && i.category != Category.Contacts
    val picture by produceState<Bitmap?>(if (pictured) Library.ready(i) else null, i.id, Library.renewed[i.id]) { if (pictured) value = Library.ready(i) ?: withContext(limited) { Library.picture(context, i) } }
    val ink = inks[(i.name.hashCode() and 0xFFFF) % inks.size]
    Box(modifier.clip(shape).background(if (i.category == Category.Contacts || (i.category == Category.Music && picture == null)) ink else if (i.category == Category.Apps && picture != null) Color.Transparent else c.soft), Alignment.Center) {
        val p = picture
        when {
            p != null -> Image(remember(p) { p.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = if (i.category == Category.Apps) ContentScale.Fit else ContentScale.Crop)
            i.category == Category.Contacts -> Strong(i.name.take(1).uppercase(), size = letter.sp, color = Color.White)
            else -> Sign(if (i.folder) Icons.Folder else if (i.category == Category.Files) Icons.File else Icons[i.category], (letter * 1.15).dp, if (i.category == Category.Music) Color.White else c.softInk)
        }
    }
}
