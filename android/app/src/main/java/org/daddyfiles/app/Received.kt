package org.daddyfiles.app

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.provider.DocumentsContract
import android.text.format.DateFormat
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

// ---- What other apps do with a file --------------------------------------

private fun typeOf(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "*/*"

/** Other apps get this one file, for as long as they show it, and nothing else. */
private fun Intent.with(context: Context, file: File) = apply {
    clipData = ClipData.newRawUri(file.name, FileProvider.getUriForFile(context, "${context.packageName}.files", file))
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

private fun start(context: Context, intent: Intent, otherwise: String) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Model.note = otherwise
    } catch (e: Exception) {
        Model.note = e.message ?: otherwise
    }
}

/**
 * As Android usually does it: the app that the user has set for this kind, or else the list of those that can.
 * With `ask` always the list.
 */
fun openFile(context: Context, file: File, ask: Boolean = false) {
    if (!file.exists()) {
        Model.note = "${file.name} is not there any more"
        return
    }
    runCatching {
        val view = Intent(Intent.ACTION_VIEW).with(context, file)
        view.setDataAndType(view.clipData!!.getItemAt(0).uri, typeOf(file.name))
        if (ask) Intent.createChooser(view, "Open ${file.name} with") else view
    }.onSuccess { start(context, it, "No app on this phone opens ${file.extension.ifEmpty { "such" }} files") }.onFailure { Model.note = "${file.name} cannot be opened" }
}

private fun shareFile(context: Context, file: File) {
    val send = Intent(Intent.ACTION_SEND).with(context, file).setType(typeOf(file.name))
    send.putExtra(Intent.EXTRA_STREAM, send.clipData!!.getItemAt(0).uri)
    start(context, Intent.createChooser(send, null), "No app on this phone takes this file")
}

/** In the file manager of the phone. */
private fun openFolder(context: Context, folder: File) {
    val ways = listOf(
        Intent("samsung.myfiles.intent.action.LAUNCH_MY_FILES").setPackage("com.sec.android.app.myfiles").putExtra("samsung.myfiles.intent.extra.START_PATH", folder.path),
        Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + folder.relativeTo(Library.root).path), DocumentsContract.Document.MIME_TYPE_DIR),
        Intent(DownloadManager.ACTION_VIEW_DOWNLOADS),
    )
    if (ways.none { runCatching { context.startActivity(it) }.isSuccess }) Model.note = "The file is in ${folder.relativeTo(Library.root).path}"
}

// ---- The list -------------------------------------------------------------

/** Outlives the screen, so that coming back shows it at once. Read again quietly meanwhile. */
private val seenFolders = mutableStateMapOf<String, List<Pair<String, List<Item>>>>()

/** Everything that arrived, newest first. A touch opens it, holding shows what else can be done. */
@Composable
fun Received(front: Boolean, onMenu: () -> Unit, onSend: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    val top = Model.target.path
    var folder by rememberSaveable { mutableStateOf(top) }
    var turn by remember { mutableIntStateOf(0) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var word by rememberSaveable { mutableStateOf("") }
    val view = Model.receivedView
    val seen = seenFolders
    val keep = rememberSaveableStateHolder()
    val days = seen[folder]
    var held by remember { mutableStateOf<Item?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { turn++ }
    LaunchedEffect(folder, turn, Model.history, word, view.by, view.down) {
        val at = folder
        seen[at] = withContext(Dispatchers.IO) {
            val all = Library.received(File(at), word)
            if (view.by == SortBy.Date) all.sortedWith(view.order()).groupBy { day(it.modified) }.map { (_, some) -> dayName(some[0].modified) to some }
            else listOf("" to all.sortedWith(compareBy<Item> { !it.folder }.then(view.order()))).filter { all.isNotEmpty() }
        }
    }
    fun quiet() {
        searching = false
        word = ""
    }
    fun go(to: String) {
        // What was found with a word is not the whole folder.
        if (word.isNotBlank()) seen.remove(folder)
        folder = to
        quiet()
    }
    fun up() = go(File(folder).parent ?: top)
    BackHandler(front && folder != top && !searching) { up() }
    BackHandler(front && searching) { quiet() }

    Column(Modifier.fillMaxSize().background(c.body)) {
        if (folder == top) TopBar("Received", Icons.Menu, "Menu", onMenu) else TopBar(File(folder).name, Icons.Back, "Back", ::up)
        Tools("item", "items", false, true, false, view, Model::showReceived, days?.sumOf { it.second.size } ?: -1, searching, word, { word = it }, { searching = it; if (!it) word = "" })
        AnimatedContent(
            folder, Modifier.weight(1f).fillMaxWidth().aboveButtons(), label = "folder",
            transitionSpec = {
                val way = if (targetState.length > initialState.length) 1 else -1
                (slideInHorizontally(tween(280, easing = Settling)) { it / 4 * way } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(280, easing = Settling)) { -it / 4 * way } + fadeOut(tween(170)))
            },
        ) { at -> keep.SaveableStateProvider(at) {
        val all = seen[at]
        // Only what nobody has seen yet can be missing. Then it comes in softly.
        val there by animateFloatAsState(if (all == null) 0f else 1f, tween(180), label = "there")
        if (all == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Waiting() }
        Column(Modifier.fillMaxSize().graphicsLayer { alpha = there }) {
        if (all == null) return@Column
        if (all.isEmpty() && word.isNotBlank()) {
            Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Strong("Nothing called “$word”", size = 18.sp, align = TextAlign.Center)
                Say("Try a shorter word.", color = c.dim, align = TextAlign.Center)
            }
            return@Column
        }
        if (all.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Disc(Icons.Receive, 84.dp)
                Strong(if (at == top) "Nothing received yet" else "This folder is empty", Modifier.padding(top = 8.dp), 20.sp)
                if (at == top) Say("What others send you is listed here, and can be opened from here.", color = c.dim, align = TextAlign.Center)
            }
            return@Column
        }
        val grid = view.mode == Mode.Grid
        val gap = if (!grid) 8.dp else if (view.columns > 4) 5.dp else 10.dp
        val dated = all[0].first.isNotEmpty()
        val clock = remember { DateFormat.getTimeFormat(context) }
        val state = rememberLazyGridState()
        val (columns, apart) = (if (grid) view.columns else 1) to if (view.mode == Mode.Compact) 0.dp else gap
        val rail = rememberRail(state, remember(all) { all.map { it.second.size } }, dated, columns, 40.dp, apart, 24.dp + lineRoom())
        Railed(rail, Modifier.weight(1f), lineRoom()) { LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.fillMaxSize(), state, PaddingValues(14.dp, if (dated) 0.dp else 14.dp, 14.dp, 24.dp + lineRoom()),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(apart),
        ) {
            all.forEach { (name, items) ->
                if (dated) item("day $name", { GridItemSpan(maxLineSpan) }, "day") { Box(Modifier.heightIn(min = 40.dp).padding(start = 4.dp), Alignment.CenterStart) { Strong(name, Modifier.semantics { heading() }, 14.sp) } }
                items(items, { it.id }, contentType = { view.mode }) { i ->
                    val press = Modifier.combinedClickable(
                        role = Role.Button, onLongClickLabel = "More", onClickLabel = "Open",
                        onLongClick = {
                            touch.performHapticFeedback(HapticFeedbackType.LongPress)
                            held = i
                        },
                    ) { if (i.folder) go(i.path) else openFile(context, File(i.path)) }
                    // While searching it says in which folder it is.
                    val place = if (word.isBlank()) "" else File(i.path).parentFile?.takeIf { it.path != top }?.let { it.relativeTo(Model.target).path + " · " }.orEmpty()
                    when (view.mode) {
                        Mode.Grid -> Tile(i, false, false, view.columns, true, press)
                        Mode.List -> Row(
                            Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.card).then(press).heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                        ) {
                            Thumbnail(i, Modifier.size(50.dp), 14.dp, 22)
                            Column(Modifier.weight(1f)) {
                                Strong(i.name, lines = 1)
                                Hint("$place${if (i.folder) i.note else size(i.size)} · ${if (dated) "" else dayName(i.modified) + ", "}${clock.format(Date(i.modified))}", lines = 1)
                            }
                            if (i.folder) Sign(Icons.Next, 18.dp, c.dim)
                        }
                        Mode.Compact -> Column(Modifier.background(c.card).then(press)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                if (i.folder) Sign(Icons.Folder, 18.dp, c.green)
                                Say(i.name, Modifier.weight(1f), 14.sp, weight = FontWeight.Medium, lines = 1)
                                Column1(if (i.folder) i.note else size(i.size), 66.dp)
                                Column1(if (dated) clock.format(Date(i.modified)) else dayShort(i.modified), 70.dp)
                            }
                            Line()
                        }
                    }
                }
            }
        } }
        }
        } }
    }
    held?.let { i ->
        Options(
            i, { held = null },
            onSend = {
                held = null
                Model.chosen.clear()
                Model.choose(listOf(Item("file" + i.path, Category.Files, i.name, i.size, File(i.path).lastModified(), path = i.path, folder = i.folder, note = i.note)))
                onSend()
            },
            onDelete = {
                held = null
                scope.launch {
                    val gone = withContext(Dispatchers.IO) { File(i.path).let { if (it.isDirectory) it.deleteRecursively() else it.delete() || !it.exists() } }
                    // So that it leaves the gallery as well.
                    MediaScannerConnection.scanFile(context.applicationContext, arrayOf(i.path), null, null)
                    Model.note = if (gone) "${i.name} is deleted" else "Android does not let DaddyFiles delete ${i.name}"
                    turn++
                }
            },
        )
    }
}

private enum class Page { Options, Details, Delete }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Options(i: Item, onClose: () -> Unit, onSend: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var page by remember { mutableStateOf(Page.Options) }
    val file = File(i.path)
    fun then(what: () -> Unit) {
        scope.launch { sheet.hide() }.invokeOnCompletion {
            onClose()
            what()
        }
    }
    ModalBottomSheet(onClose, sheetState = sheet, containerColor = c.card, contentColor = c.text) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Thumbnail(i, Modifier.size(50.dp), 14.dp, 22)
            Column(Modifier.weight(1f)) {
                Strong(i.name, size = 17.sp, lines = 2)
                Hint(if (i.folder) i.note else size(i.size), lines = 1)
            }
        }
        when (page) {
            Page.Options -> Column(Modifier.padding(horizontal = 10.dp).padding(bottom = 18.dp)) {
                if (!i.folder) {
                    Choice(Icons.Open, "Open") { then { openFile(context, file) } }
                    Choice(Icons[Category.Apps], "Open with") { then { openFile(context, file, true) } }
                }
                Choice(Icons.Folder, "Open in folder") { then { openFolder(context, if (i.folder) file else file.parentFile ?: Model.target) } }
                if (!i.folder) Choice(Icons.Share, "Share") { then { shareFile(context, file) } }
                Choice(Icons.Send, "Send again") { then(onSend) }
                Choice(Icons.Info, "Details") { page = Page.Details }
                Choice(Icons.Trash, "Delete", c.bad) { page = Page.Delete }
            }
            Page.Details -> Column(Modifier.padding(start = 22.dp, end = 22.dp, bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
                listOf(
                    "Folder" to (file.parentFile?.relativeTo(Library.root)?.path ?: ""), "Size" to if (i.folder) i.note else size(i.size),
                    "Received" to "${dayName(i.modified)}, ${DateFormat.getTimeFormat(context).format(Date(i.modified))}", "Changed" to dayName(file.lastModified()),
                ).forEach { (what, value) ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
                        Say(what, color = c.dim)
                        Strong(value, Modifier.weight(1f), align = TextAlign.End)
                    }
                }
                Pill("Back", Modifier.fillMaxWidth()) { page = Page.Options }
            }
            Page.Delete -> Column(Modifier.padding(start = 22.dp, end = 22.dp, bottom = 24.dp), Arrangement.spacedBy(16.dp)) {
                Say(if (i.folder) "Delete this folder and everything in it from the phone? It cannot be brought back." else "Delete this file from the phone? It cannot be brought back.")
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    Pill("Keep", Modifier.weight(1f)) { page = Page.Options }
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(50)).background(c.bad).clickable(role = Role.Button) { then(onDelete) }.heightIn(min = 52.dp), Alignment.Center) { Strong("Delete", size = 16.sp, color = if (c.dark) Color(0xFF601410) else Color.White) }
                }
            }
        }
    }
}

@Composable
private fun Choice(icon: ImageVector, name: String, ink: Color = c.text, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 14.dp),
    Arrangement.spacedBy(18.dp), Alignment.CenterVertically,
) {
    Sign(icon, 22.dp, ink)
    Strong(name, size = 16.sp, color = ink)
}
