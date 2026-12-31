package org.daddyfiles.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Where a list is, in pixels. Asked while drawing, so it must be quick. */
interface Rail {
    val moving: Boolean
    /** How much of it is seen at once. */
    val seen: Float
    /** All of it. */
    val long: Float
    val at: Float
    suspend fun go(to: Float)
    suspend fun glide()
}

/** From far away it begins near the top, or it would take seconds and show nothing but a blur. */
private suspend fun Rail.top() {
    if (at > seen * 3) go(seen * 1.6f)
    glide()
}

private class PageRail(val state: ScrollState) : Rail {
    override val moving get() = state.isScrollInProgress
    override val seen get() = state.viewportSize.toFloat()
    override val long get() = seen + state.maxValue.let { if (it == Int.MAX_VALUE) 0 else it }
    override val at get() = state.value.toFloat()
    override suspend fun go(to: Float) {
        state.scrollTo(to.toInt())
    }
    override suspend fun glide() = state.animateScrollTo(0, tween(420, easing = Settling))
}

private class ListRail(val state: LazyListState, val gap: Float) : Rail {
    private var row = 1f
    override val moving get() = state.isScrollInProgress
    override val seen get() = state.layoutInfo.viewportSize.height.toFloat()
    override val long: Float get() {
        state.layoutInfo.visibleItemsInfo.firstOrNull()?.let { row = it.size + gap }
        return state.layoutInfo.totalItemsCount * row
    }
    override val at get() = state.firstVisibleItemIndex * row + state.firstVisibleItemScrollOffset
    override suspend fun go(to: Float) = (to / row).toInt().let { state.scrollToItem(it, (to - it * row).toInt()) }
    override suspend fun glide() = state.animateScrollToItem(0)
}

/** Rows of equal height, with a heading over each group or without any. That is enough to know exactly where everything is. */
class Rows(private val sizes: List<Int>, private val headed: Boolean, private val columns: Int) {
    private val head = if (headed) 1 else 0
    private val first = IntArray(sizes.size + 1)
    private val rows = IntArray(sizes.size + 1)

    init {
        sizes.forEachIndexed { g, n ->
            first[g + 1] = first[g] + head + n
            rows[g + 1] = rows[g] + (n + columns - 1) / columns
        }
    }

    private fun start(g: Int, title: Float, row: Float) = g * head * title + rows[g] * row
    fun long(title: Float, row: Float) = start(sizes.size, title, row)

    /** Where the thing with this number begins. */
    fun place(index: Int, title: Float, row: Float): Float {
        if (sizes.isEmpty()) return 0f
        val g = first.binarySearch(index).let { if (it >= 0) it else -it - 2 }.coerceIn(0, sizes.size - 1)
        val n = index - first[g] - head
        return start(g, title, row) + if (n < 0) 0f else head * title + (n / columns) * row
    }

    /** The other way round: the first thing in the row at this place, and how far into it that is. */
    fun find(to: Float, title: Float, row: Float): Pair<Int, Float> {
        if (sizes.isEmpty()) return 0 to 0f
        var (low, high) = 0 to sizes.size - 1
        while (low < high) {
            val g = (low + high + 1) / 2
            if (start(g, title, row) <= to) low = g else high = g - 1
        }
        val rest = (to - start(low, title, row)).coerceAtLeast(0f)
        if (headed && rest < title) return first[low] to rest
        val r = ((rest - head * title) / row).toInt().coerceIn(0, (rows[low + 1] - rows[low] - 1).coerceAtLeast(0))
        return (first[low] + head + r * columns) to rest - head * title - r * row
    }

    fun isHead(index: Int) = headed && first.binarySearch(index) >= 0
}

private class GridRail(val state: LazyGridState, val rows: Rows, val title: Float, val gap: Float, val rest: Float) : Rail {
    private var row = 1f
    override val moving get() = state.isScrollInProgress
    override val seen get() = state.layoutInfo.viewportSize.height.toFloat()
    override val long: Float get() {
        state.layoutInfo.visibleItemsInfo.firstOrNull { !rows.isHead(it.index) }?.let { row = it.size.height + gap }
        return rows.long(title + gap, row) + rest
    }
    override val at get() = rows.place(state.firstVisibleItemIndex, title + gap, row) + state.firstVisibleItemScrollOffset
    override suspend fun go(to: Float) = rows.find(to, title + gap, row).let { (i, more) -> state.scrollToItem(i, more.toInt()) }
    override suspend fun glide() = state.animateScrollToItem(0)
}

@Composable
fun rememberRail(state: ScrollState): Rail = remember(state) { PageRail(state) }

@Composable
fun rememberRail(state: LazyListState, gap: Dp): Rail = LocalDensity.current.let { d -> remember(state, gap) { ListRail(state, with(d) { gap.toPx() }) } }

/** `sizes`: how many things are in each group. `rest`: the room below the last one. */
@Composable
fun rememberRail(state: LazyGridState, sizes: List<Int>, headed: Boolean, columns: Int, title: Dp, gap: Dp, rest: Dp): Rail = LocalDensity.current.let { d ->
    remember(state, sizes, headed, columns, title, gap, rest) { with(d) { GridRail(state, Rows(sizes, headed, columns), title.toPx(), gap.toPx(), rest.toPx()) } }
}

/**
 * A list with a thin bar at its right side that shows where one is, grows under the finger and can be pulled, and with
 * an arrow back to the top that comes while scrolling.
 */
@Composable
fun Railed(rail: Rail, modifier: Modifier = Modifier, low: Dp = 0.dp, content: @Composable () -> Unit) {
    val touch = LocalHapticFeedback.current
    var held by remember { mutableStateOf(false) }
    // Where the finger wants it to be, from 0 to 1.
    var wish by remember(rail) { mutableFloatStateOf(-1f) }
    LaunchedEffect(rail) { snapshotFlow { wish }.collectLatest { if (it >= 0) rail.go(it * (rail.long - rail.seen)) } }
    // From where to where the bar reaches. While it is pulled it stays under the finger, whatever the list does.
    fun bar(height: Float, least: Float, edge: Float): Pair<Float, Float>? {
        val (seen, long) = rail.seen to rail.long
        if (seen <= 0f || long < seen * 1.08f) return null
        val way = height - 2 * edge
        val size = (way * seen / long).coerceIn(least, way)
        return edge + (way - size) * (if (held && wish >= 0) wish else (rail.at / (long - seen)).coerceIn(0f, 1f)) to size
    }
    Box(
        modifier.pointerInput(rail) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.position.x < size.width - NEAR.toPx()) return@awaitEachGesture
                val (from, tall) = bar(size.height.toFloat(), LEAST.toPx(), EDGE.toPx()) ?: return@awaitEachGesture
                if (down.position.y !in from - 10.dp.toPx()..from + tall + 10.dp.toPx()) return@awaitEachGesture
                // What lies below must not take this for a touch.
                down.consume()
                val way = (size.height - 2 * EDGE.toPx() - tall).coerceAtLeast(1f)
                val begun = (from - EDGE.toPx()) / way
                wish = -1f
                held = true
                touch.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                try {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        e.changes.forEach { it.consume() }
                        val f = e.changes.firstOrNull { it.id == down.id }
                        if (f == null || !f.pressed) break
                        wish = (begun + (f.position.y - down.position.y) / way).coerceIn(0f, 1f)
                    }
                } finally {
                    held = false
                }
            }
        },
    ) {
        content()
        val thick by animateFloatAsState(if (held) 1f else 0f, spring(0.62f, Spring.StiffnessMediumLow), label = "thick")
        val clear by animateFloatAsState(if (held) 1f else if (rail.moving) 0.8f else 0.38f, tween(if (rail.moving || held) 120 else 600), label = "clear")
        val green = c.green
        // Drawn only. It takes no touches, so everything below it can still be touched.
        Canvas(Modifier.fillMaxSize()) {
            val (from, tall) = bar(size.height, LEAST.toPx(), EDGE.toPx()) ?: return@Canvas
            val wide = 4.dp.toPx() + 7.dp.toPx() * thick
            drawRoundRect(green, Offset(size.width - wide - 3.dp.toPx(), from), Size(wide, tall), CornerRadius(wide / 2), alpha = clear)
        }
        ToTop(rail, held, Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 18.dp + low))
    }
}

/** How near to the right side a finger must be to take the bar. */
private val NEAR = 24.dp
private val LEAST = 52.dp
private val EDGE = 5.dp

@Composable
private fun ToTop(rail: Rail, held: Boolean, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val enough = with(LocalDensity.current) { 90.dp.toPx() }
    val away by remember(rail) { derivedStateOf { rail.at > enough } }
    var fresh by remember { mutableStateOf(false) }
    val busy = rail.moving || held
    LaunchedEffect(busy) {
        if (busy) fresh = true else {
            delay(2600)
            fresh = false
        }
    }
    val fly = remember { Animatable(0f) }
    AnimatedVisibility(
        away && fresh, modifier,
        scaleIn(spring(0.55f, Spring.StiffnessMediumLow), 0.3f) + fadeIn(tween(140)), scaleOut(tween(200, easing = Settling), 0.4f) + fadeOut(tween(160)),
    ) {
        val press = remember { MutableInteractionSource() }
        val down by press.collectIsPressedAsState()
        val give by animateFloatAsState(if (down) 0.88f else 1f, spring(0.45f, Spring.StiffnessMedium), label = "press")
        Box(
            Modifier.padding(6.dp).graphicsLayer { scaleX = give; scaleY = give }.shadow(8.dp, CircleShape).clip(CircleShape).background(c.green).clickable(press, null, role = Role.Button) {
                scope.launch { rail.top() }
                // The arrow goes ahead: out at the top, and in again from below.
                scope.launch {
                    fly.snapTo(0f)
                    fly.animateTo(1f, tween(420, easing = Settling))
                    fly.snapTo(0f)
                }
            }.size(48.dp).semantics { contentDescription = "Back to the top" },
            Alignment.Center,
        ) { Sign(Icons.Up, 23.dp, c.onGreen, modifier = Modifier.graphicsLayer { translationY = fly.value.let { if (it < 0.5f) -it * 2 else (1 - it) * 2 } * 40.dp.toPx() }) }
    }
}
